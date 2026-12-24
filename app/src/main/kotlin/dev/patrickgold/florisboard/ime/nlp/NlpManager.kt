/*
 * Copyright (C) 2021-2025 The FlorisBoard Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package dev.patrickgold.florisboard.ime.nlp

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.SystemClock
import android.provider.ContactsContract
import android.util.LruCache
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.clipboardManager
import dev.patrickgold.florisboard.ime.clipboard.provider.ClipboardItem
import dev.patrickgold.florisboard.ime.clipboard.provider.ItemType
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.media.emoji.EmojiSuggestionProvider
import dev.patrickgold.florisboard.ime.nlp.ai.AiLanguageProvider
import dev.patrickgold.florisboard.ime.nlp.latin.LatinLanguageProvider
import dev.patrickgold.florisboard.inferFlorisApplication
import dev.patrickgold.florisboard.lib.util.NetworkUtils
import dev.patrickgold.florisboard.subtypeManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.florisboard.lib.kotlin.guardedByLock
import org.florisboard.lib.kotlin.collectLatestIn
import org.k3lp.runtime.K3Content
import org.k3lp.runtime.K3TextRange
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.properties.Delegates

private const val BLANK_STR_PATTERN = "^\\s*$"

private const val DEFAULT_MAX_CANDIDATE_COUNT = 16

private val WHITESPACE_REGEX = Regex("\\s+")
private val PERSONAL_TOKEN_REGEX = Regex("""[A-Za-z0-9._%+\-]+@[A-Za-z0-9.\-]+\.[A-Za-z]{2,}|\+?[0-9][0-9().\-\s]{6,}[0-9]""")
private val PERSONAL_HANDLE_REGEX = Regex("(?<![A-Za-z0-9._%+\\-])@[A-Za-z0-9._]{2,}|[A-Za-z0-9.\\-_]{2,}@[A-Za-z]{2,}")
private val CONTACT_PROJECTION = arrayOf(
    ContactsContract.CommonDataKinds.Contactables.DISPLAY_NAME_PRIMARY,
    ContactsContract.CommonDataKinds.Contactables.DATA,
    ContactsContract.CommonDataKinds.Contactables.MIMETYPE,
)
private const val CONTACT_SELECTION =
    "${ContactsContract.CommonDataKinds.Contactables.DISPLAY_NAME_PRIMARY} LIKE ? OR ${ContactsContract.CommonDataKinds.Contactables.DATA} LIKE ?"
private const val CONTACT_SORT =
    "${ContactsContract.CommonDataKinds.Contactables.DISPLAY_NAME_PRIMARY} COLLATE NOCASE ASC"
private val CONTACT_DATA_MIMES = setOf(
    ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE,
    ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE,
    ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE,
    ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE,
)

class NlpManager(context: Context) {
    private val blankStrRegex = Regex(BLANK_STR_PATTERN)

    private val prefs by FlorisPreferenceStore
    val appContext = context.inferFlorisApplication()
    val imeController = appContext.imeController
    private val clipboardManager by context.clipboardManager()
    private val subtypeManager by context.subtypeManager()

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val clipboardSuggestionProvider = ClipboardSuggestionProvider(context)
    private val emojiSuggestionProvider = EmojiSuggestionProvider(context)
    private val latinLanguageProvider = LatinLanguageProvider(context)
    private val providers = guardedByLock {
        mapOf<String, ProviderInstanceWrapper>(
            LatinLanguageProvider.ProviderId to ProviderInstanceWrapper(latinLanguageProvider),
            AiLanguageProvider.ProviderId to ProviderInstanceWrapper(AiLanguageProvider(context, latinLanguageProvider)),
            //HanShapeBasedLanguageProvider.ProviderId to ProviderInstanceWrapper(HanShapeBasedLanguageProvider(context)),
        )
    }
    // lock unnecessary because values constant
    private val providersForceSuggestionOn = mutableMapOf<String, Boolean>()

    private val internalSuggestionsGuard = Mutex()
    // Last auto-computed smartbar expansion state. Repeated candidate evaluations with an
    // unchanged state must not overwrite the pref, otherwise the manual expand/collapse
    // toggle button gets overridden immediately after the user taps it.
    private var lastAutoExpandedSmartbarActions: Boolean? = null
    private var internalSuggestions by Delegates.observable(SystemClock.uptimeMillis() to listOf<SuggestionCandidate>()) { _, _, _ ->
        scope.launch { assembleCandidates() }
    }

    private val _activeCandidatesFlow = MutableStateFlow(listOf<SuggestionCandidate>())
    val activeCandidatesFlow = _activeCandidatesFlow.asStateFlow()
    inline var activeCandidates
        get() = activeCandidatesFlow.value
        private set(v) {
            _activeCandidatesFlow.value = v
        }

    val debugOverlaySuggestionsInfos = LruCache<Long, Pair<String, SpellingResult>>(10)
    var debugOverlayVersion = MutableStateFlow(0)

    init {
        clipboardManager.primaryClipFlow.collectLatestIn(scope) {
            assembleCandidates()
        }
        prefs.suggestion.enabled.asFlow().collectLatestIn(scope) {
            assembleCandidates()
        }
        prefs.clipboard.suggestionEnabled.asFlow().collectLatestIn(scope) {
            assembleCandidates()
        }
        prefs.emoji.suggestionEnabled.asFlow().collectLatestIn(scope) {
            assembleCandidates()
        }
        subtypeManager.activeSubtypeFlow.collectLatestIn(scope) { subtype ->
            preload(subtype)
        }
    }

    /**
     * Gets the punctuation rule from the currently active subtype and returns it. Falls back to a default one if the
     * subtype does not exist or defines an invalid punctuation rule.
     *
     * @return The punctuation rule or a fallback.
     */
    fun getActivePunctuationRule(): PunctuationRule {
        return getPunctuationRule(subtypeManager.activeSubtype)
    }

    /**
     * Gets the punctuation rule from the given subtype and returns it. Falls back to a default one if the subtype does
     * not exist or defines an invalid punctuation rule.
     *
     * @return The punctuation rule or a fallback.
     */
    fun getPunctuationRule(subtype: Subtype): PunctuationRule {
        return PunctuationRule.Fallback
    }

    private suspend fun getSpellingProvider(subtype: Subtype): SpellingProvider {
        return providers.withLock { it[subtype.nlpProviders.spelling] }?.provider as? SpellingProvider
            ?: FallbackNlpProvider
    }

    private suspend fun getSuggestionProvider(subtype: Subtype): SuggestionProvider {
        return providers.withLock { it[subtype.nlpProviders.suggestion] }?.provider as? SuggestionProvider
            ?: FallbackNlpProvider
    }

    fun preload(subtype: Subtype) {
        scope.launch {
            emojiSuggestionProvider.preload(subtype)
            providers.withLock { providers ->
                subtype.nlpProviders.forEach { _, providerId ->
                    providers[providerId]?.let { provider ->
                        provider.createIfNecessary()
                        provider.preload(subtype)
                    }
                }
            }
        }
    }

    /**
     * Spell wrapper helper which calls the spelling provider and returns the result. Coroutine management must be done
     * by the source spell checker service.
     */
    suspend fun spell(
        subtype: Subtype,
        word: String,
        precedingWords: List<String>,
        followingWords: List<String>,
        maxSuggestionCount: Int,
    ): SpellingResult {
        return getSpellingProvider(subtype).spell(
            subtype = subtype,
            word = word,
            precedingWords = precedingWords,
            followingWords = followingWords,
            maxSuggestionCount = maxSuggestionCount,
            allowPossiblyOffensive = !prefs.suggestion.blockPossiblyOffensive.get(),
            isPrivateSession = imeController.snapshotState().flags.isIncognitoMode,
        )
    }

    suspend fun determineLocalComposing(
        textBeforeSelection: CharSequence, breakIterators: BreakIteratorGroup, localLastCommitPosition: Int
    ): K3TextRange {
        return getSuggestionProvider(subtypeManager.activeSubtype).determineLocalComposing(
            subtypeManager.activeSubtype, textBeforeSelection, breakIterators, localLastCommitPosition
        )
    }

    fun providerForcesSuggestionOn(subtype: Subtype): Boolean {
        // Using a cache because I have no idea how fast the runBlocking is
        return providersForceSuggestionOn.getOrPut(subtype.nlpProviders.suggestion) {
            runBlocking {
                getSuggestionProvider(subtype).forcesSuggestionOn
            }
        }
    }

    fun isSuggestionOn(): Boolean =
        prefs.suggestion.enabled.get()
            || prefs.emoji.suggestionEnabled.get()
            || providerForcesSuggestionOn(subtypeManager.activeSubtype)

    /**
     * Runs in the caller's coroutine so superseded requests can be cancelled by `flatMapLatest`
     * instead of piling up detached jobs and scanning the offline dictionaries in parallel.
     */
    suspend fun suggest(subtype: Subtype, content: K3Content) {
        val reqTime = SystemClock.uptimeMillis()
        val isPrivateSession = imeController.snapshotState().flags.isIncognitoMode
        val emojiSuggestions = when {
            prefs.emoji.suggestionEnabled.get() -> {
                emojiSuggestionProvider.suggest(
                    subtype = subtype,
                    content = content,
                    maxCandidateCount = prefs.emoji.suggestionCandidateMaxCount.get(),
                    allowPossiblyOffensive = !prefs.suggestion.blockPossiblyOffensive.get(),
                    isPrivateSession = isPrivateSession,
                )
            }
            else -> emptyList()
        }
        val suggestions = when {
            emojiSuggestions.isNotEmpty() && prefs.emoji.suggestionType.get().prefix.isNotEmpty() -> {
                emptyList()
            }
            else -> {
                getSuggestionProvider(subtype).suggest(
                    subtype = subtype,
                    content = content,
                    maxCandidateCount = DEFAULT_MAX_CANDIDATE_COUNT,
                    allowPossiblyOffensive = !prefs.suggestion.blockPossiblyOffensive.get(),
                    isPrivateSession = isPrivateSession,
                )
            }
        }
        internalSuggestionsGuard.withLock {
            if (internalSuggestions.first < reqTime) {
                internalSuggestions = reqTime to buildList {
                    addAll(emojiSuggestions)
                    addAll(suggestions)
                }
            }
        }
    }

    fun suggestDirectly(suggestions: List<SuggestionCandidate>) {
        val reqTime = SystemClock.uptimeMillis()
        runBlocking {
            internalSuggestionsGuard.withLock {
                internalSuggestions = reqTime to suggestions
            }
        }
    }

    fun clearSuggestions() {
        val reqTime = SystemClock.uptimeMillis()
        runBlocking {
            internalSuggestionsGuard.withLock {
                internalSuggestions = reqTime to emptyList()
            }
        }
    }

    fun getAutoCommitCandidate(): SuggestionCandidate? {
        return activeCandidates.firstOrNull { it.isEligibleForAutoCommit }
    }

    /** Returns an autocorrection only when it still matches the word currently being typed. */
    fun getAutoCommitCandidate(typedWord: String): SuggestionCandidate? {
        return activeCandidates.firstOrNull { candidate ->
            candidate.isEligibleForAutoCommit &&
                candidate is WordSuggestionCandidate &&
                candidate.autocorrectInput.equals(typedWord, ignoreCase = true)
        }
    }

    fun removeSuggestion(subtype: Subtype, candidate: SuggestionCandidate): Boolean {
        return runBlocking { candidate.sourceProvider?.removeSuggestion(subtype, candidate) == true }.also { result ->
            if (result) {
                scope.launch {
                    // Need to re-trigger the suggestions algorithm
                    if (candidate is ClipboardSuggestionCandidate) {
                        assembleCandidates()
                    } else {
                        suggest(subtypeManager.activeSubtype, imeController.snapshotState().content)
                    }
                }
            }
        }
    }

    fun getListOfWords(subtype: Subtype): List<String> {
        return runBlocking { getSuggestionProvider(subtype).getListOfWords(subtype) }
    }

    fun getFrequencyForWord(subtype: Subtype, word: String): Double {
        return runBlocking { getSuggestionProvider(subtype).getFrequencyForWord(subtype, word) }
    }

    /** Resolves an exact raw phonetic buffer to its bundled canonical Telugu word. */
    fun resolvePhoneticAlias(subtype: Subtype, raw: String): String? {
        return latinLanguageProvider.resolveAlias(subtype.primaryLocale, raw)
    }

    /** Suspend variant of the glide interop API, safe to call from the pointer event coroutine. */
    suspend fun glideCandidates(
        subtype: Subtype,
        sequence: String,
        maxCandidateCount: Int,
    ): List<SuggestionCandidate> {
        return getSuggestionProvider(subtype).glideCandidates(subtype, sequence, maxCandidateCount)
    }

    private fun assembleCandidates() {
        runBlocking {
            val candidates = when {
                isSuggestionOn() -> {
                    val currentState = imeController.snapshotState()
                    val clipboardSuggestions = clipboardSuggestionProvider.suggest(
                        subtype = Subtype.DEFAULT,
                        content = currentState.content,
                        maxCandidateCount = 8,
                        allowPossiblyOffensive = !prefs.suggestion.blockPossiblyOffensive.get(),
                        isPrivateSession = currentState.flags.isIncognitoMode,
                    )
                    val nlpSuggestions = buildList {
                        internalSuggestionsGuard.withLock {
                            addAll(internalSuggestions.second)
                        }
                    }
                    // Clipboard matches are useful but must not hide ordinary word suggestions.
                    buildList {
                        val seen = mutableSetOf<String>()
                        for (candidate in clipboardSuggestions + nlpSuggestions) {
                            if (seen.add(candidate.text.toString().lowercase())) {
                                add(candidate)
                            }
                        }
                    }
                }
                else -> emptyList()
            }
            activeCandidates = candidates
            autoExpandCollapseSmartbarActions(candidates, NlpInlineAutofill.suggestions.value)
        }
    }

    fun autoExpandCollapseSmartbarActions(list1: List<*>?, list2: List<*>?) {
        if (!prefs.smartbar.enabled.get() || !prefs.smartbar.sharedActionsAutoExpandCollapse.get()) {
            return
        }
        // TODO: this is a mess and needs to be cleaned up in v0.5 with the NLP development
        /*if (keyboardManager.inputEventDispatcher.isRepeatableCodeLastDown()
            && !keyboardManager.inputEventDispatcher.isPressed(KeyCode.DELETE)
            && !keyboardManager.inputEventDispatcher.isPressed(KeyCode.FORWARD_DELETE)
            || keyboardManager.activeState.isActionsOverflowVisible
        ) {
            return // We do not auto switch if a repeatable action key was last pressed or if the actions overflow
                   // menu is visible to prevent annoying UI changes
        }*/
        val isSelection = imeController.snapshotState().content.selection.isNotCollapsed()
        val hasPhoneticRaw = imeController.phoneticLatinFlow.value.isNotEmpty()
        val isExpanded = (list1.isNullOrEmpty() && list2.isNullOrEmpty() && !hasPhoneticRaw) || isSelection
        if (isExpanded == lastAutoExpandedSmartbarActions) {
            return
        }
        lastAutoExpandedSmartbarActions = isExpanded
        scope.launch {
            prefs.smartbar.sharedActionsExpandWithAnimation.set(false)
            prefs.smartbar.sharedActionsExpanded.set(isExpanded)
        }
    }

    fun addToDebugOverlay(word: String, info: SpellingResult) {
        debugOverlaySuggestionsInfos.put(System.currentTimeMillis(), word to info)
        debugOverlayVersion.update { it + 1 }
    }

    fun clearDebugOverlay() {
        debugOverlaySuggestionsInfos.evictAll()
        debugOverlayVersion.update { it + 1 }
    }

    private class ProviderInstanceWrapper(val provider: NlpProvider) {
        private var isInstanceAlive = AtomicBoolean(false)

        suspend fun createIfNecessary() {
            if (!isInstanceAlive.getAndSet(true)) provider.create()
        }

        suspend fun preload(subtype: Subtype) {
            provider.preload(subtype)
        }

        suspend fun destroyIfNecessary() {
            if (isInstanceAlive.getAndSet(true)) provider.destroy()
        }
    }

    inner class ClipboardSuggestionProvider internal constructor(private val context: Context) : SuggestionProvider {
        private var lastClipboardItemId: Long = -1

        override val providerId = "org.florisboard.nlp.providers.clipboard"

        override suspend fun create() {
            // Do nothing
        }

        override suspend fun preload(subtype: Subtype) {
            // Do nothing
        }

        override suspend fun suggest(
            subtype: Subtype,
            content: K3Content,
            maxCandidateCount: Int,
            allowPossiblyOffensive: Boolean,
            isPrivateSession: Boolean,
        ): List<SuggestionCandidate> {
            val clipboardEnabled = prefs.clipboard.suggestionEnabled.get()
            val personalDataEnabled = prefs.suggestion.allowPersonalDataSuggestions.get()
            val contactsEnabled = personalDataEnabled && canReadContacts()
            val personalDataTypingEnabled = personalDataEnabled && clipboardEnabled
            if (isPrivateSession || (!clipboardEnabled && !contactsEnabled)) return emptyList()

            val now = System.currentTimeMillis()
            val timeoutMs = prefs.clipboard.suggestionTimeout.get() * 1000L
            val fullText = buildString {
                // TODO hack
                append(content.surroundingText.textBefore)
                append(content.surroundingText.textSelected)
                append(content.surroundingText.textAfter)
            }
            val typingToken = currentTypingToken(content)
            val nameQuery = currentNameQuery(content)

            // While typing (e.g. an email/phone/name prefix), suggest matching personal data from recent
            // clipboard items and (optionally) on-device contacts. Fully local; no network.
            if ((personalDataTypingEnabled || contactsEnabled) && (typingToken.length >= 2 || nameQuery.length >= 2)) {
                val matches = linkedSetOf<String>()
                val query = typingToken.lowercase()
                if (personalDataTypingEnabled) {
                    fun addMatchesFrom(item: ClipboardItem) {
                        if (item.type != ItemType.TEXT || item.isSensitive) return
                        if ((now - item.creationTimestampMs) >= timeoutMs) return
                        val text = item.stringRepresentation()
                        if (text.isBlank()) return
                        for (value in extractPersonalData(text)) {
                            val candidate = value.trim()
                            if (candidate.length < 2) continue
                            val lower = candidate.lowercase()
                            if (query.length >= 2 && lower.startsWith(query) && lower != query) {
                                matches.add(candidate)
                            }
                        }
                    }
                    clipboardManager.primaryClip?.let { addMatchesFrom(it) }
                    for (item in clipboardManager.currentHistory.all) {
                        addMatchesFrom(item)
                        if (matches.size >= maxCandidateCount) break
                    }
                }
                if (matches.size < maxCandidateCount && contactsEnabled) {
                    val contactQuery = when {
                        typingToken.length >= 2 -> typingToken
                        else -> nameQuery
                    }
                    for (value in contactSuggestions(contactQuery, maxCandidateCount - matches.size)) {
                        val v = value.trim()
                        if (v.isEmpty()) continue
                        if (matches.add(v) && matches.size >= maxCandidateCount) break
                    }
                }
                if (matches.isNotEmpty()) {
                    return matches.take(maxCandidateCount).map { value ->
                        ClipboardSuggestionCandidate(
                            clipboardItem = ClipboardItem.text(value),
                            sourceProvider = this@ClipboardSuggestionProvider,
                            context = context,
                        )
                    }
                }
            }

            if (!clipboardEnabled) return emptyList()
            val currentItem = validateClipboardItem(clipboardManager.primaryClip, lastClipboardItemId, fullText)
                ?: return emptyList()

            return buildList {
                if ((now - currentItem.creationTimestampMs) < timeoutMs) {
                    add(ClipboardSuggestionCandidate(currentItem, sourceProvider = this@ClipboardSuggestionProvider, context = context))
                    if (currentItem.isSensitive || !personalDataEnabled) {
                        return@buildList
                    }
                    if (currentItem.type == ItemType.TEXT) {
                        val itemText = currentItem.stringRepresentation()
                        val matches = buildList {
                            addAll(NetworkUtils.getEmailAddresses(itemText))
                            addAll(NetworkUtils.getUrls(itemText))
                            addAll(NetworkUtils.getPhoneNumbers(itemText))
                        }
                        matches.forEachIndexed { i, match ->
                            val isUniqueMatch = matches.subList(0, i).all { prevMatch ->
                                prevMatch.value != match.value && prevMatch.range.intersect(match.range).isEmpty()
                            }
                            if (match.value != itemText && isUniqueMatch) {
                                add(ClipboardSuggestionCandidate(
                                    clipboardItem = currentItem.copy(
                                        text = if (NetworkUtils.isPhoneNumber(match.value)) {
                                            normalizePhoneSuggestion(match.value)
                                        } else {
                                            match.value.trim()
                                        }
                                    ),
                                    sourceProvider = this@ClipboardSuggestionProvider,
                                    context = context,
                                ))
                            }
                        }
                    }
                }
            }
        }

        override suspend fun notifySuggestionAccepted(subtype: Subtype, candidate: SuggestionCandidate) {
            if (candidate is ClipboardSuggestionCandidate) {
                lastClipboardItemId = candidate.clipboardItem.id
                if (shouldLearnClipboardPersonalData(candidate)) {
                    val email = candidate.clipboardItem.text?.trim().orEmpty()
                    runCatching {
                        dev.patrickgold.florisboard.ime.dictionary.DictionaryManager.default()
                            .addWord(email, subtype.primaryLocale)
                    }
                }
            }
        }

        override suspend fun notifySuggestionReverted(subtype: Subtype, candidate: SuggestionCandidate) {
            // Do nothing
        }

        override suspend fun removeSuggestion(subtype: Subtype, candidate: SuggestionCandidate): Boolean {
            if (candidate is ClipboardSuggestionCandidate) {
                lastClipboardItemId = candidate.clipboardItem.id
                return true
            }
            return false
        }

        override suspend fun getListOfWords(subtype: Subtype): List<String> {
            return emptyList()
        }

        override suspend fun getFrequencyForWord(subtype: Subtype, word: String): Double {
            return 0.0
        }

        override suspend fun destroy() {
            // Do nothing
        }

        private fun currentTypingToken(content: K3Content): String {
            val composing = content.compositionText?.toString().orEmpty()
            if (composing.isNotEmpty()) return composing
            val before = content.surroundingText.textBefore.toString()
            return before.takeLastWhile { ch ->
                ch.isLetterOrDigit() || ch == '@' || ch == '.' || ch == '_' || ch == '-' || ch == '+' ||
                    ch == '\'' || ch == '(' || ch == ')'
            }.trimStart()
        }

        private fun currentNameQuery(content: K3Content): String {
            val composing = content.compositionText?.toString().orEmpty()
            val raw = if (composing.isNotEmpty()) composing else content.surroundingText.textBefore.toString()
            return raw.takeLastWhile { ch -> ch.isLetter() || ch == ' ' || ch == '\'' || ch == '.' }
                .trim()
                .takeLast(40)
        }

        private fun canReadContacts(): Boolean {
            if (!prefs.spelling.useContacts.get()) return false
            return context.checkSelfPermission(Manifest.permission.READ_CONTACTS) == PackageManager.PERMISSION_GRANTED
        }

        private fun contactSuggestions(query: String, maxCount: Int): List<String> {
            if (query.length < 2 || !canReadContacts()) return emptyList()
            val out = linkedSetOf<String>()
            val limit = maxCount.coerceAtMost(8)
            val safeQuery = query.replace("%", "").replace("_", "")
            val args = arrayOf("%$safeQuery%", "%$safeQuery%")
            val q = query.lowercase()
            runCatching {
                context.contentResolver.query(
                    ContactsContract.CommonDataKinds.Contactables.CONTENT_URI,
                    CONTACT_PROJECTION,
                    CONTACT_SELECTION,
                    args,
                    CONTACT_SORT,
                )?.use { cursor ->
                    val nameIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Contactables.DISPLAY_NAME_PRIMARY)
                    val dataIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Contactables.DATA)
                    val mimeIdx = cursor.getColumnIndex(ContactsContract.CommonDataKinds.Contactables.MIMETYPE)
                    while (cursor.moveToNext() && out.size < limit) {
                        val mime = if (mimeIdx >= 0) cursor.getString(mimeIdx).orEmpty() else ""
                        val name = if (nameIdx >= 0) cursor.getString(nameIdx)?.trim().orEmpty() else ""
                        val data = if (dataIdx >= 0) cursor.getString(dataIdx)?.trim().orEmpty() else ""
                        val candidate = when (mime) {
                            ContactsContract.CommonDataKinds.Email.CONTENT_ITEM_TYPE -> data
                            ContactsContract.CommonDataKinds.Phone.CONTENT_ITEM_TYPE -> normalizePhoneSuggestion(data)
                            ContactsContract.CommonDataKinds.StructuredPostal.CONTENT_ITEM_TYPE ->
                                data.replace('\n', ' ').replace(WHITESPACE_REGEX, " ").trim()
                            ContactsContract.CommonDataKinds.Website.CONTENT_ITEM_TYPE -> data
                            else -> name.ifBlank { data }
                        }.trim()
                        if (candidate.length < 2) continue
                        val lower = candidate.lowercase()
                        val nameLower = name.lowercase()
                        val nameMatches = nameLower.startsWith(q) || nameLower.split(WHITESPACE_REGEX).any { it.startsWith(q) }
                        val dataMatchesNameQuery = nameMatches || lower.contains(q)
                        if ((lower.startsWith(q) || lower.contains(q)) && lower != q) {
                            out.add(candidate)
                        } else if (dataMatchesNameQuery && data.isNotBlank() && mime in CONTACT_DATA_MIMES) {
                            out.add(candidate)
                        }
                    }
                }
            }
            return out.toList()
        }

        private fun normalizePhoneSuggestion(raw: String): String {
            val trimmed = raw.trim()
            if (trimmed.isEmpty()) return trimmed
            val hasPlus = trimmed.startsWith("+")
            val digits = trimmed.filter { it.isDigit() }
            if (digits.isEmpty()) return trimmed
            return if (hasPlus) "+$digits" else digits
        }

        private fun extractPersonalData(text: String): List<String> {
            val out = linkedSetOf<String>()
            for (match in NetworkUtils.getEmailAddresses(text)) {
                val value = match.value.trim()
                if (value.isNotBlank()) out.add(value)
            }
            for (match in NetworkUtils.getPhoneNumbers(text)) {
                val value = normalizePhoneSuggestion(match.value)
                if (value.isNotBlank()) out.add(value)
            }
            for (match in NetworkUtils.getUrls(text)) {
                val value = match.value.trim()
                if (value.isNotBlank()) out.add(value)
            }
            // Raw email-like / phone-like tokens that regex may miss in partial user-saved text.
            for (m in PERSONAL_TOKEN_REGEX.findAll(text)) {
                val v = m.value.trim()
                if (v.isNotBlank()) {
                    out.add(if (v.contains('@')) v else normalizePhoneSuggestion(v))
                }
            }
            // Common local handles/IDs (e.g. @name, UPI-like id) - local clipboard only, no network.
            for (m in PERSONAL_HANDLE_REGEX.findAll(text)) {
                val v = m.value.trim()
                if (v.isNotBlank()) out.add(v)
            }
            return out.toList()
        }

        private fun shouldLearnClipboardPersonalData(candidate: ClipboardSuggestionCandidate): Boolean {
            val personalDataEnabled = prefs.suggestion.allowPersonalDataSuggestions.get()
            val learnEmails = prefs.suggestion.learnEnteredEmails.get()
            if (!personalDataEnabled || !learnEmails) return false
            val text = candidate.clipboardItem.text?.trim().orEmpty()
            if (text.isEmpty()) return false
            return NetworkUtils.isEmailAddress(text) || NetworkUtils.getEmailAddresses(text).any { it.value.equals(text, ignoreCase = true) }
        }

        private fun validateClipboardItem(currentItem: ClipboardItem?, lastItemId: Long, contentText: String) =
            currentItem?.takeIf {
                // Check if already used
                it.id != lastItemId
                    // Check if content is empty
                    && contentText.isBlank()
                    // Check if clipboard content has any valid characters
                    && !currentItem.text.isNullOrBlank()
                    && !blankStrRegex.matches(currentItem.text)
            }
    }
}











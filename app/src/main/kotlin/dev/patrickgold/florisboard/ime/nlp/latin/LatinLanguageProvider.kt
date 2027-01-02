/*
 * Copyright (C) 2022-2025 The FlorisBoard Contributors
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

package dev.patrickgold.florisboard.ime.nlp.latin

import android.content.Context
import dev.patrickgold.florisboard.appContext
import dev.patrickgold.florisboard.ime.core.Subtype
import dev.patrickgold.florisboard.ime.dictionary.DictionaryManager
import dev.patrickgold.florisboard.ime.keyboard3.TeluguPhoneticTransliterator
import dev.patrickgold.florisboard.ime.nlp.SpellingProvider
import dev.patrickgold.florisboard.ime.nlp.SpellingResult
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.SuggestionProvider
import dev.patrickgold.florisboard.ime.nlp.WordSuggestionCandidate
import dev.patrickgold.florisboard.lib.FlorisLocale
import dev.patrickgold.florisboard.lib.devtools.flogDebug
import dev.patrickgold.florisboard.lib.lowercase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.florisboard.lib.android.readText
import org.k3lp.runtime.K3Content
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap
import kotlin.math.abs

/**
 * Latin script language provider which provides word suggestions, autocorrect candidates and spell checking
 * based on an on-device frequency dictionary (see the JSON assets in the `ime/dict` folder) and the user dictionary
 * databases managed by [DictionaryManager].
 *
 * All processing is done fully offline on the device.
 */
class LatinLanguageProvider(context: Context) : SpellingProvider, SuggestionProvider {
    companion object {
        // Default user ID used for all subtypes, unless otherwise specified.
        // See `ime/core/Subtype.kt` Line 210 and 211 for the default usage
        const val ProviderId = "org.florisboard.nlp.providers.latin"
        private const val INDIA_PLACES_ASSET = "ime/dict/en_in_places.json"

        private const val LONG_WORD_THRESHOLD = 5
        private const val MAX_EDIT_DISTANCE_SHORT = 1
        private const val MAX_EDIT_DISTANCE_LONG = 2
        private const val CONFIDENCE_DECAY_PER_DISTANCE = 0.25

        // Glides are noisier than typed input: a turn can be missed or an adjacent key crossed.
        // Allow a wider search, but decay confidence hard so an exact match always wins and
        // unrelated high-frequency words do not take over.
        private const val GLIDE_MAX_EDIT_DISTANCE_SHORT = 2
        private const val GLIDE_MAX_EDIT_DISTANCE_LONG = 3
        private const val GLIDE_CONFIDENCE_DECAY_PER_DISTANCE = 0.45

        // The bundled Telugu lexicon is much larger than the English sample dictionary. Prefix
        // lookups use a sorted index instead of scanning every entry on each keystroke.
        private const val MAX_PREFIX_RESULTS = 256
        private const val MAX_TRANSLIT_PREFIX_RESULTS = 64
        private const val MAX_FUZZY_PREFIX_SCAN = 2500
        private const val MAX_TOTAL_FUZZY_SCAN = 4500
        private const val MAX_FUZZY_RESULTS = 48
        private const val MIN_FUZZY_PREFIX_LENGTH = 3

        private const val DICT_ASSET_PATH = "ime/dict"

        private const val MAX_PLACE_PREFIX_CANDIDATES = 2
        private const val MIN_PLACE_PREFIX_LENGTH = 3

        // Unambiguous English contractions offered as high-ranked manual suggestions (never
        // auto-committed). Intentionally excludes ambiguous forms like "ill", "id", "were", "its".
        private val ENGLISH_CONTRACTIONS = mapOf(
            "im" to "I'm",
            "ive" to "I've",
            "dont" to "don't",
            "cant" to "can't",
            "wont" to "won't",
            "didnt" to "didn't",
            "doesnt" to "doesn't",
            "isnt" to "isn't",
            "arent" to "aren't",
            "wasnt" to "wasn't",
            "werent" to "weren't",
            "hasnt" to "hasn't",
            "havent" to "haven't",
            "hadnt" to "hadn't",
            "shouldnt" to "shouldn't",
            "wouldnt" to "wouldn't",
            "couldnt" to "couldn't",
            "youre" to "you're",
            "youve" to "you've",
            "youll" to "you'll",
            "youd" to "you'd",
            "theyre" to "they're",
            "theyve" to "they've",
            "theyll" to "they'll",
            "theyd" to "they'd",
            "weve" to "we've",
            "whats" to "what's",
            "thats" to "that's",
            "heres" to "here's",
            "theres" to "there's",
            "wheres" to "where's",
            "whos" to "who's",
            "lets" to "let's",
            "aint" to "ain't",
            "shes" to "she's",
            "whod" to "who'd",
            "wholl" to "who'll",
            "whatll" to "what'll",
            "thatll" to "that'll",
            "therell" to "there'll",
            "itll" to "it'll",
            "shouldve" to "should've",
            "wouldve" to "would've",
            "couldve" to "could've",
            "mustve" to "must've",
            "mightve" to "might've",
            "oclock" to "o'clock",
            "maam" to "ma'am",
            "yall" to "y'all",
        )

        // Common English misspellings (including low-frequency typos present in data.json such as
        // "definately" and "seperate"). Always offered as manual suggestions, never auto-committed.
        private val COMMON_EN_TYPOS = mapOf(
            "definately" to "definitely",
            "seperate" to "separate",
            "recieve" to "receive",
            "tommorow" to "tomorrow",
            "tomorow" to "tomorrow",
            "untill" to "until",
            "occured" to "occurred",
            "accomodate" to "accommodate",
            "beleive" to "believe",
            "buisness" to "business",
            "goverment" to "government",
            "enviroment" to "environment",
            "langauge" to "language",
            "mesage" to "message",
            "adress" to "address",
            "calender" to "calendar",
            "thier" to "their",
            "wierd" to "weird",
            "freind" to "friend",
            "suprise" to "surprise",
            "beggining" to "beginning",
            "necesary" to "necessary",
            "bcz" to "because",
            "becuase" to "because",
            "realy" to "really",
            "wich" to "which",
            "wether" to "whether",
            "mispelled" to "misspelled",
            "acheive" to "achieve",
            "embarass" to "embarrass",
            "existance" to "existence",
            "foriegn" to "foreign",
            "gratefull" to "grateful",
            "knowlege" to "knowledge",
            "millenium" to "millennium",
            "noticable" to "noticeable",
            "persistant" to "persistent",
            "posession" to "possession",
            "prefered" to "preferred",
            "publically" to "publicly",
            "recomend" to "recommend",
            "refered" to "referred",
            "rythm" to "rhythm",
            "sucessful" to "successful",
            "truely" to "truly",
            "writting" to "writing",
        )

        // data.json contains low-frequency typos (e.g. "teh"=155 vs "the"=255). Allow adjacent-swap
        // manual suggestions when the typed word is low-frequency and a swap is much more common.
        private const val EN_LOW_FREQ_TYPO_THRESHOLD = 165
        private const val EN_SWAP_FREQ_ADVANTAGE = 60

        // Curated offline conversational Telugu suggestions (supplementing te_aliases.json for
        // common everyday words that are missing or mapped to a less common homograph in the
        // bundled alias table). Never deletes existing bundled candidates.
        private val COMMON_TE_ALIASES: Map<String, List<String>> = mapOf(
            "bagunnava" to listOf("బాగున్నావా"),
            "bagunnara" to listOf("బాగున్నారా"),
            "unnava" to listOf("ఉన్నావా"),
            "malli" to listOf("మళ్లీ"),
            "anthe" to listOf("అంతే"),
            "paata" to listOf("పాట", "పాత"),
            "nela" to listOf("నెల"),
            "tanu" to listOf("తను"),
            "velli" to listOf("వెళ్లి"),
            "bhashalu" to listOf("భాషలు"),
            "sinimalalo" to listOf("సినిమాలలో"),
            "prantallo" to listOf("ప్రాంతాల్లో"),
            "undi" to listOf("ఉంది", "ఉండి"),
            "undhi" to listOf("ఉంది"),
            "chey" to listOf("చేయ్", "చేయి"),
            "cheyi" to listOf("చేయి"),
            "cheyyi" to listOf("చేయి"),
            "cheppandi" to listOf("చెప్పండి"),
            "chepandi" to listOf("చెప్పండి"),
            "cheppu" to listOf("చెప్పు"),
            "chepu" to listOf("చెప్పు"),
            "avunu" to listOf("అవును"),
            "kaadu" to listOf("కాదు"),
            "ledu" to listOf("లేదు"),
            "emi" to listOf("ఏమి"),
            "emiti" to listOf("ఏమిటి"),
            "enti" to listOf("ఏంటి"),
            "sarle" to listOf("సర్లే"),
            "sarele" to listOf("సరేలే"),
            "manam" to listOf("మనం"),
            "naaku" to listOf("నాకు"),
            "neeku" to listOf("నీకు"),
            "meeku" to listOf("మీకు"),
            "ekkada" to listOf("ఎక్కడ"),
            "eppudu" to listOf("ఎప్పుడు"),
            "enduku" to listOf("ఎందుకు"),
            "ela" to listOf("ఎలా"),
            "konchem" to listOf("కొంచెం"),
            "koncham" to listOf("కొంచెం"),
            "chala" to listOf("చాలా"),
            "chaala" to listOf("చాలా"),
            "tinnava" to listOf("తిన్నావా"),
            "tinnara" to listOf("తిన్నారా"),
            "thinna" to listOf("తిన్నా"),
            "velthunna" to listOf("వెళ్తున్నా"),
            "chestunna" to listOf("చేస్తున్నా"),
            "chesthunna" to listOf("చేస్తున్నా"),
            "vasthunna" to listOf("వస్తున్నా"),
            "vastunna" to listOf("వస్తున్నా"),
            "namaste" to listOf("నమస్తే"),
            "dhanyavadalu" to listOf("ధన్యవాదాలు"),
            "danyavadalu" to listOf("ధన్యవాదాలు"),
        )

        private val DEFAULT_DICTIONARY = Dictionary(emptyMap(), 255)
    }

    private data class PlaceEntry(val name: String, val lower: String)

    private val appContext by context.appContext()

    private val dictionaryManager: DictionaryManager? by lazy {
        runCatching { DictionaryManager.default() }.getOrNull()
    }

    private data class AliasCorrection(val alias: String, val word: String, val distance: Int)

    /** Sorted lookup for prefix completions without scanning the whole asset. */
    private class PrefixIndex<V>(entries: Map<String, V>) {
        private val sorted = TreeMap<String, V>().apply { putAll(entries) }

        fun get(key: String): V? = sorted[key]

        fun withPrefix(prefix: String, limit: Int): Sequence<Map.Entry<String, V>> {
            if (prefix.isEmpty() || limit <= 0) return emptySequence()
            return sorted.tailMap(prefix, true).entries.asSequence()
                .takeWhile { it.key.startsWith(prefix) }
                .take(limit)
        }
    }

    private class Dictionary(val words: Map<String, Int>, val maxFrequency: Int) {
        val prefixes = PrefixIndex(words)
        val wordsByLength: Map<Int, List<String>> = words.keys.groupBy { it.length }
    }

    /** Romanized aliases with forward, reverse and prefix indexes. */
    private class AliasIndex(entries: Map<String, String>) {
        val aliases: Map<String, String> = entries
        val prefixes = PrefixIndex(entries)
        val byWord: Map<String, List<String>> = entries.entries.groupBy({ it.value }) { it.key }
    }

    // Frequency dictionaries, indexed by language code. Loaded lazily per language on preload or first lookup.
    private val dictionaries = ConcurrentHashMap<String, Dictionary>()
    private val wordDataSerializer = MapSerializer(String.serializer(), Int.serializer())

    // Romanized aliases for the Telugu phonetic layout: raw Latin word -> canonical Telugu word.
    private val aliasDictionaries = ConcurrentHashMap<String, AliasIndex>()
    private val aliasDataSerializer = MapSerializer(String.serializer(), String.serializer())
    private val placeNames by lazy { loadIndiaPlaceNames() }

    override val providerId = ProviderId

    override suspend fun create() {
        // Here we initialize our provider, set up all things which are not language dependent.
    }

    private fun loadDictionary(language: String): Dictionary {
        // Prefer a language specific dictionary asset, fall back to the bundled English test dictionary.
        val assetName = "$DICT_ASSET_PATH/$language.json"
        return runCatching {
            val rawData = appContext.assets.readText(assetName)
            val jsonData = Json.decodeFromString(wordDataSerializer, rawData)
            Dictionary(jsonData, jsonData.values.maxOrNull() ?: 255)
        }.getOrElse {
            if (language == "en") {
                runCatching {
                    val rawData = appContext.assets.readText("$DICT_ASSET_PATH/data.json")
                    val jsonData = Json.decodeFromString(wordDataSerializer, rawData)
                    Dictionary(jsonData, jsonData.values.maxOrNull() ?: 255)
                }.getOrDefault(DEFAULT_DICTIONARY)
            } else {
                DEFAULT_DICTIONARY
            }
        }
    }

    private fun getDictionary(language: String): Dictionary {
        return dictionaries.computeIfAbsent(language) { loadDictionary(it) }
    }

    private fun loadAliases(language: String): AliasIndex {
        return runCatching {
            val rawData = appContext.assets.readText("$DICT_ASSET_PATH/${language}_aliases.json")
            AliasIndex(Json.decodeFromString(aliasDataSerializer, rawData))
        }.getOrDefault(AliasIndex(emptyMap()))
    }

    private fun getAliasIndex(language: String): AliasIndex {
        return aliasDictionaries.computeIfAbsent(language) { loadAliases(it) }
    }

    /**
     * Checks whether [word] is a plausible completion of the raw [input]. Direct prefix matches
     * cover native Telugu; alias matches cover the phonetic layout, where the user types Latin but
     * the suggestion candidate is Telugu. The AI provider uses this to avoid injecting contextually
     * likely words that have nothing to do with the current keystrokes.
     */
    fun isCandidateRelevantForInput(locale: FlorisLocale, word: String, input: String): Boolean {
        val typed = input.lowercase(locale)
        if (typed.isEmpty()) return false
        if (word.startsWith(typed)) return true
        if (!typed.all { it in 'a'..'z' || it == '\'' }) return false

        val index = getAliasIndex(locale.language)
        for (alias in index.byWord[word].orEmpty()) {
            if (alias.startsWith(typed) || typed.startsWith(alias)) return true
            if (sharedPrefixLength(alias, typed) >= 6) return true
        }
        if (locale.language == "te") {
            val translit = TeluguPhoneticTransliterator.transliterate(typed)
            if (translit.isNotEmpty() && word.startsWith(translit)) return true
        }
        return false
    }

    /**
     * Checks whether [word] is the direct result of the exact typed input, either as a dictionary
     * word or as a romanized alias. The contextual provider uses this to avoid demoting a word the
     * user explicitly typed in favor of a merely likely word from the local n-gram model.
     */
    fun isExactInputMatch(locale: FlorisLocale, word: String, input: String): Boolean {
        val typed = input.lowercase(locale)
        if (typed.isEmpty()) return false
        val normalizedWord = word.lowercase(locale)
        if (normalizedWord == typed && isKnownWord(typed, locale)) return true
        if (locale.language == "en" && ENGLISH_CONTRACTIONS[typed]?.lowercase(locale) == normalizedWord) return true
        if (!typed.all { it in 'a'..'z' || it == '\'' }) return false
        if (locale.language == "te" && COMMON_TE_ALIASES[typed]?.any { it.lowercase(locale) == normalizedWord } == true) {
            return true
        }
        return getAliasIndex(locale.language).aliases[typed]?.lowercase(locale) == normalizedWord
    }

    private fun aliasLookupKeys(raw: String): List<String> {
        val base = raw.lowercase()
        val out = linkedSetOf(base)
        fun add(value: String) {
            if (value.isNotEmpty()) out.add(value)
        }
        val folded = base
            .replace("aa", "a")
            .replace("ee", "i")
            .replace("ii", "i")
            .replace("oo", "u")
            .replace("uu", "u")
            .replace("ou", "u")
        add(folded)
        // Common Telugu/Tenglish spelling variants: w<->v, ai<->ay/ayi, leading ye->e, cch->ch, yy->y.
        if ('w' in base) {
            add(base.replace('w', 'v'))
            add(folded.replace('w', 'v'))
        }
        if ("ai" in base) {
            add(base.replace("ai", "ay"))
            add(base.replace("ai", "ayi"))
        }
        if ("ay" in base) add(base.replace("ay", "ai"))
        if (base.startsWith("ye") && base.length > 2) {
            add(base.drop(1))
            if (folded.startsWith("ye") && folded.length > 2) add(folded.drop(1))
        }
        if ("cch" in base) add(base.replace("cch", "ch"))
        if ("chh" in base) add(base.replace("chh", "ch"))
        if ("yy" in base) add(base.replace("yy", "y"))
        if (base.endsWith("ey") && base.length > 2) add(base.dropLast(1))
        if (base.startsWith("vu")) add("u" + base.drop(2))
        if (folded.startsWith("vu")) add("u" + folded.drop(2))
        if (base.startsWith("vo")) add("o" + base.drop(2))
        add(base.replace("iy", "i"))
        add(folded.replace("iy", "i"))
        // Common typed Telugu endings: "aithe/iyte" style.
        if (base.endsWith("te") && base.length > 2) add(base.dropLast(2) + "the")
        if (base.endsWith("ti") && base.length > 2) add(base.dropLast(2) + "di")
        if (base.endsWith("di") && base.length > 2) add(base.dropLast(2) + "ti")
        // Common progressive-verb spelling variants.
        if ("thunn" in base) add(base.replace("thunn", "tunn"))
        if ("dunn" in base) add(base.replace("dunn", "tunn"))
        if ("tunn" in base) { add(base.replace("tunn", "thunn")); add(base.replace("tunn", "dunn")) }
        // Fallback unaspirated form for common aspirated/unaspirated confusion (e.g. "bhagunna"/"bagunna").
        val unaspirated = folded
            .replace("bh", "b")
            .replace("dh", "d")
            .replace("gh", "g")
            .replace("kh", "k")
            .replace("ph", "p")
            .replace("th", "t")
        add(unaspirated)
        // Common missing aspiration on leading 'd' (e.g. "danyavadalu" -> "dhanyavadalu").
        if (folded.startsWith("d") && !folded.startsWith("dh") && folded.length > 2) {
            add("dh" + folded.drop(1))
        }
        return out.toList()
    }

    /**
     * Resolves an exact raw Latin buffer to its canonical Telugu word. The keyboard uses this
     * while composing so a known word is displayed correctly before the user taps a candidate.
     */
    fun resolveAlias(locale: FlorisLocale, input: String): String? {
        val typed = input.lowercase(locale)
        if (typed.isEmpty() || !typed.all { it in 'a'..'z' || it == '\'' }) return null
        // Do not load a large asset on the keyboard thread. Preload populates this map; until then
        // the rule-based transliterator is used and suggestions still work once preload completes.
        val aliases = aliasDictionaries[locale.language]?.aliases ?: return null
        for (key in aliasLookupKeys(typed)) {
            val match = aliases[key]
            if (match != null) return match
        }
        return null
    }

    override suspend fun preload(subtype: Subtype) = withContext(Dispatchers.IO) {
        val language = subtype.primaryLocale.language
        getDictionary(language)
        getAliasIndex(language)
        placeNames
        Unit
    }

    override suspend fun spell(
        subtype: Subtype,
        word: String,
        precedingWords: List<String>,
        followingWords: List<String>,
        maxSuggestionCount: Int,
        allowPossiblyOffensive: Boolean,
        isPrivateSession: Boolean,
    ): SpellingResult {
        val locale = subtype.primaryLocale
        val wordLowercase = word.lowercase(locale)

        // Words without any letters (numbers, symbols) are always considered valid.
        if (wordLowercase.isEmpty() || !wordLowercase.any { it.isLetter() }) {
            return SpellingResult.validWord()
        }

        val isKnownWord = isKnownWord(wordLowercase, locale)
        if (isKnownWord) {
            return SpellingResult.validWord()
        }

        val corrections = findCorrections(wordLowercase, locale, maxSuggestionCount)
        return if (corrections.isNotEmpty()) {
            // Use grammar error if the algorithm can detect this. On Android 11 and lower grammar errors are visually
            // marked as typos due to a lack of support
            SpellingResult.typo(corrections.toTypedArray(), isHighConfidenceResult = corrections.firstOrNull()?.let {
                computeConfidence(it, wordLowercase, locale) > 0.8
            } == true)
        } else {
            // The word is unknown and no close corrections exist: do not flag it as a typo to avoid underlining
            // proper nouns and other novel words.
            SpellingResult.validWord()
        }
    }

    override suspend fun suggest(
        subtype: Subtype,
        content: K3Content,
        maxCandidateCount: Int,
        allowPossiblyOffensive: Boolean,
        isPrivateSession: Boolean,
    ): List<SuggestionCandidate> = withContext(Dispatchers.IO) {
        val locale = subtype.primaryLocale
        // Some editors disable composing (browser search fields, launcher search, etc.), so the
        // K3 composition is empty even though the user is typing a word. Derive the current word
        // from the surrounding text in that case so suggestions keep working in those apps.
        val compositionFromK3 = content.compositionText?.toString().orEmpty()
        val rawCompositionText = compositionFromK3.ifEmpty {
            content.surroundingText.textBefore.toString().takeLastWhile { it.isLetterOrDigit() || it == '\'' }
        }
        val composingWord = rawCompositionText.lowercase(locale)

        if (composingWord.isEmpty() || !composingWord.any { it.isLetter() }) {
            return@withContext emptyList()
        }

        val placeSuggestions = suggestIndiaPlaces(composingWord, maxCandidateCount)

        val dictionary = getDictionary(locale.language)
        if (dictionary.words.isEmpty()) {
            return@withContext placeSuggestions
        }

        val typedWordIsKnown = isKnownWord(composingWord, locale)

        // Ranked candidate text -> confidence map.
        val candidates = mutableMapOf<String, Double>()
        val autoCommitCorrections = mutableSetOf<String>()
        // Words that came from a Romanized alias. Their raw Latin input is stored alongside the
        // accepted word so phonetic learning can recall it later.
        val aliasInputWords = mutableSetOf<String>()

        // Keep the exact typed word available. Without this, typing a complete known word could
        // show only longer extensions and corrections, making the suggestions feel wrong.
        if (typedWordIsKnown) {
            val frequency = dictionary.words[composingWord] ?: 255
            candidates[composingWord] = maxOf(computeBaseConfidence(frequency, dictionary), 0.98)
        }
        // Common English standalone "i" should become "I".
        if (locale.language == "en" && composingWord == "i") {
            candidates["i"] = maxOf(candidates.getOrDefault("i", 0.0), 0.99)
            autoCommitCorrections.add("i")
        }
        // Unambiguous English contractions (e.g. "dont" -> "don't", "im" -> "I'm") as manual suggestions.
        val contractionDisplay = if (locale.language == "en") ENGLISH_CONTRACTIONS[composingWord] else null
        if (contractionDisplay != null) {
            val key = contractionDisplay.lowercase(locale)
            candidates[key] = maxOf(candidates.getOrDefault(key, 0.0), 0.985)
        }
        // Common English misspellings (manual suggestions only, never auto-committed). Also catches
        // typos that happen to be present as low-frequency entries in data.json.
        if (locale.language == "en") {
            COMMON_EN_TYPOS[composingWord]?.let { correction ->
                candidates[correction] = maxOf(candidates.getOrDefault(correction, 0.0), 0.985)
            }
        }

        val isLatinInput = composingWord.all { it in 'a'..'z' || it == '\'' }
        val dictionaryIsLatin = dictionary.words.keys.firstOrNull()?.firstOrNull()?.let { it in 'a'..'z' } ?: true

        // 1. Close corrections, only relevant if the typed word is unknown so far.
        if (!typedWordIsKnown && (isLatinInput == dictionaryIsLatin)) {
            for (correction in findCorrections(composingWord, locale, maxCandidateCount)) {
                val confidence = computeConfidence(correction, composingWord, locale)
                candidates.getOrPut(correction) { confidence }
                // Keep close corrections as manual suggestions only. Auto-replacing unknown Latin
                // words is harmful when users type non-English words on an English keyboard.
            }
            // Handle common adjacent-letter swaps such as "teh" -> "the", which Levenshtein
            // distance alone scores as two edits and would otherwise miss. Keep them as manual
            // suggestions only; auto-replacing unknown Latin words breaks non-English typing.
            for (index in 0 until composingWord.length - 1) {
                val chars = composingWord.toCharArray()
                val swapped = chars[index]
                chars[index] = chars[index + 1]
                chars[index + 1] = swapped
                val correction = String(chars)
                if (correction == composingWord || !isKnownWord(correction, locale)) continue
                val confidence = maxOf(computeConfidence(correction, composingWord, locale), 0.97)
                candidates[correction] = maxOf(candidates.getOrDefault(correction, 0.0), confidence)
            }
        } else if (locale.language == "en" && isLatinInput) {
            // Even when present in data.json, some typos ("teh", "recieve") sit at low frequency.
            // Offer a much higher-frequency adjacent-letter swap as a manual suggestion.
            val typedFreq = dictionary.words[composingWord]
            if (typedFreq != null && typedFreq <= EN_LOW_FREQ_TYPO_THRESHOLD) {
                for (index in 0 until composingWord.length - 1) {
                    val chars = composingWord.toCharArray()
                    val swapped = chars[index]
                    chars[index] = chars[index + 1]
                    chars[index + 1] = swapped
                    val correction = String(chars)
                    if (correction == composingWord) continue
                    val swapFreq = dictionary.words[correction] ?: continue
                    if (swapFreq >= typedFreq + EN_SWAP_FREQ_ADVANTAGE) {
                        candidates[correction] = maxOf(candidates.getOrDefault(correction, 0.0), 0.985)
                    }
                }
            }
        }

        // 2. Prefix completions of the currently typed word. Strongly prefer completions close in
        // length so "swi" offers swim/swift/swipe before much longer high-frequency words such as
        // "switzerland" or "swimming". Use squared frequency weighting so everyday words clearly
        // beat obscure low-frequency entries (data.json frequencies are compressed to 128..255).
        // Skip the Latin prefix scan when the dictionary is non-Latin (e.g. te.json): it always
        // returns empty for phonetic Latin input.
        if (isLatinInput == dictionaryIsLatin) {
            for ((word, frequency) in dictionary.prefixes.withPrefix(composingWord, MAX_PREFIX_RESULTS)) {
                if (word.length == composingWord.length) continue
                val freqWeight = computeBaseConfidence(frequency, dictionary).let { it * it }
                candidates.getOrPut(word) {
                    freqWeight * prefixProximity(word.length - composingWord.length)
                }
            }
        }

        // 3. Romanized aliases used by the Telugu phonetic layout. The editor shows transliterated
        // Telugu, but the suggestion query is the raw Latin word the user typed.
        val aliasIndex = getAliasIndex(locale.language)
        if (aliasIndex.aliases.isNotEmpty() && isLatinInput) {
            val lookupKeys = aliasLookupKeys(composingWord)
            val defaultExactFreq = dictionary.maxFrequency.takeIf { it > 0 } ?: 255
            val defaultPartialFreq = (defaultExactFreq / 2).coerceAtLeast(1)
            var exactAliasFound = false
            if (locale.language == "te") {
                for ((index, key) in lookupKeys.withIndex()) {
                    val curatedList = COMMON_TE_ALIASES[key] ?: continue
                    val curatedBoost = if (index == 0) 0.996 else 0.986
                    for ((rank, word) in curatedList.withIndex()) {
                        candidates[word] = maxOf(
                            candidates.getOrDefault(word, 0.0),
                            (curatedBoost - rank * 0.002).coerceAtLeast(0.95),
                        )
                        aliasInputWords.add(word)
                        exactAliasFound = true
                    }
                }
            }
            for ((index, key) in lookupKeys.withIndex()) {
                val word = aliasIndex.aliases[key] ?: continue
                val frequency = dictionary.words[word] ?: defaultExactFreq
                val exactBoost = if (index == 0) 0.995 else 0.985
                candidates[word] = maxOf(
                    candidates.getOrDefault(word, 0.0),
                    maxOf(computeBaseConfidence(frequency, dictionary), exactBoost),
                )
                aliasInputWords.add(word)
                exactAliasFound = true
            }
            // Direct rule-based transliteration fallback unlocks te.json words that have no entry
            // in te_aliases.json (e.g. inflected forms and ~1,800 unaliased high-frequency words).
            if (locale.language == "te") {
                val translit = TeluguPhoneticTransliterator.transliterate(composingWord)
                if (translit.isNotEmpty() && translit != composingWord) {
                    dictionary.words[translit]?.let { frequency ->
                        candidates[translit] = maxOf(
                            candidates.getOrDefault(translit, 0.0),
                            maxOf(computeBaseConfidence(frequency, dictionary), 0.99),
                        )
                        aliasInputWords.add(translit)
                        exactAliasFound = true
                    }
                    for ((word, frequency) in dictionary.prefixes.withPrefix(translit, MAX_TRANSLIT_PREFIX_RESULTS)) {
                        if (word == translit) continue
                        candidates[word] = maxOf(
                            candidates.getOrDefault(word, 0.0),
                            computeBaseConfidence(frequency, dictionary) *
                                prefixProximity(word.length - translit.length),
                        )
                        aliasInputWords.add(word)
                    }
                }
            }
            val prefixKeys = lookupKeys.take(3)
            for (key in prefixKeys) {
                for ((alias, word) in aliasIndex.prefixes.withPrefix(key, MAX_PREFIX_RESULTS)) {
                    if (alias.length == key.length) continue
                    val frequency = dictionary.words[word] ?: defaultPartialFreq
                    candidates[word] = maxOf(
                        candidates.getOrDefault(word, 0.0),
                        computeBaseConfidence(frequency, dictionary) *
                            prefixProximity(alias.length - key.length),
                    )
                    aliasInputWords.add(word)
                }
            }
            // Long words are often typed with one natural spelling mistake or a shorter vowel.
            // Run fuzzy alias search only when exact/prefix matches have not already filled the
            // bar, and cap to the top 2 normalized keys to keep Telugu typing snappy.
            val shouldRunFuzzyAlias = composingWord.length >= 3 &&
                !(exactAliasFound && candidates.size >= 8) &&
                candidates.size < maxCandidateCount
            if (shouldRunFuzzyAlias) {
                val maxDist = if (composingWord.length >= 7) 2 else 1
                for (key in prefixKeys.take(2)) {
                    for (correction in findAliasCorrections(key, aliasIndex, maxDist)) {
                        val frequency = dictionary.words[correction.word] ?: defaultPartialFreq
                        val confidence = computeBaseConfidence(frequency, dictionary) *
                            (1.0 - CONFIDENCE_DECAY_PER_DISTANCE * correction.distance)
                        if (confidence > 0.1) {
                            candidates[correction.word] =
                                maxOf(candidates.getOrDefault(correction.word, 0.0), confidence)
                            aliasInputWords.add(correction.word)
                        }
                    }
                }
            }
        }

        // 4. User dictionary matches (own learned words take precedence over frequency dictionary entries).
        for (userCandidate in queryUserDictionary(composingWord, locale)) {
            val userWord = userCandidate.text.toString().lowercase(locale)
            candidates[userWord] = maxOf(candidates.getOrDefault(userWord, 0.0), userCandidate.confidence)
        }

        // Always keep the exact typed word visible. This prevents non-English words typed on an
        // English keyboard from being hidden by close dictionary corrections, and lets the user
        // pick their original word intentionally.
        if (isLatinInput) {
            candidates.getOrPut(composingWord) { if (typedWordIsKnown) 0.98 else 0.96 }
        }
        // Telugu phonetic: allow intentionally typing an English/mixed term as raw Latin.
        // Show it as a manual candidate (not auto-commit) when the buffer is unknown.
        if (locale.language == "te" && isLatinInput && composingWord.length >= 3 && !typedWordIsKnown) {
            candidates.getOrPut(composingWord) { 0.94 }
        }

        // Integrate place names by confidence instead of unconditionally taking the top slots.
        val displayByLower = mutableMapOf<String, String>()
        for (place in placeSuggestions) {
            val text = place.text.toString()
            val key = text.lowercase(locale)
            displayByLower.putIfAbsent(key, text)
            candidates[key] = maxOf(candidates.getOrDefault(key, 0.0), place.confidence)
        }

        buildList {
            val seen = mutableSetOf<String>()
            val ranked = candidates.entries
                .sortedByDescending { it.value }
                .map { (word, confidence) ->
                    val displayText = when {
                        locale.language == "en" && composingWord == "i" && word == "i" -> "I"
                        contractionDisplay != null && word == contractionDisplay.lowercase(locale) ->
                            adaptContractionCase(contractionDisplay, rawCompositionText)
                        word in displayByLower -> displayByLower.getValue(word)
                        else -> adaptCase(word, rawCompositionText)
                    }
                    WordSuggestionCandidate(
                        text = displayText,
                        confidence = confidence,
                        // Only high-confidence one-edit corrections may be applied silently, and only
                        // when the auto-correct preference is enabled at the commit site.
                        isEligibleForAutoCommit = word in autoCommitCorrections,
                        autocorrectInput = when {
                            word in autoCommitCorrections || word in aliasInputWords -> composingWord
                            // Learned phonetic words may come back through the user dictionary instead
                            // of the bundled alias table; keep their raw input for future learning.
                            locale.language == "te" && isLatinInput && word.any { it.code > 127 } -> composingWord
                            else -> null
                        },
                        // We set ourselves as the source provider so we can get notify events for our candidate
                        sourceProvider = this@LatinLanguageProvider,
                    )
                }
            for (candidate in ranked) {
                if (seen.add(candidate.text.toString().lowercase(locale))) {
                    add(candidate)
                }
                if (size >= maxCandidateCount) break
            }
        }
    }

    override suspend fun notifySuggestionAccepted(subtype: Subtype, candidate: SuggestionCandidate) {
        // Learn only the final word the user chose. The raw typed buffer and surrounding text are
        // never stored, uploaded, or used for training. For Telugu phonetic input the candidate
        // carries the raw Latin keystrokes as a shortcut, so it can be suggested again next time.
        if (candidate is WordSuggestionCandidate) {
            val locale = subtype.primaryLocale
            val word = candidate.text.toString()
            val shortcut = candidate.autocorrectInput?.takeIf {
                locale.language == "te" && it.any { char -> char in 'a'..'z' }
            }
            runCatching { dictionaryManager?.learnWord(word, locale, shortcut) }
        }
        // We can use flogDebug, flogInfo, flogWarning and flogError for debug logging, which is a wrapper for Logcat
        flogDebug { candidate.toString() }
    }

    override suspend fun notifySuggestionReverted(subtype: Subtype, candidate: SuggestionCandidate) {
        flogDebug { candidate.toString() }
    }

    override suspend fun removeSuggestion(subtype: Subtype, candidate: SuggestionCandidate): Boolean {
        flogDebug { candidate.toString() }
        return false
    }

    override suspend fun getListOfWords(subtype: Subtype): List<String> {
        return getDictionary(subtype.primaryLocale.language).words.keys.toList()
    }

    override suspend fun getFrequencyForWord(subtype: Subtype, word: String): Double {
        val dictionary = getDictionary(subtype.primaryLocale.language)
        val maxFreq = (dictionary.maxFrequency.takeIf { it > 0 } ?: 255).toDouble()
        return dictionary.words.getOrDefault(word.lowercase(subtype.primaryLocale), 0) / maxFreq
    }

    override suspend fun glideCandidates(
        subtype: Subtype,
        sequence: String,
        maxCandidateCount: Int,
    ): List<SuggestionCandidate> = withContext(Dispatchers.IO) {
        if (maxCandidateCount <= 0) return@withContext emptyList()
        val locale = subtype.primaryLocale
        // A glide visits each key once even when the intended word contains double letters.
        val typed = collapseRepeats(sequence.lowercase(locale))
        if (typed.length < 2) return@withContext emptyList()

        val dictionary = getDictionary(locale.language)
        if (dictionary.words.isEmpty()) return@withContext emptyList()
        val maxDistance = if (typed.length <= LONG_WORD_THRESHOLD) {
            GLIDE_MAX_EDIT_DISTANCE_SHORT
        } else {
            GLIDE_MAX_EDIT_DISTANCE_LONG
        }
        val candidates = mutableMapOf<String, Double>()

        // An exact sequence match must win, even if a longer high-frequency word sits one edit away.
        dictionary.words[typed]?.let { frequency ->
            candidates[typed] = maxOf(computeBaseConfidence(frequency, dictionary), 0.95)
        }
        val glideBufLen = typed.length + maxDistance + 2
        val prevBuf = IntArray(glideBufLen)
        val currBuf = IntArray(glideBufLen)
        val minLen = (typed.length - maxDistance).coerceAtLeast(1)
        val maxLen = typed.length + maxDistance
        for (len in minLen..maxLen) {
            val bucket = dictionary.wordsByLength[len] ?: continue
            for (word in bucket) {
                if (word == typed) continue
                val prefix = sharedPrefixLength(word, typed)
                if (word.firstOrNull() != typed.firstOrNull() && prefix < 2) continue
                val distance = boundedLevenshteinDistance(typed, word, maxDistance, prevBuf, currBuf) ?: continue
                val frequency = dictionary.words[word] ?: continue
                val confidence = computeBaseConfidence(frequency, dictionary) *
                    (1.0 - GLIDE_CONFIDENCE_DECAY_PER_DISTANCE * distance) *
                    (1.0 + 0.05 * prefix)
                candidates[word] = maxOf(candidates.getOrDefault(word, 0.0), confidence.coerceIn(0.01, 1.0))
            }
        }

        // Telugu phonetic glides produce raw Latin sequences; aliases map them to canonical Telugu words.
        val aliasIndex = getAliasIndex(locale.language)
        if (aliasIndex.aliases.isNotEmpty() && typed.all { it in 'a'..'z' || it == '\'' }) {
            aliasIndex.aliases[typed]?.let { word ->
                val frequency = dictionary.words[word] ?: 255
                candidates[word] = maxOf(
                    candidates.getOrDefault(word, 0.0),
                    maxOf(computeBaseConfidence(frequency, dictionary), 0.99),
                )
            }
            for (correction in findAliasCorrections(typed, aliasIndex, maxDistance)) {
                val prefix = sharedPrefixLength(correction.alias, typed)
                val frequency = dictionary.words[correction.word] ?: 128
                val confidence = computeBaseConfidence(frequency, dictionary) *
                    (1.0 - GLIDE_CONFIDENCE_DECAY_PER_DISTANCE * correction.distance) *
                    (1.0 + 0.05 * prefix)
                candidates[correction.word] =
                    maxOf(candidates.getOrDefault(correction.word, 0.0), confidence.coerceIn(0.01, 1.0))
            }
        }

        for (userCandidate in queryUserDictionary(typed, locale)) {
            val userWord = userCandidate.text.toString()
            if (userWord.isBlank()) continue
            candidates[userWord] = maxOf(candidates.getOrDefault(userWord, 0.0), userCandidate.confidence)
        }

        candidates.toList()
            .sortedWith(compareByDescending<Pair<String, Double>> { it.second }.thenBy { it.first.length })
            .take(maxCandidateCount)
            .map { (word, confidence) ->
                WordSuggestionCandidate(
                    text = word,
                    confidence = confidence,
                    isEligibleForAutoCommit = false,
                    sourceProvider = this@LatinLanguageProvider,
                )
            }
    }

    override suspend fun destroy() {
        // Here we have the chance to de-allocate memory and finish our work. However this might never be called if
        // the app process is killed (which will most likely always be the case).
    }

    /**
     * Finds close romanized aliases by searching progressively shorter prefixes. This keeps long
     * Telugu words correctable without comparing the typed word to every alias in the asset.
     */
    private fun findAliasCorrections(
        typed: String,
        index: AliasIndex,
        maxDistance: Int,
    ): List<AliasCorrection> {
        val found = mutableListOf<AliasCorrection>()
        val seenAliases = HashSet<String>()
        val shortestPrefix = minOf(MIN_FUZZY_PREFIX_LENGTH, typed.length)
        val bufLen = typed.length + maxDistance + 2
        val prevBuf = IntArray(bufLen)
        val currBuf = IntArray(bufLen)
        var totalScanned = 0

        for (prefixLength in typed.length - 1 downTo shortestPrefix) {
            val prefix = typed.take(prefixLength)
            for ((alias, word) in index.prefixes.withPrefix(prefix, MAX_FUZZY_PREFIX_SCAN)) {
                if (++totalScanned > MAX_TOTAL_FUZZY_SCAN) break
                if (!seenAliases.add(alias)) continue
                if (abs(alias.length - typed.length) > maxDistance) continue
                val distance = boundedLevenshteinDistance(typed, alias, maxDistance, prevBuf, currBuf) ?: continue
                if (distance > 0) {
                    found.add(AliasCorrection(alias, word, distance))
                }
            }
            if (totalScanned > MAX_TOTAL_FUZZY_SCAN) break
        }

        return found
            .sortedWith(compareBy<AliasCorrection> { it.distance }.thenBy { it.alias.length })
            .take(MAX_FUZZY_RESULTS)
    }

    private fun sharedPrefixLength(a: String, b: String): Int {
        val limit = minOf(a.length, b.length)
        var index = 0
        while (index < limit && a[index] == b[index]) {
            index++
        }
        return index
    }

    private fun collapseRepeats(input: String): String {
        if (input.length < 2) return input
        val builder = StringBuilder(input.length)
        var previous = '\u0000'
        var hasPrevious = false
        for (char in input) {
            if (!hasPrevious || char != previous) {
                builder.append(char)
                previous = char
                hasPrevious = true
            }
        }
        return builder.toString()
    }

    private fun isKnownWord(wordLowercase: String, locale: FlorisLocale): Boolean {
        val dictionary = getDictionary(locale.language)
        if (dictionary.words.containsKey(wordLowercase)) {
            return true
        }
        val userDictSpell = runCatching { dictionaryManager?.spell(wordLowercase, locale) }.getOrDefault(false)
        return userDictSpell == true
    }

    private fun queryUserDictionary(wordLowercase: String, locale: FlorisLocale): List<SuggestionCandidate> {
        return runCatching { dictionaryManager?.queryUserDictionary(wordLowercase, locale) }.getOrNull().orEmpty()
    }

    private fun findCorrections(word: String, locale: FlorisLocale, maxCount: Int): List<String> {
        if (word.length < 2) {
            return emptyList()
        }
        val dictionary = getDictionary(locale.language)
        if (dictionary.words.isEmpty()) {
            return emptyList()
        }
        val maxDistance = if (word.length <= LONG_WORD_THRESHOLD) MAX_EDIT_DISTANCE_SHORT else MAX_EDIT_DISTANCE_LONG

        val bufLen = word.length + maxDistance + 2
        val prevBuf = IntArray(bufLen)
        val currBuf = IntArray(bufLen)
        val minLen = (word.length - maxDistance).coerceAtLeast(1)
        val maxLen = word.length + maxDistance

        val corrections = mutableListOf<Pair<String, Int>>()
        for (len in minLen..maxLen) {
            val bucket = dictionary.wordsByLength[len] ?: continue
            for (candidate in bucket) {
                if (candidate == word) continue
                val distance = boundedLevenshteinDistance(word, candidate, maxDistance, prevBuf, currBuf)
                if (distance != null) {
                    corrections.add(candidate to distance)
                }
            }
        }

        return corrections
            .sortedWith(compareBy({ it.second }, { -(dictionary.words[it.first] ?: 0) }, { it.first.length }))
            .take(maxCount)
            .map { it.first }
    }

    private fun computeConfidence(correction: String, word: String, locale: FlorisLocale): Double {
        val dictionary = getDictionary(locale.language)
        val distance = boundedLevenshteinDistance(word, correction, MAX_EDIT_DISTANCE_LONG) ?: MAX_EDIT_DISTANCE_LONG
        val base = computeBaseConfidence(dictionary.words.getOrDefault(correction, 0), dictionary)
        return (base * (1.0 - CONFIDENCE_DECAY_PER_DISTANCE * distance)).coerceIn(0.01, 1.0)
    }

    private fun computeBaseConfidence(frequency: Int, dictionary: Dictionary): Double {
        return if (dictionary.maxFrequency <= 0) {
            0.5
        } else {
            (frequency.toDouble() / dictionary.maxFrequency).coerceIn(0.01, 1.0)
        }
    }

    /** Penalizes long prefix completions, but keeps close completions visible. */
    private fun prefixProximity(lengthDelta: Int): Double {
        if (lengthDelta <= 0) return 1.0
        return 1.0 / (1.0 + 0.05 * lengthDelta * lengthDelta)
    }

    private fun loadIndiaPlaceNames(): List<PlaceEntry> {
        return runCatching {
            val raw = appContext.assets.readText(INDIA_PLACES_ASSET)
            Json.decodeFromString(ListSerializer(String.serializer()), raw)
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase() }
                .map { PlaceEntry(name = it, lower = it.lowercase()) }
        }.getOrDefault(emptyList())
    }

    private fun suggestIndiaPlaces(query: String, maxCount: Int): List<SuggestionCandidate> {
        val q = query.trim().lowercase()
        if (q.length < 2 || placeNames.isEmpty() || maxCount <= 0) return emptyList()
        val prefixLimit = minOf(maxCount, MAX_PLACE_PREFIX_CANDIDATES)
        var exactMatch: String? = null
        val starts = ArrayList<String>(prefixLimit)
        val contains = ArrayList<String>(prefixLimit)
        for (entry in placeNames) {
            val lower = entry.lower
            when {
                lower == q -> exactMatch = entry.name
                q.length >= MIN_PLACE_PREFIX_LENGTH && lower.startsWith(q) ->
                    if (starts.size < prefixLimit) starts.add(entry.name)
                q.length >= MIN_PLACE_PREFIX_LENGTH && lower.contains(" $q") ->
                    if (contains.size < prefixLimit) contains.add(entry.name)
            }
            if (exactMatch != null && starts.size >= prefixLimit) break
        }
        val out = mutableListOf<SuggestionCandidate>()
        if (exactMatch != null) {
            out.add(
                WordSuggestionCandidate(
                    text = exactMatch,
                    confidence = 0.97,
                    isEligibleForAutoCommit = false,
                    sourceProvider = this,
                )
            )
        }
        var prefixAdded = 0
        for (name in starts) {
            if (name == exactMatch) continue
            if (prefixAdded >= prefixLimit || out.size >= maxCount) break
            out.add(
                WordSuggestionCandidate(
                    text = name,
                    confidence = (0.86 - prefixAdded * 0.02).coerceAtLeast(0.80),
                    isEligibleForAutoCommit = false,
                    sourceProvider = this,
                )
            )
            prefixAdded++
        }
        for (name in contains) {
            if (name == exactMatch || prefixAdded >= prefixLimit || out.size >= maxCount) break
            out.add(
                WordSuggestionCandidate(
                    text = name,
                    confidence = (0.82 - prefixAdded * 0.02).coerceAtLeast(0.76),
                    isEligibleForAutoCommit = false,
                    sourceProvider = this,
                )
            )
            prefixAdded++
        }
        return out
    }

    private fun adaptContractionCase(canonical: String, typed: String): String {
        return when {
            typed.length > 1 && typed.all { !it.isLetter() || it.isUpperCase() } -> canonical.uppercase()
            typed.firstOrNull()?.isUpperCase() == true -> canonical.replaceFirstChar { it.uppercaseChar() }
            else -> canonical
        }
    }

    /**
     * Computes the Levenshtein distance between [a] and [b], aborting early and returning null if the distance
     * exceeds [maxDistance]. Optional [prevBuf]/[currBuf] scratch arrays eliminate per-word allocations in loops.
     */
    private fun boundedLevenshteinDistance(
        a: String,
        b: String,
        maxDistance: Int,
        prevBuf: IntArray? = null,
        currBuf: IntArray? = null,
    ): Int? {
        if (abs(a.length - b.length) > maxDistance) {
            return null
        }
        val inf = maxDistance + 1
        val needed = b.length + 1
        var previous = if (prevBuf != null && prevBuf.size >= needed) prevBuf else IntArray(needed)
        var current = if (currBuf != null && currBuf.size >= needed) currBuf else IntArray(needed)
        for (j in 0..b.length) {
            previous[j] = if (j <= maxDistance) j else inf
        }
        for (i in 1..a.length) {
            current.fill(inf, 0, needed)
            current[0] = if (i <= maxDistance) i else inf
            val iStart = maxOf(1, i - maxDistance)
            val iEnd = minOf(b.length, i + maxDistance)
            var rowMin = current[0]
            for (j in iStart..iEnd) {
                val substitutionCost = if (a[i - 1] == b[j - 1]) 0 else 1
                val value = minOf(
                    current[j - 1] + 1, // insertion
                    previous[j - 1] + substitutionCost, // substitution
                    previous[j] + 1, // deletion
                ).coerceAtMost(inf)
                current[j] = value
                if (value < rowMin) {
                    rowMin = value
                }
            }
            // Early abort: the best possible distance in this row already exceeds the maximum.
            if (rowMin > maxDistance) {
                return null
            }
            val swap = previous
            previous = current
            current = swap
        }
        return previous[b.length].takeIf { it <= maxDistance }
    }

    /**
     * Adapts the case of [suggestion] to match the case style of the [typed] word, e.g. "helo" -> "hello",
     * "Helo" -> "Hello", "HELO" -> "HELLO".
     */
    private fun adaptCase(suggestion: String, typed: String): String {
        return when {
            typed.isEmpty() -> suggestion
            typed.all { !it.isLetter() || it.isUpperCase() } && typed.any { it.isLetter() } -> suggestion.uppercase()
            typed.first().isUpperCase() && typed.drop(1).none { it.isUpperCase() } ->
                suggestion.replaceFirstChar { it.uppercaseChar() }
            else -> suggestion
        }
    }
}

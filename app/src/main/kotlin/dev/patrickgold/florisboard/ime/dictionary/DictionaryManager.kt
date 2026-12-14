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

package dev.patrickgold.florisboard.ime.dictionary

import android.content.Context
import androidx.room.Room
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.ime.nlp.SuggestionCandidate
import dev.patrickgold.florisboard.ime.nlp.WordSuggestionCandidate
import dev.patrickgold.florisboard.lib.FlorisLocale
import java.lang.ref.WeakReference

/**
 * TODO: document
 */
class DictionaryManager private constructor(context: Context) {
    private val applicationContext: WeakReference<Context> = WeakReference(context.applicationContext ?: context)
    private val prefs by FlorisPreferenceStore

    private var florisUserDictionaryDatabase: FlorisUserDictionaryDatabase? = null
    private var systemUserDictionaryDatabase: SystemUserDictionaryDatabase? = null

    companion object {
        private var defaultInstance: DictionaryManager? = null

        fun init(applicationContext: Context): DictionaryManager {
            val instance = DictionaryManager(applicationContext)
            defaultInstance = instance
            return instance
        }

        fun default(): DictionaryManager {
            val instance = defaultInstance
            if (instance != null) {
                return instance
            } else {
                throw UninitializedPropertyAccessException(
                    "${DictionaryManager::class.simpleName} has not been initialized previously. Make sure to call init(applicationContext) before using default()."
                )
            }
        }
    }

    fun queryUserDictionary(word: String, locale: FlorisLocale): List<SuggestionCandidate> {
        val florisDao = florisUserDictionaryDao()
        val systemDao = systemUserDictionaryDao()
        if (florisDao == null && systemDao == null) {
            return emptyList()
        }
        return buildList {
            if (prefs.dictionary.enableFlorisUserDictionary.get()) {
                florisDao?.query(word, locale)?.let {
                    for (entry in it) {
                        add(WordSuggestionCandidate(entry.word, confidence = entry.freq / 255.0))
                    }
                }
                florisDao?.queryShortcut(word, locale)?.let {
                    for (entry in it) {
                        // An exact shortcut is a deliberate mapping to a word, so keep it visible
                        // even when the bundled dictionary has high-frequency alternatives.
                        add(WordSuggestionCandidate(entry.word, confidence = maxOf(entry.freq / 255.0, 0.95)))
                    }
                }
            }
            if (prefs.dictionary.enableSystemUserDictionary.get()) {
                systemDao?.query(word, locale)?.let {
                    for (entry in it) {
                        add(WordSuggestionCandidate(entry.word, confidence = entry.freq / 255.0))
                    }
                }
                systemDao?.queryShortcut(word, locale)?.let {
                    for (entry in it) {
                        add(WordSuggestionCandidate(entry.word, confidence = maxOf(entry.freq / 255.0, 0.95)))
                    }
                }
            }
        }

    }

    fun spell(word: String, locale: FlorisLocale): Boolean {
        val florisDao = florisUserDictionaryDao()
        val systemDao = systemUserDictionaryDao()
        if (florisDao == null && systemDao == null) {
            return false
        }
        var ret = false
        if (prefs.dictionary.enableFlorisUserDictionary.get()) {
            ret = ret || florisDao?.queryExactFuzzyLocale(word, locale)?.isNotEmpty() ?: false
            ret = ret || florisDao?.queryShortcut(word, locale)?.isNotEmpty() ?: false
        }
        if (prefs.dictionary.enableSystemUserDictionary.get()) {
            ret = ret || systemDao?.queryExactFuzzyLocale(word, locale)?.isNotEmpty() ?: false
            ret = ret || systemDao?.queryShortcut(word, locale)?.isNotEmpty() ?: false
        }
        return ret
    }

    /**
     * Records a word the user picked from suggestions in Floris' own user dictionary. This is purely
     * local: it never writes to the Android system dictionary and never leaves the device. Words
     * learned here are included in backups through the normal user dictionary export.
     *
     * For phonetic layouts [shortcut] stores the raw Latin keystrokes, so the learned word can be
     * suggested again from the same input.
     */
    @Synchronized
    fun learnWord(word: String, locale: FlorisLocale, shortcut: String? = null): Boolean {
        val dao = florisUserDictionaryDao() ?: return false
        val normalizedWord = normalizeUserWord(word) ?: return false
        val normalizedShortcut = normalizeShortcut(shortcut)
        val existingEntries = dao.queryExact(normalizedWord, locale)

        if (normalizedShortcut != null) {
            val shortcutEntry = dao.queryShortcut(normalizedShortcut, locale)
                .firstOrNull { it.word.equals(normalizedWord, ignoreCase = true) }
            if (shortcutEntry != null) {
                dao.update(
                    shortcutEntry.copy(
                        freq = (shortcutEntry.freq + 1).coerceIn(FREQUENCY_MIN, FREQUENCY_MAX),
                    )
                )
                return true
            }
            // Reuse a shortcut-less entry instead of storing the same word twice.
            val wordEntry = existingEntries.firstOrNull { it.shortcut.isNullOrBlank() }
            if (wordEntry != null) {
                dao.update(
                    wordEntry.copy(
                        freq = (wordEntry.freq + 1).coerceIn(FREQUENCY_MIN, FREQUENCY_MAX),
                        shortcut = normalizedShortcut,
                    )
                )
                return true
            }
            if (existingEntries.any { it.shortcut?.lowercase() == normalizedShortcut }) {
                return false
            }
            dao.insert(
                UserDictionaryEntry(
                    id = 0,
                    word = normalizedWord,
                    freq = FREQUENCY_DEFAULT,
                    locale = locale.localeTag(),
                    shortcut = normalizedShortcut,
                )
            )
            return true
        }

        val existingWord = existingEntries.firstOrNull { it.shortcut.isNullOrBlank() }
        return when {
            existingWord != null -> {
                dao.update(existingWord.copy(freq = (existingWord.freq + 1).coerceIn(FREQUENCY_MIN, FREQUENCY_MAX)))
                true
            }
            // A shortcut entry already maps to this word; do not create a duplicate on top of it.
            existingEntries.isNotEmpty() -> false
            else -> {
                dao.insert(UserDictionaryEntry(0, normalizedWord, FREQUENCY_DEFAULT, locale.localeTag(), null))
                true
            }
        }
    }

    /**
     * Adds a user-selected word/token to the personal dictionary (local only).
     * Accepts letters, numbers, symbols, emoji, etc., as long as it has no whitespace/delimiters.
     */
    @Synchronized
    fun addWord(word: String, locale: FlorisLocale, shortcut: String? = null): Boolean {
        return learnWord(word, locale, shortcut)
    }

    private fun normalizeUserWord(word: String): String? {
        val normalized = word.trim()
        if (normalized.isEmpty()) return null
        if (normalized.any { it.isWhitespace() || it == ';' || it == ',' }) return null
        return normalized
    }

    private fun normalizeShortcut(shortcut: String?): String? {
        val normalized = shortcut?.trim()?.lowercase()?.takeIf { it.isNotEmpty() } ?: return null
        if (normalized.any { it.isWhitespace() || it == ';' || it == ',' }) return null
        return normalized
    }

    @Synchronized
    fun florisUserDictionaryDao(): UserDictionaryDao? {
        return if (prefs.dictionary.enableFlorisUserDictionary.get()) {
            florisUserDictionaryDatabase?.userDictionaryDao()
        } else {
            null
        }
    }

    @Synchronized
    fun florisUserDictionaryDatabase(): FlorisUserDictionaryDatabase? {
        return if (prefs.dictionary.enableFlorisUserDictionary.get()) {
            florisUserDictionaryDatabase
        } else {
            null
        }
    }

    @Synchronized
    fun systemUserDictionaryDao(): UserDictionaryDao? {
        return if (prefs.dictionary.enableSystemUserDictionary.get()) {
            systemUserDictionaryDatabase?.userDictionaryDao()
        } else {
            null
        }
    }

    @Synchronized
    fun systemUserDictionaryDatabase(): SystemUserDictionaryDatabase? {
        return if (prefs.dictionary.enableSystemUserDictionary.get()) {
            systemUserDictionaryDatabase
        } else {
            null
        }
    }

    /** Opens the internal dictionary DB even if the dictionary pref is currently disabled. */
    @Synchronized
    fun forceOpenFlorisUserDictionaryDatabase(): FlorisUserDictionaryDatabase? {
        if (florisUserDictionaryDatabase != null) {
            return florisUserDictionaryDatabase
        }
        val context = applicationContext.get() ?: return null
        florisUserDictionaryDatabase = Room.databaseBuilder(
            context,
            FlorisUserDictionaryDatabase::class.java,
            FlorisUserDictionaryDatabase.DB_FILE_NAME
        ).allowMainThreadQueries().build()
        return florisUserDictionaryDatabase
    }

    @Synchronized
    fun loadUserDictionariesIfNecessary() {
        val context = applicationContext.get() ?: return

        if (florisUserDictionaryDatabase == null && prefs.dictionary.enableFlorisUserDictionary.get()) {
            forceOpenFlorisUserDictionaryDatabase()
        }
        if (systemUserDictionaryDatabase == null && prefs.dictionary.enableSystemUserDictionary.get()) {
            systemUserDictionaryDatabase = SystemUserDictionaryDatabase(context)
        }
    }

    @Synchronized
    fun unloadUserDictionariesIfNecessary() {
        if (florisUserDictionaryDatabase != null) {
            florisUserDictionaryDatabase?.close()
            florisUserDictionaryDatabase = null
        }
        if (systemUserDictionaryDatabase != null) {
            systemUserDictionaryDatabase = null
        }
    }
}

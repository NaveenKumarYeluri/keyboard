/*
 * Copyright (C) 2026 The FlorisBoard Contributors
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

package dev.patrickgold.florisboard.ime.nlp.ai

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.builtins.MapSerializer
import kotlinx.serialization.builtins.serializer
import kotlinx.serialization.json.Json
import org.florisboard.lib.android.readText
import java.util.concurrent.ConcurrentHashMap

/**
 * Small offline n-gram model used to rank and inject suggestions.
 *
 * The asset maps a context key to next-word scores scaled to 0-255. Trigram keys use
 * `word1|word2`; bigram keys use a single word. All data is bundled in the APK and no network
 * connection or user-data collection is involved.
 */
class ContextLanguageModel private constructor(
    private val nextWordScores: Map<String, Map<String, Int>>,
) {
    /**
     * Returns normalized next-word probabilities with trigram-to-bigram backoff. Trigram matches
     * keep full weight (1.0) while missing entries are filled from the bigram context (0.65) so
     * sparse 1-word trigrams do not hide useful next-word predictions.
     */
    fun nextWordProbabilities(previousWords: List<String>, maxCount: Int = MAX_PREDICTIONS): Map<String, Double> {
        if (previousWords.isEmpty()) return emptyMap()
        val last = previousWords.last().lowercase()
        val out = LinkedHashMap<String, Double>(maxCount)
        if (previousWords.size >= 2) {
            val trigramKey = "${previousWords[previousWords.size - 2].lowercase()}|$last"
            nextWordScores[trigramKey]?.let { scores ->
                for ((word, score) in scores) {
                    val prob = score.coerceIn(0, 255) / 255.0
                    if (prob > 0.0) {
                        out[word] = prob
                        if (out.size >= maxCount) return out
                    }
                }
            }
        }
        nextWordScores[last]?.let { scores ->
            val weight = if (out.isEmpty()) 1.0 else BIGRAM_BACKOFF_WEIGHT
            for ((word, score) in scores) {
                if (word in out) continue
                val prob = (score.coerceIn(0, 255) / 255.0) * weight
                if (prob > 0.0) {
                    out[word] = prob
                    if (out.size >= maxCount) break
                }
            }
        }
        return out
    }

    companion object {
        private const val ASSET_PATH = "ime/nlp"
        private const val MAX_PREDICTIONS = 12
        private const val BIGRAM_BACKOFF_WEIGHT = 0.65
        private val EMPTY = ContextLanguageModel(emptyMap())
        private val models = ConcurrentHashMap<String, ContextLanguageModel>()
        private val serializer = MapSerializer(
            String.serializer(),
            MapSerializer(String.serializer(), Int.serializer()),
        )

        suspend fun get(context: Context, language: String): ContextLanguageModel? = withContext(Dispatchers.IO) {
            models.computeIfAbsent(language) { lang ->
                runCatching {
                    val rawData = context.applicationContext.assets.readText("$ASSET_PATH/${lang}_context.json")
                    ContextLanguageModel(Json.decodeFromString(serializer, rawData))
                }.getOrDefault(EMPTY)
            }.takeIf { it !== EMPTY }
        }

        fun clear() {
            models.clear()
        }
    }
}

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

package dev.patrickgold.florisboard.ime.keyboard3.interaction

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.util.fastForEachIndexed
import dev.patrickgold.florisboard.ime.keyboard3.touch.TouchPopupKey
import kotlinx.coroutines.Job
import org.k3lp.lib.text.K3String
import org.k3lp.lib.text.K3StringOrDescriptor
import kotlin.math.floor

data class LongPress(
    val anchorBounds: Rect = Rect.Zero,
    val simpleBounds: Rect = Rect.Zero,
    val simpleLabel: K3StringOrDescriptor = K3String.Empty,
    val simpleIndicateExtended: Boolean = false,
    val extendedBounds: Rect = Rect.Zero,
    val extendedKeys: List<TouchPopupKey> = emptyList(),
    val extendedFocusedIndex: Int = 0,
    val extendedJob: Job? = null,
) {
    fun shouldShowSimplePopup(): Boolean {
        return !simpleBounds.isEmpty
    }

    fun shouldShowExtendedPopup(): Boolean {
        return !extendedBounds.isEmpty
    }

    fun getNearestKeyIndex(position: Offset): Int {
        extendedKeys.fastForEachIndexed { index, extendedKey ->
            if (extendedKey.bounds.contains(position)) {
                return index
            }
        }
        return extendedFocusedIndex
    }

    companion object {
        val None = LongPress()
    }
}

fun layoutExtendedLongPressKeys(
    extendedKeys: List<TouchPopupKey>,
    anchorBounds: Rect,
    keyBounds: Rect = Rect.Zero,
): List<TouchPopupKey> {
    val n = extendedKeys.size
    if (n == 0) return emptyList()
    val cellW = anchorBounds.width.coerceAtLeast(0.01f)
    val cellH = anchorBounds.height.coerceAtLeast(0.01f)
    // Keep the anchor cell inside the keyboard horizontally and count how many full cells fit
    // on either side. The old layout could also place cells past the right edge when the keys
    // exhausted one side.
    val anchorLeft = anchorBounds.left.coerceIn(0f, (1f - cellW).coerceAtLeast(0f))
    val maxRight = floor(((1f - (anchorLeft + cellW)) / cellW) + 0.0001f).toInt().coerceAtLeast(0)
    val maxLeft = floor((anchorLeft / cellW) + 0.0001f).toInt().coerceAtLeast(0)
    val isMultiLine = n > 5
    val rowCount = if (isMultiLine) 2 else 1

    // Column offsets are ordered by distance from the anchor, preferring the row 0 cluster
    // first so the default popup stays at the touched key's horizontal position.
    val slots = ArrayList<Pair<Int, Int>>(n)
    slots.add(0 to 0)
    fun addSlot(row: Int, column: Int) {
        if (slots.size < n) slots.add(row to column)
    }
    if (!isMultiLine) {
        var distance = 1
        while (slots.size < n && (distance <= maxRight || distance <= maxLeft)) {
            if (distance <= maxRight) addSlot(0, distance)
            if (distance <= maxLeft) addSlot(0, -distance)
            distance++
        }
    } else {
        // Match the previous ordering: row 0 right/left, row 1 center, then row 1 right/left,
        // alternating further columns between the two rows.
        if (1 <= maxRight) addSlot(0, 1)
        if (1 <= maxLeft) addSlot(0, -1)
        addSlot(1, 0)
        if (1 <= maxRight) addSlot(1, 1)
        if (1 <= maxLeft) addSlot(1, -1)
        var distance = 2
        while (slots.size < n && (distance <= maxRight || distance <= maxLeft)) {
            if (distance <= maxRight) addSlot(0, distance)
            if (distance <= maxLeft) addSlot(0, -distance)
            if (distance <= maxRight) addSlot(1, distance)
            if (distance <= maxLeft) addSlot(1, -distance)
            distance++
        }
    }
    while (slots.size < n) {
        // Defensive fallback for very narrow keyboards; overlap the last valid cell instead of
        // dropping a Unicode variant.
        slots.add(slots.last())
    }

    // Place the popup grid above the touched key when possible. Top-row and second-row keys
    // have no room above inside the keyboard, so flip the grid below the key; otherwise clamp
    // the grid into the keyboard vertically so every popup cell remains reachable by touch.
    val gap = cellH * 0.15f
    val gridHeight = rowCount * cellH
    val aboveRow0Top = anchorBounds.top
    val aboveGridTop = aboveRow0Top - (rowCount - 1) * cellH
    val fitsAbove = aboveGridTop >= 0f && aboveRow0Top + cellH <= 1f
    val keyBottom = if (keyBounds.height > 0f) keyBounds.bottom else anchorBounds.bottom
    val belowRow0Top = keyBottom + gap
    val fitsBelow = belowRow0Top >= 0f && belowRow0Top + gridHeight <= 1f
    val placeBelow = !fitsAbove && fitsBelow
    val row0Top: Float
    val rowStep: Float
    if (placeBelow) {
        row0Top = belowRow0Top
        rowStep = cellH
    } else {
        rowStep = -cellH
        val clampedGridTop = aboveGridTop.coerceIn(0f, (1f - gridHeight).coerceAtLeast(0f))
        row0Top = clampedGridTop + (rowCount - 1) * cellH
    }

    return extendedKeys.mapIndexed { index, popupKey ->
        val (row, column) = slots.getOrElse(index) { slots.last() }
        val left = (anchorLeft + column * cellW)
            .coerceIn(0f, (1f - cellW).coerceAtLeast(0f))
        val top = (row0Top + row * rowStep)
            .coerceIn(0f, (1f - cellH).coerceAtLeast(0f))
        popupKey.withNewBounds(Rect(offset = Offset(left, top), size = Size(cellW, cellH)))
    }
}

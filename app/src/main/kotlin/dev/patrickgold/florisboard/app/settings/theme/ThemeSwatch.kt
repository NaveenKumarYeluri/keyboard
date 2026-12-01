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

package dev.patrickgold.florisboard.app.settings.theme

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import dev.patrickgold.florisboard.ime.extension.ThemeExtension

/**
 * Two-tone colour dot shown beside a theme name. The outer ring uses the theme background and the
 * inner dot uses its accent colour, so users can recognise a theme by its palette even before they
 * remember the name.
 */
data class ThemeSwatch(val ring: Color, val fill: Color)

private fun color(value: Long): Color = Color(0xFF000000L or value)

/**
 * Swatches for the bundled Indian-named themes, keyed by the stable theme id. Borderless variants
 * share the palette of their bordered counterpart because only the key deck differs.
 */
fun themeSwatchFor(componentId: String): ThemeSwatch? {
    return when (componentId.removeSuffix("_borderless")) {
        "floris_day" -> ThemeSwatch(color(0xE0E0E0), color(0x4CAF50))
        "floris_night" -> ThemeSwatch(color(0x212121), color(0x4CAF50))
        "floris_pure_night" -> ThemeSwatch(color(0x000000), color(0x388E3C))
        "floris_pure_white" -> ThemeSwatch(color(0xE0E0E0), color(0x2563EB))
        "chroma_winter" -> ThemeSwatch(color(0x404473), color(0xFDF5E8))
        "chroma_classy" -> ThemeSwatch(color(0x697060), color(0xEB9C4E))
        "chroma_fresh" -> ThemeSwatch(color(0x1A676C), color(0x519548))
        "chroma_magnet" -> ThemeSwatch(color(0x343838), color(0x00DFFC))
        "chroma_corrosion" -> ThemeSwatch(color(0x1B140C), color(0xCAE86B))
        "chroma_giant_goldfish" -> ThemeSwatch(color(0x69D2E7), color(0xFA6900))
        "chroma_lava" -> ThemeSwatch(color(0x333333), color(0x990101))
        "chroma_sugar" -> ThemeSwatch(color(0xFE4365), color(0xFC9D9A))
        "chroma_terra" -> ThemeSwatch(color(0x031634), color(0xCDB380))
        "chroma_transatlantic" -> ThemeSwatch(color(0xB9D7D8), color(0x7B3A3B))
        else -> null
    }
}

@Composable
fun ThemeSwatchDot(
    component: ThemeExtension.ThemeComponent,
    dotSize: Dp = 16.dp,
) {
    val swatch = themeSwatchFor(component.id)
    val ring: Color
    val fill: Color
    if (swatch != null) {
        ring = swatch.ring
        fill = swatch.fill
    } else if (component.id.removeSuffix("_borderless").endsWith("_my")) {
        // Material You themes follow the system palette, so preview the active dynamic colours.
        fill = MaterialTheme.colorScheme.inversePrimary
        ring = MaterialTheme.colorScheme.surfaceVariant
    } else {
        fill = if (component.isNightTheme) Color(0xFFBDBDBD) else Color(0xFF616161)
        ring = if (component.isNightTheme) Color(0xFF424242) else Color(0xFFE0E0E0)
    }
    Box(
        modifier = Modifier
            .size(dotSize)
            .clip(CircleShape)
            .background(ring),
        contentAlignment = Alignment.Center,
    ) {
        Box(
            modifier = Modifier
                .fillMaxSize(0.58f)
                .clip(CircleShape)
                .background(fill),
        )
    }
}

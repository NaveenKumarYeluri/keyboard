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
 * share the palette of their bordered counterpart because only the key deck differs. Colours are
 * chosen to evoke the theme name while staying close to the actual keyboard palette.
 */
fun themeSwatchFor(componentId: String): ThemeSwatch? {
    return when (componentId.removeSuffix("_borderless")) {
        // Mehendi (henna) - warm leaf background with henna green
        "floris_day" -> ThemeSwatch(color(0xDCEFD8), color(0x2E7D32))
        // Jamun (black plum) - deep plum with a bright jamun-purple accent
        "floris_night" -> ThemeSwatch(color(0x4A2360), color(0xC084FC))
        // Kaali Raat (dark night) - near-black with emerald accent
        "floris_pure_night" -> ThemeSwatch(color(0x121212), color(0x4CAF50))
        // Chandan (sandalwood) - warm sandalwood white with golden accent
        "floris_pure_white" -> ThemeSwatch(color(0xFFF8E7), color(0xC08A3E))
        // Shabnam (dew) - cool winter blue with frost-white dew
        "chroma_winter" -> ThemeSwatch(color(0x404473), color(0xE8F0FE))
        // Rajwadi (royal) - olive royal with golden accent
        "chroma_classy" -> ThemeSwatch(color(0x697060), color(0xF2B45C))
        // Pudina (mint) - teal with fresh mint green
        "chroma_fresh" -> ThemeSwatch(color(0x1A676C), color(0x88E788))
        // Bijli (lightning) - dark storm with electric cyan
        "chroma_magnet" -> ThemeSwatch(color(0x343838), color(0x00DFFC))
        // Zang (rust) - rust-brown background with the lime send-key accent
        "chroma_corrosion" -> ThemeSwatch(color(0x7A3B1F), color(0xCAE86B))
        // Genda (marigold) - bright sky with marigold orange
        "chroma_giant_goldfish" -> ThemeSwatch(color(0x69D2E7), color(0xFA6900))
        // Angar (ember) - charcoal with ember red
        "chroma_lava" -> ThemeSwatch(color(0x333333), color(0xE53935))
        // Gulabi (pink/rose) - rose background with soft pink keys
        "chroma_sugar" -> ThemeSwatch(color(0xFE4365), color(0xFC9D9A))
        // Mitti (earth) - deep earth with warm sand
        "chroma_terra" -> ThemeSwatch(color(0x031634), color(0xD4A574))
        // Samundar (ocean) - sea mist with deep ocean blue
        "chroma_transatlantic" -> ThemeSwatch(color(0xB9D7D8), color(0x0B5E7D))

        // Material You themes - representative of the name, since the actual palette is dynamic.
        // Surya (sun) - saffron/orange sun on a warm sky
        "floris_day_my" -> ThemeSwatch(color(0xFFCC80), color(0xF57C00))
        // Chandra (moon) - white moon disc with a pale silver rim
        "floris_night_my" -> ThemeSwatch(color(0xB0BEC5), color(0xFFFFFF))
        // Amavasya (new moon) - deep dark with a faint moon glow
        "floris_pure_night_my" -> ThemeSwatch(color(0x0D0D0D), color(0xB0BEC5))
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

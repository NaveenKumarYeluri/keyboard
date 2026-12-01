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
        // Mehendi (henna) - henna-green keys with a darker green Send key
        "floris_day" -> ThemeSwatch(color(0xA5D6A7), color(0x2E7D32))
        // Jamun (black plum) - plum deck with jamun-purple send key
        "floris_night" -> ThemeSwatch(color(0x3A2A4D), color(0x9333EA))
        // Kaali Raat (dark night) - near-black with moonlight-blue accent
        "floris_pure_night" -> ThemeSwatch(color(0x121212), color(0x3B82F6))
        // Chandan (sandalwood) - warm sandalwood keys with a sandalwood-brown Send key
        "floris_pure_white" -> ThemeSwatch(color(0xD2B48C), color(0x8B5A2B))
        // Shabnam (dew) - cool winter blue with dew-white accent
        "chroma_winter" -> ThemeSwatch(color(0x404473), color(0xFDF5E8))
        // Rajwadi (royal) - olive royal with royal-gold accent
        "chroma_classy" -> ThemeSwatch(color(0x697060), color(0xF2C14E))
        // Pudina (mint) - teal with fresh mint accent
        "chroma_fresh" -> ThemeSwatch(color(0x1A676C), color(0xA7F3D0))
        // Bijli (lightning) - dark storm with electric cyan
        "chroma_magnet" -> ThemeSwatch(color(0x343838), color(0x00DFFC))
        // Zang (rust) - rust-brown background with the lime send-key accent
        "chroma_corrosion" -> ThemeSwatch(color(0x7A3B1F), color(0xCAE86B))
        // Genda (marigold) - bright sky with marigold orange
        "chroma_giant_goldfish" -> ThemeSwatch(color(0x69D2E7), color(0xFA6900))
        // Angar (ember) - dark ember background with ember-orange accent
        "chroma_lava" -> ThemeSwatch(color(0x2B100A), color(0xFF7043))
        // Gulabi (pink/rose) - rose background with soft pink keys
        "chroma_sugar" -> ThemeSwatch(color(0xFE4365), color(0xFC9D9A))
        // Mitti (earth) - dark soil background with warm sand accent
        "chroma_terra" -> ThemeSwatch(color(0x1E140D), color(0xD4A574))
        // Samundar (ocean) - sea mist with deep ocean blue
        "chroma_transatlantic" -> ThemeSwatch(color(0xD7EEF2), color(0x0B5E7D))

        // Material You themes - representative of the name, since the actual palette is dynamic.
        // Surya (sun) - saffron/orange sun on a warm sky
        "floris_day_my" -> ThemeSwatch(color(0xFFCC80), color(0xE65100))
        // Chandra (moon) - white moon keys with a silver halo
        "floris_night_my" -> ThemeSwatch(color(0xCFD8DC), color(0xFFFFFF))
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

/*
 * Copyright (C) 2021-2026 The FlorisBoard Contributors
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

package dev.patrickgold.florisboard.app.settings.about

import android.widget.Toast
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Description
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import dev.patrickgold.florisboard.BuildConfig
import dev.patrickgold.florisboard.R
import dev.patrickgold.florisboard.app.LocalNavController
import dev.patrickgold.florisboard.app.Routes
import dev.patrickgold.florisboard.app.components.ScrollableScreenColumn
import dev.patrickgold.florisboard.app.components.SegmentedListColumn
import dev.patrickgold.florisboard.clipboardManager
import dev.patrickgold.florisboard.app.components.FlorisScreenNg
import dev.patrickgold.jetpref.datastore.ui.Preference
import org.florisboard.lib.android.stringRes
import org.florisboard.lib.compose.FlorisCanvasIcon
import org.florisboard.lib.compose.stringRes

@Composable
fun AboutScreen() {
    val navController = LocalNavController.current
    val context = LocalContext.current
    val clipboardManager by context.clipboardManager()

    val appVersion = "${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})"

    FlorisScreenNg(
        title = stringRes(R.string.about__title),
        previewFieldVisible = false,
    ) { contentPadding ->
        ScrollableScreenColumn(contentPadding) {
            Column(
                verticalArrangement = Arrangement.Top,
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 24.dp, bottom = 32.dp)
            ) {
                FlorisCanvasIcon(
                    modifier = Modifier.requiredSize(64.dp),
                    iconId = R.mipmap.floris_app_icon,
                    contentDescription = stringRes(R.string.floris_app_name),
                )
                Text(
                    text = stringRes(R.string.floris_app_name),
                    fontSize = 24.sp,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.padding(top = 16.dp),
                )
            }
            SegmentedListColumn {
                val count = 3
                Preference(
                    onClick = {
                        try {
                            clipboardManager.addNewPlaintext(appVersion)
                            Toast.makeText(context, R.string.about__version_copied__title, Toast.LENGTH_SHORT).show()
                        } catch (e: Throwable) {
                            Toast.makeText(
                                context,
                                context.stringRes(R.string.about__version_copied__error, "error_message" to e.message),
                                Toast.LENGTH_SHORT,
                            ).show()
                        }
                    },
                    shapes = ListItemDefaults.segmentedShapes(0, count),
                    icon = Icons.Outlined.Info,
                    title = stringRes(R.string.about__version__title),
                    summary = appVersion,
                )
                Preference(
                    onClick = { navController.navigate(Routes.Settings.ProjectLicense) },
                    shapes = ListItemDefaults.segmentedShapes(1, count),
                    icon = Icons.Outlined.Description,
                    title = stringRes(R.string.about__project_license__title),
                    summary = stringRes(R.string.about__project_license__summary, "license_name" to "Apache 2.0"),
                )
                Preference(
                    onClick = { navController.navigate(Routes.Settings.ThirdPartyLicenses) },
                    shapes = ListItemDefaults.segmentedShapes(2, count),
                    icon = Icons.Outlined.Description,
                    title = stringRes(id = R.string.about__third_party_licenses__title),
                    summary = stringRes(id = R.string.about__third_party_licenses__summary),
                )
            }
        }
    }
}

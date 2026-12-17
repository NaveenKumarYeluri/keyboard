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

package dev.patrickgold.florisboard.app.settings.typing

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Person
import androidx.compose.material.icons.filled.Language
import androidx.compose.material.icons.filled.SpaceBar
import androidx.compose.material3.ListItemDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import dev.patrickgold.jetpref.datastore.model.collectAsState
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLifecycleOwner
import androidx.compose.ui.res.vectorResource
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import dev.patrickgold.florisboard.R
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.app.LocalNavController
import dev.patrickgold.florisboard.app.Routes
import dev.patrickgold.florisboard.app.components.ScrollableScreenColumn
import dev.patrickgold.florisboard.app.components.SegmentedListColumn
import dev.patrickgold.florisboard.app.enumDisplayEntriesOf
import dev.patrickgold.florisboard.ime.keyboard.IncognitoMode
import dev.patrickgold.florisboard.ime.keyboard3.touch.ShiftKeyBehavior
import dev.patrickgold.florisboard.ime.nlp.SpellingLanguageMode
import dev.patrickgold.florisboard.app.components.FlorisScreenNg
import dev.patrickgold.jetpref.datastore.ui.ListPreference
import dev.patrickgold.jetpref.datastore.ui.Preference
import dev.patrickgold.jetpref.datastore.ui.SwitchPreference
import org.florisboard.lib.android.AndroidVersion
import org.florisboard.lib.compose.stringRes

@Composable
fun TypingScreen() {
    val prefs by FlorisPreferenceStore

    FlorisScreenNg(
        title = stringRes(R.string.settings__typing__title),
        previewFieldVisible = true,
    ) { contentPadding ->
        ScrollableScreenColumn(contentPadding) {
            SegmentedListColumn(title = stringRes(R.string.pref__typing_caps_group__title)) {
                val count = 3
                SwitchPreference(
                    prefs.typing.autoCapitalization,
                    shapes = ListItemDefaults.segmentedShapes(0, count),
                    title = stringRes(R.string.pref__correction__auto_capitalization__label),
                    summary = stringRes(R.string.pref__correction__auto_capitalization__summary),
                )
                SwitchPreference(
                    prefs.typing.rememberCapsLockState,
                    shapes = ListItemDefaults.segmentedShapes(1, count),
                    title = stringRes(R.string.pref__correction__remember_caps_lock_state__label),
                    summary = stringRes(R.string.pref__correction__remember_caps_lock_state__summary),
                )
                ListPreference(
                    prefs.typing.shiftKeyBehavior,
                    shapes = ListItemDefaults.segmentedShapes(2, count),
                    title = stringRes(R.string.pref__typing__shift_key_behavior__label),
                    entries = enumDisplayEntriesOf(ShiftKeyBehavior::class),
                )
            }

            SegmentedListColumn(title = stringRes(R.string.pref__correction__title)) {
                SwitchPreference(
                    prefs.correction.autoReplaceMistypedWords,
                    shapes = ListItemDefaults.segmentedShapes(0, 1),
                    title = stringRes(R.string.pref__correction__auto_replace_mistyped_words__label),
                    summary = stringRes(R.string.pref__correction__auto_replace_mistyped_words__summary),
                )
            }

            SegmentedListColumn(title = stringRes(R.string.pref__suggestion__title)) {
                val countOffset = if (AndroidVersion.ATLEAST_API30_R) 1 else 0
                val count = 5 + countOffset
                SwitchPreference(
                    prefs.suggestion.enabled,
                    shapes = ListItemDefaults.segmentedShapes(0, count),
                    title = stringRes(R.string.pref__suggestion__enabled__label),
                    summary = stringRes(R.string.pref__suggestion__enabled__summary),
                )
                SwitchPreference(
                    prefs.suggestion.autoSpaceAfterSuggestionPick,
                    shapes = ListItemDefaults.segmentedShapes(1, count),
                    icon = Icons.Default.SpaceBar,
                    title = stringRes(R.string.pref__suggestion__auto_space_after_pick__label),
                    summary = stringRes(R.string.pref__suggestion__auto_space_after_pick__summary),
                    enabledIf = { prefs.suggestion.enabled isEqualTo true },
                )
                SwitchPreference(
                    prefs.suggestion.blockPossiblyOffensive,
                    shapes = ListItemDefaults.segmentedShapes(2, count),
                    title = stringRes(R.string.pref__suggestion__block_possibly_offensive__label),
                    summary = stringRes(R.string.pref__suggestion__block_possibly_offensive__summary),
                    enabledIf = { prefs.suggestion.enabled isEqualTo true },
                )
                SwitchPreference(
                    prefs.suggestion.aiEnabled,
                    shapes = ListItemDefaults.segmentedShapes(3, count),
                    title = stringRes(R.string.pref__suggestion__ai_enabled__label),
                    summary = stringRes(R.string.pref__suggestion__ai_enabled__summary),
                    enabledIf = { prefs.suggestion.enabled isEqualTo true },
                )
                if (AndroidVersion.ATLEAST_API30_R) {
                    SwitchPreference(
                        prefs.suggestion.api30InlineSuggestionsEnabled,
                        shapes = ListItemDefaults.segmentedShapes(4, count),
                        title = stringRes(R.string.pref__suggestion__api30_inline_suggestions_enabled__label),
                        summary = stringRes(R.string.pref__suggestion__api30_inline_suggestions_enabled__summary),
                    )
                }
                ListPreference(
                    prefs.suggestion.incognitoMode,
                    shapes = ListItemDefaults.segmentedShapes(4 + countOffset, count),
                    icon = ImageVector.vectorResource(id = R.drawable.ic_incognito),
                    title = stringRes(R.string.pref__suggestion__incognito_mode__label),
                    entries = enumDisplayEntriesOf(IncognitoMode::class),
                )
            }

            SegmentedListColumn(title = stringRes(R.string.pref__spelling__title)) {
                val count = 6
                val navController = LocalNavController.current
                val florisSpellCheckerEnabled = remember { mutableStateOf(false) }
                val context = LocalContext.current
                val lifecycleOwner = LocalLifecycleOwner.current
                val activity = context as? Activity
                val allowPersonalData by prefs.suggestion.allowPersonalDataSuggestions.collectAsState()
                val useContacts by prefs.spelling.useContacts.collectAsState()
                var contactsPermissionGranted by remember {
                    mutableStateOf(
                        ContextCompat.checkSelfPermission(
                            context,
                            Manifest.permission.READ_CONTACTS,
                        ) == PackageManager.PERMISSION_GRANTED
                    )
                }
                var pendingContactsPermissionRequest by remember { mutableStateOf<String?>(null) }
                val contactsPermissionLauncher = rememberLauncherForActivityResult(
                    ActivityResultContracts.RequestPermission()
                ) { granted ->
                    contactsPermissionGranted = granted || ContextCompat.checkSelfPermission(
                        context,
                        Manifest.permission.READ_CONTACTS,
                    ) == PackageManager.PERMISSION_GRANTED
                    val source = pendingContactsPermissionRequest
                    pendingContactsPermissionRequest = null
                    if (!contactsPermissionGranted) {
                        if (source == "contacts") {
                            prefs.spelling.useContacts.set(false)
                        }
                        val canAskAgain = activity?.let {
                            ActivityCompat.shouldShowRequestPermissionRationale(it, Manifest.permission.READ_CONTACTS)
                        } ?: false
                        if (!canAskAgain) {
                            val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                                data = Uri.fromParts("package", context.packageName, null)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            runCatching { context.startActivity(intent) }
                        }
                    }
                }
                DisposableEffect(lifecycleOwner, context) {
                    val observer = LifecycleEventObserver { _, event ->
                        if (event == Lifecycle.Event.ON_RESUME) {
                            contactsPermissionGranted = ContextCompat.checkSelfPermission(
                                context,
                                Manifest.permission.READ_CONTACTS,
                            ) == PackageManager.PERMISSION_GRANTED
                        }
                    }
                    lifecycleOwner.lifecycle.addObserver(observer)
                    onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
                }
                var togglesInitialized by remember { mutableStateOf(false) }
                var prevUseContacts by remember { mutableStateOf<Boolean?>(null) }
                var prevAllowPersonalData by remember { mutableStateOf<Boolean?>(null) }
                LaunchedEffect(allowPersonalData, contactsPermissionGranted, useContacts) {
                    if (!togglesInitialized) {
                        togglesInitialized = true
                        prevUseContacts = useContacts
                        prevAllowPersonalData = allowPersonalData
                        if (!allowPersonalData && useContacts) {
                            prefs.spelling.useContacts.set(false)
                        }
                        if (allowPersonalData && useContacts && !contactsPermissionGranted) {
                            // Permission was revoked/missing: keep state truthful.
                            prefs.spelling.useContacts.set(false)
                        }
                        return@LaunchedEffect
                    }

                    val contactsWasEnabled = prevUseContacts == true
                    val personalDataWasEnabled = prevAllowPersonalData == true
                    prevUseContacts = useContacts
                    prevAllowPersonalData = allowPersonalData

                    when {
                        !allowPersonalData && useContacts -> {
                            prefs.spelling.useContacts.set(false)
                        }
                        !contactsPermissionGranted && useContacts && !contactsWasEnabled && allowPersonalData -> {
                            // User enabled contacts: ask for Contacts permission via system popup.
                            pendingContactsPermissionRequest = "contacts"
                            runCatching { contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS) }
                                .onFailure {
                                    pendingContactsPermissionRequest = null
                                    prefs.spelling.useContacts.set(false)
                                }
                        }
                        !contactsPermissionGranted && allowPersonalData && !personalDataWasEnabled -> {
                            // User enabled personal-data suggestions: also ask for Contacts permission popup.
                            pendingContactsPermissionRequest = "personal_data"
                            runCatching { contactsPermissionLauncher.launch(Manifest.permission.READ_CONTACTS) }
                                .onFailure { pendingContactsPermissionRequest = null }
                        }
                        !contactsPermissionGranted && useContacts -> {
                            prefs.spelling.useContacts.set(false)
                        }
                    }
                }
                SpellCheckerServiceSelector(florisSpellCheckerEnabled)
                Preference(
                    shapes = ListItemDefaults.segmentedShapes(0, count),
                    icon = Icons.Default.Person,
                    title = stringRes(R.string.settings__udm__title_floris),
                    summary = stringRes(R.string.pref__dictionary__manage_floris_user_dictionary__summary),
                    onClick = { navController.navigate(Routes.Settings.UserDictionary(dev.patrickgold.florisboard.app.settings.dictionary.UserDictionaryType.FLORIS)) },
                )
                ListPreference(
                    prefs.spelling.languageMode,
                    shapes = ListItemDefaults.segmentedShapes(1, count),
                    icon = Icons.Default.Language,
                    title = stringRes(R.string.pref__spelling__language_mode__label),
                    entries = enumDisplayEntriesOf(SpellingLanguageMode::class),
                    enabledIf = { florisSpellCheckerEnabled.value },
                )
                SwitchPreference(
                    prefs.suggestion.allowPersonalDataSuggestions,
                    shapes = ListItemDefaults.segmentedShapes(2, count),
                    icon = Icons.Default.Person,
                    title = stringRes(R.string.pref__suggestion__allow_personal_data_suggestions__label),
                    summary = stringRes(R.string.pref__suggestion__allow_personal_data_suggestions__summary),
                )
                SwitchPreference(
                    prefs.suggestion.learnEnteredEmails,
                    shapes = ListItemDefaults.segmentedShapes(3, count),
                    icon = Icons.Default.Person,
                    title = stringRes(R.string.pref__suggestion__learn_entered_emails__label),
                    summary = stringRes(R.string.pref__suggestion__learn_entered_emails__summary),
                    enabledIf = { prefs.suggestion.allowPersonalDataSuggestions isEqualTo true },
                )
                SwitchPreference(
                    prefs.spelling.useContacts,
                    shapes = ListItemDefaults.segmentedShapes(4, count),
                    icon = Icons.Default.Person,
                    title = stringRes(R.string.pref__spelling__use_contacts__label),
                    summary = if (contactsPermissionGranted) {
                        stringRes(R.string.pref__spelling__use_contacts__summary)
                    } else {
                        stringRes(R.string.pref__spelling__use_contacts__summary_permission)
                    },
                    enabledIf = { prefs.suggestion.allowPersonalDataSuggestions isEqualTo true },
                )
                Preference(
                    shapes = ListItemDefaults.segmentedShapes(3, count),
                    icon = Icons.Default.Person,
                    title = stringRes(R.string.pref__spelling__use_contacts__open_app_settings__label),
                    summary = stringRes(R.string.pref__spelling__use_contacts__open_app_settings__summary),
                    enabledIf = { prefs.suggestion.allowPersonalDataSuggestions isEqualTo true },
                    onClick = {
                        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                            data = Uri.fromParts("package", context.packageName, null)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        runCatching { context.startActivity(intent) }
                    },
                )
            }
        }
    }
}









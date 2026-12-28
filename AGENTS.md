# AGENTS.md (Keyboard / personal FlorisBoard fork)

Read this first. Keep changes minimal, local, and consistent with existing patterns.

## Important documents (read as needed)
- `docs/AI_CHANGELOG_AND_INVARIANTS.md` - Detailed log of fixes, root causes, verified EN/TE dictionary stats, and open backlog.
- `.github/workflows/android.yml` - Release APK CI build & fixed signing cache.
- `TE_DICTIONARY_NOTICE.md` - Bundled Telugu dictionary license/attribution notice.
- `LANGUAGEPACKS.md` / `LANGUAGEPACKS-CHINESE.md` / `ROADMAP.md` - Upstream reference docs (verify against personal fork rules below).

## Project facts (do not guess)
- Personal offline Android keyboard fork of FlorisBoard (`v0.6.0-alpha02` snapshot). Not published.
- Repo: `NaveenKumarYeluri/keyboard`, branch `main`. App name **Keyboard**, appId `com.personal.keyboard`.
- Version source: `gradle.properties` (`projectVersionCode`, `projectVersionName`). Current: `2` / `1.1.0`.
- Kotlin packages stay `dev.patrickgold.florisboard.*` (do not rename). Asset extension namespace `org.florisboard.*` unchanged.
- License: Apache-2.0. Preserve upstream copyright headers.

## Hard rules
- **Offline/privacy-first**: no `INTERNET` permission, no network calls, no telemetry/crash reporting/update checks, no typed-text upload/cloud LLM. All NLP/suggestions/glide/spell/emoji are on-device.
- **Build/install only via GitHub Actions** (`.github/workflows/android.yml`, push/dispatch on `main`). Download/install Actions artifact `keyboard-release-apk`. **Do not poll CI**; inspect logs only after a reported failure.
- **Signing is fixed**: workflow uses cached keystore `personal-signing-keystore-v1`. Never generate/replace signing key; missing cache must fail (signature mismatch breaks updates).
- **One commit per bug/feature**. Push to `main` only when requested/appropriate. Do not commit local junk (`*.log`, `androguard.db` are ignored).
- **No local Android SDK/Gradle build/device** in this environment; verify by code inspection + user testing Actions artifact (Telegram Saved Messages; Joplin for delete issue). Avoid WhatsApp.

## Where to change code
- `app/src/main/kotlin/dev/patrickgold/florisboard/`
  - `ime/keyboard3/` - active K3 keyboard runtime/UI. `ImeController.kt` is the main input/edit/suggestion action handler.
  - `ime/nlp/` - suggestion/spelling providers. `NlpManager.kt` orchestrates candidates; `latin/` word/emoji providers; `ai/` offline n-gram.
  - `ime/dictionary/` - `UserDictionary.kt` (local user words/personal data), `DictionaryManager.kt`.
  - `ime/window/` - keyboard window/size/one-handed/floating layout behavior (`ImeWindowController.kt`).
  - `ime/clipboard/` - clipboard manager/history.
  - `app/AppPrefs.kt` - JetPref model/defaults/migrations; add new prefs here and wire through settings + runtime.
  - `app/settings/` - Compose settings screens (`typing/`, `keyboard/`, `clipboard/`, `dictionary/`, `smartbar/`, `gestures/`, etc.).
  - `FlorisImeService.kt` / `FlorisApplication.kt` - service/app entry points.
- `app/src/main/assets/ime/dict/` - bundled offline dictionaries/word lists (e.g. `en_in_places.json`).
- `app/src/main/res/values/strings.xml` - user-facing strings.
- `app/src/main/AndroidManifest.xml` - permissions/components (keep minimal; `READ_CONTACTS` is optional/user-enabled only).

## Project-specific behavior constraints
- Keep `ABC`, `?123`, `=\<` labels capped at 18sp and spacebar label capped at 12sp.
- Spacebar gestures/long-press actions must work; long-press spacebar opens IME picker; long-press globe/fn opens in-keyboard subtype picker.
- Backspace: native deletion; avoid K3 whole-context composing rewrites. Composing disabled for Compose TextFields (`isLikelyComposeTextField`; controlled `TextFieldValue.onValueChange` strips composition, so `setComposingRegion` triggers Compose `restartInput()` every keystroke), Mozilla/Fennec, Joplin, Bing/WebView fields, `WEB_EDIT_TEXT`, `WEB_EMAIL_ADDRESS`, `WEB_PASSWORD`. Joplin long-press backspace uses Compose-safe DEL/resync path (`isJoplinEditor(info)` helper in `ImeController.kt`).
  - **Joplin/long-note cursor-jump invariant:** Joplin/CodeMirror delete-swipe starts in `relativeSelection = true` mode (base measured relative to `getTextBeforeSelection()`) and never issues `setSelection` with unverified offsets. On the first active swipe step it may call `ImeEditor.getVerifiedSelectionRange()`, which validates `ExtractedText` selection offsets against `getTextBeforeCursor` and `getSelectedText`; only then is a native highlight shown, and deletion still uses one hardware DEL when the highlighted text matches or relative per-code-point DEL events via `ImeController.deleteBeforeCursorWithKeyEvents`. `deleteSwipePreview` is an opt-out bubble controlled by `prefs.gestures.deleteKeySwipePreview` (default enabled). `handleUp` ignores the swipe when `repeatEmitted == true` without a left-swipe rebase, `handleMove` rebases from the current caret and resets the swipe origin after repeat, and only non-relative swipes restore `baseSelection` in `finishDeleteSwipe` when `swipe.active` is true. `ImeEditor.getSelectionRange()` falls back to `ExtractedText` (or returns `null`) when `getTextBeforeCursor` hits `SELECTION_LOOKBACK` (`10000`) instead of returning a clamped offset that would jump `setSelection` to an unrelated sentence.
- Typing smoothness / performance invariants:
  - `ImeKeyboardBox.kt` isolates `trackedOutputPointer` / `trackedPeekPointer` / `trackedMultiTapSeq` inside per-key `ImeKeyboardKeySlot` (never read at parent `Box` scope) and renders peek line / glide trail / glide preview in sibling `PeekAndGlideOverlay` / `GlidePreviewOverlay` composables so each tap recomposes only the affected key.
  - `ImeController.resyncContentAfterNativeEdit()` reads only `editor.getSurroundingText(50, 10)` (never `editor.getSelectionRange()` / `getTextBeforeCursor(10000, 0)` per keystroke); `commitTypedTextNatively()` skips `finishComposingText()` when composing is inactive. `SUGGESTION_DEBOUNCE_MS = 40L`.
  - `AndroidInteractionController.kt` remembers `systemTimingOptionsFlow` across recompositions.
  - `TeluguPhoneticTransliterator.kt` groups rules by first character (`*_BY_FIRST`) and avoids `raw.substring(index)` allocation in `appendVowelSign()`.
- Glide is fully offline (bundled dicts + user dict), `prefs.glide.enabled=true` by default. Legacy FlorisBoard gesture/glide code may remain commented reference.
- Settings must survive signature-mismatch restore where possible; keep preference definitions for backup/export compatibility even when hiding nonworking menus.
- Suggestions/personal data: local-only. Personal-data suggestions opt-in (`prefs.suggestion.allowPersonalDataSuggestions`, default OFF). Contacts suggestions require personal-data opt-in + contacts toggle + `READ_CONTACTS`; request Contacts permission only for contacts toggle. Email saving to personal dict is opt-in (`prefs.suggestion.learnEnteredEmails`).
- English & Telugu suggestions (`LatinLanguageProvider.kt`):
  - Dictionary assets: `data.json` (`49,981` words, freq `128..255` — note low-freq typos exist inside it, e.g. `teh`=155, `recieve`=131, `definately`=135, `seperate`=135), `te.json` (`60,043` words, freq `46..220` — never hardcode `255`/`128` fallbacks), `te_aliases.json` (`158,650` entries), `en_in_places.json`, and `ime/nlp/te_context.json` (no `en_context.json` bundled yet).
  - `en_in_places.json` uses precomputed `PlaceEntry(name, lower)` and competes by confidence inside `candidates` (exact match `0.97` at length >= 2; up to 2 prefix/word-boundary matches at length >= 3 scored `0.86`..`0.76`) instead of forcing up to 8 places ahead of dictionary/Telugu words.
  - English unambiguous contractions (`ENGLISH_CONTRACTIONS`, excluding ambiguous `ill`/`id`/`were`/`its`, recognized in `isExactInputMatch()`) and `COMMON_EN_TYPOS` are offered as manual suggestions (`0.985`, never auto-committed). Low-frequency known EN words (`freq <= 165`) also run adjacent-swap checks for swaps with `>= +60` frequency advantage.
  - Prefix completions use squared frequency weighting (`base * base`) to separate everyday words from obscure low-frequency `data.json` entries; adjacent-letter swaps on unknown words rank at `0.97` (manual).
  - `Dictionary.wordsByLength` buckets words by length and `boundedLevenshteinDistance()` accepts reusable scratch `IntArray` buffers across `findCorrections`, `findAliasCorrections`, and `glideCandidates`.
  - Telugu phonetic `aliasLookupKeys()` preserves exact input at index 0 (`0.995` boost), then adds folded vowels, `w`->`v`, `ai`<->`ay`/`ayi`, leading `ye`->`e`, `cch`/`chh`->`ch`, `yy`->`y`, trailing `ey`->`e`, `vu`/`vo`/`iy`/ending/progressive variants, unaspirated fallback (`bh`/`dh`/`gh`/`kh`/`ph`/`th`), and leading `d`->`dh`. Unlisted Telugu alias fallback uses `dictionary.maxFrequency` / `maxFrequency / 2`.
  - `NlpManager.kt` precompiles `WHITESPACE_REGEX`, `PERSONAL_TOKEN_REGEX`, `PERSONAL_HANDLE_REGEX`, hoists contact query constants (`CONTACT_PROJECTION`, `CONTACT_SELECTION`, `CONTACT_SORT`, `CONTACT_DATA_MIMES`) out of cursor loops, guards `suggestDirectly`/`clearSuggestions` with `internalSuggestionsGuard`, and propagates real `isPrivateSession = imeController.snapshotState().flags.isIncognitoMode` (never hardcode `false`).
- Security invariants:
  - `Storage.unzip` (`ime/io/Storages.kt`) normalizes paths to block Zip Slip (`..`/absolute/escape) and enforces streaming Zip Bomb caps (`10,000` entries, `128 MiB`/file, `512 MiB` total).
  - `ClipboardMediaProvider` uses `ConcurrentHashMap`, validates URI matcher/IDs, returns the `ORIENTATION` cursor directly in `query()`, validates `content://` `mediaUri` in `insert()`, and closes EXIF streams; `ClipboardFileStorage.insertFileFromBackupIfNotExisting` only accepts numeric filenames.
  - `FlorisCopyToClipboardActivity` and `FlorisAppActivity` extension imports accept `content://` URIs only; shared image preview decodes are capped at `2048px` and copied to clipboard only after decode succeeds.
  - Android 12+ `android:dataExtractionRules` points to `app/src/main/res/xml/data_extraction_rules.xml` (`<data-extraction-rules>` format), while `fullBackupContent` uses `backup_rules.xml` (`<full-backup-content>`).
  - `Devtools.generateLogcatDump()` uses `ProcessBuilder("logcat", "-d", "-t", "500")`, closes its reader with `.use`, caps output at 500 lines, and calls `process?.destroy()` in `finally`.
- Known open / low-priority items (full list in `docs/AI_CHANGELOG_AND_INVARIANTS.md`):
  - No offline `ime/nlp/en_context.json` is bundled yet (`ContextLanguageModel` returns `null` for `en`).
  - **Do not flip `TeluguPhoneticTransliterator.VOWEL_SIGNS` (`ee`->`ే`, `oo`->`ో`)**: verified against `te_aliases.json` (`ee`->`ే`: `13,718` vs `ీ`: `651`; `oo`->`ో`: `19,460` vs `ూ`: `1,125`). `STANDALONE_VOWELS["ee"]` maps to `ఈ`; leave unchanged unless explicitly requested.
  - `ImeEditor.getSurroundingText()` calls `getExtractedText` fallback if `getTextBeforeCursor`/`After` are empty; monitor in launcher/browser search bars.
- Themes: Indian names/small color icons; Chandan distinct from Chandra; white-based theme keeps highlighted Enter/Send.

## Fast workflow for AI agents
1. Identify the exact user-visible symptom/feature and the owning layer (settings UI, pref, controller/runtime, NLP/dictionary, assets).
2. `rg` for the relevant pref/key/string/action name; read only the touched files.
3. Make the smallest patch; reuse existing prefs/patterns/migrations.
4. Update strings/prefs/migrations when adding settings or persisted values.
5. Run focused checks possible without Android SDK (e.g. `git diff --check`, targeted `rg`/file review). Do not claim APK built/tested locally.
6. Commit one logical change with a clear message; report commit hash and which Actions artifact to test.
7. For bug fixes, state root cause, files changed, and user verification steps.

## Useful ripgrep entry points
- Pref: `rg -n "allowPersonalDataSuggestions|learnEnteredEmails|useContacts|doubleSpacePeriod" app/src/main/kotlin`
- Input actions: `rg -n "deletePrecisely|commitText|performEnter|onSmartbar" app/src/main/kotlin/dev/patrickgold/florisboard/ime/keyboard3`
- Suggestions: `rg -n "suggest|ClipboardSuggestionCandidate|personal data|contacts" app/src/main/kotlin/dev/patrickgold/florisboard/ime/nlp`
- Settings screen: `rg -n "KeyboardScreen|TypingScreen|ClipboardScreen|UserDictionaryScreen" app/src/main/kotlin/dev/patrickgold/florisboard/app/settings`
- CI/signing: `cat .github/workflows/android.yml`

## Do not
- Add network/analytics dependencies or permissions.
- Poll GitHub Actions.
- Reformat unrelated files or rename packages/appId.
- Remove pref keys needed for backup compatibility without migration-safe replacement.
- Copy proprietary Desh keyboard assets/models/data or reverse-engineer it (black-box behavior comparison only).

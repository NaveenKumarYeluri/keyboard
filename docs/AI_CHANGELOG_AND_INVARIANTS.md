# AI Reference: Recent Fixes, Invariants & Open Backlog

Read [`AGENTS.md`](../AGENTS.md) first for hard rules (offline/privacy-first, fixed CI signing, no local Gradle/SDK build, one commit per bug/feature). This document captures detailed technical context so future AI agents do not re-investigate solved issues or accidentally regress invariants.

## Important Repository Documents
- [`AGENTS.md`](../AGENTS.md) — Canonical agent onboarding guide and hard rules.
- [`CLAUDE.md`](../CLAUDE.md) — Entry point for Claude-based agents (points to `AGENTS.md`).
- [`.github/copilot-instructions.md`](../.github/copilot-instructions.md) — Entry point for GitHub Copilot (points to `AGENTS.md`).
- [`.github/workflows/android.yml`](../.github/workflows/android.yml) — Release APK CI build & fixed signing cache (`personal-signing-keystore-v1`).
- [`TE_DICTIONARY_NOTICE.md`](../TE_DICTIONARY_NOTICE.md) — Licensing/attribution notice for bundled Telugu dictionary assets.
- [`LANGUAGEPACKS.md`](../LANGUAGEPACKS.md) / [`LANGUAGEPACKS-CHINESE.md`](../LANGUAGEPACKS-CHINESE.md) — Upstream language-pack extension notes.
- [`ROADMAP.md`](../ROADMAP.md) — Upstream roadmap context (verify against personal fork rules in `AGENTS.md`).

---

## Bugs Found & Fixed (Key Commits)

| Commit | Area | Root Cause | Fix & Files |
|---|---|---|---|
| `4153a68` | Security | `Storage.unzip` lacked Zip Slip containment and Zip Bomb limits; `ClipboardMediaProvider` used unsynchronized `HashMap`, unvalidated URI IDs, and leaked EXIF streams; `ClipboardFileStorage` accepted arbitrary backup filenames; `FlorisCopyToClipboardActivity` / `FlorisAppActivity` accepted non-`content://` URIs and unbounded image decode | `ime/io/Storages.kt`, `ClipboardMediaProvider.kt`, `ClipboardFileStorage.kt`, `FlorisCopyToClipboardActivity.kt`, `FlorisAppActivity.kt` |
| `02b4247` | Perf (NLP) | `NlpManager.kt` recompiled regexes and allocated projection/MIME sets inside contact cursor loops | Precompiled `WHITESPACE_REGEX`, `PERSONAL_TOKEN_REGEX`, `PERSONAL_HANDLE_REGEX`; hoisted contact query constants; avoided intermediate `.map` lists |
| `d5f8821` | NLP (EN/TE) | `suggestIndiaPlaces()` forced up to 8 places ahead of dictionary/Telugu words from length 2; no common EN contractions; missing Tenglish variants | Precomputed `PlaceEntry`, confidence-based merge (exact `0.97` at len >= 2, <=2 prefix/word-boundary at len >= 3), `ENGLISH_CONTRACTIONS` (`0.985` manual), `w`->`v`, `ai`<->`ay`, trailing `ey`->`e`, unaspirated fallback |
| `eedb3f5` | Joplin Backspace | `PointerTracker.activeDeleteSwipe` remained active after `repeatEmitted == true` and `finishDeleteSwipe` restored stale `baseSelection` on every lift (`unitCount == 0`); `ImeEditor.getSelectionRange()` returned clamped `SELECTION_LOOKBACK` (`10000`) length, jumping `setSelection` to an unrelated earlier sentence | `PointerTracker.kt`, `ImeEditor.kt`, `ImeController.isJoplinEditor()` |
| `876f556` | NLP (EN/TE) | Missing unambiguous EN contractions; `te.json` has `maxFrequency = 220` (hardcoded `255`/`128` fallbacks inflated unlisted aliases) | Expanded `ENGLISH_CONTRACTIONS`, added `chh`->`ch`, normalized unlisted Telugu alias fallbacks to `maxFrequency` / `maxFrequency / 2` |
| `fb73c84` | Concurrency / DB | `NlpManager.suggestDirectly`/`clearSuggestions` bypassed `internalSuggestionsGuard`; `ClipboardMediaProvider.query()` discarded the `ORIENTATION` cursor and ran a second DB query | Guarded both methods with `internalSuggestionsGuard.withLock`; returned `ORIENTATION` cursor directly |
| `7e9bede` | Typing Smoothness | `ImeKeyboardBox` read pointer/glide flows at parent `Box` scope (recomposed all ~35 keys per tap); `resyncContentAfterNativeEdit()` called `getTextBeforeCursor(10000, 0)` per keystroke; `AndroidInteractionController` recreated `MutableStateFlow`; `TeluguPhoneticTransliterator` linearly scanned rule lists and allocated substrings | Isolated per-key `ImeKeyboardKeySlot` + sibling `PeekAndGlideOverlay`/`GlidePreviewOverlay`; `resyncContentAfterNativeEdit()` uses only `getSurroundingText(50, 10)`; skipped `finishComposingText()` when composing disabled; `SUGGESTION_DEBOUNCE_MS = 40L`; `remember { MutableStateFlow(...) }`; `*_BY_FIRST` maps + zero-alloc `av` check |
| `6b2fab6` | NLP Quality & Perf | `data.json` contains low-freq typos (`teh`=155, `recieve`=131, `definately`=135, `seperate`=135); `te_aliases.json` lacked `aindi`/`yenduku`/`vacchanu`/`cheyyi`/`danyavadalu`; `findCorrections()`/`glideCandidates()` scanned all 49,981 words and allocated 2 `IntArray`s per candidate | `COMMON_EN_TYPOS`, low-freq EN swap check (`freq <= 165`, swap advantage `>= +60`), squared prefix weighting (`base * base`), `ENGLISH_CONTRACTIONS` in `isExactInputMatch()`, TE `ai`->`ayi`, leading `ye`->`e`, `cch`->`ch`, `yy`->`y`, leading `d`->`dh`, `Dictionary.wordsByLength` + reusable `IntArray` scratch buffers |
| `6183d23` | Backup / Privacy / Devtools | `AndroidManifest.xml` pointed Android 12+ `dataExtractionRules` to `<full-backup-content>` XML; `NlpManager` hardcoded `isPrivateSession = false` (leaking clipboard/personal/contact suggestions in incognito mode); `Devtools.generateLogcatDump()` used deprecated `exec`, leaked reader/process, and had no line cap; `ClipboardMediaProvider.insert` did not check `content://` scheme | Added `res/xml/data_extraction_rules.xml`, updated `AndroidManifest.xml`, propagated real `isPrivateSession` in `NlpManager.kt`, hardened `Devtools.generateLogcatDump()` with `ProcessBuilder` + `.use` + 500-line cap + `destroy()`, checked `SCHEME_CONTENT` in `ClipboardMediaProvider.insert()` |
| `72463c2` | Crashes / Leaks / Unicode / Race | `ClipboardInputLayout` used `item.uri!!`, `width!!.toInt()`/`height!!.toInt()`, `popupItem!!`, never released `MediaMetadataRetriever`, and decoded full-res clipboard image bitmaps on the UI thread; `PointerTracker.launchExtendedLongPressJob` could fire on a newer key during fast typing; `ImeController.emitForwardDelete` split UTF-16 surrogate pairs (`substring(1)` / `charsAfter = 1`) | Guarded URIs/metadata/`activePopupItem`, released `MediaMetadataRetriever` in `finally`, capped clipboard image/video thumbnails to `512px`; passed `downId` to `launchExtendedLongPressJob` and checked `it.id == downId`; used `Character.charCount(textAfter.codePointAt(0))` in `emitForwardDelete` |
| *(this pass)* | Clipboard / Editor / Touch | `ClipboardManager.pasteItem` used `updateStateBlocking` (deadlock risk); `enforceExpiryDate` overflowed 32-bit `Int` (`* 60 * 1000`); `clearHistory` closed pinned items' media files; `enforceHistoryLimit`/`enforceExpiryDate` leaked deleted media files; `restoreHistory` was O(N²); `ClipboardItem.close` skipped `ItemType.VIDEO`; `ClipboardMediaProvider.insert` orphaned cloned files on failure; `ImeEditor.replaceText*Natively` risked `setSelection` jumps in Joplin; `ImeController.emitCompletion` fallback left `currentWordAfter`; `TouchModel` used `longPressKeyIds.first()` / `byKeyId[keyId]!!` | Added `ImeController.launchStateUpdate`; switched expiry math to `Long`; fixed `clearHistory` to close only unpinned items and closed evicted/expired/replaced items; made `restoreHistory` O(N); handled `ItemType.VIDEO` and null URI in `ClipboardItem.close`; cleaned up failed clones in `ClipboardMediaProvider.insert`; added `hasUnreliableSelectionOffsets()` in `ImeEditor`; deleted `currentWordBefore`/`currentWordAfter` in `emitCompletion` fallback; guarded empty/missing long-press key IDs in `TouchModel` |

---

## Verified Dictionary & Transliteration Facts (Do Not Guess)
Measured directly against bundled assets in `app/src/main/assets/ime/`:
- `dict/data.json`: `49,981` English entries, frequency range `128..255` (compressed — hence squared weighting for prefix completions). Contains low-frequency typos (`teh`=155, `recieve`=131, `definately`=135, `seperate`=135).
- `dict/te.json`: `60,043` Telugu entries, frequency range `46..220` (do **not** hardcode `255`/`128` fallbacks).
- `dict/te_aliases.json`: `158,650` Romanized-to-Telugu entries.
- `nlp/te_context.json`: bundled offline Telugu n-gram model (~2.4 MB). **No `en_context.json` is bundled yet.**
- **`ee`/`oo` ratio in `te_aliases.json`:** `ee` -> `ే` (`13,718`) vs `ీ` (`651`), and `oo` -> `ో` (`19,460`) vs `ూ` (`1,125`). **Do not flip `TeluguPhoneticTransliterator.VOWEL_SIGNS` (`ee`->`ే`, `oo`->`ో`)** — it matches the bundled dataset strongly. `STANDALONE_VOWELS["ee"]` maps to `ఈ` (`\u0C08`); leave unchanged unless explicitly requested.

---

## Known Open / Low-Priority Backlog
- No offline `app/src/main/assets/ime/nlp/en_context.json` is bundled yet (`ContextLanguageModel` returns `null` for `en`).
- `ImeEditor.getSurroundingText()` falls back to `getExtractedText` when `getTextBeforeCursor`/`After` are empty; monitor behavior in launcher/browser search bars.
- `AndroidInteractionController` maps `audioFeatKeyPress`/`hapticFeatKeyPress` as placeholders for key release events.
- `app/src/main/kotlin/dev/patrickgold/florisboard/ime/nlp/han/HanShapeBasedLanguageProvider.kt` and `LanguagePackExtension.kt` retain upstream `FIXME`s (inactive for EN/TE personal fork).

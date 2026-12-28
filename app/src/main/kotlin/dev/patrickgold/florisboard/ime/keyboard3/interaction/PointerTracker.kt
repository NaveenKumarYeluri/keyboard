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

import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToDown
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastAll
import androidx.compose.ui.util.fastCoerceAtLeast
import androidx.compose.ui.util.fastCoerceIn
import androidx.compose.ui.util.fastFold
import androidx.compose.ui.util.fastForEach
import dev.patrickgold.florisboard.app.FlorisPreferenceStore
import dev.patrickgold.florisboard.ime.keyboard3.EditorSelection
import dev.patrickgold.florisboard.ime.keyboard3.ImeActions
import dev.patrickgold.florisboard.ime.keyboard3.ImeController
import dev.patrickgold.florisboard.ime.keyboard3.LocalImeController
import dev.patrickgold.florisboard.ime.keyboard3.OperationUnit
import dev.patrickgold.florisboard.ime.keyboard3.touch.InputShiftState
import dev.patrickgold.florisboard.ime.keyboard3.touch.TouchKey
import dev.patrickgold.florisboard.ime.keyboard3.touch.TouchKeyboard
import dev.patrickgold.florisboard.ime.text.gestures.SwipeAction
import dev.patrickgold.jetpref.datastore.model.collectAsState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.getAndUpdate
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.k3lp.lib.text.K3String
import org.k3lp.lib.text.asK3String
import org.k3lp.model.K3Model
import org.k3lp.model.layer.K3LayerId
import kotlin.math.abs
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.pow
import kotlin.time.Duration

sealed interface TrackedPointer {
    val id: PointerId
    val down: PointerInputChange
    val downKey: TouchKey

    data class Peek(
        override val id: PointerId,
        override val down: PointerInputChange,
        override val downKey: TouchKey,
        val downLayerId: K3LayerId,
        val downInputShiftState: InputShiftState,
        val peekLayerId: K3LayerId,
        val peekKey: TouchKey?,
        val peekLine: PeekLine?,
        val peekMustSwitchBack: Boolean,
    ) : TrackedPointer

    data class Output(
        override val id: PointerId,
        override val down: PointerInputChange,
        override val downKey: TouchKey,
        val longPress: LongPress,
        val repeatJob: Job?,
        val directLongPressActionEmitted: Boolean = false,
        val repeatEmitted: Boolean = false,
    ) : TrackedPointer
}

data class TrackedMultiTapSeq(
    val touchKey: TouchKey,
    val multiTapIndex: Int,
    val commitJob: Job?,
    val commit: suspend () -> Unit,
    val cycleNext: suspend () -> Unit,
)

data class PeekLine(
    val start: Offset,
    val end: Offset,
)

/**
 * State for the Gboard-style swipe-to-delete gesture. Text is only selected while the finger
 * moves; deletion is committed on lift, so reversing the swipe always restores the text.
 */
data class DeleteSwipe(
    val start: Offset,
    val action: SwipeAction,
    val unitPx: Float,
    val baseSelection: EditorSelection,
    val baseTextBefore: String,
    val baseSelectedText: String = "",
    /**
     * True while [baseSelection] is measured relative to [baseTextBefore] because absolute
     * InputConnection selection offsets are not yet verified. No native `setSelection` is issued
     * in this mode. Joplin starts here and switches to verified absolute offsets when available.
     */
    val relativeSelection: Boolean = false,
    /**
     * Deletion must go through relative hardware DEL events (Joplin/CodeMirror), either because
     * offsets are relative or because a verified native highlight is currently active.
     */
    val useRelativeDelete: Boolean = false,
    val currentSelection: EditorSelection? = null,
    val unitCount: Int = 0,
    val active: Boolean = false,
)

enum class SpaceBarSwipeDirection {
    LEFT,
    RIGHT,
    UP,
}

/**
 * State for a spacebar swipe. Cursor movements are applied incrementally while the finger moves,
 * while all other configured actions are deferred until the finger is lifted.
 */
data class SpaceBarSwipe(
    val start: Offset,
    val unitPx: Float,
    val thresholdPx: Float,
    val direction: SpaceBarSwipeDirection? = null,
    val lastPosition: Offset = start,
    val unitCount: Int = 0,
    val executedCount: Int = 0,
    val active: Boolean = false,
)

/**
 * State for a glide. [sequence] is the decoded word from intentional turns; [rawSequence] keeps every
 * crossed letter as an alternate decoding for straight segments where turns miss interior letters.
 */
data class GlideSwipe(
    val start: Offset,
    val layerId: K3LayerId,
    val sequence: String,
    val lastKey: TouchKey? = null,
    val lastPosition: Offset = start,
    val active: Boolean = false,
    val rawSequence: String = sequence,
    val glideKeyCount: Int = 1,
    val lastSamplePosition: Offset = start,
    val lastStepDirection: Offset? = null,
    val lastSampleKey: TouchKey? = null,
    val lastCommittedPosition: Offset = start,
    val lastCommittedKey: TouchKey? = null,
)

/** A single sampled point of a glide trail, with the time it was recorded. */
data class GlideTrailPoint(
    val position: Offset,
    val time: Long,
)

private fun SwipeAction.supportsDeleteSwipe(): Boolean = when (this) {
    SwipeAction.DELETE_CHARACTERS_PRECISELY,
    SwipeAction.SELECT_CHARACTERS_PRECISELY,
    SwipeAction.DELETE_WORDS_PRECISELY,
    SwipeAction.SELECT_WORDS_PRECISELY -> true
    else -> false
}

private fun SwipeAction.usesWordUnits(): Boolean = when (this) {
    SwipeAction.DELETE_WORDS_PRECISELY,
    SwipeAction.SELECT_WORDS_PRECISELY -> true
    else -> false
}

private fun SwipeAction.commitsDeletion(): Boolean = when (this) {
    SwipeAction.DELETE_CHARACTERS_PRECISELY,
    SwipeAction.DELETE_WORDS_PRECISELY -> true
    else -> false
}

private data class LastUpKey(
    val touchKey: TouchKey,
    val uptimeMillis: Long,
)

private val ASCII_SPACE = " ".asK3String()

private const val GESTURE_FEEDBACK_STEP = 4
private const val DELETE_SWIPE_PREVIEW_CODE_POINTS = 24

private fun TouchKey.isSpaceKey(): Boolean = attrs.output == ASCII_SPACE

/** Accepts single Latin letters and Telugu glyph keys, but not actions, symbols or punctuation. */
private fun String.isGlideTextOutput(): Boolean {
    if (isEmpty()) return false
    if (length == 1 && (this[0] in 'a'..'z' || this[0] in 'A'..'Z')) return true
    var index = 0
    var codePointCount = 0
    while (index < length) {
        val codePoint = codePointAt(index)
        if (codePoint !in 0x0C00..0x0C7F) return false
        index += Character.charCount(codePoint)
        codePointCount++
        if (codePointCount > 3) return false
    }
    return true
}

private fun TouchKey.glideOutput(): String? {
    val output = attrs.output as? K3String ?: return null
    return output.toText().takeIf { it.isGlideTextOutput() }
}

// TODO the sync of this class is a bit messy
class PointerTracker(
    val touchKeyboard: TouchKeyboard,
    val imeController: ImeController,
    val interactionController: InteractionController,
    val showSimplePopups: Boolean,
    val peekDistanceSqMin: Float,
    val deleteSwipeAction: SwipeAction,
    val deleteSwipeUnitPx: Float,
    val spaceBarSwipeUnitPx: Float,
    val spaceBarSwipeThresholdPx: Float,
    val gestureSlopPx: Float,
) {
    private val prefs by FlorisPreferenceStore
    private val mutationGuard = Mutex()

    val trackedPeekPointer: StateFlow<TrackedPointer.Peek?>
        field = MutableStateFlow(null)

    val trackedOutputPointer: StateFlow<TrackedPointer.Output?>
        field = MutableStateFlow(null)

    val trackedMultiTapSeq: StateFlow<TrackedMultiTapSeq?>
        field = MutableStateFlow(null)

    /** Sampled glide trail points for the current or just-finished glide. */
    val glideTrailPoints: StateFlow<List<GlideTrailPoint>>
        field = MutableStateFlow(emptyList())

    /** Current glide sequence shown as a preview while gliding. */
    val glidePreview: StateFlow<String>
        field = MutableStateFlow("")

    /** Letters currently selected by a backspace delete-swipe, shown above the keyboard. */
    val deleteSwipePreview: StateFlow<String>
        field = MutableStateFlow("")

    private var lastUpKeyState: LastUpKey? = null

    // Gesture state is intentionally not part of trackedOutputPointer: updating that StateFlow on
    // every pointer move recomposes every key in the keyboard and is the main source of swipe lag.
    private var activeDeleteSwipe: DeleteSwipe? = null
    private var activeSpaceBarSwipe: SpaceBarSwipe? = null
    private var activeGlide: GlideSwipe? = null
    private var lastGlidePreviewUpdateMs = 0L
    private val trailClearHandler = android.os.Handler(android.os.Looper.getMainLooper())
    private val trailClearRunnable = Runnable {
        glideTrailPoints.value = emptyList()
    }

    suspend fun mutateLocked(action: suspend PointerTracker.() -> Unit) {
        mutationGuard.withLock { action() }
    }

    context(scope: CoroutineScope)
    suspend fun handleDown(down: PointerInputChange, size: IntSize) {
        val lastUpKey = lastUpKeyState

        trackedPeekPointer.value?.let { trackedPointer ->
            if (trackedPointer.peekKey != null) {
                handleUp(down.copy(id = trackedPointer.id), size)
            }
        }
        trackedOutputPointer.value?.let { trackedPointer ->
            handleUp(down.copy(id = trackedPointer.id), size)
        }

        val downLayerId = imeController.snapshotState().touchLayerId
        val downKey = touchKeyboard.findKey(downLayerId, down.position.normalized(size)) ?: return

        val timingOptions = interactionController.activeTimingOptions.value
        val keyRepeatTimeout = timingOptions.getKeyRepeatTimeout(downKey.attrs.output)
        val keyRepeatDelay = timingOptions.getKeyRepeatDelay(downKey.attrs.output)
        val longPressTimeout = timingOptions.getLongPressTimeout(downKey.attrs.output)
        val doubleTapTimeout = timingOptions.doubleTapTimeout

        val peekLayerId = downKey.attrs.layerId
        deleteSwipePreview.value = ""
        val editorInfo = imeController.snapshotState().editor.info
        val isJoplinEditor = imeController.isJoplinEditor(editorInfo)
        // Joplin/CodeMirror exposes unreliable absolute selection offsets over InputConnection.
        // Native setSelection would jump to an unrelated earlier sentence there, so Joplin uses
        // the relative delete-only path (DEL key events) instead of absolute selection modes.
        val isDeleteSwipeKey = downKey.attrs.output == ImeActions.Backspace &&
            deleteSwipeAction.supportsDeleteSwipe() &&
            !editorInfo.isRawInputEditor &&
            (!isJoplinEditor || deleteSwipeAction.commitsDeletion())
        val isSpaceBarKey = downKey.isSpaceKey()
        if (peekLayerId != null) {
            // this is a peek key action
            trackedMultiTapSeq.value?.let { multiTapSeq ->
                multiTapSeq.commit()
            }
            val downInputShiftState: InputShiftState
            imeController.updateState {
                downInputShiftState = state.flags.inputShiftState
                if (downKey.isShiftKey) {
                    val isDoubleTap = lastUpKey != null && lastUpKey.touchKey.isShiftKey &&
                        (down.uptimeMillis - lastUpKey.uptimeMillis) < doubleTapTimeout.inWholeMilliseconds
                    cycleInputShiftState(isDoubleTap)
                } else {
                    switchTouchLayer(peekLayerId)
                }
            }
            trackedPeekPointer.value = TrackedPointer.Peek(
                id = down.id,
                down = down,
                downKey = downKey,
                downLayerId = downLayerId,
                downInputShiftState = downInputShiftState,
                peekLayerId = peekLayerId,
                peekKey = null,
                peekLine = null,
                peekMustSwitchBack = false,
            )
            interactionController.performFeedback(InteractionKind.KeyPress)
        } else {
            activeDeleteSwipe = if (isDeleteSwipeKey) {
                val editor = imeController.snapshotState().editor
                val baseTextBefore = editor.getTextBeforeSelection()
                val baseSelection = if (isJoplinEditor) {
                    baseTextBefore?.let { EditorSelection(it.length, it.length) }
                } else {
                    editor.getSelectionRange()
                }
                if (baseSelection != null && baseTextBefore != null) {
                    DeleteSwipe(
                        start = down.position,
                        action = deleteSwipeAction,
                        unitPx = deleteSwipeUnitPx,
                        baseSelection = baseSelection,
                        baseTextBefore = baseTextBefore,
                        baseSelectedText = if (isJoplinEditor || baseSelection.end > baseSelection.start) {
                            editor.getSelectedText()
                        } else {
                            ""
                        },
                        relativeSelection = isJoplinEditor,
                        useRelativeDelete = isJoplinEditor,
                    )
                } else {
                    null
                }
            } else {
                null
            }
            activeSpaceBarSwipe = if (isSpaceBarKey) {
                SpaceBarSwipe(
                    start = down.position,
                    unitPx = spaceBarSwipeUnitPx,
                    thresholdPx = spaceBarSwipeThresholdPx,
                )
            } else {
                null
            }
            activeGlide = if (prefs.glide.enabled.get()) {
                downKey.glideOutput()?.let { output ->
                    GlideSwipe(
                        start = down.position,
                        layerId = downLayerId,
                        sequence = output,
                        lastKey = downKey,
                        rawSequence = output,
                        lastSampleKey = downKey,
                        lastCommittedKey = downKey,
                    )
                }
            } else {
                null
            }
            if (activeGlide != null) {
                trailClearHandler.removeCallbacks(trailClearRunnable)
                glideTrailPoints.value = emptyList()
                glidePreview.value = ""
                lastGlidePreviewUpdateMs = 0L
            }
            trackedOutputPointer.value = TrackedPointer.Output(
                id = down.id,
                down = down,
                downKey = downKey,
                longPress = if (downKey.isSuitableForPopup || downKey.directLongPressAction != null || isSpaceBarKey) {
                    val anchorBounds = downKey.bounds.let { bounds ->
                        // TODO this is only tested for PHONE_PORTRAIT, test+fix other form factors!
                        val w = 0.1f
                        val h = bounds.height * 0.9f
                        val x = (bounds.bottomCenter.x - w / 2f).fastCoerceIn(0f, (1f - w).coerceAtLeast(0f))
                        val y = bounds.bottom - h * 2.3f
                        Rect(
                            offset = Offset(x, y),
                            size = Size(w, h),
                        )
                    }
                    LongPress(
                        anchorBounds = anchorBounds,
                        simpleBounds = if (showSimplePopups && downKey.isSuitableForSimplePopup) {
                            anchorBounds.copy(
                                bottom = anchorBounds.bottom + anchorBounds.height * 1.2f,
                            )
                        } else Rect.Zero,
                        simpleLabel = downKey.display,
                        simpleIndicateExtended = downKey.isSuitableForExtendedPopup,
                        extendedBounds = Rect.Zero,
                        extendedKeys = downKey.extendedPopupKeys,
                        extendedFocusedIndex = 0,
                        extendedJob = if (downKey.isSuitableForExtendedPopup || downKey.directLongPressAction != null || isSpaceBarKey) {
                            launchExtendedLongPressJob(down.id, longPressTimeout)
                        } else null,
                    )
                } else LongPress.None,
                repeatJob = if (downKey.isRepeatable) {
                    scope.launch {
                        delay(keyRepeatTimeout)
                        while (isActive) {
                            // A swipe starts by cancelling this job and clearing repeatJob. Check
                            // again before emitting so a wake-up racing the cancellation cannot
                            // delete a character behind the delete-swipe selection.
                            val beforeEmit = trackedOutputPointer.value?.takeIf { it.id == down.id } ?: break
                            if (beforeEmit.repeatJob == null) break
                            imeController.updateState {
                                downKey.attrs.output?.let { emit(it) }
                            }
                            val afterEmit = trackedOutputPointer.value?.takeIf { it.id == down.id } ?: break
                            if (afterEmit.repeatJob == null) break
                            trackedOutputPointer.value = afterEmit.copy(repeatEmitted = true)
                            interactionController.performFeedback(InteractionKind.KeyRepeat)
                            delay(keyRepeatDelay)
                        }
                    }
                } else null,
            )
            trackedMultiTapSeq.value.let { multiTapSeq ->
                if (multiTapSeq != null) {
                    if (multiTapSeq.touchKey !== downKey) {
                        multiTapSeq.commit()
                    } else if (downKey.multiTapKeys.isNotEmpty()) {
                        multiTapSeq.cycleNext()
                    }
                } else if (downKey.multiTapKeys.isNotEmpty()) {
                    val commit = suspend commit@{
                        val multiTapSeq = trackedMultiTapSeq.value ?: return@commit
                        val multiTapKey = multiTapSeq.touchKey.multiTapKeys.getOrNull(multiTapSeq.multiTapIndex)
                            ?: return@commit
                        val output = multiTapKey.data.output ?: return@commit
                        imeController.updateState {
                            emit(output)
                        }
                        trackedMultiTapSeq.value = null
                    }
                    val cycleNext = suspend cycleNext@{
                        val multiTapSeq = trackedMultiTapSeq.value ?: return@cycleNext
                        multiTapSeq.commitJob?.cancel()
                        val newIndex = (multiTapSeq.multiTapIndex + 1) % multiTapSeq.touchKey.multiTapKeys.size.fastCoerceAtLeast(1)
                        trackedMultiTapSeq.value = multiTapSeq.copy(
                            multiTapIndex = newIndex,
                            commitJob = null,
                        )
                    }
                    trackedMultiTapSeq.value = TrackedMultiTapSeq(
                        touchKey = downKey,
                        multiTapIndex = 0,
                        commitJob = null,
                        commit = commit,
                        cycleNext = cycleNext,
                    )
                }
            }
            interactionController.performFeedback(InteractionKind.KeyPress)
        }
    }

    suspend fun handleMove(move: PointerInputChange, size: IntSize) {
        trackedPeekPointer.value?.takeIf { it.id == move.id }?.let { trackedPointer ->
            val distanceSq = (move.position - trackedPointer.down.position).getDistanceSquared()
            if (trackedPointer.peekLine != null || distanceSq >= peekDistanceSqMin) {
                val newPeekKey = touchKeyboard.findKey(trackedPointer.peekLayerId, move.position.normalized(size))
                trackedPeekPointer.value = trackedPointer.copy(
                    peekKey = newPeekKey,
                    peekLine = PeekLine(trackedPointer.down.position, move.position),
                    peekMustSwitchBack = true,
                )
            }
        }
        trackedOutputPointer.value?.takeIf { it.id == move.id }?.let { pointerAtMove ->
            var trackedPointer = pointerAtMove
            val swipeCandidate = activeDeleteSwipe != null || activeSpaceBarSwipe != null || activeGlide != null
            if (swipeCandidate &&
                (move.position - pointerAtMove.down.position).getDistanceSquared() >= gestureSlopPx * gestureSlopPx
            ) {
                // Kill long-press popups and key repeat as soon as a real swipe starts. Waiting for
                // unitCount/slop recognition let these jobs fire first and either blocked spacebar
                // swipe updates entirely (directLongPressActionEmitted) or deleted text behind the
                // delete-swipe selection.
                val longPressJob = pointerAtMove.longPress.extendedJob
                val repeatJob = pointerAtMove.repeatJob
                if (longPressJob?.isActive == true || repeatJob?.isActive == true) {
                    longPressJob?.cancel()
                    repeatJob?.cancel()
                    trackedPointer = pointerAtMove.copy(longPress = LongPress.None, repeatJob = null)
                    trackedOutputPointer.value = trackedPointer
                }
            }
            if (activeDeleteSwipe != null) {
                val swipe = activeDeleteSwipe ?: return@let
                if (trackedPointer.repeatEmitted) {
                    val leftDistance = max(0f, swipe.start.x - move.position.x)
                    if (leftDistance < gestureSlopPx) return@let
                    // Key repeat already deleted characters while the finger was held. Once the
                    // finger starts a clear left swipe, stop repeating and start a delete-selection
                    // from the current caret so the remaining characters highlight before deletion.
                    trackedPointer.repeatJob?.cancel()
                    val editor = imeController.snapshotState().editor
                    val newBaseTextBefore = editor.getTextBeforeSelection()
                    if (newBaseTextBefore == null) return@let
                    val useRelativeBase = swipe.useRelativeDelete || swipe.relativeSelection
                    val newBaseSelection = if (useRelativeBase) {
                        EditorSelection(newBaseTextBefore.length, newBaseTextBefore.length)
                    } else {
                        editor.getSelectionRange() ?: return@let
                    }
                    val newBaseSelectedText = editor.getSelectedText()
                    trackedPointer = trackedPointer.copy(
                        longPress = LongPress.None,
                        repeatJob = null,
                        repeatEmitted = false,
                    )
                    trackedOutputPointer.value = trackedPointer
                    activeDeleteSwipe = swipe.copy(
                        // Start measuring selection from the point where the swipe begins after
                        // the repeat, not from the original touch-down, so the selection does
                        // not jump by the already-deleted travel distance.
                        start = move.position,
                        baseSelection = newBaseSelection,
                        baseTextBefore = newBaseTextBefore,
                        baseSelectedText = newBaseSelectedText,
                        relativeSelection = useRelativeBase,
                        currentSelection = null,
                        unitCount = 0,
                        active = false,
                    )
                    deleteSwipePreview.value = ""
                }
                updateDeleteSwipe(move)
                return@let
            }
            if (activeSpaceBarSwipe != null) {
                updateSpaceBarSwipe(trackedPointer, move)
                return@let
            }
            if (trackedPointer.longPress.shouldShowExtendedPopup()) {
                // While the extended popup is visible, movement only selects a popup key and must
                // never be treated as a glide across the underlying keyboard.
                updateExtendedPopupFocus(trackedPointer, move.position.normalized(size))
                return@let
            }
            if (activeGlide != null) {
                updateGlide(move, size)
            }
        }
    }

    /** Maps a keyboard-normalized pointer position directly onto the visible popup grid. */
    private fun updateExtendedPopupFocus(pointer: TrackedPointer.Output, normalizedPosition: Offset) {
        val longPress = pointer.longPress
        val bounds = longPress.extendedBounds
        val position = Offset(
            x = normalizedPosition.x.fastCoerceIn(bounds.left, (bounds.right - 0.001f).coerceAtLeast(bounds.left)),
            y = normalizedPosition.y.fastCoerceIn(bounds.top, (bounds.bottom - 0.001f).coerceAtLeast(bounds.top)),
        )
        val newFocusedIndex = longPress.getNearestKeyIndex(position)
        if (newFocusedIndex != longPress.extendedFocusedIndex) {
            trackedOutputPointer.value = pointer.copy(
                longPress = longPress.copy(extendedFocusedIndex = newFocusedIndex),
            )
        }
    }

    private fun updateGlide(move: PointerInputChange, size: IntSize) {
        val glide = activeGlide ?: return
        // A small movement is a sloppy tap, not a glide. Require a real journey across at least two
        // letter keys before a tap is replaced with a glide commit.
        val activationPx = gestureSlopPx * 1.5f
        val distanceFromStartSq = (move.position - glide.start).getDistanceSquared()
        if (!glide.active && distanceFromStartSq < activationPx * activationPx) {
            return
        }
        // Sample along the travelled segment: fast pointer events can otherwise skip whole keys.
        val from = glide.lastPosition
        val to = move.position
        val segmentDistance = (to - from).getDistance()
        val stepPx = (gestureSlopPx * 0.5f).fastCoerceAtLeast(1f)
        val steps = max(1, floor(segmentDistance / stepPx).toInt())
        val minStepPx = (gestureSlopPx * 0.25f).fastCoerceAtLeast(1f)
        val turnSegmentPx = gestureSlopPx * 1.25f

        var sequence = glide.sequence
        var rawSequence = glide.rawSequence
        var glideKeyCount = glide.glideKeyCount
        var lastKey = glide.lastKey
        var lastCommittedKey = glide.lastCommittedKey
        var lastSamplePosition = glide.lastSamplePosition
        var lastStepDirection = glide.lastStepDirection
        var lastSampleKey = glide.lastSampleKey
        var lastCommittedPosition = glide.lastCommittedPosition

        for (step in 1..steps) {
            val position = if (steps == 1) {
                to
            } else {
                from + (to - from) * (step.toFloat() / steps)
            }
            val key = touchKeyboard.findKey(glide.layerId, position.normalized(size))
            val output = key?.glideOutput()
            if (key != null) {
                if (output != null && key !== lastKey) {
                    rawSequence += output
                    glideKeyCount++
                }
                lastKey = key
            }

            // Glide typing is a path of intentional turns. Compare consecutive direction vectors;
            // a sharp change means the previous sample was a letter the user steered through. Keys
            // merely crossed on a straight segment are ignored, which removes the random extra
            // letters the old "every crossed key" decoder produced.
            val stepVector = position - lastSamplePosition
            val stepLength = stepVector.getDistance()
            if (stepLength >= minStepPx) {
                val stepDirection = stepVector / stepLength
                val previousDirection = lastStepDirection
                val travelled = (position - lastCommittedPosition).getDistance()
                if (previousDirection != null && travelled >= turnSegmentPx &&
                    stepDirection.x * previousDirection.x + stepDirection.y * previousDirection.y < 0.75f
                ) {
                    val turnKey = lastSampleKey
                    val turnOutput = turnKey?.glideOutput()
                    if (turnKey != null && turnKey !== lastCommittedKey && turnOutput != null) {
                        sequence += turnOutput
                        lastCommittedKey = turnKey
                        lastCommittedPosition = lastSamplePosition
                    }
                }
                lastStepDirection = stepDirection
            }
            lastSamplePosition = position
            if (output != null) {
                lastSampleKey = key
            }
        }

        val active = glide.active || (distanceFromStartSq >= activationPx * activationPx && glideKeyCount >= 2)
        activeGlide = glide.copy(
            sequence = sequence,
            rawSequence = rawSequence,
            glideKeyCount = glideKeyCount,
            lastKey = lastKey,
            lastPosition = to,
            active = active,
            lastSamplePosition = lastSamplePosition,
            lastStepDirection = lastStepDirection,
            lastSampleKey = lastSampleKey,
            lastCommittedPosition = lastCommittedPosition,
            lastCommittedKey = lastCommittedKey,
        )

        val now = android.os.SystemClock.elapsedRealtime()
        if (prefs.glide.showTrail.get()) {
            glideTrailPoints.update { it + GlideTrailPoint(to, now) }
        }
        if (prefs.glide.showPreview.get() &&
            now - lastGlidePreviewUpdateMs >= prefs.glide.previewRefreshDelay.get()
        ) {
            lastGlidePreviewUpdateMs = now
            glidePreview.value = sequence
        }
    }

    /** Adds the release key; the crossed-key path stays available as an alternate decoding. */
    private fun finalizeGlideSequence(
        glide: GlideSwipe,
        up: PointerInputChange,
        size: IntSize,
    ): String {
        val key = touchKeyboard.findKey(glide.layerId, up.position.normalized(size))
        val output = key?.glideOutput()
        var sequence = glide.sequence
        if (key != null && output != null && key !== glide.lastCommittedKey) {
            sequence += output
        }
        if (sequence.codePointCount(0, sequence.length) < 2 &&
            glide.rawSequence.codePointCount(0, glide.rawSequence.length) >= 2
        ) {
            sequence = glide.rawSequence
        }
        return sequence
    }

    private suspend fun updateDeleteSwipe(
        move: PointerInputChange,
        force: Boolean = false,
    ) {
        var swipe = activeDeleteSwipe ?: return
        val distancePx = max(0f, swipe.start.x - move.position.x)
        val usesWords = swipe.action.usesWordUnits()
        // Characters advance one at a time; words use a wider unit so a word swipe is not
        // uncontrollably fast with the fine character unit.
        val effectiveUnitPx = if (usesWords) swipe.unitPx * 4f else swipe.unitPx
        val unitCount = max(0, floor(distancePx / effectiveUnitPx).toInt())
        // The baseline text is captured at touch-down, so selection is always measured against a
        // fixed string and never has to re-read a selection that is itself moving.
        if (!force && unitCount == swipe.unitCount) {
            return
        }
        // Joplin starts in relative mode (cheap, no ExtractedText IPC on every tap). Once a real
        // swipe exists, try to resolve validated absolute offsets so its native selection highlight
        // can be shown too; if validation fails we stay relative and still show the preview.
        if (unitCount > 0 && swipe.useRelativeDelete && swipe.relativeSelection) {
            val resolved = imeController.snapshotState().editor.getVerifiedSelectionRange()
            if (resolved != null && resolved.end - resolved.start == swipe.baseSelectedText.length) {
                swipe = swipe.copy(
                    baseSelection = resolved,
                    relativeSelection = false,
                )
                activeDeleteSwipe = swipe
            }
        }
        val unit = if (usesWords) OperationUnit.WORDS else OperationUnit.CHARACTERS
        val targetSelection = imeController.snapshotState().editor.selectionBefore(
            count = unitCount,
            unit = unit,
            base = swipe.baseSelection,
            textBefore = swipe.baseTextBefore,
        )

        val preview = if (prefs.gestures.deleteKeySwipePreview.get()) {
            deleteSwipePreviewText(swipe, targetSelection)
        } else {
            ""
        }
        if (deleteSwipePreview.value != preview) {
            deleteSwipePreview.value = preview
        }
        if (!force && unitCount / GESTURE_FEEDBACK_STEP != swipe.unitCount / GESTURE_FEEDBACK_STEP) {
            interactionController.performFeedback(InteractionKind.GestureSwipe)
        }
        // Editors with unreliable selection offsets (Joplin) cannot use setSelection without
        // jumping the cursor; they still get the on-keyboard preview and relative DEL on lift.
        if (!swipe.relativeSelection) {
            imeController.updateState {
                updateSelectionFromGesture(targetSelection, syncState = false)
            }
        }

        activeDeleteSwipe = swipe.copy(
            currentSelection = targetSelection,
            unitCount = unitCount,
            active = swipe.active || unitCount > 0,
        )
    }

    /**
     * Builds the text shown in the keyboard preview for the letters that would be deleted if the
     * finger were lifted now. The selected suffix is always derived from the fixed base text
     * captured at gesture start, so reversing the swipe shrinks the preview again.
     */
    private fun deleteSwipePreviewText(swipe: DeleteSwipe, target: EditorSelection): String {
        if (target.end <= target.start) return ""
        val beforeCount = (swipe.baseSelection.start - target.start).coerceIn(0, swipe.baseTextBefore.length)
        val beforeText = if (beforeCount > 0) swipe.baseTextBefore.takeLast(beforeCount) else ""
        val selectedText = if (swipe.baseSelectedText.isNotEmpty()) {
            swipe.baseSelectedText
        } else {
            ""
        }
        val full = beforeText + selectedText
        if (full.isEmpty()) return ""
        val codePoints = full.codePointCount(0, full.length)
        if (codePoints <= DELETE_SWIPE_PREVIEW_CODE_POINTS) return full
        val cut = full.offsetByCodePoints(0, codePoints - DELETE_SWIPE_PREVIEW_CODE_POINTS)
        return "…" + full.substring(cut)
    }

    private suspend fun updateSpaceBarSwipe(
        trackedPointer: TrackedPointer.Output,
        move: PointerInputChange,
    ) {
        // A long-press that already fired must no longer block a swipe which started afterwards;
        // the early-move cancellation in handleMove normally prevents this anyway.
        if (trackedPointer.repeatEmitted) return
        val swipe = activeSpaceBarSwipe ?: return
        val dx = move.position.x - swipe.start.x
        val dy = move.position.y - swipe.start.y
        val absX = abs(dx)
        val absY = abs(dy)

        // Follow the finger instead of locking the first direction. Hysteresis only flips once the
        // finger is clearly past the threshold on the other side, so it cannot flap near the start.
        val currentDirection = swipe.direction
        val direction = when (currentDirection) {
            null -> when {
                max(absX, absY) < swipe.thresholdPx -> return
                absX >= absY -> if (dx < 0f) SpaceBarSwipeDirection.LEFT else SpaceBarSwipeDirection.RIGHT
                dy < 0f -> SpaceBarSwipeDirection.UP
                else -> return // downward swipes are intentionally ignored
            }
            SpaceBarSwipeDirection.UP -> when {
                absY >= swipe.thresholdPx && absY >= absX -> SpaceBarSwipeDirection.UP
                absX >= swipe.thresholdPx && absX > absY -> {
                    if (dx < 0f) SpaceBarSwipeDirection.LEFT else SpaceBarSwipeDirection.RIGHT
                }
                else -> SpaceBarSwipeDirection.UP
            }
            else -> when {
                dx <= -swipe.thresholdPx -> SpaceBarSwipeDirection.LEFT
                dx >= swipe.thresholdPx -> SpaceBarSwipeDirection.RIGHT
                absY >= swipe.thresholdPx && absY > absX && dy < 0f -> SpaceBarSwipeDirection.UP
                else -> currentDirection
            }
        }
        val action = when (direction) {
            SpaceBarSwipeDirection.LEFT -> prefs.gestures.spaceBarSwipeLeft.get()
            SpaceBarSwipeDirection.RIGHT -> prefs.gestures.spaceBarSwipeRight.get()
            SpaceBarSwipeDirection.UP -> prefs.gestures.spaceBarSwipeUp.get()
        }
        val isCursorMovement =
            direction == SpaceBarSwipeDirection.LEFT && action == SwipeAction.MOVE_CURSOR_LEFT ||
                direction == SpaceBarSwipeDirection.RIGHT && action == SwipeAction.MOVE_CURSOR_RIGHT

        var newLastPosition = move.position
        var executedCount = swipe.executedCount
        if (isCursorMovement) {
            // Use signed movement since the last processed position. Going left, reversing, and
            // going left again now moves the cursor left, right, left instead of always left.
            val deltaPx = move.position.x - swipe.lastPosition.x
            val steps = floor(abs(deltaPx) / swipe.unitPx).toInt()
            if (steps > 0) {
                val sign = if (deltaPx < 0f) -1 else 1
                val moveAction = if (sign < 0) SwipeAction.MOVE_CURSOR_LEFT else SwipeAction.MOVE_CURSOR_RIGHT
                imeController.executeSwipeAction(moveAction, steps)
                newLastPosition = Offset(
                    x = swipe.lastPosition.x + sign * steps * swipe.unitPx,
                    y = swipe.lastPosition.y,
                )
                executedCount += sign * steps
            } else {
                newLastPosition = swipe.lastPosition
            }
        }

        // Net distance in the current direction gives the count for actions applied on lift, so
        // reversing the swipe correctly reduces the amount that will be deleted/selected.
        val netDistance = when (direction) {
            SpaceBarSwipeDirection.LEFT -> -dx
            SpaceBarSwipeDirection.RIGHT -> dx
            SpaceBarSwipeDirection.UP -> -dy
        }
        val unitCount = max(0, floor(netDistance / swipe.unitPx).toInt())
        // handleMove already cancelled long-press/repeat when the slop was exceeded. Keep the
        // gesture in a plain field so pointer moves do not recompose every key on the keyboard.
        activeSpaceBarSwipe = swipe.copy(
            direction = direction,
            lastPosition = newLastPosition,
            unitCount = unitCount,
            executedCount = executedCount,
            active = swipe.active || direction == SpaceBarSwipeDirection.UP || action != SwipeAction.NO_ACTION,
        )
    }

    /**
     * Finishes a spacebar swipe and returns whether the normal space output must be suppressed.
     */
    private suspend fun finishSpaceBarSwipe(swipe: SpaceBarSwipe): Boolean {
        // All non-cursor actions are applied here with the total travelled unit count, so a long
        // swipe deletes/selects/inserts many units instead of just one.
        val count = max(1, swipe.unitCount)
        return when (swipe.direction) {
            SpaceBarSwipeDirection.LEFT -> {
                val action = prefs.gestures.spaceBarSwipeLeft.get()
                when (action) {
                    SwipeAction.NO_ACTION -> false
                    SwipeAction.MOVE_CURSOR_LEFT -> true
                    else -> {
                        imeController.executeSwipeAction(action, count)
                        true
                    }
                }
            }
            SpaceBarSwipeDirection.RIGHT -> {
                val action = prefs.gestures.spaceBarSwipeRight.get()
                when (action) {
                    SwipeAction.NO_ACTION -> false
                    SwipeAction.MOVE_CURSOR_RIGHT -> true
                    else -> {
                        imeController.executeSwipeAction(action, count)
                        true
                    }
                }
            }
            SpaceBarSwipeDirection.UP -> {
                imeController.executeSwipeAction(prefs.gestures.spaceBarSwipeUp.get(), count)
                true
            }
            null -> false
        }
    }

    private suspend fun finishDeleteSwipe(swipe: DeleteSwipe) {
        if (swipe.unitCount > 0) {
            val selection = swipe.currentSelection ?: swipe.baseSelection
            if (selection != null) {
                if (swipe.action.commitsDeletion()) {
                    if (swipe.useRelativeDelete) {
                        finishDeleteSwipeWithRelativeDelete(swipe, selection)
                    } else if (selection.end > selection.start) {
                        imeController.updateState { deleteSelectionFromGesture(selection) }
                    } else {
                        imeController.updateState {
                            updateSelectionFromGesture(EditorSelection(selection.start, selection.start))
                        }
                    }
                } else if (!swipe.relativeSelection) {
                    // SELECT_* modes intentionally leave the highlighted text selected.
                    imeController.updateState { updateSelectionFromGesture(selection) }
                }
            }
        } else if (swipe.active && !swipe.relativeSelection) {
            // Only restore the original selection if the user actually entered a delete swipe.
            swipe.baseSelection.let { base ->
                imeController.updateState { updateSelectionFromGesture(base) }
            }
        }
        deleteSwipePreview.value = ""
    }

    /**
     * Commits a delete-swipe in Joplin/CodeMirror. When validated absolute offsets were
     * available, the matching native highlight is deleted with one hardware DEL; otherwise the
     * verified base selection is restored and each selected character is deleted with relative
     * DEL events. Unverified absolute `setSelection` coordinates are never used here.
     */
    private suspend fun finishDeleteSwipeWithRelativeDelete(swipe: DeleteSwipe, selection: EditorSelection) {
        if (selection.end <= selection.start) return
        val beforeCount = (swipe.baseSelection.start - selection.start)
            .coerceIn(0, swipe.baseTextBefore.length)
        val beforeText = if (beforeCount > 0) swipe.baseTextBefore.takeLast(beforeCount) else ""
        val hadSelection = swipe.baseSelectedText.isNotEmpty()
        if (!swipe.relativeSelection) {
            val editor = imeController.snapshotState().editor
            val expectedSelected = beforeText + swipe.baseSelectedText
            val nativeSelected = editor.getSelectedText()
            val hasNativeHighlight = nativeSelected.isNotEmpty() &&
                (nativeSelected == expectedSelected ||
                    nativeSelected.length == selection.end - selection.start)
            if (hasNativeHighlight) {
                var deleted = false
                imeController.updateState {
                    deleted = deleteSelectedTextFromGesture(
                        beforeChars = beforeText.length,
                        hadSelection = hadSelection,
                    )
                }
                if (deleted) return
            }
            // The attempted highlight did not match what we expected. Restore the verified base
            // selection before relative DEL events so a leftover native selection is not deleted
            // and then deleted again by the per-character DELs.
            imeController.updateState {
                updateSelectionFromGesture(swipe.baseSelection, syncState = false)
            }
        }
        imeController.updateState {
            deleteBeforeCursorWithKeyEvents(
                beforeText = beforeText,
                hadSelection = hadSelection,
            )
        }
    }

    context(scope: CoroutineScope)
    suspend fun handleUp(up: PointerInputChange, size: IntSize) {
        trackedPeekPointer.value?.takeIf { it.id == up.id }?.let { trackedPointer ->
            imeController.updateState {
                trackedPointer.peekKey?.attrs?.output?.let { emit(it) }
                if (trackedPointer.peekMustSwitchBack) {
                    if (trackedPointer.downKey.isShiftKey) {
                        revertCycleInputShiftState(
                            trackedPointer.downLayerId, trackedPointer.downInputShiftState
                        )
                    } else {
                        switchTouchLayer(trackedPointer.downLayerId)
                    }
                }
            }
            trackedPeekPointer.value = null
            lastUpKeyState = LastUpKey(trackedPointer.downKey, up.uptimeMillis)
        }
        trackedOutputPointer.value?.takeIf { it.id == up.id }?.let { pointerAtUp ->
            // On fast swipes the final coordinates often arrive only with the UP event. Feed them
            // into the gesture calculation first, otherwise the last part of the travel is lost.
            if (!up.pressed) {
                if (activeDeleteSwipe != null && !pointerAtUp.repeatEmitted) {
                    updateDeleteSwipe(up, force = true)
                } else if (activeSpaceBarSwipe != null) {
                    updateSpaceBarSwipe(pointerAtUp, up)
                } else if (activeGlide != null) {
                    updateGlide(up, size)
                } else if (pointerAtUp.longPress.shouldShowExtendedPopup()) {
                    updateExtendedPopupFocus(pointerAtUp, up.position.normalized(size))
                }
            }
            val trackedPointer = trackedOutputPointer.value?.takeIf { it.id == up.id } ?: pointerAtUp
            trackedPointer.longPress.extendedJob?.cancel()
            trackedPointer.repeatJob?.cancel()
            val deleteSwipe = if (trackedPointer.repeatEmitted) null else activeDeleteSwipe
            val spaceBarSwipe = activeSpaceBarSwipe
            val glide = activeGlide
            val glideSequence = if (glide != null && glide.active) {
                finalizeGlideSequence(glide, up, size)
            } else {
                ""
            }
            val glideAlternate = glide?.takeIf { it.active }?.rawSequence
            if (deleteSwipe != null && deleteSwipe.active) {
                finishDeleteSwipe(deleteSwipe)
            } else if (glideSequence.codePointCount(0, glideSequence.length) >= 2) {
                // A completed glide replaces the pending tap and any multi-tap commit.
                trackedMultiTapSeq.value = null
                imeController.commitGlide(glideSequence, glideAlternate)
            } else if (spaceBarSwipe != null && spaceBarSwipe.direction != null) {
                if (!trackedPointer.directLongPressActionEmitted && !trackedPointer.repeatEmitted) {
                    val suppressSpace = finishSpaceBarSwipe(spaceBarSwipe)
                    if (!suppressSpace) {
                        imeController.updateState {
                            trackedPointer.downKey.attrs.output?.let { emit(it) }
                        }
                    }
                }
            } else if (!trackedPointer.directLongPressActionEmitted && !trackedPointer.repeatEmitted) {
                imeController.updateState {
                    val output = when {
                        trackedPointer.downKey == trackedMultiTapSeq.value?.touchKey -> null
                        trackedPointer.longPress.shouldShowExtendedPopup() -> {
                            trackedPointer.longPress.extendedKeys.getOrNull(trackedPointer.longPress.extendedFocusedIndex)
                                ?.data?.output
                        }
                        else -> trackedPointer.downKey.attrs.output
                    }
                    output?.let { emit(it) }
                }
            }
            trackedPeekPointer.update { it?.copy(peekMustSwitchBack = true) }
            activeDeleteSwipe = null
            activeSpaceBarSwipe = null
            activeGlide = null
            deleteSwipePreview.value = ""
            finishGlideVisuals()
            trackedOutputPointer.value = null
            lastUpKeyState = LastUpKey(trackedPointer.downKey, up.uptimeMillis)
        }
        trackedMultiTapSeq.update { multiTapSeq ->
            if (multiTapSeq != null) {
                multiTapSeq.commitJob?.cancel() // should never happen, but still ensure we never have 2 active jobs
                multiTapSeq.copy(
                    commitJob = scope.launch {
                        val timingOptions = interactionController.activeTimingOptions.value
                        delay(timingOptions.multiTapTimeout)
                        mutateLocked {
                            if (trackedOutputPointer.value?.longPress?.extendedBounds?.isEmpty == false) {
                                return@mutateLocked
                            }
                            multiTapSeq.commit()
                        }
                    }
                )
            } else null
        }
    }

    suspend fun cancelNonPresent(changes: List<PointerInputChange>) {
        trackedPeekPointer.value?.id?.let { id ->
            if (changes.fastAll { it.id != id }) {
                cancelPeek()
            }
        }
        trackedOutputPointer.value?.id?.let { id ->
            if (changes.fastAll { it.id != id }) {
                cancelOutput()
            }
        }
    }

    suspend fun cancelAll() {
        cancelPeek()
        cancelOutput()
    }

    private suspend fun cancelPeek() {
        val trackedPointer = trackedPeekPointer.getAndUpdate { null } ?: return
        imeController.updateState {
            if (trackedPointer.downKey.isShiftKey) {
                revertCycleInputShiftState(
                    trackedPointer.downLayerId, trackedPointer.downInputShiftState
                )
            } else {
                switchTouchLayer(trackedPointer.downLayerId)
            }
        }
    }

    private suspend fun cancelOutput() {
        cancelMultiTap()
        val trackedPointer = trackedOutputPointer.getAndUpdate { null }
        trackedPointer?.longPress?.extendedJob?.cancel()
        trackedPointer?.repeatJob?.cancel()
        val swipe = activeDeleteSwipe
        activeDeleteSwipe = null
        activeSpaceBarSwipe = null
        activeGlide = null
        deleteSwipePreview.value = ""
        finishGlideVisuals()
        if (swipe != null && swipe.active && !swipe.relativeSelection) {
            imeController.updateState { updateSelectionFromGesture(swipe.baseSelection) }
        }
    }

    private suspend fun cancelMultiTap() {
        val multiTapSeq = trackedMultiTapSeq.getAndUpdate { null } ?: return
        multiTapSeq.commitJob?.cancel()
    }

    /** Clear the glide preview and schedule removal of the trail after its fade duration. */
    private fun finishGlideVisuals() {
        glidePreview.value = ""
        trailClearHandler.removeCallbacks(trailClearRunnable)
        if (prefs.glide.showTrail.get() && glideTrailPoints.value.isNotEmpty()) {
            trailClearHandler.postDelayed(
                trailClearRunnable,
                prefs.glide.trailDuration.get().toLong(),
            )
        } else {
            glideTrailPoints.value = emptyList()
        }
        lastGlidePreviewUpdateMs = 0L
    }

    private fun Offset.normalized(size: IntSize): Offset {
        return Offset(x / size.width, y / size.height)
    }

    context(scope: CoroutineScope)
    private fun launchExtendedLongPressJob(
        downId: PointerId,
        longPressTimeout: Duration,
    ): Job = scope.launch(Dispatchers.Default) {
        delay(longPressTimeout)
        mutateLocked {
            val trackedPointer = trackedOutputPointer.value?.takeIf { it.id == downId } ?: return@mutateLocked
            trackedMultiTapSeq.value?.let { multiTapSeq ->
                multiTapSeq.commitJob?.cancel()
                trackedMultiTapSeq.value = null
            }
            val longPress = trackedPointer.longPress
            if (trackedPointer.downKey.isSpaceKey()) {
                val action = prefs.gestures.spaceBarLongPress.get()
                if (action == SwipeAction.NO_ACTION || action == SwipeAction.INSERT_SPACE) {
                    // Keep the normal space output on lift, just make sure no popup lingers.
                    trackedOutputPointer.value = trackedPointer.copy(longPress = LongPress.None)
                } else {
                    imeController.executeSwipeAction(action)
                    trackedOutputPointer.value = trackedPointer.copy(
                        longPress = LongPress.None,
                        directLongPressActionEmitted = true,
                    )
                }
                return@mutateLocked
            }
            val directAction = trackedPointer.downKey.directLongPressAction
            if (directAction != null) {
                imeController.updateState { emit(directAction) }
                trackedOutputPointer.value = trackedPointer.copy(
                    longPress = LongPress.None,
                    directLongPressActionEmitted = true,
                )
                return@mutateLocked
            }
            if (activeGlide != null) {
                activeGlide = null
                finishGlideVisuals()
            }
            val anchorBounds = longPress.anchorBounds
            val extendedKeys = layoutExtendedLongPressKeys(
                extendedKeys = longPress.extendedKeys,
                anchorBounds = anchorBounds,
                keyBounds = trackedPointer.downKey.bounds,
            )
            val extendedBounds = if (extendedKeys.isEmpty()) {
                anchorBounds
            } else {
                // Tightly wrap the actual popup cells: when the grid flips below a top-row key
                // the original anchor above the keyboard must not enlarge the popup background.
                Rect(
                    left = extendedKeys.fastFold(extendedKeys.first().bounds.left) { acc, key -> minOf(acc, key.bounds.left) },
                    top = extendedKeys.fastFold(extendedKeys.first().bounds.top) { acc, key -> minOf(acc, key.bounds.top) },
                    right = extendedKeys.fastFold(extendedKeys.first().bounds.right) { acc, key -> maxOf(acc, key.bounds.right) },
                    bottom = extendedKeys.fastFold(extendedKeys.first().bounds.bottom) { acc, key -> maxOf(acc, key.bounds.bottom) },
                )
            }
            trackedOutputPointer.value = trackedPointer.copy(
                longPress = trackedPointer.longPress.copy(
                    simpleIndicateExtended = false,
                    extendedBounds = extendedBounds,
                    extendedKeys = extendedKeys,
                ),
            )
        }
    }
}

@Composable
fun rememberPointerTracker(
    touchKeyboard: TouchKeyboard,
): PointerTracker {
    val prefs by FlorisPreferenceStore
    val density = LocalDensity.current
    val imeController = LocalImeController.current
    val interactionController = LocalInteractionController.current

    val showSimplePopups by prefs.keyboard.popupEnabled.collectAsState()
    val deleteSwipeAction by prefs.gestures.deleteKeySwipeLeft.collectAsState()
    val swipeDistanceThreshold by prefs.gestures.swipeDistanceThreshold.collectAsState()
    // TODO make configurable
    val peekDistanceSqMin = with(density) { 30.dp.toPx().pow(2) }
    val baseSwipeUnitPx = with(density) {
        swipeDistanceThreshold.coerceAtLeast(4).dp.toPx().fastCoerceAtLeast(1f)
    }
    // Delete swipe stays fine-grained so long swipes can cover multiple words. Spacebar cursor
    // swipes need a smaller unit than the full gesture distance, but not as tiny as before.
    val deleteSwipeUnitPx = (baseSwipeUnitPx / 8f).fastCoerceAtLeast(1f)
    val spaceBarSwipeUnitPx = (baseSwipeUnitPx / 4f).fastCoerceAtLeast(1f)
    val gestureSlopPx = (baseSwipeUnitPx * 0.5f).fastCoerceAtLeast(4f)
    val spaceBarSwipeThresholdPx = gestureSlopPx

    val pointerTracker = remember(
        touchKeyboard,
        showSimplePopups,
        deleteSwipeAction,
        deleteSwipeUnitPx,
        spaceBarSwipeUnitPx,
        spaceBarSwipeThresholdPx,
        gestureSlopPx,
    ) {
        PointerTracker(
            touchKeyboard = touchKeyboard,
            imeController = imeController,
            interactionController = interactionController,
            showSimplePopups = showSimplePopups,
            peekDistanceSqMin = peekDistanceSqMin,
            deleteSwipeAction = deleteSwipeAction,
            deleteSwipeUnitPx = deleteSwipeUnitPx,
            spaceBarSwipeUnitPx = spaceBarSwipeUnitPx,
            spaceBarSwipeThresholdPx = spaceBarSwipeThresholdPx,
            gestureSlopPx = gestureSlopPx,
        )
    }

    return pointerTracker
}

private data class QueuedPointerEvent(
    val event: PointerEvent,
    val size: IntSize,
)

fun Modifier.trackPointerInput(
    pointerTracker: PointerTracker,
    model: K3Model,
) = this.pointerInput(pointerTracker, model) {
    try {
        coroutineScope {
            // awaitPointerEventScope is a restricted coroutine scope: it may only call
            // suspending members of that scope. Queue events with the non-suspending trySend and
            // process them in one regular coroutine, avoiding both the restriction and the lag of
            // launching a new job for every pointer move.
            val events = Channel<QueuedPointerEvent>(Channel.UNLIMITED)
            launch {
                for (queued in events) {
                    processPointerEvent(pointerTracker, queued.event, queued.size)
                }
            }
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent()
                    events.trySend(QueuedPointerEvent(event, size))
                }
            }
        }
    } finally {
        withContext(NonCancellable) {
            pointerTracker.mutateLocked {
                cancelAll()
            }
        }
    }
}

context(scope: CoroutineScope)
private suspend fun processPointerEvent(
    pointerTracker: PointerTracker,
    event: PointerEvent,
    size: IntSize,
) {
    pointerTracker.mutateLocked {
        cancelNonPresent(event.changes)
    }
    event.changes.fastForEach { change ->
        pointerTracker.mutateLocked {
            when {
                change.changedToDown() -> handleDown(change, size)
                change.changedToUp() -> handleUp(change, size)
                !change.isConsumed -> handleMove(change, size)
            }
        }
        change.consume()
    }
}

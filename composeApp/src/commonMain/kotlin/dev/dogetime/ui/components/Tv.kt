package dev.dogetime.ui.components

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.BringIntoViewSpec
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.onKeyEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.pointerInput
import dev.dogetime.core.hasKeyboardNavigation
import androidx.compose.ui.input.key.type
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.material.ripple.RippleAlpha
import androidx.compose.material3.RippleConfiguration
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.dp

/**
 * True on a TV (Android TV, Google TV): the app is driven by a remote's D-pad, so whatever has
 * focus must always be visible, and nothing may depend on touch or hover.
 */
val LocalIsTv = staticCompositionLocalOf { false }

/**
 * The focus moves with keys here: a TV's remote, or a desktop's keyboard. Screens then give a
 * starting focus and remember it ([initialFocus], [restorableFocus]).
 */
val LocalKeyNavigation = staticCompositionLocalOf { false }

/**
 * The keyboard is in use on desktop: Tab or an arrow key was pressed since the last click. Focused
 * elements only show their focus then (as browsers do), else the ring would follow every click.
 */
object KeyboardInUse {
    var active by mutableStateOf(false)
        internal set
}

/** Whether focused elements show it: always on TV, while the keyboard is in use on desktop. */
@Composable
private fun showsFocus(): Boolean = LocalIsTv.current || KeyboardInUse.active

/**
 * On desktop, makes the arrow keys move the focus as on TV (Compose only uses Tab there), and
 * notes when the keyboard is in use ([KeyboardInUse]). Put it at the root of the app: it gets the
 * keys no focused element used. Elsewhere it does nothing.
 */
fun Modifier.keyboardNavigation(): Modifier = composed {
    if (!hasKeyboardNavigation) return@composed Modifier
    val focusManager = LocalFocusManager.current
    Modifier
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    if (event.type == PointerEventType.Press) KeyboardInUse.active = false
                }
            }
        }
        .onPreviewKeyEvent { event ->
            if (event.type == KeyEventType.KeyDown && event.key in NavigationKeys) KeyboardInUse.active = true
            false
        }
        .onKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) return@onKeyEvent false
            val direction = when (event.key) {
                Key.DirectionUp -> FocusDirection.Up
                Key.DirectionDown -> FocusDirection.Down
                Key.DirectionLeft -> FocusDirection.Left
                Key.DirectionRight -> FocusDirection.Right
                else -> return@onKeyEvent false
            }
            focusManager.moveFocus(direction)
        }
}

private val NavigationKeys = setOf(Key.Tab, Key.DirectionUp, Key.DirectionDown, Key.DirectionLeft, Key.DirectionRight)

/** The TV guidelines' margins: some sets crop the edges of the picture (overscan). */
val TvOverscanHorizontal = 48.dp
val TvOverscanVertical = 27.dp

/**
 * A strong focus highlight on Material buttons, menus and list items, on TV. They all draw their
 * focus state with the ripple, whose default (10%) is too faint to follow from the sofa. Not much
 * more, though: on light buttons and glass cards a stronger one washes the text out.
 */
val TvRippleConfiguration = RippleConfiguration(
    rippleAlpha = RippleAlpha(draggedAlpha = 0.16f, focusedAlpha = 0.2f, hoveredAlpha = 0.08f, pressedAlpha = 0.24f),
)

private val FocusRingColor = Color.White
private val FocusRingWidth = 3.dp

/**
 * A ring around this element while it has focus, on TV and while the keyboard is in use on
 * desktop ([KeyboardInUse]). Put it before the element's clickable, which is what takes focus.
 * Phones don't focus on touch, so it does nothing there.
 */
fun Modifier.focusRing(shape: Shape, color: Color = FocusRingColor): Modifier = composed {
    if (!LocalKeyNavigation.current) return@composed Modifier
    var focused by remember { mutableStateOf(false) }
    val show = showsFocus()
    Modifier
        .onFocusChanged { focused = it.isFocused }
        .tvFocusBorder(show && focused, shape, color)
}

/** The focus ring, for an element that already knows its focus (see [collectIsFocusVisible]). */
fun Modifier.tvFocusBorder(focused: Boolean, shape: Shape, color: Color = FocusRingColor): Modifier =
    if (focused) border(FocusRingWidth, color, shape) else this

/** Whether the clickable using [this] has focus and should show it (see [focusRing]). */
@Composable
fun InteractionSource.collectIsFocusVisible(): Boolean {
    val focused by collectIsFocusedAsState()
    return showsFocus() && focused
}

/**
 * Remembers which element of a screen had focus, so that coming back to the screen (Back from a
 * title's page) puts the focus where it was, as TV apps do. One per screen; see [restorableFocus].
 */
@Stable
class FocusMemory {
    internal var focusedKey: String? = null
    internal var pendingKey: String? = null
    /** An [initialFocus] already ran for this visit; a later one (content that loaded late) mustn't move the focus. */
    internal var initialFocusDone = false

    /** The screen is shown again: its last focused element takes the focus back. */
    fun restore() {
        pendingKey = focusedKey
        initialFocusDone = false
    }

    /** The focus is somewhere sensible already (e.g. the tab rail): the screen leaves it there. */
    fun skipInitialFocus() {
        initialFocusDone = true
    }
}

val LocalFocusMemory = staticCompositionLocalOf<FocusMemory?> { null }

/**
 * With key navigation (TV, desktop), notes when this element has focus, and focuses it again when its screen comes back.
 * [key] must be unique on the screen and stable, e.g. the row's title and the item's id. Put it
 * before the element's clickable.
 */
fun Modifier.restorableFocus(key: String): Modifier = composed {
    val memory = LocalFocusMemory.current
    if (memory == null || !LocalKeyNavigation.current) return@composed Modifier
    val requester = remember { FocusRequester() }
    LaunchedEffect(key) {
        if (memory.pendingKey == key) {
            memory.pendingKey = null
            requester.requestFocus()
        }
    }
    Modifier
        .focusRequester(requester)
        .onFocusChanged { if (it.isFocused) memory.focusedKey = key }
}

/**
 * With key navigation (TV, desktop), focuses this element when its screen opens, unless the screen is getting back a focus
 * it remembered ([restorableFocus]). Without it nothing has focus, and the first press of the
 * remote seems to do nothing. Only the first one shown on a screen takes the focus, so content
 * that loads late doesn't snatch it. Put it before the element's clickable.
 */
fun Modifier.initialFocus(): Modifier = composed {
    if (!LocalKeyNavigation.current) return@composed Modifier
    val memory = LocalFocusMemory.current
    val requester = remember { FocusRequester() }
    LaunchedEffect(Unit) {
        // A frame or two for a remembered element to take the focus back first.
        withFrameNanos { }
        withFrameNanos { }
        if (memory?.initialFocusDone == true) return@LaunchedEffect
        if (memory == null || memory.focusedKey == null || memory.pendingKey != null) {
            memory?.pendingKey = null
            requester.requestFocus()
        }
        memory?.initialFocusDone = true
    }
    Modifier.focusRequester(requester)
}

/**
 * A text field that works with a remote. On TV a focused text field opens the keyboard straight
 * away, which then takes the D-pad, so the remote couldn't move past it. Here the remote stops on
 * the field like on a button (with the focus ring), and OK puts the cursor in it, opening the
 * keyboard; leaving the field makes it a button again. Elsewhere [field] is shown as it is.
 * [field] gets the modifier to put on the text field.
 */
@Composable
fun TvTextField(
    modifier: Modifier = Modifier,
    shape: Shape = OutlinedTextFieldDefaults.shape,
    field: @Composable (Modifier) -> Unit,
) {
    if (!LocalIsTv.current) {
        field(modifier)
        return
    }
    var editing by remember { mutableStateOf(false) }
    var fieldFocused by remember { mutableStateOf(false) }
    val requester = remember { FocusRequester() }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(editing) {
        if (editing) requester.requestFocus()
    }
    Box(
        modifier
            .focusRing(shape)
            .focusProperties { canFocus = !editing }
            .clickable(interactionSource = null, indication = null) { editing = true },
    ) {
        field(
            Modifier
                .fillMaxWidth()
                .focusRequester(requester)
                .focusProperties { canFocus = editing }
                .onFocusChanged {
                    if (fieldFocused && !it.isFocused) editing = false
                    fieldFocused = it.isFocused
                }
                // Up and Down leave the field (it would use them to move the cursor). Left and
                // Right still move the cursor.
                .onPreviewKeyEvent { event ->
                    val direction = when (event.key) {
                        Key.DirectionUp -> FocusDirection.Up
                        Key.DirectionDown -> FocusDirection.Down
                        else -> return@onPreviewKeyEvent false
                    }
                    if (event.type == KeyEventType.KeyDown) focusManager.moveFocus(direction)
                    true
                },
        )
    }
}

/**
 * How lists scroll to the element the remote moves to, on TV: far enough to keep a margin around
 * it, so the next row (or the next card) shows a little and the focused one never sits cut off
 * at the screen's edge. The default scrolls just enough to show it.
 */
@OptIn(ExperimentalFoundationApi::class)
val TvBringIntoViewSpec: BringIntoViewSpec = object : BringIntoViewSpec {
    override fun calculateScrollDistance(offset: Float, size: Float, containerSize: Float): Float {
        val margin = containerSize * 0.12f
        val leading = offset - margin
        val trailing = offset + size - (containerSize - margin)
        return when {
            // Bigger than the room inside the margins: line its start up with the margin.
            size > containerSize - 2 * margin -> leading
            leading < 0 -> leading
            trailing > 0 -> trailing
            else -> 0f
        }
    }
}

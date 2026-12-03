package com.lagradost.cloudstream3.desktop.ui.components

import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEvent
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private val KeyboardFocusTeal = Color(0xFF27D5C2)

/** Explicitly scrolls/focuses items in a lazy poster shelf, including items not currently composed. */
interface HomeFocusEntryTarget {
    val hasFocusableTargets: Boolean
    suspend fun focusFirst()
}

class DesktopKeyboardRowNavigation(
    private val listState: LazyListState,
) : HomeFocusEntryTarget {
    private val requesters = mutableStateMapOf<Int, FocusRequester>()
    var itemCount by mutableIntStateOf(0)
    override val hasFocusableTargets: Boolean get() = itemCount > 0 && requesters.isNotEmpty()

    fun register(index: Int, requester: FocusRequester) {
        requesters[index] = requester
    }

    fun unregister(index: Int, requester: FocusRequester) {
        if (requesters[index] === requester) requesters.remove(index)
    }

    suspend fun focusItem(index: Int) {
        if (index !in 0 until itemCount) return

        if (listState.layoutInfo.visibleItemsInfo.none { it.index == index }) {
            listState.animateScrollToItem(index)
        }

        val requester = withTimeoutOrNull(2_000L) {
            snapshotFlow { requesters[index] }.filterNotNull().first()
        }
        requester?.requestFocus()
    }

    override suspend fun focusFirst() = focusItem(0)
}

class HomeFocusEntryCoordinator {
    private val targets = mutableStateListOf<HomeFocusEntryTarget>()

    fun registerTarget(target: HomeFocusEntryTarget) {
        if (target !in targets) targets.add(target)
    }

    fun unregisterTarget(target: HomeFocusEntryTarget) {
        targets.remove(target)
    }

    suspend fun focusFirstRow() {
        val target = withTimeoutOrNull(1_500L) {
            snapshotFlow { targets.firstOrNull { it.hasFocusableTargets } }
                .filterNotNull()
                .first()
        } ?: return
        target.focusFirst()
    }
}

val LocalDesktopKeyboardRowNavigation = staticCompositionLocalOf<DesktopKeyboardRowNavigation?> { null }
val LocalHomeFocusEntryCoordinator = staticCompositionLocalOf<HomeFocusEntryCoordinator?> { null }
val LocalHomeDockFocusRequester = staticCompositionLocalOf<FocusRequester?> { null }
val LocalRequestInitialHomeDockFocus = staticCompositionLocalOf { false }
val LocalOnInitialHomeDockFocusConsumed = staticCompositionLocalOf<(() -> Unit)?> { null }

@Composable
fun rememberDesktopKeyboardRowNavigation(
    listState: LazyListState,
    itemCount: Int,
    registerWithHomeFocusEntry: Boolean = false,
): DesktopKeyboardRowNavigation {
    val homeFocusEntryCoordinator = if (registerWithHomeFocusEntry) LocalHomeFocusEntryCoordinator.current else null
    val navigation = remember(listState) { DesktopKeyboardRowNavigation(listState) }
    DisposableEffect(navigation, homeFocusEntryCoordinator) {
        homeFocusEntryCoordinator?.registerTarget(navigation)
        onDispose { homeFocusEntryCoordinator?.unregisterTarget(navigation) }
    }
    SideEffect { navigation.itemCount = itemCount }
    return navigation
}

/** Adds focus, a visible teal cue, keyboard activation, and local directional navigation. */
@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
@Composable
fun Modifier.desktopKeyboardAction(
    onActivate: () -> Unit,
    shape: Shape,
    focusRequester: FocusRequester? = null,
    rowIndex: Int? = null,
    interactionSource: MutableInteractionSource? = null,
    addFocusTarget: Boolean = true,
    onArrow: ((FocusDirection) -> Boolean)? = null,
): Modifier {
    val focusManager = androidx.compose.ui.platform.LocalFocusManager.current
    val currentOnActivate by rememberUpdatedState(onActivate)
    val rowNavigation = LocalDesktopKeyboardRowNavigation.current
    val scope = rememberCoroutineScope()
    val currentOnArrow by rememberUpdatedState(onArrow)
    val requester = focusRequester ?: remember { FocusRequester() }
    var isFocused by remember { mutableStateOf(false) }

    DisposableEffect(rowNavigation, rowIndex, requester) {
        if (rowNavigation != null && rowIndex != null) {
            rowNavigation.register(rowIndex, requester)
        }
        onDispose {
            if (rowNavigation != null && rowIndex != null) {
                rowNavigation.unregister(rowIndex, requester)
            }
        }
    }

    val keyHandler: (KeyEvent) -> Boolean = { event ->
        when (event.key) {
            Key.Enter, Key.Spacebar -> {
                if (event.type == KeyEventType.KeyUp) {
                    currentOnActivate()
                }
                event.type == KeyEventType.KeyDown || event.type == KeyEventType.KeyUp
            }
            Key.DirectionLeft, Key.DirectionRight, Key.DirectionUp, Key.DirectionDown -> {
                if (event.type != KeyEventType.KeyDown) {
                    false
                } else {
                    val direction = when (event.key) {
                        Key.DirectionLeft -> FocusDirection.Left
                        Key.DirectionRight -> FocusDirection.Right
                        Key.DirectionUp -> FocusDirection.Up
                        else -> FocusDirection.Down
                    }
                    val isHorizontal = direction == FocusDirection.Left || direction == FocusDirection.Right
                    if (currentOnArrow?.invoke(direction) != true) {
                        if (rowNavigation != null && rowIndex != null && isHorizontal) {
                            val targetIndex = rowIndex + if (direction == FocusDirection.Right) 1 else -1
                            if (targetIndex in 0 until rowNavigation.itemCount) {
                                scope.launch { rowNavigation.focusItem(targetIndex) }
                            } else {
                                focusManager.moveFocus(direction)
                            }
                        } else {
                            focusManager.moveFocus(direction)
                        }
                    }
                    true
                }
            }
            else -> false
        }
    }

    return this
        .onFocusChanged { isFocused = it.isFocused }
        .then(if (focusRequester != null || rowIndex != null) Modifier.focusRequester(requester) else Modifier)
        .onPreviewKeyEvent(keyHandler)
        .then(if (addFocusTarget) Modifier.focusable(interactionSource = interactionSource) else Modifier)
        .semantics {
            role = Role.Button
            onClick {
                currentOnActivate()
                true
            }
        }
        .border(2.dp, if (isFocused) KeyboardFocusTeal else Color.Transparent, shape)
}

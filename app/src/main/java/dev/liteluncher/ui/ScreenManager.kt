package dev.liteluncher.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.saveable.Saver
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerEvent
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.pointerInput
import dev.liteluncher.data.Direction
import dev.liteluncher.data.NavigationPrefs
import dev.liteluncher.data.Screen
import kotlin.math.abs

fun NavigationPrefs.horizontalScreens(): List<Screen> =
    listOf(Screen.DESKTOP, Screen.HOME, Screen.APPS).filter { it == Screen.HOME || it in enabledScreens }

class ScreenManager(initial: Screen = Screen.HOME) {
    var current by mutableStateOf(initial)
        private set
    var navigationRevision by mutableLongStateOf(0L)
        private set

    fun navigate(screen: Screen, prefs: NavigationPrefs): Boolean {
        if (screen == Screen.HOME || screen in prefs.enabledScreens) {
            current = screen
            // Repeating Home must also cancel a swipe that has not settled yet.
            navigationRevision++
            return true
        }
        return false
    }

    fun onPageSettled(screen: Screen, prefs: NavigationPrefs) {
        if (screen in prefs.horizontalScreens() || screen == Screen.FAVORITES && screen in prefs.enabledScreens) current = screen
    }

    fun swipeTarget(direction: Direction, prefs: NavigationPrefs): Screen? {
        val horizontal = direction == Direction.LEFT || direction == Direction.RIGHT
        val axis = Screen.entries.filter {
            (it == Screen.HOME || it in prefs.enabledScreens) && (if (horizontal) it.y == current.y else it.x == current.x)
        }.sortedBy { if (horizontal) it.x else it.y }
        val index = axis.indexOf(current)
        if (index < 0 || axis.size < 2) return null
        val step = if (direction == Direction.LEFT || direction == Direction.UP) 1 else -1
        val next = index + step
        return axis.getOrNull(next) ?: if (prefs.infinite) axis[(next + axis.size) % axis.size] else null
    }

    companion object {
        val stateSaver = Saver<ScreenManager, String>(
            save = { it.current.name },
            restore = { ScreenManager(runCatching { Screen.valueOf(it) }.getOrDefault(Screen.HOME)) }
        )
    }
}

private fun Offset.swipeDirection(horizontal: Boolean): Direction =
    if (horizontal) if (x < 0f) Direction.LEFT else Direction.RIGHT
    else if (y < 0f) Direction.UP else Direction.DOWN

private fun PointerEvent.hasConsumedMotion(): Boolean = changes.any {
    it.pressed && it.previousPressed && it.position != it.previousPosition && it.isConsumed
}

private class TwoFingerMotion(
    val firstId: PointerId, val secondId: PointerId, val firstStart: Offset, val secondStart: Offset
) {
    var first = firstStart
    var second = secondStart

    val translation: Offset get() = ((first - firstStart) + (second - secondStart)) / 2f
    val spanChange: Float get() = (first - second).getDistance() - (firstStart - secondStart).getDistance()

    fun movesTogether(direction: Direction, slop: Float): Boolean {
        fun moved(start: Offset, end: Offset): Boolean = when (direction) {
            Direction.UP -> start.y - end.y > slop
            Direction.DOWN -> end.y - start.y > slop
            Direction.LEFT -> start.x - end.x > slop
            Direction.RIGHT -> end.x - start.x > slop
        }
        return moved(firstStart, first) && moved(secondStart, second)
    }
}

/** Claim workspace motion before release while giving child scroll and drag handlers priority. */
@Composable
internal fun Modifier.launcherGestures(
    manager: ScreenManager,
    canSwipe: (Direction, Int) -> Boolean,
    interceptVerticalSwipe: (Direction) -> Boolean,
    onSwipe: (Direction, Int) -> Unit,
    onPinch: (Boolean) -> Unit,
    onPointerCountChange: (Int) -> Unit
): Modifier {
    val swipeEnabled by rememberUpdatedState(canSwipe)
    val interceptVertical by rememberUpdatedState(interceptVerticalSwipe)
    val swipeAction by rememberUpdatedState(onSwipe)
    val pinchAction by rememberUpdatedState(onPinch)
    val pointerCountAction by rememberUpdatedState(onPointerCountChange)
    return pointerInput(manager) {
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
            val screen = manager.current
            val revision = manager.navigationRevision
            val slop = viewConfiguration.touchSlop
            var event = currentEvent
            var pointerCount = 0
            var displacement = Offset.Zero
            var horizontal: Boolean? = null
            var pair: TwoFingerMotion? = null
            var claimed = false
            var blocked = false
            var previousMotion = currentEvent
            try {
                while (true) {
                    val pressedCount = event.changes.count { it.pressed }
                    if (pressedCount > pointerCount) {
                        pointerCount = pressedCount
                        pointerCountAction(pointerCount)
                    }
                    // A canceled Android touch arrives as a consumed release. The app drag
                    // handler can also consume the stream ahead of this modifier at Initial.
                    if (event.changes.any { it.previousPressed && it.isConsumed }) blocked = true
                    if (manager.current != screen || manager.navigationRevision != revision) blocked = true
                    if (!claimed && previousMotion.hasConsumedMotion()) blocked = true

                    if (pointerCount >= 2) {
                        if (pointerCount == 2 && pair == null && pressedCount == 2) {
                            val (first, second) = event.changes.filter { it.pressed }
                            pair = TwoFingerMotion(first.id, second.id, first.position, second.position)
                        }
                        pair?.let { motion ->
                            if (event.changes.any { it.pressed && it.id != motion.firstId && it.id != motion.secondId }) blocked = true
                            val first = event.changes.firstOrNull { it.id == motion.firstId }
                            val second = event.changes.firstOrNull { it.id == motion.secondId }
                            if (first != null && second != null) {
                                motion.first = first.position
                                motion.second = second.position
                            }
                        }
                    } else {
                        val change = event.changes.firstOrNull { it.id == down.id }
                        if (change != null) displacement = change.position - down.position
                        val previousAxis = horizontal
                        if (horizontal == null && maxOf(abs(displacement.x), abs(displacement.y)) > slop) {
                            horizontal = abs(displacement.x) > abs(displacement.y)
                        }
                        if (!blocked && (horizontal == false && change?.pressed == true &&
                                interceptVertical(displacement.swipeDirection(horizontal = false)) ||
                                previousAxis != null && swipeEnabled(displacement.swipeDirection(previousAxis), 1))) claimed = true
                    }
                    if (claimed) event.changes.forEach { it.consume() }
                    val finalEvent = awaitPointerEvent(PointerEventPass.Final)
                    if (!claimed && !blocked && pointerCount >= 2) {
                        // Native views can claim the continued touch when a finger is added.
                        blocked = finalEvent.changes.any { it.previousPressed && it.isConsumed }
                        if (!blocked) {
                            claimed = true
                            finalEvent.changes.forEach { it.consume() }
                        }
                    }
                    if (pressedCount == 0) break
                    previousMotion = finalEvent
                    event = awaitPointerEvent(PointerEventPass.Initial)
                }
            } finally {
                pointerCountAction(0)
            }
            if (!claimed || blocked || manager.current != screen || manager.navigationRevision != revision || pointerCount > 2) return@awaitEachGesture

            val motion = pair
            if (pointerCount == 2) {
                if (motion == null) return@awaitEachGesture
                displacement = motion.translation
                horizontal = abs(displacement.x) > abs(displacement.y)
                val spanChange = motion.spanChange
                if (abs(spanChange) > 64 * density && abs(spanChange) / 2 >= displacement.getDistance() - slop) {
                    if (screen == Screen.HOME) pinchAction(spanChange < 0f)
                    return@awaitEachGesture
                }
            }
            val axis = horizontal ?: return@awaitEachGesture
            val direction = displacement.swipeDirection(axis)
            val distance = if (axis) abs(displacement.x) else abs(displacement.y)
            val verticalWorkspaceSwipe = !axis && (screen == Screen.HOME || screen == Screen.FAVORITES && direction == Direction.DOWN && pointerCount == 1)
            val threshold = maxOf((if (verticalWorkspaceSwipe) 48 else 68) * density, slop * 2)
            if (distance > threshold && (motion == null || motion.movesTogether(direction, slop)) && swipeEnabled(direction, pointerCount)) {
                swipeAction(direction, pointerCount)
            }
        }
    }
}

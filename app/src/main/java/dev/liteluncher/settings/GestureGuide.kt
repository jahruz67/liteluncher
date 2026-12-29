package dev.liteluncher.settings

import android.animation.ValueAnimator
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import dev.liteluncher.R
import dev.liteluncher.data.Action
import dev.liteluncher.data.Direction
import dev.liteluncher.data.Gesture
import dev.liteluncher.data.LauncherPrefs
import dev.liteluncher.ui.ScreenManager

private data class GuideStep(val title: String, val instruction: String, val direction: Direction? = null, val fingers: Int = 1)

@Composable
internal fun GestureGuide(prefs: LauncherPrefs, onDismiss: () -> Unit) {
    val steps = remember(prefs.navigation, prefs.gestures) {
        val home = ScreenManager()
        val swipes = listOf(
            Triple(Direction.LEFT, Gesture.SWIPE_LEFT, Gesture.TWO_LEFT),
            Triple(Direction.DOWN, Gesture.SWIPE_DOWN, Gesture.TWO_DOWN),
            Triple(Direction.RIGHT, Gesture.SWIPE_RIGHT, Gesture.TWO_RIGHT),
            Triple(Direction.UP, Gesture.SWIPE_UP, Gesture.TWO_UP)
        )
        buildList {
            add(GuideStep("Gesture guide", "See how to move around with your current launcher settings."))
            for ((direction, oneFinger, twoFingers) in swipes) {
                val destination = home.swipeTarget(direction, prefs.navigation) ?: continue
                val fingers = when {
                    prefs.navigation.fingers == 1 && prefs.gestures[oneFinger]?.action == Action.NAVIGATE -> 1
                    prefs.gestures[twoFingers]?.action == Action.NAVIGATE -> 2
                    else -> continue
                }
                val swipe = direction.name.lowercase()
                val instruction = if (fingers == 1) "Swipe $swipe from Home." else "Swipe $swipe from Home with two fingers."
                add(GuideStep(destination.title, instruction, direction, fingers))
            }
            add(GuideStep("Home menu", "Touch and hold an empty part of Home to open its menu."))
        }
    }
    var page by rememberSaveable { mutableIntStateOf(0) }
    val index = page.coerceIn(steps.indices)
    val step = steps[index]
    Dialog(onDismissRequest = onDismiss) {
        Surface(shape = MaterialTheme.shapes.extraLarge, color = SettingsPanel) {
            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(step.title, style = MaterialTheme.typography.headlineSmall)
                Text(step.instruction, style = MaterialTheme.typography.bodyMedium)
                if (index == 0) {
                    Image(painterResource(R.drawable.gesture_guide_mascot), null,
                        Modifier.align(Alignment.CenterHorizontally).height(126.dp),
                        colorFilter = ColorFilter.tint(MaterialTheme.colorScheme.primary))
                } else {
                    GestureDemo(step, prefs.behavior.animations && ValueAnimator.areAnimatorsEnabled())
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                    TextButton(onClick = { if (index == 0) onDismiss() else page = index - 1 }) {
                        Text(if (index == 0) "Close" else "Back")
                    }
                    Button(onClick = { if (index == steps.lastIndex) onDismiss() else page = index + 1 }) {
                        Text(if (index == steps.lastIndex) "Done" else "Next")
                    }
                }
            }
        }
    }
}

@Composable
private fun GestureDemo(step: GuideStep, animated: Boolean) {
    val accent = MaterialTheme.colorScheme.primary
    val surface = MaterialTheme.colorScheme.surfaceContainerHighest
    val tick = if (animated) {
        key(step.direction) {
            val loop = rememberInfiniteTransition(label = "Gesture demonstration")
            loop.animateFloat(0f, 1f, infiniteRepeatable(tween(1550, easing = LinearEasing)), label = "Touch progress")
        }
    } else remember { mutableFloatStateOf(1f) }
    Canvas(Modifier.fillMaxWidth().height(126.dp)) {
        val shift = when (step.direction) {
            Direction.LEFT -> Offset(-size.width * .5f, 0f)
            Direction.RIGHT -> Offset(size.width * .5f, 0f)
            Direction.UP -> Offset(0f, -size.height * .5f)
            Direction.DOWN -> Offset(0f, size.height * .5f)
            null -> Offset.Zero
        }
        drawRoundRect(surface, size = Size(size.width, size.height), cornerRadius = androidx.compose.ui.geometry.CornerRadius(18.dp.toPx()))
        val origin = center - shift / 2f
        val progress = FastOutSlowInEasing.transform(((tick.value - .18f) / .62f).coerceIn(0f, 1f))
        if (step.direction != null) drawLine(accent.copy(alpha = .36f), origin, origin + shift, strokeWidth = 3.dp.toPx())
        repeat(step.fingers) { finger ->
            val offset = when {
                step.fingers == 1 -> Offset.Zero
                shift.x == 0f -> Offset(if (finger == 0) -12.dp.toPx() else 12.dp.toPx(), 0f)
                else -> Offset(0f, if (finger == 0) -12.dp.toPx() else 12.dp.toPx())
            }
            val touch = origin + shift * progress + offset
            drawCircle(accent.copy(alpha = .22f), (if (step.direction == null) 13 + 11 * progress else 15f).dp.toPx(), touch)
            drawCircle(accent, 9.dp.toPx(), touch, style = Stroke(width = 2.dp.toPx()))
        }
    }
}

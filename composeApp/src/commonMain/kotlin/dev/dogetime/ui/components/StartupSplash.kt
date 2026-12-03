package dev.dogetime.ui.components

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import dev.dogetime.core.systemPlaysStartupAnimation
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Once per run of the app: coming back to it (or a new window) doesn't play it again. Never where
 * the system plays it itself (Android 12+, see `splash_icon.xml`).
 */
private var played = systemPlaysStartupAnimation

private val SplashBackground = Color(0xFF11111B)
private val Mauve = Color(0xFFCBA6F7)
private val Pink = Color(0xFFF5C2E7)
private val EyeWhite = Color(0xFFCDD6F4)

// The logo's shapes, in the 512×512 space of branding/chofo-icon.svg.
private val Keyhole = PathParser().parsePathString(
    "M256 90 A100 100 0 0 1 306 276 L340 406 Q344 422 328 422 L184 422 Q168 422 172 406 L206 276 A100 100 0 0 1 256 90 Z",
).toPath()
private val Eye = PathParser().parsePathString("M178 190 Q256 126 334 190 Q256 254 178 190 Z").toPath()
private val Play = PathParser().parsePathString("M246 172 L246 208 L274 190 Z").toPath()
private val EyeCentre = Offset(256f, 190f)

/**
 * The logo playing while the app starts: the tile pops in, the eye in the keyhole opens and
 * glances around, the play button appears, then the view zooms in through the keyhole into the
 * app. It covers the app, which loads underneath meanwhile, and takes no input. Android 12+ plays
 * the same animation in its own splash screen (`splash_icon.xml` and `MainActivity`).
 */
@Composable
fun StartupSplash() {
    var visible by remember { mutableStateOf(!played) }
    if (!visible) return

    val appear = remember { Animatable(0f) }
    val eyeOpen = remember { Animatable(0f) }
    val glance = remember { Animatable(0f) }
    val play = remember { Animatable(0f) }
    val exit = remember { Animatable(0f) }

    LaunchedEffect(Unit) {
        appear.animateTo(1f, spring(dampingRatio = 0.55f, stiffness = Spring.StiffnessMediumLow))
        eyeOpen.animateTo(1f, tween(260, easing = FastOutSlowInEasing))
        // Looks left, right, then straight ahead.
        glance.animateTo(-1f, tween(170, easing = FastOutSlowInEasing))
        glance.animateTo(1f, tween(240, easing = FastOutSlowInEasing))
        coroutineScope {
            launch { glance.animateTo(0f, tween(170, easing = FastOutSlowInEasing)) }
            launch { delay(60); play.animateTo(1f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium)) }
        }
        delay(180)
        exit.animateTo(1f, tween(480, easing = LinearEasing))
        played = true
        visible = false
    }

    val exitProgress = exit.value
    // The zoom speeds up, and the fade only starts once the keyhole's dark fills most of the screen.
    val zoom = 1f + 30f * exitProgress * exitProgress * exitProgress
    val fade = ((exitProgress - 0.45f) / 0.55f).coerceIn(0f, 1f)

    Box(
        Modifier
            .fillMaxSize()
            .graphicsLayer { alpha = 1f - fade }
            .background(SplashBackground)
            // Swallows touches and clicks meant for the app underneath.
            .pointerInput(Unit) {
                awaitPointerEventScope {
                    while (true) awaitPointerEvent().changes.forEach { it.consume() }
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Canvas(
            Modifier
                .size(140.dp)
                .graphicsLayer {
                    val s = (0.6f + 0.4f * appear.value) * zoom
                    scaleX = s
                    scaleY = s
                    alpha = appear.value.coerceIn(0f, 1f)
                    // Zooms into the keyhole's dark lower half.
                    transformOrigin = TransformOrigin(0.5f, 340f / 512f)
                },
        ) {
            val unit = size.width / 512f
            scale(unit, pivot = Offset.Zero) {
                drawRoundRect(
                    brush = Brush.linearGradient(listOf(Mauve, Pink), start = Offset.Zero, end = Offset(512f, 512f)),
                    size = Size(512f, 512f),
                    cornerRadius = CornerRadius(112f),
                )
                drawPath(Keyhole, SplashBackground)

                // The eye opens from a closed line.
                scale(scaleX = 1f, scaleY = eyeOpen.value.coerceAtLeast(0.02f), pivot = EyeCentre) {
                    drawPath(Eye, EyeWhite)
                    clipPath(Eye) {
                        translate(left = 26f * glance.value) {
                            drawCircle(
                                brush = Brush.linearGradient(listOf(Mauve, Pink), start = Offset(218f, 152f), end = Offset(294f, 228f)),
                                radius = 38f,
                                center = EyeCentre,
                            )
                            scale(play.value.coerceAtLeast(0f), pivot = Offset(255f, 190f)) {
                                drawPath(Play, SplashBackground)
                            }
                        }
                    }
                }
            }
        }
    }
}

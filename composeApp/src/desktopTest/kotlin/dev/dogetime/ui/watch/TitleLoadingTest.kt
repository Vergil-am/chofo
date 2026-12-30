package dev.dogetime.ui.watch

import androidx.compose.ui.ImageComposeScene
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.unit.Density
import dev.dogetime.AppTheme
import dev.dogetime.ChofoTheme
import org.jetbrains.skia.Bitmap
import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class TitleLoadingTest {
    private var stage by mutableStateOf<LoadingStage?>(LoadingStage.Finding)
    private val scene = ImageComposeScene(400, 300, Density(1f)) {
        ChofoTheme(AppTheme.Midnight) { TitleLoading(stage, null, "The Film", TitleArt(null, null), null, onBack = {}) }
    }

    private var now = 0L

    /** How many bright pixels the name has: the filled part. */
    private fun bright(atMs: Long): Int {
        // Frame by frame, as on a screen: animations start on the frame after a change.
        while (now < atMs) {
            scene.render(now * 1_000_000)
            now += 20
        }
        val image = scene.render(atMs * 1_000_000)
        System.getenv("SNAPSHOT_DIR")?.let { File(it, "loading-$atMs.png").writeBytes(image.encodeToData()!!.bytes) }
        val pixels = Bitmap().apply { allocN32Pixels(400, 300) }.also { image.readPixels(it) }
        return (100 until 200).sumOf { y -> (0 until 400).count { x -> pixels.getColor(x, y) and 0xFF > 200 } }
    }

    @Test
    fun theNameFillsAndNeverEmptiesAndThenTheCoverGoes() {
        try {
            bright(0)
            val early = bright(1_000)
            val later = bright(9_000)
            assertTrue(later > early && early > 0, "$early, $later")
            stage = LoadingStage.Opening
            val opened = bright(15_000)
            assertTrue(opened > later)
            // The stream failed and another is looked for.
            stage = LoadingStage.Finding
            assertTrue(bright(16_000) >= opened)
            stage = LoadingStage.Ready
            assertTrue(bright(16_360) > opened)
            assertEquals(0, bright(18_000))
        } finally {
            scene.close()
        }
    }

    @Test
    fun aTorrentsBufferSetsTheFill() {
        assertEquals(0.6f, loadingFill(LoadingStage.Opening, 0f))
        assertEquals(0.75f, loadingFill(LoadingStage.Opening, 0.5f), 0.001f)
        assertEquals(0.9f, loadingFill(LoadingStage.Opening, null))
        assertEquals(1f, loadingFill(LoadingStage.Ready, 0.2f))
    }
}

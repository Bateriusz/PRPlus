package pl.prplus.archive.artwork

import android.graphics.Bitmap
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.ui.PublishedArtworkFrame

@RunWith(AndroidJUnit4::class)
class PublishedArtworkFrameTest {
    @get:Rule val ui = createComposeRule()

    @Test fun wideAndTallArtworkPreserveEdgesAndShowTheActualBackdrop() {
        val wide = striped(100, 40, horizontal = true)
        val tall = striped(40, 100, horizontal = false)
        val dark = Color(0xff191b20)
        val light = Color(0xfff3f4f5)
        ui.setContent {
            Column {
                Box(Modifier.size(96.dp).background(dark).testTag("wide")) {
                    PublishedArtworkFrame(wide, Modifier.matchParentSize())
                }
                Box(Modifier.size(96.dp).background(light).testTag("tall")) {
                    PublishedArtworkFrame(tall, Modifier.matchParentSize())
                }
            }
        }
        val w = ui.onNodeWithTag("wide").captureToImage().toPixelMap()
        val t = ui.onNodeWithTag("tall").captureToImage().toPixelMap()
        assertEquals(dark.toArgb(), w[w.width / 2, w.height / 10].toArgb())
        assertEquals(dark.toArgb(), w[w.width / 2, w.height * 9 / 10].toArgb())
        assertEquals(Color.Red.toArgb(), w[w.width / 10, w.height / 2].toArgb())
        assertEquals(Color.Blue.toArgb(), w[w.width * 9 / 10, w.height / 2].toArgb())
        assertEquals(light.toArgb(), t[t.width / 10, t.height / 2].toArgb())
        assertEquals(light.toArgb(), t[t.width * 9 / 10, t.height / 2].toArgb())
        assertEquals(Color.Red.toArgb(), t[t.width / 2, t.height / 10].toArgb())
        assertEquals(Color.Blue.toArgb(), t[t.width / 2, t.height * 9 / 10].toArgb())
        assertEquals(dark.toArgb(), w[w.width / 2, w.height / 2].toArgb())
        assertEquals(light.toArgb(), t[t.width / 2, t.height / 2].toArgb())
    }

    private fun striped(width: Int, height: Int, horizontal: Boolean): Bitmap =
        Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888).apply {
            for (y in 0 until height) for (x in 0 until width) {
                val part = if (horizontal) x.toFloat() / width else y.toFloat() / height
                setPixel(x, y, when {
                    part < .25f -> android.graphics.Color.RED
                    part > .75f -> android.graphics.Color.BLUE
                    else -> android.graphics.Color.TRANSPARENT
                })
            }
        }
}

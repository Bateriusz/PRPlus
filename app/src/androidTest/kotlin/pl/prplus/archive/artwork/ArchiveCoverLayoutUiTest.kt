package pl.prplus.archive.artwork

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import pl.prplus.archive.ui.ArchiveCoverRow
import pl.prplus.archive.ui.LocalArchiveCoverSize
import pl.prplus.archive.ui.archiveCoverSize
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class ArchiveCoverLayoutUiTest {
    @get:Rule val ui = createComposeRule()

    @Test fun narrowLargeFontRowsStackWithoutShrinkingTheReferenceCover() {
        ui.setContent {
            val density = LocalDensity.current.density
            val coverSize = archiveCoverSize(260.dp)
            CompositionLocalProvider(
                LocalDensity provides Density(density, 1.8f),
                LocalArchiveCoverSize provides coverSize,
            ) {
                Column(Modifier.width(220.dp).testTag("narrow-area")) {
                    Box(Modifier.size(coverSize).testTag("reference-cover"))
                    ArchiveCoverRow(artwork = { modifier -> Box(modifier.testTag("row-cover")) }) {
                        Text("Tytuł audycji testowej", Modifier.testTag("row-title"))
                    }
                }
            }
        }
        val reference = ui.onNodeWithTag("reference-cover").fetchSemanticsNode()
        val cover = ui.onNodeWithTag("row-cover").fetchSemanticsNode()
        val title = ui.onNodeWithTag("row-title").fetchSemanticsNode().boundsInRoot
        val area = ui.onNodeWithTag("narrow-area").fetchSemanticsNode().boundsInRoot
        assertTrue(abs(reference.size.width - cover.size.width) <= 1)
        assertTrue(abs(reference.size.height - cover.size.height) <= 1)
        assertTrue(abs(cover.boundsInRoot.center.x - area.center.x) <= 1f)
        assertTrue(title.top >= cover.boundsInRoot.bottom)
        assertTrue(title.left >= area.left && title.right <= area.right)
    }
}

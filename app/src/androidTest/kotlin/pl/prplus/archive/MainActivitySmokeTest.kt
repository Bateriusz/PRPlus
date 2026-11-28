package pl.prplus.archive

import android.content.Intent
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.test.hasText
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class MainActivitySmokeTest {
    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    @Test
    fun launcherShowsAccessiblePolishArchiveAndDisclosesPartialCoverage() {
        compose.onNodeWithText("PRPlus")
            .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading))
            .assertIsDisplayed()
        compose.onNodeWithTag("archive-settings").assertIsDisplayed()
        compose.onNodeWithTag("archive-search").assertIsDisplayed()
        compose.waitUntil(8_000) { compose.onAllNodesWithTag("archive-screen").fetchSemanticsNodes().isNotEmpty() }
        saveUiScreenshot("home")
        compose.onNodeWithTag("archive-screen").performScrollToNode(hasText("Dodaj audycję z linku"))
        compose.onNodeWithText("Dodaj audycję z linku").assertIsDisplayed()
        val notice = compose.activity.getString(R.string.unofficial_notice)
        compose.onNodeWithTag("archive-screen").performScrollToNode(hasText(notice))
        compose.onNodeWithText(notice).assertIsDisplayed()
    }
    @Test
    fun plainTextSharePreviewsAndSurvivesRecreationWithoutStartingImport() {
        compose.activityRule.scenario.onActivity { activity ->
            activity.startActivity(
                Intent(activity, MainActivity::class.java)
                    .setAction(Intent.ACTION_SEND)
                    .setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "https://www.polskieradio.pl/trojka/audycje/archiwalna-audycja,987"),
            )
        }
        compose.onNodeWithText("Sprawdź link przed dodaniem").assertIsDisplayed()
        compose.onNodeWithTag("archive-screen").performScrollToNode(hasText("Dodaj do katalogu"))
        compose.onNodeWithTag("confirm-link").assertIsEnabled()
        compose.activityRule.scenario.recreate()
        compose.onNodeWithTag("archive-screen").performScrollToNode(hasText("Sprawdź link przed dodaniem"))
        compose.onNodeWithText("Sprawdź link przed dodaniem").assertIsDisplayed()
        compose.onNodeWithText("Dodawanie audycji z linku:", substring = true).assertDoesNotExist()
        saveUiScreenshot("link-preview")
    }
}

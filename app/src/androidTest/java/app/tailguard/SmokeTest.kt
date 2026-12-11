package app.tailguard

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.test.espresso.Espresso
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Smoke test on a device or emulator against the live Tailguard backend (needs internet): a risk card with its
 * checks and price chart, and Explore's lists opening a risk card and coming back.
 *
 * Runs in the cloud on the minSdk (API 26) emulator: `.github/workflows/emulator-smoke.yml`. Locally, with the app
 * already installed: `gradlew assembleDebugAndroidTest`, install the test APK, then
 * `adb shell am instrument -w app.tailguard.test/androidx.test.runner.AndroidJUnitRunner`.
 */
@RunWith(AndroidJUnit4::class)
class SmokeTest {

    @get:Rule
    val compose = createAndroidComposeRule<MainActivity>()

    private val opensRiskCard = SemanticsMatcher("opens a risk card") { node ->
        node.config.getOrNull(SemanticsActions.OnClick)?.label == "open the risk card"
    }

    private fun chartSummary(prefix: String) = SemanticsMatcher("chart summary \"$prefix…\"") { node ->
        node.config.getOrNull(SemanticsProperties.ContentDescription)?.any { it.startsWith(prefix) } == true
    }

    private fun waitFor(matcher: SemanticsMatcher, timeoutMs: Long = TIMEOUT_MS) {
        compose.waitUntil(timeoutMs) { compose.onAllNodes(matcher, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    private fun waitForText(text: String, timeoutMs: Long = TIMEOUT_MS) {
        compose.waitUntil(timeoutMs) { compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty() }
    }

    @Test
    fun riskCardShowsChecksAndThePriceChart() {
        compose.onNode(hasSetTextAction()).performScrollTo().performTextInput(SKR)
        compose.onNodeWithText("Scan").performScrollTo().performClick()
        waitForText("If you sold now (estimate)")
        waitForText("Checks")
        waitFor(chartSummary("Price over 7 days"))
        compose.onNodeWithContentDescription("Show 30 days").performScrollTo().performClick()
        waitFor(chartSummary("Price over 30 days"))
        waitForText("over 30 days")
    }

    @Test
    fun exploreOpensARiskCardAndComesBack() {
        compose.onNodeWithText("Explore pools").performScrollTo().performClick()
        waitFor(opensRiskCard)
        compose.onAllNodes(opensRiskCard).onFirst().performClick()
        waitForText("Checks")
        Espresso.pressBack()
        waitFor(opensRiskCard)
        compose.onNodeWithText("New pools").performClick()
        waitFor(opensRiskCard)
    }

    private companion object {
        const val SKR = "SKRbvo6Gf7GondiT3BbTfuRDPqLWei4j2Qy2NPGZhW3"
        const val TIMEOUT_MS = 60_000L
    }
}

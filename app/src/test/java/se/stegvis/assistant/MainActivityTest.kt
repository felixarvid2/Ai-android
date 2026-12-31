package se.stegvis.assistant

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w390dp-h844dp")
class MainActivityTest {
    @get:Rule val ui = createAndroidComposeRule<MainActivity>()

    @Test fun freeModeRequiresOptInAndCanBeReversed() {
        ui.onNodeWithText("Vad vill du göra?").assertIsDisplayed()
        ui.onNodeWithText("Begränsat läge").performClick()
        ui.onNode(isToggleable()).assertIsOff().performClick()
        ui.waitUntil(5000) { Store(ui.activity).access.mode == Mode.FREE }
        ui.onNode(isToggleable()).assertIsOn().performClick()
        ui.waitUntil(5000) { Store(ui.activity).access.mode == Mode.SELECTED }
        ui.onNode(isToggleable()).assertIsOff()
        ui.onNodeWithText("Till chatten").performClick()
        ui.onNodeWithText("Aktivera tillgänglighet").performClick()
        ui.onNodeWithText("Ge Stegvis åtkomst").assertIsDisplayed()
        ui.onNodeWithText("Avbryt").performClick()
        ui.onNodeWithText("Inställningar").performClick()
        ui.onNodeWithText("Continue with ChatGPT").assertIsDisplayed()
        ui.onNodeWithText("Claude").performScrollTo().performClick()
        ui.onNodeWithText(Provider.CLAUDE.defaultModel).assertExists()
        ui.onNodeWithText("Spara och använd").assertIsNotEnabled()
    }
}

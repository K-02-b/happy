package com.slopus.happy.ui.voice

import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.slopus.happy.speech.SpeechSettings
import com.slopus.happy.ui.PHONE
import com.slopus.happy.ui.assertDp
import com.slopus.happy.ui.bounds
import com.slopus.happy.ui.node
import com.slopus.happy.ui.setHappyContent
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = PHONE)
class SpeechSettingsLayoutTest {
    @get:Rule val rule = createComposeRule()

    @Test fun configurationFieldsShareTheCardKeylineAndUnconfiguredIsVisible() {
        rule.setHappyContent {
            SpeechSettingsForm(SpeechSettings.Summary(SpeechSettings.Form(), false)) { _, _, _ -> error("not tapped") }
        }
        val url = rule.node("speech.url").bounds
        val token = rule.node("speech.token").bounds
        // ItemGroup: 4 + 12 dp outer insets, a one-pixel border, and 16 dp of form padding.
        assertDp("side insets", (32f + 1f / 3f).dp, url.left)
        assertDp("both fields start on that inset", url.left, token.left)
        assertDp("same measure", url.width, token.width)
        rule.node("speech.save").assertIsDisplayed()
        rule.onNodeWithText("Speech is not configured").assertIsDisplayed()
    }
}
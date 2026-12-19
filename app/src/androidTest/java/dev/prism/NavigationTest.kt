package dev.prism

import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.datastore.preferences.core.edit
import org.junit.*

class NavigationTest {
    @get:Rule val rule = createAndroidComposeRule<MainActivity>()

    @org.junit.Before
    fun configured() {
        kotlinx.coroutines.runBlocking { rule.activity.settings.edit { it[setupDone] = true } }
        rule.waitForIdle()
    }

    @Test
    fun navigate() {
        rule.onNodeWithText("Files").performClick()
        rule.onNodeWithText("Open folder").assertExists()
        rule.onNodeWithText("Search").performClick()
        rule.onNodeWithText("Search library, open folder and notes").assertExists()
        rule.onNodeWithContentDescription("Settings").performClick()
        rule.onNodeWithText("Dark").performClick()
        rule.onNodeWithText("Dark").assertIsSelected()
    }
}

package com.oft3r.grokbuild

import android.app.Application
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [34])
@ConscryptMode(ConscryptMode.Mode.OFF)
@GraphicsMode(GraphicsMode.Mode.LEGACY)
class GrokLauncherScreenRobolectricTest {

    @get:Rule
    val composeTestRule = createComposeRule()

    @Test
    fun wakingVmState_displaysBrandAndStatusMessage() {
        composeTestRule.setContent {
            GrokBuildTheme {
                GrokBuildScreen(
                    uiState = GrokUiState(
                        connectionState = ConnectionState.WAKING_VM,
                        statusMessage = "Starting Linux environment and Grok Build..."
                    ),
                    onRetry = {},
                    onOpenTerminal = {},
                    onWebViewCreated = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Grok Build").assertIsDisplayed()
        composeTestRule.onNodeWithText("Starting Linux environment and Grok Build...").assertIsDisplayed()
    }

    @Test
    fun timeoutState_displaysRetryAndTerminalButtonsAndInvokesCallbacks() {
        var retried = false
        var openedTerminal = false

        composeTestRule.setContent {
            GrokBuildTheme {
                GrokBuildScreen(
                    uiState = GrokUiState(
                        connectionState = ConnectionState.TIMEOUT,
                        statusMessage = "Grok Build took too long to respond."
                    ),
                    onRetry = { retried = true },
                    onOpenTerminal = { openedTerminal = true },
                    onWebViewCreated = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Retry now").performClick()
        composeTestRule.onNodeWithText("Open Terminal").performClick()

        assertTrue(retried)
        assertTrue(openedTerminal)
    }
}

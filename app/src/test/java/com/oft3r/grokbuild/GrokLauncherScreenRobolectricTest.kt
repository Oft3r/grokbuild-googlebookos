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
                        statusMessage = "Iniciando el entorno Linux de Grok Build..."
                    ),
                    onRetry = {},
                    onOpenTerminal = {},
                    onWebViewCreated = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Grok Build").assertIsDisplayed()
        composeTestRule.onNodeWithText("Iniciando el entorno Linux de Grok Build...").assertIsDisplayed()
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
                        statusMessage = "Grok Build tardó en responder."
                    ),
                    onRetry = { retried = true },
                    onOpenTerminal = { openedTerminal = true },
                    onWebViewCreated = {}
                )
            }
        }

        composeTestRule.onNodeWithText("Reintentar ahora").performClick()
        composeTestRule.onNodeWithText("Abrir Terminal").performClick()

        assertTrue(retried)
        assertTrue(openedTerminal)
    }
}

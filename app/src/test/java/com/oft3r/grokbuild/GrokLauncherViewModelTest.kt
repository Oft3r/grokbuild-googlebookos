package com.oft3r.grokbuild

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class GrokLauncherViewModelTest {

    @Test
    fun `when server is immediately reachable transitions to READY without waking VM`() = runTest {
        var vmStarted = false
        var broughtToFront = false
        val probe = object : ServerProbe {
            override suspend fun isServerReachable(url: String): Boolean = true
        }
        val starter = object : VmStarter {
            override fun startTerminalVm(): Boolean {
                vmStarted = true
                return true
            }
            override fun bringLauncherToFront() {
                broughtToFront = true
            }
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = GrokLauncherViewModel(
            probe = probe,
            vmStarter = starter,
            ioDispatcher = dispatcher,
            pollDelayMs = 100L,
            maxAttempts = 5
        )

        viewModel.connectAndLaunch()
        runCurrent()

        assertEquals(ConnectionState.READY, viewModel.uiState.value.connectionState)
        assertEquals(GrokEndpoints.DEFAULT_NOVNC_URL, viewModel.uiState.value.serverUrl)
        assertFalse(vmStarted)
        assertFalse(broughtToFront)
    }

    @Test
    fun `when server is initially unreachable wakes VM polls until READY and brings launcher to front`() = runTest {
        var calls = 0
        var vmStarted = false
        var broughtToFront = false
        val probe = object : ServerProbe {
            override suspend fun isServerReachable(url: String): Boolean {
                calls++
                return calls >= 3
            }
        }
        val starter = object : VmStarter {
            override fun startTerminalVm(): Boolean {
                vmStarted = true
                return true
            }
            override fun bringLauncherToFront() {
                broughtToFront = true
            }
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = GrokLauncherViewModel(
            probe = probe,
            vmStarter = starter,
            ioDispatcher = dispatcher,
            pollDelayMs = 100L,
            maxAttempts = 10
        )

        viewModel.connectAndLaunch()
        runCurrent()

        assertTrue(vmStarted)
        assertEquals(ConnectionState.WAKING_VM, viewModel.uiState.value.connectionState)
        assertFalse(broughtToFront)

        advanceTimeBy(250L)
        runCurrent()

        assertEquals(ConnectionState.READY, viewModel.uiState.value.connectionState)
        assertTrue(broughtToFront)
    }

    @Test
    fun `when server remains unreachable after maxAttempts transitions to TIMEOUT`() = runTest {
        val probe = object : ServerProbe {
            override suspend fun isServerReachable(url: String): Boolean = false
        }
        val starter = object : VmStarter {
            override fun startTerminalVm(): Boolean = true
        }
        val dispatcher = StandardTestDispatcher(testScheduler)
        val viewModel = GrokLauncherViewModel(
            probe = probe,
            vmStarter = starter,
            ioDispatcher = dispatcher,
            pollDelayMs = 100L,
            maxAttempts = 3
        )

        viewModel.connectAndLaunch()
        advanceTimeBy(500L)
        runCurrent()

        assertEquals(ConnectionState.TIMEOUT, viewModel.uiState.value.connectionState)
    }

    @Test
    fun `openTerminalManually delegates to VmStarter`() {
        var opened = false
        val probe = object : ServerProbe {
            override suspend fun isServerReachable(url: String): Boolean = false
        }
        val starter = object : VmStarter {
            override fun startTerminalVm(): Boolean {
                opened = true
                return true
            }
        }
        val viewModel = GrokLauncherViewModel(probe = probe, vmStarter = starter)
        viewModel.openTerminalManually()
        assertTrue(opened)
    }
}

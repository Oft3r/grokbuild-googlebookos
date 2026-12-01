package com.oft3r.grokbuild

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

class GrokLauncherViewModel(
    private val probe: ServerProbe,
    private val vmStarter: VmStarter,
    private val serverUrl: String = GrokEndpoints.DEFAULT_NOVNC_URL,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
    private val pollDelayMs: Long = 1000L,
    private val maxAttempts: Int = 40
) : ViewModel() {

    private val _uiState = MutableStateFlow(GrokUiState(serverUrl = serverUrl))
    val uiState: StateFlow<GrokUiState> = _uiState.asStateFlow()

    private var connectionJob: Job? = null

    fun connectAndLaunch() {
        connectionJob?.cancel()
        connectionJob = viewModelScope.launch(ioDispatcher) {
            _uiState.update {
                it.copy(
                    connectionState = ConnectionState.CHECKING,
                    serverUrl = serverUrl,
                    attemptCount = 1,
                    statusMessage = "Conectando con el entorno de Grok Build..."
                )
            }

            if (probe.isServerReachable(serverUrl)) {
                _uiState.update {
                    it.copy(
                        connectionState = ConnectionState.READY,
                        statusMessage = "Grok Build listo"
                    )
                }
                return@launch
            }

            // VM is asleep -> wake Terminal VM in the background
            vmStarter.startTerminalVm()
            _uiState.update {
                it.copy(
                    connectionState = ConnectionState.WAKING_VM,
                    statusMessage = "Iniciando el entorno Linux de Grok Build..."
                )
            }

            for (attempt in 2..maxAttempts) {
                delay(pollDelayMs)
                _uiState.update {
                    it.copy(
                        attemptCount = attempt,
                        statusMessage = "Esperando a que Grok Build esté listo (intento $attempt/$maxAttempts)..."
                    )
                }
                if (probe.isServerReachable(serverUrl)) {
                    _uiState.update {
                        it.copy(
                            connectionState = ConnectionState.READY,
                            statusMessage = "Grok Build listo"
                        )
                    }
                    // Bring Grok Build APK back in front so Terminal stays hidden behind
                    vmStarter.bringLauncherToFront()
                    return@launch
                }
            }

            _uiState.update {
                it.copy(
                    connectionState = ConnectionState.TIMEOUT,
                    statusMessage = "Grok Build tardó en responder. Verifica que la Terminal esté activa y toca Reintentar."
                )
            }
        }
    }

    fun openTerminalManually() {
        vmStarter.startTerminalVm()
    }
}

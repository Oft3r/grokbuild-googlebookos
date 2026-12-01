package com.oft3r.grokbuild

import java.net.HttpURLConnection
import java.net.URL

enum class ConnectionState {
    CHECKING,
    WAKING_VM,
    READY,
    TIMEOUT
}

data class GrokUiState(
    val connectionState: ConnectionState = ConnectionState.CHECKING,
    val serverUrl: String = GrokEndpoints.DEFAULT_NOVNC_URL,
    val attemptCount: Int = 0,
    val statusMessage: String = "Conectando con Grok Build..."
)

interface ServerProbe {
    suspend fun isServerReachable(url: String): Boolean
}

interface VmStarter {
    fun startTerminalVm(): Boolean
    fun bringLauncherToFront() {}
}

object GrokEndpoints {
    const val DEFAULT_NOVNC_URL = "http://localhost:18086/"
}

class HttpServerProbe(
    private val timeoutMs: Int = 1500
) : ServerProbe {
    override suspend fun isServerReachable(url: String): Boolean {
        var connection: HttpURLConnection? = null
        return try {
            connection = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                requestMethod = "GET"
                instanceFollowRedirects = false
            }
            val code = connection.responseCode
            code in 200..499
        } catch (_: Exception) {
            false
        } finally {
            connection?.disconnect()
        }
    }
}

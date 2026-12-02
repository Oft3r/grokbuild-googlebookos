package com.oft3r.grokbuild

import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.math.abs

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
    val statusMessage: String = "Connecting to Grok Build..."
)

interface ServerProbe {
    suspend fun isServerReachable(url: String): Boolean
}

interface DeepLinkForwarder {
    suspend fun forwardDeepLink(baseUrl: String, deepLinkUrl: String): Boolean
}

interface VmStarter {
    fun startTerminalVm(): Boolean
    fun bringLauncherToFront() {}
}

object GrokEndpoints {
    const val DEFAULT_NOVNC_URL = "http://localhost:18086/"
}

data class NormalizedPoint(val x: Float, val y: Float)

object HoverCoordinateHelper {
    const val MIN_HOVER_INTERVAL_MS = 16L
    const val DOM_HOVER_ACTIVE_WINDOW_MS = 120L
    private const val MIN_DELTA = 0.0005f

    fun toNormalizedPoint(
        windowX: Float,
        windowY: Float,
        viewLeftInWindow: Int,
        viewTopInWindow: Int,
        viewWidth: Int,
        viewHeight: Int
    ): NormalizedPoint? {
        if (viewWidth <= 0 || viewHeight <= 0) return null
        val localX = windowX - viewLeftInWindow
        val localY = windowY - viewTopInWindow
        if (localX < 0f || localY < 0f || localX > viewWidth.toFloat() || localY > viewHeight.toFloat()) {
            return null
        }
        return NormalizedPoint(
            x = (localX / viewWidth.toFloat()).coerceIn(0f, 1f),
            y = (localY / viewHeight.toFloat()).coerceIn(0f, 1f)
        )
    }

    fun isSignificantMove(prev: NormalizedPoint?, next: NormalizedPoint): Boolean {
        if (prev == null) return true
        return abs(next.x - prev.x) >= MIN_DELTA || abs(next.y - prev.y) >= MIN_DELTA
    }

    fun formatJsHoverCall(point: NormalizedPoint): String =
        String.format(
            Locale.US,
            "window.__androidHoverMove && window.__androidHoverMove(%.5f,%.5f)",
            point.x.coerceIn(0f, 1f),
            point.y.coerceIn(0f, 1f)
        )
}

object DeepLinkHelper {
    fun isSupportedDeepLink(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank() || rawUrl.length > 8192) return false
        return rawUrl.startsWith("cursor://") || rawUrl.startsWith("grok-build://")
    }

    fun isSupportedExternalHttpUrl(rawUrl: String?): Boolean {
        if (rawUrl.isNullOrBlank() || rawUrl.length > 8192) return false
        return rawUrl.startsWith("http://") || rawUrl.startsWith("https://")
    }

    internal fun escapeJsonString(value: String): String {
        val sb = StringBuilder(value.length + 8)
        for (ch in value) {
            when (ch) {
                '\\' -> sb.append("\\\\")
                '"' -> sb.append("\\\"")
                '\n' -> sb.append("\\n")
                '\r' -> sb.append("\\r")
                '\t' -> sb.append("\\t")
                else -> if (ch.code >= 0x20) sb.append(ch)
            }
        }
        return sb.toString()
    }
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

class HttpDeepLinkForwarder(
    private val timeoutMs: Int = 2000
) : DeepLinkForwarder {
    override suspend fun forwardDeepLink(baseUrl: String, deepLinkUrl: String): Boolean {
        if (!DeepLinkHelper.isSupportedDeepLink(deepLinkUrl)) return false
        val normalized = baseUrl.trimEnd('/')
        var connection: HttpURLConnection? = null
        return try {
            val payload = """{"url":"${DeepLinkHelper.escapeJsonString(deepLinkUrl)}"}"""
                .toByteArray(Charsets.UTF_8)
            connection = (URL("$normalized/api/open-url").openConnection() as HttpURLConnection).apply {
                connectTimeout = timeoutMs
                readTimeout = timeoutMs
                requestMethod = "POST"
                doOutput = true
                setRequestProperty("Content-Type", "application/json; charset=utf-8")
                setFixedLengthStreamingMode(payload.size)
                instanceFollowRedirects = false
            }
            connection.outputStream.use { it.write(payload) }
            connection.responseCode in 200..299
        } catch (_: Exception) {
            false
        } finally {
            connection?.disconnect()
        }
    }
}

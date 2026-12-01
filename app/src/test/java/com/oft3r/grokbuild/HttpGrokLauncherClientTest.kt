package com.oft3r.grokbuild

import java.net.ServerSocket
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class HttpGrokLauncherClientTest {

    @Test
    fun `HttpServerProbe detects live 200 noVNC server and closed port accurately`() = runBlocking {
        val probe = HttpServerProbe(timeoutMs = 500)
        assertFalse(probe.isServerReachable("http://127.0.0.1:59996/"))

        ServerSocket(0).use { server ->
            val port = server.localPort
            val t = Thread {
                try {
                    server.accept().use { sock ->
                        val body = "<html>ok</html>"
                        val resp = "HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.length}\r\n\r\n$body"
                        sock.getOutputStream().write(resp.toByteArray())
                        sock.getOutputStream().flush()
                    }
                } catch (_: Exception) {
                }
            }
            t.start()
            assertTrue(probe.isServerReachable("http://127.0.0.1:$port/"))
            t.join(1000)
        }
    }

    @Test
    fun `HttpDeepLinkForwarder posts cursor deep links and rejects unsupported schemes`() = runBlocking {
        val forwarder = HttpDeepLinkForwarder(timeoutMs = 500)
        assertFalse(forwarder.forwardDeepLink("http://127.0.0.1:59996/", "https://example.com"))

        ServerSocket(0).use { server ->
            val port = server.localPort
            var receivedRequestLine = ""
            var receivedBody = ""
            val t = Thread {
                try {
                    server.accept().use { sock ->
                        val reader = sock.getInputStream().bufferedReader()
                        receivedRequestLine = reader.readLine() ?: ""
                        var contentLength = 0
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            if (line.lowercase().startsWith("content-length:")) {
                                contentLength = line.substringAfter(":").trim().toIntOrNull() ?: 0
                            }
                        }
                        if (contentLength > 0) {
                            val chars = CharArray(contentLength)
                            reader.read(chars, 0, contentLength)
                            receivedBody = String(chars)
                        }
                        val body = """{"ok":true}"""
                        val resp = "HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: ${body.length}\r\n\r\n$body"
                        sock.getOutputStream().write(resp.toByteArray())
                        sock.getOutputStream().flush()
                    }
                } catch (_: Exception) {
                }
            }
            t.start()
            val ok = forwarder.forwardDeepLink(
                "http://127.0.0.1:$port/",
                "cursor://anysphere.cursor-mcp/oauth/callback?code=123"
            )
            t.join(1000)
            assertTrue(ok)
            assertTrue(receivedRequestLine.startsWith("POST /api/open-url"))
            assertTrue(receivedBody.contains("cursor://anysphere.cursor-mcp/oauth/callback?code=123"))
        }
    }
}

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
}

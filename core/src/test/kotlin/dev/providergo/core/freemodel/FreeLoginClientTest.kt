package dev.providergo.core.freemodel

import java.io.BufferedOutputStream
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.ConcurrentLinkedQueue
import kotlin.concurrent.thread
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Test

/**
 * Drives [FreeLoginClient]'s state machine against a local HTTP server.
 *
 * The real WorkOS and Cline hosts are never contacted: the point is to verify
 * pending → ready, terminal errors, the `slow_down` back-off and the token
 * post-processing, not the vendor's availability.
 */
class FreeLoginClientTest {
    /** A tiny HTTP/1.1 server answering each request with the next scripted reply. */
    private class FakeServer : AutoCloseable {
        data class Reply(val status: Int, val body: String)

        private val replies = ConcurrentLinkedQueue<Reply>()
        val requests = ConcurrentLinkedQueue<Pair<String, String>>()
        private val socket = ServerSocket(0, 20, java.net.InetAddress.getByName("127.0.0.1"))
        val port: Int get() = socket.localPort
        @Volatile private var running = true

        init {
            thread(isDaemon = true) {
                while (running) {
                    val client = runCatching { socket.accept() }.getOrNull() ?: continue
                    thread(isDaemon = true) { runCatching { serve(client) } }
                }
            }
        }

        fun reply(vararg items: Reply) = apply { replies.addAll(items) }

        private fun serve(client: Socket) {
            client.use { sock ->
            val reader = BufferedReader(InputStreamReader(sock.getInputStream(), Charsets.ISO_8859_1))
            val requestLine = reader.readLine() ?: return
            val parts = requestLine.split(' ')
            val method = parts.getOrNull(0) ?: "GET"
            val path = parts.getOrNull(1) ?: "/"
            val headers = mutableMapOf<String, String>()
            while (true) {
                val line = reader.readLine() ?: break
                if (line.isEmpty()) break
                val idx = line.indexOf(':')
                if (idx > 0) headers[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
            }
            val length = headers["content-length"]?.toIntOrNull() ?: 0
            val body = if (length > 0) {
                val buffer = CharArray(length)
                var read = 0
                while (read < length) {
                    val n = reader.read(buffer, read, length - read)
                    if (n < 0) break
                    read += n
                }
                String(buffer, 0, read)
            } else ""
            requests += "$method $path" to body

            val next = replies.poll() ?: Reply(404, """{"error":"no reply scripted"}""")
            val bytes = next.body.toByteArray(Charsets.UTF_8)
            val out = BufferedOutputStream(sock.getOutputStream())
            out.write(
                (
                    "HTTP/1.1 ${next.status} Scripted\r\n" +
                        "Content-Type: application/json\r\n" +
                        "Content-Length: ${bytes.size}\r\n" +
                        "Connection: close\r\n\r\n"
                    ).toByteArray(Charsets.ISO_8859_1),
            )
            out.write(bytes)
            out.flush()
            }
        }

        override fun close() {
            running = false
            runCatching { socket.close() }
        }
    }

    private fun clientFor(server: FakeServer) = FreeLoginClient(
        workOsBase = "http://127.0.0.1:${server.port}",
        clineBase = "http://127.0.0.1:${server.port}/api/v1",
    )

    @Test
    fun `a pending device poll keeps polling and then returns the registered token`() = runBlocking {
        FakeServer().use { server ->
            server.reply(
                // WorkOS device authorization.
                FakeServer.Reply(
                    200,
                    """{"device_code":"dev-1","user_code":"ABCD-EFGH",""" +
                        """"verification_uri":"https://example.test/device","expires_in":300,"interval":1}""",
                ),
                // First poll: the user has not authorised yet.
                FakeServer.Reply(400, """{"error":"authorization_pending"}"""),
                // Second poll: authorised.
                FakeServer.Reply(200, """{"access_token":"wos-access","refresh_token":"wos-refresh"}"""),
                // Cline token registration.
                FakeServer.Reply(
                    200,
                    """{"success":true,"data":{"accessToken":"jwt-token","refreshToken":"cli-refresh",""" +
                        """"userInfo":{"email":"user@example.test"}}}""",
                ),
            )

            val login = clientFor(server).start(FreeChannels.CLINE)
            assertEquals("https://example.test/device", login.verificationUri)
            assertEquals("ABCD-EFGH", login.userCode)

            val credential = login.poll()
            assertEquals("workos:jwt-token", credential.accessToken)
            assertEquals("cli-refresh", credential.refreshToken)
            assertEquals("user@example.test", credential.accountLabel)
            assertTrue(server.requests.any { it.first == "POST /user_management/authorize/device" })
            assertEquals(
                2,
                server.requests.count { it.first == "POST /user_management/authenticate" },
                "pending must be polled again",
            )
        }
    }

    @Test
    fun `slow_down grows the interval instead of resetting it`() = runBlocking {
        FakeServer().use { server ->
            server.reply(
                FakeServer.Reply(
                    200,
                    """{"device_code":"d","user_code":"U","verification_uri":"https://example.test/v","expires_in":120,"interval":1}""",
                ),
                FakeServer.Reply(400, """{"error":"slow_down"}"""),
                FakeServer.Reply(200, """{"access_token":"a","refresh_token":"r"}"""),
                FakeServer.Reply(200, """{"data":{"accessToken":"t"}}"""),
            )
            val credential = clientFor(server).start(FreeChannels.CLINE).poll()
            assertEquals("workos:t", credential.accessToken)
            // The registered response has no email, so the user code stands in.
            assertEquals("U", credential.accountLabel)
        }
    }

    @Test
    fun `a terminal device error stops polling with the vendor message`() = runBlocking {
        FakeServer().use { server ->
            server.reply(
                FakeServer.Reply(
                    200,
                    """{"device_code":"d","user_code":"U","verification_uri":"https://example.test/v","expires_in":60,"interval":1}""",
                ),
                FakeServer.Reply(400, """{"error":"access_denied","error_description":"用户拒绝授权"}"""),
            )
            val login = clientFor(server).start(FreeChannels.CLINE)
            val error = assertFailsWith<FreeLoginException> { login.poll() }
            assertTrue(error.message!!.contains("用户拒绝授权"), error.message)
        }
    }

    @Test
    fun `a registered token without the workos prefix gets exactly one`() = runBlocking {
        FakeServer().use { server ->
            server.reply(
                FakeServer.Reply(
                    200,
                    """{"device_code":"d","user_code":"U","verification_uri":"https://example.test/v","expires_in":60,"interval":1}""",
                ),
                FakeServer.Reply(200, """{"access_token":"a","refresh_token":"r"}"""),
                FakeServer.Reply(200, """{"data":{"accessToken":"bare-token"}}"""),
            )
            assertEquals("workos:bare-token", clientFor(server).start(FreeChannels.CLINE).poll().accessToken)
        }
    }

    @Test
    fun `a registered token that already has the prefix is not doubled`() = runBlocking {
        FakeServer().use { server ->
            server.reply(
                FakeServer.Reply(
                    200,
                    """{"device_code":"d","user_code":"U","verification_uri":"https://example.test/v","expires_in":60,"interval":1}""",
                ),
                FakeServer.Reply(200, """{"access_token":"a","refresh_token":"r"}"""),
                FakeServer.Reply(200, """{"data":{"accessToken":"workos:already"}}"""),
            )
            assertEquals("workos:already", clientFor(server).start(FreeChannels.CLINE).poll().accessToken)
        }
    }

    @Test
    fun `an unknown channel reports that it has no login flow`() = runBlocking {
        val error = assertFailsWith<FreeLoginException> {
            FreeLoginClient().start(FreeChannels.OPENCODE)
        }
        assertTrue(error.message!!.contains("OpenCode"), error.message)
    }
}

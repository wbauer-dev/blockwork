package app.blockwork.data.update

import com.google.common.truth.Truth.assertThat
import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Test
import java.net.InetSocketAddress

/** Talks to a local stub server standing in for api.github.com. */
class ReleaseClientTest {
    private class Captured(val method: String, val path: String, val headers: Map<String, String>)

    private val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
    private var reply: Pair<Int, String> = 200 to "{}"
    private val requests = mutableListOf<Captured>()

    init {
        server.createContext("/") { ex ->
            requests += Captured(
                ex.requestMethod,
                ex.requestURI.path,
                ex.requestHeaders.mapValues { it.value.first() }.mapKeys { it.key.lowercase() },
            )
            val bytes = reply.second.toByteArray()
            ex.sendResponseHeaders(reply.first, if (bytes.isEmpty()) -1 else bytes.size.toLong())
            if (bytes.isNotEmpty()) ex.responseBody.use { it.write(bytes) }
            ex.close()
        }
        server.start()
    }

    private val client = ReleaseClient("Blockwork/test", "owner/repo", "http://127.0.0.1:${server.address.port}")

    @After fun stop() = server.stop(0)

    @Test fun readsTagAndReleasePage() {
        reply = 200 to """{"tag_name":"v0.9.0","name":"Blockwork 0.9.0","draft":false,
            "html_url":"https://github.com/owner/repo/releases/tag/v0.9.0","assets":[]}"""
        assertThat(client.latest()).isEqualTo(ReleaseCheck.Found("v0.9.0", "https://github.com/owner/repo/releases/tag/v0.9.0"))

        val r = requests.single()
        assertThat(r.method).isEqualTo("GET")
        assertThat(r.path).isEqualTo("/repos/owner/repo/releases/latest")
        assertThat(r.headers["user-agent"]).isEqualTo("Blockwork/test")
        assertThat(r.headers["accept"]).isEqualTo("application/vnd.github+json")
        assertThat(r.headers).doesNotContainKey("authorization")
    }

    @Test fun neverLinksOutsideTheRepository() {
        reply = 200 to """{"tag_name":"v0.9.0","html_url":"https://example.com/evil.apk"}"""
        assertThat(client.latest()).isEqualTo(ReleaseCheck.Found("v0.9.0", "https://github.com/owner/repo/releases/latest"))
        reply = 200 to """{"tag_name":"v0.9.0"}"""
        assertThat(client.latest()).isEqualTo(ReleaseCheck.Found("v0.9.0", "https://github.com/owner/repo/releases/latest"))
    }

    @Test fun mapsStatusCodes() {
        reply = 404 to """{"message":"Not Found"}"""
        assertThat(client.latest()).isEqualTo(ReleaseCheck.NoRelease)
        reply = 403 to """{"message":"API rate limit exceeded"}"""
        assertThat((client.latest() as ReleaseCheck.Failed).message).contains("rate limit")
        reply = 502 to ""
        assertThat((client.latest() as ReleaseCheck.Failed).message).contains("502")
    }

    @Test fun unreadableAnswersFail() {
        reply = 200 to "not json"
        assertThat(client.latest()).isInstanceOf(ReleaseCheck.Failed::class.java)
        reply = 200 to """{"name":"no tag"}"""
        assertThat(client.latest()).isInstanceOf(ReleaseCheck.Failed::class.java)
    }

    @Test fun noConnection() {
        server.stop(0)
        assertThat(client.latest()).isInstanceOf(ReleaseCheck.Failed::class.java)
    }
}

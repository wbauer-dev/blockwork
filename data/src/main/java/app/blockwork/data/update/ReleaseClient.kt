package app.blockwork.data.update

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI

sealed interface ReleaseCheck {
    /** [url]: the release page on GitHub, where the APK can be downloaded. */
    data class Found(val tag: String, val url: String) : ReleaseCheck

    /** The repository has no published release yet. */
    data object NoRelease : ReleaseCheck

    data class Failed(val message: String) : ReleaseCheck
}

/**
 * Asks GitHub's public REST API for the latest published release of the app's repository (drafts and
 * pre-releases excluded). No account, no token: the request carries only a generic User-Agent, so
 * GitHub learns the phone's IP address and nothing else. Blocking; call on an IO thread.
 */
class ReleaseClient(
    private val userAgent: String,
    private val repository: String = REPOSITORY,
    private val baseUrl: String = "https://api.github.com",
) {
    private val json = Json { ignoreUnknownKeys = true }

    /** GET /repos/{owner}/{repo}/releases/latest */
    fun latest(): ReleaseCheck {
        val response = try {
            get("/repos/$repository/releases/latest")
        } catch (e: IOException) {
            return ReleaseCheck.Failed("No connection to GitHub (${e.javaClass.simpleName})")
        }
        return when (response.code) {
            200 -> parse(response.body) ?: ReleaseCheck.Failed("GitHub sent an answer Blockwork could not read")
            404 -> ReleaseCheck.NoRelease
            403, 429 -> ReleaseCheck.Failed("GitHub rate limit reached, try again later")
            else -> ReleaseCheck.Failed("GitHub answered HTTP ${response.code}")
        }
    }

    private fun parse(body: String): ReleaseCheck.Found? = runCatching {
        val obj = json.parseToJsonElement(body).jsonObject
        val tag = stringField(obj, "tag_name") ?: return null
        // Only ever open a page of this repository, whatever the response says.
        val url = stringField(obj, "html_url")?.takeIf { it.startsWith("https://github.com/$repository/") }
            ?: "https://github.com/$repository/releases/latest"
        ReleaseCheck.Found(tag, url)
    }.getOrNull()

    private class Response(val code: Int, val body: String)

    private fun get(path: String): Response {
        val conn = URI(baseUrl + path).toURL().openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "GET"
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.setRequestProperty("User-Agent", userAgent)
            conn.setRequestProperty("Accept", "application/vnd.github+json")
            conn.setRequestProperty("X-GitHub-Api-Version", "2022-11-28")
            val code = conn.responseCode
            val stream = if (code >= 400) conn.errorStream else conn.inputStream
            return Response(code, stream?.use { String(it.readBytes()) }.orEmpty())
        } finally {
            conn.disconnect()
        }
    }

    private fun stringField(obj: JsonObject, key: String): String? =
        obj[key]?.jsonPrimitive?.takeIf { it.isString }?.content?.takeIf { it.isNotBlank() }

    companion object {
        const val REPOSITORY = "wbauer-dev/blockwork"
    }
}

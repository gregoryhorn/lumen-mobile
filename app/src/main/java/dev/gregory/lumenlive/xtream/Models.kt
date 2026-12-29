package dev.gregory.lumenlive.xtream

import java.net.URI
import java.net.URISyntaxException
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

class Portal private constructor(internal val base: HttpUrl) {
    val url: String = base.toString().trimEnd('/')
    val displayHost: String = base.host.let { if (':' in it) "[$it]" else it } +
        if (base.port == HttpUrl.defaultPort(base.scheme)) "" else ":${base.port}"

    companion object {
        private val fixtureAuthority = Regex("(?:127\\.0\\.0\\.1|10\\.0\\.2\\.2)(?::[0-9]+)?")
        private val explicitScheme = Regex("^[a-zA-Z][a-zA-Z0-9+.-]*://")

        fun parse(raw: String, allowFixture: Boolean = false): Portal {
            val input = raw.trim()
            if (input.isEmpty() || input.length > 4096 || input.startsWith('/')) throw invalidPortal()
            val text = if (explicitScheme.containsMatchIn(input)) input else "https://$input"
            val uri = strictUri(text) ?: throw invalidPortal()
            val authority = uri.rawAuthority ?: throw invalidPortal()
            if (uri.host == null || authority.endsWith(':') || uri.rawQuery != null || uri.rawFragment != null) {
                throw invalidPortal()
            }
            val https = uri.scheme.equals("https", ignoreCase = true)
            if (!https && !(allowFixture && uri.scheme.equals("http", ignoreCase = true) &&
                    fixtureAuthority.matches(authority))) {
                throw XtreamFailure("Use an HTTPS portal address.")
            }
            val parsed = text.toHttpUrlOrNull() ?: throw invalidPortal()
            val path = parsed.encodedPath.trimEnd('/').removeSuffix("/player_api.php").trimEnd('/')
            return Portal(parsed.newBuilder().encodedPath(path.ifEmpty { "/" }).build())
        }

        private fun invalidPortal() = XtreamFailure("Enter a valid portal address without login details.")
    }
}

/** Reject browser-style URL repairs (backslashes, userinfo or an escaped authority). */
internal fun strictUri(value: String): URI? {
    if (value.length > 8192 || value.any { it == '\\' || it.isISOControl() || it.isWhitespace() }) return null
    val uri = try { URI(value) } catch (_: URISyntaxException) { return null }
    if (uri.isOpaque || uri.rawAuthority?.any { it == '@' || it == '%' } == true) return null
    return uri
}

class Account(val portal: Portal, val username: String, val password: String) {
    init {
        if (listOf(username, password).any {
                it.isBlank() || it.length > 4096 || it == "." || it == ".." || it.any(Char::isISOControl)
            }) throw XtreamFailure("Enter a valid username and password.")
    }

    override fun toString(): String = "Account(redacted)"
}

data class Group(val id: String, val name: String, val streamCount: Long? = null)
data class Channel(val id: String, val name: String, val groupId: String, val extension: String)
data class Program(val title: String, val start: Long, val end: Long, val description: String? = null)
data class Catalog(
    val groups: List<Group>,
    val allowedFormats: Set<String> = emptySet(),
    val hiddenGroupIds: Set<String> = emptySet(),
)

class XtreamFailure(
    val userMessage: String,
    val status: Int? = null,
    internal val networkFailure: Boolean = false,
    internal val accountDenied: Boolean = false,
) : Exception(userMessage)

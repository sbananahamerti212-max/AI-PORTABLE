package eu.kanade.tachiyomi.data.remotesmb

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

class SmbUrl(
    val host: String,
    val port: Int,
    val share: String,
    val path: String,
    val username: String?,
    val password: String?,
) {
    fun canonicalUrl(path: String = this.path): String {
        require(path.startsWith('/')) { "SMB path must be absolute within its share" }
        require(path.none { it.code < 0x20 || it.code == 0x7f }) { "SMB path cannot contain control characters" }
        val hostValue = if (host.contains(':')) "[$host]" else host
        return "smb://$hostValue:$port/${encodePathSegment(share)}${encodePath(path)}"
    }

    fun childUrl(name: String): String {
        require(name.isNotEmpty() && '/' !in name && '\\' !in name && name.none { it.code < 0x20 || it.code == 0x7f }) {
            "Child name must be a single path segment without control characters"
        }
        val parent = path.trimEnd('/')
        return canonicalUrl("${if (parent.isEmpty()) "" else parent}/$name")
    }

    override fun toString(): String = canonicalUrl()

    companion object {
        internal fun encodePath(path: String): String = buildString {
            val safe = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789-._~!$&'()*+,;=:@/"
            for (byte in path.toByteArray(StandardCharsets.UTF_8)) {
                val value = byte.toInt() and 0xff
                val char = value.toChar()
                if (value < 128 && char in safe) append(char)
                else append("%%%02X".format(value))
            }
        }

        internal fun encodePathSegment(segment: String): String = encodePath(segment).replace("/", "%2F")
    }
}

object SmbUrlParser {
    fun parse(input: String): SmbUrl {
        require(input.startsWith("smb://", ignoreCase = true)) { "URL must use smb://" }
        val rest = input.substring(6)
        val authorityEnd = rest.indexOf('/')
        require(authorityEnd > 0) { "SMB URL must include a host and share" }
        val authority = rest.substring(0, authorityEnd)
        val rawPath = rest.substring(authorityEnd)
        val at = authority.lastIndexOf('@')
        val userInfo = if (at >= 0) authority.substring(0, at) else null
        val hostPort = if (at >= 0) authority.substring(at + 1) else authority
        require(hostPort.isNotEmpty()) { "SMB URL must include a host" }

        val host: String
        val port: Int
        if (hostPort.startsWith('[')) {
            val close = hostPort.indexOf(']')
            require(close > 1) { "Invalid IPv6 host" }
            host = hostPort.substring(1, close)
            require(host.contains(':') && host.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' || it in ":.%" }) {
                "Invalid IPv6 host"
            }
            val suffix = hostPort.substring(close + 1)
            require(suffix.isEmpty() || suffix.startsWith(':')) { "Invalid host/port" }
            port = if (suffix.isEmpty()) DEFAULT_PORT else parsePort(suffix.substring(1))
        } else {
            require(hostPort.count { it == ':' } <= 1) { "IPv6 hosts must be bracketed" }
            val colon = hostPort.lastIndexOf(':')
            val hasPort = colon >= 0
            host = if (hasPort) hostPort.substring(0, colon) else hostPort
            port = if (hasPort) parsePort(hostPort.substring(colon + 1)) else DEFAULT_PORT
            require(
                host.isNotEmpty() && host.length <= 253 && host.split('.').all { label ->
                    label.isNotEmpty() && label.length <= 63 &&
                        label.first().isLetterOrDigit() && label.last().isLetterOrDigit() &&
                        label.all { it.isLetterOrDigit() || it == '-' }
                },
            ) { "Invalid host" }
        }

        val segments = rawPath.substring(1).split('/')
        require(segments.first().isNotEmpty()) { "SMB URL must include a share" }
        val decoded = segments.map(::decodeComponent)
        val share = decoded.first()
        require(share.isNotEmpty() && '\\' !in share && '/' !in share) { "Invalid SMB share" }
        val path = "/" + decoded.drop(1).joinToString("/")
        val credentials = userInfo?.let {
            val separator = it.indexOf(':')
            Credentials(
                decodeComponent(if (separator < 0) it else it.substring(0, separator)),
                if (separator < 0) null else decodeComponent(it.substring(separator + 1)),
            )
        }
        return SmbUrl(host, port, share, path, credentials?.username, credentials?.password)
    }

    private fun parsePort(value: String): Int {
        require(value.isNotEmpty() && value.all(Char::isDigit)) { "Invalid SMB port" }
        val port = value.toIntOrNull() ?: throw IllegalArgumentException("Invalid SMB port")
        require(port in 1..65535) { "SMB port must be between 1 and 65535" }
        return port
    }

    private fun decodeComponent(value: String): String {
        val bytes = ByteArrayOutputStream()
        var index = 0
        while (index < value.length) {
            if (value[index] == '%') {
                require(index + 2 < value.length) { "Incomplete percent escape" }
                val high = value[index + 1].digitToIntOrNull(16)
                val low = value[index + 2].digitToIntOrNull(16)
                require(high != null && low != null) { "Invalid percent escape" }
                bytes.write((high shl 4) or low)
                index += 3
            } else {
                val codePoint = value.codePointAt(index)
                bytes.write(String(Character.toChars(codePoint)).toByteArray(StandardCharsets.UTF_8))
                index += Character.charCount(codePoint)
            }
        }
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val decoded = decoder.decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        require(decoded.none { it.code < 0x20 || it.code == 0x7f }) { "SMB URL components cannot contain control characters" }
        return decoded
    }

    private data class Credentials(val username: String, val password: String?)

    private const val DEFAULT_PORT = 445
}

package eu.kanade.tachiyomi.data.remoteftp

import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.charset.CodingErrorAction
import java.nio.charset.StandardCharsets

data class FtpUrl(
    val host: String,
    val port: Int,
    val path: String,
    val username: String?,
    val password: String?,
) {
    fun canonicalUrl(path: String = this.path): String {
        require(path.startsWith('/')) { "FTP path must be absolute" }
        require(path.none { it.code < 0x20 || it.code == 0x7f }) { "FTP path cannot contain control characters" }
        return "ftp://$authorityHost:$port${encodePath(path)}"
    }

    fun childUrl(fileName: String): String {
        require(
            fileName.isNotEmpty() && '/' !in fileName && fileName.none { it.code < 0x20 || it.code == 0x7f },
        ) { "Child name must be a single path segment without control characters" }
        val parent = path.trimEnd('/')
        return canonicalUrl("${if (parent.isEmpty()) "" else parent}/$fileName")
    }

    private val authorityHost: String
        get() = if (host.contains(':') && !host.startsWith('[')) "[$host]" else host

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
    }
}

object FtpUrlParser {
    fun parse(input: String): FtpUrl {
        require(input.startsWith("ftp://", ignoreCase = true)) { "URL must use ftp://" }
        val rest = input.substring(6)
        val authorityEnd = rest.indexOf('/').let { if (it < 0) rest.length else it }
        val authority = rest.substring(0, authorityEnd)
        require(authority.isNotEmpty()) { "FTP URL must include a host" }
        val rawPath = if (authorityEnd == rest.length) "/" else rest.substring(authorityEnd)

        val at = authority.lastIndexOf('@')
        val userInfo = if (at >= 0) authority.substring(0, at) else null
        val hostPort = if (at >= 0) authority.substring(at + 1) else authority
        require(hostPort.isNotEmpty()) { "FTP URL must include a host" }

        val host: String
        val port: Int
        if (hostPort.startsWith('[')) {
            val close = hostPort.indexOf(']')
            require(close > 1) { "Invalid IPv6 host" }
            host = hostPort.substring(1, close)
            require(host.contains(':') && host.all { it.isDigit() || it.lowercaseChar() in 'a'..'f' || it in ":.%" }) { "Invalid IPv6 host" }
            val suffix = hostPort.substring(close + 1)
            require(suffix.isEmpty() || suffix.startsWith(':')) { "Invalid host/port" }
            port = if (suffix.isEmpty()) 21 else parsePort(suffix.substring(1))
        } else {
            val colon = hostPort.lastIndexOf(':')
            val hasPort = colon >= 0
            host = if (hasPort) hostPort.substring(0, colon) else hostPort
            port = if (hasPort) parsePort(hostPort.substring(colon + 1)) else 21
            require(
                host.isNotEmpty() && host.length <= 253 &&
                    host.split('.').all { label ->
                        label.isNotEmpty() && label.length <= 63 &&
                            label.first().isLetterOrDigit() && label.last().isLetterOrDigit() &&
                            label.all { it.isLetterOrDigit() || it == '-' }
                    },
            ) { "Invalid host" }
        }

        require(rawPath.startsWith('/')) { "FTP path must be absolute" }
        val username: String?
        val password: String?
        if (userInfo == null) {
            username = null
            password = null
        } else {
            val separator = userInfo.indexOf(':')
            username = decodeComponent(if (separator < 0) userInfo else userInfo.substring(0, separator))
            password = if (separator < 0) null else decodeComponent(userInfo.substring(separator + 1))
        }
        return FtpUrl(host, port, decodeComponent(rawPath), username, password)
    }

    private fun parsePort(value: String): Int {
        require(value.isNotEmpty() && value.all(Char::isDigit)) { "Invalid FTP port" }
        val port = value.toIntOrNull() ?: throw IllegalArgumentException("Invalid FTP port")
        require(port in 1..65535) { "FTP port must be between 1 and 65535" }
        return port
    }

    private fun decodeComponent(value: String): String {
        val bytes = ByteArrayOutputStream()
        var index = 0
        while (index < value.length) {
            if (value[index] == '%') {
                require(index + 2 < value.length) { "Incomplete percent escape" }
                val hi = value[index + 1].digitToIntOrNull(16)
                val lo = value[index + 2].digitToIntOrNull(16)
                require(hi != null && lo != null) { "Invalid percent escape" }
                bytes.write((hi shl 4) or lo)
                index += 3
            } else {
                val cp = value.codePointAt(index)
                bytes.write(String(Character.toChars(cp)).toByteArray(StandardCharsets.UTF_8))
                index += Character.charCount(cp)
            }
        }
        val decoder = StandardCharsets.UTF_8.newDecoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val decoded = decoder.decode(ByteBuffer.wrap(bytes.toByteArray())).toString()
        require(decoded.none { it.code < 0x20 || it.code == 0x7f }) {
            "FTP URL components cannot contain control characters"
        }
        return decoded
    }
}

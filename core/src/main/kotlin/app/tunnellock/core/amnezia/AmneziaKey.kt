package app.tunnellock.core.amnezia

import app.tunnellock.core.model.ServerProfile
import app.tunnellock.core.openvpn.OpenVpnConfig
import app.tunnellock.core.parser.LinkParser
import app.tunnellock.core.parser.ParseException
import app.tunnellock.core.parser.ParsedServer
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.Base64
import java.util.zip.InflaterInputStream

/** An AmneziaVPN key that was read but holds no server TunnelLock can connect to. */
class AmneziaKeyException(val reason: Reason, message: String) : ParseException(message) {
    enum class Reason {
        /** Amnezia Free or Premium: only Amnezia's own service turns the key into a server, for its own app. */
        SUBSCRIPTION,

        /** Full access to someone's server (its SSH login), not a connection. */
        ADMIN,

        /** Only protocols TunnelLock does not have. */
        PROTOCOL,
    }
}

/**
 * Keys and files of the AmneziaVPN app: `vpn://` and Base64 of Qt's qCompress() of a JSON
 * description of the server, with a client config for each protocol ("container") on it.
 * Each becomes a server of its own, kept as the plain .conf, .ovpn or Xray JSON inside.
 */
object AmneziaKey {
    private const val SCHEME = "vpn://"
    private const val MAX_BYTES = 4_000_000

    /** The settings object of a container, by the container's name without "amnezia-". */
    private val PROTOCOLS = mapOf(
        "awg" to "awg", "awg2" to "awg", "wireguard" to "wireguard",
        "openvpn" to "openvpn", "xray" to "xray", "ssxray" to "ssxray",
    )

    fun looksLikeKey(text: String): Boolean {
        val input = text.trimStart()
        return input.startsWith(SCHEME, ignoreCase = true) || input.startsWith("{") && isAmnezia(runCatching { JSONObject(input) }.getOrNull())
    }

    private fun isAmnezia(json: JSONObject?): Boolean =
        json != null && !json.has("outbounds") &&
            (json.has("containers") || json.has("api_config") || json.has("auth_data") || json.has("api_key"))

    /** The servers of a key, its default one first. Never empty: throws [ParseException] instead. */
    fun parse(text: String): List<ParsedServer> {
        val input = text.trim()
        val content = if (input.startsWith(SCHEME, ignoreCase = true)) decode(input.substring(SCHEME.length)) else input
        val json = if (content.startsWith("{")) runCatching { JSONObject(content) }.getOrNull() else null
        if (!isAmnezia(json)) {
            // The app also packs plain configs this way.
            if (content.startsWith(SCHEME, ignoreCase = true)) throw ParseException("Not an AmneziaVPN key")
            if (json != null && !json.has("outbounds")) throw noConfig(json)
            return LinkParser.parseReport(content).servers.ifEmpty { throw ParseException("The AmneziaVPN key holds no server") }
        }
        return servers(requireNotNull(json))
    }

    private fun servers(json: JSONObject): List<ParsedServer> {
        val list = json.optJSONArray("containers")
        val containers = (0 until (list?.length() ?: 0)).mapNotNull { list?.optJSONObject(it) }
        val default = json.optString("defaultContainer")
        val name = listOf("description", "displayName", "name", "hostName").firstNotNullOfOrNull { json.optString(it).trim().ifEmpty { null } }
        val unsupported = mutableListOf<String>()
        var broken: ParseException? = null
        val found = containers.sortedByDescending { it.optString("container") == default }.mapNotNull { container ->
            val kind = container.optString("container").removePrefix("amnezia-")
            val protocol = PROTOCOLS[kind]
            if (protocol == null) {
                unsupported += kind
                return@mapNotNull null
            }
            val last = container.optJSONObject(protocol)?.opt("last_config")?.toString()?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
            // One protocol TunnelLock cannot use must not cost the others on the same server.
            try {
                server(protocol, last, json)
            } catch (e: ParseException) {
                broken = broken ?: e
                null
            }
        }
        if (found.isEmpty()) {
            broken?.let { throw it }
            if (unsupported.isEmpty() || unsupported.size < containers.size) throw noConfig(json)
            throw AmneziaKeyException(AmneziaKeyException.Reason.PROTOCOL, "Not supported: ${unsupported.joinToString()}")
        }
        return found.map { (profile, source) ->
            val base = name ?: profile.address
            ParsedServer(profile.copy(name = if (found.size > 1) "$base (${profile.protocol.label})" else base), source)
        }
    }

    /** [last] is the client config the Amnezia app made: JSON around the file, or Xray's JSON itself. */
    private fun server(protocol: String, last: String, json: JSONObject): Pair<ServerProfile, String> {
        val wrapper = runCatching { JSONObject(last) }.getOrNull()
        val config = (wrapper?.optString("config")?.takeIf { it.isNotBlank() } ?: last)
            .replace("\$PRIMARY_DNS", json.optString("dns1").ifEmpty { "1.1.1.1" })
            .replace("\$SECONDARY_DNS", json.optString("dns2").ifEmpty { "8.8.8.8" })
            .trim()
        val profile = when (protocol) {
            "awg", "wireguard" -> WireGuardConfig.parse(config)
            "openvpn" -> OpenVpnConfig.parse(config)
            else -> LinkParser.parse(config)
        }
        return profile to config
    }

    private fun noConfig(json: JSONObject): ParseException = when {
        json.has("api_config") || json.has("auth_data") || json.has("api_key") || json.has("api_endpoint") ->
            AmneziaKeyException(AmneziaKeyException.Reason.SUBSCRIPTION, "An Amnezia Free or Premium key works only in the AmneziaVPN app")
        json.optString("password").isNotEmpty() || json.optString("userName").isNotEmpty() ->
            AmneziaKeyException(AmneziaKeyException.Reason.ADMIN, "The key gives access to the server itself, not a connection")
        else -> ParseException("The AmneziaVPN key holds no client config")
    }

    private fun decode(body: String): String {
        val text = body.filterNot { it.isWhitespace() }.trimEnd('=').replace('+', '-').replace('/', '_')
        val bytes = runCatching { Base64.getUrlDecoder().decode(text) }.getOrNull()?.takeIf { it.isNotEmpty() }
            ?: throw ParseException("The AmneziaVPN key is damaged or incomplete")
        // qCompress: the length in four bytes, then a zlib stream.
        val content = if (bytes.size > 6 && bytes[4] == 0x78.toByte()) inflate(bytes) else bytes
        return content.toString(Charsets.UTF_8).trim().removePrefix("\uFEFF")
    }

    private fun inflate(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        try {
            InflaterInputStream(bytes.inputStream(4, bytes.size - 4)).use { input ->
                val buffer = ByteArray(8192)
                while (true) {
                    val n = input.read(buffer)
                    if (n < 0) break
                    out.write(buffer, 0, n)
                    if (out.size() > MAX_BYTES) throw ParseException("The AmneziaVPN key is too large")
                }
            }
        } catch (e: java.io.IOException) {
            throw ParseException("The AmneziaVPN key is damaged or incomplete")
        }
        return out.toByteArray()
    }
}

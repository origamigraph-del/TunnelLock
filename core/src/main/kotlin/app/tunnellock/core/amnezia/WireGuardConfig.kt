package app.tunnellock.core.amnezia

import app.tunnellock.core.model.Protocol
import app.tunnellock.core.model.ServerProfile
import app.tunnellock.core.parser.ParseException
import java.util.Base64

/**
 * Reads WireGuard .conf files, with or without the AmneziaWG settings that disguise the
 * connection (Jc, S1, H1, I1..., up to version 3.1), and turns them into the input of the
 * AmneziaWG process (native/awg).
 */
object WireGuardConfig {
    private const val DEFAULT_PORT = 51820

    /** What AmneziaVPN uses on Android; smaller than WireGuard's 1420 to leave room for the padding. */
    private const val DEFAULT_MTU = 1280
    private val DEFAULT_DNS = listOf("1.1.1.1", "8.8.8.8")

    private val WHOLE_NUMBERS = listOf("Jc", "Jmin", "Jmax", "S1", "S2", "S3", "S4")

    /** A number or a range such as "100-200", with the name the process knows them by. */
    private val RANGES = mapOf(
        "H1" to "h1", "H2" to "h2", "H3" to "h3", "H4" to "h4",
        "ContentPaddingAddition" to "content_padding_addition",
        "RekeyAfterTime" to "rekey_after_time",
        "RekeyTimeout" to "rekey_timeout",
        "RejectAfterTime" to "reject_after_time",
        "KeepaliveTimeout" to "keepalive_timeout",
        "MaxHandshakeAttempts" to "max_handshake_attempts",
    )
    private val PACKETS = listOf("I1", "I2", "I3", "I4", "I5")
    private val SWITCHES = mapOf("RandomTrailers" to "random_trailers", "DisableCookies" to "disable_cookies")

    private val NUMBER = Regex("""\d{1,10}""")
    private val RANGE = Regex("""\d{1,10}(-\d{1,10})?""")
    private val IPV4 = Regex("""\d{1,3}(\.\d{1,3}){3}""")
    private val IPV6 = Regex("""[0-9a-fA-F:]*:[0-9a-fA-F:]*:[0-9a-fA-F:.]*""")

    /** One [Interface] or [Peer]; the names of the settings are in lower case. */
    private class Section(val name: String, val values: MutableMap<String, String> = linkedMapOf()) {
        operator fun get(key: String): String? = values[key.lowercase()]?.takeIf { it.isNotEmpty() }

        fun list(key: String): List<String> = this[key].orEmpty().split(',').map { it.trim() }.filter { it.isNotEmpty() }
    }

    fun looksLikeConf(text: String): Boolean {
        val lines = text.removePrefix("\uFEFF").lineSequence().map { it.trim().lowercase() }.toSet()
        return "[interface]" in lines && "[peer]" in lines
    }

    /** Parses a .conf file. Throws [ParseException] with the reason when it cannot work. */
    fun parse(text: String, name: String? = null): ServerProfile {
        val source = text.trim().removePrefix("\uFEFF")
        val (host, port) = endpoint(peer(sections(source)))
        val profile = ServerProfile(
            name = name?.takeIf { it.isNotBlank() } ?: host,
            protocol = Protocol.AMNEZIAWG,
            address = host,
            port = port,
            rawConfig = source,
        )
        // Finds everything else that is wrong with it now, not when connecting.
        runtimeConfig(profile, "127.0.0.1:0", "check", "check")
        return profile
    }

    /** The input of the AmneziaWG process (see native/awg/main.go): it holds the keys, so it is never written to a file. */
    fun runtimeConfig(profile: ServerProfile, listen: String, user: String, password: String): String {
        val sections = sections(requireNotNull(profile.rawConfig) { "AmneziaWG profile without a config" })
        val own = sections.firstOrNull { it.name == "interface" } ?: throw ParseException("The config has no [Interface]")
        val peer = peer(sections)
        val out = StringBuilder()
        fun line(key: String, value: Any) {
            out.append(key).append('=').append(value).append('\n')
        }
        line("listen", listen)
        line("user", user)
        line("password", password)
        val addresses = own.list("Address").map { it.substringBefore('/') }.filter(::isIp)
        if (addresses.isEmpty()) throw ParseException("The config has no Address")
        addresses.forEach { line("address", it) }
        // A name here is a search domain, not a resolver.
        own.list("DNS").filter(::isIp).ifEmpty { DEFAULT_DNS }.forEach { line("dns", it) }
        val mtu = own["MTU"]?.let { it.toIntOrNull()?.takeIf { n -> n in 576..9000 } ?: throw ParseException("Bad MTU: $it") }
        line("mtu", mtu ?: DEFAULT_MTU)
        val (host, port) = endpoint(peer)
        line("endpoint", if (host.contains(':')) "[$host]:$port" else "$host:$port")

        line("device", "private_key=" + key(own, "PrivateKey"))
        for (setting in WHOLE_NUMBERS) own[setting]?.let { line("device", setting.lowercase() + "=" + checked(setting, it, NUMBER)) }
        for ((setting, uapi) in RANGES) own[setting]?.let { line("device", uapi + "=" + checked(setting, it.replace(" ", ""), RANGE)) }
        for (setting in PACKETS) own[setting]?.let { line("device", setting.lowercase() + "=" + it) }
        for ((setting, uapi) in SWITCHES) own[setting]?.let { line("device", uapi + "=" + if (isOn(it)) "1" else "0") }
        own["HeaderProtectionKey"]?.let { line("device", "header_protection_key=" + key(own, "HeaderProtectionKey")) }

        line("peer", "public_key=" + key(peer, "PublicKey"))
        peer["PresharedKey"]?.let { line("peer", "preshared_key=" + key(peer, "PresharedKey")) }
        peer["PersistentKeepalive"]?.replace(" ", "")?.takeIf { it != "0" && !it.equals("off", ignoreCase = true) }
            ?.let { line("peer", "persistent_keepalive_interval=" + checked("PersistentKeepalive", it, RANGE)) }
        out.append("start\n")
        return out.toString()
    }

    private fun sections(text: String): List<Section> {
        val result = mutableListOf<Section>()
        for (raw in text.lineSequence()) {
            val line = raw.substringBefore('#').trim()
            if (line.isEmpty() || line.startsWith(";")) continue
            if (line.startsWith("[") && line.endsWith("]")) {
                result += Section(line.removeSurrounding("[", "]").trim().lowercase())
                continue
            }
            val key = line.substringBefore('=').trim().lowercase()
            val value = line.substringAfter('=', "").trim()
            val values = result.lastOrNull()?.values ?: continue
            // Address, DNS and AllowedIPs may be given on several lines.
            values[key] = values[key]?.takeIf { it.isNotEmpty() && key in setOf("address", "dns", "allowedips") }?.let { "$it, $value" } ?: value
        }
        return result
    }

    /** The server everything goes to: the one meant for all addresses, else the first. */
    private fun peer(sections: List<Section>): Section {
        val peers = sections.filter { it.name == "peer" }
        return peers.firstOrNull { p -> p.list("AllowedIPs").any { it.endsWith("/0") } }
            ?: peers.firstOrNull()
            ?: throw ParseException("The config has no [Peer]")
    }

    private fun endpoint(peer: Section): Pair<String, Int> {
        val value = peer["Endpoint"] ?: throw ParseException("The config has no Endpoint")
        val portText = value.substringAfterLast(':', "").takeIf { !value.endsWith("]") }.orEmpty()
        val host = (if (portText.isEmpty()) value else value.substringBeforeLast(':')).removePrefix("[").removeSuffix("]").trim()
        val port = if (portText.isEmpty()) DEFAULT_PORT else portText.toIntOrNull()?.takeIf { it in 1..65535 }
        if (host.isEmpty() || host.any { it.isWhitespace() } || port == null) throw ParseException("Bad Endpoint: $value")
        return host to port
    }

    private fun isIp(value: String) = IPV4.matches(value) || IPV6.matches(value)

    private fun isOn(value: String) = value.trim().lowercase() in setOf("on", "1", "true", "t", "yes")

    private fun checked(setting: String, value: String, form: Regex): String =
        if (form.matches(value)) value else throw ParseException("Bad $setting: $value")

    /** A 32-byte key: Base64 in the file, hex for the process. The value itself is never put into a message. */
    private fun key(section: Section, setting: String): String {
        val value = section[setting] ?: throw ParseException("The config has no $setting")
        val bytes = runCatching { Base64.getDecoder().decode(value) }.getOrNull()
        if (bytes == null || bytes.size != 32) throw ParseException("$setting is not a valid key")
        return bytes.joinToString("") { "%02x".format(java.util.Locale.US, it) }
    }
}

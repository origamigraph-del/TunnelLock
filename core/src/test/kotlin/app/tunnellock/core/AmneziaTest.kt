package app.tunnellock.core

import app.tunnellock.core.amnezia.AmneziaKey
import app.tunnellock.core.amnezia.AmneziaKeyException
import app.tunnellock.core.amnezia.AmneziaQr
import app.tunnellock.core.amnezia.WireGuardConfig
import app.tunnellock.core.model.Protocol
import app.tunnellock.core.parser.LinkParser
import app.tunnellock.core.parser.ParseException
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.util.Base64
import java.util.zip.DeflaterOutputStream

class AmneziaTest {
    private fun key(byte: Int) = Base64.getEncoder().encodeToString(ByteArray(32) { byte.toByte() })
    private fun hex(byte: Int) = "%02x".format(byte).repeat(32)

    private val awg3 = """
        [Interface]
        Address = 10.8.1.2/32
        DNS = ${'$'}PRIMARY_DNS, ${'$'}SECONDARY_DNS
        PrivateKey = ${key(0xa1)}
        Jc = 4
        Jmin = 10
        Jmax = 50
        S1 = 86
        S2 = 57
        S3 = 11
        S4 = 0
        H1 = 100-200
        H2 = 300-400
        H3 = 500-600
        H4 = 1646644382
        I1 = <r 2><b 0x8580000100010000>
        I2 =
        HeaderProtectionKey = ${key(0xb2)}
        ContentPaddingAddition = 10-100
        RekeyAfterTime = 100-120
        RandomTrailers = on
        DisableCookies = off

        [Peer]
        PublicKey = ${key(0xc3)}
        PresharedKey = ${key(0xd4)}
        AllowedIPs = 0.0.0.0/0, ::/0
        Endpoint = 203.0.113.7:55424
        PersistentKeepalive = 25-35
    """.trimIndent()

    private val wireguard = """
        # Home
        [Interface]
        PrivateKey=${key(1)}
        Address=10.0.0.2/24
        Address=fd00::2/64
        MTU=1380

        [Peer]
        PublicKey=${key(2)}
        Endpoint=[2001:db8::1]:51820
        AllowedIPs=0.0.0.0/0
    """.trimIndent()

    /** The key as the Amnezia app writes it: qCompress, then Base64 without padding. */
    private fun vpnKey(json: String): String {
        val plain = json.toByteArray()
        val out = ByteArrayOutputStream()
        out.write(ByteBuffer.allocate(4).putInt(plain.size).array())
        DeflaterOutputStream(out).use { it.write(plain) }
        return "vpn://" + Base64.getUrlEncoder().withoutPadding().encodeToString(out.toByteArray())
    }

    private fun container(name: String, protocol: String, last: String) = JSONObject()
        .put("container", name)
        .put(protocol, JSONObject().put("last_config", last).put("port", "55424"))

    private fun server(vararg containers: JSONObject, default: String = "amnezia-awg") = JSONObject()
        .put("description", "My server")
        .put("hostName", "203.0.113.7")
        .put("dns1", "9.9.9.9")
        .put("dns2", "1.0.0.1")
        .put("defaultContainer", default)
        .put("containers", JSONArray(containers.toList()))

    private fun awgContainer() = container("amnezia-awg2", "awg", JSONObject().put("config", awg3).put("hostName", "203.0.113.7").toString())

    private fun input(text: String) = WireGuardConfig.runtimeConfig(LinkParser.parse(text), "127.0.0.1:0", "u", "p").lines()

    @Test
    fun amneziaKeyBecomesItsConfig() {
        val report = LinkParser.parseReport(vpnKey(server(awgContainer()).toString()))
        val parsed = report.servers.single()
        assertEquals(Protocol.AMNEZIAWG, parsed.profile.protocol)
        assertEquals("My server", parsed.profile.name)
        assertEquals("203.0.113.7:55424", parsed.profile.displayAddress)
        assertTrue(parsed.source.contains("DNS = 9.9.9.9, 1.0.0.1"))
        // What is stored is enough to connect.
        assertEquals(parsed.profile.rawConfig, LinkParser.parse(parsed.source).rawConfig)
    }

    @Test
    fun keySurvivesLineBreaksAndUncompressedForm() {
        val json = server(awgContainer()).toString()
        assertEquals(1, LinkParser.parseReport(vpnKey(json).chunked(60).joinToString("\n")).servers.size)
        val plain = "vpn://" + Base64.getEncoder().encodeToString(json.toByteArray())
        assertEquals(1, LinkParser.parseReport(plain).servers.size)
        assertEquals(1, LinkParser.parseReport(json).servers.size)
        assertEquals(1, LinkParser.parseReport("vpn://" + Base64.getEncoder().encodeToString(wireguard.toByteArray())).servers.size)
    }

    @Test
    fun keyAsSeriesOfQrCodes() {
        val data = Base64.getUrlDecoder().decode(vpnKey(server(awgContainer()).toString()).removePrefix("vpn://"))
        val pieces = data.toList().chunked(200).map { it.toByteArray() }
        val codes = pieces.mapIndexed { i, piece ->
            val bytes = ByteBuffer.allocate(8 + piece.size).putShort(1984).put(pieces.size.toByte()).put(i.toByte()).putInt(piece.size).put(piece)
            Base64.getUrlEncoder().withoutPadding().encodeToString(bytes.array())
        }
        val qr = AmneziaQr()
        assertEquals(AmneziaQr.Result.NotPart, qr.add("vless://x@y:1"))
        assertEquals(AmneziaQr.Result.NotPart, qr.add(codes[0].dropLast(8)))
        // In any order, and the same one twice.
        val results = (listOf(codes.last()) + codes.dropLast(1).flatMap { listOf(it, it) }).map(qr::add)
        assertEquals(AmneziaQr.Result.Incomplete(1, codes.size), results.first())
        val complete = results.filterIsInstance<AmneziaQr.Result.Complete>().single()
        assertEquals("My server", LinkParser.parse(complete.key).name)
    }

    @Test
    fun keyAmongOtherLinks() {
        val report = LinkParser.parseReport("trojan://p@example.com:443#a\n${vpnKey(server(awgContainer()).toString())}\nvpn://broken")
        assertEquals(listOf(Protocol.TROJAN, Protocol.AMNEZIAWG), report.servers.map { it.profile.protocol })
        assertEquals(mapOf("vpn" to 1), report.skipped)
    }

    @Test
    fun everyProtocolOfAServer() {
        val ovpn = "client\ndev tun\nproto udp\nremote 203.0.113.7 1194\n<ca>\nx\n</ca>"
        val xray = """{"outbounds":[{"protocol":"vless","settings":{"vnext":[{"address":"203.0.113.7","port":443,"users":[{"id":"x"}]}]}}]}"""
        val json = server(
            container("amnezia-openvpn", "openvpn", JSONObject().put("config", ovpn).toString()),
            container("amnezia-xray", "xray", xray),
            container("amnezia-ipsec", "ikev2", "{}"),
            // Broken: must not cost the others.
            container("amnezia-wireguard", "wireguard", JSONObject().put("config", "[Interface]\n[Peer]").toString()),
            awgContainer(),
            default = "amnezia-awg2",
        )
        val servers = LinkParser.parseReport(vpnKey(json.toString())).servers
        assertEquals(listOf(Protocol.AMNEZIAWG, Protocol.OPENVPN, Protocol.CUSTOM), servers.map { it.profile.protocol })
        assertEquals("My server (AmneziaWG)", servers.first().profile.name)
        servers.forEach { assertEquals(it.profile.protocol, LinkParser.parse(it.source).protocol) }
    }

    @Test
    fun unusableKeysSayWhy() {
        fun reason(json: JSONObject) =
            assertThrows(AmneziaKeyException::class.java) { LinkParser.parse(vpnKey(json.toString())) }.reason
        assertEquals(
            AmneziaKeyException.Reason.SUBSCRIPTION,
            reason(JSONObject().put("config_version", 2).put("api_config", JSONObject()).put("auth_data", JSONObject().put("api_key", "k"))),
        )
        assertEquals(
            AmneziaKeyException.Reason.ADMIN,
            reason(server(JSONObject().put("container", "amnezia-awg").put("awg", JSONObject())).put("userName", "root").put("password", "x")),
        )
        assertEquals(AmneziaKeyException.Reason.PROTOCOL, reason(server(container("amnezia-openvpn-cloak", "cloak", "{}"))))
        for (bad in listOf("vpn://", "vpn://%%%", "vpn://AAAA", vpnKey(server(awgContainer()).toString()).dropLast(40))) {
            assertThrows(bad, ParseException::class.java) { LinkParser.parse(bad) }
        }
    }

    @Test
    fun awgSettingsReachTheProcess() {
        val lines = input(awg3.replace("\$PRIMARY_DNS", "9.9.9.9").replace("\$SECONDARY_DNS", "example.lan"))
        assertEquals("start", lines[lines.size - 2])
        assertEquals("peer=public_key=" + hex(0xc3), lines.first { it.startsWith("peer=") })
        for (
        line in listOf(
            "address=10.8.1.2", "dns=9.9.9.9", "mtu=1280", "endpoint=203.0.113.7:55424",
            "device=private_key=" + hex(0xa1), "device=jc=4", "device=s4=0", "device=h1=100-200", "device=h4=1646644382",
            "device=i1=<r 2><b 0x8580000100010000>", "device=header_protection_key=" + hex(0xb2),
            "device=content_padding_addition=10-100", "device=rekey_after_time=100-120", "device=random_trailers=1", "device=disable_cookies=0",
            "peer=preshared_key=" + hex(0xd4), "peer=persistent_keepalive_interval=25-35",
        )
        ) assertTrue(line, line in lines)
        assertFalse(lines.any { it.startsWith("device=i2") || it.contains("example.lan") })
    }

    @Test
    fun plainWireGuard() {
        val profile = LinkParser.parseReport(wireguard).servers.single().profile
        assertEquals("[2001:db8::1]:51820", profile.displayAddress)
        val lines = input(wireguard)
        assertTrue(lines.containsAll(listOf("address=10.0.0.2", "address=fd00::2", "mtu=1380", "dns=1.1.1.1", "endpoint=[2001:db8::1]:51820")))
        assertEquals(1, lines.count { it.startsWith("device=") })
        assertFalse(lines.any { it.contains("keepalive") })
    }

    @Test
    fun brokenConfsAreRefusedWithoutShowingKeys() {
        val secret = "c2VjcmV0"
        val broken = mapOf(
            wireguard.replace(key(1), secret) to "PrivateKey",
            wireguard.replace(Regex("Endpoint=.*"), "") to "Endpoint",
            wireguard.replace(Regex("Address=.*"), "") to "Address",
            wireguard.replace("MTU=1380", "MTU=big") to "MTU",
            wireguard.replace("MTU=1380", "Jc=4\nH1=1;2") to "H1",
        )
        for ((conf, expected) in broken) {
            val message = assertThrows(ParseException::class.java) { LinkParser.parse(conf) }.message.orEmpty()
            assertTrue(message, message.contains(expected))
            assertFalse(message, message.contains(secret))
        }
    }

    @Test
    fun otherInputIsNotTakenForAmnezia() {
        assertFalse(AmneziaKey.looksLikeKey("""{"outbounds":[]}"""))
        assertFalse(AmneziaKey.looksLikeKey("vless://x@y:1"))
        assertFalse(WireGuardConfig.looksLikeConf("client\ndev tun\nremote a 1"))
        assertFalse(Protocol.AMNEZIAWG.isXray)
    }
}

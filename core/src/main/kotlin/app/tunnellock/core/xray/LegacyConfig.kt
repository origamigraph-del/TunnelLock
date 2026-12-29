package app.tunnellock.core.xray

import org.json.JSONArray
import org.json.JSONObject

/**
 * Rewrites outbound settings that newer Xray cores no longer accept, so JSON configs
 * written for older ones (most panels and subscriptions still send them) keep working:
 *
 * - the nested server lists, "vnext" and "servers", are an error since v26.12.22: the
 *   address, port and user now sit directly in "settings";
 * - "mux" next to "settings" is ignored since v26.12.22: VLESS and VMess have
 *   "settings.multiplex" instead (the other protocols have no multiplexing any more).
 */
internal object LegacyConfig {
    private const val DEFAULT_MUX_CONCURRENCY = 8

    fun modernize(root: JSONObject) {
        val outbounds = root.optJSONArray("outbounds") ?: return
        for (i in 0 until outbounds.length()) outbounds.optJSONObject(i)?.let { modernizeOutbound(it) }
    }

    private fun modernizeOutbound(outbound: JSONObject) {
        val protocol = outbound.optString("protocol").lowercase()
        val nested = when (protocol) {
            "vless", "vmess" -> "vnext"
            "trojan", "shadowsocks", "socks", "http" -> "servers"
            else -> return
        }
        val settings = outbound.optJSONObject("settings") ?: return
        flatten(settings, nested)
        if (protocol == "vless" || protocol == "vmess") migrateMux(outbound, settings)
    }

    /**
     * Only a list with exactly one server (and at most one user) ever worked. Any other
     * list is left alone, so the core refuses it with its own message instead of
     * TunnelLock picking a server.
     */
    private fun flatten(settings: JSONObject, nested: String) {
        // Older cores ignored the list when the flat form was there too.
        if (settings.has("address")) {
            settings.remove(nested)
            return
        }
        val server = settings.optJSONArray(nested)?.single() ?: return
        if (!server.has("address")) return
        val users = server.optJSONArray("users")
        val user = if (users == null || users.length() == 0) null else users.single() ?: return
        settings.remove(nested)
        server.keys().forEach { key -> if (key != "users") settings.put(key, server.get(key)) }
        user?.keys()?.forEach { key -> settings.put(key, user.get(key)) }
    }

    private fun JSONArray.single(): JSONObject? = if (length() == 1) optJSONObject(0) else null

    private fun migrateMux(outbound: JSONObject, settings: JSONObject) {
        val mux = outbound.optJSONObject("mux") ?: return
        outbound.remove("mux")
        if (!mux.optBoolean("enabled") || settings.has("multiplex")) return
        // 0 meant the default and a negative number "off"; now 0 is "off".
        val connections = mux.optInt("concurrency").let { if (it == 0) DEFAULT_MUX_CONCURRENCY else maxOf(it, 0) }
        val udp = maxOf(mux.optInt("xudpConcurrency"), 0)
        if (connections == 0 && udp == 0) return
        settings.put(
            "multiplex",
            JSONObject()
                .put("maxInnerConns", connections)
                .put("xudpMaxInnerConns", udp)
                .putOpt("xudpProxyUDP443", mux.optString("xudpProxyUDP443").takeIf { it.isNotEmpty() }),
        )
    }
}

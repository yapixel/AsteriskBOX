// Copyright 2026, Hurge contributors
// SPDX-License-Identifier: GPL-3.0

package engine.honk.config

import data.OutboundEntity
import kotlin.io.encoding.Base64
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.put
import utils.booleanOrFalse
import utils.encodeBase64
import utils.intOrZero
import utils.objectValue
import utils.stringListValue
import utils.stringOrEmpty

internal sealed class ShareLinkEncodeResult {
    data class Supported(
        val uri: String,
        val warnings: List<String> = emptyList(),
    ) : ShareLinkEncodeResult()
    data class UnsupportedProtocol(val protocol: String, val reason: String) : ShareLinkEncodeResult()
    data class InvalidConfig(val protocol: String, val reason: String) : ShareLinkEncodeResult()
}

/**
 * Encodes AsteriskBOX sing-box outbound JSON objects into honk-compatible share links for `node {}`.
 *
 * Error and warning messages never echo credentials, UUIDs, passwords, or raw JSON payloads.
 */
internal object HonkShareLinkEncoder {
    private val compactJson = Json {
        encodeDefaults = false
        ignoreUnknownKeys = true
        isLenient = true
    }

    private const val HEX_DIGITS = "0123456789ABCDEF"
    private val supportedVlessPacketEncodings = setOf("auto", "none", "xudp", "uot-v2")

    fun encode(outbound: OutboundEntity, displayTag: String = outbound.remarks): ShareLinkEncodeResult {
        val rawType = outbound.type.trim().lowercase()
        val root = runCatching {
            compactJson.parseToJsonElement(outbound.json) as? JsonObject
        }.getOrNull() ?: return ShareLinkEncodeResult.InvalidConfig(
            protocol = rawType.ifEmpty { "unknown" },
            reason = "Outbound JSON payload is malformed or not a JSON object",
        )

        val protocol = root.stringOrEmpty("type").trim().lowercase().ifEmpty { rawType }
        if (protocol.isEmpty()) {
            return ShareLinkEncodeResult.InvalidConfig("unknown", "Outbound type is missing")
        }

        val cleanRemarks = HonkDaeQuoting.stripControlChars(displayTag).trim()
        return when (protocol) {
            "vless" -> encodeVless(root, cleanRemarks)
            "vmess" -> encodeVmess(root, cleanRemarks)
            "trojan" -> encodeTrojan(root, cleanRemarks)
            "shadowsocks", "ss" -> encodeShadowsocks(root, cleanRemarks)
            "hysteria2", "hy2" -> encodeHysteria2(root, cleanRemarks)
            "tuic" -> encodeTuic(root, cleanRemarks)
            "anytls" -> encodeAnyTls(root, cleanRemarks)
            "socks", "socks5" -> encodeSocks5(root, cleanRemarks)
            "juicity" -> encodeJuicity(root, cleanRemarks)
            else -> ShareLinkEncodeResult.UnsupportedProtocol(
                protocol = protocol,
                reason = "Protocol '$protocol' is not supported by honk node share links",
            )
        }
    }

    private fun encodeVless(obj: JsonObject, remarks: String): ShareLinkEncodeResult {
        val endpoint = readEndpoint(obj) ?: return invalid("vless", "Missing or invalid server/server_port")
        val uuid = obj.stringOrEmpty("uuid").trim()
        if (uuid.isEmpty()) return invalid("vless", "Missing VLESS uuid")

        val params = mutableListOf<Pair<String, String>>()
        val warnings = mutableListOf<String>()
        params += "encryption" to obj.stringOrEmpty("encryption").trim().ifEmpty { "none" }
        obj.stringOrEmpty("flow").trim().takeIf(String::isNotEmpty)?.let { params += "flow" to it }
        obj.stringOrEmpty("packet_encoding").trim().takeIf(String::isNotEmpty)?.let { rawEncoding ->
            val normalized = rawEncoding.lowercase()
            if (normalized in supportedVlessPacketEncodings) {
                params += "packetEncoding" to normalized
            } else {
                warnings += "Unsupported VLESS packet_encoding '$rawEncoding' was omitted"
            }
        }
        appendStreamTransportParams(obj.objectValue("transport"), params)
        appendTlsParams(obj.objectValue("tls"), params, defaultTls = false, emitSecurityNone = true)

        return ShareLinkEncodeResult.Supported(
            uri = buildUri(
                scheme = "vless",
                userInfo = encodeComponent(uuid),
                host = endpoint.first,
                port = endpoint.second,
                params = params,
                fragment = remarks,
            ),
            warnings = warnings,
        )
    }

    private fun encodeVmess(obj: JsonObject, remarks: String): ShareLinkEncodeResult {
        val endpoint = readEndpoint(obj) ?: return invalid("vmess", "Missing or invalid server/server_port")
        val uuid = obj.stringOrEmpty("uuid").trim()
        if (uuid.isEmpty()) return invalid("vmess", "Missing VMess uuid")

        val transport = obj.objectValue("transport")
        val transportType = transport?.stringOrEmpty("type")?.trim()?.lowercase().orEmpty()
        val net = when (transportType) {
            "", "tcp", "raw" -> "tcp"
            "ws" -> "ws"
            "grpc" -> "grpc"
            "xhttp", "splithttp" -> "xhttp"
            "httpupgrade" -> "httpupgrade"
            else -> "tcp"
        }
        val host = when (net) {
            "ws" -> readWsHost(transport)
            "xhttp", "httpupgrade" -> transport?.stringOrEmpty("host")?.trim().orEmpty()
            else -> ""
        }
        val path = when (net) {
            "ws", "xhttp", "httpupgrade" -> transport?.stringOrEmpty("path")?.trim().orEmpty()
            "grpc" -> transport?.stringOrEmpty("service_name")?.trim().orEmpty()
            else -> ""
        }
        val tls = obj.objectValue("tls")
        val tlsEnabled = tls?.booleanOrFalse("enabled") == true
        val sni = tls?.stringOrEmpty("server_name")?.trim().orEmpty()
        val uotEnabled = readUdpOverTcpEnabled(obj)

        // Per honk/doc/en/reference/nodes.md: v2rayN Base64 JSON must NOT have ?query or #fragment.
        val payload = buildJsonObject {
            put("v", "2")
            put("ps", remarks.ifEmpty { "vmess-${endpoint.first}" })
            put("add", endpoint.first)
            put("port", endpoint.second)
            put("id", uuid)
            put("aid", 0)
            put("scy", obj.stringOrEmpty("security").trim().ifEmpty { "auto" })
            put("net", net)
            put("type", "none")
            if (host.isNotEmpty()) put("host", host)
            if (path.isNotEmpty()) put("path", path)
            put("tls", if (tlsEnabled) "tls" else "")
            if (tlsEnabled && sni.isNotEmpty()) put("sni", sni)
            if (uotEnabled) put("udp_over_tcp", true)
        }
        val encoded = compactJson.encodeToString(JsonElement.serializer(), payload).encodeBase64()
        return ShareLinkEncodeResult.Supported("vmess://$encoded")
    }

    private fun encodeTrojan(obj: JsonObject, remarks: String): ShareLinkEncodeResult {
        val endpoint = readEndpoint(obj) ?: return invalid("trojan", "Missing or invalid server/server_port")
        val password = obj.stringOrEmpty("password")
        if (password.isEmpty()) return invalid("trojan", "Missing Trojan password")

        val params = mutableListOf<Pair<String, String>>()
        appendStreamTransportParams(obj.objectValue("transport"), params)
        appendTlsParams(obj.objectValue("tls"), params, defaultTls = true, emitSecurityNone = false)

        return ShareLinkEncodeResult.Supported(
            buildUri(
                scheme = "trojan",
                userInfo = encodeComponent(password),
                host = endpoint.first,
                port = endpoint.second,
                params = params,
                fragment = remarks,
            ),
        )
    }

    private fun encodeShadowsocks(obj: JsonObject, remarks: String): ShareLinkEncodeResult {
        val endpoint = readEndpoint(obj) ?: return invalid("shadowsocks", "Missing or invalid server/server_port")
        val method = obj.stringOrEmpty("method").trim()
        val password = obj.stringOrEmpty("password")
        if (method.isEmpty() || password.isEmpty()) {
            return invalid("shadowsocks", "Missing Shadowsocks method or password")
        }

        val userInfo = if (method.startsWith("2022-", ignoreCase = true)) {
            "${encodeComponent(method)}:${encodeComponent(password)}"
        } else {
            Base64.UrlSafe.encode("$method:$password".encodeToByteArray()).trimEnd('=')
        }

        val params = mutableListOf<Pair<String, String>>()
        val plugin = obj.stringOrEmpty("plugin").trim()
        if (plugin.isNotEmpty()) {
            val pluginOpts = obj.stringOrEmpty("plugin_opts").trim()
            val value = if (pluginOpts.isEmpty()) plugin else "$plugin;$pluginOpts"
            params += "plugin" to value
        }
        if (readUdpOverTcpEnabled(obj)) {
            params += "uot" to "1"
        }

        return ShareLinkEncodeResult.Supported(
            buildUri(
                scheme = "ss",
                userInfo = userInfo,
                host = endpoint.first,
                port = endpoint.second,
                params = params,
                fragment = remarks,
            ),
        )
    }

    private fun encodeHysteria2(obj: JsonObject, remarks: String): ShareLinkEncodeResult {
        val host = obj.stringOrEmpty("server").trim().removeSurrounding("[", "]")
        if (host.isEmpty()) return invalid("hysteria2", "Missing Hysteria2 server")
        val password = obj.stringOrEmpty("password")
        if (password.isEmpty()) return invalid("hysteria2", "Missing Hysteria2 password")

        val serverPorts = obj.stringListValue("server_ports")
            .map { it.trim().replace(':', '-') }
            .filter(String::isNotEmpty)
        val declaredPort = obj.intOrZero("server_port")
        val effectivePort = when {
            declaredPort in 1..65535 -> declaredPort
            serverPorts.isNotEmpty() -> serverPorts.first().substringBefore('-').toIntOrNull()
                ?.takeIf { it in 1..65535 }
                ?: return invalid("hysteria2", "Invalid Hysteria2 server_ports")
            else -> return invalid("hysteria2", "Missing or invalid Hysteria2 server_port")
        }

        val params = mutableListOf<Pair<String, String>>()
        if (serverPorts.isNotEmpty()) {
            params += "mport" to serverPorts.joinToString(",")
        }
        val hopInterval = obj.stringOrEmpty("hop_interval").trim()
        if (hopInterval.isNotEmpty()) {
            HonkDaeQuoting.parseDurationSeconds(hopInterval)?.takeIf { it > 0 }?.let { secs ->
                params += "mhop" to secs.toString()
            }
        }
        obj.objectValue("obfs")?.let { obfs ->
            val obfsType = obfs.stringOrEmpty("type").trim().lowercase()
            val obfsPassword = obfs.stringOrEmpty("password")
            if (obfsType == "salamander" && obfsPassword.isNotEmpty()) {
                params += "obfs" to "salamander"
                params += "obfs-password" to obfsPassword
            }
        }
        obj.objectValue("tls")?.let { tls ->
            tls.stringOrEmpty("server_name").trim().takeIf(String::isNotEmpty)?.let { params += "sni" to it }
            if (tls.booleanOrFalse("insecure")) params += "insecure" to "1"
        }
        obj.stringOrEmpty("pin_sha256").trim().takeIf(String::isNotEmpty)?.let {
            params += "pinSHA256" to it
        }

        return ShareLinkEncodeResult.Supported(
            buildUri(
                scheme = "hysteria2",
                userInfo = encodeComponent(password),
                host = host,
                port = effectivePort,
                params = params,
                fragment = remarks,
            ),
        )
    }

    private fun encodeTuic(obj: JsonObject, remarks: String): ShareLinkEncodeResult {
        val endpoint = readEndpoint(obj) ?: return invalid("tuic", "Missing or invalid server/server_port")
        val uuid = obj.stringOrEmpty("uuid").trim()
        val password = obj.stringOrEmpty("password")
        if (uuid.isEmpty() || password.isEmpty()) {
            return invalid("tuic", "Missing TUIC uuid or password")
        }

        val params = mutableListOf<Pair<String, String>>()
        obj.stringOrEmpty("congestion_control").trim().takeIf(String::isNotEmpty)?.let {
            params += "congestion_control" to it
        }
        obj.stringOrEmpty("udp_relay_mode").trim().takeIf(String::isNotEmpty)?.let {
            params += "udp_relay_mode" to it
        }
        if (obj.booleanOrFalse("zero_rtt_handshake")) {
            params += "zero_rtt" to "1"
        }
        obj.objectValue("tls")?.let { tls ->
            tls.stringOrEmpty("server_name").trim().takeIf(String::isNotEmpty)?.let { params += "sni" to it }
            if (tls.booleanOrFalse("insecure")) params += "allow_insecure" to "1"
            val alpn = tls.stringListValue("alpn")
            if (alpn.isNotEmpty()) params += "alpn" to alpn.joinToString(",")
        }

        return ShareLinkEncodeResult.Supported(
            buildUri(
                scheme = "tuic",
                userInfo = "${encodeComponent(uuid)}:${encodeComponent(password)}",
                host = endpoint.first,
                port = endpoint.second,
                params = params,
                fragment = remarks,
            ),
        )
    }

    private fun encodeAnyTls(obj: JsonObject, remarks: String): ShareLinkEncodeResult {
        val endpoint = readEndpoint(obj) ?: return invalid("anytls", "Missing or invalid server/server_port")
        val password = obj.stringOrEmpty("password")
        if (password.isEmpty()) return invalid("anytls", "Missing AnyTLS password")

        val params = mutableListOf<Pair<String, String>>()
        obj.objectValue("tls")?.let { tls ->
            tls.stringOrEmpty("server_name").trim().takeIf(String::isNotEmpty)?.let { params += "sni" to it }
            if (tls.booleanOrFalse("insecure")) params += "insecure" to "1"
        }
        obj.intOrZero("min_idle_session").takeIf { it > 0 }?.let {
            params += "min_idle_session" to it.toString()
        }
        HonkDaeQuoting.parseDurationSeconds(obj.stringOrEmpty("idle_session_check_interval"))
            ?.takeIf { it > 0 }
            ?.let { params += "idle_session_check_interval" to it.toString() }
        HonkDaeQuoting.parseDurationSeconds(obj.stringOrEmpty("idle_session_timeout"))
            ?.takeIf { it > 0 }
            ?.let { params += "idle_session_timeout" to it.toString() }

        return ShareLinkEncodeResult.Supported(
            buildUri(
                scheme = "anytls",
                userInfo = encodeComponent(password),
                host = endpoint.first,
                port = endpoint.second,
                params = params,
                fragment = remarks,
            ),
        )
    }

    private fun encodeSocks5(obj: JsonObject, remarks: String): ShareLinkEncodeResult {
        val version = obj.stringOrEmpty("version").trim().lowercase()
        if (version.isNotEmpty() && version != "5") {
            return ShareLinkEncodeResult.UnsupportedProtocol(
                protocol = "socks$version",
                reason = "Only SOCKS5 is supported by honk node share links",
            )
        }
        val endpoint = readEndpoint(obj) ?: return invalid("socks5", "Missing or invalid server/server_port")
        val username = obj.stringOrEmpty("username")
        val password = obj.stringOrEmpty("password")
        val userInfo = when {
            username.isEmpty() && password.isEmpty() -> null
            password.isEmpty() -> encodeComponent(username)
            else -> "${encodeComponent(username)}:${encodeComponent(password)}"
        }
        val params = mutableListOf<Pair<String, String>>()
        if (readUdpOverTcpEnabled(obj)) {
            params += "uot" to "1"
        }

        return ShareLinkEncodeResult.Supported(
            buildUri(
                scheme = "socks5",
                userInfo = userInfo,
                host = endpoint.first,
                port = endpoint.second,
                params = params,
                fragment = remarks,
            ),
        )
    }

    private fun encodeJuicity(obj: JsonObject, remarks: String): ShareLinkEncodeResult {
        val endpoint = readEndpoint(obj) ?: return invalid("juicity", "Missing or invalid server/server_port")
        val uuid = obj.stringOrEmpty("uuid").trim()
        val password = obj.stringOrEmpty("password")
        if (uuid.isEmpty() || password.isEmpty()) {
            return invalid("juicity", "Missing Juicity uuid or password")
        }

        val tls = obj.objectValue("tls")
        val sni = obj.stringOrEmpty("sni").trim()
            .ifEmpty { tls?.stringOrEmpty("server_name")?.trim().orEmpty() }
        val allowInsecure = obj.booleanOrFalse("allow_insecure") || (tls?.booleanOrFalse("insecure") == true)
        val pinSha256 = obj.stringOrEmpty("pin_sha256").trim()
        val congestion = obj.stringOrEmpty("congestion_control").trim()

        val params = mutableListOf<Pair<String, String>>()
        if (sni.isNotEmpty()) params += "sni" to sni
        if (allowInsecure) params += "allow_insecure" to "1"
        if (pinSha256.isNotEmpty()) params += "pinSHA256" to pinSha256
        if (congestion.isNotEmpty()) params += "congestion_control" to congestion

        return ShareLinkEncodeResult.Supported(
            buildUri(
                scheme = "juicity",
                userInfo = "${encodeComponent(uuid)}:${encodeComponent(password)}",
                host = endpoint.first,
                port = endpoint.second,
                params = params,
                fragment = remarks,
            ),
        )
    }

    private fun appendStreamTransportParams(
        transport: JsonObject?,
        params: MutableList<Pair<String, String>>,
    ) {
        if (transport == null) return
        when (val type = transport.stringOrEmpty("type").trim().lowercase()) {
            "", "tcp", "raw" -> params += "type" to "tcp"
            "ws" -> {
                params += "type" to "ws"
                transport.stringOrEmpty("path").trim().takeIf(String::isNotEmpty)?.let { params += "path" to it }
                readWsHost(transport).takeIf(String::isNotEmpty)?.let { params += "host" to it }
            }
            "grpc" -> {
                params += "type" to "grpc"
                transport.stringOrEmpty("service_name").trim().takeIf(String::isNotEmpty)?.let {
                    params += "serviceName" to it
                }
            }
            "httpupgrade" -> {
                params += "type" to "httpupgrade"
                transport.stringOrEmpty("path").trim().takeIf(String::isNotEmpty)?.let { params += "path" to it }
                transport.stringOrEmpty("host").trim().takeIf(String::isNotEmpty)?.let { params += "host" to it }
            }
            "xhttp", "splithttp" -> {
                params += "type" to "xhttp"
                transport.stringOrEmpty("path").trim().takeIf(String::isNotEmpty)?.let { params += "path" to it }
                transport.stringOrEmpty("host").trim().takeIf(String::isNotEmpty)?.let { params += "host" to it }
                transport.stringOrEmpty("mode").trim().takeIf(String::isNotEmpty)?.let { params += "mode" to it }
            }
            else -> params += "type" to type
        }
    }

    private fun appendTlsParams(
        tls: JsonObject?,
        params: MutableList<Pair<String, String>>,
        defaultTls: Boolean,
        emitSecurityNone: Boolean,
    ) {
        val enabled = tls?.booleanOrFalse("enabled") ?: defaultTls
        if (!enabled) {
            if (emitSecurityNone) params += "security" to "none"
            return
        }
        val reality = tls?.objectValue("reality")
        val realityEnabled = reality?.booleanOrFalse("enabled") == true
        params += "security" to if (realityEnabled) "reality" else "tls"

        tls?.stringOrEmpty("server_name")?.trim()?.takeIf(String::isNotEmpty)?.let {
            params += "sni" to it
        }
        if (tls?.booleanOrFalse("insecure") == true) {
            params += "allowInsecure" to "1"
        }
        tls?.stringListValue("alpn")?.takeIf(List<String>::isNotEmpty)?.let { alpns ->
            params += "alpn" to alpns.joinToString(",")
        }
        tls?.objectValue("utls")?.let { utls ->
            if (utls.booleanOrFalse("enabled")) {
                val fp = utls.stringOrEmpty("fingerprint").trim().ifEmpty { "chrome" }
                params += "fp" to fp
            }
        }
        if (realityEnabled) {
            reality?.stringOrEmpty("public_key")?.trim()?.takeIf(String::isNotEmpty)?.let {
                params += "pbk" to it
            }
            reality?.stringOrEmpty("short_id")?.trim()?.takeIf(String::isNotEmpty)?.let {
                params += "sid" to it
            }
            reality?.stringOrEmpty("spider_x")?.trim()?.takeIf(String::isNotEmpty)?.let {
                params += "spx" to it
            }
        }
        tls?.objectValue("ech")?.let { ech ->
            if (ech.booleanOrFalse("enabled")) {
                ech.stringListValue("config").firstOrNull()?.let { cfg ->
                    params += "ech" to cfg
                }
            }
        }
    }

    private fun readEndpoint(obj: JsonObject): Pair<String, Int>? {
        val host = obj.stringOrEmpty("server").trim().removeSurrounding("[", "]")
        val port = obj.intOrZero("server_port")
        if (host.isEmpty() || port !in 1..65535) return null
        return host to port
    }

    private fun readWsHost(transport: JsonObject?): String {
        if (transport == null) return ""
        val direct = transport.stringOrEmpty("host").trim()
        if (direct.isNotEmpty()) return direct
        val headers = transport.objectValue("headers") ?: return ""
        val entry = headers.entries.firstOrNull { (k, _) -> k.equals("Host", ignoreCase = true) } ?: return ""
        return when (val v = entry.value) {
            is JsonPrimitive -> v.contentOrNull?.trim().orEmpty()
            is JsonArray -> (v.firstOrNull() as? JsonPrimitive)?.contentOrNull?.trim().orEmpty()
            else -> ""
        }
    }

    private fun readUdpOverTcpEnabled(obj: JsonObject): Boolean {
        val raw = obj["udp_over_tcp"] ?: return false
        return when (raw) {
            is JsonObject -> raw.booleanOrFalse("enabled")
            is JsonPrimitive -> obj.booleanOrFalse("udp_over_tcp")
            else -> false
        }
    }

    private fun buildUri(
        scheme: String,
        userInfo: String?,
        host: String,
        port: Int,
        params: List<Pair<String, String>>,
        fragment: String,
    ): String = buildString {
        append(scheme)
        append("://")
        if (!userInfo.isNullOrEmpty()) {
            append(userInfo)
            append('@')
        }
        if (':' in host) {
            append('[').append(host).append(']')
        } else {
            append(host)
        }
        append(':')
        append(port)
        if (params.isNotEmpty()) {
            append('?')
            params.forEachIndexed { index, (k, v) ->
                if (index > 0) append('&')
                append(encodeComponent(k))
                append('=')
                append(encodeComponent(v))
            }
        }
        if (fragment.isNotEmpty()) {
            append('#')
            append(encodeComponent(fragment))
        }
    }

    private fun encodeComponent(value: String): String = buildString(value.length) {
        value.encodeToByteArray().forEach { byte ->
            val unsigned = byte.toInt() and 0xFF
            val ch = unsigned.toChar()
            if (
                ch in 'a'..'z' ||
                ch in 'A'..'Z' ||
                ch in '0'..'9' ||
                ch == '-' || ch == '.' || ch == '_' || ch == '~'
            ) {
                append(ch)
            } else {
                append('%')
                append(HEX_DIGITS[unsigned ushr 4])
                append(HEX_DIGITS[unsigned and 0x0F])
            }
        }
    }

    private fun invalid(protocol: String, reason: String): ShareLinkEncodeResult.InvalidConfig =
        ShareLinkEncodeResult.InvalidConfig(protocol = protocol, reason = reason)
}

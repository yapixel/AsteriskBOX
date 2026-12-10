// Copyright 2026, AsteriskBOX contributors
// SPDX-License-Identifier: GPL-3.0

package features.outbound

import engine.network.SingBoxJson
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import utils.booleanOrNull
import utils.decodePaddedBase64OrNull
import utils.encodeBase64
import utils.stringOrEmpty
import java.io.ByteArrayOutputStream

internal val PluginOnlyOutboundTypes = setOf("mieru", "shadowquic", "juicity", "sudoku")

internal fun decodeMieruTrafficPattern(raw: String): JsonObject? {
    val text = raw.trim()
    if (text.isEmpty()) return null
    if (text.startsWith('{')) {
        val parsed = runCatching { SingBoxJson.parseToJsonElement(text) }.getOrNull() as? JsonObject
            ?: return null
        return (parsed["trafficPattern"] as? JsonObject) ?: parsed
    }
    val bytes = text.replace(' ', '+').replace('-', '+').replace('_', '/')
        .decodePaddedBase64OrNull() ?: return null
    return runCatching { ProtoReader(bytes).readMessage(TrafficPatternSchema) }.getOrNull()
}

internal fun encodeMieruTrafficPatternBase64(raw: String): String? {
    val pattern = decodeMieruTrafficPattern(raw) ?: return null
    val bytes = runCatching { encodeMessage(pattern, TrafficPatternSchema) }.getOrNull() ?: return null
    return bytes.encodeBase64()
}

internal fun mieruMultiplexingLevel(value: String): String? = when (value.trim().uppercase()) {
    "OFF", "MULTIPLEXING_OFF" -> "MULTIPLEXING_OFF"
    "LOW", "MULTIPLEXING_LOW" -> "MULTIPLEXING_LOW"
    "MEDIUM", "MIDDLE", "MULTIPLEXING_MIDDLE", "MULTIPLEXING_MEDIUM" -> "MULTIPLEXING_MIDDLE"
    "HIGH", "MULTIPLEXING_HIGH" -> "MULTIPLEXING_HIGH"
    else -> null
}

internal fun textList(outbound: JsonObject, key: String): List<String> {
    val element = outbound[key]
    if (element is JsonArray) {
        return element.mapNotNull { item -> (item as? JsonPrimitive)?.contentOrNull }
            .filter(String::isNotBlank)
    }
    return (element as? JsonPrimitive)?.contentOrNull.orEmpty()
        .split(',', ' ', '\n', '\r', '\t')
        .map(String::trim)
        .filter(String::isNotEmpty)
}

internal fun JsonElement?.vlessListValues(): List<String> = when (this) {
    is JsonArray -> mapNotNull { item -> (item as? JsonPrimitive)?.contentOrNull }
    is JsonPrimitive -> contentOrNull.orEmpty().split(',', ' ', '\n', '\r', '\t')
    else -> emptyList()
}.map(String::trim).filter(String::isNotEmpty)

internal fun JsonObject.xrayOnlyVlessTransportFeatures(): List<String> = buildList {
    val transport = this@xrayOnlyVlessTransportFeatures["transport"] as? JsonObject
    when (transport?.stringOrEmpty("type")?.lowercase()) {
        "xhttp" -> add("XHTTP")
        "xdrive" -> add("XDRIVE")
        "mkcp" -> add("mKCP")
        "raw" -> add("RAW header")
        "grpc" -> {
            if (transport.stringOrEmpty("authority").isNotBlank()) add("gRPC authority")
            if (transport.booleanOrNull("multi_mode") == true) add("gRPC multiMode")
        }
    }
}

internal fun JsonObject.xrayOnlyVlessFeatures(): List<String> = buildList {
    addAll(xrayOnlyVlessTransportFeatures())
    val encryption = stringOrEmpty("encryption")
    if (encryption.isNotBlank() && !encryption.equals("none", ignoreCase = true)) add("VLESS Encryption")
    val tls = this@xrayOnlyVlessFeatures["tls"] as? JsonObject
    if (tls?.stringOrEmpty("pinned_peer_cert_sha256").orEmpty().isNotBlank()) add("pinnedPeerCertSha256")
    val reality = tls?.get("reality") as? JsonObject
    if (reality?.stringOrEmpty("mldsa65_verify").orEmpty().isNotBlank()) add("ML-DSA-65")
    if (this@xrayOnlyVlessFeatures["xray_finalmask"].isPresentObject()) add("finalmask")
    if (this@xrayOnlyVlessFeatures["xray_stream_settings"].isPresentObject()) add("streamSettings")
}

internal fun JsonObject.withoutXrayVlessExtensions(): JsonObject {
    val outbound = toMutableMap()
    outbound.remove("encryption")
    outbound.remove("xray_finalmask")
    outbound.remove("xray_stream_settings")
    (outbound["tls"] as? JsonObject)?.let { tls ->
        val stripped = tls.toMutableMap()
        stripped.remove("pinned_peer_cert_sha256")
        (stripped["reality"] as? JsonObject)?.let { reality ->
            stripped["reality"] = JsonObject(reality - setOf("spider_x", "mldsa65_verify"))
        }
        outbound["tls"] = JsonObject(stripped)
    }
    (outbound["transport"] as? JsonObject)?.let { transport ->
        outbound["transport"] = JsonObject(transport - setOf("authority", "multi_mode"))
    }
    return JsonObject(outbound)
}

private fun JsonElement?.isPresentObject(): Boolean = when (this) {
    null, JsonNull -> false
    is JsonObject -> isNotEmpty()
    is JsonPrimitive -> contentOrNull.orEmpty().trim().let { text -> text.isNotEmpty() && text != "{}" }
    else -> true
}

private sealed interface ProtoKind {
    data object Int32 : ProtoKind
    data object Bool : ProtoKind
    data object RepeatedString : ProtoKind
    class Enum(val names: Map<Int, String>) : ProtoKind
    class Message(val schema: () -> ProtoSchema) : ProtoKind
}

private class ProtoField(val number: Int, val name: String, val kind: ProtoKind)

private class ProtoSchema(fields: List<ProtoField>) {
    val byNumber = fields.associateBy(ProtoField::number)
    val byName = fields.associateBy(ProtoField::name)
}

private val NonceTypes = mapOf(
    0 to "NONCE_TYPE_RANDOM",
    1 to "NONCE_TYPE_PRINTABLE",
    2 to "NONCE_TYPE_PRINTABLE_SUBSET",
    3 to "NONCE_TYPE_FIXED",
)

private val LowEntropyModes = mapOf(
    0 to "LOW_ENTROPY_MODE_OFF",
    1 to "LOW_ENTROPY_MODE_32",
    2 to "LOW_ENTROPY_MODE_40",
    3 to "LOW_ENTROPY_MODE_48",
    4 to "LOW_ENTROPY_MODE_56",
)

private val LowEntropyMaskRotations = buildMap {
    put(0, "LOW_ENTROPY_MASK_NO_ROTATION")
    (1..15).forEach { n ->
        put(n, "LOW_ENTROPY_MASK_ROTATE_RIGHT_$n")
        put(16 * n, "LOW_ENTROPY_MASK_ROTATE_LEFT_$n")
    }
}

private val TcpFragmentSchema = ProtoSchema(
    listOf(
        ProtoField(1, "enable", ProtoKind.Bool),
        ProtoField(2, "maxSleepMs", ProtoKind.Int32),
    ),
)

private val NonceSchema = ProtoSchema(
    listOf(
        ProtoField(1, "type", ProtoKind.Enum(NonceTypes)),
        ProtoField(2, "applyToAllUDPPacket", ProtoKind.Bool),
        ProtoField(3, "minLen", ProtoKind.Int32),
        ProtoField(4, "maxLen", ProtoKind.Int32),
        ProtoField(5, "customHexStrings", ProtoKind.RepeatedString),
    ),
)

private val PaddingSchema = ProtoSchema(
    listOf(
        ProtoField(1, "maxMiddlePaddingLen", ProtoKind.Int32),
        ProtoField(2, "maxEndPaddingLen", ProtoKind.Int32),
    ),
)

private val LowEntropySchema = ProtoSchema(
    listOf(
        ProtoField(1, "mode", ProtoKind.Enum(LowEntropyModes)),
        ProtoField(2, "maskRotation", ProtoKind.Enum(LowEntropyMaskRotations)),
    ),
)

private val TrafficPatternSchema = ProtoSchema(
    listOf(
        ProtoField(1, "seed", ProtoKind.Int32),
        ProtoField(2, "unlockAll", ProtoKind.Bool),
        ProtoField(3, "tcpFragment", ProtoKind.Message { TcpFragmentSchema }),
        ProtoField(4, "nonce", ProtoKind.Message { NonceSchema }),
        ProtoField(5, "padding", ProtoKind.Message { PaddingSchema }),
        ProtoField(6, "lowEntropy", ProtoKind.Message { LowEntropySchema }),
    ),
)

private class ProtoReader(
    private val bytes: ByteArray,
    private var position: Int = 0,
    private val end: Int = bytes.size,
) {
    fun readMessage(schema: ProtoSchema): JsonObject {
        val values = linkedMapOf<String, JsonElement>()
        val repeated = linkedMapOf<String, MutableList<JsonElement>>()
        while (position < end) {
            val key = readVarint()
            val number = (key ushr 3).toInt()
            val wireType = (key and 7).toInt()
            val field = schema.byNumber[number]
            if (field == null) {
                skip(wireType)
                continue
            }
            when (val kind = field.kind) {
                ProtoKind.Int32 -> values[field.name] = JsonPrimitive(expectVarint(wireType).toInt())
                ProtoKind.Bool -> values[field.name] = JsonPrimitive(expectVarint(wireType) != 0L)
                is ProtoKind.Enum -> {
                    val value = expectVarint(wireType).toInt()
                    values[field.name] = kind.names[value]?.let(::JsonPrimitive) ?: JsonPrimitive(value)
                }
                ProtoKind.RepeatedString -> {
                    val content = readLengthDelimited(wireType)
                    repeated.getOrPut(field.name) { mutableListOf() } +=
                        JsonPrimitive(String(content, Charsets.UTF_8))
                }
                is ProtoKind.Message -> {
                    val content = readLengthDelimited(wireType)
                    values[field.name] = ProtoReader(content).readMessage(kind.schema())
                }
            }
        }
        check(position == end) { "truncated protobuf message" }
        repeated.forEach { (name, items) -> values[name] = JsonArray(items) }
        return JsonObject(values)
    }

    private fun expectVarint(wireType: Int): Long {
        check(wireType == 0) { "unexpected wire type $wireType" }
        return readVarint()
    }

    private fun readLengthDelimited(wireType: Int): ByteArray {
        check(wireType == 2) { "unexpected wire type $wireType" }
        val length = readVarint()
        check(length >= 0 && length <= end - position) { "truncated protobuf field" }
        val content = bytes.copyOfRange(position, position + length.toInt())
        position += length.toInt()
        return content
    }

    private fun skip(wireType: Int) {
        when (wireType) {
            0 -> readVarint()
            1 -> advance(8)
            2 -> advance(readVarint().toInt())
            5 -> advance(4)
            else -> error("unsupported wire type $wireType")
        }
    }

    private fun advance(count: Int) {
        check(count >= 0 && count <= end - position) { "truncated protobuf field" }
        position += count
    }

    private fun readVarint(): Long {
        var result = 0L
        var shift = 0
        while (true) {
            check(position < end && shift < 64) { "truncated protobuf varint" }
            val byte = bytes[position++].toInt()
            result = result or ((byte and 0x7f).toLong() shl shift)
            if (byte and 0x80 == 0) return result
            shift += 7
        }
    }
}

private fun encodeMessage(message: JsonObject, schema: ProtoSchema): ByteArray {
    val output = ByteArrayOutputStream()
    schema.byNumber.values.sortedBy(ProtoField::number).forEach { field ->
        val value = message[field.name] ?: return@forEach
        when (val kind = field.kind) {
            ProtoKind.Int32 -> output.writeVarintField(field.number, value.requireInt(field.name).toLong())
            ProtoKind.Bool -> output.writeVarintField(field.number, if (value.requireBoolean(field.name)) 1 else 0)
            is ProtoKind.Enum -> output.writeVarintField(field.number, kind.numberOf(value, field.name).toLong())
            ProtoKind.RepeatedString -> {
                val items = value as? JsonArray ?: error("${field.name} must be an array")
                items.forEach { item ->
                    val text = (item as? JsonPrimitive)?.takeIf(JsonPrimitive::isString)?.content
                        ?: error("${field.name} must contain strings")
                    output.writeBytesField(field.number, text.toByteArray(Charsets.UTF_8))
                }
            }
            is ProtoKind.Message -> {
                val nested = value as? JsonObject ?: error("${field.name} must be an object")
                output.writeBytesField(field.number, encodeMessage(nested, kind.schema()))
            }
        }
    }
    message.keys.firstOrNull { key -> key !in schema.byName }?.let { key -> error("unknown field $key") }
    return output.toByteArray()
}

private fun JsonElement.requireInt(name: String): Int =
    (this as? JsonPrimitive)?.let { primitive -> primitive.intOrNull ?: primitive.contentOrNull?.toIntOrNull() }
        ?: error("$name must be an integer")

private fun JsonElement.requireBoolean(name: String): Boolean =
    (this as? JsonPrimitive)?.booleanOrNull ?: error("$name must be a boolean")

private fun ProtoKind.Enum.numberOf(value: JsonElement, name: String): Int {
    val primitive = value as? JsonPrimitive ?: error("$name must be an enum")
    primitive.intOrNull?.let { number -> return number }
    val text = primitive.content
    return names.entries.firstOrNull { (_, label) -> label == text }?.key ?: error("$name has unknown value $text")
}

private fun ByteArrayOutputStream.writeVarintField(number: Int, value: Long) {
    writeVarint((number shl 3).toLong())
    writeVarint(value)
}

private fun ByteArrayOutputStream.writeBytesField(number: Int, content: ByteArray) {
    writeVarint(((number shl 3) or 2).toLong())
    writeVarint(content.size.toLong())
    write(content)
}

private fun ByteArrayOutputStream.writeVarint(value: Long) {
    var remaining = value
    while (true) {
        if (remaining and 0x7fL.inv() == 0L) {
            write(remaining.toInt())
            return
        }
        write(((remaining and 0x7f) or 0x80).toInt())
        remaining = remaining ushr 7
    }
}

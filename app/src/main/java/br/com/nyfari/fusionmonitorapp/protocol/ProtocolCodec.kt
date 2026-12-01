package br.com.nyfari.fusionmonitorapp.protocol

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/**
 * Exceção lançada quando um frame recebido não atende ao envelope JSON mínimo esperado (§7.1).
 */
class ProtocolParseException(message: String, cause: Throwable? = null) : Exception(message, cause)

/**
 * Codificador/decodificador JSON do Protocolo Mobile v1 usando `org.json` nativo do Android.
 *
 * Regras garantidas:
 * - Campos desconhecidos e tipos de mensagem desconhecidos são ignorados sem falhar (§7.1, §11).
 * - Valores `null` nunca são convertidos para zero nem para a string `"null"` (§10).
 * - Números reais são lidos como `Double`; valores não finitos viram `null`.
 */
object ProtocolCodec {

    /**
     * Serializa uma mensagem do cliente para JSON UTF-8 pronto para envio em frame de texto WebSocket.
     */
    fun encode(message: ClientMessage): String {
        val json = JSONObject()
        when (message) {
            is ClientMessage.Hello -> {
                json.put("type", "hello")
                json.put("protocol", message.protocol)
                json.put("client", sanitizeLabel(message.client, ProtocolConstants.CLIENT_NAME))
                json.put("clientVersion", message.clientVersion.trim())
            }

            is ClientMessage.PairWithCode -> {
                json.put("type", "pair")
                json.put("method", "code")
                json.put("code", message.code.trim())
                json.put("deviceName", sanitizeDeviceName(message.deviceName))
            }

            is ClientMessage.PairWithPin -> {
                json.put("type", "pair")
                json.put("method", "pin")
                json.put("pin", PinSanitizer.normalize(message.pin) ?: message.pin.trim())
                json.put("deviceName", sanitizeDeviceName(message.deviceName))
            }

            is ClientMessage.Auth -> {
                json.put("type", "auth")
                json.put("method", "token")
                json.put("deviceId", message.deviceId)
                json.put("token", message.token)
            }

            is ClientMessage.SetInterval -> {
                json.put("type", "setInterval")
                json.put("intervalMs", message.intervalMs)
                if (message.id != null) {
                    json.put("id", message.id)
                }
            }

            is ClientMessage.GetSnapshot -> {
                json.put("type", "getSnapshot")
                if (message.id != null) {
                    json.put("id", message.id)
                }
            }

            is ClientMessage.Ping -> {
                json.put("type", "ping")
                json.put("t", message.clientTs)
                if (message.id != null) {
                    json.put("id", message.id)
                }
            }

            ClientMessage.Unpair -> {
                json.put("type", "unpair")
            }
        }
        return json.toString()
    }

    /**
     * Decodifica um frame de texto JSON enviado pelo servidor desktop.
     *
     * @throws ProtocolParseException se o texto não for um objeto JSON válido ou não possuir `type` obrigatório.
     */
    fun decode(rawJson: String): ServerMessage {
        val root = try {
            JSONObject(rawJson)
        } catch (e: JSONException) {
            throw ProtocolParseException("Frame recebido não é um objeto JSON válido", e)
        }

        val type = root.optRequiredString("type")
        return try {
            when (type) {
                "hello" -> decodeHello(root)
                "authOk" -> decodeAuthOk(root)
                "snapshot" -> decodeSnapshotMessage(root)
                "intervalAck" -> decodeIntervalAck(root)
                "intervalChanged" -> decodeIntervalChanged(root)
                "pong" -> decodePong(root)
                "unpaired" -> ServerMessage.Unpaired(deviceId = root.optSafeString("deviceId"))
                "error" -> decodeError(root)
                "bye" -> ServerMessage.Bye(reason = root.optSafeString("reason"))
                else -> ServerMessage.Unknown(type = type)
            }
        } catch (e: ProtocolParseException) {
            throw e
        } catch (e: JSONException) {
            throw ProtocolParseException("Falha ao interpretar mensagem '$type'", e)
        }
    }

    /**
     * Normaliza o nome do dispositivo conforme limite de 64 caracteres do protocolo (§7.5).
     */
    fun sanitizeDeviceName(rawName: String?): String =
        sanitizeLabel(rawName, ProtocolConstants.DEFAULT_DEVICE_NAME)

    private fun sanitizeLabel(raw: String?, fallback: String): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return fallback
        return if (trimmed.length > ProtocolConstants.MAX_DEVICE_NAME_LENGTH) {
            trimmed.substring(0, ProtocolConstants.MAX_DEVICE_NAME_LENGTH)
        } else {
            trimmed
        }
    }

    private fun decodeHello(json: JSONObject): ServerMessage.Hello = ServerMessage.Hello(
        protocol = json.requireInt("protocol"),
        schema = json.requireInt("schema"),
        app = json.optSafeString("app"),
        appVersion = json.optSafeString("appVersion"),
        machine = json.optSafeString("machine"),
        serverId = json.optRequiredString("serverId"),
        authMethods = json.optStringList("auth"),
        pairingOpen = json.optBoolean("pairingOpen", false),
        intervalsMs = json.optIntList("intervalsMs"),
        defaultIntervalMs = json.optInt("defaultIntervalMs", ProtocolConstants.DEFAULT_INTERVAL_MS),
        currentIntervalMs = json.optInt("currentIntervalMs", ProtocolConstants.DEFAULT_INTERVAL_MS),
        authTimeoutMs = json.optLong("authTimeoutMs", ProtocolConstants.DEFAULT_AUTH_TIMEOUT_MS)
    )

    private fun decodeAuthOk(json: JSONObject): ServerMessage.AuthOk {
        val newPairing = json.optBoolean("newPairing", false)
        val token = json.optNullableString("token")
        return ServerMessage.AuthOk(
            deviceId = json.optRequiredString("deviceId"),
            deviceName = json.optSafeString("deviceName"),
            newPairing = newPairing,
            token = token,
            serverId = json.optRequiredString("serverId"),
            intervalMs = json.optInt("intervalMs", ProtocolConstants.DEFAULT_INTERVAL_MS),
            intervalsMs = json.optIntList("intervalsMs")
        )
    }

    private fun decodeSnapshotMessage(json: JSONObject): ServerMessage.Snapshot {
        val dataObj = json.optJSONObject("data")
            ?: throw ProtocolParseException("Mensagem 'snapshot' sem objeto 'data'")
        return ServerMessage.Snapshot(
            intervalMs = json.optInt("intervalMs", ProtocolConstants.DEFAULT_INTERVAL_MS),
            id = json.optNullableId("id"),
            data = decodeMetricsSnapshot(dataObj)
        )
    }

    private fun decodeMetricsSnapshot(data: JSONObject): MetricsSnapshot {
        val cpuObj = data.optJSONObject("cpu")
            ?: throw ProtocolParseException("Snapshot sem objeto 'cpu'")
        val gpuObj = data.optJSONObject("gpu")
            ?: throw ProtocolParseException("Snapshot sem objeto 'gpu'")
        val memObj = data.optJSONObject("memory")
            ?: throw ProtocolParseException("Snapshot sem objeto 'memory'")
        val frameObj = data.optJSONObject("frame")
            ?: throw ProtocolParseException("Snapshot sem objeto 'frame'")

        return MetricsSnapshot(
            schema = data.optInt("schema", ProtocolConstants.SUPPORTED_SCHEMA_VERSION),
            seq = data.optLong("seq", 0L),
            ts = data.optLong("ts", 0L),
            hardwareValid = data.optBoolean("hardwareValid", false),
            cpu = decodeCpu(cpuObj),
            gpu = decodeGpu(gpuObj),
            memory = decodeMemory(memObj),
            frame = decodeFrame(frameObj)
        )
    }

    private fun decodeCpu(json: JSONObject): CpuMetrics = CpuMetrics(
        name = json.optSafeString("name"),
        usage = json.optFiniteDouble("usage", 0.0),
        freqMHz = json.optFiniteDouble("freqMHz", 0.0),
        tempC = json.optNullableDouble("tempC"),
        pkgTempC = json.optNullableDouble("pkgTempC"),
        powerW = json.optNullableDouble("powerW"),
        dramPowerW = json.optNullableDouble("dramPowerW"),
        cores = json.optInt("cores", 0),
        threads = json.optInt("threads", 0),
        coreTempsC = json.optDoubleList("coreTempsC"),
        fans = decodeFans(json.optJSONArray("fans")),
        perThread = decodePerThread(json.optJSONArray("perThread")),
        source = json.optSafeString("source")
    )

    private fun decodeFans(array: JSONArray?): List<FanReading> {
        if (array == null || array.length() == 0) return emptyList()
        val result = ArrayList<FanReading>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            result.add(
                FanReading(
                    name = item.optSafeString("name"),
                    rpm = item.optInt("rpm", 0)
                )
            )
        }
        return result
    }

    private fun decodePerThread(array: JSONArray?): List<ThreadReading> {
        if (array == null || array.length() == 0) return emptyList()
        val result = ArrayList<ThreadReading>(array.length())
        for (i in 0 until array.length()) {
            val item = array.optJSONObject(i) ?: continue
            result.add(
                ThreadReading(
                    id = item.optInt("id", i),
                    freqMHz = item.optFiniteDouble("freqMHz", 0.0),
                    usage = item.optFiniteDouble("usage", 0.0)
                )
            )
        }
        return result
    }

    private fun decodeGpu(json: JSONObject): GpuMetrics = GpuMetrics(
        vendor = json.optSafeString("vendor"),
        model = json.optSafeString("model"),
        usage = json.optNullableDouble("usage"),
        tempC = json.optNullableDouble("tempC"),
        hotspotC = json.optNullableDouble("hotspotC"),
        freqMHz = json.optNullableDouble("freqMHz"),
        powerW = json.optNullableDouble("powerW"),
        fanRpm = json.optNullableDouble("fanRpm"),
        voltageMv = json.optNullableDouble("voltageMv"),
        vramUsedMB = json.optNullableDouble("vramUsedMB"),
        vramTotalMB = json.optInt("vramTotalMB", 0),
        driver = json.optSafeString("driver")
    )

    private fun decodeMemory(json: JSONObject): MemoryMetrics = MemoryMetrics(
        totalBytes = json.optLong("totalBytes", 0L),
        usedBytes = json.optLong("usedBytes", 0L),
        freeBytes = json.optLong("freeBytes", 0L),
        usage = json.optFiniteDouble("usage", 0.0)
    )

    private fun decodeFrame(json: JSONObject): FrameMetrics = FrameMetrics(
        active = json.optBoolean("active", false),
        pid = json.optLong("pid", 0L),
        process = json.optSafeString("process"),
        api = json.optSafeString("api"),
        fps = json.optNullableDouble("fps"),
        frameTimeMs = json.optNullableDouble("frameTimeMs"),
        frameTimeP99Ms = json.optNullableDouble("frameTimeP99Ms"),
        presentMode = json.optSafeString("presentMode"),
        source = json.optSafeString("source"),
        status = json.optSafeString("status")
    )

    private fun decodeIntervalAck(json: JSONObject): ServerMessage.IntervalAck =
        ServerMessage.IntervalAck(
            id = json.optNullableId("id"),
            requestedMs = json.requireInt("requestedMs"),
            effectiveMs = json.requireInt("effectiveMs")
        )

    private fun decodeIntervalChanged(json: JSONObject): ServerMessage.IntervalChanged =
        ServerMessage.IntervalChanged(
            effectiveMs = json.requireInt("effectiveMs"),
            reason = json.optSafeString("reason")
        )

    private fun decodePong(json: JSONObject): ServerMessage.Pong =
        ServerMessage.Pong(
            id = json.optNullableId("id"),
            clientTs = json.optNullableLong("t"),
            serverTs = json.optLong("serverTs", 0L)
        )

    private fun decodeError(json: JSONObject): ServerMessage.Error =
        ServerMessage.Error(
            code = json.optRequiredString("code"),
            message = json.optSafeString("message"),
            fatal = json.optBoolean("fatal", false),
            id = json.optNullableId("id"),
            intervalsMs = if (json.has("intervalsMs") && !json.isNull("intervalsMs")) {
                json.optIntList("intervalsMs")
            } else {
                null
            }
        )
}

internal fun JSONObject.optSafeString(key: String, fallback: String = ""): String {
    if (!has(key) || isNull(key)) return fallback
    val raw = opt(key) ?: return fallback
    return raw.toString()
}

internal fun JSONObject.optNullableString(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val raw = opt(key) ?: return null
    return raw.toString()
}

internal fun JSONObject.optRequiredString(key: String): String {
    val value = optNullableString(key)
    if (value.isNullOrEmpty()) {
        throw ProtocolParseException("Campo obrigatório '$key' ausente ou vazio")
    }
    return value
}

internal fun JSONObject.requireInt(key: String): Int {
    if (!has(key) || isNull(key)) {
        throw ProtocolParseException("Campo inteiro obrigatório '$key' ausente")
    }
    val raw = opt(key)
    return when (raw) {
        is Number -> raw.toInt()
        else -> throw ProtocolParseException("Campo '$key' não é um inteiro válido")
    }
}

internal fun JSONObject.optNullableId(key: String): String? {
    if (!has(key) || isNull(key)) return null
    val raw = opt(key) ?: return null
    return when (raw) {
        is String -> raw
        is Number -> raw.toString()
        else -> null
    }
}

internal fun JSONObject.optNullableLong(key: String): Long? {
    if (!has(key) || isNull(key)) return null
    val raw = opt(key)
    return when (raw) {
        is Number -> raw.toLong()
        is String -> raw.toLongOrNull()
        else -> null
    }
}

internal fun JSONObject.optNullableDouble(key: String): Double? {
    if (!has(key) || isNull(key)) return null
    val raw = opt(key)
    val parsed = when (raw) {
        is Number -> raw.toDouble()
        is String -> raw.toDoubleOrNull()
        else -> null
    } ?: return null
    return if (parsed.isFinite()) parsed else null
}

internal fun JSONObject.optFiniteDouble(key: String, fallback: Double): Double =
    optNullableDouble(key) ?: fallback

internal fun JSONObject.optStringList(key: String): List<String> {
    val array = optJSONArray(key) ?: return emptyList()
    val result = ArrayList<String>(array.length())
    for (i in 0 until array.length()) {
        if (!array.isNull(i)) {
            val item = array.opt(i)?.toString()
            if (!item.isNullOrEmpty()) {
                result.add(item)
            }
        }
    }
    return result
}

internal fun JSONObject.optIntList(key: String): List<Int> {
    val array = optJSONArray(key) ?: return emptyList()
    val result = ArrayList<Int>(array.length())
    for (i in 0 until array.length()) {
        if (!array.isNull(i)) {
            val item = array.opt(i)
            if (item is Number) {
                result.add(item.toInt())
            }
        }
    }
    return result
}

internal fun JSONObject.optDoubleList(key: String): List<Double> {
    val array = optJSONArray(key) ?: return emptyList()
    val result = ArrayList<Double>(array.length())
    for (i in 0 until array.length()) {
        if (!array.isNull(i)) {
            val item = array.opt(i)
            val parsed = when (item) {
                is Number -> item.toDouble()
                is String -> item.toDoubleOrNull()
                else -> null
            }
            if (parsed != null && parsed.isFinite()) {
                result.add(parsed)
            }
        }
    }
    return result
}

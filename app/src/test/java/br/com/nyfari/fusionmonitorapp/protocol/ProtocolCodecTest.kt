package br.com.nyfari.fusionmonitorapp.protocol

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class ProtocolCodecTest {

    @Test
    fun encodeClientMessages_matchesProtocolV1Contract() {
        val helloJson = JSONObject(
            ProtocolCodec.encode(ClientMessage.Hello(clientVersion = "1.0.0"))
        )
        assertEquals("hello", helloJson.getString("type"))
        assertEquals(1, helloJson.getInt("protocol"))
        assertEquals("NyFusion Mobile", helloJson.getString("client"))
        assertEquals("1.0.0", helloJson.getString("clientVersion"))

        val pairCodeJson = JSONObject(
            ProtocolCodec.encode(
                ClientMessage.PairWithCode(
                    code = "qNeSRlyOPTNq7bIUuC5NEw",
                    deviceName = "  "
                )
            )
        )
        assertEquals("pair", pairCodeJson.getString("type"))
        assertEquals("code", pairCodeJson.getString("method"))
        assertEquals("qNeSRlyOPTNq7bIUuC5NEw", pairCodeJson.getString("code"))
        assertEquals("Dispositivo", pairCodeJson.getString("deviceName"))

        val longName = "A".repeat(80)
        val pairPinJson = JSONObject(
            ProtocolCodec.encode(
                ClientMessage.PairWithPin(
                    pin = "004 913",
                    deviceName = longName
                )
            )
        )
        assertEquals("pair", pairPinJson.getString("type"))
        assertEquals("pin", pairPinJson.getString("method"))
        assertEquals("004913", pairPinJson.getString("pin"))
        assertEquals(64, pairPinJson.getString("deviceName").length)

        val authJson = JSONObject(
            ProtocolCodec.encode(
                ClientMessage.Auth(
                    deviceId = "fcd68932-c6a2-4f79-8c79-89bd0561138c",
                    token = "secret-token-value"
                )
            )
        )
        assertEquals("auth", authJson.getString("type"))
        assertEquals("token", authJson.getString("method"))
        assertEquals("fcd68932-c6a2-4f79-8c79-89bd0561138c", authJson.getString("deviceId"))
        assertEquals("secret-token-value", authJson.getString("token"))

        val setIntervalJson = JSONObject(
            ProtocolCodec.encode(ClientMessage.SetInterval(intervalMs = 500, id = "req-7"))
        )
        assertEquals("setInterval", setIntervalJson.getString("type"))
        assertEquals(500, setIntervalJson.getInt("intervalMs"))
        assertEquals("req-7", setIntervalJson.getString("id"))

        val getSnapshotJson = JSONObject(
            ProtocolCodec.encode(ClientMessage.GetSnapshot(id = "g1"))
        )
        assertEquals("getSnapshot", getSnapshotJson.getString("type"))
        assertEquals("g1", getSnapshotJson.getString("id"))

        val pingJson = JSONObject(
            ProtocolCodec.encode(ClientMessage.Ping(clientTs = 1796010283000L, id = "p1"))
        )
        assertEquals("ping", pingJson.getString("type"))
        assertEquals(1796010283000L, pingJson.getLong("t"))
        assertEquals("p1", pingJson.getString("id"))

        val unpairJson = JSONObject(ProtocolCodec.encode(ClientMessage.Unpair))
        assertEquals("unpair", unpairJson.getString("type"))
    }

    @Test
    fun secretModels_redactCredentialsInToString() {
        val authMsg = ClientMessage.Auth("dev-1", "SUPER_SECRET_TOKEN")
        val pairCode = ClientMessage.PairWithCode("SUPER_SECRET_CODE", "Tablet")
        val pairPin = ClientMessage.PairWithPin("248913", "Tablet")
        val authOk = ServerMessage.AuthOk(
            deviceId = "dev-1",
            deviceName = "Tablet",
            newPairing = true,
            token = "SUPER_SECRET_TOKEN",
            serverId = "srv-1",
            intervalMs = 1000,
            intervalsMs = listOf(500, 1000)
        )

        assertFalse(authMsg.toString().contains("SUPER_SECRET_TOKEN"))
        assertFalse(pairCode.toString().contains("SUPER_SECRET_CODE"))
        assertFalse(pairPin.toString().contains("248913"))
        assertFalse(authOk.toString().contains("SUPER_SECRET_TOKEN"))
    }

    @Test
    fun decodeHello_andCheckVersionCompatibility() {
        val raw = """
            {
              "type":"hello",
              "protocol":1,
              "schema":1,
              "app":"NyFusion Monitor",
              "appVersion":"0.2.0",
              "machine":"DRAGON",
              "serverId":"af9cce06-09c0-4e93-9ab4-3696acd96c4e",
              "auth":["token","pin","code"],
              "pairingOpen":true,
              "intervalsMs":[500,750,1000,1500,2000],
              "defaultIntervalMs":1000,
              "currentIntervalMs":1000,
              "authTimeoutMs":10000,
              "futureField":"ignored"
            }
        """.trimIndent()

        val msg = ProtocolCodec.decode(raw) as ServerMessage.Hello
        assertEquals(1, msg.protocol)
        assertEquals(1, msg.schema)
        assertEquals("DRAGON", msg.machine)
        assertEquals("af9cce06-09c0-4e93-9ab4-3696acd96c4e", msg.serverId)
        assertTrue(msg.pairingOpen)
        assertEquals(listOf(500, 750, 1000, 1500, 2000), msg.intervalsMs)
        assertEquals(VersionCompatibility.COMPATIBLE, msg.checkCompatibility())
        assertEquals(
            VersionCompatibility.APP_OUTDATED,
            msg.copy(protocol = 2).checkCompatibility()
        )
        assertEquals(
            VersionCompatibility.APP_OUTDATED,
            msg.copy(schema = 2).checkCompatibility()
        )
        assertEquals(
            VersionCompatibility.DESKTOP_OUTDATED,
            msg.copy(protocol = 0).checkCompatibility()
        )
    }

    @Test
    fun decodeAuthOk_handlesNewPairingAndTokenReconnect() {
        val newPairingRaw = """
            {
              "type":"authOk",
              "deviceId":"fcd68932-c6a2-4f79-8c79-89bd0561138c",
              "deviceName":"Celular B",
              "newPairing":true,
              "token":"dzmGAwa4KX2JyjLFANU1bZbOfb8rm7wCvm7FlHpdeB8",
              "serverId":"af9cce06-09c0-4e93-9ab4-3696acd96c4e",
              "intervalMs":1000,
              "intervalsMs":[500,750,1000,1500,2000]
            }
        """.trimIndent()

        val newPairing = ProtocolCodec.decode(newPairingRaw) as ServerMessage.AuthOk
        assertTrue(newPairing.newPairing)
        assertEquals("dzmGAwa4KX2JyjLFANU1bZbOfb8rm7wCvm7FlHpdeB8", newPairing.token)

        val reconnectRaw = """
            {
              "type":"authOk",
              "deviceId":"fcd68932-c6a2-4f79-8c79-89bd0561138c",
              "deviceName":"Celular B",
              "newPairing":false,
              "serverId":"af9cce06-09c0-4e93-9ab4-3696acd96c4e",
              "intervalMs":500,
              "intervalsMs":[500,750,1000,1500,2000]
            }
        """.trimIndent()

        val reconnect = ProtocolCodec.decode(reconnectRaw) as ServerMessage.AuthOk
        assertFalse(reconnect.newPairing)
        assertNull(reconnect.token)
        assertEquals(500, reconnect.intervalMs)
    }

    @Test
    fun decodeRealWorldSnapshotFromSpecSection10_6() {
        val raw = """
            {"type":"snapshot","intervalMs":1000,"data":{
              "schema":1,"seq":11,"ts":1796011452316,"hardwareValid":true,
              "cpu":{"name":"Intel(R) Xeon(R) CPU E5-2690 v3 @ 2.60GHz","usage":9.865,"freqMHz":1682.768,
                     "tempC":null,"pkgTempC":null,"powerW":null,"dramPowerW":null,"cores":12,"threads":24,
                     "coreTempsC":[],"fans":[],
                     "perThread":[{"id":0,"freqMHz":1215.099,"usage":15.625},
                                  {"id":1,"freqMHz":1207.834,"usage":4.688},
                                  {"id":2,"freqMHz":2540.941,"usage":28.125}],
                     "source":""},
              "gpu":{"vendor":"AMD","model":"AMD Radeon RX 6750 XT","usage":13,"tempC":42,"hotspotC":45,
                     "freqMHz":101,"powerW":14,"fanRpm":0,"voltageMv":843,"vramUsedMB":1695,
                     "vramTotalMB":12272,"driver":"32.0.21045.29003"},
              "memory":{"totalBytes":34195185664,"usedBytes":13759090688,"freeBytes":20436094976,"usage":40.237},
              "frame":{"active":true,"pid":8132,"process":"EACefSubProcess.exe","api":"Direct3D 11",
                       "fps":74.979,"frameTimeMs":13.337,"frameTimeP99Ms":14.446,
                       "presentMode":"Composed: Flip","source":"PresentMon/ETW","status":""}}}
        """.trimIndent()

        val msg = ProtocolCodec.decode(raw) as ServerMessage.Snapshot
        assertEquals(1000, msg.intervalMs)
        assertNull(msg.id)

        val snap = msg.data
        assertEquals(1, snap.schema)
        assertEquals(11L, snap.seq)
        assertEquals(1796011452316L, snap.ts)
        assertTrue(snap.hardwareValid)

        // CPU: campos nulos devem permanecer null (nunca zero)
        assertEquals("Intel(R) Xeon(R) CPU E5-2690 v3 @ 2.60GHz", snap.cpu.name)
        assertEquals(9.865, snap.cpu.usage, 0.0001)
        assertEquals(1682.768, snap.cpu.freqMHz, 0.0001)
        assertNull(snap.cpu.tempC)
        assertNull(snap.cpu.pkgTempC)
        assertNull(snap.cpu.powerW)
        assertNull(snap.cpu.dramPowerW)
        assertEquals(12, snap.cpu.cores)
        assertEquals(24, snap.cpu.threads)
        assertEquals(3, snap.cpu.perThread.size)
        assertEquals(2, snap.cpu.perThread[2].id)
        assertEquals(28.125, snap.cpu.perThread[2].usage, 0.0001)

        // GPU: fanRpm == 0 deve ser preservado como 0.0 (zero-RPM), distinto de null
        assertEquals("AMD", snap.gpu.vendor)
        assertEquals(13.0, snap.gpu.usage!!, 0.0001)
        assertEquals(42.0, snap.gpu.tempC!!, 0.0001)
        assertEquals(45.0, snap.gpu.hotspotC!!, 0.0001)
        assertEquals(0.0, snap.gpu.fanRpm!!, 0.0001)
        assertEquals(12272, snap.gpu.vramTotalMB)

        // Memória: inteiros de 64 bits
        assertEquals(34195185664L, snap.memory.totalBytes)
        assertEquals(13759090688L, snap.memory.usedBytes)
        assertEquals(20436094976L, snap.memory.freeBytes)
        assertEquals(40.237, snap.memory.usage, 0.0001)

        // Frame e cálculo 1% low = 1000 / frameTimeP99Ms
        assertTrue(snap.frame.active)
        assertEquals(8132L, snap.frame.pid)
        assertEquals("EACefSubProcess.exe", snap.frame.process)
        assertEquals(74.979, snap.frame.fps!!, 0.0001)
        assertNotNull(snap.frame.onePercentLowFps)
        assertEquals(1000.0 / 14.446, snap.frame.onePercentLowFps!!, 0.0001)
    }

    @Test
    fun decodeSnapshot_noGameActiveAndNumericId() {
        val raw = """
            {"type":"snapshot","intervalMs":1500,"id":42,"data":{
              "schema":1,"seq":1,"ts":1796011453000,"hardwareValid":true,
              "cpu":{"name":"Ryzen","usage":12,"freqMHz":3800,"tempC":51.5,"pkgTempC":52,"powerW":45,
                     "dramPowerW":null,"cores":8,"threads":16,"coreTempsC":[50,51.5],"fans":[{"name":"CPU","rpm":1200}],
                     "perThread":[],"source":"PawnIO"},
              "gpu":{"vendor":"NVIDIA","model":"RTX","usage":null,"tempC":null,"hotspotC":null,"freqMHz":null,
                     "powerW":null,"fanRpm":null,"voltageMv":null,"vramUsedMB":null,"vramTotalMB":0,"driver":""},
              "memory":{"totalBytes":16000000000,"usedBytes":8000000000,"freeBytes":8000000000,"usage":50},
              "frame":{"active":false,"pid":0,"process":"","api":"","fps":null,"frameTimeMs":null,
                       "frameTimeP99Ms":null,"presentMode":"","source":"","status":"captura de FPS parada (sem jogo detectado)"}}}
        """.trimIndent()

        val msg = ProtocolCodec.decode(raw) as ServerMessage.Snapshot
        assertEquals("42", msg.id)
        assertEquals(1500, msg.intervalMs)
        assertEquals(listOf(50.0, 51.5), msg.data.cpu.coreTempsC)
        assertEquals(listOf(FanReading("CPU", 1200)), msg.data.cpu.fans)
        assertNull(msg.data.gpu.fanRpm)
        assertFalse(msg.data.frame.active)
        assertNull(msg.data.frame.fps)
        assertNull(msg.data.frame.onePercentLowFps)
        assertEquals("captura de FPS parada (sem jogo detectado)", msg.data.frame.status)
    }

    @Test
    fun decodeControlAndErrorMessages() {
        val ack = ProtocolCodec.decode(
            """{"type":"intervalAck","id":"req-7","requestedMs":1000,"effectiveMs":500}"""
        ) as ServerMessage.IntervalAck
        assertEquals("req-7", ack.id)
        assertEquals(1000, ack.requestedMs)
        assertEquals(500, ack.effectiveMs)

        val changed = ProtocolCodec.decode(
            """{"type":"intervalChanged","effectiveMs":2000,"reason":"client-disconnected"}"""
        ) as ServerMessage.IntervalChanged
        assertEquals(2000, changed.effectiveMs)
        assertEquals("client-disconnected", changed.reason)

        val pong = ProtocolCodec.decode(
            """{"type":"pong","id":7,"t":1796010283000,"serverTs":1796010283163}"""
        ) as ServerMessage.Pong
        assertEquals("7", pong.id)
        assertEquals(1796010283000L, pong.clientTs)
        assertEquals(1796010283163L, pong.serverTs)

        val unpaired = ProtocolCodec.decode(
            """{"type":"unpaired","deviceId":"dev-123"}"""
        ) as ServerMessage.Unpaired
        assertEquals("dev-123", unpaired.deviceId)

        val err = ProtocolCodec.decode(
            """{"type":"error","code":"INVALID_INTERVAL","message":"bad","fatal":false,"id":1,"intervalsMs":[500,1000]}"""
        ) as ServerMessage.Error
        assertEquals(ProtocolErrorCodes.INVALID_INTERVAL, err.code)
        assertFalse(err.fatal)
        assertEquals("1", err.id)
        assertEquals(listOf(500, 1000), err.intervalsMs)

        val bye = ProtocolCodec.decode(
            """{"type":"bye","reason":"shutdown"}"""
        ) as ServerMessage.Bye
        assertEquals("shutdown", bye.reason)

        val unknown = ProtocolCodec.decode(
            """{"type":"futureEvent","payload":123}"""
        ) as ServerMessage.Unknown
        assertEquals("futureEvent", unknown.type)
    }

    @Test
    fun decodeMalformedPayloads_throwsProtocolParseException() {
        val invalidPayloads = listOf(
            "not json",
            "{}",
            """{"type":"snapshot","intervalMs":1000}""",
            """{"type":"hello","protocol":1,"schema":1}"""
        )
        for (raw in invalidPayloads) {
            try {
                ProtocolCodec.decode(raw)
                fail("Deveria falhar para payload: $raw")
            } catch (_: ProtocolParseException) {
                // esperado
            }
        }
    }

    @Test
    fun closeCodePolicies_matchProtocolSection8_2() {
        assertFalse(WebSocketCloseCodes.shouldAutoReconnect(WebSocketCloseCodes.NORMAL))
        assertFalse(WebSocketCloseCodes.shouldAutoReconnect(WebSocketCloseCodes.AUTH_OR_PAIRING_FAILED))
        assertFalse(WebSocketCloseCodes.shouldAutoReconnect(WebSocketCloseCodes.DEVICE_REVOKED))
        assertFalse(WebSocketCloseCodes.shouldAutoReconnect(WebSocketCloseCodes.UNSUPPORTED_PROTOCOL))
        assertFalse(WebSocketCloseCodes.shouldAutoReconnect(WebSocketCloseCodes.REPLACED_BY_NEW_SESSION))

        assertTrue(WebSocketCloseCodes.shouldAutoReconnect(WebSocketCloseCodes.GOING_AWAY))
        assertTrue(WebSocketCloseCodes.shouldAutoReconnect(WebSocketCloseCodes.AUTH_TIMEOUT))
        assertTrue(WebSocketCloseCodes.shouldAutoReconnect(WebSocketCloseCodes.TOO_MANY_CLIENTS))

        assertTrue(WebSocketCloseCodes.requiresCredentialResetOnTokenAuth(WebSocketCloseCodes.AUTH_OR_PAIRING_FAILED))
        assertTrue(WebSocketCloseCodes.requiresCredentialResetOnTokenAuth(WebSocketCloseCodes.DEVICE_REVOKED))
        assertFalse(WebSocketCloseCodes.requiresCredentialResetOnTokenAuth(WebSocketCloseCodes.REPLACED_BY_NEW_SESSION))
    }
}

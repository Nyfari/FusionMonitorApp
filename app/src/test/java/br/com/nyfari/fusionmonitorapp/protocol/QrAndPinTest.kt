package br.com.nyfari.fusionmonitorapp.protocol

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class QrAndPinTest {

    private val sampleQrJson = """
        {"app":"nyfm","code":"qNeSRlyOPTNq7bIUuC5NEw","exp":1796010607382,
         "hosts":["192.168.0.30","DRAGON.local"],"name":"DRAGON","path":"/nyfm",
         "port":47800,"serverId":"af9cce06-09c0-4e93-9ab4-3696acd96c4e","v":1,
         "extraFutureField":true}
    """.trimIndent()

    @Test
    fun parseValidQr_preservesHostOrderAndRedactsCodeInToString() {
        val result = QrPayloadParser.parse(sampleQrJson, nowMs = 1796010600000L)
        assertTrue(result is QrParseResult.Valid)
        val payload = (result as QrParseResult.Valid).payload

        assertEquals(1, payload.version)
        assertEquals("nyfm", payload.app)
        assertEquals("DRAGON", payload.name)
        assertEquals("af9cce06-09c0-4e93-9ab4-3696acd96c4e", payload.serverId)
        assertEquals(listOf("192.168.0.30", "DRAGON.local"), payload.hosts)
        assertEquals(47800, payload.port)
        assertEquals("/nyfm", payload.path)
        assertEquals("qNeSRlyOPTNq7bIUuC5NEw", payload.code)
        assertFalse(payload.toString().contains("qNeSRlyOPTNq7bIUuC5NEw"))
    }

    @Test
    fun parseQr_detectsExpirationWrongAppAndUnsupportedVersion() {
        val expired = QrPayloadParser.parse(sampleQrJson, nowMs = 1796010607382L)
        assertTrue(expired is QrParseResult.Expired)

        val wrongApp = QrPayloadParser.parse(
            sampleQrJson.replace("\"nyfm\"", "\"other\""),
            nowMs = 1796010600000L
        )
        assertEquals(QrParseResult.WrongApp("other"), wrongApp)

        val futureVersion = QrPayloadParser.parse(
            sampleQrJson.replace("\"v\":1", "\"v\":2"),
            nowMs = 1796010600000L
        )
        assertEquals(QrParseResult.UnsupportedVersion(2), futureVersion)
    }

    @Test
    fun parseQr_rejectsMalformedInputs() {
        assertTrue(QrPayloadParser.parse("https://example.com") is QrParseResult.InvalidFormat)
        assertTrue(
            QrPayloadParser.parse(
                sampleQrJson.replace("[\"192.168.0.30\",\"DRAGON.local\"]", "[]"),
                nowMs = 1796010600000L
            ) is QrParseResult.InvalidFormat
        )
        assertTrue(
            QrPayloadParser.parse(
                sampleQrJson.replace("47800", "70000"),
                nowMs = 1796010600000L
            ) is QrParseResult.InvalidFormat
        )
    }

    @Test
    fun pinSanitizer_handlesSpacesLeadingZerosAndInvalidInput() {
        assertEquals("248913", PinSanitizer.normalize("248 913"))
        assertEquals("004219", PinSanitizer.normalize(" 004-219 "))
        assertEquals("000000", PinSanitizer.normalize("000000"))
        assertEquals("248 913", PinSanitizer.formatForDisplay("248913"))

        assertNull(PinSanitizer.normalize(null))
        assertNull(PinSanitizer.normalize(""))
        assertNull(PinSanitizer.normalize("12345"))
        assertNull(PinSanitizer.normalize("1234567"))
        assertNull(PinSanitizer.normalize("24891A"))
    }
}

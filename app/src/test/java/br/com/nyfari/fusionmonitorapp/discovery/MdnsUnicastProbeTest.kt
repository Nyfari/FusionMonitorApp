package br.com.nyfari.fusionmonitorapp.discovery

import br.com.nyfari.fusionmonitorapp.protocol.ProtocolConstants
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.nio.charset.Charset

class MdnsUnicastProbeTest {

    @Test
    fun buildQuPtrQuery_encodesStandardPtrQuestionWithQuBit0x8001() {
        val packet = MdnsUnicastProbe.buildQuPtrQuery(ProtocolConstants.MDNS_SERVICE_TYPE)

        // 12 (header) + 10 (_nyfusion) + 5 (_tcp) + 6 (local) + 1 (0x00) + 4 (QTYPE+QCLASS) = 38 bytes
        assertEquals(38, packet.size)
        // QDCOUNT = 1
        assertEquals(0, packet[4].toInt() and 0xFF)
        assertEquals(1, packet[5].toInt() and 0xFF)
        // QTYPE = PTR (12)
        assertEquals(0x00, packet[34].toInt() and 0xFF)
        assertEquals(0x0C, packet[35].toInt() and 0xFF)
        // QCLASS = IN + QU (0x8001)
        assertEquals(0x80, packet[36].toInt() and 0xFF)
        assertEquals(0x01, packet[37].toInt() and 0xFF)
    }

    @Test
    fun parseResponsePacket_decodesCompressedPtrSrvTxtAndA() {
        val out = ByteArrayOutputStream()
        // Header: ID=0, FLAGS=0x8400 (response + AA), QD=0, AN=1, NS=0, AR=3
        writeU16(out, 0x0000)
        writeU16(out, 0x8400)
        writeU16(out, 0)
        writeU16(out, 1)
        writeU16(out, 0)
        writeU16(out, 3)

        // Offset 12: _nyfusion._tcp.local.
        val serviceTypeOffset = out.size()
        writeName(out, "_nyfusion._tcp.local.")
        writeU16(out, 12) // PTR
        writeU16(out, 0x0001) // IN
        writeU32(out, 4500)
        // RDATA: "NyFusion Monitor (DRAGON)" + pointer to serviceTypeOffset
        val instanceLabel = "NyFusion Monitor (DRAGON)".toByteArray(UTF8)
        writeU16(out, 1 + instanceLabel.size + 2)
        val instanceNameOffset = out.size()
        out.write(instanceLabel.size)
        out.write(instanceLabel)
        writeCompressionPointer(out, serviceTypeOffset)

        // Additional 1: SRV for instanceNameOffset -> DRAGON.local.:47800
        writeCompressionPointer(out, instanceNameOffset)
        writeU16(out, 33) // SRV
        writeU16(out, 0x8001) // IN + cache flush
        writeU32(out, 120)
        val dragonBytes = encodeName("DRAGON.local.")
        writeU16(out, 6 + dragonBytes.size)
        writeU16(out, 0) // priority
        writeU16(out, 0) // weight
        writeU16(out, 47800) // port
        val hostNameOffset = out.size()
        out.write(dragonBytes)

        // Additional 2: TXT for instanceNameOffset
        val txtPairs = listOf(
            "app=nyfm",
            "ver=0.12.0 Alpha",
            "proto=1",
            "schema=1",
            "path=/nyfm",
            "id=ed3ec8af-8b77-4465-a675-787c4b717cc8",
            "name=DRAGON",
            "hosts=192.168.0.30"
        )
        val txtRdata = ByteArrayOutputStream()
        for (pair in txtPairs) {
            val b = pair.toByteArray(UTF8)
            txtRdata.write(b.size)
            txtRdata.write(b)
        }
        writeCompressionPointer(out, instanceNameOffset)
        writeU16(out, 16) // TXT
        writeU16(out, 0x8001)
        writeU32(out, 4500)
        val txtBytes = txtRdata.toByteArray()
        writeU16(out, txtBytes.size)
        out.write(txtBytes)

        // Additional 3: A for DRAGON.local. -> 192.168.0.30
        writeCompressionPointer(out, hostNameOffset)
        writeU16(out, 1) // A
        writeU16(out, 0x8001)
        writeU32(out, 60)
        writeU16(out, 4)
        out.write(byteArrayOf(192.toByte(), 168.toByte(), 0, 30))

        val packet = out.toByteArray()
        val parsed = MdnsUnicastProbe.parseResponsePacket(
            data = packet,
            length = packet.size,
            expectedServiceType = ProtocolConstants.MDNS_SERVICE_TYPE
        )

        assertEquals(1, parsed.size)
        val pc = parsed[0]
        assertEquals("DRAGON", pc.name)
        assertEquals("ed3ec8af-8b77-4465-a675-787c4b717cc8", pc.serverId)
        assertEquals(47800, pc.port)
        assertEquals("/nyfm", pc.path)
        assertEquals("0.12.0 Alpha", pc.desktopVersion)
        assertEquals("192.168.0.30", pc.primaryHost)
        assertTrue(pc.hosts.contains("DRAGON.local"))
    }

    @Test
    fun parseResponsePacket_handlesCyclicCompressionPointerSafely() {
        val malformed = byteArrayOf(
            0x00, 0x00, 0x84.toByte(), 0x00,
            0x00, 0x00, 0x00, 0x01, 0x00, 0x00, 0x00, 0x00,
            // Ponteiro apontando para si mesmo no offset 12 (0xC00C)
            0xC0.toByte(), 0x0C
        )
        val parsed = MdnsUnicastProbe.parseResponsePacket(
            data = malformed,
            length = malformed.size,
            expectedServiceType = ProtocolConstants.MDNS_SERVICE_TYPE
        )
        assertTrue(parsed.isEmpty())
    }

    private fun writeU16(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeU32(out: ByteArrayOutputStream, value: Int) {
        out.write((value ushr 24) and 0xFF)
        out.write((value ushr 16) and 0xFF)
        out.write((value ushr 8) and 0xFF)
        out.write(value and 0xFF)
    }

    private fun writeCompressionPointer(out: ByteArrayOutputStream, offset: Int) {
        writeU16(out, 0xC000 or (offset and 0x3FFF))
    }

    private fun encodeName(name: String): ByteArray {
        val out = ByteArrayOutputStream()
        writeName(out, name)
        return out.toByteArray()
    }

    private fun writeName(out: ByteArrayOutputStream, name: String) {
        for (label in name.trimEnd('.').split('.')) {
            val b = label.toByteArray(UTF8)
            out.write(b.size)
            out.write(b)
        }
        out.write(0)
    }

    companion object {
        private val UTF8: Charset = Charset.forName("UTF-8")
    }
}

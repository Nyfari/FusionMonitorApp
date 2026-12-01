package br.com.nyfari.fusionmonitorapp.discovery

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class MdnsRecordParserTest {

    @Test
    fun parse_prioritizesTxtHostsOverVirtualResolvedAddresses() {
        val parsed = MdnsRecordParser.parse(
            serviceName = "NyFusion Monitor (DRAGON)",
            port = 47800,
            txtRecords = mapOf(
                "app" to "nyfm",
                "ver" to "0.2.0",
                "proto" to "1",
                "schema" to "1",
                "path" to "/nyfm",
                "id" to "af9cce06-09c0-4e93-9ab4-3696acd96c4e",
                "name" to "DRAGON",
                "hosts" to "192.168.0.30, 8.8.8.8"
            ),
            resolvedAddresses = listOf("172.27.16.1", "192.168.0.30"),
            serverHostName = "DRAGON.local."
        )

        assertNotNull(parsed)
        assertEquals("DRAGON", parsed!!.name)
        assertEquals("af9cce06-09c0-4e93-9ab4-3696acd96c4e", parsed.serverId)
        assertEquals(47800, parsed.port)
        // 192.168.0.30 do TXT vem primeiro; 8.8.8.8 público é descartado; 172.27.16.1 e DRAGON.local vêm depois
        assertEquals(listOf("192.168.0.30", "172.27.16.1", "DRAGON.local"), parsed.hosts)
    }

    @Test
    fun parse_ignoresServicesWithoutAppNyfmOrMissingServerId() {
        val otherApp = MdnsRecordParser.parse(
            serviceName = "Other",
            port = 47800,
            txtRecords = mapOf("app" to "other", "id" to "srv-1", "hosts" to "192.168.0.30"),
            resolvedAddresses = emptyList()
        )
        assertNull(otherApp)

        val missingId = MdnsRecordParser.parse(
            serviceName = "NoId",
            port = 47800,
            txtRecords = mapOf("app" to "nyfm", "hosts" to "192.168.0.30"),
            resolvedAddresses = emptyList()
        )
        assertNull(missingId)
    }
}

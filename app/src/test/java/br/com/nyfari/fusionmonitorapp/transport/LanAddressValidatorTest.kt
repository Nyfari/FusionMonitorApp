package br.com.nyfari.fusionmonitorapp.transport

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LanAddressValidatorTest {

    @Test
    fun allowsAllProtocolSection2PrivateAndLocalRanges() {
        val allowed = listOf(
            "10.0.0.1",
            "10.255.255.254",
            "172.16.0.1",
            "172.31.255.254",
            "192.168.0.30",
            "192.168.1.254",
            "169.254.12.34",
            "127.0.0.1",
            "localhost",
            "DRAGON.local",
            "::1",
            "[::1]",
            "fe80::1",
            "fd12:3456:789a::1"
        )
        for (host in allowed) {
            assertTrue("Deveria aceitar host LAN: $host", LanAddressValidator.isAllowedHost(host))
        }
    }

    @Test
    fun rejectsPublicIpsPublicDomainsAndMalformedHosts() {
        val rejected = listOf(
            "",
            "   ",
            "8.8.8.8",
            "1.1.1.1",
            "172.15.0.1",
            "172.32.0.1",
            "192.169.0.1",
            "example.com",
            "evil.local/path",
            "user@192.168.0.30",
            "2001:4860:4860::8888",
            ".local"
        )
        for (host in rejected) {
            assertFalse("Deveria rejeitar host: $host", LanAddressValidator.isAllowedHost(host))
        }
    }

    @Test
    fun formatsIpv6WithBracketsForUri() {
        assertEquals("[fe80::1]", LanAddressValidator.formatHostForUri("fe80::1"))
        assertEquals("[fe80::1]", LanAddressValidator.formatHostForUri("fe80::1%wlan0"))
        assertEquals("[::1]", LanAddressValidator.formatHostForUri("[::1]"))
        assertEquals("192.168.0.30", LanAddressValidator.formatHostForUri("192.168.0.30"))
    }
}

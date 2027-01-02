package com.tw.downloader.data.nas

import org.junit.Assert.*
import org.junit.Test
import java.net.InetSocketAddress
import java.net.Proxy
import java.net.URI

class NasAddressTest {
    @Test fun onlyPrivateAddressesCountAsLan() {
        listOf("10.0.0.1", "172.16.0.1", "172.31.255.1", "192.168.1.10", "169.254.3.4", "127.0.0.1", "localhost", "[::1]")
            .forEach { assertTrue(it, isLanHost(it)) }
        listOf("8.8.8.8", "172.15.0.1", "172.32.0.1", "192.169.1.1", "nas.example.com", "192.168.1", "192.168.1.256", "010.1.1.1", "")
            .forEach { assertFalse(it, isLanHost(it)) }
    }

    @Test fun shortAddressShowsWhatAPersonWouldType() {
        fun short(text: String) = checkNotNull(nasServiceAddress(text)).shortAddress()
        assertEquals("192.168.1.10", short("192.168.1.10"))
        assertEquals("192.168.1.10:8080", short("http://192.168.1.10:8080/"))
        assertEquals("https://nas.example.com", short("https://nas.example.com"))
        assertEquals(checkNotNull(nasServiceAddress("192.168.1.10")), nasServiceAddress(short("192.168.1.10")))
    }

    @Test fun pairLinkIsAcceptedOnlyForTheLan() {
        val link = checkNotNull(parsePairLink("xtok://pair?h=192.168.1.10&p=2617&c=123456&tls=0"))
        assertEquals("http://192.168.1.10:2617/", link.address.toString())
        assertEquals("123456", link.code)
        assertFalse(link.toString().contains("123456"))
        assertEquals("https://nas.example.com:8443/",
            parsePairLink("xtok://pair?h=nas.example.com&p=8443&c=123456&tls=1")?.address.toString())
        listOf(
            null, "", "https://pair?h=192.168.1.10&p=2617&c=123456",
            "xtok://other?h=192.168.1.10&p=2617&c=123456",
            "xtok://pair/path?h=192.168.1.10&p=2617&c=123456",
            "xtok://pair?h=8.8.8.8&p=2617&c=123456&tls=0",
            "xtok://pair?h=nas.example.com&p=2617&c=123456&tls=0",
            "xtok://pair?h=192.168.1.10&h=8.8.8.8&p=2617&c=123456",
            "xtok://pair?h=192.168.1.10%40evil.example&p=2617&c=123456",
            "xtok://pair?h=192.168.1.10&p=0&c=123456",
            "xtok://pair?h=192.168.1.10&p=2617&c=12345",
            "xtok://pair?h=192.168.1.10&p=2617&c=12345a",
        ).forEach { assertNull("$it", parsePairLink(it)) }
    }

    @Test fun scanStaysInsideTheOwnSmallNetwork() {
        val wide = lanCandidates("192.168.1.77", 16)
        assertEquals(253, wide.size)
        assertTrue(wide.all { it.startsWith("192.168.1.") })
        assertFalse("192.168.1.77" in wide)
        assertEquals(listOf("192.168.1.65", "192.168.1.67", "192.168.1.68", "192.168.1.69", "192.168.1.70"), lanCandidates("192.168.1.66", 29))
        assertTrue(lanCandidates("100.64.0.5", 24).isEmpty())
        assertTrue(lanCandidates("8.8.8.8", 24).isEmpty())
        assertTrue(lanCandidates("192.168.1.2", 32).isEmpty())
    }

    @Test fun theNasIsNeverReachedThroughThePhoneProxy() {
        val proxy = Proxy(Proxy.Type.HTTP, InetSocketAddress.createUnresolved("proxy.invalid", 7890))
        val selector = LanDirectSelector(proxy)
        assertEquals(listOf(Proxy.NO_PROXY), selector.select(URI("http://192.168.1.10:2617/api/xtok/library")))
        assertEquals(listOf(proxy), selector.select(URI("https://pektino.com/")))
        assertEquals(selector, LanDirectSelector(proxy))
        assertNotEquals(selector, LanDirectSelector())
    }
}

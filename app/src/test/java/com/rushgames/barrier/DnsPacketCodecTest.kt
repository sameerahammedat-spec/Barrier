package com.rushgames.barrier

import com.rushgames.barrier.service.DnsPacketCodec
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DnsPacketCodecTest {

    @Test
    fun parsesIpv4UdpDnsQueryAndDomain() {
        val packet = queryPacket("www.example.com")
        val parsed = DnsPacketCodec.parseIpv4UdpDnsQuery(packet, packet.size)
        assertNotNull(parsed)
        assertEquals("www.example.com", parsed?.domain)
        assertEquals(53000, parsed?.sourcePort)
        assertEquals(53, parsed?.destinationPort)
    }

    @Test
    fun buildsNxdomainResponseWithReversedAddressesAndPorts() {
        val queryPacket = queryPacket("blocked.example")
        val query = DnsPacketCodec.parseIpv4UdpDnsQuery(queryPacket, queryPacket.size)!!
        val response = DnsPacketCodec.buildNxDomainResponse(query)

        assertEquals(0x45, response[0].toInt() and 0xff)
        assertEquals(53, u16(response, 20))
        assertEquals(53000, u16(response, 22))
        assertTrue((u16(response, 30) and 0x8000) != 0)
        assertEquals(3, u16(response, 30) and 0x000f)
    }

    @Test
    fun rejectsNonDnsAndMalformedPackets() {
        val packet = queryPacket("example.com")
        packet[23] = 6 // TCP
        assertNull(DnsPacketCodec.parseIpv4UdpDnsQuery(packet, packet.size))
        assertNull(DnsPacketCodec.parseIpv4UdpDnsQuery(byteArrayOf(1, 2, 3), 3))
    }

    private fun queryPacket(domain: String): ByteArray {
        val labels = domain.split('.').flatMap { label ->
            listOf(label.length.toByte()) + label.toByteArray(Charsets.US_ASCII).toList()
        } + 0.toByte()
        val dns = ByteArray(12 + labels.size + 4)
        dns[0] = 0x12
        dns[1] = 0x34
        dns[2] = 0x01
        dns[5] = 0x01 // one question
        labels.toByteArray().copyInto(dns, 12)
        val questionEnd = 12 + labels.size
        dns[questionEnd + 1] = 1 // A
        dns[questionEnd + 3] = 1 // IN

        val packet = ByteArray(20 + 8 + dns.size)
        packet[0] = 0x45
        packet[2] = (packet.size ushr 8).toByte()
        packet[3] = packet.size.toByte()
        packet[8] = 64
        packet[9] = 17
        packet[12] = 10
        packet[15] = 2
        packet[16] = 10
        packet[19] = 1
        packet[20] = 0xcf.toByte()
        packet[21] = 0x08
        packet[22] = 0
        packet[23] = 53
        packet[24] = ((8 + dns.size) ushr 8).toByte()
        packet[25] = (8 + dns.size).toByte()
        dns.copyInto(packet, 28)
        return packet
    }

    private fun u16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)
}

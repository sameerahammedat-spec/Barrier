package com.rushgames.barrier.service


/**
 * Minimal IPv4/UDP DNS packet codec for the DNS-only VPN route.
 * Non-IPv4, fragmented, non-UDP and malformed packets are rejected.
 */
internal object DnsPacketCodec {

    data class Query(
        val sourceAddress: ByteArray,
        val destinationAddress: ByteArray,
        val sourcePort: Int,
        val destinationPort: Int,
        val dnsPayload: ByteArray,
        val domain: String
    )

    fun parseIpv4UdpDnsQuery(packet: ByteArray, length: Int): Query? {
        if (length < 28 || length > packet.size || packet[0].toInt().ushr(4) != 4) return null
        val ipHeaderLength = (packet[0].toInt() and 0x0f) * 4
        if (ipHeaderLength < 20 || length < ipHeaderLength + 8) return null
        if ((packet[9].toInt() and 0xff) != 17) return null // UDP only

        val totalLength = readU16(packet, 2)
        if (totalLength < ipHeaderLength + 8 || totalLength > length) return null
        val fragmentField = readU16(packet, 6)
        if ((fragmentField and 0x3fff) != 0) return null

        val udpOffset = ipHeaderLength
        val sourcePort = readU16(packet, udpOffset)
        val destinationPort = readU16(packet, udpOffset + 2)
        if (destinationPort != 53) return null
        val udpLength = readU16(packet, udpOffset + 4)
        if (udpLength < 8 || udpOffset + udpLength > totalLength) return null

        val dnsPayload = packet.copyOfRange(udpOffset + 8, udpOffset + udpLength)
        if (dnsPayload.size < 12 || (readU16(dnsPayload, 2) and 0x8000) != 0) return null
        val domain = parseQuestionName(dnsPayload) ?: return null
        return Query(
            sourceAddress = packet.copyOfRange(12, 16),
            destinationAddress = packet.copyOfRange(16, 20),
            sourcePort = sourcePort,
            destinationPort = destinationPort,
            dnsPayload = dnsPayload,
            domain = domain
        )
    }

    fun buildNxDomainResponse(query: Query): ByteArray {
        val response = query.dnsPayload.copyOf()
        if (response.size < 12) return response
        val originalFlags = readU16(response, 2)
        writeU16(response, 2, originalFlags or 0x8083) // QR + RA + NXDOMAIN
        writeU16(response, 6, 0) // ANCOUNT
        writeU16(response, 8, 0) // NSCOUNT
        // Keep the query's OPT additional record (if present) in the NXDOMAIN response.
        return buildIpv4UdpPacket(query, response)
    }

    fun buildForwardedResponse(query: Query, dnsResponse: ByteArray): ByteArray =
        buildIpv4UdpPacket(query, dnsResponse)

    private fun buildIpv4UdpPacket(query: Query, dnsPayload: ByteArray): ByteArray {
        val udpLength = 8 + dnsPayload.size
        val totalLength = 20 + udpLength
        require(totalLength <= 65_535)

        val packet = ByteArray(totalLength)
        packet[0] = 0x45
        packet[1] = 0
        writeU16(packet, 2, totalLength)
        writeU16(packet, 4, 0)
        writeU16(packet, 6, 0x4000) // Don't fragment
        packet[8] = 64
        packet[9] = 17
        query.destinationAddress.copyInto(packet, 12)
        query.sourceAddress.copyInto(packet, 16)
        writeU16(packet, 10, checksum(packet, 0, 20))

        writeU16(packet, 20, query.destinationPort)
        writeU16(packet, 22, query.sourcePort)
        writeU16(packet, 24, udpLength)
        writeU16(packet, 26, 0) // Valid for IPv4 UDP
        dnsPayload.copyInto(packet, 28)
        return packet
    }

    private fun parseQuestionName(dns: ByteArray): String? {
        if (dns.size < 17 || readU16(dns, 4) < 1) return null
        var offset = 12
        val labels = ArrayList<String>()
        var totalLength = 0
        while (offset < dns.size) {
            val labelLength = dns[offset++].toInt() and 0xff
            if (labelLength == 0) break
            if (labelLength > 63 || offset + labelLength > dns.size) return null
            // Compression pointers are not valid in the QNAME of a standard query.
            if ((labelLength and 0xc0) != 0) return null
            val label = dns.copyOfRange(offset, offset + labelLength)
                .toString(Charsets.US_ASCII)
            if (label.any { it !in ' '..'~' }) return null
            labels.add(label)
            totalLength += labelLength + 1
            if (totalLength > 254) return null
            offset += labelLength
        }
        if (labels.isEmpty() || offset + 4 > dns.size) return null
        return labels.joinToString(".").trimEnd('.')
            .takeIf { it.isNotBlank() }
    }

    private fun checksum(bytes: ByteArray, offset: Int, length: Int): Int {
        var sum = 0L
        var index = offset
        val end = offset + length
        while (index + 1 < end) {
            sum += ((bytes[index].toInt() and 0xff) shl 8) or
                (bytes[index + 1].toInt() and 0xff)
            index += 2
        }
        if (index < end) sum += (bytes[index].toInt() and 0xff) shl 8
        while ((sum shr 16) != 0L) sum = (sum and 0xffff) + (sum shr 16)
        return sum.inv().toInt() and 0xffff
    }

    private fun readU16(bytes: ByteArray, offset: Int): Int =
        ((bytes[offset].toInt() and 0xff) shl 8) or (bytes[offset + 1].toInt() and 0xff)

    private fun writeU16(bytes: ByteArray, offset: Int, value: Int) {
        bytes[offset] = (value ushr 8).toByte()
        bytes[offset + 1] = value.toByte()
    }
}

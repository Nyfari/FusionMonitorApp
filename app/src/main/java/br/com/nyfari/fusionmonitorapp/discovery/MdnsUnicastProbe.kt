package br.com.nyfari.fusionmonitorapp.discovery

import java.io.ByteArrayOutputStream
import java.net.DatagramPacket
import java.net.InetAddress
import java.net.MulticastSocket
import java.net.SocketTimeoutException
import java.nio.charset.Charset
import java.util.Locale

/**
 * Consulta ativa mDNS one-shot com bit QU (`0x8001`, resposta unicast — RFC 6762 §5.4/§5.5).
 *
 * Motivação: o `JmDNS` envia exclusivamente consultas QM (`0x0001`, resposta multicast). Em redes
 * com roteadores que filtram multicast Wi-Fi ou quando o Windows `dnscache` (`DnsServiceRegister`)
 * responde apenas a consultas QU/unicast, o `JmDNS` fica sem receber pacotes mesmo com o PC ativo.
 *
 * Ao consultar de uma porta UDP efêmera com `TTL = 255` e classe `0x8001` para `224.0.0.251:5353`,
 * o Windows responde diretamente em unicast com todos os registros (PTR, SRV, TXT, A, AAAA),
 * funcionando uniformemente do Android 4.2.2 (API 17) ao Android 16 (API 36).
 */
internal object MdnsUnicastProbe {

    private const val MDNS_GROUP_IPV4 = "224.0.0.251"
    private const val MDNS_PORT = 5353
    private const val MDNS_TTL = 255

    private const val TYPE_A = 1
    private const val TYPE_PTR = 12
    private const val TYPE_TXT = 16
    private const val TYPE_AAAA = 28
    private const val TYPE_SRV = 33
    private const val CLASS_IN = 1
    private const val CLASS_IN_QU = 0x8001
    private const val MAX_COMPRESSION_JUMPS = 32

    private val UTF8: Charset = Charset.forName("UTF-8")

    /**
     * Monta um datagrama DNS de consulta PTR para [serviceType] com bit QU (`0x8001`).
     */
    fun buildQuPtrQuery(serviceType: String): ByteArray {
        val out = ByteArrayOutputStream(64)
        // Cabeçalho DNS (12 bytes): ID=0, FLAGS=0, QDCOUNT=1, ANCOUNT=0, NSCOUNT=0, ARCOUNT=0
        out.write(0); out.write(0)
        out.write(0); out.write(0)
        out.write(0); out.write(1)
        out.write(0); out.write(0)
        out.write(0); out.write(0)
        out.write(0); out.write(0)

        // QNAME
        val trimmed = serviceType.trim().trimEnd('.')
        for (label in trimmed.split('.')) {
            if (label.isEmpty()) continue
            val bytes = label.toByteArray(UTF8)
            out.write(bytes.size and 0x3F)
            out.write(bytes)
        }
        out.write(0)

        // QTYPE = PTR (12)
        out.write((TYPE_PTR ushr 8) and 0xFF)
        out.write(TYPE_PTR and 0xFF)
        // QCLASS = IN + QU (0x8001)
        out.write((CLASS_IN_QU ushr 8) and 0xFF)
        out.write(CLASS_IN_QU and 0xFF)
        return out.toByteArray()
    }

    /**
     * Envia a consulta QU para `224.0.0.251:5353` a partir de uma porta efêmera e coleta
     * respostas unicast durante [timeoutMs] milissegundos.
     */
    fun query(
        serviceType: String,
        bindAddress: InetAddress? = null,
        timeoutMs: Int = 1_500
    ): List<DiscoveredPc> {
        val queryBytes = buildQuPtrQuery(serviceType)
        val group = InetAddress.getByName(MDNS_GROUP_IPV4)
        val results = LinkedHashMap<String, DiscoveredPc>()

        var socket: MulticastSocket? = null
        try {
            socket = MulticastSocket()
            socket.timeToLive = MDNS_TTL
            if (bindAddress != null) {
                try {
                    @Suppress("DEPRECATION")
                    socket.setInterface(bindAddress)
                } catch (_: Exception) {
                    // Alguns aparelhos rejeitam setInterface; segue com rota padrão do SO
                }
            }

            val sendPacket = DatagramPacket(queryBytes, queryBytes.size, group, MDNS_PORT)
            socket.send(sendPacket)

            val buffer = ByteArray(4096)
            val deadline = System.currentTimeMillis() + timeoutMs.coerceAtLeast(300)
            var resent = false
            var firstReplyAt = 0L

            while (true) {
                val now = System.currentTimeMillis()
                val remaining = (deadline - now).toInt()
                if (remaining <= 0) break
                // Após receber a primeira resposta, aguarda mais 350 ms para eventuais outros PCs
                if (firstReplyAt > 0L && now - firstReplyAt >= 350L) break

                val waitMs = if (!resent && firstReplyAt == 0L) {
                    minOf(remaining, 400)
                } else {
                    minOf(remaining, 350)
                }
                socket.soTimeout = waitMs.coerceAtLeast(50)

                val recvPacket = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(recvPacket)
                    val parsed = parseResponsePacket(
                        data = recvPacket.data,
                        length = recvPacket.length,
                        expectedServiceType = serviceType,
                        fallbackSenderIp = recvPacket.address?.hostAddress
                    )
                    if (parsed.isNotEmpty()) {
                        if (firstReplyAt == 0L) firstReplyAt = System.currentTimeMillis()
                        for (pc in parsed) {
                            results[pc.serverId] = pc
                        }
                    }
                } catch (_: SocketTimeoutException) {
                    if (!resent && firstReplyAt == 0L) {
                        resent = true
                        try {
                            socket.send(sendPacket)
                        } catch (_: Exception) {
                            break
                        }
                    }
                }
            }
        } finally {
            try {
                socket?.close()
            } catch (_: Exception) {
                // ignora erro ao fechar socket
            }
        }
        return results.values.toList()
    }

    /**
     * Interpreta uma resposta DNS/mDNS (RFC 1035 / RFC 6762) extraindo registros PTR, SRV, TXT,
     * A e AAAA e delegando a montagem final para [MdnsRecordParser.parse].
     */
    fun parseResponsePacket(
        data: ByteArray,
        length: Int,
        expectedServiceType: String,
        fallbackSenderIp: String? = null
    ): List<DiscoveredPc> {
        if (length < 12 || length > data.size) return emptyList()
        val flags = readU16(data, 2)
        // QR (bit 15) == 1 indica resposta DNS
        if ((flags and 0x8000) == 0) return emptyList()

        val qdCount = readU16(data, 4)
        val anCount = readU16(data, 6)
        val nsCount = readU16(data, 8)
        val arCount = readU16(data, 10)

        var offset = 12
        // Pula seção de perguntas (QD)
        for (i in 0 until qdCount) {
            val next = skipName(data, offset, length) ?: return emptyList()
            if (next + 4 > length) return emptyList()
            offset = next + 4
        }

        val normalizedType = expectedServiceType.trim().trimEnd('.').lowercase(Locale.ROOT)
        val ptrTargets = LinkedHashSet<String>()
        val srvByInstance = LinkedHashMap<String, SrvData>()
        val txtByInstance = LinkedHashMap<String, MutableMap<String, String>>()
        val addrsByHost = LinkedHashMap<String, MutableList<String>>()

        val totalRecords = anCount + nsCount + arCount
        for (i in 0 until totalRecords) {
            if (offset >= length) break
            val nameResult = readName(data, offset, length) ?: break
            val rrName = nameResult.name.trimEnd('.')
            val rrKey = rrName.lowercase(Locale.ROOT)
            val headerPos = nameResult.nextOffset
            if (headerPos + 10 > length) break

            val rrType = readU16(data, headerPos)
            val rrClass = readU16(data, headerPos + 2) and 0x7FFF
            val rdLength = readU16(data, headerPos + 8)
            val rdataStart = headerPos + 10
            val rdataEnd = rdataStart + rdLength
            if (rdataEnd > length) break

            if (rrClass == CLASS_IN) {
                when (rrType) {
                    TYPE_PTR -> {
                        if (rrKey == normalizedType) {
                            val target = readName(data, rdataStart, length)?.name?.trimEnd('.')
                            if (!target.isNullOrEmpty()) {
                                ptrTargets.add(target)
                            }
                        }
                    }

                    TYPE_SRV -> {
                        if (rdLength >= 6) {
                            val port = readU16(data, rdataStart + 4)
                            val targetHost = readName(data, rdataStart + 6, length)?.name?.trimEnd('.').orEmpty()
                            srvByInstance[rrKey] = SrvData(
                                originalInstanceName = rrName,
                                port = port,
                                targetHost = targetHost
                            )
                        }
                    }

                    TYPE_TXT -> {
                        val map = txtByInstance.getOrPut(rrKey) { LinkedHashMap() }
                        parseTxtRdata(data, rdataStart, rdataEnd, map)
                    }

                    TYPE_A -> {
                        if (rdLength == 4) {
                            val ipBytes = data.copyOfRange(rdataStart, rdataEnd)
                            val hostAddr = try {
                                InetAddress.getByAddress(ipBytes).hostAddress
                            } catch (_: Exception) {
                                null
                            }
                            if (!hostAddr.isNullOrEmpty()) {
                                addrsByHost.getOrPut(rrKey) { ArrayList() }.add(hostAddr)
                            }
                        }
                    }

                    TYPE_AAAA -> {
                        if (rdLength == 16) {
                            val ipBytes = data.copyOfRange(rdataStart, rdataEnd)
                            val hostAddr = try {
                                InetAddress.getByAddress(ipBytes).hostAddress
                            } catch (_: Exception) {
                                null
                            }
                            if (!hostAddr.isNullOrEmpty()) {
                                addrsByHost.getOrPut(rrKey) { ArrayList() }.add(hostAddr)
                            }
                        }
                    }
                }
            }
            offset = rdataEnd
        }

        // Caso algum responder envie SRV+TXT sem PTR explícito, ainda considera SRVs do tipo esperado
        val suffix = ".$normalizedType"
        val candidateInstances = LinkedHashSet<String>()
        candidateInstances.addAll(ptrTargets)
        for ((key, srv) in srvByInstance) {
            if (key.endsWith(suffix)) {
                candidateInstances.add(srv.originalInstanceName)
            }
        }

        val discovered = ArrayList<DiscoveredPc>()
        for (instanceFqdn in candidateInstances) {
            val instanceKey = instanceFqdn.lowercase(Locale.ROOT)
            val srv = srvByInstance[instanceKey] ?: continue
            val txt = txtByInstance[instanceKey] ?: emptyMap()
            val targetHostKey = srv.targetHost.lowercase(Locale.ROOT)
            val resolved = ArrayList<String>()
            addrsByHost[targetHostKey]?.let { resolved.addAll(it) }
            if (resolved.isEmpty() && !fallbackSenderIp.isNullOrBlank()) {
                resolved.add(fallbackSenderIp)
            }

            val serviceName = if (instanceKey.endsWith(suffix) && instanceFqdn.length > suffix.length) {
                instanceFqdn.substring(0, instanceFqdn.length - suffix.length)
            } else {
                instanceFqdn
            }

            val parsed = MdnsRecordParser.parse(
                serviceName = serviceName,
                port = srv.port,
                txtRecords = txt,
                resolvedAddresses = resolved,
                serverHostName = srv.targetHost
            )
            if (parsed != null) {
                discovered.add(parsed)
            }
        }

        return discovered
    }

    private fun parseTxtRdata(data: ByteArray, start: Int, end: Int, out: MutableMap<String, String>) {
        var pos = start
        while (pos < end) {
            val segLen = data[pos].toInt() and 0xFF
            pos++
            if (segLen == 0) continue
            if (pos + segLen > end) break
            val entry = String(data, pos, segLen, UTF8)
            pos += segLen
            val eqIdx = entry.indexOf('=')
            if (eqIdx > 0) {
                val key = entry.substring(0, eqIdx)
                val value = entry.substring(eqIdx + 1)
                out[key] = value
            }
        }
    }

    private data class NameResult(val name: String, val nextOffset: Int)
    private data class SrvData(val originalInstanceName: String, val port: Int, val targetHost: String)

    private fun skipName(data: ByteArray, startOffset: Int, length: Int): Int? {
        var pos = startOffset
        var steps = 0
        while (pos < length && steps < 128) {
            val len = data[pos].toInt() and 0xFF
            when {
                len == 0 -> return pos + 1
                (len and 0xC0) == 0xC0 -> {
                    if (pos + 1 >= length) return null
                    return pos + 2
                }
                (len and 0xC0) != 0 -> return null
                else -> {
                    pos += 1 + len
                    if (pos > length) return null
                }
            }
            steps++
        }
        return null
    }

    private fun readName(data: ByteArray, startOffset: Int, length: Int): NameResult? {
        val sb = StringBuilder()
        var pos = startOffset
        var endOffset = -1
        var jumps = 0

        while (pos < length) {
            val len = data[pos].toInt() and 0xFF
            when {
                len == 0 -> {
                    if (endOffset == -1) endOffset = pos + 1
                    return NameResult(sb.toString(), endOffset)
                }
                (len and 0xC0) == 0xC0 -> {
                    if (pos + 1 >= length) return null
                    if (endOffset == -1) endOffset = pos + 2
                    val ptr = ((len and 0x3F) shl 8) or (data[pos + 1].toInt() and 0xFF)
                    if (ptr >= length) return null
                    pos = ptr
                    jumps++
                    if (jumps > MAX_COMPRESSION_JUMPS) return null
                }
                (len and 0xC0) != 0 -> return null
                else -> {
                    pos++
                    if (pos + len > length) return null
                    if (sb.isNotEmpty()) sb.append('.')
                    sb.append(String(data, pos, len, UTF8))
                    pos += len
                }
            }
        }
        return null
    }

    private fun readU16(data: ByteArray, offset: Int): Int =
        ((data[offset].toInt() and 0xFF) shl 8) or (data[offset + 1].toInt() and 0xFF)
}

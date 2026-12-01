package br.com.nyfari.fusionmonitorapp.discovery

import android.content.Context
import android.net.wifi.WifiManager
import android.util.Log
import br.com.nyfari.fusionmonitorapp.protocol.ProtocolConstants
import br.com.nyfari.fusionmonitorapp.transport.LanAddressValidator
import java.net.Inet4Address
import java.net.InetAddress
import java.net.NetworkInterface
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import javax.jmdns.JmDNS
import javax.jmdns.ServiceEvent
import javax.jmdns.ServiceInfo
import javax.jmdns.ServiceListener

/**
 * Cliente mDNS/DNS-SD híbrido (`MdnsUnicastProbe` QU + `JmDNS` + `WifiManager.MulticastLock`)
 * para descobrir PCs anunciando `_nyfusion._tcp.local.` do Android 4.2 (API 17) até API 36.
 *
 * A consulta QU (`0x8001`, resposta unicast) garante descoberta rápida mesmo quando o Windows
 * ou o roteador Wi-Fi não entrega respostas multicast QM para o `JmDNS`.
 */
class MdnsDiscoveryClient(
    context: Context,
    private val onDevicesUpdated: (List<DiscoveredPc>) -> Unit
) {
    private val appContext = context.applicationContext
    private val running = AtomicBoolean(false)
    private val discoveredByServerId = ConcurrentHashMap<String, DiscoveredPc>()
    private val serviceNameToServerId = ConcurrentHashMap<String, String>()

    @Volatile
    private var jmdns: JmDNS? = null

    @Volatile
    private var multicastLock: WifiManager.MulticastLock? = null

    @Volatile
    private var periodicThread: Thread? = null

    fun start() {
        if (!running.compareAndSet(false, true)) return
        Thread({
            try {
                acquireMulticastLock()
                val bindAddress = findLocalWifiIpv4Address()
                Log.d(TAG, "Iniciando descoberta mDNS (bind=${bindAddress?.hostAddress ?: "auto"})…")

                // 1. Dispara consulta QU (resposta unicast, RFC 6762 §5.5) imediatamente — não depende
                //    do roteador entregar respostas multicast QM nem espera o probing inicial do JmDNS.
                runUnicastProbe(bindAddress)

                if (!running.get()) {
                    releaseMulticastLock()
                    return@Thread
                }

                // 2. Mantém varredura periódica QU unicast enquanto a tela estiver ativa para detectar
                //    PCs/Macs abertos depois do app sem exigir clique manual em "Buscar LAN"
                startPeriodicUnicastProbe()

                // 3. Inicia JmDNS em paralelo para escutar anúncios espontâneos e remoções de serviço
                val instance = if (bindAddress != null) {
                    JmDNS.create(bindAddress, "nyfusion-mobile")
                } else {
                    JmDNS.create()
                }
                if (!running.get()) {
                    safeClose(instance)
                    releaseMulticastLock()
                    return@Thread
                }
                jmdns = instance
                instance.addServiceListener(ProtocolConstants.MDNS_SERVICE_TYPE, serviceListener)
                val existing = instance.list(ProtocolConstants.MDNS_SERVICE_TYPE, 2000)
                for (info in existing) {
                    handleResolved(info)
                }
            } catch (t: Throwable) {
                Log.w(TAG, "Erro na descoberta mDNS: ${t.javaClass.simpleName}: ${t.message}", t)
            }
        }, "nyfm-mdns-start").start()
    }

    fun refresh() {
        if (!running.get()) {
            start()
            return
        }
        Thread({
            try {
                val bindAddress = findLocalWifiIpv4Address()
                runUnicastProbe(bindAddress)
                val instance = jmdns
                if (instance != null) {
                    val infos = instance.list(ProtocolConstants.MDNS_SERVICE_TYPE, 2000)
                    for (info in infos) {
                        handleResolved(info)
                    }
                }
                emitSnapshot()
            } catch (t: Throwable) {
                Log.w(TAG, "Erro ao atualizar descoberta mDNS: ${t.javaClass.simpleName}: ${t.message}")
            }
        }, "nyfm-mdns-refresh").start()
    }

    fun stop() {
        if (!running.compareAndSet(true, false)) return
        periodicThread?.interrupt()
        periodicThread = null
        val instance = jmdns
        jmdns = null
        Thread({
            if (instance != null) {
                try {
                    instance.removeServiceListener(ProtocolConstants.MDNS_SERVICE_TYPE, serviceListener)
                } catch (_: Throwable) {
                    // ignora
                }
                safeClose(instance)
            }
            releaseMulticastLock()
        }, "nyfm-mdns-stop").start()
    }

    private val serviceListener = object : ServiceListener {
        override fun serviceAdded(event: ServiceEvent) {
            jmdns?.requestServiceInfo(event.type, event.name, true, 2500)
        }

        override fun serviceRemoved(event: ServiceEvent) {
            val serverId = serviceNameToServerId.remove(event.name)
            if (serverId != null) {
                discoveredByServerId.remove(serverId)
                emitSnapshot()
            }
        }

        override fun serviceResolved(event: ServiceEvent) {
            val info = event.info ?: return
            handleResolved(info)
        }
    }

    private fun handleResolved(info: ServiceInfo) {
        val txt = HashMap<String, String>()
        val names = info.propertyNames
        while (names.hasMoreElements()) {
            val key = names.nextElement()
            val value = info.getPropertyString(key)
            if (value != null) {
                txt[key] = value
            }
        }

        val addresses = info.inet4Addresses.mapNotNull { it.hostAddress } +
            info.inet6Addresses.mapNotNull { it.hostAddress }

        val parsed = MdnsRecordParser.parse(
            serviceName = info.name,
            port = info.port,
            txtRecords = txt,
            resolvedAddresses = addresses,
            serverHostName = info.server
        ) ?: return

        Log.d(
            TAG,
            "PC descoberto (JmDNS): name=${parsed.name} port=${parsed.port} hosts=${parsed.hosts} txtHosts='${txt["hosts"]}' resolved=$addresses"
        )

        serviceNameToServerId[info.name] = parsed.serverId
        discoveredByServerId[parsed.serverId] = parsed
        emitSnapshot()
    }

    private fun startPeriodicUnicastProbe() {
        periodicThread?.interrupt()
        val thread = Thread({
            while (running.get() && !Thread.currentThread().isInterrupted) {
                try {
                    Thread.sleep(PERIODIC_PROBE_INTERVAL_MS)
                } catch (_: InterruptedException) {
                    break
                }
                if (!running.get()) break
                runUnicastProbe(findLocalWifiIpv4Address())
            }
        }, "nyfm-mdns-periodic").apply { isDaemon = true }
        periodicThread = thread
        thread.start()
    }

    private fun runUnicastProbe(bindAddress: InetAddress?) {
        try {
            val found = MdnsUnicastProbe.query(
                serviceType = ProtocolConstants.MDNS_SERVICE_TYPE,
                bindAddress = bindAddress,
                timeoutMs = 1_500
            )
            if (found.isNotEmpty()) {
                for (pc in found) {
                    Log.d(
                        TAG,
                        "PC descoberto (QU unicast): name=${pc.name} port=${pc.port} hosts=${pc.hosts} serverId=${pc.serverId}"
                    )
                    discoveredByServerId[pc.serverId] = pc
                }
                emitSnapshot()
            } else {
                Log.d(TAG, "Consulta QU unicast concluída sem respostas para ${ProtocolConstants.MDNS_SERVICE_TYPE}")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Falha na consulta QU unicast mDNS: ${t.javaClass.simpleName}: ${t.message}")
        }
    }

    private fun emitSnapshot() {
        val sorted = discoveredByServerId.values.sortedBy { it.name.lowercase(Locale.ROOT) }
        onDevicesUpdated(sorted)
    }

    private fun acquireMulticastLock() {
        try {
            val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager ?: return
            val lock = wifiManager.createMulticastLock("nyfusion-mdns-lock").apply {
                setReferenceCounted(false)
                acquire()
            }
            multicastLock = lock
        } catch (_: Throwable) {
            // alguns emuladores ou aparelhos restringem MulticastLock
        }
    }

    private fun releaseMulticastLock() {
        try {
            val lock = multicastLock
            multicastLock = null
            if (lock != null && lock.isHeld) {
                lock.release()
            }
        } catch (_: Throwable) {
            // ignora
        }
    }

    private fun safeClose(instance: JmDNS) {
        try {
            instance.close()
        } catch (_: Throwable) {
            // ignora
        }
    }

    @Suppress("DEPRECATION")
    private fun findLocalWifiIpv4Address(): InetAddress? {
        // 1. Prioriza o IPv4 da interface Wi-Fi ativa informada pelo WifiManager
        try {
            val wifiManager = appContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
            val ipInt = wifiManager?.connectionInfo?.ipAddress ?: 0
            if (ipInt != 0) {
                val bytes = byteArrayOf(
                    (ipInt and 0xFF).toByte(),
                    ((ipInt ushr 8) and 0xFF).toByte(),
                    ((ipInt ushr 16) and 0xFF).toByte(),
                    ((ipInt ushr 24) and 0xFF).toByte()
                )
                val addr = InetAddress.getByAddress(bytes)
                if (addr is Inet4Address && !addr.isLoopbackAddress && LanAddressValidator.isAllowedAddress(addr)) {
                    return addr
                }
            }
        } catch (_: Throwable) {
            // fallback para varredura de NetworkInterface
        }

        // 2. Fallback por NetworkInterface: prefere explicitamente wlan*/eth*/en* com multicast,
        //    evitando interfaces celulares (rmnet/ccmni) e VPN (tun/ppp)
        return try {
            val interfaces = NetworkInterface.getNetworkInterfaces() ?: return null
            var fallbackAddr: InetAddress? = null
            while (interfaces.hasMoreElements()) {
                val nif = interfaces.nextElement()
                if (!nif.isUp || nif.isLoopback || nif.isVirtual) continue
                val name = nif.name.orEmpty().lowercase(Locale.ROOT)
                if (name.startsWith("rmnet") || name.startsWith("ccmni") ||
                    name.startsWith("tun") || name.startsWith("ppp") || name.startsWith("dummy")
                ) {
                    continue
                }
                val isPreferredLan = name.startsWith("wlan") || name.startsWith("eth") || name.startsWith("en")
                val addrs = nif.inetAddresses
                while (addrs.hasMoreElements()) {
                    val addr = addrs.nextElement()
                    if (addr is Inet4Address && !addr.isLoopbackAddress && LanAddressValidator.isAllowedAddress(addr)) {
                        if (isPreferredLan) return addr
                        if (fallbackAddr == null) fallbackAddr = addr
                    }
                }
            }
            fallbackAddr
        } catch (_: Throwable) {
            null
        }
    }

    companion object {
        private const val TAG = "NyFusionMdns"
        private const val PERIODIC_PROBE_INTERVAL_MS = 5_000L
    }
}

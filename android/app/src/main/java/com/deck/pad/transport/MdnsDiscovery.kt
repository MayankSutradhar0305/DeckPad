package com.deck.pad.transport

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import java.net.Inet4Address
import java.net.NetworkInterface

data class DiscoveredHost(
    val serviceName: String,
    val hostName: String,
    val serverId: String,
    val ip: String,
    val tcpPort: Int,
    val udpPort: Int
)

/**
 * mDNS (_deckpad._tcp.) browser via NsdManager (API 16+) plus USB RNDIS tethering IP helper.
 */
class MdnsDiscovery(context: Context) {
    private val nsd = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
    private var discoveryListener: NsdManager.DiscoveryListener? = null
    private val hosts = LinkedHashMap<String, DiscoveredHost>()
    private var onUpdated: ((List<DiscoveredHost>) -> Unit)? = null

    fun start(onListUpdated: (List<DiscoveredHost>) -> Unit) {
        stop()
        onUpdated = onListUpdated
        val mgr = nsd ?: return
        val dl = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onStopDiscoveryFailed(serviceType: String?, errorCode: Int) {}
            override fun onDiscoveryStarted(serviceType: String?) {}
            override fun onDiscoveryStopped(serviceType: String?) {}

            override fun onServiceFound(serviceInfo: NsdServiceInfo?) {
                if (serviceInfo == null) return
                try {
                    mgr.resolveService(serviceInfo, object : NsdManager.ResolveListener {
                        override fun onResolveFailed(si: NsdServiceInfo?, errorCode: Int) {}
                        override fun onServiceResolved(resolved: NsdServiceInfo?) {
                            if (resolved == null) return
                            val addr = resolved.host?.hostAddress ?: return
                            val attrs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                                try {
                                    resolved.attributes
                                } catch (_: Throwable) {
                                    null
                                }
                            } else {
                                null
                            }
                            val hostName = attrs?.get("name")?.let { String(it, Charsets.UTF_8) }
                                ?: resolved.serviceName
                            val serverId = attrs?.get("id")?.let { String(it, Charsets.UTF_8) }
                                ?: resolved.serviceName
                            val udpPort = attrs?.get("udp")?.let { String(it, Charsets.US_ASCII).toIntOrNull() }
                                ?: Protocol.DEFAULT_UDP_PORT
                            val item = DiscoveredHost(
                                serviceName = resolved.serviceName,
                                hostName = hostName,
                                serverId = serverId,
                                ip = addr,
                                tcpPort = resolved.port,
                                udpPort = udpPort
                            )
                            synchronized(hosts) {
                                hosts[item.serverId] = item
                                onUpdated?.invoke(hosts.values.toList())
                            }
                        }
                    })
                } catch (_: Exception) {
                }
            }

            override fun onServiceLost(serviceInfo: NsdServiceInfo?) {
                val name = serviceInfo?.serviceName ?: return
                synchronized(hosts) {
                    val toRemove = hosts.entries.firstOrNull { it.value.serviceName == name }?.key
                    if (toRemove != null) {
                        hosts.remove(toRemove)
                        onUpdated?.invoke(hosts.values.toList())
                    }
                }
            }
        }
        discoveryListener = dl
        try {
            mgr.discoverServices("_deckpad._tcp.", NsdManager.PROTOCOL_DNS_SD, dl)
        } catch (_: Exception) {
        }
    }

    fun stop() {
        val mgr = nsd
        val dl = discoveryListener
        discoveryListener = null
        onUpdated = null
        if (mgr != null && dl != null) {
            try {
                mgr.stopServiceDiscovery(dl)
            } catch (_: Exception) {
            }
        }
    }

    companion object {
        /**
         * Returns candidate USB RNDIS tethered local interface IPs so users can see tethered interface status.
         */
        fun detectUsbTetherInterfaceIps(): List<String> {
            val out = ArrayList<String>()
            try {
                val ifs = NetworkInterface.getNetworkInterfaces() ?: return out
                while (ifs.hasMoreElements()) {
                    val nif = ifs.nextElement()
                    val name = nif.name.lowercase()
                    if (!nif.isUp || nif.isLoopback) continue
                    if (name.contains("rndis") || name.contains("usb")) {
                        val addrs = nif.inetAddresses
                        while (addrs.hasMoreElements()) {
                            val a = addrs.nextElement()
                            if (a is Inet4Address) {
                                a.hostAddress?.let { out.add(it) }
                            }
                        }
                    }
                }
            } catch (_: Exception) {
            }
            return out
        }
    }
}

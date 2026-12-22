package com.example.droidlink.protocol

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.SocketTimeoutException

/**
 * Discovered DroidLink server on the local network.
 */
data class DiscoveredDroidLinkHost(
    val name: String,
    val ip: String,
    val port: Int,
    val tailscaleIp: String? = null
)

/**
 * LAN discovery for DroidLink Remote using UDP broadcast + /24 subnet sweep (port 8990)
 * and Android NSD (_droidlink._tcp.).
 */
object DroidLinkDiscovery {

    private const val TAG = "DroidLinkDiscovery"
    const val DISCOVERY_PORT = 8990
    private const val DISCOVER_MAGIC = "DROIDLINK_DISCOVER_V1"
    private const val SERVICE_TYPE = "_droidlink._tcp."

    // ── Server-side UDP Responder ────────────────────────────────────────────

    fun startUdpResponder(
        scope: CoroutineScope,
        portProvider: () -> Int,
        tailscaleIpProvider: () -> String?
    ): Pair<Job, DatagramSocket?> {
        var socket: DatagramSocket? = null
        val job = scope.launch(Dispatchers.IO) {
            try {
                val ds = DatagramSocket(null).apply {
                    reuseAddress = true
                    broadcast = true
                    bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"), DISCOVERY_PORT))
                    soTimeout = 2000
                }
                socket = ds
                Log.i(TAG, "UDP discovery responder listening on 0.0.0.0:$DISCOVERY_PORT")

                val buf = ByteArray(512)
                while (isActive && !ds.isClosed) {
                    val packet = DatagramPacket(buf, buf.size)
                    try {
                        ds.receive(packet)
                    } catch (_: SocketTimeoutException) {
                        continue
                    } catch (_: Exception) {
                        break
                    }

                    val msg = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                    if (msg == DISCOVER_MAGIC) {
                        val replyJson = JSONObject().apply {
                            put("service", "droidlink")
                            put("name", Build.MODEL ?: "Android")
                            put("port", portProvider())
                            tailscaleIpProvider()?.let { put("tailscaleIp", it) }
                        }.toString().toByteArray(Charsets.UTF_8)

                        val reply = DatagramPacket(replyJson, replyJson.size, packet.address, packet.port)
                        runCatching { ds.send(reply) }
                    }
                }
            } catch (e: Exception) {
                Log.w(TAG, "UDP discovery responder failed: ${e.message}")
            } finally {
                runCatching { socket?.close() }
            }
        }
        return job to socket
    }

    // ── Server-side NSD Registration ─────────────────────────────────────────

    fun registerNsdService(context: Context, port: Int): NsdManager.RegistrationListener? {
        return try {
            val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
                ?: return null
            val info = NsdServiceInfo().apply {
                serviceName = "DroidLink-${Build.MODEL ?: "Android"}"
                serviceType = SERVICE_TYPE
                setPort(port)
            }
            val listener = object : NsdManager.RegistrationListener {
                override fun onServiceRegistered(serviceInfo: NsdServiceInfo) {
                    Log.i(TAG, "NSD registered: ${serviceInfo.serviceName} on port $port")
                }
                override fun onRegistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {
                    Log.w(TAG, "NSD registration failed: $errorCode")
                }
                override fun onServiceUnregistered(serviceInfo: NsdServiceInfo) {}
                override fun onUnregistrationFailed(serviceInfo: NsdServiceInfo, errorCode: Int) {}
            }
            nsdManager.registerService(info, NsdManager.PROTOCOL_DNS_SD, listener)
            listener
        } catch (e: Exception) {
            Log.w(TAG, "NSD register error: ${e.message}")
            null
        }
    }

    fun unregisterNsdService(context: Context, listener: NsdManager.RegistrationListener?) {
        if (listener == null) return
        runCatching {
            val nsdManager = context.applicationContext.getSystemService(Context.NSD_SERVICE) as? NsdManager
            nsdManager?.unregisterService(listener)
        }
    }

    // ── Client-side Discovery (UDP Broadcast + /24 Subnet Sweep) ─────────────

    suspend fun discoverHosts(timeoutMs: Long = 2200L): List<DiscoveredDroidLinkHost> = withContext(Dispatchers.IO) {
        val found = LinkedHashMap<String, DiscoveredDroidLinkHost>()
        val ownIps = collectOwnIpv4Addresses()
        var socket: DatagramSocket? = null

        try {
            socket = DatagramSocket().apply {
                broadcast = true
                soTimeout = 300
            }
            val payload = DISCOVER_MAGIC.toByteArray(Charsets.UTF_8)

            // 1. Global broadcast
            runCatching {
                socket.send(DatagramPacket(payload, payload.size, InetAddress.getByName("255.255.255.255"), DISCOVERY_PORT))
            }

            // 2. Interface-directed broadcasts + /24 subnet sweep (handles routers that drop UDP broadcast)
            for (ownIp in ownIps) {
                val dot = ownIp.lastIndexOf('.')
                if (dot <= 0) continue
                val prefix = ownIp.substring(0, dot + 1)
                val selfHost = ownIp.substring(dot + 1).toIntOrNull() ?: -1

                runCatching {
                    socket.send(DatagramPacket(payload, payload.size, InetAddress.getByName("${prefix}255"), DISCOVERY_PORT))
                }

                for (hostNum in 1..254) {
                    if (hostNum == selfHost) continue
                    runCatching {
                        val target = InetAddress.getByName("$prefix$hostNum")
                        socket.send(DatagramPacket(payload, payload.size, target, DISCOVERY_PORT))
                    }
                }
            }

            // 3. Collect responses until timeoutMs
            val deadline = System.currentTimeMillis() + timeoutMs
            val recvBuf = ByteArray(1024)
            while (System.currentTimeMillis() < deadline) {
                val packet = DatagramPacket(recvBuf, recvBuf.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                } catch (_: Exception) {
                    break
                }

                val senderIp = packet.address?.hostAddress ?: continue
                if (senderIp in ownIps) continue

                val raw = String(packet.data, 0, packet.length, Charsets.UTF_8).trim()
                runCatching {
                    val json = JSONObject(raw)
                    if (json.optString("service") == "droidlink") {
                        val name = json.optString("name", "DroidLink Server")
                        val port = json.optInt("port", 8989)
                        val tsIp = json.optString("tailscaleIp", "").ifBlank { null }
                        found[senderIp] = DiscoveredDroidLinkHost(
                            name = name,
                            ip = senderIp,
                            port = port,
                            tailscaleIp = tsIp
                        )
                    }
                }
            }
        } catch (e: Exception) {
            Log.w(TAG, "Discovery error: ${e.message}")
        } finally {
            runCatching { socket?.close() }
        }

        found.values.toList()
    }

    private fun collectOwnIpv4Addresses(): Set<String> {
        val ips = mutableSetOf<String>()
        runCatching {
            NetworkInterface.getNetworkInterfaces()?.toList()?.forEach { iface ->
                if (iface.isLoopback || !iface.isUp) return@forEach
                val name = iface.name.lowercase()
                // Sweep LAN interfaces (Wi-Fi, hotspot, Ethernet, USB tethering); skip cellular rmnet
                if (name.startsWith("rmnet") || name.startsWith("ccmni")) return@forEach
                iface.inetAddresses.toList().forEach { addr ->
                    if (addr is Inet4Address && !addr.isLoopbackAddress) {
                        addr.hostAddress?.let { ips.add(it) }
                    }
                }
            }
        }
        return ips
    }
}

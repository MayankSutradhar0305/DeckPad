package com.deck.pad.transport

import android.net.Uri
import android.util.Base64
import com.deck.pad.model.PairedPc
import com.deck.pad.model.PairedPcStore
import org.json.JSONObject
import java.io.BufferedInputStream
import java.io.DataInputStream
import java.io.IOException
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket

/**
 * Executes QR (128-bit secret + ECDH P-256), SPAKE2 short-code, or direct USB pairing.
 */
object PairingClient {

    data class PairResult(val ok: Boolean, val pc: PairedPc? = null, val error: String = "")

    fun pairWithQrUri(uriStr: String, pcStore: PairedPcStore, deviceName: String): PairResult {
        val uri = try {
            Uri.parse(uriStr.trim())
        } catch (_: Exception) {
            return PairResult(false, error = "Invalid QR URI")
        }
        if (uri.scheme != "deckpad" || uri.host != "pair") {
            return PairResult(false, error = "Not a DeckPad QR code")
        }
        val ipsCsv = uri.getQueryParameter("h") ?: return PairResult(false, error = "Missing host IP")
        val tcpPort = uri.getQueryParameter("tp")?.toIntOrNull() ?: Protocol.DEFAULT_TCP_PORT
        val secretB64 = uri.getQueryParameter("s") ?: return PairResult(false, error = "Missing QR secret")
        val pairSecret = try {
            Base64.decode(secretB64, Base64.URL_SAFE or Base64.NO_WRAP or Base64.NO_PADDING)
        } catch (_: Exception) {
            return PairResult(false, error = "Bad QR secret encoding")
        }
        if (pairSecret.size != 16) return PairResult(false, error = "QR secret must be 128-bit")

        val ips = ipsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }
        var lastErr = "Host unreachable"
        for (ip in ips) {
            try {
                Socket().use { sock ->
                    sock.tcpNoDelay = true
                    sock.soTimeout = 4000
                    sock.connect(InetSocketAddress(InetAddress.getByName(ip), tcpPort), 2000)

                    val ecdh = QrEcdhPair.ClientEcdh()
                    val devId = pcStore.deviceId
                    val pub = ecdh.publicPoint65()
                    val tag = ecdh.clientTag(pairSecret, devId)
                    val nameBytes = deviceName.toByteArray(Charsets.UTF_8)
                    val nameLen = nameBytes.size.coerceAtMost(64)

                    val payload = ByteArray(1 + 8 + 16 + 65 + 32 + 1 + nameLen)
                    var p = 0
                    payload[p++] = Protocol.OP_PAIR_QR
                    System.arraycopy(devId, 0, payload, p, 8); p += 8
                    System.arraycopy(ecdh.clientNonce, 0, payload, p, 16); p += 16
                    System.arraycopy(pub, 0, payload, p, 65); p += 65
                    System.arraycopy(tag, 0, payload, p, 32); p += 32
                    payload[p++] = nameLen.toByte()
                    System.arraycopy(nameBytes, 0, payload, p, nameLen)

                    writeFrame(sock, payload)
                    val resp = readFrame(sock)
                    if (resp[0] == Protocol.OP_PAIR_FAIL) {
                        return PairResult(false, error = decodeFail(resp))
                    }
                    if (resp[0] != Protocol.OP_PAIR_QR_RESP || resp.size < 1 + 65 + 16 + 32 + 2) {
                        return PairResult(false, error = "Malformed QR response")
                    }
                    val srvPub = resp.copyOfRange(1, 66)
                    val srvNonce = resp.copyOfRange(66, 82)
                    val srvTag = resp.copyOfRange(82, 114)
                    val metaLen = Protocol.getU16(resp, 114)
                    val metaJson = String(resp, 116, metaLen, Charsets.UTF_8)

                    val deviceKey = ecdh.finish(pairSecret, devId, srvPub, srvNonce, srvTag)
                    val pc = buildPairedPc(metaJson, deviceKey, ip)
                    pcStore.savePairedPc(pc)
                    return PairResult(true, pc = pc)
                }
            } catch (e: SecurityException) {
                return PairResult(false, error = e.message ?: "QR security verification failed")
            } catch (e: Exception) {
                lastErr = e.message ?: e.javaClass.simpleName
            }
        }
        return PairResult(false, error = lastErr)
    }

    fun pairWithSpake2(
        hostIp: String,
        tcpPort: Int,
        code: String,
        pcStore: PairedPcStore,
        deviceName: String
    ): PairResult {
        return try {
            Socket().use { sock ->
                sock.tcpNoDelay = true
                sock.soTimeout = 5000
                sock.connect(InetSocketAddress(InetAddress.getByName(hostIp), tcpPort), 2500)

                val devId = pcStore.deviceId
                val spake = Spake2P256.ClientSession(code, devId)
                val nameBytes = deviceName.toByteArray(Charsets.UTF_8)
                val nameLen = nameBytes.size.coerceAtMost(64)

                val payloadA = ByteArray(1 + 8 + 16 + 65 + 1 + nameLen)
                var p = 0
                payloadA[p++] = Protocol.OP_PAIR_SPAKE_A
                System.arraycopy(devId, 0, payloadA, p, 8); p += 8
                System.arraycopy(spake.clientNonce, 0, payloadA, p, 16); p += 16
                System.arraycopy(spake.pABytes, 0, payloadA, p, 65); p += 65
                payloadA[p++] = nameLen.toByte()
                System.arraycopy(nameBytes, 0, payloadA, p, nameLen)

                writeFrame(sock, payloadA)
                val respB = readFrame(sock)
                if (respB[0] == Protocol.OP_PAIR_FAIL) {
                    return PairResult(false, error = decodeFail(respB))
                }
                if (respB[0] != Protocol.OP_PAIR_SPAKE_B || respB.size < 1 + 16 + 65 + 32) {
                    return PairResult(false, error = "Invalid SPAKE2 challenge")
                }

                val srvNonce = respB.copyOfRange(1, 17)
                val pB = respB.copyOfRange(17, 82)
                val confirmB = respB.copyOfRange(82, 114)
                val (confirmA, deviceKey) = spake.finish(srvNonce, pB, confirmB)

                val payloadConfirm = ByteArray(33)
                payloadConfirm[0] = Protocol.OP_PAIR_SPAKE_CONFIRM
                System.arraycopy(confirmA, 0, payloadConfirm, 1, 32)
                writeFrame(sock, payloadConfirm)

                val respOk = readFrame(sock)
                if (respOk[0] == Protocol.OP_PAIR_FAIL) {
                    return PairResult(false, error = decodeFail(respOk))
                }
                if (respOk[0] != Protocol.OP_PAIR_SPAKE_OK || respOk.size < 3) {
                    return PairResult(false, error = "SPAKE2 confirmation failed")
                }
                val metaLen = Protocol.getU16(respOk, 1)
                val metaJson = String(respOk, 3, metaLen, Charsets.UTF_8)
                val pc = buildPairedPc(metaJson, deviceKey, hostIp)
                pcStore.savePairedPc(pc)
                PairResult(true, pc = pc)
            }
        } catch (e: Exception) {
            PairResult(false, error = e.message ?: e.javaClass.simpleName)
        }
    }

    fun pairOverUsb(
        pcStore: PairedPcStore,
        deviceName: String,
        forwardListenMode: Boolean = false,
        tcpPort: Int = Protocol.DEFAULT_TCP_PORT
    ): PairResult {
        return try {
            val sock: Socket = if (forwardListenMode) {
                java.net.ServerSocket().use { srv ->
                    srv.reuseAddress = true
                    srv.soTimeout = 5000
                    srv.bind(InetSocketAddress(InetAddress.getByName("127.0.0.1"), tcpPort))
                    srv.accept()
                }
            } else {
                Socket().apply {
                    connect(InetSocketAddress(InetAddress.getByName("127.0.0.1"), tcpPort), 1500)
                }
            }
            sock.use { s ->
                s.tcpNoDelay = true
                s.soTimeout = 4000

                val devId = pcStore.deviceId
                val nameBytes = deviceName.toByteArray(Charsets.UTF_8)
                val nameLen = nameBytes.size.coerceAtMost(64)
                val req = ByteArray(1 + 8 + 1 + nameLen)
                req[0] = Protocol.OP_PAIR_USB
                System.arraycopy(devId, 0, req, 1, 8)
                req[9] = nameLen.toByte()
                System.arraycopy(nameBytes, 0, req, 10, nameLen)
                writeFrame(s, req)

                val resp = readFrame(s)
                if (resp[0] == Protocol.OP_PAIR_FAIL) {
                    return PairResult(false, error = decodeFail(resp))
                }
                if (resp[0] != Protocol.OP_PAIR_USB_RESP || resp.size < 35) {
                    return PairResult(false, error = "Bad USB pair response")
                }
                val deviceKey = resp.copyOfRange(1, 33)
                val metaLen = Protocol.getU16(resp, 33)
                val metaJson = String(resp, 35, metaLen, Charsets.UTF_8)
                val pc = buildPairedPc(metaJson, deviceKey, "127.0.0.1")
                pcStore.savePairedPc(pc)
                PairResult(true, pc = pc)
            }
        } catch (e: Exception) {
            PairResult(false, error = e.message ?: e.javaClass.simpleName)
        }
    }

    private fun buildPairedPc(metaJson: String, deviceKey: ByteArray, connectedIp: String): PairedPc {
        val obj = JSONObject(metaJson)
        val ipsArr = obj.optJSONArray("ips")
        val ips = ArrayList<String>()
        if (connectedIp.isNotEmpty() && connectedIp != "127.0.0.1") {
            ips.add(connectedIp)
        }
        if (ipsArr != null) {
            for (i in 0 until ipsArr.length()) {
                val ip = ipsArr.optString(i)
                if (ip.isNotEmpty() && !ips.contains(ip)) ips.add(ip)
            }
        }
        return PairedPc(
            serverId = obj.optString("server_id"),
            hostName = obj.optString("host_name", "Windows-PC"),
            ipsCsv = ips.joinToString(","),
            tcpPort = obj.optInt("tcp_port", Protocol.DEFAULT_TCP_PORT),
            udpPort = obj.optInt("udp_port", Protocol.DEFAULT_UDP_PORT),
            deviceKeyHex = PairedPcStore.bytesToHex(deviceKey)
        )
    }

    private fun decodeFail(resp: ByteArray): String {
        if (resp.size < 2) return "Pairing failed"
        val len = resp[1].toInt() and 0xFF
        return if (2 + len <= resp.size) String(resp, 2, len, Charsets.UTF_8) else "Pairing failed"
    }

    private fun writeFrame(sock: Socket, payload: ByteArray) {
        val pkt = ByteArray(2 + payload.size)
        Protocol.putU16(pkt, 0, payload.size)
        System.arraycopy(payload, 0, pkt, 2, payload.size)
        sock.getOutputStream().write(pkt)
        sock.getOutputStream().flush()
    }

    private fun readFrame(sock: Socket): ByteArray {
        val dis = DataInputStream(BufferedInputStream(sock.getInputStream(), 1024))
        val len = dis.readUnsignedShort()
        if (len <= 0 || len > 4096) throw IOException("Bad frame length $len")
        val out = ByteArray(len)
        dis.readFully(out)
        return out
    }
}

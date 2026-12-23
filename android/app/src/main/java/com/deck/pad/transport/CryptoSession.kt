package com.deck.pad.transport

import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.MessageDigest
import java.security.SecureRandom
import java.security.interfaces.ECPrivateKey
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.security.spec.ECPoint
import java.security.spec.ECPublicKeySpec
import javax.crypto.Cipher
import javax.crypto.KeyAgreement
import javax.crypto.Mac
import javax.crypto.spec.IvParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * Cryptographic layer matching companion/crypto_session.py byte-for-byte:
 * - HKDF-SHA256 session derivation from device_key + client_nonce + server_nonce + session_id
 * - Independent directional + channel keys (tcp_c2s, tcp_s2c, udp_c2s, udp_s2c)
 * - AES-256-CTR + 16-byte HMAC-SHA256 (Encrypt-then-MAC) with monotonic 64-bit seq (never reuses key+counter)
 * - Ephemeral ECDH P-256 for 128-bit QR secret pairing
 * - Pure BigInteger SPAKE2 over NIST P-256 (RFC 9382 M & N) for typed short codes
 */
object CryptoPrimitives {
    const val DIR_TCP_C2S: Byte = 1
    const val DIR_TCP_S2C: Byte = 2
    const val DIR_UDP_C2S: Byte = 3
    const val DIR_UDP_S2C: Byte = 4

    val rng = SecureRandom()

    fun hmacSha256(key: ByteArray, data: ByteArray, off: Int = 0, len: Int = data.size): ByteArray {
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(key, "HmacSHA256"))
        mac.update(data, off, len)
        return mac.doFinal()
    }

    fun sha256(data: ByteArray): ByteArray = MessageDigest.getInstance("SHA-256").digest(data)

    fun hkdfExtract(salt: ByteArray, ikm: ByteArray): ByteArray = hmacSha256(salt, ikm)

    fun hkdfExpand(prk: ByteArray, info: ByteArray, length: Int): ByteArray {
        val out = ByteArray(length)
        var t = ByteArray(0)
        var pos = 0
        var counter = 1
        val mac = Mac.getInstance("HmacSHA256")
        mac.init(SecretKeySpec(prk, "HmacSHA256"))
        while (pos < length) {
            mac.reset()
            if (t.isNotEmpty()) mac.update(t)
            mac.update(info)
            mac.update(counter.toByte())
            t = mac.doFinal()
            val copy = minOf(t.size, length - pos)
            System.arraycopy(t, 0, out, pos, copy)
            pos += copy
            counter++
        }
        return out
    }

    fun hkdfSha256(ikm: ByteArray, salt: ByteArray, info: ByteArray, length: Int): ByteArray =
        hkdfExpand(hkdfExtract(salt, ikm), info, length)

    fun constantTimeEquals(a: ByteArray, aOff: Int, b: ByteArray, bOff: Int, len: Int): Boolean {
        if (aOff + len > a.size || bOff + len > b.size) return false
        var diff = 0
        for (i in 0 until len) {
            diff = diff or ((a[aOff + i].toInt() and 0xFF) xor (b[bOff + i].toInt() and 0xFF))
        }
        return diff == 0
    }
}

class ChannelCipher(
    encKey: ByteArray,
    macKey: ByteArray,
    private val dirChan: Byte,
    private val sessionId: ByteArray
) {
    private val encKeySpec = SecretKeySpec(encKey, "AES")
    private val macKeySpec = SecretKeySpec(macKey, "HmacSHA256")
    private val cipher = Cipher.getInstance("AES/CTR/NoPadding")
    private val mac = Mac.getInstance("HmacSHA256").apply { init(macKeySpec) }
    private val ivBytes = ByteArray(16)
    private val hdrBytes = ByteArray(17) // [dir:1][session_id:8][seq:8]

    init {
        ivBytes[0] = dirChan
        hdrBytes[0] = dirChan
        System.arraycopy(sessionId, 0, hdrBytes, 1, 8)
    }

    /**
     * Encrypts plaintext[0 until plainLen] into out[outOffset..], returning total packet byte length:
     * [session_id:8][seq:8][ciphertext:plainLen][tag:16].
     */
    @Synchronized
    fun seal(seq: Long, plaintext: ByteArray, plainOff: Int, plainLen: Int, out: ByteArray, outOff: Int): Int {
        putU64(ivBytes, 4, seq)
        ivBytes[12] = 0; ivBytes[13] = 0; ivBytes[14] = 0; ivBytes[15] = 0
        cipher.init(Cipher.ENCRYPT_MODE, encKeySpec, IvParameterSpec(ivBytes))

        System.arraycopy(sessionId, 0, out, outOff, 8)
        putU64(out, outOff + 8, seq)
        val ctOff = outOff + 16
        val produced = cipher.doFinal(plaintext, plainOff, plainLen, out, ctOff)

        putU64(hdrBytes, 9, seq)
        mac.reset()
        mac.update(hdrBytes, 0, 17)
        mac.update(out, ctOff, produced)
        val fullTag = mac.doFinal()
        System.arraycopy(fullTag, 0, out, ctOff + produced, 16)
        return 16 + produced + 16
    }

    /**
     * Verifies and decrypts packet[pktOff until pktOff+pktLen] into plainOut[0..].
     * Returns decrypted payload length, and writes extracted sequence number into seqOut[0].
     */
    @Synchronized
    fun open(pkt: ByteArray, pktOff: Int, pktLen: Int, plainOut: ByteArray, seqOut: LongArray): Int {
        if (pktLen < 33) throw SecurityException("Packet too short")
        if (!CryptoPrimitives.constantTimeEquals(pkt, pktOff, sessionId, 0, 8)) {
            throw SecurityException("Session ID mismatch")
        }
        val seq = getU64(pkt, pktOff + 8)
        if (seq == 0L) throw SecurityException("Invalid zero seq")

        val ctOff = pktOff + 16
        val ctLen = pktLen - 32
        val tagOff = pktOff + pktLen - 16

        putU64(hdrBytes, 9, seq)
        mac.reset()
        mac.update(hdrBytes, 0, 17)
        mac.update(pkt, ctOff, ctLen)
        val expectedTag = mac.doFinal()
        if (!CryptoPrimitives.constantTimeEquals(expectedTag, 0, pkt, tagOff, 16)) {
            throw SecurityException("HMAC mismatch")
        }

        putU64(ivBytes, 4, seq)
        ivBytes[12] = 0; ivBytes[13] = 0; ivBytes[14] = 0; ivBytes[15] = 0
        cipher.init(Cipher.DECRYPT_MODE, encKeySpec, IvParameterSpec(ivBytes))
        val plainLen = cipher.doFinal(pkt, ctOff, ctLen, plainOut, 0)
        seqOut[0] = seq
        return plainLen
    }

    private fun putU64(buf: ByteArray, off: Int, v: Long) {
        buf[off] = ((v ushr 56) and 0xFF).toByte()
        buf[off + 1] = ((v ushr 48) and 0xFF).toByte()
        buf[off + 2] = ((v ushr 40) and 0xFF).toByte()
        buf[off + 3] = ((v ushr 32) and 0xFF).toByte()
        buf[off + 4] = ((v ushr 24) and 0xFF).toByte()
        buf[off + 5] = ((v ushr 16) and 0xFF).toByte()
        buf[off + 6] = ((v ushr 8) and 0xFF).toByte()
        buf[off + 7] = (v and 0xFF).toByte()
    }

    private fun getU64(buf: ByteArray, off: Int): Long {
        var r = 0L
        for (i in 0 until 8) {
            r = (r shl 8) or (buf[off + i].toLong() and 0xFFL)
        }
        return r
    }
}

class SessionCrypto private constructor(
    val sessionId: ByteArray,
    val tcpOut: ChannelCipher,
    val tcpIn: ChannelCipher,
    val udpOut: ChannelCipher,
    val udpIn: ChannelCipher,
    val serverProofExpected: ByteArray,
    val clientProof: ByteArray
) {
    companion object {
        fun derive(
            deviceKey: ByteArray,
            deviceId: ByteArray,
            clientNonce: ByteArray,
            serverNonce: ByteArray,
            sessionId: ByteArray
        ): SessionCrypto {
            val salt = ByteArray(clientNonce.size + serverNonce.size)
            System.arraycopy(clientNonce, 0, salt, 0, clientNonce.size)
            System.arraycopy(serverNonce, 0, salt, clientNonce.size, serverNonce.size)

            val prk = CryptoPrimitives.hkdfExtract(salt, deviceKey)
            val infoMaster = "deckpad-v1-master".toByteArray(Charsets.UTF_8) + sessionId + deviceId
            val master = CryptoPrimitives.hkdfExpand(prk, infoMaster, 32)
            val mPrk = CryptoPrimitives.hkdfExtract(sessionId, master)

            fun pair(label: String): Pair<ByteArray, ByteArray> {
                val km = CryptoPrimitives.hkdfExpand(mPrk, label.toByteArray(Charsets.UTF_8), 64)
                return km.copyOfRange(0, 32) to km.copyOfRange(32, 64)
            }

            val (tcE, tcM) = pair("tcp-c2s")
            val (tsE, tsM) = pair("tcp-s2c")
            val (ucE, ucM) = pair("udp-c2s")
            val (usE, usM) = pair("udp-s2c")

            val srvProof = CryptoPrimitives.hmacSha256(
                tsM,
                "srv-proof".toByteArray(Charsets.UTF_8) + sessionId + clientNonce + serverNonce + deviceId
            )
            val cliProof = CryptoPrimitives.hmacSha256(
                tcM,
                "cli-proof".toByteArray(Charsets.UTF_8) + sessionId + clientNonce + serverNonce + deviceId
            )

            return SessionCrypto(
                sessionId = sessionId,
                tcpOut = ChannelCipher(tcE, tcM, CryptoPrimitives.DIR_TCP_C2S, sessionId),
                tcpIn = ChannelCipher(tsE, tsM, CryptoPrimitives.DIR_TCP_S2C, sessionId),
                udpOut = ChannelCipher(ucE, ucM, CryptoPrimitives.DIR_UDP_C2S, sessionId),
                udpIn = ChannelCipher(usE, usM, CryptoPrimitives.DIR_UDP_S2C, sessionId),
                serverProofExpected = srvProof,
                clientProof = cliProof
            )
        }
    }
}

/**
 * Ephemeral ECDH P-256 helper for QR 128-bit secret pairing.
 */
object QrEcdhPair {
    class ClientEcdh {
        private val kp = KeyPairGenerator.getInstance("EC").apply {
            initialize(ECGenParameterSpec("secp256r1"), CryptoPrimitives.rng)
        }.generateKeyPair()

        val clientNonce = ByteArray(16).also { CryptoPrimitives.rng.nextBytes(it) }

        fun publicPoint65(): ByteArray {
            val pub = kp.public as ECPublicKey
            val out = ByteArray(65)
            out[0] = 0x04
            toFixed32(pub.w.affineX, out, 1)
            toFixed32(pub.w.affineY, out, 33)
            return out
        }

        fun clientTag(pairSecret: ByteArray, deviceId: ByteArray): ByteArray {
            val msg = "qr-c".toByteArray(Charsets.UTF_8) + deviceId + publicPoint65() + clientNonce
            return CryptoPrimitives.hmacSha256(pairSecret, msg)
        }

        fun finish(
            pairSecret: ByteArray,
            deviceId: ByteArray,
            serverPub65: ByteArray,
            serverNonce: ByteArray,
            serverTag: ByteArray
        ): ByteArray {
            if (serverPub65.size != 65 || serverPub65[0] != 0x04.toByte()) {
                throw SecurityException("Bad server EC point")
            }
            val x = BigInteger(1, serverPub65.copyOfRange(1, 33))
            val y = BigInteger(1, serverPub65.copyOfRange(33, 65))
            val priv = kp.private as ECPrivateKey
            val srvSpec = ECPublicKeySpec(ECPoint(x, y), priv.params)
            val srvPub = KeyFactory.getInstance("EC").generatePublic(srvSpec)

            val ka = KeyAgreement.getInstance("ECDH")
            ka.init(priv)
            ka.doPhase(srvPub, true)
            val shared = ka.generateSecret()

            val deviceKey = CryptoPrimitives.hkdfSha256(
                ikm = shared,
                salt = pairSecret + clientNonce + serverNonce,
                info = "deckpad-v1-pair-qr".toByteArray(Charsets.UTF_8) + deviceId,
                length = 32
            )
            val expectedSrvTag = CryptoPrimitives.hmacSha256(
                pairSecret,
                "qr-s".toByteArray(Charsets.UTF_8) + deviceKey + serverPub65 + serverNonce
            )
            if (!CryptoPrimitives.constantTimeEquals(expectedSrvTag, 0, serverTag, 0, 32)) {
                throw SecurityException("QR server authentication failed")
            }
            return deviceKey
        }
    }

    private fun toFixed32(v: BigInteger, dst: ByteArray, off: Int) {
        val b = v.toByteArray()
        val srcOff = if (b.size > 32) b.size - 32 else 0
        val len = minOf(b.size, 32)
        val dstOff = off + (32 - len)
        for (i in 0 until 32) dst[off + i] = 0
        System.arraycopy(b, srcOff, dst, dstOff, len)
    }
}

/**
 * Pure BigInteger SPAKE2 over NIST P-256 matching companion/crypto_session.py byte-for-byte.
 */
object Spake2P256 {
    private val P = BigInteger("FFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF", 16)
    private val A = P.subtract(BigInteger.valueOf(3))
    private val B = BigInteger("5AC635D8AA3A93E7B3EBBD55769886BC651D06B0CC53B0F63BCE3C3E27D2604B", 16)
    private val N = BigInteger("FFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551", 16)
    private val G = Pt(
        BigInteger("6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296", 16),
        BigInteger("4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5", 16)
    )
    private val M = Pt(
        BigInteger("886E2F97ACE46E55BA9DD7242579F2993B64E16EF3DCAB95AFD497333D8FA12F", 16),
        BigInteger("5FF355163E43CE224E0B0E65FF02AC8E5C7BE09419C785E0CA547D55A12E2D20", 16)
    )
    private val N_PT = Pt(
        BigInteger("D8BBD6C639C62937B04D997F38C3770719C629D7014D49A24B4F98BAA1292B49", 16),
        BigInteger("07D60AA6BFADE45008A636337F5168C64D9BD36034808CD564490B1E656EDBE7", 16)
    )

    private data class Pt(val x: BigInteger, val y: BigInteger)

    class ClientSession(code: String, private val deviceId: ByteArray) {
        private val w: BigInteger
        private val x: BigInteger
        val clientNonce = ByteArray(16).also { CryptoPrimitives.rng.nextBytes(it) }
        val pABytes: ByteArray

        init {
            val digest = CryptoPrimitives.sha256(
                ("deckpad-spake2-v1:" + code.trim().uppercase()).toByteArray(Charsets.UTF_8)
            )
            w = BigInteger(1, digest).mod(N.subtract(BigInteger.ONE)).add(BigInteger.ONE)

            var randScalar: BigInteger
            do {
                val rb = ByteArray(32)
                CryptoPrimitives.rng.nextBytes(rb)
                randScalar = BigInteger(1, rb).mod(N)
            } while (randScalar == BigInteger.ZERO)
            x = randScalar

            val pA = add(mul(x, G), mul(w, M)) ?: throw IllegalStateException("Degenerate pA")
            pABytes = encode(pA)
        }

        fun finish(serverNonce: ByteArray, pBBytes: ByteArray, confirmB: ByteArray): Pair<ByteArray, ByteArray> {
            val pB = decode(pBBytes)
            val wn = mul(w, N_PT)!!
            val kBase = add(pB, neg(wn)) ?: throw SecurityException("Invalid pB")
            val kShared = mul(x, kBase) ?: throw SecurityException("Degenerate shared key")
            val kBytes = encode(kShared)
            val wBytes = toFixed32(w)

            val ttInput = clientNonce + serverNonce + pABytes + pBBytes + kBytes + wBytes + deviceId
            val tt = CryptoPrimitives.sha256(ttInput)
            val ke = CryptoPrimitives.hkdfExpand(tt, "deckpad-spake2-key".toByteArray(Charsets.UTF_8), 32)
            val ka = CryptoPrimitives.hkdfExpand(tt, "deckpad-spake2-mac".toByteArray(Charsets.UTF_8), 32)

            val expectedB = CryptoPrimitives.hmacSha256(
                ka,
                "ConfirmB".toByteArray(Charsets.UTF_8) + pABytes + pBBytes
            )
            if (!CryptoPrimitives.constantTimeEquals(expectedB, 0, confirmB, 0, 32)) {
                throw SecurityException("Incorrect pairing code (SPAKE2 ConfirmB mismatch)")
            }
            val confirmA = CryptoPrimitives.hmacSha256(
                ka,
                "ConfirmA".toByteArray(Charsets.UTF_8) + pABytes + pBBytes
            )
            return confirmA to ke
        }
    }

    private fun isOnCurve(pt: Pt?): Boolean {
        if (pt == null) return false
        if (pt.x.signum() < 0 || pt.x >= P || pt.y.signum() < 0 || pt.y >= P) return false
        val lhs = pt.y.multiply(pt.y).mod(P)
        val rhs = pt.x.pow(3).add(A.multiply(pt.x)).add(B).mod(P)
        return lhs == rhs
    }

    private fun neg(pt: Pt?): Pt? = if (pt == null) null else Pt(pt.x, P.subtract(pt.y).mod(P))

    private fun add(p1: Pt?, p2: Pt?): Pt? {
        if (p1 == null) return p2
        if (p2 == null) return p1
        if (p1.x == p2.x) {
            if (p1.y.add(p2.y).mod(P) == BigInteger.ZERO) return null
            val num = BigInteger.valueOf(3).multiply(p1.x).multiply(p1.x).add(A).mod(P)
            val den = BigInteger.valueOf(2).multiply(p1.y).mod(P)
            val lam = num.multiply(den.modInverse(P)).mod(P)
            val x3 = lam.multiply(lam).subtract(p1.x).subtract(p2.x).mod(P)
            val y3 = lam.multiply(p1.x.subtract(x3)).subtract(p1.y).mod(P)
            return Pt(x3, y3)
        }
        val num = p2.y.subtract(p1.y).mod(P)
        val den = p2.x.subtract(p1.x).mod(P)
        val lam = num.multiply(den.modInverse(P)).mod(P)
        val x3 = lam.multiply(lam).subtract(p1.x).subtract(p2.x).mod(P)
        val y3 = lam.multiply(p1.x.subtract(x3)).subtract(p1.y).mod(P)
        return Pt(x3, y3)
    }

    private fun mul(kIn: BigInteger, pt: Pt?): Pt? {
        var k = kIn.mod(N)
        if (k == BigInteger.ZERO || pt == null) return null
        var res: Pt? = null
        var addend: Pt? = pt
        while (k > BigInteger.ZERO) {
            if (k.testBit(0)) res = add(res, addend)
            addend = add(addend, addend)
            k = k.shiftRight(1)
        }
        return res
    }

    private fun encode(pt: Pt): ByteArray {
        val out = ByteArray(65)
        out[0] = 0x04
        val xb = toFixed32(pt.x)
        val yb = toFixed32(pt.y)
        System.arraycopy(xb, 0, out, 1, 32)
        System.arraycopy(yb, 0, out, 33, 32)
        return out
    }

    private fun decode(data: ByteArray): Pt {
        if (data.size != 65 || data[0] != 0x04.toByte()) throw SecurityException("Bad P-256 point")
        val pt = Pt(BigInteger(1, data.copyOfRange(1, 33)), BigInteger(1, data.copyOfRange(33, 65)))
        if (!isOnCurve(pt)) throw SecurityException("Point not on P-256")
        return pt
    }

    private fun toFixed32(v: BigInteger): ByteArray {
        val b = v.toByteArray()
        val out = ByteArray(32)
        val srcOff = if (b.size > 32) b.size - 32 else 0
        val len = minOf(b.size, 32)
        System.arraycopy(b, srcOff, out, 32 - len, len)
        return out
    }
}

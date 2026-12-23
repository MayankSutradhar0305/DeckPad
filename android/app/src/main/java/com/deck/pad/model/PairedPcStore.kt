package com.deck.pad.model

import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.util.Base64
import com.deck.pad.transport.CryptoPrimitives
import org.json.JSONArray
import org.json.JSONObject
import java.security.KeyStore
import javax.crypto.Cipher
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec

data class PairedPc(
    val serverId: String,
    val hostName: String,
    val ipsCsv: String,
    val tcpPort: Int,
    val udpPort: Int,
    val deviceKeyHex: String
)

/**
 * Persists this device's 8-byte ID and paired Windows PC credentials.
 * Uses AndroidKeyStore AES-256-GCM key wrapping on API 23+ with safe private SharedPreferences fallback on API 19..22.
 */
class PairedPcStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("deckpad_pairing", Context.MODE_PRIVATE)

    val deviceId: ByteArray by lazy {
        val hex = prefs.getString("device_id_hex", null)
        if (hex != null && hex.length == 16) {
            hexToBytes(hex)
        } else {
            val fresh = ByteArray(8)
            CryptoPrimitives.rng.nextBytes(fresh)
            prefs.edit().putString("device_id_hex", bytesToHex(fresh)).apply()
            fresh
        }
    }

    var activeServerId: String?
        get() = prefs.getString("active_server_id", null)
        set(value) = prefs.edit().putString("active_server_id", value).apply()

    fun listPairedPcs(): List<PairedPc> {
        val raw = prefs.getString("paired_pcs_json", null) ?: return emptyList()
        val arr = try {
            JSONArray(raw)
        } catch (_: Exception) {
            return emptyList()
        }
        val out = ArrayList<PairedPc>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val encHex = o.optString("key_wrapped", "")
            val keyHex = unwrapKeyHex(encHex, o.optString("key_plain", ""))
            if (keyHex.length == 64) {
                out.add(
                    PairedPc(
                        serverId = o.optString("server_id"),
                        hostName = o.optString("host_name"),
                        ipsCsv = o.optString("ips_csv"),
                        tcpPort = o.optInt("tcp_port", 5005),
                        udpPort = o.optInt("udp_port", 5006),
                        deviceKeyHex = keyHex
                    )
                )
            }
        }
        return out
    }

    fun getActivePc(): PairedPc? {
        val pcs = listPairedPcs()
        val id = activeServerId
        return pcs.firstOrNull { it.serverId == id } ?: pcs.firstOrNull()
    }

    fun savePairedPc(pc: PairedPc) {
        val list = listPairedPcs().filter { it.serverId != pc.serverId }.toMutableList()
        list.add(0, pc)
        saveList(list)
        activeServerId = pc.serverId
    }

    fun updatePcIps(serverId: String, newIp: String) {
        val list = listPairedPcs().map { pc ->
            if (pc.serverId == serverId) {
                val ips = pc.ipsCsv.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toMutableList()
                if (!ips.contains(newIp)) ips.add(0, newIp)
                pc.copy(ipsCsv = ips.joinToString(","))
            } else pc
        }
        saveList(list)
    }

    fun removePairedPc(serverId: String) {
        val list = listPairedPcs().filter { it.serverId != serverId }
        saveList(list)
        if (activeServerId == serverId) {
            activeServerId = list.firstOrNull()?.serverId
        }
    }

    private fun saveList(list: List<PairedPc>) {
        val arr = JSONArray()
        for (pc in list) {
            val o = JSONObject()
            o.put("server_id", pc.serverId)
            o.put("host_name", pc.hostName)
            o.put("ips_csv", pc.ipsCsv)
            o.put("tcp_port", pc.tcpPort)
            o.put("udp_port", pc.udpPort)
            val wrapped = wrapKeyHex(pc.deviceKeyHex)
            if (wrapped != null) {
                o.put("key_wrapped", wrapped)
            } else {
                o.put("key_plain", pc.deviceKeyHex)
            }
            arr.put(o)
        }
        prefs.edit().putString("paired_pcs_json", arr.toString()).apply()
    }

    private fun wrapKeyHex(keyHex: String): String? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        return try {
            val sk = getOrCreateKeyStoreAesKey() ?: return null
            val c = Cipher.getInstance("AES/GCM/NoPadding")
            c.init(Cipher.ENCRYPT_MODE, sk)
            val ct = c.doFinal(keyHex.toByteArray(Charsets.UTF_8))
            val ivB64 = Base64.encodeToString(c.iv, Base64.NO_WRAP)
            val ctB64 = Base64.encodeToString(ct, Base64.NO_WRAP)
            "$ivB64:$ctB64"
        } catch (_: Exception) {
            null
        }
    }

    private fun unwrapKeyHex(wrapped: String, fallbackPlain: String): String {
        if (wrapped.isNotEmpty() && Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            try {
                val parts = wrapped.split(':')
                if (parts.size == 2) {
                    val iv = Base64.decode(parts[0], Base64.DEFAULT)
                    val ct = Base64.decode(parts[1], Base64.DEFAULT)
                    val sk = getOrCreateKeyStoreAesKey()
                    if (sk != null) {
                        val c = Cipher.getInstance("AES/GCM/NoPadding")
                        c.init(Cipher.DECRYPT_MODE, sk, GCMParameterSpec(128, iv))
                        return String(c.doFinal(ct), Charsets.UTF_8)
                    }
                }
            } catch (_: Exception) {
            }
        }
        return fallbackPlain
    }

    private fun getOrCreateKeyStoreAesKey(): SecretKey? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.M) return null
        val alias = "deckpad_keywrap_v1"
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (ks.containsAlias(alias)) {
            return (ks.getEntry(alias, null) as? KeyStore.SecretKeyEntry)?.secretKey
        }
        val kg = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, "AndroidKeyStore")
        kg.init(
            KeyGenParameterSpec.Builder(
                alias,
                KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT
            )
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .build()
        )
        return kg.generateKey()
    }

    companion object {
        fun bytesToHex(b: ByteArray): String = buildString(b.size * 2) {
            for (x in b) append("%02x".format(x.toInt() and 0xFF))
        }

        fun hexToBytes(hex: String): ByteArray {
            val out = ByteArray(hex.length / 2)
            for (i in out.indices) {
                out[i] = hex.substring(i * 2, i * 2 + 2).toInt(16).toByte()
            }
            return out
        }
    }
}

package com.deck.pad.transport

/**
 * Compact big-endian binary protocol shared across USB, Wi-Fi, and BT SPP.
 * All encode helpers write into caller-owned pre-allocated byte buffers for zero GC churn.
 */
object Protocol {
    const val PROTOCOL_VERSION: Int = 1
    const val DEFAULT_TCP_PORT: Int = 5005
    const val DEFAULT_UDP_PORT: Int = 5006

    const val OP_HELLO: Byte = 0x01
    const val OP_MOVE: Byte = 0x02
    const val OP_SCROLL: Byte = 0x03
    const val OP_ZOOM: Byte = 0x04
    const val OP_BUTTON: Byte = 0x05
    const val OP_KEY: Byte = 0x06
    const val OP_COMBO: Byte = 0x07
    const val OP_RELEASE_ALL: Byte = 0x08
    const val OP_LATENCY_ACK: Byte = 0x09
    const val OP_PING: Byte = 0x0A
    const val OP_HELLO_ACK: Byte = 0x0B
    const val OP_ACTIVE_APP: Byte = 0x0C

    // Phase 1b Encrypted Session Auth
    const val OP_AUTH_HELLO: Byte = 0x10
    const val OP_AUTH_CHALLENGE: Byte = 0x11
    const val OP_AUTH_VERIFY: Byte = 0x12
    const val OP_AUTH_FAIL: Byte = 0x13

    // Phase 1b Pairing
    const val OP_PAIR_QR: Byte = 0x20
    const val OP_PAIR_QR_RESP: Byte = 0x21
    const val OP_PAIR_SPAKE_A: Byte = 0x22
    const val OP_PAIR_SPAKE_B: Byte = 0x23
    const val OP_PAIR_SPAKE_CONFIRM: Byte = 0x24
    const val OP_PAIR_SPAKE_OK: Byte = 0x25
    const val OP_PAIR_USB: Byte = 0x26
    const val OP_PAIR_USB_RESP: Byte = 0x27
    const val OP_PAIR_FAIL: Byte = 0x2F

    const val BTN_LEFT: Int = 1
    const val BTN_RIGHT: Int = 2
    const val BTN_MIDDLE: Int = 3
    const val BTN_X1: Int = 4
    const val BTN_X2: Int = 5

    const val ZOOM_END: Int = 0
    const val ZOOM_START: Int = 1
    const val ZOOM_DELTA: Int = 2

    const val KEY_FLAG_DOWN: Int = 0x01
    const val KEY_FLAG_EXTENDED: Int = 0x02

    // Common Windows Virtual-Key & Scan codes for touchpad multi-finger gestures
    const val VK_TAB = 0x09
    const val VK_SHIFT = 0x10
    const val VK_CONTROL = 0x11
    const val VK_MENU = 0x12       // Alt
    const val VK_LWIN = 0x5B
    const val VK_LEFT = 0x25
    const val VK_RIGHT = 0x27
    const val VK_A = 0x41
    const val VK_D = 0x44
    const val VK_N = 0x4E
    const val VK_S = 0x53

    const val SCAN_TAB = 0x0F
    const val SCAN_LSHIFT = 0x2A
    const val SCAN_LCTRL = 0x1D
    const val SCAN_LALT = 0x38
    const val SCAN_LWIN = 0x5B
    const val SCAN_LEFT = 0x4B
    const val SCAN_RIGHT = 0x4D
    const val SCAN_A = 0x1E
    const val SCAN_D = 0x20
    const val SCAN_N = 0x31
    const val SCAN_S = 0x1F

    fun writeHello(buf: ByteArray, offset: Int, apiLevel: Int, deviceName: String): Int {
        val nameBytes = deviceName.toByteArray(Charsets.UTF_8)
        val nameLen = nameBytes.size.coerceAtMost(64)
        var p = offset
        buf[p++] = OP_HELLO
        buf[p++] = PROTOCOL_VERSION.toByte()
        p = putU16(buf, p, apiLevel)
        buf[p++] = nameLen.toByte()
        System.arraycopy(nameBytes, 0, buf, p, nameLen)
        return p + nameLen - offset
    }

    fun writeMove(
        buf: ByteArray,
        offset: Int,
        seq: Int,
        dx: Int,
        dy: Int,
        probeId: Int,
        clientAgeUs: Int
    ): Int {
        var p = offset
        buf[p++] = OP_MOVE
        p = putI32(buf, p, seq)
        p = putI16(buf, p, dx.coerceIn(-32767, 32767))
        p = putI16(buf, p, dy.coerceIn(-32767, 32767))
        p = putI32(buf, p, probeId)
        p = putI32(buf, p, clientAgeUs)
        return p - offset
    }

    fun writeScroll(
        buf: ByteArray,
        offset: Int,
        seq: Int,
        sx: Int,
        sy: Int,
        probeId: Int,
        clientAgeUs: Int
    ): Int {
        var p = offset
        buf[p++] = OP_SCROLL
        p = putI32(buf, p, seq)
        p = putI16(buf, p, sx.coerceIn(-32767, 32767))
        p = putI16(buf, p, sy.coerceIn(-32767, 32767))
        p = putI32(buf, p, probeId)
        p = putI32(buf, p, clientAgeUs)
        return p - offset
    }

    fun writeZoom(buf: ByteArray, offset: Int, phase: Int, delta: Int): Int {
        var p = offset
        buf[p++] = OP_ZOOM
        buf[p++] = phase.toByte()
        p = putI16(buf, p, delta.coerceIn(-32767, 32767))
        return p - offset
    }

    fun writeButton(
        buf: ByteArray,
        offset: Int,
        btn: Int,
        down: Boolean,
        probeId: Int,
        clientAgeUs: Int
    ): Int {
        var p = offset
        buf[p++] = OP_BUTTON
        buf[p++] = btn.toByte()
        buf[p++] = if (down) 1 else 0
        p = putI32(buf, p, probeId)
        p = putI32(buf, p, clientAgeUs)
        return p - offset
    }

    fun writeKey(
        buf: ByteArray,
        offset: Int,
        vk: Int,
        scan: Int,
        down: Boolean,
        extended: Boolean,
        probeId: Int,
        clientAgeUs: Int
    ): Int {
        var p = offset
        buf[p++] = OP_KEY
        p = putU16(buf, p, vk)
        p = putU16(buf, p, scan)
        var flags = 0
        if (down) flags = flags or KEY_FLAG_DOWN
        if (extended) flags = flags or KEY_FLAG_EXTENDED
        buf[p++] = flags.toByte()
        p = putI32(buf, p, probeId)
        p = putI32(buf, p, clientAgeUs)
        return p - offset
    }

    /**
     * Writes an atomic shortcut combo: (vk, scan, extended) entries packed in pairs/triples.
     */
    fun writeCombo(
        buf: ByteArray,
        offset: Int,
        vks: IntArray,
        scans: IntArray,
        extendeds: BooleanArray,
        count: Int
    ): Int {
        var p = offset
        buf[p++] = OP_COMBO
        buf[p++] = count.toByte()
        for (i in 0 until count) {
            p = putU16(buf, p, vks[i])
            p = putU16(buf, p, scans[i])
            buf[p++] = if (extendeds[i]) 1 else 0
        }
        return p - offset
    }

    fun writeReleaseAll(buf: ByteArray, offset: Int): Int {
        buf[offset] = OP_RELEASE_ALL
        return 1
    }

    fun writePing(buf: ByteArray, offset: Int, probeId: Int): Int {
        buf[offset] = OP_PING
        putI32(buf, offset + 1, probeId)
        return 5
    }

    fun putU16(buf: ByteArray, offset: Int, v: Int): Int {
        buf[offset] = ((v ushr 8) and 0xFF).toByte()
        buf[offset + 1] = (v and 0xFF).toByte()
        return offset + 2
    }

    fun putI16(buf: ByteArray, offset: Int, v: Int): Int = putU16(buf, offset, v)

    fun putI32(buf: ByteArray, offset: Int, v: Int): Int {
        buf[offset] = ((v ushr 24) and 0xFF).toByte()
        buf[offset + 1] = ((v ushr 16) and 0xFF).toByte()
        buf[offset + 2] = ((v ushr 8) and 0xFF).toByte()
        buf[offset + 3] = (v and 0xFF).toByte()
        return offset + 4
    }

    fun getU16(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 8) or (buf[offset + 1].toInt() and 0xFF)

    fun getI32(buf: ByteArray, offset: Int): Int =
        ((buf[offset].toInt() and 0xFF) shl 24) or
            ((buf[offset + 1].toInt() and 0xFF) shl 16) or
            ((buf[offset + 2].toInt() and 0xFF) shl 8) or
            (buf[offset + 3].toInt() and 0xFF)
}

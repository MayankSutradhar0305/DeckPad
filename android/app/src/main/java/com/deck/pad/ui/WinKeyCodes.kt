package com.deck.pad.ui

/**
 * Windows Virtual-Key (VK), hardware scan code, and extended-key mapping.
 * Also maps HID Usage IDs (for Phase 3 Bluetooth HID reuse!).
 */
data class KeySpec(
    val id: String,
    val label: String,
    val subLabel: String = "",
    val fnLabel: String = "",
    val vk: Int,
    val scan: Int,
    val extended: Boolean = false,
    val fnVk: Int = 0,
    val fnScan: Int = 0,
    val fnExtended: Boolean = false,
    val hidUsage: Int = 0,
    val fnHidUsage: Int = 0,
    val isMod: Boolean = false,
    val isFn: Boolean = false,
    val isRepeat: Boolean = true,
    val weight: Float = 1f
)

object WinKeyCodes {
    // Modifiers
    const val VK_LSHIFT = 0xA0
    const val VK_LCONTROL = 0xA2
    const val VK_LMENU = 0xA4
    const val VK_LWIN = 0x5B

    const val SCAN_LSHIFT = 0x2A
    const val SCAN_LCTRL = 0x1D
    const val SCAN_LALT = 0x38
    const val SCAN_LWIN = 0x5B

    private val byToken = HashMap<String, Triple<Int, Int, Boolean>>(96)
    private val hidByVk = HashMap<Int, Int>(96)

    init {
        fun reg(token: String, vk: Int, scan: Int, ext: Boolean = false, hid: Int = 0) {
            byToken[token] = Triple(vk, scan, ext)
            if (hid != 0) hidByVk[vk] = hid
        }

        // Modifiers (aliases compatible with v0.1 server.py)
        reg("shift", VK_LSHIFT, SCAN_LSHIFT, false, 0xE1)
        reg("lshift", VK_LSHIFT, SCAN_LSHIFT, false, 0xE1)
        reg("ctrl", VK_LCONTROL, SCAN_LCTRL, false, 0xE0)
        reg("lctrl", VK_LCONTROL, SCAN_LCTRL, false, 0xE0)
        reg("alt", VK_LMENU, SCAN_LALT, false, 0xE2)
        reg("lalt", VK_LMENU, SCAN_LALT, false, 0xE2)
        reg("win", VK_LWIN, SCAN_LWIN, true, 0xE3)
        reg("cmd", VK_LWIN, SCAN_LWIN, true, 0xE3)

        // Generic & right-side VK modifier aliases for BT HID combo lookup
        hidByVk[0x10] = 0xE1 // VK_SHIFT
        hidByVk[0x11] = 0xE0 // VK_CONTROL
        hidByVk[0x12] = 0xE2 // VK_MENU
        hidByVk[0xA1] = 0xE5 // VK_RSHIFT
        hidByVk[0xA3] = 0xE4 // VK_RCONTROL
        hidByVk[0xA5] = 0xE6 // VK_RMENU

        // Control & Nav
        reg("esc", 0x1B, 0x01, false, 0x29)
        reg("tab", 0x09, 0x0F, false, 0x2B)
        reg("backspace", 0x08, 0x0E, false, 0x2A)
        reg("enter", 0x0D, 0x1C, false, 0x28)
        reg("space", 0x20, 0x39, false, 0x2C)
        reg("caps", 0x14, 0x3A, false, 0x39)
        reg("delete", 0x2E, 0x53, true, 0x4C)
        reg("del", 0x2E, 0x53, true, 0x4C)
        reg("insert", 0x2D, 0x52, true, 0x49)
        reg("home", 0x24, 0x47, true, 0x4A)
        reg("end", 0x23, 0x4F, true, 0x4D)
        reg("page_up", 0x21, 0x49, true, 0x4B)
        reg("pgup", 0x21, 0x49, true, 0x4B)
        reg("page_down", 0x22, 0x51, true, 0x4E)
        reg("pgdn", 0x22, 0x51, true, 0x4E)
        reg("up", 0x26, 0x48, true, 0x52)
        reg("down", 0x28, 0x50, true, 0x51)
        reg("left", 0x25, 0x4B, true, 0x50)
        reg("right", 0x27, 0x4D, true, 0x4F)
        reg("prtsc", 0x2C, 0x37, true, 0x46)
        reg("menu", 0x5D, 0x5D, true, 0x65)

        // Function keys
        for (i in 1..12) {
            val scan = if (i <= 10) 0x3A + i else if (i == 11) 0x57 else 0x58
            reg("f$i", 0x6F + i, scan, false, 0x39 + i)
        }

        // Media keys (VK_VOLUME_*, VK_MEDIA_*)
        reg("mute", 0xAD, 0x20, true, 0x7F)
        reg("voldown", 0xAE, 0x2E, true, 0x81)
        reg("volup", 0xAF, 0x30, true, 0x80)
        reg("next", 0xB0, 0x19, true, 0xB5)
        reg("prev", 0xB1, 0x10, true, 0xB6)
        reg("play", 0xB3, 0x22, true, 0xCD)

        // Numbers
        reg("1", 0x31, 0x02, false, 0x1E)
        reg("2", 0x32, 0x03, false, 0x1F)
        reg("3", 0x33, 0x04, false, 0x20)
        reg("4", 0x34, 0x05, false, 0x21)
        reg("5", 0x35, 0x06, false, 0x22)
        reg("6", 0x36, 0x07, false, 0x23)
        reg("7", 0x37, 0x08, false, 0x24)
        reg("8", 0x38, 0x09, false, 0x25)
        reg("9", 0x39, 0x0A, false, 0x26)
        reg("0", 0x30, 0x0B, false, 0x27)

        // Letters (US-QWERTY scan codes)
        val letterScans = mapOf(
            'a' to 0x1E, 'b' to 0x30, 'c' to 0x2E, 'd' to 0x20, 'e' to 0x12,
            'f' to 0x21, 'g' to 0x22, 'h' to 0x23, 'i' to 0x17, 'j' to 0x24,
            'k' to 0x25, 'l' to 0x26, 'm' to 0x32, 'n' to 0x31, 'o' to 0x18,
            'p' to 0x19, 'q' to 0x10, 'r' to 0x13, 's' to 0x1F, 't' to 0x14,
            'u' to 0x16, 'v' to 0x2F, 'w' to 0x11, 'x' to 0x2D, 'y' to 0x15,
            'z' to 0x2C
        )
        for ((ch, sc) in letterScans) {
            val vk = ch.uppercaseChar().code
            val hid = 0x04 + (ch - 'a')
            reg(ch.toString(), vk, sc, false, hid)
        }

        // Punctuation
        reg("`", 0xC0, 0x29, false, 0x35)
        reg("-", 0xBD, 0x0C, false, 0x2D)
        reg("=", 0xBB, 0x0D, false, 0x2E)
        reg("[", 0xDB, 0x1A, false, 0x2F)
        reg("]", 0xDD, 0x1B, false, 0x30)
        reg("\\", 0xDC, 0x2B, false, 0x31)
        reg(";", 0xBA, 0x27, false, 0x33)
        reg("'", 0xDE, 0x28, false, 0x34)
        reg(",", 0xBC, 0x33, false, 0x36)
        reg(".", 0xBE, 0x34, false, 0x37)
        reg("/", 0xBF, 0x35, false, 0x38)
    }

    fun lookup(token: String): Triple<Int, Int, Boolean>? = byToken[token.trim().lowercase()]

    fun hidForVk(vk: Int): Int = hidByVk[vk] ?: 0

    fun key(
        token: String,
        label: String = token.uppercase(),
        weight: Float = 1f,
        fnToken: String = "",
        fnLabel: String = fnToken.uppercase(),
        subLabel: String = "",
        isMod: Boolean = false,
        isFn: Boolean = false,
        isRepeat: Boolean = true
    ): KeySpec {
        val t = lookup(token) ?: Triple(0, 0, false)
        val f = if (fnToken.isNotEmpty()) lookup(fnToken) else null
        return KeySpec(
            id = token,
            label = label,
            subLabel = subLabel,
            fnLabel = fnLabel,
            vk = t.first,
            scan = t.second,
            extended = t.third,
            fnVk = f?.first ?: 0,
            fnScan = f?.second ?: 0,
            fnExtended = f?.third ?: false,
            hidUsage = hidForVk(t.first),
            fnHidUsage = if (f != null) hidForVk(f.first) else 0,
            isMod = isMod,
            isFn = isFn,
            isRepeat = isRepeat && !isMod && !isFn,
            weight = weight
        )
    }

    fun parseCombo(comboStr: String, vksOut: IntArray, scansOut: IntArray, extsOut: BooleanArray): Int {
        val parts = comboStr.split('+')
        var count = 0
        for (raw in parts) {
            val spec = lookup(raw) ?: continue
            if (count >= vksOut.size) break
            vksOut[count] = spec.first
            scansOut[count] = spec.second
            extsOut[count] = spec.third
            count++
        }
        return count
    }
}

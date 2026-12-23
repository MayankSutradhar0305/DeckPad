package com.deck.pad.ui

import android.graphics.RectF
import android.os.SystemClock
import android.view.View
import com.deck.pad.model.SettingsStore
import com.deck.pad.transport.Transport

data class ShortcutItem(
    val label: String,
    val combo: String
)

/**
 * Zero-allocation virtual keyboard + shortcut deck engine rendered by DeckPadView.
 * Supports:
 * - Tablet Landscape Cockpit (60% QWERTY, shortcut deck, center pad, nav cluster)
 * - Tablet Handheld Split-Thumb around center pad
 * - Tablet Pad Mode (shortcut rail + large pad + buttons)
 * - Phone Portrait (55% pad + compact keyboard)
 * - Phone Landscape (Full Keyboard vs One-Thumb Full Pad)
 * - Sticky, Lockable, and Chorded modifiers; key repeat; Fn layer
 */
class KeyboardEngine(
    private val hostView: View,
    private val haptics: HapticsEngine,
    private val transportProvider: () -> Transport?,
    private val onVisualDirty: () -> Unit
) {
    enum class ModState { OFF, STICKY, LOCKED }

    data class KeySlot(
        val rect: RectF = RectF(),
        var spec: KeySpec? = null,
        var shortcutCombo: String = "",
        var shortCombo: String = "",
        var shortcutLabel: String = "",
        var actionTag: Int = ACTION_KEY,
        var pressed: Boolean = false,
        var downVk: Int = 0,
        var downScan: Int = 0,
        var downExt: Boolean = false
    )

    companion object {
        const val ACTION_KEY = 0
        const val ACTION_SHORTCUT = 1
        const val ACTION_BTN_L = 2
        const val ACTION_BTN_M = 3
        const val ACTION_BTN_R = 4
        const val ACTION_BTN_DRAG = 5

        const val MOD_SHIFT = 0
        const val MOD_CTRL = 1
        const val MOD_ALT = 2
        const val MOD_WIN = 3

        private const val MAX_KEYS = 128
        private const val REPEAT_INITIAL_MS = 360L
        private const val REPEAT_INTERVAL_MS = 45L
    }

    val slots = Array(MAX_KEYS) { KeySlot() }
    var slotCount = 0
        private set

    // Modifier states
    val modStates = Array(4) { ModState.OFF }
    private val modChorded = BooleanArray(4)
    private val modDownTimeMs = LongArray(4)
    private val modPhysHoldActive = BooleanArray(4)

    var fnActive = false
        private set
    private var fnPhysHeld = false
    private var fnChorded = false
    val isFnEffective: Boolean get() = fnActive || fnPhysHeld

    // Shortcut deck items (editable in Phase 4 / ProfileStore)
    var shortcuts: List<ShortcutItem> = defaultShortcuts()

    // Active pointer tracking (pointer id -> slot index)
    private val maxPtrs = 12
    private val ptrIds = IntArray(maxPtrs) { -1 }
    private val ptrSlot = IntArray(maxPtrs) { -1 }

    // Repeat state for most recent repeatable key held
    private var repeatingSlotIdx = -1
    private var repeatFired = false
    private val repeatRunnable = object : Runnable {
        override fun run() {
            val idx = repeatingSlotIdx
            if (idx < 0 || idx >= slotCount) return
            val slot = slots[idx]
            val spec = slot.spec ?: return
            if (!slot.pressed || !spec.isRepeat) return
            repeatFired = true
            val t = transportProvider()
            if (t != null) {
                val vk = activeVk(spec)
                val scan = activeScan(spec)
                val ext = activeExt(spec)
                t.sendKey(vk, scan, true, ext, System.nanoTime(), SystemClock.uptimeMillis())
            }
            hostView.postDelayed(this, REPEAT_INTERVAL_MS)
        }
    }

    private var density: Float = 1f

    // Pre-allocated combo buffers (zero allocs on touch)
    private val comboVks = IntArray(8)
    private val comboScans = IntArray(8)
    private val comboExts = BooleanArray(8)

    fun defaultShortcuts(): List<ShortcutItem> = listOf(
        ShortcutItem("Copy", "ctrl+c"),
        ShortcutItem("Paste", "ctrl+v"),
        ShortcutItem("Undo", "ctrl+z"),
        ShortcutItem("Save", "ctrl+s"),
        ShortcutItem("Switch", "alt+tab"),
        ShortcutItem("Desk", "win+d"),
        ShortcutItem("Find", "ctrl+f"),
        ShortcutItem("Close", "ctrl+w")
    )

    fun buildLayout(
        layout: SettingsStore.LayoutMode,
        safeL: Float,
        padTop: Float,
        safeR: Float,
        safeB: Float,
        density: Float,
        padRectOut: RectF,
        btnLOut: RectF,
        btnMOut: RectF,
        btnROut: RectF,
        btnDragOut: RectF
    ) {
        this.density = density
        slotCount = 0
        val gap = 4f * density
        val totalW = (safeR - safeL).coerceAtLeast(100f)
        val totalH = (safeB - padTop).coerceAtLeast(100f)
        val btnBarH = (38f * density).coerceAtMost(totalH * 0.12f)

        when (layout) {
            SettingsStore.LayoutMode.TABLET_PAD_STUDIO -> {
                // Trackpad-First Studio:
                // - Top slim bar (42dp): 8 active shortcuts + ESC / TAB / BKSP / ENTER
                // - Left thumb column (74dp): sticky/chord modifiers SHIFT, CTRL, ALT, WIN + FN
                // - Right compact rail (74dp): Arrows + PGUP / PGDN / DEL / VOL- / VOL+
                // - Giant uninterrupted center Touchpad (~75% of screen!) + slim mouse bar
                val topStripH = (42f * density).coerceAtMost(totalH * 0.11f)
                val sideW = (76f * density).coerceIn(58f * density, totalW * 0.11f)
                val mainTop = padTop + topStripH + gap * 1.5f
                val centerL = safeL + sideW + gap * 1.8f
                val centerR = safeR - sideW - gap * 1.8f

                buildStudioTopStrip(safeL, padTop, safeR, padTop + topStripH, gap)
                buildStudioLeftMods(safeL, mainTop, safeL + sideW, safeB, gap)
                layoutPadWithBar(centerL, mainTop, centerR, safeB, gap, btnBarH, padRectOut, btnLOut, btnMOut, btnROut, btnDragOut)
                buildStudioRightNav(safeR - sideW, mainTop, safeR, safeB, gap)
            }

            SettingsStore.LayoutMode.TABLET_COCKPIT -> {
                // Ergonomic BOTH Cockpit: 50.5% spacious ANSI keyboard top + 49.5% wide trackpad bottom
                val keyGap = 5.2f * density
                val kbH = (totalH * 0.505f).coerceIn(250f * density, 360f * density)
                val bottomTop = padTop + kbH + gap * 2.0f
                buildFullQwerty(safeL, padTop, safeR, padTop + kbH, keyGap, includeArrowsInKb = false, escOnTopStrip = false)

                val leftW = (totalW * 0.125f).coerceAtMost(142f * density)
                val rightW = (totalW * 0.145f).coerceAtMost(174f * density)
                val centerL = safeL + leftW + gap * 1.8f
                val centerR = safeR - rightW - gap * 1.8f

                buildShortcutGrid(safeL, bottomTop, safeL + leftW, safeB, cols = 1, rows = 6, gap = gap)
                layoutPadWithBar(centerL, bottomTop, centerR, safeB, gap, btnBarH * 0.94f, padRectOut, btnLOut, btnMOut, btnROut, btnDragOut)
                buildCompactNavCluster(safeR - rightW, bottomTop, safeR, safeB, gap)
            }

            SettingsStore.LayoutMode.TABLET_PORTRAIT -> {
                // Ergonomic Portrait BOTH: 52% spacious top Trackpad + slim shortcut strip + wider 13U Portrait QWERTY bottom
                val keyGap = 5.0f * density
                val padSectionH = totalH * 0.51f
                val stripH = (34f * density).coerceAtMost(totalH * 0.055f)
                val stripTop = padTop + padSectionH + gap * 1.3f
                val kbTop = stripTop + stripH + gap * 1.4f

                layoutPadWithBar(safeL, padTop, safeR, padTop + padSectionH, gap, btnBarH * 0.95f, padRectOut, btnLOut, btnMOut, btnROut, btnDragOut)
                buildShortcutGrid(safeL, stripTop, safeR, stripTop + stripH, cols = 8, rows = 1, gap = gap)
                buildPortraitTabletQwerty(safeL, kbTop, safeR, safeB, keyGap)
            }

            SettingsStore.LayoutMode.TABLET_SPLIT_THUMB -> {
                // Wider 50% central trackpad between left & right thumb halves
                val sideW = totalW * 0.245f
                val centerL = safeL + sideW + gap * 1.8f
                val centerR = safeR - sideW - gap * 1.8f
                buildSplitHalfLeft(safeL, padTop, safeL + sideW, safeB, gap)
                layoutPadWithBar(centerL, padTop, centerR, safeB, gap, btnBarH, padRectOut, btnLOut, btnMOut, btnROut, btnDragOut)
                buildSplitHalfRight(safeR - sideW, padTop, safeR, safeB, gap)
            }

            SettingsStore.LayoutMode.TABLET_PAD -> {
                if (totalW >= totalH) {
                    val railW = (totalW * 0.135f).coerceIn(82f * density, 145f * density)
                    buildShortcutGrid(safeL, padTop, safeL + railW, safeB, cols = 1, rows = 8, gap = gap)
                    layoutPadWithBar(safeL + railW + gap * 1.8f, padTop, safeR, safeB, gap, btnBarH * 1.1f, padRectOut, btnLOut, btnMOut, btnROut, btnDragOut)
                } else {
                    val stripH = (38f * density).coerceAtMost(totalH * 0.08f)
                    buildShortcutGrid(safeL, padTop, safeR, padTop + stripH, cols = 8, rows = 1, gap = gap)
                    layoutPadWithBar(safeL, padTop + stripH + gap * 1.6f, safeR, safeB, gap, btnBarH * 1.05f, padRectOut, btnLOut, btnMOut, btnROut, btnDragOut)
                }
            }

            SettingsStore.LayoutMode.TABLET_KEYS -> {
                padRectOut.setEmpty()
                btnLOut.setEmpty(); btnMOut.setEmpty(); btnROut.setEmpty(); btnDragOut.setEmpty()
                val keyGap = 6.0f * density
                if (totalW >= totalH) {
                    // Landscape Hardware ANSI KEYS: ESC + Shortcut Bar + ergonomic 15.0U ANSI keyboard (comfortable square-ish key aspect)
                    val stripH = (42f * density).coerceAtMost(totalH * 0.09f)
                    buildKeysTopStrip(safeL, padTop, safeR, padTop + stripH, gap)
                    val deckBottom = padTop + stripH + gap * 2.0f
                    val availH = (safeB - deckBottom).coerceAtLeast(180f * density)
                    val idealKbH = (440f * density).coerceAtMost(availH)
                    val kbTop = deckBottom + (availH - idealKbH) * 0.42f
                    buildFullQwerty(safeL, kbTop, safeR, kbTop + idealKbH, keyGap, includeArrowsInKb = true, escOnTopStrip = true)
                } else {
                    // Portrait Tablet KEYS: wide 13U ergonomics + utility/punctuation strip + shortcut bar
                    val stripH = (38f * density).coerceAtMost(totalH * 0.07f)
                    buildKeysTopStrip(safeL, padTop, safeR, padTop + stripH, gap)
                    val extraTop = padTop + stripH + gap * 1.5f
                    val utilH = (44f * density).coerceAtMost(totalH * 0.07f)
                    buildPortraitPunctuationRow(safeL, extraTop, safeR, extraTop + utilH, keyGap)
                    val kbAreaTop = extraTop + utilH + gap * 1.8f
                    val availH = (safeB - kbAreaTop).coerceAtLeast(220f * density)
                    val idealKbH = (430f * density).coerceAtMost(availH)
                    val kbTop = kbAreaTop + (availH - idealKbH) * 0.35f
                    buildPortraitTabletQwerty(safeL, kbTop, safeR, kbTop + idealKbH, keyGap)
                }
            }

            SettingsStore.LayoutMode.PHONE_PORTRAIT -> {
                if (totalW > totalH) {
                    // Phone landscape BOTH: compact top QWERTY + wide bottom trackpad
                    val kbH = totalH * 0.45f
                    buildCompactPhoneQwerty(safeL, padTop, safeR, padTop + kbH, gap)
                    layoutPadWithBar(safeL, padTop + kbH + gap * 1.4f, safeR, safeB, gap, btnBarH * 0.88f, padRectOut, btnLOut, btnMOut, btnROut, btnDragOut)
                } else {
                    val padSectionH = totalH * 0.60f
                    layoutPadWithBar(safeL, padTop, safeR, padTop + padSectionH, gap, btnBarH * 0.92f, padRectOut, btnLOut, btnMOut, btnROut, btnDragOut)
                    buildCompactPhoneQwerty(safeL, padTop + padSectionH + gap * 1.4f, safeR, safeB, gap)
                }
            }

            SettingsStore.LayoutMode.PHONE_LANDSCAPE_KEYS -> {
                padRectOut.setEmpty()
                btnLOut.setEmpty(); btnMOut.setEmpty(); btnROut.setEmpty(); btnDragOut.setEmpty()
                if (totalW >= totalH) {
                    buildFullQwerty(safeL, padTop, safeR, safeB, gap, includeArrowsInKb = true)
                } else {
                    buildCompactPhoneQwerty(safeL, padTop, safeR, safeB, gap)
                }
            }

            SettingsStore.LayoutMode.PAD_ONLY, SettingsStore.LayoutMode.AUTO -> {
                layoutPadWithBar(safeL, padTop, safeR, safeB, gap, btnBarH * 1.08f, padRectOut, btnLOut, btnMOut, btnROut, btnDragOut)
            }
        }
    }

    private fun layoutPadWithBar(
        l: Float, t: Float, r: Float, b: Float,
        gap: Float, barH: Float,
        padOut: RectF, btnLOut: RectF, btnMOut: RectF, btnROut: RectF, btnDragOut: RectF
    ) {
        val barTop = b - barH
        padOut.set(l, t, r, barTop - gap)
        val w = (r - l).coerceAtLeast(40f)
        val wL = (w - gap * 3f) * 0.32f
        val wM = (w - gap * 3f) * 0.16f
        val wR = (w - gap * 3f) * 0.32f
        btnLOut.set(l, barTop, l + wL, b)
        btnMOut.set(btnLOut.right + gap, barTop, btnLOut.right + gap + wM, b)
        btnROut.set(btnMOut.right + gap, barTop, btnMOut.right + gap + wR, b)
        btnDragOut.set(btnROut.right + gap, barTop, r, b)
    }

    private fun addKeyRow(keys: List<KeySpec>, l: Float, t: Float, r: Float, b: Float, gap: Float) {
        var totalWeight = 0f
        for (k in keys) totalWeight += k.weight
        val availW = (r - l) - gap * (keys.size - 1).coerceAtLeast(0)
        var x = l
        for (i in keys.indices) {
            val k = keys[i]
            val kw = availW * (k.weight / totalWeight)
            if (slotCount < MAX_KEYS) {
                val s = slots[slotCount++]
                s.rect.set(x, t, x + kw, b)
                s.spec = k
                s.actionTag = ACTION_KEY
                s.shortcutCombo = ""
                s.shortcutLabel = ""
                s.pressed = false
            }
            x += kw + gap
        }
    }

    /**
     * Standard 15.0U ANSI Staggered Desktop/Laptop Layout:
     * Row 0 (15.0U): `/~ (or ESC/~) + 1..= (12U) + Backspace (2.0U)
     * Row 1 (15.0U): Tab (1.5U) + Q..P [ ] (12U) + \ (1.5U) -> exact +0.5U stagger
     * Row 2 (15.0U): Caps (1.75U) + A..' (11U) + Enter (2.25U) -> exact +0.25U home stagger
     * Row 3 (15.0U): LShift (2.25U) + Z../ (10U) + RShift (1.75U+Up or 2.75U) -> exact +0.5U stagger
     * Row 4 (15.0U): Ctrl(1.25) + Win(1.25) + Alt(1.25) + Space(6.25) + right mods/arrows (5.0U)
     */
    private fun buildFullQwerty(
        l: Float,
        t: Float,
        r: Float,
        b: Float,
        gap: Float,
        includeArrowsInKb: Boolean,
        escOnTopStrip: Boolean = false
    ) {
        val topLeftKey = if (escOnTopStrip) {
            WinKeyCodes.key("`", "`", 1.0f, "esc", "ESC", subLabel = "~")
        } else {
            WinKeyCodes.key("esc", "ESC", 1.0f, "`", "`", subLabel = "~")
        }
        val row0 = listOf(
            topLeftKey,
            WinKeyCodes.key("1", "1", 1f, "f1", "F1", subLabel = "!"),
            WinKeyCodes.key("2", "2", 1f, "f2", "F2", subLabel = "@"),
            WinKeyCodes.key("3", "3", 1f, "f3", "F3", subLabel = "#"),
            WinKeyCodes.key("4", "4", 1f, "f4", "F4", subLabel = "$"),
            WinKeyCodes.key("5", "5", 1f, "f5", "F5", subLabel = "%"),
            WinKeyCodes.key("6", "6", 1f, "f6", "F6", subLabel = "^"),
            WinKeyCodes.key("7", "7", 1f, "f7", "F7", subLabel = "&"),
            WinKeyCodes.key("8", "8", 1f, "f8", "F8", subLabel = "*"),
            WinKeyCodes.key("9", "9", 1f, "f9", "F9", subLabel = "("),
            WinKeyCodes.key("0", "0", 1f, "f10", "F10", subLabel = ")"),
            WinKeyCodes.key("-", "-", 1f, "f11", "F11", subLabel = "_"),
            WinKeyCodes.key("=", "=", 1f, "f12", "F12", subLabel = "+"),
            WinKeyCodes.key("backspace", "⌫", 2.0f, "delete", "DEL")
        )
        val row1 = listOf(
            WinKeyCodes.key("tab", "TAB", 1.5f),
            WinKeyCodes.key("q", "Q"), WinKeyCodes.key("w", "W"), WinKeyCodes.key("e", "E"),
            WinKeyCodes.key("r", "R"), WinKeyCodes.key("t", "T"), WinKeyCodes.key("y", "Y"),
            WinKeyCodes.key("u", "U"), WinKeyCodes.key("i", "I"), WinKeyCodes.key("o", "O"),
            WinKeyCodes.key("p", "P"),
            WinKeyCodes.key("[", "[", subLabel = "{"),
            WinKeyCodes.key("]", "]", subLabel = "}"),
            WinKeyCodes.key("\\", "\\", 1.5f, subLabel = "|")
        )
        val row2 = listOf(
            WinKeyCodes.key("caps", "CAPS", 1.75f, isRepeat = false),
            WinKeyCodes.key("a", "A"), WinKeyCodes.key("s", "S"), WinKeyCodes.key("d", "D"),
            WinKeyCodes.key("f", "F"), WinKeyCodes.key("g", "G"), WinKeyCodes.key("h", "H"),
            WinKeyCodes.key("j", "J"), WinKeyCodes.key("k", "K"), WinKeyCodes.key("l", "L"),
            WinKeyCodes.key(";", ";", subLabel = ":"),
            WinKeyCodes.key("'", "'", subLabel = "\""),
            WinKeyCodes.key("enter", "ENTER", 2.25f)
        )
        val row3 = if (includeArrowsInKb) {
            listOf(
                WinKeyCodes.key("shift", "SHIFT", 2.25f, isMod = true),
                WinKeyCodes.key("z", "Z"), WinKeyCodes.key("x", "X"), WinKeyCodes.key("c", "C"),
                WinKeyCodes.key("v", "V"), WinKeyCodes.key("b", "B"), WinKeyCodes.key("n", "N"),
                WinKeyCodes.key("m", "M"),
                WinKeyCodes.key(",", ",", subLabel = "<"),
                WinKeyCodes.key(".", ".", subLabel = ">"),
                WinKeyCodes.key("/", "/", subLabel = "?"),
                WinKeyCodes.key("shift", "SHIFT", 1.75f, isMod = true),
                WinKeyCodes.key("up", "↑", 1.0f, "page_up", "PU")
            )
        } else {
            listOf(
                WinKeyCodes.key("shift", "SHIFT", 2.25f, isMod = true),
                WinKeyCodes.key("z", "Z"), WinKeyCodes.key("x", "X"), WinKeyCodes.key("c", "C"),
                WinKeyCodes.key("v", "V"), WinKeyCodes.key("b", "B"), WinKeyCodes.key("n", "N"),
                WinKeyCodes.key("m", "M"),
                WinKeyCodes.key(",", ",", subLabel = "<"),
                WinKeyCodes.key(".", ".", subLabel = ">"),
                WinKeyCodes.key("/", "/", subLabel = "?"),
                WinKeyCodes.key("shift", "SHIFT", 2.75f, isMod = true)
            )
        }
        val row4 = if (includeArrowsInKb) {
            listOf(
                WinKeyCodes.key("ctrl", "CTRL", 1.25f, isMod = true),
                WinKeyCodes.key("win", "WIN", 1.25f, isMod = true),
                WinKeyCodes.key("alt", "ALT", 1.25f, isMod = true),
                WinKeyCodes.key("space", "SPACE", 6.25f),
                WinKeyCodes.key("alt", "ALT", 1.0f, isMod = true),
                WinKeyCodes.key("fn", "FN", 1.0f, isFn = true, isRepeat = false),
                WinKeyCodes.key("left", "←", 1.0f, "home", "HM"),
                WinKeyCodes.key("down", "↓", 1.0f, "page_down", "PD"),
                WinKeyCodes.key("right", "→", 1.0f, "end", "END")
            )
        } else {
            listOf(
                WinKeyCodes.key("ctrl", "CTRL", 1.25f, isMod = true),
                WinKeyCodes.key("win", "WIN", 1.25f, isMod = true),
                WinKeyCodes.key("alt", "ALT", 1.25f, isMod = true),
                WinKeyCodes.key("space", "SPACE", 6.25f),
                WinKeyCodes.key("alt", "ALT", 1.25f, isMod = true),
                WinKeyCodes.key("fn", "FN", 1.25f, isFn = true, isRepeat = false),
                WinKeyCodes.key("menu", "MENU", 1.25f, "prtsc", "PRTSC"),
                WinKeyCodes.key("ctrl", "CTRL", 1.25f, isMod = true)
            )
        }
        val rows = listOf(row0, row1, row2, row3, row4)
        val rowH = ((b - t) - gap * (rows.size - 1)) / rows.size
        var y = t
        for (row in rows) {
            addKeyRow(row, l, y, r, y + rowH, gap)
            y += rowH + gap
        }
    }

    /**
     * Wide-key 13.0U Portrait Tablet Layout (~24% wider letter targets than 15U in portrait).
     */
    private fun buildPortraitTabletQwerty(l: Float, t: Float, r: Float, b: Float, gap: Float) {
        val row0 = listOf(
            WinKeyCodes.key("esc", "ESC", 1.0f, "`", "`", subLabel = "~"),
            WinKeyCodes.key("1", "1", 1f, "f1", "F1", subLabel = "!"),
            WinKeyCodes.key("2", "2", 1f, "f2", "F2", subLabel = "@"),
            WinKeyCodes.key("3", "3", 1f, "f3", "F3", subLabel = "#"),
            WinKeyCodes.key("4", "4", 1f, "f4", "F4", subLabel = "$"),
            WinKeyCodes.key("5", "5", 1f, "f5", "F5", subLabel = "%"),
            WinKeyCodes.key("6", "6", 1f, "f6", "F6", subLabel = "^"),
            WinKeyCodes.key("7", "7", 1f, "f7", "F7", subLabel = "&"),
            WinKeyCodes.key("8", "8", 1f, "f8", "F8", subLabel = "*"),
            WinKeyCodes.key("9", "9", 1f, "f9", "F9", subLabel = "("),
            WinKeyCodes.key("0", "0", 1f, "f10", "F10", subLabel = ")"),
            WinKeyCodes.key("backspace", "⌫", 2.0f, "delete", "DEL")
        )
        val row1 = listOf(
            WinKeyCodes.key("tab", "TAB", 1.25f),
            WinKeyCodes.key("q", "Q"), WinKeyCodes.key("w", "W"), WinKeyCodes.key("e", "E"),
            WinKeyCodes.key("r", "R"), WinKeyCodes.key("t", "T"), WinKeyCodes.key("y", "Y"),
            WinKeyCodes.key("u", "U"), WinKeyCodes.key("i", "I"), WinKeyCodes.key("o", "O"),
            WinKeyCodes.key("p", "P"),
            WinKeyCodes.key("\\", "\\", 1.75f, "delete", "DEL", subLabel = "|")
        )
        val row2 = listOf(
            WinKeyCodes.key("caps", "CAPS", 1.5f, isRepeat = false),
            WinKeyCodes.key("a", "A"), WinKeyCodes.key("s", "S"), WinKeyCodes.key("d", "D"),
            WinKeyCodes.key("f", "F"), WinKeyCodes.key("g", "G"), WinKeyCodes.key("h", "H"),
            WinKeyCodes.key("j", "J"), WinKeyCodes.key("k", "K"), WinKeyCodes.key("l", "L"),
            WinKeyCodes.key(";", ";", 0.8f, "'", "'", subLabel = ":"),
            WinKeyCodes.key("enter", "ENTER", 1.7f)
        )
        val row3 = listOf(
            WinKeyCodes.key("shift", "SHIFT", 1.8f, isMod = true),
            WinKeyCodes.key("z", "Z"), WinKeyCodes.key("x", "X"), WinKeyCodes.key("c", "C"),
            WinKeyCodes.key("v", "V"), WinKeyCodes.key("b", "B"), WinKeyCodes.key("n", "N"),
            WinKeyCodes.key("m", "M"),
            WinKeyCodes.key(",", ",", 0.8f, "[", "[", subLabel = "<"),
            WinKeyCodes.key(".", ".", 0.8f, "]", "]", subLabel = ">"),
            WinKeyCodes.key("/", "/", 0.8f, "-", "-", subLabel = "?"),
            WinKeyCodes.key("shift", "SHIFT", 1.8f, isMod = true)
        )
        val row4 = listOf(
            WinKeyCodes.key("ctrl", "CTRL", 1.25f, isMod = true),
            WinKeyCodes.key("fn", "FN", 0.95f, isFn = true, isRepeat = false),
            WinKeyCodes.key("win", "WIN", 0.95f, isMod = true),
            WinKeyCodes.key("alt", "ALT", 0.95f, isMod = true),
            WinKeyCodes.key("space", "SPACE", 5.1f),
            WinKeyCodes.key("left", "←", 0.95f, "home", "HM"),
            WinKeyCodes.key("up", "↑", 0.95f, "page_up", "PU"),
            WinKeyCodes.key("down", "↓", 0.95f, "page_down", "PD"),
            WinKeyCodes.key("right", "→", 0.95f, "end", "END")
        )
        val rows = listOf(row0, row1, row2, row3, row4)
        val rowH = ((b - t) - gap * (rows.size - 1)) / rows.size
        var y = t
        for (row in rows) {
            addKeyRow(row, l, y, r, y + rowH, gap)
            y += rowH + gap
        }
    }

    private fun buildKeysTopStrip(l: Float, t: Float, r: Float, b: Float, gap: Float) {
        val escW = (54f * density).coerceAtMost((r - l) * 0.08f)
        addKeyRow(listOf(WinKeyCodes.key("esc", "ESC", 1f)), l, t, l + escW, b, gap)
        val scL = l + escW + gap * 1.5f
        val cols = shortcuts.size.coerceIn(1, 8)
        buildShortcutGrid(scL, t, r, b, cols = cols, rows = 1, gap = gap)
    }

    private fun buildPortraitPunctuationRow(l: Float, t: Float, r: Float, b: Float, gap: Float) {
        val row = listOf(
            WinKeyCodes.key("`", "`", 1f, subLabel = "~"),
            WinKeyCodes.key("-", "-", 1f, "f11", "F11", subLabel = "_"),
            WinKeyCodes.key("=", "=", 1f, "f12", "F12", subLabel = "+"),
            WinKeyCodes.key("[", "[", 1f, subLabel = "{"),
            WinKeyCodes.key("]", "]", 1f, subLabel = "}"),
            WinKeyCodes.key("'", "'", 1f, subLabel = "\""),
            WinKeyCodes.key("delete", "DEL", 1.15f, "prtsc", "PRTSC")
        )
        addKeyRow(row, l, t, r, b, gap)
    }

    private fun buildCompactPhoneQwerty(l: Float, t: Float, r: Float, b: Float, gap: Float) {
        val rows = listOf(
            listOf(
                WinKeyCodes.key("esc", "ESC", 1.1f),
                WinKeyCodes.key("tab", "TAB", 1.1f),
                WinKeyCodes.key("fn", "FN", 1.1f, isFn = true, isRepeat = false),
                WinKeyCodes.key("-", "-", 0.9f, "f11", "F11"),
                WinKeyCodes.key("/", "/", 0.9f, "f12", "F12"),
                WinKeyCodes.key("left", "←", 1f, "home", "HM"),
                WinKeyCodes.key("up", "↑", 1f, "page_up", "PU"),
                WinKeyCodes.key("down", "↓", 1f, "page_down", "PD"),
                WinKeyCodes.key("right", "→", 1f, "end", "END")
            ),
            listOf(
                WinKeyCodes.key("1", "1", 1f, "f1", "F1"),
                WinKeyCodes.key("2", "2", 1f, "f2", "F2"),
                WinKeyCodes.key("3", "3", 1f, "f3", "F3"),
                WinKeyCodes.key("4", "4", 1f, "f4", "F4"),
                WinKeyCodes.key("5", "5", 1f, "f5", "F5"),
                WinKeyCodes.key("6", "6", 1f, "f6", "F6"),
                WinKeyCodes.key("7", "7", 1f, "f7", "F7"),
                WinKeyCodes.key("8", "8", 1f, "f8", "F8"),
                WinKeyCodes.key("9", "9", 1f, "f9", "F9"),
                WinKeyCodes.key("0", "0", 1f, "f10", "F10")
            ),
            listOf(
                WinKeyCodes.key("q", "Q"), WinKeyCodes.key("w", "W"), WinKeyCodes.key("e", "E"),
                WinKeyCodes.key("r", "R"), WinKeyCodes.key("t", "T"), WinKeyCodes.key("y", "Y"),
                WinKeyCodes.key("u", "U"), WinKeyCodes.key("i", "I"), WinKeyCodes.key("o", "O"),
                WinKeyCodes.key("p", "P")
            ),
            listOf(
                WinKeyCodes.key("a", "A"), WinKeyCodes.key("s", "S"), WinKeyCodes.key("d", "D"),
                WinKeyCodes.key("f", "F"), WinKeyCodes.key("g", "G"), WinKeyCodes.key("h", "H"),
                WinKeyCodes.key("j", "J"), WinKeyCodes.key("k", "K"), WinKeyCodes.key("l", "L")
            ),
            listOf(
                WinKeyCodes.key("shift", "⇧", 1.5f, isMod = true),
                WinKeyCodes.key("z", "Z"), WinKeyCodes.key("x", "X"), WinKeyCodes.key("c", "C"),
                WinKeyCodes.key("v", "V"), WinKeyCodes.key("b", "B"), WinKeyCodes.key("n", "N"),
                WinKeyCodes.key("m", "M"),
                WinKeyCodes.key("backspace", "⌫", 1.5f, "delete", "DEL")
            ),
            listOf(
                WinKeyCodes.key("ctrl", "CTRL", 1.3f, isMod = true),
                WinKeyCodes.key("alt", "ALT", 1.1f, isMod = true),
                WinKeyCodes.key("win", "WIN", 1.1f, isMod = true),
                WinKeyCodes.key(",", ","),
                WinKeyCodes.key("space", "SPACE", 3.1f),
                WinKeyCodes.key(".", "."),
                WinKeyCodes.key("enter", "↵", 1.6f)
            )
        )
        val rowH = ((b - t) - gap * (rows.size - 1)) / rows.size
        var y = t
        for (row in rows) {
            addKeyRow(row, l, y, r, y + rowH, gap)
            y += rowH + gap
        }
    }

    private fun buildSplitHalfLeft(l: Float, t: Float, r: Float, b: Float, gap: Float) {
        val rows = listOf(
            listOf(
                WinKeyCodes.key("esc", "ESC"), WinKeyCodes.key("1", "1", 1f, "f1", "F1"),
                WinKeyCodes.key("2", "2", 1f, "f2", "F2"), WinKeyCodes.key("3", "3", 1f, "f3", "F3"),
                WinKeyCodes.key("4", "4", 1f, "f4", "F4"), WinKeyCodes.key("5", "5", 1f, "f5", "F5")
            ),
            listOf(
                WinKeyCodes.key("tab", "TAB", 1.3f), WinKeyCodes.key("q", "Q"), WinKeyCodes.key("w", "W"),
                WinKeyCodes.key("e", "E"), WinKeyCodes.key("r", "R"), WinKeyCodes.key("t", "T")
            ),
            listOf(
                WinKeyCodes.key("ctrl", "CTRL", 1.4f, isMod = true), WinKeyCodes.key("a", "A"), WinKeyCodes.key("s", "S"),
                WinKeyCodes.key("d", "D"), WinKeyCodes.key("f", "F"), WinKeyCodes.key("g", "G")
            ),
            listOf(
                WinKeyCodes.key("shift", "⇧", 1.5f, isMod = true), WinKeyCodes.key("z", "Z"), WinKeyCodes.key("x", "X"),
                WinKeyCodes.key("c", "C"), WinKeyCodes.key("v", "V"), WinKeyCodes.key("b", "B")
            ),
            listOf(
                WinKeyCodes.key("fn", "FN", 1.1f, isFn = true, isRepeat = false),
                WinKeyCodes.key("win", "WIN", 1.1f, isMod = true),
                WinKeyCodes.key("alt", "ALT", 1.1f, isMod = true),
                WinKeyCodes.key("space", "SPACE", 2.5f)
            )
        )
        val rowH = ((b - t) - gap * (rows.size - 1)) / rows.size
        var y = t
        for (row in rows) {
            addKeyRow(row, l, y, r, y + rowH, gap)
            y += rowH + gap
        }
    }

    private fun buildSplitHalfRight(l: Float, t: Float, r: Float, b: Float, gap: Float) {
        val rows = listOf(
            listOf(
                WinKeyCodes.key("6", "6", 1f, "f6", "F6"), WinKeyCodes.key("7", "7", 1f, "f7", "F7"),
                WinKeyCodes.key("8", "8", 1f, "f8", "F8"), WinKeyCodes.key("9", "9", 1f, "f9", "F9"),
                WinKeyCodes.key("0", "0", 1f, "f10", "F10"), WinKeyCodes.key("backspace", "⌫", 1.4f, "delete", "DEL")
            ),
            listOf(
                WinKeyCodes.key("y", "Y"), WinKeyCodes.key("u", "U"), WinKeyCodes.key("i", "I"),
                WinKeyCodes.key("o", "O"), WinKeyCodes.key("p", "P"), WinKeyCodes.key("\\", "\\", 1.2f)
            ),
            listOf(
                WinKeyCodes.key("h", "H"), WinKeyCodes.key("j", "J"), WinKeyCodes.key("k", "K"),
                WinKeyCodes.key("l", "L"), WinKeyCodes.key(";", ";"), WinKeyCodes.key("enter", "↵", 1.5f)
            ),
            listOf(
                WinKeyCodes.key("n", "N"), WinKeyCodes.key("m", "M"), WinKeyCodes.key(",", ","),
                WinKeyCodes.key(".", "."), WinKeyCodes.key("/", "/"), WinKeyCodes.key("up", "↑", 1.2f)
            ),
            listOf(
                WinKeyCodes.key("space", "SPACE", 2.2f),
                WinKeyCodes.key("left", "←"), WinKeyCodes.key("down", "↓"), WinKeyCodes.key("right", "→")
            )
        )
        val rowH = ((b - t) - gap * (rows.size - 1)) / rows.size
        var y = t
        for (row in rows) {
            addKeyRow(row, l, y, r, y + rowH, gap)
            y += rowH + gap
        }
    }

    private fun buildShortcutGrid(l: Float, t: Float, r: Float, b: Float, cols: Int, rows: Int, gap: Float) {
        val cellW = ((r - l) - gap * (cols - 1)) / cols
        val cellH = ((b - t) - gap * (rows - 1)) / rows
        var idx = 0
        for (row in 0 until rows) {
            for (col in 0 until cols) {
                if (idx >= shortcuts.size || slotCount >= MAX_KEYS) break
                val item = shortcuts[idx++]
                val x = l + col * (cellW + gap)
                val y = t + row * (cellH + gap)
                val s = slots[slotCount++]
                s.rect.set(x, y, x + cellW, y + cellH)
                s.spec = null
                s.actionTag = ACTION_SHORTCUT
                s.shortcutLabel = item.label
                s.shortcutCombo = item.combo
                s.shortCombo = formatShortCombo(item.combo)
                s.pressed = false
            }
        }
    }

    private fun formatShortCombo(combo: String): String {
        if (combo.isEmpty()) return ""
        return combo.lowercase()
            .replace("ctrl+", "^")
            .replace("shift+", "S+")
            .replace("alt+", "A+")
            .replace("win+", "W+")
            .replace("cmd+", "W+")
            .uppercase()
    }

    private fun buildStudioTopStrip(l: Float, t: Float, r: Float, b: Float, gap: Float) {
        val w = r - l
        val quickW = (w * 0.34f).coerceAtMost(360f * density)
        val scW = w - quickW - gap * 1.5f
        val cols = shortcuts.size.coerceIn(1, 8)
        buildShortcutGrid(l, t, l + scW, b, cols = cols, rows = 1, gap = gap)
        val quickKeys = listOf(
            WinKeyCodes.key("esc", "ESC", 1f),
            WinKeyCodes.key("tab", "TAB", 1f),
            WinKeyCodes.key("backspace", "⌫", 1f, "delete", "DEL"),
            WinKeyCodes.key("enter", "↵", 1.1f),
            WinKeyCodes.key("space", "SPACE", 1.4f)
        )
        addKeyRow(quickKeys, l + scW + gap * 1.5f, t, r, b, gap)
    }

    private fun buildStudioLeftMods(l: Float, t: Float, r: Float, b: Float, gap: Float) {
        val keys = listOf(
            WinKeyCodes.key("shift", "SHIFT", isMod = true),
            WinKeyCodes.key("ctrl", "CTRL", isMod = true),
            WinKeyCodes.key("alt", "ALT", isMod = true),
            WinKeyCodes.key("win", "WIN", isMod = true),
            WinKeyCodes.key("fn", "FN", isFn = true, isRepeat = false),
            WinKeyCodes.key("delete", "DEL", fnToken = "prtsc", fnLabel = "PRTSC")
        )
        val rowH = ((b - t) - gap * (keys.size - 1)) / keys.size
        var y = t
        for (k in keys) {
            addKeyRow(listOf(k), l, y, r, y + rowH, gap)
            y += rowH + gap
        }
    }

    private fun buildStudioRightNav(l: Float, t: Float, r: Float, b: Float, gap: Float) {
        val rows = listOf(
            listOf(WinKeyCodes.key("page_up", "PGUP", 1f, "home", "HOME")),
            listOf(WinKeyCodes.key("page_down", "PGDN", 1f, "end", "END")),
            listOf(WinKeyCodes.key("up", "↑")),
            listOf(WinKeyCodes.key("left", "←"), WinKeyCodes.key("right", "→")),
            listOf(WinKeyCodes.key("down", "↓")),
            listOf(WinKeyCodes.key("voldown", "VOL-"), WinKeyCodes.key("volup", "VOL+")),
            listOf(WinKeyCodes.key("play", "PLAY", 1f, "mute", "MUTE"))
        )
        val rowH = ((b - t) - gap * (rows.size - 1)) / rows.size
        var y = t
        for (row in rows) {
            addKeyRow(row, l, y, r, y + rowH, gap)
            y += rowH + gap
        }
    }

    private fun buildCompactNavCluster(l: Float, t: Float, r: Float, b: Float, gap: Float) {
        val rows = listOf(
            listOf(WinKeyCodes.key("home", "HOME"), WinKeyCodes.key("end", "END")),
            listOf(WinKeyCodes.key("page_up", "PGUP"), WinKeyCodes.key("page_down", "PGDN")),
            listOf(WinKeyCodes.key("delete", "DEL"), WinKeyCodes.key("up", "↑"), WinKeyCodes.key("prtsc", "PRT")),
            listOf(WinKeyCodes.key("left", "←"), WinKeyCodes.key("down", "↓"), WinKeyCodes.key("right", "→")),
            listOf(WinKeyCodes.key("voldown", "VOL-"), WinKeyCodes.key("play", "PLAY"), WinKeyCodes.key("volup", "VOL+"))
        )
        val rowH = ((b - t) - gap * (rows.size - 1)) / rows.size
        var y = t
        for (row in rows) {
            addKeyRow(row, l, y, r, y + rowH, gap)
            y += rowH + gap
        }
    }

    fun hitTestSlot(x: Float, y: Float): Int {
        for (i in 0 until slotCount) {
            if (slots[i].rect.contains(x, y)) return i
        }
        val marginPx = 10f * density
        var bestIdx = -1
        var bestDistSq = marginPx * marginPx
        for (i in 0 until slotCount) {
            val r = slots[i].rect
            val cx = when {
                x < r.left -> r.left
                x > r.right -> r.right
                else -> x
            }
            val cy = when {
                y < r.top -> r.top
                y > r.bottom -> r.bottom
                else -> y
            }
            val dx = x - cx
            val dy = y - cy
            val d2 = dx * dx + dy * dy
            if (d2 <= bestDistSq) {
                bestDistSq = d2
                bestIdx = i
            }
        }
        return bestIdx
    }

    fun onPointerDown(pid: Int, slotIdx: Int, entryNs: Long, eventTimeMs: Long) {
        if (slotIdx < 0 || slotIdx >= slotCount) return
        setPointerSlot(pid, slotIdx)
        val slot = slots[slotIdx]
        slot.pressed = true
        haptics.tick()

        if (slot.actionTag == ACTION_SHORTCUT) {
            val count = WinKeyCodes.parseCombo(slot.shortcutCombo, comboVks, comboScans, comboExts)
            if (count > 0) {
                transportProvider()?.sendCombo(comboVks, comboScans, comboExts, count)
            }
            onVisualDirty()
            return
        }

        val spec = slot.spec ?: return
        if (spec.isFn) {
            fnPhysHeld = true
            fnChorded = false
            onVisualDirty()
            return
        }

        val modIdx = modIndex(spec.id)
        if (modIdx >= 0) {
            modChorded[modIdx] = false
            modDownTimeMs[modIdx] = eventTimeMs
            onVisualDirty()
            return
        }

        // Non-modifier key press
        val t = transportProvider()
        markAnyHeldModifiersChorded(t)
        if (fnPhysHeld || fnActive) fnChorded = true

        // Apply any STICKY modifiers before key down (not already LOCKED or physically held)
        applyStickyModsBeforeKey(t, down = true, entryNs = entryNs, eventTimeMs = eventTimeMs)

        val vk = activeVk(spec)
        val scan = activeScan(spec)
        val ext = activeExt(spec)
        slot.downVk = vk
        slot.downScan = scan
        slot.downExt = ext
        t?.sendKey(vk, scan, true, ext, entryNs, eventTimeMs)

        if (spec.isRepeat) {
            cancelRepeat()
            repeatingSlotIdx = slotIdx
            repeatFired = false
            hostView.postDelayed(repeatRunnable, REPEAT_INITIAL_MS)
        }
        onVisualDirty()
    }

    fun onPointerUp(pid: Int, entryNs: Long, eventTimeMs: Long) {
        val slotIdx = takePointerSlot(pid)
        if (slotIdx < 0 || slotIdx >= slotCount) return
        val slot = slots[slotIdx]
        slot.pressed = false

        if (slot.actionTag == ACTION_SHORTCUT) {
            onVisualDirty()
            return
        }

        val spec = slot.spec ?: return
        if (spec.isFn) {
            fnPhysHeld = false
            if (!fnChorded) fnActive = !fnActive
            onVisualDirty()
            return
        }

        val modIdx = modIndex(spec.id)
        if (modIdx >= 0) {
            val t = transportProvider()
            if (modChorded[modIdx]) {
                // Physical chord release
                if (modPhysHoldActive[modIdx]) {
                    modPhysHoldActive[modIdx] = false
                    if (modStates[modIdx] != ModState.LOCKED) {
                        sendModKey(t, modIdx, false, entryNs, eventTimeMs)
                    }
                }
                modChorded[modIdx] = false
            } else {
                // Quick tap cycles OFF -> STICKY -> LOCKED -> OFF
                when (modStates[modIdx]) {
                    ModState.OFF -> modStates[modIdx] = ModState.STICKY
                    ModState.STICKY -> {
                        modStates[modIdx] = ModState.LOCKED
                        sendModKey(t, modIdx, true, entryNs, eventTimeMs)
                    }
                    ModState.LOCKED -> {
                        modStates[modIdx] = ModState.OFF
                        sendModKey(t, modIdx, false, entryNs, eventTimeMs)
                    }
                }
            }
            onVisualDirty()
            return
        }

        if (repeatingSlotIdx == slotIdx) {
            cancelRepeat()
        }

        val t = transportProvider()
        val vk = if (slot.downVk != 0) slot.downVk else activeVk(spec)
        val scan = if (slot.downVk != 0) slot.downScan else activeScan(spec)
        val ext = if (slot.downVk != 0) slot.downExt else activeExt(spec)
        slot.downVk = 0
        t?.sendKey(vk, scan, false, ext, entryNs, eventTimeMs)

        // Release STICKY modifiers after key tap
        applyStickyModsBeforeKey(t, down = false, entryNs = entryNs, eventTimeMs = eventTimeMs)
        clearStickyMods()
        onVisualDirty()
    }

    /**
     * Ensures held modifiers also wrap touchpad clicks if armed (sticky or held).
     */
    fun notifyPadClickPre() {
        val t = transportProvider() ?: return
        markAnyHeldModifiersChorded(t)
        applyStickyModsBeforeKey(t, down = true, entryNs = System.nanoTime(), eventTimeMs = SystemClock.uptimeMillis())
    }

    fun notifyPadClickPost() {
        val t = transportProvider() ?: return
        applyStickyModsBeforeKey(t, down = false, entryNs = System.nanoTime(), eventTimeMs = SystemClock.uptimeMillis())
        clearStickyMods()
        onVisualDirty()
    }

    fun releaseAll() {
        cancelRepeat()
        for (i in 0 until slotCount) {
            slots[i].pressed = false
            slots[i].downVk = 0
        }
        ptrIds.fill(-1)
        ptrSlot.fill(-1)
        for (i in 0 until 4) {
            modStates[i] = ModState.OFF
            modChorded[i] = false
            modPhysHoldActive[i] = false
        }
        fnActive = false
        fnPhysHeld = false
        fnChorded = false
        onVisualDirty()
    }

    fun modStateFor(specId: String): ModState {
        val idx = modIndex(specId)
        return if (idx >= 0) modStates[idx] else ModState.OFF
    }

    fun activeVk(spec: KeySpec): Int = if (isFnEffective && spec.fnVk != 0) spec.fnVk else spec.vk
    fun activeScan(spec: KeySpec): Int = if (isFnEffective && spec.fnScan != 0) spec.fnScan else spec.scan
    fun activeExt(spec: KeySpec): Boolean = if (isFnEffective && spec.fnVk != 0) spec.fnExtended else spec.extended
    fun activeLabel(spec: KeySpec): String = if (isFnEffective && spec.fnLabel.isNotEmpty()) spec.fnLabel else spec.label

    private fun markAnyHeldModifiersChorded(t: Transport?) {
        val nowNs = System.nanoTime()
        val nowMs = SystemClock.uptimeMillis()
        for (p in 0 until maxPtrs) {
            val sIdx = ptrSlot[p]
            if (sIdx < 0 || sIdx >= slotCount) continue
            val spec = slots[sIdx].spec ?: continue
            if (spec.isFn) fnChorded = true
            val mIdx = modIndex(spec.id)
            if (mIdx >= 0 && !modChorded[mIdx]) {
                modChorded[mIdx] = true
                if (!modPhysHoldActive[mIdx] && modStates[mIdx] != ModState.LOCKED) {
                    modPhysHoldActive[mIdx] = true
                    sendModKey(t, mIdx, true, nowNs, nowMs)
                }
            }
        }
    }

    private fun applyStickyModsBeforeKey(t: Transport?, down: Boolean, entryNs: Long, eventTimeMs: Long) {
        if (t == null) return
        for (i in 0 until 4) {
            if (modStates[i] == ModState.STICKY && !modPhysHoldActive[i]) {
                sendModKey(t, i, down, entryNs, eventTimeMs)
            }
        }
    }

    private fun clearStickyMods() {
        for (i in 0 until 4) {
            if (modStates[i] == ModState.STICKY) modStates[i] = ModState.OFF
        }
    }

    private fun sendModKey(t: Transport?, modIdx: Int, down: Boolean, entryNs: Long, eventTimeMs: Long) {
        if (t == null) return
        when (modIdx) {
            MOD_SHIFT -> t.sendKey(WinKeyCodes.VK_LSHIFT, WinKeyCodes.SCAN_LSHIFT, down, false, entryNs, eventTimeMs)
            MOD_CTRL -> t.sendKey(WinKeyCodes.VK_LCONTROL, WinKeyCodes.SCAN_LCTRL, down, false, entryNs, eventTimeMs)
            MOD_ALT -> t.sendKey(WinKeyCodes.VK_LMENU, WinKeyCodes.SCAN_LALT, down, false, entryNs, eventTimeMs)
            MOD_WIN -> t.sendKey(WinKeyCodes.VK_LWIN, WinKeyCodes.SCAN_LWIN, down, true, entryNs, eventTimeMs)
        }
    }

    private fun modIndex(id: String): Int = when (id) {
        "shift" -> MOD_SHIFT
        "ctrl" -> MOD_CTRL
        "alt" -> MOD_ALT
        "win", "cmd" -> MOD_WIN
        else -> -1
    }

    private fun cancelRepeat() {
        repeatingSlotIdx = -1
        repeatFired = false
        hostView.removeCallbacks(repeatRunnable)
    }

    private fun setPointerSlot(pid: Int, slotIdx: Int) {
        for (i in 0 until maxPtrs) {
            if (ptrIds[i] == -1 || ptrIds[i] == pid) {
                ptrIds[i] = pid
                ptrSlot[i] = slotIdx
                return
            }
        }
    }

    private fun takePointerSlot(pid: Int): Int {
        for (i in 0 until maxPtrs) {
            if (ptrIds[i] == pid) {
                val s = ptrSlot[i]
                ptrIds[i] = -1
                ptrSlot[i] = -1
                return s
            }
        }
        return -1
    }
}

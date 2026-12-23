package com.deck.pad.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import com.deck.pad.model.SettingsStore
import com.deck.pad.transport.Protocol
import com.deck.pad.transport.Transport
import com.deck.pad.transport.TransportState
import kotlin.math.cos
import kotlin.math.sin

/**
 * Single custom Canvas View rendered on pure #000000 AMOLED black.
 * Static layout, 3D gradient keycaps, 3-way [PAD | KEYS | BOTH] segmented bar, vector glyphs,
 * sub-legends, and corner hardware ticks are cached into an offscreen Bitmap;
 * onTouchEvent() and onDraw() perform zero heap allocations.
 */
class DeckPadView(
    context: Context,
    private val settings: SettingsStore,
    private val haptics: HapticsEngine,
    private val transportProvider: () -> Transport?,
    private val onProfileTap: () -> Unit,
    private val onUiModeTap: (SettingsStore.UiMode) -> Unit,
    private val onModeVariantTap: () -> Unit,
    private val onReconnectTap: () -> Unit,
    private val onTuneTap: () -> Unit
) : View(context) {

    private val density = resources.displayMetrics.density

    private lateinit var keyboard: KeyboardEngine
    private val touchpad = TouchpadEngine(
        hostView = this,
        settings = settings,
        haptics = haptics,
        transportProvider = transportProvider,
        onTapPre = { keyboard.notifyPadClickPre() },
        onTapPost = { keyboard.notifyPadClickPost() }
    )

    init {
        keyboard = KeyboardEngine(
            hostView = this,
            haptics = haptics,
            transportProvider = transportProvider,
            onVisualDirty = { checkFnRebuildAndInvalidate() }
        )
    }

    // Display cutout / system bar safe insets
    private var insetLeft = 0f
    private var insetTop = 0f
    private var insetRight = 0f
    private var insetBottom = 0f

    // Pre-allocated layout rects (zero allocs on touch/draw)
    private val hudRect = RectF()
    private val hudStatusRect = RectF()
    private val profileBtnRect = RectF()
    private val modeSegRect = RectF()
    private val segPadRect = RectF()
    private val segKeysRect = RectF()
    private val segBothRect = RectF()
    private val linkBtnRect = RectF()
    private val tuneBtnRect = RectF()
    private val padRect = RectF()
    private val padHintBgRect = RectF()
    private val gestureBadgeRect = RectF()
    private val btnLeftRect = RectF()
    private val btnMidRect = RectF()
    private val btnRightRect = RectF()
    private val btnDragRect = RectF()
    private val tempRect = RectF()
    private val ledRect = RectF()
    private val previewRect = RectF()

    // Reusable vector paths (zero allocs during draw)
    private val glyphPath = Path()

    private var activeResolvedLayout = SettingsStore.LayoutMode.PAD_ONLY
    private var activeUiMode = SettingsStore.UiMode.BOTH
    private var lastRenderedFn = false
    private var activeProfileName = "Default"
    private var shortProfileLabel = "Default"

    // Cached static background bitmap
    private var staticBitmap: Bitmap? = null
    private val staticCanvas = Canvas()

    // Pre-allocated Paint pool
    private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val gradPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
    private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.05f * density
    }
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1f * density
        color = Theme.BORDER_RIM
    }
    private val bracketPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.9f * density
        color = Theme.ACCENT_CYAN_SOFT
    }
    private val bracketGlowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 4.6f * density
        color = Theme.ACCENT_CYAN_GLOW
    }
    private val glyphPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
        strokeJoin = Paint.Join.ROUND
        strokeWidth = 1.6f * density
        color = Theme.TEXT_PRIMARY
    }
    private val textPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.TEXT_PRIMARY
        textSize = 11.5f * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val keyTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.TEXT_PRIMARY
        textSize = 12f * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val subLegendPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.TEXT_SUB
        textSize = 8.2f * density
        textAlign = Paint.Align.RIGHT
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.NORMAL)
    }
    private val comboHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = 0xFF4F8196.toInt()
        textSize = 8.0f * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.MONOSPACE
    }
    private val hudTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.TEXT_PRIMARY
        textSize = 11.5f * density
        textAlign = Paint.Align.LEFT
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val subTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.TEXT_MUTED
        textSize = 9.8f * density
        textAlign = Paint.Align.LEFT
        typeface = Typeface.MONOSPACE
    }
    private val badgeTextPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.ACCENT_CYAN
        textSize = 9.8f * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.create(Typeface.SANS_SERIF, Typeface.BOLD)
    }
    private val padHintPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        color = Theme.PAD_HINT_TEXT
        textSize = 9f * density
        textAlign = Paint.Align.CENTER
        typeface = Typeface.MONOSPACE
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeWidth = 1.8f * density
        color = Theme.ACCENT_CYAN
    }
    private val haloFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Theme.ACCENT_HALO
    }
    private val haloOuterPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Theme.ACCENT_HALO_OUTER
    }
    private val trailPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        color = Theme.ACCENT_CYAN
    }

    // Per-pointer owner tracking (zero allocations)
    private val maxTrackers = 16
    private val trackedIds = IntArray(maxTrackers) { -1 }
    private val trackedOwners = IntArray(maxTrackers) { OWNER_NONE }

    // Button press state
    private var btnLeftDown = false
    private var btnMidDown = false
    private var btnRightDown = false
    private var dragLocked = false
    private var profileBtnDown = false
    private var segPadDown = false
    private var segKeysDown = false
    private var segBothDown = false
    private var linkBtnDown = false
    private var tuneBtnDown = false
    private var segLongPressed = false

    private val segLongPressRunnable = Runnable {
        if (segPadDown || segKeysDown || segBothDown) {
            segLongPressed = true
            segPadDown = false
            segKeysDown = false
            segBothDown = false
            haptics.heavy()
            invalidate()
            onModeVariantTap()
        }
    }

    // Zero-allocation HUD character buffers
    private val statusChars = CharArray(72)
    private var statusCharLen = 0
    private val latencyChars = CharArray(64)
    private var latencyCharLen = 0
    private var lastTransportState = TransportState.DISCONNECTED
    private var lastStatusDetailRef = ""
    private var lastRenderedP50Tenths = -1
    private var lastRenderedP95Tenths = -1
    private var lastLatencyModeTag = -1

    private val hudRefreshRunnable = object : Runnable {
        override fun run() {
            if (updateHudBuffersIfNeeded()) {
                invalidate()
            }
            postDelayed(this, 220L)
        }
    }

    init {
        isFocusable = true
        isFocusableInTouchMode = true
        setBackgroundColor(Theme.BG_AMOLED)
        refreshStatusChars(TransportState.DISCONNECTED, "Starting wireless...")
        refreshLatencyChars(-1f, -1f, TransportState.DISCONNECTED, "")
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        removeCallbacks(hudRefreshRunnable)
        postDelayed(hudRefreshRunnable, 200L)
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(hudRefreshRunnable)
        removeCallbacks(segLongPressRunnable)
        releaseAllActiveInputs()
        super.onDetachedFromWindow()
    }

    fun setSafeInsets(left: Int, top: Int, right: Int, bottom: Int) {
        val nl = left.toFloat()
        val nt = top.toFloat()
        val nr = right.toFloat()
        val nb = bottom.toFloat()
        if (nl == insetLeft && nt == insetTop && nr == insetRight && nb == insetBottom) return
        insetLeft = nl
        insetTop = nt
        insetRight = nr
        insetBottom = nb
        if (width > 0 && height > 0) {
            layoutZones(width, height)
            rebuildStaticBitmap(width, height)
            invalidate()
        }
    }

    fun onTransportStatusChanged(state: TransportState, detail: String) {
        val stateChanged = state != lastTransportState
        lastTransportState = state
        lastStatusDetailRef = detail
        refreshStatusChars(state, detail)
        val p50 = transportProvider()?.latency?.p50Ms ?: -1f
        val p95 = transportProvider()?.latency?.p95Ms ?: -1f
        refreshLatencyChars(p50, p95, state, detail)
        if (stateChanged && width > 0 && height > 0) {
            rebuildStaticBitmap(width, height)
        }
        postInvalidate()
    }

    fun onSettingsUpdated() {
        if (width > 0 && height > 0) {
            layoutZones(width, height)
            rebuildStaticBitmap(width, height)
            invalidate()
        }
    }

    fun setShortcuts(list: List<ShortcutItem>, profileName: String = activeProfileName) {
        activeProfileName = profileName
        shortProfileLabel = shortenProfileLabel(profileName)
        keyboard.shortcuts = list
        onSettingsUpdated()
    }

    private fun shortenProfileLabel(name: String): String {
        val trimmed = name.trim()
        return when {
            trimmed.equals("Windows Default", ignoreCase = true) -> "Win Default"
            trimmed.length > 12 -> trimmed.take(11) + "…"
            else -> trimmed
        }
    }

    fun releaseAllActiveInputs() {
        removeCallbacks(segLongPressRunnable)
        val t = transportProvider()
        val nowNs = System.nanoTime()
        val nowMs = SystemClock.uptimeMillis()
        if (btnLeftDown || dragLocked) t?.sendButton(Protocol.BTN_LEFT, false, nowNs, nowMs)
        if (btnMidDown) t?.sendButton(Protocol.BTN_MIDDLE, false, nowNs, nowMs)
        if (btnRightDown) t?.sendButton(Protocol.BTN_RIGHT, false, nowNs, nowMs)
        btnLeftDown = false
        btnMidDown = false
        btnRightDown = false
        dragLocked = false
        profileBtnDown = false
        segPadDown = false
        segKeysDown = false
        segBothDown = false
        segLongPressed = false
        linkBtnDown = false
        tuneBtnDown = false
        trackedIds.fill(-1)
        trackedOwners.fill(OWNER_NONE)
        touchpad.reset(releaseRemote = true)
        keyboard.releaseAll()
        t?.sendReleaseAll()
        invalidate()
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w <= 0 || h <= 0) return
        layoutZones(w, h)
        rebuildStaticBitmap(w, h)
    }

    private fun checkFnRebuildAndInvalidate() {
        val fnNow = keyboard.isFnEffective
        if (fnNow != lastRenderedFn && width > 0 && height > 0) {
            rebuildStaticBitmap(width, height)
        }
        invalidate()
    }

    private fun layoutZones(w: Int, h: Int) {
        val padOuter = 9f * density
        val safeL = insetLeft + padOuter
        val safeT = insetTop + padOuter * 0.5f
        val safeR = w.toFloat() - insetRight - padOuter
        val safeB = h.toFloat() - insetBottom - padOuter

        val hudH = (44f * density).coerceAtMost((safeB - safeT) * 0.14f)
        val gap = 6f * density
        hudRect.set(safeL, safeT, safeR, safeT + hudH)

        val wDp = (safeR - safeL) / density
        val hDp = (safeB - safeT) / density

        val btnH = hudH - 6f * density
        val btnTop = hudRect.top + 3f * density

        if (wDp >= 560f) {
            val tuneW = 86f * density
            val linkW = 64f * density
            val segW = if (wDp >= 820f) 216f * density else 192f * density
            val profW = if (wDp >= 820f) 106f * density else 92f * density

            tuneBtnRect.set(safeR - tuneW, btnTop, safeR, btnTop + btnH)
            linkBtnRect.set(tuneBtnRect.left - gap - linkW, btnTop, tuneBtnRect.left - gap, btnTop + btnH)
            modeSegRect.set(linkBtnRect.left - gap - segW, btnTop, linkBtnRect.left - gap, btnTop + btnH)
            profileBtnRect.set(modeSegRect.left - gap - profW, btnTop, modeSegRect.left - gap, btnTop + btnH)

            val maxStatusR = profileBtnRect.left - gap * 1.4f
            val desiredW = (276f * density).coerceAtMost(maxStatusR - safeL)
            hudStatusRect.set(safeL, btnTop, safeL + desiredW, btnTop + btnH)
        } else {
            val tuneW = 38f * density
            val linkW = 46f * density
            val segW = 144f * density
            val smGap = 4.5f * density

            tuneBtnRect.set(safeR - tuneW, btnTop, safeR, btnTop + btnH)
            linkBtnRect.set(tuneBtnRect.left - smGap - linkW, btnTop, tuneBtnRect.left - smGap, btnTop + btnH)
            modeSegRect.set(linkBtnRect.left - smGap - segW, btnTop, linkBtnRect.left - smGap, btnTop + btnH)
            profileBtnRect.setEmpty()

            val maxStatusR = modeSegRect.left - smGap * 1.4f
            hudStatusRect.set(safeL, btnTop, maxOf(safeL + 72f * density, maxStatusR), btnTop + btnH)
        }

        val sw = modeSegRect.width() / 3f
        segPadRect.set(modeSegRect.left, modeSegRect.top, modeSegRect.left + sw, modeSegRect.bottom)
        segKeysRect.set(segPadRect.right, modeSegRect.top, segPadRect.right + sw, modeSegRect.bottom)
        segBothRect.set(segKeysRect.right, modeSegRect.top, modeSegRect.right, modeSegRect.bottom)

        activeResolvedLayout = settings.resolveLayout(wDp, hDp)
        activeUiMode = settings.currentUiModeFor(activeResolvedLayout)

        keyboard.buildLayout(
            layout = activeResolvedLayout,
            safeL = safeL,
            padTop = hudRect.bottom + gap * 1.2f,
            safeR = safeR,
            safeB = safeB,
            density = density,
            padRectOut = padRect,
            btnLOut = btnLeftRect,
            btnMOut = btnMidRect,
            btnROut = btnRightRect,
            btnDragOut = btnDragRect
        )

        if (!padRect.isEmpty) {
            touchpad.setBounds(padRect.left, padRect.top, padRect.right, padRect.bottom)
            val hintW = (336f * density).coerceAtMost(padRect.width() - 28f * density)
            val hintH = 19f * density
            padHintBgRect.set(
                padRect.centerX() - hintW * 0.5f,
                padRect.bottom - hintH - 8f * density,
                padRect.centerX() + hintW * 0.5f,
                padRect.bottom - 8f * density
            )
            val badgeW = 104f * density
            val badgeH = 21f * density
            gestureBadgeRect.set(
                padRect.centerX() - badgeW * 0.5f,
                padRect.top + 11f * density,
                padRect.centerX() + badgeW * 0.5f,
                padRect.top + 11f * density + badgeH
            )
        } else {
            touchpad.setBounds(0f, 0f, 0f, 0f)
            padHintBgRect.setEmpty()
            gestureBadgeRect.setEmpty()
        }
    }

    private fun rebuildStaticBitmap(w: Int, h: Int) {
        val old = staticBitmap
        if (old == null || old.width != w || old.height != h) {
            old?.recycle()
            staticBitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        }
        val bmp = staticBitmap ?: return
        staticCanvas.setBitmap(bmp)
        staticCanvas.drawColor(Theme.BG_AMOLED)
        lastRenderedFn = keyboard.isFnEffective

        val pillR = 10f * density
        val alpha = (settings.amoledDimness * 255f).toInt().coerceIn(75, 255)
        textPaint.alpha = alpha
        keyTextPaint.alpha = alpha
        subLegendPaint.alpha = (alpha * 0.88f).toInt().coerceIn(45, 255)
        comboHintPaint.alpha = (alpha * 0.85f).toInt().coerceIn(40, 255)
        strokePaint.alpha = alpha
        rimPaint.alpha = (alpha * 0.85f).toInt().coerceIn(40, 255)
        glyphPaint.alpha = alpha

        // Left status capsule glass background
        if (!hudStatusRect.isEmpty) {
            gradPaint.shader = LinearGradient(
                0f, hudStatusRect.top, 0f, hudStatusRect.bottom,
                Theme.SURFACE_TOP, Theme.HUD_POD_BG, Shader.TileMode.CLAMP
            )
            strokePaint.color = if (lastTransportState == TransportState.CONNECTED) 0xFF1A3A30.toInt() else Theme.HUD_POD_BORDER
            strokePaint.strokeWidth = 1.05f * density
            staticCanvas.drawRoundRect(hudStatusRect, pillR, pillR, gradPaint)
            staticCanvas.drawRoundRect(hudStatusRect, pillR, pillR, strokePaint)
            gradPaint.shader = null
        }

        // Subtle HUD divider accent line
        strokePaint.color = 0xFF101521.toInt()
        strokePaint.strokeWidth = 1f * density
        staticCanvas.drawLine(
            hudRect.left,
            hudRect.bottom + 2.5f * density,
            hudRect.right,
            hudRect.bottom + 2.5f * density,
            strokePaint
        )

        // Top HUD pills
        val compactHud = profileBtnRect.isEmpty
        if (!compactHud) {
            drawProfilePillStatic(staticCanvas, profileBtnRect, shortProfileLabel, pillR, alpha)
        }
        drawSegmentedModeStatic(staticCanvas, pillR, compactHud, alpha)
        drawLinkPillStatic(staticCanvas, linkBtnRect, pillR, compactHud, alpha)
        drawSettingsPillStatic(staticCanvas, tuneBtnRect, pillR, compactHud)

        // Keyboard / shortcut / nav keycaps with 3D physical skirt + gradient glass + vector glyphs
        val keyR = 7.5f * density
        for (i in 0 until keyboard.slotCount) {
            val s = keyboard.slots[i]
            val rect = s.rect
            val isShortcut = (s.actionTag == KeyboardEngine.ACTION_SHORTCUT)
            val spec = s.spec
            val isEnter = spec?.id == "enter"
            val isEsc = spec?.id == "esc"
            val isModOrSpecial = spec?.let { it.isMod || it.isFn || it.label.length > 1 } ?: false

            tempRect.set(rect.left + 0.5f * density, rect.top + 1.4f * density, rect.right + 0.5f * density, rect.bottom + 1.9f * density)
            fillPaint.color = Theme.KEY_SKIRT
            staticCanvas.drawRoundRect(tempRect, keyR, keyR, fillPaint)

            val topCol: Int
            val botCol: Int
            val borderCol: Int
            val rimCol: Int
            when {
                isShortcut -> {
                    topCol = Theme.SURFACE_SHORTCUT_TOP
                    botCol = Theme.SURFACE_SHORTCUT_BOT
                    borderCol = Theme.BORDER_SHORTCUT
                    rimCol = 0xFF21526B.toInt()
                }
                isEnter -> {
                    topCol = Theme.SURFACE_ENTER_TOP
                    botCol = Theme.SURFACE_ENTER_BOT
                    borderCol = Theme.BORDER_ENTER
                    rimCol = 0xFF23708A.toInt()
                }
                isModOrSpecial -> {
                    topCol = Theme.SURFACE_MOD_TOP
                    botCol = Theme.SURFACE_MOD_BOT
                    borderCol = if (isEsc) Theme.BORDER_ESC else Theme.BORDER_MOD
                    rimCol = Theme.BORDER_MOD_RIM
                }
                else -> {
                    topCol = Theme.SURFACE_TOP
                    botCol = Theme.SURFACE_BOT
                    borderCol = Theme.BORDER
                    rimCol = Theme.BORDER_RIM
                }
            }

            gradPaint.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, topCol, botCol, Shader.TileMode.CLAMP)
            gradPaint.alpha = alpha
            staticCanvas.drawRoundRect(rect, keyR, keyR, gradPaint)
            gradPaint.shader = null
            gradPaint.alpha = 255

            strokePaint.color = borderCol
            strokePaint.strokeWidth = if (isEnter || isShortcut) 1.15f * density else 1f * density
            staticCanvas.drawRoundRect(rect, keyR, keyR, strokePaint)

            rimPaint.color = rimCol
            staticCanvas.drawLine(
                rect.left + keyR * 0.85f,
                rect.top + 0.9f * density,
                rect.right - keyR * 0.85f,
                rect.top + 0.9f * density,
                rimPaint
            )

            if (isShortcut) {
                fillPaint.color = Theme.ACCENT_CYAN
                fillPaint.alpha = (alpha * 0.78f).toInt().coerceIn(50, 255)
                val barH = (rect.height() * 0.44f).coerceAtLeast(10f * density)
                val barL = rect.left + 4.5f * density
                ledRect.set(barL, rect.centerY() - barH * 0.5f, barL + 2.4f * density, rect.centerY() + barH * 0.5f)
                staticCanvas.drawRoundRect(ledRect, 1.5f * density, 1.5f * density, fillPaint)
                fillPaint.alpha = 255

                val showCombo = rect.height() >= 36f * density && rect.width() >= 58f * density && s.shortCombo.isNotEmpty()
                drawShortcutLabels(staticCanvas, rect, s.shortcutLabel, s.shortCombo, showCombo, 0xFFE3FAFF.toInt())
            } else {
                val kSpec = spec!!
                val labelColor = when {
                    isEnter -> Theme.ACCENT_CYAN
                    kSpec.isMod || kSpec.isFn -> Theme.TEXT_MOD
                    else -> Theme.TEXT_PRIMARY
                }
                val sub = if (!keyboard.isFnEffective) {
                    if (kSpec.fnLabel.isNotEmpty()) kSpec.fnLabel else kSpec.subLabel
                } else ""

                if (kSpec.isMod || kSpec.isFn) {
                    drawModifierLed(staticCanvas, rect, 0xFF1F283A.toInt(), alpha = (alpha * 0.85f).toInt())
                } else if ((kSpec.id == "f" || kSpec.id == "j") && rect.height() >= 34f * density) {
                    // Tactile home-row homing ridges under F and J
                    val rw = (10f * density).coerceAtMost(rect.width() * 0.24f)
                    ledRect.set(rect.centerX() - rw * 0.5f, rect.bottom - 6.5f * density, rect.centerX() + rw * 0.5f, rect.bottom - 4.7f * density)
                    fillPaint.color = 0xFF3E4C66.toInt()
                    fillPaint.alpha = alpha
                    staticCanvas.drawRoundRect(ledRect, 1f * density, 1f * density, fillPaint)
                    fillPaint.alpha = 255
                }

                if (!drawSpecialKeyGlyph(staticCanvas, rect, kSpec, labelColor, keyboard.isFnEffective)) {
                    val label = keyboard.activeLabel(kSpec)
                    drawKeyLabel(staticCanvas, rect, label, labelColor, hasSub = sub.isNotEmpty())
                }

                if (sub.isNotEmpty() && rect.width() >= 28f * density && rect.height() >= 28f * density) {
                    subLegendPaint.textSize = (8.2f * density).coerceAtMost(rect.height() * 0.22f)
                    staticCanvas.drawText(
                        sub,
                        rect.right - 5f * density,
                        rect.top + 10.5f * density,
                        subLegendPaint
                    )
                }
            }
        }

        // AMOLED Precision Touchpad Surface + Subtle Edge Vignette + Corner Glow Brackets
        if (!padRect.isEmpty) {
            val padR = 15f * density
            fillPaint.color = Theme.BG_AMOLED
            staticCanvas.drawRoundRect(padRect, padR, padR, fillPaint)

            val vigRadius = maxOf(padRect.width(), padRect.height()) * 0.62f
            gradPaint.shader = RadialGradient(
                padRect.centerX(),
                padRect.centerY(),
                vigRadius.coerceAtLeast(10f),
                intArrayOf(0x00000000, 0x00000000, Theme.PAD_EDGE_GLOW),
                floatArrayOf(0f, 0.58f, 1f),
                Shader.TileMode.CLAMP
            )
            staticCanvas.drawRoundRect(padRect, padR, padR, gradPaint)
            gradPaint.shader = null

            tempRect.set(padRect.left + 1.5f * density, padRect.top + 1.5f * density, padRect.right - 1.5f * density, padRect.bottom - 1.5f * density)
            strokePaint.color = Theme.BORDER_PAD_INNER
            strokePaint.strokeWidth = 1.6f * density
            staticCanvas.drawRoundRect(tempRect, padR - 1f * density, padR - 1f * density, strokePaint)

            strokePaint.color = Theme.BORDER_PAD
            strokePaint.strokeWidth = 1.15f * density
            staticCanvas.drawRoundRect(padRect, padR, padR, strokePaint)

            val brLen = 15f * density
            val ins = 6f * density
            val bl = padRect.left + ins
            val bt = padRect.top + ins
            val br = padRect.right - ins
            val bb = padRect.bottom - ins
            drawCornerBracket(staticCanvas, bl, bt, br, bb, brLen, bracketGlowPaint)
            drawCornerBracket(staticCanvas, bl, bt, br, bb, brLen, bracketPaint)

            fillPaint.color = Theme.PAD_GRID_DOT
            fillPaint.alpha = (alpha * 0.9f).toInt().coerceIn(30, 255)
            val step = 38f * density
            val dotR = 1.05f * density
            var gx = padRect.left + step
            while (gx < padRect.right - step * 0.55f) {
                var gy = padRect.top + step
                while (gy < padRect.bottom - step * 0.55f) {
                    staticCanvas.drawCircle(gx, gy, dotR, fillPaint)
                    gy += step
                }
                gx += step
            }
            fillPaint.alpha = 255

            val cx = padRect.centerX()
            val cy = padRect.centerY()
            val arm = 8f * density
            val innerGap = 3.5f * density
            strokePaint.color = Theme.PAD_RETICLE
            strokePaint.strokeWidth = 1.1f * density
            staticCanvas.drawLine(cx - arm, cy, cx - innerGap, cy, strokePaint)
            staticCanvas.drawLine(cx + innerGap, cy, cx + arm, cy, strokePaint)
            staticCanvas.drawLine(cx, cy - arm, cx, cy - innerGap, strokePaint)
            staticCanvas.drawLine(cx, cy + innerGap, cx, cy + arm, strokePaint)

            if (padRect.height() > 140f * density) {
                val tx = padRect.right - 6.5f * density
                val trackTop = cy - 36f * density
                strokePaint.color = Theme.PAD_RETICLE
                for (tIdx in 0..8) {
                    val ty = trackTop + tIdx * 9f * density
                    val tickW = if (tIdx == 4) 4f * density else 2.2f * density
                    staticCanvas.drawLine(tx - tickW, ty, tx, ty, strokePaint)
                }
            }

            if (padRect.width() > 210f * density && padRect.height() > 115f * density) {
                val hr = padHintBgRect.height() * 0.5f
                fillPaint.color = Theme.PAD_HINT_BG
                strokePaint.color = Theme.PAD_HINT_BORDER
                strokePaint.strokeWidth = 0.9f * density
                staticCanvas.drawRoundRect(padHintBgRect, hr, hr, fillPaint)
                staticCanvas.drawRoundRect(padHintBgRect, hr, hr, strokePaint)
                val hCy = padHintBgRect.centerY() - (padHintPaint.descent() + padHintPaint.ascent()) * 0.5f
                staticCanvas.drawText("1F TAP/MOVE · 2F R-CLICK/SCROLL/PINCH · 3F/4F GESTURES", padHintBgRect.centerX(), hCy, padHintPaint)
            }

            drawClickbarButton(staticCanvas, btnLeftRect, "LEFT", pillR, Theme.SURFACE_TOP, Theme.SURFACE_BOT, Theme.BORDER, Theme.TEXT_PRIMARY)
            drawClickbarButton(staticCanvas, btnMidRect, "MID", pillR, Theme.SURFACE_TOP, Theme.SURFACE_BOT, Theme.BORDER, Theme.TEXT_MOD)
            drawClickbarButton(staticCanvas, btnRightRect, "RIGHT", pillR, Theme.SURFACE_TOP, Theme.SURFACE_BOT, Theme.BORDER, Theme.TEXT_PRIMARY)
            drawClickbarButton(staticCanvas, btnDragRect, "DRAG", pillR, Theme.SURFACE_MOD_TOP, Theme.SURFACE_MOD_BOT, Theme.BORDER_MOD, Theme.TEXT_MOD)
        }

        textPaint.alpha = 255
        keyTextPaint.alpha = 255
        subLegendPaint.alpha = 255
        comboHintPaint.alpha = 255
        strokePaint.alpha = 255
        rimPaint.alpha = 255
        glyphPaint.alpha = 255
    }

    private fun drawSegmentedModeStatic(c: Canvas, r: Float, compact: Boolean, alpha: Int) {
        drawGlassPillStaticChrome(c, modeSegRect, r, Theme.SURFACE_MOD_TOP, Theme.SURFACE_MOD_BOT, Theme.BORDER_MOD, Theme.BORDER_MOD_RIM)

        // Subtle vertical dividers between PAD | KEYS | BOTH
        strokePaint.color = Theme.BORDER_MOD
        strokePaint.strokeWidth = 1f * density
        val divTop = modeSegRect.top + 6f * density
        val divBot = modeSegRect.bottom - 6f * density
        c.drawLine(segPadRect.right, divTop, segPadRect.right, divBot, strokePaint)
        c.drawLine(segKeysRect.right, divTop, segKeysRect.right, divBot, strokePaint)

        drawSegmentCell(c, segPadRect, "PAD", activeUiMode == SettingsStore.UiMode.PAD, r, compact, alpha)
        drawSegmentCell(c, segKeysRect, "KEYS", activeUiMode == SettingsStore.UiMode.KEYS, r, compact, alpha)
        drawSegmentCell(c, segBothRect, "BOTH", activeUiMode == SettingsStore.UiMode.BOTH, r, compact, alpha)
    }

    private fun drawSegmentCell(
        c: Canvas,
        rect: RectF,
        label: String,
        active: Boolean,
        r: Float,
        compact: Boolean,
        alpha: Int
    ) {
        if (active) {
            tempRect.set(rect.left + 2f * density, rect.top + 2f * density, rect.right - 2f * density, rect.bottom - 2f * density)
            gradPaint.shader = LinearGradient(
                0f, tempRect.top, 0f, tempRect.bottom,
                Theme.SURFACE_ACTIVE, 0xFF061B26.toInt(), Shader.TileMode.CLAMP
            )
            gradPaint.alpha = alpha
            c.drawRoundRect(tempRect, (r - 2f * density).coerceAtLeast(4f), (r - 2f * density).coerceAtLeast(4f), gradPaint)
            gradPaint.shader = null
            gradPaint.alpha = 255

            strokePaint.color = Theme.ACCENT_CYAN
            strokePaint.strokeWidth = 1.25f * density
            c.drawRoundRect(tempRect, (r - 2f * density).coerceAtLeast(4f), (r - 2f * density).coerceAtLeast(4f), strokePaint)

            // Bottom subtle glowing indicator bar
            val barW = (tempRect.width() * 0.42f).coerceAtLeast(14f * density)
            ledRect.set(tempRect.centerX() - barW * 0.5f, tempRect.bottom - 3.6f * density, tempRect.centerX() + barW * 0.5f, tempRect.bottom - 1.6f * density)
            fillPaint.color = Theme.ACCENT_CYAN
            c.drawRoundRect(ledRect, 1f * density, 1f * density, fillPaint)
        }
        textPaint.color = if (active) Theme.ACCENT_CYAN else Theme.TEXT_MOD
        textPaint.textSize = if (compact) 9.5f * density else 10.5f * density
        val yOff = if (active) -1f * density else 0f
        val cy = rect.centerY() + yOff - (textPaint.descent() + textPaint.ascent()) * 0.5f
        c.drawText(label, rect.centerX(), cy, textPaint)
    }

    private fun drawCornerBracket(c: Canvas, l: Float, t: Float, r: Float, b: Float, len: Float, p: Paint) {
        c.drawLine(l, t + len, l, t, p)
        c.drawLine(l, t, l + len, t, p)
        c.drawLine(r - len, t, r, t, p)
        c.drawLine(r, t, r, t + len, p)
        c.drawLine(l, b - len, l, b, p)
        c.drawLine(l, b, l + len, b, p)
        c.drawLine(r - len, b, r, b, p)
        c.drawLine(r, b, r, b - len, p)
    }

    private fun drawProfilePillStatic(c: Canvas, rect: RectF, label: String, r: Float, alpha: Int) {
        drawGlassPillStaticChrome(c, rect, r, Theme.SURFACE_SHORTCUT_TOP, Theme.SURFACE_SHORTCUT_BOT, Theme.BORDER_SHORTCUT, 0xFF21526B.toInt())
        fillPaint.color = Theme.ACCENT_CYAN
        fillPaint.alpha = alpha
        c.drawCircle(rect.left + 11.5f * density, rect.centerY(), 2.6f * density, fillPaint)
        fillPaint.alpha = 255
        textPaint.color = 0xFFD9F7FF.toInt()
        textPaint.textSize = 10f * density
        val cy = rect.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f
        c.drawText(label, rect.centerX() + 4f * density, cy, textPaint)
    }

    private fun drawLinkPillStatic(c: Canvas, rect: RectF, r: Float, compact: Boolean, alpha: Int) {
        drawGlassPillStaticChrome(c, rect, r, Theme.SURFACE_MOD_TOP, Theme.SURFACE_MOD_BOT, Theme.BORDER_MOD, Theme.BORDER_MOD_RIM)
        val dotC = when (lastTransportState) {
            TransportState.CONNECTED -> Theme.STATUS_OK
            TransportState.LISTENING, TransportState.CONNECTING -> Theme.ACCENT_CYAN
            TransportState.DISCONNECTED -> Theme.TEXT_MUTED
        }
        if (!compact) {
            fillPaint.color = dotC
            fillPaint.alpha = alpha
            c.drawCircle(rect.left + 12f * density, rect.centerY(), 2.5f * density, fillPaint)
            fillPaint.alpha = 255
        }
        textPaint.color = Theme.TEXT_PRIMARY
        textPaint.textSize = if (compact) 9.5f * density else 10.5f * density
        val offsetX = if (compact) 0f else 4f * density
        val cy = rect.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f
        c.drawText("LINK", rect.centerX() + offsetX, cy, textPaint)
    }

    private fun drawSettingsPillStatic(c: Canvas, rect: RectF, r: Float, compact: Boolean) {
        drawGlassPillStaticChrome(c, rect, r, Theme.SURFACE_MOD_TOP, Theme.SURFACE_MOD_BOT, Theme.BORDER_MOD, Theme.BORDER_MOD_RIM)
        val iconCx = if (compact) rect.centerX() else rect.left + 14.5f * density
        drawGearGlyph(c, iconCx, rect.centerY(), 5.2f * density, Theme.TEXT_MOD)
        if (!compact) {
            textPaint.color = Theme.TEXT_PRIMARY
            textPaint.textSize = 10f * density
            val cy = rect.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f
            c.drawText("SETTINGS", rect.centerX() + 7.5f * density, cy, textPaint)
        }
    }

    private fun drawGlassPill(
        c: Canvas,
        rect: RectF,
        label: String,
        r: Float,
        fontSize: Float,
        topCol: Int,
        botCol: Int,
        borderColor: Int,
        fgColor: Int
    ) {
        if (rect.isEmpty) return
        drawGlassPillStaticChrome(c, rect, r, topCol, botCol, borderColor, Theme.BORDER_MOD_RIM)
        textPaint.color = fgColor
        textPaint.textSize = fontSize
        val cy = rect.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f
        c.drawText(label, rect.centerX(), cy, textPaint)
    }

    private fun drawGlassPillStaticChrome(
        c: Canvas,
        rect: RectF,
        r: Float,
        topCol: Int,
        botCol: Int,
        borderCol: Int,
        rimCol: Int
    ) {
        gradPaint.shader = LinearGradient(0f, rect.top, 0f, rect.bottom, topCol, botCol, Shader.TileMode.CLAMP)
        c.drawRoundRect(rect, r, r, gradPaint)
        gradPaint.shader = null
        strokePaint.color = borderCol
        strokePaint.strokeWidth = 1.05f * density
        c.drawRoundRect(rect, r, r, strokePaint)
        rimPaint.color = rimCol
        c.drawLine(rect.left + r * 0.8f, rect.top + 0.9f * density, rect.right - r * 0.8f, rect.top + 0.9f * density, rimPaint)
    }

    private fun drawClickbarButton(
        c: Canvas,
        rect: RectF,
        label: String,
        r: Float,
        topCol: Int,
        botCol: Int,
        borderCol: Int,
        fgColor: Int
    ) {
        if (rect.isEmpty) return
        tempRect.set(rect.left + 0.5f * density, rect.top + 1.3f * density, rect.right + 0.5f * density, rect.bottom + 1.7f * density)
        fillPaint.color = Theme.KEY_SKIRT
        c.drawRoundRect(tempRect, r, r, fillPaint)
        drawGlassPill(c, rect, label, r, 11f * density, topCol, botCol, borderCol, fgColor)
    }

    private fun drawShortcutLabels(
        c: Canvas,
        rect: RectF,
        label: String,
        combo: String,
        showCombo: Boolean,
        color: Int
    ) {
        val textCenterX = rect.centerX() + 2.5f * density
        val maxHSize = rect.height() * 0.30f
        val maxWSize = (rect.width() * 0.72f) / label.length.coerceAtLeast(1) * 1.45f
        keyTextPaint.textSize = minOf(12.2f * density, maxHSize, maxWSize).coerceAtLeast(7.8f * density)
        keyTextPaint.color = color
        val shiftY = if (showCombo) -rect.height() * 0.13f else 0f
        val cy = rect.centerY() + shiftY - (keyTextPaint.descent() + keyTextPaint.ascent()) * 0.5f
        c.drawText(label, textCenterX, cy, keyTextPaint)

        if (showCombo) {
            comboHintPaint.textSize = (7.8f * density).coerceAtMost(rect.height() * 0.21f)
            val comboCy = rect.centerY() + rect.height() * 0.21f - (comboHintPaint.descent() + comboHintPaint.ascent()) * 0.5f
            c.drawText(combo, textCenterX, comboCy, comboHintPaint)
        }
    }

    private fun drawModifierLed(c: Canvas, rect: RectF, color: Int, alpha: Int = 255) {
        val w = (14f * density).coerceAtMost(rect.width() * 0.38f)
        val h = 2.4f * density
        ledRect.set(rect.centerX() - w * 0.5f, rect.bottom - h - 4f * density, rect.centerX() + w * 0.5f, rect.bottom - 4f * density)
        fillPaint.color = color
        fillPaint.alpha = alpha
        c.drawRoundRect(ledRect, 1.5f * density, 1.5f * density, fillPaint)
        fillPaint.alpha = 255
    }

    private fun drawSpecialKeyGlyph(
        c: Canvas,
        rect: RectF,
        spec: KeySpec,
        color: Int,
        fnOn: Boolean
    ): Boolean {
        val id = spec.id
        if (fnOn && spec.fnLabel.isNotEmpty()) return false
        val cx = rect.centerX()
        val cy = rect.centerY()
        glyphPaint.color = color
        glyphPaint.strokeWidth = 1.75f * density

        return when (id) {
            "enter" -> {
                val aw = (10f * density).coerceAtMost(rect.width() * 0.32f)
                val ah = (6f * density).coerceAtMost(rect.height() * 0.24f)
                glyphPath.reset()
                glyphPath.moveTo(cx + aw * 0.65f, cy - ah * 0.75f)
                glyphPath.lineTo(cx + aw * 0.65f, cy + ah * 0.45f)
                glyphPath.lineTo(cx - aw * 0.65f, cy + ah * 0.45f)
                c.drawPath(glyphPath, glyphPaint)
                val head = 3.2f * density
                c.drawLine(cx - aw * 0.65f, cy + ah * 0.45f, cx - aw * 0.65f + head, cy + ah * 0.45f - head, glyphPaint)
                c.drawLine(cx - aw * 0.65f, cy + ah * 0.45f, cx - aw * 0.65f + head, cy + ah * 0.45f + head, glyphPaint)
                true
            }
            "backspace" -> {
                val bw = (9f * density).coerceAtMost(rect.width() * 0.32f)
                val bh = (5.8f * density).coerceAtMost(rect.height() * 0.24f)
                glyphPath.reset()
                glyphPath.moveTo(cx - bw * 0.85f, cy)
                glyphPath.lineTo(cx - bw * 0.25f, cy - bh)
                glyphPath.lineTo(cx + bw * 0.85f, cy - bh)
                glyphPath.lineTo(cx + bw * 0.85f, cy + bh)
                glyphPath.lineTo(cx - bw * 0.25f, cy + bh)
                glyphPath.close()
                c.drawPath(glyphPath, glyphPaint)
                val cr = 2.4f * density
                val ccx = cx + bw * 0.24f
                c.drawLine(ccx - cr, cy - cr, ccx + cr, cy + cr, glyphPaint)
                c.drawLine(ccx + cr, cy - cr, ccx - cr, cy + cr, glyphPaint)
                true
            }
            "up", "down", "left", "right" -> {
                val s = (4.8f * density).coerceAtMost(minOf(rect.width(), rect.height()) * 0.20f)
                glyphPath.reset()
                when (id) {
                    "up" -> {
                        c.drawLine(cx, cy + s, cx, cy - s, glyphPaint)
                        glyphPath.moveTo(cx - s * 0.8f, cy - s * 0.2f)
                        glyphPath.lineTo(cx, cy - s)
                        glyphPath.lineTo(cx + s * 0.8f, cy - s * 0.2f)
                    }
                    "down" -> {
                        c.drawLine(cx, cy - s, cx, cy + s, glyphPaint)
                        glyphPath.moveTo(cx - s * 0.8f, cy + s * 0.2f)
                        glyphPath.lineTo(cx, cy + s)
                        glyphPath.lineTo(cx + s * 0.8f, cy + s * 0.2f)
                    }
                    "left" -> {
                        c.drawLine(cx + s, cy, cx - s, cy, glyphPaint)
                        glyphPath.moveTo(cx - s * 0.2f, cy - s * 0.8f)
                        glyphPath.lineTo(cx - s, cy)
                        glyphPath.lineTo(cx - s * 0.2f, cy + s * 0.8f)
                    }
                    "right" -> {
                        c.drawLine(cx - s, cy, cx + s, cy, glyphPaint)
                        glyphPath.moveTo(cx + s * 0.2f, cy - s * 0.8f)
                        glyphPath.lineTo(cx + s, cy)
                        glyphPath.lineTo(cx + s * 0.2f, cy + s * 0.8f)
                    }
                }
                c.drawPath(glyphPath, glyphPaint)
                true
            }
            "space" -> {
                val sw = (rect.width() * 0.28f).coerceAtMost(72f * density)
                val barH = 3.2f * density
                ledRect.set(cx - sw * 0.5f, cy - barH * 0.5f, cx + sw * 0.5f, cy + barH * 0.5f)
                fillPaint.color = color
                fillPaint.alpha = 155
                c.drawRoundRect(ledRect, 2f * density, 2f * density, fillPaint)
                fillPaint.alpha = 255
                true
            }
            else -> false
        }
    }

    private fun drawGearGlyph(c: Canvas, cx: Float, cy: Float, radius: Float, color: Int) {
        glyphPaint.color = color
        glyphPaint.strokeWidth = 1.45f * density
        c.drawCircle(cx, cy, radius * 0.58f, glyphPaint)
        for (k in 0 until 6) {
            val ang = k * (Math.PI / 3.0)
            val cosA = cos(ang).toFloat()
            val sinA = sin(ang).toFloat()
            c.drawLine(
                cx + cosA * radius * 0.72f,
                cy + sinA * radius * 0.72f,
                cx + cosA * radius * 1.12f,
                cy + sinA * radius * 1.12f,
                glyphPaint
            )
        }
    }

    private fun drawKeyLabel(c: Canvas, rect: RectF, label: String, color: Int, hasSub: Boolean) {
        val maxHSize = rect.height() * 0.34f
        val maxWSize = if (label.length <= 1) rect.width() * 0.44f else (rect.width() * 0.78f) / label.length * 1.45f
        keyTextPaint.textSize = minOf(15.5f * density, maxHSize, maxWSize).coerceAtLeast(7.5f * density)
        keyTextPaint.color = color
        val shiftDown = if (hasSub) rect.height() * 0.08f else 0f
        val cy = rect.centerY() + shiftDown - (keyTextPaint.descent() + keyTextPaint.ascent()) * 0.5f
        c.drawText(label, rect.centerX(), cy, keyTextPaint)
    }

    override fun onDraw(canvas: Canvas) {
        val bmp = staticBitmap
        if (bmp != null) {
            canvas.drawBitmap(bmp, 0f, 0f, null)
        } else {
            canvas.drawColor(Theme.BG_AMOLED)
        }

        val keyR = 7.5f * density
        val pillR = 10f * density
        val nowMs = SystemClock.uptimeMillis()

        // Dynamic pressed / sticky / locked key overlays
        var previewSlotIdx = -1
        for (i in 0 until keyboard.slotCount) {
            val s = keyboard.slots[i]
            val spec = s.spec
            var highlight = false
            var fill = Theme.SURFACE_PRESSED
            var accent = Theme.ACCENT_CYAN
            var ledOnlyColor = 0

            if (s.pressed) {
                highlight = true
                if (s.actionTag == KeyboardEngine.ACTION_KEY && spec != null &&
                    !spec.isMod && !spec.isFn &&
                    spec.id != "space" && spec.id != "enter" && spec.id != "tab" && spec.id != "caps"
                ) {
                    previewSlotIdx = i
                }
            } else if (spec != null && spec.isFn && keyboard.isFnEffective) {
                highlight = true
                fill = Theme.SURFACE_ACTIVE
                ledOnlyColor = Theme.ACCENT_CYAN
            } else if (spec != null && spec.isMod) {
                when (keyboard.modStateFor(spec.id)) {
                    KeyboardEngine.ModState.STICKY -> {
                        highlight = true
                        fill = Theme.SURFACE_STICKY
                        accent = Theme.ACCENT_DRAG
                        ledOnlyColor = Theme.ACCENT_DRAG
                    }
                    KeyboardEngine.ModState.LOCKED -> {
                        highlight = true
                        fill = Theme.SURFACE_ACTIVE
                        accent = Theme.ACCENT_CYAN
                        ledOnlyColor = Theme.ACCENT_CYAN
                    }
                    KeyboardEngine.ModState.OFF -> {}
                }
            }

            if (highlight) {
                fillPaint.color = fill
                strokePaint.color = accent
                strokePaint.strokeWidth = 1.4f * density
                canvas.drawRoundRect(s.rect, keyR, keyR, fillPaint)
                canvas.drawRoundRect(s.rect, keyR, keyR, strokePaint)
                if (spec != null && (spec.isMod || spec.isFn)) {
                    drawModifierLed(canvas, s.rect, if (ledOnlyColor != 0) ledOnlyColor else accent)
                }
                if (s.actionTag == KeyboardEngine.ACTION_SHORTCUT) {
                    val showCombo = s.rect.height() >= 36f * density && s.rect.width() >= 58f * density && s.shortCombo.isNotEmpty()
                    drawShortcutLabels(canvas, s.rect, s.shortcutLabel, s.shortCombo, showCombo, accent)
                } else if (spec != null) {
                    if (!drawSpecialKeyGlyph(canvas, s.rect, spec, accent, keyboard.isFnEffective)) {
                        drawKeyLabel(canvas, s.rect, keyboard.activeLabel(spec), accent, hasSub = false)
                    }
                }
            }
        }

        // Magnified key press preview pop-up above active non-modifier key (zero allocations)
        if (previewSlotIdx >= 0) {
            val ps = keyboard.slots[previewSlotIdx]
            val pSpec = ps.spec
            if (pSpec != null) {
                val pw = maxOf(ps.rect.width() * 1.22f, 44f * density)
                val ph = maxOf(ps.rect.height() * 1.05f, 44f * density)
                var pl = ps.rect.centerX() - pw * 0.5f
                if (pl < hudRect.left) pl = hudRect.left
                if (pl + pw > hudRect.right) pl = hudRect.right - pw
                var pt = ps.rect.top - ph - 6f * density
                if (pt < insetTop + 4f * density) pt = ps.rect.bottom + 6f * density
                previewRect.set(pl, pt, pl + pw, pt + ph)

                fillPaint.color = 0xFF0A202D.toInt()
                strokePaint.color = Theme.ACCENT_CYAN
                strokePaint.strokeWidth = 1.6f * density
                canvas.drawRoundRect(previewRect, 10f * density, 10f * density, fillPaint)
                canvas.drawRoundRect(previewRect, 10f * density, 10f * density, strokePaint)

                if (!drawSpecialKeyGlyph(canvas, previewRect, pSpec, Theme.TEXT_PRIMARY, keyboard.isFnEffective)) {
                    val pLabel = keyboard.activeLabel(pSpec)
                    keyTextPaint.textSize = minOf(22f * density, previewRect.height() * 0.50f).coerceAtLeast(11f * density)
                    keyTextPaint.color = Theme.TEXT_PRIMARY
                    val pCy = previewRect.centerY() - (keyTextPaint.descent() + keyTextPaint.ascent()) * 0.5f
                    canvas.drawText(pLabel, previewRect.centerX(), pCy, keyTextPaint)
                }
            }
        }

        // Mouse clickbar, finger motion trail, halos, and gesture HUD capsule
        if (!padRect.isEmpty) {
            if (btnLeftDown || touchpad.isGestureDragging) drawActivePill(canvas, btnLeftRect, "LEFT", pillR, Theme.ACCENT_CYAN)
            if (btnMidDown) drawActivePill(canvas, btnMidRect, "MID", pillR, Theme.ACCENT_CYAN)
            if (btnRightDown) drawActivePill(canvas, btnRightRect, "RIGHT", pillR, Theme.ACCENT_CYAN)
            if (dragLocked) {
                drawActivePill(canvas, btnDragRect, "DRAG", pillR, Theme.ACCENT_DRAG)
                fillPaint.color = Theme.ACCENT_DRAG
                tempRect.set(
                    btnDragRect.centerX() - 16f * density,
                    btnDragRect.top + 3.5f * density,
                    btnDragRect.centerX() + 16f * density,
                    btnDragRect.top + 6f * density
                )
                canvas.drawRoundRect(tempRect, 2f * density, 2f * density, fillPaint)
            }

            val gestureTag = when (touchpad.activeGestureMode) {
                TouchpadEngine.GESTURE_DRAG -> "DRAGGING"
                TouchpadEngine.GESTURE_SCROLL -> "SCROLLING"
                TouchpadEngine.GESTURE_PINCH -> "PINCH ZOOM"
                TouchpadEngine.GESTURE_SWIPE3 -> "3F GESTURE"
                TouchpadEngine.GESTURE_SWIPE4 -> "4F GESTURE"
                else -> ""
            }
            if (gestureTag.isNotEmpty() && !gestureBadgeRect.isEmpty) {
                val gAccent = if (touchpad.activeGestureMode == TouchpadEngine.GESTURE_DRAG) Theme.ACCENT_DRAG else Theme.ACCENT_CYAN
                val br = gestureBadgeRect.height() * 0.5f
                fillPaint.color = Theme.HUD_POD_BG
                strokePaint.color = gAccent
                strokePaint.strokeWidth = 1.1f * density
                canvas.drawRoundRect(gestureBadgeRect, br, br, fillPaint)
                canvas.drawRoundRect(gestureBadgeRect, br, br, strokePaint)

                fillPaint.color = gAccent
                canvas.drawCircle(gestureBadgeRect.left + 10f * density, gestureBadgeRect.centerY(), 2.8f * density, fillPaint)
                badgeTextPaint.color = gAccent
                val bCy = gestureBadgeRect.centerY() - (badgeTextPaint.descent() + badgeTextPaint.ascent()) * 0.5f
                canvas.drawText(gestureTag, gestureBadgeRect.centerX() + 4f * density, bCy, badgeTextPaint)
            }

            var animatingTrail = false
            if (settings.showTouchHalo && touchpad.trailLen > 0) {
                val baseColor = if (touchpad.isGestureDragging || dragLocked) Theme.ACCENT_DRAG else Theme.ACCENT_CYAN
                val cap = touchpad.trailCapacity
                val len = touchpad.trailLen
                val startIdx = (touchpad.trailHead - len + cap) % cap
                for (k in 0 until len) {
                    val idx = (startIdx + k) % cap
                    val age = nowMs - touchpad.trailTimeMs[idx]
                    if (age in 0L until 220L) {
                        val life = 1f - (age / 220f)
                        val rDot = (4f + life * 10f) * density
                        trailPaint.color = baseColor
                        trailPaint.alpha = (life * life * 58f).toInt().coerceIn(2, 60)
                        canvas.drawCircle(touchpad.trailX[idx], touchpad.trailY[idx], rDot, trailPaint)
                        animatingTrail = true
                    }
                }
            }

            if (settings.showTouchHalo && touchpad.haloCount > 0) {
                val haloR = 19f * density
                val outerR = 32f * density
                val isDrag = touchpad.isGestureDragging || dragLocked
                haloPaint.color = if (isDrag) Theme.ACCENT_DRAG else Theme.ACCENT_CYAN
                haloFillPaint.color = if (isDrag) 0x2DF59E0B else Theme.ACCENT_HALO
                haloOuterPaint.color = if (isDrag) 0x13F59E0B else Theme.ACCENT_HALO_OUTER
                for (i in 0 until touchpad.haloCount) {
                    val hx = touchpad.haloX[i]
                    val hy = touchpad.haloY[i]
                    canvas.drawCircle(hx, hy, outerR, haloOuterPaint)
                    canvas.drawCircle(hx, hy, haloR, haloFillPaint)
                    canvas.drawCircle(hx, hy, haloR, haloPaint)
                }
            }

            if (animatingTrail) {
                postInvalidateOnAnimation()
            }
        }

        // HUD pill pressed highlights
        if (profileBtnDown && !profileBtnRect.isEmpty) drawActivePill(canvas, profileBtnRect, shortProfileLabel, pillR, Theme.ACCENT_CYAN)
        if (segPadDown) drawActivePill(canvas, segPadRect, "PAD", pillR - 2f * density, Theme.ACCENT_CYAN)
        if (segKeysDown) drawActivePill(canvas, segKeysRect, "KEYS", pillR - 2f * density, Theme.ACCENT_CYAN)
        if (segBothDown) drawActivePill(canvas, segBothRect, "BOTH", pillR - 2f * density, Theme.ACCENT_CYAN)
        if (linkBtnDown) drawActivePill(canvas, linkBtnRect, "LINK", pillR, Theme.ACCENT_CYAN)
        if (tuneBtnDown) drawActivePill(canvas, tuneBtnRect, if (profileBtnRect.isEmpty) "⚙" else "SETTINGS", pillR, Theme.ACCENT_CYAN)

        // Live status indicator & clipped telemetry inside status pod (zero allocs)
        val dotColor = when (lastTransportState) {
            TransportState.CONNECTED -> Theme.STATUS_OK
            TransportState.LISTENING, TransportState.CONNECTING -> Theme.STATUS_WARN
            TransportState.DISCONNECTED -> Theme.STATUS_ERR
        }
        val dotR = 4f * density
        val dotX = hudStatusRect.left + 14f * density
        val dotY = hudStatusRect.centerY() - 5f * density

        fillPaint.color = dotColor
        fillPaint.alpha = 46
        canvas.drawCircle(dotX, dotY, dotR * 2.1f, fillPaint)
        fillPaint.alpha = 255
        canvas.drawCircle(dotX, dotY, dotR, fillPaint)

        val textX = dotX + dotR + 9f * density
        canvas.save()
        canvas.clipRect(textX, hudStatusRect.top + 2f * density, hudStatusRect.right - 8f * density, hudStatusRect.bottom - 2f * density)
        if (statusCharLen > 0) {
            canvas.drawText(statusChars, 0, statusCharLen, textX, dotY + 4f * density, hudTextPaint)
        }
        if (latencyCharLen > 0) {
            val p50 = transportProvider()?.latency?.p50Ms ?: -1f
            subTextPaint.color = when {
                lastLatencyModeTag == LAT_TAG_BT_HID -> Theme.ACCENT_CYAN
                p50 < 0f -> Theme.TEXT_MUTED
                p50 < 15f -> Theme.ACCENT_CYAN
                else -> Theme.STATUS_WARN
            }
            canvas.drawText(latencyChars, 0, latencyCharLen, textX, dotY + 17f * density, subTextPaint)
        }
        canvas.restore()
    }

    private fun drawActivePill(c: Canvas, rect: RectF, label: String, r: Float, accent: Int) {
        if (rect.isEmpty) return
        fillPaint.color = Theme.SURFACE_PRESSED
        strokePaint.color = accent
        strokePaint.strokeWidth = 1.4f * density
        c.drawRoundRect(rect, r, r, fillPaint)
        c.drawRoundRect(rect, r, r, strokePaint)
        textPaint.color = accent
        textPaint.textSize = 10.5f * density
        val cy = rect.centerY() - (textPaint.descent() + textPaint.ascent()) * 0.5f
        c.drawText(label, rect.centerX(), cy, textPaint)
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        val entryNs = System.nanoTime()
        val action = event.actionMasked
        val actionIdx = event.actionIndex

        when (action) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_POINTER_DOWN -> {
                val pid = event.getPointerId(actionIdx)
                val x = event.getX(actionIdx)
                val y = event.getY(actionIdx)
                val owner = hitTestOwner(x, y)
                setPointerOwner(pid, owner)
                when (owner) {
                    OWNER_PAD -> touchpad.onPadPointerDown(
                        pid, x, y, event.getTouchMajor(actionIdx), event.eventTime, event, entryNs
                    )
                    OWNER_KEY -> {
                        val slotIdx = keyboard.hitTestSlot(x, y)
                        if (slotIdx >= 0) keyboard.onPointerDown(pid, slotIdx, entryNs, event.eventTime)
                    }
                    OWNER_BTN_L -> {
                        if (dragLocked) {
                            dragLocked = false
                            transportProvider()?.sendButton(Protocol.BTN_LEFT, false, entryNs, event.eventTime)
                        }
                        btnLeftDown = true
                        transportProvider()?.sendButton(Protocol.BTN_LEFT, true, entryNs, event.eventTime)
                        haptics.click()
                    }
                    OWNER_BTN_M -> {
                        btnMidDown = true
                        transportProvider()?.sendButton(Protocol.BTN_MIDDLE, true, entryNs, event.eventTime)
                        haptics.heavy()
                    }
                    OWNER_BTN_R -> {
                        btnRightDown = true
                        transportProvider()?.sendButton(Protocol.BTN_RIGHT, true, entryNs, event.eventTime)
                        haptics.doubleTick()
                    }
                    OWNER_BTN_DRAG -> {
                        dragLocked = !dragLocked
                        transportProvider()?.sendButton(Protocol.BTN_LEFT, dragLocked, entryNs, event.eventTime)
                        if (dragLocked) haptics.heavy() else haptics.click()
                    }
                    OWNER_HUD_PROFILE -> profileBtnDown = true
                    OWNER_SEG_PAD -> {
                        segPadDown = true
                        segLongPressed = false
                        removeCallbacks(segLongPressRunnable)
                        postDelayed(segLongPressRunnable, 520L)
                    }
                    OWNER_SEG_KEYS -> {
                        segKeysDown = true
                        segLongPressed = false
                        removeCallbacks(segLongPressRunnable)
                        postDelayed(segLongPressRunnable, 520L)
                    }
                    OWNER_SEG_BOTH -> {
                        segBothDown = true
                        segLongPressed = false
                        removeCallbacks(segLongPressRunnable)
                        postDelayed(segLongPressRunnable, 520L)
                    }
                    OWNER_HUD_LINK -> linkBtnDown = true
                    OWNER_HUD_TUNE -> tuneBtnDown = true
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_MOVE -> {
                if (!padRect.isEmpty) {
                    touchpad.onPadMove(event, entryNs)
                    if (settings.showTouchHalo || touchpad.isGestureDragging || touchpad.activeGestureMode != TouchpadEngine.GESTURE_NONE) {
                        invalidate()
                    }
                }
                return true
            }

            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val pid = event.getPointerId(actionIdx)
                val x = event.getX(actionIdx)
                val y = event.getY(actionIdx)
                val owner = takePointerOwner(pid)
                when (owner) {
                    OWNER_PAD -> touchpad.onPadPointerUp(pid, x, y, event.eventTime, entryNs)
                    OWNER_KEY -> keyboard.onPointerUp(pid, entryNs, event.eventTime)
                    OWNER_BTN_L -> {
                        if (btnLeftDown) {
                            btnLeftDown = false
                            if (!dragLocked) {
                                transportProvider()?.sendButton(Protocol.BTN_LEFT, false, entryNs, event.eventTime)
                                haptics.clickUp()
                            }
                        }
                    }
                    OWNER_BTN_M -> {
                        if (btnMidDown) {
                            btnMidDown = false
                            transportProvider()?.sendButton(Protocol.BTN_MIDDLE, false, entryNs, event.eventTime)
                            haptics.clickUp()
                        }
                    }
                    OWNER_BTN_R -> {
                        if (btnRightDown) {
                            btnRightDown = false
                            transportProvider()?.sendButton(Protocol.BTN_RIGHT, false, entryNs, event.eventTime)
                            haptics.clickUp()
                        }
                    }
                    OWNER_HUD_PROFILE -> {
                        profileBtnDown = false
                        if (!profileBtnRect.isEmpty && profileBtnRect.contains(x, y)) {
                            haptics.tick()
                            onProfileTap()
                        }
                    }
                    OWNER_SEG_PAD -> {
                        removeCallbacks(segLongPressRunnable)
                        segPadDown = false
                        if (!segLongPressed && segPadRect.contains(x, y)) {
                            haptics.tick()
                            onUiModeTap(SettingsStore.UiMode.PAD)
                        }
                    }
                    OWNER_SEG_KEYS -> {
                        removeCallbacks(segLongPressRunnable)
                        segKeysDown = false
                        if (!segLongPressed && segKeysRect.contains(x, y)) {
                            haptics.tick()
                            onUiModeTap(SettingsStore.UiMode.KEYS)
                        }
                    }
                    OWNER_SEG_BOTH -> {
                        removeCallbacks(segLongPressRunnable)
                        segBothDown = false
                        if (!segLongPressed && segBothRect.contains(x, y)) {
                            haptics.tick()
                            onUiModeTap(SettingsStore.UiMode.BOTH)
                        }
                    }
                    OWNER_HUD_LINK -> {
                        linkBtnDown = false
                        if (linkBtnRect.contains(x, y)) {
                            haptics.tick()
                            onReconnectTap()
                        }
                    }
                    OWNER_HUD_TUNE -> {
                        tuneBtnDown = false
                        if (tuneBtnRect.contains(x, y)) {
                            haptics.tick()
                            onTuneTap()
                        }
                    }
                }
                invalidate()
                return true
            }

            MotionEvent.ACTION_CANCEL -> {
                releaseAllActiveInputs()
                return true
            }
        }
        return super.onTouchEvent(event)
    }

    private fun hitTestOwner(x: Float, y: Float): Int {
        if (!padRect.isEmpty) {
            if (padRect.contains(x, y)) return OWNER_PAD
            if (btnLeftRect.contains(x, y)) return OWNER_BTN_L
            if (btnMidRect.contains(x, y)) return OWNER_BTN_M
            if (btnRightRect.contains(x, y)) return OWNER_BTN_R
            if (btnDragRect.contains(x, y)) return OWNER_BTN_DRAG
        }
        if (!profileBtnRect.isEmpty && profileBtnRect.contains(x, y)) return OWNER_HUD_PROFILE
        if (segPadRect.contains(x, y)) return OWNER_SEG_PAD
        if (segKeysRect.contains(x, y)) return OWNER_SEG_KEYS
        if (segBothRect.contains(x, y)) return OWNER_SEG_BOTH
        if (linkBtnRect.contains(x, y)) return OWNER_HUD_LINK
        if (tuneBtnRect.contains(x, y)) return OWNER_HUD_TUNE
        if (keyboard.hitTestSlot(x, y) >= 0) return OWNER_KEY
        return OWNER_NONE
    }

    private fun setPointerOwner(pid: Int, owner: Int) {
        for (i in 0 until maxTrackers) {
            if (trackedIds[i] == -1 || trackedIds[i] == pid) {
                trackedIds[i] = pid
                trackedOwners[i] = owner
                return
            }
        }
    }

    private fun takePointerOwner(pid: Int): Int {
        for (i in 0 until maxTrackers) {
            if (trackedIds[i] == pid) {
                val o = trackedOwners[i]
                trackedIds[i] = -1
                trackedOwners[i] = OWNER_NONE
                return o
            }
        }
        return OWNER_NONE
    }

    private fun updateHudBuffersIfNeeded(): Boolean {
        val t = transportProvider()
        var dirty = false
        if (t != null) {
            if (t.state != lastTransportState || t.statusDetail !== lastStatusDetailRef) {
                lastTransportState = t.state
                lastStatusDetailRef = t.statusDetail
                refreshStatusChars(t.state, t.statusDetail)
                dirty = true
            }
            val p50 = t.latency.p50Ms
            val p95 = t.latency.p95Ms
            val t50 = if (p50 >= 0f) (p50 * 10f).toInt() else -1
            val t95 = if (p95 >= 0f) (p95 * 10f).toInt() else -1
            val modeTag = computeLatencyModeTag(p50, lastTransportState, lastStatusDetailRef)
            if (t50 != lastRenderedP50Tenths || t95 != lastRenderedP95Tenths || modeTag != lastLatencyModeTag) {
                lastRenderedP50Tenths = t50
                lastRenderedP95Tenths = t95
                lastLatencyModeTag = modeTag
                refreshLatencyChars(p50, p95, lastTransportState, lastStatusDetailRef)
                dirty = true
            }
        }
        return dirty
    }

    private fun computeLatencyModeTag(p50Ms: Float, state: TransportState, detail: String): Int {
        if (p50Ms >= 0f) return LAT_TAG_METRICS
        if (state == TransportState.CONNECTED && detail.startsWith("BT HID")) return LAT_TAG_BT_HID
        if (detail.startsWith("BT HID")) return LAT_TAG_STANDBY
        return LAT_TAG_IDLE
    }

    private fun refreshStatusChars(state: TransportState, detail: String) {
        val text = if (detail.isNotEmpty()) detail else state.label
        val len = text.length.coerceAtMost(statusChars.size)
        for (i in 0 until len) statusChars[i] = text[i]
        statusCharLen = len
    }

    private fun refreshLatencyChars(p50Ms: Float, p95Ms: Float, state: TransportState, detail: String) {
        lastLatencyModeTag = computeLatencyModeTag(p50Ms, state, detail)
        if (p50Ms < 0f) {
            val s = when (lastLatencyModeTag) {
                LAT_TAG_BT_HID -> "Wireless HID · Active (No PC App)"
                LAT_TAG_STANDBY -> "Auto: Wireless BT HID + USB ready"
                else -> "Auto: Pair BT / Plug USB / Link Wi-Fi"
            }
            val n = s.length.coerceAtMost(latencyChars.size)
            for (i in 0 until n) latencyChars[i] = s[i]
            latencyCharLen = n
            return
        }
        var p = 0
        p = putAscii(latencyChars, p, "p50 ")
        p = putTenths(latencyChars, p, (p50Ms * 10f + 0.5f).toInt())
        p = putAscii(latencyChars, p, "ms · p95 ")
        p = putTenths(latencyChars, p, (p95Ms * 10f + 0.5f).toInt())
        p = putAscii(latencyChars, p, "ms")
        latencyCharLen = p
    }

    private fun putAscii(buf: CharArray, start: Int, s: String): Int {
        var p = start
        for (i in s.indices) {
            if (p >= buf.size) break
            buf[p++] = s[i]
        }
        return p
    }

    private fun putTenths(buf: CharArray, start: Int, tenths: Int): Int {
        val clamped = tenths.coerceIn(0, 9999)
        val whole = clamped / 10
        val frac = clamped % 10
        var p = start
        if (whole >= 100 && p < buf.size) buf[p++] = ('0'.code + (whole / 100) % 10).toChar()
        if (whole >= 10 && p < buf.size) buf[p++] = ('0'.code + (whole / 10) % 10).toChar()
        if (p < buf.size) buf[p++] = ('0'.code + whole % 10).toChar()
        if (p < buf.size) buf[p++] = '.'
        if (p < buf.size) buf[p++] = ('0'.code + frac).toChar()
        return p
    }

    companion object {
        private const val OWNER_NONE = 0
        private const val OWNER_PAD = 1
        private const val OWNER_BTN_L = 2
        private const val OWNER_BTN_M = 3
        private const val OWNER_BTN_R = 4
        private const val OWNER_BTN_DRAG = 5
        private const val OWNER_HUD_PROFILE = 6
        private const val OWNER_SEG_PAD = 7
        private const val OWNER_SEG_KEYS = 8
        private const val OWNER_SEG_BOTH = 9
        private const val OWNER_HUD_LINK = 10
        private const val OWNER_HUD_TUNE = 11
        private const val OWNER_KEY = 12

        private const val LAT_TAG_IDLE = 0
        private const val LAT_TAG_STANDBY = 1
        private const val LAT_TAG_BT_HID = 2
        private const val LAT_TAG_METRICS = 3
    }
}

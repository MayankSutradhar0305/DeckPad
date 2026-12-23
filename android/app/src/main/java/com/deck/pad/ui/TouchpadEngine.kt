package com.deck.pad.ui

import android.os.Build
import android.os.SystemClock
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import com.deck.pad.model.SettingsStore
import com.deck.pad.transport.Protocol
import com.deck.pad.transport.Transport
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Zero-allocation Priority-1 Precision Touchpad Engine:
 * - Unbuffered dispatch (API 21+) + historical sample draining
 * - Sub-pixel cursor & scroll accumulators
 * - Velocity-based acceleration curves (Linear / Smooth / Dynamic)
 * - 1-finger move/tap/tap-and-drag, 2-finger tap/natural scroll+momentum,
 *   pinch zoom (Ctrl+wheel), 3-finger tap/swipes, edge palm rejection.
 */
class TouchpadEngine(
    private val hostView: View,
    private val settings: SettingsStore,
    private val haptics: HapticsEngine,
    private val transportProvider: () -> Transport?,
    private val onTapPre: () -> Unit = {},
    private val onTapPost: () -> Unit = {}
) {
    private val density: Float = hostView.resources.displayMetrics.density
    private val touchSlopPx: Float = ViewConfiguration.get(hostView.context).scaledTouchSlop.toFloat()

    // Pad bounds in view coordinates
    var left: Float = 0f
    var top: Float = 0f
    var right: Float = 0f
    var bottom: Float = 0f

    // Pre-allocated pointer slot arrays (zero allocations on touch path)
    private val maxSlots = 10
    private val slotIds = IntArray(maxSlots) { -1 }
    private val slotDownX = FloatArray(maxSlots)
    private val slotDownY = FloatArray(maxSlots)
    private val slotLastX = FloatArray(maxSlots)
    private val slotLastY = FloatArray(maxSlots)
    private val slotPalm = BooleanArray(maxSlots)

    // Exposed active touch coordinates for AMOLED touch-halo feedback
    val haloX = FloatArray(maxSlots)
    val haloY = FloatArray(maxSlots)
    var haloCount = 0
        private set

    // Fixed circular motion-trail buffer (zero allocations)
    val trailCapacity = 16
    val trailX = FloatArray(trailCapacity)
    val trailY = FloatArray(trailCapacity)
    val trailTimeMs = LongArray(trailCapacity)
    var trailHead = 0
        private set
    var trailLen = 0
        private set

    private var activeCount = 0
    private var maxFingersSeen = 0

    // Gesture state
    private var mode = MODE_IDLE
    private var gestureStartTimeMs = 0L
    private var chordStartTimeMs = 0L
    private var gestureStartCx = 0f
    private var gestureStartCy = 0f
    private var prevCx = 0f
    private var prevCy = 0f
    private var prevSpan = 0f
    private var initialSpan = 0f
    private var prevSampleTimeMs = 0L
    private var threeSwipeFired = false
    private var fourSwipeFired = false
    private var motionDispatched = false
    private var movedBeforeChord = false

    // Tap-and-drag state
    private var lastSingleTapTimeMs = 0L
    private var lastSingleTapX = 0f
    private var lastSingleTapY = 0f
    private var tapAndDragArmed = false
    var isGestureDragging = false
        private set

    val activeGestureMode: Int
        get() = when {
            isGestureDragging -> GESTURE_DRAG
            mode == MODE_SCROLL_2 || flinging -> GESTURE_SCROLL
            mode == MODE_PINCH -> GESTURE_PINCH
            mode == MODE_SWIPE_3 -> GESTURE_SWIPE3
            mode == MODE_SWIPE_4 -> GESTURE_SWIPE4
            mode == MODE_MOVE_1 -> GESTURE_MOVE
            else -> GESTURE_NONE
        }

    // Sub-pixel remainders
    private var remMoveX = 0f
    private var remMoveY = 0f
    private var remScrollX = 0f
    private var remScrollY = 0f
    private var remZoom = 0f
    private var scrollDetentAccum = 0f
    private var zoomDetentAccum = 0f

    // Inertial scroll momentum
    private var velWheelX = 0f
    private var velWheelY = 0f
    private var flinging = false
    private var lastFlingNs = 0L

    // Pre-allocated combo buffers for 3-finger swipes
    private val comboVks = IntArray(4)
    private val comboScans = IntArray(4)
    private val comboExts = BooleanArray(4)

    private val flingRunnable = object : Runnable {
        override fun run() {
            if (!flinging) return
            val nowNs = System.nanoTime()
            val dtSec = ((nowNs - lastFlingNs) / 1_000_000_000f).coerceIn(0.004f, 0.05f)
            lastFlingNs = nowNs

            val decay = exp((-5.4f * dtSec).toDouble()).toFloat()
            velWheelX *= decay
            velWheelY *= decay

            val stepX = velWheelX * dtSec
            val stepY = velWheelY * dtSec
            remScrollX += stepX
            remScrollY += stepY

            val sendX = remScrollX.toInt()
            val sendY = remScrollY.toInt()
            remScrollX -= sendX
            remScrollY -= sendY

            if (sendX != 0 || sendY != 0) {
                transportProvider()?.sendScroll(sendX, sendY, nowNs, SystemClock.uptimeMillis())
            }

            if (hypot(velWheelX.toDouble(), velWheelY.toDouble()) < 22.0) {
                stopFling()
            } else {
                hostView.postOnAnimation(this)
            }
        }
    }

    fun contains(x: Float, y: Float): Boolean = x >= left && x <= right && y >= top && y <= bottom

    fun setBounds(l: Float, t: Float, r: Float, b: Float) {
        left = l
        top = t
        right = r
        bottom = b
    }

    fun reset(releaseRemote: Boolean = true) {
        stopFling()
        if (mode == MODE_PINCH) {
            transportProvider()?.sendZoom(Protocol.ZOOM_END, 0)
        }
        if (isGestureDragging && releaseRemote) {
            transportProvider()?.sendButton(Protocol.BTN_LEFT, false, System.nanoTime(), SystemClock.uptimeMillis())
        }
        isGestureDragging = false
        tapAndDragArmed = false
        threeSwipeFired = false
        fourSwipeFired = false
        motionDispatched = false
        movedBeforeChord = false
        chordStartTimeMs = 0L
        mode = MODE_IDLE
        activeCount = 0
        maxFingersSeen = 0
        haloCount = 0
        trailLen = 0
        trailHead = 0
        slotIds.fill(-1)
        slotPalm.fill(false)
        remMoveX = 0f
        remMoveY = 0f
        remScrollX = 0f
        remScrollY = 0f
        remZoom = 0f
    }

    fun onPadPointerDown(
        pid: Int,
        x: Float,
        y: Float,
        touchMajorPx: Float,
        eventTimeMs: Long,
        event: MotionEvent,
        entryNs: Long
    ) {
        if (activeCount == 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            hostView.requestUnbufferedDispatch(event)
        }
        stopFling()
        val checkEdgeMargin = activeCount == 0 || (eventTimeMs - gestureStartTimeMs) > 100L
        val palm = isPalmTouch(x, y, touchMajorPx, checkEdgeMargin)
        addSlot(pid, x, y, palm)
        if (!palm) {
            recomputeActiveCount()
            if (activeCount > maxFingersSeen) maxFingersSeen = activeCount
            if (mode == MODE_PINCH && activeCount != 2) {
                transportProvider()?.sendZoom(Protocol.ZOOM_END, 0)
            }
            if (isGestureDragging) {
                transportProvider()?.sendButton(Protocol.BTN_LEFT, false, entryNs, eventTimeMs)
                isGestureDragging = false
            }
            when (activeCount) {
                1 -> {
                    gestureStartTimeMs = eventTimeMs
                    chordStartTimeMs = eventTimeMs
                    motionDispatched = false
                    movedBeforeChord = false
                    threeSwipeFired = false
                    fourSwipeFired = false
                    gestureStartCx = x
                    gestureStartCy = y
                    prevCx = x
                    prevCy = y
                    prevSampleTimeMs = eventTimeMs
                    tapAndDragArmed = settings.tapAndDrag &&
                        (eventTimeMs - lastSingleTapTimeMs) <= 260L &&
                        hypot((x - lastSingleTapX).toDouble(), (y - lastSingleTapY).toDouble()) <= touchSlopPx * 2.6
                    mode = MODE_PENDING_1
                }
                2 -> {
                    tapAndDragArmed = false
                    movedBeforeChord = motionDispatched && (eventTimeMs - gestureStartTimeMs) > 130L
                    chordStartTimeMs = eventTimeMs
                    if (gestureStartTimeMs == 0L) gestureStartTimeMs = eventTimeMs
                    initTwoFingerOriginFromSlots(eventTimeMs)
                    mode = MODE_PENDING_2
                }
                3 -> {
                    tapAndDragArmed = false
                    movedBeforeChord = motionDispatched && (eventTimeMs - gestureStartTimeMs) > 130L
                    chordStartTimeMs = eventTimeMs
                    if (gestureStartTimeMs == 0L) gestureStartTimeMs = eventTimeMs
                    initCentroidOriginFromSlots(eventTimeMs)
                    threeSwipeFired = false
                    mode = MODE_PENDING_3
                }
                4 -> {
                    tapAndDragArmed = false
                    movedBeforeChord = motionDispatched && (eventTimeMs - gestureStartTimeMs) > 130L
                    chordStartTimeMs = eventTimeMs
                    if (gestureStartTimeMs == 0L) gestureStartTimeMs = eventTimeMs
                    initCentroidOriginFromSlots(eventTimeMs)
                    fourSwipeFired = false
                    mode = MODE_PENDING_4
                }
                else -> {
                    tapAndDragArmed = false
                    mode = MODE_MULTI_IGNORE
                }
            }
        }
        updateHalos()
        if (!palm && activeCount == 1) {
            appendTrail(x, y, eventTimeMs)
        }
    }

    fun onPadMove(event: MotionEvent, entryNs: Long) {
        if (activeCount <= 0) return
        val hist = event.historySize
        var batchMoveX = 0
        var batchMoveY = 0
        var batchScrollX = 0
        var batchScrollY = 0
        var batchZoom = 0

        for (h in 0 until hist) {
            val tMs = event.getHistoricalEventTime(h)
            updateSlotsFromHistorical(event, h)
            processMoveStep(tMs, entryNs) { mx, my, sx, sy, zd ->
                batchMoveX += mx
                batchMoveY += my
                batchScrollX += sx
                batchScrollY += sy
                batchZoom += zd
            }
        }
        updateSlotsFromCurrent(event)
        processMoveStep(event.eventTime, entryNs) { mx, my, sx, sy, zd ->
            batchMoveX += mx
            batchMoveY += my
            batchScrollX += sx
            batchScrollY += sy
            batchZoom += zd
        }

        val t = transportProvider()
        if (t != null) {
            if (batchMoveX != 0 || batchMoveY != 0) {
                motionDispatched = true
                t.sendMove(batchMoveX, batchMoveY, entryNs, event.eventTime)
            }
            if (batchScrollX != 0 || batchScrollY != 0) {
                motionDispatched = true
                t.sendScroll(batchScrollX, batchScrollY, entryNs, event.eventTime)
                scrollDetentAccum += abs(batchScrollY) + abs(batchScrollX)
                if (scrollDetentAccum >= 120f) {
                    scrollDetentAccum -= 120f
                    haptics.detent()
                }
            }
            if (batchZoom != 0) {
                motionDispatched = true
                t.sendZoom(Protocol.ZOOM_DELTA, batchZoom)
                zoomDetentAccum += abs(batchZoom)
                if (zoomDetentAccum >= 3f) {
                    zoomDetentAccum -= 3f
                    haptics.detent()
                }
            }
        }
        updateHalos()
        if (haloCount == 1) {
            appendTrail(haloX[0], haloY[0], event.eventTime)
        }
    }

    fun onPadPointerUp(pid: Int, upX: Float, upY: Float, eventTimeMs: Long, entryNs: Long) {
        val wasPalm = isSlotPalm(pid)
        removeSlot(pid)
        if (!wasPalm) {
            recomputeActiveCount()
            if (activeCount == 0) {
                finishActiveTouchSequence(upX, upY, eventTimeMs, entryNs)
            } else {
                if (mode == MODE_PINCH && activeCount != 2) {
                    transportProvider()?.sendZoom(Protocol.ZOOM_END, 0)
                }
                if (mode == MODE_SCROLL_2 && activeCount < 2) {
                    maybeStartFling()
                }
                if (activeCount == 1) {
                    val remSlot = firstActiveSlot()
                    if (remSlot >= 0) {
                        prevCx = slotLastX[remSlot]
                        prevCy = slotLastY[remSlot]
                    }
                    if (mode == MODE_MOVE_1 || mode == MODE_SCROLL_2 || mode == MODE_PINCH) {
                        mode = MODE_MOVE_1
                    } else if (mode == MODE_PENDING_2 || mode == MODE_PENDING_3 || mode == MODE_PENDING_4) {
                        mode = MODE_TAP_COOLDOWN
                    }
                } else if (activeCount == 2) {
                    if (mode == MODE_PENDING_3 || mode == MODE_PENDING_4) {
                        mode = MODE_TAP_COOLDOWN
                    } else if (mode != MODE_TAP_COOLDOWN && mode != MODE_SWIPE_3 && mode != MODE_SWIPE_4) {
                        initTwoFingerOriginFromSlots(eventTimeMs)
                    }
                } else if (activeCount == 3) {
                    if (mode == MODE_PENDING_4) {
                        mode = MODE_TAP_COOLDOWN
                    }
                }
            }
        }
        updateHalos()
    }

    private fun initTwoFingerOriginFromSlots(eventTimeMs: Long) {
        val i0 = nthActiveSlot(0)
        val i1 = nthActiveSlot(1)
        if (i0 >= 0 && i1 >= 0) {
            val x0 = slotLastX[i0]; val y0 = slotLastY[i0]
            val x1 = slotLastX[i1]; val y1 = slotLastY[i1]
            gestureStartCx = (x0 + x1) * 0.5f
            gestureStartCy = (y0 + y1) * 0.5f
            prevCx = gestureStartCx
            prevCy = gestureStartCy
            initialSpan = hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()).toFloat()
            prevSpan = initialSpan
            prevSampleTimeMs = eventTimeMs
        }
    }

    private fun initCentroidOriginFromSlots(eventTimeMs: Long) {
        var sx = 0f; var sy = 0f; var c = 0
        for (i in 0 until maxSlots) {
            if (slotIds[i] != -1 && !slotPalm[i]) {
                sx += slotLastX[i]; sy += slotLastY[i]; c++
            }
        }
        if (c > 0) {
            gestureStartCx = sx / c
            gestureStartCy = sy / c
            prevCx = gestureStartCx
            prevCy = gestureStartCy
            prevSampleTimeMs = eventTimeMs
        }
    }

    private inline fun processMoveStep(
        sampleTimeMs: Long,
        entryNs: Long,
        emit: (mx: Int, my: Int, sx: Int, sy: Int, zd: Int) -> Unit
    ) {
        if (activeCount <= 0) return
        val dtMs = (sampleTimeMs - prevSampleTimeMs).coerceIn(1L, 32L).toFloat()
        prevSampleTimeMs = sampleTimeMs

        if (activeCount == 1) {
            val idx = firstActiveSlot()
            if (idx < 0) return
            val x = slotLastX[idx]
            val y = slotLastY[idx]

            if (mode == MODE_PENDING_1) {
                val dist = hypot((x - gestureStartCx).toDouble(), (y - gestureStartCy).toDouble()).toFloat()
                if (tapAndDragArmed && (dist > touchSlopPx * 0.65f || (sampleTimeMs - gestureStartTimeMs) > 135L)) {
                    isGestureDragging = true
                    tapAndDragArmed = false
                    mode = MODE_DRAG_1
                    transportProvider()?.sendButton(Protocol.BTN_LEFT, true, entryNs, sampleTimeMs)
                    haptics.heavy()
                    prevCx = x
                    prevCy = y
                } else if (dist > touchSlopPx * 0.75f) {
                    mode = MODE_MOVE_1
                    prevCx = x
                    prevCy = y
                }
                return
            }

            if (mode == MODE_MOVE_1 || mode == MODE_DRAG_1) {
                val dxPx = x - prevCx
                val dyPx = y - prevCy
                prevCx = x
                prevCy = y

                val dxDp = dxPx / density
                val dyDp = dyPx / density
                val speedDpMs = hypot(dxDp.toDouble(), dyDp.toDouble()).toFloat() / dtMs
                val gain = computeAccelGain(speedDpMs) * settings.sensitivity

                remMoveX += dxDp * gain * 2.1f
                remMoveY += dyDp * gain * 2.1f

                val sendX = remMoveX.toInt()
                val sendY = remMoveY.toInt()
                remMoveX -= sendX
                remMoveY -= sendY
                if (sendX != 0 || sendY != 0) {
                    emit(sendX, sendY, 0, 0, 0)
                }
            }
            return
        }

        if (activeCount == 2) {
            val i0 = nthActiveSlot(0)
            val i1 = nthActiveSlot(1)
            if (i0 < 0 || i1 < 0) return
            val x0 = slotLastX[i0]
            val y0 = slotLastY[i0]
            val x1 = slotLastX[i1]
            val y1 = slotLastY[i1]
            val cx = (x0 + x1) * 0.5f
            val cy = (y0 + y1) * 0.5f
            val span = hypot((x1 - x0).toDouble(), (y1 - y0).toDouble()).toFloat()

            if (mode == MODE_PENDING_2) {
                val cDist = hypot((cx - gestureStartCx).toDouble(), (cy - gestureStartCy).toDouble()).toFloat()
                val spanDelta = abs(span - initialSpan)
                val pinchThresh = maxOf(touchSlopPx * 2.2f, 18f * density)
                val scrollThresh = maxOf(touchSlopPx * 1.45f, 12.5f * density)
                if (spanDelta > pinchThresh && spanDelta > cDist * 1.2f) {
                    mode = MODE_PINCH
                    prevSpan = span
                    remZoom = 0f
                    zoomDetentAccum = 0f
                    transportProvider()?.sendZoom(Protocol.ZOOM_START, 0)
                    haptics.tick()
                } else if (cDist > scrollThresh) {
                    mode = MODE_SCROLL_2
                    prevCx = cx
                    prevCy = cy
                    velWheelX = 0f
                    velWheelY = 0f
                    scrollDetentAccum = 0f
                }
                return
            }

            if (mode == MODE_PINCH) {
                val dSpanDp = (span - prevSpan) / density
                prevSpan = span
                remZoom += dSpanDp * 4.2f
                val step = remZoom.toInt()
                if (step != 0) {
                    remZoom -= step
                    emit(0, 0, 0, 0, step)
                }
                return
            }

            if (mode == MODE_SCROLL_2) {
                val dCxDp = (cx - prevCx) / density
                val dCyDp = (cy - prevCy) / density
                prevCx = cx
                prevCy = cy

                val signY = if (settings.naturalScroll) 1f else -1f
                val signX = if (settings.naturalScroll) -1f else 1f
                val scale = settings.scrollSpeed * 4.6f

                val wy = dCyDp * signY * scale
                val wx = dCxDp * signX * scale

                val dtSec = (dtMs / 1000f).coerceAtLeast(0.002f)
                velWheelX = velWheelX * 0.65f + (wx / dtSec) * 0.35f
                velWheelY = velWheelY * 0.65f + (wy / dtSec) * 0.35f

                remScrollX += wx
                remScrollY += wy

                val sx = remScrollX.toInt()
                val sy = remScrollY.toInt()
                remScrollX -= sx
                remScrollY -= sy
                if (sx != 0 || sy != 0) {
                    emit(0, 0, sx, sy, 0)
                }
            }
            return
        }

        if (activeCount == 3 && mode == MODE_PENDING_3 && !threeSwipeFired) {
            var sumX = 0f
            var sumY = 0f
            var found = 0
            for (i in 0 until maxSlots) {
                if (slotIds[i] != -1 && !slotPalm[i]) {
                    sumX += slotLastX[i]
                    sumY += slotLastY[i]
                    found++
                }
            }
            if (found == 3) {
                val cx = sumX / 3f
                val cy = sumY / 3f
                val dxDp = (cx - gestureStartCx) / density
                val dyDp = (cy - gestureStartCy) / density
                if (hypot(dxDp.toDouble(), dyDp.toDouble()) >= 32.0) {
                    threeSwipeFired = true
                    motionDispatched = true
                    mode = MODE_SWIPE_3
                    dispatchThreeFingerSwipe(dxDp, dyDp)
                    haptics.heavy()
                }
            }
            return
        }

        if (activeCount == 4 && mode == MODE_PENDING_4 && !fourSwipeFired) {
            var sumX = 0f
            var sumY = 0f
            var found = 0
            for (i in 0 until maxSlots) {
                if (slotIds[i] != -1 && !slotPalm[i]) {
                    sumX += slotLastX[i]
                    sumY += slotLastY[i]
                    found++
                }
            }
            if (found == 4) {
                val cx = sumX / 4f
                val cy = sumY / 4f
                val dxDp = (cx - gestureStartCx) / density
                val dyDp = (cy - gestureStartCy) / density
                if (hypot(dxDp.toDouble(), dyDp.toDouble()) >= 32.0) {
                    fourSwipeFired = true
                    motionDispatched = true
                    mode = MODE_SWIPE_4
                    dispatchFourFingerSwipe(dxDp, dyDp)
                    haptics.heavy()
                }
            }
        }
    }

    private fun computeAccelGain(speedDpMs: Float): Float {
        return when (settings.accelCurve) {
            SettingsStore.AccelCurve.LINEAR -> 1.0f
            SettingsStore.AccelCurve.SMOOTH -> 0.72f + 0.85f * sqrt(speedDpMs.coerceAtMost(4.5f))
            SettingsStore.AccelCurve.DYNAMIC -> 0.58f + 1.35f * speedDpMs.coerceAtMost(5.0f).pow(0.78f)
        }
    }

    private fun dispatchThreeFingerSwipe(dxDp: Float, dyDp: Float) {
        val t = transportProvider() ?: return
        if (abs(dyDp) >= abs(dxDp)) {
            if (dyDp < 0f) {
                // Up -> Win + Tab (Task View)
                comboVks[0] = Protocol.VK_LWIN; comboScans[0] = Protocol.SCAN_LWIN; comboExts[0] = true
                comboVks[1] = Protocol.VK_TAB; comboScans[1] = Protocol.SCAN_TAB; comboExts[1] = false
                t.sendCombo(comboVks, comboScans, comboExts, 2)
            } else {
                // Down -> Win + D (Show Desktop)
                comboVks[0] = Protocol.VK_LWIN; comboScans[0] = Protocol.SCAN_LWIN; comboExts[0] = true
                comboVks[1] = Protocol.VK_D; comboScans[1] = Protocol.SCAN_D; comboExts[1] = false
                t.sendCombo(comboVks, comboScans, comboExts, 2)
            }
        } else {
            if (settings.swipeAction == SettingsStore.SwipeAction.VIRTUAL_DESKTOP) {
                // Ctrl + Win + Left/Right
                comboVks[0] = Protocol.VK_CONTROL; comboScans[0] = Protocol.SCAN_LCTRL; comboExts[0] = false
                comboVks[1] = Protocol.VK_LWIN; comboScans[1] = Protocol.SCAN_LWIN; comboExts[1] = true
                if (dxDp > 0f) {
                    comboVks[2] = Protocol.VK_RIGHT; comboScans[2] = Protocol.SCAN_RIGHT; comboExts[2] = true
                } else {
                    comboVks[2] = Protocol.VK_LEFT; comboScans[2] = Protocol.SCAN_LEFT; comboExts[2] = true
                }
                t.sendCombo(comboVks, comboScans, comboExts, 3)
            } else {
                // Switch App -> Alt + Tab (or Alt+Shift+Tab when swiping left)
                if (dxDp >= 0f) {
                    comboVks[0] = Protocol.VK_MENU; comboScans[0] = Protocol.SCAN_LALT; comboExts[0] = false
                    comboVks[1] = Protocol.VK_TAB; comboScans[1] = Protocol.SCAN_TAB; comboExts[1] = false
                    t.sendCombo(comboVks, comboScans, comboExts, 2)
                } else {
                    comboVks[0] = Protocol.VK_MENU; comboScans[0] = Protocol.SCAN_LALT; comboExts[0] = false
                    comboVks[1] = Protocol.VK_SHIFT; comboScans[1] = Protocol.SCAN_LSHIFT; comboExts[1] = false
                    comboVks[2] = Protocol.VK_TAB; comboScans[2] = Protocol.SCAN_TAB; comboExts[2] = false
                    t.sendCombo(comboVks, comboScans, comboExts, 3)
                }
            }
        }
    }

    private fun dispatchFourFingerSwipe(dxDp: Float, dyDp: Float) {
        val t = transportProvider() ?: return
        if (abs(dyDp) >= abs(dxDp)) {
            if (dyDp < 0f) {
                // 4F Up -> Win + Tab (Task View)
                comboVks[0] = Protocol.VK_LWIN; comboScans[0] = Protocol.SCAN_LWIN; comboExts[0] = true
                comboVks[1] = Protocol.VK_TAB; comboScans[1] = Protocol.SCAN_TAB; comboExts[1] = false
                t.sendCombo(comboVks, comboScans, comboExts, 2)
            } else {
                // 4F Down -> Win + D (Show Desktop)
                comboVks[0] = Protocol.VK_LWIN; comboScans[0] = Protocol.SCAN_LWIN; comboExts[0] = true
                comboVks[1] = Protocol.VK_D; comboScans[1] = Protocol.SCAN_D; comboExts[1] = false
                t.sendCombo(comboVks, comboScans, comboExts, 2)
            }
        } else {
            // 4F Left/Right -> Switch Virtual Desktops (Ctrl + Win + Left/Right)
            comboVks[0] = Protocol.VK_CONTROL; comboScans[0] = Protocol.SCAN_LCTRL; comboExts[0] = false
            comboVks[1] = Protocol.VK_LWIN; comboScans[1] = Protocol.SCAN_LWIN; comboExts[1] = true
            if (dxDp > 0f) {
                comboVks[2] = Protocol.VK_RIGHT; comboScans[2] = Protocol.SCAN_RIGHT; comboExts[2] = true
            } else {
                comboVks[2] = Protocol.VK_LEFT; comboScans[2] = Protocol.SCAN_LEFT; comboExts[2] = true
            }
            t.sendCombo(comboVks, comboScans, comboExts, 3)
        }
    }

    private fun dispatchThreeFingerTap(entryNs: Long, eventTimeMs: Long) {
        val t = transportProvider() ?: return
        when (settings.threeFingerTapAction) {
            SettingsStore.ThreeFingerTapAction.SEARCH -> {
                onTapPre()
                comboVks[0] = Protocol.VK_LWIN; comboScans[0] = Protocol.SCAN_LWIN; comboExts[0] = true
                comboVks[1] = Protocol.VK_S; comboScans[1] = Protocol.SCAN_S; comboExts[1] = false
                t.sendCombo(comboVks, comboScans, comboExts, 2)
                onTapPost()
                haptics.doubleTick()
            }
            SettingsStore.ThreeFingerTapAction.MIDDLE_CLICK -> {
                fireTapClick(Protocol.BTN_MIDDLE, entryNs, eventTimeMs)
                haptics.heavy()
            }
        }
    }

    private fun dispatchFourFingerTap(entryNs: Long, eventTimeMs: Long) {
        val t = transportProvider() ?: return
        when (settings.fourFingerTapAction) {
            SettingsStore.FourFingerTapAction.NOTIFICATIONS -> {
                onTapPre()
                comboVks[0] = Protocol.VK_LWIN; comboScans[0] = Protocol.SCAN_LWIN; comboExts[0] = true
                comboVks[1] = Protocol.VK_N; comboScans[1] = Protocol.SCAN_N; comboExts[1] = false
                t.sendCombo(comboVks, comboScans, comboExts, 2)
                onTapPost()
                haptics.heavy()
            }
            SettingsStore.FourFingerTapAction.QUICK_SETTINGS -> {
                onTapPre()
                comboVks[0] = Protocol.VK_LWIN; comboScans[0] = Protocol.SCAN_LWIN; comboExts[0] = true
                comboVks[1] = Protocol.VK_A; comboScans[1] = Protocol.SCAN_A; comboExts[1] = false
                t.sendCombo(comboVks, comboScans, comboExts, 2)
                onTapPost()
                haptics.heavy()
            }
            SettingsStore.FourFingerTapAction.MIDDLE_CLICK -> {
                fireTapClick(Protocol.BTN_MIDDLE, entryNs, eventTimeMs)
                haptics.heavy()
            }
        }
    }

    private fun finishActiveTouchSequence(upX: Float, upY: Float, eventTimeMs: Long, entryNs: Long) {
        val singleElapsedMs = eventTimeMs - gestureStartTimeMs
        val chordElapsedMs = eventTimeMs - chordStartTimeMs
        if (mode == MODE_PINCH) {
            transportProvider()?.sendZoom(Protocol.ZOOM_END, 0)
        } else if (isGestureDragging) {
            transportProvider()?.sendButton(Protocol.BTN_LEFT, false, entryNs, eventTimeMs)
            isGestureDragging = false
            lastSingleTapTimeMs = 0L
            haptics.clickUp()
        } else if (mode == MODE_SCROLL_2) {
            maybeStartFling()
        } else if (settings.tapToClick) {
            when (maxFingersSeen) {
                1 -> if (singleElapsedMs <= 260L && (mode == MODE_PENDING_1 || mode == MODE_TAP_COOLDOWN)) {
                    fireTapClick(Protocol.BTN_LEFT, entryNs, eventTimeMs)
                    haptics.click()
                    lastSingleTapTimeMs = eventTimeMs
                    lastSingleTapX = upX
                    lastSingleTapY = upY
                }
                2 -> if (chordElapsedMs <= 320L && !movedBeforeChord && (mode == MODE_PENDING_2 || mode == MODE_TAP_COOLDOWN)) {
                    fireTapClick(Protocol.BTN_RIGHT, entryNs, eventTimeMs)
                    haptics.doubleTick()
                    lastSingleTapTimeMs = 0L
                }
                3 -> if (chordElapsedMs <= 320L && !threeSwipeFired && (mode == MODE_PENDING_3 || mode == MODE_TAP_COOLDOWN)) {
                    dispatchThreeFingerTap(entryNs, eventTimeMs)
                    lastSingleTapTimeMs = 0L
                }
                4 -> if (chordElapsedMs <= 320L && !fourSwipeFired && (mode == MODE_PENDING_4 || mode == MODE_TAP_COOLDOWN)) {
                    dispatchFourFingerTap(entryNs, eventTimeMs)
                    lastSingleTapTimeMs = 0L
                }
            }
        }
        tapAndDragArmed = false
        threeSwipeFired = false
        fourSwipeFired = false
        motionDispatched = false
        movedBeforeChord = false
        mode = MODE_IDLE
        maxFingersSeen = 0
    }

    private fun fireTapClick(btn: Int, entryNs: Long, eventTimeMs: Long) {
        val t = transportProvider() ?: return
        onTapPre()
        t.sendButton(btn, true, entryNs, eventTimeMs)
        t.sendButton(btn, false, entryNs, eventTimeMs)
        onTapPost()
    }

    private fun maybeStartFling() {
        if (!settings.scrollMomentum) return
        if (hypot(velWheelX.toDouble(), velWheelY.toDouble()) >= 75.0) {
            flinging = true
            lastFlingNs = System.nanoTime()
            hostView.postOnAnimation(flingRunnable)
        }
    }

    private fun stopFling() {
        if (flinging) {
            flinging = false
            hostView.removeCallbacks(flingRunnable)
        }
        velWheelX = 0f
        velWheelY = 0f
    }

    private fun isPalmTouch(x: Float, y: Float, touchMajorPx: Float, checkEdges: Boolean): Boolean {
        if (touchMajorPx > 28f * density) {
            return true
        }
        if (checkEdges) {
            val palmMarginPx = settings.palmEdgeDp * density
            if (palmMarginPx > 0f) {
                val leftMargin = if (left < 24f * density) palmMarginPx else palmMarginPx * 0.45f
                val rightMargin = if (right > hostView.width - 24f * density) palmMarginPx else palmMarginPx * 0.45f
                val bottomCheck = bottom >= hostView.height - 32f * density && y > bottom - palmMarginPx
                if (x < left + leftMargin || x > right - rightMargin || bottomCheck) {
                    return true
                }
            }
        }
        return false
    }

    private fun addSlot(pid: Int, x: Float, y: Float, palm: Boolean) {
        for (i in 0 until maxSlots) {
            if (slotIds[i] == -1) {
                slotIds[i] = pid
                slotDownX[i] = x
                slotDownY[i] = y
                slotLastX[i] = x
                slotLastY[i] = y
                slotPalm[i] = palm
                break
            }
        }
        recomputeActiveCount()
    }

    private fun removeSlot(pid: Int) {
        for (i in 0 until maxSlots) {
            if (slotIds[i] == pid) {
                slotIds[i] = -1
                slotPalm[i] = false
                break
            }
        }
    }

    private fun isSlotPalm(pid: Int): Boolean {
        for (i in 0 until maxSlots) {
            if (slotIds[i] == pid) return slotPalm[i]
        }
        return false
    }

    private fun recomputeActiveCount() {
        var c = 0
        for (i in 0 until maxSlots) {
            if (slotIds[i] != -1 && !slotPalm[i]) c++
        }
        activeCount = c
    }

    private fun firstActiveSlot(): Int {
        for (i in 0 until maxSlots) {
            if (slotIds[i] != -1 && !slotPalm[i]) return i
        }
        return -1
    }

    private fun nthActiveSlot(n: Int): Int {
        var seen = 0
        for (i in 0 until maxSlots) {
            if (slotIds[i] != -1 && !slotPalm[i]) {
                if (seen == n) return i
                seen++
            }
        }
        return -1
    }

    private fun updateSlotsFromHistorical(event: MotionEvent, h: Int) {
        val pc = event.pointerCount
        for (pi in 0 until pc) {
            val pid = event.getPointerId(pi)
            for (s in 0 until maxSlots) {
                if (slotIds[s] == pid) {
                    slotLastX[s] = event.getHistoricalX(pi, h)
                    slotLastY[s] = event.getHistoricalY(pi, h)
                    break
                }
            }
        }
    }

    private fun updateSlotsFromCurrent(event: MotionEvent) {
        val pc = event.pointerCount
        for (pi in 0 until pc) {
            val pid = event.getPointerId(pi)
            for (s in 0 until maxSlots) {
                if (slotIds[s] == pid) {
                    slotLastX[s] = event.getX(pi)
                    slotLastY[s] = event.getY(pi)
                    break
                }
            }
        }
    }

    private fun appendTrail(x: Float, y: Float, timeMs: Long) {
        if (trailLen > 0) {
            val prevIdx = (trailHead - 1 + trailCapacity) % trailCapacity
            val dx = x - trailX[prevIdx]
            val dy = y - trailY[prevIdx]
            if (dx * dx + dy * dy < (5f * density) * (5f * density) && (timeMs - trailTimeMs[prevIdx]) < 24L) {
                return
            }
        }
        trailX[trailHead] = x
        trailY[trailHead] = y
        trailTimeMs[trailHead] = timeMs
        trailHead = (trailHead + 1) % trailCapacity
        if (trailLen < trailCapacity) trailLen++
    }

    private fun updateHalos() {
        var n = 0
        for (i in 0 until maxSlots) {
            if (slotIds[i] != -1 && !slotPalm[i]) {
                haloX[n] = slotLastX[i]
                haloY[n] = slotLastY[i]
                n++
            }
        }
        haloCount = n
    }

    companion object {
        const val GESTURE_NONE = 0
        const val GESTURE_MOVE = 1
        const val GESTURE_DRAG = 2
        const val GESTURE_SCROLL = 3
        const val GESTURE_PINCH = 4
        const val GESTURE_SWIPE3 = 5
        const val GESTURE_SWIPE4 = 6

        private const val MODE_IDLE = 0
        private const val MODE_PENDING_1 = 1
        private const val MODE_MOVE_1 = 2
        private const val MODE_DRAG_1 = 3
        private const val MODE_PENDING_2 = 4
        private const val MODE_SCROLL_2 = 5
        private const val MODE_PINCH = 6
        private const val MODE_PENDING_3 = 7
        private const val MODE_SWIPE_3 = 8
        private const val MODE_TAP_COOLDOWN = 9
        private const val MODE_MULTI_IGNORE = 10
        private const val MODE_PENDING_4 = 11
        private const val MODE_SWIPE_4 = 12
    }
}

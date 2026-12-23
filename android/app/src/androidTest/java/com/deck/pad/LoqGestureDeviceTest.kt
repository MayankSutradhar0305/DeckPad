package com.deck.pad

import android.os.SystemClock
import android.test.ActivityInstrumentationTestCase2
import android.view.MotionEvent
import android.view.ViewGroup
import com.deck.pad.model.SettingsStore
import com.deck.pad.transport.LatencyTracker
import com.deck.pad.transport.Protocol
import com.deck.pad.transport.Transport
import com.deck.pad.transport.TransportListener
import com.deck.pad.transport.TransportState
import com.deck.pad.ui.DeckPadView
import com.deck.pad.ui.HapticsEngine
import com.deck.pad.ui.TouchpadEngine
import com.deck.pad.ui.WinKeyCodes
import junit.framework.Assert

@Suppress("DEPRECATION")
class LoqGestureDeviceTest : ActivityInstrumentationTestCase2<MainActivity>(MainActivity::class.java) {

    private class RecordingTransport : Transport {
        override val name: String = "mock"
        override val state: TransportState = TransportState.CONNECTED
        override val statusDetail: String = "Connected"
        override val latency: LatencyTracker = LatencyTracker()

        val events = ArrayList<String>()

        override fun start(listener: TransportListener) {}
        override fun stop() {}
        override fun reconnect() {}

        override fun sendMove(dx: Int, dy: Int, touchEntryNs: Long, eventTimeMs: Long) {
            events.add("MOVE:$dx,$dy")
        }

        override fun sendScroll(sx: Int, sy: Int, touchEntryNs: Long, eventTimeMs: Long) {
            events.add("SCROLL:$sx,$sy")
        }

        override fun sendZoom(phase: Int, delta: Int) {
            events.add("ZOOM:$phase:$delta")
        }

        override fun sendButton(btn: Int, down: Boolean, touchEntryNs: Long, eventTimeMs: Long) {
            events.add("BTN:$btn:${if (down) "D" else "U"}")
        }

        override fun sendKey(
            vk: Int,
            scan: Int,
            down: Boolean,
            extended: Boolean,
            touchEntryNs: Long,
            eventTimeMs: Long
        ) {
            events.add("KEY:$vk:${if (down) "D" else "U"}")
        }

        override fun sendCombo(vks: IntArray, scans: IntArray, extendeds: BooleanArray, count: Int) {
            val sb = StringBuilder("COMBO:")
            for (i in 0 until count) {
                if (i > 0) sb.append('+')
                sb.append("0x").append(vks[i].toString(16).uppercase())
            }
            events.add(sb.toString())
        }

        override fun sendReleaseAll() {
            events.add("RELEASE_ALL")
        }
    }

    private fun obtainMultiTouch(
        downTime: Long,
        eventTime: Long,
        action: Int,
        xs: FloatArray,
        ys: FloatArray,
        ids: IntArray,
        actionIndex: Int = 0
    ): MotionEvent {
        val n = ids.size
        val props = Array(n) { i ->
            MotionEvent.PointerProperties().apply {
                id = ids[i]
                toolType = MotionEvent.TOOL_TYPE_FINGER
            }
        }
        val coords = Array(n) { i ->
            MotionEvent.PointerCoords().apply {
                x = xs[i]
                y = ys[i]
                pressure = 0.6f
                size = 0.1f
                touchMajor = 12f
                touchMinor = 10f
            }
        }
        val effectiveAction = if (n > 1 && (action == MotionEvent.ACTION_POINTER_DOWN || action == MotionEvent.ACTION_POINTER_UP)) {
            action or (actionIndex shl MotionEvent.ACTION_POINTER_INDEX_SHIFT)
        } else {
            action
        }
        return MotionEvent.obtain(
            downTime,
            eventTime,
            effectiveAction,
            n,
            props,
            coords,
            0,
            0,
            1f,
            1f,
            0,
            0,
            0,
            0
        )
    }

    fun testTouchpadEngineAndBtHidModifiers1To1() {
        val act = activity
        var uiErr: Throwable? = null
        instrumentation.runOnMainSync {
          try {
            val density = act.resources.displayMetrics.density
            val settings = SettingsStore(act).apply {
                tapToClick = true
                tapAndDrag = true
                naturalScroll = true
                swipeAction = SettingsStore.SwipeAction.APP_SWITCH
                threeFingerTapAction = SettingsStore.ThreeFingerTapAction.SEARCH
                fourFingerTapAction = SettingsStore.FourFingerTapAction.NOTIFICATIONS
                palmEdgeDp = 12f
                hapticsEnabled = false
            }
            val haptics = HapticsEngine(act, settings)
            val rec = RecordingTransport()

            val root = act.findViewById<ViewGroup>(android.R.id.content)
            val padView = root.getChildAt(0) as DeckPadView
            val engine = TouchpadEngine(padView, settings, haptics, { rec })
            engine.setBounds(0f, 0f, 1200f * density, 700f * density)

            val cx = 600f * density
            val cy = 350f * density
            var t = 10_000L

            fun feed(ev: MotionEvent, op: (MotionEvent) -> Unit) {
                op(ev)
                ev.recycle()
            }

            // 0. BT HID modifier & LOQ key VK -> HID coverage check
            val requiredVks = intArrayOf(
                Protocol.VK_SHIFT, Protocol.VK_CONTROL, Protocol.VK_MENU, Protocol.VK_LWIN,
                Protocol.VK_TAB, Protocol.VK_A, Protocol.VK_D, Protocol.VK_N, Protocol.VK_S,
                Protocol.VK_LEFT, Protocol.VK_RIGHT
            )
            for (vk in requiredVks) {
                Assert.assertTrue("Missing HID mapping for VK 0x${vk.toString(16)}", WinKeyCodes.hidForVk(vk) != 0)
            }

            // 1. 1F Tap -> Left Click
            rec.events.clear()
            val down0 = t
            feed(obtainMultiTouch(down0, t, MotionEvent.ACTION_DOWN, floatArrayOf(cx), floatArrayOf(cy), intArrayOf(0))) {
                engine.onPadPointerDown(0, cx, cy, 12f, t, it, System.nanoTime())
            }
            t += 55L
            feed(obtainMultiTouch(down0, t, MotionEvent.ACTION_UP, floatArrayOf(cx), floatArrayOf(cy), intArrayOf(0))) {
                engine.onPadPointerUp(0, cx, cy, t, System.nanoTime())
            }
            Assert.assertEquals(listOf("BTN:1:D", "BTN:1:U"), rec.events)

            // 2. 1F Double-Tap & Slide (Tap-and-Drag)
            t += 90L
            val dStart = t
            val dragStartEv = obtainMultiTouch(dStart, t, MotionEvent.ACTION_DOWN, floatArrayOf(cx), floatArrayOf(cy), intArrayOf(0))
            engine.onPadPointerDown(0, cx, cy, 12f, t, dragStartEv, System.nanoTime())
            dragStartEv.recycle()
            t += 45L
            val dragMove1 = obtainMultiTouch(dStart, t, MotionEvent.ACTION_MOVE, floatArrayOf(cx + 12f * density), floatArrayOf(cy), intArrayOf(0))
            engine.onPadMove(dragMove1, System.nanoTime())
            dragMove1.recycle()
            t += 20L
            val dragMove2 = obtainMultiTouch(dStart, t, MotionEvent.ACTION_MOVE, floatArrayOf(cx + 35f * density), floatArrayOf(cy), intArrayOf(0))
            engine.onPadMove(dragMove2, System.nanoTime())
            dragMove2.recycle()
            Assert.assertTrue("Tap-and-drag should engage dragging", engine.isGestureDragging)
            t += 20L
            engine.onPadPointerUp(0, cx + 35f * density, cy, t, System.nanoTime())
            Assert.assertFalse(engine.isGestureDragging)
            Assert.assertTrue("Should release drag BTN_LEFT", rec.events.last() == "BTN:1:U")

            // 3. Staggered 2F Tap with 45ms stagger + 9dp initial jitter -> Right Click (zero scroll leak!)
            rec.events.clear()
            t += 300L
            val d2 = t
            feed(obtainMultiTouch(d2, t, MotionEvent.ACTION_DOWN, floatArrayOf(cx), floatArrayOf(cy), intArrayOf(0))) {
                engine.onPadPointerDown(0, cx, cy, 12f, t, it, System.nanoTime())
            }
            t += 25L
            feed(obtainMultiTouch(d2, t, MotionEvent.ACTION_MOVE, floatArrayOf(cx + 8f * density), floatArrayOf(cy), intArrayOf(0))) {
                engine.onPadMove(it, System.nanoTime())
            }
            t += 20L
            feed(obtainMultiTouch(d2, t, MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(cx + 8f * density, cx + 48f * density), floatArrayOf(cy, cy), intArrayOf(0, 1), 1)) {
                engine.onPadPointerDown(1, cx + 48f * density, cy, 12f, t, it, System.nanoTime())
            }
            t += 35L
            feed(obtainMultiTouch(d2, t, MotionEvent.ACTION_MOVE, floatArrayOf(cx + 15f * density, cx + 56f * density), floatArrayOf(cy + 2f * density, cy + 2f * density), intArrayOf(0, 1))) {
                engine.onPadMove(it, System.nanoTime())
            }
            t += 30L
            engine.onPadPointerUp(1, cx + 56f * density, cy + 2f * density, t, System.nanoTime())
            t += 35L
            engine.onPadPointerUp(0, cx + 15f * density, cy + 2f * density, t, System.nanoTime())
            Assert.assertEquals("Staggered 2F tap must produce Right Click", listOf("BTN:2:D", "BTN:2:U"), rec.events)

            // 4. Simultaneous 2F Tap near right pad edge -> still Right Click (not swallowed as palm)
            rec.events.clear()
            t += 250L
            val dEdge = t
            val rx1 = 1150f * density
            val rx2 = 1194f * density // within 6dp of right edge!
            feed(obtainMultiTouch(dEdge, t, MotionEvent.ACTION_DOWN, floatArrayOf(rx1), floatArrayOf(cy), intArrayOf(0))) {
                engine.onPadPointerDown(0, rx1, cy, 12f, t, it, System.nanoTime())
            }
            t += 20L
            feed(obtainMultiTouch(dEdge, t, MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(rx1, rx2), floatArrayOf(cy, cy), intArrayOf(0, 1), 1)) {
                engine.onPadPointerDown(1, rx2, cy, 12f, t, it, System.nanoTime())
            }
            t += 45L
            engine.onPadPointerUp(1, rx2, cy, t, System.nanoTime())
            t += 15L
            engine.onPadPointerUp(0, rx1, cy, t, System.nanoTime())
            Assert.assertEquals(listOf("BTN:2:D", "BTN:2:U"), rec.events)

            // 5. 2F Scroll -> Natural Scroll (zero BTN_RIGHT)
            rec.events.clear()
            t += 250L
            val dScroll = t
            feed(obtainMultiTouch(dScroll, t, MotionEvent.ACTION_DOWN, floatArrayOf(cx), floatArrayOf(cy), intArrayOf(0))) {
                engine.onPadPointerDown(0, cx, cy, 12f, t, it, System.nanoTime())
            }
            feed(obtainMultiTouch(dScroll, t, MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(cx, cx + 40f * density), floatArrayOf(cy, cy), intArrayOf(0, 1), 1)) {
                engine.onPadPointerDown(1, cx + 40f * density, cy, 12f, t, it, System.nanoTime())
            }
            for (step in 1..4) {
                t += 16L
                val dy = -12f * step * density
                feed(obtainMultiTouch(dScroll, t, MotionEvent.ACTION_MOVE, floatArrayOf(cx, cx + 40f * density), floatArrayOf(cy + dy, cy + dy), intArrayOf(0, 1))) {
                    engine.onPadMove(it, System.nanoTime())
                }
            }
            t += 20L
            engine.onPadPointerUp(1, cx + 40f * density, cy - 48f * density, t, System.nanoTime())
            engine.onPadPointerUp(0, cx, cy - 48f * density, t, System.nanoTime())
            engine.reset(false)
            Assert.assertTrue("Should emit SCROLL", rec.events.any { it.startsWith("SCROLL:") })
            Assert.assertFalse("Scroll must not right click", rec.events.any { it.startsWith("BTN:2") })

            // 6. 2F Pinch -> ZOOM_START, ZOOM_DELTA, ZOOM_END
            rec.events.clear()
            t += 250L
            val dPinch = t
            feed(obtainMultiTouch(dPinch, t, MotionEvent.ACTION_DOWN, floatArrayOf(cx - 30f * density), floatArrayOf(cy), intArrayOf(0))) {
                engine.onPadPointerDown(0, cx - 30f * density, cy, 12f, t, it, System.nanoTime())
            }
            feed(obtainMultiTouch(dPinch, t, MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(cx - 30f * density, cx + 30f * density), floatArrayOf(cy, cy), intArrayOf(0, 1), 1)) {
                engine.onPadPointerDown(1, cx + 30f * density, cy, 12f, t, it, System.nanoTime())
            }
            t += 20L
            for (step in 1..3) {
                val r = (30f + step * 14f) * density
                feed(obtainMultiTouch(dPinch, t, MotionEvent.ACTION_MOVE, floatArrayOf(cx - r, cx + r), floatArrayOf(cy, cy), intArrayOf(0, 1))) {
                    engine.onPadMove(it, System.nanoTime())
                }
                t += 18L
            }
            engine.onPadPointerUp(1, cx + 72f * density, cy, t, System.nanoTime())
            engine.onPadPointerUp(0, cx - 72f * density, cy, t, System.nanoTime())
            Assert.assertTrue("Missing ZOOM_START: ${rec.events}", rec.events.contains("ZOOM:1:0"))
            Assert.assertTrue("Missing ZOOM_DELTA: ${rec.events}", rec.events.any { it.startsWith("ZOOM:2:") })
            Assert.assertTrue("Missing ZOOM_END: ${rec.events}", rec.events.contains("ZOOM:0:0"))

            // 7. 3F Tap (Lenovo LOQ Default -> Win+S) + Middle Click option
            fun tapNFingers(n: Int) {
                rec.events.clear()
                t += 250L
                val dN = t
                val xs = FloatArray(n) { i -> cx + (i - (n - 1) * 0.5f) * 32f * density }
                val ys = FloatArray(n) { cy }
                val ids = IntArray(n) { it }
                for (k in 0 until n) {
                    t += 12L
                    val actType = if (k == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN
                    feed(obtainMultiTouch(dN, t, actType, xs.copyOf(k + 1), ys.copyOf(k + 1), ids.copyOf(k + 1), k)) {
                        engine.onPadPointerDown(k, xs[k], ys[k], 12f, t, it, System.nanoTime())
                    }
                }
                t += 35L
                for (k in n - 1 downTo 0) {
                    t += 14L
                    engine.onPadPointerUp(k, xs[k], ys[k], t, System.nanoTime())
                }
            }

            tapNFingers(3)
            Assert.assertEquals("3F tap LOQ default -> Win+S", listOf("COMBO:0x5B+0x53"), rec.events)

            settings.threeFingerTapAction = SettingsStore.ThreeFingerTapAction.MIDDLE_CLICK
            tapNFingers(3)
            Assert.assertEquals("3F tap Middle Click mode", listOf("BTN:3:D", "BTN:3:U"), rec.events)
            settings.threeFingerTapAction = SettingsStore.ThreeFingerTapAction.SEARCH

            // 8. 4F Tap staggered (4->3->2->1->0) -> Win+N (LOQ Default) & Win+A option
            tapNFingers(4)
            Assert.assertEquals("4F tap LOQ default -> Win+N", listOf("COMBO:0x5B+0x4E"), rec.events)

            settings.fourFingerTapAction = SettingsStore.FourFingerTapAction.QUICK_SETTINGS
            tapNFingers(4)
            Assert.assertEquals("4F tap Quick Settings -> Win+A", listOf("COMBO:0x5B+0x41"), rec.events)
            settings.fourFingerTapAction = SettingsStore.FourFingerTapAction.NOTIFICATIONS

            // 9. 3F & 4F Directional Swipes
            fun swipeNFingers(n: Int, dxDp: Float, dyDp: Float) {
                rec.events.clear()
                t += 250L
                val dN = t
                val xs = FloatArray(n) { i -> cx + (i - (n - 1) * 0.5f) * 30f * density }
                val ys = FloatArray(n) { cy }
                val ids = IntArray(n) { it }
                for (k in 0 until n) {
                    val actType = if (k == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN
                    feed(obtainMultiTouch(dN, t, actType, xs.copyOf(k + 1), ys.copyOf(k + 1), ids.copyOf(k + 1), k)) {
                        engine.onPadPointerDown(k, xs[k], ys[k], 12f, t, it, System.nanoTime())
                    }
                }
                for (s in 1..3) {
                    t += 16L
                    val frac = s / 3f
                    val mxs = FloatArray(n) { i -> xs[i] + dxDp * frac * density }
                    val mys = FloatArray(n) { i -> ys[i] + dyDp * frac * density }
                    feed(obtainMultiTouch(dN, t, MotionEvent.ACTION_MOVE, mxs, mys, ids)) {
                        engine.onPadMove(it, System.nanoTime())
                    }
                }
                t += 16L
                for (k in n - 1 downTo 0) {
                    engine.onPadPointerUp(k, xs[k] + dxDp * density, ys[k] + dyDp * density, t, System.nanoTime())
                }
            }

            swipeNFingers(3, 0f, -60f)
            Assert.assertEquals("3F Up -> Task View (Win+Tab)", listOf("COMBO:0x5B+0x9"), rec.events)
            swipeNFingers(3, 0f, 60f)
            Assert.assertEquals("3F Down -> Desktop (Win+D)", listOf("COMBO:0x5B+0x44"), rec.events)
            swipeNFingers(3, 60f, 0f)
            Assert.assertEquals("3F Right -> Alt+Tab", listOf("COMBO:0x12+0x9"), rec.events)
            swipeNFingers(3, -60f, 0f)
            Assert.assertEquals("3F Left -> Alt+Shift+Tab", listOf("COMBO:0x12+0x10+0x9"), rec.events)

            swipeNFingers(4, 60f, 0f)
            Assert.assertEquals("4F Right -> Ctrl+Win+Right", listOf("COMBO:0x11+0x5B+0x27"), rec.events)
            swipeNFingers(4, -60f, 0f)
            Assert.assertEquals("4F Left -> Ctrl+Win+Left", listOf("COMBO:0x11+0x5B+0x25"), rec.events)
            swipeNFingers(4, 0f, -60f)
            Assert.assertEquals("4F Up -> Task View (Win+Tab)", listOf("COMBO:0x5B+0x9"), rec.events)
            swipeNFingers(4, 0f, 60f)
            Assert.assertEquals("4F Down -> Desktop (Win+D)", listOf("COMBO:0x5B+0x44"), rec.events)

            engine.reset(false)
            settings.hapticsEnabled = true
          } catch (t: Throwable) {
              uiErr = t
          }
        }
        uiErr?.let { throw it }
    }

    fun testLiveEndToEndAllLoqGesturesOverUsbToCompanion() {
        val act = activity
        val app = act.application as DeckPadApp
        val root = act.findViewById<ViewGroup>(android.R.id.content)
        val padView = root.getChildAt(0) as DeckPadView

        try {
            // Ensure Pad Studio landscape mode so entire center region is trackpad surface
            instrumentation.runOnMainSync {
                app.settings.tapToClick = true
                app.settings.tapAndDrag = true
                app.settings.naturalScroll = true
                app.settings.swipeAction = SettingsStore.SwipeAction.APP_SWITCH
                app.settings.threeFingerTapAction = SettingsStore.ThreeFingerTapAction.SEARCH
                app.settings.fourFingerTapAction = SettingsStore.FourFingerTapAction.NOTIFICATIONS
                app.settings.selectUiMode(SettingsStore.UiMode.PAD)
                padView.onSettingsUpdated()
                app.switchToUsb()
            }

            // Wait up to 8s for USB Reverse connection to Companion server
            val deadline = SystemClock.uptimeMillis() + 8000L
            while (SystemClock.uptimeMillis() < deadline) {
                if (app.connectionManager.activeTransport?.state == TransportState.CONNECTED) break
                SystemClock.sleep(100L)
            }
            Assert.assertEquals(TransportState.CONNECTED, app.connectionManager.activeTransport?.state)

            val density = act.resources.displayMetrics.density
            val cx = padView.width * 0.5f
            val cy = padView.height * 0.52f

            fun sendSeq(ev: MotionEvent) {
                instrumentation.runOnMainSync {
                    padView.dispatchTouchEvent(ev)
                    ev.recycle()
                }
            }

            fun liveTapN(n: Int) {
                val downTime = SystemClock.uptimeMillis()
                val xs = FloatArray(n) { i -> cx + (i - (n - 1) * 0.5f) * 32f * density }
                val ys = FloatArray(n) { cy }
                val ids = IntArray(n) { it }
                for (k in 0 until n) {
                    val now = SystemClock.uptimeMillis()
                    val actType = if (k == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN
                    sendSeq(obtainMultiTouch(downTime, now, actType, xs.copyOf(k + 1), ys.copyOf(k + 1), ids.copyOf(k + 1), k))
                    SystemClock.sleep(14L)
                }
                SystemClock.sleep(32L)
                for (k in n - 1 downTo 0) {
                    val now = SystemClock.uptimeMillis()
                    val actType = if (k == 0) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP
                    sendSeq(obtainMultiTouch(downTime, now, actType, xs.copyOf(k + 1), ys.copyOf(k + 1), ids.copyOf(k + 1), k))
                    SystemClock.sleep(14L)
                }
                SystemClock.sleep(180L)
            }

            fun liveSwipeN(n: Int, dxDp: Float, dyDp: Float) {
                val downTime = SystemClock.uptimeMillis()
                val xs = FloatArray(n) { i -> cx + (i - (n - 1) * 0.5f) * 30f * density }
                val ys = FloatArray(n) { cy }
                val ids = IntArray(n) { it }
                for (k in 0 until n) {
                    val now = SystemClock.uptimeMillis()
                    val actType = if (k == 0) MotionEvent.ACTION_DOWN else MotionEvent.ACTION_POINTER_DOWN
                    sendSeq(obtainMultiTouch(downTime, now, actType, xs.copyOf(k + 1), ys.copyOf(k + 1), ids.copyOf(k + 1), k))
                    SystemClock.sleep(8L)
                }
                for (s in 1..4) {
                    SystemClock.sleep(16L)
                    val frac = s / 4f
                    val mxs = FloatArray(n) { i -> xs[i] + dxDp * frac * density }
                    val mys = FloatArray(n) { i -> ys[i] + dyDp * frac * density }
                    sendSeq(obtainMultiTouch(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, mxs, mys, ids))
                }
                SystemClock.sleep(16L)
                val exs = FloatArray(n) { i -> xs[i] + dxDp * density }
                val eys = FloatArray(n) { i -> ys[i] + dyDp * density }
                for (k in n - 1 downTo 0) {
                    val actType = if (k == 0) MotionEvent.ACTION_UP else MotionEvent.ACTION_POINTER_UP
                    sendSeq(obtainMultiTouch(downTime, SystemClock.uptimeMillis(), actType, exs.copyOf(k + 1), eys.copyOf(k + 1), ids.copyOf(k + 1), k))
                    SystemClock.sleep(8L)
                }
                SystemClock.sleep(220L)
            }

            // Execute complete LOQ 1:1 live sequence onto Tab S4 screen over USB
            liveTapN(1)                 // 1. 1F Tap -> BTN_LEFT
            liveTapN(2)                 // 2. 2F Tap -> BTN_RIGHT
            liveSwipeN(2, 0f, -45f)     // 3. 2F Scroll -> MOUSEEVENTF_WHEEL
            // 4. 2F Pinch Zoom out (multi-step spread)
            run {
                val downTime = SystemClock.uptimeMillis()
                val ids = intArrayOf(0, 1)
                sendSeq(obtainMultiTouch(downTime, downTime, MotionEvent.ACTION_DOWN, floatArrayOf(cx - 25f * density), floatArrayOf(cy), intArrayOf(0)))
                sendSeq(obtainMultiTouch(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_POINTER_DOWN, floatArrayOf(cx - 25f * density, cx + 25f * density), floatArrayOf(cy, cy), ids, 1))
                for (step in 1..4) {
                    SystemClock.sleep(16L)
                    val r = (25f + step * 13f) * density
                    sendSeq(obtainMultiTouch(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_MOVE, floatArrayOf(cx - r, cx + r), floatArrayOf(cy, cy), ids))
                }
                SystemClock.sleep(18L)
                val endR = 77f * density
                sendSeq(obtainMultiTouch(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_POINTER_UP, floatArrayOf(cx - endR, cx + endR), floatArrayOf(cy, cy), ids, 1))
                sendSeq(obtainMultiTouch(downTime, SystemClock.uptimeMillis(), MotionEvent.ACTION_UP, floatArrayOf(cx - endR), floatArrayOf(cy), intArrayOf(0)))
                SystemClock.sleep(200L)
            }
            liveTapN(3)                 // 5. 3F Tap -> Win+S
            liveSwipeN(3, 0f, -60f)     // 6. 3F Up -> Win+Tab
            liveSwipeN(3, 0f, 60f)      // 7. 3F Down -> Win+D
            liveSwipeN(3, 60f, 0f)      // 8. 3F Right -> Alt+Tab
            liveSwipeN(3, -60f, 0f)     // 9. 3F Left -> Alt+Shift+Tab
            liveTapN(4)                 // 10. 4F Tap -> Win+N
            liveSwipeN(4, 60f, 0f)      // 11. 4F Right -> Ctrl+Win+Right
            liveSwipeN(4, -60f, 0f)     // 12. 4F Left -> Ctrl+Win+Left
            liveSwipeN(4, 0f, -60f)     // 13. 4F Up -> Win+Tab
            liveSwipeN(4, 0f, 60f)      // 14. 4F Down -> Win+D
        } finally {
            instrumentation.runOnMainSync {
                app.settings.selectUiMode(SettingsStore.UiMode.BOTH)
                app.settings.hapticsEnabled = true
                padView.onSettingsUpdated()
                app.switchToAuto()
            }
            SystemClock.sleep(300L)
        }
    }
}

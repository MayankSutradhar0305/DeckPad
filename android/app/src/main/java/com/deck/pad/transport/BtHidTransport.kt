package com.deck.pad.transport

import android.annotation.SuppressLint
import android.annotation.TargetApi
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHidDevice
import android.bluetooth.BluetoothHidDeviceAppSdpSettings
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.os.Build
import com.deck.pad.ui.WinKeyCodes
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Companionless Bluetooth HID Composite Mouse + Keyboard + Consumer Control (Android 9+ / API 28+).
 */
@TargetApi(Build.VERSION_CODES.P)
class BtHidTransport(
    private val context: Context,
    private val targetDevice: BluetoothDevice?,
    private val autoPickBondedComputer: Boolean = true,
    private val preferredAddress: String = "",
    private val onHostConnected: ((BluetoothDevice) -> Unit)? = null
) : Transport {

    override val name: String = "BT HID"

    @Volatile
    override var state: TransportState = TransportState.DISCONNECTED
        private set

    @Volatile
    override var statusDetail: String = "BT HID idle"
        private set

    override val latency: LatencyTracker = LatencyTracker()

    private val running = AtomicBoolean(false)
    private val queue = FrameSendQueue(capacity = 128, maxFrameSize = 64)
    private val callbackExecutor: Executor = Executors.newSingleThreadExecutor()

    @Volatile
    private var listener: TransportListener? = null

    @Volatile
    private var hidProxy: BluetoothHidDevice? = null

    @Volatile
    private var connectedHost: BluetoothDevice? = null

    @Volatile
    private var appRegistered = false

    private var workerThread: Thread? = null

    @Volatile
    private var lastAttemptedHost: BluetoothDevice? = null

    private val retryScheduler = Executors.newSingleThreadScheduledExecutor()

    @Volatile
    private var retryFuture: java.util.concurrent.ScheduledFuture<*>? = null

    // Live HID report state
    private var btnMask = 0
    private var modMask = 0
    private val heldKeys = IntArray(6)
    private var scrollRemX = 0
    private var scrollRemY = 0
    private var zoomCtrlHeld = false

    private val mouseReport = ByteArray(5)
    private val kbdReport = ByteArray(8)
    private val consumerReport = ByteArray(2)

    private val sdpSettings = BluetoothHidDeviceAppSdpSettings(
        "DeckPad",
        "Touchpad & Keyboard",
        "DeckPad",
        BluetoothHidDevice.SUBCLASS1_COMBO,
        HID_DESCRIPTOR
    )

    private val hidCallback = object : BluetoothHidDevice.Callback() {
        @SuppressLint("MissingPermission")
        override fun onAppStatusChanged(pluggedDevice: BluetoothDevice?, registered: Boolean) {
            appRegistered = registered
            if (!registered) {
                connectedHost = null
                notifyState(TransportState.DISCONNECTED, "BT HID unregistered")
                return
            }
            val host = resolveTargetHost(pluggedDevice)
            val proxy = hidProxy
            if (host != null && proxy != null && BtHelper.hasConnectPermission(context)) {
                lastAttemptedHost = host
                notifyState(TransportState.CONNECTING, "BT HID connecting ${BtHelper.deviceName(context, host)}...")
                proxy.connect(host)
                scheduleAutoRetry()
            } else {
                notifyState(TransportState.LISTENING, "BT HID ready · Pair/connect from PC or USB")
            }
        }

        @SuppressLint("MissingPermission")
        override fun onConnectionStateChanged(device: BluetoothDevice?, connState: Int) {
            when (connState) {
                BluetoothProfile.STATE_CONNECTED -> {
                    connectedHost = device
                    cancelAutoRetry()
                    clearHidState()
                    if (device != null) {
                        onHostConnected?.invoke(device)
                    }
                    val label = if (device != null) BtHelper.deviceName(context, device) else "Host"
                    notifyState(TransportState.CONNECTED, "BT HID · $label")
                }
                BluetoothProfile.STATE_CONNECTING -> {
                    notifyState(TransportState.CONNECTING, "BT HID connecting...")
                }
                BluetoothProfile.STATE_DISCONNECTED -> {
                    clearHidState()
                    connectedHost = null
                    if (running.get()) {
                        notifyState(TransportState.LISTENING, "BT HID ready · Waiting for PC")
                        scheduleAutoRetry()
                    } else {
                        notifyState(TransportState.DISCONNECTED, "BT HID disconnected")
                    }
                }
            }
        }
    }

    private val profileListener = object : BluetoothProfile.ServiceListener {
        @SuppressLint("MissingPermission")
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            if (profile != BluetoothProfile.HID_DEVICE || !running.get()) return
            val hid = proxy as? BluetoothHidDevice ?: return
            hidProxy = hid
            if (!BtHelper.hasConnectPermission(context)) {
                notifyState(TransportState.DISCONNECTED, "BT permission required")
                return
            }
            notifyState(TransportState.CONNECTING, "BT HID registering...")
            hid.registerApp(sdpSettings, null, null, callbackExecutor, hidCallback)
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.HID_DEVICE) {
                hidProxy = null
                connectedHost = null
                appRegistered = false
                notifyState(TransportState.DISCONNECTED, "BT HID service lost")
            }
        }
    }

    @SuppressLint("MissingPermission")
    override fun start(listener: TransportListener) {
        this.listener = listener
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) {
            notifyState(TransportState.DISCONNECTED, "BT HID requires Android 9+")
            return
        }
        if (!BtHelper.hasConnectPermission(context)) {
            notifyState(TransportState.DISCONNECTED, "Grant Bluetooth permission")
            return
        }
        val adapter = BtHelper.getAdapter(context)
        if (adapter == null || !adapter.isEnabled) {
            notifyState(TransportState.DISCONNECTED, "Enable Bluetooth")
            return
        }
        if (running.compareAndSet(false, true)) {
            queue.open()
            clearHidState()
            workerThread = Thread(::txLoop, "DeckPad-BT-HID-Tx").apply { start() }
            notifyState(TransportState.CONNECTING, "BT HID initializing...")
            val ok = adapter.getProfileProxy(context, profileListener, BluetoothProfile.HID_DEVICE)
            if (!ok) {
                notifyState(TransportState.DISCONNECTED, "BT HID profile unavailable")
            }
        } else {
            notifyState(state, statusDetail)
        }
    }

    @SuppressLint("MissingPermission")
    override fun stop() {
        running.set(false)
        cancelAutoRetry()
        sendZeroReportsNow()
        queue.close()
        workerThread?.interrupt()
        workerThread = null
        val proxy = hidProxy
        hidProxy = null
        if (proxy != null && BtHelper.hasConnectPermission(context)) {
            try {
                connectedHost?.let { proxy.disconnect(it) }
                if (appRegistered) proxy.unregisterApp()
                BtHelper.getAdapter(context)?.closeProfileProxy(BluetoothProfile.HID_DEVICE, proxy)
            } catch (_: Exception) {
            }
        }
        connectedHost = null
        appRegistered = false
        clearHidState()
        notifyState(TransportState.DISCONNECTED, "BT HID stopped")
    }

    @SuppressLint("MissingPermission")
    override fun reconnect() {
        val proxy = hidProxy
        val host = resolveTargetHost(connectedHost ?: lastAttemptedHost)
        if (proxy != null && host != null && BtHelper.hasConnectPermission(context)) {
            notifyState(TransportState.CONNECTING, "BT HID connecting ${BtHelper.deviceName(context, host)}...")
            try {
                proxy.disconnect(host)
                proxy.connect(host)
            } catch (_: Exception) {
            }
        } else if (appRegistered) {
            notifyState(TransportState.LISTENING, "BT HID ready · Pair/connect from PC or USB")
        }
    }

    @SuppressLint("MissingPermission")
    private fun resolveTargetHost(fallbackDevice: BluetoothDevice?): BluetoothDevice? {
        if (targetDevice != null) return targetDevice
        if (fallbackDevice != null && BtHelper.bondedDevices(context).any { it.address == fallbackDevice.address }) {
            return fallbackDevice
        }
        if (!autoPickBondedComputer) return null
        val computers = BtHelper.bondedComputerDevices(context)
        if (preferredAddress.isNotEmpty()) {
            BtHelper.bondedDevices(context).firstOrNull { it.address == preferredAddress }?.let { return it }
        }
        return computers.firstOrNull()
    }

    @SuppressLint("MissingPermission")
    private fun scheduleAutoRetry() {
        cancelAutoRetry()
        if (!running.get() || !appRegistered || connectedHost != null) return
        val host = resolveTargetHost(lastAttemptedHost) ?: return
        retryFuture = retryScheduler.scheduleWithFixedDelay({
            try {
                if (!running.get() || !appRegistered || connectedHost != null) {
                    cancelAutoRetry()
                    return@scheduleWithFixedDelay
                }
                val proxy = hidProxy ?: return@scheduleWithFixedDelay
                if (BtHelper.hasConnectPermission(context)) {
                    proxy.connect(host)
                }
            } catch (_: SecurityException) {
            } catch (_: Exception) {
            }
        }, 3500L, 4500L, java.util.concurrent.TimeUnit.MILLISECONDS)
    }

    private fun cancelAutoRetry() {
        retryFuture?.cancel(false)
        retryFuture = null
    }

    private fun txLoop() {
        val buf = ByteArray(72)
        val meta = LongArray(2)
        while (running.get()) {
            val len = queue.takeFrame(buf, 500L, meta)
            if (len < 0) break
            if (len == 0) continue
            val proxy = hidProxy ?: continue
            val host = connectedHost ?: continue
            if (!BtHelper.hasConnectPermission(context)) continue
            dispatchFrameToHid(proxy, host, buf, 2, len)
        }
    }

    @SuppressLint("MissingPermission")
    private fun dispatchFrameToHid(
        proxy: BluetoothHidDevice,
        host: BluetoothDevice,
        buf: ByteArray,
        off: Int,
        len: Int
    ) {
        when (buf[off]) {
            Protocol.OP_MOVE -> if (len >= 9) {
                var dx = Protocol.getU16(buf, off + 5).toShort().toInt()
                var dy = Protocol.getU16(buf, off + 7).toShort().toInt()
                while (dx != 0 || dy != 0) {
                    val sx = dx.coerceIn(-127, 127)
                    val sy = dy.coerceIn(-127, 127)
                    dx -= sx
                    dy -= sy
                    sendMouseReport(proxy, host, sx, sy, 0, 0)
                }
            }
            Protocol.OP_SCROLL -> if (len >= 9) {
                val sxUnits = Protocol.getU16(buf, off + 5).toShort().toInt()
                val syUnits = Protocol.getU16(buf, off + 7).toShort().toInt()
                scrollRemX += sxUnits
                scrollRemY += syUnits
                // Convert Windows 120-unit notches to HID wheel clicks (use 40-unit granularity for responsiveness)
                val wx = (scrollRemX / 60).coerceIn(-127, 127)
                val wy = (scrollRemY / 60).coerceIn(-127, 127)
                scrollRemX -= wx * 60
                scrollRemY -= wy * 60
                if (wx != 0 || wy != 0) {
                    sendMouseReport(proxy, host, 0, 0, wy, wx)
                }
            }
            Protocol.OP_ZOOM -> if (len >= 4) {
                val phase = buf[off + 1].toInt() and 0xFF
                val delta = Protocol.getU16(buf, off + 2).toShort().toInt()
                if (phase == Protocol.ZOOM_START || phase == Protocol.ZOOM_DELTA) {
                    if (!zoomCtrlHeld) {
                        zoomCtrlHeld = true
                        modMask = modMask or 0x01
                        sendKeyboardReport(proxy, host)
                    }
                    if (phase == Protocol.ZOOM_DELTA && delta != 0) {
                        val step = (delta / 4).let { if (it == 0) if (delta > 0) 1 else -1 else it }
                        sendMouseReport(proxy, host, 0, 0, step.coerceIn(-127, 127), 0)
                    }
                } else if (phase == Protocol.ZOOM_END && zoomCtrlHeld) {
                    zoomCtrlHeld = false
                    modMask = modMask and 0x01.inv()
                    sendKeyboardReport(proxy, host)
                }
            }
            Protocol.OP_BUTTON -> if (len >= 3) {
                val btn = buf[off + 1].toInt() and 0xFF
                val down = buf[off + 2].toInt() != 0
                val bit = when (btn) {
                    Protocol.BTN_LEFT -> 0x01
                    Protocol.BTN_RIGHT -> 0x02
                    Protocol.BTN_MIDDLE -> 0x04
                    Protocol.BTN_X1 -> 0x08
                    Protocol.BTN_X2 -> 0x10
                    else -> 0
                }
                if (bit != 0) {
                    btnMask = if (down) btnMask or bit else btnMask and bit.inv()
                    sendMouseReport(proxy, host, 0, 0, 0, 0)
                }
            }
            Protocol.OP_KEY -> if (len >= 6) {
                val vk = Protocol.getU16(buf, off + 1)
                val down = (buf[off + 5].toInt() and Protocol.KEY_FLAG_DOWN) != 0
                handleHidKey(proxy, host, vk, down)
            }
            Protocol.OP_COMBO -> if (len >= 2) {
                val count = buf[off + 1].toInt() and 0xFF
                val prevMod = modMask
                val prevKeys = heldKeys.copyOf()
                var pos = off + 2
                for (i in 0 until count) {
                    if (pos + 5 > off + len) break
                    val vk = Protocol.getU16(buf, pos)
                    applyVkToState(vk, true)
                    pos += 5
                }
                sendKeyboardReport(proxy, host)
                modMask = prevMod
                System.arraycopy(prevKeys, 0, heldKeys, 0, 6)
                sendKeyboardReport(proxy, host)
            }
            Protocol.OP_RELEASE_ALL -> {
                sendZeroReportsNow()
            }
        }
    }

    private fun handleHidKey(proxy: BluetoothHidDevice, host: BluetoothDevice, vk: Int, down: Boolean) {
        val consumer = consumerUsageForVk(vk)
        if (consumer != 0) {
            sendConsumerReport(proxy, host, if (down) consumer else 0)
            return
        }
        applyVkToState(vk, down)
        sendKeyboardReport(proxy, host)
    }

    private fun applyVkToState(vk: Int, down: Boolean) {
        val hid = WinKeyCodes.hidForVk(vk)
        if (hid == 0) return
        if (hid in 0xE0..0xE7) {
            val bit = 1 shl (hid - 0xE0)
            modMask = if (down) modMask or bit else modMask and bit.inv()
            return
        }
        if (down) {
            for (k in heldKeys) if (k == hid) return
            for (i in heldKeys.indices) {
                if (heldKeys[i] == 0) {
                    heldKeys[i] = hid
                    return
                }
            }
        } else {
            for (i in heldKeys.indices) {
                if (heldKeys[i] == hid) heldKeys[i] = 0
            }
        }
    }

    private fun consumerUsageForVk(vk: Int): Int = when (vk) {
        0xAD -> 0x00E2 // Mute
        0xAE -> 0x00EA // Vol-
        0xAF -> 0x00E9 // Vol+
        0xB0 -> 0x00B5 // Next
        0xB1 -> 0x00B6 // Prev
        0xB3 -> 0x00CD // Play/Pause
        else -> 0
    }

    @SuppressLint("MissingPermission")
    private fun sendMouseReport(
        proxy: BluetoothHidDevice,
        host: BluetoothDevice,
        dx: Int,
        dy: Int,
        wheel: Int,
        pan: Int
    ) {
        mouseReport[0] = btnMask.toByte()
        mouseReport[1] = dx.toByte()
        mouseReport[2] = dy.toByte()
        mouseReport[3] = wheel.toByte()
        mouseReport[4] = pan.toByte()
        proxy.sendReport(host, REPORT_ID_MOUSE, mouseReport)
    }

    @SuppressLint("MissingPermission")
    private fun sendKeyboardReport(proxy: BluetoothHidDevice, host: BluetoothDevice) {
        kbdReport[0] = modMask.toByte()
        kbdReport[1] = 0
        for (i in 0 until 6) kbdReport[2 + i] = heldKeys[i].toByte()
        proxy.sendReport(host, REPORT_ID_KEYBOARD, kbdReport)
    }

    @SuppressLint("MissingPermission")
    private fun sendConsumerReport(proxy: BluetoothHidDevice, host: BluetoothDevice, usage: Int) {
        consumerReport[0] = (usage and 0xFF).toByte()
        consumerReport[1] = ((usage ushr 8) and 0xFF).toByte()
        proxy.sendReport(host, REPORT_ID_CONSUMER, consumerReport)
    }

    @SuppressLint("MissingPermission")
    private fun sendZeroReportsNow() {
        val proxy = hidProxy ?: return
        val host = connectedHost ?: return
        if (!BtHelper.hasConnectPermission(context)) return
        clearHidState()
        try {
            sendMouseReport(proxy, host, 0, 0, 0, 0)
            sendKeyboardReport(proxy, host)
            sendConsumerReport(proxy, host, 0)
        } catch (_: Exception) {
        }
    }

    private fun clearHidState() {
        btnMask = 0
        modMask = 0
        heldKeys.fill(0)
        scrollRemX = 0
        scrollRemY = 0
        zoomCtrlHeld = false
    }

    override fun sendMove(dx: Int, dy: Int, touchEntryNs: Long, eventTimeMs: Long) {
        if (state != TransportState.CONNECTED) return
        queue.enqueueMove(0, dx, dy, touchEntryNs, 0)
    }

    override fun sendScroll(sx: Int, sy: Int, touchEntryNs: Long, eventTimeMs: Long) {
        if (state != TransportState.CONNECTED) return
        queue.enqueueScroll(0, sx, sy, touchEntryNs, 0)
    }

    override fun sendZoom(phase: Int, delta: Int) {
        if (state != TransportState.CONNECTED) return
        queue.enqueueZoom(phase, delta)
    }

    override fun sendButton(btn: Int, down: Boolean, touchEntryNs: Long, eventTimeMs: Long) {
        if (state != TransportState.CONNECTED) return
        queue.enqueueButton(btn, down, touchEntryNs, 0)
    }

    override fun sendKey(
        vk: Int,
        scan: Int,
        down: Boolean,
        extended: Boolean,
        touchEntryNs: Long,
        eventTimeMs: Long
    ) {
        if (state != TransportState.CONNECTED) return
        queue.enqueueKey(vk, scan, down, extended, touchEntryNs, 0)
    }

    override fun sendCombo(vks: IntArray, scans: IntArray, extendeds: BooleanArray, count: Int) {
        if (state != TransportState.CONNECTED) return
        queue.enqueueCombo(vks, scans, extendeds, count)
    }

    override fun sendReleaseAll() {
        if (state != TransportState.CONNECTED) return
        queue.enqueueReleaseAll()
    }

    private fun notifyState(newState: TransportState, detail: String) {
        state = newState
        statusDetail = detail
        listener?.onStateChanged(newState, detail)
    }

    companion object {
        private const val REPORT_ID_MOUSE = 1
        private const val REPORT_ID_KEYBOARD = 2
        private const val REPORT_ID_CONSUMER = 3

        private val HID_DESCRIPTOR = byteArrayOf(
            // Mouse (Report ID 1)
            0x05, 0x01, 0x09, 0x02, 0xA1.toByte(), 0x01,
            0x85.toByte(), 0x01, 0x09, 0x01, 0xA1.toByte(), 0x00,
            0x05, 0x09, 0x19, 0x01, 0x29, 0x05, 0x15, 0x00, 0x25, 0x01,
            0x95.toByte(), 0x05, 0x75, 0x01, 0x81.toByte(), 0x02,
            0x95.toByte(), 0x01, 0x75, 0x03, 0x81.toByte(), 0x03,
            0x05, 0x01, 0x09, 0x30, 0x09, 0x31, 0x09, 0x38,
            0x15, 0x81.toByte(), 0x25, 0x7F, 0x75, 0x08, 0x95.toByte(), 0x03, 0x81.toByte(), 0x06,
            0x05, 0x0C, 0x0A, 0x38, 0x02, 0x15, 0x81.toByte(), 0x25, 0x7F,
            0x75, 0x08, 0x95.toByte(), 0x01, 0x81.toByte(), 0x06,
            0xC0.toByte(), 0xC0.toByte(),

            // Keyboard (Report ID 2)
            0x05, 0x01, 0x09, 0x06, 0xA1.toByte(), 0x01,
            0x85.toByte(), 0x02,
            0x05, 0x07, 0x19, 0xE0.toByte(), 0x29, 0xE7.toByte(),
            0x15, 0x00, 0x25, 0x01, 0x75, 0x01, 0x95.toByte(), 0x08, 0x81.toByte(), 0x02,
            0x95.toByte(), 0x01, 0x75, 0x08, 0x81.toByte(), 0x03,
            0x95.toByte(), 0x06, 0x75, 0x08, 0x15, 0x00, 0x26, 0xE7.toByte(), 0x00,
            0x05, 0x07, 0x19, 0x00, 0x29, 0xE7.toByte(), 0x81.toByte(), 0x00,
            0xC0.toByte(),

            // Consumer Control Media (Report ID 3)
            0x05, 0x0C, 0x09, 0x01, 0xA1.toByte(), 0x01,
            0x85.toByte(), 0x03,
            0x19, 0x00, 0x2A, 0xFF.toByte(), 0x03,
            0x15, 0x00, 0x26, 0xFF.toByte(), 0x03,
            0x95.toByte(), 0x01, 0x75, 0x10, 0x81.toByte(), 0x00,
            0xC0.toByte()
        )
    }
}

package com.deck.pad

import android.app.Application
import android.bluetooth.BluetoothDevice
import android.os.Build
import com.deck.pad.model.PairedPc
import com.deck.pad.model.PairedPcStore
import com.deck.pad.model.ProfileStore
import com.deck.pad.model.SettingsStore
import com.deck.pad.transport.AutoTransport
import com.deck.pad.transport.BtHelper
import com.deck.pad.transport.BtHidTransport
import com.deck.pad.transport.BtSppTransport
import com.deck.pad.transport.ConnectionManager
import com.deck.pad.transport.UsbTransport
import com.deck.pad.transport.WifiTransport

/**
 * Application scope keeps settings, paired credentials, and active connections alive across rotation.
 */
class DeckPadApp : Application() {
    lateinit var settings: SettingsStore
        private set
    lateinit var profileStore: ProfileStore
        private set
    lateinit var pcStore: PairedPcStore
        private set
    lateinit var connectionManager: ConnectionManager
        private set

    override fun onCreate() {
        super.onCreate()
        settings = SettingsStore(this)
        profileStore = ProfileStore(this)
        pcStore = PairedPcStore(this)
        connectionManager = ConnectionManager()

        val activePc = pcStore.getActivePc()
        when (settings.preferredTransport) {
            "usb" -> switchToUsb()
            "wifi" -> if (activePc != null) switchToWifi(activePc) else switchToAuto()
            "bt_hid" -> {
                val dev = findSavedBtDevice()
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P && BtHelper.hasConnectPermission(this)) {
                    switchToBtHid(dev)
                } else {
                    switchToAuto()
                }
            }
            "bt_spp" -> {
                val dev = findSavedBtDevice()
                if (dev != null && BtHelper.hasConnectPermission(this)) {
                    switchToBtSpp(dev)
                } else {
                    switchToAuto()
                }
            }
            else -> switchToAuto()
        }
    }

    private fun findSavedBtDevice(): BluetoothDevice? {
        val addr = settings.preferredBtAddress
        if (addr.isNotEmpty()) {
            return BtHelper.bondedDevices(this).firstOrNull { it.address == addr }
        }
        return BtHelper.bondedComputerDevices(this).firstOrNull()
    }

    fun switchToAuto() {
        settings.preferredTransport = "auto"
        val auto = AutoTransport(this, settings, pcStore, connectionManager.deviceDisplayName())
        connectionManager.switchTransport(auto)
    }

    fun refreshAutoIfActive() {
        val cur = connectionManager.activeTransport
        if (cur is AutoTransport) {
            cur.refreshWirelessIfNeeded()
        }
    }

    fun switchToUsb() {
        settings.preferredTransport = "usb"
        val usb = UsbTransport(settings, connectionManager.deviceDisplayName())
        connectionManager.switchTransport(usb)
    }

    fun switchToWifi(pc: PairedPc) {
        settings.preferredTransport = "wifi"
        pcStore.activeServerId = pc.serverId
        val wifi = WifiTransport(this, pcStore, pc, connectionManager.deviceDisplayName())
        connectionManager.switchTransport(wifi)
    }

    fun switchToBtHid(device: BluetoothDevice?) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        settings.preferredTransport = "bt_hid"
        if (device != null) settings.preferredBtAddress = device.address
        val hid = BtHidTransport(
            context = this,
            targetDevice = device,
            autoPickBondedComputer = true,
            preferredAddress = settings.preferredBtAddress,
            onHostConnected = { dev -> settings.preferredBtAddress = dev.address }
        )
        connectionManager.switchTransport(hid)
    }

    fun switchToBtSpp(device: BluetoothDevice) {
        settings.preferredTransport = "bt_spp"
        settings.preferredBtAddress = device.address
        connectionManager.switchTransport(
            BtSppTransport(this, device, connectionManager.deviceDisplayName())
        )
    }

    /**
     * Auto-selects Bluetooth HID on Android 9+ or RFCOMM/SPP fallback on Android 4.4-8.x.
     */
    fun switchToBluetoothAuto(device: BluetoothDevice) {
        if (BtHelper.supportsHid()) {
            switchToBtHid(device)
        } else {
            switchToBtSpp(device)
        }
    }
}

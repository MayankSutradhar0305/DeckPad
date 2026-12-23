package com.deck.pad.transport

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings

object BtHelper {
    fun getAdapter(context: Context): BluetoothAdapter? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.JELLY_BEAN_MR2) {
                (context.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
            } else {
                @Suppress("DEPRECATION")
                BluetoothAdapter.getDefaultAdapter()
            }
        } catch (_: Exception) {
            null
        }
    }

    fun hasConnectPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return true
        return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
    }

    fun requiredPermissions(): Array<String> {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_CONNECT,
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_ADVERTISE
            )
        } else {
            emptyArray()
        }
    }

    fun supportsHid(): Boolean = Build.VERSION.SDK_INT >= Build.VERSION_CODES.P

    @SuppressLint("MissingPermission")
    fun bondedDevices(context: Context): List<BluetoothDevice> {
        if (!hasConnectPermission(context)) return emptyList()
        val adapter = getAdapter(context) ?: return emptyList()
        if (!adapter.isEnabled) return emptyList()
        return adapter.bondedDevices?.toList() ?: emptyList()
    }

    /**
     * Returns bonded host computers (preferring Major.COMPUTER; excludes phones/audio headsets).
     */
    @SuppressLint("MissingPermission")
    fun bondedComputerDevices(context: Context): List<BluetoothDevice> {
        val bonded = bondedDevices(context)
        val computers = bonded.filter { dev ->
            try {
                dev.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.COMPUTER
            } catch (_: Exception) {
                false
            }
        }
        if (computers.isNotEmpty()) return computers
        return bonded.filter { dev ->
            try {
                dev.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.UNCATEGORIZED
            } catch (_: Exception) {
                false
            }
        }
    }

    @SuppressLint("MissingPermission")
    fun deviceName(context: Context, dev: BluetoothDevice): String {
        if (!hasConnectPermission(context)) return dev.address
        return dev.name ?: dev.address
    }

    @SuppressLint("MissingPermission")
    fun requestDiscoverable(activity: Activity, seconds: Int = 180) {
        if (!hasConnectPermission(activity)) return
        val intent = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).apply {
            putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, seconds)
        }
        try {
            activity.startActivity(intent)
        } catch (_: Exception) {
        }
    }

    @SuppressLint("MissingPermission")
    fun promptEnableBluetooth(activity: Activity) {
        if (!hasConnectPermission(activity)) return
        try {
            activity.startActivity(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
        } catch (_: Exception) {
            openBluetoothSettings(activity)
        }
    }

    fun openBluetoothSettings(activity: Activity) {
        try {
            activity.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
        } catch (_: Exception) {
        }
    }
}

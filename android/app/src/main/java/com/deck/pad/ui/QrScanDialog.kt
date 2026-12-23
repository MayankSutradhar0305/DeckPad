package com.deck.pad.ui

import android.app.Activity
import android.app.AlertDialog
import android.graphics.Color
import android.hardware.Camera
import android.view.Gravity
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import android.widget.LinearLayout
import android.widget.TextView
import com.google.zxing.BarcodeFormat
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.MultiFormatReader
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.common.HybridBinarizer

/**
 * Lightweight API 19+ QR scanner using SurfaceView + Camera1 + ZXing-core.
 * Only opened on explicit user request.
 */
@Suppress("DEPRECATION")
object QrScanDialog {
    fun show(activity: Activity, onScanned: (String) -> Unit) {
        val density = activity.resources.displayMetrics.density
        var camera: Camera? = null
        var handled = false
        var dialog: AlertDialog? = null

        val reader = MultiFormatReader().apply {
            setHints(mapOf(DecodeHintType.POSSIBLE_FORMATS to listOf(BarcodeFormat.QR_CODE)))
        }

        val root = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(Color.BLACK)
            gravity = Gravity.CENTER_HORIZONTAL
            val pad = (12 * density).toInt()
            setPadding(pad, pad, pad, pad)
        }

        val hint = TextView(activity).apply {
            text = "Point camera at DeckPad Companion QR code"
            setTextColor(Color.WHITE)
            textSize = 13f
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (10 * density).toInt())
        }
        root.addView(hint)

        val preview = SurfaceView(activity).apply {
            layoutParams = LinearLayout.LayoutParams(
                (280 * density).toInt(),
                (280 * density).toInt()
            )
        }
        root.addView(preview)

        fun stopCamera() {
            val c = camera
            camera = null
            try {
                c?.setPreviewCallback(null)
                c?.stopPreview()
                c?.release()
            } catch (_: Exception) {
            }
        }

        preview.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                try {
                    val c = Camera.open()
                    camera = c
                    val params = c.parameters
                    val focusModes = params.supportedFocusModes
                    if (focusModes != null) {
                        if (focusModes.contains(Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE)) {
                            params.focusMode = Camera.Parameters.FOCUS_MODE_CONTINUOUS_PICTURE
                        } else if (focusModes.contains(Camera.Parameters.FOCUS_MODE_AUTO)) {
                            params.focusMode = Camera.Parameters.FOCUS_MODE_AUTO
                        }
                    }
                    c.parameters = params
                    setCameraDisplayOrientation(activity, 0, c)
                    c.setPreviewDisplay(holder)
                    c.setPreviewCallback { data, cam ->
                        if (handled || data == null) return@setPreviewCallback
                        val size = try {
                            cam.parameters.previewSize
                        } catch (_: Exception) {
                            return@setPreviewCallback
                        }
                        val src = PlanarYUVLuminanceSource(
                            data, size.width, size.height, 0, 0, size.width, size.height, false
                        )
                        val bmp = BinaryBitmap(HybridBinarizer(src))
                        try {
                            val result = reader.decodeWithState(bmp)
                            if (result != null && result.text.isNotEmpty()) {
                                handled = true
                                val txt = result.text
                                activity.runOnUiThread {
                                    stopCamera()
                                    dialog?.dismiss()
                                    onScanned(txt)
                                }
                            }
                        } catch (_: Exception) {
                        } finally {
                            reader.reset()
                        }
                    }
                    c.startPreview()
                } catch (e: Exception) {
                    hint.text = "Camera unavailable: ${e.message}"
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {}

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                stopCamera()
            }
        })

        dialog = AlertDialog.Builder(activity, AlertDialog.THEME_DEVICE_DEFAULT_DARK)
            .setTitle("Scan Pairing QR")
            .setView(root)
            .setNegativeButton("Cancel") { _, _ -> stopCamera() }
            .setOnDismissListener { stopCamera() }
            .create()
        dialog.show()
    }

    private fun setCameraDisplayOrientation(activity: Activity, cameraId: Int, camera: Camera) {
        val info = Camera.CameraInfo()
        Camera.getCameraInfo(cameraId, info)
        val rotation = activity.windowManager.defaultDisplay.rotation
        val degrees = when (rotation) {
            Surface.ROTATION_90 -> 90
            Surface.ROTATION_180 -> 180
            Surface.ROTATION_270 -> 270
            else -> 0
        }
        val result = if (info.facing == Camera.CameraInfo.CAMERA_FACING_FRONT) {
            (360 - (info.orientation + degrees) % 360) % 360
        } else {
            (info.orientation - degrees + 360) % 360
        }
        camera.setDisplayOrientation(result)
    }
}

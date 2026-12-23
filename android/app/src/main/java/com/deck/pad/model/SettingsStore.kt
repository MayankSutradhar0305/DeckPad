package com.deck.pad.model

import android.content.Context
import android.content.SharedPreferences

/**
 * Persistent touchpad, transport, and display settings backed by SharedPreferences.
 */
class SettingsStore(context: Context) {
    private val prefs: SharedPreferences =
        context.getSharedPreferences("deckpad_settings", Context.MODE_PRIVATE)

    enum class AccelCurve(val id: Int, val label: String) {
        LINEAR(0, "Linear"),
        SMOOTH(1, "Smooth"),
        DYNAMIC(2, "Dynamic");

        companion object {
            fun fromId(id: Int): AccelCurve = entries.firstOrNull { it.id == id } ?: SMOOTH
        }
    }

    enum class UsbMode(val id: Int, val label: String) {
        AUTO(0, "Auto (5.0+ Reverse / 4.4 Forward)"),
        ADB_REVERSE(1, "ADB Reverse (Client)"),
        ADB_FORWARD(2, "ADB Forward (Listen 127.0.0.1)");

        companion object {
            fun fromId(id: Int): UsbMode = entries.firstOrNull { it.id == id } ?: AUTO
        }
    }

    enum class SwipeAction(val id: Int, val label: String) {
        APP_SWITCH(0, "Switch App (Alt+Tab)"),
        VIRTUAL_DESKTOP(1, "Virtual Desktop (Ctrl+Win+LR)");

        companion object {
            fun fromId(id: Int): SwipeAction = entries.firstOrNull { it.id == id } ?: APP_SWITCH
        }
    }

    enum class ThreeFingerTapAction(val id: Int, val label: String) {
        SEARCH(0, "Windows Search (Win+S · LOQ Default)"),
        MIDDLE_CLICK(1, "Middle Click");

        companion object {
            fun fromId(id: Int): ThreeFingerTapAction = entries.firstOrNull { it.id == id } ?: SEARCH
        }
    }

    enum class FourFingerTapAction(val id: Int, val label: String) {
        NOTIFICATIONS(0, "Notification Center (Win+N · LOQ Default)"),
        QUICK_SETTINGS(1, "Quick Settings (Win+A)"),
        MIDDLE_CLICK(2, "Middle Click");

        companion object {
            fun fromId(id: Int): FourFingerTapAction = entries.firstOrNull { it.id == id } ?: NOTIFICATIONS
        }
    }

    enum class UiMode(val id: Int, val tag: String, val label: String) {
        PAD(0, "PAD", "Trackpad Only"),
        KEYS(1, "KEYS", "Keyboard Only"),
        BOTH(2, "BOTH", "Keyboard + Trackpad");

        companion object {
            fun fromId(id: Int): UiMode = entries.firstOrNull { it.id == id } ?: BOTH
        }
    }

    enum class LayoutMode(val id: Int, val label: String) {
        AUTO(0, "Auto (Trackpad Studio)"),
        TABLET_PAD_STUDIO(8, "Trackpad Studio"),
        TABLET_COCKPIT(1, "Tablet Cockpit"),
        TABLET_SPLIT_THUMB(2, "Split Thumb"),
        TABLET_PORTRAIT(7, "Tablet Portrait"),
        TABLET_PAD(3, "Tablet Pad"),
        PHONE_PORTRAIT(4, "Phone Split"),
        PHONE_LANDSCAPE_KEYS(5, "Full Keyboard"),
        PAD_ONLY(6, "Full-Screen Pad"),
        TABLET_KEYS(9, "Tablet Full Keyboard");

        companion object {
            fun fromId(id: Int): LayoutMode = entries.firstOrNull { it.id == id } ?: AUTO
        }
    }

    var sensitivity: Float = prefs.getFloat("sensitivity", 1.35f)
        set(value) {
            field = value.coerceIn(0.3f, 4.0f)
            prefs.edit().putFloat("sensitivity", field).apply()
        }

    var accelCurve: AccelCurve = AccelCurve.fromId(prefs.getInt("accel_curve", AccelCurve.SMOOTH.id))
        set(value) {
            field = value
            prefs.edit().putInt("accel_curve", value.id).apply()
        }

    var scrollSpeed: Float = prefs.getFloat("scroll_speed", 1.0f)
        set(value) {
            field = value.coerceIn(0.3f, 3.0f)
            prefs.edit().putFloat("scroll_speed", field).apply()
        }

    var naturalScroll: Boolean = prefs.getBoolean("natural_scroll", true)
        set(value) {
            field = value
            prefs.edit().putBoolean("natural_scroll", value).apply()
        }

    var scrollMomentum: Boolean = prefs.getBoolean("scroll_momentum", true)
        set(value) {
            field = value
            prefs.edit().putBoolean("scroll_momentum", value).apply()
        }

    var tapToClick: Boolean = prefs.getBoolean("tap_to_click", true)
        set(value) {
            field = value
            prefs.edit().putBoolean("tap_to_click", value).apply()
        }

    var tapAndDrag: Boolean = prefs.getBoolean("tap_and_drag", true)
        set(value) {
            field = value
            prefs.edit().putBoolean("tap_and_drag", value).apply()
        }

    var palmEdgeDp: Float = prefs.getFloat("palm_edge_dp", 12f)
        set(value) {
            field = value.coerceIn(0f, 32f)
            prefs.edit().putFloat("palm_edge_dp", field).apply()
        }

    var usbMode: UsbMode = UsbMode.fromId(prefs.getInt("usb_mode", UsbMode.AUTO.id))
        set(value) {
            field = value
            prefs.edit().putInt("usb_mode", value.id).apply()
        }

    var swipeAction: SwipeAction =
        SwipeAction.fromId(prefs.getInt("swipe_action", SwipeAction.APP_SWITCH.id))
        set(value) {
            field = value
            prefs.edit().putInt("swipe_action", value.id).apply()
        }

    var threeFingerTapAction: ThreeFingerTapAction =
        ThreeFingerTapAction.fromId(prefs.getInt("three_finger_tap_action", ThreeFingerTapAction.SEARCH.id))
        set(value) {
            field = value
            prefs.edit().putInt("three_finger_tap_action", value.id).apply()
        }

    var fourFingerTapAction: FourFingerTapAction =
        FourFingerTapAction.fromId(prefs.getInt("four_finger_tap_action", FourFingerTapAction.NOTIFICATIONS.id))
        set(value) {
            field = value
            prefs.edit().putInt("four_finger_tap_action", value.id).apply()
        }

    var showTouchHalo: Boolean = prefs.getBoolean("show_touch_halo", true)
        set(value) {
            field = value
            prefs.edit().putBoolean("show_touch_halo", value).apply()
        }

    var hapticsEnabled: Boolean = prefs.getBoolean("haptics_enabled", true)
        set(value) {
            field = value
            prefs.edit().putBoolean("haptics_enabled", value).apply()
        }

    var hapticIntensity: Float = prefs.getFloat("haptic_intensity", 0.75f)
        set(value) {
            field = value.coerceIn(0f, 1f)
            prefs.edit().putFloat("haptic_intensity", field).apply()
        }

    var hapticReleaseTick: Boolean = prefs.getBoolean("haptic_release_tick", true)
        set(value) {
            field = value
            prefs.edit().putBoolean("haptic_release_tick", value).apply()
        }

    var acousticClickLayer: Boolean = prefs.getBoolean("acoustic_click_layer", false)
        set(value) {
            field = value
            prefs.edit().putBoolean("acoustic_click_layer", value).apply()
        }

    var audioClickFallback: Boolean = prefs.getBoolean("audio_click_fallback", true)
        set(value) {
            field = value
            prefs.edit().putBoolean("audio_click_fallback", value).apply()
        }

    var forceAudioClick: Boolean = prefs.getBoolean("force_audio_click", false)
        set(value) {
            field = value
            prefs.edit().putBoolean("force_audio_click", value).apply()
        }

    var amoledDimness: Float = prefs.getFloat("amoled_dimness", 1.0f)
        set(value) {
            field = value.coerceIn(0.35f, 1.0f)
            prefs.edit().putFloat("amoled_dimness", field).apply()
        }

    var autoSwitchProfile: Boolean = prefs.getBoolean("auto_switch_profile", true)
        set(value) {
            field = value
            prefs.edit().putBoolean("auto_switch_profile", value).apply()
        }

    var preferredTransport: String = run {
        if (!prefs.getBoolean("migrated_auto_v2", false)) {
            val prev = prefs.getString("preferred_transport", "auto") ?: "auto"
            val upgraded = if (prev == "usb") "auto" else prev
            prefs.edit()
                .putBoolean("migrated_auto_v2", true)
                .putString("preferred_transport", upgraded)
                .apply()
            upgraded
        } else {
            prefs.getString("preferred_transport", "auto") ?: "auto"
        }
    }
        set(value) {
            field = value
            prefs.edit().putString("preferred_transport", value).apply()
        }

    var preferredBtAddress: String = prefs.getString("preferred_bt_addr", "") ?: ""
        set(value) {
            field = value
            prefs.edit().putString("preferred_bt_addr", value).apply()
        }

    var uiMode: UiMode = UiMode.fromId(prefs.getInt("ui_mode", UiMode.BOTH.id))
        set(value) {
            field = value
            prefs.edit().putInt("ui_mode", value.id).apply()
        }

    var preferSplitThumbWhenBoth: Boolean = prefs.getBoolean("prefer_split_thumb_both", false)
        set(value) {
            field = value
            prefs.edit().putBoolean("prefer_split_thumb_both", value).apply()
        }

    var preferPurePadWhenPadOnly: Boolean = prefs.getBoolean("prefer_pure_pad_only", false)
        set(value) {
            field = value
            prefs.edit().putBoolean("prefer_pure_pad_only", value).apply()
        }

    var layoutMode: LayoutMode = LayoutMode.fromId(prefs.getInt("layout_mode", LayoutMode.AUTO.id))
        set(value) {
            field = value
            prefs.edit().putInt("layout_mode", value.id).apply()
        }

    fun selectUiMode(mode: UiMode) {
        uiMode = mode
        layoutMode = LayoutMode.AUTO
    }

    fun currentUiModeFor(resolved: LayoutMode): UiMode = when (resolved) {
        LayoutMode.TABLET_KEYS, LayoutMode.PHONE_LANDSCAPE_KEYS -> UiMode.KEYS
        LayoutMode.TABLET_PAD_STUDIO, LayoutMode.TABLET_PAD, LayoutMode.PAD_ONLY -> UiMode.PAD
        else -> UiMode.BOTH
    }

    fun resolveLayout(widthDp: Float, heightDp: Float): LayoutMode {
        if (layoutMode != LayoutMode.AUTO) return layoutMode
        val minDim = minOf(widthDp, heightDp)
        val isLandscape = widthDp > heightDp
        val isTablet = minDim >= 540f
        return when (uiMode) {
            UiMode.PAD -> when {
                preferPurePadWhenPadOnly -> LayoutMode.PAD_ONLY
                isTablet && isLandscape -> LayoutMode.TABLET_PAD_STUDIO
                isTablet -> LayoutMode.TABLET_PAD
                else -> LayoutMode.PAD_ONLY
            }
            UiMode.KEYS -> if (isTablet) LayoutMode.TABLET_KEYS else LayoutMode.PHONE_LANDSCAPE_KEYS
            UiMode.BOTH -> when {
                isTablet && isLandscape ->
                    if (preferSplitThumbWhenBoth) LayoutMode.TABLET_SPLIT_THUMB else LayoutMode.TABLET_COCKPIT
                isTablet -> LayoutMode.TABLET_PORTRAIT
                else -> LayoutMode.PHONE_PORTRAIT
            }
        }
    }
}

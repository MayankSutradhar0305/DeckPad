package com.deck.pad.ui

/**
 * Pure AMOLED Ultra-Black (#000000) Studio Hardware Controller palette.
 * Keeps large background and trackpad regions true pixel-off black while adding layered
 * glass gradients, top specular keycap rims, subtle indigo/cyan accents, and tactile depth.
 */
object Theme {
    const val BG_AMOLED = 0xFF000000.toInt()

    // Base & elevated surfaces
    const val HUD_POD_BG = 0xFF07090F.toInt()
    const val HUD_POD_BORDER = 0xFF1A2233.toInt()

    const val KEY_SKIRT = 0xFF030407.toInt()
    const val SURFACE_TOP = 0xFF121622.toInt()
    const val SURFACE_BOT = 0xFF080A10.toInt()
    const val SURFACE = 0xFF0B0D15.toInt()

    const val SURFACE_MOD_TOP = 0xFF161D2E.toInt()
    const val SURFACE_MOD_BOT = 0xFF0B0F19.toInt()
    const val SURFACE_MOD = 0xFF101522.toInt()

    const val SURFACE_ENTER_TOP = 0xFF0B2433.toInt()
    const val SURFACE_ENTER_BOT = 0xFF06131C.toInt()

    const val SURFACE_SHORTCUT_TOP = 0xFF0A202D.toInt()
    const val SURFACE_SHORTCUT_BOT = 0xFF051118.toInt()
    const val SURFACE_SHORTCUT = 0xFF081822.toInt()

    const val SURFACE_PRESSED = 0xFF14293B.toInt()
    const val SURFACE_ACTIVE = 0xFF092836.toInt()
    const val SURFACE_STICKY = 0xFF241A08.toInt()

    // Borders & rims
    const val BORDER = 0xFF1E2434.toInt()
    const val BORDER_RIM = 0xFF2F384F.toInt()
    const val BORDER_MOD = 0xFF27324A.toInt()
    const val BORDER_MOD_RIM = 0xFF3A4A6D.toInt()
    const val BORDER_ENTER = 0xFF175166.toInt()
    const val BORDER_ESC = 0xFF3A222C.toInt()
    const val BORDER_SHORTCUT = 0xFF153D50.toInt()
    const val BORDER_PAD = 0xFF1D273A.toInt()
    const val BORDER_PAD_INNER = 0xFF0E1D2B.toInt()

    // Touchpad micro-accents
    const val PAD_EDGE_GLOW = 0xFF06111C.toInt()
    const val PAD_GRID_DOT = 0xFF141D2C.toInt()
    const val PAD_RETICLE = 0xFF182738.toInt()
    const val PAD_HINT_BG = 0xFF070B12.toInt()
    const val PAD_HINT_BORDER = 0xFF151E2D.toInt()
    const val PAD_HINT_TEXT = 0xFF47546B.toInt()

    // Typography
    const val TEXT_PRIMARY = 0xFFF3F6FC.toInt()
    const val TEXT_MOD = 0xFFCAD4E8.toInt()
    const val TEXT_SUB = 0xFF667189.toInt()
    const val TEXT_MUTED = 0xFF838EA6.toInt()

    // Hardware LEDs & interactive accents
    const val ACCENT_CYAN = 0xFF00E5FF.toInt()
    const val ACCENT_CYAN_SOFT = 0xAA00E5FF.toInt()
    const val ACCENT_CYAN_GLOW = 0x2600E5FF
    const val ACCENT_HALO = 0x2E00E5FF
    const val ACCENT_HALO_OUTER = 0x1300E5FF
    const val ACCENT_DRAG = 0xFFF59E0B.toInt()
    const val STATUS_OK = 0xFF22C55E.toInt()
    const val STATUS_WARN = 0xFFF59E0B.toInt()
    const val STATUS_ERR = 0xFFEF4444.toInt()
}

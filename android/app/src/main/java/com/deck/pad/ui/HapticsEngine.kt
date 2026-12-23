package com.deck.pad.ui

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioManager
import android.media.SoundPool
import android.os.Build
import android.os.VibrationAttributes
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import com.deck.pad.model.SettingsStore
import java.io.File
import java.io.FileOutputStream
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.sin

/**
 * Zero-allocation MacBook Force Touch Taptic Engine & Acoustic Click Engine:
 * - Pre-caches all 6 VibrationEffect envelopes whenever intensity changes (zero allocs on touch).
 * - Uses dual-impulse attack+braking waveforms (click down + lighter mechanical spring-back clickUp)
 *   with high-priority touch AudioAttributes / VibrationAttributes so low-power policies don't soften clicks.
 * - Tier 1 (API 30+/31+): Hardware Composition primitives (LOW_TICK + CLICK, THUD, TICK)
 * - Tier 2 (API 26–29): Crisp sculpted Taptic waveforms / Predefined effects
 * - Tier 3 (API 19–25): Legacy crisp short millisecond pulses
 * - Acoustic Layer / Fallback: Damped dual-harmonic MacBook mechanical micro-thock via SoundPool.
 */
class HapticsEngine(context: Context, private val settings: SettingsStore) {

    private val vibrator: Vibrator? = run {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val vm = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            vm?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    val hasVibrator: Boolean = try {
        vibrator?.hasVibrator() == true
    } catch (_: Exception) {
        false
    }

    val hasAmplitudeControl: Boolean = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
        try {
            vibrator?.hasAmplitudeControl() == true
        } catch (_: Exception) {
            false
        }
    } else false

    private val supportsClickPrim: Boolean
    private val supportsTickPrim: Boolean
    private val supportsThudPrim: Boolean
    private val supportsLowTickPrim: Boolean

    private val touchAudioAttrs: AudioAttributes? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
        } else null

    private val touchVibAttrs: Any? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            VibrationAttributes.Builder()
                .setUsage(VibrationAttributes.USAGE_TOUCH)
                .build()
        } else null

    // Pre-cached zero-allocation VibrationEffects (rebuilt only on intensity change)
    private val cachedEffects = arrayOfNulls<VibrationEffect>(NUM_KINDS)
    private var cachedIntensityBits = -1

    // Pre-cached legacy API 19-25 patterns
    private val doublePatternMs = longArrayOf(0L, 10L, 26L, 10L)
    private val clickSnapPatternMs = longArrayOf(0L, 12L, 10L, 5L)
    private val heavyPatternMs = longArrayOf(0L, 10L, 12L, 20L)

    // Preloaded SoundPool audio click IDs (zero alloc on playback)
    private var soundPool: SoundPool? = null
    private var sndTickId = 0
    private var sndClickId = 0
    private var sndClickUpId = 0
    private var sndDoubleId = 0
    private var sndHeavyId = 0
    private var sndDetentId = 0

    init {
        var clickP = false
        var tickP = false
        var thudP = false
        var lowTickP = false
        if (hasVibrator && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && vibrator != null) {
            try {
                clickP = vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_CLICK)
                tickP = vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_TICK)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    thudP = vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_THUD)
                    lowTickP = vibrator.areAllPrimitivesSupported(VibrationEffect.Composition.PRIMITIVE_LOW_TICK)
                }
            } catch (_: Exception) {
            }
        }
        supportsClickPrim = clickP
        supportsTickPrim = tickP
        supportsThudPrim = thudP
        supportsLowTickPrim = lowTickP

        rebuildCachedEffects()
        initAudioClicks(context)
    }

    fun onIntensityChanged() {
        rebuildCachedEffects()
    }

    private fun rebuildCachedEffects() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val intensity = settings.hapticIntensity.coerceIn(0f, 1f)
        val bits = (intensity * 100f).toInt()
        if (bits == cachedIntensityBits) return
        cachedIntensityBits = bits

        for (kind in 0 until NUM_KINDS) {
            cachedEffects[kind] = buildEffectForKind(kind, intensity)
        }
    }

    private fun buildEffectForKind(kind: Int, intensity: Float): VibrationEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O || intensity <= 0.01f) return null

        // Tier 1: API 30+/31+ Taptic Composition Primitives
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R && supportsClickPrim) {
            val comp = VibrationEffect.startComposition()
            when (kind) {
                KIND_TICK -> comp.addPrimitive(
                    if (supportsTickPrim) VibrationEffect.Composition.PRIMITIVE_TICK
                    else VibrationEffect.Composition.PRIMITIVE_CLICK,
                    (intensity * 0.52f).coerceIn(0.05f, 1f)
                )
                KIND_CLICK -> {
                    // MacBook Force Touch down actuation: quick subtle pre-load + sharp snap
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && supportsLowTickPrim) {
                        comp.addPrimitive(
                            VibrationEffect.Composition.PRIMITIVE_LOW_TICK,
                            (intensity * 0.32f).coerceIn(0.04f, 1f)
                        )
                        comp.addPrimitive(
                            VibrationEffect.Composition.PRIMITIVE_CLICK,
                            (intensity * 0.96f).coerceIn(0.08f, 1f),
                            6
                        )
                    } else {
                        comp.addPrimitive(
                            VibrationEffect.Composition.PRIMITIVE_CLICK,
                            (intensity * 0.94f).coerceIn(0.06f, 1f)
                        )
                    }
                }
                KIND_CLICK_UP -> {
                    // Subtle switch spring-back release click
                    comp.addPrimitive(
                        if (supportsTickPrim) VibrationEffect.Composition.PRIMITIVE_TICK
                        else VibrationEffect.Composition.PRIMITIVE_CLICK,
                        (intensity * 0.42f).coerceIn(0.04f, 1f)
                    )
                }
                KIND_DOUBLE -> {
                    val prim = if (supportsTickPrim) VibrationEffect.Composition.PRIMITIVE_TICK
                    else VibrationEffect.Composition.PRIMITIVE_CLICK
                    val scale = (intensity * 0.84f).coerceIn(0.06f, 1f)
                    comp.addPrimitive(prim, scale)
                    comp.addPrimitive(prim, scale, 26)
                }
                KIND_HEAVY -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && supportsThudPrim) {
                        comp.addPrimitive(
                            VibrationEffect.Composition.PRIMITIVE_TICK,
                            (intensity * 0.50f).coerceIn(0.05f, 1f)
                        )
                        comp.addPrimitive(
                            VibrationEffect.Composition.PRIMITIVE_THUD,
                            intensity.coerceIn(0.10f, 1f),
                            10
                        )
                    } else {
                        comp.addPrimitive(
                            VibrationEffect.Composition.PRIMITIVE_CLICK,
                            (intensity * 0.62f).coerceIn(0.06f, 1f)
                        )
                        comp.addPrimitive(
                            VibrationEffect.Composition.PRIMITIVE_CLICK,
                            intensity.coerceIn(0.10f, 1f),
                            12
                        )
                    }
                }
                KIND_DETENT -> comp.addPrimitive(
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && supportsLowTickPrim)
                        VibrationEffect.Composition.PRIMITIVE_LOW_TICK
                    else if (supportsTickPrim) VibrationEffect.Composition.PRIMITIVE_TICK
                    else VibrationEffect.Composition.PRIMITIVE_CLICK,
                    (intensity * 0.28f).coerceIn(0.04f, 1f)
                )
            }
            return comp.compose()
        }

        // Tier 2a: Hardware Amplitude Control (API 26+) -> sculpted MacBook two-impulse braking waveforms
        if (hasAmplitudeControl) {
            return when (kind) {
                KIND_TICK -> {
                    val amp = (155f * intensity).toInt().coerceIn(1, 255)
                    VibrationEffect.createOneShot(7L, amp)
                }
                KIND_CLICK -> {
                    val primary = (255f * intensity).toInt().coerceIn(1, 255)
                    val brake = (115f * intensity).toInt().coerceIn(1, 255)
                    VibrationEffect.createWaveform(
                        longArrayOf(0L, 12L, 10L, 5L),
                        intArrayOf(0, primary, 0, brake),
                        -1
                    )
                }
                KIND_CLICK_UP -> {
                    val amp = (140f * intensity).toInt().coerceIn(1, 255)
                    VibrationEffect.createOneShot(6L, amp)
                }
                KIND_DOUBLE -> {
                    val a1 = (235f * intensity).toInt().coerceIn(1, 255)
                    val a2 = (210f * intensity).toInt().coerceIn(1, 255)
                    VibrationEffect.createWaveform(
                        longArrayOf(0L, 9L, 26L, 9L),
                        intArrayOf(0, a1, 0, a2),
                        -1
                    )
                }
                KIND_HEAVY -> {
                    val pre = (180f * intensity).toInt().coerceIn(1, 255)
                    val thud = (255f * intensity).toInt().coerceIn(1, 255)
                    VibrationEffect.createWaveform(
                        longArrayOf(0L, 9L, 12L, 20L),
                        intArrayOf(0, pre, 0, thud),
                        -1
                    )
                }
                else -> {
                    val amp = (88f * intensity).toInt().coerceIn(1, 255)
                    VibrationEffect.createOneShot(5L, amp)
                }
            }
        }

        // Tier 2b: API 26-29 Fixed-amplitude crisp sculpted Taptic timing (honors intensity & avoids muted prebaked fallback)
        val tickMs = (6L + (intensity * 5f).toLong()).coerceIn(5L, 12L)
        val clickMs = (10L + (intensity * 6f).toLong()).coerceIn(8L, 16L)
        val reboundMs = (4L + (intensity * 3f).toLong()).coerceIn(3L, 7L)
        val heavyMs = (16L + (intensity * 8f).toLong()).coerceIn(14L, 25L)
        return when (kind) {
            KIND_DOUBLE -> VibrationEffect.createWaveform(longArrayOf(0L, tickMs, 26L, tickMs), -1)
            KIND_CLICK -> VibrationEffect.createWaveform(longArrayOf(0L, clickMs, 10L, reboundMs), -1)
            KIND_HEAVY -> VibrationEffect.createWaveform(longArrayOf(0L, tickMs, 12L, heavyMs), -1)
            KIND_TICK -> VibrationEffect.createOneShot(tickMs, VibrationEffect.DEFAULT_AMPLITUDE)
            KIND_CLICK_UP -> VibrationEffect.createOneShot((5L + (intensity * 2f).toLong()), VibrationEffect.DEFAULT_AMPLITUDE)
            else -> VibrationEffect.createOneShot(4L, VibrationEffect.DEFAULT_AMPLITUDE)
        }
    }

    private fun initAudioClicks(context: Context) {
        try {
            val sp = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP) {
                SoundPool.Builder()
                    .setMaxStreams(5)
                    .setAudioAttributes(
                        touchAudioAttrs ?: AudioAttributes.Builder()
                            .setUsage(AudioAttributes.USAGE_ASSISTANCE_SONIFICATION)
                            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                            .build()
                    )
                    .build()
            } else {
                @Suppress("DEPRECATION")
                SoundPool(5, AudioManager.STREAM_SYSTEM, 0)
            }
            soundPool = sp
            val dir = File(context.cacheDir, "clicks_v2").apply { mkdirs() }
            sndTickId = loadSynthWav(sp, File(dir, "tick.wav"), macBookThockPcm(bodyHz = 440f, snapHz = 2300f, ms = 4.2f, amp = 0.34f))
            sndClickId = loadSynthWav(sp, File(dir, "click.wav"), macBookThockPcm(bodyHz = 310f, snapHz = 1950f, ms = 7.5f, amp = 0.64f))
            sndClickUpId = loadSynthWav(sp, File(dir, "click_up.wav"), macBookThockPcm(bodyHz = 520f, snapHz = 2450f, ms = 4.0f, amp = 0.32f))
            sndDoubleId = loadSynthWav(sp, File(dir, "double.wav"), doubleThockPcm(bodyHz = 360f, snapHz = 2100f, gapMs = 26f))
            sndHeavyId = loadSynthWav(sp, File(dir, "heavy.wav"), macBookThockPcm(bodyHz = 210f, snapHz = 1450f, ms = 11f, amp = 0.78f))
            sndDetentId = loadSynthWav(sp, File(dir, "detent.wav"), macBookThockPcm(bodyHz = 620f, snapHz = 2800f, ms = 2.8f, amp = 0.22f))
        } catch (_: Exception) {
        }
    }

    fun release() {
        try {
            soundPool?.release()
        } catch (_: Exception) {
        }
        soundPool = null
    }

    fun tick() = perform(KIND_TICK)
    fun click() = perform(KIND_CLICK)
    fun clickUp() {
        if (settings.hapticReleaseTick) perform(KIND_CLICK_UP)
    }
    fun doubleTick() = perform(KIND_DOUBLE)
    fun heavy() = perform(KIND_HEAVY)
    fun detent() = perform(KIND_DETENT)

    @SuppressLint("MissingPermission")
    private fun perform(kind: Int) {
        if (!settings.hapticsEnabled) return
        val intensity = settings.hapticIntensity.coerceIn(0f, 1f)
        if (intensity <= 0.01f) return

        val bits = (intensity * 100f).toInt()
        if (bits != cachedIntensityBits && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            rebuildCachedEffects()
        }

        val audioOnly = settings.forceAudioClick || !hasVibrator
        if (audioOnly) {
            if (settings.audioClickFallback || settings.forceAudioClick) {
                playAudio(kind, intensity)
            }
            return
        }

        // Hybrid MacBook acoustic micro-thock alongside vibration if enabled
        if (settings.acousticClickLayer) {
            playAudio(kind, intensity * 0.55f)
        }

        val v = vibrator ?: return
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                val eff = cachedEffects[kind] ?: return
                val attrs = touchVibAttrs as? VibrationAttributes
                if (attrs != null) {
                    v.vibrate(eff, attrs)
                } else {
                    v.vibrate(eff)
                }
                return
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val eff = cachedEffects[kind] ?: return
                @Suppress("DEPRECATION")
                if (touchAudioAttrs != null) {
                    v.vibrate(eff, touchAudioAttrs)
                } else {
                    v.vibrate(eff)
                }
                return
            }

            // API 19-25 Legacy vibrator with touch AudioAttributes on 21+
            @Suppress("DEPRECATION")
            when (kind) {
                KIND_DOUBLE -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && touchAudioAttrs != null) {
                        v.vibrate(doublePatternMs, -1, touchAudioAttrs)
                    } else {
                        v.vibrate(doublePatternMs, -1)
                    }
                }
                KIND_CLICK -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && touchAudioAttrs != null) {
                        v.vibrate(clickSnapPatternMs, -1, touchAudioAttrs)
                    } else {
                        v.vibrate(clickSnapPatternMs, -1)
                    }
                }
                KIND_HEAVY -> {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && touchAudioAttrs != null) {
                        v.vibrate(heavyPatternMs, -1, touchAudioAttrs)
                    } else {
                        v.vibrate(heavyPatternMs, -1)
                    }
                }
                else -> {
                    val ms = when (kind) {
                        KIND_DETENT -> 4L
                        KIND_CLICK_UP -> 5L
                        else -> (6L + 5L * intensity).toLong()
                    }
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.LOLLIPOP && touchAudioAttrs != null) {
                        v.vibrate(ms, touchAudioAttrs)
                    } else {
                        v.vibrate(ms)
                    }
                }
            }
        } catch (_: Exception) {
        }
    }

    private fun playAudio(kind: Int, intensity: Float) {
        val sp = soundPool ?: return
        val id = when (kind) {
            KIND_TICK -> sndTickId
            KIND_CLICK -> sndClickId
            KIND_CLICK_UP -> sndClickUpId
            KIND_DOUBLE -> sndDoubleId
            KIND_HEAVY -> sndHeavyId
            else -> sndDetentId
        }
        if (id != 0) {
            val vol = (0.14f + 0.86f * intensity).coerceIn(0f, 1f)
            sp.play(id, vol, vol, 1, 0, 1f)
        }
    }

    private fun loadSynthWav(sp: SoundPool, file: File, pcm: ShortArray): Int {
        FileOutputStream(file).use { fos ->
            val dataLen = pcm.size * 2
            val totalLen = 36 + dataLen
            val hdr = ByteArray(44)
            fun putAscii(off: Int, s: String) {
                for (i in s.indices) hdr[off + i] = s[i].code.toByte()
            }
            fun putI32LE(off: Int, v: Int) {
                hdr[off] = (v and 0xFF).toByte()
                hdr[off + 1] = ((v ushr 8) and 0xFF).toByte()
                hdr[off + 2] = ((v ushr 16) and 0xFF).toByte()
                hdr[off + 3] = ((v ushr 24) and 0xFF).toByte()
            }
            fun putI16LE(off: Int, v: Int) {
                hdr[off] = (v and 0xFF).toByte()
                hdr[off + 1] = ((v ushr 8) and 0xFF).toByte()
            }
            putAscii(0, "RIFF")
            putI32LE(4, totalLen)
            putAscii(8, "WAVEfmt ")
            putI32LE(16, 16)
            putI16LE(20, 1) // PCM
            putI16LE(22, 1) // Mono
            putI32LE(24, 44100)
            putI32LE(28, 44100 * 2)
            putI16LE(32, 2)
            putI16LE(34, 16)
            putAscii(36, "data")
            putI32LE(40, dataLen)
            fos.write(hdr)
            val dataBytes = ByteArray(dataLen)
            for (i in pcm.indices) {
                val s = pcm[i].toInt()
                dataBytes[i * 2] = (s and 0xFF).toByte()
                dataBytes[i * 2 + 1] = ((s ushr 8) and 0xFF).toByte()
            }
            fos.write(dataBytes)
        }
        return sp.load(file.absolutePath, 1)
    }

    /**
     * Synthesizes a dry, damped MacBook Force Touch micro-thock: low-mid chassis impulse
     * paired with a very brief high-frequency switch transient (no tonal sine beep tail).
     */
    private fun macBookThockPcm(bodyHz: Float, snapHz: Float, ms: Float, amp: Float): ShortArray {
        val sr = 44100
        val count = ((sr * ms) / 1000f).toInt().coerceAtLeast(36)
        val out = ShortArray(count)
        for (i in 0 until count) {
            val t = i.toFloat() / sr
            val bodyEnv = exp((-t / (ms * 0.00038f)).toDouble()).toFloat()
            val snapEnv = exp((-t / (ms * 0.00014f)).toDouble()).toFloat()
            val body = sin(2.0 * PI * bodyHz * t).toFloat() * bodyEnv * 0.65f
            val snap = sin(2.0 * PI * snapHz * t).toFloat() * snapEnv * 0.55f
            val sample = (body + snap) * amp * 32767f
            out[i] = sample.toInt().coerceIn(-32767, 32767).toShort()
        }
        return out
    }

    private fun doubleThockPcm(bodyHz: Float, snapHz: Float, gapMs: Float): ShortArray {
        val pulse = macBookThockPcm(bodyHz = bodyHz, snapHz = snapHz, ms = 5.0f, amp = 0.52f)
        val gapSamples = ((44100 * gapMs) / 1000f).toInt()
        val out = ShortArray(pulse.size * 2 + gapSamples)
        System.arraycopy(pulse, 0, out, 0, pulse.size)
        System.arraycopy(pulse, 0, out, pulse.size + gapSamples, pulse.size)
        return out
    }

    companion object {
        private const val KIND_TICK = 0
        private const val KIND_CLICK = 1
        private const val KIND_CLICK_UP = 2
        private const val KIND_DOUBLE = 3
        private const val KIND_HEAVY = 4
        private const val KIND_DETENT = 5
        private const val NUM_KINDS = 6
    }
}

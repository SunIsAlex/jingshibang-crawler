package com.jingshibang.crawler.ui.components

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import java.util.Collections
import java.util.concurrent.ConcurrentHashMap

enum class DuoSound(val assetName: String) {
    CORRECT("right_answer.mp3"),
    WRONG("wrong_answer.mp3"),
    TAP("tap.mp3"),
    STREAK("streak_5.mp3"),
    APPLAUSE("applause.mp3"),
    CHIME("star_chime.mp3"),
}

/**
 * Authentic Duolingo low-latency SoundPool + tactile haptic feedback engine:
 * - Preloads all bundled Duolingo MP3 assets into SoundPool using USAGE_GAME (Media volume stream)
 *   so effects are always crisp and audible instead of muted on system-touch streams.
 * - Retains active MediaPlayer fallback references until completion if called before SoundPool finishes decoding.
 * - Pairs every sound with a distinct Duolingo-style vibration waveform (works even when audio is muted).
 */
object DuoSoundPlayer {
    @Volatile
    var enabled: Boolean = true

    @Volatile
    var hapticsEnabled: Boolean = true

    @Volatile
    private var soundPool: SoundPool? = null
    private val soundIds = ConcurrentHashMap<DuoSound, Int>()
    private val loadedIds = Collections.newSetFromMap(ConcurrentHashMap<Int, Boolean>())
    private val activeFallbackPlayers = Collections.newSetFromMap(ConcurrentHashMap<MediaPlayer, Boolean>())
    private val initLock = Any()

    fun preload(context: Context) {
        if (soundPool != null) return
        synchronized(initLock) {
            if (soundPool != null) return
            val appCtx = context.applicationContext
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val pool = SoundPool.Builder()
                .setMaxStreams(4)
                .setAudioAttributes(attrs)
                .build()
            pool.setOnLoadCompleteListener { _, sampleId, status ->
                if (status == 0) {
                    loadedIds.add(sampleId)
                }
            }
            for (sound in DuoSound.entries) {
                runCatching {
                    appCtx.assets.openFd("duo/audio/${sound.assetName}").use { afd ->
                        val id = pool.load(afd, 1)
                        if (id > 0) soundIds[sound] = id
                    }
                }
            }
            soundPool = pool
        }
    }

    fun loadedSoundCount(): Int = loadedIds.size

    fun play(context: Context, sound: DuoSound, withHaptic: Boolean = true): Int {
        if (withHaptic) {
            vibrate(context, sound)
        }
        if (!enabled) return 0

        preload(context)
        val pool = soundPool
        val sampleId = soundIds[sound]
        if (pool != null && sampleId != null && sampleId in loadedIds) {
            val vol = if (sound == DuoSound.TAP) 0.55f else 1.0f
            val streamId = pool.play(sampleId, vol, vol, 1, 0, 1.0f)
            if (streamId > 0) return streamId
        }

        // Retained MediaPlayer fallback if SoundPool is still decoding on first millisecond
        playMediaPlayerFallback(context.applicationContext, sound)
        return -1
    }

    fun vibrate(context: Context, sound: DuoSound): Boolean {
        if (!hapticsEnabled) return false
        return runCatching {
            val vibrator = resolveVibrator(context.applicationContext) ?: return false
            if (!vibrator.hasVibrator()) return false
            val effect = buildVibrationEffect(sound, vibrator.hasAmplitudeControl())
            vibrator.vibrate(effect)
            true
        }.getOrDefault(false)
    }

    fun hasDeviceVibrator(context: Context): Boolean {
        return runCatching { resolveVibrator(context.applicationContext)?.hasVibrator() == true }.getOrDefault(false)
    }

    private fun resolveVibrator(context: Context): Vibrator? {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val mgr = context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager
            mgr?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
    }

    private fun buildVibrationEffect(sound: DuoSound, hasAmplitudeControl: Boolean): VibrationEffect {
        val (timings, amplitudes) = when (sound) {
            DuoSound.TAP -> longArrayOf(0, 14) to intArrayOf(0, 75)
            // Cheerful Duolingo ascending double-pop
            DuoSound.CORRECT -> longArrayOf(0, 28, 45, 44) to intArrayOf(0, 150, 0, 235)
            // Celebratory triple ascending buzz for streak milestone
            DuoSound.STREAK -> longArrayOf(0, 24, 34, 30, 34, 58) to intArrayOf(0, 135, 0, 190, 0, 255)
            // Unmistakable heavy double-thud shake for wrong answer
            DuoSound.WRONG -> longArrayOf(0, 68, 52, 115) to intArrayOf(0, 215, 0, 255)
            // Fanfare burst for lesson complete
            DuoSound.APPLAUSE, DuoSound.CHIME -> longArrayOf(0, 30, 40, 30, 40, 72) to intArrayOf(0, 150, 0, 200, 0, 255)
        }
        return if (hasAmplitudeControl) {
            VibrationEffect.createWaveform(timings, amplitudes, -1)
        } else {
            VibrationEffect.createWaveform(timings, -1)
        }
    }

    private fun playMediaPlayerFallback(context: Context, sound: DuoSound) {
        runCatching {
            val afd = context.assets.openFd("duo/audio/${sound.assetName}")
            val player = MediaPlayer()
            activeFallbackPlayers.add(player)
            player.setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_GAME)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            player.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
            afd.close()
            val vol = if (sound == DuoSound.TAP) 0.55f else 1.0f
            player.setVolume(vol, vol)
            player.setOnCompletionListener { mp ->
                activeFallbackPlayers.remove(mp)
                mp.release()
            }
            player.setOnErrorListener { mp, _, _ ->
                activeFallbackPlayers.remove(mp)
                mp.release()
                true
            }
            player.prepare()
            player.start()
        }
    }
}

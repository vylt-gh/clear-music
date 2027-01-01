package dev.clearmusic.core.player

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes as PlatformAudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.audiofx.AudioEffect
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import androidx.annotation.OptIn
import androidx.core.content.ContextCompat
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import dev.clearmusic.ClearMusicApp
import dev.clearmusic.MainActivity

/**
 * Media3 foreground playback service backed by [AutomixEngine] + [AutomixSessionPlayer] for
 * sample-accurate dual-deck AI Automix, bit-identical bypass when Automix is off, lock-screen
 * and Bluetooth controls, central audio focus with smooth ducking, becoming-noisy pause,
 * wake lock, and audio-effect session broadcast.
 */
@OptIn(UnstableApi::class)
class PlaybackService : MediaSessionService() {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var mediaSession: MediaSession? = null
    private var sessionPlayer: AutomixSessionPlayer? = null
    private var engine: AutomixEngine? = null

    private var audioManager: AudioManager? = null
    private var focusRequest: AudioFocusRequest? = null
    private var hasAudioFocus = false
    private var resumeOnFocusGain = false
    private var noisyReceiverRegistered = false
    private var wakeLock: PowerManager.WakeLock? = null
    private var announcedAudioSessionId: Int = AudioManager.AUDIO_SESSION_ID_GENERATE

    private val noisyReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                resumeOnFocusGain = false
                sessionPlayer?.pause()
            }
        }
    }

    private val focusChangeListener = AudioManager.OnAudioFocusChangeListener { change ->
        mainHandler.post {
            val sp = sessionPlayer ?: return@post
            val eng = engine ?: return@post
            when (change) {
                AudioManager.AUDIOFOCUS_GAIN -> {
                    hasAudioFocus = true
                    eng.setVolume(1f)
                    if (resumeOnFocusGain) {
                        resumeOnFocusGain = false
                        sp.play()
                    }
                }
                AudioManager.AUDIOFOCUS_LOSS -> {
                    hasAudioFocus = false
                    resumeOnFocusGain = false
                    eng.setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
                    sp.notifyEngineStateChanged()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT -> {
                    hasAudioFocus = false
                    resumeOnFocusGain = resumeOnFocusGain || eng.playWhenReady
                    eng.setPlayWhenReady(false, Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS)
                    sp.notifyEngineStateChanged()
                }
                AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                    eng.setVolume(0.22f)
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        audioManager = getSystemService(AudioManager::class.java)
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ClearMusic:Playback")?.apply {
            setReferenceCounted(false)
        }

        val media3Attrs = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MUSIC)
            .build()

        val platformAttrs = PlatformAudioAttributes.Builder()
            .setUsage(PlatformAudioAttributes.USAGE_MEDIA)
            .setContentType(PlatformAudioAttributes.CONTENT_TYPE_MUSIC)
            .build()

        focusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
            .setAudioAttributes(platformAttrs)
            .setAcceptsDelayedFocusGain(false)
            .setWillPauseWhenDucked(false)
            .setOnAudioFocusChangeListener(focusChangeListener, mainHandler)
            .build()

        val app = application as ClearMusicApp
        lateinit var spRef: AutomixSessionPlayer
        val eng = AutomixEngine(
            context = this,
            coordinator = app.automixCoordinator,
            onStateChanged = {
                syncServiceSideEffects()
                spRef.notifyEngineStateChanged()
            },
        )
        spRef = AutomixSessionPlayer(
            engine = eng,
            audioAttributes = media3Attrs,
            onRequestFocus = { requestAudioFocus() },
            onAbandonFocus = {
                resumeOnFocusGain = false
                abandonAudioFocus()
            },
        )
        engine = eng
        sessionPlayer = spRef

        val openAppIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val pendingIntent = PendingIntent.getActivity(
            this,
            0,
            openAppIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )

        mediaSession = MediaSession.Builder(this, spRef)
            .setSessionActivity(pendingIntent)
            .build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    override fun onTaskRemoved(rootIntent: Intent?) {
        val sp = sessionPlayer
        val eng = engine
        val app = application as? ClearMusicApp
        if (sp != null && app != null && sp.mediaItemCount > 0) {
            app.playbackController.persistCurrentPosition(sp.currentPosition, sync = true)
        }
        if (eng == null || !eng.playWhenReady || eng.mediaItems.isEmpty() ||
            eng.playbackState == Player.STATE_ENDED ||
            eng.playbackState == Player.STATE_IDLE
        ) {
            stopSelf()
        }
    }

    override fun onDestroy() {
        unregisterNoisyReceiver()
        abandonAudioFocus()
        closeAudioEffectSession()
        releaseWakeLock()
        mediaSession?.run {
            player.release()
            release()
        }
        mediaSession = null
        sessionPlayer = null
        engine = null
        AudioReactiveState.reset()
        super.onDestroy()
    }

    private fun syncServiceSideEffects() {
        val eng = engine ?: return
        val playing = eng.isActuallyPlaying()
        if (playing) {
            registerNoisyReceiver()
            acquireWakeLock()
            val sid = eng.audioSessionId
            if (sid != AudioManager.AUDIO_SESSION_ID_GENERATE && sid != announcedAudioSessionId) {
                openAudioEffectSession(sid)
            }
        } else {
            unregisterNoisyReceiver()
            releaseWakeLock()
        }
    }

    private fun requestAudioFocus(): Boolean {
        if (hasAudioFocus) {
            engine?.setVolume(1f)
            return true
        }
        val am = audioManager ?: return true
        val req = focusRequest ?: return true
        val res = am.requestAudioFocus(req)
        hasAudioFocus = res == AudioManager.AUDIOFOCUS_REQUEST_GRANTED
        if (hasAudioFocus) {
            resumeOnFocusGain = false
            engine?.setVolume(1f)
        }
        return hasAudioFocus
    }

    private fun abandonAudioFocus() {
        val am = audioManager
        val req = focusRequest
        if (am != null && req != null && hasAudioFocus) {
            am.abandonAudioFocusRequest(req)
        }
        hasAudioFocus = false
    }

    private fun registerNoisyReceiver() {
        if (noisyReceiverRegistered) return
        ContextCompat.registerReceiver(
            this,
            noisyReceiver,
            IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY),
            ContextCompat.RECEIVER_NOT_EXPORTED,
        )
        noisyReceiverRegistered = true
    }

    private fun unregisterNoisyReceiver() {
        if (!noisyReceiverRegistered) return
        runCatching { unregisterReceiver(noisyReceiver) }
        noisyReceiverRegistered = false
    }

    private fun acquireWakeLock() {
        val wl = wakeLock ?: return
        if (!wl.isHeld) {
            runCatching { wl.acquire(4L * 60L * 60L * 1000L) }
        }
    }

    private fun releaseWakeLock() {
        val wl = wakeLock ?: return
        if (wl.isHeld) {
            runCatching { wl.release() }
        }
    }

    private fun openAudioEffectSession(sessionId: Int) {
        if (announcedAudioSessionId != AudioManager.AUDIO_SESSION_ID_GENERATE) {
            closeAudioEffectSession()
        }
        announcedAudioSessionId = sessionId
        sendBroadcast(
            Intent(AudioEffect.ACTION_OPEN_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sessionId)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
                putExtra(AudioEffect.EXTRA_CONTENT_TYPE, AudioEffect.CONTENT_TYPE_MUSIC)
            },
        )
    }

    private fun closeAudioEffectSession() {
        val sid = announcedAudioSessionId
        if (sid == AudioManager.AUDIO_SESSION_ID_GENERATE) return
        announcedAudioSessionId = AudioManager.AUDIO_SESSION_ID_GENERATE
        sendBroadcast(
            Intent(AudioEffect.ACTION_CLOSE_AUDIO_EFFECT_CONTROL_SESSION).apply {
                putExtra(AudioEffect.EXTRA_AUDIO_SESSION, sid)
                putExtra(AudioEffect.EXTRA_PACKAGE_NAME, packageName)
            },
        )
    }
}

package com.f20pro_mp.player.audio

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.f20pro_mp.player.MainActivity
import com.f20pro_mp.player.R
import com.f20pro_mp.player.data.PlayerState
import com.f20pro_mp.player.data.RepeatMode
import com.f20pro_mp.player.data.strings
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * Servicio en primer plano que mantiene viva la reproducción y expone una
 * [MediaSession] de framework: los botones físicos (play/pausa, anterior, siguiente)
 * y el mando del jack de auriculares llegan a la app aunque esté en segundo plano.
 * La UI se conecta vía el singleton [PlaybackController] (mismo proceso).
 */
class PlaybackService : Service() {

    private lateinit var session: MediaSession
    private var wakeLock: PowerManager.WakeLock? = null
    private var audioFocusRequest: AudioFocusRequest? = null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        AppContext.init(this)
        createChannel()
        requestAudioFocus()

        session = MediaSession(this, "F20proMpPlayback").apply {
            setCallback(object : MediaSession.Callback() {
                // Explícitos e idempotentes: onPause pausa, onPlay reanuda.
                // (Antes ambos llamaban a togglePlayPause(): un doble evento del botón
                // físico alternaba pausa/reproducción en lugar de pausar.)
                // En la biblioteca la Activity gestiona estas teclas ella misma
                // (play = canción seleccionada, sig/ant = nada); la banderuola evita
                // el doble disparo. En reposo/auriculares, el servicio manda.
                override fun onPlay() {
                    if (!PlaybackController.swallowHardwareMediaKeys) PlaybackController.play(fromHardware = true)
                }

                override fun onPause() {
                    if (!PlaybackController.swallowHardwareMediaKeys) PlaybackController.pause(fromHardware = true)
                }

                override fun onSkipToNext() {
                    if (!PlaybackController.swallowHardwareMediaKeys) PlaybackController.next(fromHardware = true)
                }

                override fun onSkipToPrevious() {
                    if (!PlaybackController.swallowHardwareMediaKeys) PlaybackController.previous(fromHardware = true)
                }
                override fun onSeekTo(pos: Long) = PlaybackController.seekTo(pos)
                override fun onPlayFromMediaId(mediaId: String?, extras: android.os.Bundle?) {
                    mediaId?.toLongOrNull()?.let { PlaybackController.playById(it) }
                }
            })
            isActive = true
        }
        acquireWakeLock()

        scope.launch {
            var lastNotifiedKey: String? = null
            PlaybackController.state.collect { st ->
                // El estado de reproducción (posición) sí se actualiza en cada
                // tick: es barato. La notificación NO: reconstruirla (PendingIntent
                // + NotificationCompat) 4 veces por segundo en el hilo principal
                // saturaba la CPU y podía retrasar al hilo de decodificación
                // (microcortes). Solo al cambiar de pista, de playing/pausa o de formato.
                session.setPlaybackState(buildPlaybackState(st))
                val key = "${st.current?.id}:${st.isPlaying}:${st.formatLabel}"
                if (key != lastNotifiedKey) {
                    lastNotifiedKey = key
                    session.setMetadata(buildMetadata(st))
                    getSystemService(NotificationManager::class.java).notify(NOTIF_ID, buildNotification(st))
                }
            }
        }
    }

    private fun buildPlaybackState(st: PlayerState): PlaybackState {
        val actions = PlaybackState.ACTION_PLAY or
            PlaybackState.ACTION_PAUSE or
            PlaybackState.ACTION_PLAY_PAUSE or
            PlaybackState.ACTION_SKIP_TO_NEXT or
            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
            PlaybackState.ACTION_SEEK_TO or
            PlaybackState.ACTION_STOP
        val state = if (st.isPlaying) PlaybackState.STATE_PLAYING else PlaybackState.STATE_PAUSED
        return PlaybackState.Builder()
            .setActions(actions)
            .setState(state, st.positionMs.coerceAtLeast(0), if (st.isPlaying) 1f else 0f)
            .build()
    }

    private fun buildMetadata(st: PlayerState): android.media.MediaMetadata? {
        val s = st.current ?: return null
        return android.media.MediaMetadata.Builder()
            .putString(android.media.MediaMetadata.METADATA_KEY_TITLE, s.title)
            .putString(android.media.MediaMetadata.METADATA_KEY_ARTIST, s.artist)
            .putString(android.media.MediaMetadata.METADATA_KEY_ALBUM, s.album)
            .putLong(android.media.MediaMetadata.METADATA_KEY_DURATION, s.durationMs)
            .build()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIF_ID, buildNotification(PlaybackController.state.value))
        return START_STICKY
    }

    private fun createChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val ch = NotificationChannel(CH, strings().notificationChannel, NotificationManager.IMPORTANCE_LOW)
            ch.setShowBadge(false)
            getSystemService(NotificationManager::class.java).createNotificationChannel(ch)
        }
    }

    private fun buildNotification(st: PlayerState): Notification {
        val pi = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        val song = st.current
        return NotificationCompat.Builder(this, CH)
            .setContentTitle(song?.title ?: "f20pro_mp")
            .setContentText(song?.artist ?: "Hi-Fi player")
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentIntent(pi)
            .setOngoing(st.isPlaying)
            .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
            .build()
    }

    private fun requestAudioFocus() {
        val am = getSystemService(AudioManager::class.java)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val req = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()
                )
                .setOnAudioFocusChangeListener { }
                .build()
            audioFocusRequest = req
            am.requestAudioFocus(req)
        } else {
            @Suppress("DEPRECATION")
            am.requestAudioFocus(null, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
        }
    }

    private fun acquireWakeLock() {
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "f20pro_mp:playback")?.apply {
            setReferenceCounted(false)
            acquire(12 * 60 * 60 * 1000L)
        }
    }

    override fun onDestroy() {
        scope.cancel()
        runCatching { session.isActive = false }
        runCatching { session.release() }
        runCatching { wakeLock?.release() }
        audioFocusRequest?.let { getSystemService(AudioManager::class.java).abandonAudioFocusRequest(it) }
        PlaybackController.stopAll()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        const val CH = "f20pro_mp_playback"
        const val NOTIF_ID = 1
        fun start(ctx: android.content.Context) =
            ctx.startForegroundService(Intent(ctx, PlaybackService::class.java))
    }
}
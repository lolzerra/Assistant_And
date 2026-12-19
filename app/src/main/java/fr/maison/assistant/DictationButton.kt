package fr.maison.assistant

import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.media.MediaMetadata
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/**
 * Bouton lecture/pause d'un casque, d'un autoradio Bluetooth ou d'un kit jack : termine la dictée en cours.
 * En voiture, le bruit empêche de repérer la fin de phrase ; un appui sur ce bouton coupe le micro et envoie.
 *
 * Une session multimédia n'existe que pendant l'écoute, puis elle est libérée : le bouton revient au lecteur de
 * musique. Android envoie les boutons à l'appli qui a joué du son en dernier, d'où une piste de silence pendant
 * l'écoute (sinon le lecteur mis en pause par l'écoute recevrait l'appui et relancerait la musique).
 * Marche aussi écran éteint ou avec une autre appli devant (Waze, Maps…).
 */
class DictationButton(private val context: Context, private val onPress: () -> Unit) {
    private val main = Handler(Looper.getMainLooper())
    private var session: MediaSession? = null
    private var silence: AudioTrack? = null

    /** À appeler sur le fil principal quand l'écoute commence. Sans effet si déjà actif. */
    fun start() {
        if (session != null) return
        val s = runCatching { MediaSession(context, "assistant-dictee") }
            .onFailure { Journal.log("bouton média : session impossible ($it)") }.getOrNull() ?: return
        s.setCallback(object : MediaSession.Callback() {
            override fun onMediaButtonEvent(intent: Intent): Boolean {
                val e = keyEvent(intent) ?: return super.onMediaButtonEvent(intent)
                if (e.keyCode !in KEYS) return super.onMediaButtonEvent(intent)
                if (e.action == KeyEvent.ACTION_DOWN && e.repeatCount == 0) press("touche ${e.keyCode}")
                return true
            }

            // Autoradios récents : le Bluetooth (AVRCP) passe par les commandes de lecture, pas par les touches.
            override fun onPlay() = press("lecture")
            override fun onPause() = press("pause")
            override fun onStop() = press("stop")
        }, main)
        s.setPlaybackState(PlaybackState.Builder()
            .setActions(PlaybackState.ACTION_PLAY or PlaybackState.ACTION_PAUSE or PlaybackState.ACTION_PLAY_PAUSE or
                PlaybackState.ACTION_STOP)
            .setState(PlaybackState.STATE_PLAYING, 0L, 1f)
            .build())
        // Ce que l'autoradio affiche pendant l'écoute.
        s.setMetadata(MediaMetadata.Builder()
            .putString(MediaMetadata.METADATA_KEY_TITLE, "Fillipe t'écoute")
            .putString(MediaMetadata.METADATA_KEY_ARTIST, "Appuie sur lecture pour envoyer")
            .build())
        s.isActive = true
        session = s
        silence = playSilence()
    }

    /** Libère le bouton (le lecteur de musique le récupère). Sans effet si déjà libéré. */
    fun stop() {
        silence?.let { t -> runCatching { t.stop() }; t.release() }
        silence = null
        session?.let { s -> runCatching { s.isActive = false }; s.release() }
        session = null
    }

    private var lastPress = 0L

    private fun press(what: String) {
        if (session == null) return
        // Un même appui peut arriver deux fois (touche puis commande) : un seul compte.
        val now = android.os.SystemClock.elapsedRealtime()
        if (now - lastPress < 600) return
        lastPress = now
        Journal.log("bouton média ($what) : fin de la dictée")
        onPress()
    }

    /** Boucle de silence (usage multimédia) : fait de l'appli celle qui « joue », donc celle qui reçoit les boutons. */
    private fun playSilence(): AudioTrack? = runCatching {
        val rate = 8000
        val frames = rate / 5  // 200 ms, rejoués en boucle
        val track = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(rate)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(frames * 2)
            .build()
        track.write(ShortArray(frames), 0, frames)
        track.setLoopPoints(0, frames, -1)
        track.play()
        track
    }.onFailure { Journal.log("bouton média : piste de silence impossible ($it)") }.getOrNull()

    @Suppress("DEPRECATION")
    private fun keyEvent(intent: Intent): KeyEvent? =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
        else intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)

    companion object {
        private val KEYS = setOf(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE,
            KeyEvent.KEYCODE_HEADSETHOOK, KeyEvent.KEYCODE_MEDIA_STOP)
    }
}

package fr.maison.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.media.ToneGenerator
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import fr.maison.assistant.assist.AssistService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.json.JSONObject
import org.vosk.Model
import org.vosk.Recognizer
import org.vosk.android.RecognitionListener
import org.vosk.android.SpeechService

/**
 * Écoute de « Ho Filipe » (service au premier plan, type micro, notification permanente).
 * Vosk ne cherche que quelques mots (grammaire) : « philippe » se prononce comme « Filipe ».
 * À la détection : petit bip, puis la fenêtre de l'assistant s'ouvre et écoute (ou, déjà ouverte, se met à écouter).
 */
class WakeWordService : Service(), RecognitionListener {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private var model: Model? = null
    private var recognizer: Recognizer? = null
    private var speech: SpeechService? = null
    private var pausedUntil = 0L
    private var lastHit = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Écoute de « Ho Filipe »", NotificationManager.IMPORTANCE_LOW))
        }
        ServiceCompat.startForeground(this, NOTIF_ID, notification("Préparation…"),
            ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE)
        WakeWord.service = this
        WakeWord.running = true
        scope.launch {
            try {
                if (!WakeWord.modelReady(this@WakeWordService)) notify("Téléchargement du modèle…")
                val dir = WakeWord.ensureModel(this@WakeWordService)
                val m = kotlinx.coroutines.withContext(Dispatchers.IO) { Model(dir.path) }
                model = m
                recognizer = Recognizer(m, 16000f, GRAMMAR)
                Journal.log("mot d'éveil : prêt")
                wake()
            } catch (e: Throwable) {
                WakeWord.state = "Erreur : ${e.message ?: e.javaClass.simpleName}"
                Journal.log("mot d'éveil : erreur $e")
                notify("Erreur : ${e.message ?: e.javaClass.simpleName}")
            }
        }
        handler.post(tick)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int = START_NOT_STICKY

    /** Vérifie régulièrement s'il faut reprendre l'écoute (micro libéré, pause terminée). */
    private val tick = object : Runnable {
        override fun run() {
            wake()
            handler.postDelayed(this, 1000)
        }
    }

    /** Reprend l'écoute si rien ne l'empêche. */
    fun wake() = handler.post {
        val rec = recognizer ?: return@post
        if (speech != null || WakeWord.blocked || SystemClock.elapsedRealtime() < pausedUntil) return@post
        runCatching {
            rec.reset()
            speech = SpeechService(rec, 16000f).also { it.startListening(this) }
        }.onSuccess {
            WakeWord.state = "À l'écoute de « Ho Filipe »"
            notify("À l'écoute de « Ho Filipe »")
        }.onFailure {
            WakeWord.state = "Micro indisponible"
            Journal.log("mot d'éveil : micro indisponible ($it)")
        }
    }

    /** Libère le micro tout de suite (l'appli enregistre ou parle). */
    fun pauseNow() {
        val s = speech ?: return
        speech = null
        runCatching { s.stop(); s.shutdown() }
        WakeWord.state = "En pause (l'assistant écoute ou parle)"
    }

    private fun check(json: String?, key: String) {
        val text = runCatching { JSONObject(json ?: return).optString(key) }.getOrDefault("")
        if (!text.contains("philippe")) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastHit < 3000) return
        lastHit = now
        Journal.log("mot d'éveil entendu (« $text »)")
        pauseNow()
        pausedUntil = now + 8000  // le temps que la fenêtre s'ouvre et prenne le micro
        runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 80).startTone(ToneGenerator.TONE_PROP_ACK, 150) }
        if (WakeWord.windowVisible) {
            WakeWord.heard.tryEmit(Unit)
            return
        }
        val assist = AssistService.instance
        val shown = assist != null && runCatching { assist.showSession(Bundle(), 0) }.isSuccess
        if (!shown) {
            Journal.log("mot d'éveil : impossible d'ouvrir l'assistant (Assistant n'est pas l'assistant par défaut ?)")
            notify("« Ho Filipe » entendu : touche pour ouvrir l'assistant")
        }
    }

    override fun onPartialResult(hypothesis: String?) = check(hypothesis, "partial")
    override fun onResult(hypothesis: String?) = check(hypothesis, "text")
    override fun onFinalResult(hypothesis: String?) = check(hypothesis, "text")
    override fun onError(exception: Exception?) {
        Journal.log("mot d'éveil : erreur d'écoute $exception")
        pauseNow()
        pausedUntil = SystemClock.elapsedRealtime() + 3000
    }
    override fun onTimeout() { pauseNow() }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_btn_speak_now)
            .setContentTitle("Ho Filipe")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }

    private fun notify(text: String) {
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID, notification(text))
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        pauseNow()
        scope.cancel()
        runCatching { recognizer?.close() }
        runCatching { model?.close() }
        WakeWord.service = null
        WakeWord.running = false
        WakeWord.state = ""
        Journal.log("mot d'éveil : arrêté")
        super.onDestroy()
    }

    companion object {
        private const val CHANNEL = "ecoute"
        private const val NOTIF_ID = 4242
        // Mots que Vosk doit reconnaître ; tout le reste devient [unk].
        private const val GRAMMAR = "[\"oh philippe\", \"philippe\", \"[unk]\"]"
    }
}

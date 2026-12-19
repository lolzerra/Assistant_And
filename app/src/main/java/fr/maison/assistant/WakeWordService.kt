package fr.maison.assistant

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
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

/**
 * Écoute de « Ho Filipe » (service au premier plan, type micro, notification permanente).
 * Deux étages : Vosk avec une petite grammaire repère un « philippe » probable ; on retranscrit alors avec le modèle
 * complet les 3 s d'avant et 1,5 s d'après. L'assistant ne s'ouvre que si cette retranscription contient bien le mot.
 * Chaque détection (déclenchée ou non) est notée avec ce qui a été entendu (réglages et journal).
 */
class WakeWordService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val handler = Handler(Looper.getMainLooper())
    private var model: Model? = null
    @Volatile private var thread: Thread? = null
    @Volatile private var listening = false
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
                model = kotlinx.coroutines.withContext(Dispatchers.IO) { Model(dir.path) }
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

    private val tick = object : Runnable {
        override fun run() {
            wake()
            handler.postDelayed(this, 1000)
        }
    }

    /** Reprend l'écoute si rien ne l'empêche. */
    fun wake() = handler.post {
        val m = model ?: return@post
        if (thread != null || WakeWord.blocked || SystemClock.elapsedRealtime() < pausedUntil) return@post
        listening = true
        thread = Thread({ listen(m) }, "ho-filipe").also { it.start() }
        WakeWord.state = "À l'écoute de « Ho Filipe »"
        notify("À l'écoute de « Ho Filipe »")
    }

    /** Libère le micro tout de suite (l'appli enregistre ou parle) : attend la fin de l'écoute, 1 s au plus. */
    fun pauseNow(wait: Boolean = true) {
        val t = thread ?: return
        listening = false
        // L'enregistrement de l'appli attend que le micro soit rendu ; pas le fil principal (voix).
        if (wait && Thread.currentThread() !== t && Looper.myLooper() != Looper.getMainLooper()) runCatching { t.join(1000) }
        thread = null
        WakeWord.state = "En pause (l'assistant écoute ou parle)"
    }

    @SuppressLint("MissingPermission")
    private fun listen(m: Model) {
        val me = Thread.currentThread()
        val rate = 16000
        val chunk = 3200  // 100 ms
        val rec = runCatching {
            AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO,
                    AudioFormat.ENCODING_PCM_16BIT), chunk * 4))
        }.getOrNull()
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
            Journal.log("mot d'éveil : micro indisponible")
            WakeWord.state = "Micro indisponible"
            rec?.release()
            handler.post { if (thread === me) thread = null; pausedUntil = SystemClock.elapsedRealtime() + 3000 }
            return
        }
        val spot = Recognizer(m, rate.toFloat(), GRAMMAR)
        val before = ArrayDeque<ByteArray>()  // les 3 dernières secondes
        try {
            rec.startRecording()
            while (listening) {
                val buf = ByteArray(chunk)
                val n = rec.read(buf, 0, chunk)
                if (n <= 0) continue
                val piece = if (n == chunk) buf else buf.copyOf(n)
                before.addLast(piece)
                while (before.size > BEFORE_CHUNKS) before.removeFirst()
                val final = spot.acceptWaveForm(piece, piece.size)
                val text = runCatching {
                    if (final) JSONObject(spot.result).optString("text") else JSONObject(spot.partialResult).optString("partial")
                }.getOrDefault("")
                if (!text.contains("philippe")) continue
                // Candidat : on garde encore 1,5 s, puis on retranscrit le tout avec le modèle complet.
                val after = mutableListOf<ByteArray>()
                while (listening && after.size < AFTER_CHUNKS) {
                    val b = ByteArray(chunk)
                    val k = rec.read(b, 0, chunk)
                    if (k > 0) after += if (k == chunk) b else b.copyOf(k)
                }
                val audio = (before + after)
                before.clear()
                spot.reset()
                verify(m, audio, rate)
            }
        } catch (e: Throwable) {
            Journal.log("mot d'éveil : erreur d'écoute $e")
            handler.post { pausedUntil = SystemClock.elapsedRealtime() + 3000 }
        } finally {
            runCatching { rec.stop() }
            rec.release()
            spot.close()
            handler.post { if (thread === me) thread = null }
        }
    }

    /** Retranscrit le passage (avant + après) ; ouvre l'assistant si le mot y est vraiment. Note tout ce qui est entendu. */
    private fun verify(m: Model, audio: List<ByteArray>, rate: Int) {
        val full = Recognizer(m, rate.toFloat())
        val heard = try {
            audio.forEach { full.acceptWaveForm(it, it.size) }
            JSONObject(full.finalResult).optString("text").trim()
        } catch (e: Throwable) { "" } finally { full.close() }
        val plain = java.text.Normalizer.normalize(heard.lowercase(), java.text.Normalizer.Form.NFD).replace(Regex("\\p{M}+"), "")
        val ok = CONFIRM.containsMatchIn(plain)
        WakeWord.noteDetection(heard, ok)
        Journal.log("mot d'éveil ${if (ok) "confirmé" else "ignoré"} : « $heard »")
        if (!ok) return
        val now = SystemClock.elapsedRealtime()
        if (now - lastHit < 3000) return
        lastHit = now
        handler.post { trigger() }
    }

    private fun trigger() {
        listening = false  // le fil d'écoute s'arrête et libère le micro
        pausedUntil = SystemClock.elapsedRealtime() + 8000  // le temps que la fenêtre s'ouvre et prenne le micro
        runCatching { ToneGenerator(AudioManager.STREAM_MUSIC, 80).startTone(ToneGenerator.TONE_PROP_ACK, 150) }
        if (WakeWord.windowVisible) {
            WakeWord.heard.tryEmit(Unit)
            return
        }
        val assist = AssistService.instance
        val shown = assist != null && runCatching {
            // Comme l'appui long : Android joint la capture de l'écran (si « Utiliser une capture d'écran » est activé).
            assist.showSession(Bundle(), android.service.voice.VoiceInteractionSession.SHOW_WITH_ASSIST or
                android.service.voice.VoiceInteractionSession.SHOW_WITH_SCREENSHOT)
        }.isSuccess
        if (!shown) {
            Journal.log("mot d'éveil : session d'assistant impossible, ouverture directe du panneau")
            openDirectly()
            return
        }
        // Android peut accepter la demande sans rien ouvrir (session refusée, téléphone qui traîne) : si le panneau
        // n'est toujours pas à l'écran, on l'ouvre nous-mêmes (sans capture d'écran), pour que le micro apparaisse.
        val asked = SystemClock.elapsedRealtime()
        handler.postDelayed({
            // Déjà apparu (même refermé depuis) : rien à faire. Écran éteint : rien à montrer.
            if (WakeWord.windowStartedAt < asked && getSystemService(android.os.PowerManager::class.java).isInteractive) {
                Journal.log("mot d'éveil : panneau toujours absent après la session, ouverture directe")
                openDirectly()
            }
        }, OPEN_CHECK_MS)
    }

    /**
     * Ouvre le panneau (micro du panneau épuré ou panneau complet, selon les réglages) par-dessus l'appli en cours.
     * Permis en arrière-plan parce que le service d'assistant de l'appli est lié par Android.
     */
    private fun openDirectly() {
        val ok = runCatching {
            startActivity(Intent(this, AssistActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP))
        }.onFailure { Journal.log("mot d'éveil : ouverture directe refusée ($it)") }.isSuccess
        if (!ok) notify("« Ho Filipe » entendu : touche pour ouvrir l'assistant")
    }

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
        private const val BEFORE_CHUNKS = 30  // 3 s
        private const val AFTER_CHUNKS = 15   // 1,5 s
        /** Délai laissé à la session d'assistant pour ouvrir le panneau avant de l'ouvrir nous-mêmes. */
        private const val OPEN_CHECK_MS = 2500L
        // Premier étage : seuls ces mots existent pour Vosk ; tout le reste devient [unk].
        private const val GRAMMAR = "[\"oh philippe\", \"philippe\", \"[unk]\"]"
        // Second étage : la retranscription libre doit contenir le prénom (orthographes possibles).
        private val CONFIRM = Regex("\\b(ph|f)il+ip+e?s?\\b")
    }
}

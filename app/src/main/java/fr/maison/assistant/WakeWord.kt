package fr.maison.assistant

import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.content.ContextCompat
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.ZipInputStream

/**
 * « Ho Filipe » : mot d'éveil reconnu sur le téléphone par Vosk (hors ligne, rien n'est envoyé tant qu'il n'est pas
 * entendu). Actif en mode navigation (par défaut), ou en permanence avec l'interrupteur des réglages ou à la voix.
 * L'écoute se met en pause pendant que l'appli enregistre ou parle (micro libre, pas de déclenchement par la voix).
 */
object WakeWord {
    const val MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-fr-0.22.zip"
    private const val MODEL_DIR = "vosk-fr"

    private val mic = AtomicInteger()
    private val voice = AtomicInteger()

    /** Mot entendu alors que la fenêtre de l'assistant est déjà ouverte : elle lance l'écoute. */
    val heard = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
    @Volatile var windowVisible = false
    /** Dernière apparition de la fenêtre de l'assistant (SystemClock.elapsedRealtime). */
    @Volatile var windowStartedAt = 0L
    /** L'appli plein écran est au premier plan (le micro n'enregistre pas en arrière-plan). */
    @Volatile var appVisible = false

    /** État affiché dans les réglages : « À l'écoute », « Téléchargement du modèle 35 % »… */
    var state by mutableStateOf("")
    var running by mutableStateOf(false)

    /** Dernières détections (les plus récentes d'abord) : heure, ce qui a été entendu, déclenché ou non. */
    val detections = androidx.compose.runtime.mutableStateListOf<String>()

    fun noteDetection(heard: String, triggered: Boolean) {
        val time = java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.FRANCE).format(java.util.Date())
        val line = "$time ${if (triggered) "✓" else "✗"} « ${heard.ifBlank { "(rien de clair)" }} »"
        android.os.Handler(android.os.Looper.getMainLooper()).post {
            detections.add(0, line)
            while (detections.size > 20) detections.removeAt(detections.lastIndex)
        }
    }

    /** Coupé à la voix pendant le mode navigation (sinon le mode navigation l'active d'office). */
    private var offInNav = false

    @Volatile internal var service: WakeWordService? = null

    val blocked get() = mic.get() > 0 || voice.get() > 0

    fun micStart() { mic.incrementAndGet(); service?.pauseNow() }
    fun micEnd() { mic.decrementAndGet(); service?.wake() }
    fun voiceStart() { voice.incrementAndGet(); service?.pauseNow(wait = false) }
    fun voiceEnd() { voice.decrementAndGet(); service?.wake() }

    fun wanted(context: Context) = Prefs(context).let { it.wakeWord || (NavMode.active && it.navWakeWord && !offInNav) }

    /** Démarre ou arrête le service selon les réglages et le mode navigation. À appeler appli au premier plan. */
    fun refresh(context: Context) {
        val app = context.applicationContext
        val intent = Intent(app, WakeWordService::class.java)
        if (wanted(app)) {
            if (!PhoneActions.has(app, android.Manifest.permission.RECORD_AUDIO)) {
                state = "Micro non autorisé"
                return
            }
            runCatching { ContextCompat.startForegroundService(app, intent) }
                .onFailure { state = "Écoute impossible : ${it.message}"; Journal.log("mot d'éveil : démarrage refusé ($it)") }
        } else app.stopService(intent)
    }

    /** Interrupteur des réglages ou commande vocale. Renvoie (texte pour le modèle, statut affiché). */
    fun setEnabled(context: Context, on: Boolean): Pair<String, String> {
        val prefs = Prefs(context)
        prefs.wakeWord = on
        offInNav = !on && NavMode.active
        refresh(context)
        return if (on) "Écoute de « Ho Filipe » activée." to "🎙 « Ho Filipe » activé"
        else "Écoute de « Ho Filipe » coupée." to "🎙 « Ho Filipe » coupé"
    }

    fun navChanged(context: Context) {
        if (!NavMode.active) offInNav = false
        refresh(context)
    }

    fun modelReady(context: Context) = File(context.filesDir, "$MODEL_DIR/ok").exists()

    /** Télécharge et décompresse le modèle français (une fois). Renvoie son dossier. */
    suspend fun ensureModel(context: Context): File = withContext(Dispatchers.IO) {
        val dir = File(context.filesDir, MODEL_DIR)
        if (File(dir, "ok").exists()) return@withContext dir
        dir.deleteRecursively()
        dir.mkdirs()
        val zip = File(context.cacheDir, "vosk-fr.zip")
        val client = OkHttpClient.Builder().readTimeout(60, TimeUnit.SECONDS).build()
        Journal.log("mot d'éveil : téléchargement du modèle")
        client.newCall(Request.Builder().url(MODEL_URL).build()).execute().use { r ->
            if (!r.isSuccessful) error("téléchargement du modèle refusé (${r.code})")
            val body = r.body ?: error("modèle vide")
            val total = body.contentLength()
            body.byteStream().use { input ->
                zip.outputStream().use { out ->
                    val buf = ByteArray(64 * 1024)
                    var done = 0L
                    var shown = -1
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        done += n
                        val pct = if (total > 0) (done * 100 / total).toInt() else -1
                        if (pct != shown) { shown = pct; state = "Téléchargement du modèle${if (pct >= 0) " $pct %" else "…"}" }
                    }
                }
            }
        }
        state = "Installation du modèle…"
        // Le zip contient un dossier racine (vosk-model-small-fr-0.22/…) : on le retire.
        ZipInputStream(zip.inputStream().buffered()).use { z ->
            while (true) {
                val e = z.nextEntry ?: break
                val rel = e.name.substringAfter('/', "")
                if (rel.isEmpty() || rel.contains("..")) continue
                val f = File(dir, rel)
                if (e.isDirectory) f.mkdirs() else { f.parentFile?.mkdirs(); f.outputStream().use { z.copyTo(it) } }
            }
        }
        zip.delete()
        File(dir, "ok").writeText(MODEL_URL)
        Journal.log("mot d'éveil : modèle installé")
        dir
    }
}

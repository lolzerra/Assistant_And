package fr.maison.assistant

import android.content.Context
import android.os.SystemClock
import android.widget.Toast
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Réels, photos et carrousels Instagram partagés à Fillipe : le site récupère le contenu à partir du lien, l'utilisateur continue ce qu'il fait
 * et la réponse arrive en notification. Pour un réel privé, il reste la vidéo partagée depuis la galerie, ou « à l'écran » :
 * Fillipe le regarde avec le contrôle du téléphone (images, auteur, légende ; pas le son).
 */
object Reels {
    const val INSTAGRAM = "com.instagram.android"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val oneAtATime = Mutex()

    enum class Step { SENT, SEEN, WRITING, FAILED }

    /** Réel en route, affiché tout de suite dans la conversation : envoyé → vu → en train d'écrire. */
    class Pending(val text: String) {
        var step by mutableStateOf(Step.SENT)
        var media by mutableStateOf<List<Int>>(emptyList())  // photos (> 0) et vidéos (< 0), une fois reçues par le site
        var author by mutableStateOf("")
        var error by mutableStateOf("")
        /** Réponse enregistrée : disparaît dès que la conversation est rechargée. */
        var done = false
    }

    val pending = mutableStateListOf<Pending>()
    private const val MIN_TYPING_MS = 1200L  // les réponses sont si rapides que les points ne se verraient pas

    /** Change à chaque réponse reçue. */
    val updated = MutableStateFlow(0)

    fun isInstagram(text: String) = Regex("""https?://(www\.)?(instagram\.com|instagr\.am)/""").containsMatchIn(text)

    /** Lien sans les paramètres de suivi (igsh=…). */
    fun link(text: String): String = Regex("""https?://\S+""").find(text)?.value?.let { if (isInstagram(it)) it.substringBefore('?') else it }.orEmpty()

    private fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    /** Réel public, par son lien. */
    fun link(context: Context, link: String, caption: String) = launch(context, message(caption, link)) { api ->
        toast(context, "✓ Envoyé à Fillipe")
        api.reelLink(link)
    }

    /** Réel à l'écran : à appeler juste avant de fermer la fenêtre de partage, Instagram revient alors dessous. */
    fun watch(context: Context, link: String, caption: String, seconds: Int) = launch(context, message(caption, link)) { api ->
        toast(context, "👀 Fillipe regarde $seconds s : laisse le réel à l'écran")
        val (shots, texts) = ControlService.watch(INSTAGRAM, seconds) ?: throw ApiError("contrôle du téléphone non activé")
        Journal.log("réel : ${shots.size} captures en $seconds s")
        if (shots.size < 2) throw ApiError("je n'ai pas pu voir le réel à l'écran")
        toast(context, "✓ C'est vu, il réfléchit…")
        val zip = File.createTempFile("reel", ".zip", context.cacheDir)
        try {
            withContext(Dispatchers.IO) {
                ZipOutputStream(zip.outputStream().buffered()).use { z ->
                    shots.forEach { (ms, jpg) -> z.putNextEntry(ZipEntry("$ms.jpg")); z.write(jpg); z.closeEntry() }
                }
            }
            api.reel(zip, true, texts)
        } finally {
            zip.delete()
        }
    }

    /** Vidéo déjà copiée dans le cache (l'autorisation de lecture s'arrête avec la fenêtre de partage). */
    fun video(context: Context, file: File, caption: String) = launch(context, message(caption, "")) { api ->
        toast(context, "✓ Vidéo envoyée à Fillipe")
        try {
            api.reel(file, false, "")
        } finally {
            file.delete()
        }
    }

    private fun message(caption: String, link: String) =
        listOf(HEAD, caption.trim(), link).filter { it.isNotBlank() }.joinToString("\n")

    private const val HEAD = "🎬 Réel Instagram"
    private const val HEAD_PHOTO = "📷 Photo Instagram"
    private const val HEAD_CAROUSEL = "🖼️ Carrousel Instagram"
    private val heads = listOf(HEAD, HEAD_PHOTO, HEAD_CAROUSEL)

    fun isReel(text: String) = heads.any { text.startsWith(it) }

    /** Le type n'est connu qu'une fois la publication reçue par le site. */
    private fun headed(text: String, media: List<Int>) = when {
        media.size > 1 -> HEAD_CAROUSEL
        media.single() > 0 -> HEAD_PHOTO
        else -> HEAD
    } + text.removePrefix(HEAD)

    /** Message d'un réel → (petit mot, lien) ; l'un et l'autre peuvent être vides. */
    fun parse(text: String): Pair<String, String> {
        val lines = text.removePrefix(heads.firstOrNull { text.startsWith(it) }.orEmpty()).trim().lines()
        val link = lines.last().trim().takeIf { isInstagram(it) && !it.contains(' ') }.orEmpty()
        return (if (link.isEmpty()) lines else lines.dropLast(1)).joinToString("\n").trim() to link
    }

    private fun launch(context: Context, text: String, prepare: suspend (Api) -> Api.Reel) {
        val app = context.applicationContext
        val item = Pending(text).also { pending.add(it) }
        scope.launch {
            val prefs = Prefs(app)
            val api = Api(prefs)
            var cid = 0
            runCatching {
                val reel = prepare(api)
                item.author = reel.author
                item.media = reel.media
                oneAtATime.withLock {
                    cid = api.instagram()
                    prefs.instagram = cid
                    val body = JSONObject().put("content", headed(text, reel.media)).put("attachments", reel.ids).put("model", prefs.model)
                        .put("think_level", if (prefs.think) 2 else 0).put("web", prefs.web).put("label", "Assistant")
                        .put("instructions", prefs.instructions)
                    var reply = ""
                    var typing = 0L
                    item.step = Step.SEEN
                    api.send(cid, body).collect { ev ->
                        when {
                            ev.has("content") -> {
                                if (typing == 0L) { typing = SystemClock.elapsedRealtime(); item.step = Step.WRITING }
                                reply += ev.getString("content")
                            }
                            ev.has("content_reset") -> reply = ev.getString("content_reset")
                            // Rien ne s'exécute sur le téléphone pendant une réaction : un réel ne doit rien pouvoir déclencher.
                            ev.has("phone_query") -> runCatching {
                                api.phoneResult(ev.getJSONObject("phone_query").getString("id"),
                                    "Erreur : outils du téléphone indisponibles pour une publication. Réagis simplement à ce que tu vois.")
                            }
                            ev.has("error") -> throw ApiError(ev.getString("error"))
                        }
                    }
                    if (typing > 0) delay((MIN_TYPING_MS - (SystemClock.elapsedRealtime() - typing)).coerceAtLeast(0))
                    reply.trim()
                }
            }.onSuccess { reply ->
                Journal.log("réel : réponse reçue (${reply.length} caractères)")
                item.done = true
                // Conversation déjà sous les yeux : la réponse s'y affiche, pas besoin de notification.
                if (!(WakeWord.appVisible && prefs.conversation == cid)) AlertReceiver.show(app, cid, "🎬 Fillipe", reply.ifBlank { "J'ai vu ta publication, mais je n'ai rien trouvé à dire." })
            }.onFailure {
                Journal.log("réel : échec ${it.javaClass.simpleName} ${it.message}")
                item.error = it.message ?: "Le site n'a pas répondu"
                item.step = Step.FAILED
                AlertReceiver.show(app, cid, "🎬 Publication non envoyée", it.message ?: "Le site n'a pas répondu")
            }
            updated.value++
        }
    }
}

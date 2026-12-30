package fr.maison.assistant

import android.content.Context
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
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
 * Réels Instagram partagés à Fillipe : le site récupère la vidéo à partir du lien, l'utilisateur continue ce qu'il fait
 * et la réponse arrive en notification. Pour un réel privé, il reste la vidéo partagée depuis la galerie, ou « à l'écran » :
 * Fillipe le regarde avec le contrôle du téléphone (images, auteur, légende ; pas le son).
 */
object Reels {
    const val INSTAGRAM = "com.instagram.android"
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val oneAtATime = Mutex()
    /** Change à chaque réponse reçue. */
    val updated = MutableStateFlow(0)

    fun isInstagram(text: String) = Regex("""https?://(www\.)?(instagram\.com|instagr\.am)/""").containsMatchIn(text)

    /** Lien sans les paramètres de suivi (igsh=…). */
    fun link(text: String): String = Regex("""https?://\S+""").find(text)?.value?.let { if (isInstagram(it)) it.substringBefore('?') else it }.orEmpty()

    private fun toast(context: Context, text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()

    /** Réel public, par son lien. */
    fun link(context: Context, link: String, caption: String) = launch(context) { api, _ ->
        toast(context, "✓ Envoyé à Fillipe")
        api.reelLink(link) to message(caption, link)
    }

    /** Réel à l'écran : à appeler juste avant de fermer la fenêtre de partage, Instagram revient alors dessous. */
    fun watch(context: Context, link: String, caption: String, seconds: Int) = launch(context) { api, _ ->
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
            api.reel(zip, true, texts) to message(caption, link)
        } finally {
            zip.delete()
        }
    }

    /** Vidéo déjà copiée dans le cache (l'autorisation de lecture s'arrête avec la fenêtre de partage). */
    fun video(context: Context, file: File, caption: String) = launch(context) { api, _ ->
        toast(context, "✓ Vidéo envoyée à Fillipe")
        try {
            api.reel(file, false, "") to message(caption, "")
        } finally {
            file.delete()
        }
    }

    private fun message(caption: String, link: String) =
        listOf(HEAD, caption.trim(), link).filter { it.isNotBlank() }.joinToString("\n")

    private const val HEAD = "🎬 Réel Instagram"

    fun isReel(text: String) = text.startsWith(HEAD)

    /** Message d'un réel → (petit mot, lien) ; l'un et l'autre peuvent être vides. */
    fun parse(text: String): Pair<String, String> {
        val lines = text.removePrefix(HEAD).trim().lines()
        val link = lines.last().trim().takeIf { isInstagram(it) && !it.contains(' ') }.orEmpty()
        return (if (link.isEmpty()) lines else lines.dropLast(1)).joinToString("\n").trim() to link
    }

    private fun launch(context: Context, prepare: suspend (Api, Prefs) -> Pair<org.json.JSONArray, String>) {
        val app = context.applicationContext
        scope.launch {
            val prefs = Prefs(app)
            val api = Api(prefs)
            var cid = 0
            runCatching {
                val (ids, text) = prepare(api, prefs)
                oneAtATime.withLock {
                    cid = api.instagram()
                    prefs.instagram = cid
                    val body = JSONObject().put("content", text).put("attachments", ids).put("model", prefs.model)
                        .put("think_level", if (prefs.think) 2 else 0).put("web", prefs.web).put("label", "Assistant")
                        .put("instructions", prefs.instructions)
                    var reply = ""
                    api.send(cid, body).collect { ev ->
                        when {
                            ev.has("content") -> reply += ev.getString("content")
                            ev.has("content_reset") -> reply = ev.getString("content_reset")
                            // Rien ne s'exécute sur le téléphone pendant une réaction : un réel ne doit rien pouvoir déclencher.
                            ev.has("phone_query") -> runCatching {
                                api.phoneResult(ev.getJSONObject("phone_query").getString("id"),
                                    "Erreur : outils du téléphone indisponibles pour un réel. Réagis simplement à la vidéo.")
                            }
                            ev.has("error") -> throw ApiError(ev.getString("error"))
                        }
                    }
                    reply.trim()
                }
            }.onSuccess { reply ->
                Journal.log("réel : réponse reçue (${reply.length} caractères)")
                AlertReceiver.show(app, cid, "🎬 Fillipe", reply.ifBlank { "J'ai vu ton réel, mais je n'ai rien trouvé à dire." })
            }.onFailure {
                Journal.log("réel : échec ${it.javaClass.simpleName} ${it.message}")
                AlertReceiver.show(app, cid, "🎬 Réel non envoyé", it.message ?: "Le site n'a pas répondu")
            }
            updated.value++
        }
    }
}

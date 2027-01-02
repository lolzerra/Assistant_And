package fr.maison.assistant

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.asRequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import okio.source
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

class ApiError(message: String) : IOException(message)

/** Client du site Chat IA : mêmes routes que la page web, avec le jeton de l'appli. */
class Api(private val prefs: Prefs) {
    private val http = OkHttpClient.Builder()
        .connectTimeout(10, TimeUnit.SECONDS)
        .readTimeout(0, TimeUnit.SECONDS) // les réponses arrivent en flux, parfois après une longue réflexion
        .writeTimeout(60, TimeUnit.SECONDS)
        .build()
    private val json = "application/json; charset=utf-8".toMediaType()

    private fun request(path: String): Request.Builder =
        Request.Builder().url(prefs.server + path).header("Authorization", "Bearer ${prefs.token}")

    private fun Response.checked(): Response {
        if (isSuccessful) return this
        val text = body?.string().orEmpty()
        val detail = runCatching { JSONObject(text).optString("detail") }.getOrNull()?.takeIf { it.isNotBlank() }
        close()
        throw ApiError(
            when (code) {
                401 -> "Non connecté : reconnecte-toi dans les réglages"
                else -> detail ?: "Erreur $code"
            }
        )
    }

    private suspend fun call(req: Request): String = withContext(Dispatchers.IO) {
        http.newCall(req).execute().checked().use { it.body?.string().orEmpty() }
    }

    suspend fun login(username: String, password: String): String {
        val body = JSONObject().put("username", username).put("password", password).put("device", android.os.Build.MODEL)
        val res = call(Request.Builder().url(prefs.server + "/api/app/login").post(body.toString().toRequestBody(json)).build())
        return JSONObject(res).getString("token")
    }

    suspend fun logout() {
        runCatching { call(request("/api/app/token").delete().build()) }
    }

    suspend fun newConversation(model: String): Int {
        val res = call(request("/api/conversations").post(JSONObject().put("model", model).toString().toRequestBody(json)).build())
        return JSONObject(res).getInt("id")
    }

    /** where : « appli » (seulement dans l'appli), « site » (aussi sur le site), « aucun » (retirer de la liste). */
    suspend fun save(conversation: Int, where: String) {
        call(request("/api/conversations/$conversation/save").post(JSONObject().put("where", where).toString().toRequestBody(json)).build())
    }

    data class Saved(val id: Int, val title: String, val updated: Long, val site: Boolean, val count: Int,
                     val model: String = "", val type: String = "")

    /** Onglet « Globales » : toutes les conversations du compte (site et appli), filtrées par titre. */
    suspend fun allConversations(q: String = ""): List<Saved> {
        val arr = JSONArray(call(request("/api/app/conversations?q=" + URLEncoder.encode(q, "UTF-8")).get().build()))
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Saved(o.getInt("id"), o.optString("title"), (o.optDouble("updated_at", 0.0) * 1000).toLong(), o.optBoolean("site"),
                o.optInt("n"), if (o.isNull("model")) "" else o.optString("model"), o.optString("type"))
        }
    }

    suspend fun saved(): List<Saved> {
        val arr = JSONArray(call(request("/api/app/saved").get().build()))
        return List(arr.length()) { i ->
            val o = arr.getJSONObject(i)
            Saved(o.getInt("id"), o.optString("title"), (o.optDouble("updated_at", 0.0) * 1000).toLong(), o.optBoolean("site"), o.optInt("n"))
        }
    }

    // ---------- Mémoire ----------

    data class Memory(val id: Int, val title: String, val text: String, val updated: Long, val uses: Int)

    /** Souvenirs (tous, ou ceux qui contiennent les mots de q) et état de l'interrupteur. */
    suspend fun memory(q: String = ""): Pair<Boolean, List<Memory>> {
        val o = JSONObject(call(request("/api/memory?q=" + URLEncoder.encode(q, "UTF-8")).get().build()))
        val arr = o.getJSONArray("memories")
        return o.optBoolean("enabled", true) to List(arr.length()) { i ->
            val m = arr.getJSONObject(i)
            Memory(m.getInt("id"), m.optString("titre"), m.getString("texte"), (m.optDouble("modifie", 0.0) * 1000).toLong(),
                m.optInt("utilisations"))
        }
    }

    data class ControlTip(val id: Int, val app: String, val title: String, val tip: String, val created: Long)

    /** Mémoire de contrôle : astuces notées par l'assistant quand il pilote le téléphone, par appli. */
    suspend fun controlTips(): List<ControlTip> {
        val arr = JSONObject(call(request("/api/control_tips").get().build())).getJSONArray("tips")
        return List(arr.length()) { i ->
            val t = arr.getJSONObject(i)
            ControlTip(t.getInt("id"), t.optString("app"), t.optString("title"), t.getString("tip"),
                (t.optDouble("created_at", 0.0) * 1000).toLong())
        }
    }

    /** Astuce ajoutée à la main : appli (nom et paquet), titre facultatif, description. */
    suspend fun controlTipAdd(pkg: String, app: String, title: String, text: String) {
        val body = JSONObject().put("package", pkg).put("app", app).put("titre", title).put("texte", text)
        call(request("/api/control_tips").post(body.toString().toRequestBody(json)).build())
    }

    suspend fun controlTipDelete(id: Int) {
        call(request("/api/control_tips/$id").delete().build())
    }

    data class DictationFix(val id: Int, val heard: String, val wanted: String)

    /** Corrections de dictée (communes avec le site) : le serveur les applique au texte transcrit. */
    suspend fun dictationFixes(): List<DictationFix> {
        val arr = JSONObject(call(request("/api/dictation_fixes").get().build())).getJSONArray("corrections")
        return List(arr.length()) { i ->
            val f = arr.getJSONObject(i)
            DictationFix(f.getInt("id"), f.getString("entendu"), f.getString("voulu"))
        }
    }

    /** heard : une ou plusieurs écritures, séparées par des virgules. */
    suspend fun dictationFixAdd(heard: String, wanted: String) {
        val body = JSONObject().put("entendu", heard).put("voulu", wanted)
        call(request("/api/dictation_fixes").post(body.toString().toRequestBody(json)).build())
    }

    suspend fun dictationFixDelete(id: Int) {
        call(request("/api/dictation_fixes/$id").delete().build())
    }

    /** Titre vide : le serveur en tire un de la description. */
    suspend fun memoryAdd(title: String, text: String) {
        val body = JSONObject().put("texte", text).apply { if (title.isNotBlank()) put("titre", title) }
        call(request("/api/memory").post(body.toString().toRequestBody(json)).build())
    }

    suspend fun memoryEdit(id: Int, title: String, text: String) {
        val body = JSONObject().put("texte", text).put("titre", title)
        call(request("/api/memory/$id").put(body.toString().toRequestBody(json)).build())
    }

    suspend fun memoryDelete(id: Int) {
        call(request("/api/memory/$id").delete().build())
    }

    suspend fun memoryEnabled(on: Boolean) {
        call(request("/api/memory_settings").put(JSONObject().put("enabled", on).toString().toRequestBody(json)).build())
    }

    /** Souvenir proposé par la relecture, en attente de validation. type : ajout, modif ou oubli. */
    data class Proposal(val id: Int, val type: String, val title: String, val text: String, val oldTitle: String, val oldText: String)

    suspend fun memoryProposals(): List<Proposal> {
        val arr = JSONObject(call(request("/api/memory/proposals").get().build())).getJSONArray("proposals")
        return List(arr.length()) { i ->
            val p = arr.getJSONObject(i)
            fun str(k: String) = if (p.isNull(k)) "" else p.optString(k)
            Proposal(p.getInt("id"), str("type"), str("titre"), str("texte"), str("ancien_titre"), str("ancien_texte"))
        }
    }

    /** Valide ou refuse ; renvoie l'état final (accepted, refused). */
    suspend fun memoryDecide(id: Int, accept: Boolean): String {
        val body = JSONObject().put("accept", accept).toString().toRequestBody(json)
        return JSONObject(call(request("/api/memory/proposals/$id").post(body).build())).optString("state")
    }

    /** Relecture mémoire d'un échange : null tant qu'elle tourne, sinon ce qui a changé. */
    suspend fun memoryReview(id: Int): JSONObject? {
        val o = JSONObject(call(request("/api/memory/review/$id").get().build()))
        return if (o.optString("state") == "pending") null else o
    }

    data class Past(val role: String, val text: String, val images: List<Int>, val model: String = "", val author: String = "",
                    val docs: List<String> = emptyList())

    /** Messages d'une conversation, avec les identifiants de leurs images, pour réafficher la discussion en cours. */
    suspend fun messages(conversation: Int): List<Past> {
        val arr = JSONObject(call(request("/api/conversations/$conversation").get().build())).getJSONArray("messages")
        return List(arr.length()) { i ->
            val m = arr.getJSONObject(i)
            val atts = m.optJSONArray("attachments") ?: JSONArray()
            val images = (0 until atts.length()).map { atts.getJSONObject(it) }.mapNotNull {
                when (it.optString("kind")) { "image" -> it.getInt("id"); "video" -> -it.getInt("id"); else -> null }
            }
            Past(m.getString("role"), m.optString("content"), images, if (m.isNull("model")) "" else m.optString("model"), m.optString("reel_author"),
                (0 until atts.length()).map { atts.getJSONObject(it) }.filter { it.optString("kind") !in listOf("image", "video") }.map { it.optString("name") })
        }
    }

    /** Image d'une pièce jointe déjà envoyée (pour les miniatures de l'historique) ; id négatif : miniature d'une vidéo. */
    suspend fun image(id: Int): ByteArray = withContext(Dispatchers.IO) {
        http.newCall(request(if (id < 0) "/api/attachments/${-id}/thumb" else "/api/attachments/$id/image").get().build()).execute().checked().use { it.body!!.bytes() }
    }

    /** Envoie une image (JPEG) ; renvoie l'identifiant de la pièce jointe à passer au message. */
    suspend fun uploadImage(name: String, bytes: ByteArray): Int {
        val url = "/api/attachments?name=" + URLEncoder.encode(name, "UTF-8")
        val res = call(request(url).post(bytes.toRequestBody("image/jpeg".toMediaType())).build())
        return JSONObject(res).getInt("id")
    }

    /** Envoie un document tel quel (PDF, Word, Excel, texte) : le site en extrait le texte. */
    suspend fun uploadDocument(name: String, bytes: ByteArray): Int {
        val url = "/api/attachments?name=" + URLEncoder.encode(name, "UTF-8")
        return JSONObject(call(request(url).post(bytes.toRequestBody("application/octet-stream".toMediaType())).build())).getInt("id")
    }

    /** Envoie une vidéo en la lisant au fil de l'eau (elle peut peser des centaines de Mo) ; renvoie l'identifiant. */
    suspend fun uploadVideo(context: android.content.Context, name: String, uri: android.net.Uri,
                            side: Int = Videos.DEFAULT_SIDE, fps: Int = Videos.DEFAULT_FPS): Int {
        val cr = context.contentResolver
        val type = (cr.getType(uri) ?: "video/mp4").toMediaType()
        val length = Videos.size(context, uri)
        val body = object : okhttp3.RequestBody() {
            override fun contentType() = type
            override fun contentLength() = length
            override fun writeTo(sink: okio.BufferedSink) {
                cr.openInputStream(uri)!!.use { sink.writeAll(it.source()) }
            }
        }
        val url = "/api/attachments?name=" + URLEncoder.encode(name, "UTF-8") + "&side=$side&fps=$fps"
        return JSONObject(call(request(url).post(body).build())).getInt("id")
    }

    /** Conversation « Instagram » du compte (créée par le site au premier appel). */
    suspend fun instagram(): Int =
        JSONObject(call(request("/api/app/instagram?model=" + URLEncoder.encode(prefs.model, "UTF-8")).get().build())).getInt("id")

    /** Publication reçue par le site : pièces jointes à passer au message, compte qui l'a publiée, et ses éléments dans l'ordre
     *  (> 0 : photo, < 0 : vidéo, comme Past.images). */
    data class Reel(val ids: JSONArray, val author: String, val media: List<Int>)

    private fun reelOf(text: String) = JSONObject(text).let {
        val ids = it.getJSONArray("ids")
        val media = it.optJSONArray("media")
        Reel(ids, it.optString("author"), if (media != null) List(media.length()) { i -> media.getInt(i) } else listOf(-ids.getInt(0)))
    }

    /** Réel, photo ou carrousel public : le site récupère son contenu à partir du lien. */
    suspend fun reelLink(url: String): Reel = reelOf(call(request("/api/app/instagram/lien").post(JSONObject().put("url", url).toString().toRequestBody(json)).build()))

    /** Réel : fichier vidéo, ou zip de captures d'écran (frames). Renvoie les pièces jointes à passer au message. */
    suspend fun reel(file: java.io.File, frames: Boolean, screenText: String): Reel {
        val url = "/api/app/instagram/reel?frames=$frames&ecran=" + URLEncoder.encode(screenText.take(1500), "UTF-8")
        return reelOf(call(request(url).post(file.asRequestBody("application/octet-stream".toMediaType())).build()))
    }

    /** Résultat d'une action demandée pendant la réponse (le serveur l'attend pour continuer). */
    suspend fun phoneResult(id: String, result: String) {
        call(request("/api/phone/result/$id").post(JSONObject().put("result", result.take(30_000)).toString().toRequestBody(json)).build())
    }

    /** Préchauffage : le serveur fait lire d'avance au modèle ses consignes et ses outils. */
    suspend fun warm(model: String, web: Boolean, instructions: String, thinkLevel: Int) {
        call(request("/api/app/warm").post(JSONObject().put("model", model).put("web", web)
            .put("instructions", instructions).put("think_level", thinkLevel).toString().toRequestBody(json)).build())
    }

    /** Image trouvée par image_search, gardée par le site (chemin /api/web_images/….jpg). */
    suspend fun webImage(path: String): ByteArray = withContext(Dispatchers.IO) {
        http.newCall(request(path).get().build()).execute().checked().use { it.body!!.bytes() }
    }

    /** Image retouchée par Fillipe : chemin de l'original ; null si l'image n'a pas été retouchée. */
    suspend fun originalImage(path: String): String? =
        JSONObject(call(request("$path/original").get().build())).let { if (it.isNull("original")) null else it.getString("original") }

    // ---------- Génération d'images (même galerie que la page Images du site) ----------

    data class MyImage(val id: Int, val path: String, val title: String, val prompt: String, val format: String, val size: String,
                       val rich: Boolean)

    data class ImageJob(val running: Boolean, val status: String, val ratio: Float, val step: Int, val steps: Int,
                        val preview: ByteArray?, val error: String?, val left: Int)

    private fun job(o: JSONObject?): ImageJob? = o?.let {
        ImageJob(it.optBoolean("running"), it.optString("status"), it.optInt("w", 1).toFloat() / it.optInt("h", 1).coerceAtLeast(1),
            it.optInt("step"), it.optInt("steps", 8).coerceAtLeast(1),
            it.optString("data").substringAfter("base64,", "").takeIf { d -> d.isNotEmpty() }
                ?.let { d -> android.util.Base64.decode(d, android.util.Base64.DEFAULT) },
            it.optString("error").takeIf { e -> e.isNotBlank() }, it.optInt("seconds") - it.optInt("elapsed"))
    }

    /** Création en cours et images déjà créées (null si list = false : simple suivi de l'avancement). */
    suspend fun images(list: Boolean): Pair<ImageJob?, List<MyImage>?> {
        val o = JSONObject(call(request("/api/images?liste=" + if (list) 1 else 0).get().build()))
        val arr = o.optJSONArray("images")
        return job(o.optJSONObject("job")) to arr?.let { a ->
            List(a.length()) { i ->
                val m = a.getJSONObject(i)
                MyImage(m.getInt("id"), m.getString("image"), m.optString("titre"), m.optString("demande"), m.optString("format"),
                    m.optString("taille", "normale"), m.optInt("enrichir", 1) != 0)
            }
        }
    }

    data class ImageEstimate(val w: Int, val h: Int, val seconds: Int, val loading: Boolean, val queued: Boolean)

    /** format : « carre », « portrait », « paysage », « 16:9 » ou « 1920x1080 » ; size : petite, normale ou grande. */
    suspend fun imageEstimate(format: String, size: String): ImageEstimate {
        val o = JSONObject(call(request("/api/images/estimation?format=" + URLEncoder.encode(format, "UTF-8") + "&taille=$size").get().build()))
        return ImageEstimate(o.getInt("w"), o.getInt("h"), o.getInt("seconds"), o.optBoolean("chargement"), o.optBoolean("attente"))
    }

    suspend fun createImage(prompt: String, format: String, size: String, rich: Boolean): ImageJob? {
        val body = JSONObject().put("demande", prompt).put("format", format).put("taille", size).put("enrichir", rich)
        return job(JSONObject(call(request("/api/images").post(body.toString().toRequestBody(json)).build())).optJSONObject("job"))
    }

    suspend fun stopImage() { call(request("/api/images/job").delete().build()) }

    suspend fun deleteImage(id: Int) { call(request("/api/images/$id").delete().build()) }

    /** Page du graphique boursier n° id (outil courbe_bourse), avec ses données incluses. */
    suspend fun chartHtml(id: Int): String = call(request("/api/charts/$id").get().build())

    /** Clé qui signe les alertes du site (veille…) relayées par Home Assistant. */
    suspend fun alertKey(): String = JSONObject(call(request("/api/app/alert_key").get().build())).getString("key")

    suspend fun alertAck() {
        call(request("/api/app/alert_ack").post("".toRequestBody(json)).build())
    }

    /** Journal de diagnostic de l'appli. */
    suspend fun journal(text: String) {
        call(request("/api/app/journal").post(text.toRequestBody("text/plain; charset=utf-8".toMediaType())).build())
    }

    /** Dictée : un enregistrement WAV 16 kHz, transcrit par Whisper sur la carte 2. */
    suspend fun transcribe(wav: ByteArray): String {
        val res = call(request("/api/transcribe").post(wav.toRequestBody("audio/wav".toMediaType())).build())
        return JSONObject(res).optString("text")
    }

    /** Message et réponse en flux : un objet JSON par ligne (meta, thinking, content, tool, done, error…). */
    fun send(conversation: Int, body: JSONObject): Flow<JSONObject> = flow {
        val req = request("/api/conversations/$conversation/messages").post(body.toString().toRequestBody(json)).build()
        http.newCall(req).execute().checked().use { res ->
            val source = res.body!!.source()
            while (true) {
                val line = source.readUtf8Line() ?: break
                if (line.isNotBlank()) emit(JSONObject(line))
            }
        }
    }.flowOn(Dispatchers.IO)

    /** Texte d'une réponse → morceaux à dire (le serveur retire le code et la mise en forme). */
    suspend fun speechSegments(markdown: String): List<String> {
        val res = call(request("/api/speech/segments").post(JSONObject().put("text", markdown).toString().toRequestBody(json)).build())
        val arr: JSONArray = JSONObject(res).getJSONArray("segments")
        return List(arr.length()) { arr.getString(it) }
    }

    /** Un morceau de texte → WAV, par Piper sur le serveur. */
    suspend fun speechAudio(text: String): ByteArray = withContext(Dispatchers.IO) {
        val body = JSONObject().put("text", text).put("voice", prefs.voice)
        val req = request("/api/speech/audio").post(body.toString().toRequestBody(json)).build()
        http.newCall(req).execute().checked().use { it.body!!.bytes() }
    }
}

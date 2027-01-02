package fr.maison.assistant

import android.app.Application
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Image en cours de création : cadre noir, aperçu qui se précise, barre d'avancement (null = chargement). */
data class ImageGen(val note: String, val ratio: Float = 1f, val preview: ImageBitmap? = null, val progress: Float? = null)

data class Msg(
    val user: Boolean,
    val text: String,
    val steps: List<String> = emptyList(),
    val thumbs: List<ImageBitmap> = emptyList(),  // images envoyées depuis le téléphone
    val imageIds: List<Int> = emptyList(),       // images d'un message rechargé depuis le serveur
    val docs: List<String> = emptyList(),  // noms des documents joints (PDF, Word…)
    val author: String = "",  // réel Instagram : compte qui l'a publié
    val error: String? = null,
    val stats: String? = null,
    val pending: Boolean = false,
    val actions: List<PhoneAction> = emptyList(),  // réveil, appel, SMS… demandés par l'assistant
    val memory: String? = null,  // « 🧠 1 souvenir ajouté » : relecture mémoire après la réponse
    val phases: List<String> = emptyList(),  // avant le premier mot : outils, consigne, conversation… dans l'ordre
    val reading: String? = null,  // « 18 400 / 42 750 tokens lus » (llama.cpp) pendant l'étape en cours
    val started: Long = 0L,      // SystemClock.elapsedRealtime() à l'envoi, pour le compteur de secondes
    val gen: ImageGen? = null,  // image en cours de création (creer_image)
    val retry: Outgoing? = null,  // envoi ou réponse en échec : bouton « Réessayer »
)

/** Message parti, gardé pour pouvoir le renvoyer. [id] : le site reconnaît un nouvel essai et remplace l'ancien. */
class Outgoing(val text: String, val files: List<Attachment>, val note: String?, val fromVoice: Boolean,
               val web: Boolean = false,  // page partagée : la recherche web est permise même si le réglage est coupé
               val post: String? = null,  // publication Instagram : le site joint ses photos ou sa vidéo
               var toSite: Boolean = false,  // nouvelle conversation à montrer aussi sur le site
               val id: String = java.util.UUID.randomUUID().toString()) {
    var uploaded: List<Int>? = null  // pièces jointes déjà sur le site
}

/** Pièce jointe en attente : une image préparée (bytes), ou une vidéo lue directement depuis le téléphone (video). */
class Attachment(val label: String, val bytes: ByteArray, val video: Uri? = null, videoThumb: ImageBitmap? = null,
                 val source: Videos.Source? = null, val name: String? = null) {  // name : document (PDF, Word, texte…)
    val thumb: ImageBitmap? = if (video != null) videoThumb else if (name != null) null else Images.thumb(bytes)
    /** Vidéo : qualité (plus grand côté, px) et images par seconde lues par le modèle, réglables avant l'envoi. */
    var side by androidx.compose.runtime.mutableIntStateOf(Videos.DEFAULT_SIDE)
    var fps by androidx.compose.runtime.mutableIntStateOf(Videos.DEFAULT_FPS)
}

class ChatViewModel(app: Application) : AndroidViewModel(app) {
    val prefs = Prefs(app)
    val api = Api(prefs)
    private val recorder = Recorder()
    /** Niveau du micro (0 à 1) pour le visualiseur. */
    val micLevel = recorder.level
    val speaker = Speaker(app, api, viewModelScope)

    val messages = mutableStateListOf<Msg>()
    val attachments = mutableStateListOf<Attachment>()
    var input by mutableStateOf("")
    var busy by mutableStateOf(false)
        private set
    var recording by mutableStateOf(false)
        private set
    var transcribing by mutableStateOf(false)
        private set
    var notice by mutableStateOf<String?>(null)
    /** Conversation commencée avec un autre modèle que celui de l'appli (souvent sur le site) : avertissement permanent. */
    var modelWarning by mutableStateOf<String?>(null)
    private var sending: Job? = null
    /** Bulle du panneau épuré : la dictée part toujours, il n'y a pas de zone de saisie. */
    var alwaysSendDictation = false
    /** Conversation affichée ici ; l'autre fenêtre (appli ou assistant) peut en avoir changé entre-temps. */
    private var shown = 0

    init {
        loadConversation()
        // Un réel partagé vient de recevoir sa réponse : la conversation affichée se met à jour.
        viewModelScope.launch {
            Reels.updated.collect { if (it != 0 && !busy && prefs.conversation == prefs.instagram) loadConversation() }
        }
    }

    /** Conversation « Instagram » affichée (menu ⋮). */
    var inInstagram by mutableStateOf(prefs.conversation != 0 && prefs.conversation == prefs.instagram)
        private set

    private fun refreshInstagram() { inInstagram = prefs.conversation != 0 && prefs.conversation == prefs.instagram }

    fun toggleInstagram() {
        if (busy) { notice = "Attends la fin de la réponse"; return }
        if (inInstagram) { leaveInstagram(); return }
        viewModelScope.launch {
            runCatching { api.instagram() }
                .onSuccess { id ->
                    prefs.instagram = id
                    prefs.beforeInstagram = prefs.conversation
                    messages.clear()
                    openConversation(id)
                }
                .onFailure { notice = "Conversation Instagram indisponible : ${it.message}" }
        }
    }

    /** Retour à la conversation d'avant (ou à une nouvelle). */
    fun leaveInstagram() {
        val back = prefs.beforeInstagram.takeIf { it != prefs.instagram } ?: 0
        messages.clear()
        if (back == 0) newConversation() else openConversation(back)
    }

    fun uploadJournal() {
        if (prefs.loggedIn) viewModelScope.launch { Journal.upload(api) }
    }

    /** Affiche la conversation en cours si l'assistant en a ouvert une autre pendant ce temps. */
    /** Récupère la clé des alertes une fois connecté (et après une reconnexion, qui l'efface). */
    fun syncAlertKey() {
        if (!prefs.loggedIn || prefs.alertKey.isNotEmpty()) return
        viewModelScope.launch {
            runCatching { api.alertKey() }.onSuccess { prefs.alertKey = it; Journal.log("clé des alertes reçue") }
        }
    }

    fun syncConversation() {
        if (busy || prefs.conversation == shown) return
        if (prefs.conversation == 0) newConversation() else loadConversation()
    }

    private var loading: Job? = null

    fun loadConversation() {
        val cid = prefs.conversation
        if (!prefs.loggedIn || cid == 0) return
        loading = viewModelScope.launch {
            runCatching { api.messages(cid) }
                .onSuccess { list ->
                    if (prefs.conversation != cid) return@onSuccess // nouvelle conversation entre-temps
                    if (busy) return@onSuccess // un message vient de partir : la liste affichée est la bonne
                    shown = cid
                    refreshInstagram()
                    messages.clear()
                    list.forEach { m -> messages.add(Msg(user = m.role == "user", text = m.text, imageIds = m.images, docs = m.docs, author = m.author)) }
                    Reels.pending.removeAll { p -> p.done && list.any { m -> p.media.any { it in m.images } } }
                    checkModel(list.lastOrNull { it.role == "assistant" && it.model.isNotBlank() }?.model)
                }
                .onFailure {
                    // Supprimée sur le site : on repart de zéro. Simple panne de connexion : on garde la conversation.
                    if (it.message?.contains("introuvable") == true) prefs.conversation = 0
                    else notice = "Conversation non chargée : ${failure(it)}"
                }
        }
    }

    /** À l'ouverture : le serveur prépare le modèle pendant que l'utilisateur écrit ou parle. */
    fun warm() {
        if (!prefs.loggedIn) return
        viewModelScope.launch { runCatching { api.warm(prefs.model, prefs.web, prefs.instructions, if (prefs.think) 2 else 0) } }
    }

    /** Avertit si la conversation a été menée avec un autre modèle : la suite sera écrite par celui de l'appli. */
    fun checkModel(used: String?) {
        modelWarning = if (used.isNullOrBlank() || used == prefs.model) null
        else "⚠ Conversation menée avec $used : l'assistant continue avec ${prefs.model}, qui n'a pas forcément le même style ni les mêmes capacités."
    }

    fun newConversation() {
        modelWarning = null
        speaker.stop()
        prefs.conversation = 0
        refreshInstagram()
        shown = 0
        messages.clear()
        attachments.clear()
        notice = null
    }

    // ---------- Enregistrement, partage ----------

    /** Garde la conversation en cours dans l'appli (« appli ») ou aussi sur le site (« site »). */
    fun saveConversation(where: String) {
        val cid = prefs.conversation
        if (cid == 0 || messages.isEmpty()) {
            notice = "Rien à enregistrer pour l'instant"
            return
        }
        viewModelScope.launch {
            runCatching { api.save(cid, where) }
                .onSuccess {
                    val text = if (where == "site") "Conversation enregistrée ici et sur le site" else "Conversation enregistrée dans l'assistant"
                    android.widget.Toast.makeText(getApplication(), text, android.widget.Toast.LENGTH_SHORT).show()
                }
                .onFailure { notice = "Enregistrement impossible : ${it.message}" }
        }
    }

    suspend fun savedList(): List<Api.Saved> = api.saved()

    suspend fun allList(q: String = ""): List<Api.Saved> = api.allConversations(q)

    suspend fun forget(id: Int) = api.save(id, "aucun")

    fun openConversation(id: Int) {
        speaker.stop()
        attachments.clear()
        notice = null
        prefs.conversation = id
        refreshInstagram()
        shown = 0
        loadConversation()
    }

    /** Augmente à chaque partage reçu : ferme les réglages s'ils étaient ouverts. */
    var sharedCount by androidx.compose.runtime.mutableIntStateOf(0)
        private set

    /** « Partager → Fillipe » : ouvre la conversation choisie, puis y envoie le contenu. */
    fun openShared() {
        val s = Shared.take() ?: return
        sharedCount++
        viewModelScope.launch {
            if (busy) {
                notice = "Ton partage part dès que cette réponse est finie"
                androidx.compose.runtime.snapshotFlow { busy }.first { !it }
            }
            if (s.where == Shared.Where.EXISTING) {
                messages.clear()
                openConversation(s.conversation)
                while (true) { val job = loading; job?.join(); if (job === loading) break }  // un rechargement a pu suivre
                if (shown != s.conversation || busy) {
                    // Rien n'est perdu : le contenu attend dans la zone de saisie.
                    input = s.text
                    attachments.addAll(s.files)
                    notice = "Conversation non ouverte : ton partage est prêt, appuie sur Envoyer"
                    return@launch
                }
            } else newConversation()
            dispatch(Outgoing(s.text, s.files, null, false, web = s.web, post = s.post, toSite = s.where == Shared.Where.GLOBAL))
        }
    }

    /** La conversation telle qu'affichée, en texte simple, pour la fenêtre de partage. */
    fun transcript(): String = messages.filter { it.text.isNotBlank() }.joinToString("\n\n") { m ->
        (if (m.user) "Moi : " else "Assistant : ") + m.text.trim()
    }

    // ---------- Pièces jointes ----------

    fun attachUri(uri: Uri, label: String = "Photo") = viewModelScope.launch {
        val app = getApplication<Application>()
        if (Videos.isVideo(app, uri)) {
            runCatching { withContext(Dispatchers.IO) { Videos.check(app, uri) to Videos.source(app, uri) } }
                .onSuccess { (thumb, src) -> attachments.add(Attachment("Video", ByteArray(0), uri, thumb, src)) }
                .onFailure { notice = "Vidéo impossible à joindre : ${it.message}" }
            return@launch
        }
        runCatching { Images.fromUri(getApplication(), uri) }
            .onSuccess { attachments.add(Attachment(label, it)) }
            .onFailure { notice = "Image illisible : ${it.message}" }
    }

    fun attachFile(file: File, label: String) = viewModelScope.launch {
        runCatching { Images.fromFile(file) }
            .onSuccess { attachments.add(Attachment(label, it)) }
            .onFailure { notice = "Image illisible : ${it.message}" }
    }

    fun removeAttachment(a: Attachment) {
        attachments.remove(a)
    }

    // ---------- Dictée ----------

    private var micJob: kotlinx.coroutines.Job? = null
    /** Passage au clavier pendant la dictée : ce qui a été dit va dans la zone de texte, sans envoi. */
    private var holdDictation = false
    /** Dictée terminée par le bouton lecture du casque ou de la voiture : elle part, quel que soit le réglage d'envoi. */
    private var sendNow = false
    /** Bouton lecture/pause d'un appareil branché : active seulement pendant l'écoute (réglage de la rubrique Navigation). */
    private val mediaButton = DictationButton(app) {
        if (recording) {
            sendNow = true
            toggleRecording()
        }
    }

    fun dictationToKeyboard() {
        if (recording || transcribing) holdDictation = true
        if (recording) {
            recorder.stop()
            recording = false
        }
    }

    fun toggleRecording() {
        if (recording) {
            // Coupé tout de suite à l'écran ; ce qui a été dit part quand même à la transcription.
            recorder.stop()
            recording = false
            return
        }
        if (transcribing) {
            // Deuxième appui pendant la transcription : on abandonne.
            micJob?.cancel()
            return
        }
        speaker.stop()
        recording = true
        holdDictation = false
        sendNow = false
        recorder.arm()
        if (prefs.mediaButtonEndsDictation) mediaButton.start()
        val previous = micJob
        val micKey = Any()
        Focus.hold(getApplication(), micKey)  // la musique se met en pause pendant l'écoute
        micJob = viewModelScope.launch {
            try {
                previous?.join()  // l'enregistrement d'avant rend le micro
                val wav = recorder.record()
                if (micJob === coroutineContext[kotlinx.coroutines.Job]) {
                    recording = false
                    mediaButton.stop()  // le bouton revient tout de suite au lecteur de musique
                }
                if (!recorder.heardSpeech) {
                    notice = "Je n'ai rien entendu"
                    return@launch
                }
                transcribing = true
                val text = api.transcribe(wav).trim()
                if (text.isNotEmpty()) {
                    input = listOf(input.trim(), text).filter { it.isNotEmpty() }.joinToString(" ")
                    if ((prefs.sendAfterDictation || alwaysSendDictation || sendNow) && !holdDictation) send(fromVoice = true)
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                notice = "Dictée annulée"
            } catch (e: Exception) {
                notice = "Dictée impossible : ${e.message}"
            } finally {
                if (micJob === coroutineContext[kotlinx.coroutines.Job]) {
                    recording = false
                    mediaButton.stop()
                }
                transcribing = false
                Focus.release(getApplication(), micKey)
            }
        }
    }

    override fun onCleared() {
        mediaButton.stop()
        super.onCleared()
    }

    // ---------- Envoi ----------

    /** Mode navigation lancé à la main (⋮ → Mode navigation) : Bluetooth et localisation, musique, puis l'itinéraire. */
    fun startNavigation(destination: String, app: String, playlist: String?) {
        prefs.navApp = app
        viewModelScope.launch {
            val context = getApplication<Application>()
            notice = "🚗 Mode navigation : activation…"
            val (_, shown) = NavMode.enable(context)
            notice = shown
            if (!playlist.isNullOrBlank()) {
                val music = withContext(Dispatchers.IO) { Music.play(context, playlist, "playlist", null) }
                Journal.log("navigation : musique ${music.second}")
            }
            if (destination.isNotBlank()) {
                val a = PhoneAction("telephone_itineraire", JSONObject().put("destination", destination).put("appli", app))
                PhoneActions.run(context, a)
                notice = "$shown · ${a.status}"
            }
        }
    }

    private val NAV_STOP = Regex("""^(?:ok |bon |alors )?(?:arr[eê]te|coupe|d[ée]sactive|quitte|stoppe|stop|termine|ferme|sors? du|fin du)\s*(?:le |la |du |de la )?(?:mode )?navigation\s*(?:s'il te pla[iî]t|stp)?[ .!]*$""")

    fun stopNavigation() {
        NavMode.disable(getApplication())
        notice = null
    }

    fun stop() {
        sending?.cancel()
    }

    fun send(fromVoice: Boolean = false) {
        val text = input.trim()
        if (busy || (text.isEmpty() && attachments.isEmpty())) return
        if (!prefs.loggedIn) {
            notice = "Connecte-toi d'abord dans les réglages ⚙"
            return
        }
        if (NavMode.active && attachments.isEmpty() && NAV_STOP.matches(text.lowercase())) {
            // « Arrête le mode navigation » : fait ici, tout de suite, sans attendre le modèle.
            input = ""
            stopNavigation()
            notice = "🚗 Mode navigation coupé"
            if (fromVoice) speaker.speak("Mode navigation coupé.")
            return
        }
        val files = attachments.toList()
        // Résultat de la musique lancée après la voix (« introuvable », suggestions) : donné au modèle avec ce message.
        val note = playNote?.takeIf { android.os.SystemClock.elapsedRealtime() - it.first < 180_000 }?.second
        playNote = null
        input = ""
        attachments.clear()
        dispatch(Outgoing(text, files, note, fromVoice))
    }

    /** Bouton « Réessayer » sous un message en échec : le même message repart à la fin de la conversation. */
    fun retry(m: Msg) {
        val out = m.retry ?: return
        if (busy) return
        val i = messages.indexOfFirst { it === m }
        if (i < 0) return
        messages.removeAt(i)
        if (i > 0 && messages[i - 1].user) messages.removeAt(i - 1)
        dispatch(out)
    }

    /** Erreur en clair : le détail technique d'une coupure réseau n'aide pas. */
    private fun failure(e: Throwable) =
        if (e is java.io.IOException && e !is ApiError) "serveur injoignable, vérifie ta connexion" else e.message ?: "Erreur"

    private fun dispatch(out: Outgoing) {
        val text = out.text
        val files = out.files
        val note = out.note
        val fromVoice = out.fromVoice
        notice = null
        speaker.stop()
        ControlService.stopped = false  // nouvelle demande : le contrôle du téléphone est de nouveau permis
        busy = true
        messages.add(Msg(user = true, text = text, thumbs = files.mapNotNull { it.thumb }, docs = files.mapNotNull { it.name }))
        messages.add(Msg(user = false, text = "", pending = true, phases = listOf("Lecture de la conversation"),
            started = android.os.SystemClock.elapsedRealtime()))
        val index = messages.lastIndex
        // Voix phrase par phrase pendant l'écriture de la réponse.
        val voice = if (prefs.speak || fromVoice) speaker.stream() else null
        sending = viewModelScope.launch {
            var reply = ""
            try {
                if (prefs.conversation == 0) prefs.conversation = api.newConversation(prefs.model)
                shown = prefs.conversation
                if (out.toSite) { api.save(prefs.conversation, "site"); out.toSite = false }
                if (files.any { it.video != null }) {
                    // Envoi puis réduction de la vidéo par le site : peut prendre un moment.
                    messages[index] = messages[index].copy(phases = listOf("Envoi de la vidéo"))
                }
                val app = getApplication<Application>()
                if (out.post != null && out.uploaded == null) {
                    messages[index] = messages[index].copy(phases = listOf("Récupération de la publication"))
                    out.uploaded = api.reelLink(out.post).ids.let { a -> List(a.length()) { a.getInt(it) } }
                }
                val ids = out.uploaded ?: files.mapIndexed { i, a ->
                    if (a.video != null) api.uploadVideo(app, "video-${i + 1}.${Videos.extension(app, a.video)}", a.video, a.side, a.fps)
                    else if (a.name != null) api.uploadDocument(a.name, a.bytes)
                    else api.uploadImage("${a.label.lowercase()}-${i + 1}.jpg", a.bytes)
                }.also { out.uploaded = it }
                val body = JSONObject()
                    .put("client_id", out.id)
                    .put("content", if (note != null) "($note)\n\n$text" else text)
                    .put("attachments", JSONArray(ids))
                    .put("model", prefs.model)
                    .put("think_level", if (prefs.think) 2 else 0)
                    .put("web", prefs.web || out.web)
                    .put("label", "Assistant")
                    .put("instructions", prefs.instructions)
                var review = 0
                // Étape supposée (lecture courte, le serveur ne la signale pas) : remplacée par la première étape réelle.
                val phases = mutableListOf("Lecture de la conversation")
                val from = mutableListOf<Int?>(null)  // position dans le prompt au début de chaque étape
                val read = mutableListOf(0)           // tokens lus pendant chaque étape terminée
                var pos = 0
                var total = 0
                var guessed = true
                fun phase(name: String, guess: Boolean = false, at: Int? = null) {
                    if (guessed && !guess) { phases.clear(); from.clear(); read.clear(); guessed = false }
                    if (phases.lastOrNull() != name) {
                        val start = from.lastOrNull()
                        if (at != null && start != null && read.isNotEmpty()) read[read.lastIndex] = at - start
                        phases.add(name); from.add(at); read.add(0)
                    }
                    if (guess) guessed = true
                }
                fun nf(n: Int) = String.format(java.util.Locale.FRANCE, "%,d", n)
                fun shownPhases() = phases.mapIndexed { i, n -> if (i < phases.lastIndex && read[i] > 0) "$n · ${nf(read[i])} tokens" else n }
                fun reading() = when {
                    total <= 0 || reply.isNotEmpty() -> null
                    pos >= total -> "${nf(total)} tokens lus"
                    else -> "${nf(pos)} / ${nf(total)} tokens lus"
                }
                val steps = mutableListOf<String>()
                val actions = mutableListOf<PhoneAction>()
                var gen: ImageGen? = null
                api.send(prefs.conversation, body).collect { ev ->
                    when {
                        ev.has("image_preview") -> ev.getJSONObject("image_preview").let { p ->
                            var g = gen ?: ImageGen("")
                            if (p.optInt("w") > 0 && p.optInt("h") > 0) g = g.copy(ratio = p.optInt("w").toFloat() / p.optInt("h"))
                            p.optString("status").takeIf { it.isNotEmpty() }?.let {
                                g = g.copy(note = it, progress = if (it == "Finition…") 0.98f else g.progress)
                            }
                            p.optString("data").substringAfter("base64,", "").takeIf { it.isNotEmpty() }?.let { b64 ->
                                val bmp = runCatching { android.util.Base64.decode(b64, android.util.Base64.DEFAULT) }.getOrNull()
                                    ?.let { fr.maison.assistant.ui.WebImages.decode(it) }
                                val step = p.optInt("step"); val n = p.optInt("steps", 8)
                                g = g.copy(note = "Dessin en cours · étape $step/$n", preview = bmp ?: g.preview, progress = step / (n + 1f))
                            }
                            gen = g
                        }
                        ev.has("content") -> { reply += ev.getString("content"); voice?.feed(reply) }
                        ev.has("content_reset") -> { reply = ev.getString("content_reset"); voice?.feed(reply) }
                        ev.has("phase") -> {
                            if (ev.has("total")) { pos = ev.optInt("pos"); total = ev.optInt("total") }
                            phase(ev.getString("phase"), at = if (ev.has("total")) pos else null)
                        }
                        ev.has("progress") -> ev.getJSONObject("progress").let { pos = it.optInt("pos"); total = it.optInt("total") }
                        ev.has("thinking") -> { phase("Réflexion"); total = 0 }
                        ev.has("tool") -> {
                            steps.add(stepLabel(ev.getJSONObject("tool")))
                            gen = if (ev.getJSONObject("tool").optString("name") == "creer_image") ImageGen("Chargement du modèle…") else null
                            phases.clear(); from.clear(); read.clear(); guessed = false; total = 0
                        }
                        ev.has("tool_done") -> {
                            ev.optJSONObject("tool_done")?.takeIf { it.optString("name") == "creer_image" }?.let {
                                gen = null  // le site a placé l'image finie dans le texte juste avant
                            }
                            phase("Lecture des résultats", guess = true)
                        }
                        ev.has("phone") -> ev.getJSONObject("phone").let { actions.add(PhoneAction(it.getString("name"), it)) }
                        ev.has("phone_query") -> {
                            // Le serveur attend le résultat (notifications, musique…) avant de continuer la réponse.
                            val q = ev.getJSONObject("phone_query")
                            val a = PhoneAction(q.getString("name"), q)
                            val (result, status) = if (voice != null && a.name == "telephone_musique") {
                                // Lancée après la réponse vocale : sinon la musique démarre, se coupe pour la voix, puis reprend.
                                a.later = true
                                "La musique sera lancée juste après ta réponse vocale. Annonce-le en une phrase courte " +
                                    "(sans affirmer le titre exact) ; si le lecteur ne trouve pas, l'utilisateur sera prévenu." to
                                    "🎵 Lancement après la réponse…"
                            } else if (a.name == "telephone_capture_ecran") {
                                // Capture faite par Android à l'appui long : l'écran sous l'assistant.
                                val shot = ScreenCapture.file.value
                                val viaControle = if ((shot == null || !shot.exists()) && ControlService.enabled())
                                    // Pas de capture d'Android (assistant ouvert autrement, option désactivée…) : on regarde
                                    // l'écran avec le contrôle du téléphone, le panneau de l'assistant rangé le temps de la capture.
                                    ControlService.run(org.json.JSONObject().put("action", "regarder")).image
                                else null
                                if (viaControle != null) runCatching {
                                    Journal.log("capture d'écran par le contrôle du téléphone")
                                    "CAPTURE:${api.uploadImage("ecran.jpg", viaControle)}" to "📸 Écran regardé"
                                }.getOrElse { "Erreur : envoi de la capture impossible (${it.message})." to "⚠ Capture non envoyée" }
                                else if (shot == null || !shot.exists()) {
                                    "Erreur : pas de capture d'écran disponible. L'assistant doit être ouvert par appui long depuis " +
                                        "l'écran à regarder, avec « Utiliser une capture d'écran » activé dans les réglages de l'assistant " +
                                        "d'Android. Explique-le brièvement à l'utilisateur." to "⚠ Pas de capture d'écran"
                                } else runCatching {
                                    val id = api.uploadImage("ecran.jpg", withContext(Dispatchers.IO) { shot.readBytes() })
                                    "CAPTURE:$id" to "📸 Écran regardé"
                                }.getOrElse { "Erreur : envoi de la capture impossible (${it.message})." to "⚠ Capture non envoyée" }
                            } else if (a.name == "telephone_galerie") {
                                // Choix des photos : le serveur attend (jusqu'à 5 min), puis le modèle répond en entier.
                                val ctx = getApplication<Application>()
                                notice = "🖼 Choisis tes photos…"
                                val uris = GalleryActivity.choose(ctx)
                                notice = null
                                if (uris.isEmpty()) "L'utilisateur n'a choisi aucune photo (annulé). Dis-le en une phrase courte." to "🖼 Aucune photo choisie"
                                else runCatching {
                                    val ids = uris.map { uri ->
                                        val bytes = withContext(Dispatchers.IO) { Images.fromUri(ctx, uri) }
                                        api.uploadImage("photo.jpg", bytes)
                                    }
                                    "PHOTOS:${ids.joinToString(",")}" to "🖼 ${ids.size} photo${if (ids.size > 1) "s" else ""} jointe${if (ids.size > 1) "s" else ""}"
                                }.getOrElse { "Erreur : envoi des photos impossible (${it.message})." to "⚠ Photos non envoyées" }
                            } else if (a.name == "telephone_controle") {
                                // Contrôle du téléphone : action faite, puis capture + liste des boutons pour le modèle.
                                val r = ControlService.run(q)
                                if (r.image == null) r.text to r.status
                                else runCatching { "ECRAN:${api.uploadImage("ecran.jpg", r.image)}\n${r.text}" to r.status }
                                    .getOrElse { "${r.text}\n(Capture non envoyée : ${it.message})" to r.status }
                            } else if (a.name == "telephone_mode_navigation") {
                                if (q.optBoolean("actif", true)) NavMode.enable(getApplication()) else NavMode.disable(getApplication())
                            } else if (a.name == "telephone_connexions") {
                                NavMode.connections(getApplication(), q.optString("bluetooth"), q.optString("localisation"))
                            } else if (a.name == "telephone_mot_eveil") {
                                WakeWord.setEnabled(getApplication(), q.optBoolean("actif", true))
                            } else withContext(Dispatchers.IO) { PhoneActions.query(getApplication(), a) }
                            a.status = status
                            actions.add(a)
                            runCatching { api.phoneResult(q.getString("id"), result) }
                        }
                        ev.has("error") -> throw ApiError(ev.getString("error"))
                    }
                    if (ev.optBoolean("done")) gen = null
                    if (ev.optBoolean("done")) review = ev.optInt("memory_review", 0)
                    val stats = if (ev.optBoolean("done")) {
                        "${ev.optDouble("seconds", 0.0)} s · ${ev.optInt("tokens")} tokens · ${ev.optDouble("tok_s", 0.0)} tok/s"
                    } else messages[index].stats
                    messages[index] = messages[index].copy(text = reply, steps = steps.toList(), stats = stats, gen = gen,
                        pending = !ev.optBoolean("done"), actions = actions.toList(), phases = shownPhases(), reading = reading())
                }
                voice?.finish(reply)
                // Mode navigation : le micro se rallume quand la réponse a fini d'être lue (si l'assistant est à l'écran).
                if (fromVoice && voice != null && NavMode.active && prefs.navAutoMic) viewModelScope.launch {
                    voice.awaitEnd(180_000)
                    kotlinx.coroutines.delay(300)
                    if (NavMode.active && !busy && !recording && !transcribing && (WakeWord.windowVisible || WakeWord.appVisible) &&
                        PhoneActions.has(getApplication(), android.Manifest.permission.RECORD_AUDIO)) toggleRecording()
                }
                // Réveil, appli, itinéraire… : exécutés une fois la réponse lue à voix haute, sinon l'appli ouverte
                // passerait devant et couperait la voix. Appels et SMS attendent un appui.
                val toRun = actions.filter { !it.needsConfirm && (it.status == null || it.later) }
                if (toRun.isNotEmpty()) viewModelScope.launch {
                    voice?.awaitEnd(60_000)
                    toRun.forEach { a ->
                        when {
                            a.later -> playLater(a)
                            a.needsLocation -> { Location.ensure(getApplication()); PhoneActions.run(getApplication(), a) }
                            else -> PhoneActions.run(getApplication(), a)
                        }
                    }
                }
                if (review > 0) watchMemory(review, messages[index])
            } catch (e: kotlinx.coroutines.CancellationException) {
                speaker.stop()
                messages[index] = messages[index].copy(pending = false, error = "Arrêté", retry = out.takeIf { reply.isBlank() })
            } catch (e: Exception) {
                voice?.finish(reply)
                if (e.message?.contains("Conversation introuvable") == true) prefs.conversation = 0
                if (e.message?.contains("Fichier joint introuvable") == true) out.uploaded = null  // expiré sur le site : renvoyé au prochain essai
                messages[index] = messages[index].copy(text = reply, pending = false, retry = out,
                    error = if (reply.isBlank()) "Pas de réponse : ${failure(e)}" else "Réponse interrompue : ${failure(e)}")
            } finally {
                ControlService.finish()  // curseur et bouton « Arrêter » disparaissent avec la fin de la réponse
                busy = false
                sending = null
                if (inInstagram && Reels.pending.any { it.done }) loadConversation()  // réponse à un réel arrivée pendant ce temps
            }
        }
    }

    private var playNote: Pair<Long, String>? = null

    /** Musique lancée après la réponse vocale. Si le lecteur ne trouve pas, on le dit à voix haute. */
    private suspend fun playLater(a: PhoneAction) {
        val query = a.arg("recherche")
        val r = withContext(Dispatchers.IO) { Music.result(getApplication(), query, a.arg("type"), a.shuffle) }
        a.status = r.shown
        if (r.status == "ok") return
        val spoken = buildString {
            append(if (r.status == "introuvable") "Je n'ai pas trouvé « $query »." else (r.message.ifBlank { "Le lecteur n'a pas pu lancer la musique." }))
            r.suggestions.firstOrNull()?.let { append(" Tu voulais dire $it ?") }
        }
        playNote = android.os.SystemClock.elapsedRealtime() to "Note du lecteur de musique, après ta dernière réponse : ${r.text}"
        speaker.speak(spoken)
    }

    /** La mémoire est relue en arrière-plan après la réponse : on affiche ce qui a changé, s'il y a quelque chose. */
    private fun watchMemory(id: Int, msg: Msg) = viewModelScope.launch {
        for (wait in listOf(2000L, 3000L, 4000L, 6000L, 8000L, 10000L)) {
            kotlinx.coroutines.delay(wait)
            val res = runCatching { api.memoryReview(id) }.getOrElse { return@launch } ?: continue
            fun n(key: String) = res.optJSONArray(key)?.length() ?: 0
            // Ce ne sont que des propositions : à valider dans Réglages → Mémoire ou depuis la notification.
            val total = n("ajoutes") + n("modifies") + n("supprimes")
            val i = messages.indexOfFirst { it === msg }
            if (total > 0 && i >= 0) messages[i] = msg.copy(memory = "🧠 $total changement${if (total > 1) "s" else ""} de mémoire à valider")
            return@launch
        }
    }

    private fun stepLabel(tool: JSONObject): String = when (tool.optString("name")) {
        "web_search" -> "🔎 Recherche : ${tool.optString("query")}"
        "image_search" -> "🖼️ Images : ${tool.optString("query")}"
        "courbe_bourse" -> "📈 Graphique : ${tool.optString("symboles")}"
        "creer_image" -> "🎨 Image : ${tool.optString("titre")}"
        "editer_image" -> "✏️ Retouche : ${tool.optString("titre")}"
        "commentaires_instagram" -> "💬 Commentaires Instagram"
        "schema" -> "🧩 Schéma : ${tool.optString("titre").ifBlank { tool.optString("type") }}"
        "fetch_page" -> "📄 Page lue : " + (runCatching { java.net.URI(tool.optString("url")).host?.removePrefix("www.") }.getOrNull() ?: "page web")
        "ha_appareils" -> "🏠 Appareils" + tool.optString("recherche").let { if (it.isBlank()) "" else " : $it" }
        "ha_action" -> "🏠 ${tool.optString("action")} → ${tool.optString("entites")}"
        "ha_notifier" -> "📱 Notification : ${tool.optString("telephone")}"
        "ha_liste" -> "🛒 Liste de courses" + tool.optString("articles").let { if (it.isBlank()) "" else " : $it" }
        "telephone_reveil" -> "⏰ Réveil ${tool.optString("heure")}"
        "telephone_minuteur" -> "⏱ Minuteur"
        "telephone_ouvrir_appli" -> "📱 Ouvrir ${tool.optString("nom")}"
        "telephone_itineraire" -> "🧭 Itinéraire : ${tool.optString("destination")}"
        "telephone_appeler" -> "📞 Appel : ${tool.optString("contact")}"
        "telephone_sms" -> "💬 SMS : ${tool.optString("contact")}"
        "telephone_agenda" -> "📅 Agenda : ${tool.optString("titre")}"
        "telephone_partager" -> "↗ Partage"
        "telephone_notifications" -> "🔔 Lecture des notifications"
        "telephone_repondre" -> "💬 Réponse : ${tool.optString("notification")}"
        "telephone_media" -> "🎵 Musique : ${tool.optString("action")}"
        "telephone_ne_pas_deranger" -> if (tool.optBoolean("actif")) "🔕 Ne pas déranger" else "🔔 Fin du Ne pas déranger"
        "telephone_reglages" -> "⚙ Réglages du téléphone"
        "telephone_musique" -> "🎵 Lecture : ${tool.optString("recherche").ifBlank { "reprise" }}" +
            when (tool.opt("aleatoire")) { true -> " (aléatoire)"; false -> " (dans l'ordre)"; else -> "" }
        "telephone_aleatoire" -> "🔀 Aléatoire : " +
            when (tool.opt("actif")) { true -> "activé"; false -> "coupé"; else -> "inversé" }
        "telephone_playlists" -> "🎵 Liste des playlists"
        "telephone_contact" -> "👤 Contact : ${tool.optString("nom")}"
        "telephone_capture_ecran" -> "📸 Regarde l'écran"
        "telephone_controle" -> "🖱 Contrôle : " + when (tool.optString("action")) {
            "regarder" -> "regarde l'écran"; "pointer" -> "déplace le curseur"; "cliquer" -> "clic"
            "appui_long" -> "appui long"; "defiler" -> "défile vers le ${tool.optString("direction", "bas")}"
            "glisser" -> "glisse"; "ecrire" -> "écrit"; "touche" -> "touche ${tool.optString("touche")}"
            "terminer" -> "fin"; "retenir" -> "retient une astuce"; "ouvrir" -> "ouvre ${tool.optString("appli")}"
            else -> tool.optJSONArray("actions")?.let { "${it.length()} actions d'affilée" } ?: tool.optString("action")
        }
        "telephone_galerie" -> "🖼 Galerie"
        "telephone_mot_eveil" -> "🎙 « Ho Filipe »"
        "telephone_connexions" -> "📶 Bluetooth et localisation"
        "telephone_agenda_lire" -> "📅 Agenda" + listOf(tool.optString("date"), tool.optString("recherche")).filter { it.isNotBlank() }
            .joinToString(" · ").let { if (it.isBlank()) "" else " : $it" }
        "telephone_mode_navigation" -> "🚗 Mode navigation"
        "memoire_chercher" -> "🧠 Mémoire" + tool.optString("requete").let { if (it.isBlank()) "" else " : $it" }
        "programmer" -> "⏰ Programmé le ${tool.optString("date")} à ${tool.optString("heure")}"
        "taches_programmees" -> "⏰ Tâches programmées"
        "annuler_tache" -> "⏰ Tâche n°${tool.optString("numero")} annulée"
        else -> "🔧 ${tool.optString("name")}"
    }

    // ---------- Compte ----------

    suspend fun login(server: String, username: String, password: String) {
        prefs.server = server
        prefs.token = api.login(username, password)
        prefs.username = username
        prefs.conversation = 0
        messages.clear()
    }

    fun logout() = viewModelScope.launch {
        api.logout()
        prefs.token = ""
        prefs.alertKey = ""  // la clé des alertes est celle du compte
        prefs.alertRelayConfirmed = false
        prefs.username = ""
        prefs.conversation = 0
        messages.clear()
    }
}

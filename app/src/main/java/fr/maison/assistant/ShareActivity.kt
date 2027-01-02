package fr.maison.assistant

import android.content.Intent
import android.os.Bundle
import android.text.format.DateUtils
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.RadioButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.produceState
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import kotlinx.coroutines.delay
import java.io.File

/**
 * Petite fenêtre ouverte par « Partager → Fillipe » : un mot facultatif, puis l'envoi. Une publication Instagram part dans la
 * conversation Instagram ; tout le reste (page web, texte, photos, vidéos, documents) dans la conversation choisie ici.
 */
class ShareActivity : ComponentActivity() {
    private enum class Target { EPHEMERAL, GLOBAL, EXISTING, INSTAGRAM }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        val shared = Shared.read(this, intent)
        val video = shared.uris.singleOrNull()?.takeIf { Videos.isVideo(this, it) }
        val link = Reels.link(shared.text)
        val reel = video == null && Reels.isInstagram(link)
        val problem = when {
            intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE || shared.isEmpty -> "Rien à envoyer."
            !prefs.loggedIn -> "Connecte-toi d'abord dans l'appli Assistant."
            else -> null
        }
        val kind = when { reel -> "Instagram"; video != null -> "vidéo"; shared.uris.isNotEmpty() -> "${shared.uris.size} fichier(s)"; shared.isLink -> "lien"; else -> "texte" }
        Journal.log("partage reçu : $kind${problem?.let { " → refusé" }.orEmpty()}")
        setContent {
            MaterialTheme(colorScheme = MainActivity.Palette) {
                val scope = rememberCoroutineScope()
                var caption by rememberSaveable { mutableStateOf("") }
                var seconds by remember { mutableStateOf(prefs.reelSeconds) }
                var onScreen by remember { mutableStateOf(false) }  // réel privé : regardé sur l'écran
                var working by remember { mutableStateOf(false) }
                var error by remember { mutableStateOf(problem) }
                var target by rememberSaveable { mutableStateOf(if (reel) Target.INSTAGRAM else Target.EPHEMERAL) }
                var chosen by remember { mutableStateOf<Api.Saved?>(null) }

                fun sendToInstagram() {
                    if (video == null) {
                        if (onScreen) {
                            prefs.reelSeconds = seconds
                            Reels.watch(applicationContext, link, caption, seconds)
                        } else Reels.link(applicationContext, link, caption)
                        finish()  // Instagram revient dessous
                        return
                    }
                    working = true
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) {
                                require(Videos.size(this@ShareActivity, video) <= Videos.MAX_BYTES) { "vidéo trop lourde (400 Mo maximum)" }
                                val f = File.createTempFile("reel", ".mp4", cacheDir)
                                contentResolver.openInputStream(video)!!.use { i -> f.outputStream().use { i.copyTo(it) } }
                                f
                            }
                        }.onSuccess { Reels.video(applicationContext, it, caption); finish() }
                            .onFailure { working = false; error = "Vidéo illisible : ${it.message}" }
                    }
                }

                fun send() {
                    error = null
                    if (target == Target.INSTAGRAM) { sendToInstagram(); return }
                    val where = when (target) {
                        Target.GLOBAL -> Shared.Where.GLOBAL
                        Target.EXISTING -> Shared.Where.EXISTING
                        else -> Shared.Where.EPHEMERAL
                    }
                    val said = caption.trim().ifEmpty {
                        when {
                            reel -> "Qu'est-ce que tu penses de cette publication ?"
                            shared.isLink -> "Lis cette page et dis-moi l'essentiel :"
                            shared.uris.isEmpty() -> "Dis-moi l'essentiel de ce texte :"
                            shared.uris.all { Shared.isImage(this@ShareActivity, it, intent.type) } -> "Qu'est-ce que tu vois ?"
                            shared.uris.all { Videos.isVideo(this@ShareActivity, it) } -> "Que se passe-t-il dans cette vidéo ?"
                            shared.uris.size == 1 -> "Résume uniquement le document joint."
                            else -> "Résume uniquement les fichiers joints."
                        }
                    }
                    working = true
                    scope.launch {
                        runCatching {
                            withContext(Dispatchers.IO) { shared.uris.map { Shared.attachment(this@ShareActivity, it, intent.type) } }
                        }.onSuccess { files ->
                            Shared.put(Shared.Item(listOf(said, if (reel) link else shared.body).filter { it.isNotBlank() }.joinToString("\n\n"), files, where,
                                chosen?.id ?: 0, web = shared.isLink && !reel, post = link.takeIf { reel }))
                            startActivity(Intent(this@ShareActivity, MainActivity::class.java)
                                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK).putExtra(MainActivity.EXTRA_SHARED, true))
                            finish()
                        }.onFailure { working = false; error = "Envoi impossible : ${it.message}" }
                    }
                }
                Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { finish() }, contentAlignment = Alignment.BottomCenter) {
                    Surface(Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null) {},
                        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp), color = MaterialTheme.colorScheme.surface) {
                        Column(Modifier.navigationBarsPadding().imePadding().verticalScroll(rememberScrollState()).padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text(if (reel) "🎬 Envoyer à Fillipe" else "Envoyer à Fillipe", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            error?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp) }
                            if (problem == null) {
                                if (!reel) Preview(shared)
                                OutlinedTextField(caption, { caption = it.take(2000) }, Modifier.fillMaxWidth(), maxLines = 4, keyboardOptions = fr.maison.assistant.ui.Sentences,
                                    label = { Text("Ajouter un mot (facultatif)") })
                                if (reel && target == Target.INSTAGRAM && ControlService.enabled()) FilterChip(selected = onScreen, onClick = { onScreen = !onScreen },
                                    label = { Text("Compte privé : regarder sur mon écran") })
                                if (reel && target == Target.INSTAGRAM && onScreen) {
                                    Text("Il regarde ton écran, sans le son. Laisse la publication affichée (fais défiler le carrousel) :",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        listOf(10, 20, 40, 60).forEach { s ->
                                            FilterChip(selected = seconds == s, onClick = { seconds = s }, label = { Text("$s s") })
                                        }
                                    }
                                }
                                if (reel) Choice("🎬 Conversation Instagram", "Il réagit en notification", target == Target.INSTAGRAM) { target = Target.INSTAGRAM }
                                run {
                                    Choice("💨 Nouvelle conversation éphémère", "Dans l'appli, non enregistrée", target == Target.EPHEMERAL) { target = Target.EPHEMERAL }
                                    Choice("🌐 Nouvelle conversation globale", "Enregistrée dans l'appli et sur le site", target == Target.GLOBAL) { target = Target.GLOBAL }
                                    Choice("💬 Conversation existante", chosen?.title ?: "À choisir dans la liste", target == Target.EXISTING) { target = Target.EXISTING }
                                    if (target == Target.EXISTING) Conversations(prefs, chosen) { chosen = it }
                                    if (video != null) Choice("🎬 Conversation Instagram", "Il réagit en notification, comme à un réel", target == Target.INSTAGRAM) { target = Target.INSTAGRAM }
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { finish() }) { Text(if (problem == null) "Annuler" else "Fermer") }
                                if (problem == null) Button(onClick = { send() }, enabled = !working && (target != Target.EXISTING || chosen != null)) {
                                    Text(if (working) "Envoi…" else "Envoyer")
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Ce qui va être envoyé. */
    @Composable
    private fun Preview(shared: Shared.Content) {
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        if (shared.uris.isNotEmpty()) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp), verticalAlignment = Alignment.CenterVertically) {
                shared.uris.forEach { uri ->
                    val image by produceState<ImageBitmap?>(null, uri) {
                        value = withContext(Dispatchers.IO) {
                            runCatching {
                                if (Videos.isVideo(this@ShareActivity, uri)) Videos.check(this@ShareActivity, uri)
                                else if (Shared.isImage(this@ShareActivity, uri, intent.type)) Images.thumb(Images.fromUri(this@ShareActivity, uri)) else null
                            }.getOrNull()
                        }
                    }
                    image?.let { Image(it, null, Modifier.size(72.dp).clip(RoundedCornerShape(10.dp)), contentScale = ContentScale.Crop) }
                        ?: Text("📄 " + remember(uri) { Shared.name(this@ShareActivity, uri) }, color = muted, fontSize = 14.sp)
                }
            }
            if (shared.tooMany) Text("10 fichiers au plus : les suivants ne partent pas.", color = muted, fontSize = 13.sp)
        }
        if (shared.body.isNotBlank()) Text((if (shared.isLink) "🔗 " else "") + shared.body, color = muted, fontSize = 14.sp, maxLines = 3, overflow = TextOverflow.Ellipsis)
    }

    @Composable
    private fun Choice(title: String, detail: String, selected: Boolean, onClick: () -> Unit) {
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(10.dp)).clickable(onClick = onClick), verticalAlignment = Alignment.CenterVertically) {
            RadioButton(selected = selected, onClick = onClick)
            Column {
                Text(title, fontSize = 15.sp)
                Text(detail, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }

    /** Liste des conversations du compte (appli et site), avec recherche par titre. */
    @Composable
    private fun Conversations(prefs: Prefs, chosen: Api.Saved?, onChoose: (Api.Saved) -> Unit) {
        val api = remember { Api(prefs) }
        var query by rememberSaveable { mutableStateOf("") }
        var list by remember { mutableStateOf<List<Api.Saved>?>(null) }
        var failed by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(query) {
            if (query.isNotEmpty()) delay(250)
            failed = null
            try { list = api.allConversations(query.trim()) }
            catch (e: kotlinx.coroutines.CancellationException) { throw e }
            catch (e: Exception) { failed = e.message ?: "site injoignable" }
        }
        OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Rechercher un titre") })
        val muted = MaterialTheme.colorScheme.onSurfaceVariant
        val items = list
        when {
            failed != null -> Text("Liste indisponible : $failed", color = muted, fontSize = 13.sp)
            items == null -> Text("Chargement…", color = muted, fontSize = 13.sp)
            items.isEmpty() -> Text("Aucune conversation.", color = muted, fontSize = 13.sp)
            else -> LazyColumn(Modifier.heightIn(max = 220.dp)) {
                items(items, key = { it.id }) { c ->
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .background(if (c.id == chosen?.id) MaterialTheme.colorScheme.surfaceVariant else Color.Transparent)
                        .clickable { onChoose(c) }.padding(8.dp)) {
                        Text((if (c.id == chosen?.id) "✓ " else "") + c.title, fontSize = 14.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text("${DateUtils.getRelativeTimeSpanString(c.updated)} · ${if (c.site) "site" else "assistant"}", fontSize = 11.sp, color = muted)
                    }
                }
            }
        }
    }
}

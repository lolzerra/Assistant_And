package fr.maison.assistant

import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
import java.io.File

/** Petite fenêtre ouverte par « Partager → Fillipe » : un mot facultatif, puis l'envoi. */
class ShareActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val prefs = Prefs(this)
        @Suppress("DEPRECATION")
        val video = (intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)?.takeIf { Videos.isVideo(this, it) }
        val link = Reels.link(intent.getStringExtra(Intent.EXTRA_TEXT).orEmpty())
        val problem = when {
            intent.action != Intent.ACTION_SEND -> "Rien à envoyer."
            !prefs.loggedIn -> "Connecte-toi d'abord dans l'appli Assistant."
            video != null -> null
            !Reels.isInstagram(link) -> "Fillipe attend une publication Instagram ou une vidéo."
            else -> null
        }
        Journal.log("partage reçu : ${if (video != null) "vidéo" else if (link.isNotEmpty()) "lien" else "autre"}${problem?.let { " → refusé" }.orEmpty()}")
        setContent {
            MaterialTheme(colorScheme = MainActivity.Palette) {
                val scope = rememberCoroutineScope()
                var caption by rememberSaveable { mutableStateOf("") }
                var seconds by remember { mutableStateOf(prefs.reelSeconds) }
                var onScreen by remember { mutableStateOf(false) }  // réel privé : regardé sur l'écran
                var working by remember { mutableStateOf(false) }
                var error by remember { mutableStateOf(problem) }
                fun send() {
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
                Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) { finish() }, contentAlignment = Alignment.BottomCenter) {
                    Surface(Modifier.fillMaxWidth().clickable(remember { MutableInteractionSource() }, null) {},
                        shape = RoundedCornerShape(topStart = 22.dp, topEnd = 22.dp), color = MaterialTheme.colorScheme.surface) {
                        Column(Modifier.navigationBarsPadding().imePadding().padding(18.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("🎬 Envoyer à Fillipe", fontSize = 18.sp, fontWeight = FontWeight.SemiBold)
                            error?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 14.sp) }
                            if (problem == null) {
                                OutlinedTextField(caption, { caption = it.take(2000) }, Modifier.fillMaxWidth(), maxLines = 4, keyboardOptions = fr.maison.assistant.ui.Sentences,
                                    label = { Text("Ajouter un mot (facultatif)") })
                                if (video == null && ControlService.enabled()) FilterChip(selected = onScreen, onClick = { onScreen = !onScreen },
                                    label = { Text("Compte privé : regarder sur mon écran") })
                                if (video == null && onScreen) {
                                    Text("Il regarde ton écran, sans le son. Laisse la publication affichée (fais défiler le carrousel) :",
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        listOf(10, 20, 40, 60).forEach { s ->
                                            FilterChip(selected = seconds == s, onClick = { seconds = s }, label = { Text("$s s") })
                                        }
                                    }
                                }
                            }
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                TextButton(onClick = { finish() }) { Text(if (problem == null) "Annuler" else "Fermer") }
                                if (problem == null) Button(onClick = { send() }, enabled = !working) { Text(if (working) "Envoi…" else "Envoyer") }
                            }
                        }
                    }
                }
            }
        }
    }
}

package fr.maison.assistant.ui

import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import fr.maison.assistant.Api
import fr.maison.assistant.ChatViewModel
import fr.maison.assistant.ImageGen
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** ⋮ → Génération d'images : l'utilisateur décrit une image, la regarde se dessiner et retrouve toutes les siennes.
 *  Le dessin se fait sur le serveur : fermer l'écran ne l'arrête pas. */
@Composable
fun ImageStudio(vm: ChatViewModel, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    val focus = LocalFocusManager.current
    var prompt by rememberSaveable { mutableStateOf("") }
    var format by rememberSaveable { mutableStateOf("carre") }
    var exact by rememberSaveable { mutableStateOf("") }  // format libre, quand format est vide
    var size by rememberSaveable { mutableStateOf("normale") }
    var estimate by remember { mutableStateOf("") }
    var rich by rememberSaveable { mutableStateOf(true) }
    var images by remember { mutableStateOf<List<Api.MyImage>?>(null) }
    var job by remember { mutableStateOf<Api.ImageJob?>(null) }
    var sending by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var viewing by remember { mutableStateOf<Pair<Api.MyImage, ImageBitmap>?>(null) }
    var deleting by remember { mutableStateOf<Api.MyImage?>(null) }
    val running = job?.running == true
    val wanted = format.ifEmpty { exact.trim() }

    suspend fun refresh(list: Boolean) {
        runCatching { vm.api.images(list) }.onSuccess { (j, l) ->
            job = j
            if (l != null) images = l
            j?.error?.let { error = it }
        }.onFailure {
            if (it is CancellationException) throw it  // suivi arrêté par l'écran lui-même : ce n'est pas une erreur
            if (list) error = it.message ?: "Erreur"
        }
    }

    // Relancé quand une création commence ou se termine : suivi chaque seconde, puis galerie rechargée (aussi à l'ouverture).
    LaunchedEffect(running) {
        if (running) while (true) { delay(1000); refresh(false) }
        else refresh(true)
    }

    LaunchedEffect(wanted, size, running) {
        if (wanted.isEmpty()) { estimate = ""; return@LaunchedEffect }
        if (format.isEmpty()) delay(350)
        estimate = try {
            val e = vm.api.imageEstimate(wanted, size)
            "${e.w} × ${e.h} · environ ${duration(e.seconds)}" + (if (e.loading) " (chargement compris)" else "") +
                if (e.queued && !running) ", après l'image en cours" else ""
        } catch (e: CancellationException) { throw e } catch (e: Exception) { e.message.orEmpty() }
    }

    fun create() {
        if (prompt.isBlank() || wanted.isEmpty() || running || sending) return
        focus.clearFocus()
        error = null
        sending = true
        scope.launch {
            runCatching { vm.api.createImage(prompt.trim(), wanted, size, rich) }
                .onSuccess { job = it }.onFailure { error = it.message ?: "Erreur" }
            sending = false
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(Modifier.safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Génération d'images", fontWeight = FontWeight.SemiBold, fontSize = 18.sp,
                        modifier = Modifier.padding(start = 8.dp).weight(1f))
                    IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Fermer") }
                }
                LazyVerticalGrid(GridCells.Fixed(2), Modifier.fillMaxSize().padding(horizontal = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 90.dp)) {  // sur certains téléphones, le bas de la fenêtre dépasse de l'écran
                    item(span = { GridItemSpan(maxLineSpan) }) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedTextField(prompt, { prompt = it.take(1000) }, Modifier.fillMaxWidth(), minLines = 2, maxLines = 6, keyboardOptions = Sentences,
                                label = { Text("Décris l'image") }, placeholder = { Text("Un phare dans la tempête, style aquarelle") })
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("carre" to "Carré", "portrait" to "Portrait", "paysage" to "Paysage", "" to "Autre").forEach { (key, name) ->
                                    FilterChip(selected = format == key, onClick = { format = key }, label = { Text(name, maxLines = 1) })
                                }
                            }
                            if (format.isEmpty()) OutlinedTextField(exact, { exact = it.take(20) }, Modifier.fillMaxWidth(), singleLine = true,
                                label = { Text("Format exact") }, placeholder = { Text("16:9 ou 1920x1080") })
                            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                listOf("petite" to "Petite", "normale" to "Normale", "grande" to "Grande").forEach { (key, name) ->
                                    FilterChip(selected = size == key, onClick = { size = key }, label = { Text(name) })
                                }
                            }
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f).padding(end = 8.dp)) {
                                    Text("Enrichir ma description", fontSize = 15.sp)
                                    Text(if (rich) "Fillipe ajoute lumière, style et cadrage" else "Ta phrase est suivie à la lettre",
                                        fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                Switch(rich, { rich = it })
                            }
                            if (estimate.isNotEmpty()) Text(estimate, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Button(onClick = ::create, enabled = prompt.isNotBlank() && wanted.isNotEmpty() && !running && !sending, modifier = Modifier.fillMaxWidth()) {
                                Text(if (running) "Création en cours…" else "Créer l'image")
                            }
                            error?.let { Text("⚠ $it", color = MaterialTheme.colorScheme.error, fontSize = 14.sp) }
                        }
                    }
                    job?.takeIf { it.running }?.let { j ->
                        item(span = { GridItemSpan(maxLineSpan) }) {
                            Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                                val preview = remember(j.step, j.preview?.size) {
                                    j.preview?.let { BitmapFactory.decodeByteArray(it, 0, it.size)?.asImageBitmap() }
                                }
                                ImageProgress(ImageGen(
                                    note = j.status + (if (preview != null && j.step > 0) " étape ${j.step}/${j.steps}" else "") +
                                        (if (j.left > 4) " · encore ${duration(j.left)} environ" else ""),
                                    ratio = j.ratio, preview = preview,
                                    progress = if (j.step > 0) j.step.toFloat() / j.steps else null))
                                TextButton(onClick = { scope.launch { runCatching { vm.api.stopImage() }; refresh(true) } }) { Text("Arrêter") }
                            }
                        }
                    }
                    if (images?.isEmpty() == true && !running) item(span = { GridItemSpan(maxLineSpan) }) {
                        Text("Tes images apparaîtront ici, et aussi sur le site.", color = MaterialTheme.colorScheme.onSurfaceVariant,
                            fontSize = 14.sp, modifier = Modifier.padding(vertical = 12.dp))
                    }
                    items(images.orEmpty(), key = { it.id }) { img ->
                        Thumb(vm, img, onOpen = { viewing = img to it },
                            onReuse = {
                                prompt = img.prompt; rich = img.rich; size = img.size
                                if (img.format in listOf("carre", "portrait", "paysage")) format = img.format else { format = ""; exact = img.format }
                            }, onDelete = { deleting = img })
                    }
                }
            }
        }
        viewing?.let { (img, bitmap) -> ImageViewer(vm, img.path, img.title, bitmap) { viewing = null } }
        deleting?.let { img ->
            AlertDialog(
                onDismissRequest = { deleting = null },
                title = { Text("Supprimer cette image ?") },
                text = { Text("« ${img.title} » sera supprimée de l'appli et du site.") },
                confirmButton = {
                    TextButton(onClick = {
                        deleting = null
                        scope.launch {
                            runCatching { vm.api.deleteImage(img.id) }.onFailure { error = it.message }
                            refresh(true)
                        }
                    }) { Text("Supprimer") }
                },
                dismissButton = { TextButton(onClick = { deleting = null }) { Text("Annuler") } },
            )
        }
    }
}

/** Arrondi à 5 s : « 45 s », « 1 min 20 ». */
private fun duration(seconds: Int): String {
    val s = ((seconds + 2) / 5 * 5).coerceAtLeast(5)
    return if (s < 60) "$s s" else "${s / 60} min %02d".format(s % 60)
}

@Composable
private fun Thumb(vm: ChatViewModel, img: Api.MyImage, onOpen: (ImageBitmap) -> Unit, onReuse: () -> Unit, onDelete: () -> Unit) {
    var menu by remember { mutableStateOf(false) }
    val bitmap by produceState(WebImages.cache.get(img.path), img.path) {
        if (value == null) value = withContext(Dispatchers.IO) {
            runCatching { WebImages.decode(vm.api.webImage(img.path)) }.getOrNull()?.also { WebImages.cache.put(img.path, it) }
        }
    }
    Box(Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(10.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
        bitmap?.let { b ->
            Image(b, contentDescription = img.title, contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize().clickable { onOpen(b) })
        }
        Box(Modifier.align(Alignment.TopEnd)) {
            IconButton(onClick = { menu = true }) {
                Icon(Icons.Default.MoreVert, "Options de l'image", tint = Color.White,
                    modifier = Modifier.background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(50)).padding(3.dp))
            }
            DropdownMenu(expanded = menu, onDismissRequest = { menu = false }) {
                DropdownMenuItem(text = { Text("Reprendre la description") }, onClick = { menu = false; onReuse() })
                DropdownMenuItem(text = { Text("Supprimer") }, onClick = { menu = false; onDelete() })
            }
        }
    }
}

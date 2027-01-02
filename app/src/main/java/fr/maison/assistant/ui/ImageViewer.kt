package fr.maison.assistant.ui

import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.os.Environment
import android.provider.MediaStore
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Download
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.FileProvider
import fr.maison.assistant.ChatViewModel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Image en plein écran : pincer pour zoomer, double-toucher pour revenir, enregistrer dans la galerie ou partager. */
@Composable
fun ImageViewer(vm: ChatViewModel, path: String, alt: String, bitmap: ImageBitmap, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var scale by remember { mutableFloatStateOf(1f) }
    var offset by remember { mutableStateOf(Offset.Zero) }
    var busy by remember { mutableStateOf(false) }
    // Image retouchée par Fillipe : l'original, sans les modifications.
    var original by remember { mutableStateOf<String?>(null) }
    var originalBitmap by remember { mutableStateOf<ImageBitmap?>(null) }
    var showOriginal by remember { mutableStateOf(false) }
    var choosing by remember { mutableStateOf(false) }
    LaunchedEffect(path) { original = runCatching { vm.api.originalImage(path) }.getOrNull() }

    fun swap() {
        val first = original ?: return
        if (showOriginal || originalBitmap != null) { showOriginal = !showOriginal; return }
        if (busy) return
        busy = true
        scope.launch {
            originalBitmap = runCatching { withContext(Dispatchers.IO) { WebImages.decode(vm.api.webImage(first)) } }.getOrNull()
            busy = false
            if (originalBitmap != null) showOriginal = true
            else Toast.makeText(context, "Original indisponible", Toast.LENGTH_SHORT).show()
        }
    }

    fun run(from: String = path, action: suspend (ByteArray) -> String) {
        if (busy) return
        busy = true
        scope.launch {
            val msg = runCatching { action(withContext(Dispatchers.IO) { vm.api.webImage(from) }) }
                .getOrElse { "Impossible : ${it.message}" }
            busy = false
            Toast.makeText(context, msg, Toast.LENGTH_SHORT).show()
        }
    }

    Dialog(onDismissRequest = onDismiss, properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false)) {
        Box(Modifier.fillMaxSize().background(Color.Black)) {
            Image(originalBitmap?.takeIf { showOriginal } ?: bitmap, contentDescription = alt, contentScale = ContentScale.Fit,
                modifier = Modifier.fillMaxSize()
                    .pointerInput(Unit) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            scale = (scale * zoom).coerceIn(1f, 6f)
                            offset = if (scale == 1f) Offset.Zero else offset + pan
                        }
                    }
                    .pointerInput(Unit) {
                        detectTapGestures(onDoubleTap = { scale = if (scale > 1f) 1f else 2.5f; offset = Offset.Zero })
                    }
                    .graphicsLayer { scaleX = scale; scaleY = scale; translationX = offset.x; translationY = offset.y })
            // En haut : sur certains téléphones, le bas d'une fenêtre plein écran dépasse sous la barre de navigation.
            Column(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Color.Black.copy(alpha = 0.45f)).safeDrawingPadding()
                .padding(horizontal = 4.dp)) { Row(verticalAlignment = Alignment.CenterVertically) {
                Text(alt, color = Color.White, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.weight(1f).padding(start = 12.dp))
                Box {
                    IconButton(onClick = { if (original != null) choosing = true else run { saveToGallery(context, it, alt) } }, enabled = !busy) {
                        Icon(Icons.Default.Download, "Enregistrer dans la galerie", tint = Color.White)
                    }
                    DropdownMenu(expanded = choosing, onDismissRequest = { choosing = false }) {
                        DropdownMenuItem(text = { Text("✏️ Version modifiée") },
                            onClick = { choosing = false; run { saveToGallery(context, it, alt) } })
                        DropdownMenuItem(text = { Text("🖼️ Original") },
                            onClick = { choosing = false; run(original ?: path) { saveToGallery(context, it, "$alt - original") } })
                    }
                }
                IconButton(onClick = { run(original?.takeIf { showOriginal } ?: path) { share(context, it); "Partage…" } }, enabled = !busy) {
                    Icon(Icons.Default.Share, "Partager", tint = Color.White)
                }
                IconButton(onClick = onDismiss) { Icon(Icons.Default.Close, "Fermer", tint = Color.White) }
            }
                if (original != null) TextButton(onClick = { swap() }, enabled = !busy) {
                    Text(if (showOriginal) "✏️ Voir la version modifiée" else "🖼️ Voir l'original", color = Color.White)
                }
            }
        }
    }
}

/** Dans Images/Assistant (galerie) : pas de permission nécessaire depuis Android 10. */
private suspend fun saveToGallery(context: Context, bytes: ByteArray, alt: String): String = withContext(Dispatchers.IO) {
    val base = alt.replace(Regex("[^\\p{L}\\p{N} _-]"), "").trim().take(40).ifBlank { "image" }
    val values = ContentValues().apply {
        put(MediaStore.Images.Media.DISPLAY_NAME, "$base-${System.currentTimeMillis() / 1000}.jpg")
        put(MediaStore.Images.Media.MIME_TYPE, "image/jpeg")
        put(MediaStore.Images.Media.RELATIVE_PATH, Environment.DIRECTORY_PICTURES + "/Assistant")
        put(MediaStore.Images.Media.IS_PENDING, 1)
    }
    val resolver = context.contentResolver
    val uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values) ?: error("galerie indisponible")
    runCatching {
        resolver.openOutputStream(uri)!!.use { it.write(bytes) }
        resolver.update(uri, ContentValues().apply { put(MediaStore.Images.Media.IS_PENDING, 0) }, null, null)
    }.onFailure { resolver.delete(uri, null, null); throw it }
    "Image enregistrée dans Images › Assistant"
}

private suspend fun share(context: Context, bytes: ByteArray) {
    val file = withContext(Dispatchers.IO) {
        File(context.cacheDir, "partage").apply { mkdirs() }.resolve("image.jpg").apply { writeBytes(bytes) }
    }
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
    val send = Intent(Intent.ACTION_SEND).setType("image/jpeg").putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, "Partager l'image").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}

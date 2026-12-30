package fr.maison.assistant.ui

import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import android.widget.Toast
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.maison.assistant.ChatViewModel
import fr.maison.assistant.Msg
import fr.maison.assistant.Reels
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private val InstaColors = Brush.linearGradient(listOf(Color(0xFFFEDA75), Color(0xFFFA7E1E), Color(0xFFD62976), Color(0xFF962FBF), Color(0xFF4F5BD5)))
/** Miniatures déjà chargées : la conversation défile sans les redemander au site. */
private val covers = LruCache<Int, ImageBitmap>(12)

/** Réel partagé, comme dans une conversation Instagram : auteur, grande miniature (un appui ouvre le réel), puis le petit mot. */
@Composable
internal fun ReelCard(vm: ChatViewModel, m: Msg, video: Int) {
    val context = LocalContext.current
    val colors = MaterialTheme.colorScheme
    val (caption, link) = Reels.parse(m.text)
    val cover by produceState(covers.get(video), video) {
        if (value == null) value = runCatching {
            val bytes = vm.api.image(video)
            withContext(Dispatchers.Default) { BitmapFactory.decodeByteArray(bytes, 0, bytes.size)?.asImageBitmap() }
        }.getOrNull()?.also { covers.put(video, it) }
    }
    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Column(Modifier.width(120.dp).clip(RoundedCornerShape(14.dp)).background(colors.surfaceVariant)
            .clickable(enabled = link.isNotEmpty(), onClickLabel = "Ouvrir dans Instagram") { openReel(context, link) }) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 7.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Box(Modifier.size(20.dp).background(InstaColors, CircleShape), contentAlignment = Alignment.Center) {
                    Text(m.author.firstOrNull()?.uppercase() ?: "🎬", color = Color.White, fontSize = 11.sp, lineHeight = 12.sp, fontWeight = FontWeight.SemiBold)
                }
                Text(m.author.ifBlank { "Réel" }, color = colors.onSurface, fontSize = 12.sp, fontWeight = FontWeight.SemiBold,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            // Place réservée dès le départ : la liste ne saute pas quand l'image arrive.
            Box(Modifier.fillMaxWidth().aspectRatio(9f / 16f).background(Color.Black), contentAlignment = Alignment.Center) {
                cover?.let { Image(it, "Miniature du réel", Modifier.fillMaxSize(), contentScale = ContentScale.Crop) }
                if (link.isNotEmpty()) Box(Modifier.size(34.dp).background(Color.Black.copy(alpha = 0.45f), CircleShape), contentAlignment = Alignment.Center) {
                    Icon(Icons.Default.PlayArrow, null, Modifier.size(22.dp), tint = Color.White)
                }
            }
        }
        if (caption.isNotEmpty()) Text(caption, color = colors.onPrimary,
            modifier = Modifier.widthIn(max = 320.dp).background(colors.primary, RoundedCornerShape(14.dp)).padding(10.dp))
    }
}

/** Ouvre le réel dans Instagram, sinon dans le navigateur. */
private fun openReel(context: Context, link: String) {
    val view = Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
    runCatching { context.startActivity(Intent(view).setPackage(Reels.INSTAGRAM)) }
        .recoverCatching { context.startActivity(view) }
        .onFailure { Toast.makeText(context, "Impossible d'ouvrir le réel", Toast.LENGTH_SHORT).show() }
}

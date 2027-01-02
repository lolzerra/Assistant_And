package fr.maison.assistant.ui

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.InputChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.maison.assistant.Attachment
import fr.maison.assistant.ChatViewModel
import fr.maison.assistant.Videos
import kotlin.math.roundToInt

/** Pièce jointe en attente. Pour une vidéo, un bouton ⋯ ouvre ses réglages (qualité, images par seconde). */
@Composable
fun AttachmentChip(vm: ChatViewModel, a: Attachment, size: Dp, thumb: @Composable (ImageBitmap, Dp) -> Unit) {
    var settings by remember { mutableStateOf(false) }
    Row(verticalAlignment = Alignment.CenterVertically) {
        InputChip(selected = false, onClick = { vm.removeAttachment(a) },
            label = { a.thumb?.let { thumb(it, size) } ?: Text(a.name?.let { "📄 $it" } ?: a.label, maxLines = 1) },
            trailingIcon = { Icon(Icons.Default.Close, "Retirer", Modifier.size(16.dp)) })
        val src = a.source
        if (a.video != null && src != null) {
            Spacer(Modifier.width(2.dp))
            Surface(onClick = { settings = true }, shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant) {
                Column(Modifier.padding(horizontal = 8.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                    Text("⋯", fontSize = 16.sp, fontWeight = FontWeight.Bold, lineHeight = 14.sp)
                    Text("${Videos.SIDE_NAMES[a.side] ?: "${a.side} px"} · ${a.fps} im/s", fontSize = 10.sp,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            if (settings) VideoSettingsDialog(a, src) { settings = false }
        }
    }
}

private fun fmtSec(s: Double): String {
    val r = s.roundToInt()
    return if (r < 60) "$r s" else "${r / 60} min ${"%02d".format(r % 60)}"
}

private fun fmtTok(n: Int) = if (n >= 10_000) "${(n / 1000.0).roundToInt()} k" else "%,d".format(n).replace(',', ' ')

@Composable
private fun VideoSettingsDialog(a: Attachment, src: Videos.Source, onClose: () -> Unit) {
    val sides = remember(src) { Videos.sidesFor(src) }
    var sideIndex by remember { mutableIntStateOf(sides.indexOf(a.side).takeIf { it >= 0 } ?: (sides.size - 1)) }
    var fps by remember { mutableIntStateOf(a.fps) }
    val side = sides[sideIndex]
    val p = Videos.plan(src, side, fps)
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("🎞️ Réglages de la vidéo") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text("${src.w}×${src.h} · ${fmtSec(src.seconds)}", fontSize = 13.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant)
                LabelRow("Qualité de l'image", "${Videos.SIDE_NAMES[side] ?: "$side px"} · ${p.w}×${p.h}")
                if (sides.size > 1) Slider(value = sideIndex.toFloat(), onValueChange = { sideIndex = it.roundToInt() },
                    valueRange = 0f..(sides.size - 1).toFloat(), steps = sides.size - 2)
                LabelRow("Images par seconde", "$fps image${if (fps > 1) "s" else ""}/s")
                Slider(value = fps.toFloat(), onValueChange = { fps = it.roundToInt() }, valueRange = 1f..24f, steps = 22)
                Surface(shape = RoundedCornerShape(10.dp), color = MaterialTheme.colorScheme.surfaceVariant) {
                    Column(Modifier.fillMaxWidth().padding(10.dp), verticalArrangement = Arrangement.spacedBy(3.dp)) {
                        Estimate("Durée lue", fmtSec(p.seconds) + if (p.cut) " sur ${fmtSec(src.seconds)}" else "")
                        Estimate("Images envoyées", "${p.frames}")
                        Estimate("Vues par le modèle à", "${p.modelW}×${p.modelH}" + if (p.reduced) " (réduites)" else "")
                        Estimate("Tokens", "≈ ${fmtTok(p.tokens)}")
                        Estimate("Lecture par le modèle", "≈ ${fmtSec(maxOf(1.0, p.readSeconds))}")
                    }
                }
                val notes = buildList {
                    if (p.reduced) add("Trop d'images pour cette qualité : le modèle les réduit. Baissez la qualité ou les images par seconde.")
                    if (p.cut) add("Seules les ${fmtSec(p.seconds)} du début sont lues" +
                        if (p.seconds < minOf(src.seconds, 120.0) - 1) " (768 images au plus)." else ".")
                    if (p.tokens > 40_000) add("Vidéo lourde : la réponse mettra du temps à démarrer.")
                }
                if (notes.isNotEmpty()) Text(notes.joinToString(" "), fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
            }
        },
        confirmButton = {
            TextButton(onClick = { a.side = side; a.fps = fps; onClose() }) { Text("Appliquer") }
        },
        dismissButton = {
            Row {
                TextButton(onClick = {
                    sideIndex = sides.indexOf(Videos.DEFAULT_SIDE).takeIf { it >= 0 } ?: (sides.size - 1)
                    fps = Videos.DEFAULT_FPS
                }) { Text("Par défaut") }
                TextButton(onClick = onClose) { Text("Annuler") }
            }
        },
    )
}

@Composable
private fun LabelRow(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 14.sp)
        Text(value, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}

@Composable
private fun Estimate(label: String, value: String) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
        Text(label, fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Text(value, fontSize = 13.sp, fontWeight = FontWeight.SemiBold)
    }
}

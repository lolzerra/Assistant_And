package fr.maison.assistant.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.maison.assistant.ImageGen

/** Image en cours de création : texte de l'étape, cadre noir où l'aperçu se précise, barre d'avancement en bas. */
@Composable
fun ImageProgress(gen: ImageGen) {
    val colors = MaterialTheme.colorScheme
    // Un aperçu arrive toutes les 5 s environ : la barre glisse entre deux au lieu de sauter.
    val shown by animateFloatAsState(gen.progress ?: 0f, tween(5000, easing = LinearEasing), label = "image")
    Column(Modifier.padding(vertical = 6.dp).widthIn(max = 300.dp)) {
        Text("🎨 ${gen.note}", color = colors.onSurfaceVariant, fontSize = 13.sp, modifier = Modifier.padding(bottom = 4.dp))
        Box(Modifier.fillMaxWidth().aspectRatio(gen.ratio).clip(RoundedCornerShape(10.dp)).background(Color.Black)) {
            gen.preview?.let { Image(it, "Image en cours", contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize()) }
            val bar = Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(5.dp)
            val track = Color.White.copy(alpha = 0.18f)
            if (gen.progress == null) LinearProgressIndicator(modifier = bar, color = colors.primary, trackColor = track)
            else LinearProgressIndicator(progress = { shown }, modifier = bar, color = colors.primary, trackColor = track)
        }
    }
}

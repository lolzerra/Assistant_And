package fr.maison.assistant.ui

import android.view.Gravity
import android.view.MotionEvent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Mic
import androidx.compose.material.icons.filled.OpenInFull
import androidx.compose.material.icons.filled.Stop
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.scale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.maison.assistant.ChatViewModel
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.abs

private val BUBBLE = 60.dp
private val MARGIN = 8.dp

/**
 * Panneau épuré : une simple bulle micro par-dessus l'appli en cours (carte, GPS…), sans rien qui cache la vue.
 * La fenêtre de l'activité est réduite à la bulle (et à la carte de réponse quand elle s'affiche) : le reste de
 * l'écran reste utilisable.
 *
 * - appui court : écoute / arrête l'écoute et envoie (coupe aussi la voix en cours) ;
 * - appui long puis glisser : déplace la bulle (place retenue en portrait et en paysage) ;
 * - glisser vers le bas (vers la droite en paysage) : panneau complet ;
 * - glisser vers le haut (vers la gauche en paysage) : ferme.
 *
 * @param place positionne la fenêtre : gravité, décalage x, décalage y (pixels écran).
 */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
fun CompactAssist(
    vm: ChatViewModel,
    screen: IntSize,
    place: (gravity: Int, x: Int, y: Int) -> Unit,
    onMic: () -> Unit,
    onExpand: () -> Unit,
    onClose: () -> Unit,
) {
    val density = LocalDensity.current
    val prefs = remember { vm.prefs }
    val landscape = screen.width > screen.height
    val b = with(density) { BUBBLE.toPx() }
    val m = with(density) { MARGIN.toPx() }

    fun clamp(o: Offset) = Offset(o.x.coerceIn(m, screen.width - b - m), o.y.coerceIn(m * 4, screen.height - b - m * 4))
    var pos by remember(landscape, screen) {
        val (fx, fy) = prefs.bubblePos(landscape)
        mutableStateOf(clamp(Offset(fx * screen.width, fy * screen.height)))
    }

    // Carte de l'échange : de la fin de la dictée jusqu'à ce qu'on la ferme ou qu'on reparle.
    var cardOpen by remember { mutableStateOf(false) }
    LaunchedEffect(vm.recording) { if (vm.recording) cardOpen = false }
    LaunchedEffect(vm.transcribing, vm.busy) { if (vm.transcribing || vm.busy) cardOpen = true }
    val showCard = cardOpen

    val right = pos.x + b / 2 > screen.width / 2
    val below = pos.y + b / 2 < screen.height / 2
    LaunchedEffect(pos, showCard, screen) {
        if (!showCard) place(Gravity.TOP or Gravity.START, pos.x.toInt(), pos.y.toInt())
        else place(
            (if (below) Gravity.TOP else Gravity.BOTTOM) or (if (right) Gravity.END else Gravity.START),
            (if (right) screen.width - pos.x - b else pos.x).toInt(),
            (if (below) pos.y else screen.height - pos.y - b).toInt(),
        )
    }
    val cardWidth = with(density) { ((if (right) pos.x + b else screen.width - pos.x) - m).toDp() }.coerceAtMost(420.dp)
    val cardHeight = with(density) { ((if (below) screen.height - pos.y - b else pos.y) - m * 6).toDp() }
        .coerceAtMost(with(density) { (screen.height * 0.55f).toDp() })

    // Gestes sur la bulle, en coordonnées écran (la fenêtre bouge avec le doigt).
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val slop = LocalViewConfiguration.current.touchSlop
    val longPress = LocalViewConfiguration.current.longPressTimeoutMillis
    val swipe = with(density) { 56.dp.toPx() }
    var downRaw by remember { mutableStateOf(Offset.Zero) }
    var startPos by remember { mutableStateOf(Offset.Zero) }
    var mode by remember { mutableStateOf(Gesture.NONE) }
    var holdJob by remember { mutableStateOf<Job?>(null) }
    val gestures = Modifier.pointerInteropFilter { e ->
        val raw = Offset(e.rawX, e.rawY)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRaw = raw; startPos = pos; mode = Gesture.NONE
                holdJob = scope.launch {
                    delay(longPress)
                    if (mode == Gesture.NONE) { mode = Gesture.MOVE; haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val d = raw - downRaw
                if (mode == Gesture.MOVE) pos = clamp(startPos + d)
                else if (mode == Gesture.NONE && d.getDistance() > slop) { mode = Gesture.SWIPE; holdJob?.cancel() }
            }
            MotionEvent.ACTION_UP -> {
                holdJob?.cancel()
                val d = raw - downRaw
                when (mode) {
                    Gesture.MOVE -> prefs.setBubblePos(landscape, pos.x / screen.width, pos.y / screen.height)
                    Gesture.SWIPE -> {
                        val main = if (landscape) d.x else d.y
                        val other = if (landscape) d.y else d.x
                        if (abs(main) > swipe && abs(main) > abs(other)) { if (main > 0) onExpand() else onClose() }
                    }
                    Gesture.NONE -> if (vm.busy && !vm.recording) vm.stop() else onMic()
                }
                mode = Gesture.NONE
            }
            MotionEvent.ACTION_CANCEL -> { holdJob?.cancel(); mode = Gesture.NONE }
        }
        true
    }

    Column(horizontalAlignment = if (right) Alignment.End else Alignment.Start, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (showCard && !below) ExchangeCard(vm, cardWidth, cardHeight, onExpand) { cardOpen = false }
        MicBubble(vm, gestures, moving = mode == Gesture.MOVE)
        if (showCard && below) ExchangeCard(vm, cardWidth, cardHeight, onExpand) { cardOpen = false }
    }
}

private enum class Gesture { NONE, MOVE, SWIPE }

@Composable
private fun MicBubble(vm: ChatViewModel, gestures: Modifier, moving: Boolean) {
    val colors = MaterialTheme.colorScheme
    val level by vm.micLevel.collectAsState()
    val bg = when {
        vm.recording -> colors.error
        else -> colors.primary
    }
    Box(
        Modifier.size(BUBBLE).scale(if (moving) 1.12f else if (vm.recording) 1f + 0.15f * level else 1f)
            .background(bg.copy(alpha = 0.92f), CircleShape).then(gestures),
        contentAlignment = Alignment.Center,
    ) {
        when {
            vm.transcribing || (vm.busy && !vm.recording) -> CircularProgressIndicator(Modifier.size(28.dp), color = colors.onPrimary, strokeWidth = 3.dp)
            vm.recording -> Icon(Icons.Default.Stop, "Arrêter l'écoute et envoyer", tint = colors.onError, modifier = Modifier.size(28.dp))
            else -> Icon(Icons.Default.Mic, "Parler", tint = colors.onPrimary, modifier = Modifier.size(28.dp))
        }
    }
}

/** Fenêtre flottante : la question, puis une roue avec l'étape en cours, puis la réponse. */
@Composable
private fun ExchangeCard(vm: ChatViewModel, width: androidx.compose.ui.unit.Dp, maxHeight: androidx.compose.ui.unit.Dp,
                         onExpand: () -> Unit, onDismiss: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val question = vm.messages.lastOrNull { it.user }
    val answer = vm.messages.lastOrNull()?.takeIf { !it.user }
    val scroll = rememberScrollState()
    LaunchedEffect(answer?.text?.length) { scroll.animateScrollTo(scroll.maxValue) }
    Surface(
        Modifier.width(width).heightIn(max = maxHeight),
        shape = RoundedCornerShape(16.dp), color = colors.surface.copy(alpha = 0.96f), tonalElevation = 3.dp, shadowElevation = 6.dp,
    ) {
        Column(Modifier.padding(start = 14.dp, end = 4.dp, bottom = 12.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    if (vm.transcribing) "…" else question?.text.orEmpty(),
                    Modifier.weight(1f).padding(top = 10.dp), fontWeight = FontWeight.SemiBold, maxLines = 3,
                )
                IconButton(onClick = onExpand, Modifier.size(36.dp)) { Icon(Icons.Default.OpenInFull, "Panneau complet", Modifier.size(18.dp)) }
                IconButton(onClick = onDismiss, Modifier.size(36.dp)) { Icon(Icons.Default.Close, "Masquer", Modifier.size(18.dp)) }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp).padding(end = 10.dp), color = colors.outline)
            Column(Modifier.padding(end = 10.dp).verticalScroll(scroll)) {
                val waiting = vm.transcribing || answer == null || (answer.pending && answer.text.isEmpty())
                if (waiting) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                        CircularProgressIndicator(Modifier.size(18.dp), strokeWidth = 2.dp)
                        Text(
                            when {
                                vm.transcribing -> "Transcription"
                                else -> answer?.steps?.lastOrNull() ?: answer?.phases?.lastOrNull()?.substringBefore(" ·") ?: "Envoi"
                            } + "…",
                            color = colors.onSurfaceVariant, fontSize = 14.sp,
                        )
                    }
                } else if (answer != null) {
                    RichText(vm, answer.text)
                    answer.actions.forEach { PhoneCard(it) }
                    answer.error?.let { Text("⚠ $it", color = colors.error, fontSize = 13.sp) }
                }
                vm.notice?.let { Text(it, color = colors.error, fontSize = 13.sp) }
            }
        }
    }
}

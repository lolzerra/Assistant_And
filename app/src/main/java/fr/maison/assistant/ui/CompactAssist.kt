package fr.maison.assistant.ui

import android.graphics.Paint
import android.os.Build
import android.view.Gravity
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.text.style.TextOverflow
import android.view.MotionEvent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.lightColorScheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInteropFilter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.maison.assistant.ChatViewModel
import fr.maison.assistant.Msg
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Zone de la bulle, collée au bord de l'écran : micro + particules derrière. */
private val FIELD_W = 76.dp
private val FIELD_H = 240.dp
/** Distance du centre du micro au bord de l'écran. */
private val MIC_INSET = 20.dp
private val MIC = 38.dp
/** Largeur ajoutée à la zone pendant le jaillissement des particules. */
private val BURST_EXTRA = 40.dp
private const val BURST_RAYS = 60
private val MARGIN = 8.dp
private val BUBBLE_PAD = 13.dp

private val RED = Color(0xFFF0101E)
private val INK = Color(0xFF111111)
private val OUTLINE = Color(0xFF4A4A4A)
private val ORANGE = Color(0xFFFF6A14)

/**
 * Panneau épuré : un micro qui sort du bord de l'écran le plus proche, avec des particules derrière lui,
 * par-dessus l'appli en cours (carte, GPS…). La fenêtre de l'activité est réduite à cette zone (et à la
 * conversation quand elle s'affiche) : le reste de l'écran reste utilisable.
 *
 * - appui court : écoute / arrête l'écoute et envoie (coupe aussi la voix en cours) ;
 * - appui long puis glisser : déplace le micro, qui se recolle au bord le plus proche (retenu en portrait et en paysage) ;
 * - glisser vers le bas (vers la droite en paysage) : panneau complet ;
 * - glisser vers le haut (vers la gauche en paysage) : ferme.
 * - un appui sur la conversation la masque.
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
    /** Augmente à chaque appel du raccourci (la fenêtre peut être réutilisée) : le micro ressort et jaillit. */
    appear: Int = 0,
) {
    val density = LocalDensity.current
    val prefs = remember { vm.prefs }
    val landscape = screen.width > screen.height
    val fw = with(density) { FIELD_W.toPx() }
    val fh = with(density) { FIELD_H.toPx() }
    val m = with(density) { MARGIN.toPx() }

    fun clampTop(y: Float) = y.coerceIn(m * 4, screen.height - fh - m * 4)
    // Bord choisi (droite / gauche) et hauteur du haut de la zone.
    var right by remember(landscape, screen) { mutableStateOf(prefs.bubblePos(landscape).first > 0.5f) }
    var top by remember(landscape, screen) { mutableStateOf(clampTop(prefs.bubblePos(landscape).second * screen.height)) }
    // Pendant un déplacement : coin haut-gauche libre de la zone (sinon null, collée au bord).
    var drag by remember { mutableStateOf<Offset?>(null) }

    // Conversation : de la fin de la dictée jusqu'à ce qu'on la masque ou qu'on reparle.
    var convOpen by remember { mutableStateOf(false) }
    LaunchedEffect(vm.recording) { if (vm.recording) convOpen = false }
    LaunchedEffect(vm.transcribing, vm.busy) { if (vm.transcribing || vm.busy) convOpen = true }
    // « Je n'ai rien entendu »… : affiché quelques secondes.
    var noticeShown by remember { mutableStateOf(false) }
    LaunchedEffect(vm.notice) {
        if (vm.notice != null && !vm.recording) { noticeShown = true; delay(4000); noticeShown = false }
    }
    val showConv = drag == null && (convOpen || (noticeShown && vm.notice != null))
    // Grande vue d'une réponse longue (appui dessus) : question en haut, réponse sur toute la hauteur, qui défile.
    var big by remember { mutableStateOf(false) }
    if (!convOpen && big) big = false

    val below = top + fh / 2 < screen.height / 2
    val side = if (right) Gravity.END else Gravity.START
    LaunchedEffect(drag, top, right, showConv, big, screen) {
        val d = drag
        when {
            d != null -> place(Gravity.TOP or Gravity.START, d.x.toInt(), d.y.toInt())
            showConv && big -> place(Gravity.TOP or side, 0, (m * 4).toInt())
            !showConv -> place(Gravity.TOP or side, 0, top.toInt())
            else -> place((if (below) Gravity.TOP else Gravity.BOTTOM) or side, 0,
                (if (below) top else screen.height - top - fh).toInt())
        }
    }
    val convWidth = with(density) { (screen.width - fw - m).toDp() }.coerceAtMost(if (landscape) 420.dp else 380.dp)
    val convHeight = with(density) { (screen.height * 0.6f).toDp() }

    // Gestes, en coordonnées écran (la fenêtre bouge avec le doigt).
    val scope = rememberCoroutineScope()
    val haptic = LocalHapticFeedback.current
    val slop = LocalViewConfiguration.current.touchSlop
    val longPress = LocalViewConfiguration.current.longPressTimeoutMillis
    val swipe = with(density) { 56.dp.toPx() }
    var downRaw by remember { mutableStateOf(Offset.Zero) }
    var startCorner by remember { mutableStateOf(Offset.Zero) }
    var mode by remember { mutableStateOf(Gesture.NONE) }
    var holdJob by remember { mutableStateOf<Job?>(null) }
    val gestures = Modifier.pointerInteropFilter { e ->
        val raw = Offset(e.rawX, e.rawY)
        when (e.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                downRaw = raw; mode = Gesture.NONE
                startCorner = Offset(if (right) screen.width - fw else 0f, top)
                holdJob = scope.launch {
                    delay(longPress)
                    if (mode == Gesture.NONE) { mode = Gesture.MOVE; drag = startCorner; haptic.performHapticFeedback(HapticFeedbackType.LongPress) }
                }
            }
            MotionEvent.ACTION_MOVE -> {
                val d = raw - downRaw
                if (mode == Gesture.MOVE) {
                    val c = startCorner + d
                    drag = Offset(c.x.coerceIn(0f, screen.width - fw), clampTop(c.y))
                    right = c.x + fw / 2 > screen.width / 2
                } else if (mode == Gesture.NONE && d.getDistance() > slop) { mode = Gesture.SWIPE; holdJob?.cancel() }
            }
            MotionEvent.ACTION_UP -> {
                holdJob?.cancel()
                val d = raw - downRaw
                when (mode) {
                    Gesture.MOVE -> {
                        drag?.let { top = it.y }
                        drag = null
                        prefs.setBubblePos(landscape, if (right) 1f else 0f, top / screen.height)
                    }
                    Gesture.SWIPE -> {
                        val main = if (landscape) d.x else d.y
                        val other = if (landscape) d.y else d.x
                        if (abs(main) > swipe && abs(main) > abs(other)) { if (main > 0) onExpand() else onClose() }
                    }
                    Gesture.NONE -> if (vm.busy && !vm.recording) vm.stop() else onMic()
                }
                mode = Gesture.NONE
            }
            MotionEvent.ACTION_CANCEL -> {
                holdJob?.cancel()
                drag = null
                mode = Gesture.NONE
            }
        }
        true
    }

    val bigView = showConv && big
    val field: @Composable () -> Unit = {
        // Grande vue : la fenêtre part du haut de l'écran, le micro garde sa place.
        Box(if (bigView) Modifier.padding(top = with(density) { (top - m * 4).toDp() }) else Modifier) {
            MicField(vm, right, gestures, moving = mode == Gesture.MOVE, appear = appear)
        }
    }
    val conv: @Composable () -> Unit = {
        if (showConv) Conversation(
            vm, convOpen, right, big,
            width = if (big) with(density) { (screen.width - fw - m).toDp() }.coerceAtMost(if (landscape) 720.dp else 2000.dp) else convWidth,
            maxHeight = if (big) with(density) { (screen.height - m * 8).toDp() } else convHeight,
            onBig = { big = it },
        ) { convOpen = false; noticeShown = false }
    }
    Row(verticalAlignment = if (below || bigView) Alignment.Top else Alignment.Bottom) {
        if (right) { conv(); field() } else { field(); conv() }
    }
}

private enum class Gesture { NONE, MOVE, SWIPE }

// ---------- Micro et particules ----------

/** Zone collée au bord : particules rouges qui tourbillonnent derrière le micro pendant l'écoute, puis s'endorment. */
@Composable
private fun MicField(vm: ChatViewModel, right: Boolean, gestures: Modifier, moving: Boolean, appear: Int) {
    val density = LocalDensity.current
    val level by vm.micLevel.collectAsState()
    val energy by rememberUpdatedState(
        when {
            vm.recording -> 0.55f + 0.9f * level
            else -> 0.1f
        }
    )
    val particles = remember { Particles(240, density.density) }
    // Éveil des particules : vives en écoute ; 10 s après, elles s'endorment doucement puis l'animation s'arrête
    // (plus aucun calcul ni dessin : pas de batterie dépensée pendant un long trajet).
    val awake = remember { Animatable(1f) }
    LaunchedEffect(vm.recording) {
        if (vm.recording) awake.animateTo(1f, tween(300))
        else { delay(10_000); awake.animateTo(0f, tween(3000, easing = FastOutSlowInEasing)) }
    }
    val running = awake.value > 0f
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(running) { while (running) withFrameNanos { frame = it } }

    // À chaque appel : le micro sort du bord, puis les particules jaillissent de lui en éventail.
    val slide = remember { Animatable(1f) }
    val burst = remember { Animatable(0f) }
    var bursting by remember { mutableStateOf(true) }
    LaunchedEffect(appear) {
        bursting = true
        awake.snapTo(1f)
        slide.snapTo(1f)
        launch { slide.animateTo(0f, tween(380, easing = FastOutSlowInEasing)) }
        delay(220)  // le micro est presque sorti : l'éventail se voit en entier
        particles.burst(with(density) { MIC_INSET.toPx() })
        burst.snapTo(1f)
        burst.animateTo(0f, tween(1500, easing = FastOutSlowInEasing))
        bursting = false
    }
    val fwPx = with(density) { FIELD_W.toPx() }

    Box(
        // Pendant le jaillissement, la zone est plus large (un seul changement de taille, à la fin).
        Modifier.size(if (bursting) FIELD_W + BURST_EXTRA else FIELD_W, FIELD_H)
            .graphicsLayer { translationX = slide.value * fwPx * (if (right) 1f else -1f) }
            .then(gestures),
    ) {
        Canvas(Modifier.fillMaxSize()) {
            if (awake.value > 0f) {
                val b = burst.value
                particles.step(frame, size.width, size.height, FIELD_W.toPx(), size.height / 2,
                    energy * (0.3f + 0.7f * awake.value) + 0.3f * b, b)
                drawIntoCanvas { particles.draw(it.nativeCanvas, awake.value, right) }
            }
        }
        val pulse = if (vm.recording) 1f + 0.12f * level else if (moving) 1.12f else 1f
        MicIcon(
            vm.recording, thinking = vm.busy || vm.transcribing,
            modifier = Modifier.align(if (right) Alignment.CenterEnd else Alignment.CenterStart)
                .padding(start = if (right) 0.dp else MIC_INSET - MIC / 2, end = if (right) MIC_INSET - MIC / 2 else 0.dp)
                .size(MIC)
                .graphicsLayer { scaleX = pulse; scaleY = pulse },
        )
    }
}

/** Micro dessiné : capsule (rouge quand il écoute), arceau et pied noirs, léger contour gris foncé pour une carte sombre. */
@Composable
private fun MicIcon(recording: Boolean, thinking: Boolean, modifier: Modifier) {
    var frame by remember { mutableLongStateOf(0L) }
    if (thinking) LaunchedEffect(Unit) { while (true) withFrameNanos { frame = it } }
    Canvas(modifier) {
        val s = size.minDimension
        val capsule = when {
            recording -> RED
            thinking -> lerpGray(0.15f + 0.35f * ((sin(frame / 1.8e8) + 1) / 2).toFloat())
            else -> INK
        }
        val w = s * 0.30f
        val h = s * 0.50f
        val capTopLeft = Offset((s - w) / 2, s * 0.04f)
        val stroke = s * 0.085f
        val halo = stroke + s * 0.05f
        val arcTopLeft = Offset(s * 0.20f, s * 0.20f)
        val arcSize = Size(s * 0.60f, s * 0.50f)
        val stemTop = Offset(s / 2, s * 0.70f)
        val stemBottom = Offset(s / 2, s * 0.94f)
        // Léger contour gris foncé : se détache d'un fond noir sans faire de halo
        drawRoundRect(OUTLINE, capTopLeft - Offset(s * 0.025f, s * 0.025f), Size(w + s * 0.05f, h + s * 0.05f), CornerRadius(w))
        drawArc(OUTLINE, 0f, 180f, false, arcTopLeft, arcSize, style = Stroke(halo, cap = StrokeCap.Round))
        drawLine(OUTLINE, stemTop, stemBottom, halo, StrokeCap.Round)
        // Micro
        drawArc(INK, 0f, 180f, false, arcTopLeft, arcSize, style = Stroke(stroke, cap = StrokeCap.Round))
        drawLine(INK, stemTop, stemBottom, stroke, StrokeCap.Round)
        drawRoundRect(capsule, capTopLeft, Size(w, h), CornerRadius(w / 2))
    }
}

private fun lerpGray(v: Float) = Color(v, v, v)

/**
 * Particules emportées par un champ de courants qui ondule dans le temps : chacune laisse une courte traînée,
 * ce qui dessine des filaments façon marbrure. Dessinées en lots par niveau d'opacité (peu d'appels de dessin).
 * x est compté depuis le bord de l'écran (la zone peut changer de largeur sans déplacer les particules).
 */
private class Particles(private val count: Int, private val density: Float) {
    private val trail = 9
    private val xs = Array(count) { FloatArray(trail) }
    private val ys = Array(count) { FloatArray(trail) }
    private val age = IntArray(count)
    private val life = IntArray(count)
    private val head = IntArray(count)
    private val filled = IntArray(count)
    // Jaillissement : vitesse propre et virage de chaque rayon de l'éventail.
    private val vx = FloatArray(count)
    private val vy = FloatArray(count)
    private val turn = FloatArray(count)
    private var w = 0f
    private var h = 0f
    private var band = 0f
    private var cy = 0f
    private var t = 0f
    private var lastFrame = 0L
    private var smoothEnergy = 0.2f
    private var started = false
    private var pendingBurst = false
    private val buckets = 4
    private val lines = Array(buckets) { FloatArray(count * (trail - 1) * 4) }
    private val used = IntArray(buckets)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    private fun spawn(i: Int, fromBurst: Boolean = false) {
        vx[i] = 0f; vy[i] = 0f
        if (fromBurst) {
            // Éventail : part du micro, dans toutes les directions vers l'écran (du haut au bas), en s'incurvant.
            val a = (Random.nextFloat() * 2 - 1) * 1.65f
            val v = density * 3.6f * (0.7f + 0.6f * Random.nextFloat())
            vx[i] = cos(a) * v; vy[i] = sin(a) * v
            turn[i] = (Random.nextFloat() * 2 - 1) * 0.035f
            val x0 = origin + density * 2f * (Random.nextFloat() - 0.5f)
            val y0 = cy + (Random.nextFloat() * 2 - 1) * density * 3f
            for (k in 0 until trail) { xs[i][k] = x0; ys[i][k] = y0 }
            head[i] = 0; filled[i] = 1; age[i] = 0
            life[i] = 45 + Random.nextInt(35)
            return
        }
        // Le long du bord de l'écran : serré contre le bord, étiré en hauteur, plus dense au niveau du micro.
        val x = band * Random.nextFloat() * Random.nextFloat()
        val y = cy + (Random.nextFloat() + Random.nextFloat() + Random.nextFloat() - 1.5f) * h * 0.55f
        for (k in 0 until trail) { xs[i][k] = x; ys[i][k] = y }
        head[i] = 0
        filled[i] = 1
        age[i] = 0
        life[i] = (if (fromBurst) 70 else 50) + Random.nextInt(110)
    }

    /** Toutes les particules repartent du bord en même temps : elles jaillissent avec le micro. */
    private var origin = 0f
    private var lastBurst = 0f

    fun burst(fromEdge: Float) { origin = fromEdge; pendingBurst = true }

    fun step(frame: Long, width: Float, height: Float, bandWidth: Float, centerY: Float, energy: Float, burst: Float) {
        if (frame == lastFrame) return
        lastBurst = burst
        w = width; h = height; band = bandWidth; cy = centerY
        if (pendingBurst) {
            // Une soixantaine de rayons ; les autres particules ne naissent qu'ensuite, le long du bord.
            for (i in 0 until count) { if (i < BURST_RAYS) spawn(i, fromBurst = true) else { spawn(i); age[i] = -Random.nextInt(60) } }
            pendingBurst = false; started = true
        }
        if (!started) { for (i in 0 until count) { spawn(i); age[i] = Random.nextInt(life[i]) }; started = true }
        lastFrame = frame
        smoothEnergy += (energy - smoothEnergy) * 0.12f
        t += 0.010f + 0.03f * smoothEnergy
        val speed = density * (0.35f + 2.4f * smoothEnergy.coerceAtMost(1.6f))
        val scale = 0.018f / density
        for (i in 0 until count) {
            val hi = head[i]
            val x = xs[i][hi]
            val y = ys[i][hi]
            val u = x * scale
            val v = y * scale
            val n = sin(u * 1.7f + t * 0.6f) + sin(v * 2.3f - t * 0.4f) +
                sin((u + v) * 1.1f + t * 0.9f) + 0.5f * sin(u * 3.7f - v * 2.9f + t * 1.4f)
            val ang = n * PI.toFloat()
            // Courants surtout verticaux, un léger rappel vers le bord ; au jaillissement, une poussée vers l'écran.
            val calm = if (vx[i] != 0f || vy[i] != 0f) 0.25f else 1f
            val toEdge = -x * 0.012f * calm
            if (vx[i] != 0f || vy[i] != 0f) {
                // Rayon de l'éventail : tourne un peu et ralentit.
                val c = cos(turn[i]); val sn = sin(turn[i])
                val rx = vx[i] * c - vy[i] * sn; val ry = vx[i] * sn + vy[i] * c
                vx[i] = rx * 0.93f; vy[i] = ry * 0.93f
            }
            val nx = x + cos(ang) * speed * 0.45f * calm + toEdge + vx[i]
            val ny = y + sin(ang) * speed * calm + vy[i]
            age[i]++
            if (age[i] <= 0) continue  // pas encore née (après le jaillissement)
            if (age[i] > life[i] || nx < -4 || ny < -4 || nx > w + 4 || ny > h + 4) { spawn(i); continue }
            val nh = (hi + 1) % trail
            xs[i][nh] = nx; ys[i][nh] = ny
            head[i] = nh
            if (filled[i] < trail) filled[i]++
        }
    }

    /** 0 au bord de l'écran et au niveau du micro, 1 loin du bord ou en haut / en bas de la zone. */
    private fun distance(x: Float, y: Float): Float {
        val dx = x / maxOf(band, 1f) * (band / maxOf(w, 1f)).coerceAtLeast(0.55f)
        val dy = abs(y - cy) / (h / 2)
        return sqrt(dx * dx * 1.2f + dy * dy)
    }

    fun draw(canvas: android.graphics.Canvas, opacity: Float, edgeRight: Boolean) {
        used.fill(0)
        for (i in 0 until count) {
            val n = filled[i]
            if (n < 2) continue
            val hi = head[i]
            if (age[i] <= 0) continue
            val fade = sin(PI.toFloat() * age[i] / life[i]).coerceAtLeast(0f)
            val v = fade * (1f - distance(xs[i][hi], ys[i][hi]) * 0.9f).coerceIn(0f, 1f)
            val b = (v * buckets).toInt().coerceIn(0, buckets - 1)
            if (v < 0.05f) continue
            val arr = lines[b]
            var k = (hi - n + 1 + trail) % trail
            for (s in 0 until n - 1) {
                val k2 = (k + 1) % trail
                val o = used[b]
                val x1 = xs[i][k]; val x2 = xs[i][k2]
                arr[o] = if (edgeRight) w - x1 else x1; arr[o + 1] = ys[i][k]
                arr[o + 2] = if (edgeRight) w - x2 else x2; arr[o + 3] = ys[i][k2]
                used[b] = o + 4
                k = k2
            }
        }
        // Pendant le jaillissement, les rayons sont plus vifs.
        val base = ((0.25f + 0.75f * smoothEnergy.coerceAtMost(1f)) * (1f + 1.5f * lastBurst)).coerceAtMost(1f) * opacity
        paint.strokeWidth = density * (0.8f + 0.5f * smoothEnergy.coerceAtMost(1f))
        for (b in 0 until buckets) {
            if (used[b] == 0) continue
            // Orange pâle en bordure de nuage, rouge vif au cœur.
            val f = b / (buckets - 1f)
            val c = Color(
                ORANGE.red + (RED.red - ORANGE.red) * f, ORANGE.green + (RED.green - ORANGE.green) * f,
                ORANGE.blue + (RED.blue - ORANGE.blue) * f,
            )
            paint.color = android.graphics.Color.argb(
                (255 * base * (b + 1) / buckets).toInt().coerceIn(0, 255),
                (c.red * 255).toInt(), (c.green * 255).toInt(), (c.blue * 255).toInt(),
            )
            canvas.drawLines(lines[b], 0, used[b], paint)
        }
    }
}

// ---------- Conversation ----------

/** Couleurs des bulles : thème clair (texte noir) ou sombre (texte blanc). */
private class ConvColors(val question: Color, val answer: Color, val text: Color, val soft: Color, val error: Color,
                         val scheme: androidx.compose.material3.ColorScheme)

private val LightConv = ConvColors(
    question = Color(0xFFF6F6F6).copy(alpha = 0.62f), answer = Color(0xFFF2F1FD).copy(alpha = 0.62f),
    text = INK, soft = Color(0xFF555555), error = Color(0xFFB00020),
    scheme = lightColorScheme(onBackground = INK, onSurface = INK, onSurfaceVariant = Color(0xFF555555)),
)
private val DarkConv = ConvColors(
    question = Color(0xFF000000).copy(alpha = 0.62f), answer = Color(0xFF15141D).copy(alpha = 0.62f),
    text = Color.White, soft = Color(0xFFBBBBBB), error = Color(0xFFFF8A80),
    scheme = darkColorScheme(onBackground = Color.White, onSurface = Color.White, onSurfaceVariant = Color(0xFFBBBBBB)),
)
private val LocalConv = staticCompositionLocalOf { LightConv }

/** Question puis réponse, en bulles claires presque transparentes, texte noir. Un appui les masque. */
@Composable
private fun Conversation(vm: ChatViewModel, exchange: Boolean, right: Boolean, big: Boolean, width: Dp, maxHeight: Dp,
                         onBig: (Boolean) -> Unit, onDismiss: () -> Unit) {
    var long by remember { mutableStateOf(false) }
    val dark = when (vm.prefs.bubbleTheme) { 1 -> false; 2 -> true; else -> isSystemInDarkTheme() }
    val c = if (dark) DarkConv else LightConv
    val question = vm.messages.lastOrNull { it.user }
    val answer = vm.messages.lastOrNull()?.takeIf { !it.user }
    CompositionLocalProvider(LocalConv provides c) { MaterialTheme(colorScheme = c.scheme) {
        Column(
            Modifier.widthIn(max = width).heightIn(max = maxHeight).padding(vertical = 12.dp)
                .clickable(remember { MutableInteractionSource() }, indication = null) { if (big) onBig(false) else onDismiss() },
            horizontalAlignment = if (right) Alignment.End else Alignment.Start,
            verticalArrangement = Arrangement.spacedBy(14.dp),
        ) {
            if (exchange && big) {
                // Question : 5 lignes au plus, puis elle défile ; réponse : toute la hauteur restante, qui défile.
                val fiveLines = with(LocalDensity.current) { (5 * 21).sp.toDp() } + BUBBLE_PAD * 2
                Bubble(c.question, Modifier.padding(start = if (right) 40.dp else 0.dp, end = if (right) 0.dp else 40.dp)
                    .heightIn(max = fiveLines)) {
                    Box(Modifier.verticalScroll(rememberScrollState())) {
                        SelectableOn(c.text) { Text(question?.text.orEmpty(), color = c.text, fontSize = 15.sp) }
                    }
                }
                Bubble(c.answer, Modifier.fillMaxWidth().weight(1f, fill = false)) {
                    Box(Modifier.verticalScroll(rememberScrollState())) { AnswerContent(vm, answer, full = true) }
                }
            } else if (exchange) {
                Bubble(c.question, Modifier.padding(start = if (right) 40.dp else 0.dp, end = if (right) 0.dp else 40.dp)) {
                    SelectableOn(c.text) {
                        Text(if (vm.transcribing) "…" else question?.text.orEmpty(), color = c.text, fontSize = 15.sp,
                            maxLines = 3, overflow = TextOverflow.Ellipsis)
                    }
                }
                // Appui sur une réponse coupée : grande vue. Sinon l'appui masque la conversation, comme ailleurs.
                // Boule bleue en haut à gauche : elle envoie des particules qui forment les mots, tant que la réponse s'écrit.
                val stream = remember(answer?.started) { WordStream().apply { if (answer?.pending == true) shown = 0 } }
                val writing = vm.transcribing || (answer?.pending == true && answer.actions.none { it.needsConfirm && it.status == null })
                Bubble(c.answer, Modifier.padding(start = if (right) 14.dp else 40.dp, end = if (right) 60.dp else 0.dp, top = 6.dp)
                    .clickable(remember { MutableInteractionSource() }, indication = null) { if (long) onBig(true) else onDismiss() },
                    top = 0.dp,
                    overlay = { OrbOverlay(stream, writing, Modifier.matchParentSize()) }) {
                    AnswerContent(vm, answer, full = false, stream = stream) { long = it }
                }
            }
            vm.notice?.let { Bubble(c.answer, Modifier) { Text(it, color = c.error, fontSize = 14.sp) } }
        }
    } }
}

@Composable
private fun Bubble(color: Color, modifier: Modifier, top: Dp = BUBBLE_PAD, start: Dp = 18.dp,
                   overlay: @Composable BoxScope.() -> Unit = {}, content: @Composable () -> Unit) {
    // La surcouche (boule bleue) est hors de la bulle : elle peut déborder de son coin sans être coupée.
    Box(modifier, propagateMinConstraints = true) {
        Surface(shape = RoundedCornerShape(14.dp), color = color, contentColor = LocalConv.current.text) {
            Box(Modifier.padding(start = start, end = 18.dp, top = top, bottom = BUBBLE_PAD)) { content() }
        }
        overlay()
    }
}

/** Roue et étape en cours (« Lecture de la conversation… », « Luminosité… »), puis la réponse. */
@Composable
private fun AnswerContent(vm: ChatViewModel, answer: Msg?, full: Boolean, stream: WordStream? = null, onLong: (Boolean) -> Unit = {}) {
    val c = LocalConv.current
    val waiting = vm.transcribing || answer == null || (answer.pending && answer.text.isEmpty())
    if (waiting) {
        Row(Modifier.padding(top = BUBBLE_PAD), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            if (stream == null) CircularProgressIndicator(Modifier.size(16.dp), color = c.soft, strokeWidth = 2.dp)
            Text(
                when {
                    vm.transcribing -> "Transcription"
                    else -> answer?.steps?.lastOrNull() ?: answer?.phases?.lastOrNull()?.substringBefore(" ·") ?: "Envoi"
                } + "…",
                color = c.soft, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
            )
        }
    } else if (answer != null) {
        // SMS / appel à confirmer : juste le message, le destinataire et le bouton, sans le reste.
        val toConfirm = answer.actions.filter { it.needsConfirm && it.status == null }
        if (toConfirm.isNotEmpty()) {
            Column(Modifier.padding(top = if (full) 0.dp else BUBBLE_PAD)) { toConfirm.forEach { PhoneCard(it, compact = true) } }
            return
        }
        Column {
            // Texte sans image : les mots arrivent en bleu (avec la boule) ; avec des images, l'affichage habituel.
            val plain = remember(answer.text) { WebImages.split(answer.text).all { it is WebImages.Part.Prose } }
            when {
                full -> RichText(vm, answer.text)
                stream != null && plain -> FadingTop(BUBBLE_PAD, { onLong(it); stream.overflow = it }) { primary -> StreamingText(answer.text.trim('\n'), stream, primary, c.text) }
                else -> FadingTop(BUBBLE_PAD, onLong) { RichText(vm, answer.text) }
            }
            // Résultats des actions : seulement ceux des confirmations et les erreurs (pas la liste des outils).
            answer.actions.filter { it.needsConfirm || it.status?.startsWith("⚠") == true }.forEach { a ->
                a.status?.let { Text(it, fontSize = 13.sp, color = if (it.startsWith("⚠")) c.error else c.soft) }
            }
            answer.error?.let { Text("⚠ $it", color = c.error, fontSize = 13.sp) }
            RetryButton(vm, answer)
        }
    }
}

/**
 * Réponse longue : la bulle grandit jusqu'à environ 4 lignes, puis montre toujours la fin du texte ;
 * les lignes du haut s'effacent dans un flou (flou à partir d'Android 12, simple fondu avant).
 */
@Composable
private fun FadingTop(topPad: Dp, onOverflow: (Boolean) -> Unit, content: @Composable (primary: Boolean) -> Unit) {
    val density = LocalDensity.current
    // La marge du haut de la bulle fait partie de la zone : le texte qui déborde monte jusqu'au bord de la bulle.
    val maxH = with(density) { 112.sp.toDp() } + topPad
    val limit = with(density) { maxH.toPx() }
    val strip = with(density) { 34.sp.toPx() + topPad.toPx() }
    var overflow by remember { mutableStateOf(false) }
    Box(Modifier.heightIn(max = maxH).clipToBounds()) {
        // Texte net, effacé en haut.
        Box(
            Modifier.wrapContentHeight(Alignment.Bottom, unbounded = true)
                .onSizeChanged { overflow = it.height > limit + 1; onOverflow(overflow) }
                .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                .drawWithContent {
                    drawContent()
                    if (overflow) {
                        val top = size.height - limit
                        drawRect(Brush.verticalGradient(listOf(Color.Transparent, Color.Black), startY = top, endY = top + strip),
                            blendMode = BlendMode.DstIn)
                    }
                },
        ) { Box(Modifier.padding(top = topPad)) { content(true) } }
        // Copie floue de la bande du haut, qui prend le relais du texte net.
        if (overflow && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Box(Modifier.matchParentSize().clipToBounds()) {
            Box(
                Modifier.wrapContentHeight(Alignment.Bottom, unbounded = true)
                    .blur(4.dp, BlurredEdgeTreatment.Unbounded)
                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                    .drawWithContent {
                        val top = size.height - limit
                        clipRect(top = top, bottom = top + strip) { this@drawWithContent.drawContent() }
                        drawRect(Brush.verticalGradient(listOf(Color.Black, Color.Black, Color.Transparent), startY = top, endY = top + strip),
                            blendMode = BlendMode.DstIn)
                    },
            ) { Box(Modifier.padding(top = topPad)) { content(false) } }
        }
    }
}

package fr.maison.assistant.ui

import android.graphics.Paint
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameMillis
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Bleu de la boule et des mots qui viennent d'arriver. */
internal val WORD_BLUE = Color(0xFF2F7BFF)
/** Durée pendant laquelle un mot arrivé reste bleu avant de reprendre la couleur du texte. */
private const val FADE_MS = 900L
/** Centre de la boule, en haut à gauche de la bulle de réponse. */
internal val ORB_X = 12.dp
internal val ORB_Y = 24.dp
private val ORB_R = 8.dp

/**
 * Lien entre le texte d'une réponse en cours et la boule bleue : où se trouve la fin du texte,
 * et combien de caractères viennent d'arriver (pour lancer autant de particules vers eux).
 */
internal class WordStream {
    var layout: TextLayoutResult? = null
    var textCoords: LayoutCoordinates? = null
    /** Morceaux arrivés : début, fin (dans le texte affiché), instant. */
    val arrivals = ArrayList<Triple<Int, Int, Long>>()
    var shown = -1
    /** Particules à envoyer vers la fin du texte. */
    var toEmit = 0
    /** Horloge des couleurs (mise à jour ~15 fois/s, pas à chaque image : le texte est remis en page à chaque fois). */
    var now by mutableLongStateOf(0L)

    fun arrived(length: Int) {
        if (shown < 0) { shown = length; return }  // texte déjà là à l'ouverture : pas d'animation
        if (length > shown) {
            arrivals.add(Triple(shown, length, System.currentTimeMillis()))
            toEmit += minOf(length - shown, 14) * 2
        }
        shown = length
    }
}

/** Texte d'une réponse dont les mots arrivent en bleu puis reprennent la couleur du texte. */
@Composable
internal fun StreamingText(text: String, stream: WordStream, primary: Boolean, color: Color) {
    val rendered = remember(text) { Markdown.render(text) }
    if (primary) LaunchedEffect(rendered.length) { stream.arrived(rendered.length) }
    // L'horloge des couleurs ne tourne que tant qu'un mot est encore bleu.
    if (primary) LaunchedEffect(rendered.length) {
        while (stream.arrivals.isNotEmpty()) {
            withFrameMillis { }
            val t = System.currentTimeMillis()
            if (t - stream.now >= 66) {
                stream.arrivals.removeAll { t - it.third > FADE_MS }
                stream.now = t
            }
        }
        stream.now = System.currentTimeMillis()
    }
    val now = stream.now
    val styled = if (stream.arrivals.isEmpty()) rendered else AnnotatedString.Builder(rendered).apply {
        stream.arrivals.forEach { (start, end, at) ->
            val f = ((now - at).toFloat() / FADE_MS).coerceIn(0f, 1f)
            if (f < 1f && end <= rendered.length) addStyle(SpanStyle(color = lerp(WORD_BLUE, color, f)), start, end)
        }
    }.toAnnotatedString()
    SelectionContainer {
        Text(
            styled, color = color,
            modifier = if (primary) Modifier.onGloballyPositioned { stream.textCoords = it } else Modifier,
            onTextLayout = { if (primary) stream.layout = it },
        )
    }
}

/**
 * Par-dessus la bulle : une petite boule de particules bleues en haut à gauche, qui envoie des particules
 * le long d'une courbe jusqu'à la fin du texte, là où les mots apparaissent. Active tant que la réponse s'écrit.
 */
@Composable
internal fun OrbOverlay(stream: WordStream, writing: Boolean, modifier: Modifier) {
    val alive = remember { Animatable(0f) }
    LaunchedEffect(writing) { alive.animateTo(if (writing) 1f else 0f, tween(if (writing) 300 else 900)) }
    if (alive.value == 0f && !writing) return
    val sim = remember { OrbSim() }
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) withFrameNanos { frame = it } }
    var own by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Canvas(modifier.onGloballyPositioned { own = it }) {
        frame
        val orb = Offset(ORB_X.toPx(), ORB_Y.toPx())
        // Fin du texte, ramenée dans le repère de la bulle (le texte peut être décalé, coupé en haut…).
        val caret = run {
            val l = stream.layout ?: return@run null
            val tc = stream.textCoords ?: return@run null
            val me = own ?: return@run null
            if (!tc.isAttached || !me.isAttached || l.layoutInput.text.isEmpty()) return@run null
            val last = l.lineCount - 1
            val inText = Offset(l.getLineRight(last), (l.getLineTop(last) + l.getLineBottom(last)) / 2)
            runCatching { me.localPositionOf(tc, inText) }.getOrNull()
        }?.let { Offset(it.x.coerceIn(0f, size.width), it.y.coerceIn(0f, size.height)) }
        val emit = if (writing) stream.toEmit.also { stream.toEmit = 0 } else 0.also { stream.toEmit = 0 }
        sim.step(orb, caret, emit, if (writing) 1 else 0, density)
        drawIntoCanvas { sim.draw(it.nativeCanvas, alive.value, density) }
    }
}

/** La boule (particules qui tournent autour d'un centre) et le flot de particules vers le texte. */
private class OrbSim {
    // Boule
    private val n = 70
    private val trail = 6
    private val xs = Array(n) { FloatArray(trail) }
    private val ys = Array(n) { FloatArray(trail) }
    private val head = IntArray(n)
    private var started = false
    private var t = 0f
    private val orbLines = FloatArray(n * (trail - 1) * 4)

    // Flot
    private val m = 180
    private val alive = BooleanArray(m)
    private val prog = FloatArray(m)
    private val speed = FloatArray(m)
    private val wob = FloatArray(m)
    private var from = Offset.Zero
    private var to: Offset? = null
    private var trickle = 0
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    private fun respawn(i: Int, c: Offset, r: Float) {
        val a = Random.nextFloat() * 2 * PI.toFloat()
        val d = r * sqrt(Random.nextFloat())
        for (k in 0 until trail) { xs[i][k] = c.x + cos(a) * d; ys[i][k] = c.y + sin(a) * d }
        head[i] = 0
    }

    private fun launch(count: Int) {
        var left = count
        for (i in 0 until m) {
            if (left == 0) return
            if (!alive[i]) {
                alive[i] = true; prog[i] = 0f
                speed[i] = 0.022f + Random.nextFloat() * 0.02f
                wob[i] = Random.nextFloat() * 2 - 1
                left--
            }
        }
    }

    fun step(orb: Offset, caret: Offset?, emit: Int, trickleOn: Int, density: Float) {
        val r = ORB_R.value * density
        if (!started) { for (i in 0 until n) respawn(i, orb, r); started = true }
        from = orb; to = caret
        t += 0.05f
        // Boule : courants qui ondulent + rappel vers le centre.
        for (i in 0 until n) {
            val hi = head[i]
            val x = xs[i][hi]; val y = ys[i][hi]
            val u = (x - orb.x) / r * 1.3f; val v = (y - orb.y) / r * 1.3f
            val ang = (sin(u * 1.9f + t) + sin(v * 2.4f - t * 0.8f) + sin((u - v) * 1.3f + t * 1.6f)) * PI.toFloat()
            var nx = x + cos(ang) * density * 0.9f + (orb.x - x) * 0.06f
            var ny = y + sin(ang) * density * 0.9f + (orb.y - y) * 0.06f
            val dx = nx - orb.x; val dy = ny - orb.y
            if (dx * dx + dy * dy > r * r * 2.2f || Random.nextFloat() < 0.01f) { respawn(i, orb, r); continue }
            val nh = (hi + 1) % trail
            xs[i][nh] = nx; ys[i][nh] = ny; head[i] = nh
        }
        // Flot vers la fin du texte.
        if (caret != null) {
            launch(emit)
            if (trickleOn == 1 && ++trickle % 4 == 0) launch(1)
        }
        for (i in 0 until m) if (alive[i]) {
            prog[i] += speed[i]
            if (prog[i] >= 1f) alive[i] = false
        }
    }

    private fun at(p: Float, w: Float, density: Float): Offset {
        val a = from
        val c = to ?: return from
        // Courbe : part vers la droite au niveau de la boule, puis descend vers les mots.
        val ctrl = Offset(a.x + (c.x - a.x) * 0.6f, a.y + (c.y - a.y) * 0.12f)
        val q = 1 - p
        val x = q * q * a.x + 2 * q * p * ctrl.x + p * p * c.x
        val y = q * q * a.y + 2 * q * p * ctrl.y + p * p * c.y
        val off = w * 7f * density * sin(PI.toFloat() * p)
        return Offset(x, y + off)
    }

    fun draw(canvas: android.graphics.Canvas, opacity: Float, density: Float) {
        // Boule
        var o = 0
        for (i in 0 until n) {
            val hi = head[i]
            var k = (hi + 1) % trail
            for (s in 0 until trail - 1) {
                val k2 = (k + 1) % trail
                orbLines[o] = xs[i][k]; orbLines[o + 1] = ys[i][k]; orbLines[o + 2] = xs[i][k2]; orbLines[o + 3] = ys[i][k2]
                o += 4; k = k2
            }
        }
        paint.strokeWidth = density * 0.9f
        paint.color = WORD_BLUE.copy(alpha = 0.75f * opacity).toArgb()
        canvas.drawLines(orbLines, 0, o, paint)
        // Flot
        if (to == null) return
        paint.strokeWidth = density * 1.3f
        for (i in 0 until m) if (alive[i]) {
            val p = prog[i]
            val a = at((p - 0.06f).coerceAtLeast(0f), wob[i], density)
            val b = at(p, wob[i], density)
            paint.color = WORD_BLUE.copy(alpha = (0.9f * sin(PI.toFloat() * p).coerceAtLeast(0.15f) * opacity)).toArgb()
            canvas.drawLine(a.x, a.y, b.x, b.y, paint)
        }
    }
}

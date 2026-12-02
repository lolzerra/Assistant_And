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
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Bleu de la boule et des mots qui viennent d'arriver. */
internal val WORD_BLUE = Color(0xFF2F7BFF)
/** Durée pendant laquelle un mot arrivé reste bleu avant de reprendre la couleur du texte. */
private const val FADE_MS = 900L
/** Centre de la boule : sur le coin haut droit de la bulle de réponse, en débordant un peu dehors. */
private val ORB_IN = 3.dp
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
    /** Mots arrivés à qui envoyer une particule : position de fin du mot dans le texte affiché. */
    val toEmit = ArrayList<Int>()
    /** Horloge des couleurs (mise à jour ~15 fois/s, pas à chaque image : le texte est remis en page à chaque fois). */
    var now by mutableLongStateOf(0L)

    fun arrived(text: CharSequence) {
        val length = text.length
        if (shown < 0) { shown = length; return }  // texte déjà là à l'ouverture : pas d'animation
        if (length > shown) {
            arrivals.add(Triple(shown, length, System.currentTimeMillis()))
            // Une particule par mot : à chaque fin de mot du morceau arrivé.
            for (i in shown until length) {
                val ch = text[i]
                val next = if (i + 1 < length) text[i + 1] else ' '
                if (ch.isLetterOrDigit() && !next.isLetterOrDigit()) toEmit.add(i + 1)
            }
        }
        shown = length
    }
}

/** Texte d'une réponse dont les mots arrivent en bleu puis reprennent la couleur du texte. */
@Composable
internal fun StreamingText(text: String, stream: WordStream, primary: Boolean, color: Color) {
    val rendered = remember(text) { Markdown.render(text) }
    if (primary) LaunchedEffect(rendered.length) { stream.arrived(rendered.text) }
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
 * Sur le coin haut droit de la bulle : une petite boule de particules bleues qui envoie, pour chaque mot qui
 * arrive, une particule avec sa traînée jusqu'à ce mot, chacune par une courbe différente.
 * Reste encore un peu après la fin de la réponse, puis s'éteint.
 */
@Composable
internal fun OrbOverlay(stream: WordStream, writing: Boolean, modifier: Modifier) {
    val alive = remember { Animatable(0f) }
    LaunchedEffect(writing) {
        if (writing) alive.animateTo(1f, tween(300))
        else { delay(3000); alive.animateTo(0f, tween(1500)) }
    }
    if (alive.value == 0f && !writing) return
    val sim = remember { OrbSim() }
    var frame by remember { mutableLongStateOf(0L) }
    LaunchedEffect(Unit) { while (true) withFrameNanos { frame = it } }
    var own by remember { mutableStateOf<LayoutCoordinates?>(null) }
    Canvas(modifier.onGloballyPositioned { own = it }) {
        frame
        val orb = Offset(size.width - ORB_IN.toPx(), ORB_IN.toPx())
        // Position d'un caractère du texte, ramenée dans le repère de la bulle (le texte peut être décalé, coupé en haut…).
        val l = stream.layout
        val tc = stream.textCoords
        val me = own
        val pos: (Int) -> Offset? = { index ->
            if (l == null || tc == null || me == null || !tc.isAttached || !me.isAttached) null
            else {
                val i = index.coerceIn(0, l.layoutInput.text.length)
                val r = l.getCursorRect(i)
                runCatching { me.localPositionOf(tc, Offset(r.left, r.center.y)) }.getOrNull()
                    ?.let { Offset(it.x.coerceIn(0f, size.width), it.y.coerceIn(0f, size.height)) }
            }
        }
        if (stream.toEmit.isNotEmpty()) { sim.launch(stream.toEmit, density); stream.toEmit.clear() }
        sim.step(orb, density)
        drawIntoCanvas { sim.draw(it.nativeCanvas, alive.value, density, pos) }
    }
}

/** La boule (particules qui tournent autour d'un centre) et les particules envoyées vers les mots. */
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
    private var from = Offset.Zero

    // Une particule par mot
    private val m = 64
    private val alive = BooleanArray(m)
    private val prog = FloatArray(m)
    private val speed = FloatArray(m)
    private val target = IntArray(m)
    private val bend1 = FloatArray(m)   // écart de la courbe au premier tiers (fraction de la distance)
    private val bend2 = FloatArray(m)   // … au deuxième tiers : courbes en arc ou en S, jamais deux pareilles
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    private fun respawn(i: Int, c: Offset, r: Float) {
        val a = Random.nextFloat() * 2 * PI.toFloat()
        val d = r * sqrt(Random.nextFloat())
        for (k in 0 until trail) { xs[i][k] = c.x + cos(a) * d; ys[i][k] = c.y + sin(a) * d }
        head[i] = 0
    }

    fun launch(words: List<Int>, density: Float) {
        // Plusieurs mots d'un coup : les particules partent l'une après l'autre.
        words.forEachIndexed { order, index ->
            val i = (0 until m).firstOrNull { !alive[it] } ?: return
            alive[i] = true
            prog[i] = -0.12f * order
            speed[i] = 0.016f + Random.nextFloat() * 0.008f
            target[i] = index
            bend1[i] = (Random.nextFloat() * 2 - 1) * 0.45f
            bend2[i] = (Random.nextFloat() * 2 - 1) * 0.45f
        }
    }

    fun step(orb: Offset, density: Float) {
        val r = ORB_R.value * density
        if (!started) { for (i in 0 until n) respawn(i, orb, r); started = true }
        from = orb
        t += 0.05f
        // Boule : courants qui ondulent + rappel vers le centre.
        for (i in 0 until n) {
            val hi = head[i]
            val x = xs[i][hi]; val y = ys[i][hi]
            val u = (x - orb.x) / r * 1.3f; val v = (y - orb.y) / r * 1.3f
            val ang = (sin(u * 1.9f + t) + sin(v * 2.4f - t * 0.8f) + sin((u - v) * 1.3f + t * 1.6f)) * PI.toFloat()
            val nx = x + cos(ang) * density * 0.9f + (orb.x - x) * 0.06f
            val ny = y + sin(ang) * density * 0.9f + (orb.y - y) * 0.06f
            val dx = nx - orb.x; val dy = ny - orb.y
            if (dx * dx + dy * dy > r * r * 2.2f || Random.nextFloat() < 0.01f) { respawn(i, orb, r); continue }
            val nh = (hi + 1) % trail
            xs[i][nh] = nx; ys[i][nh] = ny; head[i] = nh
        }
        for (i in 0 until m) if (alive[i]) {
            prog[i] += speed[i]
            if (prog[i] >= 1.45f) alive[i] = false  // la traînée finit d'arriver après la particule
        }
    }

    /** Point de la courbe (Bézier cubique) de la boule au mot, à l'avancement p. */
    private fun at(i: Int, p: Float, to: Offset): Offset {
        val a = from
        val dx = to.x - a.x; val dy = to.y - a.y
        // Perpendiculaire à la ligne droite : on écarte les deux points de contrôle de chaque côté.
        val nx = -dy; val ny = dx
        val c1 = Offset(a.x + dx / 3 + nx * bend1[i], a.y + dy / 3 + ny * bend1[i])
        val c2 = Offset(a.x + dx * 2 / 3 + nx * bend2[i], a.y + dy * 2 / 3 + ny * bend2[i])
        val q = 1 - p
        return Offset(
            q * q * q * a.x + 3 * q * q * p * c1.x + 3 * q * p * p * c2.x + p * p * p * to.x,
            q * q * q * a.y + 3 * q * q * p * c1.y + 3 * q * p * p * c2.y + p * p * p * to.y,
        )
    }

    fun draw(canvas: android.graphics.Canvas, opacity: Float, density: Float, pos: (Int) -> Offset?) {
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
        // Une particule et sa longue traînée fine par mot.
        val segments = 14
        val tail = 0.45f
        for (i in 0 until m) if (alive[i]) {
            val head = prog[i]
            if (head <= 0f) continue
            val to = pos(target[i]) ?: continue
            for (s in 0 until segments) {
                val p1 = (head - tail * (s + 1) / segments).coerceIn(0f, 1f)
                val p2 = (head - tail * s / segments).coerceIn(0f, 1f)
                if (p2 <= p1) continue
                val a = at(i, p1, to); val b = at(i, p2, to)
                val fade = 1f - s.toFloat() / segments
                paint.strokeWidth = density * (0.6f + 0.8f * fade)
                paint.color = WORD_BLUE.copy(alpha = (0.85f * fade * opacity).coerceIn(0f, 1f)).toArgb()
                canvas.drawLine(a.x, a.y, b.x, b.y, paint)
            }
            if (head < 1f) {
                val p = at(i, head, to)
                paint.color = WORD_BLUE.copy(alpha = opacity).toArgb()
                canvas.drawCircle(p.x, p.y, density * 1.6f, paint.apply { style = Paint.Style.FILL })
                paint.style = Paint.Style.STROKE
            }
        }
    }
}

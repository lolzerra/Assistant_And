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
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.material3.LocalTextStyle
import kotlinx.coroutines.delay
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random

/** Bleu de la boule et des mots qui viennent d'arriver. */
internal val WORD_BLUE = Color(0xFF2F7BFF)
/** Cœur clair de la particule lumineuse. */
private val GLOW_CORE = Color(0xFFB8D4FF)
/** Durée pendant laquelle un mot arrivé reste bleu avant de reprendre la couleur du texte. */
private const val FADE_MS = 900L
/** Trajet d'une particule, de la boule à son mot : le mot n'apparaît qu'à son arrivée. */
private const val FLIGHT_MS = 450L
/** Écart entre deux particules d'un même morceau (réduit si le morceau a beaucoup de mots). */
private const val STAGGER_MS = 70L
/** Centre de la boule : sur le coin haut gauche de la bulle de réponse, en débordant un peu dehors. */
private val ORB_IN = 3.dp
private val ORB_R = 8.dp

/** Une particule vers un mot : début et fin du mot dans le texte affiché, départ et arrivée (ms). */
internal class Shot(val start: Int, val end: Int, val launch: Long, val arrive: Long)

/**
 * Lien entre le texte d'une réponse en cours et la boule bleue. Chaque mot qui arrive du serveur reçoit une
 * particule, envoyée vers la fin du texte affiché (la ligne du bas) ; le mot n'est ajouté au texte qu'à
 * l'arrivée de sa particule (« préshot »), en bleu, puis reprend la couleur du texte.
 */
internal class WordStream {
    var layout: TextLayoutResult? = null
    /** Mise en page de tout le texte reçu (affiché ou pas encore) : on sait où chaque mot va tomber. */
    var full: TextLayoutResult? = null
    /** La zone de texte déborde (les lignes remontent, la dernière reste en bas). */
    var overflow = false
    var textCoords: LayoutCoordinates? = null
    /** Morceaux du texte : début, fin, instant où ils apparaissent. */
    val reveals = ArrayList<Triple<Int, Int, Long>>()
    var shown = -1
    private var lastLaunch = 0L
    /** Particules à lancer par la boule. */
    val toEmit = ArrayList<Shot>()
    /** Horloge des couleurs (~30 fois/s, pas à chaque image : le texte est remis en page à chaque fois). */
    var now by mutableLongStateOf(0L)

    fun arrived(text: CharSequence) {
        val length = text.length
        val t = System.currentTimeMillis()
        if (shown < 0) { shown = length; return }  // texte déjà là à l'ouverture : pas d'animation
        if (length < shown) { reveals.clear(); shown = length; return }  // texte corrigé par le serveur
        if (length == shown) return
        val ends = (shown until length).filter { text[it].isLetterOrDigit() && (it + 1 >= length || !text[it + 1].isLetterOrDigit()) }
            .map { it + 1 }
        if (ends.isEmpty()) { reveals.add(Triple(shown, length, maxOf(t, lastLaunch + FLIGHT_MS))); shown = length; return }
        // Les morceaux qui arrivent vite se suivent : jamais deux particules au même instant. Si le retard
        // s'accumule (réponse rapide), les particules partent en rafale pour le rattraper.
        val behind = lastLaunch - t > 500
        val stagger = if (behind) 12L else minOf(STAGGER_MS, 600L / ends.size)
        val base = maxOf(t, lastLaunch + stagger)
        var from = shown
        ends.forEachIndexed { k, e ->
            val launch = base + k * stagger
            val arrive = launch + FLIGHT_MS
            val segEnd = if (k == ends.lastIndex) length else e
            reveals.add(Triple(from, segEnd, arrive))
            var ws = e
            while (ws > from && text[ws - 1].isLetterOrDigit()) ws--
            toEmit.add(Shot(ws, e, launch, arrive))
            from = segEnd
        }
        lastLaunch = base + (ends.size - 1) * stagger
        shown = length
    }
}

/** Texte d'une réponse : chaque mot apparaît quand sa particule arrive, en bleu, puis reprend la couleur du texte. */
@Composable
internal fun StreamingText(text: String, stream: WordStream, primary: Boolean, color: Color) {
    val rendered = remember(text) { Markdown.render(text) }
    if (primary) LaunchedEffect(rendered.length) {
        stream.arrived(rendered.text)
        // L'horloge ne tourne que tant qu'un mot est encore invisible ou bleu.
        while (stream.reveals.isNotEmpty()) {
            withFrameMillis { }
            val t = System.currentTimeMillis()
            if (t - stream.now >= 33) {
                stream.reveals.removeAll { t - it.third > FADE_MS }
                stream.now = t
            }
        }
        stream.now = System.currentTimeMillis()
    }
    val now = stream.now
    // Seulement les mots dont la particule est arrivée : le dernier affiché est toujours en bas de la zone.
    val visible = stream.reveals.firstOrNull { it.third > now }?.first?.coerceAtMost(rendered.length) ?: rendered.length
    val shownText = if (visible < rendered.length) rendered.subSequence(0, visible) else rendered
    val styled = if (stream.reveals.isEmpty()) shownText else AnnotatedString.Builder(shownText).apply {
        stream.reveals.forEach { (start, end, at) ->
            if (end > visible) return@forEach
            val f = ((now - at).toFloat() / FADE_MS)
            if (f in 0f..1f) addStyle(SpanStyle(color = lerp(WORD_BLUE, color, f)), start, end)
        }
    }.toAnnotatedString()
    // Tout le texte reçu, mis en page à la même largeur : place finale de chaque mot, même pas encore affiché.
    val measurer = rememberTextMeasurer()
    val style = LocalTextStyle.current
    SelectionContainer {
        Text(
            styled, color = color,
            modifier = if (primary) Modifier.onGloballyPositioned { stream.textCoords = it } else Modifier,
            onTextLayout = {
                if (primary) {
                    stream.layout = it
                    val w = it.layoutInput.constraints.maxWidth
                    if (stream.full?.layoutInput?.text?.length != rendered.length || stream.full?.layoutInput?.constraints?.maxWidth != w)
                        stream.full = runCatching { measurer.measure(rendered, style.merge(color = color), constraints = Constraints(maxWidth = w)) }.getOrNull()
                }
            },
        )
    }
}

/**
 * Sur le coin haut gauche de la bulle : une petite boule de particules bleues qui envoie, pour chaque mot qui
 * arrive, une particule avec sa traînée vers la fin du texte (la ligne du bas, où le mot va s'ajouter),
 * chacune par une courbe différente (arc ou S).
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
        val orb = Offset(ORB_IN.toPx(), ORB_IN.toPx())
        // Position d'un caractère du texte, ramenée dans le repère de la bulle (le texte peut être décalé, coupé en haut…).
        val l = stream.layout
        val tc = stream.textCoords
        val me = own
        // Cible : la place où le mot va apparaître (chaque particule a la sienne), dans le repère de la bulle.
        val full = stream.full
        val pos: (Shot) -> Offset? = { shot ->
            if (l == null || full == null || tc == null || me == null || !tc.isAttached || !me.isAttached) null
            else runCatching {
                val len = full.layoutInput.text.length
                val a = shot.start.coerceIn(0, len); val b = shot.end.coerceIn(0, len)
                val line = full.getLineForOffset((b - 1).coerceAtLeast(0))
                val x = (full.getHorizontalPosition(a, true) + full.getHorizontalPosition(b, true)) / 2
                // Ligne du mot : une ligne déjà affichée, ou une nouvelle sous la dernière ; si la zone déborde,
                // le texte remontera et le mot tombera sur la ligne du bas.
                val last = l.lineCount - 1
                val lineH = full.getLineBottom(line) - full.getLineTop(line)
                val y = when {
                    line <= last -> (l.getLineTop(line) + l.getLineBottom(line)) / 2
                    stream.overflow -> (l.getLineTop(last) + l.getLineBottom(last)) / 2
                    else -> (l.getLineTop(last) + l.getLineBottom(last)) / 2 + (line - last) * lineH
                }
                me.localPositionOf(tc, Offset(x, y))
            }.getOrNull()
        }
        if (stream.toEmit.isNotEmpty()) { sim.launch(stream.toEmit); stream.toEmit.clear() }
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
    private val m = 96
    private val shots = arrayOfNulls<Shot>(m)
    private val j1 = FloatArray(m)   // variations de la courbe : jamais deux pareilles
    private val j2 = FloatArray(m)
    private val j3 = FloatArray(m)
    private val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }

    private fun respawn(i: Int, c: Offset, r: Float) {
        val a = Random.nextFloat() * 2 * PI.toFloat()
        val d = r * sqrt(Random.nextFloat())
        for (k in 0 until trail) { xs[i][k] = c.x + cos(a) * d; ys[i][k] = c.y + sin(a) * d }
        head[i] = 0
    }

    fun launch(list: List<Shot>) {
        list.forEach { shot ->
            val i = (0 until m).firstOrNull { shots[it] == null } ?: return
            shots[i] = shot
            j1[i] = Random.nextFloat() * 2 - 1
            j2[i] = Random.nextFloat() * 2 - 1
            j3[i] = Random.nextFloat()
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
        val now = System.currentTimeMillis()
        for (i in 0 until m) {
            val sh = shots[i] ?: continue
            if (progress(sh, now) >= 1.5f) shots[i] = null  // la traînée finit d'arriver après la particule
        }
    }

    private fun progress(sh: Shot, now: Long) = (now - sh.launch).toFloat() / (sh.arrive - sh.launch)

    /** Point de la courbe (Bézier cubique) de la boule au mot, à l'avancement p : un arc ou un S, au hasard. */
    private fun at(i: Int, p: Float, to: Offset, density: Float): Offset {
        val a = from
        val dx = to.x - a.x; val dy = to.y - a.y
        // Perpendiculaire à la ligne droite : on écarte les deux points de contrôle de chaque côté.
        val nx = -dy; val ny = dx
        val b1 = j1[i] * 0.45f; val b2 = j2[i] * 0.45f
        val c1 = Offset(a.x + dx / 3 + nx * b1, a.y + dy / 3 + ny * b1)
        val c2 = Offset(a.x + dx * 2 / 3 + nx * b2, a.y + dy * 2 / 3 + ny * b2)
        val q = 1 - p
        return Offset(
            q * q * q * a.x + 3 * q * q * p * c1.x + 3 * q * p * p * c2.x + p * p * p * to.x,
            q * q * q * a.y + 3 * q * q * p * c1.y + 3 * q * p * p * c2.y + p * p * p * to.y,
        )
    }

    fun draw(canvas: android.graphics.Canvas, opacity: Float, density: Float, pos: (Shot) -> Offset?) {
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
        val now = System.currentTimeMillis()
        for (i in 0 until m) {
            val sh = shots[i] ?: continue
            val head = progress(sh, now)
            if (head <= 0f) continue
            val to = pos(sh) ?: continue
            for (s in 0 until segments) {
                val p1 = (head - tail * (s + 1) / segments).coerceIn(0f, 1f)
                val p2 = (head - tail * s / segments).coerceIn(0f, 1f)
                if (p2 <= p1) continue
                val a = at(i, p1, to, density); val b = at(i, p2, to, density)
                val fade = 1f - s.toFloat() / segments
                paint.strokeWidth = density * (0.6f + 0.8f * fade)
                paint.color = WORD_BLUE.copy(alpha = (0.5f * fade * opacity).coerceIn(0f, 1f)).toArgb()  // traînée à 50 %
                canvas.drawLine(a.x, a.y, b.x, b.y, paint)
            }
            if (head < 1f) {
                val p = at(i, head, to, density)
                // Particule légèrement lumineuse : halo bleu en deux couches et cœur clair.
                paint.style = Paint.Style.FILL
                paint.color = WORD_BLUE.copy(alpha = 0.16f * opacity).toArgb()
                canvas.drawCircle(p.x, p.y, density * 6f, paint)
                paint.color = WORD_BLUE.copy(alpha = 0.32f * opacity).toArgb()
                canvas.drawCircle(p.x, p.y, density * 3.5f, paint)
                paint.color = GLOW_CORE.copy(alpha = opacity).toArgb()
                canvas.drawCircle(p.x, p.y, density * 1.7f, paint)
                paint.style = Paint.Style.STROKE
            }
        }
    }
}

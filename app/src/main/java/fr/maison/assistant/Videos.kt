package fr.maison.assistant

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap

/** Vidéos jointes : envoyées telles quelles (le site les réduit pour le modèle), avec une miniature marquée ▶. */
object Videos {
    const val MAX_BYTES = 400L * 1024 * 1024  // même limite que le site

    // Mêmes règles que le site (files.py) : paliers de qualité, 2 min et 768 images au plus, budget de Qwen 4.
    val SIDES = listOf(360, 480, 640, 854, 1280, 1920)
    val SIDE_NAMES = mapOf(360 to "360p", 480 to "480p", 640 to "640p", 854 to "480p large", 1280 to "720p", 1920 to "1080p")
    const val DEFAULT_SIDE = 640
    const val DEFAULT_FPS = 2
    private const val MAX_SECONDS = 120.0
    private const val MAX_FRAMES = 768
    private const val BUDGET = 25_165_824.0  // pixels pour toute la vidéo : au-delà, Qwen 4 réduit chaque image

    /** Vidéo d'origine : durée et taille affichée (rotation comprise). */
    data class Source(val seconds: Double, val w: Int, val h: Int)

    /** Ce que le modèle lira avec ces réglages. */
    data class Plan(val w: Int, val h: Int, val modelW: Int, val modelH: Int, val seconds: Double, val frames: Int,
                    val tokens: Int, val cut: Boolean) {
        /** Mesuré sur Qwen 4 (MI50) : ~520 tokens/s plus ~0,07 s par image. */
        val readSeconds get() = tokens / 520.0 + frames * 0.07
        val reduced get() = modelW * modelH < w * h * 0.8
    }

    /** Paliers utiles : au-dessus de la taille d'origine, l'image ne change plus. */
    fun sidesFor(src: Source): List<Int> {
        val long = maxOf(src.w, src.h)
        val out = mutableListOf<Int>()
        for (s in SIDES) { out += s; if (s >= long) break }
        return out
    }

    fun plan(src: Source, side: Int, fps: Int): Plan {
        val scale = minOf(1.0, side.toDouble() / maxOf(src.w, src.h))
        val w = maxOf(2, Math.round(src.w * scale / 2).toInt() * 2)
        val h = maxOf(2, Math.round(src.h * scale / 2).toInt() * 2)
        val seconds = minOf(src.seconds, MAX_SECONDS, MAX_FRAMES.toDouble() / fps)
        val frames = maxOf(4, Math.round(seconds * fps).toInt())
        // smart_resize de Qwen3-VL dans llama.cpp : blocs de 32 px, budget partagé par toutes les images
        val f = 32
        val t = Math.round(frames / 2.0).toInt() * 2
        var hb = Math.round(h.toDouble() / f).toInt() * f
        var wb = Math.round(w.toDouble() / f).toInt() * f
        if (t.toDouble() * hb * wb > BUDGET) {
            val beta = Math.sqrt(frames.toDouble() * h * w / BUDGET)
            hb = (h / beta / f).toInt() * f
            wb = (w / beta / f).toInt() * f
        }
        val mw = maxOf(f, wb)
        val mh = maxOf(f, hb)
        val tokens = (frames + 1) / 2 * (mw * mh / 1024 + 10) + 5
        return Plan(w, h, mw, mh, seconds, frames, tokens, src.seconds > seconds + 1)
    }

    fun source(context: Context, uri: Uri): Source? = runCatching {
        MediaMetadataRetriever().run {
            try {
                setDataSource(context, uri)
                fun num(key: Int) = extractMetadata(key)?.toDoubleOrNull() ?: 0.0
                val ms = num(MediaMetadataRetriever.METADATA_KEY_DURATION)
                var w = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH).toInt()
                var h = num(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT).toInt()
                if (num(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION).toInt() % 180 == 90) { val x = w; w = h; h = x }
                if (ms > 0 && w > 0 && h > 0) Source(ms / 1000, w, h) else null
            } finally {
                release()
            }
        }
    }.getOrNull()

    fun isVideo(context: Context, uri: Uri) = context.contentResolver.getType(uri)?.startsWith("video/") == true

    fun size(context: Context, uri: Uri): Long =
        context.contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)?.use {
            if (it.moveToFirst() && !it.isNull(0)) it.getLong(0) else -1L
        } ?: -1L

    /** Extension du fichier envoyé, d'après son type : le site s'en sert pour reconnaître la vidéo. */
    fun extension(context: Context, uri: Uri) = when (context.contentResolver.getType(uri)) {
        "video/quicktime" -> "mov"
        "video/webm" -> "webm"
        "video/3gpp", "video/3gpp2" -> "3gp"
        "video/x-matroska" -> "mkv"
        else -> "mp4"
    }

    /** Vérifie la taille et prépare une miniature (image du début de la vidéo, avec un triangle de lecture). */
    fun check(context: Context, uri: Uri): ImageBitmap? {
        val bytes = size(context, uri)
        require(bytes <= MAX_BYTES) { "vidéo trop lourde (400 Mo maximum)" }
        val frame = runCatching {
            MediaMetadataRetriever().run {
                try {
                    setDataSource(context, uri)
                    getScaledFrameAtTime(500_000, MediaMetadataRetriever.OPTION_CLOSEST_SYNC, 256, 256)
                } finally {
                    release()
                }
            }
        }.getOrNull() ?: return null
        return withPlayMark(frame).asImageBitmap()
    }

    private fun withPlayMark(src: Bitmap): Bitmap {
        val bmp = src.copy(Bitmap.Config.ARGB_8888, true)
        val c = Canvas(bmp)
        val r = minOf(bmp.width, bmp.height) * 0.22f
        val cx = bmp.width / 2f
        val cy = bmp.height / 2f
        c.drawCircle(cx, cy, r, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(150, 0, 0, 0) })
        val t = Path().apply {
            moveTo(cx - r * 0.35f, cy - r * 0.5f)
            lineTo(cx + r * 0.55f, cy)
            lineTo(cx - r * 0.35f, cy + r * 0.5f)
            close()
        }
        c.drawPath(t, Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE })
        return bmp
    }
}

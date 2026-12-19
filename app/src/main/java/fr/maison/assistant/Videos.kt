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

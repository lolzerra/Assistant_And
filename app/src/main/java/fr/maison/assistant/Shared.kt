package fr.maison.assistant

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.webkit.MimeTypeMap
import androidx.core.content.FileProvider
import java.io.File

/** « Partager → Fillipe » hors Instagram : page web, texte, photos, vidéos ou documents, envoyés dans la conversation choisie. */
object Shared {
    enum class Where { EPHEMERAL, GLOBAL, EXISTING }

    class Item(val text: String, val files: List<Attachment>, val where: Where, val conversation: Int, val web: Boolean,
               val post: String? = null)  // lien d'une publication Instagram, dont le site récupère le contenu

    private const val MAX_FILES = 10
    private const val MAX_DOC_BYTES = 25L * 1024 * 1024  // même limite que le site

    /** Partage prêt, pris une seule fois par la fenêtre principale (même processus). */
    private var pending: Item? = null

    fun put(item: Item) { pending = item }
    fun take(): Item? = pending.also { pending = null }

    /** Ce qu'une appli vient de partager. */
    class Content(val subject: String, val text: String, val uris: List<Uri>, val tooMany: Boolean) {
        val url = Regex("""https?://\S+""").find(text)?.value.orEmpty()
        /** Une page (lien, avec au plus un titre autour), et non un long texte qui contient un lien. */
        val isLink = uris.isEmpty() && url.isNotEmpty() && text.length - url.length < 300
        val isEmpty = uris.isEmpty() && text.isBlank()
        /** Titre puis texte partagé, sans répéter le titre quand le texte le contient déjà. */
        val body = listOf(subject.takeIf { it.isNotBlank() && it !in text }, text.trim()).filterNotNull().filter { it.isNotBlank() }.joinToString("\n")
    }

    @Suppress("DEPRECATION")
    fun read(context: Context, intent: Intent): Content {
        val all = when (intent.action) {
            Intent.ACTION_SEND_MULTIPLE -> intent.getParcelableArrayListExtra<Uri>(Intent.EXTRA_STREAM).orEmpty()
            else -> listOfNotNull(intent.getParcelableExtra(Intent.EXTRA_STREAM) as? Uri)
        }
        // Jamais un fichier privé de l'appli elle-même, qu'une autre appli désignerait à notre place.
        val safe = all.filter { it.scheme == "content" && it.authority != "${context.packageName}.files" }
        return Content(intent.getStringExtra(Intent.EXTRA_SUBJECT).orEmpty().trim().take(300),
            intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty().take(60_000), safe.take(MAX_FILES), safe.size > MAX_FILES)
    }

    private fun type(context: Context, uri: Uri, intentType: String?) = context.contentResolver.getType(uri) ?: intentType ?: ""

    fun isImage(context: Context, uri: Uri, intentType: String?) = type(context, uri, intentType).startsWith("image/")

    fun name(context: Context, uri: Uri): String =
        runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst() && !it.isNull(0)) it.getString(0) else null
            }
        }.getOrNull() ?: "document"

    /** Copie le contenu : le droit de lecture donné par l'autre appli s'arrête quand la fenêtre de partage se ferme. */
    fun attachment(context: Context, uri: Uri, intentType: String?): Attachment {
        val type = type(context, uri, intentType)
        if (type.startsWith("image/")) return Attachment("Photo", Images.fromUri(context, uri))
        if (type.startsWith("video/")) {
            require(Videos.size(context, uri) <= Videos.MAX_BYTES) { "vidéo trop lourde (400 Mo maximum)" }
            val dir = File(context.cacheDir, "partage-recu").apply { mkdirs() }
            dir.listFiles()?.filter { System.currentTimeMillis() - it.lastModified() > 24 * 3600_000L }?.forEach { it.delete() }
            val file = File.createTempFile("video", "." + Videos.extension(context, uri), dir)
            (context.contentResolver.openInputStream(uri) ?: error("vidéo illisible")).use { i -> file.outputStream().use { i.copyTo(it) } }
            val own = FileProvider.getUriForFile(context, "${context.packageName}.files", file)
            return Attachment("Video", ByteArray(0), own, Videos.check(context, own), Videos.source(context, own))
        }
        require(Videos.size(context, uri) <= MAX_DOC_BYTES) { "document trop lourd (25 Mo maximum)" }
        var name = name(context, uri)
        if ('.' !in name) MimeTypeMap.getSingleton().getExtensionFromMimeType(type)?.let { name += ".$it" }
        val bytes = (context.contentResolver.openInputStream(uri) ?: error("document illisible")).use { it.readBytes() }
        require(bytes.size <= MAX_DOC_BYTES) { "document trop lourd (25 Mo maximum)" }
        return Attachment("Document", bytes, name = name)
    }
}

package fr.maison.assistant

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import kotlinx.coroutines.CompletableDeferred

/** Activity invisible : ouvre le sélecteur de photos d'Android pour l'outil telephone_galerie, puis rend la main. */
class GalleryActivity : ComponentActivity() {
    private val pick = registerForActivityResult(ActivityResultContracts.PickMultipleVisualMedia(MAX)) { uris ->
        pending?.complete(uris)
        finish()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState != null) return  // recréée pendant le choix : la réponse arrivera
        if (pending == null) return finish()
        runCatching { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }.onFailure {
            Journal.log("galerie : ouverture impossible (${it.message})")
            pending?.complete(emptyList())
            finish()
        }
    }

    companion object {
        const val MAX = 5
        @Volatile var pending: CompletableDeferred<List<Uri>>? = null

        /** Ouvre la galerie et attend le choix (liste vide si annulé). */
        suspend fun choose(context: Context): List<Uri> {
            pending?.complete(emptyList())
            val wait = CompletableDeferred<List<Uri>>()
            pending = wait
            context.startActivity(Intent(context, GalleryActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return try { wait.await() } finally { if (pending === wait) pending = null }
        }
    }
}

package fr.maison.assistant

import android.Manifest
import android.app.KeyguardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import fr.maison.assistant.ui.AssistScreen
import fr.maison.assistant.ui.CompactAssist
import android.os.Build
import android.view.Gravity
import android.view.WindowManager
import androidx.compose.ui.unit.IntSize
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.launch

/**
 * Fenêtre ouverte par l'appui long : demi-écran par-dessus l'appli en cours, micro lancé d'office.
 * La capture d'écran faite par Android à l'appel reste disponible tant que la fenêtre est ouverte.
 *
 * Téléphone verrouillé : la fenêtre s'affiche par-dessus l'écran de verrouillage (sinon elle s'ouvrirait
 * derrière, invisible) mais ne montre rien de la conversation tant que le téléphone n'est pas déverrouillé.
 */
class AssistActivity : ComponentActivity() {
    private val vm: ChatViewModel by viewModels()
    private val askMic = registerForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.toggleRecording() else vm.notice = "Le micro est nécessaire pour parler à l'assistant"
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        Journal.log("fenêtre assistant créée (restaurée : ${savedInstanceState != null}, verrouillé : ${keyguard.isKeyguardLocked})")
        setShowWhenLocked(true)
        enableEdgeToEdge()
        expanded = savedInstanceState?.getBoolean("expanded") ?: false
        applyWindow()
        setContent {
            MaterialTheme(colorScheme = MainActivity.Palette) {
                if (locked) LockedSheet(onUnlock = ::unlockThenListen, onClose = { finish() })
                else if (compact) CompactAssist(
                    vm,
                    screen = screenSize(),
                    place = ::placeWindow,
                    onMic = ::toggleMic,
                    onExpand = { expanded = true; applyWindow() },
                    onClose = { finish() },
                    appear = appear,
                )
                else AssistScreen(
                    vm,
                    onClose = { finish() },
                    onOpenApp = {
                        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                        finish()
                    },
                    onMic = ::toggleMic,
                )
            }
        }
        // « Ho Filipe » entendu pendant que la fenêtre est ouverte : le micro du panneau épuré ressort du bord avec
        // son jaillissement de particules (on voit que le mot a été entendu), puis on écoute (sauf si c'est déjà le cas).
        // Contrôle du téléphone : le panneau se range pour laisser voir (et capturer) l'appli contrôlée ; la bulle reste.
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                ControlService.active.collect { on -> controlWindow(on) }
            }
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                WakeWord.heard.collect {
                    if (locked) return@collect
                    Journal.log("mot d'éveil : fenêtre déjà ouverte (${if (compact) "micro" else "panneau"})")
                    applyWindow()  // le mode navigation a pu changer depuis l'ouverture
                    appear++
                    if (!vm.recording) toggleMic()
                }
            }
        }
        if (savedInstanceState == null) {
            freshConversation()
            unlockThenListen()
        }
        else { locked = keyguard.isKeyguardLocked; applyWindow() }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        Journal.log("fenêtre assistant rappelée (verrouillé : ${keyguard.isKeyguardLocked})")
        expanded = false
        appear++
        applyWindow()
        freshConversation()
        unlockThenListen() // nouvel appui long alors que la fenêtre était encore ouverte
    }

    // ---------- Panneau épuré (bulle micro) ----------

    /** Compteur d'appels du raccourci : rejoue la sortie du micro et le jaillissement des particules. */
    private var appear by mutableIntStateOf(0)

    /** Le panneau complet a été demandé (glissé sur la bulle) : on y reste jusqu'au prochain appel. */
    private var expanded by mutableStateOf(false)

    /** Bulle affichée (figé par applyWindow, pour que la fenêtre et son contenu restent d'accord). */
    private var compact by mutableStateOf(false)

    /** Bulle seule plutôt que le panneau : selon le réglage, et jamais sur l'écran de verrouillage. */
    private val wantCompact: Boolean
        get() = !expanded && !locked && when (vm.prefs.compactPanel) {
            2 -> true
            1 -> NavMode.active
            else -> false
        }

    override fun onSaveInstanceState(outState: Bundle) {
        super.onSaveInstanceState(outState)
        outState.putBoolean("expanded", expanded)
    }

    /** Fenêtre réduite et sans voile sombre pour la bulle (le reste de l'écran reste à l'appli en dessous), plein écran sinon. */
    private fun applyWindow() {
        compact = wantCompact
        vm.alwaysSendDictation = compact
        val a = window.attributes
        if (compact) {
            window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            a.width = WindowManager.LayoutParams.WRAP_CONTENT
            a.height = WindowManager.LayoutParams.WRAP_CONTENT
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS)
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
            a.dimAmount = 0.25f
            a.width = WindowManager.LayoutParams.MATCH_PARENT
            a.height = WindowManager.LayoutParams.MATCH_PARENT
            a.gravity = Gravity.NO_GRAVITY
            a.x = 0
            a.y = 0
        }
        window.attributes = a
    }

    /**
     * Contrôle du téléphone : la fenêtre de l'assistant ne doit plus recevoir les appuis (sinon les clics de Fillipe
     * tombent sur elle, même là où elle est transparente). Le panneau devient invisible ; la bulle reste visible.
     * (Lancée comme « activité d'assistant » par Android, elle ne peut pas passer en arrière-plan.)
     */
    private fun controlWindow(on: Boolean) {
        Journal.log("contrôle : fenêtre de l'assistant ${if (on) "transparente aux appuis" else "rétablie"} (${if (compact) "bulle" else "panneau"})")
        val a = window.attributes
        if (on) {
            window.addFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            if (!compact) {
                window.clearFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND)
                a.alpha = 0f
            }
        } else {
            window.clearFlags(WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE)
            a.alpha = 1f
        }
        window.attributes = a
        if (!on) applyWindow()
    }

    private fun placeWindow(gravity: Int, x: Int, y: Int) {
        if (!compact) return
        val a = window.attributes
        if (a.gravity == gravity && a.x == x && a.y == y) return
        a.gravity = gravity
        a.x = x
        a.y = y
        window.attributes = a
    }

    /** Taille de l'écran entier, barres comprises (la fenêtre, elle, ne fait que la taille de la bulle). */
    @Suppress("DEPRECATION")
    private fun screenSize(): IntSize =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) windowManager.maximumWindowMetrics.bounds.let { IntSize(it.width(), it.height()) }
        else android.util.DisplayMetrics().also { windowManager.defaultDisplay.getRealMetrics(it) }.let { IntSize(it.widthPixels, it.heightPixels) }

    /** Réglage « Nouvelle conversation à l'appel par raccourci » : chaque appui long repart de zéro. */
    private fun freshConversation() {
        if (!vm.busy && vm.prefs.conversation != 0 && vm.prefs.conversation == vm.prefs.instagram) vm.leaveInstagram()  // les demandes vocales n'y vont pas
        if (vm.prefs.newOnShortcut && !vm.busy) vm.newConversation()
    }

    private val keyguard get() = getSystemService(KeyguardManager::class.java)
    private var locked by mutableStateOf(false)

    /** Demande le déverrouillage si besoin (empreinte, code…), puis lance le micro. */
    private fun unlockThenListen() {
        if (!keyguard.isKeyguardLocked) {
            locked = false
            applyWindow()
            listen()
            return
        }
        locked = true
        applyWindow()
        keyguard.requestDismissKeyguard(this, object : KeyguardManager.KeyguardDismissCallback() {
            override fun onDismissSucceeded() {
                Journal.log("déverrouillé")
                locked = false
                applyWindow()
                listen()
            }

            override fun onDismissCancelled() = Journal.log("déverrouillage annulé")
            override fun onDismissError() = Journal.log("déverrouillage impossible")
        })
    }

    /** Micro activé par défaut à l'ouverture. */
    private fun listen() {
        if (!vm.prefs.loggedIn) {
            vm.notice = "Connecte-toi d'abord dans l'appli (bouton ↗)"
            return
        }
        if (!vm.recording && !vm.busy && !vm.transcribing) toggleMic()
    }

    private fun toggleMic() {
        if (vm.recording || ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            vm.toggleRecording()
        } else {
            askMic.launch(Manifest.permission.RECORD_AUDIO)
        }
    }

    override fun onResume() {
        super.onResume()
        Journal.log("fenêtre assistant visible")
        vm.warm()
        vm.uploadJournal()
    }

    override fun onStart() {
        super.onStart()
        WakeWord.windowVisible = true
        WakeWord.windowStartedAt = android.os.SystemClock.elapsedRealtime()
    }

    override fun onStop() {
        super.onStop()
        WakeWord.windowVisible = false
        Journal.log("fenêtre assistant en arrière-plan (écran allumé : ${getSystemService(PowerManager::class.java).isInteractive})")
        if (isChangingConfigurations) return  // rotation : la fenêtre est recréée, la voix et le micro continuent
        vm.speaker.stop()
        if (vm.recording) vm.toggleRecording()
        // Écran éteint : on ferme, le prochain appui long repart d'une fenêtre neuve.
        // (Pas pour un simple passage à la galerie ou à l'appareil photo, qui reviennent ici.)
        if (!getSystemService(PowerManager::class.java).isInteractive) finish()
    }

    override fun onDestroy() {
        super.onDestroy()
        Journal.log("fenêtre assistant détruite (fermée : $isFinishing)")
        if (isFinishing) ScreenCapture.clear()
    }
}

/** Feuille affichée sur l'écran de verrouillage, sans rien de la conversation. */
@Composable
private fun LockedSheet(onUnlock: () -> Unit, onClose: () -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.BottomCenter) {
        Surface(
            Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(topStart = 20.dp, topEnd = 20.dp),
            color = MaterialTheme.colorScheme.surface,
        ) {
            Column(
                Modifier.navigationBarsPadding().padding(24.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text("Déverrouille le téléphone pour parler à l'assistant")
                Button(onClick = onUnlock) { Text("Déverrouiller") }
                androidx.compose.material3.TextButton(onClick = onClose) { Text("Fermer") }
            }
        }
    }
}

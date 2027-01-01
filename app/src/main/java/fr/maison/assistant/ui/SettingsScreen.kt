package fr.maison.assistant.ui

import android.Manifest
import android.app.NotificationManager
import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Slider
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.compose.LifecycleResumeEffect
import fr.maison.assistant.BuildConfig
import fr.maison.assistant.ChatViewModel
import fr.maison.assistant.ControlService
import fr.maison.assistant.NavMode
import fr.maison.assistant.NotifService
import fr.maison.assistant.PhoneActions
import fr.maison.assistant.Updater
import fr.maison.assistant.WakeWord
import kotlinx.coroutines.launch

private val TABS = listOf("Général", "Voix", "Navigation", "Autorisations", "Compte")

/** Réglages par rubrique, choisie dans un menu déroulant. Chaque réglage est enregistré dès qu'on le change. */
@Composable
fun SettingsScreen(vm: ChatViewModel, onClose: () -> Unit) {
    var tab by rememberSaveable { mutableIntStateOf(if (vm.prefs.loggedIn) 0 else TABS.lastIndex) }
    var loggedIn by remember { mutableStateOf(vm.prefs.loggedIn) }

    Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
        Column(Modifier.safeDrawingPadding().imePadding()) {
            Row(Modifier.padding(start = 4.dp, end = 16.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                if (loggedIn) IconButton(onClick = onClose) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Retour") }
                Text("Réglages", fontWeight = FontWeight.SemiBold, fontSize = 20.sp, modifier = Modifier.padding(start = 12.dp))
            }
            SectionMenu(tab) { tab = it }
            Column(Modifier.verticalScroll(rememberScrollState()).padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                when (tab) {
                    0 -> GeneralTab(vm)
                    1 -> VoiceTab(vm)
                    2 -> NavigationTab(vm)
                    3 -> PermissionsTab()
                    else -> AccountTab(vm, loggedIn) { loggedIn = it }
                }
            }
        }
    }
}

/** Menu déroulant des rubriques, sous le titre. */
@Composable
private fun SectionMenu(selected: Int, onSelect: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
        OutlinedButton(onClick = { open = true }, Modifier.fillMaxWidth()) {
            Text(TABS[selected], Modifier.weight(1f), fontWeight = FontWeight.SemiBold)
            Icon(Icons.Filled.ArrowDropDown, "Choisir une rubrique")
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            TABS.forEachIndexed { i, title ->
                DropdownMenuItem(text = { Text(title) }, onClick = { onSelect(i); open = false })
            }
        }
    }
}

// ---------- Général ----------

@Composable
private fun GeneralTab(vm: ChatViewModel) {
    val p = vm.prefs
    val context = LocalContext.current
    var model by remember { mutableStateOf(p.model) }
    var think by remember { mutableStateOf(p.think) }
    var web by remember { mutableStateOf(p.web) }
    var speak by remember { mutableStateOf(p.speak) }
    var autoSend by remember { mutableStateOf(p.sendAfterDictation) }
    var newOnShortcut by remember { mutableStateOf(p.newOnShortcut) }
    var wake by remember { mutableStateOf(p.wakeWord) }

    Section("Mémoire", first = true)
    MemorySettings(vm)

    Section("« Ho Filipe »")
    Toggle("Écoute permanente", "Ouvre le panneau à la voix, hors ligne. Consomme de la batterie.", wake) {
        wake = it; WakeWord.setEnabled(context, it)
    }
    WakeState()

    Section("Modèle et réflexion")
    OutlinedTextField(model, { model = it; p.model = it }, Modifier.fillMaxWidth(), label = { Text("Modèle") }, singleLine = true)
    Toggle("Réflexion", "Réfléchit avant de répondre : plus juste, plus lent.", think) { think = it; p.think = it }
    Toggle("Recherche sur internet", "Peut chercher sur le web pendant la réponse.", web) { web = it; p.web = it }

    Section("Lecture et dictée")
    Toggle("Lire les réponses", "Lecture à voix haute (toujours après une question à l'oral).", speak) { speak = it; p.speak = it }
    Toggle("Envoyer dès la fin de la dictée", "Sinon, le texte attend dans la zone de saisie.", autoSend) { autoSend = it; p.sendAfterDictation = it }
    Toggle("Nouvelle conversation au raccourci", "Le panneau repart de zéro à chaque appel.", newOnShortcut) {
        newOnShortcut = it; p.newOnShortcut = it
    }
}

// ---------- Voix ----------

@Composable
private fun VoiceTab(vm: ChatViewModel) {
    val p = vm.prefs
    var voice by remember { mutableStateOf(p.voice) }
    var speed by remember { mutableStateOf(p.voiceSpeed) }
    var volume by remember { mutableStateOf(p.voiceVolume) }
    fun sample() = vm.speaker.speak("Bonjour, je suis ton assistant. Voici ma voix.")

    Section("Voix", first = true)
    VoicePicker(voice) { chosen -> voice = chosen; p.voice = chosen; sample() }

    Section("Vitesse : ${"%.1f".format(speed).replace('.', ',')}×")
    Hint("Plus lent à gauche, plus rapide à droite.")
    Slider(speed, { speed = Math.round(it * 10) / 10f; p.voiceSpeed = speed }, valueRange = 0.6f..1.6f, steps = 9,
        onValueChangeFinished = ::sample)

    Section("Volume : ${(volume * 100).toInt()} %")
    Hint("Par rapport au volume multimédia du téléphone.")
    Slider(volume, { volume = it; p.voiceVolume = it }, valueRange = 0.2f..1f, onValueChangeFinished = ::sample)
}

/** État en direct de l'écoute et dernières détections. */
@Composable
private fun WakeState() {
    val state = WakeWord.state
    if (state.isNotBlank()) Hint(state)
    val seen = WakeWord.detections
    if (seen.isNotEmpty()) {
        Text("Dernières détections (✓ ouvert, ✗ ignoré) :", fontSize = 13.sp)
        seen.forEach { Text(it, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
    }
}

// ---------- Navigation ----------

@Composable
private fun NavigationTab(vm: ChatViewModel) {
    val p = vm.prefs
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var navWake by remember { mutableStateOf(p.navWakeWord) }
    var autoMic by remember { mutableStateOf(p.navAutoMic) }
    var mediaButton by remember { mutableStateOf(p.mediaButtonEndsDictation) }
    var compact by remember { mutableStateOf(p.compactPanel) }
    var bubbleTheme by remember { mutableStateOf(p.bubbleTheme) }
    var app by remember { mutableStateOf(p.navApp) }
    var status by remember { mutableStateOf<String?>(null) }

    Section("Mode navigation", first = true)
    Toggle("Mode navigation", "Bluetooth et localisation activés, pensé pour la voiture.", NavMode.active) { on ->
        if (on) scope.launch { status = NavMode.enable(context).second }
        else status = NavMode.disable(context).second
    }
    status?.let { Hint(it) }
    Text("Appli de navigation", fontSize = 14.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf("maps" to "Google Maps", "waze" to "Waze").forEach { (id, label) ->
            FilterChip(selected = app == id, onClick = { app = id; p.navApp = id }, label = { Text(label) })
        }
    }

    Section("Pendant la navigation")
    Toggle("« Ho Filipe » actif", "L'écoute du mot d'éveil démarre avec le mode navigation.", navWake) {
        navWake = it; p.navWakeWord = it; WakeWord.navChanged(context)
    }
    Toggle("Micro rallumé après la réponse", "Pour enchaîner sans toucher l'écran, quand tu as parlé.", autoMic) {
        autoMic = it; p.navAutoMic = it
    }
    Toggle("Bouton lecture du casque ou de la voiture : terminer la dictée",
        "Pendant l'écoute, un appui sur lecture/pause coupe le micro et envoie (utile quand le bruit empêche de repérer la fin de phrase). Le reste du temps, le bouton pilote la musique.",
        mediaButton) {
        mediaButton = it; p.mediaButtonEndsDictation = it
    }

    Section("Panneau épuré")
    Hint("Juste une bulle micro par-dessus l'appli. Glisse-la vers le bas (la droite en paysage) pour le panneau complet.")
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(0 to "Jamais", 1 to "En navigation", 2 to "Toujours").forEach { (id, label) ->
            FilterChip(selected = compact == id, onClick = { compact = id; p.compactPanel = id }, label = { Text(label) })
        }
    }
    Text("Thème des bulles", fontSize = 14.sp)
    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        listOf(0 to "Comme le téléphone", 1 to "Clair", 2 to "Sombre").forEach { (id, label) ->
            FilterChip(selected = bubbleTheme == id, onClick = { bubbleTheme = id; p.bubbleTheme = id }, label = { Text(label) })
        }
    }
}

// ---------- Autorisations ----------

/** Toutes les autorisations de l'appli, relues à chaque retour sur l'écran. */
@Composable
private fun PermissionsTab() {
    val context = LocalContext.current
    var tick by remember { mutableIntStateOf(0) }
    LifecycleResumeEffect(Unit) {
        tick++
        onPauseOrDispose { }
    }
    @Suppress("UNUSED_EXPRESSION") tick  // relit l'état à chaque retour
    val nm = context.getSystemService(NotificationManager::class.java)
    fun open(intent: Intent) = context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    val details = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + context.packageName))

    Section("Assistant du téléphone", first = true)
    val assistant = isAssistant(context)
    PermissionRow("Assistant par défaut", "appui long sur le bouton d'accueil ou d'alimentation", assistant) {
        open(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS))
    }
    Hint("Applis par défaut → Assistant numérique → Assistant, et active « Utiliser une capture d'écran » pour lui montrer l'écran.")

    Section("Autorisations d'Android")
    Runtime(Manifest.permission.RECORD_AUDIO, "Micro", "dictée et « Ho Filipe »", { tick++ }, details)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU)
        Runtime(Manifest.permission.POST_NOTIFICATIONS, "Notifications", "alertes de veille, souvenirs à valider", { tick++ }, details)
    Runtime(Manifest.permission.READ_CONTACTS, "Contacts", "trouver un numéro ou une adresse", { tick++ }, details)
    Runtime(Manifest.permission.READ_CALENDAR, "Agenda", "chercher tes événements", { tick++ }, details)
    Runtime(Manifest.permission.CALL_PHONE, "Appels", "appeler (toujours confirmé d'un appui)", { tick++ }, details)
    Runtime(Manifest.permission.SEND_SMS, "SMS", "envoyer un message (toujours confirmé)", { tick++ }, details)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
        Runtime(Manifest.permission.BLUETOOTH_CONNECT, "Bluetooth", "l'activer, voir l'appareil connecté", { tick++ }, details)

    Section("Accès spéciaux")
    PermissionRow("Accès aux notifications", "lire et répondre aux messages, piloter la musique", NotifService.enabled(context)) {
        open(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
    }
    PermissionRow("Contrôle du téléphone", "voir l'écran, cliquer, écrire (service d'accessibilité)", ControlService.enabled()) {
        open(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
    }
    Hint("Accessibilité → Applis installées → « Assistant : contrôle du téléphone ». Si c'est grisé : fiche de l'appli → ⋮ → " +
        "« Autoriser les paramètres restreints », puis réessaie.")
    PermissionRow("Relance après mise à jour", "le contrôle se remet seul après chaque mise à jour",
        fr.maison.assistant.ControlRestore.canRestore(context)) {
        val cmd = "adb shell pm grant ${context.packageName} android.permission.WRITE_SECURE_SETTINGS"
        context.getSystemService(android.content.ClipboardManager::class.java)
            .setPrimaryClip(android.content.ClipData.newPlainText("adb", cmd))
        android.widget.Toast.makeText(context, "Commande copiée", android.widget.Toast.LENGTH_SHORT).show()
    }
    Hint("Une seule fois, depuis un ordinateur avec le débogage USB activé : « adb shell pm grant fr.maison.assistant " +
        "android.permission.WRITE_SECURE_SETTINGS ». « Autoriser » copie la commande. Sans ça, une notification te prévient " +
        "après une mise à jour qui a coupé le contrôle.")
    PermissionRow("Ne pas déranger", "l'activer ou le couper", nm.isNotificationPolicyAccessGranted) {
        open(Intent(Settings.ACTION_NOTIFICATION_POLICY_ACCESS_SETTINGS))
    }
    PermissionRow("Modifier les paramètres système", "régler la luminosité", Settings.System.canWrite(context)) {
        open(Intent(Settings.ACTION_MANAGE_WRITE_SETTINGS, Uri.parse("package:" + context.packageName)))
    }
    PermissionRow("Installer des applis", "mises à jour de l'assistant", context.packageManager.canRequestPackageInstalls()) {
        open(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + context.packageName)))
    }
}

private fun isAssistant(context: Context): Boolean = runCatching {
    context.getSystemService(RoleManager::class.java).isRoleHeld(RoleManager.ROLE_ASSISTANT)
}.getOrDefault(false)

/** Autorisation demandée par une fenêtre d'Android ; si elle a été refusée pour de bon, ouvre la fiche de l'appli. */
@Composable
private fun Runtime(permission: String, title: String, what: String, onResult: () -> Unit, details: Intent) {
    val context = LocalContext.current
    val granted = PhoneActions.has(context, permission)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { ok ->
        onResult()
        if (!ok) context.startActivity(Intent(details).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }
    PermissionRow(title, what, granted) {
        if (granted) context.startActivity(Intent(details).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) else ask.launch(permission)
    }
}

@Composable
private fun PermissionRow(title: String, what: String, granted: Boolean, onOpen: () -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(title)
            Text(if (granted) "✓ Autorisé · $what" else "✗ $what", fontSize = 13.sp,
                color = if (granted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant)
        }
        OutlinedButton(onClick = onOpen) { Text(if (granted) "Gérer" else "Autoriser") }
    }
}

// ---------- Compte ----------

@Composable
private fun AccountTab(vm: ChatViewModel, loggedIn: Boolean, setLoggedIn: (Boolean) -> Unit) {
    val p = vm.prefs
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var server by remember { mutableStateOf(p.server) }
    var username by remember { mutableStateOf(p.username) }
    var password by remember { mutableStateOf("") }
    var instructions by remember { mutableStateOf(p.instructions) }
    var status by remember { mutableStateOf<String?>(null) }
    var update by remember { mutableStateOf<Updater.Release?>(null) }
    var downloading by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf<Float?>(null) }  // null : taille inconnue

    Section("Serveur et compte", first = true)
    OutlinedTextField(server, { server = it; if (loggedIn) p.server = it }, Modifier.fillMaxWidth(), label = { Text("Adresse du site") },
        singleLine = true, keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri))
    if (loggedIn) {
        Text("Connecté en tant que ${p.username}", color = MaterialTheme.colorScheme.onSurfaceVariant)
        OutlinedButton(onClick = { vm.logout(); setLoggedIn(false) }) { Text("Se déconnecter") }
    } else {
        OutlinedTextField(username, { username = it }, Modifier.fillMaxWidth(), label = { Text("Identifiant") }, singleLine = true)
        OutlinedTextField(password, { password = it }, Modifier.fillMaxWidth(), label = { Text("Mot de passe") }, singleLine = true,
            visualTransformation = PasswordVisualTransformation(), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password))
        Button(onClick = {
            scope.launch {
                status = "Connexion…"
                runCatching { vm.login(server, username.trim(), password) }
                    .onSuccess { password = ""; setLoggedIn(true); status = "Connecté ✓" }
                    .onFailure { status = "⚠ ${it.message}" }
            }
        }) { Text("Se connecter") }
    }

    Section("Consignes")
    OutlinedTextField(instructions, { instructions = it; p.instructions = it }, Modifier.fillMaxWidth(), minLines = 4, keyboardOptions = Sentences,
        label = { Text("Personnalité, style, longueur…") })

    Section("Mises à jour")
    Text("Version installée : ${BuildConfig.VERSION_NAME}", color = MaterialTheme.colorScheme.onSurfaceVariant)
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedButton(onClick = {
            scope.launch {
                status = "Recherche d'une mise à jour…"
                runCatching { Updater.latest() }
                    .onSuccess { r ->
                        update = r?.takeIf { Updater.isNewer(it.version, BuildConfig.VERSION_NAME) }
                        status = when {
                            r == null -> "Aucune version publiée pour l'instant"
                            update != null -> "Version ${r.version} disponible"
                            else -> "Déjà à jour (${r.version})"
                        }
                    }
                    .onFailure { status = "⚠ ${it.message}" }
            }
        }) { Text("Vérifier") }
        update?.let { r ->
            Button(enabled = !downloading, onClick = {
                scope.launch {
                    downloading = true
                    progress = 0f
                    status = "Téléchargement de la ${r.version}…"
                    runCatching { Updater.install(context, r) { progress = it } }
                        .onSuccess { status = "Prêt ✓ : l'installeur d'Android s'ouvre" }
                        .onFailure { progress = null; downloading = false; status = "⚠ ${it.message}" }
                    downloading = false
                }
            }) { Text("Installer la ${r.version}") }
        }
    }
    if (downloading || progress == 1f) {
        // Barre de téléchargement : bleue pendant le téléchargement, verte quand l'APK est prêt.
        val ready = progress == 1f
        val color = if (ready) androidx.compose.ui.graphics.Color(0xFF2E7D32) else MaterialTheme.colorScheme.primary
        val p = progress
        if (p == null) LinearProgressIndicator(Modifier.fillMaxWidth(), color = color)
        else LinearProgressIndicator(progress = { p }, modifier = Modifier.fillMaxWidth(), color = color)
        if (!ready && p != null) Text("${(p * 100).toInt()} %", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    }
    status?.let { Text(it, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

// ---------- Éléments communs ----------

@Composable
private fun Section(title: String, first: Boolean = false) {
    if (!first) HorizontalDivider(Modifier.padding(top = 8.dp), color = MaterialTheme.colorScheme.outline)
    Text(title, fontWeight = FontWeight.SemiBold, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun Hint(text: String) {
    Text(text, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
}

/** Interrupteur avec une description très courte en dessous. */
@Composable
private fun Toggle(label: String, hint: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(label)
            if (hint.isNotBlank()) Hint(hint)
        }
        Switch(checked, onChange)
    }
}

private val VOICES = listOf(
    "tom" to "Tom", "pierre" to "Pierre", "gilles" to "Gilles", "siwis" to "Siwis", "jessica" to "Jessica",
)

/** Choix de la voix : un appui la sélectionne et la fait entendre. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VoicePicker(selected: String, onPick: (String) -> Unit) {
    Column {
        Text("Voix (appuie pour l'écouter)", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            VOICES.forEach { (id, label) ->
                FilterChip(selected = id == selected, onClick = { onPick(id) }, label = { Text(label) })
            }
        }
    }
}

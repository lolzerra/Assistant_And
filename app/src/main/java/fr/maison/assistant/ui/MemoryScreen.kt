package fr.maison.assistant.ui

import android.content.Intent
import android.text.format.DateUtils
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.clickable
import androidx.compose.material3.Surface
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.TabRow
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.core.app.NotificationManagerCompat
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import fr.maison.assistant.Api
import fr.maison.assistant.ChatViewModel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Réglages → Mémoire : interrupteur (gardé sur le serveur, commun avec le site) et gestion des souvenirs. */
@Composable
fun MemorySettings(vm: ChatViewModel) {
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf<Boolean?>(null) }
    var count by remember { mutableStateOf(0) }
    var waiting by remember { mutableStateOf(0) }
    var open by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(open) {
        if (!open && vm.prefs.loggedIn) runCatching { vm.api.memory() }
            .onSuccess { (on, list) -> enabled = on; count = list.size }
            .onFailure { error = it.message }
        if (!open && vm.prefs.loggedIn) runCatching { vm.api.memoryProposals().size }.onSuccess { waiting = it }
    }

    Text("Ce que l'assistant retient de toi d'une conversation à l'autre (commun avec le site).",
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text("Mémoire activée", Modifier.weight(1f))
        Switch(checked = enabled == true, enabled = enabled != null, onCheckedChange = { on ->
            enabled = on
            scope.launch { runCatching { vm.api.memoryEnabled(on) }.onFailure { enabled = !on; error = it.message } }
        })
    }
    OutlinedButton(onClick = { open = true }, enabled = enabled != null) {
        Text("Voir la mémoire ($count souvenir${if (count > 1) "s" else ""}" + (if (waiting > 0) ", $waiting à valider" else "") + ")")
    }
    error?.let { Text("⚠ $it", color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
    if (open) MemoryDialog(vm) { open = false }
}

@Composable
private fun MemoryDialog(vm: ChatViewModel, onDismiss: () -> Unit) {
    val scope = rememberCoroutineScope()
    var query by remember { mutableStateOf("") }
    var list by remember { mutableStateOf<List<Api.Memory>?>(null) }
    var error by remember { mutableStateOf<String?>(null) }
    var adding by remember { mutableStateOf("") }
    var addingTitle by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<Api.Memory?>(null) }
    var reload by remember { mutableStateOf(0) }
    var proposals by remember { mutableStateOf<List<Api.Proposal>>(emptyList()) }
    var tab by remember { mutableStateOf(0) }
    var tips by remember { mutableStateOf<List<Api.ControlTip>?>(null) }
    var fixes by remember { mutableStateOf<List<Api.DictationFix>?>(null) }
    val context = LocalContext.current

    LaunchedEffect(query, reload) {
        delay(250)
        runCatching { vm.api.memory(query.trim()).second }.onSuccess { list = it; error = null }.onFailure { error = it.message }
        runCatching { vm.api.memoryProposals() }.onSuccess { proposals = it }
        runCatching { vm.api.controlTips() }.onSuccess { tips = it }
        runCatching { vm.api.dictationFixes() }.onSuccess { fixes = it }
    }
    fun act(block: suspend () -> Unit) = scope.launch {
        runCatching { block() }.onSuccess { reload++ }.onFailure { error = it.message }
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("🧠 Mémoire") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                TabRow(selectedTabIndex = tab) {
                    Tab(selected = tab == 0, onClick = { tab = 0 }, text = { Text("Souvenirs") })
                    Tab(selected = tab == 1, onClick = { tab = 1 }, text = { Text("Contrôle") })
                    Tab(selected = tab == 2, onClick = { tab = 2 }, text = { Text("Dictée") })
                }
                if (tab == 1) {
                    ControlTipAdd { pkg, app, title, text -> act { vm.api.controlTipAdd(pkg, app, title, text) } }
                    ControlTips(tips) { t -> tips = tips?.minus(t); act { vm.api.controlTipDelete(t.id) } }
                    error?.let { Text("⚠ $it", color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
                    return@Column
                }
                if (tab == 2) {
                    DictationFixes(fixes, onAdd = { heard, wanted -> act { vm.api.dictationFixAdd(heard, wanted) } },
                        onDelete = { f -> fixes = fixes?.minus(f); act { vm.api.dictationFixDelete(f.id) } })
                    error?.let { Text("⚠ $it", color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
                    return@Column
                }
                if (proposals.isNotEmpty()) {
                    Text("À valider (${proposals.size})", fontWeight = FontWeight.SemiBold)
                    Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        proposals.forEach { p ->
                            Surface(color = MaterialTheme.colorScheme.secondaryContainer, shape = MaterialTheme.shapes.medium) {
                                Column(Modifier.fillMaxWidth().padding(10.dp)) {
                                    Text(proposalText(p), fontSize = 14.sp)
                                    if (p.type == "modif" && p.oldText.isNotBlank()) Text(p.oldText, fontSize = 12.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                                        fun decide(accept: Boolean) {
                                            proposals = proposals - p
                                            NotificationManagerCompat.from(context).cancel("souvenir", p.id)
                                            act { vm.api.memoryDecide(p.id, accept) }
                                        }
                                        TextButton(onClick = { decide(false) }) { Text("Refuser") }
                                        TextButton(onClick = { decide(true) }) { Text("Valider") }
                                    }
                                }
                            }
                        }
                    }
                }
                OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Rechercher") })
                OutlinedTextField(addingTitle, { addingTitle = it.take(60) }, Modifier.fillMaxWidth(), singleLine = true,
                    label = { Text("Titre du nouveau souvenir") })
                Row(verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(adding, { adding = it.take(300) }, Modifier.weight(1f), keyboardOptions = Sentences, label = { Text("Description") })
                    TextButton(enabled = adding.isNotBlank(), onClick = {
                        val title = addingTitle.trim()
                        val text = adding.trim()
                        adding = ""
                        addingTitle = ""
                        act { vm.api.memoryAdd(title, text) }
                    }) { Text("Ajouter") }
                }
                error?.let { Text("⚠ $it", color = MaterialTheme.colorScheme.error, fontSize = 13.sp) }
                val items = list
                when {
                    items == null -> Text("Chargement…")
                    items.isEmpty() -> Text(if (query.isBlank()) "Rien pour l'instant : elle se remplit au fil des conversations." else "Aucun résultat.",
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                    else -> LazyColumn(Modifier.heightIn(max = 380.dp)) {
                        items(items, key = { it.id }) { m ->
                            Row(Modifier.fillMaxWidth().clickable { editing = m }.padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    if (m.title.isNotBlank()) Text(m.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                                    Text(m.text, fontSize = 14.sp)
                                    Text(DateUtils.getRelativeTimeSpanString(m.updated).toString() + " · utilisé ${m.uses} fois", fontSize = 11.sp,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                IconButton(onClick = { act { vm.api.memoryDelete(m.id) } }) { Icon(Icons.Default.Close, "Oublier") }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Fermer") } },
    )

    editing?.let { m ->
        var text by remember(m.id) { mutableStateOf(m.text) }
        var title by remember(m.id) { mutableStateOf(m.title) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text("Modifier le souvenir") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(title, { title = it.take(60) }, Modifier.fillMaxWidth(), singleLine = true, label = { Text("Titre") })
                    OutlinedTextField(text, { text = it.take(300) }, Modifier.fillMaxWidth(), minLines = 3, keyboardOptions = Sentences, label = { Text("Description") })
                }
            },
            confirmButton = {
                TextButton(enabled = text.isNotBlank(), onClick = { editing = null; act { vm.api.memoryEdit(m.id, title.trim(), text.trim()) } }) { Text("Enregistrer") }
            },
            dismissButton = { TextButton(onClick = { editing = null }) { Text("Annuler") } },
        )
    }
}

/** Bouton « Ajouter une astuce » : choix de l'appli parmi celles du téléphone, titre, description. */
@Composable
private fun ControlTipAdd(onAdd: (pkg: String, app: String, title: String, text: String) -> Unit) {
    val context = LocalContext.current
    var open by remember { mutableStateOf(false) }
    var app by remember { mutableStateOf<Pair<String, String>?>(null) }  // nom, paquet
    var picking by remember { mutableStateOf(false) }
    var title by remember { mutableStateOf("") }
    var text by remember { mutableStateOf("") }
    val apps = remember {
        val pm = context.packageManager
        pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .filter { it.second != context.packageName }.distinctBy { it.second }.sortedBy { it.first.lowercase() }
    }
    if (!open) {
        OutlinedButton(onClick = { open = true }) { Text("＋ Ajouter une astuce") }
        return
    }
    Box {
        OutlinedButton(onClick = { picking = true }, Modifier.fillMaxWidth()) {
            Text(app?.first ?: "Choisir l'appli…")
        }
        DropdownMenu(expanded = picking, onDismissRequest = { picking = false }, modifier = Modifier.heightIn(max = 360.dp)) {
            apps.forEach { a -> DropdownMenuItem(text = { Text(a.first) }, onClick = { app = a; picking = false }) }
        }
    }
    OutlinedTextField(title, { title = it.take(60) }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("Titre, ex. « Ouvrir une conversation »") })
    OutlinedTextField(text, { text = it.take(300) }, Modifier.fillMaxWidth(), minLines = 2, keyboardOptions = Sentences,
        label = { Text("Description, ex. « Appuyer sur le nom de la personne »") })
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
        TextButton(onClick = { open = false; title = ""; text = "" }) { Text("Annuler") }
        TextButton(enabled = app != null && text.isNotBlank(), onClick = {
            val a = app ?: return@TextButton
            onAdd(a.second, a.first, title.trim(), text.trim())
            open = false; title = ""; text = ""
        }) { Text("Ajouter") }
    }
}

/** Astuces notées par l'assistant pendant le contrôle du téléphone, groupées par appli. */
@Composable
private fun ControlTips(tips: List<Api.ControlTip>?, onDelete: (Api.ControlTip) -> Unit) {
    Text("Ce que l'assistant a appris en pilotant ton téléphone. Il ne reçoit que les astuces de l'appli à l'écran.",
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    when {
        tips == null -> Text("Chargement…")
        tips.isEmpty() -> Text("Rien pour l'instant : l'assistant note une astuce quand il découvre comment faire quelque chose dans une appli.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        else -> LazyColumn(Modifier.heightIn(max = 460.dp)) {
            tips.groupBy { it.app }.forEach { (app, list) ->
                item(key = "app-$app") {
                    Text(app, fontWeight = FontWeight.SemiBold, fontSize = 15.sp, modifier = Modifier.padding(top = 8.dp, bottom = 2.dp))
                }
                items(list, key = { it.id }) { t ->
                    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            if (t.title.isNotBlank()) Text(t.title, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                            Text(t.tip, fontSize = 14.sp)
                            Text(DateUtils.getRelativeTimeSpanString(t.created).toString(), fontSize = 11.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                        IconButton(onClick = { onDelete(t) }) { Icon(Icons.Default.Close, "Oublier") }
                    }
                }
            }
        }
    }
}

/** Corrections de dictée : ce que la dictée écrit → ce qu'il faut écrire. */
@Composable
private fun DictationFixes(fixes: List<Api.DictationFix>?, onAdd: (heard: String, wanted: String) -> Unit, onDelete: (Api.DictationFix) -> Unit) {
    var heard by remember { mutableStateOf("") }
    var wanted by remember { mutableStateOf("") }
    Text("Quand la dictée se trompe toujours sur le même mot, il est remplacé avant d'être envoyé. Plusieurs écritures : sépare-les par des virgules.",
        color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
    OutlinedTextField(heard, { heard = it.take(400) }, Modifier.fillMaxWidth(), singleLine = true,
        label = { Text("La dictée écrit, ex. « Thibaut »") })
    Row(verticalAlignment = Alignment.CenterVertically) {
        OutlinedTextField(wanted, { wanted = it.take(60) }, Modifier.weight(1f), singleLine = true,
            label = { Text("Il faut écrire") })
        TextButton(enabled = heard.isNotBlank() && wanted.isNotBlank(), onClick = {
            onAdd(heard.trim(), wanted.trim())
            heard = ""; wanted = ""
        }) { Text("Ajouter") }
    }
    when {
        fixes == null -> Text("Chargement…")
        fixes.isEmpty() -> Text("Aucune correction pour l'instant.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        else -> LazyColumn(Modifier.heightIn(max = 320.dp)) {
            items(fixes, key = { it.id }) { f ->
                Row(Modifier.fillMaxWidth().padding(vertical = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(buildAnnotatedString {
                        append("${f.heard} → ")
                        withStyle(SpanStyle(fontWeight = FontWeight.SemiBold)) { append(f.wanted) }
                    }, Modifier.weight(1f), fontSize = 14.sp)
                    IconButton(onClick = { onDelete(f) }) { Icon(Icons.Default.Close, "Retirer") }
                }
            }
        }
    }
}

/** « Nouveau souvenir : titre - description », « Mise à jour du souvenir "titre" : description »… */
private fun proposalText(p: Api.Proposal) = buildAnnotatedString {
    val bold = SpanStyle(fontWeight = FontWeight.SemiBold)
    when (p.type) {
        "ajout" -> { append("Nouveau souvenir : "); withStyle(bold) { append(p.title) }; append(" - ${p.text}") }
        "modif" -> { append("Mise à jour du souvenir « "); withStyle(bold) { append(p.oldTitle.ifBlank { p.title }) }; append(" » : ${p.text}") }
        else -> { append("Oublier le souvenir « "); withStyle(bold) { append(p.title) }; append(" » : ${p.text}") }
    }
}

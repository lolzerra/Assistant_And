package fr.maison.assistant.ui

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.LocalTextSelectionColors
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.text.selection.TextSelectionColors
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import fr.maison.assistant.ChatViewModel
import fr.maison.assistant.Msg

/** Champs de texte libre : majuscule automatique en début de phrase (Compose ne la demande pas au clavier par défaut). */
val Sentences = KeyboardOptions(capitalization = KeyboardCapitalization.Sentences)

/** Texte sélectionnable sur un fond coloré : poignées et surlignage de la couleur du texte, sinon invisibles. */
@Composable
fun SelectableOn(text: Color, content: @Composable () -> Unit) {
    CompositionLocalProvider(LocalTextSelectionColors provides TextSelectionColors(text, text.copy(alpha = 0.35f))) {
        SelectionContainer { content() }
    }
}

/** Sous un message en échec : le renvoie tel quel, pièces jointes comprises. */
@Composable
fun RetryButton(vm: ChatViewModel, m: Msg) {
    if (m.retry == null) return
    TextButton(onClick = { vm.retry(m) }, enabled = !vm.busy, contentPadding = PaddingValues(horizontal = 8.dp)) {
        Icon(Icons.Default.Refresh, null)
        Text(" Réessayer")
    }
}

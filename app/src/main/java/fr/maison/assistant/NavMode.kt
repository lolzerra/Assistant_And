package fr.maison.assistant

import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Mode navigation (en voiture) : demandé à l'oral (outil telephone_mode_navigation) ou depuis ⋮ → Mode navigation.
 * L'activation demande d'allumer le Bluetooth et la localisation : Android affiche ses fenêtres, l'utilisateur accepte
 * d'un appui (une appli ne peut pas les allumer seule).
 */
object NavMode {
    var active by mutableStateOf(false)

    /** Demande en cours, lue par BluetoothActivity. */
    @Volatile var pendingBluetooth: CompletableDeferred<Boolean>? = null

    fun bluetoothOn(context: Context) =
        context.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true

    /** Allume le Bluetooth si besoin (fenêtre d'Android). Renvoie l'état obtenu. */
    suspend fun ensureBluetooth(context: Context): String {
        val adapter = context.getSystemService(BluetoothManager::class.java)?.adapter ?: return "absent"
        if (adapter.isEnabled) return "déjà actif"
        val answer = CompletableDeferred<Boolean>()
        pendingBluetooth = answer
        val shown = runCatching {
            context.startActivity(Intent(context, BluetoothActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }.onFailure { Journal.log("bluetooth : fenêtre impossible (${it.message})") }.isSuccess
        val ok = if (shown) withTimeoutOrNull(30_000) { answer.await() } else null
        pendingBluetooth = null
        if (ok == true) withTimeoutOrNull(4_000) { while (!adapter.isEnabled) delay(200) }
        delay(300)
        return when {
            adapter.isEnabled -> "activé"
            ok == false -> "refusé par l'utilisateur"
            else -> "pas activé"
        }.also { Journal.log("bluetooth : $it") }
    }

    /** Appareils audio Bluetooth connectés (voiture, écouteurs…), sans autorisation particulière. */
    private fun audioDevices(context: Context): List<String> {
        val am = context.getSystemService(android.media.AudioManager::class.java) ?: return emptyList()
        val bt = setOf(android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            android.media.AudioDeviceInfo.TYPE_BLE_HEADSET, android.media.AudioDeviceInfo.TYPE_BLE_SPEAKER)
        return am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS).filter { it.type in bt }
            .map { it.productName.toString() }.filter { it.isNotBlank() }.distinct()
    }

    private fun openSettings(context: Context, action: String) = runCatching {
        context.startActivity(Intent(action).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }.isSuccess

    /**
     * Outil telephone_connexions : état, activation (fenêtres d'Android) ou coupure (Android ne laisse pas une appli
     * couper le Bluetooth ni la localisation : on ouvre la page des réglages). Renvoie (texte pour le modèle, statut).
     */
    suspend fun connections(context: Context, bluetooth: String, location: String): Pair<String, String> {
        val text = mutableListOf<String>()
        val shown = mutableListOf<String>()
        when (bluetooth) {
            "activer" -> { val r = ensureBluetooth(context); text += "Bluetooth : $r"; shown += "Bluetooth ${if (bluetoothOn(context)) "✓" else "✗"}" }
            "desactiver" -> if (!bluetoothOn(context)) { text += "Bluetooth : déjà coupé"; shown += "Bluetooth déjà coupé" } else {
                val ok = openSettings(context, android.provider.Settings.ACTION_BLUETOOTH_SETTINGS)
                text += "Bluetooth : Android ne permet pas à une appli de le couper ; " +
                    (if (ok) "la page Bluetooth des réglages est ouverte, l'utilisateur le coupe d'un appui" else "réglages impossibles à ouvrir")
                shown += "Bluetooth : réglages ouverts"
            }
        }
        when (location) {
            "activer" -> { Location.ensure(context); val on = Location.enabled(context); text += "Localisation : ${if (on) "active" else "toujours coupée (refusée ?)"}"; shown += "Localisation ${if (on) "✓" else "✗"}" }
            "desactiver" -> if (!Location.enabled(context)) { text += "Localisation : déjà coupée"; shown += "Localisation déjà coupée" } else {
                val ok = openSettings(context, android.provider.Settings.ACTION_LOCATION_SOURCE_SETTINGS)
                text += "Localisation : Android ne permet pas à une appli de la couper ; " +
                    (if (ok) "la page Localisation des réglages est ouverte, l'utilisateur la coupe d'un appui" else "réglages impossibles à ouvrir")
                shown += "Localisation : réglages ouverts"
            }
        }
        // État final, toujours renvoyé.
        val devices = audioDevices(context)
        text += "État actuel : Bluetooth ${if (bluetoothOn(context)) "activé" else "coupé"}" +
            (if (devices.isNotEmpty()) " (connecté à : ${devices.joinToString(", ")})" else if (bluetoothOn(context)) " (aucun appareil audio connecté)" else "") +
            ", localisation ${if (Location.enabled(context)) "active" else "coupée"}, mode navigation ${if (active) "actif" else "inactif"}."
        if (shown.isEmpty()) shown += "Bluetooth ${if (bluetoothOn(context)) "✓" else "✗"} · Localisation ${if (Location.enabled(context)) "✓" else "✗"}"
        Journal.log("connexions : ${text.joinToString(" | ")}")
        return text.joinToString("\n") to "📶 " + shown.joinToString(" · ")
    }

    /** Active le mode : Bluetooth puis localisation. Renvoie le texte pour le modèle. */
    suspend fun enable(context: Context): Pair<String, String> {
        val bt = ensureBluetooth(context)
        Location.ensure(context)
        val loc = if (Location.enabled(context)) "active" else "coupée"
        active = true
        WakeWord.navChanged(context)
        Journal.log("mode navigation activé (bluetooth $bt, localisation $loc)")
        return "Mode navigation activé. Bluetooth : $bt. Localisation : $loc." to
            "🚗 Mode navigation · Bluetooth ${if (bluetoothOn(context)) "✓" else "✗"} · Localisation ${if (loc == "active") "✓" else "✗"}"
    }

    fun disable(context: Context): Pair<String, String> {
        active = false
        WakeWord.navChanged(context)
        Journal.log("mode navigation coupé")
        return "Mode navigation coupé." to "🚗 Mode navigation coupé"
    }
}

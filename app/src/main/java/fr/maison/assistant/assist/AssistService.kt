package fr.maison.assistant.assist

import android.service.voice.VoiceInteractionService
import fr.maison.assistant.Journal

/** Service déclaré pour le rôle « assistant numérique » ; tout se passe dans la session. */
class AssistService : VoiceInteractionService() {
    override fun onReady() {
        super.onReady()
        instance = this
        Journal.log("service assistant prêt")
    }

    override fun onShutdown() {
        Journal.log("service assistant arrêté")
        if (instance === this) instance = null
        super.onShutdown()
    }

    companion object {
        /** Pour ouvrir l'assistant quand « Ho Filipe » est entendu (showSession). */
        @Volatile var instance: AssistService? = null
    }
}

package fr.maison.assistant

import android.app.Application

class AssistantApp : Application() {
    override fun onCreate() {
        super.onCreate()
        Journal.init(this)
        ControlRestore.check(this)  // contrôle du téléphone coché mais arrêté (mise à jour, plantage) : relance
        NotifService.check(this)  // même chose pour la lecture des notifications
    }
}

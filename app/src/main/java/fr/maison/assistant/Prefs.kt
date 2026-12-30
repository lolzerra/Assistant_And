package fr.maison.assistant

import android.content.Context

/** Réglages de l'appli, gardés sur le téléphone. Le jeton du serveur n'est jamais affiché. */
class Prefs(context: Context) {
    private val p = context.getSharedPreferences("assistant", Context.MODE_PRIVATE)

    var server: String
        get() = (p.getString("server", DEFAULT_SERVER) ?: DEFAULT_SERVER).let { if (it == OLD_SERVER) DEFAULT_SERVER else it }
        set(v) = p.edit().putString("server", v.trim().trimEnd('/')).apply()
    var token: String
        get() = p.getString("token", "") ?: ""
        set(v) = p.edit().putString("token", v).apply()
    var username: String
        get() = p.getString("username", "") ?: ""
        set(v) = p.edit().putString("username", v).apply()
    var model: String
        get() = p.getString("model", "qwen3.8") ?: "qwen3.8"
        set(v) = p.edit().putString("model", v.trim()).apply()
    var think: Boolean
        get() = p.getBoolean("think", false)
        set(v) = p.edit().putBoolean("think", v).apply()
    var web: Boolean
        get() = p.getBoolean("web", true)
        set(v) = p.edit().putBoolean("web", v).apply()
    var speak: Boolean
        get() = p.getBoolean("speak", true)
        set(v) = p.edit().putBoolean("speak", v).apply()
    var sendAfterDictation: Boolean
        get() = p.getBoolean("send_after_dictation", true)
        set(v) = p.edit().putBoolean("send_after_dictation", v).apply()
    /** Voix de lecture : tom, siwis, jessica, pierre, gilles (voir /api/speech/voices). */
    var voice: String
        get() = p.getString("voice", "tom") ?: "tom"
        set(v) = p.edit().putString("voice", v).apply()

    /** Panneau épuré (juste une bulle micro) : 0 jamais, 1 en mode navigation, 2 toujours. */
    var compactPanel: Int
        get() = p.getInt("compact_panel", 1)
        set(v) = p.edit().putInt("compact_panel", v).apply()

    /** Thème des bulles du panneau épuré : 0 comme le téléphone, 1 clair, 2 sombre. */
    var bubbleTheme: Int
        get() = p.getInt("bubble_theme", 0)
        set(v) = p.edit().putInt("bubble_theme", v).apply()

    /** Place de la bulle micro, en fraction de l'écran (x, y), retenue à part en portrait et en paysage. */
    fun bubblePos(landscape: Boolean): Pair<Float, Float> {
        val k = if (landscape) "bubble_land" else "bubble_port"
        return Pair(p.getFloat("${k}_x", 1f), p.getFloat("${k}_y", if (landscape) 0.3f else 0.45f))
    }

    fun setBubblePos(landscape: Boolean, x: Float, y: Float) {
        val k = if (landscape) "bubble_land" else "bubble_port"
        p.edit().putFloat("${k}_x", x).putFloat("${k}_y", y).apply()
    }

    /** Vitesse de lecture (1 = normale). */
    var voiceSpeed: Float
        get() = p.getFloat("voice_speed", 1f)
        set(v) = p.edit().putFloat("voice_speed", v).apply()

    /** Volume de la voix, relatif au volume multimédia du téléphone (1 = plein). */
    var voiceVolume: Float
        get() = p.getFloat("voice_volume", 1f)
        set(v) = p.edit().putFloat("voice_volume", v).apply()
    var newOnShortcut: Boolean
        get() = p.getBoolean("new_on_shortcut", true)
        set(v) = p.edit().putBoolean("new_on_shortcut", v).apply()
    var instructions: String
        get() = p.getString("instructions", DEFAULT_INSTRUCTIONS) ?: DEFAULT_INSTRUCTIONS
        set(v) = p.edit().putString("instructions", v).apply()
    var wakeWord: Boolean  // écoute de « Ho Filipe » en permanence (en plus du mode navigation)
        get() = p.getBoolean("wake_word", false)
        set(v) = p.edit().putBoolean("wake_word", v).apply()

    var navWakeWord: Boolean  // « Ho Filipe » actif d'office en mode navigation
        get() = p.getBoolean("nav_wake_word", true)
        set(v) = p.edit().putBoolean("nav_wake_word", v).apply()
    var navAutoMic: Boolean  // en mode navigation, le micro se rallume à la fin de la réponse lue
        get() = p.getBoolean("nav_auto_mic", true)
        set(v) = p.edit().putBoolean("nav_auto_mic", v).apply()

    /** Bouton lecture/pause du casque ou de la voiture : termine la dictée et l'envoie. */
    var mediaButtonEndsDictation: Boolean
        get() = p.getBoolean("media_button_ends_dictation", true)
        set(v) = p.edit().putBoolean("media_button_ends_dictation", v).apply()

    var navApp: String  // appli du mode navigation lancé à la main : "maps" ou "waze"
        get() = p.getString("nav_app", "maps") ?: "maps"
        set(v) = p.edit().putString("nav_app", v).apply()

    /** Conversation « Instagram » (0 : pas encore connue) et celle d'avant, reprise quand on en sort. */
    var instagram: Int
        get() = p.getInt("instagram", 0)
        set(v) = p.edit().putInt("instagram", v).apply()
    var beforeInstagram: Int
        get() = p.getInt("before_instagram", 0)
        set(v) = p.edit().putInt("before_instagram", v).apply()
    /** Durée pendant laquelle Fillipe regarde un réel à l'écran, en secondes. */
    var reelSeconds: Int
        get() = p.getInt("reel_seconds", 20)
        set(v) = p.edit().putInt("reel_seconds", v).apply()

    var conversation: Int
        get() = p.getInt("conversation", 0)
        set(v) = p.edit().putInt("conversation", v).apply()

    /** Clé du compte qui signe les alertes relayées par Home Assistant (jamais affichée). */
    var alertKey: String
        get() = p.getString("alert_key", "") ?: ""
        set(v) = p.edit().putString("alert_key", v).apply()
    var alertRelayConfirmed: Boolean
        get() = p.getBoolean("alert_relay_ok", false)
        set(v) = p.edit().putBoolean("alert_relay_ok", v).apply()

    val loggedIn get() = token.isNotEmpty()

    companion object {
        const val DEFAULT_SERVER = "https://192.168.1.41:8443"
        /** Ancienne adresse en clair : remplacée d'office par le https (même serveur, même jeton). */
        const val OLD_SERVER = "http://192.168.1.41:8080"
        const val DEFAULT_INSTRUCTIONS =
            "Tu es l'assistant personnel sur le téléphone. Réponds en français, de façon courte et claire, " +
                "sauf si on te demande des détails. Quand une image ou une capture d'écran est jointe, décris ce qui est utile pour la question."
    }
}

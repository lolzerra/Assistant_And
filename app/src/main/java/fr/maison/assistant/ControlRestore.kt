package fr.maison.assistant

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat

/**
 * Après une mise à jour de l'appli, Android coupe parfois le service d'accessibilité (contrôle du téléphone) : il
 * reste coché dans les réglages mais ne tourne plus, ou il est décoché. Si l'utilisateur a donné une fois la
 * permission WRITE_SECURE_SETTINGS (adb), l'appli le relance seule ; sinon une notification ouvre la page à régler.
 */
object ControlRestore {
    private const val CHANNEL = "controle"
    private const val NOTIF_ID = 4201
    private const val PREF = "control_wanted"
    @Volatile private var lastRestore = -60_000L  // le service a déjà tourné : l'utilisateur veut le contrôle

    fun component(context: Context) = ComponentName(context, ControlService::class.java)

    fun canRestore(context: Context) =
        context.checkSelfPermission(Manifest.permission.WRITE_SECURE_SETTINGS) == PackageManager.PERMISSION_GRANTED

    private fun enabledList(context: Context): List<String> =
        Settings.Secure.getString(context.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            .orEmpty().split(':').filter { it.isNotBlank() }

    private fun isOurs(context: Context, entry: String) =
        ComponentName.unflattenFromString(entry)?.let { it == component(context) } == true

    /** Le service tourne : on retient que l'utilisateur veut le contrôle. */
    fun markWanted(context: Context) {
        context.getSharedPreferences("controle", Context.MODE_PRIVATE).edit().putBoolean(PREF, true).apply()
        NotificationManagerCompat.from(context).cancel(NOTIF_ID)
    }

    /**
     * Relance le service s'il devrait tourner et ne tourne pas : coché dans les réglages d'Android mais arrêté (« Ce
     * service ne fonctionne pas »), ou décoché par une mise à jour alors qu'il tournait avant ([afterUpdate]).
     */
    fun check(context: Context, afterUpdate: Boolean = false) {
        val app = context.applicationContext
        // Laisse quelques secondes à Android pour relier le service de lui-même.
        Handler(Looper.getMainLooper()).postDelayed({
            if (ControlService.enabled()) return@postDelayed
            val listed = enabledList(app).any { isOurs(app, it) }
            val wanted = app.getSharedPreferences("controle", Context.MODE_PRIVATE).getBoolean(PREF, false)
            if (!listed && !(afterUpdate && wanted)) return@postDelayed
            Journal.log("contrôle : service arrêté (coché : $listed, permission de relance : ${canRestore(app)})")
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastRestore < 15_000) return@postDelayed  // déjà relancé (démarrage + mise à jour)
            lastRestore = now
            if (canRestore(app)) restore(app) else notifyOff(app)
        }, 4000)
    }

    fun afterUpdate(context: Context) = check(context, afterUpdate = true)

    /** Retire puis remet le service dans la liste d'Android : il redémarre. */
    fun restore(context: Context): Boolean = runCatching {
        val cr = context.contentResolver
        val others = enabledList(context).filterNot { isOurs(context, it) }
        Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES, others.joinToString(":"))
        Handler(Looper.getMainLooper()).postDelayed({
            Settings.Secure.putString(cr, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES,
                (others + component(context).flattenToString()).joinToString(":"))
            Settings.Secure.putInt(cr, Settings.Secure.ACCESSIBILITY_ENABLED, 1)
            Journal.log("contrôle : service relancé après la mise à jour")
        }, 600)
        true
    }.onFailure { Journal.log("contrôle : relance impossible (${it.message})") }.getOrDefault(false)

    private fun notifyOff(context: Context) {
        Journal.log("contrôle : service coupé par la mise à jour, notification")
        val nm = context.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "Contrôle du téléphone", NotificationManager.IMPORTANCE_DEFAULT))
        val open = PendingIntent.getActivity(context, 0,
            Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK), PendingIntent.FLAG_IMMUTABLE)
        val n = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_menu_manage)
            .setContentTitle("Contrôle du téléphone à réactiver")
            .setContentText("La mise à jour l'a coupé : désactive puis réactive « Assistant : contrôle du téléphone ».")
            .setStyle(NotificationCompat.BigTextStyle().bigText("La mise à jour l'a coupé : désactive puis réactive " +
                "« Assistant : contrôle du téléphone ». Pour que ce soit automatique, vois ⚙ Réglages → Autorisations."))
            .setContentIntent(open).setAutoCancel(true).build()
        runCatching { NotificationManagerCompat.from(context).notify(NOTIF_ID, n) }
    }
}

/** Appelé par Android juste après l'installation d'une nouvelle version de l'appli. */
class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            Journal.log("mise à jour installée (${BuildConfig.VERSION_NAME})")
            ControlRestore.afterUpdate(context)
        }
    }
}

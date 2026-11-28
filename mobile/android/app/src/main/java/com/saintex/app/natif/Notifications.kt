package com.saintex.app.natif

import android.Manifest
import android.app.AlarmManager
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.saintex.app.MainActivity
import org.json.JSONArray
import org.json.JSONObject

/** Notifications locales de Saintex : alertes d'entrée en zone et rappels d'un séjour prolongé. */
object NotificationsSaintex {
    private const val CANAL = "saintex_alertes"

    fun creerCanal(contexte: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        val canal = NotificationChannel(
            CANAL,
            if (enFrancais()) "Alertes de zones à risque" else "Risk area alerts",
            NotificationManager.IMPORTANCE_HIGH,
        )
        canal.description = if (enFrancais()) {
            "Prévient quand vous entrez dans une zone à risque infectieux."
        } else {
            "Warns you when you enter an infectious-risk area."
        }
        contexte.getSystemService(NotificationManager::class.java).createNotificationChannel(canal)
    }

    fun enFrancais(): Boolean = java.util.Locale.getDefault().language == "fr"

    /** Notifications autorisées pour l'appli (permission d'exécution depuis Android 13, réglage utilisateur avant). */
    fun autorisees(contexte: Context): Boolean = NotificationManagerCompat.from(contexte).areNotificationsEnabled()

    /** Affiche une notification ; renvoie faux si elle n'a pas pu l'être (permission refusée). */
    fun afficher(contexte: Context, identifiant: Int, titre: String, corps: String): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(contexte, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            return false
        }
        val ouverture = Intent(contexte, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val intention = PendingIntent.getActivity(
            contexte, 0, ouverture, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val notification = NotificationCompat.Builder(contexte, CANAL)
            .setSmallIcon(android.R.drawable.ic_dialog_alert)
            .setContentTitle(titre)
            .setContentText(corps)
            .setStyle(NotificationCompat.BigTextStyle().bigText(corps))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setDefaults(NotificationCompat.DEFAULT_ALL)
            .setAutoCancel(true)
            .setContentIntent(intention)
            .build()
        return try {
            NotificationManagerCompat.from(contexte).notify(identifiant, notification)
            true
        } catch (e: SecurityException) {
            false
        }
    }
}

/** Un rappel programmé : à `quandMs` (heure système), afficher `titre` / `corps`. */
data class RappelPlanifie(val code: Int, val quandMs: Long, val titre: String, val corps: String)

/**
 * Rappels d'un séjour prolongé, PROGRAMMÉS à l'avance avec `AlarmManager` (un voyageur immobile ne
 * réveille jamais l'appli, qui ne pourrait pas les afficher au fil de l'eau). Pendant des
 * notifications locales à date fixe d'iOS. Les alarmes disparaissent au redémarrage du téléphone :
 * `SaintexService` les reprogramme alors à partir de l'état conservé.
 *
 * Alarmes « inexactes » mais autorisées en mode économie d'énergie (`setAndAllowWhileIdle`) : un
 * rappel de 9 h peut arriver quelques minutes plus tard, ce qui n'a aucune importance et évite la
 * permission des alarmes exactes.
 */
object Rappels {
    private const val ACTION = "com.saintex.app.RAPPEL"
    private const val CLE_PROGRAMMES = "rappels_programmes"

    /**
     * Remplace tous les rappels en attente par `nouveaux`. Renvoie le nombre de rappels annulés
     * (pour que l'appelant sache s'il y a quelque chose à journaliser).
     */
    fun remplacer(contexte: Context, nouveaux: List<RappelPlanifie>): Int {
        val alarmes = contexte.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val prefs = contexte.getSharedPreferences("saintex_native", Context.MODE_PRIVATE)

        val anciens = lire(prefs.getString(CLE_PROGRAMMES, null))
        for (ancien in anciens) alarmes.cancel(intention(contexte, ancien))

        for (rappel in nouveaux) {
            val intention = intention(contexte, rappel)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                alarmes.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, rappel.quandMs, intention)
            } else {
                alarmes.set(AlarmManager.RTC_WAKEUP, rappel.quandMs, intention)
            }
        }
        prefs.edit().putString(CLE_PROGRAMMES, ecrire(nouveaux)).apply()
        return anciens.size
    }

    /** Rappels actuellement programmés (pour les reprogrammer après un redémarrage, ou le journal). */
    fun programmes(contexte: Context): List<RappelPlanifie> =
        lire(contexte.getSharedPreferences("saintex_native", Context.MODE_PRIVATE).getString(CLE_PROGRAMMES, null))

    private fun intention(contexte: Context, rappel: RappelPlanifie): PendingIntent {
        val intent = Intent(contexte, RappelReceiver::class.java)
            .setAction(ACTION)
            .putExtra("code", rappel.code)
            .putExtra("titre", rappel.titre)
            .putExtra("corps", rappel.corps)
        return PendingIntent.getBroadcast(
            contexte, rappel.code, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
    }

    private fun ecrire(rappels: List<RappelPlanifie>): String {
        val tableau = JSONArray()
        for (r in rappels) {
            tableau.put(
                JSONObject().put("code", r.code).put("quand", r.quandMs).put("titre", r.titre).put("corps", r.corps),
            )
        }
        return tableau.toString()
    }

    private fun lire(texte: String?): List<RappelPlanifie> {
        if (texte == null) return emptyList()
        return try {
            val tableau = JSONArray(texte)
            (0 until tableau.length()).map {
                val j = tableau.getJSONObject(it)
                RappelPlanifie(j.getInt("code"), j.getLong("quand"), j.getString("titre"), j.getString("corps"))
            }
        } catch (e: Exception) {
            emptyList()
        }
    }
}

/** Affiche un rappel programmé au moment voulu. */
class RappelReceiver : BroadcastReceiver() {
    override fun onReceive(contexte: Context, intent: Intent) {
        val titre = intent.getStringExtra("titre") ?: return
        val corps = intent.getStringExtra("corps") ?: return
        NotificationsSaintex.afficher(contexte, intent.getIntExtra("code", 0), titre, corps)
    }
}

package com.saintex.app.natif

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.work.Worker
import androidx.work.WorkerParameters
import com.google.android.gms.location.LocationResult

/**
 * Reçoit les mises à jour de position demandées à Google Play Services (PendingIntent inscrit par
 * `SaintexService.demarrerSurveillance`). Le système réveille ce récepteur même si le processus de
 * l'appli a été terminé.
 */
class LocationReceiver : BroadcastReceiver() {
    override fun onReceive(contexte: Context, intent: Intent) {
        if (!LocationResult.hasResult(intent)) return
        val position = LocationResult.extractResult(intent)?.lastLocation ?: return
        // La détection ne doit pas bloquer le thread principal : goAsync garde le récepteur en vie le temps du traitement.
        val attente = goAsync()
        SaintexService.demarrer(contexte)
        SaintexService.surPosition(contexte, position, "changement de position") { attente.finish() }
    }
}

/**
 * Redémarrage du téléphone (ou mise à jour de l'appli) : le processus démarre (SaintexApplication),
 * puis on réinscrit le suivi de la position et on reprogramme les rappels.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(contexte: Context, intent: Intent) {
        SaintexService.demarrer(contexte)
        SaintexService.demarrerSurveillance(contexte)
    }
}

/**
 * Tâche WorkManager de contact avec le serveur : soit le cycle périodique (~6 h : position fraîche,
 * évaluée tout de suite, puis contact), soit un contact ponctuel (après une alerte, ou forcé).
 */
class ContactWorker(contexte: Context, parametres: WorkerParameters) : Worker(contexte, parametres) {
    override fun doWork(): Result {
        val motif = inputData.getString("motif") ?: "tâche planifiée"
        val force = inputData.getBoolean("force", false)
        val periodique = inputData.getBoolean("avecPosition", false)

        SaintexService.demarrer(applicationContext)
        if (periodique) SaintexService.evaluerPositionFraiche(applicationContext, "réveil périodique")
        val termine = SaintexService.contacterMaintenant(applicationContext, motif, force)
        // Un échec de contact (pas de réseau, serveur injoignable) se rejoue plus tard avec un délai
        // croissant ; pour la tâche périodique, le cycle suivant suffit.
        return if (termine || periodique) Result.success() else Result.retry()
    }
}

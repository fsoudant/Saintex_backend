package com.saintex.app.natif

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * OUTIL DE TEST — présent dans le build Debug uniquement (dossier `src/debug`), absent du build
 * de production. Injecte une position fictive depuis le Mac, l'équivalent d'un fichier GPX dans
 * Xcode, sur un vrai téléphone :
 *
 *   adb shell am broadcast -n com.saintex.app/.natif.DebugPositionReceiver \
 *       --es lat 45.59858 --es lon -1.15085
 *
 * Extra facultatif `--es minutes 30` : durée pendant laquelle les vraies positions sont ignorées
 * (10 minutes par défaut), pour qu'elles n'écrasent pas la position simulée.
 * Le script `mobile/android/scripts/scenario.sh` enchaîne les trois points des scénarios 1 et 2.
 */
class DebugPositionReceiver : BroadcastReceiver() {
    override fun onReceive(contexte: Context, intent: Intent) {
        val latitude = intent.getStringExtra("lat")?.toDoubleOrNull()
        val longitude = intent.getStringExtra("lon")?.toDoubleOrNull()
        if (latitude == null || longitude == null) {
            SaintexStore.obtenir(contexte).journal("DEBUG : position simulée ignorée (extras --es lat et --es lon requis)")
            return
        }
        val minutes = intent.getStringExtra("minutes")?.toLongOrNull() ?: 10L
        val attente = goAsync()
        SaintexService.demarrer(contexte)
        SaintexService.simulerPosition(contexte, latitude, longitude, minutes) { attente.finish() }
    }
}

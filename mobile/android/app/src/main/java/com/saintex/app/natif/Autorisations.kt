package com.saintex.app.natif

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

/**
 * Permissions de Saintex (localisation, notifications) et écran d'information qui précède la
 * demande de localisation « tout le temps ».
 *
 * Android impose deux temps (depuis Android 10/11) : d'abord la localisation « pendant l'utilisation »
 * (et les notifications, depuis Android 13), puis, séparément, « tout le temps » — nécessaire pour
 * alerter quand l'appli est fermée. Google Play exige que la demande de localisation en arrière-plan
 * soit précédée d'une explication claire dans l'appli (« prominent disclosure »).
 */
object Autorisations {
    private const val CODE_DEMANDE = 4201

    // Chaque étape n'est proposée qu'une fois par lancement : un refus ne doit pas faire boucler les demandes.
    private var etapePremierPlanDemandee = false
    private var etapeArrierePlanDemandee = false

    fun accorde(contexte: Context, permission: String): Boolean =
        ContextCompat.checkSelfPermission(contexte, permission) == PackageManager.PERMISSION_GRANTED

    /** Localisation utilisable (précise ou approximative), au moins pendant l'utilisation. */
    fun localisationAccordee(contexte: Context): Boolean =
        accorde(contexte, Manifest.permission.ACCESS_FINE_LOCATION) ||
            accorde(contexte, Manifest.permission.ACCESS_COARSE_LOCATION)

    /** Position précise (Android 12 permet à l'utilisateur de n'accorder que l'approximative). */
    fun localisationPrecise(contexte: Context): Boolean = accorde(contexte, Manifest.permission.ACCESS_FINE_LOCATION)

    /** Localisation « tout le temps » (sous Android 9 et avant, la localisation accordée l'est aussi en arrière-plan). */
    fun localisationToujours(contexte: Context): Boolean =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            accorde(contexte, Manifest.permission.ACCESS_BACKGROUND_LOCATION)
        } else {
            localisationAccordee(contexte)
        }

    /** À appeler à chaque retour au premier plan (MainActivity.onResume). */
    @JvmStatic
    fun demander(activite: Activity) {
        val manquantes = ArrayList<String>()
        if (!localisationAccordee(activite)) {
            manquantes.add(Manifest.permission.ACCESS_FINE_LOCATION)
            manquantes.add(Manifest.permission.ACCESS_COARSE_LOCATION)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            !accorde(activite, Manifest.permission.POST_NOTIFICATIONS)
        ) {
            manquantes.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (manquantes.isNotEmpty()) {
            if (!etapePremierPlanDemandee) {
                etapePremierPlanDemandee = true
                ActivityCompat.requestPermissions(activite, manquantes.toTypedArray(), CODE_DEMANDE)
            }
            return
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && !localisationToujours(activite) && !etapeArrierePlanDemandee) {
            etapeArrierePlanDemandee = true
            informerPuisDemanderArrierePlan(activite)
        }
    }

    private fun informerPuisDemanderArrierePlan(activite: Activity) {
        val fr = NotificationsSaintex.enFrancais()
        AlertDialog.Builder(activite)
            .setTitle(if (fr) "Alerter même appli fermée" else "Alert even when the app is closed")
            .setMessage(
                if (fr) {
                    "Pour vous prévenir quand vous entrez dans une zone à risque infectieux, Saintex doit " +
                        "connaître votre position même quand l'application est fermée.\n\n" +
                        "Votre position est analysée uniquement sur votre téléphone : elle n'est jamais " +
                        "envoyée au serveur ni conservée.\n\n" +
                        "À l'étape suivante, choisissez « Autoriser tout le temps »."
                } else {
                    "To warn you when you enter an infectious-risk area, Saintex needs your location even " +
                        "when the app is closed.\n\n" +
                        "Your location is analysed on your phone only: it is never sent to the server or stored.\n\n" +
                        "On the next step, choose \"Allow all the time\"."
                },
            )
            .setPositiveButton(if (fr) "Continuer" else "Continue") { _, _ ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    ActivityCompat.requestPermissions(
                        activite, arrayOf(Manifest.permission.ACCESS_BACKGROUND_LOCATION), CODE_DEMANDE,
                    )
                }
            }
            .setNegativeButton(if (fr) "Plus tard" else "Later", null)
            .show()
    }
}

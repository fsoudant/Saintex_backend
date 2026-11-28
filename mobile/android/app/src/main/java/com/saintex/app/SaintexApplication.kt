package com.saintex.app

import android.app.Application
import com.saintex.app.natif.SaintexService

/**
 * Démarre le module natif à chaque démarrage du processus, y compris quand l'appli est relancée en
 * arrière-plan par un récepteur (position, redémarrage du téléphone) sans que l'écran soit ouvert.
 * Pendant de `AppDelegate.application(_:didFinishLaunchingWithOptions:)` côté iOS.
 */
class SaintexApplication : Application() {
    override fun onCreate() {
        super.onCreate()
        SaintexService.demarrer(this)
    }
}

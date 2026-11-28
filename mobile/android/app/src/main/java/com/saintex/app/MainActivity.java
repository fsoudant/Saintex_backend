package com.saintex.app;

import com.getcapacitor.BridgeActivity;
import com.saintex.app.natif.Autorisations;
import com.saintex.app.natif.SaintexService;

public class MainActivity extends BridgeActivity {
    @Override
    public void onResume() {
        super.onResume();
        // Permissions (localisation, notifications) puis module natif : suivi de la position,
        // position fraîche pour l'accueil. Voir natif/Autorisations.kt et natif/SaintexService.kt.
        Autorisations.demander(this);
        SaintexService.surOuvertureAppli(this);
    }
}

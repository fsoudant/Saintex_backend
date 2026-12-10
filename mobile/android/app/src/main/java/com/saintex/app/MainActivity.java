package com.saintex.app;

import android.os.Bundle;

import com.getcapacitor.BridgeActivity;
import com.saintex.app.natif.Autorisations;
import com.saintex.app.natif.SaintexService;

public class MainActivity extends BridgeActivity {
    @Override
    public void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        limiterAgrandissementDuTexte();
    }

    /**
     * Par défaut, le WebView d'Android applique la taille de police choisie dans les réglages du
     * téléphone, alors que celui d'iOS l'ignore : le même écran paraît plus grand sur Android et oblige
     * à défiler davantage. On suit le réglage de l'utilisateur (accessibilité), mais plafonné à 110 %.
     */
    private void limiterAgrandissementDuTexte() {
        if (getBridge() == null || getBridge().getWebView() == null) return;
        float echelle = getResources().getConfiguration().fontScale;
        getBridge().getWebView().getSettings().setTextZoom(Math.round(100 * Math.min(echelle, 1.1f)));
    }

    @Override
    public void onResume() {
        super.onResume();
        // Permissions (localisation, notifications) puis module natif : suivi de la position,
        // position fraîche pour l'accueil. Voir natif/Autorisations.kt et natif/SaintexService.kt.
        Autorisations.demander(this);
        SaintexService.surOuvertureAppli(this);
    }
}

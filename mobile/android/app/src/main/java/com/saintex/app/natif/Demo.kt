package com.saintex.app.natif

import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant

/**
 * Mode démonstration (comptes marqués « demo » dans l'admin, cf. clients.models.Utilisateur.demo) :
 * l'appli liste les zones à risque du cache et « téléporte » la position dans celle qu'on choisit, pour
 * présenter le déroulement complet (alerte, zone, conduite à tenir, fiches conseil, croquis) sans
 * voyager. Les alertes simulées ne sont ni enregistrées ni doublées par SMS côté serveur.
 *
 * Dialogue avec la coque web (src/screens/demo.ts), par le fichier de préférences de Capacitor :
 * - le module natif écrit le catalogue des zones dans `saintex_demo` ;
 * - la coque écrit une commande dans `saintex_demo_commande` : {"action": "simuler", "zone_id": 12},
 *   {"action": "rejouer"} ou {"action": "reel"}, avec un « nonce » qui change à chaque fois pour que
 *   le module voie le changement.
 */
object Demo {
    const val CLE_CATALOGUE = "saintex_demo"
    const val CLE_COMMANDE = "saintex_demo_commande"

    /** Une zone proposée en démonstration, avec un point qui est DANS la zone. */
    class ZoneDemo(val id: Int, val nom: String, val risques: List<String>, val lon: Double, val lat: Double)

    /**
     * Zones du cache où l'on peut « se rendre » aujourd'hui : celles dont au moins une endémie est active
     * (dates de validité, saison) à un point intérieur de leur contour. Triées par nom. Une zone dont le
     * contour n'a pas de point intérieur, ou hors saison à `maintenant`, est omise.
     */
    fun catalogue(cache: CacheMondial, detecteur: Detecteur, maintenant: Instant, francais: Boolean): List<ZoneDemo> {
        val parId = cache.endemies.associateBy { it.id }
        val zones = ArrayList<ZoneDemo>()
        for ((zoneId, endemies) in cache.endemies.groupBy { it.zoneId }) {
            val ordonnees = endemies.sortedBy { it.id }
            // Plusieurs géométries pour une même zone si certaines endémies en excluent une partie : on
            // prend la première dont un point intérieur active bien une endémie de CETTE zone.
            for (endemie in ordonnees.distinctBy { it.geometrie }) {
                val point = detecteur.pointInterieur(endemie.geometrie) ?: continue
                val actives = detecteur.endemiesActives(point[0], point[1], maintenant)
                if (actives.none { parId[it]?.zoneId == zoneId }) continue
                val libelles = actives
                    .mapNotNull { parId[it]?.risque }
                    .distinct()
                    .mapNotNull { cache.risques[it] }
                    .map { if (francais) it.libelleFr else it.libelleEn }
                    .sorted()
                zones.add(ZoneDemo(zoneId, ordonnees[0].zoneNom, libelles, point[0], point[1]))
                break
            }
        }
        return zones.sortedBy { it.nom.lowercase() }
    }

    /** Catalogue pour la coque web. `simulee` : la zone où la position est actuellement simulée, ou null. */
    fun versJson(zones: List<ZoneDemo>, simulee: Pair<Int, String>?, maintenant: Instant): JSONObject {
        val tableau = JSONArray()
        for (zone in zones) {
            tableau.put(
                JSONObject()
                    .put("id", zone.id)
                    .put("nom", zone.nom)
                    .put("risques", JSONArray(zone.risques)),
            )
        }
        return JSONObject()
            .put("actif", true)
            .put("mis_a_jour_le", DatesISO.texte(maintenant))
            .put(
                "simulation",
                if (simulee == null) JSONObject.NULL else JSONObject().put("zone_id", simulee.first).put("nom", simulee.second),
            )
            .put("zones", tableau)
    }

    /** Pour un compte qui n'est pas (ou plus) de démonstration : la coque masque alors tout l'écran. */
    fun inactifJson(): JSONObject = JSONObject().put("actif", false)
}

package com.saintex.app.natif

import org.json.JSONArray
import org.json.JSONObject

// Contact du téléphone avec le serveur (POST /api/cache/, clients.views.CacheView) et synthèse écrite
// pour l'accueil de la coque Capacitor. Pendant de la fin de CacheModels.swift.

data class ContratInfo(val debut: String?, val expiration: String?)

/** Rapport d'une alerte affichée par le téléphone (aucune coordonnée). `id` : UUID, pour un renvoi idempotent. */
data class RapportAlerte(
    val id: String,
    val endemie: Int,
    val type: String, // "entree" | "rappel"
    val afficheeLe: String, // ISO 8601
    val cacheVersion: String?,
) {
    fun versJson(): JSONObject {
        val json = JSONObject()
            .put("id", id)
            .put("endemie", endemie)
            .put("type", type)
            .put("affichee_le", afficheeLe)
        // Le serveur refuse un `null` (CharField sans allow_null) : un champ absent s'omet, il ne s'envoie pas.
        if (cacheVersion != null) json.put("cache_version", cacheVersion)
        return json
    }

    companion object {
        fun depuisJson(json: JSONObject) = RapportAlerte(
            id = json.getString("id"),
            endemie = json.getInt("endemie"),
            type = json.getString("type"),
            afficheeLe = json.getString("affichee_le"),
            cacheVersion = json.chaineOuNull("cache_version"),
        )
    }
}

/** Le champ `cache` de la réponse : soit le cache complet, soit `{"version": ..., "inchange": true}`. */
sealed class CacheReponse {
    data class Inchange(val version: String) : CacheReponse()

    /** `brut` : le JSON tel que reçu, conservé sur disque pour ne pas avoir à le réécrire. */
    class Complet(val cache: CacheMondial, val brut: String) : CacheReponse()
}

class ContactResponse(
    val contrat: ContratInfo,
    val cache: CacheReponse,
    val rapportsRecus: List<String>,
    /** Délai de rappel choisi par le voyageur (once, daily, every_2_days, weekly), si le serveur l'envoie. */
    val reminderDelay: String?,
    /** Compte de démonstration : l'appli propose de simuler sa position (cf. Demo.kt). */
    val demo: Boolean,
    /** Vrai si le serveur n'a pas envoyé la clé `demo` (serveur plus ancien) : sert au journal de diagnostic. */
    val demoAbsent: Boolean = false,
) {
    companion object {
        fun depuisTexte(texte: String): ContactResponse {
            val json = JSONObject(texte)
            val contrat = json.getJSONObject("contrat")
            val cacheJson = json.getJSONObject("cache")
            val cache = if (cacheJson.has("inchange")) {
                CacheReponse.Inchange(cacheJson.getString("version"))
            } else {
                CacheReponse.Complet(CacheMondial.depuisJson(cacheJson), cacheJson.toString())
            }
            val recus = json.getJSONArray("rapports_recus").let { tableau ->
                (0 until tableau.length()).map { tableau.getString(it) }
            }
            return ContactResponse(
                contrat = ContratInfo(contrat.chaineOuNull("debut"), contrat.chaineOuNull("expiration")),
                cache = cache,
                rapportsRecus = recus,
                reminderDelay = json.optJSONObject("preferences")?.chaineOuNull("reminder_delay"),
                demo = json.optBoolean("demo", false),
                demoAbsent = !json.has("demo"),
            )
        }
    }
}

/** Corps de la requête de contact : version du cache détenue, état de santé de l'appli, rapports en attente. */
fun corpsDeContact(
    cacheVersion: String?,
    localisationToujours: Boolean,
    notificationsAutorisees: Boolean,
    rapports: List<RapportAlerte>,
): String {
    val json = JSONObject()
        .put(
            "sante",
            JSONObject()
                .put("localisation_toujours", localisationToujours)
                .put("notifications_autorisees", notificationsAutorisees),
        )
        .put("rapports", JSONArray().also { tableau -> rapports.forEach { tableau.put(it.versJson()) } })
    // Sans cache détenu, le champ est OMIS : le serveur refuse `"cache_version": null` (HTTP 400).
    if (cacheVersion != null) json.put("cache_version", cacheVersion)
    return json.toString()
}

/**
 * Synthèse « risques à la position actuelle » lue par l'accueil de la coque Capacitor (clé
 * `saintex_zones_actuelles`, cf. mobile/src/screens/zones.ts). Aucune coordonnée : seulement les
 * risques, les noms et contours des zones, les recommandations et les fiches conseil visées.
 */
object Synthese {
    fun construire(
        actives: Set<Int>,
        cache: CacheMondial,
        maintenant: java.time.Instant,
        contratActif: Boolean,
    ): JSONObject {
        val risquesJson = JSONArray()
        val conseilsJson = JSONObject()

        if (contratActif) {
            val concernees = cache.endemies.filter { it.id in actives }
            val parRisque = concernees.groupBy { it.risque }
            for (code in parRisque.keys.sorted()) {
                val risque = cache.risques[code] ?: continue
                val endemies = parRisque.getValue(code).sortedBy { it.id }

                val phrasesFr = ArrayList<String>()
                val phrasesEn = ArrayList<String>()
                for (endemie in endemies) {
                    val modulation = endemie.modulation?.let { cache.modulations[it] } ?: continue
                    val fr = modulation.fr.trim()
                    val en = modulation.en.trim()
                    if (fr.isNotEmpty() && fr !in phrasesFr) phrasesFr.add(fr)
                    if (en.isNotEmpty() && en !in phrasesEn) phrasesEn.add(en)
                }

                // Une zone par identifiant (plusieurs endémies d'un même risque peuvent la partager),
                // avec le contour de la première endémie : c'est celui que l'accueil dessine.
                val zonesVues = HashSet<Int>()
                val zones = ArrayList<Pair<String, CacheGeometrie>>()
                for (endemie in endemies) {
                    val geometrie = cache.geometries[endemie.geometrie] ?: continue
                    if (zonesVues.add(endemie.zoneId)) zones.add(endemie.zoneNom to geometrie)
                }
                zones.sortBy { it.first }

                val entree = JSONObject()
                    .put("code", code)
                    .put(
                        "zones",
                        JSONArray().also { tableau ->
                            zones.forEach { (nom, geometrie) ->
                                tableau.put(JSONObject().put("nom", nom).put("geometrie", geometrie.versJson()))
                            }
                        },
                    )
                if (phrasesFr.isNotEmpty()) entree.put("modulation_fr", phrasesFr.joinToString(" "))
                if (phrasesEn.isNotEmpty()) entree.put("modulation_en", phrasesEn.joinToString(" "))
                entree.put("risque", risque.versJson())
                risquesJson.put(entree)

                // Fiches conseil visées par les recommandations affichées : elles voyagent avec la
                // synthèse, pour que l'accueil les ouvre hors connexion.
                cache.conseils?.let { toutes ->
                    for (texte in listOf(risque.recommandationFr, risque.recommandationEn)) {
                        for (codeConseil in CodesConseils.extraire(texte)) {
                            toutes[codeConseil]?.let { conseilsJson.put(codeConseil, it.versJson()) }
                        }
                    }
                }
            }
        }

        return JSONObject()
            .put("mis_a_jour_le", DatesISO.texte(maintenant))
            .put("contrat_actif", contratActif)
            .put("risques", risquesJson)
            .put("conseils", conseilsJson)
    }
}

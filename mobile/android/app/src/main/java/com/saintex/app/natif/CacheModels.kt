package com.saintex.app.natif

import org.json.JSONArray
import org.json.JSONObject

// Modèles du cache hors ligne transmis par le serveur (POST /api/cache/). Format 2 : cf.
// docstring de risks/cache.py côté backend, tests_partages/detection_cache.json (même format,
// jeu de test partagé) et la version Swift (CacheModels.swift) dont celle-ci est le pendant.
//
// Lecture avec org.json (fourni par Android) plutôt qu'avec une bibliothèque de sérialisation :
// le format est petit et stable, et cela évite un plugin Gradle de plus. Les noms de champs sont
// ceux du JSON (snake_case).

internal fun JSONObject.chaineOuNull(cle: String): String? = if (isNull(cle)) null else getString(cle)

data class CacheSaison(val debut: Int, val fin: Int)

data class CacheModulation(val fr: String, val en: String, val saison: CacheSaison?)

data class CacheRisque(
    val libelleFr: String,
    val libelleEn: String,
    val couleur: String?,
    val alerteFr: String,
    val alerteEn: String,
    val descriptionFr: String,
    val descriptionEn: String,
    val recommandationFr: String,
    val recommandationEn: String,
) {
    /** Même forme que le cache : c'est ce que l'accueil de la coque Capacitor lit dans la synthèse. */
    fun versJson(): JSONObject = JSONObject()
        .put("libelle_fr", libelleFr)
        .put("libelle_en", libelleEn)
        .put("couleur", couleur ?: JSONObject.NULL)
        .put("alerte_fr", alerteFr)
        .put("alerte_en", alerteEn)
        .put("description_fr", descriptionFr)
        .put("description_en", descriptionEn)
        .put("recommandation_fr", recommandationFr)
        .put("recommandation_en", recommandationEn)

    companion object {
        fun depuisJson(json: JSONObject) = CacheRisque(
            libelleFr = json.getString("libelle_fr"),
            libelleEn = json.getString("libelle_en"),
            couleur = json.chaineOuNull("couleur"),
            alerteFr = json.getString("alerte_fr"),
            alerteEn = json.getString("alerte_en"),
            descriptionFr = json.getString("description_fr"),
            descriptionEn = json.getString("description_en"),
            recommandationFr = json.getString("recommandation_fr"),
            recommandationEn = json.getString("recommandation_en"),
        )
    }
}

/**
 * MultiPolygon GeoJSON : polygones → anneaux (le premier est l'extérieur, les suivants des trous)
 * → points [longitude, latitude]. Les coordonnées restent un JSONArray brut : le détecteur les
 * prépare une fois, et la synthèse de l'accueil les recopie telles quelles.
 */
class CacheGeometrie(val type: String, val coordinates: JSONArray) {
    fun versJson(): JSONObject = JSONObject().put("type", type).put("coordinates", coordinates)

    companion object {
        fun depuisJson(json: JSONObject) = CacheGeometrie(json.getString("type"), json.getJSONArray("coordinates"))
    }
}

data class CacheEndemie(
    val id: Int,
    val zoneId: Int,
    val zoneNom: String,
    val risque: String,
    val modulation: String?,
    val geometrie: String,
    val valideDu: String?,
    val valideAu: String?,
) {
    companion object {
        fun depuisJson(json: JSONObject) = CacheEndemie(
            id = json.getInt("id"),
            zoneId = json.getInt("zone_id"),
            zoneNom = json.getString("zone_nom"),
            risque = json.getString("risque"),
            modulation = json.chaineOuNull("modulation"),
            geometrie = json.getString("geometrie"),
            valideDu = json.chaineOuNull("valide_du"),
            valideAu = json.chaineOuNull("valide_au"),
        )
    }
}

data class CacheConseil(
    val titreFr: String,
    val titreEn: String,
    val contenuFr: String,
    val contenuEn: String,
    val modifieLe: String?,
) {
    fun versJson(): JSONObject = JSONObject()
        .put("titre_fr", titreFr)
        .put("titre_en", titreEn)
        .put("contenu_fr", contenuFr)
        .put("contenu_en", contenuEn)
        .put("modifie_le", modifieLe ?: JSONObject.NULL)

    companion object {
        fun depuisJson(json: JSONObject) = CacheConseil(
            titreFr = json.getString("titre_fr"),
            titreEn = json.getString("titre_en"),
            contenuFr = json.getString("contenu_fr"),
            contenuEn = json.getString("contenu_en"),
            modifieLe = json.chaineOuNull("modifie_le"),
        )
    }
}

/** Liens `conseil:<code>` d'un texte de recommandation (HTML assaini par le serveur). */
object CodesConseils {
    private val motif = Regex("href=\"conseil:([^\"]*)\"")

    /** Codes des fiches conseil visées, sans doublon, dans l'ordre d'apparition. */
    fun extraire(html: String): List<String> = motif.findAll(html).map { it.groupValues[1] }.distinct().toList()
}

class CacheMondial(
    val version: String,
    val genereLe: String,
    val format: Int,
    val rayonKm: Double?,
    val risques: Map<String, CacheRisque>,
    val modulations: Map<String, CacheModulation>,
    /** Fiches conseil visées par les recommandations (absent d'un ancien cache : null). */
    val conseils: Map<String, CacheConseil>?,
    val geometries: Map<String, CacheGeometrie>,
    val endemies: List<CacheEndemie>,
) {
    companion object {
        fun depuisTexte(texte: String): CacheMondial = depuisJson(JSONObject(texte))

        fun depuisJson(json: JSONObject): CacheMondial {
            val modulations = json.getJSONObject("modulations").carte { cle, valeur ->
                val saison = valeur.optJSONObject("saison")?.let { CacheSaison(it.getInt("debut"), it.getInt("fin")) }
                CacheModulation(valeur.getString("fr"), valeur.getString("en"), saison)
            }
            val endemies = json.getJSONArray("endemies").let { tableau ->
                (0 until tableau.length()).map { CacheEndemie.depuisJson(tableau.getJSONObject(it)) }
            }
            return CacheMondial(
                version = json.getString("version"),
                genereLe = json.getString("genere_le"),
                format = json.getInt("format"),
                rayonKm = if (json.isNull("rayon_km")) null else json.getDouble("rayon_km"),
                risques = json.getJSONObject("risques").carte { _, v -> CacheRisque.depuisJson(v) },
                modulations = modulations,
                conseils = json.optJSONObject("conseils")?.carte { _, v -> CacheConseil.depuisJson(v) },
                geometries = json.getJSONObject("geometries").carte { _, v -> CacheGeometrie.depuisJson(v) },
                endemies = endemies,
            )
        }

        private fun <T> JSONObject.carte(convertir: (String, JSONObject) -> T): Map<String, T> {
            val resultat = LinkedHashMap<String, T>()
            val cles = keys()
            while (cles.hasNext()) {
                val cle = cles.next()
                resultat[cle] = convertir(cle, getJSONObject(cle))
            }
            return resultat
        }
    }
}

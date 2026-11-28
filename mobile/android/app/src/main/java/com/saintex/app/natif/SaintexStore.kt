package com.saintex.app.natif

import android.content.Context
import android.util.Log
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Persistance locale du module natif : cache des zones, dates du contrat, séjours en cours, file
 * d'attente des rapports d'alerte, journal d'essai. Pendant de SaintexStore.swift.
 *
 * Aucune position n'est jamais écrite ici (spec §7 : minimisation maximale).
 *
 * Plusieurs threads y accèdent (récepteurs de position, tâches de contact) : les accès sont
 * sérialisés par le verrou de `SaintexService`, sauf le journal, qui a le sien.
 */
class SaintexStore private constructor(contexte: Context) {
    companion object {
        @Volatile
        private var instance: SaintexStore? = null

        fun obtenir(contexte: Context): SaintexStore =
            instance ?: synchronized(this) {
                instance ?: SaintexStore(contexte.applicationContext).also { instance = it }
            }

        // @capacitor/preferences écrit dans le fichier de préférences « CapacitorStorage », avec des
        // clés SANS préfixe (côté iOS : UserDefaults avec le préfixe « CapacitorStorage. »).
        const val GROUPE_CAPACITOR = "CapacitorStorage"
        const val CLE_JETON = "saintex_api_token"
        // Synthèse des risques à la position actuelle, lue par l'accueil de la coque Capacitor.
        private const val CLE_ZONES_AFFICHEES = "saintex_zones_actuelles"

        private const val CLE_DERNIER_CONTACT = "dernier_contact_ms"
        private const val CLE_CONTRAT_DEBUT = "contrat_debut"
        private const val CLE_CONTRAT_EXPIRATION = "contrat_expiration"
        private const val CLE_ETATS_ZONES = "etats_zones"
        private const val CLE_DELAI_RAPPEL = "delai_rappel"
        private const val CLE_RAPPORTS = "rapports_en_attente"
        private const val CLE_DEMO = "demo"
        private const val CLE_DEMO_SIMULATION = "demo_simulation"

        private const val TAILLE_MAX_JOURNAL = 256_000L
        private const val TAILLE_GARDEE_JOURNAL = 128_000
    }

    private val prefs = contexte.getSharedPreferences("saintex_native", Context.MODE_PRIVATE)
    private val prefsCapacitor = contexte.getSharedPreferences(GROUPE_CAPACITOR, Context.MODE_PRIVATE)
    private val fichierCache = File(contexte.filesDir, "cache.json")

    // Journal d'essai (PROTOTYPE) : dossier de l'appli sur le stockage partagé, lisible par
    // `adb pull /sdcard/Android/data/com.saintex.app/files/saintex-journal.txt` ou par le Device
    // Explorer d'Android Studio ; repli sur le stockage privé s'il n'est pas disponible.
    private val fichierJournal = File(contexte.getExternalFilesDir(null) ?: contexte.filesDir, "saintex-journal.txt")
    private val formatJournal = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    @Volatile
    private var cacheMemoire: CacheMondial? = null

    @Volatile
    private var cacheCharge = false

    // MARK: - Jeton, contrat, contact

    val apiToken: String?
        get() = prefsCapacitor.getString(CLE_JETON, null)?.takeIf { it.isNotEmpty() }

    /** Date (en millisecondes) du dernier contact réussi avec le serveur. */
    var dernierContactMs: Long?
        get() = if (prefs.contains(CLE_DERNIER_CONTACT)) prefs.getLong(CLE_DERNIER_CONTACT, 0L) else null
        set(valeur) {
            prefs.edit().apply {
                if (valeur == null) remove(CLE_DERNIER_CONTACT) else putLong(CLE_DERNIER_CONTACT, valeur)
            }.apply()
        }

    var contrat: ContratInfo?
        get() {
            val debut = prefs.getString(CLE_CONTRAT_DEBUT, null)
            val expiration = prefs.getString(CLE_CONTRAT_EXPIRATION, null)
            return if (debut == null && expiration == null) null else ContratInfo(debut, expiration)
        }
        set(valeur) {
            prefs.edit()
                .putString(CLE_CONTRAT_DEBUT, valeur?.debut)
                .putString(CLE_CONTRAT_EXPIRATION, valeur?.expiration)
                .apply()
        }

    // MARK: - Cache

    /** Cache conservé sur disque, chargé une fois par processus. */
    val cache: CacheMondial?
        get() {
            if (!cacheCharge) {
                synchronized(this) {
                    if (!cacheCharge) {
                        cacheMemoire = try {
                            if (fichierCache.exists()) CacheMondial.depuisTexte(fichierCache.readText(Charsets.UTF_8)) else null
                        } catch (e: Exception) {
                            journal("Cache illisible, il sera retéléchargé : ${e.message}")
                            null
                        }
                        cacheCharge = true
                    }
                }
            }
            return cacheMemoire
        }

    fun enregistrerCache(nouveau: CacheMondial, brut: String) {
        cacheMemoire = nouveau
        cacheCharge = true
        try {
            // Écriture atomique : fichier temporaire puis renommage.
            val temporaire = File(fichierCache.parentFile, "cache.json.tmp")
            temporaire.writeText(brut, Charsets.UTF_8)
            if (!temporaire.renameTo(fichierCache)) {
                fichierCache.writeText(brut, Charsets.UTF_8)
                temporaire.delete()
            }
        } catch (e: Exception) {
            journal("Écriture du cache impossible : ${e.message}")
        }
    }

    // MARK: - Séjours en zone à risque

    /**
     * Séjours en cours par endémie (cf. Sejours.kt) : permet de ne signaler que les NOUVELLES
     * entrées, de rappeler un séjour prolongé et d'ignorer les oscillations de position autour
     * d'un bord de zone.
     */
    var etatsZones: Map<Int, EtatZone>
        get() {
            val texte = prefs.getString(CLE_ETATS_ZONES, null) ?: return emptyMap()
            return try {
                val json = JSONObject(texte)
                val resultat = HashMap<Int, EtatZone>()
                val cles = json.keys()
                while (cles.hasNext()) {
                    val cle = cles.next()
                    val etat = json.getJSONObject(cle)
                    val entree = DatesISO.date(etat.getString("entree")) ?: continue
                    val sortie = etat.chaineOuNull("sortie")?.let(DatesISO::date)
                    resultat[cle.toInt()] = EtatZone(entree, sortie)
                }
                resultat
            } catch (e: Exception) {
                emptyMap()
            }
        }
        set(valeur) {
            val json = JSONObject()
            for ((id, etat) in valeur) {
                json.put(
                    id.toString(),
                    JSONObject()
                        .put("entree", DatesISO.texte(etat.entreeLe))
                        .put("sortie", etat.sortieVueLe?.let { DatesISO.texte(it) } ?: JSONObject.NULL),
                )
            }
            prefs.edit().putString(CLE_ETATS_ZONES, json.toString()).apply()
        }

    /** Délai de rappel choisi par le voyageur, mis à jour à chaque contact avec le serveur. */
    var delaiRappel: DelaiRappel
        get() = DelaiRappel.depuis(prefs.getString(CLE_DELAI_RAPPEL, null))
        set(valeur) {
            prefs.edit().putString(CLE_DELAI_RAPPEL, valeur.valeur).apply()
        }

    // MARK: - Synthèse pour l'écran d'accueil

    /** Écrit les risques de la position actuelle (JSON) pour l'accueil. Aucune coordonnée. */
    fun publierZonesAffichees(synthese: JSONObject) {
        prefsCapacitor.edit().putString(CLE_ZONES_AFFICHEES, synthese.toString()).apply()
    }

    // MARK: - Mode démonstration (cf. Demo.kt)

    /** Compte de démonstration, selon le dernier contact avec le serveur. */
    var demo: Boolean
        get() = prefs.getBoolean(CLE_DEMO, false)
        set(valeur) {
            prefs.edit().putBoolean(CLE_DEMO, valeur).apply()
        }

    /**
     * Zone dans laquelle la position est actuellement SIMULÉE (identifiant, nom, point fictif), ou null.
     * Ce sont des coordonnées fictives choisies par la démonstration, jamais la position du voyageur.
     */
    class SimulationDemo(val zoneId: Int, val nom: String, val lon: Double, val lat: Double)

    var demoSimulation: SimulationDemo?
        get() {
            val texte = prefs.getString(CLE_DEMO_SIMULATION, null) ?: return null
            return try {
                val j = JSONObject(texte)
                SimulationDemo(j.getInt("zone_id"), j.getString("nom"), j.getDouble("lon"), j.getDouble("lat"))
            } catch (e: Exception) {
                null
            }
        }
        set(valeur) {
            val editeur = prefs.edit()
            if (valeur == null) {
                editeur.remove(CLE_DEMO_SIMULATION)
            } else {
                editeur.putString(
                    CLE_DEMO_SIMULATION,
                    JSONObject().put("zone_id", valeur.zoneId).put("nom", valeur.nom)
                        .put("lon", valeur.lon).put("lat", valeur.lat).toString(),
                )
            }
            editeur.apply()
        }

    /** Écrit le catalogue des zones de démonstration pour la coque web (clé lue par src/screens/demo.ts). */
    fun publierDemo(catalogue: JSONObject) {
        prefsCapacitor.edit().putString(Demo.CLE_CATALOGUE, catalogue.toString()).apply()
    }

    /** Dernière commande de démonstration écrite par la coque web, ou null. */
    fun commandeDemo(): String? = prefsCapacitor.getString(Demo.CLE_COMMANDE, null)

    // MARK: - Rapports d'alerte en attente de remontée

    /**
     * Nouveau compte sur ce téléphone (nouvelle inscription, ou reprise du compte d'un autre
     * téléphone) : le contrat, les séjours et les rapports en attente appartenaient à l'ancien jeton et
     * ne doivent surtout pas être rapportés au nouveau. Le cache, lui, est le même pour tous.
     */
    fun reinitialiserCompte() {
        prefs.edit()
            .remove(CLE_DERNIER_CONTACT)
            .remove(CLE_CONTRAT_DEBUT)
            .remove(CLE_CONTRAT_EXPIRATION)
            .remove(CLE_ETATS_ZONES)
            .remove(CLE_RAPPORTS)
            .remove(CLE_DEMO)
            .remove(CLE_DEMO_SIMULATION)
            .apply()
    }

    var rapportsEnAttente: List<RapportAlerte>
        get() {
            val texte = prefs.getString(CLE_RAPPORTS, null) ?: return emptyList()
            return try {
                val tableau = JSONArray(texte)
                (0 until tableau.length()).map { RapportAlerte.depuisJson(tableau.getJSONObject(it)) }
            } catch (e: Exception) {
                emptyList()
            }
        }
        set(valeur) {
            val tableau = JSONArray()
            valeur.forEach { tableau.put(it.versJson()) }
            prefs.edit().putString(CLE_RAPPORTS, tableau.toString()).apply()
        }

    fun ajouterRapport(rapport: RapportAlerte) {
        rapportsEnAttente = rapportsEnAttente + rapport
    }

    fun retirerRapports(ids: List<String>) {
        if (ids.isEmpty()) return
        val acquittes = ids.map { it.lowercase() }.toSet()
        rapportsEnAttente = rapportsEnAttente.filter { it.id.lowercase() !in acquittes }
    }

    // MARK: - Journal d'essai (PROTOTYPE)

    /** Ajoute une ligne au journal (et à Logcat, étiquette « Saintex »). Ne JAMAIS y mettre de coordonnées. */
    fun journal(message: String) {
        Log.i("Saintex", message)
        synchronized(fichierJournal) {
            try {
                val ligne = "${formatJournal.format(Date())}  $message\n"
                fichierJournal.appendText(ligne, Charsets.UTF_8)
                if (fichierJournal.length() > TAILLE_MAX_JOURNAL) {
                    val octets = fichierJournal.readBytes()
                    fichierJournal.writeBytes(octets.copyOfRange(octets.size - TAILLE_GARDEE_JOURNAL, octets.size))
                }
            } catch (e: Exception) {
                Log.w("Saintex", "Journal illisible : ${e.message}")
            }
        }
    }
}

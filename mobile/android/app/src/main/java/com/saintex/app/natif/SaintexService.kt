package com.saintex.app.natif

import android.app.Activity
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.location.Location
import android.os.Build
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequest
import androidx.work.PeriodicWorkRequest
import androidx.work.WorkManager
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.Tasks
import com.saintex.app.BuildConfig
import java.io.File
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Cœur natif de Saintex sur Android : tâche de fond qui détecte l'entrée en zone à risque à partir
 * du cache fourni par le serveur et affiche une notification LOCALE, puis rapporte l'alerte au
 * serveur (spec §4, §5, §8). Pendant de SaintexService.swift.
 *
 * Mécanismes de réveil :
 * - mises à jour de position livrées à `LocationReceiver` par un PendingIntent (Google Play
 *   Services) : elles survivent à la mort du processus, et sont réinscrites au démarrage du
 *   téléphone (`BootReceiver`) ; consommation modérée, déplacement minimal d'environ 500 m ;
 * - tâche périodique WorkManager (`ContactWorker`, ~6 h) : position fraîche, contact avec le serveur ;
 * - contact immédiat (WorkManager, dès que le réseau est là) après une alerte, pour remonter le rapport.
 *
 * Concurrence : toute lecture/écriture de l'état (cache, séjours, rapports) se fait sous `verrou` ;
 * les récepteurs de position travaillent sur `executeur` pour ne rien bloquer sur le thread principal.
 */
object SaintexService {
    /** Cycle de contact visé (spec §4) et marge : un réveil un peu en avance ne doit pas faire sauter un contact. */
    private const val INTERVALLE_CONTACT_MS = 6L * 3_600_000
    private const val MARGE_CONTACT_MS = 15L * 60_000

    /** Ouverture de l'appli : contact (forcé) si le dernier date de plus que cela. */
    private const val OUVERTURE_CONTACT_MS = 5L * 60_000

    /**
     * Au-delà, une position n'est plus considérée comme « où je suis » : une vieille position
     * donnerait une fausse alerte pour un lieu quitté depuis.
     */
    private const val AGE_MAX_POSITION_MS = 30L * 60_000

    private const val MAX_RAPPELS_PAR_RISQUE = 20
    private const val MAX_RAPPELS_EN_ATTENTE = 60

    private const val ACTION_POSITION = "com.saintex.app.POSITION"
    private const val NOM_CONTACT = "saintex.contact"
    private const val NOM_CONTACT_PERIODIQUE = "saintex.contact.periodique"

    private val verrou = Any()
    private val executeur: ExecutorService = Executors.newSingleThreadExecutor()

    private var demarre = false
    private var detecteur: Detecteur? = null

    /** Dernière position vue, EN MÉMOIRE seulement (jamais écrite sur disque, cf. spec §7). */
    @Volatile
    private var dernierePosition: Location? = null

    @Volatile
    private var derniereDemandeDePositionMs = 0L

    private var debutDebugFait = false
    private var dernierePositionVue: Triple<Double, Double, Long>? = null

    /**
     * Tant que cette date n'est pas passée, seules les positions SIMULÉES sont prises en compte ; les vraies
     * sont ignorées, sinon elles écraseraient la position simulée quelques secondes plus tard. Deux
     * usages : le mode démonstration (jusqu'au retour à la position réelle) et, en build Debug, le test
     * par adb (`simulerPosition`).
     */
    @Volatile
    private var simulationJusquaMs = 0L
    private const val ORIGINE_SIMULEE = "position simulée"

    /** Catalogue des zones de démonstration, recalculé quand le cache, la langue ou le jour change. */
    private var catalogueCourant: Pair<String, List<Demo.ZoneDemo>>? = null

    /** Dernier jeton API vu : sert à détecter une inscription (ou un changement de compte) pendant que l'appli tourne. */
    private var dernierJetonConnu: String? = null

    // SharedPreferences ne garde qu'une référence FAIBLE sur ses écouteurs : sans cette référence forte, le
    // ramasse-miettes le supprimerait et l'inscription ne serait plus détectée.
    private var ecouteurJeton: SharedPreferences.OnSharedPreferenceChangeListener? = null

    private fun store(contexte: Context) = SaintexStore.obtenir(contexte)

    private fun fr() = NotificationsSaintex.enFrancais()

    // MARK: - Démarrage

    /**
     * À appeler à chaque démarrage du processus (SaintexApplication.onCreate), y compris lorsque
     * l'appli est relancée en arrière-plan par un récepteur : tout est idempotent.
     */
    @JvmStatic
    fun demarrer(contexte: Context) {
        val ctx = contexte.applicationContext
        synchronized(verrou) {
            if (demarre) return
            demarre = true
        }
        val store = store(ctx)
        store.journal("— Démarrage du module natif (démo mémorisée : ${if (store.demo) "oui" else "non"})")
        NotificationsSaintex.creerCanal(ctx)
        if (BuildConfig.DEBUG) lireDelaiDebug(ctx)
        ecouterLeJeton(ctx)
        restaurerSimulationDemo(ctx)
        planifierContactPeriodique(ctx)
        demarrerSurveillance(ctx)
        contacterSiNecessaire(ctx, "démarrage")
        // Les alarmes de rappel disparaissent au redémarrage du téléphone : on les reprogramme.
        executeur.execute {
            synchronized(verrou) {
                reprogrammerRappels(ctx)
                publierDemo(ctx)
            }
        }
    }

    /** À l'ouverture de l'écran de l'appli (MainActivity.onResume). */
    @JvmStatic
    fun surOuvertureAppli(activite: Activity) {
        val ctx = activite.applicationContext
        demarrer(ctx)
        if (BuildConfig.DEBUG && !debutDebugFait) {
            debutDebugFait = true
            // PROTOTYPE : séjours remis à zéro à la première ouverture de l'appli après le démarrage du
            // processus (en développement), pour pouvoir rejouer un scénario ; et contact forcé pour
            // récupérer le cache à jour (sinon le cycle de 6 h retarde une zone de test fraîchement créée).
            synchronized(verrou) { store(ctx).etatsZones = emptyMap() }
            store(ctx).journal("DEBUG : séjours remis à zéro (ouverture de l'appli)")
            contacterSiNecessaire(ctx, "ouverture de l'appli", force = true)
        }
        // À chaque ouverture de l'appli, un contact si le dernier date de plus de 5 minutes : un changement fait
        // côté serveur (compte passé en démonstration, contrat modifié, nouvelle zone ou recommandation) est
        // pris en compte tout de suite, sans attendre le cycle de 6 h. Sans cela, un compte passé en mode
        // démo dans l'admin ne le saurait que plusieurs heures plus tard.
        val dernierContact = store(ctx).dernierContactMs
        if (dernierContact == null || System.currentTimeMillis() - dernierContact > OUVERTURE_CONTACT_MS) {
            contacterSiNecessaire(ctx, "ouverture de l'appli", force = true)
        }
        demarrerSurveillance(ctx)
        actualiserPosition(ctx)
    }

    /**
     * Le jeton API est écrit par la coque Capacitor à la fin de l'inscription : tant qu'il n'existe pas,
     * le module ne peut ni contacter le serveur ni disposer du cache, donc rien ne s'affiche sur l'accueil.
     * Dès qu'il apparaît (ou change), on fait le premier contact sans attendre le cycle de 6 h.
     */
    private fun ecouterLeJeton(ctx: Context) {
        dernierJetonConnu = store(ctx).apiToken
        val ecouteur = SharedPreferences.OnSharedPreferenceChangeListener { _, cle ->
            when (cle) {
                SaintexStore.CLE_JETON -> surChangementDeJeton(ctx)
                // Commande de la coque web en mode démonstration (cf. Demo.kt).
                Demo.CLE_COMMANDE -> executeur.execute { traiterCommandeDemo(ctx) }
            }
        }
        ecouteurJeton = ecouteur
        ctx.getSharedPreferences(SaintexStore.GROUPE_CAPACITOR, Context.MODE_PRIVATE)
            .registerOnSharedPreferenceChangeListener(ecouteur)
    }

    private fun surChangementDeJeton(ctx: Context) {
        val store = store(ctx)
        val jeton = store.apiToken
        if (jeton == dernierJetonConnu) return
        dernierJetonConnu = jeton
        if (jeton == null) {
            store.journal("Jeton API retiré")
            return
        }
        store.journal("Jeton API disponible : premier contact avec le serveur")
        synchronized(verrou) { store.reinitialiserCompte() }
        contacterSiNecessaire(ctx, "jeton disponible", force = true)
        demarrerSurveillance(ctx)
        actualiserPosition(ctx)
    }

    /**
     * PROTOTYPE (build Debug) : durée de sortie réduite, pour rejouer « retour après une longue
     * absence » sans attendre 12 h. Écrire un nombre de secondes dans
     * /sdcard/Android/data/com.saintex.app/files/delai_sortie_secondes.txt (adb push). Absent : 12 h.
     */
    private fun lireDelaiDebug(ctx: Context) {
        val fichier = File(ctx.getExternalFilesDir(null) ?: return, "delai_sortie_secondes.txt")
        val secondes = try {
            if (fichier.exists()) fichier.readText().trim().toLong() else 0L
        } catch (e: Exception) {
            0L
        }
        if (secondes > 0) {
            Sejours.delaiSortie = Duration.ofSeconds(secondes)
            store(ctx).journal("DEBUG : délai de sortie réduit à $secondes s (réel : 12 h)")
        }
    }

    // MARK: - Suivi de la position

    /** (Ré)inscrit les mises à jour de position ; idempotent (même PendingIntent). */
    @JvmStatic
    fun demarrerSurveillance(contexte: Context) {
        val ctx = contexte.applicationContext
        val store = store(ctx)
        if (!Autorisations.localisationAccordee(ctx)) {
            store.journal("Surveillance non démarrée : localisation non autorisée")
            return
        }
        val requete = if (BuildConfig.DEBUG) {
            // PROTOTYPE : suivi fréquent pour recevoir toutes les positions simulées (GPX de l'émulateur).
            LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 5_000L)
                .setMinUpdateIntervalMillis(1_000L)
                .setMinUpdateDistanceMeters(0f)
                .build()
        } else {
            LocationRequest.Builder(Priority.PRIORITY_BALANCED_POWER_ACCURACY, 10L * 60_000)
                .setMinUpdateIntervalMillis(5L * 60_000)
                .setMinUpdateDistanceMeters(500f)
                .build()
        }
        try {
            LocationServices.getFusedLocationProviderClient(ctx).requestLocationUpdates(requete, intentionPosition(ctx))
            val statut = if (Autorisations.localisationToujours(ctx)) "toujours" else "pendant l'utilisation"
            val precision = if (Autorisations.localisationPrecise(ctx)) "" else " — ATTENTION : position approximative (précision réduite)"
            store.journal("Suivi de la position démarré (statut : $statut)$precision")
        } catch (e: SecurityException) {
            store.journal("Suivi de la position refusé : ${e.message}")
        }
    }

    private fun intentionPosition(ctx: Context): PendingIntent {
        val intent = Intent(ctx, LocationReceiver::class.java).setAction(ACTION_POSITION)
        // Mutable : le système y ajoute le résultat de position (obligatoire depuis Android 12).
        val drapeaux = PendingIntent.FLAG_UPDATE_CURRENT or
            (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0)
        return PendingIntent.getBroadcast(ctx, 1001, intent, drapeaux)
    }

    /**
     * Demande une position fraîche (le résultat arrive de façon asynchrone et réévalue). À
     * l'ouverture de l'appli, pour que l'accueil reflète l'endroit où se trouve le voyageur.
     */
    @JvmStatic
    fun actualiserPosition(contexte: Context) {
        val ctx = contexte.applicationContext
        if (!Autorisations.localisationAccordee(ctx)) return
        try {
            LocationServices.getFusedLocationProviderClient(ctx)
                .getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, null)
                .addOnSuccessListener { position ->
                    if (position != null) surPosition(ctx, position, "position demandée")
                }
        } catch (e: SecurityException) {
            store(ctx).journal("Position fraîche refusée : ${e.message}")
        }
    }

    /**
     * PROTOTYPE (build Debug uniquement) : injecte une position fictive, comme un fichier GPX le ferait
     * dans Xcode ou l'émulateur, mais sur un vrai téléphone, depuis le Mac :
     * `adb shell am broadcast -n com.saintex.app/.natif.DebugPositionReceiver --es lat 45.59858 --es lon -1.15085`.
     * Les vraies positions sont ignorées pendant `dureeMinutes` minutes. Sans effet en production.
     */
    fun simulerPosition(contexte: Context, latitude: Double, longitude: Double, dureeMinutes: Long, fin: () -> Unit) {
        if (!BuildConfig.DEBUG) {
            fin()
            return
        }
        simulationJusquaMs = System.currentTimeMillis() + dureeMinutes * 60_000
        val position = Location("simulation").apply {
            this.latitude = latitude
            this.longitude = longitude
            accuracy = 5f
            time = System.currentTimeMillis()
        }
        surPosition(contexte, position, ORIGINE_SIMULEE, fin)
    }

    /** Position livrée (récepteur de position, demande fraîche). `fin` est toujours appelé. */
    fun surPosition(contexte: Context, position: Location, origine: String, fin: () -> Unit = {}) {
        val ctx = contexte.applicationContext
        executeur.execute {
            try {
                synchronized(verrou) { traiterPosition(ctx, position, origine) }
                contacterSiNecessaire(ctx, origine)
            } catch (e: Exception) {
                store(ctx).journal("Erreur de traitement de la position : $e")
            } finally {
                fin()
            }
        }
    }

    /** Appelé sous `verrou`. */
    private fun traiterPosition(ctx: Context, position: Location, origine: String) {
        val store = store(ctx)
        // Simulation en cours (démonstration, ou test adb en Debug) : seules les positions simulées
        // comptent, les vraies sont ignorées (cf. `simulationJusquaMs`).
        if (origine != ORIGINE_SIMULEE && System.currentTimeMillis() < simulationJusquaMs) return
        if (BuildConfig.DEBUG && origine != ORIGINE_SIMULEE) {
            // Le suivi continu (Debug) redonne la même position simulée environ chaque seconde, ce qui
            // noie le journal : une position identique à la précédente, vue il y a moins de 5 min, n'est
            // ni journalisée ni réévaluée (comparaison en mémoire, jamais écrite sur disque).
            val vue = dernierePositionVue
            val maintenant = System.currentTimeMillis()
            if (vue != null && vue.first == position.latitude && vue.second == position.longitude &&
                maintenant - vue.third < 300_000
            ) {
                return
            }
            dernierePositionVue = Triple(position.latitude, position.longitude, maintenant)
        }
        dernierePosition = position
        val age = (System.currentTimeMillis() - position.time) / 1000
        // Aucune coordonnée dans le journal.
        store.journal("Position reçue (précision ± ${position.accuracy.toInt()} m, âgée de $age s)")
        evaluerSiRecente(ctx, position, origine)
    }

    // MARK: - Détection et alerte

    private fun jour(texte: String): LocalDate? = try {
        LocalDate.parse(texte)
    } catch (e: Exception) {
        null
    }

    private fun contratActif(ctx: Context, maintenant: Instant): Boolean {
        // PROTOTYPE : en build de développement, le contrat est ignoré pour pouvoir tester sans date
        // de début. Le build de production applique la règle « muette avant le début et après
        // l'expiration » (spec §6). Un compte de démonstration est actif en permanence.
        if (BuildConfig.DEBUG || store(ctx).demo) return true
        val contrat = store(ctx).contrat ?: return false
        val debut = contrat.debut?.let(::jour) ?: return false
        val aujourdhui = maintenant.atZone(ZoneId.systemDefault()).toLocalDate()
        if (aujourdhui.isBefore(debut)) return false
        // À confirmer : la date d'expiration est-elle incluse ? Ici, active jusqu'à la fin de ce jour.
        val fin = contrat.expiration?.let(::jour)
        return !(fin != null && aujourdhui.isAfter(fin))
    }

    /**
     * N'évalue que les positions récentes ; pour une position trop vieille, en demande une fraîche
     * (le résultat réévalue). Au plus une demande par minute, pour ne pas boucler si le système
     * renvoie encore une vieille position. Appelé sous `verrou`.
     */
    private fun evaluerSiRecente(ctx: Context, position: Location, origine: String) {
        // Une position simulée (démonstration) ne vieillit pas : sinon, après 30 minutes, elle serait
        // « ignorée » et remplacée par une vraie position, elle-même ignorée pendant la simulation.
        val simulee = position.provider == "demo" || position.provider == "simulation"
        val age = if (simulee) 0L else System.currentTimeMillis() - position.time
        if (age <= AGE_MAX_POSITION_MS) {
            evaluer(ctx, position, origine)
            return
        }
        store(ctx).journal("Position ignorée ($origine) : âgée de ${age / 60_000} min, nouvelle position demandée")
        val maintenant = System.currentTimeMillis()
        if (maintenant - derniereDemandeDePositionMs < 60_000) return
        derniereDemandeDePositionMs = maintenant
        actualiserPosition(ctx)
    }

    /** Appelé sous `verrou`. */
    private fun evaluer(ctx: Context, position: Location, origine: String) {
        val store = store(ctx)
        val cache = store.cache
        if (cache == null) {
            store.journal("Détection impossible ($origine) : pas encore de cache")
            return
        }
        val maintenant = Instant.now()
        if (!contratActif(ctx, maintenant)) {
            store.journal("Contrat non actif : silence")
            store.publierZonesAffichees(Synthese.construire(emptySet(), cache, maintenant, contratActif = false))
            remplacerRappels(ctx, emptyList())
            return
        }
        val actives = detecteurPour(cache).endemiesActives(position.longitude, position.latitude, maintenant).toSet()
        // Anti-répétition : cf. Sejours.kt (une oscillation de position autour d'un bord de zone ne réalerte pas).
        val resultat = Sejours.evaluer(actives, store.etatsZones, maintenant)
        store.etatsZones = resultat.etats
        store.publierZonesAffichees(Synthese.construire(actives, cache, maintenant, contratActif = true))
        store.journal("Détection ($origine) : ${actives.size} endémie(s) active(s), ${resultat.entrees.size} entrée(s)")
        if (resultat.entrees.isNotEmpty()) {
            alerter(ctx, resultat.entrees, cache, maintenant)
            // Remonter les rapports sans attendre le cycle de 6 h.
            contacterSiNecessaire(ctx, "alerte affichée")
        }
        planifierRappels(ctx, cache, resultat.etats, maintenant)
    }

    /**
     * Libellé et texte d'une alerte pour un risque : la phrase d'alerte du risque, suivie de la
     * modulation de la première endémie concernée quand elle en a une.
     */
    private fun contenuAlerte(risque: CacheRisque, endemie: CacheEndemie, cache: CacheMondial): Pair<String, String> {
        val libelle = if (fr()) risque.libelleFr else risque.libelleEn
        var corps = if (fr()) risque.alerteFr else risque.alerteEn
        val modulation = endemie.modulation?.let { cache.modulations[it] }
        if (modulation != null) {
            val phrase = (if (fr()) modulation.fr else modulation.en).trim()
            if (phrase.isNotEmpty()) corps += " $phrase"
        }
        return libelle to corps
    }

    /**
     * Une notification d'ENTRÉE par RISQUE concerné (plusieurs endémies du même risque sur la même
     * position ne font qu'une alerte), et un rapport par notification affichée.
     */
    private fun alerter(ctx: Context, entrees: List<Int>, cache: CacheMondial, instant: Instant) {
        val store = store(ctx)
        val ids = entrees.toSet()
        val parRisque = cache.endemies.filter { it.id in ids }.groupBy { it.risque }

        for (code in parRisque.keys.sorted()) {
            val risque = cache.risques[code] ?: continue
            val premiere = parRisque.getValue(code).minByOrNull { it.id } ?: continue
            val contenu = contenuAlerte(risque, premiere, cache)
            val titre = (if (fr()) "Zone à risque : " else "Risk area: ") + contenu.first

            val affichee = NotificationsSaintex.afficher(
                ctx, "saintex.entree.$code.${instant.epochSecond}".hashCode(), titre, contenu.second,
            )
            store.journal(
                if (affichee) "Alerte affichée : $code, endémie ${premiere.id} (${premiere.zoneNom})"
                else "Alerte NON affichée (notifications refusées) : $code, endémie ${premiere.id}",
            )
            store.ajouterRapport(
                RapportAlerte(
                    id = UUID.randomUUID().toString().lowercase(),
                    endemie = premiere.id,
                    type = "entree",
                    afficheeLe = DatesISO.texte(instant),
                    cacheVersion = cache.version,
                ),
            )
        }
    }

    // MARK: - Mode démonstration (cf. Demo.kt)

    /** Détecteur du cache courant, reconstruit quand la version du cache change. Appelé sous `verrou`. */
    private fun detecteurPour(cache: CacheMondial): Detecteur {
        val courant = detecteur
        if (courant != null && courant.version == cache.version) return courant
        return Detecteur(cache).also { detecteur = it }
    }

    private fun catalogueDemo(cache: CacheMondial, maintenant: Instant): List<Demo.ZoneDemo> {
        val cle = "${cache.version}|${fr()}|${maintenant.atZone(ZoneId.of("UTC")).toLocalDate()}"
        catalogueCourant?.let { if (it.first == cle) return it.second }
        val zones = Demo.catalogue(cache, detecteurPour(cache), maintenant, fr())
        catalogueCourant = cle to zones
        return zones
    }

    private fun positionDemo(lon: Double, lat: Double): Location = Location("demo").apply {
        longitude = lon
        latitude = lat
        accuracy = 5f
        time = System.currentTimeMillis()
    }

    /** Écrit le catalogue des zones pour la coque web (ou « inactif » si ce n'est pas un compte démo). Sous `verrou`. */
    private fun publierDemo(ctx: Context) {
        val store = store(ctx)
        val cache = store.cache
        if (!store.demo || cache == null) {
            store.publierDemo(Demo.inactifJson())
            return
        }
        val maintenant = Instant.now()
        val simulation = store.demoSimulation?.let { it.zoneId to it.nom }
        store.publierDemo(Demo.versJson(catalogueDemo(cache, maintenant), simulation, maintenant))
    }

    /** Au démarrage du processus : une simulation en cours le reste (les vraies positions restent ignorées). */
    private fun restaurerSimulationDemo(ctx: Context) {
        val store = store(ctx)
        val simulation = store.demoSimulation ?: return
        if (!store.demo) {
            store.demoSimulation = null
            return
        }
        simulationJusquaMs = Long.MAX_VALUE
        dernierePosition = positionDemo(simulation.lon, simulation.lat)
    }

    /**
     * Commande écrite par l'écran de démonstration de la coque web : simuler (`zone_id`), rejouer l'alerte ou
     * revenir à la position réelle. Ignorée si le compte n'est pas un compte de démonstration.
     */
    private fun traiterCommandeDemo(ctx: Context) {
        val store = store(ctx)
        val texte = store.commandeDemo() ?: return
        if (!store.demo) {
            store.journal("Commande de démonstration ignorée : ce compte n'est pas un compte de démonstration")
            return
        }
        val commande = try {
            org.json.JSONObject(texte)
        } catch (e: Exception) {
            return
        }
        try {
            when (commande.optString("action")) {
                "simuler" -> simulerZoneDemo(ctx, commande.optInt("zone_id", -1))
                "rejouer" -> rejouerDemo(ctx)
                "reel" -> retourPositionReelle(ctx)
            }
        } catch (e: Exception) {
            store.journal("Erreur de la commande de démonstration : $e")
        }
    }

    private fun simulerZoneDemo(ctx: Context, zoneId: Int) {
        val store = store(ctx)
        synchronized(verrou) {
            val cache = store.cache ?: run {
                store.journal("Démo : pas encore de cache")
                return
            }
            val zone = catalogueDemo(cache, Instant.now()).firstOrNull { it.id == zoneId } ?: run {
                store.journal("Démo : zone inconnue ($zoneId)")
                return
            }
            store.demoSimulation = SaintexStore.SimulationDemo(zone.id, zone.nom, zone.lon, zone.lat)
            simulationJusquaMs = Long.MAX_VALUE
            store.journal("Démo : position simulée dans la zone « ${zone.nom} »")
            traiterPosition(ctx, positionDemo(zone.lon, zone.lat), ORIGINE_SIMULEE)
            publierDemo(ctx)
        }
        // Remonter tout de suite le rapport de l'alerte (acquitté sans être enregistré : compte de démo).
        contacterSiNecessaire(ctx, "démonstration")
    }

    /** Refait l'alerte d'entrée de la zone simulée (les séjours sont remis à zéro) sans changer de zone. */
    private fun rejouerDemo(ctx: Context) {
        val store = store(ctx)
        synchronized(verrou) {
            val simulation = store.demoSimulation ?: run {
                store.journal("Démo : aucune zone simulée à rejouer")
                return
            }
            store.etatsZones = emptyMap()
            store.journal("Démo : alerte rejouée (zone « ${simulation.nom} »)")
            traiterPosition(ctx, positionDemo(simulation.lon, simulation.lat), ORIGINE_SIMULEE)
        }
        contacterSiNecessaire(ctx, "démonstration")
    }

    private fun retourPositionReelle(ctx: Context) {
        val store = store(ctx)
        synchronized(verrou) {
            store.demoSimulation = null
            simulationJusquaMs = 0L
            dernierePosition = null
            dernierePositionVue = null
            store.etatsZones = emptyMap()
            publierDemo(ctx)
        }
        store.journal("Démo : retour à la position réelle")
        actualiserPosition(ctx)
    }

    // MARK: - Rappels programmés

    /**
     * Programme les rappels d'un séjour prolongé (alarmes à date fixe) : un voyageur immobile ne
     * réveille jamais l'appli, qui ne pourrait pas les afficher au fil de l'eau. Appelée à chaque
     * évaluation ; remplace tous les rappels en attente :
     * - un séjour dont on a vu la sortie n'a plus de rappel (il reprendra si l'on revient avant la fin
     *   de `Sejours.delaiSortie`) ;
     * - un changement de délai de rappel ou de cache se répercute ici.
     * Ces rappels ne sont pas rapportés au serveur. Appelée sous `verrou`.
     */
    private fun planifierRappels(ctx: Context, cache: CacheMondial, etats: Map<Int, EtatZone>, maintenant: Instant) {
        val delai = store(ctx).delaiRappel
        val zone = ZoneId.systemDefault()
        val dedans = cache.endemies.filter { etats[it.id]?.let { etat -> etat.sortieVueLe == null } ?: false }
        val parRisque = dedans.groupBy { it.risque }

        val demandes = ArrayList<RappelPlanifie>()
        for ((code, liste) in parRisque) {
            val risque = cache.risques[code] ?: continue
            val endemies = liste.sortedBy { it.id }
            val entree = endemies.mapNotNull { etats[it.id]?.entreeLe }.minOrNull() ?: continue
            val dates = Sejours.datesDeRappel(entree, maintenant, delai, zone, MAX_RAPPELS_PAR_RISQUE)
            val texte = contenuAlerte(risque, endemies[0], cache)
            val titre = (if (fr()) "Rappel — zone à risque : " else "Reminder — risk area: ") + texte.first
            for (date in dates) {
                demandes.add(
                    RappelPlanifie("saintex.rappel.$code.${date.epochSecond}".hashCode(), date.toEpochMilli(), titre, texte.second),
                )
            }
        }
        remplacerRappels(ctx, demandes.sortedBy { it.quandMs }.take(MAX_RAPPELS_EN_ATTENTE))
    }

    private fun remplacerRappels(ctx: Context, retenus: List<RappelPlanifie>) {
        val anciens = Rappels.remplacer(ctx, retenus)
        if (anciens > 0 || retenus.isNotEmpty()) {
            val prochain = retenus.firstOrNull()?.let { DatesISO.texte(Instant.ofEpochMilli(it.quandMs)) } ?: "aucun"
            store(ctx).journal("Rappels programmés : ${retenus.size} (prochain : $prochain)")
        }
    }

    /** Après un redémarrage du téléphone : les alarmes ont disparu, l'état est conservé. Appelée sous `verrou`. */
    private fun reprogrammerRappels(ctx: Context) {
        val store = store(ctx)
        val cache = store.cache ?: return
        val maintenant = Instant.now()
        if (!contratActif(ctx, maintenant)) {
            remplacerRappels(ctx, emptyList())
            return
        }
        planifierRappels(ctx, cache, store.etatsZones, maintenant)
    }

    // MARK: - Contact avec le serveur

    private fun contactEchu(store: SaintexStore): Boolean {
        if (store.rapportsEnAttente.isNotEmpty()) return true
        val dernier = store.dernierContactMs ?: return true
        return System.currentTimeMillis() - dernier >= INTERVALLE_CONTACT_MS - MARGE_CONTACT_MS
    }

    private fun planifierContactPeriodique(ctx: Context) {
        val donnees = Data.Builder().putBoolean("avecPosition", true).putString("motif", "cycle de 6 h").build()
        // Sans contrainte de réseau : la détection marche hors ligne, la tâche évalue la position
        // même sans connexion et ne tente le contact que si elle peut.
        val requete = PeriodicWorkRequest.Builder(ContactWorker::class.java, 6, TimeUnit.HOURS, 30, TimeUnit.MINUTES)
            .setInputData(donnees)
            .build()
        WorkManager.getInstance(ctx).enqueueUniquePeriodicWork(NOM_CONTACT_PERIODIQUE, ExistingPeriodicWorkPolicy.KEEP, requete)
    }

    /**
     * Planifie un contact avec le serveur (dès que le réseau est là) si le cycle de 6 h est échu, si
     * `force`, ou si des rapports d'alerte attendent d'être remontés : c'est la réception du rapport
     * qui déclenche le SMS de sauvegarde côté serveur (spec §8), il ne doit pas attendre le prochain cycle.
     */
    fun contacterSiNecessaire(contexte: Context, motif: String, force: Boolean = false) {
        val ctx = contexte.applicationContext
        val store = store(ctx)
        if (store.apiToken == null) {
            store.journal("Contact impossible ($motif) : pas de jeton API")
            return
        }
        if (!force && !contactEchu(store)) return
        val donnees = Data.Builder().putBoolean("force", force).putString("motif", motif).build()
        val requete = OneTimeWorkRequest.Builder(ContactWorker::class.java)
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(donnees)
            .build()
        // KEEP : un contact déjà en attente ou en cours prend aussi les rapports ajoutés entre-temps
        // (la requête est construite à l'exécution, et `contacterMaintenant` reboucle s'il en reste).
        WorkManager.getInstance(ctx).enqueueUniqueWork(NOM_CONTACT, ExistingWorkPolicy.KEEP, requete)
    }

    /**
     * Contact BLOQUANT avec le serveur (à appeler depuis un thread de travail, jamais le thread
     * principal). Renvoie vrai quand il n'y a plus rien à faire, faux s'il faut réessayer (échec réseau).
     */
    fun contacterMaintenant(contexte: Context, motif: String, force: Boolean): Boolean {
        val ctx = contexte.applicationContext
        val store = store(ctx)
        val jeton = store.apiToken
        if (jeton == null) {
            store.journal("Contact impossible ($motif) : pas de jeton API")
            return true
        }
        var premierPassage = true
        var passages = 0
        while (passages < 3) {
            if (!(premierPassage && force) && !contactEchu(store)) break
            premierPassage = false
            passages++

            store.journal("Contact avec le serveur ($motif)")
            val corps = synchronized(verrou) {
                corpsDeContact(
                    cacheVersion = store.cache?.version,
                    localisationToujours = Autorisations.localisationToujours(ctx),
                    notificationsAutorisees = NotificationsSaintex.autorisees(ctx),
                    rapports = store.rapportsEnAttente.take(100),
                )
            }
            try {
                val reponse = SaintexServer.contacter(corps, jeton)
                synchronized(verrou) { appliquer(ctx, reponse) }
            } catch (e: IOException) {
                store.journal("Échec du contact : ${e.message}")
                return false
            }
            // Le cache a pu changer : réévaluer avec la dernière position connue ; à défaut (téléphone
            // qui vient d'être inscrit), en demander une fraîche : le résultat alimente l'accueil.
            val derniere = dernierePosition ?: dernierePositionDuSysteme(ctx)
            if (derniere != null) synchronized(verrou) { evaluerSiRecente(ctx, derniere, "après contact") }
            else actualiserPosition(ctx)
        }
        return true
    }

    /** Appelé sous `verrou`. */
    private fun appliquer(ctx: Context, reponse: ContactResponse) {
        val store = store(ctx)
        store.dernierContactMs = System.currentTimeMillis()
        store.contrat = reponse.contrat
        store.demo = reponse.demo
        if (!reponse.demo && store.demoSimulation != null) {
            // Le compte n'est plus de démonstration : fin de toute simulation.
            store.demoSimulation = null
            simulationJusquaMs = 0L
        }
        store.retirerRapports(reponse.rapportsRecus)
        reponse.reminderDelay?.let { valeur ->
            DelaiRappel.values().firstOrNull { it.valeur == valeur }?.let { store.delaiRappel = it }
        }

        var resume = "Contact réussi"
        when (val cache = reponse.cache) {
            is CacheReponse.Complet -> {
                store.enregistrerCache(cache.cache, cache.brut)
                resume += " : nouveau cache v${cache.cache.version} (${cache.cache.endemies.size} endémies)"
            }
            is CacheReponse.Inchange -> resume += " : cache inchangé v${cache.version}"
        }
        resume += ", ${reponse.rapportsRecus.size} rapport(s) acquitté(s), ${store.rapportsEnAttente.size} en attente"
        // État du mode démonstration tel que renvoyé par le serveur (« absent » = clé non envoyée, par exemple
        // par un serveur plus ancien) : permet de diagnostiquer sans requête SQL.
        val etatDemo = when {
            reponse.demoAbsent -> "absent de la réponse"
            reponse.demo -> "oui"
            else -> "non"
        }
        resume += ", démo : $etatDemo"
        store.journal(resume)
        publierDemo(ctx)
    }

    /** Dernière position connue du système (peut être vieille : `evaluerSiRecente` la contrôle). Bloquant. */
    private fun dernierePositionDuSysteme(ctx: Context): Location? {
        if (!Autorisations.localisationAccordee(ctx)) return null
        return try {
            Tasks.await(LocationServices.getFusedLocationProviderClient(ctx).lastLocation, 10, TimeUnit.SECONDS)
        } catch (e: Exception) {
            null
        }
    }

    /** Pour la tâche périodique : position fraîche, évaluée tout de suite. Bloquant ; n'échoue jamais. */
    fun evaluerPositionFraiche(contexte: Context, origine: String) {
        val ctx = contexte.applicationContext
        if (!Autorisations.localisationAccordee(ctx)) {
            store(ctx).journal("Réveil périodique : localisation non autorisée")
            return
        }
        val position = try {
            Tasks.await(
                LocationServices.getFusedLocationProviderClient(ctx)
                    .getCurrentLocation(Priority.PRIORITY_BALANCED_POWER_ACCURACY, null),
                30, TimeUnit.SECONDS,
            )
        } catch (e: Exception) {
            null
        } ?: dernierePositionDuSysteme(ctx)
        if (position == null) {
            store(ctx).journal("Réveil périodique : aucune position connue")
            return
        }
        synchronized(verrou) { traiterPosition(ctx, position, origine) }
    }
}

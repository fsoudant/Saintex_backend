package com.saintex.app.natif

import java.time.Duration
import java.time.Instant
import java.time.ZoneId

// Séjours en zone à risque : décide, pour chaque position, quelles ENTRÉES signaler, en évitant de
// réalerter en boucle quand la position oscille autour d'un bord de zone ; et calcule les dates des
// RAPPELS d'un séjour prolongé. Logique PURE (aucun accès au système), pendant de Sejours.swift :
// SejoursTest en rejoue les mêmes scénarios.
//
// Le problème des oscillations : les positions utiles ont une incertitude de 1 à 2 km (antenne
// relais, mises à jour de position à faible consommation). Près d'une frontière de zone, deux
// positions successives peuvent tomber dedans, dehors, dedans... Compter chaque retour comme une
// nouvelle entrée enverrait une alerte à chaque oscillation.
//
// Règles d'entrée :
// - Une zone n'est « quittée » que si l'on est resté dehors au moins `delaiSortie` : un retour plus
//   rapide poursuit le MÊME séjour, sans nouvelle alerte d'entrée. L'absence se mesure entre la
//   première position vue dehors et le retour dedans.
// - Au-delà de `delaiSortie` dehors, un retour est une NOUVELLE entrée : nouvelle alerte.
//
// Rappels (séjour prolongé, selon `reminder_delay` choisi par le voyageur) : ils ne peuvent pas être
// évalués au réveil de l'appli — un voyageur immobile ne la réveille jamais. Ils sont donc PROGRAMMÉS
// à l'avance (alarmes), à une heure fixe de la journée pour ne réveiller personne la nuit, et
// reprogrammés à chaque évaluation.

enum class DelaiRappel(val valeur: String, val pasEnJours: Int?) {
    UNE_FOIS("once", null),
    QUOTIDIEN("daily", 1),
    TOUS_LES_DEUX_JOURS("every_2_days", 2),
    HEBDOMADAIRE("weekly", 7);

    companion object {
        /** Même valeur par défaut que le serveur (Utilisateur.reminder_delay). */
        val DEFAUT = QUOTIDIEN

        fun depuis(valeur: String?): DelaiRappel = values().firstOrNull { it.valeur == valeur } ?: DEFAUT
    }
}

/** État d'un séjour en cours dans une endémie (persisté entre deux réveils de l'appli). */
data class EtatZone(
    /** Début du séjour courant (dernière alerte d'entrée) : les rappels s'en déduisent. */
    val entreeLe: Instant,
    /** Première position vue HORS de la zone depuis la dernière fois dedans ; null tant qu'on est dedans. */
    val sortieVueLe: Instant?,
)

/** Résultat d'une évaluation : endémies où l'on vient d'ENTRER (à signaler) et nouvel état à conserver. */
data class ResultatEvaluation(val entrees: List<Int>, val etats: Map<Int, EtatZone>)

object Sejours {
    /**
     * Durée dehors au-delà de laquelle un retour compte comme une nouvelle entrée. 12 h : un
     * aller-retour dans la journée, ou une oscillation de GPS, n'est pas une nouvelle entrée ; une
     * nuit passée hors de la zone, si.
     */
    val DELAI_SORTIE_REEL: Duration = Duration.ofHours(12)

    /**
     * Valeur utilisée par défaut par `evaluer`. Seul le build Debug la modifie (cf. le service :
     * surcharge pour rejouer « retour après une longue absence » sans attendre 12 h).
     */
    @Volatile
    var delaiSortie: Duration = DELAI_SORTIE_REEL

    /** Heure locale (de 0 à 23) des rappels : en matinée, jamais en pleine nuit. */
    const val HEURE_RAPPEL = 9

    /**
     * @param actives endémies dont la zone contient la position actuelle.
     * @param etats séjours en cours (résultat de l'appel précédent).
     * @param delaiSortie durée dehors au-delà de laquelle un retour est une nouvelle entrée (par
     *   défaut `Sejours.delaiSortie` ; les tests passent `DELAI_SORTIE_REEL` explicitement).
     */
    fun evaluer(
        actives: Set<Int>,
        etats: Map<Int, EtatZone>,
        maintenant: Instant,
        delaiSortie: Duration = Sejours.delaiSortie,
    ): ResultatEvaluation {
        val nouveaux = HashMap(etats)
        val entrees = ArrayList<Int>()

        for (id in actives.sorted()) {
            val etat = etats[id]
            if (etat == null) {
                nouveaux[id] = EtatZone(entreeLe = maintenant, sortieVueLe = null)
                entrees.add(id)
                continue
            }
            val sortie = etat.sortieVueLe
            if (sortie != null) {
                if (Duration.between(sortie, maintenant) >= delaiSortie) {
                    nouveaux[id] = EtatZone(entreeLe = maintenant, sortieVueLe = null)
                    entrees.add(id)
                    continue
                }
                nouveaux[id] = etat.copy(sortieVueLe = null) // retour rapide : même séjour
            }
        }

        for ((id, etat) in etats) {
            if (id in actives) continue
            val sortie = etat.sortieVueLe
            if (sortie != null) {
                // Resté dehors assez longtemps : le séjour est clos (un retour sera une entrée).
                if (Duration.between(sortie, maintenant) >= delaiSortie) nouveaux.remove(id)
            } else {
                nouveaux[id] = etat.copy(sortieVueLe = maintenant)
            }
        }
        return ResultatEvaluation(entrees, nouveaux)
    }

    /**
     * Dates des prochains rappels d'un séjour commencé à `entreeLe` : tous les `pas` jours après le
     * jour d'entrée, à `HEURE_RAPPEL` heures (heure de la `zone`), uniquement celles qui sont encore
     * à venir. Vide si le voyageur ne veut aucun rappel.
     */
    fun datesDeRappel(
        entreeLe: Instant,
        maintenant: Instant,
        delai: DelaiRappel,
        zone: ZoneId,
        nombre: Int,
    ): List<Instant> {
        val pas = delai.pasEnJours ?: return emptyList()
        if (nombre <= 0) return emptyList()
        val jourEntree = entreeLe.atZone(zone).toLocalDate()
        val dates = ArrayList<Instant>()
        var k = 1
        while (dates.size < nombre && k < 20_000) {
            val rappel = jourEntree.plusDays((k * pas).toLong()).atTime(HEURE_RAPPEL, 0).atZone(zone).toInstant()
            if (rappel.isAfter(maintenant)) dates.add(rappel)
            k += 1
        }
        return dates
    }
}

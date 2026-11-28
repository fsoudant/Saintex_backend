package com.saintex.app.natif

import org.junit.Assert.assertEquals
import org.junit.Test
import java.time.Duration
import java.time.Instant
import java.time.ZoneOffset
import java.time.ZonedDateTime

/** Mêmes scénarios que SejoursSelfTest.swift : la logique des séjours doit être identique sur iOS et Android. */
class SejoursTest {
    private val t0 = Instant.ofEpochSecond(1_800_000_000)

    private fun h(heures: Double): Instant = t0.plusMillis((heures * 3_600_000).toLong())

    /** Rejoue des observations (heure, endémies actives) et renvoie, à chaque étape, les entrées. */
    private fun rejouer(vararg observations: Pair<Double, Set<Int>>): List<List<Int>> {
        var etats: Map<Int, EtatZone> = emptyMap()
        val resultat = ArrayList<List<Int>>()
        for ((heures, actives) in observations) {
            val sortie = Sejours.evaluer(actives, etats, h(heures), Sejours.DELAI_SORTIE_REEL)
            etats = sortie.etats
            resultat.add(sortie.entrees)
        }
        return resultat
    }

    // Janvier 2027, en UTC.
    private fun date(jour: Int, heure: Int): Instant =
        ZonedDateTime.of(2027, 1, jour, heure, 0, 0, 0, ZoneOffset.UTC).toInstant()

    private fun rappels(
        delai: DelaiRappel,
        entree: Instant,
        maintenant: Instant = entree,
        nombre: Int = 3,
    ): List<Instant> = Sejours.datesDeRappel(entree, maintenant, delai, ZoneOffset.UTC, nombre)

    // --- Entrées et oscillations ------------------------------------------------------------

    @Test
    fun entreePuisSilence() {
        assertEquals(listOf(listOf(1), listOf(), listOf()), rejouer(0.0 to setOf(1), 1.0 to setOf(1), 5.0 to setOf(1)))
    }

    @Test
    fun oscillationDeBordEstLeMemeSejour() {
        val obtenu = rejouer(0.0 to setOf(1), 0.17 to setOf(), 0.33 to setOf(1), 0.5 to setOf(), 0.67 to setOf(1))
        assertEquals(listOf(listOf(1), listOf(), listOf(), listOf(), listOf()), obtenu)
    }

    @Test
    fun retourApresPlusDeDouzeHeuresEstUneNouvelleEntree() {
        // Première position dehors à 1 h, retour à 14 h, soit 13 h plus tard.
        assertEquals(listOf(listOf(1), listOf(), listOf(1)), rejouer(0.0 to setOf(1), 1.0 to setOf(), 14.0 to setOf(1)))
    }

    @Test
    fun retourAvantDouzeHeuresEstLeMemeSejour() {
        // 1 h → 12 h = 11 h dehors.
        assertEquals(listOf(listOf(1), listOf(), listOf()), rejouer(0.0 to setOf(1), 1.0 to setOf(), 12.0 to setOf(1)))
    }

    @Test
    fun sejourClosParUneObservationDehorsTardiveEtNouvelleEntree() {
        val obtenu = rejouer(0.0 to setOf(1), 1.0 to setOf(), 14.0 to setOf(), 15.0 to setOf(1))
        assertEquals(listOf(listOf(1), listOf(), listOf(), listOf(1)), obtenu)
    }

    @Test
    fun endemiesSuiviesIndependamment() {
        assertEquals(
            listOf(listOf(1), listOf(2), listOf()),
            rejouer(0.0 to setOf(1), 1.0 to setOf(1, 2), 2.0 to setOf(2)),
        )
    }

    @Test
    fun entreesSimultaneesDansLOrdreDesIdentifiants() {
        assertEquals(listOf(listOf(3, 5)), rejouer(0.0 to setOf(5, 3)))
    }

    @Test
    fun ledelaiDeSortieParDefautPeutEtreSurchargeEnDebug() {
        val avant = Sejours.delaiSortie
        try {
            Sejours.delaiSortie = Duration.ofMinutes(5)
            // Dehors 10 min (> 5 min) : le retour est une nouvelle entrée.
            var etats = Sejours.evaluer(setOf(1), emptyMap(), h(0.0)).etats
            etats = Sejours.evaluer(emptySet(), etats, h(0.1)).etats
            val retour = Sejours.evaluer(setOf(1), etats, h(0.1 + 10.0 / 60.0))
            assertEquals(listOf(1), retour.entrees)
        } finally {
            Sejours.delaiSortie = avant
        }
    }

    // --- Dates de rappel --------------------------------------------------------------------

    @Test
    fun rappelsQuotidiens() {
        assertEquals(listOf(date(16, 9), date(17, 9), date(18, 9)), rappels(DelaiRappel.QUOTIDIEN, date(15, 8)))
    }

    @Test
    fun entreeTardivePremierRappelLeLendemainMatin() {
        assertEquals(listOf(date(16, 9)), rappels(DelaiRappel.QUOTIDIEN, date(15, 22), nombre = 1))
    }

    @Test
    fun tousLesDeuxJoursEtHebdomadaire() {
        assertEquals(
            listOf(date(17, 9), date(19, 9)),
            rappels(DelaiRappel.TOUS_LES_DEUX_JOURS, date(15, 8), nombre = 2),
        )
        assertEquals(
            listOf(date(22, 9), date(29, 9)),
            rappels(DelaiRappel.HEBDOMADAIRE, date(15, 8), nombre = 2),
        )
    }

    @Test
    fun uneFoisAucunRappel() {
        assertEquals(emptyList<Instant>(), rappels(DelaiRappel.UNE_FOIS, date(15, 8)))
    }

    @Test
    fun rappelsDejaEchusIgnores() {
        assertEquals(
            listOf(date(19, 9), date(20, 9)),
            rappels(DelaiRappel.QUOTIDIEN, date(15, 8), maintenant = date(18, 10), nombre = 2),
        )
    }

    @Test
    fun rappelAPileLHeureNEstPlusAVenir() {
        assertEquals(
            listOf(date(17, 9)),
            rappels(DelaiRappel.QUOTIDIEN, date(15, 8), maintenant = date(16, 9), nombre = 1),
        )
    }

    @Test
    fun nombreDeRappelsRespecte() {
        assertEquals(5, rappels(DelaiRappel.QUOTIDIEN, date(15, 8), nombre = 5).size)
        assertEquals(emptyList<Instant>(), rappels(DelaiRappel.QUOTIDIEN, date(15, 8), nombre = 0))
    }

    @Test
    fun delaiDeRappelInconnuRetombeSurLeDefaut() {
        assertEquals(DelaiRappel.QUOTIDIEN, DelaiRappel.depuis(null))
        assertEquals(DelaiRappel.QUOTIDIEN, DelaiRappel.depuis("n'importe quoi"))
        assertEquals(DelaiRappel.HEBDOMADAIRE, DelaiRappel.depuis("weekly"))
    }
}

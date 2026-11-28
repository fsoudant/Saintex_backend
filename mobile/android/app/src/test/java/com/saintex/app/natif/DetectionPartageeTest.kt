package com.saintex.app.natif

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Rejoue le jeu de test partagé (tests_partages/detection_cache.json) sur la détection Kotlin. Un seul
 * écart = une divergence avec la référence Python du serveur (risks.cache.endemies_actives_dans_cache)
 * et avec la version Swift, qui passent le même fichier.
 */
class DetectionPartageeTest {
    // Les tests unitaires s'exécutent dans le dossier du module (mobile/android/app) : la racine du
    // dépôt est trois niveaux plus haut.
    private val fichier = File("../../../tests_partages/detection_cache.json")

    @Test
    fun tousLesCasDuJeuPartageSontReussis() {
        assertTrue("Jeu de test introuvable : ${fichier.canonicalPath}", fichier.exists())
        val racine = JSONObject(fichier.readText(Charsets.UTF_8))
        val detecteur = Detecteur(CacheMondial.depuisJson(racine.getJSONObject("cache")))
        val cas = racine.getJSONArray("cas")
        assertTrue("Le jeu de test ne contient aucun cas", cas.length() > 0)

        val echecs = ArrayList<String>()
        for (i in 0 until cas.length()) {
            val c = cas.getJSONObject(i)
            val instant = DatesISO.date(c.getString("instant"))
            if (instant == null) {
                echecs.add("« ${c.getString("nom")} » : instant illisible « ${c.getString("instant")} »")
                continue
            }
            val attenduJson = c.getJSONArray("attendu")
            val attendu = (0 until attenduJson.length()).map { attenduJson.getInt(it) }.sorted()
            val obtenu = detecteur.endemiesActives(c.getDouble("lon"), c.getDouble("lat"), instant)
            if (obtenu != attendu) {
                val bord = if (c.optBoolean("bord", false)) " [cas de bord]" else ""
                echecs.add("« ${c.getString("nom")} »$bord : attendu $attendu, obtenu $obtenu")
            }
        }
        assertTrue("${echecs.size}/${cas.length()} cas en échec :\n" + echecs.joinToString("\n"), echecs.isEmpty())
    }

    @Test
    fun lesDatesIsoSontLuesAvecOuSansFractionEtDecalage() {
        assertEquals(1_800_000_000L, DatesISO.date("2027-01-15T08:00:00+00:00")!!.epochSecond)
        assertEquals(1_800_000_000L, DatesISO.date("2027-01-15T08:00:00Z")!!.epochSecond)
        assertEquals(1_800_000_000L, DatesISO.date("2027-01-15T09:00:00.000+01:00")!!.epochSecond)
        assertEquals("2027-01-15T08:00:00Z", DatesISO.texte(DatesISO.date("2027-01-15T08:00:00.789Z")!!))
        assertEquals(null, DatesISO.date("pas une date"))
    }

    @Test
    fun lesLiensVersUneFicheConseilSontExtraits() {
        val html = "<p><a href=\"conseil:moustiques\">a</a> <a href=\"https://who.int\">b</a> " +
            "<a href=\"conseil:diarrhee\">c</a> <a href=\"conseil:moustiques\">d</a></p>"
        assertEquals(listOf("moustiques", "diarrhee"), CodesConseils.extraire(html))
        assertEquals(emptyList<String>(), CodesConseils.extraire("<p>Rien</p>"))
    }

    @Test
    fun leCacheDuJeuPartageSeLitComplet() {
        val racine = JSONObject(fichier.readText(Charsets.UTF_8))
        val cache = CacheMondial.depuisJson(racine.getJSONObject("cache"))
        assertEquals(2, cache.format)
        assertTrue(cache.risques.containsKey("PAL"))
        assertNotNull(cache.modulations["SAISON_HIVER"]?.saison)
        assertEquals(11, cache.modulations["SAISON_HIVER"]!!.saison!!.debut)
        assertTrue(cache.endemies.isNotEmpty())
        // Un cache sans section `conseils` (ancien format) se lit quand même.
        assertEquals(null, cache.conseils?.takeIf { it.isNotEmpty() })
    }
}

package com.saintex.app.natif

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Mode démonstration : choix d'un point DANS chaque zone, et catalogue des zones où l'on peut « se rendre ». */
class DemoTest {
    private val racine = JSONObject(File("../../../tests_partages/detection_cache.json").readText(Charsets.UTF_8))
    private val cache = CacheMondial.depuisJson(racine.getJSONObject("cache"))
    private val detecteur = Detecteur(cache)

    @Test
    fun chaqueGeometrieDuJeuPartageAUnPointInterieurQuiLaCouvre() {
        assertTrue(cache.geometries.isNotEmpty())
        for (cle in cache.geometries.keys) {
            val point = detecteur.pointInterieur(cle)
            assertTrue("Pas de point intérieur pour la géométrie $cle", point != null)
            assertTrue(
                "Le point choisi n'est pas dans la géométrie $cle",
                detecteur.geometrieCouvre(cle, point!![0], point[1]),
            )
        }
    }

    @Test
    fun uneGeometrieInconnueN_aPasDePoint() {
        assertEquals(null, detecteur.pointInterieur("inconnue"))
    }

    @Test
    fun leCatalogueContientLesZonesActivesEtChaquePointActiveUneEndemieDeSaZone() {
        // Un instant où au moins une endémie est active (pris dans les cas du jeu partagé).
        val cas = racine.getJSONArray("cas")
        var instant: java.time.Instant? = null
        var idAttendu = -1
        for (i in 0 until cas.length()) {
            val c = cas.getJSONObject(i)
            if (c.getJSONArray("attendu").length() > 0) {
                instant = DatesISO.date(c.getString("instant"))
                idAttendu = c.getJSONArray("attendu").getInt(0)
                break
            }
        }
        assertTrue("Aucun cas avec une endémie active dans le jeu partagé", instant != null)

        val zones = Demo.catalogue(cache, detecteur, instant!!, francais = true)

        val zoneAttendue = cache.endemies.first { it.id == idAttendu }.zoneId
        assertTrue("La zone de l'endémie $idAttendu manque au catalogue", zones.any { it.id == zoneAttendue })
        val parId = cache.endemies.associateBy { it.id }
        for (zone in zones) {
            val actives = detecteur.endemiesActives(zone.lon, zone.lat, instant)
            assertTrue(
                "Le point de la zone ${zone.nom} n'active aucune de ses endémies",
                actives.any { parId[it]?.zoneId == zone.id },
            )
            assertTrue("Zone ${zone.nom} sans risque", zone.risques.isNotEmpty())
        }
        // Tri par nom, sans doublon de zone.
        assertEquals(zones.map { it.nom.lowercase() }, zones.map { it.nom.lowercase() }.sorted())
        assertEquals(zones.size, zones.map { it.id }.distinct().size)
    }
}

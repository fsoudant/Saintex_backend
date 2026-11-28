package com.saintex.app.natif

import org.json.JSONArray
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit

// Détection locale de l'entrée en zone à risque (cf. spec §5 « Détection locale » et §9).
// IMPLÉMENTATION KOTLIN de la référence Python `risks.cache.endemies_actives_dans_cache` et pendant de
// Detection.swift : elle doit donner EXACTEMENT les mêmes résultats sur
// tests_partages/detection_cache.json (cf. DetectionPartageeTest).
//
// Règles (le détail fait foi dans `regles` du fichier JSON) :
// - une endémie est active si : instant dans [valide_du, valide_au] (bornes incluses, nulle = sans
//   limite) ET mois (UTC) dans la saison de sa modulation (saison.debut > saison.fin = à cheval
//   sur le nouvel an) ET position dans sa géométrie ;
// - « dans la géométrie » = à l'intérieur OU sur le bord (covers) ; un point dans un trou est
//   dehors, un point sur le bord d'un trou est sur le bord du polygone, donc dedans ;
// - test planaire sur [lon, lat], sans recomposition de l'antiméridien ;
// - résultat : identifiants d'endémies triés par ordre croissant.

/** Dates ISO 8601 du cache (avec ou sans fraction de seconde, avec décalage). */
object DatesISO {
    /** Null si le texte n'est pas une date ISO 8601 avec décalage. */
    fun date(texte: String): Instant? = try {
        OffsetDateTime.parse(texte).toInstant()
    } catch (e: Exception) {
        null
    }

    /** « 2026-11-20T21:29:40Z » : secondes entières, en UTC. */
    fun texte(instant: Instant): String = instant.truncatedTo(ChronoUnit.SECONDS).toString()
}

class Detecteur(cache: CacheMondial) {
    val version: String = cache.version

    private class Anneau(val xs: DoubleArray, val ys: DoubleArray) {
        val taille get() = xs.size
    }

    /**
     * Géométrie préparée : polygones (anneaux, le premier extérieur) et rectangle englobant
     * calculé une fois, pour écarter vite les zones lointaines (le cache réel est mondial :
     * ~500 endémies, ~260 géométries).
     */
    private class Geometrie private constructor(
        val polygones: List<List<Anneau>>,
        val minX: Double,
        val minY: Double,
        val maxX: Double,
        val maxY: Double,
    ) {
        fun couvre(x: Double, y: Double): Boolean {
            if (x < minX || x > maxX || y < minY || y > maxY) return false
            return polygones.any { polygoneCouvre(it, x, y) }
        }

        /**
         * Un point QUI EST dans la zone (jamais dans un trou ni hors du contour), pour y "téléporter" la
         * position en démonstration. Essaie, du plus grand polygone au plus petit : la moyenne des
         * sommets (centrée quand le contour est convexe), puis le centre de triangles de sommets
         * consécutifs (tout polygone simple en a au moins un à l'intérieur).
         */
        fun pointInterieur(): DoubleArray? {
            val parTaille = polygones.sortedByDescending { anneaux ->
                val exterieur = anneaux.firstOrNull()
                if (exterieur == null) 0.0 else (exterieur.xs.max() - exterieur.xs.min()) * (exterieur.ys.max() - exterieur.ys.min())
            }
            for (anneaux in parTaille) {
                val exterieur = anneaux.firstOrNull() ?: continue
                val n = exterieur.taille
                val mx = exterieur.xs.average()
                val my = exterieur.ys.average()
                if (couvre(mx, my)) return doubleArrayOf(mx, my)
                for (i in 0 until n) {
                    val j = (i + 1) % n
                    val k = (i + 2) % n
                    val x = (exterieur.xs[i] + exterieur.xs[j] + exterieur.xs[k]) / 3
                    val y = (exterieur.ys[i] + exterieur.ys[j] + exterieur.ys[k]) / 3
                    if (couvre(x, y)) return doubleArrayOf(x, y)
                }
            }
            return null
        }

        companion object {
            fun depuis(source: CacheGeometrie): Geometrie? {
                val polygones = ArrayList<List<Anneau>>()
                var minX = Double.POSITIVE_INFINITY
                var minY = Double.POSITIVE_INFINITY
                var maxX = Double.NEGATIVE_INFINITY
                var maxY = Double.NEGATIVE_INFINITY
                for (i in 0 until source.coordinates.length()) {
                    val anneaux = anneauxDe(source.coordinates.getJSONArray(i))
                    // Seul l'anneau extérieur (le premier) définit l'emprise.
                    val exterieur = anneaux.firstOrNull() ?: continue
                    for (k in 0 until exterieur.taille) {
                        minX = minOf(minX, exterieur.xs[k]); maxX = maxOf(maxX, exterieur.xs[k])
                        minY = minOf(minY, exterieur.ys[k]); maxY = maxOf(maxY, exterieur.ys[k])
                    }
                    polygones.add(anneaux)
                }
                if (polygones.isEmpty()) return null
                return Geometrie(polygones, minX, minY, maxX, maxY)
            }

            private fun anneauxDe(polygone: JSONArray): List<Anneau> {
                val anneaux = ArrayList<Anneau>()
                for (a in 0 until polygone.length()) {
                    val points = polygone.getJSONArray(a)
                    val xs = ArrayList<Double>(points.length())
                    val ys = ArrayList<Double>(points.length())
                    for (p in 0 until points.length()) {
                        val c = points.getJSONArray(p)
                        if (c.length() >= 2) {
                            xs.add(c.getDouble(0))
                            ys.add(c.getDouble(1))
                        }
                    }
                    if (xs.size >= 3) anneaux.add(Anneau(xs.toDoubleArray(), ys.toDoubleArray()))
                }
                return anneaux
            }

            private fun polygoneCouvre(anneaux: List<Anneau>, x: Double, y: Double): Boolean {
                // Sur le bord (extérieur ou d'un trou) : couvert, comme `covers`.
                if (anneaux.any { surLeBord(it, x, y) }) return true
                val exterieur = anneaux.firstOrNull() ?: return false
                if (!contient(exterieur, x, y)) return false
                return anneaux.drop(1).none { contient(it, x, y) }
            }

            /**
             * Nombre de croisements (even-odd) : le point est-il à l'intérieur strict de l'anneau ?
             * (le bord est traité séparément.)
             */
            private fun contient(anneau: Anneau, x: Double, y: Double): Boolean {
                var dedans = false
                var j = anneau.taille - 1
                for (i in 0 until anneau.taille) {
                    val xi = anneau.xs[i]; val yi = anneau.ys[i]
                    val xj = anneau.xs[j]; val yj = anneau.ys[j]
                    if ((yi > y) != (yj > y) && x < (xj - xi) * (y - yi) / (yj - yi) + xi) {
                        dedans = !dedans
                    }
                    j = i
                }
                return dedans
            }

            /**
             * Le point est-il sur un segment de l'anneau ? Tolérance minuscule sur le produit
             * vectoriel : les cas « bord » du jeu partagé sont sensibles à l'arithmétique flottante
             * (Shapely utilise des prédicats exacts).
             */
            private fun surLeBord(anneau: Anneau, x: Double, y: Double): Boolean {
                val epsilon = 1e-12
                var j = anneau.taille - 1
                for (i in 0 until anneau.taille) {
                    val ax = anneau.xs[j]; val ay = anneau.ys[j]
                    val bx = anneau.xs[i]; val by = anneau.ys[i]
                    j = i
                    val produit = (bx - ax) * (y - ay) - (by - ay) * (x - ax)
                    if (Math.abs(produit) > epsilon) continue
                    if (x >= minOf(ax, bx) - epsilon && x <= maxOf(ax, bx) + epsilon &&
                        y >= minOf(ay, by) - epsilon && y <= maxOf(ay, by) + epsilon
                    ) {
                        return true
                    }
                }
                return false
            }
        }
    }

    private class Entree(
        val id: Int,
        val du: Instant?,
        val au: Instant?,
        val saison: CacheSaison?,
        val geometrie: Geometrie?,
    )

    private val entrees: List<Entree>
    private val geometries = HashMap<String, Geometrie>()

    init {
        for ((cle, source) in cache.geometries) {
            Geometrie.depuis(source)?.let { geometries[cle] = it }
        }
        // Une date illisible est traitée comme « sans limite » : mieux vaut une alerte de trop
        // qu'une alerte manquée (ne doit pas arriver : le serveur produit des dates ISO 8601).
        entrees = cache.endemies.map { e ->
            Entree(
                id = e.id,
                du = e.valideDu?.let(DatesISO::date),
                au = e.valideAu?.let(DatesISO::date),
                saison = e.modulation?.let { cache.modulations[it]?.saison },
                geometrie = geometries[e.geometrie],
            )
        }
    }

    /** Identifiants des endémies actives à (`lon`, `lat`) à l'`instant` donné, triés. */
    fun endemiesActives(lon: Double, lat: Double, instant: Instant): List<Int> {
        val mois = instant.atZone(ZoneOffset.UTC).monthValue
        val actives = ArrayList<Int>()
        for (entree in entrees) {
            if (entree.du != null && instant.isBefore(entree.du)) continue
            if (entree.au != null && instant.isAfter(entree.au)) continue
            if (entree.saison != null && !enSaison(entree.saison, mois)) continue
            val geometrie = entree.geometrie ?: continue
            if (!geometrie.couvre(lon, lat)) continue
            actives.add(entree.id)
        }
        return actives.sorted()
    }

    /**
     * Un point (longitude, latitude) situé DANS la géométrie `cleGeometrie` du cache, ou null si elle est
     * inconnue ou vide. Sert au mode démonstration (cf. Demo.kt) à placer la position simulée dans une zone.
     */
    fun pointInterieur(cleGeometrie: String): DoubleArray? = geometries[cleGeometrie]?.pointInterieur()

    /** La géométrie `cleGeometrie` couvre-t-elle (`lon`, `lat`) ? (bord compris ; trous exclus) */
    fun geometrieCouvre(cleGeometrie: String, lon: Double, lat: Double): Boolean =
        geometries[cleGeometrie]?.couvre(lon, lat) ?: false

    private fun enSaison(saison: CacheSaison, mois: Int): Boolean =
        if (saison.debut <= saison.fin) mois >= saison.debut && mois <= saison.fin
        else mois >= saison.debut || mois <= saison.fin
}

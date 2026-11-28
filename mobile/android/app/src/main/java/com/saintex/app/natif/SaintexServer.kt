package com.saintex.app.natif

import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * Client de POST /api/cache/ (clients.views.CacheView) : le contact du téléphone avec le serveur.
 * Aucune position n'est envoyée. Appel BLOQUANT : à faire hors du thread principal (WorkManager).
 */
object SaintexServer {
    // TODO : à externaliser (environnements) — même URL que mobile/src/api.ts et SaintexServer.swift.
    private const val ADRESSE = "https://saintex.myddns.me/api/cache/"

    @Throws(IOException::class)
    fun contacter(corps: String, jeton: String): ContactResponse {
        val connexion = URL(ADRESSE).openConnection() as HttpURLConnection
        try {
            connexion.requestMethod = "POST"
            connexion.connectTimeout = 15_000
            connexion.readTimeout = 30_000
            connexion.doOutput = true
            connexion.setRequestProperty("Content-Type", "application/json")
            connexion.setRequestProperty("Authorization", "Bearer $jeton")
            connexion.outputStream.use { it.write(corps.toByteArray(Charsets.UTF_8)) }

            val code = connexion.responseCode
            if (code !in 200..299) throw IOException("HTTP $code")
            val texte = connexion.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            if (texte.isEmpty()) throw IOException("réponse vide")
            return try {
                ContactResponse.depuisTexte(texte)
            } catch (e: org.json.JSONException) {
                throw IOException("réponse illisible : ${e.message}")
            }
        } finally {
            connexion.disconnect()
        }
    }
}

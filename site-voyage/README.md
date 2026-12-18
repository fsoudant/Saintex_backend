# site-voyage — site d'information pré-voyage Saintex

Le visiteur indique ses destinations (des **villes**) et sa période de voyage ; le site affiche les
risques sanitaires présents sur place pendant le séjour, avec les recommandations validées de
l'équipe médicale. Il utilise les mêmes zones et la même logique que l'appli.

Statut : **couche de calcul, recherche de destinations et export du cache** (testés). La page web
(carte, saisie, affichage) reste à écrire.

## Décisions de conception

- **Une destination = une ville.** Un pays ou une région seuls sont refusés (avec des villes
  suggérées) : la notion de pays est trop vague et n'est pas gérée dans l'appli.
- **Période unique, modifiable.** Par défaut : de la date du jour à la même date un an plus tard.
  Les risques actifs pendant le séjour s'affichent d'abord ; ceux présents mais hors période
  (saison, validité) restent signalés à part, car les saisons sont des approximations médicales.
- **Zones voisines.** En plus de la ville elle-même, les zones à moins de 50 km sont signalées à
  part (excursions). Approximation par échantillonnage de points : une zone très étroite peut passer
  entre les mailles (environ 13 km d'écart à 50 km).
- **Homonymes.** En cas de doute (Santiago...), le site demande de confirmer plutôt que de deviner.
- **Version 1 : uniquement les zones de l'appli.** Les risques « par pays » (hépatite B, rage,
  tuberculose...) n'y figurent pas ; le site doit le dire clairement (« information non
  exhaustive, ne remplace pas un avis médical »).
- **Tout se calcule dans le navigateur.** Pas de serveur ni de base exposée : le site est généré
  en pages statiques, et les destinations saisies ne quittent pas l'appareil du visiteur.

## Contenu

| Fichier | Rôle |
|---|---|
| `src/calcul.ts` | Risques à un point pour une période (`EvaluateurVoyage`), zones voisines, période par défaut |
| `src/annuaire.ts` | Saisie libre → villes : normalisation, pays/régions refusés, homonymes, « ville, pays », complétion |
| `outils/construire_annuaire.py` | Génère `donnees/annuaire.json` (Natural Earth, domaine public) |
| `tests/` | Tests (`node:test`) ; `tests/fixtures/annuaire-mini.json` : petit annuaire de test |

`src/calcul.ts` est un port de la détection de l'appli : `tests/calcul.test.ts` rejoue le jeu
partagé `../tests_partages/detection_cache.json` avec une période réduite à un instant, ce qui
garantit les mêmes résultats que le Python, le Swift et le Kotlin. Si la règle de détection change
dans l'appli, le jeu partagé et ce module doivent changer ensemble.

## Commandes

```bash
# Depuis la racine du dépôt (environnement Django) : exporte le cache mondial, celui des téléphones
python manage.py exporter_cache_public      # -> site-voyage/donnees/cache.json

cd site-voyage
npm test                 # nécessite Node >= 22.6, aucune installation
npm run annuaire         # génère donnees/annuaire.json (Python 3, accès à GitHub) ; ~570 Ko
```

`exporter_cache_public` ne contient que des données publiques de référence (risques, textes médicaux,
zones, endémies), aucune donnée d'utilisateur. Il refuse d'écrire si le cache est vide, pour ne jamais
remplacer un export valide par un site vide. Attention : le site rend publics les textes médicaux que
l'appli ne montre qu'à ses utilisateurs ; leurs droits de diffusion sont à confirmer avec l'équipe médicale.

Sans `donnees/annuaire.json`, les 3 tests « annuaire complet » sont ignorés (les autres passent).
Après génération, ils vérifient aussi des saisies réalistes (Paris, Londres, Bogotá, Singapour,
Santiago...).

## Limites connues de l'annuaire (Natural Earth)

- Ne contient que ~7 300 lieux : les petites localités manquent. Prévoir un clic sur la carte pour
  placer soi-même le point, et un géocodeur en ligne en renfort plus tard.
- Certaines régions affichées sont erronées dans la source (la région de Hanoï apparaît sous le nom
  d'une autre province) : n'afficher la région que pour lever une ambiguïté.
- Les graphies alternatives ne sont pas toutes reconnues (« Pnom Penh » ne l'est pas, « Phnom Penh »
  oui) : une saisie inconnue n'est jamais devinée.

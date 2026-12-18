"""
Exporte le cache MONDIAL (celui que reçoivent les téléphones) en JSON, pour le site pré-voyage
(dossier `site-voyage/`, cf. son README).

Le cache ne contient que des données publiques de référence : risques, textes médicaux, modulations,
fiches conseil, géométries simplifiées des zones et endémies. Il ne contient AUCUNE donnée
d'utilisateur ni de la table `clients`.

Usage :
    python manage.py exporter_cache_public                    # écrit site-voyage/donnees/cache.json
    python manage.py exporter_cache_public --sortie /chemin/cache.json

Garde-fous :
- un cache vide (aucune endémie avec géométrie) fait échouer la commande SANS rien écrire : on ne
  remplace jamais un export valide par un site vide ;
- l'écriture est atomique (fichier temporaire puis remplacement) : un lecteur ne voit jamais un
  fichier à moitié écrit.
"""

import json
from pathlib import Path

from django.conf import settings
from django.core.management.base import BaseCommand, CommandError


def chemin_par_defaut():
    return Path(settings.BASE_DIR) / "site-voyage" / "donnees" / "cache.json"


def serialiser(cache):
    """JSON compact, accents conservés (le fichier est servi tel quel au navigateur)."""
    return json.dumps(cache, ensure_ascii=False, separators=(",", ":"))


class Command(BaseCommand):
    help = "Exporte le cache mondial (données publiques) en JSON pour le site pré-voyage."

    def add_arguments(self, parser):
        parser.add_argument(
            "--sortie", default=None,
            help="Fichier à écrire (défaut : site-voyage/donnees/cache.json).",
        )

    def handle(self, *args, **options):
        # Import tardif : le module charge les modèles géographiques (GDAL, PostGIS).
        from risks.cache import construire_cache

        cache = construire_cache()
        if not cache["endemies"]:
            raise CommandError(
                "Le cache est vide (aucune endémie avec géométrie) : rien n'a été écrit, pour ne pas "
                "remplacer un export valide par un site vide."
            )

        chemin = Path(options["sortie"]) if options["sortie"] else chemin_par_defaut()
        chemin.parent.mkdir(parents=True, exist_ok=True)
        temporaire = chemin.with_name(chemin.name + ".tmp")
        temporaire.write_text(serialiser(cache), encoding="utf-8")
        temporaire.replace(chemin)

        taille = chemin.stat().st_size
        self.stdout.write(self.style.SUCCESS(
            f"{len(cache['endemies'])} endémie(s), {len(cache['geometries'])} géométrie(s), "
            f"version {cache['version']} -> {chemin} ({taille / 1024:.0f} Ko)"
        ))

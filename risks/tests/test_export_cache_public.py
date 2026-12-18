"""Tests de la commande `exporter_cache_public` (export du cache mondial pour le site pré-voyage)."""

import json
import tempfile
from io import StringIO
from pathlib import Path

from django.contrib.gis.geos import MultiPolygon, Polygon
from django.core.management import call_command
from django.core.management.base import CommandError
from django.test import TestCase, override_settings

from risks.cache import construire_cache
from risks.management.commands.exporter_cache_public import chemin_par_defaut
from risks.models import Endemie, Risque, Zone

# Clés du cache mondial : exactement ce que reçoivent les téléphones, rien d'autre.
CLES_PUBLIQUES = {
    "version", "genere_le", "format", "rayon_km",
    "risques", "modulations", "conseils", "geometries", "endemies",
}


def rect(lon_min, lat_min, lon_max, lat_max):
    return Polygon((
        (lon_min, lat_min), (lon_max, lat_min), (lon_max, lat_max),
        (lon_min, lat_max), (lon_min, lat_min),
    ))


class ExporterCachePublicTests(TestCase):
    def setUp(self):
        self.risque = Risque.objects.create(
            code="PAL", libelle_fr="Paludisme", libelle_en="Malaria",
            nature_du_risque_fr="Transmission par moustique.", nature_du_risque_en="Mosquito-borne.",
            recommandation_fr="<p>Protégez-vous.</p>", recommandation_en="<p>Protect yourself.</p>",
            couleur_legende="rgb(255,0,0)",
        )
        self.zone = Zone.objects.create(source_id=1, nom="Zone A", geom=MultiPolygon(rect(9, 9, 11, 11)))
        self.endemie = Endemie.objects.create(zone=self.zone, risque=self.risque)

        dossier = tempfile.TemporaryDirectory()
        self.addCleanup(dossier.cleanup)
        self.chemin = Path(dossier.name) / "sous-dossier" / "cache.json"

    def _exporter(self):
        sortie = StringIO()
        call_command("exporter_cache_public", sortie=str(self.chemin), stdout=sortie)
        return sortie.getvalue()

    def test_ecrit_le_meme_contenu_que_le_cache_des_telephones(self):
        self._exporter()
        exporte = json.loads(self.chemin.read_text(encoding="utf-8"))
        attendu = json.loads(json.dumps(construire_cache()))
        self.assertEqual(exporte["version"], attendu["version"])
        for cle in ("format", "risques", "modulations", "conseils", "geometries", "endemies"):
            self.assertEqual(exporte[cle], attendu[cle], cle)

    def test_ne_contient_que_les_cles_publiques(self):
        self._exporter()
        exporte = json.loads(self.chemin.read_text(encoding="utf-8"))
        self.assertEqual(set(exporte), CLES_PUBLIQUES)

    def test_cree_les_dossiers_et_ne_laisse_pas_de_fichier_temporaire(self):
        self._exporter()
        self.assertTrue(self.chemin.exists())
        self.assertFalse(self.chemin.with_name(self.chemin.name + ".tmp").exists())

    def test_les_accents_sont_conserves(self):
        self._exporter()
        self.assertIn("Protégez-vous", self.chemin.read_text(encoding="utf-8"))

    def test_remplace_un_ancien_export(self):
        self.chemin.parent.mkdir(parents=True)
        self.chemin.write_text("ancien contenu", encoding="utf-8")
        self._exporter()
        self.assertEqual(json.loads(self.chemin.read_text(encoding="utf-8"))["format"], 2)

    def test_un_cache_vide_echoue_sans_ecraser_l_export_existant(self):
        self.chemin.parent.mkdir(parents=True)
        self.chemin.write_text("export valide", encoding="utf-8")
        Endemie.objects.all().delete()
        with self.assertRaises(CommandError):
            self._exporter()
        self.assertEqual(self.chemin.read_text(encoding="utf-8"), "export valide")

    def test_les_zones_sans_geometrie_ne_sont_pas_exportees(self):
        zone_pays = Zone.objects.create(source_id=2, nom="zone_XX", geom=None)
        Endemie.objects.create(zone=zone_pays, risque=self.risque)
        self._exporter()
        exporte = json.loads(self.chemin.read_text(encoding="utf-8"))
        self.assertEqual([e["zone_nom"] for e in exporte["endemies"]], ["Zone A"])

    @override_settings(BASE_DIR=Path("/tmp/depot-saintex"))
    def test_chemin_par_defaut(self):
        self.assertEqual(chemin_par_defaut(), Path("/tmp/depot-saintex/site-voyage/donnees/cache.json"))

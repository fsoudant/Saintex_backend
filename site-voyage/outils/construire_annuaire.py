#!/usr/bin/env python3
"""Construit l'annuaire embarqué du site pré-voyage : `site-voyage/donnees/annuaire.json`.

Source : Natural Earth 1:10m (domaine public), version figée ci-dessous.
  - lieux peuplés (ne_10m_populated_places) : ~7 300 villes, noms français et anglais, population ;
  - pays (ne_10m_admin_0_countries) : noms français et anglais, codes.

Sans dépendance (bibliothèque standard uniquement). Usage, depuis `site-voyage/` :

    python3 outils/construire_annuaire.py

Format de sortie (tableaux compacts, décodés par src/annuaire.ts) :
  pays  : [a3, iso2, nom_fr, nom_en, [alias...]]
  lieux : [nom_fr, nom_en, nom, a3, region, lat, lon, population, capitale(0/1)]
"""
import json
import ssl
import sys
import urllib.error
import urllib.request
from pathlib import Path

VERSION = "v5.1.2"
BASE = f"https://raw.githubusercontent.com/nvkelso/natural-earth-vector/{VERSION}/geojson/"
SORTIE = Path(__file__).resolve().parent.parent / "donnees" / "annuaire.json"

# Alias courants (abréviations, anciennes appellations, entités du Royaume-Uni qui ne sont pas des
# pays dans Natural Earth). Commodité de saisie, volontairement non exhaustive.
ALIAS_PAYS = {
    "USA": ["USA", "US", "États-Unis d'Amérique", "Etats-Unis"],
    "GBR": ["UK", "Grande-Bretagne", "Great Britain", "Angleterre", "England", "Écosse", "Scotland",
            "Pays de Galles", "Wales", "Irlande du Nord", "Northern Ireland"],
    "COD": ["RDC", "Congo-Kinshasa", "DR Congo"],
    "COG": ["Congo-Brazzaville"],
    "CIV": ["Cote d'Ivoire", "Ivory Coast"],
    "CZE": ["Tchéquie", "République tchèque", "Czech Republic"],
    "MMR": ["Birmanie", "Burma", "Myanmar"],
    "SWZ": ["Swaziland", "Eswatini"],
    "TLS": ["Timor oriental", "Timor-Leste"],
    "ARE": ["EAU", "UAE", "Émirats arabes unis"],
    "KOR": ["Corée du Sud", "South Korea"],
    "PRK": ["Corée du Nord", "North Korea"],
    "RUS": ["Russie", "Russian Federation"],
    "MKD": ["Macédoine", "Macédoine du Nord", "North Macedonia"],
    "VAT": ["Vatican", "Saint-Siège"],
}


MESSAGE_SSL = (
    "Certificats SSL introuvables pour ce Python (fréquent avec Python installé depuis python.org sous macOS).\n"
    "Corrigez avec : open \"/Applications/Python 3.13/Install Certificates.command\" "
    "(adapter le numéro de version),\n"
    "ou : python3 -m pip install certifi, puis relancez."
)


def est_erreur_ssl(erreur):
    return isinstance(erreur, urllib.error.URLError) and isinstance(erreur.reason, ssl.SSLCertVerificationError)


def ouvrir(url):
    """Ouvre l'URL avec les certificats du système ; en cas d'échec SSL, réessaie avec ceux de `certifi`."""
    try:
        return urllib.request.urlopen(url, timeout=300)
    except urllib.error.URLError as erreur:
        if not est_erreur_ssl(erreur):
            raise
    try:
        import certifi
    except ImportError:
        sys.exit(MESSAGE_SSL)
    try:
        contexte = ssl.create_default_context(cafile=certifi.where())
        return urllib.request.urlopen(url, timeout=300, context=contexte)
    except urllib.error.URLError as erreur:
        if est_erreur_ssl(erreur):
            sys.exit(MESSAGE_SSL)
        raise


def telecharger(nom):
    print(f"Téléchargement de {nom} ({VERSION})...", file=sys.stderr)
    with ouvrir(BASE + nom + ".geojson") as reponse:
        return json.load(reponse)["features"]


def texte(valeur):
    return valeur.strip() if isinstance(valeur, str) else ""


def main():
    pays = []
    a3_vus = set()
    for f in telecharger("ne_10m_admin_0_countries"):
        p = f["properties"]
        a3 = texte(p.get("ADM0_A3"))
        if not a3 or a3 in a3_vus:
            continue
        a3_vus.add(a3)
        iso2 = texte(p.get("ISO_A2_EH")) or texte(p.get("ISO_A2"))
        iso2 = "" if iso2 == "-99" else iso2
        fr = texte(p.get("NAME_FR")) or texte(p.get("NAME"))
        en = texte(p.get("NAME_EN")) or texte(p.get("NAME"))
        alias = {texte(p.get("NAME")), texte(p.get("NAME_LONG"))} | set(ALIAS_PAYS.get(a3, []))
        alias -= {fr, en, ""}
        pays.append([a3, iso2, fr, en, sorted(alias)])
    pays.sort(key=lambda x: x[0])

    lieux = []
    for f in telecharger("ne_10m_populated_places"):
        p = f["properties"]
        nom = texte(p.get("NAME"))
        lat, lon = p.get("LATITUDE"), p.get("LONGITUDE")
        a3 = texte(p.get("ADM0_A3"))
        if not nom or lat is None or lon is None or not a3:
            continue
        lieux.append([
            texte(p.get("NAME_FR")) or nom,
            texte(p.get("NAME_EN")) or nom,
            nom,
            a3,
            texte(p.get("ADM1NAME")),
            round(float(lat), 4),
            round(float(lon), 4),
            int(p.get("POP_MAX") or 0),
            1 if p.get("ADM0CAP") == 1 else 0,
        ])
    lieux.sort(key=lambda x: (-x[7], x[2], x[3]))

    annuaire = {
        "format": 1,
        "source": f"Natural Earth 1:10m {VERSION} (domaine public)",
        "pays": pays,
        "lieux": lieux,
    }
    SORTIE.parent.mkdir(parents=True, exist_ok=True)
    with open(SORTIE, "w", encoding="utf-8") as fichier:
        json.dump(annuaire, fichier, ensure_ascii=False, separators=(",", ":"))
    taille = SORTIE.stat().st_size
    print(f"{len(pays)} pays, {len(lieux)} lieux -> {SORTIE} ({taille / 1024:.0f} Ko)", file=sys.stderr)


if __name__ == "__main__":
    main()

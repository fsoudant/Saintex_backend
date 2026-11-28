import { Capacitor } from '@capacitor/core';
import type { GeometrieCache } from './types';

// Croquis d'une zone à risque et lien vers l'application de cartes du téléphone.
//
// Le croquis est un dessin vectoriel (SVG) tracé à partir du contour que le serveur transmet
// dans le cache : il fonctionne HORS CONNEXION et sans service externe. Il n'a pas de fond de
// carte (ni côtes, ni routes) ; pour la vraie carte, le lien ouvre l'application du système :
// Plans (Apple) sur iOS, l'application de cartes par défaut sur Android (schéma `geo:`), et
// OpenStreetMap dans un simple navigateur (développement). C'est une action volontaire de
// l'utilisateur : Saintex n'envoie ni ne mémorise aucune position.
const LARGEUR = 320;
const HAUTEUR = 240;
const MARGE = 20;
const BANDE_ECHELLE = 22; // bas du dessin, réservé à l'échelle
const KM_PAR_DEGRE = 111.32;
const LONGUEURS_ECHELLE_KM = [0.1, 0.2, 0.5, 1, 2, 5, 10, 20, 50, 100, 200, 500, 1000, 2000, 5000];
const COULEUR_VALIDE = /^#[0-9a-fA-F]{3,8}$/;

type Point = [number, number]; // [longitude, latitude]

export interface Croquis {
  svg: string;
  centre: { lat: number; lon: number };
  etendue: { lat: number; lon: number }; // en degrés
}

// Anneaux (extérieurs et trous) de la géométrie. Une zone à cheval sur l'antiméridien est
// transmise découpée en deux parties collées à ±180° (cf. risks/cache.py) : pour la dessiner
// d'un seul tenant, on ramène les longitudes négatives de l'autre côté (+360).
function anneauxRecolles(geometrie: GeometrieCache): Point[][] {
  const anneaux: Point[][] = [];
  let minLon = Infinity;
  let maxLon = -Infinity;
  for (const polygone of geometrie.coordinates) {
    for (const anneau of polygone) {
      const points: Point[] = [];
      for (const p of anneau) {
        points.push([p[0], p[1]]);
        if (p[0] < minLon) minLon = p[0];
        if (p[0] > maxLon) maxLon = p[0];
      }
      if (points.length >= 3) anneaux.push(points);
    }
  }
  if (maxLon - minLon > 180) {
    for (const anneau of anneaux) {
      for (const point of anneau) {
        if (point[0] < 0) point[0] += 360;
      }
    }
  }
  return anneaux;
}

function libelleLongueur(km: number): string {
  return km < 1 ? `${Math.round(km * 1000)} m` : `${km} km`;
}

// Dessine la zone (aux couleurs de son risque) avec une échelle et l'indication du nord.
// Projection plane (longitudes comprimées par le cosinus de la latitude) : fidèle pour des
// zones de quelques dizaines à quelques milliers de km, sans prétention cartographique.
export function dessinerZone(geometrie: GeometrieCache, couleur: string | null): Croquis | null {
  const anneaux = anneauxRecolles(geometrie);
  if (anneaux.length === 0) return null;

  let minLon = Infinity;
  let maxLon = -Infinity;
  let minLat = Infinity;
  let maxLat = -Infinity;
  for (const anneau of anneaux) {
    for (const [lon, lat] of anneau) {
      if (lon < minLon) minLon = lon;
      if (lon > maxLon) maxLon = lon;
      if (lat < minLat) minLat = lat;
      if (lat > maxLat) maxLat = lat;
    }
  }

  const latCentre = (minLat + maxLat) / 2;
  const kx = Math.cos((latCentre * Math.PI) / 180);
  const largeur = Math.max((maxLon - minLon) * kx, 1e-6);
  const hauteur = Math.max(maxLat - minLat, 1e-6);
  const zoneL = LARGEUR - 2 * MARGE;
  const zoneH = HAUTEUR - 2 * MARGE - BANDE_ECHELLE;
  const echelle = Math.min(zoneL / largeur, zoneH / hauteur); // pixels par degré de latitude
  const decalX = MARGE + (zoneL - largeur * echelle) / 2;
  const decalY = MARGE + (zoneH - hauteur * echelle) / 2;

  const chemin = anneaux
    .map((anneau) => {
      let trace = '';
      let dernier = '';
      anneau.forEach(([lon, lat], i) => {
        const x = decalX + (lon - minLon) * kx * echelle;
        const y = decalY + (maxLat - lat) * echelle;
        const point = `${x.toFixed(1)} ${y.toFixed(1)}`;
        if (point === dernier) return; // points confondus à ce niveau de détail
        trace += `${i === 0 ? 'M' : 'L'}${point}`;
        dernier = point;
      });
      return `${trace}Z`;
    })
    .join('');

  // Échelle : la plus grande longueur « ronde » qui tient dans 40 % de la largeur du dessin.
  const pxParKm = echelle / KM_PAR_DEGRE;
  const cible = 0.4 * zoneL;
  let longueurKm = LONGUEURS_ECHELLE_KM[0];
  for (const km of LONGUEURS_ECHELLE_KM) {
    if (km * pxParKm <= cible) longueurKm = km;
  }
  const barre = longueurKm * pxParKm;
  const yBarre = HAUTEUR - 10;

  const style = couleur && COULEUR_VALIDE.test(couleur) ? ` style="--zone: ${couleur}"` : '';
  const svg =
    `<svg xmlns="http://www.w3.org/2000/svg" viewBox="0 0 ${LARGEUR} ${HAUTEUR}" role="img" aria-label="Croquis de la zone"${style}>` +
    `<path class="carte-zone" d="${chemin}"/>` +
    `<path class="carte-trait" d="M${MARGE} ${yBarre - 4}V${yBarre}H${(MARGE + barre).toFixed(1)}V${yBarre - 4}"/>` +
    `<text class="carte-texte" x="${(MARGE + barre + 6).toFixed(1)}" y="${yBarre}">${libelleLongueur(longueurKm)}</text>` +
    `<text class="carte-texte" x="${LARGEUR - MARGE}" y="${MARGE - 6}" text-anchor="end">N ↑</text>` +
    `</svg>`;

  const lonCentre = (minLon + maxLon) / 2;
  return {
    svg,
    centre: { lat: latCentre, lon: lonCentre > 180 ? lonCentre - 360 : lonCentre },
    etendue: { lat: maxLat - minLat, lon: maxLon - minLon },
  };
}

// Niveau de zoom (échelle des tuiles web, 0 = monde entier) qui montre toute la zone.
function zoomPour(etendue: Croquis['etendue']): number {
  const degres = Math.max(etendue.lon, etendue.lat * 2, 0.0005);
  return Math.max(2, Math.min(16, Math.round(Math.log2(360 / degres)) - 1));
}

export interface LienCartes {
  href: string;
  libelle: string;
}

// Lien vers l'application de cartes du système, centrée sur la zone. Dans la coque Capacitor, un
// lien web hors de l'appli s'ouvre dans l'application du système (Plans pour maps.apple.com) et
// un lien `geo:` déclenche l'intention Android correspondante : l'appli Saintex reste ouverte.
export function lienCartes(nom: string, croquis: Croquis, fr: boolean): LienCartes {
  const la = croquis.centre.lat.toFixed(5);
  const lo = croquis.centre.lon.toFixed(5);
  const q = encodeURIComponent(nom);
  switch (Capacitor.getPlatform()) {
    case 'ios': {
      const spnLat = Math.max(croquis.etendue.lat * 1.4, 0.005).toFixed(4);
      const spnLon = Math.max(croquis.etendue.lon * 1.4, 0.005).toFixed(4);
      return {
        href: `https://maps.apple.com/?ll=${la},${lo}&q=${q}&spn=${spnLat},${spnLon}`,
        libelle: fr ? 'Ouvrir dans Plans' : 'Open in Maps',
      };
    }
    case 'android':
      return {
        href: `geo:${la},${lo}?q=${la},${lo}(${q})&z=${zoomPour(croquis.etendue)}`,
        libelle: fr ? "Ouvrir dans l'application de cartes" : 'Open in your maps app',
      };
    default:
      return {
        href: `https://www.openstreetmap.org/?mlat=${la}&mlon=${lo}#map=${zoomPour(croquis.etendue)}/${la}/${lo}`,
        libelle: fr ? 'Ouvrir sur OpenStreetMap' : 'Open on OpenStreetMap',
      };
  }
}

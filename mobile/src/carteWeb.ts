import * as L from 'leaflet';
import 'leaflet/dist/leaflet.css';
import { recollerAntimeridien } from './antimeridien';
import type { GeometrieCache } from './types';

// Carte OpenStreetMap avec le contour de la zone à risque par-dessus (écran d'une zone).
//
// Le contour vient du cache (donc de l'admin) ; seul le fond de carte demande le réseau. Sans connexion,
// l'écran retombe sur le croquis vectoriel de carte.ts.
//
// À REVOIR POUR LA PRODUCTION : le serveur de tuiles d'openstreetmap.org est destiné à un usage
// modéré (politique d'usage des tuiles OSM : identification de l'appli, pas de téléchargement en
// masse, pas de garantie de service). Pour une appli publiée, prendre un fournisseur de tuiles
// (clé d'API, forfait gratuit) en ne changeant que l'adresse ci-dessous. Chaque affichage de carte
// révèle à ce fournisseur la région consultée : à traiter dans l'analyse d'impact (spec §9).
const TUILES = 'https://tile.openstreetmap.org/{z}/{x}/{y}.png';
const ATTRIBUTION = '© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a>';
const COULEUR_VALIDE = /^#[0-9a-fA-F]{3,8}$/;

let carteCourante: L.Map | null = null;

// Une zone à cheval sur l'antiméridien est transmise découpée en deux parties collées à ±180°
// (cf. risks/cache.py) : on décale de +360 la partie collée à -180° (cf. antimeridien.ts), que Leaflet sait tracer.

// Affiche la zone dans `conteneur`, qui doit être VISIBLE (sinon Leaflet ne peut pas mesurer sa taille).
export function afficherCarteWeb(conteneur: HTMLElement, geometrie: GeometrieCache, couleur: string | null): void {
  detruireCarteWeb();
  const carte = L.map(conteneur, { worldCopyJump: true });
  carte.attributionControl.setPrefix(false);
  L.tileLayer(TUILES, { maxZoom: 19, attribution: ATTRIBUTION }).addTo(carte);

  const teinte = couleur && COULEUR_VALIDE.test(couleur) ? couleur : '#d94242';
  const contour = L.geoJSON(
    { type: 'MultiPolygon', coordinates: recollerAntimeridien(geometrie.coordinates) } as GeoJSON.MultiPolygon,
    { style: { color: teinte, weight: 2, fillColor: teinte, fillOpacity: 0.3 } },
  ).addTo(carte);

  carte.fitBounds(contour.getBounds(), { padding: [24, 24], maxZoom: 14 });
  carteCourante = carte;
  // L'écran vient d'être affiché : Leaflet doit relire la taille réelle de son conteneur.
  window.setTimeout(() => carte.invalidateSize(), 150);
}

export function detruireCarteWeb(): void {
  carteCourante?.remove();
  carteCourante = null;
}

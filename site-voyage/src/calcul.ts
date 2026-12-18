// Calcul des risques d'une destination pour une PÉRIODE de voyage (site pré-voyage Saintex).
//
// C'est la même logique que la détection de l'appli (référence Python
// `risks.cache.endemies_actives_dans_cache`, modules Swift et Kotlin), étendue d'un INSTANT à une
// PÉRIODE [du, au] :
//   - dans la géométrie : à l'intérieur OU sur le bord ; un point dans un trou est dehors ; test
//     planaire sur [lon, lat], sans recomposition de l'antiméridien (le cache le fournit découpé) ;
//   - validité : l'intervalle [valide_du, valide_au] recoupe la période (bornes incluses, null = sans
//     limite) ;
//   - saison : au moins un des mois (UTC) touchés par la période est dans la saison de la
//     modulation (debut > fin = à cheval sur le nouvel an) ; sans saison = toute l'année ;
//   - une période [t, t] se réduit à la règle de l'appli : tests_partages/detection_cache.json la
//     rejoue (tests/calcul.test.ts).
//
// Une endémie dont la géométrie couvre le point mais que la période exclut n'est PAS perdue : elle
// est renvoyée à part (`horsPeriode`), avec la raison, pour pouvoir être signalée au voyageur.
// Masquer un risque « hors saison » serait moins sûr que de le montrer : les saisons sont des
// approximations médicales.

export interface CacheSaison {
  debut: number;
  fin: number;
}

export interface CacheModulation {
  fr: string;
  en: string;
  saison: CacheSaison | null;
}

export interface CacheGeometrie {
  type: string;
  coordinates: number[][][][];
}

export interface CacheEndemie {
  id: number;
  zone_id: number;
  zone_nom: string;
  risque: string;
  modulation: string | null;
  geometrie: string;
  valide_du: string | null;
  valide_au: string | null;
}

// Seuls les champs utiles au calcul sont typés ; le cache en porte d'autres (risques, conseils...).
export interface CacheVoyage {
  version: string;
  endemies: CacheEndemie[];
  geometries: Record<string, CacheGeometrie>;
  modulations: Record<string, CacheModulation>;
}

export interface Periode {
  du: Date;
  au: Date;
}

export type RaisonHorsPeriode = 'validite' | 'saison';

/** Rayon (km) de la zone « à proximité » : un voyageur fait des excursions autour de sa ville. */
export const RAYON_PROXIMITE_KM = 50;

export interface Resultat {
  /** Endémies dont la géométrie couvre le point ET actives pendant la période, par id croissant. */
  pendantSejour: CacheEndemie[];
  /** Endémies dont la géométrie couvre le point mais que la période exclut, avec la raison. */
  horsPeriode: { endemie: CacheEndemie; raisons: RaisonHorsPeriode[] }[];
}

export interface Proche {
  endemie: CacheEndemie;
  /** Plus petit rayon d'échantillonnage (km) où la zone a été trouvée : la zone est à cette distance au plus. */
  jusquaKm: number;
}

export interface ResultatAvecProximite extends Resultat {
  /** Endémies actives pendant la période qui ne couvrent PAS la ville mais une zone voisine, par id croissant. */
  aProximite: Proche[];
}

// ---------------------------------------------------------------------------------------------
// Période
// ---------------------------------------------------------------------------------------------

/** Période par défaut : de la date du jour à la même date un an plus tard, jours inclus (UTC). */
export function periodeParDefaut(maintenant: Date): Periode {
  const du = debutDeJourUTC(maintenant);
  const plusUnAn = new Date(du.getTime());
  plusUnAn.setUTCFullYear(plusUnAn.getUTCFullYear() + 1);
  return { du, au: finDeJourUTC(plusUnAn) };
}

/** Période depuis deux dates `AAAA-MM-JJ` (les deux jours sont inclus). Lève une erreur si invalide. */
export function periodeDepuisDates(du: string, au: string): Periode {
  const debut = lireDateJour(du);
  const fin = lireDateJour(au);
  if (debut === null || fin === null) throw new Error('Date invalide (format attendu : AAAA-MM-JJ)');
  if (debut.getTime() > fin.getTime()) throw new Error('La date de retour précède la date de départ');
  return { du: debutDeJourUTC(debut), au: finDeJourUTC(fin) };
}

function lireDateJour(texte: string): Date | null {
  const m = /^(\d{4})-(\d{2})-(\d{2})$/.exec(texte);
  if (!m) return null;
  const date = new Date(Date.UTC(Number(m[1]), Number(m[2]) - 1, Number(m[3])));
  // Refuse les dates qui « débordent » (30 février...).
  if (date.getUTCFullYear() !== Number(m[1]) || date.getUTCMonth() !== Number(m[2]) - 1 || date.getUTCDate() !== Number(m[3])) {
    return null;
  }
  return date;
}

function debutDeJourUTC(date: Date): Date {
  return new Date(Date.UTC(date.getUTCFullYear(), date.getUTCMonth(), date.getUTCDate()));
}

function finDeJourUTC(date: Date): Date {
  return new Date(Date.UTC(date.getUTCFullYear(), date.getUTCMonth(), date.getUTCDate(), 23, 59, 59, 999));
}

/** Mois (1-12, UTC) touchés par la période. Une période de 12 mois ou plus les couvre tous. */
export function moisCouverts(periode: Periode): Set<number> {
  const du = periode.du;
  const au = periode.au;
  const nombre = (au.getUTCFullYear() - du.getUTCFullYear()) * 12 + (au.getUTCMonth() - du.getUTCMonth()) + 1;
  const mois = new Set<number>();
  if (nombre >= 12) {
    for (let m = 1; m <= 12; m++) mois.add(m);
    return mois;
  }
  for (let i = 0; i < nombre; i++) mois.add(((du.getUTCMonth() + i) % 12) + 1);
  return mois;
}

function saisonRecoupe(saison: CacheSaison, mois: Set<number>): boolean {
  for (const m of mois) {
    const dedans = saison.debut <= saison.fin ? m >= saison.debut && m <= saison.fin : m >= saison.debut || m <= saison.fin;
    if (dedans) return true;
  }
  return false;
}

// Une date illisible est traitée comme « sans limite » : mieux vaut un risque de trop qu'un risque manqué.
function instant(texte: string | null): number | null {
  if (texte === null) return null;
  const t = Date.parse(texte);
  return Number.isNaN(t) ? null : t;
}

// ---------------------------------------------------------------------------------------------
// Géométrie (port de Detection.swift : même arithmétique, mêmes cas « bord »)
// ---------------------------------------------------------------------------------------------

type Point = [number, number];

interface GeometriePreparee {
  polygones: Point[][][]; // polygones > anneaux (le premier est l'extérieur) > points
  minX: number;
  minY: number;
  maxX: number;
  maxY: number;
}

function preparer(source: CacheGeometrie): GeometriePreparee | null {
  const polygones: Point[][][] = [];
  let minX = Infinity;
  let minY = Infinity;
  let maxX = -Infinity;
  let maxY = -Infinity;
  for (const polygone of source.coordinates) {
    const anneaux: Point[][] = [];
    for (const anneau of polygone) {
      const points: Point[] = [];
      for (const c of anneau) if (c.length >= 2) points.push([c[0], c[1]]);
      if (points.length >= 3) anneaux.push(points);
    }
    if (anneaux.length === 0) continue;
    // Seul l'anneau extérieur définit l'emprise.
    for (const [x, y] of anneaux[0]) {
      if (x < minX) minX = x;
      if (x > maxX) maxX = x;
      if (y < minY) minY = y;
      if (y > maxY) maxY = y;
    }
    polygones.push(anneaux);
  }
  return polygones.length === 0 ? null : { polygones, minX, minY, maxX, maxY };
}

function couvre(g: GeometriePreparee, x: number, y: number): boolean {
  if (x < g.minX || x > g.maxX || y < g.minY || y > g.maxY) return false;
  return g.polygones.some((polygone) => polygoneCouvre(polygone, x, y));
}

function polygoneCouvre(anneaux: Point[][], x: number, y: number): boolean {
  // Sur le bord (extérieur ou d'un trou) : couvert, comme `covers`.
  if (anneaux.some((anneau) => surLeBord(anneau, x, y))) return true;
  if (!contient(anneaux[0], x, y)) return false;
  for (let i = 1; i < anneaux.length; i++) if (contient(anneaux[i], x, y)) return false;
  return true;
}

// Nombre de croisements (pair/impair) : intérieur strict ; le bord est traité à part.
function contient(anneau: Point[], x: number, y: number): boolean {
  let dedans = false;
  let j = anneau.length - 1;
  for (let i = 0; i < anneau.length; i++) {
    const [xi, yi] = anneau[i];
    const [xj, yj] = anneau[j];
    if (yi > y !== yj > y && x < ((xj - xi) * (y - yi)) / (yj - yi) + xi) dedans = !dedans;
    j = i;
  }
  return dedans;
}

// Le point est-il sur un segment de l'anneau ? Même tolérance minuscule que les modules natifs.
function surLeBord(anneau: Point[], x: number, y: number): boolean {
  const epsilon = 1e-12;
  let j = anneau.length - 1;
  for (let i = 0; i < anneau.length; i++) {
    const [ax, ay] = anneau[j];
    const [bx, by] = anneau[i];
    j = i;
    const produit = (bx - ax) * (y - ay) - (by - ay) * (x - ax);
    if (Math.abs(produit) > epsilon) continue;
    if (
      x >= Math.min(ax, bx) - epsilon &&
      x <= Math.max(ax, bx) + epsilon &&
      y >= Math.min(ay, by) - epsilon &&
      y <= Math.max(ay, by) + epsilon
    ) {
      return true;
    }
  }
  return false;
}

// ---------------------------------------------------------------------------------------------
// Proximité
// ---------------------------------------------------------------------------------------------

const RAYON_TERRE_KM = 6371.0088;
const CAPS_ECHANTILLONNES = 24; // un point tous les 15° de cap

/** Point à `km` kilomètres de (`lon`, `lat`) dans la direction `capDegres` (0 = nord, 90 = est), sur la sphère. */
export function pointADistance(lon: number, lat: number, km: number, capDegres: number): [number, number] {
  const delta = km / RAYON_TERRE_KM;
  const cap = (capDegres * Math.PI) / 180;
  const phi1 = (lat * Math.PI) / 180;
  const lambda1 = (lon * Math.PI) / 180;
  const phi2 = Math.asin(Math.sin(phi1) * Math.cos(delta) + Math.cos(phi1) * Math.sin(delta) * Math.cos(cap));
  const lambda2 =
    lambda1 +
    Math.atan2(Math.sin(cap) * Math.sin(delta) * Math.cos(phi1), Math.cos(delta) - Math.sin(phi1) * Math.sin(phi2));
  // Ramène la longitude dans [-180, 180] (le cache est découpé à l'antiméridien).
  const longitude = ((((lambda2 * 180) / Math.PI + 180) % 360) + 360) % 360 - 180;
  return [longitude, (phi2 * 180) / Math.PI];
}

// ---------------------------------------------------------------------------------------------
// Évaluation
// ---------------------------------------------------------------------------------------------

/** Évaluateur préparé une fois par cache (emprises des géométries calculées au chargement). */
export class EvaluateurVoyage {
  private readonly cache: CacheVoyage;
  private readonly geometries = new Map<string, GeometriePreparee>();

  constructor(cache: CacheVoyage) {
    this.cache = cache;
    for (const [cle, source] of Object.entries(cache.geometries)) {
      const geometrie = preparer(source);
      if (geometrie) this.geometries.set(cle, geometrie);
    }
  }

  /** Risques à (`lon`, `lat`) pour une période : actifs pendant le séjour, et présents mais hors période. */
  evaluer(lon: number, lat: number, periode: Periode): Resultat {
    const mois = moisCouverts(periode);
    const du = periode.du.getTime();
    const au = periode.au.getTime();
    const pendantSejour: CacheEndemie[] = [];
    const horsPeriode: Resultat['horsPeriode'] = [];

    for (const endemie of this.cache.endemies) {
      const geometrie = this.geometries.get(endemie.geometrie);
      if (!geometrie || !couvre(geometrie, lon, lat)) continue;

      const raisons: RaisonHorsPeriode[] = [];
      const valideDu = instant(endemie.valide_du);
      const valideAu = instant(endemie.valide_au);
      if ((valideDu !== null && valideDu > au) || (valideAu !== null && valideAu < du)) raisons.push('validite');
      const saison = endemie.modulation !== null ? this.cache.modulations[endemie.modulation]?.saison : null;
      if (saison && !saisonRecoupe(saison, mois)) raisons.push('saison');

      if (raisons.length === 0) pendantSejour.push(endemie);
      else horsPeriode.push({ endemie, raisons });
    }

    pendantSejour.sort((a, b) => a.id - b.id);
    horsPeriode.sort((a, b) => a.endemie.id - b.endemie.id);
    return { pendantSejour, horsPeriode };
  }

  /**
   * Comme `evaluer`, avec en plus les zones VOISINES : on échantillonne des points sur deux cercles
   * (rayon/2 et rayon) autour de la ville, tous les 15° de cap, et on retient les endémies actives
   * pendant la période qui n'atteignent pas la ville elle-même. C'est une approximation : une zone
   * plus étroite que l'écart entre deux points (environ 13 km à 50 km) peut passer entre les mailles.
   */
  evaluerAvecProximite(lon: number, lat: number, periode: Periode, rayonKm: number = RAYON_PROXIMITE_KM): ResultatAvecProximite {
    const base = this.evaluer(lon, lat, periode);
    const connus = new Set(base.pendantSejour.map((e) => e.id));
    const proches = new Map<number, Proche>();
    for (const km of [rayonKm / 2, rayonKm]) {
      for (let i = 0; i < CAPS_ECHANTILLONNES; i++) {
        const [plon, plat] = pointADistance(lon, lat, km, (360 / CAPS_ECHANTILLONNES) * i);
        for (const endemie of this.evaluer(plon, plat, periode).pendantSejour) {
          if (!connus.has(endemie.id) && !proches.has(endemie.id)) proches.set(endemie.id, { endemie, jusquaKm: km });
        }
      }
    }
    const aProximite = [...proches.values()].sort((a, b) => a.endemie.id - b.endemie.id);
    return { ...base, aProximite };
  }
}

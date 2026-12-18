// Tests du calcul des risques d'une destination pour une période (src/calcul.ts) : `npm test`.
// Lancés par le test runner intégré de Node (>= 22.6), sans dépendance supplémentaire.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import {
  EvaluateurVoyage,
  moisCouverts,
  periodeDepuisDates,
  periodeParDefaut,
  pointADistance,
  RAYON_PROXIMITE_KM,
  type CacheVoyage,
} from '../src/calcul.ts';

interface Cas {
  nom: string;
  lon: number;
  lat: number;
  instant: string;
  attendu: number[];
  bord?: boolean;
}

const vecteurs = JSON.parse(
  readFileSync(new URL('../../tests_partages/detection_cache.json', import.meta.url), 'utf-8'),
) as { cache: CacheVoyage; cas: Cas[] };

const evaluateur = new EvaluateurVoyage(vecteurs.cache);

function cas(nom: string): Cas {
  const trouve = vecteurs.cas.find((c) => c.nom === nom);
  assert.ok(trouve, `cas introuvable dans le jeu partagé : ${nom}`);
  return trouve;
}

const ids = (liste: { id: number }[]) => liste.map((e) => e.id);

// ---------------------------------------------------------------------------------------------
// Cohérence avec l'appli : une période réduite à un instant doit donner EXACTEMENT les résultats
// de la détection (référence Python, Swift, Kotlin) sur le jeu de test partagé.
// ---------------------------------------------------------------------------------------------
for (const c of vecteurs.cas) {
  test(`jeu partagé — ${c.nom}`, () => {
    const t = new Date(c.instant);
    const resultat = evaluateur.evaluer(c.lon, c.lat, { du: t, au: t });
    assert.deepEqual(ids(resultat.pendantSejour), c.attendu);
  });
}

// ---------------------------------------------------------------------------------------------
// Périodes
// ---------------------------------------------------------------------------------------------
test('période par défaut : de la date du jour à la même date un an plus tard, jours inclus', () => {
  const p = periodeParDefaut(new Date('2026-12-17T15:42:00Z'));
  assert.equal(p.du.toISOString(), '2026-12-17T00:00:00.000Z');
  assert.equal(p.au.toISOString(), '2027-12-17T23:59:59.999Z');
});

test('période depuis des dates : les deux jours sont inclus', () => {
  const p = periodeDepuisDates('2026-07-01', '2026-07-14');
  assert.equal(p.du.toISOString(), '2026-07-01T00:00:00.000Z');
  assert.equal(p.au.toISOString(), '2026-07-14T23:59:59.999Z');
});

test('période invalide : format, date inexistante, retour avant départ', () => {
  assert.throws(() => periodeDepuisDates('01/07/2026', '2026-07-14'), /Date invalide/);
  assert.throws(() => periodeDepuisDates('2026-02-30', '2026-03-05'), /Date invalide/);
  assert.throws(() => periodeDepuisDates('2026-07-14', '2026-07-01'), /précède/);
});

test('mois couverts : séjour court, à cheval sur le nouvel an, et 12 mois ou plus', () => {
  assert.deepEqual([...moisCouverts(periodeDepuisDates('2026-06-15', '2026-07-02'))].sort((a, b) => a - b), [6, 7]);
  assert.deepEqual([...moisCouverts(periodeDepuisDates('2026-12-20', '2027-01-05'))].sort((a, b) => a - b), [1, 12]);
  assert.equal(moisCouverts(periodeParDefaut(new Date('2026-12-17T00:00:00Z'))).size, 12);
});

// ---------------------------------------------------------------------------------------------
// Saison (z4 : novembre à février, à cheval sur le nouvel an)
// ---------------------------------------------------------------------------------------------
const z4 = cas('z4 : branche haute du L, en saison');

test('saison : un séjour entièrement hors saison range le risque dans « hors période »', () => {
  const r = evaluateur.evaluer(z4.lon, z4.lat, periodeDepuisDates('2026-06-01', '2026-06-30'));
  assert.deepEqual(ids(r.pendantSejour), z4.attendu.filter((id) => id !== 4));
  const hors = r.horsPeriode.find((h) => h.endemie.id === 4);
  assert.ok(hors);
  assert.deepEqual(hors.raisons, ['saison']);
});

test('saison à cheval sur le nouvel an : un séjour de mi-décembre à mi-janvier est en saison', () => {
  const r = evaluateur.evaluer(z4.lon, z4.lat, periodeDepuisDates('2026-12-15', '2027-01-10'));
  assert.ok(ids(r.pendantSejour).includes(4));
});

test('saison : un séjour qui ne fait que toucher la saison est en saison', () => {
  // Février est le dernier mois de la saison ; le séjour commence le 28 février.
  const r = evaluateur.evaluer(z4.lon, z4.lat, periodeDepuisDates('2027-02-28', '2027-03-10'));
  assert.ok(ids(r.pendantSejour).includes(4));
});

test('saison : une période d\'un an ou plus couvre toutes les saisons', () => {
  const r = evaluateur.evaluer(z4.lon, z4.lat, periodeParDefaut(new Date('2026-06-01T00:00:00Z')));
  assert.ok(ids(r.pendantSejour).includes(4));
});

// ---------------------------------------------------------------------------------------------
// Validité (z5 : du 2026-08-01 au 2026-12-31)
// ---------------------------------------------------------------------------------------------
const z5 = cas('z5 : pendant la validité, premier morceau');

test('validité : un séjour avant le début de validité est « hors période »', () => {
  const r = evaluateur.evaluer(z5.lon, z5.lat, periodeDepuisDates('2026-01-10', '2026-03-10'));
  assert.ok(!ids(r.pendantSejour).includes(5));
  assert.deepEqual(r.horsPeriode.find((h) => h.endemie.id === 5)?.raisons, ['validite']);
});

test('validité : un séjour qui chevauche la fin de validité est retenu', () => {
  const r = evaluateur.evaluer(z5.lon, z5.lat, periodeDepuisDates('2026-12-20', '2027-01-20'));
  assert.ok(ids(r.pendantSejour).includes(5));
});

test('validité : un séjour entièrement après la fin de validité est « hors période »', () => {
  const r = evaluateur.evaluer(z5.lon, z5.lat, periodeDepuisDates('2027-02-01', '2027-02-20'));
  assert.deepEqual(r.horsPeriode.find((h) => h.endemie.id === 5)?.raisons, ['validite']);
});

// ---------------------------------------------------------------------------------------------
// Position et robustesse
// ---------------------------------------------------------------------------------------------
test('hors de toute zone : rien, ni « pendant » ni « hors période »', () => {
  const r = evaluateur.evaluer(0, 0, periodeParDefaut(new Date('2026-07-15T00:00:00Z')));
  assert.deepEqual(r, { pendantSejour: [], horsPeriode: [] });
});

test('le cache n\'est jamais modifié par l\'évaluation', () => {
  const avant = structuredClone(vecteurs.cache);
  evaluateur.evaluer(z4.lon, z4.lat, periodeParDefaut(new Date('2026-06-01T00:00:00Z')));
  assert.deepEqual(vecteurs.cache, avant);
});

// ---------------------------------------------------------------------------------------------
// Proximité (zones voisines, rayon par défaut 50 km)
// ---------------------------------------------------------------------------------------------
const annee = periodeParDefaut(new Date('2026-07-15T00:00:00Z'));
const juste_dehors = cas('z1 : juste à l\'extérieur du bord ouest'); // 0,0001° (environ 11 m) à l'ouest de z1

test('pointADistance : un degré de latitude fait environ 111,2 km', () => {
  const [lon, lat] = pointADistance(0, 0, 111.195, 0);
  assert.ok(Math.abs(lat - 1) < 1e-3, `lat = ${lat}`);
  assert.ok(Math.abs(lon) < 1e-9, `lon = ${lon}`);
});

test('pointADistance : la longitude repasse de l\'autre côté de l\'antiméridien, dans les deux sens', () => {
  const [est] = pointADistance(179.9, 0, 50, 90);
  assert.ok(est < -179 && est > -180, `est = ${est}`);
  const [ouest] = pointADistance(-179.9, 0, 50, 270);
  assert.ok(ouest > 179 && ouest < 180, `ouest = ${ouest}`);
});

test('pointADistance : en passant par le pôle, la latitude reste valide', () => {
  // À 11 km du pôle, 50 km vers le nord : on le dépasse et on redescend de l'autre côté (environ 89,65°).
  const [lon, lat] = pointADistance(10, 89.9, 50, 0);
  assert.ok(Number.isFinite(lon) && lat <= 90 && lat > 89.6 && lat < 89.7, `lat = ${lat}`);
});

test('proximité : le rayon par défaut est de 50 km', () => {
  assert.equal(RAYON_PROXIMITE_KM, 50);
});

test('proximité : une zone voisine est signalée avec la distance, et la ville elle-même est exacte', () => {
  const r = evaluateur.evaluerAvecProximite(juste_dehors.lon, juste_dehors.lat, annee);
  assert.deepEqual(r.pendantSejour, []); // la ville n'est pas dans la zone
  assert.deepEqual(ids(r.aProximite.map((p) => p.endemie)), [1, 6]);
  assert.ok(r.aProximite.every((p) => p.jusquaKm === 25));
});

test('proximité : une zone dont on est déjà dedans n\'est pas répétée', () => {
  const r = evaluateur.evaluerAvecProximite(11, 11, annee);
  assert.deepEqual(ids(r.pendantSejour), [1, 6]);
  assert.deepEqual(r.aProximite, []);
});

test('proximité : la période s\'applique aussi aux zones voisines (le risque d\'été est hors période en hiver)', () => {
  const hiver = periodeDepuisDates('2027-01-05', '2027-01-15');
  const r = evaluateur.evaluerAvecProximite(juste_dehors.lon, juste_dehors.lat, hiver);
  assert.deepEqual(ids(r.aProximite.map((p) => p.endemie)), [1]);
});

test('proximité : rien au-delà du rayon, et le rayon est paramétrable', () => {
  // 2° à l'ouest de z1 : environ 218 km.
  assert.deepEqual(evaluateur.evaluerAvecProximite(8, 11, annee).aProximite, []);
  const large = evaluateur.evaluerAvecProximite(8, 11, annee, 300);
  assert.deepEqual(ids(large.aProximite.map((p) => p.endemie)), [1, 6]);
  assert.ok(large.aProximite.every((p) => p.jusquaKm === 300));
  const court = evaluateur.evaluerAvecProximite(juste_dehors.lon, juste_dehors.lat, annee, 10);
  assert.ok(court.aProximite.every((p) => p.jusquaKm === 5));
});

test('proximité : loin de toute zone, rien', () => {
  const r = evaluateur.evaluerAvecProximite(0, 0, annee);
  assert.deepEqual(r, { pendantSejour: [], horsPeriode: [], aProximite: [] });
});

test('proximité : une zone voisine est trouvée de part et d\'autre de l\'antiméridien', () => {
  // z3 est découpée à ±180°, entre 17° et 19° de latitude sud. À 21 km au sud de son bord, les deux moitiés
  // sont voisines, quelle que soit celle des deux longitudes de départ.
  for (const lon of [179.9, -179.9]) {
    const r = evaluateur.evaluerAvecProximite(lon, -19.2, annee);
    assert.deepEqual(ids(r.aProximite.map((p) => p.endemie)), [3], `lon ${lon}`);
  }
});

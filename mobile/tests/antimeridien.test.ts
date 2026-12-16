// Tests de recollerAntimeridien() (src/antimeridien.ts) : `npm test`.
// Lancés par le test runner intégré de Node (>= 22.6), sans dépendance supplémentaire ; ce dossier
// est hors de `src/`, donc non compilé par `tsc` ni embarqué dans l'appli.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { recollerAntimeridien } from '../src/antimeridien.ts';

// Polygone rectangulaire (un seul anneau fermé) : [lonMin, latMin, lonMax, latMax].
function rect(lonMin: number, latMin: number, lonMax: number, latMax: number): number[][][] {
  return [[[lonMin, latMin], [lonMax, latMin], [lonMax, latMax], [lonMin, latMax], [lonMin, latMin]]];
}

// Bornes en longitude d'un polygone : [min, max].
function bornes(polygone: number[][][]): [number, number] {
  const longitudes = polygone.flat().map((point) => point[0]);
  return [Math.min(...longitudes), Math.max(...longitudes)];
}

test('Afrique_Asie_centrale : seule la partie collée à -180° est décalée', () => {
  // Cas réel du bug : un grand polygone de l'Afrique de l'Ouest (-17°) à l'extrême est (180°),
  // et un éclat de l'autre côté de la ligne de changement de date. L'ancienne règle décalait
  // aussi les points d'Afrique de l'Ouest (longitude négative) à +343°.
  const zone = [rect(-17, 0, 180, 40), rect(-180, 60, -170, 70)];
  const resultat = recollerAntimeridien(zone);
  assert.deepEqual(bornes(resultat[0]), [-17, 180]);
  assert.deepEqual(bornes(resultat[1]), [180, 190]);
});

test('Fidji : les deux moitiés se recollent', () => {
  const zone = [rect(176, -19, 180, -17), rect(-180, -19, -178, -17)];
  const resultat = recollerAntimeridien(zone);
  assert.deepEqual(bornes(resultat[0]), [176, 180]);
  assert.deepEqual(bornes(resultat[1]), [180, 182]);
});

test('une zone d\'un seul polygone est renvoyée telle quelle', () => {
  const zone = [rect(10, 0, 20, 5)];
  assert.equal(recollerAntimeridien(zone), zone);
});

test('plusieurs polygones loin de l\'antiméridien : inchangés', () => {
  const zone = [rect(-160, 18, -155, 22), rect(-120, 30, -110, 40)];
  assert.equal(recollerAntimeridien(zone), zone);
});

test('une partie à -180° sans partie à +180° : inchangée', () => {
  // Pas de moitié opposée, donc rien à recoller (même règle que touches_antimeridian côté serveur).
  const zone = [rect(-180, -10, -170, 0), rect(-20, 0, 10, 10)];
  assert.equal(recollerAntimeridien(zone), zone);
});

test('la tolérance de 0,1° est respectée', () => {
  const touche = recollerAntimeridien([rect(170, 0, 180, 5), rect(-179.95, 0, -170, 5)]);
  assert.deepEqual(bornes(touche[1]), [180.05, 190]);
  const trop = [rect(170, 0, 180, 5), rect(-179.5, 0, -170, 5)];
  assert.equal(recollerAntimeridien(trop), trop);
});

test('les trous d\'un polygone décalé sont décalés avec lui', () => {
  const avecTrou = [...rect(-180, 0, -170, 10), [[-176, 4], [-174, 4], [-174, 6], [-176, 6], [-176, 4]]];
  const zone = [rect(170, 0, 180, 10), avecTrou];
  const resultat = recollerAntimeridien(zone);
  assert.deepEqual(bornes(resultat[1]), [180, 190]);
  assert.deepEqual(resultat[1][1][0], [184, 4]);
});

test('l\'argument n\'est jamais modifié', () => {
  const zone = [rect(-17, 0, 180, 40), rect(-180, 60, -170, 70)];
  const avant = structuredClone(zone);
  recollerAntimeridien(zone);
  assert.deepEqual(zone, avant);
});

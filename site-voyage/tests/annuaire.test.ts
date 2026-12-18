// Tests de la recherche de destinations (src/annuaire.ts) : `npm test`.
// Le jeu de test est un petit annuaire fixe (tests/fixtures/annuaire-mini.json), donc déterministe et
// sans réseau. Un second groupe de tests rejoue des saisons réalistes sur l'annuaire complet si
// `donnees/annuaire.json` a été généré (python3 outils/construire_annuaire.py) ; sinon il est ignoré.
import { test } from 'node:test';
import assert from 'node:assert/strict';
import { existsSync, readFileSync } from 'node:fs';
import { Annuaire, decouper, normaliser, type Destination } from '../src/annuaire.ts';

const mini = new Annuaire(JSON.parse(readFileSync(new URL('./fixtures/annuaire-mini.json', import.meta.url), 'utf-8')));

function ville(d: Destination) {
  assert.equal(d.statut, 'ville', `attendu une ville pour « ${d.terme} », obtenu ${d.statut}`);
  return d as Extract<Destination, { statut: 'ville' }>;
}

test('normaliser : accents, casse, ponctuation et lettres spéciales', () => {
  assert.equal(normaliser('  Bogotá '), 'bogota');
  assert.equal(normaliser('Saint-Denis'), 'saint denis');
  assert.equal(normaliser("L'Aquila"), 'l aquila');
  assert.equal(normaliser('Zürich'), 'zurich');
  assert.equal(normaliser('Łódź'), 'lodz');
  assert.equal(normaliser('Œuvres Ærø'), 'oeuvres aero');
});

test('découper : virgules, points-virgules et retours à la ligne ; le tiret ne sépare pas', () => {
  assert.deepEqual(decouper('Paris, Rouen;Suva\nNadi , ,'), ['Paris', 'Rouen', 'Suva', 'Nadi']);
  assert.deepEqual(decouper('Saint-Denis'), ['Saint-Denis']);
  assert.deepEqual(decouper('  , ; '), []);
});

test('une ville sans homonyme est retenue sans confirmation', () => {
  const d = ville(mini.chercher('rouen'));
  assert.equal(d.choix.fr, 'Rouen');
  assert.equal(d.confiance, 'sure');
});

test('la recherche accepte le nom français, anglais ou local, sans accents', () => {
  assert.equal(ville(mini.chercher('Londres')).choix.nom, 'London');
  assert.equal(ville(mini.chercher('london')).choix.fr, 'Londres');
  assert.equal(ville(mini.chercher('BOGOTA')).choix.fr, 'Bogota');
  assert.equal(ville(mini.chercher('Medellin')).choix.fr, 'Medellín');
});

test('homonymes : une grande capitale écrase un petit homonyme (Paris)', () => {
  const d = ville(mini.chercher('Paris'));
  assert.equal(d.choix.a3, 'FRA');
  assert.equal(d.autres.length, 1);
  assert.equal(d.confiance, 'sure');
});

test('homonymes de poids comparable : la confirmation est demandée (Santiago)', () => {
  const d = ville(mini.chercher('Santiago'));
  assert.equal(d.choix.a3, 'CHL'); // le plus peuplé d'abord
  assert.equal(d.autres[0].a3, 'DOM');
  assert.equal(d.confiance, 'a_confirmer');
});

test('un pays seul est refusé, avec ses principales villes', () => {
  const d = mini.chercher('Colombie');
  assert.equal(d.statut, 'pays');
  assert.ok(d.statut === 'pays');
  assert.deepEqual(d.suggestions.map((l) => l.fr), ['Bogota', 'Medellín', 'Cali']);
  // Nom anglais et alias : même refus.
  assert.equal(mini.chercher('Colombia').statut, 'pays');
  assert.equal(mini.chercher('Angleterre').statut, 'pays');
  assert.equal(mini.chercher('USA').statut, 'pays');
});

test('une ville-État qui porte le nom de son pays est acceptée (Singapour)', () => {
  assert.equal(ville(mini.chercher('Singapour')).choix.a3, 'SGP');
  assert.equal(ville(mini.chercher('Singapore')).choix.a3, 'SGP');
});

test('une région seule est refusée, avec ses villes', () => {
  const d = mini.chercher('Texas');
  assert.equal(d.statut, 'region');
  assert.ok(d.statut === 'region');
  assert.equal(d.pays?.a3, 'USA');
  assert.deepEqual(d.suggestions.map((l) => l.fr), ['Houston', 'Dallas', 'Paris']);
});

test('un nom inconnu ou vide n\'est jamais deviné', () => {
  assert.equal(mini.chercher('Pnom Penh').statut, 'inconnu');
  assert.equal(mini.chercher('   ').statut, 'inconnu');
});

test('« ville, pays » : le pays qualifie la ville et lève l\'ambiguïté', () => {
  const destinations = mini.analyser('Santiago, Chili');
  assert.equal(destinations.length, 1);
  const d = ville(destinations[0]);
  assert.equal(d.choix.a3, 'CHL');
  assert.equal(d.confiance, 'sure');
  assert.equal(d.terme, 'Santiago, Chili');
  assert.equal(ville(mini.analyser('Santiago, République dominicaine')[0]).choix.a3, 'DOM');
});

test('un pays qui ne qualifie pas la ville précédente reste une destination refusée', () => {
  const destinations = mini.analyser('Paris, Colombie');
  assert.deepEqual(destinations.map((d) => d.statut), ['ville', 'pays']);
});

test('saisie multiple : plusieurs villes, qualifiées ou non, et un pays refusé', () => {
  const destinations = mini.analyser('Bogotá, Colombie; Suva\nLautoka, Fidji, Fidji');
  assert.deepEqual(destinations.map((d) => d.statut), ['ville', 'ville', 'ville', 'pays']);
  assert.deepEqual(destinations.filter((d) => d.statut === 'ville').map((d) => (d as { choix: { fr: string } }).choix.fr), ['Bogota', 'Suva', 'Lautoka']);
});

test('complétion : par préfixe, les plus peuplés d\'abord, au moins 2 caractères', () => {
  assert.deepEqual(mini.suggerer('san').map((l) => l.fr), ['Santiago', 'Santiago de los Caballeros']);
  assert.deepEqual(mini.suggerer('s'), []);
  assert.deepEqual(mini.suggerer('zzz'), []);
});

// ---------------------------------------------------------------------------------------------
// Annuaire complet (optionnel)
// ---------------------------------------------------------------------------------------------
const fichierComplet = new URL('../donnees/annuaire.json', import.meta.url);
const complet = existsSync(fichierComplet) ? new Annuaire(JSON.parse(readFileSync(fichierComplet, 'utf-8'))) : null;
const sansAnnuaire = { skip: complet === null ? 'donnees/annuaire.json absent (python3 outils/construire_annuaire.py)' : false };

test('annuaire complet : grandes villes, noms français et pays refusés', sansAnnuaire, () => {
  assert.ok(complet);
  assert.equal(ville(complet.chercher('Paris')).choix.a3, 'FRA');
  assert.equal(ville(complet.chercher('Londres')).choix.a3, 'GBR');
  assert.equal(ville(complet.chercher('Bogotá')).choix.a3, 'COL');
  assert.equal(ville(complet.chercher('Suva')).choix.a3, 'FJI');
  assert.equal(ville(complet.chercher('Singapour')).choix.a3, 'SGP');
  assert.equal(ville(complet.chercher('Mexico')).choix.a3, 'MEX');
  for (const pays of ['Colombie', 'France', 'Fidji', 'Thaïlande', 'Royaume-Uni', 'Brazil']) {
    assert.equal(complet.chercher(pays).statut, 'pays', pays);
  }
});

test('annuaire complet : Santiago demande une confirmation, « Santiago, Chili » non', sansAnnuaire, () => {
  assert.ok(complet);
  assert.equal(ville(complet.chercher('Santiago')).confiance, 'a_confirmer');
  const d = ville(complet.analyser('Santiago, Chili')[0]);
  assert.equal(d.choix.a3, 'CHL');
  assert.equal(d.confiance, 'sure');
});

test('annuaire complet : « Colombie » n\'est pas pris pour la petite ville cubaine du même nom', sansAnnuaire, () => {
  assert.ok(complet);
  assert.equal(complet.chercher('Colombia').statut, 'pays');
});

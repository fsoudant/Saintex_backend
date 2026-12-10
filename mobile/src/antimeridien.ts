// Recollement des zones à cheval sur l'antiméridien, pour l'AFFICHAGE uniquement.
//
// Le cache (risks/cache.py) transmet ces zones découpées en deux parties collées à ±180° : c'est
// ce qu'il faut pour la détection (test planaire), mais une carte plate les dessine comme deux
// esquilles aux deux bords opposés. On décale donc de +360° la partie collée à -180°.
//
// MÊME RÈGLE que le serveur (risks/geo_utils.py : touches_antimeridian / _shift_west_parts), à
// reproduire à l'identique : on décale POLYGONE PAR POLYGONE, et seulement ceux dont le bord
// gauche touche -180°. Décaler tout point de longitude négative est faux dès qu'une zone franchit
// l'antiméridien tout en ayant des points ailleurs à l'ouest de Greenwich (Afrique_Asie_centrale :
// Afrique de l'Ouest), qui seraient projetés à +343°.

// Tolérance sous les ±180° exacts (les coordonnées sources ne tombent pas toujours pile dessus).
const TOLERANCE_BORD = 0.1;

type Polygone = number[][][]; // anneaux ; le premier est l'extérieur, les autres des trous

function bornesLon(polygone: Polygone): [number, number] {
  let min = Infinity;
  let max = -Infinity;
  for (const anneau of polygone) {
    for (const point of anneau) {
      if (point[0] < min) min = point[0];
      if (point[0] > max) max = point[0];
    }
  }
  return [min, max];
}

// Coordonnées d'un MultiPolygon GeoJSON, recollées si la zone franchit l'antiméridien (sinon
// renvoyées telles quelles). Ne modifie jamais son argument.
export function recollerAntimeridien(coordonnees: number[][][][]): number[][][][] {
  if (coordonnees.length < 2) return coordonnees;
  const bornes = coordonnees.map(bornesLon);
  const toucheOuest = bornes.map(([min]) => min <= -180 + TOLERANCE_BORD);
  const toucheEst = bornes.some(([, max]) => max >= 180 - TOLERANCE_BORD);
  if (!toucheEst || !toucheOuest.some(Boolean)) return coordonnees;
  return coordonnees.map((polygone, i) =>
    toucheOuest[i] ? polygone.map((anneau) => anneau.map((p) => [p[0] + 360, p[1]])) : polygone,
  );
}

// Annuaire des destinations du site pré-voyage : saisie libre -> lieux (villes) reconnus.
//
// Règles de produit :
//   - une destination doit être une VILLE (un point) : un pays ou une région seuls sont refusés,
//     avec des villes suggérées, car la notion de pays est trop vague et non gérée dans l'appli ;
//   - la saisie est une liste (virgule, point-virgule ou retour à la ligne) ; « Bogotá, Colombie »
//     est lu comme une ville qualifiée par son pays, pas comme deux destinations ;
//   - en cas d'homonymes (Santiago...), on demande de confirmer plutôt que de deviner : une erreur de
//     ville change les risques affichés ;
//   - une ville inconnue n'est jamais devinée : l'interface propose alors de cliquer sur la carte.
//
// Les données viennent de donnees/annuaire.json (outils/construire_annuaire.py, Natural Earth).

export type PaysBrut = [string, string, string, string, string[]]; // a3, iso2, fr, en, alias
export type LieuBrut = [string, string, string, string, string, number, number, number, number]; // fr, en, nom, a3, region, lat, lon, pop, capitale

export interface AnnuaireBrut {
  format: number;
  source: string;
  pays: PaysBrut[];
  lieux: LieuBrut[];
}

export interface Pays {
  a3: string;
  iso2: string;
  fr: string;
  en: string;
}

export interface Lieu {
  fr: string;
  en: string;
  nom: string;
  a3: string;
  region: string;
  lat: number;
  lon: number;
  pop: number;
  capitale: boolean;
}

export type Destination =
  | { terme: string; statut: 'ville'; choix: Lieu; autres: Lieu[]; confiance: 'sure' | 'a_confirmer' }
  | { terme: string; statut: 'pays'; pays: Pays; suggestions: Lieu[] }
  | { terme: string; statut: 'region'; region: string; pays: Pays | null; suggestions: Lieu[] }
  | { terme: string; statut: 'inconnu' };

const NOMBRE_SUGGESTIONS = 8;
// Un lieu est retenu sans confirmation s'il écrase l'homonyme suivant (population) et s'il est assez gros.
const FACTEUR_DOMINANCE = 20;
const POPULATION_MINIMUM_DOMINANT = 1_000_000;

const SANS_DECOMPOSITION: Record<string, string> = { ø: 'o', đ: 'd', ł: 'l', ı: 'i', þ: 'th', ð: 'd', ħ: 'h' };

/** Forme comparable d'un nom : minuscules, sans accents ni ponctuation, espaces simples. */
export function normaliser(texte: string): string {
  return texte
    .normalize('NFD')
    .replace(/[\u0300-\u036f]/g, '')
    .toLowerCase()
    .replace(/œ/g, 'oe')
    .replace(/æ/g, 'ae')
    .replace(/ß/g, 'ss')
    .replace(/[øđłıþðħ]/g, (c) => SANS_DECOMPOSITION[c] ?? c)
    .replace(/[^a-z0-9]+/g, ' ')
    .trim();
}

/** Découpe une saisie en termes : virgule, point-virgule ou retour à la ligne. */
export function decouper(saisie: string): string[] {
  return saisie
    .split(/[,;\n]+/)
    .map((t) => t.trim())
    .filter((t) => t.length > 0);
}

function ajouter<T>(index: Map<string, T[]>, cle: string, valeur: T): void {
  if (cle === '') return;
  const liste = index.get(cle);
  if (liste) {
    if (!liste.includes(valeur)) liste.push(valeur);
  } else {
    index.set(cle, [valeur]);
  }
}

export class Annuaire {
  readonly source: string;
  private readonly pays: Pays[] = [];
  private readonly lieux: Lieu[] = [];
  private readonly clesLieux: string[][] = []; // noms normalisés (fr, en, nom) de chaque lieu, même ordre que `lieux`
  private readonly indexPays = new Map<string, Pays[]>();
  private readonly indexLieux = new Map<string, Lieu[]>();
  private readonly indexRegions = new Map<string, { region: string; a3: string }[]>();
  private readonly lieuxParPays = new Map<string, Lieu[]>();
  private readonly paysParA3 = new Map<string, Pays>();

  constructor(brut: AnnuaireBrut) {
    this.source = brut.source;
    for (const [a3, iso2, fr, en, alias] of brut.pays) {
      const pays: Pays = { a3, iso2, fr, en };
      this.pays.push(pays);
      this.paysParA3.set(a3, pays);
      for (const nom of [fr, en, ...alias]) ajouter(this.indexPays, normaliser(nom), pays);
    }
    for (const [fr, en, nom, a3, region, lat, lon, pop, capitale] of brut.lieux) {
      const lieu: Lieu = { fr, en, nom, a3, region, lat, lon, pop, capitale: capitale === 1 };
      this.lieux.push(lieu);
      const cles = [normaliser(fr), normaliser(en), normaliser(nom)];
      this.clesLieux.push(cles);
      for (const cle of cles) ajouter(this.indexLieux, cle, lieu);
      ajouter(this.lieuxParPays, a3, lieu);
      if (region !== '') {
        const cle = normaliser(region);
        const regions = this.indexRegions.get(cle) ?? [];
        if (!regions.some((r) => r.a3 === a3 && r.region === region)) regions.push({ region, a3 });
        this.indexRegions.set(cle, regions);
      }
    }
    const parPopulation = (a: Lieu, b: Lieu) => b.pop - a.pop;
    for (const liste of this.lieuxParPays.values()) liste.sort(parPopulation);
    for (const liste of this.indexLieux.values()) liste.sort(parPopulation);
  }

  /** Principales villes d'un pays, par population décroissante (suggestions « précisez une ville »). */
  villesDuPays(a3: string, nombre = NOMBRE_SUGGESTIONS): Lieu[] {
    return (this.lieuxParPays.get(a3) ?? []).slice(0, nombre);
  }

  /** Interprète UN terme (hors qualificatif de pays). */
  chercher(terme: string): Destination {
    const cle = normaliser(terme);
    if (cle === '') return { terme, statut: 'inconnu' };
    const villes = this.indexLieux.get(cle) ?? [];
    const pays = this.indexPays.get(cle)?.[0];

    if (pays) {
      // « Singapour », « Djibouti », « Mexico » : la capitale qui porte le nom du pays est une ville.
      const capitales = villes.filter((l) => l.capitale && l.a3 === pays.a3);
      if (capitales.length > 0) return this.ville(terme, capitales);
      return { terme, statut: 'pays', pays, suggestions: this.villesDuPays(pays.a3) };
    }
    if (villes.length > 0) return this.ville(terme, villes);

    const regions = this.indexRegions.get(cle);
    if (regions && regions.length > 0) {
      const premiere = regions[0];
      const suggestions = (this.lieuxParPays.get(premiere.a3) ?? [])
        .filter((l) => l.region === premiere.region)
        .slice(0, NOMBRE_SUGGESTIONS);
      return {
        terme,
        statut: 'region',
        region: premiere.region,
        pays: this.paysParA3.get(premiere.a3) ?? null,
        suggestions,
      };
    }
    return { terme, statut: 'inconnu' };
  }

  private ville(terme: string, candidats: Lieu[]): Destination {
    const [choix, ...autres] = candidats;
    const second = autres[0];
    const dominant =
      second === undefined ||
      (choix.pop >= FACTEUR_DOMINANCE * Math.max(second.pop, 1) &&
        (choix.capitale || choix.pop >= POPULATION_MINIMUM_DOMINANT));
    return { terme, statut: 'ville', choix, autres, confiance: dominant ? 'sure' : 'a_confirmer' };
  }

  /**
   * Interprète une saisie complète. Un terme qui nomme le pays (ou la région) des villes du terme
   * précédent la qualifie (« Bogotá, Colombie ») et ne compte pas comme une destination à part.
   */
  analyser(saisie: string): Destination[] {
    const termes = decouper(saisie);
    const resultat: Destination[] = [];
    for (let i = 0; i < termes.length; i++) {
      let courant = this.chercher(termes[i]);
      const suivant = termes[i + 1];
      if (courant.statut === 'ville' && suivant !== undefined) {
        const qualifie = this.qualifier(courant, suivant);
        if (qualifie) {
          courant = qualifie;
          i++;
        }
      }
      resultat.push(courant);
    }
    return resultat;
  }

  // Restreint les candidats d'une ville au pays (ou à la région) nommé par `qualificatif`.
  private qualifier(ville: Extract<Destination, { statut: 'ville' }>, qualificatif: string): Destination | null {
    const cle = normaliser(qualificatif);
    const candidats = [ville.choix, ...ville.autres];
    const paysNommes = this.indexPays.get(cle) ?? [];
    let retenus = candidats.filter((l) => paysNommes.some((p) => p.a3 === l.a3));
    if (retenus.length === 0) {
      retenus = candidats.filter((l) => l.region !== '' && normaliser(l.region) === cle);
    }
    if (retenus.length === 0) return null;
    const [choix, ...autres] = retenus;
    // Le qualificatif a levé l'ambiguïté seulement s'il ne reste qu'un candidat.
    return { terme: `${ville.terme}, ${qualificatif}`, statut: 'ville', choix, autres, confiance: autres.length === 0 ? 'sure' : 'a_confirmer' };
  }

  /** Complétion pendant la frappe : lieux dont un nom COMMENCE par la saisie, les plus peuplés d'abord. */
  suggerer(debut: string, nombre = NOMBRE_SUGGESTIONS): Lieu[] {
    const cle = normaliser(debut);
    if (cle.length < 2) return [];
    const trouves: Lieu[] = [];
    for (let i = 0; i < this.lieux.length; i++) {
      if (this.clesLieux[i].some((nom) => nom.startsWith(cle))) {
        trouves.push(this.lieux[i]);
        if (trouves.length >= nombre) break; // `lieux` est déjà trié par population décroissante
      }
    }
    return trouves;
  }

  nomPays(a3: string): string {
    return this.paysParA3.get(a3)?.fr ?? a3;
  }
}

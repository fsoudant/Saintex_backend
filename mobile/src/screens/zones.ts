import { Preferences as CapPreferences } from '@capacitor/preferences';
import { dessinerZone, lienCartes } from '../carte';
import { afficherCarteWeb, detruireCarteWeb } from '../carteWeb';
import { interceptePdf } from './pdf';
import { showScreen } from '../router';
import type { ConseilCache, RisqueAffiche, ZoneAffichee, ZonesAffichees } from '../types';

// Accueil : les risques présents à la position ACTUELLE du téléphone, avec la conduite à tenir.
//
// Tout vient du module natif Swift, qui détecte la zone à partir du cache du serveur et écrit
// une synthèse dans UserDefaults (SaintexService.publierZonesActuelles) ; cet écran se contente
// de la lire et de l'afficher. Aucune coordonnée n'y figure et rien n'est demandé au serveur :
// l'écran fonctionne hors connexion.
//
// Fiches conseil : une recommandation peut contenir des liens `conseil:<code>` (cf.
// risks/richtext.py) vers une fiche partagée entre plusieurs risques (ex. protection contre les
// moustiques). Un clic ouvre la fiche, lue elle aussi dans la synthèse (donc dans le cache), sur
// un écran avec un bouton « Retour ». Un lien vers une fiche absente s'affiche en simple texte.
//
// Zones : le nom d'une zone est cliquable et ouvre son croquis (dessin vectoriel tiré du contour
// du cache, cf. carte.ts) avec un lien vers l'application de cartes du téléphone.
const ZONES_KEY = 'saintex_zones_actuelles';
const PREFIXE_CONSEIL = 'conseil:';

// L'écran relit la synthèse à intervalle régulier tant qu'il est visible : l'ouverture de
// l'appli déclenche une nouvelle position côté natif, dont le résultat arrive quelques
// secondes plus tard.
const INTERVALLE_RAFRAICHISSEMENT_MS = 5000;

const COULEUR_VALIDE = /^#[0-9a-fA-F]{3,8}$/;
const BALISES_INTERDITES = 'script,style,iframe,object,embed,link,meta,form,input,button,svg,math';

let derniereSignature: string | null = null;
let conseilsCourants: Record<string, ConseilCache> = {};
let risquesCourants: RisqueAffiche[] = [];
let defilementAvantEcran = 0;

function echapper(texte: string): string {
  return texte.replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);
}

function enFrancais(): boolean {
  return (navigator.language || 'fr').toLowerCase().startsWith('fr');
}

function formaterDate(iso: string, fr: boolean, avecHeure: boolean): string | null {
  const date = new Date(iso);
  if (Number.isNaN(date.getTime())) return null;
  return new Intl.DateTimeFormat(
    fr ? 'fr-FR' : 'en-GB',
    avecHeure ? { dateStyle: 'medium', timeStyle: 'short' } : { dateStyle: 'medium' },
  ).format(date);
}

// Les textes du cache sont du HTML déjà assaini par le serveur ; on le nettoie encore ici
// (défense en profondeur) avant de l'insérer : balises actives, attributs d'événements,
// styles en ligne et liens « javascript: » retirés. Les liens `conseil:<code>` vers une fiche
// connue (`conseils`) deviennent cliquables ; vers une fiche absente, ils sont réduits à leur texte.
function assainirHtml(html: string, conseils: Record<string, ConseilCache>): string {
  const doc = new DOMParser().parseFromString(html, 'text/html');
  doc.querySelectorAll(BALISES_INTERDITES).forEach((el) => el.remove());
  doc.body.querySelectorAll('*').forEach((el) => {
    for (const attr of Array.from(el.attributes)) {
      const nom = attr.name.toLowerCase();
      const valeur = attr.value.trim().toLowerCase();
      const lienDangereux =
        (nom === 'href' || nom === 'src') && /^(javascript|data|vbscript):/.test(valeur);
      if (nom.startsWith('on') || nom === 'style' || lienDangereux) el.removeAttribute(attr.name);
    }
  });
  doc.body.querySelectorAll('a').forEach((lien) => {
    const href = lien.getAttribute('href') ?? '';
    if (!href.startsWith(PREFIXE_CONSEIL)) return;
    const code = href.slice(PREFIXE_CONSEIL.length);
    if (Object.prototype.hasOwnProperty.call(conseils, code)) {
      lien.setAttribute('href', '#');
      lien.setAttribute('data-conseil', code);
      lien.classList.add('conseil-link');
    } else {
      lien.replaceWith(...Array.from(lien.childNodes));
    }
  });
  return doc.body.innerHTML;
}

function estVide(html: string): boolean {
  const doc = new DOMParser().parseFromString(html, 'text/html');
  return (doc.body.textContent ?? '').trim() === '';
}

function majusculeInitiale(texte: string): string {
  return texte ? texte.charAt(0).toUpperCase() + texte.slice(1) : texte;
}

// Les anciennes synthèses ne contenaient que le nom des zones (chaînes) : on les accepte, sans
// croquis possible.
function zonesDe(entree: RisqueAffiche): ZoneAffichee[] {
  return entree.zones.map((zone) => (typeof zone === 'string' ? { nom: zone } : zone));
}

function rendreRisque(
  entree: RisqueAffiche,
  fr: boolean,
  conseils: Record<string, ConseilCache>,
): string {
  const risque = entree.risque;
  const libelle = fr ? risque.libelle_fr : risque.libelle_en;
  const alerte = fr ? risque.alerte_fr : risque.alerte_en;
  const modulation = (fr ? entree.modulation_fr : entree.modulation_en) ?? '';
  const description = fr ? risque.description_fr : risque.description_en;
  const recommandation = fr ? risque.recommandation_fr : risque.recommandation_en;

  const couleur = risque.couleur && COULEUR_VALIDE.test(risque.couleur) ? risque.couleur : null;
  const style = couleur ? ` style="border-left-color: ${couleur}"` : '';

  const zonesListe = zonesDe(entree).map((zone, i) =>
    zone.geometrie
      ? `<a href="#" class="zone-link" data-risque="${echapper(entree.code)}" data-zone="${i}">${echapper(zone.nom)}</a>`
      : echapper(zone.nom),
  );
  const zones = zonesListe.length
    ? `<p class="risk-zones">${fr ? 'Zone' : 'Area'} : ${zonesListe.join(', ')}</p>`
    : '';
  const phrase = majusculeInitiale([alerte, modulation].filter(Boolean).join(' ').trim());

  let corps = '';
  if (!estVide(recommandation)) {
    corps += `<h4>${fr ? 'Conduite à tenir' : 'What to do'}</h4><div class="risk-html">${assainirHtml(recommandation, conseils)}</div>`;
  }
  // La description (« nature du risque ») ne s'affiche plus sous un dépliant « En savoir plus » : les
  // fiches conseil (liens dans la recommandation) la rendent inutile. Elle ne sert plus que de repli quand
  // un risque n'a aucune recommandation, pour que la fiche ne soit pas vide.
  if (estVide(recommandation) && !estVide(description)) {
    corps += `<div class="risk-html">${assainirHtml(description, conseils)}</div>`;
  }

  return `
    <article class="risk-card"${style}>
      <h3>${echapper(libelle)}</h3>
      ${zones}
      ${phrase ? `<p class="risk-alert">${echapper(phrase)}</p>` : ''}
      ${corps}
    </article>
  `;
}

async function lireSynthese(): Promise<{ brut: string | null; zones: ZonesAffichees | null }> {
  const { value } = await CapPreferences.get({ key: ZONES_KEY });
  if (!value) return { brut: null, zones: null };
  try {
    return { brut: value, zones: JSON.parse(value) as ZonesAffichees };
  } catch (error) {
    console.error('Synthèse des zones illisible :', error);
    return { brut: value, zones: null };
  }
}

function carte(texte: string): string {
  return `<div class="card"><p class="status-detail">${echapper(texte)}</p></div>`;
}

export async function renderZones(): Promise<void> {
  const conteneur = document.getElementById('zones-container');
  const maj = document.getElementById('zones-updated');
  if (!conteneur) return;

  const { brut, zones } = await lireSynthese();
  const signature = brut ?? '';
  if (signature === derniereSignature) return; // rien de nouveau : pas de réaffichage
  derniereSignature = signature;

  const fr = enFrancais();
  conseilsCourants = zones?.conseils ?? {};
  risquesCourants = zones?.risques ?? [];

  if (!zones) {
    conteneur.innerHTML = carte(
      fr
        ? "Saintex n'a pas encore analysé votre position. Cela se fait automatiquement, en arrière-plan."
        : 'Saintex has not analysed your position yet. This happens automatically in the background.',
    );
    if (maj) maj.textContent = '';
    return;
  }

  if (zones.contrat_actif === false) {
    // Avant le début ou après la fin du contrat le téléphone est muet : une liste vide
    // ne veut pas dire « pas de risque ici ».
    conteneur.innerHTML = carte(
      fr
        ? "Saintex est en veille : votre contrat n'a pas encore commencé ou est terminé. Les dates figurent dans l'onglet Préférences."
        : 'Saintex is on standby: your contract has not started yet or has ended. The dates are in the Preferences tab.',
    );
  } else if (zones.risques.length) {
    conteneur.innerHTML = zones.risques.map((r) => rendreRisque(r, fr, conseilsCourants)).join('');
  } else {
    conteneur.innerHTML = carte(
      fr
        ? 'Aucune zone à risque infectieux connue à votre position actuelle.'
        : 'No known infectious-risk area at your current position.',
    );
  }

  if (maj) {
    const date = formaterDate(zones.mis_a_jour_le, fr, true);
    maj.textContent = date
      ? `${fr ? 'Dernière analyse de votre position' : 'Position last analysed'} : ${date}`
      : '';
  }
}

// --- Fiche conseil --------------------------------------------------------------------------

function ouvrirConseil(code: string): void {
  const conseil = conseilsCourants[code];
  const titre = document.getElementById('conseil-titre');
  const contenu = document.getElementById('conseil-contenu');
  const maj = document.getElementById('conseil-maj');
  if (!conseil || !titre || !contenu) return;

  const fr = enFrancais();
  titre.textContent = fr ? conseil.titre_fr : conseil.titre_en;
  // Une fiche ne renvoie pas vers une autre fiche : aucun lien `conseil:` n'y est activé.
  contenu.innerHTML = assainirHtml(fr ? conseil.contenu_fr : conseil.contenu_en, {});
  if (maj) {
    const date = conseil.modifie_le ? formaterDate(conseil.modifie_le, fr, false) : null;
    maj.textContent = date ? `${fr ? 'Fiche mise à jour le' : 'Updated on'} ${date}` : '';
  }

  defilementAvantEcran = window.scrollY;
  showScreen('conseil');
  window.scrollTo(0, 0);
}

// --- Croquis d'une zone ---------------------------------------------------------------------

function ouvrirZone(code: string, index: number): void {
  const entree = risquesCourants.find((r) => r.code === code);
  const zone = entree ? zonesDe(entree)[index] : undefined;
  const titre = document.getElementById('zone-titre');
  const risque = document.getElementById('zone-risque');
  const carte = document.getElementById('zone-carte');
  const note = document.getElementById('zone-note');
  const lien = document.getElementById('zone-lien-cartes') as HTMLAnchorElement | null;
  if (!entree || !zone?.geometrie || !titre || !risque || !carte || !note || !lien) return;

  const fr = enFrancais();
  const couleur =
    entree.risque.couleur && COULEUR_VALIDE.test(entree.risque.couleur) ? entree.risque.couleur : null;
  const croquis = dessinerZone(zone.geometrie, couleur);
  if (!croquis) return;

  titre.textContent = zone.nom;
  risque.textContent = fr ? entree.risque.libelle_fr : entree.risque.libelle_en;
  carte.innerHTML = croquis.svg;
  const ouverture = lienCartes(zone.nom, croquis, fr);
  lien.href = ouverture.href;
  lien.textContent = ouverture.libelle;

  defilementAvantEcran = window.scrollY;
  showScreen('zone');
  window.scrollTo(0, 0);

  // Carte OpenStreetMap avec le contour par-dessus quand on est en ligne (le conteneur doit être visible :
  // d'où après `showScreen`) ; sinon, ou si la carte ne peut pas s'afficher, le croquis hors connexion.
  const carteWeb = document.getElementById('zone-map');
  let carteAffichee = false;
  if (carteWeb && navigator.onLine !== false) {
    try {
      carteWeb.classList.remove('hidden');
      afficherCarteWeb(carteWeb, zone.geometrie, couleur);
      carteAffichee = true;
    } catch (error) {
      console.error('Carte indisponible :', error);
      carteWeb.classList.add('hidden');
    }
  } else {
    carteWeb?.classList.add('hidden');
  }
  carte.classList.toggle('hidden', carteAffichee);
  note.textContent = carteAffichee
    ? fr
      ? "Contour de la zone sur une carte OpenStreetMap (connexion nécessaire ; sans connexion, un croquis simplifié s'affiche). Le bouton ci-dessous ouvre l'application de cartes de votre téléphone, qui y montre aussi votre position."
      : "Outline of the area on an OpenStreetMap map (connection required; offline, a simplified sketch is shown instead). The button below opens your phone's maps app, which also shows your position."
    : fr
      ? "Croquis schématique tiré des données de Saintex, sans fond de carte (disponible hors connexion). Le bouton ci-dessous ouvre l'application de cartes de votre téléphone (connexion nécessaire) et y montre aussi votre position."
      : 'Schematic sketch from Saintex data, without a base map (available offline). The button below opens your phone\'s maps app (connection required), which also shows your position.';
}

function fermerEcran(): void {
  detruireCarteWeb();
  showScreen('home');
  window.scrollTo(0, defilementAvantEcran);
}

function ecranAccueilVisible(): boolean {
  const ecran = document.getElementById('screen-home');
  return !!ecran && !ecran.classList.contains('hidden');
}

export function initZonesScreen(): void {
  const rafraichir = () => {
    if (document.visibilityState !== 'visible' || !ecranAccueilVisible()) return;
    renderZones().catch((error) => console.error("Impossible d'afficher les zones :", error));
  };
  document.addEventListener('visibilitychange', rafraichir);
  window.setInterval(rafraichir, INTERVALLE_RAFRAICHISSEMENT_MS);
  for (const id of ['nav-home', 'nav-home-2']) {
    document.getElementById(id)?.addEventListener('click', () => {
      renderZones().catch((error) => console.error("Impossible d'afficher les zones :", error));
    });
  }

  // Un seul écouteur pour tous les liens du contenu (fiches conseil, noms de zones) : le contenu
  // est recréé à chaque mise à jour de la synthèse.
  document.getElementById('zones-container')?.addEventListener('click', (event) => {
    // Sur Android, un lien vers un PDF s'ouvre dans le lecteur intégré, à la bonne page (cf. pdf.ts).
    if (interceptePdf(event)) return;
    const cible = event.target as Element | null;
    const lienConseil = cible?.closest('a[data-conseil]');
    const code = lienConseil?.getAttribute('data-conseil');
    if (lienConseil && code) {
      event.preventDefault();
      ouvrirConseil(code);
      return;
    }
    const lienZone = cible?.closest('a[data-zone]');
    if (lienZone) {
      event.preventDefault();
      ouvrirZone(lienZone.getAttribute('data-risque') ?? '', Number(lienZone.getAttribute('data-zone')));
    }
  });
  document.getElementById('btn-conseil-retour')?.addEventListener('click', fermerEcran);
  document.getElementById('conseil-contenu')?.addEventListener('click', interceptePdf);
  document.getElementById('btn-zone-retour')?.addEventListener('click', fermerEcran);
}

import { Capacitor } from '@capacitor/core';
import { Directory, Filesystem } from '@capacitor/filesystem';
import { showScreen } from '../router';
import type { ScreenId } from '../router';

// Lecteur PDF intégré, ANDROID UNIQUEMENT.
//
// Les recommandations citent leurs sources (sociétés savantes) par des liens vers des PDF, avec une page
// précise (`…/rapport.pdf#page=12`). Sur iPhone, Safari affiche le PDF et saute à la page ; sur Android,
// Chrome le TÉLÉCHARGE et ignore la page. Ce lecteur (PDF.js de Mozilla) ouvre donc les liens PDF dans
// l'appli, à la bonne page, avec un bouton Retour.
//
// Le PDF est téléchargé par le réseau natif DANS UN FICHIER du cache de l'appli (avec une barre de
// progression), puis lu par PDF.js à travers le serveur local de Capacitor : ni problème de droits d'accès
// entre sites (CORS), ni transfert du document entier à travers le pont JavaScript — qui saturait la
// mémoire du téléphone pour les gros rapports (plusieurs dizaines de Mo). PDF.js n'est chargé qu'à la
// première ouverture. Si quoi que ce soit échoue, le lien « Ouvrir dans le navigateur » reste disponible.
const SCRIPT_PDFJS = 'dist/pdfjs/pdf.min.js';
const WORKER_PDFJS = 'dist/pdfjs/pdf.worker.min.js';
const PALIERS_ZOOM = [1, 1.5, 2, 3];

// Le strict nécessaire de l'API PDF.js (évite de dépendre de ses types).
interface PdfPage {
  getViewport(options: { scale: number }): { width: number; height: number };
  render(options: {
    canvasContext: CanvasRenderingContext2D;
    viewport: unknown;
    transform?: number[];
  }): { promise: Promise<void> };
}
interface PdfDocument {
  numPages: number;
  getPage(numero: number): Promise<PdfPage>;
  destroy(): Promise<void>;
}
interface PdfJs {
  GlobalWorkerOptions: { workerSrc: string };
  getDocument(source: { url: string }): { promise: Promise<PdfDocument> };
}

let pdfjs: PdfJs | null = null;
let doc: PdfDocument | null = null;
let fichierCourant: string | null = null; // chemin relatif au cache de l'appli
let page = 1;
let niveauZoom = 0;
let ecranRetour: ScreenId = 'home';
let defilementRetour = 0;
let chantier: Promise<void> = Promise.resolve(); // rendus de page l'un après l'autre
let ouverture = 0; // pour ignorer le résultat d'une ouverture dépassée

function element<T extends HTMLElement>(id: string): T | null {
  return document.getElementById(id) as T | null;
}

function enFrancais(): boolean {
  return (navigator.language || 'fr').toLowerCase().startsWith('fr');
}

function estLienPdf(href: string): boolean {
  return /^https?:\/\//i.test(href) && /\.pdf(?:[?#]|$)/i.test(href);
}

function pageDemandee(href: string): number {
  const trouve = /[#&]page=(\d+)/i.exec(href);
  return trouve ? Math.max(1, Number(trouve[1])) : 1;
}

function titreDe(href: string): string {
  try {
    const url = new URL(href);
    // Les serveurs de téléchargement mettent souvent le nom du fichier dans la requête (…?NomFichier=x.pdf).
    const dansLaRequete = /[=/]([^=/&?#]+\.pdf)(?:[&#]|$)/i.exec(`${url.search}${url.hash}`);
    const chemin = decodeURIComponent(url.pathname.split('/').filter(Boolean).pop() ?? '');
    const fichier = dansLaRequete ? decodeURIComponent(dansLaRequete[1]) : chemin;
    return fichier ? `${fichier} — ${url.hostname}` : url.hostname;
  } catch {
    return href;
  }
}

function megaoctets(octets: number): string {
  return (octets / 1_000_000).toLocaleString(enFrancais() ? 'fr-FR' : 'en-GB', { maximumFractionDigits: 1 });
}

function chargerScript(src: string): Promise<void> {
  return new Promise((resolve, reject) => {
    const balise = document.createElement('script');
    balise.src = src;
    balise.onload = () => resolve();
    balise.onerror = () => reject(new Error(`Chargement de ${src} impossible`));
    document.head.appendChild(balise);
  });
}

async function chargerPdfjs(): Promise<PdfJs> {
  if (pdfjs) return pdfjs;
  const global = window as unknown as { pdfjsLib?: PdfJs };
  if (!global.pdfjsLib) await chargerScript(SCRIPT_PDFJS);
  if (!global.pdfjsLib) throw new Error('PDF.js indisponible');
  global.pdfjsLib.GlobalWorkerOptions.workerSrc = WORKER_PDFJS;
  pdfjs = global.pdfjsLib;
  return pdfjs;
}

async function supprimerFichier(chemin: string | null): Promise<void> {
  if (!chemin) return;
  try {
    await Filesystem.deleteFile({ path: chemin, directory: Directory.Cache });
  } catch {
    // déjà supprimé, ou jamais créé
  }
}

// Télécharge le document dans le cache de l'appli (réseau natif, avec progression) et renvoie l'adresse
// que le WebView peut lire.
async function telecharger(url: string, numero: number): Promise<{ chemin: string; adresse: string }> {
  // Fichier directement à la racine du cache : sur Android, `downloadFile` ne crée pas les dossiers
  // manquants (même avec `recursive`) et échoue avec « No such file or directory ».
  const chemin = `saintex-pdf-${Date.now()}.pdf`;
  const fr = enFrancais();
  const ecouteur = await Filesystem.addListener('progress', (avancement) => {
    if (numero !== ouverture) return;
    const total = avancement.contentLength > 0 ? ` / ${megaoctets(avancement.contentLength)} Mo` : '';
    afficherEtat(`${fr ? 'Téléchargement' : 'Downloading'}… ${megaoctets(avancement.bytes)}${total} ${total ? '' : 'Mo'}`.trim());
  });
  try {
    const resultat = await Filesystem.downloadFile({
      url,
      path: chemin,
      directory: Directory.Cache,
      progress: true,
    });
    if (!resultat.path) throw new Error('Téléchargement sans fichier');
    return { chemin, adresse: Capacitor.convertFileSrc(resultat.path) };
  } finally {
    await ecouteur.remove();
  }
}

function afficherEtat(texte: string, erreur = false): void {
  const etat = element('pdf-etat');
  if (!etat) return;
  etat.textContent = texte;
  etat.classList.toggle('error', erreur);
}

function majBarre(): void {
  const indicateur = element('pdf-pages');
  if (indicateur && doc) indicateur.textContent = `${page} / ${doc.numPages}`;
  element<HTMLButtonElement>('btn-pdf-prec')?.toggleAttribute('disabled', page <= 1);
  element<HTMLButtonElement>('btn-pdf-suiv')?.toggleAttribute('disabled', !doc || page >= doc.numPages);
  element<HTMLButtonElement>('btn-pdf-moins')?.toggleAttribute('disabled', niveauZoom <= 0);
  element<HTMLButtonElement>('btn-pdf-plus')?.toggleAttribute('disabled', niveauZoom >= PALIERS_ZOOM.length - 1);
}

async function rendrePage(): Promise<void> {
  const canvas = element<HTMLCanvasElement>('pdf-canvas');
  const zone = element('pdf-zone');
  if (!doc || !canvas || !zone) return;
  const courant = await doc.getPage(page);
  const largeurUtile = zone.clientWidth || window.innerWidth - 40;
  const base = courant.getViewport({ scale: 1 });
  // Zoom 1 = page ajustée à la largeur de l'écran.
  const viewport = courant.getViewport({ scale: (largeurUtile / base.width) * PALIERS_ZOOM[niveauZoom] });
  const ratio = Math.min(window.devicePixelRatio || 1, 2.5);
  canvas.width = Math.floor(viewport.width * ratio);
  canvas.height = Math.floor(viewport.height * ratio);
  canvas.style.width = `${Math.floor(viewport.width)}px`;
  canvas.style.height = `${Math.floor(viewport.height)}px`;
  const contexte = canvas.getContext('2d');
  if (!contexte) return;
  await courant.render({
    canvasContext: contexte,
    viewport,
    transform: ratio !== 1 ? [ratio, 0, 0, ratio, 0, 0] : undefined,
  }).promise;
  majBarre();
}

function afficherPage(): void {
  majBarre();
  chantier = chantier
    .then(rendrePage)
    .catch((erreur) => {
      console.error('Rendu PDF impossible :', erreur);
      afficherEtat(enFrancais() ? 'Cette page ne peut pas être affichée.' : 'This page cannot be displayed.', true);
    });
}

async function fermerDocument(): Promise<void> {
  const ancien = doc;
  const fichier = fichierCourant;
  doc = null;
  fichierCourant = null;
  await ancien?.destroy().catch(() => undefined);
  await supprimerFichier(fichier);
}

async function ouvrirPdf(href: string): Promise<void> {
  const fr = enFrancais();
  const numero = ++ouverture;
  const sansAncre = href.split('#')[0];

  const conseilVisible = !element('screen-conseil')?.classList.contains('hidden');
  ecranRetour = conseilVisible ? 'conseil' : 'home';
  defilementRetour = window.scrollY;

  element('pdf-titre')!.textContent = titreDe(href);
  const externe = element<HTMLAnchorElement>('pdf-externe');
  if (externe) externe.href = href;
  element('pdf-barre')?.classList.add('hidden');
  element('pdf-zone')?.classList.add('hidden');
  afficherEtat(fr ? 'Téléchargement du document…' : 'Downloading the document…');
  showScreen('pdf');
  window.scrollTo(0, 0);
  await fermerDocument();

  let telecharge: { chemin: string; adresse: string } | null = null;
  try {
    const lecteur = await chargerPdfjs();
    telecharge = await telecharger(sansAncre, numero);
    if (numero !== ouverture) {
      await supprimerFichier(telecharge.chemin);
      return;
    }
    afficherEtat(fr ? 'Ouverture du document…' : 'Opening the document…');
    doc = await lecteur.getDocument({ url: telecharge.adresse }).promise;
    fichierCourant = telecharge.chemin;
    if (numero !== ouverture) {
      await fermerDocument();
      return;
    }

    page = Math.min(pageDemandee(href), doc.numPages);
    niveauZoom = 0;
    afficherEtat('');
    element('pdf-barre')?.classList.remove('hidden');
    element('pdf-zone')?.classList.remove('hidden');
    afficherPage();
  } catch (erreur) {
    console.error('Ouverture du PDF impossible :', erreur);
    if (telecharge && fichierCourant !== telecharge.chemin) await supprimerFichier(telecharge.chemin);
    if (numero !== ouverture) return;
    afficherEtat(
      fr
        ? "Impossible d'afficher ce document dans l'application. Vous pouvez l'ouvrir dans le navigateur."
        : 'This document cannot be displayed in the app. You can open it in the browser.',
      true,
    );
  }
}

// Écouteur de clic pour un conteneur de contenu (recommandations, fiches conseil) : sur Android, un lien
// vers un PDF s'ouvre dans le lecteur intégré. Renvoie vrai si le clic a été pris en charge.
export function interceptePdf(event: Event): boolean {
  if (Capacitor.getPlatform() !== 'android') return false;
  const lien = (event.target as Element | null)?.closest('a[href]');
  const href = lien?.getAttribute('href') ?? '';
  if (!lien || !estLienPdf(href)) return false;
  event.preventDefault();
  void ouvrirPdf(href);
  return true;
}

function fermer(): void {
  ouverture++; // ignore un téléchargement encore en cours
  void fermerDocument();
  showScreen(ecranRetour);
  window.scrollTo(0, defilementRetour);
}

export function initPdfScreen(): void {
  element('btn-pdf-retour')?.addEventListener('click', fermer);
  element('btn-pdf-prec')?.addEventListener('click', () => {
    if (doc && page > 1) {
      page -= 1;
      afficherPage();
    }
  });
  element('btn-pdf-suiv')?.addEventListener('click', () => {
    if (doc && page < doc.numPages) {
      page += 1;
      afficherPage();
    }
  });
  element('btn-pdf-moins')?.addEventListener('click', () => {
    if (niveauZoom > 0) {
      niveauZoom -= 1;
      afficherPage();
    }
  });
  element('btn-pdf-plus')?.addEventListener('click', () => {
    if (niveauZoom < PALIERS_ZOOM.length - 1) {
      niveauZoom += 1;
      afficherPage();
    }
  });
}

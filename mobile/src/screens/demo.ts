import { Preferences as CapPreferences } from '@capacitor/preferences';
import type { DemoCatalogue, DemoCommande, DemoZone } from '../types';

// Mode démonstration : pour les comptes « demo » de l'admin, l'accueil propose de « se téléporter » dans une
// zone à risque du cache (présentations, relecteurs des stores) : le téléphone simule alors sa position
// dans la zone choisie et déroule tout le parcours (alerte, zone, conduite à tenir, fiches conseil,
// croquis). Les alertes simulées ne sont ni enregistrées ni doublées par SMS côté serveur.
//
// Dialogue avec le module natif (Demo.kt) par le stockage partagé de Capacitor :
// - lecture de `saintex_demo` : le catalogue des zones et la simulation en cours (écrits par le natif) ;
// - écriture de `saintex_demo_commande` : une commande simuler / rejouer / reel.
// Un compte normal n'a rien dans `saintex_demo` (ou `actif: false`) : tout l'écran reste masqué.
const DEMO_KEY = 'saintex_demo';
const COMMANDE_KEY = 'saintex_demo_commande';
const INTERVALLE_RAFRAICHISSEMENT_MS = 2000;

let derniereSignature: string | null = null;
let catalogue: DemoCatalogue | null = null;

function echapper(texte: string): string {
  return texte.replace(/[&<>"']/g, (c) => `&#${c.charCodeAt(0)};`);
}

function enFrancais(): boolean {
  return (navigator.language || 'fr').toLowerCase().startsWith('fr');
}

async function lireCatalogue(): Promise<{ brut: string; catalogue: DemoCatalogue | null }> {
  const { value } = await CapPreferences.get({ key: DEMO_KEY });
  if (!value) return { brut: '', catalogue: null };
  try {
    return { brut: value, catalogue: JSON.parse(value) as DemoCatalogue };
  } catch (error) {
    console.error('Catalogue de démonstration illisible :', error);
    return { brut: value, catalogue: null };
  }
}

async function envoyer(action: DemoCommande['action'], zoneId: number | null = null): Promise<void> {
  const commande: DemoCommande = { action, zone_id: zoneId, nonce: `${Date.now()}-${Math.random()}` };
  await CapPreferences.set({ key: COMMANDE_KEY, value: JSON.stringify(commande) });
  // Le natif republie le catalogue une fois la commande traitée ; on relit sans attendre le prochain cycle.
  window.setTimeout(() => void renderDemo(true), 700);
}

function rendreListe(): void {
  const liste = document.getElementById('demo-liste');
  const filtre = (document.getElementById('demo-filtre') as HTMLInputElement | null)?.value.trim().toLowerCase() ?? '';
  if (!liste || !catalogue) return;

  const fr = enFrancais();
  const choisie = catalogue.simulation?.zone_id ?? null;
  const zones: DemoZone[] = (catalogue.zones ?? []).filter(
    (zone) =>
      filtre === '' ||
      zone.nom.toLowerCase().includes(filtre) ||
      zone.risques.some((risque) => risque.toLowerCase().includes(filtre)),
  );

  liste.innerHTML = zones.length
    ? zones
        .map(
          (zone) => `
        <button class="demo-zone${zone.id === choisie ? ' selectionnee' : ''}" data-zone="${zone.id}">
          <span class="demo-zone-nom">${echapper(zone.nom)}</span>
          <span class="demo-zone-risques">${echapper(zone.risques.join(', '))}</span>
        </button>`,
        )
        .join('')
    : `<p class="note">${fr ? 'Aucune zone ne correspond.' : 'No matching area.'}</p>`;
}

export async function renderDemo(forcer = false): Promise<void> {
  const section = document.getElementById('demo-section');
  const resume = document.getElementById('demo-resume');
  if (!section || !resume) return;

  const lu = await lireCatalogue();
  if (!forcer && lu.brut === derniereSignature) return;
  derniereSignature = lu.brut;
  catalogue = lu.catalogue;

  if (!catalogue || !catalogue.actif) {
    section.classList.add('hidden');
    return;
  }
  section.classList.remove('hidden');

  const fr = enFrancais();
  const simulation = catalogue.simulation;
  resume.textContent = simulation
    ? `${fr ? 'Mode démonstration — position simulée' : 'Demo mode — simulated position'} : ${simulation.nom}`
    : `${fr ? 'Mode démonstration — position réelle' : 'Demo mode — real position'}`;
  section.classList.toggle('simulee', !!simulation);

  (document.getElementById('btn-demo-rejouer') as HTMLButtonElement | null)?.toggleAttribute('disabled', !simulation);
  (document.getElementById('btn-demo-reel') as HTMLButtonElement | null)?.toggleAttribute('disabled', !simulation);
  rendreListe();
}

export function initDemoScreen(): void {
  document.getElementById('demo-filtre')?.addEventListener('input', rendreListe);

  document.getElementById('demo-liste')?.addEventListener('click', (event) => {
    const bouton = (event.target as Element | null)?.closest('button[data-zone]');
    const zone = Number(bouton?.getAttribute('data-zone'));
    if (!bouton || Number.isNaN(zone)) return;
    envoyer('simuler', zone).catch((error) => console.error('Commande de démonstration :', error));
  });
  document.getElementById('btn-demo-rejouer')?.addEventListener('click', () => {
    envoyer('rejouer').catch((error) => console.error('Commande de démonstration :', error));
  });
  document.getElementById('btn-demo-reel')?.addEventListener('click', () => {
    envoyer('reel').catch((error) => console.error('Commande de démonstration :', error));
  });

  const rafraichir = () => {
    if (document.visibilityState !== 'visible') return;
    renderDemo().catch((error) => console.error("Impossible d'afficher la démonstration :", error));
  };
  document.addEventListener('visibilitychange', rafraichir);
  window.setInterval(rafraichir, INTERVALLE_RAFRAICHISSEMENT_MS);
}

import Foundation

/// Persistance locale du module natif : cache des zones, dates du contrat,
/// état de détection, file d'attente des rapports d'alerte, journal d'essai.
/// Tout est utilisé depuis le thread principal.
///
/// Aucune position n'est jamais écrite ici (spec §7 : minimisation maximale).
final class SaintexStore {
    static let shared = SaintexStore()

    private let defaults = UserDefaults.standard
    private let dossier: URL
    private let fichierCache: URL
    private let fichierJournal: URL

    private(set) var cache: CacheMondial?

    private enum Cle {
        // Même clé que la coque Capacitor : @capacitor/preferences écrit dans
        // UserDefaults.standard avec le préfixe "CapacitorStorage." (vérifié
        // dans node_modules/@capacitor/preferences/ios/.../Preferences.swift).
        static let jeton = "CapacitorStorage.saintex_api_token"
        static let dernierContact = "saintex.native.dernierContact"
        static let contratDebut = "saintex.native.contratDebut"
        static let contratExpiration = "saintex.native.contratExpiration"
        static let zonesActives = "saintex.native.zonesActives"  // ancien format (ensemble d'identifiants)
        static let etatsZones = "saintex.native.etatsZones"
        static let delaiRappel = "saintex.native.delaiRappel"
        static let rapports = "saintex.native.rapportsEnAttente"
        // Synthèse des risques à la position actuelle, lue par l'accueil de la coque Capacitor
        // (même préfixe que le jeton ; clé JS : "saintex_zones_actuelles").
        static let zonesAffichees = "CapacitorStorage.saintex_zones_actuelles"
        // Mode démonstration : catalogue écrit pour la coque web, commande écrite par elle (clés JS
        // « saintex_demo » et « saintex_demo_commande »), et mémorisation locale du drapeau et de la
        // simulation en cours.
        static let catalogueDemo = "CapacitorStorage.saintex_demo"
        static let commandeDemo = "CapacitorStorage.saintex_demo_commande"
        static let demo = "saintex.native.demo"
        static let demoSimulation = "saintex.native.demoSimulation"
    }

    private init() {
        let fm = FileManager.default
        let support = fm.urls(for: .applicationSupportDirectory, in: .userDomainMask)[0]
        dossier = support.appendingPathComponent("Saintex", isDirectory: true)
        try? fm.createDirectory(at: dossier, withIntermediateDirectories: true)
        fichierCache = dossier.appendingPathComponent("cache.json")

        // Journal d'essai dans Documents : lisible depuis l'app Fichiers de
        // l'iPhone (UIFileSharingEnabled, cf. Info.plist) — PROTOTYPE.
        let documents = fm.urls(for: .documentDirectory, in: .userDomainMask)[0]
        fichierJournal = documents.appendingPathComponent("saintex-journal.txt")

        if let data = try? Data(contentsOf: fichierCache) {
            cache = try? JSONDecoder().decode(CacheMondial.self, from: data)
        }

        // Migration : l'ancien format ne gardait que l'ensemble des endémies actives. On en
        // fait des séjours en cours, pour ne pas réalerter d'une zone où l'on se trouvait déjà.
        if defaults.data(forKey: Cle.etatsZones) == nil,
           let anciens = defaults.array(forKey: Cle.zonesActives) as? [Int] {
            let maintenant = Date()
            etatsZones = Dictionary(uniqueKeysWithValues: anciens.map {
                ($0, EtatZone(entreeLe: maintenant, sortieVueLe: nil))
            })
            defaults.removeObject(forKey: Cle.zonesActives)
        }
    }

    // MARK: - Jeton, contrat, contact

    var apiToken: String? {
        let valeur = defaults.string(forKey: Cle.jeton)
        return (valeur?.isEmpty ?? true) ? nil : valeur
    }

    var dernierContact: Date? {
        get { defaults.object(forKey: Cle.dernierContact) as? Date }
        set { defaults.set(newValue, forKey: Cle.dernierContact) }
    }

    var contrat: ContratInfo? {
        get {
            let debut = defaults.string(forKey: Cle.contratDebut)
            let expiration = defaults.string(forKey: Cle.contratExpiration)
            if debut == nil && expiration == nil { return nil }
            return ContratInfo(debut: debut, expiration: expiration)
        }
        set {
            defaults.set(newValue?.debut, forKey: Cle.contratDebut)
            defaults.set(newValue?.expiration, forKey: Cle.contratExpiration)
        }
    }

    // MARK: - Cache

    func enregistrerCache(_ nouveau: CacheMondial) {
        cache = nouveau
        do {
            let data = try JSONEncoder().encode(nouveau)
            try data.write(to: fichierCache, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
        } catch {
            journal("Écriture du cache impossible : \(error.localizedDescription)")
        }
    }

    // MARK: - Séjours en zone à risque

    /// Séjours en cours par endémie (cf. Sejours.swift) : permet de ne signaler que les
    /// NOUVELLES entrées, de rappeler un séjour prolongé et d'ignorer les oscillations
    /// de position autour d'un bord de zone.
    var etatsZones: [Int: EtatZone] {
        get {
            guard let data = defaults.data(forKey: Cle.etatsZones) else { return [:] }
            return (try? JSONDecoder().decode([Int: EtatZone].self, from: data)) ?? [:]
        }
        set {
            defaults.set(try? JSONEncoder().encode(newValue), forKey: Cle.etatsZones)
        }
    }

    /// Délai de rappel choisi par le voyageur, mis à jour à chaque contact avec le serveur.
    var delaiRappel: DelaiRappel {
        get { DelaiRappel(rawValue: defaults.string(forKey: Cle.delaiRappel) ?? "") ?? .defaut }
        set { defaults.set(newValue.rawValue, forKey: Cle.delaiRappel) }
    }

    // MARK: - Synthèse pour l'écran d'accueil

    /// Écrit les risques de la position actuelle (JSON) pour l'accueil. Aucune coordonnée.
    func publierZonesAffichees(_ zones: ZonesAffichees) {
        guard let data = try? JSONEncoder().encode(zones),
              let texte = String(data: data, encoding: .utf8) else { return }
        defaults.set(texte, forKey: Cle.zonesAffichees)
    }

    // MARK: - Mode démonstration (cf. CacheModels.swift et src/screens/demo.ts)

    /// Compte de démonstration, selon le dernier contact avec le serveur.
    var demo: Bool {
        get { defaults.bool(forKey: Cle.demo) }
        set { defaults.set(newValue, forKey: Cle.demo) }
    }

    /// Zone dans laquelle la position est actuellement SIMULÉE (point fictif choisi par la
    /// démonstration), ou nil.
    var demoSimulation: SimulationDemo? {
        get {
            guard let data = defaults.data(forKey: Cle.demoSimulation) else { return nil }
            return try? JSONDecoder().decode(SimulationDemo.self, from: data)
        }
        set {
            if let valeur = newValue {
                defaults.set(try? JSONEncoder().encode(valeur), forKey: Cle.demoSimulation)
            } else {
                defaults.removeObject(forKey: Cle.demoSimulation)
            }
        }
    }

    /// Écrit le catalogue des zones de démonstration pour la coque web.
    func publierDemo(_ catalogue: CatalogueDemo) {
        guard let data = try? JSONEncoder().encode(catalogue),
              let texte = String(data: data, encoding: .utf8) else { return }
        defaults.set(texte, forKey: Cle.catalogueDemo)
    }

    /// Dernière commande de démonstration écrite par la coque web, ou nil.
    var commandeDemo: String? {
        return defaults.string(forKey: Cle.commandeDemo)
    }

    // MARK: - Rapports d'alerte en attente de remontée

    var rapportsEnAttente: [RapportAlerte] {
        get {
            guard let data = defaults.data(forKey: Cle.rapports) else { return [] }
            return (try? JSONDecoder().decode([RapportAlerte].self, from: data)) ?? []
        }
        set {
            defaults.set(try? JSONEncoder().encode(newValue), forKey: Cle.rapports)
        }
    }

    func ajouterRapport(_ rapport: RapportAlerte) {
        rapportsEnAttente = rapportsEnAttente + [rapport]
    }

    func retirerRapports(ids: [String]) {
        guard !ids.isEmpty else { return }
        let acquittes = Set(ids.map { $0.lowercased() })
        rapportsEnAttente = rapportsEnAttente.filter { !acquittes.contains($0.id.lowercased()) }
    }

    // MARK: - Journal d'essai (PROTOTYPE)

    private static let formatJournal: DateFormatter = {
        let f = DateFormatter()
        f.dateFormat = "yyyy-MM-dd HH:mm:ss"
        return f
    }()

    /// Ajoute une ligne au journal. Ne JAMAIS y mettre de coordonnées.
    func journal(_ message: String) {
        let ligne = "\(SaintexStore.formatJournal.string(from: Date()))  \(message)\n"
        NSLog("[Saintex] %@", message)
        guard let data = ligne.data(using: .utf8) else { return }
        let fm = FileManager.default
        if fm.fileExists(atPath: fichierJournal.path) {
            if let handle = try? FileHandle(forWritingTo: fichierJournal) {
                handle.seekToEndOfFile()
                handle.write(data)
                try? handle.close()
            }
            if let taille = (try? fm.attributesOfItem(atPath: fichierJournal.path))?[.size] as? Int, taille > 256_000,
               let contenu = try? Data(contentsOf: fichierJournal) {
                try? contenu.suffix(128_000).write(to: fichierJournal, options: .atomic)
            }
        } else {
            try? data.write(to: fichierJournal, options: .atomic)
        }
    }
}

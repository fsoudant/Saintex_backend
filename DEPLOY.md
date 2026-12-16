# Déploiement d'un nouveau lot — Mac de démo (saintex.myddns.me)

Ce guide couvre la mise à jour du backend Saintex sur le Mac de démonstration
(macOS 12.7.6, Apache + Gunicorn + PostgreSQL/PostGIS local via Postgres.app),
distinct du déploiement automatique sur Render.

## Tronc commun (à faire à chaque fois)

```bash
cd ~/Documents/GitHub/Saintex_backend
git pull
```

Active le venv du projet — nécessaire pour toute commande `python`/`pip`/
`manage.py` plus bas dans ce guide (migrations, gunicorn, etc.) :

```bash
source .venv/bin/activate
```

Regarde ce qui a changé avant de continuer :

```bash
git log --oneline -5
git diff HEAD~1 HEAD --stat
```

Deux questions à se poser à la lecture du diff :
- `requirements.txt` a-t-il changé ?
- Y a-t-il de nouveaux fichiers dans un dossier `migrations/` (`clients/migrations/`, `risks/migrations/`) ?

Si `requirements.txt` a changé (le venv est déjà actif depuis l'étape
ci-dessus) :

```bash
pip install -r requirements.txt
```

**Piège connu sur ce Mac** : le CPU est trop ancien pour les wheels NumPy
précompilées de PyPI (elles exigent le jeu d'instructions x86-64-v2 /
SSE4.2). Si `pip install` réinstalle NumPy et que l'admin Django plante au
démarrage avec une erreur du type *"NumPy was built with baseline
optimizations... but your machine doesn't support"*, relancer :

```bash
pip install numpy --no-binary numpy \
  --config-settings=setup-args="-Dcpu-baseline=native" \
  --config-settings=setup-args="-Dcpu-dispatch=none"
```
## Vérifier les migrations avant de migrer

Les migrations de ce projet sont parfois écrites à la main plutôt que générées par
`makemigrations` (pas de shell disponible sur toutes les machines de travail) : il faut
donc vérifier qu'aucune migration ne manque avant chaque déploiement.

1. **Vérification (ne modifie rien) :**
```bash
   python manage.py makemigrations --check --dry-run
```
   - Sort silencieusement avec le code 0 → rien ne manque, tu peux passer directement à `migrate`.
   - Affiche des changements détectés → une migration manque : passe à l'étape 2 avant de continuer.

2. **Génération (si l'étape 1 a détecté quelque chose) :**
```bash
   python manage.py makemigrations
```
   Crée le(s) fichier(s) de migration manquant(s) avec les noms exacts calculés par Django
   (ex. noms d'index basés sur un hash). Relance ensuite l'étape 1 pour confirmer que tout
   est désormais couvert (code 0).

3. **Commit du fichier généré, si l'étape 2 a eu lieu sur le Mac Web :**
```bash
   git add <chemin_du_fichier_de_migration_généré>
   git commit -m "Migration : <description>"
   git push
```
   Sans ce commit/push, la machine de dev restera désynchronisée sur ce fichier au prochain
   `git pull`.


## Cas A — Lot sans impact sur la base de données

(correctifs, nouvelle vue, logique métier, évolutions mobile...)

```bash
sudo launchctl kickstart -k system/com.saintex.gunicorn
```

Rien d'autre. Apache ne fait que relayer vers Gunicorn (reverse proxy), pas
besoin d'y toucher.

## Cas B — Lot avec migrations Django

(nouveau champ, nouvelle table, modification de contrainte...)

```bash
python manage.py migrate
sudo launchctl kickstart -k system/com.saintex.gunicorn
```

Contrairement à Render (où `migrate` tourne automatiquement au déploiement),
ici c'est une étape manuelle, à faire juste après le `pip install`.

⚠️ **Vigilance** : si une migration future renomme ou supprime une colonne
déjà peuplée de données locales, `migrate` peut échouer ou faire perdre des
données. Pas de procédure générique — lire le contenu de la migration avant
de la lancer, et sauvegarder au besoin (`pg_dump` de `saintex_local` avant
d'appliquer).

## Cas C — Nouvelles données côté Neon (sans changement de code/schéma)

La base locale (`saintex_local`) est un **instantané figé**, pas une
réplique synchronisée avec Neon. Si de nouvelles zones/endémies sont
ajoutées en prod (par le médecin via l'admin, par exemple), ce Mac ne le
sait pas automatiquement.

Pour rafraîchir, refaire un export/import ciblé sur les tables `risks_*` :

```bash
/Applications/Postgres.app/Contents/Versions/18/bin/pg_dump "URL_NEON" -Fc -f saintex_neon_export.dump
/Applications/Postgres.app/Contents/Versions/18/bin/pg_restore -l saintex_neon_export.dump > restore_list.txt

# Sélection positive des tables métier uniquement (exclut auth_*/django_*/neon_auth.*)
grep -E "TABLE DATA public (risks_pays|risks_risque|risks_conduiteatenir|risks_zone|risks_endemie|clients_utilisateur|clients_pushtoken|clients_preferencechangelog|clients_vaccinationrisque|clients_userriskzonestatus|clients_notificationlog) " restore_list.txt > restore_list_business.txt
grep -E "SEQUENCE SET public (risks_pays|risks_zone|risks_endemie|clients_utilisateur|clients_pushtoken|clients_preferencechangelog|clients_vaccinationrisque|clients_userriskzonestatus|clients_notificationlog)_id_seq" restore_list.txt >> restore_list_business.txt

/Applications/Postgres.app/Contents/Versions/18/bin/pg_restore --data-only --disable-triggers -L restore_list_business.txt -d saintex_local saintex_neon_export.dump
```

⚠️ Si les données existent déjà localement, attends-toi à des erreurs de clé
primaire dupliquée sur les tables déjà peuplées (`pg_restore` les ignore et
continue) — pas grave en soi, mais à traiter au cas par cas plutôt que par
une procédure automatique pour l'instant. Voir aussi `restore_list.txt` /
`saintex_neon_export.dump` : à garder hors du dépôt Git (déjà dans
`.gitignore`).

## Cas D — Planifier le watchdog « appli silencieuse » (une seule fois)

La relance « appli silencieuse » (spec §8 : 7 h sans contact, puis toutes les 6 h)
est la commande `watchdog_relance_silence`. Sur Render, c'est un Cron Job ; sur ce
Mac, rien ne la lance tant qu'on n'a pas installé le LaunchDaemon ci-dessous
(sans lui, aucune relance ne part, quelle que soit la durée du silence).

Le fichier de référence est `deploy/com.saintex.watchdog.plist` (toutes les
15 minutes). **Avant de l'installer**, compare ses chemins et son `UserName` avec
`/Library/LaunchDaemons/com.saintex.gunicorn.plist` et ajuste-les si besoin.

1. Tester la commande à la main (venv actif, dans le dépôt) :

```bash
python manage.py watchdog_relance_silence
```

   « Aucun utilisateur en silence à relancer. » ou « N utilisateur(s) relancé(s) »
   : dans les deux cas elle fonctionne. Les envois étant simulés tant que les
   prestataires SMS/email ne sont pas choisis, les relances apparaissent
   uniquement dans le journal des notifications de l'admin.

2. Installer et démarrer le LaunchDaemon :

```bash
sudo cp deploy/com.saintex.watchdog.plist /Library/LaunchDaemons/
sudo chown root:wheel /Library/LaunchDaemons/com.saintex.watchdog.plist
sudo chmod 644 /Library/LaunchDaemons/com.saintex.watchdog.plist
sudo launchctl bootstrap system /Library/LaunchDaemons/com.saintex.watchdog.plist
```

3. Vérifier :

```bash
sudo launchctl print system/com.saintex.watchdog | grep -E "state|last exit|runs"
tail -20 logs/watchdog.log logs/watchdog-error.log
```

   Après modification du `.plist` : `sudo launchctl bootout system/com.saintex.watchdog`
   puis de nouveau la commande `bootstrap`.

## Certificat Let's Encrypt — fonctionnement et dépannage

**Comment ça marche sur ce Mac**

- Certbot est installé dans un environnement Python dédié : `/Users/francois/certbot-env`
  (exécutable : `/Users/francois/certbot-env/bin/certbot`). Il ne dépend pas du `.venv` du projet.
- Validation par `webroot` : le dossier est `/Library/WebServer/Documents`
  (clé `webroot_path` de `/etc/letsencrypt/renewal/saintex.myddns.me.conf` ; la virgule
  finale de cette ligne est normale, Certbot l'écrit comme une liste).
- Le LaunchDaemon `com.saintex.certbot-renew` lance `certbot renew --quiet` à 3 h 17 et 15 h 17,
  avec `--deploy-hook "launchctl kickstart -k system/com.saintex.apache"`.
- Journaux : `/var/log/certbot-renew.log` (avec `--quiet`, il reste **vide** quand tout va bien :
  tout ce qui s'y écrit est une erreur) et `/var/log/letsencrypt/letsencrypt.log` (détail de Certbot).

**Règle Apache indispensable**

Dans `/private/etc/apache2/extra/httpd-vhosts.conf`, le `VirtualHost *:443` doit contenir
`ProxyPass /.well-known/acme-challenge/ !` **avant** `ProxyPass / http://127.0.0.1:8000/`.
Sans elle, Let's Encrypt suit la redirection HTTP → HTTPS, tombe sur Gunicorn et reçoit un 404 :
le renouvellement échoue (« Invalid response ... 404 », `Server: gunicorn`). Apache applique la
première règle qui correspond : l'ordre des lignes compte.

Après toute modification de ce fichier :

```bash
sudo apachectl configtest        # doit répondre « Syntax OK »
sudo launchctl kickstart -k system/com.saintex.apache
```

**Vérifier que tout est en ordre**

```bash
# Certificat présenté par le serveur (notAfter doit être dans le futur)
echo | openssl s_client -connect saintex.myddns.me:443 -servername saintex.myddns.me 2>/dev/null | openssl x509 -noout -dates

# Certificat sur le disque (peut être plus récent que celui servi)
sudo openssl x509 -in /etc/letsencrypt/live/saintex.myddns.me/fullchain.pem -noout -dates

# Certbot fonctionne-t-il ? Le daemon est-il sain ?
/Users/francois/certbot-env/bin/certbot --version
sudo launchctl print system/com.saintex.certbot-renew | grep -E "state|last exit|runs"
```

Si le certificat sur le disque est récent mais que le serveur en présente un ancien, Apache ne l'a
pas rechargé : `sudo launchctl kickstart -k system/com.saintex.apache`.

**Renouveler à la main**

```bash
sudo /Users/francois/certbot-env/bin/certbot renew --deploy-hook "launchctl kickstart -k system/com.saintex.apache"
```

Utiliser ce hook-là : `apachectl graceful` ne rechargeait pas le daemon Apache personnalisé
(constaté le 15/12/2026 : le nouveau certificat était sur le disque mais l'ancien restait servi).

**Tester la validation sans attendre**

```bash
sudo mkdir -p /Library/WebServer/Documents/.well-known/acme-challenge
echo ok | sudo tee /Library/WebServer/Documents/.well-known/acme-challenge/test.txt
curl -ik https://localhost/.well-known/acme-challenge/test.txt   # attendu : 200 et « ok », pas « Server: gunicorn »
sudo rm /Library/WebServer/Documents/.well-known/acme-challenge/test.txt
```

**Modifier le `.plist` du daemon**

Toujours décharger avant de recharger, sinon `bootstrap` échoue avec « 5: Input/output error » :

```bash
sudo launchctl bootout system/com.saintex.certbot-renew
sudo nano /Library/LaunchDaemons/com.saintex.certbot-renew.plist
plutil -lint /Library/LaunchDaemons/com.saintex.certbot-renew.plist   # doit répondre « OK »
sudo launchctl bootstrap system /Library/LaunchDaemons/com.saintex.certbot-renew.plist
```

⚠️ Dans un `StartCalendarInterval`, un champ absent signifie « tous » : un bloc avec seulement
`Hour` lancerait le daemon **chaque minute** de cette heure. Toujours donner `Hour` **et** `Minute`.

**Incident du 15/12/2026 (certificat expiré, renouvellement en échec depuis environ un mois)**

Trois causes cumulées, à connaître si le problème revient :

1. Certbot ne démarrait plus : le module `cryptography` de `certbot-env` cherchait
   `/usr/local/opt/openssl@3/lib/libssl.3.dylib` (fourni par Homebrew), disparu après une mise à jour.
   Réparation : reconstruire `cryptography` avec son propre OpenSSL, sans passer par Homebrew :

   ```bash
   /Users/francois/certbot-env/bin/pip install --upgrade --force-reinstall --no-deps --only-binary=cryptography cryptography
   ```

   Ce Mac est sur une configuration non supportée par Homebrew (Tier 3) : éviter
   `brew autoremove` et les mises à jour en bloc ici, et ne pas faire dépendre Certbot de paquets Homebrew.
2. Apache relayait aussi `/.well-known/acme-challenge/` vers Gunicorn (voir la règle ci-dessus).
3. Le `.plist` lançait le daemon chaque minute à 3 h et à 15 h (champ `Minute` manquant).

Si le renouvellement échoue pour une raison **réseau** (et non pour l'une de celles-ci), vérifier
dans cet ordre : le nom `saintex.myddns.me` résout-il vers l'IP publique actuelle
(`dig +short saintex.myddns.me` comparé à `curl ifconfig.me`) ? le nom est-il toujours actif chez
No-IP (nom gratuit : No-IP envoie chaque mois un e-mail de confirmation, auquel il faut répondre
pour que le nom reste actif — sans réponse, le nom est désactivé et le renouvellement du
certificat échoue) ?
le port 80 est-il toujours redirigé par la LiveBox ?

**À mettre en place** : une alerte d'expiration du certificat (Uptime Kuma, UptimeRobot ou
équivalent), qui prévienne bien avant l'échéance. Le renouvellement automatique avait échoué
sans que rien ne le signale.

## Aide-mémoire — commandes de vérification

```bash
# État des trois LaunchDaemons
sudo launchctl print system/com.saintex.apache | grep state
sudo launchctl print system/com.saintex.gunicorn | grep state
sudo launchctl print system/com.saintex.certbot-renew | grep state
sudo launchctl print system/com.saintex.watchdog | grep state

# Ports en écoute
sudo lsof -iTCP -sTCP:LISTEN -P | grep httpd

# Logs
tail -50 /var/log/apache2/saintex-error.log
tail -50 ~/Documents/GitHub/Saintex_backend/logs/gunicorn-error.log

# Test local avant de blâmer le réseau/LiveBox
curl -vk https://localhost/
```

## Infrastructure de référence

- Domaine : `saintex.myddns.me` (No-IP, DynDNS activé sur la LiveBox, ports
  80/443 redirigés vers l'IP fixe du Mac)
- Certificat Let's Encrypt : renouvellement automatique via
  `/Library/LaunchDaemons/com.saintex.certbot-renew.plist` (2×/jour, à 3 h 17 et 15 h 17,
  `--deploy-hook "launchctl kickstart -k system/com.saintex.apache"`) — voir la section
  « Certificat Let's Encrypt » ci-dessus pour le fonctionnement et le dépannage
- Apache : reverse proxy HTTPS → `127.0.0.1:8000` (sauf `/.well-known/acme-challenge/`, servi par
  Apache lui-même pour Let's Encrypt), daemon perso
  `/Library/LaunchDaemons/com.saintex.apache.plist` (le daemon Apple natif
  est bloqué par SIP sur cette machine)
- Gunicorn : `/Library/LaunchDaemons/com.saintex.gunicorn.plist`, tourne
  sous l'utilisateur `francois` (pas root)
- Base : PostgreSQL/PostGIS local via Postgres.app, connexion par socket
  Unix (`postgres://francois@/saintex_local?host=/tmp`) plutôt que TCP,
  pour éviter la popup macOS "Réseau local" qui bloque le démarrage
  automatique via `launchd`

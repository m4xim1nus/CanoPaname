# CanoPaname

> Pokédex botanique des arbres de Paris. App Android, single-player, 100 % local.

App Android pour partir à la chasse aux arbres remarquables de Paris, collectionner les espèces, et redécouvrir la ville par sa canopée. Inspirée de Pokémon GO et Space Invaders, mais avec de **vrais** arbres : ceux du dataset [OpenData Paris « les-arbres »](https://opendata.paris.fr/explore/dataset/les-arbres/) (près de 220 000 arbres géolocalisés, dont environ 180 « remarquables »).

> **Statut** : dernière version publiée [v1.6.0](https://github.com/m4xim1nus/CanoPaname/releases/latest). La chasse audio et les derniers correctifs sont dans `main`, pas encore publiés (voir [ROADMAP.md](ROADMAP.md)). Usage personnel + family & friends. Repo public pour transparence et Obtainium ; pas de PR externe acceptée à ce stade.
>
> **iPhone ou navigateur** : une version web existe sur [canopaname.org](https://canopaname.org).

<p align="center">
  <img src="docs/screenshots/01-onboarding.png" width="240" alt="Écran d'accueil"/>
  <img src="docs/screenshots/02-carte.png" width="240" alt="Carte des arbres parisiens"/>
  <img src="docs/screenshots/03-arboretum.png" width="240" alt="Catalogue Arboretum"/>
  <img src="docs/screenshots/04-espece.png" width="240" alt="Fiche espèce"/>
  <img src="docs/screenshots/05-remarquables.png" width="240" alt="Catalogue Remarquables"/>
  <img src="docs/screenshots/06-profil.png" width="240" alt="Profil et progression"/>
</p>

## Ce que c'est

Près de 220 000 arbres parisiens géolocalisés sur une carte plein écran, près de 800 espèces identifiées, 200 genres, environ 180 arbres remarquables à dénicher. Capture par proximité (< 30 m) avec une photo prise depuis l'app. La carte se colore au fil de tes découvertes. Mode chasse ★ pour pister le remarquable le plus proche, avec un guidage vocal écran éteint (prochaine version), Catalogue à 2 niveaux *Catalogue* / *Mes captures*, fiches genre, badges (dont familles « Familier » par genre et par arrondissement), suivi de progression sur le Profil, export ZIP. Pensé family & friends, pas de classement, pas de social.

## Pourquoi

- Les arbres sont déjà là, déjà géolocalisés, déjà documentés (espèce, hauteur, circonférence, date de plantation, statut remarquable).
- Pas besoin de licence IP, pas besoin de serveur de spawning, pas besoin de Google Play Services.

## Installation (Android 8.0+)

Sur iPhone ou sur ordinateur, passe par la version web : [canopaname.org](https://canopaname.org).

- **Via Obtainium** (recommandé) : ajouter ce repo `https://github.com/m4xim1nus/CanoPaname` dans Obtainium, source « GitHub ». Mises à jour automatiques aux nouveaux tags.
- **APK direct** : [dernière release](https://github.com/m4xim1nus/CanoPaname/releases/latest) → `canopaname-vX.Y.Z-release.apk`.
- **Vérifier la signature** : `apksigner verify --print-certs canopaname-vX.Y.Z-release.apk` — fingerprint SHA-256 publié dans la note de chaque Release.

## Permissions

- **Position** : te situer sur la carte, mesurer les < 30 m d'un arbre pour autoriser la capture, guider la chasse. Jamais envoyée.
- **Caméra** : photographier l'arbre capturé. Photo stockée localement.
- **Notifications** (Android 13+) et **service de localisation au premier plan** : chasse audio seulement (prochaine version), pour guider écran éteint et garder un bouton « Arrêter » sous la main.
- **Vibrer** : retour haptique court à la capture.

## Données et vie privée

Tout reste sur ton téléphone. Pas de cloud, pas de compte, pas de tracker. Tuiles cartographiques OpenStreetMap via OpenFreeMap, sans compte ni identifiant. La voix de la chasse audio est celle du moteur vocal de ton téléphone. Détails dans [PRIVACY.md](PRIVACY.md).

## FAQ

- *Pourquoi pas le Play Store ?* — Pas de Google Play Services requis. GrapheneOS first.
- *Mes captures, je peux les exporter ?* — Profil → Sauvegarde → Exporter (ZIP). Le fichier contient tes photos et la position GPS de chaque capture : à garder pour toi.
- *Le dataset bouge ?* — Mis à jour aux releases majeures (re-cuit dans l'APK, pas de download au runtime).
- *Pourquoi pas de PR externe ?* — App perso family & friends. Le repo est public pour la transparence et Obtainium ; pour un fix ou une suggestion, ouvre une issue.

## Attributions

- Données arbres : Ville de Paris, OpenData (licence ODbL).
- Cartographie : OpenFreeMap, OpenStreetMap contributors (ODbL).
- Résumés d'espèces : Wikipedia FR (CC BY-SA 4.0).
- Police Fraunces : Undercase Type (OFL 1.1).
- Bibliothèques : MapLibre (BSD-2), Compose / Material 3 / AndroidX (Apache 2.0).

Détails complets dans [NOTICE.md](NOTICE.md).

## Licence

[MIT](LICENSE).

## Développement

Voir [CLAUDE.md](CLAUDE.md) pour la stack, les commandes et les conventions ; [ROADMAP.md](ROADMAP.md) pour l'historique des phases.

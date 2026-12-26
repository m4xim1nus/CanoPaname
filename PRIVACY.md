# Confidentialité

CanoPaname est une application 100 % locale. Tout ce que tu fais — captures, photos, progression, badges — reste sur ton téléphone.

## Ce qui est stocké, et où

- **Captures** (arbre, espèce, état de l'arbre, date et position GPS du téléphone au moment de la photo) : base SQLite privée à l'app.
- **Photos** : `Android/data/app.arbre/files/captures/`, supprimées à la désinstallation. La position GPS et la signature de l'appareil sont retirées des métadonnées de l'image.
- **Préférences** : DataStore privé (onboarding vu, intro splash vue, message sur les variantes lu, radar masqué, alerte « espèce nouvelle »).

La sauvegarde automatique d'Android est désactivée pour l'app : rien ne part vers un cloud à ton insu.

## Ce qui n'est jamais fait

- Aucun envoi vers un serveur, aucune télémétrie, aucun analytics.
- Aucun compte, aucune authentification.
- Aucun service Google requis (pensé pour GrapheneOS).

## Connexions réseau

- **Tuiles cartographiques** : `tiles.openfreemap.org` (OpenStreetMap, sans identifiant). C'est le seul appel réseau de l'app. Comme tout serveur web, il voit ton adresse IP et la zone de carte demandée.
- Le dataset des arbres et les fiches Wikipedia FR sont **embarqués dans l'APK** au build, pas téléchargés.
- Les liens (Wikipedia, fiches PDF, crédits photo, moteur vocal) s'ouvrent dans ton navigateur, seulement si tu les touches.

## Chasse audio

Un guidage vocal vers les arbres remarquables, que tu lances et arrêtes toi-même. _Pas encore dans la version publiée (1.6.0) ; arrive avec la suivante._

- **Position écran éteint** : tant que la chasse est active, un service de localisation au premier plan suit ta position, y compris écran éteint ou app balayée des récents. Les positions servent à calculer la distance et la direction ; elles ne sont ni enregistrées ni envoyées.
- **Notification permanente** : elle signale que le service tourne et porte le bouton « Arrêter ». Elle est visible sur l'écran de verrouillage. Sans cette autorisation, la chasse audio ne démarre pas.
- **Synthèse vocale** : l'app confie les phrases (« Arbre remarquable à 120 mètres… ») au moteur vocal installé sur ton téléphone. Elles contiennent une distance et une direction, jamais ta position ni le nom de l'espèce. CanoPaname ne contrôle pas ce moteur : si le tien fonctionne en ligne, il peut envoyer ces phrases à son éditeur. Sans moteur vocal, la chasse émet des bips.

## Permissions Android demandées

- **Position** : te situer sur la carte, mesurer la distance à un arbre (< 30 m) pour autoriser la capture, guider la chasse. Jamais envoyée.
- **Caméra** : photographier l'arbre capturé.
- **Notifications** (Android 13+) : demandée au premier lancement de la chasse audio, pour sa notification permanente. Aucune autre notification.
- **Service au premier plan (localisation)** : garder le GPS actif pendant la chasse audio. L'app ne demande pas la localisation « toujours autorisée ».
- **Vibrer** : retour haptique court à la capture.

## Sauvegarde

Tu peux exporter toutes tes captures en ZIP via Profil → Sauvegarde. Le fichier vit sur le stockage que tu choisis (Storage Access Framework).

**Le ZIP contient tes photos et, pour chaque capture, la date et la position GPS exacte du téléphone** : il retrace où tu étais et quand. Ne le partage pas à la légère. Il n'est pas chiffré — choisis un cloud chiffré (Cryptomator, Tresorit) si tu veux protéger ce backup.

## Contact

Question ou bug : ouvre une issue sur le repo GitHub, ou écris à `canopaname@pm.me`.

# Roadmap

App perso, pas de calendrier engageant. Single-player, stockage local strict — pas de cloud, pas de multi-device synchronisé. Ce doc est le **plan opérationnel** (rythme : une session par cycle) : pour la vérité release voir `CHANGELOG.md`, pour les idées non planifiées voir `BACKLOG.md`. Process décrit dans `CLAUDE.md` (section *Workflow & docs*).

**Où on en est (2026-12-28)** : v1.6.0 publiée. `main` contient en plus Écho, les correctifs de l'audit, Justesse, Fluidité, Variantes, Finitions et Données, pas encore publiés. Plus rien à coder avant le test de Max.

**Ordre retenu** (validé par Max le 2026-12-27) :

1. **Test et release**, en pause jusqu'au retour de Max à Paris (vers le 2027-01-05). Tout ce qui peut se tester hors de la rue est validé jusqu'à la rc3 ; la rc4 ne change que les phrases de l'écran de chargement.
2. **Synchro PWA** : maintenant, sur une branche ; mise en ligne avec la vraie release.
3. ✅ **Identification** : cadrée le 2026-12-27, code après la release.
4. Retour à Paris : test dans la rue, rc5 si besoin, release, mise en ligne de la PWA.
5. **Dépendances**, puis le code d'*Identification*.

**`main` est gelé jusqu'à la release** : seulement des corrections de la rc4 et de la documentation. Une rc5 doit pouvoir partir sans embarquer de code que Max n'a pas testé.

Limite à tenir : *Variantes* publié avant les premières floraisons (fin février 2027).

**Mode enchaînement, jusqu'à la release** (décidé par Max le 2026-12-26) : une session par cycle, sans attendre de test de Max. Un cycle finit sur `main`, CI verte, relu deux fois et vérifié sur émulateur. On le résume dans *Livré, pas encore publié* et on ajoute à *Test et release* ce que l'émulateur ne peut pas juger. **Ni CHANGELOG, ni release** avant le test de Max ; seul tag permis, celui de la version de test (`vX.Y.Z-rcN`, cf. `RELEASE.md`).

## Cycle en cours

### Test et release (en pause, reprise à Paris)

Grosse passe avant la release, en deux temps : **hors rue** d'abord (Max est loin de Paris jusque vers le 2027-01-05), **dans la rue** au retour.

**Dans l'ordre** (1 à 4 faits le 2026-12-27, étapes 13 et 14 du guide revues et validées par Max sur la rc2 ; **reste** la partie 2 du guide, à Paris) :

1. ✅ Claude prépare et publie la version de test `v1.7.0-rc1` : pre-release GitHub, signée comme la vraie, installée par Obtainium sans câble (`RELEASE.md`, *Version de test*). Seul Max la voit, s'il active « Include prereleases ».
2. ✅ Claude écrit le **guide de test** de Max, [`docs/guide-test.md`](docs/guide-test.md), lisible sur téléphone depuis GitHub : une étape = un geste + ce qu'il doit voir, dans l'ordre le plus pratique, à partir des deux listes ci-dessous. Partie hors rue d'abord, durée estimée, et comment noter un défaut. À prévoir : loin de Paris, la carte s'ouvre sur sa position, sans aucun arbre ; passer par la recherche ou par « voir cet arbre ». Impossible de capturer hors de Paris (30 m).
3. ✅ Max exporte ses captures depuis la v1.6.0, **copie le ZIP hors du téléphone**, puis met à jour par-dessus. **Ne pas désinstaller** : cela efface les photos et les réglages, et empêche de vérifier la vraie mise à jour, celle que feront les autres.
4. ✅ Un défaut corrigé → `v1.7.0-rc2`, proposée par Obtainium de la même façon. Et ainsi de suite.

**Retour de Max sur la rc1** (hors rue, sans accroc), corrigé dans la rc2 :

- Bloc Variantes de la fiche espèce : une ligne de petites vignettes au lieu d'une grille, icône toujours visible sur la photo, rien du tout tant qu'aucune variante n'est gagnée.
- « Qu'est-ce qu'on y voit ? » : seulement les saisons possibles à la date de la photo, à un mois près. La question posée juste après une photo garde le mois exact.
- Bouton fleur : rien à changer. Les arbres qui n'apportent rien en ce moment disparaissent, les autres gardent leur aspect. Son utilité en hiver reste à juger dans la rue.

**Retour de Max sur la rc2, la carte** (2026-12-28), corrigé dans la rc3 et sur la branche de la PWA, validé par Max le même jour. Specs :

1. **L'arbre touché reste visible.** Sa fiche s'ouvre en bas et le cachait s'il était en bas de l'écran.
   - Un anneau orange l'entoure tant que la fiche est ouverte. Fixe : un anneau animé redessinerait la carte sans fin.
   - Si la fiche le recouvre, la carte glisse juste assez pour le ramener au-dessus d'elle, sans changer de zoom. Sinon, elle ne bouge pas.
   - À la fermeture, la carte reste où elle est : un second mouvement non demandé désoriente plus qu'il n'aide.
   - Une fiche très longue laisse toujours voir une bande de carte ; elle défile.
2. **Le mode variantes a ses propres pions.** Vert veut dire « capturé » partout ailleurs, et là il désignait ce qui reste à prendre.
   - Pion creux : fond crème, contour brun, comme une case à remplir. Ni vert (acquis), ni gris (espèce inconnue ; en plus, il se confond avec les commerces du fond de carte).
   - Icône de la variante là où elle tient, petit pion creux ailleurs ; elle grandit au zoom. Un arbre qui en offre plusieurs montre la plus rare : géant, bébé, puis la saison. La fiche les donne toutes.
   - Groupes creux aussi. « Toute l'espèce » et « Tout le genre » restent verts : ces arbres sont bien acquis.

**Phrases de l'écran de chargement**, réécrites dans la rc4 et sur la branche de la PWA (demande de Max, 2026-12-28) : les anciennes contenaient des faits faux et beaucoup de remplissage. Chacune porte maintenant sa source, et le build s'arrête si l'inventaire dément une phrase (`tools/splash_tips.py`). Pour les lire : `docs/tips/index.html`. Au passage, la première phrase ne disparaît plus au bout d'une demi-seconde, et rien n'est coupé en grande police.

Retour en arrière : la v1.6.0 ne s'installe pas par-dessus et ne lit pas les nouvelles sauvegardes (*Variantes* a changé la base et le format). Il faudrait désinstaller, remettre la v1.6.0 et importer le ZIP de l'étape 3 : ce qui a été capturé entre-temps serait perdu.

#### N'importe où, même avant le retour

- [x] Mise à jour par-dessus la v1.6.0 : même nombre de photos qu'avant, dans l'Arboretum comme au Profil. Puis importer le ZIP de la v1.6.0 : tout est « déjà présent », rien d'ajouté.
- [x] Variantes, sur ses vraies captures : bébés et géants reconnus semblent justes.
- [x] Justesse : les badges déjà gagnés sont toujours là avec leur date, et les nouveaux noms français ne choquent pas (noms sans source solide : Cyprès de Nootka, Orme de Hollande, Tupélo de Chine, Hêtre tortillard…).
- [x] Données, sur ses vraies captures : rien ne manque dans l'Arboretum, et le total passe à 770 espèces. S'il avait capturé une espèce sous ses deux noms, il en compte une de moins : c'est voulu.
- [x] Données, à l'œil : quelques fiches au hasard (résumé, photo), surtout celles qui avaient une fiche de la Ville sans photo (érable rouge, pin parasol, saule marsault…).
- [x] Fluidité, temps réels : démarrage, « Toute l'espèce » puis ✕ (~42 s avant), « Voir sur la carte » d'une espèce commune (le splash reste-t-il fluide ?).
- [x] Fluidité, hors ligne : lancer en mode avion, puis rétablir le réseau → la carte se complète seule. Le fond uni de repli ne se provoque pas sur le téléphone : les tuiles sont dans `files/mbgl-offline.db`, que « Vider le cache » n'efface pas. Vérifié sur émulateur avec l'APK rc1.
- [x] Fluidité, chasse audio : balayer la notification → elle revient en ~5 s. Non vérifié, le balayage ne prend pas sur l'émulateur.
- [x] Variantes : durée du mode carte sur téléphone (~3 s sur émulateur au pire), icônes lisibles dans l'Arboretum, présentation claire.
- [x] Finitions, aspect : l'ambiance « Herbier » (crème, vert tendre, beige) plaît-elle sur le vrai écran, en clair et en sombre ?
- [x] Finitions, au doigt : toucher un arbre précis dans un alignement serré, un groupe, une photo zoomée puis balayée.
- [ ] Finitions, si possible : TalkBack sur la fiche espèce et l'historique du Profil. Vérifié seulement par lecture des descriptions sur émulateur.

#### Dans la rue, à Paris

- [ ] Parcours complet : capturer un arbre nouveau, un déjà connu, un remarquable.
- [ ] Écho : les points encore ouverts de sa liste ci-dessous (écoute par-dessus la musique, alerte sous les arbres, batterie sur 30 min).
- [ ] Variantes, à l'usage : la question après la photo est-elle bien dosée ? En hiver presque chaque espèce peut être prise « tout nu », donc le mode carte montre beaucoup d'arbres : est-il encore utile ?
- [ ] Fluidité, aspect : le point GPS, son halo et le cône tournent à 20 images/s quand la carte est immobile (constante `IDLE_MAP_FPS`) ; pas de saccade visible ? Et batterie sur une balade.
- [ ] Finitions : les boutons crème se lisent-ils en plein soleil ?

#### Ensuite

- [ ] Corriger ce que le test a montré, re-tester ces points seulement.
- [ ] Release selon `RELEASE.md`. Obtainium la propose par-dessus la version de test ; Max peut alors désactiver « Include prereleases ».

## Livré, pas encore publié

### Données (2026-12-27)

Espèces, textes et photos corrigés, script de build fiable. Total : **770 espèces** (782 avant), 201 genres, toutes atteignables.

- **Espèces sous deux noms** : 12 fusions et une coquille. Noms retenus : *Cupressus arizonica*, *Cupressus macrocarpa*, *Aria edulis* (Alisier blanc), *Ulmus glabra*, *Catalpa x erubescens*, *Juniperus x pfitzeriana*, *Quercus suber*, *Fraxinus lanuginosa*, *Betula albosinensis*, *Fontanesia phillyreoides subsp. fortunei*, plus *Betula pendula*, *Crataegus monogyna* et *Pinus sylvestris* dont la variété type était comptée à part. Toutes les espèces ont été confrontées à GBIF : les autres synonymes y sont des formes que la Ville distingue (hêtre tortillard, nectarinier…), gardées. Une capture faite sous l'ancien nom suit l'espèce retenue partout ; la base et les sauvegardes ne sont pas réécrites. Cela rattache aussi les captures des fusions passées. Les photos d'arbres à l'espèce indéterminée apparaissent toutes sur la fiche du genre (il en manquait pour Pyrus, Prunus, Malus et Zanthoxylum). Aucun badge de la v1.6.0 perdu (1 500 joueurs simulés, 15 160 badges).
- **Textes** : les 534 résumés relus, 162 corrigés, dont 36 erreurs de fait. Coquilles des fiches de la Ville corrigées sur toutes les fiches. Fruits du Zelkova du Caucase rétablis.
- **Photos** : 521 espèces illustrées (502 avant). Le Bouleau de l'Himalaya montrait un autre bouleau. 225 crédits CC BY sur 227 ont leur version ; les deux autres viennent de BioLib, qui ne la donne pas.
- **Script** : un clone neuf redonne les mêmes fichiers (caches texte commités, ~1 Mo), même hors ligne avec le CSV et les PDF. Une panne réseau ne passe plus pour « aucune photo ». `check_assets.py` vérifie les fusions et la fiche de chaque remarquable.

Vérifié sur émulateur : mise à jour depuis la v1.6.0 avec des captures sur les 8 espèces, import d'une ancienne sauvegarde. Les 5 dernières fusions sont venues après, vérifiées par les tests seulement. APK : 109,6 Mo (109,2 avant).

### Finitions (2026-12-27)

L'app plus lisible et plus agréable, sans nouvelle mécanique. Choix de Max au cadrage : ambiance « Herbier », boutons de carte crème opaque, « Mes captures » à la place d'« Historique ».

- **Couleurs** : thème complet clair et sombre, plus aucun violet. Contrastes d'au moins 4,5:1, vérifiés par un test. Icônes de la barre d'état lisibles sur la carte en mode sombre.
- **Accessibilité** : calendrier, galerie, visionneuse et historique décrits pour TalkBack. Police à 200 % : grilles à deux colonnes, fiche d'arbre défilable. Toucher un arbre : zone de ±20 dp (~±7 avant), et c'est le plus proche du doigt qui gagne.
- **Chargements** : les écrans attendent leurs données avant de s'afficher. Plus d'états vides qui clignotent, et la position de défilement revient au retour.
- **Photos** : photo principale en pleine définition ; on peut de nouveau balayer après un zoom.
- **Libellés** : onglets « Catalogue » / « Mes captures ». Un simple appui sur une barre du Profil ouvre son historique.
- **Ajouts** : un message annonce chaque badge gagné. Total des genres atteignable (202, sans Aronia ni Enkianthus). « [réf. nécessaire] » retiré de 5 résumés.

La demande de localisation au premier lancement, prévue au cadrage, existait déjà : « Commencer » l'ouvre. Démarrage et mémoire inchangés sur émulateur.

### Variantes (2026-12-26)

Une espèce déjà capturée se recapture dans un autre état, et sa carte s'enrichit (inspiration : Dave the Diver, une seule carte par poisson, qui s'améliore). Deux craintes de Max tenues ensemble : confus pour un débutant, introuvable pour un joueur avancé entouré de points verts.

- **Six variantes par espèce**, seulement celles qui existent pour elle : en fleur, en fruits, couleurs d'automne, tout nu, bébé, géant. Bébé (490 espèces) et géant (179) sont reconnus seuls, photos déjà prises comprises. Les saisons viennent d'une question après la photo, posée si le calendrier la rend plausible et que la variante manque ; elles se corrigent depuis la photo.
- **Carte inchangée par défaut.** Un bouton, présent seulement s'il y a quelque chose à prendre, ne montre que les arbres utiles en ce moment. La fiche espèce a le même pour elle seule, « Où en trouver maintenant », qui dézoome jusqu'à l'arbre le plus proche si besoin.
- **Arboretum** : pastilles des variantes gagnées, bord doré quand tout y est (à partir de 3 cases). Cases et photos sur la fiche espèce.
- **Débutants** : rien avant 10 espèces, puis un message de présentation ; aucun écran n'en parle avant qu'il soit lu.
- **6 badges**, acquis pour toujours. « Sous toutes les coutures » demande les six variantes d'une même espèce, et non une carte complète : le nombre de cases peut changer avec les données de la Ville.
- Base v4, sauvegarde v2 (les ZIP v1 se lisent toujours). **La PWA refuse les nouveaux ZIP** tant qu'elle n'est pas mise à jour (`BACKLOG.md`).
- En passant : la visionneuse passait sous la barre de navigation (crédit photo caché) ; huit calendriers de fruits corrigés.

Sur émulateur, démarrage et mémoire inchangés. Mode variantes au pire (30 espèces communes, ~150 000 arbres à montrer) : 3,3 s, pic à 830 Mo.

### Fluidité (2026-12-26)

Carte rapide et app économe, sans rien changer à ce que l'on voit. `MapScreen.kt` découpé (1 760 → 415 lignes). Filtre rapide sur sa propre source : défiltrer ne fait que ré-afficher les arbres. Démarrage en une seule vague, couleurs des groupes comprises. Rotation et mode sombre sans rechargement ; la vraie carte revient seule quand le réseau revient. GPS coupé en arrière-plan hors chasse, cadence de la carte plafonnée quand elle est immobile, notification de chasse repostée seulement si son texte change. Comptes du Profil et de l'Arboretum lus dans `species-info.json`.

Mesures sur émulateur, 140 captures. Elles ne valent qu'en comparaison :

| | Avant | Après |
|---|---|---|
| Démarrage, arbres affichés | 4,1 à 4,6 s | 4,2 à 5,1 s (moyenne 4,5) |
| Démarrage, groupes à la bonne couleur | ~2,9 s de plus | en même temps |
| Pic mémoire au démarrage | ~1 030 Mo | ~670 Mo |
| Mémoire au repos | 734 à 769 Mo | ~350 Mo |
| Filtrer (sophora) | ~1,2 s | ~1,5 s |
| Défiltrer | ~2,8 s | 0,6 à 0,9 s |
| Carte filtrée du platane, arbres posés | ~1,8 s | 1,4 à 1,6 s |
| Profil : nombre d'arbres | 4,2 s | 0,85 s |
| Profil : historique « Arbres déverrouillés » | 28,8 s | 0,6 s |
| GPS en arrière-plan, hors chasse | demandé | coupé |

Le gain de batterie de la carte immobile ne se mesure pas ici : l'émulateur dessine 9 images/s, sous le plafond de 20.

### Justesse (2026-12-26)

Un badge acquis le reste quand le dataset change : chaque ancien classement juge les captures de son époque. 263 noms français corrigés, 192 genres sur 204 avec un texte, calendriers et tips faux corrigés, GeoJSON allégé de 3,9 Mo. Robustesse : localisation approximative, double retour, taps sur les groupes et pendant le splash, import qui survit à la sortie du Profil, perte du GPS annoncée. Ménage du code des saisons, `PRIVACY.md` et README à jour, tests Python en CI. Vérifié sur émulateur. Détail : `git log v1.6.0..main`.

### Écho

Facette **audio** du mode chasse ★ : courir dans Paris, musique dans les écouteurs, et chasser les remarquables sans sortir le téléphone. Code complet et poussé (2026-07-27) : service de premier plan, voix par-dessus la musique, annonces par paliers de distance, relance après capture, bouton casque à trois états, alerte « espèce nouvelle ». Items 1 à 3 validés sur téléphone ; **4 à 6 à valider**. Contrats détaillés en tête de `HuntAudioService.kt`, `HuntVoice.kt`, `HuntMilestones.kt` et `NewSpeciesAlert.kt`.

Liste de contrôle, déroulée sur émulateur le 2026-12-26 (GPS simulé, faux moteur vocal). Coché = vu sur émulateur ; en rue, il reste surtout à juger l'écoute, la précision du GPS et la batterie :

- [x] Capturer l'arbre ciblé → « Bien joué, arbre capturé ! Nouvelle cible… » en ~3 s.
- [x] Bouton casque : éteint, orange pulsé au démarrage, orange plein ; pastille si la voix est dégradée.
- [x] `adb shell am stopservice app.arbre.debug/app.arbre.hunt.HuntAudioService` → « Guidage audio interrompu », panneau maintenu.
- [x] Arrêt par la notification et par le ✕ → pas de message.
- [x] Filtre de carte pendant une chasse → le guidage continue.
- [x] Alerte « Espèce nouvelle à 40 mètres » : se déclenche, ne coupe pas le guidage, se tait quand le bouton feuille est éteint.
- [ ] Même alerte sous de vrais arbres : le seuil de précision (25 m) est peut-être trop strict.
- [x] Guidage avec GPS médiocre : « (GPS imprécis) » dans la notification, pas de fausse arrivée (correctif du 2026-12-26).
- [ ] Batterie sur une course de 30 min.

## Prochains cycles

### Synchro PWA (en cours, dans le dépôt `canopaname-pwa`)

Remettre la version web, au niveau de la v1.6.0, au niveau de l'app. Suivre le *Sync workflow* de son `CLAUDE.md`, avec trois différences tant que la 1.7.0 n'est pas publiée :

- **Travailler sur une branche, jamais sur `main`** : chaque push sur son `main` met `canopaname.org` en ligne. Une branche poussée obtient une adresse d'aperçu en HTTPS, pratique pour tester sur téléphone. Fusion au moment de la vraie release.
- **Source : le tag `v1.7.0-rc4`** (`pwa/ANDROID_TAG` et `sync-assets`). Avant la fusion, passer au tag `v1.7.0` et porter ce que la rue aura fait changer.
- **Pas encore d'entrée 1.7.0 au `CHANGELOG.md`** : lire *Livré, pas encore publié* ci-dessus, et `git diff v1.6.0 v1.7.0-rc4`.

À faire :

- **D'abord les sauvegardes v2** : la PWA les refuse. Tant que ce n'est pas fait, on ne peut plus passer de l'app Android au web.
- **À porter** : données, badges acquis pour toujours et espèces fusionnées (en même temps que les données, sinon des badges se reverrouillent et des captures disparaissent), variantes, thème « Herbier », libellés, accessibilité.
- **À garder** : la lecture des sauvegardes v1, celles de la v1.6.0.
- **À trier au début** : Fluidité est surtout propre à Android. Écho aussi, a priori : une page web ne garde ni GPS ni voix écran éteint.

### Dépendances (après la release)

Environ deux ans de retard : AGP, Kotlin, Compose, Room, navigation, puis MapLibre 13 en dernier. Pas avant la release : les bugs du test ne se distingueraient plus de ceux des mises à jour, et l'émulateur juge mal la carte, l'appareil photo et le GPS. Un essai sur une branche est possible avant. Reste ensuite plusieurs semaines sur le téléphone de Max avant la release suivante.

### Identification (cadré avec Max le 2026-12-27)

Apprendre à distinguer deux espèces proches, par une **comparaison côte à côte**. Pas de quiz. Le code attend la release et *Dépendances* ; viser la mi-avril 2027, quand les feuilles permettent de tester dans la rue.

Constats qui ont guidé le choix :

- Les descriptions de la Ville ne départagent pas les espèces proches (cinq tilleuls sur sept : « Feuilles caduques simples » ou presque). Les afficher côte à côte n'apprendrait rien : il faut un critère écrit pour chaque paire.
- Les photos le peuvent : 127 espèces ont au moins deux gros plans, souvent feuille et écorce. Le manifest ne dit pas ce que chacun montre.
- 3 041 paires d'un même genre se côtoient à moins de ~200 m, mais les 40 plus fréquentes font 38 % des rencontres (érables plane, sycomore et champêtre, marronniers, tilleuls, platanes, frênes…).

Retenu :

- **Entrée** : un bloc « À ne pas confondre avec » sur la fiche espèce, près de « Reconnaître ». Nulle part ailleurs : pas de message à la capture, pas de lien sur la fiche d'un arbre.
- **Espèces déjà capturées seulement** : ni nom ni photo d'une espèce encore « ??? ». Sans paire à montrer, pas de bloc.
- **Écran de comparaison** : en tête, une phrase qui tranche ; dessous, les photos par sujet, feuille contre feuille, écorce contre écorce. L'écorce passe devant quand les arbres sont nus.
- **Contenu** : une quarantaine de paires, confusions entre genres comprises (sophora / robinier, platane / érable plane…). Un critère visible à l'œil nu et sourcé, sinon la paire est écartée ou l'écran le dit.
- Ni changement de la base, ni nouveau format de sauvegarde, aucun appel réseau.

Étapes :

1. **Contenu** : choisir les paires, rédiger les critères avec leurs sources, relecture par Max. Aucun code : peut se préparer avant la release, sur une branche.
2. **Photos** : noter le sujet de chaque gros plan des espèces retenues (feuille, écorce, fleur, fruit) ; compléter celles qui n'en ont pas (Tilleul de Hollande, Érable négundo, Cerisier du Japon, Prunier myrobolan…).
3. **Build** : fichier de paires dans `tools/`, asset généré, contrôles dans `check_assets.py` (espèces existantes et non fusionnées, photos présentes).
4. **App** : bloc de la fiche, route et écran ; grande police et TalkBack compris.
5. **Test de Max dans la rue**, en feuilles.

## Cycles livrés post-1.0

### Herbier — `1.6.0` (2026-07-16)

Enrichissement des fiches espèces : attributs (« carte d'identité »), calendriers floraison/fructification, photos de référence embarquées. Item 1 (Upgrade Arboretum) éclaté en 13 sprints : S1-S7 + S9-S11 livrés (pipeline API+PDF fiches-essences, cascade photos WebP officielles Ville de Paris + Wikimedia/iNaturalist CC0/PD/CC-BY, blocs UI + écran crédits), plus les items 2 (fallback texte genre pour les fiches sans Wikipedia) et 3 (résidu botanique) et l'absorption du refresh OpenData (217 960 arbres). Deux non-retenus : **S8 abandonné** (cascade attributs Wikidata = la famille seule, gain insuffisant pour un sprint) et **S12 refusé** (la fiche espèce n'est pas consultable tant que l'espèce n'est pas capturée — cœur du game design). Détails dans `CHANGELOG.md` `[1.6.0]`.

### Netteté — `1.5.0` (2026-06-13)

Polish de la boucle carte + capture. Six items, aucune casse de schéma. Socle : la `MapView` (217 k features) hissée hors de `MapScreen` dans un `MapHost` Activity-scopé, rendu gelé hors-écran → retour carte instantané, zéro splash si pins rendus. Sur ce socle, trois apports d'interaction : cône de vision boussole sur le puck (`RenderMode.COMPASS`, au-dessus des arbres), filtres rapides « espèce / genre » depuis la sheet (re-push `setGeoJson` du subset), blip directionnel north-up sur le radar de chasse (rayon = distance, refresh théâtralisé). Deux passes de correction éliminent les derniers flashs : cadrage caméra (`isRecentFix`, pulse one-shot, filtre sans dézoom) et voile de transition capture → fiche espèce. Détails dans `CHANGELOG.md` `[1.5.0]`.

### Boussole — `1.4.0` (2026-05-16)

Cycle thématique **navigation + lisibilité de la progression**. Sept sprints + deux passes de polish device. Apports majeurs : Recherche universelle (FAB 🔍 + sheet 3 sections espèces/genres/arrondissements avec parseur ordinaux/zipcodes), histogrammes hebdomadaires Profil au long-press d'une barre `ProgressionCard` (pipeline pur Kotlin, fenêtre ISO bornée 16 sem), 6 badges Pokédex paliers 10/20/50/100/200/500 (libellés gradués), réorganisation FAB Map (🔍 top-start, ⊙ top-end, pile bot-end, ★ Chasse bot-start) en verre dépoli. Correctif structurel : « Familier d'arrondissement » bascule du dénominateur *espèces de l'arr* (injouable) vers les **ids d'arbres remarquables physiques** (aligné sur le compteur `N / M` du Catalogue) — itération en deux temps post-test device. Polish chapitres Remarquables/Catalogue (headerLabel `Xe arrondissement` + compteur `N / M`), splash tips réalignés `934 / 784`, screenshots README portés à 6. Clôture detekt : extract `LazyListScope.searchSection(...)`, refacto `SearchData.build()` en chaînes `filter().map()`, `parseArrQuery` 7 → 2 returns. Baseline reste à 9. Détails dans `CHANGELOG.md` `[1.4.0]`.

### Reproductibilité — `1.3.2` (2026-05-13)

Hotfix sorti dans les heures qui ont suivi `1.3.1`. La CI Release re-téléchargeait le CSV OpenData live à chaque tag (via `tools/build_dataset.py` invoqué dans `release.yml`), faisant diverger l'APK release du repo committé — `v1.3.1` téléchargée depuis GitHub affichait `217 264 / 784` quand un build local du même commit affichait `217 042 / 782` (snapshot CSV figé au 28 avril). Contrat repensé : « l'APK release = ce qui est committé au tag ». Les binaires `arbres-paris.db` (~31 Mo) et `arbres-paris.geojson` (~33 Mo) sont désormais committés, le workflow CI ne fait plus que `assembleRelease`. Refresh dataset en passant (217 264 arbres, 784 espèces identifiées, 934 catalogue, 204 genres, 183 remarquables) + fixup `Z. alatum → Z. armatum` + overrides éditoriaux « Poivrier du Timut » et genre « Faux-poivrier ». Indices `species-index.json` strictement préservés. Détails dans `CHANGELOG.md` `[1.3.2]`.

### Polissage — `1.3.1` (2026-05-13)

Cycle court de correctifs (retours utilisateurs depuis `v1.3.0`) + passe de nettoyage des `.md` et commentaires datés. Six sprints, aucune casse de schéma : alignement `RemarquablesScreen` ↔ `ArboretumScreen` + libellés HuntPanel + tips dédoublonnés ; easter egg radar persisté (triple-tap → masquage `???`) ; filtre canonique `SpeciesEntry.isActive` qui purge les 16 fiches zombies + capitalisation `nv` à la source (`Quercus canariensis = "Chêne zéen"`) ; refonte `CLAUDE.md` 169 → 149 lignes + retrait ~50 références chronologiques dans 14 fichiers ; hygiène pré-release (4 tests JVM réparés + 7 refactors detekt, baseline 16 → 9) ; unification dénominateur genres Profil `200 → 203`. Détails dans `CHANGELOG.md` `[1.3.1]`.

### Réveil — `1.3.0` (2026-05-12)

Cycle de polish sur les écrans de chargement et les animations Compose. Six sprints : refresh des valeurs des splash tips + outil HTML de revue (`tools/build_tips_preview.py` → `docs/tips/index.html`) ; fix du bug d'intro tips (le splash partait direct en aléatoire au 1er lancement — cause : `ArbresNavHost.startDestination` dérivé d'un `Flow` → reconstruction du graphe `NavHost` → `MapScreen` monté 3×) ; fix d'un cold-start bloquant ~30 s (`computeInitialCamera` faisait un `getCurrentLocation()` synchrone sur le chemin critique) + recadrage caméra auto au 1er fix GPS ; splash cold-start opaque jusqu'au rendu effectif des pins (`awaitArbresRendered`) + plancher de durée ; animations clés repassées en `withFrameNanos` via `ui/common/FrameClock.kt` (insensibles à l'échelle d'animation système = 0) ; `FilterSplash` réécrit au look du `ColdStartSplash` (`SplashScaffold` privé mutualisé, « Réveil des {nv pluriel} parisiens »). Banque de tips refondue (≈ 231, +15 catégorie `app`, 18 popculture supprimés, placeholder `{captureCount}` retiré). Aucune casse de schéma. Détails dans `CHANGELOG.md` `[1.3.0]`.

### Progression — `1.2.0` (2026-05-12)

Refonte de l'expression de la progression. Le FAB ★ devient un mode chasse persistant (`HuntPanel.kt` — radar `withFrameNanos`, cible remarquable dynamique, distance live 5 s). Profil et Badges séparés conceptuellement : progression chiffrée en jusqu'à 7 barres Material 3 sur le Profil (arbres déverrouillés / remarquables / espèces / genres découverts / genres complétés / arrondissements visités / arrondissements complétés) + ligne « X jours depuis ta première capture » ; badges désormais tous binaires (`BadgeState` aplati, fin des progressifs/paliers), catalogue = 10 statiques + 2 familles dynamiques dérivées du dataset — « Familier des … » (26 genres à ≥ 7 espèces identifiées) et « Familier du … » (22 = 20 arr. + 2 bois, dénominateurs précalculés dans `assets/arr-species.json`). Cycle « Endgame » dissous, sa maîtrise par arrondissement absorbée ici. Six sprints. Quickfix detekt en clôture (baseline enfin wirée). Détails dans `CHANGELOG.md` `[1.2.0]`.

### Catalogue — `1.1.0` (2026-05-11)

Refonte du catalogue d'espèces : nettoyage data amont (drop dur des `Non spécifié`, normalisation `sp.`, `SPECIES_FIXUPS`), cascade de noms vernaculaires français uniques avec assert d'unicité au build (Wikidata P1843 → Wikipedia frTitle filtré → redirects API → ~30 overrides éditoriaux → construction), 202 fiches genre dédiées avec stats Paris, Arboretum à 2 niveaux *Catalogue* / *Historique*, badge progressif *Mosaïque de chênes*. Dix sprints. Refresh OpenData absorbé en passant (217 042 arbres, 183 remarquables, 929 entrées catalogue dont 803 identifiées). Détails dans `CHANGELOG.md` `[1.1.0]`.

### Photos et progressivité — `1.0.2` (2026-05-10)

Profondeur et lisibilité après v1.0.1, zéro casse de schéma. Six sprints atomiques : re-capture + suppression de captures (CRUD complet sans table photo 1:N), refonte `PhotoLightbox` (bornes zoom/pan + swipe `HorizontalPager`), refonte badges en multi-paliers visibles (catalogue 13 → 8, 22 paliers, `BadgeState` sealed binaire/progressif), saut vers l'arbre exact sur la carte (`Routes.map(pulseArbreId)` fly-to zoom 20 + halo pulse 2 s), galerie photos cliquable dans le sheet de détail arbre. Détails dans `CHANGELOG.md` `[1.0.2]`.

### Vérité & Friction — `1.0.1` (2026-05-09)

Patch dette + UX, zéro casse de schéma. Retrait UI saisons (schéma `Season` conservé pour Variantes), 2 badges saisonniers retirés (catalogue 15 → 13). Cinq sprints atomiques : suppression UI saisons + badges, alignement README/PRIVACY/CHANGELOG, refonte copy in-app (`UnknownContent`, `TooFar`, `EmptyState`), refonte Profil (compteurs catalogue + arbres déverrouillés, row 3 derniers badges, fix bug date « aujourd'hui »), Map UX (FAB ★ étoile, pulse GPS post-permission, ring orange clusters remarquables, reprise GPS auto, haptiques sheet & capture). Détails dans `CHANGELOG.md` `[1.0.1]`.

## Historique pré-1.0

Archive figée des phases qui ont mené à v1.0.0 (2026-05-05). Détails verbeux dans `CHANGELOG.md` `[1.0.0]` et l'historique git.

- **Phases 0-2 — Scaffold → MVP carte → Capture** : squelette Gradle/Kotlin/Compose, MapLibre + 213 042 arbres clusterisés, géoloc native sans GMS, capture photo + GPS + Room (`MIGRATION_1_2` table `capture`), Arboretum, découverte par espèce.
- **Phases 2.5-7 — Profondeur & gameplay** : fiche-espèce Wikipedia FR (528/907) + stats Paris, mini-carte filtrée, fiche enrichie remarquables, ProfileScreen, saisonnalité 4 buckets calendaires, revue graphique (icône platane, palette `ArbresColors`, Fraunces SemiBold, splash animé), 15 badges en 6 catégories (`BadgeEvaluator` pur), backup ZIP via SAF dédup idempotent, onboarding `WelcomeScreen` + `OnboardingStore`, texture sensorielle (`ArbresMotion`, haptiques, climax capture).
- **Phases 8-10.5 — Pré-release & polish v1.0** : hygiène (tests `BadgeEvaluator` + `BackupImporter`, detekt baseline, extraction `MapLayers.kt`), 1re session device GrapheneOS et fix de 9 bugs, rebranding *Arbres* → *CanoPaname* (surface utilisateur), splash 2-passes, refonte iconographie remarquables, `PhotoLightbox`, renommage Pokédex → Catalogue, banque ~240 splash tips, coloration progressive des clusters carte.
- **Phase 11 — Audit pré-public** : refonte `README.md` v1.0, `CHANGELOG.md` Keep-a-Changelog, `PRIVACY.md`, `SECURITY.md`, `.github/release-template.md`, légal & attributions (OFL Fraunces, ODbL OpenData, CC BY-SA Wikipédia, `AboutScreen`).
- **Phase 12 — Hot fixes post-tests live** : tint hero Welcome, retours-ligne splash tips, célébration nouvelle espèce, `filterGeoJsonBySpecies` skip remarquables non capturés, bouton « Fiche espèce » conditionné, recompress JPEG long-edge 1600 / quality 85.
- **Phase 13 — Hardening, identité & passage public** :
  - **13A** code & assets durcis (manifest privacy, strip EXIF, `BackupImporter` anti-zip-bomb, ProGuard strip Logs, `MIGRATION_2_3` photoPath basename, schema 2.json, ~250 commentaires nettoyés).
  - **13B** repo renommé `Arbres` → `CanoPaname`, email projet dédié `canopaname@pm.me`, `git filter-repo` 40 commits, `gitleaks` 0 finding, wrapper Gradle committé.
  - **13C** keystore prod hors-machine, GitHub Actions `build.yml` + `release.yml`, naming APK Obtainium, `RELEASE.md` checklist, bump `versionCode = 10000` / `versionName = "1.0.0"`, repo public, tag `v1.0.0` pushé, [release publiée](https://github.com/m4xim1nus/CanoPaname/releases/tag/v1.0.0).

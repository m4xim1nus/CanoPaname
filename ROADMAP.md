# Roadmap

App perso, pas de calendrier engageant. Single-player, stockage local strict — pas de cloud, pas de multi-device synchronisé. Ce doc est le **plan opérationnel** (rythme : une session par cycle) : pour la vérité release voir `CHANGELOG.md`, pour les idées non planifiées voir `BACKLOG.md`. Process décrit dans `CLAUDE.md` (section *Workflow & docs*).

**Où on en est (2026-12-26)** : v1.6.0 publiée. `main` contient en plus le cycle Écho et les correctifs de l'audit, pas encore publiés. Prochaine version = Écho + correctifs + Justesse, publiée quand Max a pu faire le test en rue à Paris.

## Cycle en cours

### Justesse

Ce que l'app dit et accorde doit être **juste**, et elle ne doit pas planter bêtement. Tout se fait et se vérifie loin de Paris (tests, émulateur). **Tout le cycle tient en une session** : un ou plusieurs commits par étape, sous-agents en parallèle quand les étapes sont indépendantes, une relecture adversariale du diff complet à la fin. Détail des items : `BACKLOG.md`, section *Cycle Justesse*.

1. **Badges acquis pour toujours** — à faire avant toute publication. Un badge est accordé s'il est mérité avec le classement actuel **ou** avec celui d'une version passée. On embarque les anciens classements (rang Pokédex, effectif par espèce, espèces identifiées par genre), à commencer par celui de la v1.6.0 (`git show v1.6.0:app/src/main/assets/…`), et `build_dataset.py` archive le classement sortant à chaque refresh. `BadgeEvaluator` reste pur : on l'évalue une fois par classement et on garde la date la plus ancienne. Rien à stocker : ça survit à une réinstallation et à un import, sans changer le format de sauvegarde. Supprimer une capture peut toujours retirer un badge (inchangé).
2. **Noms, textes et calendriers** — corriger les noms français faux, les textes de genre qui parlent d'autre chose, les calendriers impossibles, les tips périmés. Une seule régénération du dataset à la fin, avec comparaison avant/après.
3. **Robustesse** — les petits bugs de carte, de navigation et de permission.
4. **Répétition d'Écho sur émulateur** — rejouer un parcours GPS simulé pour dérouler la liste de contrôle ci-dessous avant le test en rue.
5. **Ménage et docs** — code mort des saisons, `PRIVACY.md`, README (statut, PWA, captures d'écran), tests Python en CI.

**État (2026-12-26)** : les 5 étapes sont faites et relues deux fois. Reste le test en rue.

**Fini quand** : les 5 étapes sont sur `main`, CI verte. Puis test en rue, puis rotation des deux cycles (Justesse et Écho) et release.

## En attente de test en rue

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

### Fluidité

Rendre la carte rapide : filtre et défiltrage sans re-pousser les 220 000 arbres (une 2ᵉ source dédiée), démarrage en une seule vague, Profil sans requêtes répétées, batterie. C'est le moment de découper `MapScreen.kt` (1 770 lignes). Avant *Variantes*, qui ajoutera des états à afficher sur cette même carte.

### Variantes

Un même arbre se recapture dans un autre état : *en fleur*, *nu*, *en fruits*, *bébé*, *géant*. L'élément de l'Arboretum s'enrichit, sans inflation artificielle (inspiration : Dave the Diver). Détection automatique quand les données le permettent (stade de développement OpenData, circonférence), déclaration à la capture sinon, suggérée par le calendrier de floraison. Bumps à prévoir : migration Room 3→4 et format de sauvegarde.

**Objectif : prêt fin février**, pour les premières floraisons. À cadrer avec Max au démarrage : liste des états, ce qui se voit dans l'Arboretum, badges.

### Finitions

Couleurs (le violet Material par défaut ressort partout), contrastes, TalkBack et grande police, états vides, position de défilement.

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

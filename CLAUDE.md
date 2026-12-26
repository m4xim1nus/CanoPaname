# CLAUDE.md

Ce fichier est consommé automatiquement par Claude Code à chaque session ouverte dans ce repo : invariants cross-fichiers, gotchas, contrats inter-modules, principes produit. **Ce qui n'a pas sa place ici** : inventaire file-par-file (`ls` + KDoc fait mieux), description d'algorithme déjà claire dans le code, énumération des helpers Compose / routes / repos (`grep` est plus fiable et toujours à jour). Le détail dense d'un pipeline précis vit en commentaire de tête du fichier concerné, pas ici. Un visiteur curieux passe par `README.md` et `ROADMAP.md`.

## Contexte produit

App **Android natif** type « Pokémon GO des arbres parisiens », à usage **personnel + family & friends**. Pas grand public : pas de classement, pas d'anti-cheat lourd, pas de backend multijoueur. Single-player avant tout. Voir `ROADMAP.md` pour le périmètre par phase et `README.md` pour le pitch.

Conséquences directes pour les choix techniques :
- Stockage local seulement (Room/SQLite). Pas de service cloud, pas d'auth.
- Une seule cible : Android natif.
- Quand un arbitrage simplicité ↔ scale se présente, **toujours choisir simplicité**.

## Stack

- **Kotlin** + **Jetpack Compose** + **Material 3**, single-Activity + `NavHost` Compose.
- **MapLibre Native Android** (`org.maplibre.gl:android-sdk`) pour la carte. Jamais Google Maps : l'app doit tourner sur GrapheneOS sans Google Play Services.
- **Room** (avec KSP) pour le cache local du dataset OpenData.
- **DataStore Preferences** (`androidx.datastore.preferences`) pour les flags persistés léger (onboarding done). Pas de `SharedPreferences`.
- **Police Fraunces SemiBold** (~70 KB OFL, embarquée en `res/font/`) sur display/headline/titleLarge ; Material 3 par défaut ailleurs.
- **Gradle Kotlin DSL** + **version catalog** dans `gradle/libs.versions.toml` — toutes les versions et dépendances passent par là, ne pas hardcoder dans les `build.gradle.kts`.
- `minSdk = 26`, `targetSdk = compileSdk = 35`, `jvmTarget = 17`.

Données : OpenData Paris [`les-arbres`](https://opendata.paris.fr/explore/dataset/les-arbres/) (~210 k arbres) + [`arbresremarquablesparis`](https://opendata.paris.fr/explore/dataset/arbresremarquablesparis/). Embarquées dans l'APK ou téléchargées au premier lancement (voir ROADMAP).

## Commandes

Le wrapper Gradle n'est pas committé en binaire — si on repart de zéro :
```bash
# Avec Android Studio : ouvrir le dossier, il génère le wrapper automatiquement.
# Sinon, depuis une install Gradle ≥ 8.10 :
gradle wrapper
```

Ensuite :
```bash
./gradlew assembleDebug              # APK debug → app/build/outputs/apk/debug/
./gradlew installDebug               # Pousse sur appareil/émulateur connecté en ADB
./gradlew test                       # Tests unitaires JVM
./gradlew :app:testDebugUnitTest --tests "app.arbre.SomeTest"   # Test unique
./gradlew connectedDebugAndroidTest  # Tests instrumentés (appareil requis)
./gradlew lint                       # Android Lint
./gradlew assembleRelease            # APK release (signé prod si local.properties OK, sinon fallback debug)
```

Pour pousser sur le téléphone GrapheneOS sans Studio : `adb install -r --user 0 app/build/outputs/apk/debug/canopaname-vX.Y.Z-debug.apk` (naming Obtainium, pas `app-debug.apk`). **Toujours `--user 0`** : le téléphone a plusieurs profils GrapheneOS, l'app ne doit s'installer que dans le profil principal actif — un `adb install` sans `--user` installe pour tous les profils.

### Build release signé

Procédure complète (keystore, clés `local.properties`, `assembleRelease`, `apksigner verify`) dans **`RELEASE.md`**. À savoir ici : sans clé renseignée dans `local.properties`, `assembleRelease` retombe sur le signing debug (fallback conditionnel côté `app/build.gradle.kts`) — utile pour smoke-tester `isMinifyEnabled = true` sans secrets. Le `.gitignore` exclut déjà `*.jks`, `*.keystore` et `local.properties`.

## Architecture

Projet mono-module `:app`, package racine `app.arbre`. Squelette :

- `data/` — modèles Room (`Arbre`/`Capture` + DAOs + `ArbreDatabase` v3, asset DB pré-cuite copiée via `Room.createFromAsset(...)` à la 1re installation, puis réalignée par `DatasetSync`), repositories statiques chargés depuis `assets/*.json` (`SpeciesIndex`, `DatasetStats`, `SpeciesInfo`, `GenreInfo`, `RemarquableInfo`, `ArrSpeciesIndex`, `SplashTips`), stores DataStore (`OnboardingStore`, `RadarObscureStore`), évaluateur de badges pur (`BadgeEvaluator`), helpers Compose (`RepositoryProvider`). Tous les singletons sont exposés via `ArbresApp`. Contrat à tenir : `parseArrKey` / `ArrKey.idSlug` (Kotlin) miroir exact de `arr_key_slug` (Python).
- `backup/` — export/import ZIP via Storage Access Framework. Fusion additive avec dédup `(arbreId, timestamp)` via `CaptureDao.captureExists(...)` ; refus dur si `schemaVersion > CURRENT_SCHEMA_VERSION`. Pas de transaction Room enveloppante (reprise garantie par la dédup). Photos absentes → compteur `photosMissing` remonté, pas de blocage.
- `hunt/` — chasse audio (cycle Écho) : `HuntAudioService` foreground (`foregroundServiceType="location"`, seul service du projet, `START_NOT_STICKY`), `HuntSession` (store d'état porté par `ArbresApp`), `HuntNotification` (channel LOW, la notification est la surface de contrôle du service), `HuntVoice` (moteur TTS FR + audio focus *transient may duck*, fallback bip `ToneGenerator` si aucun moteur — GrapheneOS nu ; hint d'installation SherpaTTS côté `MapScreen` via `HuntSession.voiceStatus` — pas RHVoice, qui n'a aucune voix française) + `VoiceStatus` et `HuntMilestones` (noyaux décisionnels purs, testés JVM — la machine à jalons décide des annonces de guidage : zones à hystérésis entrée/sortie, throttle global, direction hybride cap de course/cardinale ; la voix ne nomme jamais l'espèce) + `HuntReadout`/`computeReadout` (lecture de cible partagée radar/service, dynamique pure — le remarquable non capturé le plus proche gagne à chaque tick). Contrats denses en tête de `HuntAudioService.kt`, `HuntVoice.kt` et `HuntMilestones.kt`.
- `ui/` — Compose par écran, single-Activity + `ArbresNavHost` (routes dans `Routes` object). Sous-packages par écran : `map/`, `arboretum/`, `species/`, `genre/`, `remarquables/`, `profile/`, `badges/`, `detail/`, `onboarding/`, `common/`.
- `ui/theme/` — `ArbresTheme` Material3, palette dans `Color.kt`, tokens custom exposés via `MaterialTheme.arbresColors` (extension publique de `LocalArbresColors`), Fraunces SemiBold chargée dans `Type.kt`.
- `util/LocationProvider` — wrapper `LocationManager` natif (sans Google Play Services), cycle de vie par propriétaires nommés (cf. convention GPS ci-dessous).
- `tools/build_dataset.py` — génère tous les assets (`arbres-paris.db` Room, `arbres-paris.geojson` MapLibre, et les JSON lookup) depuis le CSV OpenData. **Préserve les `speciesIndex` entre runs** (les `capture.speciesIndex` y réfèrent par int — toujours commiter le `species-index.json` régénéré). Schéma SQL aligné pile-poil avec ce que Room génère pour `ArbreEntity`. Cache Wikipedia REST sous `tools/.wikipedia-cache/{sk}.json` pour des builds suivants instantanés.

Données : OpenData Paris [`les-arbres`](https://opendata.paris.fr/explore/dataset/les-arbres/) (219 646 arbres) + [`arbresremarquablesparis`](https://opendata.paris.fr/explore/dataset/arbresremarquablesparis/) (181 remarquables). Tout embarqué dans l'APK à build-time. Binaires `arbres-paris.db` (~31 Mo) et `arbres-paris.geojson` (~33 Mo) sont **committés** dans le repo (cycle *Reproductibilité*, v1.3.2) — la CI ne régénère plus le dataset à la volée. Toute mise à jour du dataset passe par un run local de `tools/build_dataset.py` + un commit explicite des assets régénérés.

Conventions :
- **MapView principale persistante via `MapHost`** (Activity-scopé, `remember` dans `ArbresNavHost` — jamais dans `ArbresApp`, leak Activity) : lifecycle GL relayé depuis l'Activity, rendu arrêté quand aucun `MapScreen` ne l'affiche : c'est le détachement qui termine le render thread, et le point GPS doit être coupé (sinon il saccade les écrans au-dessus) ; `MapView.onPause()` ne fait rien en 11.11, pipeline d'init one-shot + observers dans `MapHost.scope` (`MapContent.kt` ; survivent aux navigations ; attendre `MapSlot.rendering` avant toute attente d'image ou tout délai). `MAP_FILTERED` garde une MapView jetable locale (`FilteredMap.kt`). Rotation et mode sombre ne recréent pas l'Activity (`configChanges` du manifest). **Détail en tête de `ui/map/MapHost.kt` et `ui/map/MapScreen.kt`.**
- **Sources GeoJSON clusterisées** : deux jeux source + 3 layers (`PinLayers` dans `MapLayers.kt`) : `CORPUS` (tous les arbres) et, dessous, `FILTER` (subset du filtre rapide). Posés avec le style lui-même (`withPins`) : l'ancre du puck existe dès qu'un style est chargé. `setGeoJson(jsonString)` sur source en RAM, jamais `GeoJsonSource(id, URI("asset://..."))` avec clustering — MapLibre tile l'asset, le clustering Supercluster casse cross-tile (grilles d'arbres à zoom haut, rien à dezoom).
- **Hit-test à deux niveaux** : les clusters des deux jeux (tap → zoom + 2 borné, jamais `getClusterExpansionZoom` : crash natif possible, maplibre-native #3519), puis leurs points (tap → fiche).
- **Coloration pins** : expression `case(remarquable, match-id, match-sk)` reconstruite via `buildDiscoveryExpression`, appliquée par `setProperties(circleColor(...))`. Les ids `Long` sont cast en `Int` pour le `match` (les `idbase` parisiens tiennent dans 32 bits — quirk DSL Java MapLibre sur les longArrays).
- **Coloration clusters** : Supercluster additionne `discovered` au regroupement, donc chaque capture re-pousse le corpus (`observeCorpus`, debounce 1 s). Au démarrage, une seule vague : `ArbresApp.preloadedCorpus` prépare les arbres découvertes comprises pendant que le style charge. `buildArbresGeoJson` réécrit l'asset octet par octet, sans parseur ; propriété absente = 0 ou `false`. Contrat de format : `id`, `remarquable`, `sk` dans cet ordre (vérifié par `check_assets.py`). Ni l'asset ni le résultat ne restent en mémoire : `setGeoJson` copie la chaîne sur le main thread, sa taille compte.
- **Fond de carte de repli** : si le style en ligne ne répond pas, fond uni, puis retour automatique au vrai style dès qu'il est joignable (`runWithStyle` dans `BaseStyle.kt`). Changer de style invalide l'ancien objet `Style` : tout ce qui en dépend vit dans le `content` de `runWithStyle`, annulé puis relancé.
- **`queryRenderedFeatures`** : SIGSEGV natif si la surface de la carte n'existe pas encore (view tout juste rattachée : le détachement détruit le moteur de rendu). Hors tap de l'utilisateur, toujours passer par `awaitArbresRendered`, qui attend une image dessinée.
- **Rendu au repos** : halo, cône et positions GPS redessinent la carte sans fin ; `capIdleRendering` plafonne la cadence tant que la caméra est immobile. Un état animé (radar, FAB) se lit au dessin (`graphicsLayer`, `Canvas`), jamais dans le corps d'un composable.
- **Capture flow** : `rememberCaptureController` dans `ui/map/CaptureLauncher.kt`. Au tap : permission CAMERA → GPS frais (< 30 s, < 30 m) → URI FileProvider → `TakePicture()` → INSERT Room (check `file.length() > 0`). État pendant (`PendingCapture`) dans le `SavedStateHandle` du `MapViewModel` (survie process death pendant l'intent caméra). La décision « 1re espèce » (`PendingCapture.willCelebrate`) est figée AVANT le launch caméra et pilote à la fois le voile de transition (`MapHost.captureTransitionSk`, rendu par `ArbresNavHost` AU-DESSUS du NavHost — jamais dans `MapScreen`, il fade-rait avec lui pendant la nav) et la nav vers la fiche espèce : la carte n'est jamais visible entre la validation photo et la fiche. Fermer la sheet via `closeDetail()` (sortie de composition), jamais `sheetState.hide()` — la fenêtre dialog de la `ModalBottomSheet` vit au-dessus de tout le contenu de l'Activity, voile compris.
- **Migration Room sur asset DB** : bump version dans `@Database` + `addMigrations(...)`. `CREATE TABLE` matche pile-poil ce que Room génère, sinon `schemaCheck` rejette au runtime (cf. `MIGRATION_1_2` qui crée `capture`). Pour l'asset DB elle-même, n'altérer que côté script Python.
- **Refresh du dataset** : `createFromAsset` ne copie l'asset qu'à la 1re installation. `DatasetSync` (`onOpen`) compare `dataset-version.txt` (SHA-256 de la DB, écrit par `build_dataset.py`) à la version installée et applique le diff à la table `arbre`. Jamais d'écriture dans `capture` ; un arbre capturé garde ses mesures et reste en base même s'il disparaît d'OpenData (sinon les badges de mesure se reverrouillent ; les autres sont protégés par les classements passés, cf. *Badges binaires*). Toujours commiter DB **et** `dataset-version.txt` ensemble (vérifié par `DatasetSyncTest`). La base peut mettre quelques secondes à s'ouvrir : lectures ponctuelles des repositories sous `withContext(IO)`.
- **Géoloc** : `LocationManager` natif uniquement (sans Google Play Services). Bridge MapLibre → `LocationProvider` via `attachMapLibreLocationBridge`, indispensable au 1er run post-grant (`LocationListener` natif peut rester muet ~10 s alors que MapLibre reçoit ses fix). `computeInitialCamera` non-bloquant sur le chemin critique. Pin Location en `RenderMode.COMPASS` : le cône de vision (`ic_location_cone` via `bearingDrawable`) est orienté par le CompassEngine interne MapLibre — capteur coupé avec `isLocationComponentEnabled = false` au dispose ; `layerAbove(CLUSTER_COUNT_LAYER_ID)` fixe le z-order du puck au-dessus des arbres indépendamment du timing d'activation. **Détail complet en tête de `ui/map/MapScreen.kt`.**
- **GPS partagé par owners** : hors de `LocationProvider`, on n'appelle que `acquire(ctx, owner)` / `release(owner)` — le GPS ne coupe qu'au dernier release (la carte et le `HuntAudioService` détiennent chacun leur part ; la carte rend la sienne dès que l'app passe en arrière-plan ; un `stop()` inconditionnel couperait le GPS de l'autre). `start()` nu = amorce post-grant uniquement (exception documentée dans `WelcomeScreen`). Chaque mode carte a son owner (`map` / `map-filtered`) : les launchers de permission partagés doivent acquérir l'owner du mount courant, pas un owner en dur.
- **Chasse audio (FGS)** : l'état vit dans `HuntSession` (`ArbresApp`), **writer unique = `HuntAudioService`** — pour les trois flows : `active` (`true` en `onStartCommand`, `false` en `onDestroy` — l'UI ne bascule jamais le flag, pas d'optimisme), `voiceStatus` (écrit via le callback de `HuntVoice`, `null` hors session) et `stoppedUnexpectedly` (posé en `onDestroy` sur arrêt subi — ni `ACTION_STOP` ni requête `HuntSession.stop()` consommée ; l'UI ne fait qu'acquitter via `acknowledgeUnexpectedStop` après sa snackbar). La notification n'est repostée que si son texte change ou si elle a été balayée. Teardown de l'état uniquement dans `onDestroy` (y compris `HuntVoice.shutdown()` — la voix vit sur un Handler main, indépendante du `serviceScope` que `stopNow` annule ; l'audio focus est demandé par annonce/bip et rendu par le seul id courant, cf. tête de `HuntVoice.kt`). Piège Android : chaque livraison `startForegroundService` (y compris `ACTION_STOP` re-délivré par la notification) crée l'obligation d'appeler `startForeground` avant destruction — `stopSelf()` nu crashe l'app ; tout chemin d'arrêt passe par `ensureForeground` + `stopNow` (cf. tête de `HuntAudioService.kt`). Le ✕ du panneau (comme le toggle) ne `stop()` que si l'audio est réellement actif — pendant un start en vol (un `stopService` immédiat crasherait pareil), il pose une intention d'arrêt différée (`MapHost.stopHuntAudio()`), consommée dans `MapHost.scope` à l'activation réelle du service, même si on a quitté la carte entre-temps.
- **Caméra** : persiste dans la view du `MapHost` entre deux mounts ; recadrage GPS auto une seule fois par vie d'Activity (`MapHost.autoRecenterDone`) — la caméra de l'utilisateur est sacrée. Tout fix servant à cadrer (bootstrap, recadrage auto, FAB localisation) passe par `isRecentFix()` (15 min, `LocationProvider`) : un last-known de la veille ne cadre jamais la carte — on démarre sur Paris et on recentre au 1er fix frais.
- **Filtre rapide** (`MapHost.quickFilter`, boutons sheet « Toute l'espèce » / « Tout le genre ») : `observeQuickFilter` remplit la source `FILTER`, attend qu'elle soit dessinée, puis cache `CORPUS` ; défiltrer ré-affiche `CORPUS`, resté en place — jamais de re-push du corpus pour un filtre, jamais `setFilter` de layer (le clustering Supercluster ne refiltre pas). Désiré = `quickFilter`, affiché = `appliedQuickFilter` ; un échec réaligne le premier sur le second. Survit aux navigations, annulé par un saut pulse (`pendingPulseArbreId`). La caméra ne bouge ni au filtrage ni au défiltrage.
- **FileProvider** : authority `${applicationId}.fileprovider`, paths dans `res/xml/file_paths.xml` (uniquement `external-files-path/captures/` — privé à l'app, effacé à la désinstallation).
- **Onboarding + nav** : `ArbresNavHost.startDestination` est **une constante** (`Routes.map()`). `NavHost` mémoïse son graphe sur `(route, startDestination)` ; si `startDestination` était dérivée d'un `Flow`, le round-trip `null → false → true` reconstruirait le graphe et remonterait `MapScreen` plusieurs fois — une instance transiente jouerait la séquence intro tips et appellerait `markSplashIntroSeen()` avant l'instance stable, l'intro ne joue alors jamais. Redirection vers `WELCOME` via `LaunchedEffect(onboardingDone)`, splash overlay couvre la transition. `popUpTo(WELCOME) { inclusive = true }` au tap « Commencer » pour purger le backstack.
- **Splash tips** : `.first()` au mount sur `splashIntroSeen` (figé dans un `mutableStateOf`), jamais `collectAsState` — sinon le re-emit après `markSplashIntroSeen()` re-launch le `LaunchedEffect` rotation et casse la séquence intro. **Détail complet en tête de `ui/map/SplashTipsController.kt`.**
- **Saisonnalité** : la saison de chaque capture est enregistrée (`CaptureEntity.season`, déduite de la date), mais aucun écran ne s'en sert — l'ancien sélecteur de saison a été retiré (cycle *Justesse*). `Season.ordinal` est stable car persisté dans `CaptureEntity.season` — ne pas réordonner l'enum.
- **Backup additif** : pas de transaction Room enveloppante, idempotent via dédup `(arbreId, timestamp)`. Bumper `BackupModels.CURRENT_SCHEMA_VERSION` quand le format change, garder l'ancien lecteur en path versionné.
- **Badges binaires** : `BadgeState(def, unlockedAt)`, un critère franchi une fois fige le ts. Statiques dans `BadgeCatalog.ALL` (10 badges), familles dynamiques (`familier_genre_*` 26 genres ≥ `GENRE_FAMILIER_MIN_SPECIES`=7 espèces / `familier_arr_*` 20 arr. + 2 bois) assemblées par `BadgeCatalog.full(...)`. Pas de table Room, dérivé à la volée. **Un badge acquis le reste** : `BadgeEvaluator.evaluateAll` évalue les captures avec le classement courant et avec ceux des datasets passés (`assets/classements-passes.json`, cf. `data/Classement.kt`) et garde la date la plus ancienne. Un classement passé ne juge que les captures antérieures à sa `fin` ; sans `fin` il est encore ouvert, `tools/clore_classements.py` le ferme à la release (vérifié par `release.yml`). `build_dataset.py` y archive le classement sortant à chaque refresh — le commiter avec les autres assets, ne jamais en retirer une version publiée. Couverture arr propagée par `SpeciesIndex.effectivelyCapturedSpecies` (capturer un chêne couvre `Quercus sp.`). Contrat `arr_key_slug` (Python) ↔ `parseArrKey` / `ArrKey.idSlug` (Kotlin) à tenir aligné.
- **Routes** : déclarer dans `Routes` (helper de construction si paramétrée) + `composable(...)` dans `ArbresNavHost`. Paramètres typés via `navArgument(...)`. Le saut « voir cet arbre » (fly-to ~600 ms à zoom 20 + halo pulse 2 s, `ValueAnimator` JVM à retrait auto) ne passe **pas** par un param de route — il rejouerait à chaque retour sur l'entrée MAP : c'est l'intent one-shot `MapHost.pendingPulseArbreId`, posé avant un `navigate(Routes.map())` en `launchSingleTop` (jamais deux entrées MAP empilées), consommé par l'effet pulse de `MapScreen`. Câblé depuis fiche-remarquable, fiche-espèce et fiche-genre (via `PhotoLightbox`).
- **Tokens couleur** : pas de `Color(0xFF...)` hardcodé — `MaterialTheme.arbresColors` (or, écorce, feuilleClaire, feuilleSombre, remarquableOrange) ou Material3 scheme. Fraunces uniquement sur display/headline/titleLarge.

## Décisions à connaître

- **Style de carte** : OpenFreeMap (`https://tiles.openfreemap.org/styles/liberty`) — gratuit, sans clé, OSM. Référence dans `res/values/strings.xml` → `map_style_url`. Dépendance externe gentille mais sans SLA ; à terme, prévoir un fallback (Versatiles, Protomaps self-host) si OpenFreeMap tombe.
- **MapLibre Android 11.11.0** — choisi pour le 16 KB page-size alignment côté `libmaplibre.so`. Warning résiduel possible sur `libandroidx.graphics.path.so` (tiré par Compose) : indépendant de MapLibre, à régler via bump du Compose BOM si encore visible.
- **Pas de Hilt / DI framework** au MVP. Singletons construits dans `ArbresApp` et consommés via `data/RepositoryProvider.kt` (`rememberXxx()` côté Compose, extensions `Context.xxx()` côté VMs).
- **Licence** : MIT (cf. `LICENSE` à la racine).
- **Pas de feature flags, pas d'A/B**. C'est une app perso.
- **Pas de service externe au runtime.** La fiche-espèce ne fait pas exception : tout est pré-baké dans `assets/species-info.json` (texte Wikipedia FR + stats Paris) à build-time par `tools/build_dataset.py`. 502 des 949 espèces portent une photo de référence embarquée (`assets/species-photos/` + manifest `species-photos.json`, officielles Ville de Paris + cascade Wikimedia Commons/iNaturalist CC0/PD/CC-BY, cuites à build-time) illustrant le hero de la fiche espèce ; les crédits par image sont générés dans `CREDITS.md` par le build. Toujours aucun appel réseau au runtime.

## Workflow & docs

Trois fichiers se partagent la planification produit, sans recouvrement :

| Fichier | Rôle | Quand l'éditer |
|---|---|---|
| `ROADMAP.md` | Plan opérationnel vivant : *Cycle en cours* (très détaillé), *Prochains cycles* (1-3 noms, scope dégradé), *Cycles livrés post-1.0* (résumé 3-5 lignes), *Historique pré-1.0* (figé). | À chaque rotation de cycle, et quand le détail d'un prochain cycle se précise. |
| `BACKLOG.md` | File d'attente non ordonnée des items capturés (audit, retours, idées, bugs). 1 ligne = 1 item, format `- [TAG] description (origine, date)`. | Append-only en cours de session. Tri en lot au début d'un cycle. |
| `CHANGELOG.md` | Vérité release immuable (Keep a Changelog, SemVer). | À chaque tag, et là **seulement**. |

**Naming** : les cycles sont nommés par codename court (ex. *Vérité*, *Photos*, *Variantes*) — **jamais** par numéro SemVer. SemVer n'apparaît que dans `CHANGELOG.md` au moment du tag, choisi a posteriori selon ce qui a réellement shippé.

**Tags BACKLOG** : `[ ]` (à trier), `[→Codename]` (rangé dans un cycle), `[creuser]` (mérite réflexion avant arbitrage), `[refusé]` (tranché négatif, conserver la trace pour ne pas re-débattre). Origine : `audit`, `user:moi`, `user:F&F`, `gh#42`, `device-test`. Triage en 5 min en début de cycle.

**Procédure de rotation d'un cycle** (à exécuter quand l'utilisateur dit « ferme le cycle X » ou équivalent) :
1. Compresser le bloc « Cycle en cours » de `ROADMAP.md` à 3-5 lignes (intent + résultat + lien CHANGELOG entry).
2. Pousser ce résumé en tête de « Cycles livrés post-1.0 » avec date et version SemVer effective.
3. Vérifier que `CHANGELOG.md` a bien la nouvelle entrée `[X.Y.Z]` détaillée.
4. Promouvoir le cycle suivant de « Prochains cycles » → « Cycle en cours », et le détailler item par item depuis le BACKLOG (items `[→Codename]` du nouveau cycle).
5. Marquer dans `BACKLOG.md` les items absorbés par le cycle clôturé comme livrés (les retirer ou ligne barrée).

**GitHub Issues** = boîte aux lettres externe, pas backlog. Quand un retour arrive en issue, le rapatrier dans `BACKLOG.md` (avec `gh#N` en origine), répondre « noté, suivi via CHANGELOG » et fermer. Évite de gérer deux backlogs.

## Quand tu travailles ici

- **Sous-agents Opus** : pour tout chantier non trivial, délègue à des sous-agents **Opus** les tâches qui s'y prêtent — exploration du code, conception du plan, et **systématiquement la vérification** : relecture adversariale du diff par un agent Opus indépendant avant de conclure un sprint (contrats Android, chemins de teardown, régressions). C'est ce process qui a intercepté les crashs FGS de l'item 1 d'Écho et le piège `<queries>` TTS de l'item 2. **L'implémentation se délègue selon le volume** : volumineuse ou parallélisable (migration multi-fichiers, refactor mécanique répétitif) → sous-agents ; item cohérent d'un seul tenant → l'agent principal la garde (contexte complet du plan), la vérification indépendante restant obligatoire dans les deux cas.
- Avant de toucher au build, regarde `gradle/libs.versions.toml` — c'est la source de vérité des versions.
- N'introduis pas de dépendance Google/Firebase/AdMob/Analytics. Le projet doit rester installable et utilisable sans Google Play Services.
- Si tu modifies `ArbreEntity`, regénère la base avec `python3 tools/build_dataset.py` (sinon Room rejette l'asset). Le schéma SQL du script doit matcher pile-poil ce que Room génère.
- Si tu ajoutes une nouvelle entity Room, **pas d'évolution du schéma asset** : ajouter une migration `MIGRATION_N_N+1` dans `ArbreDatabase` qui crée la table côté Room (cf. `MIGRATION_1_2` qui crée `capture`).
- **Ne supprime ni ne réindexe `species-index.json`** sans réfléchir : les rows `capture.speciesIndex` réfèrent ces ints. Le script de build préserve les indices existants — toujours commiter `species-index.json` avec la nouvelle version.
- **Ne réordonne pas `Season`** : son `ordinal` est persisté dans `CaptureEntity.season`. Ajouter un nouveau bucket = ajouter à la fin et migrer les rows existantes côté Room.
- Si tu ajoutes un badge statique : `BadgeDef` dans `data/Badge.kt` (l'enregistrer dans `BadgeCatalog.ALL`) + branche `unlockOnce(...)` dans `BadgeEvaluator.evaluate(...)` + branche dans `ui/badges/BadgeIcons.kt`. Le compteur du `BadgesScreen` se base sur `badgeRepo.catalog.size` — pas de constante hardcodée. Les familles « Familier » sont dérivées du dataset, pas à éditer badge par badge. Si tu touches `arr_key_slug` (build) ou `parseArrKey`/`ArrKey.idSlug` (Kotlin), garde-les alignés — sinon le dénominateur de `arr-species.json` ne correspond plus à ce que l'évaluateur accumule.
- Si tu changes le format de backup : bumper `BackupModels.CURRENT_SCHEMA_VERSION`, garder un path d'import versionné (le format actuel = v1), tester re-import du même zip = idempotent.
- Si tu ajoutes une route : la déclarer dans `Routes` (avec helper de construction si paramétrée) **et** ajouter le `composable(...)` correspondant dans `ArbresNavHost`. Les paramètres typés passent par `navArgument(...)`.
- Tout retour, idée ou bug capté en cours de session va d'abord dans `BACKLOG.md` (1 ligne, tag `[ ]` si non trié). Ne pas écrire directement dans `ROADMAP.md` — c'est la rotation de cycle qui promeut.

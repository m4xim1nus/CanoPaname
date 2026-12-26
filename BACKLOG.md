# Backlog

File d'attente brute. Tout retour, idée ou bug atterrit ici en 1 ligne au format :

```
- [TAG] description courte (origine, date)
```

**Tags** : `[ ]` à trier, `[→Codename]` rangé dans un cycle, `[creuser]` mérite réflexion avant arbitrage, `[refusé]` tranché négatif.
**Origines** : `audit`, `user:moi`, `user:F&F`, `gh#N`, `device-test`.

Triage en lot au début de chaque cycle. Process complet dans `CLAUDE.md` (*Workflow & docs*).

---

## À trier

- [ ] Badges de rareté : les classements passés s'appliquent aussi aux captures d'aujourd'hui. Une espèce à 9 arbres qui en comptait 4 en v1.6.0 donne encore « Quatuor » ; 94 espèces concernées. Conforme à la règle validée, mais plus généreux que « ne pas perdre un badge ». Alternative : dater chaque classement archivé (claude:relecture-Justesse, 2026-12-26)
- [ ] Même espèce sous deux noms dans OpenData, donc deux fiches : Cupressus/Hesperocyparis arizonica et macrocarpa, Sorbus aria/Aria edulis, Ulmus glabra (Huds.), Catalpa xerubescens/x erubescens, Juniperus x media/x pfitzeriana ; coquille Fraxinus « Ianuginosa ». À fusionner par `SPECIES_FIXUPS`, ce qui change les rangs (claude:Justesse, 2026-12-26)
- [ ] Profil : le total des genres (204) compte Aronia et Enkianthus, qui n'ont plus d'arbre → 100 % impossible (claude:Justesse, 2026-12-26)
- [ ] 16 espèces ont une fiche Ville de Paris sans photo et sautent la cascade ; 14 y trouveraient une image (claude:Justesse, 2026-12-26)
- [ ] 5 résumés d'espèce affichent « [réf. nécessaire] » ; les résumés d'espèce n'ont pas été relus, contrairement à ceux des genres (claude:Justesse, 2026-12-26)
- [ ] Calendriers douteux laissés faute de source : fruits des Zelkova, Betula, Cercidiphyllum, Celtis occidentalis et Morus alba. À revoir avant Variantes (claude:Justesse, 2026-12-26)
- [ ] 125 photos iNaturalist créditées « CC BY » sans version (93 sur 218 retrouvées) ; photo d'*Abies grandis* CC BY ou domaine public, à trancher (claude:Justesse, 2026-12-26)
- [ ] `tools/requirements.txt` demande Pillow < 12, la 12.3 est installée et fonctionne (claude:Justesse, 2026-12-26)
- [ ] Chasse audio : tourner l'écran dans la seconde qui suit le ✕, pendant le démarrage, perd encore l'arrêt (la notification permet d'arrêter) → porter l'intention dans `HuntSession` (claude:relecture-Justesse, 2026-12-26)

## Cycle Justesse

_Livré sur `main` le 2026-12-26, à retirer à la rotation du cycle. L'étape 4 (répétition d'Écho) est décrite dans `ROADMAP.md`._

### 1. Badges

- ~~[→Justesse] Badges acquis pour toujours : Pokédex, Rareté et Familier d'un genre se reverrouillent quand le classement change (ex. Charme commun remplace Poirier de Chine dans le top 10). Accorder le badge s'il est mérité avec un classement passé (audit ; principe validé par user:moi, 2026-12-26)~~

### 2. Noms, textes, calendriers

- ~~[→Justesse] Noms français faux ou mal écrits : Nyssa sylvatica « Deutzie scabre », « Gingko biloba », « Chene rouvre », « Haut Bois », Prunus armeniaca « Armeniaca vulgaris », Liriodendron « Arbre aux lis »… `pick_vernacular_from_redirects` prend la redirection la plus courte ; `GENUS_ONLY_RE` rejette 17 titres français valides (audit, 2026-12-26)~~
- ~~[→Justesse] Espèces à 0 arbre comptées dans la désambiguïsation → « Sophora du Japon (Styphnolobium japonicum) » sans homonyme réel (audit, 2026-12-26)~~
- ~~[→Justesse] Textes de genre faux ou absents : Cercis → « gainerie », Euonymus → « fusain à dessin », Stewartia, Eucommia ; ~20 genres décrits par une seule espèce, 15 sans texte. Piste : essayer le nom latin d'abord (audit, 2026-12-26)~~
- ~~[→Justesse] Calendriers faux : Eriobotrya et Ilex 12 mois sur 12, Lagerstroemia, Prunus sargentii ; Koelreuteria « 154 m ». Il faut un mode « écraser » à `merge_override`. Prérequis de Variantes (« en fleur ») (audit, 2026-12-26)~~
- ~~[→Justesse] Tips faux ou périmés restants : camphrier, 205 genres, écureuil, mini-carte, `app.species_photos`, `app.familier`. Celui des badges « pour toujours » redevient vrai avec l'étape 1 (audit, 2026-12-26)~~
- ~~[→Justesse] Affichage : « 1 arbres », « 0,0 % », arrondissements « sur-représentés » avec un ratio < 1 (audit, 2026-12-26)~~
- ~~[→Justesse] Le build avertit quand une espèce fournie tombe à 0 arbre (taxon renommé par la Ville → alias à ajouter dans `SPECIES_FIXUPS`) (audit, 2026-12-26)~~
- ~~[→Justesse] Crédits photo : la version de la licence CC BY (2.0, 3.0, 4.0) est perdue (audit, 2026-12-26)~~
- ~~[→Justesse] GeoJSON : coordonnées à 6 décimales (~10 cm) → −3,9 Mo (audit, 2026-12-26)~~

### 3. Robustesse

- ~~[→Justesse] Localisation approximative : `ACCESS_COARSE_LOCATION` ni déclarée ni demandée, Android 12+ l'exige avec FINE (audit, 2026-12-26)~~
- ~~[→Justesse] `host.scope` sans `CoroutineExceptionHandler` : une exception d'enrichissement tue l'app (audit, 2026-12-26)~~
- ~~[→Justesse] `getClusterExpansionZoom` peut planter en natif (maplibre-native #3519, non reproduit ici) → zoom + 2 (audit, 2026-12-26)~~
- ~~[→Justesse] Double tap sur retour = écran blanc → `dropUnlessResumed` ; WELCOME peut être empilé deux fois (audit, 2026-12-26)~~
- ~~[→Justesse] Les splashes laissent passer les taps vers la carte (audit, 2026-12-26)~~
- ~~[→Justesse] Suppression d'une capture : le reverrouillage de l'espèce ou du genre est mal annoncé (audit, 2026-12-26)~~
- ~~[→Justesse] Import interrompu si on quitte le Profil : le résultat est perdu (relancer reprend sans doublon) (audit, 2026-12-26)~~
- ~~[→Justesse] Chasse audio : annoncer la perte du GPS ; `guidanceLoop` meurt en silence sur exception (audit, 2026-12-26)~~
- ~~[→Justesse] `huntAudioPending` et `huntStopWhenActive` vivent dans `MapScreen` : quitter la carte pendant le démarrage (~1 s) perd l'arrêt demandé, le service démarre malgré le ✕ → les déplacer dans `MapHost` (claude:vérif-Écho-items4-5, 2026-07-27)~~

### 5. Ménage et docs

- ~~[→Justesse] Code mort : `SeasonSelector`, `SeasonAmbience`, `ArchiveBanner`, `SeasonStore`, `LatinBinomial`, `snapEasing` ; corriger `CLAUDE.md` en même temps. Garder l'enum `Season`, persisté (audit, 2026-12-26)~~
- ~~[→Justesse] `PRIVACY.md` et README en retard sur la chasse audio : notifications, service de localisation, synthèse vocale, positions GPS dans la sauvegarde ZIP (audit, 2026-12-26)~~
- ~~[→Justesse] README : statut périmé (« v1.3.2 »), et annoncer la version web [canopaname.org](https://canopaname.org) pour iPhone / navigateur (pwa:release-mirror-1.6.0, 2026-07-16)~~
- ~~[→Justesse] README : refaire les 6 captures d'écran, faisable sur émulateur (claude:tour-fin-Netteté, 2026-06-13)~~
- ~~[→Justesse] CI : tests Python et contrôle de cohérence des assets ; retirer l'étape « Stub » (audit, 2026-12-26)~~

## Cycle Fluidité

- [→Fluidité] Filtre rapide et carte filtrée : une 2ᵉ source dédiée au lieu de re-pousser et regrouper tous les points (défiltrage mesuré à ~42 s) ; corrige aussi `lastPushed` désynchronisé dans `launchDiscoveryObservers` (device-test, 2026-06-13 ; audit, 2026-12-26)
- [→Fluidité] FilterSplash saccadé : `addArbresLayers` bloque le main thread 1-4 s pour une espèce commune (device-test, 2026-06-13)
- [→Fluidité] Démarrage : une seule vague quand le GeoJSON enrichi est prêt ; réduire le pic mémoire de l'enrichissement (audit, 2026-12-26)
- [→Fluidité] Profil, « Arbres déverrouillés » : une requête par espèce, rejouée 17 fois pour l'historique, alors que le compte est dans `species-info.json` (idem `ArboretumScreen`) (audit, 2026-12-26)
- [→Fluidité] Batterie : GPS de la carte non relâché en arrière-plan ; frames continues (bouton GPS, radar) ; notification repostée toutes les 5 s à texte identique (audit, 2026-12-26)
- [→Fluidité] Rotation = redémarrage complet de la carte (`configChanges` ou portrait verrouillé) (audit, 2026-12-26)
- [→Fluidité] Fond de carte de repli : revenir seul à la vraie carte quand le réseau revient (audit, 2026-12-26)
- [→Fluidité] Découper `MapScreen.kt` ; tests sur `filterGeoJsonBySpecies` et `enrichGeoJsonWithDiscovery` (audit, 2026-12-26)

## Cycle Variantes

- [→Variantes] Refonte Arboretum « états » : la colonne `season` devient `variants` (en fleur, tout nu, fruits, bébé, géant) (user:moi, 2026-05-07)
- [→Variantes] Bébé/géant détectés au build : ingérer `stadedeveloppement` (rempli à ~82 %), circonférence en complément (92 %) ; déclaration utilisateur pour le reste (user:moi, 2026-05-07 ; audit, 2026-12-26)
- [→Variantes] Re-capture du même arbre dans un état nouveau = upgrade visible élément Arboretum (user:moi + audit V2#4, 2026-05-07)
- [→Variantes] Migration Room 3→4 et bump du format de sauvegarde ; la PWA lit les mêmes ZIP, la prévenir (user:moi, 2026-05-07)
- [→Variantes] Badges variantes émergent du nouveau modèle (user:moi, 2026-05-07)

## Cycle Finitions

- [→Finitions] Thème incomplet : le violet Material par défaut ressort (boutons de carte, fiche espèce) ; contrastes faibles en clair, texte violet sur vert en sombre, barre d'état illisible sur la carte en sombre (audit, 2026-12-26)
- [→Finitions] Accessibilité : calendrier, galerie et histogramme muets pour TalkBack ; police à 200 % non tenue ; arbres difficiles à toucher (±20 px) (audit, 2026-12-26)
- [→Finitions] États vides qui clignotent au chargement ; position de défilement perdue au retour (audit, 2026-12-26)
- [→Finitions] Photo principale de la fiche espèce décodée trop petite (`SpeciesHero.kt`) ; balayage de la visionneuse cassé après un zoom (audit, 2026-12-26)
- [→Finitions] Historique hebdomadaire accessible seulement par appui long ; tri « Historique » des Remarquables et libellés à harmoniser (audit, 2026-12-26)

## À creuser

### Onboarding & premier lancement

_Premier contact avec l'app : le WelcomeScreen n'est pas lu, la permission localisation n'est jamais demandée spontanément. Probablement à traiter ensemble._

- [creuser] WelcomeScreen pas lu, intro depuis la carte — fold pressenti (user:F&F + user:moi 2026-05-07 ; fold proposé 2026-05-21 ; sorti du cycle Netteté 2026-06-12, à re-discuter avant arbitrage)
- [creuser] Vrai install frais (permission localisation jamais accordée) : personne ne demande la permission spontanément, carte sur Paris jusqu'au tap FAB — demander au 1er affichage carte post-onboarding (one-shot, refus respecté) ? À intégrer à la réflexion fold WelcomeScreen (item ci-dessus) (device-test, 2026-06-12)

### Aide à l'identification

_Aider à reconnaître / distinguer les espèces. Même logique, à arbitrer ensemble._

- [creuser] **Écran Comparaison d'espèces** : long-press 600 ms sur une card Arboretum (cancel si déplacement > 8 px, iOS contextmenu fallback) ouvre un bottom-sheet picker des autres espèces capturées, puis route `#/compare/{skA}/{skB}` qui affiche les deux fiches en side-by-side — empilées verticalement sur téléphone, deux colonnes parallèles à scroll indépendant sur tablette. Utile pour distinguer espèces proches (Quercus robur vs petraea, Tilia cordata vs platyphyllos). Implémenté côté PWA, à reconsidérer pour Android si le besoin se confirme. (pwa:livraison-dev-externe, 2026-05-13 ; passé en revue pour Boussole 2026-05-14 — non retenu, garder pour cycle ultérieur ; sorti de la proposition Herbier 2026-05-21)
- [creuser] Mini-quiz ou capacité d'identification entre espèces partageant le même `nc` (Quercus robur vs petraea, Tilia cordata vs platyphyllos) (claude:analyse, 2026-05-08 ; refusé du cycle Catalogue 2026-05-10 — scope dédié, UX du quiz + génération de paires + scoring trop coûteux à empiler)
- [creuser] Aide à l'identification des genres/espèces — item parapluie de la sous-famille ; pourrait devenir creux si « Comparaison d'espèces » est livrée

### Engagement & rétention

_Mécaniques de ré-engagement, en tension avec le ton « compagnon de balade calme »._

- [creuser] CTA « Aller sur la carte » — Boutons dans les empty states (Arboretum historique, Remarquables historique, Profil vide).
- [creuser] Notifications push : digest mensuel opt-in vs rien (audit-tension#1)
- [creuser] Quêtes hebdomadaires locales, opt-in, sans push (audit V2#3, 2026-05-06 ; déplacé depuis Endgame 2026-05-12 quand le cycle a été dissous)
- [creuser] Leaderboard optionnel et minimaliste ? (en tension avec l'invariant CLAUDE.md « pas de classement » ; gardé en creuser sur choix user:moi 2026-05-20)

### Chasse audio (suites d'Écho)

_Élargissements identifiés au cadrage du cycle Écho — même infra service/TTS, faciles à ajouter après._

- [creuser] Mode veille passif : annonce spontanée < ~300 m d'un remarquable non capturé **sans chasse active** — on court son parcours habituel, l'app souffle les opportunités (user:moi + claude:cadrage-Écho, 2026-07-22)
- [creuser] Earcons sonar/Geiger en zone finale (cadence/hauteur qui montent en approchant) — prolonge le thème radar, complément ou alternative au TTS (user:moi + claude:cadrage-Écho, 2026-07-22)
- [creuser] Boutons médias des écouteurs « répéter la dernière annonce » — nécessite MediaSession (claude:cadrage-Écho, 2026-07-22)
- [creuser] Cadence GPS dégradée quand la carte n'est pas à l'écran : les 500 ms existent pour le drift du pin MapLibre, sans objet écran éteint pendant une chasse audio — batterie à mesurer sur une vraie course de 30 min avant l'item 3 (claude:vérif-Écho-item1, 2026-07-27)
- [creuser] Alerte espèce nouvelle : pas de cap par session — immobile dans un parc arboré dense (max mesuré : 49 espèces actives < 40 m à l'École du Breuil, 4 autres points > 40), une annonce toutes les 60 s pendant ~49 min ; même racine : chaque alerte ré-estampille `lastSpokenAtMs`, donc le rappel périodique 3 min du guidage ne part jamais tant que la zone alimente des alertes (bénin — le rappel borne le silence, or on entend quelque chose). Usage courant sage (médiane 2-5 espèces/40 m) ; si gênant sur device : cap par session (~10) ou cooldown conditionné au déplacement depuis la dernière alerte (claude:vérif-Écho-item6, 2026-07-27)
- [creuser] Alerte espèce nouvelle : un refus d'audio focus (appel téléphonique en cours) droppe l'annonce alors que l'espèce est déjà marquée annoncée pour la session — non détectable sans faire remonter un retour de `HuntVoice.speak` ; résidu assumé, documenté dans `announceNewSpeciesIfDue` (claude:vérif-Écho-item6, 2026-07-27)

### Elargissement de l'app

_Plus d'arbres, plus de fun_

- [creuser] Combler les vides du dataset sur les 4 jardins gérés hors Ville de Paris (Luxembourg/Sénat ~2 980 réels vs 243 en base, Plantes/MNHN ~2 000 vs 79, Tuileries/CMN, Villette/EPPGHV) — `les-arbres` ne couvre que la voirie municipale. MNHN et Sénat n'ont pas de dump open data exploitable ; OSM (`natural=tree` + `species=`) est la seule piste automatisable mais **verdict non rendu** (recherche incomplète : 4 requêtes Overpass à exécuter hors sandbox, critère = ratio `species=` ≥ ~70 %). Détails, arbitrages déjà pris (namespace `idbase`, qualité minimale lat/lon/genre/espèce) et requêtes dans `docs/audit-arbres-jardins-hors-ville.md`. (user:moi, 2026-05-20)
- [creuser] Script `tools/scout_other_cities.py` qui interroge OpenData de villes du Grand Paris et produit un md de faisabilité (user:moi, 2026-05-07)

### Technique

_Hors cycle, sans effet visible._

- [ ] Dépendances : AGP, Kotlin, Compose BOM, Room, MapLibre et navigation ont environ deux ans de retard. Session dédiée, juste après une release (jamais juste avant), MapLibre 13 en dernier (audit, 2026-12-26)
- [ ] Résolution Wikidata multi-QID non déterministe dans `resolve_via_wikidata` : un binôme peut matcher plusieurs entités Wikidata (P225), le code garde le 1er binding renvoyé et l'ordre SPARQL n'est pas garanti → mis-résolution possible. Cas réel : `Vitex agnus-castus` (sk 934) résolu sur `Zanthoxylum armatum` (Q6170892) au 1er build du refresh (summary + nv pollués « Poivre de Timut »), correct au rebuild isolé ; contourné par override nv « Gattilier ». Garde-fou heuristique `_frtitle_genus_mismatch` tenté puis **retiré** (faux positifs prouvés sur synonymes inter-genres légitimes, ex. `Sorbus aria`→page `Aria edulis`, `Malus trilobata`→`Eriolobus trilobatus`). Vrai fix = quand plusieurs QID matchent, préférer l'entité `instance-of/subclass taxon` ou celle dont le genre attendu apparaît (claude:refresh-étape0, 2026-07-16)
- [ ] [data] Caches texte Wikipédia non committés : un build depuis un clone neuf n'est pas reproductible (audit, 2026-12-26)
- [ ] 4 WebP principales S9 (source Paris) dépassent le budget ~800px grand côté : `27-0` 941px, `102-0` 1015px, `237-0`/`475-0` 1100px (hauteur ; largeurs ≤ 750px). Décodables et légères, aucun impact fonctionnel — re-crop/downscale optionnel côté `essence_pdf.py` (claude:vérif-S11, 2026-07-15)

## Refusé

- [refusé] Stop in-app de la chasse audio en carte filtrée (`HuntPanel` non monté sous `huntActive && !isFiltered`) — tranché à l'item 5 d'Écho (user:moi, 2026-07-27) : la notification est la surface de contrôle officielle du service et la sortie de filtre est à un tap ; monter le panel (ou un stop minimal) coûterait un 2e radar animé et des collisions de layout pour un cas rare (origine claude:vérif-Écho-item1, 2026-07-27)
- [refusé] Cascade attributs Wikidata/POWO/Wikipedia/EOL pour les 584 espèces hors fiches-essences — sondes réseau réelles : rendement = la famille seule (~98 % via P171*, CC0), tout le reste indisponible ou non structuré ; ne justifie pas un sprint. Piste réactivable : famille-seule Wikidata genre-centrique, injection ess={"fam":…} dans write_species_info, zéro code Kotlin (S8 Herbier, abandonné 2026-07-15)
- [refusé] Fiche espèce consultable non capturée (cellules « ??? » tappables → fiche aperçu) — renversement de la décision du 2026-06-14 : la fiche n'est PAS consultable tant que l'espèce n'est pas capturée, cœur du game design, la découverte se mérite en marchant. Aucun code à retirer, les « ??? » étaient restés non cliquables (S12 Herbier, refusé 2026-07-16, user:moi)
- [refusé] Discriminant visuel pour remarquables jumeaux indistinguables en liste : deux « Marronnier / PARC DES BUTTES CHAUMONT / 7 RUE BOTZARIS » strictement identiques côte à côte (catalogue + fiche espèce « Arbres remarquables de cette espèce ») — réalité du dataset (deux individus physiques distincts à la même adresse), pas une erreur (claude:tour-fin-Netteté, 2026-06-13 ; user:moi 2026-06-13 : refusé)
- [refusé] Bouton partage PNG sur fiche espèce (audit-C, tension single-player vs F&F à trancher - trop loin d'un intérêt)
- [refusé] Carte chromatique vert/jaune/gris par arrondissement (audit V2#5, 2026-05-06 ; user:moi 2026-05-12 lors du cadrage Progression : la barre « X / 22 arrondissements visités » dans le Profil + le badge « Maître du Xe » suffisent pour mettre sur la piste, l'overlay chromatique sur la carte serait redondant et chargerait inutilement la vue principale)
- [refusé] Liste « Espèces manquantes » + bouton « Trouver le plus proche » sur fiche espèce non capturée (audit-A, 2026-05-06 ; user:moi 2026-05-09 : philosophie « découverte en marchant », la 81e espèce se trouve en tapant un pin gris à proximité, le côté quête est porté par les Remarquables ★)
- [refusé] Planificateur d'itinéraire / boucle de marche greedy nearest-neighbour passant par N arbres jamais capturés, presets 1/2/3/5 km, CTA depuis fiche espèce (pwa:livraison-dev-externe, 2026-05-13 ; passé en revue pour Boussole 2026-05-14 — non retenu ; user:moi 2026-05-21 : refusé — contredit « découverte en marchant », même motif que le refus « Espèces manquantes » en plus directif, et chevauche le mode chasse Étoile)
- [refusé] Carte flottante « prochaine espèce à découvrir » suggérant la closest never-captured species, refresh à chaque fix GPS, tap → fly-to + ouvre sheet (pwa:livraison-dev-externe, 2026-05-13 ; passé en revue pour Boussole 2026-05-14 — non retenu ; user:moi 2026-05-21 : refusé — « va ici ensuite » permanent, même motif que le refus « Espèces manquantes »)
- [refusé] Refonte modèle remarquables : espèce-boss vs vraie quête (audit V2#2 ; user:moi 2026-05-21 : outdated — la question structurelle a été de facto tranchée vers « vraie quête / individu » par les cycles Progression et Boussole, fiche-remarquable individuelle déverrouillée à la capture, comptage par arrondissement, mode chasse Étoile)
- [refusé] Table `photo` 1:N + backup `schemaVersion = 2` (BACKLOG cycle Photos d'origine ; user:moi 2026-05-09 : le modèle Room actuel 1 capture = 1 photo supporte déjà N photos par arbre/espèce via N captures, pas de migration nécessaire)
- [refusé] Cold-start « 7-10 s freeze » signalé par audit (user:moi 2026-05-07 : audit faux, pas de problème de temps long bloquant au 1er lancement)
- [refusé] 4 badges saisonniers v1.1.0 proposés par audit (user:moi 2026-05-07 : caduques, on supprime les saisons)
- [refusé] Mini-transition d'ambiance switch saison (audit-D2 ; user:moi 2026-05-07 : caduque, suppression saisons)
- [refusé] Anticlimax du déblocage des 38 147 platanes (audit-tension#4 ; audit lui-même recommande de laisser tel quel — l'effet « wow » au J+3 vaut son anticlimax)
- [refusé] Pré-affichage fiche remarquable enrichie même non capturée, bandeau « Pas encore découvert » (audit-B, 2026-05-06 ; déplacé depuis Endgame 2026-05-12 — c'est une chasse avec assez d'infos avec la distance)

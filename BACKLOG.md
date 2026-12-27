# Backlog

File d'attente brute. Tout retour, idée ou bug atterrit ici en 1 ligne au format :

```
- [TAG] description courte (origine, date)
```

**Tags** : `[ ]` à trier, `[→Codename]` rangé dans un cycle, `[creuser]` mérite réflexion avant arbitrage, `[refusé]` tranché négatif.
**Origines** : `audit`, `user:moi`, `user:F&F`, `gh#N`, `device-test`.

Triage en lot au début de chaque cycle. Trié le 2026-12-27 (items de *Données* vérifiés dans le code et les assets) : rangé par cycle, puis du plus au moins prometteur. Process complet dans `CLAUDE.md` (*Workflow & docs*).

---

## À trier

- [ ] Cèdre remarquable du parc de Choisy (106181) : nommé « Cèdre de l'Atlas », mais le texte de la Ville parle du cèdre du Liban (claude:test-rc1, 2026-12-27)

## Cycle Synchro PWA

- [→Synchro PWA] PWA : `importer.ts` refuse les sauvegardes v2 (champ `variants` par capture) ; les lire, au moins en ignorant le champ (claude:Variantes, 2026-12-26)
- [→Synchro PWA] PWA : `species-index.json` porte `to` sur une espèce fusionnée (sk retenu). Traduire à la lecture des captures comme `SpeciesIndex.retenue`, et juger les classements passés avec le nom d'époque (`Classement.espece`) (claude:Données, 2026-12-27)

## Cycle Dépendances

- [→Dépendances] Dépendances : AGP, Kotlin, Compose BOM, Room, MapLibre et navigation ont environ deux ans de retard. Session dédiée, juste après une release (jamais juste avant), MapLibre 13 en dernier (audit, 2026-12-26)

## Cycle Identification (à cadrer avec Max)

- [creuser] **Écran Comparaison d'espèces** : long-press 600 ms sur une card Arboretum (cancel si déplacement > 8 px, iOS contextmenu fallback) ouvre un bottom-sheet picker des autres espèces capturées, puis route `#/compare/{skA}/{skB}` qui affiche les deux fiches en side-by-side — empilées verticalement sur téléphone, deux colonnes parallèles à scroll indépendant sur tablette. Utile pour distinguer espèces proches (Quercus robur vs petraea, Tilia cordata vs platyphyllos). Implémenté côté PWA, à reconsidérer pour Android si le besoin se confirme. (pwa:livraison-dev-externe, 2026-05-13 ; passé en revue pour Boussole 2026-05-14 — non retenu, garder pour cycle ultérieur ; sorti de la proposition Herbier 2026-05-21)
- [creuser] Mini-quiz ou capacité d'identification entre espèces partageant le même `nc` (Quercus robur vs petraea, Tilia cordata vs platyphyllos) (claude:analyse, 2026-05-08 ; refusé du cycle Catalogue 2026-05-10 — scope dédié, UX du quiz + génération de paires + scoring trop coûteux à empiler)
- [creuser] Aide à l'identification des genres/espèces — item parapluie de la sous-famille ; pourrait devenir creux si « Comparaison d'espèces » est livrée

## À creuser

### Données, au prochain refresh

- [creuser] Tant que le classement v1.6.0 reste ouvert, quelques espèces devenues moins rares donnent encore leur badge de rareté d'avant (Catalpa x erubescens 3 → 8 arbres, Juniperus x pfitzeriana 4 → 6, et 6 autres par le refresh). Sans gravité, laissé tel quel. Pour une fusion future : garder de préférence le nom qui n'était pas rare (claude:relecture-Données, 2026-12-27)
- [creuser] Une fusion future peut faire baisser le nombre de variantes, donc reverrouiller un badge de variantes. Sans effet tant que Variantes n'est pas publié ; à traiter avant la première fusion d'après (claude:Données, 2026-12-27)
- [ ] La courbe « Genres découverts » compte les remarquables, « Non spécifié » et les genres sans arbre, pas le compteur du Profil : les deux peuvent différer d'une unité (claude:relecture-Données, 2026-12-27)
- [creuser] Résumés au contenu douteux, laissés faute de source : Quercus canariensis (« Chêne biliaire »), Carpinus cordata (« taillé en cube »), Rhamnus cathartica, Picea schrenkiana (« 50 mètres »), Aesculus turbinata (claude:Données, 2026-12-27)

### Après le test en rue

_L'usage réel dira si ces items valent le coup._

- [ ] Le halo du point GPS, à lui seul, fait redessiner la carte sans fin (cadence plafonnée dans Fluidité) : le retirer économiserait plus encore, mais les positions GPS relancent aussi le rendu (claude:Fluidité, 2026-12-26)
- [creuser] Cadence GPS dégradée quand la carte n'est pas à l'écran : les 500 ms existent pour le drift du pin MapLibre, sans objet écran éteint pendant une chasse audio — batterie à mesurer sur une vraie course de 30 min avant l'item 3 (claude:vérif-Écho-item1, 2026-07-27)
- [creuser] Alerte espèce nouvelle : pas de cap par session — immobile dans un parc arboré dense (max mesuré : 49 espèces actives < 40 m à l'École du Breuil, 4 autres points > 40), une annonce toutes les 60 s pendant ~49 min ; même racine : chaque alerte ré-estampille `lastSpokenAtMs`, donc le rappel périodique 3 min du guidage ne part jamais tant que la zone alimente des alertes (bénin — le rappel borne le silence, or on entend quelque chose). Usage courant sage (médiane 2-5 espèces/40 m) ; si gênant sur device : cap par session (~10) ou cooldown conditionné au déplacement depuis la dernière alerte (claude:vérif-Écho-item6, 2026-07-27)
- [creuser] Mode veille passif : annonce spontanée < ~300 m d'un remarquable non capturé **sans chasse active** — on court son parcours habituel, l'app souffle les opportunités (user:moi + claude:cadrage-Écho, 2026-07-22)
- [creuser] Earcons sonar/Geiger en zone finale (cadence/hauteur qui montent en approchant) — prolonge le thème radar, complément ou alternative au TTS (user:moi + claude:cadrage-Écho, 2026-07-22)
- [creuser] Boutons médias des écouteurs « répéter la dernière annonce » — nécessite MediaSession (claude:cadrage-Écho, 2026-07-22)
- [creuser] Alerte espèce nouvelle : un refus d'audio focus (appel téléphonique en cours) droppe l'annonce alors que l'espèce est déjà marquée annoncée pour la session — non détectable sans faire remonter un retour de `HuntVoice.speak` ; résidu assumé, documenté dans `announceNewSpeciesIfDue` (claude:vérif-Écho-item6, 2026-07-27)

### Petites améliorations

- [creuser] WelcomeScreen pas lu, intro depuis la carte — fold pressenti (user:F&F + user:moi 2026-05-07 ; fold proposé 2026-05-21 ; sorti du cycle Netteté 2026-06-12, à re-discuter avant arbitrage)
- [creuser] CTA « Aller sur la carte » — Boutons dans les empty states (Arboretum historique, Remarquables historique, Profil vide).
- [creuser] Étiqueter une photo de mai débloque un badge daté de mai, donc absent des « derniers badges » du Profil ; il est maintenant annoncé par un message (claude:Variantes, 2026-12-26)

### Plus d'arbres

- [creuser] Combler les vides du dataset sur les 4 jardins gérés hors Ville de Paris (Luxembourg/Sénat ~2 980 réels vs 243 en base, Plantes/MNHN ~2 000 vs 79, Tuileries/CMN, Villette/EPPGHV) — `les-arbres` ne couvre que la voirie municipale. MNHN et Sénat n'ont pas de dump open data exploitable ; OSM (`natural=tree` + `species=`) est la seule piste automatisable mais **verdict non rendu** (recherche incomplète : 4 requêtes Overpass à exécuter hors sandbox, critère = ratio `species=` ≥ ~70 %). Détails, arbitrages déjà pris (namespace `idbase`, qualité minimale lat/lon/genre/espèce) et requêtes dans `docs/audit-arbres-jardins-hors-ville.md`. (user:moi, 2026-05-20)
- [creuser] Script `tools/scout_other_cities.py` qui interroge OpenData de villes du Grand Paris et produit un md de faisabilité (user:moi, 2026-05-07)

### Peu probable

_En tension avec le ton « compagnon de balade calme »._

- [creuser] Quêtes hebdomadaires locales, opt-in, sans push (audit V2#3, 2026-05-06 ; déplacé depuis Endgame 2026-05-12 quand le cycle a été dissous)
- [creuser] Notifications push : digest mensuel opt-in vs rien (audit-tension#1)
- [creuser] Leaderboard optionnel et minimaliste ? (en tension avec l'invariant CLAUDE.md « pas de classement » ; gardé en creuser sur choix user:moi 2026-05-20)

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

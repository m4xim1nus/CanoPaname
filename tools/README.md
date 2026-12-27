# tools/

Scripts de build hors `:app`. `build_dataset.py` a besoin de `requirements.txt`
(PDF et WebP) ; le reste, tests compris, tourne avec la stdlib.

## `build_dataset.py`

Génère tous les assets data consommés par l'app à partir du CSV OpenData
`les-arbres`.

```bash
cd tools
python3 build_dataset.py
```

### Sorties

| Fichier (sous `app/src/main/assets/`) | Rôle |
|---|---|
| `databases/arbres-paris.db` | Room (fiche détail), schéma identique à `ArbreEntity`. |
| `databases/dataset-version.txt` | SHA-256 de la DB : dit à l'app qu'il faut resynchroniser Room (`DatasetSync.kt`). À commiter avec la DB. |
| `arbres-paris.geojson` | MapLibre, source clusterisée (`id`, `remarquable`, `sk`). |
| `species-index.json` | Lookup `sk → {g, e, nc?, u?, nv, n?, to?}` (cf. format ci-dessous). |
| `dataset-stats.json` | Totaux affichés en Arboretum (`totalArbres`, `totalEspeces`, `totalEspecesIdentifiees`, `totalRemarquables`). |
| `species-info.json` | Stats Paris + résumé Wikipedia FR + lien fiche PDF Ville de Paris par espèce. |
| `remarquables-info.json` | Qualification + résumé + cultivar pour chaque arbre remarquable. |
| `genre-info.json` | Résumé Wikipedia FR du genre + stats agrégées (count, top 3 espèces, top 3 arr), pour tous les genres de l'index. |
| `classements-passes.json` | Classements des datasets passés (rangs, espèces à 1..5 arbres, remarquables par arrondissement), pour que les badges restent acquis. `fin` = dernier jour dont les captures comptent avec ce classement, posé à la release par `clore_classements.py`. Le build y archive le classement sortant quand il change : à commiter, ne jamais en retirer une version publiée. |
| `variantes.json` | Variantes possibles par espèce : feuillage, arbres « bébé » et « géant ». Écrit par `variantes.py`, relançable seul (ni réseau ni dépendance). |
| `splash-tips.json` | Banque ~240 tips rotatifs du `ColdStartSplash` (fusion statique + dataset). |

Le CSV brut OpenData (`les-arbres.csv`, ~80 Mo) est mis en cache dans `tools/`
au premier run et n'est pas re-téléchargé si déjà présent : **supprimer le
fichier pour récupérer des données fraîches**. Gitignore.

La Ville renomme parfois un taxon (`x Cupressocyparis` → `x Hesperotropsis`) :
le build avertit quand une espèce qui avait des arbres tombe à 0. Ajouter alors un
alias dans `SPECIES_FIXUPS`, sinon les captures existantes pointent sur une espèce
vide.

### À régénérer

- avant chaque release (pour avoir les données fraîches),
- quand le schéma `ArbreEntity` change (le `CREATE TABLE` du script doit
  rester synchrone avec ce que Room génère, sinon `createFromAsset()` crashe
  au premier lancement).

## Phases du build

`build()` enchaîne :

1. **Garde-fous + snapshot pré-build** — `load_existing_species_index()` lit
   l'ancien `species-index.json` (préservation des `sk` entre runs).
   `load_pre_build_state()` lit en plus l'ancien `species-info.json` pour
   capturer la présence WP par sk (entrée du sanity check #2).
2. **Lecture CSV + ingestion SQLite + GeoJSON streamé** — boucle unique sur
   ~213 k rows, agrégation par espèce (`count_by_sk`, `nom_commun_by_sk`,
   `heights_by_sk`, `circs_by_sk`, `arr_by_sk`).
3. **Fixups + normalisation** — `apply_species_fixups()` rebinde les coquilles
   latines (table `SPECIES_FIXUPS`) avant lookup `sk` ; `espece` vide ou
   `n. sp.` → forme canonique `sp.` ; `genre == "Non spécifié"` filtré dur
   (compteur séparé).
4. **`dataset-stats.json`** écrit (compte `totalEspecesIdentifiees` excluant
   les zombies count = 0 et les `u: true`).
5. **Wikidata SPARQL** — `resolve_via_wikidata()` (batchs de 50, cache
   permanent). Fournit `qid`, `wp` (titre Wikipedia FR), `vernacularNames`
   (P1843 @fr).
6. **Wikipedia REST** — `write_species_info()` récupère les summaries pour les
   espèces non encore cachées et écrit `species-info.json`.
7. **Cascade nv + Pokédex** — `compute_vernacular_and_pokedex()` enchaîne
   override → P1843 → frTitle → redirects → résumé → construit, désambigue les
   collisions (le suffixe va à l'entrée à 0 arbre, pas à l'espèce présente), assigne
   les `n` Pokédex par `sk` croissant. Écrit `species-index.json`.
8. **Sanity checks** — `verify_species_invariants()` exécute les 5 contrôles
   ci-dessous. Raise sur les régressions structurelles, warn sur les signaux
   éditoriaux.
9. **Remarquables + splash tips** — `write_remarquables_info()` puis
   `write_splash_tips()` (fusion static + dataset).

## Sanity checks

| # | Action | Critère |
|---|---|---|
| 1 | **raise** | un `sk` connu pré-build a disparu du nouvel index, ou une fusion (`to`) ne mène pas à une espèce de l'index |
| 2 | **raise** | une espèce avec `count > 100` a perdu sa page Wikipedia FR (cache `.wikidata-cache/{sk}.json` `miss=True` ou sans `wp`, alors qu'elle avait `wp` au build précédent) |
| 3 | **raise** | `> 50` rows OpenData portent `genre == "Non spécifié"` strict |
| 4 | **raise** | les `nv` finaux ne sont pas uniques après désambiguation |
| 5 | **warn** | une espèce > 1000 captures tombe sur la branche `construit` (candidat `VERNACULAR_OVERRIDES`) |

Le check #1 protège les captures Room déjà stockées chez l'utilisateur (qui
réfèrent les espèces par leur int). Le #2 attrape les renames d'articles
Wikipedia ou les pages supprimées. Le #3 attrape un drift OpenData ou une
régression du drop dur sprint 1. Le #4 verrouille la promesse d'unicité du
catalogue. Le #5 signale les espèces très courantes mais sans nom vernaculaire
résolu — candidats à override manuel curaté.

## Caches

Tous lazy permanents. Pour invalider, supprimer le dossier. Ceux de texte et le
choix des photos sont **commités** : un clone neuf redonne les mêmes fiches. Restent
hors du dépôt le CSV, les PDF des fiches de la Ville (190 Mo) et les images d'origine
(110 Mo). Le CSV et les PDF se retéléchargent. Une image absente est remplacée par le
WebP déjà embarqué. `CANOPANAME_OFFLINE=1` n'interroge ni
l'API de la Ville ni les sources de photos : il suffit du CSV et des PDF.

Après une fusion (`SPECIES_FIXUPS`), regarder si l'ancien `sk` avait une photo et pas le
nouveau : dans ce cas, recopier `resolved/{ancien}.json` en `{nouveau}.json`.

| Cache | Contenu | Invalider |
|---|---|---|
| `.wikidata-cache/{sk}.json` | `qid`, `wp`, `summary`, `vernacularNames` | `rm -rf tools/.wikidata-cache` |
| `.wikipedia-aliases-cache/{sk}.json` | redirects bruts vers l'article binôme ; le choix du nom est refait à chaque build | `rm -rf tools/.wikipedia-aliases-cache` |
| `.wikipedia-genre-cache/{slug}.json` | summary Wikipedia FR du genre, nom latin d'abord (champ `v` = version du format) | `rm -rf tools/.wikipedia-genre-cache` |
| `.remarquables-cache/` | API V2 paginated remarquables | `rm -rf tools/.remarquables-cache` |
| `.essences-cache-v2/` | API V2 paginated fiches essences PDF | `rm -rf tools/.essences-cache-v2` |
| `.species-photos-cache/resolved/{sk}.json` | photo choisie par la cascade, licence et auteur | supprimer le fichier de l'espèce |

## Corrections à la main

Jamais dans un asset : le build suivant l'écraserait.

| Fichier | Corrige |
|---|---|
| `SPECIES_FIXUPS` (`build_dataset.py`) | une espèce sous deux noms, ou une coquille latine. L'ancien `sk` porte `to` = `sk` retenu, et l'app y rattache ses captures. Pas de chaîne A → B → C. |
| `summary-overrides.json` | un résumé Wikipédia, par paires `[avant, après]`. Le build s'arrête si un « avant » n'est plus dans l'article : relire la correction. |
| `essence-overrides.json` | une valeur fausse ou illisible dans une fiche de la Ville |
| `ESSENCE_COQUILLES` (`build_dataset.py`) | coquilles et graphies flottantes, sur toutes les fiches |
| `ESSENCE_SOUS_ESPECES` (`build_dataset.py`) | une fiche de sous-espèce rangée sous la mauvaise espèce |
| `PHOTOS_CHOISIES` (`species_photos_cascade.py`) | une photo qui montre mal l'espèce, ou une autre |
| `VERNACULAR_OVERRIDES` (`build_dataset.py`) | un nom français |

Les caches sont incrémentaux : seules les espèces nouvelles ou perdues sont
re-fetchées. Un build à chaud (caches présents) prend ~30 s ; un build à froid
~30 min (~907 espèces × Wikidata + Wikipedia REST throttled à 3 req/s).

## Format `species-index.json`

Tableau d'objets, un par espèce. Champs :

| Champ | Type | Notes |
|---|---|---|
| `i` | int | `sk` stable, persisté dans `CaptureEntity.speciesIndex`. **Jamais** réindexer. |
| `g` | str | Genre latin (ex. `Quercus`). |
| `e` | str | Épithète spécifique (ex. `robur`, `sp.`). |
| `nc` | str? | Nom commun le plus fréquent du CSV (`libellefrancais`). Optionnel. |
| `u` | bool? | `true` si entrée non identifiée (`sp.` / `n. sp.` / Non spécifié). Présent uniquement quand vrai. |
| `nv` | str | Nom vernaculaire **unique** post-désambiguation (titre Arboretum). |
| `to` | int? | Espèce fusionnée : `sk` de l'espèce retenue. Elle-même n'a plus d'arbre. |
| `n` | int? | Numéro Pokédex stable, identifiées (non `u`) avec `count > 0` seulement. |

Préservation des `sk` entre runs : critique pour les captures Room déjà
stockées chez l'utilisateur. Le script lit l'ancien `species-index.json` au
démarrage et réutilise les ids existants ; les nouveaux `(g, e)` héritent de
`max(sk) + 1`. Une corruption du fichier (`SpeciesIndexCorrupt`) avec une DB
asset présente fait `sys.exit(1)`.

## `build_tips_preview.py`

Génère `docs/tips/index.html` : page HTML autonome de **revue éditoriale** des
splash tips (ce n'est pas un artefact consommé par l'app, juste un outil de
relecture).

```bash
python3 tools/build_tips_preview.py
```

Lit `app/src/main/assets/splash-tips.json` (la banque fusionnée static + dataset).
La page liste tous les tips groupés par catégorie — `intro` dans l'ordre figé du
1er lancement, puis `dataset` (généré, on relit la chute pas les chiffres),
`history`, `popculture`, `player` (placeholders rendus avec des valeurs
d'exemple + gabarit brut affiché). Pour chaque tip : un verdict `RAS` / `à tuer` /
`formulation à revoir` / `chute à réécrire` + un commentaire libre, persistés en
`localStorage` (la revue
se fait en plusieurs fois). Le bouton « Exporter mon avis » produit un bloc texte
copiable des tips à traiter — à recoller dans le sprint qui intègre les retours.

À régénérer après chaque `python3 tools/build_dataset.py` (les chiffres dataset
changent). `docs/tips/index.html` est committé.

## `check_assets.py`

Vérifie que les assets committés vont ensemble : empreinte de la DB, nombre
d'arbres (DB = GeoJSON = `dataset-stats.json`), `sk` uniques et connus de
l'index, espèces fusionnées sans arbre, une fiche par remarquable, photos du manifest
présentes. À lancer avant de committer un dataset
régénéré ; la CI le lance à chaque push.

```bash
python3 tools/check_assets.py
```

## Tests

Testés offline (ni réseau, ni CSV, ni `requirements.txt` — sans Pillow, un seul
test est sauté) ; la CI les lance aussi :

```bash
cd tools
python3 -m unittest
```

## Notes

- Source : <https://opendata.paris.fr/explore/dataset/les-arbres/>
- Le dataset `arbresremarquablesparis` est utilisé en complément pour la
  fiche enrichie (qualification, résumé, cultivar).
- Trees sans `geo_point_2d` ou `idbase` valides sont ignorés silencieusement.
- Hauteur/circonférence à 0 sont stockées NULL (= donnée manquante).

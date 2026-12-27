#!/usr/bin/env python3
"""
Construit la base SQLite + le GeoJSON pré-cuits des arbres parisiens
à partir du dataset OpenData `les-arbres`.

Sorties :
- ../app/src/main/assets/databases/arbres-paris.db   (Room, fiche détail)
- ../app/src/main/assets/arbres-paris.geojson        (MapLibre, source clusterisée)
- ../app/src/main/assets/species-index.json          (lookup int -> {genre, espece})
- ../app/src/main/assets/dataset-stats.json          (totals affichés en Arboretum)
- ../app/src/main/assets/classements-passes.json     (classements des versions passées, pour que les badges restent acquis)
- ../app/src/main/assets/arr-species.json            (slug ArrKey -> ids d'arbres remarquables + centroïde — dénominateur des badges « Familier d'arrondissement »)

Schéma SQLite identique à celui que Room générerait pour `ArbreEntity` —
sans cela, `createFromAsset()` rejette la base au runtime.

Les arbres sans `genre` ou `espece` sont filtrés à l'entrée : la mécanique de
découverte est par espèce, ils n'ont rien à raccrocher. Les `speciesIndex`
sont persistés dans `species-index.json` et préservés entre exécutions —
sans ça, regénérer la base casserait les captures déjà enregistrées chez
l'utilisateur (qui réfèrent les espèces par leur int).

Stdlib uniquement (urllib + csv + sqlite3 + json), aucun pip install requis.
"""

from __future__ import annotations

import csv
import hashlib
import html
import http.client
import json
import os
import re
import sqlite3
import statistics
import subprocess
import sys
import tempfile
import time
import unicodedata
import urllib.error
import urllib.parse
import urllib.request
from collections import defaultdict
from pathlib import Path

import variantes

CSV_URL = (
    "https://opendata.paris.fr/api/explore/v2.1/catalog/datasets/"
    "les-arbres/exports/csv?lang=fr&timezone=Europe%2FBerlin"
    "&use_labels=false&delimiter=%3B"
)

ROOT = Path(__file__).resolve().parent.parent
RAW_CSV = ROOT / "tools" / "les-arbres.csv"
ASSETS_DIR = ROOT / "app" / "src" / "main" / "assets"
OUT_DB = ASSETS_DIR / "databases" / "arbres-paris.db"
OUT_DATASET_VERSION = ASSETS_DIR / "databases" / "dataset-version.txt"
OUT_GEOJSON = ASSETS_DIR / "arbres-paris.geojson"
OUT_SPECIES_INDEX = ASSETS_DIR / "species-index.json"
OUT_DATASET_STATS = ASSETS_DIR / "dataset-stats.json"
OUT_SPECIES_INFO = ASSETS_DIR / "species-info.json"
OUT_REMARQUABLES_INFO = ASSETS_DIR / "remarquables-info.json"
OUT_GENRE_INFO = ASSETS_DIR / "genre-info.json"
OUT_SPLASH_TIPS = ASSETS_DIR / "splash-tips.json"
OUT_ARR_SPECIES = ASSETS_DIR / "arr-species.json"
OUT_CLASSEMENTS_PASSES = ASSETS_DIR / "classements-passes.json"
OUT_SPECIES_PHOTOS_DIR = ASSETS_DIR / "species-photos"
OUT_SPECIES_PHOTOS_MANIFEST = ASSETS_DIR / "species-photos.json"
OUT_CREDITS_MD = ROOT / "CREDITS.md"
STATIC_SPLASH_TIPS = ROOT / "tools" / "splash-tips-static.json"

# Placeholders runtime supportés côté Kotlin (cf. SplashTipsController). Toute
# autre clé `{xxx}` rencontrée dans un tip player du JSON statique fait
# planter le build — sinon affichage de `Tu as croisé {???} espèces.` brut.
SUPPORTED_PLACEHOLDERS = {"speciesCount", "remarquableCount", "daysSinceFirst"}
# Placeholders des tips statiques remplacés au build (cf. `_static_tip_values`) :
# un chiffre du dataset écrit en dur se périme au refresh suivant.
BUILD_PLACEHOLDERS = {
    "nbArbresMilliers", "nbEspeces", "nbRemarquables",
    "nbEspecesUniques", "nbEspecesMoitie",
}
PLACEHOLDER_RE = re.compile(r"\{([a-zA-Z]+)\}")

# Filtrage strict des arrondissements parisiens dans les agrégats `arr_*` :
# `endswith("e")` matche aussi « Hauts-de-Seine », à exclure des analyses.
ARR_PARIS_FORMAT_RE = re.compile(r"^\d+(?:er|e)$")


def is_paris_arr(a: str) -> bool:
    return bool(ARR_PARIS_FORMAT_RE.match(a))

REMARQUABLES_URL = (
    "https://opendata.paris.fr/api/explore/v2.1/catalog/datasets/"
    "arbresremarquablesparis/records"
)
REMARQUABLES_CACHE_DIR = ROOT / "tools" / ".remarquables-cache"
REMARQUABLES_PAGE_SIZE = 100  # API V2 plafonne à 100 par page

ESSENCES_URL = (
    "https://opendata.paris.fr/api/explore/v2.1/catalog/datasets/"
    "fiches-essences-du-guide-des-essences-de-paris/records"
)
# `-v2` : le cache v1 ne stockait que 3 champs (nom_latin/nom_commun/pdf).
# Depuis le cycle Herbier (S1) on fetch le record complet (~28 champs
# structurés : port, feuillage, taille, exposition, indigénat…) ; versionner
# le dossier force un refetch propre sans geste manuel de purge.
ESSENCES_CACHE_DIR = ROOT / "tools" / ".essences-cache-v2"
ESSENCES_PAGE_SIZE = 100

WIKI_USER_AGENT = "canopaname-build/0.1 (personal Android app, https://github.com/m4xim1nus/CanoPaname)"
WIKIDATA_CACHE_DIR = ROOT / "tools" / ".wikidata-cache"
WIKIDATA_SPARQL_URL = "https://query.wikidata.org/sparql"
WIKIDATA_BATCH_SIZE = 50  # Wikidata accepte largement plus, 50 garde la requête lisible
WIKIDATA_TIMEOUT_S = 60   # SPARQL peut être lent sur des batches de 50
WIKI_REST_THROTTLE_S = 0.3  # ~3 req/s sur restbase une fois qu'on a les vrais titres
WIKI_REST_TIMEOUT_S = 10
WIKI_REST_RETRIES_429 = 4  # backoff 4, 8, 16, 32 s

# Wikipédia FR Action API : pour récupérer les pages qui redirigent VERS un
# article scientifique (ex. « Chêne pédonculé » redirige vers « Quercus robur »
# si l'article principal est titré scientifiquement). Permet de récupérer un
# nom FR exploitable quand frTitle == binôme nu.
WIKIPEDIA_API_URL = "https://fr.wikipedia.org/w/api.php"
WIKI_ALIASES_CACHE_DIR = ROOT / "tools" / ".wikipedia-aliases-cache"
WIKI_ALIASES_THROTTLE_S = 0.3
WIKI_ALIASES_TIMEOUT_S = 10
WIKI_ALIASES_RETRIES_429 = 4

# 1 article Wikipedia FR par genre (~200 fetch one-shot, throttle identique
# au pipeline espèces). Cache permanent ; les misses sont cachés.
WIKIPEDIA_GENRE_CACHE_DIR = ROOT / "tools" / ".wikipedia-genre-cache"
WIKI_GENRE_THROTTLE_S = WIKI_REST_THROTTLE_S
WIKI_GENRE_TIMEOUT_S = WIKI_REST_TIMEOUT_S
WIKI_GENRE_RETRIES_429 = WIKI_REST_RETRIES_429

# Format CSV : « PARIS 5E ARRDT », « PARIS 16E ARRDT », ...
ARR_PARIS_PATTERN = re.compile(r"^PARIS\s+(\d+)(ER|E)\s+ARRDT$", re.IGNORECASE)

# Détecte un binôme latin nu : « Genre espece », « Genre × espece »,
# « Genre x espece » ou genre seul. Sert à filtrer les frTitle/redirects qui
# ne sont en fait que des aliases taxonomiques sans valeur de nv FR.
BINOMIAL_RE = re.compile(r"^[A-Z][a-z\-]+(?:\s+[×x])?\s+[a-z][a-z\-]+$")
# Nom de famille ou d'ordre botanique (« Eucommiacées », « Eucommiales »).
FAMILY_NAME_RE = re.compile(r"(?:aceae|acées?|oideae|ales)$", re.IGNORECASE)
# Regex de redondance `{g} {e} ({g} {e})` (ex. « Aria edulis (Aria edulis) »).
NV_REDUNDANT_RE = re.compile(r"^(\S+)\s+(\S+)\s+\(\1\s+\2\)$")

# Extraction du nom français depuis l'incipit Wikipédia FR. Pattern type :
# « Le marronnier commun, marronnier d'Inde… », « L'érable plane (Acer
# platanoides)… », « Bouleau verruqueux (Betula pendula) est… ». On
# capture le 1er groupe nominal jusqu'au 1er séparateur (virgule, parenthèse,
# « est »/« ou »/« et »).
SUMMARY_NV_RE = re.compile(
    r"^(?:Le\s+|La\s+|L['’]|Les\s+|Un\s+|Une\s+)?"
    r"([^,()\.«»;:—–/]+?)"
    r"(?:\s*,|\s+\(|\s+est\b|\s+ou\b|\s+et\b|\s+sont\b)",
    re.IGNORECASE,
)

# Sidecar de trace post-build : indique pour chaque sk d'où vient son nv. Utilisé
# par `tools/build_report.py` pour générer le tableau de validation HTML.
TRACE_DIR = ROOT / "tools" / "_trace"
OUT_VERNACULAR_TRACE = TRACE_DIR / "vernacular-source.json"
OUT_ESSENCE_EXTRAS_TRACE = TRACE_DIR / "essence-extras.json"

# Coquilles latines récurrentes du CSV OpenData. Appliqué AVANT le lookup
# `species_index` : la row est rebindée vers l'entrée canonique, son `sk`
# préservé. Si la canonique n'existait pas encore c'est elle qui hérite du
# nouveau sk. La clé typo reste dans `species-index.json` comme zombie, sans
# arbre, avec `to` = sk de la canonique : l'app y rattache les captures déjà
# faites (`SpeciesIndex.retenue`). Pas de chaîne A → B → C : réécrire A → C.
SPECIES_FIXUPS: dict[tuple[str, str], tuple[str, str]] = {
    ("Olea", "europea"): ("Olea", "europaea"),
    # Typos OpenData irréductibles côté Wikipedia (audit 2026-05-11).
    # Genre neutre forcé en féminin/masculin :
    ("Styphnolobium", "japonica"): ("Styphnolobium", "japonicum"),
    ("Eriobotrya", "japonicum"): ("Eriobotrya", "japonica"),
    ("Ligustrum", "vulgaris"): ("Ligustrum", "vulgare"),
    # Typos lettre :
    ("Ulmus", "parviflora"): ("Ulmus", "parvifolia"),
    # Synonymes désuets (renommages taxonomiques) :
    ("Ulmus", "campestre"): ("Ulmus", "minor"),
    ("Platanus", "acerifolia"): ("Platanus", "x hispanica"),
    # Zombies binôme-nu avec count > 0 (audit 2026-05-11), synonymes /
    # renommages taxonomiques documentés :
    ("Sorbus", "padus"): ("Prunus", "padus"),
    ("Rhus", "verniciflua"): ("Toxicodendron", "vernicifluum"),
    ("Eriolobus", "trilobata"): ("Malus", "trilobata"),
    ("Populus", "canadensis"): ("Populus", "x canadensis"),
    ("Sequoiadendron", "sempervirens"): ("Sequoia", "sempervirens"),
    # Faux genre OpenData (vraie espèce d'un autre genre) :
    ("Robinia", "ornus"): ("Fraxinus", "ornus"),
    ("Robinia", "pseudocamellia"): ("Stewartia", "pseudocamellia"),
    # Cultivars rebindés sur l'espèce principale :
    ("Fagus", "purpurea"): ("Fagus", "sylvatica"),
    ("Malus", "communis"): ("Malus", "domestica"),
    # `Z. alatum` est l'ancien nom de `Z. armatum` (Poivrier du Timut) ; la
    # page Wikipédia FR existe sous le nom actuel, pas sous le synonyme.
    ("Zanthoxylum", "alatum"): ("Zanthoxylum", "armatum"),
    # Résidu botanique post-Catalogue (item 3, recherche POWO/GBIF 2026-07-16).
    # Rebinds synonymes (le nom source est un synonyme désuet du nom accepté) :
    ("Phellodendron", "japonicum"): ("Phellodendron", "amurense"),  # syn. → cible existante
    ("Zanthoxylum", "bungei"): ("Zanthoxylum", "bungeanum"),        # syn. Planch. → Maxim.
    # Noms botaniquement invalides (aucun taxon accepté, cible réelle indéter-
    # minable sans inspection terrain) → collapse conservateur en `Genre sp.` :
    ("Crataegus", "japonicum"): ("Crataegus", "sp."),
    ("Crataegus", "baccata"): ("Crataegus", "sp."),
    ("Carpinus", "carpinifolia"): ("Carpinus", "sp."),
    # Renommages côté OpenData (export 2026-12-25). On garde l'ancien nom : les
    # captures réfèrent son `sk`, un nouveau les laisserait sur un zombie.
    ("x Hesperotropsis", "leylandii"): ("x Cupressocyparis", "leylandii"),
    ("x Hesperotropsis", "sp."): ("x Cupressocyparis", "sp."),
    ("Tetradium", "daniellii (Hupehense Group)"): ("Tetradium", "daniellii var. hupehensis"),
    ("Pyrus", "communis subsp. pyraster ((L.) Ehrh. )"): ("Pyrus", "pyraster"),
    # Même espèce sous deux noms, les deux avec des arbres (cycle Données). On garde
    # le nom qui a la fiche la mieux remplie, pas forcément le plus récent.
    ("Hesperocyparis", "arizonica"): ("Cupressus", "arizonica"),
    ("Hesperocyparis", "macrocarpa"): ("Cupressus", "macrocarpa"),
    ("Sorbus", "aria"): ("Aria", "edulis"),
    ("Ulmus", "glabra Huds."): ("Ulmus", "glabra"),
    ("Catalpa", "xerubescens"): ("Catalpa", "x erubescens"),
    ("Juniperus", "x media"): ("Juniperus", "x pfitzeriana"),
    # Un seul arbre, remarquable : l'espèce ne pouvait pas être découverte.
    ("Quercus", "suber subsp. Occidentalis"): ("Quercus", "suber"),
    ("Fraxinus", "Ianuginosa"): ("Fraxinus", "lanuginosa"),  # i majuscule pour l
    # Synonymes stricts (GBIF, 2026-12-27).
    ("Betula", "utilis subsp. albosinensis"): ("Betula", "albosinensis"),
    # Dans ce sens : F. fortunei, unique en v1.6.0, aurait donné le badge « Unique »
    # à quiconque photographie l'un des 15 arbres.
    ("Fontanesia", "fortunei"): ("Fontanesia", "phillyreoides subsp. fortunei"),
    # Variété type = l'espèce elle-même. Pas `Pinus nigra subsp. nigra` : le Pin noir
    # d'Autriche se distingue des Pins laricio et de Salzmann, comptés à part.
    ("Betula", "pendula var. pendula"): ("Betula", "pendula"),
    ("Crataegus", "monogyna var. monogyna"): ("Crataegus", "monogyna"),
    ("Pinus", "sylvestris var. sylvestris"): ("Pinus", "sylvestris"),
}

# Au-delà, faute de saisie (marronnier de 10 778 m) : la mesure est ignorée.
# Records plausibles de l'export : 45 m et 792 cm, deux platanes.
MAX_HAUTEUR_M = 50
MAX_CIRCONFERENCE_CM = 1000

# Formes d'épithète signalant une espèce non identifiée (genre connu, espèce
# imprécise ou non renseignée). Normalisées en `sp.` à l'ingestion ; les
# entrées `species-index.json` qui matchent portent le flag `u: true`.
# Inclut les marqueurs OpenData « Fleur n. sp. » / « Fruit n. sp. »
# (cultivars Prunus génériques décoratifs/fruitiers) — basculés en sp.
# conformément à la décision « on ignore les cultivars ».
UNKNOWN_ESPECE_FORMS = frozenset({"sp.", "n. sp.", "fleur n. sp.", "fruit n. sp."})


def apply_species_fixups(genre: str, espece: str) -> tuple[str, str]:
    """Remap les coquilles `(genre, espece)` vers leur forme canonique."""
    return SPECIES_FIXUPS.get((genre, espece), (genre, espece))


def espece_retenue(genre: str, espece: str) -> tuple[str, str]:
    """Sous quel nom une entrée de l'index est comptée aujourd'hui : elle-même,
    sauf coquille ou synonyme (`SPECIES_FIXUPS`) et « n. sp. », lu comme « sp. »."""
    if espece.strip().lower() == "n. sp.":
        espece = "sp."
    return apply_species_fixups(genre, espece)


def is_unknown_species(genre: str, espece: str) -> bool:
    """True si l'entrée doit porter `u: true` dans `species-index.json`."""
    return (
        espece.strip().lower() in UNKNOWN_ESPECE_FORMS
        or genre.strip() == "Non spécifié"
    )


# Overrides manuels du nom vernaculaire FR. Toujours gagnant dans la cascade.
# Curé par revue Explore + validation user.
# Sourcés Wikipédia FR (incipit cité dans le commentaire) ou consensus terrain
# pour les cas sans page WP. Le rapport HTML (`tools/build_report.py`) expose
# la source effective et met en évidence les nouveaux candidats.
VERNACULAR_OVERRIDES: dict[tuple[str, str], str] = {
    # --- Refresh du 2026-12-25 (libellé OpenData fautif ou peu lisible) --------
    ("Cotinus", "obovatus"): "Fustet d'Amérique",
    ("Cornus", "alternifolia"): "Cornouiller à feuilles alternes",
    ("Magnolia", "virginiana"): "Magnolia de Virginie",
    ("Syringa", "pekinensis"): "Lilas de Pékin",
    ("x Sorbopyrus", "auricularis"): "Poirier de Bollwiller",
    ("x Sycoparrotia", "semidecidua"): "Sycoparrotia",
    ("Pyrus", "pyraster"): "Poirier sauvage",
    # Relecture du cycle Justesse : nom courant plutôt que la redirection
    # (« Arbre aux quarante écus », « Saule tortueux » = le seul 'Tortuosa').
    ("Ginkgo", "biloba"): "Ginkgo biloba",
    ("Salix", "matsudana"): "Saule de Pékin",
    # --- Sourcés Wikipédia FR (agent Explore) ----------------------------------
    # « Koelreuteria paniculata, le savonnier, est un arbre… »
    ("Koelreuteria", "paniculata"): "Savonnier",
    # « Quercus phellos, le Chêne à feuilles de Saule, est une espèce… »
    ("Quercus", "phellos"): "Chêne à feuilles de saule",
    # « Cephalotaxus harringtonia, appelé communément Pin à queue de vache… »
    ("Cephalotaxus", "harringtonia"): "Pin à queue de vache",
    ("Carya", "illinoinensis"): "Pacanier",
    ("Cephalotaxus", "fortunei"): "Céphalotaxe de Fortune",
    ("Acer", "tataricum"): "Érable de Tartarie",
    ("Ligustrum", "sinense"): "Troène de Chine",
    ("Betula", "ermanii"): "Bouleau d'Erman",
    ("Betula", "albosinensis"): "Bouleau rouge chinois",
    ("Catalpa", "ovata"): "Catalpa de Chine",
    ("Magnolia", "denudata"): "Magnolia Yulan",
    ("Betula", "davurica"): "Bouleau de Mongolie",
    ("Torreya", "grandis"): "Muscadier de Chine",
    ("Tamarix", "tetrandra"): "Tamaris à quatre étamines",
    ("Torreya", "californica"): "Muscadier de Californie",
    ("Liquidambar", "acalycina"): "Copalme de Chine",
    ("Abies", "homolepis"): "Sapin de Nikko",
    ("Quercus", "rysophylla"): "Chêne à feuilles craquelées",
    ("Quercus", "marilandica"): "Chêne du Maryland",
    ("Tamarix", "parviflora"): "Tamaris à petites fleurs",
    ("Carpinus", "coreana"): "Charme de Corée",
    ("Pinus", "monophylla"): "Pin à une feuille",
    ("Quercus", "falcata"): "Chêne rouge falciforme",
    ("Prunus", "mandshurica"): "Abricotier de Mandchourie",
    ("Quercus", "trojana"): "Chêne de Troie",
    # --- Évidents sans WP (consensus terrain) ----------------------------------
    ("Tilia", "x europaea"): "Tilleul de Hollande",
    ("Pinus", "nigra subsp. nigra"): "Pin noir d'Autriche",
    ("Gleditsia", "triacanthos f. Inermis"): "Févier sans épines",
    ("x Cupressocyparis", "leylandii"): "Cyprès de Leyland",
    ("Magnolia", "x soulangeana"): "Magnolia de Soulange",
    # --- Overrides éditoriaux : préférence usage francophone courant -----------
    # Préférence FR-FR sur la forme stricte de Wikipédia.
    # « Marronnier d'Inde » → « Marronnier commun » (Aesculus hippocastanum) :
    # WP titre l'article « Marronnier d'Inde » mais le sens commun parisien
    # le désigne juste « marronnier » ; « commun » lève l'ambiguïté avec les
    # autres Aesculus (carnea, indica, glabra, pavia).
    ("Aesculus", "hippocastanum"): "Marronnier commun",
    # « Pagode japonaise » → « Sophora du Japon » (Styphnolobium japonicum) :
    # le nom historique du genre Sophora, encore dominant en horticulture.
    # Pas de collision « Sophora du Japon » dans le reste de l'index.
    ("Styphnolobium", "japonicum"): "Sophora du Japon",
    # « Cerisier doux » → « Merisier » (Prunus avium) : nom usuel pour l'espèce
    # sauvage ; « cerisier doux » sonne traduction.
    ("Prunus", "avium"): "Merisier",
    # « Red cedar » → « Thuya géant » (Thuja plicata) : retour à un nom
    # francophone, « red cedar » étant un anglicisme.
    ("Thuja", "plicata"): "Thuya géant",
    # Page WP FR « Zanthoxylum armatum » ne porte pas de titre vernaculaire ;
    # le nom usuel francophone est « Poivrier du Timut » (épice himalayenne).
    ("Zanthoxylum", "armatum"): "Poivrier du Timut",
    # `Z. bungeanum` (cible du rebind `bungei → bungeanum`, item 3) = le poivrier
    # du Sichuan. Nouveau sk canonique sans nc → override pour éviter le binôme nu.
    ("Zanthoxylum", "bungeanum"): "Poivrier du Sichuan",
    # Vitex agnus-castus = le Gattilier. Le nc CSV « Gatillier » est mal
    # orthographié et la résolution Wikidata peut mis-matcher ce binôme sur
    # `Zanthoxylum armatum` (Q6170892) → cet override fige le nv correct et
    # déterministe (l'override genre `Vitex → Gattilier` ne couvre pas le nv
    # d'espèce, capté plus tôt dans la cascade). Voir la dette « résolution
    # Wikidata multi-QID » au BACKLOG pour la cause racine du mis-match summary.
    ("Vitex", "agnus-castus"): "Gattilier",
    # --- Régressions / cohérence refresh OpenData 2026-07-16 -------------------
    # Le CSV `libellefrancais` a perdu des diacritiques et des noms FR à ce
    # refresh. Un override court-circuite la cascade construct (qui ré-abrège
    # via `nc`) ET l'auto-désambiguation (qui suffixerait en genre complet
    # « (Crataegus …) »). On restaure donc la chaîne pré-refresh telle quelle,
    # forme abrégée « (I. épithète) » identique à la fratrie déjà correcte.
    # « Aubépine » régressé en « Aubepine » (accent perdu au refresh) :
    ("Crataegus", "persimilis"): "Aubépine (C. persimilis)",
    # Cohérence diacritiques : nc CSV « Aubepine » sans accent (pré-existant) —
    # tous les Crataegus s'affichent « Aubépine ».
    ("Crataegus", "rotundifolia var. aboriginum"): "Aubépine (C. rotundifolia var. aboriginum)",
    ("Crataegus", "champlainensis"): "Aubépine (C. champlainensis)",
    # `Malus × robusta` : `libellefrancais` devenu tout vide au refresh → la
    # cascade retombait sur le binôme nu « Malus robusta ». Restaure « Pommier
    # à fleurs », qualifié « (M. robusta) » comme les autres pommiers d'ornement.
    ("Malus", "x robusta"): "Pommier à fleurs (M. robusta)",
    # --- Relecture complète des nv (cycle Justesse, 2026-12-26) ----------------
    # Nom cité dans l'article Wikipédia FR, mais hors de portée des règles.
    ("Betula", "papyrifera"): "Bouleau à papier",
    ("Calocedrus", "decurrens"): "Cèdre à encens",
    ("Callistemon", "viminalis"): "Callistemon pleureur",
    ("Cryptomeria", "japonica"): "Cryptomère du Japon",
    ("Diospyros", "kaki"): "Plaqueminier du Japon",
    ("Fagus", "engleriana"): "Hêtre d'Engler",
    ("Luma", "chequen"): "Myrte du Chili",
    ("Nothofagus", "antarctica"): "Hêtre austral",
    ("Nyssa", "aquatica"): "Tupélo aquatique",
    ("Nyssa", "sylvatica"): "Tupélo noir",
    ("Parrotiopsis", "jacquemontiana"): "Parrotie de Jacquemont",
    ("Pinus", "sabiniana"): "Pin gris de Californie",
    ("Populus", "balsamifera"): "Peuplier baumier",
    ("Prunus", "nigra"): "Prunier noir",
    ("Quercus", "macranthera"): "Chêne du Caucase",
    ("Quercus", "dentata"): "Chêne daimyo",
    ("Staphylea", "colchica"): "Staphylier de Colchide",
    # Plusieurs noms valables : le plus usuel ou le plus clair.
    ("Acer", "tataricum subsp. ginnala"): "Érable du fleuve Amour",
    ("Acer", "rufinerve"): "Érable jaspé de gris",  # « à feuilles de vigne » = A. cissifolium
    ("Catalpa", "bignonioides"): "Catalpa commun",
    ("Eucalyptus", "gunnii"): "Gommier de Gunn",
    ("Ficus", "carica"): "Figuier commun",
    ("Ilex", "aquifolium"): "Houx commun",
    ("Laurus", "nobilis"): "Laurier-sauce",
    ("Lagerstroemia", "indica"): "Lilas des Indes",
    ("Maackia", "amurensis"): "Maackie de l'Amour",
    ("Malus", "baccata"): "Pommier de Sibérie",
    ("Malus", "spectabilis"): "Pommier de Chine",  # « remarquable » a un autre sens dans l'app
    ("Malus", "sylvestris"): "Pommier des bois",
    ("Metasequoia", "glyptostroboides"): "Métaséquoia",
    ("Olea", "europaea"): "Olivier",
    ("Phillyrea", "angustifolia"): "Filaire à feuilles étroites",
    ("Phillyrea", "latifolia"): "Filaire à feuilles larges",
    ("Platanus", "occidentalis"): "Platane d'Occident",
    ("Podocarpus", "macrophyllus"): "Pin des bouddhistes",
    ("Populus", "laurifolia"): "Peuplier à feuilles de laurier",
    ("Populus", "tremula"): "Peuplier tremble",
    ("Prunus", "cerasifera"): "Prunier myrobolan",
    ("Prunus", "domestica"): "Prunier domestique",
    ("Prunus", "glandulosa"): "Amandier du Japon",
    ("Prunus", "pendula"): "Cerisier pleureur",
    ("Prunus", "serotina"): "Cerisier tardif",
    ("Pseudotsuga", "menziesii"): "Sapin de Douglas",
    ("Quercus", "coccifera"): "Chêne kermès",
    ("Quercus", "variabilis"): "Chêne-liège de Chine",
    ("Sapindus", "mukorossi"): "Savonnier des Indes",
    ("Zanthoxylum", "piperitum"): "Poivrier du Japon",
    ("Aesculus", "parviflora"): "Pavier blanc",
    # Fiches du guide des essences de la Ville de Paris (`nom_commun`).
    ("Alnus", "x spaethii"): "Aulne de Späth",
    ("Betula", "nigra"): "Bouleau noir",
    ("Catalpa", "bungei"): "Catalpa de Bunge",
    ("Celtis", "julianae"): "Micocoulier de Julian",
    ("Paulownia", "tomentosa"): "Paulownia impérial",
    ("Pistacia", "chinensis"): "Pistachier de Chine",
    ("Quercus", "x hispanica"): "Chêne hispanique",
    ("Quercus", "x kewensis"): "Chêne de Kew",
    ("Quercus", "x turneri"): "Chêne de Turner",
    ("Sorbus", "torminalis"): "Alisier torminal",
    ("Sorbus", "x thuringiaca"): "Alisier de Thuringe",
    # Libellés français de Wikidata (P1843, label, alias).
    ("Acca", "sellowiana"): "Feijoa",
    ("Acer", "triflorum"): "Érable à trois fleurs",
    ("Betula", "occidentalis"): "Bouleau occidental",
    ("Carpinus", "japonica"): "Charme du Japon",
    ("Celtis", "sinensis"): "Micocoulier de Chine",
    ("Corylus", "fargesii"): "Noisetier de Farges",
    ("Poncirus", "trifoliata"): "Citronnier épineux",
    ("Quercus", "alnifolia"): "Chêne doré de Chypre",
    # Noms d'usage établis, sans page Wikipédia FR pour les citer.
    ("Cedrus", "libani subsp. brevifolia"): "Cèdre de Chypre",
    ("Chamaecyparis", "nootkatensis"): "Cyprès de Nootka",
    ("Crataegus", "x lavalleei"): "Aubépine de Lavallée",
    ("Cunninghamia", "lanceolata"): "Sapin de Chine",
    ("Fagus", "sylvatica f. tortuosa (Faux de Verzy Group)"): "Hêtre tortillard",
    ("Juniperus", "x pfitzeriana"): "Genévrier de Pfitzer",
    ("Liquidambar", "formosana"): "Copalme de Formose",
    ("Magnolia", "sieboldii"): "Magnolia de Siebold",
    ("Magnolia", "x loebneri"): "Magnolia de Loebner",
    ("Nyssa", "sinensis"): "Tupélo de Chine",
    ("Photinia", "x fraseri"): "Photinia de Fraser",
    ("Prunus", "incisa"): "Cerisier du Fuji",
    ("Prunus", "persica var.nucipersica"): "Nectarinier",
    ("Pyrus", "pyrifolia"): "Nashi",
    ("Quercus", "robur (Fastigiata Group)"): "Chêne pédonculé fastigié",
    ("Ulmus", "x hollandica"): "Orme de Hollande",
    # Type d'arbre faux ou coquille dans le libellé du CSV.
    ("Abelia", "triflora"): "Abélia (A. triflora)",
    ("Fraxinus", "xanthoxyloides"): "Frêne (F. xanthoxyloides)",
    ("Parrotia", "subaequalis"): "Parrotie (P. subaequalis)",
    ("Prunus", "x blireana"): "Prunier à fleurs (P. blireana)",  # cerasifera × mume
    ("Prunus", "x hillieri"): "Cerisier à fleurs (P. hillieri)",  # incisa × sargentii
    ("Rhododendron", "arboreum"): "Rhododendron (R. arboreum)",
    ("Zelkova", "sinica"): "Zelkova (Z. sinica)",
    # Même espèce saisie sous deux noms latins : la forme abrégée est portée par
    # la moins fréquente, pour laisser le nom nu à l'autre.
    # Fleurs ou fruits, espèce non précisée par la Ville.
    ("Malus", "Fleur n. sp."): "Pommier à fleurs",
    ("Malus", "Fruit n. sp."): "Pommier à fruits",
    ("Prunus", "Fleur n. sp."): "Prunier ou cerisier à fleurs",
    ("Prunus", "Fruit n. sp."): "Prunier ou cerisier à fruits",
    ("Pyrus", "Fleur n. sp."): "Poirier à fleurs",
    ("Pyrus", "Fruit n. sp."): "Poirier à fruits",
}


# Nom français au singulier des genres botaniques courants. Sert (a) au libellé
# nv des zombies `(G, sp.)` (ex. `Quercus sp.` → "Chêne", sans suffixe parenthésé
# « (espèce indéterminée) » qui alourdissait l'UI) et (b) au rapport HTML pour
# pointer les genres encore non mappés. Absent → fallback genre latin nu.
GENRE_FR: dict[str, str] = {
    "Abelia": "Abélia",
    "Abies": "Sapin",
    "Acacia": "Acacia",
    "Acer": "Érable",
    "Aesculus": "Marronnier",
    "Ailanthus": "Ailante",
    "Albizia": "Albizia",
    "Alangium": "Alangium",
    "Alnus": "Aulne",
    "Aralia": "Aralie",
    "Araucaria": "Araucaria",
    "Amelanchier": "Amélanchier",
    "Arbutus": "Arbousier",
    "Aria": "Alisier",
    "Aronia": "Aronie",
    "Asimina": "Asiminier",
    "Betula": "Bouleau",
    "Brahea": "Palmier bleu",
    "Buddleja": "Arbre aux papillons",
    "Broussonetia": "Mûrier à papier",
    "Buxus": "Buis",
    "Callistemon": "Rince-bouteille",
    "Calocedrus": "Cèdre à encens",
    "Carpinus": "Charme",
    "Carya": "Caryer",
    "Castanea": "Châtaignier",
    "Catalpa": "Catalpa",
    "Cedrus": "Cèdre",
    "Celtis": "Micocoulier",
    "Cephalotaxus": "Céphalotaxe",
    "Ceratonia": "Caroubier",
    "Cercidiphyllum": "Arbre au caramel",
    "Cercis": "Gainier",
    "Chaenomeles": "Cognassier du Japon",
    "Chamaecyparis": "Faux-cyprès",
    "Chamaerops": "Palmier nain",
    "Chionanthus": "Arbre à neige",
    "Cinnamomum": "Cannelier",
    "Cladrastis": "Virgilier",
    "Clerodendrum": "Clérodendron",
    "Cordyline": "Cordyline",
    "Cornus": "Cornouiller",
    "Corylus": "Noisetier",
    "Cotinus": "Arbre à perruque",
    "Cotoneaster": "Cotonéaster",
    "Crataegus": "Aubépine",
    "Cryptomeria": "Cryptoméria",
    "Cunninghamia": "Sapin de Chine",
    "Cupressus": "Cyprès",
    "Cydonia": "Cognassier",
    "Davidia": "Arbre aux mouchoirs",
    "Diospyros": "Plaqueminier",
    "Ehretia": "Ehretia",
    "Elaeagnus": "Chalef",
    "Eriolobus": "Eriolobus",
    "Euonymus": "Fusain",
    "Eriobotrya": "Néflier du Japon",
    "Eucalyptus": "Eucalyptus",
    "Eucommia": "Arbre à gomme",
    "Exochorda": "Buisson de perles",
    "Fagus": "Hêtre",
    "Ficus": "Figuier",
    "Firmiana": "Parasol chinois",
    "Fontanesia": "Fontanesia",
    "Frangula": "Bourdaine",
    "Fraxinus": "Frêne",
    "Genista": "Genêt",
    "Ginkgo": "Ginkgo",
    "Gleditsia": "Févier",
    "Gymnocladus": "Chicot",
    "Halesia": "Halésier",
    "Hamamelis": "Hamamélis",
    "Hesperocyparis": "Cyprès américain",
    "Hibiscus": "Hibiscus",
    "Hippophae": "Argousier",
    "Hovenia": "Raisinier de Chine",
    "Ilex": "Houx",
    "Jubaea": "Cocotier du Chili",
    "Juglans": "Noyer",
    "Juniperus": "Genévrier",
    "Koelreuteria": "Savonnier",
    "Laburnum": "Cytise",
    "Lagerstroemia": "Lilas des Indes",
    "Larix": "Mélèze",
    "Laurus": "Laurier",
    "Ligustrum": "Troène",
    "Liquidambar": "Copalme",
    "Liriodendron": "Tulipier",
    "Lonicera": "Chèvrefeuille",
    "Luma": "Myrte du Chili",
    "Maclura": "Oranger des Osages",
    "Magnolia": "Magnolia",
    "Malus": "Pommier",
    "Melia": "Mélia",
    "Mespilus": "Néflier",
    "Metasequoia": "Métaséquoia",
    "Morus": "Mûrier",
    "Nothofagus": "Faux-hêtre",
    "Nyssa": "Tupélo",
    "Olea": "Olivier",
    "Osmanthus": "Osmanthe",
    "Ostrya": "Charme-houblon",
    "Paliurus": "Épine du Christ",
    "Parrotia": "Parrotie",
    "Paulownia": "Paulownia",
    "Phellodendron": "Phellodendron",
    "Philadelphus": "Seringat",
    "Phillyrea": "Filaire",
    "Phoenix": "Palmier-dattier",
    "Photinia": "Photinia",
    "Picea": "Épicéa",
    "Pinus": "Pin",
    "Pistacia": "Pistachier",
    "Pittosporum": "Pittosporum",
    "Platanus": "Platane",
    "Platycladus": "Thuya d'Orient",
    "Poncirus": "Citronnier épineux",
    "Populus": "Peuplier",
    "Prunus": "Prunier",
    "Pseudocydonia": "Cognassier de Chine",
    "Pseudotsuga": "Douglas",
    "Ptelea": "Orme de Samarie",
    "Pterocarya": "Ptérocaryer",
    "Punica": "Grenadier",
    "Pyrus": "Poirier",
    "Quercus": "Chêne",
    "Rhamnus": "Nerprun",
    "Rhododendron": "Rhododendron",
    "Rhus": "Sumac",
    "Robinia": "Robinier",
    "Salix": "Saule",
    "Sambucus": "Sureau",
    "Sapindus": "Savonnier des Indes",
    "Sassafras": "Sassafras",
    "Schinus": "Faux-poivrier",
    "Sequoia": "Séquoia",
    "Sequoiadendron": "Séquoia géant",
    "Sophora": "Sophora",
    "Sorbus": "Sorbier",
    "Staphylea": "Staphylier",
    "Styphnolobium": "Sophora du Japon",
    "Styrax": "Aliboufier",
    "Syringa": "Lilas",
    "Tamarix": "Tamaris",
    "Taxodium": "Cyprès chauve",
    "Taxus": "If",
    "Tetradium": "Évodia",
    "Thuja": "Thuya",
    "Thujopsis": "Hiba",
    "Tilia": "Tilleul",
    "Toona": "Acajou de Chine",
    "Torreya": "Torreya",
    "Toxicodendron": "Sumac vénéneux",
    "Trachycarpus": "Palmier de Chine",
    "Tsuga": "Pruche",
    "Ulmus": "Orme",
    "Umbellularia": "Laurier de Californie",
    "Viburnum": "Viorne",
    "Vitex": "Gattilier",
    "Washingtonia": "Palmier de Washington",
    "Wisteria": "Glycine",
    "Wollemia": "Pin de Wollemi",
    "x Cupressocyparis": "Cyprès de Leyland",
    "Zanthoxylum": "Clavalier",
    "Zelkova": "Zelkova",
    "Ziziphus": "Jujubier",
}


def genre_fr(genre: str) -> str | None:
    """Nom français singulier du genre, None si non mappé dans `GENRE_FR`.

    Les genres non mappés retombent sur le binôme latin nu en sortie de cascade
    nv ; le rapport HTML les expose comme candidats à compléter.
    """
    return GENRE_FR.get(genre.strip()) if genre else None


def first_p1843(vernacular_names: list[str]) -> str | None:
    """Sélectionne la 1re forme alphabétique parmi les P1843 d'une espèce.

    Wikidata stocke souvent plusieurs noms vernaculaires (ex. Quercus robur :
    « Chêne pédonculé », « Chêne rouvre »). On prend la 1re alphabétique pour
    avoir un choix déterministe, reproductible entre runs.
    """
    if not vernacular_names:
        return None
    cleaned = [n.strip() for n in vernacular_names if n and n.strip()]
    if not cleaned:
        return None
    return sorted(cleaned)[0]


def _strip_hybrid(espece: str) -> str:
    """Retire le marqueur d'hybride (`x hispanica`, `×hispanica`), et lui seul :
    `xanthoxyloides` garde son x."""
    return re.sub(r"^(?:×\s*|[xX]\s+)", "", espece.strip()) or espece


def _fold(s: str) -> str:
    """Clé de comparaison : sans casse, accents, traits d'union ni ligatures."""
    s = s.replace("œ", "oe").replace("Œ", "oe").replace("’", "'")
    s = unicodedata.normalize("NFKD", s)
    s = "".join(c for c in s if not unicodedata.combining(c))
    return re.sub(r"[\s\-]+", " ", s.casefold()).strip()


# Genres qui portent plusieurs noms français (prunier, cerisier, pêcher,
# amandier…) : le libellé du CSV y est plus juste que l'entrée `GENRE_FR`.
MULTI_NAME_GENRES = frozenset({"Prunus"})


def construct_base_name(genre: str, nc: str | None) -> str | None:
    """Nom français qui précède « (I. épithète) » dans un nv construit.

    Le `libellefrancais` du CSV perd des accents (« Erable ») et se trompe
    parfois de genre (Sapindus « Chêne », Zelkova « Orme de Sibérie ») :
    - il contient des guillemets de cultivar (« l''Arizona'' ») → ignoré ;
    - même nom que `GENRE_FR` aux accents près → graphie de `GENRE_FR` ;
    - il le précise (« Pommier à fleurs ») → gardé ;
    - il désigne autre chose → `GENRE_FR`, sauf genre à plusieurs noms ou
      `GENRE_FR` réduit au latin (« Ehretia », où « Cabrillet » en dit plus).
    """
    if nc and ("''" in nc or '"' in nc):
        nc = None
    nc = (nc or "").strip() or None
    gf = genre_fr(genre)
    if nc is None or gf is None:
        return nc or gf
    if _fold(nc) == _fold(gf):
        return gf
    same_head = _fold(nc.split()[0]) == _fold(gf.split()[0])
    if same_head or genre in MULTI_NAME_GENRES or _fold(gf) == _fold(genre):
        return nc
    return gf


def construct_vernacular(
    genre: str,
    espece: str,
    nc: str | None,
    is_unknown: bool,
) -> str:
    """Fallback ultime quand Wikidata + Wikipedia n'ont rien.

    - Unknown (sp./n.sp.) → `GENRE_FR[genre]` ("Chêne") ou genre latin nu
      ("Pistacia"). Pas de suffixe « (espèce indéterminée) » : libellé court,
      l'UI signale déjà via le tag `u: true` que c'est un bucket d'individus
      non identifiés.
    - Unknown sur zombie `(Non spécifié, *)` → "Espèce indéterminée".
    - Identifiées avec nc → « {nc} ({I}. {epithète}) » (« Chêne (Q. robur) »).
    - Identifiées sans nc → binôme latin nu (« Pistacia palaestina »).
    """
    espece_clean = _strip_hybrid(espece)
    if is_unknown:
        g = genre.strip()
        if not g or g == "Non spécifié":
            return "Espèce indéterminée"
        return genre_fr(g) or g
    if nc:
        initial = (genre[:1] or "?").upper()
        return f"{nc.strip()} ({initial}. {espece_clean})"
    return f"{genre.strip()} {espece_clean}".strip()


def disambiguate_vernaculars(
    entries: list[dict], empty_sks: frozenset[int] = frozenset(),
) -> int:
    """Suffixe les `nv` collidents pour garantir l'unicité finale. Mute
    `entries` en place. Retourne le nb d'entrées modifiées.

    `empty_sks` : entrées à 0 arbre, gardées seulement pour les captures déjà
    faites. Face à une espèce présente à Paris, c'est toujours l'entrée vide qui
    prend le suffixe `(Genre espece)` ; l'espèce présente n'est suffixée que si
    elle a un homonyme parmi les autres espèces présentes.

    Politique de désambiguation (« zombie » = entrée `u: true`) :
    - **1 identifié + N zombies de genres distincts** : l'identifié garde son
      nv pur, chaque zombie est suffixé `(Genre)` (latin du genre, pas `sp.`).
      Optimal pour la lecture : « Prunier » garde la limelight, « Prunier
      (Prunus) » désigne le bucket sp..
    - **Plusieurs zombies du même genre** (ex. `Malus sp.` + `Malus n. sp.`
      historique pré-normalisation) : suffixe binôme complet `(Genre espece)`
      pour assurer l'unicité au sein du même genre. L'identifié, s'il y en a
      un, perd son nv pur dans ce cas.
    - **Cas général** : zombies par `(Genre)`, identifiés par `(Genre espece)`.

    Les paires `(genre, espece)` étant uniques par construction du species
    index, ce suffixage garantit l'unicité finale.
    """
    by_nv: dict[str, list[dict]] = defaultdict(list)
    for e in entries:
        by_nv[e["nv"]].append(e)
    changed = 0
    for nv, group in by_nv.items():
        if len(group) <= 1:
            continue
        present = [e for e in group if e["i"] not in empty_sks]
        if present:
            for e in group:
                if e["i"] in empty_sks:
                    e["nv"] = f"{nv} ({e['g']} {e['e']})"
                    changed += 1
            group = present
            if len(group) == 1:
                continue
        non_zombies = [e for e in group if not e.get("u")]
        zombies = [e for e in group if e.get("u")]
        zombie_genres = [z["g"] for z in zombies]
        zombies_dup_genre = len(zombie_genres) != len(set(zombie_genres))

        if len(non_zombies) == 1 and not zombies_dup_genre:
            for e in zombies:
                e["nv"] = f"{nv} ({e['g']})"
                changed += 1
            continue

        for e in group:
            if e.get("u"):
                if zombies_dup_genre:
                    e["nv"] = f"{nv} ({e['g']} {e['e']})"
                else:
                    e["nv"] = f"{nv} ({e['g']})"
            else:
                e["nv"] = f"{nv} ({e['g']} {e['e']})"
            changed += 1
    return changed


def download(url: str, dest: Path) -> None:
    if dest.exists() and dest.stat().st_size > 1_000_000:
        print(f"[skip] {dest.name} déjà présent ({dest.stat().st_size // 1_000_000} Mo)")
        return
    print(f"[get ] {url}")
    dest.parent.mkdir(parents=True, exist_ok=True)
    # Renommé à la fin : un téléchargement coupé passerait sinon pour complet
    # au lancement suivant.
    partiel = dest.with_name(f"{dest.stem}.partiel{dest.suffix}")  # gitignoré aussi
    with urllib.request.urlopen(url) as resp, partiel.open("wb") as out:
        attendu = to_int_or_none(resp.headers.get("Content-Length") or "")
        bytes_total = 0
        while True:
            chunk = resp.read(1 << 16)
            if not chunk:
                break
            out.write(chunk)
            bytes_total += len(chunk)
    if attendu is not None and bytes_total != attendu:
        raise OSError(f"{dest.name} incomplet : {bytes_total} octets sur {attendu}")
    partiel.replace(dest)
    print(f"[ok  ] {bytes_total // 1_000_000} Mo écrits dans {dest.name}")


def plausible(value: int | None, maximum: int) -> int | None:
    """`None` au-delà de `maximum` : faute de saisie OpenData."""
    return value if value is None or value <= maximum else None


def to_int_or_none(v: str) -> int | None:
    v = (v or "").strip()
    if not v:
        return None
    try:
        n = int(float(v))
    except ValueError:
        return None
    return n if n > 0 else None


def to_str_or_none(v: str) -> str | None:
    v = (v or "").strip()
    return v or None


def parse_geo(v: str) -> tuple[float, float] | None:
    # Format OpenData : "48.8513, 2.3530"
    if not v or "," not in v:
        return None
    try:
        lat_s, lon_s = v.split(",", 1)
        return float(lat_s.strip()), float(lon_s.strip())
    except ValueError:
        return None


def _geojson_coords(lon: float, lat: float) -> list[float]:
    """Coordonnées d'un pin : 6 décimales (~10 cm), soit ~4 Mo de moins à
    embarquer et à parser. La base Room garde, elle, les valeurs complètes."""
    return [round(lon, 6), round(lat, 6)]


def build_address(complement: str, adresse: str, arrondissement: str) -> str | None:
    parts: list[str] = []
    comp = to_str_or_none(complement)
    voie = to_str_or_none(adresse)
    arr = to_str_or_none(arrondissement)

    head = " ".join(filter(None, [comp, voie]))
    if head:
        parts.append(head)
    if arr:
        parts.append(arr)
    return ", ".join(parts) if parts else None


def normalize_arr(raw: str) -> str | None:
    """Normalise la valeur brute du CSV `arrondissement` en un libellé court.

    « PARIS 5E ARRDT » -> « 5e ». Les bois et exclaves restent capitalisés.
    Vide -> None (l'entrée n'est pas comptée pour les stats arr).
    """
    raw = (raw or "").strip()
    if not raw:
        return None
    m = ARR_PARIS_PATTERN.match(raw)
    if m:
        return f"{int(m.group(1))}{m.group(2).lower()}"
    upper = raw.upper()
    if upper == "BOIS DE BOULOGNE":
        return "Bois de Boulogne"
    if upper == "BOIS DE VINCENNES":
        return "Bois de Vincennes"
    if upper == "HAUTS-DE-SEINE":
        return "Hauts-de-Seine"
    if upper == "VAL-DE-MARNE":
        return "Val-de-Marne"
    if upper == "SEINE-SAINT-DENIS":
        return "Seine-Saint-Denis"
    return raw.title()


# Slugs ArrKey reconnus (20 arrondissements + 2 bois), dans l'ordre canonique
# `ArrKey.sortKey()` côté Kotlin. Sert de dénominateur aux badges « Familier
# d'arrondissement » (`arr-species.json`).
ARR_KEY_SLUGS: list[str] = [str(n) for n in range(1, 21)] + ["vincennes", "boulogne"]

# Mirror EXACT de `PARIS_RAW` / `PARIS_NORMALIZED` dans data/ArrKey.kt (Kotlin) :
# case-sensitive, accepte « PARIS 1ER ARRDT » comme « PARIS 12E ARRDT ». À ne
# PAS confondre avec `ARR_PARIS_PATTERN` (IGNORECASE, libellés d'affichage).
_ARRKEY_PARIS_RAW_RE = re.compile(r"^PARIS (\d{1,2})(?:ER|E) ARRDT$")
_ARRKEY_PARIS_NORM_RE = re.compile(r"^(\d{1,2})(?:er|e)$")


def arr_key_slug(adresse: str | None) -> str | None:
    """Reproduit `parseArrKey(adresse)` côté Kotlin (data/ArrKey.kt).

    Prend l'adresse telle que stockée dans `ArbreEntity.adresse` (sortie de
    `build_address`), isole le segment post-dernière-virgule (« ", " »), et
    renvoie le slug ArrKey (« 1 ».. « 20 » / « vincennes » / « boulogne ») ou
    `None` pour les exclaves (Seine-Saint-Denis, Hauts-de-Seine…) et les
    adresses sans suffixe d'arrondissement reconnaissable.
    """
    if not adresse or not adresse.strip():
        return None
    idx = adresse.rfind(", ")
    tail = (adresse[idx + 2:] if idx != -1 else adresse).strip()
    m = _ARRKEY_PARIS_RAW_RE.match(tail) or _ARRKEY_PARIS_NORM_RE.match(tail)
    if m:
        n = int(m.group(1))
        if 1 <= n <= 20:
            return str(n)
    up = tail.upper()
    if up == "BOIS DE VINCENNES":
        return "vincennes"
    if up == "BOIS DE BOULOGNE":
        return "boulogne"
    return None


def write_arr_species(
    arr_species: dict[str, set[int]],
    arr_remarquable_ids: dict[str, set[int]],
    arr_lon_sum: dict[str, float],
    arr_lat_sum: dict[str, float],
    arr_count: dict[str, int],
    all_arbre_ids: set[int],
) -> None:
    """Écrit `arr-species.json` : `{slug ArrKey -> {remarquable_ids, centroid}}`.

    Dénominateurs :
    - `remarquable_ids` : ids (`idbase`) des arbres **remarquables** physiques
      de l'arrondissement (CSV `les-arbres` col `remarquable` = OUI). Sert
      au critère badge « Familier du Xe » et à la barre « Arrondissements
      complétés ». Comparaison directe d'ids d'arbres avec les ids des
      captures `remarquable=true` faites dans cet arr (cf. `BadgeEvaluator`).
      Peut être vide pour les arr sans remarquable (côté Kotlin, ces arr
      sont exclus du dénominateur « Complétés » mais conservés dans la liste
      `keys` pour « Visités »).
    - `centroid` : moyenne arithmétique [lon, lat] des arbres de l'arr.
      Utilisé pour le fly-to depuis la Recherche universelle (sprint S3).

    Le set local `arr_species` n'est utilisé que pour valider la complétude
    des 22 slugs ; il n'est plus émis (« Arrondissements visités » se base
    sur la simple présence d'un slug dans le JSON).

    22 clés (20 arr. + 2 bois), exclaves exclues.
    """
    missing = [s for s in ARR_KEY_SLUGS if not arr_species.get(s)]
    if missing:
        raise SystemExit(f"[err] arr-species : slugs vides ou absents : {missing}")
    rogue = set(arr_species) - set(ARR_KEY_SLUGS)
    if rogue:
        raise SystemExit(f"[err] arr-species : slugs inattendus : {sorted(rogue)}")
    for s, ids in arr_remarquable_ids.items():
        bad = [i for i in ids if i not in all_arbre_ids]
        if bad:
            raise SystemExit(
                f"[err] arr-species[{s}].remarquable_ids : id hors CSV : {bad[:5]}…"
            )

    payload: dict[str, dict] = {}
    for s in ARR_KEY_SLUGS:
        count = arr_count.get(s, 0)
        if count > 0:
            centroid = [
                round(arr_lon_sum[s] / count, 6),
                round(arr_lat_sum[s] / count, 6),
            ]
        else:
            centroid = None
        payload[s] = {
            "remarquable_ids": sorted(arr_remarquable_ids.get(s, set())),
            "centroid": centroid,
        }
    with OUT_ARR_SPECIES.open("w", encoding="utf-8") as f:
        json.dump(payload, f, ensure_ascii=False, separators=(",", ":"))
    kb = OUT_ARR_SPECIES.stat().st_size // 1024
    rem_with = sum(1 for s in ARR_KEY_SLUGS if payload[s]["remarquable_ids"])
    rem_total = sum(len(payload[s]["remarquable_ids"]) for s in ARR_KEY_SLUGS)
    rem_missing = [s for s in ARR_KEY_SLUGS if not payload[s]["remarquable_ids"]]
    sizes = ", ".join(
        f"{s}:{len(payload[s]['remarquable_ids'])}r"
        for s in ("2", "16", "19", "vincennes")
    )
    print(
        f"       → {OUT_ARR_SPECIES.name} ({len(payload)} clés, {kb} Ko ; "
        f"{rem_with}/{len(ARR_KEY_SLUGS)} avec remarquables, "
        f"{rem_total} arbres remarquables au total ; {sizes})"
    )
    if rem_missing:
        print(f"       ⚠ arr sans remarquable : {rem_missing} → exclus du dénominateur « Complétés »")


class WikiTransient(Exception):
    """Erreur transient (429, 5xx, timeout). On ne cache pas ces résultats."""


def _candidates_for(genre: str, espece: str) -> list[str]:
    """Variantes de nom binomial à passer à Wikidata P225.

    OpenData mélange « × hispanica » et « x hispanica » pour les hybrides ;
    Wikidata stocke généralement « Genre × espece » avec le multiplication
    sign. On envoie les deux variantes dans le VALUES SPARQL — coût marginal,
    bien moins que rater une espèce.
    """
    espece = (espece or "").strip()
    out = [f"{genre} {espece}"]
    espece_no_x = espece.lstrip("×").lstrip("xX").strip()
    if espece_no_x and espece_no_x != espece:
        out.append(f"{genre} × {espece_no_x}")
        out.append(f"{genre} {espece_no_x}")
    return out


def _sparql_query(values: list[str]) -> str:
    """Bâtit la requête SPARQL pour un batch de noms binomial.

    On résout par P225 (taxon name) et on récupère :
    - le titre Wikipedia FR s'il existe, sinon EN en fallback ;
    - les noms vernaculaires FR via P1843 (peut être multiple par taxon →
      plusieurs lignes retournées, agrégées côté Python).
    """
    # Le tag `@en` n'est pas requis par P225 (les taxon names sont mono-string)
    # — on passe des littéraux non typés. Échapper backslash et guillemet pour
    # rester valide même si un nom contient des caractères pénibles.
    encoded = " ".join(
        '"' + v.replace('\\', '\\\\').replace('"', '\\"') + '"'
        for v in values
    )
    return f"""
SELECT ?taxon ?taxonName ?sitelinks ?frTitle ?enTitle ?vernacularName WHERE {{
  VALUES ?taxonName {{ {encoded} }}
  ?taxon wdt:P225 ?taxonName ;
         wikibase:sitelinks ?sitelinks .
  OPTIONAL {{
    ?frArticle schema:about ?taxon ;
               schema:isPartOf <https://fr.wikipedia.org/> ;
               schema:name ?frTitle .
  }}
  OPTIONAL {{
    ?enArticle schema:about ?taxon ;
               schema:isPartOf <https://en.wikipedia.org/> ;
               schema:name ?enTitle .
  }}
  OPTIONAL {{
    ?taxon wdt:P1843 ?vernacularName .
    FILTER(LANG(?vernacularName) = "fr")
  }}
}}
"""


def _sparql_post(query: str) -> dict:
    data = urllib.parse.urlencode({"query": query, "format": "json"}).encode("utf-8")
    req = urllib.request.Request(
        WIKIDATA_SPARQL_URL,
        data=data,
        headers={
            "User-Agent": WIKI_USER_AGENT,
            "Accept": "application/sparql-results+json",
            "Content-Type": "application/x-www-form-urlencoded",
        },
    )
    with urllib.request.urlopen(req, timeout=WIKIDATA_TIMEOUT_S) as resp:
        return json.loads(resp.read())


def _choisir_taxons(
    bindings: list[dict], variant_to_origin: dict[str, tuple[str, str]],
) -> dict[tuple[str, str], dict]:
    """Une entité par espèce parmi les lignes SPARQL, quel que soit leur ordre (PURE).

    Plusieurs entités peuvent porter le même nom latin (homonyme, doublon, saisie
    fautive : `Vitex agnus-castus` a été lu un jour comme le poivre de Timut).
    On garde celle qui a un article français, puis le plus de liens vers les
    Wikipédias, puis le plus petit QID (la plus ancienne).
    """
    candidats: dict[tuple[str, str], dict[str, dict]] = defaultdict(dict)
    for binding in bindings:
        valeur = {k: v.get("value") for k, v in binding.items()}
        origin = variant_to_origin.get(valeur.get("taxonName") or "")
        qid = (valeur.get("taxon") or "").rsplit("/", 1)[-1]
        if origin is None or not re.fullmatch(r"Q\d+", qid):
            continue
        taxon = candidats[origin].setdefault(qid, {
            "qid": qid,
            "frTitle": valeur.get("frTitle"),
            "enTitle": valeur.get("enTitle"),
            "vernacularNames": set(),
            "liens": int(valeur.get("sitelinks") or 0),
        })
        if valeur.get("vernacularName"):
            taxon["vernacularNames"].add(valeur["vernacularName"])

    choisis: dict[tuple[str, str], dict] = {}
    for origin, par_qid in candidats.items():
        rangs = sorted(par_qid.values(), key=lambda t: (
            not t["frTitle"], -t["liens"], int(t["qid"][1:])))
        if len(rangs) > 1:
            print(f"[wd ] {' '.join(origin)} : {rangs[0]['qid']} retenu parmi "
                  f"{', '.join(t['qid'] for t in rangs)}")
        choisi = rangs[0]
        del choisi["liens"]
        choisi["vernacularNames"] = sorted(choisi["vernacularNames"])
        choisis[origin] = choisi
    return choisis


def resolve_via_wikidata(
    pairs: list[tuple[int, str, str]],
) -> dict[tuple[str, str], dict]:
    """Résout (genre, espece) -> {qid, frTitle?, enTitle?, vernacularNames}
    via SPARQL batched.

    `pairs` : liste `(sk, genre, espece)`. La résolution est par binomial seul
    (sk n'est utilisé que pour les logs). Si une variante du candidat liste
    matche dans Wikidata (ex: `Platanus × hispanica` matchera là où
    `Platanus x hispanica` rate), le choix entre entités se fait dans
    `_choisir_taxons`, une fois toutes les réponses reçues.

    Retour : dict indexé par `(genre, espece)` original. Espèces non résolues
    absentes du dict ; `None` si une requête a échoué (à ne pas cacher). `vernacularNames` toujours présent (liste, possiblement
    vide).
    """
    # Indexer chaque variante vers son (genre, espece) d'origine.
    variant_to_origin: dict[str, tuple[str, str]] = {}
    all_variants: list[str] = []
    for _, genre, espece in pairs:
        for variant in _candidates_for(genre, espece):
            if variant not in variant_to_origin:
                variant_to_origin[variant] = (genre, espece)
                all_variants.append(variant)

    print(f"[wd ] résolution Wikidata : {len(pairs)} espèces, {len(all_variants)} variantes")
    bindings: list[dict] = []
    echecs: set[tuple[str, str]] = set()
    for i in range(0, len(all_variants), WIKIDATA_BATCH_SIZE):
        batch = all_variants[i : i + WIKIDATA_BATCH_SIZE]
        try:
            payload = _sparql_post(_sparql_query(batch))
        except Exception as e:
            print(f"[wd ] batch {i}-{i + len(batch)} a échoué : {e}")
            echecs.update(variant_to_origin[v] for v in batch)
            continue
        bindings += payload.get("results", {}).get("bindings", [])
    resolved = _choisir_taxons(bindings, variant_to_origin)
    print(f"[wd ] {len(resolved)}/{len(pairs)} espèces résolues via Wikidata")
    return {**resolved, **dict.fromkeys(echecs)}


_APPEL_DE_NOTE_RE = re.compile(r"\s?\[(?:réf|citation)[^\]]*\]")
SUMMARY_OVERRIDES_PATH = ROOT / "tools" / "summary-overrides.json"


def sans_appels_de_note(texte: str) -> str:
    """Retire les « [réf. nécessaire] » que l'API laisse dans les résumés."""
    return _APPEL_DE_NOTE_RE.sub("", texte)


def espaces_propres(texte: str) -> str:
    """Espaces doublées, espace avant un point ou une virgule. Les insécables et
    les retours à la ligne restent."""
    return re.sub(r" +([.,](?!\d))", r"\1", re.sub(r" {2,}", " ", texte)).strip()


def lire_corrections_resumes(path: Path = SUMMARY_OVERRIDES_PATH) -> dict[str, dict]:
    """Corrections des résumés Wikipédia, par nom latin. Chacune porte un `motif` et
    `remplacer` : des paires `[avant, après]`, ou `null` pour retirer le résumé."""
    corrections = json.loads(path.read_text(encoding="utf-8"))
    return {latin: c for latin, c in corrections.items() if latin != "_meta"}


def corriger_resume(latin: str, texte: str, corrections: dict[str, dict]) -> str | None:
    """Résumé affiché : scories de l'API, puis corrections relues (PURE).

    Lève si un extrait « avant » n'est plus là une seule fois : l'article a changé,
    la correction est à relire.
    """
    texte = espaces_propres(sans_appels_de_note(texte))
    correction = corrections.get(latin)
    if correction is None:
        return texte
    if correction["remplacer"] is None:
        return None
    for avant, apres in correction["remplacer"]:
        if texte.count(avant) != 1:
            raise ValueError(
                f"{SUMMARY_OVERRIDES_PATH.name}, {latin} : « {avant} » présent "
                f"{texte.count(avant)} fois dans le résumé")
        texte = texte.replace(avant, apres)
    return espaces_propres(texte)


def _wiki_fetch_summary_by_title(fr_title: str) -> dict | None:
    """Fetch summary REST sur un titre Wikipedia déjà canonique (issu de SPARQL).

    Quasi 100% de hit puisque le titre vient de Wikipedia lui-même. Reste un
    risque 429 sur restbase ; backoff exponentiel comme avant.
    """
    encoded = urllib.parse.quote(fr_title.replace(" ", "_"), safe="")
    url = f"https://fr.wikipedia.org/api/rest_v1/page/summary/{encoded}"
    req = urllib.request.Request(url, headers={"User-Agent": WIKI_USER_AGENT})
    last_err: Exception | None = None
    for attempt in range(WIKI_REST_RETRIES_429):
        try:
            with urllib.request.urlopen(req, timeout=WIKI_REST_TIMEOUT_S) as resp:
                return json.loads(resp.read())
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return None
            last_err = e
            if e.code == 429 or 500 <= e.code < 600:
                wait = 2 ** (attempt + 2)
                print(f"[wp ] {e.code} sur '{fr_title}', backoff {wait}s")
                time.sleep(wait)
                continue
            raise
        except (OSError, http.client.HTTPException) as e:  # URLError et TimeoutError compris
            last_err = e
            wait = 2 ** (attempt + 2)
            print(f"[wp ] timeout sur '{fr_title}', backoff {wait}s")
            time.sleep(wait)
            continue
    raise WikiTransient(f"épuisé sur '{fr_title}': {last_err}")


def fetch_species_info(
    sk: int,
    genre: str,
    espece: str,
    wikidata: dict[tuple[str, str], dict],
) -> dict | None:
    """Pipeline final pour une espèce :
    1. Lit le cache disque (hit, miss, ou absent).
    2. Sinon utilise la résolution Wikidata pré-calculée pour obtenir le titre
       FR + les noms vernaculaires P1843.
    3. Si titre FR connu → fetch summary REST → cache hit avec `vernacularNames`.
    4. Si pas de titre FR mais QID → cache `{qid, vernacularNames}` (lien
       Wikipedia FR absent côté UI, mais qid + P1843 toujours utiles cascade nv).
    5. Si rien → cache `{miss: true}`.

    Contrat cache : un hit avec qid porte toujours `vernacularNames: list[str]`
    (possiblement vide). Les caches pré-Sprint-2 sans cette clé doivent être
    backfillés via `backfill_vernacular_by_qid()`.
    """
    cache_path = WIKIDATA_CACHE_DIR / f"{sk}.json"
    if cache_path.exists():
        with cache_path.open("r", encoding="utf-8") as f:
            cached = json.load(f)
        if cached.get("miss"):
            return None
        return cached

    resolution = wikidata.get((genre, espece))
    if resolution is None and (genre, espece) in wikidata:
        return None  # échec réseau : à retenter au prochain build
    if resolution is None:
        cache_path.parent.mkdir(parents=True, exist_ok=True)
        with cache_path.open("w", encoding="utf-8") as f:
            json.dump({"miss": True}, f)
        return None

    qid = resolution.get("qid")
    fr_title = resolution.get("frTitle")
    vernacular_names = list(resolution.get("vernacularNames") or [])
    if not fr_title:
        # QID connu, mais pas de page Wikipedia FR : on cache sans summary.
        result: dict = {"qid": qid} if qid else {"miss": True}
        if qid:
            result["vernacularNames"] = vernacular_names
        cache_path.parent.mkdir(parents=True, exist_ok=True)
        with cache_path.open("w", encoding="utf-8") as f:
            json.dump(result, f, ensure_ascii=False)
        return result if qid else None

    time.sleep(WIKI_REST_THROTTLE_S)
    try:
        data = _wiki_fetch_summary_by_title(fr_title)
    except WikiTransient as e:
        print(f"[wp ] transient sur '{fr_title}', pas caché : {e}")
        return None
    if data is None:
        # 404 sur un titre que SPARQL nous a dit exister : très rare.
        result = {"qid": qid} if qid else {"miss": True}
        if qid:
            result["vernacularNames"] = vernacular_names
    else:
        summary = (data.get("extract") or "").strip()
        if not summary or data.get("type") == "disambiguation":
            result = {"qid": qid} if qid else {"miss": True}
            if qid:
                result["vernacularNames"] = vernacular_names
        else:
            result = {
                "wp": data.get("titles", {}).get("canonical")
                      or data.get("title")
                      or fr_title.replace(" ", "_"),
                "qid": qid,
                "summary": summary,
                "vernacularNames": vernacular_names,
            }
    cache_path.parent.mkdir(parents=True, exist_ok=True)
    with cache_path.open("w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False)
    return result if "summary" in result or "qid" in result else None


def _is_binomial_like(title: str, genre: str, espece: str) -> bool:
    """True si `title` est un nom latin (à exclure des candidats nv).

    1. Le binôme `(genre, espece)` courant, avec ou sans marqueur d'hybride.
    2. Un mot seul qui est le genre courant, un genre connu (`GENRE_FR`) ou un
       nom de famille. Les autres mots seuls sont des titres français valides
       (« Houx », « Cognassier », « Prunellier »).
    3. Un « Mot mot » dont le 1er mot est un genre connu, ou dont le 2e est
       l'épithète courante : synonyme (« Scandosorbus intermedia ») ou coquille
       (« Gingko biloba »). Les noms français de deux mots sans accent passent
       (« Bouleau blanc »).
    """
    t = re.sub(r"\s*×\s*", " ", title).strip()
    if not t:
        return True
    espece_nu = _strip_hybrid(espece)
    if _fold(t) in (_fold(f"{genre} {espece}"), _fold(f"{genre} {espece_nu}")):
        return True
    if " " not in t:
        return t == genre or t in GENRE_FR or bool(FAMILY_NAME_RE.search(t))
    if BINOMIAL_RE.match(t[0] + t[1:].lower()):
        head, epithete = t.split()[0], t.split()[-1]
        if head == genre or head in GENRE_FR:
            return True
        # « Pin mugo » est français, « Gingko biloba » ne l'est pas.
        head_fr = _fold(genre_fr(genre) or "").split(" ")[0]
        return epithete.casefold() == espece_nu.casefold() and _fold(head) != head_fr
    return False


def _best_spelling(variants: list[str]) -> str:
    """Meilleure graphie parmi des variantes identiques aux accents et à la
    casse près (« Chene rouvre », « Chêne Rouvre », « Chêne rouvre »).

    Le plus d'accents d'abord, puis le moins de majuscules mal placées, puis les
    traits d'union (« faux-acacia »). Un mot ne prend la majuscule qu'après
    « de », « du », « d'», « de l' » (toponyme ou patronyme : « Noisetier de
    Byzance »).
    """
    def score(s: str) -> tuple:
        accents = sum(1 for c in unicodedata.normalize("NFD", s) if unicodedata.combining(c))
        errors = 0
        words = re.split(r"[\s\-]+", s.replace("’", "'"))
        for prev, word in zip(words, words[1:]):
            head, _, tail = word.rpartition("'")
            after_de = prev.casefold() in ("de", "du") or head.casefold() in ("d", "l")
            is_link = word.casefold() in ("de", "du", "des", "la", "le", "les", "à", "a", "au", "aux")
            wants_upper = after_de and not is_link
            errors += tail[:1].isupper() != wants_upper
        return (-accents, errors, -s.count("-"), "’" in s, s)

    return min(variants, key=score)


def pick_vernacular_from_redirects(
    redirects: list[str], genre: str, espece: str,
    summary: str | None = None, nc: str | None = None,
) -> str | None:
    """Sélectionne le meilleur nom français parmi les redirections Wikipédia.

    Une redirection n'est pas une preuve : on y trouve des coquilles, des noms
    étrangers, des produits (« Bois de Hô »), voire une autre espèce (« Deutzie
    scabre » pour Nyssa sylvatica). Un candidat n'est donc retenu que si :
    1. l'article le cite dans son introduction (`summary`) : le premier cité
       gagne, c'est l'usage principal ; à position égale, le plus complet ;
    2. à défaut, s'il commence comme le nom français du genre ou comme le
       libellé du CSV (« Pommier de Sibérie »). Le plus court gagne, puis
       l'ordre alphabétique.
    """
    by_key: dict[str, list[str]] = defaultdict(list)
    for r in redirects:
        t = (r or "").strip()
        # Parenthèse ou virgule : homonymie, produit, titre composite. Deux-points :
        # espace de noms (Catégorie:, Discussion:).
        if len(t) <= 2 or re.search(r"[(),:]", t):
            continue
        if _is_binomial_like(t, genre, espece):
            continue
        by_key[_fold(t)].append(t)

    text = _fold(summary or "")
    cited: list[tuple[int, int, str]] = []
    for key in by_key:
        m = re.search(rf"(?<!\w){re.escape(key)}(?!\w)", text)
        if m:
            cited.append((m.start(), -len(key), key))
    if cited:
        return _best_spelling(by_key[min(cited)[2]])

    heads = {_fold(n).split(" ")[0] for n in (genre_fr(genre), nc) if n}
    known = [k for k in by_key if k.split(" ")[0] in heads]
    if not known:
        return None
    return _best_spelling(by_key[min(known, key=lambda k: (len(k), k))])


def _fetch_wikipedia_redirects(wp_title: str) -> list[str] | None:
    """Liste les titres qui redirigent VERS `wp_title` sur Wikipédia FR.

    Retourne `[]` si la page n'a pas de redirections entrantes (ou est missing),
    `None` en cas d'échec transient (429/5xx/timeout) — le caller ne doit pas
    cacher ce résultat dans ce cas.
    """
    params = urllib.parse.urlencode({
        "action": "query",
        "prop": "redirects",
        "titles": wp_title,
        "rdlimit": "max",
        "rdnamespace": "0",
        "format": "json",
        "formatversion": "2",
    })
    url = f"{WIKIPEDIA_API_URL}?{params}"
    req = urllib.request.Request(url, headers={"User-Agent": WIKI_USER_AGENT})
    last_err: Exception | None = None
    for attempt in range(WIKI_ALIASES_RETRIES_429):
        try:
            with urllib.request.urlopen(req, timeout=WIKI_ALIASES_TIMEOUT_S) as resp:
                data = json.loads(resp.read())
            pages = data.get("query", {}).get("pages") or []
            if not pages:
                return []
            page = pages[0]
            if page.get("missing"):
                return []
            redirects = page.get("redirects") or []
            return [r.get("title", "").strip() for r in redirects if r.get("title")]
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return []
            last_err = e
            if e.code == 429 or 500 <= e.code < 600:
                wait = 2 ** (attempt + 2)
                print(f"[red] {e.code} sur '{wp_title}', backoff {wait}s")
                time.sleep(wait)
                continue
            print(f"[red] http {e.code} sur '{wp_title}': abandon")
            return None
        except (urllib.error.URLError, TimeoutError) as e:
            last_err = e
            wait = 2 ** (attempt + 2)
            print(f"[red] timeout sur '{wp_title}', backoff {wait}s")
            time.sleep(wait)
            continue
    print(f"[red] épuisé sur '{wp_title}': {last_err}")
    return None


def extract_nv_from_summary(
    summary: str | None, genre: str, espece: str,
) -> str | None:
    """Tire le nom français de l'incipit Wikipédia FR (déjà cached).

    Pattern attendu : `[Article ]NomFr[, autre nom][ (Binomial)] est…`.
    Capitalise la 1re lettre, normalise les espaces multiples. Rejette si :
    - pas de match,
    - le candidat matche `_is_binomial_like` (l'article s'ouvre directement
      sur le binôme — cas typique des espèces sans nom commun établi),
    - longueur > 50 caractères (probable faux positif sur une description).
    """
    if not summary:
        return None
    m = SUMMARY_NV_RE.match(summary.strip())
    if not m:
        return None
    candidate = m.group(1).strip()
    candidate = re.sub(r"\s+", " ", candidate)
    if not candidate or len(candidate) > 50:
        return None
    candidate = candidate[0].upper() + candidate[1:]
    if _is_binomial_like(candidate, genre, espece):
        return None
    return candidate


def fetch_redirect_vernacular(
    sk: int, genre: str, espece: str, wp_title: str,
    summary: str | None = None, nc: str | None = None,
) -> tuple[str | None, list[str]]:
    """Pipeline cache → API → sélection nv pour les redirections Wikipédia.

    Retour `(nv, redirects)` : `nv` peut être `None` si aucun candidat valide
    n'a été trouvé ; `redirects` est la liste brute (cachée) — utile au rapport
    HTML pour expliquer pourquoi aucun nv n'a été retenu. Cache disque persistant
    en `tools/.wikipedia-aliases-cache/{sk}.json` : seules les redirections
    brutes en sont relues, le choix du nom est refait à chaque build.
    """
    cache_path = WIKI_ALIASES_CACHE_DIR / f"{sk}.json"
    if cache_path.exists():
        try:
            with cache_path.open("r", encoding="utf-8") as f:
                cached = json.load(f)
            redirects = list(cached.get("redirects") or [])
            nv = pick_vernacular_from_redirects(redirects, genre, espece, summary, nc)
            return nv, redirects
        except (json.JSONDecodeError, OSError):
            pass

    time.sleep(WIKI_ALIASES_THROTTLE_S)
    redirects = _fetch_wikipedia_redirects(wp_title)
    if redirects is None:
        # Échec transient : on ne cache pas, prochain run réessaiera.
        return None, []

    nv = pick_vernacular_from_redirects(redirects, genre, espece, summary, nc)
    cache_path.parent.mkdir(parents=True, exist_ok=True)
    with cache_path.open("w", encoding="utf-8") as f:
        json.dump(
            {"wp": wp_title, "redirects": redirects},
            f, ensure_ascii=False,
        )
    return nv, redirects


def compute_vernacular_and_pokedex(
    species_index: dict[tuple[str, str], int],
    nom_commun_by_sk: dict[int, dict[str, int]],
    count_by_sk: dict[int, int],
) -> tuple[list[dict], dict[str, int], list[tuple[str, str, int]]]:
    """Lit les caches Wikidata pour chaque espèce, applique la cascade nv,
    désambigue les collisions, assigne les `n` Pokédex. Écrit le fichier
    `species-index.json` final + le sidecar de trace.

    Cascade (par priorité décroissante) :
    1. `VERNACULAR_OVERRIDES[(g, e)]` (override manuel curaté).
    2. Wikidata P1843 @fr (1re alphabétique).
    3. Wikipedia frTitle (article title cached comme `wp` underscores), filtré
       pour exclure les frTitle == binôme latin nu (cas où Wikipédia titre
       l'article scientifiquement faute de nom commun unique).
    4. **Wikipedia redirects API** : pour les espèces à `wp` rejeté ci-dessus,
       on interroge `prop=redirects` et on garde le nom que l'introduction de
       l'article cite en premier (cf. `pick_vernacular_from_redirects`). Cache
       disque `tools/.wikipedia-aliases-cache/`.
    5. **Summary extraction** : parse l'incipit du `summary` Wikipédia FR
       déjà cached pour extraire le nom commun en clair (pattern type :
       « Le marronnier commun, marronnier d'Inde… »). Aucun appel réseau
       supplémentaire — ça mord directement dans la cache existante.
    6. Construit (`construct_vernacular`) : pour les identifiées, désormais
       sub-tracé : `nc_unique` (nv = nc nu si nc unique parmi sks),
       `nc_disamb` (« {nc} ({I}. {epithète}) », cf. `construct_base_name`),
       `binom` (binôme latin nu).
       Pour les `u`, `genre_fr(genre)` ou genre latin nu.

    `n` Pokédex assigné aux espèces avec `count_by_sk[sk] > 0` et non `u`,
    par `sk` croissant — stable d'un build à l'autre tant que `sk` est stable.

    Trace par sk persistée dans `tools/_trace/vernacular-source.json`,
    consommée par `tools/build_report.py`. Retour : `(entries, counters,
    candidats construits sur espèce > 1000 captures)`. La vérification
    d'unicité des nv est portée par `verify_species_invariants` (invariant 4).
    """
    def best_nom_commun(sk: int) -> str | None:
        counts = nom_commun_by_sk.get(sk)
        if not counts:
            return None
        return max(counts.items(), key=lambda kv: kv[1])[0]

    # 1. Backfill incrémental des caches pré-Sprint-2 sans `vernacularNames`.
    qids_to_backfill: list[str] = []
    cache_state: dict[int, dict] = {}
    for (genre, espece), sk in species_index.items():
        cache_path = WIKIDATA_CACHE_DIR / f"{sk}.json"
        if not cache_path.exists():
            cache_state[sk] = {}
            continue
        try:
            with cache_path.open("r", encoding="utf-8") as f:
                cached = json.load(f)
        except (json.JSONDecodeError, OSError):
            cache_state[sk] = {}
            continue
        cache_state[sk] = cached
        if cached.get("miss"):
            continue
        if "vernacularNames" not in cached and cached.get("qid"):
            qids_to_backfill.append(cached["qid"])

    if qids_to_backfill:
        # Dédup conservant l'ordre.
        seen: set[str] = set()
        uniq = [q for q in qids_to_backfill if not (q in seen or seen.add(q))]
        backfilled = backfill_vernacular_by_qid(uniq)
        # Réinjecter dans cache_state + persister sur disque.
        for sk, cached in cache_state.items():
            qid = cached.get("qid")
            if not qid or "vernacularNames" in cached:
                continue
            cached["vernacularNames"] = backfilled.get(qid, [])
            cache_path = WIKIDATA_CACHE_DIR / f"{sk}.json"
            with cache_path.open("w", encoding="utf-8") as f:
                json.dump(cached, f, ensure_ascii=False)

    # 2a. Pré-pass : index `nc -> liste de sks` pour décider si le nc est
    # discriminant à la sub-source `construct_nc_unique`. Limité aux sks dont
    # nc est non-vide.
    nc_to_sks: dict[str, list[int]] = defaultdict(list)
    for sk in species_index.values():
        nc_pre = best_nom_commun(sk)
        if nc_pre:
            nc_to_sks[nc_pre.strip()].append(sk)

    # 2b. Cascade nv pour chaque espèce.
    counters = {
        "nv_via_overrides": 0,
        "nv_via_p1843": 0,
        "nv_via_frtitle": 0,
        "nv_via_redirect": 0,
        "nv_via_summary_extract": 0,
        "nv_via_genre_fr": 0,
        "nv_via_construit_nc_unique": 0,
        "nv_via_construit_nc_disamb": 0,
        "nv_via_construit_binom": 0,
        "nv_disambiguations": 0,
        "pokedex_count": 0,
    }
    entries: list[dict] = []
    construit_high_count: list[tuple[str, str, int]] = []
    # `trace_by_sk[sk] = {source, frtitle_rejected?, redirects_count?,
    # redirect_used?, summary_match?}` — sérialisé dans le sidecar trace.
    trace_by_sk: dict[int, dict] = {}

    for (genre, espece), sk in species_index.items():
        nc = best_nom_commun(sk)
        is_unk = is_unknown_species(genre, espece)
        cached = cache_state.get(sk, {})
        nv: str | None = None
        source: str = "construct_binom"
        trace: dict = {}

        override = VERNACULAR_OVERRIDES.get((genre, espece))
        if override:
            nv = override
            source = "override"
            counters["nv_via_overrides"] += 1
        else:
            p1843 = first_p1843(cached.get("vernacularNames") or [])
            if p1843:
                nv = p1843
                source = "p1843"
                counters["nv_via_p1843"] += 1
            else:
                wp = cached.get("wp")
                frtitle: str | None = None
                if wp:
                    # Le `wp` est `Underscored_Title` ; on délimite proprement.
                    frtitle = wp.replace("_", " ").strip() or None

                # Skip frTitle si == binôme nu, on tentera redirects + summary.
                if frtitle and not _is_binomial_like(frtitle, genre, espece):
                    nv = frtitle
                    source = "frtitle"
                    counters["nv_via_frtitle"] += 1
                else:
                    if frtitle:
                        trace["frtitle_rejected"] = frtitle
                    # Étape 4 — redirects Wikipédia FR.
                    if wp:
                        red_nv, red_list = fetch_redirect_vernacular(
                            sk, genre, espece, wp,
                            summary=cached.get("summary"), nc=nc,
                        )
                        trace["redirects_count"] = len(red_list)
                        if red_nv:
                            nv = red_nv
                            source = "redirect"
                            trace["redirect_used"] = red_nv
                            counters["nv_via_redirect"] += 1
                    # Étape 5 — summary_extraction sur l'incipit cached.
                    if not nv:
                        sum_nv = extract_nv_from_summary(
                            cached.get("summary"), genre, espece,
                        )
                        if sum_nv:
                            nv = sum_nv
                            source = "summary_extract"
                            trace["summary_match"] = sum_nv
                            counters["nv_via_summary_extract"] += 1
                    if not nv:
                        # Branche construct : 4 sub-sources distinctes pour la
                        # trace et les compteurs (action corrective différente
                        # selon le cas — override pour binom, GENRE_FR pour
                        # zombie sans mapping, etc.).
                        # Une entrée vide sans libellé reste au binôme : ce sont
                        # surtout des coquilles, parfois de genre (Robinia ornus).
                        base = nc
                        if not is_unk and (nc or count_by_sk.get(sk, 0) > 0):
                            base = construct_base_name(genre, nc)
                        nv = construct_vernacular(genre, espece, base, is_unk)
                        if is_unk:
                            if genre_fr(genre):
                                source = "genre_fr"
                                counters["nv_via_genre_fr"] += 1
                            else:
                                source = "construct_binom"
                                counters["nv_via_construit_binom"] += 1
                        else:
                            if (nc and base and "''" not in nc
                                    and len(nc_to_sks.get(nc.strip(), [])) == 1):
                                # nc unique parmi tous les sks → on l'utilise
                                # nu, sans la parenthèse `(I. epithète)`.
                                nv = nc.strip()
                                source = "construct_nc_unique"
                                counters["nv_via_construit_nc_unique"] += 1
                            elif base:
                                source = "construct_nc_disamb"
                                counters["nv_via_construit_nc_disamb"] += 1
                            else:
                                source = "construct_binom"
                                counters["nv_via_construit_binom"] += 1
                            sk_count = count_by_sk.get(sk, 0)
                            if sk_count > 1000:
                                construit_high_count.append((genre, espece, sk_count))

        entry: dict = {"i": sk, "g": genre, "e": espece}
        if nc:
            entry["nc"] = nc
        if is_unk:
            entry["u"] = True
        retenue = species_index.get(espece_retenue(genre, espece))
        if retenue is not None and retenue != sk:
            entry["to"] = retenue
        entry["nv"] = _capitalize_nv(nv.replace("’", "'"))
        entries.append(entry)
        trace["source"] = source
        trace_by_sk[sk] = trace

    # 3. Désambiguation des collisions sur nv. La vérification d'unicité finale
    # est portée par `verify_species_invariants` (cf. invariant #4).
    nv_pre_disamb = {e["i"]: e["nv"] for e in entries}
    counters["nv_disambiguations"] = disambiguate_vernaculars(
        entries,
        frozenset(e["i"] for e in entries if count_by_sk.get(e["i"], 0) <= 0),
    )
    for e in entries:
        if e["nv"] != nv_pre_disamb.get(e["i"]):
            trace_by_sk.setdefault(e["i"], {})["disambiguated"] = True

    # 4. Numérotation Pokédex par **count décroissant** (espèces identifiées
    # avec count > 0). Tie-breaker `i` croissant pour la stabilité
    # inter-builds : à count égal, l'ordre du CSV OpenData départage. Sans
    # ce tri, un #N sans corrélation avec la fréquence (Marronnier #001 /
    # 20 030 alors que Platane #008 / 38 149) casserait l'affordance « N petit
    # = espèce iconique ». Le `i` (speciesIndex) reste figé par ailleurs, donc
    # les captures existantes ne bougent pas. `n` est purement un libellé
    # d'affichage, recalculé à chaque build : changer son ordre n'est pas une
    # migration.
    entries.sort(key=lambda e: (-count_by_sk.get(e["i"], 0), e["i"]))
    next_pokedex = 1
    for e in entries:
        if e.get("u"):
            continue
        if count_by_sk.get(e["i"], 0) <= 0:
            continue
        e["n"] = next_pokedex
        next_pokedex += 1
    counters["pokedex_count"] = next_pokedex - 1

    # 5. Écriture finale species-index.json.
    with OUT_SPECIES_INDEX.open("w", encoding="utf-8") as f:
        json.dump(entries, f, ensure_ascii=False, separators=(",", ":"))

    # 6. Sidecar trace (gitignored). Contrat consommé par `tools/build_report.py`.
    OUT_VERNACULAR_TRACE.parent.mkdir(parents=True, exist_ok=True)
    trace_payload = [
        {"sk": sk, **trace_by_sk.get(sk, {"source": "construct"})}
        for sk in sorted(trace_by_sk.keys())
    ]
    with OUT_VERNACULAR_TRACE.open("w", encoding="utf-8") as f:
        json.dump(trace_payload, f, ensure_ascii=False, separators=(",", ":"))

    construit_high_count.sort(key=lambda gec: -gec[2])
    return entries, counters, construit_high_count


def _sparql_query_p1843_by_qid(qids: list[str]) -> str:
    """SPARQL query par QID pour récupérer P1843 @fr seulement.

    Utilisée par le backfill des caches pré-Sprint-2 qui ont déjà résolu le
    qid + summary mais ne portent pas le champ `vernacularNames`. Beaucoup
    plus léger que la query principale (un seul triple à matcher).
    """
    encoded = " ".join(f"wd:{q}" for q in qids)
    return f"""
SELECT ?taxon ?vernacularName WHERE {{
  VALUES ?taxon {{ {encoded} }}
  ?taxon wdt:P1843 ?vernacularName .
  FILTER(LANG(?vernacularName) = "fr")
}}
"""


def backfill_vernacular_by_qid(qids: list[str]) -> dict[str, list[str]]:
    """Récupère P1843 @fr pour une liste de qids déjà connus, en batchs.

    Préserve l'ordre alphabétique d'arrivée — l'agrégation se fait via
    set-comme-list pour éviter les doublons. QIDs sans P1843 absents du dict.
    """
    if not qids:
        return {}
    by_qid: dict[str, list[str]] = {q: [] for q in qids}
    print(f"[bfl] backfill P1843 pour {len(qids)} qids")
    for i in range(0, len(qids), WIKIDATA_BATCH_SIZE):
        batch = qids[i : i + WIKIDATA_BATCH_SIZE]
        try:
            payload = _sparql_post(_sparql_query_p1843_by_qid(batch))
        except Exception as e:
            print(f"[bfl] batch {i}-{i + len(batch)} a échoué : {e}")
            continue
        for binding in payload.get("results", {}).get("bindings", []):
            qid_uri = binding.get("taxon", {}).get("value", "")
            qid = qid_uri.rsplit("/", 1)[-1] if qid_uri else None
            vern = binding.get("vernacularName", {}).get("value")
            if not qid or not vern:
                continue
            existing = by_qid.get(qid)
            if existing is None:
                continue
            if vern not in existing:
                existing.append(vern)
    hits = sum(1 for v in by_qid.values() if v)
    print(f"[bfl] {hits}/{len(qids)} qids ont au moins un P1843 @fr")
    # Filtrer les qids sans aucun nom (rien à backfill côté cache).
    return {q: v for q, v in by_qid.items() if v}


# Seuils d'un arrondissement « sur-représenté » : assez d'arbres pour que le
# ratio ait un sens, et un ratio qui s'affiche au moins « ×1,1 » (l'app montre
# une décimale) — en dessous, l'arrondissement est dans la moyenne ou sous elle.
OVER_REPRESENTED_MIN_COUNT = 5
OVER_REPRESENTED_MIN_RATIO = 1.1


def _over_represented_arrs(
    arr_counts: dict[str, int],
    arr_total: dict[str, int],
    count: int,
    total_arbres: int,
) -> list[dict]:
    """Top 3 des arrondissements où une espèce (ou un genre) pèse nettement plus
    que dans l'ensemble du dataset, ratio décroissant. Vide si aucun (PURE)."""
    if count <= 0 or total_arbres <= 0:
        return []
    over: list[tuple[str, float, int]] = []
    for arr, c in arr_counts.items():
        if c < OVER_REPRESENTED_MIN_COUNT or arr_total.get(arr, 0) <= 0:
            continue
        ratio = (c * total_arbres) / (count * arr_total[arr])
        if ratio >= OVER_REPRESENTED_MIN_RATIO:
            over.append((arr, ratio, c))
    over.sort(key=lambda x: -x[1])
    return [
        {"arr": a, "ratio": round(r, 2), "count": c}
        for a, r, c in over[:3]
    ]


def _build_species_entry(
    sk: int,
    genre: str,
    espece: str,
    count: int,
    heights: list[int],
    circs: list[int],
    arr_counts: dict[str, int],
    arr_total: dict[str, int],
    total_arbres: int,
    wiki: dict | None,
    pdf_url: str | None,
    ess: dict | None = None,
    corrections: dict[str, dict] | None = None,
) -> dict:
    """Calcule stats locales + assemble les champs Wikipedia déjà fetchés."""
    stats: dict = {
        "count": count,
        "proportion": round(count / total_arbres, 4) if total_arbres else 0.0,
    }
    if heights:
        stats["medianHm"] = int(round(statistics.median(heights)))
    if circs:
        stats["medianCircCm"] = int(round(statistics.median(circs)))

    top_abs = sorted(arr_counts.items(), key=lambda kv: -kv[1])[:3]
    stats["topArrAbs"] = [{"arr": a, "count": c} for a, c in top_abs]

    stats["topArrOver"] = _over_represented_arrs(
        arr_counts, arr_total, count, total_arbres)

    entry: dict = {"i": sk, "stats": stats}
    if wiki:
        if wiki.get("wp"):
            entry["wp"] = wiki["wp"]
        if wiki.get("qid"):
            entry["qid"] = wiki["qid"]
        if wiki.get("summary"):
            resume = corriger_resume(f"{genre} {espece}", wiki["summary"], corrections or {})
            if resume:
                entry["summary"] = resume
    if pdf_url:
        entry["pdf"] = pdf_url
    if ess:
        entry["ess"] = ess
    return entry


def resoudre_wikidata(species_index: dict[tuple[str, str], int]) -> dict[tuple[str, str], dict | None]:
    """Remplit `.wikidata-cache/{sk}.json` pour les espèces nouvelles. À appeler avant
    la cascade photo, qui y lit le QID. Rend la résolution, `None` pour un échec réseau."""
    WIKIDATA_CACHE_DIR.mkdir(parents=True, exist_ok=True)
    nouvelles = [
        (sk, genre, espece) for (genre, espece), sk in species_index.items()
        if not (WIKIDATA_CACHE_DIR / f"{sk}.json").exists()]
    if not nouvelles:
        print("[wd ] tout est en cache, skip Wikidata SPARQL")
        return {}
    if hors_ligne():
        return {(genre, espece): None for _, genre, espece in nouvelles}
    resolution = resolve_via_wikidata(nouvelles)
    for sk, genre, espece in nouvelles:
        fetch_species_info(sk, genre, espece, resolution)
    return resolution


def write_species_info(
    species_index: dict[tuple[str, str], int],
    count_by_sk: dict[int, int],
    heights_by_sk: dict[int, list[int]],
    circs_by_sk: dict[int, list[int]],
    arr_by_sk: dict[int, dict[str, int]],
    arr_total: dict[str, int],
    total_arbres: int,
    essences: dict[tuple[str, str], dict],
    wikidata_resolution: dict[tuple[str, str], dict | None],
) -> None:
    print(
        f"[wp ] Wikipedia (Wikidata SPARQL + REST summary) pour {len(species_index)} espèces "
        f"(cache: {WIKIDATA_CACHE_DIR.relative_to(ROOT)})"
    )

    # Pour chaque espèce, fetch summary (cache disque géré dans la fonction).
    corrections = lire_corrections_resumes()
    inconnus = corrections.keys() - {f"{g} {e}" for g, e in species_index}
    if inconnus:
        raise ValueError(f"{SUMMARY_OVERRIDES_PATH.name} : espèces inconnues {sorted(inconnus)}")
    entries: list[dict] = []
    wiki_hit = 0
    pdf_hit = 0
    ess_hit = 0
    for (genre, espece), sk in species_index.items():
        wiki = fetch_species_info(sk, genre, espece, wikidata_resolution)
        essence = essences.get((genre, espece)) or {}
        entry = _build_species_entry(
            sk=sk,
            genre=genre,
            espece=espece,
            count=count_by_sk.get(sk, 0),
            heights=heights_by_sk.get(sk, []),
            circs=circs_by_sk.get(sk, []),
            arr_counts=arr_by_sk.get(sk, {}),
            arr_total=arr_total,
            total_arbres=total_arbres,
            wiki=wiki,
            pdf_url=essence.get("pdf"),
            ess=essence.get("ess"),
            corrections=corrections,
        )
        if "summary" in entry:
            wiki_hit += 1
        if "pdf" in entry:
            pdf_hit += 1
        if "ess" in entry:
            ess_hit += 1
        entries.append(entry)
        if len(entries) % 100 == 0:
            print(f"[wp ] {len(entries)}/{len(species_index)} traités, {wiki_hit} avec summary")

    entries.sort(key=lambda e: e["i"])
    with OUT_SPECIES_INFO.open("w", encoding="utf-8") as f:
        json.dump(entries, f, ensure_ascii=False, separators=(",", ":"))

    info_kb = OUT_SPECIES_INFO.stat().st_size // 1024
    print(f"[wp ] {wiki_hit}/{len(species_index)} espèces avec summary Wikipedia")
    print(f"[ess ] {pdf_hit}/{len(species_index)} espèces avec fiche PDF Ville de Paris")
    print(f"[ess ] {ess_hit}/{len(species_index)} espèces avec attributs structurés (bloc ess)")
    print(f"       → {OUT_SPECIES_INFO.name} ({info_kb} Ko)")


def _genre_slug(genre: str) -> str:
    """Slug filesystem-safe et stable entre runs pour le cache disque genre.

    Ex : `Quercus` → `quercus`, `x Cupressocyparis` → `x-cupressocyparis`.
    """
    s = unicodedata.normalize("NFKD", genre).encode("ascii", "ignore").decode("ascii")
    return re.sub(r"[^a-z0-9]+", "-", s.lower()).strip("-") or "_"


# Format du cache genre : une entrée sans ce numéro date de la cascade « nom
# français d'abord » et n'est plus relue.
WIKIPEDIA_GENRE_CACHE_VERSION = 2

# Titres essayés avant tout autre, quand ni le nom latin ni le nom français
# n'aboutissent. Pour un genre à espèce unique sans article propre, l'article de
# l'espèce convient à condition de le dire (cf. `_summary_describes_genus`).
GENRE_WIKI_TITLES: dict[str, str] = {
    "Cryptomeria": "Cryptomeria japonica",
    "Eucommia": "Eucommia ulmoides",
    "Phoenix": "Phoenix (palmier)",
}

# Genres réduits à une seule espèce actuelle, dont l'article ne le précise pas :
# décrire l'espèce, c'est décrire le genre.
MONOTYPIC_GENERA = frozenset({
    "Chamaerops", "Davidia", "Metasequoia", "Platycladus", "Pseudocydonia",
    "Pteroceltis", "Wollemia",
})

_PLANT_WORD_RE = re.compile(
    r"plante|arbre|arbuste|arbrisseau|conifère|palmier|végéta|botanique|aubépine"
    r"|\w{3}ac(?:eae|ées)\b",
    re.IGNORECASE,
)
_HATNOTE_RE = re.compile(r"^Pour (?:le|la|les|l')[^.]*\bvoir\b[^.]*\.\s*")


def _genre_title_candidates(genre: str, fr_name: str | None) -> list[str]:
    """Titres Wikipédia à essayer : nom latin d'abord, nom français ensuite.

    Le nom français seul mène souvent à autre chose que le genre : « Gainier »
    (la gainerie), « Fusain » (à dessin), « Marronnier » (une seule espèce).
    """
    nu = _strip_hybrid(genre)
    out = [GENRE_WIKI_TITLES.get(genre)]
    if nu != genre:
        out.append(f"×{nu}")
    out += [nu, f"{nu} (genre)", f"{nu} (plante)"]
    if fr_name:
        out += [fr_name, f"{fr_name} (plante)"]
    return list(dict.fromkeys(t for t in out if t))


def _summary_describes_genus(
    genre: str, title: str, canonical: str, summary: str,
) -> bool:
    """Le texte parle-t-il bien du genre botanique `genre` ?

    Refuse ce qui n'est pas une plante, les textes d'homonymie, et l'article
    d'une espèce, sauf s'il dit qu'elle est la seule du genre (ou si le genre est
    dans `MONOTYPIC_GENERA`). Un titre qui n'est pas le nom latin doit en plus
    citer ce nom. Mieux vaut pas de texte qu'un texte faux.
    """
    nu = _strip_hybrid(genre)
    first = re.split(r"(?<=\w\w)\.\s", summary, maxsplit=1)[0]
    if not _PLANT_WORD_RE.search(summary) or re.search(r"peu(?:t|vent) (?:désigner|se référer|correspondre)", first):
        return False
    is_species = (
        re.search(r"\b(?:est|sont) une (?:\w+ )?espèce\b", first) is not None
        or re.match(rf"{re.escape(nu)}[ _](?:×|x )?[a-z]", canonical) is not None
    )
    if is_species:
        return genre in MONOTYPIC_GENERA or re.search(
            rf"\b(?:seule?|unique)\b[^.]*\bgenre {re.escape(nu)}\b", summary,
        ) is not None
    return nu in title or nu in summary


def _fetch_wikipedia_genre_payload(
    genre_latin: str,
    genre_fr_name: str | None,
    cache_path: Path,
) -> dict:
    """Fetch summary REST pour un genre. Cache hits + misses sur disque.

    Essaie les titres de `_genre_title_candidates` dans l'ordre et garde le
    premier dont le texte parle du genre (`_summary_describes_genus`). Renvoie
    `{"miss": True}` (mis en cache) si aucun ne convient. En cas d'erreur
    transient (429/5xx/timeout épuisé) avant un résultat, on n'écrit pas de
    cache et le prochain run réessaiera.
    """
    if cache_path.exists():
        try:
            with cache_path.open("r", encoding="utf-8") as f:
                cached = json.load(f)
            if cached.get("v") == WIKIPEDIA_GENRE_CACHE_VERSION:
                return cached
        except (json.JSONDecodeError, OSError):
            pass

    result: dict = {"miss": True}
    transient = False
    for title in _genre_title_candidates(genre_latin, genre_fr_name):
        time.sleep(WIKI_GENRE_THROTTLE_S)
        try:
            data = _wiki_fetch_summary_by_title(title)
        except WikiTransient as e:
            print(f"[wpg] transient sur '{title}' : {e}")
            transient = True
            continue
        if data is None or data.get("type") == "disambiguation":
            continue
        summary = _HATNOTE_RE.sub("", (data.get("extract") or "").strip())
        canonical = (data.get("titles", {}).get("canonical")
                     or data.get("title")
                     or title.replace(" ", "_"))
        if not summary or not _summary_describes_genus(
                genre_latin, title, canonical, summary):
            continue
        result = {"wp": canonical, "summary": summary}
        break

    # Un transient peut avoir masqué un meilleur titre : ne rien figer.
    if transient:
        return {**result, "_transient": True}

    result["v"] = WIKIPEDIA_GENRE_CACHE_VERSION
    cache_path.parent.mkdir(parents=True, exist_ok=True)
    with cache_path.open("w", encoding="utf-8") as f:
        json.dump(result, f, ensure_ascii=False)
    return result


def compute_genre_info(
    entries: list[dict],
    count_by_sk: dict[int, int],
    arr_by_sk: dict[int, dict[str, int]],
    heights_by_sk: dict[int, list[int]],
    circs_by_sk: dict[int, list[int]],
    arr_total: dict[str, int],
    total_arbres: int,
) -> list[dict]:
    """Construit le payload `genre-info.json` : 1 entrée par genre, sauf
    « Non spécifié » qui reste exclu.

    Pour chaque genre :
    - `g` : nom latin, `fr` : `GENRE_FR[g]` ou absent (rapport HTML pointe).
    - `wp` / `summary` : article Wikipedia FR du genre (nom latin d'abord, puis
      `fr`), absent si aucun article ne parle bien du genre.
    - `stats` : count cumulé Paris, nb d'espèces identifiées, top 3 espèces
      du genre (`sk`, `nv`, `count`), top 3 arrondissements Paris (counts
      absolus + sur-représentation), médianes hauteur / circonférence,
      proportion du dataset Paris. Format aligné `_build_species_entry` :
      mêmes clés `medianHm`, `medianCircCm`, `topArrAbs`, `topArrOver`,
      `proportion`. Tous nullables côté Kotlin → rétrocompat asset legacy.

    Les entrées attendent un asset déjà résolu (cf. `compute_vernacular_and_pokedex`).
    """
    WIKIPEDIA_GENRE_CACHE_DIR.mkdir(parents=True, exist_ok=True)

    entries_by_genre: dict[str, list[dict]] = defaultdict(list)
    for e in entries:
        if e["g"] == "Non spécifié":
            continue
        entries_by_genre[e["g"]].append(e)

    arr_count_by_genre: dict[str, dict[str, int]] = defaultdict(lambda: defaultdict(int))
    heights_by_genre: dict[str, list[int]] = defaultdict(list)
    circs_by_genre: dict[str, list[int]] = defaultdict(list)
    for e in entries:
        if e["g"] == "Non spécifié":
            continue
        sk = e["i"]
        for arr, c in arr_by_sk.get(sk, {}).items():
            if is_paris_arr(arr):
                arr_count_by_genre[e["g"]][arr] += c
        heights_by_genre[e["g"]].extend(heights_by_sk.get(sk, []))
        circs_by_genre[e["g"]].extend(circs_by_sk.get(sk, []))

    print(
        f"[wpg] Wikipedia genre summaries pour {len(entries_by_genre)} genres "
        f"(cache: {WIKIPEDIA_GENRE_CACHE_DIR.relative_to(ROOT)})"
    )

    genre_info: list[dict] = []
    wp_hits = 0
    for genre in sorted(entries_by_genre.keys(), key=lambda g: g.lower()):
        genre_entries = entries_by_genre[genre]
        identified = [e for e in genre_entries if not e.get("u")]

        total_count = sum(count_by_sk.get(e["i"], 0) for e in genre_entries)
        identified_count = sum(
            1 for e in identified if count_by_sk.get(e["i"], 0) > 0
        )

        top_species = sorted(
            (e for e in identified if count_by_sk.get(e["i"], 0) > 0),
            key=lambda e: -count_by_sk.get(e["i"], 0),
        )[:3]
        top_species_payload = [
            {
                "sk": e["i"],
                "nv": e["nv"],
                "count": count_by_sk.get(e["i"], 0),
            }
            for e in top_species
        ]

        arr_counts = arr_count_by_genre.get(genre, {})
        top_arr_payload = [
            {"arr": arr, "count": c}
            for arr, c in sorted(arr_counts.items(), key=lambda kv: -kv[1])[:3]
        ]

        top_arr_over_payload = _over_represented_arrs(
            arr_counts, arr_total, total_count, total_arbres)

        gf = genre_fr(genre)
        slug = _genre_slug(genre)
        cache_path = WIKIPEDIA_GENRE_CACHE_DIR / f"{slug}.json"
        wp_payload = _fetch_wikipedia_genre_payload(genre, gf, cache_path)

        stats_payload: dict = {
            "count": total_count,
            "speciesIdentified": identified_count,
            "topSpecies": top_species_payload,
            "topArr": top_arr_payload,
            "proportion": round(total_count / total_arbres, 4) if total_arbres else 0.0,
        }
        # Médianes et top arr over n'apparaissent que si les données sources
        # existent — rétrocompat asset legacy via `optXxxOrNull` côté Kotlin
        # (champs nullables).
        heights = heights_by_genre.get(genre, [])
        circs = circs_by_genre.get(genre, [])
        if heights:
            stats_payload["medianHm"] = int(round(statistics.median(heights)))
        if circs:
            stats_payload["medianCircCm"] = int(round(statistics.median(circs)))
        if top_arr_over_payload:
            stats_payload["topArrOver"] = top_arr_over_payload

        entry: dict = {
            "g": genre,
            "stats": stats_payload,
        }
        if gf:
            entry["fr"] = gf
        if not wp_payload.get("miss"):
            if wp_payload.get("wp"):
                entry["wp"] = wp_payload["wp"]
            if wp_payload.get("summary"):
                entry["summary"] = sans_appels_de_note(wp_payload["summary"])
                wp_hits += 1

        genre_info.append(entry)

    print(f"[wpg] {wp_hits}/{len(genre_info)} genres avec summary Wikipedia FR")
    return genre_info


def write_genre_info(genre_info: list[dict]) -> None:
    with OUT_GENRE_INFO.open("w", encoding="utf-8") as f:
        json.dump(genre_info, f, ensure_ascii=False, separators=(",", ":"))
    kb = OUT_GENRE_INFO.stat().st_size // 1024
    print(f"       → {OUT_GENRE_INFO.name} ({len(genre_info)} genres, {kb} Ko)")


_HTML_TAG_RE = re.compile(r"<[^>]+>")
_WS_RE = re.compile(r"\s+")


def strip_html(s: str | None) -> str | None:
    """Strip HTML tags + decode entities + collapse whitespace.

    OpenData glisse parfois des `<p>`, `<br/>` ou `&nbsp;` dans `com_descriptif`
    — on normalise au build pour livrer du texte plat à Kotlin (pas de Html.fromHtml
    côté UI).
    """
    if not s:
        return None
    text = _HTML_TAG_RE.sub(" ", s)
    text = html.unescape(text)
    text = _WS_RE.sub(" ", text).strip()
    return text or None


def _fetch_remarquables_page(offset: int, limit: int) -> dict:
    # `order_by` obligatoire : sans tri stable, l'ordre peut bouger entre les
    # deux requêtes de pagination → un record vu deux fois, un autre sauté
    # (doublon + arbre perdu constatés au refresh 2026-07-16).
    params = urllib.parse.urlencode(
        {"limit": limit, "offset": offset, "order_by": "arbres_idbase"})
    url = f"{REMARQUABLES_URL}?{params}"
    req = urllib.request.Request(url, headers={"User-Agent": WIKI_USER_AGENT})
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read())


def _record_idbase(rec: dict) -> int | None:
    """Extrait `arbres_idbase` (parfois sérialisé en float `2002385.0`)."""
    raw = rec.get("arbres_idbase")
    if raw is None:
        return None
    try:
        return int(float(raw))
    except (ValueError, TypeError):
        return None


def hors_ligne() -> bool:
    """`CANOPANAME_OFFLINE=1` : ne lire que les caches (CSV et PDF déjà téléchargés)."""
    return os.environ.get("CANOPANAME_OFFLINE") == "1"


def _records_caches(cache_dir: Path) -> list[dict]:
    records = [json.loads(p.read_text(encoding="utf-8")) for p in sorted(cache_dir.glob("*.json"))]
    print(f"[hors] {len(records)} records lus dans {cache_dir.name}")
    return records


def fetch_remarquables() -> list[dict]:
    """Fetch tous les arbres remarquables via l'API V2 OpenData.

    Cache disque par `idbase` dans `tools/.remarquables-cache/{idbase}.json`
    (record OpenData brut). On refetch systématiquement la liste paginée
    (cheap, ~2 pages pour 185 records), mais on lit le payload depuis le
    cache si présent — idempotent et résistant aux re-runs.
    """
    if hors_ligne():
        return _records_caches(REMARQUABLES_CACHE_DIR)
    REMARQUABLES_CACHE_DIR.mkdir(parents=True, exist_ok=True)

    records: list[dict] = []
    seen_idbase: set[int] = set()
    offset = 0
    total: int | None = None
    print(f"[rmq ] fetch arbresremarquablesparis (cache: {REMARQUABLES_CACHE_DIR.relative_to(ROOT)})")

    while True:
        page = _fetch_remarquables_page(offset, REMARQUABLES_PAGE_SIZE)
        if total is None:
            total = int(page.get("total_count", 0))
            print(f"[rmq ] total_count={total}")
        page_records = page.get("results", [])
        if not page_records:
            break
        for rec in page_records:
            idbase = _record_idbase(rec)
            if idbase is None:
                continue
            # Garde-fou pagination : jamais deux records pour le même idbase.
            if idbase in seen_idbase:
                print(f"[rmq ] doublon pagination ignoré (idbase {idbase})")
                continue
            seen_idbase.add(idbase)
            cache_path = REMARQUABLES_CACHE_DIR / f"{idbase}.json"
            if cache_path.exists():
                with cache_path.open("r", encoding="utf-8") as f:
                    records.append(json.load(f))
            else:
                with cache_path.open("w", encoding="utf-8") as f:
                    json.dump(rec, f, ensure_ascii=False)
                records.append(rec)
        offset += len(page_records)
        if total is not None and offset >= total:
            break
    print(f"[rmq ] {len(records)} records récupérés")
    return records


def _annee_plantation(rec: dict) -> str | None:
    """Année de plantation propre.

    `com_annee_plantation` contient soit "1860", soit "Inconnue", soit None.
    `arbres_dateplantation` synthétise `1700-01-01T00:09:21+00:00` pour les
    inconnues — inutilisable. On préfère `com_annee_plantation` filtré.
    """
    raw = to_str_or_none(rec.get("com_annee_plantation", ""))
    if raw is None:
        return None
    if raw.lower().startswith("inconn"):
        return None
    return raw


def write_remarquables_info(
    records: list[dict], ids_in_csv: set[int], ids_remarquables: set[int],
) -> None:
    """Filtre + transforme + écrit `remarquables-info.json`.

    On ne garde que les idbase présents dans la DB Room (sinon fiche inatteignable).
    Champs vides/null omis pour compresser la sortie. Un remarquable sans aucun texte,
    ou absent de l'autre dataset de la Ville, garde une fiche `{"id": …}` : l'app lit
    « sans fiche » comme « disparu d'OpenData » (`ArbresDecouverts.kt`).
    """
    entries: list[dict] = []
    orphans = 0
    with_resume = 0
    with_desc = 0
    with_date = 0
    with_qualif = 0

    for rec in records:
        idbase = _record_idbase(rec)
        if idbase is None:
            continue
        if idbase not in ids_in_csv:
            orphans += 1
            continue

        resume = to_str_or_none(rec.get("com_resume", ""))
        desc = strip_html(rec.get("com_descriptif"))
        annee = _annee_plantation(rec)
        cultivar = to_str_or_none(rec.get("arbres_varieteoucultivar", ""))
        qualif = to_str_or_none(rec.get("com_qualification_rem", ""))

        entry: dict = {"id": idbase}
        if qualif:
            entry["qualif"] = qualif
            with_qualif += 1
        if resume:
            entry["resume"] = resume
            with_resume += 1
        if desc:
            entry["desc"] = desc
            with_desc += 1
        if annee:
            entry["plante"] = annee
            with_date += 1
        if cultivar:
            entry["cultivar"] = cultivar

        entries.append(entry)

    sans_fiche = ids_remarquables - {e["id"] for e in entries}
    entries += [{"id": i} for i in sans_fiche]
    entries.sort(key=lambda e: e["id"])
    with OUT_REMARQUABLES_INFO.open("w", encoding="utf-8") as f:
        json.dump(entries, f, ensure_ascii=False, separators=(",", ":"))

    info_kb = OUT_REMARQUABLES_INFO.stat().st_size // 1024
    print(f"[rmq ] {len(entries)} arbres remarquables enrichis")
    print(f"        - avec qualification: {with_qualif}")
    print(f"        - avec resume: {with_resume}")
    print(f"        - avec desc:   {with_desc}")
    print(f"        - avec annee plantation: {with_date}")
    if sans_fiche:
        print(f"        - {len(sans_fiche)} sans texte, fiche minimale")
    if orphans:
        print(f"        - {orphans} orphelins ignorés (idbase absent du CSV)")
    print(f"        → {OUT_REMARQUABLES_INFO.name} ({info_kb} Ko)")


def _fetch_essences_page(offset: int, limit: int) -> dict:
    # Pas de `select` : on fetche le record complet (~28 champs structurés).
    # Robuste aux renommages de colonnes amont ; le tri se fait au parse
    # (`_parse_essence_attributes`). Cf. cache versionné `.essences-cache-v2`.
    # `order_by` : sans tri stable, la pagination peut sauter une fiche.
    params = urllib.parse.urlencode({
        "limit": limit,
        "offset": offset,
        "order_by": "nom_latin",
    })
    url = f"{ESSENCES_URL}?{params}"
    req = urllib.request.Request(url, headers={"User-Agent": WIKI_USER_AGENT})
    with urllib.request.urlopen(req, timeout=30) as resp:
        return json.loads(resp.read())


def fetch_essences() -> list[dict]:
    """Fetch les ~200 fiches PDF du dataset `fiches-essences-du-guide-des-essences-de-paris`.

    Cache disque par `pdf_id` (id de fichier OpenData) dans
    `tools/.essences-cache-v2/{pdf_id}.json` — record OpenData complet (~28
    champs). La liste paginée est refetchée à chaque run (cheap, 2 pages), mais
    les records sont relus depuis le cache si présents. Records sans PDF associé
    skippés.
    """
    if hors_ligne():
        return _records_caches(ESSENCES_CACHE_DIR)
    ESSENCES_CACHE_DIR.mkdir(parents=True, exist_ok=True)
    records: list[dict] = []
    offset = 0
    total: int | None = None
    print(f"[ess ] fetch fiches-essences (cache: {ESSENCES_CACHE_DIR.relative_to(ROOT)})")

    while True:
        page = _fetch_essences_page(offset, ESSENCES_PAGE_SIZE)
        if total is None:
            total = int(page.get("total_count", 0))
            print(f"[ess ] total_count={total}")
        page_records = page.get("results", [])
        if not page_records:
            break
        for rec in page_records:
            pdf = rec.get("nom_fichier_pdf_associe") or {}
            pdf_id = pdf.get("id")
            if not pdf_id:
                continue
            cache_path = ESSENCES_CACHE_DIR / f"{pdf_id}.json"
            if cache_path.exists():
                with cache_path.open("r", encoding="utf-8") as f:
                    records.append(json.load(f))
            else:
                with cache_path.open("w", encoding="utf-8") as f:
                    json.dump(rec, f, ensure_ascii=False)
                records.append(rec)
        offset += len(page_records)
        if total is not None and offset >= total:
            break
    print(f"[ess ] {len(records)} fiches récupérées")
    return records


def _parse_essence_taxon(nom_latin: str) -> tuple[str, str] | None:
    """Extrait `(genre, espece)` d'un `nom_latin` du dataset essences.

    Format général : `Genre espece [...trailing cultivar/subsp...]`.
    Conventions à reproduire pour matcher `species-index.json` :
    - Hybrides « Genre x espece » → `e = "x espece"` (espace après le x),
      cohérent avec la sortie de `tools/build_dataset.py` sur le CSV
      les-arbres (cf. `Platanus`/`x hispanica`).
    - Hybrides intergénériques « X Genre espece » (ex: « X Chitalpa
      tashkentensis ») : skippés, le species-index ne les contient pas.
    - Cultivars (`'Globosum'`, `subsp. nigra`, etc.) : ignorés ; on retombe
      sur l'espèce mère, plusieurs records peuvent matcher la même paire et
      `_build_essences_index` choisit le PDF le plus générique.
    """
    parts = (nom_latin or "").strip().split()
    if not parts:
        return None
    if parts[0] in ("X", "×") and len(parts) >= 3:
        return None
    if len(parts) < 2:
        return None
    genre = parts[0]
    if len(parts) >= 3 and parts[1] in ("x", "×"):
        espece = f"x {parts[2]}"
    else:
        espece = parts[1]
    # Skipper « Ulmus 'Sapporo' » & co — cultivar sans nom d'espèce parent,
    # impossible à matcher contre species-index (qui exige `(genre, espece)`).
    if espece[:1] in ("'", '"', "‘", "’"):
        return None
    return (genre, espece)


# Labels lisibles (FR) pour les champs bool multi-modalités des fiches-essences.
# Conserver l'ordre : il fixe l'ordre d'affichage des pills côté app (S3).
_ESSENCE_EXPO_LABELS = {
    "soleil": "soleil",
    "mi_ombre": "mi-ombre",
    "ombre": "ombre",
    "indifferent": "indifférent",
}
_ESSENCE_EAU_LABELS = {
    "sature": "sol saturé",
    "humide": "sol humide",
    "intermediaire_frais": "sol frais",
    "mesophile": "sol mésophile",
    "sec_tres_sec": "sol sec",
}
_ESSENCE_SITE_LABELS = {
    "alignement": "alignement",
    "place": "place",
    "espaces_verts": "espaces verts",
    "cimetieres": "cimetières",
    "coeur_d_ilot": "cœur d'îlot",
    "cour_d_ecole": "cour d'école",
    "forets_urbaines": "forêts urbaines",
    "noues_et_bassins": "noues et bassins",
    "quai_et_berge": "quai et berge",
    "espace_intermediaires": "espaces intermédiaires",
}


def _essence_str(rec: dict, key: str) -> str | None:
    """Champ texte non vide, strippé, sinon None."""
    v = (rec.get(key) or "").strip()
    return v or None


def _essence_bool_labels(rec: dict, prefix: str, labels: dict[str, str]) -> list[str]:
    """Labels des modalités cochées `'oui'` pour une famille de champs bool.

    Les fiches-essences encodent ces champs en `'oui'`/`'non'`/`None`
    (minuscule), un champ par modalité (`{prefix}{suffix}`).
    """
    out: list[str] = []
    for suffix, label in labels.items():
        if (rec.get(prefix + suffix) or "").strip().lower() == "oui":
            out.append(label)
    return out


def _parse_essence_attributes(rec: dict) -> dict:
    """Extrait les attributs structurés d'un record fiches-essences → objet `ess`.

    Clés courtes, provenance Ville de Paris. Champs absents/vides omis (pas de
    clé) — c'est le contrat parsé côté app par `SpeciesInfo` (S2). Modalités
    texte conservées telles quelles (déjà en FR lisible : « Caduc »,
    « Pleureur », « Exotique »…).
    """
    attrs: dict = {}
    if (port := _essence_str(rec, "type_de_port")):
        attrs["port"] = port
    if (feuillage := _essence_str(rec, "type_de_feuillage")):
        attrs["feuillage"] = feuillage
    if (taille := _essence_str(rec, "taille_de_developpement")):
        attrs["taille"] = taille
    if (indigenat := _essence_str(rec, "indigenat")):
        attrs["indigenat"] = indigenat
    if (origine := _essence_str(rec, "origine_geographique")):
        attrs["origine"] = origine
    fleurs = (rec.get("arbre_a_fleurs") or "").strip().lower()
    if fleurs in ("oui", "non"):
        attrs["fleurs"] = fleurs == "oui"
    if (expo := _essence_bool_labels(rec, "exposition_possible_", _ESSENCE_EXPO_LABELS)):
        attrs["expo"] = expo
    if (eau := _essence_bool_labels(
            rec, "besoins_en_eau_type_de_sol_tolere_", _ESSENCE_EAU_LABELS)):
        attrs["eau"] = eau
    if (sites := _essence_bool_labels(
            rec, "site_de_plantation_possible_", _ESSENCE_SITE_LABELS)):
        attrs["sites"] = sites
    return attrs


# Synonymes appliqués à la CLÉ taxon d'une fiche-essence (sortie de
# `_parse_essence_taxon`) au moment où `_build_essences_index` la construit.
# Pendant que `SPECIES_FIXUPS` corrige les rows CSV les-arbres, cette table-ci
# corrige les fiches-essences PDF : leur `nom_latin` suit parfois une graphie
# ou une synonymie que le species-index (issu du CSV) n'emploie pas, si bien que
# le lookup EXACT `taxon in species_index` échoue alors que l'espèce EST au
# catalogue. On remappe vers le taxon canonique du species-index pour que TOUT
# le pipeline (dédup, merge extras, photos, flag matched, sidecar) voie la même
# clé. Sens : (graphie fiche) → (taxon canonique species-index).
ESSENCE_TAXON_SYNONYMS: dict[tuple[str, str], tuple[str, str]] = {
    # Variante de genre grammatical de l'épithète : la fiche écrit l'espèce au
    # masculin (dioicus), le CSV/species-index au féminin (dioica). Même espèce,
    # le Chicot du Canada (Gymnocladus dioica, sk 136, ~334 arbres). POWO retient
    # « Gymnocladus dioica (L.) K.Koch » comme nom accepté.
    ("Gymnocladus", "dioicus"): ("Gymnocladus", "dioica"),
    # Synonymie genre+espèce : la fiche « Sinomalus sieboldii » désigne le
    # pommier de Siebold, dont POWO (Plants of the World Online, Kew) et le
    # Catalogue of Life retiennent aujourd'hui « Malus toringo (Siebold)
    # de Vriese » comme nom accepté (Sinomalus sieboldii et Malus sieboldii en
    # sont des synonymes). Correspond à Malus toringo au catalogue (sk 338).
    ("Sinomalus", "sieboldii"): ("Malus", "toringo"),
}


# Fiche d'une sous-espèce qui a sa propre entrée au catalogue : sans cela, sa clé
# réduite à l'espèce la mettrait en concurrence avec une autre fiche. `nom_latin` → taxon.
ESSENCE_SOUS_ESPECES: dict[str, tuple[str, str]] = {
    "Betula utilis subsp. albosinensis": ("Betula", "albosinensis"),
}


# Coquilles et graphies flottantes des fiches de la Ville, texte des PDF compris.
# Mot entier, appliqué dans l'ordre à tous les champs. Une valeur fausse se
# corrige dans `essence-overrides.json`, pas ici.
ESSENCE_COQUILLES: tuple[tuple[str, str], ...] = (
    ("Persitant", "Persistant"),
    ("Croissante lente", "Croissance lente"),
    ("Ovoide", "Ovoïde"),
    ("Etalé", "Étalé"),
    ("Ecorce", "Écorce"),
    ("Ecailles", "Écailles"),
    ("Eglise", "Église"),
    ("Marechal", "Maréchal"),
    ("Etats-Unis", "États-Unis"),
    ("Asie mineure", "Asie Mineure"),
    ("Est de Amérique", "Est de l'Amérique"),
    ("Anarcardiacées", "Anacardiacées"),
    ("Sapindacée", "Sapindacées"),
    ("Sensibiité", "Sensibilité"),
    ("nénamoins", "néanmoins"),
    ("compos é es", "composées"),
    ("dress é es", "dressées"),
    ("É pineux", "Épineux"),
    ("d'une quinzaines", "d'une quinzaine"),
    ("les avenue des", "les avenues des"),
    ("Hôtel potentiel pour les chenilles processionnaires",
     "Hôte potentiel des chenilles processionnaires"),
    ("en terme d’habitats", "en termes d'habitats"),
    ("Châtaigner", "Châtaignier"),
    ("17éme", "17e"),
    # Longévité : mêmes trois classes partout (« > à 200 » mélange signe et texte).
    ("Grande (< 200 ans)", "Grande (> 200 ans)"),
    ("Grande (> à 200 ans)", "Grande (> 200 ans)"),
    ("Petite (< à 100 ans)", "Petite (< 100 ans)"),
    ("Faible (< à 100 ans)", "Petite (< 100 ans)"),
)


def corriger_coquilles(essences_index: dict[tuple[str, str], dict]) -> None:
    """Applique `ESSENCE_COQUILLES` à tous les textes de `value["ess"]`, en place."""
    regles = [
        (re.compile(rf"(?<!\w){re.escape(avant)}(?!\w)"), avant, apres)
        for avant, apres in ESSENCE_COQUILLES]
    vues: set[str] = set()

    def corriger(valeur):
        if isinstance(valeur, dict):
            return {k: corriger(v) for k, v in valeur.items()}
        if isinstance(valeur, list):
            return [corriger(v) for v in valeur]
        if not isinstance(valeur, str):
            return valeur
        for motif, avant, apres in regles:
            valeur, n = motif.subn(apres, valeur)
            if n:
                vues.add(avant)
        return espaces_propres(valeur)

    for value in essences_index.values():
        if "ess" in value:
            value["ess"] = corriger(value["ess"])
    inutiles = [avant for avant, _ in ESSENCE_COQUILLES if avant not in vues]
    if inutiles:
        print(f"[ess ] coquilles disparues de la source, à retirer de la table : {inutiles}")


def _build_essences_index(records: list[dict]) -> dict[tuple[str, str], dict]:
    """`(genre, espece) → {"pdf": url, "ess": {…attributs}}`, record le plus générique.

    Plusieurs fiches peuvent partager une même paire `(genre, espece)` (ex:
    `Acer platanoides` et plusieurs cultivars `Acer platanoides 'Globosum'`).
    On garde la fiche au `nom_latin` le plus court — c'est l'espèce nue, pas
    un cultivar. Égalité → plus petit id de PDF, quel que soit l'ordre de l'API. Le record choisi fournit à la
    fois l'URL PDF et les attributs structurés (cohérence : même fiche source).
    """
    chosen: dict[tuple[str, str], tuple[tuple[int, str], dict]] = {}
    for rec in records:
        nom_latin = (rec.get("nom_latin") or "").strip()
        taxon = _parse_essence_taxon(nom_latin)
        if taxon is None:
            continue
        # Remappe la graphie/synonymie de la fiche vers le taxon canonique du
        # species-index, AVANT la dédup et tout usage aval, pour cohérence.
        taxon = ESSENCE_SOUS_ESPECES.get(nom_latin) or ESSENCE_TAXON_SYNONYMS.get(taxon, taxon)
        pdf = rec.get("nom_fichier_pdf_associe") or {}
        url = pdf.get("url")
        if not url:
            continue
        score = (len(nom_latin), pdf.get("id") or "")
        prev = chosen.get(taxon)
        if prev is None or score < prev[0]:
            # `_pdf_id` / `_nom_latin` : champs internes (préfixe `_`) portant
            # la fiche CHOISIE (nom_latin le plus court) jusqu'à `_merge_pdf_extras`
            # et le sidecar. Retirés de `value["ess"]` avant émission.
            value: dict = {
                "pdf": url,
                "_pdf_id": pdf.get("id"),
                "_nom_latin": nom_latin,
                "_filename": pdf.get("filename"),
            }
            attrs = _parse_essence_attributes(rec)
            if attrs:
                value["ess"] = attrs
            chosen[taxon] = (score, value)
    return {k: v[1] for k, v in chosen.items()}


def _merge_pdf_extras(
    essences_index: dict[tuple[str, str], dict],
    extras_by_pdf_id: dict,
) -> None:
    """Fusionne les extras PDF (flor/fruct/atouts/limites) dans `value["ess"]`.

    Muté en place. Seulement les champs non-None / non-vides (contrat existant :
    champ vide = clé omise). Crée le dict `ess` s'il manque. Ne touche pas aux
    9 clés structurées existantes. Se cale sur le `_pdf_id` de la fiche choisie.
    """
    for value in essences_index.values():
        extras = extras_by_pdf_id.get(value.get("_pdf_id"))
        if extras is None:
            continue
        additions: dict = {}
        if extras.flor is not None:
            additions["flor"] = extras.flor
        if extras.fruct is not None:
            additions["fruct"] = extras.fruct
        if extras.atouts:
            additions["atouts"] = extras.atouts
        if extras.limites:
            additions["limites"] = extras.limites
        # S6 — champs textuels (scalaires + groupes imbriqués iddesc/svc).
        if extras.fam is not None:
            additions["fam"] = extras.fam
        if extras.haut is not None:
            additions["haut"] = extras.haut
        if extras.env is not None:
            additions["env"] = extras.env
        if extras.croiss is not None:
            additions["croiss"] = extras.croiss
        if extras.long is not None:
            additions["long"] = extras.long
        if extras.paris is not None:
            additions["paris"] = extras.paris
        if extras.iddesc:
            additions["iddesc"] = extras.iddesc
        if extras.svc:
            additions["svc"] = extras.svc
        if additions:
            value.setdefault("ess", {}).update(additions)


def _write_essence_extras_trace(
    records: list[dict],
    essences_index: dict[tuple[str, str], dict],
    extras_by_pdf_id: dict,
    species_index: dict[tuple[str, str], int],
    photo_results: dict | None = None,
) -> None:
    """Sidecar `tools/_trace/essence-extras.json` + log de synthèse `[pdf ]`.

    Une entrée par PDF extrait (toutes les fiches, cultivars compris). `matched`
    = la fiche est CELLE retenue dans l'index ET son (genre, espece) est présent
    dans le species-index (mêmes conditions que le compteur de matching essences).
    `photo_results` (S9, sortie de `_write_species_photos`, keyée par pdf_id)
    enrichit chaque entrée matchée : `sk`, `photos` (métadonnées des WebP écrits)
    et `photo_warnings`. `sk` reste None pour les fiches non matchées.
    """
    photo_results = photo_results or {}
    # nom_latin / filename / url par pdf_id, depuis les records bruts.
    meta_by_pdf_id: dict[str, dict] = {}
    for rec in records:
        pdf = rec.get("nom_fichier_pdf_associe") or {}
        pdf_id = pdf.get("id")
        if pdf_id and pdf_id not in meta_by_pdf_id:
            meta_by_pdf_id[pdf_id] = {
                "nom_latin": (rec.get("nom_latin") or "").strip(),
                "filename": pdf.get("filename"),
                "url": pdf.get("url"),
            }
    # pdf_id retenus dans l'index et matchant le species-index (+ leur sk).
    matched_pdf_ids: set[str] = set()
    sk_by_pdf_id: dict[str, int] = {}
    for taxon, value in essences_index.items():
        pid = value.get("_pdf_id")
        if pid and taxon in species_index:
            matched_pdf_ids.add(pid)
            sk_by_pdf_id[pid] = species_index[taxon]

    trace: dict[str, dict] = {}
    n_flor = n_fruct = n_atouts = n_limites = n_warn = 0
    n_fam = n_haut = n_env = n_croiss = n_long = n_iddesc = n_paris = n_svc = 0
    total_fails: list[str] = []
    for pdf_id, extras in extras_by_pdf_id.items():
        meta = meta_by_pdf_id.get(pdf_id, {})
        sk = sk_by_pdf_id.get(pdf_id)
        pr = photo_results.get(pdf_id) or {}
        photo_rows = [
            {"f": f"{sk}-{n}.webp",
             "r": "p" if ph.role == "principal" else "d",
             "w": ph.width, "h": ph.height, "bytes": len(ph.webp)}
            for n, ph in enumerate(pr.get("photos", []))
        ]
        trace[pdf_id] = {
            "nom_latin": meta.get("nom_latin", ""),
            "filename": meta.get("filename"),
            "url": meta.get("url"),
            "sk": sk,
            "flor": extras.flor,
            "fruct": extras.fruct,
            "atouts": extras.atouts,
            "limites": extras.limites,
            # S6 — champs textuels.
            "fam": extras.fam,
            "haut": extras.haut,
            "env": extras.env,
            "croiss": extras.croiss,
            "long": extras.long,
            "iddesc": extras.iddesc,
            "paris": extras.paris,
            "svc": extras.svc,
            "photos": photo_rows,
            "photo_warnings": pr.get("warnings", []),
            "warnings": extras.warnings,
            "matched": pdf_id in matched_pdf_ids,
        }
        if extras.flor is not None:
            n_flor += 1
        if extras.fruct is not None:
            n_fruct += 1
        if extras.atouts:
            n_atouts += 1
        if extras.limites:
            n_limites += 1
        if extras.fam is not None:
            n_fam += 1
        if extras.haut is not None:
            n_haut += 1
        if extras.env is not None:
            n_env += 1
        if extras.croiss is not None:
            n_croiss += 1
        if extras.long is not None:
            n_long += 1
        if extras.iddesc:
            n_iddesc += 1
        if extras.paris is not None:
            n_paris += 1
        if extras.svc:
            n_svc += 1
        if extras.warnings:
            n_warn += 1
        if (extras.flor is None and extras.fruct is None
                and not extras.atouts and not extras.limites):
            total_fails.append(meta.get("nom_latin") or pdf_id)

    OUT_ESSENCE_EXTRAS_TRACE.parent.mkdir(parents=True, exist_ok=True)
    ordered = dict(sorted(trace.items(), key=lambda kv: kv[1]["nom_latin"]))
    with OUT_ESSENCE_EXTRAS_TRACE.open("w", encoding="utf-8") as f:
        json.dump(ordered, f, ensure_ascii=False, indent=1)

    n = len(extras_by_pdf_id)
    print(
        f"[pdf ] flor: {n_flor}/{n} · fruct: {n_fruct}/{n} · "
        f"atouts: {n_atouts}/{n} · limites: {n_limites}/{n} · warnings: {n_warn}"
    )
    print(
        f"[pdf ] fam: {n_fam}/{n} · haut: {n_haut}/{n} · env: {n_env}/{n} · "
        f"croiss: {n_croiss}/{n} · long: {n_long}/{n} · iddesc: {n_iddesc}/{n} · "
        f"paris: {n_paris}/{n} · svc: {n_svc}/{n}"
    )
    for name in sorted(total_fails):
        print(f"[pdf ]   échec total : {name}")


# ---------------------------------------------------------------------------
# S9 — Photos officielles : écriture des assets + manifest
# ---------------------------------------------------------------------------
# Métadonnées d'indirection du manifest (dédupliquées via `meta`). S10 ajoutera
# des clés dans `licenses`/`sources` (cascade Wikidata/iNat) sans changer le
# schéma. Toutes les photos S9 partagent une même source (Ville de Paris) et
# licence (ODbL v1.0).
_PHOTO_LICENSES: dict[str, dict] = {
    "odbl-1.0": {
        "name": "Open Database License v1.0",
        "url": "https://opendatacommons.org/licenses/odbl/1-0/",
    },
    # S10 — cascade Wikidata P18 / iNaturalist (filtre strict). Les CC BY de
    # version connue ont leur propre clé (`cc-by-3.0`), ajoutée au manifest par
    # `_manifest_licenses` ; `cc-by` nu = version non publiée par la source,
    # d'où un lien vers la présentation des licences plutôt que vers une version.
    "cc0": {
        "name": "CC0 1.0",
        "url": "https://creativecommons.org/publicdomain/zero/1.0/",
    },
    "pd": {
        "name": "Domaine public",
        "url": "https://creativecommons.org/publicdomain/mark/1.0/",
    },
    "cc-by": {
        "name": "CC BY",
        "url": "https://creativecommons.org/share-your-work/cclicenses/",
    },
}
_PHOTO_SOURCES: dict[str, dict] = {
    "paris": {
        "name": "Ville de Paris — Guide des essences 2024",
        "authors": "J.E. Michaut, B. Morlon, B. Serres",
    },
    "wikimedia-commons": {
        "name": "Wikimedia Commons",
        "authors": "",
    },
    "inaturalist": {
        "name": "iNaturalist",
        "authors": "",
    },
}


def _manifest_licenses(manifest_photos: dict[str, list[dict]]) -> dict[str, dict]:
    """`meta.licenses` : les licences de base, plus une entrée par version de
    CC BY réellement utilisée (PURE)."""
    from species_photos_cascade import cc_by_license
    licenses = dict(_PHOTO_LICENSES)
    for key in sorted({p["lic"] for ps in manifest_photos.values() for p in ps}):
        if key not in licenses:
            entry = cc_by_license(key)
            assert entry is not None, f"licence photo inconnue: {key}"
            licenses[key] = entry
    return licenses


def _photo_manifest_entries(sk: int, photos: list, pdf_url: str | None) -> list[dict]:
    """Entrées manifest `{f,r,src,lic,by,u}` d'une espèce (PURE, testable).

    `photos` = liste de `SpeciesPhoto` (index 0 = principale, 1.. = détails) ;
    `r` = "p"/"d" selon `role`, `f` = nom de fichier `{sk}-{n}.webp`, `u` = URL
    de la fiche PDF source. Ne lit que `photos[i].role` — aucune dépendance
    fitz/Pillow.
    """
    return [
        {
            "f": f"{sk}-{n}.webp",
            "r": "p" if ph.role == "principal" else "d",
            "src": "paris",
            "lic": "odbl-1.0",
            "by": "Ville de Paris",
            "u": pdf_url,
        }
        for n, ph in enumerate(photos)
    ]


def _extraire_photos_officielles(
    essences_index: dict[tuple[str, str], dict],
    species_index: dict[tuple[str, str], int],
) -> dict[int, dict]:
    """`sk` → `{"pdf_id", "pdf_url", "photos", "warnings"}` pour les fiches de la
    Ville des espèces de l'index, par sk croissant. Lit les PDF déjà cachés.

    `photos` est vide pour une fiche « Photos à venir » : ces espèces passent à la
    cascade comme celles sans fiche."""
    import essence_pdf

    officielles: dict[int, dict] = {}
    for sk, value in sorted(
        ((species_index[taxon], value)
         for taxon, value in essences_index.items() if taxon in species_index),
        key=lambda it: it[0],
    ):
        pdf_id = value.get("_pdf_id")
        pdf_path = essence_pdf.PDF_CACHE_DIR / f"{pdf_id}.pdf"
        if not pdf_id or not pdf_path.exists():
            # Ses photos seraient remplacées par la cascade, puis effacées.
            raise FileNotFoundError(f"fiche PDF absente du cache pour l'espèce {sk} : {pdf_id}")
        photos, warnings = essence_pdf.extract_photos(pdf_path)
        if any("extraction échouée" in w for w in warnings):
            raise RuntimeError(f"photos illisibles dans la fiche de l'espèce {sk} ({pdf_id}) : {warnings}")
        officielles[sk] = {
            "pdf_id": pdf_id, "pdf_url": value.get("pdf"),
            "photos": photos, "warnings": warnings,
        }
    return officielles


def _write_species_photos(
    officielles: dict[int, dict],
    fallback_photos: "dict[int, object] | None" = None,
) -> dict:
    """Écrit les WebP des photos officielles et de la cascade, et le manifest (S9 + S10).

    `officielles` : sortie de `_extraire_photos_officielles`. Écrit `{sk}-{n}.webp` en **write-if-changed** (git propre au re-run, capte
    les évolutions d'algo), nettoie les orphelins du dossier, puis sérialise
    `species-photos.json` (trié par sk, déterministe, `ensure_ascii=False`).

    `fallback_photos` (S10) : photos de la cascade Wikidata P18 / iNaturalist,
    keyées par `sk` (disjoints des sk à photo officielle), 1 `FallbackPhoto` par trou.
    Elles sont repliées dans `expected_files` / `manifest_photos` / `total_bytes`
    **avant** le balayage d'orphelins et la sérialisation : un seul nettoyage,
    un seul manifest, union S9 ∪ S10 garantie (sinon les deux jeux s'effaceraient
    mutuellement, sk disjoints ⇒ jamais dans l'`expected_files` de l'autre).

    Retourne un dict keyé par `pdf_id` → `{"sk", "photos", "warnings"}` pour
    enrichir le sidecar `_write_essence_extras_trace`. Principe « ne jamais
    inventer » : une fiche sans photo ou sans PDF est simplement omise + comptée.
    """
    import species_photos_cascade

    OUT_SPECIES_PHOTOS_DIR.mkdir(parents=True, exist_ok=True)

    manifest_photos: dict[str, list[dict]] = {}
    results_by_pdf_id: dict[str, dict] = {}
    expected_files: set[str] = set()
    n_species = n_photos = n_principal = n_detail = 0
    total_bytes = 0
    no_principal: list[int] = []

    for sk, officielle in officielles.items():
        photos = officielle["photos"]
        results_by_pdf_id[officielle["pdf_id"]] = {
            "sk": sk, "photos": photos, "warnings": officielle["warnings"],
        }
        if not photos:
            no_principal.append(sk)
            continue
        for n, ph in enumerate(photos):
            fname = f"{sk}-{n}.webp"
            expected_files.add(fname)
            dest = OUT_SPECIES_PHOTOS_DIR / fname
            if not dest.exists() or dest.read_bytes() != ph.webp:
                dest.write_bytes(ph.webp)
            total_bytes += len(ph.webp)
            if ph.role == "principal":
                n_principal += 1
            else:
                n_detail += 1
        n_species += 1
        n_photos += len(photos)
        manifest_photos[str(sk)] = _photo_manifest_entries(
            sk, photos, officielle["pdf_url"])

    # S10 — cascade Wikidata P18 / iNaturalist : replier les photos fallback
    # (sk disjoints des matchés S9) AVANT le balayage d'orphelins et le manifest.
    n_fallback = 0
    fb_bytes = 0
    fb_wikimedia = 0
    fb_inat = 0
    for sk in sorted(fallback_photos or {}):
        fp = fallback_photos[sk]
        assert fp.lic in _PHOTO_LICENSES, f"licence S10 inconnue: {fp.lic}"
        fname = f"{sk}-0.webp"
        expected_files.add(fname)
        dest = OUT_SPECIES_PHOTOS_DIR / fname
        if not dest.exists() or dest.read_bytes() != fp.webp:
            dest.write_bytes(fp.webp)
        total_bytes += len(fp.webp)
        fb_bytes += len(fp.webp)
        n_fallback += 1
        if fp.src == "inaturalist":
            fb_inat += 1
        else:
            fb_wikimedia += 1
        manifest_photos[str(sk)] = [
            species_photos_cascade.build_fallback_manifest_entry(sk, fp)
        ]

    # Nettoyage des orphelins (WebP d'un run précédent hors ensemble attendu).
    for stale in OUT_SPECIES_PHOTOS_DIR.glob("*.webp"):
        if stale.name not in expected_files:
            stale.unlink()

    manifest = {
        "meta": {
            "v": 1,
            "licenses": _manifest_licenses(manifest_photos),
            "sources": _PHOTO_SOURCES,
        },
        "photos": {
            k: manifest_photos[k]
            for k in sorted(manifest_photos, key=int)
        },
    }
    payload = json.dumps(manifest, ensure_ascii=False, indent=2) + "\n"
    if (not OUT_SPECIES_PHOTOS_MANIFEST.exists()
            or OUT_SPECIES_PHOTOS_MANIFEST.read_text(encoding="utf-8") != payload):
        with OUT_SPECIES_PHOTOS_MANIFEST.open("w", encoding="utf-8") as f:
            f.write(payload)

    print(
        f"[phot] {n_species} espèces avec photos, {n_photos} photos "
        f"({n_principal} principales, {n_detail} détails), "
        f"{total_bytes / (1024 * 1024):.1f} Mo, "
        f"{len(no_principal)} matchées sans principale"
    )
    if fallback_photos is not None:
        print(
            f"[cas ] {n_fallback} espèces via cascade "
            f"({fb_wikimedia} Wikidata P18, {fb_inat} iNaturalist), "
            f"{fb_bytes / (1024 * 1024):.1f} Mo"
        )
    print(f"       → {OUT_SPECIES_PHOTOS_MANIFEST.name} + "
          f"{OUT_SPECIES_PHOTOS_DIR.name}/ ({len(expected_files)} WebP, "
          f"{total_bytes / (1024 * 1024):.1f} Mo total)")
    return results_by_pdf_id


# Ordre d'affichage des sections crédits : bloc collectif Ville de Paris
# d'abord (attribution unique), puis les listes ligne-par-ligne.
_CREDITS_SECTION_ORDER = ("paris", "wikimedia-commons", "inaturalist")


def _render_credits_md(manifest: dict, name_by_sk: "dict[int, str]") -> str:
    """Rend le corps Markdown de `CREDITS.md` (PURE, testable).

    `manifest` = contenu de `species-photos.json` (`meta` + `photos`),
    `name_by_sk` = nom affiché résolu par sk (cascade nv → nc → binôme).
    Groupe par source : bloc collectif Ville de Paris, puis Wikimedia Commons
    et iNaturalist en listes une ligne par photo triées `(nom, sk, fichier)`.
    Zéro timestamp — sortie déterministe (git propre au re-run).
    """
    meta = manifest.get("meta", {})
    licenses = meta.get("licenses", {})
    sources = meta.get("sources", {})
    photos = manifest.get("photos", {})

    def license_name(lic: str) -> str:
        return licenses.get(lic, {}).get("name", lic)

    def display(sk: int) -> str:
        return name_by_sk.get(sk) or f"sk {sk}"

    # Aplatir en lignes `(src, nom, sk, fichier, by, lic, u)`.
    rows: list[tuple] = []
    for sk_str, entries in photos.items():
        sk = int(sk_str)
        name = display(sk)
        for e in entries:
            rows.append((
                e["src"], name, sk, e["f"], e.get("by", ""), e["lic"],
                e.get("u"),
            ))

    n_species = len(photos)
    n_photos = len(rows)

    lines: list[str] = [
        "# Crédits photos",
        "",
        "_Généré par `tools/build_dataset.py` — ne pas éditer à la main._",
        "",
        f"{n_species} espèces illustrées · {n_photos} photos de référence.",
    ]

    for src in _CREDITS_SECTION_ORDER:
        src_rows = [r for r in rows if r[0] == src]
        if not src_rows:
            continue
        # Tri casse-insensible, aligné sur l'écran crédits Kotlin
        # (PhotoCreditsScreen trie par nom lowercase puis sk).
        src_rows.sort(key=lambda r: (r[1].lower(), r[2], r[3]))
        title = sources.get(src, {}).get("name", src)
        lines.append("")
        lines.append(f"## {title} ({len(src_rows)} photos)")
        lines.append("")
        if src == "paris":
            # Bloc collectif : compte + auteurs + licence (attribution unique).
            authors = sources.get("paris", {}).get("authors", "")
            lic = src_rows[0][5]
            lic_url = licenses.get(lic, {}).get("url", "")
            attribution = f"{len(src_rows)} photos"
            if authors:
                attribution += f" — {authors}"
            lines.append(
                f"{attribution}. Licence "
                f"[{license_name(lic)}]({lic_url})."
            )
        else:
            for _src, name, _sk, _f, by, lic, u in src_rows:
                lic_url = licenses.get(lic, {}).get("url")
                lic_label = (f"[{license_name(lic)}]({lic_url})" if lic_url
                             else license_name(lic))
                line = f"- {name} — {by} · {lic_label}"
                if u:
                    line += f" — {u}"
                lines.append(line)

    return "\n".join(lines) + "\n"


def write_credits_md(entries: "list[dict]") -> None:
    """Écrit `CREDITS.md` (racine) : crédits photo par image, groupés par source.

    Re-lit le manifest `species-photos.json` (découplé de `_write_species_photos`)
    et résout le nom affiché de chaque espèce depuis `entries` (cascade
    nv → nc → binôme, comme l'app). Write-if-changed, zéro timestamp.
    """
    if not OUT_SPECIES_PHOTOS_MANIFEST.exists():
        return
    manifest = json.loads(
        OUT_SPECIES_PHOTOS_MANIFEST.read_text(encoding="utf-8"))
    name_by_sk = {
        e["i"]: (e.get("nv") or e.get("nc") or f"{e['g']} {e['e']}")
        for e in entries
    }
    payload = _render_credits_md(manifest, name_by_sk)
    if (not OUT_CREDITS_MD.exists()
            or OUT_CREDITS_MD.read_text(encoding="utf-8") != payload):
        OUT_CREDITS_MD.write_text(payload, encoding="utf-8")
    print(f"       → {OUT_CREDITS_MD.name} (racine)")


def _format_int_fr(n: int) -> str:
    """`213042 -> "213 042"` (espace insécable narrow), pour rendu visuel."""
    return f"{n:,}".replace(",", " ")


def _capitalize_fr(s: str) -> str:
    return s[:1].upper() + s[1:] if s else s


def _capitalize_nv(s: str) -> str:
    """Capitalise la première lettre du **premier vrai mot**.

    Cas particulier botanique : si la chaîne commence par `"x "` (préfixe
    hybride, ex. `"x Chitalpa"`), on saute ce préfixe et on capitalise la
    lettre qui suit — le `x` reste minuscule par convention.
    Sinon, équivaut à `_capitalize_fr` (majuscule sur la 1re lettre, reste
    intact). Le `nv` est livré tel quel par la cascade (override / P1843 /
    Wikipedia / construit) : cette fonction le canonicalise à l'écriture.
    """
    if not s:
        return s
    if s.startswith("x ") and len(s) >= 3:
        return "x " + s[2:3].upper() + s[3:]
    return s[:1].upper() + s[1:]


def _percent(num: int, denom: int) -> float:
    return (num * 100.0 / denom) if denom else 0.0


def _species_to_reach(counts_desc: list[int], target: float) -> int:
    """Nombre d'espèces (les plus fournies d'abord) pour cumuler `target` arbres,
    0 si elles n'y suffisent pas (PURE)."""
    cumul = 0
    for i, c in enumerate(counts_desc, start=1):
        cumul += c
        if cumul >= target:
            return i
    return 0


def _static_tip_values(
    identified_counts_desc: list[int],
    total_arbres: int,
    total_remarquables: int,
) -> dict[str, str]:
    """Valeurs des `BUILD_PLACEHOLDERS`, prêtes à insérer dans un tip (PURE)."""
    return {
        "nbArbresMilliers": _format_int_fr(total_arbres // 1000 * 1000),
        "nbEspeces": _format_int_fr(len(identified_counts_desc)),
        "nbRemarquables": _format_int_fr(total_remarquables),
        "nbEspecesUniques": _format_int_fr(
            sum(1 for c in identified_counts_desc if c == 1)),
        "nbEspecesMoitie": _format_int_fr(
            _species_to_reach(identified_counts_desc, total_arbres * 0.5)),
    }


def write_splash_tips(
    species_index: dict[tuple[str, str], int],
    count_by_sk: dict[int, int],
    heights_by_sk: dict[int, list[int]],
    circs_by_sk: dict[int, list[int]],
    arr_by_sk: dict[int, dict[str, int]],
    arr_total: dict[str, int],
    total_arbres: int,
    total_remarquables: int,
    nom_commun_by_sk: dict[int, dict[str, int]],
    genre_info: list[dict] | None = None,
    nv_by_sk: dict[int, str] | None = None,
) -> None:
    """Génère `app/src/main/assets/splash-tips.json` (fusion static + dataset).

    Static : `tools/splash-tips-static.json` (intro + history + popculture +
    player templates écrits à la main). Dataset : tips générés depuis les
    agrégats du CSV. Ton homogène pince-sans-rire / décalé.

    Format de sortie :
      { "version": 1,
        "intro": [ tipId, ... 10 ids ],   # ordre figé pour le 1er lancement
        "tips": [ { id, category, text, requires? }, ... ] }
    """
    if not STATIC_SPLASH_TIPS.exists():
        raise FileNotFoundError(f"manque {STATIC_SPLASH_TIPS}")
    with STATIC_SPLASH_TIPS.open("r", encoding="utf-8") as f:
        static = json.load(f)

    intro_tips: list[dict] = list(static.get("intro", []))
    other_tips: list[dict] = list(static.get("tips", []))

    if len(intro_tips) != 10:
        raise ValueError(
            f"intro doit contenir exactement 10 tips, trouvé {len(intro_tips)}"
        )
    for t in intro_tips:
        if t.get("requires"):
            raise ValueError(
                f"intro tip '{t['id']}' ne peut pas avoir de `requires` "
                f"(la 1re session a 0 capture)"
            )

    # --- Sanity check placeholders sur l'ensemble static (intro + tips). -----
    # Un placeholder absent du set runtime = bug silencieux à l'écran, on
    # bloque le build. Les tips dataset générés ci-dessous sont contrôlés
    # à la source (pas de `{xxx}` côté template Python).
    for t in intro_tips + other_tips:
        text = t.get("text", "")
        for ph in PLACEHOLDER_RE.findall(text):
            if ph not in SUPPORTED_PLACEHOLDERS | BUILD_PLACEHOLDERS:
                raise ValueError(
                    f"tip '{t['id']}' utilise placeholder inconnu '{{{ph}}}' "
                    f"(supportés: {sorted(SUPPORTED_PLACEHOLDERS | BUILD_PLACEHOLDERS)})"
                )

    # --- Génération des tips dataset. ----------------------------------------
    dataset_tips: list[dict] = []

    def push(tip_id: str, text: str) -> None:
        dataset_tips.append({"id": tip_id, "category": "dataset", "text": text})

    # Quelques noms communs du CSV OpenData arrivent sans accent / capitale
    # (« erable »). On les corrige ici — les tips n'ont pas vocation à exposer
    # la saleté de la source.
    _NC_FIXUPS = {"erable": "Érable", "frene": "Frêne", "cedre": "Cèdre"}

    def species_label(sk: int, fallback_genre: str, fallback_espece: str) -> str:
        """Nom commun le plus fréquent ou fallback sur le binomial.

        Renvoie tel quel — les noms du CSV sont capitalisés (« Platane »,
        « Marronnier »). Les phrases qui les insèrent en milieu de texte
        appellent `_lower_label` ; celles qui les utilisent en début de
        phrase les laissent tels quels.
        """
        counts = nom_commun_by_sk.get(sk)
        if counts:
            raw = max(counts.items(), key=lambda kv: kv[1])[0]
            return _NC_FIXUPS.get(raw.strip().lower(), raw)
        return f"{fallback_genre} {fallback_espece}"

    def _lower_label(label: str) -> str:
        """Met le 1er mot en minuscule si majuscule simple ; preserve les
        noms à particule ou les binomes scientifiques (Genre espece)."""
        if not label:
            return label
        # Heuristique : on ne lower que si le label est un nom commun mono-mot
        # ou commence par une majuscule simple (« Platane », « Marronnier »).
        # Pour les binomes scientifiques (« Acer platanoides »), le 1er mot est
        # déjà capitalisé par convention, donc on lower aussi.
        return label[0].lower() + label[1:]

    def _le_or_l(label: str) -> str:
        """« Le marronnier » vs « L'érable ». Élision devant voyelle ou h muet."""
        if not label:
            return "Le "
        first = label[0].lower()
        if first in "aeiouyhâàäéèêëîïôöûü":
            return "L'"
        return "Le "

    # `sk_to_pair` et `sorted_sk` *filtré sur les espèces identifiées* (count > 0
    # et pas un bucket « Genre sp. ») : tous les chiffres « X espèces » des tips
    # ci-dessous restent cohérents avec `dataset-stats.totalEspecesIdentifiees`
    # (≈ 784) et avec le compteur du Profil. Le top ~50 est inchangé (les têtes
    # de liste sont toutes identifiées) ; seuls les buckets `sp.` sortent.
    sk_to_pair = {sk: pair for pair, sk in species_index.items()}
    sorted_sk = sorted(
        ((sk, c) for sk, c in count_by_sk.items()
         if not is_unknown_species(*sk_to_pair[sk])),
        key=lambda kv: -kv[1],
    )
    n_identified = len(sorted_sk)
    counts_desc = [c for _, c in sorted_sk]
    tip_values = _static_tip_values(counts_desc, total_arbres, total_remarquables)
    for t in intro_tips + other_tips:
        t["text"] = PLACEHOLDER_RE.sub(
            lambda m: tip_values.get(m.group(1), m.group(0)), t["text"])
    # Nom vernaculaire de genre (« Chêne » pour Quercus), fallback latin nu.
    genre_fr: dict[str, str] = {}
    if genre_info:
        for g in genre_info:
            fr = (g.get("fr") or "").strip()
            if fr:
                genre_fr[g["g"]] = fr

    # 1. Stats globales.
    push(
        "dataset.total_arbres",
        f"{_format_int_fr(total_arbres)} arbres parisiens dans la base. "
        f"Personne ne les a comptés à la main."
    )
    push(
        "dataset.total_especes",
        f"{n_identified} espèces d'arbres ont été identifiées à Paris. "
        f"Plus de diversité que dans certains menus."
    )
    push(
        "dataset.total_remarquables",
        f"{total_remarquables} arbres parisiens sont qualifiés de "
        f"« remarquables ». Les autres font sans."
    )

    # 2. Top espèces — concentration et noms.
    if sorted_sk:
        top_sk, top_count = sorted_sk[0]
        top_genre, top_espece = sk_to_pair[top_sk]
        top_label = species_label(top_sk, top_genre, top_espece)
        top_pct = _percent(top_count, total_arbres)
        push(
            "dataset.top_species_first",
            f"L'espèce la plus courante à Paris : {top_label}. "
            f"{_format_int_fr(top_count)} arbres, soit {top_pct:.0f} % du total."
        )

    if len(sorted_sk) >= 2:
        sk2, c2 = sorted_sk[1]
        g2, e2 = sk_to_pair[sk2]
        label2 = species_label(sk2, g2, e2)
        ll2 = _lower_label(label2)
        push(
            "dataset.top_species_second",
            f"{_le_or_l(ll2)}{ll2} occupe la 2e place du Paris arboré "
            f"({_format_int_fr(c2)} arbres). Solide podium."
        )

    if len(sorted_sk) >= 3:
        sk3, c3 = sorted_sk[2]
        g3, e3 = sk_to_pair[sk3]
        label3 = species_label(sk3, g3, e3)
        ll3 = _lower_label(label3)
        push(
            "dataset.top_species_third",
            f"{_le_or_l(ll3)}{ll3} complète le podium parisien "
            f"({_format_int_fr(c3)} arbres). Sans bruit."
        )

    if len(sorted_sk) >= 5:
        top5_sum = sum(c for _, c in sorted_sk[:5])
        top5_pct = _percent(top5_sum, total_arbres)
        push(
            "dataset.top5_share",
            f"Les 5 espèces les plus nombreuses pèsent {top5_pct:.0f} % du "
            f"total. Le club fermé."
        )

    if len(sorted_sk) >= 10:
        top10_sum = sum(c for _, c in sorted_sk[:10])
        top10_pct = _percent(top10_sum, total_arbres)
        push(
            "dataset.top10_share",
            f"10 espèces représentent {top10_pct:.0f} % des arbres parisiens. "
            f"Les {len(sorted_sk) - 10} autres se partagent le reste."
        )

    # 3. Espèces rares — orphelines, doublons, presque-rien.
    singletons = sum(1 for _, c in sorted_sk if c == 1)
    duos = sum(1 for _, c in sorted_sk if c == 2)
    petits = sum(1 for _, c in sorted_sk if 1 <= c <= 5)
    if singletons:
        push(
            "dataset.singletons",
            f"{singletons} espèces n'ont qu'un seul représentant à Paris. "
            f"Solitude statistique."
        )
    if duos:
        push(
            "dataset.duos",
            f"{duos} espèces n'ont que 2 représentants à Paris. "
            f"Une amitié botanique."
        )
    if petits:
        push(
            "dataset.under_five",
            f"{petits} espèces ont 5 arbres ou moins dans la ville. "
            f"On parle d'espèces confidentielles."
        )

    # 4. Démesure — hauteur et circonférence max.
    # Les fautes de saisie sont déjà écartées à l'ingestion (cf. MAX_HAUTEUR_M).
    max_height = 0
    max_height_sk = None
    for sk, hs in heights_by_sk.items():
        for h in hs:
            if h > 0 and h > max_height:
                max_height = h
                max_height_sk = sk
    if max_height_sk is not None and max_height >= 20:
        g, e = sk_to_pair[max_height_sk]
        label = species_label(max_height_sk, g, e)
        push(
            "dataset.giant_height",
            f"Le plus grand arbre recensé fait {max_height} m. "
            f"C'est un {_lower_label(label)}."
        )

    max_circ = 0
    max_circ_sk = None
    for sk, cs in circs_by_sk.items():
        for c in cs:
            if c > 0 and c > max_circ:
                max_circ = c
                max_circ_sk = sk
    if max_circ_sk is not None and max_circ >= 200:
        g, e = sk_to_pair[max_circ_sk]
        label = species_label(max_circ_sk, g, e)
        push(
            "dataset.giant_circ",
            f"Le tronc le plus large fait {max_circ} cm de tour. "
            f"Un {_lower_label(label)}, sans surprise."
        )

    # 5. Arrondissements.
    arr_sorted = sorted(arr_total.items(), key=lambda kv: -kv[1])
    paris_arrs = [(a, c) for a, c in arr_sorted if is_paris_arr(a)]
    if paris_arrs:
        top_arr, top_arr_c = paris_arrs[0]
        push(
            "dataset.top_arr",
            f"L'arrondissement le mieux fourni est le {top_arr}, "
            f"avec {_format_int_fr(top_arr_c)} arbres recensés."
        )
        bottom_arr, bottom_arr_c = paris_arrs[-1]
        push(
            "dataset.bottom_arr",
            f"L'arrondissement le moins arboré est le {bottom_arr} : "
            f"{_format_int_fr(bottom_arr_c)} arbres seulement. "
            f"On les connaît presque tous par leur prénom."
        )

    bois = [(a, c) for a, c in arr_total.items() if "Bois" in a]
    if bois:
        bois_total = sum(c for _, c in bois)
        push(
            "dataset.bois",
            f"Les bois de Boulogne et Vincennes pèsent {_format_int_fr(bois_total)} "
            f"arbres à eux deux. Sans eux, Paris respirerait moins fort."
        )

    # 6. Hauteur médiane (statistique de calme).
    all_heights: list[int] = []
    for hs in heights_by_sk.values():
        all_heights.extend(hs)
    if all_heights:
        median_h = int(round(statistics.median(all_heights)))
        if median_h >= 5:
            push(
                "dataset.median_height",
                f"Un arbre parisien médian fait {median_h} m de haut. "
                f"Pas de quoi se vanter, pas de quoi rougir."
            )

    # 7. Quelques espèces emblématiques — formulation évitant la pluralisation
    # automatique (les noms communs CSV mélangent singulier/pluriel et compléments).
    iconic_named = [
        # NB : Aesculus hippocastanum (le marronnier) est déjà couvert par
        # `dataset.top_species_second` — pas de doublon ici.
        ("Tilia", "platyphyllos", "tilleul à grandes feuilles"),
        ("Tilia", "cordata", "tilleul à petites feuilles"),
        ("Quercus", "robur", "chêne pédonculé"),
        ("Acer", "platanoides", "érable plane"),
        ("Robinia", "pseudoacacia", "robinier faux-acacia"),
        ("Ginkgo", "biloba", "ginkgo"),
        ("Cedrus", "libani", "cèdre du Liban"),
    ]
    iconic_sk: set[int] = set()
    for genre, espece, label in iconic_named:
        sk = species_index.get((genre, espece))
        if sk is None:
            continue
        c = count_by_sk.get(sk, 0)
        if c <= 0:
            continue
        iconic_sk.add(sk)
        push(
            f"dataset.iconic.{genre.lower()}_{espece.lower()}",
            f"{_le_or_l(label)}{label} a {_format_int_fr(c)} représentants à Paris. "
            f"On en croise sans le savoir."
        )

    # 8. Distribution des counts — clubs, Pareto, médiane des espèces.
    n_above_10000 = sum(1 for _, c in sorted_sk if c >= 10_000)
    n_above_1000 = sum(1 for _, c in sorted_sk if c >= 1_000)
    n_above_100 = sum(1 for _, c in sorted_sk if c >= 100)
    n_under_10 = sum(1 for _, c in sorted_sk if 1 <= c < 10)
    if n_above_10000:
        push(
            "dataset.club_10k",
            f"{n_above_10000} espèces seulement dépassent les 10 000 arbres à "
            f"Paris. Le très petit club des très grandes familles."
        )
    if n_above_1000:
        push(
            "dataset.club_1k",
            f"{n_above_1000} espèces comptent au moins 1 000 arbres à Paris. "
            f"Tout le reste joue moins fort."
        )
    if n_above_100:
        push(
            "dataset.club_100",
            f"{n_above_100} espèces sur {n_identified} atteignent les 100 arbres "
            f"à Paris. Les autres se font plus discrètes. Beaucoup plus."
        )
    if n_under_10:
        push(
            "dataset.under_10",
            f"{n_under_10} espèces ont moins de 10 arbres dans Paris. "
            f"Une absence remarquable d'espèce."
        )

    # Pareto : combien d'espèces pour atteindre 50 % et 80 % du total.
    n_for_50 = _species_to_reach(counts_desc, total_arbres * 0.5)
    n_for_80 = _species_to_reach(counts_desc, total_arbres * 0.8)
    if n_for_50:
        push(
            "dataset.pareto_50",
            f"Connaître {n_for_50} espèces, c'est connaître la moitié des arbres "
            f"parisiens. Excellent retour sur effort."
        )
    if n_for_80:
        push(
            "dataset.pareto_80",
            f"{n_for_80} espèces couvrent 80 % des arbres de Paris. "
            f"Les 20 % restants se cachent."
        )

    if len(sorted_sk) >= 50:
        top50_sum = sum(c for _, c in sorted_sk[:50])
        top50_pct = _percent(top50_sum, total_arbres)
        push(
            "dataset.top50_share",
            f"Les 50 espèces les plus courantes pèsent {top50_pct:.0f} % "
            f"des arbres parisiens."
        )

    # 9. Démesure étendue — combien d'arbres dépassent les seuils.
    all_heights: list[int] = [h for hs in heights_by_sk.values() for h in hs
                              if h > 0]
    n_h_30 = sum(1 for h in all_heights if h >= 30)
    n_h_20 = sum(1 for h in all_heights if h >= 20)
    n_h_under_5 = sum(1 for h in all_heights if h < 5)
    if n_h_30:
        push(
            "dataset.height_30",
            f"{_format_int_fr(n_h_30)} arbres parisiens font 30 m ou plus. "
            f"Pas si fréquent en ville."
        )
    if n_h_20:
        push(
            "dataset.height_20",
            f"{_format_int_fr(n_h_20)} arbres parisiens font 20 m ou plus. "
            f"On les remarque souvent sans les voir."
        )
    if n_h_under_5:
        push(
            "dataset.height_under_5",
            f"{_format_int_fr(n_h_under_5)} arbres parisiens font moins de 5 m. "
            f"Jeunes plants ou essences modestes."
        )

    all_circs: list[int] = [c for cs in circs_by_sk.values() for c in cs
                            if c > 0]
    n_c_400 = sum(1 for c in all_circs if c >= 400)
    n_c_200 = sum(1 for c in all_circs if c >= 200)
    if n_c_400:
        push(
            "dataset.circ_400",
            f"{_format_int_fr(n_c_400)} troncs parisiens font au moins 4 m de tour. "
            f"Il faut s'y mettre à plusieurs pour en faire le tour."
        )
    if n_c_200:
        push(
            "dataset.circ_200",
            f"{_format_int_fr(n_c_200)} troncs parisiens font au moins 2 m de tour. "
            f"De quoi se cacher derrière, presque."
        )

    # 10. Arrondissements — top 5, intra-muros vs bois, diversité, espèce dominante.
    intra_muros_total = sum(c for a, c in arr_total.items() if is_paris_arr(a))
    bois_total = sum(c for a, c in arr_total.items() if "Bois" in a)
    if intra_muros_total and bois_total:
        push(
            "dataset.intra_vs_bois",
            f"Paris intra-muros : {_format_int_fr(intra_muros_total)} arbres. "
            f"Les bois : {_format_int_fr(bois_total)}. La répartition surprend."
        )

    paris_arrs_sorted = sorted(
        ((a, c) for a, c in arr_total.items() if is_paris_arr(a)),
        key=lambda kv: -kv[1]
    )
    if len(paris_arrs_sorted) >= 5:
        top5_arrs = paris_arrs_sorted[:5]
        top5_arrs_sum = sum(c for _, c in top5_arrs)
        top5_arrs_pct = _percent(top5_arrs_sum, intra_muros_total) if intra_muros_total else 0
        push(
            "dataset.top5_arr",
            f"Les 5 arrondissements les plus arborés cumulent {top5_arrs_pct:.0f} % "
            f"des arbres intra-muros. Le reste se serre."
        )
        labels = ", ".join(a for a, _ in top5_arrs[:3])
        push(
            "dataset.top3_arr_named",
            f"Top 3 des arrondissements arborés : {labels}. "
            f"Pas forcément ceux qu'on attendait."
        )

    if len(paris_arrs_sorted) >= 2:
        worst_two = paris_arrs_sorted[-2:]
        names = " et le ".join(a for a, _ in worst_two)
        push(
            "dataset.bottom2_arr",
            f"Les deux arrondissements les moins arborés : le {names}. "
            f"Petits, denses, anciens — l'arbre n'avait pas la place."
        )

    # Diversité par arrondissement : nb d'espèces identifiées distinctes.
    arr_species_count: dict[str, int] = defaultdict(int)
    for sk, arr_counts in arr_by_sk.items():
        if is_unknown_species(*sk_to_pair[sk]):
            continue
        for arr in arr_counts.keys():
            arr_species_count[arr] += 1
    paris_diversity = sorted(
        ((a, n) for a, n in arr_species_count.items() if is_paris_arr(a)),
        key=lambda kv: -kv[1]
    )
    if paris_diversity:
        most_div, n_most = paris_diversity[0]
        push(
            "dataset.diversity_top",
            f"L'arrondissement le plus divers en espèces est le {most_div} : "
            f"{n_most} espèces différentes. Un arrondissement, presque un arboretum."
        )
        least_div, n_least = paris_diversity[-1]
        push(
            "dataset.diversity_bottom",
            f"L'arrondissement le moins divers ne compte que {n_least} espèces : "
            f"le {least_div}. La place manque pour la variété."
        )

    # Espèce dominante par arrondissement parisien : on agrège pour
    # signaler la sur-domination (ex. platane gagne dans 16/20 arr.) et on
    # liste les arrondissements « atypiques » (où ce n'est pas la 1re espèce
    # parisienne globale qui domine localement).
    arr_winner: dict[str, int] = {}  # arr -> sk gagnant
    for arr in [a for a, _ in paris_arrs_sorted]:
        best_sk = None
        best_count = 0
        for sk, arr_counts in arr_by_sk.items():
            c = arr_counts.get(arr, 0)
            if c > best_count:
                best_count = c
                best_sk = sk
        if best_sk is not None:
            arr_winner[arr] = best_sk

    if arr_winner and sorted_sk:
        global_top_sk = sorted_sk[0][0]
        n_dominated_by_top = sum(1 for sk in arr_winner.values() if sk == global_top_sk)
        if n_dominated_by_top >= 2:
            top_g, top_e = sk_to_pair[global_top_sk]
            top_label = species_label(global_top_sk, top_g, top_e)
            push(
                "dataset.arr_dominance",
                f"{_le_or_l(top_label)}{_lower_label(top_label)} est l'espèce "
                f"dominante dans {n_dominated_by_top} arrondissements parisiens "
                f"sur {len(arr_winner)}. Hégémonie locale."
            )

        # Cas atypiques : un arrondissement où une autre espèce gagne.
        atypical = [(arr, sk) for arr, sk in arr_winner.items() if sk != global_top_sk]
        if atypical:
            arr, sk = atypical[0]
            g, e = sk_to_pair[sk]
            label = species_label(sk, g, e)
            ll = _lower_label(label)
            article = "l'" if _le_or_l(ll) == "L'" else "le "
            push(
                "dataset.arr_atypical",
                f"Dans le {arr}, l'espèce dominante n'est pas la 1re de Paris : "
                f"c'est {article}{ll} qui mène. Atypique."
            )

    # 11. Genres — diversité de genres représentés. `genre_species` ne compte
    # que les espèces *identifiées et présentes* (cohérent avec `speciesIdentified`
    # de genre-info.json) ; `genre_count` agrège tous les arbres du genre.
    genre_count: dict[str, int] = defaultdict(int)
    genre_species: dict[str, set] = defaultdict(set)
    for (g, e), sk in species_index.items():
        c = count_by_sk.get(sk, 0)
        genre_count[g] += c
        if c > 0 and not is_unknown_species(g, e):
            genre_species[g].add(e)

    genres_sorted = sorted(genre_count.items(), key=lambda kv: -kv[1])
    if len(genres_sorted) >= 3:
        top3_genres = genres_sorted[:3]
        names = ", ".join(_lower_label(genre_fr.get(g, g)) for g, _ in top3_genres)
        top3_pct = _percent(sum(c for _, c in top3_genres), total_arbres)
        push(
            "dataset.top3_genres",
            f"Les 3 genres les plus présents à Paris : {names}. "
            f"À eux trois, {top3_pct:.0f} % des arbres de la ville."
        )

    most_diverse_genre = max(genre_species.items(), key=lambda kv: len(kv[1]))
    if len(most_diverse_genre[1]) >= 5:
        g_div = most_diverse_genre[0]
        gl = _lower_label(genre_fr.get(g_div, g_div))
        push(
            "dataset.diverse_genus",
            f"{_le_or_l(gl)}{gl} est le genre le plus divers à Paris : "
            f"{len(most_diverse_genre[1])} espèces différentes recensées. "
            f"À ce stade, ce n'est plus un arbre, c'est une famille nombreuse."
        )

    # Genres présents : l'index garde aussi ceux qui n'ont plus aucun arbre.
    n_genres = sum(1 for c in genre_count.values() if c > 0)
    push(
        "dataset.total_genres",
        f"Paris recense {n_genres} genres botaniques. "
        f"Linné aurait fait des fiches."
    )

    # 12. Espèces 4e à 8e (au-delà du podium). On disambigue par le binôme
    # scientifique quand le nom commun est ambigu (ex. deux érables différents).
    seen_labels: set[str] = set()
    for rank, idx in enumerate([3, 4, 5, 6, 7], start=4):
        if idx >= len(sorted_sk):
            break
        sk, c = sorted_sk[idx]
        if sk in iconic_sk:
            # Déjà couvert par dataset.iconic.* — éviter le doublon perçu
            # (mêmes chiffres, mêmes espèces, deux phrasés).
            continue
        g, e = sk_to_pair[sk]
        # Nom de l'espèce, pas le nom commun de la Ville : « tilleul » tout court
        # laisserait croire que Paris n'a que les tilleuls argentés.
        nom = (nv_by_sk or {}).get(sk) or species_label(sk, g, e)
        # Si le nom commun est déjà utilisé pour un autre rang, ajoute le
        # binôme scientifique entre parenthèses pour différencier.
        if nom.lower() in seen_labels:
            display = f"{_lower_label(nom)} ({g} {e})"
        else:
            display = _lower_label(nom)
        seen_labels.add(nom.lower())
        push(
            f"dataset.rank_{rank}",
            f"Rang {rank} des arbres parisiens : {display} "
            f"({_format_int_fr(c)} arbres). Solide mais discret."
        )

    # 13. Curiosités et comparaisons.
    if sorted_sk:
        top_sk, top_count = sorted_sk[0]
        n_rares = sum(1 for _, c in sorted_sk if c < 100)
        rares_total = sum(c for _, c in sorted_sk if c < 100)
        if rares_total and top_count > rares_total and n_rares:
            top_g, top_e = sk_to_pair[top_sk]
            top_label = species_label(top_sk, top_g, top_e)
            ll = _lower_label(top_label)
            push(
                "dataset.top_vs_rares",
                f"{_le_or_l(ll)}{ll} compte plus d'arbres à lui seul que les "
                f"{n_rares} espèces rares (< 100 ind.) réunies."
            )

    if n_identified >= 100:
        avg_per_species = total_arbres // n_identified
        push(
            "dataset.uniform_avg",
            f"Si la diversité était parfaitement répartie, chaque espèce aurait "
            f"~{_format_int_fr(avg_per_species)} arbres. Ce n'est pas le cas."
        )

    if total_remarquables and total_arbres:
        ratio = total_arbres // total_remarquables
        push(
            "dataset.remarquable_ratio",
            f"Un arbre sur {_format_int_fr(ratio)} est qualifié de remarquable. "
            f"Une élite très sélective."
        )

    # Espèce avec un seul individu, exemple aléatoire intéressant.
    if singletons:
        push(
            "dataset.singletons_total",
            f"Mises bout à bout, les {singletons} espèces uniques pèsent... "
            f"{singletons} arbres. C'est le principe."
        )

    # Hauteur moyenne des arbres parisiens (en plus de la médiane).
    if all_heights:
        mean_h = sum(all_heights) / len(all_heights)
        push(
            "dataset.mean_height",
            f"La hauteur moyenne d'un arbre parisien tourne autour de "
            f"{mean_h:.0f} m. Étonnamment modeste."
        )

    # Circonférence moyenne.
    if all_circs:
        mean_c = sum(all_circs) / len(all_circs)
        push(
            "dataset.mean_circ",
            f"La circonférence moyenne d'un tronc parisien tourne autour de "
            f"{mean_c:.0f} cm. Un tour de bras suffit. Presque."
        )

    # Comparaison platane vs cumul d'autres top espèces.
    if len(sorted_sk) >= 4:
        top_c = sorted_sk[0][1]
        next3_sum = sum(c for _, c in sorted_sk[1:4])
        if top_c > 0 and next3_sum > 0:
            ratio = top_c / next3_sum
            if abs(ratio - 1.0) > 0.15:
                comparator = "plus" if ratio > 1 else "moins"
                push(
                    "dataset.top_vs_next3",
                    f"L'espèce n°1 à Paris compte {comparator} d'arbres que les "
                    f"places 2, 3 et 4 réunies. Domination notable."
                )

    # --- Fusion finale. ------------------------------------------------------
    intro_ids = [t["id"] for t in intro_tips]
    seen_ids: set[str] = set()
    final_tips: list[dict] = []
    for t in intro_tips + other_tips + dataset_tips:
        if t["id"] in seen_ids:
            raise ValueError(f"id en doublon : {t['id']}")
        seen_ids.add(t["id"])
        # On ne sérialise que les champs utiles côté Kotlin. Le `". "` séparant
        # les phrases est rendu en `\n` à la sortie : le splash Compose les
        # affiche sur des lignes distinctes (cf. `MapOverlays.ColdStartSplash`,
        # `Text(..., maxLines = 4)`). Idempotent — `.replace(". ", ".\n")` est
        # no-op sur un texte déjà splitté. À ne pas faire : utiliser des
        # abréviations type « M. Dupont » ou « cf. … » dans les tips, elles
        # seraient splittées au mauvais endroit.
        out = {
            "id": t["id"],
            "category": t["category"],
            "text": t["text"].replace(". ", ".\n"),
        }
        if t.get("requires"):
            out["requires"] = list(t["requires"])
        final_tips.append(out)

    # Validation : tous les ids de l'intro existent bien dans tips.
    final_ids = {t["id"] for t in final_tips}
    for iid in intro_ids:
        if iid not in final_ids:
            raise ValueError(f"intro réfère un id absent de tips : {iid}")

    payload = {
        "version": 1,
        "intro": intro_ids,
        "tips": final_tips,
    }
    OUT_SPLASH_TIPS.parent.mkdir(parents=True, exist_ok=True)
    with OUT_SPLASH_TIPS.open("w", encoding="utf-8") as f:
        json.dump(payload, f, ensure_ascii=False, separators=(",", ":"))

    print(
        f"[tip ] {len(final_tips)} tips ({len(intro_tips)} intro + "
        f"{len(other_tips)} static + {len(dataset_tips)} dataset)"
    )
    print(f"        → {OUT_SPLASH_TIPS.name} ({OUT_SPLASH_TIPS.stat().st_size // 1024} Ko)")


SCHEMA_SQL = [
    # Schéma identique à celui que Room produit pour `ArbreEntity` —
    # ordre des colonnes, types, nullabilités et nom d'index doivent matcher.
    # genre/espece NOT NULL parce que les rows sans espèce sont filtrées en amont.
    """
    CREATE TABLE IF NOT EXISTS `arbre` (
      `id` INTEGER NOT NULL,
      `genre` TEXT NOT NULL,
      `espece` TEXT NOT NULL,
      `varieteCultivar` TEXT,
      `nomCommun` TEXT,
      `hauteurM` INTEGER,
      `circonferenceCm` INTEGER,
      `remarquable` INTEGER NOT NULL,
      `adresse` TEXT,
      `latitude` REAL NOT NULL,
      `longitude` REAL NOT NULL,
      PRIMARY KEY(`id`)
    )
    """,
    "CREATE INDEX IF NOT EXISTS `index_arbre_latitude_longitude` "
    "ON `arbre` (`latitude`, `longitude`)",
]


class SpeciesIndexCorrupt(Exception):
    """Raised when species-index.json exists but is unreadable."""


def load_existing_species_index(path: Path) -> dict[tuple[str, str], int]:
    """Charge l'index existant pour préserver les int speciesIndex entre runs."""
    if not path.exists():
        return {}
    try:
        with path.open("r", encoding="utf-8") as f:
            entries = json.load(f)
        return {(e["g"], e["e"]): e["i"] for e in entries}
    except (json.JSONDecodeError, KeyError, TypeError) as exc:
        raise SpeciesIndexCorrupt(f"{path.name} illisible : {exc}") from exc


def load_pre_build_state(
    species_index_path: Path,
    species_info_path: Path,
) -> tuple[frozenset[int], dict[int, bool]]:
    """Snapshot pré-build de l'état persisté : sk déjà connus + présence WP par sk.

    Retour : `(sk_set, wp_present_by_sk)`. Les deux fichiers absents (premier
    build, ou clone fraîchement initialisé) → état vide, sans raise. Doit être
    appelé AVANT `write_species_info()` (qui écrase `species-info.json`) et
    AVANT `compute_vernacular_and_pokedex()` (qui écrase `species-index.json`).

    Sémantique du marqueur WP : `wp_present_by_sk[sk] == True` ssi l'entrée
    `species-info.json` portait la clé `"wp"`. La cascade actuelle omet la clé
    quand la page Wikipedia FR n'est pas résolue ; un futur refactor qui
    écrirait `"wp": null` casserait silencieusement le check #1 — un test
    offline est ajouté pour verrouiller cette sémantique.
    """
    sk_set: frozenset[int]
    if species_index_path.exists():
        try:
            with species_index_path.open("r", encoding="utf-8") as f:
                idx_entries = json.load(f)
            sk_set = frozenset(e["i"] for e in idx_entries)
        except (json.JSONDecodeError, KeyError, TypeError):
            sk_set = frozenset()
    else:
        sk_set = frozenset()

    wp_present_by_sk: dict[int, bool] = {}
    if species_info_path.exists():
        try:
            with species_info_path.open("r", encoding="utf-8") as f:
                info_entries = json.load(f)
            for e in info_entries:
                sk = e.get("i")
                if isinstance(sk, int):
                    wp_present_by_sk[sk] = "wp" in e
        except (json.JSONDecodeError, KeyError, TypeError):
            pass

    return sk_set, wp_present_by_sk


def load_pre_build_counts(species_info_path: Path) -> dict[int, int]:
    """`{sk: nombre d'arbres}` du build précédent, depuis `species-info.json`.

    À lire AVANT que `write_species_info` ne réécrase le fichier. Absent ou
    illisible → vide (premier build : rien à comparer).
    """
    try:
        info = json.loads(species_info_path.read_text(encoding="utf-8"))
    except (OSError, json.JSONDecodeError):
        return {}
    return {e["i"]: e.get("stats", {}).get("count", 0) for e in info}


def warn_emptied_species(
    species_index: dict[tuple[str, str], int],
    pre_count_by_sk: dict[int, int],
    count_by_sk: dict[int, int],
) -> list[int]:
    """Signale les espèces qui avaient des arbres au build précédent et n'en ont
    plus aucun. Retourne leurs `sk`, de la plus fournie à la moins fournie.

    Un abattage explique la perte d'un arbre isolé ; au-delà, c'est en général
    la Ville qui a renommé le taxon (`x Cupressocyparis` → `x Hesperotropsis`),
    et les captures existantes pointent alors sur une espèce vide. Les espèces
    apparues dans ce build qui partagent le genre ou l'épithète sont proposées
    comme candidates à l'alias. Une espèce déjà redirigée par `SPECIES_FIXUPS`
    est vide à dessein : elle n'est pas signalée.
    """
    pair_by_sk = {sk: pair for pair, sk in species_index.items()}
    emptied = sorted(
        (sk for sk, c in pre_count_by_sk.items()
         if c > 0 and count_by_sk.get(sk, 0) == 0
         and sk in pair_by_sk and pair_by_sk[sk] not in SPECIES_FIXUPS),
        key=lambda sk: (-pre_count_by_sk[sk], sk),
    )
    if not emptied:
        return []
    appeared = [
        sk for sk, c in count_by_sk.items()
        if c > 0 and pre_count_by_sk.get(sk, 0) == 0
    ]
    print(
        f"[warn] {len(emptied)} espèce(s) tombée(s) à 0 arbre depuis le build "
        f"précédent. Taxon renommé par la Ville → alias dans `SPECIES_FIXUPS` :"
    )
    for sk in emptied:
        genre, espece = pair_by_sk[sk]
        candidates = [
            f"{g} {e} ({count_by_sk[other]})"
            for other in appeared
            for g, e in [pair_by_sk[other]]
            if g == genre or (e == espece and not is_unknown_species(g, e))
        ]
        hint = f" → peut-être {', '.join(candidates)}" if candidates else ""
        print(f"         - {genre} {espece} (sk {sk}, "
              f"{pre_count_by_sk[sk]} avant){hint}")
    return emptied


def verify_species_invariants(
    pre_sk_set: frozenset[int],
    pre_wp_present_by_sk: dict[int, bool],
    entries: list[dict],
    count_by_sk: dict[int, int],
    non_specifie_count: int,
    construit_high_count: list[tuple[str, str, int]],
    cache_dir: Path = WIKIDATA_CACHE_DIR,
    genre_info: list[dict] | None = None,
) -> None:
    """Vérifie 7 invariants post-build.

    Raise sur les régressions structurelles, warn (stderr) sur les signaux
    éditoriaux. À appeler APRÈS `compute_vernacular_and_pokedex()`. Note : si
    un raise tombe ici, le `species-index.json` dégradé est déjà persisté sur
    disque ; `git diff` révèle le delta et le prochain run est idempotent.
    Acceptable trade-off pour un sprint de hardening — déplacer l'écriture
    finale après les checks demanderait un refactor invasif.

    Invariants :
    1. **raise** si un `sk` connu pré-build a disparu du nouvel index, ou si une
       fusion (`to`) ne mène pas directement à une espèce retenue.
    2. **raise** si une espèce avec count > 100 a perdu sa page WP entre 2
       builds (cache `.wikidata-cache/{sk}.json` actuellement `miss=True` ou
       sans `wp` non vide, alors que `pre_wp_present_by_sk[sk] == True`).
    3. **raise** si une entrée `(Non spécifié, *)` reçoit des arbres (count > 0).
       Les zombies count=0 sont acceptés (rétrocompat captures users). Le
       compteur CSV brut `non_specifie_count` (~811) reflète le volume du
       dataset OpenData avant filtrage et n'est pas un signal d'invariant.
    4. **raise** si les `nv` finaux ne sont pas uniques. Regroupé ici avec
       les autres invariants post-build pour débloquer le test des collisions
       résiduelles.
    5. **raise** si un `nv` est redondant `{g} {e} ({g} {e})` — typique d'une
       désambiguation appliquée à un binôme que la cascade renvoyait déjà tel
       quel (15 cas observés historiquement, ex. « Aria edulis (Aria edulis) »).
    6. **warn** liste explicite des espèces tombées sur la branche `construit`
       avec count > 1000 (candidats `VERNACULAR_OVERRIDES` à arbitrer).
    7. **raise** si deux genres ont le même nom FR dans `genre-info.json`.
       Garde-fou contre une typo dans `GENRE_FR` (ex. `Sorbus` et `Aria` tous
       deux mappés vers « Alisier »). Casserait le routing fiche genre côté UI.
       Skipped si `genre_info` est `None` (rétrocompat tests qui n'invoquent
       que la cascade nv).
    """
    # 1. sk disparu.
    new_sk_set = frozenset(e["i"] for e in entries)
    disappeared = pre_sk_set - new_sk_set
    fusionnees = {e["i"]: e["to"] for e in entries if "to" in e}
    mauvaises = [sk for sk, to in fusionnees.items()
                 if to not in new_sk_set or to in fusionnees or count_by_sk.get(sk, 0)]
    if mauvaises:
        raise AssertionError(
            f"fusions incohérentes (cible inconnue ou elle-même fusionnée, ou "
            f"espèce fusionnée qui a encore des arbres) : {mauvaises}")
    if disappeared:
        sample = sorted(disappeared)[:10]
        raise AssertionError(
            f"sk disparus entre 2 builds : {sample}{'...' if len(disappeared) > 10 else ''} "
            f"({len(disappeared)} au total). Casse les captures Room existantes — "
            f"restaurer species-index.json depuis git, ou supprimer la DB asset "
            f"explicitement pour repartir de zéro."
        )

    # 2. WP perdue sur espèce > 100 captures.
    sk_to_entry = {e["i"]: e for e in entries}
    wp_loss_high_count: list[tuple[int, str, str, int]] = []
    for sk, was_present in pre_wp_present_by_sk.items():
        if not was_present:
            continue
        sk_count = count_by_sk.get(sk, 0)
        if sk_count <= 100:
            continue
        cache_path = cache_dir / f"{sk}.json"
        wp_now: str | None = None
        if cache_path.exists():
            try:
                with cache_path.open("r", encoding="utf-8") as f:
                    cached = json.load(f)
                if not cached.get("miss"):
                    wp_now = cached.get("wp") or None
            except (json.JSONDecodeError, OSError):
                wp_now = None
        if not wp_now:
            entry = sk_to_entry.get(sk, {})
            wp_loss_high_count.append((
                sk,
                entry.get("g", "?"),
                entry.get("e", "?"),
                sk_count,
            ))
    if wp_loss_high_count:
        sample = wp_loss_high_count[:5]
        raise AssertionError(
            f"page Wikipedia FR perdue pour {len(wp_loss_high_count)} espèce(s) "
            f"avec count > 100 : {sample}. Investiguer le cache "
            f"`.wikidata-cache/` (rename article ? page supprimée ?) ; ne pas "
            f"livrer cet asset, ces espèces ne s'afficheraient plus en fiche."
        )

    # 3. Le drop initial tient : aucune entrée 'Non spécifié' ne reçoit des arbres
    #    (count > 0). Les entrées zombies `(Non spécifié, *)` count=0 sont
    #    volontairement préservées dans le species-index pour la rétrocompat
    #    des captures users (sks stables entre runs). Le compteur CSV brut
    #    `non_specifie_count` (~811) reflète juste le volume du dataset
    #    OpenData avant filtrage et n'est pas un signal fiable.
    non_specifie_active = [
        e for e in entries
        if e["g"] == "Non spécifié" and count_by_sk.get(e["i"], 0) > 0
    ]
    if non_specifie_active:
        sample = [(e["i"], e["e"], count_by_sk.get(e["i"], 0))
                  for e in non_specifie_active[:5]]
        raise AssertionError(
            f"{len(non_specifie_active)} entrée(s) 'Non spécifié' active(s) "
            f"(count > 0) dans le species-index : {sample}"
            f"{'...' if len(non_specifie_active) > 5 else ''}. Le drop dur "
            f"initial régresse — vérifier le filtre "
            f"`if genre == \"Non spécifié\"` dans le pipeline d'ingestion."
        )

    # 4. Unicité nv finale.
    nvs = [e["nv"] for e in entries]
    if len(set(nvs)) != len(nvs):
        from collections import Counter as _C
        dup = [k for k, c in _C(nvs).items() if c > 1]
        raise AssertionError(
            f"nv non-unique après désambiguation : {dup[:5]}"
            f"{'...' if len(dup) > 5 else ''} ({len(dup)} collisions résiduelles). "
            f"Bug dans `disambiguate_vernaculars` ou collision binôme latin."
        )

    # 5. Redondance `{g} {e} ({g} {e})` : typique d'une désambiguation
    # appliquée à un binôme que la cascade avait déjà choisi tel quel.
    redundant: list[tuple[int, str]] = [
        (e["i"], e["nv"]) for e in entries if NV_REDUNDANT_RE.match(e.get("nv") or "")
    ]
    if redundant:
        sample = redundant[:5]
        raise AssertionError(
            f"vernaculaires redondants `{{g}} {{e}} ({{g}} {{e}})` : {sample}"
            f"{'...' if len(redundant) > 5 else ''} ({len(redundant)} cas). "
            f"Filtrer en amont la cascade (`_is_binomial_like`) ou ajouter un "
            f"override dans `VERNACULAR_OVERRIDES`."
        )

    # 6. Warn fallback construit > 1000 captures.
    if construit_high_count:
        print(
            f"[warn] {len(construit_high_count)} espèce(s) > 1000 captures "
            f"sans nv Wikidata/Wikipedia (candidats VERNACULAR_OVERRIDES) :",
            file=sys.stderr,
        )
        for genre, espece, c in construit_high_count[:20]:
            print(f"       - {genre} {espece} ({c} captures)", file=sys.stderr)
        if len(construit_high_count) > 20:
            print(f"       ... +{len(construit_high_count) - 20}", file=sys.stderr)

    # 7. Unicité des `fr` de genres. Le rendu fiche genre repose sur le
    # `fr` comme titre humain ; deux genres avec le même `fr` rendraient les
    # fiches indistinguables. Genres sans `fr` sont autorisés (fallback latin).
    if genre_info is not None:
        fr_to_genres: dict[str, list[str]] = defaultdict(list)
        for g in genre_info:
            fr = g.get("fr")
            if fr:
                fr_to_genres[fr].append(g["g"])
        collisions = {fr: gs for fr, gs in fr_to_genres.items() if len(gs) > 1}
        if collisions:
            sample = list(collisions.items())[:5]
            raise AssertionError(
                f"Noms FR de genres collidents dans genre-info.json : {sample}"
                f"{'...' if len(collisions) > 5 else ''} ({len(collisions)} cas). "
                f"Distinguer les libellés dans `GENRE_FR` "
                f"(ex. `Sorbus`='Sorbier' vs `Aria`='Alisier')."
            )


FICHIERS_CLASSEMENT = ("species-index.json", "species-info.json", "arr-species.json")


def lire_classement(assets_dir: Path) -> dict | None:
    """Classement porté par les assets d'un dossier, ou `None` s'ils manquent.

    C'est tout ce dont les badges dépendent dans le dataset : rang des espèces,
    espèces à 1..5 arbres, arbres remarquables par arrondissement (les genres se
    déduisent des rangs, le genre d'un `sk` ne changeant jamais). Lu côté app
    par `Classement.kt`.
    """
    chemins = [assets_dir / n for n in FICHIERS_CLASSEMENT]
    if not all(c.exists() for c in chemins):
        return None
    index, info, arr = (json.loads(c.read_text(encoding="utf-8")) for c in chemins)
    classees = sorted((e for e in index if e.get("n") and not e.get("u")),
                      key=lambda e: e["n"])
    rares: dict[str, list[int]] = defaultdict(list)
    for e in sorted(info, key=lambda e: e["i"]):
        if 1 <= e["stats"]["count"] <= 5:
            rares[str(e["stats"]["count"])].append(e["i"])
    return {
        "rangs": [e["i"] for e in classees],
        "rares": dict(sorted(rares.items())),
        # Avant la v1.4.0, `arr-species.json` ne portait pas les ids d'arbres.
        "remarquables": {
            slug: sorted(a["remarquable_ids"]) for slug, a in arr.items()
            if isinstance(a, dict) and a.get("remarquable_ids")
        },
    }


def lire_classement_commite(assets_dir: Path) -> dict | None:
    """Classement des assets au dernier commit, ou du disque hors dépôt git.

    Le disque peut porter un build raté ou jamais commité : l'archiver
    rendrait des badges plus faciles pour toujours.
    """
    with tempfile.TemporaryDirectory() as tmp:
        for nom in FICHIERS_CLASSEMENT:
            try:
                contenu = subprocess.run(
                    ["git", "show", f"HEAD:./{nom}"],
                    cwd=assets_dir, capture_output=True, check=True).stdout
            except (OSError, subprocess.CalledProcessError):
                print("[warn] classement commité illisible, lu sur le disque",
                      file=sys.stderr)
                return lire_classement(assets_dir)
            (Path(tmp) / nom).write_bytes(contenu)
        return lire_classement(Path(tmp))


def _ecrire_classements(passes: list[dict], path: Path) -> None:
    # Une ligne par version : un ajout se lit dans le diff git.
    lignes = ",\n".join(
        json.dumps(p, ensure_ascii=False, separators=(",", ":")) for p in passes)
    path.write_text(f"[\n{lignes}\n]\n" if passes else "[]\n", encoding="utf-8")


def archiver_classement(classement: dict | None, version: str, path: Path) -> None:
    """Ajoute un classement à l'archive, sauf s'il y est déjà.

    Un badge est accordé s'il est mérité avec le classement courant ou avec un
    classement archivé : ne jamais retirer une version publiée de ce fichier.
    Une entrée sans `fin` est encore ouverte ; `clore_classements.py` la ferme à
    la release. Un classement qui revient après sa `fin` est archivé à nouveau.
    """
    passes = json.loads(path.read_text(encoding="utf-8")) if path.exists() else []
    connu = any({k: v for k, v in p.items() if k != "version"} == classement
                for p in passes)
    if classement is None or connu:
        return
    _ecrire_classements([*passes, {"version": version, **classement}], path)


def retirer_classement_courant(courant: dict | None, version: str, path: Path) -> None:
    """Annule l'archivage `version` si le build n'a finalement rien changé."""
    passes = json.loads(path.read_text(encoding="utf-8")) if path.exists() else []
    gardes = [p for p in passes if p != {"version": version, **(courant or {})}]
    if len(gardes) != len(passes):
        _ecrire_classements(gardes, path)


def build(csv_path: Path, db_path: Path, geojson_path: Path) -> None:
    # Garde-fou : regénérer la DB sans species-index réindexerait à zéro et
    # casserait les captures Room déjà stockées chez l'utilisateur (qui
    # réfèrent les espèces par leur int). Si l'index manque ou est illisible
    # alors qu'une DB asset existe, c'est probablement un mauvais clone ou un
    # conflit — mieux vaut crash que silently break.
    db_exists = db_path.exists()
    index_missing = not OUT_SPECIES_INDEX.exists()
    try:
        species_index = load_existing_species_index(OUT_SPECIES_INDEX)
    except SpeciesIndexCorrupt as exc:
        if db_exists:
            print(
                f"[err] {exc}\n"
                f"      {db_path.name} existe — regénérer les indices casserait\n"
                f"      les captures déjà stockées en Room. Restaurer\n"
                f"      {OUT_SPECIES_INDEX.name} depuis git, ou supprimer\n"
                f"      {db_path.name} explicitement pour repartir de zéro.",
                file=sys.stderr,
            )
            sys.exit(1)
        print(f"[warn] {exc} — repart de zéro (pas de DB existante)")
        species_index = {}
    if index_missing and db_exists:
        print(
            f"[err] {OUT_SPECIES_INDEX.name} absent mais {db_path.name} existe.\n"
            f"      Regénérer les indices casserait les captures déjà stockées\n"
            f"      en Room. Restaurer {OUT_SPECIES_INDEX.name} depuis git, ou\n"
            f"      supprimer {db_path.name} explicitement pour repartir de zéro.",
            file=sys.stderr,
        )
        sys.exit(1)

    # Snapshot pré-build : doit être lu AVANT que `write_species_info` et
    # `compute_vernacular_and_pokedex` ne réécrasent les fichiers d'assets.
    # Comparé en fin de pipeline par `verify_species_invariants`.
    pre_sk_set, pre_wp_present_by_sk = load_pre_build_state(
        OUT_SPECIES_INDEX, OUT_SPECIES_INFO,
    )

    # Archivé avant la première écriture : un build interrompu ne doit pas
    # perdre le classement sortant. Annulé en fin de build s'il n'a pas changé.
    version_sortante = f"avant le build du {time.strftime('%Y-%m-%d %H:%M')}"
    archiver_classement(
        lire_classement_commite(ASSETS_DIR), version_sortante, OUT_CLASSEMENTS_PASSES)
    pre_count_by_sk = load_pre_build_counts(OUT_SPECIES_INFO)

    if db_path.exists():
        db_path.unlink()
    db_path.parent.mkdir(parents=True, exist_ok=True)
    geojson_path.parent.mkdir(parents=True, exist_ok=True)

    next_index = (max(species_index.values()) + 1) if species_index else 0
    if species_index:
        print(f"[idx ] {len(species_index)} espèces déjà indexées (next={next_index})")

    print(f"[db  ] création {db_path}")
    con = sqlite3.connect(db_path)
    cur = con.cursor()
    cur.execute("PRAGMA journal_mode=OFF")
    cur.execute("PRAGMA synchronous=OFF")
    # Room lit `PRAGMA user_version` pour décider du chemin de migration.
    # L'asset ship en v1 (table `arbre` seule) ; MIGRATION_1_2 côté Kotlin
    # ajoute la table `capture` à la 1re ouverture. Sans ce pragma, Room voit
    # v0 sans migration 0→2 et tombe en `fallbackToDestructiveMigration`,
    # qui re-copie l'asset à v0 → boucle, table `capture` jamais créée.
    cur.execute("PRAGMA user_version = 1")
    for stmt in SCHEMA_SQL:
        cur.execute(stmt)

    inserted = 0
    skipped = 0
    skipped_genre_empty = 0
    non_specifie_count = 0
    normalized_empty_espece = 0
    normalized_n_sp = 0
    fixups_applied = 0
    ids_remarquables: set[int] = set()
    seen_ids: set[int] = set()

    # Agrégats par espèce, pour species-info.json (médianes + top arr).
    heights_by_sk: dict[int, list[int]] = defaultdict(list)
    circs_by_sk: dict[int, list[int]] = defaultdict(list)
    arr_by_sk: dict[int, dict[str, int]] = defaultdict(lambda: defaultdict(int))
    count_by_sk: dict[int, int] = defaultdict(int)
    arr_total: dict[str, int] = defaultdict(int)
    # arr-species.json : par ArrKey (slug) on collecte les ids des arbres
    # **remarquables** (dénominateur badge « Familier du Xe » — comparaison
    # directe d'ids d'arbres, sans propagation espèce) et le centroïde moyen
    # de l'arr (utilisé par S3 pour le fly-to depuis la Recherche universelle).
    # `arr_species` reste local pour la validation `keysWithRemarquables` et
    # la vérification de complétude des 22 slugs ; il n'est plus émis dans
    # l'asset depuis que `Familier d'arrondissement` raisonne en ids d'arbres.
    arr_species: dict[str, set[int]] = defaultdict(set)
    arr_remarquable_ids: dict[str, set[int]] = defaultdict(set)
    arr_lon_sum: dict[str, float] = defaultdict(float)
    arr_lat_sum: dict[str, float] = defaultdict(float)
    arr_count: dict[str, int] = defaultdict(int)
    # Pour species-index.json : on retient le nom commun (`libellefrancais`)
    # le plus fréquent par espèce. Le CSV en colle plusieurs variantes ("Tilleul
    # à grandes feuilles" / "Tilleul" / "" / null) sur des arbres de la même
    # espèce, donc on prend la mode statistique. Les écrans Arboretum (liste
    # et Pokédex) affichent ce nom plutôt que le binomial scientifique.
    nom_commun_by_sk: dict[int, dict[str, int]] = defaultdict(lambda: defaultdict(int))

    # GeoJSON streamé : on écrit l'enveloppe à la main pour éviter de garder
    # 217k features en RAM avant un dump unique.
    print(f"[geo ] création {geojson_path}")
    with geojson_path.open("w", encoding="utf-8") as gj:
        gj.write('{"type":"FeatureCollection","features":[')
        first_feature = True

        # utf-8-sig : OpenData Paris exporte un BOM en tête de fichier.
        with csv_path.open("r", encoding="utf-8-sig", newline="") as f:
            reader = csv.DictReader(f, delimiter=";")
            cur.execute("BEGIN")
            for row in reader:
                try:
                    id_ = int(row["idbase"])
                except (KeyError, ValueError, TypeError):
                    skipped += 1
                    continue
                if id_ in seen_ids:
                    skipped += 1
                    continue
                geo = parse_geo(row.get("geo_point_2d", ""))
                if geo is None:
                    skipped += 1
                    continue
                lat, lon = geo

                genre = to_str_or_none(row.get("genre", ""))
                if genre is None:
                    skipped_genre_empty += 1
                    continue
                if genre == "Non spécifié":
                    non_specifie_count += 1
                    continue

                # Espece vide / "n. sp." → forme canonique "sp." (taggée
                # unknownSpecies à l'écriture). Récupère ~4813 rows que
                # to_str_or_none filtrait silencieusement avant + collapse les
                # "n. sp." vers le bucket "sp." du même genre.
                espece_raw = to_str_or_none(row.get("espece", ""))
                if espece_raw is None:
                    espece = "sp."
                    normalized_empty_espece += 1
                elif espece_raw.lower() == "n. sp.":
                    espece = "sp."
                    normalized_n_sp += 1
                else:
                    espece = espece_raw

                # SPECIES_FIXUPS appliqué AVANT lookup species_index : la
                # coquille est rebindée vers la canonique, dont le `sk` est
                # réutilisé (ou attribué neuf si elle n'existait pas encore).
                fixed = apply_species_fixups(genre, espece)
                if fixed != (genre, espece):
                    fixups_applied += 1
                genre, espece = fixed

                seen_ids.add(id_)

                key = (genre, espece)
                sk = species_index.get(key)
                if sk is None:
                    sk = next_index
                    species_index[key] = sk
                    next_index += 1

                variete = to_str_or_none(row.get("varieteoucultivar", ""))
                nom_commun = to_str_or_none(row.get("libellefrancais", ""))
                hauteur = plausible(to_int_or_none(row.get("hauteurenm", "")), MAX_HAUTEUR_M)
                circonference = plausible(
                    to_int_or_none(row.get("circonferenceencm", "")), MAX_CIRCONFERENCE_CM)
                remarquable = (
                    1 if (row.get("remarquable", "") or "").strip().upper() == "OUI" else 0
                )
                if remarquable:
                    ids_remarquables.add(id_)
                adresse = build_address(
                    row.get("complementadresse", ""),
                    row.get("adresse", ""),
                    row.get("arrondissement", ""),
                )

                cur.execute(
                    "INSERT INTO arbre VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                    (
                        id_, genre, espece, variete, nom_commun,
                        hauteur, circonference, remarquable, adresse, lat, lon,
                    ),
                )

                count_by_sk[sk] += 1
                if hauteur is not None:
                    heights_by_sk[sk].append(hauteur)
                if circonference is not None:
                    circs_by_sk[sk].append(circonference)
                if nom_commun is not None:
                    nom_commun_by_sk[sk][nom_commun] += 1
                arr_norm = normalize_arr(row.get("arrondissement", ""))
                if arr_norm:
                    arr_by_sk[sk][arr_norm] += 1
                    arr_total[arr_norm] += 1
                arr_slug = arr_key_slug(adresse)
                if arr_slug:
                    arr_species[arr_slug].add(sk)
                    if remarquable:
                        arr_remarquable_ids[arr_slug].add(id_)
                    arr_lon_sum[arr_slug] += lon
                    arr_lat_sum[arr_slug] += lat
                    arr_count[arr_slug] += 1

                feature = {
                    "type": "Feature",
                    "geometry": {"type": "Point", "coordinates": _geojson_coords(lon, lat)},
                    "properties": {
                        "id": id_,
                        "remarquable": bool(remarquable),
                        "sk": sk,
                    },
                }
                if not first_feature:
                    gj.write(",")
                gj.write(json.dumps(feature, ensure_ascii=False, separators=(",", ":")))
                first_feature = False

                inserted += 1
                if inserted % 50_000 == 0:
                    print(f"[ins ] {inserted} arbres insérés...")
            con.commit()

        gj.write("]}")
    remarquables = len(ids_remarquables)

    cur.execute("VACUUM")
    con.close()

    # Empreinte de la DB : l'app la compare à celle de la base installée pour
    # savoir s'il faut resynchroniser la table `arbre` (cf. DatasetSync.kt).
    OUT_DATASET_VERSION.write_text(
        hashlib.sha256(db_path.read_bytes()).hexdigest() + "\n", encoding="utf-8",
    )

    # dataset-stats.json : `totalEspecesIdentifiees` exclut les zombies (count
    # = 0 post-fixup) et les `u: true`. ROADMAP « X / ~800 » du compteur
    # Arboretum principal.
    identified_count = sum(
        1 for (g, e), sk in species_index.items()
        if count_by_sk.get(sk, 0) > 0 and not is_unknown_species(g, e)
    )
    stats = {
        "totalArbres": inserted,
        "totalEspeces": len(species_index),
        "totalEspecesIdentifiees": identified_count,
        "totalRemarquables": remarquables,
    }
    with OUT_DATASET_STATS.open("w", encoding="utf-8") as f:
        json.dump(stats, f, ensure_ascii=False, indent=2)

    write_arr_species(
        dict(arr_species),
        dict(arr_remarquable_ids),
        dict(arr_lon_sum),
        dict(arr_lat_sum),
        dict(arr_count),
        seen_ids,
    )

    essences_records = fetch_essences()
    # Import paresseux : pymupdf est une dépendance build-time seulement, et
    # `build_report.py` importe ce module sans l'avoir. Échec dur clair si absent.
    import essence_pdf
    extras_by_pdf_id = essence_pdf.extract_all(essences_records)
    # Complète les 6 fiches à PDF rasterisé (texte non extractible) depuis la
    # transcription manuelle versionnée. Muté AVANT _merge_pdf_extras et le
    # sidecar : species-info.json ET la préviz voient les champs complétés.
    essence_pdf.apply_essence_overrides(extras_by_pdf_id)
    essences_index = _build_essences_index(essences_records)
    _merge_pdf_extras(essences_index, extras_by_pdf_id)
    corriger_coquilles(essences_index)
    matched = sum(1 for k in essences_index if k in species_index)
    print(
        f"[ess ] {len(essences_index)} taxons distincts dans le dataset, "
        f"{matched} matchent une espèce du species-index"
    )
    # S9 — photos officielles des fiches de la Ville, depuis les PDF déjà cachés
    # par `extract_all`. S10 — cascade Wikidata P18 / iNaturalist pour les espèces
    # identifiées qui n'en ont pas (trous), sauf les noms fusionnés. Réseau au 1er run, offline ensuite (cache +
    # ledger).
    import species_photos_cascade
    officielles = _extraire_photos_officielles(essences_index, species_index)
    covered_sks = {sk for sk, o in officielles.items() if o["photos"]}
    covered_sks |= {sk for taxon, sk in species_index.items()
                    if espece_retenue(*taxon) != taxon}
    offline = hors_ligne()
    wikidata_resolution = resoudre_wikidata(species_index)
    fallback_photos = species_photos_cascade.resolve_fallback_photos(
        species_index, covered_sks, offline=offline)
    photo_results = _write_species_photos(officielles, fallback_photos=fallback_photos)
    _write_essence_extras_trace(
        essences_records, essences_index, extras_by_pdf_id, species_index,
        photo_results)

    # Avant toute réécriture des effectifs : si le build échoue plus loin, le
    # lancement suivant comparerait les nouveaux effectifs à eux-mêmes.
    warn_emptied_species(species_index, pre_count_by_sk, count_by_sk)

    write_species_info(species_index, count_by_sk, heights_by_sk, circs_by_sk,
                       arr_by_sk, arr_total, total_arbres=inserted,
                       essences=essences_index, wikidata_resolution=wikidata_resolution)

    # species-index.json écrit ICI (post write_species_info) : la cascade nv
    # consomme les caches Wikidata fraîchement peuplés (`vernacularNames`,
    # `wp`). Migration incrémentale des caches pré-Sprint-2 incluse.
    entries, vernacular_counters, construit_high_count = compute_vernacular_and_pokedex(
        species_index=species_index,
        nom_commun_by_sk=nom_commun_by_sk,
        count_by_sk=count_by_sk,
    )
    print(
        f"[vrn ] {vernacular_counters['nv_via_overrides']} overrides, "
        f"{vernacular_counters['nv_via_p1843']} P1843, "
        f"{vernacular_counters['nv_via_frtitle']} frTitle, "
        f"{vernacular_counters['nv_via_redirect']} redirects, "
        f"{vernacular_counters['nv_via_summary_extract']} summary, "
        f"{vernacular_counters['nv_via_genre_fr']} GENRE_FR, "
        f"{vernacular_counters['nv_via_construit_nc_unique']} nc_unique, "
        f"{vernacular_counters['nv_via_construit_nc_disamb']} nc_disamb, "
        f"{vernacular_counters['nv_via_construit_binom']} binom "
        f"({vernacular_counters['nv_disambiguations']} désamb) "
        f"→ {vernacular_counters['pokedex_count']} #N Pokédex"
    )

    # Crédits photo par image (racine, hors APK) : re-lit le manifest S9/S10 et
    # résout les noms affichés depuis les `entries` post-cascade nv.
    write_credits_md(entries)

    # 1 article Wikipedia FR par genre, agrégats stats Paris (médianes
    # hauteur/circonférence, proportion dataset, top arr sur-représentés ;
    # aligné `_build_species_entry`). Lit `entries` post-cascade nv pour
    # récupérer les libellés `nv` finaux dans `topSpecies`. À placer AVANT
    # verify pour nourrir l'invariant #7 (unicité des `fr`).
    genre_info = compute_genre_info(
        entries,
        count_by_sk,
        arr_by_sk,
        heights_by_sk=heights_by_sk,
        circs_by_sk=circs_by_sk,
        arr_total=arr_total,
        total_arbres=inserted,
    )
    write_genre_info(genre_info)

    # Sanity checks : invariants post-build (sk préservés, WP non perdue,
    # `Non spécifié` sous seuil, nv unique, fr de genres uniques). Warns sur
    # les candidats overrides.
    verify_species_invariants(
        pre_sk_set=pre_sk_set,
        pre_wp_present_by_sk=pre_wp_present_by_sk,
        entries=entries,
        count_by_sk=count_by_sk,
        non_specifie_count=non_specifie_count,
        construit_high_count=construit_high_count,
        genre_info=genre_info,
    )

    remarquables_records = fetch_remarquables()
    write_remarquables_info(
        remarquables_records, ids_in_csv=seen_ids, ids_remarquables=ids_remarquables)

    write_splash_tips(
        species_index=species_index,
        count_by_sk=count_by_sk,
        heights_by_sk=heights_by_sk,
        circs_by_sk=circs_by_sk,
        arr_by_sk=arr_by_sk,
        arr_total=arr_total,
        total_arbres=inserted,
        total_remarquables=remarquables,
        nom_commun_by_sk=nom_commun_by_sk,
        genre_info=genre_info,
        nv_by_sk={e["i"]: e["nv"] for e in entries},
    )

    retirer_classement_courant(
        lire_classement(ASSETS_DIR), version_sortante, OUT_CLASSEMENTS_PASSES)

    variantes.ecrire_variantes(ASSETS_DIR, csv_path)

    db_mb = db_path.stat().st_size // 1_000_000
    gj_mb = geojson_path.stat().st_size // 1_000_000
    print(
        f"[done] {inserted} arbres "
        f"({skipped_genre_empty} genre vide, "
        f"{non_specifie_count} 'Non spécifié' filtrés, "
        f"{normalized_empty_espece} espèces vides → sp., "
        f"{normalized_n_sp} 'n. sp.' → sp., "
        f"{fixups_applied} fixups appliqués, "
        f"{skipped} autres ignorés)"
    )
    print(f"       → {db_path.name} ({db_mb} Mo)")
    print(f"       → {geojson_path.name} ({gj_mb} Mo)")
    print(f"       → {OUT_SPECIES_INDEX.name} ({len(species_index)} espèces)")
    print(f"       → {OUT_DATASET_STATS.name} ({remarquables} remarquables)")
    print(f"       → {OUT_REMARQUABLES_INFO.name}")
    print(f"       → {OUT_GENRE_INFO.name}")
    print(f"       → {OUT_SPLASH_TIPS.name}")
    print(f"       → {OUT_ARR_SPECIES.name}")


def main() -> int:
    download(CSV_URL, RAW_CSV)
    build(RAW_CSV, OUT_DB, OUT_GEOJSON)
    return 0


if __name__ == "__main__":
    sys.exit(main())

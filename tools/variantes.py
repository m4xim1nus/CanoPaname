#!/usr/bin/env python3
"""Génère `variantes.json` : ce qu'il faut savoir pour proposer les variantes
d'une espèce (en fleur, en fruits, couleurs d'automne, nu, bébé, géant).

    python3 tools/variantes.py

Lancé à la fin de `build_dataset.py`. Seul, il part des assets déjà générés et du
CSV en cache : ni réseau ni dépendance. Format :

    {"feuillage": {"c": [sk…], "m": [sk…], "p": [sk…]},
     "bebes":  {"sks": [sk…], "ids": [id…]},
     "geants": {"sks": [sk…], "ids": [id…]}}

- `feuillage` : caduc (jaunit puis se dénude), marcescent (jaunit, garde ses
  feuilles mortes), persistant ou semi-persistant. Une espèce absente = inconnu.
- `ids` : arbres jugés bébé ou géant, remarquables compris, triés.
- `sks` : espèces où un arbre ORDINAIRE l'est. Un géant qui n'existe que parmi les
  remarquables ne crée pas de case : la carte ne pourrait pas y mener sans trahir
  un remarquable pas encore trouvé.

Les calendriers de floraison et de fruits restent dans `species-info.json`.
"""
from __future__ import annotations

import csv
import json
import sqlite3
import statistics
import sys
from collections import defaultdict
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ASSETS_DIR = ROOT / "app" / "src" / "main" / "assets"
RAW_CSV = Path(__file__).resolve().parent / "les-arbres.csv"
SORTIE = "variantes.json"

# Un tronc de 25 cm de tour (8 cm de diamètre) : la taille d'un arbre livré par la
# pépinière. Le stade de la Ville écarte les vieux arbustes au tronc fin ; vide,
# il s'agit presque toujours d'une plantation récente.
BEBE_MAX_CIRC_CM = 25
BEBE_STADES = {"", "Jeune (arbre)"}

# Deux fois plus gros que ses semblables, ou gros tout court.
GEANT_MIN_CIRC_CM = 150
GEANT_RATIO_MEDIANE = 2
GEANT_ABSOLU_CIRC_CM = 300

MODALITES = {
    "Caduc": "c",
    "Marcescent": "m",
    "Persistant": "p",
    "Persitant": "p",  # coquille de la source
    "Semi-persistant": "p",
}

# Genres sans aucune fiche de la Ville. Éditorial ; un genre mélangé ou douteux
# n'y est pas (Viburnum, Photinia, Nothofagus…) : ses espèces restent inconnues.
GENRES_CADUCS = {
    "Alangium", "Aralia", "Asimina", "Caragana", "Chaenomeles", "Chimonanthus",
    "Cladrastis", "Cornus", "Cotinus", "Cydonia", "Ehretia", "Euscaphis",
    "Exochorda", "Firmiana", "Fontanesia", "Frangula", "Halesia", "Hamamelis",
    "Hemiptelea", "Heptacodium", "Hippophae", "Hovenia", "Idesia", "Kalopanax",
    "Laburnum", "Maackia", "Mespilus", "Paliurus", "Parrotiopsis", "Phellodendron",
    "Platycarya", "Poliothyrsis", "Poncirus", "Pseudocydonia", "Ptelea",
    "Pteroceltis", "Pterostyrax", "Punica", "Rhus", "Sapindus", "Sassafras",
    "Staphylea", "Stewartia", "Styrax", "Syringa", "Taxodium", "Tetradium",
    "Toxicodendron", "Vitex", "Wisteria", "x Chitalpa", "x Crataemespilus",
    "x Sorbopyrus",
}
GENRES_PERSISTANTS = {
    "Acacia", "Acca", "Araucaria", "Brahea", "Butia", "Buxus", "Callistemon",
    "Calocedrus", "Castanopsis", "Cephalotaxus", "Ceratonia", "Chamaecyparis",
    "Chamaerops", "Cinnamomum", "Cordyline", "Cryptomeria", "Cunninghamia",
    "Daphniphyllum", "Garrya", "Hesperocyparis", "Jubaea", "Keteleeria", "Laurus",
    "Lithocarpus", "Luma", "Osmanthus", "Phillyrea", "Phoenix", "Pittosporum",
    "Platycladus", "Podocarpus", "Pseudotsuga", "Sabal", "Taiwania", "Thuja",
    "Thujopsis", "Torreya", "Tsuga", "Umbellularia", "Washingtonia", "Wollemia",
    "x Cupressocyparis",
}

# Espèces qui ne suivent pas leur genre, et genres mélangés détaillés. `None` = ne
# rien déduire.
ESPECES: dict[tuple[str, str], str | None] = {
    ("Acer", "coriaceifolium"): "p",
    ("Acer", "oblongum"): "p",
    ("Acer", "obtusifolium"): "p",
    ("Acer", "sempervirens"): "p",
    ("Acer", "x coriaceum"): "p",
    ("Cornus", "capitata"): "p",
    ("Diospyros", "duclouxii"): None,
    ("Elaeagnus", "angustifolia"): "c",
    ("Elaeagnus", "umbellata"): "c",
    ("Ficus", "benjamina"): "p",
    ("Prunus", "laurocerasus"): "p",
    ("Prunus", "lusitanica"): "p",
    ("Prunus", "lusitanica subsp.azorica"): "p",
    ("Ulmus", "parvifolia"): "p",
    **{("Magnolia", e): "p" for e in ("delavayi", "virginiana")},
    **{("Magnolia", e): "c" for e in (
        "acuminata", "acuminata subsp. subcordata", "denudata", "hypoleuca",
        "liliiflora", "macrophylla", "officinalis", "sieboldii", "sprengeri",
        "stellata", "tripetala", "x brooklynensis", "x loebneri", "x proctoriana",
        "x soulangeana")},
    **{("Quercus", e): "p" for e in (
        "alnifolia", "berberidifolia", "coccifera", "glauca", "myrsinifolia",
        "phillyreoides", "rotundifolia", "suber subsp. Occidentalis")},
    **{("Quercus", e): "c" for e in (
        "acutissima", "bicolor", "coccinea", "dentata", "falcata", "ilicifolia",
        "marilandica", "mongolica", "muehlenbergii", "palustris",
        "petraea subsp. dschorochensis", "phellos", "pontica",
        "robur (Fastigiata Group)", "serrata", "shumardii", "x heterophylla")},
}


def feuillages(index: list[dict], infos: list[dict]) -> dict[int, str]:
    """`sk` → "c", "m" ou "p", pour les espèces identifiées dont on est sûr : fiche
    de la Ville, puis [ESPECES], puis le genre s'il est homogène."""
    connus = {}
    for info in infos:
        modalite = info.get("ess", {}).get("feuillage")
        if modalite:
            connus[info["i"]] = MODALITES[modalite]
    par_genre = defaultdict(set)
    for e in index:
        if e["i"] in connus:
            par_genre[e["g"]].add(connus[e["i"]])

    resultat = {}
    for e in index:
        if e.get("u"):
            continue
        taxon, genre = (e["g"], e["e"]), e["g"]
        if e["i"] in connus:
            code = connus[e["i"]]
        elif taxon in ESPECES:
            code = ESPECES[taxon]
        elif len(par_genre[genre]) == 1:
            code = next(iter(par_genre[genre]))
        elif genre in GENRES_CADUCS:
            code = "c"
        elif genre in GENRES_PERSISTANTS:
            code = "p"
        else:
            code = None
        if code is not None:
            resultat[e["i"]] = code
    return resultat


def est_bebe(stade: str, circ: int | None) -> bool:
    return stade in BEBE_STADES and circ is not None and 0 < circ <= BEBE_MAX_CIRC_CM


def est_geant(circ: int | None, mediane: float) -> bool:
    if circ is None:
        return False
    relatif = circ >= GEANT_MIN_CIRC_CM and circ >= GEANT_RATIO_MEDIANE * mediane
    return relatif or circ >= GEANT_ABSOLU_CIRC_CM


def tailles(arbres: list[tuple], stades: dict[int, str]) -> dict[str, dict[str, list[int]]]:
    """[arbres] : (id, sk, circonférence ou None, remarquable). Les espèces non
    identifiées n'ont pas de sk ici : elles n'ont pas de carte à enrichir."""
    circs = defaultdict(list)
    for _, sk, circ, _ in arbres:
        if circ:
            circs[sk].append(circ)
    medianes = {sk: statistics.median(c) for sk, c in circs.items()}
    sortie = {cle: {"sks": set(), "ids": []} for cle in ("bebes", "geants")}
    for id_, sk, circ, remarquable in arbres:
        if est_geant(circ, medianes.get(sk, 0)):
            cle = "geants"
        elif est_bebe(stades.get(id_, ""), circ):
            cle = "bebes"
        else:
            continue
        sortie[cle]["ids"].append(id_)
        if not remarquable:
            sortie[cle]["sks"].add(sk)
    return {cle: {"sks": sorted(v["sks"]), "ids": sorted(v["ids"])}
            for cle, v in sortie.items()}


def lire_stades(csv_path: Path) -> dict[int, str]:
    with csv_path.open(encoding="utf-8-sig", newline="") as f:
        return {int(r["idbase"]): r["stadedeveloppement"].strip()
                for r in csv.DictReader(f, delimiter=";") if r["idbase"].strip()}


def ecrire_variantes(assets: Path = ASSETS_DIR, csv_path: Path = RAW_CSV) -> None:
    index = json.loads((assets / "species-index.json").read_text(encoding="utf-8"))
    infos = json.loads((assets / "species-info.json").read_text(encoding="utf-8"))
    sk_de = {(e["g"], e["e"]): e["i"] for e in index if not e.get("u")}
    db = assets / "databases" / "arbres-paris.db"
    con = sqlite3.connect(f"{db.resolve().as_uri()}?mode=ro", uri=True)
    try:
        arbres = [
            (id_, sk_de[(genre, espece)], circ, bool(remarquable))
            for id_, genre, espece, circ, remarquable in con.execute(
                "SELECT id, genre, espece, circonferenceCm, remarquable FROM arbre")
            if (genre, espece) in sk_de
        ]
    finally:
        con.close()

    par_code = {"c": [], "m": [], "p": []}
    for sk, code in sorted(feuillages(index, infos).items()):
        par_code[code].append(sk)
    contenu = {"feuillage": par_code, **tailles(arbres, lire_stades(csv_path))}
    (assets / SORTIE).write_text(
        json.dumps(contenu, separators=(",", ":")) + "\n", encoding="utf-8")
    print(f"[var ] {len(contenu['bebes']['ids'])} bébés ({len(contenu['bebes']['sks'])} espèces), "
          f"{len(contenu['geants']['ids'])} géants ({len(contenu['geants']['sks'])} espèces), "
          f"feuillage connu pour {sum(map(len, par_code.values()))} espèces")


if __name__ == "__main__":
    ecrire_variantes()
    sys.exit(0)

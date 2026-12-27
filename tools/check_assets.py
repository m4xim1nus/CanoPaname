#!/usr/bin/env python3
"""Contrôle de cohérence des assets committés (lancé par la CI).

    python3 tools/check_assets.py [--release] [dossier des assets]

`--release` exige en plus que les classements passés soient fermés.

Les assets sont générés ensemble par `build_dataset.py` mais committés à la
main : ce script attrape un commit partiel, invisible à la compilation. Stdlib
uniquement, ni réseau ni CSV. Code de sortie 1 si un contrôle échoue.
"""
from __future__ import annotations

import hashlib
import json
import sqlite3
import sys
from collections import Counter
from pathlib import Path

ASSETS_DIR = Path(__file__).resolve().parent.parent / "app" / "src" / "main" / "assets"
SHOWN = 5  # exemples cités par erreur


def _load(path: Path) -> object:
    return json.loads(path.read_text(encoding="utf-8"))


def _some(items) -> str:
    ordered = sorted(items)
    more = f"… ({len(ordered)} en tout)" if len(ordered) > SHOWN else ""
    return ", ".join(str(i) for i in ordered[:SHOWN]) + more


def check_db_version(assets: Path) -> list[str]:
    """`dataset-version.txt` = SHA-256 de la DB : sinon `DatasetSync` croit la
    base déjà à jour (ou la resynchronise à chaque installation)."""
    db = assets / "databases" / "arbres-paris.db"
    expected = hashlib.sha256(db.read_bytes()).hexdigest()
    found = (assets / "databases" / "dataset-version.txt").read_text(encoding="utf-8").strip()
    if found == expected:
        return []
    return [f"dataset-version.txt ({found[:12]}…) ≠ SHA-256 de la DB ({expected[:12]}…)"]


def check_counts(assets: Path, features: list[dict], index: list[dict]) -> list[str]:
    """Mêmes totaux dans la DB, le GeoJSON et `dataset-stats.json`."""
    db = assets / "databases" / "arbres-paris.db"
    con = sqlite3.connect(f"{db.resolve().as_uri()}?mode=ro", uri=True)
    try:
        db_total, db_remarquables = con.execute(
            "SELECT COUNT(*), COALESCE(SUM(remarquable), 0) FROM arbre").fetchone()
    finally:
        con.close()
    stats = _load(assets / "dataset-stats.json")
    geo_remarquables = sum(1 for f in features if f["properties"]["remarquable"])

    errors = []
    if not db_total == len(features) == stats["totalArbres"]:
        errors.append(
            f"nombre d'arbres : DB {db_total}, GeoJSON {len(features)}, "
            f"dataset-stats {stats['totalArbres']}")
    if not db_remarquables == geo_remarquables == stats["totalRemarquables"]:
        errors.append(
            f"remarquables : DB {db_remarquables}, GeoJSON {geo_remarquables}, "
            f"dataset-stats {stats['totalRemarquables']}")
    if len(index) != stats["totalEspeces"]:
        errors.append(
            f"espèces : species-index {len(index)}, "
            f"dataset-stats {stats['totalEspeces']}")
    return errors


def check_species(features: list[dict], index: list[dict]) -> list[str]:
    """`sk` uniques dans l'index, et tous ceux du GeoJSON y figurent."""
    errors = []
    sks = Counter(e["i"] for e in index)
    duplicates = [sk for sk, n in sks.items() if n > 1]
    if duplicates:
        errors.append(f"sk en double dans species-index.json : {_some(duplicates)}")
    unknown = {f["properties"]["sk"] for f in features} - sks.keys()
    if unknown:
        errors.append(f"sk du GeoJSON absents de species-index.json : {_some(unknown)}")
    # `buildArbresGeoJson` (Kotlin) lit ces propriétés dans cet ordre, sans parseur JSON.
    misplaced = sum(1 for f in features if list(f["properties"]) != ["id", "remarquable", "sk"])
    if misplaced:
        errors.append(f"{misplaced} arbre(s) du GeoJSON sans les propriétés id, remarquable, sk dans cet ordre")
    return errors


def check_fusions(features: list[dict], index: list[dict]) -> list[str]:
    """Une espèce fusionnée (`to`) mène droit à une espèce retenue et n'a plus d'arbre."""
    vers = {e["i"]: e["to"] for e in index if "to" in e}
    sks = {e["i"] for e in index}
    errors = []
    perdues = [sk for sk, to in vers.items() if to not in sks or to in vers]
    if perdues:
        errors.append(f"espèces fusionnées sans espèce retenue : {_some(perdues)}")
    restantes = vers.keys() & {f["properties"]["sk"] for f in features}
    if restantes:
        errors.append(f"espèces fusionnées qui ont encore des arbres : {_some(restantes)}")
    return errors


def check_remarquables(assets: Path, features: list[dict]) -> list[str]:
    """Une fiche par remarquable : l'app lit « sans fiche » comme « disparu »."""
    fiches = {e["id"] for e in _load(assets / "remarquables-info.json")}
    remarquables = {f["properties"]["id"] for f in features if f["properties"]["remarquable"]}
    if remarquables == fiches:
        return []
    return [f"remarquables-info.json : sans fiche {_some(remarquables - fiches) or 'aucun'}, "
            f"en trop {_some(fiches - remarquables) or 'aucun'}"]


def check_photos(assets: Path) -> list[str]:
    """Photos du manifest présentes sur disque, et réciproquement."""
    manifest = _load(assets / "species-photos.json")
    listed = {p["f"] for photos in manifest["photos"].values() for p in photos}
    present = {p.name for p in (assets / "species-photos").glob("*.webp")}
    errors = []
    if listed - present:
        errors.append(f"photos du manifest absentes : {_some(listed - present)}")
    if present - listed:
        errors.append(f"photos hors manifest : {_some(present - listed)}")
    return errors


def check_variantes(assets: Path, features: list[dict], index: list[dict]) -> list[str]:
    """`variantes.json` doit parler des mêmes arbres et des mêmes espèces : oublié
    lors d'un refresh, il proposerait des bébés disparus."""
    variantes = _load(assets / "variantes.json")
    ids = {f["properties"]["id"] for f in features}
    sks = {e["i"] for e in index}
    errors = []
    for cle in ("bebes", "geants"):
        trouves = variantes[cle]["ids"]
        if trouves != sorted(set(trouves)):  # recherche dichotomique côté Kotlin
            errors.append(f"variantes.json : ids de {cle} non triés ou en double")
        if set(trouves) - ids:
            errors.append(f"variantes.json : {cle} absents du GeoJSON : {_some(set(trouves) - ids)}")
    cites = {sk for liste in (*variantes["feuillage"].values(), variantes["bebes"]["sks"],
                              variantes["geants"]["sks"]) for sk in liste}
    if cites - sks:
        errors.append(f"variantes.json : sk inconnus : {_some(cites - sks)}")
    return errors


def check_classements_clos(assets: Path) -> list[str]:
    """À la release, chaque classement passé a sa `fin` : sinon il facilite
    encore les badges des captures futures."""
    ouverts = [c["version"] for c in _load(assets / "classements-passes.json")
               if "fin" not in c]
    if not ouverts:
        return []
    return [f"classements passés sans `fin` : {_some(ouverts)} "
            "→ python3 tools/clore_classements.py"]


def check_all(assets: Path) -> list[str]:
    features = _load(assets / "arbres-paris.geojson")["features"]
    index = _load(assets / "species-index.json")
    return [
        *check_db_version(assets),
        *check_counts(assets, features, index),
        *check_species(features, index),
        *check_fusions(features, index),
        *check_remarquables(assets, features),
        *check_photos(assets),
        *check_variantes(assets, features, index),
    ]


def main(argv: list[str]) -> int:
    release = "--release" in argv[1:]
    dossiers = [a for a in argv[1:] if a != "--release"]
    assets = Path(dossiers[0]) if dossiers else ASSETS_DIR
    errors = check_all(assets)
    if release:
        errors += check_classements_clos(assets)
    for error in errors:
        print(f"[err] {error}", file=sys.stderr)
    if errors:
        print("      Asset manquant ou décalé : relancer tools/build_dataset.py et "
              "committer TOUS les assets.", file=sys.stderr)
        return 1
    print("[ok ] assets cohérents")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

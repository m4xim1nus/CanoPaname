#!/usr/bin/env python3
"""Génère `splash-tips.json` : les phrases de l'écran de chargement.

    python3 tools/splash_tips.py

Lancé à la fin de `build_dataset.py`. Seul, il part des assets déjà générés : ni
réseau ni dépendance. Tout s'écrit dans `splash-tips-static.json` :

    {"intro": [id…],                       # 10 ids, ordre du premier lancement
     "tips": [{"id": "categorie.nom",
               "text": ["ligne 1", "ligne 2"],
               "source": "d'où vient le fait",
               "requires": ["speciesCount"],              # stats joueur
               "valeurs": {"n": "SELECT …"},              # chiffre inséré : {n}
               "verifie": "SELECT …"}]}                   # doit rendre vrai

- Un chiffre de l'inventaire n'est jamais écrit en dur : `valeurs`, ou une des
  valeurs communes (`valeurs_communes`).
- Une affirmation qui dépend de l'inventaire (« tous des troènes ») porte un
  `verifie` : si un refresh la rend fausse, le build s'arrête et nomme le tip.
- `source` reste ici, l'app n'en a pas besoin.

Ton : pince-sans-rire, un fait vrai puis une chute. Une phrase à l'écran pendant
quelques secondes : chacune doit se suffire.
"""
from __future__ import annotations

import json
import re
import sqlite3
import sys
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
ASSETS_DIR = ROOT / "app" / "src" / "main" / "assets"
SOURCE = Path(__file__).resolve().parent / "splash-tips-static.json"
SORTIE = "splash-tips.json"

CATEGORIES = ("intro", "terrain", "botanique", "history", "popculture", "dataset", "app", "player")

# Remplacés par l'app (cf. SplashTipsController). Toute autre clé `{xxx}` qui
# survivrait au build s'afficherait telle quelle.
PLACEHOLDERS_APP = {"speciesCount", "remarquableCount", "daysSinceFirst"}
PLACEHOLDER_RE = re.compile(r"\{([^{}]*)\}")

# Le splash réserve 4 lignes. 44 caractères : ce qui tient sur un téléphone
# étroit (360 dp) ; au-delà la phrase finirait par « … ».
MAX_LIGNES = 4
CARACTERES_PAR_LIGNE = 44


def nombre_fr(n: int) -> str:
    """`213042` → `213 042`, avec l'espace fine insécable."""
    return f"{n:,}".replace(",", "\u202f")


def espaces_insecables(texte: str) -> str:
    """Pas de « ? » ni d'unité seuls en début de ligne."""
    texte = re.sub(r" (?=[?!:;»%])|(?<=«) ", "\u00a0", texte)
    return re.sub(r"(?<=\d) (?=\d|(?:m²|m|km|km/h|kg|g|°C|ans)\b)", "\u00a0", texte)


def lignes_a_l_ecran(texte: str) -> int:
    """Nombre de lignes occupées, en coupant aux espaces comme l'écran."""
    total = 0
    for ligne in texte.split("\n"):
        largeur = 0
        total += 1
        for mot in ligne.split(" "):
            if largeur and largeur + 1 + len(mot) > CARACTERES_PAR_LIGNE:
                total += 1
                largeur = len(mot)
            else:
                largeur += len(mot) + (1 if largeur else 0)
    return total


def ouvrir_base(assets: Path) -> sqlite3.Connection:
    """La base des arbres, plus une table `espece(genre, espece, nb)` limitée aux
    espèces identifiées et présentes : les 770 que l'app affiche."""
    base = sqlite3.connect(":memory:")
    base.execute("ATTACH DATABASE ? AS inventaire", (str(assets / "databases" / "arbres-paris.db"),))
    base.execute("CREATE TABLE espece (genre TEXT, espece TEXT, nb INTEGER)")
    index = json.loads((assets / "species-index.json").read_text(encoding="utf-8"))
    comptes = {
        e["i"]: e["stats"]["count"]
        for e in json.loads((assets / "species-info.json").read_text(encoding="utf-8"))
    }
    base.executemany(
        "INSERT INTO espece VALUES (?, ?, ?)",
        [(e["g"], e["e"], comptes[e["i"]]) for e in index if "n" in e],
    )
    return base


def valeurs_communes(assets: Path) -> dict[str, int]:
    stats = json.loads((assets / "dataset-stats.json").read_text(encoding="utf-8"))
    return {
        "nbArbres": stats["totalArbres"],
        "nbArbresMilliers": stats["totalArbres"] // 1000 * 1000,
        "nbEspeces": stats["totalEspecesIdentifiees"],
        "nbRemarquables": stats["totalRemarquables"],
    }


def construire(source: dict, base: sqlite3.Connection, communes: dict[str, int]) -> dict:
    """Le contenu de l'asset. Lève `ValueError` au premier tip fautif."""
    tips = []
    for tip in source["tips"]:
        tid = tip["id"]
        categorie = tid.split(".")[0]
        if categorie not in CATEGORIES:
            raise ValueError(f"{tid} : catégorie inconnue")
        if not tip.get("source"):
            raise ValueError(f"{tid} : source manquante")

        valeurs = dict(communes)
        for cle, sql in tip.get("valeurs", {}).items():
            n = base.execute(sql).fetchone()[0]
            if n is None or n < 2:  # les phrases sont écrites au pluriel
                raise ValueError(f"{tid} : {{{cle}}} vaut {n}")
            valeurs[cle] = int(n)
        if "verifie" in tip and not base.execute(tip["verifie"]).fetchone()[0]:
            raise ValueError(f"{tid} : l'inventaire dit le contraire, phrase à revoir")

        requires = tip.get("requires", [])
        if inconnus := set(requires) - PLACEHOLDERS_APP:
            raise ValueError(f"{tid} : `requires` {sorted(inconnus)} que l'app ne connaît pas")
        texte = "\n".join(tip["text"])
        for cle in PLACEHOLDER_RE.findall(texte):
            if cle in PLACEHOLDERS_APP:
                if cle not in requires:
                    raise ValueError(f"{tid} : {{{cle}}} absent de `requires`")
            elif cle not in valeurs:
                raise ValueError(f"{tid} : {{{cle}}} inconnu")
        texte = PLACEHOLDER_RE.sub(
            lambda m: nombre_fr(valeurs[m[1]]) if m[1] in valeurs else m[0], texte)
        texte = espaces_insecables(texte)
        if lignes_a_l_ecran(texte) > MAX_LIGNES:
            raise ValueError(f"{tid} : {lignes_a_l_ecran(texte)} lignes à l'écran")

        sortie = {"id": tid, "category": categorie, "text": texte}
        if requires:
            sortie["requires"] = requires
        tips.append(sortie)

    par_id = {t["id"]: t for t in tips}
    if len(par_id) != len(tips):
        raise ValueError("id en double")
    if len({t["text"] for t in tips}) != len(tips):
        raise ValueError("phrase en double")
    if len(source["intro"]) != 10:
        raise ValueError("l'intro compte 10 tips")
    for tid in source["intro"]:
        # La première session n'a encore aucune capture.
        if tid not in par_id or "requires" in par_id[tid]:
            raise ValueError(f"intro : {tid} absent ou conditionnel")
    return {"version": 1, "intro": source["intro"], "tips": tips}


def ecrire_tips(assets: Path) -> None:
    source = json.loads(SOURCE.read_text(encoding="utf-8"))
    base = ouvrir_base(assets)
    try:
        contenu = construire(source, base, valeurs_communes(assets))
    finally:
        base.close()
    (assets / SORTIE).write_text(
        json.dumps(contenu, ensure_ascii=False, separators=(",", ":")), encoding="utf-8")
    print(f"[tip ] {len(contenu['tips'])} phrases → {SORTIE}")


if __name__ == "__main__":
    try:
        ecrire_tips(ASSETS_DIR)
    except ValueError as e:
        sys.exit(f"splash-tips : {e}")

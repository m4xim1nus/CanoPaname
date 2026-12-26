#!/usr/bin/env python3
"""Ferme les classements passés encore ouverts, juste avant une release.

    python3 tools/clore_classements.py [AAAA-MM-JJ]

Un classement passé protège les badges gagnés à son époque. Sa `fin` est le
dernier jour dont les captures comptent encore avec lui : par défaut dans
14 jours, le temps que tout le monde installe la nouvelle version. Les entrées
déjà fermées ne bougent pas.
"""
from __future__ import annotations

import json
import sys
from datetime import date, timedelta
from pathlib import Path

import build_dataset

MARGE = timedelta(days=14)


def clore(path: Path, fin: date) -> list[str]:
    """Pose `fin` sur les entrées ouvertes ; retourne leurs versions."""
    passes = json.loads(path.read_text(encoding="utf-8"))
    ouverts = [p for p in passes if "fin" not in p]
    for p in ouverts:
        p["fin"] = fin.isoformat()
    if ouverts:
        build_dataset._ecrire_classements(passes, path)
    return [p["version"] for p in ouverts]


if __name__ == "__main__":
    fin = date.fromisoformat(sys.argv[1]) if len(sys.argv) > 1 else date.today() + MARGE
    versions = clore(build_dataset.OUT_CLASSEMENTS_PASSES, fin)
    print(f"[ok ] fermés au {fin} : {', '.join(versions)}" if versions
          else "[ok ] aucun classement ouvert")

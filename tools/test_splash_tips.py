#!/usr/bin/env python3
"""Tests de `splash_tips.py` : la vraie banque, puis les garde-fous un par un."""
from __future__ import annotations

import json
import sqlite3
import unittest

import splash_tips
from splash_tips import ASSETS_DIR, SORTIE, SOURCE, construire, lignes_a_l_ecran

COMMUNES = {"nbArbres": 1234, "nbEspeces": 770}


def banque(**champs) -> dict:
    """Dix tips d'intro valides, plus un tip à éprouver."""
    intro = [{"id": f"intro.t{i}", "text": [f"Phrase {i}."], "source": "test"} for i in range(10)]
    tip = {"id": "dataset.x", "text": ["Un fait."], "source": "test", **champs}
    return {"intro": [t["id"] for t in intro], "tips": [*intro, tip]}


class BanqueTest(unittest.TestCase):

    def test_l_asset_est_a_jour(self):
        """Une phrase modifiée sans relancer le script, ou un refresh qui la dément."""
        base = splash_tips.ouvrir_base(ASSETS_DIR)
        self.addCleanup(base.close)
        attendu = construire(
            json.loads(SOURCE.read_text(encoding="utf-8")), base,
            splash_tips.valeurs_communes(ASSETS_DIR))
        self.assertEqual(json.loads((ASSETS_DIR / SORTIE).read_text(encoding="utf-8")), attendu)

    def test_especes_identifiees_comme_dans_l_app(self):
        base = splash_tips.ouvrir_base(ASSETS_DIR)
        self.addCleanup(base.close)
        self.assertEqual(
            base.execute("SELECT count(*) FROM espece").fetchone()[0],
            splash_tips.valeurs_communes(ASSETS_DIR)["nbEspeces"])


class GardeFousTest(unittest.TestCase):

    def setUp(self):
        self.base = sqlite3.connect(":memory:")
        self.addCleanup(self.base.close)

    def texte(self, **champs) -> str:
        return construire(banque(**champs), self.base, COMMUNES)["tips"][-1]["text"]

    def refuse(self, motif: str, **champs):
        with self.assertRaisesRegex(ValueError, motif):
            construire(banque(**champs), self.base, COMMUNES)

    def test_chiffres_inseres(self):
        self.assertEqual(
            self.texte(text=["{n} arbres sur {nbArbres}."], valeurs={"n": "SELECT 12"}),
            "12 arbres sur 1\u202f234.")

    def test_placeholder_joueur_laisse_a_l_app(self):
        self.assertEqual(
            self.texte(text=["{speciesCount} espèces."], requires=["speciesCount"]),
            "{speciesCount} espèces.")

    def test_espaces_insecables(self):
        self.assertEqual(self.texte(text=["« Oui » ? 30 m."]), "«\u00a0Oui\u00a0»\u00a0? 30\u00a0m.")

    def test_refus(self):
        self.refuse("source manquante", source="")
        self.refuse("catégorie inconnue", id="blague.x")
        self.refuse("inconnu", text=["{captureCount} photos."])
        self.refuse("absent de `requires`", text=["{speciesCount} espèces."])
        self.refuse("inconnu", text=["{nb_x} arbres."])
        self.refuse("ne connaît pas", requires=["captureCount"])
        self.refuse("vaut 1", text=["{n} arbres."], valeurs={"n": "SELECT 1"})
        self.refuse("dit le contraire", verifie="SELECT 0")
        self.refuse("5 lignes", text=["a", "b", "c", "d", "e"])
        self.refuse("phrase en double", text=["Phrase 0."])
        self.refuse("id en double", id="intro.t0")

    def test_intro_sans_condition(self):
        source = banque()
        source["tips"][0]["requires"] = ["speciesCount"]
        with self.assertRaisesRegex(ValueError, "conditionnel"):
            construire(source, self.base, COMMUNES)

    def test_lignes_a_l_ecran(self):
        self.assertEqual(lignes_a_l_ecran("a\nb"), 2)
        self.assertEqual(lignes_a_l_ecran("mot " * 11 + "fin"), 2)  # 47 caractères


if __name__ == "__main__":
    unittest.main()

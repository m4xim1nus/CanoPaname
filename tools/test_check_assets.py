"""Tests offline de `check_assets.py`, sur un mini-jeu d'assets temporaire."""
from __future__ import annotations

import hashlib
import json
import sqlite3
import tempfile
import unittest
from pathlib import Path

from check_assets import check_all


class CheckAssetsTest(unittest.TestCase):

    def setUp(self):
        tmp = tempfile.TemporaryDirectory()
        self.addCleanup(tmp.cleanup)
        self.assets = Path(tmp.name)
        (self.assets / "databases").mkdir()
        (self.assets / "species-photos").mkdir()
        self.db = self.assets / "databases" / "arbres-paris.db"
        con = sqlite3.connect(self.db)
        con.execute("CREATE TABLE arbre (id INTEGER, remarquable INTEGER)")
        con.executemany("INSERT INTO arbre VALUES (?, ?)", [(1, 0), (2, 1)])
        con.commit()
        con.close()
        (self.assets / "databases" / "dataset-version.txt").write_text(
            hashlib.sha256(self.db.read_bytes()).hexdigest() + "\n")
        self.features = [
            {"properties": {"id": 1, "remarquable": False, "sk": 0}},
            {"properties": {"id": 2, "remarquable": True, "sk": 5}},
        ]
        self._json("arbres-paris.geojson", {"features": self.features})
        self._json("species-index.json", [{"i": 0}, {"i": 5}])
        self._json("dataset-stats.json", {
            "totalArbres": 2, "totalEspeces": 2, "totalRemarquables": 1})
        self._json("remarquables-info.json", [{"id": 2}])
        self._json("species-photos.json", {"photos": {"0": [{"f": "0-0.webp"}]}})
        (self.assets / "species-photos" / "0-0.webp").write_bytes(b"RIFF")
        self.variantes = {
            "feuillage": {"c": [0], "m": [], "p": []},
            "bebes": {"sks": [0], "ids": [2]},
            "geants": {"sks": [], "ids": []},
        }
        self._json("variantes.json", self.variantes)

    def _json(self, name, data):
        (self.assets / name).write_text(json.dumps(data), encoding="utf-8")

    def _assert_single_error(self, fragment):
        errors = check_all(self.assets)
        self.assertEqual(len(errors), 1, errors)
        self.assertIn(fragment, errors[0])

    def test_coherent(self):
        self.assertEqual(check_all(self.assets), [])

    def test_stale_version(self):
        (self.assets / "databases" / "dataset-version.txt").write_text("0" * 64)
        self._assert_single_error("dataset-version.txt")

    def test_tree_missing_from_geojson(self):
        self._json("arbres-paris.geojson", {"features": self.features[1:]})
        self._assert_single_error("nombre d'arbres : DB 2, GeoJSON 1")

    def test_variantes_of_missing_tree(self):
        self.variantes["bebes"]["ids"] = [2, 99]
        self._json("variantes.json", self.variantes)
        self._assert_single_error("bebes absents du GeoJSON : 99")

    def test_variantes_unsorted(self):
        self.variantes["geants"]["ids"] = [2, 1]
        self._json("variantes.json", self.variantes)
        self._assert_single_error("ids de geants non triés")

    def test_variantes_of_unknown_species(self):
        self.variantes["feuillage"]["m"] = [7]
        self._json("variantes.json", self.variantes)
        self._assert_single_error("sk inconnus : 7")

    def test_stale_stats(self):
        self._json("dataset-stats.json", {
            "totalArbres": 2, "totalEspeces": 2, "totalRemarquables": 9})
        self._assert_single_error("remarquables")

    def test_unknown_sk(self):
        self._json("species-index.json", [{"i": 0}, {"i": 6}])
        self._assert_single_error("absents de species-index.json : 5")

    def test_duplicate_sk(self):
        self._json("species-index.json", [{"i": 0}, {"i": 5}, {"i": 5}])
        self._json("dataset-stats.json", {
            "totalArbres": 2, "totalEspeces": 3, "totalRemarquables": 1})
        self._assert_single_error("sk en double")

    def test_sk_must_stay_last(self):
        self.features[0]["properties"] = {"sk": 0, "id": 1, "remarquable": False}
        self._json("arbres-paris.geojson", {"features": self.features})
        self._assert_single_error("dans cet ordre")

    def test_merged_species_keeps_no_tree(self):
        self._json("species-index.json", [{"i": 0, "to": 5}, {"i": 5}])
        self._assert_single_error("encore des arbres : 0")

    def test_merged_species_leads_nowhere(self):
        self._json("species-index.json", [{"i": 0}, {"i": 5}, {"i": 6, "to": 7}])
        self._json("dataset-stats.json", {
            "totalArbres": 2, "totalEspeces": 3, "totalRemarquables": 1})
        self._assert_single_error("sans espèce retenue : 6")

    def test_remarquable_without_record(self):
        self._json("remarquables-info.json", [])
        self._assert_single_error("sans fiche 2")

    def test_photos_both_ways(self):
        photos = self.assets / "species-photos"
        (photos / "0-0.webp").rename(photos / "9-0.webp")
        errors = check_all(self.assets)
        self.assertEqual(len(errors), 2, errors)
        self.assertIn("absentes : 0-0.webp", errors[0])
        self.assertIn("hors manifest : 9-0.webp", errors[1])


if __name__ == "__main__":
    unittest.main()

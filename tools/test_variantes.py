"""Tests offline de `variantes.py`."""
from __future__ import annotations

import unittest

from variantes import est_bebe, est_geant, feuillages, tailles


def _espece(i, g, e, **autres):
    return {"i": i, "g": g, "e": e, **autres}


class FeuillagesTest(unittest.TestCase):

    def test_fiche_puis_genre_homogene(self):
        index = [_espece(0, "Tilia", "cordata"), _espece(1, "Tilia", "chinensis"),
                 _espece(2, "Tilia", "sp.", u=True)]
        infos = [{"i": 0, "ess": {"feuillage": "Caduc"}}, {"i": 1}]
        self.assertEqual(feuillages(index, infos), {0: "c", 1: "c"})

    def test_exception_au_genre(self):
        index = [_espece(0, "Prunus", "avium"), _espece(1, "Prunus", "laurocerasus")]
        infos = [{"i": 0, "ess": {"feuillage": "Caduc"}}]
        self.assertEqual(feuillages(index, infos), {0: "c", 1: "p"})

    def test_genre_melange_reste_inconnu(self):
        index = [_espece(0, "Quercus", "robur"), _espece(1, "Quercus", "ilex"),
                 _espece(2, "Quercus", "mystere")]
        infos = [{"i": 0, "ess": {"feuillage": "Caduc"}},
                 {"i": 1, "ess": {"feuillage": "Persistant"}}]
        self.assertEqual(feuillages(index, infos), {0: "c", 1: "p"})

    def test_genres_sans_fiche(self):
        index = [_espece(0, "Taxodium", "distichum"), _espece(1, "Buxus", "sempervirens"),
                 _espece(2, "Photinia", "x fraseri")]
        self.assertEqual(feuillages(index, []), {0: "c", 1: "p"})


class TaillesTest(unittest.TestCase):

    def test_bebe(self):
        self.assertTrue(est_bebe("Jeune (arbre)", 25))
        self.assertTrue(est_bebe("", 18))
        self.assertFalse(est_bebe("Adulte", 18))
        self.assertFalse(est_bebe("Jeune (arbre)", 26))
        self.assertFalse(est_bebe("Jeune (arbre)", 0))
        self.assertFalse(est_bebe("Jeune (arbre)", None))

    def test_geant(self):
        self.assertTrue(est_geant(160, 80))
        self.assertFalse(est_geant(140, 60))  # double de ses semblables, mais fin
        self.assertFalse(est_geant(200, 120))
        self.assertTrue(est_geant(300, 200))
        self.assertFalse(est_geant(None, 0))

    def test_remarquable_ne_cree_pas_de_case(self):
        arbres = [(1, 7, 100, False), (2, 7, 100, False), (3, 7, 400, True), (4, 7, 20, False)]
        resultat = tailles(arbres, {4: "Jeune (arbre)"})
        self.assertEqual(resultat["geants"], {"sks": [], "ids": [3]})
        self.assertEqual(resultat["bebes"], {"sks": [7], "ids": [4]})


if __name__ == "__main__":
    unittest.main()

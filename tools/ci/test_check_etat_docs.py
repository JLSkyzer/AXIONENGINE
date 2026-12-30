#!/usr/bin/env python3
"""Tests de tools/ci/check_etat_docs.py (les pages publiques disent le jalon et le protocole d'aujourd'hui).

Sans dépendance, sans jeu : `python tools/ci/test_check_etat_docs.py`. Chaque essai fabrique un petit arbre cohérent, y casse une
page, et vérifie que le contrôle le dit ; un dernier essai lit le vrai dépôt.
"""
from __future__ import annotations

import pathlib
import sys
import tempfile
import unittest

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import check_etat_docs as controle  # noqa: E402


def ecrire(racine: pathlib.Path, relatif: pathlib.Path, texte: str, nul: bool = False) -> None:
    chemin = racine / relatif
    chemin.parent.mkdir(parents=True, exist_ok=True)
    octets = texte.encode("utf-8")
    chemin.write_bytes(octets.replace(b"Jalon", b"\x00Jalon") if nul else octets)


def arbre(racine: pathlib.Path, jalon: str = "M6", protocole: str = "AXION-42") -> None:
    """Un dépôt minimal où toutes les pages concordent avec leurs sources."""
    ecrire(racine, controle.SUIVI, f"## État courant\n\n**Jalon courant : {jalon}, ouvert par son audit.**\n", nul=True)
    ecrire(racine, controle.PROTOCOLE, f'public static final String VERSION = "{protocole}";\n')
    ecrire(racine, controle.README, f"## État\n\nJalons prononcés. **{jalon} en cours** : impacts.\n")
    ecrire(racine, controle.FEUILLE, f"### M5 — véhicules (prononcé)\n\n### {jalon} — impacts (jalon central, en cours)\n")
    for accueil in controle.ACCUEILS:
        ecrire(racine, accueil, f'!!! warning ""\n    AXION est au jalon **{jalon}**.\n')
    for reseau in controle.RESEAUX:
        ecrire(racine, reseau, f"La version du canal (`{protocole}` aujourd'hui).\n")


class ControleEtatDocs(unittest.TestCase):
    def setUp(self) -> None:
        self.dossier = tempfile.TemporaryDirectory()
        self.racine = pathlib.Path(self.dossier.name)
        self.addCleanup(self.dossier.cleanup)
        arbre(self.racine)

    def test_un_arbre_coherent_ne_diverge_pas(self) -> None:
        self.assertEqual(controle.controler(self.racine), [])

    def test_le_todo_et_ses_octets_nuls_se_lisent(self) -> None:
        self.assertEqual(controle.jalon_courant(self.racine), "M6")
        self.assertEqual(controle.version_protocole(self.racine), "AXION-42")

    def test_un_jalon_qui_avance_sans_les_pages_est_dit_partout(self) -> None:
        arbre_todo = self.racine / controle.SUIVI
        arbre_todo.write_bytes(arbre_todo.read_bytes().replace(b"M6", b"M7"))
        ecarts = controle.controler(self.racine)
        # README, feuille de route et les deux accueils : quatre pages.
        self.assertEqual(len(ecarts), 4, ecarts)
        self.assertTrue(any(str(controle.README) in e and "M7" in e for e in ecarts), ecarts)
        self.assertTrue(any(str(controle.FEUILLE) in e for e in ecarts), ecarts)
        for accueil in controle.ACCUEILS:
            self.assertTrue(any(str(accueil) in e for e in ecarts), ecarts)

    def test_la_feuille_sans_en_cours_diverge(self) -> None:
        ecrire(self.racine, controle.FEUILLE, "### M6 — impacts (jalon central)\n")
        ecarts = controle.controler(self.racine)
        self.assertEqual(len(ecarts), 1, ecarts)
        self.assertIn("en cours", ecarts[0])

    def test_le_protocole_dépassé_est_dit_dans_les_deux_langues(self) -> None:
        for reseau in controle.RESEAUX:
            ecrire(self.racine, reseau, "La version du canal (`AXION-10` aujourd'hui).\n")
        ecarts = controle.controler(self.racine)
        # Pour chaque langue : la bonne version manque, et une autre est citée.
        self.assertEqual(len(ecarts), 4, ecarts)
        self.assertTrue(all("AXION-42" in e for e in ecarts), ecarts)

    def test_une_version_en_trop_a_cote_de_la_bonne_diverge_aussi(self) -> None:
        ecrire(self.racine, controle.RESEAUX[0], "`AXION-42` aujourd'hui, `AXION-10` jadis.\n")
        ecarts = controle.controler(self.racine)
        self.assertEqual(len(ecarts), 1, ecarts)
        self.assertIn("AXION-10", ecarts[0])

    def test_une_source_absente_est_une_erreur_claire(self) -> None:
        ecrire(self.racine, controle.PROTOCOLE, "final class NetProtocol {}\n")
        with self.assertRaises(ValueError):
            controle.controler(self.racine)

    def test_le_depot_dit_ce_que_disent_ses_sources(self) -> None:
        self.assertEqual(controle.controler(controle.RACINE), [])


if __name__ == "__main__":
    unittest.main()

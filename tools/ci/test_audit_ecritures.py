#!/usr/bin/env python3
"""Tests de tools/ci/audit_ecritures.py (T-437, R-1711, A404, A410).

Sans dépendance, sans jeu : `python tools/ci/test_audit_ecritures.py` exécute tout et sort en erreur au premier échec. Le volet
JFR relit un enregistrement que seul un JDK sait lire ; ici `subprocess.run` rend un relevé fabriqué au format de
`AuditEcrituresJfr.java` (« nombre, catégorie, classe, chemin »), avec les chemins tels que la JVM les écrit, normalisés ou non.
"""
from __future__ import annotations

import os
import pathlib
import subprocess
import sys
import tempfile
import unittest
from unittest import mock

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import audit_ecritures as audit  # noqa: E402

LIVREE = "dev.axion.persist.JournalStore"


def toucher(racine: pathlib.Path, *relatifs: str) -> None:
    for relatif in relatifs:
        chemin = racine / relatif
        chemin.parent.mkdir(parents=True, exist_ok=True)
        chemin.write_bytes(b"x")


class VoletDossier(unittest.TestCase):
    def verdict(self, *ecrits: str) -> list[str]:
        with tempfile.TemporaryDirectory() as tmp:
            dossier = pathlib.Path(tmp)
            avant = audit.relever(dossier)
            toucher(dossier, *ecrits)
            violations, _ = audit.volet_dossier(dossier, avant)
            return violations

    def test_le_journal_du_monde_est_permis(self) -> None:
        # Le journal latéral, ses fichiers temporaires, son jeton et le journal mis de côté (ADR-241 D10).
        self.assertEqual([], self.verdict(
            "world/axion/journal/assemblies.1.journal", "world/axion/journal/assemblies.2.journal.tmp",
            "world/axion/journal.ecarte-1735000000000", "axion/traces/trace-simulation.csv",
            "world/data/axion_registry.dat", "config/axion-common.toml"))

    def test_le_reste_du_monde_n_est_pas_a_axion(self) -> None:
        for intrus in ("world/axion-autre/x", "world/axionjournal", "world/region/axion.dat", "axion_hors_dossier.txt",
                       "world/DIM-1/axion/journal/x"):
            with self.subTest(intrus):
                self.assertEqual(1, len(self.verdict(intrus)), intrus)


class VoletJfr(unittest.TestCase):
    def verdict(self, lignes: list[str]) -> tuple[list[str], dict[str, int]]:
        with tempfile.TemporaryDirectory() as tmp:
            dossier = pathlib.Path(tmp) / "jeu"
            classes = pathlib.Path(tmp) / "classes"
            toucher(classes, "dev/axion/persist/JournalStore.class")
            dossier.mkdir()
            enregistrement = pathlib.Path(tmp) / "ecritures.jfr"
            enregistrement.write_bytes(b"jfr")
            rendu = subprocess.CompletedProcess([], 0, ("\n".join(lignes) + "\n").encode(), b"")
            with mock.patch.object(audit.subprocess, "run", return_value=rendu):
                violations, bilan = audit.volet_jfr(dossier, enregistrement, classes, "java")
            return violations, dict(bilan)

    def test_le_journal_du_monde_ecrit_par_axion_est_permis(self) -> None:
        # Les chemins que la JVM rend : relatifs au dossier du serveur, avec des `.` (le chemin du monde n'est pas normalisé).
        for chemin in ("./world/./axion/journal/assemblies.1.journal.tmp", "world/axion/journal/assemblies.1.journal",
                       "./world/axion/journal.ecarte-1"):
            with self.subTest(chemin):
                violations, bilan = self.verdict([f"3\taxion\t{LIVREE}\t{chemin}"])
                self.assertEqual([], violations)
                self.assertEqual({"AXION, emplacements permis": 3}, bilan)

    def test_le_chemin_windows_non_normalise_est_permis(self) -> None:
        # Sous Windows, la JVM rend `.\world\.\axion\journal\…` ou un chemin absolu qui en contient.
        if os.name != "nt":
            self.skipTest("os.path.normcase ne remplace les « \\ » que sous Windows")
        violations, _ = self.verdict([f"1\taxion\t{LIVREE}\t.\\world\\.\\axion\\journal\\assemblies.1.journal"])
        self.assertEqual([], violations)

    def test_une_ecriture_d_axion_ailleurs_dans_le_monde_est_une_violation(self) -> None:
        for chemin in ("./world/journal/assemblies.1.journal", "./world/axion-autre/x", "./world/../axion_hors/x",
                       "./world/level.dat", "./axion.txt"):
            with self.subTest(chemin):
                violations, _ = self.verdict([f"1\taxion\t{LIVREE}\t{chemin}"])
                self.assertEqual(1, len(violations), chemin)

    def test_les_emplacements_d_avant_restent_permis(self) -> None:
        violations, _ = self.verdict([f"2\taxion\t{LIVREE}\t./axion/traces/trace-simulation.csv",
                                      f"1\taxion\t{LIVREE}\t./config/axion-common.toml"])
        self.assertEqual([], violations)


if __name__ == "__main__":
    unittest.main()

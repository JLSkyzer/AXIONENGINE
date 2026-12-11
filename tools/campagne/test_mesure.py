#!/usr/bin/env python3
"""Tests de ce dont les chiffres d'un relevé CAP-53 dépendent dans tools/campagne/mesure.py.

Sans dépendance : `python tools/campagne/test_mesure.py` exécute tout et sort en erreur au premier échec.
"""
from __future__ import annotations

import json
import pathlib
import sys
import tempfile

sys.path.insert(0, str(pathlib.Path(__file__).resolve().parent))
import mesure  # noqa: E402

MO = 1 << 20


def charge_par_famille() -> None:
    """Les secondes de CPU gagnées entre deux relevés, rapportées à la durée, par famille de processus."""
    instants = [
        (10.0, {1: ("serveur|", 5.0, 0, 0), 2: ("client:Mesure1|2G", 1.0, 0, 0), 3: ("code", 7.0, 0, 0)}),
        (12.0, {1: ("serveur|", 6.0, 0, 0), 2: ("client:Mesure1|2G", 4.0, 0, 0), 3: ("code", 7.5, 0, 0),
                4: ("daemon|3G", 0.2, 0, 0)}),
        # Hors de la fenêtre : ne compte pas.
        (30.0, {1: ("serveur|", 100.0, 0, 0)}),
    ]
    obtenu = mesure.charge(instants, 10.5, 11.5, 16)
    assert obtenu["coeurs"] == {"serveur": 0.5, "clients": 1.5, "autres": 0.25, "daemon": 0.1}, obtenu
    assert obtenu["machine_pct"] == 14.7, obtenu
    assert obtenu["releves"] == 2, obtenu
    assert mesure.charge(instants[:1], 10.0, 12.0, 16) == {}, "un seul relevé ne mesure rien"


def familles_des_processus() -> None:
    attendu = {"serveur|": "serveur", "client:Mesure3|2G": "clients", "daemon|3G": "daemon",
               "wrapper|64m": "mien", "java-autre|": "java-autre", "claude": "autres"}
    obtenu = {nom: mesure.famille_de(nom) for nom in attendu}
    assert obtenu == attendu, obtenu


def pic_de_memoire() -> None:
    """Le plus haut de chaque rang, tous processus et tous relevés ; ce qui n'est pas une JVM de la course est écarté."""
    instants = [
        (1.0, {1: ("serveur|", 0.0, 250 * MO, 220 * MO), 2: ("daemon|3G", 0.0, 50 * MO, 60 * MO),
               3: ("claude", 0.0, 900 * MO, 900 * MO)}),
        (3.0, {1: ("serveur|", 0.0, 200 * MO, 300 * MO), 4: ("daemon|3G", 0.0, 80 * MO, 40 * MO)}),
    ]
    obtenu = mesure.memoires(instants)
    assert obtenu == {"serveur": {"xmx": "", "residente_mo": 250, "privee_mo": 300},
                      "daemon": {"xmx": "3G", "residente_mo": 80, "privee_mo": 60}}, obtenu


def lignes_des_autres_au_verrou() -> None:
    with tempfile.TemporaryDirectory() as dossier:
        verrou = pathlib.Path(dossier) / "verrou.txt"
        verrou.write_text("AXIONENGINE (cap53) — mesure\n\nUn autre — banc\n", encoding="utf-8")
        obtenu = mesure.lignes_etrangeres(verrou, "AXIONENGINE (cap53)")
        assert obtenu == ["Un autre — banc"], obtenu
        assert mesure.lignes_etrangeres(None, "x") == []


def releve(vehicules: int, pas: float, safe: int, predits: int) -> dict:
    return {"vehicules": vehicules, "ticks": 600, "murale_s": 30.0, "cpu_thread_serveur_s": 3.0, "cpu_processus_s": 6.0,
            "tick_ms_moyen": 1.0, "tick_ms_p95": 1.0, "tick_ms_max": 1.0, "fin_ms_moyen": 1.0, "pas_ms_moyen": pas,
            "pas_ms_p95": pas, "integration_ms": 0.0, "joints_ms": 0.0, "contacts_ms": 0.0, "envoi_ms_moyen": 0.0,
            "palier_gouverneur": 4 if safe else 0, "ticks_par_palier": {"0": 600 - safe, "4": safe},
            "ticks_au_dela_de_50_ms": 0, "tas_max_mo": 1.0, "tas_apres_gc_mo": 1.0, "gc_ms": 0,
            "vitesse_moyenne_m_s": 1.0, "octets_snapshots_par_s": 0, "assemblies_suivies_moyen": 0.0,
            "corps_actifs_max": 1, "conducteurs": 1, "vitesse_conducteurs_m_s": 1.0, "entrees_par_tick": [1.0, 0.5],
            "charge": {"machine_pct": 5.0, "coeurs": {"serveur": 0.2, "clients": 1.0, "autres": 0.3, "daemon": 0.1,
                                                      "mien": 0.4}},
            "threads_cpu_s": {"axion-job": 0.0}, "verrou_etranger": [],
            "clients": [{"ticks_predits": predits, "ticks_conduits": 600}]}


def mediane_et_etendue_de_plusieurs_courses() -> None:
    ancien = mesure.SORTIES
    with tempfile.TemporaryDirectory() as dossier:
        mesure.SORTIES = pathlib.Path(dossier)
        try:
            for nom, pas, safe, predits, memoire in (("a", 1.0, 0, 600, 100), ("b", 5.0, 600, 300, 300),
                                                      ("c", 2.0, 60, 600, 200)):
                (mesure.SORTIES / nom).mkdir()
                (mesure.SORTIES / nom / "rapport.json").write_text(json.dumps(
                    {"releves": [releve(8, pas, safe, predits)], "memoire": {"serveur": {"residente_mo": memoire}}}),
                    encoding="utf-8")
            texte = mesure.agreger(["a", "b", "c"])
        finally:
            mesure.SORTIES = ancien
    lignes = {l.split(" | ")[0].strip("| "): l.split(" | ")[1].strip(" |") for l in texte.splitlines()
              if l.startswith("| ")}
    # La médiane, pas la moyenne (qui vaudrait 2,67), et l'étendue.
    assert lignes["pas natif moyen (ms)"] == "2.00 [1.00 – 5.00]", lignes
    assert lignes["ticks de la fenêtre au palier SAFE (%)"] == "10 [0 – 100]", lignes
    assert lignes["ticks prédits chez les conducteurs (%)"] == "100 [50 – 100]", lignes
    assert lignes["entrées appliquées par tick et par conducteur"] == "0.75 [0.75 – 0.75]", lignes
    # Les autres processus : ni le serveur, ni les clients, ni ce lancement.
    assert lignes["cœurs des autres processus"] == "0.40 [0.40 – 0.40]", lignes
    assert "serveur 300 Mo" in texte, texte
    assert "pendant une fenêtre : aucune" in texte, texte
    assert "écartées" not in texte, texte


def fenetres_croisees_ecartees() -> None:
    """Le critère porte sur la charge des autres processus : la fenêtre croisée sort, et son nom se dit."""
    ancien = mesure.SORTIES
    with tempfile.TemporaryDirectory() as dossier:
        mesure.SORTIES = pathlib.Path(dossier)
        try:
            croisee = releve(8, 9.0, 0, 600)
            croisee["charge"] = {"machine_pct": 30.0, "coeurs": {"autres": 2.4, "daemon": 0.2, "clients": 5.0}}
            limite = releve(8, 3.0, 0, 600)
            limite["charge"] = {"machine_pct": 30.0, "coeurs": {"autres": 2.5}}
            seule = releve(32, 7.0, 0, 600)
            seule["charge"] = {"machine_pct": 30.0, "coeurs": {"autres": 4.0}}
            for nom, releves in (("a", [releve(8, 1.0, 0, 600), seule]), ("b", [croisee]), ("c", [limite])):
                (mesure.SORTIES / nom).mkdir()
                (mesure.SORTIES / nom / "rapport.json").write_text(
                    json.dumps({"releves": releves, "memoire": {}}), encoding="utf-8")
            texte = mesure.agreger(["a", "b", "c"], 2.5)
        finally:
            mesure.SORTIES = ancien
    lignes = {l.split(" | ")[0].strip("| "): l.strip(" |").split(" | ")[1:] for l in texte.splitlines()
              if l.startswith("| ")}
    # Restent 1,0 et 3,0 à huit véhicules ; le palier 32, tout croisé, n'a plus de colonne.
    assert lignes["pas natif moyen (ms)"] == ["2.00 [1.00 – 3.00]"], lignes
    assert "b à 8 véh. (2.6 cœurs)" in texte and "a à 32 véh. (4.0 cœurs)" in texte, texte
    # Juste à la limite : gardée, et non nommée.
    assert "c à 8 véh." not in texte, texte


if __name__ == "__main__":
    for essai in (charge_par_famille, familles_des_processus, pic_de_memoire, lignes_des_autres_au_verrou,
                  mediane_et_etendue_de_plusieurs_courses, fenetres_croisees_ecartees):
        essai()
        print(f"ok {essai.__name__}")

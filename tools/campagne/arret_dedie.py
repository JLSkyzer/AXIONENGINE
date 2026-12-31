#!/usr/bin/env python3
"""Campagne T-1764 (ADR-251, R-2286) : ce qu'un serveur dédié sait de la tôle et des pièces survit à son arrêt.

Minecraft sauve le monde une dernière fois **après** avoir dit qu'il s'arrête. Un runtime natif fermé à ce moment-là ne
répondait plus : chaque assembly écrivait la tôle et l'état des pièces de la sauvegarde d'avant, sans qu'aucune erreur ne
le dise.

1. Un monde neuf, des assemblies à région déformable, une sauvegarde : ce que le disque en sait alors est leur état d'avant.
2. Un coup sur chacune, **après** cette sauvegarde. Ce que le natif en dit est relevé une fois stable, puis le serveur
   s'arrête (`stop`).
3. Le serveur redémarre : la tôle et les pièces doivent être celles du coup, pas celles de la sauvegarde d'avant.

L'état se lit par `/axion deform … show` et `/axion damage … parts`, qui interrogent le natif : `/data get entity` ferait
une sauvegarde de l'assembly, et l'essai ne jugerait plus celle de l'arrêt.

Le serveur est `runServer`, sous `AXION_ARRET=1`, dans son propre monde, neuf à chaque campagne. Il faut avoir accepté le
CLUF de Minecraft dans `.runs/server/eula.txt`.

Usage : python tools/campagne/arret_dedie.py   (JAVA_HOME doit désigner un JDK 17)
"""

from __future__ import annotations

import os
import re
import sys
import time
from datetime import datetime

import prediction
from journal_lateral import Serveur, conclure, uuid_texte

SORTIES = prediction.RACINE / ".runs/campagne/arret"
MONDE = prediction.RACINE / ".runs/server/arret-monde"

# Des assemblies en tôle, en l'air : sans joueur, rien n'est simulé (R-612), elles y restent. Chacune avec le point frappé et ce
# que le coup doit changer : la carrosserie de la première, intacte, se creuse ; la seconde naît creusée au plus profond, et le
# coup n'y prend que de la santé : son ancien creux doit revenir aussi.
ASSEMBLIES = [
    (1, "axion:test/vehicule_tole", (4.5, 200.0, 4.5), (4.5, 200.78, 5.5), "(part carrosserie)"),
    (2, "axion:test/epave_tole", (11.5, 200.0, 11.5), (11.5, 200.5, 11.5), "caisse"),
]

# De quoi marquer chacune sans rien détacher.
ENERGIE = 40_000

REGION = re.compile(r"AXION : (.+ \(part .+\)) : ([\d.]+) cm au plus, ([\d.]+) cm en moyenne")
PIECE = re.compile(r"AXION :\s+(\S+) : sant. (\d+) %, .tape (\d+)")

Etat = dict[str, tuple[str, ...]]


def demarrer(phase: str) -> Serveur:
    serveur = Serveur(SORTIES / f"{phase}.log", [str(prediction.GRADLE), ":axion-mod:runServer", "--console=plain"],
                      prediction.RACINE, dict(os.environ, AXION_ARRET="1"))
    serveur.attendre(("Done (",), prediction.SERVEUR_PRET_S)
    return serveur


def lire(serveur: Serveur, commande: str, fin: tuple[str, ...], motif: re.Pattern[str]) -> Etat:
    """Ce qu'une commande dit, ligne par ligne ; {@code fin} reconnaît une ligne de sa réponse."""
    debut = len(serveur.lignes)
    serveur.commande(commande, fin, 30)
    # La réponse tient en plusieurs lignes, écrites d'un trait.
    time.sleep(0.5)
    lus = (motif.search(ligne) for ligne in serveur.lignes[debut:])
    return {lu.group(1): lu.groups()[1:] for lu in lus if lu}


def releve(serveur: Serveur) -> dict[int, Etat]:
    """Ce que le natif sait de chaque assembly : ses creux et ses pièces."""
    etats: dict[int, Etat] = {}
    for n, *_ in ASSEMBLIES:
        creux = lire(serveur, f"axion deform {uuid_texte(n)} show", ("endommag", "No entity"), REGION)
        pieces = lire(serveur, f"axion damage {uuid_texte(n)} parts", (" %, ", "pas de pi", "No entity"), PIECE)
        etats[n] = {**creux, **pieces}
    return etats


def stable(serveur: Serveur, delai: float) -> dict[int, Etat]:
    """Le relevé une fois que deux de suite se valent : l'élastique d'un coup s'efface en quelques ticks."""
    fin = time.monotonic() + delai
    avant = releve(serveur)
    while time.monotonic() < fin:
        time.sleep(3)
        suivant = releve(serveur)
        if suivant == avant:
            return suivant
        avant = suivant
    raise RuntimeError(f"l'état des assemblies change encore après {delai:.0f} s")


def resume(etat: Etat) -> str:
    return " ; ".join(f"{nom} : {'/'.join(valeurs)}" for nom, valeurs in sorted(etat.items())) or "rien"


def main() -> int:
    SORTIES.mkdir(parents=True, exist_ok=True)
    prediction.effacer(MONDE)
    rapport = [f"Campagne T-1764 du {datetime.now().isoformat(timespec='seconds')}"]
    verdicts: list[bool] = []

    def constat(ok: bool, texte: str) -> None:
        verdicts.append(ok)
        rapport.append(("OK    " if ok else "ÉCHEC ") + texte)
        print(rapport[-1], flush=True)

    serveur = demarrer("arret-1-coups")
    try:
        serveur.commande("forceload add 0 0 15 15", ("Marked", "force loaded"), 60)
        for n, definition, (x, y, z), *_ in ASSEMBLIES:
            serveur.commande(f"axion spawn {definition} {x} {y} {z} {{UUID:[I;0,0,0,{n}]}}", (f"assembly {definition}",), 30)
        time.sleep(5)
        avant = stable(serveur, 60)
        serveur.commande("save-all flush", ("Saved the game",), 120)
        for n, _, _, (x, y, z), _ in ASSEMBLIES:
            serveur.commande(f"axion damage {uuid_texte(n)} hit {ENERGIE} {x} {y} {z}", ("AXION : impact",), 30)
        time.sleep(3)
        frappees = stable(serveur, 60)
        code = serveur.arreter()
    finally:
        prediction.arreter(serveur.processus)
    for n, definition, _, _, marque in ASSEMBLIES:
        constat(any(marque in nom and etat != avant[n].get(nom) for nom, etat in frappees[n].items()),
                f"{definition} : le coup la marque ({marque}) après la dernière sauvegarde — avant {resume(avant[n])} — après "
                + resume(frappees[n]))
    constat(code == 0, f"serveur arrêté par `stop` ({code})")

    serveur = demarrer("arret-2-relecture")
    try:
        time.sleep(5)
        relues = stable(serveur, 60)
        code = serveur.arreter()
    finally:
        prediction.arreter(serveur.processus)
    for n, definition, *_ in ASSEMBLIES:
        perdue = " : c'est l'état de la sauvegarde d'avant le coup" if relues[n] == avant[n] else ""
        constat(relues[n] == frappees[n], f"{definition} : relue comme elle était à l'arrêt — {resume(relues[n])}{perdue}")
    constat(code == 0, f"serveur relancé puis arrêté ({code})")
    return conclure(rapport, verdicts, SORTIES)


if __name__ == "__main__":
    sys.exit(main())

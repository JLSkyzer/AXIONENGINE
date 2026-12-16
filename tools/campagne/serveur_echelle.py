#!/usr/bin/env python3
"""Campagne ADR-207 D5 (tranche 5) : le fichier de surcharges du serveur, lu par un vrai serveur dédié.

Les GameTests de `EchelleDesDistancesGameTests` posent la source « serveur » par `AxionRuntime.onServerDistanceScales`, sans
passer par la ligne de `AxionForgeEntrypoint.serverDimensions` qui la tire du fichier. Cette campagne comble ce trou : elle
écrit un vrai `config/axion-server-overrides.toml` dans le dossier du serveur dédié (`runServer`), le laisse démarrer, puis
interroge `/axion dimension` par RCON et juge ce que le serveur en dit :

- l'overworld a l'échelle 10 (axes horizontaux, fondu de 20 à 80 blocs) et sa source est « fichier de surcharges du serveur » ;
- le Nether a l'échelle 100,5 sur tous les axes (fondu de 8 à 40) ;
- le journal de démarrage a dit les deux surcharges appliquées ;
- une dimension sans surcharge (l'End) n'a aucune échelle.

Le fichier du serveur et son `server.properties` sont remis comme ils étaient, vainqueur ou non.

Usage : python tools/campagne/serveur_echelle.py   (JAVA_HOME doit désigner un JDK 17)
"""

from __future__ import annotations

import os
import secrets
import socket
import struct
import subprocess
import sys
import time
from pathlib import Path

RACINE = Path(__file__).resolve().parents[2]
GRADLE = RACINE / ("gradlew.bat" if os.name == "nt" else "gradlew")
DOSSIER = RACINE / ".runs/server"
JOURNAL = DOSSIER / "logs/latest.log"
SURCHARGES = DOSSIER / "config/axion-server-overrides.toml"
PROPRIETES = DOSSIER / "server.properties"
SORTIES = RACINE / ".runs/campagne/serveur-echelle"

PORT_RCON = 25575
PRET_S = 300

FICHIER = """[dimensions."minecraft:overworld"]
scale = 10
near = 20
far = 80

[dimensions."minecraft:the_nether"]
scale = 100.5
axes = "all"
near = 8
far = 40
"""

# Ce que le serveur doit dire, ligne à ligne, de chaque dimension.
ATTENDU = {
    "minecraft:overworld": ["échelle des distances : 10, axes horizontaux, fondu de 20 à 80 blocs — source : fichier de surcharges du serveur"],
    "minecraft:the_nether": ["échelle des distances : 100.50, axes tous, fondu de 8 à 40 blocs — source : fichier de surcharges du serveur"],
    "minecraft:the_end": ["échelle des distances : aucune, 1 bloc = 1 mètre partout"],
}
JOURNAL_ATTENDU = [
    'surcharge appliquée — dimensions."minecraft:overworld" : échelle des distances 10.0 sur horizontal, fondu de 20.0 à 80.0 blocs',
    'surcharge appliquée — dimensions."minecraft:the_nether" : échelle des distances 100.5 sur all, fondu de 8.0 à 40.0 blocs',
]


def rcon(sock: socket.socket, identifiant: int, genre: int, corps: str) -> tuple[int, str]:
    """Envoie un paquet RCON et rend (identifiant, texte) de la réponse."""
    donnees = struct.pack("<ii", identifiant, genre) + corps.encode("utf-8") + b"\x00\x00"
    sock.sendall(struct.pack("<i", len(donnees)) + donnees)
    entete = b""
    while len(entete) < 4:
        morceau = sock.recv(4 - len(entete))
        if not morceau:
            raise RuntimeError("RCON : connexion fermée")
        entete += morceau
    (longueur,) = struct.unpack("<i", entete)
    reponse = b""
    while len(reponse) < longueur:
        morceau = sock.recv(longueur - len(reponse))
        if not morceau:
            raise RuntimeError("RCON : réponse tronquée")
        reponse += morceau
    ident, _ = struct.unpack("<ii", reponse[:8])
    return ident, reponse[8:-2].decode("utf-8", "replace")


def lire_journal() -> str:
    """Le journal du serveur : écrit dans le jeu de caractères de la console (cp1252 sous Windows), pas en UTF-8."""
    octets = JOURNAL.read_bytes()
    try:
        return octets.decode("utf-8")
    except UnicodeDecodeError:
        return octets.decode("cp1252", "replace")


def regler_proprietes(mot_de_passe: str) -> str | None:
    """Active RCON dans server.properties pour cet essai ; rend le texte d'avant (None si le fichier n'existait pas)."""
    avant = PROPRIETES.read_text("utf-8") if PROPRIETES.exists() else None
    lignes = avant.splitlines() if avant else []
    voulu = {"enable-rcon": "true", "rcon.port": str(PORT_RCON), "rcon.password": mot_de_passe,
             "server-port": "25599", "online-mode": "false"}
    vus = set()
    for i, ligne in enumerate(lignes):
        cle = ligne.split("=", 1)[0]
        if cle in voulu:
            lignes[i] = f"{cle}={voulu[cle]}"
            vus.add(cle)
    lignes += [f"{cle}={valeur}" for cle, valeur in voulu.items() if cle not in vus]
    PROPRIETES.parent.mkdir(parents=True, exist_ok=True)
    PROPRIETES.write_text("\n".join(lignes) + "\n", encoding="utf-8")
    return avant


def arreter(processus: subprocess.Popen) -> None:
    if processus.poll() is not None:
        return
    if os.name == "nt":
        subprocess.run(["taskkill", "/T", "/F", "/PID", str(processus.pid)], capture_output=True)
    else:
        processus.kill()
    processus.wait(timeout=60)


def jouer() -> list[str]:
    """Joue la campagne ; rend les verdicts, une ligne chacun."""
    SORTIES.mkdir(parents=True, exist_ok=True)
    verdicts: list[str] = []
    mot_de_passe = secrets.token_hex(12)
    fichier_avant = SURCHARGES.read_bytes() if SURCHARGES.exists() else None
    proprietes_avant = None
    serveur = None
    try:
        proprietes_avant = regler_proprietes(mot_de_passe)
        SURCHARGES.parent.mkdir(parents=True, exist_ok=True)
        SURCHARGES.write_text(FICHIER, encoding="utf-8")
        JOURNAL.unlink(missing_ok=True)
        environnement = {k: v for k, v in os.environ.items() if not k.startswith("AXION_ESSAI_")}
        with open(SORTIES / "serveur.log", "w", encoding="utf-8") as sortie:
            serveur = subprocess.Popen([str(GRADLE), ":axion-mod:runServer"], cwd=RACINE, env=environnement,
                                       stdin=subprocess.DEVNULL, stdout=sortie, stderr=subprocess.STDOUT)
        debut = time.monotonic()
        while not (JOURNAL.exists() and "Done (" in lire_journal()):
            if serveur.poll() is not None or time.monotonic() - debut > PRET_S:
                raise RuntimeError(f"serveur pas prêt (voir {SORTIES / 'serveur.log'})")
            time.sleep(1)
        journal = lire_journal()
        for ligne in JOURNAL_ATTENDU:
            verdicts.append(("réussi" if ligne in journal else "ÉCHOUÉ") + f" : journal de démarrage — « {ligne} »")
        with socket.create_connection(("127.0.0.1", PORT_RCON), timeout=30) as sock:
            ident, _ = rcon(sock, 1, 3, mot_de_passe)
            if ident == -1:
                raise RuntimeError("RCON : mot de passe refusé")
            sorties = []
            for dimension, lignes in ATTENDU.items():
                _, texte = rcon(sock, 2, 2, f"axion dimension {dimension}")
                sorties.append(f"--- {dimension}\n{texte}")
                for ligne in lignes:
                    verdicts.append(("réussi" if ligne in texte else "ÉCHOUÉ")
                                    + f" : /axion dimension {dimension} — « {ligne} »")
            (SORTIES / "commandes.txt").write_text("\n".join(sorties) + "\n", encoding="utf-8")
            rcon(sock, 3, 2, "stop")
        try:
            serveur.wait(timeout=60)
        except subprocess.TimeoutExpired:
            pass
    finally:
        if serveur is not None:
            arreter(serveur)
        # Le fichier d'un essai ne reste pas : la prochaine campagne de prédiction lirait cette échelle.
        if fichier_avant is None:
            SURCHARGES.unlink(missing_ok=True)
        else:
            SURCHARGES.write_bytes(fichier_avant)
        if proprietes_avant is not None:
            PROPRIETES.write_text(proprietes_avant, encoding="utf-8")
        else:
            PROPRIETES.unlink(missing_ok=True)
    return verdicts


def main() -> int:
    try:
        verdicts = jouer()
    except RuntimeError as faute:
        print(f"ÉCHEC : {faute}")
        return 1
    echecs = 0
    for ligne in verdicts:
        print(ligne)
        echecs += 0 if ligne.startswith("réussi") else 1
    print("campagne du fichier de surcharges : " + ("réussie" if echecs == 0 else f"{echecs} échec(s)"))
    return 0 if echecs == 0 else 1


if __name__ == "__main__":
    sys.exit(main())

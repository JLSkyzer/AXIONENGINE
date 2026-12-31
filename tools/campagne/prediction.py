#!/usr/bin/env python3
"""Campagne T-415 / T-416 (ADR-168, 6e) : la prédiction sous latence injectée, par l'essai à deux processus.

Pour chaque réglage, un vrai serveur dédié (`runServer`, sous `AXION_ESSAI_PREDICTION=1`) pose le véhicule et y
assoit le premier joueur ; un vrai client (`runEssaiClientPrediction`) se connecte par le relais de latence de
développement, conduit par ses touches, puis écrit son rapport (`EssaiPrediction`, contenu de développement). Le
rapport porte les deux verdicts, que cette campagne relit :

- T-415, « prédiction : réponse immédiate du véhicule piloté » : le véhicule prédit répond au plus un tick après
  l'appui, sans attendre l'aller-retour du serveur, et la prédiction tient pendant la seconde qui suit. Répondre : sa
  position horizontale s'écarte d'au moins 0,25 mm de celle de l'appui (A76, `ReponsePredite`) — le rebond vertical d'un
  véhicule qui se réveille ne compte pas ;
- T-416, « réconciliation : correction douce » : des corrections sont rejouées, et aucune image ne dessine le
  véhicule plus de 5 cm au-delà du trajet que sa vitesse explique ;
- DEPART (T-1104) : avant l'appui, le monde prédit reste à 5 cm au plus de l'état du serveur. Avec --loin, la piste est
  hors des chunks du point d'apparition : le véhicule arrive chez le client avant son chunk, le cas qui faisait bondir le
  monde prédit (sur la piste d'origine, selon la graine du monde : une passe sur deux ou trois).

Un client simulé dans le serveur de GameTests ne peut pas avoir son monde prédit (un contexte natif par processus,
R-450, précision 6c d'ADR-168) : d'où deux processus, et une campagne hors de la CI, qui ouvre une fenêtre de jeu.

Avec --recharge, le serveur recharge les definitions pendant la conduite — le véhicule remplacé par un autre, deux fois
plus lourd — et le client juge ce qu'il en suit (verdict RECHARGE, ADR-175 D5).
Avec --gel, le serveur fige le véhicule en pleine conduite puis le rend, et le client juge sa prédiction (verdict GEL,
ADR-183 D3). Avec --tp, il le téléporte au loin en pleine conduite (verdict TP, ADR-183 D2).

Avec --loin X (ADR-207, tranche 3), toute la piste est posée X blocs à l'est (un multiple de 16) : le serveur et le client
y rebasent leurs mondes. Rejoué à 0 puis à 1 000 000, l'essai doit rendre les mêmes verdicts, et des nombres de corrections
égales, rejouées et acceptées proches (le rapport les porte).

Avec --longue BLOCS (ADR-207, tranche 5), la piste est droite et longue de BLOCS blocs (au moins 1 350) : le conducteur roule
sans virer plus de 1 100 blocs, au-delà du seuil de rebasage (1 024), serveur et client prédit rebasent en route ; T-415, T-416 et le
verdict LONGUE (distance parcourue, prédiction encore ouverte à l'arrivée, nombre de tracés de l'overlay clusters relevé). Rien ne force
le chargement de la piste : elle juge aussi qu'une tuile posée faute de chunk est rebâtie (ADR-125, précision du 2026-12-17).

Avec --eloigne (ADR-207, tranche 5), le serveur pose en plus un joueur simulé dans un second véhicule à 100 000 blocs de la
piste : deux joueurs éloignés sur un vrai serveur dédié, deux grappes de simulation ; T-415, T-416 (le conducteur réel) et le verdict
ELOIGNE (le serveur dit `/axion dimension` dans son journal : au moins deux grappes).

Avec --echelle FACTEUR, il change l'échelle du véhicule en pleine conduite (ADR-189) : T-415, T-416 et le verdict ECHELLE
— le client voit le facteur, dessine la taille nouvelle, rouvre son monde prédit sur la variante — valent tous les trois.

Avec --distances FACTEUR (ADR-207 D5), le serveur donne au véhicule cette échelle des distances, entière à 4 blocs de tout :
un engin qui vole (`AXION_ESSAI_VEHICULE=axion:example/helicopter --siege pilote`) la prend en montant. Le verdict DISTANCES
dit que l'échelle a été atteinte et que la position prédite reste celle du serveur au même pas.

Avec --observateur en plus de --recharge (CAP-33), un second client regarde le conducteur en spectateur et juge ce qu'il
voit de la reliure (verdict RELIURE_VUE, `RegardDeReliure`).

Avec --passager (CAP-14), un joueur simulé se tient sur le toit pendant la conduite ; en plus de T-415 et T-416, le
verdict PASSAGER dit à quelle vitesse le monde prédit pose son proxy. --passager-temoin joue la même piste sans lui, pour
lire l'effet. Dans les deux, l'obstacle est garé de côté.

Avec --couplage (CAP-34), le véhicule est celui à deux disques couplés par un engrenage : T-415, T-416 et le verdict
COUPLAGE — les disques tournent, et le monde prédit les porte comme le serveur, écart du couplage compris. Comme avec
--passager, la conduite y attend une prédiction qui tient : un client figé à son premier rendu part d'une latence qui
dépasse la coupure à l'appui (relevé à 410 ms le 2026-12-11).

Avec --levier (ADR-208, tranche 3), le véhicule est celui à manette des gaz (`axion:test/vehicule_levier`) : le client
ne touche pas à l'accélérateur, il monte la manette, la lâche, la redescend ; seul le verdict LEVIER compte — la manette
monte dans la prédiction avant le serveur et aucune correction ne dément sa position.

Avec --bras (ADR-216), le véhicule est la pelleteuse d'exemple : les mêmes touches mènent la variable de sa flèche, qu'un
servo suit ; verdicts LEVIER (la variable) et BRAS — l'angle du bras prédit est celui du serveur au même pas.

Avec --souris (ADR-208, tranche 4), la même manette se mène à la souris (`axion:test/vehicule_souris`) : verdict
SOURIS — le levier monte et redescend, la caméra ne tourne pas sous la souris tenue, le regard libre la rend, et le
serveur renvoie le regard du conducteur.

Avec --luge (ADR-204), le véhicule est la luge à réaction d'exemple, sans roue, sur une piste entière de glace tassée,
l'obstacle garé de côté. Avec --forces (ADR-204 D7), le serveur attache un contrôleur qui pousse le véhicule de côté ; en
plus de T-415 et T-416, le verdict FORCES dit que le client qui prédit calcule ces forces et s'accorde avec le serveur.

Avec --moto (ADR-215, tranche 3), le véhicule est la moto d'exemple, un deux-roues qui tient par son équilibre déclaré :
le pilote part, vire et se penche dans le monde prédit comme au serveur ; T-415 et T-416 s'y jugent comme ailleurs.

Avec --marcheur (ADR-219, D8 ; chantier 12, suite), le véhicule est un marcheur d'exemple — le quadrupède, le bipède, ou
le marcheur à commande (`axion:test/marcheur_pilote`, dont l'avance et le virage viennent de sources que le client calcule
comme le serveur, `LegSync`) — mené au clavier : il part, passe du pas au trot et vire. T-415 et T-416 s'y jugent comme
ailleurs ; le verdict MARCHE dit que le monde prédit a porté les pattes comme le serveur au même pas (allure, phase du
cycle, appuis, pieds posés, commande) et qu'aucun écart ne grandit.

Avec --train (CAP-100, ADR-228), le véhicule est celui dont les quatre roues escamotables se replient à l'accélérateur
(`axion:test/vehicule_train_pilote`) ; en plus de T-415 et T-416, le verdict TRAIN dit que le monde prédit a rangé et
ressorti les roues comme le serveur au même pas.

Avec --vitesse V (CAP-107, ADR-211 D9, T-1233), le véhicule est l'engin rapide de test (`axion:test/engin_rapide` : 160 kg, sans
pesanteur ni roue, 12 000 N de poussée, `max_speed` de 1 200), posé sur le haut du monde, à 290 blocs de haut. Le serveur force sa
vitesse maximale à V m/s par l'API (cause `axion:essai`) et relève au besoin le plafond de la dimension (680 m/s) ; le client le
conduit tout droit, l'accélérateur à fond, jusqu'à V, l'y tient cent ticks (cinq secondes) puis lâche. En plus de T-415 et T-416, le
verdict VITESSE dit que le monde prédit a tenu V, que la prédiction ne s'est pas coupée, que ses états sont restés à 5 cm de ceux du
serveur au même pas et que la limite annoncée au client est V. Le terrain devant l'engin n'est pas jugé, il est mesuré, des deux côtés :
le client (colonnes de chunks chargées devant lui) dans le rapport, le serveur (travail de chaque tick, chunk chargé devant lui, arrêts
de R-648 et R-649) à la dernière ligne de son journal ; la campagne les imprime sous « MESURE ». Sans --terrain-genere, le terrain neuf se
génère au fil du vol, comme pour un joueur ; avec, le serveur génère d'abord tout le couloir (la piste, puis la ligne droite que l'engin
va faire, sur la distance d'affichage de chaque côté) avant d'asseoir le conducteur, mais le laisse se décharger : le serveur le relit sur
disque au fil du vol, ce qui est le cas d'un joueur sur un monde déjà exploré. Avec --terrain-charge, ce couloir reste en plus chargé du
début à la fin : le serveur n'a ni à le lire ni à le générer, et ce qui reste à la prédiction est ce que le client reçoit du serveur à cette
vitesse. Un client qui n'a pas encore le chunk où se trouve son véhicule coupe sa prédiction (R-640) : la mesure du terrain vu du client dit
combien de ticks cela a duré.

Avec --charge KG (ADR-217 D7, CAP-34), le véhicule est le tombereau chenillé d'exemple (ou `AXION_ESSAI_VEHICULE`), sa
première charge portée posée à KG kilogrammes avant la montée, puis à la moitié en pleine conduite. T-415 et T-416 s'y
jugent comme ailleurs ; le verdict CHARGE dit que le monde prédit a pesé la charge annoncée à chaque pas, et que la
conduite chargée s'accorde avec le serveur au même pas.

L'appui attend un client prêt : aucun écran ouvert, la prédiction tenue et aucun calage pendant quarante ticks. --calage MS
et --ecran TICKS rejouent à coup sûr ce qu'une machine chargée fait au client à la connexion, et --appui-fixe rend l'appui à
tick fixe : ensemble, ils sont le témoin de cette attente, et T-415 doit y échouer.

Avec --canot ou --sous-marin (ADR-213, tranche 5), le véhicule est le canot ou le sous-marin d'exemple, sur un canal de
quatre blocs d'eau, l'obstacle garé de côté : il flotte et avance à l'hélice dans le monde prédit comme au serveur ; T-415
et T-416 s'y jugent comme ailleurs, T-415 à la montée du propulseur prédit et à l'écart au serveur au même pas quand l'eau balance
déjà l'engin à l'appui (A390). L'eau entre dans le monde prédit par les tuiles du client.

Avec --remorque, un véhicule en tire un autre à la corde — avec --luge, une luge tire une luge (ADR-204, CAP-37) — et le
verdict ENSEMBLE dit que le monde prédit a porté les deux.

Avec --citerne (CAP-102, ADR-229), la remorque est une citerne qui verse dans la réserve du véhicule pendant la conduite ;
le verdict ALIMENTATION dit que le contenu prédit suit celui du serveur au même pas.

Avec --choc (A415, ADR-240), le buggy d'exemple, contact mis et première passée, percute un mur que le serveur dresse devant lui : le verdict CHOC dit que la
bosse est dans ce que dessine le client distant, et CHAMP que son champ de déformation est celui du serveur, une fois arrêté.
Avec --instantanes en plus (A431), le serveur envoie le champ au lieu des chocs, comme à un client hors de la matrice validée ; le verdict MODE
dit qu'il l'a fait.

Avec --sol-mixte, les roues gauches passent un tronçon sur deux sur de la glace (ADR-180) : les verdicts T-415 et T-416
valent sur ce sol, et le rapport dit les sections à plusieurs matériaux que le client coupe.

Avec --energie (ADR-176), le véhicule est celui à démarreur et réservoir, sous la pluie ; le client met le contact
avant d'accélérer et juge en plus les verdicts ENERGIE — le contact prédit avant la réponse du serveur, la masse du
carburant dans le monde prédit — et MOUILLE — le mouillé que la prédiction lit. Seuls ces deux verdicts comptent :
T-415 et T-416 se jugent sur leur véhicule de référence, au sec ; plus lourd et sur route mouillée, celui-ci démarre
plus lentement.

Usage : python tools/campagne/prediction.py [--reglage LATENCE:GIGUE ...]   (JAVA_HOME doit désigner un JDK 17)
Défaut : 100 ms par sens et 20 ms de gigue (un aller-retour de 200 ms au moins, celui de T-413), puis 50:20.
Le véhicule est celui de l'essai, `axion:test/vehicule`, sauf `AXION_ESSAI_VEHICULE` dans l'environnement.
"""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import time
from pathlib import Path

RACINE = Path(__file__).resolve().parents[2]
GRADLE = RACINE / ("gradlew.bat" if os.name == "nt" else "gradlew")
JOURNAL_SERVEUR = RACINE / ".runs/server/logs/latest.log"
MONDE = RACINE / ".runs/server/essai-prediction"
ESSAI = RACINE / ".runs/essai-prediction"
RAPPORT = ESSAI / "rapport-prediction.txt"
SORTIES = RACINE / ".runs/campagne/prediction"
OBSERVATEUR = RACINE / ".runs/essai-observateur"
RAPPORT_REGARD = OBSERVATEUR / "rapport-regard.txt"

SERVEUR_PRET_S = 300
PROPRIETES_SERVEUR = RACINE / ".runs/server/server.properties"
# Ce que l'essai exige du serveur dédié : le port où le relais de latence le joint (EssaiPrediction.PORT), pas de compte
# Mojang pour un joueur d'essai, et rien qui dérange la conduite. Le fichier d'un autre lancement (le défaut du jeu :
# port 25565, mode en ligne) y a fait échouer toute une campagne, « Connection refused », le 2026-12-16.
REGLAGES_SERVEUR = {"server-port": "25599", "online-mode": "false", "difficulty": "peaceful", "spawn-monsters": "false"}


def lire_journal() -> str:
    """
    Le journal du serveur dédié. Java 17 l'écrit dans l'encodage du système : UTF-8 sur une machine, la page de code de
    Windows sur une autre, où « à » lu en UTF-8 faisait échouer VOIE sans défaut (mini PC, 2026-12-23).
    """
    octets = JOURNAL_SERVEUR.read_bytes()
    try:
        return octets.decode("utf-8")
    except UnicodeDecodeError:
        return octets.decode("cp1252", "replace")


def regler_serveur() -> None:
    """Pose dans server.properties les réglages de l'essai, sans toucher au reste du fichier."""
    lignes = PROPRIETES_SERVEUR.read_text("utf-8").splitlines() if PROPRIETES_SERVEUR.exists() else []
    vus = set()
    for i, ligne in enumerate(lignes):
        cle = ligne.split("=", 1)[0]
        if cle in REGLAGES_SERVEUR:
            lignes[i] = f"{cle}={REGLAGES_SERVEUR[cle]}"
            vus.add(cle)
    lignes += [f"{cle}={valeur}" for cle, valeur in REGLAGES_SERVEUR.items() if cle not in vus]
    PROPRIETES_SERVEUR.parent.mkdir(parents=True, exist_ok=True)
    PROPRIETES_SERVEUR.write_text("\n".join(lignes) + "\n", encoding="utf-8")
CLIENT_MAX_S = 900
# Ce que le serveur d'avant peut encore mettre à rendre les fichiers de son monde.
EFFACEMENT_S = 60
SERVEUR_FIN_S = 60
VERDICTS = ("T-415", "T-416", "DEPART")
# Les marcheurs de --marcheur : le quadrupède et le bipède d'exemple, et un marcheur dont l'avance et le virage sont des
# sources (`vehicle.throttle`, `vehicle.steer`) : le client les calcule comme le serveur (LegSync, ADR-219 D9).
MARCHEURS = {"quadrupede": "axion:example/quadruped", "bipede": "axion:example/biped",
             "pilote": "axion:test/marcheur_pilote"}


def effacer(monde: Path) -> None:
    """Efface un monde d'essai en entier, ou lève : un fichier encore tenu par le serveur d'avant y laisserait ses véhicules."""
    fin = time.monotonic() + EFFACEMENT_S
    while monde.exists():
        shutil.rmtree(monde, ignore_errors=True)
        if not monde.exists():
            return
        if time.monotonic() > fin:
            restes = [str(f.relative_to(monde)) for f in monde.rglob("*") if f.is_file()]
            raise RuntimeError(f"{monde} n'est pas effacé après {EFFACEMENT_S} s, tenu par un autre processus : {restes[:5]}")
        time.sleep(1)


def arreter(processus: subprocess.Popen) -> None:
    """Arrête un lancement de Gradle et tout ce qu'il a lancé, s'il tourne encore."""
    if processus.poll() is not None:
        return
    if os.name == "nt":
        subprocess.run(["taskkill", "/T", "/F", "/PID", str(processus.pid)], capture_output=True)
    else:
        processus.kill()
    processus.wait(timeout=60)


def essai(latence: int, gigue: int, film: bool = False, recharge: bool = False,
          sol_mixte: bool = False, energie: bool = False, gel: bool = False,
          tp: bool = False, echelle: float = 0.0, passager: str = "", observateur: bool = False,
          couplage: bool = False, luge: bool = False, forces: bool = False,
          remorque: bool = False, loin: int = 0, longue: int = 0, eloigne: bool = False,
          levier: bool = False, souris: bool = False, moto: bool = False, eau: str = "",
          bras: bool = False, siege: str = "", marcheur: str = "",
          rails: bool = False, passe: int = 0, charge: int = 0,
          appui_fixe: bool = False, calage: int = 0, ecran: int = 0,
          distances: float = 0.0, citerne: bool = False, train: bool = False, vitesse: float = 0.0,
          terrain_genere: bool = False, terrain_charge: bool = False, profil: bool = False, choc: bool = False,
          instantanes: bool = False) -> dict[str, str]:
    """Joue un essai à deux processus ; rend le verdict de chaque test, ou lève RuntimeError."""
    SORTIES.mkdir(parents=True, exist_ok=True)
    defaut = ("axion:test/vehicule_reservoir" if energie else "axion:test/vehicule_engrenage" if couplage
              else "axion:test/vehicule_train_pilote" if train
              else "axion:test/vehicule_souris" if souris
              else "axion:example/excavator" if bras
              else "axion:test/vehicule_levier" if levier else "axion:test/vehicule")
    pose = os.environ.get("AXION_ESSAI_VEHICULE", defaut)
    if vitesse:
        pose = "axion:test/engin_rapide"
    elif luge:
        pose = "axion:test/luge_attelee" if remorque else "axion:example/jet_sled"
    elif moto:
        pose = "axion:example/moto"
    elif marcheur:
        pose = MARCHEURS[marcheur]
    elif rails:
        pose = "axion:example/rail_locomotive"
    elif charge:
        pose = os.environ.get("AXION_ESSAI_VEHICULE", "axion:example/crawler_dumper")
    elif choc:
        pose = os.environ.get("AXION_ESSAI_VEHICULE", "axion:example/buggy")
    elif eau:
        pose = {"canot": "axion:example/canoe", "sous_marin": "axion:example/submarine"}[eau]
    elif remorque:
        pose = "axion:test/remorqueuse_alimentee" if citerne else "axion:test/remorqueuse"
    vehicule = pose.rsplit("/", 1)[-1]
    nom = f"{vehicule}-{latence}-{gigue}" + (f"-loin{loin}" if loin else "") + (f"-longue{longue}" if longue else "") + ("-eloigne" if eloigne else "") + ("-mixte" if sol_mixte else "") + ("-forces" if forces else "") + ("-remorque" if remorque else "") + (f"-charge{charge}" if charge else "") + ("-appuifixe" if appui_fixe else "") + (
        f"-calage{calage}" if calage else "") + (f"-ecran{ecran}" if ecran else "") + (
        f"-distances{distances:g}" if distances else "") + (
        {"": "", "1": "-passager", "temoin": "-passager-temoin"}[passager]) + (f"-vitesse{vitesse:g}" if vitesse else "") + ("-choc" if choc else "") + ("-instantanes" if instantanes else "") + ("-genere" if terrain_genere and not terrain_charge else "") + ("-tenu" if terrain_charge else "") + (f"-p{passe}" if passe else "")
    for fichier in (JOURNAL_SERVEUR, RAPPORT):
        fichier.unlink(missing_ok=True)
    # Un monde neuf : les véhicules d'un essai d'avant, que le journal latéral rend, heurtaient le nouveau à sa pose
    # avant que l'essai ne les retire — posé 5 cm à côté, 73 % de corrections démenties (2026-12-05).
    effacer(MONDE)
    # Les défauts du dépôt, pas une configuration générée par un lancement d'avant : un budget de rejeu de 2 ms, resté
    # d'un fichier du 2026-11-13, a faussé une campagne entière. Chaque côté régénère les siens au démarrage.
    for dossier in (RACINE / ".runs/server/config", ESSAI / "config"):
        for fichier in ("axion-common.toml", "axion-client.toml", "axion-server.toml"):
            (dossier / fichier).unlink(missing_ok=True)
    if instantanes:
        # Forge complète le reste du fichier par les défauts.
        configuration = RACINE / ".runs/server/config/axion-common.toml"
        configuration.parent.mkdir(parents=True, exist_ok=True)
        configuration.write_text('[net]\ndeform_replication = "snapshot"\n', encoding="utf-8")
    environnement = dict(os.environ, AXION_ESSAI_PREDICTION="1", AXION_ESSAI_VEHICULE=pose,
                         AXION_ESSAI_LOIN=str(loin), AXION_ESSAI_LONGUE=str(longue))
    # Le client lit le même décalage ; il ne reçoit pas le reste de l'environnement du serveur.
    environnement_client = dict(os.environ, AXION_ESSAI_LOIN=str(loin), AXION_ESSAI_LONGUE=str(longue))
    environnement.pop("AXION_ESSAI_LEVIER", None)
    if levier or souris or bras:
        environnement["AXION_ESSAI_LEVIER"] = "1"
    environnement.pop("AXION_ESSAI_RAILS", None)
    if rails:
        environnement["AXION_ESSAI_RAILS"] = "1"
    environnement.pop("AXION_ESSAI_CHARGE", None)
    if charge:
        environnement["AXION_ESSAI_CHARGE"] = str(charge)
    environnement.pop("AXION_ESSAI_ELOIGNE", None)
    if eloigne:
        environnement["AXION_ESSAI_ELOIGNE"] = "1"
    environnement.pop("AXION_ESSAI_RECHARGE", None)
    if recharge:
        environnement["AXION_ESSAI_RECHARGE"] = "1"
    environnement.pop("AXION_ESSAI_SOL_MIXTE", None)
    if sol_mixte:
        environnement["AXION_ESSAI_SOL_MIXTE"] = "1"
    for variable in ("AXION_ESSAI_SIEGE", "AXION_ESSAI_GLACE", "AXION_ESSAI_REMORQUE_DEFINITION", "AXION_ESSAI_EAU",
                     "AXION_ESSAI_CITERNE", "AXION_ESSAI_VITESSE", "AXION_ESSAI_TERRAIN_GENERE"):
        environnement.pop(variable, None)
    if vitesse:
        environnement["AXION_ESSAI_SIEGE"] = "pilote"
        environnement["AXION_ESSAI_VITESSE"] = f"{vitesse:g}"
        if terrain_charge:
            environnement["AXION_ESSAI_TERRAIN_GENERE"] = "2"
        elif terrain_genere:
            environnement["AXION_ESSAI_TERRAIN_GENERE"] = "1"
    if profil:
        environnement["AXION_ESSAI_PROFIL"] = "1"
    if siege:
        environnement["AXION_ESSAI_SIEGE"] = siege
    if eau:
        environnement["AXION_ESSAI_SIEGE"] = "pilote"
        environnement["AXION_ESSAI_EAU"] = "1"
    if luge:
        environnement["AXION_ESSAI_SIEGE"] = "pilote"
        environnement["AXION_ESSAI_GLACE"] = "1"
    if moto:
        environnement["AXION_ESSAI_SIEGE"] = "pilote"
    if marcheur:
        # Leur siège s'appelle « conducteur », comme celui du véhicule d'essai : le serveur y assoit le joueur.
        environnement["AXION_ESSAI_SIEGE"] = "conducteur"
    if forces:
        environnement["AXION_ESSAI_CONTROLEUR"] = "axion:test/zigzag"
    if remorque:
        environnement["AXION_ESSAI_REMORQUE"] = "1"
        if luge:
            environnement["AXION_ESSAI_REMORQUE_DEFINITION"] = pose
        elif citerne:
            environnement["AXION_ESSAI_REMORQUE_DEFINITION"] = "axion:test/remorque_ravitailleuse"
            environnement["AXION_ESSAI_CITERNE"] = "1"
    environnement.pop("AXION_ESSAI_PLUIE", None)
    if energie:
        environnement["AXION_ESSAI_PLUIE"] = "1"
    environnement.pop("AXION_ESSAI_GEL", None)
    if gel:
        environnement["AXION_ESSAI_GEL"] = "1"
    environnement.pop("AXION_ESSAI_TP", None)
    if tp:
        environnement["AXION_ESSAI_TP"] = "1"
    environnement.pop("AXION_ESSAI_CHOC", None)
    if choc:
        environnement["AXION_ESSAI_CHOC"] = "1"
    environnement.pop("AXION_ESSAI_REGARD", None)
    if observateur:
        environnement["AXION_ESSAI_REGARD"] = "1"
        RAPPORT_REGARD.unlink(missing_ok=True)
        for fichier in ("axion-common.toml", "axion-client.toml", "axion-server.toml"):
            (OBSERVATEUR / "config" / fichier).unlink(missing_ok=True)
    environnement.pop("AXION_ESSAI_PASSAGER", None)
    if passager:
        environnement["AXION_ESSAI_PASSAGER"] = passager
    environnement.pop("AXION_ESSAI_ECHELLE", None)
    if echelle:
        environnement["AXION_ESSAI_ECHELLE"] = str(echelle)
    environnement.pop("AXION_ESSAI_DISTANCES", None)
    if distances:
        environnement["AXION_ESSAI_DISTANCES"] = str(distances)
    if film:
        # Le serveur d'un essai filmé met le temps au clair ; le client filme (Tournage, tools/film/encoder.py).
        environnement["AXION_ESSAI_FILM"] = "1"
        # Les images d'un film d'avant : le renommage des images en double s'y heurtait, et le client, ralenti, perdait
        # sa prédiction (2026-11-18).
        shutil.rmtree(ESSAI / "axion-film", ignore_errors=True)
    regler_serveur()
    with open(SORTIES / f"serveur-{nom}.log", "w", encoding="utf-8") as sortie:
        # Une entrée propre à chaque lancement : héritant du même tube, le client attendait que le serveur, qui
        # lit le sien, s'arrête (2026-12-05).
        serveur = subprocess.Popen([str(GRADLE), ":axion-mod:runServer"], cwd=RACINE, env=environnement,
                                   stdin=subprocess.DEVNULL, stdout=sortie, stderr=subprocess.STDOUT)
    regard = None
    sortie_regard = None
    try:
        debut = time.monotonic()
        while not (JOURNAL_SERVEUR.exists() and "Done (" in lire_journal()):
            if serveur.poll() is not None or time.monotonic() - debut > SERVEUR_PRET_S:
                raise RuntimeError(f"serveur pas prêt (voir {SORTIES / f'serveur-{nom}.log'})")
            time.sleep(1)
        if observateur:
            sortie_regard = open(SORTIES / f"regard-{nom}.log", "w", encoding="utf-8")
            regard = subprocess.Popen([str(GRADLE), ":axion-mod:runEssaiClientObservateur", "-PessaiRegard"],
                                      cwd=RACINE, stdin=subprocess.DEVNULL, stdout=sortie_regard,
                                      stderr=subprocess.STDOUT)
            # Le conducteur n'arrive qu'après : le serveur attend les deux, et lui compte ses secondes au volant.
            while "Observateur joined the game" not in lire_journal():
                if regard.poll() is not None or time.monotonic() - debut > SERVEUR_PRET_S + CLIENT_MAX_S:
                    raise RuntimeError(f"observateur jamais entré (voir {SORTIES / f'regard-{nom}.log'})")
                time.sleep(1)
        with open(SORTIES / f"client-{nom}.log", "w", encoding="utf-8") as sortie:
            commande = [str(GRADLE), ":axion-mod:runEssaiClientPrediction", f"-PessaiLatence={latence}",
                        f"-PessaiGigue={gigue}"] + (["-PessaiFilm"] if film else []) + (
                            ["-PessaiRecharge", "-PessaiProlonger=3"] if recharge else []) + (
                            ["-PessaiPassager"] if passager == "1" else []) + (
                            ["-PessaiForces"] if forces else []) + (
                            ["-PessaiLevier", "-PessaiAttenteStable"] if levier else []) + (
                            ["-PessaiSouris", "-PessaiAttenteStable"] if souris else []) + (
                            ["-PessaiBras", "-PessaiAttenteStable"] if bras else []) + (
                            ["-PessaiRails", "-PessaiAttenteStable", "-PessaiProlonger=2"] if rails else []) + (
                            ["-PessaiRemorque"] if remorque else []) + (
                            ["-PessaiCiterne"] if citerne else []) + (
                            [f"-PessaiVitesse={vitesse:g}"] if vitesse else []) + (
                            [f"-PessaiCharge={charge}"] if charge else []) + (
                            ["-PessaiAppuiFixe"] if appui_fixe else []) + (
                            [f"-PessaiCalage={calage}"] if calage else []) + (
                            [f"-PessaiEcran={ecran}"] if ecran else []) + (
                            ["-PessaiAttenteStable"] if passager or couplage else []) + (
                            ["-PessaiGel", "-PessaiProlonger=3"] if gel else []) + (
                            ["-PessaiTp", "-PessaiProlonger=3"] if tp else []) + (
                            ["-PessaiChoc", "-PessaiRapports=1", "-PessaiProlonger=3"] if choc else []) + (
                            [f"-PessaiEchelle={echelle}", "-PessaiProlonger=3"] if echelle else []) + (
                            [f"-PessaiDistances={distances}", "-PessaiProlonger=3"] if distances else []) + (
                            ["-PessaiBasculer=contact", "-PessaiBasculeTick=20"] if energie or choc else []) + (
                            ["-PessaiProlonger=6"] if longue else [])
            client = subprocess.run(commande, cwd=RACINE, env=environnement_client, stdin=subprocess.DEVNULL,
                                    stdout=sortie, stderr=subprocess.STDOUT, timeout=CLIENT_MAX_S)
        if client.returncode != 0:
            raise RuntimeError(f"client sorti en {client.returncode} (voir {SORTIES / f'client-{nom}.log'})")
        # Le serveur d'essai s'arrête de lui-même quand son conducteur part.
        try:
            if regard is not None:
                regard.wait(timeout=120)
            serveur.wait(timeout=SERVEUR_FIN_S)
        except subprocess.TimeoutExpired:
            pass
    finally:
        if regard is not None:
            arreter(regard)
        if sortie_regard is not None:
            sortie_regard.close()
        arreter(serveur)
    if profil:
        # Le serveur écrit son profil en s'arrêtant ; arrêté de force, il n'en laisse pas.
        releve = RACINE / ".runs/server/profil.jfr"
        if releve.exists():
            releve.replace(SORTIES / f"profil-{nom}.jfr")
    if not RAPPORT.exists():
        raise RuntimeError("aucun rapport : le client n'a pas conduit")
    lignes = RAPPORT.read_text("utf-8").splitlines()
    (SORTIES / f"rapport-{nom}.txt").write_text("\n".join(lignes) + "\n", encoding="utf-8")
    for releve in ("trajectoire-prediction.csv", "images-prediction.csv", "acquittements-prediction.csv", "latence-prediction.csv"):
        if (ESSAI / releve).exists():
            (SORTIES / f"{releve[:-4]}-{nom}.csv").write_bytes((ESSAI / releve).read_bytes())
    # Le journal du serveur de chaque passe : ses ticks longs et ses contrôleurs désactivés disent l'origine d'un rouge.
    journal = lire_journal() if JOURNAL_SERVEUR.exists() else ""
    (SORTIES / f"journal-serveur-{nom}.log").write_text(journal, encoding="utf-8")
    verdicts = {}
    attendus = (("SOURIS",) if souris else ("LEVIER", "BRAS") if bras else ("LEVIER",) if levier else ("RECHARGE",) if recharge else ("ENERGIE", "MOUILLE") if energie else ("GEL",) if gel
                else ("TP",) if tp else ("CHOC",) if choc else VERDICTS + ("ECHELLE",) if echelle
                else VERDICTS + ("PASSAGER",) if passager == "1"
                else VERDICTS + ("COUPLAGE",) if couplage else VERDICTS + ("FORCES",) if forces
                else VERDICTS + ("RAILS",) if rails
                else VERDICTS + ("ENSEMBLE", "ALIMENTATION") if citerne
                else VERDICTS + ("ENSEMBLE",) if remorque else VERDICTS + ("LONGUE",) if longue
                else VERDICTS + ("CHARGE",) if charge
                else VERDICTS + ("TRAIN",) if train
                else VERDICTS + ("VITESSE",) if vitesse
                else VERDICTS + ("DISTANCES",) if distances
                else VERDICTS + ("MARCHE",) if marcheur else VERDICTS)
    for test in attendus:
        ligne = next((l for l in lignes if l.startswith(test + " : ")), None)
        if ligne is None:
            raise RuntimeError(f"{test} absent du rapport")
        verdicts[test] = ligne
    if choc:
        serveur_dit = re.findall(r"\[essai\] serveur : champ (\S+)", journal)
        client_dit = verdicts["CHOC"].rsplit("champ ", 1)[-1].strip()
        verdicts["CHAMP"] = (
            f"CHAMP : {'réussi' if serveur_dit and serveur_dit[-1] == client_dit != 'aucun' else 'ÉCHOUÉ'} — empreinte du serveur "
            f"{serveur_dit[-1] if serveur_dit else 'absente du journal'}, du client {client_dit}")
        attendu = "SNAPSHOT" if instantanes else "RECONSTRUCT"
        mode = re.findall(r"réplication avec \S+ : (.+)", journal)
        verdicts["MODE"] = (
            f"MODE : {'réussi' if mode and mode[-1].startswith(attendu) else 'ÉCHOUÉ'} — {attendu} attendu, "
            f"{mode[-1].strip() if mode else 'rien au journal du serveur'}")
    if vitesse:
        journal = lire_journal() if JOURNAL_SERVEUR.exists() else ""
        (SORTIES / f"journal-serveur-{nom}.log").write_text(journal, encoding="utf-8")
        mesure = mesure_du_serveur(journal) + chemin_des_chunks(nom)
        (SORTIES / f"mesure-{nom}.txt").write_text("\n".join(mesure) + "\n", encoding="utf-8")
        for ligne in mesure:
            print("MESURE : " + ligne, flush=True)
    if rails:
        journal = lire_journal() if JOURNAL_SERVEUR.exists() else ""
        (SORTIES / f"journal-serveur-{nom}.log").write_text(journal, encoding="utf-8")
        dits = re.findall(r"\[essai\] rails (\d+) : hors voie (\d+) tick\(s\), à \((-?[\d.]+) ; (-?[\d.]+)\)", journal)
        verdicts["VOIE"] = (
            f"VOIE : {'réussi' if dits and int(dits[-1][1]) == 0 and float(dits[-1][2]) < -10 else 'ÉCHOUÉ'} — au serveur, "
            + (f"{dits[-1][1]} tick(s) hors voie sur {dits[-1][0]}, engin arrivé à ({dits[-1][2]} ; {dits[-1][3]}) de la voie"
               if dits else "aucun relevé des bogies"))
    if eloigne:
        journal = lire_journal() if JOURNAL_SERVEUR.exists() else ""
        (SORTIES / f"journal-serveur-{nom}.log").write_text(journal, encoding="utf-8")
        grappes = [int(m) for m in re.findall(r"grappes de simulation : (\d+)", journal)]
        verdicts["ELOIGNE"] = (
            f"ELOIGNE : {'réussi' if grappes and max(grappes) >= 2 else 'ÉCHOUÉ'} — le serveur dédié a compté "
            f"{max(grappes, default=0)} grappe(s) de simulation au plus ({len(grappes)} relevé(s) de /axion dimension), le "
            f"conducteur étant à 100 000 blocs d'un joueur simulé assis dans son véhicule")
    if observateur:
        vu = RAPPORT_REGARD.read_text("utf-8").splitlines() if RAPPORT_REGARD.exists() else []
        verdicts["RELIURE_VUE"] = vu[0] if vu else "RELIURE_VUE : ÉCHOUÉ — aucun rapport de l'observateur"
        (SORTIES / f"rapport-regard-{nom}.txt").write_text(verdicts["RELIURE_VUE"] + "\n", encoding="utf-8")
    return verdicts


def mesure_du_serveur(journal: str) -> list[str]:
    """
    Ce que le serveur dédié a relevé du vol rapide (CAP-107) : la génération du couloir, la limite forcée, la dernière ligne
    (« bilan de la vitesse ») et les arrêts de R-648 et de R-649. Une mesure, pas un verdict : une ligne absente se dit absente.
    """
    lignes = []
    for motif, nom in (("génération du couloir de l'engin", "couloir demandé"), ("couloir (généré|PARTIEL)", "couloir"),
                       ("vitesse maximale forcée", "limite forcée"), ("bilan de la vitesse", "bilan du serveur")):
        trouvees = [l for l in journal.splitlines() if re.search(r"\[essai\] serveur : " + motif, l)]
        lignes.append(f"{nom} : " + (trouvees[-1].split("serveur : ", 1)[1] if trouvees
                                      else "absent du journal du serveur"))
    secondes = re.findall(r"vitesse ([\d.]+) m/s, z (-?\d+), travail du tick ([\d.]+) ms \(moyenne du serveur ([\d.]+) ms, pire de la"
                          r" seconde ([\d.]+) ms\), chunk chargé devant l'engin sur (\d+) blocs, (\d+) chunks chargés", journal)
    if secondes:
        pires = [float(x[4]) for x in secondes]
        lignes.append(f"relevés à la seconde : {len(secondes)}, pire tick de la seconde {max(pires):.1f} ms, chunk chargé devant "
                      f"l'engin de {min(int(x[5]) for x in secondes)} à {max(int(x[5]) for x in secondes)} blocs, "
                      f"{max(int(x[6]) for x in secondes)} chunks chargés au plus")
    arrets = len(re.findall(r"ADR-212 : l'assembly .* s'arrête devant la section", journal))
    tenues = len(re.findall(r"R-649 : l'assembly .* est tenue en", journal))
    lignes.append(f"arrêts devant un chunk absent (R-648) : {arrets} ligne(s) du journal, assembly tenue (R-649) : {tenues} ligne(s) "
                  f"(le journal en dit au plus une par minute et par assembly)")
    return lignes


def chemin_des_chunks(nom: str) -> list[str]:
    """
    CAP-107 : où un chunk prend du retard entre le serveur et le client (relevés de `SuiviDesChunks`, même horloge des deux
    côtés). Pour chaque colonne de l'axe du vol : ce qu'il s'écoule de son entrée dans la vue du joueur à son ticket de joueur, à son
    chunk complet, à son chunk qui tourne, à son paquet, puis à son arrivée dans le monde du client ; et sa marge, du paquet
    parti à l'entrée de l'engin (négative : parti après que l'engin y est entré) ; puis, de son chunk complet à ses entités
    chargées, la durée de chaque étape (ADR-212) : médiane, p90 et max par colonne.
    """
    lignes = []
    releves = {}
    for cote, dossier in (("serveur", RACINE / ".runs/server"), ("client", ESSAI)):
        for genre in ("ticks", "colonnes"):
            source = dossier / f"suivi-chunks-{genre}-{cote}.csv"
            if not source.exists():
                return [f"chemin des chunks : {source.name} absent"]
            texte = source.read_text("utf-8")
            (SORTIES / f"{source.stem}-{nom}.csv").write_text(texte, encoding="utf-8")
            tete, *corps = [ligne.split(",") for ligne in texte.splitlines()]
            releves[genre, cote] = [dict(zip(tete, ligne)) for ligne in corps]
    etapes: dict[tuple[int, int], dict[str, int]] = {}
    for cote in ("serveur", "client"):
        for ligne in releves["colonnes", cote]:
            etapes.setdefault((int(ligne["x"]), int(ligne["z"])), {}).setdefault(ligne["etape"], int(ligne["ms"]))
    vol = [t for t in releves["ticks", "serveur"] if float(t["vitesse"]) >= 100.0]
    if not vol:
        return ["chemin des chunks : aucun tick à 100 m/s ou plus"]
    debut, fin = int(vol[0]["ms"]), int(vol[-1]["ms"])
    survolees = [e for e in etapes.values() if "engin" in e and debut <= e["engin"] <= fin]

    def ecarts(de: str, a: str) -> str:
        valeurs = sorted(e[a] - e[de] for e in survolees if de in e and a in e)
        if not valeurs:
            return f"{de} -> {a} : jamais (sur {len(survolees)})"
        return (f"{de} -> {a} : p50 {valeurs[len(valeurs) // 2]} ms, p90 {valeurs[min(len(valeurs) - 1, len(valeurs) * 9 // 10)]} ms, "
                f"max {valeurs[-1]} ms, de {valeurs[0]} à {valeurs[-1]} ({len(valeurs)} colonnes sur {len(survolees)})")

    lignes += ["chemin des chunks, " + ecarts(de, a) for de, a in (
        ("vue", "billet"), ("vue", "complet"), ("vue", "tourne"), ("vue", "envoi"), ("envoi", "recu"), ("envoi", "engin"),
        ("vue", "engin"), ("complet", "entites"))]
    # Le chemin des entités d'un chunk complet (R-649 attend `areEntitiesLoaded`), sur 48 chunks devant l'engin : chunk complet
    # (plein), section d'entités visible et lecture demandée (notifie), lecture revenue (boite), entités chargées (charge) ; entre
    # le chunk complet et la section visible, les promotions du chunk : accessible (statut FULL), qui tourne (tourne_b), dont les
    # entités tournent (tourne_e), et le premier instant où le billet atteint 33, 32, 31 et 29 (n33 à n29).
    lignes += ["chemin des entités, " + ecarts(de, a) for de, a in (
        ("plein", "accessible"), ("accessible", "tourne_b"), ("tourne_b", "tourne_e"), ("tourne_e", "notifie"),
        ("tourne_b", "notifie"), ("plein", "notifie"), ("notifie", "boite"), ("boite", "charge"), ("notifie", "charge"),
        ("plein", "charge"), ("n33", "notifie"), ("n32", "notifie"), ("n31", "notifie"), ("n29", "notifie"))]
    # Minecraft ne fait tourner les entités d'un chunk que ses voisins à deux chunks complets (statut FULL) : l'instant où ses
    # vingt-cinq chunks l'étaient (le dernier `plein`) et le délai que la promotion y met ensuite.
    voisinage = []
    for (x, z), e in etapes.items():
        if "tourne_e" in e and "engin" in e and debut <= e["engin"] <= fin:
            pleins = [etapes.get((x + dx, z + dz), {}).get("plein") for dx in range(-2, 3) for dz in range(-2, 3)]
            if all(p is not None for p in pleins):
                voisinage.append((e["tourne_e"] - max(pleins), e.get("notifie", e["tourne_e"]) - max(pleins)))
    if voisinage:
        promotion = sorted(v[0] for v in voisinage)
        annonce = sorted(v[1] for v in voisinage)
        lignes.append(f"chemin des entités, dernier voisin complet (5 x 5) -> tourne_e : p50 {promotion[len(promotion) // 2]} ms, "
                      f"p90 {promotion[len(promotion) * 9 // 10]} ms, max {promotion[-1]} ms, min {promotion[0]} ms ; -> notifie : "
                      f"p50 {annonce[len(annonce) // 2]} ms, p90 {annonce[len(annonce) * 9 // 10]} ms, max {annonce[-1]} ms "
                      f"({len(voisinage)} colonnes)")
    if "releve_us" in vol[0]:
        def centiles(nom: str) -> str:
            valeurs = sorted(int(t[nom]) for t in vol)
            return (f"p50 {valeurs[len(valeurs) // 2]}, p90 {valeurs[len(valeurs) * 9 // 10]}, "
                    f"p99 {valeurs[len(valeurs) * 99 // 100]}, max {valeurs[-1]}")
        lignes.append(f"relevé des entités, par tick de vol rapide ({len(vol)}) : coût du relevé en µs {centiles('releve_us')} ; "
                      f"tâches en attente du fil du serveur {centiles('taches_serveur')} ; "
                      f"tâches de chunks {centiles('taches')} ; lectures d'entités revenues en attente {centiles('boite')}")
    retard = [abs(int(t["engin"]) - int(t["centre"])) for t in vol]
    lignes.append(f"centre de la vue du serveur derrière l'engin : de {min(retard)} à {max(retard)} chunks ; "
                  f"{sum(int(t['envois']) for t in vol)} chunks envoyés en {len(vol)} ticks à 100 m/s ou plus")
    return lignes


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--reglage", action="append", metavar="LATENCE:GIGUE",
                        help="délai d'un sens et gigue du relais, en millisecondes (répétable)")
    parser.add_argument("--film", action="store_true",
                        help="filmer l'essai : le client tourne, tools/film/encoder.py fait le MP4")
    parser.add_argument("--recharge", action="store_true",
                        help="recharger les definitions pendant la conduite (ADR-175 D5) ; seul le verdict RECHARGE compte")
    parser.add_argument("--sol-mixte", action="store_true",
                        help="roues gauches sur la glace un tronçon sur deux (ADR-180)")
    parser.add_argument("--energie", action="store_true",
                        help="réservoir, démarreur et pluie : seuls les verdicts ENERGIE et MOUILLE comptent (ADR-176)")
    parser.add_argument("--gel", action="store_true",
                        help="figer le véhicule en pleine conduite (ADR-183 D3) ; seul le verdict GEL compte")
    parser.add_argument("--tp", action="store_true",
                        help="téléporter le véhicule conduit au loin (ADR-183 D2) ; seul le verdict TP compte")
    parser.add_argument("--couplage", action="store_true",
                        help="véhicule à deux disques couplés (CAP-34) ; T-415, T-416 et le verdict COUPLAGE")
    parser.add_argument("--choc", action="store_true",
                        help="dresser un mur devant le buggy conduit (A415) : la bosse doit arriver au rendu du client distant")
    parser.add_argument("--instantanes", action="store_true",
                        help="avec --choc : le serveur envoie le champ par instantanés, jamais les chocs (A431)")
    parser.add_argument("--echelle", type=float, metavar="FACTEUR",
                        help="changer l'échelle du véhicule en pleine conduite (ADR-189) ; seul le verdict ECHELLE compte")
    parser.add_argument("--distances", type=float, default=0.0, metavar="FACTEUR",
                        help="donner au véhicule cette échelle des distances (ADR-207 D5) ; un engin qui vole")
    parser.add_argument("--passager", action="store_const", const="1", default="", dest="passager",
                        help="un joueur simulé debout sur le toit pendant la conduite (CAP-14) ; verdict PASSAGER en plus")
    parser.add_argument("--passager-temoin", action="store_const", const="temoin", dest="passager",
                        help="la même piste sans le passager, pour comparer (CAP-14)")
    parser.add_argument("--observateur", action="store_true",
                        help="avec --recharge : un second client juge ce qu'il voit de la reliure (CAP-33)")
    parser.add_argument("--levier", action="store_true",
                        help="une manette des gaz montée, lâchée, redescendue (ADR-208) ; seul le verdict LEVIER compte")
    parser.add_argument("--souris", action="store_true",
                        help="la manette menée à la souris, puis le regard libre (ADR-208 D4) ; seul le verdict SOURIS compte")
    parser.add_argument("--bras", action="store_true",
                        help="la flèche de la pelleteuse d'exemple, un joint commandé (ADR-216) ; verdicts LEVIER et BRAS")
    parser.add_argument("--luge", action="store_true",
                        help="la luge à réaction d'exemple, sans roue, sur une piste de glace (ADR-204)")
    parser.add_argument("--moto", action="store_true",
                        help="la moto d'exemple, un deux-roues tenu par son équilibre (ADR-215)")
    parser.add_argument("--marcheur", choices=sorted(MARCHEURS), metavar="NOM",
                        help="un marcheur d'exemple mené au clavier (quadrupede, bipede, pilote) ; T-415, T-416 et le verdict "
                             "MARCHE (ADR-219 D8)")
    parser.add_argument("--train", action="store_true",
                        help="quatre roues escamotables repliées à l'accélérateur ; T-415, T-416 et le verdict TRAIN (CAP-100)")
    parser.add_argument("--vitesse", type=float, default=0.0, metavar="V",
                        help="l'engin rapide de test conduit jusqu'à V m/s, tenue cinq secondes (CAP-107, ADR-211 D9) ; "
                             "T-415, T-416 et le verdict VITESSE ; le terrain devant lui est mesuré")
    parser.add_argument("--terrain-genere", action="store_true",
                        help="avec --vitesse : le serveur génère d'abord tout le couloir de l'engin (sans, le terrain se génère au vol)")
    parser.add_argument("--terrain-charge", action="store_true",
                        help="avec --vitesse : le couloir est généré puis reste chargé du début à la fin du vol (le serveur n'a "
                             "rien à lire ni à générer : reste ce que le client reçoit à cette vitesse)")
    parser.add_argument("--canot", action="store_const", const="canot", default="", dest="eau",
                        help="le canot d'exemple sur un canal d'eau (ADR-213, tranche 5)")
    parser.add_argument("--sous-marin", action="store_const", const="sous_marin", dest="eau",
                        help="le sous-marin d'exemple sur un canal d'eau (ADR-213, tranche 5)")
    parser.add_argument("--rails", action="store_true",
                        help="la locomotive d'exemple sur la voie d'une autre assembly : aiguillage tourné en route, courbe,"
                             " section de frein ; T-415, T-416 et les verdicts RAILS et VOIE (ADR-218)")
    parser.add_argument("--forces", action="store_true",
                        help="un contrôleur pousse le véhicule de côté ; T-415, T-416 et le verdict FORCES (ADR-204 D7)")
    parser.add_argument("--remorque", action="store_true",
                        help="une remorque à la corde ; avec --luge, une luge tire une luge (CAP-37) ; verdict ENSEMBLE")
    parser.add_argument("--citerne", action="store_true",
                        help="la remorque verse dans la réserve du véhicule (CAP-102) ; verdicts ENSEMBLE et ALIMENTATION")
    parser.add_argument("--loin", type=int, default=0, metavar="X",
                        help="poser toute la piste X blocs à l'est, un multiple de 16 (ADR-207, tranche 3)")
    parser.add_argument("--eloigne", action="store_true",
                        help="un joueur simulé dans son véhicule à 100 000 blocs de la piste : deux grappes sur le serveur dédié ; "
                             "T-415, T-416 et le verdict ELOIGNE (ADR-207, tranche 5)")
    parser.add_argument("--longue", type=int, default=0, metavar="BLOCS",
                        help="une piste droite d'au moins BLOCS blocs, conduite sans virage (ADR-207, tranche 5) : au-delà de "
                             "1 350 le serveur et le client rebasent en route ; T-415, T-416 et le verdict LONGUE")
    parser.add_argument("--siege", default="", metavar="NOM",
                        help="le siège du conducteur, quand la definition d'AXION_ESSAI_VEHICULE ne l'appelle pas « conducteur »")
    parser.add_argument("--appui-fixe", action="store_true",
                        help="le témoin : l'appui tombe à tick fixe, sans attendre que le client soit prêt")
    parser.add_argument("--calage", type=int, default=0, metavar="MS",
                        help="figer le client MS millisecondes juste avant l'appui, comme à une connexion sous charge")
    parser.add_argument("--ecran", type=int, default=0, metavar="TICKS",
                        help="garder un écran ouvert TICKS ticks juste avant l'appui, comme le chargement du terrain")
    parser.add_argument("--charge", type=int, default=0, metavar="KG",
                        help="le tombereau chenillé d'exemple, sa benne chargée de KG puis à moitié vidée en pleine conduite "
                             "(ADR-217 D7) ; T-415, T-416 et le verdict CHARGE")
    parser.add_argument("--profil", action="store_true",
                        help="enregistrer le fil du serveur (JFR, profil_serveur.jfc) : profil-<essai>.jfr dans les sorties")
    parser.add_argument("--passes", type=int, default=1, metavar="N",
                        help="jouer chaque réglage N fois : chaque passe garde ses relevés (-pK), un bilan compte les verdicts. "
                             "Un essai à deux processus sur une machine partagée ne se juge pas sur une passe")
    arguments = parser.parse_args()
    if arguments.longue and arguments.longue < 1350:
        parser.error("--longue : au moins 1 350 (1 100 blocs parcourus et 250 de freinage)")
    if arguments.loin % 16:
        parser.error("--loin : un multiple de 16")
    if arguments.vitesse < 0 or arguments.vitesse > 299792458:
        parser.error("--vitesse : de 0 (sans) à 299 792 458 m/s (ADR-211 D1)")
    if (arguments.terrain_genere or arguments.terrain_charge) and not arguments.vitesse:
        parser.error("--terrain-genere et --terrain-charge accompagnent --vitesse")
    if arguments.instantanes and not arguments.choc:
        parser.error("--instantanes accompagne --choc")
    if arguments.observateur and not arguments.recharge:
        parser.error("--observateur accompagne --recharge")
    reglages = [tuple(int(x) for x in r.split(":")) for r in (arguments.reglage or ["100:20", "50:20"])]
    echecs = 0
    bilan: dict[str, list[bool]] = {}
    for latence, gigue, passe in [(*r, p) for r in reglages for p in range(1, arguments.passes + 1)]:
        print(f"--- {latence} ms par sens, gigue de 0 à {gigue} ms"
              + (f", passe {passe} sur {arguments.passes}" if arguments.passes > 1 else ""), flush=True)
        try:
            verdicts = essai(latence, gigue, arguments.film, arguments.recharge, arguments.sol_mixte,
                             arguments.energie, arguments.gel, arguments.tp, arguments.echelle, arguments.passager,
                             arguments.observateur, arguments.couplage, arguments.luge, arguments.forces,
                             arguments.remorque or arguments.citerne, arguments.loin, arguments.longue, arguments.eloigne, arguments.levier,
                             arguments.souris, arguments.moto, arguments.eau, arguments.bras, arguments.siege,
                             arguments.marcheur or "", arguments.rails, passe if arguments.passes > 1 else 0,
                             arguments.charge, arguments.appui_fixe, arguments.calage, arguments.ecran, arguments.distances,
                             arguments.citerne, arguments.train, arguments.vitesse, arguments.terrain_genere,
                             arguments.terrain_charge, arguments.profil, arguments.choc, arguments.instantanes)
        except RuntimeError as faute:
            print(f"ÉCHEC : {faute}", flush=True)
            bilan.setdefault("passe menée au bout", []).append(False)
            echecs += 1
            continue
        bilan.setdefault("passe menée au bout", []).append(True)
        for test, ligne in verdicts.items():
            print(ligne, flush=True)
            bilan.setdefault(test, []).append(" : réussi — " in ligne)
            echecs += 0 if " : réussi — " in ligne else 1
    if arguments.passes > 1:
        for test, resultats in bilan.items():
            rouges = [str(rang) for rang, reussi in enumerate(resultats, 1) if not reussi]
            print(f"bilan {test} : {sum(resultats)} sur {len(resultats)}"
                  + (f" (échecs aux rangs {', '.join(rouges)})" if rouges else ""))
    print("campagne de la prédiction : " + ("réussie" if echecs == 0 else f"{echecs} échec(s)"))
    return 0 if echecs == 0 else 1


if __name__ == "__main__":
    sys.exit(main())

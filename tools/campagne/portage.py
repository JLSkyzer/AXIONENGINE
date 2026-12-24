#!/usr/bin/env python3
"""Essai du portage en réseau (ADR-178, CAP-14), à deux processus : un serveur dédié et un client.

Le serveur (`runServer`, sous `AXION_ESSAI_PORTEUR=1`) pose un sol en altitude et un véhicule, y lâche le premier joueur,
en survie, puis conduit le véhicule en cercle pendant vingt secondes. Un vrai client (`runEssaiClientPorteur`) se connecte
par le relais de latence de développement, se laisse porter, mesure, écrit son rapport (`EssaiPorteur`, contenu de
développement) et s'arrête. La campagne relit :

- le rapport du client : la part des ticks où le joueur était porté, la dérive de sa place sur le véhicule, le trajet ;
- le journal du serveur : aucune correction « moved wrongly » ni « moved too quickly », aucune expulsion « en train de
  voler » — ce qu'un serveur en solo ne juge pas, ou trop brièvement —, et la part des ticks de conduite où le serveur a
  reconnu le support du joueur, au moins neuf sur dix : sans support, vanilla compte un joueur porté comme volant.

Il faut deux processus de jeu : la campagne est hors de la CI, et ouvre une fenêtre. Prendre le verrou des lancements
de Minecraft avant de la lancer, là où il y en a un.

Avec --observateur, un second client (`runEssaiClientObservateur`, `EssaiObservateur`) regarde le porté en spectateur
et juge ce qu'un autre joueur voit : ses jambes au repos, et sa place sur le véhicule.

Avec --attelage (CAP-14), une remorque est tirée à la corde et le joueur est lâché sur elle : porté par un membre d'un
ensemble en mouvement, mêmes seuils. Avec --mob, un cochon sans IA est posé sur le même plateau ; le porté, et
l'observateur s'il y est, jugent aussi la dérive de sa place (ligne MOB). Avec --cout, le porté relève à chaque tick le
temps que le portage lui a pris (ligne COUT).

Avec --ascenseur, le serveur fige le véhicule et le mène en hauteur puis de côté (ADR-183 D4). Avec --poussee, il le mène
contre le joueur debout au sol, que son client doit sortir du chemin (ADR-178 D5) : seul le journal du serveur juge.

Avec --quai (ADR-216), aucun véhicule : la plateforme du quai d'exemple, un corps sur joint commandé, monte le joueur de
trois blocs puis le redescend. Avec --bande, la bande du convoyeur d'exemple l'emporte à deux blocs par seconde : sa place
sur le corps change, et le client juge son trajet sans retour en arrière.

Avec --siege VEHICULE --echelle FACTEUR, le serveur change l'échelle du véhicule occupé en cours de mesure (ADR-189) : un
second client juge que le véhicule vu a pris la taille, que le porté est resté assis, et que sa place dans le véhicule a suivi.

Avec --boucle horizon ou --boucle solidaire (ADR-209, tranche 7), le porté est debout dans un véhicule figé que le serveur
fait boucler sur place, à l'horizon tenu ou en vue solidaire : un second client juge, à chaque image, que son corps ne tourne
pas dans son siège au passage des pôles ; en vue solidaire, le porté se juge aussi lui-même (`JugeDeLaBoucle`).

Usage : python tools/campagne/portage.py [--latence MS] [--film] [--observateur | --ascenseur | --poussee]   (JAVA_HOME : un JDK 17)
Défaut : 100 ms par sens.
"""

from __future__ import annotations

import argparse
import os
import re
import shutil
import subprocess
import sys
import time

from prediction import GRADLE, JOURNAL_SERVEUR, RACINE, SERVEUR_FIN_S, SERVEUR_PRET_S, arreter, effacer, lire_journal

ESSAI = RACINE / ".runs/essai-porteur"
RAPPORT = ESSAI / "rapport-porteur.txt"
SORTIES = RACINE / ".runs/campagne/portage"
OBSERVATEUR = RACINE / ".runs/essai-observateur"
RAPPORT_OBSERVATEUR = OBSERVATEUR / "rapport-observateur.txt"

CLIENT_MAX_S = 900
# Ce que vanilla écrit quand il corrige ou expulse un joueur pour son mouvement.
FAUTES = ("moved wrongly", "moved too quickly", "floating too long")
# La part des ticks de conduite où le serveur doit reconnaître le support.
SUPPORT_MIN = 0.9


MOTIF_VALEURS = re.compile(r"carburant ([\d.]+), mouillé ([\d.]+), usure ([\d.]+)")
# L'écart admis entre ce que le serveur dit et ce que l'observateur lit : la quantification du snapshot et un tick.
TOLERANCES = (0.01, 0.05, 0.02)
MOTIF_MOTEUR = re.compile(r"moteur (-?[\d.]+) tr/min (-?[\d.]+) kW")
# Un moteur électrique, si le serveur en dit un : régime et puissance changent d'un tick à l'autre.
TOLERANCE_REGIME = 0.1
TOLERANCE_PUISSANCE_KW = 0.5


def valeurs_lues(releve: list[str], journal: list[str]) -> bool:
    """Compare ce que l'observateur a lu à la dernière valeur que le serveur a dite ; vrai dans les tolérances."""
    lu = next((m for ligne in releve if ligne.startswith("valeurs vues") and (m := MOTIF_VALEURS.search(ligne))), None)
    dit = [m for ligne in journal if "valeurs serveur" in ligne and (m := MOTIF_VALEURS.search(ligne))]
    if not lu or not dit:
        print("valeurs : absentes d'un côté")
        return False
    vus = [float(x) for x in lu.groups()]
    # Le serveur dit ses valeurs toutes les 20 ticks : la plus proche de ce que l'observateur a lu, à la fin.
    ecarts = min(([abs(float(a) - b) for a, b in zip(m.groups(), vus)] for m in dit), key=sum)
    juste = all(e <= t for e, t in zip(ecarts, TOLERANCES)) and vus[0] > 0.1 and vus[1] > 0.1 and vus[2] > 0.3
    print(f"valeurs lues par l'observateur : {vus} ; écarts au serveur {[round(e, 3) for e in ecarts]} :"
          f" {'justes' if juste else 'FAUSSES'}")
    return moteur_lu(releve, journal) and juste


def moteur_lu(releve: list[str], journal: list[str]) -> bool:
    """Sans moteur au serveur, vrai ; sinon, ce que l'observateur lit du moteur doit être près d'une valeur dite."""
    dit = [m for ligne in journal if "valeurs serveur" in ligne and (m := MOTIF_MOTEUR.search(ligne))]
    if not dit:
        return True
    lu = next((m for ligne in releve if ligne.startswith("valeurs vues") and (m := MOTIF_MOTEUR.search(ligne))), None)
    if not lu:
        print("moteur : absent chez l'observateur")
        return False
    regime, puissance = (float(x) for x in lu.groups())
    proche = min(dit, key=lambda m: abs(float(m.group(1)) - regime))
    attendu, attendue = (float(x) for x in proche.groups())
    juste = (regime > 100 and abs(regime - attendu) <= TOLERANCE_REGIME * max(attendu, 1.0)
             and abs(puissance - attendue) <= TOLERANCE_PUISSANCE_KW)
    print(f"moteur lu par l'observateur : {regime} tr/min, {puissance} kW ; au serveur {attendu} tr/min, {attendue} kW :"
          f" {'juste' if juste else 'FAUX'}")
    return juste


# Ce qui peut rester d'enfoncement une fois le véhicule arrêté, en blocs : le contact, pas une pénétration.
ENFONCE_MAX = 0.05
# En marche, le serveur voit le joueur sortir en retard : le véhicule avance à 1 bloc/s (0,05 par tick d'EssaiPorteur)
# pendant l'aller et le retour du relais, le délai d'interpolation du client (net.interpolation_delay_ms, 100 ms par
# défaut) et deux ticks de 50 ms.
VITESSE_POUSSEE = 1.0
RETARD_CLIENT_S = 0.2


def poussee_jugee(journal: list[str], latence: int) -> bool:
    """Le joueur au sol, déplacé d'au moins deux blocs, enfoncé en marche de pas plus que son retard, et hors du
    véhicule arrêté (ADR-183 D4, ADR-178 D5)."""
    motif = re.compile(r"poussée : tick \d+,.*poussé de (-?[\d.]+) bloc, (-?[\d.]+) au-dessus du véhicule,"
                       r" enfoncé de ([\d.]+) bloc")
    dits = [m for ligne in journal if (m := motif.search(ligne))]
    if not dits:
        print("poussée : rien au journal du serveur")
        return False
    pousse, hauteur, enfonce = (float(valeur) for valeur in dits[-1].groups())
    en_marche = max(float(m.group(3)) for m in dits)
    # Les enfoncements sont écrits au centième : la borne se compare avec ce même grain.
    borne = round(VITESSE_POUSSEE * (2 * latence / 1000 + RETARD_CLIENT_S), 2)
    juste = pousse >= 2.0 and en_marche <= borne and enfonce <= ENFONCE_MAX
    print(f"poussée : joueur déplacé de {pousse} blocs, à {hauteur + 0.0} au-dessus du véhicule, enfoncé d'au plus"
          f" {en_marche} bloc en marche (borne {borne}) et de {enfonce} une fois arrêté : "
          + ("réussie" if juste else "EN ÉCHEC"))
    return juste


def rame_jugee(journal: list[str]) -> bool:
    """La rame est restée sur sa voie, et le serveur a reçu quatre ordres de porte : ouvrir, fermer, deux fois."""
    ordres = [int(m.group(1)) for ligne in journal if (m := re.search(r"porte commandée à (\d)", ligne))]
    hors = [int(m.group(1)) for ligne in journal if (m := re.search(r"hors voie (\d+) tick", ligne))]
    juste = ordres == [1, 0, 1, 0] and bool(hors) and hors[-1] == 0
    print(f"rame : ordres de la porte reçus au serveur {ordres}, {hors[-1] if hors else '?'} tick(s) hors voie : "
          + ("réussi" if juste else "EN ÉCHEC"))
    return juste


def boucle_jugee(rapports: list, suffixe: str) -> bool:
    """Chaque client qui voit le corps du porté l'a vu passer les pôles sans tourner dans son siège (ADR-209)."""
    juste = True
    for rapport in rapports:
        qui = "observateur" if rapport.parent == OBSERVATEUR else "porté, qui se voit lui-même"
        ligne = rapport.read_text("utf-8").strip() if rapport.exists() else "ÉCHEC : aucune image de boucle"
        (SORTIES / f"boucle-{rapport.parent.name}{suffixe}.txt").write_text(ligne + "\n", encoding="utf-8")
        print(f"boucle, {qui} : {ligne}")
        juste = ligne.startswith("VERT") and juste
    return juste


def essai(latence: int, film: bool, observateur: bool = False, assis: bool = False, gigue: int = 0,
          ascenseur: bool = False, poussee: bool = False, profil: bool = False, attelage: bool = False,
          mob: bool = False, cout: bool = False, poste: str = "", boucle: str = "") -> bool:
    """Joue l'essai ; rend vrai si le client est vert et le serveur sans correction ni expulsion."""
    SORTIES.mkdir(parents=True, exist_ok=True)
    # Les variantes de CAP-14 gardent chacune leurs relevés ; les essais d'avant gardent leurs noms (retard.py les lit).
    suffixe = ("-attelage" if attelage else "") + ("-mob" if mob else "") + ("-cout" if cout else "") + (
        f"-{poste}" if poste else "") + (f"-boucle-{boucle}" if boucle else "")
    boucles = [dossier / "rapport-boucle.txt" for dossier in (OBSERVATEUR, ESSAI)]
    for fichier in (JOURNAL_SERVEUR, RAPPORT, RAPPORT_OBSERVATEUR, *boucles):
        fichier.unlink(missing_ok=True)
    # Les défauts du dépôt, pas une configuration restée d'un lancement d'avant.
    for dossier in (RACINE / ".runs/server/config", ESSAI / "config", OBSERVATEUR / "config"):
        for fichier in ("axion-common.toml", "axion-client.toml", "axion-server.toml"):
            (dossier / fichier).unlink(missing_ok=True)
    effacer(RACINE / ".runs/server/essai-porteur")
    if film:
        shutil.rmtree((OBSERVATEUR if observateur else ESSAI) / "axion-film", ignore_errors=True)
    environnement = dict(os.environ, AXION_ESSAI_PORTEUR="1")
    environnement.pop("AXION_ESSAI_PREDICTION", None)
    environnement.pop("AXION_ESSAI_PORTEUR_DEUX", None)
    environnement.pop("AXION_ESSAI_ASCENSEUR", None)
    environnement.pop("AXION_ESSAI_POUSSEE", None)
    environnement.pop("AXION_ESSAI_PORTEUR_ATTELAGE", None)
    environnement.pop("AXION_ESSAI_PORTEUR_MOB", None)
    environnement.pop("AXION_ESSAI_PORTEUR_POSTE", None)
    environnement.pop("AXION_ESSAI_PORTEUR_BOUCLE", None)
    if boucle:
        environnement["AXION_ESSAI_PORTEUR_BOUCLE"] = "1"
    if poste:
        environnement["AXION_ESSAI_PORTEUR_POSTE"] = poste
    if attelage:
        environnement["AXION_ESSAI_PORTEUR_ATTELAGE"] = "1"
    if mob:
        environnement["AXION_ESSAI_PORTEUR_MOB"] = "1"
    (ESSAI / "profil.jfr").unlink(missing_ok=True)
    if poussee:
        environnement["AXION_ESSAI_POUSSEE"] = "1"
    if ascenseur:
        environnement["AXION_ESSAI_ASCENSEUR"] = "1"
    if observateur:
        environnement["AXION_ESSAI_PORTEUR_DEUX"] = "1"
    regard = None
    sortie_regard = None
    journal_serveur = SORTIES / f"serveur-{latence}{suffixe}.log"
    with open(journal_serveur, "w", encoding="utf-8") as sortie:
        # Une entrée propre à chaque lancement : héritant du même tube, le client attendait que le serveur, qui
        # lit le sien, s'arrête (2026-12-05).
        serveur = subprocess.Popen([str(GRADLE), ":axion-mod:runServer"], cwd=RACINE, env=environnement,
                                   stdin=subprocess.DEVNULL, stdout=sortie, stderr=subprocess.STDOUT)
    try:
        debut = time.monotonic()
        while not (JOURNAL_SERVEUR.exists() and "Done (" in lire_journal()):
            if serveur.poll() is not None or time.monotonic() - debut > SERVEUR_PRET_S:
                raise RuntimeError(f"serveur pas prêt (voir {journal_serveur})")
            time.sleep(1)
        if observateur:
            sortie_regard = open(SORTIES / f"observateur-{latence}{suffixe}.log", "w", encoding="utf-8")
            commande = [str(GRADLE), ":axion-mod:runEssaiClientObservateur"] + (["-PessaiFilm"] if film else []) + (
                ["-PessaiMob"] if mob else []) + ([f"-PessaiBoucle={boucle}"] if boucle else [])
            regard = subprocess.Popen(commande, cwd=RACINE, stdin=subprocess.DEVNULL, stdout=sortie_regard,
                                      stderr=subprocess.STDOUT)
        journal_client = SORTIES / f"client-{latence}{suffixe}.log"
        with open(journal_client, "w", encoding="utf-8") as sortie:
            commande = [str(GRADLE), ":axion-mod:runEssaiClientPorteur", f"-PessaiLatence={latence}",
                        f"-PessaiGigue={gigue}"]
            # Avec un observateur, c'est lui qu'on filme : deux clients qui encodent à la fois se ralentiraient.
            commande += ["-PessaiFilm"] if film and not observateur else []
            commande += ["-PessaiAscenseur"] if ascenseur else []
            commande += [f"-PessaiPoste={poste}"] if poste else []
            commande += ["-PessaiMob"] if mob else []
            commande += ["-PessaiCout"] if cout else []
            commande += [f"-PessaiBoucle={boucle}"] if boucle else []
            commande += ["-PessaiProfil"] if profil else []
            client = subprocess.run(commande, cwd=RACINE, stdin=subprocess.DEVNULL, stdout=sortie,
                                    stderr=subprocess.STDOUT, timeout=CLIENT_MAX_S)
        if client.returncode != 0 and not assis and not poussee:
            raise RuntimeError(f"client sorti en {client.returncode} (voir {journal_client})")
        # Le serveur d'essai s'arrête de lui-même quand son joueur part.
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
    if profil and (ESSAI / "profil.jfr").exists():
        shutil.copy(ESSAI / "profil.jfr", SORTIES / f"profil-client-{latence}.jfr")
    if not RAPPORT.exists():
        raise RuntimeError("aucun rapport : le client n'a rien mesuré")
    lignes = RAPPORT.read_text("utf-8").splitlines()
    journal = lire_journal().splitlines()
    (SORTIES / f"rapport-{latence}{suffixe}.txt").write_text("\n".join(lignes) + "\n", encoding="utf-8")
    (SORTIES / f"journal-serveur-{latence}{suffixe}.log").write_text("\n".join(journal) + "\n", encoding="utf-8")
    for ligne in lignes:
        print(ligne)
    for ligne in journal:
        if "[porteur]" in ligne:
            print("serveur : " + ligne.split("[porteur]", 1)[1].strip())
    # Les fautes se comptent à partir du lâcher sur le véhicule : avant, un client encore en route vers la téléportation
    # de mise en place se fait dire « moved too quickly » de sa distance (constaté à deux joueurs, le 2026-11-26).
    lache = next((i for i, ligne in enumerate(journal) if "joueur lâché" in ligne), 0)
    fautes = [ligne for ligne in journal[lache:] if any(faute in ligne for faute in FAUTES)]
    for ligne in fautes[:10]:
        print("serveur, FAUTE : " + ligne)
    print(f"corrections et expulsions au journal du serveur : {len(fautes)}")
    reconnu = next((m for ligne in journal if (m := re.search(r"porté (\d+) ticks sur (\d+) de conduite", ligne))), None)
    part = int(reconnu.group(1)) / max(int(reconnu.group(2)), 1) if reconnu else 0.0
    if not poussee:
        print(f"support reconnu au serveur : {part:.0%} des ticks de conduite (au moins {SUPPORT_MIN:.0%})")
    vu = not poste.startswith("rame") or rame_jugee(journal)
    if observateur:
        releve = RAPPORT_OBSERVATEUR.read_text("utf-8").splitlines() if RAPPORT_OBSERVATEUR.exists() else []
        for ligne in releve or ["ÉCHEC : aucun rapport de l'observateur"]:
            print("observateur : " + ligne)
        vu = bool(releve) and releve[-1].startswith("VERT") and vu
        if mob:
            vu = any(ligne.startswith("MOB : VERT") for ligne in releve) and vu
        if os.environ.get("AXION_ESSAI_VALEURS") == "1":
            vu = valeurs_lues(releve, journal) and vu
    if boucle:
        return boucle_jugee(boucles if boucle == "solidaire" else boucles[:1], suffixe)
    if assis:
        # Assis, le porté n'est pas porté : son rapport ne vaut pas, seul ce que l'autre voit compte.
        return vu
    if poussee:
        return poussee_jugee(journal, latence) and not fautes
    if mob and not any(ligne.startswith("MOB : VERT") for ligne in lignes):
        return False
    return bool(lignes) and lignes[-1].startswith("VERT") and not fautes and part >= SUPPORT_MIN and vu


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--latence", type=int, default=100, metavar="MS", help="délai d'un sens du relais")
    parser.add_argument("--film", action="store_true",
                        help="filmer l'essai : le client (avec --observateur, l'observateur) tourne dans"
                             " .runs/essai-*/axion-film, tools/film/encoder.py fait le MP4")
    parser.add_argument("--observateur", action="store_true", help="un second client juge ce qu'il voit du porté")
    parser.add_argument("--ascenseur", action="store_true",
                        help="le plateau figé et mené vers le haut, le bas et de côté au lieu d'être conduit (ADR-183 D4)")
    parser.add_argument("--quai", action="store_const", const="quai", default="", dest="poste",
                        help="la plateforme du quai d'exemple, un joint commandé : elle monte et redescend le joueur (ADR-216)")
    parser.add_argument("--bande", action="store_const", const="bande", dest="poste",
                        help="la bande du convoyeur d'exemple, une surface mobile, sous le joueur (ADR-216)")
    parser.add_argument("--rame", action="store_const", const="rame", dest="poste",
                        help="debout dans une voiture sur rails : aiguillage, courbe, frein ; la porte s'ouvre et se ferme au"
                             " clic, en roulant puis à l'arrêt (ADR-218)")
    parser.add_argument("--rame-assis", action="store_const", const="rame-assis", dest="poste",
                        help="la même voiture, le voyageur assis : il ouvre et ferme la porte au clic depuis son siège (ADR-218)")
    parser.add_argument("--rame-vigie", action="store_const", const="rame-vigie", dest="poste",
                        help="la même voiture, le voyageur assis sur le toit, l'œil hors de sa boîte : ce que Minecraft seul ne"
                             " vise pas (ADR-218)")
    parser.add_argument("--attelage", action="store_true",
                        help="une remorque tirée à la corde, le joueur lâché sur elle (CAP-14)")
    parser.add_argument("--mob", action="store_true",
                        help="un cochon porté avec le joueur, jugé par chaque client (CAP-14)")
    parser.add_argument("--cout", action="store_true",
                        help="le temps que le portage prend à chaque tick du client, dans son rapport (CAP-14)")
    parser.add_argument("--profil", action="store_true",
                        help="un profil JFR du client (.runs/campagne/portage/profil-client-<latence>.jfr)")
    parser.add_argument("--poussee", action="store_true",
                        help="le véhicule figé et mené contre le joueur debout au sol ; seul le serveur juge (ADR-183 D4)")
    parser.add_argument("--gigue", type=int, default=0, metavar="MS",
                        help="gigue du relais : chaque envoi attend de 0 à MS millisecondes de plus, au hasard")
    parser.add_argument("--retard", action="store_true",
                        help="relever le retard réel du porté face à celui du serveur ; puis tools/campagne/retard.py")
    parser.add_argument("--siege", metavar="VEHICULE",
                        help="asseoir le porté dans ce véhicule d'essai : seul le verdict de l'observateur compte")
    parser.add_argument("--valeurs", action="store_true",
                        help="avec --siege et un véhicule à réservoir : l'observateur doit lire le carburant, le mouillé et"
                             " l'usure que le serveur a posés")
    parser.add_argument("--echelle", type=float, metavar="FACTEUR",
                        help="avec --siege : le serveur change l'échelle du véhicule occupé en cours de mesure (ADR-189) ;"
                             " l'observateur juge sa taille vue, que le porté reste assis, et sa place suivie")
    parser.add_argument("--boucle", choices=("horizon", "solidaire"), default="",
                        help="le porté debout dans un véhicule qui boucle, à l'horizon tenu ou en vue solidaire : son corps ne"
                             " tourne pas dans son siège aux pôles (ADR-209, tranche 7)")
    parser.add_argument("--place", default="conducteur",
                        help="avec --siege : la place (conducteur : la voiture reste ; une autre : le serveur la conduit)")
    arguments = parser.parse_args()
    if arguments.boucle and not arguments.siege:
        arguments.siege = "axion:test/vehicule_assiette"
    try:
        if arguments.siege:
            os.environ["AXION_ESSAI_SIEGE"] = arguments.siege
            os.environ["AXION_ESSAI_PLACE"] = arguments.place
        if arguments.echelle:
            if not arguments.siege:
                raise RuntimeError("--echelle demande --siege : le porté doit être assis dans le véhicule")
            os.environ["AXION_ESSAI_ECHELLE"] = str(arguments.echelle)
        else:
            os.environ.pop("AXION_ESSAI_ECHELLE", None)
        if arguments.valeurs:
            os.environ["AXION_ESSAI_VALEURS"] = "1"
        if arguments.retard:
            os.environ["AXION_ESSAI_RETARD"] = "1"
        vert = essai(arguments.latence, arguments.film, arguments.observateur or bool(arguments.siege),
                     bool(arguments.siege), arguments.gigue, arguments.ascenseur, arguments.poussee, arguments.profil,
                     arguments.attelage, arguments.mob, arguments.cout, arguments.poste, arguments.boucle)
    except (RuntimeError, subprocess.TimeoutExpired) as faute:
        print(f"ÉCHEC : {faute}")
        vert = False
    print("essai du portage : " + ("réussi" if vert else "en échec"))
    return 0 if vert else 1


if __name__ == "__main__":
    sys.exit(main())

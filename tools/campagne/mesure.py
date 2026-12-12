#!/usr/bin/env python3
"""CAP-53 : la mesure du parallélisme et des cœurs côté serveur, par paliers de véhicules.

Un serveur dédié (`runServer`, sous `AXION_MESURE=<paliers>`), sans joueur, pose des véhicules d'essai, les conduit en
cercle, et relève à chaque palier (`MesurePerformance`, contenu de développement) : le temps CPU du thread du serveur et
du processus, le pas de la simulation native et ses étapes, le palier du gouverneur, la vitesse des véhicules. La
campagne relève en plus, entre les deux marques de chaque fenêtre, le temps CPU de **chaque thread du processus** avec son
nom (Windows) : c'est ce qui distingue le pool natif d'AXION (`axion-job-*`) du reste.

Les threads se relèvent du dehors, une à trois secondes après chaque marque : le serveur garde le même palier encore
200 ticks après la fenêtre, pour que le relevé de fin ne tombe ni dans le palier suivant ni dans l'arrêt.

Les chiffres ne valent que pour la machine et la date du rapport, et seulement si rien d'autre ne tourne : prendre le
verrou des lancements de Minecraft avant, là où il y en a un.

Avec --client, un vrai client (`runEssaiClientMesure`, `MesureClient`) se connecte, se tient en spectateur devant la
grille et relève la durée de chaque image sur les mêmes fenêtres ; le serveur lui envoie des véhicules jusqu'à 288 blocs
(portée de diffusion des entités à 300 %, distance de vue de 20 chunks), réglés le temps de la campagne.

Avec --portes K (CAP-14), chaque véhicule d'un palier unique porte K porte-armures ; avec --sol en plus, les mêmes sont
au sol à l'écart de toute assembly : la différence des deux est le coût du portage au serveur. Avec --joueurs K, de
même pour K joueurs simulés par véhicule (leur transport, `ServerCarry`, que des porte-armures ne passent pas par là).

Avec --reliure N (CAP-33), au lieu de la fenêtre ordinaire, les véhicules sont reliés N fois à une definition rechargée et
la durée par assembly se dit en médiane (.runs/campagne/mesure/reliure.md).

Avec --banc, la course des bancs B-13 et B-16 : fenêtres de 60 s, chaque tick gardé dans rapport.json ;
`tools/bench/bench.py import-mesure` en fait les résultats archivés de benchmarks/results. --spectateurs K fait entrer K
joueurs simulés, sans client, qui reçoivent les instantanés.

Avec --clients N (CAP-53), N vrais clients se connectent, bridés (30 images/s, rendu 8 chunks, fenêtre 854×480, tas de
2 Go) : à chaque palier, ceux des véhicules les plus proches du milieu de la grille les conduisent par les touches du jeu,
les autres volent au-dessus. --vehicule choisit la definition posée (axion:test/vehicule_engrenage porte un couplage),
--corps R pose R corps rigides par véhicule, au sol, tenus éveillés.
--budget-sim NS règle budgets.sim_ns_per_tick le temps de la course (0 : sans limite) : sans lui, au-delà du budget, le
gouverneur dégrade puis fige, et la fenêtre ne mesure plus le coût du pas.

Chaque campagne relève aussi, toutes les deux secondes, le temps CPU et la mémoire de tous les processus de la machine
(Windows) : ce que prennent le serveur, les clients et le reste pendant chaque fenêtre, pour écarter une course qu'un
build ou un autre essai a croisée. Avec --verrou, elle note aussi les lignes étrangères du verrou des lancements.

--agreger a b c lit les rapports de plusieurs courses (--nom a, b, c) et dit, par palier, la médiane et l'étendue ;
--autres-max N en écarte les fenêtres où d'autres processus ont pris plus de N cœurs, et les nomme.

Usage : python tools/campagne/mesure.py [--paliers 0,1,8,32,64,128] [--client | --clients N] [--vehicule ID] [--corps R]
        [--portes K | --joueurs K [--sol]] [--budget-sim NS] [--nom NOM] [--verrou FICHIER]
(JAVA_HOME : un JDK 17)
Rapport : .runs/campagne/mesure[/NOM]/rapport.md et rapport.json
"""

from __future__ import annotations

import argparse
import datetime
import json
import os
import re
import shutil
import statistics
import subprocess
import sys
import time
from pathlib import Path

from prediction import GRADLE, JOURNAL_SERVEUR, RACINE, SERVEUR_PRET_S, arreter

SORTIES = RACINE / ".runs/campagne/mesure"
CLIENT = RACINE / ".runs/essai-mesure"
RELEVE_CLIENT = CLIENT / "mesure-client.jsonl"
PROPRIETES = RACINE / ".runs/server/server.properties"
REGLAGES_CLIENT = {"entity-broadcast-range-percentage": "300", "view-distance": "20"}
RELEVE_SERVEUR = RACINE / ".runs/server/mesure/rapport.jsonl"
DUREE_MAX_S = 1800

# Le temps CPU et le nom de chaque thread d'un processus ; Windows seulement.
THREADS_PS = r"""
Add-Type -Namespace Ax -Name K -MemberDefinition @'
[DllImport("kernel32.dll")] public static extern System.IntPtr OpenThread(uint a, bool b, uint c);
[DllImport("kernel32.dll")] public static extern bool CloseHandle(System.IntPtr h);
[DllImport("kernel32.dll")] public static extern int GetThreadDescription(System.IntPtr h, out System.IntPtr d);
'@
$p = Get-Process -Id PIDICI
foreach ($t in $p.Threads) {
  $nom = ''
  $h = [Ax.K]::OpenThread(0x0800, $false, [uint32]$t.Id)
  if ($h -ne [IntPtr]::Zero) {
    $d = [IntPtr]::Zero
    if ([Ax.K]::GetThreadDescription($h, [ref]$d) -ge 0 -and $d -ne [IntPtr]::Zero) {
      $nom = [Runtime.InteropServices.Marshal]::PtrToStringUni($d)
    }
    [void][Ax.K]::CloseHandle($h)
  }
  try { $c = $t.TotalProcessorTime.TotalSeconds } catch { $c = 0 }
  "{0}`t{1}`t{2}" -f $t.Id, $c.ToString([Globalization.CultureInfo]::InvariantCulture), $nom
}
"""


def threads(pid: int) -> dict[int, tuple[float, str]]:
    if os.name != "nt":
        return {}
    sortie = subprocess.run(["powershell", "-NoProfile", "-Command", THREADS_PS.replace("PIDICI", str(pid))],
                            capture_output=True, text=True, encoding="utf-8", errors="replace", timeout=60).stdout
    releve = {}
    for ligne in sortie.splitlines():
        champs = ligne.split("\t")
        if len(champs) >= 2 and champs[0].isdigit():
            releve[int(champs[0])] = (float(champs[1]), champs[2] if len(champs) > 2 else "")
    return releve


def groupes(debut: dict, fin: dict) -> dict[str, float]:
    """Le temps CPU de la fenêtre, par famille de threads ; un thread né pendant elle compte entier."""
    total: dict[str, float] = {}
    for tid, (temps, nom) in fin.items():
        passe = temps - debut.get(tid, (0.0, ""))[0]
        famille = re.sub(r"[-# ]*\d+$", "", nom).strip() or "(sans nom)"
        total[famille] = total.get(famille, 0.0) + max(0.0, passe)
    return total


# Toutes les deux secondes, chaque processus : son temps CPU et sa mémoire ; une JVM se range d'après sa ligne de
# commande (le serveur et les clients de cette copie, les daemons de Gradle, le reste).
RELEVE_PS = r"""
$ErrorActionPreference = 'SilentlyContinue'
$copie = [regex]::Escape('COPIEICI')
$rangs = @{}
while ($true) {
  $t = [DateTimeOffset]::UtcNow.ToUnixTimeMilliseconds()
  $lignes = foreach ($p in [System.Diagnostics.Process]::GetProcesses()) {
    if ($p.Id -eq 0) { continue }
    $nom = $p.ProcessName
    if ($nom -eq 'java' -or $nom -eq 'javaw') {
      if (-not $rangs.ContainsKey($p.Id)) {
        $c = (Get-CimInstance Win32_Process -Filter "ProcessId=$($p.Id)").CommandLine
        $x = [regex]::Match($c, '-Xmx(\S+)').Groups[1].Value.Trim('"')
        $r = if ($c -match 'GradleDaemon') { 'daemon' }
          elseif ($c -match 'GradleWrapperMain') { 'wrapper' }
          elseif ($c -match $copie -and $c -match '--username\s+"?(Mesure\d+)') { "client:$($Matches[1])" }
          elseif ($c -match $copie -and $c -match '--nogui') { 'serveur' }
          elseif ($c -match $copie) { 'copie' }
          else { 'java-autre' }
        $rangs[$p.Id] = "$r|$x"
      }
      $nom = $rangs[$p.Id]
    }
    $cpu = 0
    try { $cpu = $p.TotalProcessorTime.TotalSeconds } catch {}
    "{0}`t{1}`t{2}`t{3}`t{4}`t{5}" -f $t, $p.Id, $nom, $cpu.ToString([Globalization.CultureInfo]::InvariantCulture), $p.WorkingSet64, $p.PrivateMemorySize64
  }
  $lignes
  [Console]::Out.Flush()
  Start-Sleep -Milliseconds 2000
}
"""


def lancer_releve(fichier: Path):
    """Démarre le relevé des processus de la machine ; None hors de Windows."""
    if os.name != "nt":
        return None
    script = fichier.with_suffix(".ps1")
    script.write_text(RELEVE_PS.replace("COPIEICI", RACINE.name), encoding="utf-8-sig")
    sortie = open(fichier, "w", encoding="utf-8")
    processus = subprocess.Popen(["powershell", "-NoProfile", "-ExecutionPolicy", "Bypass", "-File", str(script)],
                                 stdin=subprocess.DEVNULL, stdout=sortie, stderr=subprocess.DEVNULL)
    return processus, sortie


def lire_releve(fichier: Path) -> list[tuple[float, dict[int, tuple[str, float, int, int]]]]:
    instants: dict[int, dict[int, tuple[str, float, int, int]]] = {}
    for ligne in fichier.read_text("utf-8", "replace").splitlines():
        champs = ligne.split("\t")
        if len(champs) != 6 or not champs[0].isdigit():
            continue
        t, pid, nom, cpu, ws, prive = champs
        instants.setdefault(int(t), {})[int(pid)] = (nom, float(cpu), int(ws), int(prive))
    return [(t / 1000.0, instants[t]) for t in sorted(instants)]


def famille_de(nom: str) -> str:
    rang = nom.split("|", 1)[0]
    if rang.startswith("client:"):
        return "clients"
    if rang in ("serveur", "daemon", "java-autre"):
        return rang
    return "mien" if rang in ("wrapper", "copie") else "autres"


def charge(instants: list, debut: float, fin: float, coeurs: int) -> dict:
    """Ce que la machine a pris sur une fenêtre, en cœurs par famille, et la mémoire de chaque JVM."""
    dedans = [(t, p) for t, p in instants if debut - 1.0 <= t <= fin + 1.0]
    if len(dedans) < 2:
        return {}
    cpu: dict[str, float] = {}
    for (_, avant), (_, apres) in zip(dedans, dedans[1:]):
        for pid, (nom, temps, _, _) in apres.items():
            passe = temps - avant[pid][1] if pid in avant else temps
            famille = famille_de(nom)
            cpu[famille] = cpu.get(famille, 0.0) + max(0.0, passe)
    duree = dedans[-1][0] - dedans[0][0]
    en_coeurs = {famille: round(valeur / duree, 3) for famille, valeur in cpu.items()}
    return {"coeurs": en_coeurs, "machine_pct": round(100.0 * sum(cpu.values()) / duree / coeurs, 1),
            "releves": len(dedans)}


def memoires(instants: list) -> dict[str, dict]:
    """Le pic de mémoire de chaque JVM de la campagne, en Mo."""
    pics: dict[str, dict] = {}
    for _, processus in instants:
        for nom, _, ws, prive in processus.values():
            rang, _, xmx = nom.partition("|")
            if rang == "serveur" or rang.startswith("client:") or rang in ("daemon", "wrapper"):
                pic = pics.setdefault(rang, {"xmx": xmx, "residente_mo": 0, "privee_mo": 0})
                pic["residente_mo"] = max(pic["residente_mo"], ws >> 20)
                pic["privee_mo"] = max(pic["privee_mo"], prive >> 20)
    return pics


def lignes_etrangeres(verrou: Path | None, mien: str) -> list[str]:
    if verrou is None or not verrou.exists():
        return []
    return [l.strip() for l in verrou.read_text("utf-8", "replace").splitlines() if l.strip() and mien not in l]


def machine() -> str:
    if os.name != "nt":
        return "machine non relevée"
    commande = ("$c = Get-CimInstance Win32_Processor | Select-Object -First 1; "
                "$m = (Get-CimInstance Win32_ComputerSystem).TotalPhysicalMemory; "
                "'{0} ; {1} coeurs, {2} threads ; {3:N0} Go' -f $c.Name.Trim(), $c.NumberOfCores,"
                " $c.NumberOfLogicalProcessors, ($m / 1GB)")
    return subprocess.run(["powershell", "-NoProfile", "-Command", commande], capture_output=True, text=True,
                          errors="replace", timeout=60).stdout.strip()


def autres_java() -> int:
    if os.name != "nt":
        return -1
    sortie = subprocess.run(["tasklist", "/FI", "IMAGENAME eq java.exe", "/NH"], capture_output=True, text=True,
                            errors="replace").stdout
    return sum(1 for ligne in sortie.splitlines() if ligne.lower().startswith("java.exe"))


def regler_serveur(valeurs: dict[str, str]) -> str | None:
    """Pose des réglages dans server.properties ; rend le contenu d'avant, None s'il n'existait pas."""
    avant = PROPRIETES.read_text("utf-8") if PROPRIETES.exists() else None
    lignes = [l for l in (avant or "").splitlines() if l.split("=", 1)[0] not in valeurs]
    lignes += [f"{cle}={valeur}" for cle, valeur in valeurs.items()]
    PROPRIETES.parent.mkdir(parents=True, exist_ok=True)
    PROPRIETES.write_text("\n".join(lignes) + "\n", encoding="utf-8")
    return avant


def rendre_serveur(avant: str | None) -> None:
    if avant is None:
        PROPRIETES.unlink(missing_ok=True)
    else:
        PROPRIETES.write_text(avant, encoding="utf-8")


def dossier_client(numero: int) -> Path:
    return RACINE / f".runs/essai-mesure{numero}"


def lancer_client(numero: int, sortie) -> subprocess.Popen:
    commande = [str(GRADLE), ":axion-mod:runEssaiClientMesure", f"-PmesureClient={numero}", "-PmesureImages=30",
                "-PmesureDistance=8", "-PmesureLargeur=854", "-PmesureHauteur=480", "-PmesureXmx=2G"]
    return subprocess.Popen(commande, cwd=RACINE, stdin=subprocess.DEVNULL, stdout=sortie, stderr=subprocess.STDOUT)


def campagne(paliers: str, avec_client: bool = False, profil: bool = False, portes: int = 0,
             au_sol: bool = False, joueurs: int = 0, reliures: int = 0, clients: int = 0,
             vehicule: str = "", corps: float = 0.0, verrou: Path | None = None, mien: str = "",
             sorties: Path = SORTIES, budget_sim: int | None = None, banc: bool = False,
             spectateurs: int = 0) -> dict:
    sorties.mkdir(parents=True, exist_ok=True)
    for fichier in (JOURNAL_SERVEUR, RELEVE_SERVEUR, RELEVE_CLIENT):
        fichier.unlink(missing_ok=True)
    for numero in range(1, clients + 1):
        (dossier_client(numero) / "mesure-client.jsonl").unlink(missing_ok=True)
        (dossier_client(numero) / "config").mkdir(parents=True, exist_ok=True)
    for fichier in ("axion-common.toml", "axion-client.toml", "axion-server.toml"):
        (RACINE / ".runs/server/config" / fichier).unlink(missing_ok=True)
    if budget_sim is not None:
        # AXION complète les clés absentes avec leurs défauts ; 0 : sans limite, le gouverneur ne descend plus.
        reglage = RACINE / ".runs/server/config/axion-common.toml"
        reglage.parent.mkdir(parents=True, exist_ok=True)
        reglage.write_text(f"[budgets]\nsim_ns_per_tick = {budget_sim}\n", encoding="utf-8")
    shutil.rmtree(RACINE / ".runs/server/mesure-monde", ignore_errors=True)
    environnement = dict(os.environ, AXION_MESURE=paliers)
    for autre in ("AXION_ESSAI_PREDICTION", "AXION_ESSAI_PORTEUR"):
        environnement.pop(autre, None)
    journal = sorties / "serveur.log"
    environnement.pop("AXION_MESURE_CLIENT", None)
    environnement.pop("AXION_MESURE_PORTES", None)
    environnement.pop("AXION_MESURE_JOUEURS", None)
    environnement.pop("AXION_MESURE_PORTES_SOL", None)
    environnement.pop("AXION_MESURE_PROFIL", None)
    environnement.pop("AXION_MESURE_RELIURE", None)
    environnement.pop("AXION_MESURE_CLIENTS", None)
    environnement.pop("AXION_MESURE_VEHICULE", None)
    environnement.pop("AXION_MESURE_CORPS", None)
    environnement.pop("AXION_MESURE_BANC", None)
    environnement.pop("AXION_MESURE_SPECTATEURS", None)
    if banc:
        environnement["AXION_MESURE_BANC"] = "1"
    if spectateurs:
        environnement["AXION_MESURE_SPECTATEURS"] = str(spectateurs)
    if clients:
        environnement["AXION_MESURE_CLIENTS"] = str(clients)
    if vehicule:
        environnement["AXION_MESURE_VEHICULE"] = vehicule
    if corps:
        environnement["AXION_MESURE_CORPS"] = str(corps)
    if reliures:
        environnement["AXION_MESURE_RELIURE"] = str(reliures)
    if profil:
        environnement["AXION_MESURE_PROFIL"] = "1"
        # JFR n'ouvre pas son fichier dans un dossier absent.
        RELEVE_SERVEUR.parent.mkdir(parents=True, exist_ok=True)
    if portes:
        environnement["AXION_MESURE_PORTES"] = str(portes)
    if joueurs:
        environnement["AXION_MESURE_JOUEURS"] = str(joueurs)
    if (portes or joueurs) and au_sol:
        environnement["AXION_MESURE_PORTES_SOL"] = "1"
    client = None
    sortie_client = None
    # Le monde plat et le port des essais, quel que soit le dossier ; rendus tels qu'avant à la fin.
    reglages = {"level-type": "minecraft\\:flat", "online-mode": "false", "server-port": "25599"}
    if avec_client:
        environnement["AXION_MESURE_CLIENT"] = "1"
        reglages.update(REGLAGES_CLIENT)
        (CLIENT / "config").mkdir(parents=True, exist_ok=True)
    proprietes_avant = regler_serveur(reglages)
    familles: dict[int, dict[str, float]] = {}
    fenetres: dict[int, list[float]] = {}
    etrangeres: list[tuple[float, str]] = []
    lances: list[tuple[subprocess.Popen, object, Path]] = []
    fichier_processus = sorties / "processus.tsv"
    releve = lancer_releve(fichier_processus)
    with open(journal, "w", encoding="utf-8") as sortie:
        # Une entrée propre à chaque lancement : héritant du même tube, le client attendait que le serveur, qui
        # lit le sien, s'arrête (2026-12-05).
        serveur = subprocess.Popen([str(GRADLE), ":axion-mod:runServer"], cwd=RACINE, env=environnement,
                                   stdin=subprocess.DEVNULL, stdout=sortie, stderr=subprocess.STDOUT)
    try:
        depart = time.monotonic()
        lu = 0
        debuts: dict[int, dict] = {}
        pids: dict[int, int] = {}
        while True:
            texte = JOURNAL_SERVEUR.read_text("utf-8", "replace") if JOURNAL_SERVEUR.exists() else ""
            nouveau, lu = texte[lu:], len(texte)
            for m in re.finditer(r"\[mesure\] (debut|fin) (\d+)(?: pid (\d+))?", nouveau):
                palier = int(m.group(2))
                if m.group(1) == "debut":
                    fenetres[palier] = [time.time(), 0.0]
                    pids[palier] = int(m.group(3))
                    debuts[palier] = threads(pids[palier])
                    print(f"palier {palier} : fenêtre ouverte", flush=True)
                elif palier in debuts:
                    fenetres[palier][1] = time.time()
                    familles[palier] = groupes(debuts[palier], threads(pids[palier]))
                    print(f"palier {palier} : fenêtre relevée", flush=True)
            if avec_client and client is None and "Done (" in texte:
                sortie_client = open(sorties / "client.log", "w", encoding="utf-8")
                commande = [str(GRADLE), ":axion-mod:runEssaiClientMesure"] + (["-PmesureProfil"] if profil else [])
                client = subprocess.Popen(commande, cwd=RACINE, stdin=subprocess.DEVNULL,
                                          stdout=sortie_client, stderr=subprocess.STDOUT)
            if client is not None and client.poll() is not None and "[mesure] terminee" not in texte:
                raise RuntimeError(f"client sorti avant la fin (voir {sorties / 'client.log'})")
            if len(lances) < clients and "Done (" in texte and (
                    not lances or "[mesure-client] connexion" in lances[-1][2].read_text("utf-8", "replace")):
                numero = len(lances) + 1
                chemin = sorties / f"client{numero}.log"
                flux = open(chemin, "w", encoding="utf-8")
                lances.append((lancer_client(numero, flux), flux, chemin))
                print(f"client {numero} lancé", flush=True)
            for processus, _, chemin in lances:
                if processus.poll() is not None and "[mesure] terminee" not in texte:
                    raise RuntimeError(f"client sorti avant la fin (voir {chemin})")
            for ligne in lignes_etrangeres(verrou, mien):
                etrangeres.append((time.time(), ligne))
            if "[mesure] terminee" in texte or serveur.poll() is not None:
                break
            if "Done (" not in texte and time.monotonic() - depart > SERVEUR_PRET_S:
                raise RuntimeError(f"serveur pas prêt (voir {journal})")
            if time.monotonic() - depart > DUREE_MAX_S:
                raise RuntimeError("mesure trop longue")
            time.sleep(0.5)
        try:
            if client is not None:
                client.wait(timeout=180)
            for processus, _, _ in lances:
                processus.wait(timeout=180)
            serveur.wait(timeout=120)
        except subprocess.TimeoutExpired:
            pass
    finally:
        if client is not None:
            arreter(client)
        if sortie_client is not None:
            sortie_client.close()
        for processus, flux, _ in lances:
            arreter(processus)
            flux.close()
        arreter(serveur)
        rendre_serveur(proprietes_avant)
        if releve is not None:
            releve[0].kill()
            releve[1].close()
    if not RELEVE_SERVEUR.exists():
        raise RuntimeError(f"aucun relevé du serveur (voir {journal})")
    releves = [json.loads(ligne) for ligne in RELEVE_SERVEUR.read_text("utf-8").splitlines() if ligne.strip()]
    images = {}
    if avec_client:
        if not RELEVE_CLIENT.exists():
            raise RuntimeError(f"aucun relevé du client (voir {sorties / 'client.log'})")
        for ligne in RELEVE_CLIENT.read_text("utf-8").splitlines():
            if ligne.strip():
                releve = json.loads(ligne)
                images[releve["vehicules"]] = releve
    par_client: dict[int, list[dict]] = {}
    for numero in range(1, clients + 1):
        chemin = dossier_client(numero) / "mesure-client.jsonl"
        if not chemin.exists():
            raise RuntimeError(f"aucun relevé du client {numero} (voir {sorties / f'client{numero}.log'})")
        for ligne in chemin.read_text("utf-8").splitlines():
            if ligne.strip():
                un = json.loads(ligne)
                par_client.setdefault(un["vehicules"], []).append(un)
    instants = lire_releve(fichier_processus) if releve is not None else []
    coeurs = os.cpu_count() or 1
    for un in releves:
        palier = un["vehicules"]
        un["threads_cpu_s"] = familles.get(palier, {})
        if avec_client:
            un["client"] = images.get(palier)
        if clients:
            un["clients"] = par_client.get(palier, [])
        debut, fin = fenetres.get(palier, [0.0, 0.0])
        un["charge"] = charge(instants, debut, fin, coeurs)
        un["verrou_etranger"] = sorted({l for t, l in etrangeres if debut <= t <= fin})
    souris = [("souris libre" in chemin.read_text("utf-8", "replace")) for _, _, chemin in lances]
    return {"releves": releves, "memoire": memoires(instants), "souris_libre": souris}


def rapport(releves: list[dict], materiel: str, avant: int) -> str:
    lignes = [f"# Mesure du serveur (CAP-53), {datetime.datetime.now():%Y-%m-%d %H:%M}", "",
              f"Machine : {materiel}. Processus `java.exe` présents avant le lancement : {avant}.",
              "Serveur dédié de développement"
              + (", un client spectateur connecté" if any(r.get("client") for r in releves)
                 else f", {releves[0]['joueurs']} vrai(s) joueur(s) connecté(s)" if releves and releves[0].get("joueurs")
                 else ", sans joueur")
              + f", véhicules d'essai conduits en cercle ; fenêtre de {int(releves[0].get('ticks') or 600) if releves else 600} ticks"
              " après 600 d'établissement (le temps que la compilation Java à la volée se calme). Valeurs de cette machine seulement.", "",
              "| véhicules | TPS | CPU thread serveur (ms/tick) | pas natif moyen / p95 (ms) | contacts (ms) |"
              " intégration (ms) | cœurs utilisés (processus) | part du thread serveur | gouverneur | vitesse (m/s) |",
              "|---|---|---|---|---|---|---|---|---|---|"]
    for r in releves:
        lignes.append("| {v} | {tps:.1f} | {srv:.2f} | {pas:.2f} / {p95:.2f} | {c:.2f} | {i:.2f} | {coeurs:.2f} |"
                      " {part:.0%} | {g} | {vit:.1f} |".format(
                          v=r["vehicules"], tps=r["ticks"] / r["murale_s"],
                          srv=1000 * r["cpu_thread_serveur_s"] / r["ticks"], pas=r["pas_ms_moyen"],
                          p95=r["pas_ms_p95"], c=r["contacts_ms"], i=r["integration_ms"],
                          coeurs=r["cpu_processus_s"] / r["murale_s"],
                          part=r["cpu_thread_serveur_s"] / max(r["cpu_processus_s"], 1e-9),
                          g=r["palier_gouverneur"], vit=r["vitesse_moyenne_m_s"]))
    lignes += ["", "## Le tick, le tas, les joueurs", "",
               "| véhicules | tick moyen / p95 / max (ms) | fin de tick d'AXION moyen / p95 (ms) | envoi des instantanés"
               " (ms) | corps actifs | corps posés | tas moyen / max / après GC (Mo, limite) | GC (nombre, ms) |"
               " conducteurs | vitesse des conducteurs (m/s) | entrées par tick | assemblies suivies | octets/s |",
               "|---|---|---|---|---|---|---|---|---|---|---|---|---|"]
    for r in releves:
        entrees = ", ".join(f"{e:.2f}" for e in r.get("entrees_par_tick", [])) or "-"
        lignes.append(f"| {r['vehicules']} | {r['tick_ms_moyen']:.2f} / {r['tick_ms_p95']:.2f} / {r['tick_ms_max']:.1f} |"
                      f" {r['fin_ms_moyen']:.2f} / {r['fin_ms_p95']:.2f} | {r['envoi_ms_moyen']:.3f} |"
                      f" {r['corps_actifs_max']} | {r['corps_poses']} |"
                      f" {r['tas_moyen_mo']:.0f} / {r['tas_max_mo']:.0f} / {r['tas_apres_gc_mo']:.0f}"
                      f" ({r['tas_limite_mo']}) | {r['gc_nombre']}, {r['gc_ms']} | {r['conducteurs']} |"
                      f" {r['vitesse_conducteurs_m_s']:.1f} | {entrees} | {r['assemblies_suivies_moyen']:.0f} |"
                      f" {r['octets_snapshots_par_s']} |")
    lignes += ["", "## La machine pendant chaque fenêtre (cœurs occupés)", "",
               "| véhicules | machine (%) | serveur | clients | daemons Gradle | autres JVM | autres processus |"
               " lignes étrangères au verrou |", "|---|---|---|---|---|---|---|---|"]
    for r in releves:
        c = r.get("charge", {})
        k = c.get("coeurs", {})
        lignes.append(f"| {r['vehicules']} | {c.get('machine_pct', 0):.1f} | {k.get('serveur', 0):.2f} |"
                      f" {k.get('clients', 0):.2f} | {k.get('daemon', 0):.2f} | {k.get('java-autre', 0):.2f} |"
                      f" {k.get('autres', 0):.2f} | {len(r.get('verrou_etranger', []))} |")
    lignes += ["", "## Temps CPU par famille de threads, en secondes sur la fenêtre", ""]
    for r in releves:
        fortes = sorted(r["threads_cpu_s"].items(), key=lambda x: -x[1])[:8]
        axion = sum(v for k, v in r["threads_cpu_s"].items() if k.startswith("axion"))
        lignes.append(f"- **{r['vehicules']} véhicules** (fenêtre de {r['murale_s']:.1f} s) : "
                      + " ; ".join(f"`{k}` {v:.2f}" for k, v in fortes) + f" ; pool natif d'AXION {axion:.3f}")
    for r in releves:
        if r.get("portes_par_vehicule"):
            lignes.append(f"- porte-armures : {r['portes_par_vehicule']} par véhicule, "
                          + ("au sol, à l'écart" if r["au_sol"] else "lâchés dessus")
                          + f" ; portés en moyenne sur la fenêtre : {r['portes_moyens']}")
    for r in releves:
        if r.get("joueurs_par_vehicule"):
            lignes.append(f"- joueurs simulés : {r['joueurs_par_vehicule']} par véhicule, "
                          + ("au sol, à l'écart" if r["au_sol"] else "debout dessus")
                          + f" ; portés en moyenne sur la fenêtre : {r['joueurs_portes_moyens']}")
    clients = [r["client"] for r in releves if r.get("client")]
    if clients:
        c0 = clients[0]
        lignes += ["", "## Le client", "",
                   f"Un client de développement, spectateur en retrait de la grille, fenêtre de {c0['largeur']}×"
                   f"{c0['hauteur']}, synchronisation verticale coupée, fréquence illimitée, distance de rendu de 20"
                   f" chunks, interface cachée, sur la même machine que le serveur. Carte : {c0['carte']}.", "",
                   "| véhicules | connus du client | images/s | image moyenne (ms) | p50 | p95 | p99 | max | tas (Mo) |"
                   " tick moyen / p95 (ms) | images > 15 ms (dont avec un tick) | images avec un tick |",
                   "|---|---|---|---|---|---|---|---|---|---|---|---|"]
        for c in clients:
            lignes.append("| {v} | {k} | {fps:.0f} | {m:.2f} | {p50:.2f} | {p95:.2f} | {p99:.2f} | {mx:.1f} |"
                          " {tas} | {tm:.2f} / {tp:.2f} | {l} ({lt}) | {at} |".format(
                                            tm=c["tick_ms_moyen"], tp=c["tick_ms_p95"], l=c["lentes"],
                                            lt=c["lentes_avec_tick"], at=c["images_avec_tick"],
                                            v=c["vehicules"], k=c["connues"], fps=c["images"] / c["secondes"],
                                            m=c["image_ms_moyenne"], p50=c["image_ms_p50"], p95=c["image_ms_p95"],
                                            p99=c["image_ms_p99"], mx=c["image_ms_max"], tas=c["tas_mo"]))
    return "\n".join(lignes) + "\n"


# Ce que --agreger résume par palier, avec son unité.
GRANDEURS = [
    ("TPS", lambda r: r["ticks"] / r["murale_s"], 2),
    ("tick moyen (ms)", lambda r: r["tick_ms_moyen"], 2),
    ("tick p95 (ms)", lambda r: r["tick_ms_p95"], 2),
    ("tick max (ms)", lambda r: r["tick_ms_max"], 1),
    ("fin de tick d'AXION (ms)", lambda r: r["fin_ms_moyen"], 2),
    ("pas natif moyen (ms)", lambda r: r["pas_ms_moyen"], 2),
    ("pas natif p95 (ms)", lambda r: r["pas_ms_p95"], 2),
    ("dont intégration (ms)", lambda r: r["integration_ms"], 2),
    ("dont joints (ms)", lambda r: r["joints_ms"], 2),
    ("dont contacts (ms)", lambda r: r["contacts_ms"], 3),
    ("envoi des instantanés (ms)", lambda r: r["envoi_ms_moyen"], 3),
    ("CPU du thread serveur (ms/tick)", lambda r: 1000 * r["cpu_thread_serveur_s"] / r["ticks"], 2),
    ("cœurs du processus serveur", lambda r: r["cpu_processus_s"] / r["murale_s"], 2),
    ("palier du gouverneur (le plus haut)", lambda r: r["palier_gouverneur"], 0),
    ("ticks de la fenêtre en palier dégradé (%)",
     lambda r: 100.0 * sum(n for niveau, n in r["ticks_par_palier"].items() if niveau != "0") / r["ticks"], 0),
    ("ticks de la fenêtre au palier SAFE (%)",
     lambda r: 100.0 * r["ticks_par_palier"].get("4", 0) / r["ticks"], 0),
    ("ticks au-delà de 50 ms", lambda r: r["ticks_au_dela_de_50_ms"], 0),
    ("tas max (Mo)", lambda r: r["tas_max_mo"], 0),
    ("tas après GC (Mo)", lambda r: r["tas_apres_gc_mo"], 0),
    ("GC (ms par fenêtre)", lambda r: r["gc_ms"], 0),
    ("vitesse moyenne (m/s)", lambda r: r["vitesse_moyenne_m_s"], 1),
    ("octets d'instantanés par seconde", lambda r: r["octets_snapshots_par_s"], 0),
    ("assemblies suivies (somme des joueurs)", lambda r: r["assemblies_suivies_moyen"], 0),
    ("machine (%)", lambda r: r["charge"].get("machine_pct", 0), 1),
    ("pool natif axion-job (s CPU par fenêtre)", lambda r: r["threads_cpu_s"].get("axion-job", 0), 2),
    ("threads réseau Netty (s CPU par fenêtre)", lambda r: r["threads_cpu_s"].get("Netty Server IO", 0), 2),
    ("compilateur C2 (s CPU par fenêtre)", lambda r: r["threads_cpu_s"].get("C2 CompilerThread", 0), 2),
    ("cœurs des clients", lambda r: r["charge"].get("coeurs", {}).get("clients", 0), 2),
    ("cœurs des autres processus", lambda r: autres_coeurs(r), 2),
    ("corps actifs (le plus)", lambda r: r["corps_actifs_max"], 0),
    ("conducteurs", lambda r: r["conducteurs"], 0),
    ("vitesse des conducteurs (m/s)", lambda r: r["vitesse_conducteurs_m_s"], 1),
    ("entrées appliquées par tick et par conducteur",
     lambda r: statistics.mean(r["entrees_par_tick"]) if r["entrees_par_tick"] else 0, 2),
    ("ticks prédits chez les conducteurs (%)",
     lambda r: 100.0 * sum(c["ticks_predits"] for c in r.get("clients", []))
     / max(1, sum(c["ticks_conduits"] for c in r.get("clients", []))), 0),
]


def autres_coeurs(releve: dict) -> float:
    """Ce que les processus étrangers à la course ont pris sur la fenêtre, en cœurs."""
    return sum(v for k, v in releve["charge"].get("coeurs", {}).items() if k not in ("serveur", "clients", "mien"))


def lire_courses(noms: list[str], autres_max: float | None = None) -> tuple[list[dict], list[str]]:
    """
    Les rapports de plusieurs courses ; avec autres_max, sans les fenêtres que d'autres processus ont croisées au-delà
    de ce nombre de cœurs, nommées dans la seconde liste. Le critère porte sur la charge, jamais sur le résultat.
    """
    courses, ecartees = [], []
    for nom in noms:
        course = json.loads((SORTIES / nom / "rapport.json").read_text("utf-8"))
        if autres_max is not None:
            ecartees += [f"{nom} à {r['vehicules']} véh. ({autres_coeurs(r):.1f} cœurs)" for r in course["releves"]
                         if autres_coeurs(r) > autres_max]
            course["releves"] = [r for r in course["releves"] if autres_coeurs(r) <= autres_max]
        courses.append(course)
    return courses, ecartees


def agreger(noms: list[str], autres_max: float | None = None) -> str:
    """La médiane et l'étendue de plusieurs courses, palier par palier."""
    courses, ecartees = lire_courses(noms, autres_max)
    paliers = sorted({r["vehicules"] for c in courses for r in c["releves"]})
    lignes = [f"Courses : {', '.join(noms)} ({len(courses)}). Médiane [minimum – maximum].", "",
              "| grandeur | " + " | ".join(f"{p} véh." for p in paliers) + " |",
              "|---|" + "---|" * len(paliers)]
    for titre, lire, decimales in GRANDEURS:
        cellules = []
        for palier in paliers:
            valeurs = [lire(r) for c in courses for r in c["releves"] if r["vehicules"] == palier]
            mediane = statistics.median(valeurs)
            cellules.append(f"{mediane:.{decimales}f} [{min(valeurs):.{decimales}f} – {max(valeurs):.{decimales}f}]"
                            if len(valeurs) > 1 else f"{mediane:.{decimales}f}")
        lignes.append(f"| {titre} | " + " | ".join(cellules) + " |")
    pics: dict[str, int] = {}
    for course in courses:
        for rang, mesure in course["memoire"].items():
            pics[rang] = max(pics.get(rang, 0), mesure["residente_mo"])
    lignes += ["", "Mémoire résidente au pic, toutes courses : "
               + " ; ".join(f"{rang} {mo} Mo" for rang, mo in sorted(pics.items())) + "."]
    etrangeres = sorted({l for c in courses for r in c["releves"] for l in r.get("verrou_etranger", [])})
    lignes.append(f"Lignes étrangères au verrou pendant une fenêtre : {etrangeres or 'aucune'}.")
    if autres_max is not None:
        lignes.append(f"Fenêtres écartées (autres processus au-delà de {autres_max} cœurs) : "
                      + (" ; ".join(ecartees) or "aucune") + ".")
    return "\n".join(lignes) + "\n"


def rapport_de_reliure(releves: list[dict], materiel: str, avant: int) -> str:
    lignes = [f"# Mesure de la reliure à chaud (CAP-33), {datetime.datetime.now():%Y-%m-%d %H:%M}", "",
              f"Machine : {materiel}. Processus `java.exe` présents avant le lancement : {avant}.",
              "Serveur dédié de développement, sans joueur, véhicules d'essai conduits en cercle ; la definition rechargée"
              " change la masse, puis la rend. Valeurs de cette machine seulement.", "",
              "| véhicules | rechargements | ticks de reliure | reliure par assembly, médiane / p95 / max (µs) |"
              " fin de tick d'AXION à la reliure, médiane (ms) | au tick suivant (ms) | aux autres ticks (ms) | reliées par tick"
              " au plus |",
              "|---|---|---|---|---|---|---|---|"]
    for r in releves:
        lignes.append(f"| {r['vehicules']} | {r['rechargements']} | {r['ticks_de_reliure']} |"
                      f" {r['reliure_us_mediane']} / {r['reliure_us_p95']} / {r['reliure_us_max']} |"
                      f" {r['fin_reliure_ms_mediane']} | {r['fin_suivant_ms_mediane']} |"
                      f" {r['fin_autre_ms_mediane']} | {r['reliure_par_tick']} |")
    return "\n".join(lignes) + "\n"


def main() -> int:
    parser = argparse.ArgumentParser(description=__doc__.splitlines()[0])
    parser.add_argument("--paliers", default="0,1,8,32,64,128", help="nombres de véhicules, séparés par des virgules")
    parser.add_argument("--client", action="store_true", help="un vrai client relève la durée de ses images")
    parser.add_argument("--profil", action="store_true",
                        help="enregistrer des profils JFR du serveur (.runs/server/mesure/profil.jfr) et, avec"
                             " --client, du client (.runs/essai-mesure/profil.jfr)")
    parser.add_argument("--portes", type=int, default=0, help="porte-armures par véhicule (CAP-14), un seul palier")
    parser.add_argument("--joueurs", type=int, default=0, help="joueurs simulés par véhicule (CAP-14), un seul palier")
    parser.add_argument("--reliure", type=int, default=0, metavar="N",
                        help="relier les véhicules N fois à une definition rechargée et dire la durée par assembly (CAP-33)")
    parser.add_argument("--sol", action="store_true",
                        help="avec --portes ou --joueurs : les mêmes au sol, à l'écart, pour témoin")
    parser.add_argument("--clients", type=int, default=0, help="vrais clients connectés, au volant (CAP-53)")
    parser.add_argument("--vehicule", default="", help="la definition posée ; axion:test/vehicule sinon")
    parser.add_argument("--corps", type=float, default=0.0, help="corps rigides posés au sol par véhicule (ADR-202)")
    parser.add_argument("--budget-sim", type=int, metavar="NS",
                        help="budgets.sim_ns_per_tick de la course ; 0 : sans limite, le coût sans gouverneur")
    parser.add_argument("--banc", action="store_true",
                        help="bancs B-13 et B-16 : fenêtres de 60 s, chaque tick gardé dans rapport.json, pour"
                             " tools/bench/bench.py import-mesure")
    parser.add_argument("--spectateurs", type=int, default=0,
                        help="joueurs simulés en vol au-dessus de la grille, qui reçoivent ses instantanés")
    parser.add_argument("--nom", default="", help="sous-dossier du rapport, pour garder plusieurs courses")
    parser.add_argument("--verrou", type=Path, help="le fichier de verrou des lancements : ses lignes étrangères notées")
    parser.add_argument("--mien", default="", help="avec --verrou : le texte qui désigne la ligne de ce lancement")
    parser.add_argument("--agreger", nargs="+", metavar="NOM", help="résumer des courses déjà faites, sans rien lancer")
    parser.add_argument("--autres-max", type=float, metavar="COEURS",
                        help="avec --agreger : écarter les fenêtres où d'autres processus ont pris plus de cœurs")
    arguments = parser.parse_args()
    if arguments.agreger:
        print(agreger(arguments.agreger, arguments.autres_max))
        return 0
    if arguments.clients and (arguments.client or arguments.portes or arguments.joueurs or arguments.reliure):
        parser.error("--clients va sans --client, --portes, --joueurs ni --reliure")
    if (arguments.portes or arguments.joueurs) and "," in arguments.paliers:
        parser.error("--portes et --joueurs vont avec un seul palier")
    if arguments.portes and arguments.joueurs:
        parser.error("--portes et --joueurs ne vont pas ensemble")
    if arguments.reliure and (arguments.client or arguments.portes or arguments.joueurs):
        parser.error("--reliure mesure le serveur seul, sans porté ni client")
    materiel = machine()
    avant = autres_java()
    sorties = SORTIES / arguments.nom
    try:
        resultat = campagne(arguments.paliers, arguments.client, arguments.profil, arguments.portes, arguments.sol,
                            arguments.joueurs, arguments.reliure, arguments.clients, arguments.vehicule,
                            arguments.corps, arguments.verrou, arguments.mien, sorties, arguments.budget_sim,
                            arguments.banc, arguments.spectateurs)
        releves = resultat["releves"]
    except (RuntimeError, subprocess.TimeoutExpired) as faute:
        print(f"ÉCHEC : {faute}")
        return 1
    attendus = len(arguments.paliers.split(","))
    if arguments.reliure:
        texte = rapport_de_reliure(releves, materiel, avant)
        sorties.mkdir(parents=True, exist_ok=True)
        (sorties / "reliure.md").write_text(texte, encoding="utf-8")
        print(texte)
        return 0 if len(releves) == attendus and all(
            r["ticks_de_reliure"] > 0 and not r["fins_trop_courtes"] for r in releves) else 1
    texte = rapport(releves, materiel, avant)
    memoire = " ; ".join(f"{rang} (-Xmx {v['xmx'] or 'non dit'}) {v['residente_mo']} Mo résidents,"
                         f" {v['privee_mo']} Mo privés" for rang, v in sorted(resultat["memoire"].items()))
    texte += f"\nMémoire des JVM, au pic : {memoire}.\n"
    if arguments.clients:
        texte += f"Souris libre au journal de chaque client : {resultat['souris_libre']}.\n"
    sorties.mkdir(parents=True, exist_ok=True)
    (sorties / "rapport.md").write_text(texte, encoding="utf-8")
    (sorties / "rapport.json").write_text(json.dumps(dict(resultat, machine=materiel, java_avant=avant),
                                                     ensure_ascii=False, indent=1), encoding="utf-8")
    print(texte)
    return 0 if len(releves) == attendus else 1


if __name__ == "__main__":
    sys.exit(main())

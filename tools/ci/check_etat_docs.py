#!/usr/bin/env python3
"""Deux contrôles pour que les pages publiques ne décrivent plus un AXION dépassé.

Les pages qu'un visiteur lit en premier (la page d'accueil du dépôt, la feuille de route, la page d'accueil des guides, le
guide du réseau) donnent deux faits qui changent sans qu'on y pense : **le jalon courant** et **la version du protocole
réseau**. Chacun a une source unique, que ce script lit, et les pages doivent la reprendre :

- le jalon courant est dans `tasks/todo.md`, à « Jalon courant : Mx » ; le `README.md` doit dire « **Mx en cours** », la
  feuille de route doit avoir un titre « ### Mx … en cours », et la page d'accueil des guides (français et anglais) doit
  nommer « **Mx** » ;
- la version du protocole est `NetProtocol.VERSION` (« AXION-nn ») ; le guide du réseau, dans ses deux langues, la cite, et
  n'en cite aucune autre.

Sans dépendance : `python tools/ci/check_etat_docs.py` sort 0 si tout concorde, 1 sinon en disant ce qui diverge et où lire
la bonne valeur.
"""
from __future__ import annotations

import pathlib
import re
import sys

RACINE = pathlib.Path(__file__).resolve().parents[2]

SUIVI = pathlib.Path("tasks/todo.md")
PROTOCOLE = pathlib.Path("java/axion-mod/src/main/java/dev/axion/net/NetProtocol.java")
README = pathlib.Path("README.md")
FEUILLE = pathlib.Path("docs/FEUILLE-DE-ROUTE.md")
ACCUEILS = (pathlib.Path("docs/guides/index.fr.md"), pathlib.Path("docs/guides/index.en.md"))
RESEAUX = (pathlib.Path("docs/guides/NETWORKING.md"), pathlib.Path("docs/guides/NETWORKING.en.md"))


def lire(racine: pathlib.Path, relatif: pathlib.Path) -> str:
    """Le texte d'un fichier ; `tasks/todo.md` porte des octets nuls, qu'on écarte."""
    return (racine / relatif).read_bytes().decode("utf-8", errors="replace").replace("\x00", "")


def jalon_courant(racine: pathlib.Path) -> str:
    trouve = re.search(r"Jalon courant : (M\d+b?)\b", lire(racine, SUIVI))
    if trouve is None:
        raise ValueError(f"{SUIVI} : aucune ligne « Jalon courant : Mx »")
    return trouve.group(1)


def version_protocole(racine: pathlib.Path) -> str:
    trouve = re.search(r'VERSION\s*=\s*"(AXION-\d+)"', lire(racine, PROTOCOLE))
    if trouve is None:
        raise ValueError(f"{PROTOCOLE} : aucune constante VERSION = \"AXION-nn\"")
    return trouve.group(1)


def controler(racine: pathlib.Path = RACINE) -> list[str]:
    """Ce qui diverge, une phrase par écart ; vide si les pages disent ce que disent leurs sources."""
    ecarts: list[str] = []
    jalon = jalon_courant(racine)
    source = f"{SUIVI} dit « Jalon courant : {jalon} »"

    if f"**{jalon} en cours**" not in lire(racine, README):
        ecarts.append(f"{README} ne dit pas « **{jalon} en cours** » ({source})")

    titres = [ligne for ligne in lire(racine, FEUILLE).splitlines() if re.match(rf"###\s+{jalon}\s", ligne)]
    if not any("en cours" in titre for titre in titres):
        ecarts.append(f"{FEUILLE} n'a pas de titre « ### {jalon} … en cours » ({source})")

    for accueil in ACCUEILS:
        texte = lire(racine, accueil)
        if f"**{jalon}**" not in texte:
            ecarts.append(f"{accueil} ne nomme pas « **{jalon}** » ({source})")

    version = version_protocole(racine)
    for reseau in RESEAUX:
        cites = set(re.findall(r"AXION-\d+", lire(racine, reseau)))
        if version not in cites:
            ecarts.append(f"{reseau} ne cite pas {version} ({PROTOCOLE} : VERSION)")
        for autre in sorted(cites - {version}):
            ecarts.append(f"{reseau} cite {autre}, la version du protocole est {version} ({PROTOCOLE} : VERSION)")
    return ecarts


def main() -> int:
    ecarts = controler()
    for ecart in ecarts:
        print(f"ÉCART : {ecart}", file=sys.stderr)
    if ecarts:
        print(f"{len(ecarts)} page(s) publique(s) divergent de leur source.", file=sys.stderr)
        return 1
    print(f"Pages publiques à jour : jalon {jalon_courant(RACINE)}, protocole {version_protocole(RACINE)}.")
    return 0


if __name__ == "__main__":
    sys.exit(main())

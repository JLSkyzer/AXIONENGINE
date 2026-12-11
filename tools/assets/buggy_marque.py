"""Génère le buggy à repères du film : ``axion:test/buggy_marque``.

Les roues du buggy d'exemple sont des solides de révolution, sans rayon ni valve : à l'image, rien ne dit dans quel sens
elles tournent. Ce modèle est le GLB du buggy auquel chaque roue gagne un repère clair sur sa face extérieure, une barre
du moyeu à la bande de roulement, vers le haut à la pose du modèle. La definition est celle du buggy d'exemple, au modèle
près (``VehiculesDuDepotTest`` le vérifie).

La bibliothèque standard seule, aucun hasard : deux exécutions écrivent les mêmes octets. Usage, depuis la racine du
dépôt :

    python tools/assets/buggy_marque.py
"""

import json
import struct

from joints_essai import boite
from vehicule_engrenage import BUGGY, RACINE, ecrire_glb, lire_glb

EXEMPLE = RACINE / "content/examples/axion/definitions/example/buggy.json"
MODELE = RACINE / "content/test/axion/models/test/buggy_marque.glb"
DEFINITION = RACINE / "content/test/axion/definitions/test/buggy_marque.json"

# La barre : mince le long de l'essieu, 6 cm de large, du moyeu à 28 cm (le rayon de la roue est 30). Son centre dépasse
# la face du pneu (demi-largeur 0,112) pour ne pas se confondre avec elle.
DEMI = (0.008, 0.14, 0.03)
DEPORT = 0.122


def ajouter_repere(document, binaire, maillage, cote, materiau):
    """Ajoute la barre au maillage d'une roue, du côté extérieur du véhicule."""
    positions, normales, indices = boite(DEMI)
    positions = [(x + cote * DEPORT, y + DEMI[1], z) for x, y, z in positions]
    binaire += b"\x00" * (-len(binaire) % 4)
    premier = len(document["accessors"])
    bornes = {"min": [min(p[i] for p in positions) for i in range(3)],
              "max": [max(p[i] for p in positions) for i in range(3)]}
    for valeurs, format_, cible, accesseur in (
        (positions, "<3f", 34962, {"componentType": 5126, "type": "VEC3", **bornes}),
        (normales, "<3f", 34962, {"componentType": 5126, "type": "VEC3"}),
        ([(i,) for i in indices], "<H", 34963, {"componentType": 5123, "type": "SCALAR"}),
    ):
        debut = len(binaire)
        for valeur in valeurs:
            binaire += struct.pack(format_, *valeur)
        document["bufferViews"].append(
            {"buffer": 0, "byteOffset": debut, "byteLength": len(binaire) - debut, "target": cible})
        document["accessors"].append(
            {**accesseur, "bufferView": len(document["bufferViews"]) - 1, "count": len(valeurs)})
    document["meshes"][maillage]["primitives"].append(
        {"attributes": {"POSITION": premier, "NORMAL": premier + 1}, "indices": premier + 2, "material": materiau})


def modele():
    document, binaire = lire_glb(BUGGY)
    clair = next(i for i, m in enumerate(document["materials"]) if m["name"] == "phare")
    for noeud in document["nodes"]:
        if noeud.get("name", "").startswith("roue_"):
            cote = 1 if noeud["translation"][0] > 0 else -1
            ajouter_repere(document, binaire, noeud["mesh"], cote, clair)
    document["buffers"][0]["byteLength"] = len(binaire) + (-len(binaire) % 4)
    ecrire_glb(MODELE, document, binaire)


def definition():
    texte = EXEMPLE.read_text(encoding="utf-8")
    ancien = "axion:models/example/buggy.glb"
    if texte.count(ancien) != 1:
        raise SystemExit(f"{EXEMPLE} : le modèle {ancien} attendu une fois")
    DEFINITION.write_text(texte.replace(ancien, "axion:models/test/buggy_marque.glb"), encoding="utf-8", newline="\n")


if __name__ == "__main__":
    modele()
    definition()

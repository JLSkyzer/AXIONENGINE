"""Génère le contenu d'essai de l'habitacle (ADR-222) : une cabine où un joueur se tient debout, que seule sa porte ouverte
laisse quitter.

    python tools/assets/essai_habitacle.py

La **cabine** (``test/habitacle/cabine.gltf``) est une pièce de 2 × 4 blocs, haute de 2,3, dont l'origine est au milieu
du sol : un plancher, un toit, deux parois pleines (la gauche, l'avant, l'arrière) et, à droite, deux demi-parois, un
linteau et une **porte** — un second corps, un vantail qui coulisse le long de la paroi sur un joint prismatique, un servo
que commande la variable ``porte`` (0 fermée, 1 ouverte). Un siège, un node vide, est contre la paroi gauche. Chaque pièce
est un node racine ou un enfant de ``cabine``, qui porte son maillage dessiné (``<pièce>_vue``) et son collider
(``<pièce>_collideur``, ``auto_box``) : aucune pièce ne se traverse, vitre ou paroi, et la porte emporte son collider avec
elle.

La definition (schéma 18) déclare le siège, avec ``exit_when`` sur ``porte`` : assis, on ne descend que porte ouverte.

Le script n'utilise que la bibliothèque standard et ne tire aucun hasard : deux exécutions écrivent les mêmes octets.
"""

import base64
import json
import struct
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import joints_essai as base  # noqa: E402  (les boîtes)

RACINE = Path(__file__).resolve().parents[2]
MODELES = RACINE / "content/test/axion/models/test/habitacle"
DEFINITIONS = RACINE / "content/test/axion/definitions/test/habitacle"

DEMI_LARGEUR = 1.0  # l'intérieur, de la paroi gauche à la paroi droite
DEMI_LONGUEUR = 2.0
EPAISSEUR = 0.1  # demi-épaisseur des parois : 0,2
HAUT = 2.3  # le dessous du toit
SOL = 0.1  # le dessus du plancher
PORTE_DEMI_LARGEUR = 0.6  # l'ouverture fait 1,2 de large
PORTE_HAUT = 2.0

# (nom, centre, demi-côtés)
PIECES = [
    ("plancher", (0.0, SOL / 2, 0.0), (DEMI_LARGEUR + EPAISSEUR * 2, SOL / 2, DEMI_LONGUEUR + EPAISSEUR * 2)),
    ("toit", (0.0, HAUT + EPAISSEUR, 0.0), (DEMI_LARGEUR + EPAISSEUR * 2, EPAISSEUR, DEMI_LONGUEUR + EPAISSEUR * 2)),
    ("paroi_g", (-(DEMI_LARGEUR + EPAISSEUR), (SOL + HAUT) / 2, 0.0),
     (EPAISSEUR, (HAUT - SOL) / 2, DEMI_LONGUEUR + EPAISSEUR * 2)),
    ("paroi_av", (0.0, (SOL + HAUT) / 2, -(DEMI_LONGUEUR + EPAISSEUR)),
     (DEMI_LARGEUR, (HAUT - SOL) / 2, EPAISSEUR)),
    ("paroi_ar", (0.0, (SOL + HAUT) / 2, DEMI_LONGUEUR + EPAISSEUR),
     (DEMI_LARGEUR, (HAUT - SOL) / 2, EPAISSEUR)),
]
# La paroi droite, percée de l'ouverture de la porte : deux demi-parois et un linteau.
_Z_DEMI = (DEMI_LONGUEUR + EPAISSEUR * 2 - PORTE_DEMI_LARGEUR) / 2
PIECES += [
    ("paroi_d_av", (DEMI_LARGEUR + EPAISSEUR, (SOL + HAUT) / 2, -(PORTE_DEMI_LARGEUR + _Z_DEMI)),
     (EPAISSEUR, (HAUT - SOL) / 2, _Z_DEMI)),
    ("paroi_d_ar", (DEMI_LARGEUR + EPAISSEUR, (SOL + HAUT) / 2, PORTE_DEMI_LARGEUR + _Z_DEMI),
     (EPAISSEUR, (HAUT - SOL) / 2, _Z_DEMI)),
    ("linteau_d", (DEMI_LARGEUR + EPAISSEUR, (PORTE_HAUT + HAUT) / 2, 0.0),
     (EPAISSEUR, (HAUT - PORTE_HAUT) / 2, PORTE_DEMI_LARGEUR)),
]
# Le vantail : sa tranche dans le plan de la paroi, le sol à son pied, le linteau au-dessus.
PORTE = ("porte", (DEMI_LARGEUR + EPAISSEUR, (SOL + PORTE_HAUT) / 2, 0.0),
         (EPAISSEUR, (PORTE_HAUT - SOL) / 2, PORTE_DEMI_LARGEUR))
SIEGE = (-(DEMI_LARGEUR - 0.45), SOL, 0.0)


def gltf(pieces=(), reperes=(), generateur="AXION tools/assets/essai_habitacle.py"):
    """Le glTF de la cabine, avec des pièces de plus — chacune un collider — et des repères, des nodes vides."""
    pieces = PIECES + list(pieces)
    tailles = []
    for _, _, demi in pieces + [PORTE]:
        if demi not in tailles:
            tailles.append(demi)
    donnees = bytearray()
    accesseurs = []
    vues = []
    maillages = []
    for rang, demi in enumerate(tailles):
        positions, normales, indices = base.boite(demi)
        for valeurs, cible in ((positions, 34962), (normales, 34962)):
            debut = len(donnees)
            for valeur in valeurs:
                donnees += struct.pack("<3f", *[float(c) for c in valeur])
            vues.append({"buffer": 0, "byteOffset": debut, "byteLength": len(donnees) - debut, "target": cible})
        debut = len(donnees)
        for indice in indices:
            donnees += struct.pack("<H", indice)
        vues.append({"buffer": 0, "byteOffset": debut, "byteLength": len(donnees) - debut, "target": 34963})
        while len(donnees) % 4:
            donnees += b"\x00"
        premier = len(accesseurs)
        accesseurs += [
            {"bufferView": 3 * rang, "componentType": 5126, "count": len(positions), "type": "VEC3",
             "min": [-c for c in demi], "max": list(demi)},
            {"bufferView": 3 * rang + 1, "componentType": 5126, "count": len(normales), "type": "VEC3"},
            {"bufferView": 3 * rang + 2, "componentType": 5123, "count": len(indices), "type": "SCALAR"},
        ]
        maillages.append({"name": f"boite_{rang}", "primitives": [
            {"attributes": {"POSITION": premier, "NORMAL": premier + 1}, "indices": premier + 2}]})

    noeuds = []

    def ajoute(noeud):
        noeuds.append(noeud)
        return len(noeuds) - 1

    def piece(nom, centre, demi):
        """Un node de pièce, avec sa vue et son collider ; retourne son rang."""
        maillage = tailles.index(demi)
        vue = ajoute({"name": f"{nom}_vue", "mesh": maillage})
        collideur = ajoute({"name": f"{nom}_collideur", "mesh": maillage,
                            "extras": {"axion": {"role": "collider", "shape": "auto_box"}}})
        return ajoute({"name": nom, "translation": list(centre), "children": [vue, collideur]})

    cabine = ajoute({"name": "cabine", "children": []})
    for nom, centre, demi in pieces:
        noeuds[cabine]["children"].append(piece(nom, centre, demi))
    for nom, place in reperes:
        noeuds[cabine]["children"].append(ajoute({"name": nom, "translation": list(place)}))
    noeuds[cabine]["children"].append(ajoute({"name": "siege", "translation": list(SIEGE)}))
    porte = piece(*PORTE)
    return {
        "asset": {"version": "2.0", "generator": generateur},
        "scene": 0,
        "scenes": [{"nodes": [cabine, porte]}],
        "nodes": noeuds,
        "meshes": maillages,
        "accessors": accesseurs,
        "bufferViews": vues,
        "buffers": [{"byteLength": len(donnees),
                     "uri": "data:application/octet-stream;base64," + base64.b64encode(bytes(donnees)).decode()}],
    }


def definition():
    """La definition : la porte sur un joint prismatique que commande ``porte``, le siège conditionné par elle."""
    ouverture = 2 * PORTE_DEMI_LARGEUR
    return {
        "schema": 18,
        "asset": "axion:models/test/habitacle/cabine.gltf",
        "kind": "static",
        "variables": {"porte": {"type": "float", "min": 0.0, "max": 1.0, "default": 0.0}},
        "bodies": [{"name": "cabine", "root_node": "cabine"}, {"name": "porte", "root_node": "porte"}],
        "joints": [{
            "name": "coulisse", "type": "prismatic", "a": "cabine", "b_node": "porte",
            "axis": [0, 0, 1], "limits": [0.0, ouverture],
            "motor": {"target": 0.0, "stiffness": 20000, "damping": 2000, "max_force": 4000, "max_speed": 3.0,
                      "command": {"target": {"source": "var.porte", "scale": ouverture}}},
        }],
        "seats": [{
            "name": "banc", "node": "siege", "role": "passenger",
            "exit_offsets": [[0.0, 0.0, 1.0], [0.0, 0.0, -1.0]],
            "exit_when": {"variable": "porte", "min": 0.5},
        }],
    }


def ecrire():
    MODELES.mkdir(parents=True, exist_ok=True)
    DEFINITIONS.mkdir(parents=True, exist_ok=True)
    (MODELES / "cabine.gltf").write_text(json.dumps(gltf(), indent=1) + "\n", encoding="utf-8", newline="\n")
    (DEFINITIONS / "cabine.json").write_text(json.dumps(definition(), indent=2, ensure_ascii=False) + "\n",
                                            encoding="utf-8", newline="\n")


if __name__ == "__main__":
    ecrire()

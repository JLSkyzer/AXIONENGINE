"""Pose un repère sur chaque roue du buggy d'exemple livré : ``content/examples/axion/models/example/buggy.glb``.

Les roues sorties de Blender sont des solides de révolution, sans rayon ni valve : à l'image, rien ne dit qu'elles
tournent ni dans quel sens. Chacune gagne une barre claire sur sa face extérieure, du moyeu à la bande de roulement, vers
le haut à la pose du modèle, dans un matériau qui n'émet rien (``repere_roue``). Le repère n'est que du dessin : les roues
simulées viennent de la definition (rayon, largeur, masse), et aucun collider ne change.

La bibliothèque standard seule, aucun hasard. Le script réécrit le GLB en place et laisse intact un modèle qui porte déjà
le repère : l'exécuter deux fois écrit les mêmes octets. À rejouer après un nouvel export du modèle depuis Blender (ou
après en avoir changé les cotes, sur le GLB d'avant le repère), suivi de ``vehicule_engrenage.py``, qui dérive son modèle
de celui-ci. Usage, depuis la racine du dépôt :

    python tools/assets/buggy_repere.py
    python tools/assets/vehicule_engrenage.py
"""

import struct

from joints_essai import boite
from vehicule_engrenage import BUGGY, ecrire_glb, lire_glb

MATERIAU = {"name": "repere_roue", "pbrMetallicRoughness": {
    "baseColorFactor": [0.85, 0.85, 0.8, 1.0], "metallicFactor": 0.0, "roughnessFactor": 0.6}}

# La barre, en blocs : de 5 à 12 cm du plan médian de la roue (elle part du moyeu et dépasse de 8 mm le flanc du pneu,
# demi-largeur 0,112, pour ne pas se confondre avec lui), 6 cm de large, de l'essieu à 28 cm (le rayon de la roue est 30).
DEMI = (0.035, 0.14, 0.03)
DEPORT = 0.085


def ajouter_repere(document, binaire, maillage, cote, materiau):
    """Ajoute la barre au maillage d'une roue, du côté extérieur du véhicule (``cote`` : +1 à droite, -1 à gauche)."""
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


def main():
    document, binaire = lire_glb(BUGGY)
    if any(m["name"] == MATERIAU["name"] for m in document["materials"]):
        print(f"{BUGGY} porte déjà le repère : inchangé")
        return
    materiau = len(document["materials"])
    document["materials"].append(MATERIAU)
    for noeud in document["nodes"]:
        if noeud.get("name", "").startswith("roue_"):
            cote = 1 if noeud["translation"][0] > 0 else -1
            ajouter_repere(document, binaire, noeud["mesh"], cote, materiau)
    document["buffers"][0]["byteLength"] = len(binaire) + (-len(binaire) % 4)
    ecrire_glb(BUGGY, document, binaire)


if __name__ == "__main__":
    main()

"""Génère les plaques denses du banc B-25 (coût GPU de la déformation, R-1297) : une plaque debout de 2 × 2 m, 65 × 65 sommets.

Trois definitions, une seule géométrie :

- ``rigide`` : rien ne se déforme (``deformation.enabled: false``) ;
- ``souple`` : une région de 8 × 8 × 2 nœuds ;
- ``fine`` : la même plaque sous une région de 16 × 16 × 16 nœuds, le plus grand lattice d'une région.

Les mailles de la plaque (3 cm) sont plus fines que celles des lattices : la compilation n'ajoute pas de version découpée, et les trois
dessinent les mêmes sommets. Le modèle est écrit en GLB, sans matériau.

Le script n'utilise que la bibliothèque standard et ne tire aucun hasard : deux exécutions écrivent les mêmes octets. Usage, depuis la
racine du dépôt :

    python tools/assets/plaque_dense.py
"""

import json
import struct
from pathlib import Path

RACINE = Path(__file__).resolve().parents[2]
CONTENU = RACINE / "content/test/axion"
MODELES = CONTENU / "models/test/mesure"
DEFINITIONS = CONTENU / "definitions/test/mesure"

COTE = 2.0
MAILLES = 64
DEMI_EPAISSEUR = 0.01


def grille():
    """{sommets, normales, indices} d'une face carrée de MAILLES × MAILLES, face vers +z."""
    pas = COTE / MAILLES
    positions = [(i * pas - COTE / 2, j * pas, 0.0) for j in range(MAILLES + 1) for i in range(MAILLES + 1)]
    normales = [(0.0, 0.0, 1.0)] * len(positions)
    indices = []
    rang = MAILLES + 1
    for j in range(MAILLES):
        for i in range(MAILLES):
            a = j * rang + i
            indices += [a, a + 1, a + rang + 1, a, a + rang + 1, a + rang]
    return positions, normales, indices


def boite():
    """Une boîte de 8 sommets, pour le collider : la plaque, épaisse de 2 cm."""
    x, z = COTE / 2, DEMI_EPAISSEUR
    positions = [(sx * x, y, sz * z) for y in (0.0, COTE) for sz in (-1, 1) for sx in (-1, 1)]
    faces = [(0, 1, 5, 4), (3, 2, 6, 7), (2, 0, 4, 6), (1, 3, 7, 5), (4, 5, 7, 6), (2, 3, 1, 0)]
    return positions, [s for a, b, c, d in faces for s in (a, b, c, a, c, d)]


def glb(region):
    donnees = bytearray()
    vues, accesseurs = [], []

    def ajouter(octets, cible, genre, composant, nombre, bornes=None):
        while len(donnees) % 4:
            donnees.append(0)
        vues.append({"buffer": 0, "byteOffset": len(donnees), "byteLength": len(octets), "target": cible})
        donnees.extend(octets)
        accesseur = {"bufferView": len(vues) - 1, "componentType": composant, "count": nombre, "type": genre}
        if bornes:
            accesseur["min"], accesseur["max"] = bornes
        accesseurs.append(accesseur)
        return len(accesseurs) - 1

    def vecteurs(liste, bornes=False):
        axes = list(zip(*liste))
        return ajouter(b"".join(struct.pack("<3f", *v) for v in liste), 34962, "VEC3", 5126, len(liste),
                       ([min(a) for a in axes], [max(a) for a in axes]) if bornes else None)

    def indices(liste):
        return ajouter(struct.pack(f"<{len(liste)}H", *liste), 34963, "SCALAR", 5123, len(liste))

    positions, normales, faces = grille()
    plaque = {"attributes": {"POSITION": vecteurs(positions, True), "NORMAL": vecteurs(normales)}, "indices": indices(faces)}
    coins, cotes = boite()
    collideur = {"attributes": {"POSITION": vecteurs(coins, True)}, "indices": indices(cotes)}
    noeuds = [
        {"name": "base", "children": [1, 2]},
        {"name": "plaque", "mesh": 0, "extras": {"axion": {"part": "base", "deform_region": region}}},
        {"name": "plaque_collideur", "mesh": 1, "extras": {"axion": {"role": "collider", "shape": "auto_box"}}},
    ]
    entete = json.dumps({
        "asset": {"version": "2.0", "generator": "AXION tools/assets/plaque_dense.py"},
        "scene": 0, "scenes": [{"nodes": [0]}], "nodes": noeuds,
        "meshes": [{"name": "plaque", "primitives": [plaque]}, {"name": "coque", "primitives": [collideur]}],
        "accessors": accesseurs, "bufferViews": vues, "buffers": [{"byteLength": len(donnees)}],
    }, separators=(",", ":")).encode()
    entete += b" " * (-len(entete) % 4)
    donnees.extend(b"\0" * (-len(donnees) % 4))
    corps = struct.pack("<II", len(entete), 0x4E4F534A) + entete + struct.pack("<II", len(donnees), 0x004E4942) + bytes(donnees)
    return struct.pack("<4sII", b"glTF", 2, 12 + len(corps)) + corps


def definition(modele, **plus):
    return {
        "schema": 22, "asset": f"axion:models/test/mesure/{modele}.glb", "kind": "static",
        "parts": [{"name": "base", "root_node": "base", "material": "axion:sheet_metal", "health": 1.0e6}], **plus,
    }


def main():
    MODELES.mkdir(parents=True, exist_ok=True)
    DEFINITIONS.mkdir(parents=True, exist_ok=True)
    (MODELES / "plaque_souple.glb").write_bytes(glb({"name": "plaque", "resolution": [8, 8, 2]}))
    (MODELES / "plaque_fine.glb").write_bytes(glb({"name": "plaque", "resolution": [16, 16, 16]}))
    for nom, contenu in {
        "plaque_rigide": definition("plaque_souple", deformation={"enabled": False}),
        "plaque_souple": definition("plaque_souple"),
        "plaque_fine": definition("plaque_fine"),
    }.items():
        (DEFINITIONS / f"{nom}.json").write_text(json.dumps(contenu, indent=2) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()

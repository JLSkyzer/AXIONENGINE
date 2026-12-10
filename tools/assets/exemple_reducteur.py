"""Génère l'exemple créateur des couplages (ADR-188, grille D7, axe Créateur) : ``axion:example/gearbox``.

Un réducteur à deux étages, posé debout sur un socle : un pignon moteur de 0,3 bloc de rayon mène une roue
intermédiaire de 0,9, qui porte sur le même arbre un second pignon de 0,3 ; celui-ci mène la roue de sortie de 0,9.
Chaque engrenage est un couplage ``gear`` de rapport 1/3 (le rapport des rayons) : la sortie tourne neuf fois moins
vite que le moteur, dans le même sens. Les dents ne se touchent pas : c'est le couplage qui transmet, les colliders
des roues ne sont que leurs moyeux.

Le modèle est un GLB (glTF binaire) : chaque corps est un node racine à sa pose de repos, avec ses vues et un
collider ``auto_box`` en enfants. Le script n'utilise que la bibliothèque standard et ne tire aucun hasard : deux
exécutions écrivent les mêmes octets. Usage, depuis la racine du dépôt :

    python tools/assets/exemple_reducteur.py
"""

import json
import math
import struct
from pathlib import Path

RACINE = Path(__file__).resolve().parents[2]
MODELE = RACINE / "content/examples/axion/models/example/gearbox.glb"
DEFINITION = RACINE / "content/examples/axion/definitions/example/gearbox.json"

# Couleurs : laiton des roues, acier sombre du socle, rouge des repères qui montrent la rotation.
MATERIAUX = [
    ("laiton", [0.78, 0.6, 0.22, 1.0], 0.8, 0.35),
    ("acier", [0.18, 0.19, 0.21, 1.0], 0.6, 0.5),
    ("repere", [0.75, 0.08, 0.06, 1.0], 0.0, 0.6),
]

# Une dent tous les 30° sur un pignon de 0,3 ; la roue de 0,9 en a trois fois plus, au même pas.
DENTS_PAR_RAYON = 40
PROFONDEUR_DENT = 0.05
EPAISSEUR = 0.08

# Les axes des roues, au-dessus du socle : le pignon moteur à gauche, la sortie à droite. Les entraxes valent la somme
# des rayons : 1,2 bloc.
HAUTEUR = 1.2
X_MOTEUR = -1.2
X_INTER = 0.0
X_SORTIE = 1.2
Z_AVANT = 0.0
Z_ARRIERE = -0.12


def prisme(contour, z0, z1):
    """Les triangles d'un prisme droit de contour ``contour`` (sens trigonométrique), entre ``z0`` et ``z1``."""
    triangles = []
    centre = (0.0, 0.0)
    n = len(contour)
    for i in range(n):
        a, b = contour[i], contour[(i + 1) % n]
        # Faces avant et arrière, en éventail depuis le centre.
        triangles.append(((centre[0], centre[1], z1), (a[0], a[1], z1), (b[0], b[1], z1), (0, 0, 1)))
        triangles.append(((centre[0], centre[1], z0), (b[0], b[1], z0), (a[0], a[1], z0), (0, 0, -1)))
        # Le flanc, normale sortante.
        dx, dy = b[0] - a[0], b[1] - a[1]
        longueur = math.hypot(dx, dy)
        normale = (dy / longueur, -dx / longueur, 0)
        triangles.append(((a[0], a[1], z0), (b[0], b[1], z0), (b[0], b[1], z1), normale))
        triangles.append(((a[0], a[1], z0), (b[0], b[1], z1), (a[0], a[1], z1), normale))
    return triangles


def roue(rayon, z0, z1):
    """Une roue dentée : un contour en créneaux, ``DENTS_PAR_RAYON × rayon`` dents."""
    dents = max(6, round(DENTS_PAR_RAYON * rayon))
    contour = []
    for i in range(4 * dents):
        angle = 2 * math.pi * i / (4 * dents)
        r = rayon if (i % 4) in (1, 2) else rayon - PROFONDEUR_DENT
        contour.append((r * math.cos(angle), r * math.sin(angle)))
    return prisme(contour, z0, z1)


def boite(cx, cy, cz, dx, dy, dz):
    """Une boîte de centre ``(cx, cy, cz)`` et de demi-côtés ``(dx, dy, dz)``."""
    contour = [(cx - dx, cy - dy), (cx + dx, cy - dy), (cx + dx, cy + dy), (cx - dx, cy + dy)]
    triangles = []
    for (x0, y0), (x1, y1) in zip(contour, contour[1:] + contour[:1]):
        longueur = math.hypot(x1 - x0, y1 - y0)
        normale = ((y1 - y0) / longueur, -(x1 - x0) / longueur, 0)
        triangles.append(((x0, y0, cz - dz), (x1, y1, cz - dz), (x1, y1, cz + dz), normale))
        triangles.append(((x0, y0, cz - dz), (x1, y1, cz + dz), (x0, y0, cz + dz), normale))
    a, b, c, d = contour
    for z, normale, ordre in ((cz + dz, (0, 0, 1), (a, b, c, d)), (cz - dz, (0, 0, -1), (a, d, c, b))):
        p = [(x, y, z) for x, y in ordre]
        triangles.append((p[0], p[1], p[2], normale))
        triangles.append((p[0], p[2], p[3], normale))
    return triangles


def repere(rayon, z):
    """Une barre rouge du moyeu à la denture, devant la roue : elle montre que la roue tourne."""
    return boite(rayon / 2, 0.0, z, rayon / 2 - 0.02, 0.035, 0.012)


class Glb:
    """Un GLB en construction : maillages, nodes et un seul tampon binaire."""

    def __init__(self):
        self.donnees = bytearray()
        self.vues = []
        self.accesseurs = []
        self.maillages = []
        self.noeuds = []

    def maillage(self, nom, triangles, materiau):
        positions = []
        normales = []
        for a, b, c, normale in triangles:
            for sommet in (a, b, c):
                positions.append(tuple(float(v) for v in sommet))
                normales.append(tuple(float(v) for v in normale))
        premier = len(self.accesseurs)
        for valeurs, mini in ((positions, True), (normales, False)):
            debut = len(self.donnees)
            for valeur in valeurs:
                self.donnees += struct.pack("<3f", *valeur)
            self.vues.append({"buffer": 0, "byteOffset": debut, "byteLength": len(self.donnees) - debut,
                              "target": 34962})
            accesseur = {"bufferView": len(self.vues) - 1, "componentType": 5126, "count": len(valeurs),
                         "type": "VEC3"}
            if mini:
                accesseur["min"] = [min(v[k] for v in valeurs) for k in range(3)]
                accesseur["max"] = [max(v[k] for v in valeurs) for k in range(3)]
            self.accesseurs.append(accesseur)
        self.maillages.append({"name": nom, "primitives": [
            {"attributes": {"POSITION": premier, "NORMAL": premier + 1}, "material": materiau}]})
        return len(self.maillages) - 1

    def corps(self, nom, translation, vues, collider):
        """Un corps : un node racine ``nom`` à ``translation``, ses vues et son collider en enfants."""
        racine = len(self.noeuds)
        self.noeuds.append(None)
        enfants = []
        for suffixe, triangles, materiau in vues:
            enfants.append(len(self.noeuds))
            self.noeuds.append({"name": f"{nom}_{suffixe}", "mesh": self.maillage(f"{nom}_{suffixe}", triangles,
                                                                                     materiau)})
        enfants.append(len(self.noeuds))
        self.noeuds.append({"name": f"{nom}_collider", "mesh": self.maillage(f"{nom}_collider", collider, 0),
                            "extras": {"axion": {"role": "collider", "shape": "auto_box"}}})
        self.noeuds[racine] = {"name": nom, "translation": list(translation), "children": enfants}
        return racine

    def octets(self, racines):
        document = {
            "asset": {"version": "2.0", "generator": "AXION tools/assets/exemple_reducteur.py"},
            "scene": 0,
            "scenes": [{"nodes": racines}],
            "nodes": self.noeuds,
            "meshes": self.maillages,
            "materials": [{"name": nom, "pbrMetallicRoughness": {
                "baseColorFactor": couleur, "metallicFactor": metal, "roughnessFactor": rugosite}}
                for nom, couleur, metal, rugosite in MATERIAUX],
            "accessors": self.accesseurs,
            "bufferViews": self.vues,
            "buffers": [{"byteLength": len(self.donnees)}],
        }
        texte = json.dumps(document, separators=(",", ":")).encode("utf-8")
        texte += b" " * (-len(texte) % 4)
        binaire = bytes(self.donnees) + b"\x00" * (-len(self.donnees) % 4)
        total = 12 + 8 + len(texte) + 8 + len(binaire)
        return (struct.pack("<4sII", b"glTF", 2, total)
                + struct.pack("<I4s", len(texte), b"JSON") + texte
                + struct.pack("<I4s", len(binaire), b"BIN\x00") + binaire)


def modele():
    glb = Glb()
    moyeu = boite(0.0, 0.0, 0.0, 0.1, 0.1, 0.1)
    racines = [
        glb.corps("socle", (0.0, 0.0, 0.0), [
            ("vue", boite(0.0, 0.1, -0.15, 2.4, 0.1, 0.35) + boite(0.0, 1.2, Z_ARRIERE - 0.12, 2.25, 1.0, 0.04), 1)],
            boite(0.0, 0.1, -0.15, 2.4, 0.1, 0.35)),
        glb.corps("pignon_moteur", (X_MOTEUR, HAUTEUR, 0.0), [
            ("vue", roue(0.3, Z_AVANT - EPAISSEUR / 2, Z_AVANT + EPAISSEUR / 2), 0),
            ("repere", repere(0.3, Z_AVANT + EPAISSEUR / 2 + 0.012), 2)], moyeu),
        glb.corps("roue_intermediaire", (X_INTER, HAUTEUR, 0.0), [
            ("vue", roue(0.9, Z_AVANT - EPAISSEUR / 2, Z_AVANT + EPAISSEUR / 2), 0),
            ("pignon", roue(0.3, Z_ARRIERE - EPAISSEUR / 2, Z_ARRIERE + EPAISSEUR / 2), 0),
            ("repere", repere(0.9, Z_AVANT + EPAISSEUR / 2 + 0.012), 2)], moyeu),
        glb.corps("roue_sortie", (X_SORTIE, HAUTEUR, Z_ARRIERE), [
            ("vue", roue(0.9, -EPAISSEUR / 2, EPAISSEUR / 2), 0),
            ("repere", repere(0.9, EPAISSEUR / 2 + 0.012), 2)], moyeu),
    ]
    return glb.octets(racines)


def definition():
    arbre = {"type": "revolute", "a": "socle", "anchor": [0.0, 0.0, 0.0], "axis": [0, 0, 1]}
    return {
        "schema": 9,
        "asset": "axion:models/example/gearbox.glb",
        "kind": "static",
        "bodies": [{"name": "socle", "root_node": "socle"}],
        "joints": [
            {"name": "arbre_moteur", **arbre, "b_node": "pignon_moteur",
             "motor": {"speed": 2.0, "damping": 200, "max_force": 400}},
            {"name": "arbre_intermediaire", **arbre, "b_node": "roue_intermediaire"},
            {"name": "arbre_sortie", **arbre, "b_node": "roue_sortie"},
        ],
        "couplings": [
            {"name": "premier_etage", "type": "gear", "joints": ["arbre_moteur", "arbre_intermediaire"],
             "ratio": 1 / 3},
            {"name": "second_etage", "type": "gear", "joints": ["arbre_intermediaire", "arbre_sortie"],
             "ratio": 1 / 3},
        ],
    }


def main():
    MODELE.parent.mkdir(parents=True, exist_ok=True)
    MODELE.write_bytes(modele())
    DEFINITION.write_text(json.dumps(definition(), indent=2, ensure_ascii=False) + "\n", encoding="utf-8",
                          newline="\n")


if __name__ == "__main__":
    main()

"""Génère l'exemple créateur des entrées de pilotage (ADR-208, clôture) : ``axion:example/control_post``.

Un poste de manœuvre : un siège, à sa droite un levier à cinq crans, à gauche une charge qui monte sur un mât avec le
levier, et devant une tourelle qui suit le regard de l'opérateur. Le levier est un axe ``progressive`` qui mène la
variable ``levage`` : une commande tenue l'arrête sur le cran atteint, relâchée puis reprise elle le passe, et il reste où
on l'a lâché. La tourelle et son canon suivent ``seat.operateur.look_yaw`` et ``look_pitch`` ; la lampe du canon
s'allume avec le levier.

Le modèle est un GLB : un seul corps, le node racine ``poste``, ses vues, trois colliders ``auto_box``, les nodes que les
pistes animent et un node vide pour le siège. L'avant est −Z (§6.5). Le script n'utilise que la bibliothèque standard et
ne tire aucun hasard : deux exécutions écrivent les mêmes octets. Usage, depuis la racine du dépôt :

    python tools/assets/exemple_poste.py
"""

import json
import math
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import exemple_luge as luge  # noqa: E402  (les nodes vides et les matériaux, partagés)
import exemple_reducteur as base  # noqa: E402  (les boîtes)

RACINE = Path(__file__).resolve().parents[2]
MODELE = RACINE / "content/examples/axion/models/example/control_post.glb"
DEFINITION = RACINE / "content/examples/axion/definitions/example/control_post.json"

# Couleurs : socle et mât d'acier sombre, siège bleu, repères des crans jaunes, pommeau rouge, charge orange,
# tourelle verte, lampe qui s'allume.
MATERIAUX = [
    ("socle", [0.16, 0.17, 0.19, 1.0], 0.6, 0.55, None),
    ("acier", [0.55, 0.57, 0.6, 1.0], 0.9, 0.3, None),
    ("siege", [0.08, 0.18, 0.45, 1.0], 0.0, 0.8, None),
    ("cran", [0.95, 0.75, 0.05, 1.0], 0.0, 0.5, None),
    ("pommeau", [0.8, 0.06, 0.05, 1.0], 0.1, 0.4, None),
    ("charge", [0.95, 0.42, 0.04, 1.0], 0.2, 0.6, None),
    ("tourelle", [0.16, 0.45, 0.2, 1.0], 0.3, 0.5, None),
    ("lampe", [1.0, 0.95, 0.7, 1.0], 0.0, 1.0, [1.0, 0.9, 0.5]),
]
SOCLE, ACIER, BLEU, CRAN, POMMEAU, CHARGE, VERT, LAMPE = range(len(MATERIAUX))

SIEGE = (0.0, 0.46, 0.6)
# Le levier pivote sur sa console, à droite devant le siège ; à zéro il penche vers l'opérateur, au plein vers l'avant.
PIVOT = (0.45, 0.72, -0.05)
ANGLE = 0.7
# Le mât, devant à gauche, dans le champ de l'opérateur ; la charge y monte de COURSE quand le levier va au plein.
MAT = (-0.75, -0.7)
BAS = 0.35
COURSE = 1.1
CRANS = [0.0, 0.25, 0.5, 0.75, 1.0]
TOURELLE = (0.0, 1.45, -1.0)


class Poste(luge.Luge):
    materiaux = MATERIAUX
    generateur = "AXION tools/assets/exemple_poste.py"


def modele():
    glb = Poste()
    boite = base.boite

    def vue(nom, triangles, materiau, translation=None, enfants=None):
        return glb.node(nom, translation=translation, mesh=glb.maillage(nom, triangles, materiau), enfants=enfants)

    def collider(nom, triangles):
        return glb.node(nom, mesh=glb.maillage(nom, triangles, SOCLE),
                        extras={"axion": {"role": "collider", "shape": "auto_box"}})

    socle = boite(0.0, 0.06, 0.0, 1.2, 0.06, 1.2)
    console = boite(PIVOT[0], 0.42, PIVOT[2], 0.12, 0.3, 0.3)
    pilier = boite(TOURELLE[0], 0.7, TOURELLE[2], 0.1, 0.58, 0.1)
    mat = boite(MAT[0], 0.95, MAT[1], 0.04, 0.83, 0.04)
    siege = (boite(0.0, 0.42, 0.65, 0.25, 0.04, 0.25) + boite(0.0, 0.75, 0.92, 0.25, 0.3, 0.03)
             + boite(0.0, 0.25, 0.65, 0.05, 0.13, 0.05))
    # Un repère par cran : à côté du levier, à sa hauteur et son avancée, sur une tige fine, et sur le mât, à celle de la
    # charge. Les tiges laissent voir le levier de tous les côtés.
    crans_levier = []
    crans_mat = []
    tiges = []
    for position in CRANS:
        angle = ANGLE * (1.0 - 2.0 * position)
        haut = PIVOT[1] + 0.5 * math.cos(angle)
        avance = PIVOT[2] + 0.5 * math.sin(angle)
        crans_levier += boite(PIVOT[0] + 0.1, haut, avance, 0.02, 0.022, 0.022)
        tiges += boite(PIVOT[0] + 0.1, (PIVOT[1] + haut) / 2, avance, 0.006, (haut - PIVOT[1]) / 2, 0.006)
        crans_mat += boite(MAT[0] + 0.09, BAS + COURSE * position, MAT[1], 0.06, 0.012, 0.012)

    enfants = [
        vue("poste_socle", socle, SOCLE),
        vue("poste_bati", console + pilier + mat, ACIER),
        vue("poste_tiges", tiges, SOCLE),
        vue("poste_siege", siege, BLEU),
        vue("poste_crans", crans_levier + crans_mat, CRAN),
        collider("poste_collider_socle", socle),
        collider("poste_collider_console", console),
        collider("poste_collider_pilier", pilier),
        glb.node("siege", translation=SIEGE),
    ]
    tige = vue("levier_tige", boite(0.0, 0.2, 0.0, 0.02, 0.2, 0.02), ACIER)
    pommeau = vue("levier_pommeau", boite(0.0, 0.44, 0.0, 0.055, 0.055, 0.055), POMMEAU)
    enfants.append(glb.node("levier", translation=PIVOT, enfants=[tige, pommeau]))
    enfants.append(vue("charge", boite(0.0, 0.0, 0.0, 0.18, 0.13, 0.18), CHARGE,
                       translation=(MAT[0], BAS, MAT[1])))
    lampe = vue("lampe", boite(0.0, 0.0, -0.72, 0.1, 0.1, 0.03), LAMPE)
    canon = vue("canon", boite(0.0, 0.0, -0.35, 0.06, 0.06, 0.35), ACIER, translation=(0.0, 0.0, -0.2),
                enfants=[lampe])
    tete = vue("tourelle_tete", boite(0.0, 0.0, 0.0, 0.24, 0.16, 0.2) + boite(0.0, 0.2, 0.08, 0.06, 0.04, 0.06), VERT)
    enfants.append(glb.node("tourelle", translation=TOURELLE, enfants=[tete, canon]))
    racine = glb.node("poste", translation=(0.0, 0.0, 0.0), enfants=enfants)
    return glb.octets([glb.ordonner(racine)])


def definition():
    return {
        "schema": 14,
        "asset": "axion:models/example/control_post.glb",
        "kind": "rigid_object",
        "physics": {"mass": 400.0, "center_of_mass": [0.0, 0.15, 0.0], "collision_group": "assembly",
                    "collides_with": ["world", "assembly", "entity_proxy", "debris"]},
        "bodies": [{"name": "poste", "root_node": "poste"}],
        "variables": {"levage": {"type": "float", "min": 0, "max": 1, "persist": True, "write": "seat"}},
        "seats": [{"name": "operateur", "node": "siege",
                   "exit_offsets": [[-1.9, 0.0, 0.6], [1.9, 0.0, 0.6]],
                   "look": True,
                   "axes": [{"name": "levier", "variable": "levage", "mode": "progressive", "rate": 0.5,
                             "detents": CRANS, "up": 1, "down": 2,
                             "label": "axion.example.control_post.levier"}]}],
        "interaction": [{"node": "poste", "action": "sit", "seat": "operateur"}],
        "procedural": [
            {"node": "levier", "channel": "rotation", "axis": "x", "source": "var.levage",
             "map": [[0.0, ANGLE], [1.0, -ANGLE]]},
            {"node": "charge", "channel": "translation", "axis": "y", "source": "var.levage", "scale": COURSE},
            {"node": "lampe", "channel": "emissive", "source": "var.levage"},
            {"node": "tourelle", "channel": "rotation", "axis": "y", "source": "seat.operateur.look_yaw",
             "scale": -1.0},
            {"node": "canon", "channel": "rotation", "axis": "x", "source": "seat.operateur.look_pitch",
             "clamp": [-0.45, 0.8]},
        ],
        "dashboard": {"default": False, "seats": ["operateur"], "gauges": [
            {"name": "levage", "kind": "bar", "source": "var.levage", "min": 0, "max": 1,
             "label": "axion.example.control_post.levier", "anchor": "bottom_left"},
        ]},
    }


def main():
    MODELE.parent.mkdir(parents=True, exist_ok=True)
    MODELE.write_bytes(modele())
    DEFINITION.write_text(json.dumps(definition(), indent=2, ensure_ascii=False) + "\n", encoding="utf-8",
                          newline="\n")


if __name__ == "__main__":
    main()

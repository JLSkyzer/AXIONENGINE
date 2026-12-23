"""Génère l'exemple créateur de l'hélice et du masque d'eau (ADR-213, tranche 3) : ``axion:example/canoe``.

Un canot à moteur hors-bord : une coque ouverte (fond, bordés, étrave, tableau arrière) portée par quatre flotteurs
déclarés, un siège de pilote, et une hélice à l'arrière, sous la coque, qui ne pousse que dans l'eau (``medium: water``)
et perd sa poussée à l'avance. Le moteur est **orientable** (ADR-213 D5) : le bloc ``gimbal`` de son propulseur tourne sa
poussée autour de la verticale, de ±0,45 rad à pleine direction, sans second corps, et la piste procédurale tourne sa
vue du même angle. Hors de l'eau, il ne pousse plus. L'intérieur de la coque est un node de masque d'eau (``render.water_mask_nodes``) : la surface
de l'eau ne le traverse pas.

Le modèle est un GLB : un seul corps, le node racine ``canot``, ses vues, son collider ``auto_box``, le masque
``masque_eau`` et des nodes vides pour le siège, les propulseurs et les flotteurs. Le script n'utilise que la
bibliothèque standard et ne tire aucun hasard : deux exécutions écrivent les mêmes octets. Usage, depuis la racine du
dépôt :

    python tools/assets/exemple_canot.py
"""

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import exemple_luge as luge  # noqa: E402  (le GLB à nodes vides et matériaux)
import exemple_reducteur as base  # noqa: E402  (les boîtes)

RACINE = Path(__file__).resolve().parents[2]
MODELE = RACINE / "content/examples/axion/models/example/canoe.glb"
DEFINITION = RACINE / "content/examples/axion/definitions/example/canoe.json"

# Couleurs : coque blanche, liston bleu, moteur sombre, siège brun.
MATERIAUX = [
    ("coque", [0.92, 0.92, 0.9, 1.0], 0.0, 0.5, None),
    ("liston", [0.1, 0.25, 0.6, 1.0], 0.0, 0.5, None),
    ("moteur", [0.12, 0.12, 0.13, 1.0], 0.5, 0.5, None),
    ("siege", [0.45, 0.3, 0.18, 1.0], 0.0, 0.8, None),
]

# La coque : 1,0 m de large, 3,2 m de long, 0,5 m de haut ; l'avant est −Z.
LARGEUR = 1.0
LONGUEUR = 3.2
HAUTEUR = 0.5
BORD = 0.05

# Quatre flotteurs, un par quart de la coque : 0,5 × 0,45 × 1,5 m.
FLOTTEUR = (0.5, 0.45, 1.5)
FLOTTEURS = [("flotteur_" + nom, (x, FLOTTEUR[1] / 2, z))
             for nom, x, z in (("avant_babord", -0.25, -0.75), ("avant_tribord", 0.25, -0.75),
                               ("arriere_babord", -0.25, 0.75), ("arriere_tribord", 0.25, 0.75))]

HELICE = (0.0, -0.12, 1.75)
# L'angle où le moteur braque sa poussée à pleine direction, en radians.
BRAQUAGE = 0.45
SIEGE = (0.0, 0.25, 0.9)


class Canot(luge.Luge):
    """Le GLB du canot."""

    materiaux = MATERIAUX
    generateur = "AXION tools/assets/exemple_canot.py"


def modele():
    glb = Canot()
    boite = base.boite
    demi_l, demi_z, e = LARGEUR / 2, LONGUEUR / 2, BORD / 2
    coque = (boite(0.0, e, 0.0, demi_l, e, demi_z)
             + boite(-demi_l + e, HAUTEUR / 2, 0.0, e, HAUTEUR / 2, demi_z)
             + boite(demi_l - e, HAUTEUR / 2, 0.0, e, HAUTEUR / 2, demi_z)
             + boite(0.0, HAUTEUR / 2, -demi_z + e, demi_l, HAUTEUR / 2, e)
             + boite(0.0, HAUTEUR / 2, demi_z - e, demi_l, HAUTEUR / 2, e))
    liston = (boite(-demi_l, HAUTEUR - 0.03, 0.0, 0.03, 0.03, demi_z)
              + boite(demi_l, HAUTEUR - 0.03, 0.0, 0.03, 0.03, demi_z))
    # Le moteur : la tête fixe sur le tableau ; le pied (jambe et hélice) tourne avec la poussée, autour du node ``helice``.
    moteur = boite(0.0, 0.35, demi_z + 0.12, 0.12, 0.15, 0.12)
    pied = (boite(0.0, 0.2, demi_z + 0.2 - HELICE[2], 0.04, 0.2, 0.04)
            + boite(0.0, 0.0, demi_z + 0.26 - HELICE[2], 0.12, 0.02, 0.02))
    siege = boite(SIEGE[0], 0.2, SIEGE[2], 0.4, 0.04, 0.15)
    # L'intérieur, du fond au liston : la profondeur seule, l'eau ne le traverse pas.
    masque = boite(0.0, HAUTEUR / 2 + e, 0.0, demi_l - BORD, HAUTEUR / 2 - e, demi_z - BORD)
    collider = boite(0.0, HAUTEUR / 2, 0.0, demi_l, HAUTEUR / 2, demi_z)

    enfants = [
        glb.node("canot_coque", mesh=glb.maillage("canot_coque", coque, 0)),
        glb.node("canot_liston", mesh=glb.maillage("canot_liston", liston, 1)),
        glb.node("canot_moteur", mesh=glb.maillage("canot_moteur", moteur, 2)),
        glb.node("canot_siege", mesh=glb.maillage("canot_siege", siege, 3)),
        glb.node("masque_eau", mesh=glb.maillage("masque_eau", masque, 0)),
        glb.node("canot_collider", mesh=glb.maillage("canot_collider", collider, 0),
                 extras={"axion": {"role": "collider", "shape": "auto_box"}}),
        glb.node("siege", translation=SIEGE),
        glb.node("helice", translation=HELICE,
                 enfants=[glb.node("helice_vue", mesh=glb.maillage("helice_vue", pied, 2))]),
    ]
    enfants += [glb.node(nom, translation=place) for nom, place in FLOTTEURS]
    racine = glb.node("canot", translation=(0.0, 0.0, 0.0), enfants=enfants)
    return glb.octets([glb.ordonner(racine)])


def definition():
    return {
        "schema": 18,
        "asset": "axion:models/example/canoe.glb",
        "kind": "vehicle",
        "physics": {"mass": 220.0, "center_of_mass": [0.0, 0.15, 0.2], "angular_damping": 0.5, "ccd": True,
                    "collision_group": "assembly",
                    "collides_with": ["world", "assembly", "entity_proxy", "debris"]},
        "bodies": [{"name": "canot", "root_node": "canot"}],
        "parts": [{"name": "coque", "root_node": "canot", "material": "axion:wood", "health": 400.0,
                   "structural_capacity": 30000.0, "mass": 220.0, "flags": ["structural"]}],
        "water": {
            "floats": [{"node": nom, "size": list(FLOTTEUR)} for nom, _ in FLOTTEURS],
            "drag": {"side": 2.0, "vertical": 3.0, "forward": 0.15},
            "damping": 0.6,
        },
        "propulsion": {"thrusters": [
            {"name": "helice", "node": "helice", "drive": "direct", "axis": [0, 0, -1], "max_thrust": 900.0,
             "reverse": 0.5, "response": 0.5, "medium": "water", "diameter": 0.25, "advance_speed": 7.0,
             "reaction_torque": 15.0,
             "gimbal": {"input": "steer", "axis": [0, 1, 0], "gain": 1.0, "max_angle": BRAQUAGE}},
        ]},
        "seats": [{"name": "pilote", "node": "siege", "role": "driver",
                   "exit_offsets": [[1.2, 0.3, 0.0], [-1.2, 0.3, 0.0]],
                   "controls": ["throttle", "brake", "steer"]}],
        "interaction": [{"node": "canot", "action": "sit", "seat": "pilote"}],
        # Le pied du moteur tourne du même angle que la poussée : la direction, fois le braquage (rotation autour de +Y).
        "procedural": [{"node": "helice_vue", "channel": "rotation", "axis": "y", "source": "vehicle.steer",
                        "scale": BRAQUAGE}],
        "render": {"water_mask_nodes": ["masque_eau"]},
        "cameras": [{"name": "pilote", "kind": "cockpit"},
                    {"name": "dehors", "kind": "follow", "distance": 6.0, "height": 2.0}],
    }


def main():
    MODELE.parent.mkdir(parents=True, exist_ok=True)
    MODELE.write_bytes(modele())
    DEFINITION.write_text(json.dumps(definition(), indent=2, ensure_ascii=False) + "\n", encoding="utf-8",
                          newline="\n")


if __name__ == "__main__":
    main()

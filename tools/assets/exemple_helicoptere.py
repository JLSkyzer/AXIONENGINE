"""Génère l'exemple créateur de l'hélicoptère (ADR-214 D5) : ``axion:example/helicopter``.

Un petit hélicoptère à un rotor principal et un rotor de queue : une cabine, une poutre de queue, deux patins, un rotor au
sommet qui pousse vers le haut (+Y), un rotor de queue à l'extrémité de la poutre. Aucun système « hélicoptère »
(R-1000) : deux propulseurs, et ce que le schéma 18 leur donne.

- **Le rotor principal** est un propulseur direct dont le niveau est le **collectif** (la touche d'accélération du
  pilote), de réponse 0,8 s : la poussée suit la masse volumique de l'air au disque (``medium: air``), l'**effet de
  sol** la renforce près d'un solide, et le **cyclique** incline la poussée jusqu'à 10° selon le tangage et le roulis du
  pilote. Son ``reaction_torque`` tourne la cabine autour de l'axe du rotor.
- **Le rotor de queue** est un propulseur transversal commandé par le lacet (``command: vehicle.yaw``). Sans lui,
  l'hélicoptère tourne sur lui-même du couple du rotor principal ; avec lui, le pilote tient son cap.
- Le rotor principal est **au-dessus du centre de masse** : incliner sa poussée fait un moment, c'est ainsi que le
  cyclique penche la cabine. L'inertie de la cabine vient des volumes de ses colliders, à la masse déclarée.

Le modèle est un GLB : un seul corps, le node racine ``cabine``, ses vues, ses colliders ``auto_box``, et des nodes vides pour
le siège et les deux rotors. Le script n'utilise que la bibliothèque standard : deux exécutions écrivent les mêmes
octets. Usage, depuis la racine du dépôt :

    python tools/assets/exemple_helicoptere.py
"""

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import exemple_reducteur as base  # noqa: E402  (le GLB et les boîtes, partagés)
import exemple_luge as luge  # noqa: E402  (les nodes vides, l'ordre des nodes, les matériaux)

RACINE = Path(__file__).resolve().parents[2]
MODELE = RACINE / "content/examples/axion/models/example/helicopter.glb"
DEFINITION = RACINE / "content/examples/axion/definitions/example/helicopter.json"

MATERIAUX = [
    ("coque", [0.85, 0.85, 0.88, 1.0], 0.0, 0.5, None),
    ("rouge", [0.7, 0.1, 0.08, 1.0], 0.0, 0.6, None),
    ("metal", [0.3, 0.31, 0.33, 1.0], 0.8, 0.4, None),
    ("verre", [0.3, 0.45, 0.55, 1.0], 0.0, 0.2, None),
]

ROTOR = (0.0, 2.2, 0.0)
ROTOR_QUEUE = (0.0, 1.35, 4.7)
SIEGE = (0.0, 0.85, -0.35)

# Les colliders, en (centre, demi-côtés) : la cabine, la poutre, les deux patins.
COLLIDERS = [
    ("cabine_collider", (0.0, 1.0, 0.0), (0.7, 0.75, 1.4)),
    ("poutre_collider", (0.0, 1.35, 3.0), (0.12, 0.12, 1.7)),
    ("patin_g_collider", (-0.85, 0.08, 0.0), (0.05, 0.05, 1.3)),
    ("patin_d_collider", (0.85, 0.08, 0.0), (0.05, 0.05, 1.3)),
]


def boites_collision():
    """{@return chaque collider en (cx, cy, cz, demi-x, demi-y, demi-z)}"""
    return [(*centre, *demi) for _, centre, demi in COLLIDERS]


def modele():
    glb = luge.Luge()
    glb.materiaux = MATERIAUX
    glb.generateur = "AXION tools/assets/exemple_helicoptere.py"
    boite = base.boite
    cabine = boite(0.0, 1.0, 0.0, 0.7, 0.75, 1.4)
    poutre = boite(0.0, 1.35, 3.0, 0.1, 0.1, 1.7) + boite(0.0, 1.7, 4.55, 0.03, 0.35, 0.18)
    patins = (boite(-0.85, 0.08, 0.0, 0.05, 0.05, 1.3) + boite(0.85, 0.08, 0.0, 0.05, 0.05, 1.3)
              + boite(-0.85, 0.5, -0.7, 0.03, 0.4, 0.03) + boite(0.85, 0.5, -0.7, 0.03, 0.4, 0.03)
              + boite(-0.85, 0.5, 0.7, 0.03, 0.4, 0.03) + boite(0.85, 0.5, 0.7, 0.03, 0.4, 0.03))
    verriere = boite(0.0, 1.2, -1.42, 0.62, 0.4, 0.02)
    mat = boite(0.0, 1.85, 0.0, 0.08, 0.2, 0.08)
    # Les maillages des rotors sont dans le repère de leur node : deux pales de 3 blocs de rayon, et le moyeu.
    pales = boite(0.0, 0.0, 0.0, 3.0, 0.02, 0.12) + boite(0.0, 0.0, 0.0, 0.1, 0.06, 0.1)
    pales_queue = boite(0.0, 0.0, 0.0, 0.03, 0.55, 0.05)

    enfants = [
        glb.node("cabine_vue", mesh=glb.maillage("cabine_vue", cabine, 0)),
        glb.node("poutre_vue", mesh=glb.maillage("poutre_vue", poutre, 1)),
        glb.node("patins_vue", mesh=glb.maillage("patins_vue", patins, 2)),
        glb.node("verriere_vue", mesh=glb.maillage("verriere_vue", verriere, 3)),
        glb.node("mat_vue", mesh=glb.maillage("mat_vue", mat, 2)),
        glb.node("siege", translation=SIEGE),
    ]
    for nom, centre, demi in COLLIDERS:
        enfants.append(glb.node(nom, mesh=glb.maillage(nom, boite(*centre, *demi), 0),
                                extras={"axion": {"role": "collider", "shape": "auto_box"}}))
    vue = glb.node("rotor_vue", mesh=glb.maillage("rotor_vue", pales, 2))
    enfants.append(glb.node("rotor", translation=ROTOR, enfants=[vue]))
    vue_queue = glb.node("rotor_queue_vue", mesh=glb.maillage("rotor_queue_vue", pales_queue, 2))
    enfants.append(glb.node("rotor_queue", translation=ROTOR_QUEUE, enfants=[vue_queue]))
    racine = glb.node("cabine", translation=(0.0, 0.0, 0.0), enfants=enfants)
    return glb.octets([glb.ordonner(racine)])


def definition():
    return {
        "schema": 18,
        "asset": "axion:models/example/helicopter.glb",
        "kind": "vehicle",
        "physics": {"mass": 600.0, "center_of_mass": [0.0, 0.9, 0.0], "linear_damping": 0.0,
                    "angular_damping": 1.5, "ccd": True, "collision_group": "assembly",
                    "collides_with": ["world", "assembly", "entity_proxy", "debris"]},
        "bodies": [{"name": "helico", "root_node": "cabine"}],
        "parts": [{"name": "cellule", "root_node": "cabine", "material": "axion:ski", "health": 500.0,
                   "structural_capacity": 30000.0, "mass": 600.0, "flags": ["structural"]}],
        "aero": {"drag_coefficient": 0.9, "frontal_area": 1.8},
        "propulsion": {"thrusters": [
            {"name": "rotor", "node": "rotor", "drive": "direct", "axis": [0, 1, 0], "max_thrust": 9000.0,
             "reverse": 0.0, "response": 0.8, "medium": "air", "diameter": 6.0, "reaction_torque": -250.0,
             "rotor": {"max_tilt": 10.0,
                       "cyclic": {"pitch": {"gain": 1.0}, "roll": {"gain": 1.0}},
                       "ground_effect": [[1.0, 1.25], [3.0, 1.1], [6.0, 1.0]]}},
            {"name": "queue", "node": "rotor_queue", "drive": "direct", "axis": [-1, 0, 0], "max_thrust": 700.0,
             "reverse": 1.0, "response": 0.25, "command": "vehicle.yaw", "medium": "air", "diameter": 1.1},
        ]},
        "seats": [{"name": "pilote", "node": "siege", "role": "driver",
                   "exit_offsets": [[1.4, 0.0, 0.0], [-1.4, 0.0, 0.0]],
                   "controls": ["throttle", "brake", "pitch", "roll", "yaw"]}],
        "interaction": [{"node": "cabine", "action": "sit", "seat": "pilote"}],
        "procedural": [
            {"node": "rotor_vue", "channel": "rotation", "axis": "y", "source": "time.seconds", "period": 0.12,
             "map": [[0, 0], [0.12, 6.283185]], "gate": "seat.pilote.occupied"},
            {"node": "rotor_queue_vue", "channel": "rotation", "axis": "x", "source": "time.seconds",
             "period": 0.06, "map": [[0, 0], [0.06, 6.283185]], "gate": "seat.pilote.occupied"},
        ],
        "cameras": [{"name": "pilote", "kind": "cockpit"},
                    {"name": "dehors", "kind": "follow", "distance": 11.0, "height": 3.0},
                    # Les vues solidaires (ADR-209) : l'horizon tourne avec l'engin, jusqu'au tonneau et à la boucle.
                    {"name": "pilote_solidaire", "kind": "cockpit", "attitude": "attached"},
                    {"name": "dehors_solidaire", "kind": "follow", "attitude": "attached", "distance": 11.0,
                     "height": 3.0}],
        "dashboard": {"default": True, "gauges": [
            {"name": "vitesse", "kind": "bar", "source": "body.airspeed", "min": 0, "max": 50,
             "label": "axion.example.helicopter.vitesse", "anchor": "bottom_left"},
            {"name": "collectif", "kind": "bar", "source": "thruster.rotor.ratio", "min": 0, "max": 1,
             "label": "axion.example.helicopter.collectif", "anchor": "bottom"},
        ]},
    }


def main():
    MODELE.parent.mkdir(parents=True, exist_ok=True)
    MODELE.write_bytes(modele())
    DEFINITION.write_text(json.dumps(definition(), indent=2, ensure_ascii=False) + "\n", encoding="utf-8",
                          newline="\n")


if __name__ == "__main__":
    main()

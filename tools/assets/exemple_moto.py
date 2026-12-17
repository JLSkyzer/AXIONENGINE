"""Génère l'exemple créateur du deux-roues (ADR-215, tranche 3) : ``axion:example/moto``.

Une moto : un cadre étroit (réservoir, selle, moteur, bras oscillant, échappement), une fourche qui braque avec la roue
avant, et la roue arrière motrice. Elle tient debout par son équilibre déclaré (``vehicle.balance``) : le guidon commande
le virage, elle se penche seule ; à l'arrêt sans pilote, elle reste droite sur sa béquille ; tombée, elle se relève quand
on remonte dessus à l'arrêt. Le pilote est assis en posture de pilote (``ride``) ; deux commandes (1 et 2) mènent le
poids du pilote vers l'arrière ou l'avant (``pitch``).

Le modèle est un GLB : un seul corps, le node racine ``chassis``, ses vues et son collider ``auto_box`` (le cadre, sans
les roues, qui ne sont que des rayons) ; la fourche est un node enfant qui porte le guidon, le phare et la roue avant, et
tourne avec ``wheel.roue_avant.steer_angle``. Chaque roue porte une barre claire qui montre qu'elle tourne. Le script
n'utilise que la bibliothèque standard et ne tire aucun hasard : deux exécutions écrivent les mêmes octets. Usage, depuis
la racine du dépôt :

    python tools/assets/exemple_moto.py
"""

import json
import math
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import exemple_luge as luge  # noqa: E402  (le GLB à nodes vides et matériaux émissifs)
import exemple_reducteur as base  # noqa: E402  (les boîtes)

RACINE = Path(__file__).resolve().parents[2]
MODELE = RACINE / "content/examples/axion/models/example/moto.glb"
DEFINITION = RACINE / "content/examples/axion/definitions/example/moto.json"

# Couleurs : réservoir rouge, cadre et moteur d'acier, pneus et selle noirs, jante claire, phare qui éclaire.
MATERIAUX = [
    ("peinture", [0.75, 0.08, 0.06, 1.0], 0.2, 0.35, None),
    ("acier", [0.5, 0.52, 0.55, 1.0], 0.9, 0.35, None),
    ("pneu", [0.05, 0.05, 0.05, 1.0], 0.0, 0.9, None),
    ("jante", [0.82, 0.82, 0.78, 1.0], 0.6, 0.3, None),
    ("selle", [0.1, 0.09, 0.08, 1.0], 0.0, 0.8, None),
    ("phare", [1.0, 0.95, 0.75, 1.0], 0.0, 0.2, [1.0, 0.92, 0.6]),
]

#: Rayon des roues, et leurs centres : l'empattement est de 1,4 bloc, l'avant vers −Z.
RAYON = 0.32
AVANT = (0.0, RAYON, -0.72)
ARRIERE = (0.0, RAYON, 0.68)
#: Le point du siège, au-dessus du centre de masse : Minecraft assoit le joueur 0,35 bloc au-dessus (son décalage de
#: monture, voir le mannequin d'ADR-177) ; ses hanches sont ainsi sur le dessus de la selle (0,84). À 0,82, il
#: flottait 0,33 bloc au-dessus.
SELLE = (0.0, 0.49, 0.2)
#: Le cadre que le collider enveloppe : de la hauteur des moyeux au haut du réservoir. Penché, son coin bas touche le sol
#: à atan(0,32 / 0,17) ≈ 1,08 rad, au-delà de l'inclinaison la plus forte (0,75).
CADRE = (0.0, 0.65, -0.02, 0.17, 0.33, 0.8)


def roue(rayon, largeur, segments=24):
    """Une roue d'axe x : un pneu (prisme à ``segments`` pans), une jante plus étroite, et la barre de repère."""
    def anneau(r, demi):
        triangles = []
        for i in range(segments):
            a0 = 2 * math.pi * i / segments
            a1 = 2 * math.pi * (i + 1) / segments
            p0 = (r * math.cos(a0), r * math.sin(a0))
            p1 = (r * math.cos(a1), r * math.sin(a1))
            milieu = (a0 + a1) / 2
            normale = (0.0, math.cos(milieu), math.sin(milieu))
            # La bande de roulement.
            triangles.append(((-demi, p0[0], p0[1]), (demi, p0[0], p0[1]), (demi, p1[0], p1[1]), normale))
            triangles.append(((-demi, p0[0], p0[1]), (demi, p1[0], p1[1]), (-demi, p1[0], p1[1]), normale))
            # Les flancs, en éventail depuis le moyeu.
            triangles.append(((demi, 0.0, 0.0), (demi, p1[0], p1[1]), (demi, p0[0], p0[1]), (1, 0, 0)))
            triangles.append(((-demi, 0.0, 0.0), (-demi, p0[0], p0[1]), (-demi, p1[0], p1[1]), (-1, 0, 0)))
        return triangles

    pneu = anneau(rayon, largeur / 2)
    jante = anneau(rayon * 0.62, largeur / 2 + 0.006)
    # La barre, du moyeu à la bande, sur les deux flancs : elle montre que la roue tourne.
    repere = (base.boite(largeur / 2 + 0.012, rayon * 0.45, 0.0, 0.006, rayon * 0.45, 0.025)
              + base.boite(-largeur / 2 - 0.012, rayon * 0.45, 0.0, 0.006, rayon * 0.45, 0.025))
    return pneu, jante, repere


class Moto(luge.Luge):
    """Le GLB de la moto."""

    materiaux = MATERIAUX
    generateur = "AXION tools/assets/exemple_moto.py"


def modele():
    glb = Moto()
    boite = base.boite
    peinture = (boite(0.0, 0.86, -0.28, 0.14, 0.1, 0.24)            # réservoir
                + boite(0.0, 0.62, 0.62, 0.07, 0.025, 0.22)          # garde-boue arrière
                + boite(0.0, 0.8, 0.62, 0.1, 0.04, 0.12))            # coque arrière
    acier = (boite(0.0, 0.5, -0.08, 0.14, 0.15, 0.22)               # moteur
             + boite(0.0, 0.76, -0.47, 0.04, 0.04, 0.22)             # tube supérieur, vers la colonne
             + boite(0.0, 0.52, -0.42, 0.04, 0.16, 0.04)             # tube avant, sous la colonne
             + boite(0.085, 0.37, 0.36, 0.02, 0.03, 0.33)            # bras oscillant, droite
             + boite(-0.085, 0.37, 0.36, 0.02, 0.03, 0.33)           # bras oscillant, gauche
             + boite(0.17, 0.42, 0.38, 0.045, 0.045, 0.26)           # échappement
             + boite(0.0, 0.6, 0.3, 0.035, 0.12, 0.035))             # amortisseur
    selle = boite(0.0, 0.8, 0.2, 0.13, 0.04, 0.26)
    cadre = boite(*CADRE)
    pneu, jante, repere = roue(RAYON, 0.14)

    def une_roue(nom):
        vues = [
            glb.node(f"{nom}_pneu", mesh=glb.maillage(f"{nom}_pneu", pneu, 2)),
            glb.node(f"{nom}_jante", mesh=glb.maillage(f"{nom}_jante", jante, 3)),
            glb.node(f"{nom}_repere", mesh=glb.maillage(f"{nom}_repere", repere, 3)),
        ]
        return vues

    # La fourche, à l'aplomb de la roue avant : ses tubes, le guidon et le phare, en repère de la roue.
    fourche_vue = (boite(0.09, 0.36, 0.0, 0.022, 0.36, 0.022) + boite(-0.09, 0.36, 0.0, 0.022, 0.36, 0.022)
                   + boite(0.0, 0.66, 0.0, 0.11, 0.03, 0.04)          # té de fourche
                   + boite(0.0, 0.72, 0.06, 0.34, 0.015, 0.015))      # guidon
    phare = boite(0.0, 0.56, -0.08, 0.07, 0.06, 0.04)
    roue_avant = glb.node("roue_avant", translation=(0.0, 0.0, 0.0), enfants=une_roue("roue_avant"))
    fourche = glb.node("fourche", translation=AVANT, enfants=[
        glb.node("fourche_vue", mesh=glb.maillage("fourche_vue", fourche_vue, 1)),
        glb.node("phare", mesh=glb.maillage("phare", phare, 5)),
        roue_avant,
    ])
    roue_arriere = glb.node("roue_arriere", translation=ARRIERE, enfants=une_roue("roue_arriere"))
    enfants = [
        glb.node("chassis_peinture", mesh=glb.maillage("chassis_peinture", peinture, 0)),
        glb.node("chassis_acier", mesh=glb.maillage("chassis_acier", acier, 1)),
        glb.node("chassis_selle", mesh=glb.maillage("chassis_selle", selle, 4)),
        glb.node("chassis_collider", mesh=glb.maillage("chassis_collider", cadre, 1),
                 extras={"axion": {"role": "collider", "shape": "auto_box"}}),
        glb.node("selle_pilote", translation=SELLE),
        fourche,
        roue_arriere,
    ]
    racine = glb.node("chassis", translation=(0.0, 0.0, 0.0), enfants=enfants)
    return glb.octets([glb.ordonner(racine)])


def definition():
    suspension = {"rest_length": 0.2, "max_travel": 0.14, "stiffness": 25.0, "damping_compression": 2.0,
                  "damping_rebound": 2.5, "max_force": 12000.0}
    return {
        "schema": 16,
        "asset": "axion:models/example/moto.glb",
        "kind": "vehicle",
        "physics": {"mass": 180.0, "center_of_mass": [0.0, 0.6, 0.0], "linear_damping": 0.05,
                    "angular_damping": 0.3, "ccd": True, "collision_group": "assembly",
                    "collides_with": ["world", "assembly", "entity_proxy", "debris"]},
        "bodies": [{"name": "cadre", "root_node": "chassis"}],
        "wheels": [
            {"node": "roue_avant", "steering": True, "powered": False, "radius": RAYON, "width": 0.14,
             "mass": 9.0, "suspension": suspension},
            {"node": "roue_arriere", "steering": False, "powered": True, "radius": RAYON, "width": 0.16,
             "mass": 11.0, "suspension": suspension},
        ],
        "powertrain": {
            "engine": {"torque_curve": [[0, 0], [2000, 30], [5000, 45], [8000, 50], [10000, 42], [11000, 32]],
                       "idle_rpm": 1300, "max_rpm": 11000, "inertia": 0.012, "braking_torque": 6.0},
            "transmission": {"type": "automatic", "gears": [-2.5, 0.0, 2.8, 1.9, 1.45, 1.15, 0.95],
                             "final_drive": 4.5, "shift_time": 0.15, "auto_shift_up_rpm": 9500,
                             "auto_shift_down_rpm": 4000, "efficiency": 0.9},
            "differential": {"type": "open"},
            "drive_wheels": ["roue_arriere"],
            # La roue arrière patinait au départ : 750 N·m en première pour la moitié du poids. Patinant, elle gardait
            # l'élan du moteur, et la moto accélérait encore 1,5 s gaz coupés (mesuré en GameTest, T-389) : en première,
            # l'inertie du moteur ramenée à la roue (inertie × rapport²) valait celle de la moto entière à 0,05 kg·m² ;
            # 0,012, celle du vilebrequin d'un monocylindre, en vaut le quart.
            "traction_control": {"enabled": True, "slip_threshold": 0.08},
        },
        "steering": {"max_angle": 0.45, "speed": 1.5, "return_speed": 3.0, "speed_sensitivity": 0.4,
                     "ackermann": 0.0, "steered_wheels": ["roue_avant"]},
        "brakes": {"max_torque_front": 500.0, "max_torque_rear": 300.0, "handbrake_torque": 300.0,
                   "handbrake_wheels": ["roue_arriere"], "abs": {"enabled": True, "slip_threshold": 0.15}},
        "aero": {"drag_coefficient": 0.6, "frontal_area": 0.6},
        "vehicle": {"balance": {"max_lean": 0.75, "fall_angle": 1.0, "response": 7.0, "damping": 1.0,
                                "max_torque": 2500.0, "rest_speed": 1.0, "parked": "upright",
                                "rider_pitch_torque": 400.0}},
        "parts": [{"name": "cadre", "root_node": "chassis", "material": "axion:steel", "health": 300.0,
                   "structural_capacity": 30000.0, "mass": 180.0, "flags": ["structural", "critical"]}],
        "seats": [{"name": "pilote", "node": "selle_pilote", "role": "driver",
                   "exit_offsets": [[0.9, 0.0, 0.0], [-0.9, 0.0, 0.0]],
                   "controls": ["throttle", "brake", "steer", "handbrake"],
                   "occupant": {"pose": "ride"},
                   "axes": [{"name": "cabrer", "target": "pitch", "mode": "return", "up": 1, "down": 2,
                             "rate": 4.0, "return_rate": 4.0, "label": "axion.example.moto.cabrer"}]}],
        "interaction": [{"node": "chassis", "action": "sit", "seat": "pilote"}],
        "procedural": [
            {"node": "fourche", "channel": "rotation", "axis": "y", "source": "wheel.roue_avant.steer_angle",
             "scale": -1.0},
            {"node": "roue_avant", "channel": "rotation", "axis": "x", "source": "wheel.roue_avant.spin_angle",
             "scale": -1.0},
            {"node": "roue_arriere", "channel": "rotation", "axis": "x", "source": "wheel.roue_arriere.spin_angle",
             "scale": -1.0},
        ],
        "cameras": [{"name": "pilote", "kind": "cockpit"},
                    {"name": "poursuite", "kind": "follow", "distance": 5.0, "height": 1.8, "smoothing_ms": 200,
                     "recenter_ms": 1500}],
        "dashboard": {"default": True, "gauges": [
            {"name": "tombee", "kind": "light", "source": "balance.fallen", "label": "axion.example.moto.tombee",
             "anchor": "bottom_right", "offset": [-150, -30], "size": 12},
        ]},
    }


def main():
    MODELE.parent.mkdir(parents=True, exist_ok=True)
    MODELE.write_bytes(modele())
    DEFINITION.write_text(json.dumps(definition(), indent=2, ensure_ascii=False) + "\n", encoding="utf-8",
                          newline="\n")


if __name__ == "__main__":
    main()

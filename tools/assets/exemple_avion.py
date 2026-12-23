"""Génère l'exemple créateur de l'avion (ADR-214) : ``axion:example/plane``.

Un petit monoplace : un fuselage, une aile haute en deux moitiés à dièdre, un empennage horizontal et une dérive, une
hélice au nez qui tire vers l'avant (−Z, l'avant du 6.5), et trois patins. Aucun système « avion » (R-1000) : quatre
surfaces portantes à incidence (schéma 18) et un propulseur.

- Chaque moitié d'aile est une surface ``foil`` déclarée par ses paramètres ; elle sert aussi d'aileron, braquée par le
  roulis du pilote avec un gain opposé à gauche et à droite (roulis positif : le côté droit descend, ADR-208). Le dièdre
  la ramène à plat quand l'avion glisse de côté.
- L'empennage horizontal, braqué par le tangage (gain −1 : tirer, c'est porter vers le bas à l'arrière, et le nez
  monte). Son ``alpha_zero`` positif joue le calage d'un empennage : manche lâché, l'avion vole à plat.
- La dérive est une surface dont le node est tourné : sa normale (+Y du node) regarde +X ; le lacet la braque.

Les réglages de vol se jugent en jeu, pilotés au clavier : ``AirGameTests`` fait décoller, virer et se poser cet avion,
et journalise sa trajectoire.

Deux choses que la géométrie porte, et qu'il faut connaître avant de la changer :

- **l'inertie du corps vient des volumes de ses colliders**, à la masse et au centre de masse déclarés : ceux des ailes
  donnent à l'avion son inertie en roulis. Sans eux, elle est si faible que l'amortissement des ailes, appliqué une fois
  par pas, fait diverger le roulis ;
- **les patins principaux sont juste derrière le centre de masse** : la profondeur peut lever le nez au roulage.

Le modèle est un GLB : un seul corps, le node racine ``fuselage``, ses vues, ses colliders ``auto_box``, et des nodes
vides pour le siège, l'hélice et les quatre surfaces. Le script n'utilise que la bibliothèque standard et ne tire aucun
hasard : deux exécutions écrivent les mêmes octets. Usage, depuis la racine du dépôt :

    python tools/assets/exemple_avion.py
"""

import json
import math
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import exemple_reducteur as base  # noqa: E402  (le GLB et les boîtes, partagés)
import exemple_luge as luge  # noqa: E402  (les nodes vides, l'ordre des nodes, les matériaux)

RACINE = Path(__file__).resolve().parents[2]
MODELE = RACINE / "content/examples/axion/models/example/plane.glb"
DEFINITION = RACINE / "content/examples/axion/definitions/example/plane.json"

MATERIAUX = [
    ("toile", [0.92, 0.86, 0.62, 1.0], 0.0, 0.7, None),
    ("bois", [0.45, 0.28, 0.14, 1.0], 0.0, 0.6, None),
    ("metal", [0.3, 0.31, 0.33, 1.0], 0.8, 0.4, None),
    ("gouverne", [0.75, 0.12, 0.1, 1.0], 0.0, 0.6, None),
]

# Les surfaces : leur point d'application (le node) et ce qui en est dessiné autour.
AILE_G = (-2.2, 0.75, 0.1)
AILE_D = (2.2, 0.75, 0.1)
PROFONDEUR = (0.0, 0.7, 3.4)
DERIVE = (0.0, 1.15, 3.4)
HELICE = (0.0, 0.55, -2.25)
SIEGE = (0.0, 0.55, 0.4)
# Le dièdre des ailes, en degrés : le bout plus haut que l'emplanture.
DIEDRE = 8.0
# Demi-côtés d'une demi-aile.
DEMI_AILE = (1.8, 0.04, 0.6)


def autour_de_z(degres):
    """Le quaternion d'un tour autour de +Z."""
    demi = math.radians(degres) / 2
    return [0.0, 0.0, math.sin(demi), math.cos(demi)]


# L'aile gauche se tourne de −8° autour de Z, la droite de +8° : leurs bouts montent.
DIEDRE_G = autour_de_z(-DIEDRE)
DIEDRE_D = autour_de_z(DIEDRE)
# La dérive : le +Y de son node tourné vers +X, −90° autour de Z.
DERIVE_ROTATION = autour_de_z(-90.0)

# Les colliders, en (centre, demi-côtés) dans le repère du modèle : fuselage, queue, les deux ailes, puis les patins,
# le principal de chaque côté juste derrière le centre de masse, et celui du nez.
COLLIDERS = [
    ("fuselage_collider", (0.0, 0.6, 0.1), (0.38, 0.28, 2.0)),
    ("queue_collider", (0.0, 0.62, 2.85), (0.2, 0.18, 0.75)),
    ("aile_g_collider", (-2.2, 0.75, 0.1), (1.75, 0.12, 0.55)),
    ("aile_d_collider", (2.2, 0.75, 0.1), (1.75, 0.12, 0.55)),
    ("patin_g_collider", (-0.9, 0.06, 0.6), (0.05, 0.06, 0.15)),
    ("patin_d_collider", (0.9, 0.06, 0.6), (0.05, 0.06, 0.15)),
    ("patin_nez_collider", (0.0, 0.06, -1.5), (0.05, 0.06, 0.25)),
]


def boites_collision():
    """{@return chaque collider en (cx, cy, cz, demi-x, demi-y, demi-z)}"""
    return [(*centre, *demi) for _, centre, demi in COLLIDERS]


class Avion(luge.Luge):
    """Le GLB de l'avion : des nodes vides, dont un tourné."""

    materiaux = MATERIAUX
    generateur = "AXION tools/assets/exemple_avion.py"

    def node(self, nom, translation=None, mesh=None, enfants=None, extras=None, rotation=None):
        rang = super().node(nom, translation, mesh, enfants, extras)
        if rotation is not None:
            self.noeuds[rang]["rotation"] = [round(v, 9) for v in rotation]
        return rang


def modele():
    glb = Avion()
    boite = base.boite
    fuselage = (boite(0.0, 0.6, 0.1, 0.38, 0.28, 2.2)
                + boite(0.0, 0.62, 2.9, 0.2, 0.18, 0.7))
    # Les patins : les deux principaux et leurs jambes écartées, celui du nez et sa jambe.
    patins = (boite(-0.9, 0.04, 0.55, 0.05, 0.04, 0.35) + boite(0.9, 0.04, 0.55, 0.05, 0.04, 0.35)
              + boite(-0.9, 0.22, 0.55, 0.03, 0.16, 0.03) + boite(0.9, 0.22, 0.55, 0.03, 0.16, 0.03)
              + boite(-0.63, 0.36, 0.55, 0.27, 0.025, 0.03) + boite(0.63, 0.36, 0.55, 0.27, 0.025, 0.03)
              + boite(0.0, 0.04, -1.5, 0.05, 0.04, 0.35) + boite(0.0, 0.2, -1.5, 0.03, 0.13, 0.03))
    # Les maillages des surfaces sont dans le repère de leur node.
    demi_aile = boite(0.0, 0.0, 0.0, *DEMI_AILE)
    profondeur = boite(0.0, 0.0, 0.0, 1.2, 0.03, 0.35)
    derive = boite(0.0, 0.0, 0.0, 0.45, 0.03, 0.35)
    helice = boite(0.0, 0.0, 0.0, 0.9, 0.08, 0.03) + boite(0.0, 0.0, 0.08, 0.1, 0.1, 0.08)

    enfants = [
        glb.node("fuselage_vue", mesh=glb.maillage("fuselage_vue", fuselage, 0)),
        glb.node("patins_vue", mesh=glb.maillage("patins_vue", patins, 1)),
        glb.node("siege", translation=SIEGE),
    ]
    for nom, centre, demi in COLLIDERS:
        enfants.append(glb.node(nom, mesh=glb.maillage(nom, boite(*centre, *demi), 0),
                                extras={"axion": {"role": "collider", "shape": "auto_box"}}))
    for nom, point, rotation, maillage, materiau in (("aile_g", AILE_G, DIEDRE_G, demi_aile, 0),
                                                     ("aile_d", AILE_D, DIEDRE_D, demi_aile, 0),
                                                     ("profondeur", PROFONDEUR, None, profondeur, 3),
                                                     ("derive", DERIVE, DERIVE_ROTATION, derive, 3)):
        vue = glb.node(nom + "_vue", mesh=glb.maillage(nom + "_vue", maillage, materiau))
        enfants.append(glb.node(nom, translation=point, rotation=rotation, enfants=[vue]))
    vue_helice = glb.node("helice_vue", mesh=glb.maillage("helice_vue", helice, 2))
    enfants.append(glb.node("helice", translation=HELICE, enfants=[vue_helice]))
    racine = glb.node("fuselage", translation=(0.0, 0.0, 0.0), enfants=enfants)
    return glb.octets([glb.ordonner(racine)])


def points_de_surface():
    """{@return par node de surface, son point et sa normale dans le repère du modèle} (pour le simulateur)."""
    d = math.radians(DIEDRE)
    return {"aile_g": (AILE_G, (math.sin(d), math.cos(d), 0.0)), "aile_d": (AILE_D, (-math.sin(d), math.cos(d), 0.0)),
            "profondeur": (PROFONDEUR, (0.0, 1.0, 0.0)), "derive": (DERIVE, (1.0, 0.0, 0.0))}


def aile(nom, gain):
    return {"name": nom, "node": nom, "area": 4.3,
            "foil": {"cl_alpha": 5.5, "alpha_zero": -2.0, "stall_angle": 14.0, "cd0": 0.015, "induced_drag": 0.05},
            "control": {"input": "roll", "gain": gain, "rate": 90.0, "max_deflection": 8.0,
                        "effectiveness": 0.25}}


def definition():
    return {
        "schema": 18,
        "asset": "axion:models/example/plane.glb",
        "kind": "vehicle",
        "physics": {"mass": 320.0, "center_of_mass": [0.0, 0.6, 0.3], "linear_damping": 0.0,
                    "angular_damping": 0.8, "ccd": True, "collision_group": "assembly",
                    "collides_with": ["world", "assembly", "entity_proxy", "debris"]},
        "bodies": [{"name": "avion", "root_node": "fuselage"}],
        "parts": [{"name": "cellule", "root_node": "fuselage", "material": "axion:ski", "health": 400.0,
                   "structural_capacity": 30000.0, "mass": 320.0, "flags": ["structural"]}],
        "aero": {
            "drag_coefficient": 0.5, "frontal_area": 1.2,
            "surfaces": [
                aile("aile_g", 1.0),
                aile("aile_d", -1.0),
                {"name": "profondeur", "node": "profondeur", "area": 1.7,
                 "foil": {"cl_alpha": 4.5, "alpha_zero": 0.5, "stall_angle": 16.0, "cd0": 0.015, "induced_drag": 0.08},
                 "control": {"input": "pitch", "gain": -1.0, "rate": 60.0, "max_deflection": 10.0,
                             "effectiveness": 0.5}},
                {"name": "derive", "node": "derive", "area": 0.6,
                 "foil": {"cl_alpha": 4.0, "stall_angle": 18.0, "cd0": 0.015, "induced_drag": 0.1},
                 "control": {"input": "yaw", "gain": -1.0, "rate": 80.0, "max_deflection": 25.0,
                             "effectiveness": 0.5}},
            ]},
        "propulsion": {"thrusters": [
            {"name": "helice", "node": "helice", "drive": "direct", "axis": [0, 0, -1], "max_thrust": 1500.0,
             "reverse": 0.4, "response": 0.6},
        ]},
        "seats": [{"name": "pilote", "node": "siege", "role": "driver",
                   "exit_offsets": [[1.2, 0.0, 0.0], [-1.2, 0.0, 0.0]],
                   "controls": ["throttle", "brake", "pitch", "roll", "yaw"]}],
        "interaction": [{"node": "fuselage", "action": "sit", "seat": "pilote"}],
        # Le braquage tourne la vue de chaque surface autour de son envergure (+X du node) : un braquage positif baisse
        # le bord de fuite (+Z). Une demi-aile n'est braquée qu'au quart (``effectiveness``) : sa vue, de moitié.
        "procedural": [
            {"node": "profondeur_vue", "channel": "rotation", "axis": "x", "source": "surface.profondeur.deflection",
             "scale": 1.0},
            {"node": "derive_vue", "channel": "rotation", "axis": "x", "source": "surface.derive.deflection",
             "scale": 1.0},
            {"node": "aile_g_vue", "channel": "rotation", "axis": "x", "source": "surface.aile_g.deflection",
             "scale": 0.5},
            {"node": "aile_d_vue", "channel": "rotation", "axis": "x", "source": "surface.aile_d.deflection",
             "scale": 0.5},
        ],
        "cameras": [{"name": "pilote", "kind": "cockpit"},
                    {"name": "dehors", "kind": "follow", "distance": 9.0, "height": 2.5},
                    # Les vues solidaires (ADR-209) : l'horizon tourne avec l'engin, jusqu'au tonneau et à la boucle.
                    {"name": "pilote_solidaire", "kind": "cockpit", "attitude": "attached"},
                    {"name": "dehors_solidaire", "kind": "follow", "attitude": "attached", "distance": 9.0,
                     "height": 2.5}],
        "dashboard": {"default": True, "gauges": [
            {"name": "vitesse", "kind": "bar", "source": "body.airspeed", "min": 0, "max": 60,
             "label": "axion.example.plane.vitesse", "anchor": "bottom_left"},
            {"name": "incidence", "kind": "bar", "source": "surface.aile_g.alpha", "min": -0.3, "max": 0.3,
             "label": "axion.example.plane.incidence", "anchor": "bottom"},
            {"name": "decrochage", "kind": "bar", "source": "surface.aile_g.stalled", "min": 0, "max": 1,
             "label": "axion.example.plane.decrochage", "anchor": "bottom_right"},
        ]},
    }


def main():
    MODELE.parent.mkdir(parents=True, exist_ok=True)
    MODELE.write_bytes(modele())
    DEFINITION.write_text(json.dumps(definition(), indent=2, ensure_ascii=False) + "\n", encoding="utf-8",
                          newline="\n")


if __name__ == "__main__":
    main()

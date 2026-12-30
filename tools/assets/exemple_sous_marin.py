"""Génère l'exemple créateur des ballasts (ADR-213, tranche 4) : ``axion:example/submarine``.

Un petit sous-marin : une coque fermée, un kiosque, deux caisses de ballast — à l'avant et à l'arrière — que le pilote
remplit et vide par deux axes de son siège, une hélice d'arbre que mène un moteur électrique (ADR-213 D4), un propulseur
de lacet à l'eau que mène ``vehicle.steer``, deux barres de plongée à l'avant que mène le tangage et un gouvernail à
l'arrière que mène la direction (ADR-213 D5 : la loi à incidence d'ADR-214, dans l'eau), et deux sièges étanches : sous l'eau, le pilote et son passager respirent. Rien n'y est un
« sous-marin » pour le moteur : des flotteurs, des ballasts, des propulseurs et un siège, que toute assembly compose.

Sa flottabilité : 8 800 kg à vide pour 10,76 m³ de flotteurs (coque et kiosque), il flotte, la coque presque toute dans
l'eau. Pleins, ses deux ballasts de 1,2 m³ embarquent 2 400 kg d'eau : 11 200 kg, plus que l'eau qu'il déplace, il
plonge ; vidés, il remonte. Un ballast plus plein que l'autre penche la coque.

Le modèle est un GLB : un seul corps, le node racine ``sous_marin``, ses vues, son collider ``auto_box``, le masque
d'eau du kiosque et des nodes vides pour le siège, les propulseurs, les flotteurs et les caisses. Le script n'utilise que
la bibliothèque standard et ne tire aucun hasard : deux exécutions écrivent les mêmes octets. Usage, depuis la racine du
dépôt :

    python tools/assets/exemple_sous_marin.py
"""

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import exemple_avion as avion  # noqa: E402  (le GLB à nodes vides, dont un tourné)
import exemple_reducteur as base  # noqa: E402  (les boîtes)

RACINE = Path(__file__).resolve().parents[2]
MODELE = RACINE / "content/examples/axion/models/example/submarine.glb"
DEFINITION = RACINE / "content/examples/axion/definitions/example/submarine.json"

# Couleurs : coque jaune, kiosque gris, hélice de bronze, hublot sombre.
MATERIAUX = [
    ("coque", [0.95, 0.78, 0.12, 1.0], 0.2, 0.5, None),
    ("kiosque", [0.35, 0.37, 0.4, 1.0], 0.6, 0.4, None),
    ("helice", [0.72, 0.45, 0.2, 1.0], 0.9, 0.3, None),
    ("hublot", [0.08, 0.15, 0.22, 1.0], 0.0, 0.1, None),
]

# La coque : 1,4 × 1,4 × 5,0 m, son fond à l'origine ; l'avant est −Z. Le kiosque : 0,8 × 1,0 × 1,2 m sur elle.
COQUE = (1.4, 1.4, 5.0)
KIOSQUE = (0.8, 1.0, 1.2)
KIOSQUE_Z = -0.4

# Les ballasts : deux caisses de 1,2 m³, basses, à l'avant et à l'arrière.
BALLAST = 1.2
CAISSE = (1.0, 0.6, 2.0)
CAISSES = [("caisse_avant", (0.0, 0.35, -1.5)), ("caisse_arriere", (0.0, 0.35, 1.5))]

HELICE = (0.0, 0.7, 2.75)
LACET = (0.0, 0.7, 2.3)
SIEGE = (0.0, 0.45, -0.4)
PASSAGER = (0.0, 0.45, 0.6)

# Les surfaces portantes, dans l'eau : deux barres de plongée à plat, sorties de la coque à l'avant (+Y du node : leur
# normale ; −Z : leur corde), et un gouvernail vertical derrière la coque, le +Y de son node tourné vers +X.
BARRE_G = (-0.95, 0.7, -1.9)
BARRE_D = (0.95, 0.7, -1.9)
GOUVERNAIL = (0.0, 0.7, 2.95)
GOUVERNAIL_ROTATION = avion.autour_de_z(-90.0)
BARRE_DEMI = (0.45, 0.02, 0.25)
GOUVERNAIL_DEMI = (0.4, 0.02, 0.3)


class SousMarin(avion.Avion):
    """Le GLB du sous-marin."""

    materiaux = MATERIAUX
    generateur = "AXION tools/assets/exemple_sous_marin.py"


def modele():
    glb = SousMarin()
    boite = base.boite
    l, h, lg = COQUE[0] / 2, COQUE[1] / 2, COQUE[2] / 2
    # Une coque en fuseau : le corps, puis deux tronçons plus étroits à chaque bout.
    coque = (boite(0.0, h, 0.0, l, h, lg - 0.5)
             + boite(0.0, h, -(lg - 0.25), l * 0.75, h * 0.75, 0.25)
             + boite(0.0, h, lg - 0.25, l * 0.75, h * 0.75, 0.25))
    kiosque = boite(0.0, COQUE[1] + KIOSQUE[1] / 2, KIOSQUE_Z, KIOSQUE[0] / 2, KIOSQUE[1] / 2, KIOSQUE[2] / 2)
    helice = (boite(HELICE[0], HELICE[1], HELICE[2] + 0.05, 0.45, 0.06, 0.04)
              + boite(HELICE[0], HELICE[1], HELICE[2] + 0.05, 0.06, 0.45, 0.04))
    hublots = (boite(-l - 0.01, h + 0.2, -1.2, 0.02, 0.18, 0.18) + boite(l + 0.01, h + 0.2, -1.2, 0.02, 0.18, 0.18)
               + boite(0.0, COQUE[1] + KIOSQUE[1] * 0.7, KIOSQUE_Z - KIOSQUE[2] / 2 - 0.01, 0.25, 0.12, 0.02))
    # L'intérieur du kiosque, ouvert en haut : la surface de l'eau ne le traverse pas quand il émerge.
    masque = boite(0.0, COQUE[1] + KIOSQUE[1] / 2, KIOSQUE_Z, KIOSQUE[0] / 2 - 0.05, KIOSQUE[1] / 2 - 0.02,
                   KIOSQUE[2] / 2 - 0.05)
    collider = boite(0.0, h, 0.0, l, h, lg)
    # Les maillages des surfaces sont dans le repère de leur node.
    barre = boite(0.0, 0.0, 0.0, *BARRE_DEMI)
    gouvernail = boite(0.0, 0.0, 0.0, *GOUVERNAIL_DEMI)

    enfants = [
        glb.node("sous_marin_coque", mesh=glb.maillage("sous_marin_coque", coque, 0)),
        glb.node("sous_marin_kiosque", mesh=glb.maillage("sous_marin_kiosque", kiosque, 1)),
        glb.node("sous_marin_helice", mesh=glb.maillage("sous_marin_helice", helice, 2)),
        glb.node("sous_marin_hublots", mesh=glb.maillage("sous_marin_hublots", hublots, 3)),
        glb.node("masque_eau", mesh=glb.maillage("masque_eau", masque, 1)),
        glb.node("sous_marin_collider", mesh=glb.maillage("sous_marin_collider", collider, 0),
                 extras={"axion": {"role": "collider", "shape": "auto_box"}}),
        glb.node("siege", translation=SIEGE),
        glb.node("siege_passager", translation=PASSAGER),
        glb.node("helice", translation=HELICE),
        glb.node("lacet", translation=LACET),
        glb.node("flotteur_coque", translation=(0.0, h, 0.0)),
        glb.node("flotteur_kiosque", translation=(0.0, COQUE[1] + KIOSQUE[1] / 2, KIOSQUE_Z)),
    ]
    enfants += [glb.node(nom, translation=place) for nom, place in CAISSES]
    for nom, point, rotation, maillage in (("barre_babord", BARRE_G, None, barre), ("barre_tribord", BARRE_D, None, barre),
                                           ("gouvernail", GOUVERNAIL, GOUVERNAIL_ROTATION, gouvernail)):
        vue = glb.node(nom + "_vue", mesh=glb.maillage(nom + "_vue", maillage, 2))
        enfants.append(glb.node(nom, translation=point, rotation=rotation, enfants=[vue]))
    racine = glb.node("sous_marin", translation=(0.0, 0.0, 0.0), enfants=enfants)
    return glb.octets([glb.ordonner(racine)])


def axe(nom, haut, bas):
    return {"name": nom, "variable": "ballast_" + nom, "mode": "progressive", "rate": 0.25, "up": haut, "down": bas,
            "label": "axion.example.submarine." + nom}


def barre(nom):
    """Une barre de plongée : tout entière braquée (``effectiveness`` 1) par le tangage du pilote, nez en haut positif."""
    return {"name": nom, "node": nom, "area": 0.8,
            "foil": {"cl_alpha": 3.5, "stall_angle": 14.0, "cd0": 0.02, "induced_drag": 0.1},
            "control": {"input": "pitch", "gain": 1.0, "rate": 60.0, "max_deflection": 20.0, "effectiveness": 1.0}}


def definition():
    return {
        "schema": 22,
        "asset": "axion:models/example/submarine.glb",
        "kind": "vehicle",
        "physics": {"mass": 8800.0, "center_of_mass": [0.0, 0.45, 0.0], "angular_damping": 0.8, "ccd": True,
                    "collision_group": "assembly",
                    "collides_with": ["world", "assembly", "entity_proxy", "debris"]},
        "bodies": [{"name": "sous_marin", "root_node": "sous_marin"}],
        "parts": [{"name": "coque", "root_node": "sous_marin", "material": "axion:steel", "health": 2000.0,
                   "structural_capacity": 400000.0, "mass": 8800.0, "flags": ["structural"]}],
        "variables": {
            "ballast_avant": {"type": "float", "min": 0, "max": 1, "persist": True, "write": "seat"},
            "ballast_arriere": {"type": "float", "min": 0, "max": 1, "persist": True, "write": "seat"},
        },
        "energy": {"stores": [{"name": "batterie", "carrier": "axion:electricity", "capacity": 40.0,
                               "max_fill_rate": 2.0}]},
        "powertrain": {
            "transmission": {"type": "direct", "final_drive": 1.0, "efficiency": 0.95},
            "electric_motors": [{"name": "moteur", "store": "batterie",
                                 "torque_curve": [[0, 320], [1200, 320], [2000, 120]], "max_rpm": 2000,
                                 "efficiency": 0.9}],
        },
        "water": {
            "floats": [{"node": "flotteur_coque", "size": list(COQUE)},
                       {"node": "flotteur_kiosque", "size": list(KIOSQUE)}],
            "drag": {"side": 6.0, "vertical": 9.0, "forward": 0.6},
            # 0,1 s⁻¹ : l'amortissement linéaire de l'eau (c·m·v) tenait l'hélice à 0,8 m/s, vitesse où une barre ne porte plus
            # rien (la portance croît comme v²) ; à 0,1 il file à plus de 2 m/s et les barres cabrent et piquent pour de bon.
            "damping": 0.1,
            "ballasts": [
                {"name": "avant", "node": "caisse_avant", "capacity": BALLAST, "rate": 0.08, "size": list(CAISSE),
                 "command": {"source": "var.ballast_avant"}},
                {"name": "arriere", "node": "caisse_arriere", "capacity": BALLAST, "rate": 0.08, "size": list(CAISSE),
                 "command": {"source": "var.ballast_arriere"}},
            ],
        },
        "aero": {"surfaces": [
            barre("barre_babord"),
            barre("barre_tribord"),
            # Le gouvernail : la direction du pilote, par sa source ; positive à droite, il se braque de l'autre côté.
            {"name": "gouvernail", "node": "gouvernail", "area": 0.5,
             "foil": {"cl_alpha": 3.5, "stall_angle": 14.0, "cd0": 0.02, "induced_drag": 0.1},
             "control": {"source": "vehicle.steer", "gain": -1.0, "rate": 60.0, "max_deflection": 25.0,
                         "effectiveness": 1.0}},
        ]},
        "propulsion": {"thrusters": [
            {"name": "helice", "node": "helice", "drive": "shaft", "axis": [0, 0, -1], "max_thrust": 4000.0,
             "max_torque": 300.0, "shaft_rpm": 1200.0, "reverse": 0.5, "medium": "water", "diameter": 0.9,
             "advance_speed": 6.0, "reaction_torque": 0.0, "inertia": 2.0},
            {"name": "lacet", "node": "lacet", "drive": "direct", "axis": [-1, 0, 0], "max_thrust": 900.0,
             "reverse": 1.0, "response": 0.4, "command": "vehicle.steer", "medium": "water", "diameter": 0.4},
        ]},
        "seats": [{"name": "pilote", "node": "siege", "role": "driver", "sealed": True,
                   "exit_offsets": [[0.0, 2.6, -0.4], [1.6, 1.0, 0.0]],
                   "controls": ["throttle", "brake", "steer", "pitch"],
                   "axes": [axe("avant", 1, 2), axe("arriere", 3, 4)]},
                  {"name": "passager", "node": "siege_passager", "role": "passenger", "sealed": True,
                   "exit_offsets": [[0.0, 2.6, 0.4], [-1.6, 1.0, 0.0]]}],
        "interaction": [{"node": "sous_marin", "action": "sit", "seat": "pilote"}],
        # Le braquage tourne la vue de chaque surface autour de son envergure (+X du node), comme à l'avion d'exemple.
        "procedural": [
            {"node": "barre_babord_vue", "channel": "rotation", "axis": "x", "source": "surface.barre_babord.deflection",
             "scale": 1.0},
            {"node": "barre_tribord_vue", "channel": "rotation", "axis": "x", "source": "surface.barre_tribord.deflection",
             "scale": 1.0},
            {"node": "gouvernail_vue", "channel": "rotation", "axis": "x", "source": "surface.gouvernail.deflection",
             "scale": 1.0},
        ],
        "dashboard": {"gauges": [
            {"name": "profondeur", "kind": "text", "source": "body.depth", "unit": "m", "label": "axion.example.submarine.depth"},
            {"name": "helice", "kind": "text", "source": "thruster.helice.rpm", "unit": "rpm",
             "label": "axion.example.submarine.propeller"},
            {"name": "avant", "kind": "bar", "source": "ballast.avant.level", "min": 0, "max": 1,
             "label": "axion.example.submarine.avant"},
            {"name": "arriere", "kind": "bar", "source": "ballast.arriere.level", "min": 0, "max": 1,
             "label": "axion.example.submarine.arriere"},
        ]},
        "render": {"water_mask_nodes": ["masque_eau"]},
        "cameras": [{"name": "pilote", "kind": "cockpit"},
                    {"name": "dehors", "kind": "follow", "distance": 9.0, "height": 2.5}],
    }


def main():
    MODELE.parent.mkdir(parents=True, exist_ok=True)
    MODELE.write_bytes(modele())
    racine = definition()
    DEFINITION.write_text(json.dumps(racine, indent=2, ensure_ascii=False) + "\n", encoding="utf-8",
                          newline="\n")


if __name__ == "__main__":
    main()

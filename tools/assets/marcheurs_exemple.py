"""Génère les exemples créateur des marcheurs (ADR-219 D1) : ``axion:example/quadruped`` et ``axion:example/biped``.

Deux robots de boîtes : un tronc, un siège, et des pattes faites chacune d'une chaîne de nodes parent → enfant, de la
hanche au genou puis au pied, que ``vehicle.legs`` déclare. Le modèle montre le marcheur posé, les pieds au sol (§6.5) :
la longueur de chaque segment s'y lit, et le moteur plie la patte du côté de ``bend`` (le genou vers l'arrière, +Z).
Chaque segment est dessiné par une boîte mince, enfant du node où il commence : il tourne avec lui.

Chaque segment a aussi sa capsule de collision : un node de rôle ``collider``, enfant du node où le segment commence et
hors de la chaîne, donc non dessiné sans cacher la patte. Le moteur ne lui donne aucune masse (ADR-219 D6) : celle du
marcheur est celle de la definition.

- ``quadruped`` : 200 kg, quatre pattes, deux allures — ``marche`` (1 m/s, quart de tour entre les pattes) et ``trot``
  (2,5 m/s, diagonales) ;
- ``biped`` : 80 kg, deux pattes côte à côte, une allure ``marche`` ; son équilibre (``balance``) le tient debout.

Modèles et definitions sont produits par ce script, sans rien télécharger ; ils sont sous la licence du dépôt,
Apache-2.0. Le script n'utilise que la bibliothèque standard et ne tire aucun hasard : deux exécutions écrivent les mêmes
octets. Usage, depuis la racine du dépôt :

    python tools/assets/marcheurs_exemple.py
"""

import json
import math
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import exemple_luge as luge  # noqa: E402  (le GLB aux nodes libres et ses matériaux)
from exemple_reducteur import boite  # noqa: E402

RACINE = Path(__file__).resolve().parents[2]
MODELES = RACINE / "content/examples/axion/models/example"
DEFINITIONS = RACINE / "content/examples/axion/definitions/example"

# Couleurs : tronc jaune de chantier, segments d'acier sombre, semelles de caoutchouc.
MATERIAUX = [
    ("tronc", [0.85, 0.6, 0.05, 1.0], 0.2, 0.55, None),
    ("acier", [0.3, 0.32, 0.35, 1.0], 0.85, 0.35, None),
    ("semelle", [0.05, 0.05, 0.05, 1.0], 0.0, 0.9, None),
]
TRONC, ACIER, SEMELLE = 0, 1, 2


class Marcheur(luge.Luge):
    materiaux = MATERIAUX
    generateur = "AXION tools/assets/marcheurs_exemple.py"


def segment(vers, demi_largeur):
    """Une boîte mince de l'origine au point ``(0, dy, dz)`` : bâtie le long de −Y, puis tournée autour de X."""
    _, dy, dz = vers
    longueur = math.hypot(dy, dz)
    cos, sin = -dy / longueur, -dz / longueur

    def tourner(point):
        x, y, z = point
        return (x, y * cos - z * sin, y * sin + z * cos)

    triangles = boite(0.0, -longueur / 2, 0.0, demi_largeur, longueur / 2, demi_largeur)
    return [tuple(tourner(sommet) for sommet in triangle) for triangle in triangles]


def capsule(glb, nom, vers, rayon):
    """La boîte de collision du segment qui mène à ``vers`` : un node de rôle ``collider``, hors de la chaîne et non
    dessiné, dont la capsule prend le rayon et la longueur du segment (l'axe Y ; le moteur la couche le long de lui à
    chaque sous-pas)."""
    _, dy, dz = vers
    forme = boite(0.0, dy / 2, dz / 2, rayon, math.hypot(dy, dz) / 2, rayon)
    return glb.node(nom, mesh=glb.maillage(nom, forme, ACIER),
                    extras={"axion": {"role": "collider", "shape": "auto_capsule"}})


def patte(glb, nom, hanche, genou, pied):
    """La chaîne d'une patte : ``hanche_<nom>`` → ``genou_<nom>`` → ``pied_<nom>``. ``hanche`` est au repère du tronc,
    ``genou`` à celui de la hanche, ``pied`` à celui du genou."""
    semelle = glb.node(f"semelle_{nom}", mesh=glb.maillage(f"semelle_{nom}", boite(0.0, 0.03, 0.0, 0.07, 0.03, 0.08),
                                                             SEMELLE))
    noeud_pied = glb.node(f"pied_{nom}", translation=pied, enfants=[semelle])
    tibia = glb.node(f"tibia_{nom}", mesh=glb.maillage(f"tibia_{nom}", segment(pied, 0.045), ACIER))
    noeud_genou = glb.node(f"genou_{nom}", translation=genou,
                           enfants=[tibia, capsule(glb, f"tibia_{nom}_collider", pied, 0.045), noeud_pied])
    cuisse = glb.node(f"cuisse_{nom}", mesh=glb.maillage(f"cuisse_{nom}", segment(genou, 0.06), ACIER))
    return glb.node(f"hanche_{nom}", translation=hanche,
                    enfants=[cuisse, capsule(glb, f"cuisse_{nom}_collider", genou, 0.06), noeud_genou])


def modele(hauteur, demi_tronc, siege, pattes):
    """Le GLB d'un marcheur : le tronc à ``hauteur`` au-dessus du sol, son collider, un siège et ses pattes."""
    glb = Marcheur()
    tronc = boite(0.0, 0.0, 0.0, *demi_tronc)
    enfants = [
        glb.node("chassis_vue", mesh=glb.maillage("chassis_vue", tronc, TRONC)),
        glb.node("chassis_collider", mesh=glb.maillage("chassis_collider", tronc, TRONC),
                 extras={"axion": {"role": "collider", "shape": "auto_box"}}),
        glb.node("siege", translation=siege),
    ]
    enfants += [patte(glb, nom, *points) for nom, *points in pattes]
    racine = glb.node("chassis", translation=(0.0, hauteur, 0.0), enfants=enfants)
    return glb.octets([glb.ordonner(racine)])


# Le quadrupède : hanches à 0,7 du sol, genou 0,35 plus bas et 0,28 en arrière, pied au sol sous la hanche.
QUADRUPEDE = [
    (nom, (x, -0.1, z), (0.0, -0.35, 0.28), (0.0, -0.35, -0.28))
    for nom, x, z in (("av_g", -0.35, -0.5), ("av_d", 0.35, -0.5), ("ar_g", -0.35, 0.5), ("ar_d", 0.35, 0.5))
]

# Le bipède : hanches à 0,7 du sol, côte à côte ; genou 0,2 en arrière.
BIPEDE = [(nom, (x, -0.2, 0.0), (0.0, -0.35, 0.2), (0.0, -0.35, -0.2)) for nom, x in (("g", -0.2), ("d", 0.2))]


def definition(nom, masse, pattes, allures, distance):
    return {
        "schema": 18,
        "asset": f"axion:models/example/{nom}.glb",
        "kind": "vehicle",
        "physics": {"mass": masse, "linear_damping": 0.05, "angular_damping": 0.3, "ccd": True,
                    "collision_group": "assembly",
                    "collides_with": ["world", "assembly", "entity_proxy", "debris"]},
        "bodies": [{"name": "tronc", "root_node": "chassis"}],
        "vehicle": {"legs": {
            "list": [{"name": patte_nom, "chain": [f"hanche_{patte_nom}", f"genou_{patte_nom}", f"pied_{patte_nom}"],
                      "bend": [0, 0, 1], "stance": [0.0, 0.0], "step_height": 0.6}
                     for patte_nom, *_ in pattes],
            "gaits": allures,
            "support": {"stiffness": 30, "damping": 11},
            "turn_rate": 0.5,
            "get_up": True,
            "balance": {"response": 10, "damping": 1, "max_torque": 20000, "fall_angle": 0.9},
        }},
        "seats": [{"name": "conducteur", "node": "siege", "role": "driver",
                   "exit_offsets": [[1.0, 0.0, 0.0], [-1.0, 0.0, 0.0]],
                   "controls": ["throttle", "brake", "steer"]}],
        "interaction": [{"node": "chassis", "action": "sit", "seat": "conducteur"}],
        "cameras": [{"name": "pilote", "kind": "cockpit"},
                    {"name": "dehors", "kind": "follow", "distance": distance, "height": 2.0}],
    }


def ecrire(nom, glb, contenu):
    MODELES.mkdir(parents=True, exist_ok=True)
    DEFINITIONS.mkdir(parents=True, exist_ok=True)
    (MODELES / f"{nom}.glb").write_bytes(glb)
    (DEFINITIONS / f"{nom}.json").write_text(json.dumps(contenu, indent=2, ensure_ascii=False) + "\n",
                                             encoding="utf-8", newline="\n")


#: Minecraft assoit le joueur 0,35 bloc au-dessus du point du siège (son décalage de monture, voir le mannequin
#: d'ADR-177) : le point est 0,35 sous le dessus du tronc, pour que ses hanches y soient. Sur le dessus même, il flottait
#: 0,35 bloc au-dessus des deux marcheurs (film du 2026-12-17).
DECALAGE_MONTURE = 0.35


def siege(demi_tronc, z):
    """Le point du siège : sur l'axe, à ``z``, 0,35 sous le dessus du tronc."""
    return (0.0, round(demi_tronc[1] - DECALAGE_MONTURE, 6), z)


def main():
    ecrire("quadruped", modele(0.8, (0.4, 0.15, 0.6), siege((0.4, 0.15, 0.6), 0.1), QUADRUPEDE),
           definition("quadruped", 200.0, QUADRUPEDE, [
               {"name": "marche", "max_speed": 1.0, "period": 1.0, "duty": 0.75, "lift": 0.15,
                "phase": {"av_g": 0.0, "av_d": 0.5, "ar_g": 0.75, "ar_d": 0.25}},
               {"name": "trot", "max_speed": 2.5, "period": 0.6, "duty": 0.5, "lift": 0.15,
                "phase": {"av_g": 0.0, "av_d": 0.5, "ar_g": 0.5, "ar_d": 0.0}},
           ], 5.0))
    ecrire("biped", modele(0.9, (0.25, 0.25, 0.18), siege((0.25, 0.25, 0.18), 0.0), BIPEDE),
           definition("biped", 80.0, BIPEDE, [
               {"name": "marche", "max_speed": 0.8, "period": 0.8, "duty": 0.6, "lift": 0.1,
                "phase": {"g": 0.0, "d": 0.5}},
           ], 4.0))


if __name__ == "__main__":
    main()

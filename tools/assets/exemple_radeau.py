"""Génère l'exemple créateur de la coque déclarée (ADR-213, tranche 2) : ``axion:example/raft``.

Un radeau : un pont de planches posé sur deux flotteurs écartés, à bâbord et à tribord. Ses flotteurs déclarés (bloc
``water``) portent seuls dans l'eau : le pont, mince, ne compte pas. Leur écart fait la forme qui redresse : posé de
travers, il revient à plat. Sa traînée dans l'eau se déclare par axe — il dérive peu de côté et glisse en avant —, et
son amortissement le pose.

Le modèle est un GLB : un seul corps, le node racine ``radeau``, ses vues, son collider ``auto_box``, et deux nodes vides,
``flotteur_babord`` et ``flotteur_tribord``, au centre de chaque flotteur. Le script n'utilise que la bibliothèque
standard et ne tire aucun hasard : deux exécutions écrivent les mêmes octets. Usage, depuis la racine du dépôt :

    python tools/assets/exemple_radeau.py
"""

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import exemple_luge as luge  # noqa: E402  (le GLB à nodes vides et matériaux)
import exemple_reducteur as base  # noqa: E402  (les boîtes)

RACINE = Path(__file__).resolve().parents[2]
MODELE = RACINE / "content/examples/axion/models/example/raft.glb"
DEFINITION = RACINE / "content/examples/axion/definitions/example/raft.json"

# Couleurs : planches claires, flotteurs sombres, poteau rouge qui montre l'assiette.
MATERIAUX = [
    ("planches", [0.72, 0.55, 0.33, 1.0], 0.0, 0.8, None),
    ("flotteurs", [0.16, 0.18, 0.2, 1.0], 0.2, 0.6, None),
    ("poteau", [0.75, 0.1, 0.08, 1.0], 0.0, 0.5, None),
]

# Les flotteurs : 0,6 × 0,5 × 2,4 m, centrés à 1,2 m de l'axe, à mi-hauteur de leur boîte.
FLOTTEUR = (0.6, 0.5, 2.4)
ECART = 1.2
HAUTEUR_FLOTTEUR = 0.25


class Radeau(luge.Luge):
    """Le GLB du radeau."""

    materiaux = MATERIAUX
    generateur = "AXION tools/assets/exemple_radeau.py"


def modele():
    glb = Radeau()
    boite = base.boite
    demi = [cote / 2 for cote in FLOTTEUR]
    planches = boite(0.0, 0.55, 0.0, 1.6, 0.05, 1.1)
    flotteurs = (boite(-ECART, HAUTEUR_FLOTTEUR, 0.0, demi[0], demi[1], demi[2])
                 + boite(ECART, HAUTEUR_FLOTTEUR, 0.0, demi[0], demi[1], demi[2]))
    poteau = boite(0.0, 1.1, 0.0, 0.05, 0.5, 0.05)
    collider = boite(0.0, 0.3, 0.0, 1.6, 0.3, 1.2)

    enfants = [
        glb.node("radeau_planches", mesh=glb.maillage("radeau_planches", planches, 0)),
        glb.node("radeau_flotteurs", mesh=glb.maillage("radeau_flotteurs", flotteurs, 1)),
        glb.node("radeau_poteau", mesh=glb.maillage("radeau_poteau", poteau, 2)),
        glb.node("radeau_collider", mesh=glb.maillage("radeau_collider", collider, 0),
                 extras={"axion": {"role": "collider", "shape": "auto_box"}}),
        glb.node("flotteur_babord", translation=(-ECART, HAUTEUR_FLOTTEUR, 0.0)),
        glb.node("flotteur_tribord", translation=(ECART, HAUTEUR_FLOTTEUR, 0.0)),
    ]
    racine = glb.node("radeau", translation=(0.0, 0.0, 0.0), enfants=enfants)
    return glb.octets([glb.ordonner(racine)])


def definition():
    return {
        "schema": 18,
        "asset": "axion:models/example/raft.glb",
        "kind": "rigid_object",
        "physics": {"mass": 400.0, "center_of_mass": [0.0, 0.3, 0.0], "collision_group": "assembly",
                    "collides_with": ["world", "assembly", "entity_proxy", "debris"]},
        "parts": [{"name": "radeau", "root_node": "radeau", "material": "axion:wood", "health": 300.0,
                   "structural_capacity": 20000.0, "mass": 400.0, "flags": ["structural"]}],
        "water": {
            "floats": [
                {"node": "flotteur_babord", "size": list(FLOTTEUR)},
                {"node": "flotteur_tribord", "size": list(FLOTTEUR)},
            ],
            "drag": {"side": 3.0, "vertical": 4.0, "forward": 0.5},
            "damping": 0.8,
        },
    }


def main():
    MODELE.parent.mkdir(parents=True, exist_ok=True)
    MODELE.write_bytes(modele())
    DEFINITION.write_text(json.dumps(definition(), indent=2, ensure_ascii=False) + "\n", encoding="utf-8",
                          newline="\n")


if __name__ == "__main__":
    main()

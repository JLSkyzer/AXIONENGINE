"""Génère l'exemple créateur du véhicule sans roue (ADR-204, tranche 2) : ``axion:example/jet_sled``.

Une luge à réaction : une coque basse sur deux patins, un siège, une tuyère à l'arrière qui pousse vers l'avant (−Z, l'avant
du 6.5) et un petit propulseur de lacet, à l'arrière lui aussi, qui pousse de côté. La tuyère suit l'accélérateur moins
le frein du conducteur : freiner, c'est la poussée inverse. Le propulseur de lacet est lié à la source ``vehicle.steer`` :
la direction pousse l'arrière de côté et la luge tourne. Sa flamme, un node enfant de la tuyère, sort et s'allume avec
``thruster.tuyere.ratio``.

Le modèle est un GLB : un seul corps, le node racine ``chassis``, ses vues, son collider ``auto_box``, et des nodes vides
pour le siège et les propulseurs. Le script n'utilise que la bibliothèque standard et ne tire aucun hasard : deux
exécutions écrivent les mêmes octets. Usage, depuis la racine du dépôt :

    python tools/assets/exemple_luge.py
"""

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import exemple_reducteur as base  # noqa: E402  (le GLB et les boîtes, partagés)

RACINE = Path(__file__).resolve().parents[2]
MODELE = RACINE / "content/examples/axion/models/example/jet_sled.glb"
DEFINITION = RACINE / "content/examples/axion/definitions/example/jet_sled.json"

# Couleurs : coque rouge, patins d'acier, tuyère sombre, flamme orange qui s'allume.
MATERIAUX = [
    ("coque", [0.72, 0.1, 0.08, 1.0], 0.1, 0.5, None),
    ("acier", [0.55, 0.57, 0.6, 1.0], 0.9, 0.3, None),
    ("tuyere", [0.12, 0.12, 0.13, 1.0], 0.7, 0.6, None),
    ("flamme", [1.0, 0.55, 0.12, 1.0], 0.0, 1.0, [1.0, 0.6, 0.15]),
]

# La tuyère, au milieu de l'arrière ; le propulseur de lacet juste devant elle, à hauteur des patins.
TUYERE = (0.0, 0.42, 1.18)
LACET = (0.0, 0.22, 1.0)
SIEGE = (0.0, 0.5, 0.2)


class Luge(base.Glb):
    """Le GLB de la luge : des nodes vides en plus des maillages."""

    #: Les matériaux du modèle et le script qui le génère, qu'un autre exemple remplace.
    materiaux = MATERIAUX
    generateur = "AXION tools/assets/exemple_luge.py"

    def node(self, nom, translation=None, mesh=None, enfants=None, extras=None):
        noeud = {"name": nom}
        if translation is not None:
            noeud["translation"] = list(translation)
        if mesh is not None:
            noeud["mesh"] = mesh
        if enfants:
            noeud["children"] = enfants
        if extras is not None:
            noeud["extras"] = extras
        self.noeuds.append(noeud)
        return len(self.noeuds) - 1

    def ordonner(self, racine):
        """Range les nodes en largeur depuis ``racine`` : chaque parent précède ses enfants, comme le compilateur
        d'assets le lit."""
        ordre = [racine]
        for rang in ordre:
            ordre.extend(self.noeuds[rang].get("children", []))
        nouveau = {ancien: rang for rang, ancien in enumerate(ordre)}
        noeuds = []
        for ancien in ordre:
            noeud = dict(self.noeuds[ancien])
            if "children" in noeud:
                noeud["children"] = [nouveau[enfant] for enfant in noeud["children"]]
            noeuds.append(noeud)
        self.noeuds = noeuds
        return 0

    def octets(self, racines):
        donnees = super().octets(racines)
        # Les matériaux de la luge, et l'émission de la flamme : le canal emissive des pistes la module.
        longueur = int.from_bytes(donnees[12:16], "little")
        document = json.loads(donnees[20:20 + longueur])
        document["asset"]["generator"] = self.generateur
        materiaux = []
        for nom, couleur, metal, rugosite, emission in self.materiaux:
            materiau = {"name": nom, "pbrMetallicRoughness": {
                "baseColorFactor": couleur, "metallicFactor": metal, "roughnessFactor": rugosite}}
            if emission is not None:
                materiau["emissiveFactor"] = emission
            materiaux.append(materiau)
        document["materials"] = materiaux
        texte = json.dumps(document, separators=(",", ":")).encode("utf-8")
        texte += b" " * (-len(texte) % 4)
        binaire = donnees[20 + longueur + 8:]
        total = 12 + 8 + len(texte) + 8 + len(binaire)
        return (base.struct.pack("<4sII", b"glTF", 2, total)
                + base.struct.pack("<I4s", len(texte), b"JSON") + texte
                + base.struct.pack("<I4s", len(binaire), b"BIN\x00") + binaire)


def modele():
    glb = Luge()
    boite = base.boite
    coque = (boite(0.0, 0.32, 0.05, 0.45, 0.1, 1.05)
             + boite(0.0, 0.5, 0.75, 0.42, 0.08, 0.3)
             + boite(0.0, 0.62, -0.75, 0.38, 0.06, 0.25))
    patins = (boite(-0.38, 0.06, 0.0, 0.04, 0.06, 1.2) + boite(0.38, 0.06, 0.0, 0.04, 0.06, 1.2)
              + boite(-0.38, 0.17, -0.6, 0.03, 0.06, 0.03) + boite(0.38, 0.17, -0.6, 0.03, 0.06, 0.03)
              + boite(-0.38, 0.17, 0.6, 0.03, 0.06, 0.03) + boite(0.38, 0.17, 0.6, 0.03, 0.06, 0.03))
    tuyere = boite(0.0, 0.0, 0.0, 0.14, 0.14, 0.12)
    # La flamme naît dans la tuyère (son arrière est à z = 0,12) : sortie de toute sa course, elle y touche encore.
    flamme = boite(0.0, 0.0, 0.25, 0.09, 0.09, 0.3) + boite(0.0, 0.0, 0.62, 0.05, 0.05, 0.08)
    lacet = boite(0.0, 0.0, 0.0, 0.08, 0.05, 0.05)
    collider = boite(0.0, 0.25, 0.0, 0.45, 0.25, 1.2)

    enfants = [
        glb.node("chassis_coque", mesh=glb.maillage("chassis_coque", coque, 0)),
        glb.node("chassis_patins", mesh=glb.maillage("chassis_patins", patins, 1)),
        glb.node("chassis_collider", mesh=glb.maillage("chassis_collider", collider, 0),
                 extras={"axion": {"role": "collider", "shape": "auto_box"}}),
        glb.node("siege", translation=SIEGE),
    ]
    flamme_node = glb.node("flamme", mesh=glb.maillage("flamme", flamme, 3))
    vue_tuyere = glb.node("tuyere_vue", mesh=glb.maillage("tuyere_vue", tuyere, 2))
    enfants.append(glb.node("tuyere", translation=TUYERE, enfants=[vue_tuyere, flamme_node]))
    vue_lacet = glb.node("lacet_vue", mesh=glb.maillage("lacet_vue", lacet, 2))
    enfants.append(glb.node("lacet", translation=LACET, enfants=[vue_lacet]))
    racine = glb.node("chassis", translation=(0.0, 0.0, 0.0), enfants=enfants)
    return glb.octets([glb.ordonner(racine)])


def definition():
    return {
        "schema": 12,
        "asset": "axion:models/example/jet_sled.glb",
        "kind": "vehicle",
        "physics": {"mass": 160.0, "center_of_mass": [0.0, 0.25, 0.1], "linear_damping": 0.02,
                    "angular_damping": 1.5, "ccd": True, "collision_group": "assembly",
                    "collides_with": ["world", "assembly", "entity_proxy", "debris"]},
        "bodies": [{"name": "luge", "root_node": "chassis"}],
        "parts": [{"name": "coque", "root_node": "chassis", "material": "axion:ice", "health": 400.0,
                   "structural_capacity": 30000.0, "mass": 160.0, "flags": ["structural"]}],
        "energy": {"stores": [{"name": "kerosene", "capacity": 20.0, "unit_mass": 0.8}]},
        "aero": {"drag_coefficient": 0.8, "frontal_area": 0.6},
        "propulsion": {"thrusters": [
            {"name": "tuyere", "node": "tuyere", "drive": "direct", "axis": [0, 0, -1], "max_thrust": 700.0,
             "reverse": 0.5, "response": 0.4, "store": "kerosene", "consumption": [[0.0, 0.0], [1.0, 60.0]]},
            {"name": "lacet", "node": "lacet", "drive": "direct", "axis": [-1, 0, 0], "max_thrust": 120.0,
             "reverse": 1.0, "response": 0.2, "command": "vehicle.steer"},
        ]},
        "seats": [{"name": "pilote", "node": "siege", "role": "driver",
                   "exit_offsets": [[1.0, 0.0, 0.0], [-1.0, 0.0, 0.0]],
                   "controls": ["throttle", "brake", "steer"]}],
        "interaction": [{"node": "chassis", "action": "sit", "seat": "pilote"}],
        "procedural": [
            {"node": "flamme", "channel": "translation", "axis": "z", "source": "thruster.tuyere.ratio",
             "scale": 0.15},
            {"node": "flamme", "channel": "emissive", "source": "thruster.tuyere.ratio",
             "map": [[0.0, 0.0], [1.0, 1.0]]},
            {"node": "flamme", "channel": "visibility", "source": "thruster.tuyere.ratio",
             "map": [[0.0, 0.0], [0.02, 0.0], [0.03, 1.0], [1.0, 1.0]]},
        ],
        "cameras": [{"name": "pilote", "kind": "cockpit"},
                    {"name": "dehors", "kind": "follow", "distance": 6.0, "height": 2.0}],
        "dashboard": {"default": True, "gauges": [
            {"name": "poussee", "kind": "bar", "source": "thruster.tuyere.ratio", "min": 0, "max": 1,
             "label": "axion.example.jet_sled.poussee", "anchor": "bottom_left"},
            {"name": "kerosene", "kind": "bar", "source": "energy.kerosene.ratio", "min": 0, "max": 1,
             "label": "axion.example.jet_sled.kerosene", "anchor": "bottom_right"},
        ]},
    }


def main():
    MODELE.parent.mkdir(parents=True, exist_ok=True)
    MODELE.write_bytes(modele())
    DEFINITION.write_text(json.dumps(definition(), indent=2, ensure_ascii=False) + "\n", encoding="utf-8",
                          newline="\n")


if __name__ == "__main__":
    main()

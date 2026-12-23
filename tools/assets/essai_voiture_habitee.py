"""Génère le contenu d'essai d'une voiture sur rails où l'on se tient debout (ADR-218, ADR-222) : la voiture, et la voie à
aiguillage qu'elle parcourt.

    python tools/assets/essai_voiture_habitee.py

La **voiture** (``test/rails/voiture_habitee.gltf``) est la cabine de ``essai_habitacle.py`` — plancher, toit, parois,
porte coulissante que commande la variable ``porte`` — sur deux bogies d'un essieu, avec deux **boutons** à l'intérieur de
la paroi droite, devant la porte : un clic sur ``bouton_ouvrir`` met ``porte`` à 1, sur ``bouton_fermer`` à 0. Chaque bouton
a son collider : c'est lui que le regard rencontre. Le ``banc`` les nomme dans ses ``buttons`` : on les actionne assis ;
le ``strapontin`` n'en nomme aucun. La ``vigie``, sur le toit, en a deux à elle.

La **voie** (``test/rails/voie_aiguillage.glb``) est celle de ``essai_rails.py`` en plus longue : 14 blocs de tronc, dont 12
de lanceur, un aiguillage, la branche droite tout droit, la branche gauche en quart de cercle de rayon 10, puis 14 blocs de
frein.

Le script n'utilise que la bibliothèque standard et ne tire aucun hasard : deux exécutions écrivent les mêmes octets.
"""

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import essai_habitacle as habitacle  # noqa: E402
import essai_rails as rails  # noqa: E402

DEFINITIONS = habitacle.RACINE / "content/test/axion/definitions/test/rails"

RAYON = 10.0
POINTS = {
    "t0": ((0.0, 0.0), "z"),
    "t1": ((0.0, -12.0), "z"),
    "t2": ((0.0, -14.0), "z"),
    "d1": ((0.0, -38.0), "z"),
    "g1": ((-RAYON, -14.0 - RAYON), "x"),
    "g2": ((-RAYON - 14.0, -14.0 - RAYON), "x"),
}

# Le milieu d'un bouton, contre l'intérieur de la paroi droite, et ses demi-côtés.
BOUTON_X = habitacle.DEMI_LARGEUR - 0.04
BOUTON_Z = -1.2
BOUTON = (0.04, 0.08, 0.08)
# Les boutons du toit, devant la place du haut : l'œil de son occupant est hors de la boîte de la voiture.
TOIT = habitacle.HAUT + 2 * habitacle.EPAISSEUR
BOUTON_TOIT = (0.08, 0.08, 0.08)
ESSIEU = 1.2
SOUS_CAISSE = -0.3


def voiture():
    """La definition de la voiture : celle de la cabine, posée sur ses bogies, ses boutons liés à la porte."""
    cabine = habitacle.definition()
    cabine["asset"] = "axion:models/test/rails/voiture_habitee.gltf"
    cabine["kind"] = "vehicle"
    cabine["physics"] = {"mass": 700.0}
    cabine["vehicle"] = {"rail": {"bogies": [
        {"name": nom, "node": nom, "axles": [0.0], "height": 0.15, "retention": "captive", "end": "buffer"}
        for nom in ("bogie_avant", "bogie_arriere")]}}
    # Le banc actionne les deux boutons de la paroi sans se lever, la vigie ceux du toit ; le strapontin, liste vide, aucun.
    cabine["seats"][0]["buttons"] = ["bouton_ouvrir", "bouton_fermer"]
    cabine["seats"].append({"name": "strapontin", "node": "strapontin", "role": "passenger",
                            "exit_offsets": [[0.0, 0.0, 1.0]], "buttons": []})
    cabine["seats"].append({"name": "vigie", "node": "vigie", "role": "passenger", "exit_offsets": [[0.0, 0.0, 0.5]],
                            "buttons": ["toit_ouvrir", "toit_fermer"]})
    cabine["interaction"] = [
        {"node": "bouton_ouvrir", "action": "set_variable", "variable": "porte", "value": 1},
        {"node": "bouton_fermer", "action": "set_variable", "variable": "porte", "value": 0},
        {"node": "toit_ouvrir", "action": "set_variable", "variable": "porte", "value": 1},
        {"node": "toit_fermer", "action": "set_variable", "variable": "porte", "value": 0},
    ]
    return cabine


def voie():
    """La definition de la voie : un lanceur commandé, un aiguillage commandé, un frein au bout de la branche gauche."""
    return {
        "schema": 18,
        "asset": "axion:models/test/rails/voie_aiguillage.glb",
        "kind": "static",
        "variables": {"depart": {"type": "float", "default": 0}, "aiguille": {"type": "int", "default": 0}},
        "rail_tracks": [
            {"name": "tronc", "points": ["t0", "t1", "t2"], "sections": [
                {"name": "lanceur", "from": "t0", "to": "t1", "kind": "boost", "speed": 6, "force": 3000,
                 "command": "var.depart"}]},
            {"name": "droite", "points": ["t2", "d1"]},
            {"name": "gauche", "points": ["t2", "g1", "g2"], "sections": [
                {"name": "frein", "from": "g1", "to": "g2", "kind": "brake", "speed": 0, "force": 3000}]},
        ],
        "rail_switches": [{"name": "aiguille", "track": "tronc", "end": "end", "branches": ["droite", "gauche"],
                           "command": "var.aiguille"}],
    }


def main():
    modele = habitacle.gltf(
        pieces=[("bouton_ouvrir", (BOUTON_X, 1.3, BOUTON_Z), BOUTON), ("bouton_fermer", (BOUTON_X, 1.0, BOUTON_Z), BOUTON),
                ("toit_ouvrir", (0.3, TOIT + 0.08, -0.8), BOUTON_TOIT),
                ("toit_fermer", (-0.3, TOIT + 0.08, -0.8), BOUTON_TOIT)],
        reperes=[("bogie_avant", (0.0, SOUS_CAISSE, -ESSIEU)), ("bogie_arriere", (0.0, SOUS_CAISSE, ESSIEU)),
                 ("strapontin", (-0.55, habitacle.SOL, -1.2)), ("vigie", (0.0, TOIT, 0.6))],
        generateur="AXION tools/assets/essai_voiture_habitee.py")
    (rails.DOSSIER / "voiture_habitee.gltf").write_text(json.dumps(modele, indent=1) + "\n", encoding="utf-8",
                                                        newline="\n")
    (rails.DOSSIER / "voie_aiguillage.glb").write_bytes(
        rails.module(POINTS, RAYON, levier=(0.8, -13.6), socle=(-12.0, -19.0, 13.0, 19.5)))
    for nom, definition in (("voiture_habitee", voiture()), ("voie_aiguillage", voie())):
        (DEFINITIONS / f"{nom}.json").write_text(json.dumps(definition, indent=2, ensure_ascii=False) + "\n",
                                                 encoding="utf-8", newline="\n")


if __name__ == "__main__":
    main()

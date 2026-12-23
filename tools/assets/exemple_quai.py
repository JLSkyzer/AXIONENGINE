"""Génère l'exemple créateur des corps commandés qui portent (ADR-216, précision du 2026-12-23) : ``axion:example/loading_dock``.

Un quai de chargement fixe (``static``) dont trois corps bougent par des moteurs à servo (``motor.command.target``, CAP-77) et
emportent ce qui est posé dessus (CAP-14, CAP-78) :

- ``plateau`` : une plateforme de 3 × 3 blocs qui monte de 3 blocs le long d'une colonne, sur un joint ``prismatic`` ;
- ``rampe`` : une rampe à charnière horizontale, au bord du quai, du sol jusqu'à l'horizontale ;
- ``porte`` : un portillon à charnière verticale, avec un marchepied où l'on tient pendant qu'il tourne.

Chaque corps suit une variable entre 0 et 1, que deux boutons du pupitre posent (``set_variable``). Un node racine par corps, le
pivot d'un joint à l'origine de son node. Bibliothèque standard, aucun hasard : deux exécutions écrivent les mêmes octets.
Usage, depuis la racine du dépôt :

    python tools/assets/exemple_quai.py
"""

import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import exemple_reducteur as base  # noqa: E402  (les boîtes)
import exemples_commandes as commandes  # noqa: E402  (le GLB à plusieurs corps, les servos, l'écriture)

MATERIAUX = [
    ("beton", [0.55, 0.55, 0.53, 1.0], 0.0, 0.9, None),
    ("acier", [0.35, 0.38, 0.42, 1.0], 0.7, 0.45, None),
    ("plateau", [0.93, 0.68, 0.08, 1.0], 0.2, 0.55, None),
    ("rampe", [0.15, 0.4, 0.72, 1.0], 0.3, 0.5, None),
    ("porte", [0.75, 0.16, 0.12, 1.0], 0.2, 0.55, None),
    ("vert", [0.1, 0.65, 0.2, 1.0], 0.0, 0.5, None),
    ("rouge", [0.8, 0.1, 0.08, 1.0], 0.0, 0.5, None),
]
BETON, ACIER, PLATEAU, RAMPE, PORTE, VERT, ROUGE = range(7)

HAUTEUR_QUAI = 1.0
# La plateforme : son dessus est à 0,2 bloc du sol en bas, à 3,2 blocs en haut.
PIVOT_PLATEAU = (-4.0, 0.1, 0.0)
COURSE = 3.0
# La rampe : la charnière au bord du quai, 0,075 sous son dessus ; baissée de 0,28 rad, son bout est à 5 cm du sol.
PIVOT_RAMPE = (0.0, HAUTEUR_QUAI - 0.075, -1.55)
LONGUEUR_RAMPE = 2.9
RAMPE_BAISSEE = -0.28
# Le portillon : la charnière contre son poteau ; ouvert, il a tourné de 1,4 rad vers l'avant (−Z).
PIVOT_PORTE = (2.35, 0.1, 0.0)
PORTE_OUVERTE = 1.4

PUPITRE_Z = 2.75
# Les boutons du pupitre, de gauche à droite : la variable, la valeur, la place en x, la couleur.
BOUTONS = [
    ("plateau_haut", "plateau", 1, -1.25, VERT), ("plateau_bas", "plateau", 0, -0.75, ROUGE),
    ("rampe_haut", "rampe", 1, -0.25, VERT), ("rampe_bas", "rampe", 0, 0.25, ROUGE),
    ("porte_ouvre", "porte", 1, 0.75, VERT), ("porte_ferme", "porte", 0, 1.25, ROUGE),
]


def modele():
    glb = commandes.Commande()
    glb.materiaux = MATERIAUX
    boite = base.boite

    dalle = boite(0.0, HAUTEUR_QUAI / 2, 0.0, 1.5, HAUTEUR_QUAI / 2, 1.5)
    colonne = boite(-4.0, 2.0, 1.75, 0.3, 2.0, 0.15)
    poteau = boite(2.1, 1.25, 0.0, 0.12, 1.25, 0.12)
    pupitre = boite(0.0, 0.4, PUPITRE_Z, 1.55, 0.4, 0.3)
    boutons = []
    for nom, _, _, x, materiau in BOUTONS:
        boutons.append(glb.node(f"bouton_{nom}", translation=(x, 0.82, PUPITRE_Z), enfants=[
            glb.vue(f"bouton_{nom}_vue", boite(0.0, 0.0, 0.0, 0.14, 0.08, 0.16), materiau),
            glb.collider(f"bouton_{nom}_collider", boite(0.0, 0.0, 0.0, 0.18, 0.1, 0.2))]))
    quai = glb.node("quai", translation=(0.0, 0.0, 0.0), enfants=[
        glb.vue("quai_dalle", dalle, BETON),
        glb.vue("quai_acier", colonne + poteau + pupitre, ACIER),
        glb.collider("quai_collider_dalle", dalle),
        glb.collider("quai_collider_colonne", colonne),
        glb.collider("quai_collider_poteau", poteau),
        glb.collider("quai_collider_pupitre", pupitre),
    ] + boutons)

    planche = boite(0.0, 0.0, 0.0, 1.5, 0.1, 1.5)
    plateau = glb.node("plateau", translation=PIVOT_PLATEAU, enfants=[
        glb.vue("plateau_vue", planche, PLATEAU), glb.collider("plateau_collider", planche)])

    tablier = boite(0.0, 0.0, -LONGUEUR_RAMPE / 2, 1.2, 0.075, LONGUEUR_RAMPE / 2)
    rampe = glb.node("rampe", translation=PIVOT_RAMPE, enfants=[
        glb.vue("rampe_vue", tablier, RAMPE), glb.collider("rampe_collider", tablier)])

    # Le vantail part du pivot vers +x ; le marchepied le déborde de 1,4 bloc du côté qu'il quitte en s'ouvrant : le quai
    # est de l'autre. Une boîte de 0,9 bloc, qui reste droite pendant qu'il tourne, y tient sans toucher le vantail.
    vantail = boite(1.2, 1.15, 0.0, 1.15, 1.05, 0.06)
    marchepied = boite(1.5, 0.15, 0.76, 0.8, 0.05, 0.7)
    porte = glb.node("porte", translation=PIVOT_PORTE, enfants=[
        glb.vue("porte_vantail", vantail, PORTE), glb.vue("porte_marchepied", marchepied, ACIER),
        glb.collider("porte_collider_vantail", vantail), glb.collider("porte_collider_marchepied", marchepied)])
    return glb.octets(glb.ordonner_racines([quai, plateau, rampe, porte]))


def servo(max_force, raideur, amortissement, vitesse, variable, course, depart=0.0):
    """Un moteur à servo dont la cible va de ``depart`` à ``depart + course`` quand la variable va de 0 à 1."""
    source = {"source": f"var.{variable}", "scale": course}
    if depart:
        source["offset"] = depart
    return {"target": 0.0, "stiffness": raideur, "damping": amortissement, "max_force": max_force, "max_speed": vitesse,
            "command": {"target": source}}


def definition():
    def joint(nom, genre, axe, limites, moteur):
        return {"name": nom, "type": genre, "a": "quai", "b_node": nom, "anchor": [0, 0, 0], "axis": axe,
                "limits": limites, "motor": moteur}
    return {
        "schema": 18,
        "asset": "axion:models/example/loading_dock.glb",
        "kind": "static",
        "physics": {"collision_group": "assembly", "collides_with": commandes.COLLIDES_WITH},
        "bodies": [
            {"name": "quai", "root_node": "quai"},
            {"name": "plateau", "root_node": "plateau", "mass": 600.0},
            {"name": "rampe", "root_node": "rampe", "mass": 300.0},
            {"name": "porte", "root_node": "porte", "mass": 150.0},
        ],
        "joints": [
            joint("plateau", "prismatic", [0, 1, 0], [0.0, COURSE],
                  servo(60000, 400000, 40000, 1.0, "plateau", COURSE)),
            joint("rampe", "revolute", [1, 0, 0], [RAMPE_BAISSEE - 0.02, 0.05],
                  servo(60000, 400000, 60000, 0.25, "rampe", -RAMPE_BAISSEE, RAMPE_BAISSEE)),
            joint("porte", "revolute", [0, 1, 0], [-0.05, PORTE_OUVERTE + 0.05],
                  servo(20000, 60000, 15000, 0.7, "porte", PORTE_OUVERTE)),
        ],
        # La rampe part à l'horizontale, comme le modèle ; le plateau en bas et le portillon fermé.
        "variables": {
            "plateau": {"type": "float", "min": 0, "max": 1, "persist": True, "replicate": "all"},
            "rampe": {"type": "float", "min": 0, "max": 1, "default": 1, "persist": True, "replicate": "all"},
            "porte": {"type": "float", "min": 0, "max": 1, "persist": True, "replicate": "all"},
        },
        "interaction": [{"node": f"bouton_{nom}", "action": "set_variable", "variable": variable, "value": valeur}
                        for nom, variable, valeur, _, _ in BOUTONS],
    }


if __name__ == "__main__":
    commandes.ecrire("loading_dock", modele(), definition())

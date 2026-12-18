"""Génère les trois exemples créateur des joints commandés et de la surface mobile (ADR-216, clôture).

- ``axion:example/excavator`` : une pelleteuse à bras et à godet. Le conducteur mène la flèche, le balancier et le godet
  par trois axes de son siège (ADR-208) ; chaque axe écrit une variable, et la variable est la consigne du moteur à
  servo du joint (``motor.command.target``, CAP-77). Rien n'est creusé : les colliders du bras ne touchent pas le monde
  hors du sol.
- ``axion:example/ferris_wheel`` : une grande roue, quatre nacelles pendues à sa jante par des joints libres. Un siège
  d'opérateur, sur le côté, mène la variable ``marche`` par une manette ; la variable est la vitesse du moteur de la roue
  (``motor.command.speed``) : la roue démarre, s'arrête, et un moteur arrêté tient sa position (ADR-216, Q1).
- ``axion:example/conveyor`` : un convoyeur de huit blocs. Sa bande est une surface mobile (CAP-78) dont la commande est
  la variable ``marche`` ; trois boutons à poser la variable à 1, 0 ou −1. Les deux tambours tournent avec la distance
  que la bande a parcourue (``surface.bande.travel``).

Chaque modèle est un GLB : un node racine par corps, à sa pose de repos au monde (l'avant est −Z, §6.5), avec ses vues et
ses colliders ``auto_box`` en enfants ; le pivot d'un joint est l'origine de son node, ``anchor`` vaut donc ``[0, 0, 0]``.
Le script n'utilise que la bibliothèque standard et ne tire aucun hasard : deux exécutions écrivent les mêmes octets.
Usage, depuis la racine du dépôt :

    python tools/assets/exemples_commandes.py
"""

import json
import math
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import exemple_luge as luge  # noqa: E402  (les nodes vides et les matériaux, partagés)
import exemple_reducteur as base  # noqa: E402  (les boîtes et les prismes)

RACINE = Path(__file__).resolve().parents[2]
MODELES = RACINE / "content/examples/axion/models/example"
DEFINITIONS = RACINE / "content/examples/axion/definitions/example"


def moins(a, b):
    return tuple(x - y for x, y in zip(a, b))


def croix(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def unitaire(v):
    n = math.sqrt(sum(x * x for x in v))
    return tuple(x / n for x in v)


def barre(p0, p1, demi_u, demi_v, repere=(0.0, 0.0, 1.0)):
    """Les triangles d'une barre de section ``2·demi_u × 2·demi_v`` d'axe ``p0 → p1``.

    ``u`` est la direction de ``repere`` ramenée perpendiculaire à l'axe ; si ``repere`` est parallèle à l'axe, ``v`` y
    supplée. Chaque face est orientée vers l'extérieur de la barre.
    """
    axe = unitaire(moins(p1, p0))
    u = croix(axe, repere)
    if sum(x * x for x in u) < 1e-9:
        u = croix(axe, (1.0, 0.0, 0.0))
    u = unitaire(u)
    v = unitaire(croix(axe, u))
    centre = tuple((a + b) / 2 for a, b in zip(p0, p1))
    coins = {}
    for fin, p in ((0, p0), (1, p1)):
        for su in (-1, 1):
            for sv in (-1, 1):
                coins[(fin, su, sv)] = tuple(p[k] + su * demi_u * u[k] + sv * demi_v * v[k] for k in range(3))
    faces = [
        [(0, -1, -1), (0, 1, -1), (0, 1, 1), (0, -1, 1)],
        [(1, -1, -1), (1, 1, -1), (1, 1, 1), (1, -1, 1)],
        [(0, -1, -1), (1, -1, -1), (1, 1, -1), (0, 1, -1)],
        [(0, -1, 1), (1, -1, 1), (1, 1, 1), (0, 1, 1)],
        [(0, -1, -1), (1, -1, -1), (1, -1, 1), (0, -1, 1)],
        [(0, 1, -1), (1, 1, -1), (1, 1, 1), (0, 1, 1)],
    ]
    triangles = []
    for face in faces:
        a, b, c, d = (coins[cle] for cle in face)
        normale = unitaire(croix(moins(b, a), moins(c, a)))
        milieu = tuple(sum(p[k] for p in (a, b, c, d)) / 4 for k in range(3))
        if sum((milieu[k] - centre[k]) * normale[k] for k in range(3)) < 0:
            b, d = d, b
            normale = tuple(-x for x in normale)
        triangles.append((a, b, c, normale))
        triangles.append((a, c, d, normale))
    return triangles


def tambour_x(rayon, demi_longueur, cotes=12):
    """Un cylindre d'axe x, centré sur l'origine : le prisme de ``base`` (axe z) tourné d'une permutation circulaire."""
    contour = [(rayon * math.cos(2 * math.pi * i / cotes), rayon * math.sin(2 * math.pi * i / cotes))
               for i in range(cotes)]
    triangles = []
    for a, b, c, n in base.prisme(contour, -demi_longueur, demi_longueur):
        triangles.append(tuple((p[2], p[0], p[1]) for p in (a, b, c)) + ((n[2], n[0], n[1]),))
    return triangles


class Commande(luge.Luge):
    """Un GLB à plusieurs corps : un node racine par corps."""

    generateur = "AXION tools/assets/exemples_commandes.py"

    def ordonner_racines(self, racines):
        """Range les nodes en largeur depuis ``racines`` : chaque parent précède ses enfants, comme le compilateur
        d'assets le lit. Rend le rang de chaque racine, dans l'ordre donné."""
        ordre = list(racines)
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
        return [nouveau[racine] for racine in racines]

    def vue(self, nom, triangles, materiau, translation=None, enfants=None):
        return self.node(nom, translation=translation, mesh=self.maillage(nom, triangles, materiau), enfants=enfants)

    def collider(self, nom, triangles, materiau=0, translation=None):
        return self.node(nom, translation=translation, mesh=self.maillage(nom, triangles, materiau),
                         extras={"axion": {"role": "collider", "shape": "auto_box"}})


def ecrire(nom, glb_octets, definition):
    MODELES.mkdir(parents=True, exist_ok=True)
    DEFINITIONS.mkdir(parents=True, exist_ok=True)
    (MODELES / f"{nom}.glb").write_bytes(glb_octets)
    (DEFINITIONS / f"{nom}.json").write_text(json.dumps(definition, indent=2, ensure_ascii=False) + "\n",
                                             encoding="utf-8", newline="\n")


COLLIDES_WITH = ["world", "assembly", "entity_proxy", "debris"]

# ---------------------------------------------------------------------------------------------------------------------
# La pelleteuse
# ---------------------------------------------------------------------------------------------------------------------

# Jaune de chantier, acier sombre des chenilles, bleu du siège, gris du vérin, orange de la dent.
MATERIAUX_PELLE = [
    ("jaune", [0.92, 0.7, 0.05, 1.0], 0.2, 0.55, None),
    ("chenille", [0.12, 0.12, 0.13, 1.0], 0.5, 0.7, None),
    ("siege", [0.08, 0.18, 0.45, 1.0], 0.0, 0.8, None),
    ("acier", [0.55, 0.57, 0.6, 1.0], 0.9, 0.3, None),
]
JAUNE, CHENILLE, SIEGE_BLEU, ACIER = range(4)

# Les trois pivots, au monde, à la pose de repos : la flèche part à l'horizontale vers l'avant, le balancier pend à son
# bout, le godet est au pied du balancier, ouvert vers l'avant. Le sol est à y = 0.
PIVOT_FLECHE = (0.0, 2.1, -0.6)
LONGUEUR_FLECHE = 2.3
PIVOT_BALANCIER = (0.0, 2.1, -0.6 - LONGUEUR_FLECHE)
LONGUEUR_BALANCIER = 1.2
PIVOT_GODET = (0.0, 2.1 - LONGUEUR_BALANCIER, PIVOT_BALANCIER[2])
SIEGE_PELLE = (0.0, 0.95, 0.15)

# Les bornes des trois joints, en radians, et celles des variables qui les commandent : la variable est la consigne.
LIMITES_FLECHE = (-0.1, 0.9)
LIMITES_BALANCIER = (-0.8, 0.9)
LIMITES_GODET = (-0.6, 1.0)


def pelleteuse_modele():
    glb = Commande()
    glb.materiaux = MATERIAUX_PELLE
    boite = base.boite

    # Le châssis : deux chenilles, le plateau, le capot moteur derrière, le mât où pivote la flèche, la cabine ouverte.
    chenilles = boite(-0.8, 0.3, 0.0, 0.3, 0.3, 1.25) + boite(0.8, 0.3, 0.0, 0.3, 0.3, 1.25)
    plateau = boite(0.0, 0.72, 0.1, 1.0, 0.12, 1.05) + boite(0.0, 1.15, 0.8, 0.7, 0.3, 0.35)
    mat = boite(0.0, 1.45, PIVOT_FLECHE[2], 0.3, 0.65, 0.3)
    cabine = (boite(-0.55, 1.65, 0.5, 0.04, 0.85, 0.04) + boite(0.55, 1.65, 0.5, 0.04, 0.85, 0.04)
              + boite(-0.55, 1.65, -0.2, 0.04, 0.85, 0.04) + boite(0.55, 1.65, -0.2, 0.04, 0.85, 0.04)
              + boite(0.0, 2.55, 0.15, 0.65, 0.04, 0.75))
    siege = boite(0.0, 0.92, 0.2, 0.25, 0.06, 0.25) + boite(0.0, 1.3, 0.42, 0.25, 0.32, 0.04)
    enfants = [
        glb.vue("excavatrice_chenilles", chenilles, CHENILLE),
        glb.vue("excavatrice_plateau", plateau + mat + cabine, JAUNE),
        glb.vue("excavatrice_siege", siege, SIEGE_BLEU),
        glb.collider("excavatrice_collider_bas", boite(0.0, 0.5, 0.0, 1.1, 0.5, 1.25)),
        glb.collider("excavatrice_collider_mat", mat),
        glb.node("siege", translation=SIEGE_PELLE),
    ]
    chassis = glb.node("excavatrice", translation=(0.0, 0.0, 0.0), enfants=enfants)

    # La flèche : du pivot vers l'avant, à l'horizontale ; le vérin la double, en acier.
    fleche_vue = boite(0.0, 0.0, -LONGUEUR_FLECHE / 2, 0.14, 0.18, LONGUEUR_FLECHE / 2)
    verin = barre((0.0, -0.45, -0.3), (0.0, 0.0, -1.3), 0.05, 0.05)
    fleche = glb.node("fleche", translation=PIVOT_FLECHE, enfants=[
        glb.vue("fleche_vue", fleche_vue, JAUNE), glb.vue("fleche_verin", verin, ACIER),
        glb.collider("fleche_collider", fleche_vue)])

    # Le balancier : du pivot vers le bas.
    balancier_vue = boite(0.0, -LONGUEUR_BALANCIER / 2, 0.0, 0.1, LONGUEUR_BALANCIER / 2, 0.12)
    balancier = glb.node("balancier", translation=PIVOT_BALANCIER, enfants=[
        glb.vue("balancier_vue", balancier_vue, JAUNE), glb.collider("balancier_collider", balancier_vue)])

    # Le godet : une cuve ouverte vers le haut, du pivot vers l'avant, et sa rangée de dents.
    cuve = (boite(0.0, -0.42, -0.45, 0.4, 0.03, 0.45) + boite(-0.38, -0.15, -0.45, 0.03, 0.3, 0.45)
            + boite(0.38, -0.15, -0.45, 0.03, 0.3, 0.45) + boite(0.0, -0.15, -0.03, 0.4, 0.3, 0.03))
    dents = boite(-0.3, -0.45, -0.92, 0.04, 0.05, 0.05) + boite(0.0, -0.45, -0.92, 0.04, 0.05, 0.05) \
        + boite(0.3, -0.45, -0.92, 0.04, 0.05, 0.05)
    godet = glb.node("godet", translation=PIVOT_GODET, enfants=[
        glb.vue("godet_cuve", cuve, JAUNE), glb.vue("godet_dents", dents, ACIER),
        glb.collider("godet_collider", boite(0.0, -0.15, -0.45, 0.4, 0.3, 0.45))])
    return glb.octets(glb.ordonner_racines([chassis, fleche, balancier, godet]))


def servo(max_force, rigidite, amortissement, vitesse, variable, limites):
    """Un moteur à servo commandable : sa cible suit la variable, à la vitesse que ``max_speed`` borne."""
    return {"target": 0.0, "stiffness": rigidite, "damping": amortissement, "max_force": max_force,
            "max_speed": vitesse, "command": {"target": {"source": f"var.{variable}"}}}


def pelleteuse_definition():
    axe = [1, 0, 0]
    return {
        "schema": 18,
        "asset": "axion:models/example/excavator.glb",
        "kind": "vehicle",
        "physics": {"collision_group": "assembly", "collides_with": COLLIDES_WITH},
        "bodies": [
            {"name": "chassis", "root_node": "excavatrice", "mass": 3000.0},
            {"name": "fleche", "root_node": "fleche", "mass": 300.0},
            {"name": "balancier", "root_node": "balancier", "mass": 200.0},
            {"name": "godet", "root_node": "godet", "mass": 150.0},
        ],
        "joints": [
            {"name": "fleche", "type": "revolute", "a": "chassis", "b_node": "fleche", "anchor": [0, 0, 0],
             "axis": axe, "limits": list(LIMITES_FLECHE),
             "motor": servo(40000, 300000, 60000, 0.6, "fleche", LIMITES_FLECHE)},
            {"name": "balancier", "type": "revolute", "a": "fleche", "b_node": "balancier", "anchor": [0, 0, 0],
             "axis": axe, "limits": list(LIMITES_BALANCIER),
             "motor": servo(20000, 120000, 25000, 0.8, "balancier", LIMITES_BALANCIER)},
            {"name": "godet", "type": "revolute", "a": "balancier", "b_node": "godet", "anchor": [0, 0, 0],
             "axis": axe, "limits": list(LIMITES_GODET),
             "motor": servo(8000, 40000, 8000, 1.2, "godet", LIMITES_GODET)},
        ],
        # Chaque variable a les bornes de son joint : la manette ne va pas plus loin que le bras.
        "variables": {
            "fleche": {"type": "float", "min": LIMITES_FLECHE[0], "max": LIMITES_FLECHE[1], "persist": True,
                       "write": "seat"},
            "balancier": {"type": "float", "min": LIMITES_BALANCIER[0], "max": LIMITES_BALANCIER[1],
                          "persist": True, "write": "seat"},
            "godet": {"type": "float", "min": LIMITES_GODET[0], "max": LIMITES_GODET[1], "persist": True,
                      "write": "seat"},
        },
        "seats": [{"name": "conducteur", "node": "siege", "role": "driver",
                   "exit_offsets": [[-1.6, 0.0, 0.2], [1.6, 0.0, 0.2]],
                   "axes": [
                       {"name": "fleche", "variable": "fleche", "mode": "progressive", "rate": 0.5, "up": 1,
                        "down": 2, "label": "axion.example.excavator.fleche"},
                       {"name": "balancier", "variable": "balancier", "mode": "progressive", "rate": 0.6, "up": 3,
                        "down": 4, "label": "axion.example.excavator.balancier"},
                       {"name": "godet", "variable": "godet", "mode": "progressive", "rate": 0.8, "up": 5,
                        "down": 6, "label": "axion.example.excavator.godet"},
                   ]}],
        "interaction": [{"node": "excavatrice", "action": "sit", "seat": "conducteur"}],
        "dashboard": {"default": False, "seats": ["conducteur"], "gauges": [
            {"name": "fleche", "kind": "bar", "source": "joint.fleche.position", "min": LIMITES_FLECHE[0],
             "max": LIMITES_FLECHE[1], "label": "axion.example.excavator.fleche", "anchor": "bottom_left"},
            {"name": "balancier", "kind": "bar", "source": "joint.balancier.position", "min": LIMITES_BALANCIER[0],
             "max": LIMITES_BALANCIER[1], "label": "axion.example.excavator.balancier", "anchor": "bottom"},
            {"name": "godet", "kind": "bar", "source": "joint.godet.position", "min": LIMITES_GODET[0],
             "max": LIMITES_GODET[1], "label": "axion.example.excavator.godet", "anchor": "bottom_right"},
        ]},
    }


# ---------------------------------------------------------------------------------------------------------------------
# La grande roue
# ---------------------------------------------------------------------------------------------------------------------

MATERIAUX_ROUE = [
    ("socle", [0.2, 0.21, 0.24, 1.0], 0.6, 0.55, None),
    ("armature", [0.78, 0.78, 0.8, 1.0], 0.7, 0.4, None),
    ("jante", [0.85, 0.12, 0.1, 1.0], 0.3, 0.5, None),
    ("nacelle", [0.1, 0.38, 0.75, 1.0], 0.1, 0.6, None),
    ("banc", [0.9, 0.8, 0.5, 1.0], 0.0, 0.8, None),
    ("poste", [0.95, 0.75, 0.05, 1.0], 0.2, 0.55, None),
]
SOCLE, ARMATURE, JANTE, NACELLE, BANC, POSTE = range(6)

AXE_ROUE = (0.0, 4.6, 0.0)
RAYON = 3.2
SEGMENTS = 16
RAIDEURS = 8
# Quatre nacelles aux quatre points cardinaux de la jante : est, haut, ouest, bas (à l'arrêt).
NACELLES = [("est", 0.0), ("haut", 90.0), ("ouest", 180.0), ("bas", 270.0)]
SIEGE_OPERATEUR = (3.5, 0.95, 1.9)


def sur_jante(degres, rayon=RAYON):
    """Un point du plan de la roue (z = 0), au monde, à l'angle ``degres`` depuis l'est."""
    a = math.radians(degres)
    return (AXE_ROUE[0] + rayon * math.cos(a), AXE_ROUE[1] + rayon * math.sin(a), 0.0)


def grande_roue_modele():
    glb = Commande()
    glb.materiaux = MATERIAUX_ROUE
    boite = base.boite

    # Le socle : une dalle, deux chevalets en A de part et d'autre de la roue, leurs paliers, le poste de l'opérateur.
    dalle = boite(0.0, 0.1, 0.0, 2.8, 0.1, 1.6)
    chevalets = []
    paliers = []
    for z in (-0.85, 0.85):
        for x in (-2.5, 2.5):
            chevalets += barre((x, 0.2, z), (AXE_ROUE[0], AXE_ROUE[1], z), 0.09, 0.09)
        paliers += boite(0.0, AXE_ROUE[1], z, 0.22, 0.22, 0.1)
    poste = boite(3.5, 0.5, 1.4, 0.55, 0.5, 0.25)
    assise = (boite(SIEGE_OPERATEUR[0], SIEGE_OPERATEUR[1] - 0.1, SIEGE_OPERATEUR[2], 0.25, 0.05, 0.25)
              + boite(SIEGE_OPERATEUR[0], SIEGE_OPERATEUR[1] + 0.2, SIEGE_OPERATEUR[2] + 0.24, 0.25, 0.25, 0.03)
              + boite(SIEGE_OPERATEUR[0], 0.4, SIEGE_OPERATEUR[2], 0.05, 0.4, 0.05))
    manette = boite(3.15, 1.12, 1.4, 0.04, 0.12, 0.04)
    socle = glb.node("socle", translation=(0.0, 0.0, 0.0), enfants=[
        glb.vue("socle_dalle", dalle + poste, SOCLE),
        glb.vue("socle_chevalets", chevalets + paliers, ARMATURE),
        glb.vue("socle_siege", assise + manette, POSTE),
        glb.collider("socle_collider", dalle),
        glb.collider("socle_collider_poste", poste),
        glb.node("siege_operateur", translation=SIEGE_OPERATEUR),
    ])

    # La roue : un moyeu sur l'axe, des rayons, une jante en seize segments. Le moyeu seul porte un collider.
    rel = lambda p: tuple(p[k] - AXE_ROUE[k] for k in range(3))  # noqa: E731
    jante = []
    for i in range(SEGMENTS):
        jante += barre(rel(sur_jante(360.0 * i / SEGMENTS)), rel(sur_jante(360.0 * (i + 1) / SEGMENTS)), 0.07, 0.08,
                       repere=(1.0, 0.0, 0.0))
    rayons = []
    for i in range(RAIDEURS):
        rayons += barre((0.0, 0.0, 0.0), rel(sur_jante(360.0 * i / RAIDEURS)), 0.04, 0.05, repere=(0.0, 0.0, 1.0))
    moyeu = boite(0.0, 0.0, 0.0, 0.3, 0.3, 0.9)
    # L'inertie d'un corps vient de ses colliders : un moyeu seul donnerait à la roue celle d'un petit cylindre, que
    # quatre nacelles pendues à 3,2 m feraient vibrer (le solveur ne tient pas ce rapport). Huit blocs sur la jante
    # lui rendent son inertie, de l'ordre de m·R².
    blocs_jante = [glb.collider(f"roue_collider_jante_{i}",
                                boite(*rel(sur_jante(360.0 * i / RAIDEURS)), 0.2, 0.2, 0.15))
                   for i in range(RAIDEURS)]
    roue = glb.node("roue", translation=AXE_ROUE, enfants=[
        glb.vue("roue_jante", jante, JANTE),
        glb.vue("roue_rayons", rayons, ARMATURE),
        glb.vue("roue_moyeu", moyeu, ARMATURE),
        glb.collider("roue_collider", boite(0.0, 0.0, 0.0, 0.15, 0.15, 0.2)),
    ] + blocs_jante)

    # Les nacelles, pendues à leur pivot par la tige : le node racine est le pivot, la cabine pend dessous.
    nacelles = []
    for nom, degres in NACELLES:
        tige = boite(0.0, -0.1, 0.0, 0.03, 0.1, 0.03)
        plancher = boite(0.0, -0.95, 0.0, 0.58, 0.04, 0.5)
        parois = (boite(-0.56, -0.62, 0.0, 0.03, 0.3, 0.5) + boite(0.56, -0.62, 0.0, 0.03, 0.3, 0.5)
                  + boite(0.0, -0.62, -0.48, 0.56, 0.3, 0.03) + boite(0.0, -0.62, 0.48, 0.56, 0.3, 0.03))
        toit = boite(0.0, -0.18, 0.0, 0.62, 0.03, 0.54) + boite(0.0, -0.1, 0.0, 0.1, 0.05, 0.1)
        banc = boite(0.0, -0.82, 0.0, 0.4, 0.05, 0.2)
        nacelles.append(glb.node(f"nacelle_{nom}", translation=sur_jante(degres), enfants=[
            glb.vue(f"nacelle_{nom}_tige", tige, ARMATURE),
            glb.vue(f"nacelle_{nom}_cabine", plancher + parois + toit, NACELLE),
            glb.vue(f"nacelle_{nom}_banc", banc, BANC),
            glb.collider(f"nacelle_{nom}_collider", boite(0.0, -0.6, 0.0, 0.6, 0.45, 0.52)),
            glb.node(f"siege_{nom}", translation=(0.0, -0.74, 0.0)),
        ]))
    return glb.octets(glb.ordonner_racines([socle, roue] + nacelles))


def grande_roue_definition():
    corps = [{"name": "socle", "root_node": "socle", "mass": 8000.0},
             {"name": "roue", "root_node": "roue", "mass": 1500.0}]
    joints = [{"name": "roue", "type": "revolute", "a": "socle", "b_node": "roue", "anchor": [0, 0, 0],
               "axis": [0, 0, 1],
               "motor": {"speed": 0.0, "max_force": 80000, "max_speed": 0.5,
                         "command": {"speed": {"source": "var.marche", "scale": 0.5}}}}]
    sieges = [{"name": "operateur", "node": "siege_operateur", "exit_offsets": [[1.2, 0.0, 0.0], [-1.2, 0.0, 0.0]],
               "axes": [{"name": "manette", "variable": "marche", "mode": "progressive", "rate": 0.4,
                         "detents": [0.0, 0.5, 1.0], "up": 1, "down": 2,
                         "label": "axion.example.ferris_wheel.manette"}]}]
    interactions = [{"node": "socle", "action": "sit", "seat": "operateur"}]
    for nom, _ in NACELLES:
        corps.append({"name": f"nacelle_{nom}", "root_node": f"nacelle_{nom}", "mass": 250.0})
        # Une nacelle pend librement à sa jante ; un frottement sec de 200 N·m amortit son balancement.
        joints.append({"name": f"nacelle_{nom}", "type": "revolute", "a": "roue", "b_node": f"nacelle_{nom}",
                       "anchor": [0, 0, 0], "axis": [0, 0, 1], "motor": {"speed": 0.0, "max_force": 200}})
        sieges.append({"name": f"passager_{nom}", "node": f"siege_{nom}", "exit_offsets": [[1.4, 0.0, 0.0],
                                                                                        [-1.4, 0.0, 0.0]]})
        interactions.append({"node": f"nacelle_{nom}", "action": "sit", "seat": f"passager_{nom}"})
    return {
        "schema": 18,
        "asset": "axion:models/example/ferris_wheel.glb",
        "kind": "rigid_object",
        "physics": {"collision_group": "assembly", "collides_with": COLLIDES_WITH},
        "bodies": corps,
        "joints": joints,
        "variables": {"marche": {"type": "float", "min": 0, "max": 1, "persist": True, "write": "seat"}},
        "seats": sieges,
        "interaction": interactions,
        "dashboard": {"default": False, "seats": ["operateur"], "gauges": [
            {"name": "marche", "kind": "bar", "source": "var.marche", "min": 0, "max": 1,
             "label": "axion.example.ferris_wheel.manette", "anchor": "bottom_left"},
            {"name": "vitesse", "kind": "bar", "source": "joint.roue.velocity", "min": 0, "max": 0.5,
             "label": "axion.example.ferris_wheel.vitesse", "anchor": "bottom_right"},
        ]},
    }


# ---------------------------------------------------------------------------------------------------------------------
# Le convoyeur
# ---------------------------------------------------------------------------------------------------------------------

MATERIAUX_CONVOYEUR = [
    ("cadre", [0.35, 0.37, 0.4, 1.0], 0.7, 0.45, None),
    ("bande", [0.08, 0.08, 0.09, 1.0], 0.0, 0.9, None),
    ("tambour", [0.7, 0.72, 0.75, 1.0], 0.8, 0.35, None),
    ("repere", [0.95, 0.45, 0.05, 1.0], 0.0, 0.6, None),
    ("vert", [0.1, 0.65, 0.2, 1.0], 0.0, 0.5, None),
    ("rouge", [0.8, 0.1, 0.08, 1.0], 0.0, 0.5, None),
    ("bleu", [0.1, 0.3, 0.8, 1.0], 0.0, 0.5, None),
]
CADRE, BANDE, TAMBOUR, REPERE, VERT, ROUGE, BLEU = range(7)

# La bande couvre 2 × 8 blocs et monte à un demi-bloc ; ses deux tambours sont à ses bouts. Un rail de chaque côté
# monte un peu plus haut qu'elle.
DEMI_LARGEUR = 1.0
DEMI_LONGUEUR = 4.0
HAUTEUR_BANDE = 0.5
RAYON_TAMBOUR = 0.25
VITESSE_BANDE = -2.0


def convoyeur_modele():
    glb = Commande()
    glb.materiaux = MATERIAUX_CONVOYEUR
    boite = base.boite
    rails = (boite(-DEMI_LARGEUR - 0.075, 0.325, 0.0, 0.075, 0.325, DEMI_LONGUEUR)
             + boite(DEMI_LARGEUR + 0.075, 0.325, 0.0, 0.075, 0.325, DEMI_LONGUEUR))
    pieds = []
    for x in (-DEMI_LARGEUR - 0.075, DEMI_LARGEUR + 0.075):
        for z in (-DEMI_LONGUEUR + 0.3, 0.0, DEMI_LONGUEUR - 0.3):
            pieds += boite(x, 0.05, z, 0.1, 0.05, 0.1)
    surface = boite(0.0, HAUTEUR_BANDE - 0.04, 0.0, DEMI_LARGEUR, 0.04, DEMI_LONGUEUR - 2 * RAYON_TAMBOUR)
    # Le tambour est un cylindre d'axe x, au bout de la bande ; son repère orange montre qu'il tourne.
    tambours = []
    for signe, nom in ((-1, "avant"), (1, "arriere")):
        z = signe * (DEMI_LONGUEUR - RAYON_TAMBOUR)
        corps = tambour_x(RAYON_TAMBOUR, DEMI_LARGEUR - 0.02)
        repere = boite(0.0, RAYON_TAMBOUR, 0.0, DEMI_LARGEUR - 0.04, 0.012, 0.03)
        tambours.append(glb.node(f"tambour_{nom}", translation=(0.0, HAUTEUR_BANDE - RAYON_TAMBOUR, z),
                                 enfants=[glb.vue(f"tambour_{nom}_corps", corps, TAMBOUR),
                                          glb.vue(f"tambour_{nom}_repere", repere, REPERE)]))
    # Les trois boutons du pupitre, au bout arrière : vert avance, rouge arrête, bleu recule.
    boutons = []
    for nom, x, materiau in (("avance", -0.5, VERT), ("stop", 0.0, ROUGE), ("recule", 0.5, BLEU)):
        # Un clic se juge sur un collider : le bouton est un node qui porte sa vue et son collider, un peu plus grand.
        boutons.append(glb.node(f"bouton_{nom}", translation=(x, 0.82, DEMI_LONGUEUR + 0.45), enfants=[
            glb.vue(f"bouton_{nom}_vue", boite(0.0, 0.0, 0.0, 0.16, 0.08, 0.16), materiau),
            glb.collider(f"bouton_{nom}_collider", boite(0.0, 0.0, 0.0, 0.2, 0.1, 0.2))]))
    pupitre = boite(0.0, 0.4, DEMI_LONGUEUR + 0.45, 0.8, 0.4, 0.3)
    bande = glb.node("bande", translation=(0.0, 0.0, 0.0), enfants=[
        glb.vue("bande_vue", surface, BANDE),
        glb.collider("bande_collider", boite(0.0, HAUTEUR_BANDE / 2, 0.0, DEMI_LARGEUR, HAUTEUR_BANDE / 2,
                                             DEMI_LONGUEUR)),
    ])
    racine = glb.node("convoyeur", translation=(0.0, 0.0, 0.0), enfants=[
        glb.vue("convoyeur_rails", rails + pieds, CADRE),
        glb.vue("convoyeur_pupitre", pupitre, CADRE),
        glb.collider("convoyeur_collider_gauche", boite(-DEMI_LARGEUR - 0.075, 0.325, 0.0, 0.075, 0.325, DEMI_LONGUEUR)),
        glb.collider("convoyeur_collider_droit", boite(DEMI_LARGEUR + 0.075, 0.325, 0.0, 0.075, 0.325, DEMI_LONGUEUR)),
        glb.collider("convoyeur_collider_pupitre", pupitre),
        bande,
    ] + tambours + boutons)
    return glb.octets(glb.ordonner_racines([racine]))


def convoyeur_definition():
    interactions = [{"node": f"bouton_{nom}", "action": "set_variable", "variable": "marche", "value": valeur}
                    for nom, valeur in (("avance", 1), ("stop", 0), ("recule", -1))]
    # Les tambours tournent avec la distance parcourue : r·φ = distance, le signe tourne comme la bande.
    pistes = [{"node": f"tambour_{nom}", "channel": "rotation", "axis": "x", "source": "surface.bande.travel",
               "scale": -1.0 / RAYON_TAMBOUR} for nom in ("avant", "arriere")]
    return {
        "schema": 18,
        "asset": "axion:models/example/conveyor.glb",
        "kind": "rigid_object",
        "physics": {"mass": 600.0, "center_of_mass": [0.0, 0.25, 0.0], "collision_group": "assembly",
                    "collides_with": COLLIDES_WITH},
        "bodies": [{"name": "convoyeur", "root_node": "convoyeur"}],
        "variables": {"marche": {"type": "float", "min": -1, "max": 1, "default": 1, "persist": True,
                                 "replicate": "all"}},
        "moving_surfaces": [{"name": "bande", "node": "bande", "velocity": [0.0, 0.0, VITESSE_BANDE],
                             "max_angle": 0.79, "command": {"source": "var.marche"}}],
        "interaction": interactions,
        "procedural": pistes,
    }


def main():
    ecrire("excavator", pelleteuse_modele(), pelleteuse_definition())
    ecrire("ferris_wheel", grande_roue_modele(), grande_roue_definition())
    ecrire("conveyor", convoyeur_modele(), convoyeur_definition())


if __name__ == "__main__":
    main()

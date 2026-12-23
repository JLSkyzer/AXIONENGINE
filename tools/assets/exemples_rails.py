"""Génère les exemples créateur des véhicules sur rails (ADR-218, tranche 5, clôture).

- ``axion:example/mine_cart`` : un wagonnet de mine à un passager, qui roule sur les rails de Minecraft (un rail
  motorisé le pousse) comme sur la voie du grand huit.
- ``axion:example/rail_locomotive`` : une locomotive à deux bogies moteurs (``driven``), un siège de conducteur dont
  l'accélérateur et le frein mènent la traction (``vehicle.rail.traction``) ; un attelage à l'arrière.
- ``axion:example/rail_car`` : une voiture à deux places, deux bogies sans moteur, un attelage à chaque bout. Attelée
  derrière la locomotive (``/axion attach``, ou ``Assembly.attachments().attach``), elle suit sur ses propres bogies.
- ``axion:example/coaster_module`` : un module de grand huit — une voie fermée (quai, lancement par gravité, chaîne,
  grande descente, boucle verticale, frein, retour relancé) qui porte les sections commandées d'ADR-218 D6 ; deux
  boutons au quai (départ, arrêt) posent la variable qui tient le wagonnet en gare.

Chaque modèle est un GLB, l'avant est −Z (§6.5). Les voitures ont leur racine au niveau du dessus du rail ; un node
``bogie`` (ou ``bogie_avant`` et ``bogie_arriere``) à la hauteur de l'essieu porte les roues. Le module trace sa voie par
des nodes vides — la position du point, son −Z la tangente, son +Y le haut — et se dessine le long de la même courbe.

La voie est calculée en formes closes (droites, arcs de cercle, boucle), sans intégration numérique : elle se referme
exactement, et la boucle est un cercle parfait dans le plan vertical, décalé de 2 blocs sur sa longueur (une hélice) pour
que ses deux bouts ne se croisent pas.

Le script n'utilise que la bibliothèque standard et ne tire aucun hasard : deux exécutions écrivent les mêmes octets.
Usage, depuis la racine du dépôt :

    python tools/assets/exemples_rails.py
"""

import json
import math
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import essai_rails as essai  # noqa: E402  (le wagonnet de mine, l'orientation des triangles, les cylindres)
import exemple_luge as luge  # noqa: E402  (les nodes vides et l'écriture du GLB)
import exemple_reducteur as base  # noqa: E402  (les boîtes)

RACINE = Path(__file__).resolve().parents[2]
MODELES = RACINE / "content/examples/axion/models/example"
DEFINITIONS = RACINE / "content/examples/axion/definitions/example"

MATERIAUX = list(essai.MATERIAUX) + [
    ("bleu", [0.1, 0.3, 0.62, 1.0], 0.2, 0.5, None),
    ("blanc", [0.86, 0.87, 0.88, 1.0], 0.1, 0.55, None),
    ("vitre", [0.4, 0.62, 0.78, 1.0], 0.0, 0.1, None),
    ("beton", [0.55, 0.55, 0.52, 1.0], 0.0, 0.9, None),
    ("rouge", [0.8, 0.1, 0.08, 1.0], 0.0, 0.5, None),
    ("vert", [0.12, 0.65, 0.2, 1.0], 0.0, 0.5, None),
    ("phare", [1.0, 0.95, 0.7, 1.0], 0.0, 0.3, [1.0, 0.9, 0.5]),
    ("peinture", [0.82, 0.18, 0.1, 1.0], 0.3, 0.45, None),
]
(ROUILLE, REBORD, ACIER, RAIL, BOIS, JAUNE, BLEU, BLANC, VITRE, BETON, ROUGE, VERT, PHARE, PEINTURE) = range(
    len(MATERIAUX))


class Modele(luge.Luge):
    materiaux = MATERIAUX
    generateur = "AXION tools/assets/exemples_rails.py"


# ----------------------------------------------------------------------------------------------------------------------
# Les outils : vecteurs, boîtes orientées

def somme(a, b):
    return tuple(x + y for x, y in zip(a, b))


def moins(a, b):
    return tuple(x - y for x, y in zip(a, b))


def fois(a, k):
    return tuple(x * k for x in a)


def point(a, b):
    return sum(x * y for x, y in zip(a, b))


def croix(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def unitaire(v):
    n = math.sqrt(point(v, v))
    return tuple(x / n for x in v)


def boite_orientee(centre, axes, demi, sans=()):
    """Une boîte de centre ``centre``, d'axes unitaires ``axes`` (trois) et de demi-côtés ``demi`` ; ``sans`` liste les
    faces ``(axe, signe)`` qu'on ne dessine pas (le dessous, les bouts qu'une autre boîte recouvre)."""
    triangles = []
    for i in range(3):
        j, k = (i + 1) % 3, (i + 2) % 3
        for signe in (1, -1):
            if (i, signe) in sans:
                continue
            normale = fois(axes[i], signe)

            def coin(a, b):
                return tuple(centre[m] + signe * axes[i][m] * demi[i] + a * axes[j][m] * demi[j]
                             + b * axes[k][m] * demi[k] for m in range(3))

            q = [coin(-1, -1), coin(1, -1), coin(1, 1), coin(-1, 1)]
            triangles.append((q[0], q[1], q[2], normale))
            triangles.append((q[0], q[2], q[3], normale))
    return essai.oriente(triangles)


def quaternion(tangente, haut):
    """Le quaternion d'un node dont le −Z est ``tangente`` et le +Y ``haut`` (orthonormés)."""
    y = haut
    z = fois(tangente, -1.0)
    x = croix(y, z)
    m = [[x[0], y[0], z[0]], [x[1], y[1], z[1]], [x[2], y[2], z[2]]]
    trace = m[0][0] + m[1][1] + m[2][2]
    if trace > 0.0:
        s = math.sqrt(trace + 1.0) * 2.0
        q = [(m[2][1] - m[1][2]) / s, (m[0][2] - m[2][0]) / s, (m[1][0] - m[0][1]) / s, 0.25 * s]
    elif m[0][0] > m[1][1] and m[0][0] > m[2][2]:
        s = math.sqrt(1.0 + m[0][0] - m[1][1] - m[2][2]) * 2.0
        q = [0.25 * s, (m[0][1] + m[1][0]) / s, (m[0][2] + m[2][0]) / s, (m[2][1] - m[1][2]) / s]
    elif m[1][1] > m[2][2]:
        s = math.sqrt(1.0 + m[1][1] - m[0][0] - m[2][2]) * 2.0
        q = [(m[0][1] + m[1][0]) / s, 0.25 * s, (m[1][2] + m[2][1]) / s, (m[0][2] - m[2][0]) / s]
    else:
        s = math.sqrt(1.0 + m[2][2] - m[0][0] - m[1][1]) * 2.0
        q = [(m[0][2] + m[2][0]) / s, (m[1][2] + m[2][1]) / s, 0.25 * s, (m[1][0] - m[0][1]) / s]
    norme = math.sqrt(sum(c * c for c in q))
    return [c / norme for c in q]


def collider(glb, nom, triangles):
    return glb.node(nom, mesh=glb.maillage(nom, triangles, REBORD), extras={"axion": {"role": "collider",
                                                                                      "shape": "auto_box"}})


# ----------------------------------------------------------------------------------------------------------------------
# Le wagonnet de mine

def wagonnet():
    glb = Modele()
    boite = base.boite

    def vue(nom, triangles, materiau):
        return glb.node(nom, mesh=glb.maillage(nom, triangles, materiau))

    benne = (boite(0.0, 0.36, 0.0, 0.42, 0.04, 0.62)
             + boite(0.0, 0.62, 0.6, 0.42, 0.24, 0.025) + boite(0.0, 0.62, -0.6, 0.42, 0.24, 0.025)
             + boite(0.41, 0.62, 0.0, 0.025, 0.24, 0.62) + boite(-0.41, 0.62, 0.0, 0.025, 0.24, 0.62))
    rebord = (boite(0.0, 0.875, 0.62, 0.45, 0.02, 0.03) + boite(0.0, 0.875, -0.62, 0.45, 0.02, 0.03)
              + boite(0.44, 0.875, 0.0, 0.03, 0.02, 0.62) + boite(-0.44, 0.875, 0.0, 0.03, 0.02, 0.62))
    chassis = (boite(0.26, 0.29, 0.0, 0.03, 0.03, 0.58) + boite(-0.26, 0.29, 0.0, 0.03, 0.03, 0.58)
               + boite(0.0, essai.ROUE, essai.ESSIEU, essai.VOIE, 0.022, 0.022)
               + boite(0.0, essai.ROUE, -essai.ESSIEU, essai.VOIE, 0.022, 0.022)
               + boite(0.0, 0.29, 0.66, 0.2, 0.03, 0.05) + boite(0.0, 0.29, -0.66, 0.2, 0.03, 0.05))
    roues = []
    for x in (essai.VOIE, -essai.VOIE):
        for z in (essai.ESSIEU, -essai.ESSIEU):
            roues += essai.cylindre_x(x, essai.ROUE, z, essai.ROUE, 0.03)
            roues += essai.cylindre_x(x - math.copysign(0.035, x), essai.ROUE, z, essai.ROUE + 0.025, 0.006)
    enfants = [
        vue("mine_cart_benne", benne, ROUILLE),
        vue("mine_cart_rebord", rebord, REBORD),
        vue("mine_cart_chassis", chassis, ACIER),
        vue("mine_cart_roues", roues, ACIER),
        collider(glb, "mine_cart_collider", boite(0.0, 0.58, 0.0, 0.45, 0.27, 0.64)),
        glb.node("bogie", translation=(0.0, essai.ROUE, 0.0)),
        glb.node("siege", translation=(0.0, 0.5, 0.0)),
    ]
    racine = glb.node("mine_cart", translation=(0.0, 0.0, 0.0), enfants=enfants)
    return glb.octets([glb.ordonner(racine)])


def wagonnet_definition():
    return {
        "schema": 18,
        "asset": "axion:models/example/mine_cart.glb",
        "kind": "vehicle",
        "physics": {"mass": 300.0},
        "seats": [{"name": "passager", "node": "siege", "role": "passenger",
                   "exit_offsets": [[1.0, 0.4, 0.0], [-1.0, 0.4, 0.0]]}],
        "interaction": [{"node": "mine_cart", "action": "sit", "seat": "passager"}],
        "vehicle": {
            "rail": {
                "bogies": [{"name": "chassis", "node": "bogie", "axles": [essai.ESSIEU, -essai.ESSIEU],
                            "height": essai.ROUE, "retention": "captive"}],
                "powered_rail": {"on": {"speed": 8, "force": 2000}, "off": {"force": 3000}},
            },
        },
    }


# ----------------------------------------------------------------------------------------------------------------------
# La locomotive et la voiture

LONGUEUR = 1.75       # demi-longueur de la caisse
LARGEUR = 0.7         # demi-largeur
SOL = 0.42            # dessous de la caisse, au-dessus du rail
ROUE = 0.2
ECARTEMENT = 0.3      # moitié de l'écart des roues
BOGIE = 1.0           # distance de chaque bogie au milieu de la voiture
ATTELAGE = 2.0        # distance des attelages au milieu


def roulement():
    """Les roues et leurs essieux, aux deux bogies, et le châssis qui les relie."""
    vues = base.boite(0.0, SOL - 0.05, 0.0, LARGEUR - 0.1, 0.05, LONGUEUR)
    roues = []
    for z in (-BOGIE, BOGIE):
        vues += base.boite(0.0, ROUE, z, ECARTEMENT, 0.02, 0.02)
        for x in (ECARTEMENT, -ECARTEMENT):
            roues += essai.cylindre_x(x, ROUE, z, ROUE, 0.03)
    return vues, roues


def poteaux(x, z0, z1, haut):
    """Quatre poteaux de toit aux coins d'un habitacle ouvert, de ``z0`` à ``z1``."""
    triangles = []
    for cote in (LARGEUR - 0.05, -LARGEUR + 0.05):
        for z in (z0, z1):
            triangles += base.boite(cote + x, SOL + haut / 2.0, z, 0.035, haut / 2.0, 0.035)
    return triangles


def voiture(nom, locomotive):
    """Un habitacle ouvert, qu'on voit de l'extérieur : plancher, parois basses, toit sur poteaux, bancs."""
    glb = Modele()
    boite = base.boite

    def vue(suffixe, triangles, materiau):
        return glb.node(f"{nom}_{suffixe}", mesh=glb.maillage(f"{nom}_{suffixe}", triangles, materiau))

    chassis, roues = roulement()
    plancher = boite(0.0, SOL, 0.0, LARGEUR, 0.04, LONGUEUR)
    if locomotive:
        coque = (boite(0.0, SOL + 0.4, -0.75, LARGEUR, 0.4, 1.0)                                  # le capot
                 + boite(0.0, SOL + 0.55, 1.7, LARGEUR, 0.55, 0.05)                              # le fond de cabine
                 + boite(LARGEUR - 0.04, SOL + 0.4, 1.0, 0.04, 0.36, 0.7)
                 + boite(-LARGEUR + 0.04, SOL + 0.4, 1.0, 0.04, 0.36, 0.7))
        toit = boite(0.0, SOL + 1.2, 1.0, LARGEUR + 0.05, 0.04, 0.85) + poteaux(0.0, 0.3, 1.7, 1.2)
        vitres = boite(0.0, SOL + 0.95, 0.3, LARGEUR - 0.06, 0.25, 0.01)
        vue_coque, materiau_coque = coque, BLEU
        bancs = boite(0.0, SOL + 0.18, 1.2, 0.3, 0.1, 0.22)
        details = boite(0.0, SOL + 0.4, -1.76, 0.5, 0.03, 0.02) + boite(0.0, SOL + 0.8, -0.2, 0.1, 0.4, 0.1)
        phare = boite(0.0, SOL + 0.62, -1.76, 0.18, 0.1, 0.01)
        cuve = boite(0.0, SOL + 0.6, 0.0, LARGEUR, 0.6, LONGUEUR)
    else:
        coque = (boite(0.0, SOL + 0.45, -1.7, LARGEUR, 0.45, 0.04) + boite(0.0, SOL + 0.45, 1.7, LARGEUR, 0.45, 0.04)
                 + boite(LARGEUR - 0.04, SOL + 0.25, 0.0, 0.04, 0.21, 1.66)
                 + boite(-LARGEUR + 0.04, SOL + 0.25, 0.0, 0.04, 0.21, 1.66))
        toit = (boite(0.0, SOL + 1.3, 0.0, LARGEUR + 0.05, 0.04, LONGUEUR + 0.05)
                + poteaux(0.0, -1.7, 1.7, 1.3) + poteaux(0.0, 0.0, 0.0, 1.3))
        vitres = boite(0.0, SOL + 0.95, -1.66, LARGEUR - 0.06, 0.3, 0.01) + boite(0.0, SOL + 0.95, 1.66, LARGEUR - 0.06, 0.3,
                                                                              0.01)
        vue_coque, materiau_coque = coque, BLANC
        bancs = boite(-0.35, SOL + 0.18, -0.4, 0.28, 0.1, 0.22) + boite(0.35, SOL + 0.18, 0.4, 0.28, 0.1, 0.22)
        details = boite(LARGEUR + 0.01, SOL + 0.48, 0.0, 0.01, 0.03, 1.66) + boite(-LARGEUR - 0.01, SOL + 0.48, 0.0, 0.01,
                                                                                    0.03, 1.66)
        phare = None
        cuve = boite(0.0, SOL + 0.65, 0.0, LARGEUR, 0.65, LONGUEUR)
    enfants = [
        vue("plancher", plancher, ACIER),
        vue("coque", vue_coque, materiau_coque),
        vue("toit", toit, BLANC if not locomotive else BLEU),
        vue("vitres", vitres, VITRE),
        vue("bancs", bancs, JAUNE),
        vue("details", details, BLEU if not locomotive else ACIER),
    ]
    if phare is not None:
        enfants.append(vue("phare", phare, PHARE))
    enfants += [
        vue("chassis", chassis, ACIER),
        vue("roues", roues, ACIER),
        vue("attelages", boite(0.0, 0.55, -1.9, 0.05, 0.05, 0.1) + boite(0.0, 0.55, 1.9, 0.05, 0.05, 0.1), ACIER),
        collider(glb, f"{nom}_collider", cuve),
        glb.node("bogie_avant", translation=(0.0, ROUE, -BOGIE)),
        glb.node("bogie_arriere", translation=(0.0, ROUE, BOGIE)),
        glb.node("avant", translation=(0.0, 0.55, -ATTELAGE), extras={"axion": {"role": "socket"}}),
        glb.node("arriere", translation=(0.0, 0.55, ATTELAGE), extras={"axion": {"role": "socket"}}),
    ]
    if locomotive:
        enfants.append(glb.node("siege_conducteur", translation=(0.0, SOL + 0.32, 1.2)))
    else:
        enfants.append(glb.node("siege1", translation=(-0.35, SOL + 0.32, -0.4)))
        enfants.append(glb.node("siege2", translation=(0.35, SOL + 0.32, 0.4)))
    racine = glb.node(nom, translation=(0.0, 0.0, 0.0), enfants=enfants)
    return glb.octets([glb.ordonner(racine)])


def bogies(moteur):
    return [{"name": nom, "node": nom, "axles": [0.0], "height": ROUE, "retention": "captive", "driven": moteur}
            for nom in ("bogie_avant", "bogie_arriere")]


def socket(nom):
    return {"name": nom, "accepts": ["hitch"], "tag": "rail_coupler", "max_force": 80000.0, "hitch": {"cone": 40.0}}


def locomotive_definition():
    return {
        "schema": 18,
        "asset": "axion:models/example/rail_locomotive.glb",
        "kind": "vehicle",
        "physics": {"mass": 1200.0, "center_of_mass": [0.0, 0.6, 0.0]},
        "vehicle": {
            "rail": {
                "bogies": bogies(True),
                "traction": {"force": 3000, "max_speed": 12, "reverse_speed": 5, "brake_force": 4000,
                             "hold_force": 3000},
            },
        },
        "seats": [{"name": "conducteur", "node": "siege_conducteur", "role": "driver",
                   "exit_offsets": [[1.2, 0.0, 0.0], [-1.2, 0.0, 0.0]], "controls": ["throttle", "brake"]}],
        "interaction": [{"node": "rail_locomotive", "action": "sit", "seat": "conducteur"}],
        "sockets": [socket("avant"), socket("arriere")],
    }


def voiture_definition():
    return {
        "schema": 18,
        "asset": "axion:models/example/rail_car.glb",
        "kind": "vehicle",
        "physics": {"mass": 700.0, "center_of_mass": [0.0, 0.6, 0.0]},
        "vehicle": {"rail": {"bogies": bogies(False)}},
        "seats": [
            {"name": "voyageur1", "node": "siege1", "role": "passenger", "exit_offsets": [[1.2, 0.0, 0.0],
                                                                                      [-1.2, 0.0, 0.0]]},
            {"name": "voyageur2", "node": "siege2", "role": "passenger", "exit_offsets": [[1.2, 0.0, 0.0],
                                                                                      [-1.2, 0.0, 0.0]]},
        ],
        "interaction": [{"node": "rail_car", "action": "sit", "seat": "voyageur1"}],
        "sockets": [socket("avant"), socket("arriere")],
    }


# ----------------------------------------------------------------------------------------------------------------------
# Le module de grand huit : une voie fermée en formes closes

HAUT = 1.0              # le dessus du rail, au quai et au retour
CIME = 15.0             # la hauteur de la chaîne, au sommet
RAYON_BOUCLE = 4.5
DECALAGE = 2.0          # le décalage latéral de la boucle (hélice)
R_BOUT = 5.0            # rayon du premier demi-tour ; le second a 1 bloc de plus (le décalage de la boucle, moitié)


def lisse(u):
    return u * u * (3.0 - 2.0 * u)


def lisse_derivee(u):
    return 6.0 * u * (1.0 - u)


class Pose:
    def __init__(self):
        self.x, self.y, self.z = 0.0, HAUT, 0.0
        self.beta = 0.0        # tangage : montée positive
        self.psi = 0.0         # lacet : à droite positif (le −Z regarde vers +X pour 90°)


def evaluer(piece, pose, s):
    """La position, la tangente et le haut de ``piece`` à l'abscisse ``s`` depuis son début."""
    genre = piece["genre"]
    if genre == "ligne":
        t = (math.sin(pose.psi) * math.cos(pose.beta), math.sin(pose.beta), -math.cos(pose.psi) * math.cos(pose.beta))
        pos = (pose.x + t[0] * s, pose.y + t[1] * s, pose.z + t[2] * s)
        # Le haut d'une droite en montée : le +Y tourné avec la pente, dans le plan de la marche.
        haut = (-math.sin(pose.beta) * math.sin(pose.psi), math.cos(pose.beta), math.sin(pose.beta) * math.cos(pose.psi))
        return pos, t, haut
    rayon, sens = piece["rayon"], piece["sens"]
    if genre == "arc_vertical" or genre == "boucle":
        beta = pose.beta + sens * s / rayon
        dy = rayon * sens * (math.cos(pose.beta) - math.cos(beta))
        dz = -rayon * sens * (math.sin(beta) - math.sin(pose.beta))
        dx = 0.0
        tx = 0.0
        if genre == "boucle":
            u = s / piece["longueur"]
            dx = DECALAGE * lisse(u)
            tx = DECALAGE * lisse_derivee(u) / piece["longueur"]
        t = (tx, math.sin(beta), -math.cos(beta))
        haut = (0.0, math.cos(beta), math.sin(beta))
        t = unitaire(t)
        haut = unitaire(moins(haut, fois(t, point(haut, t))))
        return (pose.x + dx, pose.y + dy, pose.z + dz), t, haut
    # arc_plan : un demi-tour à plat
    psi = pose.psi + sens * s / rayon
    dx = rayon * sens * (math.cos(pose.psi) - math.cos(psi))
    dz = -rayon * sens * (math.sin(psi) - math.sin(pose.psi))
    return (pose.x + dx, pose.y, pose.z + dz), (math.sin(psi), 0.0, -math.cos(psi)), (0.0, 1.0, 0.0)


def avancer(piece, pose):
    """La pose à la fin de ``piece``."""
    pos, t, haut = evaluer(piece, pose, piece["longueur"])
    nouvelle = Pose()
    nouvelle.x, nouvelle.y, nouvelle.z = pos
    genre = piece["genre"]
    if genre == "ligne":
        nouvelle.beta, nouvelle.psi = pose.beta, pose.psi
    elif genre in ("arc_vertical", "boucle"):
        nouvelle.beta = pose.beta + piece["sens"] * piece["longueur"] / piece["rayon"]
        nouvelle.psi = pose.psi
    else:
        nouvelle.beta = 0.0
        nouvelle.psi = pose.psi + piece["sens"] * piece["longueur"] / piece["rayon"]
    return nouvelle


def ligne(longueur, repere=None):
    return {"genre": "ligne", "longueur": longueur, "repere": repere}


def arc(rayon, degres, repere=None):
    return {"genre": "arc_vertical", "rayon": rayon, "sens": 1 if degres > 0 else -1,
            "longueur": rayon * math.radians(abs(degres)), "repere": repere}


def demi_tour(rayon, repere=None):
    return {"genre": "arc_plan", "rayon": rayon, "sens": 1, "longueur": rayon * math.pi, "repere": repere}


def boucle(rayon, repere=None):
    return {"genre": "boucle", "rayon": rayon, "sens": 1, "longueur": rayon * 2.0 * math.pi, "repere": repere}


def circuit():
    """Les pièces du circuit, dans l'ordre du parcours ; ``repere`` nomme le début d'une pièce."""
    # La gare est sur une pente de 3° : arrêtée, elle tient le wagonnet ; lâchée, la gravité le sort, sans lanceur.
    pieces = [ligne(1.5, "quai_debut"), arc(20.0, -3.0), ligne(3.0, "gare_debut")]
    pieces += [ligne(0.5, "gare_fin"), arc(20.0, -3.0), ligne(4.0), arc(20.0, 6.0), ligne(2.0)]
    pente_chaine = math.radians(35.0)
    r_chaine = 6.0
    # Le pied de la chaîne : la hauteur après la descente douce.
    pose = Pose()
    for piece in pieces:
        pose = avancer(piece, pose)
    montee = CIME - pose.y - 2.0 * r_chaine * (1.0 - math.cos(pente_chaine))
    pieces.append(arc(r_chaine, 35.0, "chaine_debut"))
    pieces.append(ligne(montee / math.sin(pente_chaine)))
    pieces.append(arc(r_chaine, -35.0))
    pieces.append(ligne(1.5, "chaine_fin"))
    r_chute = 8.0
    angle = math.radians(50.0)
    chute = (CIME - HAUT - 2.0 * r_chute * (1.0 - math.cos(angle))) / math.sin(angle)
    pieces += [arc(r_chute, -50.0), ligne(chute), arc(r_chute, 50.0), ligne(4.0), boucle(RAYON_BOUCLE, "boucle_debut"),
               ligne(4.0), ligne(10.0, "frein_debut"), ligne(2.0, "frein_fin")]
    # La fin de l'aller.
    pose = Pose()
    for piece in pieces:
        pose = avancer(piece, pose)
    longueur_aller = -pose.z
    pieces += [demi_tour(R_BOUT), ligne(longueur_aller - 6.0, "relance_debut"), ligne(6.0, "relance_fin"),
               demi_tour(R_BOUT + DECALAGE / 2.0)]
    return pieces


def parcourir(pieces, pas_maximal, degres_maximal):
    """Les échantillons ``(position, tangente, haut, repère)`` de tout le circuit, le dernier point exclu (la voie se
    referme)."""
    pose = Pose()
    echantillons = []
    for rang, piece in enumerate(pieces):
        if piece["genre"] == "ligne":
            n = 1
        else:
            angle = piece["longueur"] / piece["rayon"]
            n = max(1, math.ceil(math.degrees(angle) / degres_maximal))
        n = max(n, math.ceil(piece["longueur"] / pas_maximal))
        for i in range(n):
            s = piece["longueur"] * i / n
            pos, t, haut = evaluer(piece, pose, s)
            echantillons.append((pos, t, haut, piece["repere"] if i == 0 else None, rang))
        pose = avancer(piece, pose)
    fermeture = max(abs(pose.x), abs(pose.y - HAUT), abs(pose.z))
    angle = math.degrees(abs(pose.psi - 2.0 * math.pi))
    assert fermeture < 1e-6 and angle < 1e-6, (pose.x, pose.y, pose.z, pose.psi)
    return echantillons


def voie_module():
    glb = Modele()
    pieces = circuit()
    # Les points de la voie : un node tous les 15° d'arc ; les droites n'ont que leurs deux bouts, sauf la descente
    # douce qui les voit tous les 4 blocs au plus (la hauteur du dessin suit celle de la voie).
    points = parcourir(pieces, 6.0, 15.0)
    noms = ["p%03d" % rang for rang in range(len(points))]
    reperes = {}
    for nom, (_, _, _, repere, _) in zip(noms, points):
        if repere:
            reperes[repere] = nom
    # Le dessin : des échantillons denses.
    dense = parcourir(pieces, 0.6, 4.0)
    rails = []
    traverses = []
    piliers = []
    for rang, (pos, t, haut, _, _) in enumerate(dense):
        suivant = dense[(rang + 1) % len(dense)]
        d = moins(suivant[0], pos)
        longueur = math.sqrt(point(d, d))
        if longueur < 1e-6:
            continue
        avant = fois(d, 1.0 / longueur)
        u = unitaire(moins(haut, fois(avant, point(haut, avant))))
        droite = unitaire(croix(avant, u))
        milieu = somme(pos, fois(d, 0.5))
        for cote in (0.3, -0.3):
            centre = somme(somme(milieu, fois(droite, cote)), fois(u, -0.04))
            rails += boite_orientee(centre, (droite, u, avant), (0.03, 0.04, longueur / 2.0 + 0.01),
                                    sans=((1, -1), (2, 1), (2, -1)))
        centre = somme(milieu, fois(u, -0.1))
        traverses += boite_orientee(centre, (droite, u, avant), (0.5, 0.04, 0.09), sans=((1, -1),))
        if rang % 7 == 0 and pos[1] > 2.5:
            bas = 0.0
            hauteur = (pos[1] - 0.2 - bas) / 2.0
            piliers += base.boite(pos[0], bas + hauteur, pos[2], 0.1, hauteur, 0.1)
    quai = base.boite(-1.9, 0.45, -3.6, 1.4, 0.45, 3.3)
    boutons = {"bouton_depart": (-1.4, 1.15, -2.6, VERT), "bouton_arret": (-1.4, 1.15, -3.4, ROUGE)}
    enfants = [
        glb.node("module_rails", mesh=glb.maillage("module_rails", rails, RAIL)),
        glb.node("module_traverses", mesh=glb.maillage("module_traverses", traverses, BOIS)),
        glb.node("module_piliers", mesh=glb.maillage("module_piliers", piliers, BETON)),
        glb.node("module_quai", mesh=glb.maillage("module_quai", quai, BETON)),
        glb.node("module_socle_gare", mesh=glb.maillage("module_socle_gare", base.boite(0.0, 0.4, -3.6, 0.7, 0.4, 3.4),
                                                        BETON)),
        collider(glb, "module_quai_collider", base.boite(-1.9, 0.45, -3.6, 1.4, 0.45, 3.3)),
        collider(glb, "module_socle_collider", base.boite(0.0, 0.4, -3.6, 0.7, 0.4, 3.4)),
    ]
    for nom, (x, y, z, materiau) in boutons.items():
        triangles = base.boite(x, y, z, 0.12, 0.06, 0.12)
        enfants.append(glb.node(nom, mesh=glb.maillage(nom, triangles, materiau),
                                extras={"axion": {"role": "collider", "shape": "auto_box"}}))
        enfants.append(glb.node(nom + "_pied", mesh=glb.maillage(nom + "_pied", base.boite(x, y - 0.14, z, 0.05, 0.1, 0.05),
                                                                  ACIER)))
    for nom, (pos, t, haut, _, _) in zip(noms, points):
        noeud = glb.node(nom, translation=pos)
        glb.noeuds[noeud]["rotation"] = quaternion(t, haut)
        enfants.append(noeud)
    racine = glb.node("coaster_module", translation=(0.0, 0.0, 0.0), enfants=enfants)
    return glb.octets([glb.ordonner(racine)]), noms, reperes


def module_definition(noms, reperes):
    def section(nom, debut, fin, genre, vitesse, force, commande=None):
        valeurs = {"name": nom, "from": reperes[debut], "to": reperes[fin], "kind": genre, "speed": vitesse,
                   "force": force}
        if commande:
            valeurs["command"] = commande
        return valeurs

    return {
        "schema": 18,
        "asset": "axion:models/example/coaster_module.glb",
        "kind": "static",
        "variables": {"arret": {"type": "int", "min": 0, "max": 1, "default": 1, "persist": True, "replicate": "all"}},
        "rail_tracks": [{
            "name": "circuit",
            "points": noms,
            "closed": True,
            "sections": [
                section("gare", "gare_debut", "gare_fin", "station", 0.0, 4000.0, "var.arret"),
                section("chaine", "chaine_debut", "chaine_fin", "lift", 3.5, 4000.0),
                section("frein", "frein_debut", "frein_fin", "brake", 2.5, 3000.0),
                section("relance", "relance_debut", "relance_fin", "boost", 3.0, 1500.0),
            ],
        }],
        "interaction": [
            {"node": "bouton_depart", "action": "set_variable", "variable": "arret", "value": 0},
            {"node": "bouton_arret", "action": "set_variable", "variable": "arret", "value": 1},
        ],
    }


# ----------------------------------------------------------------------------------------------------------------------

def ecrire_json(chemin, document):
    chemin.write_text(json.dumps(document, indent=2, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")


def main():
    MODELES.mkdir(parents=True, exist_ok=True)
    DEFINITIONS.mkdir(parents=True, exist_ok=True)
    module, noms, reperes = voie_module()
    modeles = [
        ("mine_cart", wagonnet(), wagonnet_definition()),
        ("rail_locomotive", voiture("rail_locomotive", True), locomotive_definition()),
        ("rail_car", voiture("rail_car", False), voiture_definition()),
        ("coaster_module", module, module_definition(noms, reperes)),
    ]
    for nom, octets, definition in modeles:
        (MODELES / f"{nom}.glb").write_bytes(octets)
        ecrire_json(DEFINITIONS / f"{nom}.json", definition)
        print(f"{nom} : {len(octets)} octets")
    print(f"voie : {len(noms)} points")


if __name__ == "__main__":
    main()

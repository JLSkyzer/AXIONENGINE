"""Génère les modèles d'essai des véhicules sur rails (ADR-218, tranche 3) : un wagonnet de mine et un module de voie à
aiguillage.

    python tools/assets/essai_rails.py

Le **wagonnet** (``test/rails/wagonnet_mine.glb``) : une benne rouille sur deux longerons, quatre roues d'acier sur deux
essieux, un node vide ``bogie`` au niveau des essieux ; sa racine est au niveau du dessus du rail, son avant −Z (§6.5).
Son collider ne prend que la benne : les roues ne touchent pas la voie, le bogie la tient.

Le **module** (``test/rails/module_aiguillage.glb``) : des traverses de bois et deux files de rail d'acier le long de
trois voies — le tronc, de ``t0`` à ``t2`` vers −Z ; à son bout, la branche droite jusqu'à ``d1`` et la branche gauche,
un quart de cercle de rayon 5 vers −X jusqu'à ``g1``, puis ``g2``. Chaque point est un node vide, au dessus du rail, son
−Z la tangente. Un collider mince sous les traverses.

Le script n'utilise que la bibliothèque standard et ne tire aucun hasard : deux exécutions écrivent les mêmes octets.
"""

import math
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import exemple_luge as luge  # noqa: E402  (les nodes, les matériaux et l'écriture du GLB)
import exemple_reducteur as base  # noqa: E402  (les boîtes)

RACINE = Path(__file__).resolve().parents[2]
DOSSIER = RACINE / "content/test/axion/models/test/rails"

MATERIAUX = [
    ("rouille", [0.46, 0.17, 0.08, 1.0], 0.5, 0.7, None),
    ("rebord", [0.25, 0.12, 0.07, 1.0], 0.6, 0.6, None),
    ("acier", [0.36, 0.37, 0.4, 1.0], 0.95, 0.35, None),
    ("rail", [0.62, 0.63, 0.66, 1.0], 1.0, 0.25, None),
    ("bois", [0.42, 0.27, 0.13, 1.0], 0.0, 0.9, None),
    ("jaune", [0.95, 0.7, 0.05, 1.0], 0.1, 0.5, None),
]
ROUILLE, REBORD, ACIER, RAIL, BOIS, JAUNE = range(len(MATERIAUX))

# Le wagonnet.
ROUE = 0.15
ESSIEU = 0.38
VOIE = 0.33

# Le module : le dessus du rail, l'écartement des deux files, les points.
DESSUS = 0.125
ECARTEMENT = 0.3
RAYON = 5.0
POINTS = {
    "t0": ((0.0, 0.0), "z"),
    "t1": ((0.0, -3.0), "z"),
    "t2": ((0.0, -6.0), "z"),
    "d1": ((0.0, -14.0), "z"),
    "g1": ((-RAYON, -6.0 - RAYON), "x"),
    "g2": ((-RAYON - 4.0, -6.0 - RAYON), "x"),
}
# Un quart de tour autour de +Y : le −Z du node regarde vers −X.
VERS_X = [0.0, math.sqrt(0.5), 0.0, math.sqrt(0.5)]


class Modele(luge.Luge):
    materiaux = MATERIAUX
    generateur = "AXION tools/assets/essai_rails.py"


def oriente(triangles):
    """Chaque triangle tourne dans le sens de sa normale : vu de dehors, ses sommets vont à l'inverse des aiguilles."""
    rendus = []
    for a, b, c, n in triangles:
        u = [b[k] - a[k] for k in range(3)]
        v = [c[k] - a[k] for k in range(3)]
        produit = (u[1] * v[2] - u[2] * v[1], u[2] * v[0] - u[0] * v[2], u[0] * v[1] - u[1] * v[0])
        if sum(produit[k] * n[k] for k in range(3)) < 0:
            b, c = c, b
        rendus.append((a, b, c, n))
    return rendus


def cylindre_x(cx, cy, cz, rayon, demi_largeur, cotes=20):
    """Un cylindre d'axe X, de centre ``(cx, cy, cz)``."""
    triangles = []
    for i in range(cotes):
        a0 = 2 * math.pi * i / cotes
        a1 = 2 * math.pi * (i + 1) / cotes
        p0 = (cy + rayon * math.cos(a0), cz + rayon * math.sin(a0))
        p1 = (cy + rayon * math.cos(a1), cz + rayon * math.sin(a1))
        milieu = (a0 + a1) / 2
        normale = (0.0, math.cos(milieu), math.sin(milieu))
        x0, x1 = cx - demi_largeur, cx + demi_largeur
        triangles.append(((x0, p0[0], p0[1]), (x0, p1[0], p1[1]), (x1, p1[0], p1[1]), normale))
        triangles.append(((x0, p0[0], p0[1]), (x1, p1[0], p1[1]), (x1, p0[0], p0[1]), normale))
        triangles.append(((x1, cy, cz), (x1, p1[0], p1[1]), (x1, p0[0], p0[1]), (1.0, 0.0, 0.0)))
        triangles.append(((x0, cy, cz), (x0, p0[0], p0[1]), (x0, p1[0], p1[1]), (-1.0, 0.0, 0.0)))
    return oriente(triangles)


def poutre(a, b, y0, y1, demi_largeur):
    """Une poutre horizontale de ``a`` à ``b`` (points ``(x, z)``), entre les hauteurs ``y0`` et ``y1``."""
    dx, dz = b[0] - a[0], b[1] - a[1]
    longueur = math.hypot(dx, dz)
    ux, uz = dx / longueur, dz / longueur
    # La normale de côté, à droite de la marche.
    nx, nz = -uz, ux
    coins = [
        (a[0] + nx * demi_largeur, a[1] + nz * demi_largeur),
        (b[0] + nx * demi_largeur, b[1] + nz * demi_largeur),
        (b[0] - nx * demi_largeur, b[1] - nz * demi_largeur),
        (a[0] - nx * demi_largeur, a[1] - nz * demi_largeur),
    ]
    triangles = []
    haut = [(x, y1, z) for x, z in coins]
    bas = [(x, y0, z) for x, z in coins]
    triangles.append((haut[0], haut[2], haut[1], (0.0, 1.0, 0.0)))
    triangles.append((haut[0], haut[3], haut[2], (0.0, 1.0, 0.0)))
    triangles.append((bas[0], bas[1], bas[2], (0.0, -1.0, 0.0)))
    triangles.append((bas[0], bas[2], bas[3], (0.0, -1.0, 0.0)))
    centre = (sum(x for x, _ in coins) / 4, sum(z for _, z in coins) / 4)
    for i in range(4):
        j = (i + 1) % 4
        mx, mz = (coins[i][0] + coins[j][0]) / 2 - centre[0], (coins[i][1] + coins[j][1]) / 2 - centre[1]
        norme = math.hypot(mx, mz)
        normale = (mx / norme, 0.0, mz / norme)
        triangles.append((bas[i], haut[j], bas[j], normale))
        triangles.append((bas[i], haut[i], haut[j], normale))
    return oriente(triangles)


def wagonnet():
    glb = Modele()
    boite = base.boite

    def vue(nom, triangles, materiau):
        return glb.node(nom, mesh=glb.maillage(nom, triangles, materiau))

    benne = (boite(0.0, 0.36, 0.0, 0.42, 0.04, 0.62)
             + boite(0.0, 0.62, 0.6, 0.42, 0.24, 0.025) + boite(0.0, 0.62, -0.6, 0.42, 0.24, 0.025)
             + boite(0.41, 0.62, 0.0, 0.025, 0.24, 0.62) + boite(-0.41, 0.62, 0.0, 0.025, 0.24, 0.62))
    rebord = (boite(0.0, 0.875, 0.62, 0.45, 0.02, 0.03) + boite(0.0, 0.875, -0.62, 0.45, 0.02, 0.03)
              + boite(0.44, 0.875, 0.0, 0.03, 0.02, 0.62) + boite(-0.44, 0.875, 0.0, 0.03, 0.02, 0.62)
              + boite(0.0, 0.62, -0.63, 0.06, 0.06, 0.01))
    chassis = (boite(0.26, 0.29, 0.0, 0.03, 0.03, 0.58) + boite(-0.26, 0.29, 0.0, 0.03, 0.03, 0.58)
               + boite(0.0, ROUE, ESSIEU, VOIE, 0.022, 0.022) + boite(0.0, ROUE, -ESSIEU, VOIE, 0.022, 0.022)
               + boite(0.0, 0.29, 0.66, 0.2, 0.03, 0.05) + boite(0.0, 0.29, -0.66, 0.2, 0.03, 0.05))
    roues = []
    for x in (VOIE, -VOIE):
        for z in (ESSIEU, -ESSIEU):
            roues += cylindre_x(x, ROUE, z, ROUE, 0.03)
            roues += cylindre_x(x - math.copysign(0.035, x), ROUE, z, ROUE + 0.025, 0.006)
    enfants = [
        vue("wagonnet_benne", benne, ROUILLE),
        vue("wagonnet_rebord", rebord, REBORD),
        vue("wagonnet_chassis", chassis, ACIER),
        vue("wagonnet_roues", roues, ACIER),
        glb.node("wagonnet_collider", mesh=glb.maillage("wagonnet_collider", boite(0.0, 0.58, 0.0, 0.45, 0.27, 0.64),
                                                         REBORD),
                 extras={"axion": {"role": "collider", "shape": "auto_box"}}),
        glb.node("bogie", translation=(0.0, ROUE, 0.0)),
    ]
    racine = glb.node("wagonnet", translation=(0.0, 0.0, 0.0), enfants=enfants)
    return glb.octets([glb.ordonner(racine)])


def trace(a, b, sens_a, sens_b, rayon=RAYON):
    """Les points d'une voie de ``a`` à ``b`` : une droite, ou le quart de cercle du tronc vers la branche gauche."""
    if sens_a == sens_b:
        pas = max(1, round(math.hypot(b[0] - a[0], b[1] - a[1]) / 0.5))
        return [(a[0] + (b[0] - a[0]) * k / pas, a[1] + (b[1] - a[1]) * k / pas) for k in range(pas + 1)]
    centre = (a[0] - rayon, a[1])
    pas = 28
    return [(centre[0] + rayon * math.cos(math.pi / 2 * k / pas), centre[1] - rayon * math.sin(math.pi / 2 * k / pas))
            for k in range(pas + 1)]


def module(points=None, rayon=RAYON, levier=(0.8, -5.6), socle=(-4.5, -7.0, 5.5, 7.5)):
    """Un module à aiguillage : ses points, le rayon de la branche gauche, le pied (x, z) du levier, et le socle —
    centre (x, z), demi-côtés (x, z)."""
    points = points or POINTS
    glb = Modele()
    voies = [("t0", "t1"), ("t1", "t2"), ("t2", "d1"), ("t2", "g1"), ("g1", "g2")]
    rails = []
    traverses = []
    for debut, fin in voies:
        (a, sens_a), (b, sens_b) = points[debut], points[fin]
        ligne = trace(a, b, sens_a, sens_b, rayon)
        for p, q in zip(ligne, ligne[1:]):
            dx, dz = q[0] - p[0], q[1] - p[1]
            longueur = math.hypot(dx, dz)
            nx, nz = -dz / longueur, dx / longueur
            for cote in (ECARTEMENT, -ECARTEMENT):
                rails += poutre((p[0] + nx * cote, p[1] + nz * cote), (q[0] + nx * cote, q[1] + nz * cote),
                                0.06, DESSUS, 0.025)
            milieu = ((p[0] + q[0]) / 2, (p[1] + q[1]) / 2)
            traverses += poutre((milieu[0] + nx * 0.45, milieu[1] + nz * 0.45),
                                (milieu[0] - nx * 0.45, milieu[1] - nz * 0.45), 0.0, 0.06, 0.08)
    # Le levier de l'aiguillage, jaune, au bord du tronc.
    lx, lz = levier
    levier = base.boite(lx, 0.25, lz, 0.06, 0.25, 0.06) + base.boite(lx, 0.52, lz, 0.12, 0.05, 0.12)
    sx, sz, demi_x, demi_z = socle
    socle = base.boite(sx, 0.012, sz, demi_x, 0.012, demi_z)
    enfants = [
        glb.node("module_rails", mesh=glb.maillage("module_rails", rails, RAIL)),
        glb.node("module_traverses", mesh=glb.maillage("module_traverses", traverses, BOIS)),
        glb.node("module_levier", mesh=glb.maillage("module_levier", levier, JAUNE)),
        glb.node("module_collider", mesh=glb.maillage("module_collider", socle, BOIS),
                 extras={"axion": {"role": "collider", "shape": "auto_box"}}),
    ]
    for nom, ((x, z), sens) in points.items():
        point = glb.node(nom, translation=(x, DESSUS, z))
        if sens == "x":
            glb.noeuds[point]["rotation"] = VERS_X
        enfants.append(point)
    racine = glb.node("module", translation=(0.0, 0.0, 0.0), enfants=enfants)
    return glb.octets([glb.ordonner(racine)])


def main():
    DOSSIER.mkdir(parents=True, exist_ok=True)
    for nom, octets in (("wagonnet_mine.glb", wagonnet()), ("module_aiguillage.glb", module())):
        chemin = DOSSIER / nom
        chemin.write_bytes(octets)
        print(f"{chemin.relative_to(RACINE)} : {len(octets)} octets")


if __name__ == "__main__":
    main()

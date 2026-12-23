"""Génère les deux exemples créateur des chenilles et de la charge portée (ADR-217, tranche 5, CAP-61, CAP-34).

- ``axion:example/crawler_excavator`` : une pelleteuse chenillée à tourelle et à godet. Deux chenilles à barbotin, tendeur,
  quatre galets suspendus et deux rouleaux de retour ; le conducteur la mène aux touches de conduite (gaz, frein,
  direction : la chenille intérieure ralentit, et à l'arrêt la direction seule la fait pivoter sur place) et mène la
  tourelle, la flèche, le balancier, le godet et le remplissage de ce dernier par cinq axes de son siège. Le godet
  porte une **charge** (``loads``) : plein, il pèse 1 200 kg, la machine s'enfonce sur ses galets et son centre de
  masse avance. La bande de chaque chenille est une **surface mobile** : elle entraîne ce qui se tient sur elle, à la
  vitesse que lit ``track.<nom>.speed``, et ses colliders ne tiennent pas la machine au sol (``ground_contact``).
- ``axion:example/crawler_dumper`` : une benne chenillée, trois galets par chenille. La benne bascule sur son charnière
  arrière ; sa charge, 3 000 kg au plus, suit le niveau de la variable ``chargement``.

Chaque modèle est un GLB : un node racine par corps, à sa pose de repos au monde (l'avant est −Z, §6.5), ses vues et ses
colliders ``auto_box`` en enfants ; le pivot d'un joint est l'origine de son node. La bande d'une chenille est un
seul maillage fermé, dont la coordonnée de texture V croît le long du brin du bas **vers l'avant**, d'un nombre entier
de tours : la texture s'y répète (les UV sortent de [0 ; 1]) et défile de ``track.<nom>.travel`` (``band``,
schéma 18). Tout est généré : géométrie, texture et définitions ; rien n'est copié d'un modèle de tiers (Apache-2.0).
Le script n'utilise que la bibliothèque standard et ne tire aucun hasard : deux exécutions écrivent les mêmes octets.
Usage, depuis la racine du dépôt :

    python tools/assets/exemple_chenilles.py
"""

import json
import math
import struct
import sys
import zlib
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import exemple_reducteur as base  # noqa: E402  (les boîtes)
import exemples_commandes as commandes  # noqa: E402  (le GLB à plusieurs corps, les barres et les tambours)

RACINE = Path(__file__).resolve().parents[2]
MODELES = commandes.MODELES
DEFINITIONS = commandes.DEFINITIONS
COLLIDES_WITH = commandes.COLLIDES_WITH
boite = base.boite
tambour_x = commandes.tambour_x

# Matériaux : jaune de chantier, orange de benne, acier, galets sombres, siège, repère orange, flanc de bande et la bande
# elle-même (texturée).
MATERIAUX = [
    ("jaune", [0.92, 0.7, 0.05, 1.0], 0.2, 0.55, None),
    ("orange", [0.9, 0.38, 0.06, 1.0], 0.2, 0.55, None),
    ("acier", [0.55, 0.57, 0.6, 1.0], 0.9, 0.3, None),
    ("galet", [0.14, 0.14, 0.16, 1.0], 0.5, 0.6, None),
    ("siege", [0.08, 0.18, 0.45, 1.0], 0.0, 0.8, None),
    ("repere", [0.95, 0.45, 0.05, 1.0], 0.0, 0.6, None),
    ("flanc", [0.1, 0.1, 0.11, 1.0], 0.4, 0.7, None),
    ("bande", [1.0, 1.0, 1.0, 1.0], 0.3, 0.7, None),
]
JAUNE, ORANGE, ACIER, GALET, SIEGE, REPERE, FLANC, BANDE = range(8)
TEXTURE_DE = {BANDE: 0}

# La texture de la bande : 16 × 64, une période de V de haut en bas. Un patin clair, une goupille sombre, un patin plus
# mat, un joint sombre ; les bords du patin plus sombres.
LARGEUR_TEXTURE = 16
HAUTEUR_TEXTURE = 64
BANDES_TEXTURE = [(0.00, 0.14, (28, 28, 30)), (0.14, 0.52, (150, 152, 158)), (0.52, 0.60, (40, 40, 44)),
                  (0.60, 1.00, (96, 98, 104))]


def png(largeur, hauteur, rgb):
    """Un PNG RVB 8 bits, sans entrelacement, filtre nul."""
    lignes = b"".join(b"\x00" + rgb[y * largeur * 3:(y + 1) * largeur * 3] for y in range(hauteur))

    def bloc(nom, donnees):
        return struct.pack(">I", len(donnees)) + nom + donnees + struct.pack(">I", zlib.crc32(nom + donnees))

    entete = struct.pack(">IIBBBBB", largeur, hauteur, 8, 2, 0, 0, 0)
    return b"\x89PNG\r\n\x1a\n" + bloc(b"IHDR", entete) + bloc(b"IDAT", zlib.compress(lignes, 9)) + bloc(b"IEND", b"")


def texture_de_bande():
    """Les patins d'une chenille : la rangée de pixels ``y`` est la coordonnée ``v = y / 64`` ; les bords en ``u`` sont plus
    sombres, comme le rebord d'un patin."""
    rgb = bytearray()
    for y in range(HAUTEUR_TEXTURE):
        v = (y + 0.5) / HAUTEUR_TEXTURE
        couleur = next(c for debut, fin, c in BANDES_TEXTURE if debut <= v < fin)
        for x in range(LARGEUR_TEXTURE):
            bord = x < 2 or x >= LARGEUR_TEXTURE - 2
            rgb += bytes(max(0, c - 40) if bord else c for c in couleur)
    return png(LARGEUR_TEXTURE, HAUTEUR_TEXTURE, bytes(rgb))


def moins(a, b):
    return tuple(x - y for x, y in zip(a, b))


def croix(a, b):
    return (a[1] * b[2] - a[2] * b[1], a[2] * b[0] - a[0] * b[2], a[0] * b[1] - a[1] * b[0])


def oriente(a, b, c, normale):
    """Le triangle ``(a, b, c)`` dans le sens qui tourne vers ``normale`` ; rend aussi s'il a été retourné."""
    n = croix(moins(b, a), moins(c, a))
    if sum(n[k] * normale[k] for k in range(3)) < 0:
        return (a, c, b, normale), True
    return (a, b, c, normale), False


class Modele(commandes.Commande):
    """Le GLB à plusieurs corps de ``exemples_commandes``, avec une texture répétée sur les maillages qui en portent."""

    generateur = "AXION tools/assets/exemple_chenilles.py"
    materiaux = MATERIAUX

    def __init__(self):
        super().__init__()
        self.vue_image = None

    def maillage_uv(self, nom, triangles, materiau, uv):
        """Un maillage dont chaque triangle porte ses trois coordonnées de texture ``uv[i] = ((u, v), (u, v), (u, v))``."""
        rang = self.maillage(nom, triangles, materiau)
        debut = len(self.donnees)
        for triple in uv:
            for u, v in triple:
                self.donnees += struct.pack("<2f", u, v)
        self.vues.append({"buffer": 0, "byteOffset": debut, "byteLength": len(self.donnees) - debut, "target": 34962})
        self.accesseurs.append({"bufferView": len(self.vues) - 1, "componentType": 5126, "count": 3 * len(uv),
                                "type": "VEC2"})
        self.maillages[rang]["primitives"][0]["attributes"]["TEXCOORD_0"] = len(self.accesseurs) - 1
        return rang

    def vue_uv(self, nom, triangles, materiau, uv):
        return self.node(nom, mesh=self.maillage_uv(nom, triangles, materiau, uv))

    def image(self, octets_png):
        """Pose l'image dans le tampon binaire, alignée sur 4 octets ; rend la vue."""
        while len(self.donnees) % 4:
            self.donnees.append(0)
        debut = len(self.donnees)
        self.donnees += octets_png
        self.vues.append({"buffer": 0, "byteOffset": debut, "byteLength": len(octets_png)})
        self.vue_image = len(self.vues) - 1

    def octets(self, racines):
        donnees = super().octets(racines)
        longueur = int.from_bytes(donnees[12:16], "little")
        document = json.loads(donnees[20:20 + longueur])
        for rang, texture in TEXTURE_DE.items():
            document["materials"][rang]["pbrMetallicRoughness"]["baseColorTexture"] = {"index": texture}
        document["images"] = [{"bufferView": self.vue_image, "mimeType": "image/png", "name": "bande"}]
        # La texture se répète : REPEAT sur les deux axes, mipmaps linéaires.
        document["samplers"] = [{"magFilter": 9729, "minFilter": 9987, "wrapS": 10497, "wrapT": 10497}]
        document["textures"] = [{"sampler": 0, "source": 0}]
        texte = json.dumps(document, separators=(",", ":")).encode("utf-8")
        texte += b" " * (-len(texte) % 4)
        binaire = donnees[20 + longueur + 8:]
        total = 12 + 8 + len(texte) + 8 + len(binaire)
        return (struct.pack("<4sII", b"glTF", 2, total) + struct.pack("<I4s", len(texte), b"JSON") + texte
                + struct.pack("<I4s", len(binaire), b"BIN\x00") + binaire)


# ---------------------------------------------------------------------------------------------------------------------
# Une chenille
# ---------------------------------------------------------------------------------------------------------------------

LARGEUR_BANDE = 0.5
EPAISSEUR_BANDE = 0.05
#: Un tour de texture vaut environ cette longueur de bande ; ``repeat`` est ajusté pour que la boucle compte un nombre entier de tours.
PAS_DE_TEXTURE = 0.25
#: Le pas des maillons dessinés (``band.pitch``) : le moteur l'ajuste pour que la boucle compte un nombre entier de maillons.
PAS_DU_MAILLON = 0.2
#: La course du tendeur (``idler.travel``), en mètres.
COURSE_DU_TENDEUR = 0.12


def enveloppe(roues, marge):
    """L'enveloppe convexe des cercles ``(z, y, r)`` grossis de ``marge`` : la boucle de la bande, dans le plan (z, y),
    parcourue de façon que son brin du bas aille vers −Z (l'avant)."""
    points = []
    for z, y, r in roues:
        for k in range(36):
            a = 2 * math.pi * k / 36
            points.append((round(z + (r + marge) * math.cos(a), 6), round(y + (r + marge) * math.sin(a), 6)))
    points = sorted(set(points))

    def tourne(o, a, b):
        return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])

    bas, haut = [], []
    for p in points:
        while len(bas) >= 2 and tourne(bas[-2], bas[-1], p) <= 0:
            bas.pop()
        bas.append(p)
    for p in reversed(points):
        while len(haut) >= 2 and tourne(haut[-2], haut[-1], p) <= 0:
            haut.pop()
        haut.append(p)
    contour = bas[:-1] + haut[:-1]  # sens trigonométrique : le brin du bas va vers +z
    contour.reverse()  # le brin du bas va vers −z
    return contour


def bande_de_chenille(glb, nom, x, roues):
    """Le maillage fermé de la bande, centré en ``x`` ; rend ``(node, repeat)``, ``repeat`` en mètres de bande par tour de
    texture."""
    contour = enveloppe(roues, EPAISSEUR_BANDE / 2)
    n = len(contour)
    # Normale sortante de chaque segment (le contour est parcouru dans le sens horaire vu de +X : le dehors est à gauche).
    segments = []
    for i in range(n):
        p, q = contour[i], contour[(i + 1) % n]
        dz, dy = q[0] - p[0], q[1] - p[1]
        longueur = math.hypot(dz, dy)
        segments.append((-dy / longueur, dz / longueur, longueur))  # (nz, ny, longueur)
    # Abscisse curviligne de chaque point, et son facteur pour fermer la boucle sur un nombre entier de tours.
    s = [0.0]
    for _, _, longueur in segments:
        s.append(s[-1] + longueur)
    total = s[-1]
    tours = max(1, round(total / PAS_DE_TEXTURE))
    repeat = total / tours
    # Les normales aux sommets : la moyenne des deux segments voisins, pour la face intérieure décalée.
    interieur = []
    for i in range(n):
        a, b = segments[i - 1], segments[i]
        nz, ny = a[0] + b[0], a[1] + b[1]
        norme = math.hypot(nz, ny)
        interieur.append((contour[i][0] - EPAISSEUR_BANDE * nz / norme, contour[i][1] - EPAISSEUR_BANDE * ny / norme))
    demi = LARGEUR_BANDE / 2
    triangles, uv = [], []

    def point(xx, c):
        return (xx, c[1], c[0])

    def quad(a, b, c, d, normale, ua, ub, uc, ud):
        for sommets, uvs in (((a, b, c), (ua, ub, uc)), ((a, c, d), (ua, uc, ud))):
            triangle, retourne = oriente(*sommets, normale)
            triangles.append(triangle)
            if retourne:
                uv.append((uvs[0], uvs[2], uvs[1]))
            else:
                uv.append(uvs)

    for i in range(n):
        j = (i + 1) % n
        v0, v1 = s[i] * tours / total, s[i + 1] * tours / total
        nz, ny, _ = segments[i]
        normale = (0.0, ny, nz)
        # Dessus de la bande (la texture).
        quad(point(-demi, contour[i]), point(demi, contour[i]), point(demi, contour[j]), point(-demi, contour[j]),
             normale, (0.0, v0), (1.0, v0), (1.0, v1), (0.0, v1))
        # Dessous, à l'intérieur de la boucle.
        quad(point(-demi, interieur[i]), point(demi, interieur[i]), point(demi, interieur[j]),
             point(-demi, interieur[j]), (0.0, -ny, -nz), (0.0, v0), (1.0, v0), (1.0, v1), (0.0, v1))
        # Les deux tranches, du rebord extérieur au rebord intérieur, sur le bord clair de la texture.
        for cote, xx in ((1.0, demi), (-1.0, -demi)):
            quad(point(xx, contour[i]), point(xx, contour[j]), point(xx, interieur[j]), point(xx, interieur[i]),
                 (cote, 0.0, 0.0), (0.03, v0), (0.03, v1), (0.03, v1), (0.03, v0))
    node = glb.vue_uv(nom, triangles, BANDE, uv)
    glb.noeuds[node]["translation"] = [x, 0.0, 0.0]
    return node, repeat


def repere_de_roue(rayon, cote):
    """Une barre claire sur la face extérieure d'une roue : elle montre qu'elle tourne."""
    return boite(cote * (0.1 + 0.012), rayon / 2, 0.0, 0.012, rayon / 2 - 0.03, 0.03)


def roue_nodes(glb, nom, centre, rayon, demi_longueur, cote, materiau=GALET):
    """Un node de roue au centre de la roue : un tambour d'axe X et son repère."""
    return glb.node(nom, translation=centre, enfants=[
        glb.vue(f"{nom}_corps", tambour_x(rayon, demi_longueur, 14), materiau),
        glb.vue(f"{nom}_repere", repere_de_roue(rayon, cote), REPERE),
    ])


class Dimensions:
    """Les mesures d'un train de chenilles, en mètres, au monde, à la pose de repos."""

    def __init__(self, voie, galets_z, barbotin, tendeur, rouleaux):
        self.voie = voie
        self.galets_z = galets_z
        self.rayon_galet = 0.3
        self.barbotin = barbotin  # (z, y, r)
        self.tendeur = tendeur  # (z, y, r)
        self.rouleaux = rouleaux  # [(z, y, r)]

    def roues(self):
        return ([self.tendeur, self.barbotin]
                + [(z, self.rayon_galet, self.rayon_galet) for z in self.galets_z])


def chenilles_nodes(glb, dim, cotes=(("g", -1), ("d", 1))):
    """Les nodes des deux trains : bande, barbotin, tendeur, galets, rouleaux, et le collider de la bande. Rend
    ``(nodes, repeat)``."""
    nodes = []
    repeat = None
    for lettre, signe in cotes:
        x = signe * dim.voie / 2
        bande, repeat = bande_de_chenille(glb, f"chenille_{lettre}", x, dim.roues())
        nodes.append(bande)
        # Le maillon (ADR-217 D6.2) : le repère de son node, -Z le long de la bande et +Y vers l'extérieur de la boucle ;
        # le moteur le pose tous les ``PAS_DU_MAILLON`` blocs le long du tracé, de près (sa copie au repos est cachée).
        nodes.append(glb.vue(f"maillon_{lettre}",
                             boite(0.0, EPAISSEUR_BANDE / 2 + 0.005, 0.0, LARGEUR_BANDE / 2, EPAISSEUR_BANDE / 2,
                                   PAS_DU_MAILLON / 2 - 0.012)
                             + boite(0.0, EPAISSEUR_BANDE + 0.017, 0.0, LARGEUR_BANDE / 2 - 0.03, 0.012, 0.022),
                             GALET, translation=[x, 0.0, 0.0]))
        z, y, r = dim.barbotin
        nodes.append(roue_nodes(glb, f"barbotin_{lettre}", (x, y, z), r, 0.16, signe, ACIER))
        z, y, r = dim.tendeur
        nodes.append(roue_nodes(glb, f"tendeur_{lettre}", (x, y, z), r, 0.16, signe, ACIER))
        for rang, z in enumerate(dim.galets_z, start=1):
            nodes.append(roue_nodes(glb, f"galet_{lettre}{rang}", (x, dim.rayon_galet, z), dim.rayon_galet, 0.12, signe))
        for rang, (z, y, r) in enumerate(dim.rouleaux, start=1):
            nodes.append(roue_nodes(glb, f"rouleau_{lettre}{rang}", (x, y, z), r, 0.12, signe))
        # La bande est aussi un collider : un flanc qui heurte, un dessus qui porte (la surface mobile) ; son dessous ne
        # tient pas la machine au sol, ce sont les galets (ground_contact: false).
        haut = max(y + r for _, y, r in dim.roues())
        z_min = min(z - r for z, _, r in dim.roues())
        z_max = max(z + r for z, _, r in dim.roues())
        nodes.append(glb.collider(f"bande_{lettre}_collider",
                                  boite(x, (haut + 0.05) / 2 + 0.05, (z_min + z_max) / 2, LARGEUR_BANDE / 2,
                                        (haut - 0.05) / 2, (z_max - z_min) / 2)))
    return nodes, repeat


def description_chenille(lettre, dim, nom, suspension, inertie, par_intervalle=1):
    """La déclaration JSON d'une chenille (``vehicle.tracks.list``)."""
    z_b, _, r_b = dim.barbotin
    _, _, r_t = dim.tendeur
    return {
        "name": nom,
        "sprocket": {"node": f"barbotin_{lettre}", "radius": r_b},
        "idler": {"node": f"tendeur_{lettre}", "radius": r_t, "travel": COURSE_DU_TENDEUR},
        "road_wheels": [{"node": f"galet_{lettre}{rang}", "radius": dim.rayon_galet, "suspension": dict(suspension)}
                        for rang in range(1, len(dim.galets_z) + 1)],
        "return_rollers": [{"node": f"rouleau_{lettre}{rang}", "radius": r}
                           for rang, (_, _, r) in enumerate(dim.rouleaux, start=1)],
        "inertia": inertie,
        "samples_per_gap": par_intervalle,
    }


def surface_de_bande(lettre, nom):
    """La surface mobile de la bande : ce qui se tient dessus avance à la vitesse de la chenille (``track.<nom>.speed``,
    en blocs par seconde, sur la vitesse maximale d'une surface, 40) ; ses colliders ne tiennent pas le sol."""
    return {"name": f"bande_{lettre}", "node": f"bande_{lettre}_collider", "velocity": [0.0, 0.0, -40.0],
            "max_angle": 0.6, "ground_contact": False,
            "command": {"source": f"track.{nom}.speed", "scale": 1.0 / 40.0}}


def suspension(rest, travel, raideur, amortissement, force):
    return {"rest_length": rest, "max_travel": travel, "stiffness": raideur, "damping_compression": amortissement,
            "damping_rebound": amortissement * 1.2, "max_force": force}


def servo(max_force, rigidite, amortissement, vitesse, variable, echelle=None):
    commande = {"source": f"var.{variable}"}
    if echelle is not None:
        commande["scale"] = echelle
    return {"target": 0.0, "stiffness": rigidite, "damping": amortissement, "max_force": max_force,
            "max_speed": vitesse, "command": {"target": commande}}


def ecrire(nom, glb_octets, definition):
    MODELES.mkdir(parents=True, exist_ok=True)
    DEFINITIONS.mkdir(parents=True, exist_ok=True)
    (MODELES / f"{nom}.glb").write_bytes(glb_octets)
    (DEFINITIONS / f"{nom}.json").write_text(json.dumps(definition, indent=2, ensure_ascii=False) + "\n",
                                             encoding="utf-8", newline="\n")


def groupe_motopropulseur(couple, gears, tr_min_max):
    """Moteur diesel à gros couple bas, boîte automatique : une chenille motrice vaut une roue motrice (ADR-217 D3)."""
    return {
        "engine": {"torque_curve": [[0, 0], [900, couple * 0.8], [1800, couple], [2400, couple * 0.85],
                                    [2800, couple * 0.6]],
                   "idle_rpm": 900, "max_rpm": 2800, "inertia": 1.2, "braking_torque": couple * 0.15},
        "transmission": {"type": "automatic", "gears": gears, "final_drive": 5.5, "shift_time": 0.4,
                         "auto_shift_up_rpm": tr_min_max[1], "auto_shift_down_rpm": tr_min_max[0],
                         "efficiency": 0.85},
    }


# ---------------------------------------------------------------------------------------------------------------------
# La pelleteuse chenillée
# ---------------------------------------------------------------------------------------------------------------------

PELLE = Dimensions(
    voie=2.1, galets_z=[-0.8, -0.27, 0.27, 0.8], barbotin=(1.3, 0.58, 0.36), tendeur=(-1.35, 0.5, 0.30),
    rouleaux=[(-0.4, 0.78, 0.09), (0.4, 0.82, 0.09)])

# Les pivots, au monde, à la pose de repos : la tourelle sur le châssis, la flèche à l'avant de la tourelle, le balancier à
# son bout, le godet au pied du balancier. Le sol est à y = 0.
PIVOT_TOURELLE = (0.0, 0.95, 0.0)
PIVOT_FLECHE = (0.0, 1.75, -0.6)
LONGUEUR_FLECHE = 2.3
PIVOT_BALANCIER = (0.0, PIVOT_FLECHE[1], PIVOT_FLECHE[2] - LONGUEUR_FLECHE)
LONGUEUR_BALANCIER = 1.2
PIVOT_GODET = (0.0, PIVOT_BALANCIER[1] - LONGUEUR_BALANCIER, PIVOT_BALANCIER[2])
SIEGE_PELLE = (0.35, 1.3, 0.25)
LIMITES_FLECHE = (-0.1, 0.9)
LIMITES_BALANCIER = (-0.8, 0.9)
LIMITES_GODET = (-0.6, 1.0)
MASSE_GODET_PLEIN = 1200.0


def pelle_modele():
    glb = Modele()
    glb.image(texture_de_bande())
    chenilles, repeat = chenilles_nodes(glb, PELLE)
    # Le châssis : le cadre entre les chenilles, la couronne de la tourelle.
    cadre = boite(0.0, 0.65, 0.0, 0.8, 0.15, 1.25) + boite(0.0, 0.88, 0.0, 0.6, 0.07, 0.6)
    chassis = glb.node("chenillee", translation=(0.0, 0.0, 0.0), enfants=[
        glb.vue("chenillee_cadre", cadre, FLANC), glb.collider("chenillee_collider", boite(0.0, 0.7, 0.0, 0.8, 0.25, 1.25)),
    ] + chenilles)

    # La tourelle : la cabine, le contrepoids, le siège ; son origine est le pivot de la couronne.
    cabine = (boite(0.0, 0.35, 0.0, 0.9, 0.1, 1.3) + boite(0.35, 1.0, 0.25, 0.45, 0.05, 0.6)
              + boite(-0.05, 0.75, 0.25, 0.04, 0.4, 0.6) + boite(0.8, 0.75, 0.25, 0.04, 0.4, 0.6)
              + boite(0.35, 0.75, 0.82, 0.45, 0.4, 0.04))
    contrepoids = boite(0.0, 0.62, 1.05, 0.85, 0.5, 0.32)
    mat = boite(0.0, 0.5, -0.45, 0.28, 0.5, 0.2)
    siege = boite(0.0, 0.0, 0.0, 0.22, 0.05, 0.22) + boite(0.0, 0.3, 0.2, 0.22, 0.3, 0.03)
    tourelle = glb.node("tourelle", translation=PIVOT_TOURELLE, enfants=[
        glb.vue("tourelle_cabine", cabine, JAUNE), glb.vue("tourelle_contrepoids", contrepoids + mat, ORANGE),
        glb.node("siege_pelle_vue", translation=(SIEGE_PELLE[0], SIEGE_PELLE[1] - 0.95 - 0.25, SIEGE_PELLE[2]),
                 mesh=glb.maillage("siege_pelle_vue", siege, SIEGE)),
        glb.collider("tourelle_collider", boite(0.0, 0.6, 0.45, 0.9, 0.4, 0.95)),
        glb.node("siege", translation=(SIEGE_PELLE[0], SIEGE_PELLE[1] - PIVOT_TOURELLE[1], SIEGE_PELLE[2])),
    ])

    # La flèche, le balancier, le godet : comme l'exemple de la pelleteuse fixe, plus fortes.
    fleche_vue = boite(0.0, 0.0, -LONGUEUR_FLECHE / 2, 0.14, 0.18, LONGUEUR_FLECHE / 2)
    verin = commandes.barre((0.0, -0.5, -0.4), (0.0, 0.0, -1.3), 0.05, 0.05)
    fleche = glb.node("fleche", translation=PIVOT_FLECHE, enfants=[
        glb.vue("fleche_vue", fleche_vue, JAUNE), glb.vue("fleche_verin", verin, ACIER),
        glb.collider("fleche_collider", fleche_vue)])
    balancier_vue = boite(0.0, -LONGUEUR_BALANCIER / 2, 0.0, 0.1, LONGUEUR_BALANCIER / 2, 0.12)
    balancier = glb.node("balancier", translation=PIVOT_BALANCIER, enfants=[
        glb.vue("balancier_vue", balancier_vue, JAUNE), glb.collider("balancier_collider", balancier_vue)])
    cuve = (boite(0.0, -0.42, -0.45, 0.4, 0.03, 0.45) + boite(-0.38, -0.15, -0.45, 0.03, 0.3, 0.45)
            + boite(0.38, -0.15, -0.45, 0.03, 0.3, 0.45) + boite(0.0, -0.15, -0.03, 0.4, 0.3, 0.03))
    dents = (boite(-0.3, -0.45, -0.92, 0.04, 0.05, 0.05) + boite(0.0, -0.45, -0.92, 0.04, 0.05, 0.05)
             + boite(0.3, -0.45, -0.92, 0.04, 0.05, 0.05))
    godet = glb.node("godet", translation=PIVOT_GODET, enfants=[
        glb.vue("godet_cuve", cuve, JAUNE), glb.vue("godet_dents", dents, ACIER),
        glb.collider("godet_collider", boite(0.0, -0.15, -0.45, 0.4, 0.3, 0.45))])
    modele = glb.octets(glb.ordonner_racines([chassis, tourelle, fleche, balancier, godet]))
    return modele, repeat


def pelle_definition(repeat):
    axe = [1, 0, 0]
    susp = suspension(0.15, 0.15, 70.0, 10.0, 60000.0)
    return {
        "schema": 18,
        "asset": "axion:models/example/crawler_excavator.glb",
        "kind": "vehicle",
        "physics": {"collision_group": "assembly", "collides_with": COLLIDES_WITH},
        "bodies": [
            {"name": "chassis", "root_node": "chenillee", "mass": 6000.0},
            {"name": "tourelle", "root_node": "tourelle", "mass": 2200.0},
            {"name": "fleche", "root_node": "fleche", "mass": 400.0},
            {"name": "balancier", "root_node": "balancier", "mass": 250.0},
            {"name": "godet", "root_node": "godet", "mass": 220.0},
        ],
        "joints": [
            {"name": "azimut", "type": "revolute", "a": "chassis", "b_node": "tourelle", "anchor": [0, 0, 0],
             "axis": [0, 1, 0], "motor": servo(60000, 400000, 90000, 0.8, "azimut", math.pi)},
            {"name": "fleche", "type": "revolute", "a": "tourelle", "b_node": "fleche", "anchor": [0, 0, 0],
             "axis": axe, "limits": list(LIMITES_FLECHE),
             "motor": servo(90000, 600000, 120000, 0.5, "fleche")},
            {"name": "balancier", "type": "revolute", "a": "fleche", "b_node": "balancier", "anchor": [0, 0, 0],
             "axis": axe, "limits": list(LIMITES_BALANCIER),
             "motor": servo(45000, 260000, 50000, 0.7, "balancier")},
            {"name": "godet", "type": "revolute", "a": "balancier", "b_node": "godet", "anchor": [0, 0, 0],
             "axis": axe, "limits": list(LIMITES_GODET),
             "motor": servo(16000, 90000, 18000, 1.0, "godet")},
        ],
        "powertrain": groupe_motopropulseur(900.0, [-5.0, 0.0, 6.0, 4.5], (1200, 2500)),
        "brakes": {"max_torque_front": 14000.0, "max_torque_rear": 14000.0, "handbrake_torque": 20000.0},
        "aero": {"drag_coefficient": 1.0, "frontal_area": 4.0},
        "variables": {
            "azimut": {"type": "float", "min": -1, "max": 1, "persist": True, "write": "seat"},
            "fleche": {"type": "float", "min": LIMITES_FLECHE[0], "max": LIMITES_FLECHE[1], "persist": True,
                       "write": "seat"},
            "balancier": {"type": "float", "min": LIMITES_BALANCIER[0], "max": LIMITES_BALANCIER[1],
                          "persist": True, "write": "seat"},
            "godet": {"type": "float", "min": LIMITES_GODET[0], "max": LIMITES_GODET[1], "persist": True,
                      "write": "seat"},
            "remplissage": {"type": "float", "min": 0, "max": 1, "persist": True, "write": "seat"},
        },
        "vehicle": {"tracks": {
            "steering": {"mode": "differential", "max_torque": 26000.0, "pivot": True, "pivot_speed": 1.2},
            "list": [dict(description_chenille(lettre, PELLE, nom, susp, 25.0),
                          band={"node": f"chenille_{lettre}", "repeat": round(repeat, 5), "reverse": False,
                                "link": f"maillon_{lettre}", "pitch": PAS_DU_MAILLON})
                     for lettre, nom in (("g", "gauche"), ("d", "droite"))]}},
        "moving_surfaces": [surface_de_bande("g", "gauche"), surface_de_bande("d", "droite")],
        "loads": [{"name": "godet", "node": "godet", "max_mass": MASSE_GODET_PLEIN, "size": [0.7, 0.3, 0.8],
                   "shift": [0.0, 0.15, -0.45], "command": {"source": "var.remplissage"}}],
        "seats": [{"name": "conducteur", "node": "siege", "role": "driver",
                   "exit_offsets": [[-1.9, 0.0, 0.3], [1.9, 0.0, 0.3]],
                   "controls": ["throttle", "brake", "steer"],
                   "axes": [
                       {"name": "azimut", "variable": "azimut", "mode": "progressive", "rate": 0.5, "up": 1,
                        "down": 2, "label": "axion.example.crawler.azimut"},
                       {"name": "fleche", "variable": "fleche", "mode": "progressive", "rate": 0.5, "up": 3,
                        "down": 4, "label": "axion.example.excavator.fleche"},
                       {"name": "balancier", "variable": "balancier", "mode": "progressive", "rate": 0.6, "up": 5,
                        "down": 6, "label": "axion.example.excavator.balancier"},
                       {"name": "godet", "variable": "godet", "mode": "progressive", "rate": 0.8, "up": 7,
                        "down": 8, "label": "axion.example.excavator.godet"},
                       {"name": "remplissage", "variable": "remplissage", "mode": "progressive", "rate": 0.5,
                        "up": 9, "down": 10, "label": "axion.example.crawler.remplissage"},
                   ]}],
        "interaction": [{"node": "tourelle", "action": "sit", "seat": "conducteur"}],
        "dashboard": {"default": False, "seats": ["conducteur"], "gauges": [
            {"name": "vitesse", "kind": "bar", "source": "vehicle.speed", "min": 0, "max": 5,
             "label": "axion.example.crawler.vitesse", "anchor": "bottom_left"},
            {"name": "charge", "kind": "bar", "source": "load.godet.mass", "min": 0, "max": MASSE_GODET_PLEIN,
             "label": "axion.example.crawler.charge", "anchor": "bottom_right"},
        ]},
    }


# ---------------------------------------------------------------------------------------------------------------------
# La benne chenillée
# ---------------------------------------------------------------------------------------------------------------------

BENNE = Dimensions(
    voie=2.0, galets_z=[-0.7, 0.0, 0.7], barbotin=(1.15, 0.55, 0.33), tendeur=(-1.2, 0.48, 0.29),
    rouleaux=[(0.0, 0.77, 0.08)])
CHARNIERE_BENNE = (0.0, 1.05, 1.25)
MASSE_BENNE_PLEINE = 3000.0
LIMITES_BASCULE = (0.0, 1.0)


def benne_modele():
    glb = Modele()
    glb.image(texture_de_bande())
    chenilles, repeat = chenilles_nodes(glb, BENNE)
    cadre = boite(0.0, 0.62, 0.0, 0.75, 0.14, 1.45)
    cabine = (boite(0.0, 1.0, -0.8, 0.55, 0.3, 0.4) + boite(0.0, 1.35, -0.8, 0.6, 0.05, 0.45))
    siege = boite(0.0, 0.0, 0.0, 0.22, 0.05, 0.22) + boite(0.0, 0.3, 0.2, 0.22, 0.3, 0.03)
    porteur = glb.node("porteur", translation=(0.0, 0.0, 0.0), enfants=[
        glb.vue("porteur_cadre", cadre, FLANC), glb.vue("porteur_cabine", cabine, JAUNE),
        glb.node("siege_benne_vue", translation=(0.0, 0.95, -0.8), mesh=glb.maillage("siege_benne_vue", siege, SIEGE)),
        glb.collider("porteur_collider", boite(0.0, 0.7, 0.0, 0.75, 0.22, 1.45)),
        glb.collider("porteur_collider_cabine", boite(0.0, 1.0, -0.8, 0.55, 0.3, 0.4)),
        glb.node("siege", translation=(0.0, 1.0, -0.8)),
        # L'attelage à l'arrière du cadre : un engin chenillé tire ce qu'on y accroche (ADR-171, ADR-217 D8).
        glb.node("attelage", translation=(0.0, 0.7, 1.6), extras={"axion": {"role": "socket"}}),
    ] + chenilles)

    # La benne : un fond et trois parois (la quatrième, devant, est la cabine ; derrière, la ridelle s'ouvre en basculant).
    # Son origine est la charnière arrière ; la benne s'étend vers l'avant (−Z).
    fond = boite(0.0, 0.0, -1.2, 0.95, 0.04, 1.2)
    parois = (boite(-0.93, 0.35, -1.2, 0.03, 0.35, 1.2) + boite(0.93, 0.35, -1.2, 0.03, 0.35, 1.2)
              + boite(0.0, 0.35, -2.38, 0.95, 0.35, 0.03))
    benne = glb.node("benne", translation=CHARNIERE_BENNE, enfants=[
        glb.vue("benne_fond", fond, ORANGE), glb.vue("benne_parois", parois, ORANGE),
        glb.collider("benne_collider_fond", fond),
        glb.collider("benne_collider_gauche", boite(-0.93, 0.35, -1.2, 0.03, 0.35, 1.2)),
        glb.collider("benne_collider_droite", boite(0.93, 0.35, -1.2, 0.03, 0.35, 1.2)),
        glb.collider("benne_collider_avant", boite(0.0, 0.35, -2.38, 0.95, 0.35, 0.03)),
    ])
    modele = glb.octets(glb.ordonner_racines([porteur, benne]))
    return modele, repeat


def benne_definition(repeat):
    susp = suspension(0.15, 0.15, 160.0, 14.0, 70000.0)
    return {
        "schema": 18,
        "asset": "axion:models/example/crawler_dumper.glb",
        "kind": "vehicle",
        "physics": {"collision_group": "assembly", "collides_with": COLLIDES_WITH},
        "bodies": [
            {"name": "porteur", "root_node": "porteur", "mass": 3500.0},
            {"name": "benne", "root_node": "benne", "mass": 700.0},
        ],
        "joints": [
            {"name": "benne", "type": "revolute", "a": "porteur", "b_node": "benne", "anchor": [0, 0, 0],
             "axis": [1, 0, 0], "limits": list(LIMITES_BASCULE),
             "motor": servo(70000, 500000, 100000, 0.35, "bascule")},
        ],
        "powertrain": groupe_motopropulseur(700.0, [-5.0, 0.0, 6.0, 4.5], (1200, 2500)),
        "brakes": {"max_torque_front": 9000.0, "max_torque_rear": 9000.0, "handbrake_torque": 14000.0},
        "aero": {"drag_coefficient": 0.9, "frontal_area": 3.5},
        "variables": {
            "bascule": {"type": "float", "min": LIMITES_BASCULE[0], "max": LIMITES_BASCULE[1], "persist": True,
                        "write": "seat"},
            "chargement": {"type": "float", "min": 0, "max": 1, "persist": True, "write": "seat"},
        },
        "vehicle": {"tracks": {
            "steering": {"mode": "differential", "max_torque": 16000.0, "pivot": True, "pivot_speed": 1.2},
            "list": [dict(description_chenille(lettre, BENNE, nom, susp, 18.0),
                          band={"node": f"chenille_{lettre}", "repeat": round(repeat, 5), "reverse": False,
                                "link": f"maillon_{lettre}", "pitch": PAS_DU_MAILLON})
                     for lettre, nom in (("g", "gauche"), ("d", "droite"))]}},
        "moving_surfaces": [surface_de_bande("g", "gauche"), surface_de_bande("d", "droite")],
        "sockets": [{"name": "attelage", "accepts": ["hitch", "rope"], "tag": "ball_50",
                     "max_force": 60000.0, "hitch": {"cone": 40.0}}],
        "loads": [{"name": "benne", "node": "benne", "max_mass": MASSE_BENNE_PLEINE, "size": [1.7, 0.5, 2.2],
                   "shift": [0.0, 0.3, -1.2], "command": {"source": "var.chargement"}}],
        "seats": [{"name": "conducteur", "node": "siege", "role": "driver",
                   "exit_offsets": [[-1.7, 0.0, -0.8], [1.7, 0.0, -0.8]],
                   "controls": ["throttle", "brake", "steer"],
                   "axes": [
                       {"name": "bascule", "variable": "bascule", "mode": "progressive", "rate": 0.4, "up": 1,
                        "down": 2, "label": "axion.example.crawler.bascule"},
                       {"name": "chargement", "variable": "chargement", "mode": "progressive", "rate": 0.4,
                        "up": 3, "down": 4, "label": "axion.example.crawler.chargement"},
                   ]}],
        "interaction": [{"node": "porteur", "action": "sit", "seat": "conducteur"}],
        "dashboard": {"default": False, "seats": ["conducteur"], "gauges": [
            {"name": "vitesse", "kind": "bar", "source": "vehicle.speed", "min": 0, "max": 5,
             "label": "axion.example.crawler.vitesse", "anchor": "bottom_left"},
            {"name": "charge", "kind": "bar", "source": "load.benne.mass", "min": 0, "max": MASSE_BENNE_PLEINE,
             "label": "axion.example.crawler.charge", "anchor": "bottom_right"},
        ]},
    }


def main():
    modele, repeat = pelle_modele()
    ecrire("crawler_excavator", modele, pelle_definition(repeat))
    modele, repeat = benne_modele()
    ecrire("crawler_dumper", modele, benne_definition(repeat))


if __name__ == "__main__":
    main()

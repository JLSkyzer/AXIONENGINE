"""Génère le contenu d'essai des scènes de casse de M6 (vision V7 d'ADR-231), joué par ``FilmDeLaCasse``.

Des engins reconnaissables, assez subdivisés pour que leur tôle se plie joliment :

- ``axion:test/casse/camion`` : un camion de 20 t, cabine avancée, pare-chocs et plateau ;
- ``axion:test/casse/voiture`` : une berline de 1,2 t (capot, habitacle, coffre) ;
- ``axion:test/casse/char`` : un char à chenilles de 36 t ;
- ``axion:test/casse/pelle`` : la pelleteuse chenillée des exemples, au godet en tôle ;
- ``axion:test/casse/presse`` : un bâti fixe et un plateau mené par un vérin ;
- ``axion:test/casse/avion`` : un petit monoplan aux ailes en tôle ;
- ``axion:test/casse/coque`` : une coque de 60 m à étrave ;
- ``axion:test/casse/epave_*`` : la berline, le camion et l'avion nés déjà cabossés (``initial_state``).

Tout est généré : géométrie et definitions ; rien n'est copié d'un modèle de tiers (Apache-2.0). Bibliothèque
standard seule, aucun hasard : deux exécutions écrivent les mêmes octets. Usage, depuis la racine du dépôt :

    python tools/assets/casse.py
"""

import json
import math
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import exemple_chenilles as chenilles  # noqa: E402  (les trains de chenilles et la texture de la bande)
import exemples_commandes as commandes  # noqa: E402  (le GLB à plusieurs corps)
import exemple_reducteur as base  # noqa: E402  (les boîtes)

RACINE = Path(__file__).resolve().parents[2]
MODELES = RACINE / "content/test/axion/models/test/casse"
DEFINITIONS = RACINE / "content/test/axion/definitions/test/casse"
COLLIDES_WITH = commandes.COLLIDES_WITH

# Les couleurs : la carrosserie, les vitres, l'acier, le caoutchouc, les phares ; la palette des chenilles est à part.
MATERIAUX = [
    ("rouge", [0.62, 0.05, 0.04, 1.0], 0.35, 0.45, None),
    ("bleu", [0.04, 0.16, 0.55, 1.0], 0.35, 0.45, None),
    ("jaune", [0.92, 0.68, 0.04, 1.0], 0.2, 0.55, None),
    ("blanc", [0.82, 0.82, 0.8, 1.0], 0.2, 0.55, None),
    ("vitre", [0.05, 0.09, 0.13, 1.0], 0.6, 0.15, None),
    ("acier", [0.28, 0.29, 0.31, 1.0], 0.8, 0.45, None),
    ("gomme", [0.04, 0.04, 0.045, 1.0], 0.0, 0.9, None),
    ("phare", [0.95, 0.9, 0.6, 1.0], 0.0, 0.3, None),
    ("kaki", [0.2, 0.25, 0.1, 1.0], 0.2, 0.7, None),
    ("antirouille", [0.32, 0.08, 0.05, 1.0], 0.2, 0.7, None),
]
ROUGE, BLEU, JAUNE, BLANC, VITRE, ACIER, GOMME, PHARE, KAKI, ANTIROUILLE = range(10)


class Glb(commandes.Commande):
    """Le GLB d'un engin : plusieurs pièces, chacune avec sa vue et ses colliders."""

    generateur = "AXION tools/assets/casse.py"
    materiaux = MATERIAUX

    def piece(self, nom, triangles, materiau, colliders, enfants=(), extras_part=None, translation=None):
        """Une pièce : sa vue (``nom``), ses colliders ``auto_box`` en enfants, et d'autres vues."""
        noeuds = [self.collider(f"{nom}_collider{rang}", forme) for rang, forme in enumerate(colliders)]
        noeuds.extend(enfants)
        extras = {"axion": {"part": nom, **(extras_part or {})}}
        return self.node(nom, translation=translation, mesh=self.maillage(nom, triangles, materiau), enfants=noeuds,
                         extras=extras)

    def fini(self, racine):
        """Range les nodes depuis ``racine`` et rend le GLB."""
        return self.octets(self.ordonner_racines([racine]))


TOLE = {"material": "axion:sheet_metal", "deform_region": {"mode": "shell", "thickness": 0.003}}


def lerp(a, b, t):
    return tuple(x + (y - x) * t for x, y in zip(a, b))


def face(a, b, c, d, centre, pas):
    """Une face ``a b c d`` (bilinéaire) en carreaux de côté ``pas`` au plus, tournée à l'opposé de ``centre``."""
    largeur = max(math.dist(a, b), math.dist(d, c))
    hauteur = max(math.dist(a, d), math.dist(b, c))
    nu, nv = max(1, math.ceil(largeur / pas)), max(1, math.ceil(hauteur / pas))
    point = [[lerp(lerp(a, b, i / nu), lerp(d, c, i / nu), j / nv) for j in range(nv + 1)] for i in range(nu + 1)]
    triangles = []
    for i in range(nu):
        for j in range(nv):
            p, q, r, s = point[i][j], point[i + 1][j], point[i + 1][j + 1], point[i][j + 1]
            for trio in ((p, q, r), (p, r, s)):
                n = chenilles.croix(chenilles.moins(trio[1], trio[0]), chenilles.moins(trio[2], trio[0]))
                longueur = math.sqrt(sum(v * v for v in n))
                if longueur < 1e-9:
                    continue
                n = tuple(v / longueur for v in n)
                milieu = tuple(sum(v[k] for v in trio) / 3 for k in range(3))
                if sum((milieu[k] - centre[k]) * n[k] for k in range(3)) < 0:
                    trio = (trio[0], trio[2], trio[1])
                    n = tuple(-v for v in n)
                triangles.append((*trio, n))
    return triangles


def solide(coins, pas):
    """Un hexaèdre par ses huit coins : ``coins[x][y][z]`` avec 0 le côté bas et 1 le côté haut de chaque axe."""
    centre = tuple(sum(coins[i][j][k][a] for i in (0, 1) for j in (0, 1) for k in (0, 1)) / 8 for a in range(3))
    c = coins
    faces = [
        (c[0][0][0], c[1][0][0], c[1][1][0], c[0][1][0]), (c[0][0][1], c[1][0][1], c[1][1][1], c[0][1][1]),
        (c[0][0][0], c[0][0][1], c[0][1][1], c[0][1][0]), (c[1][0][0], c[1][0][1], c[1][1][1], c[1][1][0]),
        (c[0][0][0], c[1][0][0], c[1][0][1], c[0][0][1]), (c[0][1][0], c[1][1][0], c[1][1][1], c[0][1][1]),
    ]
    triangles = []
    for a, b, d, e in faces:
        triangles += face(a, b, d, e, centre, pas)
    return triangles


def coins(x0, x1, y0, y1, z0, z1, haut=None):
    """Les coins d'une boîte ; ``haut`` = ``(x0, x1, z0, z1)`` resserre le dessus (un habitacle, une étrave)."""
    hx0, hx1, hz0, hz1 = haut or (x0, x1, z0, z1)
    return [[[(x0, y0, z0), (x0, y0, z1)], [(hx0, y1, hz0), (hx0, y1, hz1)]],
            [[(x1, y0, z0), (x1, y0, z1)], [(hx1, y1, hz0), (hx1, y1, hz1)]]]


def bloc(x0, x1, y0, y1, z0, z1, pas=10.0, haut=None):
    return solide(coins(x0, x1, y0, y1, z0, z1, haut), pas)


def roue(glb, nom, x, y, z, rayon, demi):
    """Une roue : pneu, moyeu et une barre claire qui montre qu'elle tourne."""
    cote = 1.0 if x > 0 else -1.0
    enfants = [
        glb.vue(f"{nom}_pneu", commandes.tambour_x(rayon, demi, 18), GOMME),
        glb.vue(f"{nom}_moyeu", commandes.tambour_x(rayon * 0.5, demi + 0.015, 12), ACIER),
        glb.vue(f"{nom}_repere", base.boite(cote * (demi + 0.03), 0.0, 0.0, 0.012, rayon * 0.45, 0.04), BLANC),
    ]
    return glb.node(nom, translation=(x, y, z), enfants=enfants)


def roue_physique(node, rayon, largeur, masse, raideur, repos, course, force):
    return {"node": node, "steering": False, "powered": False, "radius": rayon, "width": largeur, "mass": masse,
            "suspension": {"rest_length": repos, "max_travel": course, "stiffness": raideur,
                           "damping_compression": raideur * 0.12, "damping_rebound": raideur * 0.15,
                           "max_force": force}}


def physique(masse, centre, **autres):
    return {"mass": masse, "center_of_mass": centre, "ccd": True, "collision_group": "assembly",
            "collides_with": COLLIDES_WITH, **autres}


def part(nom, masse, materiau="axion:sheet_metal", sante=500.0, rigide=False, root=None):
    decrite = {"name": nom, "root_node": root or nom, "material": materiau, "health": sante, "mass": masse,
               "structural_capacity": 60000.0, "flags": ["structural"]}
    if rigide:
        decrite["flags"] = ["structural", "no_deform"]
    return decrite


DEFORMATION = {"enabled": True, "min_quality": "low"}
#: Seules les pièces qui déclarent une région se compilent : roues, chenilles et bâtis restent rigides sans rien coûter.
DECLAREES = {"schema": 1, "deformation": {"auto_regions": False}}
#: Rien ne se déforme.
AUCUNE = {"schema": 1, "deformation": {"enabled": False}}


#: La tôle d'une carcasse vidée, promise à la presse : plus tendre, et une empreinte plus large. Un creux ne dépasse jamais
#: la moitié du rayon de son empreinte : avec celui de la tôle d'exemple, une presse ne fait que la marquer.
MATIERES = RACINE / "content/test/axion/physics_materials/test"
TOLE_DE_CARCASSE = {"parent": "axion:sheet_metal", "hardness_pressure": 1.2e5, "indenter_radius_ref": 1.2}
#: La tôle de la berline que le char écrase : la dureté la plus basse que le moteur admette, et un indenteur étroit, pour qu'une
#: chenille s'enfonce au lieu d'être portée par une large empreinte. Un vrai toit cède encore plus tôt, en flambant (structure, M7).
TOLE_DE_TOIT = {"parent": "axion:sheet_metal", "hardness_pressure": 1.0e5, "indenter_radius_ref": 0.35}


def carcasse_definition():
    definition = voiture_definition()
    for partie in definition["parts"]:
        if partie["name"] != "chassis":
            partie["material"] = "axion:test/carcasse_tole"
    return definition


def ecrire(nom, definition, octets=None, options=None):
    MODELES.mkdir(parents=True, exist_ok=True)
    DEFINITIONS.mkdir(parents=True, exist_ok=True)
    if octets is not None:
        (MODELES / f"{nom}.glb").write_bytes(octets)
    if options is not None:
        (MODELES / f"{nom}.axion.json").write_text(json.dumps(options, indent=2) + "\n", encoding="utf-8",
                                                      newline="\n")
    (DEFINITIONS / f"{nom}.json").write_text(json.dumps(definition, indent=2, ensure_ascii=False) + "\n",
                                             encoding="utf-8", newline="\n")


def asset(nom):
    return f"axion:models/test/casse/{nom}.glb"


# ---------------------------------------------------------------------------------------------------------------------
# La berline : 4,2 m, 1,5 m de haut, avant vers -Z
# ---------------------------------------------------------------------------------------------------------------------

ROUES_VOITURE = [("roue_avant_gauche", -0.82, -1.35), ("roue_avant_droite", 0.82, -1.35),
                 ("roue_arriere_gauche", -0.82, 1.35), ("roue_arriere_droite", 0.82, 1.35)]


def voiture_modele(toit_en_paves=False):
    glb = Glb()
    pas = 0.09
    plancher = bloc(-0.66, 0.66, 0.34, 0.54, -2.0, 2.0, 0.2)
    capot = glb.piece("avant", bloc(-0.9, 0.9, 0.54, 0.98, -2.1, -0.85, pas, (-0.86, 0.86, -2.02, -0.85)), ROUGE,
                      [bloc(-0.88, 0.88, 0.54, 0.96, -2.08, -0.86)], extras_part=TOLE, enfants=[
                          glb.vue("phares", bloc(-0.75, -0.4, 0.68, 0.84, -2.115, -2.09)
                                  + bloc(0.4, 0.75, 0.68, 0.84, -2.115, -2.09), PHARE)])
    # L'habitacle : une cage qui se resserre vers le toit ; les vitres sont des plaques posées sur ses flancs.
    cage = bloc(-0.9, 0.9, 0.54, 1.5, -0.85, 1.15, pas, (-0.72, 0.72, -0.3, 0.85))
    habitacle = glb.piece("habitacle", cage, ROUGE,
                          [bloc(-0.86, 0.86, 0.54, 1.0, -0.82, 1.12)] + (
                              # Un toit en neuf colliders : chacun suit la tôle sous lui, là où un seul ne suivrait que ses coins.
                              [bloc(-0.72 + 0.48 * i, -0.24 + 0.48 * i, 1.0, 1.5, -0.3 + 0.383 * k, 0.083 + 0.383 * k)
                               for i in range(3) for k in range(3)]
                              if toit_en_paves else [bloc(-0.74, 0.74, 1.0, 1.48, -0.4, 0.9)]),
                          extras_part=TOLE)
    coffre = glb.piece("arriere", bloc(-0.9, 0.9, 0.54, 1.02, 1.15, 2.1, pas), ROUGE,
                       [bloc(-0.88, 0.88, 0.54, 1.0, 1.16, 2.08)], extras_part=TOLE, enfants=[
                           glb.vue("feux", bloc(-0.8, -0.5, 0.72, 0.9, 2.1, 2.115)
                                   + bloc(0.5, 0.8, 0.72, 0.9, 2.1, 2.115), ANTIROUILLE)])
    caisse = glb.node("caisse", mesh=glb.maillage("caisse", plancher, ACIER), enfants=[
        glb.collider("caisse_collider0", bloc(-0.66, 0.66, 0.34, 0.54, -2.0, 2.0)), capot, habitacle, coffre],
        extras={"axion": {"part": "chassis"}})
    roues = [roue(glb, nom, x, 0.33, z, 0.33, 0.12) for nom, x, z in ROUES_VOITURE]
    return glb.fini(glb.node("voiture", enfants=[caisse] + roues))


def voiture_definition(nom="voiture"):
    return {
        "schema": 22,
        "asset": asset(nom),
        "kind": "vehicle",
        "physics": physique(1200.0, [0.0, 0.5, 0.0], linear_damping=0.05, angular_damping=0.4),
        "bodies": [{"name": "caisse", "root_node": "caisse"}],
        "wheels": [roue_physique(n, 0.33, 0.24, 18.0, 30.0, 0.2, 0.15, 30000.0) for n, _, _ in ROUES_VOITURE],
        "brakes": {"max_torque_front": 2000.0, "max_torque_rear": 2000.0, "handbrake_torque": 3000.0,
                   "handbrake_wheels": ["roue_arriere_gauche", "roue_arriere_droite"]},
        "parts": [part("chassis", 500.0, "axion:steel", 900.0, True, "caisse"), part("avant", 200.0),
                  part("habitacle", 350.0), part("arriere", 150.0)],
        "deformation": DEFORMATION,
    }


# ---------------------------------------------------------------------------------------------------------------------
# Le camion de 20 t : cabine avancée, pare-chocs bas, plateau à ridelles
# ---------------------------------------------------------------------------------------------------------------------

ROUES_CAMION = [("roue_avant_gauche", -1.08, -2.3), ("roue_avant_droite", 1.08, -2.3),
                ("roue_milieu_gauche", -1.08, 1.5), ("roue_milieu_droite", 1.08, 1.5),
                ("roue_arriere_gauche", -1.08, 2.85), ("roue_arriere_droite", 1.08, 2.85)]


def camion_modele():
    glb = Glb()
    pas = 0.12
    cadre = bloc(-0.8, 0.8, 0.8, 1.15, -3.0, 3.7, 0.3)
    cabine = glb.piece("cabine", bloc(-1.25, 1.25, 1.15, 3.15, -3.85, -1.7, pas, (-1.15, 1.15, -3.65, -1.7)), BLEU,
                       [bloc(-1.22, 1.22, 1.15, 2.15, -3.82, -1.72), bloc(-1.18, 1.18, 2.15, 3.13, -3.7, -1.72)],
                       extras_part=TOLE, enfants=[
                           glb.vue("cabine_vitres", bloc(-1.262, -1.2, 2.2, 2.9, -3.2, -2.3)
                                   + bloc(1.2, 1.262, 2.2, 2.9, -3.2, -2.3), VITRE)])
    pare_chocs = glb.piece("pare_chocs", bloc(-1.28, 1.28, 0.42, 1.15, -3.85, -3.6, 0.09), ACIER,
                           [bloc(-1.28, 1.28, 0.42, 1.15, -3.84, -3.61)], extras_part=TOLE, enfants=[
                               glb.vue("phares", bloc(-1.0, -0.65, 0.7, 0.92, -3.868, -3.845)
                                       + bloc(0.65, 1.0, 0.7, 0.92, -3.868, -3.845), PHARE)])
    plateau = (bloc(-1.25, 1.25, 1.15, 1.4, -1.55, 3.8, 0.15) + bloc(-1.25, -1.17, 1.4, 2.25, -1.55, 3.8, 0.12)
               + bloc(1.17, 1.25, 1.4, 2.25, -1.55, 3.8, 0.12) + bloc(-1.17, 1.17, 1.4, 2.25, -1.55, -1.47, 0.12)
               + bloc(-1.17, 1.17, 1.4, 2.25, 3.72, 3.8, 0.12))
    benne = glb.piece("plateau", plateau, JAUNE, [bloc(-1.25, 1.25, 1.15, 1.4, -1.55, 3.8),
                                                  bloc(-1.25, -1.17, 1.4, 2.25, -1.55, 3.8),
                                                  bloc(1.17, 1.25, 1.4, 2.25, -1.55, 3.8)], extras_part=TOLE)
    caisse = glb.node("cadre", mesh=glb.maillage("cadre", cadre, ACIER), enfants=[
        glb.collider("cadre_collider0", bloc(-0.8, 0.8, 0.8, 1.15, -3.0, 3.7)), cabine, pare_chocs, benne],
        extras={"axion": {"part": "chassis"}})
    roues = [roue(glb, nom, x, 0.55, z, 0.55, 0.2) for nom, x, z in ROUES_CAMION]
    return glb.fini(glb.node("camion", enfants=[caisse] + roues))


def camion_definition():
    return {
        "schema": 22,
        "asset": asset("camion"),
        "kind": "vehicle",
        "physics": physique(20000.0, [0.0, 1.0, 0.0], linear_damping=0.05, angular_damping=0.5),
        "bodies": [{"name": "caisse", "root_node": "cadre"}],
        "wheels": [roue_physique(n, 0.55, 0.4, 120.0, 40.0, 0.3, 0.2, 250000.0) for n, _, _ in ROUES_CAMION],
        "brakes": {"max_torque_front": 30000.0, "max_torque_rear": 30000.0},
        "parts": [part("chassis", 11000.0, "axion:steel", 3000.0, True, "cadre"), part("cabine", 4000.0, sante=2000.0),
                  part("pare_chocs", 1000.0), part("plateau", 4000.0, sante=2000.0)],
        "deformation": DEFORMATION,
    }


# ---------------------------------------------------------------------------------------------------------------------
# Le char de 36 t
# ---------------------------------------------------------------------------------------------------------------------

CHAR = chenilles.Dimensions(voie=2.7, galets_z=[-1.7, -0.85, 0.0, 0.85, 1.7], barbotin=(2.45, 0.62, 0.38),
                            tendeur=(-2.45, 0.58, 0.34), rouleaux=[(-0.8, 0.9, 0.09), (0.8, 0.9, 0.09)])


def char_modele():
    glb = chenilles.Modele()
    glb.generateur = Glb.generateur
    glb.image(chenilles.texture_de_bande())
    trains, repeat = chenilles.chenilles_nodes(glb, CHAR)
    caisse = (bloc(-1.05, 1.05, 0.7, 1.35, -2.7, 2.7, 10.0, (-1.05, 1.05, -2.2, 2.6))
              + bloc(-1.65, 1.65, 1.05, 1.35, -2.5, 2.7))
    tourelle = (bloc(-1.1, 1.1, 1.35, 2.05, -0.9, 1.4, 10.0, (-0.85, 0.85, -0.55, 1.2))
                + bloc(-0.12, 0.12, 1.62, 1.86, -3.9, -0.8))
    jaune, orange, acier, galet = chenilles.JAUNE, chenilles.ORANGE, chenilles.ACIER, chenilles.GALET
    char = glb.node("char", enfants=[
        glb.vue("char_caisse", caisse, orange), glb.vue("char_tourelle", tourelle, jaune),
        glb.collider("char_collider", bloc(-1.05, 1.05, 0.75, 1.35, -2.4, 2.6)),
        glb.collider("tourelle_collider", bloc(-0.9, 0.9, 1.35, 2.0, -0.6, 1.2)),
        glb.node("siege", translation=(0.0, 2.1, 0.4))] + trains)
    # La palette des chenilles, la peinture du char en kaki : le jaune et l'orange de chantier sont remplacés.
    materiaux = list(chenilles.MATERIAUX)
    materiaux[jaune] = ("tourelle", [0.23, 0.29, 0.12, 1.0], 0.2, 0.7, None)
    materiaux[orange] = ("caisse", [0.17, 0.22, 0.09, 1.0], 0.2, 0.7, None)
    glb.materiaux = materiaux
    del acier, galet
    return glb.octets(glb.ordonner_racines([char])), repeat


def char_definition(repeat):
    suspension = chenilles.suspension(0.2, 0.2, 80.0, 10.0, 250000.0)
    return {
        "schema": 22,
        "asset": asset("char"),
        "kind": "vehicle",
        "physics": physique(36000.0, [0.0, 0.8, 0.0], linear_damping=0.05, angular_damping=0.5),
        "bodies": [{"name": "caisse", "root_node": "char"}],
        "powertrain": chenilles.groupe_motopropulseur(9000.0, [-5.0, 0.0, 6.0, 4.5], (1200, 2500)),
        "brakes": {"max_torque_front": 80000.0, "max_torque_rear": 80000.0, "handbrake_torque": 120000.0},
        "vehicle": {"tracks": {
            "steering": {"mode": "differential", "max_torque": 120000.0, "pivot": True, "pivot_speed": 1.0},
            "list": [dict(chenilles.description_chenille(lettre, CHAR, nom, suspension, 120.0),
                          band={"node": f"chenille_{lettre}", "repeat": round(repeat, 5), "reverse": False,
                                "link": f"maillon_{lettre}", "pitch": chenilles.PAS_DU_MAILLON})
                     for lettre, nom in (("g", "gauche"), ("d", "droite"))]}},
        "moving_surfaces": [chenilles.surface_de_bande("g", "gauche"), chenilles.surface_de_bande("d", "droite")],
        "seats": [{"name": "conducteur", "node": "siege", "role": "driver",
                   "exit_offsets": [[-2.4, 0.0, 0.0], [2.4, 0.0, 0.0]], "controls": ["throttle", "brake", "steer"]}],
    }


# ---------------------------------------------------------------------------------------------------------------------
# La pelleteuse : celle des exemples, son godet en tôle subdivisée
# ---------------------------------------------------------------------------------------------------------------------


def pelle_modele():
    glb = chenilles.Modele()
    glb.generateur = Glb.generateur
    glb.image(chenilles.texture_de_bande())
    trains, repeat = chenilles.chenilles_nodes(glb, chenilles.PELLE)
    jaune, orange, acier, flanc = chenilles.JAUNE, chenilles.ORANGE, chenilles.ACIER, chenilles.FLANC
    boite = base.boite
    cadre = boite(0.0, 0.65, 0.0, 0.8, 0.15, 1.25) + boite(0.0, 0.88, 0.0, 0.6, 0.07, 0.6)
    chassis = glb.node("chenillee", enfants=[
        glb.vue("chenillee_cadre", cadre, flanc),
        glb.collider("chenillee_collider", boite(0.0, 0.7, 0.0, 0.8, 0.25, 1.25))] + trains)
    pivot_t, pivot_f = chenilles.PIVOT_TOURELLE, chenilles.PIVOT_FLECHE
    pivot_b, pivot_g = chenilles.PIVOT_BALANCIER, chenilles.PIVOT_GODET
    cabine = (boite(0.0, 0.35, 0.0, 0.9, 0.1, 1.3) + boite(0.35, 1.0, 0.25, 0.45, 0.05, 0.6)
              + boite(-0.05, 0.75, 0.25, 0.04, 0.4, 0.6) + boite(0.8, 0.75, 0.25, 0.04, 0.4, 0.6)
              + boite(0.35, 0.75, 0.82, 0.45, 0.4, 0.04))
    contrepoids = boite(0.0, 0.62, 1.05, 0.85, 0.5, 0.32) + boite(0.0, 0.5, -0.45, 0.28, 0.5, 0.2)
    tourelle = glb.node("tourelle", translation=pivot_t, enfants=[
        glb.vue("tourelle_cabine", cabine, jaune), glb.vue("tourelle_contrepoids", contrepoids, orange),
        glb.collider("tourelle_collider", boite(0.0, 0.6, 0.45, 0.9, 0.4, 0.95)),
        glb.node("siege", translation=(0.35, 1.3 - pivot_t[1], 0.25))])
    longueur_f, longueur_b = chenilles.LONGUEUR_FLECHE, chenilles.LONGUEUR_BALANCIER
    fleche_vue = boite(0.0, 0.0, -longueur_f / 2, 0.14, 0.18, longueur_f / 2)
    fleche = glb.node("fleche", translation=pivot_f, enfants=[
        glb.vue("fleche_vue", fleche_vue, jaune),
        glb.vue("fleche_verin", commandes.barre((0.0, -0.5, -0.4), (0.0, 0.0, -1.3), 0.05, 0.05), acier),
        glb.collider("fleche_collider", fleche_vue)])
    balancier_vue = boite(0.0, -longueur_b / 2, 0.0, 0.1, longueur_b / 2, 0.12)
    balancier = glb.node("balancier", translation=pivot_b, enfants=[
        glb.vue("balancier_vue", balancier_vue, jaune), glb.collider("balancier_collider", balancier_vue)])
    # La cuve : fond, flancs et dos en tôle, subdivisés à 7 cm ; les dents restent d'acier.
    pas = 0.07
    cuve = (bloc(-0.45, 0.45, -0.48, -0.42, -0.95, 0.0, pas) + bloc(-0.45, -0.39, -0.42, 0.18, -0.95, 0.0, pas)
            + bloc(0.39, 0.45, -0.42, 0.18, -0.95, 0.0, pas) + bloc(-0.39, 0.39, -0.42, 0.18, -0.06, 0.0, pas))
    dents = (boite(-0.3, -0.45, -0.99, 0.05, 0.05, 0.05) + boite(0.0, -0.45, -0.99, 0.05, 0.05, 0.05)
             + boite(0.3, -0.45, -0.99, 0.05, 0.05, 0.05))
    godet = glb.node("godet", translation=pivot_g, mesh=glb.maillage("godet", cuve, jaune), enfants=[
        glb.vue("godet_dents", dents, acier),
        glb.collider("godet_collider0", bloc(-0.45, 0.45, -0.48, -0.42, -0.95, 0.0)),
        glb.collider("godet_collider1", bloc(-0.45, -0.39, -0.42, 0.18, -0.95, 0.0)),
        glb.collider("godet_collider2", bloc(0.39, 0.45, -0.42, 0.18, -0.95, 0.0)),
        glb.collider("godet_collider3", bloc(-0.39, 0.39, -0.42, 0.18, -0.06, 0.0))],
        extras={"axion": {"part": "godet", **TOLE}})
    modele = glb.octets(glb.ordonner_racines([chassis, tourelle, fleche, balancier, godet]))
    return modele, repeat


def pelle_definition(repeat):
    definition = chenilles.pelle_definition(repeat)
    definition["schema"] = 22
    definition["asset"] = asset("pelle")
    # Des variables écrites par le serveur seul : le film les pose, personne n'est assis.
    for variable in definition["variables"].values():
        variable["write"] = "none"
    del definition["seats"][0]["axes"]
    del definition["loads"]
    del definition["dashboard"]
    definition["parts"] = [part("godet", 220.0, sante=1500.0)]
    definition["deformation"] = DEFORMATION
    # Un bras qui frappe : des vérins plus vifs et plus forts que ceux de l'exemple.
    for joint in definition["joints"]:
        if joint["name"] in ("fleche", "balancier"):
            joint["motor"]["max_speed"] = 1.4
            joint["motor"]["max_force"] *= 3
            joint["motor"]["stiffness"] *= 3
    return definition


# ---------------------------------------------------------------------------------------------------------------------
# La presse : un bâti fixe, un plateau guidé
# ---------------------------------------------------------------------------------------------------------------------


def presse_modele():
    glb = Glb()
    colonnes = []
    for x in (-1.55, 1.55):
        for z in (-2.5, 2.5):
            colonnes += bloc(x - 0.14, x + 0.14, 0.0, 4.2, z - 0.14, z + 0.14)
    traverses = (bloc(-1.69, 1.69, 4.2, 4.55, -2.64, -2.36) + bloc(-1.69, 1.69, 4.2, 4.55, 2.36, 2.64)
                 + bloc(-0.35, 0.35, 4.2, 4.55, -2.36, 2.36))
    colliders = [glb.collider(f"bati_collider{rang}", bloc(x - 0.14, x + 0.14, 0.0, 4.2, z - 0.14, z + 0.14))
                 for rang, (x, z) in enumerate(((-1.55, -2.5), (1.55, -2.5), (-1.55, 2.5), (1.55, 2.5)))]
    bati = glb.node("bati", enfants=[glb.vue("bati_vue", colonnes + traverses, JAUNE)] + colliders)
    # Le plateau : son origine est sous sa face basse, à la pose de repos ; la tige monte vers le vérin.
    dalle = bloc(-1.3, 1.3, 0.0, 0.3, -2.35, 2.35)
    plateau = glb.node("plateau", translation=(0.0, 2.3, 0.0), enfants=[
        glb.vue("plateau_vue", dalle, ACIER),
        glb.vue("plateau_tige", bloc(-0.18, 0.18, 0.3, 2.2, -0.18, 0.18), BLANC), glb.collider("plateau_collider", dalle)])
    return glb.octets(glb.ordonner_racines([bati, plateau]))


def presse_definition():
    return {
        "schema": 22,
        "asset": asset("presse"),
        "kind": "static",
        "physics": {"collision_group": "assembly", "collides_with": COLLIDES_WITH},
        "bodies": [{"name": "bati", "root_node": "bati"}, {"name": "plateau", "root_node": "plateau", "mass": 3000.0}],
        "variables": {"vitesse": {"type": "float", "min": -1, "max": 1, "default": 0, "write": "none"}},
        "joints": [{"name": "verin", "type": "prismatic", "a": "bati", "b_node": "plateau", "anchor": [0, 0, 0],
                    "axis": [0, 1, 0], "limits": [-1.5, 0.2],
                    "motor": {"speed": 0.0, "max_force": 4000000.0, "max_speed": 0.4, "command": {"speed": {"source": "var.vitesse"}}}}],
    }


# ---------------------------------------------------------------------------------------------------------------------
# L'avion : fuselage rigide, deux demi-ailes en tôle soudées à l'emplanture
# ---------------------------------------------------------------------------------------------------------------------

SURFACES = [("aile_g", (-2.6, 1.0, 0.0)), ("aile_d", (2.6, 1.0, 0.0)), ("profondeur", (0.0, 0.9, 3.3)),
            ("derive", (0.0, 1.45, 3.3))]


def avion_modele():
    glb = Glb()
    fuselage = (bloc(-0.4, 0.4, 0.45, 1.2, -1.8, 1.0, 0.25) + bloc(-0.3, 0.3, 0.6, 1.1, 1.0, 3.6, 0.3))
    train = (bloc(-0.9, -0.8, 0.0, 0.1, 0.0, 0.7) + bloc(0.8, 0.9, 0.0, 0.1, 0.0, 0.7)
             + bloc(-0.87, -0.4, 0.1, 0.55, 0.3, 0.36) + bloc(0.4, 0.87, 0.1, 0.55, 0.3, 0.36)
             + bloc(-0.05, 0.05, 0.0, 0.45, -1.5, -1.2))
    ailes = []
    for nom, x0, x1 in (("aile_g", -4.6, -0.4), ("aile_d", 0.4, 4.6)):
        dalle = bloc(x0, x1, 0.94, 1.06, -0.65, 0.65, 0.08)
        bout = (x0, x0 + 0.35) if x0 < 0 else (x1 - 0.35, x1)
        moitie = (x0 + x1) / 2
        ailes.append(glb.piece(nom, dalle, BLANC,
                               [bloc(x0, moitie, 0.94, 1.06, -0.65, 0.65), bloc(moitie, x1, 0.94, 1.06, -0.65, 0.65)],
                               extras_part=TOLE, enfants=[
                                   glb.vue(f"{nom}_saumon", bloc(bout[0], bout[1], 1.061, 1.066, -0.65, 0.65, 0.08),
                                           ROUGE)]))
    queue = bloc(-1.4, 1.4, 0.87, 0.93, 3.0, 3.6, 0.2)
    derive = bloc(-0.04, 0.04, 1.1, 2.0, 2.95, 3.6, 0.2)
    helice = bloc(-0.9, 0.9, -0.08, 0.08, -0.03, 0.03) + bloc(-0.1, 0.1, -0.1, 0.1, -0.1, 0.1)
    noeuds = [glb.vue("train", train, ACIER), glb.vue("queue", queue, ROUGE), glb.vue("derive_vue", derive, ROUGE),
              glb.node("helice", translation=(0.0, 0.85, -1.92), enfants=[glb.vue("helice_vue", helice, GOMME)]),
              glb.node("siege", translation=(0.0, 1.0, -0.4))]
    noeuds += [glb.node(nom + "_point", translation=point) for nom, point in SURFACES]
    for rang, forme in enumerate((bloc(-0.4, 0.4, 0.45, 1.2, -1.8, 1.0), bloc(-0.3, 0.3, 0.6, 1.1, 1.0, 3.6),
                                  bloc(-0.9, -0.8, 0.0, 0.1, 0.0, 0.7), bloc(0.8, 0.9, 0.0, 0.1, 0.0, 0.7),
                                  bloc(-0.05, 0.05, 0.0, 0.12, -1.5, -1.2))):
        noeuds.append(glb.collider(f"fuselage_collider{rang}", forme))
    avion = glb.node("avion", mesh=glb.maillage("avion", fuselage, ROUGE), enfants=noeuds + ailes,
                     extras={"axion": {"part": "cellule"}})
    return glb.fini(avion)


def surface(nom, aire, foil, commande=None):
    decrite = {"name": nom, "node": nom + "_point", "area": aire, "foil": foil}
    if commande:
        decrite["control"] = commande
    return decrite


def avion_definition():
    aile = {"cl_alpha": 5.5, "alpha_zero": -3.5, "stall_angle": 14.0, "cd0": 0.015, "induced_drag": 0.05}
    return {
        "schema": 22,
        "asset": asset("avion"),
        "kind": "vehicle",
        "physics": physique(420.0, [0.0, 0.85, 0.3], linear_damping=0.0, angular_damping=0.8),
        "bodies": [{"name": "avion", "root_node": "avion"}],
        "parts": [part("cellule", 300.0, "axion:steel", 800.0, True, "avion"), part("aile_g", 60.0, sante=400.0),
                  part("aile_d", 60.0, sante=400.0)],
        "aero": {"drag_coefficient": 0.5, "frontal_area": 1.3, "surfaces": [
            surface("aile_g", 6.5, aile, {"input": "roll", "gain": 1.0, "rate": 90.0, "max_deflection": 8.0,
                                          "effectiveness": 0.25}),
            surface("aile_d", 6.5, aile, {"input": "roll", "gain": -1.0, "rate": 90.0, "max_deflection": 8.0,
                                          "effectiveness": 0.25}),
            surface("profondeur", 1.9, {"cl_alpha": 4.5, "alpha_zero": 0.5, "stall_angle": 16.0, "cd0": 0.015,
                                        "induced_drag": 0.08},
                    {"input": "pitch", "gain": -1.0, "rate": 60.0, "max_deflection": 10.0, "effectiveness": 0.5}),
            {"name": "derive", "node": "derive_point", "area": 0.8,
             "foil": {"cl_alpha": 4.0, "stall_angle": 18.0, "cd0": 0.015, "induced_drag": 0.1},
             "control": {"input": "yaw", "gain": -1.0, "rate": 80.0, "max_deflection": 25.0, "effectiveness": 0.5}},
        ]},
        "propulsion": {"thrusters": [{"name": "helice", "node": "helice", "drive": "direct", "axis": [0, 0, -1],
                                      "max_thrust": 2000.0, "reverse": 0.4, "response": 0.6}]},
        "seats": [{"name": "pilote", "node": "siege", "role": "driver",
                   "exit_offsets": [[1.2, 0.0, 0.0], [-1.2, 0.0, 0.0]],
                   "controls": ["throttle", "brake", "pitch", "roll", "yaw"]}],
        "deformation": {"enabled": True, "min_quality": "low",
                        "follow": {"surfaces": True, "thrusters": True, "drag": {"gain": 1.5, "max": 1.0}}},
    }


# ---------------------------------------------------------------------------------------------------------------------
# La coque de 60 m : la ligne de flottaison à y = 0
# ---------------------------------------------------------------------------------------------------------------------

#: Les couples, de l'étrave (−Z) à la poupe : (z, demi-largeur au pont, demi-largeur à la quille).
COUPLES = [(-30.0, 0.15, 0.05), (-27.0, 1.6, 0.7), (-23.0, 3.0, 1.7), (-18.0, 4.0, 2.8), (-12.0, 4.0, 3.0),
           (-6.0, 4.0, 3.0), (0.0, 4.0, 3.0), (6.0, 4.0, 3.0), (12.0, 4.0, 3.0), (18.0, 4.0, 3.0),
           (24.0, 3.8, 2.6), (30.0, 3.2, 1.8)]
QUILLE, PONT = -1.5, 3.0


def coque_modele():
    glb = Glb()
    pas = 0.45
    bordes, colliders, ceinture = [], [], []
    for (z0, h0, q0), (z1, h1, q1) in zip(COUPLES, COUPLES[1:]):
        centre = (0.0, 0.75, (z0 + z1) / 2)
        for s in (-1.0, 1.0):
            bordes += face((s * q0, QUILLE, z0), (s * q1, QUILLE, z1), (s * h1, PONT, z1), (s * h0, PONT, z0),
                           centre, pas)
            # La flottaison peinte, 2 cm devant le bordé.
            ceinture += face((s * (q0 + (h0 - q0) * 0.3 + 0.02), -0.15, z0), (s * (q1 + (h1 - q1) * 0.3 + 0.02),
                             -0.15, z1), (s * (q1 + (h1 - q1) * 0.42 + 0.02), 0.39, z1),
                             (s * (q0 + (h0 - q0) * 0.42 + 0.02), 0.39, z0), centre, pas)
        bordes += face((-q0, QUILLE, z0), (q0, QUILLE, z0), (q1, QUILLE, z1), (-q1, QUILLE, z1), centre, 1.0)
        colliders.append(solide([[[(-q0, QUILLE, z0), (-q1, QUILLE, z1)], [(-h0, PONT, z0), (-h1, PONT, z1)]],
                                 [[(q0, QUILLE, z0), (q1, QUILLE, z1)], [(h0, PONT, z0), (h1, PONT, z1)]]], 100.0))
    z, h, q = COUPLES[-1]
    bordes += face((-q, QUILLE, z), (q, QUILLE, z), (h, PONT, z), (-h, PONT, z), (0.0, 0.75, 0.0), pas)
    pont = []
    for (z0, h0, _), (z1, h1, _) in zip(COUPLES, COUPLES[1:]):
        pont += face((-h0, PONT, z0), (h0, PONT, z0), (h1, PONT, z1), (-h1, PONT, z1), (0.0, 0.0, (z0 + z1) / 2), 1.5)
    chateau = bloc(-2.6, 2.6, 3.02, 5.6, 17.0, 25.0) + bloc(-3.4, 3.4, 5.6, 7.4, 18.0, 22.0)
    vitres = bloc(-3.42, 3.42, 6.3, 7.0, 18.2, 21.8)
    mats = bloc(-0.12, 0.12, 3.0, 9.0, -14.1, -13.86) + bloc(-0.12, 0.12, 7.4, 10.5, 20.0, 20.24)
    coque = glb.piece("bordes", bordes, ANTIROUILLE, colliders,
                      extras_part={"material": "axion:sheet_metal",
                                   "deform_region": {"mode": "shell", "thickness": 0.01, "max_disp": 0.9}},
                      enfants=[glb.vue("flottaison", ceinture, BLANC)])
    navire = glb.node("navire", mesh=glb.maillage("navire", pont, ACIER), enfants=[
        coque, glb.vue("chateau", chateau, BLANC), glb.vue("vitres", vitres, VITRE), glb.vue("mats", mats, JAUNE),
        glb.collider("chateau_collider", bloc(-2.6, 2.6, 3.02, 5.6, 17.0, 25.0))],
        extras={"axion": {"part": "pont"}})
    return glb.fini(navire)


def coque_definition():
    return {
        "schema": 22,
        "asset": asset("coque"),
        "kind": "rigid_object",
        "physics": physique(400000.0, [0.0, 0.0, 0.0], linear_damping=0.05, angular_damping=0.8),
        "bodies": [{"name": "navire", "root_node": "navire"}],
        "parts": [part("pont", 150000.0, "axion:steel", 30000.0, True, "navire"),
                  part("bordes", 250000.0, sante=20000.0)],
        "deformation": DEFORMATION,
    }


# ---------------------------------------------------------------------------------------------------------------------
# Les épaves : des engins nés cabossés
# ---------------------------------------------------------------------------------------------------------------------


def tendre_definition():
    definition = carcasse_definition()
    definition["asset"] = asset("ecrasee")
    for partie in definition["parts"]:
        if partie["name"] != "chassis":
            partie["material"] = "axion:test/toit_tendre"
    return definition


def epave(definition, coups, sante):
    # Une épave est d'une tôle fatiguée, au grand indenteur : ses creux se lisent de loin.
    for decrite in definition["parts"]:
        if decrite.get("material") == "axion:sheet_metal":
            decrite["material"] = "axion:test/carcasse_tole"
    definition["initial_state"] = {
        "parts": sante,
        "impacts": [{"point": p, "normal": n, "energy": e} for p, n, e in coups],
    }
    return definition


def main():
    ecrire("voiture", voiture_definition(), voiture_modele(), DECLAREES)
    ecrire("camion", camion_definition(), camion_modele(), DECLAREES)
    modele, repeat = char_modele()
    ecrire("char", char_definition(repeat), modele, AUCUNE)
    modele, repeat = pelle_modele()
    ecrire("pelle", pelle_definition(repeat), modele, DECLAREES)
    ecrire("presse", presse_definition(), presse_modele(), AUCUNE)
    ecrire("carcasse", carcasse_definition())
    MATIERES.mkdir(parents=True, exist_ok=True)
    for nom, matiere in (("carcasse_tole", TOLE_DE_CARCASSE), ("toit_tendre", TOLE_DE_TOIT)):
        (MATIERES / f"{nom}.json").write_text(json.dumps(matiere, indent=2) + "\n", encoding="utf-8", newline="\n")
    ecrire("avion", avion_definition(), avion_modele(), DECLAREES)
    ecrire("coque", coque_definition(), coque_modele(),
           {"schema": 1, "deformation": {"auto_regions": False, "target_cell_size": 0.5}})
    # La berline au toit enfoncé que le joueur gravit : les quatre coins du toit ont cédé, sa collision avec.
    ecrire("ecrasee", epave(voiture_definition("ecrasee"), [
        ([x, 1.5, z], [0.0, 1.0, 0.0], 300000.0) for x in (-0.4, 0.0, 0.4) for z in (-0.05, 0.3, 0.65)],
        {"habitacle": 0.3}), voiture_modele(True), DECLAREES)
    # La berline que le char écrase : tôle fine et toit en neuf colliders, pour que la collision suive les chenilles.
    ecrire("tendre", tendre_definition())
    ecrire("epave_voiture", epave(voiture_definition(), [
        ([0.3, 1.5, 0.2], [0.0, 1.0, 0.0], 250000.0), ([-0.3, 1.5, 0.5], [0.0, 1.0, 0.0], 200000.0),
        ([-0.9, 0.8, -1.4], [-1.0, 0.0, 0.0], 200000.0), ([-0.9, 0.8, 0.3], [-1.0, 0.0, 0.0], 200000.0),
        ([0.2, 0.8, -2.1], [0.0, 0.0, -1.0], 200000.0), ([-0.4, 1.0, 1.7], [0.0, 1.0, 0.0], 150000.0),
        ([0.3, 1.05, -1.5], [0.0, 1.0, 0.0], 200000.0)],
        {"avant": 0.25, "habitacle": 0.3}))
    ecrire("epave_camion", epave(camion_definition(), [
        ([-0.4, 2.2, -3.6], [0.0, 0.0, -1.0], 1500000.0), ([0.6, 1.6, -3.6], [0.0, 0.0, -1.0], 1200000.0),
        ([1.25, 2.0, -2.6], [1.0, 0.0, 0.0], 1200000.0), ([-1.25, 2.0, -2.6], [-1.0, 0.0, 0.0], 1200000.0),
        ([0.5, 3.15, -2.6], [0.0, 1.0, 0.0], 800000.0), ([-1.25, 1.9, 1.0], [-1.0, 0.0, 0.0], 900000.0),
        ([1.25, 1.9, 2.0], [1.0, 0.0, 0.0], 900000.0), ([0.0, 0.8, -3.85], [0.0, 0.0, -1.0], 500000.0)],
        {"cabine": 0.2, "pare_chocs": 0.1}))
    ecrire("epave_avion", epave(avion_definition(), [
        ([-3.4, 1.06, 0.1], [0.0, 1.0, 0.0], 60000.0), ([-2.4, 1.06, 0.0], [0.0, 1.0, 0.0], 50000.0),
        ([3.9, 1.0, -0.65], [0.0, 0.0, -1.0], 60000.0), ([2.2, 1.06, 0.2], [0.0, 1.0, 0.0], 40000.0)],
        {"aile_g": 0.2, "aile_d": 0.35}))


if __name__ == "__main__":
    main()

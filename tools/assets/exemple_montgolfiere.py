"""Génère l'exemple créateur de la montgolfière (ADR-214 D7, CAP-63) : ``axion:example/balloon``.

Une nacelle d'osier sous une enveloppe d'air chaud. Aucun système « ballon » (R-1000) : un véhicule sans roue ni
propulseur, et une enveloppe ``hot_air`` dont le brûleur suit l'accélérateur du pilote (la source ``vehicle.throttle``).

- **La poussée** : ``(ρ_air − ρ_gaz) · V · |g|`` au node ``enveloppe``, au centre de l'enveloppe, très au-dessus du
  centre de masse, que la nacelle tient bas : la montgolfière se redresse seule comme un pendule.
- **L'air chaud** : ``ρ_gaz = ρ_air · T_air / T``. Brûleur à fond, la température monte de ``heat`` K/s et revient vers
  celle de l'air en ``cooling`` s ; elle ne passe pas ``max_temperature``. Dans l'air standard (1,225 kg/m³, 288,15 K),
  les 1 500 m³ de l'enveloppe portent la masse de 250 kg dès 333,5 K : ``1 − 288,15 / T = 250 / (1,225 · 1 500)``.
  Avec 4 K/s et 45 s, il faut une douzaine de secondes de brûleur pour quitter le sol (calcul, que le GameTest
  ``adr214_laMontgolfiereMonteAuBruleurEtRedescendSansLui`` vérifie en jeu) ; brûleur coupé, une trentaine de secondes
  pour redescendre.
- **La traînée** : ``Cd · A`` de 0,5 × 40 m², au corps : elle borne la vitesse de montée et de descente.

Le modèle est un GLB : un seul corps, le node racine ``nacelle``, ses vues, ses colliders ``auto_box`` (la nacelle et
l'enveloppe, dont les volumes donnent l'inertie), et des nodes vides pour le siège et l'enveloppe. Le script n'utilise
que la bibliothèque standard et ne tire aucun hasard : deux exécutions écrivent les mêmes octets. Usage, depuis la
racine du dépôt :

    python tools/assets/exemple_montgolfiere.py
"""

import json
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent))
import exemple_reducteur as base  # noqa: E402  (le GLB et les boîtes, partagés)
import exemple_luge as luge  # noqa: E402  (les nodes vides, l'ordre des nodes, les matériaux)

RACINE = Path(__file__).resolve().parents[2]
MODELE = RACINE / "content/examples/axion/models/example/balloon.glb"
DEFINITION = RACINE / "content/examples/axion/definitions/example/balloon.json"

MATERIAUX = [
    ("osier", [0.6, 0.42, 0.2, 1.0], 0.0, 0.8, None),
    ("toile_rouge", [0.78, 0.14, 0.1, 1.0], 0.0, 0.7, None),
    ("toile_jaune", [0.95, 0.78, 0.2, 1.0], 0.0, 0.7, None),
    ("corde", [0.35, 0.3, 0.25, 1.0], 0.0, 0.9, None),
    ("bruleur", [0.25, 0.25, 0.27, 1.0], 0.8, 0.4, None),
]

# Le centre de l'enveloppe, où la poussée s'applique, et son rayon.
ENVELOPPE = (0.0, 10.0, 0.0)
RAYON = 6.0
SIEGE = (0.0, 0.45, 0.0)
# Le volume déclaré de l'enveloppe, en m³ : celui d'une sphère de 7,1 m de rayon ; la vue dessinée est plus petite.
VOLUME = 1500.0

# Les colliders, en (centre, demi-côtés) : la nacelle, puis l'enveloppe.
COLLIDERS = [
    ("nacelle_collider", (0.0, 0.6, 0.0), (0.75, 0.6, 0.75)),
    ("enveloppe_collider", (0.0, 10.0, 0.0), (4.5, 5.5, 4.5)),
]


def enveloppe_vue(boite):
    """{@return l'enveloppe, une pile de tranches carrées qui approche une sphère, en deux couleurs alternées}"""
    rouges = []
    jaunes = []
    tranches = 12
    for i in range(tranches):
        bas = -RAYON + 2 * RAYON * i / tranches
        haut = -RAYON + 2 * RAYON * (i + 1) / tranches
        milieu = (bas + haut) / 2
        demi = max(0.6, (RAYON * RAYON - milieu * milieu) ** 0.5)
        tranche = boite(0.0, milieu, 0.0, demi, (haut - bas) / 2, demi)
        (rouges if i % 2 == 0 else jaunes).extend(tranche)
    return rouges, jaunes


def modele():
    glb = luge.Luge()
    glb.materiaux = MATERIAUX
    glb.generateur = "AXION tools/assets/exemple_montgolfiere.py"
    boite = base.boite
    nacelle = (boite(0.0, 0.05, 0.0, 0.75, 0.05, 0.75)
               + boite(-0.72, 0.6, 0.0, 0.03, 0.55, 0.75) + boite(0.72, 0.6, 0.0, 0.03, 0.55, 0.75)
               + boite(0.0, 0.6, -0.72, 0.75, 0.55, 0.03) + boite(0.0, 0.6, 0.72, 0.75, 0.55, 0.03))
    cordes = []
    for x, z in ((-0.7, -0.7), (0.7, -0.7), (-0.7, 0.7), (0.7, 0.7)):
        cordes += boite(x, 2.6, z, 0.03, 1.5, 0.03)
    bruleur = boite(0.0, 2.6, 0.0, 0.25, 0.2, 0.25)
    rouges, jaunes = enveloppe_vue(boite)

    enfants = [
        glb.node("nacelle_vue", mesh=glb.maillage("nacelle_vue", nacelle, 0)),
        glb.node("cordes_vue", mesh=glb.maillage("cordes_vue", cordes, 3)),
        glb.node("bruleur_vue", mesh=glb.maillage("bruleur_vue", bruleur, 4)),
        glb.node("siege", translation=SIEGE),
    ]
    for nom, centre, demi in COLLIDERS:
        enfants.append(glb.node(nom, mesh=glb.maillage(nom, boite(*centre, *demi), 0),
                                extras={"axion": {"role": "collider", "shape": "auto_box"}}))
    vue_rouge = glb.node("enveloppe_rouge", mesh=glb.maillage("enveloppe_rouge", rouges, 1))
    vue_jaune = glb.node("enveloppe_jaune", mesh=glb.maillage("enveloppe_jaune", jaunes, 2))
    enfants.append(glb.node("enveloppe", translation=ENVELOPPE, enfants=[vue_rouge, vue_jaune]))
    racine = glb.node("nacelle", translation=(0.0, 0.0, 0.0), enfants=enfants)
    return glb.octets([glb.ordonner(racine)])


def definition():
    return {
        "schema": 18,
        "asset": "axion:models/example/balloon.glb",
        "kind": "vehicle",
        "physics": {"mass": 250.0, "center_of_mass": [0.0, 0.8, 0.0], "linear_damping": 0.0,
                    "angular_damping": 2.0, "ccd": True, "collision_group": "assembly",
                    "collides_with": ["world", "assembly", "entity_proxy", "debris"]},
        "bodies": [{"name": "montgolfiere", "root_node": "nacelle"}],
        "parts": [{"name": "nacelle", "root_node": "nacelle", "health": 300.0,
                   "structural_capacity": 20000.0, "mass": 250.0, "flags": ["structural"]}],
        "aero": {"drag_coefficient": 0.5, "frontal_area": 40.0},
        "envelopes": [
            {"name": "enveloppe", "node": "enveloppe", "volume": VOLUME,
             "hot_air": {"command": "vehicle.throttle", "heat": 4.0, "cooling": 45.0, "max_temperature": 380.0}},
        ],
        "seats": [{"name": "pilote", "node": "siege", "role": "driver",
                   "exit_offsets": [[1.2, 0.0, 0.0], [-1.2, 0.0, 0.0]],
                   "controls": ["throttle"]}],
        "interaction": [{"node": "nacelle", "action": "sit", "seat": "pilote"}],
        "cameras": [{"name": "pilote", "kind": "cockpit"},
                    {"name": "dehors", "kind": "follow", "distance": 22.0, "height": 6.0}],
        "dashboard": {"default": True, "gauges": [
            {"name": "temperature", "kind": "bar", "source": "envelope.enveloppe.temperature", "min": 280, "max": 390,
             "label": "axion.example.balloon.temperature", "anchor": "bottom_left"},
            {"name": "variometre", "kind": "bar", "source": "body.vertical_speed", "min": -5, "max": 5,
             "label": "axion.example.balloon.variometre", "anchor": "bottom_right"},
        ]},
    }


def main():
    MODELE.parent.mkdir(parents=True, exist_ok=True)
    MODELE.write_bytes(modele())
    DEFINITION.write_text(json.dumps(definition(), indent=2, ensure_ascii=False) + "\n", encoding="utf-8",
                          newline="\n")


if __name__ == "__main__":
    main()

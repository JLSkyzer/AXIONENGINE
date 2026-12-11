"""Génère le véhicule d'essai à couplage (CAP-34) : ``axion:test/vehicule_engrenage``.

Le buggy d'essai, plus deux disques sur pivot au-dessus de l'arrière : ``pignon``, mené par un moteur en vitesse, et
``roue_dentee``, sans moteur, liés par un couplage ``gear`` : au serveur, elle ne tourne que parce que le couplage la
mène. Elle n'est ni freinée ni désaxée : un couplage ne tient pas une pièce aussi légère sous charge (précision
d'ADR-188 du 2026-12-11). Il roule comme ``axion:test/vehicule`` (la definition en est tirée) et
sert à l'essai à deux processus de la prédiction (``tools/campagne/prediction.py --couplage``).

Le modèle est le GLB du buggy auquel s'ajoutent, sous le châssis, deux nodes portant chacun une vue et un collider
``auto_box``. La bibliothèque standard seule, aucun hasard : deux exécutions écrivent les mêmes octets. Usage, depuis
la racine du dépôt :

    python tools/assets/vehicule_engrenage.py
"""

import json
import struct
from pathlib import Path

from joints_essai import boite

RACINE = Path(__file__).resolve().parents[2]
BUGGY = RACINE / "content/examples/axion/models/example/buggy.glb"
VEHICULE = RACINE / "content/test/axion/definitions/test/vehicule.json"
MODELE = RACINE / "content/test/axion/models/test/vehicule_engrenage.glb"
DEFINITION = RACINE / "content/test/axion/definitions/test/vehicule_engrenage.json"

# Demi-côtés d'un disque, et sa place : au-dessus du collider du châssis (1,33 bloc), à l'arrière. Les centres sont à
# 0,6 bloc : en tournant autour de y, chaque disque balaie un rayon de 0,17, ils ne se touchent jamais. Petits : leur
# masse vient de leur volume, et la tenue du véhicule doit rester celle du buggy.
DEMI = (0.12, 0.03, 0.12)
DISQUES = (("pignon", (0.3, 1.5, 0.5)), ("roue_dentee", (-0.3, 1.5, 0.5)))


def lire_glb(chemin):
    octets = chemin.read_bytes()
    longueur = struct.unpack_from("<I", octets, 12)[0]
    document = json.loads(octets[20:20 + longueur])
    debut = 20 + longueur
    taille = struct.unpack_from("<I", octets, debut)[0]
    return document, bytearray(octets[debut + 8:debut + 8 + taille])


def ecrire_glb(chemin, document, binaire):
    texte = json.dumps(document, separators=(",", ":")).encode()
    texte += b" " * (-len(texte) % 4)
    binaire += b"\x00" * (-len(binaire) % 4)
    total = 12 + 8 + len(texte) + 8 + len(binaire)
    chemin.parent.mkdir(parents=True, exist_ok=True)
    chemin.write_bytes(struct.pack("<4sII", b"glTF", 2, total)
                       + struct.pack("<I4s", len(texte), b"JSON") + texte
                       + struct.pack("<I4s", len(binaire), b"BIN\x00") + bytes(binaire))


def ajouter_boite(document, binaire):
    """Ajoute le maillage d'un disque au modèle ; rend son rang."""
    positions, normales, indices = boite(DEMI)
    binaire += b"\x00" * (-len(binaire) % 4)
    premier = len(document["accessors"])
    for valeurs, format_, cible, accesseur in (
        (positions, "<3f", 34962, {"componentType": 5126, "type": "VEC3", "min": [-c for c in DEMI], "max": list(DEMI)}),
        (normales, "<3f", 34962, {"componentType": 5126, "type": "VEC3"}),
        ([(i,) for i in indices], "<H", 34963, {"componentType": 5123, "type": "SCALAR"}),
    ):
        debut = len(binaire)
        for valeur in valeurs:
            binaire += struct.pack(format_, *valeur)
        document["bufferViews"].append(
            {"buffer": 0, "byteOffset": debut, "byteLength": len(binaire) - debut, "target": cible})
        document["accessors"].append(
            {**accesseur, "bufferView": len(document["bufferViews"]) - 1, "count": len(valeurs)})
    document["meshes"].append({"name": "disque", "primitives": [
        {"attributes": {"POSITION": premier, "NORMAL": premier + 1}, "indices": premier + 2, "material": 0}]})
    return len(document["meshes"]) - 1


def modele():
    document, binaire = lire_glb(BUGGY)
    maillage = ajouter_boite(document, binaire)
    noeuds = document["nodes"]
    chassis = next(n for n in noeuds if n.get("name") == "chassis")
    for nom, place in DISQUES:
        rang = len(noeuds)
        chassis["children"].append(rang)
        noeuds.append({"name": nom, "translation": list(place), "children": [rang + 1, rang + 2]})
        noeuds.append({"name": f"{nom}_vue", "mesh": maillage})
        noeuds.append({"name": f"{nom}_collideur", "mesh": maillage,
                       "extras": {"axion": {"role": "collider", "shape": "auto_box"}}})
    document["buffers"][0]["byteLength"] = len(binaire) + (-len(binaire) % 4)
    ecrire_glb(MODELE, document, binaire)


def definition():
    vehicule = json.loads(VEHICULE.read_text(encoding="utf-8"))
    pivot = {"type": "revolute", "a": "caisse", "anchor": [0.0, 0.0, 0.0], "axis": [0, 1, 0]}
    complete = {
        "schema": 9,
        "asset": "axion:models/test/vehicule_engrenage.glb",
        **{cle: valeur for cle, valeur in vehicule.items() if cle not in ("schema", "asset")},
        "bodies": [{"name": "caisse", "root_node": "chassis"}],
        "joints": [
            {"name": "arbre_pignon", **pivot, "b_node": "pignon",
             "motor": {"speed": 3.0, "damping": 20, "max_force": 100}},
            {"name": "arbre_roue", **pivot, "b_node": "roue_dentee"},
        ],
        "couplings": [{"name": "engrenage", "type": "gear", "joints": ["arbre_pignon", "arbre_roue"], "ratio": 0.5}],
    }
    DEFINITION.write_text(json.dumps(complete, indent=2, ensure_ascii=False) + "\n", encoding="utf-8", newline="\n")


if __name__ == "__main__":
    modele()
    definition()

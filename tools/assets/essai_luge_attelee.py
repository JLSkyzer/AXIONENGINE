"""Écrit l'asset de la luge d'essai attelée : la luge à réaction d'exemple, plus un node de rôle `socket` à l'arrière.

    python tools/assets/essai_luge_attelee.py

La luge publiée n'a pas d'attelage, et un socket doit nommer un node annoté `axion.role = "socket"` (18.x). L'essai
d'ensemble sans roue (ADR-204, CAP-37 : `prediction.py --luge --remorque`) a besoin d'une luge qui en tire une autre ;
le modèle d'exemple ne change pas pour un essai.
"""

from __future__ import annotations

import json
import struct
from pathlib import Path

RACINE = Path(__file__).resolve().parents[2]
SOURCE = RACINE / "content/examples/axion/models/example/jet_sled.glb"
SORTIE = RACINE / "content/test/axion/models/test/luge_attelee.glb"


def main() -> None:
    octets = SOURCE.read_bytes()
    magie, version, _ = struct.unpack_from("<III", octets, 0)
    longueur, genre = struct.unpack_from("<II", octets, 12)
    document = json.loads(octets[20:20 + longueur])
    binaire = octets[20 + longueur:]
    nodes = document["nodes"]
    racine = next(n for n in nodes if n["name"] == "chassis")
    racine["children"].append(len(nodes))
    nodes.append({"name": "attelage", "translation": [0.0, 0.3, 1.2], "extras": {"axion": {"role": "socket"}}})
    texte = json.dumps(document, separators=(",", ":")).encode("utf-8")
    texte += b" " * (-len(texte) % 4)
    total = 12 + 8 + len(texte) + len(binaire)
    SORTIE.write_bytes(struct.pack("<III", magie, version, total) + struct.pack("<II", len(texte), genre) + texte
                       + binaire)
    print(f"{SORTIE.relative_to(RACINE)} : {total} octets")


if __name__ == "__main__":
    main()

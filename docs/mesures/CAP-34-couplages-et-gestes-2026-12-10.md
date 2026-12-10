# CAP-34 — le coût d'un couplage et celui d'un geste d'administration (2026-12-10)

Ce que coûtent au pas natif un couplage de joints (ADR-188) et les gestes d'ADR-183 (force, téléportation, pose
menée), que leurs grilles D7 laissaient « non mesurés ».

## Conditions

- Machine : AMD Ryzen 7 5800X, 32 Go, Windows 11 ; verrou des lancements tenu, « sensible à la charge : oui » (aucun
  autre essai sous le verrou).
- Binaires de test compilés en `--release`, lancés seuls (`--test-threads=1`).
- Chaque chiffre est le **minimum de cinq passes** ; une exécution.

## Couplages — `crates/ax-physics/tests/couplings.rs`, `adr188_cout_des_couplages`

N réducteurs, chacun dans son assembly : deux roues sur pivot, la première menée par un couple de 40 N·m à chaque tick,
avec ou sans engrenage de rapport 2 entre elles. 400 ticks par passe.

| réducteurs | avec l'engrenage (ms/tick) | sans (ms/tick) | par couplage et par tick |
|---|---|---|---|
| 16 | 0,2570 | 0,1473 | 6,86 µs |
| 64 | 0,8201 | 0,4176 | 6,29 µs |

C'est une **borne haute** : sans engrenage, la roue de sortie reste immobile ; avec, elle tourne, et la différence compte
aussi son mouvement dans le solveur. Le coût croît linéairement avec le nombre de couplages (6,3 à 6,9 µs chacun). Seize
couplages par assembly, la borne d'ADR-188, font donc au plus de l'ordre de 0,1 ms par tick pour une assembly qui les
remplit tous.

## Gestes — `crates/ax-physics/tests/multi_corps.rs`, `adr183_cout_des_gestes`

64 assemblies de deux corps, sous la pesanteur, toutes éveillées ; à chaque tick, chacune reçoit le geste, puis le pas.
200 ticks par passe. Le témoin ne reçoit rien.

| geste à chaque tick | ms/tick | témoin (ms/tick) | écart par geste |
|---|---|---|---|
| force (`apply_force`) | 0,2694 | 0,2924 | −0,36 µs |
| téléportation (`move_assembly`) | 0,2776 | 0,2924 | −0,23 µs |
| pose menée (`apply_set_kinematic`, assembly figée) | 0,1323 | 0,2924 | −2,50 µs |

Le coût d'une force ou d'une téléportation **ne se distingue pas** de la variation du pas : le tick avec un geste par
assembly n'est pas plus lent que le témoin. La pose menée vaut pour une assembly figée, cinématique : son pas coûte moins
que celui d'une assembly libre qui tombe, d'où l'écart négatif ; ce n'est pas le coût du geste.

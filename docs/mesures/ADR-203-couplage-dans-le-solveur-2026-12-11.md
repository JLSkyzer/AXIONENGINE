# ADR-203 — le coût d'un couplage résolu dans le solveur (2026-12-11)

Ce que coûte au pas natif un couplage depuis qu'il se résout dans le solveur de `rapier`, en bloc avec ses deux joints
([ADR-203](../decisions/ADR-203.md)), comparé au code d'ADR-188 (impulsions avant et après le pas, commit `28efa553`).

## Conditions

- Machine : AMD Ryzen 7 5800X, 32 Go, Windows 11 ; verrou des lancements tenu de 09:52 à 09:54, « sensible à la charge :
  oui » (aucun autre essai sous le verrou).
- Binaires de test compilés en `--release` avant la prise du verrou, puis figés : avant (`28efa553`, avec le banc
  `adr203_cout_sous_charge` copié) et après ; lancés seuls (`--test-threads=1`), trois passes **alternées** avant, après.
- Chaque chiffre est le **minimum de cinq passes** de 400 ticks ; le tableau donne, par cas, la plage des trois exécutions.

## Sans charge — `crates/ax-physics/tests/couplings.rs`, `adr188_cout_des_couplages`

N réducteurs, chacun dans son assembly : deux roues sur pivot, la première menée par un couple de 40 N·m, avec ou sans
engrenage de rapport 2 (le banc d'[ADR-188](../decisions/ADR-188.md), `CAP-34-couplages-et-gestes-2026-12-10.md`).

| réducteurs | avant, par couplage et par tick | après | sans couplage (ms/tick), avant et après |
|---|---|---|---|
| 16 | 5,62 à 5,95 µs | 44,4 à 46,0 µs | 0,103 à 0,104 et 0,103 à 0,105 |
| 64 | 5,54 à 6,08 µs | 44,4 à 46,1 µs | 0,406 à 0,411 et 0,400 à 0,406 |

## Sous charge — `crates/ax-physics/tests/couplings_charge.rs`, `adr203_cout_sous_charge`

N engrenages de rapport 0,5, chacun dans son assembly : la menante à son moteur (3 rad/s, 100 N·m au plus), la menée de
4 kg freinée à 5 N·m — le bloc y a deux lignes bornées, les deux moteurs.

| engrenages | avant, par couplage et par tick | après | sans couplage (ms/tick), avant et après |
|---|---|---|---|
| 16 | 7,55 à 7,93 µs | 70,9 à 72,1 µs | 0,146 à 0,147 et 0,144 à 0,145 |
| 64 | 7,61 à 7,73 µs | 70,9 à 72,5 µs | 0,562 à 0,573 et 0,562 à 0,571 |

## Lecture

- Sans couplage, le pas ne change pas (colonne de droite) : le solveur ne fait rien de plus quand il n'y a rien à
  coupler (ADR-203 D3).
- Un couplage coûte **environ 45 µs par tick** sans charge et **72 µs** quand ses joints ont des moteurs, contre 6 à
  8 µs avant : huit à neuf fois plus. C'est le prix du bloc — la ligne du couplage et les douze lignes de ses deux
  joints factorisées à chaque passe de chaque sous-pas interne, plus seize balayages pour les lignes bornées. Avant,
  le couplage était bon marché parce qu'il ne tenait pas la charge.
- Le coût reste linéaire (16 et 64 donnent le même chiffre par couplage). Une assembly aux seize couplages, la borne
  d'ADR-188, coûte au plus de l'ordre de **1,2 ms par tick** ; un véhicule à un ou deux couplages, moins de 0,15 ms.
- Mesuré avant le réveil d'ADR-203 D4, écrit ensuite : il ne fait qu'une boucle sur les deux à quatre corps du couplage
  avant le pas, et ne réveille rien quand tous sont éveillés, comme ici.
- Une voie de gain, non faite : factoriser le bloc une fois par sous-pas et non à chaque passe (sa matrice ne change pas
  d'une passe à l'autre). Elle se mesurera si un budget le demande.

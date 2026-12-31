# B-25 — ce que coûte une tôle déformée à la carte graphique (2026-12-31)

Le banc B-25 de la PARTIE 30, joué en jeu sur le moteur de rendu natif : le temps GPU d'un sommet déformé, à chacun des cinq
niveaux de qualité (R-1297, R-2243). Les résultats sont archivés sous
[`benchmarks/results/B-25/`](../../benchmarks/results/B-25/) ; ce fichier dit comment ils ont été pris et ce qu'ils permettent
de dire.

## En bref

- **Mini PC de développement, pas le matériel de référence** (R-2252) : ces chiffres ne se publient pas (R-2230).
- **Une tôle déformable et intacte coûte ce que coûte une tôle rigide** : 133,5 µs contre 133,7, un écart de 0,16 µs quand la
  même rangée varie de 0,72 µs d'un tour à l'autre (T-910).
- **Une tôle réparée retrouve ce coût** (133,4 µs, R-1299), et `Q-0`, qui ne déforme pas, aussi (133,3 µs).
- **Une tôle cabossée coûte 0,6 à 1,3 ns de plus par sommet**, selon le niveau. Pour 100 000 sommets déformés à l'image, cela
  fait 0,07 ms à `Q-1`, 0,11 ms à `Q-3` et 0,13 ms pendant le rebond, sur ce GPU intégré.
- **Les résidus sont la marche qui se paie**, entre `Q-2` et `Q-3`. `Q-4` ne coûte pas plus que `Q-3` au rendu.

| Cas | Nœuds | Résidus | passe p50 | p95 | p99 | de plus par sommet |
|---|---:|---:|---:|---:|---:|---:|
| rigide | 0 | 0 | 133,7 µs | 136,3 | 139,4 | +0,00 ns |
| déformable, intacte | 0 | 0 | 133,5 | 136,0 | 142,6 | référence |
| cabossée, `Q-0` | 0 | 0 | 133,3 | 135,4 | 138,9 | −0,00 |
| cabossée, `Q-1` | 72 | 0 | 228,6 | 230,9 | 237,0 | +0,70 |
| cabossée, `Q-2` | 128 | 0 | 224,2 | 226,5 | 229,4 | +0,67 |
| cabossée, `Q-3` | 128 | 253 | 277,9 | 282,2 | 292,5 | +1,07 |
| cabossée, `Q-3`, pendant le rebond | 128 | 253 | 310,5 | 315,4 | 959,8 | +1,31 |
| cabossée, `Q-4` | 128 | 253 | 278,1 | 283,4 | 291,5 | +1,07 |
| région fine, `Q-1` | 216 | 0 | 209,6 | 212,0 | 218,7 | +0,56 |
| région fine, `Q-2` | 1 000 | 0 | 214,4 | 217,3 | 223,1 | +0,60 |
| région fine, `Q-3` | 2 744 | 53 | 254,2 | 257,2 | 261,3 | +0,89 |
| région fine, `Q-4` | 4 096 | 53 | 254,4 | 257,5 | 263,6 | +0,89 |
| réparée | 0 | 0 | 133,4 | 135,8 | 139,9 | −0,00 |

Un échantillon est le temps GPU de la passe opaque d'une image ; 1 800 par cas, en six tours de 300. Le coût par sommet est
l'écart à la tôle intacte, rapporté aux 135 200 sommets dessinés.

## Ce que le banc mesure, et ce qu'il ne mesure pas

- Mesuré : 32 plaques de 65 × 65 sommets, vues par la tranche pour que le temps soit celui des sommets et non des pixels. Les
  mêmes plaques, frappées de 2 kJ, redressées puis frappées de nouveau à chaque tour. Le banc relit le champ au rendu à la fin
  de chaque série et refuse un cas qui n'a pas montré ce qu'il annonce : niveau, résidus, élastique.
- **Le nombre de nœuds ne pèse presque pas** : la région fine à `Q-4` en porte 32 fois plus que la région ordinaire, sans
  coûter davantage. Chaque sommet lit huit nœuds, quelle que soit la grille (R-1241).
- **Le p99 du rebond** (960 µs) est à part : les pages élastiques changent alors à chaque tick. La cause n'a pas été isolée.
- `Q-1` ressort un peu au-dessus de `Q-2` sur la région ordinaire, de 0,03 ns par sommet et à chaque tour. Pas expliqué.
- **Non mesuré** : le moteur vanilla, qui déforme au processeur ; les pixels d'une tôle vue de face ; la matière du bord
  déchiré ; les cibles de forme. Le temps processeur de préparation est dans les fichiers, sans être jugé.
- **Un seul chemin GPU existe** : les nœuds dans un tampon de texels, les régions dans un tampon d'uniformes (ADR-239 D2, D3).
  Le chemin *compute* (H-05) se mesurera quand il s'écrira, en M12.

## Conditions

- AMD Ryzen 7 PRO 6850U, GPU intégré AMD Radeon, pilote 25.4.1, Windows 11, Java 17. Commit `44c815ad` : la copie de travail
  mesurée a été comparée à ce commit fichier par fichier, sans écart.
- Commande : `./gradlew runRenderMesureDeformation`, puis `bench.py import-b25` (voir
  [`tools/bench/README.md`](../../tools/bench/README.md)). Pris seul sous le verrou partagé, essai « sensible à la charge ».
- Un tour de chauffe entier n'est pas retenu : au premier essai du banc, le GPU froid donnait 368 µs au lieu de 134.
- Les fichiers portent `reference_hardware: false`.

## Limites

- Un seul GPU, intégré. Rien ne dit que les écarts gardent ces proportions sur une carte dédiée.
- Une seule forme (une plaque) et une seule bosse. Le coût des résidus dépend de leur nombre, qui dépend du choc.

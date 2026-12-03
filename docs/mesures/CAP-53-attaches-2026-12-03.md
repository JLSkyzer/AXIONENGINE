# CAP-53 — la fréquence du pas physique et les attaches (2026-12-03)

Rejouer :

```powershell
cargo test --release -p ax-physics --test attaches cap53_frequences_des_attaches -- --ignored --nocapture
```

## Conditions

- Machine : AMD Ryzen 7 5800X, Windows 11 ; banc natif en `release`, un seul thread, sans Minecraft (aucun jeu ne
  tournait : verrou des lancements tenu). Trois passes.
- Ticks de 50 ms, pas physique de 30, 60 ou 120 Hz (60 aujourd'hui).
- **Chaîne** : huit attelages (`hitch`) pendus à un ancrage, le dernier maillon poussé de 200 N·s ; écart entre deux
  ancrages joints, pendant dix secondes.
- **Corde** : 500 kg lâchés au bout d'une corde (`rope`) de 3 m molle de 50 cm ; allongement au-delà de 3 m.
- **Treuil** : 256 kg remontés de 5 m à 2 m à 1 m/s ; allongement au-delà de la longueur commandée.
- **Coût** : 32 paires attelées en chute, 400 ticks, le minimum de cinq passes.

## Résultats

| pas physique | chaîne : écart maximal / final (mm) | corde : allongement final (mm) | treuil : dépassement (mm) | 32 attelages (ms par tick) | sans attaches (ms par tick) |
|---|---|---|---|---|---|
| 30 Hz | 16,8 / 11,0 | 100,7 | 0,0 | 0,132 à 0,134 | 0,054 à 0,056 |
| **60 Hz** (aujourd'hui) | 3,6 / 2,8 | 155,0 | 0,0 | 0,262 à 0,265 | 0,108 à 0,111 |
| 120 Hz | 0,9 / 0,7 | 269,3 | 0,0 | 0,520 à 0,525 | 0,211 à 0,218 |

Les précisions sont identiques aux trois passes ; les coûts varient de moins de 3 %.

## Ce que la mesure montre

- La **chaîne** se resserre d'environ quatre fois à chaque doublement du pas ; à 60 Hz, l'écart reste sous 4 mm.
- Le **treuil**, rigide, ne s'allonge à aucune fréquence ; la charge arrive à −2,000 m.
- La **corde ne garde pas la même raideur d'une fréquence à l'autre** : sous la même charge, sa tension se stabilise au
  poids (4 905 N, relevé par une sonde jusqu'à 60 s) mais son allongement vaut 101, 155 puis 269 mm. Un ressort de 3 Hz
  idéal s'allongerait de g/(2π·3)² = 28 mm. La corde ne revient pas vers cette valeur : elle reste où sa vitesse s'est
  annulée. La cause est dans la contrainte souple du solveur (`rapier`) — **hypothèse**, non démontrée : la passe de
  relaxation, sans ressort, ne laisse pas l'allongement redescendre.
- Le coût des attaches double avec la fréquence, comme celui des corps sans attache.

## Conséquences

- Une fréquence de pas différente (serveur, niveau de qualité, véhicule lointain) **changerait le jeu** : une charge
  pendue ne serait pas à la même hauteur. Aucune extension de CAP-53 ne doit toucher au pas physique sans traiter la
  corde ; R-841 interdit de toute façon au gouverneur un réglage qui change le résultat.
- À 60 Hz, la « sangle de 3 Hz » d'ADR-171 (précision 8d) s'étire en fait comme un ressort bien plus mou
  (≈ 1,3 Hz pour 500 kg, calculé depuis les 155 mm). **Rien n'est changé** : le choc de retension mesuré au film
  (3,5 kN) tient à ce comportement ; le rendre fidèle à 3 Hz raidirait la corde et relèverait ce choc.
  Killian a gardé le comportement et demandé qu'il soit documenté (2026-12-03).

## Ce que la mesure ne dit pas

- Une seule charge pour la corde ; ni corde qui se balance, ni deux assemblies dynamiques au bout d'une corde.
- Ni le coût en jeu, ni les rapports et la réplication des attaches côté Java.
- Restent à mesurer pour CAP-53 : l'animation et la prédiction du client sous charge.

# B-13 et B-16 — le serveur dédié, quatre joueurs, 0 à 100 véhicules (2026-12-12)

Les bancs B-13 (réseau : coût d'encodage et d'envoi, octets par seconde et par joueur) et B-16 (coût d'AXION dans le
tick, à vide et en charge) de la PARTIE 30, pris par le banc en jeu `MesurePerformance` (CAP-53). Résultats archivés
sous [`benchmarks/results/B-13/`](../../benchmarks/results/B-13/) et
[`B-16/`](../../benchmarks/results/B-16/) : une course de 60 s après 30 s d'échauffement par palier, cinq courses
indépendantes (un serveur neuf chacune), chaque tick gardé.

## En bref

- **Poste de développement, pas le matériel de référence** (R-2252) : non publiable (R-2230). ADR-131 remet à M12 la
  publication de B-16 ; ces fichiers n'en changent rien.
- Le serveur tient **20 TPS** et aucun tick de plus de 50 ms dans les 25 fenêtres.
- **B-16**, le temps d'AXION en fin de tick, p50 sur les cinq courses : 0,15 ms à vide, 0,40 à 1 véhicule, 0,71 à 8,
  1,68 à 32, **4,57 ms à 100 véhicules** (p95 5,37 ms ; fenêtre aux paliers mêlés, voir ci-dessous).
- **B-13**, encodage et envoi d'un tick aux quatre joueurs, p50 : 51 µs à 8 véhicules, 101 µs à 32, **265 µs à 100**
  (p95 384 µs). Débit d'un joueur : **5,5 ko/s à 8 véhicules, 21,9 ko/s à 32, 32,8 ko/s à 100** (course sans
  dégradation), soit 0,19 à 0,98 ko/s par assembly suivie (0,38 à 100 véhicules sans dégradation).
- À 100 véhicules, **le gouverneur dégrade dans quatre courses sur cinq** (budget de simulation de 3 ms). Le pas
  natif seul coûte 1,30 ms à 100 véhicules (B-04) ; ce que le gouverneur juge n'est pas décomposé ici.

## Les chiffres

| Véhicules | B-16 p50 (ms) | B-16 p95 (ms) | étendue des p50 des 5 courses | B-13 p50 (µs) | B-13 p95 (µs) | débit par joueur (ko/s) |
|---:|---:|---:|---|---:|---:|---|
| 0 | 0,152 | 0,194 | 0,151 – 0,155 | 0 | 0 | 0 |
| 1 | 0,396 | 1,133 | 0,389 – 0,405 | 0 | 0 | 0 |
| 8 | 0,710 | 1,456 | 0,684 – 0,725 | 50,9 | 82,5 | 5,5 |
| 32 | 1,684 | 2,452 | 1,664 – 1,751 | 100,6 | 149,1 | 21,9 |
| 100 | 4,573 | 5,372 | 4,156 – 4,696 | 265,2 | 383,5 | 16,7 – 32,8 |

Les p50 et p95 réunissent les 5 × 1 200 ticks. Le pire tick d'une fenêtre va jusqu'à 33 ms (B-16, 100 véhicules) et
9,5 ms (B-13, 32 véhicules) ; aucun ne dépasse les 50 ms du tick. Le tick entier du serveur (hors AXION) est dans
`series` des fichiers, pas dans ce tableau.

## Ce que ces chiffres ne disent pas

- **100 véhicules mêle plusieurs paliers du gouverneur** (`config.paliers_du_gouverneur`, ticks par palier, 0 = NORMAL,
  4 = SAFE) : course 1 tout en NORMAL ; course 2 : D1 495, D2 300, D3 300, SAFE 105 ; course 3 : D1 695, D2 505 ;
  course 4 : D2 295, D3 305, SAFE 600 ; course 5 : NORMAL 195, D1 1 005. La dispersion de B-13 à 100 véhicules (16,7 à
  32,8 ko/s) vient de là. Seule la course 1 est un NORMAL pur : p50 de B-16 4,53 ms, 32,8 ko/s.
- **B-13 est vide à 0 et 1 véhicule** : les quatre joueurs simulés ne suivent aucune assembly à ce palier
  (`assemblies_suivies_moyen` = 0). Ces deux fichiers ne prouvent rien sur le réseau ; aucun chiffre n'en est tiré.
  Les débits identiques à l'octet près d'une course à l'autre à 8 et 32 véhicules (5 489 et 21 898 o/s) viennent d'un
  état déterministe : des véhicules en cercle, un tampon par tick de même taille.
- **B-16 mesure la fin du tick** : tous les écouteurs de fin de tick, de la priorité la plus haute à la plus basse
  (`fins_ns`). Ce que le tick d'une entité AXION fait *dans* le tick vanilla n'y est pas : ce coût est dans le tick
  entier (`series`), pas dans cette série. « À vide » (0 véhicule) vaut donc 0,15 ms de fin de tick.
- Les joueurs sont simulés (`JoueurSimule`) : leur trame réseau est celle d'un joueur connecté, pas d'un client qui
  rend. Quatre spectateurs ; un client réel ajouterait la charge de son rendu au poste.
- Une seule définition de véhicule (`axion:test/vehicule`), sol plat, monde sans créatures, réglages par défaut.

## Mémoire des JVM (relevée à chaque course, au pic)

| Processus | `-Xmx` | résident au pic | privé au pic |
|---|---|---|---|
| serveur de jeu | **8 172 Mo** (défaut : le quart des 32 Go ; non réglé) | 1 792 à 2 595 Mo | 2 017 à 2 918 Mo |
| démon Gradle | 3 Go | 580 à 896 Mo | 723 à 955 Mo |
| lanceur Gradle | 64 Mo | 112 à 117 Mo | 189 à 193 Mo |

Le tas du serveur monte à **1 964 Mo au plus** (`tas_max_mo`, course 4, 100 véhicules), de 2 à 5 ramasse-miettes par
fenêtre. Le `-Xmx` par défaut de 8 Go est quatre fois ce qui sert : **4 Go suffiraient avec une marge de deux**, et
laisseraient 4 Go de plus aux sessions qui partagent le poste. Le banc ne règle pas encore `-Xmx` ; le prochain lot de
mesures le fera.

## Conditions

- AMD Ryzen 7 5800X (8 cœurs, 16 threads), 32 Go, Windows 11, JDK 17.0.20.1 (Temurin). Natif compilé en `release`.
  Moteur de `7988dec8`, serveur dédié de développement (`runServer`).
- Pris seul sous le verrou partagé des lancements (06:43 à 07:30 heure locale), après un relevé de la charge du
  processeur avant chaque course ; la charge pendant chaque fenêtre est relevée par famille de processus dans
  `.runs/campagne/mesure/banc-N/rapport.md` (non archivé : dossier local).
- Rejouer : `python tools/campagne/mesure.py --banc --spectateurs 4 --paliers 0,1,8,32,100 --nom banc-N` cinq fois,
  puis `python tools/bench/bench.py import-mesure .runs/campagne/mesure/banc-{1,2,3,4,5}/rapport.json --commit <sha>
  --date <UTC> --cpu "<modèle>" --os windows --cores 16 --jvm <version>` (voir
  [`tools/bench/README.md`](../../tools/bench/README.md)).

# CAP-53 — le serveur avec des joueurs connectés (2026-12-11)

La passe que la première mesure ([`CAP-53-serveur-2026-11-25.md`](CAP-53-serveur-2026-11-25.md)) n'avait pas faite :
le serveur avec de vrais clients connectés et au volant.

## En bref

- Le serveur tient **20 TPS dans toutes les séries**, jusqu'à 128 véhicules, quatre joueurs connectés dont les
  conducteurs.
- **Le budget de simulation (3 ms) est dépassé** à 128 véhicules simples, comme le 2026-11-25, et **dès 32 véhicules à
  couplage** accompagnés chacun d'une caisse posée : le gouverneur descend au palier `SAFE`, qui fige tout véhicule sans
  joueur au volant. Rien n'est corrigé ici.
- Sans gouverneur, ces 128 véhicules à couplage (514 corps) coûtent un pas de 15,9 ms et un tick de 23 ms.
- Tout le pas reste sur le thread du serveur : le pool natif `axion-job` ne consomme rien.

## Rejouer

JDK 17 dans `JAVA_HOME`, rien d'autre qui tourne. Chaque commande est une course ; `--nom` la range sous
`.runs/campagne/mesure/<nom>/`.

```bash
python tools/campagne/mesure.py --nom temoin-1
python tools/campagne/mesure.py --clients 4 --nom joueurs-1
python tools/campagne/mesure.py --clients 4 --vehicule axion:test/vehicule_engrenage --corps 1 --nom couplage-1
python tools/campagne/mesure.py --clients 4 --vehicule axion:test/vehicule_engrenage --corps 1 \
    --budget-sim 0 --paliers 8,32,64,128 --nom libre-1
python tools/campagne/mesure.py --agreger temoin-1 temoin-2 temoin-3 --autres-max 2.5
```

## Conditions

- Machine : AMD Ryzen 7 5800X (8 cœurs, 16 threads), 32 Go, GeForce RTX 4060, Windows 11. Le serveur **et** les
  quatre clients tournent sur cette machine.
- Moteur de `a9eefb6d` (après ADR-202 et ADR-203) ; seuls le contenu de développement et l'outil de mesure ont changé.
  Natif compilé en `release`. Serveur dédié de développement
  (`runServer`), monde plat, sans créatures, vue du serveur par défaut.
- Chaque course passe par le verrou partagé des lancements, seule : avant chacune, le processeur est relevé sur 15 s
  (25 % au plus) ; pendant chaque fenêtre, la charge de la machine est relevée par famille de processus.
- **Courses croisées** : une fenêtre où les processus étrangers à la course ont pris plus de 2,5 cœurs est écartée
  (`--autres-max 2.5`, critère sur la charge, jamais sur le résultat). Trois le sont : `temoin-3` à 0 et 1 véhicule
  (un build sous Unity et `dotnet`, et `node`, 3 à 4 cœurs) et `joueurs-2` à 8 véhicules (2,9 cœurs). Ces cases n'ont
  que deux courses.
- Un éditeur Unity resté actif (environ un cœur) a tourné pendant une partie des courses, dont `libre-3` : ses pas sont
  de 8 à 13 % au-dessus de `libre-2`. La cause de cet écart n'est pas établie ; les deux figurent dans l'étendue.
- Trois courses par série, deux pour la série libre. Par palier : 600 ticks d'établissement, puis une fenêtre de 600 ticks (30 s). Véhicules en grille, douze par rang, un
  tous les 16 blocs.
- **Joueurs** : à chaque palier, les quatre véhicules les plus proches du milieu de la grille reçoivent un joueur au
  volant ; son client appuie sur l'accélérateur jusqu'à 6 m/s et braque à gauche deux ticks sur cinq. Le serveur conduit
  les autres véhicules en cercle. Les joueurs sans véhicule (paliers 0 et 1) volent au-dessus de la grille.
- **Clients** : 854 × 480, distance de rendu 8, 30 images par seconde, `-Xmx2G`, souris libre (vérifié au journal de
  chacun).

| série | ce qu'elle pose |
|---|---|
| témoin | les conditions du 2026-11-25 : `axion:test/vehicule`, sans joueur |
| joueurs | les mêmes véhicules, 4 joueurs connectés dont les conducteurs |
| couplage | 4 joueurs ; `axion:test/vehicule_engrenage` (trois corps, deux joints, un engrenage : ADR-203) et un corps posé au sol par véhicule, tenu éveillé (ADR-202) |
| libre | la série couplage avec `budgets.sim_ns_per_tick = 0` : le gouverneur ne descend plus, le pas se mesure en entier |

## Comparaison

<!-- COMPARAISON -->
### Pas natif moyen (ms)

| véhicules | temoin (3 courses) | joueurs (3 courses) | couplage (3 courses) | libre (2 courses) |
|---|---|---|---|---|
| 0 | 0,00 | 0,00 | 0,00 | - |
| 1 | 0,10 | 0,11 [0,10 – 0,12] | 0,29 [0,28 – 0,30] | - |
| 8 | 0,37 [0,32 – 0,38] | 0,36 [0,35 – 0,37] | 1,28 [1,16 – 1,70] | 1,27 [1,22 – 1,32] |
| 32 | 1,00 [0,97 – 1,11] | 1,11 [1,09 – 1,18] | 3,38 [3,25 – 3,60] | 4,12 [3,93 – 4,31] |
| 64 | 1,92 [1,85 – 2,10] | 2,02 [1,95 – 2,15] | 2,39 [1,38 – 2,94] | 7,88 [7,53 – 8,23] |
| 128 | 4,03 [2,52 – 4,13] | 3,76 [3,62 – 3,98] | 1,52 [1,41 – 7,14] | 15,89 [14,94 – 16,85] |

### Pas natif p95 (ms)

| véhicules | temoin (3 courses) | joueurs (3 courses) | couplage (3 courses) | libre (2 courses) |
|---|---|---|---|---|
| 0 | 0,00 | 0,00 | 0,00 | - |
| 1 | 0,11 [0,11 – 0,12] | 0,15 [0,14 – 0,15] | 0,41 [0,37 – 0,42] | - |
| 8 | 0,51 [0,37 – 0,62] | 0,49 | 1,69 [1,47 – 2,81] | 1,72 [1,68 – 1,75] |
| 32 | 1,15 [1,07 – 1,41] | 1,40 [1,37 – 1,55] | 4,02 [3,80 – 4,79] | 5,23 [4,64 – 5,81] |
| 64 | 2,45 [2,09 – 2,71] | 2,72 [2,48 – 2,75] | 6,01 [1,84 – 7,40] | 9,79 [8,71 – 10,87] |
| 128 | 5,13 [4,62 – 5,21] | 4,75 [4,52 – 5,09] | 1,93 [1,66 – 13,59] | 18,42 [16,39 – 20,45] |

### Tick du serveur entier, moyen (ms)

| véhicules | temoin (3 courses) | joueurs (3 courses) | couplage (3 courses) | libre (2 courses) |
|---|---|---|---|---|
| 0 | 0,94 [0,89 – 0,98] | 2,00 [1,86 – 2,00] | 1,97 [1,81 – 2,04] | - |
| 1 | 1,01 [0,97 – 1,05] | 2,65 [2,62 – 3,13] | 3,54 [2,50 – 4,14] | - |
| 8 | 1,43 [1,23 – 1,43] | 2,99 [2,95 – 3,04] | 5,31 [3,67 – 7,26] | 4,45 [4,36 – 4,54] |
| 32 | 2,39 [2,22 – 2,49] | 4,51 [4,19 – 4,83] | 7,94 [6,91 – 8,45] | 8,11 [7,82 – 8,41] |
| 64 | 3,77 [3,49 – 3,95] | 6,05 [5,65 – 6,13] | 6,39 [6,38 – 8,24] | 12,94 [12,50 – 13,37] |
| 128 | 7,16 [5,26 – 7,30] | 9,43 [8,60 – 9,57] | 7,33 [6,70 – 13,15] | 23,02 [21,89 – 24,15] |

### Tick du serveur entier, p95 (ms)

| véhicules | temoin (3 courses) | joueurs (3 courses) | couplage (3 courses) | libre (2 courses) |
|---|---|---|---|---|
| 0 | 2,33 [2,32 – 2,34] | 2,44 [2,23 – 2,45] | 2,53 [2,19 – 2,61] | - |
| 1 | 1,66 [1,65 – 1,66] | 3,71 [3,43 – 4,32] | 4,80 [3,40 – 5,94] | - |
| 8 | 2,19 [1,82 – 2,29] | 4,08 [4,05 – 4,11] | 7,25 [4,91 – 14,59] | 6,02 [5,78 – 6,26] |
| 32 | 3,17 [2,82 – 3,49] | 6,01 [5,53 – 6,94] | 10,04 [8,64 – 11,57] | 10,43 [9,65 – 11,21] |
| 64 | 4,86 [4,04 – 5,20] | 8,03 [7,40 – 8,27] | 10,51 [8,15 – 13,50] | 15,96 [15,04 – 16,87] |
| 128 | 9,14 [7,77 – 9,16] | 12,05 [10,86 – 12,11] | 9,25 [7,81 – 20,50] | 27,33 [25,00 – 29,66] |

### Fin de tick d'AXION, moyen (ms)

| véhicules | temoin (3 courses) | joueurs (3 courses) | couplage (3 courses) | libre (2 courses) |
|---|---|---|---|---|
| 0 | 0,19 [0,18 – 0,20] | 0,14 [0,13 – 0,15] | 0,14 [0,13 – 0,15] | - |
| 1 | 0,48 [0,46 – 0,49] | 0,64 [0,57 – 0,71] | 0,91 [0,83 – 0,94] | - |
| 8 | 0,85 [0,74 – 0,89] | 1,06 [1,00 – 1,12] | 2,18 [1,99 – 3,08] | 2,11 [2,04 – 2,18] |
| 32 | 1,80 [1,69 – 1,91] | 2,28 [2,22 – 2,33] | 5,20 [4,95 – 5,47] | 5,64 [5,40 – 5,87] |
| 64 | 3,06 [2,86 – 3,26] | 3,56 [3,42 – 3,80] | 4,44 [3,58 – 5,28] | 10,30 [9,88 – 10,71] |
| 128 | 6,24 [4,40 – 6,42] | 6,39 [6,33 – 6,89] | 5,38 [4,85 – 10,97] | 20,15 [18,91 – 21,39] |

### CPU du thread serveur (ms par tick)

| véhicules | temoin (3 courses) | joueurs (3 courses) | couplage (3 courses) | libre (2 courses) |
|---|---|---|---|---|
| 0 | 2,62 [2,32 – 2,92] | 2,68 [2,60 – 2,81] | 1,98 [1,35 – 2,37] | - |
| 1 | 2,29 [2,08 – 2,50] | 3,59 [3,07 – 3,59] | 3,80 [2,76 – 3,80] | - |
| 8 | 2,34 [2,19 – 2,58] | 4,08 [3,70 – 4,45] | 5,29 [4,66 – 7,06] | 5,30 [4,69 – 5,91] |
| 32 | 3,15 [3,05 – 3,36] | 6,15 [5,50 – 6,67] | 7,92 [7,76 – 8,93] | 8,63 [8,46 – 8,80] |
| 64 | 4,66 [4,58 – 5,21] | 7,13 [7,03 – 7,50] | 6,95 [6,80 – 8,65] | 13,69 [13,67 – 13,70] |
| 128 | 7,94 [5,39 – 7,97] | 10,31 [9,90 – 11,07] | 7,74 [7,40 – 13,62] | 23,40 [22,84 – 23,96] |

### Ticks de la fenêtre au palier SAFE (%)

| véhicules | temoin (3 courses) | joueurs (3 courses) | couplage (3 courses) | libre (2 courses) |
|---|---|---|---|---|
| 0 | 0 | 0 | 0 | - |
| 1 | 0 | 0 | 0 | - |
| 8 | 0 | 0 | 0 | 0 |
| 32 | 0 | 0 | 1 | 0 |
| 64 | 0 | 0 | 84 [66 – 100] | 0 |
| 128 | 1 [1 – 34] | 1 | 100 [50 – 100] | 0 |

### Ticks de la fenêtre en palier dégradé, SAFE compris (%)

| véhicules | temoin (3 courses) | joueurs (3 courses) | couplage (3 courses) | libre (2 courses) |
|---|---|---|---|---|
| 0 | 0 | 0 | 0 | - |
| 1 | 0 | 0 | 0 | - |
| 8 | 0 | 0 | 0 | 0 |
| 32 | 0 | 0 | 100 | 0 |
| 64 | 0 | 0 | 100 | 0 |
| 128 | 100 | 100 | 100 | 0 |

Le 2026-11-25, sans joueur, une passe (pas natif moyen ms / thread serveur ms par tick / palier) : 0 véh. 0,00 / 2,40 / 0 ; 1 véh. 0,08 / 1,01 / 0 ; 8 véh. 0,29 / 2,55 / 0 ; 32 véh. 0,93 / 2,50 / 0 ; 64 véh. 1,71 / 4,12 / 0 ; 128 véh. 3,33 / 6,43 / 3.
<!-- /COMPARAISON -->

## Ce que la mesure montre

**Le serveur tient 20 TPS partout.** Un seul tick de plus de 50 ms sur l'ensemble des fenêtres (61,6 ms, série
joueurs, un véhicule, une course).

**Ce que coûtent quatre joueurs** (série joueurs contre série témoin, même jour, mêmes véhicules) :

- tick entier moyen : 1,1 à 2,3 ms de plus à chaque palier ; CPU du thread serveur : jusqu'à 3 ms de plus ;
- la part que la mesure attribue à AXION en fin de tick ne monte que de 0,5 ms au plus, dont l'envoi des instantanés
  (0,1 à 0,4 ms) ;
- le pas natif ne bouge pas au-delà de la dispersion ;
- le débit des instantanés plafonne dès 32 véhicules vers 128 Kio/s à quatre, soit le plafond par joueur
  (`net.max_bytes_per_second_per_player`, 32 Kio/s) ;
- les entrées des conducteurs arrivent une par tick, et leur client prédit 99 à 100 % des ticks (médianes) ;
- leur vitesse baisse quand la grille se remplit (6,1 m/s jusqu'à 8 véhicules, 4,3 à 128) ; la cause n'est pas relevée.

**Le budget de simulation.** À 128 véhicules simples, avec ou sans joueurs, la fenêtre entière est en palier dégradé
et touche `SAFE` à sa fin, comme le 2026-11-25 (palier 3 alors). Avec les véhicules à couplage, le gouverneur est
dégradé sur toute la fenêtre dès 32 véhicules (128 corps), et à `SAFE` la plus grande partie du temps à 64 et 128 :
**ces lignes de la série couplage mesurent un monde figé, pas un coût** — la vitesse moyenne y tombe vers zéro et le
pas « baisse » à 128.

**Le coût du pas sans gouverneur** (série libre) : 1,3 / 4,1 / 7,9 / 15,9 ms à 8 / 32 / 64 / 128 véhicules à couplage
avec caisse, soit environ 0,12 à 0,16 ms par véhicule. Rapporté au corps rigide actif, le pas coûte à peu près la même
chose avec ou sans couplage (environ 0,03 ms : 1,92 ms pour 64 véhicules simples, 7,88 ms pour 257 corps) : ce que paie
cette série vient d'abord de ses quatre corps par véhicule. Ce calcul n'isole pas le couplage.

**Les threads et les cœurs.** Le pool `axion-job` ne consomme aucun temps CPU dans aucune fenêtre ; le processus du
serveur utilise au plus 0,61 cœur sur 16.

**La mémoire.** Serveur : 2,5 Go résidents au plus (`-Xmx` non réglé, plafond du tas 8 172 Mo), tas au plus 1,8 Go.
Clients : 1,6 Go au plus chacun sous `-Xmx2G`. Démon Gradle : 0,74 Go.

**Contre le 2026-11-25** (série témoin, mêmes conditions) : pas natif moyen 0,37 contre 0,29 ms à 8 véhicules, 1,00
contre 0,93 à 32, 1,92 contre 1,71 à 64, 4,03 contre 3,33 à 128 — de 8 à 28 % de plus. La cause n'est pas isolée :
seize jours de changements séparent les deux relevés, et le premier n'avait qu'une passe.

**Deux autres budgets dépassés, hors des coûts comparés :**

- `budgets.idle_hook_ns` (50 µs) : dans les neuf courses qui commencent à zéro véhicule, le journal dit le tick à vide
  trop long, p95 de 234 à 647 µs, dans les premières centaines de ticks. Cause non établie.
- `persistence.journal_ns_per_tick` (200 µs) : à la création de dizaines de véhicules d'un coup, le journal latéral
  prend de 0,55 à 1,3 ms sur un tick, hors des fenêtres.

## Les relevés par série

Médiane [minimum – maximum] des courses.

<!-- SERIES -->
### Série temoin

Courses : temoin-1, temoin-2, temoin-3 (3). Médiane [minimum – maximum].

| grandeur | 0 véh. | 1 véh. | 8 véh. | 32 véh. | 64 véh. | 128 véh. |
|---|---|---|---|---|---|---|
| TPS | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] |
| tick moyen (ms) | 0.94 [0.89 – 0.98] | 1.01 [0.97 – 1.05] | 1.43 [1.23 – 1.43] | 2.39 [2.22 – 2.49] | 3.77 [3.49 – 3.95] | 7.16 [5.26 – 7.30] |
| tick p95 (ms) | 2.33 [2.32 – 2.34] | 1.66 [1.65 – 1.66] | 2.19 [1.82 – 2.29] | 3.17 [2.82 – 3.49] | 4.86 [4.04 – 5.20] | 9.14 [7.77 – 9.16] |
| tick max (ms) | 3.4 [3.3 – 3.5] | 2.6 [2.1 – 3.0] | 3.2 [2.2 – 5.1] | 4.4 [3.3 – 4.5] | 6.3 [5.2 – 7.5] | 12.7 [9.8 – 19.3] |
| fin de tick d'AXION (ms) | 0.19 [0.18 – 0.20] | 0.48 [0.46 – 0.49] | 0.85 [0.74 – 0.89] | 1.80 [1.69 – 1.91] | 3.06 [2.86 – 3.26] | 6.24 [4.40 – 6.42] |
| pas natif moyen (ms) | 0.00 [0.00 – 0.00] | 0.10 [0.10 – 0.10] | 0.37 [0.32 – 0.38] | 1.00 [0.97 – 1.11] | 1.92 [1.85 – 2.10] | 4.03 [2.52 – 4.13] |
| pas natif p95 (ms) | 0.00 [0.00 – 0.00] | 0.11 [0.11 – 0.12] | 0.51 [0.37 – 0.62] | 1.15 [1.07 – 1.41] | 2.45 [2.09 – 2.71] | 5.13 [4.62 – 5.21] |
| dont intégration (ms) | 0.00 [0.00 – 0.00] | 0.07 [0.07 – 0.07] | 0.23 [0.19 – 0.24] | 0.54 [0.52 – 0.60] | 0.98 [0.95 – 1.09] | 2.00 [1.27 – 2.06] |
| dont joints (ms) | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] |
| dont contacts (ms) | 0.000 [0.000 – 0.000] | 0.003 [0.002 – 0.003] | 0.005 [0.004 – 0.005] | 0.010 [0.010 – 0.011] | 0.019 [0.017 – 0.021] | 0.037 [0.023 – 0.037] |
| envoi des instantanés (ms) | 0.000 [0.000 – 0.000] | 0.000 [0.000 – 0.000] | 0.000 [0.000 – 0.000] | 0.000 [0.000 – 0.000] | 0.000 [0.000 – 0.000] | 0.000 [0.000 – 0.000] |
| CPU du thread serveur (ms/tick) | 2.62 [2.32 – 2.92] | 2.29 [2.08 – 2.50] | 2.34 [2.19 – 2.58] | 3.15 [3.05 – 3.36] | 4.66 [4.58 – 5.21] | 7.94 [5.39 – 7.97] |
| cœurs du processus serveur | 0.07 [0.06 – 0.07] | 0.08 [0.08 – 0.08] | 0.07 [0.07 – 0.08] | 0.10 [0.09 – 0.10] | 0.10 [0.10 – 0.11] | 0.18 [0.16 – 0.20] |
| palier du gouverneur (le plus haut) | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 4 [4 – 4] |
| ticks de la fenêtre en palier dégradé (%) | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 100 [100 – 100] |
| ticks de la fenêtre au palier SAFE (%) | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 1 [1 – 34] |
| ticks au-delà de 50 ms | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] |
| tas max (Mo) | 756 [618 – 894] | 700 [661 – 738] | 904 [563 – 961] | 1041 [763 – 1052] | 1081 [820 – 1113] | 1118 [852 – 1150] |
| tas après GC (Mo) | 284 [142 – 426] | 279 [136 – 421] | 421 [299 – 504] | 421 [299 – 504] | 421 [292 – 505] | 422 [284 – 506] |
| GC (ms par fenêtre) | 0 [0 – 0] | 1 [0 – 2] | 0 [0 – 2] | 2 [1 – 3] | 2 [2 – 3] | 4 [4 – 6] |
| vitesse moyenne (m/s) | 0.0 [0.0 – 0.0] | 6.2 [6.2 – 6.2] | 6.2 [6.2 – 6.2] | 6.2 [6.2 – 6.2] | 6.3 [6.3 – 6.3] | 6.2 [4.1 – 6.2] |
| octets d'instantanés par seconde | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] |
| assemblies suivies (somme des joueurs) | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] |
| machine (%) | 8.7 [7.3 – 10.1] | 3.3 [2.6 – 4.1] | 7.1 [2.7 – 10.8] | 9.2 [2.8 – 9.2] | 9.2 [3.6 – 9.7] | 9.4 [6.5 – 12.3] |
| pool natif axion-job (s CPU par fenêtre) | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] |
| threads réseau Netty (s CPU par fenêtre) | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] |
| compilateur C2 (s CPU par fenêtre) | 0.28 [0.28 – 0.28] | 0.63 [0.55 – 0.72] | 0.42 [0.28 – 0.48] | 0.75 [0.73 – 0.77] | 0.12 [0.09 – 0.19] | 0.48 [0.45 – 0.83] |
| cœurs des clients | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] |
| cœurs des autres processus | 1.32 [1.09 – 1.55] | 0.45 [0.34 – 0.57] | 1.07 [0.37 – 1.66] | 1.37 [0.36 – 1.37] | 1.37 [0.46 – 1.46] | 1.35 [0.86 – 1.78] |
| corps actifs (le plus) | 0 [0 – 0] | 1 [1 – 1] | 8 [8 – 8] | 32 [32 – 32] | 64 [64 – 64] | 128 [128 – 128] |
| conducteurs | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] |
| vitesse des conducteurs (m/s) | 0.0 [0.0 – 0.0] | 0.0 [0.0 – 0.0] | 0.0 [0.0 – 0.0] | 0.0 [0.0 – 0.0] | 0.0 [0.0 – 0.0] | 0.0 [0.0 – 0.0] |
| entrées appliquées par tick et par conducteur | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] |
| ticks prédits chez les conducteurs (%) | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] |

Mémoire résidente au pic, toutes courses : daemon 663 Mo ; serveur 1643 Mo ; wrapper 114 Mo.
Lignes étrangères au verrou pendant une fenêtre : aucune.
Fenêtres écartées (autres processus au-delà de 2.5 cœurs) : temoin-3 à 0 véh. (3.0 cœurs) ; temoin-3 à 1 véh. (4.0 cœurs).

### Série joueurs

Courses : joueurs-1, joueurs-2, joueurs-3 (3). Médiane [minimum – maximum].

| grandeur | 0 véh. | 1 véh. | 8 véh. | 32 véh. | 64 véh. | 128 véh. |
|---|---|---|---|---|---|---|
| TPS | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] |
| tick moyen (ms) | 2.00 [1.86 – 2.00] | 2.65 [2.62 – 3.13] | 2.99 [2.95 – 3.04] | 4.51 [4.19 – 4.83] | 6.05 [5.65 – 6.13] | 9.43 [8.60 – 9.57] |
| tick p95 (ms) | 2.44 [2.23 – 2.45] | 3.71 [3.43 – 4.32] | 4.08 [4.05 – 4.11] | 6.01 [5.53 – 6.94] | 8.03 [7.40 – 8.27] | 12.05 [10.86 – 12.11] |
| tick max (ms) | 3.1 [2.8 – 3.3] | 48.5 [12.2 – 61.6] | 8.5 [7.1 – 9.9] | 12.6 [10.4 – 24.7] | 16.1 [12.8 – 20.9] | 18.3 [17.8 – 19.8] |
| fin de tick d'AXION (ms) | 0.14 [0.13 – 0.15] | 0.64 [0.57 – 0.71] | 1.06 [1.00 – 1.12] | 2.28 [2.22 – 2.33] | 3.56 [3.42 – 3.80] | 6.39 [6.33 – 6.89] |
| pas natif moyen (ms) | 0.00 [0.00 – 0.00] | 0.11 [0.10 – 0.12] | 0.36 [0.35 – 0.37] | 1.11 [1.09 – 1.18] | 2.02 [1.95 – 2.15] | 3.76 [3.62 – 3.98] |
| pas natif p95 (ms) | 0.00 [0.00 – 0.00] | 0.15 [0.14 – 0.15] | 0.49 [0.49 – 0.49] | 1.40 [1.37 – 1.55] | 2.72 [2.48 – 2.75] | 4.75 [4.52 – 5.09] |
| dont intégration (ms) | 0.00 [0.00 – 0.00] | 0.08 [0.07 – 0.09] | 0.23 [0.22 – 0.24] | 0.61 [0.59 – 0.65] | 1.01 [0.94 – 1.12] | 1.76 [1.65 – 1.91] |
| dont joints (ms) | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] |
| dont contacts (ms) | 0.000 [0.000 – 0.000] | 0.003 [0.003 – 0.003] | 0.007 [0.006 – 0.007] | 0.016 [0.015 – 0.016] | 0.029 [0.024 – 0.031] | 0.055 [0.051 – 0.060] |
| envoi des instantanés (ms) | 0.000 [0.000 – 0.000] | 0.098 [0.072 – 0.100] | 0.087 [0.075 – 0.099] | 0.221 [0.162 – 0.223] | 0.241 [0.225 – 0.286] | 0.391 [0.337 – 0.394] |
| CPU du thread serveur (ms/tick) | 2.68 [2.60 – 2.81] | 3.59 [3.07 – 3.59] | 4.08 [3.70 – 4.45] | 6.15 [5.50 – 6.67] | 7.13 [7.03 – 7.50] | 10.31 [9.90 – 11.07] |
| cœurs du processus serveur | 0.11 [0.10 – 0.12] | 0.19 [0.15 – 0.24] | 0.20 [0.19 – 0.21] | 0.28 [0.27 – 0.34] | 0.24 [0.21 – 0.25] | 0.36 [0.29 – 0.41] |
| palier du gouverneur (le plus haut) | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 4 [4 – 4] |
| ticks de la fenêtre en palier dégradé (%) | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 100 [100 – 100] |
| ticks de la fenêtre au palier SAFE (%) | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 1 [1 – 1] |
| ticks au-delà de 50 ms | 0 [0 – 0] | 0 [0 – 1] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] |
| tas max (Mo) | 1080 [958 – 1330] | 1089 [988 – 1234] | 1042 [989 – 1095] | 1086 [1006 – 1089] | 1040 [972 – 1114] | 995 [976 – 1118] |
| tas après GC (Mo) | 514 [322 – 516] | 538 [337 – 540] | 431 [329 – 533] | 343 [324 – 534] | 330 [324 – 523] | 330 [327 – 510] |
| GC (ms par fenêtre) | 0 [0 – 0] | 2 [0 – 8] | 4 [2 – 6] | 8 [6 – 9] | 14 [8 – 18] | 13 [12 – 14] |
| vitesse moyenne (m/s) | 0.0 [0.0 – 0.0] | 6.1 [6.1 – 6.1] | 6.0 [6.0 – 6.0] | 5.4 [5.3 – 5.4] | 4.8 [4.4 – 5.5] | 4.9 [4.8 – 5.2] |
| octets d'instantanés par seconde | 0 [0 – 0] | 15640 [15639 – 15640] | 76562 [76558 – 76566] | 125790 [124810 – 130700] | 130247 [127255 – 131067] | 130801 [129618 – 130810] |
| assemblies suivies (somme des joueurs) | 0 [0 – 0] | 4 [4 – 4] | 29 [29 – 29] | 99 [93 – 109] | 172 [170 – 187] | 257 [250 – 320] |
| machine (%) | 12.3 [6.1 – 12.6] | 14.7 [8.5 – 20.9] | 12.6 [12.3 – 12.8] | 13.6 [11.0 – 18.7] | 10.8 [9.0 – 18.5] | 12.3 [9.1 – 18.1] |
| pool natif axion-job (s CPU par fenêtre) | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] |
| threads réseau Netty (s CPU par fenêtre) | 1.14 [0.95 – 1.48] | 0.61 [0.45 – 1.53] | 1.73 [1.62 – 1.83] | 1.66 [1.00 – 1.81] | 0.83 [0.77 – 1.16] | 0.75 [0.62 – 1.23] |
| compilateur C2 (s CPU par fenêtre) | 0.38 [0.31 – 0.38] | 2.02 [1.77 – 2.55] | 0.91 [0.80 – 1.03] | 2.72 [2.02 – 3.02] | 0.70 [0.61 – 1.31] | 1.80 [0.89 – 2.52] |
| cœurs des clients | 0.44 [0.43 – 0.47] | 0.75 [0.67 – 0.83] | 1.35 [1.34 – 1.35] | 1.29 [1.11 – 1.40] | 1.06 [0.80 – 1.24] | 1.14 [0.74 – 1.21] |
| cœurs des autres processus | 1.43 [0.41 – 1.43] | 1.40 [0.45 – 2.36] | 0.46 [0.43 – 0.48] | 0.44 [0.38 – 1.43] | 0.41 [0.41 – 1.47] | 0.41 [0.41 – 1.35] |
| corps actifs (le plus) | 0 [0 – 0] | 1 [1 – 1] | 8 [8 – 8] | 32 [32 – 33] | 64 [64 – 65] | 128 [128 – 128] |
| conducteurs | 0 [0 – 0] | 1 [1 – 1] | 4 [4 – 4] | 4 [4 – 4] | 4 [4 – 4] | 4 [4 – 4] |
| vitesse des conducteurs (m/s) | 0.0 [0.0 – 0.0] | 6.1 [6.1 – 6.1] | 6.1 [6.1 – 6.1] | 5.8 [4.8 – 6.0] | 5.4 [3.6 – 5.8] | 4.3 [2.0 – 5.7] |
| entrées appliquées par tick et par conducteur | 0.00 [0.00 – 0.00] | 1.00 [1.00 – 1.00] | 1.00 [1.00 – 1.00] | 1.00 [1.00 – 1.00] | 1.00 [1.00 – 1.00] | 1.00 [1.00 – 1.00] |
| ticks prédits chez les conducteurs (%) | 0 [0 – 0] | 100 [100 – 100] | 100 [100 – 100] | 99 [99 – 100] | 100 [96 – 100] | 100 [96 – 100] |

Mémoire résidente au pic, toutes courses : client:Mesure1 1538 Mo ; client:Mesure2 1441 Mo ; client:Mesure3 1593 Mo ; client:Mesure4 1438 Mo ; daemon 741 Mo ; serveur 2091 Mo ; wrapper 118 Mo.
Lignes étrangères au verrou pendant une fenêtre : aucune.
Fenêtres écartées (autres processus au-delà de 2.5 cœurs) : joueurs-2 à 8 véh. (2.9 cœurs).

### Série couplage

Courses : couplage-1, couplage-2, couplage-3 (3). Médiane [minimum – maximum].

| grandeur | 0 véh. | 1 véh. | 8 véh. | 32 véh. | 64 véh. | 128 véh. |
|---|---|---|---|---|---|---|
| TPS | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] |
| tick moyen (ms) | 1.97 [1.81 – 2.04] | 3.54 [2.50 – 4.14] | 5.31 [3.67 – 7.26] | 7.94 [6.91 – 8.45] | 6.39 [6.38 – 8.24] | 7.33 [6.70 – 13.15] |
| tick p95 (ms) | 2.53 [2.19 – 2.61] | 4.80 [3.40 – 5.94] | 7.25 [4.91 – 14.59] | 10.04 [8.64 – 11.57] | 10.51 [8.15 – 13.50] | 9.25 [7.81 – 20.50] |
| tick max (ms) | 4.6 [3.5 – 6.5] | 13.9 [13.3 – 19.0] | 14.6 [9.9 – 24.0] | 16.6 [11.9 – 16.7] | 15.3 [14.1 – 19.1] | 11.6 [11.2 – 26.9] |
| fin de tick d'AXION (ms) | 0.14 [0.13 – 0.15] | 0.91 [0.83 – 0.94] | 2.18 [1.99 – 3.08] | 5.20 [4.95 – 5.47] | 4.44 [3.58 – 5.28] | 5.38 [4.85 – 10.97] |
| pas natif moyen (ms) | 0.00 [0.00 – 0.00] | 0.29 [0.28 – 0.30] | 1.28 [1.16 – 1.70] | 3.38 [3.25 – 3.60] | 2.39 [1.38 – 2.94] | 1.52 [1.41 – 7.14] |
| pas natif p95 (ms) | 0.00 [0.00 – 0.00] | 0.41 [0.37 – 0.42] | 1.69 [1.47 – 2.81] | 4.02 [3.80 – 4.79] | 6.01 [1.84 – 7.40] | 1.93 [1.66 – 13.59] |
| dont intégration (ms) | 0.00 [0.00 – 0.00] | 0.26 [0.24 – 0.26] | 1.09 [0.98 – 1.44] | 2.72 [2.63 – 2.92] | 2.03 [1.20 – 2.36] | 1.26 [1.17 – 5.67] |
| dont joints (ms) | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.01 [0.01 – 0.02] | 0.04 [0.04 – 0.04] | 0.07 [0.06 – 0.07] | 0.12 [0.11 – 0.16] |
| dont contacts (ms) | 0.000 [0.000 – 0.000] | 0.009 [0.009 – 0.010] | 0.034 [0.031 – 0.049] | 0.096 [0.085 – 0.099] | 0.051 [0.023 – 0.083] | 0.033 [0.030 – 0.214] |
| envoi des instantanés (ms) | 0.000 [0.000 – 0.000] | 0.099 [0.081 – 0.102] | 0.108 [0.089 – 0.177] | 0.179 [0.178 – 0.226] | 0.264 [0.240 – 0.264] | 0.450 [0.385 – 0.502] |
| CPU du thread serveur (ms/tick) | 1.98 [1.35 – 2.37] | 3.80 [2.76 – 3.80] | 5.29 [4.66 – 7.06] | 7.92 [7.76 – 8.93] | 6.95 [6.80 – 8.65] | 7.74 [7.40 – 13.62] |
| cœurs du processus serveur | 0.07 [0.05 – 0.09] | 0.17 [0.16 – 0.24] | 0.23 [0.14 – 0.25] | 0.30 [0.29 – 0.32] | 0.24 [0.24 – 0.24] | 0.25 [0.18 – 0.42] |
| palier du gouverneur (le plus haut) | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 4 [4 – 4] | 4 [4 – 4] | 4 [4 – 4] |
| ticks de la fenêtre en palier dégradé (%) | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 100 [100 – 100] | 100 [100 – 100] | 100 [100 – 100] |
| ticks de la fenêtre au palier SAFE (%) | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 1 [1 – 1] | 84 [66 – 100] | 100 [50 – 100] |
| ticks au-delà de 50 ms | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] |
| tas max (Mo) | 1246 [903 – 1281] | 1112 [927 – 1248] | 1090 [961 – 1246] | 1014 [978 – 1256] | 996 [967 – 1268] | 955 [940 – 1293] |
| tas après GC (Mo) | 328 [323 – 526] | 346 [336 – 557] | 336 [329 – 558] | 331 [318 – 554] | 324 [313 – 521] | 310 [310 – 516] |
| GC (ms par fenêtre) | 4 [0 – 4] | 10 [8 – 12] | 5 [2 – 17] | 10 [8 – 15] | 12 [8 – 15] | 14 [11 – 22] |
| vitesse moyenne (m/s) | 0.0 [0.0 – 0.0] | 6.1 [6.1 – 6.2] | 5.6 [5.5 – 5.9] | 5.3 [4.8 – 5.5] | 0.6 [0.2 – 1.0] | 0.0 [0.0 – 1.2] |
| octets d'instantanés par seconde | 0 [0 – 0] | 21480 [21479 – 21480] | 107726 [106325 – 108786] | 131012 [130238 – 131041] | 78258 [70772 – 101701] | 81390 [81270 – 110990] |
| assemblies suivies (somme des joueurs) | 0 [0 – 0] | 4 [4 – 4] | 29 [28 – 29] | 103 [95 – 105] | 184 [173 – 188] | 555 [308 – 577] |
| machine (%) | 8.0 [4.9 – 12.1] | 12.2 [8.2 – 13.9] | 17.0 [11.4 – 25.4] | 12.4 [10.6 – 14.6] | 10.0 [8.4 – 11.2] | 9.5 [8.1 – 12.1] |
| pool natif axion-job (s CPU par fenêtre) | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] |
| threads réseau Netty (s CPU par fenêtre) | 0.17 [0.09 – 0.44] | 0.67 [0.27 – 0.77] | 1.45 [0.84 – 1.70] | 0.97 [0.86 – 1.28] | 1.03 [0.66 – 1.05] | 0.62 [0.41 – 1.11] |
| compilateur C2 (s CPU par fenêtre) | 0.50 [0.27 – 0.66] | 1.97 [1.38 – 3.28] | 0.84 [0.52 – 1.23] | 2.02 [2.00 – 2.22] | 0.80 [0.62 – 1.09] | 0.27 [0.08 – 1.59] |
| cœurs des clients | 0.41 [0.36 – 0.44] | 0.70 [0.66 – 0.80] | 1.60 [1.33 – 1.90] | 1.17 [0.99 – 1.33] | 0.79 [0.65 – 0.87] | 0.72 [0.65 – 1.13] |
| cœurs des autres processus | 0.74 [0.35 – 1.47] | 0.91 [0.43 – 1.38] | 0.88 [0.35 – 1.90] | 0.51 [0.37 – 0.69] | 0.49 [0.46 – 0.75] | 0.40 [0.38 – 0.61] |
| corps actifs (le plus) | 0 [0 – 0] | 4 [4 – 4] | 32 [32 – 32] | 128 [128 – 128] | 256 [12 – 256] | 12 [12 – 509] |
| conducteurs | 0 [0 – 0] | 1 [1 – 1] | 4 [4 – 4] | 4 [4 – 4] | 4 [4 – 4] | 4 [4 – 4] |
| vitesse des conducteurs (m/s) | 0.0 [0.0 – 0.0] | 6.1 [6.1 – 6.2] | 6.1 [6.1 – 6.1] | 4.4 [4.4 – 6.1] | 1.2 [1.1 – 3.7] | 0.2 [0.1 – 3.1] |
| entrées appliquées par tick et par conducteur | 0.00 [0.00 – 0.00] | 1.00 [1.00 – 1.00] | 1.00 [1.00 – 1.00] | 1.00 [1.00 – 1.00] | 1.00 [1.00 – 1.00] | 1.00 [1.00 – 1.00] |
| ticks prédits chez les conducteurs (%) | 0 [0 – 0] | 100 [100 – 100] | 100 [100 – 100] | 100 [98 – 100] | 100 [96 – 100] | 79 [56 – 92] |

Mémoire résidente au pic, toutes courses : client:Mesure1 1318 Mo ; client:Mesure2 1241 Mo ; client:Mesure3 1613 Mo ; client:Mesure4 1451 Mo ; daemon 737 Mo ; serveur 2172 Mo ; wrapper 119 Mo.
Lignes étrangères au verrou pendant une fenêtre : aucune.
Fenêtres écartées (autres processus au-delà de 2.5 cœurs) : aucune.

### Série libre

Courses : libre-2, libre-3 (2). Médiane [minimum – maximum].

| grandeur | 8 véh. | 32 véh. | 64 véh. | 128 véh. |
|---|---|---|---|---|
| TPS | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] | 20.00 [20.00 – 20.00] |
| tick moyen (ms) | 4.45 [4.36 – 4.54] | 8.11 [7.82 – 8.41] | 12.94 [12.50 – 13.37] | 23.02 [21.89 – 24.15] |
| tick p95 (ms) | 6.02 [5.78 – 6.26] | 10.43 [9.65 – 11.21] | 15.96 [15.04 – 16.87] | 27.33 [25.00 – 29.66] |
| tick max (ms) | 14.5 [14.1 – 15.0] | 23.9 [22.4 – 25.4] | 30.0 [24.9 – 35.1] | 36.4 [34.9 – 37.8] |
| fin de tick d'AXION (ms) | 2.11 [2.04 – 2.18] | 5.64 [5.40 – 5.87] | 10.30 [9.88 – 10.71] | 20.15 [18.91 – 21.39] |
| pas natif moyen (ms) | 1.27 [1.22 – 1.32] | 4.12 [3.93 – 4.31] | 7.88 [7.53 – 8.23] | 15.89 [14.94 – 16.85] |
| pas natif p95 (ms) | 1.72 [1.68 – 1.75] | 5.23 [4.64 – 5.81] | 9.79 [8.71 – 10.87] | 18.42 [16.39 – 20.45] |
| dont intégration (ms) | 1.08 [1.04 – 1.13] | 3.44 [3.27 – 3.61] | 6.52 [6.22 – 6.82] | 13.00 [12.24 – 13.76] |
| dont joints (ms) | 0.01 [0.01 – 0.01] | 0.04 [0.04 – 0.04] | 0.09 [0.09 – 0.10] | 0.23 [0.20 – 0.26] |
| dont contacts (ms) | 0.035 [0.034 – 0.036] | 0.105 [0.103 – 0.108] | 0.201 [0.191 – 0.211] | 0.454 [0.405 – 0.503] |
| envoi des instantanés (ms) | 0.130 [0.110 – 0.150] | 0.204 [0.168 – 0.239] | 0.333 [0.328 – 0.337] | 0.421 [0.365 – 0.478] |
| CPU du thread serveur (ms/tick) | 5.30 [4.69 – 5.91] | 8.63 [8.46 – 8.80] | 13.69 [13.67 – 13.70] | 23.40 [22.84 – 23.96] |
| cœurs du processus serveur | 0.31 [0.28 – 0.34] | 0.29 [0.27 – 0.31] | 0.41 [0.40 – 0.43] | 0.61 [0.60 – 0.61] |
| palier du gouverneur (le plus haut) | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] |
| ticks de la fenêtre en palier dégradé (%) | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] |
| ticks de la fenêtre au palier SAFE (%) | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] |
| ticks au-delà de 50 ms | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] | 0 [0 – 0] |
| tas max (Mo) | 1336 [910 – 1762] | 1343 [921 – 1766] | 1347 [929 – 1766] | 1362 [930 – 1794] |
| tas après GC (Mo) | 443 [338 – 549] | 449 [344 – 554] | 453 [339 – 567] | 418 [320 – 517] |
| GC (ms par fenêtre) | 14 [13 – 16] | 22 [15 – 28] | 23 [13 – 33] | 24 [19 – 28] |
| vitesse moyenne (m/s) | 5.3 [5.2 – 5.3] | 5.1 [5.1 – 5.2] | 5.0 [4.7 – 5.2] | 5.0 [4.9 – 5.1] |
| octets d'instantanés par seconde | 110274 [108680 – 111869] | 131076 [131072 – 131080] | 131062 [131059 – 131065] | 131054 [131052 – 131055] |
| assemblies suivies (somme des joueurs) | 28 [28 – 29] | 95 [92 – 99] | 198 [190 – 207] | 323 [306 – 340] |
| machine (%) | 18.4 [16.0 – 20.9] | 15.4 [12.6 – 18.3] | 16.5 [12.8 – 20.1] | 15.1 [13.9 – 16.4] |
| pool natif axion-job (s CPU par fenêtre) | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] | 0.00 [0.00 – 0.00] |
| threads réseau Netty (s CPU par fenêtre) | 1.61 [0.72 – 2.50] | 1.51 [0.81 – 2.20] | 1.62 [1.11 – 2.14] | 1.75 [1.19 – 2.31] |
| compilateur C2 (s CPU par fenêtre) | 3.12 [2.53 – 3.72] | 1.32 [1.09 – 1.55] | 1.21 [0.97 – 1.45] | 1.11 [0.91 – 1.31] |
| cœurs des clients | 1.72 [1.69 – 1.75] | 1.21 [1.13 – 1.28] | 1.34 [1.25 – 1.44] | 1.16 [1.09 – 1.22] |
| cœurs des autres processus | 0.92 [0.47 – 1.38] | 0.97 [0.42 – 1.52] | 0.87 [0.36 – 1.38] | 0.66 [0.40 – 0.91] |
| corps actifs (le plus) | 33 [33 – 33] | 130 [129 – 131] | 257 [256 – 258] | 514 [513 – 514] |
| conducteurs | 4 [4 – 4] | 4 [4 – 4] | 4 [4 – 4] | 4 [4 – 4] |
| vitesse des conducteurs (m/s) | 6.1 [6.0 – 6.1] | 5.1 [4.3 – 5.8] | 6.0 [5.9 – 6.0] | 4.0 [2.8 – 5.2] |
| entrées appliquées par tick et par conducteur | 1.00 [1.00 – 1.00] | 1.00 [1.00 – 1.00] | 1.00 [1.00 – 1.00] | 1.00 [1.00 – 1.00] |
| ticks prédits chez les conducteurs (%) | 100 [100 – 100] | 92 [92 – 92] | 100 [100 – 100] | 87 [82 – 92] |

Mémoire résidente au pic, toutes courses : client:Mesure1 1393 Mo ; client:Mesure2 1483 Mo ; client:Mesure3 1484 Mo ; client:Mesure4 1390 Mo ; daemon 738 Mo ; serveur 2466 Mo ; wrapper 120 Mo.
Lignes étrangères au verrou pendant une fenêtre : aucune.
Fenêtres écartées (autres processus au-delà de 2.5 cœurs) : aucune.
<!-- /SERIES -->

## Ce que la mesure ne dit pas

- **Les clients partagent la machine du serveur** : leur charge (colonne « cœurs des clients ») dispute les cœurs et le
  cache au serveur. Un serveur seul sur sa machine fera autrement ; la mesure ne dit pas de combien.
- La « fin de tick d'AXION » ne compte que les écouteurs de fin de tick (pas, états, instantanés) : ni le tick des
  entités porté par Minecraft, ni le traitement des paquets d'entrée. Ce n'est pas la part totale d'AXION dans le tick.
- La série couplage ajoute à la fois des corps, des joints, un couplage et des caisses : **elle ne sépare pas le coût du
  couplage** de celui des corps qu'il relie. Le séparer demande la même definition avec et sans sa section `couplings`.
- Le coût du jugement des contacts à la jointure (ADR-202) n'est pas isolé non plus : il est mesuré au banc natif.
- Quatre joueurs, tous près du milieu de la grille : ni joueurs dispersés, ni latence réseau, ni perte de paquets.
- Un seul sol plat, sans collisions entre véhicules recherchées, sans attaches, sans corde ni treuil.
- Une seule machine, un seul jour.
- Série couplage à 64 et 128 véhicules : l'étendue est large parce que le gouverneur remonte et redescend d'une course
  à l'autre à des instants différents.

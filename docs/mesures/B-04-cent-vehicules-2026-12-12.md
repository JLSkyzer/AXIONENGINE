# B-04 — cent véhicules : le pas natif sur un fil (2026-12-12)

Le banc B-04 de la PARTIE 30 pour M5 : le temps d'un tick de simulation de N véhicules conduits, côté natif, sans
Java, sans réseau, sans joueur. Les résultats sont archivés sous
[`benchmarks/results/B-04/`](../../benchmarks/results/B-04/) ; ce fichier dit comment ils ont été pris et ce qu'ils
permettent de dire.

## En bref

- **Poste de développement, pas le matériel de référence** (R-2252) : ces chiffres ne se publient pas (R-2230). Ils
  jugent T-329 (« 100 véhicules simultanés : budget respecté ou dégradation propre ») sur ce poste.
- Le pas natif de **100 véhicules coûte 1,30 ms** (p50 ; p95 1,35, p99 1,39), 128 véhicules **1,65 ms** : environ 13 µs
  par véhicule au-delà de 32. Le budget de simulation de SM-02 est de 3 ms.
- Un seul fil : le pool natif ne sert pas ici (CAP-53). Le coût par véhicule ne baisse plus après 32 véhicules, il
  est stable à 13 µs.

| Véhicules | tick p50 | p95 | p99 | par véhicule (p50) | échantillons |
|---:|---:|---:|---:|---:|---:|
| 1 | 0,048 ms | 0,062 | 0,075 | 48,2 µs | 59 891 |
| 8 | 0,143 | 0,167 | 0,273 | 17,8 µs | 20 344 |
| 32 | 0,445 | 0,461 | 0,484 | 13,9 µs | 6 720 |
| 100 | 1,304 | 1,347 | 1,385 | 13,0 µs | 2 300 |
| 128 | 1,654 | 1,703 | 1,768 | 12,9 µs | 1 812 |

Un échantillon est la durée de 100 ticks, divisée par 100 ; les chiffres bruts de chaque course sont dans les
fichiers JSON (schéma 2, cinq courses de 60 s après 30 s d'échauffement, PARTIE 30.3).

## Ce que le banc mesure, et ce qu'il ne mesure pas

- Mesuré : `step_vehicles`, la gestion d'activité, `advance_all` (rapier), la collecte des états et des événements,
  sur un sol de 14 × 14 tuiles, des berlines de la définition de test conduites en cercle à 3 m/s, un observateur au
  centre. Aucun véhicule ne dort ni ne se fige : le banc échoue (test `b04_les_vehicules_mesures_roulent_et_restent_simules`)
  si un véhicule ne roule pas.
- **Non mesuré** : la couche Java (entités, snapshots, réseau), les joueurs, le gouverneur. Le coût du serveur complet
  est dans [`CAP-53-serveur-joueurs-2026-12-11.md`](CAP-53-serveur-joueurs-2026-12-11.md) ; B-04 en est le plancher
  natif, pas le tick du serveur.
- Le coût fixe par tick (sol, observateur) pèse sur 1 et 8 véhicules, d'où les 48 et 18 µs par véhicule.

## Conditions

- AMD Ryzen 7 5800X (8 cœurs, 16 threads), 32 Go, Windows 11. Binaire `bench-vehicles` en `release`, compilé depuis
  `3c51b941` ; commande : `bench-vehicles --normative --out benchmarks/results` (voir
  [`tools/bench/README.md`](../../tools/bench/README.md)).
- Pris seul sous le verrou partagé des lancements (essai « sensible à la charge »), 05:49 à 06:18 heure locale. Les
  autres sessions n'avaient aucun lancement en cours ; le poste n'était pas vide pour autant (le navigateur et la
  session de l'assistant tournaient ; aucune mesure de la charge pendant ce banc, contrairement aux courses de
  `mesure.py`). Le pic de mémoire du processus, relevé toutes les 20 s, est de 8 Mo : relevé trop rare pour être
  tenu pour le vrai pic.
- Les fichiers portent `reference_hardware: false`.

## Limites

- Une seule configuration de scène (berlines, cercle, sol plat) : ni couplage, ni passagers, ni terrain varié.
- Les cinq courses sont enchaînées dans un même processus : la dérive thermique ou de fréquence n'est pas isolée.
- B-04 ne dit rien de la dégradation propre : c'est T-329, un test déterministe à durées injectées (ADR-192, A83).

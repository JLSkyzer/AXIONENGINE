# Benchmarks — AXION ENGINE (C-72)

Ce dossier recueille les **résultats** de benchmarks générés par le harnais
C-72. La spécification est la PARTIE 30 du cahier des charges ; ce fichier ne la
recopie pas, il dit où vivent les mesures et comment on les lit.

## Position de principe (R-2230)

Aucun chiffre de performance ne se publie — README, notes de version, sorties de
`/axion`, documentation — sans un fichier de résultats **généré par le harnais**
et rangé sous [`results/`](results/). Un nombre sans fichier n'a pas sa place
dans le dépôt.

Les fichiers de ce dossier sont donc des **résultats archivés**, pas des chiffres publiables : chacun dit sur quel
matériel il a été pris, et `config.reference_hardware` vaut `false` tant que ce n'est pas le matériel de référence
documenté (R-2252). Les chiffres publiés (README, notes de version) viendront de mesures sur ce matériel, pas d'une
exécution sur un poste de développement.

Archivés aujourd'hui, sur le mini PC de développement (AMD Ryzen 7 PRO 6850U, GPU intégré) : B-24
(M6, [`docs/mesures/B-24-sauvegarde-du-champ-2026-12-31.md`](../docs/mesures/B-24-sauvegarde-du-champ-2026-12-31.md)), B-25
(M6, [`docs/mesures/B-25-cout-gpu-tole-deformee-2026-12-31.md`](../docs/mesures/B-25-cout-gpu-tole-deformee-2026-12-31.md)).
Et sur un poste de développement (AMD Ryzen 7 5800X) : B-08 (M2/M3, ADR-133 D2), B-04
(M5, [`docs/mesures/B-04-cent-vehicules-2026-12-12.md`](../docs/mesures/B-04-cent-vehicules-2026-12-12.md)), B-13 et
B-16 (M5, [`docs/mesures/B-13-B-16-serveur-dedie-2026-12-12.md`](../docs/mesures/B-13-B-16-serveur-dedie-2026-12-12.md)).

## Le harnais

- **Micro-benchmarks Rust** : `criterion` (R-2240), dans les `benches/` des
  crates mesurés.
- **Micro-benchmarks Java** : `JMH` (R-2240).
- **Harnais en jeu** : monde déterministe, entrées scriptées, sortie JSON.

Les bancs Rust demandent à Windows de ne pas brider leur processus (R-2285) : sans fenêtre, un banc y tombait sous la moitié de
la vitesse du processeur au bout de quelques secondes. `config.cpu_throttling` dit la réponse du système.

Tous produisent le même **format de résultat**, le schéma 2, dont la fondation
commune — modèle, capture de plateforme, statistiques, archivage — est le crate
[`ax-bench`](../crates/ax-bench). Ce crate refuse d'archiver un résultat dont la
provenance est incomplète (R-2231).

## Format de résultat (schéma 2, PARTIE 30.4)

Chaque résultat porte : numéro de schéma, identifiant du benchmark (`B-01`…,
PARTIE 30.2), commit, date, plateforme (OS, CPU, cœurs, GPU, pilote, JVM),
configuration (dont la version du harnais, voir `docs/decisions/ADR-111.md`, et
les niveaux de qualité le cas échéant), paramètres du cas, **données brutes par
itération**, et les statistiques agrégées : p50, p95, p99, min, max, écart-type
(jamais la moyenne seule, PARTIE 30.3).

## Rangement

Le harnais écrit sous :

```text
results/<benchmark>/<plateforme>/<date>_<commit>.json
```

Le regroupement par benchmark puis par plateforme permet à la non-régression
(R-2250) de retrouver le dernier résultat d'une même plateforme ; le préfixe de
date rend l'ordre lexicographique chronologique.

## Ce qui est mesurable aujourd'hui

Les benchmarks des sous-systèmes déjà écrits sont branchés au fil des jalons ; le harnais ne mesure pas ce qui n'existe
pas encore, et n'inscrit aucun benchmark vide.

| Banc | Harnais | Comment le rejouer |
|---|---|---|
| B-04 (véhicules simultanés, pas natif) | `ax-bench`, binaire `bench-vehicles` | `cargo run --release -p ax-bench --bin bench-vehicles -- --normative --out benchmarks/results --commit <sha> --date <UTC> --cpu "<modèle>"` |
| B-13 (octets réseau par tick) et B-16 (fin de tick du serveur) | banc en jeu `MesurePerformance`, par `tools/campagne/mesure.py --banc` | `bench.py import-mesure` range les courses (voir [`tools/bench/README.md`](../tools/bench/README.md)) |
| B-25 (coût GPU d'une tôle déformée) | banc de rendu en jeu, `./gradlew runRenderMesureDeformation` | `bench.py import-b25` (voir [`tools/bench/README.md`](../tools/bench/README.md)) |
| B-18 (impacts), B-19 (déformation), B-21 (refit de collider), B-24 (sauvegarde du champ) | `ax-bench`, binaires `bench-impacts`, `bench-deform`, `bench-refit`, `bench-persist` | les mêmes options que `bench-vehicles` |
| B-02, B-08, B-09 | `criterion`, `bench-ci` | `tools/bench/README.md` |

Ceux qui visent les particules, les décalques ou le détachement attendent l'existence de ces composants.

# ADR-192 D9 — le tick à vide, avant et après (2026-12-04)

Ce que coûte à AXION un tick de serveur quand il n'a rien à simuler, face à `budgets.idle_hook_ns` = 50 µs.

## Conditions

- Machine : AMD Ryzen 7 5800X, Windows 11 ; serveur dédié de développement (`runServer`), monde plat neuf, aucun
  joueur, aucune assembly ; verrou des lancements tenu.
- Sonde temporaire, retirée après la mesure : la durée du hook de tick d'AXION (celle de la métrique
  `axion.budget.idle_hook_ns.consumed`), écrite au journal pour les 100 premiers ticks, puis un tick sur vingt.
- Une exécution avant (environ 1 800 ticks), une après (environ 3 000 ticks).
- Le « avant » est mesuré par la même sonde, détaillée par étape, sur le code sans le raccourci.

## Résultats

| | médiane (µs) | p95 (µs) |
|---|---|---|
| avant, 100 premiers ticks | 230 | 465 |
| avant, ensuite | 204 | 566 |
| après, 100 premiers ticks | 35 | 55 |
| après, ensuite | 13 | 32 |

Après, la métrique exportée en fin de course compte 38 ticks au-delà du budget sur environ 3 000, et aucune ligne
de dépassement au journal (il faut un p95 au-dessus du budget trois fenêtres de 100 ticks de suite).

## Où passait le temps avant

Médianes après les 100 premiers ticks, en µs ; chaque étape a sa propre médiane, leur somme n'est pas celle du tick.

| étape | médiane (µs) |
|---|---|
| cycle natif (soumission, pas, récolte) | 54 |
| pont des tuiles du monde | 48 |
| pont des assemblies | 37 |
| pompe des assets et des definitions | 20 |
| présences d'entités | 11 |
| soumission des commandes | 5 |
| puits des événements | 5 |

Aucune étape n'avait quoi que ce soit à porter : le coût était celui de la traversée elle-même. Hypothèse, non
mesurée : appelées 20 fois par seconde, ces méthodes restent longtemps interprétées par la JVM.

## Ce que la mesure ne dit pas

- Une seule exécution par côté, sur une seule machine.
- Le premier tick, jamais raccourci, a coûté 19 ms avant et de 21 à 100 ms sur les deux exécutions faites avec le
  raccourci ; un échantillon par exécution ne dit rien de plus.
- Rien sur le client, ni sur un monde qui porte des assemblies endormies : leurs ticks se font en entier.

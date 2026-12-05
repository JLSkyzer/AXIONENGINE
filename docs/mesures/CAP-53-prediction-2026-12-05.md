# CAP-53 — la prédiction du client sur son fil principal (2026-12-05)

Rejouer (`JAVA_HOME` sur un JDK 17, rien d'autre qui tourne), une fois par véhicule :

```powershell
python tools/campagne/prediction.py --reglage 100:20
```

```powershell
$env:AXION_ESSAI_VEHICULE = "axion:test/remorqueuse"; python tools/campagne/prediction.py --reglage 100:20
```

## Conditions

- Machine : AMD Ryzen 7 5800X (8 cœurs, 16 threads), 32 Go, NVIDIA GeForce RTX 4060, Windows 11. Serveur dédié de
  développement et un client de développement sur la même machine ; aucun `java.exe` d'un autre projet pendant la passe.
  La charge totale du processeur, relevée toutes les 15 s, va de 30 à 96 % ; le poste a pu servir à autre chose.
- L'essai à deux processus (ADR-168, T-415 et T-416) : relais de 100 ms par sens, gigue de 0 à 20 ms ; le client au
  volant accélère puis tourne pendant environ neuf secondes, et heurte un véhicule garé 23 blocs devant lui.
- **Monde d'essai neuf**, passe de 00:43. Véhicules `axion:test/vehicule` et `axion:test/remorqueuse` (sans remorque).
- Les durées sont mesurées par le client lui-même autour de la prédiction (`axion.prediction.*`, R-500), relevées tick
  après tick par l'essai ; un tick à plusieurs pas compte leur moyenne. **Une passe retenue.**

## Le fil principal

| | véhicule | remorqueuse |
|---|---|---|
| pas neufs | 185 | 188 |
| premier pas neuf, qui ouvre le monde prédit (ms) | 85,1 | 84,9 |
| pas neufs suivants, p50 / p90 / p99 / max (ms) | 0,72 / 2,97 / 8,97 / 17,97 | 0,78 / 4,09 / 8,19 / 15,89 |
| corrections | 148 | 147 |
| corrections après la première, p50 / p90 / p99 / max (ms) | 0,17 / 1,24 / 3,47 / 3,53 | 0,31 / 1,43 / 2,39 / 6,38 |
| corrections rejouées / pas rejoués | 17 / 81 | 50 / 234 |
| coût lissé d'un pas rejoué (ms) | 0,20 | 0,17 |
| total sur la conduite, premiers compris (ms) | 401 | 482 |

**Calculé** depuis ces lignes, premier pas déduit : environ 1,7 ms (véhicule) et 2,1 ms (remorqueuse) de fil principal
par tick de conduite de 50 ms.

## Le banc du rejeu de 64 ticks, restauration comprise (ms, 100 mesures)

| proxies | véhicule p50 / p99 | remorqueuse p50 / p99 |
|---|---|---|
| 0 | 2,74 / 4,47 | 3,76 / 6,22 |
| 8 | 2,76 / 4,02 | 4,05 / 7,91 |
| 16 | 3,22 / 4,92 | 4,52 / 5,67 |
| 32 | 3,53 / 5,24 | 5,23 / 7,22 |

Le budget d'un rejeu (`net.prediction_replay_budget_ns`) vaut 8,2 ms. Les p99 tiennent dessous dans cette passe ; à la
passe de 00:31, le véhicule à 32 proxies donnait un p99 de 8,32 ms.

## Ce que la mesure montre

- **Prendre le volant coûte une image longue au client** : le premier pas neuf prend 85 ms (65 et 94 ms à la passe de
  00:36). L'ouverture du monde prédit le précède et n'est pas dans ce chiffre : voir la décomposition plus bas.
- Ensuite, un pas neuf coûte moins d'1 ms une fois sur deux, mais 8 à 9 ms une fois sur cent et jusqu'à 18 ms : à
  haute fréquence d'images, ces ticks allongent des images.
- Un pas neuf coûte plusieurs fois un pas rejoué (0,17 à 0,20 ms). **Hypothèse non profilée** : la différence est la
  préparation propre au pas neuf, que le rejeu ne refait pas (tuiles du sol, choix des proxies).
- Les rejeux viennent du contact : avant de heurter le véhicule garé (ticks 0 à 120), 1 correction rejouée sur 78
  (véhicule) et 2 sur 77 (remorqueuse). La remorqueuse reste ensuite appuyée contre lui, et son pire taux sur cent
  corrections atteint **48 %**, sous le plafond de 50 % qui coupe la prédiction (`net.prediction_max_corrections`) ; il
  valait 14 % à la passe de 00:31 et 51 % à celle de 00:36, où la prédiction s'est coupée. Le contact avec un autre
  véhicule, avancé au temps prédit par un proxy, est ce que la prédiction suit le moins bien (CAP-37).
- T-415 et T-416 réussis sur les deux véhicules : réponse prédite un tick après l'appui, contre 251 à 283 ms
  d'aller-retour ; pire écart au trajet dessiné de 2,1 et 2,9 cm.

## Les passes écartées

- 00:12 : aucun essai. Le serveur et le client héritaient du même tube en entrée, le client attendait la mort du serveur.
  Corrigé dans les scripts de campagne (`stdin=subprocess.DEVNULL`).
- 00:31 : verdicts réussis (taux démenti 15 et 14 %), mais sans la répartition des durées, ajoutée ensuite ; ses
  moyennes mêlaient le premier pas aux autres.
- 00:36 : le monde d'essai gardait les véhicules des essais précédents ; le véhicule neuf apparaissait poussé de 5 cm,
  73 % de corrections démenties. La campagne repart désormais d'un monde neuf.

## Ce que la mesure ne dit pas

- Une passe retenue, deux véhicules simples, un seul conducteur, un seul rival ; ni ensemble attaché, ni terrain mixte.
- Le coût d'un pas neuf en régime n'est pas décomposé ; celui de la prise du volant l'est plus bas.
- Ni temps d'image du client pendant la conduite, ni effet des pics sur la fluidité.

## Ce que coûte la prise du volant (décomposition, 02:20 à 02:33)

Instrumentation temporaire, jamais commitée : des relevés `System.nanoTime` autour de l'ouverture du monde prédit, des
étapes du pas et de l'appel natif ; le monde prédit fermé de force au 60e pas, pour le rouvrir dans la même JVM. Même
essai à 100 ms par sens, gigue de 0 à 20 ms, véhicule `axion:test/vehicule` ; T-415 et T-416 réussis à chaque passe.
**Une passe par ligne.**

| passe (ms) | ouverture | premier pas | prise du volant |
|---|---|---|---|
| à froid, 02:20 | 78,8 | 117,5 | 196 |
| à froid, 02:29, chargement des classes journalisé (`-Xlog:class+load`) | 30,2 | 86,0 | 116 |
| à froid, 02:33, classes préchargées à la connexion | 3,6 | 60,3 | 64 |
| à chaud, réouverture (les trois passes) | 0,2 à 0,3 | 3,4 à 4,3 | 3,6 à 4,5 |

- L'ouverture se fait dans le traitement d'une correction : `axion.prediction.step_ns` ne la compte pas.
- Premier pas à froid, 02:20 : tuiles du niveau 68,8 ms ; proxies, contrôle et paramètres 34,9 ms ; monde prédit
  10,7 ms, dont 10,2 ms d'appel natif. À chaud : 2,0 ; 0,4 ; 1,2 ms (02:29).
- Dans les 150 ms qui suivent la première classe de l'ouverture : environ 116 classes chargées, surtout celles d'AXION
  et des lambdas.
- Le prototype de préchargement charge les 66 classes nommées de cette fenêtre sur un fil de fond à la connexion
  (124,5 ms, aucune refusée) ; les lambdas ne se chargent pas par leur nom.
- **Lecture** : l'image longue est surtout l'échauffement de la JVM, pas la préparation du monde. Proposition :
  [ADR-195](../decisions/ADR-195.md).

## Après l'échauffement (ADR-195 D2, 03:28 à 03:38)

Le code livré, sous la même instrumentation temporaire. Six lancements alternés, avec puis sans échauffement (sans :
son démarrage neutralisé le temps du lancement) ; même essai à 100 ms par sens, gigue de 0 à 20 ms ; verrou des
lancements Minecraft tenu, aucun autre jeu lancé. T-415 et T-416 réussis aux six. **Trois passes par réglage.**

| prise du volant à froid (ms) | ouverture | premier pas | total |
|---|---|---|---|
| avec échauffement | 4,0 / 4,3 / 4,3 | 30,1 / 35,8 / 27,2 | **34 / 40 / 32** |
| sans échauffement | 36,6 / 54,7 / 36,3 | 131,2 / 65,1 / 82,8 | **168 / 120 / 119** |
| à chaud, réouverture (les six) | 0,1 à 0,2 | 2,1 à 2,2 | 2,2 à 2,4 |

- Médiane à froid : 34 ms avec l'échauffement, 120 ms sans.
- L'échauffement lui-même : 110 classes en 346 à 518 ms, au fil de fond. Dans cet essai le volant est pris environ deux
  secondes après la connexion : il avait fini.
- Ce qui reste au premier pas à froid, avec échauffement : tuiles du niveau 14 à 18 ms ; proxies, contrôle et
  paramètres 10 à 15 ms ; monde prédit 1,9 à 2,6 ms, dont 1,4 à 2,1 ms d'appel natif. Le premier de ces postes touche
  le niveau, que le fil de fond ne lit pas.
- Le deuxième pas ne change pas : 7,0 à 10,5 ms avec, 7,6 à 9,3 ms sans.

## Suite

Avec les mesures du serveur, du client, des sous-pas, des attaches et de l'animation, la partie mesure de CAP-53 est
faite pour les sous-systèmes relevés. La prise du volant est traitée par l'échauffement
([ADR-195](../decisions/ADR-195.md)), sans parallélisme ; toute autre extension se propose à Killian et se décide dans un
ADR avant tout code (C-16).

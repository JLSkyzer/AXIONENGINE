# Voler loin et vite : le terrain devant un véhicule

Un véhicule qui vole — ou qui roule — vite traverse en quelques secondes des chunks que personne n'a encore chargés, ou
même générés. Ce guide dit ce qu'AXION fait du terrain devant lui, ce qu'un administrateur règle, et la vitesse qu'on
peut recommander, **mesurée** et dite avec ses conditions. Le détail des règles est dans [PHYSICS.md](PHYSICS.md)
(R-640, R-646 à R-649) et dans [ADR-212](../decisions/ADR-212.md).

## Ce qui se passe devant le véhicule

- **Le terrain se charge devant lui.** Un véhicule qu'un joueur pilote — ou un engin dont le mod le demande — fait
  charger les chunks de sa course prédite, virage compris, sur `world.trajectory.horizon_s` secondes (10 par défaut),
  les plus proches d'abord, dans un couloir étroit autour de lui (son emprise plus 8 blocs).
- **Très haut, rien n'a besoin d'être là.** Au-dessus du sol que le générateur estime plus
  `world.terrain.ground_margin` blocs (96 par défaut), hors de la hauteur de construction, ou dans une dimension
  déclarée sans terrain, une section non chargée est vide : le véhicule ne bute sur rien. Sans joueur à bord, AXION ne
  fait alors charger que la file de chunks où l'engin passera, car Minecraft ne suit une entité que dans un chunk
  chargé ; avec un joueur à bord, Minecraft génère de toute façon sa distance d'affichage,
  et AXION demande quand même le couloir pour qu'il soit prêt.
- **Plus vite que la génération, il s'arrête.** Si le chunk devant lui n'est pas prêt à son arrivée, le véhicule
  s'arrête juste avant, sans choc ni dégât, et son pilote lit « Le terrain devant n'est pas encore chargé ». Il repart
  dès que le chunk est là — à condition que son pilote garde la pédale : l'arrêt met sa vitesse à zéro et AXION ne la
  lui rend pas ; un engin lancé d'un seul coup, sans conducteur qui accélère, reste à l'arrêt.
- **Il ne disparaît pas.** Là où le terrain est chargé sans que ses entités tournent, AXION emmène lui-même les passagers
  (R-649), un `FakePlayer` de mod compris : il suit son siège, sans que les chunks se mettent à le suivre. Et devant un chunk où Minecraft ne suivrait pas encore le véhicule, même très haut où rien ne l'arrêterait, il
  attend, avec le même message, puis reprend sa vitesse. Pendant l'attente, il ne recule ni ne tourne, même si un mod lui impose
  une vitesse : c'est elle qu'il prendra en repartant. Les métriques
  `axion.entity.carried_without_tick` et `axion.world.trajectory.follow_hold_ticks` comptent les deux cas.
- **Le terrain arrive à temps chez son pilote.** Un joueur à bord, les chunks du couloir sont préparés jusqu'au point où
  Minecraft peut les envoyer, et ceux où l'engin passera lui-même jusqu'au point où il peut y tourner, avant qu'il n'arrive ;
  ils ne font tourner ni entité ni bloc de plus. Si un chunk lui manque quand même, en altitude son écran continue sans à-coup :
  la prédiction tient ce chunk pour vide, au-dessus du sol des chunks voisins plus `world.terrain.ground_margin` ; plus bas, elle se
  coupe jusqu'à ce qu'il arrive. Jusqu'à 100 m/s, cette préparation ne commence qu'une fois le chunk généré, pour ne
  pas retarder les autres engins de la dimension. La vue du joueur suit l'engin même quand son client se tait.

## Régler un serveur

Dans `axion-server.toml` :

| Réglage | Défaut | Effet |
|---|---|---|
| `world.trajectory.horizon_s` | 10 | secondes de course chargées devant ; `0` coupe le chargement |
| `world.trajectory.chunks_per_vehicle` | 192 | chunks tenus au plus devant un véhicule ; c'est lui qui borne l'avance au-delà d'environ 100 m/s |
| `world.trajectory.chunks_per_dimension` | 768 | chunks tenus au plus par dimension, tous véhicules confondus |
| `world.trajectory.requests_per_tick` | 4 | nouveaux chunks demandés au plus par tick jusqu'à 100 m/s ; au-delà, en proportion de la vitesse (14 à 350 m/s) |
| `world.trajectory.pending_per_dimension` | 16 | chunks demandés pas encore là au plus par dimension, les plus proches d'abord : Minecraft génère au même rang tout ce qui est demandé, et une longue file retarde le chunk que le véhicule va atteindre. Au-delà de 100 m/s, en proportion de la vitesse (56 à 350 m/s) : une file trop courte n'avance plus aussi vite que l'engin |
| `world.trajectory.allow_api` | `true` | les mods peuvent demander le chargement d'un engin sans pilote |
| `world.terrain.ground_estimate` | `true` | au-dessus du sol estimé plus la marge, une section non chargée est vide |
| `world.terrain.ground_margin` | 96 | marge au-dessus du sol estimé, en blocs ; à monter sur un serveur aux tours hautes |

Une dimension sans terrain (vide, espace) se déclare dans `axion-server-overrides.toml` :

```toml
[dimensions."monmod:orbite"]
terrain = "none"
```

ou par son mod (`PhysicsService.setDimensionTerrain`, ou `{"schema": 3, "terrain": "none"}` dans
`axion/dimensions/orbite.json`).

## La vitesse maximale recommandée

**Mesure du 2026-12-25**, avec R-649, un vol par case : serveur dédié sur un NucBox M7 Ultra seul, Overworld neuf, distance
d'affichage 10, sans mod d'optimisation ; le véhicule d'essai (388 kg) est tenu à sa vitesse 30 s, à 300 blocs, et c'est lui qui emmène
son joueur, sans client. « Bas » et « haut » ont le sens donné plus bas.

| Vitesse | Bas : part de distance | Bas : ticks d'attente | Haut : part de distance | Haut : ticks d'attente |
|---|---|---|---|---|
| 40 m/s (144 km/h) | 99 % | 4 sur 600 | 96 % | 21 sur 600 |
| 100 m/s (360 km/h) | 66 % | 202 sur 600 | 61 % | 234 sur 600 |
| 160 m/s (576 km/h) | 34 % | 391 sur 600 | 36 % | 384 sur 600 |

Sur cette machine, 40 m/s passe presque sans attente ; à 100 m/s le véhicule attend la génération plus d'un tiers du temps. Les
vitesses entre 40 et 100 m/s n'y ont pas été volées.

**La mesure suivante, plus ancienne, est optimiste** : elle replaçait elle-même le joueur sur le véhicule à chaque tick, ce qui cachait
qu'un véhicule rapide perdait son conducteur, et elle comptait la distance faite dans des chunks où Minecraft ne suivait pas le
véhicule. Elle n'a pas été refaite sur sa machine.

Mesurée le 2026-12-17 par `MesureVol` (contenu de développement, `AXION_MESURE_VOL`) : serveur dédié de
développement, Overworld neuf (`normal`), Ryzen 7 5800X (8 cœurs, 16 fils), sans mod d'optimisation, distance
d'affichage 10 ; le véhicule d'essai (un buggy de 388 kg), simulé par la physique, tenu à vitesse constante pendant 30 s
sur une bande jamais générée, à 300 blocs, un joueur simulé au volant — un vrai joueur du serveur, que Minecraft suit
et autour duquel il génère sa distance d'affichage, mais sans client. Réglages par défaut ci-dessus. « Bas » : le
couloir se charge comme au ras du relief (estimation du sol coupée) ; « haut » : le vol sans terrain s'applique.
La part de distance est celle parcourue sur celle d'un vol sans arrêt.

| Vitesse | Bas : part de distance | Bas : arrêts | Haut : part de distance |
|---|---|---|---|
| 20 m/s (72 km/h) | 100 % | 0 | 100 % |
| 40 m/s (144 km/h) | 99 % | 3 | 100 % |
| 60 m/s (216 km/h) | 99 % | 2 | 99 % |
| 80 m/s (288 km/h) | 99 % | 2 | 96 % |
| 100 m/s (360 km/h) | 98 % | 2 | 87 % |
| 120 m/s (432 km/h) | 94 % | 4 | 95 % |
| 160 m/s (576 km/h) | 89 % | 21 | 69 % |

Les premiers arrêts tombent dans les 80 premiers blocs : le véhicule d'essai part à pleine vitesse, sans accélérer, avant
que son couloir soit chargé. En haut, aucun arrêt de la garde : la perte vient du serveur lui-même, dont les ticks
s'allongent (95ᵉ centile de 47 à 109 ms de 100 à 160 m/s) pendant que Minecraft génère la distance d'affichage du
joueur ; la cause précise n'est pas établie.

**Recommandation tirée de cette mesure ancienne, à confirmer : 80 m/s (288 km/h)** en terrain neuf, sans mod d'optimisation, distance
d'affichage 10 ; jusqu'à 120 m/s (432 km/h), le vol perd quelques pour cent de sa distance en arrêts brefs ; à 160 m/s
(576 km/h), un dixième à un tiers. En terrain déjà généré : non mesuré en vol (la seule mesure est la latence, 1,2 à 1,4 s
pour 192 colonnes déjà générées demandées d'un coup, ADR-212, tranche 1).

**Non mesuré** : avec un vrai client (affichage, envoi des chunks), une autre machine, une distance d'affichage de 12 ou
plus, plusieurs véhicules à la fois, des mods d'optimisation du monde (C2ME et ses portages), le mod de génération de
Killian quand il sortira, un générateur de mod. Ces cas sont dits non mesurés tant qu'ils ne le sont pas ; le repère
calculé de 130 à 195 km/h, distance 12, n'a pas été volé.

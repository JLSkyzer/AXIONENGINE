# Déclarer un véhicule, à roues ou non

Un véhicule AXION, c'est un **modèle 3D** et une **definition** en JSON (`"kind": "vehicle"`) qui dit quels nodes du
modèle sont des roues, ce qui les entraîne et qui les conduit. Aucun Java n'est nécessaire : le moteur est le même
pour tous les véhicules, tout se règle dans le fichier.

Avant cette page : [ton premier addon](premier-addon.md) (le dossier, `registerFolder`, `/axion spawn`). Les formats
de modèle sont détaillés dans [Les modèles 3D](../ASSETS.md).

## Ce que le moteur simule

- La **carrosserie** est un corps rigide : sa forme vient des **colliders** du modèle, sa masse de `physics.mass`.
- Une **roue n'est pas un corps** : c'est un rayon lancé vers le bas depuis son attache, qui porte la caisse par un
  ressort et un amortisseur, puis un **pneu** qui transmet la traction, le freinage et le guidage. Les colliders posés
  sur une roue sont retirés : le rayon en tient lieu.
- Le **moteur**, l'embrayage automatique, la boîte, le différentiel, les freins, la direction et l'air sont calculés
  au serveur.
- Un véhicule **sans conducteur** serre son frein à main (frein de stationnement).

Les chocs, le dommage et la déformation sont ceux du jalon M6, en cours : une definition déclare des pièces (`parts`) et un
bloc `deformation`, et le moteur les exécute ([Les chocs et le dommage](../DAMAGE.md), [Rendre un modèle
déformable](../DEFORMATION_COMPILER.md)) ; la recette qui les joue en jeu reste à faire. La rupture et le détachement des
pièces, eux, viennent avec le jalon suivant.

## 1. Préparer le modèle

Le format est **glTF 2.0 ou GLB**. Un OBJ ou un STL n'a ni hiérarchie ni position par node : toutes ses roues seraient
à l'origine, il ne convient pas à un véhicule.

| Règle | Pourquoi |
|---|---|
| 1 unité = 1 bloc = 1 m | AXION ne convertit rien |
| **`-Z` est l'avant**, `+X` la droite, `+Y` le haut | une roue est « avant » si elle est devant le centre de masse |
| `Y = 0` au contact des roues avec le sol | le modèle montre le véhicule **posé** |
| Un node par roue, **son origine au centre de la roue** | c'est la position que le moteur lit, et le centre de rotation à l'image |
| Un node par siège, par volant, par pièce mobile | pour les nommer dans la definition |
| Noms en ASCII, sans espaces, `snake_case`, uniques | la definition les cite tels quels |

Dans Blender, l'export glTF convertit le repère : construis la voiture **avec l'avant vers `+Y`** (et le haut vers `+Z`),
elle sortira avec l'avant en `-Z`. Applique les transformations (`Ctrl+A`) et les modificateurs avant d'exporter. Une
échelle non uniforme qui sépare une roue de son corps est refusée.

Le buggy d'exemple d'AXION (`axion:models/example/buggy.glb`) suit ces règles :

```text
buggy
├── chassis
│   ├── carrosserie ── capot, phares
│   ├── chassis_collider      collider « convex »
│   ├── siege_conducteur      siège
│   ├── volant
│   └── attelage              socket
├── roue_avant_gauche         (-0,7 ; 0,30 ; -0,90)
├── roue_avant_droite         ( 0,7 ; 0,30 ; -0,90)
├── roue_arriere_gauche       (-0,7 ; 0,30 ;  0,90)
└── roue_arriere_droite       ( 0,7 ; 0,30 ;  0,90)
```

La hauteur des roues (0,30) est leur rayon.

### Les colliders

Un node dont les `extras` portent `{"axion": {"role": "collider", "shape": "..."}}` donne une forme de collision, à
partir de son mesh (qui n'est pas dessiné). Dans Blender, c'est une **propriété personnalisée** nommée `axion` sur
l'objet, exportée avec l'option « Custom Properties » du glTF.

| `shape` | Forme |
|---|---|
| `convex` | l'enveloppe convexe des sommets du mesh |
| `auto_box`, `auto_sphere`, `auto_capsule` | la boîte, la sphère ou la capsule (axe Y) englobante |
| `auto_compound` | les boîtes des nodes enfants, réunies |
| `auto_convex` | une décomposition convexe d'un mesh concave |

Un corps en mouvement n'a jamais de maillage concave. Sans aucun collider, le véhicule ne heurte rien : mets-en au
moins un. À défaut de node collider, un fichier `<modèle>.axion.json` peut en demander un pour tout le modèle
(voir [Les modèles 3D](../ASSETS.md#les-options-de-compilation)).

## 2. La definition complète

Un buggy à boîte automatique, quatre roues, propulsion arrière, contact et phares. Pose-la dans
`src/main/resources/axion/definitions/mon_buggy.json` ; avec `registerFolder("axion/")` (l'addon témoin le fait), son
identifiant est `<ton_modid>:mon_buggy`.

```json
{
  "schema": 12,
  "asset": "axion:models/example/buggy.glb",
  "kind": "vehicle",

  "physics": { "mass": 420.0, "center_of_mass": [0.0, 0.45, 0.0] },

  "wheels": [
    { "node": "roue_avant_gauche", "radius": 0.30, "width": 0.22, "mass": 12.0, "axle": "avant",
      "suspension": { "rest_length": 0.25, "max_travel": 0.18, "stiffness": 25.0, "damping_compression": 2.0,
                      "damping_rebound": 2.5, "max_force": 20000.0, "anti_roll": 3.0 } },
    { "node": "roue_avant_droite", "radius": 0.30, "width": 0.22, "mass": 12.0, "axle": "avant",
      "suspension": { "rest_length": 0.25, "max_travel": 0.18, "stiffness": 25.0, "damping_compression": 2.0,
                      "damping_rebound": 2.5, "max_force": 20000.0, "anti_roll": 3.0 } },
    { "node": "roue_arriere_gauche", "radius": 0.30, "width": 0.22, "mass": 12.0, "axle": "arriere",
      "suspension": { "rest_length": 0.25, "max_travel": 0.18, "stiffness": 25.0, "damping_compression": 2.0,
                      "damping_rebound": 2.5, "max_force": 20000.0 } },
    { "node": "roue_arriere_droite", "radius": 0.30, "width": 0.22, "mass": 12.0, "axle": "arriere",
      "suspension": { "rest_length": 0.25, "max_travel": 0.18, "stiffness": 25.0, "damping_compression": 2.0,
                      "damping_rebound": 2.5, "max_force": 20000.0 } }
  ],

  "powertrain": {
    "engine": { "torque_curve": [[0, 0], [1200, 150], [2500, 170], [4000, 120], [4500, 80]],
                "idle_rpm": 850, "max_rpm": 4500, "inertia": 0.3, "braking_torque": 35.0,
                "starter": { "time": 1.2, "variable": "contact" } },
    "transmission": { "type": "automatic", "gears": [-3.0, 0.0, 3.0, 1.9, 1.3, 0.95], "final_drive": 3.4,
                      "auto_shift_up_rpm": 3800, "auto_shift_down_rpm": 1600 },
    "differential": { "type": "limited_slip", "lock": 0.4 },
    "drive_wheels": ["roue_arriere_gauche", "roue_arriere_droite"],
    "traction_control": { "enabled": true, "slip_threshold": 0.2 }
  },

  "steering": { "max_angle": 0.6, "speed": 3.0, "return_speed": 4.0, "speed_sensitivity": 0.5, "ackermann": 1.0,
                "steered_wheels": ["roue_avant_gauche", "roue_avant_droite"] },

  "brakes": { "max_torque_front": 1200.0, "max_torque_rear": 800.0, "handbrake_torque": 1500.0,
              "handbrake_wheels": ["roue_arriere_gauche", "roue_arriere_droite"],
              "abs": { "enabled": true, "slip_threshold": 0.15 } },

  "aero": { "drag_coefficient": 0.5, "frontal_area": 1.4 },

  "seats": [
    { "name": "conducteur", "node": "siege_conducteur", "role": "driver", "exit_offsets": [[1.0, 0.0, 0.0]],
      "controls": ["throttle", "brake", "steer", "gear", "handbrake"],
      "bindings": [
        { "command": 1, "label": "key.example_addon.ignition", "variable": "contact", "mode": "toggle" },
        { "command": 2, "label": "key.example_addon.lights", "variable": "phares", "mode": "toggle" }
      ] }
  ],

  "variables": {
    "contact": { "type": "bool", "default": false, "replicate": "all", "write": "driver" },
    "phares": { "type": "bool", "default": false, "persist": true, "replicate": "all", "write": "driver" }
  },

  "interaction": [
    { "node": "chassis", "action": "sit", "seat": "conducteur" }
  ],

  "procedural": [
    { "node": "roue_avant_gauche", "channel": "translation", "axis": "y",
      "source": "wheel.roue_avant_gauche.compression", "scale": 0.18 },
    { "node": "roue_avant_gauche", "channel": "rotation", "axis": "y",
      "source": "wheel.roue_avant_gauche.steer_angle", "scale": -1.0 },
    { "node": "roue_avant_gauche", "channel": "rotation", "axis": "x",
      "source": "wheel.roue_avant_gauche.spin_angle", "scale": -1.0 },
    { "node": "roue_avant_droite", "channel": "translation", "axis": "y",
      "source": "wheel.roue_avant_droite.compression", "scale": 0.18 },
    { "node": "roue_avant_droite", "channel": "rotation", "axis": "y",
      "source": "wheel.roue_avant_droite.steer_angle", "scale": -1.0 },
    { "node": "roue_avant_droite", "channel": "rotation", "axis": "x",
      "source": "wheel.roue_avant_droite.spin_angle", "scale": -1.0 },
    { "node": "roue_arriere_gauche", "channel": "translation", "axis": "y",
      "source": "wheel.roue_arriere_gauche.compression", "scale": 0.18 },
    { "node": "roue_arriere_gauche", "channel": "rotation", "axis": "x",
      "source": "wheel.roue_arriere_gauche.spin_angle", "scale": -1.0 },
    { "node": "roue_arriere_droite", "channel": "translation", "axis": "y",
      "source": "wheel.roue_arriere_droite.compression", "scale": 0.18 },
    { "node": "roue_arriere_droite", "channel": "rotation", "axis": "x",
      "source": "wheel.roue_arriere_droite.spin_angle", "scale": -1.0 },
    { "node": "volant", "channel": "rotation", "axis": "y", "source": "vehicle.steer", "scale": -3.0 },
    { "node": "phares", "channel": "emissive", "source": "var.phares" }
  ]
}
```

Les deux libellés des commandes sont des clés de traduction : ajoute `key.example_addon.ignition` et
`key.example_addon.lights` (avec ton modid) à `assets/<ton_modid>/lang/fr_fr.json` et `en_us.json`.

La définition **exacte et complète** de chaque champ, avec ses bornes, est le schéma
[`docs/schema/definition-22.json`](../../schema/definition-22.json), le dernier ; il reprend ce que les précédents déclaraient. Un champ inconnu est refusé, avec son chemin.

### Ce qui fait un véhicule

Au **schéma 12**, c'est `"kind": "vehicle"`. Aux schémas 1 à 11, c'est la présence d'au moins une roue, et rien n'y
change.

Au schéma 12, un bloc que le moteur n'exécuterait pas est **refusé**, avec son chemin :

| Bloc | Refusé quand |
|---|---|
| `powertrain`, `energy`, `aero`, `propulsion`, `vehicle.controllers` | la definition n'est pas un véhicule |
| `steering`, `brakes` | aucune roue |
| `powertrain.differential`, `.drive_wheels`, `.traction_control` | un véhicule sans roue |
| `powertrain` | il n'entraîne ni roue ni propulseur mené par l'arbre |
| `powertrain.electric_motors` | un véhicule sans roue, avant le schéma 18 ou sans propulseur mené par l'arbre (`drive` « shaft ») ; ou un moteur qui y déclare un `coupling` |

Un véhicule **sans roue** se déclare au schéma 12 : `"kind": "vehicle"` et, pour qu'il avance, des propulseurs (section
suivante). Il se monte, se conduit, se prédit et se sauvegarde comme une voiture ; ce qui n'existe que sur des roues — le
mouillé de la route, l'usure des pneus, les freins, la direction — n'y a pas cours.

### Les propulseurs

`propulsion.thrusters` déclare jusqu'à **seize** propulseurs, chacun nommé, posé sur un node du modèle et poussant le long
de son `axis`, dans le repère de ce node (`[0, 0, -1]`, l'avant, par défaut) :

```json
"energy": { "stores": [ { "name": "kerosene", "capacity": 20.0, "unit_mass": 0.8 } ] },
"propulsion": { "thrusters": [
  { "name": "tuyere", "node": "tuyere", "drive": "direct", "axis": [0, 0, -1], "max_thrust": 700.0,
    "reverse": 0.5, "response": 0.4, "store": "kerosene", "consumption": [[0.0, 0.0], [1.0, 60.0]] },
  { "name": "lacet", "node": "lacet", "drive": "direct", "axis": [-1, 0, 0], "max_thrust": 120.0,
    "reverse": 1.0, "response": 0.2, "command": "vehicle.steer" }
] }
```

| Champ | Sens |
|---|---|
| `drive` | `direct` : une tuyère, sa poussée suit sa commande ; `shaft` : un ventilateur ou une hélice à pas fixe, mené par le groupe motopropulseur |
| `max_thrust` | sa poussée à pleine commande, en newtons, de 0 (exclu) à 10 000 000 |
| `reverse` | la part de `max_thrust` qu'il donne en arrière, de 0 à 1 (0 par défaut) |
| `response` | `direct` : la constante de temps de sa réponse, de 0 à 10 secondes (0 : immédiate) |
| `store`, `consumption` | `direct` : la réserve qu'il brûle, et combien d'unités par heure à chaque charge de 0 à 1 ; ensemble ou pas du tout. Vide, il ne pousse plus |
| `max_torque`, `shaft_rpm` | `shaft`, exigés : le couple qu'il prend à l'arbre et le régime de l'arbre où il donne `max_thrust` |
| `command` | une source de l'ANNEXE A.4, bornée à [-1, 1] ; sans elle, l'accélérateur moins le frein du conducteur (`direct`), un pas de 1 (`shaft`) |

**Direct.** Sans `command`, la tuyère suit `throttle − brake` du conducteur : accélérer pousse, **freiner pousse en
arrière** (`reverse`), sans conducteur rien. Avec `command`, une source la mène : `vehicle.steer` pour un propulseur de lacet,
une variable liée à une commande de siège pour un propulseur d'étrave.

**Mené par l'arbre.** C'est une charge sur l'arbre de sortie, après la boîte et `final_drive` : avec `s` le régime de l'arbre
sur `shaft_rpm`, il prend `max_torque · s·|s|` et pousse `max_thrust · s·|s|` (× `reverse` en marche arrière). Le moteur
trouve son régime contre cette charge ; la boîte et l'embrayage agissent comme sur des roues ; sans roue motrice, l'arbre a
sa propre inertie (0,5 kg·m²). Il exige un `powertrain` ; s'il y a des roues motrices, il est en parallèle d'elles (un
amphibie). `command` y est le pas, de 0 à 1.

**Une hélice** (schéma 18, ADR-213 D4). Un propulseur, direct ou mené par l'arbre, peut dire dans quel milieu il pousse :

```json
{ "name": "helice", "node": "helice", "drive": "direct", "axis": [0, 0, -1], "max_thrust": 900.0,
  "reverse": 0.5, "response": 0.5, "medium": "water", "diameter": 0.25, "advance_speed": 7.0,
  "reaction_torque": 15.0 }
```

| Champ | Sens |
|---|---|
| `medium` | `any` (le défaut : il pousse partout, comme avant), `water` ou `air`. À l'eau, la poussée — et pour un propulseur d'arbre la charge qu'il prend — suit la part immergée de son disque et la masse volumique du fluide (`ρ/1000`) : hors de l'eau, il ne pousse plus et le moteur monte en régime. Dans l'air, la part sèche, puis `ρ/1,225` de la densité de l'air au node (rotor et courbe d'entrée : [voler](voler.fr.md), § 10) |
| `diameter` | le diamètre du disque, de 0 à 1 000 blocs : sa part immergée se juge sur cette hauteur, autour du node |
| `advance_speed` | la vitesse, en m/s, du node le long de la poussée et relative à l'eau, où la poussée à pleine commande tombe à zéro ; elle décroît d'autant à mi-régime. 0 : aucune perte |
| `reaction_torque` | le couple que l'hélice rend au corps autour de son axe à pleine poussée, en N·m, signé par son sens de rotation |
| `inertia` | l'inertie de l'arbre, en kg·m², pour un propulseur d'arbre sans roue motrice : les inerties déclarées s'additionnent et remplacent les 0,5 kg·m² |

Un hydrojet ou un propulseur d'étrave est un propulseur `direct` à l'eau. Le canot d'exemple `axion:example/canoe` a une
hélice orientable sous sa coque, à l'eau : posé à sec, plein gaz, il ne bouge pas.

**Une poussée qui s'oriente** (schéma 18, ADR-213 tranche 6). Un hors-bord, une tuyère de jet, un hydrojet : un propulseur
peut incliner sa poussée selon une entrée du conducteur, sans second corps ni joint :

```json
{ "name": "helice", "node": "helice", "drive": "direct", "axis": [0, 0, -1], "max_thrust": 900.0,
  "medium": "water", "diameter": 0.25,
  "gimbal": { "input": "steer", "axis": [0, 1, 0], "gain": 1.0, "max_angle": 0.45 } }
```

| Champ | Sens |
|---|---|
| `input` | l'entrée du conducteur qui incline la poussée : `steer` (direction), `yaw`, `pitch` ou `roll` |
| `axis` | l'axe autour duquel elle s'incline, dans le repère du node (+Y sans) |
| `gain` | de −1 à 1 (1 sans) : le sens |
| `max_angle` | l'inclinaison à pleine entrée, en radians, de 0 (exclu) à π/2 |

L'inclinaison est `entrée × gain × max_angle`, lue par le moteur à chaque sous-pas ; la poussée, son facteur d'avance et le
couple de réaction de l'hélice tournent avec elle. Un propulseur de poupe qui pousse le bateau vers l'avant, à `steer`
positif (à droite) : sa poussée prend une composante vers la gauche, la poupe y va, l'étrave tourne à droite. Pour que la
**vue** du moteur suive, mets-la en node enfant du propulseur et tourne-la d'une piste :
`{ "node": "helice_vue", "channel": "rotation", "axis": "y", "source": "vehicle.steer", "scale": 0.45 }`. Une tuyère qui
est le node d'une pièce mobile n'a pas besoin de `gimbal` : elle suit la pièce, qu'un joint commandé tourne.
Le canot d'exemple `axion:example/canoe` vire ainsi, par son hélice orientable.

**Un moteur électrique à l'arbre** (schéma 18, ADR-213 D4). Sur un véhicule sans roue qui a un propulseur `shaft`, un
moteur électrique déclaré sans `coupling` — couplé à la boîte — mène l'arbre, comme un moteur à combustion ; il tire sa
réserve et ne récupère rien. Couplé à des roues que le véhicule n'a pas, il est refusé. Le sous-marin d'exemple
`axion:example/submarine` mène ainsi son hélice.

**Un siège étanche.** `"sealed": true` sur un siège (schéma 18, ADR-213 D8) : son occupant, joueur ou mob, respire sous
l'eau et y reprend son air. La vue sous l'eau reste celle de Minecraft.

**La part immergée d'un propulseur** se lit par la source `thruster.<nom>.immersion`, de 0 à 1 : celle de son disque, au
node, lue des blocs du niveau.

**Par instance.** `thruster.<nom>.max_thrust` est un paramètre ([Régler un véhicule](regler.md)), en newtons.
**Sources.** `thruster.<nom>.thrust` (newtons, négative en poussée inverse) et `thruster.<nom>.ratio` (de 0 à 1) se lisent
dans une piste, une jauge, `Assembly.source` et `VehicleView.source`. La luge d'exemple `axion:example/jet_sled` en fait
sortir et s'allumer sa flamme :

```json
{ "node": "flamme", "channel": "translation", "axis": "z", "source": "thruster.tuyere.ratio", "scale": 0.15 },
{ "node": "flamme", "channel": "emissive", "source": "thruster.tuyere.ratio", "map": [[0, 0], [1, 1]] }
```

**Sauvegarde.** Le niveau de chaque tuyère se sauve par son nom (`axion:thrusters`) : relue en vol, la luge repart à la
poussée qu'elle avait. Un propulseur mené par l'arbre suit le moteur et repart à l'arrêt. Un renommage passe par
`migrations[].rename.thrusters` : le niveau sauvé suit le propulseur, et avec lui le réglage de poussée qu'une assembly
porte (`thruster.<nom>.max_thrust`), sans le redire dans `rename.parameters`. Un renommage de paramètre que vous y
déclarez l'emporte.

Une definition d'**avant** le schéma 12 et sans roue charge comme avant, mais les blocs `powertrain`, `steering`,
`brakes`, `aero` et `energy` qu'elle déclare sont sans effet. Chacun est nommé : un avertissement au journal, et une
ligne « ignoré » dans `/axion defs list` et `/axion defs info`.

## 3. Les roues et la suspension

`wheels` : de 1 à 32 roues. Il exige `"kind": "vehicle"`.

| Champ | Sans déclaration | Ce que c'est |
|---|---|---|
| `node` | **obligatoire** | le node de la roue ; son nom est celui de la roue (`wheel.<nom>.…`) |
| `radius` | **obligatoire**, > 0 | rayon, m |
| `width` | 0,24 | largeur, m |
| `mass` | 20 | masse de la roue, kg, > 0 |
| `steering` | faux | la roue braque (voir aussi `steering.steered_wheels`) |
| `powered` | faux | la roue est motrice (voir aussi `powertrain.drive_wheels`) |
| `tire` | pneu générique (adhérence 1,0) | un pneu, [`<modid>:tire/<chemin>`](pneus.md) |
| `axle` | aucun | un nom d'essieu ; il couple les roues motrices au différentiel et porte l'anti-roulis |
| `suspension` | défauts ci-dessous | |

| `suspension` | Défaut | Ce que c'est |
|---|---|---|
| `rest_length` | 0,35 | longueur du ressort au repos, m |
| `max_travel` | 0,25 | course, m, > 0 |
| `stiffness` | 30 | raideur, **par kg porté** (s⁻²) |
| `damping_compression` | 2,3 | amortissement à l'écrasement, par kg porté |
| `damping_rebound` | 2,8 | amortissement à la détente |
| `max_force` | 60 000 | plafond de la force, N, > 0 |
| `anti_roll` | 0 | barre anti-roulis, par kg porté |

La **position d'une roue dans le modèle est sa position posée**, sur un sol plat. Le moteur place l'attache au-dessus
en conséquence. La part de la course écrasée par le poids vaut `9,81 / stiffness` : avec 25, 39 % ; avec une raideur
sous 9,81, le véhicule serait posé en butée. Le rayon part de l'attache et descend de
`rest_length + max_travel + radius` ; garde `rest_length ≥ max_travel`.

`anti_roll` demande un `axle` qui porte **exactement deux roues**, avec la même valeur pour les deux.

!!! warning "Un drapeau et une liste ne se contredisent pas"
    Une liste (`drive_wheels`, `steered_wheels`) l'emporte sur les drapeaux des roues ; un drapeau qui la contredit fait
    refuser la definition. Choisis l'un ou l'autre.

### Les roues escamotables

Un train d'atterrissage, les roues d'un amphibie, une voiture qui s'abaisse : une roue peut se ranger et se sortir en jeu
(schéma 18, [ADR-228](../../decisions/ADR-228.md)). Déclare `retract` dans la roue :

```json
{ "node": "roue_avant", "radius": 0.3,
  "retract": { "node": "jambe_avant", "axis": [1, 0, 0], "angle": 1.5, "time": 4,
               "command": { "source": "var.train" } } }
```

| Champ | Sans déclaration | Ce que c'est |
|---|---|---|
| `node` | le node de la roue | la charnière de la jambe ; **obligatoire** avec `angle`, et portée par le même corps que la roue |
| `axis` | `[1, 0, 0]` | l'axe de rotation, dans le repère de la charnière |
| `angle` | 0 | l'angle de la course entière, en radians, de −π à π |
| `offset` | `[0, 0, 0]` | le glissement de la course entière, en blocs, dans le repère de la charnière |
| `time` | **obligatoire** | la durée de la course entière, en secondes, de 0,05 à 600 |
| `under_load` | `hold` | `hold` : la roue attend, pour se ranger, qu'aucune roue ne touche le sol ; `fold` : elle se replie en charge |
| `command` | **obligatoire** | `source`, `scale` (1), `offset` (0) : 0 la sort, 1 la range |

Il faut un `angle`, un `offset`, ou les deux. La commande est une source quelconque ; le plus simple est une variable qu'une touche
du siège bascule :

```json
"variables": { "train": { "type": "bool", "persist": true, "replicate": "all", "write": "driver" } },
"seats": [ { "name": "pilote", "bindings": [ { "command": 1, "label": "mon_mod.train", "variable": "train", "mode": "toggle" } ] } ]
```

Pendant la course, la suspension porte là où la roue est, et son braquage diminue. Rangée, elle ne touche plus rien : le
véhicule repose sur ses colliders. Sortir n'est jamais retenu : des roues qui sortent sous un véhicule posé sur son ventre le
soulèvent. Une variable `replicate: none` est refusée comme source.

**Le dessin.** Fais de la roue l'enfant de sa jambe, et tourne la jambe d'une piste, avec l'angle pour `scale` :
`{ "node": "jambe_avant", "channel": "rotation", "axis": "x", "source": "wheel.roue_avant.retraction", "scale": 1.5 }`. La position
de la roue dans le modèle reste sa position sortie et posée.

La position est prédite, envoyée à tous et sauvegardée par nom de roue. `WheelView.retraction()` la donne à un contrôleur, et
`/axion wear` l'affiche avec ce qui est demandé. La jambe ne heurte rien : un collider posé sur elle ne se range pas. Le train
sorti n'ajoute pas de traînée.

### Les chenilles

Au `schema: 17` ([ADR-217](../../decisions/ADR-217.md)), un véhicule roule sur des chenilles au lieu de roues, ou avec
elles. Chacune nomme ses nodes — barbotin, tendeur, galets — et le moteur fait le reste :

```json
"vehicle": { "tracks": {
  "steering": { "mode": "differential", "max_torque": 6000, "pivot": true, "pivot_speed": 1.0 },
  "list": [
    { "name": "gauche", "sprocket": { "node": "barbotin_g", "radius": 0.3 },
      "idler": { "node": "tendeur_g", "radius": 0.3 },
      "road_wheels": [ { "node": "galet_g1", "radius": 0.25, "suspension": { "stiffness": 30 } },
                       { "node": "galet_g2", "radius": 0.25 }, { "node": "galet_g3", "radius": 0.25 } ],
      "inertia": 20, "tire": "mymod:tire/acier", "samples_per_gap": 1 },
    { "name": "droite", "…": "de même, de l'autre côté" }
  ] } }
```

- **La bande** est menée par le groupe motopropulseur comme une roue motrice (rayon du barbotin, `inertia` de la bande
  en kg·m²) ; `brakes` — pédale et frein à main — tient les barbotins. `"driven": false` laisse une chenille libre.
- **Le contact** : un rayon sous chaque galet, avec la suspension du galet (comme une roue), et `samples_per_gap`
  rayons entre deux galets (0 à 4) ; deux rayons sur les rampes du barbotin et du tendeur, vers l'extérieur, qui font
  monter une marche. Un sol ou une pente les porte selon sa propre surface : un engin garé que sa charge assoit sur une
  rampe reste où il est ([ADR-225](../../decisions/ADR-225.md)). Le collider de la bande (`ground_contact: false`) ne touche
  le terrain ni par le dessous ni par ses deux bouts : la rampe y monte la marche ; un mur, lui, arrête le châssis. Gardez
  donc le dessous de l'avant du châssis plus haut, ou plus en retrait, que ses tendeurs. Les colliders sous un galet sont retirés : ses rayons en tiennent lieu. Une chenille tient sur un
  seul corps.
- **La direction** : `differential` fait tourner en poussant un côté plus vite que l'autre ; avec `pivot`, `steer` seul
  fait tourner l'engin sur place à l'arrêt, les bandes en sens opposés (écart `pivot_speed` en m/s). `clutch_brake`
  débraye et freine le côté intérieur : l'engin tourne autour de la chenille arrêtée, sans pivoter. Sans moteur qui
  tourne, rien ne tourne.
- Huit chenilles au plus, seize galets chacune ; roues et chenilles ensemble, trente-deux au plus.
- **Ce qu'elle écrase peut être bien plus léger que l'engin**, jusqu'à mille fois : un capot ou une portière tombés restent en place. Une
  pièce encore plus légère, surtout si elle est étroite, peut être lancée ([ADR-248](../../decisions/ADR-248.md), D4) : donne-lui une masse réaliste.

**Ce que le moteur dit des chenilles, et ce qui tourne sans rien écrire.** Chaque chenille a ses sources
`track.<nom>.speed` (m/s de la bande, positive vers l'avant), `.travel` (le chemin parcouru, en blocs), `.on_ground`
(0 ou 1), `.slip`, `.slip_lateral` et `.load` (N), et chacun de ses galets `road_wheel.<node>.compression` (de −1 à 1).
Le barbotin, le tendeur et les galets que tu as nommés **tournent d'eux-mêmes** de `travel / rayon` autour de l'axe X de
leur node, et les galets **montent** de `compression × max_travel` (0,25 sans suspension déclarée) : aucune piste à
écrire. Une piste `procedural` sur le même node et le même canal l'emporte. Un contrôleur lit `view.tracks()` et pose le
couple d'un barbotin par `trackTorque(nom, couple)` ([Régler](regler.fr.md#6-un-controleur-de-vehicule)) ; le
conducteur le prédit, les passagers reçoivent les lectures.

**La bande dessinée.** Au `schema: 18`, une chenille nomme en plus le node de sa bande et ses rouleaux de retour :

```json
{ "name": "gauche", "…": "…",
  "return_rollers": [ { "node": "rouleau_g1", "radius": 0.11 }, { "node": "rouleau_g2", "radius": 0.11 } ],
  "band": { "node": "chenille_g", "repeat": 0.657, "reverse": true,
            "link": "maillon_g", "pitch": 0.2, "link_distance": 24, "scroll_distance": 64 } }
```

- `band.node` est le mesh de la bande, une seule pièce, dont la **texture défile** du chemin de la bande : `repeat`
  mètres de bande font un tour de texture (mesure-le sur ton modèle : la longueur de bande entre deux motifs identiques),
  `axis` (`u` ou `v`, `v` par défaut) dit le sens du dépliage, `reverse` l'inverse. Le sens se juge à l'œil : la
  partie de la bande qui touche le sol doit rester immobile par rapport au sol quand l'engin roule.
- **La texture de la bande doit se répéter** : dessine ses UV au-delà de [0 ; 1] (le motif d'un maillon répété sur toute
  la longueur), comme Blender le fait avec un matériau en répétition. Une texture dont les UV tiennent dans [0 ; 1]
  est rangée dans un atlas et ne défile pas.
- `return_rollers` (un à huit) tournent avec la bande, comme le barbotin.
- **Les maillons, un par un, le long du tracé** (A305, D6.2). Ajoute à `band` un node `link` — **un seul maillon**, son
  mesh et son node, le repère posé à plat sur le milieu de la bande : **−Z le long de la bande** (l'avant du maillon),
  **+Y vers l'extérieur de la boucle**, son origine au centre de la bande — et son `pitch`, le pas en blocs d'un
  maillon au suivant (`link` et `pitch` vont ensemble ; le node `link` n'est pas celui de `band.node`). Le moteur
  calcule le tracé de la bande — les tangentes aux cercles du barbotin, des galets, du tendeur et des rouleaux de
  retour, en laissant de côté un cercle que la bande ne touche pas — et pose autant de copies du maillon qu'il en tient
  au pas, réparties pour que la boucle compte un nombre entier de maillons. Les maillons **avancent** de `travel` le long
  du tracé (aucune piste à écrire : le moteur lit la phase du node `link`), **suivent** la compression de chaque galet,
  et le tendeur **recule** dans sa course `idler.travel` (en blocs, 0 sans cette clé) pour que la bande garde sa
  longueur quand un galet monte. Trois niveaux de détail selon la distance à la caméra, en blocs :

  | Distance | Ce qu'on voit | Réglage (défaut) |
  |---|---|---|
  | jusqu'à `link_distance` | les maillons en instances, `band.node` caché | 24 |
  | jusqu'à `scroll_distance` | `band.node`, sa texture défile | 64 (au moins le double de `link_distance`) |
  | au-delà | `band.node`, texture immobile | |

  Rien n'est retiré : ce sont des niveaux de qualité, les mêmes données servent aux trois. Les maillons demandent que le
  barbotin, le tendeur, les galets et les rouleaux soient tous sur le **corps racine** du véhicule ; sinon le moteur le
  dit au journal et garde la bande à texture. Une chenille dessine 512 maillons au plus (et trois au moins) : un pas trop petit pour sa longueur
  s'agrandit pour que la boucle en compte 512.
- **Ce qui est posé sur la bande la suit** si tu déclares la bande comme **surface mobile sans contact au sol**
  (`moving_surfaces[]` avec `ground_contact: false`, menée par `track.<nom>.speed` ; recette et limites dans
  [Physique](../PHYSICS.md#une-bande-de-chenille-qui-porte)). Deux engins complets s'en servent : `axion:example/crawler_excavator`
  et `axion:example/crawler_dumper`, avec leur texture de bande, leurs rouleaux de retour et leur charge
  ([Physique](../PHYSICS.md#deux-exemples-chenillés-une-pelleteuse-à-tourelle-un-tombereau)).

## 4. Le moteur, la boîte, le différentiel

Un véhicule à moteur déclare `powertrain` ; une remorque ne le déclare pas. Il lui faut au moins une roue motrice.

### `engine`

| Champ | Sans déclaration | Ce que c'est |
|---|---|---|
| `torque_curve` | **obligatoire** | points `[tr/min, N·m]`, au moins deux, régimes strictement croissants ; plate au-delà des extrêmes |
| `idle_rpm` | 800 | ralenti |
| `max_rpm` | 7000 | régime maximal, au-dessus du ralenti |
| `inertia` | 0,3 | inertie du moteur, > 0 |
| `braking_torque` | 25 | frein moteur, N·m |
| `starter` | aucun : le moteur tourne toujours | [démarreur et contact](moteur.md) |

Les moteurs électriques, les réservoirs, la batterie et l'hybride : [Moteur, démarreur et contact](moteur.md).

### `transmission`

Sans ce bloc, la boîte est `direct` : un rapport avant et un rapport arrière, pont de 1,0, sans perte ni délai.

| Champ | Défaut du bloc déclaré | Ce que c'est |
|---|---|---|
| `type` | `manual` | `manual`, `automatic` ou `direct` |
| `gears` | exigé hors `direct` | rapports : négatifs = marche arrière, **exactement un `0`** (point mort), au moins un positif |
| `final_drive` | 3,7 | rapport de pont, > 0 |
| `shift_time` | 0,25 | durée d'un changement, s |
| `auto_shift_up_rpm` | 6200 | l'automatique monte à ce régime |
| `auto_shift_down_rpm` | 2200 | l'automatique descend à ce régime |
| `efficiency` | 0,92 | rendement, dans `]0, 1]` |

- **Manuelle** : démarre au point mort ; le conducteur monte et descend avec les touches de rapport de ton mod ([Les entrées](entrees.md)).
- **Automatique** et **directe** : démarrent en première ; **maintiens la touche de l'autre sens** (arrière) presque à
  l'arrêt (moins de 0,5 m/s) pendant 0,3 s pour passer en marche arrière. En marche arrière, la touche arrière accélère
  et la touche avant freine.
- Une **automatique** dont les roues ou les chenilles patinent garde son rapport : elle ne monte que si le rapport suivant tient
  à la vitesse du sol. Écarte assez `auto_shift_up_rpm` et `auto_shift_down_rpm` : si le rapport suivant tombe sous le seuil
  de descente, elle ne monte jamais.

### `differential`, `drive_wheels`, `traction_control`

| Champ | Défaut | Ce que c'est |
|---|---|---|
| `differential.type` | `open` | `open`, `locked`, `limited_slip` |
| `differential.lock` | 0 | blocage du `limited_slip`, de 0 à 1 |
| `differential.front_rear_split` | 0 | part du couple à l'avant quand les deux essieux sont moteurs, de 0 à 1 ; 0 : parts égales par roue |
| `drive_wheels` | les roues `powered` | noms des roues motrices |
| `traction_control.enabled` | faux | coupe les gaz quand une roue patine |
| `traction_control.slip_threshold` | 0,2 | glissement toléré |

Le différentiel couple les roues d'un même `axle`, ou, sans essieu déclaré, celles de l'avant entre elles et de
l'arrière entre elles.

## 5. La direction

| `steering` | Défaut | Ce que c'est |
|---|---|---|
| `max_angle` | 0,61 | braquage maximal, rad, entre 0 et π/2 |
| `speed` | 3,0 | vitesse du volant, en fraction du braquage maximal par seconde |
| `return_speed` | 4,0 | vitesse de retour au centre, même unité |
| `speed_sensitivity` | 0,6 | réduction du braquage avec la vitesse (0 à 1), entière à 30 m/s |
| `ackermann` | 1,0 | 1 : géométrie d'Ackermann ; 0 : roues parallèles |
| `steered_wheels` | les roues `steering` | noms des roues braquées |

Une roue braquée derrière le centre des roues non braquées tourne à l'opposé : un essieu arrière directeur se déclare
de la même façon.

### Un deux-roues : l'équilibre

Rien ne tient debout un véhicule à deux roues alignées : sans aide, il tombe. Au schéma 16, `vehicle.balance` lui
donne un équilibre que le moteur tient seul, au serveur comme chez le joueur qui le conduit. Sans ce bloc, rien ne
change, à deux roues comme à quatre.

```json
"schema": 16,
"vehicle": {
  "balance": {
    "max_lean": 0.8, "fall_angle": 1.0,
    "response": 8, "damping": 1, "max_torque": 3000,
    "rest_speed": 1, "parked": "upright", "rider_pitch_torque": 0
  }
}
```

| `vehicle.balance` | Ce que c'est |
|---|---|
| `max_lean` | l'inclinaison la plus forte qu'il prend en virage, en radians (au plus 1,4) |
| `fall_angle` | au-delà, il est **tombé** : plus grand que `max_lean`, au plus π/2 |
| `response`, `damping` | la vivacité de la correction (rad/s) et son amortissement (1 : sans dépassement) |
| `max_torque` | le couple le plus fort qu'elle donne, en N·m |
| `rest_speed` | sous cette vitesse, en m/s, il est « à l'arrêt » |
| `parked` | sans conducteur à l'arrêt : `upright` (sur sa béquille, le défaut) ou `free` (il tombe) |
| `rider_pitch_torque` | le poids du pilote mené par le tangage du siège (cabrer), en N·m ; 0 par défaut |

Les six premiers champs n'ont pas de valeur par défaut : ils se déclarent tous. Le couple qu'il faut dépend du véhicule
(sa masse, la hauteur de son centre de masse) : il n'y a pas de valeur juste pour tous. Pour relever un véhicule couché,
`max_torque` doit dépasser nettement `m·g·h` (`m` la masse, `h` la hauteur du centre de masse au-dessus des roues) ; le
double est une bonne marge.

**Un exemple complet : la moto.** `axion:example/moto` est livrée avec AXION ; active `examples = true` dans la section
`[content]` de `axion-common.toml`, puis `/axion spawn axion:example/moto ^ ^ ^3`. Son modèle est généré par
`tools/assets/exemple_moto.py` : un cadre étroit, une fourche (un node qui porte la roue avant et le guidon, et que la
piste `wheel.roue_avant.steer_angle` tourne), la roue arrière motrice. 180 kg, centre de masse à 0,6 bloc, empattement
de 1,4 bloc ; son équilibre :

```json
"vehicle": {
  "balance": {
    "max_lean": 0.75, "fall_angle": 1.0,
    "response": 7, "damping": 1, "max_torque": 2500,
    "rest_speed": 1, "parked": "upright", "rider_pitch_torque": 400
  }
}
```

Le pilote y est assis en posture de pilote (`"occupant": {"pose": "ride"}`, voir [les occupants](occupants.md)), et
deux commandes mènent son poids vers l'arrière ou l'avant : un axe `cabrer` de cible `pitch`, en mode `return`. Son
collider est le cadre seul, sans les roues, et il ne touche pas le sol avant `max_lean` : penché, son coin bas touche à
1,08 rad.

**Comment il roule.** Le guidon commande le virage, et le véhicule se penche seul à l'inclinaison qui équilibre le
virage qu'il décrit, `atan(v² / (r·g))`. Le guidon ne demande pas un virage que l'inclinaison (`max_lean`, et
70 % de l'adhérence de ses pneus : le reste sert à accélérer et à freiner en virage) ne tient pas. En l'air,
l'équilibre n'agit pas.

**Chute et béquille.** Penché au-delà de `fall_angle` — un choc, un virage trop serré, le pilote qui saute en
mouvement —, il tombe et reste couché. Un conducteur qui monte dessus à l'arrêt le relève. Sans conducteur, à l'arrêt,
`upright` le tient droit.

**Ce qu'il faut à la definition.** Au moins une roue, sans regarder leur nombre ni leur disposition : un monoroue tient
aussi debout, sans virage. La suspension de ses roues pousse au point de contact. Si son corps racine touche le sol
avant `max_lean`, la compilation le dit dans ses avertissements, avec l'angle où il touche.

**Le lire, le régler, le remplacer.** Les sources `balance.fallen` (0 ou 1) et `balance.lean_target` (rad) le
montrent à une piste ou une jauge. Les paramètres `balance.assist` (0 à 1) et `balance.max_torque` le règlent par
instance ([Régler un véhicule](regler.md)) ; un contrôleur qui pose `balance.assist` à 0 et son propre couple le
remplace. `VehicleView.balance()` le donne à un contrôleur.

### Un véhicule sur rails

Au schéma 17, `vehicle.rail` pose un véhicule sur les rails de Minecraft — ceux du jeu et ceux des mods, par la forme
que chaque bloc déclare. Ses **bogies** suivent la voie : le moteur les y tient, dans les virages comme dans les pentes,
sans ressort ni pose imposée ; chocs, attelages et passagers agissent. Il n'a besoin ni de roues ni de moteur.

```json
"schema": 17,
"kind": "vehicle",
"vehicle": {
  "rail": {
    "bogies": [
      { "name": "avant", "node": "bogie_av", "axles": [0.6, -0.6], "height": 0.35, "retention": "gravity" }
    ],
    "powered_rail": { "on": { "speed": 8, "force": 2000 }, "off": { "force": 4000 } }
  }
}
```

| `vehicle.rail.bogies[]` | Ce que c'est |
|---|---|
| `name` | son nom, pour les sources `bogie.<nom>.*` |
| `node` | le node qui le porte : −Z son avant, +Y son haut |
| `axles` | la position de chaque essieu sur l'avant du node, en blocs ; un à quatre |
| `height` | la hauteur du node au-dessus du rail, en blocs |
| `retention` | `gravity` : la voie porte sans tirer — il décolle et déraille ; `captive` : retenu dessus, dessous et de côté |
| `end` | en bout de voie : `open` (il sort, déraillé ; le défaut de `gravity`) ou `buffer` (un heurtoir ; celui de `captive`) |
| `derail_ratio`, `flange` | `gravity` : il déraille quand l'effort de côté dépasse ce rapport de la charge (1 par défaut), ou soulevé de plus de `flange` blocs (1/16 par défaut) |
| `break_force` | `captive` : l'effort d'un essieu, en newtons, qui l'arrache ; 0 (le défaut) : jamais |

Au plus 32 bogies. Deux bogies à plusieurs essieux sur un même corps rigide se gênent dans les virages : un bogie à deux
essieux se monte sur son propre corps, lié à la caisse par un pivot ; sur la caisse même, un essieu par bogie.

**Les rails motorisés.** Sans `powered_rail`, ils sont sans effet sur lui. Avec, un rail alimenté le pousse vers
`on.speed` (m/s) dans son sens de marche, vers son avant à l'arrêt, sous `on.force` newtons par essieu ; un rail éteint
le freine sous `off.force`.

**Le poser.** Son objet, utilisé sur un bloc de rail, le pose dessus, le long de la voie, du côté que le joueur regarde ;
sur un rail qui monte, à la pente de la voie. Un véhicule long peut être refusé, faute de place, au pied d'une montée.
À sa création, chaque bogie cherche la voie la plus proche de ses essieux, à un demi-bloc au plus, pendant une seconde ;
sans voie, il déraille, et son corps est libre. Les virages de Minecraft sont des quarts de cercle, les pentes se
raccordent en douceur. Une voie ne charge aucun chunk : elle s'arrête au bord de ce qui est chargé. Posé
par l'API sur une pente, un véhicule `gravity` peut l'être à plat : `place()` l'aligne sur la voie (le tangage et le lacet
qu'elle a au point de pose) avant de le faire chercher ; sans cela, un essieu soulevé de plus que `flange` l'aurait fait dérailler
aussitôt. Sans voie à `0,5` bloc de son premier bogie, `place()` ne déplace pas le wagon : il cherche sa voie une seconde là où il est, puis déraille.

**Le lire.** Les sources `rail.on_track` (1 si chaque bogie est sur sa voie) et `bogie.<nom>.speed` (m/s, vers son
avant), `.travel` (blocs parcourus), `.grade` (la pente, positive en montée), `.curvature` (1/bloc) et `.derailed` (0 ou
1). Pour un mod, `Assembly.rail()` donne ses bogies, `place()` le repose sur la voie, `derail()` le fait dérailler.

### Des voies dans un modèle

Au schéma 17, toute assembly peut porter des voies : un module de grand huit, un pont tournant, des rails sur un navire.
`rail_tracks` les trace par des nodes de son modèle — la position du node, son −Z le sens de la voie, son +Y le haut —,
tous sur un même corps. La voie bouge avec lui ; ce qui roule dessus le pousse en retour.

```json
"rail_tracks": [
  { "name": "tronc", "points": ["t0", "t1", "t2"],
    "sections": [ { "name": "lanceur", "from": "t0", "to": "t1", "kind": "boost", "speed": 6, "force": 3000,
                    "command": "var.depart" } ] },
  { "name": "droite", "points": ["t2", "d1"] },
  { "name": "gauche", "points": ["t2", "g1", "g2"] }
],
"rail_switches": [
  { "name": "aiguille", "track": "tronc", "end": "end", "branches": ["droite", "gauche"],
    "command": "var.aiguille" }
]
```

**Raccords.** Deux voies se raccordent seules quand un bout de l'une est sur un bout de l'autre — à 0,05 bloc et 8° près,
dans le même sens de marche : les voies d'un modèle, deux modules posés bout à bout, un module au bout des rails de
Minecraft. Un bout sans raccord reste un heurtoir (ou une sortie, selon le bogie) ; le heurtoir arrête le wagon sans le
renvoyer. Il le freine à 20 blocs/s² en poussant à la **hauteur du centre de masse** du corps, et non au rail : un effort
au rail, sous un centre de masse haut sur un empattement court, bascule le wagon vers l'avant (à 4 m/s, un wagon de 1,2 bloc
d'empattement et de 0,35 bloc de centre de masse soulevait son essieu arrière au-delà de son boudin et déraillait).

**Aiguillages.** Au bout d'une voie ouverte, `rail_switches` choisit la branche où continuer ; `command` donne le rang de
la branche (arrondi : 0 la première). En sens inverse, d'une branche vers le tronc, il n'y a qu'un chemin.

**Chez le client qui conduit**, la voie d'un module est posée dans son monde prédit comme au serveur, aiguillages et
sections compris : rien à déclarer. La `command` d'une section ou d'un aiguillage peut donc être une variable que le client
ne lit pas ; le serveur annonce ce qu'elle donne. À la connexion, la prédiction commence une fois la voie compilée chez ce
client ; d'ici là, il voit l'engin tel que le serveur le dit.

**Empattement et dévers.** Un rail courbe de Minecraft a un rayon d'un demi-bloc : un bogie de 0,4 à 1,2 bloc
d'empattement le passe jusqu'à 8 m/s, essieux à moins d'un centimètre de la voie. Sur une voie qui se vrille, un corps
rigide ne peut pas suivre deux dévers : c'est le premier essieu du premier bogie du corps qui tient son roulis.

| `sections[].kind` | Ce qu'elle fait au wagon, de `from` vers `to` |
|---|---|
| `lift` | la chaîne : elle l'amène à `speed` et le retient de reculer |
| `station` | la gare : elle le ramène à `speed` ; 0, il reste arrêté |
| `brake` | le frein : au-dessus de `speed`, elle le ralentit ; en dessous, rien |
| `boost` | le lanceur : en dessous de `speed`, elle le pousse ; au-dessus, rien |

`force` est l'effort par essieu, en newtons. Une section mène tout wagon, sans qu'il le déclare. Sa `command` est une
source : en marche au-dessus de 0,5. Sans `command`, elle est en marche, et un mod la règle par `Assembly.railTracks()`.
La source `bogie.<nom>.section` dit la section sous un bogie (0 aucune, 1 chaîne, 2 frein, 3 gare, 4 lanceur).

### Une rame : des bogies moteurs, des voitures attelées

Au schéma 18, un bogie se déclare **moteur** (`driven`) et `vehicle.rail.traction` dit ce que le conducteur en tire.
La rame d'une maquette de métro ou de banlieue est une suite d'assemblies attachées (socket `hitch`), chacune avec ses
bogies ; seuls les bogies moteurs poussent, les autres suivent l'attelage.

```json
"rail": {
  "bogies": [
    { "name": "bg1a", "node": "bg1a", "axles": [1.25, -1.25], "height": 0.46, "retention": "captive", "driven": true },
    { "name": "bg2a", "node": "bg2a", "axles": [1.25, -1.25], "height": 0.46, "retention": "captive" }
  ],
  "traction": { "force": 25000, "max_speed": 18, "reverse_speed": 6, "brake_force": 40000, "hold_force": 30000 }
}
```

| `vehicle.rail.traction` | Ce que c'est |
|---|---|
| `force` | la poussée la plus forte d'**un essieu** moteur, en newtons (requis, positif) |
| `max_speed` | la vitesse en m/s que l'accélérateur à fond vise en marche avant ; une demi-pédale en vise la moitié (requis) |
| `reverse_speed` | idem en marche arrière ; le tiers de `max_speed` par défaut |
| `brake_force` | l'effort de freinage d'un essieu moteur, frein à fond, en newtons ; 0 par défaut (aucun frein) |
| `hold_force` | l'effort qui tient la rame arrêtée quand personne ne conduit ; 0 par défaut (elle roule libre) |

**La conduite.** L'accélérateur et le frein sont ceux du siège `driver` (les mêmes commandes que pour toute autre
conduite). L'inverseur est celui d'une boîte de voiture : le frein tenu 0,3 s à l'arrêt (sous 0,5 m/s) passe en marche
arrière, où les deux pédales s'échangent ; l'accélérateur tenu de même à l'arrêt, en marche arrière, remet la marche
avant. Une pression plus courte ne change rien ; le frein à main freine dans les deux sens. Une section de voie en marche prime sur tout (la chaîne d'un grand huit mène la rame), puis un rail motorisé de
Minecraft que le véhicule déclare (`powered_rail`), puis la traction. `driven` sans `traction`, ou `traction` sans bogie `driven`, est refusé en nommant
le chemin.

**Les voitures.** Une voiture sans bogie moteur ne pousse rien : l'attelage la tire, et elle suit en courbe sur ses
propres bogies. Le heurtoir de bout de voie arrête toute la rame sans la renvoyer. Le sens de marche inversé se sauve avec
l'assembly (`axion:bogies`, par nom de bogie moteur) : après un rechargement la rame repart dans le sens où elle était, et
le rapport du bogie le dit (`BogieReport.reverse()`). Un renommage de bogie passe par `migrations[].rename.bogies` : l'inverseur sauvegardé suit
le bogie.

**Ce qu'on lit.** `bogie.<nom>.speed`, `.travel`, `.section` pour chaque bogie, moteur ou non ; une définition de rame
affiche la vitesse de sa tête sur son tableau de bord comme n'importe quelle source.

### Une voie qu'un mod fournit

Un câble, un monorail, une voie générée : ce qu'aucun bloc de rail ne dit. Un mod fournit ses voies par
`ContentRegistrar.registerRailProvider(nom, fournisseur)` ; AXION y puise comme aux rails de Minecraft, bogies et
sections comprises.

```java
registrar.registerRailProvider("cable", (dimension, x, y, z, taille) -> List.of(
        new RailProvider.Track("cable-nord", List.of(
                new RailProvider.Point(0, 70, 0, 0, 0, -1),
                new RailProvider.Point(0, 70, -8, 0, 0, -1),
                new RailProvider.Point(4, 72, -16, 1, 0, -1)), false)));
```

- Une voie est une **suite de points** (position, tangente, haut optionnel) sous une **clé stable** de 1 à 64 caractères ;
  ouverte (`n` segments, `n + 1` points) ou fermée. La même clé et les mêmes points, d'une section à l'autre : une voie qui
  traverse plusieurs sections de 16 blocs est rendue pour chacune.
- Le fournisseur est appelé **par section de 16 blocs que la simulation tient** : aucun chunk n'est chargé pour lui. Sa
  réponse est **pure** — mêmes arguments, mêmes voies, au serveur comme chez le client qui prédit. Un fournisseur qui
  dépend d'un état le réplique au client ; le mod est exigé du client à la connexion (R-1640).
- Une voie invalide (moins de deux points, une valeur non finie, une tangente nulle, plus de 4096 points) est refusée
  **seule**, avec sa clé, au journal. Une exception est journalisée en nommant le mod ; `content.listener_strikes` de suite
  désactivent le fournisseur pour la session.
- Les voies fournies sont de genre simple : ni section ni aiguillage — pour cela, une voie de modèle.

### Suivre les rails : `RailListener`

```java
registrar.registerRailListener(new RailListener() {
    @Override public void sectionEntered(Assembly a, String bogie, String kind) { /* chaîne, frein, gare, lanceur */ }
    @Override public void sectionLeft(Assembly a, String bogie, String kind) { }
    @Override public void placed(Assembly a, String bogie) { }
    @Override public void derailed(Assembly a, String bogie) { }
});
```

Au serveur, sur le thread autoritatif, une fois par tick au plus et par bogie, dans l'ordre des mods puis de leur
enregistrement. Chaque méthode a un défaut vide. Une exception désactive l'écouteur après `content.listener_strikes` de
suite, en nommant le mod.

### Voir la voie et la trajectoire

**La trajectoire (ADR-212).** Un véhicule sur une voie de Minecraft ou d'un mod voit **sa trajectoire suivre la voie**,
pas son arc : le couloir que la prévision des chunks et le coût des tuiles lisent est tracé le long des points de la voie
devant lui, bouclé si elle est fermée, prolongé en droite après un bout ouvert. Sur la voie d'un modèle, la trajectoire
garde l'arc du véhicule : limite assumée (D8).

**L'overlay `rails`** (`/axion debug rails on`, rang 41) dessine les voies du monde et des mods que la simulation tient :
la ligne brisée de chaque voie, un repère à chaque bout (tangente en bleu, haut en vert), et pour chaque bogie un trait
à son point de la voie, blanc tenu, orange déraillé ou en recherche. Il se publie au serveur et chez le client qui
prédit ; la légende de l'overlay dit le sens des couleurs.

### Quatre exemples sur rails

Livrés avec le moteur (`content/examples/axion/`, activés par `examples = true` dans `[content]` de `axion-common.toml`,
puis `/axion spawn <id> ^ ^ ^6`) ; leurs modèles sont écrits par `tools/assets/exemples_rails.py`, sans dépendance, et
les mêmes octets à chaque exécution.

| Exemple | Ce qu'il montre | Pour le mener |
|---|---|---|
| `axion:example/mine_cart` | **Un wagonnet de mine** : un bogie à deux essieux, `captive`, un siège de passager ; les rails motorisés le poussent (`powered_rail`) ; il roule aussi sur la voie du grand huit | poser sur un rail, clic droit pour s'asseoir |
| `axion:example/rail_locomotive` | **Une locomotive à bogies moteurs** : deux bogies à un essieu `driven`, `vehicle.rail.traction`, un siège de conducteur (`throttle`, `brake`), un socket `arriere` | s'asseoir, accélérateur et frein ; le frein tenu à l'arrêt passe en marche arrière |
| `axion:example/rail_car` | **Une voiture à deux places**, deux bogies sans moteur, sockets `avant` et `arriere` ; attelée derrière la locomotive, elle suit sur ses bogies | `/axion attach <locomotive> arriere <voiture> avant`, posées à quatre blocs l'une de l'autre |
| `axion:example/coaster_module` | **Un grand huit** : une voie fermée de 241 blocs — gare, descente douce, chaîne de 35° jusqu'à 15 blocs, grande descente, boucle verticale de 4,5 blocs de rayon (une hélice de 2 blocs : ses deux bouts ne se croisent pas), frein, retour relancé. Quatre sections : `gare` (station, vitesse 0, tenue par `var.arret`), `chaine` (lift), `frein` (brake), `relance` (boost). Deux boutons au quai posent `arret` à 0 (départ) ou 1 (arrêt en gare au prochain tour) | poser le module, un wagonnet en gare (son avant vers −Z), cliquer le bouton vert |

Ce qu'il faut en retenir :

- **Une voie de modèle se dessine le long de sa propre courbe.** Le script calcule la voie en formes closes (droites, arcs,
  boucle) : elle se referme à 10⁻⁶ bloc, ses nodes sont posés tous les 15° d'arc, et rails, traverses et piliers sont des
  boîtes orientées le long de la même courbe.
- **Les sections se nomment par leurs bouts**, les points où commence la pièce qu'elles couvrent ; `gare` s'arrête à
  l'abscisse où commence la descente douce, qui le lâche vers la chaîne par la seule gravité.
- **Un exemple de voiture n'a ni roue ni moteur** : seuls `vehicle.rail` et ses bogies la portent.

### Un marcheur : les pattes

Au schéma 17, `vehicle.legs` fait marcher un véhicule sur des pattes : chaque pied se pose au sol, porte et pousse le
corps, puis se lève et va se poser plus loin. Ce n'est pas une créature à IA : un conducteur le mène, avance et
direction, comme un véhicule à roues. Un marcheur n'a pas besoin de roues.

```json
"schema": 17,
"vehicle": {
  "legs": {
    "list": [
      { "name": "av_g", "chain": ["hanche_av_g", "genou_av_g", "pied_av_g"],
        "bend": [0, 0, 1], "stance": [0, 0], "step_height": 0.6 }
    ],
    "gaits": [
      { "name": "marche", "max_speed": 1.0, "period": 1.0, "duty": 0.75, "lift": 0.15,
        "phase": { "av_g": 0.0, "av_d": 0.5, "ar_g": 0.75, "ar_d": 0.25 } }
    ],
    "support": { "stiffness": 30, "damping": 11 },
    "turn_rate": 0.5,
    "edge": "stop",
    "balance": { "response": 10, "damping": 1, "max_torque": 20000, "fall_angle": 0.9 }
  }
}
```

| `vehicle.legs` | Ce que c'est |
|---|---|
| `list[].chain` | les nodes du modèle de la hanche au pied (2 à 9), chacun **enfant du précédent**, sur un même corps ; les longueurs se lisent au modèle, qui montre le marcheur **posé**, pieds au sol |
| `list[].bend` | de quel côté plie le genou, au repère du corps |
| `list[].stance` | le point neutre du pied sous la hanche, `[x, z]` (−Z avant) |
| `list[].step_height` | la plus grande marche qu'un pas monte ou descend, en blocs ; **la marche doit lui rester inférieure** : à 0,5 le quadrupède d'exemple s'arrête au pied d'une marche d'un demi-bloc, à 0,6 il en gravit trois d'affilée (T-1011) |
| `gaits[]` | les allures (8 au plus) : vitesse maximale, durée d'un cycle, part du cycle au sol (`duty`), hauteur du pas (`lift`), décalage de chaque patte (`phase`, 0 à 1) |
| `support` | la raideur et l'amortissement du soutien, par kilogramme porté (`2·√stiffness` : sans rebond) |
| `turn_rate` | le lacet le plus rapide, en rad/s (1 par défaut) |
| `edge` | au bord du vide : `stop` (le pas est refusé, il s'arrête ; le défaut) ou `walk` (il y va, et tombe) |
| `balance` | l'équilibre : un couple borné qui le garde droit ; indispensable sur deux pieds, et au trot |

**Comment il marche.** L'accélérateur, moins le frein, demande une vitesse jusqu'à la plus grande des allures ; la
direction, un lacet jusqu'à `turn_rate`. L'allure se choisit à la vitesse demandée. Chaque pied posé porte le corps,
la masse partagée entre les pieds au sol, et le pousse vers la vitesse demandée autant que le frottement du sol le
permet : sur la glace, il patine. Un pas vers un point trop haut, trop bas, trop raide ou dans le vide est refusé ; le
marcheur cherche un pas plus court, et sinon s'arrête dans ce sens. Sans commande, ses pieds reviennent sous lui et il
se tient. Un pied posé sur un bateau ou un autre véhicule le suit.

**Un pied posé ne glisse pas.** Chaque pied se pose pour rester à portée de la hanche pendant tout son appui : la
portée horizontale d'une patte est `√(L² − h²)`, `L` sa longueur tendue et `h` la hauteur de la hanche au repos, et la
foulée d'une allure vaut sa vitesse maximale fois `duty` fois `period`. Gardez la foulée sous deux fois la portée,
avec de la marge : le quadrupède d'exemple a 0,57 bloc de portée pour 0,75 de foulée. Au départ et au changement
d'allure, le cycle reprend à la phase qui va aux pieds ; un changement d'allure attend, au plus un demi-cycle, de ne
couper aucun pas en vol. Une allure plus lente ne se prend qu'une fois le corps ralenti : à l'arrêt depuis le trot, il
trotte jusqu'à ce qu'il aille assez lentement pour marcher.

**Sur une marche, un bord ou une pente.** Quand le corps monte au-dessus d'un pied resté en bas, que la patte ne peut
plus atteindre, ce pied ne se reporte pas d'un coup sous la hanche (il sautait alors de la hauteur de la marche, 0,28 m
mesurés sur le quadrupède d'exemple) : il lève et fait un pas vers le sol plus haut, placé comme un pas de l'allure, en
0,4 s, le temps d'un pas imposé. Il ne le fait que si trois autres pieds portent
(tous les autres, s'il y en a moins de quatre) ; en attendant, il reste où il est, la patte tendue, jusqu'à 1,25 fois sa
portée. Au plat aussi, un pied que l'inclinaison du départ ou un virage éloigne un peu trop attend sa levée ainsi, sans
bouger (T-1130, T-1170). Au-delà, le corps s'en va vraiment (il culbute, il est emporté) : le pied se reprend sous la hanche.

**Son sol cassé.** Un pied posé relit le bloc qui le porte, même au repos : si ce bloc est cassé, le pied ne porte plus au
pas suivant, et le marcheur descend sur ce qu'il trouve en dessous, ou tombe (T-1204).

**Ses jambes touchent.** Un collider porté par le node où commence un segment, ou par un enfant de ce node hors de la
chaîne, suit la jambe : modelez-le le long de l'axe Y du segment. Il ne pèse rien de plus, et le pied ne porte que par
le moteur, pas par son collider.

**Ce qu'on voit.** Le moteur calcule la pose de chaque jambe, de la hanche au pied, et la donne au rendu de chaque
joueur : ne posez pas d'animation sur les nodes d'une chaîne.

**Le commander (schéma 18).** Sans rien d'autre, le conducteur mène le marcheur. `vehicle.legs.command` donne à une
**source** le soin de commander une grandeur, ce qui le fait marcher sans conducteur — un marcheur que mène une variable,
une horloge, un contrôleur — ou lui donne ce que le conducteur n'a pas : un pas de côté, une hauteur.

```json
"schema": 18,
"vehicle": {
  "legs": {
    "list": [ ... ], "gaits": [ ... ], "support": { ... },
    "command": {
      "forward": { "source": "var.avance" },
      "turn":    { "source": "vehicle.steer", "scale": 1.0 },
      "strafe":  { "source": "var.cote" },
      "height":  { "source": "var.hauteur" },
      "gait":    { "source": "var.allure" }
    }
  }
}
```

| `command.<grandeur>` | Ce qu'elle commande |
|---|---|
| `forward` | l'avance, de −1 à 1 : elle prend la place de l'accélérateur moins le frein du conducteur ; sans `forward`, c'est le conducteur qui avance |
| `turn` | le virage, de −1 à 1, positif à droite : il prend la place de la direction ; sans `turn`, c'est le conducteur qui tourne |
| `strafe` | le pas de côté, de −1 (gauche) à 1 (droite) |
| `height` | la hauteur du corps, de −1 à 1, sur `±height_range` autour de la hauteur de repos |
| `gait` | le **rang** de l'allure (0 la première de `gaits`) ; hors des allures, le moteur choisit |

Chaque lien est `{ "source", "scale", "offset" }` (valeur = source × `scale` + `offset`, bornée à [−1, 1]), comme pour la
commande d'un joint ou d'une surface mobile. Une variable lue doit être répliquée (`replicate` autre que `none`), et une
variable par siège se nomme avec son siège (`var.cote.pilote`) : le client qui prédit le marcheur doit calculer la même
commande. Une source qui ne se lit pas ou n'est pas finie garde la valeur du tick d'avant, et le journal le dit une fois.

Une source se lit dans l'état du début du tick : un marcheur commandé par `vehicle.throttle` part **un tick après** l'appui, et
`vehicle.steer` est la direction que le moteur a posée au tick d'avant (elle rampe), non la touche. Le monde prédit les lit de
la même façon, et le serveur et lui font alors le même pas (T-1133). Sans `command`, le conducteur commande directement le
marcheur, qui répond dans le tick.

**Régler.** D'autres clés de `vehicle.legs`, toutes facultatives :

| Clé | Ce que c'est |
|---|---|
| `attitude` | `level` (le défaut : l'équilibre tient le corps droit) ou `slope` (il suit la pente sous les pieds, jusqu'à 60 % de `balance.fall_angle`) |
| `get_up` | vrai : tombé et immobile depuis une seconde, le marcheur se relève de lui-même |
| `height_range` | la course de la hauteur, en mètres (0 : le corps ne monte ni ne descend) |
| `max_force` | ce qu'un pied exerce au plus, soutien et poussée, en newtons (0 : sans borne) ; réglable à l'instance, paramètre `legs.max_force` |
| `speed_scale` | facteur sur la vitesse que demande l'avance (1 par défaut) ; paramètre `legs.speed_scale` |
| `store`, `consumption` | l'énergie de la marche, ensemble : la réserve (`energy`) que la marche vide, et la courbe vitesse-charge → unités par heure. Vide, le marcheur se tient et n'avance plus ; la réserve revenue, il repart |

`balance.assist` et `balance.max_torque` règlent aussi l'équilibre d'un marcheur, à l'instance.

**Ce qu'on lit.** Les sources `leg.<patte>.on_ground` (le pied est posé : 1, ou 0) et `leg.<patte>.phase` (de 0 à 1 dans
le cycle), `legs.gait` (le rang de l'allure tenue, −1 sans) et `legs.speed` (la vitesse au sol, en m/s) alimentent une
piste procédurale, un son, un HUD ou une commande. Un passager les reçoit du serveur ; le client qui prédit le marcheur
les lit de son monde prédit. Côté code, `VehicleView.legs()` rend `LegsView` (allure par son nom, vitesse, et pour chaque
patte son appui, sa phase, la **cible** de son pas dans le monde — là où un pied en l'air va se poser, le pied lui-même s'il
est posé — et le **matériau du sol** sous elle, `surface`, vide en l'air ou sur un sol sans matériau).

**Les mener depuis le code.** Un `VehicleController` peut, pour un tick, **imposer un pied** —
`ControllerOutput.foot("av_g", point)`, en coordonnées du monde : le marcheur y pose ce pied-là, au lieu de le placer par
son allure, pour gravir une échelle ou danser — et **imposer une allure** — `ControllerOutput.gait("trot")`. Les deux
valent un tick ; le contrôleur les repose tant qu'il les veut. Un nom de patte ou d'allure que le véhicule n'a pas lève une
`IllegalArgumentException` qui cite ce qu'il a. Un mod enregistre un `LegListener` par
`ContentRegistrar.registerLegListener` : `footDown(assembly, patte, point, bloc, surface)` et `footUp(assembly, patte, point)`,
au serveur, à chaque changement d'appui — le pas d'un bruit, d'une poussière, d'une trace.

**La sauvegarde.** Le monde garde la marche avec le corps ([ADR-219](../../decisions/ADR-219.md) D8) : relu en plein trot,
le marcheur reprend ses pieds posés, son pas en cours, son allure et sa phase. Chaque pied cherche son sol au même endroit ;
si le bloc a disparu, il se repose ailleurs. Un marcheur relu ne reçoit aucune commande avant que son conducteur, une source ou
un contrôleur ne la redonne. Une sauvegarde d'avant le schéma 9 repart au repos, comme avant.

Les pattes et les allures se gardent **par leur nom** : réordonne-les librement. Pour en renommer une, monte la `revision` et
déclare une migration, sinon la patte repart de son repos et le journal le dit (`E-7012`) :

```json
"revision": 2,
"migrations": [
  { "from": 1, "rename": { "legs": { "av_g": "avant_gauche" }, "gaits": { "trot": "course" } } }
]
```

**Les voir.** `/axion debug legs on` (mode développeur) trace le pied de chaque patte en croix — vert s'il porte, orange
en l'air — et le polygone d'appui des pieds qui portent, cyan : c'est lui que le centre de masse doit garder au-dessus de
lui. Le polygone s'allume avec trois pieds ; avec deux, un trait.

**De loin.** Le client ne résout aucune patte : le moteur les a résolues, il lit leurs points. Ce que la distance baisse,
c'est le rythme auquel il recompose la pose des nodes des chaînes : à chaque image sous 32 blocs, au plus tous les quarts de
tick sous 64, toutes les demi-ticks sous 128, une fois par tick au-delà — le rythme du serveur, qui n'envoie pas plus. La
pose gardée est exactement celle que la recomposition aurait rendue ; rien n'est retiré, et le véhicule que le joueur prédit
est toujours recomposé à chaque image.

**Ce qu'il porte, ce qu'il tire, ce qu'il pousse.** Un marcheur compose avec le reste du moteur sans règle à part :

- *Des propulseurs* : un propulseur vertical qui dépasse son poids enlève le marcheur — tous les pieds quittent le sol —,
  et coupé, il retombe sur ses pattes, à sa hauteur, droit. C'est le saut assisté.
- *Des roues* : des roues libres sur le flanc d'un marcheur le laissent debout et marcher ; les deux soutiens s'ajoutent.
- *Une charge posée sur le dos* l'**affaisse** de `masse_charge · g / (masse_corps · support.stiffness)` : le soutien d'un pied
  est proportionnel à la masse du corps, pas à celle de ce qu'il porte. Pour tenir sa hauteur chargé, réglez `support.stiffness`
  plus haut, ou décrivez la charge dans la masse du corps.
- *Une remorque* attelée par une attache (`hitch`) suit le marcheur tant que ses pieds ont de quoi la tirer : la traction d'un
  pied ne dépasse pas `friction × charge portée`, un marcheur de 200 kg ne tire pas 400 kg sur un sol de frottement 0,5.
- *Un sol qui bouge* — un navire, un ascenseur, une plateforme que commande un joint (`joints[].command`) — emporte le
  marcheur : ses pieds sont ancrés dans le repère du sol et prennent sa vitesse, même endormi. Et le sol **recule** sous
  un marcheur qui marche s'il n'est pas tenu : la réaction des pieds lui est rendue, comme la poussée d'un pied sur un tapis
  roulant libre.
- *Un joueur debout sur son dos* est porté comme sur n'importe quelle assembly, et suit la marche.

**Ce qu'il coûte.** Mesuré au natif, en `release`, la machine seule, en millisecondes par pas fixe de 1/60 s (trois par tick de Minecraft), au pas,
sur une dalle de 120 m. À un marcheur, le quadrupède coûte 0,003 (0,001 pour la même boîte sans pattes), l'hexapode 0,003 et l'octopode
0,003 ; à huit marcheurs, 0,013, 0,014 et 0,016 ; à trente-deux, 0,048, 0,055 et 0,085 ; le bipède avec équilibre, 0,003, 0,011 et 0,041.
L'équilibre ne se voit pas dans la mesure. **Les colliders de pattes sont le poste cher** : deux capsules par patte multiplient le coût
par cinq à neuf (0,015, 0,102 et 0,428 pour le même quadrupède) ; ne les posez que sur les pattes qui doivent heurter quelque chose.
Au client, la distance fait le reste : sous 32 blocs la pose des pattes se recompose à chaque image, au-delà elle se rafraîchit à
quatre, deux, puis une fois par tick (64, 128 blocs) — rien n'est retiré, la pose est la même, calculée moins souvent. Une
recomposition (`merge`) coûte, mesurée en JMH, 356 ns à 2 pattes, 696 ns à 4, 1 054 ns à 6, 1 376 ns à 8 et 5 969 ns à 32 ; une pose
gardée, 89, 163, 237, 319 et 1 328 ns : un quadrupède près de la caméra, recomposé à chaque image à 60 images par seconde, coûte
environ 42 µs par seconde (60 × 696 ns, un calcul), et loin, environ 20 µs.

**Ensemble.** Roues, chenilles, rails et pattes s'acceptent ensemble sur un même véhicule ; une
definition qui n'en déclare aucun ne change pas.

## 6. Les freins

Les couples sont **par roue**, en N·m. Le frein « avant » s'applique aux roues devant le centre de masse.

| `brakes` | Défaut | Ce que c'est |
|---|---|---|
| `max_torque_front` | 3000 | frein au pied, roues avant |
| `max_torque_rear` | 1800 | frein au pied, roues arrière |
| `handbrake_torque` | 4000 | frein à main |
| `handbrake_wheels` | **toutes les roues** | celles que le frein à main serre |
| `abs.enabled` / `abs.slip_threshold` | faux / 0,15 | antiblocage |
| `stability_control.enabled` / `.yaw_tolerance` | faux / 0,15 rad/s | correction du lacet par un frein |

## 7. L'aérodynamique

| `aero` | Défaut | Ce que c'est |
|---|---|---|
| `drag_coefficient`, `frontal_area` | 0, 0 | traînée : `½ · 1,225 · Cd · S · v²` |
| `downforce_front`, `downforce_rear` | 0, 0 | appui par essieu : `½ · 1,225 · k · v²` (`k` s'entend comme un coefficient × surface) |
| `surfaces[]` | aucune | surfaces portantes : `node`, `area` (> 0), `cl`, `cd` ; la normale est le `+Y` du node. Au schéma 18, chaque surface est nommée et suit l'incidence, avec son profil et sa gouverne : voir [Faire voler un engin](voler.md) |

**Sa vitesse maximale** (schéma 16, [ADR-211](../../decisions/ADR-211.md)) : `"physics": { "max_speed": 680 }`, en m/s ;
sans elle, 300 m/s. Déclarez aussi ce qu'est votre engin, `"category": { "type": "air", "subtype": "jet" }` : des mots
libres (`land`, `air`, `water`, `space`, `car`, `plane`…) qui ne changent rien au moteur, mais où l'administrateur
d'un serveur règle la vitesse de tous les engins d'un type (`[vehicle_speeds]`, voir `CONFIGURATION.md`). Un mod peut
la forcer par `Assembly.forceMaxSpeed`, et le plafond de la dimension (680 m/s sans réglage) borne tout : voir
`PHYSICS.md`, « La vitesse maximale ».

**Voler très vite sur du terrain neuf.** Le terrain suit votre engin à la vitesse où Minecraft le génère, qui dépend de la machine :
sur notre mini PC de test, environ 40 chunks par seconde, soit assez pour 120 à 130 m/s sur terrain jamais visité (109 chunks par seconde
seraient nécessaires pour 350 m/s). Devant un chunk que le monde ne suit pas encore, le serveur retient l'engin (R-649, [ADR-212](../../decisions/ADR-212.md)) ; il repart
dès que le chunk suit. Pour un engin qui doit aller à Mach 1 (environ 340 m/s) ou plus, deux choix : **précharger** la zone survolée
(un couloir déjà généré tient : le moteur y a donné 3 à 5 passes vertes sur 5 à 350 m/s), ou **ralentir l'engin** : la definition n'a
qu'une `max_speed`, mais un mod peut la baisser en vol par `assembly.forceMaxSpeed("monmod:terrain", 120.0)` et la relâcher par
`releaseMaxSpeed("monmod:terrain")` (voir `PHYSICS.md`) ; c'est à lui de décider quand le terrain n'est pas prêt, AXION ne le fait pas à sa place. Pour le décider, `assembly.terrainAhead(horizon)` (ADR-233, CAP-130) dit
jusqu'où le terrain devant l'engin est prêt : la distance, en blocs le long de sa vitesse, jusqu'au bord du premier chunk que le monde ne suit pas
(complet, entités chargées : le test même de R-649), et si tout est prêt jusqu'à l'horizon demandé (de 0 à 1 024 blocs). Elle ne retient ni ne ralentit rien, et se lit
au serveur seulement. Elle regarde la place de l'engin et celle de son ensemble attaché, et dit « prêt » à l'arrêt ou sous 0,5 m/s, là où le serveur ne retient plus :

```java
// à chaque tick du serveur, pour un engin que ce mod mène : ralentir à mesure que le terrain manque
TerrainAhead devant = assembly.terrainAhead(400);
double vitesse = assembly.linearVelocity().horizontalDistance();
double freinage = vitesse * vitesse / (2 * 8.0);        // 8 m/s² de freinage : le choix du mod
if (!devant.ready() && devant.distance() < freinage + 30) {
    assembly.forceMaxSpeed("monmod:terrain", Math.max(10.0, Math.sqrt(2 * 8.0 * Math.max(0, devant.distance() - 30))));
} else {
    assembly.releaseMaxSpeed("monmod:terrain");
}
```

La loi de freinage est celle du mod ; R-649 reste le filet si le chunk tarde plus que prévu. Un serveur plus puissant génère plus vite ; ce n'est pas mesuré.

Quand le serveur retient quand même l'engin, le conducteur lit un message discret. Un tableau de bord le montre à sa façon par la source `vehicle.held`
(schéma 19 : 1 tant qu'il est retenu, 0 sinon), et un mod par `assembly.heldByTerrain()`, au serveur comme chez un client ([ADR-240](../../decisions/ADR-240.md) D10).

## 8. Les sièges, les commandes, les variables

| `seats[]` | Sans déclaration | Ce que c'est |
|---|---|---|
| `name` | obligatoire | nom du siège |
| `node` | obligatoire | où l'occupant est posé |
| `role` | — | `driver` (au plus un) ou `passenger` |
| `exit_offsets` | — | positions de sortie essayées, dans le repère du siège |
| `controls` | — | parmi `throttle`, `brake`, `steer`, `clutch`, `handbrake`, `gear`, et au schéma 14 `pitch`, `roll`, `yaw` : ce qu'un siège ne nomme pas est ignoré |
| `bindings` | — | jusqu'à 16 commandes liées à des variables (8 avant le schéma 14) |
| `axes` | — | jusqu'à 16 [axes de pilotage](#les-axes-de-pilotage) (schéma 14) |
| `look` | faux | vrai : le [regard de l'occupant](#le-regard-et-la-souris) est envoyé (schéma 14) |
| `exit_when` | — | `{ variable, min?, max?, message? }` : la [descente voulue](plateaux.md#une-cabine-quon-habite) n'est acceptée que si la variable de l'assembly est dans ces bornes (schéma 18) |
| `buttons` | — | les nodes que l'occupant [actionne sans se lever](plateaux.md#une-cabine-quon-habite), 32 au plus, noms uniques ; chacun porte une `interaction` ou un siège. Présente, même vide, la liste est tout ce qu'il actionne de cette assembly ; absente, rien ne change (schéma 18) |
| `occupant` | assis, échelle 1 | [pose, échelle, œil](occupants.md) |

Une **liaison** : `command` (de 1 à 16 au schéma 14, de 1 à 8 avant ; unique par siège), `label` (clé de traduction), `variable`, et `mode`
(`toggle`, `hold`, `press`, `cycle`) ; `values` pour choisir les valeurs (au moins deux pour `cycle`).

Une **variable** (`variables`, 64 au plus) : `type` (`bool`, `int`, `float`), `default`, `min`, `max`, `persist` (faux),
`replicate` (`all`, `driver`, `none` ; défaut `all`), `write` (`driver`, `seat`, `none` ; défaut `driver`), `scope`
(`assembly` ; `seat` à partir du schéma 7). La variable d'un démarreur est un booléen de l'assembly, sans `persist`.

### Les axes de pilotage

Au **schéma 14**, un siège déclare des `axes` : des leviers dont la position reste, revient ou retombe, au lieu de valoir
ce que la touche vaut à l'instant. Une manette des gaz, un treuil, un volet ([ADR-208](../../decisions/ADR-208.md)).

```json
"seats": [
  { "name": "conducteur", "node": "siege_conducteur", "role": "driver",
    "controls": ["steer", "brake", "handbrake"],
    "axes": [
      { "name": "gaz", "target": "throttle", "mode": "progressive", "rate": 0.5,
        "detents": [0.5, 1.0], "up": 3, "down": 4 }
    ] }
]
```

| `axes[]` | Sans déclaration | Ce que c'est |
|---|---|---|
| `name` | obligatoire | unique dans la definition ; `input.<nom>` le lit |
| `label` | le nom | la **clé de traduction** qui le nomme au siège, à écrire dans `assets/<ns>/lang/` |
| `target` **ou** `variable` | l'un des deux | une entrée du véhicule (`throttle`, `brake`, `steer`, `clutch`, `handbrake`, `pitch`, `roll`, `yaw`), ou une variable `float` que ce siège peut écrire |
| `mode` | obligatoire | `direct` : la borne tant que la commande est tenue, le neutre sinon ; `progressive` : avance et **reste** ; `return` : avance, puis revient au neutre ; `trim` (schéma 18) : [une compensation](#la-compensation-trim) |
| `up`, `down` | au moins l'une, sauf avec `source` | la commande (1 à 16) qui fait monter, celle qui fait descendre |
| `source`, `sensitivity` | — | `mouse_x` ou `mouse_y` : l'axe se mène [à la souris](#le-regard-et-la-souris) |
| `min`, `max` | `[0, 1]` ; `[-1, 1]` pour `steer`, `pitch`, `roll`, `yaw` ; les bornes de la variable | dans `[-1, 1]` |
| `neutral` | 0, ramené dans les bornes | la position au repos |
| `rate` | obligatoire sauf `direct` et `source` | unités par seconde |
| `return_rate` | obligatoire pour `return` | vitesse du retour au neutre |
| `reset` | — | pour `trim` seul : la commande qui le ramène au neutre d'un coup |
| `detents` | aucun | crans, pour `progressive` et `trim` : la commande tenue s'y arrête, il faut la relâcher et la reprendre |

- **Une commande ne sert qu'une fois par siège**, liaison ou axe. Une entrée menée par un axe ne se met pas aussi dans
  `controls`, sauf celle qu'un axe `trim` compense.
- **La position est une variable.** Avec `target`, le moteur ajoute une variable du nom de l'axe : `/axion variables` la
  montre, l'API la lit et la pose (`assembly.variables()`), `var.<nom>` et `input.<nom>` la lisent. Elle est
  sauvegardée, sauf pour un axe `direct`. Elle compte dans les 64 variables. Avec `variable`, la variable menée est la
  position ; deux axes ne la partagent que s'ils sont tous deux `progressive`.
- **Un pas par entrée reçue** (1/20 s), celles rattrapées après un retard comprises. Siège quitté ou muet : un axe
  `progressive` reste, `return` revient, `direct` retombe. Sans conducteur, le véhicule ne reçoit aucune entrée (frein de
  stationnement), même levier de gaz en avant : la position est gardée pour le prochain conducteur, et une source qui lit
  `input.<nom>` continue de la voir.
- Un axe `direct` ou `return` ramène sa variable au neutre même si l'API ou une autre commande l'a posée ailleurs.
- Les axes d'un passager qui visent une entrée du véhicule sont lisibles mais sans effet sur lui, comme ses `controls`.

Les axes se pilotent avec les touches des commandes ([la table des touches](#comment-le-joueur-conduit)), ou à la [manette](#la-manette-et-le-manche).
En prenant le siège, le joueur lit la touche qui monte et celle qui descend de chaque axe, avec son libellé
(`G / H : Manette des gaz`) ou, sans `label`, son nom. Pour inverser un axe chez lui, il échange ces deux touches dans les options ; pour l'inverser chez tout
le monde, la definition échange `up` et `down`.

**Le client du conducteur les prédit** : la position avance chez lui au moment où l'entrée part, d'un pas par entrée comme
au serveur, et le contrôle qu'elle mène entre aussitôt dans la conduite prédite ; une correction la rejoue depuis l'état
du serveur. Une variable par siège ne se prédit pas, et les axes d'un passager non plus : ils suivent le serveur.

### La compensation (`trim`)

Un avion chargé de l'arrière demande de tenir le manche poussé tout le vol. Un axe `trim` (schéma 18,
[ADR-223](../../decisions/ADR-223.md)) déplace le neutre d'une commande : sa position **s'ajoute** à l'entrée au lieu de
la remplacer.

```json
"controls": ["roll"],
"axes": [
  { "name": "manche", "target": "pitch", "mode": "return", "rate": 3, "return_rate": 5, "up": 1, "down": 2 },
  { "name": "trim_tangage", "target": "pitch", "mode": "trim", "rate": 0.1, "min": -0.4, "max": 0.4,
    "up": 9, "down": 10, "reset": 11, "label": "monmod.axe.trim_tangage" },
  { "name": "trim_roulis", "target": "roll", "mode": "trim", "rate": 0.1, "up": 12, "down": 13 }
]
```

- `target` est `steer`, `pitch`, `roll` ou `yaw`, que le siège mène déjà par `controls` ou par un autre axe : sinon le
  chargement le refuse. Une compensation par entrée. La somme reste dans `[-1, 1]`.
- Elle avance tant que sa commande est tenue, puis **reste** : siège quitté, monde rechargé. `reset` la ramène au neutre.
- Le joueur lit sa valeur dans la barre d'action chaque fois qu'elle bouge (`Trim de tangage : +12 %`) ; pour l'avoir
  sous les yeux, une jauge du tableau de bord sur `input.trim_tangage`.

### La manette et le manche

Une touche vaut tout ou rien ; un manche dose. Le client lit la manette ou le manche branché sur l'ordinateur du joueur
assis, sans rien à déclarer dans la definition :

- **Une entrée de `controls`** vaut la position du manche ; une touche tenue passe avant lui.
- **Un axe à `target`** le suit en proportion : `direct` est à la position du manche ; `return` y va à sa vitesse `rate`
  et la tient ; `progressive` avance à la fraction de `rate` que le manche demande. Une commande tenue passe avant.
- **Un axe à `variable`** et les liaisons se mènent par les **boutons**, chacun une commande.

Les réglages sont ceux du joueur, dans la section `[input]` d'`axion-client.toml` ([CONFIGURATION](../CONFIGURATION.md)) :
la source de chaque entrée, inversée par un `-` ; la zone morte ; la courbe ; la commande de chaque bouton. Sans rien
toucher :

| Manette | Ce qu'elle mène |
|---|---|
| Gâchette droite / gauche | accélérateur / frein |
| Manche gauche, à l'horizontale | direction et lacet |
| Manche droit | tangage (tiré : nez en haut) et roulis |
| `A`, `B`, `X`, `Y` | commandes 1 à 4 |
| Boutons d'épaule gauche, droit | commandes 5, 6 |
| Retour, départ | commandes 7, 8 |
| Croix : haut, bas, gauche, droite | commandes 9 à 12 |
| Manche gauche, droit enfoncé | commandes 13, 14 |

Un périphérique que GLFW ne connaît pas comme manette — un manche, un palonnier — se règle par le rang de ses axes :
`axis_0` à `axis_7`. Sur l'accélérateur ou le frein, un tel axe donne toute sa course d'un bout à l'autre. Un seul
périphérique se lit à la fois (`input.device_rank`), fenêtre au premier plan et sans écran ouvert.

### Le regard et la souris

Au **schéma 14** ([ADR-208](../../decisions/ADR-208.md) D4), une tourelle, un projecteur ou un bras suivent ce que
l'occupant regarde, ou se mènent à la souris.

```json
"seats": [
  { "name": "tireur", "node": "siege", "role": "driver", "look": true,
    "axes": [ { "name": "hausse", "variable": "canon", "mode": "progressive",
                "source": "mouse_y", "sensitivity": 0.01 } ] }
],
"procedural": [
  { "node": "tourelle", "channel": "rotation", "axis": "y", "source": "seat.tireur.look_yaw", "scale": -1.0 }
]
```

- **`"look": true`** sur un siège : `seat.<n>.look_yaw` et `seat.<n>.look_pitch` disent où regarde son occupant, **dans le
  repère du siège**, en radians ; lacet positif à droite, tangage positif vers le haut. Une rotation autour de `y` qui
  suit le lacet prend `scale: -1`. Siège libre ou muet : 0. Sans `look`, la source est refusée. L'API le lit par
  `assembly.look("tireur")`.
- **`source`** sur un axe (`mouse_x` : gauche-droite, `mouse_y` : haut-bas) : la souris le mène à la place de `up` et
  `down`. `sensitivity`, dans `[-1, 1]`, dit combien la position bouge par degré de vue ; négative, elle inverse le sens.
  `mode` : `progressive` (la position reste) ou `return` (elle revient quand la souris ne bouge plus) ; pas de `rate`. Un
  axe par direction et par siège.
- **La caméra ne tourne pas** tant qu'un axe tient la souris. La touche **« regard libre »** (celle de ton mod : Alt gauche dans l'addon témoin)
  rend la souris à la caméra, le levier gardant sa position ; un écran ouvert aussi.
- Le conducteur les prédit comme ses autres axes. Ni le regard ni la souris ne réveillent un véhicule.
- Si la souris ne monte plus la vue d'un siège, c'est qu'on s'y est assis en regardant le ciel ou le sol : relever la vue
  au regard libre.

### Piloter à la souris

Au **schéma 18** ([ADR-230](../../decisions/ADR-230.md)), tu choisis, siège par siège, ce que fait la souris du conducteur :

| Mode | La souris | Ce que le siège déclare |
|---|---|---|
| `aim`, souris libre | montre **où aller** : le véhicule s'y tourne de lui-même | `mouse.aim` |
| `stick`, souris dans un cercle | déplace un curseur dans un cercle au milieu de l'écran : son écart au centre est **la position du manche** | `mouse.stick` |
| `keys`, clavier | tourne la caméra ; les touches conduisent | rien de plus |

Sans `mouse`, un siège reste ce qu'il était. Un avion qui propose les trois :

```json
{ "name": "pilote", "node": "siege", "role": "driver", "controls": ["throttle", "brake", "pitch", "roll", "yaw"],
  "mouse": {
    "aim": {
      "pitch": { "gain": 0.06, "damping": 0.021 },
      "roll": { "gain": 0.05, "damping": 0.015, "max_bank": 45, "bank_gain": 1.5 },
      "yaw": { "gain": 0.04, "damping": 0.02, "limit": 0.5 },
      "min_speed": 10
    },
    "stick": { "x": "roll", "y": "pitch" },
    "modes": ["aim", "stick", "keys"]
  } }
```

| `mouse` | Sans déclaration | Ce que c'est |
|---|---|---|
| `aim` | pas de souris libre | ses réglages, ci-dessous |
| `stick` | pas de cercle | ses réglages, ci-dessous |
| `modes` | ceux qui sont réglés, `aim` d'abord | ce que le joueur peut choisir, le premier à la montée ; un seul : tu l'imposes |
| `reticle` | `true` | `false` : AXION ne dessine ni repères ni cercle, ton mod les dessine |

**Le joueur** change de mode avec la touche « mode de la souris » de ton mod (`Z` dans l'addon témoin) ; son choix est gardé jusqu'à ce qu'il quitte le jeu. Une touche tenue passe avant la
manette, qui passe avant la souris : il fait un tonneau à la touche, et la souris reprend l'engin quand il la lâche. Le
regard libre (Alt gauche dans l'addon témoin) rend la souris à la caméra sans rien changer au pilotage. La souris mène `pitch`, `roll`, `yaw` et `steer`, que le
siège doit mener lui-même, par `controls` ou par un axe `direct` ou `return`. Un siège qui a `mouse` n'a pas d'axe à
[`source`](#le-regard-et-la-souris) : la souris ne se prend pas deux fois.

#### La souris libre (`aim`)

Un cercle montre où le joueur vise, une croix où l'engin pointe. L'horizon reste droit, même sur une vue `attached`.

| `aim` | Sans déclaration | Ce que c'est |
|---|---|---|
| `pitch`, `yaw`, `roll`, `steer` | elle ne mène pas cette commande | une boucle |
| `min_speed` | 0 | la vitesse, en m/s, sous laquelle elle ne commande rien |
| `pointer` | le corps du véhicule | le node dont l'avant (`-Z`) est montré par la croix : un canon porté par un joint |

| Une boucle | Sans déclaration | Ce que c'est |
|---|---|---|
| `gain` | obligatoire | la commande par degré d'écart : à 0,05, elle est à fond à 20° |
| `damping` | 0 | la commande retirée par degré par seconde de rotation : ce qui empêche de dépasser |
| `max_rate` | aucune | la vitesse de rotation à ne pas dépasser, en degrés par seconde ; demande `damping` |
| `limit` | 1 | la plus grande commande |
| `max_bank` (`roll`) | obligatoire | l'inclinaison demandée au plus, en degrés, jusqu'à 90 ; un engin vif la dépasse un peu dans un demi-tour |
| `bank_gain` (`roll`) | 1 | les degrés d'inclinaison par degré d'écart de côté |
| `reverse` (`steer`) | `invert` | en marche arrière, `invert` braque à l'envers (des roues, des chenilles en `clutch_brake`) ; `keep` non (des chenilles en `differential`) |

**Régler les gains.** Commence par `gain` seul, assez pour que l'engin tourne franchement. S'il dépasse et bat autour de la
visée, monte `damping` jusqu'à ce qu'il s'arrête net : le tiers du `gain` est un bon départ. Un engin lourd demande plus de
`damping`. Un petit écart qui reste vient d'un effort constant (un avion qu'il faut tenir cabré) : un axe
[`trim`](#la-compensation-trim) le reprend.

- **Une voiture ou un char** : `"aim": { "steer": { "gain": 0.05, "damping": 0.01 } }`. L'engin prend le cap visé quand il
  avance ; il ne tourne pas sur place, sauf des chenilles à `pivot`.
- **Une tourelle, une pelleteuse** : `"look": true` au siège et `"aim": {}`, sans boucle. La visée reste fixe dans le monde
  quand le châssis tourne, et la tourelle lit `seat.<n>.look_yaw` et `seat.<n>.look_pitch` par la `command` de ses
  [moteurs de joint](../PHYSICS.md). C'est aussi ce que fait un siège de tireur : un passager ne conduit pas.

Limites : la visée ne passe pas la verticale (une boucle se fait à la touche) et ne calcule pas de correction de tir.

#### La souris dans un cercle (`stick`)

La caméra ne tourne pas. Le cercle, son centre et le curseur sont dessinés au milieu de l'écran ; la touche de recentrage de ton mod (`V` dans l'addon témoin) recentre le curseur.

| `stick` | Sans déclaration | Ce que c'est |
|---|---|---|
| `x`, `y` | au moins l'un | ce que mènent l'écart horizontal (à droite : positif) et l'écart vertical (en haut : positif) : `pitch`, `yaw`, `roll` ou `steer` |
| `sensitivity` | 0.025 | la part du rayon parcourue par degré dont la souris aurait tourné la vue |
| `return_rate` | le curseur **reste** où on le laisse | il revient au centre, à cette part du rayon par seconde |

Le curseur ne sort pas du cercle : au bord, la commande est à fond ; en diagonale, chacune vaut 0,71, comme sur un manche rond.
Un volant se déclare `"stick": { "x": "steer", "return_rate": 1 }`.

Le joueur règle son confort dans `[input]` d'`axion-client.toml` ([CONFIGURATION](../CONFIGURATION.md)) : `stick_radius`, la
taille du cercle à l'écran (elle ne change pas la course) ; `stick_deadzone` ; `stick_sensitivity`, qui multiplie la tienne ;
`stick_invert`, le haut et le bas échangés.

Aucun des deux modes ne mène les gaz, ni ne donne plus qu'un manche : le serveur borne la souris pareil.

### Un exemple complet : le poste de manœuvre

`axion:example/control_post` réunit les deux : un siège, devant à sa droite un levier à cinq crans, devant à gauche une
charge qui monte sur un mât avec le levier, et plus loin une tourelle qui suit le regard. Ses fichiers sont dans le JAR et dans le dépôt
(`content/examples/axion/`) ; `tools/assets/exemple_poste.py` écrit son modèle. Pour l'essayer : `examples = true` dans
`[content]` de `axion-common.toml`, puis `/axion spawn axion:example/control_post ^ ^1 ^4`, un clic droit sur le socle
(le siège regarde vers le nord), `G` pour monter le levier, `H` pour le descendre. Les mêmes axes mènent des moteurs de
joint dans `axion:example/excavator` (flèche, balancier, godet) et `axion:example/ferris_wheel` (la vitesse d'une roue) :
voir [leurs exemples](../PHYSICS.md#trois-exemples-livres-pelleteuse-grande-roue-convoyeur).

**Le modèle** (GLB, avant en `-Z`). Une piste tourne autour de **l'origine** de son node : le pivot se place dans le
modèle, pas dans la definition.

| Node | Origine | Contenu |
|---|---|---|
| `poste` (racine) | au sol, au centre | le socle, le bâti, le siège ; ses colliders `auto_box` en enfants |
| `siege` (vide) | sur l'assise | où l'occupant est posé |
| `levier` | son pivot | la tige et le pommeau, au-dessus |
| `charge` | sa position basse | le bloc qui monte |
| `tourelle` | sur son axe vertical | la tête ; l'enfant `canon` |
| `canon` | à sa culasse | le tube vers `-Z` ; l'enfant `lampe` |

**La definition** :

```json
{
  "schema": 14,
  "asset": "axion:models/example/control_post.glb",
  "kind": "rigid_object",
  "physics": { "mass": 400.0, "center_of_mass": [0.0, 0.15, 0.0], "collision_group": "assembly",
               "collides_with": ["world", "assembly", "entity_proxy", "debris"] },
  "bodies": [ { "name": "poste", "root_node": "poste" } ],
  "variables": { "levage": { "type": "float", "min": 0, "max": 1, "persist": true, "write": "seat" } },
  "seats": [
    { "name": "operateur", "node": "siege", "look": true,
      "exit_offsets": [[-1.9, 0.0, 0.6], [1.9, 0.0, 0.6]],
      "axes": [ { "name": "levier", "variable": "levage", "mode": "progressive", "rate": 0.5,
                  "detents": [0.0, 0.25, 0.5, 0.75, 1.0], "up": 1, "down": 2,
                  "label": "axion.example.control_post.levier" } ] }
  ],
  "interaction": [ { "node": "poste", "action": "sit", "seat": "operateur" } ],
  "procedural": [
    { "node": "levier", "channel": "rotation", "axis": "x", "source": "var.levage", "map": [[0.0, 0.7], [1.0, -0.7]] },
    { "node": "charge", "channel": "translation", "axis": "y", "source": "var.levage", "scale": 1.1 },
    { "node": "lampe", "channel": "emissive", "source": "var.levage" },
    { "node": "tourelle", "channel": "rotation", "axis": "y", "source": "seat.operateur.look_yaw", "scale": -1.0 },
    { "node": "canon", "channel": "rotation", "axis": "x", "source": "seat.operateur.look_pitch",
      "clamp": [-0.45, 0.8] }
  ],
  "dashboard": { "default": false, "seats": ["operateur"],
                 "gauges": [ { "name": "levage", "kind": "bar", "source": "var.levage", "min": 0, "max": 1,
                               "label": "axion.example.control_post.levier", "anchor": "bottom_left" } ] }
}
```

Ce qu'il faut en retenir :

- Le levier **mène une variable** : sa position est la variable, que la charge, la lampe et la jauge lisent. Pour une
  manette des gaz, remplace `"variable": "levage"` par `"target": "throttle"` : le moteur crée la variable.
- `detents` contient aussi les bornes : relâcher et reprendre la commande fait passer d'un cran au suivant.
- La tourelle ne passe par aucun axe : sa piste lit le regard. Pour la mener à la souris et la laisser où on l'a mise,
  donne au siège un axe `"source": "mouse_x"` sur une variable et fais lire cette variable à la piste.
- Le siège n'est pas `driver` : un siège conducteur affiche le tableau de bord du véhicule (vitesse, rapport, régime),
  qui n'a rien à dire ici. `dashboard` nomme alors le siège qui voit la jauge et coupe le tableau par défaut.
- La clé `axion.example.control_post.levier` se traduit dans `assets/<ns>/lang/fr_fr.json` et `en_us.json`.
- Ce poste n'est pas un véhicule : rien ne s'y prédit, le levier et la charge bougent chez l'opérateur quand le serveur
  les a avancés. La tourelle, elle, suit son regard dès l'image.

### Tangage, roulis, lacet

Au **schéma 14**, l'entrée du véhicule porte aussi `pitch`, `roll` et `yaw`, chacun dans `[-1, 1]`
([ADR-208](../../decisions/ADR-208.md) D3). Un siège les déclare dans `controls`, ou un axe les mène (`"target": "pitch"`).
Le moteur **ne les exécute pas de lui-même** : ils réveillent le véhicule et le gardent éveillé tant qu'ils ne sont pas
nuls, et se lisent par `vehicle.pitch`, `vehicle.roll`, `vehicle.yaw` — ce que le conducteur commande, à ne pas confondre
avec `body.pitch`, l'attitude du corps. Un propulseur s'y branche par sa `command` :

```json
"seats": [
  { "name": "pilote", "node": "siege", "role": "driver", "controls": ["throttle"],
    "axes": [ { "name": "palonnier", "target": "yaw", "mode": "return", "rate": 2, "return_rate": 4,
                "up": 9, "down": 10 } ] }
],
"propulsion": { "thrusters": [
  { "name": "lacet_avant", "node": "nez", "drive": "direct", "axis": [1, 0, 0], "max_thrust": 800,
    "reverse": 1.0, "command": "vehicle.yaw" } ] }
```

Un siège qui les déclare dans `controls` se pilote aux touches du pavé numérique (voir ci-dessous). Le signe suit
l'attitude du corps : tangage **positif nez en haut**, roulis **positif côté droit vers le bas** ; le lacet est **positif
vers la droite**, comme la direction. Le moteur ne les exécutant pas, c'est la definition qui décide de leur effet. Un mod
les pose par `DriverInput` (neuf valeurs ; le constructeur à six valeurs les laisse nuls).

### Comment le joueur conduit

AXION ne fournit **aucune touche** : sans mod, un siège ne reçoit que celles du jeu.

| Commande | Touche |
|---|---|
| Accélérer / freiner / braquer | les touches de déplacement |
| Frein à main | saut |
| Descendre | s'accroupir |

Le reste — les commandes 1 à 16, le rapport supérieur et inférieur d'une boîte manuelle, le tangage, le roulis et le lacet,
le regard libre, le mode et le recentrage de la souris — vient des touches **de ton mod**, qu'il rapporte au moteur par un
fournisseur d'entrées : voir [Les entrées : tes touches](entrees.md). L'addon témoin en livre un jeu complet, avec les touches
que le moteur donnait avant ; les définitions d'exemple de ce guide s'y conduisent :

| Commande | Touche de l'addon témoin |
|---|---|
| Rapport supérieur / inférieur (boîte manuelle) | `R` / `F` |
| Commandes 1 à 8 | `G`, `H`, `J`, `K`, `Y`, `U`, `B`, `N` |
| Commandes 9 et 10 | page précédente, page suivante |
| Commandes 11 et 12 | début, fin |
| Commandes 13 et 14 | insertion, suppression |
| Commandes 15 et 16 | `O`, `I` |
| Tangage nez en haut / nez en bas | pavé numérique `2` / `8` |
| Roulis à gauche / à droite | pavé numérique `4` / `6` |
| Lacet à gauche / à droite | pavé numérique `7` / `9` |
| Regard libre (siège à la souris) | Alt gauche |
| [Souris qui pilote](#piloter-a-la-souris) : changer de mode / recentrer le curseur | `Z` / `V` |

Toutes sont réassignables (catégorie de l'addon dans les contrôles) ; aucune ne prend une touche du jeu de base. Quand il
prend un siège, le joueur lit une fois `touche : libellé` pour chaque liaison, puis `touche / touche : libellé` (ou le nom)
pour chaque axe. Le nom de la touche est celui que dit le fournisseur du mod ; sans nom, la ligne écrit le numéro de la
commande.

### Monter à bord

Un clic droit assoit le joueur quand le collider qu'il vise est porté par le node du siège, par l'un de ses
descendants, ou par un node (ou l'un de ses ancêtres) qui a une interaction `sit`. Le siège `siege_conducteur` du
buggy n'a pas de collider : c'est pourquoi la definition ci-dessus pose l'interaction sur `chassis`, dont le collider
`chassis_collider` est un descendant. Sans clic possible, la commande `/ride` fait monter aussi :

```text
/ride @s mount @e[type=axion:assembly,sort=nearest,limit=1]
```

Limite connue : le capot des buggys d'exemple n'est pas cliquable. Fermé, son collider est tout entier dans celui du
châssis (`chassis_collider`) : un clic dessus touche le châssis et assoit le joueur.

## 9. Animer les roues et le volant

Le moteur ne tourne aucune node de lui-même : les pistes `procedural` le font, au client.

| Effet | `channel` | `axis` | `source` | `scale` |
|---|---|---|---|---|
| Suspension | `translation` | `y` | `wheel.<roue>.compression` | `max_travel` |
| Braquage | `rotation` | `y` | `wheel.<roue>.steer_angle` | `-1` |
| Rotation de la roue | `rotation` | `x` | `wheel.<roue>.spin_angle` | `-1` |
| Roue escamotable | `rotation` ou `translation` de la jambe | selon le modèle | `wheel.<roue>.retraction` | `angle` ou `offset` |
| Volant | `rotation` | selon le modèle | `vehicle.steer` | de ton choix |

`compression` vaut 0 à la pose du modèle. Déclare le braquage **avant** la rotation : chaque piste tourne dans le
repère de la précédente. Les `scale` négatifs sont ceux d'un modèle dont l'avant est en `-Z` : avec `scale` positif,
la roue tournerait à l'envers.

Les exemples du dépôt montrent les trois pistes sur chaque roue qu'ils animent : le buggy et ses trois variantes de
l'addon témoin (compression, puis braquage des roues avant, puis rotation), et la moto (sa fourche braque, ses deux roues
suivent la suspension). `VehiculesDuDepotTest` l'exige de tout exemple, et en dessine la pose : braquées à droite, les
roues avant tournent leur avant vers la droite et gardent l'essieu horizontal ; à mi-course, chaque roue monte de la
moitié de son `max_travel`.

!!! tip "Juger le sens d'une roue"
    Une roue de révolution (un cylindre lisse) ne montre pas son sens : tournée dans un sens ou dans l'autre, elle se
    dessine pareil. Peins un repère sur la roue de ton modèle, une barre du moyeu à la bande de roulement par exemple.
    Les buggys d'exemple en portent un, une barre claire sur la face extérieure de chaque roue ;
    `./gradlew runFilmBuggys` filme `axion:example/buggy` en roulant : le repère doit tourner dans le sens des aiguilles
    d'une montre, vu du côté droit du véhicule.

Autres sources utiles : `vehicle.speed`, `engine.rpm`, `engine.running`, `transmission.gear`, `var.<nom>`, `input.<axe>`,
`seat.<n>.occupied`, `seat.<n>.look_yaw` et `look_pitch`. Les canaux `visibility`, `emissive` et `color` règlent l'apparence.

### Lire l'attitude, les corps et les joints

Au schéma 12, une piste, une jauge ou un contrôleur lisent l'état des corps et des joints ([ADR-204](../../decisions/ADR-204.md)
D5) :

| Source | Valeur |
|---|---|
| `body.yaw`, `body.pitch`, `body.roll` | attitude du corps racine, en radians : lacet positif en tournant vers l'ouest, tangage **positif nez en haut**, roulis **positif quand le côté droit descend** |
| `body.linear_speed`, `body.angular_speed`, `body.vertical_speed` | vitesses (m/s, rad/s), la verticale positive vers le haut |
| `body.altitude` | hauteur de l'origine du corps racine, en blocs |
| `body.on_ground`, `body.in_fluid` | 1 si un corps touche le sol (ou si une roue porte), ou trempe dans un fluide |
| `body.immersion` | part immergée du corps racine, de 0 à 1 |
| `body.<corps>.<champ>` | les mêmes champs pour un corps nommé de `bodies` |
| `body.airspeed` | schéma 15 : vitesse relative à l'air, vent compris (m/s) — l'anémomètre |
| `body.angle_of_attack`, `body.sideslip` | schéma 15 : incidence, **positive quand l'air vient de dessous** (nez au-dessus de la trajectoire), et dérapage, **positif quand le corps glisse vers sa droite** (rad) |
| `env.wind_x`, `env.wind_y`, `env.wind_z`, `env.wind_speed` | schéma 15 : le vent au corps racine, rafales et zones d'un mod comprises, et sa vitesse (m/s) ; `view.environment()` donne tout l'environnement au véhicule |
| `env.air_density`, `env.air_temperature` | schéma 15 : masse volumique de l'air à l'altitude du corps racine (kg/m³) et sa température (K) ; voir [l'environnement d'une dimension](../PHYSICS.md#lenvironnement-dune-dimension) |
| `joint.<nom>.position`, `.velocity` | angle d'une charnière depuis la pose du modèle (rad), déplacement d'une glissière ou longueur d'une corde (blocs), et leur vitesse |
| `joint.<nom>.force`, `.torque`, `.jammed`, `.broken` | ce que le joint transmet (N, N·m), grippé, rompu |
| `joint.<nom>.command` | schéma 18 : la cible qu'applique un servo, la vitesse qu'applique un [moteur de joint commandé](../PHYSICS.md#moteurs-commandes) ; sans moteur commandé, ou rompu, pas de valeur |
| `track.<nom>.speed`, `.travel`, `.on_ground`, `.slip`, `.slip_lateral`, `.load` | schéma 18 : une [chenille](#les-chenilles) — la vitesse de sa bande (m/s), son chemin (blocs), le contact, ses glissements, sa charge (N) |
| `road_wheel.<node>.compression` | schéma 18 : la compression d'un galet de chenille, de −1 à 1 |
| `surface.<nom>.speed`, `.travel` | schéma 18 : la vitesse commandée d'une [surface mobile](../PHYSICS.md#surfaces-mobiles) (blocs/s, signée) et la distance qu'elle a parcourue (blocs) |

Un horizon artificiel, par exemple : une piste `rotation` autour de `z` lue sur `body.roll`, une `translation` en `y`
lue sur `body.pitch`. Un contrôleur lit les mêmes valeurs typées par `view.body()` ou `view.body("bras")` (une
`BodyView` : attitude, vitesses dans le monde et dans le repère du corps, altitude, contact, immersion).

Un contrôleur qui les lit peut aussi **pousser et tourner un corps nommé** : `sortie.force("bras", …)` et
`sortie.torque("bras", …)`, dans le repère du corps ou du monde, prédits chez le conducteur — un bras tenu à
l'horizontale, une gouverne, une tuyère orientable. Voir [Régler](regler.fr.md) ; `/axion debug forces on` les dessine.

Les autres joueurs voient ces valeurs bouger : le serveur leur envoie le contact, l'immersion et l'état des joints que tes
pistes, tes portes et tes jauges lisent, et rien d'autre. `/axion sources <cible> [préfixe]` liste chaque source de
l'assembly visée et sa valeur au serveur : `/axion sources @e[type=axion:assembly,limit=1,sort=nearest] body.`.

## 10. Le mettre en jeu

1. Vérifie sans lancer le jeu : `./gradlew checkAxionContent` ([tester](tester.md)).
2. Lance `./gradlew runClient` et ouvre un monde en créatif.
3. Prends ton véhicule dans l'onglet créatif **Véhicules AXION** et fais un clic droit sur le sol.
4. Monte, mets le contact (`G`), roule.

`/axion spawn <ton_modid>:mon_buggy ^ ^1 ^3` le pose aussi (niveau opérateur 2).

### L'objet et l'onglet créatif

Chaque véhicule chargé apparaît dans l'onglet « Véhicules AXION », sans rien écrire : AXION n'a qu'un objet,
`axion:vehicle`, qui porte l'identifiant de la definition. `/give @p axion:vehicle{"axion:def":"<ton_modid>:mon_buggy"}`
le donne.

Au **schéma 13**, une section facultative dit son nom et son icône :

```json
"item": { "name": "vehicle.mon_modid.mon_buggy", "icon": "mon_modid:mon_buggy" }
```

| Clé | Ce qu'elle fait | Sans elle |
|---|---|---|
| `name` | la **clé de traduction** du nom, à écrire dans `assets/<ns>/lang/` (pas un texte) | la clé est `axion.vehicle.<ns>.<chemin>` ; non traduite, le nom se tire de l'identifiant (« Mon buggy ») |
| `icon` | le modèle d'objet `assets/<ns>/models/axion_icon/<chemin>.json` | l'icône d'AXION |

Un modèle d'icône est un modèle d'objet ordinaire ; sa texture est sous `textures/item/` :

```json
{ "parent": "minecraft:item/generated", "textures": { "layer0": "mon_modid:item/mon_buggy" } }
```

**Poser.** Un clic droit sur un bloc ou sur l'eau. Le véhicule regarde où tu regardes, repose sur le point visé et, s'il
te couvrait, avance devant toi. L'objet se consomme en survie, pas en créatif. La pose est refusée, sans rien consommer
et avec la raison au-dessus de la barre d'objets, si la place manque (la boîte du modèle doit être libre de blocs, de
vivants et d'assemblies), si tu ne peux pas construire là, ou si la definition a disparu (l'objet est alors gardé).
Elle l'est aussi quand la dimension compte déjà `limits.max_assemblies_per_dimension` assemblies chargées (4096 par
défaut, [configuration](../CONFIGURATION.md)) ; `/axion spawn` et l'API s'arrêtent au même plafond.

Pour ranger tes véhicules dans **ton** onglet, voir [l'API](../API.md#ranger-ses-véhicules-dans-son-onglet).

Pour voir ce que le moteur calcule, côté client : `/axion debug wheels on`, `/axion debug suspension on`,
`/axion debug raycasts on`, `/axion debug colliders on`.

### Quand ça ne marche pas

| Symptôme | Cause probable |
|---|---|
| La definition ne charge pas | le journal (`logs/latest.log`) nomme le fichier et le chemin JSON en cause ; `/axion defs list` |
| `une roue déclare son rayon` | `radius` manque |
| `contredit $.steering.steered_wheels` (ou `drive_wheels`) | un drapeau et une liste se contredisent |
| Le véhicule s'enfonce ou est posé en butée | `stiffness` trop faible, ou roues mal placées dans le modèle |
| Il ne heurte pas les murs | aucun collider |
| Il ne bouge pas | contact coupé (démarreur), pas de roue motrice, ou frein à main ; sans roue : un propulseur sans réserve pleine, ou lié à une source qui vaut 0 |
| Les roues ne tournent pas à l'image | pas de piste `procedural` sur le node de la roue |
| Le clic droit ne fait rien | aucun collider sur le siège et aucune interaction `sit` (section 8) |

## Aller plus loin

- [Régler un véhicule](regler.md) : un moteur, des freins, des pneus changés sur un seul exemplaire.
- [Pneus et usure](pneus.md) · [Pluie, neige et adhérence](meteo.md) · [Moteur, démarreur et contact](moteur.md)
- [Caméras et tableau de bord](cameras.md) · [Attaches](attaches.md) · [Écouter et refuser un geste](ecouter.md)
- [L'API Java](../API.md) : créer, conduire et modifier un véhicule depuis ton mod.
- [Les definitions d'exemple de l'addon témoin](moteur.md) : buggys au gazole, électrique et hybride.

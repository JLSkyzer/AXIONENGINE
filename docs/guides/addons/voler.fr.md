# Faire voler un engin

Un avion, un planeur, un hydroptère : AXION n'a pas de « système avion ». Ton engin vole parce que tu lui donnes des
**surfaces portantes** — une aile, un empennage, une dérive — et une poussée. Le moteur calcule, à chaque instant et
au point de chaque surface, ce que l'air lui fait. Cette page explique comment les déclarer (schéma 18,
[ADR-214](../../decisions/ADR-214.md)).

!!! info "Ce qui viendra"
    Cette page grandit avec le chantier de l'air : le dirigeable
    d'exemple, la température d'un moteur, le sillage, le largage. Les vitesses conseillées selon le chargement
    du terrain n'y seront écrites qu'une fois **mesurées en vol** : aucune n'est encore donnée.

## 1. Une surface portante

Une surface est attachée à un **node** de ton modèle, et c'est le repère de ce node qui compte :

- son **+Y** est la **normale** : le côté vers lequel elle porte quand l'air arrive par en dessous ;
- son **−Z** est la **corde** : l'avant de la surface, comme l'avant de tout véhicule ;
- son **+X** est l'**envergure** : l'air qui glisse le long d'elle ne porte pas.

Pour une dérive (la surface verticale de la queue), tourne son node dans Blender pour que son +Y regarde le côté.

```json
"schema": 18,
"aero": {
  "drag_coefficient": 0.35, "frontal_area": 0.9,
  "surfaces": [
    { "name": "aile_g", "node": "aile_g", "area": 4.3,
      "foil": { "cl_alpha": 5.5, "alpha_zero": -2, "stall_angle": 14, "cd0": 0.015, "induced_drag": 0.05 } }
  ]
}
```

| Champ | Ce que c'est |
|---|---|
| `name` | son nom, unique ; il sert aux sources et aux réglages (`surface.aile_g.lift`) |
| `node` | le node qui la porte : son point d'application et son repère |
| `area` | sa surface, en m² (1 bloc = 1 m) |
| `foil` | son **profil** : comment elle porte et traîne selon l'**incidence** (ci-dessous) |
| `control` | sa **gouverne**, si elle se braque (section 3) |

Trente-deux surfaces au plus par véhicule.

## 2. Le profil

L'**incidence** `α` est l'angle entre la corde et l'air qui arrive. Le profil dit combien la surface porte (`cl`) et
traîne (`cd`) à chaque incidence. La force vaut `½ · ρ · v² · area · cl` pour la portance, perpendiculaire au vent
relatif, et `½ · ρ · v² · area · cd` pour la traînée, le long de lui ; `ρ` est la densité de l'air à l'altitude de la
surface, ou celle de l'eau si la surface est dedans. Les deux forces s'appliquent **au point de la surface** : une
aile qui porte plus d'un côté fait rouler l'engin, un empennage qui porte vers le bas lève le nez.

Tu as deux façons de donner le profil.

**Par ses paramètres** — le plus simple :

| Paramètre | Ce que c'est |
|---|---|
| `cl_alpha` | la pente de la portance, par radian (autour de 5 à 6 pour une aile ; ]0 ; 20]) |
| `stall_angle` | l'angle de **décrochage**, en degrés, compté depuis `alpha_zero` (de 1 à 60) |
| `cd0` | la traînée à portance nulle (de 0 à 2) |
| `alpha_zero` | l'incidence où la surface ne porte rien, en degrés ; 0 pour une surface **symétrique**, négatif pour une aile cambrée qui porte déjà à plat (de −30 à 30, 0 sans) |
| `induced_drag` | la traînée qui vient avec la portance : `cd = cd0 + induced_drag · cl²` (0 sans) |

Au-delà du décrochage, la portance s'effondre en deux degrés, puis la surface se comporte comme une plaque plane :
c'est le décrochage que le pilote doit éviter.

**Par une table** — pour un profil réel, dont tu as les courbes :

```json
"foil": { "table": [[-180, 0, 1.2], [-12, -1.1, 0.06], [0, 0, 0.01], [12, 1.1, 0.06], [20, 0.6, 0.5], [180, 0, 1.2]] }
```

Chaque ligne est `[incidence en degrés, cl, cd]`, de −180 à 180, les incidences strictement croissantes, de 2 à 64
lignes. Entre deux lignes, la valeur est interpolée. Le décrochage est entre les incidences du plus petit et du plus
grand `cl`. Une table et des paramètres ensemble sont refusés.

## 3. Les gouvernes

Une surface se **braque** : un aileron, une profondeur, une gouverne de direction, un volet.

```json
"control": { "input": "pitch", "gain": -1, "rate": 80, "max_deflection": 20, "effectiveness": 0.5 }
```

| Champ | Ce que c'est |
|---|---|
| `input` | ce que le pilote commande : `pitch` (tangage, nez en haut positif), `roll` (roulis, côté droit vers le bas positif) ou `yaw` (lacet, vers la droite positif) — voir les `controls` d'un siège |
| `source` | ou bien une **source** : un volet mené par une variable, `"var.volets"` ; l'un des deux, pas les deux |
| `gain` | de −1 à 1 (1 sans) : le sens. L'aileron gauche et le droit ont des gains **opposés** |
| `rate` | la vitesse de braquage, en degrés par seconde |
| `max_deflection` | le braquage maximal, en degrés (de 0 à 90) |
| `effectiveness` | la part de la surface qui se braque, de 0 à 1 (1 sans) : une gouverne n'est souvent qu'un bord de l'aile |

Un braquage positif baisse le bord de fuite et augmente la portance. Pour qu'**tirer sur le manche lève le nez**, la
profondeur, derrière le centre de masse, doit porter vers le bas : son `gain` est −1.

## 4. Ce que ton tableau de bord peut lire

| Source | Ce que c'est |
|---|---|
| `surface.<nom>.deflection` | le braquage, en radians : la piste qui tourne la gouverne dessinée |
| `surface.<nom>.alpha` | l'incidence, en radians, braquage compris |
| `surface.<nom>.lift` | la portance, en newtons (négative vers le bas de la surface) |
| `surface.<nom>.stalled` | 1 si la surface décroche : l'avertisseur de décrochage |
| `body.airspeed`, `body.angle_of_attack` | la vitesse de l'air et l'incidence du fuselage |

Un exemple de piste qui fait pivoter la gouverne dessinée autour de son envergure :

```json
{ "node": "profondeur_vue", "channel": "rotation", "axis": "x", "source": "surface.profondeur.deflection", "scale": 1 }
```

## 5. Régler une surface à chaud

Chaque surface a deux **paramètres d'instance**, des facteurs de 0 à 4, 1 à la fiche : `surface.<nom>.lift` et
`surface.<nom>.drag`. Le givre d'un mod de météo, des volets d'une amélioration, une aile abîmée : un mod les change
comme tout réglage (voir [Régler un véhicule](regler.md)). Renommer une surface dans une nouvelle révision
(`migrations[].rename.surfaces`) emporte ses réglages.

## 6. L'exemple

`axion:example/plane` est un petit avion sur patins : deux demi-ailes qui servent d'ailerons, une profondeur, une
dérive au node tourné, une hélice au nez. Sa definition et le script qui génère son modèle
(`tools/assets/exemple_avion.py`) sont dans le dépôt.

!!! warning "Avant le schéma 18"
    Aux schémas 1 à 17, une surface (`node`, `area`, `cl`, `cd`, sans nom) garde l'ancienne loi : une portance
    constante, quelle que soit l'incidence, et sa traînée comptée au centre du véhicule. Passe au schéma 18 pour
    l'incidence, le décrochage et les gouvernes.

## 7. Piloter l'exemple au clavier

Monte par un clic droit sur le fuselage. Les commandes, réassignables dans les options du jeu (catégorie AXION ENGINE
pour le pavé numérique) :

| Touche | Effet |
|---|---|
| W (avancer) | plein gaz ; relâchée, l'hélice s'arrête |
| S (reculer) | l'hélice s'inverse, à 40 % : elle freine |
| Pavé 2 / 8 | cabrer / piquer |
| Pavé 4 / 6 | incliner à gauche / à droite |
| Pavé 7 / 9 | lacet à gauche / à droite |

Le tableau de bord montre la vitesse air. Ses jauges d'incidence et de décrochage affichent « — » chez le client :
c'est un défaut connu du moteur (voir ADR-214), les sources `surface.<n>.*` ne s'y lisent pas encore.

1. Tiens W. L'avion roule droit sur ses patins.
2. Vers 28 m/s, cabre par petites touches. Il quitte le sol vers 30 m/s, après environ 165 blocs : il lui faut un
   terrain plat et dégagé.
3. Monte, puis rends la main. Dose le tangage par touches brèves : une touche tenue braque la profondeur à fond.
4. Pour virer, incline d'une vingtaine de degrés, relâche, et redresse par la touche opposée.
5. Relâche W : il plane.
6. Vers 8 blocs de haut, quelques petites touches pour cabrer : l'arrondi.
7. Au sol, tiens S : il s'arrête.

Ce qu'un vol d'essai du jeu a mesuré (pilote automatique, les mêmes touches, sans vent) : 36,8 m/s au plus, 24,5 blocs
de haut, 26° d'inclinaison, un toucher à 25 m/s et −2 m/s à la verticale, puis 72 blocs de glissade. Ce sont les
chiffres de ce vol, pas les limites de l'avion.

## 8. Plus léger que l'air : ballons et montgolfières

Un ballon n'a pas d'aile : il flotte dans l'air comme un bouchon dans l'eau. Déclare ses **enveloppes** (schéma 18,
seize au plus, sur un véhicule — `kind: vehicle`, avec ou sans siège) :

```json
"envelopes": [
  { "name": "ballonnet", "node": "haut", "volume": 120, "gas_density": 0.164 },
  { "name": "enveloppe", "node": "enveloppe", "volume": 1500,
    "hot_air": { "command": "vehicle.throttle", "heat": 4.0, "cooling": 45, "max_temperature": 380 } }
]
```

| Champ | Ce que c'est |
|---|---|
| `name` | son nom, unique : sources et réglage (`envelope.enveloppe.temperature`) |
| `node` | le node où elle pousse, au centre de l'enveloppe : plus haut que le centre de masse, le ballon se redresse seul |
| `volume` | son volume, en m³ (de 0 exclu à 10⁶) |
| `gas_density` | un **gaz porteur**, sa densité en kg/m³ (hélium 0,164, hydrogène 0,084) |
| `hot_air` | ou de l'**air chaud** : `command`, la source qui ouvre le brûleur (de 0 à 1, ici l'accélérateur) ; `heat`, les degrés gagnés par seconde brûleur ouvert ; `cooling`, le temps en secondes pour revenir vers l'air du dehors ; `max_temperature`, en kelvins, qu'il ne dépasse pas |

Chaque enveloppe pousse vers le haut de `(ρ_air − ρ_gaz) · volume · g`, au point de son node. `ρ_air` est la densité de
l'air **à l'altitude du node** : elle baisse en montant si ta dimension déclare son air (`scale_height`, voir
[l'environnement d'une dimension](../../decisions/ADR-214.md)), et une zone de météo d'un mod la change. Un ballon à gaz
monte donc jusqu'à l'altitude où sa poussée égale son poids, puis y flotte. Dans l'air standard de Minecraft, sans air
déclaré, la densité est la même partout : il monte tant qu'il est plus léger, sans plafond.

L'air chaud est moins dense que l'air du dehors : `ρ_gaz = ρ_air · T_air / T`. Brûleur ouvert, `T` monte ; fermé, elle
redescend vers celle de l'air (288 K sans réglage). Pour savoir si ta montgolfière décollera, compare sa masse à ce que
l'enveloppe porte à sa température maximale : `1,225 · (1 − 288 / max_temperature) · volume` kilogrammes.

Ce que ton tableau de bord peut lire :

| Source | Ce que c'est |
|---|---|
| `envelope.<nom>.temperature` | la température de son gaz, en kelvins |
| `envelope.<nom>.lift` | sa poussée, en newtons (négative si elle pèse ; 0 dans l'eau) |
| `body.vertical_speed` | le variomètre |

`envelope.<nom>.volume` est un **paramètre d'instance**, en m³ : une enveloppe percée, un ballonnet qu'on gonfle. Le
lest, c'est la masse (`physics.mass`, ou une charge portée). Une enveloppe sous l'eau ne porte plus dans l'air : c'est la
flottaison de la coque qui compte.

!!! note "Pas encore"
    La température de l'air chaud n'est pas sauvegardée : une montgolfière rechargée repart froide. Une enveloppe
    n'existe que sur un véhicule. Le dirigeable d'exemple n'est pas encore fait.

L'exemple `axion:example/balloon` est une montgolfière : monte dans la nacelle par un clic droit, tiens **W** pour
ouvrir le brûleur. Elle devrait quitter le sol au bout d'une douzaine de secondes (un calcul, pas encore une mesure en jeu) ; relâche, elle refroidit et redescend.
Sa definition et le script qui génère son modèle (`tools/assets/exemple_montgolfiere.py`) sont dans le dépôt.

## 9. Dans l'eau : safran et barres de plongée

La loi de la surface ne change pas dans l'eau : l'écoulement est la vitesse du point relative au **milieu** qui le couvre,
et la masse volumique est celle de ce milieu. Une surface sous la surface de l'eau porte donc avec `ρ = 1000 kg/m³` au
lieu de 1,225 : à incidence égale, huit cents fois plus. Rien de plus à déclarer : un safran, une barre de plongée, une
dérive de quille, un hydroptère sont des `aero.surfaces[]` comme une aile.

- **Un safran** est une surface verticale (son node tourné de −90° autour de Z : la normale vers la droite du bateau) à
  la poupe, braquée par `"control": { "source": "vehicle.steer", "gain": -1, ... }` ou par `"input": "yaw"`. Un
  braquage positif porte vers la normale, donc pousse la poupe du côté de la normale et vire le bateau de l'autre ; le
  `gain` de −1 fait qu'à droite (direction positive), le bateau vire à droite.
- **Une barre de plongée** est une surface horizontale, à l'étrave (gain +1) ou à la poupe (gain −1), braquée par
  `"input": "pitch"` : tirer le manche lève le nez.
- Hors de l'eau, dans l'air, elles portent avec la masse volumique de l'air ; une surface qui sort de l'eau perd donc sa
  portance au moment où elle l'émerge (le milieu se juge au point de la surface).
- Le décrochage (`stall_angle`) y est le même ; une coque qui dérive de côté à 1 m/s décroche son safran.

Le sous-marin d'exemple `axion:example/submarine` porte deux barres de plongée à l'avant (tangage) et un gouvernail à la
poupe (direction), dessinés par des pistes `surface.<nom>.deflection` ; le canot `axion:example/canoe` oriente sa
poussée plutôt que de porter un safran (voir [Les propulseurs](vehicule.md#les-propulseurs)).

## 10. L'hélice dans l'air et le rotor

Un propulseur qui déclare `"medium": "air"` (schéma 18) pousse selon l'air qu'il brasse : sa poussée vaut
`max_thrust · ρ / 1,225`, où `ρ` est la densité de l'air **au point de son node**. Plus haut, dans l'air raréfié d'une
dimension qui déclare son air, l'hélice tire moins ; dans une zone de météo d'un mod, elle suit la zone. Sans `medium`,
rien ne change. `advance_speed` s'y applique comme à l'eau : la poussée tombe quand l'avion va plus vite que l'hélice
ne peut le pousser.

Deux clés se posent sur n'importe quel propulseur d'air :

| Clé | Ce que c'est |
|---|---|
| `inlet_curve` | six points au plus, `[vitesse de l'air, facteur]` : la poussée est multipliée par le facteur lu à la vitesse de l'air qui traverse le disque, le long de l'axe. Un statoréacteur ne pousse pas à l'arrêt : `[[0, 0], [40, 1]]` |

### Le rotor

Un propulseur qui porte un bloc `rotor` devient un rotor d'hélicoptère. Il exige `diameter` (le disque, en blocs) :

```json
{ "name": "rotor", "node": "rotor", "drive": "direct", "axis": [0, 1, 0], "max_thrust": 9000,
  "response": 0.8, "medium": "air", "diameter": 6.0, "reaction_torque": -250,
  "rotor": { "max_tilt": 10,
             "cyclic": { "pitch": { "gain": 1 }, "roll": { "gain": 1 } },
             "ground_effect": [[1, 1.25], [3, 1.1], [6, 1.0]] } }
```

- **Le collectif** est la commande du propulseur : par défaut l'accélérateur du pilote (`command` pour la lire
  ailleurs). `response` donne la lenteur de la poussée à suivre.
- **Le cyclique** incline l'axe de poussée jusqu'à `max_tilt` degrés (45 au plus). `pitch` penche la poussée vers
  l'arrière, `roll` vers la droite ; chacun lit le tangage ou le roulis du pilote (`gain` de −8 à 8, signe inversé pour
  l'inverser) ou une `source` de ton tableau de bord (de −1 à 1) — l'un des deux, pas les deux. Le rotor étant plus
  haut que le centre de masse, sa poussée inclinée fait un moment : c'est lui qui penche la cabine.
- **L'effet de sol** : une table `[hauteur, facteur]` (six points au plus). Le moteur lance un rayon le long de l'axe,
  vers les seuls blocs et colliders fixes, aussi loin que le dernier point ; la poussée est multipliée par le facteur
  à la hauteur trouvée, et par celui du dernier point si rien n'est à portée.
- **Le couple de réaction** (`reaction_torque`, signé) tourne la cabine autour de l'axe du rotor. Sans rien pour le
  contrer, l'hélicoptère tourne sur lui-même : ajoute un **rotor de queue**, un propulseur transversal dont
  `command` est `vehicle.yaw`, comme dans l'exemple.
- **L'autorotation** : un rotor `drive: shaft` que l'air traverse de bas en haut (l'hélicoptère descend) reçoit un
  couple `autorotation · ρ/ρ₀ · vitesse de descente`, qui le fait tourner moteur coupé. `autorotation` est un facteur à
  toi (de 0 exclu à 10⁶) ; le règle en jeu.

L'exemple `axion:example/helicopter` : monte par un clic droit sur la cabine ; **W** monte le collectif, **S** le
baisse, le pavé numérique incline le cyclique (2 / 8 tangage, 4 / 6 roulis) et les touches 7 / 9 pilotent le rotor de
queue. Sa poussée maximale (9 000 N) passe son poids (600 kg, 5 886 N) : un calcul, pas une mesure en vol ; c'est
le réglage à retoucher selon ton goût. Sa definition et son modèle (`tools/assets/exemple_helicoptere.py`) sont dans le
dépôt.

!!! note "Pas encore"
    Les sources `thruster.<n>.collective`, `tilt_pitch`, `tilt_roll` et `rpm` ne sont pas lues : le collectif se lit
    par `thruster.<n>.ratio`. Le rotor et ses commandes ne sont pas sauvegardés (le cyclique se relit à sa source).

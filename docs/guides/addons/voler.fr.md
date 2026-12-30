# Faire voler un engin

Un avion, un planeur, un hydroptère : AXION n'a pas de « système avion ». Ton engin vole parce que tu lui donnes des
**surfaces portantes** — une aile, un empennage, une dérive — et une poussée. Le moteur calcule, à chaque instant et
au point de chaque surface, ce que l'air lui fait. Cette page explique comment les déclarer (schéma 18,
[ADR-214](../../decisions/ADR-214.md)).

!!! info "Ce que cette page ne dit pas encore"
    Le dirigeable d'exemple n'existe pas encore (la montgolfière, oui, section 8). Les vitesses conseillées selon le
    chargement du terrain ne sont écrites que là où elles ont été **mesurées en vol** (section 14) : les autres cas y sont
    dits non mesurés.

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

Monte par un clic droit sur le fuselage. W, S et les autres touches de déplacement sont celles du jeu ; le pavé
numérique, `Z` et `V` sont les touches de l'**addon témoin**, car AXION ne fournit aucune touche
([Les entrées : tes touches](entrees.md)) — installe-le, ou fournis les tiennes. Elles sont réassignables dans les
options du jeu :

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

**Ou à la souris.** La touche « mode de la souris » (`Z` dans l'addon témoin) passe à la [souris libre](vehicule.fr.md#piloter-a-la-souris) : tu montres où aller, l'avion s'y tourne
dès 10 m/s, incliné de 65° environ au plus dans un demi-tour. Encore : la souris dans un cercle, dont le curseur est le manche (`V` le
recentre). Encore : le clavier seul. W reste à toi dans les trois.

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
    Une enveloppe n'existe que sur un véhicule. Le dirigeable d'exemple n'est pas encore fait. (La température de l'air
    chaud, elle, est sauvegardée depuis la tranche 6 : une montgolfière rechargée garde sa chaleur, clé `axion:temperatures`.)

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

**Ce que ton tableau de bord en lit** (schéma 18) : `thruster.<n>.collective`, la commande appliquée au pas, de −1 à 1,
négative en poussée inverse ; `thruster.<n>.tilt_pitch` et `tilt_roll`, l'inclinaison du disque en radians, bornée à
`max_tilt` : une piste sur `rotation` penche le rotor dessiné. Un propulseur sans cyclique n'a pas d'inclinaison.

**Le régime d'une hélice ou d'un rotor** (schéma 22) : `thruster.<n>.rpm` donne les tours par minute de l'arbre qui mène le
propulseur, au pas de 2, négatifs quand il tourne à l'envers. Il se lit moteur coupé : un rotor en autorotation montre
son vrai régime, ce que `engine.rpm` ne dit pas. Tous les joueurs le voient, pas seulement le pilote. Il n'existe que pour
un propulseur `drive: shaft` : un `drive: direct` n'a pas d'arbre, une piste qui lirait son régime est ignorée, et le
journal le dit. Tous les propulseurs
d'arbre d'un engin partagent le même arbre, donc le même régime. En Java, `VehicleView.thrusterRpm("helice")` rend la même valeur,
vide pour un propulseur direct ou inconnu. Le sous-marin d'exemple `axion:example/submarine` l'affiche :

```json
{ "name": "helice", "kind": "text", "source": "thruster.helice.rpm", "unit": "rpm" }
```

L'exemple `axion:example/helicopter` : monte par un clic droit sur la cabine ; **W** monte le collectif, **S** le
baisse, le pavé numérique de l'addon témoin incline le cyclique (2 / 8 tangage, 4 / 6 roulis) et ses touches 7 / 9 pilotent le
rotor de queue. Sa poussée maximale (9 000 N) passe son poids (600 kg, 5 886 N) : un calcul, pas une mesure en vol ; c'est
le réglage à retoucher selon ton goût. Sa definition et son modèle (`tools/assets/exemple_helicoptere.py`) sont dans le
dépôt.

!!! note "Pas encore"
    Le rotor et ses commandes ne sont pas sauvegardés (le cyclique se relit à sa source).


## 11. La chaleur et l'aspiration

Un moteur ou un propulseur qui travaille chauffe, et un moteur chaud ne rend plus ce qu'il rendait. Le bloc `thermal`
(schéma 18) se pose sur `powertrain.engine` et sur n'importe quel propulseur :

```json
"thermal": { "cooling": 40, "airflow_cooling": 0.05,
             "heat": [[0, 0], [1, 60]],
             "power": [[300, 1.0], [900, 0.8], [1300, 0.4]],
             "crank": [[250, 4.0], [300, 1.0]] }
```

- **`cooling`** (exigé, en secondes) : le temps que la température met à revenir vers celle de l'air autour du corps
  racine. **`airflow_cooling`** : chaque m/s d'air qui passe sur le corps le raccourcit (`τ = cooling / (1 + airflow_cooling · v)`).
- **`heat`** : des couples `[charge, kelvins par seconde]` (six au plus, charge de 0 à 1). La charge d'un moteur est celle
  qu'il porte, **et seulement quand il tourne** : un moteur calé ne chauffe pas ; celle d'un propulseur est `|poussée| / max_thrust`.
- **`power`** : des couples `[température en K, facteur]` (de 0 à 4) qui multiplient le couple du moteur ou la poussée du
  propulseur. Sans table, le facteur est 1. Le frein moteur n'en dépend pas.
- **`crank`**, au moteur seul : des couples `[température, secondes]`, le temps du démarreur à cette température. Un moteur
  froid met plus longtemps à partir.

Les abscisses d'une table croissent strictement ; au-delà de ses extrémités, elle est plate. Un véhicule que plus rien n'éveille
est ramené d'un coup à l'air au réveil, du temps qu'il a dormi. **Ce que ton tableau de bord lit** : `engine.temperature`,
`thruster.<n>.temperature` (en K), et `VehicleView.engineTemperature()` pour un contrôleur. **Ce qui est sauvegardé** :
la température du moteur, de chaque propulseur et de chaque enveloppe d'air chaud, par leur nom (`engine`,
`thruster.<nom>`, `envelope.<nom>`) : une montgolfière rechargée garde son air chaud.

### L'aspiration

Un propulseur qui déclare `intake` tire vers lui ce qui passe devant :

```json
"intake": { "length": 6, "half_angle": 30, "pull": 60, "radius": 1.0, "exhaust_speed": 25 }
```

Le cône part du node du propulseur (`node` pour en choisir un autre) et s'ouvre le long de son axe, sur `length` blocs
(32 au plus) et `half_angle` degrés. Toute entité dedans reçoit une accélération de `pull` blocs/s² (de 0 à 200) à pleine
poussée, nulle au bout du cône, vers l'entrée. Ce qui atteint le disque d'entrée, de `radius` blocs (plus court que le cône),
est **avalé** : un item traverse et ressort derrière, à `exhaust_speed` blocs/s (20 par défaut) ; un être vivant est
retenu à l'entrée, sans dommage. Les dégâts d'ingestion ne sont pas faits (CAP-94).

Un mod voit chaque avalement avec `ContentRegistrar.registerThrusterIngestListener` : `ingesting(assembly, thruster, entity)`
rend vrai pour **refuser** (l'entité reste tirée, sans traverser) ; c'est là qu'un mod décide de blesser, de détruire ou
de rendre autre chose. La source `thruster.<n>.ingested` compte ce que le propulseur a avalé au dernier tick. Le serveur
examine au plus `physics.intake_max_entities` entités (64) par tick et par assembly. L'aspiration n'est pas prédite : ce
sont des entités de Minecraft, que seul le serveur déplace.

!!! note "Pas encore"
    Pas de film de la chaleur ni de l'aspiration, et aucun essai à client : les chiffres de chauffe d'une definition
    sont à régler en jeu, aucun n'est mesuré ici.


## 12. Le sillage

Un véhicule qui traîne laisse derrière lui un **sillage** : un cylindre le long de sa vitesse relative à l'air, où la
traînée d'un autre véhicule baisse. Tu n'as rien à déclarer pour que la course à la file marche — tout véhicule qui a
`aero.drag_coefficient` et `aero.frontal_area` en laisse un, tiré de son emprise. Pour le régler :

```json
"aero": {
  "drag_coefficient": 0.3, "frontal_area": 2.0,
  "wake": { "length": 20, "radius": 2.5, "reduction": 0.4, "downforce": 0.5 }
}
```

- `length` (blocs, 64 au plus) et `radius` (blocs, 16 au plus) : à zéro, ou absents, ils sont tirés de l'emprise du corps
  racine (rayon d'un disque de l'aire de ses deux plus petites étendues ; longueur, trois fois sa plus grande).
- `reduction` (de 0 à 1) : la part de traînée qu'un véhicule perd **à l'origine** du sillage ; elle décroît en ligne droite
  jusqu'à rien au bout. 0,3 sans valeur (valeur de départ, non mesurée en vol) ; **0 coupe le sillage**.
- `downforce` (de 0 à 1, 0 sans) : la part de cette réduction que subit aussi l'appui (`downforce_front`, `downforce_rear`)
  d'un véhicule dans le sillage.

Plusieurs sillages se composent (`1 − Π(1 − rᵢ)`), mais au plus `physics.wake_max_per_body` (4) comptent par véhicule : les
plus proches de leur départ. Un véhicule ne subit jamais le sillage de sa propre assembly, et sous 1 m/s relativement à l'air
il n'en laisse pas. **Ce que ton tableau de bord lit** : `body.wake`, de 0 (hors de tout sillage) à 1.

!!! note "Pas encore"
    Pas de film du sillage. Dans le monde prédit d'un client, un véhicule voisin n'est qu'un proxy : son sillage n'y est pas
    rejoué (le client qui prédit ne le voit qu'au serveur). Aucun chiffre de réduction n'est mesuré en vol.

## 13. Larguer et lancer

Une charge qu'on largue, un engin qu'on lance, **gardent la vitesse de leur porteur** : celle du porteur au point de
l'attache, `v + ω × r` — un avion qui vire lâche sa bombe avec sa vitesse de rotation aussi. Le moteur ne défait que le
joint ; chaque corps garde la vitesse qu'il avait.

```java
// Larguer : la collision avec le porteur est écartée jusqu'à ce que leurs boîtes soient dégagées.
avion.attachments().detach("soute", Release.noCollisionUntilClear());

// Lancer : l'engin apparaît à la vitesse du porteur en ce point, plus 30 m/s droit devant.
api.assemblies().spawn(level, missile, pointMonde, rotation,
        Launch.from(avion, new Vec3(0, -1, 2)).impulse(new Vec3(0, 0, 30)));
```

- `Release.noCollisionUntilClear()` demande au moteur d'ignorer le contact entre les deux assemblies ; **le moteur lève
  l'exception lui-même**, quand leurs boîtes englobantes — celle du porteur élargie de `margin` blocs — sont disjointes
  pendant `clearTicks` ticks de suite, ou au bout de `maxTicks` ticks. Valeurs de départ, non mesurées : 0,5 bloc,
  5 ticks, 200 ticks ; `withMargin`, `withClearTicks`, `withMaxTicks` les règlent. `Release.plain()` ne touche pas à la
  collision.
- `Launch.impulse` ajoute **une vitesse, en m/s**, dans le repère du monde (la masse de l'engin à naître n'est pas encore
  connue). L'engin reprend aussi la rotation du porteur. `Launch.release(...)` change la règle de collision.
- `r` part du repère du corps racine du porteur, pas de son centre de masse : l'écart n'est pas compté.
- La trajectoire d'un largage et les manœuvres d'un engin lancé restent à ton mod.
- Un client qui prédit reçoit la paire écartée avec l'état de l'assembly : il ne la voit pas se rouvrir avant le serveur.

!!! note "Pas encore"
    Pas de film du largage, aucun essai à deux clients. La marge, les ticks et la durée de départ n'ont pas été mesurés.

## 14. Ce que des vols d'essai ont montré

Trois engins ont volé en jeu, d'un pilote automatique qui presse les commandes d'un joueur — au GameTest, sur le serveur de
développement, en monde plat — à partir de **modèles que le dépôt ne livre pas** (licence non vérifiée) : un avion léger
à hélice, un chasseur à deux réacteurs, un hélicoptère léger. Leurs definitions n'emploient que les champs de ce guide, sans
code propre à un engin ; seuls les nombres changent. Ce sont les chiffres de **ces vols**, pas les limites de ces engins.

| Engin d'essai | Ce que le vol a donné |
|---|---|
| Avion léger : 1 100 kg, hélice de 2 800 N, deux demi-ailes de 16,2 m² au total | décolle à 33 m/s après 545 blocs de roulage ; monte à 26 m, 39 m/s au plus ; vire (24° de roulis au plus), revient, se pose et s'arrête : 82 s |
| Chasseur : 20 000 kg, deux réacteurs de 79 kN, 56 m² d'ailes | décolle à 105 m/s après 1 430 blocs (un décollage long : c'est la definition d'essai, à retoucher — pas de volets dessus) ; monte à 58 m, 119 m/s au plus, 23° de roulis au plus ; se pose et roule environ 1 400 blocs avant de s'arrêter |
| Hélicoptère léger : rotor principal de 17 kN, anticouple, pédales | décolle au collectif (0,63 de la poussée en stationnaire), monte à 17 m au plus, stationne vers 12 m, avance à 21 m/s en penchant son rotor de 12°, freine, descend et se pose |

**Ce qu'il a fallu régler, et que tu retrouveras** :

- **Le sens des gouvernes** : sur un avion au nez vers −Z, ailerons gauche `+1` et droit `−1`, profondeur `−1`, dérive `−1`
  (voir section 3) ; un signe inversé retourne l'engin au premier coup de manche.
- **Le manche** : une entrée de `controls` vaut −1, 0 ou 1 au clavier. Un avion dont la gouverne est puissante oscille alors
  autour de l'assiette voulue. Trois remèdes, qui se cumulent : une manette ou un manche ([lus sans rien
  déclarer](vehicule.md#la-manette-et-le-manche)) ; un axe `return` sur `pitch` et `roll`, dont la touche fait monter la
  commande au lieu de la jeter à fond ; et la puissance de la gouverne elle-même (`effectiveness`, `max_deflection`).
- **La compensation** : un avion qui demande de tenir le manche en palier se compense par un axe `trim`
  ([vehicule](vehicule.md#la-compensation-trim)).
- **Un pilote automatique** (le tien, par l'API ou par une source) agit en retard sur ce qu'il lit. Tenir le cap au palonnier,
  sans amortissement, a renversé l'avion de 20 t dès 2 ticks de retard au clavier ; le tenir **en penchant** (une cible de
  roulis selon l'écart de cap) et retrancher la vitesse angulaire à l'écart a tenu jusqu'à 4 ticks.
- **Le centre de masse** : `physics.center_of_mass` règle l'assiette au sol et la stabilité en tangage ; les foils et les
  nodes sont posés au repère du modèle.
- **L'hélicoptère** : le collectif d'un rotor se lit de `vehicle.throttle` (ou d'une source) ; au clavier, `W` vaut 0 ou 1.
  Pour tenir les 0,63 du stationnaire, donne au siège un axe `progressive` sur `throttle` : la touche monte le levier, il
  reste où on le lâche ; une gâchette ou un manche le dose aussi.

**La vitesse maximale que ce guide peut recommander.** Le chargement du terrain borne la vitesse d'un engin, quelle que soit
sa forme ; [FLIGHT.md](../FLIGHT.md) donne la mesure. Trois cas, dits tels qu'ils sont :

| Cas | Vitesse conseillée | Conditions de la mesure |
|---|---|---|
| Sans mod d'optimisation du monde | **80 m/s (288 km/h)** en terrain neuf | mesurée en vol le 2026-12-17 (`MesureVol`, serveur dédié, Overworld neuf, Ryzen 7 5800X, distance d'affichage 10, véhicule d'essai simulé à vitesse tenue, joueur simulé au volant) ; jusqu'à 120 m/s, l'engin perd quelques pour cent de sa distance en arrêts brefs ; à 160 m/s, un dixième à un tiers |
| Avec des mods d'optimisation nommés (C2ME et ses portages) | **non mesuré** | aucun n'a été installé pour une mesure de vol |
| Avec le mod de génération de Killian | **non mesuré** | il n'est pas sorti |

Le chasseur d'essai atteint 119 m/s : il dépasse donc la vitesse conseillée du premier cas. Ses vols d'essai se jouent en
monde plat, où le test charge lui-même le terrain devant l'engin : **ils ne mesurent pas** le chargement du terrain, et ne
valent pas pour lui. Restent non mesurés (FLIGHT.md) : un vrai client, une autre machine, une distance d'affichage de 12,
plusieurs véhicules, le terrain déjà généré.

**Ce que ça coûte** (mesuré, `cargo run --release -p ax-physics --example charge_air`, mini PC de développement, deux
exécutions le 2026-12-23, d'autres programmes pouvant tourner : rien n'isole les cœurs). Un convoi de véhicules d'un cube
de deux mètres, sans roue ni moteur, 30 s de pas à 60 Hz (le pas physique seul, sans Java) : pour **100 véhicules**, 0,11 ms
par pas sans surface ni sillage ; 0,19 ms avec six surfaces à incidence par véhicule (environ 0,8 µs de plus par véhicule,
soit 0,13 µs par surface) ; 0,13 ms avec un sillage par véhicule ; 0,21 ms avec les deux. Ne sont **pas** mesurés : le coût
Java d'une surface (lecture des sources, envoi), celui des rotors, des enveloppes et de l'aspiration (un examen d'entités du
monde par tick), des zones d'environnement.

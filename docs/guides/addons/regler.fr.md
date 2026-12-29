# Régler un véhicule

Un kit d'amélioration change **un** véhicule, pas son modèle : plus de couple, des freins plus mordants, quelques
kilos en moins. AXION appelle ces grandeurs des **paramètres**. Chaque véhicule règle les siens, véhicule en
mouvement ; le réglage est sauvegardé avec lui et envoyé aux joueurs qui le voient. Les autres véhicules du même
modèle n'en voient rien.

Cette page montre comment un mod d'améliorations s'y prend. Les extraits viennent de l'addon témoin, compilé et testé à
chaque changement d'AXION.

## 1. Les paramètres

| Paramètre | Unité | Ce qu'il règle |
|---|---|---|
| `mass` | kg | la masse de l'objet, véhicule ou non ; son centre de masse ne bouge pas |
| `engine.torque` | N·m | le pic du couple moteur ; toute la courbe suit, sa forme gardée |
| `engine.max_rpm` | tr/min | le régime du limiteur ; en boîte automatique, les passages de rapport suivent |
| `transmission.final_drive` | — | le rapport de pont |
| `transmission.shift_time` | s | la durée d'un passage de rapport |
| `transmission.gear.<rang>` | — | un rapport de la boîte : `transmission.gear.1` est la première, `transmission.gear.-1` la marche arrière |
| `brakes.front`, `brakes.rear`, `brakes.handbrake` | N·m | le couple des freins avant, arrière et du frein à main |
| `tires.grip` | facteur | l'adhérence de chaque pneu ; 1 : celle qu'il déclare |
| `suspension.stiffness`, `suspension.damping` | facteur | la raideur et l'amortissement de chaque suspension ; 1 : ceux qu'elle déclare |
| `steering.max_angle` | rad | le braquage maximal |
| `aero.drag`, `aero.downforce_front`, `aero.downforce_rear` | — | la traînée et l'appui aérodynamique |
| `motor.<nom>.torque` | N·m | le pic du couple d'un [moteur électrique](moteur.md) ; à 0, il ne donne plus rien |
| `energy.<nom>.feed` | par seconde | le débit d'une [réserve qui se vide dans l'assembly attachée](moteur.md) ; à 0, rien ne coule |
| `motor.<nom>.regen` | × | la récupération d'un moteur électrique qui déclare `regen` : 1 la fiche, 0 aucune, 2 le double (de 0 à 2) |
| `coupling.<nom>.ratio` | — | le rapport d'un [couplage](../PHYSICS.md) de joints (engrenage, crémaillère), **en valeur absolue** : de 0,001 à 1000 ; le sens reste celui de la fiche |
| `thruster.<nom>.max_thrust` | N | la poussée à pleine commande d'un [propulseur](vehicule.md#les-propulseurs), de 0 (exclu) à 10 000 000 |
| `load.<nom>.max_mass` | kg | la masse pleine d'une [charge portée](../PHYSICS.md#charges-portees), de 0 (exclu) à 1 000 000 — toute definition qui la déclare |
| `water.drag.side`, `water.drag.vertical`, `water.drag.forward`, `water.damping` | m², s⁻¹ | la traînée [dans l'eau](../PHYSICS.md#leau) sur chaque axe du corps, de 0 à 10 000, et son amortissement, de 0 à 100 — une definition qui déclare `water.drag` ou `water.damping` |
| `joint.<nom>.max_force`, `joint.<nom>.max_speed` | N·m ou N ; rad/s ou m/s | la force et la vitesse les plus fortes d'un [moteur de joint commandé](../PHYSICS.md#moteurs-commandes), à partir de 0 — toute definition qui en a un |
| `balance.assist`, `balance.max_torque` | ×, N·m | l'[équilibre d'un deux-roues](vehicule.md#un-deux-roues-lequilibre) : son facteur, de 0 (plus rien ne le tient) à 1 (la fiche), et son couple le plus fort, de 0 à 1 000 000 |
| `legs.max_force`, `legs.speed_scale` | N, × | les [pattes d'un marcheur](vehicule.md#un-marcheur-les-pattes) : ce qu'un pied exerce au plus (0 : sans borne) et le facteur sur la vitesse que demande l'avance |

**Un objet n'a que les paramètres que sa fiche déclare.** `mass` n'existe que si la fiche déclare `physics.mass`. Les
paramètres du moteur n'existent que pour un véhicule à moteur, et il y a un rapport par entrée de `gears`. Un véhicule
sans roue n'a ni freins, ni pneus, ni suspension, ni braquage, ni appui : il garde `aero.drag` et ses propulseurs.
`parameters().names()` te donne la liste d'un objet, et `has(nom)` te dit si un paramètre y est.

!!! info "Une raideur réglée change la hauteur"
    Comme sur une vraie voiture, une suspension plus raide s'enfonce moins sous le poids : le véhicule se relève un
    peu. Une masse réglée, elle, garde la hauteur, parce que la raideur se compte par kilogramme.

## 2. Poser un modificateur

Un réglage ne remplace pas la valeur : il **pose un modificateur**, au nom d'une **cause**. La cause est un
identifiant dans l'espace de noms de ton mod — un par kit :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleUpgrades.java:cause"
```

Puis chaque paramètre que le kit change reçoit son modificateur :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleUpgrades.java:fit"
```

Un modificateur a une **opération**, la même que pour les attributs de Minecraft :

| Opération | Ce qu'elle fait | Exemple sur 200 |
|---|---|---|
| `ADD` | ajoute la quantité | `-50` donne 150 |
| `MULTIPLY_BASE` | ajoute un pourcentage de la base ; ceux de tous les mods s'additionnent | `0.25` donne 250 |
| `MULTIPLY_TOTAL` | multiplie le résultat ; chaque mod multiplie à son tour | `-0.25` donne 150 |

La valeur effective vaut donc :

```text
(base + somme des add) × (1 + somme des multiply_base) × produit des (1 + multiply_total)
```

La **base** est la valeur de la fiche, telle que l'administrateur du serveur l'a peut-être réglée. Reposer un
modificateur de la même cause sur le même paramètre remplace le précédent.

Retirer le kit, c'est retirer sa cause, d'un seul appel :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleUpgrades.java:remove"
```

Ces appels se font **sur le serveur**, sur son thread principal : là où tourne une commande, un clic sur un objet, un
événement de Forge côté serveur.

## 3. Les bornes : refusé, jamais tronqué

Un réglage reste dans deux limites :

- **celle du moteur** : une valeur que la fiche aurait pu déclarer. Une masse négative, un couple infini sont
  impossibles ;
- **celle de la fiche**, si elle en donne une, dans `tuning.ranges` :

```json
--8<-- "java/addon-temoin/src/main/resources/axion/definitions/upgradable_crate.json"
```

(La variable `ballast` et `tuning.modifiers` sont expliqués à la [section 5](#5-une-variable-de-la-fiche-règle-un-paramètre).)

Avec le *builder*, c'est `.tuning(tuning -> tuning.range(Parameters.MASS, range -> range.min(100).max(300)))`. Une
plage s'exprime dans l'unité du paramètre, et doit contenir la base.

Un modificateur qui ferait sortir sa valeur de ces limites est **refusé** : `modify` lève une
`IllegalArgumentException` et rien ne change. AXION ne coupe jamais la valeur à la borne sans le dire. Le message
nomme le paramètre, la valeur qu'il aurait eue et les bornes :

```text
« mass » vaudrait 75.0 kg, hors de [100, 300] (plage de la definition, tuning.ranges)
```

**Retirer réussit toujours**, même quand un autre modificateur en dépendait. Prends un mod qui retire un allègement
dont le turbo d'un autre mod avait besoin pour rester sous le couple maximal. Le turbo n'est pas effacé : il reste
posé, **inactif**, avec sa raison, et redevient actif dès que la valeur rentre dans ses bornes.

## 4. Plusieurs mods sur le même véhicule

Ton kit et celui d'un autre mod se composent, sans s'écraser :

- chaque mod pose ses modificateurs sous sa propre cause, et ne retire que les siens ;
- l'ordre de calcul est celui des noms de cause, pas celui de la pose : le résultat est le même, quel mod ait réglé
  en premier ;
- un véhicule porte au plus 64 modificateurs ; au-delà, `modify` refuse.

Pour lire l'état d'un paramètre :

| Méthode | Ce qu'elle rend |
|---|---|
| `value(nom)` | la valeur effective |
| `base(nom)` | la valeur de la fiche |
| `range(nom)` | les bornes effectives |
| `unit(nom)` | l'unité |
| `modifiers(nom)` | chaque modificateur : ceux de la fiche d'abord, puis les posés dans leur ordre ; sa cause, son origine (`variable`, `api`, `commande`, `sauvegarde`), s'il est actif, et sinon pourquoi |

## 5. Une variable de la fiche règle un paramètre

Un réglage peut aussi venir de la fiche elle-même : une **variable** — basculée par une touche du siège, posée par une
interaction ou par ton code — règle un paramètre. C'est la section `tuning.modifiers`. Dans la caisse réglable plus
haut, chaque cran de `ballast` ajoute 40 kg :

```json
"modifiers": {
  "ballast": { "parameter": "mass", "operation": "add", "variable": "ballast", "values": [0, 40, 80] }
}
```

- **La quantité** : `values` en donne une par valeur d'une variable `int` (depuis son `min`) ou `bool` (`false`, puis
  `true`). Pour une variable `float`, `scale` la donne proportionnelle : quantité = `scale` × valeur.
- **L'opération** est l'une des trois de la [section 2](#2-poser-un-modificateur) ; ce modificateur se compose avec
  ceux des mods.
- **La cause** est `<id de la fiche>/<nom>` — ici `example_addon:upgradable_crate/ballast`. Elle ne se pose ni ne se
  retire par l'API : elle suit sa variable.
- **La variable doit être `"replicate": "all"`** : chaque joueur refait le calcul, il lui faut la valeur. La fiche
  est refusée sinon.
- **Rien de plus n'est sauvegardé** : la variable l'est si elle est `persist`, et le modificateur en découle.

Avec le *builder* : `.tuning(tuning -> tuning.modifier("ballast", Parameters.MASS, "add", "ballast", m -> m.values(0,
40, 80)))`.

La fiche est refusée au chargement si une quantité, à elle seule, sortait le paramètre de ses bornes. En jeu, une
écriture de la variable qui le ferait sortir de ses bornes — avec les modificateurs d'un autre mod, par exemple — est
**refusée** : la touche ne fait rien et le journal le dit (`E-7010`), `variables().set` lève une
`IllegalArgumentException`. Un retour automatique, comme une commande `hold` relâchée, passe toujours, comme un
retrait.

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddonGameTests.java:ballast"
```

!!! example "Le mode sport du buggy d'exemple"
    Le buggy d'AXION a un mode sport sur la commande 2 (la touche H de l'addon témoin) : une seule variable, `sport`, règle
    trois paramètres — couple +30 %, limiteur +500 tr/min, adhérence +20 %. Sa fiche est dans le dépôt d'AXION,
    `content/examples/axion/definitions/example/buggy.json`.

## 6. Un contrôleur de véhicule

Un modificateur posé reste jusqu'à ce qu'on le retire. Un **contrôleur** décide à chaque tick : un limiteur de vitesse,
un antipatinage, un mode hybride. C'est une fonction que ton mod enregistre ; à chaque tick, AXION lui donne l'état du
véhicule au début du tick et prend ce qu'il écrit pour ce tick seulement.

Le témoin en a un, un limiteur de vitesse. Ses identifiants :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleSpeedLimiter.java:ids"
```

Le contrôleur lit la vitesse du véhicule et sa vitesse maximale, et au-delà coupe le couple du moteur :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleSpeedLimiter.java:controller"
```

Ce qu'il **lit** (`VehicleView`) : la vitesse, le régime, le rapport, l'entrée du conducteur, chaque roue (contact,
compression, rotation, braquage, glissements), les variables et les paramètres. Les paramètres y sont composés **sans**
les sorties des contrôleurs : deux contrôleurs d'un même véhicule lisent la même valeur, quel que soit leur ordre.
Un contrôleur qui s'attache à des véhicules dont la fiche n'a pas toujours sa variable le demande d'abord :
`vue.hasVariable("compteur")`, comme `hasParameter` pour un paramètre. Ne lis pas une variable absente pour rattraper
l'exception à chaque tick : en jeu, un tel appel a coûté de 15 à plus de 100 µs selon
l'état de la machine virtuelle Java, et au-delà du budget, le contrôleur est coupé.

Il lit ses **corps** typés (ADR-204 D5) : `view.body()` pour le corps racine, `view.body("bras")` pour un corps nommé
de `bodies` — une `BodyView` : lacet, tangage (positif nez en haut) et roulis (positif quand le côté droit descend),
vitesses dans le monde et dans le repère du corps (`localVelocity()[2]` négatif quand il avance), altitude, contact avec
le monde, immersion. Un stabilisateur lit `view.body().roll()` et agit en sens inverse.

Il lit aussi **toute source procédurale** par son nom, comme une piste de la fiche la lit : `view.source("world.time")`,
`view.source("world.rain")`, `view.source("var.phares")`… La liste des sources est celle des pistes. Le monde se lit au
point du véhicule, au début du tick. Un phare automatique, par exemple, allume ses feux à la tombée du jour :

```java
double heure = view.source("world.time");          // 0 à minuit, 0,5 à midi
boolean nuit = heure < 0.27 || heure > 0.77;
out.variable("phares", nuit ? 1 : 0);
```

Un nom qui n'est pas une source, ou qui nomme une roue, un siège ou une variable que la fiche n'a pas, lève une
`IllegalArgumentException` qui le dit. Un mod qui ne fait que lire passe par l'assembly : `assembly.source(nom)`, sur
le thread du serveur.

Ce qu'il **écrit** (`ControllerOutput`), pour ce tick seulement :

| Méthode | Effet |
|---|---|
| `modify(paramètre, opération, quantité)` | un modificateur au nom du contrôleur, composé avec les autres ; s'il sortait le paramètre de ses bornes, il est écarté pour ce tick |
| `wheelTorque(roue, couple)` | le couple d'une roue, en N·m : ajouté à celui du moteur, ou tout le couple d'un véhicule sans `powertrain` |
| `trackTorque(chenille, couple)` | le couple du barbotin d'une chenille (`vehicle.tracks`), en N·m, par son nom : ajouté à celui du groupe motopropulseur ; un nom inconnu est refusé, les chenilles du véhicule listées ; la vue donne `view.tracks()` (vitesse de la bande, chemin, contact, glissements, charge, compression de chaque galet) |
| `variable(nom, valeur)` | une variable du véhicule, dans ses bornes : c'est là que vit l'état de ton contrôleur, sauvegardé et envoyé aux joueurs |
| `force(corps, force, point, repère)` | une force en N sur un corps de `bodies` (`null` : le corps racine), en un point ou au centre de masse (`point` `null`) |
| `torque(corps, couple, repère)` | un couple en N·m sur ce corps |
| `joint(nom, commande)` | la cible, la vitesse ou la force d'un [moteur de joint](../PHYSICS.md#moteurs-commandes) ; elle l'emporte sur l'API et la fiche, grandeur par grandeur, et `vue.joint(nom)` lit le joint |

Une force et un couple valent les sous-pas du tick, puis s'oublient : un contrôleur qui pousse en continu les redonne à
chaque tick. Le **repère** dit où ils vivent : `Frame.LOCAL`, celui du corps (son node racine), qui tourne avec lui à
chaque sous-pas — une tuyère orientable, un stabilisateur — ; `Frame.WORLD`, fixe dans le monde pendant le tick, le
point étant alors un point du monde au début du tick. Plusieurs sur un même corps s'additionnent, ceux de plusieurs
contrôleurs aussi, jusqu'à **64 par véhicule et par tick** ; au-delà, le surplus est écarté et le journal nomme ton
contrôleur et ton mod. Un nom de corps inconnu, une valeur non finie lèvent. Comme le reste de ses sorties, ils sont
**prédits** chez le conducteur. Un bras tenu à l'horizontale, qui revient quand on le pousse ([ADR-204](../../decisions/ADR-204.md)
D7) :

```java
double angle = vue.source("joint.gond.position");      // positif vers le haut
double vitesse = vue.source("joint.gond.velocity");
double couple = poidsDuBras * Math.cos(angle) - 3000.0 * angle - 370.0 * vitesse;
sortie.torque("bras", new Vec3(0, 0, couple), ControllerOutput.Frame.LOCAL);  // autour de l'axe de la charnière
```

Ce que coûte la lecture des sources — la trame de l'instant, construite à la première lecture — est compté au moteur,
pas à ton contrôleur ; chaque source suivante ne coûte que sa lecture.

`/axion debug forces on` dessine la poussée de chaque propulseur et ces forces, chacune de la couleur de son mod et
nommée par lui ; la longueur d'une flèche dit l'intensité sans la mesurer (1,5 bloc à 500 N, au plus 3). Le client
d'un serveur dédié ne voit que celles du véhicule qu'il conduit.

Il s'enregistre avec le reste de ton contenu, avec le paramètre qu'il lit :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleSpeedLimiter.java:register"
```

**Où il s'attache** — de deux façons :

- **par la fiche**, pour tous les véhicules de ce modèle :

    ```json
    "vehicle": { "controllers": ["example_addon:speed_limiter"] }
    ```

    Une fiche qui nomme un contrôleur qu'aucun mod n'enregistre est refusée au chargement, comme une fiche sans roues
    qui en nommerait un. Huit contrôleurs au plus par véhicule.

- **par l'API**, sur un véhicule seulement : `assembly.vehicle().orElseThrow().attach("example_addon:speed_limiter")`,
  et `detach` pour le retirer. Il est alors sauvegardé avec le véhicule et envoyé aux joueurs.

**Le paramètre de ton mod** (`max_speed`) existe sur un véhicule dès qu'un de tes contrôleurs y est attaché, avec la
base de l'enregistrement : il se règle, se borne et se compose comme ceux d'AXION. Retire le contrôleur, et le
paramètre disparaît ; un modificateur posé dessus est gardé, inactif.

**Son coût est mesuré**, appel par appel. Un appel qui dépasse le budget (`vehicle.controller_budget_ns`, 50 µs par
défaut) ou qui lève une exception compte une faute ; un appel sain efface le compte. Au bout de
`vehicle.controller_strikes` fautes de suite (20), le contrôleur est **désactivé pour la session**, sur tous les
véhicules, et le journal le dit en nommant ton mod (`E-1011`), au serveur comme chez le client qui prédit : les véhicules
roulent alors sans lui. Une exception
écarte aussi tout ce que l'appel avait écrit.

**Ses règles** :

- une fonction de ce qu'il lit, sans état caché : son état vit dans les variables du véhicule ;
- il tourne sur le serveur, entre deux pas de la physique, et chez le client qui prédit son véhicule, d'où la règle
  précédente. Chez ce client, les sources du monde se lisent dans son propre niveau : l'heure et la pluie y sont
  recopiées du serveur, et un rare écart se corrige comme toute fausse prédiction ;
- le mod qui l'enregistre est exigé des joueurs dès qu'une fiche le nomme.

Le GameTest du témoin attache le limiteur au buggy d'exemple, règle sa vitesse maximale et le conduit au tiers des gaz.
Pied au plancher, ses roues arrière patineraient, et le moteur coupé, elles le pousseraient encore jusqu'à rattraper la
vitesse du sol : un limiteur coupe le moteur, pas l'élan des roues :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddonGameTests.java:limiter"
```

`vehicle().drive(entrée)` conduit un véhicule que personne ne conduit — un pilote automatique, un test. Il relâche le
frein de stationnement ; pour tenir le véhicule à l'arrêt, serre le frein à main. Si un joueur tient le volant,
l'appel est refusé et le nomme.

L'entrée n'est pas sauvegardée : c'est une intention de ton mod, pas un état du véhicule — sauvegardée, elle ferait
rouler seul un véhicule dont le mod a disparu. Une assembly déchargée puis relue (chunk rechargé, serveur redémarré)
repart sans entrée, frein de stationnement serré. Redonne-la dans `AssemblyListener.added` quand la cause est `LOADED`.

## 7. Le tester

Un GameTest pose l'objet, le règle, et vérifie :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddonGameTests.java:upgrade"
```

Tu le lances comme les autres GameTests ([Tester ton addon](tester.md)).

## 8. Voir et régler en jeu

La commande `/axion params` montre les paramètres de l'objet que tu vises, et chaque modificateur avec son origine.
Elle demande les droits d'opérateur (niveau 2) :

```text
/axion params @e[type=axion:assembly,limit=1,sort=nearest]
```

```text
AXION ENGINE — example_addon:upgradable_crate : 1 paramètre(s), 2 modificateur(s)
  mass = 150 kg (base 200)
    example_addon:upgradable_crate/ballast add 0 (variable)
    example_addon:stage_one multiply_total -0.25 (api)
```

Ajoute un nom de paramètre pour voir aussi ses bornes. Pour essayer un réglage sans écrire de code :

```text
/axion params @e[type=axion:assembly,limit=1,sort=nearest] set essai:allegement mass add -20
/axion params @e[type=axion:assembly,limit=1,sort=nearest] remove essai:allegement
```

Chaque `set` et chaque `remove` est écrit dans le journal du serveur, avec qui l'a tapé.

Sans paramètre précisé, `/axion params` liste aussi les contrôleurs du véhicule, avec leur mod, leur état et leur
coût mesuré :

```text
  contrôleurs (1) :
    example_addon:speed_limiter (mod example_addon) — actif, <appels> appel(s), moyenne <µs> µs, pire <µs> µs
```

Pour un écran d'améliorations, `Parameters.translationKey(nom)` donne la clé de traduction d'un paramètre :
`axion.parameter.engine.torque`, traduite par AXION ; pour le tien, `example_addon.parameter.max_speed`, que ton mod
traduit dans ses fichiers de langue.

## 9. Sauvegarde, joueurs, mises à jour

- **La sauvegarde** garde les modificateurs posés, dans leur ordre. Au rechargement, chacun se repose par les mêmes
  règles que `modify`.
- **Les joueurs** reçoivent les modificateurs et les variables, pas les valeurs : chacun refait le calcul avec la même
  fiche et obtient exactement les mêmes nombres. Côté client, `parameters()` se lit ; `modify` et `remove` y lèvent
  `IllegalStateException`.
- **Quand ta fiche change** — une plage resserrée, un rapport retiré —, un modificateur sauvegardé que les nouvelles
  bornes refusent n'est pas perdu : il reste posé, inactif, et le journal le dit (`E-7011`). `/axion params` le
  montre, et on peut le retirer.

## 10. Lire sa vitesse, la pousser

Au serveur, ton mod lit la vitesse d'une assembly et lui donne une **impulsion** — un rebond de trampoline, un souffle
d'explosion, une catapulte :

```java
Vec3 vitesse = assembly.linearVelocity();       // m/s, repère du monde
Vec3 rotation = assembly.angularVelocity();     // rad/s autour des axes du monde
assembly.applyImpulse(new Vec3(0, 4000, 0), null);                      // en N·s, au centre de masse
assembly.applyImpulse(new Vec3(2000, 0, 0), assembly.transform().position().add(0, 1, 0));  // en un point : elle tourne
```

- L'impulsion s'applique au **prochain pas physique**, au corps racine, et le réveille. Donnée avant que le moteur ne
  simule l'assembly — juste après `spawn` —, elle attend son premier pas. Sur une assembly suspendue loin de tout
  joueur, elle est sans effet.
- La vitesse est **nulle** pour une assembly endormie, suspendue loin de tout joueur, ou pas encore simulée.
- Côté serveur seulement, sur son thread ; une valeur non finie est refusée.

Pour **pousser en continu** — un propulseur, un vent, un aimant —, donne une force ou un couple à chaque tick :

```java
// Dans un tick du serveur : ils valent le prochain pas physique, à chacun de ses sous-pas, puis s'oublient.
assembly.applyForce(new Vec3(0, 12000, 0), null);   // en newtons, au centre de masse
assembly.applyForce(new Vec3(500, 0, 0), assembly.transform().position().add(0, 0, 2));  // en un point
assembly.applyTorque(new Vec3(0, 800, 0));          // en N·m autour des axes du monde
```

Chacune vise aussi un **corps nommé** de `bodies` : `assembly.bodies()` les liste dans leur ordre, et
`applyImpulse("bras", …)`, `applyForce("bras", …)`, `applyTorque("bras", …)` poussent ce corps seul, le point du monde
ramené à son repère. Un nom inconnu lève en citant les noms de la definition ; `null` vise le corps racine.

Ni les forces ni les impulsions ne sont **prédites** chez un conducteur : sur un véhicule conduit en multijoueur, son
client les découvre par les corrections du serveur, et l'écran se recale — d'autant plus que la poussée est forte et la
latence longue. Pour un effet permanent sur un véhicule conduit, un contrôleur de véhicule, prédit, vaut mieux quand
il suffit (couple aux roues, paramètres).

Redonnée à chaque tick, une force pousse en continu ; donnée une seule fois, elle vaut `F × 0,05` N·s. Elle réveille
le corps ; donnée avant que le moteur ne simule l'assembly, ou à une assembly suspendue, elle se perd.

Un administrateur **change sa taille** : `/axion scale <cible> <facteur>` (de 0,1 à 10) ; sans facteur, la commande dit ce que
l'assembly tient. Ton mod, par l'API :

```java
assembly.setScale(0.5);                      // au serveur ; assembly.scale() relit le facteur demandé
assembly.setScale(0.5, "montmod:retrecir");  // le même, en nommant ta cause ; assembly.scaleCause() la relit
```

`/axion scale <cible>` dit qui a demandé l'échelle tenue : ta cause, `axion:api` pour un `setScale` sans nom,
`axion:admin` pour la commande ([ADR-201](../../decisions/ADR-201.md) D3).

Le facteur **multiplie** l'échelle de la definition ; le moteur relie l'assembly à une variante de sa definition à cette
échelle, au tick suivant, comme à un rechargement : ses occupants gardent leur siège, ses vitesses leur valeur, son corps
racine reste où il est. L'échelle se sauve avec l'assembly. Voir [l'échelle d'une instance](../PHYSICS.md#échelle-dune-instance)
pour les bornes et le plafond de variantes (`content.max_scale_variants`). Un écouteur d'assemblies la reçoit :
`scaled(assembly, from, to)`.

Sa **distance de dessin** et son **biais de LOD** se règlent aussi à l'instance — `/axion view`, ou l'API :

```java
assembly.setRenderDistance(OptionalDouble.of(80));   // au serveur ; vide : celle de la definition
assembly.setLodBias(OptionalInt.of(2));              // de -2 à 3 ; vide : celui de la definition
```

Voir [la distance et le détail d'une assembly](../RENDERING.md#distance-et-détail-dune-assembly), et la portée de
suivi au-delà de laquelle Minecraft n'envoie plus l'assembly.

Un administrateur **nomme** une assembly, comme toute entité : `/axion rename <cible> <nom>`. Le nom s'affiche
au-dessus d'elle et se sauvegarde.

Il la **téléporte** dans son monde, avec ce qui lui est attaché : `/axion tp <cible> <x y z> [lacet]` (avec un lacet,
elle arrive droite et tournée vers lui) ; la commande `/tp` de Minecraft et `Entity#teleportTo` font de même, à l'arrêt ;
ton mod, par l'API :

```java
// La pose du corps racine ; les autres corps et les remorques suivent d'un même mouvement. true : à l'arrêt.
assembly.teleport(new Transform(new Vec3(120.5, 70, -40.5), new Quaternionf(), new Vec3(1, 1, 1)), true);
```

Les ancres aux blocs sont défaites (cause `teleported` pour les écouteurs d'attaches), et ce qui était posé dessus sans
être assis reste sur place. Ses passagers assis partent avec elle. Le chunk d'arrivée se charge, et tant qu'un joueur est à bord elle le tient à chaque
tick (un ticket de chunks de rayon 2, `axion_conducteur`, qui expire trois ticks après son départ) : son conducteur ne perd pas
son véhicule, même si le chargement tarde derrière une téléportation que d'autres joueurs encombrent. Les autres joueurs la voient disparaître et réapparaître, sans
glissade ; une position hors du monde de Minecraft est refusée.

Un administrateur la **fige** : `/axion freeze <cible> [on|off]` ; ton mod : `assembly.setFrozen(true)`. Figée, rien ne
la pousse ni ne la fait tomber, elle porte et bloque comme un décor, son moteur est en pause et rien ne s'y consomme ;
les passagers restent, et le jeu la sauvegarde figée. Son conducteur ne la prédit plus tant qu'elle l'est. Rendue au
moteur, elle repart à l'arrêt.

Le gel se tient **par cause** : l'assembly est figée tant qu'une cause tient, et chacune se retire seule.
`setFrozen(true)` pose la cause `axion:api` et `setFrozen(false)` la retire — elle seule : le gel d'un administrateur ne
saute pas parce qu'un mod rend l'assembly. Pour nommer la tienne :

```java
assembly.freeze("montmod:ascenseur");      // espace:chemin en minuscules, seize causes au plus
assembly.unfreeze("montmod:ascenseur");    // vrai si tu la tenais ; l'assembly repart si c'était la dernière
List<String> causes = assembly.freezeCauses();
```

`/axion freeze <cible> on|off` pose et retire la cause `axion:admin` ; `/axion freeze <cible> causes` dit qui tient le gel,
et `/axion freeze list` dit toutes les figées des mondes chargés, chacune avec ses causes. La cause reste sauvegardée
même si le mod qui l'a posée n'est plus installé : `/axion freeze <cible> off <cause>` retire alors la cause nommée.

Une assembly figée, ton mod la **mène** — un ascenseur, un pont levant, un décor animé :

```java
assembly.setFrozen(true);
// À chaque tick du serveur : la pose où elle arrive au prochain pas physique. Le moteur en déduit sa vitesse, si bien
// qu'elle pousse et porte ce qu'elle rencontre.
Transform ici = assembly.transform();
assembly.setKinematicTransform(new Transform(ici.position().add(0, 0.05, 0), ici.rotation(), ici.scale()));
```

Un **corps nommé** d'une assembly figée se mène seul : `assembly.setKinematicTransform("bras", pose)` l'amène à sa pose au
prochain pas, les autres restent où ils sont — le bras d'un manège ; le corps racine, lui, mène tout l'engin.

Menée sur une assembly dynamique, elle lève `IllegalStateException` : pour la déplacer d'un coup, `teleport`. Menée,
elle porte ce qui se tient dessus et pousse devant elle, sans les blesser, ce que pousse un véhicule qui roule — mobs,
bateaux, wagonnets ; ni les objets au sol, ni les cadres, ni les porte-armures — tant que `physics.entity_push` est
vrai ; un joueur est poussé comme par tout véhicule qui avance.

# L'API Java

L'API (`dev.axion.api`) est ce qu'un mod compile pour parler à AXION. Le contenu courant (véhicules, pièces) se
déclare en JSON, **sans Java** ; l'API sert à ce que le JSON ne dit pas : construire des definitions, agir sur les objets
en jeu, écouter, étendre.

La référence de chaque méthode est la **Javadoc**, publiée avec l'artefact (ton IDE l'affiche). Cette page dit par où
entrer et liste les types.

## La prendre

```groovy
--8<-- "java/addon-temoin/modele/build.gradle:depot"
```

`axion-api` se compile (`compileOnly`) et n'est **jamais embarquée** dans ton JAR : AXION la fournit en jeu. Dans
`mods.toml`, dis la version d'API qu'il te faut et dépends d'AXION ([Versions](addons/versions.md)).

## Y entrer

| Pour | Où |
|---|---|
| Agir en jeu | `AxionApi.get()` (ou `getIfReady()`, vide tant qu'AXION n'est pas prêt) |
| Déclarer du contenu et des extensions | un message inter-mods qui porte un `ContentProvider` |

Les extensions s'enregistrent au chargement des mods, pendant `InterModEnqueueEvent` :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddon.java:constructor"
```

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddon.java:provider"
```

Le `ContentRegistrar` reçu déclare :

| Quoi | Méthode |
|---|---|
| Un dossier de definitions, modèles et registres | `registerFolder("axion/")` |
| Une definition construite en Java, ou le remplacement d'une autre | `register`, `replace` |
| Des correspondances bloc → matériau | `registerBlockMaterials`, `replaceBlockMaterials` |
| Un contrôleur de véhicule, un paramètre réglable | `registerController`, `registerParameter` |
| Une source ou un canal procédural, un widget de tableau de bord | `registerSource`, `registerChannel`, `registerDashboardWidget` |
| Une action, une interaction, une section `custom` d'une definition | `registerAction`, `registerInteraction`, `registerDefinitionSection` |
| Des données envoyées aux clients | `registerSyncedData` |
| Ce que le joueur commande, côté client : AXION ne fournit aucune touche, ton mod rapporte les siennes ([Les entrées](addons/entrees.md)) | `registerInputProvider` |
| Des écouteurs (sièges, chocs, apparition, attaches, interactions, qualité...) | les `register…Listener` |

## Agir sur un véhicule

```java
AxionApi axion = AxionApi.get();
Assembly buggy = axion.assemblies().spawn(
        level, new DefinitionRef(new ResourceLocation("my_addon", "my_buggy")), position, new Quaternionf());

buggy.seat("conducteur", player);                        // asseoir une entité ; à bord, elle change de siège
                                                         // (jugé par SeatListener.allowSwitch)
buggy.variables();                                       // les variables de la definition
buggy.vehicle().ifPresent(vehicle -> {
    vehicle.state();                                     // vitesse, régime, rapport, roues
    vehicle.drive(new DriverInput(1.0, 0, 0, 0, 0, 0));  // gaz, frein, direction, embrayage, frein à main, rapport
});
```

`DriverInput` porte aussi, en trois valeurs de plus, le tangage, le roulis et le lacet, dans [-1, 1]
(`new DriverInput(0, 0, 0, 0, 0, 0, 0.5, 0, -0.25)`, ADR-208 D3) : ils réveillent le véhicule et se lisent par
`vehicle.pitch`, `roll`, `yaw` ; le constructeur à six valeurs les laisse nuls.

`assembly.look("tireur")` rend le regard de l'occupant d'un siège qui le demande (`"look": true`), lacet et tangage en
radians dans le repère du siège (ADR-208 D4) ; vide si le siège est libre, muet ou ne le demande pas.

`AssemblyService` retrouve aussi une assembly depuis son entité (`byEntity`) ou dans un rayon (`inRange`). Pour modifier
un exemplaire (moteur, freins, pneus), voir [Régler un véhicule](addons/regler.md).

`spawn` lève `IllegalStateException`, sans rien créer, quand la dimension compte déjà
[`limits.max_assemblies_per_dimension`](CONFIGURATION.md) assemblies chargées (4096 par défaut) ; le message nomme la
limite. `/axion spawn` et l'objet d'un véhicule s'arrêtent au même plafond.

Un contrôleur, lui, agit à chaque tick de simulation. Le limiteur de vitesse de l'addon témoin :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleSpeedLimiter.java:controller"
```

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleSpeedLimiter.java:register"
```

## Retrouver une assembly, imposer sa vitesse

Au serveur (R-1755), `AxionApi.get().assemblies().byId(uuid)` retrouve une assembly chargée par son `id()`, dans
n'importe quel monde, et `all(level)` énumère celles d'un monde (CAP-114, [ADR-211](../decisions/ADR-211.md) D10).
`assembly.setLinearVelocity(vitesse)` et `setAngularVelocity(rotation)` imposent sa vitesse au prochain pas, en repère
monde ; elle reste bornée par `assembly.speedLimit()` — la vitesse maximale effective, que `forceMaxSpeed(cause, m/s)`
règle au nom d'un mod (voir `PHYSICS.md`, « La vitesse maximale ») — et par 100 rad/s pour la rotation. Les joueurs la
reçoivent dans le snapshot suivant. Un engin tenu devant un chunk pas encore prêt (R-649) reste arrêté quoi qu'on lui impose : la
dernière vitesse demandée qui avance à l'horizontale (0,5 m/s ou plus) devient celle qu'il reprend ; une vitesse seulement verticale (un engin qui arrive et reçoit `(0, -35, 0)`) n'est pas perdue :
il la reprend avec son horizontale d'avant. La redire à chaque tick est sans danger. `assembly.massProperties()` lit ce que le moteur simule au dernier pas, ses corps
dynamiques réunis : la masse en kg, le centre de masse en coordonnées du monde et le tenseur d'inertie autour de lui,
dans le repère du monde (vide tant que l'assembly n'est pas simulée). `speedLimit()` et `massProperties()` se lisent au
serveur sur le thread autoritatif.

**L'échelle des distances d'un engin** (CAP-117, [ADR-207](../decisions/ADR-207.md), précision du 2026-12-17).
`assembly.setDistanceScale(DistanceScale, cause)` donne à une assembly sa propre échelle des distances, qui remplace pour
elle celle de sa dimension (`DistanceScale.NONE` l'en exempte) ; `clearDistanceScale(cause)` la retire,
`ownDistanceScale()` dit celle qui l'emporte (la plus petite des causes), `distanceScaleCauses()` ce que pose chaque cause.
Un ensemble attaché prend la plus petite échelle de ses membres. Sauvegardée, annoncée aux clients ; voir `PHYSICS.md`,
« L'échelle propre à une assembly ». Une fois la dernière échelle propre retirée dans une dimension sans échelle, `distanceScale()` rend 1 au tick suivant.

**Charger la trajectoire d'un engin sans pilote** (CAP-97, [ADR-212](../decisions/ADR-212.md) Q3). Un véhicule piloté par
un joueur fait charger devant lui les chunks de sa course ; un engin sans pilote — véhicule autonome, missile, drone —
le demande : `assembly.requestTrajectoryLoading(ticks)`, de 1 à `Assembly.MAX_TRAJECTORY_LOADING_TICKS` (1 200, une
minute), rend vrai si le serveur l'accorde. La demande se renouvelle avant sa fin, ne survit pas à la sauvegarde, et
`cancelTrajectoryLoading()` la retire ; les chunks tenus expirent alors seuls. Le serveur la refuse quand le chargement
est coupé (`0` à une borne `world.trajectory.*`) ou que `world.trajectory.allow_api` vaut `false`. Tant qu'elle court, l'engin
reste simulé même loin de tout joueur ; finie, il s'endort au-delà de `sim.simulation_radius`. Mêmes bornes que les
véhicules pilotés, au serveur sur le thread autoritatif :

```java
if (!missile.requestTrajectoryLoading(200)) {
    // refusé par le serveur : le missile vole sans terrain chargé devant lui, et s'arrête devant une section non prête
}
```

**Lire jusqu'où le terrain devant un engin est prêt** (CAP-130, [ADR-233](../decisions/ADR-233.md)). Le serveur retient un engin devant un chunk
que le monde ne suit pas (complet, entités chargées : R-649) ; `assembly.terrainAhead(horizon)` dit **avant** jusqu'où c'est prêt :
un `TerrainAhead(horizon, distance, ready)`, la distance en blocs le long de la vitesse horizontale jusqu'au bord du premier chunk non suivi,
`ready` vrai si aucun n'est atteint sur l'horizon (de 0 exclu à `Assembly.MAX_TERRAIN_HORIZON`, 1 024 blocs ; hors de là, `IllegalArgumentException`). C'est
le test de l'attente elle-même, place de l'engin et de son ensemble attaché comprises ; à l'arrêt ou sous `Assembly.MIN_TERRAIN_SPEED` (0,5 m/s) il n'y a rien devant. La lecture
ne ralentit rien : le mod règle sa vitesse par `forceMaxSpeed`. Au serveur sur le thread autoritatif ; le client la refuse (`IllegalStateException`), il ne sait pas quelles entités
le serveur a chargées. Exemple : `docs/guides/addons/vehicule.fr.md`, « Voler très vite sur du terrain neuf ».

**Savoir qu'un engin est retenu** ([ADR-240](../decisions/ADR-240.md) D10) : `assembly.heldByTerrain()` est vrai, au serveur comme chez un client,
tant que le serveur le retient devant ce terrain. AXION le dit déjà au conducteur, discrètement, dans la barre d'action
(`hud.terrain_hold_message` l'éteint) ; un tableau de bord lit la source `vehicle.held` (0 ou 1, schéma 19).

**Lire le régime d'une hélice** ([ADR-204](../decisions/ADR-204.md), amendement A412) : `VehicleView.thrusterRpm(nom)` rend les tr/min de l'arbre
qui mène ce propulseur, au serveur comme chez un client, moteur coupé compris ; vide pour un propulseur `drive: direct`, un nom inconnu, ou une vue qui ne le sait pas.

Le terrain d'une dimension se dit par `AxionApi.get().physics().setDimensionTerrain(dimension,
Optional.of(DimensionTerrain.Terrain.NONE))` : une dimension sans terrain a ses sections non chargées vides (voir
`PHYSICS.md`, « Le vol sans terrain ») ; `dimensionTerrain(level)` lit le terrain en vigueur et sa source.

`assembly.rail()` donne les rails d'un véhicule qui en déclare ([ADR-218](../decisions/ADR-218.md) D10) : `bogies()`,
chacun avec son nom, sur sa voie ou déraillé, sa vitesse, son parcours, la pente et la courbure sous lui ; `place()` le
repose sur la voie la plus proche au prochain pas, `derail()` le fait dérailler. Au serveur, sur le thread autoritatif.
`assembly.railTracks()` donne les voies qu'une assembly porte (`rail_tracks`) : `sections()`, `switches()`,
`sectionActive(nom)`, `switchBranch(nom)` ; `setSection(nom, marche)` et `setSwitch(nom, rang)` règlent ce qu'aucune
source ne commande, réglage gardé par la sauvegarde, et rendent faux pour le reste.

`registrar.registerRailProvider(nom, fournisseur)` fournit des voies que ni Minecraft ni un modèle ne portent (`RailProvider`, pur et déterministe, appelé par section de 16 blocs tenue, aucun chunk chargé) ; `registrar.registerRailListener(écouteur)` suit les sections que les bogies entrent et quittent, leurs poses et leurs déraillements (`RailListener`, au serveur). Voir le guide du véhicule, « Une voie qu'un mod fournit ».

## Ranger ses véhicules dans son onglet

AXION montre déjà chaque véhicule chargé dans son onglet « Véhicules AXION ». Un mod qui les veut avec ses autres objets
demande leur pile à l'API (`AxionApi.vehicleItem`) ; il n'enregistre aucun objet. L'onglet de l'addon témoin :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleGarage.java:tab"
```

Les onglets se reconstruisent quand la liste des véhicules change (rechargement, serveur rejoint). La pile est vide pour
une definition absente ou qui n'est pas un véhicule.

## Les règles

- **Le fil.** Ce qui modifie le monde ou une assembly se fait sur le fil qui fait autorité (le fil du serveur) ; ailleurs,
  `IllegalStateException`. Les lectures rendent des instantanés.
- **Les côtés.** Le serveur fait autorité : la simulation, les variables et les réglages se changent côté serveur.
- **La stabilité.** `@Stable` ne change ni de signature ni ne disparaît dans la série 1.x ; `@Experimental` peut encore
  changer. La CI d'AXION compare l'API à une version de référence à chaque envoi.
- **La version.** `AxionApi.get().version()` ; `ApiVersion.satisfies(requise)`.
- **Pas de recompilation d'AXION.** Un addon ajoute du contenu et du comportement par ces points d'entrée ; il n'a pas à
  toucher aux classes hors de `dev.axion.api`, qui peuvent changer sans prévenir.

## Tous les types

Liste générée depuis les sources (`python tools/docs/api_reference.py`) ; une colonne Stabilité vide est une annotation.

<!-- api:types:debut -->

### `dev.axion.api`

La façade, l'état du moteur, la version.

| Type | Genre | Stabilité | Rôle |
|---|---|---|---|
| `ApiVersion` | record | `@Stable` | Version de l'API publique, en versionnement sémantique. |
| `AxionApi` | interface | `@Experimental` | Façade de l'API publique d'AXION ENGINE. |
| `Experimental` | annotation |  | Marque un élément d'API expérimental. |
| `Internal` | annotation |  | Marque un élément réservé à l'implémentation. |
| `RuntimeState` | enum | `@Experimental` | Où en est le moteur. |
| `Stable` | annotation |  | Marque un élément d'API stable. |
| `StateCause` | record | `@Experimental` | Une cause de l'état du moteur. |

### `dev.axion.api.content`

Déclarer du contenu et lire ce qui est chargé.

| Type | Genre | Stabilité | Rôle |
|---|---|---|---|
| `AxionContent` | class | `@Experimental` | Les noms qu'un mod emploie pour envoyer son contenu à AXION par les communications entre mods de Forge. |
| `BlockMaterialMapping` | record | `@Experimental` | Des correspondances bloc vers matériau physique écrites en Java : ce que dit un fichier `block_materials/<nom>.json`. |
| `ChannelOutput` | record | `@Experimental` | Ce qu'une piste procédurale remet au canal d'un mod, à une image (`ChannelSink`). |
| `ChannelSink` | interface | `@Experimental` | Le canal d'un mod (`ContentRegistrar.registerChannel`) : au schéma 10, une piste `procedural` le nomme en `channel`, sans axe. |
| `CollisionGroup` | record | `@Experimental` | Un groupe de collision qu'un mod déclare. |
| `CommandAuthorizer` | interface | `@Experimental` | Dit qui peut lancer les commandes d'AXION : un mod de rangs ou de permissions, ou un serveur qui a ses propres règles, répond à la place du niveau d'opérateur de Minecraft. |
| `ContentKind` | enum | `@Experimental` | Les familles de contenu qu'un mod enregistre auprès d'AXION. |
| `ContentProvider` | interface | `@Experimental` | Le contenu d'un mod, tel qu'il le déclare à AXION. |
| `ContentQuery` | interface | `@Experimental` | Ce qu'AXION a fait du contenu enregistré : quelles definitions sont chargées, et pourquoi une autre a été refusée. |
| `ContentRegistrar` | interface | `@Experimental` | Ce que reçoit un `ContentProvider` : le moyen de déclarer à AXION le contenu de son mod. |
| `DefinitionBuilder` | class | `@Experimental` | Le builder d'une definition : une méthode par champ du schéma 22, dont il est généré. |
| `DefinitionDescription` | record | `@Experimental` | Ce qu'une definition chargée déclare, tel que son document l'écrit : un mod s'y adapte sans lire de fichier. |
| `DefinitionDocument` | class | `@Experimental` | Une definition construite en Java : le même document qu'un fichier JSON de definition, sous forme d'arbre de valeurs, sans dépendance. |
| `DefinitionRef` | record | `@Stable` | Référence à une definition data-driven, par son identifiant. |
| `DefinitionSection` | record | `@Experimental` | Une section d'extension d'une definition : une entrée de `custom`, à la racine ou, au schéma 10, dans une pièce. |
| `RegistryEntry` | record | `@Experimental` | Une entrée résolue d'un registre de contenu : un matériau physique ou un pneu, avec les valeurs qu'AXION applique — parents hérités, valeurs par défaut et surcharges de l'administrateur comprises. |
| `SectionValidator` | interface | `@Experimental` | Juge les sections d'extension d'un mod (`ContentRegistrar#registerDefinitionSection`). |

### `dev.axion.api.assembly`

Les objets en jeu : créer, lire, agir, écouter.

| Type | Genre | Stabilité | Rôle |
|---|---|---|---|
| `ActionHandler` | interface | `@Experimental` | Une action qu'un mod ajoute à la liste fermée d'une definition : une étape `{"<modId>:<nom>": {…}}` de la liste `actions` d'une interaction, jouée à son rang, au même tick que les autres. |
| `AnimationControl` | interface | `@Stable` | Pilotage des animations d'une assembly. |
| `Assembly` | interface | `@Experimental` | Une assembly runtime : l'objet AXION derrière une `AxionEntity`. |
| `AssemblyListener` | interface | `@Experimental` | Suit, au serveur, l'apparition, la disparition, le changement d'échelle et le contact avec un fluide des assemblies : un registre de véhicules, un garage, une plaque, une gerbe. |
| `AssemblyService` | interface | `@Experimental` | Création et recherche d'assemblies. |
| `CarryListener` | interface | `@Experimental` | Suit, au serveur, ce qui monte sur une assembly et en descend : un joueur ou une entité posés sur un de ses corps, qu'elle porte. |
| `Contact` | record | `@Experimental` | Un choc d'une assembly, tel que le moteur le rapporte à ses écouteurs. |
| `ContactListener` | interface | `@Experimental` | Suit, au serveur, les chocs des assemblies : un son de choc, des points de police, une amende. |
| `ContentEventListener` | interface | `@Experimental` | Reçoit les événements de contenu des assemblies : ceux qu'une definition déclare dans `events` et qu'émettent une action `emit_event`, une interaction, ou un mod par `Assembly#emit`. |
| `CustomData` | interface | `@Stable` | Données personnalisées qu'un mod tiers attache à une assembly. |
| `DriverInputListener` | interface | `@Experimental` | Observe, au serveur, ce que le conducteur d'une assembly commande : un limiteur, un frein de parc automatique, un journal. |
| `Energy` | interface | `@Experimental` | L'énergie d'un véhicule : ses réserves, telles que le natif les simule — il brûle celle du moteur, décharge et recharge celle du démarreur, arrête le moteur au réservoir vide. |
| `EnergyStore` | interface | `@Experimental` | Une réserve d'énergie d'une assembly : ce que sa definition nomme dans `energy.stores` — au schéma 7, `fuel` et `battery`. |
| `FluidContact` | record | `@Experimental` | Le contact d'un corps d'assembly avec un fluide, tel que le serveur le rapporte à ses écouteurs (`AssemblyListener#fluidContact`) : le moment où une coque touche l'eau, ou la quitte. |
| `InteractionHandler` | interface | `@Experimental` | Une interaction qu'un mod ajoute à la liste fermée d'une definition : une entrée `interaction` dont l'`action` est `<modId>:<nom>`, ou `open_container`, qu'AXION délègue à l'interaction de ce nom qu'un mod enregistre. |
| `InteractionListener` | interface | `@Experimental` | Suit les interactions des assemblies au serveur, et peut en refuser : le clic d'un joueur sur un node qui porte une interaction de la definition. |
| `JointCommand` | record | `@Experimental` | Une commande d'un moteur de joint. |
| `JointResult` | enum | `@Experimental` | Ce qu'est devenue une demande sur un joint (`Joints#drive`, `Joints#release`). |
| `JointView` | record | `@Experimental` | Un joint d'une assembly à un instant. |
| `Joints` | interface | `@Experimental` | Les joints d'une assembly et la commande de leurs moteurs. |
| `Launch` | record | `@Experimental` | Comment une assembly naît depuis un porteur : elle apparaît à la vitesse de son porteur en un point, plus une vitesse de départ, avec ou sans collision écartée le temps de s'en dégager. |
| `Loads` | interface | `@Experimental` | Les charges portées d'une assembly : ce que le jeu représente autrement que par un corps — la terre d'un godet, le contenu d'une benne, un inventaire — et qui doit peser. |
| `Modifier` | record | `@Experimental` | Un modificateur : ce qu'une cause fait à un paramètre d'une instance. |
| `Nodes` | interface | `@Experimental` | L'état des nodes d'une assembly, par leur nom dans le modèle : ce que les actions d'interaction font, un mod le fait ici, avec les mêmes bornes, la même sauvegarde (`axion:nodes`) et la même réplication aux joueurs. |
| `Parameters` | interface | `@Experimental` | Les paramètres réglables d'une assembly : des grandeurs de sa definition — sa masse, le couple de son moteur, ses freins, l'adhérence de ses pneus… — qu'une instance règle à chaud, sans toucher aux autres instances. |
| `Seat` | record | `@Experimental` | Un siège d'une assembly, tel que sa definition le déclare, avec ce qu'il règle du dessin de son occupant. |
| `SeatListener` | interface | `@Experimental` | Suit les sièges des assemblies au serveur, et peut refuser qu'on y monte ou qu'on en descende. |
| `SeatLook` | record | `@Experimental` | Le regard de l'occupant d'un siège, dans le repère du siège, à la précision de seize bits où il part sur le réseau. |
| `SeatResult` | record | `@Experimental` | Ce qu'est devenue une demande d'asseoir une entité à un siège (`Assembly#seat`). |
| `Socket` | interface | `@Experimental` | La place dans le monde d'un socket qu'une definition déclare : où attacher, dessiner ou faire partir quelque chose. |
| `SyncedDataListener` | interface | `@Experimental` | Prévenu, chez le client, des données d'un mod que le serveur lui envoie. |
| `TerrainAhead` | record | `@Experimental` | Jusqu'où le terrain devant un engin est prêt : la distance, le long de sa vitesse, avant le premier chunk que le monde ne suivrait pas, au sens de R-649. |
| `ThrusterIngestListener` | interface | `@Experimental` | Suit, au serveur, ce que l'aspiration d'un propulseur avale : une entité ou un item que le cône d'`intake` a tiré jusqu'au disque d'entrée. |
| `Transform` | record | `@Stable` | Position, orientation et échelle d'une assembly ou d'un node dans le monde. |
| `Variables` | interface | `@Experimental` | Les variables de contenu d'une assembly : celles que sa definition déclare, par instance, que les commandes liées des sièges, les interactions et l'API écrivent, et qu'une piste procédurale lit comme `var.<nom>`. |

### `dev.axion.api.vehicle`

Les véhicules : état, conduite, contrôleurs.

| Type | Genre | Stabilité | Rôle |
|---|---|---|---|
| `AddonSource` | interface | `@Experimental` | La source procédurale d'un mod (`ContentRegistrar.registerSource`) : au schéma 10, une definition la nomme `<modId>:<nom>` partout où une source se nomme — pistes et portes, jauges et voyants, poids d'une couche —, et `Assembly.source` et `VehicleView.source` la lisent. |
| `BalanceView` | record | `@Experimental` | L'équilibre d'un deux-roues au début d'un tick : les mêmes valeurs que les sources `balance.fallen` et `balance.lean_target`, typées. |
| `BodyView` | interface | `@Experimental` | L'état d'un corps d'un véhicule au début d'un tick : ce qu'un contrôleur lit de son attitude, de ses vitesses et de son environnement — les mêmes valeurs que les sources `body.*`, typées. |
| `ControllerOutput` | interface | `@Experimental` | Ce qu'un contrôleur écrit pour un tick : valable pendant son appel seulement. |
| `DriverInput` | record | `@Experimental` | Ce qui conduit un véhicule : celle d'un joueur au volant, ou celle qu'un mod pose (`VehicleControl#drive`). |
| `LegListener` | interface | `@Experimental` | Écoute les pieds d'un marcheur qui se posent et se lèvent : le bruit d'un pas, la poussière d'un sol, une trace. |
| `LegsView` | record | `@Experimental` | Les pattes d'un marcheur au début d'un tick : les mêmes valeurs que les sources `legs.gait`, `legs.speed` et `leg.<nom>.*`, typées. |
| `Rail` | interface | `@Experimental` | Les rails d'un véhicule : ses bogies tels que le dernier pas les a laissés — les mêmes valeurs que les sources `rail.on_track` et `bogie.<nom>.*` —, et deux gestes. |
| `RailListener` | interface | `@Experimental` | Suit, au serveur, ce que les bogies d'un véhicule sur rails vivent : une section de voie dont ils entrent en marche ou sortent, une voie qu'ils prennent ou quittent, un déraillement. |
| `RailProvider` | interface | `@Experimental` | Une source de voie qu'un mod fournit (tranche 4) : un câble, un monorail, une voie générée, ce qu'aucun bloc de rail ne dit. |
| `RailTracks` | interface | `@Experimental` | Les voies qu'une assembly porte : ses sections commandées et ses aiguillages, qui se lisent et, sans source qui les commande, se règlent. |
| `TrackView` | record | `@Experimental` | Une chenille d'un véhicule au début d'un tick : les mêmes valeurs que les sources `track.<nom>.*` et `road_wheel.<node>.compression`. |
| `VehicleControl` | interface | `@Experimental` | Un véhicule vu par l'API, rendu par `dev.axion.api.assembly.Assembly#vehicle()` : son état, ses contrôleurs, et son pilotage par un mod. |
| `VehicleController` | interface | `@Experimental` | Un contrôleur de véhicule (registre `axion:vehicle_controller`) : à chaque tick, il lit l'état du véhicule au début du tick et écrit ses sorties — des modificateurs pour ce tick, le couple de chaque roue, des variables. |
| `VehicleView` | interface | `@Experimental` | L'état d'un véhicule au début d'un tick : ce que ses contrôleurs lisent, et ce que `VehicleControl#state()` rend. |
| `WheelView` | interface | `@Experimental` | L'état d'une roue au début d'un tick : ce qu'un contrôleur en lit. |

### `dev.axion.api.attach`

Les attaches.

| Type | Genre | Stabilité | Rôle |
|---|---|---|---|
| `AttachResult` | record | `@Experimental` | Ce qu'est devenue une demande d'attache. |
| `AttachmentListener` | interface | `@Experimental` | Suit les attaches du serveur, et peut en refuser. |
| `Attachments` | interface | `@Experimental` | Les attaches d'une assembly : celles de ses sockets, qu'elle soit d'un côté ou de l'autre. |
| `Release` | record | `@Experimental` | Comment une charge quitte son porteur : ce que `Attachments#detach(String, Release)` et `Launch` ajoutent au simple fait de défaire une attache. |

### `dev.axion.api.physics`

Les requêtes physiques.

| Type | Genre | Stabilité | Rôle |
|---|---|---|---|
| `BoxHit` | record | `@Experimental` | Ce qu'une boîte touche d'une assembly : le résultat de `PhysicsService#overlap` ou de `PhysicsService#sweep`. |
| `DimensionEnvironment` | record | `@Experimental` | L'environnement d'une dimension : sa gravité, son vent et son air. |
| `DimensionEnvironmentSetting` | record | `@Experimental` | L'environnement en vigueur dans une dimension, et la source de chacun de ses champs. |
| `DimensionSpeedCap` | record | `@Experimental` | Le plafond de vitesse en vigueur dans une dimension, et la source qui l'a posé : aucune assembly de la dimension n'y va plus vite, quoi que disent sa definition, le fichier par type ou l'API. |
| `DimensionTerrain` | record | `@Experimental` | Ce qu'une dimension a de terrain, pour une section dont le chunk n'est pas chargé. |
| `DistanceScale` | record | `@Experimental` | L'échelle des distances d'une dimension : ce qu'un engin éloigné de tout parcourt en blocs est sa vitesse réelle divisée par `scale()`. |
| `DistanceScaleSetting` | record | `@Experimental` | Le réglage de l'échelle des distances en vigueur dans une dimension, et la source qui l'a posé. |
| `EnvironmentSample` | record | `@Experimental` | Ce qu'est l'environnement en un point, à un instant : celui de la dimension, ses rafales et les zones des mods comprises. |
| `EnvironmentZone` | record | `@Experimental` | Une zone d'environnement qu'un mod déclare dans une dimension : une boîte, une sphère ou toute la dimension, avec un fondu en bord, qui change ce que la physique y lit — vent, rafales, densité et température de l'air, gravité, pluie, mouillé et adhérence du sol. |
| `EnvironmentZones` | interface | `@Experimental` | Les zones d'environnement d'une dimension, que les mods déclarent : un mod de météo y pose ses orages, un mod de saisons son hiver. |
| `FluidDensitySetting` | record | `@Experimental` | La masse volumique en vigueur d'un fluide, et la source qui l'a posée. |
| `MassProperties` | record | `@Experimental` | La masse d'une assembly, ses corps dynamiques réunis : ce que le moteur simule, densités des pièces ou masse déclarée, réglages d'instance compris. |
| `PhysicsService` | interface | `@Experimental` | Les requêtes physiques d'un mod contre les assemblies : ce que Minecraft ne sait pas voir, leur collision étant faite de leurs formes et non d'une boîte. |
| `RayExclusion` | enum | `@Experimental` | Ce qu'un rayon traverse quand il exclut une assembly. |
| `RayHit` | record | `@Experimental` | Ce qu'un rayon a touché. |
| `SpeedLimit` | record | `@Experimental` | La vitesse maximale effective d'une assembly, et la source qui la donne. |

### `dev.axion.api.hud`

Le tableau de bord.

| Type | Genre | Stabilité | Rôle |
|---|---|---|---|
| `DashboardCanvas` | interface | `@Experimental` | La toile d'un widget du tableau de bord : son rectangle à l'écran, en pixels de l'interface de Minecraft, origine en haut à gauche, à l'échelle que le joueur a choisie (`hud.dashboard_scale`). |
| `DashboardWidget` | interface | `@Experimental` | Un widget du tableau de bord : ce qu'un addon dessine à l'écran du joueur assis dans un véhicule dont la definition le nomme (`dashboard.widgets`). |

### `dev.axion.api.input`

Les entrées du joueur : AXION ne fournit aucune touche.

| Type | Genre | Stabilité | Rôle |
|---|---|---|---|
| `InputAction` | enum | `@Experimental` | Les actions que le joueur assis déclenche d'un appui, et que le moteur compte : un `InputFrame` dit combien d'appuis chacune a reçus depuis le tick d'avant (`InputFrame#press(InputAction, int)`). |
| `InputFrame` | class | `@Experimental` | Ce que le joueur commande à un tick du client : les entrées qu'un `InputProvider` remplit, et que le moteur lit. |
| `InputProvider` | interface | `@Experimental` | Une source d'entrées pour les véhicules : ce qu'un mod rapporte à AXION de ce que le joueur assis commande. |

### `dev.axion.api.quality`

La qualité.

| Type | Genre | Stabilité | Rôle |
|---|---|---|---|
| `QualityForceResult` | record | `@Experimental` | Ce qu'est devenue une demande de niveau de qualité. |
| `QualityHold` | interface | `@Experimental` | Un niveau de qualité qu'un mod tient chez ce joueur, jusqu'à ce qu'il le rende. |
| `QualityListener` | interface | `@Experimental` | Apprend chaque changement de qualité : un niveau ou un cran de rendu chez un joueur, un palier de la simulation. |
| `QualityProfile` | record | `@Experimental` | Ce que la qualité vaut, et pourquoi : le niveau de chaque sous-système livré, les crans de dégradation du rendu et le palier de la simulation. |
| `RenderQuality` | record | `@Experimental` | Les crans de dégradation du rendu chez ce joueur : ce que le gouverneur a retiré pour tenir son budget de préparation, dans l'ordre. |
| `SimulationQuality` | record | `@Experimental` | Le palier de dégradation de la simulation : le serveur le décide, un client n'a que celui de sa propre simulation. |
| `SubsystemQuality` | record | `@Experimental` | Le niveau d'un sous-système chez ce joueur. |

### `dev.axion.api.damage`

La description d'un impact.

| Type | Genre | Stabilité | Rôle |
|---|---|---|---|
| `DamageEvent` | interface | `@Experimental` | Un impact entré par Java, soumis aux écouteurs avant d'aller au natif. |
| `DamageListener` | interface | `@Experimental` | Juge et suit le dommage des assemblies, et peut le refuser ou le réduire. |
| `DamageOutcome` | record | `@Experimental` | Ce qu'un impact a fait : la matière d'un mod d'armes. |
| `DamageRecord` | record | `@Experimental` | Une ligne du journal des gros dégâts : une part qui a absorbé plus que `damage.log_threshold_energy`. |
| `DamageService` | interface | `@Experimental` | Le dommage vu d'un mod : appliquer un impact à une assembly et en lire le résultat, lire et poser la santé de ses parts, la réparer, relire le journal des gros dégâts. |
| `DamageTicket` | interface | `@Experimental` | Le résultat à venir d'un impact de `DamageService#apply` : le dommage répond à la fin du tick, une fois les parts réparties. |
| `DeformationView` | interface | `@Experimental` | La tôle d'une assembly vue d'un mod : où elle est partie, et de quoi la redresser. |
| `ImpactFlag` | enum | `@Stable` | Nature d'un impact (`ImpactSpec.Builder#flags`). |
| `ImpactSource` | interface | `@Stable` | Origine d'un impact, portée par un `ImpactSpec`. |
| `ImpactSpec` | interface | `@Stable` | Description d'un impact physique. |
| `ImpactSpecFactory` | interface | `@Stable` | Fabrique de constructeurs d'`ImpactSpec`, fournie par l'implémentation. |
| `PartHit` | record | `@Experimental` | Une part touchée par un impact : son nom dans la definition, l'étape d'avant et d'après, sa santé après, et l'énergie qu'elle a absorbée. |
| `PartView` | record | `@Experimental` | L'état d'une part d'assembly : son nom dans la definition, sa santé, son étape. |
| `RegionView` | record | `@Experimental` | Ce qu'une région de tôle montre : la grille de nœuds que les chocs déplacent, et de combien. |

### `dev.axion.api.diag`

Le diagnostic.

| Type | Genre | Stabilité | Rôle |
|---|---|---|---|
| `Diagnostics` | interface | `@Experimental` | Ce que le moteur dit de lui-même : ses erreurs récentes et ses métriques, pour ce processus — le serveur, le client, ou les deux en solo. |
| `ErrorReport` | record | `@Experimental` | Une erreur qu'AXION a journalisée. |
| `MetricReading` | record | `@Experimental` | La valeur d'une métrique au moment de l'appel. |

### `dev.axion.api.testing`

Les tests d'un addon.

| Type | Genre | Stabilité | Rôle |
|---|---|---|---|
| `AxionGameTests` | class | `@Experimental` | Les aides aux GameTests d'un addon : un addon teste son contenu dans un vrai serveur de GameTests, par l'API publique seule. |

<!-- api:types:fin -->

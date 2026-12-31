# Écouter et refuser un geste

Ton mod peut suivre ce que les joueurs font avec les assemblies — s'asseoir, descendre, cliquer sur une
interaction — et **refuser** un geste avant qu'il ait lieu : une voiture fermée à clé, un siège réservé à un
grade, un bouton qu'on ne presse qu'une fois ([ADR-174](../../decisions/ADR-174.md)). Les attaches ont leur propre
écouteur, décrit dans [Attaches](attaches.md).

## Enregistrer un écouteur

Comme un contrôleur, un écouteur s'enregistre avec le reste de ton contenu :

```java
registrar.registerSeatListener(new SeatListener() {
    @Override
    public String allowEnter(Assembly assembly, String seat, Entity passenger) {
        boolean ferme = assembly.variables().getBoolean("verrouillee");
        return ferme && seat.equals("conducteur") ? "monmod.voiture.fermee" : null;
    }

    @Override
    public void exited(Assembly assembly, String seat, Entity passenger, String cause) {
        // cause : « dismounted » (il est descendu), « ejected » (AXION l'a fait descendre) ou « switched » (il a
        // changé de siège, voir plus bas)
    }
});

registrar.registerInteractionListener(new InteractionListener() {
    @Override
    public String allow(Assembly assembly, String node, Player player, String action) {
        return node.equals("coffre") && !player.isCreative() ? "monmod.coffre.reserve" : null;
    }
});
```

- **Juger** : `allowEnter`, `allowExit` (une descente voulue) et `allow` (une interaction) rendent `null` pour
  laisser faire, ou la **clé de traduction** de la raison. Le joueur la lit dans la barre d'action ; le journal du
  serveur nomme ton mod.
- **Suivre** : `entered`, `exited` et `interacted` arrivent après coup.
- Chaque méthode a un défaut : ne redéfinis que ce qui t'intéresse.

## Changer de siège

Un passager qui clique sur un autre siège de la même assembly, ou que ton mod change de place par
`assembly.seat(nom, passager)`, passe par les écouteurs comme une montée (ADR-174, précision du 2026-12-17) :

- `allowSwitch(assembly, de, vers, passager)` le juge ; par défaut, il appelle `allowEnter(assembly, vers, passager)` :
  un siège que tu réserves par `allowEnter` l'est aussi contre un passager déjà à bord. Un refus le laisse à sa place,
  et `seat` rend `REFUSED`.
- `switched(assembly, de, vers, passager)` le dit ; par défaut, il appelle `exited(…, de, …, "switched")` puis
  `entered(…, vers, …)` : qui suit l'occupation par ces deux méthodes reste juste sans rien ajouter.
- Quand la reliure d'une definition renomme ou retire un siège, son occupant change de place : `switched` le dit, sans
  refus possible ; celui qui n'y trouve plus de place est éjecté (`exited`, cause `ejected`). Un passager monté avant que la definition ne soit compilée reçoit `entered` quand il trouve son siège.
- Aucune commande ne change un passager de siège : `/ride` refuse une entité déjà montée.

## Les règles

- Les écouteurs sont appelés **au serveur**, sur son thread, dans l'ordre des mods puis de leur enregistrement. Le
  **premier refus l'emporte**.
- Une **éjection** ne se refuse pas : un siège qui disparaît, la mort du passager (R-712). L'écouteur en est
  seulement prévenu, avec la cause `ejected`.
- Une **exception** est journalisée en nommant ton mod, et ne refuse rien. Après `content.listener_strikes`
  exceptions de suite (20), l'écouteur est **désactivé pour la session** (`E-1012`).

## La vie d'une assembly, ses chocs, son conducteur

Trois écouteurs de plus, au serveur ([ADR-187](../../decisions/ADR-187.md)) :

```java
registrar.registerAssemblyListener(new AssemblyListener() {
    @Override
    public void added(Assembly assembly, Cause cause) {
        // CREATED : apparue (commande, API, objet) ; LOADED : relue d'une sauvegarde
    }

    @Override
    public void removed(Assembly assembly, Cause cause) {
        // DESTROYED, UNLOADED (son chunk se décharge, son monde se ferme) ou LEFT_DIMENSION ; encore lisible
    }

    @Override
    public void scaled(Assembly assembly, double from, double to) {
        // setScale ou /axion scale : l'assembly lit déjà le facteur `to`, son corps est recréé au tick suivant (ADR-189)
    }

    @Override
    public void fluidContact(Assembly assembly, FluidContact contact) {
        // ENTERED ou LEFT : un corps vient de toucher l'eau, ou de la quitter ; vitesse, point, masse volumique du fluide
    }
});

registrar.registerContactListener(new ContactListener() {
    @Override
    public double minimumImpulse() {
        return 2000.0; // N·s : en dessous, ce choc ne t'intéresse pas
    }

    @Override
    public void contact(Assembly assembly, Contact contact) {
        // contact.kind() : ASSEMBLY, ENTITY ou WORLD ; point, normale, impulsion, vitesse d'approche
    }
});

registrar.registerDriverInputListener(new DriverInputListener() {
    @Override
    public void driverInput(Assembly assembly, ServerPlayer driver, DriverInput input) {
        // à chaque changement de l'entrée du siège conducteur ; jamais deux fois la même
    }
});
```

- Un choc entre deux assemblies est dit **aux deux**, de normales opposées. `minimumImpulse` se juge avant tout calcul :
  sans écouteur de chocs, le moteur ne calcule rien de plus.
- L'écouteur du conducteur **observe**. Pour agir sur le véhicule, utilise un contrôleur ou une variable
  ([Régler](regler.md)), qui sont prédits chez le conducteur : une entrée modifiée ici ne le serait pas, et il serait
  corrigé en boucle.
- **Chaque sortie est dite une fois et une seule**, avec sa cause : `DESTROYED` (`/kill`, `remove()`, tuée ou retirée),
  `UNLOADED` (son chunk se décharge, le joueur qui l'emporte s'en va, son monde se ferme — l'arrêt du serveur compris)
  ou `LEFT_DIMENSION`. Chaque `added` a donc son `removed` : un registre peut s'y fier.
- **Le contact avec un fluide** (ADR-213, CAP-84) se dit au passage de la part immergée d'un corps par 0 — jamais à
  l'état : une coque qui flotte n'en redit rien. L'événement porte la vitesse du corps à ce tick (de quoi régler la gerbe, le
  son ou l'embrun sur la force de l'entrée dans l'eau), son point, la masse volumique du fluide et la part immergée. C'est
  le **déclencheur** : le moteur ne dessine ni gerbe ni sillage, un mod ou le système d'effets le fait de son côté.
- Une assembly que le serveur cesse seulement de suivre n'est pas sortie : ni `removed`, ni `added` quand il la suit de
  nouveau.
- À `UNLOADED` par son chunk, ses données sont déjà écrites sur le disque et son corps de simulation est rendu : lis-la,
  mais écris ses données quand elles changent, pas là.
- **Un monde qui se ferme en cours de partie ne reste pas retenu** (ADR-226, R-2411). Un mod de dimensions éphémères ferme un
  monde dans l'ordre de l'arrêt du serveur (`LevelEvent.Unload`, puis `close`) : AXION rend alors ses corps au natif et oublie
  ses assemblies — registre, files de création, index, portages, liens —, de sorte que rien d'AXION ne garde le `ServerLevel`
  et que le ramasse-miettes le prend. Ton écouteur y a sa part : ne garde pas les `Assembly` d'un monde au-delà de leur
  `removed(…, UNLOADED)`, qui est dit pour chacune à cet instant ; une `Assembly` gardée garde son monde.
- Une assembly qui change de monde est dite `LEFT_DIMENSION`, puis `CREATED` dans l'autre : son UUID la reconnaît.

## Juger le dommage et ouvrir les commandes

Un `DamageListener` voit les impacts qui entrent par Java et les juge un à un : `event.scale(0,5)` réduit, `event.cancel()` refuse, jamais l'inverse. Pour les
chocs que le natif résout seul, il répond par un facteur par assembly et par tick :

```java
registrar.registerDamageListener(new DamageListener() {
    @Override
    public void impact(DamageEvent event) {
        if (estProtegee(event.assembly())) {
            event.cancel();
        }
    }

    @Override
    public boolean judgesPhysicalImpacts() { return true; }

    @Override
    public float physicalFactor(Assembly assembly) { return estProtegee(assembly) ? 0f : 1f; }

    @Override
    public void heavyDamage(DamageRecord record) { /* un gros dégât, avec son auteur */ }

    @Override
    public void stageChanged(Assembly assembly, DamageRecord record) { /* une part change d'étape, dans un sens ou l'autre */ }

    @Override
    public void deformed(Assembly assembly) { /* sa tôle vient de plier : assembly.deformation() dit où */ }
});
```

Un mod de rangs ouvre les commandes d'AXION à ses joueurs par `registrar.registerCommandAuthorizer((source, command) -> Optional.of(...))`; vide, c'est Forge qui décide.
Le détail est dans [Les chocs et le dommage](../DAMAGE.md).

## Les événements de contenu

Une definition déclare ses événements au schéma 7, et à qui chacun part :

```json
"events": {
  "klaxon": { "replicate": "occupants" },
  "portiere_claque": { "replicate": "all" },
  "compteur": { "replicate": "none" }
}
```

Ils s'émettent par l'action `{ "emit_event": { "event": "portiere_claque", "value": 1 } }` d'une liste
d'interaction, par une interaction `"action": "emit_event", "event": "klaxon"`, ou par ton mod :
`assembly.emit("klaxon", 1.0)`. Un événement que la definition ne déclare pas est refusé, en se nommant.

```java
registrar.registerContentEventListener(new ContentEventListener() {
    @Override
    public void onEvent(Assembly assembly, String event, double value) {
        // au serveur, au tick de l'émission
    }

    @Override
    public void onClientEvent(Entity assembly, String event, double value) {
        // chez un client à qui l'événement part : un son, des particules
    }
});
```

- `replicate` : `all` (par défaut) aux joueurs qui suivent l'assembly, `occupants` à ses seuls occupants, `none` au
  serveur seul.
- Un événement est un **instant** : il ne se sauvegarde pas. Pour un état qui dure, prends une variable.
- Un joueur en reçoit au plus `net.events_per_player_tick` par tick (16).

## Les capteurs

Un capteur est un volume posé à un node, qui ne bloque rien et voit entrer et sortir les autres assemblies et les
entités (joueurs, créatures). Au schéma 7 ([ADR-174](../../decisions/ADR-174.md) D5) :

```json
"sensors": [
  { "name": "porte", "node": "seuil", "shape": "box", "size": [1.0, 2.0, 0.2] },
  { "name": "sas", "node": "seuil", "shape": "sphere", "radius": 1.5, "replicate": "occupants" }
]
```

- Une boîte a sa taille entière (`size`), une sphère son rayon (`radius`), en blocs ; 16 capteurs au plus.
- Chaque capteur déclare deux événements, `sensor.porte.enter` et `sensor.porte.exit`, de valeur le nombre de ce qui
  y est après le changement ; `replicate` dit à qui ils partent, comme pour un événement déclaré. Un `trigger` les nomme
  (`event:sensor.porte.enter`), ton écouteur les reçoit comme les autres.
- La source `sensor.porte.count` lit ce que le capteur compte, au serveur comme au client.
- Les autres corps de la même assembly n'y comptent pas, ni le terrain. Une assembly qui disparaît dedans en sort.
- Quand le corps de l'assembly est recréé sans qu'elle quitte le monde — son tronçon cesse d'être suivi puis revient,
  ou une reliure la reconstruit —, ses capteurs gardent ce qu'ils tenaient : ce qui y est encore n'y rentre pas une
  seconde fois, ce qui est parti entre-temps en sort au premier pas du corps neuf. Une assembly relue d'une sauvegarde
  part de capteurs vides, et ce qui y est y entre.

## Ajouter une action ou une interaction

Les actions et les interactions d'une definition sont des listes fermées ; ton mod les étend
([ADR-174](../../decisions/ADR-174.md) D6) :

```java
registrar.registerAction("klaxon_long", (assembly, parametres, acteur) -> {
    // au serveur, au rang de l'action dans la liste, au même tick que les autres
});
registrar.registerInteraction("coffre", (assembly, node, joueur, parametres) -> {
    // ouvre ton menu ; vrai si l'interaction a eu son effet
    return true;
});
```

La definition les nomme par `<modId>:<nom>`, au schéma 7 — une action comme une étape de `actions`, une interaction
dans son `action`, avec ses `parameters` :

```json
{ "node": "malle", "action": "monmod:coffre", "parameters": { "taille": 27 },
  "actions": [ { "monmod:klaxon_long": { "duree": 2 } }, { "hide_node": "verrou" } ] }
```

- Les paramètres arrivent tels que la definition les donne : objets en `Map`, tableaux en `List`, nombres en `Double`.
- Une action ou une interaction que rien n'enregistre avertit au chargement, sans refuser la definition, et ne fait
  rien. Le mod qui la livre devient exigé des joueurs, comme pour un contrôleur.
- **`open_container`** : AXION n'a pas d'inventaire. Enregistre l'interaction `open_container`, et ton mod tient celle
  de toutes les definitions ; sans mod, elle avertit.
- Une exception n'interrompt rien ; `content.listener_strikes` exceptions de suite désactivent l'action pour la
  session (`E-1012`), comme un écouteur.
- **Qui est dans un capteur** : `assembly.sensorOccupants("porte")` rend les entités et les assemblies qui y sont ; les
  événements du capteur ne disent que leur nombre.

## Vos propres sections dans une definition

`custom` accepte ce que vous voulez, à la racine d'une definition et, au schéma 10, dans chaque pièce. La clé
`<modId>`, ou `<modId>:<nom>`, est à votre mod ([ADR-190](../../decisions/ADR-190.md) D4) :

```json
--8<-- "java/addon-temoin/src/main/resources/axion/definitions/slotted_crate.json"
```

Enregistrez un validateur : au chargement, il juge chacune de vos sections, même dans la definition d'un autre mod. Un
refus refuse la definition entière, et le journal nomme le chemin, votre mod et votre message.

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleSections.java:register"

--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleSections.java:validate"
```

Puis relisez-les sur toute definition chargée :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleSections.java:read"
```

- Les valeurs arrivent comme les paramètres d'une action : `Map`, `List`, `Double`, `String`, `Boolean` ou `null`.
- Un validateur qui lève ou répond `null` refuse la definition, sans arrêter le chargement. Il ne lit que la section.
- Une section dont aucun mod n'a de validateur reste libre.
- Hors jeu (`checkAxionContent`), votre code ne se charge pas : chaque section est signalée non vérifiée, en
  avertissement.

## Lire une fiche et les registres sans ouvrir un fichier

Pour s'adapter à un contenu qu'il n'a pas écrit — le véhicule d'un autre mod, les pneus du serveur —, ton mod demande à
AXION ce que la fiche déclare ([ADR-191](../../decisions/ADR-191.md) D3) :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleCatalogue.java:describe"
```

`describe(id)` rend le genre, le modèle (et ce que ce côté en a : `LOADED`, `PENDING` pendant la compilation,
`FALLBACK` si le modèle a été refusé, `ABSENT`), les pièces, les sièges et lequel conduit, les nodes des roues, les
sockets, les variables avec leur type et leurs bornes, et les événements. Une fiche non chargée rend vide.

Les registres se lisent résolus, tels qu'AXION les applique — parents hérités, valeurs par défaut et surcharges de
l'administrateur comprises ([ADR-191](../../decisions/ADR-191.md) D4) :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleCatalogue.java:registries"
```

| Appel | Chaque entrée |
|---|---|
| `materials()` | les matériaux physiques, sous les clés de leur fichier (`friction`, `density`, `flags`…) |
| `tires()` | les pneus : `mu_long`, `mu_lat`, `long` et `lat` (les courbes), `wear`, `wet_grip` |
| `collisionGroups()` | les groupes de collision des mods et ce que chacun heurte par défaut (vide : tout) |

Ces listes se reconstruisent à chaque appel : garde le résultat si tu le lis à chaque tick. En jeu, un opérateur lit les
mêmes avec `/axion registry materials`, `tires` ou `groups`, suivi d'un identifiant pour une seule entrée
([ADR-193](../../decisions/ADR-193.md) D1).

## Viser une pièce et trouver un socket

La collision d'une assembly est faite de ses formes, pas d'une boîte : le rayon de Minecraft ne les voit pas. AXION
lance le sien ([ADR-191](../../decisions/ADR-191.md) D5), et dit l'assembly, le point, la normale, la distance, le node
et la pièce touchés. Le témoin sait ce qu'un joueur vise :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAim.java:aim"
```

- Les blocs ne comptent pas : lance d'abord le rayon de Minecraft et arrête celui d'AXION sur le bloc trouvé, comme
  ci-dessus. Les roues et les capteurs ne sont pas touchés non plus.
- Le rayon traverse l'assembly que tu exclus. Avec `RayExclusion.ENSEMBLE`, il traverse aussi tout ce que des attaches
  lui relient, de proche en proche : la remorque d'un tracteur, la charge d'un treuil. Une caisse simplement posée
  dans la benne reste touchable ([ADR-193](../../decisions/ADR-193.md) D2).
- Les rayons d'un tick ont un budget commun, `budgets.query_ns_per_tick` (1 ms par défaut, `0` : sans limite). Au-delà,
  les suivants répondent toujours, mais contre les boîtes englobantes : `approximate()` est vrai, le point et la normale
  sont ceux de la boîte, sans node ni pièce. Une action qui compte sur la forme exacte vérifie `approximate()`
  ([ADR-193](../../decisions/ADR-193.md) D3).
- Un opérateur lance un rayon avec `/axion raycast` (droit devant, ou `/axion raycast <de> <à>`) : il dit ce qui est
  touché et ce que chaque mod a pris du budget, rayons approchés et dépassements compris. Le tien y est sous ton modId.
- La **pièce** est celle dont le `root_node` est le plus proche au-dessus du node touché ; elle manque hors de toute
  pièce.
- Parti de l'intérieur d'une forme, le rayon la touche à la distance 0.
- Le même appel marche au serveur et chez le joueur. Chez le joueur, il vise les formes de la fiche posées là où le
  véhicule est connu : une forme sur une porte qui s'ouvre y reste à sa place fermée. Une action qui compte se juge au
  serveur.

Un **socket** que la fiche déclare se trouve de même ([ADR-191](../../decisions/ADR-191.md) D6), pour y attacher, y
dessiner ou en faire partir quelque chose :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAim.java:hitch"
```

`socket(nom)` rend un instantané — `worldPosition()` en double précision, `worldTransform()` pour dessiner — : rappelle-le
pour suivre un véhicule qui bouge. `socketNames()` les liste.

## Un effet à toi, piloté par la fiche : un canal

Un pot d'échappement qui fume, un son qui suit le régime, un texte au-dessus d'une jauge : AXION ne dessine pas tes
effets, mais une fiche peut les **piloter**. Ton mod enregistre un **canal** ([ADR-190](../../decisions/ADR-190.md) D2),
et une piste procédurale au `schema` **10** le nomme comme n'importe quel canal, avec une source, une échelle, un
lissage, une porte — mais sans `axis`. Le buggy diesel du témoin fume à son attelage, selon le régime, moteur tournant :

```json
{ "node": "attelage", "channel": "example_addon:exhaust", "source": "engine.rpm", "scale": 0.00022,
  "gate": "engine.running" }
```

Le témoin enregistre son canal avec le reste de son contenu :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleExhaust.java:register"
```

et met son code client dans une classe à part, que seul le puits appelle :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleExhaustSmoke.java:smoke"
```

Chaque appel porte l'assembly, son entité, sa definition, le canal, le nom du node, la **valeur**, et la **place** du
node : sa position et son orientation dans le monde.

- Le puits n'est appelé que **chez le joueur**, à chaque image où le véhicule est dessiné — jamais au serveur, jamais
  pour un véhicule hors champ ou trop loin. Compte en ticks si ton effet ne doit pas dépendre des images par seconde.
- La place suit le corps du véhicule et ses joints (une portière, une benne), comme une caméra ou un siège ; un clip
  d'animation ou une piste procédurale qui déplacerait ce node ne la déplace pas.
- Un puits ne change rien à la simulation : il montre. Une exception compte une faute ; `content.listener_strikes`
  fautes de suite (20) le **désactivent pour la session** (`E-1012`).
- Ton mod est **exigé des joueurs** dès qu'une fiche nomme son canal ; un canal qu'aucun mod n'enregistre refuse la
  fiche au chargement.

## Tes données chez le joueur

Une plaque d'immatriculation, un propriétaire, la couleur choisie à l'achat : ce que ton mod range sur une assembly
dans `customData` est au serveur, sauvegardé avec elle. Pour que les joueurs qui la **voient** le lisent aussi, ton mod
enregistre un écouteur de données ([ADR-190](../../decisions/ADR-190.md) D3) ; ce qu'il écrit sous **son identifiant de
mod** leur est alors envoyé.

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExamplePlates.java:register"
```

Le serveur écrit, comme avant :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExamplePlates.java:write"
```

et chacun relit avec le même appel, au serveur comme chez le joueur :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExamplePlates.java:read"
```

Le code client reste dans sa propre classe :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExamplePlateNotice.java:notice"
```

- Un joueur reçoit tes données quand l'assembly entre dans son champ, puis après le tick qui les change — une fois par
  tick au plus, la dernière valeur gagne. Réécrire les mêmes octets n'envoie rien. `remove` les retire chez lui aussi.
- Une valeur envoyée tient en **1 Kio** (`net.max_synced_custom_bytes`, réglable jusqu'à 32 Kio) : au-delà, `put` rend
  `false` et rien ne change. Une valeur plus grosse relue d'une sauvegarde reste au serveur, avec un avertissement.
- Chez le joueur, `customData` est en **lecture seule** : `put` rend `false`, `remove` ne fait rien. Pour changer une
  donnée depuis le client, passe par une interaction ou une action, que le serveur joue.
- L'écouteur n'est appelé **que chez le joueur**, sur son thread principal, avec la valeur ou vide quand elle s'en va.
  Une exception compte une faute ; `content.listener_strikes` de suite (20) le désactivent pour la session (`E-1012`).
- Seul l'espace de noms de ton mod part ; les autres clés de `customData` restent au serveur. Ces données ne rendent pas
  ton mod exigé des joueurs : qui ne l'a pas les reçoit et les ignore.

## Suivre la qualité

AXION allège ce qu'il dessine ou simule quand la machine ne suit plus. Ton mod peut le savoir et faire de même
([ADR-191](../../decisions/ADR-191.md) D7). Un écouteur apprend chaque changement une fois, avec sa cause :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleQuality.java:listen"
```

Et à tout moment, tu peux demander où en est la qualité :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleQuality.java:ask"
```

| Où tu appelles | Ce que `quality()` rend |
|---|---|
| Chez le joueur, sur son thread principal | chaque sous-système (`deformation`, `lighting`, `skinning`) avec son niveau et s'il est forcé, les crans pris sur le rendu, le palier de la simulation |
| Sur le serveur, sur son thread | le palier de la simulation seul : le rendu est propre à chaque joueur |

L'écouteur est appelé de même : sur le serveur pour la simulation, chez le joueur pour le rendu. En solo, aucun
changement n'arrive deux fois. Ces réglages sont décrits dans [Rendu](../RENDERING.md).

### Tenir un niveau

Pour une cinématique ou un mode photo, ton mod peut demander un niveau et le rendre ensuite
([ADR-192](../../decisions/ADR-192.md) D10) :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleQuality.java:force"
```

La demande se fait chez le joueur, sur son thread principal (le serveur n'a pas de rendu : l'appel y lève). **Le
joueur passe toujours devant** :

| Issue | Quand |
|---|---|
| `HELD` | le sous-système est automatique : la prise s'applique, le gouverneur n'y touche plus |
| `PLAYER_FORCED` | le joueur le force par une option `quality.*`, par `/axion render quality`, ou, pour `lighting`, par `render.backend` |
| `ALREADY_HELD` | un mod le tient déjà, nommé dans le message |
| `NOT_DELIVERED` | le sous-système ou ce niveau arrive avec un jalon ultérieur |
| `UNKNOWN_SUBSYSTEM` | aucun sous-système de ce nom |

Si le joueur force pendant que tu tiens, son niveau s'applique (`hold.active()` devient faux) et ta prise reprend quand
il revient à l'automatique. Rends-la avec `hold.release()` ; quitter le monde la rend aussi. Le journal et
`/axion render quality` nomment le mod.

## Voir ce qui se passe

| Commande | Ce qu'elle montre |
|---|---|
| `/axion defs info <id>` | les événements d'une definition et à qui chacun part, ses capteurs, les actions et interactions de mods qu'elle nomme |
| `/axion events [cible]` | les 32 derniers événements de contenu émis — par qui, sur quelle assembly, à quel tick |
| `/axion variables <cible>` | chaque variable, la valeur de chaque siège pour une variable par siège |
| `/axion debug sensors on` | le volume de chaque capteur en jeu, en violet, à son node |

L'exemple `axion:example/buggy` déclare `capot_touche` sur son capot et porte un capteur `abords` de trois blocs autour
de son châssis : `/axion events` montre ce que le capteur émet. Fermé, le capot est tout entier dans l'enveloppe du
collider du châssis : un clic dessus touche le châssis et assoit le joueur, il n'émet donc pas `capot_touche`.

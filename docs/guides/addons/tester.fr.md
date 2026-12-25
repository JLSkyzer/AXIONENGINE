# Tester ton addon

Deux filets t'évitent de découvrir une faute en jouant : le **validateur**, qui vérifie ton contenu sans lancer le
jeu, et les **GameTests**, qui le font vivre dans un vrai serveur. Le modèle d'addon a déjà les deux. Et en jeu,
une commande te dit ce qui est chargé, et pourquoi le reste ne l'est pas.

## 1. Le validateur, sans lancer le jeu

```bash
./gradlew checkAxionContent
```

Il lit ton dossier `src/main/resources/axion/` et lui applique **exactement** les règles du jeu : il fait tourner le
moteur d'AXION, sans Minecraft, et compile chacun de tes modèles et chacune de tes fiches contre son modèle. Si tout va
bien :

```text
AXION — vérification du contenu de example_addon (…/src/main/resources/axion)
  1 models
  2 definitions
Aucune faute : le contenu se charge comme en jeu.
```

Sinon, chaque faute est nommée, dans les mots du journal du jeu :

```text
  FAUTE : example_addon:plume — E-7001 example_addon:axion/definitions/plume.json — $.physics.mass : -5 hors de [0.001, 1000000]
  FAUTE : example_addon:fantome — E-7001 example_addon:axion/definitions/fantome.json — $.asset : modèle introuvable : example_addon:axion/models/absent.glb
  FAUTE : example_addon:axion/models/casse.glb — compilation échouée (import : source gltf mal formée : …), code -3050 ; remplacé par axion:builtin/missing
```

!!! question "Pourquoi mon build échoue-t-il ?"
    `./gradlew build` lance le validateur : un contenu qui ne se chargerait pas en jeu fait échouer le build, et dit
    pourquoi. C'est voulu — mieux vaut l'apprendre là que devant un objet absent.

    ```groovy
    --8<-- "java/addon-temoin/modele/build.gradle:verification"
    ```

!!! info "Ce qu'il ne voit pas"
    Une fiche écrite en Java avec le *builder* n'existe qu'au lancement de ton mod. Les GameTests, ci-dessous, la
    couvrent.

    Ton code Java ne se charge pas non plus. Une definition qui nomme un de tes contrôleurs, un de tes widgets ou un
    paramètre qu'ils ajoutent n'est donc pas refusée : le validateur dit qu'il ne l'a pas vérifié, et c'est au
    chargement en jeu — ou dans un GameTest — qu'il se juge.

    ```text
      avertissement : example_addon:axion/definitions/regule.json — $.vehicle.controllers[0] : contrôleur « example_addon:regulateur » non vérifié : le code de son mod ne se charge pas hors jeu ; il se juge au chargement en jeu
    ```

## 2. Les GameTests, dans un vrai serveur

Un GameTest pose une scène dans un monde, attend, et vérifie. AXION te donne les aides, dans
`dev.axion.api.testing.AxionGameTests` :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddonGameTests.java:test"
```

| Aide | Ce qu'elle fait |
|---|---|
| `assertLoaded(helper, id)` | fait échouer le test, avec la cause, si la fiche n'est pas chargée |
| `spawn(helper, id, position)` | fait apparaître l'objet, à une position relative à la dalle |
| `succeedWhenAtRest(helper, objet)` | réussit quand l'objet ne bouge plus |
| `succeedWhenMoved(helper, objet, distance)` | réussit quand l'objet s'est déplacé d'au moins cette distance |

Lance-les :

```bash
./gradlew runGameTestServer
```

Le serveur démarre, joue les tests, dit `All 5 required tests passed :)` — les cinq du modèle — et s'arrête. Un test
qui échoue écrit sa cause au journal.

!!! question "D'où vient la dalle ?"
    `AxionGameTests.DALLE` désigne une dalle de 9 × 9 blocs que le modèle d'addon range dans
    `src/main/resources/data/example_addon/structures/dalle.nbt`. Forge cherche le gabarit d'un test dans l'espace de
    noms du mod qui le porte : si tu renommes ton mod, renomme aussi ce dossier.

## 3. En jeu : ce qui est chargé, et pourquoi le reste ne l'est pas

Un objet qui n'apparaît pas ? Demande-le au jeu, sans quitter la partie (il faut être opérateur) :

```text
/axion defs list
```

Ici, avec une fiche `plume.json` dont la masse est négative :

```text
AXION ENGINE — definitions : 3 chargée(s), 1 refusée(s)
  refusée : E-7001 example_addon:axion/definitions/plume.json — $.physics.mass : -5 hors de [0.001, 1000000]
  example_addon (3) : crate, heavy_crate, upgradable_crate
```

Les refus viennent en premier : ce sont eux que tu cherches. Pour une fiche précise :

```text
/axion defs info example_addon:crate
```

```text
AXION ENGINE — example_addon:crate
  genre : RIGID_OBJECT
  modèle : example_addon:axion/models/crate.gltf
  schéma : 3
  enregistrée par : example_addon — axion/definitions/crate.json
  empreinte : …
```

Pour une fiche refusée, la réponse est sa cause, la même que dans le journal et le validateur. La touche Tab complète
les noms, ceux des fiches refusées compris.

### Ce que ton code a enregistré, et l'état d'une assembly

Ta source, ton canal ou ton action ne se déclenche pas ? Vérifie d'abord que le jeu les connaît, et sous quel nom
([ADR-190](../../decisions/ADR-190.md)) :

```text
/axion registry sources        (et channels, actions, interactions)
/axion registry sections       les mods qui valident leurs sections de definition
/axion registry data           les mods qui envoient leurs données aux clients
```

```text
AXION ENGINE — sources : 1 résolu(s)
  example_addon:kinetic_energy : enregistrée par example_addon
```

Un identifiant après le registre ne montre que son entrée. Pour une assembly précise, vise-la (Tab complète) :

```text
/axion nodes <cible>     les nodes que les actions ou l'API ont changés : caché (par quelles causes), remplacé,
                         émission, teinte, et qui a fait le dernier geste
/axion nodes <cible> show <node> <cause>   retire une cause qui cache un node, même celle d'un mod retiré
/axion data <cible>      les données que les mods y gardent, leur taille, et si elles partent aux clients
/axion raycast [<de> <à>]  ce que touche un rayon, et ce que chaque mod a pris du budget des rayons
/axion couplings <cible> chaque couplage : le rapport que le natif tient, ses écarts de vitesse et de position (ADR-201)
/axion freeze list       toutes les assemblies figées des mondes chargés, et les causes qui les tiennent (ADR-183)
```

```text
AXION ENGINE — données des mods de example_addon:diesel_buggy : 1 espace(s) de noms
  example_addon : 9 octets, envoyées aux clients
```

## 4. Le moteur tourne-t-il, et qu'a-t-il dit de ton mod ?

Un serveur sans la bibliothèque native, une version qui ne correspond pas, une panne : AXION reste alors inactif et les
assemblies attendent, inertes, sans rien perdre. Ton mod peut le savoir et le dire, au lieu de paraître cassé :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleHealth.java:state"
```

`READY` : tout est nominal. `DEGRADED` : le moteur tourne en réduit (simulation trop chargée, ou un hook désactivé).
`SAFE` : la surcharge est telle que seules les assemblies conduites par un joueur sont simulées, les autres sont figées
sans rien perdre ([le palier `SAFE`](../PHYSICS.md#dégradation)).
`DISABLED` : il ne tourne pas. Chaque cause porte le code `E-xxxx` du journal quand il y en a un.

Quand AXION désactive un écouteur, une source, un canal, un contrôleur ou un widget de ton mod, l'erreur se lit aussi
par l'API, avec ton `modId` :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleHealth.java:errors"
```

`recentErrors()` garde les 500 dernières erreurs d'AXION de la session. Une métrique de `/axion metrics export` se lit
par son nom — pour une commande ou un contrôle, pas à chaque tick :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleHealth.java:metric"
```

Quand un joueur te signale un défaut, demande-lui son archive de diagnostic : `/axion diag dump` sur le serveur
(opérateur), `/axion diag dump client` chez lui. Elle s'écrit dans `<dossier du jeu>/axion/diag/` et n'est envoyée nulle
part ; elle porte les versions, l'état du moteur, la configuration, les métriques, les erreurs, les assets et les mods
installés — chez le joueur, aussi le rendu et la qualité. Les noms des joueurs, les identifiants et le dossier personnel
y sont masqués.

En jeu, l'**overlay de diagnostic** montre en continu ce qui coûte et ce qui est dégradé, avec la cause de chaque baisse
de qualité ([ADR-192](../../decisions/ADR-192.md) D8). Dans `axion-client.toml`, `overlay.enabled = true` le montre ;
la touche « Overlay de diagnostic » des Contrôles du jeu (catégorie AXION ENGINE, sans touche au départ) le
bascule. F1 et F3 le masquent. Il parle la langue du jeu, en français ou en anglais. Ce
qui presse vient d'abord — dégradations, qualité, budgets consommés —, puis les capacités du backend, nommées (leur
détail : `/axion status`). Trop long pour ton écran, il s'écrit plus petit. Les temps et les budgets sont ceux de ton
processus : sur un serveur distant, la simulation se lit au serveur (`/axion status`).

Et un GameTest peut exiger que ton mod n'ait rien cassé :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddonGameTests.java:health"
```

## 5. Ton mod ouvre-t-il et ferme-t-il des mondes en cours de partie ?

Une dimension éphémère se crée après le démarrage et se ferme avant l'arrêt du serveur. AXION rend alors les corps de ses
assemblies, vide ses registres et ne retient plus le monde : il se ramasse comme un monde sans véhicule
([ADR-226](../../decisions/ADR-226.md), R-2411). Pour le vérifier chez toi :

- Ferme le monde dans l'ordre de `MinecraftServer.stopServer` : `level.save(null, true, false)`, `LevelEvent.Unload`,
  `level.close()`, retrait de `server.forgeGetWorldMap()` **suivi de `server.markWorldsDirty()`** — sans cet appel, Forge
  garde le monde fermé dans le tableau qu'il parcourt à chaque tick, et un monde neuf n'y tourne pas.
- Garde une `WeakReference<ServerLevel>`, aucune référence forte, puis appelle `System.gc()` à chaque tick jusqu'à 20 s.
  Un monde sans véhicule part en quelques centaines de millisecondes ; sinon, quelque chose le retient.
- Si tu pilotes un `FakePlayer`, rends ce qu'il laisse : `getAdvancements().stopListening()` (les déclencheurs de succès de
  vanilla sont statiques), et l'écouteur de `FakePlayer$FakePlayerNetHandler.DUMMY_CONNECTION` (statique, lui aussi). Un vrai
  joueur le fait en se déconnectant.
- Ne garde pas une `Assembly` au-delà de `removed(…, UNLOADED)` : ta référence garde son monde.
- Pour savoir **qui** retient : `FuiteDeMondeGameTests` et `ChaineDeReferences` du dépôt (contenu de développement) montrent
  une chaîne de références dans un GameTest, et `java tools/diag/TasDeFuite.java <tas.hprof> net.minecraft.server.level.ServerLevel`
  lit une copie du tas (`jcmd <pid> GC.heap_dump`) et donne le chemin depuis la racine du ramasse-miettes.

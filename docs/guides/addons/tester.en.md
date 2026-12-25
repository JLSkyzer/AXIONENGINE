# Test your addon

Two safety nets keep you from discovering a mistake while playing: the **validator**, which checks your content
without launching the game, and **GameTests**, which bring it to life in a real server. The addon template already has
both. And in game, a command tells you what is loaded, and why the rest is not.

## 1. The validator, without launching the game

```bash
./gradlew checkAxionContent
```

It reads your `src/main/resources/axion/` folder and applies **exactly** the game's rules: it runs AXION's engine,
without Minecraft, and compiles each of your models and each of your sheets against its model. When everything is
fine:

```text
AXION — vérification du contenu de example_addon (…/src/main/resources/axion)
  1 models
  2 definitions
Aucune faute : le contenu se charge comme en jeu.
```

Otherwise, each fault is named, in the words of the game log (AXION's logs are in French):

```text
  FAUTE : example_addon:plume — E-7001 example_addon:axion/definitions/plume.json — $.physics.mass : -5 hors de [0.001, 1000000]
  FAUTE : example_addon:fantome — E-7001 example_addon:axion/definitions/fantome.json — $.asset : modèle introuvable : example_addon:axion/models/absent.glb
  FAUTE : example_addon:axion/models/casse.glb — compilation échouée (import : source gltf mal formée : …), code -3050 ; remplacé par axion:builtin/missing
```

!!! question "Why does my build fail?"
    `./gradlew build` runs the validator: content that would not load in game fails the build, and says why. That is
    on purpose — better to learn it there than in front of a missing object.

    ```groovy
    --8<-- "java/addon-temoin/modele/build.gradle:verification"
    ```

!!! info "What it does not see"
    A sheet written in Java with the *builder* only exists when your mod runs. The GameTests below cover it.

    Your Java code is not loaded either. A definition that names one of your controllers, one of your widgets or a
    parameter they add is therefore not refused: the validator says it did not check it, and it is judged when the
    game loads it — or in a GameTest.

    ```text
      avertissement : example_addon:axion/definitions/regule.json — $.vehicle.controllers[0] : contrôleur « example_addon:regulateur » non vérifié : le code de son mod ne se charge pas hors jeu ; il se juge au chargement en jeu
    ```

## 2. GameTests, in a real server

A GameTest sets up a scene in a world, waits, and checks. AXION gives you the helpers, in
`dev.axion.api.testing.AxionGameTests`:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddonGameTests.java:test"
```

| Helper | What it does |
|---|---|
| `assertLoaded(helper, id)` | fails the test, with the reason, if the sheet is not loaded |
| `spawn(helper, id, position)` | spawns the object, at a position relative to the slab |
| `succeedWhenAtRest(helper, object)` | succeeds once the object stops moving |
| `succeedWhenMoved(helper, object, distance)` | succeeds once the object has moved at least that far |

Run them:

```bash
./gradlew runGameTestServer
```

The server starts, plays the tests, says `All 5 required tests passed :)` — the template's five — and stops. A failing
test writes its reason to the log.

!!! question "Where does the slab come from?"
    `AxionGameTests.DALLE` names a 9 × 9 slab that the addon template stores in
    `src/main/resources/data/example_addon/structures/dalle.nbt`. Forge looks for a test's template in the namespace of
    the mod that holds it: if you rename your mod, rename this folder too.

## 3. In game: what is loaded, and why the rest is not

An object that does not show up? Ask the game, without leaving your world (you need to be an operator):

```text
/axion defs list
```

Here, with a `plume.json` sheet whose mass is negative:

```text
AXION ENGINE — definitions : 3 chargée(s), 1 refusée(s)
  refusée : E-7001 example_addon:axion/definitions/plume.json — $.physics.mass : -5 hors de [0.001, 1000000]
  example_addon (3) : crate, heavy_crate, upgradable_crate
```

Refusals come first: they are what you are looking for. For one sheet:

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

For a refused sheet, the answer is its reason, the same as in the log and the validator. The Tab key completes names,
refused sheets included.

### What your code registered, and the state of an assembly

Your source, channel or action never fires? First check that the game knows it, and under which name
([ADR-190](../../decisions/ADR-190.md)):

```text
/axion registry sources        (and channels, actions, interactions)
/axion registry sections       the mods that validate their definition sections
/axion registry data           the mods that send their data to clients
```

```text
AXION ENGINE — sources : 1 résolu(s)
  example_addon:kinetic_energy : enregistrée par example_addon
```

An identifier after the registry shows only its entry. For one assembly, target it (Tab completes):

```text
/axion nodes <target>    the nodes that actions or the API changed: hidden (by which causes), replaced,
                         emission, tint, and who changed it last
/axion nodes <target> show <node> <cause>  removes a cause hiding a node, even that of a removed mod
/axion data <target>     the data mods keep on it, its size, and whether it goes to clients
/axion raycast [<from> <to>]  what a ray hits, and what each mod took of the ray budget
/axion couplings <target> each coupling: the ratio the native side holds, its speed and position errors (ADR-201)
/axion freeze list       every frozen assembly in the loaded worlds, and the causes holding them (ADR-183)
```

```text
AXION ENGINE — données des mods de example_addon:diesel_buggy : 1 espace(s) de noms
  example_addon : 9 octets, envoyées aux clients
```

## 4. Is the engine running, and what did it say about your mod?

A server without the native library, a mismatched version, a failure: AXION then stays inactive, and assemblies wait,
inert, losing nothing. Your mod can know it and say so, instead of looking broken:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleHealth.java:state"
```

`READY`: everything is nominal. `DEGRADED`: the engine runs reduced (an overloaded simulation, or a disabled hook).
`SAFE`: the overload is such that only assemblies driven by a player are simulated, the others are frozen without
losing anything ([the `SAFE` level](../PHYSICS.md#degradation)).
`DISABLED`: it does not run. Each cause carries the log's `E-xxxx` code when it has one.

When AXION switches off a listener, a source, a channel, a controller or a widget of your mod, the error can also be
read through the API, with your `modId`:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleHealth.java:errors"
```

`recentErrors()` keeps the last 500 AXION errors of the session. A metric of `/axion metrics export` can be read by its
name — for a command or a check, not every tick:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleHealth.java:metric"
```

When a player reports a problem, ask for their diagnostic archive: `/axion diag dump` on the server (operator),
`/axion diag dump client` on their side. It is written to `<game directory>/axion/diag/` and sent nowhere; it holds the
versions, the engine state, the configuration, the metrics, the errors, the assets and the installed mods — on the
player's side, the rendering and the quality too. Player names, identifiers and the home directory are masked.

In game, the **diagnostic overlay** keeps showing what costs and what is degraded, with the cause of each quality drop
([ADR-192](../../decisions/ADR-192.md) D8). In `axion-client.toml`, `overlay.enabled = true` shows it;
the "Diagnostic overlay" key of the game's Controls menu (AXION ENGINE category, unbound at first) toggles it.
F1 and F3 hide it. It speaks the language of the game, French or English. What matters comes first —
degradations, quality, consumed budgets —, then the backend capabilities, by name (details: `/axion status`). Too long
for your screen, it is written smaller. Times and budgets are those of your own process: on a remote server, read the
simulation on the server (`/axion status`).

And a GameTest can require that your mod broke nothing:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddonGameTests.java:health"
```

## 5. Does your mod open and close worlds mid-game?

An ephemeral dimension is created after startup and closed before the server stops. AXION then hands back its assemblies'
bodies, empties its registries and no longer keeps the world alive: it is collected like a world with no vehicle
([ADR-226](../../decisions/ADR-226.md), R-2411). To check it on your side:

- Close the world in the order of `MinecraftServer.stopServer`: `level.save(null, true, false)`, `LevelEvent.Unload`,
  `level.close()`, removal from `server.forgeGetWorldMap()` **followed by `server.markWorldsDirty()`** — without that call,
  Forge keeps the closed world in the array it walks every tick, and a new world does not tick in it.
- Keep a `WeakReference<ServerLevel>` and no strong reference, then call `System.gc()` every tick for up to 20 s. A world
  with no vehicle goes in a few hundred milliseconds; otherwise something is holding it.
- If you drive a `FakePlayer`, give back what it leaves: `getAdvancements().stopListening()` (vanilla's advancement
  triggers are static) and the listener of `FakePlayer$FakePlayerNetHandler.DUMMY_CONNECTION` (static as well). A real
  player does it by disconnecting.
- Do not keep an `Assembly` past `removed(…, UNLOADED)`: your reference keeps its world.
- To find **who** holds it: the repository's `FuiteDeMondeGameTests` and `ChaineDeReferences` (development content) show a
  reference chain inside a GameTest, and `java tools/diag/TasDeFuite.java <heap.hprof> net.minecraft.server.level.ServerLevel`
  reads a heap copy (`jcmd <pid> GC.heap_dump`) and gives the path from the garbage collector's root.

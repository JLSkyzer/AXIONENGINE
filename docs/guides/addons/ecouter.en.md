# Listening to and refusing a gesture

Your mod can follow what players do with assemblies — sitting, getting off, clicking an interaction — and
**refuse** a gesture before it happens: a locked car, a seat reserved to a rank, a button pressed only once
([ADR-174](../../decisions/ADR-174.md)). Attachments have their own listener, described in [Attachments](attaches.md).

## Registering a listener

Like a controller, a listener is registered with the rest of your content:

```java
registrar.registerSeatListener(new SeatListener() {
    @Override
    public String allowEnter(Assembly assembly, String seat, Entity passenger) {
        boolean locked = assembly.variables().getBoolean("locked");
        return locked && seat.equals("driver") ? "mymod.car.locked" : null;
    }

    @Override
    public void exited(Assembly assembly, String seat, Entity passenger, String cause) {
        // cause: "dismounted" (they got off), "ejected" (AXION made them get off) or "switched" (they changed
        // seats, see below)
    }
});

registrar.registerInteractionListener(new InteractionListener() {
    @Override
    public String allow(Assembly assembly, String node, Player player, String action) {
        return node.equals("trunk") && !player.isCreative() ? "mymod.trunk.reserved" : null;
    }
});
```

- **Judging**: `allowEnter`, `allowExit` (a wanted dismount) and `allow` (an interaction) return `null` to let it
  happen, or the **translation key** of the reason. The player reads it in the action bar; the server log names your
  mod.
- **Following**: `entered`, `exited` and `interacted` come afterwards.
- Every method has a default: only override what interests you.

## Changing seats

A passenger who clicks another seat of the same assembly, or whom your mod moves with `assembly.seat(name, passenger)`,
goes through the listeners like a mount (ADR-174, clarification of 2026-12-17):

- `allowSwitch(assembly, from, to, passenger)` judges it; by default it calls `allowEnter(assembly, to, passenger)`: a
  seat you reserve with `allowEnter` is also reserved against a passenger already on board. A refusal leaves them where
  they are, and `seat` returns `REFUSED`.
- `switched(assembly, from, to, passenger)` reports it; by default it calls `exited(…, from, …, "switched")` then
  `entered(…, to, …)`: a listener that tracks occupancy with those two stays right without adding anything.
- When a definition rebind renames or removes a seat, its occupant changes place: `switched` reports it, and it cannot
  be refused; one who finds no seat left is ejected (`exited`, cause `ejected`). A passenger who mounted before the definition was compiled gets `entered` when they find their seat.
- No command moves a passenger to another seat: `/ride` refuses an entity that is already riding.

## The rules

- Listeners are called **on the server**, on its thread, in mod order then registration order. The **first refusal
  wins**.
- An **ejection** cannot be refused: a seat that disappears, the passenger's death (R-712). The listener is only told,
  with the cause `ejected`.
- An **exception** is logged naming your mod, and refuses nothing. After `content.listener_strikes` consecutive
  exceptions (20), the listener is **disabled for the session** (`E-1012`).

## An assembly's life, its impacts, its driver

Three more listeners, on the server ([ADR-187](../../decisions/ADR-187.md)):

```java
registrar.registerAssemblyListener(new AssemblyListener() {
    @Override
    public void added(Assembly assembly, Cause cause) {
        // CREATED: appeared (command, API, item); LOADED: read back from a save
    }

    @Override
    public void removed(Assembly assembly, Cause cause) {
        // DESTROYED, UNLOADED (its chunk unloads, its world closes) or LEFT_DIMENSION; still readable
    }

    @Override
    public void scaled(Assembly assembly, double from, double to) {
        // setScale or /axion scale: the assembly already reads factor `to`, its body is recreated next tick (ADR-189)
    }

    @Override
    public void fluidContact(Assembly assembly, FluidContact contact) {
        // ENTERED or LEFT: a body has just touched the water, or left it; speed, point, fluid density
    }
});

registrar.registerContactListener(new ContactListener() {
    @Override
    public double minimumImpulse() {
        return 2000.0; // N·s: below this, you do not care about the impact
    }

    @Override
    public void contact(Assembly assembly, Contact contact) {
        // contact.kind(): ASSEMBLY, ENTITY or WORLD; point, normal, impulse, approach speed
    }
});

registrar.registerDriverInputListener(new DriverInputListener() {
    @Override
    public void driverInput(Assembly assembly, ServerPlayer driver, DriverInput input) {
        // each time the driver seat's input changes; never twice the same
    }
});
```

- An impact between two assemblies is told to **both**, with opposite normals. `minimumImpulse` is judged before
  anything is computed: with no impact listener, the engine computes nothing more.
- The driver listener **observes**. To act on the vehicle, use a controller or a variable ([Tune](regler.md)), which are
  predicted at the driver: an input changed here would not be, and the driver would be corrected in a loop.
- **Every exit is told once and only once**, with its cause: `DESTROYED` (`/kill`, `remove()`, killed or removed),
  `UNLOADED` (its chunk unloads, the player carrying it leaves, its world closes — server stop included) or
  `LEFT_DIMENSION`. So every `added` gets its `removed`: a registry can rely on it.
- **Contact with a fluid** (ADR-213, CAP-84) is told when a body's submerged share passes through 0 — never as a state:
  a hull that floats says nothing more. The event carries the body's speed at that tick (enough to scale a splash, a sound
  or a spray to the force of the entry), its point, the fluid density and the submerged share. It is the **trigger**: the
  engine draws no splash and no wake, a mod or the effects system does that on its side.
- An assembly the server merely stops tracking has not left: no `removed`, and no `added` when it is tracked again.
- On `UNLOADED` by its chunk, its data is already written to disk and its simulation body is released: read it, but
  write its data when it changes, not there.
- **A world that closes mid-game is not kept alive** (ADR-226, R-2411). A mod of ephemeral dimensions closes a world in the
  order of a server stop (`LevelEvent.Unload`, then `close`): AXION then returns its bodies to the native side and forgets
  its assemblies — ledger, creation queues, indexes, carry links, attachments — so nothing of AXION holds the `ServerLevel`
  and the garbage collector takes it. Your listener has its share: do not keep a world's `Assembly` objects past their
  `removed(…, UNLOADED)`, which is said for each of them at that moment; a kept `Assembly` keeps its world.
- An assembly that changes world is told `LEFT_DIMENSION`, then `CREATED` in the other: its UUID recognises it.

## Judging damage and opening the commands

A `DamageListener` sees the impacts that enter through Java and judges them one by one: `event.scale(0.5)` reduces, `event.cancel()` refuses, never the reverse. For the
impacts the native side resolves alone, it answers with a factor per assembly and per tick:

```java
registrar.registerDamageListener(new DamageListener() {
    @Override
    public void impact(DamageEvent event) {
        if (isProtected(event.assembly())) {
            event.cancel();
        }
    }

    @Override
    public boolean judgesPhysicalImpacts() { return true; }

    @Override
    public float physicalFactor(Assembly assembly) { return isProtected(assembly) ? 0f : 1f; }

    @Override
    public void heavyDamage(DamageRecord record) { /* heavy damage, with its author */ }

    @Override
    public void stageChanged(Assembly assembly, DamageRecord record) { /* a part changes stage, either way */ }

    @Override
    public void deformed(Assembly assembly) { /* its metal just bent: assembly.deformation() tells where */ }
});
```

A ranks mod opens AXION's commands to its players with `registrar.registerCommandAuthorizer((source, command) -> Optional.of(...))`; empty, Forge decides.
Details are in [Impacts and damage](../DAMAGE.en.md).

## Content events

From schema 7, a definition declares its events, and who each one goes to:

```json
"events": {
  "horn": { "replicate": "occupants" },
  "door_slam": { "replicate": "all" },
  "counter": { "replicate": "none" }
}
```

They are emitted by the action `{ "emit_event": { "event": "door_slam", "value": 1 } }` of an interaction list, by an
interaction `"action": "emit_event", "event": "horn"`, or by your mod: `assembly.emit("horn", 1.0)`. An event the
definition does not declare is refused, naming itself.

```java
registrar.registerContentEventListener(new ContentEventListener() {
    @Override
    public void onEvent(Assembly assembly, String event, double value) {
        // on the server, in the tick of the emission
    }

    @Override
    public void onClientEvent(Entity assembly, String event, double value) {
        // on a client the event is sent to: a sound, particles
    }
});
```

- `replicate`: `all` (default) to the players who track the assembly, `occupants` to its occupants only, `none` to
  the server alone.
- An event is an **instant**: it is not saved. For a lasting state, use a variable.
- A player receives at most `net.events_per_player_tick` per tick (16).

## Sensors

A sensor is a volume placed at a node, which blocks nothing and sees other assemblies and entities (players,
creatures) enter and leave. From schema 7 ([ADR-174](../../decisions/ADR-174.md) D5):

```json
"sensors": [
  { "name": "door", "node": "threshold", "shape": "box", "size": [1.0, 2.0, 0.2] },
  { "name": "airlock", "node": "threshold", "shape": "sphere", "radius": 1.5, "replicate": "occupants" }
]
```

- A box has its full size (`size`), a sphere its radius (`radius`), in blocks; at most 16 sensors.
- Each sensor declares two events, `sensor.door.enter` and `sensor.door.exit`, whose value is the number of things
  inside after the change; `replicate` says who they are sent to, as for a declared event. A `trigger` names them
  (`event:sensor.door.enter`), your listener receives them like the others.
- The source `sensor.door.count` reads what the sensor counts, on the server as on the client.
- The other bodies of the same assembly do not count, nor does the terrain. An assembly that disappears inside it
  leaves it.
- When the assembly's body is recreated while it stays in the world — its chunk stops being tracked then comes back,
  or a rebind rebuilds it —, its sensors keep what they held: what is still inside does not enter a second time, what
  left in the meantime leaves at the new body's first step. An assembly read back from a save starts with empty
  sensors, and what is inside enters.

## Adding an action or an interaction

A definition's actions and interactions are closed lists; your mod extends them
([ADR-174](../../decisions/ADR-174.md) D6):

```java
registrar.registerAction("long_horn", (assembly, parameters, actor) -> {
    // on the server, at the action's rank in the list, on the same tick as the others
});
registrar.registerInteraction("chest", (assembly, node, player, parameters) -> {
    // open your menu; true if the interaction had its effect
    return true;
});
```

The definition names them `<modId>:<name>`, from schema 7 — an action as a step of `actions`, an interaction in its
`action`, with its `parameters`:

```json
{ "node": "trunk", "action": "mymod:chest", "parameters": { "size": 27 },
  "actions": [ { "mymod:long_horn": { "duration": 2 } }, { "hide_node": "lock" } ] }
```

- Parameters arrive as the definition gives them: objects as `Map`, arrays as `List`, numbers as `Double`.
- An action or interaction nothing registers warns at load, without refusing the definition, and does nothing. The
  mod that ships it becomes required from players, as for a controller.
- **`open_container`**: AXION has no inventory. Register the interaction `open_container`, and your mod holds that of
  every definition; without a mod, it warns.
- An exception interrupts nothing; `content.listener_strikes` exceptions in a row disable the action for the session
  (`E-1012`), like a listener.
- **Who is in a sensor**: `assembly.sensorOccupants("door")` returns the entities and assemblies inside it; the
  sensor's events only give their number.

## Your own sections in a definition

`custom` takes whatever you want, at the root of a definition and, since schema 10, on each part. The key `<modId>`, or
`<modId>:<name>`, belongs to your mod ([ADR-190](../../decisions/ADR-190.md) D4):

```json
--8<-- "java/addon-temoin/src/main/resources/axion/definitions/slotted_crate.json"
```

Register a validator: when definitions load, it judges each of your sections, even in another mod's definition. A
refusal refuses the whole definition, and the log names the path, your mod and your message.

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleSections.java:register"

--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleSections.java:validate"
```

Then read them back on any loaded definition:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleSections.java:read"
```

- Values arrive like an action's parameters: `Map`, `List`, `Double`, `String`, `Boolean` or `null`.
- A validator that throws or returns `null` refuses the definition, without stopping the load. It only reads the section.
- A section no mod validates stays free.
- Outside the game (`checkAxionContent`), your code is not loaded: each section is reported as unchecked, as a warning.

## Reading a definition and the registries without opening a file

To adapt to content it did not write — another mod's vehicle, the server's tires —, your mod asks AXION what the
definition declares ([ADR-191](../../decisions/ADR-191.md) D3):

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleCatalogue.java:describe"
```

`describe(id)` returns the kind, the model (and what this side has of it: `LOADED`, `PENDING` while it compiles,
`FALLBACK` if the model was refused, `ABSENT`), the parts, the seats and which one drives, the wheel nodes, the
sockets, the variables with their type and bounds, and the events. A definition that is not loaded returns empty.

The registries are read resolved, as AXION applies them — inherited parents, defaults and the administrator's overrides
included ([ADR-191](../../decisions/ADR-191.md) D4):

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleCatalogue.java:registries"
```

| Call | Each entry |
|---|---|
| `materials()` | physical materials, under the keys of their file (`friction`, `density`, `flags`…) |
| `tires()` | tires: `mu_long`, `mu_lat`, `long` and `lat` (the curves), `wear`, `wet_grip` |
| `collisionGroups()` | the mods' collision groups and what each one hits by default (empty: everything) |

These lists are rebuilt on every call: keep the result if you read it every tick. In game, an operator reads the same
with `/axion registry materials`, `tires` or `groups`, followed by an identifier for a single entry
([ADR-193](../../decisions/ADR-193.md) D1).

## Aiming at a part and finding a socket

An assembly collides with its shapes, not with a box: Minecraft's ray does not see them. AXION casts its own
([ADR-191](../../decisions/ADR-191.md) D5), and tells the assembly, the point, the normal, the distance, the node and
the part it hits. The witness knows what a player aims at:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAim.java:aim"
```

- Blocks do not count: cast Minecraft's ray first and stop AXION's at the block it finds, as above. Wheels and sensors
  are not hit either.
- The ray goes through the assembly you exclude. With `RayExclusion.ENSEMBLE`, it also goes through everything
  attachments link to it, step by step: a tractor's trailer, a winch's load. A crate merely resting in the bed can
  still be hit ([ADR-193](../../decisions/ADR-193.md) D2).
- The rays of a tick share a budget, `budgets.query_ns_per_tick` (1 ms by default, `0`: no limit). Beyond it, further
  rays still answer, but against bounding boxes: `approximate()` is true, the point and the normal are the box's, with
  no node nor part. An action that relies on the exact shape checks `approximate()`
  ([ADR-193](../../decisions/ADR-193.md) D3).
- An operator casts a ray with `/axion raycast` (straight ahead, or `/axion raycast <from> <to>`): it tells what is hit
  and what each mod took of the budget, approximate rays and overruns included. Yours are listed under your mod id.
- The **part** is the one whose `root_node` is the closest above the node hit; it is empty outside any part.
- Starting inside a shape, the ray hits it at distance 0.
- The same call works on the server and on the player's side. There, it aims at the definition's shapes placed where the
  vehicle is known: a shape on an opening door stays where it is when closed. An action that matters is judged on the
  server.

A **socket** the definition declares is found the same way ([ADR-191](../../decisions/ADR-191.md) D6), to attach, draw
or emit something there:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAim.java:hitch"
```

`socket(name)` returns a snapshot — `worldPosition()` in double precision, `worldTransform()` to draw —: ask again to
follow a moving vehicle. `socketNames()` lists them.

## An effect of your own, driven by the definition: a channel

A smoking exhaust pipe, a sound that follows the engine speed, a text over a gauge: AXION does not draw your effects,
but a definition can **drive** them. Your mod registers a **channel** ([ADR-190](../../decisions/ADR-190.md) D2), and a
procedural track at `schema` **10** names it like any channel, with a source, a scale, smoothing, a gate — but no
`axis`. The witness diesel buggy smokes at its hitch, with the engine speed, while the engine runs:

```json
{ "node": "attelage", "channel": "example_addon:exhaust", "source": "engine.rpm", "scale": 0.00022,
  "gate": "engine.running" }
```

The witness registers its channel with the rest of its content:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleExhaust.java:register"
```

and keeps its client code in a class of its own, which only the sink calls:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleExhaustSmoke.java:smoke"
```

Each call carries the assembly, its entity, its definition, the channel, the node name, the **value**, and the node's
**place**: its position and orientation in the world.

- The sink is only called **on the player's side**, on every image where the vehicle is drawn — never on the server,
  never for a vehicle out of view or too far. Count in ticks if your effect must not depend on the frame rate.
- The place follows the vehicle's body and its joints (a door, a tipper), like a camera or a seat; an animation clip or
  a procedural track that moves this node does not move it.
- A sink changes nothing in the simulation: it shows. An exception counts as a fault; `content.listener_strikes` faults
  in a row (20) **disable it for the session** (`E-1012`).
- Your mod is **required of players** as soon as a definition names its channel; a channel no mod registers refuses the
  definition when it loads.

## Your data on the player's side

A number plate, an owner, the colour chosen at purchase: what your mod keeps on an assembly in `customData` lives on
the server, saved with it. So that the players who **see** it can read it too, your mod registers a data listener
([ADR-190](../../decisions/ADR-190.md) D3); what it writes under **its mod id** is then sent to them.

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExamplePlates.java:register"
```

The server writes, as before:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExamplePlates.java:write"
```

and both sides read it back with the same call:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExamplePlates.java:read"
```

The client code stays in a class of its own:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExamplePlateNotice.java:notice"
```

- A player receives your data when the assembly comes into their tracking range, then after the tick that changes it —
  once per tick at most, the latest value wins. Writing the same bytes again sends nothing. `remove` takes it away on
  their side too.
- A sent value fits in **1 KiB** (`net.max_synced_custom_bytes`, up to 32 KiB): beyond, `put` returns `false` and
  nothing changes. A larger value read back from a save stays on the server, with a warning.
- On the player's side, `customData` is **read-only**: `put` returns `false`, `remove` does nothing. To change data from
  the client, go through an interaction or an action, which the server runs.
- The listener is only called **on the player's side**, on its main thread, with the value, or empty when it goes away.
  An exception counts as a fault; `content.listener_strikes` in a row (20) disable it for the session (`E-1012`).
- Only your mod's namespace is sent; the other `customData` keys stay on the server. This data does not make your mod
  required of players: whoever lacks it receives it and ignores it.

## Following the quality

AXION lightens what it draws or simulates when the machine cannot keep up. Your mod can know it and do the same
([ADR-191](../../decisions/ADR-191.md) D7). A listener hears every change once, with its cause:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleQuality.java:listen"
```

And at any time you can ask how the quality stands:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleQuality.java:ask"
```

| Where you call | What `quality()` returns |
|---|---|
| On the player's side, on its main thread | each subsystem (`deformation`, `lighting`, `skinning`) with its level and whether it is forced, the render steps taken, the simulation tier |
| On the server, on its thread | the simulation tier alone: rendering belongs to each player |

The listener is called the same way: on the server for the simulation, on the player's side for rendering. In single
player, no change arrives twice. These settings are described in [Rendering](../RENDERING.en.md).

### Holding a level

For a cinematic or a photo mode, your mod can ask for a level and give it back afterwards
([ADR-192](../../decisions/ADR-192.md) D10):

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleQuality.java:force"
```

The request is made on the player's side, on its main thread (the server renders nothing: the call throws there).
**The player always comes first**:

| Outcome | When |
|---|---|
| `HELD` | the subsystem is automatic: the hold applies, and the governor leaves it alone |
| `PLAYER_FORCED` | the player forces it with a `quality.*` option, with `/axion render quality`, or, for `lighting`, with `render.backend` |
| `ALREADY_HELD` | a mod already holds it; the message names it |
| `NOT_DELIVERED` | the subsystem, or this level, comes with a later milestone |
| `UNKNOWN_SUBSYSTEM` | no subsystem by that name |

If the player forces it while you hold it, their level applies (`hold.active()` turns false) and your hold resumes when
they go back to automatic. Give it back with `hold.release()`; leaving the world gives it back too. The log and
`/axion render quality` name the mod.

## Seeing what happens

| Command | What it shows |
|---|---|
| `/axion defs info <id>` | a definition's events and who each is sent to, its sensors, the mod actions and interactions it names |
| `/axion events [target]` | the last 32 content events emitted — by whom, on which assembly, at which tick |
| `/axion variables <target>` | each variable, each seat's value for a per-seat variable |
| `/axion debug sensors on` | each sensor's volume in game, in purple, at its node |

The example `axion:example/buggy` declares `capot_touche` on its hood and carries a three-block sensor `abords`
around its chassis: `/axion events` shows what the sensor emits. Closed, the hood lies entirely inside the chassis
collider's hull: a click on it hits the chassis and seats the player, so it does not emit `capot_touche`.

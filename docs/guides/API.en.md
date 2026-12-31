# The Java API

The API (`dev.axion.api`) is what a mod compiles against to talk to AXION. Ordinary content (vehicles, parts) is
declared in JSON, **without Java**; the API is for what JSON does not say: build definitions, act on the objects in the
world, listen, extend.

The reference of every method is the **Javadoc**, published with the artifact (your IDE shows it; it is written in
French). This page says where to enter and lists the types.

## Getting it

```groovy
--8<-- "java/addon-temoin/modele/build.gradle:depot"
```

`axion-api` is compiled against (`compileOnly`) and **never embedded** in your jar: AXION provides it in game. In
`mods.toml`, say which API version you need and depend on AXION ([Versions](addons/versions.md)).

## Entering

| To | Where |
|---|---|
| Act in the world | `AxionApi.get()` (or `getIfReady()`, empty while AXION is not ready) |
| Declare content and extensions | an inter-mod message carrying a `ContentProvider` |

Extensions are registered while mods load, during `InterModEnqueueEvent`:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddon.java:constructor"
```

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddon.java:provider"
```

The `ContentRegistrar` you receive declares:

| What | Method |
|---|---|
| A folder of definitions, models and registries | `registerFolder("axion/")` |
| A definition built in Java, or the replacement of another | `register`, `replace` |
| Block to material mappings | `registerBlockMaterials`, `replaceBlockMaterials` |
| A vehicle controller, an adjustable parameter | `registerController`, `registerParameter` |
| A procedural source or channel, a dashboard widget | `registerSource`, `registerChannel`, `registerDashboardWidget` |
| An action, an interaction, a `custom` section of a definition | `registerAction`, `registerInteraction`, `registerDefinitionSection` |
| Data sent to clients | `registerSyncedData` |
| What the player commands, on the client: AXION provides no keys, your mod reports its own ([Input](addons/entrees.md)) | `registerInputProvider` |
| Listeners (seats, impacts, spawning, attachments, interactions, quality...) | the `register…Listener` methods |

## Acting on a vehicle

```java
AxionApi axion = AxionApi.get();
Assembly buggy = axion.assemblies().spawn(
        level, new DefinitionRef(new ResourceLocation("my_addon", "my_buggy")), position, new Quaternionf());

buggy.seat("conducteur", player);                        // seat an entity; on board, it changes seats
                                                         // (judged by SeatListener.allowSwitch)
buggy.variables();                                       // the definition's variables
buggy.vehicle().ifPresent(vehicle -> {
    vehicle.state();                                     // speed, rpm, gear, wheels
    vehicle.drive(new DriverInput(1.0, 0, 0, 0, 0, 0));  // throttle, brake, steer, clutch, handbrake, gear
});
```

`DriverInput` also carries, in three more values, pitch, roll and yaw, within [-1, 1]
(`new DriverInput(0, 0, 0, 0, 0, 0, 0.5, 0, -0.25)`, ADR-208 D3): they wake the vehicle and read as `vehicle.pitch`,
`roll`, `yaw`; the six-value constructor leaves them at zero.

`assembly.look("gunner")` returns where the occupant of a seat that asks for it (`"look": true`) is looking, yaw and pitch
in radians in the seat's frame (ADR-208 D4); empty when the seat is free, silent, or does not ask for it.

`AssemblyService` also finds an assembly from its entity (`byEntity`) or within a radius (`inRange`). To change one
instance (engine, brakes, tires), see [Tune a vehicle](addons/regler.md).

`spawn` throws `IllegalStateException`, creating nothing, when the dimension already holds
[`limits.max_assemblies_per_dimension`](CONFIGURATION.md) loaded assemblies (4096 by default); the message names the
limit. `/axion spawn` and a vehicle's item stop at the same cap.

A controller, for its part, acts on every simulation tick. The witness addon's speed limiter:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleSpeedLimiter.java:controller"
```

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleSpeedLimiter.java:register"
```

## Finding an assembly, imposing its velocity

On the server (R-1755), `AxionApi.get().assemblies().byId(uuid)` finds a loaded assembly by its `id()`, in any world,
and `all(level)` lists those of a world (CAP-114, [ADR-211](../decisions/ADR-211.md) D10).
`assembly.setLinearVelocity(velocity)` and `setAngularVelocity(rotation)` impose its velocity on the next step, in world
frame; it stays bounded by `assembly.speedLimit()` — the effective top speed, which `forceMaxSpeed(cause, m/s)` sets on
behalf of a mod (see `PHYSICS.en.md`, "Top speed") — and by 100 rad/s for rotation. Players receive it in the next
snapshot. A craft held in front of a chunk that is not ready yet (R-649) stays stopped whatever is imposed on it: the last requested
velocity that moves it horizontally (0.5 m/s or more) becomes the one it resumes with; a purely vertical velocity (a craft that arrives and is given `(0, -35, 0)`) is not lost either:
it resumes with it, along with its previous horizontal velocity. Repeating it every tick is safe. `assembly.massProperties()` reads what the engine simulates at the last step, its dynamic bodies together: the
mass in kg, the centre of mass in world coordinates and the inertia tensor about it, in the world frame (empty until the
assembly is simulated). `speedLimit()` and `massProperties()` are read on the server, on the authoritative thread.

**A craft's distance scale** (CAP-117, [ADR-207](../decisions/ADR-207.md), clarification of 2026-12-17).
`assembly.setDistanceScale(DistanceScale, cause)` gives an assembly its own distance scale, which replaces its
dimension's for it (`DistanceScale.NONE` exempts it); `clearDistanceScale(cause)` removes it, `ownDistanceScale()` tells
the one that wins (the smallest of the causes), `distanceScaleCauses()` what each cause sets. An attached group takes the
smallest scale of its members. Saved, announced to clients; see `PHYSICS.en.md`, "An assembly's own scale". Once the last own scale is cleared in a dimension without a scale, `distanceScale()` reports 1 on the next tick.

**Loading a pilotless craft's trajectory** (CAP-97, [ADR-212](../decisions/ADR-212.md) Q3). A vehicle driven by a player
has the chunks of its course loaded ahead; a pilotless craft — autonomous vehicle, missile, drone — asks for it:
`assembly.requestTrajectoryLoading(ticks)`, from 1 to `Assembly.MAX_TRAJECTORY_LOADING_TICKS` (1,200, one minute),
returns true if the server grants it. The request is renewed before it ends, does not survive saving, and
`cancelTrajectoryLoading()` withdraws it; the held chunks then expire on their own. The server refuses it when loading
is turned off (`0` in a `world.trajectory.*` limit) or `world.trajectory.allow_api` is `false`. While it runs, the craft
stays simulated even far from any player; once it ends, the craft sleeps beyond `sim.simulation_radius`. Same limits as
driven vehicles, on the server on the authoritative thread:

```java
if (!missile.requestTrajectoryLoading(200)) {
    // refused by the server: the missile flies with no terrain loaded ahead, and stops before an unready section
}
```

**Reading how far the terrain ahead of a craft is ready** (CAP-130, [ADR-233](../decisions/ADR-233.md)). The server holds a craft in front of a chunk
the world does not follow (complete, entities loaded: R-649); `assembly.terrainAhead(horizon)` tells you **beforehand** how far it is ready:
a `TerrainAhead(horizon, distance, ready)`, the distance in blocks along the horizontal velocity to the edge of the first chunk not followed,
`ready` true if none is reached within the horizon (above 0 up to `Assembly.MAX_TERRAIN_HORIZON`, 1,024 blocks; outside that, `IllegalArgumentException`). It is
the very test of the hold, the craft's position and its attached ensemble's included; standing still or under `Assembly.MIN_TERRAIN_SPEED` (0.5 m/s) there is nothing ahead. The read
slows nothing: the mod sets its speed with `forceMaxSpeed`. On the server, on the authoritative thread; the client refuses it (`IllegalStateException`), as it does not know which entities
the server has loaded. Example: `docs/guides/addons/vehicule.en.md`, "Flying very fast over new terrain".

**Knowing that a craft is held** ([ADR-240](../decisions/ADR-240.md) D10): `assembly.heldByTerrain()` is true, on the server and on a client,
as long as the server holds it in front of that terrain. AXION already tells the driver, discreetly, in the action bar
(`hud.terrain_hold_message` turns it off); a dashboard reads the source `vehicle.held` (0 or 1, schema 19).

**Reading a propeller's speed** ([ADR-204](../decisions/ADR-204.md), amendment A412): `VehicleView.thrusterRpm(name)` returns the rpm of the shaft
that drives this thruster, on the server and on a client, engine off included; empty for a `drive: direct` thruster, an unknown name, or a view that does not know it.

A dimension's terrain is declared with `AxionApi.get().physics().setDimensionTerrain(dimension,
Optional.of(DimensionTerrain.Terrain.NONE))`: a dimension without terrain has its unloaded sections empty (see
`PHYSICS.en.md`, "Flying without terrain"); `dimensionTerrain(level)` reads the terrain in force and its source.

`assembly.rail()` gives the rails of a vehicle that declares them ([ADR-218](../decisions/ADR-218.md) D10): `bogies()`,
each with its name, on its track or derailed, its speed, its travel, the slope and the curvature under it; `place()`
puts it back on the nearest track at the next step, `derail()` derails it. On the server, on the authoritative thread.
`assembly.railTracks()` gives the tracks an assembly carries (`rail_tracks`): `sections()`, `switches()`,
`sectionActive(name)`, `switchBranch(name)`; `setSection(name, running)` and `setSwitch(name, rank)` set what no source
commands, kept by the save, and return false for the rest.

`registrar.registerRailProvider(name, provider)` provides tracks that neither Minecraft nor a model carries
(`RailProvider`, pure and deterministic, called for each held 16-block section, no chunk loaded);
`registrar.registerRailListener(listener)` follows the sections bogies enter and leave, their placements and their
derailments (`RailListener`, on the server). See the vehicle guide, "A track a mod provides".

## Listing your vehicles in your own tab

AXION already shows every loaded vehicle in its "AXION vehicles" tab. A mod that wants them together with its other items
asks the API for their stacks (`AxionApi.vehicleItem`); it registers no item. The witness addon's tab:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleGarage.java:tab"
```

Tabs are rebuilt when the list of vehicles changes (reload, server joined). The stack is empty for a definition that is
missing or is not a vehicle.

## The rules

- **Threading.** What changes the world or an assembly is done on the authoritative thread (the server thread); elsewhere,
  `IllegalStateException`. Reads return snapshots.
- **Sides.** The server is authoritative: simulation, variables and tuning are changed on the server.
- **Stability.** `@Stable` keeps its signature and does not disappear within the 1.x series; `@Experimental` may still
  change. AXION's CI compares the API with a reference version on every push.
- **Version.** `AxionApi.get().version()`; `ApiVersion.satisfies(required)`.
- **No recompiling AXION.** An addon adds content and behaviour through these entry points; it does not need to touch
  classes outside `dev.axion.api`, which may change without notice.

## All types

List generated from the sources (`python tools/docs/api_reference.py`); an empty Stability column means an annotation.

<!-- api:types:debut -->

### `dev.axion.api`

The facade, the engine state, the version.

| Type | Kind | Stability | Role |
|---|---|---|---|
| `ApiVersion` | record | `@Stable` | Version of the public API, in semantic versioning. |
| `AxionApi` | interface | `@Experimental` | The facade of AXION ENGINE's public API: `AxionApi.get()`. |
| `Experimental` | annotation |  | Marks an experimental API element: it may change. |
| `Internal` | annotation |  | Marks an element reserved to the implementation. |
| `RuntimeState` | enum | `@Experimental` | Where the engine stands. |
| `Stable` | annotation |  | Marks a stable API element. |
| `StateCause` | record | `@Experimental` | One cause of the engine state. |

### `dev.axion.api.content`

Declare content and read what is loaded.

| Type | Kind | Stability | Role |
|---|---|---|---|
| `AxionContent` | class | `@Experimental` | The names a mod uses to send its content to AXION through Forge's inter-mod messages. |
| `BlockMaterialMapping` | record | `@Experimental` | Block to physics material mappings written in Java. |
| `ChannelOutput` | record | `@Experimental` | What a procedural track hands to a mod's channel, on one frame. |
| `ChannelSink` | interface | `@Experimental` | A mod's channel: a `procedural` track names it as its `channel`. |
| `CollisionGroup` | record | `@Experimental` | A collision group a mod declares. |
| `CommandAuthorizer` | interface | `@Experimental` | An optional adapter that says who may run AXION's commands, in place of the operator level (ADR-243 D12). |
| `ContentKind` | enum | `@Experimental` | The families of content a mod registers with AXION. |
| `ContentProvider` | interface | `@Experimental` | A mod's content, as it declares it to AXION. |
| `ContentQuery` | interface | `@Experimental` | What AXION did with the registered content: which definitions are loaded, and why another was refused. |
| `ContentRegistrar` | interface | `@Experimental` | What a `ContentProvider` receives: the means to declare its mod's content. |
| `DefinitionBuilder` | class | `@Experimental` | The builder of a definition: one method per schema field. |
| `DefinitionDescription` | record | `@Experimental` | What a loaded definition declares, as its document writes it. |
| `DefinitionDocument` | class | `@Experimental` | A definition built in Java: the same document as a JSON definition file. |
| `DefinitionRef` | record | `@Stable` | A reference to a definition, by its id. |
| `DefinitionSection` | record | `@Experimental` | An extension section of a definition: an entry of `custom`. |
| `RegistryEntry` | record | `@Experimental` | A resolved entry of a content registry: a physics material or a tire, with the values AXION applies. |
| `SectionValidator` | interface | `@Experimental` | Judges a mod's extension sections. |

### `dev.axion.api.assembly`

The objects in the world: create, read, act, listen.

| Type | Kind | Stability | Role |
|---|---|---|---|
| `ActionHandler` | interface | `@Experimental` | An action a mod adds to the closed list of a definition's actions. |
| `AnimationControl` | interface | `@Stable` | Drives an assembly's animations. |
| `Assembly` | interface | `@Experimental` | A runtime assembly: the AXION object behind an `AxionEntity`. |
| `AssemblyListener` | interface | `@Experimental` | Follows, on the server, assemblies appearing, disappearing, changing scale and touching a fluid. |
| `AssemblyService` | interface | `@Experimental` | Spawns and finds assemblies. |
| `CarryListener` | interface | `@Experimental` | Follows, on the server, what gets onto an assembly and off it. |
| `Contact` | record | `@Experimental` | A contact of an assembly, as the engine reports it to its listeners. |
| `ContactListener` | interface | `@Experimental` | Follows, on the server, the impacts of assemblies. |
| `ContentEventListener` | interface | `@Experimental` | Receives the content events of assemblies, declared in `events`. |
| `CustomData` | interface | `@Stable` | Custom data a third-party mod attaches to an assembly. |
| `DriverInputListener` | interface | `@Experimental` | Observes, on the server, what the driver of an assembly commands. |
| `Energy` | interface | `@Experimental` | A vehicle's energy: its stores, as the native engine simulates them. |
| `EnergyStore` | interface | `@Experimental` | One energy store of an assembly, named in `energy.stores`. |
| `FluidContact` | record | `@Experimental` | A body of an assembly touching a fluid, or leaving it: the trigger of a splash or a spray. |
| `InteractionHandler` | interface | `@Experimental` | An interaction a mod adds to the closed list of a definition's interactions. |
| `InteractionListener` | interface | `@Experimental` | Follows the interactions of assemblies on the server, and may refuse them. |
| `JointCommand` | record | `@Experimental` | A command to a joint motor (CAP-77): a target or a speed, a force and a speed limit; each quantity present is commanded, one absent stays with what is under it. |
| `JointResult` | enum | `@Experimental` | What became of a request on a joint: the command is held, or the request is refused and changes nothing. |
| `JointView` | record | `@Experimental` | A joint of an assembly at one instant (CAP-77): its name, type, position and speed. |
| `Joints` | interface | `@Experimental` | The joints of an assembly and the command of their motors (CAP-77): drive holds a command until release. |
| `Launch` | record | `@Experimental` | How an assembly is spawned off a carrier: from a point of it, at its velocity there, plus an added velocity. |
| `Loads` | interface | `@Experimental` | The loads an assembly carries (CAP-34): what the game holds other than as a body, such as the earth in a bucket or an inventory, and that must weigh. |
| `Modifier` | record | `@Experimental` | A modifier: what one cause does to a parameter of one instance. |
| `Nodes` | interface | `@Experimental` | The state of an assembly's nodes, by their name in the model. |
| `Parameters` | interface | `@Experimental` | The adjustable parameters of one assembly: mass, engine torque, brakes, tire grip... |
| `Seat` | record | `@Experimental` | A seat of an assembly, as its definition declares it. |
| `SeatListener` | interface | `@Experimental` | Follows the seats of assemblies on the server, and may refuse a mount or a dismount. |
| `SeatLook` | record | `@Experimental` | Where the occupant of a seat is looking, in the seat's frame, in radians. |
| `SeatResult` | record | `@Experimental` | What became of a request to seat an entity. |
| `Socket` | interface | `@Experimental` | The place in the world of a socket a definition declares. |
| `SyncedDataListener` | interface | `@Experimental` | Told, on the client, of a mod's data the server sends. |
| `TerrainAhead` | record | `@Experimental` | How far the terrain ahead of an assembly is ready: the distance to the first chunk the world would not follow, and whether the whole horizon is ready. |
| `ThrusterIngestListener` | interface | `@Experimental` | Sees a thruster take an item or an entity into its intake, and may refuse it. |
| `Transform` | record | `@Stable` | Position, orientation and scale of an assembly or of a node in the world. |
| `Variables` | interface | `@Experimental` | The content variables of one assembly, as its definition declares them. |

### `dev.axion.api.vehicle`

Vehicles: state, driving, controllers.

| Type | Kind | Stability | Role |
|---|---|---|---|
| `AddonSource` | interface | `@Experimental` | A mod's procedural source, named `<modId>:<name>` wherever a source is named. |
| `BalanceView` | record | `@Experimental` | The balance of a two-wheeler at the start of a tick: fallen or not, and the lean it holds. |
| `BodyView` | interface | `@Experimental` | The state of one body of a vehicle at the start of a tick: attitude, velocities, contact, immersion. |
| `ControllerOutput` | interface | `@Experimental` | What a controller writes for one tick; valid during its call only. |
| `DriverInput` | record | `@Experimental` | What drives a vehicle: a seated player's input, or the one a mod sets. |
| `LegListener` | interface | `@Experimental` | Follows, on the server, the feet a walking vehicle plants and lifts, with the point, the block and the material of the ground (CAP-64). |
| `LegsView` | record | `@Experimental` | The legs of a walking vehicle at one instant (CAP-64): each foot, its contact, the target of its step, the material of its ground, and the gait. |
| `Rail` | interface | `@Experimental` | The rails of a rail vehicle: its bogies at the start of a tick, putting it back on the track, derailing it. |
| `RailListener` | interface | `@Experimental` | Follows, on the server, the sections the bogies of a rail vehicle enter and leave, and their derailments. |
| `RailProvider` | interface | `@Experimental` | A mod's source of tracks for rail vehicles, asked for each held 16-block section. |
| `RailTracks` | interface | `@Experimental` | The tracks an assembly carries: its commanded sections and its switches, read and set. |
| `TrackView` | record | `@Experimental` | The state of one track of a vehicle at the start of a tick: its band, its contact, its road wheels. |
| `VehicleControl` | interface | `@Experimental` | A vehicle as the API sees it: its state, its controllers, its driving by a mod. |
| `VehicleController` | interface | `@Experimental` | A vehicle controller: each tick it reads the vehicle and writes its outputs. |
| `VehicleView` | interface | `@Experimental` | The state of a vehicle at the start of a tick. |
| `WheelView` | interface | `@Experimental` | The state of one wheel at the start of a tick. |

### `dev.axion.api.attach`

Attachments.

| Type | Kind | Stability | Role |
|---|---|---|---|
| `AttachResult` | record | `@Experimental` | What became of a request to attach. |
| `AttachmentListener` | interface | `@Experimental` | Follows the attachments of the server, and may refuse them. |
| `Attachments` | interface | `@Experimental` | The attachments of an assembly: those of its sockets. |
| `Release` | record | `@Experimental` | How a detached attachment is let go: with or without collision against its carrier until they are clear. |

### `dev.axion.api.physics`

Physics queries.

| Type | Kind | Stability | Role |
|---|---|---|---|
| `BoxHit` | record | `@Experimental` | What a box swept or overlapped against an assembly touched: the assembly, its body and collider, the fraction or depth, and the normal (ADR-243 D8). |
| `DimensionEnvironment` | record | `@Experimental` | The environment of a dimension (CAP-83, ADR-214): its gravity, wind and air, each field optional. |
| `DimensionEnvironmentSetting` | record | `@Experimental` | The environment in force in a dimension, and the source of each of its fields. |
| `DimensionSpeedCap` | record | `@Experimental` | The speed cap in force in a dimension, and the source that set it (CAP-107, ADR-211). |
| `DimensionTerrain` | record | `@Experimental` | What terrain a dimension has, for a section whose chunk is not loaded (CAP-112). |
| `DistanceScale` | record | `@Experimental` | The distance scale of a dimension (CAP-113, ADR-207): what a craft far from everything covers in blocks is its real speed divided by the scale. |
| `DistanceScaleSetting` | record | `@Experimental` | The distance scale in force in a dimension, and the source that set it. |
| `EnvironmentSample` | record | `@Experimental` | What the environment is at a point and an instant (ADR-214): the dimension's, its gusts and the mods' zones included. |
| `EnvironmentZone` | record | `@Experimental` | An environment zone a mod declares in a dimension (ADR-214 D3, CAP-95): wind, gusts, air, gravity, rain, wetness and grip over a box, a sphere or the whole dimension. |
| `EnvironmentZones` | interface | `@Experimental` | The environment zones of a dimension, that mods declare (ADR-214 D3, CAP-95). |
| `FluidDensitySetting` | record | `@Experimental` | The density in force for a fluid type, and the source that set it (ADR-213). |
| `MassProperties` | record | `@Experimental` | The mass of an assembly, its dynamic bodies together: centre of mass and inertia tensor (CAP-114, ADR-211). |
| `PhysicsService` | interface | `@Experimental` | A mod's physics queries against assemblies. |
| `RayExclusion` | enum | `@Experimental` | What a ray goes through when it excludes an assembly. |
| `RayHit` | record | `@Experimental` | What a ray hit. |
| `SpeedLimit` | record | `@Experimental` | The effective top speed of an assembly, and the source that gives it (CAP-107, ADR-211). |

### `dev.axion.api.hud`

The dashboard.

| Type | Kind | Stability | Role |
|---|---|---|---|
| `DashboardCanvas` | interface | `@Experimental` | The canvas of a dashboard widget: its rectangle on screen. |
| `DashboardWidget` | interface | `@Experimental` | A dashboard widget: what an addon draws for the player seated in a vehicle that names it. |

### `dev.axion.api.input`

The player's input: AXION provides no keys.

| Type | Kind | Stability | Role |
|---|---|---|---|
| `InputAction` | enum | `@Experimental` | The actions a seated player triggers with a press, which the engine counts: gear up and down, mouse mode, mouse recentre. |
| `InputFrame` | class | `@Experimental` | What the player commands on one client tick: held commands, presses, attitude, free look; the frame an input provider fills. |
| `InputProvider` | interface | `@Experimental` | A mod's source of input for vehicles: the engine asks it, every client tick, what the player commands; AXION provides no keys. |

### `dev.axion.api.quality`

Quality.

| Type | Kind | Stability | Role |
|---|---|---|---|
| `QualityForceResult` | record | `@Experimental` | What became of a request to force a quality level. |
| `QualityHold` | interface | `@Experimental` | A quality level a mod holds on this player until it releases it. |
| `QualityListener` | interface | `@Experimental` | Learns of every quality change. |
| `QualityProfile` | record | `@Experimental` | What quality is worth right now, and why. |
| `RenderQuality` | record | `@Experimental` | The rendering degradation steps taken on this player. |
| `SimulationQuality` | record | `@Experimental` | The degradation tier of the simulation. |
| `SubsystemQuality` | record | `@Experimental` | The level of one subsystem on this player. |

### `dev.axion.api.damage`

The description of an impact.

| Type | Kind | Stability | Role |
|---|---|---|---|
| `DamageEvent` | interface | `@Experimental` | An impact an `DamageListener` judges before it is queued: its point, energy and author, which it can reduce or cancel. |
| `DamageListener` | interface | `@Experimental` | A mod's say over damage: judge an impact (refuse or reduce it, never worsen it), judge physical impacts per assembly and tick, and receive heavy damage. |
| `DamageOutcome` | record | `@Experimental` | What an impact did: the status, energy in, absorbed and remaining, whether it went through and where it left, the parts it hit and its author. |
| `DamageRecord` | record | `@Experimental` | One line of the log of heavy damage: tick, dimension, assembly, part, energy, stages, health and author. |
| `DamageService` | interface | `@Experimental` | A mod's damage: apply an impact to an assembly and read what it did, read and set part health, repair, read the log of heavy damage (CAP-11, ADR-243). |
| `DamageTicket` | interface | `@Experimental` | The answer to an applied impact, resolved at the end of the tick: its `DamageOutcome`. |
| `DeformationView` | interface | `@Experimental` | The metal of an assembly: where it went, per part and per region, and how to straighten it. |
| `ImpactFlag` | enum | `@Stable` | The nature of an impact. |
| `ImpactSource` | interface | `@Stable` | The origin of an impact. |
| `ImpactSpec` | interface | `@Stable` | The description of a physical impact. |
| `ImpactSpecFactory` | interface | `@Stable` | Builds `ImpactSpec` builders; provided by the implementation. |
| `PartHit` | record | `@Experimental` | One part an impact hit, with its stage before and after, its health and the energy it absorbed. |
| `PartView` | record | `@Experimental` | The health and stage of one part of an assembly. |
| `RegionView` | record | `@Experimental` | What one region of metal shows: its grid, how far its nodes went, its torn cells. |

### `dev.axion.api.diag`

Diagnostics.

| Type | Kind | Stability | Role |
|---|---|---|---|
| `Diagnostics` | interface | `@Experimental` | What the engine says about itself: its recent errors and its metrics. |
| `ErrorReport` | record | `@Experimental` | An error AXION logged. |
| `MetricReading` | record | `@Experimental` | The value of a metric at the time of the call. |

### `dev.axion.api.testing`

An addon's tests.

| Type | Kind | Stability | Role |
|---|---|---|---|
| `AxionGameTests` | class | `@Experimental` | Helpers for an addon's GameTests, using the public API only. |

<!-- api:types:fin -->

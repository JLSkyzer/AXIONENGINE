# Impacts and damage

What the engine computes when something hits, crushes or presses on an assembly (C-41, [ADR-235](../decisions/ADR-235.md)), and what that
energy does to the health of its parts (C-35, [ADR-236](../decisions/ADR-236.md)). It also bends the collision along the deformation field and moves whatever is mounted on it.

## What an impact carries

The energy of an impact is what the contact really dissipated during the tick, friction included. A resting object, however
heavy, dissipates nothing.

It is split between the two sides according to their hardness (`hardness_pressure`): the softer one takes more. Against a stone wall, a
car body takes nearly all of it; against another car body, half. Each side then keeps `energy_absorption` of its share. The two
together never exceed the energy of the impact.

Each impact gives the part hit, the point, the normal, the speed, the energy, the depth, its **origin** (contact, fall, crush,
explosion, projectile, fire, API) and its **nature**:

| Nature | When | Effect |
|---|---|---|
| sharp (`SHARP`) | the touched area is under 2 cm on each side | deeper, over a smaller area (`damage.default_sharp_factor`) |
| blunt (`BLUNT`) | a large area, or a fall onto the terrain | shallower, over a larger area (`damage.default_blunt_factor`) |
| continuous (`CONTINUOUS`) | a sustained load | see below |

## Materials set the depth

| [Material](MATERIALS.md) key | Effect |
|---|---|
| `hardness_pressure` | the pressure the material holds: half of it, and a sustained load sinks twice as deep |
| `energy_absorption` | the share of the energy kept as deformation and damage |
| `indenter_radius_ref` | the radius of the print when the geometry gives no larger one |

**Sheet metal is not solid steel.** `hardness_pressure` is that of the **solid** material: with steel (750 MPa), a car wheel leaves no
mark, and a road crash leaves no dent. A car body is hollow: declare its parts as `axion:sheet_metal`, or a material of your own whose
hardness **and** yield strength (`yield_strength`) are much lower, around 0.15 and 1 MPa. With the hardness alone, the dent springs back
(see [Materials](MATERIALS.en.md)).

**A roof is softer than a front end.** It holds around 40 kPa: give it 4.5e4 Pa so that a heavy machine driving over it dents it deeply. The hardness goes down to 1e4 Pa. It dents, it does
not collapse: a cabin that flattens belongs to M7.

**The harder the crash, the more the metal folds.** A small hit leaves a cap the size of what strikes. A road crash goes beyond it: the dent keeps the
volume its energy crushes, widens, and what a cell can no longer take pushes the next one. The metal it squeezes folds like an accordion: a hood rises behind a
bumper that moves back. The depth stops at the region's `max_disp`, half of the smallest dimension of the part ([ADR-253](../decisions/ADR-253.md)).

**A crash takes the shape of what you hit.** A wall pushes in the whole face it meets, a pole only its width. There is nothing to declare.

**A small hit does not dig forever.** At the bottom of a dent deeper than its own it adds almost nothing: a machine that shakes on top of another does not end up going through it. A road
crash always digs, even into a wreck.

**A crumple zone.** The front of a car is made to crush, the cabin is not. Say so with a [zone](#damage-the-health-of-parts): `deform_multiplier` multiplies the dents, not the loss of
health.

```json
"damage_zones": [
  { "name": "front_crumple", "part": "front_bumper", "deform_multiplier": 2.5 }
]
```

It is also the setting for an enlarged model: a car at scale 1.5 that keeps its real mass has the same energy for a body three times as large, and looks barely
marked.

**A crash dents everything that is there.** The part that was hit, and the other parts of the same body within reach: the hood and the
body panels sink with the chassis, each according to its material. A part that a joint sets apart, a door for instance, only takes its own
hits. Health stays with the part that was hit.

## Slow loads

A press, a bucket, a resting weight, a wheel or a track needs no speed: its **force** sinks into the material down to the depth where the
material holds it, or down to the limit of the sheet (`max_disp` of its region), then nothing more. A machine parked on a wreck does not eat
through it. The sinking speed is `damage.crush_speed`.

Under a wheel, a track or a leg, whatever is crushed takes the whole force. The machine itself is only marked beyond three times its
resting load: driving does not damage it, landing from a jump does.

## Scraping is not hitting

A hull that runs along a quay slides over metres for a few millimetres of depth: its friction spends a lot of energy without pressing any harder. It
therefore only dents up to the level of what presses; the rest wears the surface. The metal is never pushed further along itself than inwards.

## Who caused it

Each impact carries the entity responsible: the driver of the machine that hits, otherwise whoever pushed it. A car pushed into another
one therefore names the pusher. The engine remembers it for `damage.author_memory_s` seconds.

## Collision follows the metal

A dent can be seen, and touched: the solver, players and mobs, standing passengers and rays all read the bent shape of **this** machine. An intact
assembly shares the shapes of its definition and costs nothing; fully repaired, it goes back to them. A load left on a repaired sheet
dents it again, to the same depth.

- Every collider of a deformable part follows, on a dynamic, **fixed** (a guard rail) or **driven** (a platform) body. To freeze one, put
  [`no_refit`](ASSETS.en.md) on it: a chassis that must stay straight, for instance.
- A shape is rebuilt once the metal has moved by more than `deformation.collider_refit_threshold` (4 cm) since the last time, at
  `budgets.max_collider_refits_per_tick` (8) per tick; the others wait their turn, those near a player first. The gap between what you see and what
  you touch is therefore of that order.
- The bent shape is made of convex pieces, 64 at most per collider: a badly crumpled sheet is followed less finely.
- **Bending is not a hit**: nothing wakes up, no velocity changes. An object asleep on a sheet that sinks beneath it stays there until something
  wakes it.
- **Mass does not change.** Beyond `deformation.mass_update_threshold` (5 % of volume), the centre of mass and the inertia follow the shape; a mass
  declared in the definition stays untouched.

`/axion metrics` gives `axion.refit.*` (rebuilt, straightened, failed, waiting, duration) and `axion.deform.collider_lag_um`, the largest pending lag, in
micrometres. For a remote player, the same shape is rebuilt from the hits received: they walk into the dent, and their predicted vehicle rests on
it. Details are in [ADR-238](../decisions/ADR-238.md) and [ADR-240](../decisions/ADR-240.md); what travels is in
[Networking](NETWORKING.en.md).
## Damage: the health of parts

Each impact is split, once per tick, between four uses: **deformation**, **structure** (what breakage will read in M7), **surface wear**
(paint, in M9) and **loss** (heat, noise). The split follows the material of the piece that was hit:

| [Material](MATERIALS.md) key | Role |
|---|---|
| `damage_multiplier` | scales the energy that counts (glass takes more than armour) |
| `plasticity` | the share of the stress that bends rather than breaks |
| `yield_strength`, `fracture_strength` | the stresses at which the sheet bends and at which it breaks |
| `hardness` | the harder the material, the less it wears on the surface |
| `flags`: `brittle`, `non_deformable` | a brittle material does not bend, it breaks; a non-deformable one never bends |

A part with `health` (in hit points) loses `energy / damage.energy_per_health_point` of it. When it crosses a threshold (`stages.scratched`, `damaged`, `heavy`,
95 %, 65 % and 30 % of its health by default) it changes **stage**: `INTACT`, `SCRATCHED`, `DAMAGED`, `HEAVY`, `DESTROYED`. A repair only brings it back to the
previous stage above the threshold plus `damage.stage_hysteresis`, so the stage does not flicker. `propagation` sends a share of the energy to the parent part.

**Zones** (`damage_zones`) give a multiplier to a node, a part or a region, and chain through `parent` (eight levels at most). A zone that designates nothing is
a parent zone: it only carries its multiplier down to its children.

### What a stage triggers

```json
"on_part_stage": {
  "door_l": {
    "DAMAGED": { "swap_mesh": { "node": "door_l", "with": "door_l_dented" }, "emit_event": "door_dented" },
    "HEAVY":   { "jam_joint": "door_l_hinge", "disable_seat": "passenger_left" },
    "INTACT":  { "show_node": "door_l" }
  }
}
```

Entering a stage plays its actions in this order: `set_variable`, `emit_event`, `hide_node`, `show_node`, `swap_mesh`, `set_material_param`, `jam_joint`,
`disable_seat`, `play_animation`. A part that skips several stages plays the ones it crossed, in order; a repair plays only the stage it lands on. `break_joint`,
`detach_part` and `spawn_debris` belong to M7: schema 19 refuses them, by name.

### Showing damage without deforming

Not everything bends: a window, a headlight, a wooden crate, or anything at all for a player who turned deformation off (`Q-0`). A part then says what it **shows** and what
it **collides with** at each stage, using **nodes** of the model (schema 22):

```json
"parts": [ {
  "name": "headlight", "root_node": "headlight", "health": 40, "flags": ["no_deform"],
  "meshes": { "intact": "headlight_new", "damaged": "headlight_cracked", "destroyed": "headlight_broken" },
  "collider_variants": { "DESTROYED": "headlight_broken_hull" }
} ]
```

- `meshes`: only one of the nodes is drawn at a time. `damaged` serves from stage `DAMAGED`, `destroyed` from `DESTROYED`. A variant you leave out (or `null`) falls back to the least
  damaged one you wrote. Put the three nodes **side by side**: a variant placed under `intact` would hide with it, and loading tells you so.
- A part **that deforms** shows its dent, not `damaged`: only `destroyed` replaces it. `damaged` serves it at `Q-0`, or when the server deforms nothing.
- `collider_variants`: from `SCRATCHED`, `DAMAGED`, `HEAVY` or `DESTROYED` on, the collider of the named node replaces the part's. A stage you leave out keeps the last one reached; once
  repaired, the part takes its own back. It only serves what does not deform, and as a fallback when the metal is too crumpled to be recut. The node must be on the same body as
  the part; its collider never acts before its stage.
- The `hide_when_destroyed` flag makes the part disappear once destroyed (every schema). Its collider stays: give it a smaller `collider_variants.DESTROYED` if needed.
- A part without `health` never changes stage: loading says so if it declares one of these keys.
- Before schema 22, `meshes` and `collider_variants` are read with no effect, and loading says so.

For a freer effect, `on_part_stage` (above) hides, shows or swaps any node.

### What is accepted but waits for another milestone

A definition may already write `structural_links`, `on_detach`, `repair_rule`, `detach_threshold`, `structural_capacity`, `repair_item` and the flags `detachable`, `critical`,
`structural`, `internal`, `repairable`, `spawns_debris` (M7), `particles` (M8) or `wear` (M9). Nothing runs them yet: loading names them, one line per milestone.

### What a stage does to parameters

```json
"damage": { "parameters": { "engine_block": { "max_power": { "DAMAGED": 0.8, "HEAVY": 0.4, "DESTROYED": 0.0 } } } }
```

For each parameter, take per part the factor of the highest declared stage the part has reached; the product over the parts is the parameter's factor. The engine adds
the `axion:damage` cause (`base × (product − 1)`), which `parameters()` and the API list like any other.

### What an assembly does to entities and to its occupants

```json
"damage": {
  "entities":  { "hurt": true, "push": false, "multiplier": 0.5 },
  "occupants": { "multiplier": 1.0, "threshold_speed": 6.0 }
}
```

`entities` sets what the assembly does to the entities it hits; what is not written follows `physics.entity_damage` and `physics.entity_push`. `occupants` is **absent by
default**: those it carries only suffer if the definition says so. Above `threshold_speed` (m/s, relative speed of an impact), each living occupant takes the fall
curve of that speed, times `multiplier`.

From schema 22, a **part** can have rules of its own, under the same names:

```json
"parts": [
  { "name": "bull_bar", "root_node": "bull_bar", "damage": { "entities":  { "hurt": true, "multiplier": 3.0 } } },
  { "name": "mattress", "root_node": "mattress", "damage": { "entities":  { "hurt": false, "push": true } } },
  { "name": "door",     "root_node": "door",     "damage": { "occupants": { "multiplier": 2.0 } } }
]
```

What the part writes **replaces** the assembly's rule for its own contacts; what it leaves out follows it. `entities` applies when this part touches an entity,
`occupants` when this part is hit. When several parts touch the same entity in one tick, it is pushed by all those that push, and hurt once, by the one that hurts the
most. A collider under no part counts as the first one, as it does for damage; a part without a `root_node` cannot have a rule.

### Minecraft damage

Anything that calls `hurt` on an assembly — sword, arrow, explosion, fire, lava — becomes an impact. The **damage type** picks the profile, in
`data/<namespace>/axion/damage_sources/<name>.json`, which the mod registers:

```json
{ "schema": 1, "type": "minecraft:arrow", "energy_per_damage_point": 60.0, "origin": "projectile",
  "flags": ["sharp"], "sample_mode": "direct_entity" }
```

`sample_mode` says where the point comes from: `center`, `direct_entity` (the position of the direct entity, a projectile), `attacker_aim` (the attacker's view),
`explosion` (the engine samples the envelope from the explosion's centre, which Minecraft announces through `ExplosionEvent`; the reach is recovered from the damage dealt, the distance and the assembly's exposure). A damage type with no file gives a blunt impact of `damage.default_energy_per_point` joules
per point at the centre of mass, with one warning.

A block that hurts whatever touches it (a fire, a cactus) acts on the part whose collider it touches, every tick, if it is in the `axion:harms_assemblies` block tag. A
datapack or a mod adds its own through `data/axion/tags/blocks/harms_assemblies.json`; the block must deal its damage to any entity (`entityInside`), not only to living
ones as a campfire does.

Server and client must hold the same files: their fingerprint is in the handshake, and a client that differs is refused,
with the reason.

### The budget

At most `damage.max_assemblies_per_tick` assemblies are processed per tick, **in turn**; what time does not allow stays queued (`damage.pending_queue_max`) and goes to the
next tick, in order. Nothing is lost: beyond the queue, an incoming impact merges into the strongest of its own (`axion.damage.forced_merges`).

## Damage, from a mod

The engine gives the means; the game rule — what a weapon is worth, who may repair, what it costs — stays with the mod ([ADR-243](../decisions/ADR-243.md)).
`AxionApi.damage()` returns a `DamageService`, and a mod registers a `DamageListener` with `ContentRegistrar#registerDamageListener`.

### Applying an impact and reading what it did

```java
ImpactSpec impact = ImpactSpec.builder()
        .point(hit).normal(normal).energy(1800f).flags(ImpactFlag.SHARP).author(shooter).build();
AxionApi.get().damage().apply(assembly, impact).whenDone(out -> {
    // out.status(), out.energyIn(), out.energyAbsorbed(), out.energyRemaining(), out.through(), out.exitPoint(), out.parts()
});
```

The ticket resolves **at the end of the tick** in which the impact left. Its `DamageOutcome` gives the status (`APPLIED`, `CANCELLED` by a listener, `MISSED` if
no part was hit, `LOST` if the assembly is gone or damage is off), the energy in, absorbed and remaining, **whether the hit went through** (at least one part destroyed)
with its **exit point** (the ray of the hit, extended, leaves the assembly's bounding box), each part hit (stage before and after, health, energy absorbed) and the **author**.
Several hits by the same author on the same assembly in the same tick share their parts, and the result says so (`merged`).

The point, the normal and the energy are required. The area (`area`), the mass (`effectiveMass`) and the origin (`source`) are said when you know them;
without an area, the engine derives it from the dent. `/axion damage <target> hit <energy> [<point>]` does the same from the console, to try things out.

Every impact carries an **author** (`ImpactSpec.Builder#author`): the report, the log and the listeners receive it. Without one, the hit has none.

### Refusing or reducing

A `DamageListener` has two paths, because damage has two entries:

- impacts that enter **through Java** (a Minecraft hit on the assembly, or `DamageService#apply`) pass one by one through `impact(DamageEvent)`: `event.scale(0.5)` reduces,
  `event.cancel()` refuses. One can only lighten: a factor above 1, negative or not finite is ignored, reductions compose by product, a refusal is final. There is no
  « invulnerable » state in the engine: a mod that protects an assembly does it through this judgment.
- **physical** impacts (contacts, falls, crushing) resolve in the native side, with no pass through Java: the listener says `judgesPhysicalImpacts()` and returns
  `physicalFactor(assembly)`, a factor from 0 to 1 that the native side applies to the energy of every impact of that assembly **for that tick** (it is set again every tick).

A listener's exception is logged naming the mod and refuses nothing; `content.listener_strikes` exceptions in a row disable it (`E-1012`).

### Part health, repair

`parts(assembly)` returns the health and stage of every part that has one; `setPartHealth(assembly, part, 0..1)` sets it (stages and their actions follow as after an
impact); `repair(assembly)` gives all parts their full health. What a repair costs is **not** in the engine: the mod charges in its own way, then calls.
`/axion repair <target> [<part>]` is the same as a command, at no cost.

### Reading and straightening the metal

Health and shape are two things: a healed part stays dented until someone straightens it. `assembly.deformation()` returns the metal as it is right now:

```java
DeformationView metal = assembly.deformation();
if (metal.maxDisplacement("capot") > 0.05f) {     // more than 5 cm
    metal.restore("capot", 0.1f);                 // one hammer blow: a tenth of what is left
}
for (RegionView region : metal.regions()) {       // a large part has several: coque.t0, coque.t1…
    log(region.part() + ": " + region.maxDisplacement() + " m, " + region.tornCells() + " torn cells");
}
```

- The view is a **snapshot**: its measures no longer move. Take another one to see what follows, `restore` included.
- `restore(part, 1f)` erases the dent, `restore(1f)` all of them. On the server only; players see it at the same moment. What it costs is up to your mod.
- On a client, the view reads the field it received and shows; it is empty before that.
- `sampleField(region)` copies the displacement of every node, in metres: for a tool, not for every tick.
- A part the assembly does not have is an error whose message names the ones it has. A part without metal returns 0.

`/axion deform <target> show` lists the dented regions, `reset` straightens them all.

### Learning that a part is damaged

`DamageListener#stageChanged(assembly, record)` tells every part that changes stage, damaged or repaired, whatever the energy. `DamageListener#deformed(assembly)` tells, once per tick at most, that impacts have
deformed the metal; `assembly.deformation()` tells where.

### The log of heavy damage

Damage of at least `damage.log_threshold_energy` (100,000 J by default, a design value) on one part in one tick enters the log (`damage.log_size` lines, 256 by default, most recent
first), the server log, and reaches `DamageListener#heavyDamage(DamageRecord)` — with the author. `DamageService#recent(n)` and `/axion damage log [n]` read it back.

### Three multipliers per dimension

`damage.deform_multiplier` (dents), `damage.health_multiplier` (part health) and `damage.tear_multiplier` (tearing, the structure energy that M7 will read) multiply what
the dimension **suffers**: 1 changes nothing, 0 removes the effect, 2 doubles it, up to 16. The native side applies them before the impact goes to the field and to the network: clients replay
what the server applied. A dimension overrides them, key by key, in `axion-server-overrides.toml`:

```toml
[dimensions."minecraft:the_nether".damage]
deform = 0.5
tear = 0
```

### Transfer through an attachment

An attachment whose socket declares `"transfer": { "damage": 0.4 }` lets 40 % of the energy the assembly takes pass to the assembly at the other end (T-895). The transfer is
breadth-first, **each assembly receives at most once** (a loop of attachments does not make energy circle), it stops at `attachment.max_chain` attachments, drops what is below
`damage.min_impact_energy`, and keeps the author. Listeners judge transferred energy like a Java impact.

### `sweep` and `overlap`

`PhysicsService#overlap(level, box, excluded)` returns the `BoxHit`s of the assemblies a box penetrates (body, collider, depth, shortest exit);
`PhysicsService#sweep(level, box, motion, excluded)` returns the first contact of a moving box (fraction of the path, normal). On the server they read the collision **as deformation
reshaped it**; a client judges against the definition where it draws it.

### Simulation paused, step by step

`/axion sim pause`, `resume`, `step <n>` (n native steps, one per tick, then pause), `budget <ns>` (the budget the simulation journal and the tiers judge against; the native side keeps
the one in the configuration) and `status`. Nothing else stops: the server, entities and players carry on.

### Who may run the commands

By default, operators (Forge level 2). A ranks or permissions mod plugs in with `ContentRegistrar#registerCommandAuthorizer(CommandAuthorizer)`: the first opinion
(`Optional<Boolean>`) wins; without one, Forge decides. AXION depends on no ranks mod.
## Saving: a dented vehicle stays dented

A saved world keeps, for each assembly, **the deformation field of every region, and the health, stage and absorbed energy of every part**
([persistence schema 10](../schema/persistence-10.md), [ADR-241](../decisions/ADR-241.md)). Reloaded, the vehicle is as it was: dented, its parts at
the stage they had, its condemned seats still condemned. Nothing is replayed: stage actions do not fire twice.

- **By name, not by rank.** The field is stored by region name, the damage state by part name. A definition that reorders, adds or removes regions or
  parts keeps what remains. A **renamed** part or region keeps its state if the definition declares it in `migrations` (`rename.parts`, `rename.regions`,
  schema 20).
- **Nothing is lost silently.** A region the definition no longer has is set aside and reported; a changed resolution or quantization step
  **resamples the field exactly once**, and the reload says so (`E-7013`, `axion.deform.restore_*` metrics). The engine **never writes a field at a lower
  resolution** to fit a limit.
- **Absorbed energy is kept in full**, beyond 65,504 J.
- **A shock still queued** when writing is distributed first: it is in the save.
- **A vehicle left behind** keeps its latest state: when its chunk unloads, what is written is the metal and the health of that moment, not those of the previous autosave.
- **The size** of an assembly is capped by `persistence.max_bytes_per_assembly` (512 KiB by default, `0`: no cap). Beyond it, the write is made **in full**
  and says so once (`E-1750`): nothing is truncated.
- **The placer** of a vehicle (the player who placed it, by the item or `/axion spawn`) is recorded. The placer only: no key, no ownership. A mod reads it on the server with `assembly.placer()`.
- **The recovery journal** lives in the world folder, `<world>/axion/journal`, and follows the world: restoring an older backup gives back that day's journal and
  resurrects no vehicle placed since. An old journal under `<gameDir>/axion/world/` is no longer read: copy its content into the new folder, or delete it.

### Making a wreck spawn

A definition at **schema 20** can declare an **initial state**: the health of some parts, and impacts it has already received.

```json
"initial_state": {
  "parts": { "caisse": 0.6 },
  "impacts": [
    { "point": [0.0, 1.0, 0.0], "normal": [0.0, 1.0, 0.0], "energy": 300000.0 }
  ]
}
```

- `parts`: the starting health fraction of each named part, from 0 to 1; an unknown part is refused by name.
- `impacts`: 64 at most, **point and normal in the assembly's frame**, energy in joules (10⁹ at most). They take the same path as a hit: the engine
  distributes them to parts, to the deformation field and to wear. The wreck **shows its field from the first page**.
- The initial state is given **once**, when the assembly is born. A save already carries what it produced: it is never replayed.

## What is mounted on the metal follows it

A dented panel carries what is mounted on it: a seat, a view, a light, a sensor, a socket, a wheel, a thruster, a lifting surface. The engine has a single mechanism,
which the definition tunes ([ADR-242](../decisions/ADR-242.md), CAP-124).

- **A node's shift** is the **plastic** displacement its panel has kept at the node's rest point, position only: elastic rebound carries nothing, and the node keeps its own
  rotation. The driver's seat in a vehicle whose dashboard is dented is therefore closer to the wheel, and the view with it. A part that cannot deform does not move
  and costs nothing.
- **What changes the driving is declared**, at schema 21, under `deformation.follow`:

```json
"deformation": { "follow": {
  "enabled": true,
  "nodes": ["antenna"],
  "wheels": true, "thrusters": true, "surfaces": true,
  "drag": { "gain": 1.5, "max": 1.0 }
} }
```

  `enabled` (default true) turns everything off when false. Sockets, seats, views, sensors, wheels, thrusters, lifting surfaces and envelopes follow without being named;
  `nodes` adds more (256 at most). `wheels`, `thrusters` and `surfaces` (default true) say whether the shift changes the driving: a wheel's anchor and ray, a thruster's
  thrust point, a lifting surface's point. `drag` raises `Cd·A` by `gain` (5 at most) per metre of mean plastic displacement, the rise being capped by `max` (default 1,
  4 at most); without a positive `gain`, drag does not change. **These gains are design values, not measured.**
- **A wheel jams** (`JAMMED`, bit 1 of its report flags) when its anchor has moved by more than `vehicle.max_suspension_misalignment` (0.15 m) or when its region is
  ruptured: it no longer turns. It does not detach: detaching, breaking a joint and spawning debris are stage actions that schema 19 still refuses (M7).
- **Hollow sheet metal.** Solid steel is not marked by a wheel (indentation pressure 7.5e8 Pa against 2.5e5 Pa under a 5 kN wheel on 0.02 m²). For a body panel, declare the
  part as `axion:sheet_metal` (see [Materials](MATERIALS.en.md)): it gives way under much lower pressures, **design values**.
- **A socket whose carrying part is lost** (destroyed, or one of its regions ruptured) is invalid, and its attachments are released with the cause `carrier_lost`
  ([Attachments](addons/attaches.en.md)). Its `misalignment()` says how far the panel moved it; an attachment whose gap exceeds its link's tolerance is released as "misaligned".
- **A door that follows its animation**: at schema 21, `drives_joint` makes the animated pose the target of the joint's motor (a position servo, with a `max_force`). Physics
  takes over when the animation ends; a door whose hinge is dented does not reach its target, and it shows.

Every player sees it, driving or not: each client reads what its own copy of the field carries along. A jammed wheel and a lost socket stay so after a save, until repaired.
Limit: an attachment's physical frame does not follow the dent, only its gap test sees it. `/axion metrics` gives `axion.follow.*`: nodes changed, ruptures, jammed wheels, assemblies, duration.

## Assumptions and limits

The model is a real-time approximation (R-1155), neither a Hertz contact nor a finite element computation: the material flows at constant
pressure under a sphere, the print is a shallow cap (at most half the radius), and strain rate does not matter. Details are in
[ADR-235](../decisions/ADR-235.md).

- The conversion values (`damage.energy_per_health_point`, `damage.default_energy_per_point`, the `energy_per_damage_point` of the example files) are **design values, to
  be tuned by eye**: none is measured.
- Part health and stages are saved, and travel to the clients ([Networking](NETWORKING.en.md)).
- The field of a resting wreck no longer counts toward `budgets.max_deformed_assemblies`. It keeps its memory as long as room is left; when room runs out, it is compressed without loss and wakes up at the first look.
- A zone that only designates a region resolves against the regions of the asset; if the asset has no such region, the definition is refused and says so.
- `DETACHED` is not reached by anything yet: a part only comes off from M7 on.
- A listener's factor on physical impacts reduces what damage and the field receive; it reduces **neither** the C-41 impact report (which mods read through events) **nor**
  what the assembly does to entities and occupants (CAP-21), which the definition sets.
- An attachment's transfer is not replayed on clients: it is damage, server only.
- `/axion deform <target> reset` clears the deformation field on the native side; what a client sees afterwards has **not** been checked in game.

The `damage.*` keys are in the [configuration](CONFIGURATION.md). `/axion metrics` gives the `axion.impact.*` counters: impacts, energy in
joules, merged, rejected, energies clipped to `damage.max_impact_energy`, clamped depths; and `axion.damage.*`: impacts distributed, deferred, force-merged, propagated,
rounding refusals, impacts without region, stage changes.

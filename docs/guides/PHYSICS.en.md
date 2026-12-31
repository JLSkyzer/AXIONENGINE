# Physics

What AXION ENGINE's physics does today (the foundation of M3, the joints of M4, then the water, the air and the
vehicle world of M5 and M5b), and how a pack drives it. The normative reference is still the specification (PART 10, sections 5.23 to 5.32); the
implementation choices are in the cited ADRs. Options are set in `axion-common.toml`: see
[CONFIGURATION.md](CONFIGURATION.md), sections `[sim]`, `[physics]`, `[world]` and `[budgets]`.

## The model

- **Engine**: [`rapier3d`](https://rapier.rs) (ADR-002), in the `ax-physics` crate. Its types do
  not leave the crate (R-1753). The crate's rustdoc gives a map of its modules.
- **Server authority.** The simulation runs on the server; the client receives the states and
  interpolates them, without ever integrating itself (INV-02).
- **One or more clusters per dimension** (R-610, ADR-207): each cluster is a physics world that
  gathers what can interact, created when first needed, destroyed when it has neither assembly nor
  player left. World positions are in double precision; each cluster simulates in single precision
  around its own floating origin (R-462), see "Far from the origin".
- **Fixed step** `sim.fixed_dt` (1/60 s by default), at most `sim.max_substeps` substeps per tick.
  Any lag beyond that is dropped, never caught up: no spiral (R-990).
- **Reproducible** on the same machine and the same binary (R-1020), not from one machine to
  another (ADR-005). The bit-exact damage chain is a separate topic (C-16, M6).

## The Minecraft world

The blocks around each assembly become **collision tiles**, one per 16³ section (C-38): merged
boxes, or a heightfield for regular terrain, with at most `world.tiles_per_tick` tiles extracted per
tick within a radius of `world.tile_radius` tiles. That budget only rations the distant
neighbourhood, invalidations and bodies still waiting for their ground: what a body **in motion**
occupies (its own section and those its footprint will touch within two ticks) is built on the tick
it is needed, or ten aircraft side by side rolled over ground that was not there. The cost therefore
grows with the number of fast bodies, like their physics step (ADR-197, clarification of 2026-12-30).
Friction and bounce come from each block's
physical material (ADR-180), resolved by the mods' `axion/block_materials/` mappings — by block, then
by tag, then the default (§11.4, ADR-145); materials and their format are described in
[MATERIALS.md](MATERIALS.md). Fluid blocks become fluid volumes, each at the density of its fluid: a body that
enters one floats, is slowed and damped (see "Water" below).

A tile **never** loads a chunk: a section whose chunk is not there — not loaded, or requested but not generated yet —
is **full and solid** (R-640), and rebuilt as soon as the chunk arrives. A vehicle driven by a player has the chunks of
its course loaded ahead (R-646, ADR-212): the server extends its trajectory — turns included — over
`world.trajectory.horizon_s` seconds — along its track, if it runs on Minecraft or mod rails (ADR-218) — and requests the corridor of its attached ensemble, nearest first, without those
chunks ticking their entities or blocks. The `world.trajectory.chunks_per_vehicle`, `chunks_per_dimension`,
`requests_per_tick` and `pending_per_dimension` limits (`axion-server.toml`) always drop the farthest ones — the last
one bounds the requested chunks not yet there, since Minecraft generates everything requested at the same rank and a
long queue delays the nearest; `0` in any of them turns loading off, and a degraded simulation reduces it without turning it off. Once the seat is left nothing more is requested, and the
requests expire on their own within two seconds. The `axion.world.trajectory.*` metrics report what is held, arrived,
left empty and late; `/axion info <assembly>` reports the horizon, the level and the columns of the assembly, and the
`trajectory` overlay (`/axion debug trajectory on`, in single player) draws the corridor: green ready, orange
requested, blue left empty.

**A vehicle that outruns the terrain** (R-648) does not hit the solid section: when its bounds would reach it within two
ticks, its velocities are set to zero, its ensemble with it, with no impact and no damage; its driver reads "The terrain
ahead is not loaded yet", and the `axion.world.trajectory.unready_stops` metric counts it. The client predicting the
vehicle does not know what the server has ready: the stop reaches it as a correction.

**A vehicle Minecraft does not track** (R-649). A full chunk whose neighbours are not full does not tick its entities: the
vehicle moves through it, and AXION places its passengers itself. A chunk that is not full, or whose entities are not loaded,
tracks no entity at all: a driven vehicle is held just before it, then gets its velocities back when the chunk is ready, or
moves off on the pedal if R-648 was stopping it. See [FLIGHT.en.md](FLIGHT.en.md).

**A pilotless craft** — autonomous vehicle, missile — has its trajectory loaded if its mod asks for it
(`Assembly.requestTrajectoryLoading(ticks)`, see [API.en.md](API.en.md)), under the same limits, and stays simulated far
from any player while the request runs; the administrator
refuses it to mods with `world.trajectory.allow_api = false`. Chunk generation is shared by the whole dimension: the craft
waits (R-649) when generation falls behind. A craft driven at 100 m/s or less only takes the chunks of its corridor from it, not
their neighbours; several craft driven faster over terrain never generated before can still delay it.

**Flying without terrain** (R-647, ADR-212 D6). An unloaded section is **empty**, not full, in three cases:

1. outside the build height of the dimension (above 319 or below -64 in the Overworld);
2. in a dimension **declared without terrain** — a void dimension, a space dimension —, by `terrain = "none"` in
   `[dimensions."<ns>:<path>"]` of `axion-server-overrides.toml`, by `PhysicsService.setDimensionTerrain`, or by
   `"terrain": "none"` in `axion/dimensions/<path>.json` at schema 3 (`{"schema": 3, "terrain": "none"}`), in that order
   of priority; `/axion dimension` reports the terrain and its source;
3. on the server, **above the estimated ground** of its column plus `world.terrain.ground_margin` blocks (96 by
   default): the dimension's generator estimates the ground height without generating anything
   (`world.terrain.ground_estimate`, true by default). A mod generator that cannot estimate it loses this case for its
   dimension, as the log says.

A craft flying high enough therefore hits nothing. With no player on board, it has AXION load or generate nothing, and
on the way down, as soon as its corridor goes below the margin, the arrival chunks are requested, nearest first. With a
player on board, Minecraft loads and generates their view distance at any altitude anyway, which AXION does not hold
back: the corridor is then requested all the same, so that those chunks are ready when it arrives — without it, the
measurement showed the vehicle slowed by Minecraft's generation (see [FLIGHT.en.md](FLIGHT.en.md)). Another limit: a
building taller than the estimated ground plus the margin, in a chunk nothing has loaded, is not seen — raise the
margin on a server with tall towers. The client applies the same cases to its prediction; it does not have the generator, and
estimates the ground of a missing chunk from the neighbours it already received, with the
default values of these two settings (96 blocks): the server's are not sent to it. A
fast plane therefore does not hit a late chunk; near the ground, prediction is cut until the chunk arrives.

A body is only created on **built, up-to-date** ground (R-644, ADR-197): while the tile of its section, or of a
section it occupies, waits in the queue — a hundred assemblies placed at once, ground that has just changed — its
creation waits its turn. The `axion.world.tiles_pending` gauge reports the length of that queue. A vehicle parked across
two chunks likewise waits for the second one: it is never created inside the wall that stands in for a missing chunk.

Two neighbouring tiles, or two colliders of the same tile (two materials side by side), touch through a face that the
ground hides. It is not a surface: a body resting, rolling or sliding over the seam only gets the contact from the top,
never a side contact on the hidden face, whatever order the tiles arrived in (R-645, ADR-202). Continuous
detection follows the same rule: at high speed, a body resting on the ground loses no part of a step when it moves from one
tile to the next; a real wall flush with a section still stops it. The colliders of a single body follow this rule too:
placed end to end, or less than six centimetres apart, they are slid along as one, and a guard rail made of segments does not
catch. A wider gap, a step, or a thin collider in front of another still stops things. A body straddling two
tiles touches both, and the solver resolves those two contacts in the order of their pairs: from one placement order to
another, its final pose may differ by less than a millimetre.

An assembly whose chunk stops being tracked without being unloaded — hidden then restored by Minecraft — loses its
native body, but not its state: the next body resumes from its poses, velocities and joints, asleep as after a load
(ADR-153, clarification of 2026-12-08).

**Vanilla entities** near an assembly — those Minecraft considers solid or pushable, alive and not
spectators, players included — are represented by proxies (a capsule for a living creature, a box
otherwise), recomputed every tick (R-614, ADR-123). An impact against an assembly pushes the entity,
except players (`physics.entity_push`), and hurts a living entity like a fall at the same speed
(`physics.entity_damage`). An entity the vehicle carries along — a player standing on the roof — is not an
obstacle: even at high speed it costs the vehicle no part of a step (ADR-202 D5).

**What an entity weighs** (ADR-210): an assembly is only deflected in proportion to the masses.

| Entity | Mass for the physics |
|---|---|
| player | `physics.player_proxy_mass` (80 kg) |
| pushable living creature | box volume × `physics.entity_density` (125 kg/m³): a pig 91 kg, a cow 142, a horse 390, an iron golem 661; 1 to 6000 kg |
| boat, minecart, entity the game treats as solid (shulker) | a wall |
| boss, and any type in the `axion:immovable` tag | a wall |
| mob with both no AI and no gravity (`{NoAI:1b,NoGravity:1b}`) | a wall: a map maker's statue |

Once pushed, a living creature keeps its momentum until ground friction stops it (it slides far on ice); a mob with no
AI is moved by the engine itself, then stays still. That friction also holds at rest: a vehicle with little traction
knocks a horse away when it hits it, but does not shift it by pushing from a standstill. A pack adds types that remain walls through `data/axion/tags/entity_types/immovable.json`
(`"replace": false`). `physics.entity_density = 0`, or `physics.entity_push = false`, turn every living creature back
into a wall. An animal pinned against a block does not stop a heavy vehicle: the vehicle goes through it, hurting it.

## The `physics` block of a definition

```json
"physics": {
  "mass": 1650.0,
  "center_of_mass": [0, 0.45, -0.1],
  "linear_damping": 0.05,
  "angular_damping": 0.3,
  "ccd": true,
  "collision_group": "assembly",
  "collides_with": ["world", "assembly", "entity_proxy", "debris"]
}
```

| Field | If not declared | Effect |
|---|---|---|
| `mass` | computed: density × volume of each collider | the body's mass, in kg (0.001 to 10⁶); the inertia follows, with the same distribution |
| `center_of_mass` | computed from the colliders | centre of mass in the model's frame; the inertia is moved to it. It does not change the mass: `mass` applies with it, shared between the assembly's bodies |
| `linear_damping`, `angular_damping` | `rapier`'s | damping, positive or zero |
| `gravity_scale` | 1 | scale of the weight, from −10 to 10 (schema 18); `bodies[].gravity_scale` sets it for one body. A fluid's buoyancy does not depend on it: a body at 0 still floats, and no longer sinks |
| `ccd` | automatic (see below) | continuous detection always on |
| `collision_group` | `assembly` | group the body is a member of |
| `collides_with` | the group's default mask, otherwise all | groups the body collides with; `[]` collides with none |

The body description crosses the boundary along with its creation (DM-08, ADR-130). Two bodies
interact only if each one is a member of a group the other collides with. The eight reserved groups
— `world`, `assembly`, `part`, `debris`, `entity_proxy`, `sensor`, `particle`, `debug`
— have bits 0 to 7; world tiles are members of `world` and filter nothing, entity proxies are
members of `entity_proxy` and only collide with `assembly`.

A pack declares its own groups, one per file (registry `axion:collision_group`, ADR-132
A1): `axion/collision_groups/<path>.json`, in the folder a mod registers, declares `<modId>:<path>`, and its only
field, `collides_with`, optional, is the group's default mask — the one a definition gets when it
names the group without `collides_with`. Third-party groups, sorted by identifier, have
bits 8 to 31, 24 at most; beyond that, or if it names an unknown group, a group is refused and
named in the log. Groups load before definitions: a definition that names an unknown group is
refused, with its path. A body keeps the filter set at its creation; a reload that changes the
registry says so in the log.

The collider shapes of a dynamic body are primitives, convex hulls of 4 to 256 points or compounds
of at most 64 shapes; never a concave mesh (INV-13).

## Bodies and joints

With schema 2 (`"schema": 2`, full format in
[`docs/schema/definition-2.json`](../schema/definition-2.json)), a definition can split its
assembly into several bodies linked by joints (C-34, [ADR-151](../decisions/ADR-151.md)). The
test door, which [`tools/assets/joints_essai.py`](../../tools/assets/joints_essai.py) generates along
with a pendulum, a chain and a grid, gives an example:

```json
"kind": "static",
"bodies": [{ "name": "montant", "root_node": "montant" }],
"joints": [{
  "name": "gond", "type": "revolute", "a": "montant", "b_node": "battant",
  "anchor": [-0.5, 0.0, 0.0], "axis": [0, 1, 0], "limits": [0.0, 1.6],
  "motor": { "target": 1.2, "stiffness": 4000, "damping": 400, "max_force": 5000 },
  "jam": { "curve": [[0.5, 0.0]], "friction": 50 }
}]
```

### Bodies

Each entry of `bodies[]` creates a body at the asset's `root_node` node; a joint's `b_node` creates
one at that node if it is not already the root of a body. An assembly has at most 64 bodies;
without `bodies` or `joints`, it stays a single body.

- The first declared body is the **root body**: its pose is the entity's, and it takes the
  definition's `kind` — the door's post is fixed. The other bodies are dynamic.
- A node belongs to the body it is the root of, otherwise to that of its closest ancestor that is
  one, and failing that to the root body. Its colliders and meshes follow that body. Each body
  carries at least one collider.
- `physics.mass` is still the assembly's mass, split among the bodies according to the mass their
  densities give them. `bodies[].mass` sets one body's mass, the others sharing the rest; declared
  masses that reach the assembly's mass get the definition refused.
- The bodies of an assembly do not touch each other, unless `physics.self_collision: true`; even
  then, two bodies linked by a joint only touch if that joint declares `collide: true`.
- The assembly is still the unit of activity: the simulation radius, the active body cap — which
  counts each of its bodies — and the safeguards act on all its bodies at once.

### Joints

`a` names a declared body, `b_node` the root node of the other. `anchor` is the joint's point in the
frame of `b_node`, its origin by default; `axis` is its axis in that same frame. Both frames are
taken at the asset's rest pose: the joint moves nothing at spawn. Units: blocks (metres), radians,
newtons, newton-metres, joules.

| `type` | What it leaves free | Its settings |
|---|---|---|
| `fixed` | nothing: it welds | — |
| `revolute` | rotation around `axis` | `axis` (required), `limits` in radians, `motor`, `friction`, `jam` |
| `prismatic` | translation along `axis` | `axis` (required), `limits` in blocks, `motor`, `friction`, `jam` |
| `spherical` | the three rotations around the anchor | `friction` |
| `generic` | what its `axes` say | `axes` (required), `friction` |
| `rope` | everything, its two anchors at most `max_length` from each other | `max_length` (required) |
| `spring` | everything, its two anchors pulled back to `rest_length` from each other | `rest_length` and `stiffness` (required), `damping` |

All types accept `break` and `collide`.

- **`axes`** (`generic`): six entries in the frame of `b_node` — linear x, y, z, then angular x, y,
  z — each `locked`, `free` or `limited` with its `limits`.
- **`motor`**: `speed` alone makes a velocity motor; `target` with `stiffness`, and `damping`, a
  position servo; both together are refused. `max_force` caps its effort. With `max_speed`, it can be
  commanded: see [Commanded motors](#commanded-motors).
- **`friction`**: internal friction, which slows the free axis without locking it or hindering the
  motor.
- **`break`**: breaking thresholds in `force`, `torque` and `energy`; the first one crossed breaks
  the joint, which emits `JOINT_BROKEN`.
- **`jam`**, jamming, on a joint that declares `limits`: `curve` gives, as a function of the
  anchor's misalignment in blocks (positive, strictly increasing abscissas), the fraction of the
  range that remains, from 1 to 0. The range narrows around the current position, and the friction
  rises towards `jam.friction`. A misalignment set back to 0 restores the original settings. The misalignment
  comes from the `jam_joint` stage action of a damaged part (0.05 block, a design value, not measured; see [Impacts
  and damage](DAMAGE.en.md)).
- A missing setting does nothing: no limit, no motor, no friction, no threshold, no jamming.

### Commanded motors

At `schema: 15` ([`docs/schema/definition-15.json`](../schema/definition-15.json),
[ADR-216](../decisions/ADR-216.md)), a motor that declares both `max_force` **and** `max_speed` can be commanded in game:
a crane arm, a bucket, a fairground wheel.

```json
{ "name": "arm", "type": "revolute", "a": "turret", "b_node": "arm", "axis": [1, 0, 0],
  "limits": [-0.5, 1.2],
  "motor": { "target": 0.0, "stiffness": 4000, "damping": 400, "max_force": 6000, "max_speed": 0.8,
             "command": { "target": { "source": "input.lift_arm", "scale": 0.85, "offset": 0.35 } } } }
```

- The mode stays the declared one: `speed` commands a velocity, `target` a position. The declared value is the starting
  command, `0` allowed. `|speed|` does not exceed `max_speed`.
- `command` ties `target` (servo only), `speed` or `max_force` to a **source**: a variable (`var.<name>`), an axis input
  `input.<name>`, an engine or addon source. The quantity is `source × scale + offset`, clamped to what the definition
  declares: the target to `limits` (without them, ]−π, π] for a rotation), the speed to ±`max_speed` (0 to `max_speed`
  for a servo), the force to 0 to `max_force`. A quantity without a source keeps its value. An unreadable value is
  ignored, logged once, and the previous command holds.
- A **servo** target moves at the commanded speed (`max_speed` when nothing commands it): a jump of the command does not
  kick. A held-back servo stays on the right side; a rotation without limits takes the shortest way.
- A **velocity** motor at `0` holds the position it reached, under its maximum force: a loaded arm does not creep.
- A changing command wakes the assembly; a non-zero speed or a running ramp keeps it awake, except where activity put it
  to sleep. A broken joint can no longer be commanded; when jammed, the jamming wins.
- In a coupling, command the driving joint. A variable read as a command must be replicated.
- The ramp or held position is saved with the assembly, by joint name.
- The bodies of a **motor chain** (any joint that declares a motor, and whatever a coupling ties to it) run at least eight solver iterations, even if
  `physics.velocity_iterations` asks for fewer: a heavy wheel loaded with hanging gondolas comes to rest and falls asleep, instead of trembling by a few thousandths of a
  radian per second at four iterations. The extra cost falls on those bodies only; degradation tier 1 removes it.

**Through the API.** On the server, `assembly.joints()` commands the same motor, with nothing more in the definition:

```java
Joints joints = assembly.joints();
JointResult result = joints.drive("arm", JointCommand.target(0.6));    // APPLIED, or the named refusal
JointView arm = joints.view("arm").orElseThrow();                      // position, force, broken, command
joints.release("arm");                                                  // hands the arm back to its source
```

A command carries a target, a speed, a maximum force — at least one — and replaces the previous one; it holds until
`release`, and is saved with the assembly, by joint name. Out of bounds it is **refused**, never truncated. The result
says why: unknown joint, motor without `max_force` and `max_speed`, joint driven by a coupling, broken joint, target on
a velocity motor, non-finite value, out of bounds.

**Through a vehicle controller**, for the tick: `out.joint("arm", JointCommand.speed(0.5))`, and `view.joint("arm")` to
read it ([controllers](addons/regler.en.md#6-a-vehicle-controller)). An out-of-bounds value is clamped; a joint or a
quantity the definition does not allow throws.

**Who wins**, quantity by quantity: the controller, then the API, then the definition's source, then the declared value.

**Per-instance tuning.** `joint.<name>.max_force` (N·m, or N for a slider) and `joint.<name>.max_speed` (rad/s or m/s)
are [parameters](addons/regler.en.md): an upgraded ram is a modifier. The command is clamped to them; a servo's ramp,
and the speed of a motor declared without `speed`, follow them.

**Reading the command.** The source `joint.<name>.command` gives a servo's target or a velocity motor's speed to the
API, controllers and addon sources, and a definition names it at `schema: 18` (a track, a dial, a thruster). It is
computed on the server and on the client that predicts the assembly: any other client has none, and the value is
unknown there. With no commanded motor, or a broken joint, it has no state.

**The driver predicts it.** The driving client computes the same command as the server. Trailers' controllers are not
predicted. Only a vehicle is predicted, and no vehicle has a fixed root yet: a machine's arm reacts on its chassis.

### Gears and racks

A **coupling** ties two already-declared joints together and imposes a speed ratio on them
([ADR-188](../decisions/ADR-188.md), schema 9):

```json
"couplings": [
  { "name": "reducer", "type": "gear", "joints": ["input_shaft", "output_shaft"], "ratio": 2.0 },
  { "name": "rack_door", "type": "rack", "joints": ["pinion", "slide"], "ratio": 0.15 }
]
```

- `gear` ties two `revolute` joints: `ω_output = −ratio × ω_input` — the sign of `ratio` sets the direction, an external
  gear reverses. `rack` ties a `revolute` then a `prismatic`: `v_slide = ratio × ω_pinion`, the `ratio` being the pinion
  radius, in blocks.
- The coupling has no range, motor or friction of its own: those of the two joints apply. A load on one is passed to the
  other, multiplied or divided by the ratio; a joint that breaks breaks the coupling.
- A load on the **driven** part — a brake or a spring (its joint motor), an off-centre weight — reaches the driving
  part whatever the driven part's mass ([ADR-203](../decisions/ADR-203.md)): a 4 kg wheel braked at 50 N·m keeps its
  ratio, and a motor too weak for the load sent back stalls with it rather than leaving it behind. Coupled parts fall
  asleep and wake up together: a still wheel does not hold the other back.
- The `ratio` runs from 0.001 to 1000 in absolute value; at most sixteen couplings per assembly; the two joints are
  distinct.
- The ratio is tuned **per instance**, like the other [parameters](addons/regler.en.md): `coupling.<name>.ratio`, its
  absolute value, 0.001 to 1000 (and within the definition's `tuning.ranges`, if it gives one). The direction stays the
  sheet's: a gear does not reverse on the way. A changed ratio takes effect at the next substep, without catching up the
  position the old one would have left.
- The native side imposes it inside the solver, together with the two joints, at every pass of every substep
  ([ADR-203](../decisions/ADR-203.md)): the position keeps an error the trial measured, at most **2·10⁻⁵ rad** for a
  driving part on its motor, loaded or not, and **0.014 rad** for a 2:1 gear driven by a constant torque until its
  output caps at 47 rad/s — the highest rotation speed a body takes on the native side (π/4 per 1/60 s substep); the
  ratio holds there, the driving part caps with it. Two couplings sharing a joint — a two-stage reducer — are solved one after the other:
  the second keeps a steady error, **1.2·10⁻³ rad** on the bench (stages of 2 and 3, driving part at 3 rad/s). Two couplings that contradict each other — a gear loop that cannot turn — are not judged: the solver holds them
  as best it can.
- The types are `gear` and `rack`, and the list is closed ([ADR-201](../decisions/ADR-201.md) D4): any constant-ratio
  transmission between a rotation and a rotation (gear, belt, chain: the sign of `ratio` gives the direction) or a
  translation is written with them; there is no coupling between two translations.
- A complete example: `axion:example/gearbox` (`content/examples/`, loaded with `content.examples`), a two-stage reducer
  of ratio 1/3, the motor on the small pinion; its model is written by `tools/assets/exemple_reducteur.py`.
- **In game**, `/axion couplings <target>` tells, for each coupling, the ratio the native side holds and its speed and
  position errors at the last tick the assembly was awake ([ADR-201](../decisions/ADR-201.md) D2).
- The tuned ratio is saved with the assembly; the position error is not: reloaded, it holds the position it finds. A
  predicting client receives the error of each coupling in the server's state, and replays as the server does (D1).
- A revision of the definition may reorder or rename (through a migration) the joints: the coupling finds them by name,
  and the ratio an instance tuned stays.

### Carried loads

What the game represents other than as a body — the earth in a bucket, the contents of a dump body, an inventory —
weighs nothing until it is declared ([ADR-217](../decisions/ADR-217.md), `schema: 17`). An assembly lying in a dump body
already weighs through its contacts, and a carried player through its player mass; an item has no body and weighs
nothing. A **carried load** is declared on a node, for any definition, vehicle or not:

```json
"loads": [
  { "name": "godet", "node": "godet", "max_mass": 800, "size": [0.8, 0.5, 0.6],
    "shift": [0, 0.25, 0], "command": { "source": "var.remplissage" } },
  { "name": "caisse", "node": "caisse", "max_mass": 2000, "size": [2, 1, 3] }
]
```

- It is a solid box of sides `size` (in the node's frame), centred on the node then moved by `level × shift`: a bucket
  that fills raises its centre of mass. Its mass is `level × max_mass` (up to 10⁶ kg) and is added to the mass, centre of
  mass and inertia of the **body that carries the node**. Sixteen loads at most, unique names.
- The **level**, from 0 to 1, comes from `command` — an ANNEX A.4 source read on the server, `source × scale + offset`
  clamped to [0; 1]; an unreadable reading keeps the previous level and is logged once — or from the API, which wins:
  `assembly.loads().set("caisse", 1200.0)` in kg, refused outside [0; `max_mass`], until `release("caisse")`. With
  neither, the load weighs nothing. A variable read as a level must be replicated.
- **A load compresses the suspension**: the springs keep the stiffness of the empty vehicle. 600 kg at the back of a
  1,200 kg chassis multiply the mean compression by 1.5 (measured), the rear more than the front; overloaded, it bottoms
  out. The `mass` parameter keeps its meaning: a vehicle tuned heavier keeps its ride height.
- Every change wakes the assembly; back at zero, the mass is the one from before, bit for bit.
- The mass the API holds is saved with the assembly, by load name (`axion:loads`); `migrations[].rename.loads` follows
  it, and the load's setting with it.
- The full mass is **tuned per instance**, like the other [parameters](addons/regler.en.md): `load.<name>.max_mass`, in
  kg. The level is then the mass over that tuned full mass.
- The `load.<name>.mass` (kg) and `load.<name>.level` (0 to 1) **sources** can be read wherever a source is named —
  tracks, gauges, controllers —, on the server and on every player: the server announces each load's mass.
- The driver of a loaded vehicle predicts it loaded: their predicted world carries the same loads as the server.

### Moving surfaces

A treadmill, a conveyor or an escalator **drives** what touches it without moving itself
([ADR-216](../decisions/ADR-216.md) D5, D6, `schema: 18`). A surface is declared on a node, for any definition:

```json
"moving_surfaces": [ { "name": "belt", "node": "belt", "velocity": [0, 0, -2], "max_angle": 0.79,
                       "command": { "source": "var.running" } } ]
```

- It applies to the colliders `node` carries (itself or a descendant on the same body; a node without a collider is
  refused at compilation), and only on faces whose normal is within `max_angle` (radians, in ]0, π/2]) of the node's +Y:
  the underside and the flanks of a belt drive nothing. An escalator is a tilted surface.
- `velocity` is the surface speed, in blocks per second, **in the node's frame**, for a command of 1; 40 blocks/s at
  most. Sixteen surfaces at most per definition, unique names; every deviation is refused with its path.
- The **command**, in [−1, 1], scales the speed: `command` is an ANNEX A.4 source read at the start of the tick,
  `source × scale + offset`, clamped; an unreadable value keeps the previous command and is logged once. Without
  `command`, the surface always runs (command 1). A variable read as a command must be replicated.
- The body that carries the surface does not move: the **contact** slides. A crate on a fixed belt leaves in the
  direction of `velocity` and holds its speed; on a free, light conveyor it moves forward and the conveyor **recoils**
  under it, momentum kept. A wheeled vehicle is driven: its tyres read the surface speed under each wheel.
- A command that changes **wakes** what touches the surface: a crate asleep on a stopped belt starts again when the belt
  is switched on. At command 0 nothing is driven, and friction stops what was rolling.
- **`"ground_contact": false`** (boolean, true by default; `vehicle.tracks` required): the surface's colliders **do not
  touch the ground**. The contact hook removes, from a pair whose other collider is the world's, the points whose outward
  normal is within 60° of the body's down: the collider's underside goes through the ground; its top, its flanks and what
  rests on it stay solid. That is a track's band: the ground holds it by the road wheels' rays, not by its collider (see
  "A track band that carries").
- The `surface.<name>.speed` (blocks/s, signed by the command) and `surface.<name>.travel` (blocks travelled, counted
  every tick on the command) **sources** scroll a band or steps. The server announces the command to players; the driver
  applies the same one in their predicted world, on their vehicle, its ensemble and the belts they see as proxies.
- **Measured cost**: fifty crates riding a belt cost 21 to 25 % more than the same crates sliding at the same speed
  without a surface (two runs, loaded machine; details in ADR-216, slice 3 clarifications).
- **Players, mobs and items** standing on a driving face move with the belt (ADR-216 D7): on top of what the body moves
  them, `velocity × 1/20 s` every tick, stopped by blocks and assemblies — a belt does not push anyone into a wall, it
  holds them against it. A player walks against the belt and, when jumping, keeps the belt's horizontal momentum.
  Sneaking, vanilla's edge back-off only sees blocks: on a belt laid on the ground nothing holds them at its end; above
  the void they do not move at all, neither walking nor by the belt (as on any assembly, read from vanilla's code).
  `"carry": false` stops without driving anything; beyond `physics.carry_max_entities`, and
  under the governor level that cuts the transport of non-player entities, they stop (the log says so). `/axion carry`
  tells, for each entity carried above a surface, what it travelled or why it is not driven.
- An entity's physics proxy is never driven by the belt in the solver: it only follows the point it stands on. A mob
  that the belt does not drive (`"carry": false`, cap, governor level) therefore neither slides on it nor gets hurt or
  pushed by it, and a carried entity neither drags nor holds back a free conveyor.
- Stuck arrows and projectiles are not carried: they do not go through entity collision.
- A `static` belt carries along its whole length, like a `rigid_object`: the native side reports the extent of a lone
  static body (R-702, amendment A260).

### A track band that carries

A track draws its band (`vehicle.tracks[].band`, [Vehicle](addons/vehicule.en.md#tracks)); for what **rests** on it — an
item, a mob, a player on the track of a moving machine — to move with it, also declare the band as a moving surface driven
by its track's speed:

```json
"moving_surfaces": [ { "name": "band_l", "node": "band_l_collider", "velocity": [0, 0, -40], "max_angle": 0.6,
                       "ground_contact": false, "command": { "source": "track.left.speed", "scale": 0.025 } } ]
```

- `velocity` is 40 blocks/s, the maximum, and the command is the band's speed divided by 40 (`scale` 0.025): the surface
  goes as fast as the band, up to 40 blocks/s (the command is clamped to [−1; 1]). The top of a track moves in the
  direction of travel: `[0, 0, −40]` for a machine whose front is −Z.
- `node` carries a collider that covers the length of the band's top (a box). `ground_contact: false`: that collider
  does not hold the machine on the ground, the road wheels' rays do; without it, the machine would rest on its box.
- `max_angle`: only faces close to horizontal carry; 0.6 rad (34°) keeps the band's top.
- Not done: the lower strand and the band's contact with the ground (the ground is held by the rays) are not moving
  surfaces; a track with no band collider carries nothing, the rest unchanged.

### Three shipped examples: excavator, Ferris wheel, conveyor

Commanded joints and the moving surface each have a working example shipped with the engine
(`content/examples/axion/`, enabled by `examples = true` in `[content]` of `axion-common.toml`, then
`/axion spawn <id> ^ ^ ^6`). Their models are written by `tools/assets/exemples_commandes.py`: one root node per body, a
joint's pivot at its node's origin, `anchor` at `[0, 0, 0]`.

| Example | What it shows | How to drive it |
|---|---|---|
| `axion:example/excavator` | **A bucket arm commanded by its driver** (a wheelless vehicle, four bodies, three servo `revolute` joints: boom, stick, bucket). Each seat axis drives a variable (`fleche`, `balancier`, `godet`), bounded like its joint, and that variable is the servo's target: `motor.command.target.source = "var.fleche"`. A vehicle's driver is predicted: the arm moves without waiting for the server. The machine does not drive (its tracks are only volumes) and does not dig: the world is not modified. | right-click the machine; `G` / `H`: boom, `J` / `K`: stick, `Y` / `U`: bucket |
| `axion:example/ferris_wheel` | **A velocity motor you start and stop**: a wheel of 3.2 blocks radius, four gondolas hanging from its rim on free joints (dry friction damps them), an operator seat beside it, four passenger seats. The operator's lever is a three-notch `progressive` axis (0, ½, 1) on the variable `marche`; `motor.command.speed` scales it (`scale: 0.5`, i.e. 0.5 rad/s at full). Brought back to 0, the wheel **holds its position** (Q1) instead of drifting. | right-click the base (operator) or a gondola (passenger); `G` raises the lever one notch (release, then press again), `H` lowers it |
| `axion:example/conveyor` | **A moving surface commanded by a variable**: eight blocks of belt, `moving_surfaces[bande]` at `[0, 0, -2]`, `command` on `var.marche` (−1 to 1, 1 at start). Three buttons on the desk set the variable (`set_variable`: green forward, red stop, blue reverse); the two drums turn with `surface.bande.travel`. An item, a mob or a player standing on it follows the belt (D7), stopped by blocks and assemblies. The rails and the desk are colliders outside the belt's node: they drive nothing. | right-click a button |

What to take from them:

- **A commandable motor declares `max_force` and `max_speed`**, and its `command` reads a source: a variable, which a seat
  axis drives, or a controller, or the API (`assembly.joints().drive("fleche", JointCommand.target(0.4))`), which wins.
- **A variable that drives a joint has its bounds**: the excavator gives `fleche` the joint's `limits`, so the lever
  goes no further than the arm.
- **`static` or `rigid_object`**: a `static` conveyor never moves; a `rigid_object` can be pushed and recoils under what
  it drives. The example is a `rigid_object`.
- A belt texture scrolls through the `texture_u` and `texture_v` channels of a track (RENDERING); the example conveyor turns its drums.
- A loading dock and two tracked machines complete these examples (next sections).
- The three examples are checked by T-975: the declarations (JUnit, `ExampleDefinitionsTest`) and, in game, the driver
  who leads the arm, the operator who starts and stops the wheel with a passenger, the item that follows the belt and
  stops at the button (`ExemplesCommandesGameTests`).

### Two tracked examples: a turret excavator and a dumper

[ADR-217](../decisions/ADR-217.md), T-1016 to T-1018. Written by `tools/assets/exemple_chenilles.py` (a standard-library
GLB writer, no Blender: a hand-drawn 16 × 64 pixel band texture, a band mesh unfolded over whole turns, return rollers),
under `content/examples/axion/`.

| Example | What it shows | How to drive it |
|---|---|---|
| `axion:example/crawler_excavator` | **A tracked machine with a turret, arm and bucket**: two tracks (scrolling band, four road wheels, return rollers) driven by the engine, a turret that turns (`azimut`), boom, stick and bucket driven by `progressive` seat axes, and a bucket that fills (`loads[godet]`, 1,200 kg, driven by `var.remplissage`): loaded, it presses the suspension down and shifts the attitude. Each band is a moving surface with no ground contact, driven by `track.<name>.speed`. | the driver's throttle, brake and steering; `G` / `H`: turret, `J` / `K`: boom, `Y` / `U`: stick, `B` / `N`: bucket; the fill is on commands 9 and 10 (page up, page down) |
| `axion:example/crawler_dumper` | **A tracked dumper**: a bed that tips (`bascule`) and loads (`loads[benne]`, 3,000 kg, `chargement`), two tracks of the same make. | throttle, brake and steering; `G` / `H`: tipping, `J` / `K`: loading |

- The seat axes are `progressive`: one key raises the variable, another lowers it, and it stays where you leave it.
- A load sits on a node (`loads`, [ADR-217](../decisions/ADR-217.md) D7): its mass is added to the body that carries it and
  moves its centre of mass; `load.<name>.mass` reports it.
- The band texture's scrolling comes from `band.repeat`; the band length between two identical patterns is measured on
  the model. Up close, each band is drawn as individual **links** (`band.link`, `pitch`, [the vehicle
  guide](addons/vehicule.en.md#tracks)) that follow each road wheel's compression; further out, the scrolling texture,
  and further still, the still band.
- The dumper carries a **hitch** at the back (`sockets`): a tracked machine tows what you attach there, rope or hitch,
  like a wheeled vehicle (T-1061).
- `/axion tracks <target>` reports, per track, the band speed, its path, the ground load, the slips and each road
  wheel's compression; the `raycasts`, `wheels` and `suspension` overlays (`/axion debug …`) draw its samples — a ray
  per sample, a circle per bearing wheel, a spring per ground sample — like those of a wheeled vehicle.
- **A ballast or a load presses the track down** (ADR-213 D6, ADR-217 D8): the springs' reference mass is that of the
  empty vehicle, a ballast's water weighs through the loads' path; the ballasted machine sinks by what the load adds
  and comes back up emptied (native test `adr217_d8_un_ballast_enfonce_la_chenille…`).
- Checked by T-1018 (JUnit: the definitions declare themselves, each track names its band, its return rollers and its
  surface) and, in game, by T-1016 (the excavator drives, its loaded bucket presses it down, an item resting on its track
  moves with the band) and T-1017 (the bed loads and tips), `ExemplesChenillesGameTests`.

### Scale of a definition

A root field `scale` (schema 9, 0.1 to 10, 1 by default) enlarges or shrinks the definition's **geometry**
([ADR-188](../decisions/ADR-188.md) D6):

```json
{ "schema": 9, "asset": "mymod:models/toy.glb", "kind": "vehicle", "scale": 0.5 }
```

- **What follows the scale**: the model (vertices, nodes, animation clips, bones) and so the colliders, which the asset
  compiler rebuilds at that scale; and whatever the definition writes in blocks — centre of mass, joint anchors, limits and
  targets of `prismatic` joints, spring and rope lengths, wheel radius, width and suspension, seat exits, views (`eye`,
  `distance`, `height`), sensors, attachments, particles, translation procedural tracks, the pinion radius of a rack (and
  the range `tuning.ranges` gives its ratio). Areas (`aero.frontal_area`, `surfaces[].area`) follow the square.
- **What does not move**: everything declared in physical or dimensionless units — mass, torque, stiffness, damping, break
  forces, gear ratios, angles, speeds, curves, durations. A **declared** mass stays what was written; a **computed** mass
  (density × collider volume) follows the cube of the scale: at 0.5, one eighth. The occupants' scale
  (`seats[].occupant.scale`) stays its own.
- An asset that already has its scale (`scale` in an `.axion.json`) keeps it: the two multiply. At 1 nothing changes, not
  one byte. The definition's hash and revision are those of what the author wrote.
- Two definitions of the same model at two scales compile the model twice, under two identifiers: each reads its own.
- This scale is the definition's; an instance's is set separately, below.

### An instance's scale

A placed assembly can change size without touching its definition ([ADR-189](../decisions/ADR-189.md)):

```java
assembly.setScale(0.5);   // on the server; assembly.scale() reads the factor back
```

- The **factor** runs from 0.1 to 10 (rounded to the thousandth) and **multiplies** the definition's scale; the product
  must also stay within 0.1 to 10 (a definition at 4 refuses 3). Out of bounds, or at the cap, `setScale` throws an
  `IllegalArgumentException` that says why.
- The engine compiles **one variant of the definition per scale** (`<id>#scale=<scale>`), on demand, shared by every
  instance at the same scale and removed with the last. A session holds at most `content.max_scale_variants` (64 by
  default); the variant over the cap is refused, naming that setting.
- Changing scale **rebinds the instance** to its variant, like a definition reload: its native body is recreated on the next
  tick. Its **occupants** keep their seat, its attachments are re-established, its velocities, angles and masses keep their
  value; the lengths in its state — secondary body poses, joint misalignment, attachment lengths — follow the ratio of the
  scales. The **root body stays put**, its origin in place: an assembly resting on the ground may be inside it or in the
  air for a moment, and physics settles it.
- The factor is **saved** (`axion:scale`, [persistence](../schema/persistence-10.md)) and read back: the instance is reborn
  at its size. Clients receive it, take the variant and keep the old one until it is ready: never half of one and half of
  the other.
- A scale that **animates** (growing before your eyes) is not provided: the change is instantaneous.
- **Who asked for it** is kept ([ADR-201](../decisions/ADR-201.md) D3): `assembly.setScale(0.5, "mymod:shrink")` names
  its cause (`namespace:path`, like freezing), `setScale(0.5)` counts as `axion:api`, the command as `axion:admin`.
  `assembly.scaleCause()` reads it back, `/axion scale <target>` tells it ("demandé par …"), and it is saved
  (`axion:scale_cause`).
- An assembly **carried** on another that changes scale stays on top: it rises or sinks with its carrier's top, at its own
  size (GameTest `adr189_uneAssemblyPorteeResteSurSonPorteurQuiChangeDEchelle`).

### Errors, network and debugging

- At load time, a setting that does not apply to its type, a missing required field, a zero axis,
  crossed limits, a malformed jam curve or an `a` that names no declared body get the definition
  refused, with the path of the faulty field (`$.joints[0].limits`). Nodes are resolved against the
  asset as soon as it is compiled (ADR-156): a `root_node` or a `b_node` that names none, a joint
  whose two ends fall on the same body, more than 64 bodies counting those the joints create, or a
  body root under an animated node, gets the definition refused, with the faulty path and name
  (`E-7001 … — $.joints[0].b_node « capot » : aucun node de ce nom dans l'asset`; AXION's logs are
  in French). An assembly that names it stays inert.
- `modules.joints = false` (see [CONFIGURATION.md](CONFIGURATION.md)) ignores joints, with a
  warning: the declared bodies stay separate.
- Breaking and jamming are decided on the server. Clients receive each body's pose relative to the
  root body and each joint's state, and draw each body at its pose. The save keeps each body's pose
  and velocities and each joint's state: a reloaded assembly starts again where it was, asleep
  (ADR-153).
- `/axion debug joints on` draws each joint from one anchor to the other, with its axis: green,
  amber if it is jammed, pink if it is broken. `/axion debug limits on` draws the allowed range of
  each limited axis — that of a `revolute` or a `prismatic`, the `limited` axes of a `generic` —
  and its position: an arc for a rotation, a segment for a translation, in blue as long as the joint
  is free. These overlays show nothing on a client connected to a remote server, which does not
  simulate.

## Activity, caps and CCD

- **Simulation radius.** A body outside `sim.simulation_radius` of every player falls asleep
  before the step, and wakes up when it comes back (R-612). Activity management puts bodies to
  sleep; it never deletes them.
- **Cap.** At most `budgets.max_active_bodies` active bodies on the server, across all
  dimensions: beyond that, the ones furthest from a player fall asleep, the oldest first at equal
  distance (R-613).
- **Attached ensemble.** Assemblies linked by attachments (a car and its trailer) form an
  ensemble, which activity handles as a whole: it stays awake while one of its members is within
  reach of a player, falls asleep and wakes up at once, and counts under the cap whole or not at
  all. An anchor to the world links nothing (ADR-171 D7).
- **Vehicle driven by a mod.** A vehicle that `drive` commands, that receives a per-wheel torque, or whose range
  extender is charging is woken at every substep, even outside the **nominal** radius or beyond the **nominal** cap:
  it is simulated far from any player (open question, ADR-192). The **degradation** keeps it asleep, though: outside
  the reduced radius of level 2 or beyond the reduced cap of level 3 it sleeps whatever its command (R-1894).
- **CCD.** When declared, it stays on. Otherwise, it turns itself on at the substep where the
  body travels more than half its smallest dimension (`|v|·dt > 0,5 × min_dim`, section
  5.23), and turns off below that. The smallest dimension is that of the body's thinnest part.
  Against fixed scenery alone, `rapier` sweeps a fast body anyway. A fast body stopped on a corner does not
  turn around that corner through the obstacle: the core of each convex part is swept too, and the velocity
  that would drive it in is taken away (ADR-202 D6). This holds for a box, a hull, a capsule, a cylinder, a
  cone and a compound, with nothing to declare.
- **Safeguards.** Velocities are clamped to 300 m/s and 100 rad/s by default; an overshoot is
  clamped, flagged (`CLAMPED`) and logged at most once per minute per body (R-180). A
  non-finite or out-of-world state brings the body back to its last valid state and puts it to
  sleep (R-181, `E-2030`).

## Forces and events

Dimension gravity ([a dimension's environment](#a-dimensions-environment)), per-body gravity scale, wind,
drag relative to the wind, lift from declared surfaces (R-1000) and buoyancy apply at every substep
(§10.6).

### Water

Buoyancy is **continuous** (ADR-213 D1, R-642): a body's volume is split into eight cells, the
octants of its bounds, and each counts the share of its height that the fluid covers. A crate
lying flat therefore sinks by its relative density: at 300 kg/m³ in water, by 30% of its height,
at 450, by 45%. Each cell's buoyancy applies at the middle of its submerged part; a wide, flat
crate that is tilted rights itself. An air pocket under a ceiling counts itself, and the part of a
cell caught in the rock of the bottom, under water, counts as submerged: a body resting on an
uneven bottom does not start to spin.
Buoyancy is judged at the pose the body occupies during the step, not at the start of it: a
floating crate comes to rest whatever `physics.velocity_iterations` is. A body so light and
thin that its draft stays below `g·dt²` (11 mm at a 1/30 s step, 3 mm at 1/60 s, 0.7 mm at
1/120 s) cannot hold that draft: the step is too long for the stiffness of its buoyancy. The
engine then holds the surface at the thickness the step resolves: the cell rides on a longer ramp,
anchored at its bottom, and the body settles at a draft that differs from the true one by at most
`g·dt²/2` (5.5 mm at 1/30 s, 1.4 mm at 1/60 s). A 3 × 0.1 × 3 m plate at 20 or 50 kg/m³ therefore
settles at 1/30 s instead of hopping. A body whose draft is resolved does not change by a single bit.

In the fluid, at each cell's point and according to its submerged share, the velocity **relative
to the water** slows the body: quadratic drag along its three axes, the faces of its bounds with a
coefficient of 1 (a beam slows more sideways than lengthwise), and a linear damping of 0.5 s⁻¹ so
that a body at rest stops and falls asleep. Roll, pitch and yaw are damped the same way. Wind no
longer pushes the submerged part, and a body's air drag only applies to its dry part. A body out
of the water keeps, to the bit, the motion it had before. Water that changes — placed, removed,
rising — wakes the sleeping bodies it touches.

**The hull is declared** (`water` block, schema 18, ADR-213 D2):

```json
"water": {
  "floats": [
    { "node": "flotteur_babord", "size": [0.6, 0.5, 2.4] },
    { "node": "flotteur_tribord", "size": [0.6, 0.5, 2.4], "volume": 0.7 }
  ],
  "drag": { "side": 3.0, "vertical": 4.0, "forward": 0.5 },
  "damping": 0.8
}
```

| Field | Undeclared | Effect |
|---|---|---|
| `floats` | the eight octants of the footprint | 64 at most. A box of sides `size` centred on the node, turned like it, that follows the node's body; its volume is its box's, or `volume` (m³). A body that has some loses its octants: only its floats carry it, its thin deck no longer counts |
| `drag` | the footprint's faces, `Cd` 1 | the `Cd·A` areas (m², 0 to 10,000) on the body's axes: `side` (x), `vertical` (y), `forward` (z, the front is `−Z`). A hull drifts little sideways and glides forward |
| `damping` | 0.5 s⁻¹ | the linear damping in water, 0 to 100 |

The place and size of the floats make the righting shape, with `physics.center_of_mass`: two
floats set wide apart bring a raft placed askew back level. Drag and damping apply at the point of
each float, according to its submerged part and its share of the volume: roll and yaw are damped
with no further setting. In an assembly of several bodies, `drag` is shared between the bodies by
the volume of their floats (or of their colliders, for a body without floats), and `damping`
applies to each. `water.drag.side`, `water.drag.vertical`, `water.drag.forward` and
`water.damping` are instance parameters (ADR-167) when the definition declares them. The example
`axion:example/raft` is one.

**Ballasts** (`water.ballasts`, schema 18, ADR-213 D6) make a body dive, surface and trim:

```json
"water": { "ballasts": [
  { "name": "avant", "node": "caisse_avant", "capacity": 1.2, "rate": 0.08,
    "size": [1.0, 0.6, 2.0], "command": { "source": "var.ballast_avant" } }
] }
```

| Key | What it says |
|---|---|
| `capacity` | the tank's volume, in m³, from 0 (excluded) to 1,000 |
| `rate` | how fast it fills and empties, in parts of its capacity per second, up to 100 |
| `size` | the tank's sides, at the node; without it, a cube of its capacity |
| `command` | the source that gives the wanted level, 0 to 1 (`scale` and `offset` as for a load); a variable read here is replicated |

At most sixteen ballasts, each named. On each server tick, the level follows its command at no
more than `rate`, and the water taken on — level × capacity × density of the fluid the assembly
is in, that of water outside any fluid — weighs on the node's body like a carried load centred
on the node: its mass, centre of mass and inertia change. Heavier than the water it displaces, a
body dives; emptied, it rises; one ballast fuller than the other trims it. Holding a depth is
not built in: a controller reads `body.depth` and writes the variable. Players receive each
ballast's level and mass: their predicted world weighs the same water. The level is saved by
name (`axion:ballasts`), and `migrations[].rename.ballasts` carries it. The example submarine
`axion:example/submarine` has two.

**What the water says about an assembly** is read as a source (tracks, gauges,
`Assembly.source`): `body.depth`, the height of water above the body's origin, in blocks;
`body.fluid_density`, the density of the fluid it is in (0 outside any fluid); both read from the
level's blocks, on the server as on the client, and also for a named body
(`body.<body>.depth`); where the chunk is not loaded, there is no fluid; `ballast.<name>.level`, 0 to 1; `thruster.<name>.immersion`, the
submerged part of a thruster's disc.

Each fluid carries **its own density** (ADR-213 D3); two fluids of one section do not mix.
Without a setting, it is the one its type declares: 1,000 kg/m³ for water, 3,000 for lava. Three
sources set it, per fluid type (`minecraft:water` for still and flowing water alike), from
strongest to weakest:

1. the server file, `axion-server-overrides.toml`, table `[fluids."<ns>:<path>"]`, key `density`
   (see `CONFIGURATION.md`);
2. a mod's API, `AxionApi.get().physics().setFluidDensity(type, OptionalDouble.of(1025))`, on the
   server thread; `OptionalDouble.empty()` removes what the API had set;
3. content a mod registers, `axion/fluids/<path>.json` (`FLUID` family):
   `{"schema": 1, "density": 1025}`. A fault refuses the file, named, without touching the others.

A zero or negative density carries nothing: the fluid neither pushes nor slows. Beyond 100,000
kg/m³ in absolute value, or not finite, it is refused and named. `physics().fluidDensity(type)`
returns the density in force and its source. Players receive it (protocol 31): a client's
predicted world carries bodies as the server does. A change rereads the fluid volumes around
assemblies, on both sides.

The simulation emits events in bounded batches (`physics.max_events_per_tick`, R-1011):
sleep and wake-up, contact start and end, contact impulse above
`physics.contact_event_threshold`, sensor enter and exit, joint break
(`JOINT_BROKEN`), jam enter and exit (`JOINT_JAMMED`). An event lost for lack of
room is counted, never silenced.

A contact event stands for **the whole pair** (R-615): its normal and tangential impulse is the
sum of what all its points carried; its point, normal and materials are those of the deepest
loaded point. A pair emits a single `CONTACT_IMPULSE` per tick, that of its strongest substep. With a **vanilla
entity**, its impulses are the sum over every substep of the tick: the entity receives everything the assembly
carried into it (ADR-123).

An event's point is **a world point, in double precision** (ADR-207 D3): the API's `Contact.point()`
returns it exact a million blocks from the centre as well as at spawn. An event without a point
(sleep, wake-up, joint, attachment, contact end) leaves it at zero.

## A dimension's environment

Every dimension has a **gravity**, a **wind** and an **air** ([ADR-214](../decisions/ADR-214.md) D1, R-1001). Unset,
gravity is `physics.gravity`, the wind is zero and the air is 1.225 kg/m³ at every altitude: a world that sets nothing
keeps exactly the physics it had before. A setting comes from three places, field by field, the strongest first:

1. the server file, `axion-server-overrides.toml`:

   ```toml
   [dimensions."minecraft:overworld".environment]
   wind = [3.0, 0, -1.5]          # m/s

   [dimensions."mymod:moon".environment]
   gravity = [0, -1.62, 0]        # m/s², magnitude ≤ 50

   [dimensions."mymod:moon".environment.air]
   density = 0.02                 # kg/m³ at reference_y
   ```

2. a mod, through the API: `api.physics().setEnvironment(dimension, new DimensionEnvironment(gravity, wind, air))`; a
   `null` field lets the other sources speak, `DimensionEnvironment.NONE` removes what the API had set;
3. a mod's content, `axion/dimensions/<path>.json` (the distance-scale file, `scale` becoming optional):

   ```json
   { "schema": 1,
     "environment": { "gravity": [0, -3.7, 0], "wind": [4, 0, 0],
                      "air": { "density": 0.02, "reference_y": 63, "scale_height": 11100, "temperature": 210 } } }
   ```

A declared **air** follows altitude: `ρ(y) = density · exp(−(y − reference_y) / scale_height)`. An `"air": {}` is
1.225 kg/m³ at `y = 63`, a scale height of 8,500 blocks (Earth's: the world, from −64 to 320, loses 4% of its density)
and 288.15 K. A body's drag reads the density at the altitude of its centre of mass, a surface's lift at the surface,
an axle's downforce at the root body. Bounds: density 0 to 10⁴ kg/m³, positive scale height, temperature in
]0; 10⁴] K, wind ≤ 10⁴ m/s; a fault refuses the setting and names the field.

The server tells each player the environment of their dimension; the world their client predicts applies it before its
first step. The client's own gravity no longer matters: only the server's drives prediction. Players themselves are
not affected. `/axion dimension` shows each field and its source; a dashboard reads `env.*`, `body.airspeed`,
`body.angle_of_attack` and `body.sideslip` ([sources](addons/vehicule.en.md)).

### Gusts

A dimension declares **gusts** ([ADR-214](../decisions/ADR-214.md) D2, R-1002), through the same three sources:

```json
"environment": { "wind": [3, 0, 0],
                 "gusts": { "amplitude": 4.0, "length": 48, "period": 6, "vertical": 0.3, "seed": 7 } }
```

The wind at a point becomes the dimension's wind plus a gust that varies from point to point (a `length`-block lattice)
and from instant to instant (a `period`-second lattice), at most `amplitude` m/s, its vertical part reduced by
`vertical`. A wing that crosses a gust feels it from tip to tip, and the plane rolls. Gust time is the server's: a
client predicting its vehicle finds the same gust, replays included. `amplitude`, `length` and `period` are required;
`vertical` and `seed` default to 0.

### A mod's zones

A weather or seasons mod **declares zones**; it does not compute forces (R-1003):

```java
api.physics().environmentZones(dimension).put(
        EnvironmentZone.box("mymod:storm", min, max)
                .wind(new Vector(8, 0, 0), Operation.ADD)
                .gusts(new Gusts(6, 32, 4, 0.5, 11))
                .airDensity(0.97, Operation.MULTIPLY)
                .rain(1.0).wet(1.0).grip(0.8, Operation.MULTIPLY)
                .fade(16));
```

- A zone is a box, a sphere (`EnvironmentZone.sphere`) or the whole dimension (`EnvironmentZone.dimension`), with an
  edge fade (`fade`, blocks): no effect at the edge, full `fade` blocks inside.
- It changes the wind, **gravity** (`gravity`, ADR-220 D1: a lunar zone), air density and temperature, and ground grip,
  each through an operation — replace, add, multiply; its gusts replace the dimension's; its rain and wetness wet the
  road ([the rain rule](addons/meteo.en.md)).
- Several zones apply by priority (`priority`), then by identifier; each is removed on its own (`remove(id)`).
  `/axion env [<position>]` shows the environment at a point and what each zone does there.
- Zones are sent to clients: their predicted world applies them, even without the mod that declares them.
- A controller reads all of it at the vehicle's position through `view.environment()` (wind, gravity, density,
  temperature, rain, wetness, grip); a mod, at any point, through `api.physics().environmentAt(level, position)`.
- Bounds: wind ≤ 10⁴ m/s, gravity ≤ 50 m/s², density 0 to 10⁴ kg/m³, temperature in ]0; 10⁴] K, grip 0 to 4, rain and
  wetness 0 to 1; a faulty zone is refused, naming its mod. A dimension holds at most `physics.environment_max_zones`
  zones (64 by default).
- A zone belongs to its mod: AXION does not save it, the mod puts it back at startup. Players are not affected.


## Far from the origin

A single-precision number loses resolution as it grows: 16,000 blocks from the centre of the world
its step is 2 mm; at a million, 6 cm (computed, not measured in game). Each physics world therefore
computes **around its own origin** (R-462, ADR-207):

- a world is born with its origin at the centre of the world or, if its first content (tile,
  assembly, fluid) is more than 1,024 blocks away from there, at the corner of that content's section;
- between two ticks, on the server, when the centre of its zone — its players and its awake
  assemblies — moves more than 1,024 blocks away from its origin, the world **rebases**: the origin
  moves to the corner of that centre's section, and everything is translated by one same vector.
  Nothing is woken up or put to sleep, no velocity changes, no contact is lost; a world position moves
  by at most the rounding of its new coordinate, 0.12 mm 2,048 blocks from the origin (computed);
- a client's **predicted world** (ADR-168) is a cluster like any other, around the local player: it
  rebases by the same rule, between two ticks, **never during a replay**. The client marks each
  replay step (the `REPLAY` flag of `SET_VEHICLE_INPUT`); the live step that follows rebases. Client
  and server need not share their origins: the state block, the corrections and the snapshot are in
  world coordinates, and nothing is added to the protocol.

Two players very far apart cannot both be close to one origin: a dimension therefore has **one
cluster per group** of players and assemblies that can touch each other (ADR-207 D1).

- Two players, two awake assemblies, or a player and an assembly link up within the **merge
  distance**, `2 × sim.simulation_radius + 64` blocks (320 by default), step by step. A sleeping
  assembly joins whatever links near it without linking two others together; an attached set
  (ADR-171) is always in a single cluster.
- Two clusters that come closer than that distance **merge** before their members touch: the smaller
  one moves into the larger. A cluster only **splits** beyond the merge distance plus 64 blocks, so it
  does not oscillate (starting values, not measured).
- An assembly that changes cluster arrives as it was in the world: poses, velocities, joints,
  attachments, vehicle, sleep; only its ongoing contacts are rebuilt on the next step. A sleeper
  resting on a tile can therefore wake up on arrival, when the tile is put back in its new cluster.
- A **teleport** that leaves its cluster (`/axion tp`, `/tp`, the API) sends the set into the arrival
  cluster, a new one if needed, without waiting for a rebase. A **world anchor** stays at its point,
  near or far: the attachment then pulls, holds or breaks.
- World tiles and water volumes are kept per dimension and placed in the cluster of the nearest
  assembly, without being cut again.
- The active body cap (`budgets.max_active_bodies`) and the governor judge the whole dimension, all
  clusters included: nothing changes for an administrator. At equal distance from a player the cap
  keeps the most recently born body: age is counted over the dimension, not the cluster, otherwise
  a body born in a new cluster would pass for the oldest and be put to sleep first.

None of this is visible from Java or the API: positions, poses, queries and events are in world
coordinates. Two metrics show it: `axion.sim.worlds`, the number of clusters, and
`axion.sim.cluster_reach`, the largest distance from an assembly body to its cluster's origin, in
blocks. The predicted world has a single cluster: the local player's.

### The distance scale

A map the size of a Minecraft world does not serve an airliner: at 250 m/s it crosses it in a few
minutes. A dimension can therefore set a **distance scale** (CAP-113, R-102, ADR-207 D5): what a
craft far from everything covers **in blocks** is its real displacement divided by the scale.
The physics does not change: speed, drag, lift, airspeed and sources stay real; only the path
travelled is shortened, after each step.

| Setting | Default | Role |
|---|---|---|
| `scale` | 1 | from 1 to 10,000; 1 changes nothing; below 1 or out of bounds, refused and named |
| `axes` | `horizontal` | `horizontal` shortens x and z, `all` the vertical too (a space dimension) |
| `near`, `far` | 16, 64 blocks | the fade band, with `0 ≤ near < far` (starting values, not measured) |

The scale only acts **far from everything**: at `near` blocks or less from a collider that is neither
a sensor nor part of the craft's own assembly group — a tile, another assembly, an entity — 1 block is
1 metre; at `far` or beyond, the scale is full; between the two, the fade is smooth, logarithmic and
monotonic. A car on the road therefore runs at its real speed, and the same craft taking off starts
covering fewer blocks as it leaves the ground. The pull-back follows the swept path: it never pushes
a collider through. An attached group (ADR-171) is judged and moved as a whole.

What looks **ahead** of the craft also counts in blocks (amendment A420): the chunk corridor of a piloted vehicle, the stop in front of
terrain that is not ready, the wait in front of a chunk the world does not track. At 3,000 m/s and scale 100 it covers 30 blocks per
second, and that is the pace the server loads and watches. The speeds the API returns stay real, in m/s.

"Everything" means **everything in the dimension** (clarification of 2026-12-17, amendment A178):

- the neighbours in **every cluster**: two craft 500 blocks apart are in two clusters, and with
  `near` = 2,000 each stays at scale 1;
- the **relief of loaded chunks**, even where no collision tile is posed (tiles only cover
  `world.tile_radius` sections around an assembly): for each loaded chunk, a column from the bottom of
  the world to above its highest motion-blocking block, fluids excluded. The column is cautious: it
  contains all the chunk's ground, so a craft judges itself near it a little earlier, never later. A chunk
  that is not loaded does not count: nothing is known about it;
- on a client predicting its vehicle, what that client knows: the chunks it received, and the other
  assemblies it sees (`net.sync_radius`), posed in its predicted world up to `far`. A neighbour beyond
  that, known only to the server, is caught up by reconciliation.

Three sources set a dimension, strongest first (ADR-207 Q3):

1. the server file, `axion-server-overrides.toml`, table `[dimensions."<ns>:<path>"]` (see
   `CONFIGURATION.md`);
2. a mod's API, `AxionApi.get().physics().setDistanceScale(dimension, DistanceScale)`, on the server
   thread; `DistanceScale.NONE` removes what the API had set;
3. the content a mod registers, `axion/dimensions/<path>.json` (the `DIMENSION` family):
   `{"schema": 1, "scale": 10, "axes": "horizontal", "near": 16, "far": 64}`, everything but `schema`
   and `scale` being optional. A fault refuses the file, named, without touching the others.

A source that sets scale 1 says nothing: the next one speaks. `AxionApi.get().physics().distanceScale(level)`
returns the setting in force and the source that set it; `Assembly.distanceScale()` the effective
scale of its group at the last tick (1 near a collider, 1 with no scale).

The client knows it (protocol 26): the server tells it the scale of its dimension, its predicted world applies it like
the server, and the interpolation of other craft divides their speed by `s_eff`, which the snapshot carries (see
`NETWORKING.md`). 
`/axion dimension [<dimension>]` tells the scale in force, the source that wins, what each source says about it (a covered
one is named) and the simulation clusters of the dimension: origin, bodies, reach, and the `f32` step at its worst (the
smallest length the cluster's simulation tells apart at its farthest point). `/axion info <target>` tells the effective
scale of an assembly's group, that of its dimension and its cluster. Both need operator level; for a mod,
`physics().distanceScale(level)` and `Assembly.distanceScale()`.

#### An assembly's own scale

A mod can also give an assembly its own scale (CAP-117, amendment A181), on the server thread:

```java
Assembly ship = AxionApi.get().assemblies().byEntity(entity).orElseThrow();
ship.setDistanceScale(new DistanceScale(50, DistanceScale.Axes.ALL, 32, 256), "mymod:cruise");
ship.clearDistanceScale("mymod:cruise"); // true if that cause had set one
```

- **It replaces the dimension's** for that assembly: scale, axes and band. A scale of 1 (`DistanceScale.NONE`)
  **exempts** it from its dimension's scale; a larger scale applies even in a dimension that has none. The bounds and the
  band are a dimension's, refused and named the same way.
- **Several causes**: each sets at most one setting (setting it again replaces it); the smallest scale wins, then the
  horizontal axes, then the widest band, whatever the order of the calls. `ownDistanceScale()` tells the one that wins,
  `distanceScaleCauses()` what each cause sets.
- **An attached group** is judged as a whole: each member gives the scale of its setting (its own, otherwise its
  dimension's) at the distance of the group's nearest neighbour, and the group takes **the smallest**. A member with no
  scale holds the group at 1: to scale a ship and what it tows, set each of them.
- It **is saved** with the assembly (`axion:dscale`), follows the assembly from one cluster to another, is announced to
  the clients that track it (the driver's predicted world applies it like the server) and makes the relief of its
  dimension's loaded chunks count, like a scaled dimension. A prediction replay applies the setting of the moment; a
  change is caught up by the next correction.
- **Removal**: `clearDistanceScale` (or an exemption through `DistanceScale.NONE`) that leaves the group without a scale makes
  `Assembly.distanceScale()` report 1 from the next tick, even in a dimension where no assembly carries a setting any more, and
  even if the assembly is asleep (amendment A392). If its dimension has a scale, the assembly gets it back at the next
  judgment; a sleeping assembly gets it back when it wakes.
- `/axion info <target>` tells the own scale that wins and the cause of each setting.

### What it costs

Measured on 2026-12-16 on the development mini PC, a shared machine (`cargo run --release -p ax-physics --example
charge_origine`, three runs: the figures give an order of magnitude, not a budget, and hold for that machine):

| Measurement | Result |
|---|---|
| a rebase, by the cluster's bodies | 100 bodies: 0.03 ms; 1,000: 0.3 ms; 5,000: 1.6 to 2.1 ms, about 0.35 µs per body |
| a rebase, by the world's tiles | 1,024 tiles: 0.3 ms; 4,096: 1.3 to 1.6 ms, about 0.35 µs per tile |
| a migration, a merge | within the noise of an ordinary tick: over 1,000 other bodies, 4.3 to 5.1 ms for an ordinary tick, 4.5 to 5.4 ms for the one that sees an assembly leave for 100,000 blocks or come back and merge (about 5 % more at worst) |
| the scale's neighbour query | 0.3 to 0.5 µs per assembly per tick when assemblies are isolated; 1.0 µs for 100 assemblies that all see each other in their band, 1.6 µs for 196 (0.31 ms more per tick) |
| neighbours in other clusters and the relief (A178) | measured on 2026-12-17 (`--example charge_voisins`, three runs): 0.75 to 0.95 µs per assembly per tick with 2 clusters, 1.2 µs with 8, 1.6 to 2.2 µs with 32 when each craft sees every other cluster in its band; the relief, 1.6 to 1.8 µs per assembly per tick over 441 columns, 4.5 to 4.6 µs over 4,356, 7.1 to 7.6 µs over 44,100. A dimension with a single cluster and no relief pays nothing. On the Java side, reading one column cost 10 to 31 µs per loaded chunk in the relief GameTest (382 chunks, two runs on a loaded machine) |

A cluster rebases at most once per 1,024 blocks travelled: at 680 m/s, every 1.5 s (computed). A rebase at 5,000
bodies, 2 ms, is therefore an average overhead of about 0.07 ms per tick (computed).

## Top speed

Each body has a top linear speed (R-180): beyond it, the native core brings it back to the bound, sets the `CLAMPED`
flag and logs it at most once a minute. It can be set (CAP-107, [ADR-211](../decisions/ADR-211.md)), from Mach 1 to
Mach 10 and beyond; it bounds the **real speed**, never the speed in blocks that the distance scale divides. The
angular bound (100 rad/s) does not change.

Four sources, from weakest to strongest:

1. **the definition**: `"physics": { "max_speed": 680 }`, in m/s (schema 16); without it, 300 m/s;
2. **the administrator's file**, `axion-server-overrides.toml`, per type and per subtype:

   ```toml
   [vehicle_speeds]
   land = 90
   "land/truck" = 30   # the subtype wins over its type
   ```

   The type and subtype are those the definition declares, `"category": { "type": "land", "subtype": "truck" }`
   (schema 16): words of `[a-z0-9_]`, 1 to 32 characters, prefixed by a namespace when needed (`mymod:hover`). AXION
   gives them no meaning; the customary words are `land`, `air`, `water`, `space`, and subtypes such as `car`,
   `truck`, `motorcycle`, `tracked`, `plane`, `helicopter`, `jet`, `boat`, `submarine`, `missile`;
3. **a mod, through the API**: `assembly.forceMaxSpeed("mymod:limiter", 30.0)`, removed by
   `releaseMaxSpeed("mymod:limiter")`. A cause forces one value; with several causes, **the smallest wins**, whatever
   the order of the calls. The value is saved with the assembly (`axion:vmax`);
4. **the dimension's cap**, which nobody exceeds: 680 m/s when unset. It is set like the distance scale: the
   `max_speed` key of a `[dimensions."<ns>:<path>"]` table of the server file, which wins, then
   `physics().setDimensionSpeedCap(dimension, OptionalDouble.of(30_000))` from the dimension's mod, then its data file
   at schema 2 (`{"schema": 2, "max_speed": 30000}`). AXION does not guess that a dimension is a space one: the
   dimension declares its cap.

The first three replace one another: the strongest present one gives the value, even a larger one (a file allowing
planes 900 m/s raises the plane that declared 250). The cap bounds without ever raising. Every value is in m/s, within
]0; 299,792,458]; a value out of that domain is refused and named.

`assembly.speedLimit()` returns the effective value, its source and, on the server, the causes;
`physics().dimensionSpeedCap(level)` the cap and its source. `/axion info <target>` tells the effective speed, its
source, the category and the causes; `/axion dimension` the cap and what each of its sources says.

The client receives the effective value (entity data): its predicted world bounds the vehicle as the server does. A
speed beyond 300 m/s travels whole in the snapshot (see `NETWORKING.en.md`).

### What is measured at high speed

Measured on 2026-12-17 (desktop PC, shared machine, `cargo run --release -p ax-physics --example vitesse_haute`): a
0.5-block ball shot at a one-block slab does not go through it from 100 to 3,400 m/s, with AXION's automatic CCD as
with declared CCD, nor at 10,000 m/s since 2026-12-30, and neither does a box on a corner. The other shapes,
the precision and the terrain are in [ADR-211](../decisions/ADR-211.md), which keeps the tables.

**A vehicle driven at these speeds, measured on 2026-12-27** (`python tools/campagne/prediction.py --vitesse <m/s>`, two
processes, 100 ms each way, jitter 0 to 20 ms, `axion:test/engin_rapide`: 160 kg, no gravity, 12,000 N of thrust, `max_speed`
1,200, its speed forced to V through `forceMaxSpeed`). The client drives it up to V, holds it for a hundred ticks, lets go; the
`VITESSE` verdict (T-1233) judges that the predicted world holds V without cutting out or teleporting, within 5 cm of the
server at the same step, with the limit announced:

| V | Terrain | Verdict | What the client saw |
|---|---|---|---|
| 100 m/s | generated beforehand | **passed** (T-415, T-416, `DEPART`, `VITESSE`) | prediction never cut, 0 teleports, error 0.0000 m |
| 160 m/s | generated beforehand (3 passes) | **passed 3 of 3** | never cut, 0 teleports |
| 250 m/s | generated beforehand (3 passes) | **passed 3 of 3** | never cut, 0 teleports |
| 350 m/s | generated beforehand (3 passes) | **passed 2 of 3** | never cut; 8 teleports in the failed pass |

These figures come after amendment A388. Before it, the prediction was cut 7 to 45 ticks per flight from 160 to 350 m/s; before A384, more than 1,100
ticks of 1,241 at 250 and 350 m/s.

**What was late: the server.** It had the terrain, but could not send it yet, nor tick the craft in it; then its clock fell up to
300 ms behind, since Minecraft gives its chunks 50 ms after every tick, even a late one. With a player on board, it now prepares the
chunks of the corridor up to the point where the craft ticks there, row by row, and the clock no longer waits for them
(R-2412, [ADR-212](../decisions/ADR-212.md), notes of 2026-12-27). The client no longer changes the pace of its inputs at these speeds (R-2413).

**What remains.** At 350 m/s the server thread is full: reading the chunks and letting the water of never visited terrain flow take all
the time the tick leaves. On some flights the craft catches up with an unfinished row, waits a few ticks, and the client snaps back into place.

**What this means for a creator**: up to 250 m/s the vehicle is driven and predicted without a cut, over terrain already generated. At
350 m/s it can be driven, with a few stutters on some flights. These measurements are of a single craft, on one machine, at a
view distance of 10. That is the work left on CAP-107.

**The cost of composing the bounds** (JMH, `SpeedLimitCost`, T-1234, mini PC, 2026-12-26, a single run, shared machine): per
assembly and per tick, from 73 ns when nobody sets anything (300 m/s) to 294 ns (one forced cause), 403 ns (four) or 1.3 µs
(sixteen), all four sources being present. A thousand assemblies with four causes: 0.44 ms per tick, 0.9% of a 50 ms tick.

## Degradation

The FM-21 governor judges the **p95** of the step duration over 100-tick windows, never a
spike (R-1870). Three windows in a row above `budgets.sim_ns_per_tick` drop one level: one
solver iteration and one substep fewer, then the simulation radius cut by a quarter, then the
active body cap cut by half. It goes back up one level after 30 s under 60% of the budget. Each
transition is logged with its cause (R-1880). Under overload, reproducibility gives way: that is
the very definition of a degradation (R-1890).
A budget of 0 means no limit: no degradation, no tick reported as slow (ADR-192 D9).
What a level puts to sleep stays asleep, whoever drives it, and is flagged once (`SLEEP`, `CLAMPED` code 2); only
activity management wakes it, with its velocity, when the level goes up again (R-1894, T-329). Under a sustained
overload that `SAFE` relieves, the governor goes up after 30 s and down again after three windows: a 45 s cycle that
freezes and releases the unpiloted vehicles (open question, ADR-192).

Three more windows over budget on the third level lead to the **`SAFE`** level (ADR-192 D5): only
the assemblies whose **`driver` seat a player holds** stay simulated, wheels or not, together with
everything attached to them — an attached ensemble is simulated or frozen as a whole. A vehicle driven
by a mob or by a mod is frozen like the rest.

- A frozen assembly is **stopped and kinematic**: nothing pushes it, it carries and blocks, its wheels
  and motors pause. It **keeps its velocities** or its sleep, handed back when the level goes up again,
  or when a player takes the wheel. Nothing is removed or teleported.
- It is **flagged**: its bodies carry `SLEEPING` and `SUSPENDED`, a `SLEEP` event is emitted for those
  that were awake, the log names it, the `axion.sim.safe_held` metric counts them and
  `AxionApi.state()` returns `SAFE`.
- A mod's impulse, force or torque on a frozen assembly is lost, as on an assembly frozen with
  `setFrozen`. `setFrozen` keeps the last word: an assembly frozen through the API stays so once the
  level goes up.
- The vehicle the client predicts stays simulated on that client, whatever its own level.

## A world with nothing to simulate

A tick whose previous collection was empty and that has nothing to send to the native side or to follow — no assembly,
command, attachment, world tile, compiling asset, trace or ongoing degradation — calls neither the command providers
nor the native side: without bodies, a step changes nothing. The first assembly brings the whole cycle back on that very
tick. What these idle ticks still cost is measured against `budgets.idle_hook_ns`; above it at p95 for three windows of
100 ticks in a row, the log says so once (ADR-192 D9).

## Many assemblies at once

Body creation goes through a queue. It creates at least four per tick, that is 80 per second, then goes on while it
fits under `persistence.max_load_ns_per_tick` and, for its native share, under `budgets.submit_ns`; the rest waits for
the next ticks. Right after startup a creation costs more, and those four may exceed both budgets while the burst
lasts. Other commands — driving, impulses, removals — are always sent on their tick: deferring them would falsify the
physics.

## Measurements

`/axion metrics export` writes the session's metrics, including the consumption and overruns of
each budget (`axion.budget.<budget>.consumed` and `.overruns`). On the physics side, the following
are fed: the step duration (`sim_ns_per_tick`), the submit duration (`submit_ns`), the active
bodies (`max_active_bodies`) and native memory (`native_mem_bytes`). Native memory is **all**
counted — `rapier` worlds included — by the native library's global allocator, per arena
(`axion.mem.<arène>.bytes`): `PERSISTENT` by default, `SCRATCH` for what a job allocates
(INV-08, ADR-133).

The step follows the stage order of R-660: commands, then the world stages — integration,
joints and contacts repeated at each substep, the only block where the order goes back — then
collecting and writing the states. Each stage that runs is logged, and in a debug build the order
is checked every tick (T-390). The duration of each existing stage is exposed:
`axion.sim.last_step_commands_ns`, `_integration_ns`, `_joints_ns`, `_contacts_ns`,
`_serialization_ns` (T-391);
per-stage budgets come with the governor (C-77, ADR-144).

## Spatial queries

The physics world answers raycasts, shape sweeps and overlaps, alone or in batches (C-39,
T-380..T-384). A filter picks the collision groups, excludes one body — the one asking — and
says what to do with sensors. A query never modifies the world, and reads the geometry left by
the last step, the state at the start of the tick (R-651). Today they are only called on the
native side: no Java API or boundary function exposes them yet.

## What does not exist yet

A fixed root for a predicted vehicle (a crane on a base); breaking a joint by damage (`break_joint`) and
detaching parts (M7). The damage chain and deformation are those of M6, in acceptance: see [Impacts](DAMAGE.en.md).

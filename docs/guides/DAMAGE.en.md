# Impacts and damage

What the engine computes when something hits, crushes or presses on an assembly (C-41, [ADR-235](../decisions/ADR-235.md)), and what that
energy does to the health of its parts (C-35, [ADR-236](../decisions/ADR-236.md)). It also bends the collision along the deformation field; what is shown comes with the other work items of M6.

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
mark. A car body is hollow: declare a much lower apparent hardness, around 0.3 MPa (a design value, to be tuned by eye).

## Slow loads

A press, a bucket, a resting weight, a wheel or a track needs no speed: its **force** sinks into the material down to the depth where the
material holds it, then nothing more. A machine parked on a wreck does not eat through it. The sinking speed is `damage.crush_speed`.

Under a wheel, a track or a leg, whatever is crushed takes the whole force. The machine itself is only marked beyond three times its
resting load: driving does not damage it, landing from a jump does.

## Who caused it

Each impact carries the entity responsible: the driver of the machine that hits, otherwise whoever pushed it. A car pushed into another
one therefore names the pusher. The engine remembers it for `damage.author_memory_s` seconds.

## Collision follows the metal

A dent can be seen, and touched: the solver, players and mobs, standing passengers and rays all read the bent shape of **this** machine. An intact
assembly shares the shapes of its definition and costs nothing; fully repaired, it goes back to them.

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

### Minecraft damage

Anything that calls `hurt` on an assembly — sword, arrow, explosion, fire, lava — becomes an impact. The **damage type** picks the profile, in
`data/<namespace>/axion/damage_sources/<name>.json`, which the mod registers:

```json
{ "schema": 1, "type": "minecraft:arrow", "energy_per_damage_point": 60.0, "origin": "projectile",
  "flags": ["sharp"], "sample_mode": "direct_entity" }
```

`sample_mode` says where the point comes from: `center`, `direct_entity` (the position of the direct entity, a projectile), `attacker_aim` (the attacker's view),
`explosion` (the engine samples the envelope from the explosion's centre, which Minecraft announces through `ExplosionEvent`; the reach is recovered from the damage dealt, the distance and the assembly's exposure). A damage type with no file gives a blunt impact of `damage.default_energy_per_point` joules
per point at the centre of mass, with one warning. Server and client must hold the same files: their fingerprint is in the handshake, and a client that differs is refused,
with the reason.

### The budget

At most `damage.max_assemblies_per_tick` assemblies are processed per tick, **in turn**; what time does not allow stays queued (`damage.pending_queue_max`) and goes to the
next tick, in order. Nothing is lost: beyond the queue, an incoming impact merges into the strongest of its own (`axion.damage.forced_merges`).

## Assumptions and limits

The model is a real-time approximation (R-1155), neither a Hertz contact nor a finite element computation: the material flows at constant
pressure under a sphere, the print is a shallow cap (at most half the radius), and strain rate does not matter. Details are in
[ADR-235](../decisions/ADR-235.md).

- The conversion values (`damage.energy_per_health_point`, `damage.default_energy_per_point`, the `energy_per_damage_point` of the example files) are **design values, to
  be tuned by eye**: none is measured.
- Part health and stages are not yet saved nor sent to clients: they restart full on reload, and the `axion:damage` cause exists on the server only (work items 7
  and 8 of M6).
- A zone that only designates a region resolves against the regions of the asset; if the asset has no such region, the definition is refused and says so.
- `DETACHED` is reached by nothing in M6.

The `damage.*` keys are in the [configuration](CONFIGURATION.md). `/axion metrics` gives the `axion.impact.*` counters: impacts, energy in
joules, merged, rejected, energies clipped to `damage.max_impact_energy`, clamped depths; and `axion.damage.*`: impacts distributed, deferred, force-merged, propagated,
rounding refusals, impacts without region, stage changes.

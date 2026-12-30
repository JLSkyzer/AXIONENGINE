# Platforms, bridges and lifts

An assembly **stops** what hits it and **carries** what rests on it ([ADR-178](../../decisions/ADR-178.md), CAP-14): a player stands on a
rolling platform, a lift takes up those it holds, a pig no longer walks through a container. Nothing is to be written in the definition:
the collision reads its colliders.

## What happens

- **Collision** follows vanilla: the entity's box slides along the surface it hits, steps up a vanilla step (0.6 block) from the ground,
  and rests on it "on ground". On a walkable slope (less than 45°) you do not slide: a platform leaning in a turn does not empty
  itself.
- **The support** is born when a fall is stopped by a walkable surface (less than 45°), and dies when you jump, leave the edge or land on
  a block. You rest on one assembly at a time.
- **The speed of the body drops no one**: in free fall, launched upwards or sideways, what it carries keeps its place. There is no speed
  limit to set (tested up to 80 m/s).
- **A block stops what a body carries**: a mob whose head meets a beam stays in front of it, and the vehicle drives on without it.
- **Carrying**: the player stays at their place on the body that holds them, and turns with it. Leaving it in the air (jump, edge), they
  keep the horizontal speed the platform gave them. The server carries them at the pose their client draws, so as neither to send them
  back nor to count them as "flying".
- **Push**: an assembly moving into a player pushes them out, at 10 m/s at most (`physics.push_speed_max`), without putting them into a
  block: pinned against a wall, they stay against it and the client log says so. A player weighs 80 kg (`physics.player_proxy_mass`):
  what hits them keeps some momentum, instead of stopping dead as against a wall.
- Other entities (mobs, items) are stopped and carried on the server. While carried, a living creature weighs **its volume**
  (`physics.entity_density`: a pig 91 kg, a horse 390, [ADR-210](../../decisions/ADR-210.md)), anything else weighs like a
  player (`physics.player_proxy_mass`): a loaded vehicle accelerates slower, without being stopped, and a heavy animal loads
  its suspension.
- **The weight goes to the body that carries you**, whichever it is: standing on a hinged arm, on a bridge or a platform joined to
  the vehicle, you lower it as far as its spring, motor or controller lets you, and it comes back up when you step off. As long as
  the server recognises the support, the weight applies, even if the place it knows hovers slightly above the body (a player judged
  on a delayed pose): physics sets it down on the body. The weight applies smoothly: a tilted body holds the player by the
  uphill corner of their box, and physics gives them the velocity of that corner; the body settles under them instead of
  bouncing forever as it turns.
- **For the driver**: their prediction sees a standing passenger or a carried mob at its place on the vehicle, with its weight,
  as the server does.
- A mob carried next to a carried player, without touching them, does not push them away while the vehicle drives: their boxes
  are compared at the same pose.
- **Seen by others**: the server tells every client whom an assembly carries, and where on it. Another player sees a standing
  passenger, a mob or an item at that place on the vehicle **as they see it**, with still legs if it does not move; once off, a
  player or a mob reaches its position within a fifth of a second. A player's place is the one their own game sends, checked by
  the server against their position; if it is not confirmed, the server's replaces it and may slide along the vehicle
  (`/axion carry` counts those). A mob's or an item's comes from the server.

## A cabin you live in

A train, a plane, a cabin: you stand in it during the trip, you walk in it, you sit in it, and you leave it only through an
**open door** ([ADR-222](../../decisions/ADR-222.md), CAP-118). Nothing to write beyond what this page already describes:

- **Standing.** Walls, roof, floor and **windows** are solid colliders. A window that is transparent in the picture still stops
  you: the picture (`<name>_vue`) and the collision (`<name>_collideur`) are two nodes. A standing player is carried by the car
  they stand in, walks from car to car through the bellows, and stays inside under acceleration, braking and in a curve.
- **The door is a body.** A leaf with its collider, on a `prismatic` joint that a variable commands:

  ```json
  "joints": [{ "name": "coulisse", "type": "prismatic", "a": "cabine", "b_node": "porte", "axis": [0, 0, 1], "limits": [0.0, 1.2],
    "motor": { "target": 0.0, "stiffness": 20000, "damping": 2000, "max_force": 4000, "max_speed": 3.0,
               "command": { "target": { "source": "var.porte", "scale": 1.2 } } } }]
  ```

  Closed, the leaf shuts the opening at the wall's limit; open, the opening is free and a standing player walks out. Cut the opening
  in the wall and close it with the leaf, rather than laying a leaf over a full wall: otherwise nothing opens. Leave at least the
  player's height (1.8 block) under the lintel, and a little more: a box that only just touches the lintel gets stuck.
- **Sitting.** `exit_when` on a seat (schema 18): getting off **by choice** — sneaking — is accepted only while the variable is
  within its bounds.

  ```json
  { "name": "voyageur", "node": "siege_3", "exit_offsets": [[0.0, -0.4, -1.0]],
    "exit_when": { "variable": "portes", "min": 0.5, "message": "mymod.train.doors_closed" } }
  ```

  Otherwise the player stays seated, the message shows (by default "Exit closed: you cannot get off right now.", key
  `axion.seat.exit_blocked`) and the exit is not retried for about a second. At least one bound; `min` ≤ `max`; an assembly
  variable, not a per-seat one. A seat's `exit_offsets` are in **its** frame: positive `z` goes toward the seat back, `y` is
  vertical from the seat node.
- **Working a button without getting up.** `buttons` on a seat (schema 18) names the nodes its occupant works from there:

  ```json
  { "name": "voyageur", "node": "siege_3", "buttons": ["bouton_ouvrir", "bouton_fermer"] }
  ```

  Each named node carries an `interaction` (or a seat, to move to it); a name that is unknown, repeated, or carries nothing refuses the
  definition and quotes the path. A right click is enough: the client aims at the button even when Minecraft would not aim at the
  vehicle the player rides — from an open seat or a roof the eye is outside the vehicle's box —, then the server aims again: the
  player's reach, a wall in front of the button and the seat's list all count there. Every other click stays with the game: placing a
  block, eating, aiming outside.

  The list **replaces** what Minecraft lets you reach. Without `buttons`, a passenger closed inside their car clicks whatever their
  look meets within reach, a passenger in the open air nothing; with it, exactly those nodes; `[]`, none. A standing player is not
  concerned. A button is a visible node and a collider that sticks out of the wall, less than 3 blocks from the eye.
- **Never trapped.** Only getting off by choice is judged. An ejection (`Assembly.eject`), death, a teleport, a destroyed or
  detached seat are never refused. Leave the driver's seat without a condition unless you want one.

The test example is `axion:test/habitacle/cabine`, generated by `tools/assets/essai_habitacle.py`; its GameTests
(`HabitacleGameTests`) hold a standing player against each wall, the roof, the floor and the closed door, let them out through
the open door, and refuse then accept a seated player's exit.

A moving body carries what stands **on** it: a player, a mob or a crate on a leaf's step, on a tilting ramp or on a rising
platform follows it ([Doors, ramps, platforms](#doors-ramps-platforms)).

**What is not there.** A player caught in the opening as the leaf closes has not been tested. Opening the door on a click or a key is the variable you
command: a seat binding, an interaction or the API, as the creator chooses.

## Belts and conveyors

An assembly can **drive** what touches it without moving itself: a treadmill, a conveyor, an escalator
([ADR-216](../../decisions/ADR-216.md) D5, `schema: 18`). The surface is declared on a node that carries a collider:

```json
"moving_surfaces": [ { "name": "belt", "node": "belt", "velocity": [0, 0, -2], "max_angle": 0.79,
                       "command": { "source": "var.running" } } ]
```

`velocity` is the belt speed in blocks per second, in the node's frame, for a command of 1; only faces whose normal is
within `max_angle` of the node's +Y drive. The command, read from its source each tick and clamped to [−1, 1], scales the
speed (−1: backwards; without `command` the belt always runs). Crates, assemblies and wheeled vehicles resting on it
follow the belt; a command that changes wakes what sleeps on it. The `surface.belt.speed` and `surface.belt.travel`
sources scroll a texture or steps.

**Players, mobs and items** standing on the belt follow it too (ADR-216 D7): `speed × 1/20 s` each tick on top of the
body, stopped by blocks and assemblies — the belt pushes no one into a wall. A player walks against it, and keeps the
belt's momentum when jumping. `carry: false` stops without driving anything. The shipped example
`axion:example/conveyor` (eight blocks, three buttons that set the belt's variable, two drums that turn with
`surface.bande.travel`) shows it all; details and limits are in the [Physics](../PHYSICS.en.md#moving-surfaces) guide
and [its examples](../PHYSICS.en.md#three-shipped-examples-excavator-ferris-wheel-conveyor).

## Doors, ramps, platforms

A body on a commanded joint carries with nothing more to declare: carrying follows the **body** underfoot, not the assembly. The
example `axion:example/loading_dock` ([ADR-216](../../decisions/ADR-216.md), amendment A260) gathers them on a `static` dock that
nothing moves, each driven by a variable from 0 to 1 and two desk buttons:

| Body | Joint | What it shows |
|---|---|---|
| `plateau` (platform) | `prismatic`, 0 to 3 blocks, 1 block/s | a player, a mob and a crate rise with it and come back down without leaving it |
| `porte` (gate) | vertical `revolute`, 0 to 1.4 rad, 0.7 rad/s | whoever stands on its step turns with it |
| `rampe` (ramp) | horizontal `revolute`, −0.28 to 0 rad, 0.25 rad/s | what it carries tilts with it and comes back up |

```json
"joints": [ { "name": "plateau", "type": "prismatic", "a": "quai", "b_node": "plateau", "axis": [0, 1, 0], "limits": [0.0, 3.0],
  "motor": { "target": 0.0, "stiffness": 400000, "damping": 40000, "max_force": 60000, "max_speed": 1.0,
             "command": { "target": { "source": "var.plateau", "scale": 3.0 } } } } ]
```

- `max_force` must hold the body **and** its load: here 60,000 N for 600 kg, that is 5,900 N of empty weight.
- Keep `max_speed` moderate: it is what makes the motion even, not the stiffness.
- Leave room for what turns: a step too close to a slab hits it, and the servo pushes up to `max_force`.
- A player whom a mod teleports off a moving platform stays where they are sent: beyond `net.carry_tolerance`, the client drops
  its support.
- Bending a door with a blow or jamming it is declared through its part's damage stages (the `jam_joint` action, see [Impacts
  and damage](../DAMAGE.en.md)); tearing it off is not there yet: detachment by damage is milestone M7.

## An assembly that carries nothing

A hangar door stops, but should not take along whoever leans on it: in schema 7,

```json
{ "schema": 7, "asset": "mymod:models/door.glb", "kind": "vehicle", "carry": false }
```

Collision remains; no support is born on it.

## For a mod

```java
// What an assembly carries, on the server.
List<Entity> carried = assembly.carried();

// Every boarding and leaving.
registrar.registerCarryListener(new CarryListener() {
    @Override
    public void carried(Assembly assembly, Entity entity) { /* ... */ }
});
```

An entity stays in `carried()` as long as its place on the body does not change, whatever the speed of the body. It leaves when it jumps or
is knocked up, walks off the edge, lands elsewhere, sits down, when the face under it tilts past 45°, when the assembly is
reloaded with another definition or leaves the world — and when **either of them is teleported**: `Assembly.teleport` leaves behind
whatever is not seated. To take the entity along, a mod teleports it too, to the same place:

```java
Vec3 place = entity.position().subtract(assembly.entity().position());
assembly.teleport(new Transform(arrival, rotation, new Vec3(1, 1, 1)), true); // the same rotation as before
entity.teleportTo(arrival.x + place.x, arrival.y + place.y, arrival.z + place.z);
```

It is carried again from its next tick on; the listener receives `dropped`, then `carried`. To launch the assembly as well, call
`setLinearVelocity` on the **next** tick: `reset = true` wipes a velocity set on the same tick.

## Seeing what happens

- `/axion carry` lists, on the server, who is carried, by which assembly, on which body, and at what delay.
- `/axion debug supports on` draws, in turquoise, a line from the carried player's place to the origin of the body that holds them.
- `/axion metrics export client` gives the time carrying takes on the client's main thread, added up since the start:
  `axion.carry.client_tick_ns` (player and other entities put back on their body every tick), `.client_frame_ns` (placed on the
  drawn pose every frame) and `.client_collide_ns` (entity collision against assemblies).

## Settings

| Key | Default | Role |
|-----|---------|------|
| `physics.player_carry` | `true` | everything above; `false` gives back the old game |
| `physics.push_speed_max` | `10` | the speed at which an assembly pushes a player, in m/s |
| `physics.player_proxy_mass` | `80` | the player's mass for physics, in kg; `0`: a wall |
| `physics.entity_density` | `125` | the density of another living creature, in kg per m³ of its box; `0`: a wall, and a player's mass when carried |
| `physics.carry_max_entities` | `64` | the cap on entities, players excepted, carried by one assembly |
| `net.carry_tolerance` | `0.25` | the gap at which the server recognises a player on an assembly, in blocks |

## Good to know

- Carrying a player has been tried in single player, and on a dedicated server with one survival player: twenty seconds standing on a
  vehicle driven in a circle up to about 9 m/s, with 100 ms of latency each way, without any server correction. What a second
  player sees of the carried one has been tried with two players, with 0 to 100 ms of jitter (drawn drift: 0.008 block).
- `carry` is declared in the definition: it cannot be changed assembly by assembly in game.

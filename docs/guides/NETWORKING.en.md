# Networking

AXION replicates its assemblies over its own channel, `axion:main`. The message format is in PART 21 of the
specification and in the decisions that refined it ([ADR-150](../decisions/ADR-150.md),
[ADR-165](../decisions/ADR-165.md)). This guide says what a server administrator needs to know: what a client
must have to join, what the server sends it, what can be tuned, and where to read what happened.

## What a client must have to join

1. **AXION, with the same protocol version.** Forge compares the channel version during login (`AXION-43`
   today). A client without AXION, or with another protocol version, is refused by Forge, with Forge's message
   (R-1630). The protocol version does not follow the mod's: it only goes up when the format changes.
2. **Each of the server's content addons, in the same version.** The server requires from the client every mod
   that owns an entry of its content — definitions, models, materials, collision groups, tyres, block mappings,
   replacements included — in the exact version Forge gives for it (`mods.toml`). A client that lacks one, or has
   it in another version, is refused entry before the world, with a translated message that names each addon
   involved:

   ```text
   AXION: this server requires add-ons that your game lacks, or has in another version:
     - policemod 2.1.0: missing
     - tracteurs 1.4.0: you have 1.3.2
   ```

   Why the exact version: a model or an extension can change from one version to the next without anything
   saying so. A client that **also** has an addon the server does not have gets in: the server is authoritative,
   and that content is not used.
3. **Every vehicle controller the server's sheets name.** The mod registering it is required by point 2, but a mod
   may register a controller only depending on its configuration: so the server announces the list of those its
   sheets name (`vehicle.controllers`), and refuses a client lacking one, naming it:

   ```text
   AXION: this server uses vehicle controllers that your game does not register:
     - turbo:gestion
   ```

In single player, the player and the integrated server share the same mods: there is nothing to refuse.

## What the server sends

When a remote client connects, the server sends its simulation parameters (`S2C_Handshake`), then its resolved
registry (`S2C_Registry`, compressed): physical materials, collision groups, definitions and tyres, with the
administrator's overrides applied. It sends it again to connected players after each `/reload`.

Models and textures never travel: they come from the addons installed on the client (R-1640) — hence the addon
requirement above. An asset that an installed addon does not provide, or that does not compile, is shown with the
fallback asset (`axion:builtin/missing`): the missing part is visible, and nothing stops.

Block → material mappings travel with the registry: a client that predicts its vehicle needs them for contact with
the ground ([ADR-168](../decisions/ADR-168.md), clarification 6d-1).

**Content events** — a horn, a door slamming — are sent after the snapshot of the same tick (`S2C_Event`, protocol 13,
[ADR-174](../decisions/ADR-174.md)): to the players who track the assembly, or to its occupants only, as the definition
says. A player receives at most `net.events_per_player_tick` per tick (16); beyond, they are not sent, and the server
log says so once per second.

**The data of a mod** that asks for it — a number plate, an owner — follows (`S2C_CustomData`, protocol 22,
[ADR-190](../decisions/ADR-190.md) D3): to whoever starts tracking the assembly, then on the tick that changes it,
within the player's bandwidth; at most 1 KiB per mod (`net.max_synced_custom_bytes`). The addon guide shows how to
[write and read it](addons/ecouter.md#your-data-on-the-players-side).

The **distance scale** of a player's dimension (CAP-113, [ADR-207](../decisions/ADR-207.md) D5) is told to them by
`S2C_DimensionScale` (protocol 26): on connection if the dimension has one, on every dimension change of the player and
on every change of the setting; a player with no scale, wherever they are, receives none. Their predicted world applies
it like the server does, replays included, for the one dimension the message names; disconnecting forgets it. The
snapshot (descriptor 20) carries, at the end of the message, the effective scale `s_eff` of each assembly that has one —
its group far from everything —, as a two-byte logarithmic code (0.02 % precision): the interpolation and the
extrapolation of other clients divide its speed by `s_eff` to advance its path, its Hermite tangents and its teleport
detection likewise. The speed the pose exposes stays the real one.

The **fluid densities** the server sets ([ADR-213](../decisions/ADR-213.md) D3) go out in `S2C_FluidDensities`
(protocol 31): the density in force of each set fluid type, from its three sources, on connection if there are any,
then on every change, within the player's bandwidth; a message replaces the previous one, and an empty message says
there are none left. The client's predicted world carries its fluid volumes with them, rereading them on every change;
an absent type keeps the density its type declares, the same on both sides. Disconnecting forgets them.

An entry's **rotation**, and that of each of its bodies, takes six bytes: the largest of the quaternion's four components is
left out, the other three get 15 bits each, with an exact zero (protocol 37, descriptor 23). The error stays under 0.009°,
less than a centimetre 40 blocks from the origin: the floor of a long train is on the client where it is on the server.

The **azimuth of a standing occupant** (`stand` pose) travels in the seat frame ([ADR-209](../decisions/ADR-209.md), slice 7,
protocol 38, descriptor 24), on one byte in steps of 360/256 of a degree: their client sends it with `C2S_Azimuth` when it
changes by a step, and once a second otherwise; the server checks that they occupy that seat and repeats it in the snapshots,
two bytes per standing occupant plus one for their count, only when the list has changed. Another client cannot derive it from
the player's world yaw: through the vertical, the seat's yaw makes a half turn from one frame to the next, and the player's
arrives later. The flags of an entry have since been a variable-length integer: one or two bytes for everything that changes
often, three for an entry that carries parameter modifiers, readings or azimuths.

An entry's **linear velocity** travels as three `i16` at a step of 300/32,767 m/s (9.2 mm/s), as long as no component
leaves ±300 m/s. Beyond — a plane, a missile, a spacecraft (CAP-107, [ADR-211](../decisions/ADR-211.md) D7, protocol 32,
descriptor 22) —, its x step carries the mark −32,768 (which clamping never produces) and its
three components follow as `f32`: 12 more bytes for that entry only. The interpolation and extrapolation of other clients take that whole velocity. An assembly's
**effective top speed** goes in its entity data; the driver's predicted world receives it through `SET_SPEED_LIMIT`
and bounds its vehicle as the server does.

### Deformation and damage

The server alone decides on a hit, on what it breaks and on what tears; the client shows and touches the same metal
([ADR-240](../decisions/ADR-240.md), protocol 42). Its predicted vehicle brakes against the obstacle without waiting; the dent
arrives with the server's answer.

- **A hit** leaves in the same tick through `S2C_Impacts`: a few dozen bytes, which the client replays with the same computation. No
  per-vertex data travels. At most `net.max_impacts_per_packet` per tick, the nearest machines first.
- **The whole field** leaves through `S2C_DeformSnapshot`: to whoever arrives in front of an already damaged machine, after a repair, or
  when a gap shows. In front of a scrapyard, the wrecks arrive one by one, nearest first, at
  `net.max_deform_snapshots_per_second` (4); until then a wreck shows its original shape. Everything its damage stage changes
  (parameters, sources) is there from the first tick, through `S2C_DamageState`.
- **The check**: every `net.digest_interval_ticks` (40), the client sends back one digest per region. A missing region is sent again.
  A region that differs at the same hit is a **divergence**: it is counted (`axion.det.divergences`), logged and sent again; at
  `net.divergence_tolerance` (3), this machine switches to snapshots for this player.
- **Two modes.** `RECONSTRUCT` (hits, replayed) when client and server share the same validated deterministic profile; otherwise
  `SNAPSHOT`: only the regions that were hit are sent, at `net.max_deform_snapshots_per_second_fallback` (16). The game is the same, the
  bandwidth higher. A server can force it for everyone with `net.deform_replication = "snapshot"`: worth trying if dents differ from one
  player to another. A client without the native library receives the damage stages only.
- **The player's bandwidth** is shared in this order: the correction of the vehicle they drive, movement, stages, hits, snapshots. What
  is held back stays owed; nothing is lost.

`/axion metrics` gives `axion.net.deform_bytes`, `deform_impacts_sent`, `deform_snapshots_sent`, `deform_digests_compared` and
`deform_resends`.

### Per-seat variables

From schema 7, a variable declares `"scope": "seat"` to have **one value per seat** — each place's radio, the
passenger's reading light ([ADR-174](../decisions/ADR-174.md) D2). The definition must have seats.

```json
"variables": { "radio": { "type": "int", "min": 0, "max": 9, "scope": "seat", "write": "seat", "persist": true } }
```

- **Writing it**: a seat's bound command writes that seat's value; a `set_variable` interaction, the seat of whoever
  clicks — standing, it is refused; the API, `variables().set("radio", "passenger", 3)`.
- **Reading it**: `var.radio` reads the value of the seat the local player occupies (its default when not seated);
  `var.radio.passenger` reads a named seat, which everyone sees. A trigger always names the seat:
  `var:radio.passenger`. The API reads through `variables().get("radio", "passenger")`; `get("radio")` is refused.
- **What is sent**: every player receives each seat's value, according to `replicate` (descriptor 11). It is saved by
  seat name when it is `persist`. It is not predicted: the driver sees it change with the snapshot.
- **What refuses it**: a tuned parameter, a winch, a stage action — nothing there locates a seat.

## Prediction of the driven vehicle

A player who drives a vehicle on a remote server sees it answer their keys at once: their client simulates that vehicle
in a world of its own, while the server, the only judge, simulates the real one ([ADR-168](../decisions/ADR-168.md)).
On every tick where the vehicle moves, the server sends the driver the authoritative state (`S2C_Correction`); the
client compares it with what it predicted, and replays its inputs from that state when they differ. The
correction also carries the state of what is attached to the vehicle, a trailer towed on a rope for instance, which the
client predicts along with it: the trailer responds at once, and is drawn at the same instant as the car
([ADR-171](../decisions/ADR-171.md)). The catch-up is
smoothed on screen over 200 ms instead of jumping; beyond a certain gap it happens at once: `net.snap_threshold` (2 blocks)
up to 20 m/s, then in proportion to the speed — 4 blocks at 40 m/s, 16 at most by default — so that a one- or two-tick offset
is smoothed at any speed ([ADR-225](../decisions/ADR-225.md)). The same rule applies to other players' vehicles. The client only sends its inputs, never a state: it cannot impose
anything on the server (INV-02).

Prediction does not run:

- in single player, nor for the host of an open world: latency is zero there, there is nothing to predict;
- if the player turns it off (`net.prediction`), or if the server does not allow it (`server.allow_client_prediction`);
- beyond `net.prediction_max_ping` (400 ms) of link latency, not counting the time inputs wait in the server's queue
  (a burst of inputs after a hitch does not cut it): it comes back below 90 % of that threshold
  (`net.prediction_reenable_ratio`), so that it does not flip back and forth at the threshold itself;
- if more than `net.prediction_max_corrections` of the last 100 corrections contradicted it: it tries again by itself
  100 corrections later. A correction that acknowledges no new input does not count: a client frozen while loading
  receives dozens of them at once, and they say nothing about the link;
- as long as the client does not have the chunks the vehicle is in, when the player joins or after a teleport: the
  vehicle often arrives before its chunk. It opens on the tick the chunk is there;
- as long as the client has not compiled the definition of a neighbouring assembly, on opening only: a track carried by a
  module would be missing under the machine.

`/axion metrics export client` says what it costs the client's main thread: new predicted steps and their time
(`axion.prediction.steps`, `.step_ns`), corrections handled and their time, replay included
(`axion.prediction.corrections`, `.reconcile_ns`), replayed steps (`.replayed_steps`) and corrections accepted without
replay (`.accepted`).

When it is off, the vehicle is shown like the others, interpolated; switching from one display to the other is smoothed
too. The client paces its own input queue on the server (protocol 10): it keeps it as short as it can, one input per
tick, so as to add no latency. Once a single tick of travel exceeds `net.snap_threshold` (40 m/s by default), it keeps two inputs
of margin and stops adjusting: holding back or adding one input would move the vehicle by that whole distance on screen (R-2413).

The first time a player takes the wheel after launching the game would otherwise pay, on the game thread, for loading
the classes of that path. On the first connection to a remote server, a low-priority background thread loads them and
rehearses the prediction logic on made-up data ([ADR-195](../decisions/ADR-195.md)). There is nothing to configure; in
single player, nothing starts.

The client log says so, once per change:

| Line (AXION's logs are in French) | When |
|---|---|
| `AXION : prédiction : monde prédit ouvert pour <véhicule> (entité <n>)` | the player takes the wheel of a predicted vehicle |
| `AXION : prédiction coupée — <cause>` | it turns off, or its cause changes: latency, correction rate, a setting |
| `AXION : prédiction rétablie` | the cause has gone |
| `AXION : prédiction : monde prédit fermé` | the player gets out, or prediction turns off |
| `AXION : prédiction échauffée en arrière-plan : <n> classes, <m> ms` | after the first connection to a remote server; `échauffée en partie`, followed by the causes, if a step failed |

## What can be tuned

- **`axion-server.toml`**: client prediction, kicking a client whose inputs go out of bounds, the experimental
  particle authority. Some options of `axion-common.toml` are imposed on the client by the handshake: the "server"
  column of [`CONFIGURATION.md`](CONFIGURATION.md) marks them.
- **`axion-server-overrides.toml`**: bounded multipliers on materials, definitions and tyres, and block
  mappings, without writing a mod. Its format:
  [`CONFIGURATION.md`](CONFIGURATION.md#axion-server-overridestoml). Clients receive the overridden values with
  the registry; they do not need the file.

## What the server log says

| Line (AXION's logs are in French) | When |
|---|---|
| `AXION : addons de contenu exigés des clients (ADR-165) : {…}` | at startup: each required addon, with its version |
| `AXION : connexion de <joueur> refusée, addons manquants ou d'une autre version : …` | on each refusal, with each addon involved |
| `AXION : surcharge appliquée — …` | at startup and on each `/reload`: the value before and after |
| `AXION : surcharge refusée — …` | at startup and on each `/reload`: the reason for the refusal |
| `AXION : registre rechargé renvoyé à <n> joueur(s) distant(s)` | after a `/reload` |

`/axion status` sums up the state: the `réseau` line (protocol version, size of the registry sent) and the line
for the administrator's overrides (how many were applied, how many refused).

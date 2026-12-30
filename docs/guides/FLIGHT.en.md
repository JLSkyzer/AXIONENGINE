# Flying far and fast: the terrain ahead of a vehicle

A vehicle that flies — or drives — fast crosses in a few seconds chunks that nobody has loaded yet, or even generated.
This guide says what AXION does with the terrain ahead of it, what an administrator sets, and the speed that can be
recommended, **measured** and stated with its conditions. The detail of the rules is in [PHYSICS.en.md](PHYSICS.en.md)
(R-640, R-646 to R-649) and in [ADR-212](../decisions/ADR-212.md).

## What happens ahead of the vehicle

- **The terrain loads ahead of it.** A vehicle driven by a player — or a craft whose mod asks for it — has the chunks
  of its predicted course loaded, turns included, over `world.trajectory.horizon_s` seconds (10 by default), nearest
  first, in a narrow corridor around it (its bounds plus 8 blocks).
- **High up, nothing has to be there.** Above the ground the generator estimates plus `world.terrain.ground_margin`
  blocks (96 by default), outside the build height, or in a dimension declared without terrain, an unloaded section is
  empty: the vehicle hits nothing. With no player on board, AXION then loads only the line of chunks the craft
  will pass through, since Minecraft tracks an entity only in a loaded chunk; with a player on
  board, Minecraft generates their view distance anyway, and AXION still requests the corridor so that it is ready.
- **Faster than generation, it stops.** If the chunk ahead is not ready when it arrives, the vehicle stops just before
  it, with no impact and no damage, and its pilot reads "The terrain ahead is not loaded yet". It moves on as soon as
  the chunk is there — provided its pilot keeps the pedal down: the stop sets its speed to zero and AXION does not
  give it back; a craft launched in one go, with no driver accelerating, stays stopped.
- **It does not vanish.** Where the terrain is loaded but its entities do not tick, AXION carries the passengers itself
  (R-649), a mod's `FakePlayer` included: it follows its seat, and chunks do not start tracking it. And ahead of a chunk where Minecraft would not track the vehicle yet, even high up where nothing would stop it,
  it waits, with the same message, then gets its speed back. While waiting it neither reverses nor turns, even if a mod imposes a
  velocity on it: that is the one it will take when it moves off. The
  `axion.entity.carried_without_tick` and `axion.world.trajectory.follow_hold_ticks` metrics count the two cases.
- **The terrain reaches its pilot in time.** With a player on board, the chunks of the corridor are prepared up to the point
  where Minecraft can send them, and those the craft itself will cross up to the point where it can tick there, before it
  arrives; they tick no extra entity or block. If a chunk is still missing on their side, high up their screen goes on smoothly:
  prediction treats that chunk as empty, above the ground of the neighbouring chunks plus `world.terrain.ground_margin`; lower, it is cut
  until the chunk arrives. Up to 100 m/s, this preparation only starts once the chunk is generated, so as not to
  delay the other craft of the dimension. The player's view follows the craft even when their client goes silent.

## Setting up a server

In `axion-server.toml`:

| Setting | Default | Effect |
|---|---|---|
| `world.trajectory.horizon_s` | 10 | seconds of travel loaded ahead; `0` turns loading off |
| `world.trajectory.chunks_per_vehicle` | 192 | most chunks held ahead of a vehicle; it is what bounds the lead above about 100 m/s |
| `world.trajectory.chunks_per_dimension` | 768 | most chunks held per dimension, all vehicles together |
| `world.trajectory.requests_per_tick` | 4 | most new chunks requested per tick up to 100 m/s; beyond, in proportion to the speed (14 at 350 m/s) |
| `world.trajectory.pending_per_dimension` | 16 | most requested chunks not yet there per dimension, nearest first: Minecraft generates everything requested at the same rank, and a long queue delays the chunk the vehicle is about to reach. Beyond 100 m/s, in proportion to the speed (56 at 350 m/s): too short a queue no longer advances as fast as the craft |
| `world.trajectory.allow_api` | `true` | mods may ask for a pilotless craft's loading |
| `world.terrain.ground_estimate` | `true` | above the estimated ground plus the margin, an unloaded section is empty |
| `world.terrain.ground_margin` | 96 | margin above the estimated ground, in blocks; raise it on a server with tall towers |

A dimension without terrain (void, space) is declared in `axion-server-overrides.toml`:

```toml
[dimensions."mymod:orbit"]
terrain = "none"
```

or by its mod (`PhysicsService.setDimensionTerrain`, or `{"schema": 3, "terrain": "none"}` in
`axion/dimensions/orbit.json`).

## The recommended top speed

**Measurement of 2026-12-25**, with R-649, one flight per cell: dedicated server alone on a NucBox M7 Ultra, fresh Overworld, view
distance 10, no optimisation mod; the test vehicle (388 kg) is held at its speed for 30 s, at 300 blocks, and carries its player
itself, with no client. "Low" and "high" have the meaning given below.

| Speed | Low: distance share | Low: ticks waiting | High: distance share | High: ticks waiting |
|---|---|---|---|---|
| 40 m/s (144 km/h) | 99% | 4 of 600 | 96% | 21 of 600 |
| 100 m/s (360 km/h) | 66% | 202 of 600 | 61% | 234 of 600 |
| 160 m/s (576 km/h) | 34% | 391 of 600 | 36% | 384 of 600 |

On that machine, 40 m/s goes through with hardly any waiting; at 100 m/s the vehicle waits for generation more than a third of
the time. Speeds between 40 and 100 m/s were not flown on it.

**The following, older measurement is optimistic**: it put the player back on the vehicle itself every tick, which hid that a fast
vehicle lost its driver, and it counted the distance covered in chunks where Minecraft was not tracking the vehicle. It has not
been redone on its machine.

Measured on 2026-12-17 by `MesureVol` (development content, `AXION_MESURE_VOL`): development dedicated server, fresh
Overworld (`normal`), Ryzen 7 5800X (8 cores, 16 threads), no optimisation mod, view distance 10; the test vehicle (a
388 kg buggy), simulated by physics, held at constant speed for 30 s over a never-generated strip, at 300 blocks, a
simulated player at the wheel — a real server player that Minecraft tracks and around which it generates its view
distance, but with no client. Default settings above. "Low": the corridor loads as it would just above the terrain
(ground estimate off); "high": flying without terrain applies. The distance share is the distance covered over that of
a flight with no stop.

| Speed | Low: distance share | Low: stops | High: distance share |
|---|---|---|---|
| 20 m/s (72 km/h) | 100% | 0 | 100% |
| 40 m/s (144 km/h) | 99% | 3 | 100% |
| 60 m/s (216 km/h) | 99% | 2 | 99% |
| 80 m/s (288 km/h) | 99% | 2 | 96% |
| 100 m/s (360 km/h) | 98% | 2 | 87% |
| 120 m/s (432 km/h) | 94% | 4 | 95% |
| 160 m/s (576 km/h) | 89% | 21 | 69% |

The first stops fall within the first 80 blocks: the test vehicle starts at full speed, without accelerating, before its
corridor is loaded. High up, the guard never stops it: the loss comes from the server itself, whose ticks get longer
(95th percentile from 47 to 109 ms between 100 and 160 m/s) while Minecraft generates the player's view distance; the
precise cause is not established.

**Recommendation drawn from this older measurement, to be confirmed: 80 m/s (288 km/h)** over fresh terrain, without optimisation mods, view
distance 10; up to 120 m/s (432 km/h), the flight loses a few percent of its distance in short stops; at 160 m/s
(576 km/h), a tenth to a third. Over already generated terrain: not measured in flight (the only measurement is the
latency, 1.2 to 1.4 s for 192 already generated columns requested at once, ADR-212, slice 1).

**Not measured**: with a real client (rendering, chunk sending), another machine, a view distance of 12 or more, several
vehicles at once, world optimisation mods (C2ME and its ports), Killian's generation mod once released, a mod
generator. These cases are reported as not measured until they are; the computed reference of 130 to 195 km/h, view
distance 12, has not been flown.

# Making a craft fly

A plane, a glider, a hydrofoil: AXION has no "plane system". Your craft flies because you give it **lifting
surfaces** — a wing, a tailplane, a fin — and thrust. At every moment and at the point of each surface, the engine
computes what the air does to it. This page explains how to declare them (schema 18,
[ADR-214](../../decisions/ADR-214.md)).

!!! info "What this page does not say yet"
    The example airship does not exist yet (the hot-air balloon does, section 8). Recommended speeds depending on terrain
    loading are only written where they were **measured in flight** (section 14): the other cases are said to be not
    measured.

## 1. A lifting surface

A surface is attached to a **node** of your model, and that node's frame is what matters:

- its **+Y** is the **normal**: the side it lifts towards when the air comes from below;
- its **−Z** is the **chord**: the front of the surface, like the front of any vehicle;
- its **+X** is the **span**: air sliding along it does not lift.

For a fin (the vertical tail surface), rotate its node in Blender so that its +Y faces sideways.

```json
"schema": 18,
"aero": {
  "drag_coefficient": 0.35, "frontal_area": 0.9,
  "surfaces": [
    { "name": "aile_g", "node": "aile_g", "area": 4.3,
      "foil": { "cl_alpha": 5.5, "alpha_zero": -2, "stall_angle": 14, "cd0": 0.015, "induced_drag": 0.05 } }
  ]
}
```

| Field | What it is |
|---|---|
| `name` | its unique name; sources and tuning use it (`surface.aile_g.lift`) |
| `node` | the node that carries it: its point of application and its frame |
| `area` | its area, in m² (1 block = 1 m) |
| `foil` | its **profile**: how it lifts and drags depending on the **angle of attack** (below) |
| `control` | its **control surface**, if it deflects (section 3) |

At most thirty-two surfaces per vehicle.

## 2. The profile

The **angle of attack** `α` is the angle between the chord and the oncoming air. The profile says how much the
surface lifts (`cl`) and drags (`cd`) at each angle. Lift is `½ · ρ · v² · area · cl`, perpendicular to the relative
wind, and drag `½ · ρ · v² · area · cd`, along it; `ρ` is the air density at the surface's altitude, or the water's if
the surface is in it. Both forces act **at the surface's point**: a wing lifting more on one side rolls the craft, a
tailplane lifting downwards raises the nose.

You can give the profile in two ways.

**By its parameters** — the simplest:

| Parameter | What it is |
|---|---|
| `cl_alpha` | the lift slope, per radian (around 5 to 6 for a wing; ]0; 20]) |
| `stall_angle` | the **stall** angle, in degrees, counted from `alpha_zero` (1 to 60) |
| `cd0` | the drag at zero lift (0 to 2) |
| `alpha_zero` | the angle at which the surface lifts nothing, in degrees; 0 for a **symmetric** surface, negative for a cambered wing that already lifts when level (−30 to 30, 0 if absent) |
| `induced_drag` | the drag that comes with lift: `cd = cd0 + induced_drag · cl²` (0 if absent) |

Past the stall, lift collapses within two degrees, then the surface behaves like a flat plate: that is the stall the
pilot must avoid.

**By a table** — for a real airfoil whose curves you have:

```json
"foil": { "table": [[-180, 0, 1.2], [-12, -1.1, 0.06], [0, 0, 0.01], [12, 1.1, 0.06], [20, 0.6, 0.5], [180, 0, 1.2]] }
```

Each row is `[angle in degrees, cl, cd]`, from −180 to 180, angles strictly increasing, 2 to 64 rows. Between two
rows the value is interpolated. The stall lies between the angles of the smallest and largest `cl`. A table together
with parameters is refused.

## 3. Control surfaces

A surface can **deflect**: an aileron, an elevator, a rudder, a flap.

```json
"control": { "input": "pitch", "gain": -1, "rate": 80, "max_deflection": 20, "effectiveness": 0.5 }
```

| Field | What it is |
|---|---|
| `input` | what the pilot commands: `pitch` (nose up positive), `roll` (right side down positive) or `yaw` (to the right positive) — see a seat's `controls` |
| `source` | or a **source**: a flap driven by a variable, `"var.flaps"`; one of the two, not both |
| `gain` | from −1 to 1 (1 if absent): the direction. The left and right ailerons have **opposite** gains |
| `rate` | the deflection speed, in degrees per second |
| `max_deflection` | the largest deflection, in degrees (0 to 90) |
| `effectiveness` | the part of the surface that deflects, 0 to 1 (1 if absent): a control surface is often only one edge of the wing |

A positive deflection lowers the trailing edge and increases lift. For **pulling the stick to raise the nose**, the
elevator, behind the centre of mass, must lift downwards: its `gain` is −1.

## 4. What your dashboard can read

| Source | What it is |
|---|---|
| `surface.<name>.deflection` | the deflection, in radians: the track that turns the drawn control surface |
| `surface.<name>.alpha` | the angle of attack, in radians, deflection included |
| `surface.<name>.lift` | the lift, in newtons (negative towards the underside of the surface) |
| `surface.<name>.stalled` | 1 if the surface is stalled: the stall warning |
| `body.airspeed`, `body.angle_of_attack` | the airspeed and the fuselage's angle of attack |

A track that turns the drawn control surface about its span:

```json
{ "node": "profondeur_vue", "channel": "rotation", "axis": "x", "source": "surface.profondeur.deflection", "scale": 1 }
```

## 5. Tuning a surface live

Each surface has two **instance parameters**, factors from 0 to 4, 1 by default: `surface.<name>.lift` and
`surface.<name>.drag`. Icing from a weather mod, flaps from an upgrade, a damaged wing: a mod changes them like any
tuning (see [Tune a vehicle](regler.md)). Renaming a surface in a new revision (`migrations[].rename.surfaces`) carries
its tuning along.

## 6. The example

`axion:example/plane` is a small plane on skids: two half-wings that double as ailerons, an elevator, a fin on a
rotated node, a propeller at the nose. Its definition and the script that generates its model
(`tools/assets/exemple_avion.py`) are in the repository.

!!! warning "Before schema 18"
    In schemas 1 to 17, a surface (`node`, `area`, `cl`, `cd`, no name) keeps the old law: a constant lift whatever
    the angle of attack, and its drag counted at the vehicle's centre. Move to schema 18 for angle of attack, stall
    and control surfaces.

## 7. Flying the example from the keyboard

Right-click the fuselage to get in. W, S and the other movement keys are the game's; the numeric keypad, `Z` and `V` are
the **witness addon's** keys, because AXION provides no keys ([Input: your keys](entrees.md)) — install it, or provide
your own. They are rebindable in the game options:

| Key | Effect |
|---|---|
| W (forward) | full throttle; released, the propeller stops |
| S (back) | the propeller reverses, at 40 %: it brakes |
| Keypad 2 / 8 | pitch up / pitch down |
| Keypad 4 / 6 | bank left / right |
| Keypad 7 / 9 | yaw left / right |

The dashboard shows airspeed. Its angle-of-attack and stall gauges show “—” on the client: this is a known engine
defect (see ADR-214), `surface.<n>.*` sources are not read there yet.

1. Hold W. The plane runs straight on its skids.
2. Around 28 m/s, pull up with short taps. It leaves the ground around 30 m/s, after about 165 blocks: it needs flat,
   clear ground.
3. Climb, then let go. Dose pitch with short taps: a held key drives the elevator to its stop.
4. To turn, bank about twenty degrees, let go, then level with the opposite key.
5. Release W: it glides.
6. About 8 blocks up, a few short pull-up taps: the flare.
7. On the ground, hold S: it stops.

What a test flight in game measured (automatic pilot using the same keys, no wind): 36.8 m/s at most, 24.5 blocks high,
26° of bank, touchdown at 25 m/s and −2 m/s vertical, then a 72-block slide. These are the figures of that flight, not
the limits of the plane.

**Or with the mouse.** The "mouse mode" key (`Z` in the witness addon) switches to the [free mouse](vehicule.en.md#mouse-piloting): you show where to go and the plane turns
there from 10 m/s up, banking about 65° at most in a U-turn. Again: the mouse in a circle, whose cursor is the stick (`V` recentres
it). Once more: the keyboard alone. W stays yours in all three.

## 8. Lighter than air: balloons and hot-air balloons

A balloon has no wing: it floats in the air like a cork in water. Declare its **envelopes** (schema 18, sixteen at
most, on a vehicle — `kind: vehicle`, with or without a seat):

```json
"envelopes": [
  { "name": "ballonnet", "node": "haut", "volume": 120, "gas_density": 0.164 },
  { "name": "enveloppe", "node": "enveloppe", "volume": 1500,
    "hot_air": { "command": "vehicle.throttle", "heat": 4.0, "cooling": 45, "max_temperature": 380 } }
]
```

| Field | What it is |
|---|---|
| `name` | its name, unique: sources and tuning (`envelope.enveloppe.temperature`) |
| `node` | the node where it pushes, at the centre of the envelope: above the centre of mass, the balloon rights itself |
| `volume` | its volume, in m³ (from 0 excluded to 10⁶) |
| `gas_density` | a **lifting gas**, its density in kg/m³ (helium 0.164, hydrogen 0.084) |
| `hot_air` | or **hot air**: `command`, the source that opens the burner (0 to 1, here the throttle); `heat`, degrees gained per second with the burner open; `cooling`, the time in seconds to return to the outside air; `max_temperature`, in kelvins, which it never exceeds |

Each envelope pushes up by `(ρ_air − ρ_gas) · volume · g`, at the point of its node. `ρ_air` is the air density **at the
node's altitude**: it drops as you climb if your dimension declares its air (`scale_height`, see
[a dimension's environment](../../decisions/ADR-214.md)), and a mod's weather zone changes it. A gas balloon therefore
climbs to the altitude where its lift equals its weight, then floats there. In Minecraft's standard air, with no air
declared, the density is the same everywhere: it keeps climbing while it is lighter, with no ceiling.

Hot air is less dense than the outside air: `ρ_gas = ρ_air · T_air / T`. Burner open, `T` rises; closed, it falls back
towards the air's (288 K by default). To know whether your hot-air balloon will take off, compare its mass with what
the envelope carries at its maximum temperature: `1.225 · (1 − 288 / max_temperature) · volume` kilograms.

What your dashboard can read:

| Source | What it is |
|---|---|
| `envelope.<name>.temperature` | the temperature of its gas, in kelvins |
| `envelope.<name>.lift` | its lift, in newtons (negative if it weighs; 0 in water) |
| `body.vertical_speed` | the variometer |

`envelope.<name>.volume` is an **instance parameter**, in m³: a punctured envelope, a ballonet being inflated. Ballast
is mass (`physics.mass`, or a carried load). An envelope under water no longer lifts in the air: the hull's buoyancy is
what counts.

!!! note "Not yet"
    An envelope only exists on a vehicle. The example airship is not done yet. (The hot-air temperature is saved since
    slice 6: a reloaded hot-air balloon keeps its heat, key `axion:temperatures`.)

The `axion:example/balloon` example is a hot-air balloon: climb into the basket with a right click, hold **W** to open
the burner. It should leave the ground after about a dozen seconds (a calculation, not yet measured in game); let go, it cools and comes back down. Its definition and
the script that generates its model (`tools/assets/exemple_montgolfiere.py`) are in the repository.

## 9. In water: rudder and dive planes

The surface law does not change in water: the flow is the point's velocity relative to the **medium** that covers it, and
the density is that medium's. A surface below the water therefore lifts with `ρ = 1000 kg/m³` instead of 1.225: at
equal incidence, eight hundred times as much. Nothing more to declare: a rudder, a dive plane, a keel fin, a hydrofoil are
`aero.surfaces[]` like a wing.

- **A rudder** is a vertical surface (its node rotated −90° about Z: the normal points to the boat's right) at the
  stern, deflected by `"control": { "source": "vehicle.steer", "gain": -1, ... }` or by `"input": "yaw"`. A positive
  deflection lifts toward the normal, so it pushes the stern toward the normal's side and turns the boat the other
  way; `gain` −1 makes the boat turn right when the steering is positive (right).
- **A dive plane** is a horizontal surface, at the bow (gain +1) or at the stern (gain −1), deflected by
  `"input": "pitch"`: pulling the stick back raises the nose.
- In air they lift with the density of air; a surface that leaves the water therefore loses its lift as it emerges (the
  medium is judged at the surface's point).
- The stall (`stall_angle`) is the same; a hull that drifts sideways at 1 m/s stalls its rudder.

The `axion:example/submarine` example carries two dive planes at the bow (pitch) and a rudder at the stern (steering),
drawn by `surface.<name>.deflection` tracks; the `axion:example/canoe` example steers its thrust instead of carrying a
rudder (see [Thrusters](vehicule.md#thrusters)).

## 10. Propellers in the air and the rotor

A thruster that declares `"medium": "air"` (schema 18) pushes according to the air it moves: its thrust is
`max_thrust · ρ / 1.225`, where `ρ` is the air density **at its node's position**. Higher up, in the thin air of a
dimension that declares its air, the propeller pulls less; in a mod's weather zone it follows the zone. Without `medium`
nothing changes. `advance_speed` applies as in water: thrust falls when the aircraft goes faster than the propeller
can push it.

One key goes on any air thruster:

| Key | What it is |
|---|---|
| `inlet_curve` | up to six points, `[air speed, factor]`: thrust is multiplied by the factor read at the speed of the air through the disc, along the axis. A ramjet does not push at standstill: `[[0, 0], [40, 1]]` |

### The rotor

A thruster that carries a `rotor` block becomes a helicopter rotor. It requires `diameter` (the disc, in blocks):

```json
{ "name": "rotor", "node": "rotor", "drive": "direct", "axis": [0, 1, 0], "max_thrust": 9000,
  "response": 0.8, "medium": "air", "diameter": 6.0, "reaction_torque": -250,
  "rotor": { "max_tilt": 10,
             "cyclic": { "pitch": { "gain": 1 }, "roll": { "gain": 1 } },
             "ground_effect": [[1, 1.25], [3, 1.1], [6, 1.0]] } }
```

- **Collective** is the thruster's command: the pilot's throttle by default (`command` to read it elsewhere).
  `response` sets how slowly the thrust follows.
- **Cyclic** tilts the thrust axis up to `max_tilt` degrees (45 at most). `pitch` leans the thrust rearwards, `roll`
  to the right; each reads the pilot's pitch or roll (`gain` from −8 to 8, negative to reverse) or a `source` from your
  dashboard (−1 to 1) — one or the other, not both. The rotor sits above the centre of mass, so its tilted thrust makes
  a moment: that is what leans the cabin.
- **Ground effect**: a `[height, factor]` table (six points at most). The engine casts a ray along the axis against
  fixed blocks and colliders only, as far as the last point; thrust is multiplied by the factor at the height found,
  and by the last point's factor if nothing is in reach.
- **Reaction torque** (`reaction_torque`, signed) turns the cabin around the rotor's axis. With nothing to counter it
  the helicopter spins; add a **tail rotor**, a transverse thruster whose `command` is `vehicle.yaw`, as the example does.
- **Autorotation**: a `drive: shaft` rotor that the air crosses from below (the helicopter descends) receives a torque
  `autorotation · ρ/ρ₀ · descent speed`, which spins it with the engine off. `autorotation` is a factor of yours
  (0 excluded to 10⁶); tune it in game.

**What your dashboard reads from it** (schema 18): `thruster.<n>.collective`, the command applied to the pitch, −1 to 1,
negative in reverse thrust; `thruster.<n>.tilt_pitch` and `tilt_roll`, the disc's tilt in radians, bounded by `max_tilt`: a
track on `rotation` leans the drawn rotor. A thruster without a cyclic has no tilt.

**The speed of a propeller or rotor** (schema 22): `thruster.<n>.rpm` gives the revolutions per minute of the shaft that
drives the thruster, in steps of 2, negative when it turns backwards. It reads with the engine off: a rotor in autorotation
shows its true speed, which `engine.rpm` does not. Every player sees it, not only the pilot. It only exists for a
`drive: shaft` thruster: a `drive: direct` one has no shaft, a track that would read its speed is ignored, and the log
says so. All the shaft thrusters of a
craft share the same shaft, hence the same speed. In Java, `VehicleView.thrusterRpm("helice")` returns the same value, empty
for a direct or unknown thruster. The example submarine `axion:example/submarine` displays it:

```json
{ "name": "helice", "kind": "text", "source": "thruster.helice.rpm", "unit": "rpm" }
```

The `axion:example/helicopter` example: right-click the cabin to board; **W** raises the collective, **S** lowers it,
the witness addon's numeric keypad tilts the cyclic (2 / 8 pitch, 4 / 6 roll) and its keys 7 / 9 drive the tail rotor. Its maximum thrust
(9,000 N) exceeds its weight (600 kg, 5,886 N): a calculation, not a flight measurement; tune it to taste. Its
definition and model (`tools/assets/exemple_helicoptere.py`) are in the repository.

!!! note "Not yet"
    The rotor and its commands are not saved (the cyclic is re-read from its source).


## 11. Heat and intake

An engine or thruster that works heats up, and a hot engine no longer gives what it gave. The `thermal` block (schema 18)
goes on `powertrain.engine` and on any thruster:

```json
"thermal": { "cooling": 40, "airflow_cooling": 0.05,
             "heat": [[0, 0], [1, 60]],
             "power": [[300, 1.0], [900, 0.8], [1300, 0.4]],
             "crank": [[250, 4.0], [300, 1.0]] }
```

- **`cooling`** (required, in seconds): the time the temperature takes to return to that of the air around the root
  body. **`airflow_cooling`**: each m/s of air over the body shortens it (`τ = cooling / (1 + airflow_cooling · v)`).
- **`heat`**: pairs `[load, kelvins per second]` (six at most, load from 0 to 1). An engine's load is the one it carries,
  **and only while it runs**: a stalled engine does not heat; a thruster's is `|thrust| / max_thrust`.
- **`power`**: pairs `[temperature in K, factor]` (0 to 4) that multiply the engine's torque or the thruster's thrust.
  Without a table, the factor is 1. Engine braking does not depend on it.
- **`crank`**, on the engine only: pairs `[temperature, seconds]`, the starter time at that temperature. A cold engine
  takes longer to start.

A table's x values strictly increase; beyond its ends it is flat. A vehicle nothing woke is brought back to the air in one
step when it wakes, for the time it slept. **What your dashboard reads**: `engine.temperature`, `thruster.<n>.temperature`
(in K), and `VehicleView.engineTemperature()` for a controller. **What is saved**: the temperature of the engine, of each
thruster and of each hot-air envelope, by name (`engine`, `thruster.<name>`, `envelope.<name>`): a reloaded hot-air
balloon keeps its hot air.

### Intake

A thruster that declares `intake` pulls what passes in front of it toward itself:

```json
"intake": { "length": 6, "half_angle": 30, "pull": 60, "radius": 1.0, "exhaust_speed": 25 }
```

The cone starts at the thruster's node (`node` picks another) and opens along its axis, over `length` blocks (32 at most)
and `half_angle` degrees. Any entity inside gets an acceleration of `pull` blocks/s² (0 to 200) at full thrust, zero at the
tip of the cone, toward the entrance. What reaches the entrance disc, of `radius` blocks (shorter than the cone), is
**swallowed**: an item passes through and comes out behind, at `exhaust_speed` blocks/s (20 by default); a living being is
held at the entrance, unharmed. Ingestion damage is not done (CAP-94).

A mod sees each swallowing through `ContentRegistrar.registerThrusterIngestListener`: `ingesting(assembly, thruster, entity)`
returns true to **refuse** (the entity stays pulled, without passing through); that is where a mod decides to hurt,
destroy or return something else. The source `thruster.<n>.ingested` counts what the thruster swallowed at the last tick.
The server examines at most `physics.intake_max_entities` entities (64) per tick and per assembly. Intake is not
predicted: these are Minecraft entities, which only the server moves.

!!! note "Not yet"
    No film of heat or intake, and no client test: the heating figures of a definition are for you to tune in game, none
    is measured here.


## 12. The wake

A vehicle that drags leaves a **wake** behind it: a cylinder along its velocity relative to the air, where another vehicle's
drag drops. You declare nothing for slipstreaming to work — any vehicle with `aero.drag_coefficient` and
`aero.frontal_area` leaves one, derived from its footprint. To tune it:

```json
"aero": {
  "drag_coefficient": 0.3, "frontal_area": 2.0,
  "wake": { "length": 20, "radius": 2.5, "reduction": 0.4, "downforce": 0.5 }
}
```

- `length` (blocks, 64 at most) and `radius` (blocks, 16 at most): zero, or absent, they are derived from the root body's
  footprint (radius of a disc with the area of its two smallest extents; length, three times its largest).
- `reduction` (0 to 1): the share of drag a vehicle loses **at the origin** of the wake; it falls in a straight line to
  nothing at the end. 0.3 when absent (a starting value, not measured in flight); **0 turns the wake off**.
- `downforce` (0 to 1, 0 when absent): the share of that reduction that the downforce (`downforce_front`,
  `downforce_rear`) of a vehicle in the wake also suffers.

Several wakes compose (`1 − Π(1 − rᵢ)`), but at most `physics.wake_max_per_body` (4) count per vehicle: those nearest their
origin. A vehicle never feels the wake of its own assembly, and under 1 m/s relative to the air it leaves none. **What your
dashboard reads**: `body.wake`, from 0 (out of any wake) to 1.

!!! note "Not yet"
    No film of the wake. In a client's predicted world a neighbouring vehicle is only a proxy: its wake is not replayed there
    (the predicting client only sees it from the server). No reduction figure is measured in flight.

## 13. Dropping and launching

A load you drop, a craft you launch, **keep their carrier's velocity**: the carrier's velocity at the attachment point,
`v + ω × r` — a banking aircraft releases its bomb with its rotation too. The engine only removes the joint; each body
keeps the velocity it had.

```java
// Drop: collision with the carrier is switched off until their boxes are clear.
aircraft.attachments().detach("bay", Release.noCollisionUntilClear());

// Launch: the craft appears at the carrier's velocity at that point, plus 30 m/s straight ahead.
api.assemblies().spawn(level, missile, worldPoint, rotation,
        Launch.from(aircraft, new Vec3(0, -1, 2)).impulse(new Vec3(0, 0, 30)));
```

- `Release.noCollisionUntilClear()` asks the engine to ignore contact between the two assemblies; **the engine lifts the
  exception itself**, once their bounding boxes — the carrier's grown by `margin` blocks — are disjoint for `clearTicks`
  consecutive ticks, or after `maxTicks` ticks. Starting values, not measured: 0.5 block, 5 ticks, 200 ticks;
  `withMargin`, `withClearTicks`, `withMaxTicks` tune them. `Release.plain()` leaves collision alone.
- `Launch.impulse` adds **a velocity, in m/s**, in world space (the mass of a craft that does not exist yet is not known).
  The craft also takes the carrier's rotation. `Launch.release(...)` changes the collision rule.
- `r` starts at the carrier's root-body origin, not its centre of mass: the difference is not counted.
- The trajectory of a drop and the manoeuvres of a launched craft stay with your mod.
- A predicting client receives the excluded pair with the assembly's state: it does not see it reopen before the server.

!!! note "Not yet"
    No film of the drop, no two-client test. The starting margin, ticks and duration have not been measured.

## 14. What test flights showed

Three craft flew in game, from an autopilot that presses a player's controls — in a GameTest, on the development server,
in a flat world — built from **models the repository does not ship** (licence not verified): a light propeller plane, a
two-engine jet fighter, a light helicopter. Their definitions use only the fields of this guide, with no code specific to a
craft; only the numbers change. These are the figures of **those flights**, not the limits of those craft.

| Test craft | What the flight gave |
|---|---|
| Light plane: 1,100 kg, 2,800 N propeller, two half-wings of 16.2 m² in all | takes off at 33 m/s after a 545-block roll; climbs to 26 m, 39 m/s at most; turns (24° of roll at most), returns, lands and stops: 82 s |
| Fighter: 20,000 kg, two 79 kN engines, 56 m² of wing | takes off at 105 m/s after 1,430 blocks (a long take-off: that is the test definition, to be retouched — it has no flaps); climbs to 58 m, 119 m/s at most, 23° of roll at most; lands and rolls about 1,400 blocks before stopping |
| Light helicopter: 17 kN main rotor, tail rotor, pedals | lifts off at the collective (0.63 of the thrust for a hover), climbs to 17 m at most, hovers near 12 m, moves forward at 21 m/s tilting its rotor 12°, brakes, descends and lands |

**What had to be tuned, and what you will meet**:

- **Control direction**: on a plane with its nose toward −Z, left aileron `+1` and right `−1`, elevator `−1`, fin `−1`
  (see section 3); a reversed sign turns the craft over at the first stick input.
- **The stick**: an input in `controls` is −1, 0 or 1 on a keyboard. A craft with a powerful control surface then swings around
  the wanted attitude. Three remedies, which add up: a gamepad or a joystick ([read with nothing to
  declare](vehicule.md#gamepad-and-joystick)); a `return` axis on `pitch` and `roll`, whose key ramps the command up instead
  of throwing it to the stop; and the control power itself (`effectiveness`, `max_deflection`).
- **The trim**: a craft that makes you hold the stick in level flight is trimmed with a `trim` axis
  ([vehicule](vehicule.md#trim)).
- **An autopilot** (yours, through the API or a source) acts late on what it reads. Holding the heading with the rudder,
  undamped, rolled the 20 t plane over from 2 ticks of delay on a keyboard; holding it **by banking** (a roll target from the
  heading error) and subtracting the angular rate from the error held up to 4 ticks.
- **The centre of mass**: `physics.center_of_mass` sets the ground attitude and the pitch stability; foils and nodes sit in
  the model's frame.
- **The helicopter**: a rotor's collective reads `vehicle.throttle` (or a source); on a keyboard `W` is 0 or 1. To
  hold the 0.63 of a hover, give the seat a `progressive` axis on `throttle`: the key raises the lever, and it stays where
  you let go; a trigger or a stick grades it too.

**The top speed this guide can recommend.** Terrain loading bounds a craft's speed, whatever its shape;
[FLIGHT.md](../FLIGHT.en.md) gives the measurement. Three cases, said as they are:

| Case | Advised speed | Measurement conditions |
|---|---|---|
| Without a world-optimisation mod | **80 m/s (288 km/h)** on fresh terrain | measured in flight on 2026-12-17 (`MesureVol`, dedicated server, fresh Overworld, Ryzen 7 5800X, view distance 10, test vehicle simulated at held speed, simulated player at the wheel); up to 120 m/s the craft loses a few percent of its distance in short stops; at 160 m/s, a tenth to a third |
| With named optimisation mods (C2ME and its ports) | **not measured** | none was installed for a flight measurement |
| With Killian's generation mod | **not measured** | it is not out |

The test fighter reaches 119 m/s: it exceeds the advised speed of the first case. Its test flights play in a flat world,
where the test loads the terrain ahead of the craft itself: **they do not measure** terrain loading, and do not apply to it.
Still not measured (FLIGHT.md): a real client, another machine, a view distance of 12, several vehicles, already generated
terrain.

**What it costs** (measured, `cargo run --release -p ax-physics --example charge_air`, development mini PC, two runs on
2026-12-23, other programs may have been running: nothing isolates the cores). A convoy of vehicles each a two-metre cube,
with no wheel or engine, 30 s of steps at 60 Hz (the physics step alone, no Java): for **100 vehicles**, 0.11 ms per step
with no surface or wake; 0.19 ms with six lifting surfaces per vehicle (about 0.8 µs more per vehicle, 0.13 µs per
surface); 0.13 ms with a wake per vehicle; 0.21 ms with both. **Not** measured: the Java cost of a surface (reading
sources, sending), that of rotors, envelopes and intake (an entity query of the world per tick), environment zones.

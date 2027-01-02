# Declare a vehicle, wheeled or not

An AXION vehicle is a **3D model** and a JSON **definition** (`"kind": "vehicle"`) that says which nodes of the model are
wheels, what drives them and who drives it. No Java is needed: the engine is the same for every vehicle, everything is
set in the file.

Before this page: [your first addon](premier-addon.md) (the folder, `registerFolder`, `/axion spawn`). Model formats are
detailed in [3D models](../ASSETS.md).

## What the engine simulates

- The **body** is a rigid body: its shape comes from the model's **colliders**, its mass from `physics.mass`.
- A **wheel is not a body**: it is a ray cast downwards from its mount, which holds the body up through a spring and a
  damper, then a **tire** that transmits traction, braking and grip. Colliders placed on a wheel are removed: the ray
  stands for them.
- The **engine**, the automatic clutch, the gearbox, the differential, the brakes, the steering and the air are computed
  on the server.
- A vehicle **without a driver** pulls its handbrake (parking brake).

Impacts, damage and deformation are those of milestone M6, which is under way: a definition declares `parts` and a
`deformation` block, and the engine runs them ([Impacts and damage](../DAMAGE.en.md), [Making a model
deformable](../DEFORMATION_COMPILER.en.md)); the acceptance run that plays them in game is still to do. Breaking and
detaching parts come with the next milestone.

## 1. Prepare the model

The format is **glTF 2.0 or GLB**. An OBJ or STL file has no hierarchy and no per-node position: all its wheels would sit
at the origin, so it does not suit a vehicle.

| Rule | Why |
|---|---|
| 1 unit = 1 block = 1 m | AXION converts nothing |
| **`-Z` is forward**, `+X` right, `+Y` up | a wheel is "front" if it is ahead of the center of mass |
| `Y = 0` where the wheels touch the ground | the model shows the vehicle **at rest** |
| One node per wheel, **its origin at the wheel center** | that is the position the engine reads, and the center of rotation on screen |
| One node per seat, steering wheel, moving part | to name them in the definition |
| ASCII names, no spaces, `snake_case`, unique | the definition quotes them as they are |

In Blender, the glTF export converts the axes: build the car **facing `+Y`** (up being `+Z`) and it comes out facing `-Z`.
Apply transforms (`Ctrl+A`) and modifiers before exporting. A non-uniform scale that separates a wheel from its body is
refused.

AXION's example buggy (`axion:models/example/buggy.glb`) follows these rules:

```text
buggy
├── chassis
│   ├── carrosserie ── capot, phares
│   ├── chassis_collider      "convex" collider
│   ├── siege_conducteur      seat
│   ├── volant                steering wheel
│   └── attelage              socket
├── roue_avant_gauche         (-0.7, 0.30, -0.90)   front left
├── roue_avant_droite         ( 0.7, 0.30, -0.90)   front right
├── roue_arriere_gauche       (-0.7, 0.30,  0.90)   rear left
└── roue_arriere_droite       ( 0.7, 0.30,  0.90)   rear right
```

The wheel height (0.30) is their radius.

### Colliders

A node whose `extras` carry `{"axion": {"role": "collider", "shape": "..."}}` gives a collision shape, from its mesh
(which is not drawn). In Blender, it is a **custom property** named `axion` on the object, exported with the glTF "Custom
Properties" option.

| `shape` | Shape |
|---|---|
| `convex` | the convex hull of the mesh vertices |
| `auto_box`, `auto_sphere`, `auto_capsule` | the enclosing box, sphere or capsule (Y axis) |
| `auto_compound` | the boxes of the child nodes, together |
| `auto_convex` | a convex decomposition of a concave mesh |

A moving body never has a concave mesh. Without any collider the vehicle hits nothing: add at least one. Without a
collider node, a `<model>.axion.json` file may ask for one for the whole model (see
[3D models](../ASSETS.md#compilation-options)).

## 2. The complete definition

A buggy with an automatic gearbox, four wheels, rear-wheel drive, ignition and headlights. Put it in
`src/main/resources/axion/definitions/my_buggy.json`; with `registerFolder("axion/")` (the witness addon does it), its id
is `<your_modid>:my_buggy`. Node names are those of AXION's example model, which is in French.

```json
{
  "schema": 12,
  "asset": "axion:models/example/buggy.glb",
  "kind": "vehicle",

  "physics": { "mass": 420.0, "center_of_mass": [0.0, 0.45, 0.0] },

  "wheels": [
    { "node": "roue_avant_gauche", "radius": 0.30, "width": 0.22, "mass": 12.0, "axle": "avant",
      "suspension": { "rest_length": 0.25, "max_travel": 0.18, "stiffness": 25.0, "damping_compression": 2.0,
                      "damping_rebound": 2.5, "max_force": 20000.0, "anti_roll": 3.0 } },
    { "node": "roue_avant_droite", "radius": 0.30, "width": 0.22, "mass": 12.0, "axle": "avant",
      "suspension": { "rest_length": 0.25, "max_travel": 0.18, "stiffness": 25.0, "damping_compression": 2.0,
                      "damping_rebound": 2.5, "max_force": 20000.0, "anti_roll": 3.0 } },
    { "node": "roue_arriere_gauche", "radius": 0.30, "width": 0.22, "mass": 12.0, "axle": "arriere",
      "suspension": { "rest_length": 0.25, "max_travel": 0.18, "stiffness": 25.0, "damping_compression": 2.0,
                      "damping_rebound": 2.5, "max_force": 20000.0 } },
    { "node": "roue_arriere_droite", "radius": 0.30, "width": 0.22, "mass": 12.0, "axle": "arriere",
      "suspension": { "rest_length": 0.25, "max_travel": 0.18, "stiffness": 25.0, "damping_compression": 2.0,
                      "damping_rebound": 2.5, "max_force": 20000.0 } }
  ],

  "powertrain": {
    "engine": { "torque_curve": [[0, 0], [1200, 150], [2500, 170], [4000, 120], [4500, 80]],
                "idle_rpm": 850, "max_rpm": 4500, "inertia": 0.3, "braking_torque": 35.0,
                "starter": { "time": 1.2, "variable": "contact" } },
    "transmission": { "type": "automatic", "gears": [-3.0, 0.0, 3.0, 1.9, 1.3, 0.95], "final_drive": 3.4,
                      "auto_shift_up_rpm": 3800, "auto_shift_down_rpm": 1600 },
    "differential": { "type": "limited_slip", "lock": 0.4 },
    "drive_wheels": ["roue_arriere_gauche", "roue_arriere_droite"],
    "traction_control": { "enabled": true, "slip_threshold": 0.2 }
  },

  "steering": { "max_angle": 0.6, "speed": 3.0, "return_speed": 4.0, "speed_sensitivity": 0.5, "ackermann": 1.0,
                "steered_wheels": ["roue_avant_gauche", "roue_avant_droite"] },

  "brakes": { "max_torque_front": 1200.0, "max_torque_rear": 800.0, "handbrake_torque": 1500.0,
              "handbrake_wheels": ["roue_arriere_gauche", "roue_arriere_droite"],
              "abs": { "enabled": true, "slip_threshold": 0.15 } },

  "aero": { "drag_coefficient": 0.5, "frontal_area": 1.4 },

  "seats": [
    { "name": "conducteur", "node": "siege_conducteur", "role": "driver", "exit_offsets": [[1.0, 0.0, 0.0]],
      "controls": ["throttle", "brake", "steer", "gear", "handbrake"],
      "bindings": [
        { "command": 1, "label": "key.example_addon.ignition", "variable": "contact", "mode": "toggle" },
        { "command": 2, "label": "key.example_addon.lights", "variable": "phares", "mode": "toggle" }
      ] }
  ],

  "variables": {
    "contact": { "type": "bool", "default": false, "replicate": "all", "write": "driver" },
    "phares": { "type": "bool", "default": false, "persist": true, "replicate": "all", "write": "driver" }
  },

  "interaction": [
    { "node": "chassis", "action": "sit", "seat": "conducteur" }
  ],

  "procedural": [
    { "node": "roue_avant_gauche", "channel": "translation", "axis": "y",
      "source": "wheel.roue_avant_gauche.compression", "scale": 0.18 },
    { "node": "roue_avant_gauche", "channel": "rotation", "axis": "y",
      "source": "wheel.roue_avant_gauche.steer_angle", "scale": -1.0 },
    { "node": "roue_avant_gauche", "channel": "rotation", "axis": "x",
      "source": "wheel.roue_avant_gauche.spin_angle", "scale": -1.0 },
    { "node": "roue_avant_droite", "channel": "translation", "axis": "y",
      "source": "wheel.roue_avant_droite.compression", "scale": 0.18 },
    { "node": "roue_avant_droite", "channel": "rotation", "axis": "y",
      "source": "wheel.roue_avant_droite.steer_angle", "scale": -1.0 },
    { "node": "roue_avant_droite", "channel": "rotation", "axis": "x",
      "source": "wheel.roue_avant_droite.spin_angle", "scale": -1.0 },
    { "node": "roue_arriere_gauche", "channel": "translation", "axis": "y",
      "source": "wheel.roue_arriere_gauche.compression", "scale": 0.18 },
    { "node": "roue_arriere_gauche", "channel": "rotation", "axis": "x",
      "source": "wheel.roue_arriere_gauche.spin_angle", "scale": -1.0 },
    { "node": "roue_arriere_droite", "channel": "translation", "axis": "y",
      "source": "wheel.roue_arriere_droite.compression", "scale": 0.18 },
    { "node": "roue_arriere_droite", "channel": "rotation", "axis": "x",
      "source": "wheel.roue_arriere_droite.spin_angle", "scale": -1.0 },
    { "node": "volant", "channel": "rotation", "axis": "y", "source": "vehicle.steer", "scale": -3.0 },
    { "node": "phares", "channel": "emissive", "source": "var.phares" }
  ]
}
```

The two command labels are translation keys: add `key.example_addon.ignition` and `key.example_addon.lights` (with your
mod id) to `assets/<your_modid>/lang/en_us.json` and `fr_fr.json`.

The **exact and complete** definition of every field, with its bounds, is the schema
[`docs/schema/definition-22.json`](../../schema/definition-22.json), the latest; it carries what the earlier ones declared. An unknown field is refused, with its path.

### What makes a vehicle

At **schema 12**, it is `"kind": "vehicle"`. At schemas 1 to 11, it is having at least one wheel, and nothing changes
there.

At schema 12, a block the engine would not execute is **refused**, with its path:

| Block | Refused when |
|---|---|
| `powertrain`, `energy`, `aero`, `propulsion`, `vehicle.controllers` | the definition is not a vehicle |
| `steering`, `brakes` | there is no wheel |
| `powertrain.differential`, `.drive_wheels`, `.traction_control` | the vehicle has no wheel |
| `powertrain` | it drives neither a wheel nor a shaft-driven thruster |
| `powertrain.electric_motors` | a wheelless vehicle before schema 18 or without a shaft-driven thruster (`drive` "shaft"); or a motor that declares a `coupling` there |

A **wheelless** vehicle is declared at schema 12: `"kind": "vehicle"` and, for it to move, thrusters (next section). It
is boarded, driven, predicted and saved like a car; what only exists on wheels — road wetness, tyre wear, brakes,
steering — does not apply.

### Thrusters

`propulsion.thrusters` declares up to **sixteen** thrusters, each one named, placed on a model node and pushing along its
`axis`, in that node's frame (`[0, 0, -1]`, the front, by default):

```json
"energy": { "stores": [ { "name": "kerosene", "capacity": 20.0, "unit_mass": 0.8 } ] },
"propulsion": { "thrusters": [
  { "name": "tuyere", "node": "tuyere", "drive": "direct", "axis": [0, 0, -1], "max_thrust": 700.0,
    "reverse": 0.5, "response": 0.4, "store": "kerosene", "consumption": [[0.0, 0.0], [1.0, 60.0]] },
  { "name": "lacet", "node": "lacet", "drive": "direct", "axis": [-1, 0, 0], "max_thrust": 120.0,
    "reverse": 1.0, "response": 0.2, "command": "vehicle.steer" }
] }
```

| Field | Meaning |
|---|---|
| `drive` | `direct`: a jet, its thrust follows its command; `shaft`: a fan or a fixed-pitch propeller, driven by the powertrain |
| `max_thrust` | its thrust at full command, in newtons, from 0 (excluded) to 10,000,000 |
| `reverse` | the share of `max_thrust` it gives backwards, from 0 to 1 (0 by default) |
| `response` | `direct`: the time constant of its response, from 0 to 10 seconds (0: immediate) |
| `store`, `consumption` | `direct`: the store it burns, and how many units per hour at each load from 0 to 1; both or neither. Empty, it stops pushing |
| `max_torque`, `shaft_rpm` | `shaft`, required: the torque it takes from the shaft and the shaft speed where it gives `max_thrust` |
| `command` | a source of APPENDIX A.4, clamped to [-1, 1]; without it, the driver's throttle minus brake (`direct`), a pitch of 1 (`shaft`) |

**Direct.** Without `command`, the jet follows the driver's `throttle − brake`: accelerating pushes, **braking pushes
backwards** (`reverse`), no driver nothing. With `command`, a source drives it: `vehicle.steer` for a yaw thruster, a
variable bound to a seat command for a bow thruster.

**Shaft-driven.** It is a load on the output shaft, after the gearbox and `final_drive`: with `s` the shaft speed over
`shaft_rpm`, it takes `max_torque · s·|s|` and pushes `max_thrust · s·|s|` (× `reverse` in reverse). The engine finds its
speed against that load; gearbox and clutch act as on wheels; without a driven wheel, the shaft has its own inertia
(0.5 kg·m²). It requires a `powertrain`; with driven wheels, it works alongside them (an amphibian). `command` is its
pitch there, from 0 to 1.

**A propeller** (schema 18, ADR-213 D4). A thruster, direct or shaft-driven, can state the medium it pushes in:

```json
{ "name": "helice", "node": "helice", "drive": "direct", "axis": [0, 0, -1], "max_thrust": 900.0,
  "reverse": 0.5, "response": 0.5, "medium": "water", "diameter": 0.25, "advance_speed": 7.0,
  "reaction_torque": 15.0 }
```

| Field | Meaning |
|---|---|
| `medium` | `any` (the default: it pushes everywhere, as before), `water` or `air`. In water, the thrust — and for a shaft thruster the load it takes — follows the submerged part of its disc and the fluid's density (`ρ/1000`): out of the water, it no longer pushes and the engine revs up. In air, the dry part, then `ρ/1.225` of the air density at the node (rotor and inlet curve: [flying](voler.en.md), § 10) |
| `diameter` | the disc's diameter, 0 to 1,000 blocks: its submerged part is judged over that height, around the node |
| `advance_speed` | the speed, in m/s, of the node along the thrust and relative to the water at which full-command thrust falls to zero; it falls as much at half speed. 0: no loss |
| `reaction_torque` | the torque the propeller gives back to the body around its axis at full thrust, in N·m, signed by its direction of rotation |
| `inertia` | the shaft inertia, in kg·m², for a shaft thruster with no driven wheel: declared inertias add up and replace the 0.5 kg·m² |

A water jet or a bow thruster is a `direct` thruster in water. The example canoe `axion:example/canoe` has a tilting
propeller under its hull, in water: placed on dry land at full throttle, it does not move.

**A thrust that steers** (schema 18, ADR-213 slice 6). An outboard, a jet nozzle, a water jet: a thruster can tilt its
thrust according to a driver input, with no second body or joint:

```json
{ "name": "helice", "node": "helice", "drive": "direct", "axis": [0, 0, -1], "max_thrust": 900.0,
  "medium": "water", "diameter": 0.25,
  "gimbal": { "input": "steer", "axis": [0, 1, 0], "gain": 1.0, "max_angle": 0.45 } }
```

| Field | Meaning |
|---|---|
| `input` | the driver input that tilts the thrust: `steer`, `yaw`, `pitch` or `roll` |
| `axis` | the axis it tilts about, in the node's frame (+Y without) |
| `gain` | from −1 to 1 (1 without): the direction |
| `max_angle` | the tilt at full input, in radians, from 0 (excluded) to π/2 |

The tilt is `input × gain × max_angle`, read by the engine at every sub-step; the thrust, its advance factor and the
propeller's reaction torque turn with it. A stern thruster that pushes the boat forward, at positive `steer` (right): its
thrust gains a leftward component, the stern goes that way, the bow turns right. For the engine's **view** to follow,
make it a child node of the thruster and turn it with a track:
`{ "node": "helice_vue", "channel": "rotation", "axis": "y", "source": "vehicle.steer", "scale": 0.45 }`. A nozzle that is
the node of a moving part does not need `gimbal`: it follows the part, which a commanded joint turns. The
`axion:example/canoe` example steers this way, by its tilting propeller.

**An electric motor on the shaft** (schema 18, ADR-213 D4). On a vehicle without wheels that has a `shaft` thruster, an
electric motor declared without `coupling` — coupled to the gearbox — drives the shaft, like a combustion engine; it draws
on its store and recovers nothing. Coupled to wheels the vehicle does not have, it is refused. The example submarine
`axion:example/submarine` drives its propeller this way.

**A sealed seat.** `"sealed": true` on a seat (schema 18, ADR-213 D8): its occupant, player or mob, breathes under water
and gets its air back. The underwater view stays Minecraft's.

**A thruster's submerged part** is read by the source `thruster.<name>.immersion`, 0 to 1: that of its disc, at the node,
read from the level's blocks.

**Per instance.** `thruster.<name>.max_thrust` is a parameter ([Tuning a vehicle](regler.md)), in newtons.
**Sources.** `thruster.<name>.thrust` (newtons, negative in reverse thrust) and `thruster.<name>.ratio` (0 to 1) are read
by a track, a gauge, `Assembly.source` and `VehicleView.source`. The example sled `axion:example/jet_sled` uses it to slide
out and light its flame:

```json
{ "node": "flamme", "channel": "translation", "axis": "z", "source": "thruster.tuyere.ratio", "scale": 0.15 },
{ "node": "flamme", "channel": "emissive", "source": "thruster.tuyere.ratio", "map": [[0, 0], [1, 1]] }
```

**Saving.** Each jet's level is saved by name (`axion:thrusters`): read back in flight, the sled resumes the thrust it
had. A shaft-driven thruster follows the engine and restarts at rest. A rename goes through
`migrations[].rename.thrusters`: the saved level follows the thruster, and so does the thrust setting an assembly carries
(`thruster.<name>.max_thrust`), without repeating it in `rename.parameters`. A parameter rename you declare there wins.

A wheelless definition from **before** schema 12 loads as before, but the `powertrain`, `steering`, `brakes`, `aero` and
`energy` blocks it declares have no effect. Each one is named: a warning in the log, and an "ignored" line (« ignoré »,
the report is in French) in `/axion defs list` and `/axion defs info`.

## 3. Wheels and suspension

`wheels`: 1 to 32 wheels. It requires `"kind": "vehicle"`.

| Field | When absent | What it is |
|---|---|---|
| `node` | **required** | the wheel's node; its name is the wheel's name (`wheel.<name>.…`) |
| `radius` | **required**, > 0 | radius, m |
| `width` | 0.24 | width, m |
| `mass` | 20 | wheel mass, kg, > 0 |
| `steering` | false | the wheel steers (see also `steering.steered_wheels`) |
| `powered` | false | the wheel is driven (see also `powertrain.drive_wheels`) |
| `tire` | generic tire (grip 1.0) | a tire, [`<modid>:tire/<path>`](pneus.md) |
| `axle` | none | an axle name; it couples driven wheels at the differential and carries the anti-roll bar |
| `suspension` | defaults below | |

| `suspension` | Default | What it is |
|---|---|---|
| `rest_length` | 0.35 | spring length at rest, m |
| `max_travel` | 0.25 | travel, m, > 0 |
| `stiffness` | 30 | stiffness, **per kg carried** (s⁻²) |
| `damping_compression` | 2.3 | compression damping, per kg carried |
| `damping_rebound` | 2.8 | rebound damping |
| `max_force` | 60,000 | force ceiling, N, > 0 |
| `anti_roll` | 0 | anti-roll bar, per kg carried |

The **position of a wheel in the model is its position at rest**, on flat ground. The engine places the mount above it
accordingly. The share of travel crushed by the weight is `9.81 / stiffness`: 39 % with 25; with a stiffness below 9.81
the vehicle would sit on the bump stops. The ray starts at the mount and reaches down
`rest_length + max_travel + radius`; keep `rest_length ≥ max_travel`.

`anti_roll` needs an `axle` carrying **exactly two wheels**, with the same value for both.

!!! warning "A flag and a list must not contradict each other"
    A list (`drive_wheels`, `steered_wheels`) overrides the wheel flags; a flag that contradicts it makes the definition
    refused. Use one or the other.

### Retractable wheels

Landing gear, the wheels of an amphibious vehicle, a car that lowers itself: a wheel can retract and extend in game
(schema 18, [ADR-228](../../decisions/ADR-228.md)). Declare `retract` in the wheel:

```json
{ "node": "front_wheel", "radius": 0.3,
  "retract": { "node": "front_leg", "axis": [1, 0, 0], "angle": 1.5, "time": 4,
               "command": { "source": "var.gear" } } }
```

| Field | When absent | What it is |
|---|---|---|
| `node` | the wheel's node | the hinge of the leg; **required** with `angle`, and carried by the same body as the wheel |
| `axis` | `[1, 0, 0]` | the rotation axis, in the hinge's frame |
| `angle` | 0 | the angle of the full stroke, in radians, from −π to π |
| `offset` | `[0, 0, 0]` | the slide of the full stroke, in blocks, in the hinge's frame |
| `time` | **required** | the duration of the full stroke, in seconds, from 0.05 to 600 |
| `under_load` | `hold` | `hold`: to retract, the wheel waits until no wheel touches the ground; `fold`: it folds under load |
| `command` | **required** | `source`, `scale` (1), `offset` (0): 0 extends it, 1 retracts it |

It needs an `angle`, an `offset`, or both. The command is any source; the simplest is a variable toggled by a seat key:

```json
"variables": { "gear": { "type": "bool", "persist": true, "replicate": "all", "write": "driver" } },
"seats": [ { "name": "pilot", "bindings": [ { "command": 1, "label": "my_mod.gear", "variable": "gear", "mode": "toggle" } ] } ]
```

During the stroke, the suspension bears where the wheel is, and its steering fades. Retracted, it no longer touches
anything: the vehicle rests on its colliders. Extending is never held back: wheels extending under a vehicle lying on its
belly lift it. A `replicate: none` variable is refused as a source.

**Drawing.** Make the wheel a child of its leg, and turn the leg with a track whose `scale` is the angle:
`{ "node": "front_leg", "channel": "rotation", "axis": "x", "source": "wheel.front_wheel.retraction", "scale": 1.5 }`. The position of
the wheel in the model remains its extended position at rest.

The position is predicted, sent to everyone and saved by wheel name. `WheelView.retraction()` gives it to a controller, and
`/axion wear` shows it next to what is requested. The leg hits nothing: a collider placed on it does not retract. Extended
gear adds no drag.

### Tracks

At `schema: 17` ([ADR-217](../../decisions/ADR-217.md)), a vehicle runs on tracks instead of wheels, or with them.
Each track names its nodes — sprocket, idler, road wheels — and the engine does the rest:

```json
"vehicle": { "tracks": {
  "steering": { "mode": "differential", "max_torque": 6000, "pivot": true, "pivot_speed": 1.0 },
  "list": [
    { "name": "gauche", "sprocket": { "node": "barbotin_g", "radius": 0.3 },
      "idler": { "node": "tendeur_g", "radius": 0.3 },
      "road_wheels": [ { "node": "galet_g1", "radius": 0.25, "suspension": { "stiffness": 30 } },
                       { "node": "galet_g2", "radius": 0.25 }, { "node": "galet_g3", "radius": 0.25 } ],
      "inertia": 20, "tire": "mymod:tire/acier", "samples_per_gap": 1 },
    { "name": "droite", "…": "the same, on the other side" }
  ] } }
```

- **The band** is driven by the powertrain like a driven wheel (sprocket radius, band `inertia` in kg·m²); `brakes` —
  pedal and handbrake — hold the sprockets. `"driven": false` leaves a track free.
- **Contact**: one ray under each road wheel, with that wheel's suspension (like a wheel), and `samples_per_gap` rays
  between two road wheels (0 to 4); two rays on the sprocket and idler ramps, outwards, which climb a step. A floor or a slope
  carries them along its own surface: a parked vehicle whose load sits it on a ramp stays put
  ([ADR-225](../../decisions/ADR-225.md)). The band's collider (`ground_contact: false`) touches the terrain neither from
  below nor at its two ends: the ramp climbs the step there; a wall is stopped by the chassis. So keep the underside of the
  chassis' front higher than its idlers, or further back. Colliders under a road wheel are removed: its rays stand in for them. A track sits on a single body.
- **Steering**: `differential` turns by driving one side faster than the other; with `pivot`, `steer` alone spins the
  vehicle on the spot when stopped, bands in opposite directions (`pivot_speed` m/s apart). `clutch_brake` declutches
  and brakes the inner side: the vehicle turns around the stopped track, without pivoting. With no engine running,
  nothing turns.
- Eight tracks at most, sixteen road wheels each; wheels and tracks together, thirty-two at most.
- **What it runs over may be far lighter than the vehicle**, up to a thousand times: a fallen hood or door stays put. An even lighter
  piece, above all a narrow one, may be thrown ([ADR-248](../../decisions/ADR-248.md), D4): give it a realistic mass.

**What the engine says about tracks, and what turns with nothing written.** Each track has the sources
`track.<name>.speed` (m/s of the band, positive forwards), `.travel` (the path covered, in blocks), `.on_ground` (0 or
1), `.slip`, `.slip_lateral` and `.load` (N), and each of its road wheels `road_wheel.<node>.compression` (−1 to 1). The
sprocket, the idler and the road wheels you named **turn by themselves** by `travel / radius` about the X axis of their
node, and the road wheels **rise** by `compression × max_travel` (0.25 without a declared suspension): no track to
write. A `procedural` track on the same node and the same channel wins. A controller reads `view.tracks()` and sets a
sprocket's torque with `trackTorque(name, torque)` ([Tuning](regler.en.md)); the driver predicts it, passengers
receive the readings.

**The drawn band.** At `schema: 18`, a track also names its band node and its return rollers:

```json
{ "name": "left", "…": "…",
  "return_rollers": [ { "node": "roller_l1", "radius": 0.11 }, { "node": "roller_l2", "radius": 0.11 } ],
  "band": { "node": "track_l", "repeat": 0.657, "reverse": true,
            "link": "link_l", "pitch": 0.2, "link_distance": 24, "scroll_distance": 64 } }
```

- `band.node` is the band mesh, a single piece, whose **texture scrolls** with the band's path: `repeat` metres of band
  make one turn of the texture (measure it on your model: the band length between two identical patterns), `axis` (`u`
  or `v`, `v` by default) says which way the model was unfolded, `reverse` flips it. The direction is judged by eye: the
  part of the band touching the ground must stay still relative to the ground when the vehicle rolls.
- **The band's texture must repeat**: draw its UVs beyond [0; 1] (a link's pattern repeated along the whole length), as
  Blender does with a repeating material. A texture whose UVs fit in [0; 1] is packed into an atlas and does not scroll.
- `return_rollers` (one to eight) turn with the band, like the sprocket.
- **Links, one by one, along the path** (A305, D6.2). Add a `link` node to `band` — **one single link**, its mesh and its
  node, the origin laid flat in the middle of the band: **−Z along the band** (the link's front), **+Y out of the
  loop**, its origin on the band's centreline — and its `pitch`, the distance in blocks from one link to the next
  (`link` and `pitch` go together; the `link` node is not `band.node`). The engine works out the band's path — the
  tangents between the circles of the sprocket, the road wheels, the idler and the return rollers, leaving out any
  circle the band does not touch — and places as many copies of the link as fit at that pitch, spread so the loop
  holds a whole number of links. The links **advance** by `travel` along the path (no track to write: the engine reads
  the phase of the `link` node), **follow** each road wheel's compression, and the idler **moves back** within its
  `idler.travel` (in blocks, 0 without the key) so the band keeps its length when a road wheel rises. Three levels of
  detail by distance from the camera, in blocks:

  | Distance | What you see | Setting (default) |
  |---|---|---|
  | up to `link_distance` | the links as instances, `band.node` hidden | 24 |
  | up to `scroll_distance` | `band.node`, its texture scrolls | 64 (at least twice `link_distance`) |
  | beyond | `band.node`, still texture | |

  Nothing is removed: these are quality levels over the same data. Links need the sprocket, idler, road wheels and
  return rollers to all sit on the vehicle's **root body**; otherwise the engine says so in the log and keeps the
  textured band. A track draws 512 links at most (and three at least): a pitch too small for its length grows so the
  loop holds 512.
- **What rests on the band follows it** if you declare the band as a **moving surface with no ground contact**
  (`moving_surfaces[]` with `ground_contact: false`, driven by `track.<name>.speed`; recipe and limits in
  [Physics](../PHYSICS.en.md#a-track-band-that-carries)). Two complete machines use it: `axion:example/crawler_excavator`
  and `axion:example/crawler_dumper`, with their band texture, return rollers and load
  ([Physics](../PHYSICS.en.md#two-tracked-examples-a-turret-excavator-and-a-dumper)).

## 4. Engine, gearbox, differential

A powered vehicle declares `powertrain`; a trailer does not. It needs at least one driven wheel.

### `engine`

| Field | When absent | What it is |
|---|---|---|
| `torque_curve` | **required** | `[rpm, N·m]` points, at least two, strictly increasing rpm; flat beyond the ends |
| `idle_rpm` | 800 | idle speed |
| `max_rpm` | 7000 | maximum speed, above idle |
| `inertia` | 0.3 | engine inertia, > 0 |
| `braking_torque` | 25 | engine braking, N·m |
| `starter` | none: the engine always runs | [starter and ignition](moteur.md) |

Electric motors, tanks, the battery and hybrids: [Engine, starter and ignition](moteur.md).

### `transmission`

Without this block the gearbox is `direct`: one forward and one reverse ratio, final drive 1.0, no loss, no delay.

| Field | Default of a declared block | What it is |
|---|---|---|
| `type` | `manual` | `manual`, `automatic` or `direct` |
| `gears` | required unless `direct` | ratios: negative = reverse, **exactly one `0`** (neutral), at least one positive |
| `final_drive` | 3.7 | final drive ratio, > 0 |
| `shift_time` | 0.25 | duration of a shift, s |
| `auto_shift_up_rpm` | 6200 | the automatic shifts up at this speed |
| `auto_shift_down_rpm` | 2200 | the automatic shifts down at this speed |
| `efficiency` | 0.92 | efficiency, in `]0, 1]` |

- **Manual**: starts in neutral; the driver shifts with your mod's gear keys ([Input](entrees.md)).
- **Automatic** and **direct**: start in first; **hold the opposite key** (back) while nearly stopped (below 0.5 m/s) for
  0.3 s to engage reverse. In reverse, the back key accelerates and the forward key brakes.
- An **automatic** whose wheels or tracks spin keeps its gear: it only shifts up if the next gear holds at ground speed.
  Keep `auto_shift_up_rpm` and `auto_shift_down_rpm` far enough apart: if the next gear falls below the downshift speed,
  it never shifts up.

### `differential`, `drive_wheels`, `traction_control`

| Field | Default | What it is |
|---|---|---|
| `differential.type` | `open` | `open`, `locked`, `limited_slip` |
| `differential.lock` | 0 | `limited_slip` locking, 0 to 1 |
| `differential.front_rear_split` | 0 | share of torque to the front when both axles are driven, 0 to 1; 0: equal shares per wheel |
| `drive_wheels` | the `powered` wheels | names of the driven wheels |
| `traction_control.enabled` | false | cuts throttle when a wheel spins |
| `traction_control.slip_threshold` | 0.2 | tolerated slip |

The differential couples the wheels of a same `axle` or, without a declared axle, the front ones together and the rear
ones together.

## 5. Steering

| `steering` | Default | What it is |
|---|---|---|
| `max_angle` | 0.61 | maximum steering angle, rad, between 0 and π/2 |
| `speed` | 3.0 | steering speed, in fraction of the maximum angle per second |
| `return_speed` | 4.0 | return-to-center speed, same unit |
| `speed_sensitivity` | 0.6 | steering reduction with speed (0 to 1), full at 30 m/s |
| `ackermann` | 1.0 | 1: Ackermann geometry; 0: parallel wheels |
| `steered_wheels` | the `steering` wheels | names of the steered wheels |

A steered wheel behind the center of the non-steered wheels turns the opposite way: a steering rear axle is declared the
same way.

### A two-wheeler: balance

Nothing holds up a vehicle on two aligned wheels: left alone, it falls. At schema 16, `vehicle.balance` gives it a
balance the engine keeps on its own, on the server and for the player who drives it. Without this block nothing
changes, on two wheels as on four.

```json
"schema": 16,
"vehicle": {
  "balance": {
    "max_lean": 0.8, "fall_angle": 1.0,
    "response": 8, "damping": 1, "max_torque": 3000,
    "rest_speed": 1, "parked": "upright", "rider_pitch_torque": 0
  }
}
```

| `vehicle.balance` | What it is |
|---|---|
| `max_lean` | the strongest lean it takes in a turn, in radians (at most 1.4) |
| `fall_angle` | beyond it, the vehicle has **fallen**: greater than `max_lean`, at most π/2 |
| `response`, `damping` | how quickly the correction acts (rad/s) and its damping (1: no overshoot) |
| `max_torque` | the strongest torque it gives, in N·m |
| `rest_speed` | below this speed, in m/s, it is "stopped" |
| `parked` | with no driver, stopped: `upright` (on its stand, the default) or `free` (it falls) |
| `rider_pitch_torque` | the rider's weight driven by the seat's pitch (wheelie), in N·m; 0 by default |

The first six fields have no default: they are all declared. The torque needed depends on the vehicle (its mass, the
height of its centre of mass): there is no value right for all. To pick up a fallen vehicle, `max_torque` must clearly
exceed `m·g·h` (`m` the mass, `h` the height of the centre of mass above the wheels); twice that is a good margin.

**A complete example: the motorcycle.** `axion:example/moto` ships with AXION; set `examples = true` in the `[content]`
section of `axion-common.toml`, then `/axion spawn axion:example/moto ^ ^ ^3`. Its model is generated by
`tools/assets/exemple_moto.py`: a narrow frame, a fork (a node carrying the front wheel and the handlebar, turned by the
track `wheel.roue_avant.steer_angle`), the driven rear wheel. 180 kg, centre of mass at 0.6 block, a 1.4-block
wheelbase; its balance:

```json
"vehicle": {
  "balance": {
    "max_lean": 0.75, "fall_angle": 1.0,
    "response": 7, "damping": 1, "max_torque": 2500,
    "rest_speed": 1, "parked": "upright", "rider_pitch_torque": 400
  }
}
```

The rider sits in the riding posture (`"occupant": {"pose": "ride"}`, see [occupants](occupants.md)), and two
commands move their weight back or forward: an axis `cabrer` targeting `pitch`, in `return` mode. Its collider is the
frame alone, without the wheels, and it does not touch the ground before `max_lean`: leaned over, its lower corner
touches at 1.08 rad.

**How it rides.** The handlebar steers, and the vehicle leans on its own to the angle that balances the turn it is
taking, `atan(v² / (r·g))`. The handlebar does not ask for a turn the lean (`max_lean`, and 70% of its tires' grip:
the rest is for accelerating and braking in the turn) cannot hold. In the air, balance does not act.

**Falling and the stand.** Leaned beyond `fall_angle` — a hit, a turn too tight, the rider jumping off while moving —
it falls and stays down. A driver who gets on while it is stopped picks it up. With no driver, stopped, `upright`
holds it up.

**What the definition needs.** At least one wheel, whatever their number or layout: a unicycle stands up too, without
turning. Its wheels' suspension pushes at the contact point. If its root body touches the ground before `max_lean`,
compilation says so in its warnings, with the angle where it touches.

**Reading, tuning, replacing it.** The sources `balance.fallen` (0 or 1) and `balance.lean_target` (rad) show it to a
track or a gauge. The parameters `balance.assist` (0 to 1) and `balance.max_torque` tune it per instance
([Tuning a vehicle](regler.md)); a controller that sets `balance.assist` to 0 and applies its own torque replaces it.
`VehicleView.balance()` gives it to a controller.

### A rail vehicle

At schema 17, `vehicle.rail` puts a vehicle on Minecraft rails — the game's and other mods', through the shape each block
declares. Its **bogies** follow the track: the engine holds them there, through curves and slopes, without spring or
imposed pose; impacts, couplings and passengers act. It needs neither wheels nor an engine.

```json
"schema": 17,
"kind": "vehicle",
"vehicle": {
  "rail": {
    "bogies": [
      { "name": "front", "node": "bogie_front", "axles": [0.6, -0.6], "height": 0.35, "retention": "gravity" }
    ],
    "powered_rail": { "on": { "speed": 8, "force": 2000 }, "off": { "force": 4000 } }
  }
}
```

| `vehicle.rail.bogies[]` | What it is |
|---|---|
| `name` | its name, for the `bogie.<name>.*` sources |
| `node` | the node that carries it: −Z its front, +Y its up |
| `axles` | where each axle sits along the node's front, in blocks; one to four |
| `height` | the node's height above the rail, in blocks |
| `retention` | `gravity`: the track carries but does not pull — it lifts off and derails; `captive`: held above, below and sideways |
| `end` | at the end of the track: `open` (it leaves, derailed; the `gravity` default) or `buffer` (a buffer stop; the `captive` one) |
| `derail_ratio`, `flange` | `gravity`: it derails when the side force exceeds this ratio of the load (1 by default), or when lifted more than `flange` blocks (1/16 by default) |
| `break_force` | `captive`: the force on one axle, in newtons, that tears it off; 0 (the default): never |

At most 32 bogies. Two multi-axle bogies on one rigid body fight each other in curves: a two-axle bogie goes on its own
body, pinned to the car; on the car itself, one axle per bogie.

**Powered rails.** Without `powered_rail` they do nothing to it. With it, a powered rail pushes it towards `on.speed`
(m/s) in its direction of travel, towards its front when stopped, under `on.force` newtons per axle; an unpowered one
brakes it under `off.force`.

**Placing it.** Its item, used on a rail block, places it on the rail, along the track, on the side the player faces;
on an ascending rail, at the slope of the track. A long vehicle may be refused, for lack of room, at the foot of a climb.
When it is created, each bogie looks for the track nearest its axles, half a block away at most, for one second;
without one it derails and its body is free. Minecraft curves are quarter circles, slopes join smoothly. A track loads
no chunk: it stops at the edge of what is loaded. Placed through the API on a slope, a `gravity` vehicle may lie flat:
`place()` aligns it on the track (the pitch and yaw the track has at the placing point) before it looks for it; without
that, an axle lifted by more than `flange` would have derailed it at once. With no track within `0.5` block of its first bogie, `place()` does not move the wagon: it looks for a
track for one second where it is, then derails.

**Reading it.** The sources `rail.on_track` (1 when every bogie is on its track) and `bogie.<name>.speed` (m/s, towards
its front), `.travel` (blocks travelled), `.grade` (the slope, positive uphill), `.curvature` (1/block) and `.derailed`
(0 or 1). For a mod, `Assembly.rail()` gives its bogies, `place()` puts it back on the track, `derail()` derails it.

### Tracks in a model

At schema 17, any assembly can carry tracks: a roller coaster module, a turntable, rails on a ship. `rail_tracks` draws
them through nodes of its model — the node's position, its −Z the direction of the track, its +Y the up —, all on one
body. The track moves with that body; whatever runs on it pushes it back.

```json
"rail_tracks": [
  { "name": "trunk", "points": ["t0", "t1", "t2"],
    "sections": [ { "name": "launcher", "from": "t0", "to": "t1", "kind": "boost", "speed": 6, "force": 3000,
                    "command": "var.start" } ] },
  { "name": "right", "points": ["t2", "d1"] },
  { "name": "left", "points": ["t2", "g1", "g2"] }
],
"rail_switches": [
  { "name": "switch", "track": "trunk", "end": "end", "branches": ["right", "left"],
    "command": "var.switch" }
]
```

**Joins.** Two tracks join on their own when an end of one lies on an end of the other — within 0.05 block and 8°, in
the same direction of travel: the tracks of one model, two modules laid end to end, a module at the end of Minecraft
rails. An end without a join stays a buffer stop (or an exit, depending on the bogie); the buffer stop stops the car
without bouncing it back. It brakes it at 20 blocks/s² by pushing at the height of the body's **centre of mass**, not
at the rail: a force at the rail, under a high centre of mass on a short wheelbase, tips the wagon forward (at 4 m/s, a
wagon with a 1.2-block wheelbase and a 0.35-block centre of mass lifted its rear axle past its flange and derailed).

**Switches.** At the end of an open track, `rail_switches` chooses the branch to continue on; `command` gives the branch
rank (rounded: 0 is the first). The other way, from a branch to the trunk, there is only one path.

**On the driving client**, a module's track is laid in its predicted world as on the server, switches and sections
included: nothing to declare. The `command` of a section or a switch may therefore be a variable the client cannot read;
the server announces what it gives. On connecting, prediction starts once this client has compiled the track; until then
it sees the machine as the server reports it.

**Wheelbase and banking.** A curved Minecraft rail has a radius of half a block: a bogie with a wheelbase of 0.4 to 1.2
blocks takes it at up to 8 m/s, its axles within a centimetre of the track. On a track that twists, a rigid body cannot
follow two bankings at once: the first axle of the body's first bogie holds its roll.

| `sections[].kind` | What it does to the car, from `from` to `to` |
|---|---|
| `lift` | the chain: brings it to `speed` and holds it from rolling back |
| `station` | the station: brings it back to `speed`; at 0, it stays stopped |
| `brake` | the brake: above `speed`, slows it down; below, nothing |
| `boost` | the launcher: below `speed`, pushes it; above, nothing |

`force` is the force per axle, in newtons. A section drives any car, without the car declaring anything. Its `command`
is a source: running above 0.5. Without `command` it runs, and a mod sets it through `Assembly.railTracks()`. The source
`bogie.<name>.section` gives the section under a bogie (0 none, 1 lift, 2 brake, 3 station, 4 boost).

### A train: driven bogies, hitched cars

At schema 18, a bogie is declared **driven** (`driven`) and `vehicle.rail.traction` says what the driver gets out of it.
A subway or commuter train model is a string of attached assemblies (`hitch` socket), each with its own bogies; only the
driven bogies push, the others follow the coupling.

```json
"rail": {
  "bogies": [
    { "name": "bg1a", "node": "bg1a", "axles": [1.25, -1.25], "height": 0.46, "retention": "captive", "driven": true },
    { "name": "bg2a", "node": "bg2a", "axles": [1.25, -1.25], "height": 0.46, "retention": "captive" }
  ],
  "traction": { "force": 25000, "max_speed": 18, "reverse_speed": 6, "brake_force": 40000, "hold_force": 30000 }
}
```

| `vehicle.rail.traction` | What it is |
|---|---|
| `force` | the strongest push of **one** driven axle, in newtons (required, positive) |
| `max_speed` | the speed in m/s the throttle at full aims for going forward; half a pedal aims for half (required) |
| `reverse_speed` | the same in reverse; a third of `max_speed` by default |
| `brake_force` | the braking effort of one driven axle, brake fully pressed, in newtons; 0 by default (no brake) |
| `hold_force` | the effort that keeps the train stopped when nobody drives; 0 by default (it rolls free) |

**Driving.** The throttle and the brake are those of the `driver` seat (the same controls as any other driving). The
reverser is that of a car gearbox: the brake held 0.3 s at standstill (below 0.5 m/s) shifts to reverse, where the two
pedals swap; the throttle held the same way at standstill, in reverse, shifts back to forward. A shorter press changes
nothing; the handbrake brakes in both senses. A running track section takes
precedence over everything (a roller-coaster lift drives the train), then a Minecraft powered rail the vehicle declares
(`powered_rail`), then traction. `driven`
without `traction`, or `traction` without a `driven` bogie, is refused with its path.

**The cars.** A car without a driven bogie pushes nothing: the coupling pulls it, and it follows through curves on its own
bogies. A buffer at the end of a track stops the whole train without sending it back. The reversed sense is saved with the
assembly (`axion:bogies`, by driven-bogie name): after a reload the train leaves in the direction it was in, and
the bogie report tells it (`BogieReport.reverse()`). Renaming a bogie goes through `migrations[].rename.bogies`: the saved reverser follows
the bogie.

**What you read.** `bogie.<name>.speed`, `.travel`, `.section` for every bogie, driven or not; a train definition shows
the speed of its head on its dashboard like any other source.

### A track a mod provides

A cable, a monorail, a generated track: what no rail block says. A mod provides its tracks through
`ContentRegistrar.registerRailProvider(name, provider)`; AXION draws on it as on Minecraft's rails, bogies and sections
included.

```java
registrar.registerRailProvider("cable", (dimension, x, y, z, size) -> List.of(
        new RailProvider.Track("cable-north", List.of(
                new RailProvider.Point(0, 70, 0, 0, 0, -1),
                new RailProvider.Point(0, 70, -8, 0, 0, -1),
                new RailProvider.Point(4, 72, -16, 1, 0, -1)), false)));
```

- A track is a **sequence of points** (position, tangent, optional up) under a **stable key** of 1 to 64 characters; open
  (`n` segments, `n + 1` points) or closed. The same key and the same points from one section to the next: a track that
  crosses several 16-block sections is returned for each.
- The provider is called **for each 16-block section the simulation holds**: no chunk is loaded for it. Its answer is
  **pure** — same arguments, same tracks, on the server and on the predicting client. A provider that depends on state
  replicates it to the client; the mod is required of the client at login (R-1640).
- An invalid track (fewer than two points, a non-finite value, a zero tangent, more than 4096 points) is refused **alone**,
  with its key, in the log. An exception is logged naming the mod; `content.listener_strikes` in a row disable the
  provider for the session.
- Provided tracks are of the plain kind: no section, no switch — for those, a model track.

### Following the rails: `RailListener`

```java
registrar.registerRailListener(new RailListener() {
    @Override public void sectionEntered(Assembly a, String bogie, String kind) { /* lift, brake, station, boost */ }
    @Override public void sectionLeft(Assembly a, String bogie, String kind) { }
    @Override public void placed(Assembly a, String bogie) { }
    @Override public void derailed(Assembly a, String bogie) { }
});
```

On the server, on the authoritative thread, at most once per tick and per bogie, in the order of the mods then of their
registration. Every method has an empty default. An exception disables the listener after `content.listener_strikes` in a
row, naming the mod.

### Seeing the track and the trajectory

**The trajectory (ADR-212).** A vehicle on a Minecraft or mod track has **its trajectory follow the track**, not its arc:
the corridor that chunk prediction and tile cost read is laid along the track points ahead of it, looped if it is closed,
extended in a straight line past an open end. On a model track the trajectory keeps the vehicle's arc: a stated limit (D8).

**The `rails` overlay** (`/axion debug rails on`, rank 41) draws the world and mod tracks the simulation holds: the
broken line of each track, a mark at each end (tangent in blue, up in green), and for each bogie a stroke at its point of
the track, white when held, orange when derailed or searching. It is published on the server and on the predicting client;
the overlay legend gives the meaning of the colours.

### Four rail examples

Shipped with the engine (`content/examples/axion/`, enabled by `examples = true` under `[content]` in `axion-common.toml`,
then `/axion spawn <id> ^ ^ ^6`); their models are written by `tools/assets/exemples_rails.py`, with no dependency, and the
same bytes on every run.

| Example | What it shows | How to drive it |
|---|---|---|
| `axion:example/mine_cart` | **A mine cart**: a two-axle bogie, `captive`, a passenger seat; powered rails push it (`powered_rail`); it also rides the roller-coaster track | place on a rail, right-click to sit |
| `axion:example/rail_locomotive` | **A locomotive with driven bogies**: two one-axle `driven` bogies, `vehicle.rail.traction`, a driver seat (`throttle`, `brake`), an `arriere` socket | sit, throttle and brake; the brake held at standstill shifts to reverse |
| `axion:example/rail_car` | **A two-seat car**, two undriven bogies, `avant` and `arriere` sockets; hitched behind the locomotive it follows on its bogies | `/axion attach <locomotive> arriere <car> avant`, placed four blocks apart |
| `axion:example/coaster_module` | **A roller coaster**: a closed 241-block track — station, gentle descent, 35° chain up to 15 blocks, big drop, a 4.5-block-radius vertical loop (a 2-block helix: its two ends do not cross), brake, boosted return. Four sections: `gare` (station, speed 0, held by `var.arret`), `chaine` (lift), `frein` (brake), `relance` (boost). Two buttons on the platform set `arret` to 0 (go) or 1 (stop in the station next lap) | place the module, a cart in the station (front towards −Z), click the green button |

What to take from it:

- **A model track is drawn along its own curve.** The script computes the track in closed forms (straights, arcs, loop): it
  closes to 10⁻⁶ block, its nodes are laid every 15° of arc, and rails, ties and pillars are boxes oriented along the same
  curve.
- **Sections are named by their ends**, the points where the piece they cover begins; `gare` ends where the gentle descent
  begins, which lets the cart go towards the chain by gravity alone.
- **A rail car has neither wheel nor engine**: only `vehicle.rail` and its bogies carry it.

### A walker: legs

At schema 17, `vehicle.legs` makes a vehicle walk on legs: each foot lands on the ground, carries and pushes the body,
then lifts and lands further on. It is not an AI creature: a driver steers it, throttle and steering, like a wheeled
vehicle. A walker needs no wheels.

```json
"schema": 17,
"vehicle": {
  "legs": {
    "list": [
      { "name": "av_g", "chain": ["hanche_av_g", "genou_av_g", "pied_av_g"],
        "bend": [0, 0, 1], "stance": [0, 0], "step_height": 0.6 }
    ],
    "gaits": [
      { "name": "marche", "max_speed": 1.0, "period": 1.0, "duty": 0.75, "lift": 0.15,
        "phase": { "av_g": 0.0, "av_d": 0.5, "ar_g": 0.75, "ar_d": 0.25 } }
    ],
    "support": { "stiffness": 30, "damping": 11 },
    "turn_rate": 0.5,
    "edge": "stop",
    "balance": { "response": 10, "damping": 1, "max_torque": 20000, "fall_angle": 0.9 }
  }
}
```

| `vehicle.legs` | What it is |
|---|---|
| `list[].chain` | the model nodes from hip to foot (2 to 9), each **a child of the previous one**, on one body; lengths are read from the model, which shows the walker **standing**, feet on the ground |
| `list[].bend` | which way the knee bends, in the body frame |
| `list[].stance` | the neutral foot point under the hip, `[x, z]` (−Z forward) |
| `list[].step_height` | the highest step a stride climbs or descends, in blocks; **the step must stay below it**: at 0.5 the example quadruped stops at the foot of a half-block step, at 0.6 it climbs three in a row (T-1011) |
| `gaits[]` | the gaits (at most 8): top speed, cycle duration, share of the cycle on the ground (`duty`), step height (`lift`), offset of each leg (`phase`, 0 to 1) |
| `support` | stiffness and damping of the support, per kilogram carried (`2·√stiffness`: no bounce) |
| `turn_rate` | the fastest yaw, in rad/s (1 by default) |
| `edge` | at the edge of a drop: `stop` (the step is refused, it stops; the default) or `walk` (it goes, and falls) |
| `balance` | balance: a bounded torque that keeps it upright; required on two feet, and at a trot |

**How it walks.** Throttle minus brake asks for a speed up to the fastest gait; steering asks for a yaw up to
`turn_rate`. The gait is chosen from the requested speed. Each planted foot carries the body, the mass shared between
the feet on the ground, and pushes it toward the requested speed as far as ground friction allows: on ice, it slips.
A step toward a point too high, too low, too steep or over a drop is refused; the walker tries a shorter step, and
otherwise stops in that direction. Without input, its feet come back under it and it stands. A foot planted on a boat
or another vehicle follows it.

**A planted foot does not slide.** Each foot lands so as to stay within the hip's reach for its whole stance: a leg's
horizontal reach is `√(L² − h²)`, `L` its stretched length and `h` the hip height at rest, and a gait's stride is its
top speed times `duty` times `period`. Keep the stride under twice the reach, with a margin: the example quadruped has
0.57 blocks of reach for a 0.75 stride. On setting off and on a gait change, the cycle resumes at the phase that suits
the feet; a gait change waits, at most half a cycle, until it cuts no step in flight. A slower gait is only taken once the body has slowed down: stopping from a
trot, it trots until it is slow enough to walk.

**On a step, an edge or a slope.** When the body rises above a foot left below, which the leg can no longer reach, that
foot does not jump to under the hip all at once (it used to jump by the height of the step, 0.28 m measured on the example
quadruped): it lifts and steps to the higher ground, placed like a step of the gait, in `0.4 s`, the time of a commanded
step. It only does so if three other feet carry (all the others, if there are fewer than four); meanwhile it stays where
it is, the leg stretched, up to 1.25 times its reach. On the flat too, a foot that the tilt of a start or a turn takes a
little too far waits for its lift that way, without moving (T-1130, T-1170). Beyond that the body is really leaving (it
tumbles, it is carried away): the foot is taken back under the hip.

**Its ground broken.** A planted foot reads again the block that carries it, even at rest: if that block is broken, the foot
stops carrying at the next step, and the walker comes down on whatever is below, or falls (T-1204).

**Its legs collide.** A collider carried by the node where a segment starts, or by a child of that node outside the
chain, follows the leg: model it along the segment's Y axis. It adds no mass, and the foot carries only through the
engine, not through its collider.

**What players see.** The engine computes each leg's pose, hip to foot, and hands it to every player's renderer: do not
put an animation on the nodes of a chain.

**Commanding it (schema 18).** By default the driver leads the walker. `vehicle.legs.command` gives a **source** the
job of commanding a quantity, which makes it walk without a driver (a walker led by a variable, a clock or a controller)
or gives it what a driver does not have: a side step, a height.

```json
"schema": 18,
"vehicle": {
  "legs": {
    "list": [ ... ], "gaits": [ ... ], "support": { ... },
    "command": {
      "forward": { "source": "var.advance" },
      "turn":    { "source": "vehicle.steer", "scale": 1.0 },
      "strafe":  { "source": "var.side" },
      "height":  { "source": "var.height" },
      "gait":    { "source": "var.gait" }
    }
  }
}
```

| `command.<quantity>` | What it commands |
|---|---|
| `forward` | advance, −1 to 1: it replaces the driver's throttle minus brake; without `forward` the driver advances it |
| `turn` | turn, −1 to 1, positive to the right: it replaces steering; without `turn` the driver turns it |
| `strafe` | the side step, −1 (left) to 1 (right) |
| `height` | the body height, −1 to 1, over `±height_range` around the rest height |
| `gait` | the **rank** of the gait (0 is the first of `gaits`); out of range, the engine chooses |

Each link is `{ "source", "scale", "offset" }` (value = source × `scale` + `offset`, clamped to [−1, 1]), like the
command of a joint or a moving surface. A variable you read must be replicated (`replicate` other than `none`), and a
per-seat variable is named with its seat (`var.side.pilot`): the client that predicts the walker must compute the same
command. A source that cannot be read or is not finite keeps the previous tick's value, and the log says so once.

A source is read in the state at the start of the tick: a walker commanded by `vehicle.throttle` starts **one tick after** the
press, and `vehicle.steer` is the steering the engine set the tick before (it ramps), not the key. The predicted world reads them
the same way, so the server and it take the same step (T-1133). Without `command`, the driver commands the walker directly,
and it responds within the tick.

**Tuning.** More optional keys of `vehicle.legs`:

| Key | What it is |
|---|---|
| `attitude` | `level` (the default: balance keeps the body upright) or `slope` (it follows the slope under the feet, up to 60% of `balance.fall_angle`) |
| `get_up` | true: fallen and still for one second, the walker stands up by itself |
| `height_range` | the range of the height, in meters (0: the body neither rises nor lowers) |
| `max_force` | the most a foot exerts, support and thrust, in newtons (0: unbounded); tunable per instance, parameter `legs.max_force` |
| `speed_scale` | a factor on the speed the advance asks for (1 by default); parameter `legs.speed_scale` |
| `store`, `consumption` | the walking energy, together: the reserve (`energy`) that walking drains, and the speed-load → units-per-hour curve. Empty, the walker stands and no longer advances; once the reserve returns, it walks on |

`balance.assist` and `balance.max_torque` also tune a walker's balance, per instance.

**What you read.** The sources `leg.<leg>.on_ground` (the foot is down: 1, or 0) and `leg.<leg>.phase` (0 to 1 in the
cycle), `legs.gait` (the rank of the held gait, −1 without) and `legs.speed` (the ground speed, in m/s) feed a procedural
track, a sound, a HUD or a command. A passenger gets them from the server; the client that predicts the walker reads them
from its predicted world. In code, `VehicleView.legs()` returns a `LegsView` (the gait by name, the speed, and for each
leg its contact, its phase, the **target** of its step in the world — where a foot in the air is about to land, the foot
itself when it is down — and the **material of the ground** under it, `surface`, empty in the air or on a ground without a
material).

**Leading them from code.** A `VehicleController` can, for one tick, **set a foot** —
`ControllerOutput.foot("av_g", point)`, in world coordinates: the walker puts that foot there instead of placing it by its
gait, to climb a ladder or dance — and **set a gait** — `ControllerOutput.gait("trot")`. Both last one tick; the
controller sets them again as long as it wants them. A leg or gait name the vehicle does not have throws an
`IllegalArgumentException` that lists what it has. A mod registers a `LegListener` with
`ContentRegistrar.registerLegListener`: `footDown(assembly, leg, point, block, surface)` and `footUp(assembly, leg, point)`, on the
server, at every contact change — the sound of a step, dust, a track.

**Saving.** The world keeps the walk along with the body ([ADR-219](../../decisions/ADR-219.md) D8): read back in the
middle of a trot, the walker takes up its planted feet, its step in progress, its gait and its phase. Each foot looks for its
ground at the same place; if the block is gone, it lands elsewhere. A walker read back gets no command until its driver, a
source or a controller gives it again. A save from before schema 9 starts at rest, as it used to.

Legs and gaits are kept **by name**: reorder them freely. To rename one, raise the `revision` and declare a migration,
otherwise the leg starts from its rest and the log says so (`E-7012`):

```json
"revision": 2,
"migrations": [
  { "from": 1, "rename": { "legs": { "av_g": "front_left" }, "gaits": { "trot": "run" } } }
]
```

**Seeing them.** `/axion debug legs on` (developer mode) draws each leg's foot as a cross — green when it carries,
orange in the air — and the support polygon of the feet that carry, in cyan: it is what the centre of mass must stay over.
The polygon lights up with three feet; with two, a single line.

**From afar.** The client solves no leg: the engine did, and it reads their points. What distance lowers is the rate at
which it recomposes the pose of the chain nodes: every frame under 32 blocks, at most every quarter tick under 64, every
half tick under 128, once a tick beyond — the server's rate, which sends no more. The kept pose is exactly what recomposing
would have given; nothing is removed, and the vehicle the player predicts is recomposed every frame.

**What it carries, tows and pushes.** A walker composes with the rest of the engine under no special rule:

- *Thrusters*: a vertical thruster above its weight lifts the walker — every foot leaves the ground — and, cut, it comes
  back down on its legs, at its height, upright. That is the assisted jump.
- *Wheels*: free wheels on a walker's side leave it standing and walking; the two supports add up.
- *A load resting on its back* **sags** it by `load_mass · g / (body_mass · support.stiffness)`: a foot's support is
  proportional to the body's mass, not to what it carries. To keep its height loaded, set `support.stiffness` higher, or put
  the load in the body's mass.
- *A trailer* hitched by an attachment (`hitch`) follows the walker as long as its feet can pull it: a foot's traction does
  not exceed `friction × carried load`, so a 200 kg walker does not pull 400 kg over a friction-0.5 floor.
- *A moving floor* — a ship, a lift, a platform a joint commands (`joints[].command`) — carries the walker: its feet are
  anchored in the floor's frame and take its velocity, even asleep. And the floor **recedes** under a walking walker if
  nothing holds it: the feet's reaction is handed back to it, like a foot on a free treadmill.
- *A player standing on its back* is carried as on any assembly, and follows the walk.

**What it costs.** Measured natively, in `release`, the machine alone, in milliseconds per 1/60 s fixed step (three per Minecraft tick),
walking, on a 120 m slab. At one walker the quadruped costs 0.003 (0.001 for the same box without legs), the hexapod 0.003 and the
octopod 0.003; at eight walkers, 0.013, 0.014 and 0.016; at thirty-two, 0.048, 0.055 and 0.085; the biped with balance, 0.003,
0.011 and 0.041. Balance does not show in the measure. **Leg colliders are the expensive part**: two capsules per leg multiply
the cost by five to nine (0.015, 0.102 and 0.428 for the same quadruped); put them only on the legs that must hit something. On
the client, distance does the rest: under 32 blocks the legs' pose is recomposed every frame, beyond it refreshes four, two,
then once per tick (64, 128 blocks) — nothing is removed, the pose is the same, computed less often. One recomposition
(`merge`) costs, measured with JMH, 356 ns at 2 legs, 696 ns at 4, 1,054 ns at 6, 1,376 ns at 8 and 5,969 ns at 32; a kept
pose, 89, 163, 237, 319 and 1,328 ns: a quadruped near the camera, recomposed every frame at 60 frames per second, costs about
42 µs per second (60 × 696 ns, a calculation), and far away about 20 µs.

**Together.** Wheels, tracks, rails and legs are accepted together on one vehicle; a
definition that declares none of them does not change.

## 6. Brakes

Torques are **per wheel**, in N·m. The "front" brake applies to wheels ahead of the center of mass.

| `brakes` | Default | What it is |
|---|---|---|
| `max_torque_front` | 3000 | foot brake, front wheels |
| `max_torque_rear` | 1800 | foot brake, rear wheels |
| `handbrake_torque` | 4000 | handbrake |
| `handbrake_wheels` | **all wheels** | the ones the handbrake holds |
| `abs.enabled` / `abs.slip_threshold` | false / 0.15 | anti-lock braking |
| `stability_control.enabled` / `.yaw_tolerance` | false / 0.15 rad/s | yaw correction through one brake |

## 7. Aerodynamics

| `aero` | Default | What it is |
|---|---|---|
| `drag_coefficient`, `frontal_area` | 0, 0 | drag: `½ · 1.225 · Cd · S · v²` |
| `downforce_front`, `downforce_rear` | 0, 0 | downforce per axle: `½ · 1.225 · k · v²` (`k` reads as a coefficient × area) |
| `surfaces[]` | none | lifting surfaces: `node`, `area` (> 0), `cl`, `cd`; the normal is the node's `+Y`. In schema 18, each surface is named and follows the angle of attack, with its profile and control surface: see [Making a craft fly](voler.md) |

**Its top speed** (schema 16, [ADR-211](../../decisions/ADR-211.md)): `"physics": { "max_speed": 680 }`, in m/s; without
it, 300 m/s. Also declare what your craft is, `"category": { "type": "air", "subtype": "jet" }`: free words (`land`,
`air`, `water`, `space`, `car`, `plane`…) that change nothing in the engine, but under which a server administrator sets
the speed of every craft of a type (`[vehicle_speeds]`, see `CONFIGURATION.en.md`). A mod can force it with
`Assembly.forceMaxSpeed`, and the dimension's cap (680 m/s when unset) bounds everything: see `PHYSICS.en.md`, "Top
speed".

**Flying very fast over new terrain.** The terrain keeps up with your craft at the rate Minecraft generates it, which depends on the machine:
on our test mini PC, about 40 chunks per second, enough for 120 to 130 m/s over never-visited terrain (109 chunks per second
would be needed for 350 m/s). In front of a chunk the world does not follow yet, the server holds the craft (R-649, [ADR-212](../../decisions/ADR-212.md)); it moves on again
as soon as the chunk follows. For a craft that must reach Mach 1 (about 340 m/s) or more, two choices: **pre-generate** the area it flies over
(an already generated corridor holds: the engine gave 3 to 5 green passes out of 5 at 350 m/s), or **slow the craft down**: the definition has
a single `max_speed`, but a mod can lower it in flight with `assembly.forceMaxSpeed("mymod:terrain", 120.0)` and release it with
`releaseMaxSpeed("mymod:terrain")` (see `PHYSICS.en.md`); it is up to that mod to decide when the terrain is not ready, AXION does not do it for you. To decide, `assembly.terrainAhead(horizon)` (ADR-233, CAP-130) says
how far the terrain ahead of the craft is ready: the distance, in blocks along its velocity, to the edge of the first chunk the world does not follow
(complete, entities loaded: R-649's own test), and whether everything is ready up to the requested horizon (0 to 1,024 blocks). It holds and slows nothing, and is read on the
server only. It looks at the craft's position and at its attached ensemble's, and says "ready" when it stands still or moves under 0.5 m/s, where the server no longer holds it:

```java
// every server tick, for a craft this mod drives: slow down as the terrain runs out
TerrainAhead ahead = assembly.terrainAhead(400);
double speed = assembly.linearVelocity().horizontalDistance();
double braking = speed * speed / (2 * 8.0);             // 8 m/s² of braking: the mod's own choice
if (!ahead.ready() && ahead.distance() < braking + 30) {
    assembly.forceMaxSpeed("mymod:terrain", Math.max(10.0, Math.sqrt(2 * 8.0 * Math.max(0, ahead.distance() - 30))));
} else {
    assembly.releaseMaxSpeed("mymod:terrain");
}
```

The braking law is the mod's; R-649 stays the safety net if the chunk is later than expected. A more powerful server generates faster; this is not measured.

When the server holds the craft all the same, its driver reads a discreet message. A dashboard can show it its own way through the source `vehicle.held`
(schema 19: 1 while it is held, 0 otherwise), and a mod through `assembly.heldByTerrain()`, on the server and on a client ([ADR-240](../../decisions/ADR-240.md) D10).

## 8. Seats, commands, variables

| `seats[]` | When absent | What it is |
|---|---|---|
| `name` | required | seat name |
| `node` | required | where the occupant sits |
| `role` | — | `driver` (at most one) or `passenger` |
| `exit_offsets` | — | exit positions tried, in the seat's frame |
| `controls` | — | among `throttle`, `brake`, `steer`, `clutch`, `handbrake`, `gear`, and with schema 14 `pitch`, `roll`, `yaw`: what a seat does not name is ignored |
| `bindings` | — | up to 16 commands bound to variables (8 before schema 14) |
| `axes` | — | up to 16 [drive axes](#flight-and-drive-axes) (schema 14) |
| `look` | false | true: the [occupant's gaze](#gaze-and-mouse) is sent (schema 14) |
| `exit_when` | — | `{ variable, min?, max?, message? }`: getting off by choice is accepted only while the assembly variable is within these bounds ([a cabin you live in](plateaux.en.md#a-cabin-you-live-in), schema 18) |
| `buttons` | — | the nodes the occupant [works without getting up](plateaux.en.md#a-cabin-you-live-in), 32 at most, unique names; each one carries an `interaction` or a seat. When present, even empty, the list is all they can work on this assembly; when absent, nothing changes (schema 18) |
| `occupant` | sitting, scale 1 | [pose, scale, eye](occupants.md) |

A **binding**: `command` (1 to 16 with schema 14, 1 to 8 before; unique per seat), `label` (translation key), `variable`, and `mode` (`toggle`, `hold`,
`press`, `cycle`); `values` to pick the values (at least two for `cycle`).

A **variable** (`variables`, 64 at most): `type` (`bool`, `int`, `float`), `default`, `min`, `max`, `persist` (false),
`replicate` (`all`, `driver`, `none`; default `all`), `write` (`driver`, `seat`, `none`; default `driver`), `scope`
(`assembly`; `seat` from schema 7). A starter's variable is a boolean of the assembly, without `persist`.

### Flight and drive axes

With **schema 14**, a seat declares `axes`: levers whose position stays, returns or drops back, instead of being what
the key is worth right now. A throttle lever, a winch, a flap ([ADR-208](../../decisions/ADR-208.md)).

```json
"seats": [
  { "name": "conducteur", "node": "siege_conducteur", "role": "driver",
    "controls": ["steer", "brake", "handbrake"],
    "axes": [
      { "name": "gaz", "target": "throttle", "mode": "progressive", "rate": 0.5,
        "detents": [0.5, 1.0], "up": 3, "down": 4 }
    ] }
]
```

| `axes[]` | When absent | What it is |
|---|---|---|
| `name` | required | unique in the definition; `input.<name>` reads it |
| `label` | the name | the **translation key** naming it at the seat, to write in `assets/<ns>/lang/` |
| `target` **or** `variable` | one of the two | a vehicle input (`throttle`, `brake`, `steer`, `clutch`, `handbrake`, `pitch`, `roll`, `yaw`), or a `float` variable this seat may write |
| `mode` | required | `direct`: the bound while the command is held, neutral otherwise; `progressive`: moves and **stays**; `return`: moves, then comes back to neutral; `trim` (schema 18): [a trim](#trim) |
| `up`, `down` | at least one, unless `source` | the command (1 to 16) that raises it, the one that lowers it |
| `source`, `sensitivity` | — | `mouse_x` or `mouse_y`: the axis is driven [by the mouse](#gaze-and-mouse) |
| `min`, `max` | `[0, 1]`; `[-1, 1]` for `steer`, `pitch`, `roll`, `yaw`; the variable's bounds | within `[-1, 1]` |
| `neutral` | 0, clamped to the bounds | the rest position |
| `rate` | required except `direct` and `source` | units per second |
| `return_rate` | required for `return` | speed of the way back to neutral |
| `reset` | — | `trim` only: the command that brings it back to neutral at once |
| `detents` | none | notches, `progressive` and `trim` only: the held command stops there; release it and press again |

- **A command is used once per seat**, by a binding or an axis. An input an axis drives is not also listed in
  `controls`, except the one a `trim` axis trims.
- **The position is a variable.** With `target`, the engine adds a variable named after the axis: `/axion variables`
  shows it, the API reads and sets it (`assembly.variables()`), `var.<name>` and `input.<name>` read it. It is saved,
  except for a `direct` axis. It counts among the 64 variables. With `variable`, the driven variable is the position;
  two axes share it only if both are `progressive`.
- **One step per input received** (1/20 s), inputs caught up after a delay included. Seat left or silent: a
  `progressive` axis stays, `return` comes back, `direct` drops. With no driver the vehicle receives no input (parking
  brake), even with the throttle lever forward: the position is kept for the next driver, and a source reading
  `input.<name>` still sees it.
- A `direct` or `return` axis brings its variable back to neutral even if the API or another command set it elsewhere.
- A passenger's axes that target a vehicle input can be read but have no effect on it, like their `controls`.

Axes are driven with the command keys ([the key table](#how-the-player-drives)) or with a [gamepad](#gamepad-and-joystick). When taking the seat,
the player reads the key that raises each axis and the one that lowers it, with its label (`G / H : Throttle lever`) or,
without `label`, its name. To invert an
axis for themselves, they swap those two keys in the options; to invert it for everyone, the definition swaps `up` and
`down`.

**The driver's client predicts them**: the position moves there as the input leaves, one step per input as on the server,
and the control it drives enters the predicted driving at once; a correction replays it from the server's state. A
per-seat variable is not predicted, and neither are a passenger's axes: they follow the server.

### Trim

A tail-heavy aircraft makes you hold the stick forward for the whole flight. A `trim` axis (schema 18,
[ADR-223](../../decisions/ADR-223.md)) moves the neutral point of a control: its position **adds** to the input instead of
replacing it.

```json
"controls": ["roll"],
"axes": [
  { "name": "stick", "target": "pitch", "mode": "return", "rate": 3, "return_rate": 5, "up": 1, "down": 2 },
  { "name": "pitch_trim", "target": "pitch", "mode": "trim", "rate": 0.1, "min": -0.4, "max": 0.4,
    "up": 9, "down": 10, "reset": 11, "label": "mymod.axis.pitch_trim" },
  { "name": "roll_trim", "target": "roll", "mode": "trim", "rate": 0.1, "up": 12, "down": 13 }
]
```

- `target` is `steer`, `pitch`, `roll` or `yaw`, already driven at that seat by `controls` or by another axis; otherwise
  loading refuses it. One trim per input. The sum stays within `[-1, 1]`.
- It moves while its command is held, then **stays**: seat left, world reloaded. `reset` brings it back to neutral.
- The player reads its value in the action bar whenever it moves (`Pitch trim : +12 %`); to keep it in view, put a
  dashboard gauge on `input.pitch_trim`.

### Gamepad and joystick

A key is all or nothing; a stick is graded. The client reads the gamepad or joystick plugged into the seated player's
computer, with nothing to declare in the definition:

- **An input in `controls`** takes the position of the stick; a held key wins over it.
- **An axis with a `target`** follows it in proportion: `direct` sits at the stick's position; `return` goes there at its
  `rate` and holds it; `progressive` moves at the share of `rate` the stick asks for. A held command wins.
- **An axis with a `variable`** and the bindings are driven by the **buttons**, one command each.

The settings belong to the player, in the `[input]` section of `axion-client.toml`
([CONFIGURATION](../CONFIGURATION.en.md)): the source of each input, reversed by a leading `-`; the dead zone; the curve;
the command of each button. Out of the box:

| Gamepad | What it drives |
|---|---|
| Right / left trigger | throttle / brake |
| Left stick, sideways | steering and yaw |
| Right stick | pitch (pulled: nose up) and roll |
| `A`, `B`, `X`, `Y` | commands 1 to 4 |
| Left, right bumper | commands 5, 6 |
| Back, start | commands 7, 8 |
| D-pad: up, down, left, right | commands 9 to 12 |
| Left, right stick pressed | commands 13, 14 |

A device GLFW does not know as a gamepad — a joystick, rudder pedals — is set up by the rank of its axes: `axis_0` to
`axis_7`. On the throttle or the brake, such an axis gives its whole travel, end to end. One device is read at a time
(`input.device_rank`), with the window focused and no screen open.

### Gaze and mouse

With **schema 14** ([ADR-208](../../decisions/ADR-208.md) D4), a turret, a searchlight or an arm follows where the
occupant looks, or is driven by the mouse.

```json
"seats": [
  { "name": "gunner", "node": "seat", "role": "driver", "look": true,
    "axes": [ { "name": "elevation", "variable": "gun", "mode": "progressive",
                "source": "mouse_y", "sensitivity": 0.01 } ] }
],
"procedural": [
  { "node": "turret", "channel": "rotation", "axis": "y", "source": "seat.gunner.look_yaw", "scale": -1.0 }
]
```

- **`"look": true`** on a seat: `seat.<n>.look_yaw` and `seat.<n>.look_pitch` tell where its occupant looks, **in the
  seat's frame**, in radians; yaw positive to the right, pitch positive up. A rotation about `y` that follows the yaw
  takes `scale: -1`. Free or silent seat: 0. Without `look`, the source is refused. The API reads it with
  `assembly.look("gunner")`.
- **`source`** on an axis (`mouse_x`: left-right, `mouse_y`: up-down): the mouse drives it instead of `up` and `down`.
  `sensitivity`, within `[-1, 1]`, is how far the position moves per degree of view; negative, it reverses the direction.
  `mode`: `progressive` (the position stays) or `return` (it comes back while the mouse is still); no `rate`. One axis per
  direction and per seat.
- **The camera does not turn** while an axis holds the mouse. The **"free look"** key (your mod's: left Alt in the witness addon) gives the
  mouse back to the camera, the lever keeping its position; so does an open screen.
- The driver's client predicts them like the other axes. Neither gaze nor mouse wakes a vehicle.
- If the mouse no longer raises or lowers a seat's view, the player sat down while looking at the sky or the ground:
  level the view with free look.

### Mouse piloting

At **schema 18** ([ADR-230](../../decisions/ADR-230.md)), you choose, seat by seat, what the driver's mouse does:

| Mode | The mouse | What the seat declares |
|---|---|---|
| `aim`, free mouse | shows **where to go**: the vehicle turns there by itself | `mouse.aim` |
| `stick`, mouse in a circle | moves a cursor in a circle in the middle of the screen: its offset from the centre is **the stick position** | `mouse.stick` |
| `keys`, keyboard | turns the camera; the keys drive | nothing more |

Without `mouse`, a seat stays what it was. A plane that offers all three:

```json
{ "name": "pilote", "node": "siege", "role": "driver", "controls": ["throttle", "brake", "pitch", "roll", "yaw"],
  "mouse": {
    "aim": {
      "pitch": { "gain": 0.06, "damping": 0.021 },
      "roll": { "gain": 0.05, "damping": 0.015, "max_bank": 45, "bank_gain": 1.5 },
      "yaw": { "gain": 0.04, "damping": 0.02, "limit": 0.5 },
      "min_speed": 10
    },
    "stick": { "x": "roll", "y": "pitch" },
    "modes": ["aim", "stick", "keys"]
  } }
```

| `mouse` | When absent | What it is |
|---|---|---|
| `aim` | no free mouse | its settings, below |
| `stick` | no circle | its settings, below |
| `modes` | those that are set up, `aim` first | what the player may choose, the first one when getting in; a single one: you impose it |
| `reticle` | `true` | `false`: AXION draws neither markers nor circle, your mod does |

**The player** changes mode with your mod's "mouse mode" key (`Z` in the witness addon); the choice is kept until they leave the game. A held key wins over the gamepad, which
wins over the mouse: they roll with a key, and the mouse takes the vehicle back when they release it. Free look (left Alt in
the witness addon) gives the mouse back to the camera without changing the piloting. The mouse drives `pitch`, `roll`, `yaw` and `steer`, which the seat
must drive itself, through `controls` or a `direct` or `return` axis. A seat with `mouse` has no axis with a
[`source`](#gaze-and-mouse): the mouse is not taken twice.

#### The free mouse (`aim`)

A circle shows where the player aims, a cross where the vehicle points. The horizon stays level, even on an `attached` view.

| `aim` | When absent | What it is |
|---|---|---|
| `pitch`, `yaw`, `roll`, `steer` | it does not drive this control | a loop |
| `min_speed` | 0 | the speed, in m/s, under which it commands nothing |
| `pointer` | the vehicle body | the node whose front (`-Z`) the cross shows: a gun carried by a joint |

| A loop | When absent | What it is |
|---|---|---|
| `gain` | required | command per degree of error: at 0.05 it is full at 20° |
| `damping` | 0 | command removed per degree per second of rotation: what prevents overshoot |
| `max_rate` | none | the rotation speed not to exceed, in degrees per second; needs `damping` |
| `limit` | 1 | the largest command |
| `max_bank` (`roll`) | required | the bank asked for at most, in degrees, up to 90; a nimble vehicle exceeds it a little in a U-turn |
| `bank_gain` (`roll`) | 1 | degrees of bank per degree of sideways error |
| `reverse` (`steer`) | `invert` | in reverse, `invert` steers the other way (wheels, `clutch_brake` tracks); `keep` does not (`differential` tracks) |

**Tuning the gains.** Start with `gain` alone, enough for the vehicle to turn briskly. If it overshoots and swings around the
aim, raise `damping` until it stops cleanly: a third of `gain` is a good start. A heavy vehicle needs more `damping`. A small
remaining error comes from a constant effort (a plane that must be held nose-up): a [`trim`](#trim) axis takes it over.

- **A car or a tank**: `"aim": { "steer": { "gain": 0.05, "damping": 0.01 } }`. The vehicle takes the aimed heading as it moves
  forward; it does not turn on the spot, except tracks with `pivot`.
- **A turret, an excavator**: `"look": true` on the seat and `"aim": {}`, with no loop. The aim stays fixed in the world when
  the hull turns, and the turret reads `seat.<n>.look_yaw` and `seat.<n>.look_pitch` through the `command` of its
  [joint motors](../PHYSICS.md). A gunner seat works the same way: a passenger does not drive.

Limits: the aim does not go past the vertical (loop with a key) and computes no lead.

#### The mouse in a circle (`stick`)

The camera does not turn. The circle, its centre and the cursor are drawn in the middle of the screen; your mod's recentre key (`V` in the witness
addon) recentres the cursor.

| `stick` | When absent | What it is |
|---|---|---|
| `x`, `y` | at least one | what the horizontal offset (right: positive) and the vertical offset (up: positive) drive: `pitch`, `yaw`, `roll` or `steer` |
| `sensitivity` | 0.025 | the share of the radius travelled per degree the mouse would have turned the view |
| `return_rate` | the cursor **stays** where it is left | it comes back to the centre, at this share of the radius per second |

The cursor does not leave the circle: at the edge the command is full; diagonally each one is 0.71, as on a round stick. A
steering wheel is `"stick": { "x": "steer", "return_rate": 1 }`.

Players set their comfort in `[input]` of `axion-client.toml` ([CONFIGURATION](../CONFIGURATION.en.md)): `stick_radius`, the
size of the circle on screen (it does not change the travel); `stick_deadzone`; `stick_sensitivity`, which multiplies yours;
`stick_invert`, up and down swapped.

Neither mode drives the throttle, nor gives more than a stick could: the server bounds the mouse the same way.

### A complete example: the operator post

`axion:example/control_post` puts both together: a seat, a five-notch lever front right, a load that climbs a mast with
the lever front left, and farther ahead a turret that follows the gaze. Its files are in the JAR and in the repository
(`content/examples/axion/`); `tools/assets/exemple_poste.py` writes its model. To try it: `examples = true` under
`[content]` in `axion-common.toml`, then `/axion spawn axion:example/control_post ^ ^1 ^4`, right-click the base (the
seat faces north), `G` to raise the lever, `H` to lower it. The same axes drive joint motors in
`axion:example/excavator` (boom, stick, bucket) and `axion:example/ferris_wheel` (a wheel's speed): see
[their examples](../PHYSICS.en.md#three-shipped-examples-excavator-ferris-wheel-conveyor).

**The model** (GLB, front toward `-Z`). A track turns about **the origin** of its node: the pivot is placed in the model,
not in the definition.

| Node | Origin | Content |
|---|---|---|
| `poste` (root) | on the ground, centred | base, frame, seat; its `auto_box` colliders as children |
| `siege` (empty) | on the seat pan | where the occupant sits |
| `levier` | its pivot | rod and knob, above it |
| `charge` | its low position | the block that climbs |
| `tourelle` | on its vertical axis | the head; the child `canon` |
| `canon` | at its breech | the barrel toward `-Z`; the child `lampe` |

**The definition**:

```json
{
  "schema": 14,
  "asset": "axion:models/example/control_post.glb",
  "kind": "rigid_object",
  "physics": { "mass": 400.0, "center_of_mass": [0.0, 0.15, 0.0], "collision_group": "assembly",
               "collides_with": ["world", "assembly", "entity_proxy", "debris"] },
  "bodies": [ { "name": "poste", "root_node": "poste" } ],
  "variables": { "levage": { "type": "float", "min": 0, "max": 1, "persist": true, "write": "seat" } },
  "seats": [
    { "name": "operateur", "node": "siege", "look": true,
      "exit_offsets": [[-1.9, 0.0, 0.6], [1.9, 0.0, 0.6]],
      "axes": [ { "name": "levier", "variable": "levage", "mode": "progressive", "rate": 0.5,
                  "detents": [0.0, 0.25, 0.5, 0.75, 1.0], "up": 1, "down": 2,
                  "label": "axion.example.control_post.levier" } ] }
  ],
  "interaction": [ { "node": "poste", "action": "sit", "seat": "operateur" } ],
  "procedural": [
    { "node": "levier", "channel": "rotation", "axis": "x", "source": "var.levage", "map": [[0.0, 0.7], [1.0, -0.7]] },
    { "node": "charge", "channel": "translation", "axis": "y", "source": "var.levage", "scale": 1.1 },
    { "node": "lampe", "channel": "emissive", "source": "var.levage" },
    { "node": "tourelle", "channel": "rotation", "axis": "y", "source": "seat.operateur.look_yaw", "scale": -1.0 },
    { "node": "canon", "channel": "rotation", "axis": "x", "source": "seat.operateur.look_pitch",
      "clamp": [-0.45, 0.8] }
  ],
  "dashboard": { "default": false, "seats": ["operateur"],
                 "gauges": [ { "name": "levage", "kind": "bar", "source": "var.levage", "min": 0, "max": 1,
                               "label": "axion.example.control_post.levier", "anchor": "bottom_left" } ] }
}
```

What to take from it:

- The lever **drives a variable**: its position is the variable, which the load, the lamp and the gauge read. For a
  throttle lever, replace `"variable": "levage"` with `"target": "throttle"`: the engine creates the variable.
- `detents` includes the bounds: release the command and press again to go from one notch to the next.
- The turret goes through no axis: its track reads the gaze. To drive it with the mouse and leave it where it was put,
  give the seat an axis `"source": "mouse_x"` on a variable and let the track read that variable.
- The seat is not `driver`: a driver seat shows the vehicle dashboard (speed, gear, rpm), which has nothing to say here.
  `dashboard` therefore names the seat that sees the gauge and turns the default panel off.
- The key `axion.example.control_post.levier` is translated in `assets/<ns>/lang/fr_fr.json` and `en_us.json`.
- This post is not a vehicle: nothing is predicted there, the lever and the load move on the operator's screen once the
  server has moved them. The turret follows the gaze from the very frame.

### Pitch, roll, yaw

With **schema 14**, the vehicle input also carries `pitch`, `roll` and `yaw`, each within `[-1, 1]`
([ADR-208](../../decisions/ADR-208.md) D3). A seat declares them in `controls`, or an axis drives them
(`"target": "pitch"`). The engine **does not act on them by itself**: they wake the vehicle and keep it awake while they
are not zero, and they read as `vehicle.pitch`, `vehicle.roll`, `vehicle.yaw` — what the driver commands, not to be
confused with `body.pitch`, the body's attitude. A thruster plugs into them through its `command`:

```json
"seats": [
  { "name": "pilot", "node": "seat", "role": "driver", "controls": ["throttle"],
    "axes": [ { "name": "rudder", "target": "yaw", "mode": "return", "rate": 2, "return_rate": 4,
                "up": 9, "down": 10 } ] }
],
"propulsion": { "thrusters": [
  { "name": "bow_yaw", "node": "nose", "drive": "direct", "axis": [1, 0, 0], "max_thrust": 800,
    "reverse": 1.0, "command": "vehicle.yaw" } ] }
```

A seat that declares them in `controls` is driven with the numeric keypad (see below). The signs follow the body's
attitude: pitch **positive nose up**, roll **positive right side down**; yaw is **positive to the right**, like steering.
Since the engine does not act on them, the definition decides what they do. A mod sets them through `DriverInput` (nine
values; the six-value constructor leaves them at zero).

### How the player drives

AXION provides **no keys**: with no mod, a seat only receives the game's own.

| Command | Key |
|---|---|
| Accelerate / brake / steer | the movement keys |
| Handbrake | jump |
| Get off | sneak |

The rest — commands 1 to 16, shifting a manual gearbox up and down, pitch, roll and yaw, free look, the mouse mode and
recentring — comes from **your mod's** keys, which it reports to the engine through an input provider: see
[Input: your keys](entrees.md). The witness addon ships a complete set, with the keys the engine used to give; the example
definitions of this guide are driven with it:

| Command | Witness addon key |
|---|---|
| Shift up / down (manual gearbox) | `R` / `F` |
| Commands 1 to 8 | `G`, `H`, `J`, `K`, `Y`, `U`, `B`, `N` |
| Commands 9 and 10 | page up, page down |
| Commands 11 and 12 | home, end |
| Commands 13 and 14 | insert, delete |
| Commands 15 and 16 | `O`, `I` |
| Pitch nose up / nose down | keypad `2` / `8` |
| Roll left / right | keypad `4` / `6` |
| Yaw left / right | keypad `7` / `9` |
| Free look (mouse-driven seat) | left Alt |
| [Mouse piloting](#mouse-piloting): change mode / recentre the cursor | `Z` / `V` |

All can be rebound (the addon's category in the controls); none takes a key of the base game. When taking a seat, the
player reads `key : label` once for each binding, then `key / key : label` (or the name) for each axis. The key's name is the
one your mod's provider gives; with no name, the line writes the command's number.

### Getting in

A right click seats the player when the collider aimed at is carried by the seat node, by one of its descendants, or by a
node (or one of its ancestors) that has a `sit` interaction. The example buggy's `siege_conducteur` seat has no collider:
that is why the definition above puts the interaction on `chassis`, whose descendant is the collider `chassis_collider`.
Without a clickable shape, the `/ride` command also seats the player:

```text
/ride @s mount @e[type=axion:assembly,sort=nearest,limit=1]
```

Known limitation: the hood of the example buggies cannot be clicked. Closed, its collider lies entirely inside the
chassis one (`chassis_collider`): a click on it hits the chassis and seats the player.

## 9. Animate the wheels and the steering wheel

The engine turns no node by itself: `procedural` tracks do it, on the client.

| Effect | `channel` | `axis` | `source` | `scale` |
|---|---|---|---|---|
| Suspension | `translation` | `y` | `wheel.<wheel>.compression` | `max_travel` |
| Steering | `rotation` | `y` | `wheel.<wheel>.steer_angle` | `-1` |
| Wheel spin | `rotation` | `x` | `wheel.<wheel>.spin_angle` | `-1` |
| Retractable wheel | the leg's `rotation` or `translation` | depends on the model | `wheel.<wheel>.retraction` | `angle` or `offset` |
| Steering wheel | `rotation` | depends on the model | `vehicle.steer` | your choice |

`compression` is 0 in the model's pose. Declare steering **before** spin: each track turns in the frame of the previous
one. The negative `scale` values are those of a model facing `-Z`: with a positive `scale` the wheel would turn
backwards.

The repository's examples show all three tracks on every wheel they animate: the buggy and its three variants in the
sample addon (compression, then steering of the front wheels, then spin), and the motorbike (its fork steers, both
wheels follow the suspension). `VehiculesDuDepotTest` requires it of every example, and draws the pose: steered to the
right, the front wheels turn their front to the right and keep their axle horizontal; at mid travel, each wheel rises
by half its `max_travel`.

!!! tip "Judging a wheel's direction"
    A wheel of revolution (a smooth cylinder) does not show its direction: turned either way, it is drawn the same.
    Paint a mark on your model's wheel, a bar from the hub to the tread for instance. The example buggies carry one, a
    light bar on the outer face of each wheel; `./gradlew runFilmBuggys` films `axion:example/buggy` while driving: the
    mark must turn clockwise, seen from the vehicle's right side.

Other useful sources: `vehicle.speed`, `engine.rpm`, `engine.running`, `transmission.gear`, `var.<name>`, `input.<axis>`,
`seat.<n>.occupied`, `seat.<n>.look_yaw` and `look_pitch`. The `visibility`, `emissive` and `color` channels set the appearance.

### Reading attitude, bodies and joints

At schema 12, a track, a gauge or a controller can read the state of bodies and joints
([ADR-204](../../decisions/ADR-204.md) D5):

| Source | Value |
|---|---|
| `body.yaw`, `body.pitch`, `body.roll` | attitude of the root body, in radians: yaw positive turning west, pitch **positive nose up**, roll **positive when the right side goes down** |
| `body.linear_speed`, `body.angular_speed`, `body.vertical_speed` | speeds (m/s, rad/s), vertical positive upwards |
| `body.altitude` | height of the root body's origin, in blocks |
| `body.on_ground`, `body.in_fluid` | 1 if any body touches the ground (or a wheel bears load), or is in a fluid |
| `body.immersion` | submerged fraction of the root body, 0 to 1 |
| `body.<body>.<field>` | the same fields for a named body of `bodies` |
| `body.airspeed` | schema 15: speed relative to the air, wind included (m/s) — the airspeed indicator |
| `body.angle_of_attack`, `body.sideslip` | schema 15: angle of attack, **positive when the air comes from below** (nose above the flight path), and sideslip, **positive when the body slides to its right** (rad) |
| `env.wind_x`, `env.wind_y`, `env.wind_z`, `env.wind_speed` | schema 15: the wind at the root body, gusts and a mod's zones included, and its speed (m/s); `view.environment()` gives the whole environment at the vehicle |
| `env.air_density`, `env.air_temperature` | schema 15: air density at the root body's altitude (kg/m³) and its temperature (K); see [a dimension's environment](../PHYSICS.en.md#a-dimensions-environment) |
| `joint.<name>.position`, `.velocity` | angle of a hinge from the model's pose (rad), travel of a slider or length of a rope (blocks), and their rate |
| `joint.<name>.force`, `.torque`, `.jammed`, `.broken` | what the joint transmits (N, N·m), jammed, broken |
| `joint.<name>.command` | schema 18: the target a servo applies, the speed a [commanded joint motor](../PHYSICS.en.md#commanded-motors) applies; with no commanded motor, or broken, no value |
| `track.<name>.speed`, `.travel`, `.on_ground`, `.slip`, `.slip_lateral`, `.load` | schema 18: a [track](#tracks) — its band's speed (m/s), its path (blocks), contact, slips, load (N) |
| `road_wheel.<node>.compression` | schema 18: the compression of a track's road wheel, −1 to 1 |
| `surface.<name>.speed`, `.travel` | schema 18: the commanded speed of a [moving surface](../PHYSICS.en.md#moving-surfaces) (blocks/s, signed) and the distance it has travelled (blocks) |

An artificial horizon, for instance: a `rotation` track about `z` reading `body.roll`, a `translation` along `y`
reading `body.pitch`. A controller reads the same values, typed, through `view.body()` or `view.body("arm")` (a
`BodyView`: attitude, velocities in the world and in the body frame, altitude, contact, immersion).

A controller that reads them can also **push and turn a named body**: `out.force("arm", …)` and `out.torque("arm", …)`,
in the body's frame or the world's, predicted on the driver's client — an arm held level, a control surface, a vectored
nozzle. See [Tuning](regler.en.md); `/axion debug forces on` draws them.

Other players see these values move: the server sends them the contact, immersion and joint state that your tracks,
gates and gauges read, and nothing else. `/axion sources <target> [prefix]` lists every source of the targeted assembly
with its value on the server: `/axion sources @e[type=axion:assembly,limit=1,sort=nearest] body.`.

## 10. Put it in game

1. Check without starting the game: `./gradlew checkAxionContent` ([testing](tester.md)).
2. Run `./gradlew runClient` and open a creative world.
3. Take your vehicle from the **AXION vehicles** creative tab and right-click the ground.
4. Get in, switch ignition on (`G`), drive.

`/axion spawn <your_modid>:my_buggy ^ ^1 ^3` places it too (operator level 2).

### The item and the creative tab

Every loaded vehicle shows up in the "AXION vehicles" tab, with nothing to write: AXION has a single item,
`axion:vehicle`, which carries the definition id. `/give @p axion:vehicle{"axion:def":"<your_modid>:my_buggy"}` gives it.

With **schema 13**, an optional section gives its name and icon:

```json
"item": { "name": "vehicle.my_modid.my_buggy", "icon": "my_modid:my_buggy" }
```

| Key | What it does | Without it |
|---|---|---|
| `name` | the **translation key** of the name, to write in `assets/<ns>/lang/` (not a text) | the key is `axion.vehicle.<ns>.<path>`; untranslated, the name comes from the id ("My buggy") |
| `icon` | the item model `assets/<ns>/models/axion_icon/<path>.json` | the AXION icon |

An icon model is an ordinary item model; its texture lives under `textures/item/`:

```json
{ "parent": "minecraft:item/generated", "textures": { "layer0": "my_modid:item/my_buggy" } }
```

**Placing.** Right-click a block or water. The vehicle faces where you look, rests on the aimed point and, if it would
cover you, moves ahead of you. The item is used up in survival, not in creative. Placing is refused, using nothing up and
saying why above the hotbar, when there is no room (the model's box must be free of blocks, living things and
assemblies), when you cannot build there, or when the definition is gone (the item is then kept). It is also refused
when the dimension already holds `limits.max_assemblies_per_dimension` loaded assemblies (4096 by default,
[configuration](../CONFIGURATION.md)); `/axion spawn` and the API stop at the same cap.

To list your vehicles in **your own** tab, see [the API](../API.md#listing-your-vehicles-in-your-own-tab).

To see what the engine computes, on the client: `/axion debug wheels on`, `/axion debug suspension on`,
`/axion debug raycasts on`, `/axion debug colliders on`.

### When it does not work

The engine's messages are in French.

| Symptom | Likely cause |
|---|---|
| The definition does not load | the log (`logs/latest.log`) names the file and the JSON path; `/axion defs list` |
| `une roue déclare son rayon` ("a wheel declares its radius") | `radius` is missing |
| `contredit $.steering.steered_wheels` (or `drive_wheels`) | a flag and a list contradict each other |
| The vehicle sinks or sits on the bump stops | `stiffness` too low, or wheels badly placed in the model |
| It goes through walls | no collider |
| It does not move | ignition off (starter), no driven wheel, or handbrake; wheelless: a thruster whose store is empty, or bound to a source worth 0 |
| The wheels do not turn on screen | no `procedural` track on the wheel node |
| Right click does nothing | no collider on the seat and no `sit` interaction (section 8) |

## Going further

- [Tune a vehicle](regler.md): another engine, brakes or tires on one instance only.
- [Tires and wear](pneus.md) · [Rain, snow and grip](meteo.md) · [Engine, starter and ignition](moteur.md)
- [Vehicle cameras and dashboard](cameras.md) · [Attachments](attaches.md) · [Listening to a gesture](ecouter.md)
- [The Java API](../API.md): spawn, drive and change a vehicle from your mod.
- [The witness addon's example definitions](moteur.md): diesel, electric and hybrid buggies.

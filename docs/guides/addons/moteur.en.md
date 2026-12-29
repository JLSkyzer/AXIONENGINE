# Engine, starter and ignition

A vehicle can have an engine that **starts**: it stays stopped until the driver switches the ignition on
([ADR-176](../../decisions/ADR-176.md) D1). With no starter declared, the engine always runs, as before: nothing changes
for your existing definitions.

## Declaring the starter

At schema 7, in `powertrain.engine`:

```json
"powertrain": {
  "engine": { "torque_curve": [[0, 0], [1500, 90], [3500, 120]], "idle_rpm": 900, "max_rpm": 6500,
              "inertia": 0.15, "braking_torque": 15.0,
              "starter": { "time": 0.8, "variable": "contact" } }
},
"variables": {
  "contact": { "type": "bool", "default": false, "replicate": "all", "write": "driver" }
},
"seats": [
  { "name": "conducteur", "node": "siege", "role": "driver",
    "bindings": [ { "command": 3, "label": "mymod.contact", "variable": "contact", "mode": "toggle" } ] }
]
```

- **`time`**: how long the starter turns, 0.05 to 10 seconds.
- **`variable`**: the ignition. A **boolean of the assembly** that **you do not save** (no `persist`): an ignition saved
  "on" would restart the engine on every load. A per-seat variable is not predicted on the client: it is refused. The
  generic command that flips it is an ordinary binding (`toggle`), as for any variable.

## What the engine does

- **Ignition on** (the rising edge of the variable): the starter turns for `time` seconds — the engine still gives
  nothing — then the engine catches, at idle.
- **Ignition off**: the engine stops at once, starter included.
- **Stopped**: no torque, zero engine speed, no load. An **automatic** gearbox goes to neutral; a **manual** one keeps
  its gear, like a car, and engine braking remains. The parking brake stays on with no driver.
- **A driver getting out does not stop the engine**: the variable says whether the ignition is on.
- **A parked vehicle starts**: the ignition alone wakes it.
- **Body recreated**: when the world stops tracking your vehicle and then picks it up again, an engine that was
  running is still running, without the starter turning again ([ADR-198](../../decisions/ADR-198.md)). The
  ignition, still on, keeps it running.
- **Saving**: the save records whether the engine was running. On load the ignition, which is not saved, is off: the
  engine stops on the first step. Turn the ignition on again to start it.
- **A running engine does not stall** (ADR-159 D6): nothing here opens stalling.

## Reading it

The `engine.running` source is 1 while the engine runs, 0 otherwise: a procedural track can light a lamp or cut a
sound. Your mod reads it through `assembly.source("engine.running")` in the API, and a mod sets the ignition by writing the variable.

## The tank and the battery

A schema 7 definition can declare its energy ([ADR-176](../../decisions/ADR-176.md) D3):

```json
"energy": {
  "fuel": { "capacity": 40.0, "unit_mass": 0.75, "consumption": [[0.0, 0.4], [1.0, 9.0]] },
  "battery": { "capacity": 1.0, "starter_draw": 0.02, "charge_rate": 0.002 }
}
```

- **`fuel.consumption`**: litres per hour according to engine load (0 to 1), multiplied by engine speed over maximum speed.
  Loads strictly increase.
- **`unit_mass`**: the mass of a litre. It requires `physics.mass`, which is then the **dry mass**.
- **`battery`**: the starter draws `starter_draw` per second from it, a running engine gives back `charge_rate`. It requires a
  `starter`.
- **Empty tank**: the engine stops, and does not restart without a new ignition edge. **Empty battery or empty tank**: the
  starter does not turn.
- **A sleeping vehicle burns nothing**: combustion follows being awake, like the rest of the simulation.
- With no `energy`, nothing changes.
- Energy feeds a powertrain: a definition without `powertrain` — a trailer — cannot declare it.

- **Mass follows fuel**: `physics.mass` is the **dry** mass, and the engine adds `unit_mass` × the remaining fuel — in steps
  of 1/255 of the capacity, so the vehicle is not woken for every drop. The cause is called `axion:energy`, it shows in
  `/axion params`, and it is not saved: it is recomputed.
- **Saving**: fuel and battery are kept (`axion:energy`); a reloaded vehicle resumes with the fuel it had, not a full tank.

## Filling and reading the energy

- **API**: `assembly.energy()` gives `fuel()`, `fuelCapacity()`, `fuelRatio()`, `battery()`; `refuel(litres)` pours, and returns what
  went in (never more than what is missing); the fill reaches the native side without waking the vehicle.
- **Command**: `/axion energy <target>` shows the energy; `/axion energy <target> refuel <litres>` fills, `battery <charge>` sets the
  battery (operators, logged).
- **Interaction**: a `refuel { "litres": 5 }` action in an interaction's `actions` list pours into the definition's tank. AXION ships
  no pump: your content makes it.
- **Sources**: `energy.fuel` (litres), `energy.fuel_ratio` and `energy.battery` (0 to 1) for a procedural track or a gauge.

The example buggy has a starter (`contact` variable, command 3), a 20-litre tank and a battery: it is the model for all of the above.

## Several typed stores (schema 8)

At schema 8 you name your stores and what they hold ([ADR-182](../../decisions/ADR-182.md)): a diesel engine only takes
diesel, a tank trailer carries water, a battery charges slowly.

```json
"schema": 8,
"energy": {
  "stores": [
    { "name": "diesel", "carrier": "axion:diesel", "capacity": 60.0, "unit_mass": 0.84 },
    { "name": "tank", "carrier": "mymod:water", "capacity": 800.0, "unit_mass": 1.0, "max_fill_rate": 5.0 }
  ],
  "battery": { "capacity": 1.0, "starter_draw": 0.02, "charge_rate": 0.002 }
},
"powertrain": {
  "engine": { "torque_curve": [[0, 0], [1500, 260], [3500, 240]], "idle_rpm": 800, "max_rpm": 4500,
              "inertia": 0.3, "braking_torque": 40.0,
              "starter": { "time": 1.0, "variable": "contact" },
              "fuel": { "store": "diesel", "consumption": [[0.0, 0.8], [1.0, 16.0]] } }
}
```

(The rest of `powertrain` — gearbox, driven wheels — is that of an ordinary vehicle.)

- **Up to 4 stores**, the `energy.battery` battery included.
- **`carrier`**: what it holds, an identifier you choose freely (`axion:diesel`, `axion:petrol`, `mymod:hydrogen`…). The
  engine treats none of them specially. Without a `carrier`, the store takes anything.
- **The unit is your content's**: litres, kilograms… Capacity, consumption, `unit_mass` and fills all use the same one.
- **`unit_mass`**: the mass of one unit, added to `physics.mass` (the dry mass). The vehicle weighs the sum of its stores.
- **`max_fill_rate`**: the units that can be poured in per second, at most. Absent: no limit.
- **`engine.fuel`**: the store the engine burns, and its consumption in units per hour (same rules as schema 7).
  `energy.fuel` does not exist next to `stores`.
- **The starter** draws the `energy.battery` battery, or a store: `"starter": { "time": 1.0, "variable": "contact",
  "store": "auxiliary", "draw": 0.02, "charge_rate": 0.002 }`. Not both, and not the store the engine burns.
- **Without an engine**: a definition may declare stores without a `powertrain` — a tank trailer weighs what it carries. It
  must have wheels (`wheels`).
- At schema 7, the tank and the battery read as the `fuel` and `battery` stores: nothing to change.

### A drop tank, a tanker that refuels

At schema 18, a store can empty into the assembly attached to one of its sockets: a spare tank under a wing, a towed tanker, a
station at the end of a hose.

```json
"sockets": [ { "name": "rear", "accepts": ["rigid", "magnet"] } ],
"energy": { "stores": [
  { "name": "spare", "carrier": "axion:kerosene", "capacity": 60.0, "unit_mass": 0.8,
    "feed": { "socket": "rear", "rate": 4.0 } }
] }
```

- **`feed.socket`**: the socket of **this** definition the store empties through; **`feed.rate`**: its rate, in units per second
  (more than 0, at most 100,000). Make it larger than what the carrier burns.
- **The carrier declares nothing**: its stores that take the `carrier` fill up in the order it declares them. The
  `max_fill_rate` of its store bounds what goes in. Two tanks on the same store empty together, in proportion to their rates.
- **A tank needs no wheels**: `"kind": "vehicle"` is enough from schema 12 on. It weighs what it holds, and its carrier feels it
  through the attachment.
- **The valve**: the rate is the `energy.<store>.feed` parameter. A variable closes it through a modifier, and the API sets it
  with `Parameters.storeFeed("spare")`:

```json
"tuning": { "modifiers": {
  "valve_closed": { "parameter": "energy.spare.feed", "operation": "multiply_total",
                    "variable": "valve", "values": [-1, 0] }
} }
```

- **Dropping it**: see [Attachments](attaches.md#dropping-a-tank). The tank keeps what is left, and weighs it.
- **Good to know**: the carrier's gauge shows its own store, not the tank's. An engine that ran dry does not restart by itself
  when fuel comes back: start it again. An empty tank stays attached until someone drops it. `max_fill_rate` bounds the
  attachments on one side, your calls to `fill` on the other.

`/axion energy <target>` tells which socket a store empties through, at what rate, and whether something is attached there.

### Filling a typed store

A fill of another kind does not go in. Your pump or charger calls the API every tick; `max_fill_rate` bounds what goes in,
whatever it asks for.

- **API**: `assembly.energy().store("tank")` gives `carrier()`, `capacity()`, `amount()`, `ratio()`;
  `fill(carrier, amount)` returns what went in; `set(amount)` sets the content. `stores()` gives them all. `refuel(litres)`
  only pours into an untyped engine tank.
- **Interaction**: `refuel { "carrier": "axion:diesel", "amount": 5 }` pours into the first store that takes it and has
  room; add `"store": "diesel"` to aim at one. The `{ "litres": 5 }` form stays reserved for the untyped tank.
- **Command**: `/axion energy <target>` lists the stores; `/axion energy <target> refuel <amount> <carrier>` pours
  (operators, logged).
- **Sources**: `energy.<store>.amount` (in its unit) and `energy.<store>.ratio` (0 to 1), for a track or a gauge.
  `energy.fuel`, `energy.fuel_ratio` and `energy.battery` still mean the engine's store and the starter's.
- **Saving**: each content is kept under its store's name. Rename a store with a `rename.stores` migration
  ([ADR-175](../../decisions/ADR-175.md)); a removed store stays in the save and the log says so (`E-7012`); a new store
  starts full.

## The electric motor (schema 8)

A vehicle can have up to **4 electric motors** ([ADR-182](../../decisions/ADR-182.md) D3), with or without a combustion
engine.

```json
"energy": { "stores": [ { "name": "traction", "carrier": "axion:electricity", "capacity": 40.0, "max_fill_rate": 0.014 } ] },
"powertrain": {
  "electric_motors": [
    { "name": "rear", "store": "traction", "variable": "ignition",
      "torque_curve": [[0, 150], [4000, 150], [9000, 60]], "max_rpm": 9000, "efficiency": 0.92,
      "regen": { "lift_off": 20, "brake": 60, "efficiency": 0.7 },
      "coupling": { "wheels": ["rear_left_wheel", "rear_right_wheel"], "ratio": 8.0 } }
  ]
}
```

- **The store is counted in kWh**: a `capacity` of 40 is a 40 kWh battery; `max_fill_rate` is in kWh per second.
- **Torque**: the curve (rpm, N·m at the motor) times the throttle, from 0 rpm. Beyond `max_rpm`, nothing. No idle, no
  starter, no clutch.
- **Consumption**: the power `torque × speed` divided by `efficiency` (0.9 when undeclared). Empty store: the motor gives
  nothing.
- **Regeneration**: with the throttle released, the motor holds the wheels with `lift_off` N·m, plus `brake` N·m at full
  brake pedal, and returns the energy taken to its store, times `regen.efficiency` (0.7 when undeclared). It brakes like a
  brake: it can hold the vehicle at rest, never drive it back. Full store: no regeneration, the brakes remain. ABS releases
  it with the brake. Without `regen`, none.
- **`coupling`**: wheels and their reduction ratio (torque shared equally). Without `coupling`, the torque adds at the
  gearbox input: gears, `final_drive` and differential apply — without `transmission`, the direct gearbox of ratio
  `final_drive`.
- **Reverse**: the direction the gearbox engaged, as for a combustion engine (brake held at rest with a direct or
  automatic gearbox). Neutral: the motor does nothing.
- **`variable`** (optional): a boolean of the assembly that enables the motor; without it, it always is. You may save it
  (`persist`): an enabled motor gives nothing without a pedal.
- **Without a combustion engine**: omit `engine`. `engine.running` stays 0, and the `engine.max_rpm` parameter does not
  exist. Driven wheels (`drive_wheels`) are required only for a motor coupled to the gearbox.
- **Sources**: `motor.<name>.rpm` (rpm, positive in the engaged direction) and `motor.<name>.power` (kW, negative while
  regenerating) for a gauge or an animation; `energy.<store>.ratio` for the battery gauge.

## The hybrid (schema 8)

With `engine` **and** `electric_motors`, the vehicle is a hybrid ([ADR-182](../../decisions/ADR-182.md) D4).

**In parallel**, the torques add up and the same pedal drives both. A stopped combustion engine stays declutched: with the
ignition off, the vehicle drives on electricity alone. The strategy is yours: each electric motor has the
`motor.<name>.torque` parameter ([Tuning](regler.md)) — its curve's peak, in N·m — which a variable, a modifier or your
mod's controller lowers, cuts or boosts. At 0 the motor gives nothing; its regeneration remains. It is tuned separately by
`motor.<name>.regen`, for a motor that declares `regen`: the factor of both its torques, lifting off and braking — an
"eco" driving mode at 2, free coasting at 0.

**As a range extender**, the combustion engine **never** drives the wheels: it charges a store.

```json
"engine": {
  "torque_curve": [[0, 0], [1500, 45], [3500, 60], [6500, 45]], "max_rpm": 6500,
  "fuel": { "store": "petrol", "consumption": [[0.0, 0.4], [1.0, 9.0]] },
  "generator": { "store": "traction", "power_kw": 20.0, "efficiency": 0.9, "start_below": 0.2, "stop_above": 0.8 }
}
```

- It **starts** when `traction` drops below `start_below` (0.2 when undeclared) and **stops** at `stop_above` (0.8).
- It runs at its most powerful speed, charges at most `power_kw` — never more than the engine gives, efficiency included
  (`efficiency`, 0.9) — and burns its fuel along its curve.
- With a `starter`, it only starts with the ignition on; without one, whenever the store asks for it.
- It keeps the vehicle awake while charging; a vehicle already asleep only starts once woken (a driver, the ignition).
- Driven wheels are only required for an electric motor coupled to the gearbox.
- `engine.running`, `engine.rpm` and `engine.load` follow it.

## Three complete examples

The example mod (`java/addon-temoin`) carries three vehicles ready to copy, on AXION's buggy model; each has its
in-game test. Spawn them with `/axion spawn example_addon:electric_buggy` (or `diesel_buggy`, `hybrid_buggy`); command 3
switches the ignition (the witness addon's `J` key: [Input](entrees.md)).

=== "Electric"

    ```json
    --8<-- "java/addon-temoin/src/main/resources/axion/definitions/electric_buggy.json"
    ```

    ```java
    --8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddonGameTests.java:electric"
    ```

=== "Diesel"

    ```json
    --8<-- "java/addon-temoin/src/main/resources/axion/definitions/diesel_buggy.json"
    ```

    ```java
    --8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddonGameTests.java:diesel"
    ```

=== "Range-extender hybrid"

    ```json
    --8<-- "java/addon-temoin/src/main/resources/axion/definitions/hybrid_buggy.json"
    ```

    ```java
    --8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddonGameTests.java:hybrid"
    ```

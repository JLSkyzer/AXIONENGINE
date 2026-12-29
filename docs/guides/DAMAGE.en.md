# Impacts

What the engine computes when something hits, crushes or presses on an assembly (C-41, [ADR-235](../decisions/ADR-235.md)).
Today it computes the impacts and bends the collision along the deformation field; what they damage, and what is shown, comes with the
other work items of M6.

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
micrometres. On the client, a player is still stopped by the former shape: prediction will follow in another M6 work package. Details are in
[ADR-238](../decisions/ADR-238.md).

## Assumptions and limits

The model is a real-time approximation (R-1155), neither a Hertz contact nor a finite element computation: the material flows at constant
pressure under a sphere, the print is a shallow cap (at most half the radius), and strain rate does not matter. Details are in
[ADR-235](../decisions/ADR-235.md).

The `damage.*` keys are in the [configuration](CONFIGURATION.md). `/axion metrics` gives the `axion.impact.*` counters: impacts, energy in
joules, merged, rejected, energies clipped to `damage.max_impact_energy`, clamped depths.

# Scaling a seat

A player sitting in your vehicle is, by default, a Minecraft player: 1.8 m tall, in the game's seated pose, with the game's eye. If
your model is bigger or smaller than Minecraft, the player floats above or sinks into the seat. A seat sets what it does with its
**occupant** ([ADR-177](../../decisions/ADR-177.md) D1), from schema 7:

```json
"seats": [ { "name": "driver", "node": "seat",
             "occupant": { "pose": "sit", "scale": 0.67, "eye": [0, 0.75, 0.05] } } ]
```

All three keys are optional; a seat without `occupant` keeps Minecraft's pose, scale and eye.

## The three settings

- **`pose`**: `sit` (seated, the game's pose, the default) or `stand` (standing: a firing platform, a standing post). Standing, the
  player's **feet** are at the seat's node, without Minecraft's mount offset; seated, it is the seat of the pants that is there.
- **`scale`**: from 0.25 to 4, **1 by default**. The occupant is **drawn** at this scale, around the seat's point: its size changes,
  not the place where it sits.
- **`eye`**: the occupant's first-person eye, in the seat node's frame, in metres. Without it, it is Minecraft's eye **multiplied by
  `scale`**: an occupant at 0.67 sees from 0.67 times lower. A camera view that declares its own `eye` (see
  [cameras](cameras.md)) keeps it. A passenger's right click starts from that eye on the server too: you aim at what you
  see. The server does not know a declared view's `eye`: from such a view, the click still starts from the seat's eye.

## Two ways to match the model and the player

AXION allows both, your choice:

1. **Scale the model up or down** and keep `scale` at 1: a model scaled ×1.5 in Blender, for instance, around a Minecraft player who keeps their size.
2. **Keep the model at its real size** and set `scale`: the same model at 1, with `scale` at 0.67 (1 ÷ 1.5) on every seat.

The choice depends on what you want elsewhere. A model at its real size behaves like it does in the game wherever it is used
(another body, another mod); a seat scale spares you from redoing a model you do not control.

## What does not change

- **The player's collision box** stays a Minecraft player's. The scale touches the drawing only: the safe exit (R-711), hits, what
  the server reads, all of it stays what a normal player does.
- **Other players** see the occupant at the same scale: `scale` comes from the definition, which every client reads.
- **Third person**: the camera backs away from the eye Minecraft placed; `eye` and `scale` change nothing there.

## Good to know

- The player's name, above them, is drawn with them: it follows the scale.
- A passenger who is not a player — a seated mob — turns with the vehicle, as in a boat.
- Seated or standing, the server places the player at the same node; only the height differs (the mount offset, 0.35 m for a seated
  player).
- The API writes these fields like the others: `seat("driver", s -> s.occupant(o -> o.scale(0.67)))`.

## Several poses, chosen by the player

At schema 16 ([ADR-209](../../decisions/ADR-209.md) D4), a seat can offer **several poses**, which its player chooses:

```json
"variables": { "posture": { "type": "int", "min": 0, "max": 2, "scope": "seat", "write": "seat" } },
"seats": [ { "name": "rider", "node": "saddle",
             "occupant": { "pose_variable": "posture", "poses": [
               { "pose": "ride", "lean": 25 }, { "pose": "sit" }, { "pose": "stand", "lean": 10 } ] },
             "bindings": [ { "command": 1, "variable": "posture", "mode": "cycle", "values": [0, 1, 2] } ] } ]
```

- **`poses`**: one to eight poses. Each has its `pose` and its **`lean`**, the torso leaning forward, from −60° to 60°
  (negative: backward). The first one is the pose of a player who chose nothing.
- **`pose_variable`**: the variable that says which pose is taken (its rank in `poses`, rounded and clamped). It is **an integer,
  per seat, received by everyone** (`"type": "int"`, `"scope": "seat"`, and `replicate` left at `all`): every player sees the
  occupant in the pose they took. Required as soon as there are two poses.
- **The player changes pose** with a seat command that cycles the variable (`bindings`, `cycle`); a mod writes it through
  the API like any variable.
- `poses` replaces `pose`: declare one or the other.
- The lean tilts **the whole drawing** forward, around the seat (seated) or the feet (standing): seated, the legs follow.
- Through the API: `occupant(o -> o.poseVariable("posture").poseChoice("ride", p -> p.lean(25)).poseChoice("sit"))`.

### The rider posture: `ride`

`ride` (schema 16), as `pose` or within `poses`, seats the player **as a two-wheeler rider**: arms reaching for the
handlebar, legs on either side of the saddle. Give it a `lean` to bend the torso toward the handlebar. Other players see it
too. A humanoid mob that animates its own arms (zombie, skeleton) keeps its arms. The legs do not follow the torso: whatever
the `lean`, they stay forward of and below the hips, on either side of the saddle.

## Leaning with the vehicle

When the vehicle leans — a slope, a banked turn, a barrel roll, a loop —, **the occupant leans with their seat**
([ADR-209](../../decisions/ADR-209.md) D3): they stay seated in it, roll and pitch included, upside down as well as vertical.
There is nothing to declare.

**Seated, their body faces the front of the seat**, even when the player climbed on while aiming at the flank (standing,
they turn freely): arms and legs go
where the seat expects them, and the head looks where the player looks, up to 85° to either side.

- It is the **drawing** that leans, for every player who sees it, whatever view the occupant chose: the view (`attitude`, see
  [cameras](cameras.md)) sets what *they* see, not where their body sits.
- It leans **around the seat point**, like the scale.
- **Their name** stays upright, above their leaning head.
- **Their collision box** stays upright: Minecraft collisions are upright boxes.
- Their head looks **where the player looks, in the seat frame** (amendment A275): nose-up, banked or on their back, the
  head's nose follows the direction of the gaze, not a world pitch laid on a tilted body. On a level seat nothing changes.
- Seated or in `ride`, an occupant's drawing, seen by another client, **turns exactly as the seat does**, poles of the loop
  included. Standing, the body carries a yaw offset from the seat that the network delivers slightly late: past a pole (nose
  vertical), a `stand` occupant seen by another client can spin on themselves for a moment — a known limit, recorded in
  [ADR-209](../../decisions/ADR-209.md), "Closure".

## The player mannequin

To tune `scale` or `eye` in Blender without launching the game, AXION provides the **player mannequin** ([ADR-177](../../decisions/ADR-177.md)
D2, CAP-56): a Minecraft player at his true dimensions, as a GLB.

```powershell
axion-cli mannequin mannequin
```

writes `joueur_large.glb` (4-pixel arms) and `joueur_fin.glb` (3-pixel arms) into the folder, and refuses to overwrite without `--force`.

- **Its dimensions are written nowhere**: they are read from Minecraft's player model, baked the way the client does
  (`PlayerModel.createMesh`). The model is 1.875 m tall — the 0.9375 scale that the renderer applies to players —, the collision box
  1.8 m. Twelve parts, articulated at the game's pivots: `head`, `body`, the arms and the legs, and the second layer of each
  (`hat`, `jacket`, `right_sleeve`, `left_sleeve`, `right_pants`, `left_pants`).
- **Three poses**, one single-frame clip each: `stand`, `sneak` and `sit` (the mount pose). They come from the game's `setupAnim`, not
  from a drawing.
- **Put on a seat**: parent the mannequin's root node (`joueur_large` or `joueur_fin`) to your model's `SEAT` node **without
  touching its position, rotation or scale**: they now read in the seat's frame (in Blender, after `Ctrl+P`, use `Alt+P` ›
  *Clear Parent Inverse*). Play the `sit` clip. The origin of the player's entity is then **0.35 m below the node** — Minecraft's mount
  offset —, where the server puts it. It looks towards `-Z`, AXION's front.
- **To match the model and the player**: put the mannequin on the seat and scale the model (first convention). For the second one,
  insert an empty node between the two: child of the `SEAT`, with no offset or rotation, scaled by your `scale`, and parent of the
  mannequin's root; then read on it where the head and the eye fall. **Do not scale the root itself**: in the `sit` pose its origin is
  1.06 m above the seat, and the mannequin would grow around that point, not around the seat as in the game.
- **Its texture** is neutral, in a skin's layout (64 × 64), tinted by part so you can find your way: no Mojang texture.
- **It never diverges from the game**: `./gradlew genMannequin` writes it from the game's model, and the render bench compares every
  vertex of both files, in the three poses, with what the game draws (1 mm), then the seated player with the origin that the seated
  mannequin puts below the node. If Minecraft changes its model, the bench fails and is fixed with `./gradlew genMannequin`.

## Reading seats from an addon

`assembly.seats()` returns an assembly's seats, in the definition's order: their name, their occupant's pose and scale. Call
it on the server, like the rest of the API.

```java
for (Seat seat : assembly.seats()) {
    if (seat.pose() == Seat.Pose.STAND) {
        // a standing post: seat.name(), seat.scale()
    }
}
```

The list is empty for an assembly without seats, or until its definition is ready.

## Seating, reading the occupant, ejecting

Three methods name a seat ([ADR-199](../../decisions/ADR-199.md)), on the server:

```java
SeatResult result = assembly.seat("passager", player);   // seats, or says why not
if (!result.seated()) {
    // result.status(): UNKNOWN_SEAT, OCCUPIED, REFUSED (result.message() is the refusal key), CANNOT_RIDE
}
Optional<Entity> who = assembly.occupant("conducteur");  // empty if the seat is free
boolean left = assembly.eject("passager");                // false if nobody was there
```

- **`seat`** goes through your `SeatListener`s, like a player's click: a refusal comes back as `REFUSED`, and the
  player reads the reason in their action bar. A passenger of this assembly changes seat; someone already in that
  seat stays there (`SEATED`).
- **`eject`** is an ejection: nothing refuses it, and your listeners receive `exited(…, "ejected")`. The passenger
  gets off where an ejection finds room (the seat's exits, then the nearest spot).
- **An unknown seat name** makes `occupant` and `eject` throw an `IllegalArgumentException` that names it; `seat`
  returns it as `UNKNOWN_SEAT`. Until the definition is ready, no name is known.

## Seeing what the seat sets

`/axion debug seats on` draws, at each seat, the occupant at the set scale and a cross at its eye in orange, and a player's collision box in grey,
which the scale does not touch.

The test definition `axion:test/siege_occupant` (in `content/test`) sets both seats; the GameTest
`lOccupantReglePoseEchelleEtOeilEtSaBoiteResteCelleDuJoueur` checks its pose, scale, eye and box.

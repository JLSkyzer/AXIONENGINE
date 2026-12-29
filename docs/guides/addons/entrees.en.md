# Input: your keys

**AXION provides no keys.** A vehicle is driven with the game's movement keys (forward, back, steer, jump, sneak);
everything else — the commands of your dashboard, a gearbox's gear, a plane's pitch, the mouse mode — goes through **your
mod's keys**. You add them like in any Minecraft mod: Java `KeyMapping`s that you name, file under your own category in
the Controls menu, and the player rebinds. Then you tell AXION what they command, through an **input provider**.

Why this split: the engine does not know which key suits you, nor which one another mod already took. It only knows which
commands a seat can receive; your mod chooses how the player gives them — keyboard, gamepad, another mod.

The Java excerpts come from the witness addon, compiled on every change to AXION. **It ships exactly the keys the engine
used to give**: copy it, rename it, change the keys you do not like.

!!! info "Without a provider, nothing moves"
    With no mod registering one, a seat only receives the movement keys: its commands 1 to 16, its gear and its pitch stay
    neutral. AXION's demonstration definitions (`content.examples`) are therefore driven with the witness addon installed,
    or with the mod of your choice.

## 1. What AXION can read

On every client tick, AXION asks your providers to fill a **frame** (`InputFrame`). It carries only numbers, and no
Minecraft client class:

| Input | What it is | What the player does with it |
|---|---|---|
| `hold(n)`, `n` from 1 to 16 | a **held command** | a seat's `bindings` and `axes` tie it to a variable or a lever; your definition says what it does |
| `press(GEAR_UP)`, `press(GEAR_DOWN)` | **presses** | shifts up and down a gear, for a `manual` gearbox |
| `pitch(x)`, `roll(x)`, `yaw(x)` | the **attitude**, from -1 to 1 | the seats that declare it in `controls`: nose up, roll right and yaw right are positive |
| `freeLook(true)` | **free look**, held | the mouse turns the camera instead of the seat's axis ([mouse piloting](vehicule.md#mouse-piloting)) |
| `press(MOUSE_MODE)` | a **press** | steps through the mouse modes the seat offers |
| `press(MOUSE_CENTER)` | a **press** | brings the stick-mouse cursor back to the middle of its circle |

The movement keys, jump (handbrake) and sneak (get off) stay Minecraft's: AXION reads them from the player and you write
nothing. F5 stays the game's perspective key (see [Cameras](cameras.md)).

## 2. Your keys

They are ordinary `KeyMapping`s. The witness addon gives each command the key it always had: `G`, `H`, `J`, `K`, `Y`, `U`,
`B`, `N` for commands 1 to 8; page up, page down, home, end, insert, delete for 9 to 14; `O` and `I` for 15 and 16; `R` and
`F` for the gears; the numeric keypad for attitude; left Alt for free look; `Z` and `V` for the mouse.

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleKeys.java:keys"
```

Forge only accepts keys at startup, before any definition arrives: that is why the commands are **generic** (1 to 16) and
each definition says what they do. You declare them to the game like any key:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleKeys.java:register"
```

The labels (`key.example_addon.command_1`…) and the category (`key.categories.example_addon`) live in your mod's `lang/`
files, in English and French. You can add **other keys** next to the sixteen commands: a horn, a headlight, whatever your
mod does; they need not go through AXION.

!!! warning "Client code only"
    A dedicated server has no `KeyMapping` class. Keep your keys in a class only the client loads
    (`@Mod.EventBusSubscriber(value = Dist.CLIENT)`), and register the provider only on a client (section 4).

## 3. Your provider

A provider is a class that implements `InputProvider`. Its `read` method receives the tick's frame, **neutral**, and only
writes what is not:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleInput.java:read"
```

Two things to remember:

- **A held key is reported on every tick it is held.** `isDown()` is enough.
- **A press is reported once.** `consumeClick()` returns `true` as many times as the key was pressed since the last call,
  and spends them: the witness addon's loop counts them. Reading `isDown()` for a gear would shift one gear per tick for
  as long as the key stays down.

The engine calls you **once per tick** (twenty times a second), seated or not, so a press made outside a seat does not pile
up. Stay within a few microseconds: this is the game thread.

### Telling the player the key

When the player sits down, AXION writes a help line in the action bar — "`G`: Ignition   `Y` / `U`: Throttle" — with the
label your definition gives each command. The **name of the key** comes from your provider:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleInput.java:names"
```

`getTranslatedKeyMessage()` gives the key as the player rebound it. If none of your providers names a command, the line
writes its number; it never invents a key.

## 4. Registering it

The provider is registered with the rest of your content, during the registration phase, **on a client only**:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleInput.java:register"
```

and in the mod's content provider, behind a side test:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddon.java:provider"
```

It is registered as `<your mod>:<name>`. Your mod is **not required of players** for that: input does not go through the
server; it only receives what the client sends from the seat.

## 5. Several providers

A mod can register as many as it likes, and every provider of every mod is asked, in the order of their identifier. Their
frames **merge**:

| Input | Merge |
|---|---|
| held commands | the OR of their bits |
| presses | their sum (64 at most per action and per tick) |
| pitch, roll, yaw | their sum, clamped to [-1, 1]: two opposite keys, one in each provider, cancel out |
| free look | the OR |
| a key's name | the first provider that has one |

The witness addon shows it: a second provider gives the mouse's two side buttons the role of gear up and gear down,
without touching the first:

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleMouseButtons.java"
```

That is the shape of a gamepad, a steering wheel, or a link with another mod.

## 6. When it goes wrong

- A provider that **throws** counts a fault: that tick's frame is discarded (nothing it had written is kept), the error is
  logged with your mod's name, and `content.listener_strikes` faults in a row (20 by default) **disable it for the session**
  (`E-1012`). A successful frame resets the count. The other providers carry on.
- A command outside 1 to 16 or an axis that is not a finite number throws `IllegalArgumentException`: a fault of the
  provider, as above.
- `/axion dev reload` calls every mod's registration again, in the game where it runs (yours in singleplayer): your
  providers are registered again, the ones a mod no longer declares vanish without a trace, and a disabled provider gets a
  fresh chance.
- A dedicated server never calls them: only the client commands.

## 7. The one key AXION keeps

The toggle of the **diagnostic overlay** ("Diagnostic overlay" in Controls, category AXION ENGINE, unbound at first)
commands no vehicle: it stays in the engine. See [Test your addon](tester.md).

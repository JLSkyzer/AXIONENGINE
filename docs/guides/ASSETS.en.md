# 3D models: formats and constraints

This page says which files AXION reads, what each one **cannot** carry, and how to prepare a model. For a vehicle, also
read [Declare a vehicle, wheeled or not](addons/vehicule.md).

## Where to put a model

| Source | Location | Id | Who reads it |
|---|---|---|---|
| Your mod | `src/main/resources/axion/models/` (the folder passed to `registerFolder("axion/")`) | `<modid>:models/<path>` | the server and the clients |
| A resource pack | `assets/<ns>/axion/models/` | replaces the model of the same path | **the client only**: the server keeps the mod's |

A resource pack that replaces a model must keep its nodes: the server simulates with the mod's.

File names are lowercase, `[a-z0-9/._-]`, like any Minecraft resource.

## Formats

The recommended format is **glTF 2.0 / GLB**.

| Format | Geometry | UV | Normals | Tangents | Materials | Embedded textures | Hierarchy | Skeleton | Animations | Vertex groups | Metadata | Format license | AXION 1.0 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| **glTF 2.0 / GLB** | yes | yes, multiple | yes | yes | PBR metallic-roughness and extensions | yes (GLB) | yes | yes | yes | through weights and attributes | yes (`extras`) | open Khronos specification | **main format** |
| **OBJ + MTL** | yes | yes | yes | no (generated) | basic | no | groups only | no | no | no | no | free | supported, static |
| **STL** | yes | no | per face | no | no | no | no | no | no | no | no | free | supported (collision, shape) |
| PLY | yes | partial | yes | no | no | no | no | no | no | properties | properties | free | out of scope |
| Collada / DAE | yes | yes | yes | partial | yes | no | yes | yes | yes | yes | yes | open, verbose XML | out of scope |
| FBX | yes | yes | yes | yes | yes | yes | yes | yes | yes | yes | yes | proprietary (Autodesk) | excluded |
| USD / USDZ | yes | yes | yes | yes | yes | yes | yes | yes | yes | yes | yes | open, heavy implementation | out of scope |

Out-of-scope or excluded formats are converted with Blender, which imports them and exports GLB.

## What each format does not carry, and what it changes

**Deformation compilation is delivered** (compilers 17 and 18): a model without metadata has its deformation regions, weights, anchors and structural graph
**generated automatically**, plus a version of every part cut finely enough for a dent to show, and what each format lets you tune is said below. Details are in
[Making a model deformable](DEFORMATION_COMPILER.en.md).

### glTF / GLB

Carries everything AXION uses. Reading limits:

- only **triangles** are read: triangulate on export; a `TRIANGLE_STRIP` or line mode is refused;
- four bone weights per vertex at most;
- **morph targets** (*shape keys*) are read, position and normal, 64 at most per model; damage drives them
  ([Declaring morph targets](DEFORMATION_COMPILER.en.md#declaring-morph-targets-schema-22)). Their animation tracks
  (`weights`) are ignored with a warning, the rest of the clip is imported;
- glTF extensions read: `KHR_materials_emissive_strength`, `KHR_texture_transform`, `KHR_materials_unlit`,
  `KHR_materials_clearcoat`, `KHR_materials_sheen`, `KHR_materials_anisotropy`, `KHR_materials_ior`,
  `KHR_materials_specular`. A **required** extension (`extensionsRequired`) outside this list gets the model refused —
  Draco compression is one; an extension that is only used is ignored with a warning;
- textures are **PNG**: a JPEG or KTX2 texture is refused.

### OBJ + MTL

- **No hierarchy and no per-node position**: each `o` object or `g` group becomes a node placed at the origin, its
  vertices carrying their position. As a consequence an OBJ cannot carry the wheels of a vehicle (they would all be at the
  origin), and its pieces are not attached to each other.
- **No skeleton and no animation**: the object is static.
- **No tangents**: they are generated. Materials are approximated from `Kd`, `d`, `Ke`, `Ns`/`Pr` and the `map_Kd`,
  `norm`, `map_Bump`, `map_Ke` maps.
- **No metadata** (`extras`): no role, no per-node collider, no physics material; colliders are asked for in the
  [options file](#compilation-options).
- **Deformation and structure**: without metadata or vertex groups, regions and structural graph are generated, and nothing can be tuned in the
  source; all tuning goes through the [options file](#compilation-options).

### STL

- A single node, named `stl_root`: no parts, wheels, seats or sockets.
- No UV (so **no texture**), no material, no per-vertex normals: normals are generated.
- It serves as a **collision shape** or a plain object.
- **Deformation and structure**: one block, one part: one region (tiled if it is long), and no link to create.

## Annotations (`extras.axion`)

In glTF, all AXION reads from a node is under the `axion` key of its `extras` (in Blender, a custom property `axion`,
exported with "Custom Properties"). No annotation is required.

| Key | What it says |
|---|---|
| `role` | `mesh` (default), `collider`, `wheel`, `seat`, `socket`, `light`, `part_root`, `damage_zone`, `deform_region`, `cloth_anchor`, `particle_set`, `internal`, `hidden`, `camera`; an unknown role warns and means `mesh` |
| `shape` | for a collider: `convex`, `auto_box`, `auto_sphere`, `auto_capsule`, `auto_compound`, `auto_convex` |
| `density` | collider density, which goes into the computed mass |
| `no_refit` | the collider will not follow deformation |
| `lod` | detail levels where the node is drawn |
| `part`, `material`, `deform_weight_group`, `wear_profile` | annotations of parts, deformation and wear |
| `deform_region`, `structural_links`, `no_deform` | declared region, declared links, rigid part: see [Making a model deformable](DEFORMATION_COMPILER.en.md) |

Several nodes may carry the same `part`: a grille and a bumper, side by side, make one part. In the definition, the `root_node` of that part is
whichever of them you like; the whole part takes its material and its health.

Roles `collider`, `socket`, `damage_zone`, `deform_region`, `cloth_anchor`, `hidden` and `camera` are **not drawn**. The
`extras` text AXION does not interpret is kept, never interpreted. What a node does in game is mostly said in the
definition (`parts`, `seats`, `sockets`, `wheels`). A glTF animation carrying `extras.axion.loop = true` loops.

## Compilation options

A `<model>.axion.json` file next to the source (or an `axion` block in the root `extras` of a glTF; the file wins).
Everything is optional except `schema`.

```json
{
  "schema": 1,
  "scale": 1.0,
  "up_axis": "y",
  "collision": { "mode": "auto_box" },
  "materials": { "default_roughness": 0.6, "default_metallic": 0.0 }
}
```

| Option | Default | What it does |
|---|---|---|
| `scale` | 1.0 | uniform scale of the model, > 0 |
| `up_axis` | `y` | `z` for a source whose up is `+Z` (rotation of -90° around X) |
| `generate_tangents` | `true` | generates missing tangents |
| `generate_normals` | `if_missing` | or `always` |
| `lod.enabled` / `lod.ratios` / `lod.error_target` | `true` / `[1.0, 0.5, 0.25, 0.1]` / 0.02 | generated detail levels; the first ratio is 1, the next ones do not increase |
| `collision.mode` | `none` | `none`, `auto_box`, `auto_sphere`, `auto_capsule`, `auto_convex`, for a model without collider node |
| `collision.max_hulls` / `collision.resolution` | 32 / 100,000 | `auto_convex` decomposition: 1 to 32 hulls, resolution 10,000 to 1,000,000 |
| `materials.default_roughness` / `default_metallic` | 0.6 / 0.0 | material of a source that has none |
| `compress` | `true` | compressed sections in the cache |
| `max_texture_size` | 2048 | beyond it, an embedded texture is **reported**, not shrunk (1 to 4096) |
| `deformation.*`, `structure.*` | see the guide | generated regions, weights, anchors and links: [Making a model deformable](DEFORMATION_COMPILER.en.md#compile-options) |

An unknown or invalid option gets the model refused (`E-7001`); a missing `schema` or one other than 1, `E-7003`.

## Author constraints

- **1 unit = 1 block = 1 m.** No conversion.
- **`-Z` is forward, `+X` right, `+Y` up.** In Blender (up `+Z`), the front of the model faces `+Y`.
- The **origin** near the center of gravity; for a vehicle, `Y = 0` where the wheels touch the ground at rest.
- Node names in ASCII, no spaces, `snake_case`, unique.
- One material per primitive; avoid materials used only once.
- PNG textures, preferably powers of two, 2048 recommended at most (4096 is the maximum).
- Triangulate, apply modifiers and scales before exporting.
- For deformation: one part, one consistent material; split the bodywork into panels; place panels within `structure.max_gap` of what holds them
  (their welded edges are then anchored automatically).

## Limits

| What | Limit |
|---|---|
| Nodes / depth | 4096 / 32 |
| Vertices / indices | 2,000,000 / 6,000,000 |
| Materials / textures | 256 / 256 |
| Texture side | 4096 |
| Bones / animations | 128 / 128 |
| Parts / colliders | 64 / 256 |
| Source size | 128 MiB (`assets.max_source_bytes`) |

## Checking

- `./gradlew checkAxionContent` in your addon: reads definitions **and** models with the game's rules, without starting it
  ([testing](addons/tester.md)).
- In game: `/axion assets list` and `/axion status` say which models are ready or refused, the log says why.
- From AXION's repository, the `axion-cli` tool (`validate`, `inspect`, `compile`) reads a model on its own:
  `cargo run -p ax-cli --release -- validate my_model.glb`.
- `axion-cli deform` dents an `.a3d` without starting the game, with the same computation, and writes the result as OBJ:

  ```bash
  cargo run -p ax-cli --release -- deform my_model.a3d --impact 0,0.6,2 --normal 0,0,1 --energy 200000 -o hit.obj
  ```

  The point and the normal (pointing out of the panel) are in model space, in metres; the energy is in joules. Repeating
  `--impact` chains hits. The tool plays the regions compilation wrote, all in generic steel: it does not know your definition's materials.
  `--tear` lets the sheet tear, and torn faces then change material in the OBJ. `--res`, `--thickness` or `--max-disp` replace the model's
  regions with a single one covering all of it.

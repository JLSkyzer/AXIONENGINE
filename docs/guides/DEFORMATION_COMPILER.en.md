# Making a model deformable: what compilation produces

This page says what compiling a model writes for deformation and structure, what you can tune, and how to read it. It follows
[3D models](ASSETS.md): a compiled model carries, besides its geometry, **the deformation regions, the weight of each vertex, the anchors, the bindings
of its collision hulls, and the network that holds its parts together**. None of it is computed in game: it is done once, at compile time, and it is the
same for the server and for the clients.

## With no annotation at all

A raw GLB of a car body becomes deformable with reasonable defaults. Compilation:

1. **splits the model into parts**: each node that carries geometry, the topmost of its branch, is a part;
2. **covers each part with a region**: an oriented box around it, and a grid of nodes (a *lattice*) whose cell follows the thickness — a thin sheet gets a fine
   grid in its plane, a solid block a coarser one;
3. **gives each vertex a weight**: 255 (fully deformable) in the heart of a part, 0 on its borders welded to another;
4. **anchors** the nodes **where a neighbouring part touches it** (within `structure.max_gap`), not the whole face: a guard rail is held in front of its two
   posts and bends between them. A part held from every side is never frozen by its neighbours: only you can freeze it (`anchor_faces`, `no_deform`);
5. **binds the points of the collision hulls** to the lattice of their part, so that colliders follow the deformation;
6. **links the parts together** with links whose breaking capacity comes from the contact area and a generic material.

You read the result with the command-line tool's `inspect` command (the values below are for illustration):

```text
[DEFM] 1488 octet(s)
        3 région(s), 24 liaison(s) d'enveloppe, 0 nœud(s) de couture
        - capot : lattice 9×2×6, épaisseur 0.0100 m, max_disp 0.2250 m (plafond 0.2250 m)
[STRC] 304 octet(s)
        3 part(s), 2 liaison(s)
        - part 0 — part 1 : capacity 9300.0 J, tensile 4.0e7 N, shear 2.4e7 N, torque 4.2e6 N·m
```

The values compilation **estimates** (capacity, strength, lever arm) are written in clear: you can judge them, and replace them if a real part is weaker or
stronger.

**A part does not dent?** `inspect` says, region by region, how many nodes are anchored ("15 nœud(s) ancré(s) sur 72": 15 of 72). All of them: your `anchor_faces`
freeze it, and compilation warns you. Few or none: look at its material instead (`axion:sheet_metal` takes marks, solid steel does not) and at its `max_disp`.

## A thin part bends further than its thickness

A region's maximum displacement (`max_disp`) is capped at **half the smallest dimension of its box** (R-1211). For a sheet, the smallest dimension is its
thickness: a 1 cm bonnet could then dent only by a few millimetres. For a **shell** (`mode: shell`), AXION therefore takes the smallest dimension **of the
panel**: the cap of a 1.2 m × 0.9 m bonnet is 0.45 m, not 5 mm. It is a design choice: a sheet pushed in by ten centimetres is still a sheet.

A large part that the compiler cuts into tiles keeps the cap of the **whole part**: its tiles do not make it stiffer. It only stops at half the largest side of a tile.

## Annotate to control

Annotations do not *enable* anything: they **tune**. All of them live in `extras.axion` of a glTF node.

| Key | What it does |
|---|---|
| `part` | names the part the node belongs to (its children carry it too, until another part); without it, the node's name |
| `deform_region` | tunes the node's region: `name`, `resolution` (three integers from 2 to 16), `thickness` (m), `max_disp` (m), `anchor_faces` (`-x`, `+x`, `-y`, `+y`, `-z`, `+z`), `mode` (`shell` or `volume`), `allow_tear` (`true`: the sheet may tear) |
| `deform_weight_group` | the vertex group of the weights: the custom glTF attribute of the same name, in capitals (`_DEFORM` for `deform`) |
| `no_deform` | `true`: the part stays rigid, with no region and no weight (the definition can say it too, without touching the model: see below) |
| `structural_links` | list of objects `{ "to": "other_part", "kind": "hinge", "capacity": …, "tensile": …, "shear": …, "torque": …, "propagation": … }` |

A declared link is **never recomputed**: what you do not write (for instance `torque`) is estimated, what you write is kept as is. The kinds are
`weld`, `bolt`, `hinge`, `glue`, `organic`, `snap`.

Example, a door held by a hinge and a latch:

```json
{
  "extras": {
    "axion": {
      "part": "door",
      "structural_links": [
        { "to": "pillar_a", "kind": "hinge" },
        { "to": "pillar_b", "kind": "snap", "capacity": 800.0 }
      ]
    }
  }
}
```

### Let the sheet tear (experimental)

With `"deform_region": { "allow_tear": true }`, a hit stronger than the material's fracture strength (`fracture_strength`) opens a slit where it lands. It also
takes `deformation.tear_enabled = true`, and quality `Q-3` or higher to see it.

- The slit moves existing vertices apart; no face is added. The refined version of the part (below) gives it some at the lattice cell; for a cleaner slit, cut it finer.
- **The torn edge is a material you name**: for a material `sheet`, add a material `sheet_torn` to the model. Without it, the sheet keeps its own.
  Many exporters drop a material nothing uses: put it on a small hidden face. In game, a triangle whose three vertices are torn takes that material (textures, factors, normals) at `Q-3` and above; its vertex colour, blend mode and emission stay those of `sheet` ([ADR-246](../decisions/ADR-246.md)).
- When too many cells are torn (`tear_max_cells_per_region`, 8% by default), the region counts as broken. Detaching the part will come with structural damage.
- To try it without recompiling: `axion-cli deform … --tear`.

### Setting deformation in the definition

The model says what *can* deform; the definition says what deforms **in it**, without recompiling the asset. These keys work in every schema:

| Key | What it does |
|---|---|
| `deformation.enabled: false` | nothing deforms, neither the picture nor the collision; health and damage stages stay whole |
| `parts[].flags: ["no_deform"]` | this part stays rigid; a hit it takes still dents its neighbours |
| `deformation.min_quality` (`low` to `ultra`) | neither distance nor load takes deformation below this level; a level the player sets wins |

What does not deform can change its looks and its collider with its stages: see [Showing damage without deforming](DAMAGE.en.md#showing-damage-without-deforming).

### Turning a bone with the dent (schema 22)

A bone of the skeleton can follow a statistic of the field: a whole door that warps, a chassis that twists.

```json
"deformation": { "extras": { "bones": [
  { "bone": "door_bend", "driven_by": "region.door.max_disp", "axis": "z", "scale": 0.8, "max_angle": 0.35 }
] } }
```

- `driven_by`: a source from the list below (`region.…` or `deform.…`). `axis`: `x`, `y` or `z`, in the bone's frame.
- The angle is the statistic times `scale`, in radians, held between `-max_angle` and `max_angle`. 64 bones at most, one per bone and axis.
- It is a rotation `procedural` track written in fewer words; if you declare one on the same bone and axis, yours is used.

### Declaring morph targets (schema 22)

A definition with `"schema": 22` declares the morph targets the field drives in `deformation.extras.morphs[]` (64 at most):

```json
"deformation": { "extras": { "morphs": [
  { "target": "hood_crushed", "driven_by": "region.hood.max_strain", "map": [[0, 0], [0.02, 1]] }
] } }
```

- `target`: the target's name, **unique**, 64 bytes at most.
- `driven_by`: the field statistic that drives it, `region.<name>.<mean_disp|max_disp|max_strain|version>` or `deform.<part>.<mean_disp|max_disp|max_strain>`. `energy` is refused: the client does not compute it.
- `map`: the weight curve, 2 to 64 points `[statistic value, weight]`, abscissas **strictly increasing**; the weight is held between 0 and 1.
- The renderer loads only `render.max_morph_targets_per_asset` targets (8 by default), the first declared.
- Before schema 22, `morphs` is read without being judged, and does nothing.

**In Blender**: a target is a *shape key* (Object Data > Shape Keys). Name it, model the damaged shape, leave its value at 0, and export to glTF with *Shape Keys* ticked: the name arrives unchanged.
Two objects whose shape keys share a name share a single target. A file without names gives `morph_0`, `morph_1`, and so on; `axion-cli inspect` lists them.

- The target moves the vertex at rest; bones carry it next, and the field dents it on top. To keep only the drawn shape, make the part rigid (`no_deform`) and drive the target from a neighbour's region.
- Only position and normal follow. Collision follows the field, never a target.
- A target the model does not have, a source that names no region, or a target beyond the cap: the log says so at load time ([ADR-247](../decisions/ADR-247.md)).

### Links form a network, not a tree

The hierarchy of parts (which carries which) never loops; the network of links **may**. A door held by its hinge and its latch stays held when one of the
two breaks: it falls only when **no path** still connects it to the chassis. Compilation writes the network; computing the fall is the next milestone's work.

## Large parts: a seamless tiling

A 60 m hull cannot be a single lattice of 16 nodes per axis: 4 m cells would dent nothing at the scale of an impact. When an axis needs more than 16 nodes at
the wanted cell size, the part is **tiled**: several neighbouring regions, on a grid aligned with the part.

- Neighbouring tiles share exactly the same nodes on their common face: the seam table lists them, and their positions are **identical bit for bit**
  (compilation and validation both check it). There is no gap and no step at the junction.
- After an impact the joint stays in one piece: rendering, collisions and whatever is mounted on the sheet all read a shared node from only one of the two
  tiles. There is nothing to configure. All the tiles of a part share the same `max_disp`, the smallest one in the part.
- Seam nodes are neither anchored nor stiffened by the border rigidity: a seam is not a border.
- Every tile of the grid exists, even without a vertex: an impact also lands where the hull is hollow.
- The number of tiles counts against the region limit (see below).

A region with a **declared resolution** is never tiled: you said the grid, it is kept.

## A dent shows, even on a simple model

A deformation field moves **vertices**. A bonnet made of two triangles only has some at its corners: without help, a hit in its middle would show nothing. Compilation therefore prepares, for every deformable part, a
**refined version**: the same surface, in triangles the size of the lattice cell (10 cm by default).

- You have nothing to do, and your model does not change: an intact object is drawn with **your** triangles. The refined version is only used for damaged parts.
- It keeps your textures, normals, colours and bones, and leaves no crack between two triangles.
- It costs memory to every deformable asset (48 bytes per added vertex, once for all copies), and triangles to damaged objects only. `axion-cli compile` says how many, on its `tôle découpée` line.
- For a finer dent, lower `deformation.target_cell_size`: the lattice and the refinement follow together. For fewer triangles, lower `deformation.max_added_triangles`; at `0`, nothing is refined.
- A part you already cut finely enough has no refined version: your mesh is used in both cases.

## Compile options

In `<model>.axion.json` (see [Compile options](ASSETS.md#compilation-options)).

| Option | Default | What it does |
|---|---|---|
| `deformation.enabled` | `true` | `false`: nothing is compiled, no weight is written |
| `deformation.auto_regions` | `true` | generates the regions of parts that declare none |
| `deformation.target_cell_size` | automatic | target cell, in m; otherwise `max(4 × thickness, 0.10 m)` |
| `deformation.max_resolution` | `[16, 16, 16]` | at most this many nodes per axis in a region |
| `deformation.rigid_margin` | 0.05 m | width over which the weight rises from 0 to 1 away from an anchored area |
| `deformation.anchor_borders` | `true` | anchors a part where its neighbours touch it; `false`: only the faces of `anchor_faces` hold |
| `deformation.sheet_thickness` | 0.002 m | thickness of a solid part, for the link computation |
| `deformation.max_regions` | 32 | at most this many regions per asset, up to 254 |
| `deformation.max_added_triangles` | 40,000 | triangles the refined version may add to the asset; `0`: no refinement |
| `structure.auto_links` | `true` | generates links between parts |
| `structure.default_link` | `weld` | kind of a generated link |
| `structure.max_gap` | 0.05 m | largest gap between two parts for them to hold each other |
| `structure.max_link_area` | 4.0 m² | largest link area |

The generated breaking values start from a generic steel; capacities are **energies** (J) or **forces** (N, N·m) obtained by multiplying a material
(J/m², Pa) by the **area** of the junction, never by a volume: a part twice as wide is four times as strong, not eight.

## When it does not fit

- **Too many regions, or data too heavy** (`assets.max_deform_bytes`, 4 MiB by default, set in `axion-common.toml`; the game and `axion-cli` apply the same value).
  Compilation **grows the cell** by 25 % at a time until it fits and says so in its warnings. If even the coarsest cell does not fit, the lowest-priority parts stay rigid, one warning line each. Nothing is removed silently.
- **Too many triangles for the refined version** (`deformation.max_added_triangles`): it gets coarser, by 25 % at a time, and a warning says so. The field keeps its cell: only the drawing loses detail.
- **A part with no link**: "no path connects it" (said only when the asset declares at least one link; otherwise organs that do not touch are ordinary); add a declared link, or bring it within `structure.max_gap`.
- **A vertex shared between several nodes** (an instanced mesh): the region is that of the first node that carries it.

## Recompiling

Changing the compiler version recompiles assets: this is the case here (compiler 20, A3D container 1.3, `DEFM` and `STRC` sections).

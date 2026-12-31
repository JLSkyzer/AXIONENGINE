# Rendering

How AXION ENGINE draws its assemblies today (the foundation of M3, then the deformation of M6), and which parts of its lighting are physically
based or synthesised (R-1514). The normative reference remains the specification (PART 19, sections 5.47 to
5.51); the implementation choices are in the cited ADRs. Options are set in `axion-client.toml`: see
[CONFIGURATION.md](CONFIGURATION.md), sections `[render]`, `[quality]` and `[overlay]`.

## Two backends

| | `NATIVE_GL` (C-60) | `VANILLA_CONSUMER` (C-61) |
|---|---|---|
| Drawing | OpenGL 3.3, AXION's programs, instancing, shared GPU arenas | Minecraft's `RenderType` and `VertexConsumer`, no direct OpenGL call (R-741) |
| Lighting | BRDF from §19.5 (below) | Minecraft's entity lighting: albedo × lightmap, shading by the normal |
| Normal maps and ORM | read | ignored (R-1513) |
| Emission | separate additive pass (pass 5 of §19.10) | entity eyes `RenderType`: full brightness |

**Choosing the backend** (`render.backend`, `auto` by default). The native one, unless the context does not offer
OpenGL 3.3, a shader fails to compile (`E-4001`, never a crash, R-761), or a **shaderpack is in use** (H-09): then
the vanilla one. A shaders mod that is installed, with its pack turned off, lets the native backend draw; the choice
is made again when the pack changes (ADR-129). The pack's state is read through Iris's v0 API, which Oculus also
ships; a shaders mod whose state cannot be read is treated as active. Under a shaderpack, the pack does the
lighting: that is what the player expects.

**Passes.** Opaque, cutout and emission after entities; translucent after translucent blocks; debug overlays after
particles (§19.10). Each pass leaves the OpenGL state as it found it (R-1502, R-1503), including under Oculus and
Embeddium.

## The native backend's lighting model

**Physically based** — the core of the BRDF, in linear space:

- GGX distribution, height-correlated Smith visibility, Schlick Fresnel;
- energy split between diffuse and specular (diffuse receives `1 − F`);
- glTF's metallic-roughness workflow: `F0 = 0.04` for a dielectric, the albedo for a metal;
  roughness clamped to 0.045; ORM maps (occlusion, roughness, metallic) and tangent-space normal maps,
  as glTF defines them;
- integrated ambient specular response, approximated analytically (Karis, 2014), instead of the
  `brdfLUT` table.

**Synthesised** — chosen to match the object to Minecraft's world, with no physical basis:

- **Direct light** is the sun, or the moon once the sun is below the horizon: direction taken from Minecraft's
  sky, intensity from how dark the sky is (rain and thunderstorms included), with no jump at sunset.
  The intensities are chosen by calculation, not measured: a white albedo facing the noon sun comes out
  roughly white (`WorldLight`).
- **The sun only reaches what the sky sees**: it is weighted by the sky part of the vertex's
  lightmap, which stands in for cast shadows.
- **Ambient light** takes its intensity and tint from Minecraft's lightmap — the time of day, the visible
  sky, block light (R-1511): an object in a dark cave stays dark. Its distribution by normal comes
  from a sky-ground hemisphere, until the C-81 probe arrives.
- **Analytic specular only**, as at level Q-1 of R-1512: no prefiltering, no probe, no clearcoat,
  sheen, anisotropy, parallax or SSR.
- **Output**: gamma conversion by a 1/2.2 power, no tone mapping (C-83, R-1550, coming later);
  Minecraft's fog, spherical or cylindrical.

The vanilla backend has no PBR: Minecraft's `RenderType`s do not expose its inputs
(R-1513).

## Culling, levels of detail and instancing

Each frame, the client hands the native library the assemblies Minecraft gives it to draw, with their pose
relative to the camera, and the native library decides (C-64, C-65, [ADR-154](../decisions/ADR-154.md)):

- **Culling**: an assembly beyond `render.max_distance` — yours or its definition's
  ([below](#distance-and-detail-of-a-definition)), whichever is shorter —, or entirely out of view, is not drawn. An assembly
  whose articulated bodies have moved away from their rest pose, or that is marked `noCulling`, is always
  drawn; so is one drawn as a fallback box. Occlusion will come with C-82 (M9).
- **Levels of detail**: the compiled asset carries its LODs (4 by default); the native library picks the level
  of each assembly from its size on screen — below 200, 80, 30 and 10 pixels —, with 10% hysteresis and
  the `render.lod_bias` offset, and tells the client the mesh for each draw.
- **Cap**: beyond `budgets.max_visible_instances`, the frame drops one level and the farthest
  assemblies are left out.
- **Deadline**: preparation never goes past `budgets.render_prep_ns` (0: no limit); an assembly it had no
  time to examine keeps its decision from the previous frame. It never waits for the physics step, even in single
  player, where the integrated server shares the native library.
- **Instancing** (native backend): opaques are sorted by asset, mesh and face winding; a run of at least
  `render.instancing_threshold` identical meshes (4 by default) is drawn in a single call, a shorter one draw
  by draw. Under GL 4.3 and `render.indirect`, runs with the same state go out in a single
  `glMultiDrawElementsIndirect`. The image is the same through all three paths (T-478, T-907).

## Animation and skinning

An animated assembly plays clips that the server commands (C-37, [ADR-155](../decisions/ADR-155.md));
the client pushes the received state to the native library, which evaluates the pose every frame and returns the
matrix of each draw. A skinned mesh follows its bones' palette — `world(bone node) × inverse bind` —, four
bones per vertex, and is placed at the assembly's root:

- **native backend**: on the GPU (`SKINNED` variant), the palette read from a TBO, or in pages of a UBO
  when the TBO is not enough (C-66). The `skinning` quality level reserves it for the nearest 16, 32, 64 or
  128 instances (see “Quality”), never beyond `render.max_skinned_instances` (128); the others are drawn at
  rest, counted by `axion.render.skinned_capped`. Forced to `off`, it skins on the CPU like the vanilla
  backend, under the same vertex cap, into a vertex buffer of its own: one draw per mesh and per instance,
  with no instancing;
- **vanilla backend**: on the CPU, when vertices are emitted, each mesh once per frame (R-742). An intact part
  only counts the vertices of the model; those of the cut sheet are added once it is damaged.
  `render.vanilla_max_skinned_vertices` (50,000 per frame) caps the skinned vertices, nearest instances
  first; the others stay at rest, counted by `axion.render.vanilla_skinned_capped`.

Continuous deformation, which adds to this, has its own section below ("Deformation").

## Deformation

The plastic field the core holds (C-42, [ADR-237](../decisions/ADR-237.md)) is shown without rebuilding a mesh: the
geometry stays shared between instances (R-1240), and only the **changed pages** of the field go up to the GPU
([ADR-239](../decisions/ADR-239.md)).

- **native backend**: a **`DEFORMED` shader variant**, picked for a mesh with at least one vertex that has a region
  (vertex byte 40, 255 = none) and whose assembly shows a field. A mesh with no region keeps the plain variant: zero field
  reads, the same cost as a non-deformable mesh (R-1242). In the variant, after skinning and before the instance
  transform (R-792), the shader reads the **eight nodes** of the cell (plastic, plus elastic at `Q-2`), derives the
  displacement and the gradient, and moves the vertex, its normals and its tangent; at `Q-3` a binary search (sixteen
  probes at most) adds the vertex residual. An inverted cell keeps the rest normal. `NO_DEFORM_NORMALS` (R-1202) freezes
  the normals. Pages live in three buffers (plastic, elastic, residuals), one pool for all assemblies, and at most
  `render.max_deform_pages_per_frame` (256) go up per frame; the rest wait, and the render shows the previous state of
  those areas a little longer.
- **vanilla backend**: the CPU deforms each mesh when emitting vertices, like skinning, under
  `render.vanilla_max_deformed_vertices` (100,000 per frame), nearest assemblies first; the others stay undeformed, counted
  by `axion.render.vanilla_deformed_capped`.
- **Level**: `quality.deformation` (`off`, `low`, `medium`, `high`, `ultra`, `auto`) caps the global level; apparent size
  lowers it per assembly (14.7: 200, 80, 30 and 10 pixels, 10 % hysteresis), **never below `Q-1`**: the plastic stays
  visible at any distance (R-1250). At `Q-0` the field is held but not shown, and the damage-stage mesh variants carry the
  effect (R-1232; `parts[].meshes`, see [Showing damage without deforming](DAMAGE.en.md#showing-damage-without-deforming)).
  A part the field cannot show uses them at every level. `deformation.min_quality` raises a definition's floor, unless the
  player sets a level or turns deformation off. `auto` takes the level the installation proposes (`deformation.quality`), otherwise the highest, and the
  quality governor lowers it under load, never below `Q-1`. `/axion deform quality [<level>|auto]` sets it for the session.
- **Bones and morphs** (R-1260 to R-1262): procedural tracks read `region.<name>.{mean_disp, max_disp, max_strain,
  version}` and `deform.<part>.{mean_disp, max_disp, max_strain}`, computed on the held field, and drive the bones of an
  existing skeleton (`deformation.extras.bones[]` at schema 22 writes them in fewer words). No extra GPU cost over an already
  skinned mesh. Morph targets load only if declared, under
  `render.max_morph_targets_per_asset` (8); their format is written in the definition at **schema 22**
  (`deformation.extras.morphs[]`, see "Declaring morph targets" in
  [the deformation compiler guide](DEFORMATION_COMPILER.en.md)). The target moves the vertex at rest, then come the bones and
  the field ([ADR-247](../decisions/ADR-247.md)). On the native backend this is the shader's `MORPHED` variant, taken only by a
  mesh that a target with a non-zero weight moves; on vanilla, moved vertices count towards `render.vanilla_max_deformed_vertices`.
- **The torn sheet changes paint** ([ADR-246](../decisions/ADR-246.md)): for a material `sheet`, a model that declares
  `sheet_torn` sees the triangles whose **three vertices** are torn take its textures, factors and normal map, at `Q-3` and
  above. On the native backend it is the shader's `DEFORMED_TORN` variant (the kernel marks a torn vertex with a flag in its
  residual, `DEFORM_OUT` schema 2: no extra read); on vanilla, a second batch of triangles. Limits: the torn edge's vertex
  colour, blend mode and emission stay those of the original material; on vanilla a translucent edge is drawn after the
  other translucent parts. Without `sheet_torn`, nothing changes.
- **The renderer reads the field**: once per tick the client replays the native side with no impact and hands the pages to the
  render store (single player and integrated server); it also tells the native side each assembly's level and distance. On a
  remote client it is the same bridge, on the field the network feeds ([Networking](NETWORKING.en.md)).
- **What is not there**: the compute path for residuals (H-05, M12); inverted cells on the GPU, which only the CPU counts (`axion.render.deform_cpu_inverted_cells`).
  Without the texture buffers the field needs (`GL_MAX_TEXTURE_BUFFER_SIZE` and a 64 KiB `GL_MAX_UNIFORM_BLOCK_SIZE`), the
  native backend draws deformable meshes at rest and says so in the log.
- **Metrics**: `axion.render.deformed_assemblies`, `deform_pages_pending`, `deform_pages_uploaded`, `deform_pages_refused`,
  `deform_pool_full`, `deform_gpu_bytes`, `vanilla_deformed_vertices`, `vanilla_deformed_capped`, `morphed_assemblies`,
  `morph_gpu_bytes`.
- **Cost**: a deformable, intact panel is drawn at the price of a rigid one, and a repaired panel goes back to it. A dented panel costs
  the graphics card reads per vertex, the same whether the lattice is fine or not; residuals (`Q-3` and above) add some. What counts is
  therefore the number of vertices on screen. The bench `./gradlew runRenderMesureDeformation` (B-25) measures it on your machine.

## Quality

The quality governor (C-77, [ADR-192](../decisions/ADR-192.md)) tunes what rendering can already vary.
Three subsystems have levels, from Q-0 to Q-4 (`off`, `low`, `medium`, `high`, `ultra`):

| Subsystem | Levels | Automatic choice |
|---|---|---|
| `skinning` | `off`: on the CPU; `low` to `ultra`: 16, 32, 64, 128 instances on the GPU | starts at `medium`, between `low` and `ultra` |
| `lighting` | `off`: vanilla backend; `low`: native backend | that of the running backend |
| `deformation` | `off`: mesh variants; `low`: dents; `medium`: + elastic rebound; `high`: + fine creases and tears; `ultra`: everything | starts at `ultra`, between `low` and `ultra` |

`collider_refit` is set on the server, for every player, by `deformation.collider_refit_threshold`: asking for it on the
client is refused, naming that option. The others (`particles`, `shadows`, `decals`, `occlusion`, `reflections`,
`parallax`) have no level yet: asking for one is refused, naming the milestone that brings it.

Over windows of 100 frames, the governor measures the CPU time of AXION's passes and the triangles they
draw, and decides on their p95: above `budgets.render_prep_ns` or `budgets.max_triangles_frame` for three
windows in a row, it takes one degradation step; with both below 60 % of their budget for 30 s, it gives back
the last step taken; never two changes within 10 s. Against triangles, the `deformation` and `skinning` steps,
which remove none, are skipped. Every change is logged with its cause. A budget of 0 limits nothing.

Steps follow the render degradation order, one at a time:

| Order | Step | Detail |
|---|---|---|
| 1 | `deformation` | lowered down to `low` (Q-1): the dent stays; skipped when nothing deformed is on screen, or when forced |
| 2 | LOD bias | +1 then +2; with the GPU memory degradation, the stronger of the two applies |
| 3 | render distance | `render.max_distance` reduced 16 blocks at a time, down to 32 |
| 4 | detail and interior nodes | those the definition annotates, hidden with their descendants |
| 5 | `skinning` | lowered down to `low` (Q-1), never to the CPU; skipped under the vanilla backend or when forced |
| 6 | instance cap | `budgets.max_visible_instances` halved, down to 64 |

With no step taken, calm raises `skinning` up to the highest useful level. A forced level is never changed.
`axion.quality.render_depth` counts the steps taken.

The governor never touches the server simulation: in M5 none of its levels affects it, and the same scene
runs bit for bit under every profile (R-841). Server overload is handled by the simulation's own degradation
(`axion.sim.degradation_level`, [PHYSICS.md](PHYSICS.md#degradation)).

From schema 11, a definition annotates its detail and interior nodes — those whose absence barely shows at a
distance or in large numbers:

```json
{
  "schema": 11,
  "render": { "detail_nodes": ["volant", "sieges", "retroviseurs"] }
}
```

Each name is a node of the asset, checked at compile time. The assembly the player is riding keeps its
details. The annotation changes neither physics nor collision.

From schema 18, a floating hull declares its **water mask** (ADR-213 D8): the meshes of the named nodes, and of their
descendants, are not drawn; they only write depth, after the opaque surfaces and before the water, like Minecraft's
boat mask. The water surface no longer crosses the inside of the hull:

```json
"render": { "water_mask_nodes": ["masque_eau"] }
```

Model the mask as a volume that fills the inside up to the gunwale. The mask goes through Minecraft's buffers whatever
the surface backend; how it renders under a shaderpack is not verified.

### Distance and detail of a definition

The `render` section of a definition, at any schema, tunes how its assemblies are drawn:

```json
{
  "render": { "max_distance": 48, "lod_bias": 1 }
}
```

| Field | Effect |
|---|---|
| `max_distance` | beyond this distance, in blocks, from the camera to the assembly's box, it is not drawn; with the player's `render.max_distance`, the shorter wins |
| `lod_bias` | from -2 to 3: positive, coarser levels of detail; negative, finer; added to the player's bias and the degradation's, the sum bounded from -2 to 3 |
| `shadow` | `map` or `contact`: accepted, not shipped yet (M9), the definition says so with a warning; `none` |
| `decals` | `true`: accepted, not shipped yet (M9), with the same warning |

None of this changes physics, collision, or the distance at which the server tracks the assembly.

### Distance and detail of one assembly

An assembly can replace either value of its definition, in game, without declaring another one (ADR-194): show a
race vehicle from further away, lighten the wrecks of a scrapyard.

```text
/axion view <target>                   the assembly's values, the definition's, and those in effect
/axion view <target> distance 80       from 0 to 100,000 blocks
/axion view <target> lod 2             from -2 to 3
/axion view <target> reset             back to the definition
```

From a mod, on the server:

```java
assembly.setRenderDistance(OptionalDouble.of(80));
assembly.setLodBias(OptionalInt.empty());        // the definition's
```

Every player tracking the assembly receives the values; the save keeps them (`axion:render_distance`,
`axion:lod_bias`). They combine with the player's settings as the definition's do: a shorter player render distance
wins, and the player's bias is added. Minecraft only sends an assembly to a player within its entity type's tracking
range — 96 blocks, or the server's view distance if shorter: a larger distance does not make it visible any further.

The client command lasts for the session:

```text
/axion render quality                       state of every subsystem, and the machine
/axion render quality skinning              a single one
/axion render quality skinning high         force a level
/axion render quality skinning auto         give it back to the governor
/axion render quality lighting off          switch to the vanilla backend
```

Its answers follow the language of the game, as does the diagnostic overlay (`overlay.enabled`, or the "Diagnostic
overlay" key of the Controls menu); the logs and the diagnostic archive stay in French.

In `axion-client.toml`, `quality.<subsystem>` (`auto` by default) makes a level last.
`render.backend = native` or `vanilla` wins over `quality.lighting`. At startup, the log states the profile
chosen, the cores, and the video memory when the driver reports it (`GL_NVX_gpu_memory_info` or
`GL_ATI_meminfo`).

A mod reads the same through `AxionApi.quality()` and hears every change through a listener: see
[Listening and refusing](addons/ecouter.en.md), "Following the quality". It can also **hold** a level, for a
cinematic for instance (`AxionApi.forceQuality`), but only over what you leave automatic: a `quality.*` option, the
command above or an explicit `render.backend` come first. The state then reads "forced by the … mod", and leaving the
world gives back what a mod held.

`/axion diag dump client` writes to `<game directory>/axion/diag/` a local archive with this state, the rendering
capabilities and the client configuration, on top of what `/axion diag dump` writes on the server; nothing is sent.

## Triggering a clip without Java

From schema 7, an animation declares what plays it (`trigger`), in a closed grammar the server evaluates
([ADR-174](../decisions/ADR-174.md)):

| `trigger` | The clip plays when… |
|---|---|
| `interact:<node>` | an interaction of this node had its effect |
| `event:<event>` | this content event is emitted |
| `var:<variable>` | the variable becomes non-zero; back to 0, the clip stops |
| `seat:<seat>:enter`, `seat:<seat>:exit` | an entity sits in this seat, or leaves it |
| `stage:<part>:<stage>` | the part enters this damage stage; an impact that crosses several plays them all, in order |

```json
"animations": {
  "beacon": { "clip": "spin", "layer": 1, "trigger": "var:beacon" },
  "door": { "clip": "open", "layer": 2, "trigger": "interact:handle" }
}
```

The clip plays from its start, on the animation's layer. What the trigger names must exist in the definition,
otherwise it is refused. A trigger reads only a fact, never the state of another clip: no state machine (R-1440).

## Driving a layer's weight, restricting it to nodes

A schema-7 animation can also declare ([ADR-174](../decisions/ADR-174.md) D4):

- `weight_source`, an ANNEX A.4 source that drives its layer's weight. Each client evaluates it every frame, like a
  procedural track, from the state the server replicates; the server does not replicate the weight. The value is
  clamped to [0, 1] and replaces the weight the layer received. A layer has at most one driven weight: two
  `weight_source` on the same layer get the definition refused;
- `mask`, the asset nodes the layer animates (at most 256); the others keep what the layers below show. The mask
  stays on the layer, applies to the clip it fades out, and is kept when the layer stops.

```json
"animations": {
  "hood": { "clip": "lift", "layer": 2, "trigger": "var:hood", "mask": ["hood", "strut"],
            "weight_source": "var.hood_opening" }
}
```

From Java, `AnimationControl.play(clip, layer, weight, fade, mask)` plays a clip with the layer restricted to the
named nodes; an empty list gives it back every node, and `play` without a mask keeps the layer's. A node the asset
does not have throws `IllegalArgumentException`. `setWeight(layer, weight)` changes the weight of the playing clip without
restarting it — with no visible effect on a layer with `weight_source`, which its source drives —, and
`toggle(clip, layer)` does what `toggle_animation` does: the clip goes back the other way from where it is.

## Hiding a node, setting its emission or its tint

From schema 7, an interaction can play a list of actions on the state of its nodes
([ADR-174](../decisions/ADR-174.md)): hide them, show them, set their emission or their tint. The actions run on the
server, in their order, in the same tick; the state is saved by name (`axion:nodes`) and sent to every player with the
snapshot.

```json
"interaction": [
  { "node": "switch", "action": "actions", "actions": [
      { "hide_node": "lampshade" },
      { "set_material_param": { "node": "bulb", "param": "emissive", "value": 4 } },
      { "set_material_param": { "node": "bulb", "param": "color", "value": [1.0, 0.8, 0.5] } }
  ] },
  { "node": "lampshade_floor", "action": "actions", "actions": [ { "show_node": "lampshade" } ] }
]
```

- **`action: "actions"`** only plays the list; with another action (`set_variable`, `attach`…), the list follows it,
  if it had its effect. Sixteen actions at most per interaction, each an object with a single key.
- **An action wins over the channel** of its node (`visibility`, `emissive`, `color`): a node hidden by `hide_node` is
  hidden whatever its channel, and a set emission or tint replaces the track's. Its children inherit it, as from a
  channel. `show_node` lifts the mask; the channel takes over again.
- **A node stays hidden while one cause holds it** ([ADR-190](../decisions/ADR-190.md), CAP-39): `hide_node` and
  `show_node` add and remove the cause `axion:action`, and only it — a door a mod hid does not come back because an
  action passes by, and the other way round. A swap hides by `axion:swap`.
- **Bounds**: an emission from 0 to 16, a tint of three components from 0 to 4. Out of bounds, the definition is
  refused and the log gives the path.
- **Swapping a mesh**: `{ "swap_mesh": { "node": "windshield", "with": "windshield_broken" } }` hides the original
  and shows the replacement node in its place; `{ "swap_mesh": { "node": "windshield" } }`, without `with`, brings the
  original back. In Blender, model the replacement **at the same place** as the original, preferably as its child: it
  then follows its movements. A node named by a `with` is not drawn until a `swap_mesh` calls it; a node does not
  replace itself.
- **From Java** ([ADR-190](../decisions/ADR-190.md) D5): `assembly.nodes()` does the same by node name — `hide`, `show`,
  `swapMesh`, `setEmissive`, `setColor`, and their reads —, for **any** node of the model, named by an action or not.
  Same bounds (an out-of-range value or an unknown node throws), same save and same replication to players; at most 256
  nodes of an assembly carry a changed state. Server only, once the definition is compiled.
- **Causes, from Java**: `hide(node)` adds your mod's cause (`<modId>:api`), `show(node)` removes it. For several
  reasons to hide the same part, name them: `hide(node, "mymod:workshop")`; `show(node, "mymod:workshop")` removes only
  that one, and `hiddenBy(node)` says which hold. Causes are saved. If a mod is removed while it held a part hidden, the
  part stays hidden: `/axion nodes <target>` shows the cause, and `/axion nodes <target> show <node> <cause>` removes it.

  ```java
  Nodes nodes = assembly.nodes();
  nodes.swapMesh("windshield", "windshield_broken");
  nodes.setColor("tail_light", new Vec3(1.0, 0.1, 0.1));
  nodes.setEmissive("tail_light", 4.0);
  ```

## Scrolling a node's texture

At `schema: 18` ([ADR-217](../decisions/ADR-217.md)), the `texture_u` and `texture_v` channels of a `procedural` track
shift a node's texture coordinates: a track band, a conveyor, a flowing liquid.

```json
"procedural": [ { "node": "belt", "channel": "texture_v", "source": "surface.belt.travel", "period": 2.0, "scale": 0.5 } ]
```

- The shift is in **texture units**: 1 is one turn. With a `period` equal to the length of one pattern and a `scale` of
  1 / `period`, the shift stays exact after hours. These channels take no axis.
- The shift is 0 at rest and **adds up** from parent to child (visibility, emission and tint multiply).
- **The texture must repeat**: a mesh whose UVs go outside [0; 1] keeps its own texture, and hardware repetition does
  the rest; a texture packed in an atlas would read the neighbouring tile.
- Two draws with different shifts are not instanced together: one per shift. Both backends do it.
- A declared track (`band`) sets one by itself, see [tracks](addons/vehicule.en.md#tracks).
- **A track's links** (`band.link`, A305) are draws added on the client each frame: the declared link is copied along the
  band's path (tangents between the sprocket, road wheel, idler and roller circles), with the same mesh and appearance;
  the copies group into one instanced run in both backends. Three levels of detail, by the camera's distance to the
  assembly: links (`link_distance`, 24 blocks by default), a band with a scrolling texture (`scroll_distance`, 64), a
  band with a still texture beyond.

## GPU resources

- **Meshes** sub-allocated in shared 16 MiB arenas (VBO, EBO), a common instance buffer, release deferred
  until 3 frames without use (C-62).
- **Budget**: `budgets.gpu_mem_bytes` caps the native backend's meshes **and** the textures AXION
  uploads, mipmaps included, in both backends; beyond it, the least recently seen asset among those not
  visible is unloaded entirely — mesh, textures, native handle —, and reloads when it comes back
  (R-750, ADR-133). Minecraft textures that AXION only references do not count.
- **Degradation**: keeping to the budget goes through steps, each logged with its cause
  (§19.12) — `NOMINAL`, `UNLOADING` (non-visible assets are unloaded), `FORCED_LOD_1` and
  `FORCED_LOD_2` (the excess assets are visible: one, then two levels of detail coarser, and as many of the
  finest mips removed from AXION's textures, which reload four times smaller per mip — since a LOD only
  costs indices, it is the textures that give memory back), `DEFORMATION` (deformation is held at `Q-1` and
  gives back the buffers of the elastic rebound and fine creases; dents stay; skipped when it would give nothing
  back), `UNRESOLVED` (no lever left). Between two forced-LOD steps, 10 s: the
  time for textures to reload. Stepping down is immediate; stepping back up happens one step at a time,
  after 30 s under the threshold and at least 10 s after the previous one (SM-02). The current step is the
  gauge `axion.render.gpu_degradation_level`.
- **Textures**: decoded and mipmapped off the render thread, uploaded by Minecraft
  (C-26, ADR-122).
- **Shaders**: JAR resources (`assets/axion/shaders/`), reloaded with resource packs. Variants —
  permutations of the eleven defines of R-762 — compile **on demand**, one GL step per frame, with the
  base variant as an immediate fallback (T-904); their number is capped by `render.max_shader_variants`.
  The sources only implement `CUTOUT` today. A binary cache (`GL_ARB_get_program_binary`) keeps the
  programs in `<gameDir>/axion/cache/shaders/`, invalidated by the hash of the sources and the driver
  string (R-760, T-905).
- **Thread**: every OpenGL call asserts the render thread (INV-12), which T-019 checks on the
  bytecode.

## Debug overlays

`/axion debug <overlay> on|off`, in developer mode (`-Daxion.dev=true`) (C-67, ADR-121). The overlays
drawn are `colliders`, `aabb`, `bodies`, `contacts`, `normals`, `joints`, `limits`, `world_tiles`,
`center_of_mass`, `network` (the bounds at the drawn pose and at the last received state; in red above the machine, on a remote
server, the deformation field gaps the server corrected since the overlay was turned on), `lod` (the bounds of each drawn assembly, coloured by its level) and
`culling` (kept in green, culled in red), and `forces` (the thrust of each thruster, in orange, and the forces and
torques of the controllers in the last tick, in the colour of the mod that set them and named by it, ADR-204 D10), and `clusters` (for each simulation cluster of the local session, in blue the 1,024-block rebasing zone around its floating origin and the axes of that origin, in gold the box of its reach, ADR-207 D6; re-read twice a second), and `legs` (the foot of each leg of a walker, green when it carries and orange in the air, and the support polygon of the feet that carry, ADR-219 D9); joints and their ranges are described in
[PHYSICS.md](PHYSICS.md#errors-network-and-debugging). For animated assemblies, `bones` (each bone, from
its parent bone to it), `nodes` (each node's axes) and `pivots` (the origin of each animated node): the
frame's pose, seen through the skin, drawn by the render context without waiting for physics. Turned off,
an overlay costs only a flag check per frame (R-2280).

Deformation and damage have their own (ADR-249):

| Overlay | What it shows |
|---|---|
| `deform_lattice` | the grid of each deformation region in its current shape (grey), a line from rest to position for each node that moved (white), anchored nodes (pink) |
| `deform_heat` | the same edges, from blue (intact) to red (at the region's maximum displacement) |
| `strain` | edges by relative elongation, from blue to red at 20 % and above; torn cells in pink |
| `impacts` | the impacts of the last 3 seconds (256 at most): the point, and a line along the normal, 0.1 to 2 blocks by energy (saturating at 100 kJ) |
| `parts` | the bounds of each part, with its name, coloured by stage: green intact, yellow-green scratched, yellow damaged, orange heavy, red destroyed, grey detached |
| `damage_zones` | the bounds of each top-level zone, with its name |
| `subzones` | the bounds of each zone that has a parent, with its name, linked to it |

The first three follow moving parts and also work on a client of a remote server; there, the `impacts` energy is the deformation energy, not the total absorbed
energy. The bounds of `parts` and zones are those of the meshes at rest on their bodies, without clips or dents. Like every native overlay, the three grids
share a segment budget; they only take what the other overlays leave, nearest first. A range that does not fit is omitted, and the overflow is reported.

## Measurements

`/axion metrics export` carries, along with the native metrics, those the renderer measures (ADR-133):
the CPU time of AXION's passes per frame (`budgets.render_prep_ns`), the GPU memory in use and its
overruns (`budgets.gpu_mem_bytes`), the instances and triangles drawn
(`budgets.max_visible_instances`, `budgets.max_triangles_frame`), and the `axion.render.*` gauges:
active backend, texture and mesh bytes, evictions, degradation step, live GL objects, state of the
native backend's shaders, and quality levels (`axion.quality.skinning_level`, `axion.quality.lighting_level`,
`axion.quality.deformation_level`, `axion.quality.render_depth`, `axion.quality.changes`). On a client connected to a remote server, where the command runs on the server,
`/axion metrics export client` writes the client's export (ADR-144 §2). Under the native backend, the
GPU time of its opaque and translucent passes is recorded with GPU timestamps, read a few frames later
without ever waiting for the GPU (`axion.render.gpu_opaque_ns`, `axion.render.gpu_translucent_ns`, lost
readings `axion.render.gpu_timings_dropped`, ADR-146 §2); the vanilla backend has none, since R-741
forbids it any OpenGL call.

## Verification

The **render test bench** (ADR-126) launches the client automatically under vanilla, under the native
backend and under a shaderpack (Oculus and Embeddium): no OpenGL error (T-471), state handed back intact
(T-472), switching to a shaderpack and back (T-480, T-490), on-demand compilation without stutter
(T-904, judged on hardware GPUs only, ADR-127), ordered transparency (T-476), no AXION texture left on
the GPU by a backend switch (T-481), AXION's resources rebuilt by a real resource pack change (T-483),
GPU time of the native backend's passes known (ADR-146 §2), culling and LOD of assemblies placed out of
view, 200 copies of a cube without an extra draw call (T-477), non-instanced and indirect paths giving the
same image (T-478, T-907), 100 assemblies measured under their caps (T-485), forced LOD giving back three
quarters of texture memory (T-484), a skinned arm bent where its CPU reference puts it, on the GPU as on
the CPU (T-908, R-742), the same image through a TBO and through a UBO (T-541), skinning caps held and
counted (T-542, T-493), bones seen through the skin. CI runs it on every push.

## What does not exist yet

Quality levels of subsystems other than `skinning` and `lighting`, the environment probe (C-81) and tone mapping (C-83), the effect of defines
other than `CUTOUT` and `SKINNED` (parallax, clearcoat, sheen, anisotropy, decals, received
shadows, SSR), occlusion culling (C-82, M9), GPU time per material, for shadows and for decals (M9, with
those passes).

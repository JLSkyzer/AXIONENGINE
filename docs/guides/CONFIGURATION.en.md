# Configuration

This file is **generated** by `ax-model`: do not edit it by hand.
Every AXION option is declared once, in
`crates/ax-model/src/config/defaults.rs`, with its default, its domain
and its description (R-430).

An option can be overridden with the system property `-Daxion.<path>`.
The "hot" column says it can be reloaded with
`/axion config reload` (R-431); the "server" column, that the server
imposes it at handshake, the client's local value then being
ignored (R-1830).

## `axion-common.toml`

### `[general]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `enabled` | boolean | `true` | `true \| false` | no | no | Enables AXION. When false, the mod loads in DISABLED mode and assemblies stay inert. |
| `maturity_allow_experimental` | boolean | `false` | `true \| false` | no | no | Allows enabling features marked EXPERIMENTAL. |

### `[sim]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `fixed_dt` | float | `0.0166667` | `0.0333333 \| 0.0166667 \| 0.0083333` | no | yes | Fixed simulation time step, in seconds. An intermediate step would desynchronise the simulation from server ticks. |
| `max_substeps` | integer | `4` | `1..8` | no | yes | Maximum number of substeps caught up in one tick when real time runs ahead of the fixed step. |
| `simulation_radius` | float | `128.0` | `16.0..512.0` | no | no | Simulation radius around a player, in blocks. Beyond it, assemblies are put to sleep. |

### `[physics]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `gravity` | float | `-9.81` | `-50.0..0.0` | no | yes | Gravitational acceleration, in m/s². |
| `velocity_iterations` | integer | `4` | `2..16` | no | yes | Velocity solver iterations per step. Higher gives more stable contacts and costs more. |
| `position_iterations` | integer | `1` | `0..8` | no | yes | Position correction iterations per step, against residual interpenetration. |
| `broadphase_cell_size` | float | `2.0` | `0.5..16.0` | no | no | Broad phase cell size, in blocks. |
| `contact_event_threshold` | float | `0.5` | `0.0..100.0` | no | no | Minimum impulse, in N·s, for a contact to produce an event. |
| `max_events_per_tick` | integer | `4096` | `256..65536` | no | no | Cap on physics events processed per tick. |
| `wake_max_per_body` | integer | `4` | `1..64` | no | no | Wakes of other bodies that a body's drag counts at most (ADR-214 D8): those nearest their start; beyond, the others no longer reduce it. Starting value, not measured. |
| `intake_max_entities` | integer | `64` | `1..1024` | no | no | Cap on entities a thruster intake (`intake`) examines per tick and per assembly; beyond it, the surplus is neither pulled nor swallowed that tick and the log says so at a limited rate. Starting value, not measured. |
| `environment_max_zones` | integer | `64` | `0..4096` | no | no | Cap on environment zones (wind, air, gravity, rain) that mods declare per dimension; beyond it, a zone is refused and named. Starting value, not measured. |
| `entity_push` | boolean | `true` | `true \| false` | no | yes | Assemblies push the vanilla entities they hit, players excepted. |
| `entity_damage` | boolean | `true` | `true \| false` | no | yes | A hit from an assembly hurts living entities, like a fall at the same speed. |
| `wet_rise_seconds` | float | `2.0` | `0.1..60.0` | no | yes | Seconds a vehicle in the rain takes to become fully wet. |
| `wet_dry_seconds` | float | `30.0` | `0.1..600.0` | no | yes | Seconds a wet vehicle, no longer in the rain, takes to dry out completely. |
| `player_carry` | boolean | `true` | `true \| false` | no | yes | Entities and players are stopped by an assembly's colliders, and a player standing on one is carried. |
| `carry_max_entities` | integer | `64` | `0..1024` | no | yes | Maximum number of entities, players excepted, that one assembly carries; snapshots tell other players about them along with players. |
| `player_proxy_mass` | float | `80.0` | `0.0..6000.0` | no | yes | Mass the physics lends a player, in kg: they weigh on what they touch and slow what hits them; 0: infinite mass, a wall. |
| `entity_density` | float | `125.0` | `0.0..1000.0` | no | yes | Density lent to a living creature, players excepted, in kg per m³ of its box: its mass when an assembly hits or carries it; 0: a wall, and a player's mass when carried. |
| `push_speed_max` | float | `10.0` | `0.0..100.0` | no | yes | Highest speed, in m/s, at which an assembly moving into a player pushes them out. |

### `[damage]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `enabled` | boolean | `true` | `true \| false` | no | no | Enables the damage chain: impacts, deformation, breakage, wear. |
| `max_impacts_per_tick` | integer | `512` | `32..8192` | no | no | Cap on impacts resolved per tick. The surplus is merged into the strongest ones, without losing energy. |
| `min_impact_energy` | float | `5.0` | `0.0..1000.0` | no | no | Minimum energy of an impact, in joules, below which it is ignored. |
| `max_impact_energy` | float | `1000000000.0` | `1000.0..1000000000.0` | no | no | Maximum energy kept for an impact, in joules. Clips aberrant values. |
| `crush_speed` | float | `0.5` | `0.01..10.0` | no | no | Speed, in m/s, at which a sustained load (press, resting weight, wheel) sinks in until it reaches equilibrium. |
| `author_memory_s` | float | `10.0` | `0.0..600.0` | no | no | How long, in seconds, the last one to have pushed an assembly, or driven it, remains the author of its impacts; 0: no memory. |
| `max_propagation_depth` | integer | `4` | `0..8` | no | no | Maximum depth to which energy propagates through the structural graph. |
| `max_assemblies_per_tick` | integer | `64` | `4..1024` | no | no | Maximum number of assemblies processed by the damage chain in one tick. |
| `pending_queue_max` | integer | `4096` | `0..` | no | no | Maximum size of the pending impact queue. |
| `max_detach_per_tick` | integer | `4` | `0..64` | no | no | Maximum number of part detachments per tick. |
| `max_debris` | integer | `96` | `0..512` | no | no | Maximum number of simultaneous debris. |
| `max_debris_generation` | integer | `2` | `0..4` | no | no | Maximum number of successive debris generations, to bound cascading fragmentation. |
| `debris_lifetime_s` | integer | `90` | `5..1200` | no | no | Lifetime of a debris, in seconds. |
| `debris_sleep_s` | integer | `5` | `0..` | no | no | Time at rest, in seconds, after which a debris is put to sleep. |
| `persist_debris` | boolean | `false` | `true \| false` | no | no | Saves debris with the world. |
| `explosion_sample_area` | float | `0.5` | `0.0..` | no | no | Area represented by one explosion sample point, in m². |
| `default_sharp_factor` | float | `8.0` | `1.0..64.0` | no | no | Concentration factor of a sharp impact: it reduces the effective radius, so increases penetration (13.3bis). |
| `default_blunt_factor` | float | `2.0` | `1.0..16.0` | no | no | Spreading factor of a blunt impact: it increases the effective radius. |
| `energy_per_health_point` | float | `5000.0` | `0.0..` | no | no | Energy, in joules, that equals one health point of a part: the definition's `health`, in points, becomes the energy the part absorbs before it is destroyed. A design value, to be tuned by eye. |
| `stage_hysteresis` | float | `0.02` | `0.0..0.25` | no | no | Share of health by which it must exceed a stage threshold for the stage to lighten (repair, health restored); stops the stage from oscillating around the threshold. |
| `explosion_internal_occlusion` | float | `0.5` | `0.0..1.0` | no | no | Share of an explosion sample's energy that gets through when another piece of the same assembly hides it from the centre; 0: full cover, 1: no cover. |
| `default_energy_per_point` | float | `200.0` | `0.0..` | no | no | Energy, in joules, of one Minecraft damage point when its source has no profile in `damage_sources` (R-1121): the impact is blunt, at the centre of mass. A design value, to be tuned by eye. |
| `default_shear_ratio` | float | `0.6` | `0.0..1.0` | no | no | Ratio of shear strength to tensile strength, when the material does not declare it. |
| `deform_multiplier` | float | `1.0` | `0.0..16.0` | no | no | Multiplier of dents: the energy that goes to the deformation field. 1: unchanged, 0: no dents. A dimension has its own in `axion-server-overrides.toml`, `[dimensions."ns:path".damage]`. |
| `health_multiplier` | float | `1.0` | `0.0..16.0` | no | no | Multiplier of the health parts lose. 1: unchanged, 0: parts lose nothing, 2: they lose twice as much. A dimension has its own. |
| `tear_multiplier` | float | `1.0` | `0.0..16.0` | no | no | Multiplier of tearing: the structural energy a part accumulates, which will detach pieces (M7). 1: unchanged, 0: nothing tears off. A dimension has its own. |
| `log_threshold_energy` | float | `100000.0` | `0.0..1000000000.0` | no | no | Energy, in joules, a part must absorb in one tick to enter the heavy-damage log (`/axion damage log`) and be announced to mods; 0: everything is logged. A design value, to be tuned by eye. |
| `log_size` | integer | `256` | `16..8192` | no | no | Number of lines the heavy-damage log keeps; the oldest gives way. |

### `[struct]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `max_gap` | float | `0.05` | `0.0..0.5` | no | no | Maximum gap, in metres, between two parts for a structural link to be generated automatically. |
| `max_link_area` | float | `4.0` | `0.01..64.0` | no | no | Maximum area of a structural link, in m². |
| `auto_links` | boolean | `true` | `true \| false` | no | no | Automatically generates structural links between neighbouring parts. |

### `[deformation]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `enabled` | boolean | `true` | `true \| false` | no | no | Enables continuous geometry deformation. |
| `quality` | string | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | no | no | Deformation quality level. auto lets the governor decide. |
| `max_field_bytes_per_assembly` | integer | `262144` | `0..` | no | no | Maximum size of an assembly's deformation field, in bytes. |
| `max_residual_vertices` | integer | `4096` | `0..` | no | no | Maximum number of vertices carrying a residual displacement outside the lattice. |
| `collider_refit_threshold` | float | `0.04` | `0.005..0.25` | no | no | Gap, in metres, between visual and collision geometry beyond which the collider is refitted. |
| `mass_update_threshold` | float | `0.05` | `0.0..` | no | no | Relative volume change of a refitted collider from which its centre and inertia are recomputed, at constant mass. |
| `elastic_release_s` | float | `5.0` | `0.0..` | no | no | Time for an elastic deformation to return to zero, in seconds. |
| `tear_enabled` | boolean | `false` | `true \| false` | no | no | Enables mesh tearing. EXPERIMENTAL. |
| `tear_max_cells_per_region` | float | `0.08` | `0.0..` | no | no | Maximum fraction of a region's cells that can be torn. |

### `[particles]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `enabled` | boolean | `true` | `true \| false` | no | no | Enables the particle solver: cloth, ropes, cables, nets, soft bodies. |
| `quality` | string | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | no | no | Particle solver quality level. |
| `max_sets` | integer | `48` | `0..` | no | no | Maximum number of particle sets simulated on the client. |
| `max_sets_server` | integer | `16` | `0..` | no | no | Maximum number of particle sets simulated on the server. |
| `self_collide` | boolean | `false` | `true \| false` | no | no | Enables particle self-collision. EXPERIMENTAL. |
| `tear` | boolean | `false` | `true \| false` | no | no | Enables tearing of particle sets. EXPERIMENTAL. |
| `visual_drift_max` | float | `0.25` | `0.02..2.0` | no | no | Maximum visual drift tolerated, in metres, between the client simulation and the server state (17.2bis). |
| `visual_freeze_ms` | integer | `500` | `100..5000` | no | no | Time during which the display is frozen for lack of server state, in milliseconds. |

### `[budgets]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `sim_ns_per_tick` | integer | `3000000` | `0..` | no | no | Physics simulation budget, in nanoseconds per tick; 0: no limit. |
| `damage_ns_per_tick` | integer | `1000000` | `0..` | no | no | Damage chain budget, in nanoseconds per tick. |
| `deformation_ns_per_tick` | integer | `1500000` | `0..` | no | no | Deformation budget, in nanoseconds per tick. |
| `particles_ns_per_tick` | integer | `1000000` | `0..` | no | no | Particle solver budget, in nanoseconds per tick. |
| `render_prep_ns` | integer | `2000000` | `0..` | no | no | Render preparation budget, in nanoseconds per frame; 0: no limit. |
| `occlusion_ns` | integer | `800000` | `0..` | no | no | Software occlusion culling budget, in nanoseconds per frame. |
| `asset_ns_per_tick` | integer | `1000000` | `0..` | no | no | Asset loading and compilation budget, in nanoseconds per tick; 0: no limit. |
| `idle_hook_ns` | integer | `50000` | `0..` | no | no | Maximum overhead of a tick with nothing to simulate, in nanoseconds; exceeded at p95 over three windows of 100 ticks in a row, it is logged once. |
| `submit_ns` | integer | `200000` | `0..` | no | no | Command submission budget to the native engine, in nanoseconds per tick; assembly creations spread over several ticks to hold it, at least four per tick, other commands are always sent. 0: no limit. |
| `native_mem_bytes` | integer | `536870912` | `0..` | no | no | Native memory cap, in bytes. |
| `deform_mem_bytes` | integer | `134217728` | `0..` | no | no | Memory cap of deformation fields, in bytes. |
| `gpu_mem_bytes` | integer | `536870912` | `0..` | no | no | Cap on GPU memory managed by AXION, in bytes. |
| `max_active_bodies` | integer | `2048` | `0..` | no | no | Maximum number of physics bodies active at once. |
| `max_deformed_assemblies` | integer | `256` | `0..` | no | no | Maximum number of assemblies carrying a deformation field. |
| `max_collider_refits_per_tick` | integer | `8` | `0..` | no | no | Maximum number of collider refits per tick. |
| `max_visible_instances` | integer | `512` | `0..` | no | no | Maximum number of instances rendered per frame. |
| `max_triangles_frame` | integer | `3000000` | `0..` | no | no | Maximum number of triangles rendered per frame; exceeded at p95 over three windows of 100 frames in a row, rendering takes one degradation step. 0: no limit. |
| `max_decals_frame` | integer | `512` | `0..` | no | no | Maximum number of decals rendered per frame. |
| `max_shadow_instances` | integer | `128` | `0..` | no | no | Maximum number of instances casting an AXION shadow. |
| `query_ns_per_tick` | integer | `1000000` | `0..` | no | no | Budget of the rays mods cast against assemblies, in nanoseconds per tick; past it, the next ones only test bounding boxes and say they are approximate; 0: no limit. |

### `[jobs]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `max_workers` | integer | `0` | `0..` | no | no | Number of threads in the job pool. 0 lets AXION derive it from the number of available cores. |

### `[assets]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `max_source_bytes` | integer | `134217728` | `0..` | no | no | Maximum size of an accepted asset source file, in bytes. |
| `max_compiled_bytes` | integer | `268435456` | `0..` | no | no | Maximum size of a compiled asset, in bytes. |
| `max_deform_bytes` | integer | `4194304` | `0..` | no | no | Maximum size of an asset's compiled deformation data, in bytes. |
| `max_compile_ms` | integer | `30000` | `0..` | no | no | Maximum compilation time of an asset, in milliseconds. |
| `cache_max_bytes` | integer | `2147483648` | `0..` | no | no | Maximum size of the compiled asset cache, in bytes. |
| `startup_timeout_s` | integer | `120` | `0..` | no | no | Maximum time to prepare assets at startup, in seconds. |
| `unload_delay_s` | integer | `60` | `0..` | no | no | Delay before an unused asset is unloaded, in seconds. |

### `[world]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `tiles_per_tick` | integer | `8` | `1..64` | no | no | Number of world collision tiles extracted per tick. |
| `tile_radius` | integer | `3` | `1..8` | no | no | Radius, in tiles, of the world collision geometry kept around an assembly. |

### `[vehicle]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `debris_ignore_s` | float | `1.0` | `0.0..` | no | no | Time during which a vehicle ignores collisions with its own debris, in seconds. |
| `max_suspension_misalignment` | float | `0.15` | `0.0..` | no | no | Maximum misalignment tolerated for a deformed suspension, in metres, before it is reported. |
| `controller_budget_ns` | integer | `50000` | `1000..50000000` | no | no | Duration of a vehicle controller call beyond which it counts a fault, in nanoseconds. |
| `controller_strikes` | integer | `20` | `1..1200` | no | no | Consecutive faults of a vehicle controller (budget overruns or exceptions) that disable it for the session. |

### `[attachment]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `max_chain` | integer | `8` | `0..` | no | no | Maximum length of a chain of attached assemblies. |
| `snap_distance` | float | `2.0` | `0.1..16.0` | no | no | Distance within which the attach interaction looks for another assembly's socket, in blocks, when it does not declare its own. |

### `[net]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `snapshot_rate_hz` | integer | `10` | `2..20` | no | no | Rate at which state snapshots are sent, in hertz. |
| `sync_radius` | float | `96.0` | `0.0..` | no | no | Synchronisation radius around a player, in blocks. |
| `interpolation_delay_ms` | integer | `100` | `0..65535` | no | no | Interpolation delay applied on the client, in milliseconds. |
| `extrapolation_max_ms` | integer | `250` | `0..` | no | no | Maximum extrapolation time when no snapshot arrives, in milliseconds. |
| `snap_threshold` | float | `2.0` | `0.0..` | no | no | Gap, in metres, beyond which the client snaps to position instead of interpolating, up to 20 m/s; above that, it grows with the assembly's speed, eight times at most. |
| `connection_read_rescue` | boolean | `true` | `true \| false` | no | no | Recovers from the Forge 47 connection race: a client read left disabled while connecting is requested again. |
| `prediction` | boolean | `true` | `true \| false` | no | no | Enables client-side prediction for the assembly the player drives. |
| `prediction_max_ping` | integer | `400` | `0..` | no | no | Maximum latency, in milliseconds, beyond which prediction is disabled. |
| `prediction_reenable_ratio` | float | `0.9` | `0.0..1.0` | no | no | Share of net.prediction_max_ping below which a prediction cut off by its latency comes back. |
| `prediction_max_corrections` | float | `0.5` | `0.0..1.0` | no | no | Share of corrections, over the last 100, that contradict prediction (replayed or accepted without replay), among those acknowledging a new input, beyond which it is disabled; 1 never disables it. |
| `prediction_replay_budget_ns` | integer | `8200000` | `0..` | no | no | Maximum duration of a prediction replay, in nanoseconds; beyond it, the client accepts the server state without replaying. |
| `prediction_tolerance_position_m` | float | `0.01` | `0.0..` | no | no | Position gap, in metres, below which the predicted state counts as the server's. |
| `prediction_tolerance_rotation_rad` | float | `0.005` | `0.0..` | no | no | Rotation gap, in radians, below which the predicted state counts as the server's. |
| `prediction_tolerance_velocity_ms` | float | `0.2` | `0.0..` | no | no | Velocity gap, in metres per second, below which the predicted state counts as the server's. |
| `prediction_tolerance_wet` | float | `0.05` | `0.0..` | no | no | Road wetness gap, from 0 to 1, below which the predicted state counts as the server's. |
| `prediction_tolerance_wear` | float | `0.01` | `0.0..` | no | no | Tyre wear gap, from 0 to 1, below which the predicted state counts as the server's. |
| `prediction_tolerance_energy` | float | `0.01` | `0.0..` | no | no | Fuel or battery gap, as a fraction of the larger of the two values, below which the predicted state counts as the server's. |
| `prediction_proxy_radius` | float | `32.0` | `0.0..` | no | no | Distance, in blocks, around the predicted vehicle, up to which other assemblies and entities are placed as proxies in the predicted world. |
| `max_bytes_per_second_per_player` | integer | `32768` | `0..` | no | no | Cap on AXION bandwidth per player, in bytes per second. |
| `max_packets_per_second` | integer | `40` | `0..` | no | no | Cap on AXION packets per second per player, for each kind: inputs, carried players' places together with standing occupants' azimuths, and the rest (acknowledgements) are counted separately, under the same cap. |
| `carry_tolerance` | float | `0.25` | `0.05..1.0` | no | yes | Gap, in blocks, up to which the server recognises a player carried by an assembly as standing on it. |
| `max_impacts_per_packet` | integer | `64` | `0..` | no | no | Maximum number of impacts grouped in one packet. |
| `digest_interval_ticks` | integer | `40` | `0..` | no | no | Interval, in ticks, between two state verification digests. |
| `max_deform_snapshots_per_second` | integer | `4` | `0..` | no | no | Cap on deformation snapshots per second in event-based replication. |
| `max_deform_snapshots_per_second_fallback` | integer | `16` | `0..` | no | no | Cap on deformation snapshots per second in SNAPSHOT mode, when deterministic reconstruction is not guaranteed (5.12bis). |
| `divergence_tolerance` | integer | `3` | `1..32` | no | no | Number of digest divergences tolerated before switching from RECONSTRUCT to SNAPSHOT. |
| `deform_replication` | string | `"auto"` | `auto \| snapshot` | no | no | How deformation is sent to players. auto: hits, replayed by the client, when both computations are guaranteed equal, snapshots otherwise. snapshot: always snapshots, heavier, so as to depend on no client computation. Applies to later connections. |
| `events_per_player_tick` | integer | `16` | `1..256` | no | no | Content events a server tick sends to a player at most; beyond, they are not sent, counted and logged. |
| `max_synced_custom_bytes` | integer | `1024` | `16..32768` | no | no | Bytes of a data namespace a mod has sent to clients; a larger write is refused. |

### `[persistence]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `max_bytes_per_assembly` | integer | `524288` | `0..` | no | no | Size of an assembly's saved state, in bytes, above which the write says so (E-1750); nothing is truncated; 0: no ceiling. |
| `max_custom_bytes` | integer | `16384` | `0..` | no | no | Maximum size of the custom data persisted by an assembly, in bytes. |
| `max_persisted_decals` | integer | `16` | `0..` | no | no | Maximum number of decals saved per assembly. |
| `max_load_ns_per_tick` | integer | `500000` | `0..` | no | no | Budget for loading persisted state, in nanoseconds per tick; four assembly creations per tick go before it. |
| `journal_enabled` | boolean | `true` | `true \| false` | no | no | Enables the side recovery journal (22.5.2). |
| `journal_ns_per_tick` | integer | `200000` | `0..2000000` | no | no | Journal write budget, in nanoseconds per tick. |
| `journal_max_bytes` | integer | `268435456` | `16777216..8589934592` | no | no | Maximum size of the journal, in bytes. |

### `[limits]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `max_assemblies_per_dimension` | integer | `4096` | `0..` | no | no | Maximum number of assemblies per dimension. |
| `max_spawn_per_command` | integer | `64` | `0..` | no | no | Maximum number of assemblies created by a single command. |

### `[watchdog]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `job_timeout_ms` | integer | `5000` | `0..` | no | no | Time beyond which a job is reported as overrunning. The watchdog never kills a thread (R-1901). |

### `[modules]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `vehicles` | boolean | `true` | `true \| false` | no | no | Enables the vehicles module. |
| `joints` | boolean | `true` | `true \| false` | no | no | Enables the joints and constraints module. |
| `damage` | boolean | `true` | `true \| false` | no | no | Enables the damage module. |
| `deformation` | boolean | `true` | `true \| false` | no | no | Enables the deformation module. |
| `structure` | boolean | `true` | `true \| false` | no | no | Enables the structural integrity module. |
| `repair` | boolean | `true` | `true \| false` | no | no | Enables the repair module. |
| `wear` | boolean | `true` | `true \| false` | no | no | Enables the surface wear module. |
| `particles` | boolean | `true` | `true \| false` | no | no | Enables the particles module. |
| `animation` | boolean | `true` | `true \| false` | no | no | Enables the animation module. |
| `attachments` | boolean | `true` | `true \| false` | no | no | Enables the module for attachments between assemblies. |
| `blocks` | boolean | `true` | `true \| false` | no | no | Enables the 3D blocks and items module. |

### `[content]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `examples` | boolean | `false` | `true \| false` | no | yes | Loads the ten built-in demonstration definitions (R-1790), stored under `axion/definitions/example/` at the root of the JAR and registered by AXION like an addon (ADR-162). |
| `dev_reload` | boolean | `false` | `true \| false` | yes | no | Allows `/axion dev reload` (operator): calls each mod's registration again, rereads its folder from disk when it runs from its sources, and sends the registry back to clients (ADR-162 D9). For development only. |
| `listener_strikes` | integer | `20` | `1..1200` | no | no | Consecutive failures of a mod's listener (seats, interactions, attachments), of one of its procedural sources or of one of its channels that disable it for the session. |
| `rebind_per_tick` | integer | `4` | `1..256` | no | no | Live assemblies rebound per tick to their reloaded definition (ADR-175 D5): the rest waits for the next tick, and lives on the previous definition until then. |
| `max_scale_variants` | integer | `64` | `1..4096` | no | no | Different scales a session holds at once for its assemblies (ADR-189 D2): beyond it, changing an instance to a new scale is refused. |

### `[integration.rustforgex]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `mode` | string | `"auto"` | `auto \| off` | no | no | Detection of a third-party optimisation mod. AXION never depends on it and works the same without it. |
| `cpu_share` | string | `"auto"` | `auto \| half \| full \| <integer>` | no | no | Share of parallelism AXION allows itself when another CPU consumer is present. An integer sets the number of threads. |
| `bridge` | boolean | `true` | `true \| false` | no | no | Enables the optional interoperability bridge. Reflective, isolated, can be turned off; no AXION feature depends on it. |
| `hint_no_transform` | boolean | `true` | `true \| false` | no | no | Tells third-party tools that AXION prefers its bytecode not to be transformed. A hint, never a requirement. |

### `[debug]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `checksum_buffers` | boolean | `false` | `true \| false` | yes | no | Checks the integrity of the buffers exchanged with the native side. Costly, for diagnostics only. |
| `record_incidents` | boolean | `false` | `true \| false` | yes | no | Records what is needed to replay an incident. |

## `axion-client.toml`

### `[render]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `backend` | string | `"auto"` | `auto \| native \| vanilla` | no | no | Rendering backend. auto switches to vanilla when a shaderpack is present. |
| `max_distance` | float | `128.0` | `0.0..` | no | no | Maximum render distance of AXION objects, in blocks. |
| `lod_bias` | integer | `0` | `-2..3` | no | no | Offset applied to the choice of level of detail. Negative favours quality. |
| `anisotropy` | integer | `16` | `1..16` | no | no | Anisotropic filtering of AXION textures, capped by the GPU maximum: keeps surfaces seen at an angle sharp. 1 turns it off (ADR-164). |
| `instancing_threshold` | integer | `4` | `0..` | no | no | Number of identical instances from which GPU instancing is used. |
| `indirect` | boolean | `true` | `true \| false` | no | no | Allows indirect rendering. Used only if GL 4.3 is available. |
| `compute` | boolean | `true` | `true \| false` | no | no | Allows compute shaders. Used only if GL 4.3 is available. |
| `max_skinned_instances` | integer | `128` | `0..` | no | no | Maximum number of skinned instances per frame; beyond it, the farthest are drawn at rest (R-791). |
| `max_palette_bones` | integer | `128` | `0..` | no | no | Maximum number of bones in a skinning palette. |
| `max_deform_pages_per_frame` | integer | `256` | `0..` | no | no | Maximum number of deformation pages uploaded to the GPU per frame. |
| `max_decals_per_assembly` | integer | `64` | `0..` | no | no | Maximum number of decals carried by an assembly. |
| `max_morph_targets_per_asset` | integer | `8` | `0..` | no | no | Maximum number of morph targets per asset. |
| `max_shader_variants` | integer | `64` | `0..` | no | no | Maximum number of compiled shader variants. |
| `vanilla_max_skinned_vertices` | integer | `50000` | `0..` | no | no | Cap on animated vertices per frame in the vanilla backend. |
| `vanilla_max_deformed_vertices` | integer | `100000` | `0..` | no | no | Cap on deformed vertices per frame in the vanilla backend. |
| `vanilla_max_decals` | integer | `64` | `0..` | no | no | Cap on decals per frame in the vanilla backend. |
| `per_node_lightmap` | boolean | `false` | `true \| false` | no | no | Samples light per node rather than per assembly. More faithful, more costly. |
| `item_max_triangles` | integer | `20000` | `0..` | no | no | Maximum number of triangles for the 3D rendering of an item. |
| `shadow` | string | `"map"` | `map \| contact \| none` | no | no | Shadow technique specific to AXION objects. |
| `shadow_ground_quad` | boolean | `true` | `true \| false` | no | no | Adds a contact shadow on the ground under objects. |
| `shadow_ns` | integer | `1500000` | `0..` | no | no | Shadow rendering budget, in nanoseconds per frame. |
| `probe_interval_frames` | integer | `20` | `0..` | no | no | Interval, in frames, between two updates of the environment probe. |
| `ssr_max_roughness` | float | `0.25` | `0.0..` | no | no | Maximum roughness beyond which screen-space reflections are abandoned. |
| `max_occluders` | integer | `512` | `0..` | no | no | Maximum number of occluders kept for software occlusion culling. |
| `backend_silhouette_tolerance` | float | `0.01` | `0.0..0.05` | no | no | Silhouette difference tolerated between the two rendering backends (19.2bis). |

### `[quality]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `deformation` | string | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | no | no | Quality level of client-side deformation. |
| `particles` | string | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | no | no | Quality level of particles. |
| `shadows` | string | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | no | no | Quality level of shadows. |
| `decals` | string | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | no | no | Quality level of decals. |
| `occlusion` | string | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | no | no | Quality level of occlusion culling. |
| `lighting` | string | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | no | no | Quality level of lighting. |
| `skinning` | string | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | no | no | Quality level of skinning. |
| `reflections` | string | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | no | no | Quality level of reflections. |
| `parallax` | string | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | no | no | Quality level of parallax mapping. |

### `[overlay]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `enabled` | boolean | `false` | `true \| false` | yes | no | Shows the diagnostic overlay. |

### `[hud]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `dashboard` | boolean | `true` | `true \| false` | yes | no | Shows the dashboard of the driven vehicle: the default one and the gauges its definition declares. |
| `dashboard_scale` | float | `1.0` | `0.5..2.0` | yes | no | Scale of the dashboard, relative to the Minecraft interface. |
| `speed_unit` | string | `"kmh"` | `kmh \| mph` | yes | no | Unit of the speed shown by the dashboard. |
| `widget_budget_ns` | integer | `200000` | `10000..5000000` | yes | no | Time a dashboard widget may take each frame, in nanoseconds; twenty overruns or exceptions in a row disable it for the session. |
| `terrain_hold_message` | boolean | `true` | `true \| false` | yes | no | Tells the driver, in the action bar, that the server is holding their vehicle in front of terrain that is not ready yet. |

### `[camera]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `level_horizon` | boolean | `false` | `true \| false` | yes | no | Keeps the horizon level on every vehicle view, including those declared attached. |

### `[input]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `device` | boolean | `true` | `true \| false` | yes | no | Reads the gamepad or joystick of a seated player, with the window focused and no screen open. |
| `device_rank` | integer | `-1` | `-1..15` | yes | no | Rank of the device read; -1 takes the first one connected. |
| `device_deadzone` | float | `0.12` | `0.0..0.9` | yes | no | Share of the travel ignored around rest; the remainder is stretched over the full travel. |
| `device_curve` | float | `1.5` | `1.0..4.0` | yes | no | Response exponent: 1 is linear, above it is finer near neutral. |
| `stick_radius` | float | `0.25` | `0.05..0.5` | yes | no | Radius of the circle where the mouse is a stick, as a share of the screen height. |
| `stick_deadzone` | float | `0.05` | `0.0..0.9` | yes | no | Share of the radius ignored around the circle's centre; the remainder is stretched over the full travel. |
| `stick_sensitivity` | float | `1.0` | `0.1..10.0` | yes | no | Speed of the cursor in the circle, multiplied by the vehicle's and by the game's mouse sensitivity. |
| `stick_invert` | boolean | `false` | `true \| false` | yes | no | Swaps up and down of the mouse stick. |
| `device_throttle` | string | `"right_trigger"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | yes | no | Device axis driving the throttle; a leading - reverses it, axis_N takes the axis of that rank. |
| `device_brake` | string | `"left_trigger"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | yes | no | Device axis driving the brake; a leading - reverses it, axis_N takes the axis of that rank. |
| `device_steer` | string | `"left_x"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | yes | no | Device axis driving the steering, positive to the right; a leading - reverses it, axis_N takes the axis of that rank. |
| `device_clutch` | string | `"none"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | yes | no | Device axis driving the clutch; a leading - reverses it, axis_N takes the axis of that rank. |
| `device_handbrake` | string | `"none"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | yes | no | Device axis driving the handbrake; a leading - reverses it, axis_N takes the axis of that rank. |
| `device_pitch` | string | `"right_y"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | yes | no | Device axis driving the pitch, positive nose up: stick pulled; a leading - reverses it, axis_N takes the axis of that rank. |
| `device_roll` | string | `"right_x"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | yes | no | Device axis driving the roll, positive to the right; a leading - reverses it, axis_N takes the axis of that rank. |
| `device_yaw` | string | `"left_x"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | yes | no | Device axis driving the yaw, positive to the right; a leading - reverses it, axis_N takes the axis of that rank. |
| `device_button_a` | integer | `1` | `0..16` | yes | no | Generic command held by the A button of the gamepad; 0 holds none. |
| `device_button_b` | integer | `2` | `0..16` | yes | no | Generic command held by the B button of the gamepad; 0 holds none. |
| `device_button_x` | integer | `3` | `0..16` | yes | no | Generic command held by the X button of the gamepad; 0 holds none. |
| `device_button_y` | integer | `4` | `0..16` | yes | no | Generic command held by the Y button of the gamepad; 0 holds none. |
| `device_button_left_bumper` | integer | `5` | `0..16` | yes | no | Generic command held by the left bumper button of the gamepad; 0 holds none. |
| `device_button_right_bumper` | integer | `6` | `0..16` | yes | no | Generic command held by the right bumper button of the gamepad; 0 holds none. |
| `device_button_back` | integer | `7` | `0..16` | yes | no | Generic command held by the back button of the gamepad; 0 holds none. |
| `device_button_start` | integer | `8` | `0..16` | yes | no | Generic command held by the start button of the gamepad; 0 holds none. |
| `device_button_dpad_up` | integer | `9` | `0..16` | yes | no | Generic command held by the D-pad up button of the gamepad; 0 holds none. |
| `device_button_dpad_down` | integer | `10` | `0..16` | yes | no | Generic command held by the D-pad down button of the gamepad; 0 holds none. |
| `device_button_dpad_left` | integer | `11` | `0..16` | yes | no | Generic command held by the D-pad left button of the gamepad; 0 holds none. |
| `device_button_dpad_right` | integer | `12` | `0..16` | yes | no | Generic command held by the D-pad right button of the gamepad; 0 holds none. |
| `device_button_left_thumb` | integer | `13` | `0..16` | yes | no | Generic command held by the left stick button of the gamepad; 0 holds none. |
| `device_button_right_thumb` | integer | `14` | `0..16` | yes | no | Generic command held by the right stick button of the gamepad; 0 holds none. |

### `[debug]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `gl` | boolean | `false` | `true \| false` | yes | no | Enables validation of OpenGL calls. Costly, for diagnostics only. |

## `axion-server.toml`

### `[server]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `allow_client_prediction` | boolean | `true` | `true \| false` | no | no | Allows clients to predict the movement of the assembly they drive. |
| `kick_on_input_abuse` | boolean | `true` | `true \| false` | no | no | Kicks a client whose inputs repeatedly fall outside the accepted bounds. |
| `allow_experimental_authority` | boolean | `false` | `true \| false` | no | no | Allows the SERVER_FULL authority mode for particles. EXPERIMENTAL. |

### `[world.trajectory]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `horizon_s` | float | `10.0` | `0.0..60.0` | no | no | Horizon, in seconds of travel, of the chunks loaded ahead of a driven vehicle; 0: none. |
| `chunks_per_vehicle` | integer | `192` | `0..1024` | no | no | Most chunks held ahead of a driven vehicle, nearest first; 0: none. |
| `chunks_per_dimension` | integer | `768` | `0..8192` | no | no | Most chunks held per dimension, all vehicles together, nearest first; 0: none. |
| `requests_per_tick` | integer | `4` | `0..64` | no | no | Most new chunks requested per tick, all vehicles together, up to 100 m/s; in proportion to the speed beyond; 0: none. |
| `pending_per_dimension` | integer | `16` | `0..8192` | no | no | Most requested chunks not yet there per dimension, nearest first, up to 100 m/s; in proportion to the speed beyond: Minecraft generates everything requested at the same rank; 0: none. |
| `allow_api` | boolean | `true` | `true \| false` | no | no | Grants mods that ask for it the loading of a pilotless craft's trajectory (CAP-97). |

### `[world.terrain]`

| Option | Type | Default | Domain | Hot | Server | Description |
|---|---|---|---|---|---|---|
| `ground_estimate` | boolean | `true` | `true \| false` | no | no | Treats an unloaded section above the ground the dimension's generator estimates, margin included, as empty. |
| `ground_margin` | integer | `96` | `0..1024` | no | no | Margin above the estimated ground, in blocks, for trees, structures and buildings. |

## `axion-server-overrides.toml`

The server administrator's overrides (ADR-162 D8, ADR-165 D4): bounded
multipliers and block mappings, applied to the resolved content before it
is validated; no new content. The server sends the overridden content to
clients: they do not need this file.

The server writes it on first startup, fully commented out — it then
carries no override — and rereads it at startup and on every `/reload`.
Each override, applied or refused with its reason, is written to the
server log; `/axion status` gives the count.

| Section | Key | Effect |
|---|---|---|
| `[physics_materials."<ns>:<material>"]` | a numeric quantity of the material (DM-07) | multiplies it |
| `[definitions."<ns>:<definition>"]` | `mass` | multiplies every written mass: `physics.mass`, bodies, parts, wheels |
| `[definitions."<ns>:<definition>"]` | `engine_torque` | multiplies each torque of `powertrain.engine.torque_curve` |
| `[definitions."<ns>:<definition>"]` | `brake_torque` | multiplies `brakes.max_torque_front`, `max_torque_rear` and `handbrake_torque` |
| `[tires."<ns>:<tire>"]` | `grip` | multiplies `mu_long` and `mu_lat` |
| `[block_materials]` | `"<ns>:<block>"` or `"#<ns>:<tag>"` | the material of a block or of a block tag, read after the mods' mappings |
| `[dimensions."<ns>:<dimension>"]` | `scale` | the distance scale of the dimension, from 1 to 10,000 (ADR-207 D5); required as soon as a key of the scale is present, and in a table without `environment` nor `max_speed` |
| `[dimensions."<ns>:<dimension>"]` | `axes` | `"horizontal"` (default) or `"all"`: the axes the scale shortens |
| `[dimensions."<ns>:<dimension>"]` | `near`, `far` | the fade band in blocks, 16 and 64 by default, with `0 ≤ near < far`: within `near` of a collider the scale is 1, beyond `far` it is full |
| `[dimensions."<ns>:<dimension>".environment]` | `gravity`, `wind` | the dimension's gravity (m/s², magnitude ≤ 50) and wind (m/s, ≤ 10⁴), `[x, y, z]` (ADR-214 D1); without, `physics.gravity` and no wind |
| `[dimensions."<ns>:<dimension>".environment.air]` | `density`, `reference_y`, `scale_height`, `temperature` | air by altitude: 1.225 kg/m³ at `y = 63`, 8,500 blocks, 288.15 K by default; without the table, 1.225 kg/m³ everywhere ([Physics](PHYSICS.en.md#a-dimensions-environment)) |
| `[dimensions."<ns>:<dimension>".environment.gusts]` | `amplitude`, `length`, `period`, `vertical`, `seed` | gusts (ADR-214 D2): up to `amplitude` m/s, a lattice of `length` blocks and `period` s; the first three required, `vertical` and `seed` 0 without |
| `[dimensions."<ns>:<dimension>"]` | `max_speed` | the speed cap of the dimension, in m/s, within ]0; 299,792,458] (ADR-211 D5); 680 when unset; on its own, it does not set the scale |
| `[vehicle_speeds]` | `<type>` or `"<type>/<subtype>"` | the top speed, in m/s, of assemblies whose definition declares this type or subtype in `category` (ADR-211 D3); the subtype wins over its type |
| `[fluids."<ns>:<fluid type>"]` | `density` | the density of the fluid in kg/m³, finite, of absolute value at most 100,000 (ADR-213 D3); required; zero or negative, the fluid carries nothing |

A multiplier ranges from 0.1 to 10 and only touches written values; the
product is rounded to twelve significant digits. An override is refused,
and logged with its reason, if its target does not exist, if its key is
unknown, if its multiplier is out of bounds, if its target writes no value
to multiply, if a multiplied value leaves its domain, if an overridden
definition no longer passes its schema, or if a block mapping names a
material that no mod declares.

The `[dimensions]` section multiplies nothing: it sets the distance scale of
a dimension, the "server" source of the three (ADR-207 Q3) — it wins over a
mod's API, which wins over the `axion/dimensions/<path>.json` file a mod
registers. A table with a fault is refused whole and named in the log: a
half-read setting would be nobody's. `/axion dimension` tells the scale in
force and the source that set it. Its `environment` sub-table sets the
gravity, wind and air the same way (ADR-214 D1), field by field: the server can
set only the wind of a dimension whose air a mod declares.

The `[fluids]` section multiplies nothing either: it sets the density of a
fluid type (`minecraft:water` for still and flowing water alike), the
"server" source of the three (ADR-213 D3) — it wins over a mod's API, which
wins over the `axion/fluids/<path>.json` file a mod registers; with none, the
density the type declares (water 1,000, lava 3,000). A table with a fault is
refused whole and named in the log. Players receive the density in force, and
the fluid volumes around assemblies are reread.

Speeds (CAP-107, ADR-211): an assembly's top speed is the first present of a
speed forced by a mod (API), the line of its subtype then of its type in
`[vehicle_speeds]`, its definition's `physics.max_speed`, and 300 m/s; its
dimension's cap (`max_speed`) always bounds it. `/axion info` tells the
effective speed and its source, `/axion dimension` the cap and what each of
its sources says.

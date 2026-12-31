# Configuration

Ce fichier est **généré** par `ax-model` : ne pas le modifier à la main.
Toute option d'AXION est déclarée une seule fois, dans
`crates/ax-model/src/config/defaults.rs`, avec son défaut, son domaine
et sa description (R-430).

Une option se surcharge par la propriété système `-Daxion.<chemin>`.
La colonne « chaud » indique qu'elle est rechargeable par
`/axion config reload` (R-431) ; la colonne « serveur » qu'elle est
imposée par le serveur au handshake, la valeur locale du client étant
alors ignorée (R-1830).

## `axion-common.toml`

### `[general]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `enabled` | booléen | `true` | `true \| false` | non | non | Active AXION. À false, le mod se charge en mode DISABLED et les assemblies restent inertes. |
| `maturity_allow_experimental` | booléen | `false` | `true \| false` | non | non | Autorise l'activation des fonctionnalités marquées EXPERIMENTAL. |

### `[sim]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `fixed_dt` | flottant | `0.0166667` | `0.0333333 \| 0.0166667 \| 0.0083333` | non | oui | Pas de temps fixe de la simulation, en secondes. Un pas intermédiaire désynchroniserait la simulation des ticks du serveur. |
| `max_substeps` | entier | `4` | `1..8` | non | oui | Nombre maximal de sous-pas rattrapés en un tick lorsque le temps réel dépasse le pas fixe. |
| `simulation_radius` | flottant | `128.0` | `16.0..512.0` | non | non | Rayon de simulation autour d'un joueur, en blocs. Au-delà, les assemblies sont endormies. |

### `[physics]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `gravity` | flottant | `-9.81` | `-50.0..0.0` | non | oui | Accélération de la pesanteur, en m/s². |
| `velocity_iterations` | entier | `4` | `2..16` | non | oui | Itérations de résolution des vitesses par pas. Plus élevé donne des contacts plus stables et coûte plus cher. |
| `position_iterations` | entier | `1` | `0..8` | non | oui | Itérations de correction des positions par pas, contre l'interpénétration résiduelle. |
| `broadphase_cell_size` | flottant | `2.0` | `0.5..16.0` | non | non | Taille de cellule de la broad phase, en blocs. |
| `contact_event_threshold` | flottant | `0.5` | `0.0..100.0` | non | non | Impulsion minimale, en N·s, pour qu'un contact produise un événement. |
| `max_events_per_tick` | entier | `4096` | `256..65536` | non | non | Plafond d'événements physiques traités par tick. |
| `wake_max_per_body` | entier | `4` | `1..64` | non | non | Sillages d'autres corps que la traînée d'un corps compte au plus (ADR-214 D8) : les plus proches de leur départ ; au-delà, les autres ne la réduisent plus. Valeur de départ, non mesurée. |
| `intake_max_entities` | entier | `64` | `1..1024` | non | non | Plafond d'entités que l'aspiration d'un propulseur (`intake`) examine par tick et par assembly ; au-delà, le surplus n'est ni tiré ni avalé ce tick-là et le journal le dit à débit limité. Valeur de départ, non mesurée. |
| `environment_max_zones` | entier | `64` | `0..4096` | non | non | Plafond de zones d'environnement (vent, air, gravité, pluie) que les mods déclarent par dimension ; au-delà, une zone est refusée et nommée. Valeur de départ, non mesurée. |
| `entity_push` | booléen | `true` | `true \| false` | non | oui | Les assemblies poussent les entités vanilla qu'elles heurtent, joueurs exceptés. |
| `entity_damage` | booléen | `true` | `true \| false` | non | oui | Un choc contre une assembly blesse les entités vivantes, comme une chute de même vitesse. |
| `wet_rise_seconds` | flottant | `2.0` | `0.1..60.0` | non | oui | Secondes qu'un véhicule sous la pluie met à devenir tout à fait mouillé. |
| `wet_dry_seconds` | flottant | `30.0` | `0.1..600.0` | non | oui | Secondes qu'un véhicule mouillé, plus sous la pluie, met à sécher tout à fait. |
| `player_carry` | booléen | `true` | `true \| false` | non | oui | Les entités et les joueurs sont arrêtés par les colliders d'une assembly, et un joueur debout dessus est porté. |
| `carry_max_entities` | entier | `64` | `0..1024` | non | oui | Nombre maximal d'entités, hors joueurs, qu'une assembly porte ; les snapshots les disent aux autres joueurs avec les joueurs. |
| `player_proxy_mass` | flottant | `80.0` | `0.0..6000.0` | non | oui | Masse prêtée au joueur par la physique, en kg : il pèse sur ce qu'il touche et ralentit ce qui le heurte ; 0 : masse infinie, un mur. |
| `entity_density` | flottant | `125.0` | `0.0..1000.0` | non | oui | Masse volumique prêtée à un être vivant, joueurs exceptés, en kg par m³ de sa boîte : sa masse quand une assembly le heurte ou le porte ; 0 : un mur, et la masse d'un joueur quand il est porté. |
| `push_speed_max` | flottant | `10.0` | `0.0..100.0` | non | oui | Vitesse la plus grande, en m/s, à laquelle une assembly qui avance dans un joueur le repousse. |

### `[damage]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `enabled` | booléen | `true` | `true \| false` | non | non | Active la chaîne de dommage : impacts, déformation, rupture, usure. |
| `max_impacts_per_tick` | entier | `512` | `32..8192` | non | non | Plafond d'impacts résolus par tick. Le surplus est fondu dans les plus forts, sans perte d'énergie. |
| `min_impact_energy` | flottant | `5.0` | `0.0..1000.0` | non | non | Énergie minimale d'un impact, en joules, en deçà de laquelle il est ignoré. |
| `max_impact_energy` | flottant | `1000000000.0` | `1000.0..1000000000.0` | non | non | Énergie maximale retenue pour un impact, en joules. Écrête les valeurs aberrantes. |
| `crush_speed` | flottant | `0.5` | `0.01..10.0` | non | non | Vitesse, en m/s, à laquelle une charge tenue (presse, poids posé, roue) s'enfonce jusqu'à son équilibre. |
| `author_memory_s` | flottant | `10.0` | `0.0..600.0` | non | non | Durée, en secondes, pendant laquelle le dernier à avoir poussé une assembly, ou à l'avoir conduite, reste l'auteur de ses chocs ; 0 : aucune mémoire. |
| `max_propagation_depth` | entier | `4` | `0..8` | non | non | Profondeur maximale de propagation de l'énergie dans le graphe structurel. |
| `max_assemblies_per_tick` | entier | `64` | `4..1024` | non | non | Nombre maximal d'assemblies traitées par la chaîne de dommage en un tick. |
| `pending_queue_max` | entier | `4096` | `0..` | non | non | Taille maximale de la file d'impacts en attente. |
| `max_detach_per_tick` | entier | `4` | `0..64` | non | non | Nombre maximal de détachements de pièces par tick. |
| `max_debris` | entier | `96` | `0..512` | non | non | Nombre maximal de débris simultanés. |
| `max_debris_generation` | entier | `2` | `0..4` | non | non | Nombre maximal de générations successives de débris, pour borner la fragmentation en cascade. |
| `debris_lifetime_s` | entier | `90` | `5..1200` | non | non | Durée de vie d'un débris, en secondes. |
| `debris_sleep_s` | entier | `5` | `0..` | non | non | Délai d'immobilité, en secondes, au bout duquel un débris est endormi. |
| `persist_debris` | booléen | `false` | `true \| false` | non | non | Sauvegarde les débris avec le monde. |
| `explosion_sample_area` | flottant | `0.5` | `0.0..` | non | non | Aire représentée par un point d'échantillonnage d'explosion, en m². |
| `default_sharp_factor` | flottant | `8.0` | `1.0..64.0` | non | non | Facteur de concentration d'un impact tranchant : il réduit le rayon efficace, donc augmente la pénétration (13.3bis). |
| `default_blunt_factor` | flottant | `2.0` | `1.0..16.0` | non | non | Facteur d'étalement d'un impact contondant : il augmente le rayon efficace. |
| `energy_per_health_point` | flottant | `5000.0` | `0.0..` | non | non | Énergie, en joules, qui vaut un point de vie d'une part : la santé de la definition (`health`, en points) devient l'énergie que la part encaisse avant d'être détruite. Valeur de conception, à régler à l'œil. |
| `stage_hysteresis` | flottant | `0.02` | `0.0..0.25` | non | non | Part de la santé dont elle doit dépasser un seuil d'étape pour que l'étape s'allège (réparation, santé rendue) ; empêche l'étape d'osciller autour du seuil. |
| `explosion_internal_occlusion` | flottant | `0.5` | `0.0..1.0` | non | non | Part de l'énergie d'un point d'explosion qui passe quand une autre pièce de la même assembly le cache du centre ; 0 : l'abri est total, 1 : aucun abri. |
| `default_energy_per_point` | flottant | `200.0` | `0.0..` | non | non | Énergie, en joules, d'un point de dégâts de Minecraft quand sa source n'a pas de profil dans `damage_sources` (R-1121) : l'impact est contondant, au centre de masse. Valeur de conception, à régler à l'œil. |
| `default_shear_ratio` | flottant | `0.6` | `0.0..1.0` | non | non | Rapport entre résistance au cisaillement et résistance en traction, quand le matériau ne la déclare pas. |
| `deform_multiplier` | flottant | `1.0` | `0.0..16.0` | non | non | Multiplicateur des bosses : l'énergie qui part au champ de déformation. 1 : inchangé, 0 : aucune bosse. Une dimension a le sien dans `axion-server-overrides.toml`, `[dimensions."ns:chemin".damage]`. |
| `health_multiplier` | flottant | `1.0` | `0.0..16.0` | non | non | Multiplicateur de la santé que les parts perdent. 1 : inchangé, 0 : les parts ne perdent rien, 2 : elles perdent le double. Une dimension a le sien. |
| `tear_multiplier` | flottant | `1.0` | `0.0..16.0` | non | non | Multiplicateur de l'arrachement : l'énergie de structure qu'une part accumule, celle qui détachera les pièces (M7). 1 : inchangé, 0 : rien ne s'arrache. Une dimension a le sien. |
| `log_threshold_energy` | flottant | `100000.0` | `0.0..1000000000.0` | non | non | Énergie, en joules, qu'une part doit absorber en un tick pour entrer au journal des gros dégâts (`/axion damage log`) et être annoncée aux mods ; 0 : tout est noté. Valeur de conception, à régler à l'œil. |
| `log_size` | entier | `256` | `16..8192` | non | non | Nombre de lignes que garde le journal des gros dégâts ; la plus ancienne cède. |

### `[struct]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `max_gap` | flottant | `0.05` | `0.0..0.5` | non | non | Écart maximal, en mètres, entre deux pièces pour qu'une liaison structurelle soit générée automatiquement. |
| `max_link_area` | flottant | `4.0` | `0.01..64.0` | non | non | Aire maximale d'une liaison structurelle, en m². |
| `auto_links` | booléen | `true` | `true \| false` | non | non | Génère automatiquement les liaisons structurelles entre pièces voisines. |

### `[deformation]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `enabled` | booléen | `true` | `true \| false` | non | non | Active la déformation continue de géométrie. |
| `quality` | chaîne | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | non | non | Niveau de qualité de la déformation. auto laisse le gouverneur décider. |
| `max_field_bytes_per_assembly` | entier | `262144` | `0..` | non | non | Taille maximale du champ de déformation d'une assembly, en octets. |
| `max_residual_vertices` | entier | `4096` | `0..` | non | non | Nombre maximal de sommets portant un déplacement résiduel hors lattice. |
| `collider_refit_threshold` | flottant | `0.04` | `0.005..0.25` | non | non | Écart, en mètres, entre géométrie visuelle et géométrie de collision au-delà duquel le collider est réajusté. |
| `mass_update_threshold` | flottant | `0.05` | `0.0..` | non | non | Variation relative de volume d'un collider refait à partir de laquelle son centre et son inertie sont recalculés, à masse égale. |
| `elastic_release_s` | flottant | `5.0` | `0.0..` | non | non | Temps de retour à zéro d'une déformation élastique, en secondes. |
| `tear_enabled` | booléen | `false` | `true \| false` | non | non | Active la déchirure du maillage. EXPERIMENTAL. |
| `tear_max_cells_per_region` | flottant | `0.08` | `0.0..` | non | non | Fraction maximale des cellules d'une région pouvant être déchirées. |

### `[particles]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `enabled` | booléen | `true` | `true \| false` | non | non | Active le solveur de particules : tissu, cordes, câbles, filets, corps souples. |
| `quality` | chaîne | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | non | non | Niveau de qualité du solveur de particules. |
| `max_sets` | entier | `48` | `0..` | non | non | Nombre maximal d'ensembles de particules simulés côté client. |
| `max_sets_server` | entier | `16` | `0..` | non | non | Nombre maximal d'ensembles de particules simulés côté serveur. |
| `self_collide` | booléen | `false` | `true \| false` | non | non | Active l'auto-collision des particules. EXPERIMENTAL. |
| `tear` | booléen | `false` | `true \| false` | non | non | Active la déchirure des ensembles de particules. EXPERIMENTAL. |
| `visual_drift_max` | flottant | `0.25` | `0.02..2.0` | non | non | Dérive visuelle maximale tolérée, en mètres, entre la simulation client et l'état serveur (17.2bis). |
| `visual_freeze_ms` | entier | `500` | `100..5000` | non | non | Durée pendant laquelle l'affichage est gelé faute d'état serveur, en millisecondes. |

### `[budgets]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `sim_ns_per_tick` | entier | `3000000` | `0..` | non | non | Budget de la simulation physique, en nanosecondes par tick ; 0 : sans limite. |
| `damage_ns_per_tick` | entier | `1000000` | `0..` | non | non | Budget de la chaîne de dommage, en nanosecondes par tick. |
| `deformation_ns_per_tick` | entier | `1500000` | `0..` | non | non | Budget de la déformation, en nanosecondes par tick. |
| `particles_ns_per_tick` | entier | `1000000` | `0..` | non | non | Budget du solveur de particules, en nanosecondes par tick. |
| `render_prep_ns` | entier | `2000000` | `0..` | non | non | Budget de préparation du rendu, en nanosecondes par frame ; 0 : sans limite. |
| `occlusion_ns` | entier | `800000` | `0..` | non | non | Budget de l'occlusion culling logiciel, en nanosecondes par frame. |
| `asset_ns_per_tick` | entier | `1000000` | `0..` | non | non | Budget du chargement et de la compilation d'assets, en nanosecondes par tick ; 0 : sans limite. |
| `idle_hook_ns` | entier | `50000` | `0..` | non | non | Surcoût maximal d'un tick sans rien à simuler, en nanosecondes ; dépassé au p95 trois fenêtres de 100 ticks de suite, il se dit une fois au journal. |
| `submit_ns` | entier | `200000` | `0..` | non | non | Budget de soumission des commandes au moteur natif, en nanosecondes par tick ; les créations d'assemblies s'étalent sur plusieurs ticks pour le tenir, quatre par tick au moins, les autres commandes partent toujours. 0 : sans limite. |
| `native_mem_bytes` | entier | `536870912` | `0..` | non | non | Plafond de mémoire native, en octets. |
| `deform_mem_bytes` | entier | `134217728` | `0..` | non | non | Plafond de mémoire des champs de déformation, en octets. |
| `gpu_mem_bytes` | entier | `536870912` | `0..` | non | non | Plafond de mémoire GPU gérée par AXION, en octets. |
| `max_active_bodies` | entier | `2048` | `0..` | non | non | Nombre maximal de corps physiques actifs simultanément. |
| `max_deformed_assemblies` | entier | `256` | `0..` | non | non | Nombre maximal d'assemblies portant un champ de déformation. |
| `max_collider_refits_per_tick` | entier | `8` | `0..` | non | non | Nombre maximal de réajustements de collider par tick. |
| `max_visible_instances` | entier | `512` | `0..` | non | non | Nombre maximal d'instances rendues par frame. |
| `max_triangles_frame` | entier | `3000000` | `0..` | non | non | Nombre maximal de triangles rendus par frame ; dépassé au p95 trois fenêtres de 100 frames de suite, le rendu prend un cran de dégradation. 0 : sans limite. |
| `max_decals_frame` | entier | `512` | `0..` | non | non | Nombre maximal de décalques rendus par frame. |
| `max_shadow_instances` | entier | `128` | `0..` | non | non | Nombre maximal d'instances projetant une ombre AXION. |
| `query_ns_per_tick` | entier | `1000000` | `0..` | non | non | Budget des rayons que les mods lancent contre les assemblies, en nanosecondes par tick ; au-delà, les suivants ne testent que les boîtes englobantes et se disent approchés ; 0 : sans limite. |

### `[jobs]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `max_workers` | entier | `0` | `0..` | non | non | Nombre de threads du pool de jobs. 0 laisse AXION le déduire du nombre de cœurs disponibles. |

### `[assets]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `max_source_bytes` | entier | `134217728` | `0..` | non | non | Taille maximale d'un fichier source d'asset accepté, en octets. |
| `max_compiled_bytes` | entier | `268435456` | `0..` | non | non | Taille maximale d'un asset compilé, en octets. |
| `max_deform_bytes` | entier | `4194304` | `0..` | non | non | Taille maximale des données de déformation compilées d'un asset, en octets. |
| `max_compile_ms` | entier | `30000` | `0..` | non | non | Durée maximale de compilation d'un asset, en millisecondes. |
| `cache_max_bytes` | entier | `2147483648` | `0..` | non | non | Taille maximale du cache d'assets compilés, en octets. |
| `startup_timeout_s` | entier | `120` | `0..` | non | non | Délai maximal de préparation des assets au démarrage, en secondes. |
| `unload_delay_s` | entier | `60` | `0..` | non | non | Délai avant déchargement d'un asset inutilisé, en secondes. |

### `[world]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `tiles_per_tick` | entier | `8` | `1..64` | non | non | Nombre de tuiles de collision monde extraites par tick. |
| `tile_radius` | entier | `3` | `1..8` | non | non | Rayon, en tuiles, de la géométrie de collision monde maintenue autour d'une assembly. |

### `[vehicle]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `debris_ignore_s` | flottant | `1.0` | `0.0..` | non | non | Durée pendant laquelle un véhicule ignore les collisions avec ses propres débris, en secondes. |
| `max_suspension_misalignment` | flottant | `0.15` | `0.0..` | non | non | Désalignement maximal toléré d'une suspension déformée, en mètres, avant signalement. |
| `controller_budget_ns` | entier | `50000` | `1000..50000000` | non | non | Durée d'un appel de contrôleur de véhicule au-delà de laquelle il compte une faute, en nanosecondes. |
| `controller_strikes` | entier | `20` | `1..1200` | non | non | Fautes consécutives d'un contrôleur de véhicule (dépassements du budget ou exceptions) qui le désactivent pour la session. |

### `[attachment]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `max_chain` | entier | `8` | `0..` | non | non | Longueur maximale d'une chaîne d'assemblies attachées. |
| `snap_distance` | flottant | `2.0` | `0.1..16.0` | non | non | Distance à laquelle l'interaction attach cherche le socket d'une autre assembly, en blocs, quand elle ne déclare pas la sienne. |

### `[net]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `snapshot_rate_hz` | entier | `10` | `2..20` | non | non | Fréquence d'émission des snapshots d'état, en hertz. |
| `sync_radius` | flottant | `96.0` | `0.0..` | non | non | Rayon de synchronisation autour d'un joueur, en blocs. |
| `interpolation_delay_ms` | entier | `100` | `0..65535` | non | non | Retard d'interpolation appliqué côté client, en millisecondes. |
| `extrapolation_max_ms` | entier | `250` | `0..` | non | non | Durée maximale d'extrapolation en l'absence de snapshot, en millisecondes. |
| `snap_threshold` | flottant | `2.0` | `0.0..` | non | non | Écart, en mètres, au-delà duquel le client repositionne brutalement plutôt qu'interpoler, jusqu'à 20 m/s ; au-delà, il croît avec la vitesse de l'assembly, huit fois au plus. |
| `connection_read_rescue` | booléen | `true` | `true \| false` | non | non | Rattrape la course de connexion de Forge 47 : une lecture du client restée coupée à la connexion se redemande. |
| `prediction` | booléen | `true` | `true \| false` | non | non | Active la prédiction côté client pour l'assembly pilotée par le joueur. |
| `prediction_max_ping` | entier | `400` | `0..` | non | non | Latence maximale, en millisecondes, au-delà de laquelle la prédiction est désactivée. |
| `prediction_reenable_ratio` | flottant | `0.9` | `0.0..1.0` | non | non | Part de net.prediction_max_ping sous laquelle une prédiction coupée par sa latence se rétablit. |
| `prediction_max_corrections` | flottant | `0.5` | `0.0..1.0` | non | non | Part des corrections, sur les 100 dernières, qui démentent la prédiction (rejouées ou acceptées sans rejeu), parmi celles qui acquittent une entrée neuve, au-delà de laquelle elle est désactivée ; 1 ne la désactive jamais. |
| `prediction_replay_budget_ns` | entier | `8200000` | `0..` | non | non | Durée maximale d'un rejeu de la prédiction, en nanosecondes ; au-delà, le client accepte l'état du serveur sans rejouer. |
| `prediction_tolerance_position_m` | flottant | `0.01` | `0.0..` | non | non | Écart de position, en mètres, en deçà duquel l'état prédit vaut celui du serveur. |
| `prediction_tolerance_rotation_rad` | flottant | `0.005` | `0.0..` | non | non | Écart de rotation, en radians, en deçà duquel l'état prédit vaut celui du serveur. |
| `prediction_tolerance_velocity_ms` | flottant | `0.2` | `0.0..` | non | non | Écart de vitesse, en mètres par seconde, en deçà duquel l'état prédit vaut celui du serveur. |
| `prediction_tolerance_wet` | flottant | `0.05` | `0.0..` | non | non | Écart du mouillé de la route, de 0 à 1, en deçà duquel l'état prédit vaut celui du serveur. |
| `prediction_tolerance_wear` | flottant | `0.01` | `0.0..` | non | non | Écart d'usure d'un pneu, de 0 à 1, en deçà duquel l'état prédit vaut celui du serveur. |
| `prediction_tolerance_energy` | flottant | `0.01` | `0.0..` | non | non | Écart de carburant ou de batterie, en fraction de la plus grande des deux valeurs, en deçà duquel l'état prédit vaut celui du serveur. |
| `prediction_proxy_radius` | flottant | `32.0` | `0.0..` | non | non | Distance, en blocs, autour du véhicule prédit, jusqu'à laquelle les autres assemblies et les entités sont posées en proxies dans le monde prédit. |
| `max_bytes_per_second_per_player` | entier | `32768` | `0..` | non | non | Plafond de bande passante AXION par joueur, en octets par seconde. |
| `max_packets_per_second` | entier | `40` | `0..` | non | non | Plafond de paquets AXION par seconde et par joueur, pour chaque genre : les entrées, les places des joueurs portés avec l'azimut des occupants debout, et le reste (acquittements) se comptent à part, sous le même plafond. |
| `carry_tolerance` | flottant | `0.25` | `0.05..1.0` | non | oui | Écart, en blocs, jusqu'auquel un joueur porté par une assembly est reconnu sur elle par le serveur. |
| `max_impacts_per_packet` | entier | `64` | `0..` | non | non | Nombre maximal d'impacts groupés dans un paquet. |
| `digest_interval_ticks` | entier | `40` | `0..` | non | non | Intervalle, en ticks, entre deux empreintes de vérification d'état. |
| `max_deform_snapshots_per_second` | entier | `4` | `0..` | non | non | Plafond de snapshots de déformation par seconde en réplication par événements. |
| `max_deform_snapshots_per_second_fallback` | entier | `16` | `0..` | non | non | Plafond de snapshots de déformation par seconde en mode SNAPSHOT, quand la reconstruction déterministe n'est pas garantie (5.12bis). |
| `divergence_tolerance` | entier | `3` | `1..32` | non | non | Nombre de divergences d'empreinte tolérées avant bascule de RECONSTRUCT vers SNAPSHOT. |
| `deform_replication` | chaîne | `"auto"` | `auto \| snapshot` | non | non | Comment la déformation part vers les joueurs. auto : les chocs, rejoués par le client, quand les deux calculs sont garantis égaux, des instantanés sinon. snapshot : toujours des instantanés, plus lourds, pour ne dépendre d'aucun calcul du client. Vaut pour les connexions suivantes. |
| `events_per_player_tick` | entier | `16` | `1..256` | non | non | Événements de contenu qu'un tick du serveur envoie au plus à un joueur ; au-delà, ils ne partent pas, comptés et journalisés. |
| `max_synced_custom_bytes` | entier | `1024` | `16..32768` | non | non | Octets d'un espace de noms de données qu'un mod fait envoyer aux clients ; une écriture plus grosse est refusée. |

### `[persistence]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `max_bytes_per_assembly` | entier | `524288` | `0..` | non | non | Taille de l'état sauvegardé d'une assembly, en octets, au-delà de laquelle l'écriture le dit (E-1750) ; rien n'est tronqué ; 0 : sans plafond. |
| `max_custom_bytes` | entier | `16384` | `0..` | non | non | Taille maximale des données personnalisées persistées par une assembly, en octets. |
| `max_persisted_decals` | entier | `16` | `0..` | non | non | Nombre maximal de décalques sauvegardés par assembly. |
| `max_load_ns_per_tick` | entier | `500000` | `0..` | non | non | Budget de chargement d'état persisté, en nanosecondes par tick ; quatre créations d'assemblies par tick passent avant lui. |
| `journal_enabled` | booléen | `true` | `true \| false` | non | non | Active le journal latéral de récupération (22.5.2). |
| `journal_ns_per_tick` | entier | `200000` | `0..2000000` | non | non | Budget d'écriture du journal, en nanosecondes par tick. |
| `journal_max_bytes` | entier | `268435456` | `16777216..8589934592` | non | non | Taille maximale du journal, en octets. |

### `[limits]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `max_assemblies_per_dimension` | entier | `4096` | `0..` | non | non | Nombre maximal d'assemblies par dimension. |
| `max_spawn_per_command` | entier | `64` | `0..` | non | non | Nombre maximal d'assemblies créées par une seule commande. |

### `[watchdog]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `job_timeout_ms` | entier | `5000` | `0..` | non | non | Durée au-delà de laquelle un job est signalé en dépassement. Le watchdog ne tue jamais de thread (R-1901). |

### `[modules]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `vehicles` | booléen | `true` | `true \| false` | non | non | Active le module véhicules. |
| `joints` | booléen | `true` | `true \| false` | non | non | Active le module joints et contraintes. |
| `damage` | booléen | `true` | `true \| false` | non | non | Active le module dommage. |
| `deformation` | booléen | `true` | `true \| false` | non | non | Active le module déformation. |
| `structure` | booléen | `true` | `true \| false` | non | non | Active le module intégrité structurelle. |
| `repair` | booléen | `true` | `true \| false` | non | non | Active le module réparation. |
| `wear` | booléen | `true` | `true \| false` | non | non | Active le module usure de surface. |
| `particles` | booléen | `true` | `true \| false` | non | non | Active le module particules. |
| `animation` | booléen | `true` | `true \| false` | non | non | Active le module animation. |
| `attachments` | booléen | `true` | `true \| false` | non | non | Active le module attaches entre assemblies. |
| `blocks` | booléen | `true` | `true \| false` | non | non | Active le module blocs et items 3D. |

### `[content]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `examples` | booléen | `false` | `true \| false` | non | oui | Charge les dix definitions de démonstration embarquées (R-1790), rangées sous `axion/definitions/example/` à la racine du JAR et enregistrées par AXION comme un addon (ADR-162). |
| `dev_reload` | booléen | `false` | `true \| false` | oui | non | Autorise `/axion dev reload` (opérateur) : rappelle l'enregistrement de chaque mod, relit son dossier depuis le disque quand il tourne depuis ses sources, et renvoie le registre aux clients (ADR-162 D9). Réservé au développement. |
| `listener_strikes` | entier | `20` | `1..1200` | non | non | Fautes de suite d'un écouteur d'un mod (sièges, interactions, attaches), d'une de ses sources procédurales ou d'un de ses canaux, qui le désactivent pour la session. |
| `rebind_per_tick` | entier | `4` | `1..256` | non | non | Assemblies vivantes reliées par tick à leur definition rechargée (ADR-175 D5) : le reste attend le tick suivant, et vit d'ici là sur la definition d'avant. |
| `max_scale_variants` | entier | `64` | `1..4096` | non | non | Échelles différentes qu'une même session tient à la fois pour ses assemblies (ADR-189 D2) : au-delà, changer l'échelle d'une instance vers une nouvelle échelle est refusé. |

### `[integration.rustforgex]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `mode` | chaîne | `"auto"` | `auto \| off` | non | non | Détection d'un mod d'optimisation tiers. AXION n'en dépend jamais et fonctionne identiquement en son absence. |
| `cpu_share` | chaîne | `"auto"` | `auto \| half \| full \| <entier>` | non | non | Part de parallélisme qu'AXION s'autorise en présence d'un autre consommateur de CPU. Un entier fixe le nombre de threads. |
| `bridge` | booléen | `true` | `true \| false` | non | non | Active le pont d'interopérabilité optionnel. Réflexif, isolé, désactivable ; aucune fonctionnalité d'AXION n'en dépend. |
| `hint_no_transform` | booléen | `true` | `true \| false` | non | non | Signale aux outils tiers qu'AXION préfère ne pas voir son bytecode transformé. Une indication, jamais une exigence. |

### `[debug]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `checksum_buffers` | booléen | `false` | `true \| false` | oui | non | Vérifie l'intégrité des tampons échangés avec le natif. Coûteux, réservé au diagnostic. |
| `record_incidents` | booléen | `false` | `true \| false` | oui | non | Enregistre de quoi rejouer un incident. |

## `axion-client.toml`

### `[render]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `backend` | chaîne | `"auto"` | `auto \| native \| vanilla` | non | non | Backend de rendu. auto bascule sur vanilla en présence d'un shaderpack. |
| `max_distance` | flottant | `128.0` | `0.0..` | non | non | Distance maximale de rendu des objets AXION, en blocs. |
| `lod_bias` | entier | `0` | `-2..3` | non | non | Décalage appliqué au choix du niveau de détail. Négatif privilégie la qualité. |
| `anisotropy` | entier | `16` | `1..16` | non | non | Filtrage anisotrope des textures d'AXION, borné par le maximum du GPU : garde nettes les surfaces vues de biais. 1 l'éteint (ADR-164). |
| `instancing_threshold` | entier | `4` | `0..` | non | non | Nombre d'instances identiques à partir duquel l'instanciation GPU est employée. |
| `indirect` | booléen | `true` | `true \| false` | non | non | Autorise le rendu indirect. Utilisé seulement si GL 4.3 est disponible. |
| `compute` | booléen | `true` | `true \| false` | non | non | Autorise les shaders de calcul. Utilisé seulement si GL 4.3 est disponible. |
| `max_skinned_instances` | entier | `128` | `0..` | non | non | Nombre maximal d'instances skinnées par frame ; au-delà, les plus lointaines se dessinent au repos (R-791). |
| `max_palette_bones` | entier | `128` | `0..` | non | non | Nombre maximal d'os dans une palette de skinning. |
| `max_deform_pages_per_frame` | entier | `256` | `0..` | non | non | Nombre maximal de pages de déformation téléversées vers le GPU par frame. |
| `max_decals_per_assembly` | entier | `64` | `0..` | non | non | Nombre maximal de décalques portés par une assembly. |
| `max_morph_targets_per_asset` | entier | `8` | `0..` | non | non | Nombre maximal de cibles de morphing par asset. |
| `max_shader_variants` | entier | `64` | `0..` | non | non | Nombre maximal de variantes de shader compilées. |
| `vanilla_max_skinned_vertices` | entier | `50000` | `0..` | non | non | Plafond de sommets animés par frame dans le backend vanilla. |
| `vanilla_max_deformed_vertices` | entier | `100000` | `0..` | non | non | Plafond de sommets déformés par frame dans le backend vanilla. |
| `vanilla_max_decals` | entier | `64` | `0..` | non | non | Plafond de décalques par frame dans le backend vanilla. |
| `per_node_lightmap` | booléen | `false` | `true \| false` | non | non | Échantillonne la lumière par nœud plutôt que par assembly. Plus fidèle, plus coûteux. |
| `item_max_triangles` | entier | `20000` | `0..` | non | non | Nombre maximal de triangles pour le rendu 3D d'un item. |
| `shadow` | chaîne | `"map"` | `map \| contact \| none` | non | non | Technique d'ombre propre aux objets AXION. |
| `shadow_ground_quad` | booléen | `true` | `true \| false` | non | non | Ajoute une ombre de contact au sol sous les objets. |
| `shadow_ns` | entier | `1500000` | `0..` | non | non | Budget du rendu des ombres, en nanosecondes par frame. |
| `probe_interval_frames` | entier | `20` | `0..` | non | non | Intervalle, en frames, entre deux mises à jour de la sonde d'environnement. |
| `ssr_max_roughness` | flottant | `0.25` | `0.0..` | non | non | Rugosité maximale au-delà de laquelle les réflexions en espace écran sont abandonnées. |
| `max_occluders` | entier | `512` | `0..` | non | non | Nombre maximal d'occulteurs retenus pour l'occlusion culling logiciel. |
| `backend_silhouette_tolerance` | flottant | `0.01` | `0.0..0.05` | non | non | Écart de silhouette toléré entre les deux backends de rendu (19.2bis). |

### `[quality]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `deformation` | chaîne | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | non | non | Niveau de qualité de la déformation côté client. |
| `particles` | chaîne | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | non | non | Niveau de qualité des particules. |
| `shadows` | chaîne | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | non | non | Niveau de qualité des ombres. |
| `decals` | chaîne | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | non | non | Niveau de qualité des décalques. |
| `occlusion` | chaîne | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | non | non | Niveau de qualité de l'occlusion culling. |
| `lighting` | chaîne | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | non | non | Niveau de qualité de l'éclairage. |
| `skinning` | chaîne | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | non | non | Niveau de qualité du skinning. |
| `reflections` | chaîne | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | non | non | Niveau de qualité des réflexions. |
| `parallax` | chaîne | `"auto"` | `auto \| off \| low \| medium \| high \| ultra` | non | non | Niveau de qualité du parallax mapping. |

### `[overlay]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `enabled` | booléen | `false` | `true \| false` | oui | non | Affiche l'overlay de diagnostic. |

### `[hud]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `dashboard` | booléen | `true` | `true \| false` | oui | non | Affiche le tableau de bord du véhicule conduit : le défaut et les jauges que sa definition déclare. |
| `dashboard_scale` | flottant | `1.0` | `0.5..2.0` | oui | non | Échelle du tableau de bord, par rapport à l'interface de Minecraft. |
| `speed_unit` | chaîne | `"kmh"` | `kmh \| mph` | oui | non | Unité de la vitesse affichée par le tableau de bord. |
| `widget_budget_ns` | entier | `200000` | `10000..5000000` | oui | non | Temps qu'un widget du tableau de bord peut prendre à chaque image, en nanosecondes ; vingt dépassements ou exceptions de suite le désactivent pour la session. |
| `terrain_hold_message` | booléen | `true` | `true \| false` | oui | non | Dit au conducteur, dans la barre d'action, que le serveur retient son véhicule devant un terrain pas encore prêt. |

### `[camera]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `level_horizon` | booléen | `false` | `true \| false` | oui | non | Tient l'horizon sur toutes les vues de véhicule, celles qui le déclarent solidaire comprises. |

### `[input]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `device` | booléen | `true` | `true \| false` | oui | non | Lit la manette ou le manche du joueur assis à un siège, fenêtre au premier plan et sans écran ouvert. |
| `device_rank` | entier | `-1` | `-1..15` | oui | non | Rang du périphérique lu ; -1 prend le premier branché. |
| `device_deadzone` | flottant | `0.12` | `0.0..0.9` | oui | non | Part de la course ignorée autour du repos ; le reste s'étend à toute la course. |
| `device_curve` | flottant | `1.5` | `1.0..4.0` | oui | non | Exposant de la réponse : 1 linéaire, au-delà plus fin près du neutre. |
| `stick_radius` | flottant | `0.25` | `0.05..0.5` | oui | non | Rayon du cercle où la souris est un manche, en part de la hauteur de l'écran. |
| `stick_deadzone` | flottant | `0.05` | `0.0..0.9` | oui | non | Part du rayon ignorée autour du centre du cercle ; le reste s'étend à toute la course. |
| `stick_sensitivity` | flottant | `1.0` | `0.1..10.0` | oui | non | Vitesse du curseur dans le cercle, multipliée à celle du véhicule et à celle de la souris du jeu. |
| `stick_invert` | booléen | `false` | `true \| false` | oui | non | Inverse le haut et le bas du manche à la souris. |
| `device_throttle` | chaîne | `"right_trigger"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | oui | non | Axe du périphérique qui mène l'accélérateur ; - devant l'inverse, axis_N prend l'axe de ce rang. |
| `device_brake` | chaîne | `"left_trigger"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | oui | non | Axe du périphérique qui mène le frein ; - devant l'inverse, axis_N prend l'axe de ce rang. |
| `device_steer` | chaîne | `"left_x"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | oui | non | Axe du périphérique qui mène la direction, positive à droite ; - devant l'inverse, axis_N prend l'axe de ce rang. |
| `device_clutch` | chaîne | `"none"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | oui | non | Axe du périphérique qui mène l'embrayage ; - devant l'inverse, axis_N prend l'axe de ce rang. |
| `device_handbrake` | chaîne | `"none"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | oui | non | Axe du périphérique qui mène le frein à main ; - devant l'inverse, axis_N prend l'axe de ce rang. |
| `device_pitch` | chaîne | `"right_y"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | oui | non | Axe du périphérique qui mène le tangage, positif nez en haut : manche tiré ; - devant l'inverse, axis_N prend l'axe de ce rang. |
| `device_roll` | chaîne | `"right_x"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | oui | non | Axe du périphérique qui mène le roulis, positif à droite ; - devant l'inverse, axis_N prend l'axe de ce rang. |
| `device_yaw` | chaîne | `"left_x"` | `none \| left_x \| -left_x \| left_y \| -left_y \| right_x \| -right_x \| right_y \| -right_y \| left_trigger \| -left_trigger \| right_trigger \| -right_trigger \| axis_0 \| -axis_0 \| axis_1 \| -axis_1 \| axis_2 \| -axis_2 \| axis_3 \| -axis_3 \| axis_4 \| -axis_4 \| axis_5 \| -axis_5 \| axis_6 \| -axis_6 \| axis_7 \| -axis_7` | oui | non | Axe du périphérique qui mène le lacet, positif à droite ; - devant l'inverse, axis_N prend l'axe de ce rang. |
| `device_button_a` | entier | `1` | `0..16` | oui | non | Commande générique que tient le bouton A de la manette ; 0 n'en tient aucune. |
| `device_button_b` | entier | `2` | `0..16` | oui | non | Commande générique que tient le bouton B de la manette ; 0 n'en tient aucune. |
| `device_button_x` | entier | `3` | `0..16` | oui | non | Commande générique que tient le bouton X de la manette ; 0 n'en tient aucune. |
| `device_button_y` | entier | `4` | `0..16` | oui | non | Commande générique que tient le bouton Y de la manette ; 0 n'en tient aucune. |
| `device_button_left_bumper` | entier | `5` | `0..16` | oui | non | Commande générique que tient le bouton d'épaule gauche de la manette ; 0 n'en tient aucune. |
| `device_button_right_bumper` | entier | `6` | `0..16` | oui | non | Commande générique que tient le bouton d'épaule droit de la manette ; 0 n'en tient aucune. |
| `device_button_back` | entier | `7` | `0..16` | oui | non | Commande générique que tient le bouton retour de la manette ; 0 n'en tient aucune. |
| `device_button_start` | entier | `8` | `0..16` | oui | non | Commande générique que tient le bouton départ de la manette ; 0 n'en tient aucune. |
| `device_button_dpad_up` | entier | `9` | `0..16` | oui | non | Commande générique que tient le bouton haut de la croix de la manette ; 0 n'en tient aucune. |
| `device_button_dpad_down` | entier | `10` | `0..16` | oui | non | Commande générique que tient le bouton bas de la croix de la manette ; 0 n'en tient aucune. |
| `device_button_dpad_left` | entier | `11` | `0..16` | oui | non | Commande générique que tient le bouton gauche de la croix de la manette ; 0 n'en tient aucune. |
| `device_button_dpad_right` | entier | `12` | `0..16` | oui | non | Commande générique que tient le bouton droite de la croix de la manette ; 0 n'en tient aucune. |
| `device_button_left_thumb` | entier | `13` | `0..16` | oui | non | Commande générique que tient le bouton du manche gauche de la manette ; 0 n'en tient aucune. |
| `device_button_right_thumb` | entier | `14` | `0..16` | oui | non | Commande générique que tient le bouton du manche droit de la manette ; 0 n'en tient aucune. |

### `[debug]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `gl` | booléen | `false` | `true \| false` | oui | non | Active la validation des appels OpenGL. Coûteux, réservé au diagnostic. |

## `axion-server.toml`

### `[server]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `allow_client_prediction` | booléen | `true` | `true \| false` | non | non | Autorise les clients à prédire le mouvement de l'assembly qu'ils pilotent. |
| `kick_on_input_abuse` | booléen | `true` | `true \| false` | non | non | Expulse un client dont les entrées sortent des bornes admises de façon répétée. |
| `allow_experimental_authority` | booléen | `false` | `true \| false` | non | non | Autorise le mode d'autorité SERVER_FULL pour les particules. EXPERIMENTAL. |

### `[world.trajectory]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `horizon_s` | flottant | `10.0` | `0.0..60.0` | non | non | Horizon, en secondes de course, des chunks chargés devant un véhicule piloté ; 0 : aucun. |
| `chunks_per_vehicle` | entier | `192` | `0..1024` | non | non | Chunks tenus au plus devant un véhicule piloté, les plus proches d'abord ; 0 : aucun. |
| `chunks_per_dimension` | entier | `768` | `0..8192` | non | non | Chunks tenus au plus par dimension, tous véhicules confondus, les plus proches d'abord ; 0 : aucun. |
| `requests_per_tick` | entier | `4` | `0..64` | non | non | Nouveaux chunks demandés au plus par tick, tous véhicules confondus, jusqu'à 100 m/s ; en proportion de la vitesse au-delà ; 0 : aucun. |
| `pending_per_dimension` | entier | `16` | `0..8192` | non | non | Chunks demandés pas encore là au plus par dimension, les plus proches d'abord, jusqu'à 100 m/s ; en proportion de la vitesse au-delà : Minecraft génère au même rang tout ce qui est demandé ; 0 : aucun. |
| `allow_api` | booléen | `true` | `true \| false` | non | non | Accorde aux mods qui le demandent le chargement de la trajectoire d'un engin sans pilote (CAP-97). |

### `[world.terrain]`

| Option | Type | Défaut | Domaine | Chaud | Serveur | Description |
|---|---|---|---|---|---|---|
| `ground_estimate` | booléen | `true` | `true \| false` | non | non | Tient pour vide une section non chargée au-dessus du sol que le générateur de la dimension estime, marge comprise. |
| `ground_margin` | entier | `96` | `0..1024` | non | non | Marge au-dessus du sol estimé, en blocs, pour arbres, structures et constructions. |

## `axion-server-overrides.toml`

Les surcharges de l'administrateur du serveur (ADR-162 D8, ADR-165 D4) : des
multiplicateurs bornés et des correspondances de blocs, appliqués au contenu
résolu avant sa validation ; aucun nouveau contenu. Le serveur envoie aux
clients le contenu surchargé : ils n'ont pas besoin de ce fichier.

Le serveur l'écrit au premier démarrage, entièrement commenté — il ne porte
alors aucune surcharge —, et le relit au démarrage et à chaque `/reload`.
Chaque surcharge, appliquée ou refusée avec sa cause, s'écrit au journal du
serveur ; `/axion status` en donne le compte.

| Section | Clé | Effet |
|---|---|---|
| `[physics_materials."<ns>:<matériau>"]` | une grandeur numérique du matériau (DM-07) | la multiplie |
| `[definitions."<ns>:<définition>"]` | `mass` | multiplie toutes les masses écrites : `physics.mass`, corps, pièces, roues |
| `[definitions."<ns>:<définition>"]` | `engine_torque` | multiplie chaque couple de `powertrain.engine.torque_curve` |
| `[definitions."<ns>:<définition>"]` | `brake_torque` | multiplie `brakes.max_torque_front`, `max_torque_rear` et `handbrake_torque` |
| `[tires."<ns>:<pneu>"]` | `grip` | multiplie `mu_long` et `mu_lat` |
| `[block_materials]` | `"<ns>:<bloc>"` ou `"#<ns>:<étiquette>"` | le matériau d'un bloc ou d'une étiquette de blocs, lu après les correspondances des mods |
| `[dimensions."<ns>:<dimension>"]` | `scale` | l'échelle des distances de la dimension, de 1 à 10 000 (ADR-207 D5) ; obligatoire dès qu'une clé de l'échelle est là, et dans une table sans `environment` ni `max_speed` |
| `[dimensions."<ns>:<dimension>"]` | `axes` | `"horizontal"` (par défaut) ou `"all"` : les axes que l'échelle raccourcit |
| `[dimensions."<ns>:<dimension>"]` | `near`, `far` | la bande de fondu en blocs, 16 et 64 par défaut, avec `0 ≤ near < far` : en deçà de `near` d'un collider l'échelle est 1, au-delà de `far` elle est entière |
| `[dimensions."<ns>:<dimension>".environment]` | `gravity`, `wind` | la gravité (m/s², norme ≤ 50) et le vent (m/s, ≤ 10⁴) de la dimension, `[x, y, z]` (ADR-214 D1) ; sans, `physics.gravity` et aucun vent |
| `[dimensions."<ns>:<dimension>".environment.air]` | `density`, `reference_y`, `scale_height`, `temperature` | l'air selon l'altitude : 1,225 kg/m³ à `y = 63`, 8 500 blocs, 288,15 K par défaut ; sans la table, 1,225 kg/m³ partout ([Physique](PHYSICS.md#lenvironnement-dune-dimension)) |
| `[dimensions."<ns>:<dimension>".environment.gusts]` | `amplitude`, `length`, `period`, `vertical`, `seed` | les rafales (ADR-214 D2) : jusqu'à `amplitude` m/s, un réseau de pas `length` blocs et `period` s ; les trois premières obligatoires, `vertical` et `seed` à 0 sans |
| `[dimensions."<ns>:<dimension>"]` | `max_speed` | le plafond de vitesse de la dimension, en m/s, dans ]0 ; 299 792 458] (ADR-211 D5) ; 680 sans réglage ; seul, il ne règle pas l'échelle |
| `[vehicle_speeds]` | `<type>` ou `"<type>/<sous-type>"` | la vitesse maximale, en m/s, des assemblies dont la definition déclare ce type ou ce sous-type dans `category` (ADR-211 D3) ; le sous-type l'emporte sur son type |
| `[fluids."<ns>:<type de fluide>"]` | `density` | la masse volumique du fluide en kg/m³, finie, de valeur absolue au plus 100 000 (ADR-213 D3) ; obligatoire ; nulle ou négative, le fluide ne porte pas |

Un multiplicateur va de 0,1 à 10 et ne touche que les valeurs écrites ; le
produit s'arrondit à douze chiffres significatifs. Une surcharge est refusée,
et dite au journal avec sa cause, si sa cible n'existe pas, si sa clé est
inconnue, si son multiplicateur sort des bornes, si sa cible n'écrit aucune
valeur à multiplier, si une valeur multipliée sort de son domaine, si une
définition surchargée ne passe plus son schéma, ou si une correspondance de
blocs nomme un matériau qu'aucun mod ne déclare.

La section `[dimensions]` ne multiplie rien : elle règle l'échelle des
distances d'une dimension, la source « serveur » des trois (ADR-207 Q3) — elle
l'emporte sur l'API d'un mod, qui l'emporte sur le fichier
`axion/dimensions/<chemin>.json` qu'un mod enregistre. Une dimension dont la
table est fautive est refusée entière, nommée au journal : un réglage à demi
lu ne serait celui de personne. `/axion dimension` dit l'échelle en vigueur et
la source qui l'a posée. Sa sous-table `environment` règle de même la gravité,
le vent et l'air (ADR-214 D1), champ par champ : le serveur peut régler le seul
vent d'une dimension dont un mod déclare l'air.

La section `[fluids]` ne multiplie rien non plus : elle règle la densité d'un
type de fluide (`minecraft:water` pour l'eau calme comme pour celle qui
s'écoule), la source « serveur » des trois (ADR-213 D3) — elle l'emporte sur
l'API d'un mod, qui l'emporte sur le fichier `axion/fluids/<chemin>.json`
qu'un mod enregistre ; sans aucune, la densité que le type déclare (eau 1 000,
lave 3 000). Un fluide dont la table est fautive est refusé entier, nommé au
journal. Les joueurs reçoivent la densité en vigueur, et les volumes de fluide
autour des assemblies se relisent.

Les vitesses (CAP-107, ADR-211) : la vitesse maximale d'une assembly est la
première présente d'une vitesse forcée par un mod (API), de la ligne de son
sous-type puis de son type dans `[vehicle_speeds]`, de `physics.max_speed` de
sa definition, et de 300 m/s ; le plafond de sa dimension (`max_speed`) la
borne toujours. `/axion info` dit la vitesse effective et sa source,
`/axion dimension` le plafond et ce que dit chacune de ses sources.

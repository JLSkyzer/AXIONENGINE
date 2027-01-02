# Les chocs et le dommage

Ce que le moteur calcule quand quelque chose heurte, écrase ou presse une assembly (C-41, [ADR-235](../decisions/ADR-235.md)), et ce que
cette énergie fait de la santé de ses parts (C-35, [ADR-236](../decisions/ADR-236.md)). Il plie aussi la collision avec le champ de déformation et déplace ce qui est monté dessus.

## Ce qu'un choc transmet

L'énergie d'un choc est celle que le contact a réellement dissipée pendant le tick, frottement compris. Un objet posé, même
lourd, ne dissipe rien.

Elle se partage entre les deux côtés selon leur dureté (`hardness_pressure`) : le plus tendre en prend plus. Contre un mur de
pierre, une carrosserie prend presque tout ; contre une autre carrosserie, la moitié. Chacun en garde ensuite
`energy_absorption`. La somme des deux ne dépasse jamais l'énergie du choc.

Chaque impact dit la part touchée, le point, la normale, la vitesse, l'énergie, l'enfoncement, son **origine** (contact, chute,
écrasement, explosion, projectile, feu, API) et sa **nature** :

| Nature | Quand | Effet |
|---|---|---|
| pointe (`SHARP`) | la zone touchée fait moins de 2 cm de côté | plus profond, sur moins d'aire (`damage.default_sharp_factor`) |
| contondant (`BLUNT`) | une grande zone, ou une chute sur le terrain | moins profond, sur plus d'aire (`damage.default_blunt_factor`) |
| continu (`CONTINUOUS`) | une charge tenue | voir plus bas |

## Les matériaux règlent l'enfoncement

| Clé du [matériau](MATERIALS.md) | Effet |
|---|---|
| `hardness_pressure` | la pression que la matière tient : deux fois moins, et une charge tenue s'enfonce deux fois plus |
| `energy_absorption` | la part de l'énergie gardée en déformation et dommage |
| `indenter_radius_ref` | le rayon de l'empreinte quand la géométrie n'en donne pas de plus grand |

**Une tôle n'est pas de l'acier plein.** `hardness_pressure` est celle de la matière **massive** : avec l'acier (750 MPa), une roue
de voiture ne marque rien, et un choc de route ne laisse aucune bosse. Une carrosserie est creuse : déclare ses pièces en
`axion:sheet_metal`, ou un matériau à toi dont la dureté **et** la limite d'élasticité (`yield_strength`) sont bien plus basses, de
l'ordre de 0,15 et 1 MPa. Avec la dureté seule, la bosse revient en place (voir [Matériaux](MATERIALS.md)).

**Un toit est plus tendre qu'un avant.** Il tient de l'ordre de 40 kPa : donnez-lui 4,5e4 Pa pour qu'un engin lourd qui passe dessus l'enfonce franchement. La dureté descend jusqu'à 1e4 Pa.
Il s'enfonce, il ne s'effondre pas : une cabine qui s'aplatit appartient à M7.

**Plus le choc est fort, plus la tôle plie.** Un petit choc laisse une calotte de la taille de ce qui frappe. Un choc de route la dépasse : le creux garde le
volume que son énergie écrase, s'élargit, et ce qu'une cellule ne peut plus prendre pousse la suivante. La tôle qu'il serre se plie en accordéon : un capot se
lève derrière un pare-chocs qui recule. La profondeur s'arrête à `max_disp` de la région, la moitié de la plus petite dimension de la pièce ([ADR-253](../decisions/ADR-253.md)).

**Un choc prend la forme de ce qu'on frappe.** Un mur enfonce toute la face qu'il rencontre, un poteau sa largeur. Il n'y a rien à déclarer.

**Un petit choc répété ne creuse pas sans fin.** Au fond d'un creux plus profond que le sien, il n'ajoute presque rien : un engin qui tremble sur un autre ne finit pas par le traverser. Un
choc de route, lui, creuse toujours, même dans une épave.

**Une zone froissable.** L'avant d'une voiture est fait pour s'écraser, la cabine non. Dis-le avec une [zone](#le-dommage--la-santé-des-parts) : `deform_multiplier` multiplie les bosses, pas la
perte de santé.

```json
"damage_zones": [
  { "name": "front_crumple", "part": "front_bumper", "deform_multiplier": 2.5 }
]
```

C'est aussi le réglage d'un modèle agrandi : une voiture à l'échelle 1,5 qui garde sa masse réelle a la même énergie pour une tôle trois fois plus
volumineuse, et paraît à peine marquée.

**Un choc creuse tout ce qui est là.** La pièce frappée, et les autres pièces du même corps à sa portée : le capot et la carrosserie
s'enfoncent avec le châssis, chacun selon son matériau. Une pièce qu'un joint détache, une porte par exemple, ne prend que ses propres
chocs. La santé, elle, reste à la pièce frappée.

## Les charges lentes

Une presse, un godet, un poids posé, une roue ou une chenille n'ont pas besoin de vitesse : leur **force** enfonce la matière jusqu'à la
profondeur où elle la tient, ou jusqu'à la borne de la tôle (`max_disp` de sa région), puis plus rien. Un engin garé sur une épave ne la
ronge pas. La vitesse d'enfoncement est `damage.crush_speed`.

Sous une roue, une chenille ou une patte, ce qui est écrasé prend toute la force. L'engin, lui, ne se marque qu'au-delà de trois fois sa
charge de repos : rouler ne l'abîme pas, retomber d'un saut, si.

## Racler n'est pas cogner

Une coque qui longe un quai glisse de plusieurs mètres pour quelques millimètres enfoncés : son frottement dépense beaucoup d'énergie sans appuyer
davantage. Il ne creuse donc que jusqu'à hauteur de ce qui appuie ; le reste use la surface. La tôle n'est jamais poussée plus le long
d'elle-même que vers l'intérieur.

## L'auteur d'un choc

Chaque impact porte l'entité responsable : le conducteur de l'engin qui frappe, sinon celui qui l'a poussé. Une voiture poussée contre une
autre désigne donc le pousseur. Le moteur s'en souvient `damage.author_memory_s` secondes.

## La collision suit la tôle

Un creux se voit, et il se touche : le solveur, les joueurs et les mobs, les passagers debout et les rayons lisent la forme pliée de **cet** engin.
Une assembly intacte partage les formes de sa definition et ne coûte rien ; réparée jusqu'au bout, elle les reprend. Une charge restée posée sur une
tôle réparée l'enfonce de nouveau, au même fond.

- Tout collider d'une part déformable suit, sur un corps dynamique, **fixe** (une glissière) ou **mené** (une plateforme). Pour en figer un,
  pose [`no_refit`](ASSETS.md) sur lui : un châssis qui doit rester droit, par exemple.
- La forme se refait quand la tôle a bougé de plus de `deformation.collider_refit_threshold` (4 cm) depuis la dernière fois, à raison de
  `budgets.max_collider_refits_per_tick` (8) par tick ; les autres attendent leur tour, au plus près d'un joueur d'abord. L'écart entre ce qu'on voit
  et ce qu'on touche est donc de cet ordre.
- La forme pliée est faite de convexes, 64 au plus par collider : une tôle très froissée est suivie moins finement.
- **Se plier n'est pas un choc** : rien ne se réveille, aucune vitesse ne change. Un objet endormi sur une tôle qui s'enfonce sous lui y reste
  jusqu'à ce que quelque chose le réveille.
- **La masse ne change pas.** Au-delà de `deformation.mass_update_threshold` (5 % de volume), le centre de masse et l'inertie suivent la forme ; une masse
  déclarée dans la definition reste entière.

`/axion metrics` donne `axion.refit.*` (refaits, rendus droits, échoués, en attente, durée) et `axion.deform.collider_lag_um`, le plus grand retard en
attente, en micromètres. Chez un joueur distant, la même forme se refait à partir des chocs reçus : il marche dans le creux, et son véhicule
prédit s'y appuie. Le détail est dans [ADR-238](../decisions/ADR-238.md) et [ADR-240](../decisions/ADR-240.md) ; ce qui voyage, dans
[Réseau](NETWORKING.md).
## Le dommage : la santé des parts

Chaque impact est réparti, une fois par tick, entre quatre usages : **déformation**, **structure** (ce que la casse lira en M7), **usure de
surface** (la peinture, en M9) et **perte** (chaleur, bruit). La répartition suit la matière de la pièce frappée :

| Clé du matériau | Rôle |
|---|---|
| `damage_multiplier` | multiplie l'énergie qui compte (une vitre en reçoit plus qu'un blindage) |
| `plasticity` | la part de l'effort qui plie plutôt que de casser |
| `yield_strength`, `fracture_strength` | les contraintes où la tôle plie et où elle rompt |
| `hardness` | plus la matière est dure, moins elle s'use en surface |
| `flags` : `brittle`, `non_deformable` | un matériau fragile ne plie pas, il casse ; un matériau indéformable ne plie jamais |

Une part qui a de la `health` (en points de vie) la perd de `énergie / damage.energy_per_health_point`. Quand elle franchit un seuil
(`stages.scratched`, `damaged`, `heavy`, par défaut 95 %, 65 % et 30 % de sa santé), elle change d'**étape** : `INTACT`, `SCRATCHED`, `DAMAGED`,
`HEAVY`, `DESTROYED`. Une réparation ne la rend à l'étape d'avant qu'au-dessus du seuil de `damage.stage_hysteresis` : l'étape ne clignote pas.
`propagation` envoie une part de l'énergie à la part parente.

Les **zones** (`damage_zones`) donnent un multiplicateur à un node, une part ou une région, et se chaînent par `parent` (huit niveaux au plus). Une zone qui
ne désigne rien est une zone mère : elle ne sert qu'à porter son multiplicateur à ses enfants.

### Ce qu'une étape déclenche

```json
"on_part_stage": {
  "door_l": {
    "DAMAGED": { "swap_mesh": { "node": "door_l", "with": "door_l_dented" }, "emit_event": "door_dented" },
    "HEAVY":   { "jam_joint": "door_l_hinge", "disable_seat": "passenger_left" },
    "INTACT":  { "show_node": "door_l" }
  }
}
```

Entrer dans une étape joue ses actions, dans cet ordre : `set_variable`, `emit_event`, `hide_node`, `show_node`, `swap_mesh`, `set_material_param`,
`jam_joint`, `disable_seat`, `play_animation`. Une part qui saute plusieurs étapes joue celles qu'elle a franchies, dans l'ordre ; une réparation ne joue que celle où
elle se retrouve. `break_joint`, `detach_part` et `spawn_debris` appartiennent à M7 : le schéma 19 les refuse en le disant.

### Montrer le dommage sans déformer

Tout ne se déforme pas : une vitre, un phare, une caisse en bois, ou n'importe quoi chez un joueur qui a coupé la déformation (`Q-0`). Une part dit alors ce qu'elle
**montre** et ce qu'elle **heurte** à chaque étape, avec des **nodes** du modèle (schéma 22) :

```json
"parts": [ {
  "name": "phare", "root_node": "phare", "health": 40, "flags": ["no_deform"],
  "meshes": { "intact": "phare_neuf", "damaged": "phare_fele", "destroyed": "phare_casse" },
  "collider_variants": { "DESTROYED": "phare_casse_choc" }
} ]
```

- `meshes` : un seul des nodes se dessine à la fois. `damaged` sert dès l'étape `DAMAGED`, `destroyed` dès `DESTROYED`. Une variante que tu n'écris pas (ou `null`) cède à la
  moins abîmée que tu as écrite. Mets les trois nodes **côte à côte** : une variante rangée sous `intact` se cacherait avec lui, et le chargement te le dit.
- Une part **qui se déforme** montre sa bosse, pas `damaged` : seul `destroyed` la remplace. `damaged` lui sert à `Q-0`, ou quand le serveur ne déforme rien.
- `collider_variants` : à partir de `SCRATCHED`, `DAMAGED`, `HEAVY` ou `DESTROYED`, le collider du node nommé remplace celui de la part. Une étape que tu n'écris pas garde le dernier
  atteint ; réparée, la part reprend le sien. Il ne sert qu'à ce qui ne se déforme pas, et de secours quand la tôle est trop froissée pour être retaillée. Le node doit être sur le même
  corps que la part ; son collider n'agit jamais avant son étape.
- Le drapeau `hide_when_destroyed` fait disparaître la part une fois détruite (tous les schémas). Son collider, lui, reste : donne-lui un `collider_variants.DESTROYED` plus petit si besoin.
- Une part sans `health` ne change jamais d'étape : le chargement le dit si elle déclare l'une de ces clés.
- Avant le schéma 22, `meshes` et `collider_variants` se lisent sans effet, et le chargement le dit.

Pour un effet plus libre, `on_part_stage` (ci-dessus) cache, montre ou échange n'importe quel node.

### Ce qui est accepté mais attend un autre jalon

Une definition peut déjà écrire `structural_links`, `on_detach`, `repair_rule`, `detach_threshold`, `structural_capacity`, `repair_item` et les drapeaux `detachable`, `critical`,
`structural`, `internal`, `repairable`, `spawns_debris` (M7), `particles` (M8) ou `wear` (M9). Rien ne les exécute encore : le chargement les nomme, une ligne par jalon.

### Ce que l'étape fait aux paramètres

```json
"damage": { "parameters": { "engine_block": { "max_power": { "DAMAGED": 0.8, "HEAVY": 0.4, "DESTROYED": 0.0 } } } }
```

Pour chaque paramètre, on prend par part le facteur de la plus haute étape déclarée que la part a atteinte ; le produit sur les parts donne le facteur du paramètre. Le
moteur ajoute la cause `axion:damage` (`base × (produit − 1)`), que `parameters()` et l'API listent comme les autres.

### Ce que l'assembly fait aux entités et à ses occupants

```json
"damage": {
  "entities":  { "hurt": true, "push": false, "multiplier": 0.5 },
  "occupants": { "multiplier": 1.0, "threshold_speed": 6.0 }
}
```

`entities` règle ce que l'assembly fait aux entités qu'elle heurte ; ce qu'on n'y écrit pas suit `physics.entity_damage` et `physics.entity_push`. `occupants` est
**absent par défaut** : ceux qu'elle porte ne souffrent que si la definition le dit. Au-dessus de `threshold_speed` (m/s, vitesse relative d'un impact), chaque occupant
vivant subit la courbe de chute de cette vitesse, multipliée par `multiplier`.

Au schéma 22, une **part** peut avoir ses propres règles, sous les mêmes noms :

```json
"parts": [
  { "name": "pare_buffle", "root_node": "pare_buffle", "damage": { "entities":  { "hurt": true, "multiplier": 3.0 } } },
  { "name": "matelas",     "root_node": "matelas",     "damage": { "entities":  { "hurt": false, "push": true } } },
  { "name": "portiere",    "root_node": "portiere",    "damage": { "occupants": { "multiplier": 2.0 } } }
]
```

Ce que la part écrit **remplace** la règle de l'assembly pour ses propres contacts ; ce qu'elle n'écrit pas la suit. `entities` vaut quand cette part touche une entité,
`occupants` quand cette part est frappée. Si plusieurs parts touchent la même entité au même tick, elle est poussée par toutes celles qui poussent et blessée une fois,
par celle qui blesse le plus. Un collider qui n'est sous aucune part compte pour la première, comme pour les dégâts ; une part sans `root_node` ne peut pas avoir de règle.

### Les coups de Minecraft

Tout ce qui appelle `hurt` sur une assembly — épée, flèche, explosion, feu, lave — devient un impact. Le **type de dégâts** décide du profil, dans
`data/<espace>/axion/damage_sources/<nom>.json`, que le mod enregistre :

```json
{ "schema": 1, "type": "minecraft:arrow", "energy_per_damage_point": 60.0, "origin": "projectile",
  "flags": ["sharp"], "sample_mode": "direct_entity" }
```

`sample_mode` dit d'où vient le point : `center` (le centre), `direct_entity` (la position de l'entité directe, un projectile), `attacker_aim` (le regard de
l'attaquant), `explosion` (le moteur échantillonne l'enveloppe depuis le centre de l'explosion, que Minecraft annonce par `ExplosionEvent` ; la portée se retrouve des dégâts infligés, de la distance et de l'exposition de l'assembly). Un type de dégâts sans fichier donne un impact contondant de
`damage.default_energy_per_point` joules par point, au centre de masse, et un avertissement une seule fois.

Un bloc qui blesse ce qui le touche (un feu, un cactus) agit sur la pièce dont il touche le collider, à chaque tick, s'il est dans l'étiquette de blocs
`axion:harms_assemblies`. Un datapack ou un mod y ajoute les siens par `data/axion/tags/blocks/harms_assemblies.json` ; le bloc doit infliger ses dégâts à toute entité
(`entityInside`), et non aux seuls êtres vivants comme le feu de camp.

Le serveur et le client doivent avoir les mêmes fichiers : leur
empreinte est dans le handshake, et un client qui diffère est refusé en le disant.

### Le budget

Au plus `damage.max_assemblies_per_tick` assemblies sont traitées par tick, **à tour de rôle** ; ce que le temps ne permet pas reste en file (`damage.pending_queue_max`)
et passe au tick suivant, dans l'ordre. Rien n'est perdu : au-delà de la file, un impact entrant se fond dans le plus fort de la sienne (`axion.damage.forced_merges`).

## Le dommage, côté mod

Le moteur donne les moyens ; la règle de jeu — ce qu'une arme vaut, qui peut réparer, ce que cela coûte — reste au mod ([ADR-243](../decisions/ADR-243.md)).
`AxionApi.damage()` rend un `DamageService`, et un mod enregistre un `DamageListener` par `ContentRegistrar#registerDamageListener`.

### Appliquer un impact et lire ce qu'il a fait

```java
ImpactSpec impact = ImpactSpec.builder()
        .point(hit).normal(normal).energy(1800f).flags(ImpactFlag.SHARP).author(tireur).build();
AxionApi.get().damage().apply(assembly, impact).whenDone(out -> {
    // out.status(), out.energyIn(), out.energyAbsorbed(), out.energyRemaining(), out.through(), out.exitPoint(), out.parts()
});
```

Le ticket est résolu **à la fin du tick** où l'impact est parti. Son `DamageOutcome` donne le statut (`APPLIED`, `CANCELLED` par un écouteur,
`MISSED` si aucune part n'a été touchée, `LOST` si l'assembly a disparu ou le dommage est coupé), l'énergie entrée, absorbée et restante,
**si le coup a traversé** (au moins une part détruite) avec son **point de sortie** (le rayon du coup, prolongé, ressort de la boîte
englobante de l'assembly), chaque part touchée (étape avant et après, santé, énergie absorbée) et l'**auteur**. Plusieurs coups du même
auteur sur la même assembly dans le même tick partagent leurs parts, et le résultat le dit (`merged`).

Le point, la normale et l'énergie sont exigés. L'aire (`area`), la masse (`effectiveMass`) et l'origine (`source`) se disent si tu les connais ; sans
aire, le moteur la déduit du creux. `/axion damage <cible> hit <énergie> [<point>]` fait la même chose à la console, pour essayer.

Chaque impact porte un **auteur** (`ImpactSpec.Builder#author`) : le rapport, le journal et les écouteurs le reçoivent. Sans auteur, le coup n'en a pas.

### Refuser ou réduire

Un `DamageListener` a deux voies, parce que le dommage a deux entrées :

- les impacts qui entrent **par Java** (un coup de Minecraft sur l'assembly, ou `DamageService#apply`) passent un à un par `impact(DamageEvent)` :
  `event.scale(0,5)` réduit, `event.cancel()` refuse. On ne peut qu'alléger : un facteur au-delà de 1, négatif ou non fini est ignoré, les réductions
  se composent par produit, un refus est définitif. Il n'y a pas d'état « invulnérable » dans le moteur : un mod qui protège une assembly le fait par ce jugement.
- les chocs **physiques** (contacts, chutes, écrasements) se résolvent dans le natif, sans passage par Java : l'écouteur dit `judgesPhysicalImpacts()` et rend
  `physicalFactor(assembly)`, un facteur de 0 à 1 que le natif applique à l'énergie de chaque choc de l'assembly **pour ce tick** (il est reposé à chaque tick).

Une exception d'un écouteur est journalisée en nommant le mod et ne refuse rien ; `content.listener_strikes` exceptions de suite le désactivent (`E-1012`).

### La santé des parts, la réparation

`parts(assembly)` rend la santé et l'étape de chaque part qui en a une ; `setPartHealth(assembly, part, 0..1)` la pose (les étapes et leurs actions suivent comme après
un impact) ; `repair(assembly)` rend toute leur santé aux parts. Ce qu'une réparation coûte n'est **pas** dans le moteur : le mod fait payer à sa façon, puis appelle.
`/axion repair <cible> [<pièce>]` est la même chose en commande, sans coût.

### Lire et redresser la tôle

La santé et la forme sont deux choses : une pièce soignée reste cabossée tant que personne ne la redresse. `assembly.deformation()` rend la tôle telle qu'elle est à cet instant :

```java
DeformationView tole = assembly.deformation();
if (tole.maxDisplacement("capot") > 0.05f) {      // plus de 5 cm
    tole.restore("capot", 0.1f);                  // un coup de marteau : un dixième de ce qui reste
}
for (RegionView region : tole.regions()) {        // une grande pièce en a plusieurs : coque.t0, coque.t1…
    log(region.part() + " : " + region.maxDisplacement() + " m, " + region.tornCells() + " cellules déchirées");
}
```

- La vue est un **instantané** : ses mesures ne bougent plus. Reprends-en une pour voir la suite, y compris après `restore`.
- `restore(part, 1f)` efface la bosse, `restore(1f)` toutes. Au serveur seulement ; les joueurs la voient au même moment. Ce que cela coûte est l'affaire de ton mod.
- Chez un client, la vue lit le champ qu'il a reçu et montre ; elle est vide avant.
- `sampleField(region)` copie le déplacement de chaque nœud, en mètres : pour un outil, pas pour chaque tick.
- Une part que l'assembly n'a pas est une erreur, dont le message cite celles qu'elle a. Une part sans tôle rend 0.

`/axion deform <cible> show` liste les régions cabossées, `reset` les redresse toutes.

### Apprendre qu'une pièce s'abîme

`DamageListener#stageChanged(assembly, record)` dit chaque part qui change d'étape, abîmée ou réparée, quelle que soit l'énergie. `DamageListener#deformed(assembly)` dit, une fois par tick au plus, que des chocs ont
déformé une tôle ; `assembly.deformation()` dit où.

### Le journal des gros dégâts

Un dommage d'au moins `damage.log_threshold_energy` (100 000 J par défaut, une valeur de conception) en une part et un tick entre au journal (`damage.log_size` lignes, 256 par défaut,
du plus récent au plus ancien), dans le journal du serveur, et reçoit `DamageListener#heavyDamage(DamageRecord)` — avec l'auteur. `DamageService#recent(n)` et
`/axion damage log [n]` le relisent.

### Trois multiplicateurs par dimension

`damage.deform_multiplier` (les bosses), `damage.health_multiplier` (la santé des parts) et `damage.tear_multiplier` (l'arrachement, l'énergie de structure que M7 lira) multiplient
ce que la dimension **subit** : 1 ne change rien, 0 supprime l'effet, 2 le double, jusqu'à 16. Le natif les applique avant que l'impact parte au champ et au réseau : les clients rejouent ce que
le serveur a appliqué. Une dimension les surcharge, clé par clé, dans `axion-server-overrides.toml` :

```toml
[dimensions."minecraft:the_nether".damage]
deform = 0.5
tear = 0
```

### Le transfert à travers une attache

Une attache dont le socket déclare `"transfer": { "damage": 0.4 }` laisse passer 40 % de l'énergie que l'assembly encaisse vers l'assembly de l'autre bout (T-895). Le transfert est
en largeur, **chaque assembly ne reçoit qu'une fois** (une boucle d'attaches ne fait pas tourner l'énergie), il s'arrête à `attachment.max_chain` attaches, laisse tomber ce qui est sous
`damage.min_impact_energy`, et garde l'auteur. Les écouteurs jugent l'énergie transférée comme un impact de Java.

### `sweep` et `overlap`

`PhysicsService#overlap(level, box, excluded)` rend les `BoxHit` des assemblies qu'une boîte pénètre (corps, collider, profondeur, plus courte sortie) ;
`PhysicsService#sweep(level, box, motion, excluded)` rend le premier contact d'une boîte qu'on déplace (fraction du trajet, normale). Au serveur, ils lisent la collision
**telle que la déformation l'a refaite** ; un client juge contre la definition là où il la dessine.

### La simulation en pause, pas à pas

`/axion sim pause`, `resume`, `step <n>` (n pas natifs, un par tick, puis pause), `budget <ns>` (le budget que le journal de simulation et les paliers jugent ; le natif garde
celui de la configuration) et `status`. Rien d'autre ne s'arrête : le serveur, les entités et les joueurs continuent.

### Qui peut lancer les commandes

Par défaut, les opérateurs (niveau 2 de Forge). Un mod de rangs ou de permissions se branche par `ContentRegistrar#registerCommandAuthorizer(CommandAuthorizer)` : le premier avis
(`Optional<Boolean>`) l'emporte, sans avis Forge décide. AXION ne dépend d'aucun mod de rangs.
## La sauvegarde : un véhicule cabossé le reste

Un monde sauvegardé garde, pour chaque assembly, **le champ de déformation de chaque région, la santé, l'étape et l'énergie encaissée de chaque part**
([schéma de persistance 10](../schema/persistence-10.md), [ADR-241](../decisions/ADR-241.md)). Rechargé, le véhicule est tel qu'il était : cabossé, ses pièces à
l'étape qu'elles avaient, ses sièges condamnés toujours condamnés. Rien n'est rejoué : les actions d'étape ne se déclenchent pas deux fois.

- **Par nom, pas par rang.** Le champ se range par nom de région, l'état de dommage par nom de part. Une definition qui réordonne, ajoute ou retire des
  régions ou des parts garde ce qui reste. Une part ou une région **renommée** garde son état si la definition le déclare dans `migrations` (`rename.parts`,
  `rename.regions`, schéma 20).
- **Rien ne se perd en silence.** Une région que la definition n'a plus est laissée de côté et dite ; une résolution ou un pas de quantification changés
  **ré-échantillonnent le champ une seule fois**, et la relecture le dit (`E-7013`, métriques `axion.deform.restore_*`). Le moteur **n'écrit jamais un champ à
  une résolution plus basse** pour tenir une limite.
- **L'énergie encaissée se garde en entier**, au-delà de 65 504 J.
- **Un choc encore en file** au moment d'écrire est réparti d'abord : il est dans la sauvegarde.
- **Un véhicule qu'on laisse derrière soi** garde son dernier état : quand son tronçon se décharge, ce qui s'écrit est la tôle et la santé de cet instant, pas celles de la sauvegarde automatique d'avant.
- **La taille** d'une assembly est plafonnée par `persistence.max_bytes_per_assembly` (512 Kio par défaut, `0` : sans plafond). Au-delà, l'écriture se fait **en
  entier** et le dit une fois (`E-1750`) : rien n'est tronqué.
- **Le poseur** d'un véhicule (le joueur qui l'a posé, par l'objet ou `/axion spawn`) est enregistré. Le poseur seulement : ni clé, ni propriété. Un mod le lit au serveur par `assembly.placer()`.
- **Le journal de secours** vit dans le dossier du monde, `<monde>/axion/journal`, et suit le monde : restaurer une sauvegarde plus ancienne rend le journal d'alors, et
  ne ressuscite aucun véhicule posé depuis. Un ancien journal sous `<gameDir>/axion/world/` n'est plus lu : copiez son contenu dans le nouveau dossier, ou supprimez-le.

### Faire naître une épave

Une definition au **schéma 20** peut déclarer un **état de départ** : la santé de certaines parts, et des impacts qu'elle a déjà reçus.

```json
"initial_state": {
  "parts": { "caisse": 0.6 },
  "impacts": [
    { "point": [0.0, 1.0, 0.0], "normal": [0.0, 1.0, 0.0], "energy": 300000.0 }
  ]
}
```

- `parts` : la fraction de santé de départ de chaque part nommée, de 0 à 1 ; une part inconnue est refusée en la nommant.
- `impacts` : 64 au plus, **point et normale dans le repère de l'assembly**, énergie en joules (10⁹ au plus). Ils passent par le même chemin qu'un coup :
  le moteur les répartit aux parts, au champ de déformation et à l'usure. L'épave **montre son champ dès la première page**.
- L'état de départ est donné **une seule fois**, à la naissance de l'assembly. Une sauvegarde porte déjà ce qu'il a produit : il n'est jamais rejoué.

## Ce qui est monté sur la tôle la suit

Une tôle enfoncée emporte ce qu'on y a monté : un siège, une vue, un feu, un capteur, un socket, une roue, un propulseur, une surface portante. Le moteur n'a
qu'un seul mécanisme, que la definition règle ([ADR-242](../decisions/ADR-242.md), CAP-124).

- **Le décalage** d'un node est le déplacement **plastique** que sa tôle a gardé à son point de repos, en position seule : le rebond élastique n'emporte rien, et la
  rotation du node reste la sienne. Le siège d'un conducteur dont le tableau de bord est enfoncé est donc plus près du volant, et sa vue avec lui. Une part qui n'est
  pas déformable ne bouge pas ; elle ne coûte rien.
- **Ce qui change la conduite se déclare**, au schéma 21, sous `deformation.follow` :

```json
"deformation": { "follow": {
  "enabled": true,
  "nodes": ["antenne"],
  "wheels": true, "thrusters": true, "surfaces": true,
  "drag": { "gain": 1.5, "max": 1.0 }
} }
```

  `enabled` (défaut vrai) coupe tout s'il est faux. Les sockets, sièges, vues, capteurs, roues, propulseurs, surfaces portantes et enveloppes suivent sans être
  nommés ; `nodes` en ajoute (256 au plus). `wheels`, `thrusters` et `surfaces` (défaut vrai) disent si le décalage change la conduite : l'ancrage d'une roue et son rayon,
  le point de poussée d'un propulseur, le point d'une surface portante. `drag` fait monter `Cd·A` de `gain` (au plus 5) par mètre de déplacement plastique moyen,
  la hausse étant bornée par `max` (défaut 1, au plus 4) ; sans `gain` positif, la traînée ne change pas. **Ces gains sont des valeurs de conception, non mesurées.**
- **Une roue se grippe** (`JAMMED`, bit 1 des drapeaux de son rapport) quand son ancrage a bougé de plus de `vehicle.max_suspension_misalignment` (0,15 m) ou quand
  sa région est rompue : elle ne tourne plus. Elle ne se détache pas : détacher, rompre une liaison et semer des débris sont des actions d'étape que le schéma 19 refuse
  encore (M7).
- **La tôle creuse.** L'acier plein ne se laisse pas marquer par une roue (pression d'indentation 7,5e8 Pa contre 2,5e5 Pa sous une roue de 5 kN sur 0,02 m²). Pour une carrosserie,
  déclarez la part en `axion:sheet_metal` (voir [Matériaux](MATERIALS.md)) : elle cède sous des pressions bien plus basses, **des valeurs de conception**.
- **Un socket dont la part porteuse est perdue** (détruite, ou une de ses régions rompue) est invalide, et ses attaches sont libérées avec la cause `carrier_lost`
  ([Attaches](addons/attaches.fr.md)). Son `misalignment()` dit de combien la tôle l'a déplacé ; une attache dont l'écart dépasse la tolérance de sa liaison se libère « misaligned ».
- **Une porte qui suit son animation** : au schéma 21, `drives_joint` fait de la pose animée la cible du moteur du joint (un servo de position, avec un `max_force`). La
  physique reprend la main quand l'animation finit ; une porte dont la charnière est enfoncée n'atteint pas sa cible, et on le voit.

Tous les joueurs le voient, conducteur ou non : chaque client relit ce que sa copie du champ emporte. Une roue grippée et un socket perdu le restent après une sauvegarde, jusqu'à la réparation.
Limite : le repère physique d'une attache ne suit pas la bosse, seul son test d'écart la voit. `/axion metrics` donne `axion.follow.*` : nodes changés, ruptures, roues grippées, assemblies, durée.

## Hypothèses et limites

Le modèle est une approximation temps réel (R-1155), ni un contact de Hertz, ni un calcul par éléments finis : la matière s'écoule à
pression constante sous une sphère, l'empreinte est une calotte peu profonde (au plus la moitié du rayon), et la vitesse de déformation
ne compte pas. Le détail est dans [ADR-235](../decisions/ADR-235.md).

- Les trois valeurs de conversion (`damage.energy_per_health_point`, `damage.default_energy_per_point`, les `energy_per_damage_point` du fichier d'exemple) sont des
  **valeurs de conception, à régler à l'œil** : aucune n'est mesurée.
- La santé et les étapes des parts se sauvegardent et voyagent jusqu'aux clients ([Réseau](NETWORKING.md)).
- Le champ d'une épave au repos ne compte plus pour `budgets.max_deformed_assemblies`. Il garde sa mémoire tant que la place ne manque pas ; quand elle manque, il se compresse sans perte et se réveille au premier regard.
- Une zone qui ne désigne qu'une région se résout contre les régions de l'asset ; si l'asset n'a pas cette région, la definition est refusée en la nommant.
- `DETACHED` n'est encore atteint par rien : une pièce ne se détache qu'à partir de M7.
- Le facteur d'un écouteur sur les chocs physiques réduit ce que le dommage et le champ reçoivent ; il ne réduit **ni** le rapport d'impact de C-41 (que les mods lisent par les
  événements) **ni** ce que l'assembly fait aux entités et aux occupants (CAP-21), qui se règlent par la definition.
- Le transfert d'une attache n'est pas rejoué sur les clients : c'est du dommage, serveur seul.
- `/axion deform <cible> reset` efface le champ de déformation côté natif ; ce qu'un client en voit après n'a **pas** été vérifié en jeu.

Les clés `damage.*` sont dans la [configuration](CONFIGURATION.md). `/axion metrics` donne les compteurs `axion.impact.*` : impacts,
énergie en joules, fusionnés, rejetés, énergies coupées à `damage.max_impact_energy`, enfoncements bornés ; et `axion.damage.*` : impacts répartis,
reportés, fondus de force, propagés, arrondis refusés, impacts sans région, changements d'étape.

# Physique

Ce que fait la physique d'AXION ENGINE aujourd'hui (le socle de M3, les joints de M4, puis l'eau, l'air et le monde
des véhicules de M5 et M5b), et comment un pack la pilote. La référence normative reste le cahier des charges (PARTIE 10, fiches 5.23 à
5.32) ; les choix d'implémentation sont dans les ADR cités. Les options se règlent dans
`axion-common.toml` : voir [CONFIGURATION.md](CONFIGURATION.md), sections `[sim]`, `[physics]`,
`[world]` et `[budgets]`.

## Le modèle

- **Moteur** : [`rapier3d`](https://rapier.rs) (ADR-002), dans le crate `ax-physics`. Ses types
  ne sortent pas du crate (R-1753). La rustdoc du crate donne la carte de ses modules.
- **Autorité serveur.** La simulation tourne sur le serveur ; le client reçoit les états et les
  interpole, sans jamais intégrer lui-même (INV-02).
- **Une ou plusieurs grappes par dimension** (R-610, ADR-207) : chaque grappe est un monde physique
  qui réunit ce qui peut interagir, créé au premier besoin, détruit quand il n'a plus ni assembly ni
  joueur. Les positions monde sont en double précision ; chaque grappe simule en simple précision
  autour de sa propre origine flottante (R-462), voir « Loin de l'origine ».
- **Pas fixe** `sim.fixed_dt` (1/60 s par défaut), au plus `sim.max_substeps` sous-pas par tick.
  Un retard au-delà est abandonné, jamais rattrapé : pas de spirale (R-990).
- **Reproductible** sur une même machine et un même binaire (R-1020), pas d'une machine à
  l'autre (ADR-005). La chaîne de dommage bit-exacte est un autre sujet (C-16, M6).

## Le monde de Minecraft

Les blocs autour de chaque assembly deviennent des **tuiles de collision** par section de 16³
(C-38) : des boîtes regroupées, ou un champ de hauteur pour un terrain régulier, au plus
`world.tiles_per_tick` tuiles extraites par tick dans un rayon de `world.tile_radius` tuiles. Ce
budget ne rationne que le voisinage lointain, les invalidations et les créations qui attendent leur sol :
ce qu'occupe un corps **en mouvement** (sa section et celles que son emprise touchera d'ici deux ticks)
se bâtit au tick où il en a besoin, sans quoi dix avions de front roulaient sur un sol absent. Le coût
croît donc avec le nombre de corps rapides, comme leur pas (ADR-197, précision du 2026-12-30).
Frottement et rebond viennent du matériau physique de chaque bloc (ADR-180), que résolvent les
mappages `axion/block_materials/` des mods — par bloc, puis par étiquette, puis le défaut
(§11.4, ADR-145) ; les matériaux et leur format sont décrits dans [MATERIALS.md](MATERIALS.md).
Les blocs de fluide deviennent des volumes de fluide, chacun à la densité de son fluide : un
corps qui y entre flotte, est freiné et s'amortit (voir « L'eau » ci-dessous).

Une tuile ne charge **jamais** de chunk : la section dont le chunk n'est pas là — non chargé, ou demandé mais pas
encore généré — est **pleine et solide** (R-640), rebâtie dès que le chunk arrive. Un véhicule qu'un joueur pilote fait
charger à l'avance les chunks de sa course (R-646, ADR-212) : le serveur prolonge sa trajectoire — virage compris — sur
`world.trajectory.horizon_s` secondes — le long de sa voie, s'il roule sur des rails de Minecraft ou d'un mod (ADR-218) — et demande le couloir de son ensemble attaché, les plus proches d'abord, sans que
ces chunks fassent tourner leurs entités ni leurs blocs. Les bornes `world.trajectory.chunks_per_vehicle`,
`chunks_per_dimension`, `requests_per_tick` et `pending_per_dimension` (`axion-server.toml`) laissent toujours les plus
lointaines — la dernière borne les chunks demandés pas encore là, car Minecraft génère au même rang tout ce qui est
demandé, et une longue file retarde le plus proche ; `0` à l'une d'elles coupe le chargement, et une simulation
dégradée le réduit sans le couper. Siège quitté, plus rien n'est demandé,
et les demandes expirent seules en deux secondes. Les métriques `axion.world.trajectory.*` disent ce qui est tenu,
arrivé, laissé vide et en retard ; `/axion info <assembly>` dit l'horizon, le palier et les colonnes de l'assembly, et
l'overlay `trajectory` (`/axion debug trajectory on`, en partie solo) trace le couloir : vert prêt, orange demandé,
bleu laissé vide.

**Le véhicule qui devance le terrain** (R-648) ne heurte pas la section pleine : quand son emprise l'atteindrait d'ici
deux ticks, ses vitesses sont mises à zéro, son ensemble avec lui, sans choc ni dégât ; son conducteur lit « Le terrain
devant n'est pas encore chargé », et la métrique `axion.world.trajectory.unready_stops` le compte. Le client qui
prédit le véhicule ne sait pas ce que le serveur a prêt : l'arrêt lui arrive comme une correction.

**Le véhicule que Minecraft ne suit pas** (R-649). Un chunk complet dont les voisins ne le sont pas ne fait pas tourner ses
entités : le véhicule y avance, et AXION y pose lui-même ses passagers. Un chunk pas complet, ou dont les entités ne sont pas
chargées, ne suit pas d'entité du tout : un véhicule piloté est tenu juste avant, puis reprend ses vitesses quand le chunk est
prêt, ou repart à la pédale si R-648 l'arrêtait. Voir [FLIGHT.md](FLIGHT.md).

**Un engin sans pilote** — véhicule autonome, missile — fait charger sa trajectoire si son mod le demande
(`Assembly.requestTrajectoryLoading(ticks)`, voir [API.md](API.md)), sous les mêmes bornes, et reste simulé loin de tout
joueur tant que la demande court ; l'administrateur le
refuse aux mods avec `world.trajectory.allow_api = false`. La génération des chunks est commune à toute la dimension : l'engin
attend (R-649) quand elle ne suit pas. Un engin conduit à 100 m/s ou moins ne lui prend que les chunks de son couloir, pas leurs
voisins ; plusieurs engins conduits plus vite sur un terrain jamais généré peuvent encore le retarder.

**Le vol sans terrain** (R-647, ADR-212 D6). Une section non chargée est **vide**, pas pleine, dans trois cas :

1. hors de la hauteur de construction de la dimension (au-dessus de 319 ou sous -64 dans l'Overworld) ;
2. dans une dimension **déclarée sans terrain** — une dimension du vide, une dimension spatiale —, par
   `terrain = "none"` dans `[dimensions."<ns>:<chemin>"]` d'`axion-server-overrides.toml`, par
   `PhysicsService.setDimensionTerrain`, ou par `"terrain": "none"` dans `axion/dimensions/<chemin>.json` au schéma 3
   (`{"schema": 3, "terrain": "none"}`), dans cet ordre de priorité ; `/axion dimension` dit le terrain et sa source ;
3. au serveur, **au-dessus du sol estimé** de sa colonne plus `world.terrain.ground_margin` blocs (96 par défaut) : le
   générateur de la dimension estime la hauteur du sol sans rien générer (`world.terrain.ground_estimate`, vrai par
   défaut). Un générateur de mod qui ne sait pas l'estimer perd ce cas pour sa dimension, dit au journal.

Un engin qui vole assez haut ne bute donc sur rien. Sans joueur à bord, il ne fait rien charger ni générer à AXION, et
à la descente, dès que son couloir passe sous la marge, les chunks d'arrivée se demandent, les plus proches d'abord.
Avec un joueur à bord, Minecraft charge et génère de toute façon sa distance d'affichage à toute altitude, ce qu'AXION
ne retient pas : le couloir se demande alors quand même, pour que ces chunks soient prêts à son arrivée — sans lui, la
mesure a montré le véhicule ralenti par la génération de Minecraft (voir [FLIGHT.md](FLIGHT.md)). Autre limite : une
construction plus haute que le sol estimé plus la marge, dans un chunk que rien n'a chargé, n'est pas vue — montez la
marge sur un serveur aux tours hautes. Le client applique les mêmes cas à sa prédiction ; il n'a pas
le générateur, et estime le sol d'un chunk qui manque par ses voisins déjà reçus, avec les
valeurs par défaut de ces deux réglages (96 blocs) : ceux du serveur ne lui sont pas envoyés. Un
avion rapide ne bute donc pas sur un chunk en retard ; près du sol, la prédiction se coupe le temps qu'il arrive.

Un corps ne naît que sur un sol **bâti et à jour** (R-644, ADR-197) : tant que la tuile de sa section, ou d'une
section qu'il occupe, attend dans la file — cent assemblies posées d'un coup, un sol qui vient de changer —, sa
création attend son tour. La jauge `axion.world.tiles_pending` dit la longueur de cette file. Un engin garé à cheval sur
deux chunks attend de même que le second soit là : il ne naît jamais dans le mur posé à la place d'un chunk qui manque.

Deux tuiles voisines, ou deux colliders d'une même tuile (deux matériaux côte à côte), se touchent par une face que le
sol cache. Ce n'est pas une surface : un corps posé, roulant ou glissant sur la jointure ne reçoit que le contact du
dessus, jamais un contact de côté sur la face cachée, quel que soit l'ordre d'arrivée des tuiles (R-645, ADR-202). La
détection continue suit la même règle : à grande vitesse, un corps posé au sol ne perd aucune part de pas en passant d'une
tuile à la suivante ; un vrai mur au ras d'une section l'arrête toujours. Les colliders d'un même corps suivent cette
règle aussi : posés bout à bout, ou à moins de six centimètres l'un de l'autre, ils se longent comme un seul, et une glissière
en tronçons n'accroche pas. Une fente plus large, une marche, un collider mince posé devant un autre arrêtent toujours. Un
corps à cheval sur deux tuiles touche les deux, et le solveur résout ces deux contacts dans l'ordre de leurs paires :
d'un ordre de pose à l'autre, sa pose finale peut différer de moins d'un millimètre.

Une assembly dont le chunk cesse d'être suivi sans être déchargé — caché puis rendu par Minecraft — perd son corps
natif, mais pas son état : le corps suivant repart de ses poses, de ses vitesses et de ses joints, endormi comme à un
chargement (ADR-153, précision du 2026-12-08).

Les **entités vanilla** proches d'une assembly — celles que Minecraft tient pour solides ou
poussables, vivantes et non spectatrices, joueurs compris — y sont représentées par des proxies
(capsule pour un être vivant, boîte sinon), recalculés à chaque tick (R-614, ADR-123). Un choc contre
une assembly pousse l'entité, joueurs exceptés (`physics.entity_push`), et blesse une entité vivante
comme une chute de même vitesse (`physics.entity_damage`). Une entité que le véhicule emporte — un joueur debout sur le toit —
n'est pas un obstacle : même à grande vitesse, elle ne lui prend aucune part de pas (ADR-202 D5).

**Ce que pèse une entité** (ADR-210) : l'assembly n'est déviée qu'à proportion des masses.

| Entité | Masse pour la physique |
|---|---|
| joueur | `physics.player_proxy_mass` (80 kg) |
| être vivant poussable | volume de sa boîte × `physics.entity_density` (125 kg/m³) : un cochon 91 kg, une vache 142, un cheval 390, un golem de fer 661 ; de 1 à 6000 kg |
| bateau, wagonnet, entité que le jeu tient pour solide (shulker) | un mur |
| boss, et tout type du tag `axion:immovable` | un mur |
| mob à la fois sans IA et sans gravité (`{NoAI:1b,NoGravity:1b}`) | un mur : la statue d'un créateur |

Poussé, un être vivant garde son élan jusqu'à ce que le frottement du sol l'arrête (il glisse loin sur la glace) ; un
mob sans IA est déplacé par le moteur lui-même, puis reste immobile. Ce frottement vaut aussi à l'arrêt : un véhicule à
faible traction heurte un cheval et l'envoie plus loin, mais ne le déplace pas en poussant depuis l'arrêt. Un pack ajoute des types qui restent des murs par `data/axion/tags/entity_types/immovable.json`
(`"replace": false`). `physics.entity_density = 0`, ou `physics.entity_push = false`, font de nouveau de tout être vivant
un mur. Un animal coincé contre un bloc n'arrête pas un véhicule lourd : celui-ci le traverse en le blessant.

## Le bloc `physics` d'une definition

```json
"physics": {
  "mass": 1650.0,
  "center_of_mass": [0, 0.45, -0.1],
  "linear_damping": 0.05,
  "angular_damping": 0.3,
  "ccd": true,
  "collision_group": "assembly",
  "collides_with": ["world", "assembly", "entity_proxy", "debris"]
}
```

| Champ | Sans déclaration | Effet |
|---|---|---|
| `mass` | calculée : densité × volume de chaque collider | masse du corps, en kg (0,001 à 10⁶) ; l'inertie suit, à la même répartition |
| `center_of_mass` | calculé depuis les colliders | centre de masse en repère du modèle ; l'inertie y est transportée. Il ne change pas la masse : celle de `mass` s'applique avec lui, répartie entre les corps de l'assembly |
| `linear_damping`, `angular_damping` | ceux de `rapier` | amortissements, positifs ou nuls |
| `gravity_scale` | 1 | échelle du poids, de −10 à 10 (schéma 18) ; `bodies[].gravity_scale` la fixe à un corps. La poussée d'un fluide n'en dépend pas : un corps à 0 flotte encore, et ne coule plus |
| `ccd` | automatique (voir plus bas) | détection continue toujours active |
| `collision_group` | `assembly` | groupe dont le corps est membre |
| `collides_with` | le masque par défaut du groupe, sinon tous | groupes que le corps heurte ; `[]` n'en heurte aucun |

La description du corps traverse la frontière avec sa création (DM-08, ADR-130). Deux corps
n'interagissent que si chacun est membre d'un groupe que l'autre heurte. Les huit groupes
réservés — `world`, `assembly`, `part`, `debris`, `entity_proxy`, `sensor`, `particle`, `debug`
— ont les bits 0 à 7 ; les tuiles du monde sont membres de `world` et ne filtrent rien, les
proxies d'entités membres d'`entity_proxy` et ne heurtent qu'`assembly`.

Un pack déclare ses propres groupes, un par fichier (registre `axion:collision_group`, ADR-132
A1) : `axion/collision_groups/<chemin>.json`, dans le dossier qu'un mod enregistre, déclare `<modId>:<chemin>`, et son seul
champ, `collides_with`, facultatif, est le masque par défaut du groupe — celui que prend une
definition qui le nomme sans `collides_with`. Les groupes tiers, triés par identifiant, ont les
bits 8 à 31, 24 au plus ; au-delà, ou s'il nomme un groupe inconnu, un groupe est refusé et
nommé au journal. Les groupes se chargent avant les definitions : une definition qui nomme un
groupe inconnu est refusée, avec son chemin. Un corps garde le filtre posé à sa création ; un
rechargement qui change le registre le dit au journal.

Les formes des colliders d'un corps dynamique sont des primitives, des enveloppes convexes de 4
à 256 points ou des composés d'au plus 64 formes ; jamais un maillage concave (INV-13).

## Corps et joints

Au schéma 2 (`"schema": 2`, format complet dans
[`docs/schema/definition-2.json`](../schema/definition-2.json)), une definition peut découper son
assembly en plusieurs corps reliés par des joints (C-34, [ADR-151](../decisions/ADR-151.md)). La
porte d'essai, que [`tools/assets/joints_essai.py`](../../tools/assets/joints_essai.py) génère avec un
pendule, une chaîne et une grille, en donne un exemple :

```json
"kind": "static",
"bodies": [{ "name": "montant", "root_node": "montant" }],
"joints": [{
  "name": "gond", "type": "revolute", "a": "montant", "b_node": "battant",
  "anchor": [-0.5, 0.0, 0.0], "axis": [0, 1, 0], "limits": [0.0, 1.6],
  "motor": { "target": 1.2, "stiffness": 4000, "damping": 400, "max_force": 5000 },
  "jam": { "curve": [[0.5, 0.0]], "friction": 50 }
}]
```

### Les corps

Chaque entrée de `bodies[]` crée un corps au node `root_node` de l'asset ; le `b_node` d'un joint en
crée un à ce node s'il n'est pas déjà la racine d'un corps. Une assembly a au plus 64 corps ; sans
`bodies` ni `joints`, elle reste un corps unique.

- Le premier corps déclaré est le **corps racine** : sa pose est celle de l'entité, et il prend le
  `kind` de la definition — le montant de la porte est fixe. Les autres corps sont dynamiques.
- Un node appartient au corps dont il est la racine, sinon à celui de son plus proche ancêtre qui en
  est une, et à défaut au corps racine. Ses colliders et ses meshes suivent ce corps. Chaque corps porte
  au moins un collider.
- `physics.mass` reste la masse de l'assembly, répartie entre les corps selon la masse que leurs
  densités leur donnent. `bodies[].mass` fixe celle d'un corps, les autres se partageant le reste ; des
  masses déclarées qui atteignent celle de l'assembly la font refuser.
- Les corps d'une assembly ne se touchent pas entre eux, sauf `physics.self_collision: true` ; même
  alors, deux corps reliés par un joint ne se touchent que si ce joint déclare `collide: true`.
- L'assembly reste l'unité d'activité : rayon de simulation, plafond de corps actifs — qui compte
  chacun de ses corps — et garde-fous agissent sur tous ses corps à la fois.

### Les joints

`a` nomme un corps déclaré, `b_node` le node racine de l'autre. `anchor` est le point du joint dans le
repère de `b_node`, son origine par défaut ; `axis` est son axe dans ce même repère. Les deux repères
sont pris à la pose de repos de l'asset : le joint ne déplace rien à l'apparition. Unités : blocs
(mètres), radians, newtons, newtons-mètres, joules.

| `type` | Ce qu'il laisse libre | Ses réglages |
|---|---|---|
| `fixed` | rien : il soude | — |
| `revolute` | la rotation autour de `axis` | `axis` (obligatoire), `limits` en radians, `motor`, `friction`, `jam` |
| `prismatic` | la translation le long de `axis` | `axis` (obligatoire), `limits` en blocs, `motor`, `friction`, `jam` |
| `spherical` | les trois rotations autour de l'ancrage | `friction` |
| `generic` | ce que disent ses `axes` | `axes` (obligatoire), `friction` |
| `rope` | tout, ses deux ancrages à `max_length` au plus l'un de l'autre | `max_length` (obligatoire) |
| `spring` | tout, ses deux ancrages rappelés à `rest_length` l'un de l'autre | `rest_length` et `stiffness` (obligatoires), `damping` |

Tous les types acceptent `break` et `collide`.

- **`axes`** (`generic`) : six entrées dans le repère de `b_node` — x, y, z linéaires, puis x, y, z
  angulaires —, chacune `locked`, `free` ou `limited` avec ses `limits`.
- **`motor`** : `speed` seule fait un moteur en vitesse ; `target` avec `stiffness`, et `damping`, un
  servo en position ; les deux ensemble se refusent. `max_force` plafonne son effort. Avec `max_speed`, il se
  commande : voir [Moteurs commandés](#moteurs-commandés).
- **`friction`** : une friction interne, qui freine l'axe libre sans le bloquer ni gêner le moteur.
- **`break`** : seuils de rupture en `force`, `torque` et `energy` ; le premier franchi rompt le joint,
  qui émet `JOINT_BROKEN`.
- **`jam`**, le grippage, sur un joint qui déclare des `limits` : `curve` donne, selon le
  désalignement de l'ancrage en blocs (abscisses positives, strictement croissantes), la fraction de
  plage qui reste, de 1 à 0. La plage se resserre autour de la position du moment, et la friction
  monte vers `jam.friction`. Un désalignement remis à 0 rend les réglages d'origine. Le désalignement
  vient de l'action d'étape `jam_joint` d'une pièce abîmée (0,05 bloc, valeur de conception non mesurée ; voir [Les chocs
  et le dommage](DAMAGE.md)).
- Un réglage absent n'agit pas : pas de limite, pas de moteur, pas de friction, pas de seuil, pas de
  grippage.

### Moteurs commandés

Au `schema: 15` ([`docs/schema/definition-15.json`](../schema/definition-15.json),
[ADR-216](../decisions/ADR-216.md)), un moteur qui déclare `max_force` **et** `max_speed` se commande en jeu : un bras de
grue, un godet, une roue de fête foraine.

```json
{ "name": "bras", "type": "revolute", "a": "tourelle", "b_node": "bras", "axis": [1, 0, 0],
  "limits": [-0.5, 1.2],
  "motor": { "target": 0.0, "stiffness": 4000, "damping": 400, "max_force": 6000, "max_speed": 0.8,
             "command": { "target": { "source": "input.leve_bras", "scale": 0.85, "offset": 0.35 } } } }
```

- Le mode reste celui de la déclaration : `speed` commande une vitesse, `target` une position. La valeur déclarée est la
  consigne de départ, `0` admis. `|speed|` ne dépasse pas `max_speed`.
- `command` lie `target` (servo seul), `speed` ou `max_force` à une **source** : une variable (`var.<nom>`), une entrée
  d'axe `input.<nom>`, une source du moteur ou d'un addon. La grandeur vaut `source × scale + offset`, bornée à ce que
  la definition déclare : la cible dans les `limits` (sans elles, ]−π ; π] pour une rotation), la vitesse dans
  ±`max_speed` (de 0 à `max_speed` pour un servo), la force de 0 à `max_force`. Une grandeur sans source garde sa valeur.
  Une valeur illisible est ignorée, dite une fois au journal, et la consigne précédente tient.
- La cible d'un **servo** avance à la vitesse commandée (`max_speed` si rien ne la commande) : un saut de consigne ne
  donne pas un coup. Retenu, le servo reste du bon côté ; une rotation sans limites prend le plus court chemin.
- Un moteur en **vitesse** à `0` tient la position atteinte, sous sa force maximale : un bras chargé ne fuit pas.
- Une consigne qui change réveille l'assembly ; une vitesse non nulle ou une rampe en cours la tiennent éveillée, sauf là
  où l'activité l'a endormie. Un joint rompu ne se commande plus ; grippé, son grippage gagne.
- Dans un couplage, on commande le joint qui mène. Une variable lue comme consigne doit être répliquée.
- La rampe ou la position tenue se sauve avec l'assembly, par nom de joint.
- Les corps d'une **chaîne à moteur** (tout joint qui déclare un moteur, et ce qu'un couplage lui lie) tiennent au moins huit itérations de solveur, même si
  `physics.velocity_iterations` en demande moins : une roue lourde chargée de nacelles pendues s'arrête et s'endort, au lieu de trembler de quelques millièmes de radian par seconde
  à quatre itérations. Le surcoût ne porte que sur ces corps ; le palier 1 de la dégradation le retire.

**Par l'API.** Au serveur, `assembly.joints()` commande le même moteur, sans rien de plus dans la fiche :

```java
Joints joints = assembly.joints();
JointResult result = joints.drive("bras", JointCommand.target(0.6));    // APPLIED, ou le refus nommé
JointView bras = joints.view("bras").orElseThrow();                    // position, force, rompu, consigne
joints.release("bras");                                                 // rend le bras à sa source
```

Une commande porte une cible, une vitesse, une force maximale — une au moins — et remplace la précédente ; elle tient
jusqu'à `release`, et se sauve avec l'assembly, par le nom du joint. Hors des bornes, elle est **refusée**, jamais
tronquée. Le résultat dit pourquoi : joint inconnu, moteur sans `max_force` et `max_speed`, joint mené par un couplage,
joint rompu, cible sur un moteur en vitesse, valeur non finie, hors bornes.

**Par un contrôleur de véhicule**, pour le tick : `sortie.joint("bras", JointCommand.speed(0.5))`, et
`vue.joint("bras")` pour le lire ([contrôleurs](addons/regler.fr.md#6-un-controleur-de-vehicule)). Une valeur hors
bornes se borne ; un joint ou une grandeur que la fiche ne permet pas lève.

**Qui l'emporte**, grandeur par grandeur : le contrôleur, puis l'API, puis la source de la fiche, puis la valeur
déclarée.

**Réglages par instance.** `joint.<nom>.max_force` (N·m, ou N pour une coulisse) et `joint.<nom>.max_speed` (rad/s ou
m/s) sont des [paramètres](addons/regler.fr.md) : un vérin amélioré est un modificateur. La consigne s'y borne ; la
rampe d'un servo, et la vitesse d'un moteur déclaré sans `speed`, les suivent.

**Lire la consigne.** La source `joint.<nom>.command` donne la cible d'un servo ou la vitesse d'un moteur en vitesse,
à l'API, aux contrôleurs et aux sources d'addon, et une definition la nomme au `schema: 18` (une piste, un cadran, un
propulseur). Elle se calcule au serveur et chez le client qui prédit l'assembly : un autre client n'en a pas, et la
valeur y est inconnue. Sans moteur commandé, ou joint rompu, elle n'a pas d'état.

**Le conducteur la prédit.** Le client de celui qui conduit calcule la même consigne que le serveur. Les contrôleurs
des remorques ne se prédisent pas. Seul un véhicule se prédit, et aucun véhicule n'a encore de racine fixe : le bras
d'un engin réagit sur son châssis.

### Engrenages et crémaillères

Un **couplage** lie deux joints déjà déclarés et leur impose un rapport de vitesses ([ADR-188](../decisions/ADR-188.md),
schéma 9) :

```json
"couplings": [
  { "name": "reducteur", "type": "gear", "joints": ["arbre_entree", "arbre_sortie"], "ratio": 2.0 },
  { "name": "porte_a_cremaillere", "type": "rack", "joints": ["pignon", "coulisse"], "ratio": 0.15 }
]
```

- `gear` lie deux joints `revolute` : `ω_sortie = −ratio × ω_entrée` — le signe de `ratio` dit le sens, un engrenage
  extérieur inverse. `rack` lie un `revolute` puis un `prismatic` : `v_coulisse = ratio × ω_pignon`, le `ratio` étant le
  rayon du pignon, en blocs.
- Le couplage n'a ni plage, ni moteur, ni friction : ceux des deux joints valent. Une charge sur l'un se transmet à l'autre,
  multipliée ou divisée par le rapport ; un joint qui rompt rompt le couplage.
- Une charge sur la pièce **menée** — frein ou ressort (le moteur de son joint), poids désaxé — passe à la menante quelle
  que soit la masse de la menée ([ADR-203](../decisions/ADR-203.md)) : une roue de 4 kg freinée à 50 N·m suit son
  rapport, et un moteur trop faible pour la charge renvoyée cale avec elle, il ne la laisse pas en arrière. Les pièces
  couplées s'endorment et se réveillent ensemble : une roue immobile ne retient pas l'autre.
- Le `ratio` va de 0,001 à 1000 en valeur absolue ; seize couplages au plus par assembly ; les deux joints sont distincts.
- Le rapport se règle **par instance**, comme les autres [paramètres](addons/regler.fr.md) : `coupling.<nom>.ratio`, sa
  valeur absolue, de 0,001 à 1000 (et dans la plage de `tuning.ranges`, si la definition en donne une). Le sens reste celui
  de la fiche : un engrenage ne change pas de sens en route. Un rapport qui change prend effet au sous-pas suivant, sans
  rattraper la position que l'ancien aurait laissée.
- Le natif l'impose dans le solveur, avec les deux joints, à chaque passe de chaque sous-pas
  ([ADR-203](../decisions/ADR-203.md)) : la position garde un écart que l'essai a mesuré, **2·10⁻⁵ rad** au plus pour
  une menante à son moteur, chargée ou non, et **0,014 rad** pour un engrenage de 2:1 mené par un couple constant
  jusqu'à ce que sa sortie plafonne à 47 rad/s — la vitesse de rotation la plus haute qu'un corps prenne au natif
  (π/4 par sous-pas de 1/60 s) ; le rapport y tient, la menante plafonne avec elle. Deux couplages qui partagent un joint — un réducteur à deux étages — se
  résolvent l'un après l'autre : le second garde un écart stable, **1,2·10⁻³ rad** au banc (étages de 2 et 3, menante à
  3 rad/s). Deux couplages qui se contredisent — une boucle d'engrenages qui ne tourne pas — ne sont pas jugés : le
  solveur les tient comme il peut.
- Les types sont `gear` et `rack`, et la liste est fermée ([ADR-201](../decisions/ADR-201.md) D4) : toute transmission à
  rapport constant entre une rotation et une rotation (engrenage, courroie, chaîne : le signe du `ratio` dit le sens) ou
  une translation s'y écrit ; un couplage entre deux translations n'existe pas.
- Un exemple complet : `axion:example/gearbox` (`content/examples/`, chargé avec `content.examples`), un réducteur à deux
  étages de rapport 1/3, le moteur sur le petit pignon ; son modèle est écrit par `tools/assets/exemple_reducteur.py`.
- **En jeu**, `/axion couplings <cible>` dit, pour chaque couplage, le rapport que le natif tient et ses écarts de vitesse
  et de position au dernier tick où l'assembly était éveillée ([ADR-201](../decisions/ADR-201.md) D2).
- Le rapport réglé se sauve avec l'assembly ; l'écart de position, non : relue, elle tient la position qu'elle trouve. Un
  client qui prédit reçoit, lui, l'écart de chaque couplage dans l'état du serveur, et rejoue comme lui (D1).
- Une révision de la definition peut réordonner ou renommer (par une migration) les joints : le couplage les retrouve par
  leur nom, et le rapport qu'une instance a réglé reste.

### Charges portées

Ce que le jeu représente autrement que par un corps — la terre d'un godet, le contenu d'une benne, un inventaire — ne
pèse rien tant qu'on ne le déclare pas ([ADR-217](../decisions/ADR-217.md), `schema: 17`). Une assembly posée dans une
benne pèse déjà par ses contacts, et un joueur porté par sa masse de joueur ; un item, lui, n'a pas de corps et ne pèse
rien. Une **charge portée** se déclare sur un node, pour toute definition, véhicule ou non :

```json
"loads": [
  { "name": "godet", "node": "godet", "max_mass": 800, "size": [0.8, 0.5, 0.6],
    "shift": [0, 0.25, 0], "command": { "source": "var.remplissage" } },
  { "name": "caisse", "node": "caisse", "max_mass": 2000, "size": [2, 1, 3] }
]
```

- C'est un pavé plein de côtés `size` (dans le repère du node), centré au node puis déplacé de `niveau × shift` : le
  godet qui se remplit monte son centre de masse. Sa masse vaut `niveau × max_mass` (jusqu'à 10⁶ kg) et s'ajoute à la
  masse, au centre de masse et à l'inertie du **corps qui porte le node**. Seize charges au plus, noms uniques.
- Le **niveau**, de 0 à 1, vient de `command` — une source de l'ANNEXE A.4 lue au serveur, `source × scale + offset`
  bornée à [0 ; 1] ; une lecture illisible garde le niveau d'avant et se dit une fois au journal — ou de l'API, qui
  l'emporte : `assembly.loads().set("caisse", 1200.0)` en kg, refusé hors de [0 ; `max_mass`], jusqu'à
  `release("caisse")`. Sans l'un ni l'autre, la charge ne pèse rien. Une variable lue comme niveau doit être répliquée.
- **La charge enfonce la suspension** : les ressorts gardent la raideur du véhicule à vide. 600 kg à l'arrière d'un
  châssis de 1 200 kg multiplient la compression moyenne par 1,5 (mesuré), l'arrière plus que l'avant ; trop chargé, il
  talonne. Le paramètre `mass`, lui, garde son sens : un véhicule réglé plus lourd garde son assiette.
- Chaque changement réveille l'assembly ; revenue à zéro, la masse est celle d'avant, au bit près.
- La masse que l'API tient se sauve avec l'assembly, par nom de charge (`axion:loads`) ; `migrations[].rename.loads`
  la suit, et le réglage de la charge avec elle.
- La masse pleine se **règle par instance**, comme les autres [paramètres](addons/regler.fr.md) : `load.<nom>.max_mass`,
  en kg. Le niveau est alors la masse sur cette masse pleine réglée.
- Les **sources** `load.<nom>.mass` (kg) et `load.<nom>.level` (0 à 1) se lisent partout où une source se nomme —
  pistes, jauges, contrôleurs —, au serveur comme chez chaque joueur : le serveur annonce la masse de chaque charge.
- Le conducteur d'un véhicule chargé le prédit chargé : son monde prédit pose les mêmes charges que le serveur.

### Surfaces mobiles

Un tapis roulant, un convoyeur ou un escalator **entraîne** ce qui le touche sans bouger lui-même
([ADR-216](../decisions/ADR-216.md) D5, D6, `schema: 18`). Une surface se déclare sur un node, pour toute definition :

```json
"moving_surfaces": [ { "name": "tapis", "node": "belt", "velocity": [0, 0, -2], "max_angle": 0.79,
                       "command": { "source": "var.marche" } } ]
```

- Elle vaut pour les colliders que porte `node` (lui ou un de ses descendants sur le même corps ; un node sans collider
  est refusé à la compilation), et seulement sur les faces dont la normale est à moins de `max_angle` (radians, dans
  ]0 ; π/2]) du +Y du node : le dessous et les flancs d'un tapis n'entraînent rien. Un escalator est une surface inclinée.
- `velocity` est la vitesse de la surface, en blocs par seconde, **dans le repère du node**, pour une commande de 1 ; 40
  blocs/s au plus. Seize surfaces au plus par definition, noms uniques ; chaque écart est refusé en nommant son chemin.
- La **commande**, dans [−1 ; 1], met la vitesse à l'échelle : `command` est une source de l'ANNEXE A.4 lue au début du
  tick, `source × scale + offset`, bornée ; une lecture illisible garde la commande d'avant et se dit une fois au
  journal. Sans `command`, la surface tourne toujours (commande 1). Une variable lue comme commande doit être répliquée.
- Le corps qui porte la surface ne bouge pas : c'est le **contact** qui glisse. Une caisse posée sur un tapis fixe part
  dans le sens de `velocity` et s'y tient à sa vitesse ; posée sur un convoyeur libre et léger, elle avance et le
  convoyeur **recule** sous elle, la quantité de mouvement gardée. Un véhicule à roues est entraîné : ses pneus lisent la
  vitesse de la surface sous chaque roue.
- Une commande qui change **réveille** ce qui touche la surface : une caisse endormie sur un tapis arrêté repart quand on
  le met en marche. À la commande 0, rien n'est entraîné, et le frottement arrête ce qui roulait.
- **`"ground_contact": false`** (booléen, vrai par défaut ; `vehicle.tracks` exigé) : les colliders de la surface **ne
  touchent pas le sol**. Le crochet de contact retire, d'une paire dont l'autre collider est celui du monde, les points
  dont la normale sortante est à moins de 60° du bas du corps : le dessous du collider traverse le sol ; le dessus, les
  flancs et ce qu'on y pose restent solides. C'est la bande d'une chenille : le sol la tient par les rayons des galets,
  non par son collider (voir « Une bande de chenille qui porte »).
- Les **sources** `surface.<nom>.speed` (blocs/s, signée par la commande) et `surface.<nom>.travel` (blocs parcourus,
  comptés à chaque tick sur la commande) font défiler une bande ou des marches. Le serveur annonce la commande aux
  joueurs ; le conducteur la pose à l'identique dans son monde prédit, sur son véhicule, son ensemble et les tapis
  qu'il voit en proxies.
- **Coût mesuré** : cinquante caisses qui roulent sur un tapis coûtent de 21 à 25 % de plus que les mêmes caisses qui
  glissent à la même vitesse sans surface (deux passes, machine chargée ; détail dans ADR-216, précisions de la
  tranche 3).
- Les **joueurs, mobs et items** posés sur une face qui entraîne avancent avec la bande (ADR-216 D7) : en plus de ce
  que le corps les déplace, `vitesse × 1/20 s` à chaque tick, arrêté par les blocs et les assemblies — un tapis ne pousse
  personne dans un mur, il le tient contre. Un joueur marche à contresens et, s'il saute, garde l'élan horizontal de la
  bande. Accroupi, le recul de vanilla au bord ne voit que les blocs : sur un tapis posé au sol, rien ne le retient au
  bout de la bande ; au-dessus du vide, il ne bouge plus, ni en marchant ni par la bande (comme sur toute assembly,
  lu au code de vanilla). `"carry": false` arrête sans rien entraîner ; au-delà de
  `physics.carry_max_entities`, et sous le palier du gouverneur qui coupe le transport des entités autres que les
  joueurs, elles s'arrêtent (le journal le dit). `/axion carry` dit, pour chaque entité portée au-dessus d'une surface,
  ce qu'elle a parcouru ou pourquoi elle ne l'est pas.
- Le proxy physique d'une entité n'est jamais entraîné par la bande dans le solveur : il ne suit que le point où elle
  s'appuie. Un mob que la bande n'entraîne pas (`"carry": false`, limite, palier) n'y glisse donc pas, n'en reçoit ni
  dégât ni poussée, et une entité portée ne tire ni ne retient un convoyeur libre.
- Les flèches et projectiles plantés ne sont pas portés : ils ne passent pas par la collision des entités.
- Un tapis `static` porte sur toute sa longueur, comme un `rigid_object` : le natif rapporte l'emprise d'un corps statique
  seul (R-702, amendement A260).

### Une bande de chenille qui porte

Une chenille dessine sa bande (`vehicle.tracks[].band`, [Véhicule](addons/vehicule.fr.md#les-chenilles)) ; pour que ce qui
est **posé** sur elle — un item, un mob, un joueur sur la chenille d'un engin qui roule — avance avec elle, déclare en
plus la bande comme surface mobile menée par la vitesse de sa chenille :

```json
"moving_surfaces": [ { "name": "bande_g", "node": "bande_g_collider", "velocity": [0, 0, -40], "max_angle": 0.6,
                       "ground_contact": false, "command": { "source": "track.gauche.speed", "scale": 0.025 } } ]
```

- `velocity` vaut 40 blocs/s, le maximum, et la commande est la vitesse de la bande divisée par 40 (`scale` 0,025) : la
  surface va aussi vite que la bande, jusqu'à 40 blocs/s (la commande est bornée à [−1 ; 1]). Le dessus d'une chenille
  avance dans le sens de marche : `[0, 0, −40]` pour un engin dont l'avant est −Z.
- `node` porte un collider qui couvre la longueur du dessus de la bande (une boîte). `ground_contact: false` : ce
  collider ne retient pas l'engin sur le sol, ce sont les rayons des galets qui le tiennent ; sans cela, il le
  poserait sur sa boîte.
- `max_angle` : seules les faces proches de l'horizontale entraînent ; 0,6 rad (34°) garde le dessus de la bande.
- Ce qui n'est pas fait : le brin du dessous et le contact de la bande avec le sol (le sol est tenu par les rayons) ne
  sont pas des surfaces mobiles ; une chenille qui n'a pas de collider de bande ne porte rien, sans que le reste change.

### Trois exemples livrés : pelleteuse, grande roue, convoyeur

Les joints commandés et la surface mobile ont chacun un exemple qui marche, livré avec le moteur
(`content/examples/axion/`, activés par `examples = true` dans `[content]` de `axion-common.toml`, puis
`/axion spawn <id> ^ ^ ^6`). Leurs modèles sont écrits par `tools/assets/exemples_commandes.py` : un node racine par
corps, le pivot d'un joint à l'origine de son node, `anchor` à `[0, 0, 0]`.

| Exemple | Ce qu'il montre | Pour le mener |
|---|---|---|
| `axion:example/excavator` | **Un bras à godet commandé par son conducteur** (véhicule sans roue, quatre corps, trois joints `revolute` à servo : flèche, balancier, godet). Chaque siège-axe mène une variable (`fleche`, `balancier`, `godet`), bornée comme son joint, et cette variable est la cible du servo : `motor.command.target.source = "var.fleche"`. Le conducteur d'un véhicule se prédit : le bras bouge sans attendre le serveur. La machine ne roule pas (ses chenilles ne sont que des volumes) et ne creuse pas : le monde n'est pas modifié. | clic droit sur la machine ; `G` / `H` : flèche, `J` / `K` : balancier, `Y` / `U` : godet |
| `axion:example/ferris_wheel` | **Un moteur en vitesse qu'on démarre et qu'on arrête** : une roue de 3,2 blocs de rayon, quatre nacelles pendues à sa jante par des joints libres (un frottement sec les amortit), un siège d'opérateur à côté, quatre sièges de passager. La manette de l'opérateur est un axe `progressive` à trois crans (0, ½, 1) sur la variable `marche` ; `motor.command.speed` la met à l'échelle (`scale: 0.5`, soit 0,5 rad/s au plein). Ramenée à 0, la roue **tient sa position** (Q1) au lieu de dériver. | clic droit sur le socle (opérateur) ou sur une nacelle (passager) ; `G` monte la manette d'un cran (relâcher, puis reprendre), `H` la descend |
| `axion:example/conveyor` | **Une surface mobile commandée par une variable** : huit blocs de bande, `moving_surfaces[bande]` à `[0, 0, -2]`, `command` sur `var.marche` (de −1 à 1, 1 au départ). Trois boutons au pupitre posent la variable (`set_variable` : vert avance, rouge arrête, bleu recule) ; les deux tambours tournent avec `surface.bande.travel`. Un item, un mob, un joueur posés dessus suivent la bande (D7), arrêtés par les blocs et les assemblies. Rails et pupitre sont des colliders hors du node de la bande : ils n'entraînent rien. | clic droit sur un bouton |

Ce qu'il faut en retenir :

- **Un moteur commandable déclare `max_force` et `max_speed`**, et sa `command` lit une source : une variable, qu'un axe de
  siège mène, ou un contrôleur, ou l'API (`assembly.joints().drive("fleche", JointCommand.target(0.4))`), qui l'emporte.
- **Une variable qui mène un joint a ses bornes** : la pelleteuse donne à `fleche` les `limits` du joint, la manette ne
  va donc pas plus loin que le bras.
- **`static` ou `rigid_object`** : un convoyeur `static` ne bouge jamais ; un `rigid_object` se pousse et recule sous ce
  qu'il entraîne. L'exemple est un `rigid_object`.
- Le défilement d'une texture de bande se déclare par les canaux `texture_u` et `texture_v` d'une piste (RENDERING) ; le convoyeur d'exemple fait tourner ses tambours.
- Un quai de chargement et deux engins chenillés complètent ces exemples (sections suivantes).
- Les trois exemples se vérifient par T-975 : les déclarations (JUnit, `ExampleDefinitionsTest`) et, en jeu, le
  conducteur qui mène le bras, l'opérateur qui démarre et arrête la roue avec un passager, l'item qui suit la bande puis
  s'arrête au bouton (`ExemplesCommandesGameTests`).

### Deux exemples chenillés : une pelleteuse à tourelle, un tombereau

[ADR-217](../decisions/ADR-217.md), T-1016 à T-1018. Écrits par `tools/assets/exemple_chenilles.py` (GLB à la bibliothèque
standard, sans Blender : une texture de bande de 16 × 64 pixels dessinée à la main, un maillage de bande déplié sur des
tours entiers, des rouleaux de retour), sous `content/examples/axion/`.

| Exemple | Ce qu'il montre | Pour le mener |
|---|---|---|
| `axion:example/crawler_excavator` | **Un engin chenillé à tourelle, bras et godet** : deux chenilles (bande qui défile, quatre galets, rouleaux de retour) menées par le moteur, une tourelle qui tourne (`azimut`), flèche, balancier et godet menés par des axes `progressive` du siège, et un godet qui se remplit (`loads[godet]`, 1 200 kg, mené par `var.remplissage`) : chargé, il enfonce la suspension et décale l'assiette. Chaque bande est une surface mobile sans contact au sol, menée par `track.<nom>.speed`. | gaz, frein et direction du conducteur ; `G` / `H` : tourelle, `J` / `K` : flèche, `Y` / `U` : balancier, `B` / `N` : godet ; le remplissage est aux commandes 9 et 10 (page précédente, page suivante) |
| `axion:example/crawler_dumper` | **Un tombereau chenillé** : une benne qui bascule (`bascule`) et se charge (`loads[benne]`, 3 000 kg, `chargement`), deux chenilles de même facture. | gaz, frein et direction ; `G` / `H` : bascule, `J` / `K` : chargement |

- Les axes de siège sont `progressive` : la touche monte la variable, une autre la descend, elle reste où on la laisse.
- Une charge se pose sur un node (`loads`, [ADR-217](../decisions/ADR-217.md) D7) : sa masse s'ajoute au corps qui la
  porte et déplace son centre de masse, `load.<nom>.mass` la dit.
- Le défilement de la texture de la bande vient de `band.repeat` ; la longueur de bande entre deux motifs identiques se
  mesure sur le modèle. De près, chaque bande se dessine en **maillons** un par un (`band.link`, `pitch`, [le guide
  du véhicule](addons/vehicule.fr.md#les-chenilles)), qui épousent la compression des galets ; plus loin la texture qui
  défile, plus loin encore la bande fixe.
- Le tombereau porte un **attelage** à l'arrière (`sockets`) : un engin chenillé tire ce qu'on y accroche, corde ou
  attelage, comme un véhicule à roues (T-1061).
- `/axion tracks <cible>` dit, par chenille, la vitesse de la bande, son chemin, la charge du sol, les glissements et la
  compression de chaque galet ; les overlays `raycasts`, `wheels` et `suspension` (`/axion debug …`) tracent ses
  échantillons — un rayon par échantillon, un cercle par roue d'appui, un ressort par échantillon de sol — comme ceux
  d'un véhicule à roues.
- **Un ballast ou une charge enfonce la chenille** (ADR-213 D6, ADR-217 D8) : la masse de référence des ressorts est celle
  du véhicule à vide, l'eau d'un ballast pèse par le chemin des charges ; l'engin ballasté descend de ce que la charge
  ajoute et remonte vidé (essai natif `adr217_d8_un_ballast_enfonce_la_chenille…`).
- Vérifiés par T-1018 (JUnit : les fiches se déclarent, chaque chenille nomme sa bande, ses rouleaux de retour et sa
  surface) et, en jeu, par T-1016 (la pelleteuse roule, son godet chargé l'enfonce, un item posé sur sa chenille avance
  avec la bande) et T-1017 (la benne se charge et bascule), `ExemplesChenillesGameTests`.

### Échelle d'une definition

Un champ racine `scale` (schéma 9, de 0,1 à 10, 1 par défaut) agrandit ou réduit **la géométrie** de la definition
([ADR-188](../decisions/ADR-188.md) D6) :

```json
{ "schema": 9, "asset": "mymod:models/jouet.glb", "kind": "vehicle", "scale": 0.5 }
```

- **Ce qui suit l'échelle** : le modèle (sommets, nodes, clips d'animation, os) et donc les colliders, que le compilateur
  d'assets refait à cette échelle ; et ce que la definition écrit en blocs — centre de masse, ancrages de joints, limites et
  cibles des joints `prismatic`, longueurs de ressort et de corde, rayon, largeur et suspension des roues, sorties de siège,
  vues (`eye`, `distance`, `height`), capteurs, attaches, particules, pistes procédurales de translation, rayon du pignon
  d'une crémaillère (et la plage que `tuning.ranges` donne à son rapport). Les surfaces (`aero.frontal_area`, `surfaces[].area`)
  suivent le carré.
- **Ce qui ne bouge pas** : tout ce qui est déclaré en unités physiques ou sans unité — masse, couple, raideurs,
  amortissements, forces de rupture, rapports d'engrenage, angles, vitesses, courbes, durées. Une masse **déclarée** reste ce
  qu'on a écrit ; une masse **calculée** (densité × volume des colliders) suit le cube de l'échelle : à 0,5, un huitième.
  L'échelle des occupants (`seats[].occupant.scale`) reste la leur.
- Un asset qui a déjà son échelle (`scale` d'un `.axion.json`) la garde : les deux se multiplient. À 1, rien ne change, pas
  un octet. L'empreinte de la definition et sa révision sont celles de ce que l'auteur a écrit.
- Deux definitions du même modèle à deux échelles compilent le modèle deux fois, sous deux identifiants : chacune lit le sien.
- Cette échelle est celle de la definition ; celle d'une instance se règle à part, ci-dessous.

### Échelle d'une instance

Une assembly posée peut changer de taille, sans toucher à sa definition ([ADR-189](../decisions/ADR-189.md)) :

```java
assembly.setScale(0.5);   // au serveur ; assembly.scale() relit le facteur
```

- Le **facteur** va de 0,1 à 10 (arrondi au millième) et **multiplie** l'échelle de la definition ; le produit doit lui aussi
  tenir de 0,1 à 10 (une definition à 4 refuse 3). Hors bornes, ou plafond atteint, `setScale` lève une
  `IllegalArgumentException` qui dit pourquoi.
- Le moteur compile **une variante de la definition par échelle** (`<id>#scale=<échelle>`), à la demande, partagée par toutes
  les instances de la même échelle et retirée avec la dernière. Une session en tient au plus `content.max_scale_variants`
  (64 par défaut) ; la variante de trop est refusée en nommant ce réglage.
- Changer d'échelle **relie l'instance** à sa variante, comme un rechargement de definition : son corps natif est recréé au
  tick suivant. Ses **occupants** gardent leur siège, ses attaches se rétablissent, ses vitesses, ses angles et ses masses
  gardent leur valeur ; les longueurs de son état — position des corps secondaires, désalignement des joints, longueur des
  attaches — suivent le rapport des échelles. Le **corps racine reste où il est**, son origine en place : une assembly posée
  au sol peut se trouver un instant dans le sol ou en l'air, la physique la remet d'aplomb.
- Le facteur **se sauve** (`axion:scale`, [persistance](../schema/persistence-10.md)) et se relit : l'instance renaît à sa
  taille. Les clients le reçoivent, prennent la variante et gardent l'ancienne jusqu'à ce qu'elle soit prête : jamais une
  moitié de l'une et de l'autre.
- Une échelle qui **s'anime** (grandir sous les yeux) n'est pas prévue : le changement est instantané.
- **Qui l'a demandée** se garde ([ADR-201](../decisions/ADR-201.md) D3) : `assembly.setScale(0.5, "monmod:retrecir")`
  nomme sa cause (`espace:chemin`, comme le gel), `setScale(0.5)` vaut `axion:api`, la commande `axion:admin`.
  `assembly.scaleCause()` la relit, `/axion scale <cible>` la dit (« demandé par … »), et elle se sauve
  (`axion:scale_cause`).
- Une assembly **portée** sur une autre qui change d'échelle reste dessus : elle monte ou descend avec le dessus de son
  porteur, à sa propre taille (GameTest `adr189_uneAssemblyPorteeResteSurSonPorteurQuiChangeDEchelle`).

### Erreurs, réseau et debug

- Au chargement, un réglage sans objet pour son type, un champ obligatoire manquant, un axe nul, des
  limites croisées, une courbe de grippage mal formée ou un `a` qui ne nomme aucun corps déclaré font
  refuser la definition, avec le chemin du champ fautif (`$.joints[0].limits`). Les nodes se résolvent
  contre l'asset dès qu'il est compilé (ADR-156) : un `root_node` ou un `b_node` qui n'en nomme aucun, un
  joint dont les deux bouts tombent sur le même corps, plus de 64 corps avec ceux que créent les joints,
  ou une racine de corps sous un node animé, fait refuser la definition, avec le chemin et le nom fautifs
  (`E-7001 … — $.joints[0].b_node « capot » : aucun node de ce nom dans l'asset`). Une assembly qui la
  nomme reste inerte.
- `modules.joints = false` (voir [CONFIGURATION.md](CONFIGURATION.md)) ignore les joints, avec un
  avertissement : les corps déclarés restent séparés.
- Rupture et grippage se décident au serveur. Les clients reçoivent la pose de chaque corps relative au
  corps racine et l'état de chaque joint, et dessinent chaque corps à sa pose. La sauvegarde garde la
  pose et les vitesses de chaque corps et l'état de chaque joint : une assembly rechargée repart où elle
  était, endormie (ADR-153).
- `/axion debug joints on` trace chaque joint d'un ancrage à l'autre, avec son axe : vert, ambre s'il
  est grippé, rose s'il est rompu. `/axion debug limits on` trace la plage permise de chaque axe limité
  — celui d'un `revolute` ou d'un `prismatic`, les axes `limited` d'un `generic` —, et sa position :
  un arc pour une rotation, un segment pour une translation, en bleu tant que le joint est libre. Ces
  overlays ne montrent rien chez un client relié à un serveur distant, qui ne simule pas.

## Activité, plafonds et CCD

- **Rayon de simulation.** Un corps hors de `sim.simulation_radius` de tout joueur s'endort
  avant le pas, et se réveille à son retour (R-612). La gestion endort, elle ne supprime
  jamais.
- **Plafond.** Au plus `budgets.max_active_bodies` corps actifs sur le serveur, toutes
  dimensions confondues : au-delà, les plus éloignés d'un joueur s'endorment, et les plus
  anciens d'abord à distance égale (R-613).
- **Ensemble attaché.** Des assemblies reliées par des attaches (une voiture et sa remorque)
  forment un ensemble, que l'activité traite comme un tout : il reste éveillé tant qu'un de ses
  membres est à portée d'un joueur, s'endort et se réveille d'un bloc, et compte sous le plafond
  entier ou pas du tout. Un ancrage au monde n'y relie rien (ADR-171 D7).
- **Véhicule conduit par un mod.** Un véhicule que `drive` commande, qui reçoit un couple par roue ou dont le
  prolongateur charge est réveillé à chaque sous-pas, même hors du rayon ou au-delà du plafond **nominaux** : il est
  simulé loin de tout joueur (question ouverte, ADR-192). La **dégradation**, elle, le tient endormi : hors du rayon
  réduit du palier 2 ou au-delà du plafond réduit du palier 3, il dort quelle que soit sa commande (R-1894).
- **CCD.** Déclarée, elle reste active. Sinon, elle s'active d'elle-même au sous-pas où le
  corps parcourt plus de la moitié de sa plus petite dimension (`|v|·dt > 0,5 × min_dim`, fiche
  5.23), et se coupe en deçà. La plus petite dimension est celle de la pièce la plus fine du
  corps. Contre le seul décor fixe, `rapier` balaie de toute façon un corps rapide. Un corps rapide
  arrêté sur un coin ne passe pas à travers l'obstacle en tournant autour de ce coin : le cœur de chaque
  pièce convexe est balayé aussi, et la vitesse qui l'y enfoncerait est ôtée (ADR-202 D6). Vaut pour
  une boîte, une enveloppe, une capsule, un cylindre, un cône et un composé, sans rien à déclarer.
- **Garde-fous.** Vitesses bornées à 300 m/s et 100 rad/s par défaut ; un dépassement est
  borné, signalé (`CLAMPED`) et journalisé au plus une fois par minute et par corps (R-180). Un
  état non fini ou hors du monde ramène le corps à son dernier état valide et l'endort
  (R-181, `E-2030`).

## Forces et événements

Gravité de dimension ([l'environnement d'une dimension](#lenvironnement-dune-dimension)), échelle de gravité par
corps, vent, traînée relative au vent, portance des surfaces déclarées (R-1000) et flottabilité s'appliquent à chaque sous-pas
(§10.6).

### L'eau

La flottaison est **continue** (ADR-213 D1, R-642) : le volume d'un corps se partage en huit
cellules, les octants de son emprise, et chacune compte la part de sa hauteur que couvre le
fluide. Une caisse posée à plat s'enfonce donc de sa densité relative : à 300 kg/m³ dans l'eau,
de 30 % de sa hauteur, à 450, de 45 %. La poussée de chaque cellule s'applique au milieu de sa
part immergée ; une caisse large et plate, inclinée, se redresse d'elle-même. Une poche d'air
sous un plafond se compte d'elle-même, et la part d'une cellule prise dans la roche du fond,
sous l'eau, compte comme immergée : un corps posé sur un fond inégal ne se met pas à tourner.
La poussée se juge à la pose où le corps se trouve pendant le pas, non à celle du début : une
caisse qui flotte se pose, quelle que soit `physics.velocity_iterations`. Un corps si
léger et si mince que son tirant reste sous `g·dt²` (11 mm au pas de 1/30 s, 3 mm à 1/60 s, 0,7 mm
à 1/120 s) ne peut pas se tenir à ce tirant : le pas est trop long pour la raideur de sa flottaison. Le
moteur tient alors la surface à l'épaisseur que le pas résout : la cellule porte sur une rampe plus
longue, ancrée à son bas, et le corps se pose à un tirant qui s'écarte du vrai de `g·dt²/2` au plus
(5,5 mm à 1/30 s, 1,4 mm à 1/60 s). Une plaque de 3 × 0,1 × 3 m à 20 ou 50 kg/m³ se pose donc à
1/30 s au lieu de sauter. Un corps dont le tirant est résolu ne change pas d'un bit.

Dans le fluide, au point de chaque cellule et selon sa part immergée, la vitesse **relative à
l'eau** freine le corps : une traînée quadratique sur ses trois axes, les faces de son emprise
avec un coefficient de 1 (une poutre freine plus de côté qu'en long), et un amortissement linéaire
de 0,5 s⁻¹ pour qu'un corps au repos s'arrête et s'endorme. Le roulis, le tangage et le lacet
s'amortissent de la même façon. Le vent ne pousse plus la part immergée, et la traînée d'air
d'un corps ne vaut plus que pour sa part sèche. Un corps hors de l'eau garde au bit près le
mouvement qu'il avait avant. Une eau qui change — posée, retirée, montée — réveille les corps
endormis qu'elle touche.

**La coque se déclare** (bloc `water`, schéma 18, ADR-213 D2) :

```json
"water": {
  "floats": [
    { "node": "flotteur_babord", "size": [0.6, 0.5, 2.4] },
    { "node": "flotteur_tribord", "size": [0.6, 0.5, 2.4], "volume": 0.7 }
  ],
  "drag": { "side": 3.0, "vertical": 4.0, "forward": 0.5 },
  "damping": 0.8
}
```

| Champ | Sans déclaration | Effet |
|---|---|---|
| `floats` | les huit octants de l'emprise | 64 au plus. Une boîte de côtés `size` centrée au node, tournée comme lui, qui suit le corps de ce node ; son volume est celui de sa boîte, ou `volume` (m³). Un corps qui en a perd ses octants : seuls ses flotteurs portent, son pont mince ne compte plus |
| `drag` | les faces de l'emprise, `Cd` 1 | les surfaces `Cd·A` (m², de 0 à 10 000) sur les axes du corps : `side` (x), `vertical` (y), `forward` (z, l'avant est `−Z`). Une coque dérive peu de côté et glisse en avant |
| `damping` | 0,5 s⁻¹ | l'amortissement linéaire dans l'eau, de 0 à 100 |

La place et la taille des flotteurs font la forme qui redresse, avec `physics.center_of_mass` : deux
flotteurs écartés ramènent à plat un radeau posé de travers. La traînée et l'amortissement
s'appliquent au point de chaque flotteur, selon sa part immergée et sa part du volume : le roulis
et le lacet s'amortissent sans réglage de plus. Dans une assembly à plusieurs corps, `drag` se
partage entre les corps selon le volume de leurs flotteurs (ou de leurs colliders, pour un corps
sans flotteur), et `damping` vaut pour chacun. `water.drag.side`, `water.drag.vertical`,
`water.drag.forward` et `water.damping` sont des paramètres de l'instance (ADR-167) quand la
definition les déclare. L'exemple `axion:example/raft` en est un.

**Les ballasts** (`water.ballasts`, schéma 18, ADR-213 D6) font plonger, remonter et pencher :

```json
"water": { "ballasts": [
  { "name": "avant", "node": "caisse_avant", "capacity": 1.2, "rate": 0.08,
    "size": [1.0, 0.6, 2.0], "command": { "source": "var.ballast_avant" } }
] }
```

| Clé | Ce qu'elle dit |
|---|---|
| `capacity` | le volume de la caisse, en m³, de 0 (exclu) à 1 000 |
| `rate` | la vitesse à laquelle elle se remplit et se vide, en parts de sa capacité par seconde, jusqu'à 100 |
| `size` | les côtés de la caisse, au node ; sans, un cube de sa capacité |
| `command` | la source qui dit le niveau voulu, de 0 à 1 (`scale` et `offset` comme pour une charge) ; une variable lue ici est répliquée |

Seize ballasts au plus, chacun nommé. À chaque tick du serveur, le niveau suit sa commande au plus
à `rate`, et l'eau embarquée — niveau × capacité × densité du fluide où est l'assembly, celle de
l'eau hors de tout fluide — pèse sur le corps du node, comme une charge portée centrée au node :
sa masse, son centre de masse et son inertie changent. Plus lourd que l'eau qu'il déplace, un
corps plonge ; vidé, il remonte ; un ballast plus plein que l'autre le penche. La tenue de
profondeur n'est pas un automatisme : un contrôleur lit `body.depth` et écrit la variable. Les
joueurs reçoivent le niveau et la masse de chaque ballast : leur monde prédit pèse la même eau.
Le niveau se sauve par nom (`axion:ballasts`), et `migrations[].rename.ballasts` le porte. Le
sous-marin d'exemple `axion:example/submarine` en a deux.

**Ce que l'eau dit d'une assembly** se lit en source (pistes, jauges, `Assembly.source`) :
`body.depth`, la hauteur d'eau au-dessus de l'origine du corps, en blocs ; `body.fluid_density`,
la masse volumique du fluide où elle est (0 hors fluide) ; toutes deux lues des blocs du niveau,
au serveur comme au client, et aussi pour un corps nommé (`body.<corps>.depth`) ; là où le chunk
n'est pas chargé, il n'y a pas de fluide ;
`ballast.<nom>.level`, de 0 à 1 ; `thruster.<nom>.immersion`, la part immergée du disque d'un
propulseur.

Chaque fluide porte **sa densité** (ADR-213 D3) ; deux fluides d'une même section ne se
mélangent pas. Sans réglage, c'est celle que son type déclare : 1 000 kg/m³ pour l'eau, 3 000
pour la lave. Trois sources la règlent, par type de fluide (`minecraft:water` pour l'eau calme
comme pour celle qui s'écoule), de la plus forte à la plus faible :

1. le fichier du serveur, `axion-server-overrides.toml`, table `[fluids."<ns>:<chemin>"]`, clé
   `density` (voir `CONFIGURATION.md`) ;
2. l'API d'un mod, `AxionApi.get().physics().setFluidDensity(type, OptionalDouble.of(1025))`, au
   thread du serveur ; `OptionalDouble.empty()` retire ce que l'API avait posé ;
3. le contenu qu'un mod enregistre, `axion/fluids/<chemin>.json` (famille `FLUID`) :
   `{"schema": 1, "density": 1025}`. Une faute refuse le fichier, nommé, sans toucher aux autres.

Une densité nulle ou négative ne porte pas : le fluide ne pousse ni ne freine. Au-delà de
100 000 kg/m³ en valeur absolue, ou non finie, elle est refusée et nommée.
`physics().fluidDensity(type)` rend la densité en vigueur et sa source. Les joueurs la reçoivent
(protocole 31) : le monde prédit d'un client porte les corps comme le serveur. Un changement
fait relire les volumes de fluide autour des assemblies, des deux côtés.

La simulation émet des événements par lot borné (`physics.max_events_per_tick`, R-1011) :
sommeil et réveil, début et fin de contact, impulsion de contact au-delà de
`physics.contact_event_threshold`, entrée et sortie de capteur, rupture d'un joint
(`JOINT_BROKEN`), entrée et sortie de grippage (`JOINT_JAMMED`). Un événement perdu faute de
place est compté, jamais tu.

Un événement de contact vaut pour **la paire entière** (R-615) : son impulsion, normale et
tangentielle, est la somme de ce qu'ont porté tous ses points ; son point, sa normale et ses
matériaux sont ceux du point le plus profond parmi les porteurs. Une paire n'émet qu'un
`CONTACT_IMPULSE` par tick, celui de son sous-pas le plus fort. Avec une **entité vanilla**, ses
impulsions sont la somme de celles de tous les sous-pas du tick : l'entité reçoit tout ce que l'assembly lui a porté
(ADR-123).

Le point d'un événement est **un point du monde, en double précision** (ADR-207 D3) : `Contact.point()`
de l'API le rend exact à un million de blocs du centre comme au point d'apparition. Un événement sans
point (sommeil, réveil, joint, attache, fin de contact) le laisse à zéro.

## L'environnement d'une dimension

Chaque dimension a une **gravité**, un **vent** et un **air** ([ADR-214](../decisions/ADR-214.md) D1, R-1001). Sans
réglage, la gravité est `physics.gravity`, le vent est nul et l'air vaut 1,225 kg/m³ à toute altitude : un monde qui
ne règle rien a exactement la physique d'avant. Un réglage se pose de trois façons, champ par champ, la plus forte
d'abord :

1. le fichier du serveur, `axion-server-overrides.toml` :

   ```toml
   [dimensions."minecraft:overworld".environment]
   wind = [3.0, 0, -1.5]          # m/s

   [dimensions."monmod:lune".environment]
   gravity = [0, -1.62, 0]        # m/s², norme ≤ 50

   [dimensions."monmod:lune".environment.air]
   density = 0.02                 # kg/m³ à reference_y
   ```

2. un mod, par l'API : `api.physics().setEnvironment(dimension, new DimensionEnvironment(gravité, vent, air))` ; un
   champ `null` laisse parler les autres sources, `DimensionEnvironment.NONE` retire ce que l'API avait posé ;
3. le contenu d'un mod, `axion/dimensions/<chemin>.json` (le fichier de l'échelle des distances, `scale` devenant
   facultatif) :

   ```json
   { "schema": 1,
     "environment": { "gravity": [0, -3.7, 0], "wind": [4, 0, 0],
                      "air": { "density": 0.02, "reference_y": 63, "scale_height": 11100, "temperature": 210 } } }
   ```

L'**air** déclaré suit l'altitude : `ρ(y) = density · exp(−(y − reference_y) / scale_height)`. Un `"air": {}` vaut
1,225 kg/m³ à `y = 63`, une hauteur d'échelle de 8 500 blocs (celle de la Terre : le monde, de −64 à 320, y perd 4 % de
densité) et 288,15 K. La traînée d'un corps lit la densité à l'altitude de son centre de masse, la portance d'une
surface au point de la surface, l'appui d'un essieu au corps racine. Bornes : densité de 0 à 10⁴ kg/m³, hauteur
d'échelle positive, température dans ]0 ; 10⁴] K, vent ≤ 10⁴ m/s ; une faute refuse le réglage en nommant le champ.

Le serveur dit l'environnement de sa dimension à chaque joueur ; le monde que son client prédit l'applique avant son
premier pas. La gravité du client ne compte plus : seule celle du serveur fait la prédiction. Les joueurs eux-mêmes ne
sont pas touchés. `/axion dimension` montre chaque champ et sa source ; un tableau de bord lit `env.*`,
`body.airspeed`, `body.angle_of_attack` et `body.sideslip` ([sources](addons/vehicule.fr.md)).

### Les rafales

Une dimension déclare des **rafales** ([ADR-214](../decisions/ADR-214.md) D2, R-1002), dans les mêmes trois sources :

```json
"environment": { "wind": [3, 0, 0],
                 "gusts": { "amplitude": 4.0, "length": 48, "period": 6, "vertical": 0.3, "seed": 7 } }
```

Le vent d'un point devient le vent de la dimension plus une rafale qui change d'un point à l'autre (pas de `length`
blocs) et d'un instant à l'autre (pas de `period` secondes), au plus `amplitude` m/s, sa part verticale réduite de
`vertical`. Une aile qui traverse une rafale la sent d'un bout à l'autre, et l'avion roule. Le temps des rafales est
celui du serveur : un client qui prédit son véhicule retrouve la même rafale, rejeux compris. `amplitude`, `length` et
`period` sont obligatoires ; `vertical` et `seed` valent 0 sans.

### Les zones d'un mod

Un mod de météo ou de saisons **déclare des zones** ; il ne calcule pas les forces (R-1003) :

```java
api.physics().environmentZones(dimension).put(
        EnvironmentZone.box("monmod:orage", min, max)
                .wind(new Vector(8, 0, 0), Operation.ADD)
                .gusts(new Gusts(6, 32, 4, 0.5, 11))
                .airDensity(0.97, Operation.MULTIPLY)
                .rain(1.0).wet(1.0).grip(0.8, Operation.MULTIPLY)
                .fade(16));
```

- Une zone est une boîte, une sphère (`EnvironmentZone.sphere`) ou toute la dimension (`EnvironmentZone.dimension`),
  avec un fondu en bord (`fade`, blocs) : sans effet au bord, pleine à `fade` blocs à l'intérieur.
- Elle change le vent, la **gravité** (`gravity`, ADR-220 D1 : une zone lunaire), la densité et la température de
  l'air, l'adhérence du sol, chacun par une opération — remplacer, ajouter, multiplier ; ses rafales remplacent celles
  de la dimension ; sa pluie et son mouillé font mouiller la route (la règle de [la pluie](addons/meteo.fr.md)).
- Plusieurs zones s'appliquent par priorité (`priority`), puis par identifiant ; chacune se retire seule
  (`remove(id)`). `/axion env [<position>]` montre l'environnement au point et ce que chaque zone y fait.
- Les zones partent aux clients : leur monde prédit les applique, même sans le mod qui les déclare.
- Un contrôleur lit tout cela à la position du véhicule par `view.environment()` (vent, gravité, densité,
  température, pluie, mouillé, adhérence) ; un mod, en un point, par `api.physics().environmentAt(level, position)`.
- Bornes : vent ≤ 10⁴ m/s, gravité ≤ 50 m/s², densité de 0 à 10⁴ kg/m³, température dans ]0 ; 10⁴] K, adhérence de 0
  à 4, pluie et mouillé de 0 à 1 ; une zone fautive est refusée en nommant son mod. Une dimension tient au plus
  `physics.environment_max_zones` zones (64 par défaut).
- Une zone est à son mod : AXION ne la sauvegarde pas, le mod la repose au démarrage. Les joueurs n'en sont pas
  touchés.


## Loin de l'origine

Un nombre en simple précision perd en finesse quand il grandit : à 16 000 blocs du centre du monde,
son pas est de 2 mm ; à un million, de 6 cm (calculé, non mesuré en jeu). Chaque monde physique
calcule donc **autour de sa propre origine** (R-462, ADR-207) :

- un monde naît avec son origine au centre du monde, ou, si son premier contenu (tuile, assembly,
  fluide) est à plus de 1 024 blocs de là, au coin de la section de ce contenu ;
- entre deux ticks, au serveur comme dans le monde prédit d'un client, quand le centre de sa zone — ses joueurs et ses assemblies éveillées
  — s'écarte de plus de 1 024 blocs de son origine, le monde **se rebase** : l'origine passe au coin
  de la section de ce centre, et tout se translate d'un même vecteur. Rien n'est réveillé ni endormi,
  aucune vitesse ne change, aucun contact n'est perdu ; une position du monde bouge au plus de
  l'arrondi de sa nouvelle coordonnée, 0,12 mm à 2 048 blocs de l'origine (calculé) ;
- le **monde prédit** d'un client (ADR-168) est une grappe comme une autre, autour du joueur local :
  il se rebase par la même règle, entre deux ticks, **jamais pendant un rejeu**. Le client marque
  chaque pas de rejeu (drapeau `REPLAY` de `SET_VEHICLE_INPUT`) ; le pas en direct qui suit rebase.
  Client et serveur n'ont pas à partager leurs origines : le bloc d'état, les corrections et le
  snapshot sont en coordonnées du monde, rien ne s'ajoute au protocole.

Deux joueurs très éloignés ne peuvent pas être tous deux près d'une même origine : une dimension a
donc **une grappe par groupe** de joueurs et d'assemblies qui peuvent se toucher (ADR-207 D1).

- Deux joueurs, deux assemblies éveillées, ou un joueur et une assembly, se relient à moins de la
  **distance de fusion**, `2 × sim.simulation_radius + 64` blocs (320 par défaut), de proche en
  proche. Une assembly endormie se rattache à ce qui la relie sans relier deux autres entre elles ;
  un ensemble attaché (ADR-171) est toujours dans une seule grappe.
- Deux grappes qui se rapprochent sous cette distance **fusionnent** avant que leurs membres ne se
  touchent : la plus petite passe dans la plus grande. Une grappe ne se **sépare** qu'au-delà de la
  distance de fusion plus 64 blocs, pour ne pas osciller (valeurs de départ, non mesurées).
- Une assembly qui change de grappe y arrive telle qu'elle était au monde : poses, vitesses, joints,
  attaches, véhicule, sommeil ; seuls ses contacts en cours se refont au pas suivant. Un dormeur posé
  sur une tuile peut donc se réveiller à l'arrivée, quand la tuile est reposée dans sa nouvelle grappe.
- Une **téléportation** qui quitte sa grappe (`/axion tp`, `/tp`, l'API) envoie l'ensemble dans la
  grappe d'arrivée, neuve s'il le faut, sans attendre le rebasage. Une **attache au monde** reste à
  son point, près comme loin : c'est à elle de tirer, de tenir ou de rompre.
- Les tuiles du monde et les volumes d'eau sont gardés par dimension et posés dans la grappe de
  l'assembly la plus proche, sans être redécoupés.
- Le plafond de corps actifs (`budgets.max_active_bodies`) et le gouverneur se jugent sur la
  dimension entière, toutes grappes comprises : rien ne change pour un administrateur. À distance
  égale d'un joueur, le plafond garde le corps né le plus récemment : l'ancienneté se compte sur la
  dimension, pas sur la grappe, sans quoi un corps né dans une grappe neuve passerait pour le plus
  ancien et serait endormi le premier.

Rien de cela ne se voit de Java ni de l'API : les positions, les poses, les requêtes et les
événements sont en coordonnées du monde. Deux métriques le montrent : `axion.sim.worlds`, le nombre
de grappes, et `axion.sim.cluster_reach`, la plus grande distance d'un corps d'assembly à l'origine
de sa grappe, en blocs. Le monde prédit n'a qu'une grappe : celle du joueur local.

### L'échelle des distances

Une carte de la taille d'un monde Minecraft ne sert pas un avion de ligne : à 250 m/s, il la traverse
en quelques minutes. Une dimension peut donc régler une **échelle des distances** (CAP-113, R-102,
ADR-207 D5) : ce qu'un engin éloigné de tout parcourt **en blocs** est son déplacement réel divisé
par l'échelle. La physique ne change pas : vitesse, traînée, portance, badin et sources restent
réels ; seul le chemin parcouru est raccourci, après chaque pas.

| Réglage | Défaut | Rôle |
|---|---|---|
| `scale` | 1 | de 1 à 10 000 ; 1 ne change rien ; sous 1 ou hors bornes, refusé et nommé |
| `axes` | `horizontal` | `horizontal` raccourcit x et z, `all` la verticale aussi (une dimension spatiale) |
| `near`, `far` | 16, 64 blocs | la bande de fondu, avec `0 ≤ near < far` (valeurs de départ, non mesurées) |

L'échelle n'agit que **loin de tout** : à `near` blocs ou moins d'un collider qui n'est ni capteur
ni de l'ensemble de l'engin — tuile, autre assembly, entité —, 1 bloc vaut 1 mètre ; à `far` ou
au-delà, l'échelle est entière ; entre les deux, le fondu est lisse, en logarithme, et monotone.
Une voiture sur la route roule donc à sa vitesse réelle, et le même engin qui décolle se met à
parcourir moins de blocs à mesure qu'il s'éloigne du sol. Le recul suit le chemin balayé : il ne
fait jamais pénétrer un collider. Un ensemble attaché (ADR-171) se juge et se déplace d'un seul
tenant.

Ce qui regarde **devant** l'engin compte aussi en blocs (amendement A420) : le couloir de chunks d'un véhicule piloté, l'arrêt devant
un terrain qui n'est pas prêt, l'attente devant un chunk que le monde ne suit pas. À 3 000 m/s et à l'échelle 100, il avance de 30 blocs
par seconde, et c'est cette allure que le serveur charge et surveille. Les vitesses que l'API rend restent réelles, en m/s.

« Tout », c'est **tout ce qui est dans la dimension** (précision du 2026-12-17, amendement A178) :

- les voisins de **toutes les grappes** : deux engins à 500 blocs l'un de l'autre sont dans deux grappes, et
  avec `near` = 2 000 chacun reste à l'échelle 1 ;
- le **relief des chunks chargés**, même là où aucune tuile de collision n'est posée (les tuiles ne
  couvrent que `world.tile_radius` sections autour d'une assembly) : pour chaque chunk chargé, une colonne
  qui va du bas du monde au-dessus de son plus haut bloc qui arrête le mouvement, fluides exclus. La colonne
  est prudente : elle contient tout le sol du chunk, si bien qu'un engin s'en juge proche un peu plus tôt,
  jamais plus tard. Un chunk qui n'est pas chargé ne compte pas : on ne sait rien de lui ;
- au client qui prédit son véhicule, ce que le client connaît : les chunks qu'il a reçus, et les autres
  assemblies qu'il voit (`net.sync_radius`), posées dans son monde prédit jusqu'à `far`. Un voisin
  au-delà, que seul le serveur connaît, se rattrape par la réconciliation.

Trois sources règlent une dimension, de la plus forte à la plus faible (ADR-207 Q3) :

1. le fichier du serveur, `axion-server-overrides.toml`, table `[dimensions."<ns>:<chemin>"]`
   (voir `CONFIGURATION.md`) ;
2. l'API d'un mod, `AxionApi.get().physics().setDistanceScale(dimension, DistanceScale)`, au thread
   du serveur ; `DistanceScale.NONE` retire ce que l'API avait posé ;
3. le contenu qu'un mod enregistre, `axion/dimensions/<chemin>.json` (famille `DIMENSION`) :
   `{"schema": 1, "scale": 10, "axes": "horizontal", "near": 16, "far": 64}`, tout sauf `schema` et
   `scale` étant facultatif. Une faute refuse le fichier, nommé, sans toucher aux autres.

Une source qui règle l'échelle 1 ne dit rien : la suivante parle. `AxionApi.get().physics().distanceScale(level)`
rend le réglage en vigueur et la source qui l'a posé ; `Assembly.distanceScale()` l'échelle effective
de son ensemble au dernier tick (1 près d'un collider, 1 sans échelle).

Le client la connaît (protocole 26) : le serveur lui dit l'échelle de sa dimension, son monde prédit l'applique comme
le serveur, et l'interpolation des autres engins divise leur vitesse de `s_eff`, que le snapshot porte (voir
`NETWORKING.md`). 
`/axion dimension [<dimension>]` dit l'échelle en vigueur, la source qui l'emporte, ce que chaque source en dit (la
recouverte est nommée) et les grappes de simulation de la dimension : origine, corps, étendue, et le pas du `f32` au pire
(la plus petite longueur que la simulation de la grappe distingue à son point le plus lointain). `/axion info <cible>` dit
l'échelle effective de l'ensemble d'une assembly, celle de sa dimension et sa grappe. Les deux demandent le niveau
d'opérateur ; pour un mod, `physics().distanceScale(level)` et `Assembly.distanceScale()`.

#### L'échelle propre à une assembly

Un mod peut aussi donner son échelle à une assembly (CAP-117, amendement A181), au thread du serveur :

```java
Assembly vaisseau = AxionApi.get().assemblies().byEntity(entity).orElseThrow();
vaisseau.setDistanceScale(new DistanceScale(50, DistanceScale.Axes.ALL, 32, 256), "monmod:croisiere");
vaisseau.clearDistanceScale("monmod:croisiere"); // vrai si cette cause en posait une
```

- **Elle remplace celle de la dimension** pour cette assembly : échelle, axes et bande. Une échelle de 1
  (`DistanceScale.NONE`) l'**exempte** de l'échelle de sa dimension ; une échelle plus forte vaut même dans une dimension
  qui n'en a pas. Les bornes et la bande sont celles d'une dimension, refusées et nommées de même.
- **Plusieurs causes** : chacune pose au plus un réglage (le reposer le remplace) ; la plus petite échelle l'emporte, puis
  les axes horizontaux, puis la plus grande bande, quel que soit l'ordre des appels. `ownDistanceScale()` dit celui qui
  l'emporte, `distanceScaleCauses()` ce que pose chaque cause.
- **Un ensemble attaché** se juge comme un tout : chaque membre donne l'échelle de son réglage (le sien, sinon celui de sa
  dimension) à la distance du plus proche voisin de l'ensemble, et l'ensemble prend **la plus petite**. Un membre sans
  échelle tient l'ensemble à 1 : pour mettre à l'échelle un vaisseau et ce qu'il remorque, réglez chacun.
- Elle **se sauvegarde** avec l'assembly (`axion:dscale`), suit l'assembly d'une grappe à l'autre, s'annonce aux clients
  qui la suivent (le monde prédit du conducteur l'applique comme le serveur) et fait compter le relief des chunks chargés
  de sa dimension, comme une dimension à l'échelle. Un rejeu de prédiction applique le réglage du moment ; un changement
  se rattrape à la correction suivante.
- **Le retrait** : `clearDistanceScale` (ou l'exemption par `DistanceScale.NONE`) qui laisse l'ensemble sans échelle rend 1 à
  `Assembly.distanceScale()` dès le tick suivant, même dans une dimension où plus aucune assembly ne porte de réglage, et même
  si l'assembly dort (amendement A392). Si sa dimension a une échelle, l'assembly la retrouve au prochain jugement ; une
  assembly endormie la retrouve à son réveil.
- `/axion info <cible>` dit l'échelle propre qui l'emporte et la cause de chaque réglage.

### Ce que cela coûte

Mesuré le 2026-12-16 sur le mini PC de développement, machine partagée (`cargo run --release -p ax-physics --example
charge_origine`, trois lancements : les chiffres disent un ordre de grandeur, pas un budget, et valent pour cette machine) :

| Mesure | Résultat |
|---|---|
| un rebasage, selon les corps de la grappe | 100 corps : 0,03 ms ; 1 000 : 0,3 ms ; 5 000 : 1,6 à 2,1 ms, soit environ 0,35 µs par corps |
| un rebasage, selon les tuiles du monde | 1 024 tuiles : 0,3 ms ; 4 096 : 1,3 à 1,6 ms, soit environ 0,35 µs par tuile |
| une migration, une fusion | dans le bruit d'un tick ordinaire : sur 1 000 autres corps, 4,3 à 5,1 ms pour un tick ordinaire, 4,5 à 5,4 ms pour celui qui voit une assembly partir à 100 000 blocs ou revenir et fusionner (environ 5 % de plus au pire) |
| la requête de voisinage de l'échelle | 0,3 à 0,5 µs par assembly et par tick quand les assemblies sont isolées ; 1,0 µs pour 100 assemblies qui se voient toutes dans leur bande, 1,6 µs pour 196 (0,31 ms de plus par tick) |
| les voisins des autres grappes et le relief (A178) | mesuré le 2026-12-17 (`--example charge_voisins`, trois lancements) : 0,75 à 0,95 µs par assembly et par tick avec 2 grappes, 1,2 µs avec 8, 1,6 à 2,2 µs avec 32 quand chaque engin voit toutes les autres grappes dans sa bande ; le relief, 1,6 à 1,8 µs par assembly et par tick sur 441 colonnes, 4,5 à 4,6 µs sur 4 356, 7,1 à 7,6 µs sur 44 100. Une dimension d'une seule grappe et sans relief n'en paie rien. Côté Java, la lecture d'une colonne a coûté de 10 à 31 µs par chunk chargé au GameTest du relief (382 chunks, deux passages sur une machine chargée) |

Une grappe se rebase au plus une fois par 1 024 blocs parcourus : à 680 m/s, toutes les 1,5 s (calculé). Un rebasage à
5 000 corps, 2 ms, est donc un surcoût moyen d'environ 0,07 ms par tick (calculé).

## La vitesse maximale

Chaque corps a une vitesse linéaire maximale (R-180) : au-delà, le natif la ramène à la borne, pose le drapeau
`CLAMPED` et le journalise au plus une fois par minute. Elle se règle (CAP-107, [ADR-211](../decisions/ADR-211.md)),
de Mach 1 à Mach 10 et au-delà ; c'est la **vitesse réelle** qu'elle borne, jamais celle en blocs que l'échelle des
distances divise. La borne angulaire (100 rad/s) ne change pas.

Quatre sources, de la plus faible à la plus forte :

1. **la definition** : `"physics": { "max_speed": 680 }`, en m/s (schéma 16) ; sans elle, 300 m/s ;
2. **le fichier de l'administrateur**, `axion-server-overrides.toml`, par type et par sous-type :

   ```toml
   [vehicle_speeds]
   land = 90
   "land/truck" = 30   # le sous-type l'emporte sur son type
   ```

   Le type et le sous-type sont ceux que la definition déclare, `"category": { "type": "land", "subtype": "truck" }`
   (schéma 16) : des mots `[a-z0-9_]`, de 1 à 32 caractères, précédés au besoin d'un espace de noms (`mymod:hover`).
   AXION ne leur donne aucun sens ; les mots d'usage sont `land`, `air`, `water`, `space`, et des sous-types comme
   `car`, `truck`, `motorcycle`, `tracked`, `plane`, `helicopter`, `jet`, `boat`, `submarine`, `missile` ;
3. **un mod, par l'API** : `assembly.forceMaxSpeed("monmod:limiteur", 30.0)`, retiré par
   `releaseMaxSpeed("monmod:limiteur")`. Une cause force une valeur ; plusieurs causes, **la plus petite l'emporte**,
   quel que soit l'ordre des appels. La valeur se sauvegarde avec l'assembly (`axion:vmax`) ;
4. **le plafond de la dimension**, que personne ne dépasse : 680 m/s sans réglage. Il se règle comme l'échelle des
   distances : la clé `max_speed` d'une table `[dimensions."<ns>:<chemin>"]` du fichier du serveur, qui l'emporte, puis
   `physics().setDimensionSpeedCap(dimension, OptionalDouble.of(30_000))` du mod de la dimension, puis son fichier de
   données au schéma 2 (`{"schema": 2, "max_speed": 30000}`). AXION ne devine pas qu'une dimension est spatiale : c'est
   elle qui déclare son plafond.

Les trois premières se remplacent : la plus forte présente donne la valeur, même plus grande (un fichier qui permet
900 m/s aux avions relève l'avion qui en déclarait 250). Le plafond, lui, borne sans jamais relever. Chaque valeur est
en m/s, dans ]0 ; 299 792 458] ; une valeur hors domaine est refusée et nommée.

`assembly.speedLimit()` rend la valeur effective, sa source et, au serveur, les causes ;
`physics().dimensionSpeedCap(level)` le plafond et sa source. `/axion info <cible>` dit la vitesse effective, sa source,
la catégorie et les causes ; `/axion dimension` le plafond et ce que dit chacune de ses sources.

Le client reçoit la valeur effective (une donnée de l'entité) : son monde prédit borne le véhicule comme le serveur.
Une vitesse au-delà de 300 m/s voyage entière dans le snapshot (voir `NETWORKING.md`).

### Ce qui est mesuré aux grandes vitesses

Mesuré le 2026-12-17 (PC fixe, machine partagée, `cargo run --release -p ax-physics --example vitesse_haute`) : une
balle de 0,5 bloc lancée contre une dalle d'un bloc ne la traverse pas de 100 à 3 400 m/s, avec la CCD automatique
d'AXION comme déclarée, ni à 10 000 m/s depuis le 2026-12-30, une caisse sur un coin non plus. Les autres formes, la précision et le terrain sont dits dans [ADR-211](../decisions/ADR-211.md), qui garde les tableaux.

**Un véhicule conduit à ces vitesses, mesuré le 2026-12-27** (`python tools/campagne/prediction.py --vitesse <m/s>`, deux
processus, 100 ms par sens, gigue de 0 à 20 ms, `axion:test/engin_rapide` : 160 kg, sans pesanteur, 12 000 N de poussée,
`max_speed` de 1 200, sa vitesse forcée à V par `forceMaxSpeed`). Le client le conduit à V, l'y tient cent ticks, lâche ; le
verdict `VITESSE` (T-1233) juge que le monde prédit tient V sans se couper ni téléporter, à 5 cm du serveur au même pas, avec la
limite annoncée :

| V | Terrain | Verdict | Ce que le client a vu |
|---|---|---|---|
| 100 m/s | généré d'avance | **réussi** (T-415, T-416, `DEPART`, `VITESSE`) | prédiction jamais coupée, 0 téléportation, écart 0,0000 m |
| 160 m/s | généré d'avance (3 passes) | **réussi 3 sur 3** | jamais coupée, 0 téléportation |
| 250 m/s | généré d'avance (3 passes) | **réussi 3 sur 3** | jamais coupée, 0 téléportation |
| 350 m/s | généré d'avance (3 passes) | **réussi 2 sur 3** | jamais coupée ; 8 téléportations à la passe échouée |

Ces chiffres sont d'après l'amendement A388. Avant lui, la prédiction se coupait 7 à 45 ticks par vol de 160 à 350 m/s ; avant A384, plus de 1 100
ticks sur 1 241 à 250 et 350 m/s.

**Ce qui était en retard : le serveur.** Il avait le terrain mais ne pouvait pas encore l'envoyer, ni y faire tourner l'engin ; puis son horloge
prenait jusqu'à 300 ms de retard, Minecraft donnant 50 ms à ses chunks après chaque tick, même en retard. Un joueur à bord, il prépare maintenant les
chunks du couloir jusqu'au point où l'engin y tourne, rangée par rangée, et l'horloge ne les attend plus
(R-2412, [ADR-212](../decisions/ADR-212.md), précisions du 2026-12-27). Le client, lui, ne change plus la cadence de ses entrées à ces vitesses (R-2413).

**Ce qui reste.** À 350 m/s, le fil du serveur est plein : lire les chunks et faire couler l'eau d'un terrain jamais visité prennent tout ce que
le tick laisse. Certains vols, l'engin rattrape une rangée inachevée, attend quelques ticks, et le client se recale d'un coup.

**Ce que cela veut dire pour un créateur** : jusqu'à 250 m/s le véhicule se conduit et se prédit sans coupure, sur un terrain déjà généré. À
350 m/s il se conduit, avec quelques saccades certains vols. Ces mesures sont d'un seul engin, sur une machine et à une
distance d'affichage de 10. C'est le travail restant de CAP-107.

**Le coût de composer les bornes** (JMH, `SpeedLimitCost`, T-1234, mini PC, 2026-12-26, un seul lancement, machine partagée) : par
assembly et par tick, de 73 ns quand personne ne règle rien (300 m/s) à 294 ns (une cause forcée), 403 ns (quatre) ou 1,3 µs
(seize), les quatre sources étant présentes. Mille assemblies à quatre causes : 0,44 ms par tick, soit 0,9 % d'un tick de 50 ms.

## Dégradation

Le gouverneur FM-21 juge le **p95** de la durée du pas sur des fenêtres de 100 ticks, jamais un
pic (R-1870). Trois fenêtres de suite au-dessus de `budgets.sim_ns_per_tick` font descendre d'un
palier : une itération de solveur et un sous-pas de moins, puis le rayon de simulation réduit d'un
quart, puis le plafond de corps actifs réduit de moitié. Il remonte d'un palier après 30 s sous
60 % du budget. Chaque transition est journalisée avec sa cause (R-1880). Sous surcharge, la
reproductibilité cède : c'est la définition même d'une dégradation (R-1890).
Un budget à 0 veut dire sans limite : aucune dégradation, aucun tick dit lent (ADR-192 D9).
Ce qu'un palier endort reste endormi, quel que soit son conducteur, et se signale une fois (`SLEEP`, `CLAMPED` de code 2) ;
seule la gestion d'activité le réveille, avec sa vitesse, à la remontée (R-1894, T-329). Sous une surcharge durable que
`SAFE` soulage, le gouverneur remonte après 30 s puis redescend après trois fenêtres : un cycle de 45 s qui fige et
relâche les véhicules sans pilote (question ouverte, ADR-192).

Trois fenêtres encore au-dessus au troisième palier mènent au palier **`SAFE`** (ADR-192 D5) : seules
restent simulées les assemblies dont **un joueur tient le siège `driver`**, avec ou sans roues, avec tout
ce qui leur est attaché — un ensemble attaché se simule ou se fige entier. Un véhicule qu'un mob ou un
mod conduit est figé comme le reste.

- Une assembly figée est **arrêtée et cinématique** : rien ne la pousse, elle porte et bloque, ses roues
  et ses moteurs sont en pause. Elle **garde ses vitesses** ou son sommeil, que la remontée, ou un joueur
  qui prend le volant, lui rend. Rien n'est supprimé ni téléporté.
- Elle est **signalée** : ses corps portent `SLEEPING` et `SUSPENDED`, un événement `SLEEP` part pour
  ceux qui étaient éveillés, le journal la nomme, la métrique `axion.sim.safe_held` les compte et
  `AxionApi.state()` vaut `SAFE`.
- Une impulsion, une force ou un couple d'un mod sur une assembly figée est perdu, comme sur une
  assembly que `setFrozen` fige. `setFrozen` garde la main : une assembly figée par l'API le reste à la
  remontée.
- Le véhicule que le client prédit reste simulé chez lui, quel que soit le palier du client.

## Un monde sans rien à simuler

Un tick dont la récolte précédente était vide et qui n'a rien à porter au natif ni à en suivre — ni assembly, ni
commande, ni attache, ni tuile du monde, ni asset en compilation, ni trace, ni dégradation en cours — n'appelle ni les
fournisseurs de commandes ni le natif : sans corps, un pas ne change rien. La première assembly rend le cycle entier au
tick même. Ce que coûtent encore ces ticks à vide se mesure sous `budgets.idle_hook_ns` ; au-delà au p95 trois
fenêtres de 100 ticks de suite, le journal le dit une fois (ADR-192 D9).

## Beaucoup d'assemblies à la fois

La création des corps passe par une file. Elle en fait quatre par tick au moins, soit 80 par seconde, puis continue
tant qu'elle tient sous `persistence.max_load_ns_per_tick` et, pour sa part au natif, sous `budgets.submit_ns` ; le
reste attend les ticks suivants. Juste après le démarrage, une création coûte plus cher et ces quatre peuvent dépasser
les deux budgets le temps de la rafale. Les autres commandes — pilotage, impulsions, retraits — partent toujours au
tick même : les différer fausserait la physique.

## Mesures

`/axion metrics export` écrit les métriques de la session, dont la consommation et les
dépassements de chaque budget (`axion.budget.<budget>.consumed` et `.overruns`). Côté physique,
sont alimentés : la durée du pas (`sim_ns_per_tick`), celle du submit (`submit_ns`), les corps
actifs (`max_active_bodies`) et la mémoire native (`native_mem_bytes`). Celle-ci est **toute**
comptée — mondes `rapier` compris — par l'allocateur global de la bibliothèque native, par arène
(`axion.mem.<arène>.bytes`) : `PERSISTENT` par défaut, `SCRATCH` pour ce qu'un job alloue
(INV-08, ADR-133).

Le pas suit l'ordre des étapes de R-660 : commandes, puis les étapes du monde — intégration,
joints et contacts répétés à chaque sous-pas, seul bloc où l'ordre revient en arrière —, puis la
récolte et l'écriture des états. Chaque étape exécutée est journalisée, et en build de debug l'ordre
est vérifié à chaque tick (T-390). La durée de chaque étape existante est exposée :
`axion.sim.last_step_commands_ns`, `_integration_ns`, `_joints_ns`, `_contacts_ns`,
`_serialization_ns` (T-391) ;
les budgets par étape viennent avec le gouverneur (C-77, ADR-144).

## Requêtes spatiales

Le monde physique répond aux lancers de rayon, balayages de forme et recouvrements, seuls ou par
lots (C-39, T-380..T-384). Un filtre choisit les groupes de collision, exclut un corps — celui qui
interroge — et dit que faire des capteurs. Une requête ne modifie jamais le monde, et lit la
géométrie laissée par le dernier pas, l'état du début du tick (R-651). Elles ne sont appelées
aujourd'hui que côté natif : aucune API Java ni fonction de la frontière ne les expose encore.

## Ce qui n'existe pas encore

Racine fixe d'un véhicule prédit (grue à pied) ; la rupture d'un joint par dommage (`break_joint`) et le détachement des
pièces (M7). La chaîne de dommage et la déformation sont celles de M6, en cours de recette : voir [Les chocs](DAMAGE.md).

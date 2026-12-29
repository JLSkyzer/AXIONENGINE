# AXION ENGINE — persistance, schéma 10

Forme publiée de ce qu'AXION écrit sur le disque (PARTIE 22) : le NBT d'une assembly au schéma 10 et le
journal latéral de récupération (22.5.2). Décidé par [ADR-153](../decisions/ADR-153.md), les variables gardées par
[ADR-163](../decisions/ADR-163.md) D2, les modificateurs posés par [ADR-167](../decisions/ADR-167.md) D7, les corps et
les joints rangés par nom par [ADR-175](../decisions/ADR-175.md) D1, le niveau des propulseurs par
[ADR-204](../decisions/ADR-204.md) D8, la position des moteurs de joints commandés par
[ADR-216](../decisions/ADR-216.md) D4, la marche d'un marcheur par [ADR-219](../decisions/ADR-219.md) D8, le champ de
déformation, l'état de chaque part, les sièges condamnés, le poseur et le journal rangé dans le dossier du monde par
[ADR-241](../decisions/ADR-241.md) ; ce document
en donne les octets. `PublishedPersistenceSchemaTest` et `PublishedJournalFormatTest` confrontent les
valeurs ci-dessous au code : un changement de format qui n'y est pas reporté fait échouer le build.

AXION n'écrit rien d'autre que le NBT de ses propres entités, l'unique `SavedData` `axion_registry`,
`<monde>/axion/`, et deux clés dans les données persistantes d'un joueur assis (§4) (R-1711, vérifié par
T-437).

## 1. Le NBT d'une assembly

Toutes les clés d'AXION commencent par `axion:`. L'entité garde **toutes** celles qu'elle a lues et les
réécrit telles quelles : une clé qu'une version ultérieure aurait posée ne disparaît pas parce que cette
version-ci ne la comprend pas (R-1710). Les nombres d'un `byte[]` sont en little-endian.

```text
axion:v       int       10
axion:def     long      identifiant 64 bits de la definition
axion:pos     [double]  3, position monde du corps racine, en blocs
axion:rot     [float]   4, orientation du corps racine, quaternion (x, y, z, w)
axion:lvel    [float]   3, vitesse linéaire du corps racine, m/s
axion:avel    [float]   3, vitesse angulaire du corps racine, rad/s
axion:flags   int       bit 0 : endormie ; bit 1 : moteur tournant (ADR-198) ; les autres réservés, écrits à 0, gardés
axion:bodies  byte[]    68 octets par corps secondaire
axion:joints  byte[]    8 octets par joint, dans l'ordre de la definition
axion:joint_motors byte[] 4 octets par joint, dans le même ordre, absente tant qu'aucun moteur commandé n'a de position
axion:body_names  list  le nom du node racine de chaque corps de axion:bodies, dans le même ordre
axion:joint_names list  le nom de chaque joint de axion:joints, dans le même ordre
axion:legs    byte[]    56 octets, puis 88 par patte, dans l'ordre de la definition, absente sans pattes
axion:leg_names list    le nom de chaque patte de axion:legs, dans le même ordre
axion:leg_gait string   le nom de l'allure en cours, absente sans allure tenue
axion:deform  byte[]    instantané du champ de déformation de chaque région, version 2, portée « relu par nom » (ADR-241 D2), absente sans déformation
axion:parts   compound  état de dommage de chaque part, par nom de part (ADR-241 D4), absente sans dommage déclaré
axion:seats_off list    nom de chaque siège qu'une étape de part a condamné (ADR-241 D4), absente sans siège condamné
axion:placer  UUID      qui a posé le véhicule (ADR-241 D7), absente sans poseur
axion:initial byte      1 : l'état de départ de la definition n'a pas encore été donné (ADR-241 D9), absente sinon
axion:custom  byte[]    table CBOR des données personnalisées, absente si elle est vide
axion:vars    compound  valeur de chaque variable gardée, par nom, absente sans elles
axion:params  list      modificateurs posés, dans l'ordre de leur pose, absente sans eux
axion:ctrls   list      contrôleurs de véhicule attachés par l'API, dans l'ordre de l'attache, absente sans eux
axion:rev     int       révision de la definition à laquelle l'état a été écrit (ADR-175 D3), 1 si absente
axion:sha     string    empreinte SHA-256 du contenu de cette definition, en hexadécimal
axion:energy  compound  contenu de chaque réserve d'énergie, par nom (ADR-176 D3, ADR-182), absente sans énergie
axion:wheels  compound  usure de chaque pneu, par nom de roue (ADR-176 D4), absente si aucun pneu n'est usé
axion:retractions compound position de chaque roue escamotable qui n'est pas sortie, par nom de roue (ADR-228), absente sans elle
axion:thrusters compound niveau suivi de chaque propulseur direct, par nom (ADR-204 D8), absente sans propulseur
axion:loads   compound  masse que l'API tient sur chaque charge portée, en kg, par nom (ADR-217 D7), absente sans elle
axion:ballasts compound niveau de chaque ballast, de 0 à 1, par nom (ADR-213 D7), absente sans ballast
axion:bogies  compound  état de chaque bogie moteur en marche arrière, par nom (ADR-218 D6), absente en marche avant
axion:temperatures compound température de chaque moteur, propulseur et air chaud, en K, par clé (ADR-214 D6, D7), absente sans elles
axion:joint_commands compound commande que l'API tient sur chaque moteur de joint, par nom (ADR-216 D4), absente sans elle
axion:nodes   compound  état de chaque node changé, par nom (ADR-174 D3), absente sans lui
axion:scale   double    facteur d'échelle de l'instance (ADR-189 D4), de 0,1 à 10, absente : 1
axion:scale_cause string  qui a demandé ce facteur (ADR-201 D3), espace:chemin, absente tant que personne ne l'a changé
axion:render_distance double  distance de dessin de l'instance (ADR-194 D4), en blocs, absente : celle de la definition
axion:lod_bias int      biais de LOD de l'instance (ADR-194 D4), de -2 à 3, absente : celui de la definition
axion:vmax    compound  vitesse maximale forcée par chaque cause de l'API, en m/s (ADR-211 D4), absente sans elles
axion:dscale  compound  échelle des distances propre posée par chaque cause de l'API (A181), absente sans elles
axion:atts    list      attaches posées par l'assembly (ADR-171 D7), absente sans elles
axion:frozen  byte      1 : figée (ADR-183 D3), absente sinon
axion:freeze_causes list  causes du gel, dans l'ordre de leur pose (ADR-183), absente sans gel
```

- **`axion:bodies`**, pour chaque corps autre que le corps racine : `node u32` (node racine du corps dans
  l'asset), position monde `f64[3]`, orientation `f32[4]` (x, y, z, w), vitesse linéaire `f32[3]`, vitesse
  angulaire `f32[3]`.
- **`axion:joints`**, pour chaque joint : `flags u8` (bit 0 : rompu ; les autres réservés), 3 octets
  réservés à 0, puis le désalignement `f32`, en blocs — le dernier que Java a commandé.
- **`axion:joint_motors`** (schéma 8, ADR-216 D4) : un `f32` par joint, dans l'ordre de `axion:joints` — la rampe d'un
  servo, ou la position que tient un moteur à vitesse nulle, en radians ou en blocs ; `NaN` pour un joint sans moteur
  commandé. La clé n'est écrite que si un joint au moins en a une. Un tableau d'une autre longueur ne se lit pas, et une
  valeur non finie vaut son absence : la rampe repart alors de la position du joint. Un changement d'échelle de
  l'instance ne la garde pas. Les noms sont ceux de `axion:joint_names` : un renommage par `migrations` la suit.
- **`axion:legs`**, **`axion:leg_names`** et **`axion:leg_gait`** (schéma 9, ADR-219 D8) : la marche d'un marcheur, telle
  que le natif la rapporte au dernier tick où il était éveillé (`SIM_OUT` 23) et la reprend (`RESUME_LEGS`). Pour le
  marcheur, 56 octets : rang de l'allure `u8` (255 aucune), au repos `u8`, tombé `u8`, bloqué `u8`, phase `f32`, direction
  du blocage `f32[3]`, 4 octets à 0, la commande d'alors (pas de côté et hauteur `f32`, allure imposée `u8`, 3 octets à 0),
  la hauteur du corps `f32`, le temps à terre `f32`, l'avance et le virage commandés `f32` (`NaN` sans), 4 octets à 0. Pour
  chaque patte, 88 octets : étapes `u8` (bit 0 en appui, 1 au sol, 2 se pose, 3 un ordre attend, 4 pas mené, 5 revient,
  6 planté, 7 patte nouvelle), refus `u8`, 2 octets à 0, le pied, la cible et la levée `f32[3]`, le frottement `f32`,
  4 octets à 0, l'ordre, le départ et l'arrivée du pas mené `f32[3]`, son avancement `f32` ; les points au repère du corps porteur,
  en blocs. La commande n'est pas reprise : les sources, les contrôleurs et le conducteur la redisent.
  - Chaque patte se rapproche par son nom, l'allure par le sien ; sans noms, par rang si le nombre n'a pas changé. Une patte
    nouvelle prend son repos, une patte ou une allure disparue se dit (`E-7012`) ; sans l'allure, le moteur en choisit une,
    et une patte en l'air reprend son repos. `rename.legs` et `rename.gaits` des `migrations` les suivent.
  - Relu, chaque pied posé cherche son sol sous lui, fixe ou mobile ; il tombe s'il n'y est plus.
  - Illisible (longueur, nombre non fini), la marche seule est perdue : le marcheur naît au repos.
- **`axion:body_names`** et **`axion:joint_names`** (schéma 6, ADR-175 D1) : une liste de textes, un par élément des
  deux tableaux d'octets, dans leur ordre. C'est par eux que la lecture rapproche chaque corps et chaque joint de la
  definition chargée : le `node u32` d'un corps n'est plus qu'un repère, qu'une definition réordonnée rend faux.
  Absentes, ou d'un nombre différent de leurs éléments, elles ne se lisent pas : l'état est lu sans noms, comme au
  schéma 5.
- **Restauration partielle** (ADR-175 D2). Ce qui correspond par son nom est restauré. Un corps que la definition a
  de nouveau prend sa pose de repos, relative à la racine restaurée et à sa vitesse ; un joint nouveau repart intact.
  Ce que la sauvegarde gardait et que la definition n'a plus est perdu, et dit : un `E-7012` par assembly, une fois,
  qui nomme chaque corps et chaque joint perdu ou nouveau. L'état n'est jamais appliqué à un autre élément, ni
  abandonné en bloc tant que la racine existe.
- **`axion:pos`** est écrite à chaque sauvegarde. L'entité se place par son `Pos` vanilla ; `axion:pos`
  sert au journal, où il n'y a pas d'entité.
- **Lecture.** Un état incomplet ou illisible (longueur qui n'est pas un multiple de la taille d'un
  élément, valeur non finie, quaternion nul) n'est pas rendu : l'assembly repart de sa pose de repos, à
  la position de son entité. Une orientation unitaire au flottant près est rendue au bit près.
- **Chargement.** Toute assembly chargée est créée endormie (22.4), puis réveillée par la gestion
  d'activité ; ses vitesses lui sont rendues au réveil.

### `axion:loads`

La masse qu'`Assembly.loads().set` tient sur chaque charge portée (ADR-217 D7), un `double` en kg par nom de charge ; une
charge que sa source commande n'y est pas, sa source la redonne. Écrite tant que l'API en tient une, retirée sinon ; celle
d'une charge que la definition ne déclare plus reste. Une valeur négative ou non finie ne se lit pas ; une valeur au-delà
de `max_mass` pèse `max_mass`. Un renommage `loads` des `migrations` la suit. Clé optionnelle du schéma 8 : un lecteur
d'avant la garde, la réécrit et l'ignore (R-1710) — l'assembly y perd alors le poids de sa charge.

### `axion:ballasts`

Le niveau de chaque ballast (ADR-213 D7), un `double` de 0 à 1 par nom de ballast. Relu, il est reposé avant le premier pas
de l'assembly : un sous-marin relu garde sa flottabilité, puis le niveau suit de nouveau sa commande. Celui d'un ballast
que la definition ne déclare plus reste. Une valeur non finie ne se lit pas ; une autre est ramenée à [0, 1]. Un
renommage `ballasts` des `migrations` la suit. Clé optionnelle du schéma 8 : un lecteur d'avant la garde, la réécrit et
l'ignore (R-1710) — l'assembly y repart ballasts vides.

### `axion:bogies`

L'état qu'un bogie moteur garde (ADR-218 D6, tranche 8), un compound par nom de bogie : `reverse`, un octet à 1 quand
l'inverseur de la traction de la rame est en marche arrière (accélérateur et frein échangés, comme la marche arrière d'une
voiture). Écrite tant qu'un bogie moteur est en marche arrière, retirée sinon. Relue, elle est rendue une fois au natif
(`SET_RAIL_REVERSE`) quand les bogies de l'assembly existent : la rame relue repart dans le sens où elle était. Un nom que
la definition ne déclare plus reste. Une entrée qui n'est pas un compound, ou dont `reverse` n'est pas 1, ne se lit pas.
Un renommage `bogies` des `migrations` la suit. Clé optionnelle du schéma 8 : un lecteur d'avant la garde la réécrit et
l'ignore (R-1710) — la rame y repart en marche avant. La place des bogies sur la voie, leur déraillement et leur parcours,
eux, sont au bloc d'état natif (`axion:state`), dans l'ordre de la definition.

### `axion:temperatures`

La température de ce qui chauffe (ADR-214 D6, D7), un `double` en kelvins par clé : `engine`, `thruster.<nom>` ou
`envelope.<nom>` (air chaud seulement : celle d'un gaz porteur est celle de l'air). Relue, elle est reposée avant le
premier pas de l'assembly : un moteur chaud relu reste chaud, un air chaud relu garde sa flottabilité, puis la
température suit de nouveau la physique. Celle d'une clé que la definition ne déclare plus reste. Une valeur non finie
ou négative ne se lit pas ; une autre est ramenée à 10 000 K. Clé optionnelle du schéma 8 : un lecteur d'avant la garde,
la réécrit et l'ignore (R-1710) — l'assembly y repart à la température de l'air.

### `axion:joint_commands`

La commande qu'`Assembly.joints().drive` tient sur le moteur d'un joint (ADR-216 D2, D4) : un compound par nom de joint,
qui porte en `double` les grandeurs commandées et elles seules — `target` (radians ou blocs, pour un servo), `speed`
(rad/s ou m/s), `max_force` (N·m ou N). Écrite tant que l'API en tient une, retirée sinon ; celle d'un joint que la
definition ne commande plus reste. Une valeur non finie ne se lit pas, un joint sans aucune valeur non plus ; au-delà des
paramètres `joint.<nom>.max_force` et `max_speed` de l'instance, la consigne s'y borne. Un renommage `joints` des
`migrations` la suit. La rampe d'un servo est à `axion:joint_motors`. Clé optionnelle du schéma 8 : un lecteur d'avant la
garde, la réécrit et l'ignore (R-1710) — le moteur y suit sa source ou sa definition.

### `axion:scale`

Le facteur d'échelle de l'instance (ADR-189), en `double` arrondi au millième : l'assembly est écrite à l'échelle de sa
definition multipliée par ce facteur, et son état — poses des corps secondaires, désalignement des joints, longueur des
attaches — est en blocs à cette échelle. Absente, elle vaut 1 ; à 1 elle n'est pas écrite. Une valeur qui n'est pas un
nombre de 0,1 à 10 se lit 1, et se dit au journal. C'est une clé optionnelle du schéma 6 : le format garde sa version, un
lecteur d'avant l'ignore (il la garde et la réécrit, comme toute clé qu'il ne comprend pas, R-1710) et rend l'instance à
l'échelle de sa definition — avec un état écrit à l'échelle `f`, ses corps secondaires s'y trouvent à une distance qui n'est pas
la leur : à ne pas lire avec une version qui ne connaît pas ADR-189.

**`axion:scale_cause`** (ADR-201 D3) : la cause de la dernière demande d'échelle — `axion:admin` pour `/axion scale`,
`axion:api` pour `Assembly.setScale(double)`, celle qu'un mod nomme par `setScale(double, String)`. Écrite dès qu'une demande
a changé le facteur, y compris un retour à 1 ; absente sinon. Une valeur qui n'a pas la forme `espace:chemin` se lit comme
l'absence, et se dit au journal. Clé optionnelle du schéma 6 : un lecteur d'avant la garde et l'ignore (R-1710).

### `axion:render_distance` et `axion:lod_bias`

La distance de dessin (en blocs, de 0 à 100 000) et le biais de LOD (de -2 à 3) que l'assembly règle pour elle seule
(ADR-194). Chaque clé n'est écrite que si la valeur est réglée ; absente, la section `render` de la definition vaut. Une
valeur illisible ou hors bornes se lit comme l'absence, et se dit au journal en nommant la clé. Clés optionnelles du
schéma 6 : le format garde sa version, un lecteur d'avant les garde, les réécrit et les ignore (R-1710).

### `axion:vmax`

Les vitesses maximales que des mods forcent par l'API (`Assembly.forceMaxSpeed`, ADR-211 D4) : une table dont chaque clé
est une cause `espace:chemin` et chaque valeur une vitesse en m/s, `double`, dans ]0 ; 299 792 458]. Écrite tant qu'une
cause force une vitesse, absente sinon. Une entrée dont la cause est mal formée ou la valeur hors domaine se lit comme
l'absence de cette cause, et se dit au journal en la nommant. Clé optionnelle : le format garde sa version, un lecteur
d'avant la garde, la réécrit et l'ignore (R-1710).

### `axion:dscale`

L'échelle des distances que des mods posent sur l'assembly par l'API (`Assembly.setDistanceScale`, ADR-207, précision du
2026-12-17, amendement A181, CAP-117) : une table dont chaque clé est une cause `espace:chemin` et chaque valeur une table
`{scale: double, axes: string, near: double, far: double}` — l'échelle de 1 à 10 000 (1 exempte l'assembly de l'échelle
de sa dimension), `horizontal` ou `all`, la bande `0 ≤ near < far` en blocs. Écrite tant qu'une cause pose un réglage,
absente sinon. Une entrée dont la cause est mal formée, les axes inconnus ou un nombre hors bornes se lit comme l'absence
de cette cause, et se dit au journal en la nommant. Clé optionnelle : le format garde sa version, un lecteur d'avant la
garde, la réécrit et l'ignore (R-1710).

### `axion:frozen` et `axion:freeze_causes`

Une assembly est figée tant qu'une cause tient (ADR-183). `axion:freeze_causes` est la liste de ces causes, des textes
`<espace de noms>:<chemin>` en minuscules, 256 caractères au plus, seize au plus — `axion:admin` pour `/axion freeze`,
`axion:api` pour `setFrozen(boolean)`, celle qu'un mod nomme. `axion:frozen` (byte 1) est écrit avec elles, pour une
version d'avant les causes. À la lecture, au plus 64 entrées sont lues ; une cause mal formée ou en double est
ignorée, et le surplus au-delà de seize aussi. Une assembly gardée figée dont aucune cause ne se lit — une sauvegarde
d'avant les causes — se relit figée par `axion:admin`. La cause d'un mod absent est gardée et tient :
`/axion freeze <cible> off <cause>` la retire. Clés optionnelles du schéma 6.

### `axion:atts`

Les attaches que l'assembly a posées (ADR-171 D7), une entrée par attache : `socket`, `kind`, `owner`, `length` (corde et
treuil), puis soit `anchor` (le bloc, trois entiers), soit `other` (UUID), `other_socket` et **`other_rev`** : la révision
de la definition de l'autre à laquelle `other_socket` est écrit (ADR-179). Au rétablissement, le nom suit les migrations de
l'autre depuis cette révision. Absente — une sauvegarde d'avant —, le nom se lit tel quel. Un treuil porte aussi
**`target`** (double, en blocs) quand une consigne donnée par `setWinchLength` tient encore : au rétablissement, le treuil
repart vers elle (ADR-171, précision du 2026-12-08). Absente, négative ou non finie, il n'y a pas de consigne.

### `axion:rev` et `axion:sha`

La révision (`revision` d'une definition du schéma 7, 1 sans) et l'empreinte du contenu de la definition à laquelle
l'état a été écrit (ADR-175 D3), réécrites à chaque sauvegarde. À la lecture :

- un état d'une révision antérieure à celle de la definition est mené jusqu'à elle par ses `migrations`, dont le `from`
  va de la révision gardée à la courante : elles **renomment** ce que l'état nomme — les corps et l'état des nodes
  (`nodes`), les joints (et les commandes de `joint_commands`), les variables et leurs sièges, les sockets des attaches, les paramètres des modificateurs, les
  réserves d'énergie (`stores`, schéma 8), les propulseurs (`thrusters`) et les charges portées (`loads`, ADR-217), les pattes et les allures d'un marcheur (`legs`, `gaits`, ADR-219) —, et
  rien d'autre ;
- un contenu qui a changé sans nouvelle révision, ou un état d'une révision plus récente, se restaure par nom (D2) et
  le dit une fois, en avertissement ;
- `axion:def` suit l'identifiant que la definition a pris : une definition qui en `replaces` une autre reprend ses
  assemblies sauvegardées, sauf si une definition porte encore l'ancien identifiant.

### `axion:nodes`

L'état que les actions et l'API ont posé sur les nodes (ADR-174 D3, ADR-190 D5) : un compound qui associe le **nom du
node** à un compound. La lecture rapproche par nom, une fois la definition compilée ; un nom que le modèle n'a plus est
gardé tel quel, sans effet (R-1710), et dit au journal (`E-7012`). Les clés d'un node, chacune facultative :

- **`hidden`** (byte, 0 ou 1) : le node est caché.
- **`emissive`** (float) : l'émission posée.
- **`color`** (liste de 3 floats) : la teinte posée.
- **`swap`** (string) : le nom du node montré à sa place. S'il a quitté le modèle, le remplacement tombe.
- **`causes`** (liste de strings, CAP-39, précision d'ADR-190 du 2026-12-10) : ce qui cache le node, dans l'ordre de la
  pose — `axion:action`, `axion:swap`, `<modId>:api` ou un `espace:chemin` qu'un mod a nommé ; seize au plus, absente
  d'un node montré. Une cause d'un mod absent est gardée et tient : `/axion nodes <cible> show <node> <cause>` la
  retire.

**Lecture sans confiance** : au plus 64 entrées de `causes` sont lues ; une cause mal formée ou en double est ignorée,
et le surplus au-delà de seize aussi. Un node gardé caché dont aucune cause ne se lit — une sauvegarde d'avant les
causes — se relit caché par `axion:action` ; par `axion:swap` si c'est un remplacement qui le cachait (il est remplacé,
ou c'est le remplaçant qu'aucun `swap_mesh` n'appelle), sans quoi le `swap_mesh` inverse ne le rendrait pas. Une cause
lisible cache le node, quoi que dise `hidden`. Clé optionnelle du schéma 6 : un lecteur d'avant garde `hidden` et le
node reste caché ; réécrivant le node, il perd la liste.

### `axion:vars`

À chaque variable de la definition déclarée `persist` (ADR-163 D2), son nom, une valeur `double`. Un booléen vaut 0
ou 1. À la lecture, une valeur que sa variable refuse désormais — la definition a changé ses bornes ou son type —
laisse la variable à son défaut, et se journalise ; jamais tronquée. Un nom que la definition ne déclare plus est
gardé tel quel (R-1710). Une entrée qui n'est pas un `double` est ignorée.

### `axion:params`

Les modificateurs posés sur les paramètres de l'assembly par l'API ou par `/axion params` (ADR-167 D7), dans l'ordre
de leur pose, actifs ou non : une liste de compounds `cause` (texte, `<espace de noms>:<chemin>`), `parameter`
(texte, le nom du paramètre), `operation` (texte : `add`, `multiply_base` ou `multiply_total`) et `amount` (`double`).
Les modificateurs qu'une definition déclare et ceux des contrôleurs ne sont pas gardés : ils se recalculent.

À la lecture, chaque modificateur se repose dans son ordre, par la règle de l'API : un NBT ne fait pas foi. Celui que
les bornes de la definition refusent désormais, ou qui vise un paramètre qu'elle n'a plus, reste posé mais inactif et
se journalise (`E-7011`) ; il n'est pas jeté. Une entrée illisible — un champ manquant, une opération inconnue, une
cause mal formée, une quantité non finie — est ignorée, et une cause de l'espace de noms `axion`, réservé au moteur,
écartée.

### `axion:energy`

Le contenu des réserves d'un véhicule dont la definition déclare `energy` (ADR-176 D3, ADR-182 D6) : un compound
`{ nom de la réserve : double }`, chacun dans l'unité de sa réserve, tel que le natif l'a rapporté. Au schéma de
definition 7, les noms sont `fuel` (litres) et `battery` (unités de charge) ; au schéma 8, ceux d'`energy.stores`, plus
`battery`. Une valeur non finie ou négative vaut zéro, et la capacité de la definition borne le reste : un NBT ne fait pas
foi. Une réserve que la sauvegarde n'a pas naît pleine ; celle que la definition n'a plus est gardée telle quelle à la
sauvegarde suivante (R-1710) et dite une fois au journal (`E-7012`). Les migrations de renommage des `stores` (ADR-175 D3)
renomment les clés. Une assembly relue avec cette clé envoie son énergie au natif (`SET_ENERGY`) avant son premier pas ;
sans elle, elle naît pleine. Le schéma NBT reste à 6 : la clé est optionnelle, et un build qui l'ignore la garde à la
réécriture.

### `axion:wheels`

L'usure du pneu de chaque roue d'un véhicule (ADR-176 D4, CAP-38) : un compound qui associe le **nom de la roue** — le
`node` de son entrée dans `wheels` — à un `double` de 0 à 1. Une roue dont le pneu est neuf n'y figure pas. Une valeur
absente, non finie ou négative vaut zéro, et au-delà de 1 elle vaut 1 : un NBT ne fait pas foi.

La lecture rapproche par **nom**, jamais par rang : une roue ajoutée, retirée ou réordonnée ne décale pas les autres. Une roue
nouvelle naît à 0 ; une entrée dont la definition n'a plus la roue est gardée telle quelle à la sauvegarde suivante (R-1710)
et dite une fois au journal (`E-7012`). Les migrations de renommage des `nodes` (ADR-175 D3) renomment ses clés. Une
assembly relue avec cette clé envoie l'usure au natif (`SET_WEAR`) avant son premier pas ; sans elle, ses pneus sont neufs.
Le schéma NBT restait à 6 : la clé est optionnelle, comme `axion:energy`.

### `axion:retractions`

La position de l'escamotage de chaque roue qui n'est pas sortie (CAP-100, ADR-228) : la clé est le `node` de son entrée de
`wheels`, la valeur un `double` de 0 (sortie) à 1 (rangée). Une valeur non finie se lit 0, une valeur hors bornes est
ramenée à la plus proche. Une roue que la definition n'a plus est dite une fois (`E-7012`) et gardée ; une roue renommée par
`renames` garde sa position. Une version qui ne connaît pas la clé la garde telle quelle (R-1710) et rend les roues sorties :
le schéma reste 9.

### `axion:thrusters`

Le niveau suivi de chaque propulseur **direct** d'un véhicule (ADR-204 D8, CAP-38) : un compound qui associe le **nom du
propulseur** — son `name` dans `propulsion.thrusters` — à un `double` de -1 à 1, la part de `max_thrust` qu'il donne, divisée
par `reverse` en poussée inverse : l'état que le natif tient et que `SET_THRUSTERS` lui rend avant le premier pas, si bien
qu'une assembly relue en vol repart à la poussée qu'elle avait. Une valeur non finie vaut zéro, une valeur hors de [-1, 1] y
est ramenée : un NBT ne fait pas foi. Un propulseur mené par l'arbre n'y figure pas : sa poussée suit le moteur, qui ne se
sauve pas, et repart à l'arrêt.

La lecture rapproche par **nom** : un propulseur nouveau naît éteint ; une entrée dont la definition n'a plus le propulseur
est oubliée et dite une fois au journal. Les migrations de renommage `thrusters` (ADR-175 D3, schéma de definition 12)
renomment ses clés. Une sauvegarde au schéma 6 se lit sans changement, ses propulseurs éteints : la migration du 6 au 7 ne
change que `axion:v`.

### `axion:ctrls`

Les contrôleurs de véhicule que l'API a attachés à l'assembly (ADR-167 D7, D9), dans l'ordre de l'attache : une liste
de textes, chacun l'identifiant d'un contrôleur (`<espace de noms>:<chemin>`), huit au plus. Ceux que sa definition
nomme (`vehicle.controllers`) n'y sont pas : ils découlent d'elle.

À la lecture, un contrôleur qu'aucun mod n'enregistre plus reste attaché mais inactif, et se journalise (`E-7011`) :
son mod revenu, il reprend ; il n'est pas jeté (CAP-38). Une entrée illisible — pas un texte, un identifiant mal formé
ou de plus de 256 caractères, un doublon — est ignorée, et au-delà de huit le reste aussi.

### `axion:deform`

L'instantané de déformation que le natif écrit (`axion_deform_snapshot_write`), version 2, **portée 2 : relu par nom**. Les
nombres sont en little-endian.

```text
en-tête         version u8 = 2 | portée u8 = 2 | nombre de régions u16
par région      index u16 | résolution u8 x 3 | pas de quantification f32 | drapeaux u8 | dernière séquence u32
                | longueur de la trame u32 | empreinte du nom u64 | trame zstd
```

- **L'empreinte du nom** est le FNV-1a 64 bits du nom de la région dans la definition (`DefinitionIds.hash`). À la
  lecture, une région se retrouve **par son nom**, non par son rang : une definition qui réordonne ou retire des régions
  garde les champs de celles qui restent. Une région sauvegardée que la definition n'a plus est laissée de côté, comptée
  et dite (`E-7013`) ; une région nouvelle repart de zéro. `rename.regions` des `migrations` réécrit l'empreinte d'une région
  renommée, pour que son champ la suive (CAP-38).
- **Le masque** est celui des cellules déchirées (`TORN`) de la région, à la suite des nœuds dans la même trame zstd, absent d'une région qui n'en a pas (drapeau `TORN` éteint). Le même octet
  de portée, à 0 ou 1, sert le réseau : cet instantané-là se relit par rang et refuse un nom qui n'est pas celui de la région
  (ADR-241 D2, partagé avec le réseau).
- **Une résolution ou un pas différents** — la definition a changé depuis la sauvegarde — ne se refusent pas et ne se
  tronquent pas : le champ est ré-échantillonné **une fois**, en mètres, requantifié au pas de la région (ancrés à zéro), et
  la lecture le dit (`E-7013`, `axion.deform.restore_resampled`). Un champ qui ne donnerait pas un état possible est rejeté,
  compté (`axion.deform.restore_rejected`), et la région repart de zéro (R-1701, ADR-241 D3).
- **Rien ne s'écrit sous une résolution plus basse** (R-1701) : si l'état sauvegardé dépasse
  `persistence.max_bytes_per_assembly`, l'écriture se fait en entier et le dit (`E-1750`, une fois par assembly).
- Illisible — enveloppe tronquée, version inconnue —, le champ entier est ignoré et dit (`E-1751`) : l'assembly repart
  intacte, et la clé reste dans le NBT, que la sauvegarde suivante réécrit.

### `axion:parts`

L'état de dommage de chaque part, **par nom de part** (CAP-38) : un compound par part, que Java range au rang qu'elle a dans
la definition à la lecture.

| clé | type | sens |
|---|---|---|
| `stage` | byte | l'étape : 0 intacte, 1 éraflée, 2 endommagée, 3 gravement, 4 détruite, 5 détachée |
| `health` | float | les points de santé restants, de 0 à la santé de la part |
| `structure` | double | l'énergie de structure reçue, en joules, **en nombre complet** |
| `surface` | double | l'énergie de surface reçue, en joules |

L'état est celui que le natif tient, rendu tel quel : il ne passe ni par une commande de santé, ni par l'hystérésis des
étapes. Une part que la definition n'a plus n'est pas relue et reste dans le NBT ; une entrée aux valeurs impossibles (étape
au-delà de 5, santé ou énergie négative ou non finie) est laissée de côté et dite. `rename.parts` des `migrations` renomme
les entrées. Les actions d'étape ne se rejouent pas à la relecture : leurs effets — nodes cachés, variables, joints, sièges —
sont déjà dans la sauvegarde.

### `axion:seats_off`

La liste des noms des sièges qu'une étape de part a condamnés (ADR-236 D12) ; ceux que la definition ne nomme plus restent.
`rename.seats` des `migrations` renomme les entrées.

### `axion:placer`

L'UUID du joueur qui a posé le véhicule, par l'objet ou par `/axion spawn` (ADR-241 D7) : **le poseur seulement**, ni clé, ni
propriété, ni droit. Absente d'un véhicule apparu sans joueur.

### `axion:initial`

`1` tant que l'état de départ de la definition (`initial_state`, schéma 20, CAP-129) n'a pas été donné à l'assembly : posée
à sa naissance, retirée quand le corps natif l'a reçu. Une assembly relue sans elle n'a rien à recevoir.

### `axion:custom`

Une map CBOR de longueur définie : à chaque espace de noms de mod (`[a-z0-9_.-]+`, chaîne de texte), une
chaîne d'octets que le mod encode comme il veut ; AXION n'en lit pas le contenu (ADR-153 D7). Les clés
sont écrites triées, et la table n'est réencodée qu'après une écriture : relue puis sauvegardée sans
changement, elle garde ses octets. Taille plafonnée par `persistence.max_custom_bytes` (16 KiB par
défaut, `CONFIGURATION.md`) ; une table lue au-delà d'un plafond baissé depuis reste intacte. Une table
illisible est gardée telle quelle, en lecture seule.

### Versions

| `axion:v` | Ce qu'en fait AXION |
|---|---|
| absente, ou inférieure à 2 | entité inerte, octets intacts : aucune version d'AXION ne l'a écrite |
| 2 | migrée en 3 (T-434) : `axion:v` passe à 3, `axion:def`, `axion:rot` et toute autre clé gardées ; aucun état inventé, l'assembly repart de sa pose de repos, à vitesse nulle, endormie ; puis en 4 |
| 3 | migrée en 4 : `axion:v` passe à 4, toute clé gardée ; ses variables repartent de leur défaut ; puis en 5 |
| 4 | migrée en 5 : `axion:v` passe à 5, toute clé gardée ; aucun modificateur posé ; puis en 6 |
| 5 | migrée en 6 (ADR-175 D1) : `axion:v` passe à 6, toute clé gardée ; aucun nom inventé — la restauration nomme ses corps d'après l'asset chargé (le node de chacun) et rapproche ses joints par rang, seulement si leur nombre n'a pas changé, et le dit (`E-7012`) |
| 6 | migrée en 7 (ADR-204 D8) : `axion:v` passe à 7, toute clé gardée ; ses propulseurs repartent éteints ; puis en 8 |
| 7 | migrée en 8 (ADR-216 D4) : `axion:v` passe à 8, toute clé gardée ; ses moteurs de joints repartent de la position de leur joint ; puis en 9 |
| 8 | migrée en 9 (ADR-219 D8, T-1175) : `axion:v` passe à 9, toute clé gardée ; un marcheur repart de son repos |
| 9 | migrée en 10 (ADR-241) : `axion:v` passe à 10, toute clé gardée ; ses parts repartent de la pleine santé, sans champ de déformation, son état de départ n'est pas rejoué |
| 10 | lue |
| supérieure à 10 | entité inerte, octets réécrits à l'identique (T-433) |

Le schéma 2 ne portait que `axion:v`, `axion:def` et `axion:rot`.

### Clés réservées

Les autres clés de 22.2 — `axion:links`, `axion:wear`, `axion:decals`,
`axion:dangling`, `axion:attach`, `axion:repair`, `axion:power` — viennent avec leur composant, chacune
avec sa hausse de version et sa migration (ADR-153 D1). Jusque-là, une entité qui les porte les garde.

## 2. Le registre du monde : `axion_registry`

L'unique `SavedData` d'AXION, `data/axion_registry.dat` dans le dossier du monde. Vanilla le garde même
quand le monde est joué sans AXION. Il porte le jeton du journal latéral, une chaîne sous la clé
`journal_token` (§3.3). Son absence n'empêche rien : un jeton neuf est tiré.

## 3. Le journal latéral

### 3.1 Emplacement

```text
<monde>/axion/journal/assemblies.<n>.journal   segments, lus dans l'ordre de n
<monde>/axion/journal/monde.jeton              jeton du monde, texte UTF-8
<monde>/axion/journal/restaurations.log        rapport des restaurations
```

`<monde>` est le dossier du niveau. Le journal **suit le monde** : copié, sauvegardé ou supprimé avec lui
(ADR-241 D10). Les versions d'avant le rangeaient sous `<gameDir>/axion/world/<worldId>`.
`worldId` : les 16 premiers chiffres hexadécimaux (minuscules) du SHA-256 de la suite d'octets « chemin canonique du dossier
du niveau en UTF-8, un octet 0, graine en décimal ASCII » ; ce journal-là n'est plus lu, et un avertissement nomme le
dossier qui existe encore. Rien n'est copié ni supprimé automatiquement : le journal n'est qu'un filet de sécurité.

### 3.2 Segment

```text
en-tête         magic "AXJL" (4 octets ASCII), puis version u16 = 1
enregistrement  type u8 | longueur u32 | contenu | crc u32
```

- Le CRC est un CRC-32C du type, de la longueur et du contenu ; tous les nombres sont en little-endian.
- **Types** : `1 : PUT`, `2 : REMOVE`.
- **Contenu d'un `PUT`** : UUID (`i64` des bits de poids fort, puis `i64` des bits de poids faible),
  longueur `u16` puis octets UTF-8 de l'identifiant de dimension, position `f64[3]`, definition `i64`,
  longueur `u32` puis blob. Le blob est le NBT binaire non compressé (`NbtIo.write`) des clés `axion:*`
  de l'entité, tel que décrit au §1.
- **Contenu d'un `REMOVE`** : l'UUID seul, 16 octets.
- **Lecture.** Un `PUT` plus récent remplace le précédent de la même assembly ; un `REMOVE` l'efface. Un
  enregistrement au CRC faux est ignoré et compté ; une fin tronquée arrête la lecture du segment, ce qui
  précède reste lu. Un segment à l'en-tête illisible est renommé `.corrupt` et ne compte plus.
- **Écriture.** Une session écrit dans un segment neuf, créé à sa première écriture. Le compactage, au-delà
  d'un plancher de 1 048 576 octets, quand les enregistrements vivants tombent sous la moitié des octets,
  écrit les vivants dans `assemblies.<n>.journal.tmp`, le force sur le disque, le renomme, puis supprime
  les anciens segments. Au plafond `persistence.journal_max_bytes`, les entrées les plus anciennes sont
  évincées, chacune journalisée avec son UUID (R-1747).

### 3.3 Jeton

`monde.jeton` recopie le jeton de `axion_registry`. Au démarrage, un journal au jeton différent appartient à
un autre monde de même chemin et de même graine : son dossier est renommé `<worldId>.ecarte-<ms>`, signalé,
et rien n'en est restauré. Un journal sans jeton adopte celui du monde.

### 3.4 Rapport

Chaque restauration ajoute une ligne à `restaurations.log` :

```text
<instant ISO-8601> restaurée <uuid> definition <definition en hexadécimal> <dimension> <x> <y> <z>
```

Le journal n'est qu'un filet de sécurité : tant que l'entité existe, son NBT fait foi (R-1745). Les options
qui le règlent sont dans `CONFIGURATION.md`, section `[persistence]`.

## 4. Les données d'un joueur assis

Dans les données persistantes de Forge d'un joueur (`ForgeData`, sauvées avec son fichier `playerdata`), AXION pose deux
clés tant que le joueur est assis dans une assembly (ADR-158, décision de Killian du 2026-11-09), et les retire à sa
descente. Minecraft sauve le joueur avant de le faire descendre à la déconnexion : le fichier les garde, et son retour
le rassoit.

- **`axion:seat`** (string) : le nom du siège.
- **`axion:seat_assembly`** (UUID) : l'assembly.

À la reconnexion, le siège est rendu pendant 10 s, le temps que l'assembly se charge : le siège de ce nom s'il est
libre, sinon le premier libre ; rien si le joueur a bougé de plus de 2 blocs ou si l'assembly n'est pas là. Les deux
clés sont retirées dans tous les cas.

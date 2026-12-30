# Plateaux, ponts et ascenseurs

Une assembly **arrête** ce qui la heurte et **porte** ce qui repose sur elle ([ADR-178](../../decisions/ADR-178.md), CAP-14) : un joueur
se tient debout sur un plateau qui roule, un ascenseur monte ceux qu'il porte, un cochon ne traverse plus un conteneur. Rien n'est à
écrire dans la definition : la collision lit ses colliders.

## Ce qui se passe

- **La collision** suit vanilla : la boîte de l'entité glisse le long de la surface heurtée, monte une marche de la hauteur de vanilla
  (0,6 bloc) depuis le sol, et repose dessus « au sol ». Sur une pente qu'on marche (moins de 45°), on ne glisse pas : un plateau qui
  penche dans un virage ne se vide pas.
- **Le support** naît quand une chute est arrêtée par une surface qu'on marche (à moins de 45°), meurt quand on saute, quand on quitte le
  bord ou qu'on se pose sur un bloc. On ne repose que sur une assembly à la fois.
- **La vitesse du corps ne fait lâcher personne** : en chute libre, lancé vers le haut ou de côté, ce qu'il porte garde sa place. Il
  n'y a pas de vitesse limite à régler (éprouvé jusqu'à 80 m/s).
- **Un bloc arrête ce qu'un corps emporte** : un mob dont la tête heurte une poutre reste devant, et le véhicule file sans lui.
- **Le transport** : le joueur reste à sa place sur le corps qui le porte, et tourne avec lui. Quand il le quitte en l'air (saut, bord),
  il garde la vitesse horizontale que le plateau lui donnait. Le serveur le porte à la pose que son client dessine, pour ne ni le renvoyer
  en arrière ni le compter « en train de voler ».
- **La poussée** : une assembly qui avance dans un joueur l'en sort, à 10 m/s au plus (`physics.push_speed_max`), sans le mettre dans un
  bloc : coincé contre un mur, il reste contre le mur et le journal du client le dit. Un joueur pèse 80 kg
  (`physics.player_proxy_mass`) : ce qui le heurte garde de l'élan, au lieu de s'arrêter net comme contre un mur.
- Les autres entités (mobs, objets) sont arrêtées et portées au serveur. Portées, un être vivant pèse **son volume**
  (`physics.entity_density` : un cochon 91 kg, un cheval 390, [ADR-210](../../decisions/ADR-210.md)), le reste pèse comme un
  joueur (`physics.player_proxy_mass`) : un véhicule chargé accélère moins vite, sans être arrêté, et un animal lourd charge
  sa suspension.
- **Le poids va au corps qui porte**, quel qu'il soit : debout sur un bras articulé, sur un pont ou une plateforme qu'un joint
  relie au véhicule, on l'abaisse de ce que son ressort, son moteur ou son contrôleur permettent, et il remonte quand on descend.
  Tant que le serveur reconnaît le support, le poids pèse, même si la place qu'il connaît flotte d'un rien au-dessus du corps (un
  joueur jugé sur une pose en retard) : la physique la pose sur le corps. Il pèse sans à-coups : un corps penché tient
  le joueur par le coin d'amont de sa boîte, et c'est la vitesse de ce coin que la physique lui donne ; le corps se pose sous
  lui, au lieu de rebondir sans fin quand il tourne.
- **Chez le conducteur** : sa prédiction voit un passager debout ou un mob porté à sa place sur le véhicule, avec son poids,
  comme le serveur.
- Un mob porté à côté d'un joueur porté, sans le toucher, ne le repousse pas quand le véhicule roule : leurs boîtes se comparent
  à la même pose.
- **Vu par les autres** : le serveur dit à chaque client qui une assembly porte, et à quelle place sur elle. Un autre joueur voit un
  passager debout, un mob ou un objet à cette place sur le véhicule **tel que lui le voit**, sans que ses jambes marchent s'il ne
  bouge pas ; un joueur ou un mob descendu rejoint sa position en un cinquième de seconde. La place d'un joueur est celle que
  son propre jeu envoie, vérifiée par le serveur contre sa position ; non confirmée, celle du serveur la remplace, et peut
  glisser le long du véhicule (`/axion carry` les compte). Celle d'un mob ou d'un objet vient du serveur.

## Une cabine qu'on habite

Un train, un avion, une cabine : on s'y tient **debout** pendant le trajet, on y **marche**, on s'y **assoit**, et on n'en sort que par
une **porte ouverte** ([ADR-222](../../decisions/ADR-222.md), CAP-118). Rien de plus à écrire que ce que la page décrit déjà :

- **Debout.** Parois, toit, plancher et **vitres** sont des colliders pleins. Une vitre transparente à l'image arrête quand même :
  l'image (`<nom>_vue`) et la collision (`<nom>_collideur`) sont deux nodes. Un joueur debout est porté par la voiture où il se tient,
  passe d'une voiture à l'autre par le soufflet, et reste à l'intérieur à l'accélération, au freinage et dans une courbe.
- **La porte est un corps.** Un vantail avec son collider, sur un joint `prismatic` qu'une variable commande :

  ```json
  "joints": [{ "name": "coulisse", "type": "prismatic", "a": "cabine", "b_node": "porte", "axis": [0, 0, 1], "limits": [0.0, 1.2],
    "motor": { "target": 0.0, "stiffness": 20000, "damping": 2000, "max_force": 4000, "max_speed": 3.0,
               "command": { "target": { "source": "var.porte", "scale": 1.2 } } } }]
  ```

  Fermé, le vantail ferme l'ouverture à la limite de la paroi ; ouvert, l'ouverture est libre et le joueur debout sort. Percer la
  paroi d'une ouverture et la fermer par le vantail, plutôt que de poser un vantail sur une paroi pleine : sinon rien ne s'ouvre.
  Laisser au moins la hauteur du joueur (1,8 bloc) sous le linteau, et un peu plus : une boîte qui touche juste le linteau se
  coince.
- **Assis.** `exit_when` sur un siège (schéma 18) : la descente **voulue** — le sneak — n'est acceptée que si la variable est dans ses bornes.

  ```json
  { "name": "voyageur", "node": "siege_3", "exit_offsets": [[0.0, -0.4, -1.0]],
    "exit_when": { "variable": "portes", "min": 0.5, "message": "monmod.train.portes_fermees" } }
  ```

  Sinon le joueur reste assis, le message s'affiche (par défaut « Sortie fermée : impossible de descendre pour l'instant. », clé
  `axion.seat.exit_blocked`) et la descente n'est pas retentée avant une seconde environ. Au moins une borne ; `min` ≤ `max` ;
  une variable de l'assembly, pas une variable par siège. Les `exit_offsets` d'un siège sont dans **son** repère : `z` positif va
  vers le dossier, `y` est vertical à partir du node du siège.
- **Actionner un bouton sans se lever.** `buttons` sur un siège (schéma 18) nomme les nodes que son occupant actionne de sa place :

  ```json
  { "name": "voyageur", "node": "siege_3", "buttons": ["bouton_ouvrir", "bouton_fermer"] }
  ```

  Chaque node nommé porte une `interaction` (ou un siège, pour en changer) ; un nom inconnu, en double, ou qui ne porte rien refuse
  la definition en citant le chemin. Le clic droit suffit : le client vise le bouton même quand Minecraft ne viserait pas le véhicule
  que le joueur chevauche — l'œil d'un siège ouvert ou d'un toit sort de la boîte du véhicule —, puis le serveur refait la visée :
  la portée du joueur, une paroi devant le bouton et la liste du siège y comptent. Tout autre clic reste au jeu : poser un bloc,
  manger, viser dehors.

  La liste **remplace** ce que Minecraft laisse atteindre. Sans `buttons`, un passager enfermé dans sa voiture clique tout ce que son
  regard touche à portée, un passager à l'air libre rien ; avec, exactement ces nodes ; `[]`, aucun. Un joueur debout n'est pas
  concerné. Un bouton se fait d'un node visible et d'un collider qui dépasse de la paroi, à moins de 3 blocs de l'œil.
- **Jamais enfermé.** Seule la descente voulue se juge. Une éjection (`Assembly.eject`), la mort, une téléportation, un siège
  détruit ou détaché ne se refusent jamais. Le siège du conducteur se déclare sans condition tant qu'on ne la demande pas.

L'exemple de l'essai est `axion:test/habitacle/cabine`, généré par `tools/assets/essai_habitacle.py` ; ses GameTests
(`HabitacleGameTests`) tiennent debout un joueur contre chaque paroi, le toit, le plancher et la porte fermée, le font sortir par
la porte ouverte, et refusent puis acceptent la descente d'un joueur assis.

Un corps mobile emporte ce qui tient **sur** lui : un joueur, un mob ou une caisse debout sur le marchepied d'un vantail, sur une
rampe qui s'incline ou sur une plateforme qui monte la suit ([Des portes, des rampes, des plateformes](#des-portes-des-rampes-des-plateformes)).

**Ce qui n'y est pas.** Le joueur pris dans l'ouverture quand le vantail se ferme n'est pas éprouvé. Ouvrir la porte au clic ou à la touche est la variable
qu'on commande : une liaison de siège, une interaction ou l'API, au choix du créateur.

## Tapis et convoyeurs

Une assembly peut **entraîner** ce qui la touche sans bouger elle-même : un tapis roulant, un convoyeur, un escalator
([ADR-216](../../decisions/ADR-216.md) D5, `schema: 18`). La surface se déclare sur un node qui porte un collider :

```json
"moving_surfaces": [ { "name": "tapis", "node": "belt", "velocity": [0, 0, -2], "max_angle": 0.79,
                       "command": { "source": "var.marche" } } ]
```

`velocity` est la vitesse de la bande en blocs par seconde, dans le repère du node, pour une commande de 1 ; seules les
faces dont la normale est à moins de `max_angle` du +Y du node entraînent. La commande, lue à sa source à chaque tick et
bornée à [−1 ; 1], met la vitesse à l'échelle (−1 : à l'envers ; sans `command`, la bande tourne toujours). Les
caisses, les assemblies et les véhicules à roues posés dessus suivent la bande ; une commande qui change réveille ce qui
dort dessus. Les sources `surface.tapis.speed` et `surface.tapis.travel` font défiler une texture ou des marches.

**Les joueurs, mobs et items** posés sur la bande la suivent aussi (ADR-216 D7) : `vitesse × 1/20 s` à chaque tick en plus
du corps, arrêtés par les blocs et les assemblies — le tapis ne pousse personne dans un mur. Un joueur marche à
contresens, et garde l'élan de la bande s'il saute. `carry: false` arrête sans rien entraîner. L'exemple livré
`axion:example/conveyor` (huit blocs, trois boutons qui posent la variable de la bande, deux tambours qui tournent avec
`surface.bande.travel`) montre le tout ; le détail et les limites sont dans le guide
[Physique](../PHYSICS.md#surfaces-mobiles) et [ses exemples](../PHYSICS.md#trois-exemples-livres-pelleteuse-grande-roue-convoyeur).

## Des portes, des rampes, des plateformes

Un corps sur joint commandé porte sans rien déclarer de plus : le portage suit le **corps** sous les pieds, pas l'assembly.
L'exemple `axion:example/loading_dock` ([ADR-216](../../decisions/ADR-216.md), amendement A260) les réunit sur un quai `static` que
rien ne déplace, chacun mené par une variable de 0 à 1 et deux boutons du pupitre :

| Corps | Joint | Ce qu'il montre |
|---|---|---|
| `plateau` | `prismatic`, 0 à 3 blocs, 1 bloc/s | un joueur, un mob et une caisse montent avec lui et redescendent sans le quitter |
| `porte` | `revolute` vertical, 0 à 1,4 rad, 0,7 rad/s | celui qui se tient sur son marchepied tourne avec elle |
| `rampe` | `revolute` horizontal, −0,28 à 0 rad, 0,25 rad/s | ce qu'elle porte s'incline avec elle et se relève |

```json
"joints": [ { "name": "plateau", "type": "prismatic", "a": "quai", "b_node": "plateau", "axis": [0, 1, 0], "limits": [0.0, 3.0],
  "motor": { "target": 0.0, "stiffness": 400000, "damping": 40000, "max_force": 60000, "max_speed": 1.0,
             "command": { "target": { "source": "var.plateau", "scale": 3.0 } } } } ]
```

- `max_force` doit porter le corps **et** sa charge : ici 60 000 N pour 600 kg, soit 5 900 N de poids à vide.
- Garder `max_speed` modérée : c'est elle qui fait un mouvement régulier, pas la raideur.
- Laisser passer ce qui tourne : un marchepied trop près d'une dalle la heurte, et le servo pousse jusqu'à `max_force`.
- Un joueur qu'un mod téléporte hors d'un plateau en marche reste où il est envoyé : au-delà de `net.carry_tolerance`, le client
  lâche son support.
- Plier une porte par un choc ou la gripper se déclare par les étapes de dommage de sa pièce (action `jam_joint`, voir [Les chocs
  et le dommage](../DAMAGE.md)) ; l'arracher n'y est pas encore : le détachement par dommage est du jalon M7.

## Une assembly qui ne porte rien

Une porte de hangar arrête, mais n'a pas à emporter celui qui s'y appuie : au schéma 7,

```json
{ "schema": 7, "asset": "monmod:models/porte.glb", "kind": "vehicle", "carry": false }
```

La collision reste ; aucun support ne naît sur elle.

## Pour un mod

```java
// Ce qu'une assembly porte, au serveur.
List<Entity> portes = assembly.carried();

// Chaque montée et chaque descente.
registrar.registerCarryListener(new CarryListener() {
    @Override
    public void carried(Assembly assembly, Entity entity) { /* ... */ }
});
```

Une entité reste dans `carried()` tant que sa place sur le corps ne change pas, quelle que soit la vitesse du corps. Elle en sort quand elle
saute ou est projetée, quitte le bord, se pose ailleurs, s'assoit, quand la face sous elle penche de plus de 45°, quand
l'assembly est rechargée avec une autre definition ou quitte le monde — et quand **l'une ou l'autre est téléportée** :
`Assembly.teleport` laisse sur place ce qui n'est pas assis. Pour l'emmener, un mod téléporte aussi l'entité, à la même place :

```java
Vec3 place = entity.position().subtract(assembly.entity().position());
assembly.teleport(new Transform(arrivee, rotation, new Vec3(1, 1, 1)), true); // la même rotation qu'avant
entity.teleportTo(arrivee.x + place.x, arrivee.y + place.y, arrivee.z + place.z);
```

Elle est portée de nouveau dès son tick suivant ; l'écouteur reçoit `dropped`, puis `carried`. Pour lancer aussi l'assembly, appeler
`setLinearVelocity` au tick **suivant** : `reset = true` efface une vitesse imposée au même tick.

## Voir ce qui se passe

- `/axion carry` liste, au serveur, qui est porté, par quelle assembly, sur quel corps, et à quel retard.
- `/axion debug supports on` relie, en turquoise, la place du joueur porté à l'origine du corps qui le porte.
- `/axion metrics export client` donne le temps que le portage prend au fil principal du client, cumulé depuis le lancement :
  `axion.carry.client_tick_ns` (joueur et autres entités reposés à chaque tick), `.client_frame_ns` (posés à la pose dessinée
  à chaque image) et `.client_collide_ns` (collision des entités contre les assemblies).

## Les réglages

| Clé | Défaut | Rôle |
|-----|--------|------|
| `physics.player_carry` | `true` | tout ce qui précède ; `false` rend le jeu d'avant |
| `physics.push_speed_max` | `10` | la vitesse à laquelle une assembly repousse un joueur, en m/s |
| `physics.player_proxy_mass` | `80` | la masse du joueur pour la physique, en kg ; `0` : un mur |
| `physics.entity_density` | `125` | la densité d'un autre être vivant, en kg par m³ de sa boîte ; `0` : un mur, et la masse d'un joueur quand il est porté |
| `physics.carry_max_entities` | `64` | le plafond d'entités, hors joueurs, portées par une assembly |
| `net.carry_tolerance` | `0.25` | l'écart auquel le serveur reconnaît un joueur sur une assembly, en blocs |

## À savoir

- Le transport d'un joueur a été éprouvé en solo, et sur un serveur dédié avec un joueur en survie : vingt secondes debout sur un
  véhicule conduit en cercle jusqu'à environ 9 m/s, 100 ms de latence dans chaque sens, sans correction du serveur. Ce qu'un
  second joueur voit du porté a été éprouvé à deux, avec une gigue de 0 à 100 ms (dérive dessinée : 0,008 bloc).
- `carry` se déclare dans la definition : il ne se change pas assembly par assembly en jeu.

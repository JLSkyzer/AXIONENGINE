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

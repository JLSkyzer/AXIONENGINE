# Rendre un modèle déformable : ce que la compilation produit

Cette page dit ce que la compilation d'un modèle écrit pour la déformation et la structure, ce que tu peux y régler, et comment le lire. Elle
suit [Les modèles 3D](ASSETS.md) : un modèle compilé porte, en plus de sa géométrie, **les régions de déformation, les poids de ses sommets, les ancrages, les
liaisons de ses enveloppes de collision et le réseau qui tient ses pièces entre elles**. Rien de tout cela ne se calcule en jeu : c'est fait une fois, à la
compilation, et c'est le même pour le serveur et pour les clients.

## Sans rien annoter

Un GLB brut d'une carrosserie devient déformable avec des défauts raisonnables. La compilation :

1. **découpe le modèle en pièces** : chaque node qui porte de la géométrie, le plus haut de sa branche, est une pièce ;
2. **couvre chaque pièce d'une région** : une boîte orientée qui l'entoure, et une grille de nœuds (un *lattice*) dont la maille suit l'épaisseur — une tôle
   mince reçoit une grille fine dans son plan, un bloc plein une grille plus grossière ;
3. **donne un poids à chaque sommet** : 255 (pleinement déformable) au cœur d'une pièce, 0 sur ses bords soudés à une autre ;
4. **ancre** les nœuds **là où une pièce voisine la touche** (à `structure.max_gap` près), pas la face entière : une glissière est tenue devant ses deux
   poteaux et plie entre eux. Une pièce prise de partout n'est jamais figée par ses voisines : seul toi peux la figer (`anchor_faces`, `no_deform`) ;
5. **lie les points des enveloppes de collision** au lattice de leur pièce, pour que les colliders suivent la déformation ;
6. **relie les pièces entre elles** par des liaisons dont la capacité de rupture vient de l'aire de contact et d'un matériau générique.

Le résultat se lit avec la commande `inspect` de l'outil en ligne de commande (les valeurs ci-dessous sont d'illustration) :

```text
[DEFM] 1488 octet(s)
        3 région(s), 24 liaison(s) d'enveloppe, 0 nœud(s) de couture
        - capot : lattice 9×2×6, épaisseur 0.0100 m, max_disp 0.2250 m (plafond 0.2250 m)
[STRC] 304 octet(s)
        3 part(s), 2 liaison(s)
        - part 0 — part 1 : capacity 9300.0 J, tensile 4.0e7 N, shear 2.4e7 N, torque 4.2e6 N·m
```

Les valeurs que la compilation **estime** (capacité, résistance, bras de levier) sont écrites en clair : tu peux les juger, et les remplacer si une pièce
réelle est plus faible ou plus solide.

**Une pièce ne se cabosse pas ?** `inspect` dit, région par région, combien de nœuds sont ancrés (« 15 nœud(s) ancré(s) sur 72 »). Tous ancrés : tes `anchor_faces`
la figent, et la compilation t'en avertit. Peu ou pas d'ancrages : regarde plutôt son matériau (`axion:sheet_metal` se marque, l'acier plein non) et son `max_disp`.

## Une pièce mince plie plus que son épaisseur

Le déplacement maximal d'une région (`max_disp`) est plafonné à **la moitié de la plus petite dimension de sa boîte** (R-1211). Pour une tôle, la
plus petite dimension est son épaisseur : un capot de 1 cm ne se creuserait plus que de quelques millimètres. AXION compte donc, pour une **coque**
(`mode: shell`), la plus petite dimension **du panneau** : le plafond d'un capot de 1,2 m × 0,9 m est de 0,45 m, pas de 5 mm. C'est un choix de
conception : une tôle qui s'enfonce de dix centimètres reste une tôle.

Une grande pièce que le compilateur découpe en tuiles garde le plafond de la **pièce entière** : ses tuiles ne la rendent pas plus raide. Il s'arrête seulement à la moitié du plus
grand côté d'une tuile.

## Annoter pour contrôler

Les annotations ne servent pas à *activer* : elles servent à **régler**. Toutes sont dans `extras.axion` d'un node glTF.

| Clé | Ce qu'elle fait |
|---|---|
| `part` | nomme la pièce à laquelle le node appartient (les enfants la portent aussi, jusqu'à une autre pièce) ; sans elle, c'est le nom du node |
| `deform_region` | règle la région du node : `name`, `resolution` (trois entiers de 2 à 16), `thickness` (m), `max_disp` (m), `anchor_faces` (`-x`, `+x`, `-y`, `+y`, `-z`, `+z`), `mode` (`shell` ou `volume`), `allow_tear` (`true` : la tôle peut se déchirer) |
| `deform_weight_group` | groupe de sommets des poids : l'attribut glTF personnalisé du même nom, en majuscules (`_DEFORM` pour `deform`) |
| `no_deform` | `true` : la pièce reste rigide, sans région ni poids (la definition peut aussi le dire, sans toucher au modèle : voir plus bas) |
| `structural_links` | liste d'objets `{ "to": "autre_pièce", "kind": "hinge", "capacity": …, "tensile": …, "shear": …, "torque": …, "propagation": … }` |

Une liaison déclarée n'est **jamais recalculée** : ce que tu n'écris pas (par exemple `torque`) est estimé, ce que tu écris est gardé tel quel. Les natures
sont `weld`, `bolt`, `hinge`, `glue`, `organic`, `snap`.

Exemple, une porte tenue par une charnière et un loquet :

```json
{
  "extras": {
    "axion": {
      "part": "porte",
      "structural_links": [
        { "to": "montant_a", "kind": "hinge" },
        { "to": "montant_b", "kind": "snap", "capacity": 800.0 }
      ]
    }
  }
}
```

### Laisser la tôle se déchirer (expérimental)

Avec `"deform_region": { "allow_tear": true }`, un choc plus fort que la résistance à la rupture du matériau (`fracture_strength`) ouvre une fente là où il
frappe. Il faut aussi `deformation.tear_enabled = true`, et une qualité `Q-3` ou plus pour la voir.

- La fente écarte les sommets qui existent ; aucune face n'est ajoutée. La version découpée de la pièce (plus bas) lui en donne à la maille du lattice ; pour une fente plus nette, découpe davantage.
- **Le bord déchiré est un matériau que tu nommes** : pour un matériau `tole`, ajoute au modèle un matériau `tole_torn`. Sans lui, la tôle garde le sien.
  Beaucoup d'exporteurs retirent un matériau que rien n'utilise : pose-le sur une petite face cachée. En jeu, un triangle dont les trois sommets sont déchirés prend ce matériau (textures, facteurs, normales) à `Q-3` et au-dessus ; sa couleur de sommet, son mode de fusion et son émission restent ceux de `tole` ([ADR-246](../decisions/ADR-246.md)).
- Quand trop de cellules sont déchirées (`tear_max_cells_per_region`, 8 % par défaut), la région est comptée comme rompue. Le détachement de la pièce viendra
  avec le dommage structurel.
- Pour essayer sans recompiler : `axion-cli deform … --tear`.

### Régler la déformation dans la definition

Le modèle dit ce qui *peut* se déformer ; la definition dit ce qui se déforme **chez elle**, sans recompiler l'asset. Ces clés valent à tous les schémas :

| Clé | Ce qu'elle fait |
|---|---|
| `deformation.enabled: false` | rien ne se déforme, ni l'image ni la collision ; la santé et les étapes de dommage restent entières |
| `parts[].flags: ["no_deform"]` | cette part reste rigide ; un choc qu'elle prend creuse quand même ses voisines |
| `deformation.min_quality` (`low` à `ultra`) | ni la distance ni une surcharge ne font descendre la déformation sous ce niveau ; un niveau que le joueur impose l'emporte |

Ce qui ne se déforme pas peut changer d'apparence et de collider avec ses étapes : voir [Montrer le dommage sans déformer](DAMAGE.md#montrer-le-dommage-sans-déformer).

### Faire tourner un os avec la bosse (schéma 22)

Un os du squelette peut suivre une statistique du champ : une porte entière qui se voile, un châssis qui se vrille.

```json
"deformation": { "extras": { "bones": [
  { "bone": "porte_pli", "driven_by": "region.porte.max_disp", "axis": "z", "scale": 0.8, "max_angle": 0.35 }
] } }
```

- `driven_by` : une source de la liste ci-dessous (`region.…` ou `deform.…`). `axis` : `x`, `y` ou `z`, dans le repère de l'os.
- L'angle vaut la statistique fois `scale`, en radians, tenu entre `-max_angle` et `max_angle`. 64 os au plus, un seul par os et par axe.
- C'est une piste `procedural` de rotation écrite en moins de mots ; si tu en déclares une sur le même os et le même axe, c'est elle qui sert.

### Déclarer des morph targets (schéma 22)

Une definition au `"schema": 22` déclare les cibles de morph que le champ pilote, dans `deformation.extras.morphs[]` (64 au plus) :

```json
"deformation": { "extras": { "morphs": [
  { "target": "capot_creve", "driven_by": "region.capot.max_strain", "map": [[0, 0], [0.02, 1]] }
] } }
```

- `target` : le nom de la cible, **unique**, 64 octets au plus.
- `driven_by` : la statistique du champ qui la pilote, `region.<nom>.<mean_disp|max_disp|max_strain|version>` ou `deform.<part>.<mean_disp|max_disp|max_strain>`. `energy` est refusée : le client ne la calcule pas.
- `map` : la courbe du poids, de 2 à 64 points `[valeur de la statistique, poids]`, abscisses **strictement croissantes** ; le poids est tenu entre 0 et 1.
- Le rendu ne charge que `render.max_morph_targets_per_asset` cibles (8 par défaut), les premières déclarées.
- Avant le schéma 22, `morphs` est lue sans être jugée, et n'agit pas.

**Dans Blender** : une cible est une *shape key* (Object Data > Shape Keys). Donne-lui un nom, modèle la forme abîmée, laisse sa valeur à 0, et exporte en glTF avec *Shape Keys* coché : le nom arrive tel quel.
Deux objets dont une shape key a le même nom partagent une seule cible. Un fichier sans noms donne `morph_0`, `morph_1`, et ainsi de suite ; `axion-cli inspect` les liste.

- La cible bouge le sommet au repos ; les os le portent ensuite, et le champ creuse par-dessus. Pour ne garder que la forme dessinée, rends la pièce rigide (`no_deform`) et pilote la cible par la région d'une voisine.
- Seules la position et la normale suivent. La collision, elle, suit le champ, jamais une cible.
- Une cible que le modèle n'a pas, une source qui ne désigne aucune région, ou une cible au-delà du plafond : le journal le dit au chargement ([ADR-247](../decisions/ADR-247.md)).

### Les liaisons forment un réseau, pas un arbre

La hiérarchie des pièces (qui porte qui) ne boucle jamais ; le réseau des liaisons, lui, **peut** boucler. Une porte tenue par sa charnière et son loquet reste
tenue quand l'un des deux casse : elle ne tombe que lorsque **plus aucun chemin** ne la relie au châssis. La compilation écrit le réseau ; calculer la chute
est le travail du jalon suivant.

## Les grandes pièces : un pavage sans couture

Une coque de 60 m ne peut pas être un seul lattice de 16 nœuds par axe : des mailles de 4 m ne creuseraient rien à l'échelle d'un choc. Quand un axe demande
plus de 16 nœuds à la maille voulue, la pièce est **pavée** : plusieurs régions voisines, sur une grille alignée sur la pièce.

- Les tuiles voisines partagent exactement les mêmes nœuds sur leur face commune : la table de coutures les liste, et leurs positions sont **identiques
  au bit près** (la compilation et la validation le vérifient). Il n'y a ni fente ni écart à la jonction.
- Après un choc, la jonction reste d'un seul tenant : le rendu, les collisions et ce qui est monté sur la tôle lisent un nœud commun chez une seule des deux
  tuiles. Rien à régler. Toutes les tuiles d'une pièce ont le même `max_disp`, le plus petit de la pièce.
- Les nœuds de couture ne sont ni ancrés ni raidis par la rigidité de bord : une couture n'est pas un bord.
- Toutes les tuiles de la grille existent, même sans sommet : un impact tombe aussi là où la coque est creuse.
- Le nombre de tuiles compte dans la limite de régions (voir plus bas).

Une région à **résolution déclarée** n'est jamais pavée : tu as dit la grille, elle est gardée.

## Un creux se voit, même sur un modèle simple

Un champ de déformation déplace des **sommets**. Un capot fait de deux triangles n'en a qu'à ses coins : sans aide, un choc en son milieu ne montrerait rien. La compilation prépare donc, pour chaque pièce déformable, une
**version découpée** : la même surface, en triangles de la taille de la maille du lattice (10 cm par défaut).

- Tu n'as rien à faire, et ton modèle ne change pas : un objet intact se dessine avec **tes** triangles. La version découpée ne sert qu'aux pièces abîmées.
- Elle garde tes textures, tes normales, tes couleurs et tes os, et ne laisse pas de fente entre deux triangles.
- Elle coûte de la mémoire à tout asset déformable (48 octets par sommet ajouté, une fois pour tous les exemplaires), et des triangles aux seuls objets abîmés. `axion-cli compile` dit combien :
  `tôle découpée : … mesh(es), … triangle(s) et … sommet(s) de plus`.
- Pour un creux plus fin, baisse `deformation.target_cell_size` : le lattice et la découpe suivent ensemble. Pour moins de triangles, baisse `deformation.max_added_triangles` ; à `0`, rien n'est découpé.
- Une pièce que tu as déjà découpée assez fin n'a pas de version découpée : ton maillage sert dans les deux cas.

## Les options de compilation

Dans `<modèle>.axion.json` (voir [Les options de compilation](ASSETS.md#les-options-de-compilation)).

| Option | Défaut | Ce qu'elle fait |
|---|---|---|
| `deformation.enabled` | `true` | `false` : rien n'est compilé, aucun poids n'est écrit |
| `deformation.auto_regions` | `true` | génère les régions des pièces qui n'en déclarent pas |
| `deformation.target_cell_size` | automatique | maille cible, en m ; sinon `max(4 × épaisseur, 0,10 m)` |
| `deformation.max_resolution` | `[16, 16, 16]` | nœuds au plus par axe d'une région |
| `deformation.rigid_margin` | 0,05 m | largeur sur laquelle le poids remonte de 0 à 1 depuis une zone ancrée |
| `deformation.anchor_borders` | `true` | ancre une pièce là où ses voisines la touchent ; `false` : seules les faces de `anchor_faces` tiennent |
| `deformation.sheet_thickness` | 0,002 m | épaisseur d'une pièce pleine, pour le calcul des liaisons |
| `deformation.max_regions` | 32 | régions au plus par asset, jusqu'à 254 |
| `deformation.max_added_triangles` | 40 000 | triangles que la version découpée peut ajouter à l'asset ; `0` : aucune découpe |
| `structure.auto_links` | `true` | génère les liaisons entre pièces |
| `structure.default_link` | `weld` | nature d'une liaison générée |
| `structure.max_gap` | 0,05 m | écart au plus entre deux pièces pour qu'elles se tiennent |
| `structure.max_link_area` | 4,0 m² | aire de liaison au plus |

Les valeurs de rupture générées partent d'un acier générique ; les capacités sont des **énergies** (J) ou des **forces** (N, N·m) obtenues en multipliant un
matériau (J/m², Pa) par l'**aire** de la jonction, jamais par un volume : une pièce deux fois plus large est quatre fois plus solide, pas huit.

## Quand ça ne tient pas

- **Trop de régions, ou des données trop lourdes** (`assets.max_deform_bytes`, 4 Mio par défaut, réglable dans `axion-common.toml` ; le jeu et `axion-cli` appliquent la même valeur).
  La compilation **agrandit la maille** de 25 % à la fois jusqu'à tenir et le dit dans ses avertissements. Si même la maille la plus grossière ne tient pas, les pièces les moins prioritaires restent rigides, une
  ligne d'avertissement chacune. Rien n'est retiré en silence.
- **Trop de triangles pour la version découpée** (`deformation.max_added_triangles`) : elle devient plus grossière, de 25 % à la fois, et un avertissement le dit. Le champ, lui, garde sa maille : seul le dessin perd en finesse.
- **Une pièce sans liaison** : « aucun chemin ne la relie » (dit seulement quand l'asset déclare au moins une liaison ; sans cela, des organes qui ne se touchent pas sont ordinaires) ; ajoute une liaison déclarée, ou rapproche-la à moins de `structure.max_gap`.
- **Un sommet partagé entre plusieurs nodes** (un mesh instancié) : la région est celle du premier node qui le porte.

## Recompiler

Changer de version du compilateur recompile les assets : c'est le cas de cette page (compilateur 20, conteneur A3D 1.3, sections `DEFM` et `STRC`).

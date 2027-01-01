# Les modèles 3D : formats et contraintes

Cette page dit quels fichiers AXION lit, ce que chacun **ne peut pas** transporter, et comment préparer un modèle. Pour un
véhicule, lis aussi [Déclarer un véhicule, à roues ou non](addons/vehicule.md).

## Où mettre un modèle

| Source | Emplacement | Identifiant | Qui le lit |
|---|---|---|---|
| Ton mod | `src/main/resources/axion/models/` (dossier passé à `registerFolder("axion/")`) | `<modid>:models/<chemin>` | le serveur et les clients |
| Un resource pack | `assets/<ns>/axion/models/` | remplace le modèle de même chemin | **le client seulement** : le serveur garde celui du mod |

Un resource pack qui remplace un modèle doit en garder les nodes : le serveur simule avec ceux du mod.

Les noms de fichiers sont en minuscules, `[a-z0-9/._-]`, comme toute ressource de Minecraft.

## Les formats

Le format recommandé est **glTF 2.0 / GLB**.

| Format | Géométrie | UV | Normales | Tangentes | Matériaux | Textures embarquées | Hiérarchie | Squelette | Animations | Vertex groups | Métadonnées | Licence du format | AXION 1.0 |
|---|---|---|---|---|---|---|---|---|---|---|---|---|---|
| **glTF 2.0 / GLB** | oui | oui, multiples | oui | oui | PBR métal-rugosité et extensions | oui (GLB) | oui | oui | oui | par les poids et attributs | oui (`extras`) | spécification Khronos ouverte | **format principal** |
| **OBJ + MTL** | oui | oui | oui | non (générées) | basiques | non | groupes seulement | non | non | non | non | libre | pris en charge, statique |
| **STL** | oui | non | par face | non | non | non | non | non | non | non | non | libre | pris en charge (collision, forme) |
| PLY | oui | partiel | oui | non | non | non | non | non | non | propriétés | propriétés | libre | hors périmètre |
| Collada / DAE | oui | oui | oui | partiel | oui | non | oui | oui | oui | oui | oui | ouverte, XML verbeux | hors périmètre |
| FBX | oui | oui | oui | oui | oui | oui | oui | oui | oui | oui | oui | propriétaire (Autodesk) | exclu |
| USD / USDZ | oui | oui | oui | oui | oui | oui | oui | oui | oui | oui | oui | ouverte, implémentation lourde | hors périmètre |

Les formats hors périmètre ou exclus se convertissent dans Blender, qui les importe et exporte du GLB.

## Ce que chaque format ne transporte pas, et ce que cela change

**La compilation de déformation est livrée** (compilateurs 17 et 18) : un modèle sans métadonnées voit ses régions de déformation, ses poids,
ses ancrages et son graphe structurel **générés automatiquement**, avec une version de chaque pièce découpée assez fin pour qu'un creux s'y voie, et ce que chaque format permet d'y régler est dit ci-dessous. Le détail est dans
[Rendre un modèle déformable](DEFORMATION_COMPILER.md).

### glTF / GLB

Transporte tout ce dont AXION se sert. Limites de la lecture :

- seuls les **triangles** sont lus : triangule à l'export ; un mode `TRIANGLE_STRIP` ou de lignes est refusé ;
- quatre poids d'os par sommet au plus ;
- les **cibles de forme** (*shape keys*) sont lues, position et normale, 64 au plus par modèle ; c'est le dommage qui les
  pilote ([Déclarer des morph targets](DEFORMATION_COMPILER.md#déclarer-des-morph-targets-schéma-22)). Leurs pistes
  d'animation (`weights`) sont ignorées avec un avertissement, le reste du clip est importé ;
- extensions glTF lues : `KHR_materials_emissive_strength`, `KHR_texture_transform`, `KHR_materials_unlit`,
  `KHR_materials_clearcoat`, `KHR_materials_sheen`, `KHR_materials_anisotropy`, `KHR_materials_ior`,
  `KHR_materials_specular`. Une extension **requise** (`extensionsRequired`) hors de cette liste fait refuser le modèle —
  c'est le cas de la compression Draco ; une extension seulement utilisée est ignorée avec un avertissement ;
- les textures sont **au format PNG** : une texture JPEG ou KTX2 est refusée.

### OBJ + MTL

- **Pas de hiérarchie ni de position par node** : chaque objet `o` ou groupe `g` devient un node posé à l'origine, ses sommets portent
  leur position. Conséquence : un OBJ ne peut pas porter les roues d'un véhicule (elles seraient toutes à l'origine), et
  ses pièces ne se rattachent pas les unes aux autres.
- **Ni squelette ni animation** : l'objet est statique.
- **Pas de tangentes** : elles sont générées. Les matériaux sont approchés depuis `Kd`, `d`, `Ke`, `Ns`/`Pr` et les cartes
  `map_Kd`, `norm`, `map_Bump`, `map_Ke`.
- **Pas de métadonnées** (`extras`) : ni rôle, ni collider par node, ni matériau physique ; les colliders se demandent par
  le [fichier d'options](#les-options-de-compilation).
- **Déformation et structure** : sans métadonnées ni groupes de sommets, les régions et le graphe structurel sont
  générés, et rien ne se règle dans la source ; tout le réglage passe par le [fichier d'options](#les-options-de-compilation).

### STL

- Un seul node, nommé `stl_root` : ni pièces, ni roues, ni sièges, ni sockets.
- Ni UV (donc **pas de texture**), ni matériau, ni normales par sommet : les normales sont générées.
- Il sert à une **forme de collision** ou à un objet uni.
- **Déformation et structure** : un seul bloc, une seule pièce : une région (pavée si elle est longue), et aucun lien à créer.

## Les annotations (`extras.axion`)

En glTF, tout ce qu'AXION lit d'un node tient sous la clé `axion` de ses `extras` (dans Blender, une propriété
personnalisée `axion`, exportée avec « Custom Properties »). Aucune annotation n'est obligatoire.

| Clé | Ce qu'elle dit |
|---|---|
| `role` | `mesh` (défaut), `collider`, `wheel`, `seat`, `socket`, `light`, `part_root`, `damage_zone`, `deform_region`, `cloth_anchor`, `particle_set`, `internal`, `hidden`, `camera` ; un rôle inconnu avertit et vaut `mesh` |
| `shape` | pour un collider : `convex`, `auto_box`, `auto_sphere`, `auto_capsule`, `auto_compound`, `auto_convex` |
| `density` | densité du collider, qui entre dans la masse calculée |
| `no_refit` | le collider ne suivra pas la déformation |
| `lod` | niveaux de détail où le node est dessiné |
| `part`, `material`, `deform_weight_group`, `wear_profile` | annotations des pièces, de la déformation et de l'usure |
| `deform_region`, `structural_links`, `no_deform` | région déclarée, liaisons déclarées, pièce rigide : voir [Rendre un modèle déformable](DEFORMATION_COMPILER.md) |

Plusieurs nodes peuvent porter le même `part` : une calandre et un pare-chocs, côte à côte, font une seule pièce. Dans la definition, le `root_node` de
cette pièce est le node que tu veux parmi eux ; toute la pièce prend son matériau et sa santé.

Les rôles `collider`, `socket`, `damage_zone`, `deform_region`, `cloth_anchor`, `hidden` et `camera` ne sont **pas
dessinés**. Le texte des `extras` que AXION n'interprète pas est conservé, jamais interprété. Ce que fait un node en jeu
se dit surtout dans la definition (`parts`, `seats`, `sockets`, `wheels`). Une animation glTF qui porte
`extras.axion.loop = true` boucle.

## Les options de compilation

Un fichier `<modèle>.axion.json` à côté de la source (ou un bloc `axion` dans les `extras` racine d'un glTF ; le fichier
l'emporte). Tout est facultatif, sauf `schema`.

```json
{
  "schema": 1,
  "scale": 1.0,
  "up_axis": "y",
  "collision": { "mode": "auto_box" },
  "materials": { "default_roughness": 0.6, "default_metallic": 0.0 }
}
```

| Option | Défaut | Ce qu'elle fait |
|---|---|---|
| `scale` | 1,0 | échelle uniforme du modèle, > 0 |
| `up_axis` | `y` | `z` pour une source dont le haut est `+Z` (rotation de −90° autour de X) |
| `generate_tangents` | `true` | génère les tangentes absentes |
| `generate_normals` | `if_missing` | ou `always` |
| `lod.enabled` / `lod.ratios` / `lod.error_target` | `true` / `[1.0, 0.5, 0.25, 0.1]` / 0,02 | niveaux de détail générés ; le premier ratio vaut 1, les suivants ne croissent pas |
| `collision.mode` | `none` | `none`, `auto_box`, `auto_sphere`, `auto_capsule`, `auto_convex`, pour un modèle sans node collider |
| `collision.max_hulls` / `collision.resolution` | 32 / 100 000 | décomposition `auto_convex` : 1 à 32 enveloppes, résolution de 10 000 à 1 000 000 |
| `materials.default_roughness` / `default_metallic` | 0,6 / 0,0 | matériau d'une source qui n'en a pas |
| `compress` | `true` | sections compressées dans le cache |
| `max_texture_size` | 2048 | au-delà, une texture embarquée est **signalée**, pas réduite (de 1 à 4096) |
| `deformation.*`, `structure.*` | voir le guide | régions, poids, ancrages et liaisons générés : [Rendre un modèle déformable](DEFORMATION_COMPILER.md#les-options-de-compilation) |

Une option inconnue ou invalide fait refuser le modèle (`E-7001`) ; un `schema` absent ou autre que 1, `E-7003`.

## Contraintes d'auteur

- **1 unité = 1 bloc = 1 m.** Aucune conversion.
- **`-Z` est l'avant, `+X` la droite, `+Y` le haut.** Dans Blender (haut `+Z`), l'avant du modèle regarde vers `+Y`.
- L'**origine** près du centre de gravité ; pour un véhicule, `Y = 0` au contact des roues au repos.
- Noms des nodes en ASCII, sans espaces, `snake_case`, uniques.
- Un seul matériau par primitive ; évite les matériaux qui ne servent qu'une fois.
- Textures PNG, de préférence des puissances de deux, 2048 au plus recommandé (4096 est le maximum).
- Triangule, applique les modificateurs et les échelles avant d'exporter.
- Pour la déformation : une pièce, un matériau cohérent ; découpe la carrosserie en panneaux ; pose les panneaux à moins de
  `structure.max_gap` de ce qui les tient (ils sont alors ancrés tout seuls, là où ils touchent).

## Les limites

| Quoi | Limite |
|---|---|
| Nodes / profondeur | 4096 / 32 |
| Sommets / indices | 2 000 000 / 6 000 000 |
| Matériaux / textures | 256 / 256 |
| Côté d'une texture | 4096 |
| Os / animations | 128 / 128 |
| Pièces / colliders | 64 / 256 |
| Taille d'une source | 128 Mio (`assets.max_source_bytes`) |

## Vérifier

- `./gradlew checkAxionContent` dans ton addon : lit definitions **et** modèles avec les règles du jeu, sans le lancer
  ([tester](addons/tester.md)).
- En jeu : `/axion assets list` et `/axion status` disent les modèles prêts ou refusés, le journal pourquoi.
- Depuis le dépôt d'AXION, l'outil `axion-cli` (`validate`, `inspect`, `compile`) lit un modèle seul :
  `cargo run -p ax-cli --release -- validate mon_modele.glb`.
- `axion-cli deform` cabosse un `.a3d` sans lancer le jeu, par le même calcul que lui, et écrit le résultat en OBJ :

  ```bash
  cargo run -p ax-cli --release -- deform mon_modele.a3d --impact 0,0.6,2 --normal 0,0,1 --energy 200000 -o choc.obj
  ```

  Le point et la normale (vers l'extérieur de la tôle) sont dans l'espace du modèle, en mètres ; l'énergie, en joules. Répéter
  `--impact` enchaîne les chocs. L'outil joue les régions que la compilation a écrites, toutes en acier générique : il ne connaît pas les matériaux de
  ta definition. `--tear` laisse la tôle se déchirer, et les faces déchirées changent alors de matériau dans l'OBJ. `--res`, `--thickness` ou
  `--max-disp` remplacent les régions du modèle par une seule, qui le couvre en entier.

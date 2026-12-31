# Rendu

Comment AXION ENGINE dessine ses assemblies aujourd'hui (le socle de M3, puis la déformation de M6), et ce qui, dans son
éclairage, est physiquement fondé ou synthétisé (R-1514). La référence normative reste le cahier
des charges (PARTIE 19, fiches 5.47 à 5.51) ; les choix d'implémentation sont dans les ADR cités.
Les options se règlent dans `axion-client.toml` : voir [CONFIGURATION.md](CONFIGURATION.md),
sections `[render]`, `[quality]` et `[overlay]`.

## Deux backends

| | `NATIVE_GL` (C-60) | `VANILLA_CONSUMER` (C-61) |
|---|---|---|
| Dessin | OpenGL 3.3, programmes d'AXION, instanciation, arènes GPU partagées | `RenderType` et `VertexConsumer` de Minecraft, aucun appel OpenGL direct (R-741) |
| Éclairage | BRDF du §19.5 (ci-dessous) | celui des entités de Minecraft : albédo × lightmap, ombrage par la normale |
| Cartes de normales et ORM | lues | ignorées (R-1513) |
| Émission | passe additive à part (passe 5 du §19.10) | `RenderType` des yeux d'entité : pleine lumière |

**Choix du backend** (`render.backend`, `auto` par défaut). Le natif, sauf si le contexte n'offre
pas OpenGL 3.3, si un shader ne se compile pas (`E-4001`, jamais un crash, R-761), ou si un
**shaderpack est en usage** (H-09) : le vanilla alors. Un mod de shaders installé, pack coupé,
laisse le natif dessiner ; le choix se refait quand le pack change (ADR-129). L'état du pack se
lit par l'API v0 d'Iris, qu'Oculus embarque aussi ; un mod de shaders dont l'état ne se lit pas
est tenu pour actif. Sous shaderpack, c'est le pack qui éclaire : c'est ce que le joueur attend.

**Passes.** Opaques, cutout et émission après les entités ; translucides après les blocs
translucides ; overlays de debug après les particules (§19.10). Chaque passe rend l'état OpenGL
qu'elle a trouvé (R-1502, R-1503), y compris sous Oculus et Embeddium.

## Le modèle d'éclairage du backend natif

**Physiquement fondé** — le cœur de la BRDF, en espace linéaire :

- distribution GGX, visibilité de Smith à hauteurs corrélées, Fresnel de Schlick ;
- partage de l'énergie entre diffus et spéculaire (le diffus reçoit `1 − F`) ;
- flux métal-rugosité de glTF : `F0 = 0,04` pour un diélectrique, l'albédo pour un métal ;
  rugosité bornée à 0,045 ; cartes ORM (occlusion, rugosité, métal) et cartes de normales en
  espace tangent, telles que glTF les définit ;
- réponse spéculaire ambiante intégrée, approchée analytiquement (Karis, 2014), en place de la
  table `brdfLUT`.

**Synthétisé** — choisi pour accorder l'objet au monde de Minecraft, sans fondement physique :

- **La lumière directe** est le soleil, ou la lune sous l'horizon : direction tirée du ciel de
  Minecraft, intensité de son assombrissement (pluie et orage compris), sans saut au coucher.
  Les intensités sont choisies par le calcul, non mesurées : un albédo blanc face au soleil de
  midi sort à peu près blanc (`WorldLight`).
- **Le soleil n'atteint que ce que le ciel voit** : il est pondéré par la part ciel de la
  lightmap du sommet, ce qui tient lieu d'ombres portées.
- **L'ambiante** prend son intensité et sa teinte dans la lightmap de Minecraft — l'heure, le ciel
  visible, la lumière des blocs (R-1511) : un objet dans une grotte sombre reste sombre. Sa
  répartition selon la normale vient d'un hémisphère ciel-sol, en attendant la sonde de C-81.
- **Spéculaire analytique seulement**, comme au niveau Q-1 de R-1512 : ni préfiltrage, ni sonde,
  ni clearcoat, sheen, anisotropie, parallax ou SSR.
- **Sortie** : passage en gamma par une puissance 1/2,2, sans tone mapping (C-83, R-1550, à
  venir) ; brouillard de Minecraft, en sphère ou en cylindre.

Le backend vanilla n'a pas de PBR : les `RenderType` de Minecraft n'en exposent pas les entrées
(R-1513).

## Culling, niveaux de détail et instancing

Chaque frame, le client remet au natif les assemblies que Minecraft lui donne à dessiner, leur pose
relative à la caméra, et le natif décide (C-64, C-65, [ADR-154](../decisions/ADR-154.md)) :

- **Culling** : une assembly au-delà de `render.max_distance` — la vôtre ou celle de sa definition
  ([ci-dessous](#distance-et-détail-dune-definition)), la plus courte —, ou entière hors du champ, n'est pas
  dessinée. Une assembly aux corps articulés écartés de leur repos, ou marquée `noCulling`, l'est
  toujours ; une boîte de repli aussi. L'occlusion viendra avec C-82 (M9).
- **Niveaux de détail** : l'asset compilé porte ses LOD (4 par défaut) ; le natif choisit le niveau
  de chaque assembly selon sa taille à l'écran — sous 200, 80, 30 et 10 pixels —, avec une hystérésis
  de 10 % et le décalage `render.lod_bias`, et dit au client le mesh de chaque dessin.
- **Plafond** : au-delà de `budgets.max_visible_instances`, la frame descend d'un niveau et les
  assemblies les plus lointaines sont écartées.
- **Échéance** : la préparation ne dépasse pas `budgets.render_prep_ns` (0 : sans limite) ; une assembly qu'elle
  n'a pas eu le temps d'examiner reprend sa décision de la frame d'avant. Elle n'attend jamais le pas
  physique, même en solo, où le serveur intégré partage la bibliothèque native.
- **Instancing** (backend natif) : les opaques sont triés par asset, mesh et sens des faces ; une série
  d'au moins `render.instancing_threshold` meshes identiques (4 par défaut) se dessine d'un seul appel,
  une plus courte dessin par dessin. Sous GL 4.3 et `render.indirect`, les séries au même état partent
  d'un seul `glMultiDrawElementsIndirect`. L'image est la même par les trois chemins (T-478, T-907).

## Animation et skinning

Une assembly animée joue des clips que le serveur commande (C-37, [ADR-155](../decisions/ADR-155.md)) ;
le client pousse l'état reçu au natif, qui évalue la pose à chaque frame et rend la matrice de chaque
dessin. Un mesh skinné suit la palette de ses os — `monde(node de l'os) × liaison inverse` —, quatre os
par sommet, et se pose à la racine de l'assembly :

- **backend natif** : sur le GPU (variante `SKINNED`), la palette lue dans un TBO, ou par pages d'un UBO
  quand le TBO ne suffit pas (C-66). Le niveau de qualité `skinning` la réserve aux 16, 32, 64 ou 128
  instances les plus proches (voir « Qualité »), sans dépasser `render.max_skinned_instances` (128) ; les
  autres se dessinent au repos, comptées par `axion.render.skinned_capped`. Forcé à `off`, il skinne au CPU
  comme le vanilla, sous le même plafond de sommets, dans un tampon de sommets à lui : un dessin par mesh et
  par instance, sans instancing ;
- **backend vanilla** : sur le CPU, à l'émission des sommets, chaque mesh une fois par frame (R-742). Une pièce
  intacte ne compte que les sommets du modèle ; ceux de la tôle découpée ne s'y ajoutent qu'une fois abîmée.
  `render.vanilla_max_skinned_vertices` (50 000 par frame) borne les sommets skinnés, les instances les
  plus proches d'abord ; les autres restent au repos, comptées par `axion.render.vanilla_skinned_capped`.

La déformation continue, qui s'y ajoute, a sa section plus bas (« Déformation »).

## Déformation

Le champ plastique que le noyau tient (C-42, [ADR-237](../decisions/ADR-237.md)) se montre sans reconstruire de mesh :
la géométrie reste partagée entre les instances (R-1240), et seules les **pages modifiées** du champ montent au GPU
([ADR-239](../decisions/ADR-239.md)).

- **backend natif** : une **variante `DEFORMED`** du shader, choisie pour un mesh dont un sommet au moins a une région
  (octet 40 du sommet, 255 = aucune) et dont l'assembly montre un champ. Un mesh sans région garde la variante non
  déformée : zéro lecture de champ, le même coût qu'un mesh non déformable (R-1242). Dans la variante, après le skinning
  et avant la transformation d'instance (R-792), le shader lit les **huit nœuds** de la cellule (plastique, et élastique
  à `Q-2`), en tire le déplacement et le gradient, et déplace le sommet, ses normales et sa tangente ; à `Q-3`, une
  recherche dichotomique (seize sondes au plus) ajoute le résidu du sommet. Une cellule retournée garde la normale de
  repos. `NO_DEFORM_NORMALS` (R-1202) fige les normales. Les pages vivent dans trois tampons (plastique, élastique,
  résidus), le même pool pour toutes les assemblies, et au plus `render.max_deform_pages_per_frame` (256) montent par
  frame ; le reste attend, et le rendu montre un instant de plus l'état précédent de ces zones.
- **backend vanilla** : le CPU déforme chaque mesh à l'émission des sommets, comme le skinning, sous
  `render.vanilla_max_deformed_vertices` (100 000 par frame), les assemblies les plus proches d'abord ; les autres
  restent non déformées, comptées par `axion.render.vanilla_deformed_capped`.
- **Niveau** : `quality.deformation` (`off`, `low`, `medium`, `high`, `ultra`, `auto`) borne le niveau global ; la taille
  apparente le réduit par assembly (14.7 : 200, 80, 30 et 10 pixels, hystérésis de 10 %), **jamais sous `Q-1`** : le
  plastique reste visible à toute distance (R-1250). À `Q-0`, le champ est tenu mais non montré, et ce sont les variantes de
  mesh des étapes de dommage qui portent l'effet (R-1232 ; `parts[].meshes`, voir
  [Montrer le dommage sans déformer](DAMAGE.md#montrer-le-dommage-sans-déformer)). Une part que le champ ne peut pas montrer
  les prend à tout niveau. `deformation.min_quality` relève le plancher d'une definition, sauf si le joueur impose un niveau
  ou l'éteint. `auto` prend le niveau que propose l'installation
  (`deformation.quality`), sinon le plus haut, et le gouverneur de qualité le baisse sous surcharge, jamais sous `Q-1`.
  `/axion deform quality [<niveau>|auto]` le règle pour la session.
- **Os et morphs** (R-1260 à R-1262) : des pistes procédurales lisent `region.<nom>.{mean_disp, max_disp, max_strain,
  version}` et `deform.<part>.{mean_disp, max_disp, max_strain}`, calculés sur le champ tenu, et pilotent les os d'un
  squelette existant (`deformation.extras.bones[]` au schéma 22 les écrit en moins de mots). Aucun coût GPU de plus qu'un mesh
  déjà skinné. Les morph targets ne se chargent que s'ils sont
  déclarés, sous `render.max_morph_targets_per_asset` (8) ; leur format s'écrit dans la definition au **schéma 22**
  (`deformation.extras.morphs[]`, voir « Déclarer des morph targets » dans
  [le guide du compilateur de déformation](DEFORMATION_COMPILER.md)). La cible bouge le sommet au repos, puis viennent les os
  et le champ ([ADR-247](../decisions/ADR-247.md)). Au natif c'est la variante `MORPHED` du shader, prise seulement par un mesh
  qu'une cible à poids non nul bouge ; au vanilla, les sommets bougés comptent dans `render.vanilla_max_deformed_vertices`.
- **La tôle déchirée change de peinture** ([ADR-246](../decisions/ADR-246.md)) : pour un matériau `tole`, le modèle qui
  déclare `tole_torn` voit les triangles dont **les trois sommets** sont déchirés prendre ses textures, ses facteurs et sa
  carte de normales, à `Q-3` et au-dessus. Côté natif, c'est la variante `DEFORMED_TORN` du shader (le noyau marque le sommet
  déchiré d'un drapeau dans son résidu, `DEFORM_OUT` schéma 2 : aucune lecture de plus) ; côté vanilla, un second lot de
  triangles. Limites : la couleur de sommet, le mode de fusion et l'émission du bord restent ceux du matériau d'origine ; au
  vanilla, un bord translucide se dessine après les autres parties translucides. Sans `tole_torn`, rien ne change.
- **Le rendu lit le champ** : une fois par tick, le client rejoue le natif sans impact et confie les pages au magasin du
  rendu (solo et serveur intégré) ; il dit aussi au natif le niveau et la distance de chaque assembly. Chez un
  client distant, c'est le même pont, sur le champ que le réseau nourrit ([Réseau](NETWORKING.md)).
- **Ce qui n'est pas là** : le chemin compute des résidus (H-05, M12) ; les cellules retournées côté GPU, que seul le CPU compte
  (`axion.render.deform_cpu_inverted_cells`). Sans les tampons de texture que demande le champ (`GL_MAX_TEXTURE_BUFFER_SIZE`
  et `GL_MAX_UNIFORM_BLOCK_SIZE` de 64 Kio), le natif dessine les meshes déformables au repos et le dit au journal.
- **Mesures** : `axion.render.deformed_assemblies`, `deform_pages_pending`, `deform_pages_uploaded`, `deform_pages_refused`,
  `deform_pool_full`, `deform_gpu_bytes`, `vanilla_deformed_vertices`, `vanilla_deformed_capped`, `morphed_assemblies`,
  `morph_gpu_bytes`.
- **Coût** : une tôle déformable et intacte se dessine au prix d'une tôle rigide, et une tôle réparée y revient. Une tôle cabossée
  coûte à la carte graphique des lectures par sommet, les mêmes que la grille soit fine ou non ; les résidus (`Q-3` et au-dessus) en
  ajoutent. C'est donc le nombre de sommets à l'image qui compte. Le banc `./gradlew runRenderMesureDeformation` (B-25) le mesure sur ta machine.

## Qualité

Le gouverneur de qualité (C-77, [ADR-192](../decisions/ADR-192.md)) règle ce que le rendu sait déjà faire
varier. Trois sous-systèmes ont des niveaux, de Q-0 à Q-4 (`off`, `low`, `medium`, `high`, `ultra`) :

| Sous-système | Niveaux | Choix automatique |
|---|---|---|
| `skinning` | `off` : au CPU ; `low` à `ultra` : 16, 32, 64, 128 instances sur le GPU | part de `medium`, entre `low` et `ultra` |
| `lighting` | `off` : backend vanilla ; `low` : backend natif | celui du backend en place |
| `deformation` | `off` : variantes de mesh ; `low` : bosses ; `medium` : + retour élastique ; `high` : + plis fins et déchirures ; `ultra` : tout | part de `ultra`, entre `low` et `ultra` |

`collider_refit` se règle au serveur, pour tous les joueurs, par `deformation.collider_refit_threshold` : le demander au
client est refusé, en nommant cette option. Les autres (`particles`, `shadows`, `decals`, `occlusion`, `reflections`,
`parallax`) n'ont pas encore de niveau : le demander est refusé, en nommant le jalon qui l'apporte.

Le gouverneur mesure par fenêtres de 100 images le temps CPU des passes d'AXION et les triangles qu'elles
dessinent, et décide sur leur p95 : au-dessus de `budgets.render_prep_ns` ou de `budgets.max_triangles_frame`
trois fenêtres de suite, il prend un cran de dégradation ; les deux sous 60 % de leur budget pendant 30 s, il
rend le dernier cran pris ; jamais deux changements en moins de 10 s. Contre les triangles, les crans de
`deformation` et de `skinning`, qui n'en retirent aucun, sont passés. Chaque changement est journalisé avec sa cause. Un budget à 0 ne
limite rien.

Les crans suivent l'ordre de dégradation du rendu, un à la fois :

| Ordre | Cran | Détail |
|---|---|---|
| 1 | `deformation` | descendue jusqu'à `low` (Q-1) : la bosse reste ; passée si rien de déformé n'est à l'image, ou forcée |
| 2 | biais de LOD | +1 puis +2 ; avec la dégradation de mémoire GPU, le plus sévère des deux s'applique |
| 3 | distance de rendu | `render.max_distance` réduite de 16 blocs en 16, jusqu'à 32 |
| 4 | nodes de détail et d'intérieur | ceux que la definition annote, masqués avec leurs descendants |
| 5 | `skinning` | descendu jusqu'à `low` (Q-1), jamais jusqu'au CPU ; passé sous le backend vanilla ou forcé |
| 6 | plafond d'instances | `budgets.max_visible_instances` divisé par deux, jusqu'à 64 |

Sans cran pris, le calme fait monter `skinning` jusqu'au plus haut niveau utile. Un niveau forcé n'est jamais
changé. `axion.quality.render_depth` compte les crans pris.

Le gouverneur ne touche jamais la simulation du serveur : en M5, aucun de ses niveaux n'a d'effet sur elle,
et la même scène avance au bit près sous chaque profil (R-841). La surcharge du serveur relève de sa propre
dégradation (`axion.sim.degradation_level`, [PHYSICS.md](PHYSICS.md#dégradation)).

Au schéma 11, une definition annote ses nodes de détail et d'intérieur — ceux dont l'absence se voit peu à
distance ou en nombre :

```json
{
  "schema": 11,
  "render": { "detail_nodes": ["volant", "sieges", "retroviseurs"] }
}
```

Chaque nom est un node de l'asset, vérifié à la compilation. L'assembly dans laquelle le joueur est monté garde
ses détails. L'annotation ne change ni la physique ni la collision.

Au schéma 18, une coque qui flotte déclare son **masque d'eau** (ADR-213 D8) : les maillages des nodes nommés, et de
leurs descendants, ne se dessinent pas ; ils écrivent seulement la profondeur, après les surfaces opaques et avant
l'eau, comme le masque du bateau de Minecraft. La surface de l'eau ne traverse plus l'intérieur de la coque :

```json
"render": { "water_mask_nodes": ["masque_eau"] }
```

Modélisez le masque comme un volume qui remplit l'intérieur jusqu'au liston. Le masque passe par les tampons de
Minecraft quel que soit le backend des surfaces ; son rendu sous un shaderpack n'est pas vérifié.

### Distance et détail d'une definition

La section `render` d'une definition, à tout schéma, règle le dessin de ses assemblies :

```json
{
  "render": { "max_distance": 48, "lod_bias": 1 }
}
```

| Champ | Effet |
|---|---|
| `max_distance` | au-delà de cette distance, en blocs, de la caméra à la boîte de l'assembly, elle n'est pas dessinée ; avec `render.max_distance` du joueur, la plus courte l'emporte |
| `lod_bias` | de -2 à 3 : positif, des niveaux de détail plus grossiers ; négatif, plus fins ; ajouté au biais du joueur et à celui de la dégradation, la somme bornée de -2 à 3 |
| `shadow` | `map` ou `contact` : acceptés, pas encore livrés (M9), la definition le dit en avertissement ; `none` |
| `decals` | `true` : accepté, pas encore livré (M9), avec le même avertissement |

Rien de tout cela ne change la physique, la collision ni la distance à laquelle le serveur suit l'assembly.

### Distance et détail d'une assembly

Une assembly peut remplacer l'une ou l'autre valeur de sa definition, en jeu, sans en déclarer une autre
(ADR-194) : montrer de loin le véhicule d'une course, alléger les épaves d'une casse.

```text
/axion view <cible>                    les valeurs de l'assembly, de la definition, et celles qui valent
/axion view <cible> distance 80        de 0 à 100 000 blocs
/axion view <cible> lod 2              de -2 à 3
/axion view <cible> reset              rendre à la definition
```

Du côté d'un mod, au serveur :

```java
assembly.setRenderDistance(OptionalDouble.of(80));
assembly.setLodBias(OptionalInt.empty());        // celui de la definition
```

Chaque joueur qui suit l'assembly reçoit les valeurs ; la sauvegarde les garde (`axion:render_distance`,
`axion:lod_bias`). La composition avec le joueur est la même que pour la definition : sa distance de rendu, plus
courte, l'emporte, et son biais s'ajoute. Minecraft n'envoie une assembly à un joueur que dans la portée de suivi de
son type d'entité — 96 blocs, ou la distance de vue du serveur si elle est plus courte : une distance plus grande ne
fait rien voir de plus loin.

La commande, côté client, vaut pour la session :

```text
/axion render quality                       état de chaque sous-système, et la machine
/axion render quality skinning              un seul
/axion render quality skinning high         forcer un niveau
/axion render quality skinning auto         le rendre au gouverneur
/axion render quality lighting off          passer au backend vanilla
```

Ses réponses suivent la langue du jeu, comme l'overlay de diagnostic (`overlay.enabled`, ou la touche « Overlay de
diagnostic » des Contrôles) ; les journaux et l'archive de diagnostic restent en français.

Dans `axion-client.toml`, `quality.<sous-système>` (`auto` par défaut) rend un niveau durable.
`render.backend = native` ou `vanilla` l'emporte sur `quality.lighting`. Au démarrage, le journal dit le
profil retenu, les cœurs et la mémoire vidéo quand le pilote la donne (`GL_NVX_gpu_memory_info` ou
`GL_ATI_meminfo`).

Un mod lit la même chose par `AxionApi.quality()` et apprend chaque changement par un écouteur : voir
[Écouter et refuser un geste](addons/ecouter.fr.md), « Suivre la qualité ». Il peut aussi **tenir** un niveau, le temps
d'une cinématique par exemple (`AxionApi.forceQuality`), mais seulement sur ce que vous laissez en automatique : une
option `quality.*`, la commande ci-dessus ou un `render.backend` explicite passent devant lui. L'état dit alors « forcé
par le mod … », et quitter le monde rend ce qu'un mod tenait.

`/axion diag dump client` écrit dans `<dossier du jeu>/axion/diag/` une archive locale avec cet état, les capacités du
rendu et la configuration du client, en plus de ce que `/axion diag dump` écrit sur le serveur ; rien n'est envoyé.

## Déclencher un clip sans Java

Au schéma 7, une animation déclare ce qui la joue (`trigger`), dans une grammaire fermée que le serveur évalue
([ADR-174](../decisions/ADR-174.md)) :

| `trigger` | Le clip joue quand… |
|---|---|
| `interact:<node>` | une interaction de ce node a eu son effet |
| `event:<événement>` | cet événement de contenu est émis |
| `var:<variable>` | la variable devient non nulle ; revenue à 0, le clip s'arrête |
| `seat:<siège>:enter`, `seat:<siège>:exit` | une entité s'assoit dans ce siège, ou le quitte |
| `stage:<part>:<étape>` | la part entre dans cette étape de dommage ; un choc qui en franchit plusieurs les joue toutes, dans l'ordre |

```json
"animations": {
  "gyrophare": { "clip": "tourne", "layer": 1, "trigger": "var:gyrophare" },
  "portiere": { "clip": "ouvre", "layer": 2, "trigger": "interact:poignee" }
}
```

Le clip joue depuis son début, sur la couche de l'animation. Ce que le déclencheur nomme doit exister dans la
definition, sinon elle est refusée. Un déclencheur ne lit qu'un fait, jamais l'état d'un autre clip : pas de machine
à états (R-1440).

## Piloter le poids d'une couche, la restreindre à des nodes

Une animation du schéma 7 peut aussi déclarer ([ADR-174](../decisions/ADR-174.md) D4) :

- `weight_source`, une source de l'ANNEXE A.4 qui pilote le poids de sa couche. Chaque client l'évalue à chaque image,
  comme une piste procédurale, depuis l'état que le serveur réplique ; le serveur ne réplique pas le poids. La valeur
  est ramenée dans [0, 1] et remplace le poids que la couche a reçu. Une couche a au plus un poids piloté : deux
  `weight_source` sur la même couche font refuser la definition ;
- `mask`, les nodes de l'asset que la couche anime (256 au plus) ; les autres gardent ce que montrent les couches de
  dessous. Le masque reste à la couche, s'applique au clip qu'elle efface pendant un fondu et se garde à l'arrêt.

```json
"animations": {
  "capot": { "clip": "souleve", "layer": 2, "trigger": "var:capot", "mask": ["capot", "verin"],
             "weight_source": "var.ouverture_capot" }
}
```

Depuis Java, `AnimationControl.play(clip, couche, poids, fondu, masque)` joue un clip la couche restreinte aux nodes
nommés ; une liste vide lui rend tous les nodes, et `play` sans masque garde celui de la couche. Un node inconnu de
l'asset lève `IllegalArgumentException`. `setWeight(couche, poids)` change le poids du clip qui joue sans le relancer —
sans effet visible sur une couche à `weight_source`, que sa source pilote —, et `toggle(clip, couche)` fait comme
`toggle_animation` : le clip repart en sens inverse de là où il en est.

## Cacher un node, poser son émission ou sa teinte

Une interaction peut, au schéma 7, jouer une liste d'actions sur l'état de ses nodes
([ADR-174](../decisions/ADR-174.md)) : les cacher, les montrer, poser leur émission ou leur teinte. Les actions
s'exécutent au serveur, dans leur ordre, au même tick ; l'état se sauvegarde par nom (`axion:nodes`) et part à chaque
joueur avec le snapshot.

```json
"interaction": [
  { "node": "interrupteur", "action": "actions", "actions": [
      { "hide_node": "abat_jour" },
      { "set_material_param": { "node": "ampoule", "param": "emissive", "value": 4 } },
      { "set_material_param": { "node": "ampoule", "param": "color", "value": [1.0, 0.8, 0.5] } }
  ] },
  { "node": "abat_jour_sol", "action": "actions", "actions": [ { "show_node": "abat_jour" } ] }
]
```

- **`action: "actions"`** ne fait que jouer la liste ; avec une autre action (`set_variable`, `attach`…), la liste
  la suit, si elle a eu son effet. Seize actions au plus par interaction, chacune un objet à une seule clé.
- **Une action prime sur le canal** de son node (`visibility`, `emissive`, `color`) : un node caché par `hide_node`
  l'est quel que soit son canal, et une émission ou une teinte posée remplace celle de la piste. Ses enfants en
  héritent, comme d'un canal. `show_node` lève le masque ; le canal reprend la main.
- **Un node caché le reste tant qu'une cause tient** ([ADR-190](../decisions/ADR-190.md), CAP-39) : `hide_node` et
  `show_node` posent et retirent la cause `axion:action`, et elle seule — la porte qu'un mod a cachée ne réapparaît pas
  parce qu'une action passe par là, et inversement. Un remplacement cache par `axion:swap`.
- **Les bornes** : une émission de 0 à 16, une teinte de trois composantes de 0 à 4. Hors bornes, la definition est
  refusée et le journal dit le chemin.
- **Remplacer un maillage** : `{ "swap_mesh": { "node": "pare_brise", "with": "pare_brise_casse" } }` cache
  l'original et montre à sa place le node de remplacement ; `{ "swap_mesh": { "node": "pare_brise" } }`, sans `with`,
  ramène l'original. Dans Blender, modélise le remplaçant **au même endroit** que l'original, de préférence comme son
  enfant : il suit alors ses mouvements. Un node nommé par un `with` n'est pas dessiné tant qu'aucun `swap_mesh` ne
  l'appelle ; un node ne se remplace pas par lui-même.
- **Depuis le Java** ([ADR-190](../decisions/ADR-190.md) D5) : `assembly.nodes()` fait les mêmes choses par le nom du
  node — `hide`, `show`, `swapMesh`, `setEmissive`, `setColor`, et leurs lectures —, pour **tout** node du modèle, qu'une
  action le nomme ou non. Mêmes bornes (une valeur hors bornes ou un node inconnu lève), même sauvegarde et même envoi
  aux joueurs ; au plus 256 nodes d'une assembly portent un état changé. Au serveur seulement, une fois la definition
  compilée.
- **Les causes, depuis le Java** : `hide(node)` pose la cause de ton mod (`<modId>:api`), `show(node)` la retire. Pour
  plusieurs raisons de cacher la même pièce, nomme-les : `hide(node, "monmod:atelier")`, `show(node, "monmod:atelier")`
  ne retire qu'elle, et `hiddenBy(node)` dit lesquelles tiennent. Les causes sont sauvegardées. Si un mod est retiré
  alors qu'il tenait une pièce cachée, elle le reste : `/axion nodes <cible>` montre la cause, et
  `/axion nodes <cible> show <node> <cause>` la retire.

  ```java
  Nodes nodes = assembly.nodes();
  nodes.swapMesh("pare_brise", "pare_brise_casse");
  nodes.setColor("feu_arriere", new Vec3(1.0, 0.1, 0.1));
  nodes.setEmissive("feu_arriere", 4.0);
  ```

## Faire défiler la texture d'un node

Au `schema: 18` ([ADR-217](../decisions/ADR-217.md)), les canaux `texture_u` et `texture_v` d'une piste `procedural`
décalent les coordonnées de texture d'un node : une bande de chenille, un tapis, un liquide qui coule.

```json
"procedural": [ { "node": "tapis", "channel": "texture_v", "source": "surface.tapis.travel", "period": 2.0, "scale": 0.5 } ]
```

- Le décalage est en **unités de texture** : 1 fait un tour. Avec une `period` égale à la longueur d'un motif et une
  `scale` de 1 / `period`, le décalage reste exact après des heures. Ces canaux ne prennent pas d'axe.
- Le décalage vaut 0 au repos et **s'ajoute** de parent à enfant (la visibilité, l'émission et la teinte se multiplient).
- **La texture doit se répéter** : un mesh dont les UV sortent de [0 ; 1] garde sa texture seule, et la répétition du
  matériel fait le reste ; une texture rangée dans un atlas lirait la tuile voisine.
- Deux dessins de décalages différents ne s'instancient pas ensemble : un par décalage. Les deux backends le font.
- Une chenille déclarée (`band`) en pose un d'elle-même, voir [les chenilles](addons/vehicule.fr.md#les-chenilles).
- **Les maillons d'une chenille** (`band.link`, A305) sont des dessins ajoutés à chaque image au client : le maillon
  déclaré est copié le long du tracé de la bande (tangentes aux cercles du barbotin, des galets, du tendeur et des
  rouleaux), avec le même maillage et la même apparence ; les copies se regroupent en une série instanciée par les deux
  backends. Trois niveaux de détail, par la distance de la caméra à l'assembly : maillons (`link_distance`, 24 blocs par
  défaut), bande à texture qui défile (`scroll_distance`, 64), bande à texture fixe au-delà.

## Ressources GPU

- **Maillages** sous-alloués dans des arènes de 16 Mio partagées (VBO, EBO), tampon d'instances
  commun, libération différée de 3 frames sans usage (C-62).
- **Budget** : `budgets.gpu_mem_bytes` borne les maillages du backend natif **et** les textures
  qu'AXION téléverse, mipmaps compris, dans les deux backends ; au-delà, l'asset le moins
  récemment vu parmi les non visibles est déchargé en entier — maillage, textures, handle natif —,
  et se recharge quand il revient (R-750, ADR-133). Les textures de Minecraft qu'AXION ne fait que
  référencer n'y comptent pas.
- **Dégradation** : la tenue du budget passe par des paliers, chacun journalisé avec sa cause
  (§19.12) — `NOMINAL`, `UNLOADING` (des assets non visibles sont déchargés), `FORCED_LOD_1` et
  `FORCED_LOD_2` (les assets en trop sont visibles : un, puis deux niveaux de détail de plus, et autant
  de mips les plus fins retirés aux textures d'AXION, qui se rechargent quatre fois plus petites par mip
  — un LOD ne coûtant que des indices, ce sont les textures qui rendent la mémoire), `DEFORMATION` (la
  déformation est tenue à `Q-1` et rend les tampons du retour élastique et des plis fins ; les bosses restent ;
  palier passé quand il ne rendrait rien), `UNRESOLVED` (plus aucun levier). Entre
  deux paliers de LOD forcé, 10 s : le temps que les textures se rechargent. La descente est immédiate ; la remontée se fait d'un
  palier à la fois, après 30 s sous le seuil et 10 s au moins après la précédente (SM-02). Le
  palier courant est la jauge `axion.render.gpu_degradation_level`.
- **Textures** : décodées et mipmappées hors du render thread, téléversées par Minecraft
  (C-26, ADR-122).
- **Shaders** : ressources du JAR (`assets/axion/shaders/`), rechargés avec les packs de
  ressources. Les variantes — permutations des onze définitions de R-762 — se compilent **à la
  demande**, une étape GL par frame, avec la variante de base en secours immédiat (T-904) ; leur
  nombre est borné par `render.max_shader_variants`. Les sources n'implémentent aujourd'hui que
  `CUTOUT`. Un cache binaire (`GL_ARB_get_program_binary`) garde les programmes dans
  `<gameDir>/axion/cache/shaders/`, invalidé par le hash des sources et la chaîne du pilote
  (R-760, T-905).
- **Thread** : tout appel OpenGL affirme le render thread (INV-12), ce que T-019 vérifie sur le
  bytecode.

## Overlays de debug

`/axion debug <overlay> on|off`, en mode développeur (`-Daxion.dev=true`) (C-67, ADR-121). Sont
tracés `colliders`, `aabb`, `bodies`, `contacts`, `normals`, `joints`, `limits`, `world_tiles`,
`center_of_mass`, `network` (l'emprise à la pose dessinée et au dernier état reçu ; en rouge au-dessus de l'engin, sur un serveur
distant, les écarts de champ de déformation que le serveur a corrigés depuis que l'overlay est allumé), `lod` (l'emprise de chaque assembly dessinée, colorée par son niveau) et
`culling` (retenue en vert, écartée en rouge), et `forces` (la poussée de chaque propulseur, en orange, et les forces
et couples des contrôleurs du dernier tick, de la couleur du mod qui les a posés et nommés par lui, ADR-204 D10), et `clusters` (pour chaque grappe de simulation de la session locale, en bleu la zone de rebasage de 1 024 blocs autour de son origine flottante et les axes de cette origine, en or la boîte de son étendue, ADR-207 D6 ; relue deux fois par seconde), et `legs` (le pied de chaque patte d'un marcheur, vert s'il porte et orange en l'air, et le polygone d'appui des pieds qui portent, ADR-219 D9) ; les joints et leurs plages sont décrits dans
[PHYSICS.md](PHYSICS.md#erreurs-réseau-et-debug). Pour les assemblies animées, `bones` (chaque os, de
son os parent à lui), `nodes` (le repère de chaque node) et `pivots` (l'origine de chaque node animé) :
la pose de la frame, vue à travers la peau, tracée par le contexte de rendu sans attendre la
physique. Éteint, un overlay ne coûte qu'un test de drapeau par frame (R-2280).

La déformation et le dommage ont les leurs (ADR-249) :

| Overlay | Ce qu'il montre |
|---|---|
| `deform_lattice` | la grille de chaque région de déformation à sa forme actuelle (gris), du repos à sa place chaque nœud qui a bougé (blanc), les nœuds ancrés (rose) |
| `deform_heat` | les mêmes arêtes, du bleu (intactes) au rouge (au plafond de déplacement de la région) |
| `strain` | les arêtes selon leur allongement relatif, du bleu au rouge à 20 % et plus ; les cellules déchirées en rose |
| `impacts` | les impacts des 3 dernières secondes (256 au plus) : le point, et un trait le long de la normale, de 0,1 à 2 blocs selon l'énergie (saturé à 100 kJ) |
| `parts` | l'emprise de chaque part, à son nom, colorée par son étape : vert intacte, vert-jaune éraflée, jaune abîmée, orange critique, rouge détruite, gris détachée |
| `damage_zones` | l'emprise de chaque zone de tête, à son nom |
| `subzones` | l'emprise de chaque zone qui a une parente, à son nom, reliée à elle |

Les trois premiers suivent les parts qui bougent et marchent aussi chez un client d'un serveur distant ; l'énergie d'`impacts` y est alors l'énergie de
déformation, non l'énergie totale absorbée. Les emprises de `parts` et des zones sont celles des meshes au repos sur leurs corps, sans les clips ni la
tôle cabossée. Comme tout overlay natif, les trois grilles partagent un budget de segments ; elles n'en prennent que ce que les autres overlays laissent, les plus
proches d'abord. Une plage qui n'y tient pas est omise, et le débordement signalé.

## Mesures

`/axion metrics export` porte, avec les métriques natives, celles que le rendu mesure (ADR-133) :
le temps CPU des passes d'AXION par frame (`budgets.render_prep_ns`), la mémoire GPU tenue et ses
dépassements (`budgets.gpu_mem_bytes`), les instances et les triangles dessinés
(`budgets.max_visible_instances`, `budgets.max_triangles_frame`), et les jauges `axion.render.*` :
backend actif, octets de textures et de maillages, évictions, palier de dégradation, objets GL
vivants, état des shaders du natif, et les niveaux de qualité (`axion.quality.skinning_level`,
`axion.quality.lighting_level`, `axion.quality.deformation_level`, `axion.quality.render_depth`, `axion.quality.changes`). Sur un client relié à un serveur distant, où la commande
tourne sur le serveur, `/axion metrics export client` écrit l'export du client (ADR-144 §2). Sous
le backend natif, le temps GPU de ses passes opaque et translucide est relevé par horodatages GPU,
lus quelques frames plus tard sans jamais attendre le GPU (`axion.render.gpu_opaque_ns`,
`axion.render.gpu_translucent_ns`, relevés perdus `axion.render.gpu_timings_dropped`, ADR-146
§2) ; le backend vanilla n'en a pas, R-741 lui interdisant tout appel OpenGL.

## Vérification

Le **banc de rendu** (ADR-126) lance le client automatiquement sous vanilla, sous le backend
natif et sous un shaderpack (Oculus et Embeddium) : aucune erreur OpenGL (T-471), état rendu
intact (T-472), bascule et retour sous shaderpack (T-480, T-490), compilation à la demande sans
à-coup (T-904, jugée sur GPU matériel seulement, ADR-127), transparence ordonnée (T-476), aucune
texture d'AXION laissée sur le GPU par une bascule de backend (T-481), ressources d'AXION
reconstruites par un vrai changement de resource pack (T-483), temps GPU des passes du natif
connu (ADR-146 §2), culling et LOD des assemblies posées hors du champ, 200 copies d'un cube sans appel
de dessin de plus (T-477), chemins non instancié et indirect à l'image identique (T-478, T-907), 100
assemblies mesurées sous leurs plafonds (T-485), LOD forcé qui rend les trois quarts de la mémoire des
textures (T-484), bras skinné plié là où sa référence CPU le place, au GPU comme au CPU (T-908, R-742),
même image par TBO et par UBO (T-541), plafonds du skinning tenus et comptés (T-542, T-493), os vus à
travers la peau. La CI le joue à chaque push.

## Ce qui n'existe pas encore

Niveaux de qualité des sous-systèmes autres que `skinning` et `lighting`, sonde d'environnement (C-81) et tone mapping (C-83), effet des
définitions autres que `CUTOUT` et `SKINNED` (parallax, clearcoat, sheen, anisotropie,
décalques, ombres reçues, SSR), occlusion culling (C-82, M9), temps GPU par matériau, d'ombre et de
décalques (M9, avec ces passes).

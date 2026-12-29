# Les entrées : tes touches

**AXION ne fournit aucune touche.** Un véhicule se conduit avec les touches de déplacement du jeu (avancer, reculer,
braquer, sauter, s'accroupir) ; tout le reste — les commandes de ton tableau de bord, le rapport de la boîte, le
tangage d'un avion, le mode de la souris — passe par **les touches de ton mod**. Tu les ajoutes comme dans n'importe
quel mod Minecraft : des `KeyMapping` Java, que tu nommes, que tu ranges dans ta catégorie des contrôles et que le
joueur réassigne. Puis tu dis à AXION ce qu'elles commandent, par un **fournisseur d'entrées**.

Pourquoi ce partage : le moteur ne sait pas quelle touche te convient, ni laquelle est déjà prise par un autre mod. Il
sait seulement quelles commandes un siège peut recevoir ; c'est ton mod qui choisit comment le joueur les donne — au
clavier, à la manette, par un autre mod.

Les extraits Java viennent de l'addon témoin, compilé à chaque changement d'AXION. **Il livre exactement les touches que
le moteur donnait avant** : copie-le, renomme-le, change les touches qui ne te plaisent pas.

!!! info "Sans fournisseur, rien ne bouge"
    Sans mod qui en enregistre un, un siège ne reçoit que les touches de déplacement : ses commandes 1 à 16, son rapport,
    son tangage restent au neutre. Les définitions de démonstration d'AXION (`content.examples`) se conduisent donc avec
    l'addon témoin installé, ou avec le mod de ton choix.

## 1. Ce qu'AXION sait lire

À chaque tick du client, AXION demande à tes fournisseurs de remplir une **trame** (`InputFrame`). Elle ne porte que des
nombres, et aucune classe cliente de Minecraft :

| Entrée | Ce que c'est | Ce que le joueur en fait |
|---|---|---|
| `hold(n)`, `n` de 1 à 16 | une **commande tenue** | les `bindings` et les `axes` d'un siège la lient à une variable ou à un levier ; ta fiche dit ce qu'elle fait |
| `press(GEAR_UP)`, `press(GEAR_DOWN)` | des **appuis** | monte et descend d'un rapport, pour une boîte `manual` |
| `pitch(x)`, `roll(x)`, `yaw(x)` | l'**assiette**, de -1 à 1 | les sièges qui la déclarent dans `controls` : nez en haut, roulis à droite, lacet à droite sont positifs |
| `freeLook(true)` | le **regard libre**, tenu | la souris tourne la caméra au lieu de l'axe du siège ([la souris qui pilote](vehicule.md#piloter-a-la-souris)) |
| `press(MOUSE_MODE)` | un **appui** | fait défiler les modes de la souris que le siège propose |
| `press(MOUSE_CENTER)` | un **appui** | ramène le curseur du manche à la souris au milieu de son cercle |

Les touches de déplacement, le saut (frein à main) et s'accroupir (descendre) restent celles de Minecraft : AXION les lit
sur le joueur, tu n'as rien à écrire. F5 reste la touche de perspective du jeu (voir [Caméras](cameras.md)).

## 2. Tes touches

Ce sont des `KeyMapping` ordinaires. L'addon témoin donne à chaque commande la touche qu'elle avait toujours : `G`, `H`,
`J`, `K`, `Y`, `U`, `B`, `N` pour les commandes 1 à 8 ; page précédente, page suivante, début, fin, insertion,
suppression pour 9 à 14 ; `O` et `I` pour 15 et 16 ; `R` et `F` pour les rapports ; le pavé numérique pour l'assiette ;
Alt gauche pour le regard libre ; `Z` et `V` pour la souris.

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleKeys.java:keys"
```

Forge n'accepte de touches qu'au démarrage, avant que la moindre fiche n'arrive : c'est pourquoi les commandes sont
**génériques** (1 à 16) et que chaque fiche dit ce qu'elles font. Tu les déclares au jeu comme n'importe quelle touche :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleKeys.java:register"
```

Les libellés (`key.example_addon.command_1`…) et la catégorie (`key.categories.example_addon`) sont dans les `lang/` de
ton mod, en anglais et en français. Tu peux ajouter **d'autres touches** à côté des seize commandes : un klaxon, un
phare, ce que ton mod fait ; elles n'ont pas à passer par AXION.

!!! warning "Du code client seulement"
    Un serveur dédié n'a pas la classe `KeyMapping`. Range tes touches dans une classe que seul le client charge
    (`@Mod.EventBusSubscriber(value = Dist.CLIENT)`), et n'enregistre le fournisseur que sur un client (section 4).

## 3. Ton fournisseur

Un fournisseur est une classe qui implémente `InputProvider`. Sa méthode `read` reçoit la trame du tick, **neutre**, et
n'y écrit que ce qui ne l'est pas :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleInput.java:read"
```

Deux choses à retenir :

- **Une touche tenue se rapporte à chaque tick où elle l'est.** `isDown()` suffit.
- **Un appui se rapporte une seule fois.** `consumeClick()` rend `true` autant de fois que la touche a été pressée depuis
  l'appel d'avant, et les dépense : la boucle de l'addon témoin les compte. Lire `isDown()` pour un rapport passerait
  un rapport par tick tant que la touche reste enfoncée.

Le moteur t'appelle **une fois par tick** (vingt fois par seconde), que le joueur soit assis ou non, de sorte qu'un appui
fait hors d'un siège ne s'accumule pas. Tiens-toi à quelques microsecondes : c'est le thread du jeu.

### Dire la touche au joueur

Quand le joueur s'assoit, AXION écrit dans la barre d'action une ligne d'aide — « `G` : Contact   `Y` / `U` : Gaz » —
avec le libellé que ta fiche donne à chaque commande. Le **nom de la touche** vient de ton fournisseur :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleInput.java:names"
```

`getTranslatedKeyMessage()` rend la touche telle que le joueur l'a réassignée. Si aucun de tes fournisseurs n'a de nom
pour une commande, la ligne écrit son numéro ; il n'invente jamais une touche.

## 4. L'enregistrer

Le fournisseur s'enregistre avec le reste de ton contenu, pendant la phase d'enregistrement, **sur un client seulement** :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleInput.java:register"
```

et dans le fournisseur de contenu du mod, derrière un test de côté :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleAddon.java:provider"
```

Il s'enregistre sous `<ton mod>:<nom>`. Ton mod n'est **pas exigé du joueur** pour ça : les entrées ne passent pas par le
serveur ; il reçoit seulement ce que le client envoie du siège.

## 5. Plusieurs fournisseurs

Un mod peut en enregistrer autant qu'il veut, et tous ceux de tous les mods sont questionnés, dans l'ordre de leur
identifiant. Leurs trames se **fusionnent** :

| Entrée | Fusion |
|---|---|
| commandes tenues | le OU de leurs bits |
| appuis | leur somme (64 au plus par action et par tick) |
| tangage, roulis, lacet | leur somme, ramenée dans [-1, 1] : deux touches opposées d'un fournisseur et d'un autre s'annulent |
| regard libre | le OU |
| nom d'une touche | celui du premier fournisseur qui en a un |

L'addon témoin le montre : un second fournisseur donne aux deux boutons latéraux de la souris le rôle de rapport
supérieur et inférieur, sans toucher au premier :

```java
--8<-- "java/addon-temoin/src/main/java/com/example/addon/ExampleMouseButtons.java"
```

C'est la forme d'une manette, d'un volant, ou d'un lien avec un autre mod.

## 6. Quand ça ne va pas

- Un fournisseur qui **lève une exception** compte une faute : la trame de ce tick est écartée (rien de ce qu'il avait
  écrit n'est gardé), l'erreur est consignée avec le nom de ton mod, et `content.listener_strikes` fautes de suite (20 par
  défaut) le **désactivent pour la session** (`E-1012`). Une trame réussie remet le compte à zéro. Les autres
  fournisseurs continuent.
- Une commande hors de 1 à 16 ou un axe qui n'est pas un nombre fini lève `IllegalArgumentException` : c'est une faute du
  fournisseur, comme ci-dessus.
- `/axion dev reload` rappelle l'enregistrement de chaque mod, dans le jeu où il tourne (le tien en solo) : tes
  fournisseurs sont réenregistrés, ceux qu'un mod ne déclare plus disparaissent sans rien laisser, et un fournisseur
  désactivé a une nouvelle chance.
- Un serveur dédié ne les appelle jamais : seul le client commande.

## 7. La seule touche qu'AXION garde

La bascule de l'**overlay de diagnostic** (« Overlay de diagnostic » dans les contrôles, catégorie AXION ENGINE, sans
touche au départ) ne commande aucun véhicule : elle reste dans le moteur. Voir [Tester ton addon](tester.md).

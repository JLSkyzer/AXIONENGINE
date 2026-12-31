# Réseau

AXION réplique ses assemblies par son propre canal, `axion:main`. Le format des messages est dans la PARTIE 21 du
cahier des charges et dans les décisions qui l'ont précisé ([ADR-150](../decisions/ADR-150.md),
[ADR-165](../decisions/ADR-165.md)). Ce guide dit ce qu'un administrateur de serveur doit savoir : ce qu'un client
doit avoir pour entrer, ce que le serveur lui envoie, ce qui se règle, et où lire ce qui s'est passé.

## Ce qu'un client doit avoir pour entrer

1. **AXION, dans la même version de protocole.** Forge compare la version du canal pendant la connexion (`AXION-43`
   aujourd'hui). Un client sans AXION, ou d'une autre version de protocole, est refusé par Forge, avec le message de
   Forge (R-1630). La version du protocole ne suit pas celle du mod : elle ne monte que lorsque le format change.
2. **Chaque addon de contenu du serveur, dans la même version.** Le serveur exige du client chaque mod propriétaire
   d'une entrée de son contenu — definitions, modèles, matériaux, groupes de collision, pneus, correspondances de
   blocs, remplacements compris —, dans la version exacte que Forge en donne (`mods.toml`). À un client qui en manque
   un, ou qui l'a dans une autre version, le serveur refuse l'entrée avant le monde, par un message traduit qui nomme
   chaque addon en cause :

   ```text
   AXION : ce serveur exige des addons que votre jeu n'a pas, ou pas dans la même version :
     - policemod 2.1.0 : absent
     - tracteurs 1.4.0 : vous avez la 1.3.2
   ```

   Pourquoi la version exacte : un modèle ou une extension peut changer d'une version à l'autre sans que rien ne le
   dise. Un client qui a **en plus** un addon que le serveur n'a pas entre : le serveur fait autorité, et ce contenu
   ne sert pas.
3. **Chaque contrôleur de véhicule que les fiches du serveur nomment.** Le mod qui l'enregistre est exigé au point 2,
   mais un mod peut n'enregistrer un contrôleur que selon sa configuration : le serveur annonce donc la liste de ceux
   que ses fiches nomment (`vehicle.controllers`), et refuse le client à qui l'un manque, en le nommant :

   ```text
   AXION : ce serveur utilise des contrôleurs de véhicule que votre jeu n'enregistre pas :
     - turbo:gestion
   ```

En solo, le joueur et le serveur intégré partagent les mêmes mods : il n'y a rien à refuser.

## Ce que le serveur envoie

À la connexion d'un client distant, le serveur envoie ses paramètres de simulation (`S2C_Handshake`), puis son
registre résolu (`S2C_Registry`, compressé) : matériaux physiques, groupes de collision, definitions et pneus, les
surcharges de l'administrateur appliquées. Il le renvoie aux joueurs connectés après chaque `/reload`.

Les modèles et les textures ne voyagent jamais : ils viennent des addons installés chez le client (R-1640) — d'où
l'exigence des addons ci-dessus. Un asset qu'un addon présent ne fournit pas, ou qui ne se compile pas, s'affiche par
l'asset de secours (`axion:builtin/missing`) : la pièce manquante se voit, et rien ne s'arrête.

Les correspondances bloc → matériau voyagent avec le registre : le client qui prédit son véhicule en a besoin pour
le contact avec le terrain ([ADR-168](../decisions/ADR-168.md), précision 6d-1).

Les **événements de contenu** — un klaxon, une portière qui claque — partent après le snapshot du même tick
(`S2C_Event`, protocole 13, [ADR-174](../decisions/ADR-174.md)) : aux joueurs qui suivent l'assembly, ou à ses seuls
occupants, selon la definition. Un joueur en reçoit au plus `net.events_per_player_tick` par tick (16) ; au-delà, ils
ne partent pas, et le journal du serveur le dit une fois par seconde.

Les **données d'un mod** qui en fait la demande — une plaque, un propriétaire — partent ensuite (`S2C_CustomData`,
protocole 22, [ADR-190](../decisions/ADR-190.md) D3) : à qui commence à suivre l'assembly, puis au tick qui les change,
dans le débit du joueur ; au plus 1 Kio par mod (`net.max_synced_custom_bytes`). Le guide d'addon dit comment
[les écrire et les lire](addons/ecouter.md#tes-données-chez-le-joueur).

L'**échelle des distances** de la dimension d'un joueur (CAP-113, [ADR-207](../decisions/ADR-207.md) D5) lui est dite
par `S2C_DimensionScale` (protocole 26) : à la connexion si la dimension en a une, à chaque changement de dimension
du joueur et à chaque changement du réglage ; un joueur sans échelle, où qu'il soit, n'en reçoit pas. Son monde prédit
l'applique comme le serveur, rejeux compris, pour la seule dimension que le message nomme ; la déconnexion l'oublie.
Le snapshot (descripteur 20) porte en fin de message l'échelle effective `s_eff` de chaque assembly qui en a une — son
ensemble loin de tout —, un code logarithmique de deux octets (précision de 0,02 %) : l'interpolation et l'extrapolation
des autres clients divisent sa vitesse de `s_eff` pour avancer son chemin, ses tangentes d'Hermite et sa détection de
téléportation de même. La vitesse que la pose expose reste la réelle.

Les **densités de fluide** que le serveur règle ([ADR-213](../decisions/ADR-213.md) D3) partent par
`S2C_FluidDensities` (protocole 31) : la densité en vigueur de chaque type de fluide réglé, de ses trois sources, à la
connexion s'il y en a, puis à chaque changement, dans le débit du joueur ; un message remplace le précédent, et un
message vide dit qu'il n'y en a plus. Le monde prédit du client en porte ses volumes de fluide, qu'il relit à chaque
changement ; un type absent garde la densité que son type déclare, la même des deux côtés. La déconnexion les oublie.

La **rotation** d'une entrée, et celle de chacun de ses corps, tient sur six octets : la plus grande des quatre composantes
du quaternion est omise, les trois autres ont 15 bits, avec un zéro exact (protocole 37, descripteur 23). L'erreur reste
sous 0,009°, soit moins d'un centimètre à 40 blocs de l'origine : le plancher d'une longue rame est chez le client là où
il est au serveur.

L'**azimut d'un occupant debout** (pose `stand`) voyage dans le repère de son siège ([ADR-209](../decisions/ADR-209.md),
tranche 7, protocole 38, descripteur 24), sur un octet au 360/256 de degré : son client l'envoie par `C2S_Azimuth` quand il
change d'un pas, et une fois par seconde sinon ; le serveur vérifie qu'il occupe ce siège et le répète dans les snapshots,
deux octets par occupant debout plus un pour leur nombre, seulement quand la liste a changé. Un autre client ne peut pas le
déduire du lacet monde du joueur : au passage de la verticale, celui du siège fait un demi-tour d'une image à l'autre, et
celui du joueur arrive plus tard. Les drapeaux d'une entrée tiennent depuis sur un entier variable : un ou deux octets pour
tout ce qui change souvent, trois pour une entrée qui porte des modificateurs de paramètres, des lectures ou des azimuts.

La **vitesse linéaire** d'une entrée voyage sur trois `i16` au pas de 300/32 767 m/s (9,2 mm/s), tant qu'aucune
composante ne sort de ±300 m/s. Au-delà — un avion, un missile, un engin spatial (CAP-107,
[ADR-211](../decisions/ADR-211.md) D7, protocole 32, descripteur 22) —, son pas x porte la marque −32 768 (que le bornage
ne produit jamais) et ses trois composantes suivent en `f32` : 12 octets de plus pour cette entrée seulement. L'interpolation et
l'extrapolation des autres clients prennent cette vitesse entière. La **vitesse maximale effective** d'une assembly part
dans ses données d'entité ; le monde prédit du conducteur la reçoit par `SET_SPEED_LIMIT` et borne son véhicule comme le
serveur.

### La déformation et le dommage

Le serveur seul décide d'un choc, de ce qu'il casse et de ce qui se déchire ; le client montre et touche la même tôle
([ADR-240](../decisions/ADR-240.md), protocole 42). Son véhicule prédit freine contre l'obstacle sans attendre ; la bosse, elle,
arrive avec la réponse du serveur.

- **Un choc** part au tick même par `S2C_Impacts` : quelques dizaines d'octets, que le client rejoue avec le même calcul. Aucune
  donnée par sommet ne voyage. Au plus `net.max_impacts_per_packet` par tick, les engins les plus proches d'abord.
- **Le champ entier** part par `S2C_DeformSnapshot` : à qui arrive devant un engin déjà abîmé, après une réparation, ou quand un
  écart se voit. Devant une casse automobile, les épaves arrivent une à une, les plus proches d'abord, à
  `net.max_deform_snapshots_per_second` (4) ; jusque-là, une épave se montre avec sa forme d'origine. Tout ce que son étape de dommage
  change (paramètres, sources) est là dès le premier tick, par `S2C_DamageState`.
- **La vérification** : toutes les `net.digest_interval_ticks` (40), le client renvoie une empreinte par région. Une région qui
  manque est renvoyée. Une région différente au même choc est une **divergence** : elle se compte (`axion.det.divergences`), se
  journalise et se renvoie ; à `net.divergence_tolerance` (3), cet engin passe par instantanés pour ce joueur.
- **Deux modes.** `RECONSTRUCT` (les chocs, rejoués) quand le client et le serveur ont le même profil déterministe, validé ; sinon
  `SNAPSHOT` : seules les régions touchées partent, à `net.max_deform_snapshots_per_second_fallback` (16). Le jeu est le même, le débit
  plus élevé. Un serveur peut l'imposer à tous avec `net.deform_replication = "snapshot"` : à essayer si des bosses diffèrent d'un joueur
  à l'autre. Un client sans bibliothèque native reçoit les étapes de dommage seules.
- **Le débit** du joueur se partage dans cet ordre : la correction du véhicule qu'il conduit, le mouvement, les étapes, les chocs, les
  instantanés. Ce qui est retenu reste dû ; rien ne se perd.

`/axion metrics` donne `axion.net.deform_bytes`, `deform_impacts_sent`, `deform_snapshots_sent`, `deform_digests_compared` et
`deform_resends`.

### Les variables par siège

Au schéma 7, une variable déclare `"scope": "seat"` pour avoir **une valeur par siège** — la radio de chaque place, la
liseuse du passager ([ADR-174](../decisions/ADR-174.md) D2). La definition doit avoir des sièges.

```json
"variables": { "radio": { "type": "int", "min": 0, "max": 9, "scope": "seat", "write": "seat", "persist": true } }
```

- **L'écrire** : une commande liée d'un siège écrit la valeur de ce siège ; une interaction `set_variable`, celle du
  siège de qui clique — debout, elle est refusée ; l'API, `variables().set("radio", "passager", 3)`.
- **La lire** : `var.radio` lit la valeur du siège qu'occupe le joueur local (son défaut s'il n'est pas assis) ;
  `var.radio.passager` lit un siège nommé, ce que voit tout le monde. Un déclencheur nomme toujours le siège :
  `var:radio.passager`. L'API lit par `variables().get("radio", "passager")` ; `get("radio")` est refusé.
- **Ce qui part** : chaque joueur reçoit la valeur de chaque siège, selon `replicate` (descripteur 11). Elle se
  sauvegarde par nom de siège si elle est `persist`. Elle ne se prédit pas : le conducteur la voit changer au snapshot.
- **Ce qui la refuse** : un paramètre réglé, un treuil, une action d'étape — rien n'y situe un siège.

## La prédiction du véhicule piloté

Un joueur qui conduit un véhicule, sur un serveur distant, le voit répondre à ses touches tout de suite : son client
simule ce véhicule dans un monde à lui, pendant que le serveur, seul juge, simule le vrai
([ADR-168](../decisions/ADR-168.md)). À chaque tick où le véhicule avance, le serveur renvoie au conducteur l'état qui
fait foi (`S2C_Correction`) ; le client le compare à ce qu'il avait prédit, et rejoue ses entrées depuis cet état
quand ils diffèrent. La correction porte aussi l'état de ce qui est attaché au véhicule, une remorque tirée à la corde
par exemple, que le client prédit avec lui : la remorque répond tout de suite, et se dessine au même instant que la
voiture ([ADR-171](../decisions/ADR-171.md)). La reprise se lisse à l'écran en 200 ms, au lieu de sauter ;
au-delà d'un écart, elle se fait d'un coup : `net.snap_threshold` (2 blocs) jusqu'à 20 m/s, puis en proportion de la vitesse —
4 blocs à 40 m/s, 16 au plus par défaut — pour qu'un décalage d'un ou deux ticks se lisse à toute allure
([ADR-225](../decisions/ADR-225.md)). La même règle vaut pour les véhicules des autres joueurs. Le client n'envoie que ses entrées,
jamais un état : il ne peut rien imposer au serveur (INV-02).

La prédiction ne tourne pas :

- en solo, ni chez l'hôte d'un monde ouvert : la latence y est nulle, rien à prédire ;
- si le joueur la coupe (`net.prediction`), ou si le serveur ne la permet pas (`server.allow_client_prediction`) ;
- au-delà de `net.prediction_max_ping` (400 ms) de latence du lien, l'attente des entrées dans la file du serveur non
  comprise (une rafale d'entrées après un à-coup ne la coupe pas) : elle revient sous 90 % de ce seuil
  (`net.prediction_reenable_ratio`), pour ne pas basculer d'un état à l'autre au seuil même ;
- si plus de `net.prediction_max_corrections` des 100 dernières corrections l'ont démentie : elle se retente d'elle-même
  100 corrections plus tard. Une correction qui n'acquitte aucune entrée neuve ne compte pas : le client figé à son
  chargement en reçoit des dizaines d'un coup, et elles ne disent rien du lien ;
- tant que le client n'a pas les chunks où se trouve le véhicule, à l'arrivée du joueur ou après une téléportation : le
  véhicule arrive souvent avant son chunk. Elle s'ouvre au tick où le chunk est là ;
- tant que le client n'a pas compilé la definition d'une assembly voisine, à l'ouverture seulement : une voie portée par un
  module manquerait sous l'engin.

`/axion metrics export client` dit ce qu'elle coûte au fil principal du client : les pas neufs prédits et leur temps
(`axion.prediction.steps`, `.step_ns`), les corrections traitées et leur temps, rejeu compris
(`axion.prediction.corrections`, `.reconcile_ns`), les pas rejoués (`.replayed_steps`) et les corrections acceptées
sans rejeu (`.accepted`).

Coupée, le véhicule s'affiche comme les autres, interpolé ; le passage d'un affichage à l'autre se lisse aussi. Le
client règle lui-même la file de ses entrées au serveur (protocole 10) : il la tient au plus juste, une entrée par tick,
pour n'ajouter aucune latence. Dès que le chemin d'un seul tick passe `net.snap_threshold` (40 m/s par défaut), il garde deux entrées de
marge et n'ajuste plus : en retenir ou en ajouter une déplacerait le véhicule de tout ce chemin à l'écran (R-2413).

La première prise du volant d'un lancement paierait sinon, au fil du jeu, le chargement des classes de ce chemin. À la
première connexion à un serveur distant, un fil de fond de basse priorité les charge et répète à blanc la logique de la
prédiction sur des données inventées ([ADR-195](../decisions/ADR-195.md)). Il n'y a rien à régler ; en solo, rien ne
part.

Le journal du client le dit, une fois par changement :

| Ligne | Quand |
|---|---|
| `AXION : prédiction : monde prédit ouvert pour <véhicule> (entité <n>)` | le joueur prend le volant d'un véhicule prédit |
| `AXION : prédiction coupée — <cause>` | elle se coupe, ou sa cause change : la latence, le taux de corrections, un réglage |
| `AXION : prédiction rétablie` | la cause a cessé |
| `AXION : prédiction : monde prédit fermé` | le joueur descend, ou la prédiction se coupe |
| `AXION : prédiction échauffée en arrière-plan : <n> classes, <m> ms` | après la première connexion à un serveur distant ; `échauffée en partie`, suivi des causes, si une étape a échoué |

## Ce qui se règle

- **`axion-server.toml`** : la prédiction des clients, l'expulsion d'un client dont les entrées sortent des bornes,
  l'autorité expérimentale des particules. Certaines options de `axion-common.toml` sont imposées au client par le
  handshake : la colonne « serveur » de [`CONFIGURATION.md`](CONFIGURATION.md) les désigne.
- **`axion-server-overrides.toml`** : des multiplicateurs bornés sur les matériaux, les definitions et les pneus, et
  des correspondances de blocs, sans écrire de mod. Son format :
  [`CONFIGURATION.md`](CONFIGURATION.md#axion-server-overridestoml). Les clients reçoivent les valeurs surchargées
  avec le registre ; ils n'ont pas besoin du fichier.

## Ce que dit le journal du serveur

| Ligne | Quand |
|---|---|
| `AXION : addons de contenu exigés des clients (ADR-165) : {…}` | au démarrage : chaque addon exigé, avec sa version |
| `AXION : connexion de <joueur> refusée, addons manquants ou d'une autre version : …` | à chaque refus, avec chaque addon en cause |
| `AXION : surcharge appliquée — …` | au démarrage et à chaque `/reload` : la valeur avant et après |
| `AXION : surcharge refusée — …` | au démarrage et à chaque `/reload` : la cause du refus |
| `AXION : registre rechargé renvoyé à <n> joueur(s) distant(s)` | après un `/reload` |

`/axion status` résume l'état : la ligne `réseau` (version du protocole, taille du registre envoyé) et la ligne des
surcharges de l'administrateur (combien ont été appliquées, combien refusées).

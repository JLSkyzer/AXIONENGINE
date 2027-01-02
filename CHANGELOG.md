# Journal des modifications

Le format suit [Keep a Changelog](https://keepachangelog.com/fr/1.1.0/) et le
projet suit le [versionnement semantique](https://semver.org/lang/fr/).

Chaque jalon termine doit mettre ce fichier a jour : c'est une case de la
Definition of Done (PARTIE 37.3).

## [Non publie]

### Ajoute
- **Un choc fort plie vraiment la tôle** (recette de M6, amendement A445, ADR-253, R-1211, R-2294 à R-2298, T-1770 à T-1780) : une voiture de deux tonnes lancée contre un mur gardait de 0 à 2 cm de creux, elle en
  garde 15 cm à 4 m/s et 70 cm à 20 m/s. La tôle effaçait un choc trop fort pour ses cellules, et une pièce nommée sur plusieurs nodes prenait l'acier massif au lieu de son matériau. Un mur enfonce maintenant toute la face
  qu'il rencontre, un poteau sa largeur ; la tôle serrée se plie en accordéon ; une grande pièce cède autant que sa taille le permet ; un engin posé sur un autre ne l'enfonce plus sans fin en tremblant. `axion:sheet_metal` est plus tendre et ne revient presque plus.
  `DET_KERNEL_VERSION` 3, compilateur 21 : les assets se recompilent au premier lancement ; ni ABI, ni protocole, ni sauvegarde ne changent.
- Un engin écrasé ne traverse plus le sol (recette de M6, amendement A446, FM-22, R-1270, R-2299, T-1781 à T-1783) : quand le moteur endormait une partie d'une pile qui bougeait encore, les corps endormis s'enfonçaient dans ce qui
  les portait, puis en étaient expulsés. Ils restent en place, et se réveillent ensemble. Un engin serré entre deux appuis ne se cabosse plus d'une énergie qu'il ne perd pas, et un engin posé dont la tôle change repose aussitôt sur sa forme nouvelle. Ni ABI, ni protocole, ni sauvegarde ne changent.
- Un engin posé sur une épave ne part plus tout seul avec elle (recette de M6, amendement A447, ADR-248, R-1054, T-1784, T-1785) : les deux avançaient de 9 cm par seconde en tremblant, et la tôle se marquait sans fin. Un engin
  qui force contre ce qui le porte ne le déplace plus. Ni ABI, ni protocole, ni sauvegarde ne changent.
- Une tôle peut être aussi tendre qu'un toit de voiture (recette de M6, amendement A448, ADR-253, T-1786) : `hardness_pressure` descend jusqu'à 1e4 Pa, au lieu de 1e5. En dessous de 1e5, le matériau était refusé et la pièce
  devenait de l'acier massif. Aucun matériau livré ne change ; un matériau de mod sans dureté déclarée et dont `yield_strength` est sous 33 kPa devient plus tendre. Ni ABI, ni protocole, ni sauvegarde.
- Un serveur dédié garde les dégâts reçus juste avant son arrêt (recette de M6, amendement A439, ADR-251, R-2286, T-1760, T-1764) : ils revenaient à la dernière sauvegarde automatique, jusqu'à cinq minutes plus tôt.
- Rouvrir un monde solo sans quitter le jeu ne projette plus les engins garés (recette de M6, amendement A439, ADR-251, T-1758, T-1759) : ils naissaient sur leur propre fantôme de la partie d'avant. ABI 92 ; ni protocole,
  ni sauvegarde ne changent.
- Une charge posée sur une tôle y laisse un creux qui dure (recette de M6, amendement A440, ADR-252, R-2287, CAP-126, T-1761, T-1762) : un char sur le toit d'une voiture l'enfonce, jusqu'à ce que la tôle le porte ou
  jusqu'à sa borne. Et racler un quai ne pousse plus la tôle le long d'elle-même (R-2288, T-1763) : ce qui frotte use, ce qui appuie creuse.
- Un engin à boîte automatique qui patine pousse sans à-coups (recette de M6, amendement A443, ADR-159, R-2293, T-1769) : dans la boue, sur la glace ou contre un obstacle, la boîte montait et redescendait sans fin, et
  coupait le couple à chaque fois. Ni ABI, ni protocole, ni sauvegarde ne changent.
- Une hélice, un ballast ou un propulseur qui dépasse sur un chunk pas prêt n'arrête plus le serveur, ni un engin de plus de 64 m (recette de M6, amendement A441, R-2289, T-1765, T-1768).
- `/axion damage <cible> hit <énergie>` frappe vraiment (recette de M6, amendement A442, R-1762, T-1766, T-1767) : la commande échouait toujours. Un mod n'a plus à dire l'aire, la masse ni l'origine d'un impact.
- Un engin fait de plusieurs colliders ne s'accroche plus sur ses propres jointures (recette de M6, amendement A438, ADR-202 D7, R-645, T-1755 à T-1757) : ce qui frôlait son flanc butait sur la face cachée entre
  deux pièces, le freinait d'un coup et poussait la tôle le long d'elle-même, une bosse que rien ne montrait. Une glissière en tronçons se longe aussi à 90 m/s. Ni ABI, ni protocole, ni sauvegarde ne changent.
- Un engin garé à cheval sur deux chunks revient où il était (recette de M6, amendement A437, R-644, T-1753, T-1754) : à la réouverture d'un monde, il naissait dans le mur posé à la place du chunk pas encore là, et
  en était expulsé, déplacé et parfois cabossé. ABI 91 ; ni protocole, ni sauvegarde ne changent.
- `axion-cli deform` dit pourquoi un impact trop faible ne plie rien (recette de M6, T-1391) : la contrainte donnée est sous la limite d'élasticité de la pièce.
- Les bancs natifs mesurent à pleine vitesse sous Windows (recette de M6, amendement A436, R-2285, T-1752) : le système ralentissait un banc sans fenêtre, qui rendait le double. Version 2 du harnais Rust : ses
  mesures ne se comparent pas à celles d'avant. Rien ne change en jeu.
- Un véhicule cabossé qu'on laisse derrière soi le reste (recette de M6, amendement A435, ADR-241 D15, R-2284, T-1749, T-1750) : quand son tronçon se déchargeait, ses bosses et ses dégâts repartaient à la dernière
  sauvegarde automatique, ou disparaissaient. Le format des sauvegardes ne change pas.
- Un mod sait qui a posé un véhicule (recette de M6, amendement A435, ADR-241 D7, T-1751) : `assembly.placer()` rend l'identifiant du joueur. AXION n'en tire ni clé, ni propriété.
- Un mod lit et redresse la tôle d'un engin (recette de M6, amendement A434, ADR-243 D16 et D17, R-2283, CAP-11, T-1746 à T-1748) : `assembly.deformation()` dit de combien chaque pièce est enfoncée, et
  `restore("capot", 0.1f)` la redresse coup par coup. Un écouteur apprend qu'une pièce change d'étape, qu'une tôle vient de plier, qu'une attache est revenue avec son engin. `/axion deform show` liste les régions
  cabossées, et `reset` se voit tout de suite chez les joueurs, qui gardaient la bosse un moment. Ni protocole, ni sauvegarde ne changent.
- Une grande coque cabossée à cheval sur deux tuiles de déformation reste d'un seul tenant (recette de M6, amendement A433, R-2282, CAP-128, T-1745) : un choc violent pouvait y laisser un pli net à la jonction.
  `axion-cli deform` montre la même chose que le jeu. Compilateur 20 : les assets se recompilent au premier lancement ; ni ABI, ni protocole, ni sauvegarde ne changent.
- Chaque pièce d'un engin règle ce qu'elle fait aux entités (recette de M6, amendement A432, CAP-21, T-1744) : `parts[].damage.entities` et `parts[].damage.occupants`, au schéma de definition 22, remplacent pour une
  pièce la règle de l'engin. Un pare-buffle blesse trois fois plus, un matelas pousse sans blesser. ABI 90 ; ni protocole, ni sauvegarde ne changent.
- Un serveur peut envoyer la déformation par instantanés à tout le monde (recette de M6, amendement A431, T-820c) : `net.deform_replication = "snapshot"`, à essayer si des bosses diffèrent d'un joueur à l'autre. Par défaut,
  `auto` : les chocs quand les deux machines calculent pareil, les instantanés sinon. Le fichier de configuration livré avec le mod montre aussi cinq clés du dommage qu'il avait oubliées.
- Refaire les formes de collision de plusieurs tôles cabossées dans le même tick se partage entre les cœurs du processeur (recette de M6, amendement A430, R-1273, CAP-53, T-1743), au lieu d'occuper seul le tick du serveur. Le
  résultat est le même au bit près, quel que soit le nombre de cœurs.
- Le coût d'une tôle cabossée pour la carte graphique est mesuré, aux cinq niveaux de qualité (recette de M6, amendement A429, R-1297, T-910, T-1435) : intacte ou réparée, elle se dessine au prix
  d'une tôle rigide. Fiche dans `docs/mesures/`, banc `./gradlew runRenderMesureDeformation`. Les bancs natifs de la déformation (B-18, B-19, B-21, B-24) s'archivent tous de la même façon.
- Une tôle réparée, ou dont le rebond est fini, ne coûte plus rien à dessiner (recette de M6, amendement A428, INV-16, R-1294, T-1740 à T-1742) : le rendu relisait des zéros à chaque sommet, pour toujours. Et une
  bosse réparée de loin ne réapparaît plus quand on s'approche. Ni ABI, ni protocole, ni sauvegarde ne changent.
- L'overlay de debug `network` montre, au-dessus d'un engin, les écarts de déformation que le serveur a corrigés chez ce joueur (recette de M6, amendement A426, §31.4, T-1721). Et une tôle réparée plie de nouveau
  sous la charge posée dessus : le solveur gardait le creux d'avant (ADR-235 D4, T-1736).
- Deux tôles cabossées ne partagent plus la même place dans la mémoire de la carte graphique (recette de M6, amendement A426, R-1240, T-903, T-1738) : après assez d'engins créés, cabossés et retirés, le pool des
  pages du champ se trompait de longueur en découpant un trou, et prêtait une place deux fois ou la perdait. L'une montrait alors la bosse de l'autre.
- Un feu ou un cactus abîme la pièce qu'il touche (recette de M6, amendement A426, R-1181, T-847, T-1737) : jusqu'ici, aucun bloc du monde n'atteignait un engin. L'étiquette de blocs `axion:harms_assemblies` dit lesquels.
- Ce qui est monté sur une tôle la suit chez tous les joueurs (recette de M6, amendement A425, CAP-124, R-1282, T-1718 à T-1720) : le siège, la vue et les repères d'un engin cabossé se déplacent aussi chez le
  client, et le conducteur d'un serveur distant prédit la roue grippée que le serveur grippe. Une région rompue l'est encore après une sauvegarde et chez un joueur arrivé plus tard. Une sauvegarde d'avant se relit ;
  ni ABI, ni protocole ne changent.
- Les sept overlays de debug du jalon M6 (ADR-249, amendement A427, T-1722 à T-1735) : `deform_lattice`, `deform_heat`, `strain`, `impacts`, `parts`, `damage_zones` et `subzones`, avec `/axion debug <overlay> on|off`. Les trois premiers sont tracés au natif dans le repère de la part de chaque région et marchent aussi chez un client d'un serveur distant ; éteints, ils ne coûtent qu'un test de drapeau. Les trois grilles ne prennent que ce que les autres overlays laissent du budget de segments (A428, T-1739). ABI 89 ; ni protocole, ni sauvegarde ne changent.
- Les cibles de forme d'un modèle se dessinent (recette de M6, ADR-247, amendement A421, R-1261, R-762, T-956, T-1700 à T-1709) : une *shape key* de Blender, déclarée dans
  `deformation.extras.morphs[]`, prend la forme que l'auteur a modelée à mesure que la tôle s'abîme. Elles se déclaraient sans effet depuis A409. L'import les lit, la section `MORF` du conteneur (1.3) les
  porte, les deux moteurs de rendu les montrent ; `axion-cli inspect` les nomme. Compilateur d'assets 19 : chaque asset se recompile une fois. Ni ABI, ni protocole, ni sauvegarde ne changent.
- Le banc de régression accepte une hausse **expliquée** : une mesure qui coûte plus pour une raison dite et datée, avec son plafond, ne bloque plus la CI ; au-delà du plafond, elle la bloque toujours (R-2251, ADR-142). Première
  entrée : la compilation d'un asset (B-09), qui prépare depuis A416 la version découpée des tôles, une fois par asset.
- Les clés de dommage que la definition écrivait sans effet agissent (recette de M6, amendement A419, R-595, R-1232, R-1250, R-1260, R-1275, T-851, T-1636 à T-1644) : `parts[].meshes` change ce qu'une part
  montre à chaque étape et `parts[].collider_variants` ce qu'elle heurte, par des nodes du modèle (schéma de definition 22) ; `hide_when_destroyed` fait disparaître une part détruite ; `no_deform` garde une
  part rigide et `deformation.enabled: false` éteint la déformation d'une definition ; `deformation.min_quality` en relève le plancher ; `deformation.extras.bones[]` (schéma 22) fait tourner un os avec
  la bosse. Une clé qui attend M7, M8 ou M9 le dit au chargement, et un essai refuse désormais toute clé de schéma que rien ne lit. ABI 88, `DEFN` 17 ; ni protocole, ni sauvegarde ne changent.
- La qualité de la déformation se règle (recette de M6, amendement A418, R-750, R-844 à R-847, T-1634, T-1635) : `/axion deform quality`, l'option `quality.deformation` du joueur, celle de l'installation
  (`deformation.quality`) quand il laisse `auto`. Sous surcharge, le rendu la baisse avant les niveaux de détail, jamais au point de perdre une bosse ; le dernier palier du budget de mémoire GPU rend les tampons du retour
  élastique et des plis fins. La mémoire du champ compte enfin dans ce budget, et le diagnostic l'affiche. Une animation déclenchée par `stage:<part>:<étape>` se joue : elle était acceptée et jamais tirée (R-1440, T-1633).
- Le régime d'une hélice ou d'un rotor se lit (lot d'avant la recette de M6, amendement A412, R-1097, CAP-17, T-1593 à T-1599) : la source `thruster.<n>.rpm` (schéma de definition 22) donne les tr/min de l'arbre qui mène
  le propulseur, autorotation moteur coupé comprise, au tableau de bord, aux pistes et à `VehicleView.thrusterRpm(nom)`, au serveur et chez tous les clients ; un propulseur direct n'en a pas. Deux octets par état de
  véhicule envoyé quand l'arbre tourne, aucun sinon. Le sous-marin d'exemple affiche le régime de son hélice. ABI 87, `SIM_OUT` 27, descripteur de snapshot 27, protocole `AXION-43` : client et serveur se mettent à jour
  ensemble ; rien ne change dans les sauvegardes. Rien n'a été joué en jeu.
- Les combinaisons d'avion et de remorque, essayées au natif (lot d'avant la recette de M6, `crates/ax-physics/tests/combinaisons_air_remorque.rs`) : un planeur remorqué par une corde derrière un remorqueur à vitesse tenue
  (même vitesse, corde qui ne rompt ni ne claque, nez dans l'axe, deux vols aux mêmes bits), une nacelle pendue à un ballon à gaz (altitude moyenne d'équilibre de la formule d'ADR-214 pour les deux masses, corde qui porte
  le poids de la nacelle), une voiture qui tire une remorque à deux roues en ligne droite et en courbe (attelage tenu à 10 cm, remorque dans le sillage). Pas faits : le véhicule au levier qui remorque, la moto à pièces
  articulées, le passager debout sur un marcheur ; rien de joué dans le vrai jeu.
- L'API du dommage, les outils et les attaches (M6, chantier 10, ADR-243, amendement A406, C-71, CAP-11, CAP-15, CAP-123, part de CAP-21, T-895, T-1500 à T-1515) : `damage()` applique un impact
  avec son auteur et rend un ticket (statut, énergie absorbée et restante, traversée, point de sortie, parts touchées) ; un `DamageListener` refuse ou réduit les impacts qui entrent par Java et,
  par un facteur par assembly et par tick, les chocs physiques du natif ; trois multiplicateurs de dégâts subis par dimension (bosses, santé, arrachement), surchargeables par dimension ; un journal
  des gros dégâts relu par l'API, la commande et les écouteurs ; `sweep` et `overlap` contre la collision déformée ; le transfert de dommage d'une attache (une réception par assembly) ; l'acteur des
  attaches et `allowDetach` ; `touchingGround` sur toute assembly ; `/axion sim pause|resume|step|budget`, `/axion damage`, `/axion repair`, `/axion deform` ; un autorisateur de commandes facultatif
  (sans avis, Forge décide). **Le moteur n'enregistre plus aucune touche** de véhicule : `InputProvider` est la seule porte, `VehicleKeys` est supprimé et l'addon témoin porte les touches de l'exemple ;
  seule la bascule du diagnostic reste, sans touche par défaut. `SIM_IN` 169 et 170, sous l'ABI 84 (réservée ; la version courante est 85 avec le chantier 6b). Pas faits : la surcharge de CAP-21 par part, l'overlay du dommage, `DeformationView`, `applyVanilla`.
  Rien n'a été joué en jeu ; aucun GameTest joué.
- La déformation voyage (M6, chantier 7, C-51 à C-54, ADR-240, amendement A403, CAP-123 côté client, R-1641, R-1670 à R-1677, R-1693, T-1440 à T-1458) : un choc part
  au tick même, arrondi, et le client distant rejoue le même champ ; il marche dans le creux et son véhicule prédit s'y appuie. Qui arrive devant des épaves les reçoit une à une, les
  plus proches d'abord ; une empreinte par région, datée du dernier choc, vérifie que les deux côtés sont égaux, et un écart se renvoie seul. Deux modes, chocs rejoués ou
  instantanés. Les étapes et la santé des parts se répliquent. La place des fentes entre dans l'instantané (version 2). Un engin retenu devant un terrain pas prêt le dit à
  son conducteur (`hud.terrain_hold_message`), à l'API (`Assembly.heldByTerrain()`) et au tableau de bord (`vehicle.held`), et son monde prédit le tient au lieu de sauter.
  L'effet d'une étape de dommage suit la plus haute étape atteinte, quel que soit l'ordre des facteurs déclarés.
  Protocole `AXION-42`, descripteur 26 : client et serveur se mettent à jour ensemble. Rien n'a été joué en jeu ; le coût de la prédiction n'est pas mesuré au calme.
- La sauvegarde du champ et de l'état de départ (M6, chantier 8, ADR-241, amendement A404, CAP-38, CAP-129, R-1701, R-1711, R-1721, R-1743, R-1746, T-437, T-828,
  T-1460 à T-1479, B-24) : un véhicule garde, d'une session à l'autre, son champ de déformation (déchirures comprises), la santé et l'étape de chaque part, l'énergie
  encaissée en nombre complet, et celui qui l'a posé. Les régions et les parts se retrouvent **par leur nom** (une definition qui en réordonne ou en retire garde le
  champ des autres) ; une résolution changée se ré-échantillonne une fois et se dit, rien ne se perd en silence. Une épave naît abîmée (`initial_state`, schéma de
  definition 20) et montre son champ dès la première page. La file de dommages se vide avant d'écrire ; `persistence.max_bytes_per_assembly` s'applique enfin et passe
  de 64 Kio à 512 Kio (mesuré : une région pleine de 16 nœuds par axe pèse 6 Kio ; le pire cas de 32 régions pleines, sans compression, fait 394 000 octets) ; seules les assemblies actives
  comptent pour le plafond de cabossage. Le journal de secours est rangé dans le dossier du monde. Sauvegarde NBT 10 (migration 9 vers 10), instantané de déformation
  version 2 (partagé avec le chantier 7), aucune ABI ni aucun protocole ne change (l'instantané gagne huit octets d'en-tête par région, le schéma 22 du chantier 6b cumule le 20). Les GameTests sont écrits et compilés, non joués.
- Ce qui est monté sur la tôle la suit (M6, chantier 9, CAP-124, ADR-242, amendement A405, R-932, R-940, R-941, R-1053, R-1100, T-950, T-1480 à T-1498) : un siège, une vue, un feu,
  un capteur, un socket, une roue, un propulseur et une surface portante prennent le déplacement plastique que leur tôle a gardé, en position seule ; la definition règle ce que
  ça change à la conduite (`deformation.follow`, schéma de definition 21) : l'ancrage d'une roue, le point de poussée, la portance, la traînée. Une roue dont l'ancrage a trop bougé
  (`vehicle.max_suspension_misalignment`) ou dont la région est rompue se grippe (`JAMMED`). Un socket dont la part porteuse est perdue devient invalide et libère ses attaches
  (`carrier_lost`). `drives_joint` est exécuté : la pose animée devient la cible du servo du joint. `DEFN` 16, ABI 86 (`axion_follow_read`), matériau d'exemple `axion:sheet_metal`
  (indentation 3,0e5 Pa, **de conception, non mesurée**). **Pas encore** : le véhicule d'un autre joueur chez un client (chantier 7), le détachement, la rupture de liaison et les
  débris (M7) ; rien n'est joué en jeu, les trois GameTests sont écrits et compilés.
- La collision suit la tôle (M6, chantier 5, C-45, ADR-238, amendement A401, CAP-123 côté serveur, CAP-127, R-1274, T-855 à T-858, T-1400 à T-1419) : un collider
  dont le champ a bougé de plus de 4 cm est retaillé en convexes, 64 au plus, qui descendent dans le creux ; joueurs, mobs, rayons et solveur lisent au
  serveur la forme de cet engin, une assembly intacte ou réparée partage celle de sa definition. Corps fixes et menés compris. Rien ne se
  réveille, aucune vitesse ni aucune masse ne change ; 8 refits par tick, les plus proches d'un joueur d'abord. ABI 82, opcode 161, correctif P9 de Rapier,
  métriques `axion.refit.*`. Le monde prédit du client et l'envoi des chocs au champ viennent avec les chantiers suivants ; rien n'a été joué en jeu.
- La tôle se déchire, et le moteur lit les régions du compilateur (M6, chantier 4b, ADR-245, CAP-128, amendement A408, R-1280 à R-1283, T-1540 à T-1549) :
  une région annotée `allow_tear` s'ouvre là où un choc dépasse la rupture de son matériau, les mêmes cellules chez tous, sans changer un bit du champ ;
  trop déchirée, elle est signalée rompue ; sans déchirure, le dépassement se signale aussi. Expérimental, éteint par défaut. Une assembly naît avec les régions
  de son asset, en mètres quelle que soit l'échelle du modèle, et un choc connaît la maille qu'il frappe. `axion-cli deform` joue ces régions et prend `--tear`.
  Aucun format ne change. Rien ne se voit encore en jeu, aucun GameTest joué. Un instantané porte la place des fentes depuis le chantier 8 (ADR-241).
- La tôle déchirée change de peinture, le rendu lit le champ du natif et les cibles de morph se déclarent (M6, chantier 6b, C-68, ADR-246, amendement A409, R-272, R-762, R-1261,
  R-1281, T-1550 à T-1563) : le noyau marque d'un drapeau, dans l'entrée de son résidu, chaque sommet d'une cellule déchirée (`DEFORM_OUT` schéma 2, ABI 85) ; un triangle dont les
  trois sommets sont déchirés prend le matériau `<nom>_torn` que le modèle déclare, au shader par la variante `DEFORMED_TORN` (aucune lecture de plus) et au CPU du backend vanilla
  par un second lot de triangles. Une fois par tick, le client rejoue le natif sans impact et confie les pages au rendu, et lui dit le niveau et la distance de chaque assembly
  (`SET_DEFORM_LEVEL`, `OBSERVE_DEFORM`). Le schéma de definition 22 ouvre `deformation.extras.morphs[]` (cible, statistique, courbe ; `energy` refusée). Guides : déformation et
  rendu. **Pas encore** : le rendu des morphs eux-mêmes, un client distant sans assemblage natif (chantier 7), le masque dans l'instantané ; rien n'est joué en jeu et le coût GPU n'est pas mesuré.
- Le rendu montre le champ de déformation (M6, chantier 6, C-68, ADR-239, amendement A402, R-1240 à R-1243, R-1250, R-1251, R-1260, R-1261, T-1420 à T-1434) : une variante du shader déplace
  les sommets, leurs normales et leurs tangentes d'après les pages du champ, sans refaire de mesh ; seules les pages modifiées montent au GPU, `render.max_deform_pages_per_frame` par
  frame ; un mesh sans région garde le shader d'avant, sans une lecture de plus. Le niveau baisse avec la taille apparente de l'assembly, jamais sous `Q-1` : un véhicule cabossé le reste
  de loin. Le backend vanilla déforme au CPU, sous 100 000 sommets par frame ; à `Q-0` les variantes de mesh portent le dommage. Des pistes lisent le déplacement moyen, le maximum et
  l'étirement d'une région ou d'une part (`region.<nom>.max_disp`, `deform.<part>.max_strain`…) pour animer un os ; les morphs ont leur plafond et leur poids. Huit métriques
  `axion.render.deform_*`. Guide : « Déformation » du rendu. **Rien ne se voit encore en jeu** : le réseau n'envoie pas encore les pages au rendu (chantiers 4b et 7) ; le coût GPU n'est pas mesuré,
  le GLSL n'est pas compilé par un pilote, le gouverneur de qualité n'y est pas branché, ni le format des morphs, ni le matériau du bord déchiré (il manque un numéro de schéma).
- Le dommage de Minecraft atteint les parts d'un engin, et la physique répartit chaque choc (M6, chantier 3, ADR-236, C-35, CAP-21, CAP-39, CAP-40, amendement A399, R-705, R-1120, R-1121, R-1130 à R-1190, T-1360 à T-1379) :
  une part a des points de vie, des seuils d'étape (éraflée, endommagée, gravement, détruite) et une hystérésis ; le choc se répartit entre déformation, structure, surface et perte sans jamais créer d'énergie, se propage à la
  part parente, et attend son tour (rotation équitable, rien de perdu) si le budget de la milliseconde est dépassé. `Entity.hurt` de l'engin convertit coups, flèches, feu, lave et explosions par des fichiers
  `axion/damage_sources/*.json` (28 exemples, à régler) ; les actions d'étape de la definition (`set_variable`, `hide_node`, `swap_mesh`, `jam_joint`, `disable_seat`…) se jouent pour chaque étape franchie ; la cause `axion:damage`
  baisse un paramètre ; `damage.entities` et `damage.occupants` règlent ce que l'engin fait aux entités et à ceux qu'il porte. Schéma de definition 19, `DEFN` 15, `SIM_OUT` 26 (qui répare celui du chantier 2 : Java ne lisait
  pas les chocs), `SIM_IN` 145 et 146, ABI 83 (`IMPACT_IN` se lit), protocole `AXION-41` (le registre des sources est dans l'empreinte du handshake), clés `damage.energy_per_health_point`, `damage.stage_hysteresis`,
  `damage.explosion_internal_occlusion`, `damage.default_energy_per_point`. Les impacts répartis entrent dans le champ de déformation à chaque tick (une copie par tuile qu'un choc touche) et une part qui change d'étape fait refaire ses colliders au plus tôt ; une zone se situe par un node, une part ou une région de l'asset. La santé et les étapes ne sont ni sauvegardées ni répliquées (chantiers 7 et 8) ; rien n'est joué en jeu, les trois GameTests sont compilés seulement.
- La physique du serveur dit ce que chaque choc casse (M6, chantier 2, ADR-235, C-41, CAP-125, CAP-126, amendement A398, R-670 à R-673, R-1155 à R-1158, R-1180, T-1340 à T-1359) :
  l'énergie d'un contact est le travail de ses impulsions sur le tick, partagée entre les deux côtés (le plus tendre en prend plus, jamais plus que le total) ; une charge
  tenue enfonce jusqu'à un équilibre, puis plus rien ; une roue, une chenille ou une patte marque ce qu'elle écrase ; chaque impact porte sa part, sa nature et son auteur.
  `damage.max_impact_energy` passe de 5 MJ à 1 GJ ; clés neuves `damage.crush_speed` et `damage.author_memory_s` ; `SIM_OUT` 25, métriques `axion.impact.*`. Rien ne se déforme
  encore : le dommage et le champ sont aux chantiers 3 et 4. La masse effective des événements de contact, fausse hors du centre, est corrigée.
- Le compilateur écrit la déformation (M6, chantier 1, ADR-234, CAP-128, amendement A397, R-590 à R-592, R-1211, T-1330 à T-1339) : un modèle sans
  annotation reçoit ses régions (une boîte orientée et une grille par pièce), le poids de chaque sommet, des ancrages sur ses bords soudés, les
  liaisons de ses enveloppes de collision et le réseau qui tient ses pièces ; les sections `DEFM` et `STRC` s'écrivent enfin (conteneur A3D 1.2,
  compilateur 17 : les assets se recompilent). Une coque de 60 m est pavée de plusieurs régions dont les nœuds de couture sont égaux au bit près ;
  un panneau mince plie plus que son épaisseur ; une porte tenue par charnière et loquet est un réseau valide. Nouvelles options
  `deformation.max_regions`, `sheet_thickness`, `structure.max_gap`, `max_link_area` ; nouvelle annotation `no_deform`. `axion-cli inspect` montre
  les régions, les liaisons et leurs valeurs dérivées. Guide : « Rendre un modèle déformable ». Ni moteur de déformation, ni rendu, ni réseau :
  le champ et la collision déformée sont aux chantiers suivants. Aucun GameTest joué.
- Le champ de déformation (M6, chantier 4, C-42, ADR-237, amendement A400, T-1380 à T-1399) : un choc creuse une grille de nœuds, le même au bit près
  chez tous, à tout niveau de qualité et à tout nombre de threads. Cinq niveaux règlent ce qui se voit : finesse, rebond élastique,
  détails par sommet, oscillation de la tôle. Quand la mémoire manque, un champ s'endort compressé et se réveille intact. `axion-cli deform`
  cabosse un modèle sans le jeu et l'exporte en OBJ. ABI 80, noyau déterministe 2. Rien ne se voit encore en jeu : le rendu, la collision et le
  réseau viennent avec les chantiers suivants. La déchirure n'est pas faite.
- Un mod lit jusqu'où le terrain devant un engin est prêt (M6, chantier 11, ADR-233, CAP-130, amendement A396, R-649, T-1310, T-1311) :
  `assembly.terrainAhead(horizon)` rend la distance, le long de la vitesse, jusqu'au bord du premier chunk que le monde ne suivrait pas
  (complet, entités chargées), et si tout est prêt jusqu'à l'horizon (jusqu'à 1 024 blocs). C'est la marche et le test mêmes de l'attente de R-649
  (`TerrainGuard.firstUnfollowed`), sur la place de l'engin et de son ensemble attaché ; la garde ne change d'aucun verdict (20 000 cas rejoués contre
  l'ancienne). La lecture ne ralentit rien : le mod règle sa vitesse par `forceMaxSpeed`, comme le guide le montre. Au serveur seul. Le GameTest
  n'a pas encore été joué : il l'est à la recette de M6. Ni protocole, ni format, ni ABI ne changent.
- Contrat commun de M6 (ADR-232, amendement A395, R-272, R-292, R-1675 à R-1677, T-1320 à T-1329) : l'impact et le champ de déformation ont leurs types, leurs tampons et leur
  format de réseau. Le serveur arrondira un choc comme il l'envoie avant de l'appliquer ; le choc porte son auteur ; les empreintes sont par région et datées ; aucune énergie n'est plus en
  demi-précision. Nouveau crate `ax-net`. Les numéros de version de tout M6 sont réservés. Rien ne change en jeu.
- M6 (impacts et déformation continue) est ouvert par son audit (ADR-231, amendement A394) : état réel du code relevé, vision V7 (casse automobile et terrain
  d'essais de choc), neuf capacités inscrites (CAP-123 à CAP-131, jalons proposés), treize chantiers avec leur graphe de dépendances, bloc M6 du CDC complété.
  Aucun code : rien ne change en jeu.
- M5b est terminé : Definition of Done prononcée par Killian le 2026-12-29 (ADR-227). Le vol à 350 m/s sur terrain neuf reste une limite mesurée de la machine (génération de terrain d'environ 40 chunks/s contre 109 requis), essai conservé sans seuil élargi (ADR-212). Jalon suivant : M6.

- Piloter à la souris (CAP-122, ADR-230, amendement A393, R-1132, T-1296 à T-1306) : au schéma 18, `seats[].mouse`. Souris
  **libre**, le véhicule se tourne vers ce que le joueur montre ; souris **dans un cercle** au milieu de l'écran, l'écart du
  curseur au centre est la position du manche. Le créateur propose par siège l'une, l'autre ou le clavier ; `Z` les fait
  défiler, `V` recentre le curseur, `[input]` règle le cercle (`stick_radius`, `stick_deadzone`, `stick_sensitivity`,
  `stick_invert`). `axion:example/plane` propose les trois. Ni protocole, ni format de sauvegarde, ni ABI ne changent. Pas
  encore joué dans un client réel.
- Vol à 350 m/s sur terrain neuf (R-649, ADR-212) : quatre réglages des niveaux de billet du couloir essayés et écartés (12 passes, plus 3 de l'état de départ), sans changement de code. La tenue vient du débit de génération de Minecraft (37 à 41 chunks par seconde sur le mini PC, 109 nécessaires), pas de son ordre. `T-416` et `VITESSE` restent rouges.
- Le suivi des chunks du vol à grande vitesse dit où se forme le retard des entités (ADR-212 précision du 2026-12-28, étape du retard des entités, R-649) : douze étapes par colonne de l'axe (chunk complet, niveaux de billet, promotions, section d'entités visible, lecture revenue, entités chargées), trois colonnes de plus au relevé des ticks (`taches_serveur`, `boite`, `releve_us`) et, dans `prediction.py`, les lignes `complet -> entites`, « chemin des entités », « relevé des entités » et le voisinage de 5 × 5. Mesuré sur 11 passes à 350 m/s, terrain neuf : `complet -> entites` médiane de 1,1 à 1,4 s ; la lecture des entités prend 8 ms ; l'annonce de la section d'entités attend le dernier des 24 voisins du chunk (médiane 0 ms, p90 0 ms, 1 392 colonnes). Aucun correctif ; `VITESSE` et `T-416` restent rouges. Coût du relevé : 103 à 118 µs par tick à la médiane. Ni protocole, ni format, ni ABI ne changent.
- Le suivi des chunks du vol à grande vitesse dit ce qui tient l'engin (ADR-212 précision du 2026-12-28, R-649) : trois colonnes par tick du serveur, jusqu'où l'axe du vol est complet et suivi, et le masque des chunks complets et des entités chargées devant l'engin. Aucun comportement du moteur ne change ; ni protocole, ni format, ni ABI. Cause du rouge à 350 m/s sur terrain neuf instruite : le retard des entités, non la génération (95 % des ticks tenus ont le chunk complet).
- Un mod qui impose sa vitesse à un engin à chaque tick ne le perd plus devant un chunk absent (ADR-212 précision du 2026-12-28, CAP-97, amendement
  A391, R-649, T-1290, T-1291) : l'attente du terrain l'emporte sur `setLinearVelocity` et `setAngularVelocity`, et la vitesse demandée devient celle que
  l'engin reprend. Avant, il entrait dans le chunk absent et y restait figé. Ni protocole, ni format, ni ABI ne changent.
- Un engin sans pilote n'est plus arrêté par des engins lents conduits ailleurs dans sa dimension (ADR-212 précision du 2026-12-28, CAP-97,
  amendement A389, R-646, T-1277 à T-1279) : jusqu'à 100 m/s, le couloir d'un engin conduit ne fait plus générer d'avance les voisins de ses
  chunks. Au-delà de 100 m/s, rien ne change ; des engins conduits à 250 m/s sur un terrain jamais généré peuvent encore l'arrêter quand le serveur
  tourne plus vite que 20 ticks par seconde. Ni protocole, ni format, ni ABI ne changent.
- Conduire au-delà de 100 m/s sans que la prédiction se coupe (ADR-212 et ADR-168, précisions du 2026-12-27, CAP-107, amendement A388, R-2412,
  R-2413, T-1270 à T-1276) : tant qu'un joueur conduit, l'horloge du serveur ne prend plus de retard sur les chunks de Minecraft ; le couloir
  se prépare rangée par rangée, jusqu'au point où l'engin y tourne ; à grande vitesse, le client ne change plus la cadence de ses entrées. Défauts de
  `world.trajectory.chunks_per_vehicle` 64 → 192 et `chunks_per_dimension` 256 → 768 (un fichier déjà écrit garde ses valeurs). Mesuré,
  terrain généré d'avance : `VITESSE` réussi 3 passes sur 3 à 160 et 250 m/s, **2 sur 3 à 350 m/s**. Ni protocole, ni format, ni ABI ne changent.
- Le terrain devant un engin rapide que conduit un joueur (ADR-212 précision du 2026-12-27, CAP-107, amendement A384, R-646, T-1236 à
  T-1239) : le serveur prépare les chunks du couloir jusqu'au point où Minecraft peut les envoyer, ceux que l'engin traverse
  jusqu'au point où il peut y tourner, et en demande plus par tick au-delà de 100 m/s ; la vue du joueur suit l'engin même quand son client se tait.
  Mesuré à 250 et 350 m/s : la prédiction, coupée plus de 1 100 ticks par vol, ne l'est plus que 7 à 45. **`VITESSE` reste échoué de 160 à
  350 m/s** (neuf passes sur neuf). Ni protocole, ni format, ni ABI ne changent.
- La grande vitesse jouée par un vrai client, et le coût des bornes (ADR-211 précision du 2026-12-27, CAP-107, amendement A383,
  T-1233, T-1234) : `tools/campagne/prediction.py --vitesse <m/s>` (avec `--terrain-genere` ou `--terrain-charge`) conduit
  `axion:test/engin_rapide` à la vitesse demandée avec un client à deux processus et juge la prédiction, l'écart de position, les
  corrections et le terrain devant l'engin (verdict `VITESSE`, variable d'environnement `AXION_ESSAI_VITESSE`) ; le banc JMH
  `SpeedLimitCost` mesure la composition des bornes. Mesuré : **réussi à 100 m/s, échoué de 160 à 350 m/s**, faute du chunk chez le
  client (la prédiction se coupe, R-640), le serveur tenant la vitesse ; 73 ns par assembly et par tick sans réglage, 0,4 µs avec
  quatre causes. CAP-107 reste en cours. Ni protocole, ni format, ni ABI ne changent.
- Le réservoir largué en vol, filmé (ADR-229 précision du 2026-12-27, CAP-102, A383, T-1235) : `./gradlew :axion-mod:runFilmLargage`
  joue la scène et la juge (le réservoir tombe, se pose, garde son contenu).
- Les roues escamotables (ADR-228, CAP-100, amendement A382, R-1077, schéma 18, ABI 79, protocole `AXION-40`, T-1225 à T-1232) : une
  roue déclare `retract` — charnière, angle, glissement, durée, source qui la commande — et se range ou se sort en jeu. Sa
  suspension porte où elle est, son braquage s'efface, et rangée elle ne touche plus rien. Au sol, elle attend (`hold`) ou se
  replie en charge (`fold`). La position est prédite, envoyée, sauvegardée (`axion:retractions`), lue par
  `WheelView.retraction()` et par la source `wheel.<roue>.retraction`. Un véhicule sans roue escamotable ne change ni d'un
  octet ni d'un calcul.
- Le réservoir largable (ADR-229, CAP-102, amendement A380, R-1079, schéma 18, ABI 78, T-1220 à T-1223) : une réserve qui déclare
  `feed { socket, rate }` se vide, tant qu'elle est attachée par ce socket, dans les réserves de l'autre assembly qui acceptent
  son contenu ; larguée, elle garde ce qui lui reste et le pèse. Le débit se règle et se coupe par le paramètre
  `energy.<réserve>.feed` (`Parameters.storeFeed`), le conducteur le prédit, `/axion energy` le montre. Ni protocole, ni format de
  sauvegarde ne changent.
- Décisions de Killian du 2026-12-26 (ADR-227, amendement A374) : un chantier 13 de M5b livre CAP-100 (roues escamotables), CAP-102 (réservoir largable) et CAP-107 ; CAP-116 (courants) et CAP-121 (registre de périphériques d'axe, nouvelle) sont affectées à M12 ; un lot de correctifs précède la recette finale de M5b ; ADR-222 et ADR-224 sont acceptés.
- Le disque et le temps du build Rust (ADR-224) : `tools/maintenance/menage-target.ps1` supprime chaque jour (tâche planifiée `AXION-menage-target`, créée le 2026-12-26) les dossiers `target` de Cargo des copies de travail finies et des projets Rust inactifs depuis 3 jours, sans jamais toucher à un build en cours (processus, verrous du lanceur, ancienneté), à un cache partagé ni à un dossier qui n'est pas un `target` de Cargo ; `-DryRun` liste sans supprimer, un journal garde ce qui a été libéré. `[profile.dev] debug = "line-tables-only"` : le `target` d'une copie neuve passe de 11,0 à 4,4 Go, le build à froid de 188 à 156 s, le rebuild après édition de 35 à 19 s, avec les mêmes 2 182 tests aux mêmes résultats (empreinte identique) ; `mesure-build-rust.ps1` rejoue la mesure d'une variante.
- sccache mesuré sur le mini PC (ADR-224, D5, 2026-12-26) : installé (0.23.0), non activé ; build à froid à cache plein 137,9 s au lieu de 170,7 s en moyenne (−19 %), rebuild après édition inchangé, cache vide +9 %, mêmes 2 205 tests aux mêmes résultats (empreinte identique) ; l'activer en permanence reste le choix de Killian.
- Piloter finement (ADR-223, amendements A360 à A364, schéma 18) : un axe de siège `trim` déplace le neutre d'une commande —
  il s'ajoute à l'entrée, reste, se remet à zéro par `reset`, s'affiche quand il bouge — ; le client lit la manette ou le
  manche du joueur (section `[input]` d'`axion-client.toml` : source de chaque contrôle, zone morte, courbe, boutons), et
  les axes de siège le suivent en proportion ; les commandes 9 à 16 ont une touche par défaut (page précédente, page
  suivante, début, fin, insertion, suppression, `O`, `I`) ; sources `thruster.<n>.collective`, `.tilt_pitch` et
  `.tilt_roll`. Ni ABI, ni protocole, ni format de sauvegarde ne changent. Une manette branchée agit sans réglage :
  `input.device = false` l'éteint.
- Rails, tranche 8 (ADR-218, amendements A298 et A299, ABI 76, T-1160 à T-1164) : `Assembly.rail().place()` met d'abord le
  wagon à l'assiette de la voie (un wagon posé à plat sur une pente de 5, 20 ou 50 % n'y déraille plus) ; le heurtoir pousse
  à la hauteur du centre de masse et non au rail, de sorte qu'un wagon court n'a plus d'essieu soulevé ni ne déraille, à la
  même décélération de 20 m/s² et sans seuil changé ; `migrations[].rename.bogies` renomme un bogie ; l'inverseur de la
  traction se sauve (`axion:bogies`, opcode `SET_RAIL_REVERSE`, drapeau `REVERSE` du rapport d'un bogie) et la rame relue
  repart dans le même sens.
- Un marcheur garde ses pattes (ADR-219, tranche 10, amendement A336, R-1131, NBT 9, ABI 75, protocole `AXION-39`) : relu d'une
  sauvegarde en plein trot, il reprend ses pieds posés, son pas en cours, son allure et sa phase, au lieu de repartir au repos ;
  `rename.legs` et `rename.gaits` des `migrations` suivent les noms. `LegsView` dit la cible de chaque pas et le matériau du sol,
  `LegListener.footDown` le matériau. Corrigés : au départ ou en virage, un pied posé sautait de 0,5 à 0,6 m sous la hanche ; le
  monde prédit lisait la direction et les pédales sans la quantification du serveur (0,150 contre 0,1496) ; un contrôleur prédit
  ne voyait pas les pattes de son véhicule.
- Un joueur debout dans un véhicule qui boucle ne tourne plus sur lui-même vu d'un autre joueur (ADR-209, tranche 7,
  amendement A351, R-1668, protocole `AXION-38`) : l'azimut de son corps se réplique dans le repère de son siège
  (`C2S_Azimuth`, puis les snapshots) au lieu de se déduire de deux lacets du monde, dont l'un fait un demi-tour d'une image à
  l'autre quand le véhicule passe à la verticale. En vue solidaire, il ne tourne plus non plus à ses propres yeux. Essai à deux
  processus `portage.py --boucle horizon` et `--boucle solidaire`.
- Les corps commandés qui portent (ADR-216, précision du 2026-12-23, amendement A260, T-1034) : l'exemple
  `axion:example/loading_dock`, un quai fixe dont la plateforme monte, le portillon tourne et la rampe s'incline avec le
  joueur, le mob ou la caisse qui se tient dessus ; vingt-sept exemples embarqués (R-1790). Corrigés : une assembly
  `static` d'un seul corps a son emprise réelle et porte sur toute sa longueur (R-702) ; un mob ou un item ne reste plus
  enfoncé dans un plateau qui descend puis s'arrête ; un joueur porté qu'on téléporte reste où on l'envoie. Film
  `runFilmPorteurs` ; essais à deux processus `prediction.py --bras`, `portage.py --quai` et `--bande`, joués, verts (A261).
- Un siège nomme les boutons que son occupant actionne sans se lever (ADR-218, R-794, amendement A297, CAP-120, schéma 18) :
  `seats[].buttons`, jusqu'à 32 nodes ; un nom inconnu, en double ou qui ne porte rien est refusé par son chemin. Marche
  aussi d'un siège découvert ou d'un toit, où Minecraft ne vise pas le véhicule chevauché. Une definition sans cette clé se
  comporte comme avant. Essais à deux processus `portage.py --rame`, `--rame-assis`, `--rame-vigie` et `prediction.py --rails`.
- Rails, tranche 6 (ADR-218, amendements A290 à A293, protocole `AXION-37`) : un joueur qui marche dans une rame à
  contre-sens de sa marche ne fait plus amortir la rame entière (FM-22 ne juge plus les proxies) ; la rotation du fil
  passe à 48 bits et rend zéro exactement, le plancher d'une longue rame est au même endroit chez le client et au
  serveur ; la voie qu'une autre assembly porte est au monde prédit du client, aiguillages et sections compris. Essais
  T-1035 à T-1044 : voyageur debout au-delà d'un aiguillage, portes ouvertes au clic, courbe de rayon 0,5, voie vrillée,
  voie d'un mod en jeu. Un wagon `gravity` posé dans une pente ne déraille plus au premier pas.
- Clôture du chantier de l'assiette vue (ADR-209, tranche 6, amendement A275, CAP-80, CAP-101) : grille D7 relevée axe par
  axe, trois défauts corrigés, chacun avec son essai (T-1100 à T-1103) et dix mutations rouges. La tête d'un occupant
  regarde où le joueur regarde dans un siège cabré, penché ou renversé (elle recevait le tangage du monde sur un corps
  penché) ; les noms, les particules et l'écoute suivent la caméra de toute vue de véhicule, roulis compris
  (`RolledCamera` : `Camera.rotation()` restait celle du regard du joueur, 179,7° de la vue en poursuite, trouvé par le
  film) ; le lacet d'un véhicule que lit la caméra à l'horizon tenu ne tourne plus au hasard à la verticale.
  `axion:example/plane` et `axion:example/helicopter` déclarent une vue solidaire de cockpit et de poursuite (touche
  `F5`). Guides « occupants » et « caméras » (FR et EN). Film `runFilmBoucle` : un avion fait une boucle complète, le
  joueur à bord, jugé à chaque image.
- Les chenilles se voient, se mesurent et tiennent au repos (ADR-217 tranche 6, amendements A305 à A307, R-1103) : les
  maillons (`band.link`, `band.pitch`) sont dessinés en instances le long du tracé de la bande, les galets le déforment
  par leur compression et le tendeur recule dans sa course (`idler.travel`) pour garder la longueur ; deux distances
  (`band.link_distance`, `band.scroll_distance`) remplacent les maillons par la bande à texture qui défile puis par la
  bande fixe, sans rien retirer ; `/axion tracks` dit chaque chenille et l'overlay `wheels` trace leurs rayons, galets et
  ressorts ; le tombereau d'exemple porte des maillons et un socket d'attelage, et remorque un maillon d'essai (T-1061) ;
  un ballast d'un engin chenillé enfonce la chenille sans changer sa raideur (T-1066). **Défaut corrigé** : une chenille
  n'avait aucune résistance au roulement sur un sol qui n'en déclare pas (matériau par défaut), si bien qu'un tombereau
  « garé » glissait de 0,18 mm par tick, dans le monde du serveur comme dans le monde prédit ; elle a désormais un
  plancher de 0,03 (`TRACK_ROLLING_FRICTION`, valeur d'ingénierie non mesurée) : 0,183 puis 0,000 mm par tick au même
  GameTest (T-1060), et un engin sur une pente d'un demi-degré, boîte au point mort, ne glisse plus (1,73 m en 5 s
  sans le plancher, T-1067). `EssaiPrediction` jugeait un engin à chenilles comme un engin à propulseurs, ce qui rendait
  T-415 impossible sur le tombereau : il réussit désormais aux six passes à deux processus, T-416 à cinq sur six (le monde prédit bondit au départ à une passe, non résolu, ADR-217 tranche 6). Guides FR et EN (`vehicule`, `PHYSICS`, `RENDERING`).
- Clôture du chantier de l'air (ADR-214, tranche 9, CAP-17, CAP-63, CAP-83, CAP-89 à CAP-93, CAP-95, CAP-96, CAP-98) : vols
  d'essai d'un avion léger, d'un avion de 20 t et d'un hélicoptère léger, qui décollent, volent et se posent ; coûts
  mesurés par l'exemple `charge_air` (six surfaces, sillage) ; grille D7 relevée axe par axe ; guide « Faire voler un
  engin » §14 « Ce que des vols d'essai ont montré » (FR et EN) ; phrases anglaises de `Launch`, `Release` et
  `ThrusterIngestListener` dans la référence de l'API. L'exemple `axion:example/helicopter` porte à vingt-six les
  exemples embarqués (R-1790, `validateJar`).
  Trois films en 60 Hz (ADR-214 « Films ») : l'avion léger et l'hélicoptère léger décollent, volent et se posent ; l'avion
  de 20 t décolle et vole jusqu'à 41 m puis perd le contrôle en roulis (pilote au clavier, sans manette analogique ni trim :
  trois tentatives, film non refait).
- `world.trajectory.pending_per_dimension` (16 par défaut, mesuré) borne les chunks de la trajectoire demandés et pas
  encore là, les plus proches gardés (ADR-212, amendement A184) : Minecraft génère au même rang tout ce qui est demandé au
  même niveau de ticket. Mesuré sur le mini PC, un véhicule lancé d'un coup à 40 m/s vers un terrain jamais généré ne
  manque plus aucune colonne (27 et 21 ticks sans elle auparavant).

- Les marcheurs se prédisent à deux processus et leur coût au client se mesure (ADR-219 tranche 9, amendement A335, R-1128,
  T-1131 à T-1133) : `prediction.py --marcheur {quadrupede,bipede,pilote}` joue le serveur dédié et le client réels, avec un
  verdict `MARCHE` (pieds, phase, cible, hauteur, allure, appui et commande du monde prédit contre ceux du serveur) ;
  `AssemblyStateView.walker` lit le marcheur et ses pattes du bloc d'état ; la pose des pattes au client est mesurée
  (JMH `LegPoseCost`, 2 à 32 pattes) et T-1002 compte six et huit pattes ; deux plans de film, le quadrupède et le
  bipède sur une marche avec leur passager. Aucune frontière ne change.
- Les marcheurs se voient, se composent et se mesurent (ADR-219 tranche 8, amendement A232, R-1127) : l'overlay `legs`
  dessine leurs pieds (vert posé, orange levé) et leur polygone d'appui ; le client recompose la pose des pattes moins
  souvent avec la distance (32, 64, 128 blocs), sans rien retirer ; un marcheur se compose avec propulseurs, roues, charge,
  remorque, plateforme commandée et joueur porté ; son coût est mesuré (T-1002). Le quadrupède et le bipède d'exemple
  déclarent `get_up`, et un film les montre sur une pente, couchés puis relevés.

- Les pattes d'un marcheur se déclarent, se commandent, se lisent et s'écoutent (ADR-219 tranche 7, amendement A231,
  R-1126) : au schéma 18, `vehicle.legs` accepte `attitude`, `get_up`, `height_range`, `max_force`, `speed_scale`,
  `store`, `consumption` et `command` (une source par grandeur : avance, virage, pas de côté, hauteur, allure) ; les
  sources `leg.<patte>.on_ground`, `leg.<patte>.phase`, `legs.gait` et `legs.speed` se lisent dans une piste, et
  `VehicleView.legs()` rend `LegsView`. Un contrôleur impose un pied ou une allure (`ControllerOutput.foot`, `.gait`), un
  mod écoute les pieds qui se posent et se lèvent (`LegListener`), le client qui prédit calcule la même commande. Un
  bipède sans `balance` et une piste ou une animation sur une chaîne de patte sont signalés.

- Un marcheur reçoit une commande (ADR-219 tranche 6, amendement A230, R-1125) : l'avance et le virage prennent la
  place de ceux du conducteur, le pas de côté et la hauteur du corps s'y ajoutent, une allure peut être imposée, et
  un pied peut l'être, au point d'un monde en `f64`. S'y ajoutent l'énergie de la marche (réserve vide : il se tient
  sans avancer), l'assiette selon la pente (le plan des pieds) et le relèvement d'un marcheur couché (`get_up`), la
  force et la vitesse réglables (`legs.max_force`, `legs.speed_scale`) et l'équilibre réglable (`balance.assist`,
  `balance.max_torque`). Formats : ABI 68, `DEFN` 12, `SIM_OUT` 19, bloc d'état natif 13, opcode `SET_LEG_COMMAND` (91),
  protocole `AXION-36` (le message des pattes porte la phase et l'allure).

### Modifie

- Méthode à deux niveaux (CDC 2.2, 2.4 et 2.6, amendement A369, ADR-227 D5 ; décision de Killian du 2026-12-24) : à
  chaque chantier, build et tests sans le jeu ; le jeu se lance une seule fois par jalon, à sa fin, en recette unique,
  corrections en une vague. Aucune règle n'est affaiblie. Dossier de décision de la clôture de M5b : ADR-227 (proposé,
  rien n'est prononcé).

### Corrige
- Un engin posé sur une tôle finit de l'écraser, où qu'il se pose (recette de M6, ADR-248, amendement A424, R-1054, R-1180, FM-22, T-1711 à T-1717). Les chenilles, les roues et les pieds ne lancent plus la pièce légère qu'ils écrasent :
  un capot de 13 kg partait à 265 m/s. Une pièce coincée qui vibre s'endort avec sa pile au lieu de la tenir éveillée.
- Une pièce tombée dans le vide n'enlève plus de précision aux autres corps du monde (A424, R-462, T-1714).
- Le compteur `axion.render.vanilla_deformed_capped` compte chaque engin que le plafond du CPU laisse non déformé, et non une fois par image (R-1243, T-493).
- Un engin garé ne garde plus son chunk chargé pour toujours (A424, T-1715). Un engin qui roule charge encore le sien.
- Un matériau souple s'enfonce plus largement qu'un matériau rigide, et l'élasticité règle ce qui revient à l'œil (amendement A423, 11.3, T-842) : `stiffness` et `elasticity` étaient acceptées et jamais lues, l'aluminium marquait comme l'acier. L'acier et la tôle gardent leur bosse.
- Un engin qui change à chaque frame n'empêche plus les bosses des autres d'arriver à l'écran (A423, T-913, T-1651, T-1652).
- Un modèle sans node collider se creuse aussi (A423, T-1653) : il perdait de la santé et sa tôle restait lisse.
- L'écrasement d'une tôle s'arrête où que l'engin se pose (amendement A422, R-1180, CAP-126, T-1621, T-1710, T-1711) : deux appuis dans la même maille, et le moins chargé recreusait la tôle à chaque tick, sans fin.
- Sous une échelle des distances, le couloir de chunks, l'arrêt devant un terrain qui n'est pas prêt, l'attente devant un chunk non suivi et la garde du monde prédit prenaient des mètres pour des blocs (amendement A420, ADR-207, R-646,
  R-648, R-649, T-1646, T-1648) : un engin rapide était arrêté loin du bord et demandait des chunks trop loin. Un engin que le monde cesse de suivre garde l'état du tick en cours, et non celui d'avant (ADR-153, T-1647).
- Un mesh skinné au CPU ne porte plus la version découpée d'une tôle intacte (R-742, R-1244, T-1645) : depuis A416, elle comptait dans le plafond de sommets, et un bras skinné intact pouvait cesser de s'animer sans GPU.
- Une pièce tenue par ses voisines se déforme enfin (recette de M6, ADR-234 D4 précision du 2026-12-31, amendement A417, R-594, T-1631, T-1632) : la compilation ancrait une face entière dès que la boîte d'une pièce
  voisine l'effleurait, et 86 des 310 régions des modèles d'exemple et de test ne pouvaient garder aucune bosse (une glissière, les roues, la fourche d'une moto). Une soudure tient maintenant là où elle touche ;
  `axion-cli inspect` dit combien de nœuds de chaque région sont ancrés. La glissière et la moto d'exemple passent en `axion:sheet_metal`, et la glissière se déclare en coque.
- `axion-cli lod` et `axion-cli validate` lisent un modèle à tôle découpée : l'aperçu des niveaux de détail comptait les versions découpées comme des meshes de l'auteur.
- Un creux se voit même sur un modèle simple (recette de M6, ADR-234 D11, amendement A416, R-593, R-1244, T-1623 à T-1630) : le champ déplace des sommets, et un capot de quelques triangles n'en a pas là où le choc tombe. La
  compilation prépare une version découpée de chaque pièce déformable, à la maille du lattice ; le jeu la dessine quand la pièce est abîmée, et garde tes triangles sinon. Rien à annoter ; `deformation.max_added_triangles`
  (40 000 par défaut, `0` : aucune découpe) la borne. Compilateur 18 : les assets se recompilent au premier lancement ; ni protocole ni sauvegarde ne changent.
- Une pièce déformée ne lance plus de pointes de tôle au hasard (recette de M6, ADR-246 précision du 2026-12-31, amendement A415, T-1622) : la mémoire du GPU réservée au champ d'une pièce est effacée avant de servir.
- Les bosses s'affichent, et ne disparaissent plus quand on détourne la tête (recette de M6, ADR-246 précision du 2026-12-30, amendement A415, T-1617 à T-1620) : le tampon qui porte la déformation au rendu annonçait zéro octet, et rien ne se dessinait ; le rendu oubliait la déformation de tout véhicule sorti de l'image, et le moteur ne la
  renvoyait jamais. Il la garde, et la redemande en entier pour un véhicule qui revient dans le monde du joueur. `/axion deform <cible> show` dit enfin si une assembly est déformée ou endommagée.
- Un choc laisse enfin une bosse visible (recette de M6, ADR-242 et ADR-245 précisions du 2026-12-30, amendement A415, T-1615, T-1616) : contre un mur, le buggy d'exemple ne gardait aucun creux, de 4 à 20 m/s. Il est
  maintenant en `axion:sheet_metal`, dont la limite d'élasticité baisse à 1 MPa avec la dureté ; à 12 m/s, il garde un creux d'environ 9 cm (mesuré au natif, sans jeu). Un choc creuse aussi les autres pièces du même
  corps à sa portée : le capot et la carrosserie s'enfoncent avec le châssis. **Un moddeur déclare `axion:sheet_metal` sur ce qui doit se cabosser** ; l'acier plein reste sans marque. Ni protocole ni format ne changent.
- À grande vitesse, l'engin prédit ne heurte plus un chunk que le client n'a pas encore reçu (recette de M6, ADR-212, amendement A414, R-647, R-1683, T-1610 à T-1614) : la garde de la prédiction regarde toute la
  course jusqu'au présent du client, et non plus 48 blocs ; loin au-dessus du sol des chunks voisins, un chunk manquant est vide chez le client comme au serveur. Près du sol, la prédiction se coupe le temps
  que le chunk arrive. Le client applique la marge par défaut (96 blocs) ; ni protocole ni format ne changent.
- `assets.max_deform_bytes` s'applique enfin (M6, lot d'avant recette, ADR-234 précision du 2026-12-30, amendement A397 précisé, R-190, T-1336) : le jeu et `axion-cli` compilaient toujours avec 4 Mio, quoi que dise la
  configuration. `axion_init` retient maintenant la clé (une configuration muette garde le défaut du registre) et la CLI la lit du registre. Un dépassement n'est toujours pas un refus : la maille grandit,
  puis les pièces les moins prioritaires restent rigides, chacune avec son avertissement. Aucune ABI, aucun protocole ni schéma ne change.
- Le plafond de la taille sauvegardée a ses essais (M6, lot d'avant recette, ADR-241 précision du 2026-12-30, amendement A404 précisé, R-1701, T-1468) : au-delà de `persistence.max_bytes_per_assembly`, l'état s'écrit
  en entier, intact, et se dit une fois par assembly avec `E-1750` ; le plafond branché est celui qu'on mesure. La ligne `E-6002` de l'annexe A.1, qui décrivait l'ancien sous-échantillonnage, renvoie à `E-1750`.
- Les pages publiques ne décrivent plus un AXION dépassé (lot d'avant recette de M6) : la page d'accueil du dépôt, la feuille de route et celle des guides disent M6 (M0 à M5b prononcés), le guide des
  véhicules ne dit plus que les moteurs électriques ne mènent pas d'hélice ni que dommage et déformation n'existent pas, il renvoie au dernier schéma (22), les guides de la physique et du rendu ne s'arrêtent plus à M3 et M4,
  l'API ne parle plus de sons et nomme la bonne option (`sim.simulation_radius`). Un contrôle de la CI (`tools/ci/check_etat_docs.py`, ses essais lisent le vrai dépôt) échoue quand le jalon courant ou la version du
  protocole réseau redevient faux dans ces pages.
- Dix avions de front ne roulent plus sur un sol absent (ADR-197, précision du 2026-12-30, fiche 5.30 étape 4, R-644) : `world.tiles_per_tick` (8) était partagé par tous les corps, et dix avions qui
  franchissent ensemble une frontière de section dépassaient le tick (61 ticks sur 200 sans tuile sous un avion au moins ; un avion seul à 250 m/s dès huit). Ce qu'occupe un corps **en mouvement**
  (sa section et celles que son emprise touchera d'ici deux ticks) se bâtit au tick où il en a besoin, borné par son voisinage ; les créations qui attendent, le voisinage lointain et les invalidations gardent
  `tiles_per_tick`. Le coût croît avec le nombre de corps rapides (71 tuiles au pire dans un tick pour dix avions à 55 m/s, en ms : non mesuré, à la recette). Le « retard de 518 ticks » vu à dix avions n'est pas reproduit
  par ce correctif. Pas joué en jeu.
- Le buggy d'exemple, ses trois variantes de l'addon témoin et la moto montrent leurs roues : la compression de la suspension (translation en y, échelle `max_travel`) pour chaque roue, le braquage (rotation en y,
  échelle −1, avant la rotation de roue) pour les roues avant du buggy. Les pistes étaient dans le moteur, pas dans la fiche : le moddeur qui copiait le buggy copiait le défaut. `VehiculesDuDepotTest` l'exige de tout
  exemple du dépôt et en dessine la pose. Pas joué en jeu.
- Un corps anguleux rapide ne traverse plus un sol d'un bloc (ADR-202 D6, amendement A413, C-31, T-1600 à T-1605) : arrêté sur un coin, il tournait autour de ce coin et son centre continuait à
  travers la dalle, parce que le balayage continu ignore une paire déjà en contact. Un coin à 100 m/s perçait 3 fois sur 60, un cône à 680 m/s 17 fois sur 60 ; plus aucune traversée jusqu'à 3 400 m/s.
  Rapier embarqué : correctif P10. Un corps posé ou qui glisse garde son trajet au bit près. Le coût n'est pas mesuré. Pas joué en jeu.
- Une vitesse seulement verticale demandée par un mod pendant l'attente d'un chunk n'est plus perdue (ADR-212 précision du 2026-12-29, amendement A391 précisé, CAP-97, R-649, T-1290) :
  un engin qui arrive et reçoit `setLinearVelocity(0, -35, 0)` repartait de zéro ; il garde maintenant la composante verticale demandée, avec son horizontale d'avant. La garde du terrain ne
  change pas : une demande horizontale vers un chunk absent reste arrêtée. Ni protocole, ni format, ni ABI ne changent. Pas joué en jeu.
- La grande roue d'exemple, arrêtée, ne tremble plus au ras de son seuil (lot « zéro essai instable » avant la recette de M6, ADR-216, précision du 2026-12-29, T-975) : à quatre itérations de
  solveur, une chaîne à moteur — une roue de 1,5 t, quatre nacelles, un socle de 8 t — gardait une vitesse relative de 0,008 rad/s efficace avec des pointes à 0,02, ce qui rougissait au hasard
  `t975_laGrandeRoueDemarreEtSArrete` (0,0218 lu pour 0,02 à la CI du 2026-12-29). Les corps qu'un joint à moteur relie tiennent maintenant huit itérations au total, leur couplage avec ; le palier 1
  de la dégradation les rend à la configuration. Mesuré : 0,0017 rad/s efficace, et la roue s'endort. Le seuil de 0,02 n'est pas touché. Le coût n'est pas mesuré à l'échelle.
- L'audit des écritures (T-437, R-1711) admet le dossier `axion/` du monde (M6, chantier 8, ADR-241 D14, amendement A410, T-1592) : le journal latéral y vit depuis A404, qui avait élargi R-1711 sans que l'audit suive ;
  `runGameTestServer` sortait en code 1 une fois les GameTests passés. Rien d'autre dans le monde n'est admis ; l'audit a ses essais (`tools/ci/test_audit_ecritures.py`), rejoués par la CI et `local_ci.py`.
- Deux défauts de la sauvegarde, vus par la CI sur les GameTests du chantier 8 (ADR-241 D13, T-1591) : une assembly rechargée puis sauvegardée le tick où son corps naît
  écrivait l'état neuf du natif par-dessus son NBT (santé pleine, étape 0, aucun champ) avant que le natif ait reçu l'état gardé, et le lui rendait perdu : la sauvegarde ne lit plus le
  natif tant que le NBT attend d'être rendu. Rien n'est rejoué en jeu.
- Un coup de Minecraft abîme la santé d'une pièce sans creuser sa tôle, et les GameTests du chantier 9 sortaient rouges de la CI (M6, chantiers 8 et 9, ADR-242, ADR-241, CAP-124, CAP-129, R-705, T-1499, T-1590) : les colliders générés
  (`chassis_collider`, `siege.gltf`) sont portés par des nodes sans région, la cible d'un impact n'avait donc aucune région et le dommage ne remettait rien au champ (`no_region`). La région vient désormais de la pièce de l'asset du node, ou,
  quand le node n'est d'aucune pièce, de la tôle de la part qui le porte. Les trois GameTests frappaient pourtant un point trop loin de ce qui suit la tôle : le creux d'acier fait 4 mm sur 12 cm de rayon, le volant n'est pas un node suiveur et
  un `hurt` tombe sous le véhicule, sur le bord ancré du champ. `vehicule_tole` suit maintenant un repère `toit` à fleur de tôle (`buggy_tole.glb`) et les trois GameTests le frappent par l'API ; T-1499 lit enfin le nombre de nodes à
  l'en-tête. Seuils inchangés ; les cinq GameTests (avec les deux du chantier 8) joués sur le mini PC : tous passent.
- Une explosion sans entité source abîme l'assembly qu'elle frappe (M6, chantier 3, ADR-236 D10, R-705, T-1376, T-1379) : sa `DamageSource` n'a pas de position,
  et le centre de la boîte de l'assembly, pris à la place, mettait la distance à zéro ; la portée retrouvée des dégâts tombait sous la taille de l'assembly et
  l'échantillonnage du natif n'atteignait aucune pièce. Le centre vient de `ExplosionEvent.Detonate`, la distance de la position de l'entité, et la portée tient
  compte de l'exposition que Minecraft a mesurée (GameTest `uneExplosionAbimeLAssembly`, étape 0 sur la CI de master).
- Le champ de déformation plastique se lit en `RGBA8I` : `RGBA8_SNORM` n'est pas un format de tampon de texels, `glTexBuffer` le refusait (GL_INVALID_ENUM, une erreur par choix de backend au banc de
  rendu natif, M6 chantier 6, ADR-239, T-1420). Le shader prend le plastique par un `isamplerBuffer` : les pas entiers sont lus exactement, sans le détour par ±1.
- `Assembly.distanceScale()` retombe à 1 quand le réglage propre d'une assembly est retiré ou exempté (ADR-207 précision du 2026-12-28, CAP-117, amendement
  A392, R-102, T-1292 à T-1295) : dans une dimension sans échelle, après le retrait de la dernière échelle propre, l'engin parcourait bien un bloc par mètre
  mais l'échelle rapportée (et annoncée aux clients) gardait l'ancienne valeur ; une assembly endormie, exemptée, la gardait de même. Ni protocole, ni
  format, ni ABI ne changent ; le pas n'est pas touché.
- Essais : T-415 d'un engin que l'eau balance (sous-marin, canot) ne compare plus deux instants et ne prend plus le balancement pour
  une réponse (A390, ADR-168, T-1280 à T-1282). Aucun seuil ni code du moteur ne change.
- Essais : le verdict GEL de `prediction.py --gel` ne prend plus les corrections du dégel pour des rejeux du gel (A387, ADR-183, T-1242).
- Un contrôleur de véhicule qui lit un corps ou un joint n'est plus désactivé pour le travail du moteur (A386, R-1770, ADR-167, T-1241) :
  chaque lecture relisait la definition entière, 48 à 77 µs par appel sur le mini PC pour un budget de 50 ; 18 à 22 µs maintenant.
  Le client dit aussi `E-1011` à son journal quand c'est lui qui désactive un contrôleur.
- Prédiction : elle ne se coupe plus quand un à-coup du client emplit la file du serveur (A385, R-1683, ADR-168, T-1240).
  `net.prediction_max_ping` (inchangé, 400 ms) juge désormais la latence du lien, et plus l'attente des entrées dans la file. Sur la
  citerne, à 100 ms par sens, la prédiction se coupait dans 7 passes sur 8 ; aucune sur 28 depuis.
- Téléportation : un véhicule téléporté au loin avec son conducteur ne se décharge plus sous lui (ADR-183, amendement A379, R-646,
  T-1218). Le ticket de téléportation de Minecraft expire à cinq ticks, et le ticket de chunks du joueur arrive parfois plus tard
  (de 12 à plus de 40 ticks quand plusieurs joueurs arrivent ensemble) : le chunk se déchargeait, l'assembly avec lui, et le conducteur
  descendait. Une assembly qui porte un joueur renouvelle désormais un ticket sur son chunk à chaque tick. Ni ABI, ni protocole, ni API.

- Un véhicule endormi lisait dans ses sources l'accélérateur, le frein et l'attitude du tick même, un pas avant ce qu'il lit éveillé
  et avant ce que prédit son conducteur : une commande liée à une de ces sources (roue escamotable, moteur de joint, propulseur,
  surface) donnait une fausse prédiction à chaque départ arrêté (T-1232, ADR-173 D1, ADR-228).
- Un engin sans joueur dont le mod fait charger la trajectoire avance loin de tout joueur (CAP-97, ADR-212, amendement A378, R-612, R-646,
  T-1214 à T-1217) : il s'endormait à 128 blocs du dernier joueur, et, très haut au-dessus du sol, restait arrêté devant le premier chunk absent.
- Une rame en marche arrière garde son inverseur quand sa simulation change de grappe (ADR-218, amendement A377, T-1213) : elle repartait en
  marche avant.
- L'objet d'un véhicule à bogies s'utilise sur un rail qui monte (ADR-218, amendement A376, T-1212) : il se pose cabré, sur sa voie, au lieu
  d'être refusé faute de place.
- Freinage en virage (ADR-215, amendement A375, R-1076, T-386) : le cercle de friction d'un pneu comptait la force latérale
  que son glissement d'essai promettait, et non celle qu'il exerçait ; un deux-roues penché de 18° freinait à 0,82 fois son
  freinage droit, alors que le cercle ne lui prenait rien. Il compte désormais la force latérale que le contact demande.
- Essais : le pilote qui juge le vol de l'avion d'exemple ne bat plus autour de son assiette, et le vol se juge de trois départs
  (ADR-214, amendement A372, T-1210). Il se posait bien ou mal selon l'instant où le sol arrivait. Le juge ne change pas.
- Portage : un mob, un objet ou un porte-armure posé sur une assembly le reste quelle que soit la vitesse de celle-ci (ADR-178,
  amendement A373, R-716, T-1211). En chute libre, `Assembly.carried()` l'oubliait au quatrième tick ; lancée à 30 m/s, au deuxième. Le portage
  du serveur avait un tick de retard sur le corps, et l'amendement A260 (2026-12-23) avait retiré ce qui le cachait en descente.
  Un bloc arrête aussi ce qu'un corps emporte : le portage l'y enfonçait, et un tapis pouvait faire traverser un mur à un mob ou un objet.
- Collision continue : un engin rapide ne perd plus une part de son pas en passant d'une section de 16 blocs à la suivante
  (ADR-202 D4, amendement A371, R-645, T-1208). Rapier l'arrêtait sur la face enfouie de la tuile suivante : à 43 m/s l'avion d'exemple
  avançait de 0,94 m au lieu de 2,16 en un tick. Un mur, un sol mince et une chute sur la jointure arrêtent toujours.
- Collision continue : un joueur debout sur un véhicule rapide ne le freine plus par à-coups (ADR-202 D5, amendement A371, R-614,
  T-1209). Le véhicule prenait son propre passager pour un obstacle immobile et perdait un sixième de tick à chaque fois.
- Chenilles : un engin dont la bande a un collider (`ground_contact: false`, la recette des exemples) monte enfin les marches
  (ADR-217, amendement A370, R-638, T-1207). Le bout de la bande heurtait la marche avant sa rampe : une hauteur de 0,25 bloc
  suffisait à l'arrêter, à pleins gaz ; il monte 1 bloc depuis, sur le banc natif. Un mur l'arrête toujours, au châssis.
- Prédiction : un véhicule arrêté avec un passager dessus ne tressaute plus chez son conducteur (ADR-178, amendement A370, R-717,
  T-1206). Après une correction, le passager était posé où le véhicule avait été prédit et le poussait : 24 à 28 mm par tick, 2 depuis.
- Marcheurs : un marcheur au repos dont on casse le sol ne reste plus debout en l'air (ADR-219, amendement A370, R-1131). Un pied
  posé sur le terrain ne relisait son sol qu'en faisant un pas ; il le relit désormais à chaque pas fixe.
- Un `FakePlayer` de mod assis dans un véhicule hors de la zone où les entités tournent ne coupe plus l'application des poses de
  tous les véhicules du serveur pendant ce tick (ADR-212, amendement A370, R-649) : `ChunkMap.move` levait une exception pour ce
  joueur que les chunks ne suivent pas.
- Vol rapide : un véhicule qui devance la zone où les entités tournent ne perd plus son conducteur et ne disparaît plus de son
  client (ADR-212, amendement A367, R-649). AXION emmène lui-même les passagers là où Minecraft ne fait plus le tick du
  véhicule, et tient le véhicule avant un chunk qui ne le suivrait pas, puis lui rend sa vitesse. Métriques
  `axion.entity.carried_without_tick` et `axion.world.trajectory.follow_hold_ticks`.
- Chenilles : un engin garé que sa charge assoit sur une rampe ne part plus tout seul (ADR-225, amendement A365, R-1103) ; sous
  3 t reculées de 1,2 bloc, l'engin d'essai avançait de 3,59 m en 5 s sur sol plat. Une surface moins raide que le tracé porte la
  rampe selon sa propre normale ; les marches et escaliers franchis avant le sont encore.
- Réseau : au-delà de 40 m/s, un seul tick de décalage ne téléporte plus le véhicule à l'écran (ADR-225, amendement A366,
  R-1682). `net.snap_threshold` vaut tel quel jusqu'à 20 m/s, puis croît avec la vitesse, huit fois au plus ; le réglage reste le
  plancher et garde son sens.
- Un monde fermé en cours de partie (dimension éphémère d'un mod, fermée sans arrêter le serveur) est de nouveau ramassé
  par le ramasse-miettes quand un engin AXION y a roulé : avant, le registre des corps, l'index des assemblies, les files de
  chargement et les supports de transport gardaient ses entités, donc le monde, jusqu'à l'arrêt du serveur (ADR-226,
  amendement A368, R-2411). `LevelEvent.Unload` rend les corps, vide ces registres et détache les attaches du monde ; un
  monde rouvert relit ses engins comme avant.
- Prédiction : un client figé quelques secondes à son chargement ne perd plus la prédiction cinq secondes de plus (ADR-168,
  amendement A352, R-1683). Les corrections envoyées pendant qu'il n'envoyait aucune entrée ne comptent plus dans
  `net.prediction_max_corrections`. L'essai à deux processus juge un hélicoptère le long de son rotor et au même pas que
  le serveur, attend un client prêt avant d'appuyer, et joue une charge portée (`prediction.py --charge`).
- Prédiction : le véhicule conduit ne bondit plus au départ (ADR-168, amendement A320, T-1104, T-1105). Quand il arrivait
  chez le client avant son chunk, le monde prédit le faisait naître dans une section pleine et l'en expulsait, jusqu'à 2,57 m
  sur le tombereau chenillé, 0,48 m sur l'hélicoptère, 0,31 m sur un véhicule à roues. La prédiction attend maintenant le
  chunk ; d'ici là, le véhicule s'affiche interpolé.
- Un marcheur dont le corps monte sur une marche ne reporte plus un pied posé de la hauteur de la marche (ADR-219 tranche 9,
  T-1130) : le pied lève et fait un pas, une fois trois autres pieds portants, au lieu d'être repris sous la hanche (0,619 m avant,
  0 après ; le film mesurait 0,283 m). Le dernier recours reste pour le plat et la descente.
- Le monde prédit lisait, pour les sources d'une definition (commande de marche, moteurs de joint, contrôleurs), l'entrée du
  pas même et la direction brute ; le serveur lit l'état du début du tick : l'entrée du pas d'avant et la direction que le
  natif a posée (ADR-173 D1, T-1133). Un marcheur commandé par `vehicle.throttle` partait un tick trop tôt, et lisait d'un
  coup un virage que le serveur rampe.
- `AssemblyStateView` lisait les chenilles et le marcheur 16 octets trop tôt dès qu'un joint existait (`JOINT_BYTES` 8
  pour 24 octets écrits depuis ADR-216) ; la constante est comparée au natif.
- Le guide disait que le monde sauvegardé garde les pattes d'un marcheur : il ne les garde pas, un marcheur relu repart au
  repos. Le guide, l'ADR-219 et le CDC le disent maintenant ; `rename.legs` et `rename.gaits` ne sont pas faits.
- Un clic sur un bouton de véhicule tombe juste quand le véhicule roule (ADR-218, amendement A296, T-1047) : le serveur vise
  dans le monde que le joueur voit, et l'œil d'un passager suit son siège. À 6 m/s, aucun clic n'aboutissait, assis ou debout ; dans une courbe, assis, 3 sur 10
  manquaient encore : le retard estimé vaut maintenant à deux ticks près.
- Un engin posé sur la voie d'une autre assembly ne saute plus quand un joueur y monte (ADR-218 D9, amendement A295) : les voies
  portées sont au monde prédit dès le premier tick. Mesuré avant : 1,85 bloc d'écart à la première correction.
- Un engin pris sur la voie d'un module en rejoignant un serveur ne tombe plus à travers elle chez son conducteur (ADR-168 D8,
  amendement A295) : la prédiction attend que les assemblies voisines soient compilées.
- Banc de rendu, T-478 (ADR-154, amendement A294) : les deux images comparées sont celles de la même scène, copies
  endormies ; le tassement des copies, que la rotation du fil sur 48 bits laisse voir, faisait différer 7 pixels à la CI.
- La température d'une montgolfière est sauvegardée : le natif la retenait, mais rien ne l'écrivait au NBT, et une
  montgolfière rechargée repartait à la température de l'air. Les températures (moteur, propulseurs, enveloppes) vivent
  sous `axion:temperatures`, par nom (ADR-214, amendement A186).
- Un marcheur endormi sur un sol qui bouge ne le suivait pas, et un marcheur qui avance ne réveillait pas le sol libre qu'il
  poussait : ses pieds ne touchent le sol que par des rayons, que Rapier ne relie à rien. Plateforme avancée de 1,2 m,
  marcheur de 0,000 m avant, de 1,171 m après (T-1006).

- Une plaque mince et légère ne saute plus hors de l'eau et ne diverge plus (ADR-213 tranche 6, amendement A245) : à 1/30 s,
  une plaque de 3 × 0,1 × 3 m à 50 kg/m³ sautait de 0,37 m/s entretenus et à 20 kg/m³ divergeait, parce que la poussée de
  sa flottaison, tenue pendant le pas, est trop raide pour lui (`ω·dt` de 1,5 à 2,3). La surface a désormais l'épaisseur
  que le pas résout : la cellule porte sur une rampe plus longue, ancrée à son bas, et le corps se pose à un tirant qui
  s'écarte du vrai de `g·dt²/2` au plus. Un corps dont le tirant est résolu garde ses bits.
- Un item sur la bande renversée du convoyeur d'exemple ne s'arrête plus après un bloc (T-975, ADR-216 point ouvert 10,
  amendement A183) : le balayage de collision des entités rendait un contact à la fraction 0 pour une boîte qui longe une
  face à deux millionièmes de bloc au-dessus, et des normales penchées de quelques millièmes de radian à quelques degrés
  sur une face plate. Sur la face d'un collider convexe, la normale rendue est désormais celle de la face, et un contact
  que le pas longe ne l'arrête plus ; T-975 juge de nouveau les 2 blocs parcourus en vingt ticks après le renversement.
- T-465 (`unVehiculePiloteChargeDevantLui`, rouge par moments à la CI) : **cause trouvée et corrigée** (ADR-212, précision du
  2026-12-24, amendement A350). La garde de R-648 arrête un véhicule devant un chunk qui n'est pas encore là, comme elle le doit ;
  l'essai donnait la vitesse d'un seul coup et ne la rendait jamais, donc le véhicule restait arrêté (`(0, 0, 0)` à
  `x = 8060.31`) quand le chunk arrivait quelques ticks plus tard. Rejoué sur le mini PC à deux processeurs partagés : 4
  rouges sur 6 avec l'ancien essai, la signature de la CI à la décimale. Le moteur ne change pas ; l'essai est désormais
  piloté par un conducteur d'essai qui garde la pédale (il repart dès que le chunk est là, comme le guide le dit) et attend ses
  jugements finaux au lieu de les prendre à un instant. Aucun seuil changé. Nouveau T-1106 : un chunk qui tarde
  (fils de génération tenus par l'essai, rendus sur condition) arrête le véhicule, qui repart ensuite.
- T-465 (`unVehiculePiloteChargeDevantLui`) se joue à 20 ticks par seconde (`RythmeDeTest`), comme en jeu : le serveur de
  GameTests en fait plus de 100, et le chunk que le véhicule atteint n'avait que 0,2 s pour être généré (CI rouge sur
  `90f98ea4` et `f2ed6e19`). **Cela ne suffit pas** : l'essai échoue encore par moments à la CI (`60651a11`, `12455761`),
  pour une cause non trouvée ; il écrit désormais au journal où en était la génération quand le véhicule est arrêté
  (ADR-212, suite de la précision du 2026-12-18).
- `AssemblyListener.removed` dit toute sortie d'une assembly, une fois : elle n'était pas appelée au déchargement
  ordinaire d'un tronçon, ni à l'arrêt du serveur, ni pour une assembly cachée qu'on retirait. Par un portail,
  `LEFT_DIMENSION` vient désormais avant le `CREATED` de l'autre monde (ADR-187, amendement A180).
- L'échelle des distances voit tout voisin de la dimension : un engin à moins de `near` blocs d'un autre engin d'une autre
  grappe de simulation, ou d'un sol que nulle tuile de collision ne pose, reste à 1 bloc = 1 mètre. Avec `near` = 2 000,
  deux engins à 500 blocs avaient chacun l'échelle entière. Le relief des chunks chargés part au natif (opcode
  `SET_TERRAIN_COLUMNS`, ABI 64), et le monde prédit d'un client voit ses chunks et les autres assemblies jusqu'à `far`
  (ADR-207, amendement A178).
- Changer de siège dans la même assembly passe par les écouteurs de sièges, par le clic du joueur comme par
  `Assembly.seat` : `SeatListener.allowSwitch` le juge (par défaut comme une montée au siège visé), `switched` le dit
  (par défaut `exited(…, "switched")` puis `entered`). Une place que la reliure change, et un passager qui trouve son
  siège après la compilation de sa definition, sont dits aussi ; l'occupant que la reliure éjecte faute de place reçoit
  enfin `exited(…, "ejected")` (ADR-174, amendement A179).
- Un pied posé de marcheur ne saute plus : le quadrupède d'exemple en avançait un de 0,58 à 0,65 m en un tick au départ
  et au passage au trot. Le pied se pose pour rester à portée de toute sa foulée, à la vitesse que la hanche aura à la
  pose ; le cycle reprend, au départ et au changement d'allure, à la phase qui va aux pattes, et un changement qui
  couperait un pas en vol attend ; une allure plus lente attend que le corps ait ralenti ; à l'arrêt, un pied déjà chez
  lui ne refait pas de pas (ADR-219, amendement A151).
- Les passagers du quadrupède et du bipède d'exemple sont assis sur le tronc, et non plus 0,35 bloc au-dessus.
- L'avion d'exemple `axion:example/plane` décolle, vole et se pose au clavier : ses ailes ont une collision, qui
  leur rend leur inertie de roulis, et son centre de masse, ses patins (`axion:ski`, nouveau matériau), ses
  gouvernes et son hélice sont réglés sur un vol d'essai (ADR-214, précision « l'avion d'exemple calibré »).
- Le pilote de la moto d'exemple enfourche sa selle : vu de dos, une jambe sortait à l'horizontale sur le côté. Les
  jambes de `ride` descendent vers l'avant de part et d'autre de la selle et ne suivent plus le buste penché ; la moto
  pose son pilote sur la selle et non 0,33 bloc au-dessus. Tout occupant est dessiné face à l'avant de son siège :
  monté en visant le flanc, il restait assis de travers. Sa tête regarde où le joueur regarde, à 85° au plus du
  siège (ADR-209, amendement A149).
- Le glissement latéral qu'une roue rapporte (`WheelReport`, source `wheel.<n>.slip_lat`) est celui de son contact : il
  comptait la vitesse que les impulsions de suspension du sous-pas donnent au contact et que le pneu annule aussitôt.
  Sur un deux-roues penché, il valait dix fois le vrai (0,21 rad pour 0,022 à 3 m/s, guidon 0,5 ; T-386). La force du
  pneu ne change pas (amendement A147).
- Un contrôleur de véhicule demande si le véhicule a une variable, `VehicleView.hasVariable(nom)`, comme un paramètre :
  la seule façon de le savoir était de rattraper l'exception de `variable`, qui coûtait de 15 à plus de 100 µs et
  faisait couper le contrôleur (`E-1011`).
- Des assemblies posées ensemble, dont le sol n'est pas encore bâti, gardent leur ordre de création : l'une pouvait
  naître après celle qui était posée sur elle (ADR-192, amendement A132).
- La masse réglée d'une assembly d'un seul corps — un modificateur sur `mass`, ou le carburant d'un réservoir — atteint
  enfin la physique : elle ne changeait que la valeur lue. Un véhicule au réservoir plein pèse désormais son carburant,
  et le monde prédit d'un client règle aussi les autres assemblies de l'ensemble (ADR-167, amendement A131).
- La force latérale des pneus ne dépend plus de l'ordre dans lequel une definition déclare ses roues : les contacts
  d'un même corps se résolvent ensemble (R-1075, amendement A136). Sur un deux-roues, le rayon d'un virage était de
  0,53 à 0,69 fois celui que donnent l'angle et l'empattement, ou de 1,35 à 1,65 fois les roues déclarées dans l'autre
  ordre, et le véhicule prenait de la vitesse en roue libre dans un virage serré ; il est maintenant de 0,91 à 1,00 fois
  dans les deux ordres. Tous les véhicules à roues en sont touchés, un peu : sur la berline
  d'essai, le rayon d'un virage lent passe de 8,99 à 9,01 m, une sortie de fosse en différentiel bloqué de 0,665 à
  0,645 m/s, et dix secondes de slalom finissent 0,57 m plus loin ; le freinage en ligne droite ne change pas.
- Les roues d'un véhicule se relisent à leur place dans le bloc d'état : depuis la version 9 (ADR-208), le décodeur
  Java les lisait 16 octets trop tôt, et l'affichage prédit comme celui du serveur en était faux.

- Un moteur de joint à `speed` et `target` ensemble passait la lecture et se refusait au natif : il se refuse au
  chargement, à `motor.target`.
- `animations.<nom>.drives_joint` était accepté et lu par personne : le chargement le dit.
- Une tuile de collision jugeait un chunk par `hasChunk`, qui répond vrai dès qu'un ticket le demande : sa construction
  pouvait alors attendre sa génération sur le thread du serveur. Elle demande désormais le chunk complet, et la section
  reste pleine tant qu'il n'est pas là (R-640).
- Le bloc d'état du plus gros véhicule à propulseurs n'est plus refusé côté Java (la borne oubliait les 16
  propulseurs).
- Un propulseur dont la `command` lit le regard d'un autre siège poussait à zéro chez le conducteur qui le prédit.
- Une caisse légère qui flotte (300 kg/m³) montait et descendait sans fin ; elle se pose : la poussée de l'eau se juge à la
  pose où le corps est pendant le pas, et non plus au début du pas (ADR-213, tranche 1 bis).
- Un animal sur la route n'est plus un mur de masse infinie : il faisait pivoter un véhicule de 90 degrés. Un être vivant
  pèse maintenant son volume (`physics.entity_density`, 125 kg/m³ : un cheval 390 kg, un cochon 91 kg), il est poussé, et le
  véhicule n'est dévié qu'à proportion des masses ; poussé, il garde son élan jusqu'à ce que le sol l'arrête. Bateaux, wagonnets, shulkers, boss (tag `axion:immovable`) et mobs à la
  fois sans IA et sans gravité restent des murs ; un mob porté pèse son volume ([ADR-210](docs/decisions/ADR-210.md),
  amendement A119, R-614).

### Ajoute

- Larguer et lancer depuis un porteur (ADR-214 D10, amendement A188, CAP-98) : `Attachments.detach(socket, Release)`
  défait une attache, la charge gardant la vitesse du porteur au point ; `Release.noCollisionUntilClear()` écarte la collision
  entre elle et le porteur, par l'opcode `SET_PAIR_EXCLUSION` (75), jusqu'à ce que leurs boîtes soient dégagées — le natif la
  lève lui-même ; `AssemblyService.spawn(…, Launch.from(porteur, point).impulse(v))` fait apparaître une assembly à la
  vitesse du porteur en ce point. Marge 0,5 bloc, 5 ticks dégagés, 200 ticks au plus : valeurs de départ non mesurées. Bloc
  d'état 15, ABI 74.
- Le sillage des corps qui traînent (schéma 18, ADR-214 D8, amendement A187, CAP-90) : tout véhicule qui traîne laisse
  derrière lui un cylindre le long de sa vitesse relative à l'air, où la traînée des autres véhicules baisse de `reduction`
  à son départ, en ligne droite jusqu'à rien ; `aero.wake { length, radius, reduction, downforce }` le règle (0 le coupe),
  sans lui `length` et `radius` sont tirés de l'emprise et `reduction` vaut 0,3, valeur de départ non mesurée. Plafond
  `physics.wake_max_per_body` (4), source `body.wake`. `DEFN` 14, `SIM_OUT` 22, ABI 73.
- La température du moteur et des propulseurs, et l'aspiration d'un propulseur (schéma 18, ADR-214 D6, D9, amendement A186,
  CAP-92, CAP-93) : un bloc `thermal` sur `powertrain.engine` et sur chaque propulseur (chauffe selon la charge, retour vers
  l'air en `cooling` secondes, plus vite avec le vent relatif, facteur de puissance selon la température, et, au moteur,
  temps du démarreur à froid) ; les sources `engine.temperature` et `thruster.<n>.temperature`, `VehicleView.engineTemperature()`.
  Un bloc `intake` sur un propulseur tire les entités et les items de son cône jusqu'à son entrée : un item avalé ressort
  derrière à la vitesse du jet, un être vivant est retenu sans dommage ; `ThrusterIngestListener` le voit et peut refuser ;
  source `thruster.<n>.ingested`, plafond `physics.intake_max_entities` (64). Opcode `SET_TEMPERATURES` (74), ABI 72,
  `DEFN` 13, bloc d'état 14, `SIM_OUT` 21.
- Une coque qui touche l'eau le dit aux écouteurs d'assembly (ADR-213 tranche 6, amendement A248, CAP-84) :
  `AssemblyListener.fluidContact` rapporte, une fois par contact, l'entrée d'un corps dans un fluide ou sa sortie, avec sa
  vitesse, son point et la masse volumique du fluide. C'est le déclencheur d'une gerbe ou d'un son, que le moteur ne
  dessine pas.
- La poussée d'un propulseur s'incline selon une entrée du conducteur, sans second corps (ADR-213 tranche 6, amendement
  A247, CAP-119) : `propulsion.thrusters[].gimbal` (`input`, `axis`, `gain`, `max_angle`, schéma 18), commande native
  `SET_GIMBALS` (opcode 97, ABI 70), poussée tournée à chaque sous-pas. Une tuyère de jet, un hors-bord ou un hydrojet
  s'oriente ainsi ; le canot d'exemple n'a plus de propulseur de lacet et vire par son hélice, dont la vue tourne avec
  la direction.
- Le sous-marin d'exemple (`axion:example/submarine`) plonge et vire par des surfaces portantes dans l'eau : deux barres de
  plongée à l'avant que le tangage braque, un gouvernail vertical à la poupe que la direction braque, trois pistes qui
  les tournent. La loi à incidence d'ADR-214 lisait déjà le fluide qui couvre la surface ; quatre essais natifs jugent
  sa portance dans l'eau (à 5 % de la formule, au rapport des densités à 10 %) et son décrochage (ADR-213 D5,
  amendement A246). Le guide « Faire voler un engin » (FR et EN) a sa section sur l'eau.

- L'hélice d'air et le rotor (schéma 18, ADR-214 D5, amendement A185, CAP-17, CAP-91) : un propulseur `medium: air`
  pousse selon la densité de l'air au point de son node (altitude et zones d'environnement) ; `inlet_curve` multiplie la
  poussée selon la vitesse de l'air à l'entrée (un statoréacteur ne pousse pas à l'arrêt). Un bloc `rotor` ajoute un
  cyclique (`max_tilt`, tangage et roulis du pilote ou deux sources), un effet de sol (rayon vers les colliders fixes) et
  l'autorotation d'un rotor mené par l'arbre ; le collectif est la commande du propulseur. Nouvel exemple
  `axion:example/helicopter` (rotor principal et rotor de queue), section « L'hélice dans l'air et le rotor » du guide
  « Faire voler un engin ». Opcode `SET_ROTORS` (73), ABI 71 ; `DEFN`, bloc d'état et `SIM_OUT` inchangés.
- L'habitacle : un joueur debout dans un véhicule fermé en est arrêté par les parois, le toit, le plancher et les vitres,
  et n'en sort que par une porte ouverte — un vantail est un corps que commande une variable. Assis (schéma 18),
  `seats[].exit_when { variable, min?, max?, message? }` ne laisse accepter la descente voulue que si la variable de
  l'assembly est dans ses bornes, et le dit (`axion.seat.exit_blocked`) ; une éjection ne se refuse jamais. Cabine d'essai
  `axion:test/habitacle/cabine`, trois GameTests (ADR-222, CAP-118, amendement A182).
- Plus léger que l'air (schéma 18, ADR-214 D7, amendement A159, CAP-63) : un véhicule déclare jusqu'à seize
  `envelopes`, chacune à un node, d'un volume et d'un gaz porteur (`gas_density`) ou d'air chaud (`hot_air` : une source
  commande le brûleur, `heat`, `cooling`, `max_temperature`). La poussée `(ρ_air − ρ_gaz)·V·|g|`, opposée à la gravité,
  s'applique au node, dans l'air de son altitude et des zones ; un ballon à gaz monte jusqu'à l'altitude où elle égale
  son poids, une montgolfière monte au brûleur et redescend sans lui ; dans l'eau, une enveloppe ne porte plus dans l'air.
  Paramètre d'instance `envelope.<nom>.volume`, sources `envelope.<nom>.temperature | lift`, `rename.envelopes`, nouvel
  exemple `axion:example/balloon`, section « Plus léger que l'air » du guide « Faire voler un engin ». Aux numéros
  prolongés : `DEFN` 11, opcode `SET_ENVELOPES` (60), bloc d'état 12, `SIM_OUT` 18, ABI 66.
- Les surfaces portantes suivent l'incidence (schéma 18, ADR-214 D4, amendement A158) : chaque surface est nommée,
  porte selon son profil — ses paramètres (`cl_alpha`, `alpha_zero`, `stall_angle`, `cd0`, `induced_drag`) ou une
  table — et décroche ; une surface symétrique ne porte rien à incidence nulle ; portance et traînée s'appliquent au
  point de la surface, dans l'air à son altitude ou dans l'eau qui la couvre. Une gouverne (`control`) se braque par le
  tangage, le roulis ou le lacet du pilote, ou par une source, à sa vitesse et jusqu'à son maximum. Paramètres
  d'instance `surface.<nom>.lift` et `.drag`, sources `surface.<nom>.deflection | alpha | lift | stalled`, nouvel
  exemple `axion:example/plane`, nouveau guide « Faire voler un engin ». `DEFN` 11, opcode `SET_SURFACES`, bloc
  d'état 12, `SIM_OUT` 18, ABI 66.

L'eau, tranche 4 d'ADR-213 : les ballasts, les sources de l'eau, le siège étanche (amendement A154, CAP-18, CAP-62) :

- **Ballasts** : `water.ballasts`, seize au plus ; le niveau suit sa commande à son débit, et l'eau embarquée pèse sur le
  corps du node — plonger, remonter, l'assiette. Le niveau et la masse s'annoncent aux joueurs ; le niveau se sauve par
  nom (`axion:ballasts`, `rename.ballasts`).
- **Sources** : `body.depth`, `body.fluid_density`, `thruster.<n>.immersion`, `ballast.<n>.level`.
- **Siège étanche** : `seats[].sealed` ; son occupant respire sous l'eau.
- **Moteur électrique à l'arbre** : sans roue, un moteur électrique couplé à la boîte mène les propulseurs `shaft`.
- Le sous-marin d'exemple `axion:example/submarine`, et son film (`runFilmSousMarin`).
- Une assembly peut avoir sa propre échelle des distances : `Assembly.setDistanceScale(DistanceScale, cause)`, retirée
  par `clearDistanceScale(cause)`, lue par `ownDistanceScale()` et `distanceScaleCauses()`. Elle remplace pour elle celle
  de sa dimension (l'échelle 1 l'en exempte), la plus petite des causes l'emporte, un ensemble attaché prend la plus
  petite de ses membres ; sauvegardée (`axion:dscale`), prédite par le client, dite par `/axion info` (opcode
  `SET_ASSEMBLY_DISTANCE_SCALE`, ABI 65, protocole 35 ; ADR-207, CAP-117, amendement A181).

Joints commandés et surface mobile, clôture d'ADR-216 (tranche 5, CAP-77, CAP-78, amendement A169, T-975) :

- Trois exemples : `axion:example/excavator` (une pelleteuse dont trois axes du siège mènent flèche, balancier et godet,
  prédits chez le conducteur), `axion:example/ferris_wheel` (une grande roue qu'une manette à trois crans démarre et
  arrête, quatre nacelles, un opérateur, des passagers) et `axion:example/conveyor` (une bande commandée par une variable
  que trois boutons posent, qui porte items, mobs et joueurs). R-1790 passe à dix-neuf, avec l'avion, la montgolfière et le sous-marin. Le générateur de leurs modèles est
  `tools/assets/exemples_commandes.py`.
- Guides (FR, EN) : les trois exemples dans PHYSICS, `joint.<nom>.command` déclarable, les sources `surface.*` et
  `joint.<nom>.command` dans le guide des véhicules, le portage par la bande dans celui des plateaux.
- La grille D7 d'ADR-160 de CAP-77 et CAP-78 est dans ADR-216 : les deux capacités sont tenues sauf des points ouverts
  nommés (aucun essai de prédiction à deux processus, le joueur porté non exécuté en jeu, aucun film).

L'eau, tranche 3 d'ADR-213 : l'hélice et le masque d'eau (amendement A153, CAP-17, CAP-18) :

- **Hélice** : un propulseur déclare son milieu (`medium` : `any`, `water`, `air`), le diamètre de son disque, sa vitesse
  d'avance, son couple de réaction et l'inertie de son arbre. À l'eau, il ne pousse qu'immergé, selon la densité ; sa
  poussée tombe avec l'avance. Opcode `SET_PROPELLERS` (56).
- **Masque d'eau** : `render.water_mask_nodes` ; l'eau ne traverse plus l'intérieur d'une coque.
- Le canot d'exemple `axion:example/canoe`, à hélice sous la coque, qu'on conduit à l'eau.
- Le film du radeau d'exemple (`runFilmRadeau`).

L'eau, tranche 2 d'ADR-213 : la coque déclarée (amendement A152, CAP-18) :

- **Flotteurs** : le bloc `water` d'une definition (schéma 18) déclare jusqu'à 64 flotteurs, des boîtes posées à des
  nodes, qui portent seuls le corps de leur node dans l'eau ; leur place et leur taille font la forme qui redresse.
- **Traînée et amortissement dans l'eau** déclarés par axe du corps (`drag` : `side`, `vertical`, `forward`) et
  `damping`, réglables par instance (`water.drag.*`, `water.damping`).
- **Échelle de gravité** : `physics.gravity_scale` et `bodies[].gravity_scale` règlent le poids, sans changer la poussée.
- Le radeau d'exemple `axion:example/raft`, sur deux flotteurs, qui se redresse posé de travers. Opcode `SET_WATER`
  (55), ABI 64.
Surfaces mobiles, solveur et roues (ADR-216, tranche 3, CAP-78, R-638, amendement A167) :

- Une definition déclare jusqu'à seize surfaces mobiles (`moving_surfaces`, schéma 18) : un node, une vitesse en
  blocs/s au repère du node (40 au plus), l'angle des faces qui entraînent, et une commande facultative lue à une source,
  bornée à [−1 ; 1]. Une caisse posée sur un tapis le suit dans le sens et à la vitesse de sa commande ; le dessous et les
  flancs n'entraînent rien ; un convoyeur libre et léger recule sous sa charge ; un véhicule à roues est entraîné. Une
  commande qui change réveille ce qui touche la surface.
- Sources `surface.<nom>.speed` et `surface.<nom>.travel`, et `joint.<nom>.command` désormais déclarable (schéma 18).
- Le conducteur prédit la même vitesse sur son véhicule, les membres de son ensemble et les tapis qu'il voit en proxies.
- Formats : ABI 67, `DEFN` 11 (drapeau bit 3, section à la fin), opcode `SET_MOVING_SURFACES` (63), bloc d'état natif 12
  (en-tête porté à 32 octets, les surfaces mobiles comptées à l'octet 24), réunis avec l'air d'ADR-214 (amendement
  A167). Une definition sans surface ne change
  pas. Le portage des joueurs, des mobs et des items par la surface vient à la tranche 4.

Surfaces mobiles, joueurs, mobs et items (ADR-216, tranche 4, CAP-78, R-639, amendement A168) :

- Un joueur, un mob ou un item posé sur un tapis avance avec la bande, `vitesse × 1/20 s` par tick en plus de ce que le
  corps le déplace, sur les seules faces que `max_angle` admet, arrêté par les blocs et les assemblies : un tapis ne
  pousse personne dans un mur. Le joueur est entraîné par son client et le serveur le juge avec le même pas ; il marche à
  contresens, et garde l'élan horizontal de la bande quand il saute.
- Le solveur n'entraîne plus le proxy d'une entité (R-638, défaut de la tranche 3) : il ne suit que son point d'appui.
  Une entité que la bande n'entraîne pas n'y glisse plus — un cochon posé sur un tapis `carry: false` en était poussé —,
  et une entité portée ne tire ni ne retient un convoyeur libre.
- Le balayage de collision des entités ne bute plus sur la face où une boîte repose quand le pas ne l'y enfonce pas de
  plus de 10⁻⁴ bloc : un item glissait sur un tapis en perdant un pas sur cinq à dix, la face du corps penchée d'un
  rien vers lui.
- `carry: false` arrête sans entraîner ; au-delà de `physics.carry_max_entities`, et sous le palier du gouverneur qui
  coupe le transport des entités autres que les joueurs, elles s'arrêtent, et le journal le dit. `/axion carry` dit ce
  que chaque entité portée au-dessus d'une surface a parcouru, ou pourquoi elle n'est pas entraînée.
- Ni format, ni ABI, ni protocole, ni schéma ne changent : le balayage de collision rendait déjà le collider touché.

Chenilles, rails et marcheurs réunis (amendement A150) :

- Un véhicule peut déclarer ensemble roues, chenilles (`vehicle.tracks`), rails (`vehicle.rail`) et pattes
  (`vehicle.legs`), et porter des charges (`loads`) : une seule version de chaque format pour les trois chantiers — ABI 63,
  `DEFN` 10, bloc d'état 11 (en-tête de 24 octets), `SIM_OUT` 17, schéma 17, protocole `AXION-33`. Une definition qui
  n'en déclare aucun ne change pas.
- Onze definitions de démonstration : la moto, le quadrupède et le bipède s'ajoutent aux huit d'avant.

Deux-roues, tranches 3 et 4 d'ADR-215 (amendements A147 et A148, CAP-19) :

- Exemple livré `axion:example/moto` (R-1790 : neuf exemples), généré par `tools/assets/exemple_moto.py` : une moto de
  180 kg qui tient par son équilibre déclaré, se penche seule dans ses virages, reste droite sur sa béquille sans
  pilote, se relève quand on remonte dessus ; posture de pilote `ride`, poids du pilote sur deux commandes (`pitch`).
  Vérifiée en jeu par les gestes du joueur (T-389), sur une pente au natif (T-391), et par l'essai à deux processus
  (`prediction.py --moto`).
- Un deux-roues ne braque plus qu'à 70 % de l'adhérence de ses pneus (R-1101) : au bord de la glissade, un coup de
  gaz en virage le couchait vers l'intérieur. Les véhicules sans `vehicle.balance` ne changent pas.
- Le film `runFilmMoto` (`FilmDeLaMoto`) et le gabarit de GameTest `axion:test/plancher_48`.

Chenilles : la bande qui porte et deux exemples, tranche 5 d'ADR-217 (amendement A202, CAP-61, CAP-34, CAP-78) :

- Une surface mobile déclare `ground_contact: false` : son collider ne touche plus le monde par le dessous, le sol est
  tenu par les échantillons des galets ; la bande d'une chenille porte et entraîne ce qu'elle touche
  (`velocity [0, 0, -40]`, commandée par `track.<nom>.speed`). `DEFN` 11 : le mot resté à zéro de l'entrée de surface
  devient un mot de drapeaux (bit 0), sans octet de plus ; schéma 18.
- Deux exemples livrés, vingt et un en tout : `axion:example/crawler_excavator` (pelleteuse chenillée à tourelle, flèche,
  balancier et godet, charge au godet) et `axion:example/crawler_dumper` (tombereau chenillé, benne qui bascule et se
  charge), générés par `tools/assets/exemple_chenilles.py`.
- Coût des chenilles mesuré, sur machine partagée : 0,0086 à 0,0195 ms par engin et par pas à plein gaz (T-1019).
- Essayé à deux processus sur le tombereau (relais à 60 ms) : la réconciliation tient (T-416), la réponse immédiate à
  l'appui (T-415) échoue deux fois, non résolu (ADR-217, clôture).
- Pas encore : les maillons le long du tracé et leurs niveaux de détail, `idler.travel`, un diagnostic des chenilles
  (`/axion wheels`, overlay).

Chenilles : la bande dessinée qui défile, tranche 4 d'ADR-217 en partie (amendement A201, CAP-61) :

- Une chenille déclare, au schéma 18, `band { node, repeat, axis?, reverse? }` et `return_rollers` : la texture de la bande
  défile du chemin parcouru, les rouleaux de retour tournent avec elle.
- Canaux de piste `texture_u` et `texture_v` (schéma 18) : le décalage de texture d'un node, ajouté de parent à enfant ;
  uniforme `u_uv_scroll` du shader de surface (backend natif), sommets décalés (backend vanilla).
- Pas encore : les maillons dessinés en instances le long du tracé et les niveaux de détail qui les remplacent.

Chenilles : sources, couple d'un contrôleur et vue typée, tranche 3 d'ADR-217 (amendement A200, CAP-61) :

- Le natif rend un rapport par chenille (vitesse de la bande, glissements, charge, contact, chemin parcouru, compression
  de chaque galet) : `SIM_OUT` 20, ABI 69. Sources `track.<nom>.speed | travel | on_ground | slip | slip_lateral |
  load` et `road_wheel.<node>.compression` (schéma 18), répliquées chez les passagers.
- Le barbotin, le tendeur et les galets d'une chenille déclarée tournent et montent sans piste écrite ; une piste de la
  definition l'emporte.
- Un contrôleur lit `view.tracks()` (`TrackView`) et pose le couple d'un barbotin par `trackTorque(nom, couple)` :
  opcode `SET_TRACK_TORQUES` (79) ; le conducteur le prédit.
- Pas encore : le dessin de la bande qui défile et de ses maillons (tranche 4).

Chenilles déclarées, tranche 3 d'ADR-217 en partie (amendement A139, CAP-61) :

- `vehicle.tracks` au schéma 17 : barbotin, tendeur, galets et leur suspension, inertie de la bande, pneu, direction
  `differential` (pivot) ou `clutch_brake` ; un véhicule sans roue roule sur ses chenilles. `DEFN` 10, ABI 63 ; la
  vitesse des bandes au bloc d'état 11, restaurée par le monde prédit.
- Pas encore : le dessin de la bande (tranche 4), les sources `track.*`, le couple d'un contrôleur.

Chenilles au natif, tranche 2 d'ADR-217 (amendement A138, CAP-61) :

- `PhysicsWorld::attach_tracks` : jusqu'à huit chenilles par véhicule, leur bande menée par le groupe motopropulseur
  comme une roue motrice, leur contact par des échantillons sous et entre les galets et sur les rampes du barbotin et du
  tendeur ; direction `differential` (pivot à l'arrêt par `steer` seul) ou `clutch_brake`.
- Mesuré : repos et pente sans rampement, ligne droite, pivot sur place, virages symétriques, glace ; une marche de
  0,7 bloc franchie par les rampes, que le témoin sans rampe ne franchit pas.

Charge portée, tranche 1 d'ADR-217 (amendement A137, CAP-34) :

- **`loads`** au schéma 17 : seize charges au plus, chacune un pavé plein sur un node, de masse `niveau × max_mass`, son
  niveau lu à une source ou posé par `Assembly.loads().set(nom, kg)` (`@Experimental`), qui l'emporte jusqu'à `release`.
  Elle s'ajoute à la masse, au centre de masse et à l'inertie du corps qui porte le node, recomposés depuis leur origine
  après `mass` ; revenue à zéro, la masse est rendue au bit près.
- **La charge enfonce la suspension** : la masse de référence des ressorts (R-1060) est celle du corps à vide. Témoin
  vu rouge : avec la masse chargée, la compression d'un châssis chargé de moitié restait celle à vide.
- Au natif, `SET_LOADS` (opcode 43, ABI 63) ; sauvegarde `axion:loads` (clé optionnelle du NBT 8), `rename.loads`.
- Fin de tranche (amendement A139) : `loads` au schéma 17 ; le paramètre `load.<nom>.max_mass` ; les sources
  `load.<nom>.mass` et `level` ; la masse de chaque charge annoncée aux clients, et le monde prédit du conducteur la
  pose comme le serveur.

Poses d'un occupant, tranches 3 et 4 d'ADR-209 (amendements A134 et A135, CAP-80, CAP-101) :

- **Plusieurs poses par siège** (schéma 16) : `seats[].occupant.poses`, d'une à huit poses avec l'inclinaison du buste
  (`lean`), choisies par une variable par siège que le joueur fait défiler d'une commande ; tous les joueurs voient la
  pose prise.
- **Posture de pilote** `ride` : bras vers le guidon, jambes de part et d'autre de la selle. Une cible Mixin cliente de
  plus, `HumanoidModel.setupAnim`, sans effet hors d'un siège qui la déclare. L'API dit `Seat.Pose.RIDE`.

Occupants penchés, tranche 2 d'ADR-209 (amendement A133, CAP-80) :

- **Le joueur assis penche avec son siège** : roulis, tangage, tonneau et boucle, vu par tous les joueurs, quelle que soit
  sa vue ; son nom reste droit au-dessus de sa tête. Un siège droit est dessiné comme avant. Sans Mixin.
- Le joueur local tourne avec le lacet de son siège (et non plus de l'avant du véhicule) ; le lacet d'un siège dressé à la
  verticale se lit sur son haut.

Véhicules sur rails, tranche 1 d'ADR-218 (amendement A140, CAP-19), au natif seulement :

- **La voie** (`ax_vehicle::rail`) : des segments courbes raccordés, paramétrés par leur longueur, avec dévers, boucle et
  vrille ; évaluée à l'identique au serveur et au client.
- **Les bogies** (`PhysicsWorld::add_rail_track`, `add_bogie`) : chaque essieu tenu à la voie par le solveur, retenu
  (`captive`, boucles tête en bas) ou porté (`gravity`, qui décolle et déraille), heurtoir ou sortie en bout de voie ;
  état lisible et restaurable. Correctif P7 du Rapier vendorisé : le repère d'un joint avance avec la voie pendant le
  pas, sans quoi chaque courbe rognait la vitesse. Rien encore côté definition ni en jeu (tranche 2).
- **Les véhicules sur rails en jeu**, tranche 2 (amendement A141, schéma 17) : `vehicle.rail` déclare des bogies ; les
  rails de Minecraft et des mods deviennent des voies (virages en quart de cercle, pentes raccordées en douceur), lues
  dans les sections que la collision du monde tient ; un véhicule posé sur un rail s'y tient, les rails motorisés le
  poussent s'il le déclare (`powered_rail`) ; sources `rail.on_track`, `bogie.<nom>.*`, API `Assembly.rail()`.
  ABI 63, `DEFN` 10, bloc d'état 11, protocole `AXION-33`.
- **Les voies des modèles**, tranche 3 d'ADR-218 (amendement A142) : `rail_tracks` trace des voies par les nodes d'un
  modèle, qui bougent avec lui ; les voies se raccordent bout à bout (modules), `rail_switches` aiguille, des sections
  commandées (chaîne, frein, gare, lanceur) mènent les wagons ; API `Assembly.railTracks()`, source
  `bogie.<nom>.section`. Le heurtoir arrête sans renvoyer.
- **Une rame, une voie de mod, la trajectoire**, tranche 4 d'ADR-218 (amendement A215, schéma 18) : des bogies `driven` et
  `vehicle.rail.traction` (force par essieu, vitesse maximale, marche arrière, frein, force de tenue) font tirer la rame
  par ses bogies moteurs, les voitures attelées suivant leurs propres bogies ; `registerRailProvider` fournit des voies
  qu'aucun bloc ne porte (pures, validées, une par section de 16 blocs tenue, aucun chunk chargé) ;
  `registerRailListener` suit les sections entrées et quittées, les poses et les déraillements ; la trajectoire d'un
  véhicule (ADR-212) longe la voie de bloc ou de mod qu'il suit ; l'overlay `rails` (31.4) la dessine avec chaque bogie.
- **Quatre exemples sur rails**, tranche 5 d'ADR-218 (amendement A216, T-521, T-522) : `axion:example/mine_cart`,
  `rail_locomotive` (deux bogies moteurs, un conducteur), `rail_car` (deux places, attelée derrière la locomotive) et
  `coaster_module` (un grand huit fermé de 241 blocs : gare tenue par une variable, chaîne de 15 blocs, grande descente,
  boucle verticale, frein, relance) ; R-1790 passe à vingt-trois. Le générateur de leurs modèles est
  `tools/assets/exemples_rails.py`. La grille d'ADR-160 D7 de CAP-19 est dans l'ADR, avec ses points ouverts.

Vue solidaire, tranche 1 d'ADR-209 (amendement A118, CAP-80) :

- **Assiette d'une vue** : une caméra déclare `attitude` au schéma 15 — `level` (défaut, comme avant) ou `attached` : la
  tête du joueur penche avec son siège, tonneau et boucle compris ; la visée reste au centre de l'écran. Sans Mixin.
- **Confort** : l'option client `camera.level_horizon` tient l'horizon sur toutes les vues.

Rafales et zones d'un mod, tranche 2 d'ADR-214 (amendement A129, CAP-89, CAP-95, ADR-220 D1) :

- **Rafales** : une dimension déclare `gusts` (`amplitude`, `length`, `period`, `vertical`, `seed`) ; le vent de chaque
  point en varie dans l'espace et le temps, au tick du serveur, et le client qui prédit retrouve la même rafale.
- **Zones d'environnement** : un mod déclare des boîtes, des sphères ou toute une dimension
  (`PhysicsService.environmentZones`) qui changent le vent, les rafales, la gravité, la densité et la température de
  l'air, l'adhérence du sol, la pluie et le mouillé, par opération (remplacer, ajouter, multiplier), avec un fondu en
  bord et une priorité. Elles partent aux clients, dont le monde prédit les applique même sans le mod.
- **Lecture** : `VehicleView.environment()`, `PhysicsService.environmentAt`, `/axion env [<position>]` ; les sources
  `env.*` et `body.airspeed` comptent rafales et zones.
- **Réglage** : `physics.environment_max_zones` (64 par défaut) ; au-delà, une zone est refusée en nommant son mod.
- **Compatibilité** : ABI 62, protocole `AXION-32`. Ni `DEFN`, ni bloc d'état, ni sauvegardes ne changent.

Environnement d'une dimension, tranche 1 d'ADR-214 (amendement A120, CAP-83) :

- **Gravité, vent et air par dimension** : réglés champ par champ par le fichier du serveur
  (`[dimensions."<ns>:<chemin>".environment]`), par un mod (`PhysicsService.setEnvironment`) ou par le contenu d'un mod
  (`environment` d'`axion/dimensions/<chemin>.json`), dans cet ordre de force. L'air déclaré suit l'altitude
  (`density`, `reference_y`, `scale_height`, `temperature`) ; traînée, portance et appui lisent sa densité au point où
  ils agissent. Sans réglage, rien ne change : `physics.gravity`, aucun vent, 1,225 kg/m³ partout.
- **Prédiction** : le monde prédit reçoit l'environnement du serveur avant son premier pas ; la gravité du client ne
  coupe plus la prédiction.
- **Sources** au schéma 15 : `env.wind_x`, `wind_y`, `wind_z`, `wind_speed`, `air_density`, `air_temperature`,
  `body.airspeed`, `body.angle_of_attack`, `body.sideslip` ; `/axion dimension` montre l'environnement et ses sources.
- **Compatibilité** : ABI 59 (`SetDimensionEnv` de 64 octets), protocole `AXION-29`. Ni `DEFN`, ni bloc d'état, ni
  sauvegardes ne changent.

Les deux-roues, tranche 2 d'ADR-215 (amendement A130, CAP-19) :

- **`vehicle.balance` au schéma 16** : un créateur déclare l'équilibre d'un deux-roues dans sa definition ; refusé et
  nommé sans roue, ou si l'angle de chute n'excède pas l'inclinaison la plus forte. La compilation avertit quand le corps
  racine touche le sol avant `max_lean`, avec l'angle où il touche.
- **Réglable et remplaçable** : paramètres `balance.assist` et `balance.max_torque` par instance ; un contrôleur qui
  pose l'assistance à 0 et son couple remplace l'équilibre.
- **Lisible** : sources `balance.fallen` et `balance.lean_target` (envoyées aux passagers quand une piste ou une jauge
  les lit), `VehicleView.balance()` dans l'API.

Les marcheurs, tranche 1 d'ADR-219 (amendement A143, CAP-64), en fonctions pures que rien n'appelle encore :

- **Cinématique inverse** : une patte de 1 à 8 segments atteint sa cible, pliée du côté déclaré, ou se tend vers elle ;
  deux segments par la solution analytique, plus par 16 tours fixes de FABRIK. Sans fonction de la libm (C-16) : une
  empreinte d'or la fige.
- **Cycle de marche** : phase, appui et vol, arc du pied, allure choisie à la vitesse avec hystérésis, placement du pied
  devant la vitesse, refus nommé d'un appui (vide, trop haut ou trop bas, pente que le frottement ne tient pas).

Les marcheurs, tranche 4 d'ADR-219 :

- **Deux exemples** : un quadrupède (marche, trot) et un bipède, `axion:example/quadruped` et `axion:example/biped`.
- **Tout droit** : un pied posé tient le lacet par sa semelle ; le bipède ne marche plus en arc.

Les marcheurs, tranche 3 d'ADR-219 (amendement A146) :

- **Déclarer des pattes** : `vehicle.legs` au schéma 17 (pattes, allures, soutien, lacet, bord du vide, équilibre), un
  véhicule sans roue ; chaque écart refusé en le nommant.
- **Les voir marcher** : le moteur pose chaque jambe de la hanche au pied et l'envoie aux joueurs ; les colliders des
  jambes la suivent, sans masse.
- **Compatibilité** : `DEFN` 10, ABI 63, `SIM_OUT` schéma 17, protocole `AXION-33`.

Les marcheurs, fin de la tranche 2 d'ADR-219 (amendement A145), au natif :

- **Équilibre** : un marcheur qui déclare `balance` se tient droit au trot et sur deux pieds ; sans, un bipède bascule.
- **Les pattes touchent** : leurs colliders suivent la pose calculée, sans masse, et le pied ne porte que par son rayon.
- **Sols en mouvement** : un pied posé sur un pont, un navire ou un autre véhicule le suit sans glisser.
- **Compatibilité** : bloc d'état natif version 11 (les pattes) ; ni `DEFN`, ni ABI, ni protocole, ni sauvegardes ne
  changent.

Les marcheurs, tranche 2 d'ADR-219, première partie (amendement A144), au natif seulement — la definition ne les
déclare qu'à la tranche 3 :

- **Marcher sur ses pieds** : un véhicule à pattes se tient à la hauteur de son modèle, marche à la vitesse demandée,
  tourne, patine sur la glace, monte une marche ; chaque pied posé porte et pousse, borné par le frottement du sol.
- **Au bord du vide** : le pas est refusé et le marcheur s'arrête ; `edge_walk` le laisse tomber.

Les deux-roues, tranche 1 d'ADR-215 (amendement A121, CAP-19), au natif seulement — la definition ne le déclare
qu'à la tranche 2 :

- **Équilibre déclaré** : un véhicule qui porte un bloc d'équilibre se penche seul dans un virage, à l'inclinaison
  `atan(v²/(r·g))` du virage qu'il parcourt, par un couple borné sur son corps racine ; le guidon ne demande pas un
  virage que l'inclinaison ne tient pas. Sa suspension pousse au point de contact. Calculs sans fonction de la libm (C-16).
- **Chute et béquille** : au-delà de son angle de chute, il tombe et reste couché ; un conducteur qui monte à l'arrêt le
  relève ; sans conducteur, il tient droit sur sa béquille à l'arrêt et se laisse tomber en mouvement. Le poids du pilote,
  mené par le tangage du siège, lève le nez. Bloc d'état natif version 10 (l'état « tombé »).

Joints commandés, tranche 1 d'ADR-216 (amendement A122, CAP-77) :

- **Moteurs de joints commandés** (schéma de definition 15) : un moteur qui déclare `max_force` et `max_speed` se
  commande par `motor.command` (cible, vitesse, force), lié à des variables, des axes `input.<nom>` ou des sources ; la
  cible d'un servo avance en rampe, un moteur en vitesse arrêté tient sa position. La rampe et la position tenue se
  sauvent (schéma NBT 8). Protocole 29, ABI 60.

Joints commandés, tranche 2 d'ADR-216 (amendement A166, CAP-77) :

- **Par l'API et par un contrôleur** : `Assembly.joints()` (`drive`, `release`, `JointView`, résultat nommé),
  `ControllerOutput.joint` et `VehicleView.joint`. Priorité, grandeur par grandeur : contrôleur, API, source de la
  definition, valeur déclarée. La commande de l'API se sauve par nom de joint (`axion:joint_commands`).
- **Réglage par instance** : paramètres `joint.<nom>.max_force` et `joint.<nom>.max_speed` ; source
  `joint.<nom>.command` (consigne appliquée).
- **Prédiction** : le conducteur d'un véhicule calcule la consigne de ses moteurs comme le serveur.

L'eau, tranche 1 d'ADR-213 (amendement A124, CAP-18, CAP-62) :

- **Flottaison continue** : un corps flotte au niveau de sa densité relative (une caisse de 300 kg/m³ s'enfonce de 30 %
  de sa hauteur dans l'eau), au lieu des sauts 0, ½, 1 des huit coins ; une caisse large inclinée se redresse.
- **Traînée relative à l'eau** et amortissement : un corps dans un fluide est freiné sur ses trois axes et s'arrête, puis
  s'endort ; le vent ne pousse plus la part immergée. Une eau retirée ou posée réveille les corps qu'elle touchait.
- **Densité propre à chaque fluide** : la lave (3 000 kg/m³) porte plus que l'eau ; réglable par le serveur
  (`[fluids."<id>"]` d'`axion-server-overrides.toml`), l'API (`physics().setFluidDensity`) et le contenu d'un mod
  (`axion/fluids/<chemin>.json`).
- **ABI 61** (`SET_WORLD_FLUID` porte une densité par boîte) et **protocole** `AXION-31` (`S2C_FluidDensities`) : un
  client et un serveur d'avant cette version se refusent.

Vitesse maximale réglable, ADR-211 (amendement A125, CAP-107) :

- **Quatre sources, dans l'ordre décidé** : `physics.max_speed` de la definition (schéma 16), la vitesse par type et
  sous-type de `[vehicle_speeds]` dans `axion-server-overrides.toml` (la definition déclare `category`), la vitesse
  qu'un mod force par `Assembly.forceMaxSpeed` (la plus petite des causes, sauvegardée dans `axion:vmax`), et le plafond
  de la dimension, que personne ne dépasse : 680 m/s sans réglage, `max_speed` des réglages de dimension (fichier du
  serveur, `PhysicsService.setDimensionSpeedCap`, fichier de données au schéma 2).
- **Natif** : opcode `SET_SPEED_LIMIT`, ABI 62 ; la borne angulaire de R-180 ne change pas.
- **Réseau** : protocole 32, descripteur 22 ; une vitesse au-delà de 300 m/s voyage entière dans son entrée du
  snapshot, et le monde prédit reçoit la vitesse maximale effective.
- **Masse et inertie, CAP-114 (amendement A127)** : `Assembly.massProperties()` rend la masse, le centre de masse et
  le tenseur d'inertie que le moteur simule (`axion_assembly_mass`).
- **Relecture d'ADR-211 (amendement A127)** : la borne d'un tick part au natif avant les vitesses imposées du même tick ;
  chaque membre d'un ensemble prédit reçoit sa vitesse maximale ; `speedLimit()` se lit sur le thread autoritatif ; une
  vitesse imposée ou une borne illisible en `float` est refusée ; une vitesse large non finie ne casse plus le
  snapshot ; le plafond interne du solveur redescend avec les bornes présentes.
- **API, CAP-114 (ADR-220 D2, amendement A126)** : `AssemblyService.byId(UUID)` et `all(Level)`,
  `Assembly.setLinearVelocity` et `setAngularVelocity` (opcode `SET_ASSEMBLY_VELOCITY`), bornées par la vitesse maximale.
- **Diagnostic** : `/axion info` dit la vitesse effective, sa source, la catégorie et les causes ; `/axion dimension` le
  plafond et ses sources.

Chargement de la trajectoire, tranche 1 d'ADR-212 (amendement A128, CAP-35) :

- Un véhicule qu'un joueur pilote fait charger à l'avance les chunks de sa course, virage compris, avec ceux de son
  ensemble attaché (R-646) ; réglages `[world.trajectory]` d'`axion-server.toml`, `0` pour couper, métriques
  `axion.world.trajectory.*`.

Chargement de la trajectoire, tranches 2 et 3 d'ADR-212 (amendements A172, A173 ; CAP-112, CAP-97) :

- **Vol sans terrain** (R-647) : une section non chargée est vide hors de la hauteur de construction, dans une
  dimension déclarée sans terrain (`terrain = "none"` : fichier du serveur, `PhysicsService.setDimensionTerrain`,
  `axion/dimensions/*.json` au schéma 3) et, au serveur, au-dessus du sol que le générateur estime sans rien générer,
  plus `world.terrain.ground_margin` ; très haut, rien ne se charge ; protocole 34, le terrain va au monde prédit.
- **Le véhicule qui devance le terrain s'arrête sans choc** (R-648) devant une section non prête, son conducteur
  prévenu ; métrique `axion.world.trajectory.unready_stops`.
- **Un engin sans pilote** fait charger sa trajectoire quand son mod le demande (`Assembly.requestTrajectoryLoading`,
  `world.trajectory.allow_api`).
- **Diagnostic** : `/axion info` dit horizon, palier et colonnes ; `/axion dimension` le terrain ; overlay
  `trajectory`.
- **Guide « Voler loin et vite »** (FLIGHT, FR et EN, clôture d'ADR-212, A174) : la vitesse recommandée, mesurée en
  vol avec ses conditions (80 m/s en terrain neuf, distance d'affichage 10, sans mod d'optimisation) ; un joueur à bord
  garde son couloir au-dessus du sol estimé.

Clôture d'ADR-208 (amendement A115) :

- **Nom d'un axe traduisible** : `seats[].axes[].label`, clé de langue affichée à la montée à la place du nom.
- **Exemple livré** `axion:example/control_post` : un siège, un levier à cinq crans qui mène une charge, une tourelle qui
  suit le regard (R-1790 : huit exemples).

Regard et souris, tranche 4 d'ADR-208 (amendement A114, CAP-81) :

- **Regard de l'occupant** : un siège qui déclare `"look": true` (schéma 14) envoie le regard de son occupant dans le
  repère du siège ; il se lit par les sources `seat.<n>.look_yaw` et `look_pitch` et par `Assembly.look(siège)`.
- **Axes à la souris** : un axe prend `source` (`mouse_x`, `mouse_y`) et `sensitivity` à la place de ses commandes ; la
  caméra ne tourne pas tant qu'il tient la souris, et la touche « regard libre » (Alt gauche) la rend. Sans Mixin.
- **Protocole** `AXION-28` : un client et un serveur d'avant cette version se refusent.

Touches et prédiction des axes, tranche 3 d'ADR-208 (amendement A113, CAP-60, CAP-17) :

- **Prédiction** : le client du conducteur fait avancer ses axes d'un pas par entrée envoyée, comme le serveur, et les
  contrôles qu'ils mènent entrent aussitôt dans la conduite prédite ; une correction les rejoue depuis l'état du serveur.
  Un véhicule conduit à distance par un axe n'est plus corrigé à chaque pas.
- **Touches** : les commandes 9 à 16, sans affectation par défaut, et le tangage, le roulis et le lacet au pavé
  numérique (`2`/`8`, `4`/`6`, `7`/`9`), réassignables, libellés en français et en anglais. Tangage positif nez en haut,
  roulis positif côté droit vers le bas, lacet positif à droite.
- **À la montée**, chaque axe s'annonce avec la touche qui le monte et celle qui le descend.

Tangage, roulis, lacet et seize commandes, tranche 2 d'ADR-208 (amendement A112, CAP-17) :

- **Entrée du véhicule** : `pitch`, `roll` et `yaw`, dans [-1, 1], au schéma 14 — dans `controls`, comme cible d'un axe,
  et lisibles par les sources `vehicle.pitch`, `vehicle.roll`, `vehicle.yaw` (un propulseur s'y branche par sa
  `command`). Ils réveillent un véhicule endormi ; le moteur ne les exécute pas de lui-même.
- **Seize commandes génériques** par siège au schéma 14 (huit avant) : `bindings`, `up` et `down` acceptent 9 à 16. Leurs
  touches viennent avec la tranche 3.
- **API** : `DriverInput` porte `pitch`, `roll`, `yaw` ; le constructeur à six valeurs reste.
- **Compatibilité** : ABI 58, protocole `AXION-27` (un client et un serveur d'avant ne se parlent plus), bloc d'état 9,
  descripteur d'états 21. Ni `DEFN` ni les sauvegardes ne changent.

Axes de siège, tranche 1 (ADR-208, amendement A111, CAP-60) :

- **Schéma de definition 14** : un siège déclare des `axes` — leviers `direct`, `progressive` ou `return`, avec bornes,
  neutre, vitesses, crans, et une commande qui monte et une qui descend — qui mènent une entrée du véhicule (`throttle`,
  `brake`, `steer`, `clutch`, `handbrake`) ou une variable de la definition. La position est une variable : sauvegardée,
  posable par l'API, lisible par la source `input.<nom>`. Le serveur avance d'un pas par entrée appliquée, les entrées
  rattrapées comprises. Le client du conducteur ne les prédit pas encore (tranche 3).

Grappes de simulation, origine flottante et échelle des distances (ADR-207, amendement A110, CAP-82 et CAP-113) :

- La physique d'une dimension se partage en **grappes de simulation**, chacune autour de sa propre origine flottante : un
  véhicule à 1 000 000 de blocs, ou deux joueurs à 100 000 blocs l'un de l'autre, simulent avec la précision du centre du
  monde. Une origine se rebase quand son centre s'écarte de plus de 1 024 blocs ; les grappes se séparent et fusionnent
  d'elles-mêmes. Un client prédit se rebase de même (le monde prédit est une grappe).
- **Échelle des distances par dimension** (CAP-113) : `DistanceScale` et `DistanceScaleSetting` dans l'API, trois sources
  (fichier de surcharges du serveur `[dimensions."<ns>:<chemin>"]`, API d'un mod `PhysicsService.setDistanceScale`,
  contenu enregistré sous `axion/dimensions`), la plus forte l'emportant. L'échelle ne touche que les grands trajets : près
  d'un collider, 1 bloc reste 1 mètre. Les vitesses restent réelles (CAP-107). Le protocole passe à `AXION-26` (message de
  dimension, échelle effective en pied de snapshot), l'ABI à 57.
- Diagnostic : `/axion dimension [<dimension>]` (échelle en vigueur, source, ce que dit chacune, grappes du natif) et
  `/axion info <cible>` (échelle effective et grappe d'une assembly), et l'overlay `clusters` (zone de rebasage, étendue
  et axes de l'origine de chaque grappe ; mode développeur).
- Clôture (tranche 5) : coûts mesurés (un rebasage coûte environ 0,35 µs par collider de la grappe, 2 ms à 5 000 corps ;
  une migration ou une fusion se perd dans le bruit d'un tick ; la requête de l'échelle 0,3 à 1,6 µs par assembly), scène
  rejouée au bord du monde (29 999 984 blocs) au bit près, campagnes de jeu `tools/campagne/prediction.py --longue` et
  `--eloigne` et `tools/campagne/serveur_echelle.py` (le vrai fichier de surcharges lu par un serveur dédié).

Objet et onglet créatif des véhicules (ADR-206, amendement A104) :

- Chaque véhicule chargé apparaît dans l'onglet créatif « Véhicules AXION » ; un clic droit avec son objet le pose
  (un seul objet, `axion:vehicle`, qui porte l'identifiant de la definition). Consommé en survie, pas en créatif ;
  refusé, sans rien consommer et en disant pourquoi, quand la place manque ou que la definition a disparu.
- Schéma de definition 13 : section `item` d'un véhicule (clé de traduction du nom, modèle d'icône).
- API : `AxionApi.vehicleItem(id)`, pour qu'un mod range ses véhicules dans son propre onglet.

Feuille de route (ADR-205, amendement A91) :

- Jalon **M9b — Effets spéciaux** ajouté avant la 1.0 : feu, fumée, brouillard, gouttes, saleté, réglables et créables
  par d'autres (réglages, Java, shaders avec repli). Rien n'est encore codé.
- Au jalon M9 (amendement A92) : une page « AXION Engine » des réglages graphiques en jeu, y compris sous Embeddium et
  ses variantes. Rien n'est encore codé.
- En M5b, au chantier de l'air (amendement A93) : rafales, aspiration derrière un véhicule, poussée selon l'air,
  ingestion par un réacteur et température du moteur ; les dégâts d'ingestion en M7. Rien n'est encore codé.
- En M5b (amendement A94) : un mod pourra fournir les conditions d'environnement selon le lieu et l'instant (météo),
  et la portance des ailes se réglera à chaud. Rien n'est encore codé.
- En M5b (amendement A95) : un véhicule autonome (missile, drone) pourra charger sa trajectoire à la demande d'un mod,
  et un véhicule lancé depuis un porteur partira avec sa vitesse, sans le heurter. Rien n'est encore codé.
- Amendement A96 : cockpit dense, écran caméra, viseur tête haute et coût des détails (M9) ; roues escamotables,
  plusieurs poses par siège et réservoir largable (M5b) ; coffres, fours, machines et câblage posables (M10).
- Amendement A97 : vitesse maximale réglable (M5b), cabine et lumière qui traverse (M9), son dedans et dehors et
  propagation à grande distance jusqu'au bang supersonique (M8).
- Amendement A98 : objet et onglet créatif des véhicules en M5b (promis dès M5, manqués), réparation rangée en M7,
  ajustement des collisions en M6 et quelques renvois de jalon corrigés.
- Amendement A99 : la vitesse réglable vise aussi Mach 10 et au-delà, puis les vitesses spatiales.
- Amendement A100 : plafond de vitesse par dimension, réglé par le serveur (vers Mach 2 avec terrain, quasi aucun
  dans l'espace).
- Amendement A101 : vol sans terrain en M5b, très haut ou dans l'espace, sans charger ce qu'il y a dessous.
- Amendement A102 : échelle des distances par dimension en M5b, 1 par défaut ; le compteur reste réel, les blocs
  parcourus sont divisés par l'échelle.
  Rien n'est encore codé.

M5b (en cours), ADR-204, tranche 4 :

- Pousser, tourner et mener un corps nommé (R-1099, amendement A106) : `Assembly.bodies()`, et une forme nommée de
  `applyImpulse`, `applyForce`, `applyTorque` et de `setKinematicTransform` (ce dernier sur une assembly figée
  seulement) ; un nom inconnu lève en citant les noms admis.
- Un contrôleur de véhicule pousse et tourne un corps nommé, prédit chez le conducteur : `ControllerOutput.force(corps,
  force, point, repère)` et `torque(corps, couple, repère)`, `Frame.LOCAL` ou `Frame.WORLD` ; au plus 64 par véhicule
  et par tick, le surplus écarté et nommé au journal avec son mod.
- Overlay `forces` : la poussée de chaque propulseur et les forces des contrôleurs du dernier tick, de la couleur du mod
  qui les a posées et nommées par lui.
- Frontières : le rang du corps dans `ApplyForce` (40 octets) et `SetKinematic` (56 octets), opcode `SET_BODY_FORCES`,
  ABI 54.

M5b (en cours), ADR-204, tranche 3 :

- Les sources d'attitude et de joint (R-1098, amendement A103) : `body.yaw | pitch | roll | linear_speed |
  angular_speed | on_ground | in_fluid`, et au schéma 12 `body.vertical_speed | altitude | immersion`,
  `body.<corps>.<champ>`, `joint.<nom>.torque | broken`, en plus de `joint.<nom>.position | velocity | force | jammed`.
  Toutes se lisent par les pistes, `Assembly.source` et `VehicleView.source`, au serveur, au client qui prédit et chez un
  passager ; `VehicleView.body()` et `body(nom)` rendent une `BodyView` typée. Les conventions de signe sont dans
  l'ANNEXE A.4 (un nez qui monte : tangage positif).
- Les autres joueurs voient bouger ce que les pistes et les jauges affichent : le serveur n'envoie que ces lectures.
- `/axion sources <cible> [préfixe]` liste les sources d'une assembly et leur valeur au serveur.
- Frontières : `SIM_OUT` 13 (`JointState` de 32 octets, section `BodyEnvironment`, `TOUCHING_GROUND` posé), ABI 53,
  protocole AXION-25 (descripteur d'états 19).

M5b (en cours), ADR-204, tranche 2 :

- Le véhicule sans roue (R-1096, R-1097) : au schéma 12, `"kind": "vehicle"` sans roue se simule, se monte, se conduit,
  se prédit, se corrige et se sauvegarde. `propulsion.thrusters`, seize au plus : un propulseur **direct** (une tuyère :
  il suit `throttle − brake` du conducteur ou une source `command`, au premier ordre, brûle sa réserve, pousse en arrière
  au frein) ou **mené par l'arbre** (un ventilateur : une charge en `s·|s|` sur l'arbre de sortie, contre laquelle le
  moteur trouve son régime). `thruster.<nom>.max_thrust` se règle par instance ; `thruster.<nom>.thrust` et `ratio` se
  lisent. Le niveau des tuyères se sauvegarde (`axion:thrusters`, NBT 7).
- Exemple livré `axion:example/jet_sled`, une luge à réaction dont la flamme suit la poussée (R-1790 : sept exemples).
- Frontières : `DEFN` 8, ABI 52 (`SET_THRUSTERS`, `ThrusterReport` dans `SIM_OUT` 12, bloc d'état 8), protocole
  AXION-24 (le niveau de chaque propulseur dans l'état du véhicule).

M5b (en cours), ADR-204, tranche 1 :

- Schéma de definition 12 : `"kind": "vehicle"` fait le véhicule ; un bloc que le moteur n'exécuterait pas
  (`powertrain`, `energy`, `aero`, `vehicle.controllers` hors d'un véhicule ; `steering`, `brakes`, différentiel, roues
  motrices et antipatinage sans roue) est refusé avec son chemin (R-1096). Un véhicule sans roue reste refusé tant que
  le moteur ne le simule pas. `DefinitionBuilder` écrit le schéma 12.
- Aux schémas 1 à 11, rien ne change de sens ; une definition sans roue qui déclare de tels blocs est avertie, bloc par
  bloc, au journal et dans `/axion defs`.

M5 (terminé le 2026-12-12, Definition of Done prononcée par Killian) — véhicules, sièges, attaches, gouverneur,
overlay ; entrées du 11 novembre au 12 décembre 2026. ADR-201, ADR-202 et ADR-203 sont acceptés (A86).

- Buggys d'exemple (ADR-158, A85) : chaque roue porte un repère clair sur sa face extérieure, qui montre qu'elle
  tourne et dans quel sens (`tools/assets/buggy_repere.py`).
- Documentation créateur (CAP-36, A84), en français et en anglais : déclarer un véhicule à roues, les modèles 3D
  (`ASSETS.md`, R-850), l'API Java (`API.md`, liste des types générée et vérifiée en CI par
  `tools/docs/api_reference.py`) et l'installation.
- Mesures (CAP-53) : relevés du serveur, du client, des sous-pas, des attaches, de l'animation, de la prédiction et
  des couplages sous `docs/mesures/`, outil `tools/campagne/mesure.py`. Avec quatre joueurs connectés, le budget de
  simulation est dépassé à partir de 32 véhicules à couplage accompagnés chacun d'un corps posé, et le gouverneur
  descend au palier `SAFE` (`docs/mesures/CAP-53-serveur-joueurs-2026-12-11.md`, amendement A80).
- API (CAP-52, R-1751) : la compatibilité binaire est gardée en CI par japicmp contre un commit de référence, hors
  éléments `@Experimental`.
- Couplages entre joints (C-34, CAP-34, ADR-188) : engrenage et crémaillère (`couplings`, schéma 9), rapport réglable
  par instance, exemple `axion:example/gearbox` ; le couplage se résout dans le solveur, en bloc avec ses deux joints,
  et tient une pièce menée légère sous charge (ADR-203, correctif P5 du Rapier vendorisé) ; son état est prédit et
  montré par `/axion couplings` (ADR-201).
- Échelle (CAP-34) : d'une definition, sur la géométrie seule (ADR-188), et d'une instance de 0,1 à 10
  (`/axion scale`, `Assembly.setScale` avec sa cause, ADR-189 et ADR-201), plafonnée par
  `content.max_scale_variants`.
- Commandes et gestes d'administration (CAP-34, ADR-183) : forces et couples tenus un tick, téléportation d'une
  assembly et de ce qui lui est attaché (`/axion tp`, `/tp`), gel par causes et pilotage d'une assembly figée
  (`/axion freeze`), `/axion rename` ; un mod lit la vitesse d'une assembly et la pousse.
- API d'addon (CAP-11, ADR-187, ADR-190, ADR-191, ADR-193, ADR-194, ADR-199) : écouteurs de la vie d'une assembly, de
  ses chocs et des commandes de son conducteur ; sources et canaux d'addon, données d'un mod envoyées aux clients,
  sections d'extension à la racine et à la pièce (schéma 10) ; nodes (cachés par causes), état et diagnostic,
  registres résolus, rayons avec exclusions et budget (`budgets.query_ns_per_tick`), sockets ; qualité (lecture,
  écouteur, niveau tenu par un mod) ; distance de dessin et biais de LOD par assembly (`/axion view`) ; occupant d'un
  siège, asseoir et éjecter ; `AnimationControl.setWeight` et `toggle` ; commandes `/axion registry`, `raycast`,
  `nodes` et de lecture des extensions et des données des mods.
- Gouverneur de qualité (C-77, ADR-192) : niveaux ajustés selon les budgets mesurés, chaîne de dégradation du rendu,
  skinning au processeur en repli, nodes de détail (schéma 11), palier `SAFE` qui ne simule que ce qu'un joueur
  conduit, `/axion render quality`, `/axion diag dump`.
- Overlay de diagnostic (C-73, R-1776) : à la demande, avec la cause de chaque baisse de qualité, en français et en
  anglais ; sa touche se règle dans les Contrôles du jeu.
- Prise du volant (C-51, ADR-195, R-1685) : la prédiction s'échauffe à la connexion ; à froid, la prise du volant
  passe de 120 à 34 ms sur le poste mesuré.
- Contenu qui évolue (CAP-38, CAP-33, ADR-175, ADR-179) : corps et joints sauvegardés par nom (NBT 6), restauration
  partielle nommée (`E-7012`), `revision`, `migrations` et `replaces` (schéma 7), reliure à chaud des assemblies
  vivantes, l'ancien modèle restant affiché ; une attache suit le crochet renommé de l'autre assembly.
- Joueurs et entités sur une assembly (CAP-14, ADR-178, ADR-184, ADR-185) : collision (première cible Mixin,
  `Entity.collide`), support et transport d'un joueur debout, poussée, masse finie de son proxy, vue des autres
  joueurs, `/axion carry`, `physics.player_carry`.
- Occupants (CAP-13, CAP-56, ADR-177) : pose, échelle et œil par siège (`seats[].occupant`), `Assembly.seats()`,
  mannequin du joueur généré par le jeu (`./gradlew genMannequin`).
- Pneus, météo et sol (CAP-20, ADR-176, ADR-180, ADR-181) : usure des pneus, route mouillée par la pluie, première
  couche de neige, matériau du bloc sous chaque roue (jusqu'à 16 par tuile), lu par l'API et `/axion wear` ;
  correspondances bloc vers matériau écrites en Java.
- Énergie (CAP-12, CAP-76, ADR-176, ADR-182) : démarreur et contact, réservoir et batterie, réserves nommées et typées
  (schéma 8), moteurs électriques avec récupération réglable, hybride et prolongateur d'autonomie, `/axion energy`.
- Événements et actions de contenu (CAP-02, CAP-04, CAP-05, CAP-16, CAP-43, ADR-173, ADR-174) : actions qui changent
  l'état des nodes, `emit_event` et écouteurs, `trigger` à grammaire fermée, poids et masque de couche, variables par
  siège, capteurs, actions et interactions de mods, écouteurs qui refusent un siège ou une interaction, sources du
  monde lues par l'API des deux côtés.
- Attaches (C-48, CAP-15, CAP-37, ADR-171) : sockets (schéma 6), liaisons entre assemblies et vers le monde, corde,
  treuil, aimant, prise de force, sauvegarde et rétablissement ; l'ensemble attaché s'endort, se décharge et se
  prédit d'un bloc.
- Caméras et tableau de bord (CAP-10, ADR-170) : vues cockpit, poursuite et fixes (F5), jauges déclarées et widgets
  d'addon (schéma 5).
- Prédiction du véhicule piloté (C-33, C-51, ADR-168, ADR-186) : monde prédit chez le client, rejeu et corrections
  lissées, proxies de ce qui entoure le véhicule ; chaque genre de message du client a son compte (R-1690).
- Connexion (ADR-169) : le client rattrape la course de connexion de Forge 47 qui le laissait expirer
  (`net.connection_read_rescue`).
- Réglage à chaud (CAP-03, CAP-39, ADR-167) : paramètres d'une instance à causes composées, plages et modificateurs
  déclarés (schéma 4), contrôleurs de véhicule d'addon, `/axion params`.
- Addons (ADR-162, ADR-165, ADR-166) : builder Java des définitions généré du schéma, `/axion dev reload`,
  `/axion defs`, addons exigés à la connexion, `axion-server-overrides.toml`, version d'API exigée, kit de GameTests
  et validateur hors jeu, publication Maven d'`axion-api` et d'un modèle de mod, site de documentation bilingue.
- Textures (ADR-164) : filtrage anisotrope en option (`render.anisotropy`).
- Variables et commandes (CAP-01, CAP-02, ADR-163) : état du véhicule répliqué, variables de contenu, huit commandes
  réassignables, pistes de visibilité, d'émission et de couleur, phares du buggy d'exemple selon l'heure.
- Vehicules (C-33, ADR-159, tranche 3) : la voiture se conduit au clavier.
  Moteur, embrayage automatique, boites manuelle, automatique (marche arriere
  par la touche de frein tenue a l'arret) et directe, differentiels libre,
  bloque et a glissement limite, direction d'Ackermann, freins et frein a
  main, resistance au roulement, trainee et appui ; ABS, antipatinage et
  controle de stabilite declaratifs, desactives par defaut. Sans conducteur,
  le frein de stationnement est serre. Deux touches de boite reassignables
  (`R`, `F`). `DEFN` 3, ABI 20.
- Vehicules (C-33, ADR-159) : les roues suivent la suspension et tournent a
  l'image, pose procedurale des nodes au client. ABI 19, protocole 5.
- Vehicules (C-33, ADR-159, tranche 2) : roues par rayon, suspension et pneus
  dans le pas physique ; overlays `raycasts`, `wheels`, `suspension`.
- Vehicules (C-33, ADR-159, tranche 1) : les definitions compilent leurs roues,
  motopropulseur, direction, freins et aero ; pneus declares sous
  `data/<ns>/axion/tires/`, champ `axle` des roues. ABI 18, protocole 4.
- Sieges (C-53, ADR-158, tranche 4) : le conducteur envoie ses entrees au
  serveur, qui les valide et les borne (`C2S_Input`, protocole 3) ; un clic
  sur un node joue ou bascule son animation, vue des autres joueurs. ABI 17.
- Sieges (C-53, ADR-158) : une assembly reste dans le monde quand son seul
  joueur se deconnecte ; il retrouve son siege a son retour.
- Sieges (C-53, ADR-158, tranche 3) : le passager descend a la premiere sortie
  libre, sinon au siege, sinon a la place libre la plus proche ; sans aucune
  place, il reste assis ; une ejection n'est jamais refusee. Une assembly
  supprimee fait descendre ses passagers par la meme regle. ABI 16.
- Sieges (C-53, ADR-158, tranche 2b) : un clic droit sur le siege ou sur une
  portiere `sit` d'une assembly y assoit le joueur, vise par un rayon du
  serveur ; le passager est pose a son siege a chaque tick, au serveur comme
  au client ; un siege pris refuse ; le joueur retrouve son siege quand il
  revient en jeu.
- Sieges (C-53, ADR-158, tranche 2a) : un rayon natif qui ne vise que les
  colliders d'une assembly, et rend le corps et le collider touches ; le
  resume de compilation rend les nodes de l'asset (parent, corps, pose dans
  le corps) et le node porteur de chaque collider. ABI 15.
- Sieges (C-53, ADR-158, tranche 1) : la definition compilee garde ses sieges
  et ses interactions, chacun au node que le natif a resolu ; un siege sans
  node, un second conducteur, un controle inconnu et une interaction
  incomplete sont refuses ; les actions sans systeme sont signalees. ABI 14 :
  le resume de compilation rend le node de chaque reference.
- M4 (termine le 2026-11-05, Definition of Done prononcee par Killian) — reseau, animation,
  culling et LOD, joints, persistance :
  - reseau (C-51, ADR-150) : canal `axion:main` exige des deux cotes, un
    client sans AXION etant refuse par Forge avec un message (R-1630) ;
    codec du protocole (entiers big-endian, varints canoniques, UTF-8
    strict) et fragmentation ordonnee en trames de 32 000 octets au plus,
    toute entree validee et bornee avant d'etre crue (R-1650, R-1651,
    R-1691) ;
    chaque client compile ses modeles chez lui, depuis ses resource packs
    (`assets/<ns>/axion/models`) puis depuis le `data/` de ses mods, avec
    son propre cache (`<gameDir>/axion/client-cache`) ; le rendu dessine
    ce que le client a compile, et un modele absent donne la boite de
    repli et un avertissement, une fois (R-1640, T-421) ;
    ABI 6 : l'empreinte deterministe de 5.12bis et une compression zstd des
    charges utiles reseau par le tampon NET_OUT, a decompression bornee avant
    toute allocation (R-1691) ;
    messages du handshake et du registre : le serveur annonce sa
    configuration de simulation, ses empreintes et son empreinte
    deterministe ; le client repond par la sienne, et le mode de
    replication de la deformation se negocie par connexion (T-820c) ; le
    registre (materiaux, groupes de collision, definitions) part compresse,
    et le client refuse celui dont les empreintes ne sont pas celles
    annoncees (T-420, T-422) ;
    chaque connexion recoit le handshake, et une connexion distante le
    registre du serveur : materiaux et groupes tels que lus, definitions
    acceptees ; le client le relit par les lecteurs du serveur, l'acquitte,
    et le serveur le renvoie en jeu s'il ne correspond plus ou apres un
    /reload qui le change ; le mode de replication se journalise a l'entree
    du joueur avec sa cause, et /axion status compte les connexions par
    mode (5.12bis) ; net.interpolation_delay_ms prend la borne de son champ
    u16 (0..65535) ;
    snapshots d'etat sur axion:main (21.5) : position au 1/1024 de bloc,
    rotation smallest three, vitesses et emprise quantifiees, en delta sur
    une base acquittee qu'ils nomment ; frequence par assembly (une
    endormie inchangee n'envoie rien), plafond de debit par joueur qui
    retarde et compte sans jamais omettre ; le suivi de position de
    Minecraft est tu, et l'apparition porte orientation et emprise : les
    donnees synchronisees du pont provisoire sont retirees (ADR-150 D2, D6) ;
    interpolation de 21.7 chez le client : Hermite, slerp au plus court,
    rendu net.interpolation_delay_ms derriere le temps du serveur estime
    (qui glisse plutot que de sauter), extrapolation bornee puis figement,
    correction douce ou teleportation ; les pauses d'un monde solo ne
    comptent pas ; le lissage en trois pas est retire (ADR-150 D7) ;
    harnais de joueurs simules dans le serveur de GameTests (ADR-150 D8) :
    vrais joueurs sur des connexions Netty embarquees, vrai decodeur et
    vraie interpolation ; T-410, T-411, T-418, T-422, T-423, T-424 en
    GameTest, T-425 en campagne (AXION_CAMPAGNE=t425) ; metriques reseau
    (R-500) et budget de debit par joueur (R-1850) ; limitation des trames
    du client, abus soutenu deconnecte (R-1690) ; overlay de debug network ;
  - joints (C-34, C-31, ADR-151) : une assembly porte plusieurs
    corps, un par node racine que sa definition declare (`bodies[]`), crees
    tous ou aucun ; ses corps ne se touchent pas entre eux (10.4) ; sommeil,
    garde-fous et gestion d'activite par assembly entiere, plafond de corps
    actifs compte en corps (R-613) ; ABI 7 : `CREATE_ASSEMBLY` porte les
    corps et la section NODE, `BodyState` le node de son corps ; l'entite
    suit le corps racine, son emprise couvre tous ses corps ; R-120 s'etend
    aux ancetres d'un node a collider ;
    joints natifs au banc de physique : sept types, moteur, friction
    interne, rupture en force, en couple et en energie, `JOINT_BROKEN` ;
    Rapier 0.35.3 vendorise et corrige (ADR-152) : moteur et friction
    resolus avec les axes bloques, effort de chaque joint publie ;
    `CREATE_ASSEMBLY` porte les joints de la definition et leurs courbes de
    grippage, juges par le natif ; le `b_node` d'un joint cree son corps ;
    `modules.joints = false` les ignore, avec un avertissement ; metrique
    `axion.sim.last_step_joints_ns`, citee par le journal des ticks lents ;
    grippage d'un joint (D6) : sa courbe resserre sa plage vers sa position
    et mene sa friction vers celle du grippage, `JOINT_JAMMED` a l'entree et a
    la sortie, un desalignement nul rend ses reglages d'origine au bit pres ;
    commandes `JAM_JOINT` et `BREAK_JOINT` par la frontiere, et l'etat de
    chaque joint (rompu, grippe, fraction de plage, force, couple) dans
    `SIM_OUT`, lu par Java ;
    descripteur d'etats 2 et protocole `AXION-2` : les snapshots portent les
    corps secondaires en poses relatives au corps racine et les bits rompu et
    grippe de chaque joint ; un client `AXION-1` est refuse a la connexion ;
    le client interpole les poses des corps secondaires avec celle de la
    racine, et rattache chaque node a son corps comme le natif ;
    chaque corps se dessine a sa pose, dans les deux backends ;
    overlays de debug `joints` et `limits`, a la couleur de l'etat du joint ;
    la racine fixe d'une assembly a plusieurs corps est rapportee dans `SIM_OUT`,
    et l'emprise de l'entite suit tous ses corps ;
    contenu d'essai des joints genere par `tools/assets/joints_essai.py` (porte,
    pendule, chaine, grille) et ses GameTests T-330, T-331, T-333 et T-334 ;
    S-05 au banc de physique : 500 joints en chaines et en grilles, aucune
    valeur non finie, deux executions identiques, temps du pas affiche ;
    corps et joints documentes pour les createurs de contenu (PHYSICS.md) ;
  - persistance (C-52, ADR-153), en cours : schema NBT 3, qui garde la
    position, les vitesses et le sommeil, chaque corps secondaire en
    position monde et l'etat de chaque joint ; migration explicite du
    schema 2 ; un schema posterieur reste inerte et intact ;
    ABI 8 : `CREATE_ASSEMBLY` rend l'etat sauvegarde (pose et vitesses de
    chaque corps, joints rompus ou grippes, sans evenement) et fait naitre
    endormie une assembly chargee, ses vitesses gelees jusqu'a son reveil ;
    drapeau `SUSPENDED` de `BodyState` ; correctif P4 de Rapier vendorise ;
    les creations d'assemblies avancent en file sous
    `persistence.max_load_ns_per_tick` (R-1730), d'une au moins par tick ;
    `CustomData` (T-432) : chaque mod garde ses octets sous son espace de
    noms dans `axion:custom`, table CBOR plafonnee par
    `persistence.max_custom_bytes` ; une table illisible reste intacte ;
    journal lateral (22.5.2) : chaque sauvegarde d'une assembly part, hors du
    thread autoritatif, dans `<gameDir>/axion/world/<worldId>/`, sous budget ;
    une assembly perdue par vanilla est restauree a sa position, endormie,
    une seule fois, et listee dans `restaurations.log` ; le journal d'un
    autre monde de meme chemin et de meme graine est mis de cote ;
    chaque passage des GameTests audite ses ecritures (T-437, R-1711) : JFR
    pour le Java, releve du dossier de jeu pour le reste, natif compris ;
    campagne T-435/T-713b sur un serveur Forge de production : des assemblies
    perdues par Minecraft sans AXION sont restaurees a l'identique ;
    un modele absent chez le client (T-713f) : boite de repli, client
    connecte, simulation et persistance intactes, au banc de rendu ;
    format persistant publie dans `docs/schema/persistence-3.md` (NBT 3,
    journal lateral a l'octet pres), confronte au code par les tests ;
  - culling, LOD et instancing (C-64, C-65, ADR-154) : ABI 9, cycle de rendu
    IF-05 (`axion_render_prepare`, `axion_render_release`) dans un contexte
    natif hors du verrou de session, que le pas physique ne bloque jamais ;
    tampon `RENDER_IN` des candidats d'une frame ; culling de distance et de
    frustum natif (`ax-render-prep`), par lots sur les workers ;
    le client ne dessine que les assemblies retenues ; une assembly aux corps
    articules hors de leur repos, ou marquee `noCulling`, l'est toujours ;
    niveaux de detail : le natif choisit le niveau de chaque assembly (taille
    apparente, hysteresis de 10 %, `render.lod_bias`) et le mesh de chaque
    dessin, que le client dessine ; `RENDER_OUT` passe au schema 2 ;
    plafond `budgets.max_visible_instances` par frame : la frame descend d'un
    niveau, les plus lointaines sont ecartees ; a l'echeance, chaque assembly
    non examinee reprend sa decision de la frame d'avant ;
    instancing (C-65) : le backend natif trie ses opaques par cle et dessine
    d'un seul appel chaque serie d'au moins `render.instancing_threshold`
    meshes identiques ;
    chemin indirect (GL 4.3, `render.indirect`) : les series au meme etat
    partent d'un seul `glMultiDrawElementsIndirect`, image identique ;
    overlays `lod` et `culling` (`/axion debug lod on`, `culling`) ;
    les triangles de `budgets.max_triangles_frame` sont ceux des dessins de la
    frame, au niveau choisi, et non plus toute la geometrie d'un asset ;
    budget GPU : le palier LOD force (R-750) decale le niveau de detail et
    retire les mips les plus fins des textures d'AXION, rechargees en plus petit ;
    banc de rendu : jamais en pause, la pause au focus perdu coupee avant le
    chargement du monde et tout ecran de pause referme ;
  - animation (C-37, ADR-155), en cours : DM-10 (`BoneDesc`, `AnimationDesc`,
    `TrackDesc`) et sections A3D `SKEL` et `ANIM`, `COMPILER_VERSION` 15 ;
    l'import glTF fusionne les skins en un squelette par node, traduit les
    indices d'os des sommets dans ce squelette et importe les clips (temps et
    valeurs de la source, `STEP`, `LINEAR`, `CUBIC_SPLINE`), les nodes animes
    marques `ANIMATED`, un clip annote `axion.loop` bouclant ; des
    `JOINTS_0` sans skin donnent un mesh rigide et un avertissement, une piste
    de morphing est ignoree avec un avertissement ;
    la validation juge le squelette et les clips (nodes vises, temps
    croissants, valeurs finies, rotations unitaires, duree), et rend `E-3060`
    au-dela de 128 os ou de 256 pistes par animation (R-200) ;
    `ax-anim` : clips echantillonnes a curseur, conformes a glTF (`STEP`,
    `LINEAR` par slerp au plus court chemin, `CUBIC_SPLINE`), sans fonction
    transcendante, pour une pose identique d'une plateforme a l'autre ;
    quatre couches (`BASE`, deux additives, `OVERRIDE`), masque de nodes,
    blending en TRS, crossfade sans saut, vitesse et boucle ; au plus 256
    pistes actives par instance (R-200) ;
    ABI 10 : `axion_render_animate` remet au rendu des commandes d'animation
    horodatees en ticks du serveur ; le natif lit `ANIM` au chargement, garde
    un graphe de scene vivant par assembly animee et depose dans
    `RENDER_OUT` (schema 3) la matrice de chacun de ses dessins, que le
    client substitue a celle du repos ; `RENDER_IN` (schema 2) porte le tick
    de rendu ;
    cote serveur, `CREATE_ASSEMBLY` porte la section `ANIM` (drapeau
    `ANIMATED`) et `ANIMATE_ASSEMBLY` (opcode 16) joue un clip au tick
    soumis ; seules les assemblies dont un collider depend d'un node anime
    sont echantillonnees (R-1430), a l'etape 2, leurs colliders reposes dans
    leurs corps ;
    `AnimationControl` rempli (`clips`, `play`, `stop`, `setSpeed`,
    `playing`), interne en M4 : thread autoritatif verifie (R-1755), refus
    d'un clip inconnu ou d'une couche hors de 0..3, R-200 reproduit comme au
    natif ; descripteur d'etats v3 : la derniere commande de chaque couche,
    envoyee quand elle change, sans attendre l'echeance d'une assembly
    endormie ; le serveur et le client poussent a leur natif les memes
    commandes, le client a l'instant ou le tick de rendu les atteint, et
    oublie une assembly non vue depuis 64 frames ; une assembly animee est
    retenue `NO_CULL` ; `AnimCommand` porte le temps de clip (rejeu d'un clip
    en cours) ;
    skinning (C-66), en cours : le natif lit le squelette (`SKEL`) et calcule
    la palette d'os de chaque instance skinnee (T-540) ; `RENDER_OUT` schema 4
    la porte apres les matrices des dessins ; `render.max_skinned_instances`
    la reserve aux instances les plus proches, les autres au repos, metriques
    `axion.render.skinned` et `axion.render.skinned_capped` (R-791) ;
    le backend natif skinne sur le GPU (variante `SKINNED`, quatre os par
    sommet) : la table des palettes passe de `RENDER_OUT` au TBO sans copie
    Java, avec un repli UBO pagine ; les variantes de shader valent aussi
    pour les sommets, et l'emission a les siennes ;
    le backend vanilla skinne sur le CPU, a l'emission des sommets (R-742) :
    le culling y lit les palettes de `RENDER_OUT`, chaque mesh skinne une fois
    par frame et par instance ; `render.vanilla_max_skinned_vertices` les
    reserve aux instances les plus proches, les autres au repos, metriques
    `axion.render.vanilla_skinned_vertices` et
    `axion.render.vanilla_skinned_capped` (T-493) ;
    overlays `bones`, `nodes` et `pivots` (ABI 11) : `axion_render_debug`
    depose dans le nouveau tampon `RENDER_DEBUG`, au pool du contexte de
    rendu et au schema 2 de `DEBUG`, la pose que la derniere frame a donnee
    a chaque instance animee, en repere d'origine relatif a sa camera ; Java
    les demande a chaque frame apres le culling, sans le verrou de session,
    et les dessine a travers la peau ; l'os parent est celui de `SKEL`,
    verifie au chargement ;
    pas du client (R-662, T-392) : la preparation du rendu journalise les
    etapes qu'elle execute, l'animation (2) puis le graphe (14), et rien
    d'autre ; chaque graphe propage se mesure dans `axion.scene.propagate_ns`,
    au registre de la session partage sans son verrou ;
    l'evaluation des poses suit l'echeance de la frame (R-300, T-368) : dans
    l'ordre des `id`, a partir du suivant du dernier evalue, au moins une par
    frame ; au-dela, chaque instance garde sa derniere pose, la frame se dit
    degradee et les reports se comptent ; une instance est au repos des sa
    creation ; T-367 verifie la palette de 128 os ;
  - definitions compilees par le natif (C-27, etapes 4 et 5, ADR-156), en
    cours : format `DEFN` (la definition validee par Java, ses noms d'asset
    en empreintes) ; la compilation resout les noms de node, de clip et d'os
    contre l'asset, forme les corps et marque les colliders, et refuse la
    definition seule, la reference fautive designee : nom introuvable
    (`E-7001`, R-580), plus de 64 corps (`E-3050`, R-190), racine de corps
    sous un node anime (`E-7002`, R-931) ; ABI 12 : `axion_definition_compile`
    et `axion_definition_remove` tiennent le registre de la session, et
    `axion_asset_load` charge `PHYS`, `SKEL` et `ANIM` pour une definition ;
    Java ecrit le `DEFN` de chaque definition acceptee et la compile des que
    son asset l'est, dans la pompe d'assets du tick et a la barriere du
    serveur dedie ; un refus la retire des definitions en vigueur et se
    journalise avec le chemin et le nom fautifs ; un asset indisponible la
    desactive (`E-3001`) ;
- M3 (Definition of Done prononcee le 2026-10-17, ADR-146) — physique et premier rendu :
  - `ax-physics` (C-31, rapier3d) : formes dynamiques (§10.3), groupes de
    collision par nom avec tuiles du monde dans `world` (R-980, ADR-132),
    sommeil, rayon de simulation et plafond de corps actifs, CCD declaree ou
    automatique au-dela de |v|.dt > 0,5 x plus petite dimension, forces
    environnementales (trainee, portance, flottabilite, R-1000), evenements de
    sommeil, de contact, d'impulsion et de capteur, garde-fous R-180/R-181 et
    gouverneur de degradation (R-1880) ;
  - cycle de simulation IF-03 par la frontiere (submit, collect, SIM_OUT,
    EVENTS), ABI 3 avec la description DM-08 du corps jointe a
    CREATE_ASSEMBLY (ADR-130) ;
  - collision du monde (C-38), requetes spatiales (C-39), ordonnanceur du tick
    (C-40), entite d'assembly et commandes /axion spawn et remove (C-50),
    proxies des entites vanilla et effets de collision sur elles (ADR-123) ;
  - rendu : backend natif OpenGL 3.3 (C-60) avec variantes de shaders a la
    demande et cache binaire (T-904, T-905), backend vanilla (C-61) impose
    sous un shaderpack en usage (ADR-129), arenes GPU et budget LRU (C-62),
    textures et materiaux (C-26, ADR-122), overlay `colliders` (C-67, ADR-121) ;
  - acceptance : GameTests de chute libre, d'empilement et d'absence de
    traversee sur un monde fige (ADR-124), banc de rendu automatise sous
    vanilla, natif et shaderpack (ADR-126) ;
  - ordre du pas de simulation journalise et verifie contre R-660 a chaque tick
    en debug (T-390), duree des etapes 1 et 15 exposee (T-391, ADR-144) ;
  - budget GPU tenu par paliers journalises avec leur cause, descente
    immediate et remontee avec hysteresis (R-750, T-484), jauge
    `axion.render.gpu_degradation_level` ; `/axion metrics export client` pour
    un client relie a un serveur distant (ADR-144) ;
  - banc de rendu : transparence ordonnee (T-476), aucune texture d'AXION
    laissee sur le GPU par une bascule de backend (T-481), ressources
    reconstruites par un vrai changement de resource pack (T-483) ;
  - requetes spatiales lancees de plusieurs threads a la fois : le monde se
    partage (`Sync`) et rend ce qu'il rend en serie (R-650, T-384) ;
  - metriques de R-500 des tuiles du monde (C-38, `axion.world.*`) : tuiles
    construites et liberees, replis en champ de hauteurs (R-641) et sections
    non chargees (R-640), file, tuiles tenues, duree de construction par tick ;
  - un `/reload` ou un `/axion assets reload` atteint les assemblies qui
    apparaissent ensuite : la boucle de l'entite lisait les registres du
    demarrage du serveur ;
  - temps GPU des passes opaque et translucide du backend natif, par
    horodatages GPU lus sans attendre le GPU (`axion.render.gpu_opaque_ns`,
    `axion.render.gpu_translucent_ns`, ADR-146 §2) ;
  - `collision.resolution` prend effet (ADR-147) : le nombre de voxels de la
    grille de la decomposition convexe, 100 000 par defaut, de 10 000 a
    1 000 000, choisis sur mesure ; `COMPILER_VERSION` 14 ;
  - six overlays de debug de plus (C-67, amendement A1 d'ADR-121) : `aabb`,
    `bodies`, `contacts`, `normals`, `world_tiles`, `center_of_mass`, par
    `/axion debug <overlay> on|off` ; charge `DEBUG` au schema 2, une plage par
    overlay et repere ;
  - evenements physiques au-dela du plafond `physics.max_events_per_tick`
    (R-1011) : un evenement se fond dans le premier de meme identite deja au
    lot, qui garde l'impulsion la plus forte, au lieu d'etre jete ; celui qui
    n'y trouve pas son identite est perdu ; l'un et l'autre sont comptes
    (`axion.sim.events_aggregated`, `axion.sim.events_dropped`) ; une impulsion
    de contact par paire et par tick, la plus forte des sous-pas (ADR-146) ;
  - les avertissements d'une compilation d'asset (R-530, R-912, colliders de
    C-32...) atteignent le journal du jeu, une fois par compilation, et un
    refus y dit son motif, pas seulement son code ; les refus et avertissements
    d'un rechargement aussi, que seul `/axion status` montrait (ADR-148,
    `axion_asset_diagnostics` ajoutee a IF-06, ABI 4) ; metrique
    `axion.asset.warnings` ;
  - materiau physique des parts d'assembly jusqu'au natif, second temps de
    DM-07 (ADR-149) : table des materiaux de la session (SET_PHYSICS_MATERIALS,
    index stables, un rechargement atteint les corps et tuiles poses), index
    de la part sur chaque collider, index du materiau dominant sur chaque tuile
    (ABI 5, schema des commandes 2) ; modes de combinaison du solveur, le plus
    fort l'emporte ; materiau du collider dans les evenements ; frottement de
    roulement qui freine sans jamais inverser ; ballon de test modele dans
    Blender, qui rebondit la ou l'acier generique ne rebondit pas ;
  - invariants verifies mecaniquement : T-006 (INV-01), T-011 (INV-03),
    T-012 (INV-04), T-015 (INV-07), T-019 (INV-12) ;
  - un collider `convex` ne garde que les sommets de son enveloppe : ni
    doublon d'un export a normales plates, ni point interieur (R-161) ;
    `COMPILER_VERSION` 11 ;
  - `auto_capsule` sur un mesh trapu rend la sphere de son rayon : la capsule de
    segment nul qu'il produisait faisait refuser l'asset par la validation ;
    `COMPILER_VERSION` 12 ;
  - decomposition convexe aux bornes de R-551 et R-161 (ADR-108, tranche D) :
    une enveloppe de plus de 64 sommets est reduite au lieu d'etre ecartee - une
    sphere en auto_convex n'avait aucun collider -, une enveloppe globale de plus
    de 256 points reduite au lieu d'etre refusee, par un echantillonnage
    deterministe ; la duree d'une decomposition est mesuree et avertie au-dela
    de 5 s, sans effet sur le resultat ; l'asset entier prend auto_capsule,
    convex et auto_convex dans son repere ; `COMPILER_VERSION` 13 ;
  - materiaux physiques data-driven, premier temps de DM-07 (ADR-145) : registre
    `axion:physics_material` (`data/<ns>/axion/physics_materials`), heritage par
    `parent` champ par champ, acier generique du moteur pour ce qu'aucun ancetre
    ne declare (R-1032), unites et plages de DM-07 jugees (T-840b), relation de
    Tabor (R-1038) ; bibliotheque de dix-huit materiaux, grandeurs physiques
    sourcees (MATERIALS.md) ; mappage bloc -> materiau au format du
    paragraphe 11.4 (`data/<ns>/axion/block_materials`), fusion par identifiant,
    priorite des etiquettes par ordre de declaration (T-841), qui remplace la
    ressource fixe des tuiles ; une definition qui nomme un materiau non declare
    avertit (R-1032) ;
  - groupes de collision tiers declares par les packs
    (`data/<ns>/axion/collision_groups`, registre `axion:collision_group`,
    ADR-132 A1) : un fichier, un groupe et son masque par defaut, bits 8 a 31
    dans l'ordre des identifiants, 24 au plus, chaque refus nomme ; le schema 1
    publie admet un identifiant `<ns>:<chemin>` dans `collision_group` et
    `collides_with`, et une definition qui nomme un groupe inconnu est refusee
    avec son chemin.
- M2 (Definition of Done prononcee le 2026-10-16, ADR-137) — graphe de scene, cache,
  optimizer, entite, API :
  - optimizer d'assets (C-23) : fusion des sommets, normales et tangentes
    MikkTSpace, cache de sommets, LOD en section `LODM`, boites englobantes,
    decomposition convexe par node (ADR-108) ; sections compressees par zstd
    au niveau 9 (R-552) ;
  - cache des assets compiles (C-25), cle a quatre termes, plafond tenu sur
    disque (R-561), metriques `axion.asset.cache.*` (R-500), desactivable en
    mode developpeur (`-Daxion.dev.asset_cache=false`, 31.3) ; graphe de scene
    `ax-scene` (C-30) ;
  - metriques de R-500 : la chaine d'assets par etape (`axion.asset.*`), les
    definitions (`axion.definition.*`) et l'entite (`axion.entity.*`) ;
  - definitions data-driven (C-27) : JSON strict, schema 1 publie, refus
    individuel nomme ; definitions de demonstration derriere `content.examples`
    (amendement A2 de l'annexe A.3) ;
  - les cinq exemples de R-1790 (`crate`, `buggy`, `flag`, `barrier`,
    `winch_rope`) : modeles faits dans Blender, decoupes et annotes pour les
    systemes a venir (parts, colliders, roues, siege, sockets, ancrages de
    tissu), et leurs definitions au schema 1 ; T-630..T-634 (ADR-134),
    `validateJar` exige les cinq, seules ;
  - API publique `axion-api` (C-70) : surface du paragraphe 23.2 et ses 18
    evenements, sans fournisseur enregistre a ce stade ;
  - harnais de benchmarks `ax-bench` (C-72), job CI `bench-quick` compare au
    dernier resultat de la meme machine (R-2250, non bloquant le temps d'en
    mesurer le bruit, ADR-142) ; CLI `axion-cli` (C-74) :
    compile, inspect, diff, validate, lod et bench-asset, et options de
    compilation `.axion.json` lues par le meme code que le jeu (ADR-135).
  - compilation en jeu identique a celle de la CLI (R-830) : plafond
    `assets.max_source_bytes` applique, `source_hash` commun, fichiers voisins
    (`.mtl`, buffers glTF externes) demandes puis fournis par la frontiere,
    ABI 4 (ADR-139) ; une compilation abandonnee par Java est oubliee par le
    natif, `axion_asset_cancel` (ADR-140) ;
  - allocations de meshoptimizer et de zstd comptees par l'allocateur du
    moteur (INV-08, ADR-138).
- M1 (Definition of Done prononcee le 2026-10-04) — assets, noyau
  deterministe, jobs :
  - `ax-jobs` (C-12) : pool dedie, jobs types annulables a echeance ;
    `ax-telemetry` (C-15) : metriques, budgets et export JSON ;
  - `ax-det` (C-16) : noyau deterministe, 10 000 vecteurs d'or rejoues sur les
    quatre plateformes de la CI (R-516) ;
  - chaine d'assets : orchestrateur (C-20), importeurs glTF, GLB, OBJ et STL
    (C-21), validateur (C-22), conteneur A3D (C-24) ;
  - commandes disponibles (C-71) ;
  - fuzzing de la chaine d'assets sur quatre cibles (R-903), campagne nocturne
    d'une heure par cible ; integration continue sur la matrice de plateformes.
- M0.10 — acceptance sur serveur dedie : chargement, bibliotheque native
  verifiee et chargee, /axion status, arret propre a bilan nul, et mode
  DISABLED laissant le serveur jouable. Zero erreur au journal.
- M0.9 — bilan d'allocations a l'arret (R-322) : un tampon jamais relache est
  signale par E-2003, la session se fermant quand meme. Ajout de T-014, qui
  verifie qu'aucun systeme ne reference RUSTFORGE-X hors de C-76 (INV-06).
- M0.8 — chaine de build native (34.1) : codegen verifie, buildNatives produit
  la bibliotheque et son empreinte, packageNatives la place dans les ressources,
  validateJar controle l'artefact et refuse un JAR partial a la publication.
  Build reproductible verifie (R-2341, R-2342).
- M0.7 — diagnostics et commande /axion status (C-05, C-71) : etat du runtime,
  cause d'une desactivation, cout FFI mesure et hooks desactives. Deux
  verifications d'architecture s'ajoutent : aucune connexion reseau sortante
  (T-022, R-440) et tout code d'erreur documente en ANNEXE A.1 (T-023, R-443).
- M0.6 — integration Forge (C-01) : adaptateur de plateforme, cycle de vie
  independant de Forge, garde de hook qui absorbe tout et se desactive apres
  cinq echecs consecutifs. T-020 verifie mecaniquement que seul
  dev.axion.forge importe net.minecraftforge (R-400, R-401, E-1010).
- M0.5 — sequence de demarrage (C-02) : configuration, chargement du natif,
  handshake ABI, calibration FFI mesuree et acquisition des tampons. Tout echec
  conduit a DISABLED avec sa cause, sans exception ni jeu injouable (R-410).
- M0.4 — frontiere Java/Rust operationnelle (C-14) : ABI versionnee, contexte
  opaque, tampons de transfert a generations, pont JNI par RegisterNatives, et
  encodeur CBOR cote Java. Un test charge la bibliotheque reelle et exerce le
  cycle complet (IF-01, IF-02, R-260..R-265, R-310..R-313).
- M0.3 — chargeur de bibliotheque native (C-03) : detection des cinq
  plateformes supportees, empreinte SHA-256 obligatoire, chemin versionne par
  empreinte, extraction atomique, repli sur le repertoire temporaire et echec
  propre en mode DISABLED (R-420, R-421).
- M0.2 — configuration data-driven de bout en bout (C-04) :
  - `ax-model` : source unique des 160 options des trois fichiers TOML, avec
    defaut, domaine et description ;
  - `CONFIGURATION.md`, les fichiers TOML de reference et la classe Java
    `ConfigSchema` en sont **generes** (R-430) ;
  - un test compare le registre a l'ANNEXE A.3 du cahier des charges (R-2400),
    un autre verifie la parite du code Java genere (T-005) ;
  - cote Java, `ConfigLoader` empile defauts, fichier et surcharges
    `-Daxion.*`, en validant chaque valeur : une entree refusee conserve la
    precedente et devient un diagnostic, jamais un echec de demarrage.
- M0.1 — quatre premiers crates natifs :
  - `ax-math` (C-11) : conventions du repere et origine flottante (R-460..R-462) ;
  - `ax-mem` (C-13) : quatre classes d'arene, comptage des allocations et
    allocateur de pages de 1 KiB a liste libre (R-480..R-482) ;
  - `ax-core` (C-10) : table de handles a generations et unicite du contexte
    natif (R-450, R-311) ;
  - `ax-ffi` (C-14) : bibliotheque dynamique `axion_native`.
- Arborescence du depot conforme a la PARTIE 33 : build Gradle multi-projet
  (`:axion-api`, `:axion-mod`) et workspace Cargo.
- Index de navigation du cahier des charges (`docs/spec/`), genere par
  `tools/spec/spec_index.py`.
- Contrat de l'agent de developpement (`docs/AGENT.md`).

### Modifie

- Jalons (ADR-221) : l'Espace passe en M13 et la Release 1.0.0 en M14, après tout le reste.
- Versions depuis le 11 novembre 2026 : ABI 20 vers 51, protocole 5 vers `AXION-23`, schéma de definition 2 vers 11,
  schéma NBT 3 vers 6, `COMPILER_VERSION` 15 vers 16.
- Jalons (ADR-172, ADR-196) : M5b reçoit les véhicules qui manquaient, M12 devient Optimisation, la Release 1.0.0
  passe en M13 et l'espace en M14.
- Le buggy d'exemple a son avant en `-z`, comme le veut le repere des
  vehicules (§6.5) ; l'axe de la charniere de son capot suit.
- `AxionApi.get()` a son fournisseur (ADR-162 D1) : la facade ne porte plus que
  la version et le service des assemblies (creer, retrouver, lire, retirer),
  reellement implementes ; les services, vues et evenements pas encore livres
  quittent la surface jusqu'a leur jalon.
- Le contenu passe par l'API (ADR-162, tranche 1) : un mod envoie a AXION un
  `ContentProvider` par les messages entre mods de Forge et enregistre un
  dossier de son JAR ; espace de noms = modId, doublons refuses en nommant les
  deux sources, remplacement explicite. AXION ne lit plus de datapack pour son
  contenu ; ses exemples sont sous `axion/` a la racine du JAR, enregistres
  comme ceux d'un addon. Les resource packs gardent l'apparence des modeles.
- L'API publique est decoupee en paquets (ADR-162) : `dev.axion.api` garde la
  facade, `assembly`, `content`, `event`, `damage`, `physics`, `attachment` et
  `vehicle` recoivent leurs types.
- Le passager d'une assembly est pose a son siege a chaque image : il ne
  recule plus quand le vehicule accelere, et le regard du joueur assis tourne
  avec le vehicule (ADR-158 D3 precise par ADR-159).
- Rendu (C-64, ADR-157, tranche 2) : une assembly a plusieurs corps n'est
  plus retenue sans test au culling. Java unit l'emprise de chaque corps, a
  sa pose, et la donne au candidat, qui passe a 64 octets (drapeau `BOUNDS`) ;
  ABI 13, `RENDER_IN` au schema 3.
- Rendu (C-64, ADR-157, tranche 1) : une assembly qui joue un seul clip
  n'est plus retenue sans test au culling. Le natif calcule, au chargement
  d'un asset anime, la sphere que balaient ses clips, et le culling la teste
  a la place de la sphere de repos. Plusieurs couches, un fondu ou un poids
  partiel gardent l'assembly retenue sans test.
- Assets (C-24, ADR-156, tranche 5) : `axion_asset_warnings` rend les tables
  `LODM` et `ANIM` qu'un asset a refusees sans etre refuse lui-meme ; le
  client les ecrit au journal au chargement pour le rendu, le serveur a la
  compilation des definitions, en nommant l'asset, une fois.
- Definitions (C-27, ADR-156, tranche 4) : `CREATE_ASSEMBLY` nomme la
  definition compilee par son empreinte, suivie au plus de l'etat restaure ;
  le schema du flux de commandes passe a 4. Le serveur Java ne lit plus les
  sections `NODE`, `PHYS` ni `ANIM` des assets : le resume de la compilation
  lui donne le node racine, les joints et les clips (nom et nombre de pistes).
- Identite du mod alignee sur le cahier des charges : `mod_id` `axion`,
  paquet Java `dev.axion`, licence Apache-2.0.

### Supprime

- Contenu d'exemple du MDK Forge (bloc, objet et onglet creatif de
  demonstration), etranger au moteur et contraire a l'interdiction 3.3.

### Corrige

- Un véhicule ne s'arrête plus contre un mur invisible à une frontière de chunk : une section de collision posée pleine
  faute de chunk (R-640) est rebâtie dès que le chunk répond, et non plus au seul `ChunkEvent.Load` qu'un chunk resté en
  mémoire ne publie pas à nouveau (ADR-125, précision du 2026-12-17).
- Poids d'un joueur porté (R-717, ADR-178, amendement A107) : debout sur une assembly, un joueur ne pesait rien quand la
  place que le serveur retient de lui flottait de plus d'un centimètre au-dessus du corps (une place jugée sur une pose en
  retard), ni sur un corps qui penche de quelques centièmes de radian (son proxy était une capsule, sa collision une
  boîte). Le proxy d'une entité portée a désormais la forme de sa boîte, et sa place est posée sur le corps qui la porte, à
  la pose du tick. Un joueur abaisse ainsi un bras articulé (il ne l'abaissait que de 7·10⁻⁴ rad), et un châssis
  s'enfonce de son poids entier (1,42 cm au lieu de 1,18 sur le véhicule de test). Reste ouvert : sous un joueur simulé,
  le bras d'essai oscille sans se poser.
- Un corps penché sous un joueur se pose (R-717, ADR-178, amendement A108) : le proxy d'une entité portée allait à la
  vitesse de ses pieds, alors que sa boîte, droite, s'appuie sur un corps penché par son coin d'amont, qu'un corps qui tourne
  fait descendre moins vite. Le joueur frappait le corps qui s'abaissait et le quittait quand il remontait : le bras d'essai
  oscillait entre l'horizontale et −0,38 rad sans se poser. Le proxy va désormais à la vitesse de son point d'appui, au
  serveur comme dans le monde prédit ; le bras se pose sous le joueur, simulé comme sous un vrai client (−0,205 rad).
- Plafond par dimension (R-2132, ADR-206, amendement A105) : `limits.max_assemblies_per_dimension` n'était vérifié
  que par l'objet des véhicules ; `/axion spawn` (passagers de son NBT compris) et `AssemblyService.spawn` le
  dépassaient. Les trois voies refusent désormais, en nommant la limite, sans rien créer ; l'API lève
  `IllegalStateException`. `/summon` de Minecraft n'est pas borné.
- Un contrôleur qui lisait des sources `body.*` ou `joint.*` était désactivé pour son coût : chaque lecture reconstruisait
  les corps et les joints, et la trame des sources était comptée à son budget. Elle se construit une fois, et compte au
  moteur (ADR-204, tranche 4).

- Sol (C-38, ADR-202, R-645, R-615) : à la jointure de deux tuiles, un corps pouvait recevoir un contact de côté
  fantôme, selon l'ordre d'arrivée des tronçons ; un événement ne lit plus que les points que le solveur a vus.
- Sol (C-38, ADR-197, R-644) : un corps créé pendant une longue file de tuiles naissait avant son sol et le
  traversait ; un tronçon caché puis rendu garde l'état de ses assemblies.
- Contacts (C-31, R-614, R-615) : chocs, roulement et overlay lisent les variétés du solveur ; l'impulsion d'un
  événement est celle de la paire, et une entité reçoit celles de tous les sous-pas : un véhicule pousse ce qu'il
  heurte.
- Corps recréés ou suspendus (ADR-153, ADR-198, R-1890) : un moteur qui tournait tourne encore, une impulsion
  s'ajoute à la vitesse mise de côté, un véhicule réveillé garde son élan, un capteur garde ce qu'il tenait.
- Véhicules : l'anti-roulis d'un essieu agit enfin dans le pas (R-1061) ; un passager non joueur tourne avec le
  véhicule ; un centre de masse déclaré n'empêche plus `physics.mass` d'atteindre le corps (R-622).
- Monde (ADR-117) : une tuile relue à l'identique n'est plus renvoyée au natif ; une horloge de redstone ne réveille
  plus sa section.
- Budgets (ADR-192 D9, R-1850) : à 0, `budgets.sim_ns_per_tick`, `budgets.render_prep_ns` et
  `budgets.asset_ns_per_tick` veulent dire sans limite, et non une échéance immédiate.
- Dépendances (R-2290, R-2301) : serde 1.0.230, la 1.0.229 ayant été retirée de crates.io ; serde_json 1.0.157 contre
  RUSTSEC-2026-0649 et 0650.
- Import glTF (C-21, R-903) : un accesseur au `count` demesure faisait
  paniquer `gltf` 1.4.1, qui calcule son etendue sans arithmetique verifiee ;
  trouve par la campagne de fuzzing du 2026-10-31. L'etendue de chaque
  accesseur, et des deux parties d'un accesseur « sparse », est desormais
  verifiee dans sa `bufferView` avant toute lecture : un fichier qui en sort
  est refuse en nommant l'accesseur, comme glTF l'exige.
- Assets (C-25, C-20) : deux sources aux memes octets sous deux chemins se
  partagent une entree du cache, dont la cle ne tient qu'au contenu, alors
  que l'en-tete A3D porte l'identifiant de l'asset compile ; la seconde
  reprenait l'A3D au nom de la premiere, et le natif le refusait au
  chargement (`E-2002`). Le modele d'un datapack copie du cube du mod n'avait
  donc plus de definition compilee cote serveur depuis la tranche 3
  d'ADR-156. Un A3D repris du cache l'est desormais sous l'identifiant de
  l'entree, en-tete et CRC recrits ; une entree illisible se recompile, et
  le journal le dit.
- Rendu (C-65, R-1493) : la matrice des capacites du backend natif declarait
  l'instancing et le multi-draw indirect "pas encore livres", au journal et
  dans `/axion status`, alors qu'ADR-154 les a livres le 2026-10-28. Elle les
  declare disponibles, avec leur forme : series instanciees au seuil
  `render.instancing_threshold`, indirect sous GL 4.3 et `render.indirect`.
- Hooks (C-01, FM-02) : un echec isole d'un hook ne laissait aucune trace au
  journal, et sa desactivation (`E-1010`) ne s'y ecrivait qu'a l'arret du
  jeu ; un echec du hook `tick` sautait un tick de simulation entier en
  silence. Chaque echec s'ecrit desormais, pile comprise, au plus un par
  minute d'appels du hook, les suivants comptes ; la desactivation s'ecrit
  quand elle survient ; l'historique des incidents est borne, ou il
  grossissait sans fin sous un hook qui echoue un appel sur deux.
- Animation (C-37, ADR-155) : le serveur Java lisait la section `ANIM`, que
  le compilateur compresse, par un lecteur qui refuse les sections
  compressees ; le premier asset anime faisait lever la creation de son
  corps, et le tick de simulation entier etait saute. `ANIM` se decompresse
  desormais par le zstd du natif, et une section illisible ne vaut plus que
  pour son assembly. Un collider anime reveille son corps endormi, sauf
  suspendu par la gestion d'activite : rapier ne le faisait pas, et le
  collider traversait ce qu'il poussait. `Animator::play_at` clot les fondus
  acheves avant de compter les pistes (R-200), qui ne dependent plus des
  evaluations faites entre deux commandes.
- Configuration (C-04) : `persistence.journal_max_bytes` borne a 16 MiB..8 GiB,
  comme au cahier des charges ; le schema acceptait toute valeur positive.
- Dependances (C-24, R-2301) : `zstd-sys` 2.1.2, `zstd` 0.14.3 et `zstd-safe`
  8.2.0, pour RUSTSEC-2026-0391, -0398, -0403 et -0410. libzstd reste en
  1.5.7 : 23 assets de developpement compiles a l'identique, au bit pres.
- Physique (C-31, ADR-153) : une assembly a racine fixe (porte, pendule,
  chaine) n'etait jamais endormie hors de portee des joueurs (R-612) : la
  gestion d'activite ne relevait que les racines dynamiques. Un joint insere
  ne reveille plus ses corps deja eveilles.
- Joints (C-34, ADR-151 D2) : `physics.self_collision` part enfin avec
  l'assembly, que Java envoyait toujours sans collisions internes, et
  `bodies[].mass` fixe la masse de son corps, au lieu d'etre ignore.
- Physique (C-31, ADR-151) : les colliders d'un node sont poses par la
  chaine des transformations de l'asset, echelle comprise. Le natif les
  posait sans la pose de leur node : dans un asset dont un node porteur de
  collider n'est pas a l'origine, les colliders ne se trouvaient pas sous
  les meshes.
- Import glTF (C-21) : une scene sans `nodes`, que glTF 2.0 admet, ne fait
  plus refuser le document. `gltf-json` 1.4.1 exigeait le membre ;
  l'exportateur de Blender en ecrit une pour chaque scene du fichier ou rien
  n'est exporte. Un document que la bibliotheque accepte est lu comme avant.

# AXION ENGINE — plan de travail

Source de vérité : `docs/spec/AXIONENGINE_Cahier_des_Charges_v1.0.md` (8270 lignes,
FINAL / FROZEN). Ne jamais le lire en entier : passer par
[l'index](../docs/spec/INDEX.md) et lire la plage de lignes utile.

Règles de travail : [docs/AGENT.md](../docs/AGENT.md).
Leçons apprises : [tasks/lessons.md](lessons.md) — à relire à chaque session.

---

## État courant

**Jalon M0 : terminé, Definition of Done prononcée le 2026-09-10.**
**Jalon M1 : terminé, Definition of Done prononcée le 2026-10-04** — voir
« Definition of Done de M1 », avant la section M3.
**Jalon M2 : terminé, Definition of Done prononcée par Killian le 2026-10-16** (ADR-137) —
voir « Clôture de M2 », avant la section M3. Ce qui en part est nommé, avec son jalon, dans la
colonne 3 d'ADR-137 et son amendement A1.
**Jalon M3 : terminé, Definition of Done prononcée par Killian le 2026-10-17** (ADR-146) —
voir la section M3. Ce qui en part est nommé, avec son jalon, dans la colonne 3 d'ADR-146 et ses
§1 à §7 ; ce qui nomme M4 est repris dans la section M4.
**Jalon M4 : terminé, Definition of Done prononcée par Killian le 2026-11-05** (ADR-146, « Prononcé de M4 ») —
voir la section M4.
**Jalon M5 : terminé, Definition of Done prononcée par Killian le 2026-12-12** (ADR-160, « Prononcé de M5 ») —
voir la section M5.
**Jalon M5b** (hors roues, avant M6) : **terminé, Definition of Done prononcée par Killian le 2026-12-29** (ADR-227, « Prononcé de M5b »). Historique : ouvert par son audit le 2026-12-12 (audit 8, amendement A87),
séquencé par Killian (A88) ; chantiers 1, 2, 3, 5 et 8 clos, chantier 0 codé, son ADR accepté le 2026-12-24 (ADR-206) ; les
chantiers 6 (eau), 7 (air), 10 (chenilles), 11 (rails), 12 (marcheurs) et les commandes (ADR-223) ont rendu leur lot,
corrigés le 2026-12-25 par ADR-225 (chenille chargée, seuil de téléportation), ADR-212/R-649 (véhicule rapide qui garde son
conducteur), ADR-226 (monde fermé ramassé) et ADR-224 (ménage des `target`) ; chantier 4 (assiette vue) clos (A275) ; dossier de décision de la clôture du jalon : ADR-227 (proposé),
chantier 9 livré avec un reste nommé — voir la section M5b. La recette de M5b est jouée (A370, restes nommés en fin de
section M5b). **Jalon courant : M6, ouvert par son audit le 2026-12-29** ([ADR-231](../docs/decisions/ADR-231.md), A394) ; chantier 0 codé (ADR-232) ; voir la section M6. Le vol à 350 m/s sur terrain neuf reste une limite mesurée de la machine (environ 40 chunks/s générés, 109 requis ; Killian, 2026-12-29), essai conservé tel quel ; la tenue de l'engin connue du client (ABI et protocole) attend sa décision.
Valeurs du jour (2026-12-29, `616d3b7d`) : ABI 79, protocole `AXION-40`, schéma de definition 18, `DEFN` 14, bloc d'état
natif 16, schéma NBT 9, `SIM_OUT` 24.

**CI disponible de nouveau depuis le 2026-10-03** : le dépôt est public, les jobs GitHub
Actions sont gratuits sur les quatre plateformes de la matrice (run 37147205392, vert). En
secours, `python tools/ci/local_ci.py` rejoue les jobs sur la machine hôte.

### Instantané de M0 (historique, conservé tel qu'écrit alors)

Ce qui est en place :

- [x] Arborescence conforme à la PARTIE 33 : `java/axion-api`, `java/axion-mod`,
      `crates/`, `docs/`, `tools/`, `tasks/`.
- [x] Build Gradle multi-projet vert. `./gradlew build` produit
      `java/axion-mod/build/libs/axion-1.0.0-SNAPSHOT.jar`, qui contient
      `dev/axion/**` API comprise, `META-INF/mods.toml` et `axion.mixins.json`.
- [x] `axion-api` publie aussi son propre artefact (R-1750) et ses sources.
- [x] Identité figée : `mod_id` = `axion`, paquet `dev.axion`, Apache-2.0.
- [x] **ABI 2** depuis [ADR-103](../docs/decisions/ADR-103.md) : `axion_init`
      reçoit le côté de démarrage, `axion_metrics_export` rend l'export JSON.
- [x] Workspace Cargo et `rust-toolchain.toml` (rustc 1.94.0 épinglé, C-16).
- [x] `deny.toml` : allowlist de licences, RustSec bloquant, crates.io seul (R-2301).
- [x] Index du CDC : `docs/spec/INDEX.md` (452 sections) et
      `docs/spec/ID-MAP.tsv` (1331 identifiants).

- [x] Cinq crates natifs : `ax-math`, `ax-mem`, `ax-core`, `ax-ffi` (M0.1) et
      `ax-model` (M0.2). `cargo build --release -p ax-ffi` produit
      `axion_native.dll`.
- [x] Configuration data-driven (M0.2) : source unique de 160 options, dont
      dérivent `CONFIGURATION.md`, les TOML de référence et le schéma Java.
- [x] Chargeur de bibliothèque native (M0.3) : plateformes, empreinte,
      extraction, repli.
- [x] `cargo test --workspace` (17 blocs) et `./gradlew build` (34 tests JUnit)
      verts.

Ce qui n'existe pas encore : **le moteur**. Aucun point d'entrée dans la
bibliothèque native, donc aucun handshake ABI ; le bootstrap n'est pas câblé,
et il n'y a ni physique, ni entité, ni rendu. Les pièces de M0.2 et M0.3 sont
écrites et testées mais **pas encore reliées entre elles** : c'est M0.5 qui les
assemble, une fois la frontière FFI posée en M0.4.

---

## M0 — Squelette et frontière native

Fiche du jalon : `sed -n '7182,7192p' docs/spec/AXIONENGINE_Cahier_des_Charges_v1.0.md`

Composants : C-01..C-05, C-10, C-11, C-13, C-14 (contrôle).
Tests : T-100..T-103, T-110..T-114, T-120..T-124, T-130..T-133, T-150..T-152.

Livrable : chargement client et serveur, natif chargé, handshake ABI,
`/axion status`, arrêt propre, mode `DISABLED` sûr.

Acceptance : JAR installable ; boot `READY` sur les plateformes ; natif absent
ou ABI incompatible donne `DISABLED` avec un jeu jouable ; bilan d'allocations nul.

Lire avant de commencer, dans l'ordre :

| Sujet | Plage de lignes du CDC |
|---|---|
| Frontière Java/Rust, ABI, FFI (PARTIE 4) | `1244,1454p` |
| C-01 Forge Integration | `1459,1495p` |
| C-02 Bootstrap | `1496,1514p` |
| C-03 Native Loader | `1515,1528p` |
| C-04 Configuration | `1529,1544p` |
| C-05 Diagnostics & Logging | `1545,1553p` |
| C-10 Native Core | `1554,1570p` |
| C-11 Math | `1571,1580p` |
| C-13 Memory / Arenas | `1593,1607p` |
| C-14 FFI Bridge | `1608,1615p` |
| Chaîne de build attendue | `6750,6800p` |
| Configuration de référence (ANNEXE A.3) | `7840,8045p` |

Tâches :

- [x] **M0.1** Crates `ax-math` (C-11), `ax-mem` (C-13), `ax-core` (C-10) et
      `ax-ffi` (C-14) créés, `members` repassé au glob. 22 tests verts, clippy
      sans avertissement, `cargo fmt` conforme, `axion_native.dll` produit.
      Couvre R-450, R-460..R-462, R-480..R-482, R-311, INV-09.
      Trois points sont volontairement reportés, chacun à son jalon :
      - le `Context` complet de C-10 (13 champs) s'assemblera quand `Config`,
        `QualityProfile`, `Telemetry`, `JobSystem` et `BufferPool` existeront ;
        aujourd'hui seuls la table de handles et le jeton d'unicité sont écrits ;
      - les deux premières étapes de R-481 — compactage des champs saturés puis
        éviction LRU des assemblies lointaines — relèvent de C-42 (M6) : elles
        supposent de connaître champs et assemblies, que l'allocateur ignore.
        `ax-mem` refuse avec `E-2004` ; C-42 branchera la récupération avant ce
        refus et traduira en `E-8001` ;
      - les codes d'erreur sont pour l'instant définis dans chaque crate.
        DM-19 les centralisera dans `ax-model` (M1), qui n'existe pas encore ;
        `ax-mem` et `ax-core` ne peuvent pas dépendre d'un crate absent.
- [ ] **M0.2** C-04 Configuration. **Fait, sauf l'encodage CBOR qui dépend de M0.4.**
      - [x] `ax-model` : les 160 options des trois fichiers déclarées une seule
            fois, avec défaut, domaine et description. Rendu TOML et
            `CONFIGURATION.md` générés depuis ce registre (R-430).
      - [x] Test de non-divergence avec l'ANNEXE A.3 du cahier des charges
            (R-2400) : il échoue sur une option oubliée comme sur un défaut mal
            recopié — vérifié par mutation dans les deux sens.
      - [x] `tools/codegen` génère la classe Java `ConfigSchema` et les trois
            fichiers TOML de référence embarqués dans le JAR, avec le test de
            parité T-005.
      - [x] Côté Java : `ConfigLoader` empile défauts, fichier et surcharges
            `-Daxion.*` en validant chaque valeur ; `ConfigValidation` refuse
            type erroné, hors-plage, hors-énumération et NaN. Une entrée
            refusée conserve la précédente et devient un diagnostic — le mod
            démarre toujours. 8 tests JUnit (T-130..T-133).
      - [x] Encodage CBOR vers `axion_init` : `CborWriter` côté Java, décodage
            et revalidation côté natif (fait en M0.4). Reste à l'appeler depuis
            le bootstrap, ce qui est M0.5.
      - [ ] Compléter `hot` (R-431) et `server_authoritative` (R-1830) : seules
            les options manifestement concernées sont marquées aujourd'hui —
            `debug`, `overlay` pour l'une, `sim` et `physics` pour l'autre. Les
            listes exactes se fixent avec le rechargement à chaud et le
            handshake, sans quoi elles seraient devinées.
- [x] **M0.3** C-03 Native Loader. 26 tests (T-120..T-124).
      - `NativePlatform` : les cinq plateformes de la table 34.2, détectées
        depuis les valeurs réellement rapportées par les JVM.
      - `NativeLoader` : empreinte SHA-256 obligatoire (E-1003), chemin
        versionné par empreinte, extraction atomique par fichier temporaire
        voisin, `System.load` sur chemin absolu (R-420).
      - Le fichier déjà extrait est **revérifié** avant réutilisation : son
        chemin porte l'empreinte attendue, ce qui ne dit rien de son contenu
        (interdiction 3.13).
      - Repli sur `java.io.tmpdir` quand un emplacement refuse l'écriture ou le
        chargement — lecture seule et `noexec` se traitent pareil (R-421) —
        puis échec propre, jamais une exception qui remonte.
      - `ResourceSource` et `NativeBinder` sont injectables : c'est ce qui rend
        le repli `noexec` et l'empreinte invalide réellement testables, sans
        bibliothèque native ni système de fichiers particulier.
      Reste lié : le branchement dans le bootstrap (M0.5) et l'empaquetage des
      binaires dans le JAR (M0.8). D'ici là, `RESOURCE_MISSING` est le cas
      nominal, et le mod le signale sans planter.
- [x] **M0.4** C-14 FFI Bridge et handshake ABI. La frontière fonctionne de
      bout en bout : un test Java charge la vraie bibliothèque, initialise,
      acquiert un tampon, écrit, libère et arrête.
      - ABI IF-01 : `axion_abi_version`, `axion_init`, `axion_shutdown`,
        `axion_last_error`. Contexte = `u64` opaque à motif, jamais un pointeur.
      - Tampons IF-02 : `axion_buffer_acquire` / `release`, treize kinds,
        en-tête de 32 octets little-endian, générations, croissance par
        doublement.
      - Chaque point d'entrée valide ses arguments et passe par `catch_unwind` ;
        une panic empoisonne le contexte et renvoie `E-2000` (INV-05).
      - `panic = "abort"` retiré du profil release : R-312 l'interdit, et il
        aurait rendu `catch_unwind` inopérant.
      - Pont JNI par `RegisterNatives` depuis `JNI_OnLoad`, pour que la
        bibliothèque n'exporte que `JNI_OnLoad` et six symboles `axion_*`
        (R-2020), vérifié par `tools/ffi/check_exports.py`.
      - `CborWriter` : encodeur maison validé contre les vecteurs de la RFC
        8949 — aucune dépendance shadée n'étant permise par `validateJar`.
      - `BufferKinds.java` généré depuis `ax-model`, avec test de parité.
      Reste lié : `axion_set_quality` attend `AxionQualityProfile`, que le
      cahier des charges ne décrit nulle part ; il viendra avec C-77 (M5).
      Ajouter une fonction n'est pas une rupture d'ABI.
- [x] **M0.5** C-02 Bootstrap. Machine à états
      `INIT -> CONFIG -> LOAD_NATIVE -> HANDSHAKE -> PROBE -> READY | DISABLED`,
      10 tests (T-110..T-114).
      - Aucune étape ne lève d'exception : tout échec entre la plateforme et
        l'acquisition des tampons conduit à `DISABLED` avec sa cause. Le mod se
        charge, le jeu reste jouable.
      - `general.enabled=false` désactive **sans même charger** la
        bibliothèque, ce qu'un test vérifie.
      - Calibration FFI mesurée sur 10 000 itérations, médiane retenue (R-330).
        La médiane et non la moyenne : une pause du ramasse-miettes suffirait à
        décaler celle-ci.
      - Un démarrage qui échoue après `axion_init` referme le contexte : rien
        ne reste ouvert derrière.
      - `NativeApi` est injectable, sans quoi ni le refus d'ABI ni un
        `axion_init` fautif ne seraient jamais testés — or ce sont eux qui
        garantissent que le jeu reste jouable.
      Reste lié : le bootstrap n'est appelé par personne tant que C-01 ne
      l'invoque pas (M0.6). Deux étapes de la fiche attendent leur composant —
      capacités GPU (M3) et profil de qualité initial de C-77 (M5) — ce qui ne
      change pas la séquence.
- [x] **M0.6** C-01 Forge Integration. 24 tests (T-020, T-100..T-103).
      - `PlatformAdapter` (IF-10) : tout ce qu'AXION demande à son hôte tient
        en neuf méthodes, et rien d'autre ne traverse.
      - `AxionRuntime` porte le cycle de vie **sans connaître Forge**, ce qui
        le rend testable sans démarrer le jeu.
      - `HookGuard` : rien ne remonte jamais d'un hook (R-400), et cinq échecs
        consécutifs le désactivent avec `E-1010`. Un succès remet le compteur à
        zéro : c'est la répétition qui condamne, pas l'incident.
      - `AxionForgeEntrypoint` : abonnements `HIGHEST` à l'ouverture, `LOWEST`
        à la fermeture, et le bus injecté par FML plutôt que pris dans un
        contexte statique déprécié.
      - **T-020 est désormais un test**, plus un contrôle shell : il lit les
        sources, nomme fichier et ligne, et vérifie sa propre pertinence — un
        `dev.axion.forge` qui n'importerait plus Forge rendrait l'isolation
        triviale.
      Reste lié : la boucle de simulation du tick attend C-40, et les hooks de
      dommage attendent C-50 (M2). Les événements de rendu viennent en M3.
- [x] **M0.7** C-05 Diagnostics et `/axion status`. 11 tests (T-022, T-023,
      T-140, T-141).
      - `StatusReport` se compose hors de toute API de plateforme : l'état, la
        cause d'un `DISABLED`, le coût FFI mesuré, les hooks désactivés. Aucune
        donnée de monde, de chat ou de joueur (R-442).
      - `/axion status` demande le niveau opérateur : la commande ne divulgue
        rien de personnel mais décrit l'installation, et c'est l'option
        conservatrice.
      - **T-022** vérifie qu'aucune connexion sortante n'existe, des deux côtés
        de la frontière, et qu'aucune dépendance réseau n'entre dans le
        workspace (R-440).
      - **T-023** vérifie que tout `E-xxxx` cité figure à l'ANNEXE A.1 (R-443).
        Il a immédiatement relevé deux codes inventés en M0.2 — voir ADR-102.
      Reste lié : le journal natif dans `<gameDir>/axion/logs/` avec rotation
      (R-441) attend la journalisation côté Rust, et `/axion diag dump` (R-442)
      vient avec le reste de C-71 en M1.
- [x] **M0.8** Chaîne de build (`gradle/natives.gradle`).
      - `codegen` échoue si le code généré a divergé du registre — vérifié par
        mutation.
      - `buildNatives` produit la bibliothèque et son empreinte SHA-256 ; une
        cible non hôte est ignorée avec un avertissement et le JAR marqué
        `partial` (R-2341). Un développeur sans chaîne Rust peut construire.
      - `packageNatives` passe par les ressources et non par le JAR seul :
        c'est la seule façon que `runClient` les trouve en développement.
      - `validateJar` vérifie `mods.toml` développé, l'absence de dépendance
        shadée, la présence d'une empreinte par bibliothèque, et **refuse un
        JAR `partial` en mode release** (`-Paxion.release`).
      - **R-2342 vérifié** : deux constructions donnent le même SHA-256, après
        retrait de l'horodatage de manifeste hérité du MDK.
      - Le test de la frontière charge désormais la bibliothèque **par le vrai
        chargeur, depuis les ressources** : extraction, empreinte, chargement
        et JNI sont exercés d'un bloc.
      Reste lié : la compilation croisée des quatre autres cibles suppose une
      chaîne complète par plateforme ; la CI les produira sur leurs machines
      (M11). `validateJar` contrôlera la LUT BRDF et les shaders en M9, et la
      table de symboles via `tools/ffi/check_exports.py` quand T-661 sera écrit.
- [x] **M0.9** Tests du jalon. 39 identifiants couverts, 80 tests Java et
      66 tests Rust verts.

      | Identifiants | Où |
      |---|---|
      | T-005 | `tools/codegen/tests/parite_java.rs` |
      | T-013, T-190, T-191 | `crates/ax-ffi` (`abi.rs`, `tests/cycle_abi.rs`), `NativeBridgeTest` |
      | T-014 | `RustforgexIsolationTest` |
      | T-016 | `crates/ax-mem`, `tests/cycle_abi.rs` |
      | T-017, T-150..T-152 | `crates/ax-core` |
      | T-020 | `ForgeIsolationTest` |
      | T-021 | `crates/ax-model/src/config` |
      | T-022 | `NoOutboundNetworkTest` |
      | T-023 | `ErrorCodesDocumentedTest` |
      | T-100..T-103 | `AxionRuntimeTest` |
      | T-110..T-114 | `AxionBootstrapTest` |
      | T-120..T-124 | `NativePlatformTest`, `NativeLoaderTest` |
      | T-130..T-133 | `ConfigLoaderTest` |
      | T-140, T-141 | `StatusReportTest` |
      | T-160..T-162 | `crates/ax-math` |
      | T-180, T-181 | `crates/ax-mem` |

      Ajouté en M0.9 : le bilan d'allocations à `axion_shutdown` (R-322)
      manquait — un tampon jamais relâché est maintenant signalé par `E-2003`,
      la session se fermant quand même. Vérifié par mutation. Et T-014, qui
      arrête à la première marche la pente menant à une dépendance envers
      RUSTFORGE-X (INV-06).

      Reportés, faute du composant qu'ils mesurent :
      - **T-012** (INV-04, moins de 32 traversées FFI par tick) — il n'y a pas
        encore de boucle de simulation à mesurer. M3/M4.
      - **T-004** (graphe de dépendances vérifié mécaniquement) — utile quand
        il y aura assez de modules pour qu'un cycle soit possible.
      - **T-006, T-007, T-011, T-015, T-018, T-019** — invariants portant sur
        des composants qui n'existent pas.
      - **T-710** (build reproductible) — vérifié à la main en M0.8, à
        automatiser avec le reste du packaging en M12.
- [x] **M0.10** Acceptance. **Serveur dédié et client validés.**
      Sur `runServer`, log à l'appui, zéro erreur :
      - mod construit sur `forge-47`, bibliothèque native extraite et chargée
        depuis `run/axion/native/<sha256>/` après vérification d'empreinte ;
      - aller-retour FFI mesuré à 100 ns — cohérent avec l'hypothèse H-07, qui
        annonçait 20 à 100 ns, sans que rien n'ait été supposé ;
      - `/axion status` répond avec l'état, la phase, le coût mesuré et les
        diagnostics ;
      - arrêt propre : `RUNNING_SERVER -> STOPPING -> UNLOADED`, contexte natif
        fermé **code 0** — bilan d'allocations équilibré (R-322) ;
      - `general.enabled=false` : serveur démarré normalement, cause affichée,
        zéro erreur. Le jeu reste jouable, ce qu'exige l'acceptance du jalon.

      Trois défauts trouvés, qu'aucun test n'aurait montrés :
      - le constructeur du mod prenant `IEventBus` n'existe pas sur Forge 47 ;
      - `build/natives` est déjà pris par ForgeGradle ;
      - le bootstrap ne relâchait pas son tampon de contrôle — trouvé par le
        bilan R-322 dès sa première exécution réelle.

      **Client validé aussi**, log à l'appui, zéro erreur : mod chargé,
      natif extrait et chargé, aller-retour FFI mesuré, `/axion status`
      répond dans un monde solo, arrêt propre contexte fermé code 0. La seule
      exception du log vient de Realms, qui ne s'authentifie pas sur un compte
      de développement — vanilla, sans rapport avec AXION.

      **Quatrième défaut, trouvé dans le log du client** : quitter un monde
      solo pour revenir au menu principal émet `ServerStoppingEvent`, que le
      cycle de vie traitait comme la fin du processus. Le contexte natif était
      donc fermé, et AXION restait mort pour tout le reste de la session —
      silencieusement : le monde suivant affichait « inactif / phase UNLOADED »
      sans qu'aucune erreur ne soit journalisée. Corrigé :
      - `GameShuttingDownEvent` (émis par `Minecraft` comme par
        `DedicatedServer` sur Forge 47) marque la fin du processus ;
      - `ServerStoppingEvent` ne ferme le contexte que si le processus s'arrête
        ou si l'on est sur un serveur dédié ; sinon le cycle revient en
        `RUNNING_CLIENT`, transition que la machine à états prévoyait déjà ;
      - `RUNNING_CLIENT` était par ailleurs inatteignable : `onClientStarted`
        n'était branché nulle part. Le premier tick client y fait entrer.

      Correction vérifiée sur un client réel, log à l'appui : monde solo →
      `actif`, retour au menu → `RUNNING_SERVER -> RUNNING_CLIENT` sans
      fermeture du contexte, monde rechargé → `actif` de nouveau, fermeture du
      jeu → `contexte natif fermé, code 0`. Zéro erreur. Vérifiée aussi par
      mutation : forcer l'ancien comportement fait échouer le test.

      Les logs serveur sont conservés hors de `run/logs/`, que `runClient`
      archive en le remplaçant.

### Definition of Done de M0

Prononcée le 2026-09-10. Acceptance du CDC (PARTIE 37.2) :
`sed -n '7182,7191p' docs/spec/AXIONENGINE_Cahier_des_Charges_v1.0.md`

- [x] **JAR installable.** `validateJar` : 62 entrées, `META-INF/mods.toml`,
      `axion.mixins.json`, une bibliothèque native avec son empreinte, aucune
      classe hors de `dev/axion/`, aucune dépendance shadée. Build reproductible
      (R-2342), horodatages normalisés.
- [x] **Boot `READY`.** Serveur dédié et client lancés pour de vrai : natif
      extrait et chargé après vérification SHA-256, handshake ABI, aller-retour
      FFI mesuré, `/axion status` complet. *Sur `windows-x86_64` seulement* —
      voir la dette « Plateformes non vérifiées ».
- [x] **Natif absent → `DISABLED`, jeu jouable.** Vérifié sur un lancement réel
      en retirant les natifs du classpath : `NATIVE_UNAVAILABLE :
      RESOURCE_MISSING`, serveur démarré et arrêté normalement, **zéro erreur**.
- [x] **ABI incompatible → `DISABLED`, jeu jouable.** Vérifié en construisant
      un natif portant réellement `AXION_ABI_VERSION = 2` : `ABI 2 côté natif,
      1 attendue — réinstaller le JAR complet`, aucun contexte ouvert, **zéro
      erreur**. Constante restaurée et natif reconstruit après coup.
- [x] **Bilan d'allocations nul.** `contexte natif fermé, code 0` à chaque
      arrêt, serveur comme client (R-322). C'est ce bilan qui a révélé le
      tampon de contrôle non relâché en M0.10.
- [x] **Tests du jalon présents et verts.** T-100..T-103, T-110..T-114,
      T-120..T-124, T-130..T-133, T-150..T-152 — vérifié **mécaniquement**
      (R-2392) par `MilestoneTestsCoveredTest`, qui lit la liste dans le CDC
      lui-même et échoue si l'un d'eux disparaît. Vérifié par mutation.
- [x] **Suites vertes.** 86 tests Java, 66 tests Rust, `cargo clippy` sans
      remarque.
- [x] **R-2341 rendu effectif.** Un JAR ne portant pas les quatre plateformes
      supportées se déclare `partial` en release et `validateJar` refuse de le
      publier. Le trou était réel : la cible attendue était la seule cible
      hôte, donc un artefact Windows seul passait pour complet.

Réserve, portée en dette et non masquée : « sur les plateformes » n'est tenu
que sur une seule. Rien d'autre du critère d'acceptance n'est en suspens.

---

## M1 — Assets, noyau déterministe, jobs

Fiche : `sed -n '7193,7201p' docs/spec/AXIONENGINE_Cahier_des_Charges_v1.0.md`

- [x] **C-12 — Job System.** Crate `ax-jobs`, 33 tests.
      - pool **dédié** au-dessus de `rayon` (R-470). Le pool global est partagé
        par tout le processus, donc par les autres mods : le configurer
        reviendrait à décider pour eux, y soumettre son travail reviendrait à
        attendre derrière le leur. Vérifié **statiquement** — aucun test
        dynamique ne le pourrait, l'appel réussissant une fois par processus ;
      - dimensionnement R-471 et partage CPU de la PARTIE 27.4, avec les quatre
        formes de `cpu_share` que R-2060 exige (`full | half | auto | <n>`) ;
      - annulation **coopérative** et deadlines : un travail en dépassement est
        marqué, jamais tué, et son résultat reste repris au cycle suivant
        (R-472). Le temps passé en file n'est pas imputé au budget ;
      - granularité adaptative visant 100 µs par tâche, **mesurée** ; une mesure
        inexploitable est ignorée plutôt qu'extrapolée (R-473) ;
      - huit types de travaux, chacun rattaché à un budget de DM-18 et portant
        ses propres métriques de consommation et de dépassement (R-474, INV-19) ;
      - une panic dans un travail est capturée : elle ne traverse pas le pool,
        elle est comptée, et le travail suivant s'exécute normalement (INV-05).

      **Deux points ouverts, consignés et non masqués :**
      - `ANIM` et `CULL` s'imputent tous deux sur `budgets.render_prep_ns` :
        DM-18 ne déclare pas de budget d'animation, et sa structure `Budgets`
        traverse la frontière en `repr(C)` — lui ajouter un champ modifierait un
        modèle de données, ce qui ne se décide pas seul. Leurs métriques restent
        distinctes, donc leur consommation reste distinguable ;
      - **câblé au contexte natif** depuis [ADR-103](../docs/decisions/ADR-103.md) :
        `axion_init` reçoit le côté, le pool naît avec la session et meurt avec
        elle. Vérifié sur un serveur dédié réel — `axion.jobs.workers : 8`,
        c'est-à-dire le plafond serveur de R-471.
- [x] **C-15 — Télémétrie native.** Crate `ax-telemetry`, 21 tests, plus le
      registre des budgets dans `ax-model` et l'audit T-007.
      - registre de métriques figé après déclaration : mesurer coûte un
        `fetch_add` atomique sur une case désignée par index, sans recherche par
        nom ni verrou. Un nom hors convention `axion.<domaine>.<mesure>` est
        **refusé**, pas corrigé — une métrique mal nommée est invisible de qui
        la cherche, ce qui est pire que son absence ;
      - trois types : compteur, jauge, durée. Une durée retient cumul, nombre de
        mesures et maximum ; sa moyenne se déduit plutôt que de s'entretenir ;
      - **chaque** budget du registre porte sa métrique de consommation et sa
        métrique de dépassement, déclarées d'un bloc pour qu'aucun ne soit
        oublié (R-500, R-1850, INV-19). Vérifié sur le serveur : 42 métriques ;
      - export JSON versionné (R-502), écrit à la main — la table 32.2 écarte
        un analyseur JSON du runtime, le JSON étant lu côté Java par Gson.
        Rien n'est écrit si la capacité ne suffit pas : un JSON tronqué n'est
        pas un JSON ;
      - `/axion metrics` résume les métriques non nulles, `/axion metrics
        export` écrit le document dans `<gameDir>/axion/metrics-<horodatage>.json`.

      **Deux points ouverts :**
      - le coût de la télémétrie sous 1 % du composant mesuré (R-501) : B-08 joué le
        2026-10-13 sur l'allocateur compteur (ADR-133 D2), surcoût par allocation mesuré,
        **R-501 non tranché** sur le pas physique — voir ADR-133, « Mise en œuvre » ;
      - `axion.ffi.roundtrip_ns` (R-330) est mesuré au démarrage et affiché par
        `/axion status`, mais n'est pas encore une métrique du registre natif :
        il faudrait que Java pousse la valeur mesurée.
- [x] **C-16 — Noyau déterministe.** Crate `ax-det`, 62 tests, 10 000 vecteurs
      d'or. Mené à l'effort maximal, comme le marqueur l'exigeait.
      - **scalaire, et c'est la réponse à la dette « glam et déterminisme »**
        ([ADR-104](../docs/decisions/ADR-104.md)) : R-510 n'autorise que
        `+ - * / sqrt` et les fonctions de `det`, toutes scalaires, donc R-460
        et C-16 ne se contredisent jamais. Un chemin déterministe qui manipule
        un vecteur le traite composante par composante ;
      - **aucune fonction de libm**, pas même `round`, `abs` ou `is_finite` :
        « exactement spécifiée » et « identiquement implémentée partout » ne
        sont pas la même chose. `finite(x)` s'écrit `x - x == 0.0`, et
        l'arrondi demi-loin-de-zéro passe par la troncature entière ;
      - **`DetRng`**, PCG32 semée par `(assembly_uuid, impact.seq)` (R-512),
        sans générateur global, avec rejet sans biais modulo ;
      - **empreinte de champ** XXH64, version épinglée au correctif près et
        ancrée par un vecteur officiel : une empreinte qui changerait ferait
        diverger toutes les assemblies déjà répliquées ;
      - **matrice de validation** (5.12bis) et empreinte de configuration lue
        des `target_feature` réellement compilés, donc sensible à un
        `-C target-cpu=native` que le triplet ne trahirait pas ;
      - **repli à deux niveaux** : préventif au handshake (`negotiate`), curatif
        au seuil (`DivergenceTracker`, T-820d). Jamais un refus, jamais une
        fonctionnalité retirée (R-514, R-515) ;
      - **vecteurs d'or (R-513)** : 10 000 cas d'entrée-sortie versionnés dans
        `crates/ax-det/tests/golden/kernel-v1.txt`, engendrés par une source
        d'entrées **indépendante du noyau**, pour qu'une différence entre deux
        versions du fichier soit exactement la liste des sorties qui ont bougé.
        Tête systématique — produit croisé des valeurs remarquables, balayage
        dense du domaine, voisinage des demi-pas à l'ULP près — puis queue
        aléatoire. Vérifiés par mutation : réécrire `x·x·(3 - 2x)` en
        `3x² - 2x³`, algébriquement neutre et que tout autre test accepterait,
        fait diverger 510 cas d'un ULP ;
      - **T-820 sur le binaire produit** : la contraction en multiplication-
        addition fusionnée y est constatée absente, et non promise par un
        drapeau de compilation ;
      - **T-821, T-822** : mille impacts rejoués indépendamment donnent le même
        champ, et répartir les nœuds sur 1 à 16 fils n'y change rien.
      - Deux défauts trouvés en préparant le corpus pathologique, corrigés :
        `quantize_i8` quantifiait une valeur très positive en pas très
        **négatif** quand la division débordait — un pas subnormal suffisait —,
        et `dequantize_i8` rendait un infini pour un pas dont la plage ne tient
        pas dans un `f32`, ce que le module s'interdit explicitement.
- [x] **C-24 — Conteneur A3D.** Crate `ax-asset`, 36 tests, format de la
      PARTIE 7 écrit et relu octet pour octet.
      - en-tête de 64 octets, table de sections de 32 octets par entrée,
        sections alignées sur 16 (R-881), little-endian ;
      - **rien n'est cru sur parole** : le CRC d'en-tête couvre `total_size`,
        donc toutes les vérifications de bornes qui s'appuient dessus (R-900) ;
        chaque taille annoncée est plafonnée avant allocation (R-901) ; chaque
        charge utile est comparée à son CRC **avant** décompression (R-882), et
        la décompression est bornée par une taille connue d'avance (R-902) ;
      - un tag inconnu est ignoré proprement (R-880), une version mineure
        supérieure se lit (R-891), une majeure inconnue est refusée (R-890) ;
      - compression zstd par section, avec repli sur le stockage brut quand elle
        n'y gagne rien ; sortie **déterministe**, remplissage nul ;
      - chargement partiel par masque de sections (objectif 7.1) : un serveur
        dédié ne charge ni matériaux ni textures ;
      - **fixture versionnée** `tests/fixtures/a3d/v1.1-minimal.a3d` : le test
        la relit et vérifie que l'écrivain la reproduit octet pour octet. Un
        changement de format fait échouer ce test, ce qui pose la question de
        R-893 — version incrémentée, migration écrite, ancien fichier conservé —
        au bon moment.

      **Deux points relevés dans la spécification, tranchés et documentés :**
      - la PARTIE 7 écrit `u32 magic = 0x41_33_44_00 ("A3D ")`, deux notations
        qui ne coïncident pas en little-endian. Ce sont les **octets** qui font
        foi, comme pour l'en-tête des tampons partagés : un fichier A3D commence
        par `A3D ` lisible dans un éditeur hexadécimal ;
      - la table des sections nomme `PART_SET`, qui ne tient pas dans les quatre
        octets d'un tag. `PSET` est la forme retenue, `PART` étant déjà pris.

      **Ce que le fichier ne contient pas encore** : le *contenu* des sections.
      `NodeDesc`, `MeshDesc`, `Vertex`, `ColliderDesc` et les autres viennent
      avec les composants qui les produisent. Le conteneur les transporte sans
      les interpréter, ce qui est exactement son rôle.
- [x] **C-21 — Importers.** Les quatre formats : glTF, GLB, OBJ, STL.
      40 tests d'import plus 4 de bout en bout.
      - les trois règles qui encadrent une source s'appliquent avant tout :
        R-533 refuse une source trop volumineuse **sans lecture complète** —
        refuser après avoir lu 4 Gio ne protège de rien ; R-531 refuse tout
        chemin absolu ou remontant, antislash et lettre de lecteur compris ;
        R-532 **désigne** les images sans les décoder — un décodeur d'image est
        la plus large surface d'attaque qu'un format d'asset puisse offrir, et
        celui de Minecraft est déjà là et déjà audité ;
      - **STL** : binaire et ASCII, normale par facette reportée sur les
        sommets — la lecture fidèle du format, lisser déciderait à la place de
        l'auteur. Le dénombrement de triangles de l'en-tête est comparé à la
        taille réelle **avant** d'appeler l'analyseur : quatre octets annonçant
        quatre milliards de triangles sont le vecteur d'attaque le plus simple
        du format ;
      - **OBJ** : meshes, UV, normales, matériaux et `mtllib`. Les `mtllib`
        sont vérifiés sur le texte source, avant que l'analyseur ne résolve
        quoi que ce soit. Les quads sont triangulés ;
      - les coordonnées de texture **avant** normalisation sont conservées : ce
        sont elles que R-142 borne, et une fois quantifiées en `UNORM16` elles
        ne diraient plus rien. Le validateur les reçoit à part — c'est le
        paramètre que C-22 attendait déjà.

      - **glTF et GLB** : hiérarchie remise **en ordre topologique** — glTF
        n'en impose aucun, R-130 l'exige, et le parcours en largeur depuis les
        racines le donne sans tri après coup ; une primitive donne un mesh ;
        matériaux, squelettes plafonnés à 128 os, poids d'os requantifiés pour
        sommer exactement 255. Rien n'est converti : la convention de glTF —
        Y vers le haut, main droite, une unité pour un bloc — est déjà celle
        d'AXION, et une conversion silencieuse est ce qui fait qu'un modèle
        arrive à l'envers sans que personne ne sache où ;
      - **extensions (R-530)** : la politique est appliquée **avant** l'analyse,
        sur le JSON brut. La déléguer à la bibliothèque ferait dépendre ce
        qu'AXION accepte de ce qu'elle implémente — et elle n'en modélise que
        cinq des huit que R-530 déclare supportées. Un asset aurait été refusé
        pour la mauvaise raison ;
      - **annotations `axion` (PARTIE 8.2)** : rôles, part, matériau, LOD,
        groupe de déformation, profil d'usure. R-910 : un collider, un socket,
        une zone de dommage, une région ou un ancrage n'est jamais rendu.
        R-911 : ce qui n'est pas compris est **conservé** pour la section
        `EXTR`, jamais deviné. R-912 : un rôle inconnu avertit et retombe sur
        le défaut. R-913 : un GLB sans la moindre annotation produit un asset
        complet, ce qu'un test vérifie ;
      - le décodage base64 des URI `data:` est écrit ici : trente lignes ne
        justifient pas une dépendance de plus, et celle-ci se placerait sur un
        chemin qui lit des données hostiles.

      **Ce que l'import glTF ne fait pas encore** : les animations, et
      l'interprétation des annotations profondes — régions de déformation,
      liaisons structurelles, zones de dommage. Elles demandent de résoudre des
      noms, de calculer des OBB et de construire un graphe : c'est C-28, et
      leur JSON est conservé pour lui.

      **Non fait ici, et non oublié** : ni tangentes, ni décomposition convexe,
      ni optimisation de cache de sommets. C'est C-23, et les mélanger rendrait
      chacun invérifiable.
- [x] **C-22 — Validateur d'assets.** 42 tests d'acceptance, plus les DM
      transcrits dans `ax-model` avec leurs tests de disposition.
      - la liste de contrôle de la fiche 5.15, **groupe par groupe** :
        structure, limites, géométrie, UV, normales, skin, physique,
        déformation, graphe structurel, noms ;
      - chaque violation est **nommée et localisée** (R-541) — « sommet 148 372 »
        et non « poids non normalisés », qui n'aide personne sur un modèle de
        deux millions de sommets ;
      - la validation **ne s'arrête pas à la première** : un auteur qui corrige
        son modèle veut la liste, pas un défaut à la fois ;
      - réparations de R-542 en liste **fermée**, chacune journalisée. Des poids
        de somme nulle ne sont **pas** réparés : les répartir au hasard
        produirait un mouvement absurde plutôt qu'une erreur visible.

      **Trois points relevés en chemin :**
      - le contrôle des UV porte sur les valeurs **avant** normalisation, celles
        que R-142 borne à `[-8, 9]`. Une fois l'asset compilé, ce sont des
        `UNORM16` : la question ne se pose plus. Le validateur les reçoit donc
        à part, et la tranche est vide au chargement ;
      - il n'y a **pas** de détection de cycle dans la hiérarchie de nodes.
        R-130 exige l'ordre topologique, et l'exiger rend un cycle impossible :
        une détection séparée serait du code inatteignable. Le graphe de parts,
        lui, n'a pas cette contrainte et se parcourt ;
      - T-023 ne lisait que les codes d'erreur exacts de l'ANNEXE A.1, alors
        qu'elle écrit certaines familles comme des plages — `E-3020..E-3060`.
        Tout ce qui est entre les bornes passait pour non documenté. Corrigé.

      **Ce qui reste hors de portée pour l'instant** : la seconde passe de
      R-540, au chargement, demande de reconstruire une `AssetView` depuis les
      sections d'un A3D. Les sections ne portent pas encore leur contenu — c'est
      C-21 qui le produira.
- [x] **C-20 — Orchestrateur.** Complet, vérifié sur un serveur dédié réel.
      - **chaîne de compilation** : une source entre, un A3D sort — importer
        (C-21), valider (C-22), écrire (C-24). Le refus se produit au plus tôt,
        parce qu'à chaque étape franchie le coût du refus augmente. Sortie
        déterministe, ce qu'un test vérifie : sans cela la clé de cache ne
        dirait rien, deux compilations d'une même source produisant deux
        entrées ;
      - **IF-06 câblé** : `axion_asset_compile` lit la source dans `ASSET_IN`,
        soumet un travail `ASSET` au pool de C-12 et rend un identifiant ;
        `axion_asset_poll` sonde, dépose l'A3D dans `ASSET_OUT` et rend la
        taille. La compilation ne touche jamais le thread appelant (R-521), et
        aucun rappel ne remonte de Rust vers Java (INV-07) ;
      - la source est **copiée** hors du tampon partagé avant de partir sur un
        worker : le tampon peut être réalloué au tick suivant (R-270), et le
        worker travaillerait alors sur de la mémoire qui ne lui appartient plus ;
      - un travail dont le résultat a été repris est **oublié** : le redemander
        rend `E-2001`, ce qui vaut mieux qu'une seconde lecture d'un tampon qui
        a pu changer entre-temps.

      - **orchestrateur Java** : machine à états SM-01 avec transitions
        vérifiées — sauter un état sauterait ce qu'il garantit, la validation
        de C-22 pour ne citer qu'elle ; clé `sha256(contenu || options ||
        COMPILER_VERSION)`, SHA-256 et non une empreinte rapide parce qu'une
        collision ici ne produit pas une erreur mais **le mauvais asset**,
        silencieusement ; sondage borné par `budgets.asset_ns_per_tick`, le
        budget étant vérifié **entre** deux assets et jamais au milieu d'un —
        abandonner une soumission à moitié faite laisserait un travail en vol
        que personne ne sonderait plus, et le dépassement est rapporté ;
      - R-520 : seuls les assets dont la clé a changé repartent ; une source
        disparue quitte le registre, ce qui distingue un pack rechargé d'un pack
        qui grossit sans fin ; une source corrigée reprend sa chance ;
      - R-522 : un asset refusé est journalisé **une fois** — le répéter à
        chaque tick noierait tout le reste — et `resolve()` rend
        `axion:builtin/missing`. Le monde se charge, la pièce manquante se voit,
        rien ne s'arrête ;
      - `NativeAssetCompiler` relie l'orchestrateur à IF-06. Le tampon est
        **ré-acquis à chaque soumission** : R-270 autorise sa réallocation entre
        deux ticks, et une vue conservée écrirait dans de la mémoire qui ne lui
        appartient plus. Vérifié sur la vraie bibliothèque — un OBJ écrit depuis
        Java ressort compilé.

      - `ResourceAssetSource` lit les fichiers **au moment de l'énumération** :
        un `ResourceManager` est remplacé à chaque rechargement, et le garder
        pour lire plus tard reviendrait à lire dans un gestionnaire périmé.
        L'énumération a lieu dans la phase de préparation, hors du thread
        principal, R-521 interdisant de le bloquer ;
      - asset de secours `axion:builtin/missing` embarqué (R-522) : un cube
        d'un bloc, volontairement le plus simple possible — il doit compiler
        partout où AXION démarre, sans quoi le repli aurait besoin d'un repli ;
      - barrière de démarrage de R-521, et `/axion status` montre les assets
        prêts, refusés et leur total.

      **Vérifié sur un serveur dédié réel** : `1 asset(s) à compiler`,
      `1 asset(s) prêt(s) sur 1`, `contexte natif fermé, code 0`, zéro erreur.

      **Deux défauts que seul un lancement réel pouvait montrer :** la
      découverte exigeait une phase en cours alors que Forge émet le
      rechargement **avant** le démarrage du serveur — elle passait à côté à
      chaque fois, en silence ; et les tampons `ASSET_IN`/`ASSET_OUT` n'étaient
      jamais rendus, ce que R-322 a signalé au premier arrêt.

      **Dette levée (R-562).** Le contrôle CI existe :
      `tools/ci/check_compiler_version.py` refuse tout écart entre
      `ax_asset::compile::COMPILER_VERSION` et
      `dev.axion.asset.CompilerVersion.CURRENT`, ajouté au workflow comme job
      `compiler-version`. Il a trouvé une dérive **réelle** dès son écriture :
      le Rust était passé à 5 (C-23 A/B/C puis section `NODE`), le Java était
      resté à 1 — la clé de cache ne reflétait donc plus la version du
      compilateur, et un asset périmé aurait été repris en silence. Java remis
      à 5 ; les tests d'asset T-260..T-263 restent verts.
- [x] **C-25 — Cache d'assets.** Vérifié sur deux démarrages successifs d'un
      serveur dédié réel : le second ne compile rien.
      - entrées sous `<gameDir>/axion/cache/<2 hex>/<clé>.a3d`, **hors du
        monde** (R-563, INV-10) — un cache rangé dans une sauvegarde la ferait
        grossir de données reconstructibles et la rendrait non transportable ;
      - magic, version de schéma et CRC32C sur chaque entrée (R-560). Le fichier
        A3D a les siens, mais ils ne couvrent que ce qu'ils décrivent : une
        entrée tronquée par un disque plein resterait un en-tête A3D valide
        suivi de rien. Une entrée invalide est **supprimée**, pas réparée ;
      - éviction LRU sous `assets.cache_max_bytes` (R-561). Une entrée employée
        repasse en queue de file, sans quoi le cache évincerait précisément ce
        qui sert ;
      - écriture par fichier temporaire puis renommage : une entrée n'apparaît
        que complète ;
      - l'index n'est pas la vérité, les fichiers le sont. Un index corrompu ne
        coûte qu'un parcours d'arborescence au démarrage suivant.

      **La clé gagne un terme.** La fiche C-20 en énumère trois, la fiche C-25
      quatre — l'ABI en plus. C'est la seconde qui fait foi, puisque c'est elle
      qui spécifie le cache : sans ce terme, un asset resterait en cache après
      une mise à jour de la frontière qui en change la lecture.
- [ ] **C-23** Optimizer (M2). Placé entre C-22 et C-24, comme le veut le CDC
      (ligne 496) : il reçoit un asset validé, et sa sortie repasse la même
      liste de contrôle, sans exemption, avant d'être écrite.
      - [x] **Tranche A — fusion, normales, boîtes** (étapes 1, 2, 7).
            `crates/ax-asset/src/optimize/`. `COMPILER_VERSION` passe à 2.
            - fusion **par tri**, départagé par l'index d'origine : aucune
              `HashMap`, dont l'ordre est semé au hasard (R-553, T-243) ;
            - tolérances déclarées dans `merge.rs` : aucune sur la position,
              le pas de quantification sur le reste. Rapprocher deux positions
              pourrait aplatir un triangle que C-22 a accepté ;
            - normales pondérées par l'angle, arc tangente écrite avec les
              seules opérations IEEE exactement arrondies — pas de `libm` ;
            - boîte d'asset par la chaîne des nodes, arrondie vers l'extérieur.
              Le format A3D n'a pas de champ pour elle : elle est rendue dans
              `CompiledAsset::bounds`.
            - **normale absente ≠ normale nulle.** Les importeurs écrivaient
              `[0, 127, 0, 0]` pour une normale absente, indiscernable d'un `+Y`
              écrit par l'auteur. Ils la marquent désormais dans
              `ImportedAsset::missing_normals` ; C-22 l'exempte, C-23 la génère.
              Une normale écrite nulle (`vn 0 0 0`) est refusée.
            - **STL : un sommet par coin de facette.** `stl_io` fusionne les
              sommets par position, et la dernière facette écrasait la normale
              de ses voisines sur toute arête vive. La fusion de C-23 refond
              ensuite ceux qui sont identiques en tout.
      - [x] **Tranche B — tangentes et cache de sommets** (étapes 3 et 5).
            `COMPILER_VERSION` passe à 3.
            - `mikktspace` et `meshopt`, comme le retient la table 32.2.
              Déterministes **par plateforme** seulement (`acos`, C++) : les
              assets ne passent jamais par le réseau (R-1640), et tangentes et
              ordre des indices ne servent qu'au rendu. Les étapes 8 et 9, dont
              la physique dépend, devront l'être entre plateformes.
              `docs/decisions/ADR-106.md`, qui consigne aussi que `mikktspace`
              est sous MIT OR Apache-2.0 et non Zlib.
            - tangentes générées si le matériau porte une normal map (glTF
              `normalTexture`, MTL `map_Bump`, `bump`, `norm`). Le parallax n'a
              aucune source à la compilation : le slot `height` est résolu au
              rendu par C-26.
            - tangentes glTF `TANGENT` lues et conservées, ignorées sans
              `NORMAL` comme l'exige glTF 2.0.
            - mesh déplié en coins, puis fusion rejouée : seuls les sommets de
              couture en miroir restent dédoublés.
            - `NOTICE` : les codes embarqués (meshoptimizer, MikkTSpace)
              attribués explicitement par `gen_notice.py`.
            - un compilateur C++ est désormais requis au build natif.
      - [x] **Tranche C — LOD** (étape 6, R-550, T-801). `COMPILER_VERSION`
            passe à 4. Décisions dans `docs/decisions/ADR-107.md`.
            - simplificateur de meshoptimizer ; un LOD **partage la plage de
              sommets** de sa source et n'ajoute que des indices. R-550 tient
              par construction : chaque sommet d'un LOD est un sommet source.
            - bords et coutures : topologie préservée sans `LockBorder`, qui
              empêcherait de simplifier une coque ouverte ;
            - section `LODM` : `u32 levels`, `u32 row_count`, puis une ligne
              de meshes par mesh source. Écrite seulement si un LOD existe.
            - **`lod_mask` par défaut : tous les niveaux** (`ALL_LODS`). La
              valeur `1` aurait fait disparaître tout node sans annotation au
              premier LOD, contre R-913.
            - LOD d'auteur par les masques, sans convention de nom : un mesh
              est simplifié depuis le plus bas niveau où il est visible, ratios
              relatifs à ce niveau ;
            - triangles aplatis retirés avec la fonction d'aire de C-22 ;
              niveaux restants abandonnés, avec avertissement, si le plafond
              de 6 000 000 indices serait dépassé.
            - **Reste dû** : le chargeur serveur (C-40) devra ignorer les
              meshes de LOD de `GEOM` ; le lecteur de `LODM` (C-64, M4) devra
              la valider au chargement (R-540). Les options `lod` de
              `.axion.json` sont lues depuis l'ADR-135 (2026-10-14).
      - [ ] **Tranche D — reportée en M3, avec C-32** (décision de Killian,
            2026-09-13). Décomposition convexe bornée et points d'enveloppe
            (étapes 8 et 9, R-551).
            - pourquoi : l'étape 8 ne traite que les colliders `auto_convex`,
              que seul C-32 (M3) produit ; l'import ne crée aucun
              `ColliderDesc`. L'acceptance de M2 ne l'exige pas, et `parry3d`
              entrera avec `rapier3d`, à la même version.
            - voie retenue : `parry3d` avec `enhanced-determinism` (`libm`
              logicielle, sans SIMD, `indexmap`) — les points d'enveloppe
              pilotent le refit des deux côtés et doivent être identiques
              entre plateformes (ADR-106, point 3).
            - **budget déterministe** : travail borné par des paramètres fixes,
              temps mesuré et signalé sans changer la sortie. Écart avec la
              lettre de R-551 consigné dans `docs/decisions/ADR-108.md`.
      - **Ouvert, hors C-23** : un mesh glTF à plusieurs primitives ne rattache
        que la première à son node (`bind_meshes`). Les suivantes ne sont
        portées par aucun node, et la boîte d'asset les ignore donc aussi.
        Tâche séparée proposée.
- [x] **C-30 — Scene Graph.** Nouveau crate `ax-scene`.
      - colonnes de la fiche en tableaux parallèles, en lecture seule : les
        écritures passent par `set_local`, `set_physics_world`, `detach`,
        `set_revealed`, qui tiennent le suivi des nodes sales ;
      - propagation linéaire en ordre topologique, sans récursion ; seuls les
        nodes sales et leurs descendants sont recalculés, `changed()` dit
        lesquels ont bougé ;
      - R-600 : un node `PHYSICS_DRIVEN` reçoit sa transform monde avant
        propagation ; si seul son parent bouge, le body garde sa place et seule
        la locale suit. R-931 refusé à la construction (`E-7002`) ;
      - R-930 : une source ne pilote que les nodes de son état ; un node
        `STATIC` est constant ;
      - détachement d'un sous-arbre (débris), visibilité par drapeaux, parents
        et révélation des nodes `INTERNAL` (R-952) ;
      - `axion.scene.propagate_ns` mesuré par graphe ; `SceneGraph` est `Send`,
        la répartition entre assemblies revient à l'ordonnanceur du tick.
      - **états de node numérotés** dans `ax-model` (`node_state`) : le CDC
        les nomme sans valeur ; ordre de priorité de R-930, `STATIC` = 0.
      - codes d'erreur pris dans l'ANNEXE A.1 sans en créer : `E-3021`,
        `E-3050`, `E-2010`, `E-7002`, `E-2001`, `E-2030`.
      - **Ouvert** : les transforms passent par `glam` en SIMD. Si le graphe
        entre dans un chemin répliqué entre plateformes (M4), il faudra
        trancher avec la question du handshake : `glam` en `scalar-math`, ou
        transforms calculées côté serveur seulement.
- [ ] **C-74 — CLI `axion-cli`** (M2). Nouveau crate `ax-cli`. Tranche des
      commandes que la chaîne d'assets d'aujourd'hui (C-21..C-24) permet.
      - [x] `compile <src> -o <out.a3d> [--static-body]` : appelle
            `ax_asset::compile::compile`, **exactement le code du jeu** (R-830) ;
            plafonds tirés du registre (`assets.max_source_bytes`), `asset_id`
            et `source_hash` en FNV-1a 64 (mêmes vecteurs que `name_hash`),
            compilation déterministe (T-213). Références voisines lues à côté de
            la source, remontées et chemins absolus refusés (`sibling_path`).
      - [x] `inspect <file.a3d>` : en-tête, sections, et table des nodes décodée
            (noms, ADR-110), par `A3dFile` + `decode_nodes`.
      - [x] analyse d'arguments écrite à la main (aucune dépendance ajoutée,
            R-2300) ; `help` ; mésusage en code 2, échec de traitement en 1.
      - logique dans la bibliothèque `ax_cli`, testée sans disque ; le binaire
            n'ajoute que les I/O. 20 tests (T-580), essai de bout en bout
            `compile`→`inspect` concluant. `cargo test --workspace` vert.
      - **Reste dû** : `deform` et `replay` (C-28, C-41, C-42, M6). `diff`,
        `lod`, `validate`, `bench-asset` et `--options` sont faits : voir
        « Clôture de M2 ».
- [ ] **C-70 — API publique `axion-api`** (M2). Module Gradle `axion-api`,
      publié seul, sans dépendance à l'implémentation ni au natif (R-1750) ;
      dépend des types Minecraft/JOML qu'il expose. `gradlew :axion-api:build`
      vert, lint R-001 vert.
      - [x] **Tranche 1 — surface d'assembly et de dommage** (§23.2). 40 types.
            Décision de Killian (2026-09-13) : ce que le §23.2 spécifie est
            transcrit fidèlement ; les types seulement nommés sont déclarés en
            interfaces `@Stable` vides, documentées « complétées par C-xx », pour
            que la façade compile sans rien inventer.
            - façade `AxionApi` (accès par `ServiceLoader`, sans point d'entrée
              mutant, R-1750) ; `Assembly`, `AssemblyService`, `DamageService`,
              `ImpactSpec` (+`Builder`, validé/borné R-1762), vues `PartView`,
              `StructureView`, `SurfaceView`, `DeformationView`, `Socket` ;
            - annotations `@Stable`/`@Experimental`/`@Internal` (R-1752, aucun
              `@Internal` employé) ; enums `PartStage`, `QualityLevel`,
              `ImpactFlag`, `RepairLevel` ; records `ApiVersion`, `Transform`,
              `DefinitionRef` ;
            - chaque méthode documente effet, thread, coût et échec (R-1754) ;
              nullabilité en prose (pas d'annotation `@Nullable` externe).
      - [x] **Tranche 2** : les 18 événements du §23.2 (`AxionEvent` +
            `AssemblySpawnEvent`…`DegradationEvent`, interfaces `@Stable`) et
            l'abonnement typé de `EventBus`
            (`subscribe(Class<E>, Consumer<E>)` rendant un `Subscription`
            révocable ; R-1760/R-1761 documentés). Comme en tranche 1
            (décision de Killian), les types seulement nommés sont minimaux ;
            leurs accesseurs s'ajoutent de façon compatible (R-1751) à mesure
            de leurs composants. `:axion-api:build` vert, lint R-001.
      - [ ] **Tranche 3** : à mesure de leurs composants, la surface des
            services seulement nommés (physics, deformation, attachments,
            vehicle, animation…) et les accesseurs des événements. Ajouts
            compatibles en 1.x (R-1751).
      - **Note** : la CLI/Gradle passent par un JDK ; seul un JDK 21 est
        provisionné (`~/.gradle/jdks`), employé comme lanceur.
- [ ] **C-72 — Harnais de benchmarks** (M2 ; rouvert le 2026-10-15 par l'audit de la DoD :
      R-2250 sans job CI, tranche 10+ ouverte). Crate `ax-bench`. La
      plupart des B-xx (physique, rendu, véhicules, animation, particules,
      déformation) visent des sous-systèmes de M3/M6 ; le harnais ne mesure
      pas ce qui n'existe pas et n'inscrit aucun benchmark vide (R-001).
      - [x] **Tranche 1 — fondation** : format de résultat schéma 2 (PARTIE
            30.4), capture de plateforme, statistiques normatives
            p50/p95/p99/min/max/écart-type (rang le plus proche, PARTIE 30.3),
            archivage sous `benchmarks/results/` refusant toute provenance
            incomplète (R-2230, R-2231) ; version du harnais dans `config`
            (ADR-111). Une seule dépendance, `serde_json`, déjà dans l'arbre
            via `tools/codegen` (NOTICE inchangé). 21 tests, clippy et
            cargo-deny verts.
      - [x] **Tranche 2** : `criterion` (R-2240, `default-features = false`)
            et les benches des composants mesurables en Rust pur — B-02
            (scene graph, propagation vs nombre de nodes, `iter_batched` sur
            un graphe tout-sale) et B-09 (compilation d'asset, cube et
            grilles générées). `cargo bench` exécute les deux ; vérifiés en
            mode `--test`. B-07 (aller-retour FFI) exige un JVM pour mesurer
            la traversée → benchmark JMH, reporté en tranche 3. criterion et
            son arbre validés par cargo-deny ; NOTICE régénéré (84 → 102
            paquets).
      - [x] **Tranche 3** : chaîne de non-régression Rust complète. Primitif
            de mesure schéma 2 (`measure`, méthodologie PARTIE 30.3, horloge
            injectable donc testable), comparateur p95 (`compare_p95`, seuil
            20 %, R-2251 ; jamais entre harnais différents, ADR-111),
            `latest_baseline`, module `cases` partagé entre benches et
            coureur, et binaire `bench-ci` qui mesure le sous-ensemble rapide
            (R-2250), archive si la provenance est complète (R-2231) et bloque
            sur régression. Boucle archive→comparaison vérifiée de bout en
            bout. 34 tests, clippy et fmt verts ; aucune dépendance externe
            nouvelle.
      - [x] **Tranche 4** : `tools/bench/` (PARTIE 33 : « harnais,
            agrégation, comparaison »). Outil Python `bench.py` — `check`
            (provenance R-2231 des résultats archivés), `summary`, `compare`
            (p95, seuil 20 %, R-2250/R-2251) — lisant le schéma 2 quel que
            soit le harnais producteur, avec la même comparaison que
            `ax-bench::regress` (ADR-111). 16 tests ; vérifié sur les
            résultats réels de `bench-ci`.
      - [x] **Tranche 5** : JMH côté Java (R-2240) en scope test (arbre figé,
            `src/test/java`, « tests seulement », jamais embarqué dans le
            JAR). `B07FfiRoundtrip` mesure l'aller-retour FFI vide via
            `NativeBridge.nativeAbiVersion()` (point d'entrée existant, sans
            toucher l'ABI) ; tâche Gradle `jmh` chargeant la lib native depuis
            `AXION_NATIVE_DIR` (variable d'env, robuste aux espaces du chemin
            du dépôt). Vérifié : compile, tourne (~5,6 ns/op sur le natif
            réel), tests existants intacts.
      - [x] **Tranche 6** : pont sortie JMH → schéma 2 (`bench.py
            import-jmh`). Convertit le JSON de JMH (`-rf json`) en résultats
            schéma 2 archivés sous la même disposition qu'`ax-bench` :
            identifiant `B-xx` déduit du nom de classe, échantillons des
            `rawData`, provenance (commit, date, machine) en argument
            (R-2231), stats au rang le plus proche comme le crate. JMH
            rejoint `summary`/`compare` : tous les harnais alimentent un seul
            format. 26 tests ; vérifié sur la vraie sortie JMH de B-07.
      - [x] **Tranche 7** : B-07 facette « coût par élément en lot »
            (`B07FfiBatch`). Mesure le transfert d'un lot de N éléments par le
            tampon partagé (init contexte → acquire SIM_IN → écriture →
            release), `@Param` sur N ; vérifié sur le natif réel (64→254 ns,
            1024→521 ns) et scale. `tools/bench` rendu param-aware :
            archivage suffixé par les paramètres, `summary`/`compare`
            regroupés par (benchmark, plateforme, paramètres) — les deux
            facettes de B-07 coexistent sans se comparer l'une à l'autre.
            30 tests ; import des deux facettes vérifié.
      - [x] **Tranche 8** : harnais en jeu — sous-commande `/axion bench
            <scénario>` (C-71/C-72) et scénario `ffi`. `BenchRunner` mesure
            l'aller-retour FFI **par lot** (temps d'un lot / taille), ce qui
            passe sous la résolution de `nanoTime` (~100 ns) et rejoint le
            ~5 ns de JMH B-07 — là où la calibration de démarrage (R-330,
            `nanoTime` par appel) bute sur le plancher du timer. Refuse si le
            natif n'est pas prêt. Compile, `BenchRunnerTest` vert, tests
            axion-mod intacts. Constat du test en jeu : `/axion status`
            affichait 100 ns par cet artefact de timer.
      - [x] **Tranche 9** : sortie schéma 2 du harnais en jeu — `/axion bench
            ffi --json <nom>` écrit un résultat schéma 2 sous `<gameDir>/axion/bench/`
            (un nom simple, depuis le 2026-10-15 : un chemin libre, au niveau de
            permission 2, laissait écraser n'importe quel fichier) (`SchemaTwoWriter`,
            Gson, provenance en jeu : os, cpu via `PROCESSOR_IDENTIFIER`,
            cœurs, JVM ; stats au rang le plus proche) lisible par
            `tools/bench`. Le harnais est marqué `config.harness =
            axion-ingame`, et `tools/bench` rendu **conscient du harnais**
            (archivage + `summary`/`compare` groupent par harnais) : la
            mesure en jeu de B-07 (~8 ns) ne se compare jamais à celle de JMH
            (~5 ns). 34 tests Python, 2 tests Java ; compile et suite
            axion-mod vertes.
      - [ ] **Tranche 10+** : scénarios en jeu à monde déterministe + entrées
            scriptées (tick complet B-16, frame B-17…) ; benches restants à
            mesure que leurs composants (physique, rendu, déformation…)
            arrivent.
- [ ] **C-50 — Axion Entity** (M2). Livrable : `/axion spawn` crée une
      AxionEntity persistante avec rendu de debug. Décisions de Killian du
      2026-09-13 : **hitbox provisoire d'un bloc** jusqu'à M3 (R-702 avec l'AABB
      physique ; la boîte de l'asset n'atteint pas Java sans étendre l'ABI) ;
      **rendu de debug = hitbox vanilla (F3+B) + libellé** de la definition,
      affiché seulement quand les hitbox le sont (C-67 et ses overlays en M3).
      - [x] `EntityType` unique `axion:assembly` (`AxionEntities`), `AxionEntity`
            hors de `LivingEntity` et `VehicleEntity`, `tick()` sans physique
            (R-700, R-701).
      - [x] NBT de §22.2 : `axion:v` (2) et `axion:def` (empreinte FNV-1a 64 de
            l'identifiant, `DefinitionIds`, mêmes vecteurs que `name_hash` en
            Rust), toute autre clé `axion:*` recopiée à l'identique ; definition
            inconnue ou version autre que 2 → inerte et intacte (R-704, R-1710,
            `AssemblyBinding`) ; collision d'empreinte : les deux definitions
            refusées (`E-3010`).
      - [x] données d'apparition : definition et état inerte, chaîne bornée
            comme toute chaîne réseau (R-703, pour ce qui existe).
      - [x] `/axion spawn <definition> [pos] [nbt]` (construite comme
            `/summon`), `/axion remove <selector>` (AxionEntity seulement),
            plafond R-811 (`AssemblySpawns`), journalisation R-810.
      - [x] rendu client : libellé de la definition, « inerte » le cas échéant
            et « hitbox provisoire », seulement quand les hitbox vanilla sont
            affichées ; classe abonnée pour le client seul.
      - 11 tests JUnit (T-400..T-404), suite Java à 172.
      - **Non vérifié en jeu** : aucun lancement de serveur ni de client n'a
        encore montré l'entité, sa sauvegarde ni son libellé. À faire avant de
        cocher le composant, avec un datapack contenant une definition.
      - Reste dû : assembly native créée par C-40 (M3), R-702 AABB physique
        (M3), persistance complète C-52 (M4), R-705 dégâts → `ImpactDesc` (M6),
        état des parts et empreinte de déformation dans R-703 (M6-M7).
      - [x] **R-702 — emprise physique courante → hitbox** (ADR-120, ratifié le
            2026-10-02). Constat en jeu (T2c) : après une bascule, la hitbox 1×1 ancrée
            à l'origine du corps flotte d'un demi-bloc à côté du cube.
            - [x] **T-a** `[EFFORT MAX]` — `BodyBounds` (24 o, relatif à la position,
                  axes du monde) dans `ax-model` + test de disposition ; calcul dans
                  `ax-physics` depuis la **pose rapportée** (pas le cache des colliders,
                  que R-181 peut laisser en retard d'un pas), même parcours que les
                  états ; dépôt dans `SIM_OUT` après `BodyState[]`, `schema_version` 1
                  écrit par `axion_buffer_acquire` ; test d'ABI ; lecture Java (JNI réelle).
                  Fait (2026-10-02) : emprise calculée sous la seule rotation du corps
                  (aucune soustraction, précision gardée loin de l'origine) ; 12 tests Rust
                  (disposition, appariement, orientation, union, pose restaurée R-181,
                  précision, emprise incalculable, ABI de bout en bout), dont deux prouvés
                  discriminants (la variante cache + soustraction les fait échouer) ;
                  `SIM_OUT_SCHEMA` généré ; Java : `BodyBounds`, `CollectResult.bounds`,
                  lecture conditionnée au schéma, JNI réelle. cargo 703 verts, clippy/fmt
                  propres, Java 264 verts.
            - [x] **T-b** — `AxionEntity.makeBoundingBox()` depuis l'emprise, contrôle
                  (finie, min ≤ max, ±1024), pont client `VECTOR3` × 2 interpolé, libellé
                  « provisoire » retiré à la première emprise ; vérifié en jeu (F3+B).
                  **Observé en jeu (2026-10-02)** : la hitbox englobe le cube dans toutes
                  ses poses, sans décalage après bascule ; la visée l'accroche (libellé
                  de debug « — visée », la ligne « Targeted Entity » de F3 étant réservée
                  aux entités vivantes). Arrêt du natif « code 0 ». Java 266 verts.
            - Hors portée, nommé : corps statiques (boîte provisoire), grandes assemblies
              (marge de recherche d'entités vanilla : 2 blocs X/Z, 4 en Y).
- [ ] **C-27 — Definitions data-driven** (M2). Périmètre décidé par Killian le
      2026-09-13 : **definitions seules** ; transfert au natif et format
      `CompiledDefinition` reportés en M3, avec leur premier consommateur (pas
      d'extension d'IF-01 en M2) ; les cinq autres familles viennent avec leurs
      composants (M3 à M5) ; la synchronisation serveur → client avec C-51 (M4).
      Lecture du schéma 1 fixée par `docs/decisions/ADR-109.md` : le §23.4 est
      un exemple, sans défauts ni casse ni graphie de `kind` écrits.
      - [x] **Tranche 1 — chargement.** Paquet `dev.axion.definition`, sans
            Forge ; 15 tests JUnit (T-280, T-281), suite Java à 144.
            - JSON strict construit jeton par jeton : `JsonParser` de Gson est
              permissif (commentaires, clés sans guillemets, **dernière de deux
              clés identiques gardée en silence**). Refusés : clé en double,
              contenu après la racine, BOM, UTF-8 invalide, imbrication au-delà
              de 64, nombre hors de la plage d'un double ; nombres gardés exacts.
            - `schema` absent ou non entier `E-7001`, autre que 1 `E-7003` ;
              `asset` `<ns>:<chemin>` vérifié contre les modèles découverts ;
              `kind` en `snake_case`, `vehicle` refusé si `modules.vehicles`
              est désactivé.
            - refus individuel nommé avec chemin JSON (R-580) ; identifiant
              `<ns>:<chemin>` ; empreinte SHA-256 de la registry, indépendante
              de l'ordre des packs (pour R-1640).
            - écouteur de rechargement après celui des modèles ; la registry est
              remplacée d'un bloc.
            - **non vérifié en jeu** : le chargement réel sur un serveur reste à
              observer au prochain lancement.
      - [x] **Tranche 2 — structure et références internes.** 12 tests JUnit
            (T-282, T-283), suite Java à 156. Précisions 10 à 16 de l'ADR-109.
            - schéma décrit **comme une donnée** (`SchemaNode`, `SchemaOne`) :
              le même arbre servira à publier `definition-1.json` (tranche 4),
              au lieu d'une seconde transcription qui divergerait ;
            - clés inconnues refusées hors `custom` ; objets renvoyés ailleurs
              (`powertrain`, `particles`, `procedural`…) remplis selon leur
              section ; `on_part_disabled` exclu, faute d'emplacement écrit ;
            - listes fermées C-34, DM-11, DM-14, DM-16, C-53, R-1170, A.4 ;
              plages et règles **identiques au validateur d'asset** (masse de
              part, fractions, quatre capacités > 0, liaison entre parts
              distinctes) ;
            - plafonds R-190 et C-22 en `E-3050`, le reste en `E-7001` ;
            - toutes les fautes d'une definition rendues en un seul refus,
              dans l'ordre du document ;
            - références internes résolues (bodies, joints, roues, parts,
              liaisons, zones, sièges, sockets, animations, particules), cycles
              de zones parentes refusés ; sources de l'ANNEXE A.4 analysées et
              leurs noms résolus. Nodes, meshes et régions : forme seulement,
              résolution en tranche 3.
      - [x] **Tranche 3 — noms dans la section `NODE`** (`docs/decisions/ADR-110.md`).
            Périmètre révisé par Killian le 2026-09-13 : la **résolution des
            noms d'asset** désignés par une definition (nodes, meshes, régions,
            clips, os, colliders) se fera **côté natif en M3**, à la
            transmission de la definition. Un lecteur A3D Java aurait doublé un
            analyseur de données hostiles pour ne résoudre que les nodes, les
            autres catégories n'existant dans l'asset qu'en M3.
            - `NODE` : `u32 count`, `u32 names_size`, nodes sur **80 octets**
              (l'écrivain de M1 en écrivait 76, sans le remplissage de fin :
              illisible en place malgré R-881), références de noms, noms UTF-8 ;
            - nom et empreinte liés : encodeur et décodeur refusent une
              empreinte qui n'est pas celle du nom ; décodeur borné avant
              allocation (R-901), `E-3007` ; fuzzé par `a3d_reader` ;
            - `name_hash` (FNV-1a 64) déplacé dans `ax-model` ; nodes OBJ et
              STL enfin hachés ; positions des champs de `NodeDesc` figées ;
            - **défaut corrigé** : un node glTF sans nom entrait dans la règle
              d'unicité de C-22 sous le nom « node », si bien que deux nodes
              sans nom faisaient refuser un glTF valide ;
            - `COMPILER_VERSION` passe à 5. 456 tests Rust.
      - [x] **Tranche 4 — schéma publié** (R-1783). 5 tests JUnit (T-284),
            suite Java à 161. **La part M2 de C-27 est terminée** ; la case du
            composant reste ouverte pour ce qui attend M3 (ci-dessous).
            - `docs/schema/definition-1.json`, JSON Schema 2020-12, **rendu**
              depuis l'arbre du validateur (`SchemaExport`), jamais écrit à la
              main : un test échoue dès que le fichier en diffère. Régénérer :
              `./gradlew :axion-mod:test --tests
              dev.axion.definition.PublishedSchemaTest -Daxion.schema.update=true` ;
            - ce que JSON Schema n'exprime pas (unicité des noms, références,
              cycles, module `vehicles`) en annotations `x-axion-*`, vérifié par
              AXION ; expression des sources procédurales testée contre la
              grammaire du vérificateur ;
            - la CI juge **toute** definition `data/<ns>/axion/definitions/**`
              du dépôt (hors `build`, `target`, `run`…) avec le validateur. Le
              dépôt n'en contient aucune aujourd'hui : les cinq exemples de
              R-1790 (T-630..T-634) seront jugés dès leur ajout. Aucun
              validateur JSON Schema tiers ajouté (§32.4, ADR-109 point 17).
            - piège noté : `JsonObject.isEmpty()` n'existe pas dans le Gson de
              Minecraft 1.20.1 ; `size()` à la place.
      - Reste dû hors M2 : `CompiledDefinition` et fonction d'ABI (M3, ADR) ;
        résolution des noms d'asset (M3, natif) ;
        `physics_materials`, `block_materials` (M3 ; `collision_groups` fait le
        2026-10-16, ADR-132 A1),
        `wear_profiles`, `repair_rules` (M5) ; synchronisation (C-51, M4).
- [x] **C-71 — Commandes.** Les branches dont les composants existent.
      `/axion status`, `/axion metrics [export]`, `/axion assets list | info
      <chemin> | reload`, `/axion config get <clé>`. Vérifiées sur un serveur
      réel.
      - `assets list` groupe par état plutôt que d'énumérer : sur un pack
        fourni, la liste complète dépasse ce qu'un chat peut montrer, et c'est
        la répartition qui dit si quelque chose ne va pas. Les refusés sont
        nommés — ce sont eux qu'on cherche en tapant la commande ;
      - `assets info` dit l'état, le format, la clé et les deux tailles. Un
        chemin inconnu est **nommé** plutôt que rendu « introuvable » : sur un
        pack fourni, c'est presque toujours une faute de frappe ;
      - `assets reload` force la recompilation, cache compris, et remet à zéro
        le drapeau de journalisation — une recompilation demandée expressément
        ne doit pas rester muette sur ce qui cloche. Commande mutante, donc
        **journalisée avec son auteur** (R-810) ;
      - `config get` distingue une option inconnue d'une valeur vide : les deux
        se ressemblent, seule la première se corrige.

      **Les autres branches attendent leurs composants** : `spawn`, `sim`,
      `damage`, `deform`, `repair`, `attach`, `debug`, `render`, `bench`,
      `defs`, `diag dump` et `compat`. Les écrire maintenant produirait des
      commandes qui ne pilotent rien, ce que R-001 interdit.

      `compat` a désormais sa moitié locale : C-16 sait dire l'empreinte de
      configuration et l'appartenance à la matrice. Il lui manque l'autre
      moitié — l'empreinte **distante** et le mode négocié —, qui vient avec le
      handshake de M4. Ce que la commande dirait aujourd'hui d'un mode de
      réplication serait une supposition, et 5.12bis la veut affichée avec sa
      cause. Exposer `det_profile` par la frontière native se fait donc avec le
      composant qui le consomme, pas avant.

### Fuzzing de la chaîne d'assets (R-903, T-680..T-682)

- [x] **Quatre cibles et leur corpus versionné.** `fuzz/`, workspace à part :
      `cargo-fuzz` exige une chaîne `nightly` et un désinfecteur, et l'inclure
      au workspace principal ferait échouer `cargo test --workspace` sur la
      chaîne épinglée — celle dont la matrice déterministe de C-16 dépend.
      - `a3d_reader` — le nom vient de R-903, qui le donne explicitement ;
        l'arborescence de la PARTIE 33 écrit `a3d` dans une énumération
        abrégée, et l'exigence numérotée l'emporte. C'est la cible qui compte
        le plus : le lecteur A3D est le seul composant qui lit un fichier
        **fourni par un tiers** et en tire des tailles, des décalages et des
        longueurs de décompression ;
      - `gltf`, `obj`, `stl` pour les importeurs (T-680) ;
      - `packets`, `impacts`, `deform_snapshot` et `nbt` attendent leurs
        décodeurs, en M4 et M6. Une cible sans sujet passerait au vert sans
        rien chercher ;
      - **entrées prises brutes**, sans structure dérivée d'`arbitrary` : c'est
        ce qui fait qu'un vrai fichier déposé dans `corpus/<cible>/` est une
        graine telle quelle. Une entrée structurée lirait ses longueurs depuis
        la fin du tampon, et un `.gltf` n'y désignerait plus un document.
- [x] **Deux paniques trouvées dès la première campagne de contrôle**, toutes
      deux dans des analyseurs **tiers**, toutes deux atteignables depuis un
      pack de contenu, toutes deux corrigées par une vérification préalable dans
      notre code.
      - `gltf` 1.4.1 — `read_indices()` atteint un `unreachable!()` dès que le
        `componentType` de l'accesseur d'indices n'est ni `U8`, ni `U16`, ni
        `U32`. Un fichier déclarant `5122` (`SHORT`, signé) suffit, et un
        exportateur qui confond `5122` et `5123` en produit un que tous les
        autres champs rendent plausible. `import_gltf` vérifie désormais le type
        avant toute lecture — refuser est **conforme à glTF 2.0**, qui n'admet
        que des entiers non signés pour des indices ;
      - `tobj` 4.0.5 — `attempt to multiply with overflow` : le contrôle de
        bornes s'écrit `vn * 3 + 2 >= normal.len()`, le produit étant calculé
        **avant** la comparaison. Un indice négatif de `-21` avec une seule
        normale déclarée donne `1 - 21 = -20`, qui devient un `usize` immense.
        `import_obj` valide désormais chaque indice de face contre les comptes
        déclarés, à côté de la passe qui vérifie déjà les `mtllib` ;
      - les deux paniques étaient **contenues** — le pool de jobs et la
        frontière FFI les captent —, mais un asset qui doit être refusé se
        refuse ; il ne panique pas. R-903 ne tolère rien d'autre.
      - Les deux entrées fautives sont versées au corpus comme graines de
        régression, et chacune a son test nommé : le corpus dit « ne panique
        pas », le test dit « refuse pour la bonne raison ».
      - **Les deux sont des mutations de mes propres graines.** Le fuzzer est
        parti de `triangle.gltf` et de `mtllib-indices-negatifs.obj`, et a
        trouvé en moins de dix minutes. C'est la démonstration que R-903
        attendait d'un corpus versionné.
- [x] **Un filet au point de délégation**, après que corriger panique par
      panique se soit révélé sans fin. Deux campagnes de dix minutes ont donné
      **quatre** paniques, à quatre endroits, dans deux dépendances — et chaque
      correctif en a découvert un suivant.
      - `catch_parser_panic` enveloppe les trois analyseurs tiers et rend
        `ImportError::ParserPanicked`. Même code `E-3050` que les autres refus,
        aucun code inventé (ADR-102) ; c'est la **variante** qui distingue.
      - La distinction porte tout le dessin : en production l'asset est refusé
        proprement, et **en fuzzing les cibles échouent dessus**. Sans elle, le
        filet rendrait les paniques invisibles au fuzzer, et R-903 n'aurait plus
        de moyen de les constater. Le filet protège le joueur sans aveugler
        l'outil.
      - Les vérifications préalables restent : elles sont conformes au format,
        donnent un diagnostic précis, et évitent d'avoir à compter sur le filet.
        Mais reproduire chez nous tous les invariants internes de deux
        analyseurs reviendrait à les réécrire, et cette réécriture dériverait à
        la première mise à jour.
- [x] **Troisième panique de `gltf` 1.4.1**, trouvée par la campagne planifiée du
      2026-10-04 après 110 538 027 exécutions : `binary.rs:252`,
      `header.length as usize - Header::size_of()` déborde quand l'en-tête GLB déclare
      une longueur inférieure à 12 octets (entrée de 23 octets,
      `Z2xURkZ7FwAAAAAAAAAAAEpTT05leHQ=`). Retenue en production par
      `catch_parser_panic` ; la cible échoue dessus, comme prévu. **Corrigée à la racine** :
      `json_text` vérifie la version (2) et la longueur totale de l'en-tête GLB — entre
      les vingt octets des deux en-têtes et la taille du fichier — avant que `gltf` ne
      la lise. Graine `regression-glb-longueur-courte.glb` ; cinq tests nommés, dont
      l'entrée exacte et un GLB conforme toujours accepté ; vérifié par mutation : sans
      les gardes, trois tests échouent. Les sept GLB réels du contenu de développement
      annoncent tous la version 2 et leur taille exacte.
- [ ] **Trois bugs à rapporter en amont.** Les cinq paniques sont des défauts
      de bibliothèque, pas de leur usage :
      - `gltf-json` 1.4.1 indexe `root.accessors[…]` avec un indice venu du
        document, **sans vérifier la borne** — dans son propre code de
        validation. Seul cas des quatre qui n'a **pas** de correctif racine chez
        nous : le détecter exigerait de réanalyser le JSON avant la
        bibliothèque. Il est retenu par le filet et gardé par un test nommé ;
      - `gltf` 1.4.1, `binary.rs:252` : `Header::from_reader` ne valide que le nombre
        magique, puis `from_slice` soustrait 12 à la longueur annoncée sans garde ;
      - `tobj` 4.0.5, deux fois : `vn * 3 + 2 >= normal.len()` calcule le produit
        avant de comparer, et `parse_float3` fait `.try_into().unwrap()` sur un
        `Vec` qu'il vient de collecter — `Ka 0.0 0.0` suffit.
- [x] **Le corpus est rejoué sans `nightly`**, par
      `crates/ax-asset/tests/corpus_fuzzing.rs`, sur les quatre plateformes et à
      chaque exécution de la CI. Il vérifie deux choses qu'une campagne ne
      vérifie pas : qu'aucune graine ne fait paniquer un lecteur **maintenant**
      plutôt qu'à la prochaine campagne, et qu'au moins une graine par cible est
      encore **acceptée**. Une graine qu'un changement de code ferait refuser
      d'emblée cesse d'être un point de départ, et le fuzzer repartirait de rien
      sans que rien ne le dise. Vérifié par mutation : un octet ajouté à la
      graine glTF fait échouer le test.

### Intégration continue (PARTIE 34.3)

- [x] **Chaîne de CI.** `.github/workflows/ci.yml`, cinq jobs. La
      correspondance avec la liste de 34.3 est écrite dans l'en-tête du
      workflow, y compris pour les jobs absents et la raison de leur absence.
      - `lint-rust`, `lint-no-fiction`, `deps` et `build-and-test` tournent sur
        chaque push et chaque PR ; `build-and-test` enchaîne `gradlew build`,
        donc `codegen` (T-005), la suite JUnit — T-007, T-014, T-020..T-023,
        R-2392 — et `validateJar` ;
      - la **matrice de plateformes** ne tourne que sur `master` et sur
        déclenchement manuel. Le dépôt est privé : une minute macOS en compte
        dix, et la matrice complète coûte environ 250 minutes facturées quand
        les jobs Linux en coûtent quinze. Un `workflow_dispatch` permet de la
        décocher ;
      - elle couvre les quatre configurations de la matrice de validation
        déterministe que GitHub sait fournir, et y rejoue les vecteurs d'or
        (R-513). Linux aarch64 en est absent : « best effort » selon 34.2, et
        aucun runner ARM sur le plan de ce dépôt — un job qui attend un runner
        inexistant n'échoue pas, il attend ;
      - `lint-no-fiction` était le seul lint sans garde-fou : T-014 couvre déjà
        INV-01 côté Java **et** côté Rust, `pas_de_pool_global.rs` couvre R-470.
        Le script s'exclut du balayage — il contient les motifs qu'il traque —
        et bouche ce trou par un autotest à deux listes, écrites indépendamment
        des expressions régulières. Vérifié par mutation dans les deux sens.
- [x] **Matrice déterministe rejouée et archivée (R-516).** **Quatre
      configurations sur cinq** sont validées : `x86_64-windows-msvc`,
      `x86_64-linux-gnu`, `aarch64-macos-none` et `x86_64-macos-none`. Les mêmes
      10 000 cas produisent les **mêmes bits** sur trois systèmes, trois libc et
      **deux architectures** — un binaire ARM/NEON calcule au bit près ce que
      calcule un binaire x86-64/SSE2 sous MSVC, subnormaux compris. Registre :
      [`docs/spec/MATRICE-DETERMINISTE.md`](../docs/spec/MATRICE-DETERMINISTE.md).
      Seule `aarch64-unknown-linux-gnu` reste non validée, faute de runner ARM
      sur le plan de ce dépôt ; elle est « best effort » en 34.2.
      - `MatrixEntry` porte désormais un drapeau `validated`, et
        `is_in_validation_matrix()` ne rend `true` que pour une ligne rejouée.
        R-516 est explicite : « une configuration non validée n'est jamais
        déclarée déterministe, **même si elle passe en pratique** ». Le code
        déclarait `aarch64-unknown-linux-gnu` sans qu'elle ait jamais été
        rejouée ;
      - `x86_64-apple-darwin` n'a pas pu être rejouée : le job demandait
        `macos-13`, que GitHub a retiré de ses runners standard. Une étiquette
        retirée ne produit **aucune erreur** — le job reste en file jusqu'au
        délai de six heures. Quarante-six minutes sans runner, là où les trois
        autres plateformes finissaient en moins de huit. Diagnostiqué par une
        sonde jetable comparant les étiquettes côte à côte ; `macos-15-intel`
        obtient un runner en moins de trente secondes.
- [x] **Trois défauts que seule la CI pouvait révéler**, tous corrigés avant
      qu'elle ne tourne :
      - `gradlew` était en mode `100644`. Le dépôt étant né sous Windows, git
        n'a jamais enregistré son bit d'exécution ; `gradlew.bat` masquait le
        problème. Le premier runner Linux aurait répondu « Permission denied » ;
      - `cargo deny check` n'avait **jamais** été exécuté, faute d'outil
        installé et de CI. Il échouait sur `wildcards = "deny"` : les crates
        internes se référencent par chemin, sans version. Réglé par
        `allow-wildcard-paths`, qui exige des crates privés — d'où le
        `publish = false` du workspace, correct en soi puisque rien de tout
        cela n'a vocation à partir sur un registre ;
      - `repository` désignait `github.com/JLSkyzer/axion-engine`, qui n'existe
        pas. L'adresse fausse voyageait dans les métadonnées de chaque crate.


### Definition of Done de M1

Prononcée le 2026-10-04, sur décision de Killian. Acceptance du CDC (PARTIE 37.2) :
`sed -n '7193,7201p' docs/spec/AXIONENGINE_Cahier_des_Charges_v1.0.md`

- [x] **Fixtures compilées, golden files stables.** T-590 relit le fichier de
      référence v1.1 et ceux des compilateurs 6 et 7 ; T-591 le reproduit à l'octet ;
      T-226 tient la chaîne bout à bout.
- [x] **Asset corrompu refusé.** T-253, vingt-deux tests : en-tête et magic, CRC vu
      avant toute décompression (R-882), fichier tronqué et section hors bornes
      (R-900), tailles annoncées bornées (R-901), décompression bornée (R-902),
      versions (R-890, R-891).
- [x] **Fuzzing 1 h sans incident.** `a3d_reader`, `obj`, `stl` : run 34648731184
      (2026-09-12). `gltf` : l'heure locale du 2026-09-12 ne couvrait plus l'import
      élargi par C-26 ; un contrôle de dix minutes (run 37154496478) y a trouvé une
      panique — indices déclarés `VEC4` —, corrigée par `b46900e` ; puis une heure
      sans incident sur le code corrigé, 89 511 527 exécutions (run 37155887128,
      2026-10-03). Campagne nocturne d'une heure par cible depuis le 2026-10-03.
- [x] **Vecteurs d'or verts sur les plateformes de CI.** `det-vectors` sur
      Windows x86_64, Linux x86_64, macOS ARM et macOS Intel, à chaque push depuis le
      passage du dépôt en public (run 37156055227 du commit `8c1aa2b`).
- [x] **Tests du jalon présents.** Vérifié **mécaniquement** : `MilestoneTestsCoveredTest`
      compte M1 (R-2392). Il ignorait la convention `fn tNNN_` des tests Rust — quinze
      identifiants paraissaient manquer, tous avaient leurs tests — ; il la lit
      désormais, et deux tests mal étiquetés ont été renommés (`b21f517`).
- [x] **Suites vertes.** CI GitHub verte sur la matrice ; CI locale verte.

Réserves, portées en dette et non masquées :

- **`aarch64-unknown-linux-gnu` jamais rejouée** (34.2, « best effort, non
  bloquant »). GitHub propose des runners ARM Linux aux dépôts publics : à vérifier,
  puis à ajouter à la matrice.
- **C-12** : la granularité adaptative (R-473) est testée sur des durées simulées,
  mais `Granularity` n'est pas branchée dans `JobSystem` ; le plafond de workers selon
  le côté (R-471) attend IF-01 pour être câblé à l'initialisation ;
  `t171_un_budget_nul_vaut_absence_de_deadline` contredit « tout travail a une
  deadline » — à examiner.
- **C-21** : R-530 et R-532 sont testés sous T-228 et T-272, numéros hors de la
  fiche ; « refusée sans lecture complète » (R-533) n'est prouvé que par le contrôle
  préalable de `mod.rs`.
- **C-24** : aucune migration réelle (format v1.1 unique) ; R-892 (invalidation du
  cache) et R-883 sans test ; la recompilation de R-882 et R-890 n'est pas testée au
  niveau du conteneur.

---

## Clôture de M2 (décidée le 2026-10-13)

La Definition of Done de M2 n'avait jamais été vérifiée : M3 a démarré le 2026-09-19, avant
même la clôture de M1. Premier état, le 2026-10-13 : tous les tests de M2 sont portés sauf
T-630..T-634 ; l'acceptance (LOD, optimizer déterministe, cache, CLI identique au jeu, API)
est tenue par ce qui existe.

- [x] **T-630..T-634 — option A d'[ADR-134](../docs/decisions/ADR-134.md)** (Killian, 2026-10-13) :
      les cinq definitions de R-1790 embarquées sous `data/axion/axion/definitions/example/`,
      chargées si `content.examples` (défaut `false`), validées sans faute ; un test par exemple.
      - [x] `content.examples` au registre de configuration (R-430, `CONFIGURATION.md` régénéré) :
            amendement A2 de l'ANNEXE A.3 (Killian, 2026-10-14), `axion-common.toml` `[content]`
            `examples = false`, imposée par le serveur (R-1830) ; une definition sous
            `axion:axion/definitions/example/` n'est chargée que si elle vaut vrai, ignorée sans refus
            sinon (`DefinitionRegistry.EXAMPLES`, test rouge sans le filtre).
      - [x] cinq modèles 3D réels, faits dans Blender avec Killian le 2026-10-16, source
            `src/devcontent/blender/exemples_r-1790.blend`, GLB sous
            `data/axion/axion/models/example/` : `crate` (caisse, couvercle), `barrier` (glissière
            en W, deux poteaux, un collider par part), `winch_rope` (socle, tambour et câble
            centrés sur l'axe, manivelle, socket `sortie_cable`, crochet), `flag` (tissu 24 × 18 de
            rôle `particle_set`, deux `cloth_anchor`, mât en capsule), `buggy` (châssis et arceau,
            carrosserie, capot sur sa charnière, siège, volant, socket `attelage`, quatre roues ;
            avant en +Z glTF, gauche en +X). Exportés depuis une scène temporaire : Blender 5.2
            exporte aussi les propriétés système de la scène (celle de l'addon MCP). Aucune région
            de déformation déclarée : C-28 les génère (R-913), leurs réglages sont de la M6.
      - [x] cinq definitions (schéma 1, sections des systèmes à venir comprises : parts, liaisons,
            roues, groupe motopropulseur, corde `server_simple`, tissu `visual`), puis T-630..T-634
            en deux moitiés qui tournent partout : `ExampleDefinitionsTest` (embarquée, ignorée sans
            `content.examples`, validateur du schéma 1 sans faute, noms désignés présents dans le
            GLB) et `ax-cli/tests/example_models.rs` (compilation du jeu sans avertissement,
            rechargement, rôles et colliders). La tâche `test` ne dépend pas de `buildNatives` : un
            JUnit natif aurait été sauté en CI. `validateJar` exige les cinq, seules, avec leur
            modèle (R-1790). Mutations : champ inconnu, ancrage renommé, modèle échangé, sixième
            definition — toutes rouges. Avec M2 ajouté à `COMPLETED_MILESTONES` le temps d'un
            essai, `MilestoneTestsCoveredTest` passe : tous les tests de M2 sont portés.
- [x] **C-74 — commandes faisables dès M2** (Killian, 2026-10-13). `deform` et `replay` restent
      à C-28/C-41/C-42 (M6). R-830 : chaque commande appelle le code du jeu, sans chemin parallèle.
      - [x] `diff <a.a3d> <b.a3d>` (6edc8f3).
      - [x] `validate <fichier>` (49f0798) : un `.a3d` par le décodage que le jeu applique au chargement
            (`decode_render_asset`, à remonter d'`ax-ffi` dans `ax-asset`), une source par import et
            validation sans écriture, un `.axion.json` par le lecteur d'options (choix de Killian :
            le JSON validé est celui des options, pas une definition).
      - [x] `lod <file.a3d> --ratios …` (ad0e746) : aperçu, sans fichier produit ; lecteur de `LODM`.
      - [x] `bench-asset <src>` (85068b7) : harnais C-72, mesure locale non publiable.
      - [x] en chemin : export des métriques en deux temps (086e89e), arrêt du pool de jobs
            (2bb21a3), `GEOM` d'un mesh sans triangle (72a8e6d, `COMPILER_VERSION` 9).
      - [x] options de compilation (PARTIE 6.4, [ADR-135](../docs/decisions/ADR-135.md), accepté
            le 2026-10-13), en sept tranches (table de l'ADR) : un seul lecteur dans `ax-asset`
            (3464a16, écart à la table 32.2 borné par l'ADR-136), appliqué par le pipeline (38da850,
            3f0baa4), bloc des `extras` glTF (75353ae), CLI (a236ce6), et le jeu (tranche 7) : Java
            lit le `<modèle>.axion.json` voisin, en fait entrer les octets dans la clé du cache et le
            passe en chaîne CBOR à `axion_asset_compile` (`(JJIJ[B)I`) ; une option refusée échoue
            au sondage avec le code de la CLI. Une ressource illisible reste énumérée et sa lecture
            rend l'échec, au lieu d'une compilation avec les défauts.
            - **Fait le 2026-10-17** ([ADR-148](../docs/decisions/ADR-148.md)) : les avertissements de
              compilation, renvoyés en M3 avec C-32 par l'amendement A1 d'ADR-137, remontent au
              journal du jeu, une fois par compilation, avec le motif d'un refus ;
              l'asset entier, `auto_capsule`, `auto_convex`, `auto_compound` signalés, pas produits,
              et le mode de collider d'une definition ne voyage pas jusqu'à la compilation (C-32).
- [x] **C-50 en jeu** : persistance (apparition, sauvegarde, rechargement du monde), jamais
      observée ; et le « 0 assembly(s) retirée(s) » de `/axion remove` du 2026-10-03.
      Le 2026-10-15, `LivrableM2GameTests` joue la commande, la sauvegarde, `remove` (« 1 assembly(s)
      retirée(s) ») et le rechargement d'une entité neuve, liée, qui retombe : couvert par GameTest.
      Reste un essai à la main sur serveur dédié avec un client distant. À savoir avant : le client
      ne compile aucun modèle, il rend ceux que le runtime de son processus a compilés depuis
      `data/` ; un client distant n'aura donc pas de rendu avant la synchronisation C-51 (M4,
      ADR-137). L'essai juge la persistance, pas le rendu distant.
      **Fait le 2026-10-16 avec Killian** : serveur dédié (`runServer`) et client par le réseau
      (`runClient`, `localhost:25599`, connexion `[::1]`). Deux `/axion spawn axion:test_cube` créées,
      comptées à 2 ; `save-all`, `stop`, redémarrage ; les deux rechargées liées (aucune inerte), puis
      `/axion remove` : « 2 assembly(s) retirée(s) ». Le cache reprend tout au second démarrage
      (« 0 asset(s) à compiler, 18 repris du cache »), les cinq modèles d'exemple compilent sur le
      serveur (18 prêts sur 18) et les exemples sont ignorés sans refus (`content.examples` faux).
      Relevé en passant, hors M2 : un tick lent à la connexion (pas physique 8,08 ms, 354 colliders,
      tuiles du monde au chargement des chunks), à voir en M3 ; serveur et client partagent `run/`, ce
      qui rend `run/logs/latest.log` illisible quand ils tournent ensemble (`debug.log` reste lisible).
- [x] **Definition of Done de M2** vérifiée, puis `M2` dans `COMPLETED_MILESTONES` sur décision
      de Killian — **prononcée le 2026-10-16**, la colonne 4 d'ADR-137 vide.
      - **[ADR-137](../docs/decisions/ADR-137.md)** (proposé le 2026-10-15, à ratifier) borne la DoD de
        M2 composant par composant : ce que M2 tient, ce qui part à quel jalon, ce qui reste. Relève en
        passant que la PARTIE 37 ne rattache ni C-35 ni T-836 à un jalon.
      - **Audit du 2026-10-15** (trois sous-agents en lecture seule, 37.3 critère par critère). Verdict :
        aucun des huit composants ne tient sa DoD ; trois critères de jalon sur cinq non tenus. Marqué
        ✔ ce que Claude a revérifié lui-même, le reste est rapporté par l'audit, non revérifié.
      - **Corrigé** : [x] `/axion bench --json` écrivait au chemin reçu, au niveau 2 (74260a0) ✔.
      - **Corrections à faire, sans décision** :
        - [x] R-561 ✔ (corrigé le 2026-10-15 : rapprochement index/fichiers à l'ouverture, plafond dès
              l'ouverture, `get` qui compte, temporaires nettoyés ; 6 tests rouges puis verts) : le cache
              ne tenait pas son plafond — un `AssetCache` neuf à chaque rechargement relit
              l'index d'avant (écrit à l'arrêt seulement), `get` réinscrit sans compter, les entrées
              intermédiaires deviennent orphelines, jamais évincées (`AssetCache.java:103`, `AxionRuntime:269`).
        - [x] (2026-10-15, rangés dans `devcontent`, JAR de 412 à 408 entrées) `test_cube.json` et
              `models/test/cube.gltf` étaient dans `src/main`, donc dans le JAR livré ✔ (R-1790 :
              exactement cinq definitions de démonstration ; `build.gradle` dit le contenu d'essai jamais
              empaqueté) — les ranger dans `devcontent`.
        - [x] Documentation contredite par le code (2026-10-15) : rustdoc d'`auto_convex` (`collider.rs`),
              `optimize/mod.rs` (étapes 8-9), doc de `drop_degenerate` collée sur `malformed_lodm`,
              `axion-api/package-info.java`, `ax-bench/src/lib.rs`, Javadoc d'`AxionRuntime`, C-72 décoché,
              Miri précisé. La Javadoc d'`isPickable` ✔ (2026-10-15) : inexacte, comme l'audit le disait —
              bytecode de Minecraft 1.20.1 lu (`javap`) : `GameRenderer.pick` l'appelle, `EntitySelector`
              jamais ; `/axion remove @e[...]` n'en dépend pas. Commentaire corrigé.
        - [x] « API compile et documentée » (37.2) ✔ (2026-10-15) : la Javadoc d'`axion-api` **échouait**
              (`{@link}` coupé en `package-info`, quatre `@param` manquants dans `SurfaceView`). Corrigée, et
              générée à chaque build : `withJavadocJar()` (34.4), doclint complet, `-Werror` — un `@param`
              retiré fait échouer le build (vérifié).
        - [x] Tests de `tools/bench` (32) hors CI et hors `local_ci.py` : étape `test-unit (outils)` de
              `build-and-test` (2026-10-15).
        - [x] (2026-10-15, `LivrableM2GameTests`, 8 GameTests verts en local) Un GameTest du livrable :
              `/axion spawn` (la commande, pas sa copie `AssembliesDeTest`), sauvegarde
              puis rechargement de l'entité, `/axion remove` (aucun n'existe).
      - **Effort maximal** : [x] INV-08 ✔ (2026-10-15, [ADR-138](../docs/decisions/ADR-138.md) : meshoptimizer
        **et zstd**, que l'audit n'avait pas vu, allouent par `ax_mem::foreign_alloc` via `foreign_heap` ;
        octets A3D inchangés, vérifié) — les allocations C++ de meshoptimizer (`operator new`)
        échappent au compteur ; `meshopt_setAllocator` s'installe par la liaison du crate 0.6.2
        (`meshopt::ffi`) — une première version la croyait absente et la redéclarait, corrigé le
        2026-10-15.
      - **Décisions de Killian** :
        - **Tranchées le 2026-10-15** : (1) un ADR borne la DoD de M2 — composant par composant, ce que
          M2 tient et ce qui part à quel jalon, avec le test qui le prouvera ; (2) R-552 : zstd au
          niveau 9, `COMPILER_VERSION` 10 ; (3) R-830 : le jeu rattrape la CLI — fichiers voisins
          (changement d'IF-06 : effort maximal, ADR à ratifier), `max_source_bytes`, `source_hash` ;
          (4) C-70 — **corrigé le même jour** : un fournisseur d'`AxionApi` exige des services réels
          pour tous ses accesseurs, et `Assembly` porte deformation, structure, surface, vehicle,
          animation, attachments — de M4 à M9 ; les écrire ferait des bouchons (R-001). Décision : les
          **briques réelles d'abord** — fabrique d'`ImpactSpec` bornée (R-1762), enregistrée à part ;
          EventBus (R-1760, R-1761) dans le mod, alimenté par spawn/remove de C-50 ; contrôle de
          thread (R-1755) — avec leurs tests. `AxionApi` s'enregistre quand tous ses accesseurs sont
          réels ; l'ADR de portée de M2 le consigne. À trancher en concevant la fabrique : `build()`
          refuse (Javadoc de l'API) ou plafonne (R-673) une énergie au-delà de `damage.max_impact_energy` —
          tranché ensuite : refuser l'invalide (absent, NaN, infini, négatif, normale nulle ; aire et masse
          finies et > 0) et **plafonner** l'énergie à `damage.max_impact_energy` (R-673).
        - **Tranchées le 2026-10-15, second tour** : (5) ADR-131 étendu à M2 — B-02 et B-09 n'ont pas
          d'exécution normative avant M12 ; (6) CHANGELOG : entrée M2, C-25/C-30/C-72 réattribués depuis
          M1 ; (7) `runGameTestServer` autorisé en local pour écrire un GameTest (mémoire mise à jour).
        - **Tranchées le 2026-10-15 (effort maximal)** : (8) R-830, protocole « demande puis renvoi » —
          un premier passage liste les références par le code de l'importeur et rend `NEEDS_FILES` ;
          Java renvoie la source avec les fichiers demandés (table dans `ASSET_IN`), les absents
          marqués ; ABI 4. (9) Java garde au rechargement tout fichier sous `axion/models/` qui n'est
          ni une source, ni un `.axion.json`, ni une image, borné par `max_source_bytes`.
        - **Tranchées le 2026-10-15, troisième tour** (fiches de décision vérifiées dans le CDC) :
          (10) renvois — R-1710 et T-433/T-434 en M4 avec C-52 (aucune v1 n'a existé, `NBT_SCHEMA` = 2
          depuis 864aa57), `assets.max_compile_ms` et T-688 en M11 (R-2131), l'EventBus avec le
          fournisseur d'`AxionApi` ; (11) C-25, les trois en M2 : métriques du cache, désactivation en
          mode développeur (§31.3), empreintes de référence de la sortie du compilateur (R-562) ;
          (12) `bench-quick` en CI, non bloquant puis bloquant, et correctifs de R-2231 ; (13) ADR-106
          et ADR-107 ratifiés, table d'attribution de T-240..T-404 à consigner par ADR, avec les tests
          de R-581 et R-701. Consigné dans ADR-137.
        - **À faire, issu du troisième tour** :
          - [x] ADR-141 ✔ (2026-10-15) : attribution de T-240..T-244, T-280..T-284, T-400..T-404 ; tests de
                R-581 (`DefinitionCodeExecutionTest`) et R-701 (`EntityTickPhysicsTest`), vérifiés par mutation.
          - [x] C-25 ✔ (2026-10-16) : `AssetCache.Observer`, publié par `AssetCacheMetrics` sous
                `axion.asset.cache.*` (accès, écritures, évictions, invalidations, erreurs, durée disque,
                occupation, activité) ; `-Daxion.dev.asset_cache=false`, lu en mode développeur seulement.
          - [x] R-562 ✔ (2026-10-16) : `ax-asset/tests/compiler_fingerprints.rs` — six sources construites
                en valeurs exactes, empreinte (octets, FNV-1a 64) de chaque A3D figée par plateforme dans
                `tests/golden/compiler-v10-{os}-{arch}.txt` ; une sortie changée sans incrément échoue
                (mutation vérifiée : zstd 9 → 8). Références Linux et macOS récoltées par une sonde en CI.
                Constat : x86_64 identique sur les trois systèmes, macOS aarch64 différent pour les
                sources maillées (ADR-106, cause non établie).
          - [x] C-72 ✔ (2026-10-16, [ADR-142](../docs/decisions/ADR-142.md)) : job `bench-quick` sur
                B-02/B-09, référence par modèle de CPU dans le cache d'Actions, renouvelée après un run
                sans régression sur master ; non bloquant (écart temporaire à R-2251). R-2231 :
                `MeasureConfig::describe` archivé par `bench-ci` et le coureur de B-08 ; `/axion bench`
                écrit le commit compilé (`axion-build.properties`, `-dirty` si l'arbre suivi bouge).
          - [ ] Bascule de `bench-quick` en bloquant (ADR-142 §3 ; hors DoD de M2, ADR-137) : vingt runs consécutifs sur master,
                écart du p95 de chaque série sous 10 % pour le modèle de CPU le plus fréquent.
                Constat du 2026-10-25 : sur les runners AMD EPYC 9V74, B-02 et B-09 sortent à +25 et +29 % de la
                référence de ce processeur à chaque passage (9053dbd, 96a05a0), aux mêmes valeurs absolues (p95
                ≈ 87 µs et 1,248 ms), pour des commits qui ne touchent pas le code mesuré. La référence ne se
                renouvelant qu'après un run sans régression, elle reste figée sur une mesure plus basse. À trancher
                avec Killian à la bascule (ADR-142 §3 lui renvoie la décision).
        - **Tranchées le 2026-10-16, quatrième tour** : (14) métriques de R-500 pour C-23, C-27 et C-50
          en M2 ; leur imputation aux budgets de la table 25.2, l'extension de T-007 à l'inventaire des
          composants, la surcharge et le fallback (R-1850) en M5 avec C-77 ; (15) R-1751 : la version de
          l'artefact `axion-api` dérive d'`ApiVersion.CURRENT` (suffixe `-SNAPSHOT` jusqu'à la première
          publication, M12), un test confronte les deux ; (16) R-001 : un ADR établit qu'un type exigé
          par une signature du §23.2, sans implémentation ni fournisseur, n'est pas un bouchon.
        - **À faire, issu du quatrième tour** :
          - [x] Métriques de R-500 ✔ (2026-10-16) : chaîne d'assets par étape, en natif
                (`axion.asset.{import,validate,optimize,colliders,write}_ns`, compilées, échouées, sommets,
                octets ; `StageTimings` de `compile`, `asset_metrics_abi`, mutation vérifiée) ; definitions
                (`axion.definition.*`) ; entité (`axion.entity.*`, vérifiées sous Forge par
                `LivrableM2GameTests`). Imputation aux budgets, surcharge et fallback : M5 avec C-77.
          - [x] R-1751 ✔ (2026-10-16) : `axion_api_version` (`gradle.properties`) donne la version de
                l'artefact (`-SNAPSHOT` hors `-Paxion.release`) ; `ApiArtifactVersionTest` la confronte à
                `ApiVersion.CURRENT` (mutation vérifiée, après avoir déclaré la valeur en entrée du test).
          - [x] ADR-143 ✔ (2026-10-16) : 34 interfaces sans membre (15 services et vues, 18 événements et
                `AxionEvent`), chacune rattachée à son composant et à son jalon ; liste fermée vérifiée par
                `ApiDeclaredTypesTest`.
        - **Tranchées le 2026-10-16, cinquième tour** : (17) `asset_ns_per_tick` garde sa lecture littérale
          (R-474, table 25.2), revue en M5 avec C-77 ; (18) **ADR-137 ratifié** ; (19) session Blender pour
          T-630..T-634 maintenant. Restent pour prononcer M2 : T-630..T-634 et l'essai sur serveur dédié.
        - [x] R-552 ✔ (niveau 9, `COMPILER_VERSION` 10, le 2026-10-15 ; test qui distingue les niveaux) :
              zstd niveau 3 au lieu de 9, sans ADR (`a3d/write.rs:14`) — passer à 9
              (`COMPILER_VERSION` des deux côtés) ou consigner l'écart.
        - [x] R-830 ✔ (2026-10-15 : `max_source_bytes` appliqué en jeu, `source_hash` par le même code ;
              fichiers voisins par [ADR-139](../docs/decisions/ADR-139.md), ABI 4 — « demande puis renvoi »,
              voisins gardés jusqu'à `assets.max_source_bytes`, clé du cache qui les voit ; vérifié au bit
              près contre la CLI (`asset_siblings_abi`), à travers la vraie JNI (`NativeBridgeTest`, OBJ et
              son `.mtl`) et sous Forge (GameTest `VoisinsGameTests` : glTF à deux buffers externes, l'un
              désigné par `./`, 9 GameTests verts en local)). Reste [ ] `asset_id`, que la CLI dérive du nom de
              fichier faute d'espace de noms : avec R-861 (C-20). Constat d'origine — trois divergences jeu/CLI — fichiers voisins (`.mtl`, buffers externes) lus par la CLI,
              pas par le jeu (ADR-122 les dit hors portée sans les confronter à R-830) ; `max_source_bytes`
              non appliqué en jeu (R-533) ; en-tête `asset_id`/`source_hash` différent.
        - [x] (tranché par ADR-137 le 2026-10-16 : R-1751 fait, ADR-143, le reste renvoyé en colonne 3) C-70 ✔ (en partie, 2026-10-15 : fabrique d'`ImpactSpec` bornée, `BoundedImpactSpecs`, par
              `ServiceLoader` — vérifiée en JUnit et sous le chargeur de Forge (GameTest) ; reste l'EventBus,
              dont les événements n'ont pas d'accesseurs dans le CDC) : aucune implémentation dans `axion-mod` (`AxionApi.get()` lève toujours) ; R-1755,
              R-1760..R-1762 seulement documentés, 15 interfaces `@Stable` vides (décision du 2026-09-13
              sans ADR), R-1751 (version propre de l'artefact).
        - [x] (2026-10-15, [ADR-140](../docs/decisions/ADR-140.md) : `axion_asset_cancel` ajoutée, ABI 4
              inchangée ; `asset_cancel_abi`, test unitaire de la session, `NativeBridgeTest`)
              Défaut antérieur, relevé en écrivant ADR-139 (2026-10-15) : un travail de compilation que
              Java cesse de sonder — source modifiée ou retirée, `/axion assets reload`, délai de démarrage
              écoulé — garde son résultat dans `asset_jobs` (`ax-ffi/src/context.rs`) jusqu'à la fermeture
              du contexte. `AssetCompiler.abandon` ne libère que le côté Java. Corriger demande une entrée
              d'IF-06 (abandon d'un travail) : changement d'ABI, à faire trancher.
        - [x] (ADR-131 étendu à M2 le 2026-10-15) Benchmarks du périmètre de M2 (B-02, B-09) jamais
              archivés ; ADR-131 ne couvrait que M3 — reste [ ] R-2250
              sans job CI.
        - [x] (2026-10-15) CHANGELOG : aucune entrée M2 ; C-25, C-30 et C-72 rangés sous M1 — entrée
              M2 « en cours » créée, les trois réattribués ; à compléter au prononcé de la DoD.
        - [x] (ADR-137, ratifié le 2026-10-16) Portée de la DoD « en M2 » pour des composants STABLE dont une part est renvoyée à M3..M7
              (C-23 tranche D, C-27 étapes 4-5 et cinq familles, C-50 R-700/R-703/R-705, C-74
              `deform`/`replay`) : un ADR qui la borne, comme ADR-134.
        - [x] Attribution de T-240..T-244, T-280..T-284 et T-400..T-404, que le CDC ne décrit pas un par un —
              [ADR-141](../docs/decisions/ADR-141.md), ratifié le 2026-10-15.
        - [x] (R-500 fait le 2026-10-16 ; R-1850 en M5, `max_compile_ms` en M11, R-562 par empreintes le
              2026-10-15 — ADR-137) Métriques et budgets propres de C-23, C-25, C-27, C-50 (R-1850, INV-19, 31.1) ;
              `assets.max_compile_ms` jamais lu (R-2131) ; R-562 vérifié par parité seulement.
        - [x] ADR-106 et ADR-107, « décidés par Claude », jamais ratifiés — ratifiés par Killian le 2026-10-15 ;
              R-1710 (schéma antérieur rendu inerte, non migré) — renvoyé en M4 avec C-52.

---

## M3 — Physique et premier rendu (terminé, Definition of Done prononcée le 2026-10-17)

**Gelé du 2026-10-15 au 2026-10-16**, jusqu'à la Definition of Done de M2, prononcée le 2026-10-16. M3
avait été ouvert le 2026-09-19 sur une recommandation de Claude qui taisait que M1 et M2 n'étaient pas
clos (`tasks/lessons.md`, 2026-10-15). Il reprend avec les renvois d'ADR-137 qui le nomment : les
avertissements de compilation (amendement A1) et le défaut de l'enveloppe convexe, sous C-32.

Démarré le 2026-09-19, **effort maximal** (décision de Killian). M3 a deux
moitiés : la **physique** (C-31 → C-32 → C-38 → C-39 → C-40) et le **premier
rendu** (C-60..C-63, C-26, C-67). On commence par C-31, fondation de la chaîne
physique.

**Déterminisme (ADR-005, §10.9, R-1020).** La physique n'est **pas** bit-exacte
entre machines : autorité serveur, `rapier` en f32 avec SIMD admis. L'exigence
est la reproductibilité **sur une même machine et un même binaire** : ordre
d'itération stable (jamais de `HashMap` non ordonnée dans un chemin de
simulation), fusion parallèle dans un ordre fixe, PRNG à graine explicite. La
chaîne de dommage bit-exacte (C-16) est un sujet distinct (ADR-018, M6).

**Frontière (R-1753, R-460).** Aucun type `rapier`/`nalgebra` n'est exposé : ils
restent internes à `ax-physics`, convertis vers les types AXION (glam) à la
frontière. `nalgebra` est admis pour ce seul crate (table 32.2, « non
substituable sans changer rapier »).

- [ ] **C-31 — Physics World** (M3, `[EFFORT MAX]`). Crate `ax-physics`,
      `rapier3d`+`parry3d`+`nalgebra` (ADR-002). Fiche 5.23, PARTIE 10.
      - [x] **Tranche 1 — fondation du monde (Rust pur, sans FFI).** Rien
            d'irréversible n'est gelé (aucune struct DM, aucun point d'entrée
            ABI) : tout est prouvable par test. Crate `ax-physics`
            (`rapier3d 0.35.3`, cargo-deny et NOTICE verts) ; `PhysicsConfig`
            validée (R-990), `PhysicsWorld` mono-thread à pas fixe clampé,
            corps STATIC/KINEMATIC/DYNAMIC + colliders primitifs, gravité par
            monde. 6 tests dont **même séquence → même pose** (R-1020) ;
            clippy `-D warnings` et lint R-001 verts. Écarts rapier 0.35 ↔
            CDC (BVH, solveur TGS-soft, sommeil angulaire) consignés en
            ADR-112. Types `glam` partagés sans conversion (R-460).
            - crate `ax-physics` + deps workspace (deny.toml, NOTICE, ADR) ;
            - `PhysicsConfig` : `sim.fixed_dt` ∈ {1/30,1/60,1/120} validé
              (R-990), `max_substeps`, gravité (R-611), itérations solveur
              (§10.5), seuils de sommeil (fiche) ;
            - `PhysicsWorld` : ensembles rapier (bodies, colliders, joints,
              pipeline, CCD, query) ; corps STATIC/KINEMATIC/DYNAMIC (§10.2)
              avec collider primitif — jeu complet des formes en tranche 2 ;
            - `step` : accumulateur à pas fixe **clampé**, aucune spirale de
              rattrapage (R-990) ; mono-thread d'abord (déterminisme garanti) ;
            - tests : chute sous gravité vers la position attendue ; **même
              séquence → transforms bit-identiques** (R-1020) ; `fixed_dt`
              refuse une valeur hors ensemble ; clamp de l'accumulateur.
      - [x] **Tranche 2a — catalogue des formes dynamiques (§10.3).**
            Primitives (Cuboid, Ball, Capsule, Cylinder, Cone), `ConvexHull`
            (4..256 points, seule refitable) et `Compound` (≤64 filles,
            récursif). `add_body` rend un `Result` et valide la forme avant
            tout ajout. `TriMesh`/`Heightfield` (statique/kinematic, R-971)
            différés à C-38, leur source de données : c'est là que R-970
            (INV-13) s'appliquera à du vrai terrain, sans dépendance `ndarray`
            prématurée. 14 tests, clippy et lint verts.
      - [x] **Tranche 2b — groupes et filtre de collision (§10.4, R-980).**
            Module `groups` : huit groupes réservés (`world`…`debug`) à bits
            fixes, `GroupRegistry` data-driven par nom (bits 8..31 à la
            demande), `CollisionGroups` traduit en `InteractionGroups` mode
            AND — la formule symétrique de §10.4. `set_collision_groups` pose
            le filtre sur le collider d'un corps. 5 tests unitaires + 2 tests
            de comportement (compatibles → repose, incompatibles → traverse).
            **Reste de §10.4** : l'exclusion intra-assembly (sauf déclaration)
            exige un tag d'assembly par collider et un `PhysicsHooks` ; elle
            va avec l'intégration des assemblies dans le monde (tranche 5).
      - [x] **Tranche 2c — gestion d'activité (CCD, rayon, plafond).** CCD
            déclarée par corps (`set_ccd_enabled`/`is_ccd_enabled`) ; rapier en
            tire les sous-pas, ses contacts spéculatifs jouant l'« automatique »
            de la fiche. `enforce_simulation_radius` endort — jamais ne supprime
            (R-612) — les corps hors du rayon ; `enforce_active_body_cap` endort
            le surplus au-delà du plafond, des plus éloignés aux plus anciens,
            déterministe (tri stable sur l'ordre d'itération) et rendant la
            liste pour journalisation (R-613). 6 tests dédiés.
      - [x] **Tranche 2d — infrastructure de forces + aéro (§10.6).**
            Profil de force par corps (`HashMap` consultée par clé, jamais
            itérée, R-1020), application par sous-pas dans `advance` (remise à
            zéro puis repose des forces `rapier`, gravité intacte). Gravité par
            corps (`set_gravity_scale`), vent de dimension (`set_wind`,
            `physics.wind`), traînée `−0.5·ρ·Cd·A·|v|·v` relative au vent
            (`set_drag`), requête `velocity`. 4 tests (chute freinée à vitesse
            terminale, vent poussant via la traînée, `gravity_scale` nul qui
            flotte, déterminisme avec forces).
      - [x] **Tranche 2e — portance (§10.6, R-1000).** `LiftSurface` déclarée
            par corps (point local, normale, aire, `Cl`) ; `F = 0.5·ρ·Cl·A·|v|²`
            au point de la surface (donc avec moment). Le §10.6 fixe la
            magnitude, pas la direction : choisie perpendiculaire à
            l'écoulement, selon la composante de la normale qui lui est
            orthogonale (documenté sur `LiftSurface`). 2 tests : une aile dans
            le vent porte, une aile de profil ne porte pas.
      - [x] **Tranche 2f — flottabilité (§10.6).** `FluidEnvironment` de
            dimension (surface plate, densité), optionnel. Volume immergé
            approché par la fraction des 8 coins de l'AABB sous la surface ;
            `F = −gravity·ρ·V` appliquée au centre de poussée (centroïde des
            coins immergés) → moment de redressement d'un bateau. La présence
            réelle de l'eau par bloc viendra de C-38. 2 tests : un fluide plus
            dense fait remonter, un corps plus dense coule.
      - [x] **Tranche 3a — structure DM figée + événements SLEEP/WAKE.**
            `PhysicsEvent` `#[repr(C)]` (§10.7) dans `ax-model::dm::physics`
            (foyer DM), avec `Handle` DM-01 `#[repr(C)]` et le module
            `event_kind` (0..12). **Disposition gelée : 76 octets, align 4,
            offsets verrouillés par test.** Transcrit AVEC son consommateur
            (règle de `dm/mod.rs`) : identité de corps (`set_body_identity`),
            transitions SLEEP/WAKE émises, lot borné avec compteur de pertes
            (R-1011, aucune perte silencieuse), `drain_events`. Décisions ABI
            en ADR-113. `ax-physics` dépend de `ax-model`. 4 tests +
            2 tests de disposition. **Cœur irréversible : layout figé.**
      - [x] **Tranche 3b — événements de contact CONTACT_START/END (R-615).**
            Colliders en `ActiveEvents::COLLISION_EVENTS`, `step_with_events`
            avec un `EventHandler` custom, reconstruction après le pas via
            `contact_pair`/`find_deepest_contact`. CONTACT_START peuplé :
            point monde, normale, impulsion, impulsion tangentielle, vitesse
            relative, **masse effective calculée** (terme linéaire
            `effective_inv_mass` + angulaire `|M√⁻¹·(r×n)|²`), matériaux ;
            CONTACT_END aux identités seules. Validé par un test d'impact réel
            (masse effective ≈ masse de la bille). 3 tests dont déterminisme.
      - [x] **Tranche 3b-ii — CONTACT_IMPULSE et seuil.** Un CONTACT_IMPULSE
            par paire de contact active et par sous-pas (contact le plus
            profond = impulsion max, agrégation par paire de R-1011), filtré
            par `contact_event_threshold` (R-1012, défaut 0.5 N·s) — ce qui
            écarte aussi le bruit des contacts au repos (`mg·dt` < seuil).
            `set_contact_event_threshold`. 2 tests (impact au-dessus du seuil,
            seuil élevé qui filtre tout). La voie « sous seuil → C-41 » (usure)
            attend C-41. Depuis le 2026-10-17 (R-1011, ADR-146) : un par paire et par
            tick, le plus fort des sous-pas.
      - [x] **Tranche 3c-i — capteurs (SENSOR_ENTER/EXIT).** Drapeau capteur
            par corps (`set_sensor`) ; une paire capteur émet SENSOR_ENTER à
            l'entrée, SENSOR_EXIT à la sortie, aux identités seules (un capteur
            ne résout aucun contact). 1 test : une bille traverse un capteur.
      - [ ] **Tranche 3c-ii — liaisons et défaillances (gelé).** JOINT_BROKEN/
            JAMMED avec les joints (M4) ; ATTACH/DETACH avec les attaches (M5) ;
            CLAMPED/RECOVERED avec les modes de défaillance (FM-20/21/22) — faits depuis
            (`CLAMPED` 1 à 3, `RECOVERED` 2030) ; R-1011 fait le 2026-10-17 (ADR-113, ADR-146).
      - [x] **Tranche 4 — IF-03, cycle de simulation (FFI/ABI, `[EFFORT MAX]`).**
            **À faire en session neuve, effort maximal.** C'est un contrat
            **IF-xx** (que l'agent ne fige pas seul) : à mener avec soin et,
            pour les layouts non fixés par la spec, un ADR + un test de
            disposition. Non testable en unité pour la partie Java — l'exercice
            se fait dans le jeu.

            **Acquis de l'étude (2026-09-20)** : IF-03 (§4.5) est un cycle
            **submit/collect asynchrone** : `axion_sim_submit(ctx, tick,
            command_count, impact_count)`, `axion_sim_collect(ctx, deadline_ns,
            *AxionCollectResult)`, `axion_sim_cancel(ctx)`. `AxionCollectResult`
            = {state_count (BodyState[]), event_count (PhysicsEvent[] +
            DamageEvent[]), deform_page_count, refit_count, detach_count,
            net_bytes, flags}. Les **kinds de tampons existent déjà** dans
            `ax-core::buffers` : `SimIn` (entrées : commands + impacts),
            `SimOut` (BodyState[]), `Events` (PhysicsEvent[]), `DeformOut`.
            `axion_sim_*` **ne sont pas encore écrits**. `BodyState`/`BodyDesc`
            = **DM-08** (§3.8), spécifiés mais **non transcrits**.

            **Sous-tranches proposées :**
            - [x] **4a — `BodyState` (DM-08) + packer.** `BodyState`
                  `#[repr(C)]` dans `ax-model::dm::physics` (80 octets, align 8,
                  offsets **verrouillés par test**) + module `body_state_flags`.
                  Transcrit AVEC son consommateur : `PhysicsWorld::body_states
                  (&FloatingOrigin)` sérialise les corps mobiles identifiés,
                  position monde `f64` recomposée par l'origine flottante,
                  flags SLEEPING + IN_FLUID (les autres avec leur source).
                  3 tests (composition monde, filtrage statiques/anonymes,
                  IN_FLUID). `BodyDesc` (entrée) viendra avec le traitement des
                  commandes en 4b, avec son consommateur.
            - [x] **4b — orchestration dans le `Session`** — **session neuve,
                  effort maximal**. Contrat d'entrée `SimIn` **ratifié dans
                  ADR-114** (flux de commandes opcode+longueur, extensible) :
                  s'écrire contre lui. Loger un
                  `PhysicsWorld` par dimension ; `submit` lit `SimIn`
                  (commands+impacts), planifie le pas sur le système de jobs
                  sans bloquer au-delà de `budgets.submit_ns` (R-280) ; `collect`
                  attend jusqu'à `deadline_ns`, remplit `SimOut`+`Events`, rend
                  `AxionCollectResult` (incomplet → R-281, jamais d'abandon
                  silencieux) ; `cancel` ; cycle non clos → R-282
                  (`axion.sim.unbalanced`). Pas fixe / accumulateur : R-283
                  (déjà dans `PhysicsWorld::advance`).
                  - [x] **4b-i — `SimDriver`** (ax-physics) : mondes par
                        dimension (BTreeMap déterministe, R-610), `advance_all`,
                        `collect_states`/`drain_events`. 3 tests.
                  - [x] **4b-ii — commandes `SimIn`** : structs ADR-114
                        (`ax-model::dm::commands`, layout figé + test) + parseur
                        **sûr** (champ à champ, sans `unsafe`) + routage
                        handle→corps + application (REMOVE_ASSEMBLY,
                        SET_KINEMATIC, APPLY_IMPULSE, SET_DIMENSION_ENV). 5 tests
                        (flux réels). CREATE_ASSEMBLY (C-32) et APPLY_FORCE
                        continu comptés **différés**, jamais des stubs.
                  - [x] **4b-iii — points d'entrée `ax-ffi`** :
                        `axion_sim_submit`/`collect`/`cancel`, enveloppe mince
                        lisant `SimIn` et remplissant `SimOut`/`Events`, sur le
                        patron async d'`asset_compile`/`poll` ; `AxionCollectResult`. **Fait** : test
                        d'intégration `sim_abi.rs` (cycle init -> SimIn ->
                        submit -> collect -> cancel -> shutdown, bilan
                        équilibré R-322) vert ; 9 tests ax-ffi verts.
            - [x] **4c — packing des tampons + garde-fous** : sérialiser
                  BodyState[] (position monde `f64` via l'origine flottante) et
                  PhysicsEvent[] avec en-têtes/CRC ; R-180 (clamp
                  `max_linear_vel`/`max_angular_vel` + flag CLAMPED, journalisé) ;
                  R-181 / FM-20 (position NaN ou hors monde → sommeil forcé,
                  `E-2030`, dernier état valide). **Fait** : R-180 (clamp
                  linéaire/angulaire par corps, défauts 300 m/s / 100 rad/s, flag
                  CLAMPED, journalisation débitée à une par corps et par minute) ;
                  R-181/FM-20 via la quarantaine de rapier pour le non-fini (NaN,
                  infini → sommeil forcé, E-2030, rollback rapier) et une borne de
                  coordonnée locale pour le hors-monde fini. 7 tests Rust. Le
                  packing suit la convention AssetOut (comptes via
                  AxionCollectResult, charge via write_payload) ; CRC sur écriture
                  reste optionnel sous debug.checksum_buffers (champ présent, 0 par
                  défaut).
            - [x] **4d — côté Java** `[EFFORT MAX]` : brancher IF-03 côté Java et
                  l'appliquer sur le thread autoritatif. Sous-tranches :
                  - [x] **4d-i — bindings JNI Rust** (`jni_bridge.rs`) :
                        `simSubmit`/`simCollect`/`simCancel` (NativeMethod + fns) ;
                        `simCollect` écrit `AxionCollectResult` (7×u32) dans un
                        `long[7]` (patron `assetPoll`). Durcissement R-491 de
                        `axion_sim_submit` : `BufferHeader::read` (magic/kind SimIn)
                        → `E-2002` si invalide ; longueur reste par paramètre.
                        Test signatures + rejet magic.
                  - [x] **4d-ii — `NativeBridge.java` + `NativeApi`** : 3 `native` +
                        wrappers publics `submit`/`collect`/`cancel`, constantes
                        (slots=7, drapeaux INCOMPLETE/DEGRADED), offsets d'en-tête
                        locaux (BufferKinds est généré) ; NativeApi inchangé —
                        la physique appelle NativeBridge directement, comme les assets.
                  - [x] **4d-iii — types + codecs Java** : `BodyState` (80 o) et
                        `PhysicsEvent` (76 o) décodés LE aux offsets figés ; writer
                        `SimIn` (patron `NativeAssetCompiler.submit`) ; lecteurs
                        `SimOut`/`Events` (acquérir cap 0, compte via
                        `AxionCollectResult`, release — R-322). Tests JUnit décodage.
                        Fait avec 4d-iv : décodeurs, writer, lecteurs, et `BodyStateTest` /
                        `PhysicsEventTest` (offsets figés) ; la case était restée ouverte
                        (constaté le 2026-10-03).
                  - [x] **4d-iv — intégration `onTick`** (thread autoritatif) :
                        `AxionRuntime.onTick` déroule submit→collect→lecture→release
                        après le pump d'assets ; n° de tick via `currentTick()`.
                  - [x] **4d-v — preuve** : étendre `NativeBridgeTest` (vraie `.dll`)
                        au cycle submit/collect/cancel + lecture ; `cargo build
                        --release -p ax-ffi` puis `:axion-mod:test`. Premier
                        `@GameTest` + tentative `runGameTestServer` (honnête si non
                        exécutable ici). **Fait** : NativeBridgeTest exerce le
                        cycle IF-03 sur la vraie .dll (submit/collect/cancel +
                        SET_DIMENSION_ENV, tampons équilibrés). Le GameTest physique
                        observable (spawn → tick → l'entité a bougé) est **différé à
                        C-32** : à 0 corps la physique n'a aucun effet en jeu.
      - [x] **Tranche 5 — intégration Java et proxies vanilla** `[EFFORT MAX]`
            ([ADR-123](../docs/decisions/ADR-123.md), ratifié le 2026-10-04 : protocole tel
            quel, réglage par amendement de l'annexe A.3, poussée et dégâts actifs). L'état des
            lieux du 2026-10-04 a trouvé R-612/R-613 jamais appliqués en jeu (un seul centre,
            aucun réveil), la configuration IF-01 ignorée par les mondes, la gravité jamais
            envoyée, la destruction de R-610 absente, FM-20 silencieux, les événements consommés
            par personne côté Java.
            - [x] **T5a — natif, sans contrat** : réglages IF-01 retenus (`sim.*`, `physics.*`,
                  `budgets.max_active_bodies`) et appliqués à tout monde ; environnement de
                  dimension persistant (gravité R-611) ; R-612/R-613 autour de plusieurs
                  observateurs, réveil au retour ; destruction R-610 sans assembly, tuile, fluide
                  ni observateur ; gouverneur FM-21 (§25.5, paliers physiques D1-D3 de SM-02,
                  drapeau `AXION_SIM_DEGRADED`, jauges) ; détecteur FM-22 (amortissement puis
                  sommeil) ; événements `RECOVERED` (2030) et `CLAMPED` (1/2/3). Tests t300..t303,
                  t305..t307 (existants étiquetés quand ils couvrent déjà l'exigence).
                  - [x] Réglages IF-01 retenus et appliqués, environnement de dimension
                        persistant (78dbe20, T-301).
                  - [x] R-612/R-613 autour des observateurs (`activity.rs`) : rayon mesuré dans
                        chaque dimension, plafond serveur compté sur toutes, ancienneté au rang
                        de création, réveil à portée dans la limite du plafond (marge d'une
                        section pour prendre la place d'un corps éveillé), vitesse suspendue puis
                        rendue ; `CLAMPED` 2 pour un sommeil de budget. Précisions consignées
                        dans ADR-123 §3. **Branché en jeu en T5c seulement**, avec l'envoi des
                        observateurs par Java : sans eux, tout corps dormirait. T-302, T-303 ;
                        12 mutations ciblées, toutes tuées par le test attendu.
                  - [x] Destruction R-610 en fin de `collect` : un monde sans corps, fluide ni
                        observateur du tick est détruit, son environnement gardé ; les
                        compteurs des mondes détruits restent dans les totaux (`WorldCounters`).
                        Jauge `axion.sim.worlds` ; au passage, `axion.sim.unbalanced` (R-282),
                        exigé par le CDC et jamais publié, l'est désormais. Branché dans le
                        cycle IF-03 dès maintenant : sans observateurs, il ne détruit que des
                        mondes vides. `begin_tick` sera branché au `submit` en T5b, avec
                        `SET_OBSERVERS` et son test. T-300 ; 7 mutations tuées.
                  - [x] Événements `RECOVERED` (2030) à chaque restauration et `CLAMPED` 1 au
                        débit du journal (T-306, tests FM-20/R-180 existants étiquetés et
                        complétés ; 4 mutations tuées).
                  - [x] R-615 corrigé (T-305) : `tangent_impulse` valait toujours 0 (frottement
                        « simplifié » de rapier, passé en `Coulomb`) et `relative_velocity` 0 au
                        choc (vitesses d'après la résolution, désormais relevées avant le pas).
                        Coût mesuré sans écart discernable (amendement d'ADR-112).
                  - [x] Gouverneur FM-21 (`governor.rs`) : p95 de fenêtres de 100 ticks, descente
                        après trois fenêtres au-dessus de `budgets.sim_ns_per_tick`, remontée après
                        30 s sous 60 % puis un palier par 10 s ; D1 solveur et sous-pas (chaque
                        monde, y compris ceux qui naissent), D2 rayon ×0,75, D3 plafond ÷2 avec
                        `CLAMPED` 2. Mesure d'`advance_all` dans `axion_sim_collect`, drapeau
                        `AXION_SIM_DEGRADED`, jauges `axion.sim.degradation_level` et
                        `axion.sim.p95_ns`. Journal des transitions par Java en T5c (R-1880).
                        T-307 ; 12 mutations tuées.
                  - [x] Détecteur FM-22 : fenêtre d'une seconde simulée, chemin et déplacement
                        net par corps éveillé en appui sur un autre corps dynamique ; palier 1
                        amortissement 5 du corps et de ses voisins, palier 2 sommeil du groupe et
                        amortissements rendus, calme rendu de même ; `CLAMPED` 3 à chaque palier.
                        T-307 ; 6 mutations tuées.
                  - [x] Étiquettes t300/t305/t306 sur les tests existants qui couvrent déjà.
            - [x] **T5b — contrat** : opcodes 11 `SET_OBSERVERS` et 12 `SET_ENTITY_PROXIES`
                  (structs DM, tests de disposition, décodage borné, application) ; proxies
                  `KINEMATIC` à vitesse, groupe `entity_proxy` ; événements de contact avec une
                  entité (§6) ; écriture Java (`SimCommandStream`).
                  - [x] Dispositions DM des opcodes 11 et 12 (`SetObservers`, `SetEntityProxies`,
                        `EntityProxyDesc`, tests de disposition) ; décodage borné de
                        `SET_OBSERVERS` (1024 au plus, longueur exacte) ; `begin_tick` au début
                        de `axion_sim_submit`, ticks sans commande compris. Test d'ABI : un joueur
                        garde le monde de sa dimension le temps de son tick. 5 mutations tuées.
                  - [x] `SET_ENTITY_PROXIES` : décodage borné (4096, longueur exacte, forme connue),
                        proxies cinématiques à vitesse (`proxies.rs`) remplacés à chaque tick au
                        début d'`axion_sim_collect`, groupe `entity_proxy` filtrant `assembly`,
                        forme changée en place ; identité de l'entité dans les contacts (§6), fin
                        de contact d'une entité partie comprise. Précisions dans ADR-123 §6.
                        T-304 (part native) ; 15 mutations tuées.
                  - [x] Écriture Java des deux opcodes (`SimCommandStream.setObservers`,
                        `setEntityProxies`, record `EntityProxy`), dispositions épinglées par
                        `SimCommandStreamTest` ; vérification croisée sur la vraie bibliothèque
                        (`NativeBridgeTest`) : flux accepté, contact nommant l'entité.
            - [x] **T5c — Java et Forge** : observateurs (joueurs non spectateurs) et proxies
                  (rayon d'influence déduit des vitesses) par tick ; consommateur d'événements
                  (R-1010) ; effets vanilla (poussée des non-joueurs, dégâts `axion:collision`
                  selon la courbe de chute) ; amendement de l'annexe A.3 (`[physics]
                  entity_push`, `entity_damage`) avec registre, fichiers générés, conformité et
                  index du CDC régénéré ; journal `E-2030` et des transitions de dégradation ;
                  T-304 ; essai en jeu (demander à Killian de lancer le jeu).
                  - [x] T5c-1 — amendement de l'annexe A.3 : `[physics] entity_push`,
                        `entity_damage` (défauts vrais, ratifiés), registre `ax-model`, fichiers
                        générés (TOML, `CONFIGURATION.md`, `ConfigSchema`), conformité R-2400,
                        registre d'amendement 38.9 du CDC, index régénéré (8281 lignes ; plages
                        citées par `CLAUDE.md` et `docs/AGENT.md` recalées et vérifiées).
                  - [x] T5c-2 — fournisseur Forge des joueurs (`SET_OBSERVERS`) et des proxies
                        (`SET_ENTITY_PROXIES`, rayon d'influence déduit des vitesses), par
                        dimension et par tick : `EntityPresenceBridge` (Forge) et
                        `EntityProxySelector` (règle pure, testée) ; vitesse des corps retenue par
                        `AssemblyRuntime`, vitesse des entités lue dans leur déplacement.
                  - [x] T5c-3 — natif : `manage_activity` branché dans `axion_sim_collect`, après
                        la synchronisation des proxies et avant le pas ; compteurs `axion.sim.slept_*`,
                        `woken` et ceux des `WorldCounters` (`events_dropped`, `velocity_clamps`,
                        `invalid_states`, `bounds_unavailable`) publiés. Test d'ABI : un corps sans
                        joueur s'endort et se réveille à son retour ; clamp et restauration
                        comptés. `NativeBridgeTest` déclare le joueur à chaque tick, comme le jeu.
                  - [x] T5c-4 — consommateur d'événements (R-1010) : couture `SimEventSink`,
                        après les états. Poussée des non-joueurs `Δv = Σ J·n / (m + m_eff)` —
                        précision d'ADR-123 §7 : `J / m` surestimait la vitesse rendue d'un
                        facteur `(m + m_eff) / m`, J venant d'un proxy de masse infinie —,
                        dégâts `axion:collision` (type et messages de mort en données), effet
                        d'une entité isolé (un gestionnaire tiers qui lève ne désactive pas le
                        tick). Journal des faits de simulation : `E-2030`, `CLAMPED`, paliers de
                        dégradation avec métrique, valeur et budget (R-1880), collect refusé
                        (R-281, jamais imprimé jusqu'ici) — une ligne par assembly, fait et
                        minute, huit par tick au plus ; palier dans `/axion status` ; codes
                        d'événements générés pour Java (`PhysicsEventCodes`, parité). Vérifié :
                        JUnit, vérification croisée sur la vraie bibliothèque (contact natif →
                        poussée vers le bas, approche = vitesse de chute), 16 mutations tuées.
                  - [x] T5c-5 — essai en jeu, Killian lançant le jeu. Joué le 2026-10-04 :
                        effets confirmés par Killian, aucune erreur au journal ; le
                        gouverneur est passé en DEGRADED_1 (p95 62,9 ms), expliqué par
                        C-38 T4. Rejoué à 23:00 après C-38 T4 : 285 colliders, p95 de
                        0,076 ms, mais encore un DEGRADED_1 au tick 800 (p95 4,13 ms), que
                        la durée murale seule n'explique pas. **Pas instrumenté le
                        2026-10-05** (ADR-123 §9, précisions) : pas mesuré et décomposé,
                        dépassements comptés (INV-19), temps CPU du thread sous
                        surveillance, journal des ticks lents. Rejoué le 2026-10-06 (5 min,
                        cubes dans un lac) : le pas **calcule** — 130 dépassements sur 131
                        « surtout en calcul », dans l'intégration —, cascade jusqu'à
                        DEGRADED_3, et un cube de la densité de l'eau qui en jaillit puis
                        rebondit sans fin. Causes : eau en une boîte par bloc, recherche
                        linéaire de toutes les boîtes, poussée sur le volume de l'AABB —
                        corrigées (ADR-117, précision « eau » ; banc `charge_eau` : pas
                        28,6 → 0,04 ms). À rejouer pour confirmer en jeu.
                        Rejoué le 2026-10-06 avec la trace (`/axion debug trace`, C-71) :
                        un cube lâché de 25 m dans l'océan tourne à 47 rad/s dès l'entrée
                        dans l'eau. Cause : la tuile de la section voisine, où il débordait,
                        arrivée 7 ticks trop tard — seule la section abri passait en tête de
                        file. Corrigé : ce que l'emprise d'un corps touche d'ici deux ticks
                        passe en tête, et la trace écrit chaque tuile (ADR-117, précision
                        « ordre des tuiles »). À rejouer, trace active.
                        Rejoué à 19:08 : entrée dans l'eau propre (0 rad/s), mais deux
                        défauts nouveaux, corrigés : un cube posé sur une marche du fond
                        prenait 186 kJ (coins d'AABB dans la roche comptés secs), et la file
                        des tuiles, corrompue par les ChunkEvent.Load du client, rebâtissait
                        cinq sections à chaque tick. À rejouer au coin (−16,0 ; 128,0), dont
                        le voisinage n'a jamais été bâti.
                        Rejoué à 19:41 (Killian : « ça m'a l'air patché ») : quatre tuiles
                        posées en urgence au coin (−16 ; 128) dès le lâcher, aucune section
                        rebâtie plus de deux fois, file revenue à 0, entrée dans l'eau à
                        0 rad/s, énergie au fond 1,5 kJ au plus (186 avant), aucun changement
                        de palier. Reste attendu, hors T5 : ni traînée ni amortissement dans
                        l'eau (definitions physiques, étape du ballon).
            - Hors portée, nommé : palier `SAFE` de SM-02 (sièges M5, C-77), `DegradationEvent`
              et `ContactEvent` (API d'événements de C-70), filtre intra-assembly multi-corps
              (joints, M4).

      - [x] **C-32 — Collider Builder** (fiche 5.24, R-620..623, T-310..312). Cochée le 2026-10-17 :
            colonne 4 d'ADR-146 vide — amendement A1 d'ADR-137 (ADR-148) et `collision.resolution`
            (ADR-147) faits ; CI verte (c333fcc).
            - [x] **Avertissements de compilation jusqu'au journal du jeu** (ADR-137, amendement A1),
                  fait le 2026-10-17 par [ADR-148](../docs/decisions/ADR-148.md) :
                  `axion_asset_diagnostics` ajoutée à IF-06 (ABI 4), journal Java vidé à chaque tick,
                  motif d'un refus ; R-530 de `test/avertissement/triangle.gltf` une fois dans
                  `latest.log`, compté par la CI ; 13 mutations rouges.
            - [x] **Défaut relevé le 2026-10-16** (modèle `buggy`) : `shape: convex` prenait les
                  sommets du mesh tels quels, doublons compris. Un export glTF à normales plates
                  duplique chaque sommet par face : 82 points stockés pour une enveloppe de 18. Le
                  plafond `CONVEX_MAX_POINTS` (256) se jugeait donc sur les doublons et pouvait refuser à
                  tort. **Corrigé le 2026-10-16** : R-161 compte « après réduction » ; `convex_from_meshes`
                  garde les seuls sommets de l'enveloppe (`parry3d::transformation::try_convex_hull`),
                  ce qui vaut aussi pour le repli global d'`auto_convex`. Tests `t310_` (cube à coins
                  triplés et centre : 8 points ; 321 sommets acceptés), rouges sous mutation.
                  `COMPILER_VERSION` 11 des deux côtés ; empreintes v11 des quatre plateformes, les
                  trois distantes récoltées par une sonde en CI (branche jetable `r562-sonde-v11`) :
                  x86_64 identique partout, macOS aarch64 différent sur les sources maillées comme en
                  v10, l'enveloppe convexe identique sur les quatre.
            - [x] **`auto_capsule` sur un mesh trapu refusait l'asset** (relevé par l'audit de la DoD
                  de M3, 2026-10-16) : la demi-hauteur tombait à 0, ce que `check_physics` refuse à
                  une capsule (`InvalidShapeDimension`) ; le test l'affirmait sans passer par la
                  validation. **Corrigé le 2026-10-16** : la forme rendue est la sphère de ce rayon,
                  comme la doc l'annonçait ; le commentaire « jamais plus petit que l'objet », faux
                  pour un mesh carré, est corrigé. Test `t310_auto_capsule_trapue_degenere_en_sphere`
                  passé par la règle de validation, rouge sous mutation. `COMPILER_VERSION` 12 ;
                  empreintes v12 des quatre plateformes, les trois distantes par la sonde
                  `r562-sonde-v12` (même répartition qu'en v11).
            - [x] **Tranche D de C-23 avec C-32** (renvoi d'ADR-137 ; ADR-108, « Mise en œuvre »),
                  **faite le 2026-10-16** : enveloppe de décomposition de plus de 64 sommets réduite
                  au lieu d'écartée — une sphère en `auto_convex` n'avait aucun collider (sonde :
                  6 enveloppes de 83 à 237 sommets, toutes écartées, repli global refusé) ; enveloppe
                  globale de plus de 256 points réduite au lieu de refusée, par échantillonnage du
                  point le plus éloigné ; `max_decomp_ms` mesuré et averti, sans effet sur le
                  résultat ; l'asset entier prend `auto_capsule`, `convex` et `auto_convex` dans son
                  repère (`world_transforms` de l'optimizer). `collision.resolution` a pris effet
                  depuis (ADR-147, 2026-10-17). Tests : six nouveaux, six mutations rouges, chacune
                  par un test. `COMPILER_VERSION` 13.
            Produit les colliders (`ColliderDesc`, DM-06) à la compilation et les
            porte jusqu'à l'A3D (section PHYS). DM-06 figé, validation C-22 prête.
            Périmètre : **complet, PHYS inclus** ; gels COM/PHYS derrière un ADR
            ratifié. La session est en effort max.
            - [x] **T1 — transport** : `colliders: Vec<ColliderDesc>` + tableaux
                  annexes (points convexes, enfants de compound, points
                  d'enveloppe) sur `ImportedAsset`, câblés dans `compile.rs`
                  (`AssetView.colliders`) pour que la validation tourne sur du
                  réel. Réversible, testable.
                  **Fait** : `colliders: Vec<ColliderDesc>` sur `ImportedAsset`,
                  câblé dans `compile.rs` (généré après `optimize`, validé) ;
                  `CompiledAsset.collider_count` ; module `collider` avec
                  `ColliderMode` (source par definition) et le générateur
                  `auto_box` (repli). 5 tests (T-310). Reste en T2 : extras node.
            - [x] **T2 — sourcing + auto-génération** (R-620/621) : chaîne extras
                  **Fait** : extra `shape` lu (`NodeAnnotations`), requêtes
                  `ColliderRequest` par node `role=collider` (défaut auto_convex
                  → averti/ignoré tant que V-HACD n'existe pas), génération par
                  node depuis l'AABB du mesh (auto_box/auto_sphere), lien
                  `node.collider`, `collider.part` hérité du node. Reste :
                  auto_capsule/convex/compound + densité/no_refit des extras.
                  node → definition → `auto_box` (AABB) / `auto_sphere` / 
                  `auto_capsule` / `auto_compound` (enfants, R-621) → aucun.
                  `auto_convex` marqué pour V-HACD (étape C-23, différée). Extras
                  glTF : lire forme/densité/material/no_refit.
            - [x] **T3 — PHYS + pont runtime** `[EFFORT MAX]`, **ADR-115** (ratifié,
                  à ratifier) : sérialiser la section `PHYS` (header `collider_count`
                  + `ColliderDesc[]`, test de disposition, `COMPILER_VERSION++`) ;
                  lecteur runtime ; conversion `ColliderShape → ax_physics::Shape`
                  (Box/Ball ; formes indexées refusées) ; `CREATE_ASSEMBLY → add_body`
                  (Rust FFI + Java). Masse/COM : calculées par rapier depuis les
                  densités (R-622) ; surcharge déclarée via CREATE_ASSEMBLY. Gèle
                  PHYS **avec** son consommateur. Débloque le test physique en jeu.
                  Reprise (session neuve), étapes ordonnées, chacune buildée+testée :
                  1) ✅ `encode_colliders` + écriture `PHYS` dans `write_container`
                     (compile.rs) + test de disposition ; `COMPILER_VERSION` 5→6.
                  2) ✅ lecteur `PHYS` (`decode_colliders`) (a3d/read) + revalidation C-22 au chargement.
                  3) ✅ `ColliderShape → ax_physics::Shape` (Box/Ball ; indexées
                     refusées) dans un pont (ax-ffi ou ax-scene).
                  4) ✅ `CREATE_ASSEMBLY` : lire PHYS → add_body ; masse/COM déclarés
                     **Décision : Option A** (Java envoie PHYS). Pièces :
                     a) ✅ `CreateAssembly` (opcode 0, ADR-114) : payload = en-tête
                        repr(C) {handle, dimension, spawn WorldTransform, body_kind}
                        + octets PHYS à la suite. Struct + test dans ax-model/commands.
                     b) ✅ **traité dans ax-ffi** (seul à dépendre d'ax-asset ET
                        ax-physics) : décode PHYS (`decode_colliders`) → convertit
                        (`Shape::from_collider_shape`) → 1 corps (compound si N>1) →
                        `SimDriver::register_body`. NB : le parseur SimIn d'ax-physics
                        ne peut pas (pas de dep ax-asset).
                     c) ✅ Java : localiser la section PHYS dans l'A3D (petit lecteur
                        d'en-tête/table de sections) + envoyer via SimIn.
                     d) ✅ Test Rust d'intégration (PHYS → corps dans le SimDriver).
                     surchargent rapier. 5) ✅ test physique en jeu (spawn→tick→bouge).
            - R-622 masse/COM : le **calcul depuis les densités** est câblé au runtime (un
              collider rapier par ColliderDesc avec sa densité ; masse, COM et inertie
              en découlent — `BodyCollider`, `add_assembly`). Reste **différé** (avec
              son producteur) : la voie **déclarée** masse/COM pré-calculée + `BodyDesc`
              (DM-08, gel), qui attend le câblage des definitions physiques ; REFITTABLE/NO_REFIT (R-623, dépend des parts/régions) ;
              **toutes les formes de collider sont faites** : `auto_box`, `auto_sphere`,
              `auto_capsule`, `convex`, `auto_compound`, et la **décomposition VHACD
              `auto_convex`** (parry3d + enhanced-determinism, ADR-108/ADR-116 ; bornes
              32/64, repli enveloppe globale) ; + `density`/`no_refit` des extras
              (R-622/R-623). Restent, différés avec leur dépendance : la masse/COM
              **déclarée** (`BodyDesc`/definitions) et `REFITTABLE` par défaut
              (déformation M6) ; la résolution VHACD, mesurée et fixée le 2026-10-17 (ADR-147).
            - [x] **T-312 — DM-08 sur la frontière et REFITTABLE** (ADR-130, ratifié le 2026-10-12 ;
                  REFITTABLE posé par Java). Étapes, chacune buildée et testée :
                  1. [x] `ax-model` : `BodyDesc` (§3.8, 52 o, `repr(C)`) + 4 o réservés sur la frontière
                     (PHYS reste aligné sur 8) ; test de disposition. « Non déclaré » : `mass = 0`,
                     inertie nulle, centre de masse non fini.
                  2. [x] `ax-physics` : appliquer un `BodyDesc` à un corps — masse, centre de masse,
                     inertie déclarés en remplacement des densités (inertie calculée mise à l'échelle si
                     seule la masse est déclarée, déplacée par Huygens si seul le centre l'est),
                     amortissements, `ccd`, `can_sleep`, `gravity_scale`, plafonds R-180. Tests T-312 par
                     leur effet (Δv = J/m, densité × volume, couple hors du centre, freinage).
                  3. [x] `ax-ffi` : `CREATE_ASSEMBLY` = en-tête 64 o + `BodyDesc` 56 o + PHYS ;
                     `body_type` égal à `body_kind`, sinon refusé ; `AXION_ABI_VERSION` 2 → 3 ; tests ABI
                     mis à jour (create_assembly, sim_activity, debug, sim_bounds, cycle).
                  4. [x] Java : `BodyDesc` depuis le bloc `physics` de la definition, écrit par
                     `SimCommandStream.createAssembly` ; `EXPECTED_ABI_VERSION` 3 ; REFITTABLE posé sur
                     les colliders de PHYS dont le node descend du `root_node` d'une part à
                     `deform_regions` non vide — corps dynamique seulement, jamais sur `NO_REFIT`
                     (section NODE : `ColliderDesc.part` vaut toujours 0xFFFF aujourd'hui).
                  5. [x] build, `cargo test --workspace`, CI locale ; GameTests et bancs par la CI.
                  **Fait le 2026-10-12** (ADR-130, « Mise en œuvre ») : 932 tests Rust et la suite Java
                  verts, `fmt` et `clippy` propres ; schéma publié régénéré (`physics.mass` borné) ;
                  GameTests et bancs : CI à confirmer.
            - **Ballon de test** — **fait le 2026-10-17** (ADR-149, `BallonGameTests`) : il rebondit,
              l'acier non, puis il se pose. Note d'origine (demandé par Killian le 2026-10-05, reporté par lui à
              l'étape qui le porte). Aujourd'hui, seules sa taille et sa masse sont
              possibles (`auto_sphere`, `density` des extras) : il ne rebondirait pas —
              le matériau de contact de toute assembly est neutre, l'index DM-07 de
              `ColliderDesc` n'étant pas résolu (`body_colliders`, `abi.rs`) — et
              roulerait sans fin, les amortissements et la CCD du bloc `physics` des
              definitions étant validés mais jamais transmis. À faire avec le câblage
              des definitions physiques : table DM-07, règle de combinaison des
              coefficients, amortissements ; puis la definition `axion:test/ballon` en
              devcontent. À vérifier au passage, signalé par une exploration et pas
              encore relu : `auto_sphere` prend la demi-diagonale de l'AABB du maillage
              (rayon × √3 pour une sphère), et le repli capsule → sphère qu'annonce
              `collider.rs` est refusé par la validation.
              Le même câblage freinera un corps dans l'eau : sans amortissement ni
              `Cd`·`A` déclarés (§10.6), un cube y garde vitesse et rotation — il
              touche le fond à 22 m/s et en repart (essai du 2026-10-06, ADR-117).

      - [x] **C-38 — World Collision Provider** (fiche 5.30, R-640..643) — **implémenté**,
            toutes tranches faites et vérifiées (unitaire natif + frontière + compilation
            Forge). Restent pour l'**acceptance M3** les GameTests en jeu **T-370..T-375**
            (runGameTestServer) — non écrits, portés par la porte d'acceptance du jalon.
            Java construit des tuiles de collision (sections 16³) via
            `Level.getBlockCollisions` → boîtes → **corps STATIC** natifs ; C-31/C-32
            l'attendent (TriMesh/Heightfield du monde, R-970/INV-13). Java + Rust +
            frontière. Découpage, chacune buildée+testée :
            - [x] **T1 — natif : magasin de tuiles** (sans Forge, testable). Une tuile =
                  corps STATIC portant N colliders `Cuboid` (un par boîte, pas le
                  Compound plafonné à 64 des assemblies) via `add_assembly`. `SimDriver` :
                  `set_world_tile(dim, section, boxes)` / `remove_world_tile` / compte.
                  Clé (dim, section [i32;3]) déterministe. Test : un corps dynamique
                  repose sur une tuile (ne la traverse pas).
            - [x] **T1b — Heightfield** (repli R-641 > 4096 boîtes) : variante
                  `ax_physics::Shape::Heightfield` (hauteurs ligne-major, champ
                  centré x-z) + `shared_shape_of` (parry `Array2` colonne-major) +
                  garde INV-13 (concave interdite sur dynamique, même enfouie dans
                  un compound). Setter `SimDriver::set_world_tile_heightfield`.
                  Tests : un corps repose sur un champ plat ; refus sur dynamique ;
                  validation des dimensions.
            - [x] **T1c — matériau de tuile** (R-643) : type runtime `ContactMaterial`
                  (friction, restitution — sous-ensemble contact de DM-07) porté par
                  `BodyCollider`, appliqué dans `add_assembly`, avec assainissement
                  (non fini → défaut, bornage [0,2]/[0,1]). Les setters de tuile prennent
                  le matériau dominant. Modes de combinaison + rolling_friction : câblage
                  DM-07 complet ultérieur. Tests : friction et rebond A/B changent le
                  comportement ; défaut neutre ; assainissement.
            - [x] **T1d — fluides = capteurs de flottabilité** (R-642) : `FluidVolume`
                  (boîtes d'eau localisées par section) dans `PhysicsWorld` + setters
                  `SimDriver::set_world_fluid_tile` / remove / count. Poussée d'Archimède
                  et traînée du fluide échantillonnées aux 8 coins de l'AABB, sur la part
                  immergée ; volumes localisés (pas de plan infini), priment sur la surface
                  plate de dimension. Tests : léger flotte, dense coule, volume localisé,
                  remplace/retire.
            - [x] **T2 — frontière `[EFFORT MAX]`, ADR-117 ratifié (2026-09-30)** :
                  5 opcodes (6–10) SET_WORLD_COLLISION / SET_WORLD_HEIGHTFIELD /
                  SET_WORLD_FLUID / REMOVE_WORLD_COLLISION / REMOVE_WORLD_FLUID transcrits
                  dans `dm/commands.rs` (structs `repr(C)` figées + tests de disposition),
                  décodés en ligne dans `apply_command_stream` (sans ax-asset) : en-tête
                  fixe + corps variable (boîtes/hauteurs), comptes bornés avant allocation
                  (4096 / 64²). Tests : décode+pose+retire les trois genres, corps
                  incohérent et dépassement de plafond refusés. Passe `submit` inchangée.
            - [x] **T3 — Java + Forge** (sous-tranches) :
                  - [x] **T3a** encodeur `SimCommandStream` des 5 opcodes de tuiles
                    (miroir ADR-117, testé offset par offset).
                  - [x] **T3b** `WorldTileGeometry` : adressage de section,
                    quantification 1/16, boîte section-relative, seuil R-641 (testé).
                  - [x] **T3c** `block_materials` data-driven (bloc > tag > défaut) +
                    ressource livrée `block_materials.json` (testé).
                  - [x] **T3d** `WorldTilePlanner` : voisinage désiré, pompe amortie
                    (`world.tiles_per_tick`), éviction par rayon (`world.tile_radius`),
                    invalidation, ordre déterministe (testé).
                  - [x] **T3e-cœur** couture `WorldCollisionSource` + orchestration
                    `WorldTileService` (plan → commandes), testé avec source factice.
                  - [x] **T3e-Forge** : `DimensionId` (clé de dimension FNV-1a, partagée
                    C-38/C-40), `ForgeWorldCollisionSource` (lecture du Level : boîtes,
                    fluides, matériau dominant, R-640 solide, R-641 champ de hauteurs),
                    couture `SimCommandProvider` + branchement dans `driveSimulation`,
                    `WorldTileBridge` (sections des AxionEntity → tuiles, invalidation
                    bloc/chunk, chargement `block_materials`), câblage démarrage/arrêt
                    serveur. Compilé contre Forge, tests du mod verts ; comportement
                    visible en attente de corps dynamiques (C-40).
            - [x] **T4 — tuiles en compounds compacts** — rouvre C-38 le 2026-10-04. Écart
                  à la fiche 5.30, étapes 2 (« liste compacte de boîtes ») et 3 (« compounds
                  statiques ») : une tuile porte **un collider par bloc**, soit 731 136
                  colliders pour trois cubes au sol, et rapier 0.35 refait tout l'arbre de
                  sa phase large à chaque retrait de collider. Mesuré par
                  `cargo run --release -p ax-physics --example charge_tuiles` (Ryzen 7
                  5800X, médianes d'`advance_all`) : régime établi 0,16 ms ; un proxy qui
                  apparaît 0,40 ms, retiré 19,9 ms ; une section neuve 4,5 ms, reconstruite
                  26 ms ; diffusion à 8 sections par tick p95 65,6 ms. D'où le p95 de
                  62,9 ms relevé en jeu par FM-21. À faire selon la fiche : un compound
                  statique par tuile (le plafond de 64 de §10.3 vaut pour les assemblies)
                  et des boîtes compactées (fusion des blocs pleins) ; mesurer avant et
                  après avec l'exemple.
                  - [x] **T4a — natif** : la tuile devient un corps statique portant des
                    compounds d'au plus 64 boîtes (§10.3 et étape 3 de la fiche, lus
                    ensemble), regroupées par voisinage le long d'une courbe de Morton ;
                    compteur de colliders (jauge `axion.sim.colliders`) ; précision
                    d'ADR-117. Mesuré, même entrée d'une boîte par bloc : proxy retiré
                    19,9 → 0,12 ms, section reconstruite 26 → 0,44 ms, diffusion p95
                    65,6 → 3,14 ms. Tests : 64 paquets pour une section pleine, cubes de
                    4³ blocs, un cube repose sur une tuile en compounds, déterminisme,
                    jauge lue à travers l'ABI.
                  - [x] **T4b — Java** : fusion des blocs pleins en boîtes maximales
                    (« liste compacte », étape 2), logique pure testée dans
                    `WorldTileGeometry` ; le seuil de R-641 porte sur le compte fusionné.
                    Blocs pleins jugés sur la forme lue (`Block.isShapeFullBlock`). Tests :
                    section pleine → 1 boîte, sol → 1 dalle, gradins → 4 boîtes, damier
                    → 2 048, couverture exacte sans chevauchement sur 200 grilles au
                    hasard. Mesuré (`charge_tuiles`, sol plat) : 731 136 boîtes → 224,
                    colliders 11 427 → 227, pose de huit sections 12,3 → 0,01 ms, tous les
                    pas sous 0,07 ms de p95.
            - [x] **Métriques de R-500** (2026-10-17) : `dev.axion.diag.WorldTileMetrics`,
                  `axion.world.*` — tuiles construites et libérées, replis en champ de hauteurs
                  (R-641) et sections non chargées (R-640), tuiles construites au dernier tick,
                  sections en file et ticks qui en laissent, tuiles tenues, durée de construction
                  du tick. `world.tiles_per_tick` n'est pas un budget de la table 25.2 : son
                  imputation et sa surcharge par le gouverneur viennent avec C-77 (R-1850, M5).
                  Tests : `ComponentMetricsTest`, `WorldTileServiceTest` ; huit mutations rouges.
      - [x] **C-39 — Spatial Queries** (fiche 5.31, R-650..652) — **implémenté**. Module
            `ax_physics::query` : `raycast`, `sweep`, `overlap` + versions par lot, filtres
            par groupe/masque, exclusion d'assembly, capteurs (`SpatialFilter`/`SensorMode`).
            Sur la `QueryPipeline` de rapier (broad-phase courant) ; lecture seule (R-650),
            géométrie du dernier pas = début de tick (R-651). Types de résultat AXION
            (glam), aucun type rapier exposé. Tests : rayon touche/manque, filtre
            d'exclusion, overlap, sweep, non-mutation, lot (couvre T-380..T-384). R-650 « parallélisable »
            prouvé le 2026-10-17 : des requêtes lancées de huit threads à la fois rendent ce que
            rendent les mêmes en série, et le monde est `Sync` (T-384, mutation rouge). R-652
            (géométrie déformée) et T-856 : avec la déformation, en M6.
      - [x] **C-40 — Simulation Scheduler** (fiche 5.32, R-660..662) — **composant
            implémenté**. Module `ax_physics::scheduler` : ordre normatif du pas **figé**
            (`Stage`/`Stage::ORDER`, 15 étapes, R-660 ; variation = ADR), chaîne de dommage
            (7-12) une fois par tick, étapes client (R-662). `advance` exécute ses étapes
            dans l'ordre explicite (intégration 4, contacts 6 par sous-pas ; créneau réservé
            chaîne de dommage après le dernier sous-pas), métrique par étape (`StageDurations`,
            R-661, observationnelle). `SimMode` : le client n'intègre pas l'autoritaire
            (INV-17). Étapes 2,3,5,7-13 réservées (composants futurs). Tests : ordre R-660,
            chaîne 7-12, étapes client, serveur intègre/mesure, client skip.
            - [x] **Boucle entité (intégration C-40 ↔ C-50)** — câblée. `SimStateSink` +
                  `AssemblyRuntime` (Forge) : au spawn d'une entité liée → résolution PHYS de
                  l'asset + handle + `CREATE_ASSEMBLY` ; chaque tick, `driveSimulation` applique
                  les `BodyState` collectés → `entity.setPos` (n'ignore plus `result.bodies()`) ;
                  `REMOVE_ASSEMBLY` au despawn. `SimCommandStream.removeAssembly`/`merge`,
                  `AxionRuntime` multi-fournisseurs + puits. Contenu de test : `axion:test_cube`
                  (cube glTF à collider `auto_box`).
                  **Vérifié + OBSERVÉ EN JEU (2026-10-01)** : `/axion spawn axion:test_cube`
                  par Killian → le cube **tombe** (payoff atteint). Aussi : mécanisme natif
                  prouvé par composition (tests `sim.rs` + `create_assembly_abi` FFI), encodage
                  testé, contenu charge (cube compilé, 1 definition 0 refusée).
                  **Finitions (2026-10-01) — résolues :**
                  - [x] **Chute au ralenti (1/3 de la vitesse)** : la frontière FFI injectait
                    `SIM_TICK_DT = 1/60` dans l'accumulateur (R-283) à chaque tick serveur
                    (1/20 s) → un seul sous-pas au lieu de trois. Corrigé : temps réel du tick
                    (`SERVER_TICK_DT = 1/20`, 3 sous-pas). Vitesse réelle observée en jeu.
                    Commit 80081ac.
                  - [x] **Flottement d'~1 bloc au repos** : ne se reproduit plus (observé par
                    Killian). La cause suspectée (tuile de sol en retard) est par ailleurs
                    traitée par la priorité de tuile ci-dessous.
                  - [x] **Saccade / chute « bloc par bloc »** : `Entity.lerpTo` téléporte à
                    chaque paquet ; ajout d'une interpolation client sur `AxionEntity` (mémorise
                    la cible, y glisse en `steps` ticks) + `updateInterval(1)`. Chute observée
                    **quasi fluide** par Killian ; le lissage sous-tick et le rendu orienté
                    restent à C-60+. Commit a129aa1.
                  - [x] **Cube enfoncé sous les blocs au rechargement** : au redémarrage du
                    serveur le planificateur de tuiles repart froid ; le corps recréé tombait
                    avant que sa section soit reconstruite. `WorldTilePlanner` bâtit désormais en
                    priorité la section abritant une assembly (+ test). Commit a13e3e4.
                    **Rechargement observé en jeu (2026-10-01) : le cube reste posé.**
      - [x] **Acceptance M3 — GameTests et scénarios** (§29.5, PARTIE 37.2). La porte du jalon :
            « un objet tombe, repose sur le sol, est rendu dans les deux backends », vérifiée
            mécaniquement (R-2392). Inventaire du 2026-10-06 : des 44 tests cités par M3, 11
            existent (T-300..T-307, T-310, T-311, T-550) ; T-308 et T-309 ne sont attribués par
            aucune fiche (C-31 s'arrête à T-307, C-32 commence à T-310).
            - [x] **A — socle** : Java du source set `devcontent` (jamais empaqueté, R-1790)
                  compilé contre le mod ; structure de test générée par un script ; premier
                  `@GameTest` : chute libre à 1 % près, puis repos sur le sol ;
                  `runGameTestServer` vert. **Fait le 2026-10-06** : `devcontentImplementation`,
                  gabarit `plancher` (`tools/gametest/structures.py`), `PhysiqueGameTests`,
                  `ObservateursDeTest` — sans joueur, R-612 endort tout corps, et le joueur
                  factice de Minecraft n'entre pas dans un monde Forge (canal réseau nul) ; job
                  `test-gametest` en CI. Le test a trouvé un défaut : l'accumulateur `f32` de
                  `PhysicsWorld::advance` perdait un sous-pas au premier tick, puis gardait ce
                  retard (chute 1,45 % trop courte à 2 s) — corrigé, tolérance d'un millième de
                  sous-pas (R-990).
            - [x] **B — scénarios déclaratifs** (§29.5) : JSON `structure`/`setup`/`asserts`/
                  `tolerance` joués en GameTest ; empilement stable 60 s, aucune traversée du sol
                  sur 10 min. **Fait le 2026-10-06** (ADR-124, ratifié le 2026-10-11) :
                  `ScenarioGameTests` change chaque `data/axion/gametest/scenarios/<domaine>/
                  <nom>.json` en GameTest, validation stricte ; `physique/empilement_60s` et
                  `physique/aucune_traversee_10min` verts. Ils ont trouvé deux défauts, corrigés :
                  des tuiles périmées après un changement de bloc sans casse ni pose par une
                  entité (C-38 : mises à jour de voisins et game events de bloc, ADR-117) et le
                  monde de développement repris par le serveur de GameTests (`run-gametest/`,
                  effacé à chaque passage). « État restauré » n'est pas une sauvegarde suivie
                  d'un rechargement, comme lu d'abord : c'est T-472, l'état GL et le FBO
                  restaurés après chaque passe (§19.13), en tranche D. **Point ouvert** :
                  `empilement_60s` a échoué 2 fois sur 27 passages consignés — pile restée
                  debout, glissée de 33 puis 19 cm au tick 1200 —, aucune sur les dix passages
                  d'une chasse dédiée. Écartés : la pile native (stable), une tuile reposée sous
                  elle (2,9 cm au plus), le gouverneur FM-21 (aucun changement de palier dans le
                  passage fautif, pas physique dans son budget), la compilation fraîche des
                  assets (deux passages neufs verts). Le message d'échec porte désormais les
                  trajectoires : la prochaine occurrence dira quand la pile part.
                  **Cause trouvée le 2026-10-12** (trace de la CI de 6cdc2ec) : le monde des GameTests était
                  normal et de graine aléatoire ; l'eau d'un aquifère a gagné l'arène de la traversée, le cube y
                  a tourné à 47 rad/s, traversé le terrain et percuté la pile 14 m plus loin. Monde désormais
                  plat, de graine fixe, paisible (ADR-124 §5, complément) ; à confirmer sur plusieurs passages.
                  - [x] **Défaut de physique** : un cube **au repos**, gagné par de l'eau qui s'écoule, montait à
                        47,12 rad/s et s'échappait à travers le terrain. **Corrigé le 2026-10-12** : `add_force_at_point`
                        ajoute au couple du corps, que `reset_forces` ne remet pas à zéro — le couple d'une poussée
                        décentrée (ou d'une portance) s'ajoutait à lui-même à chaque sous-pas, sans fin. `reset_torques`
                        ajouté ; `eau_qui_arrive` (configuration trouvée par balayage : 13 sur 400 s'emballaient, 0
                        après) échoue sans la correction à 47,123894 rad/s, la valeur de la CI, et passe avec.
            - [x] **C — T-370..T-375 et T-380..T-384** : attribution par exigence (comme ADR-123
                  §12 pour T-300..T-307), tests existants étiquetés, manquants écrits. **Fait le
                  2026-10-06** (ADR-125, ratifié le 2026-10-11) : tests natifs préfixés `t37x_`/`t38x_`, classes
                  de test Java étiquetées en Javadoc ; écrits : T-381..T-384 (balayage et
                  recouvrement par lot, groupes, capteurs, monde du dernier pas) et, pour T-374, les
                  GameTests `CollisionDuMondeGameTests` — section non chargée rendue pleine sans
                  charger son chunk (garde retirée, le test échoue : vérifié), champ de hauteurs sur
                  de vrais escaliers. Trou comblé : l'avertissement de R-641 manquait. Inventaire :
                  22 des 44 tests de M3 existent ; T-312 (C-32) fait le 2026-10-12 (ADR-130 : DM-08 sur la frontière), le rendu (tranche D, faite depuis) et
                  T-308/T-309, sans fiche. Sans test : la moitié Java de R-651, faute d'API de requête.
            - [x] **D — rendu** : T-470..T-474, T-479, T-480, T-490..T-493, T-500..T-503,
                  T-510..T-512, T-551, avec C-60, C-62 et C-63. Critères de PARTIE 37.2 :
                  aucune erreur GL (T-471), état GL et FBO restaurés (T-472), bascule sous
                  shaderpack (T-480).
                  - [x] **D1 — banc de rendu client** (ADR-126, ratifié le 2026-10-11) : client automatisé
                        (`runRenderTest`, contenu de développement), contrôle de l'état GL de R-1503
                        (`GlStateCheck`), job `test-render` (34.3) sous Xvfb et Mesa llvmpipe ;
                        T-470..T-474 sur le backend vanilla. **Vert en CI le 2026-10-10** (run
                        38008458150, 5 min) : T-470 0 pixel d'écart avec et sans AXION ; T-471 10 001
                        frames sans erreur GL ; T-472 0 état non restauré sur 20 652 passes ; T-474 cube
                        droit et tourné à 1 pixel de leur projection, faces ombrées, minuit plus sombre.
                        Il a trouvé un vrai défaut — la passe TRANSLUCENT laissait mélange et profondeur
                        coupés (Forge publie le stage avant que la couche ne se referme) : garde de
                        R-1502 dès le backend vanilla (ADR-126 §5) —, et trois hypothèses fausses sur sa
                        propre scène : réentrance de `createFreshLevel`, stabilité supposée d'après un
                        délai, lumière de bloc qui vacille au hasard. Lancé chez Killian : à sa demande.
                  - [x] **D2 — C-62, ressources GPU** (fiche 5.49) : arènes de 16 Mio (VBO/EBO
                        partagés), allocations comptées et budget (R-750), libération différée de
                        3 frames, sur le render thread (R-751), reconstruction au changement de
                        resource pack (R-752) ; T-500..T-503 attribués par ADR-127 §8.
                        **Cœur pur fait le 2026-10-10** (a3f9e8a) : `ArenaAllocator` (T-500), `DeferredRelease`
                        (T-502), `GpuBudget` (T-501), 23 tests ; collage GL avec D4 (3e7bb41). **Fait le 2026-10-10** :
                        T-503 au banc natif — rechargement des ressources, 1 fermeture, 0 objet GL laissé en vie,
                        7 objets reconstruits, 10 assemblies sur 10 redessinées.
                  - [x] **D3 — C-63, shaders** (fiche 5.50) : sources du JAR, variantes par
                        `#define` bornées (R-762), compilées sans à-coup et sans appel GL hors du
                        render thread (INV-12), cache binaire (R-760), échec → vanilla (R-761,
                        T-479) ; T-510..T-512 attribués par ADR-127 §8.
                        **Vérifié au banc natif le 2026-10-10** : T-510 (sources du JAR relues et recompilées au
                        rechargement), T-511 (= T-479, R-761). **Fait le 2026-10-10** : variantes à la demande
                        (`ShaderVariants`, borne `render.max_shader_variants` base comprise, la base dessine en attendant)
                        et cache binaire (`ShaderBinaryCache`, `<gameDir>/axion/cache/shaders/`, fichier `AXSB` avec CRC,
                        clé `ShaderCacheKey` : sources, définitions, chaîne du pilote) ; 11 tests purs. Au banc natif :
                        T-512 (cache neuf : base et émission au démarrage, `CUTOUT` à la demande), T-905 (au
                        rechargement les 3 programmes relus du cache, rien compilé ; cache corrompu : les 3 recompilés et
                        réécrits), T-511 pour une variante refusée à la demande (bascule sur vanilla). **T-904 fait le 2026-10-12**
                        (ADR-127 §4, complément ; critère ratifié par Killian le 2026-10-12) : premier relevé rouge — relire le cache
                        prenait jusqu'à 4,6 ms au render thread (lecture du fichier sur ce fil), lancer une compilation
                        1,1 à 1,6 ms ; corrigé par la lecture sur le thread du cache et une étape OpenGL par frame : 0,55 ms
                        compilée, 0,42 ms relue, 0,49 ms sans parallèle, au banc natif chez Killian ; CI à confirmer.
                  - [x] **D4 — C-60, backend natif** (PARTIE 19) : ADR-127 (ratifié le 2026-10-11, C-60/C-62/C-63). En
                        M3 les assemblies sont rigides : le natif peut dessiner la liste de repos déjà
                        transférée (`RestDraw`, ADR-119), transformée en Java, sans nouvelle surface FFI ;
                        IF-05 (`axion_render_prepare`, §4.7) viendrait en M4 avec C-64/C-65/C-66, qui en
                        ont besoin. **Si l'ADR retient une ABI dès M3 : `[EFFORT MAX]` et ratification de
                        Killian.** Puis upload au format du §19.4, `GlStateGuard` (R-1500..R-1505), passes
                        du §19.10, éclairage en attendant la sonde C-81 de M9 ; T-470..T-474 rejoués.
                        **Commencé le 2026-10-10** (6a19708) : `InstanceLayout` (bloc de 88 octets, translation
                        relative à la caméra composée en double), sommets bruts de `GeometryTransfer`, `ShaderVariant`
                        (46fa290). **Tranche verticale le 2026-10-10** : shaders GLSL 330 (surface, variante `CUTOUT`,
                        émission ; `invariant gl_Position`), `NativeShaders` (`E-4001` → vanilla, `-Daxion.debug.shader_fail`),
                        `NativeMeshes` (arènes, VAO, tampon d'instances, libération différée, budget), `NativeGlBackend`
                        (passes 1, 2, 4 et 5, boîtes de repli du vanilla), `WorldLight` (soleil ou lune, ambiante ciel-sol,
                        6 tests) ; garde étendu à VAO, tampon et programme pour les deux backends, contrôle de
                        `GL_FRONT_FACE`, VAO, tampon et programme ; sélection (`OpenGL33`, shaders compilés) ; colonne NATIVE
                        de la matrice ; `GpuBudget` admet un budget nul (domaine de `budgets.gpu_mem_bytes`). **Banc vert
                        dans les deux backends, en local** (RTX 4060) : `runRenderTest` (vanilla imposé) et
                        `runRenderTestNative` — backend, T-470..T-474, erreurs AXION. **Écart au §19.4, ratifié le 2026-10-11**
                        (ADR-127 §9) : 18 emplacements d'attribut demandés, 16 garantis par GL 3.3 et offerts par NVIDIA ;
                        les 4 `uint` finaux du bloc d'instance sont lus en un `uvec4` (emplacement 14).
                        **CI verte** (run 38014466157, 3e7bb41) : les deux bancs passent aussi sous Mesa llvmpipe, aux
                        mêmes mesures qu'en local. **T-479 au banc natif** (396abc0) : shaders refusés au rechargement des
                        ressources → `E-4001` une fois, backend vanilla, 10 assemblies sur 10 redessinées avec leur asset.
                        **Éclairage corrigé** : la lightmap porte l'intensité et la teinte de l'ambiante, l'hémisphère
                        ciel-sol sa seule répartition (ADR-127 §5) — le cube de test, métal rugueux par défaut de glTF,
                        n'est plus bleu à midi et se voit à minuit : dessus 170, côtés 99, minuit 39 en natif, contre 251,
                        178 et 143, 57 en vanilla. **Cartes normal et ORM faites le 2026-10-11** (ADR-127 §5) : panneaux
                        d'essai générés (`tools/assets/panneaux_relief.py` : `relief`, `plat`), cartes demandées au
                        `MeshCache` seulement le natif actif (R-1513), normal map dans l'espace tangent de glTF, ORM sur
                        rugosité, métal et occlusion de l'ambiante, une tuile par carte, unités 1 et 3. Au banc : natif,
                        écart-type de luminance 25,9 sur le relief contre 0,0 sur le plat ; vanilla, 0,0 et 0,0 — les
                        deux bancs verts. Reste de D4 : rien (T-904 fait le 2026-10-12).
                        **Banc local autorisé par Killian** (`./gradlew runRenderTest`, `runRenderTestNative`, ~1 min
                        chacun sur sa RTX 4060) — itérer localement, puis CI.
                  - [x] **D5 — C-61 T4+ et bascules** : bascule à chaud (R-744, T-492),
                        invariants entre backends (T-491, T-491b..d), shaderpack (T-480, T-490) — ce
                        dernier suppose un mod de shaders en développement, à télécharger avec
                        l'accord de Killian. **Fait le 2026-10-10, au banc natif** (rechargements de
                        ressources, le déclencheur de R-1490 que M3 sait provoquer) : T-492 — natif, vanilla,
                        natif, vanilla, natif ; objets GL du natif comptés à leur création et à leur destruction
                        (`NativeGlObjects`) : 7 à chaque passage natif, 0 en vanilla ; une fermeture qui en laisse
                        en vie est journalisée (R-744) ; T-491 (mêmes instances, mêmes boîtes au pixel près),
                        T-491c (couverture 11 156 px dans les deux backends, 0,00 % d'écart pour 1 % tolérés),
                        T-491b (NBT des 10 assemblies du serveur identique octet pour octet, R-1494). Reste :
                        T-491d — journal et `/axion status` **vérifiés au banc le 2026-10-11** dans les deux backends
                        (une entrée par démarrage de backend, la dernière conforme à la matrice active ; la sortie réelle
                        de `/axion status` signale les 8 capacités non disponibles avec leur repli), l'indicateur de
                        l'overlay vient avec C-73 ;
                        T-480 et T-490 **faits le 2026-10-12, au banc `runRenderTestShaders`** (Oculus 1.8.0 et Embeddium
                        0.3.31 depuis le Maven de Modrinth, accord de Killian ; shaderpack de test `axion_banc` écrit pour le
                        banc, au bleu nul) : auto → VANILLA « mod de shaders actif », natif jamais démarré ; cube visible et
                        orienté (écart 1 px), bleu 0 (sorti du pack), midi 232,9 / minuit 74,2. **ADR-129** (décidé par
                        Killian le 2026-10-12) : le vanilla n'est imposé que par un pack **en usage** (API v0 d'Iris,
                        `ShaderpackProbe`), choix fait et refait à `AFTER_ENTITIES` ; au banc, pack coupé → natif (7 objets
                        GL, cube hors du pack), rétabli → vanilla (0 objet). Le garde GL rend désormais l'état trouvé hors
                        couche (profondeur allumée sous Embeddium/Oculus, R-1503) ; trois bancs verts ; CI à confirmer ;
                        **T-493** (skinning et déformation
                        CPU plafonnés) : cité par M3 mais porté par C-66 (M4) et la M6 — ADR-128 (ratifié le 2026-10-11) le reporte avec
                        eux, comme l'indicateur d'overlay de T-491d (C-73), et constate que T-308 et T-309 n'existent pas.
                  - [x] **D6 — T-551** : coût d'un overlay éteint, mesuré avec les métriques de C-72.
                        **Fait le 2026-10-10** : `DebugOverlayRendererTest` vérifie qu'éteints, les overlays ne créent
                        ni ne consultent le lecteur natif et ne gardent aucune géométrie (R-800, R-2280) ; le benchmark
                        JMH `T551OverlaysEteints` mesure le test du masque par frame et le pas par tick
                        (`./gradlew :axion-mod:jmh -Pjmh.args="T551"`). Il tourne ; aucun résultat archivé ni publié
                        tant qu'il n'a pas été joué sur le matériel de référence (R-2230, R-2252).
      - [ ] **C-61 — Backend VANILLA_CONSUMER** (fiche 5.48, PARTIE 19) — ouvre la chaîne de
            rendu, **vanilla d'abord** puis C-60 natif (ADR-118, ratifié 2026-10-01).
            - [x] **T1 — couture + preuve de passe** : `RenderBackend`, sélection pure
                  `BackendSelection` (R-1490/R-1491, 5 tests), passe centrale
                  `AxionRenderPass` @ `AFTER_ENTITIES` (R-1570), backend vanilla dessinant une
                  boîte à la position interpolée, sans GL direct (R-741). **Observé en jeu** :
                  la boîte s'affiche et tombe de façon fluide. Commit 18434fd.
            - [x] **T2 — vrai maillage** (ADR-119, ratifié 2026-10-01) :
                  - [x] **T2a** `[EFFORT MAX]` — natif : `axion_asset_load/geometry/unload`,
                        `decode_geometry`, liste de dessin au repos, arène PERSISTENT, bilan
                        d'arrêt ; pont JNI ; `NativeAssetLoader`, `GeometryTransfer`. Commit f27b216.
                  - [x] **T2b** (effort élevé, Java seul, aucun contrat touché) :
                        1. `AxionRuntime` : `definitions`/`assets` volatiles ; registry d'assets
                           publiée après `discover()` ; libérateurs natifs exécutés dans
                           `shutdown()` avant `nativeApi.close`.
                        2. `AssetRegistry` : publication des A3D utilisables dans une table
                           concurrente (`Published(assetId, key, a3d)`), retirée à l'échec, au
                           changement de clé, à la disparition, à `forceRecompile`.
                        3. `AssetLoader` (interface, comme `AssetCompiler`) implémentée par
                           `NativeAssetLoader`.
                        4. `MeshCache` (`dev.axion.render`, pur) : `get` du thread de rendu sans
                           blocage (table concurrente) ; chargement sur un thread de fond dédié ;
                           verrou natif + époque : chaque chargement vérifie époque/fermeture
                           sous verrou, un chargement supplanté rend son handle ; même clé
                           d'asset = même maillage (pas de rechargement) ; `releaseAll` (sortie
                           du monde, `ClientPlayerNetworkEvent.LoggingOut`) et `close`
                           (libérateur natif). Ordre Forge vérifié : quitter depuis un monde émet
                           `GameShuttingDownEvent` (stop) puis LoggingOut (clearLevel), puis
                           l'arrêt natif sur le thread serveur.
                        5. Backend vanilla : `entitySolid` (texture blanche `axion:textures/
                           misc/white.png`), `entityCutoutNoCull` si `DOUBLE_SIDED`, meshes
                           `TRANSPARENT` différés (T3) ; triangles en quads dégénérés ; modèle
                           mat4x3 → `Matrix4f`, normales par l'inverse-transposée, renormalisées ;
                           déterminant négatif → ordre inversé ; boîte de T1 tant que le maillage
                           n'est pas prêt (et en multijoueur).
                        6. `cube.gltf` : vrai cube 24 sommets / 36 indices, bas-centre
                           `[-0.5,0.5]×[0,1]×[-0.5,0.5]`, node visible + node collider
                           `auto_box`. Origine du corps = origine de l'asset (`body.position()`,
                           pas le centre de masse) : maillage, collider et hitbox alignés.
                        7. Vérifié : 258 tests Java verts (dont 10 du cache, 5 de publication,
                           1 d'ordre libération → fermeture) ; cube compilé par `axion-cli`
                           (24 sommets, boîte [-0.5,0,-0.5]→[0.5,1,0.5], 2 nodes, PHYS).
                           **Observé en jeu (2026-10-02)** : le cube blanc s'affiche et tombe
                           de façon fluide ; arrêt du natif « code 0 » (aucun handle oublié).
            - [x] **T2c — orientation du corps au client** (décisions de Killian, 2026-10-02 :
                  pont provisoire vanilla jusqu'à C-51/M4 ; rotation persistée) :
                  1. `AxionEntity` : donnée synchronisée `QUATERNION` posée par `applyStates`
                     depuis `BodyState.rotation` ; côté client, slerp en 3 pas comme la
                     position (`lerpTo`), puis entre deux ticks au rendu.
                  2. NBT : `axion:rot`, 4 flottants `(x,y,z,w)` (§22.2, R-461) ; relu au
                     chargement, et le corps est recréé avec cette orientation (plus
                     d'identité forcée dans `AssemblyRuntime`). Test : spawn incliné par NBT.
                  3. Rendu : `mulPose(rotation)` autour de l'origine du corps (bas-centre),
                     maillage et boîte de repli.
                  4. Remplacé tel quel par `S2C_Snapshot` (rotation smallest three, slerp,
                     PARTIE 21.5/21.7) en M4.
                  Vérifié : 261 tests Java verts (3 sur `axion:rot`). **Observé en jeu
                  (2026-10-02)** : cubes apparus inclinés par NBT (arête, coin), basculent au
                  contact et se posent à plat, rotation fluide. Persistance au rechargement
                  couverte par les tests seulement (un cube posé à plat n'en montre rien).
                  Constaté : la hitbox reste un carré 1×1 → R-702 (tranche suivante).
      - [x] **C-67 — overlay `colliders`** (ADR-121, ratifié le 2026-10-02) : voir la vraie
            forme du corps, tournée avec lui. `/axion debug colliders on|off`, commande client,
            mode développeur requis (`-Daxion.dev=true`).
            - [x] **T-a** `[EFFORT MAX]` — `DebugBody`/`DebugSegment` (24 o) + tests de
                  disposition ; tracé des colliders en repère du corps (parry `to_outline`,
                  vraies arêtes des convexes, composés, pose locale) ; tri par distance,
                  budget, omissions ; lecture seule prouvée ; `axion_debug_fill`, `DEBUG`
                  schéma 1, test d'ABI ; lecture Java (JNI réelle).
                  Fait (2026-10-02) : parry 0.30.2 ne compile ni le tracé du convexe ni
                  celui du champ de hauteurs — convexe par contour de faces (`edges()` en
                  donne 18 pour un cube, prouvé), champ de hauteurs par ses triangles de
                  collision. 19 tests Rust (disposition, formes, statiques, sommeil, tri,
                  budget, dimension inconnue, lecture seule bit à bit, ABI de bout en bout) ;
                  Java : `DebugGeometry`, `NativeDebugLoader`, JNI réelle. cargo 722 verts,
                  clippy/fmt propres, Java 270 verts.
            - [x] **T-b** — commande client, état des overlays, appel par tick, dessin à la
                  pose interpolée, index de handle = identifiant d'entité ; vérifié en jeu.
                  Fait (2026-10-02) : `AxionClientCommands` (racine client `axion` ne
                  portant que `debug`, refus hors mode développeur) ; `DevMode` ;
                  `DebugOverlays` (bit = rang du §31.4) ; `DebugOverlayRenderer` (un appel
                  natif par tick client, lignes vanilla posées par `AssemblyPlacement`,
                  la pose du maillage ; couleur selon le corps ; budget de 16 384
                  segments, valeur de conception non mesurée ; une erreur éteint les
                  overlays, pas la passe) ; `AssemblyRuntime.handleIndexOf` = identifiant
                  d'entité ; `runClient` passe `-Daxion.dev=true`. Java 285 verts (15
                  nouveaux : T-702, état des overlays, arbre de commandes, lignes émises).
                  **Observé en jeu (2026-10-02)** : les lignes suivent le cube qui
                  bascule ; `/axion spawn` toujours transmis au serveur ; arrêt du natif
                  « code 0 ». Non exercés en jeu : `off` et le passage au gris-bleu d'un
                  corps endormi (couverts par les tests).
            - Hors portée, nommé : 34 autres overlays, multijoueur, mesure T-551 (C-72).
            - [x] **T3 — stages de passes et matrice de capacités** (décision de Killian,
                  2026-10-02 : l'actionnable de T3+ d'abord, puis C-26) :
                  1. R-1570 : passe DEBUG (overlay `colliders`) au stage `AFTER_PARTICLES` —
                     elle était à `AFTER_ENTITIES` depuis C-67 T-b, écart corrigé ; l'opaque
                     reste à `AFTER_ENTITIES`.
                  2. R-1493 : matrice de capacités du §19.2bis par backend, en pur Java
                     (`RenderCapabilities`), en trois états — disponible, indisponible dans ce
                     backend (désactivée, avec son repli), pas encore livrée (avec le composant
                     qui l'apportera). Entrée de log unique au démarrage du backend ; section
                     « rendu » de `/axion status` (solo : backend du client ; serveur dédié :
                     sans objet).
                  Fait (2026-10-02) : `RenderCapabilities` (`dev.axion.render`, pur Java) ;
                  entrée de log au démarrage du backend ; `AxionRuntime.renderCapabilities`,
                  lue par `StatusReport` ; passes par stage dans `AxionRenderPass`. Java 292
                  verts (7 nouveaux). **Observé en jeu (2026-10-02)** : entrée de log au
                  chargement de chaque monde ; section « rendu » de `/axion status` (confirmée
                  par Killian) ; overlay `colliders` allumé et cubes spawnés, sans erreur au
                  journal.
            - [ ] **T4+ — rattaché aux composants qui le rendent possible** : R-742 (skinning
                  CPU avec C-66, déformation CPU en M6) ; R-743 (décalques, C-69) ; R-744,
                  T-490..T-492 et réévaluation de R-1490 au changement de resource pack et de
                  shaderpack (second backend, C-60) ; indicateur de capacités dans l'overlay
                  (C-73, M5) ; exposition API de R-1495 (`render()` absent de l'API du §23.2 :
                  ADR à rédiger) ; backend natif C-60 (son propre ADR).
      - [x] **C-50 — avertissement parasite au spawn** (constaté à l'essai de C-67 T-b) :
            chaque `/axion spawn` portant `axion:rot` journalise « assembly … inerte — NBT
            sans axion:v ni axion:def », alors que l'entité est liée juste après. La garde
            « entité fraîche de commande » de `readAdditionalSaveData` teste
            `stored.isEmpty()`, que `axion:rot` (T2c) contourne. Ne signaler que
            l'assembly qui entre dans le monde encore inerte.
            Fait (2026-10-02) : avertissement déplacé dans `onAddedToWorld` (côté serveur),
            que Forge appelle une fois par entité ajoutée, fraîche ou chargée du disque
            (bytecode lu) ; la raison d'inertie lue y est gardée. `/summon axion:assembly`
            sans données, que l'ancienne garde taisait, est désormais signalé (R-704).
            **Observé en jeu (2026-10-02)** : `/axion spawn` avec `axion:rot` ne signale
            plus rien ; `/summon axion:assembly` signale une fois ; à la réouverture du
            monde (session suivante), l'assembly invoquée le redit une fois et les cubes
            liés ne disent rien.
      - [x] **C-40/C-50 — risque : corps perdu quand un tronçon redevient visible avant son
            déchargement** (lu dans le bytecode de Forge 47.4.23, non observé en jeu) :
            `EntityLeaveLevelEvent` part à chaque fin de suivi (tronçon passé `HIDDEN`), mais
            `EntityJoinLevelEvent` seulement à l'ajout. Si le tronçon redevient visible avant
            `processUnloads`, la même entité est de nouveau suivie sans Join : `AssemblyRuntime`
            a retiré son corps et ne le recrée pas. À traiter : réconcilier (corps manquant
            pour une assembly suivie) plutôt que se fier à la paire Join/Leave. Voir la note
            BDC « Sur Forge 47 une entité entre au monde à son ajout mais en sort à la fin de
            son suivi ».
            Fait (2026-10-03) : `BodyLedger` (pur, `dev.axion.physics`) — une sortie sans retrait
            (`getRemovalReason() == null`, posée par `setRemoved` avant le gestionnaire : bytecode
            lu) met l'assembly de côté ; chaque tick, avant les commandes, celles que le monde suit
            de nouveau (`level.getEntity(id)`, qui ne lit que `visibleEntityStorage` : bytecode lu)
            reçoivent un corps, celles retirées depuis sont oubliées. 7 tests, trois mutations
            attrapées ; Java 400 verts. Le cas lui-même (un tick de fenêtre) ne se provoque pas à la
            main. En jeu (Killian) : spawn et chute, aller-retour au-delà de la distance de rendu,
            rapportés conformes ; le journal ne montre pas de rechargement du monde.
            CI verte : run 37153898062 du commit 886e012, neuf jobs, quatre plateformes.
      - [ ] **`/axion remove` a rendu « 0 assembly(s) retirée(s) »** (essai du 2026-10-03,
            23:02:37, 25 s après un spawn) : cible ne désignant pas le cube, ou cube disparu ?
            Non élucidé ; Killian : « on verra ça plus tard ». Rejouer avec
            `/axion remove @e[type=axion:assembly]` en regardant si le cube est encore là.
      - [x] **R-903 — le fuzzing ne tourne jamais** (constaté le 2026-10-02) : `fuzz.yml` ne se
            déclenche que sur pull request touchant `crates/ax-asset/**`, ou à la main ; tout
            est poussé sur `master`, donc aucune campagne depuis le 12/09, dont les trois
            derniers runs avaient échoué en 4 s. `fuzz/Cargo.lock` était périmé (sans
            `parry3d`) : rafraîchi avec T-a1 de C-26. À décider : déclenchement sur push, ou
            campagne manuelle régulière.
            Décidé par Killian le 2026-10-03 : chaque nuit. `schedule` à 02:17 UTC, une heure par
            cible comme le prévoit 34.3, gratuit depuis que le dépôt est public.
      - [x] **C-26 — textures et matériaux (client)** (ADR-122, ratifié le 2026-10-02) : MATL
            = DM-05 tel quel, TEXR (image + échantillonneur, EMBEDDED en PNG non décodé ou
            RESOURCE en chemin relatif), UV par mesh (`MeshDesc._pad` → `uv0_range`, R-142),
            primitives multiples (`NodeDesc._pad` → `mesh_count`), filtrage par défaut au plus
            proche ; `RenderType` propres (mipmaps R-570), passes translucide et émissive.
            - [x] **T-a** `[EFFORT MAX]` — format et frontière, en quatre sous-tranches :
                  - [x] **T-a1 — format** : `MaterialDesc` (DM-05, 96 o) et `TextureDesc`
                        (16 o) dans `ax-model`, contrôles et tests de disposition ; sections
                        `MATL`/`TEXR` (`ax-asset`, encodage et décodage, disposition inconnue
                        ignorée) ; `png` (signature et IHDR, sans décodage, R-532) ;
                        migration R-893 (`v1.1-matl-provisoire.a3d`, compilateur 6) ;
                        décodeurs ajoutés au fuzzing et au rejeu du corpus. Le compilateur
                        écrit encore l'ancien `MATL` : `COMPILER_VERSION` inchangé (6).
                        cargo 744 verts (22 nouveaux), Java 292 verts.
                  - [x] **T-a2 — import** : glTF/OBJ/STL → DM-05 et TEXR, selon le §3 et ses
                        « Précisions de T-a2 » : images embarquées (`bufferView`, `data:`) et
                        chemins, PNG seul et ≤ 4096 (texture refusée seule, E-3004/E-3006),
                        échantillonneurs, `KHR_texture_transform` de l'albedo cuite dans `uv0`,
                        `COLOR_0` et `VERTEX_COLOR`, clearcoat/sheen/anisotropy lus en JSON brut,
                        ORM empaqueté, matériau par défaut, `TRANSPARENT`/`DOUBLE_SIDED`
                        recopiés ; MTL : options de texture lues (`-bm`, `-s`, `-o`, `-clamp`),
                        `Ke`, `Pr`/`Pm`, `map_Ke`, rugosité `(2/(Ns+2))^¼` (correction du §3),
                        `v` retourné ; pertes dites dans `material_warnings` ; C-22 contrôle
                        DM-05, slots, index de matériau et drapeaux ; `MATL`/`TEXR` écrites ;
                        `COMPILER_VERSION` 7 des deux côtés ; `gltf_refs` contrôle `COLOR_n`
                        (`unreachable!()` de `read_colors`). cargo 781 verts (37 nouveaux, trois
                        mutations attrapées), Java 292 verts.
                        Constat pour T-a3 (exécuté) : un objet OBJ à plusieurs `usemtl` donne
                        plusieurs nodes de même nom, que C-22 refuse pour doublon — un node,
                        plusieurs meshes (`mesh_count`). Pour T-b : chemin `RESOURCE` pris tel
                        quel par Java, sans décodage `%`, revalidé (R-531).
                  - [x] **T-a3 — UV et primitives** : `uv0_range` par mesh (R-142) et
                        `mesh_count` (DM-03), selon les §4-5 et les « Précisions de T-a3 ».
                        `UvRange` dans `ax-model` (codage, quantification, décodage épinglé au
                        bit, Rust et Java) ; normalisation dans l'optimizer avant la fusion ;
                        plage de meshes parcourue par les bornes, les LOD, la liste de dessin (un
                        `RestDraw` par mesh), le graphe et les colliders ; glTF : toutes les
                        primitives d'un mesh, mesh sans primitive refusé ; OBJ : un objet
                        découpé par `usemtl` = un node ; C-22 et décodeur `GEOM` : plages de
                        meshes, `uv0_range`, sommets partagés sous une seule plage ; Java
                        `GeometryTransfer` décode chaque sommet dans sa plage ; `COMPILER_VERSION`
                        8 des deux côtés ; fixture R-893 du compilateur 7 (graine de fuzzing).
                  - [x] **T-a4 — frontière** : `axion_asset_load` (MATL | TEXR, demandées
                        ensemble), `axion_asset_materials`, `axion_asset_texture`, `ASSET_OUT`
                        schéma 1, pont JNI ; lecture Java contre la vraie JNI ; selon le §6 et
                        les « Précisions de T-a4 ». Disposition inconnue : `MATL` → table
                        vide, `TEXR` → slots vidés ; `TEXR` absente sous des slots → E-3007 ;
                        matériaux et table de `TEXR` imputés à PERSISTENT. Java :
                        `MaterialTransfer`, `NativeAssetLoader.materials`/`texture`,
                        `RENDER_SECTIONS` avec `MATL | TEXR`. cargo 821 verts (11 nouveaux,
                        cinq mutations attrapées), Java 298 verts, vraie JNI comprise.
                        Pour T-b : un mesh dont le matériau manque à la table (MATL ignoré)
                        prend le matériau par défaut, signalé une fois.
            - [x] **T-b** — client, selon le §7 d'ADR-122, en quatre sous-tranches :
                  - [x] **T-b1 — textures** : octets (FFI pour EMBEDDED ; `ResourceManager`
                        client pour RESOURCE, chemin résolu contre le répertoire du modèle et
                        revalidé, R-531), signature PNG (E-3004), `NativeImage.read`, côtés
                        ≤ 4096 (E-3006), variante CUTOUT (alpha binarisé au seuil
                        `alpha_cutoff / albedo.a`), mipmaps (`MipmapGenerator`) — hors du fil de
                        rendu ; téléversement sur le fil de rendu dans une `AbstractTexture`
                        dont `load` ne fait rien ; texture neutre et diagnostic unique en cas
                        d'échec ; libérations à la sortie du monde, au rechargement (R-752) et
                        à l'arrêt du natif, toujours sur le fil de rendu (R-751).
                        Fait : le cache charge l'asset et ses textures ensemble, et ne le sert
                        qu'une fois les textures téléversées ; « Précisions de T-b1 ». Java 323
                        verts (25 nouveaux, cinq mutations du cache attrapées) ; le collage
                        Minecraft n'est exercé qu'en jeu, avec T-b2.
                  - [x] **T-b2 — `RenderType` et couleurs** : `RenderType` propres, mémorisés
                        par (texture, mode, faces, filtrage) ; OPAQUE et CUTOUT texturés à
                        `AFTER_ENTITIES` ; couleur = facteur × couleur de sommet, ramenée en
                        gamma, une fois par (mesh, matériau) ; `UNLIT` et `FULLBRIGHT` en pleine
                        lumière ; matériau absent de la table → matériau par défaut, signalé
                        une fois.
                        Fait : `AxionRenderTypes` (composition vanilla, filtrage du
                        téléversement, sans contour), passes 1 puis 2 en lots par type,
                        apparences sur le thread de fond, frontière qui refuse les énumérations
                        inconnues, libération différée au remplacement ; « Précisions de T-b2 ».
                        Java 350 verts (27 nouveaux, dix-sept mutations attrapées) ; le collage
                        Minecraft n'est exercé qu'en jeu, avec T-b4.
                        CI verte : run 37144482783 du commit 8909683, qui porte T-b2 à T-b4 —
                        neuf jobs, les quatre plateformes de la matrice comprises (2026-10-03, après
                        le passage du dépôt en public ; les runs précédents avaient été refusés pour
                        facturation).
                  - [x] **T-b3 — translucide et émissive** : passe 4 à
                        `AFTER_TRANSLUCENT_BLOCKS`, triée par quad et vidée dans le
                        gestionnaire ; passe 5 (`eyes`, additive) ; matrice de capacités —
                        normal, ORM, height et damage sans effet en vanilla (R-1513, R-1493).
                        Plan, d'après le bytecode et les shaders lus le 2026-10-03 :
                        1. émissive d'un matériau CUTOUT : `eyes` ne rejette aucun texel et
                           brillerait dans les trous ; variante « masquée » — RVB de
                           l'émissive, ou blanc, × masque de l'albedo binarisé au seuil —,
                           préparée d'une requête à deux images ;
                        2. passe 5 à `AFTER_ENTITIES`, après les passes 1 et 2 : `eyes`,
                           additive, profondeur non écrite, couleur = facteur émissif en gamma
                           borné à 1 ; sur une surface translucide, dessinée avant elle
                           (R-1570), l'émission est atténuée par sa transparence — déclaré ;
                        3. passe 4 : `entity_translucent_cull` / `entity_translucent`, tri des
                           quads au téléversement ; meshes du plus loin au plus près (distance
                           au carré de leur centre, R-1580), lots consécutifs vidés dans le
                           gestionnaire ; `MAIN_TARGET` ne lie rien : sous « Fabulous », la
                           cible translucide reçoit le dessin ;
                        4. matrice : cartes normal, ORM, hauteur et dommage indisponibles en
                           vanilla, déclarées.
                        Fait : lecture des PNG par un flux — `read(byte[])` les copiait sur la
                        pile de LWJGL, 64 Kio, qu'une texture plus grosse faisait déborder, écart
                        de T-b1 —, émissive masquée, passe 5 `eyes`, passe 4 triée et vidée dans
                        le gestionnaire, matrice ; « Précisions de T-b3 ». Java 365 verts (15
                        nouveaux, onze mutations attrapées). CI verte, même run que T-b2.
                  - [x] **T-b4 — contenu de test, vérifié en jeu** : modèles faits dans
                        Blender (cube texturé embarqué, texture RESOURCE, vitre, grille
                        découpée, panneau émissif, mesh multi-matériau, sol répété, texture
                        PNG de plus de 64 Kio), gardés
                        dans le dépôt et rejoués à chaque étape.
                        Contenu fait le 2026-10-03 par le MCP de Blender, dans `src/devcontent`,
                        branché sur les seuls lancements de développement (R-1790) : sept modèles
                        compilés par `axion-cli`, definitions `axion:test/materiaux/*`, source
                        `src/devcontent/blender/materiaux_t-b4.blend`.
                        Vérifié en jeu le 2026-10-03 par Killian (client de développement, backend
                        VANILLA, 9 assets prêts sur 9, aucun diagnostic de texture ni de matériau au
                        journal) : les sept modèles conformes de jour ; de nuit, bandes et grille
                        lumineuses sans lueur dans les trous ; vitre transparente sous « Fabuleux » ;
                        F3 + T sans perte. Le collage Minecraft de T-b1 à T-b3 est ainsi exercé.
                        CI verte, même run que T-b2.
            - [x] **T-c** — atlas AXION des textures ≤ 256² (meshes dans `[0,1]`).
                  Plan (2026-10-03, d'après le code et le bytecode de `MipmapGenerator` lus) :
                  1. **Un atlas par chargement d'asset et par filtrage** (au plus proche, linéaire) : les
                     textures préparées, variantes comprises, de côtés ≤ 256, dont chaque mesh qui les
                     désigne a ses UV dans `[0,1]` ; au moins deux par groupe. Les autres restent
                     individuelles. Cycle de vie inchangé : la page est une texture de l'asset comme les
                     autres, enregistrée sous `…/<chargement>/atlas/<page>`, libérée avec lui ;
                  2. **Disposition** : marge de `2^L` texels (`L` = réglage des mipmaps) remplie selon
                     l'échantillonnage — texels enroulés en répétition, bord recopié en écrêtage —, ce
                     qui rend au bord le texel que la texture seule aurait rendu, à tous les niveaux ;
                     emplacements alignés et arrondis à `2^L` ; rangées par hauteur décroissante ;
                     largeur puissance de deux, côtés ≤ 4096 (R-570) ; débordement → page suivante ;
                  3. **Mipmaps par tuile** (`MipmapGenerator` sur la tuile margée, comme la texture
                     seule — Forge ne remplit pas un niveau au-delà de `log2(min(l, h))`, que la marge
                     garantit), recopiés niveau par niveau dans la page ;
                  4. **UV** : transformation affine par texture, appliquée à l'émission des sommets ;
                     l'asset sert une région (texture liée + transformation), un type de rendu par page ;
                  5. échec de composition → textures du groupe préparées une à une, signalé ;
                  6. tests sans Minecraft (disposition, marges, UV, éligibilité, cycle de vie, composition
                     sur tableaux) ; en jeu : panneau (trois tuiles linéaires) et un modèle d'essai
                     d'atlas fait dans Blender (petites textures contrastées, bords à 0 et 1).
                  Hors portée, nommé : atlas commun à plusieurs assets ; `max_texture_size`, option de
                  compilation que Java ne reçoit pas (format).
                  Fait : `AtlasLayout`, `AtlasTexels`, `AtlasPlan`, `TextureRegion` ; pipeline en deux
                  temps (décodage, puis texture seule ou page) ; « Précisions de T-c ». Java 393 verts
                  (28 nouveaux, douze mutations attrapées). Vérifié en jeu le 2026-10-03 par Killian,
                  contenu `axion:test/materiaux/atlas` (source `atlas_t-c.blend`) : pages de 256×96 et
                  256×160, texture répétée restée seule, panneau en page de 1024×288 ; bords intacts.
                  CI verte : run 37147205392 du commit 48c5f13, neuf jobs, quatre plateformes.
            - Hors portée, nommé : usage natif (C-60/C-63), multijoueur, `.mtl` et buffers
              externes en jeu (C-20/C-21), décalques (C-69), `TINTABLE`, usure (C-47),
              `max_texture_size`, `uv1`.

### Definition of Done de M3 — vérification du 2026-10-12, prononcée par Killian le 2026-10-17

Grille du CDC §37.3 (`sed -n '7320,7366p' docs/spec/AXIONENGINE_Cahier_des_Charges_v1.0.md`), vérifiée sur le
commit c6e1369 (CI verte). Deux audits des composants, physique et rendu, en lecture seule ; leurs
constats repris ici ont été recoupés sur les points décisifs. **Verdict : M3 ne peut pas être prononcé
en l'état.**

**Jalon terminé**

- [x] Critères d'acceptance (PARTIE 37.2) tenus en CI : chute libre à 1 % (tranche A), empilement 60 s
      et aucune traversée en 10 min (tranche B, monde des GameTests figé en 636eb56), aucune erreur GL
      (T-471), état restauré (T-472), bascule sous shaderpack (T-480, T-490). **Vérification mécanique
      incomplète** : `MilestoneTestsCoveredTest` ne compte que M0 et M1, et ne lit pas `src/devcontent`
      (GameTests, banc de rendu). Rejouée à la main pour M3 : 41 des 44 tests présents ; T-308, T-309 et
      T-493 exclus par ADR-128. Mais **T-550 est compté à tort** : ses dix fonctions `t550_` (ax-asset)
      vérifient les LOD, alors que T-550 est un test de C-67 (CDC:2431) ; aucun test du Debug Renderer
      ne le porte.
- [x] **JAR installable et jouable produit par la CI** — fait par E2 (8300c78, job `jar-complet`).
      Constat du 2026-10-12 : la CI construit et valide un JAR partiel
      (natifs de l'hôte) ; les natifs des quatre plateformes sont téléversés à part, jamais réunis dans
      un JAR complet.
- [x] Aucune régression : CI verte sur la matrice (c6e1369), suites Rust (933) et Java vertes.
- [ ] **Benchmarks du périmètre exécutés et archivés** : B-01, B-03, B-11, B-12, B-14, B-16, B-17 n'ont
      ni harnais ni `benchmarks/results/` (R-2230, R-2231) ; le suivi plaçait les benchmarks en M12, ce
      que contredit la DoD de chaque jalon. Tranché : en M12 (ADR-131, repris par ADR-146).
- [x] **CHANGELOG** — M1 et M3 écrits (21f8e87), tenu depuis. Constat du 2026-10-12 : arrêté à M0.10.

**Composant terminé** — aucun des douze ne coche toute la grille. Écarts, par nature :

- Tests absents ou mal étiquetés : T-550 (ci-dessus) ; C-40 : T-390..T-392 et T-827 ni attribués ni
  nommés ; C-60 : T-475..T-478, T-481..T-485 non attribués ; invariants T-006 (INV-01), T-011
  (INV-03), T-012 (INV-04), T-019 (INV-12) absents ; tests de colliders de `collider.rs` sans préfixe
  `t310_` ; T-870 attribué à C-26 et à C-47, non tranché.
- Métriques et budgets : aucune métrique de rendu exportée (§31.1) ; métriques du budget
  `max_active_bodies` déclarées, jamais alimentées ; mémoire des mondes physiques non comptée (INV-08) ;
  textures hors budget GPU (R-750) ; pas de budget par étape (R-661, étapes 1 et 15 non mesurées) ;
  surcharge GPU (T-484, éviction réelle) non testée ; temps de construction des tuiles et requêtes non
  mesurés.
- Fonctionnalités partielles : aucun niveau Q-0..Q-4 (natif figé à Q-1) ; variantes PARALLAX,
  CLEARCOAT, SHEEN, ANISO et carte de hauteur renvoyées « à C-63 » sans jalon ; `AxionApi.render()
  .capabilities()` (R-1495) non fait ; `collision_group` et `collides_with` validés puis ignorés ; CCD
  automatique non testée en anti-traversée ; impulsion maximale agrégée par sous-pas et non par tick ;
  « parallélisable » (R-650) non prouvé ; `SimMode::Client` jamais appelé.
- Documentation : PHYSICS.md et une doc du rendu absents ; README et CHANGELOG à M0 ; rustdoc de
  `ax-physics/src/lib.rs` périmée.
- Suivi : cases C-31, C-32 et C-61 encore ouvertes.

Déjà reportés par décision (non comptés comme écarts) : ADR-121, ADR-122, ADR-123 §9, ADR-125,
ADR-127 §1-4 et §8-9, ADR-128, ADR-130, et les décisions de Killian consignées (ballon, DM-07,
amortissement dans l'eau, `/axion remove`).

**Plan de clôture proposé (tranche E)**

- [ ] **E1 — sans décision** — fait le 2026-10-12 et le 2026-10-13, sauf ce qui attend une décision :
      - [x] T-550 porté par le Debug Renderer, LOD réétiquetés, préfixes `t310_`,
            `MilestoneTestsCoveredTest` étendu à `devcontent` et aux exclusions d'ADR-128 (a1e73d3).
      - [x] Invariants : T-006 (INV-01, 6fff088), T-019 (INV-12, e8bd320), T-011 (INV-03, 3d6c888),
            T-012 (INV-04, ac714fb, 8 traversées au pire tick établi). T-019 et T-011 ont trouvé des
            chemins non affirmés, gardés depuis (`AuthoritativeThread.require`, affirmations du render
            thread) ; le `lint-no-mod-names` de `ci.yml` renvoyait à T-014, il renvoie à T-006.
      - [x] **T-015 (INV-07, R-032) fait le 2026-10-17** : `crates/ax-ffi/tests/jvm_isolation.rs`.
            `JNIEnv` n'est pas `Send` (vérifié à la compilation) : une tâche du pool ne peut pas
            l'emporter ; aucune source livrée n'attache un thread ni ne retrouve la JVM ; `JavaVM`
            n'est qu'un paramètre du pont de C-14, jamais gardé ; `jni` n'est dépendance que
            d'`ax-ffi`, sans `invocation`. Six mutations rouges, une par règle.
      - [x] Groupes de collision transmis (R-980, ADR-132, bb29c8b) : tuiles du monde dans `world`,
            groupes de la definition écrits dans PHYS, noms réservés seuls tant que le registre des
            groupes tiers n'existe pas.
      - [x] **Registre des groupes de collision tiers fait le 2026-10-16** (ADR-132 A1) :
            `dev.axion.definition.CollisionGroupRegistry` lit `data/<ns>/axion/collision_groups/**.json`
            par un écouteur de rechargement placé avant les definitions. JSON strict, au plus
            `collides_with`, masque par défaut du groupe ; bits 8 à 31 dans l'ordre des identifiants,
            24 au plus ; refus nommés (E-7001) au point fixe — un masque qui nomme un groupe absent,
            refusé ou en trop tombe avec lui. Une definition qui nomme un groupe inconnu est refusée
            avec son chemin ; la registry des definitions garde le registre contre lequel elle a
            validé, et `AssemblyRuntime` y résout les bits. `CollisionFilter` ne garde que les
            réservés et l'écriture dans PHYS. Schéma 1 publié élargi (`anyOf` réservé | identifiant,
            `x-axion-registry`), tout document d'hier encore valide. Tests : `CollisionGroupRegistryTest`
            (11), huit mutations rouges ; GameTest `unGroupeTiersNeHeurteQueCeQueSonFichierNomme` :
            vert au `runGameTestServer` du 2026-10-16 (10 tests requis, tous verts ; « 1 groupe(s) de
            collision tiers chargé(s), 0 refusé(s) », 14 definitions, 0 refusée) — le cube du groupe
            `axion:test/fantome` traverse un cube ordinaire et repose sur la dalle ; rouge sous mutation
            (masque ignoré par `AssemblyRuntime` : le cube repose à y = −57,0 sur l'autre, la dalle
            étant à −58,0). `AxionRuntimeTest` : registre transmis aux definitions, changement
            journalisé (trois mutations rouges).
            Relevé au passage, hors de cette case : `AssemblyRuntime` garde les registres du démarrage
            du serveur, un `/reload` ne lui parvenait pas — **corrigé le 2026-10-17** : il lit les
            registres courants du runtime, definitions et assets. GameTest
            `uneDefinitionAjouteeParUnRechargementPrendCorps` : rouge avant le correctif (assembly
            sans corps, immobile à y = −55,0, la dalle à −58,0), vert après (11 tests requis).
      - [x] CCD automatique au-delà de `|v|·dt > 0,5 × min_dim` (fiche 5.23), testée en
            anti-traversée contre une plaque cinématique et une plaque fixe (9df33d4). Elle
            n'existait pas : `rapier` 0.35 ne balaie de lui-même que les colliders fixes.
      - [x] Budgets mesurés par le natif alimentés à chaque tick (cfb33e0) : `max_active_bodies`,
            `submit_ns`, `native_mem_bytes` (partiel), budgets de durée des jobs (jauge du dernier
            tick, non plus le cumul).
      - [x] CHANGELOG M1 et M3 (21f8e87), rustdoc d'`ax-physics` (5dad2f7), PHYSICS.md (0b17a97),
            RENDERING.md (127e886, R-1514).
      - [x] **ADR-133 accepté le 2026-10-13 (option A pour D1, D2, D3).** D3 fait (1ebdb8a) : textures
            comptées dans `budgets.gpu_mem_bytes`, éviction LRU des assets entiers par `MeshCache`, pour
            les deux backends. D1 fait (430bf64) : `JavaMetrics` fusionné à l'export, budgets du rendu et
            `idle_hook_ns` alimentés ; commande cliente d'un client relié à un serveur distant faite le
            2026-10-16 (10fb013, `/axion metrics export client`, ADR-144 §2), **vérifiée en jeu le jour même**
            sur un client relié au serveur dédié : son export porte les métriques de rendu vivantes (préparation
            du rendu, instances visibles, backend, objets GL), celui du serveur les a à zéro ; triangles et
            mémoire de maillage nuls côté client, aucun modèle n'y étant compilé avant C-51 (M4). D1 fait ; 
            reste à cette case R-501 (protocole de B-08, D2). D2 fait, sous effort maximal : allocateur compteur global (794b1c9),
            deux comportements indéfinis trouvés par Miri et corrigés (8296228, 38e63ff : Miri vert),
            arrêt du pool de jobs qui attend ses workers (2bb21a3 : le bilan exact ne dépend plus de
            l'ordonnanceur). B-08 joué (38e63ff, poste de développement : chiffres non publiés,
            R-2252) : sur le pas physique, la dérive de la machine entre les deux passes dépasse
            l'effet : **R-501 non tranché**, protocole à revoir (alterner les variantes, ou
            allocations par tick × surcoût). **Tranché le 2026-10-16 par le calcul (ADR-133 A1)** :
            `alloc_events` compte les allocations sous un allocateur qui ne fait que compter (test
            `r501_allocations` : 10 000 exactement pour `small_allocations`, compte de la charge
            physique reproductible) ; `r501::judge` et le binaire `bench-r501` (6138ba6). Campagne
            B-08 normative au commit 6138ba6, puis verdict : **R-501 tenu** ; 4 327 allocations pour
            `physics_ticks`, dont 3 191 sur ses 20 pas — les durées, du poste de développement, ne
            se publient pas (R-2252). Mesure publiable en M12 (ADR-131).
      - [ ] **Cases C-31, C-61 : non cochées, à raison** (motifs mis à jour le 2026-10-17, ADR-146).
            C-31 : joints (M4) et attaches (M5) renvoyés ; sa colonne 4 d'ADR-146 est vide depuis le
            2026-10-17 (R-1011, second temps de DM-07). C-32 cochée le 2026-10-17 : amendement A1 d'ADR-137 (ADR-148) et `collision.resolution`
            (ADR-147) faits. C-61 : la tranche T4+ suit ses composants — R-742 (M4, M6), R-743
            (C-69, M9), indicateur de capacités (C-73, M5) ; les métriques de rendu sont faites.
- [x] **E2 — JAR complet en CI** (8300c78) : `buildNatives` reprend les natifs déjà construits
      (`-Paxion.prebuilt`, empreinte vérifiée), `packageNatives` devient un `Sync`, et le job
      `jar-complet` réunit les quatre natifs de la matrice, construit en mode release — qui refuse
      un JAR partial — et téléverse `axion-jar-complet`. Vérifié en CI (run 38319930803) : quatre
      cibles reprises, `validateJar` vert, artefact de 16,9 Mo. Dette relevée au passage : la
      bibliothèque Linux pèse 43 Mo contre 4 Mo ailleurs, sans doute ses informations de débogage
      embarquées ; à vérifier, puis à séparer du binaire publié.
- [x] **Reste de M3 selon ADR-144** (2026-10-16) — tout fait le jour même :
      - [x] **T-483 fait le 2026-10-16** : un pack de test (`src/devcontent/resourcepacks/axion_banc_pack`,
            posé neuf par chaque tâche de banc) remplace la texture de bois du modèle `ressource` par du
            magenta ; le banc l'active puis le retire par le `PackRepository` et recharge. Vert dans les
            deux backends : en natif, bois (86,8 ; 63,4 ; 42,9), magenta (149,0 ; 30,0 ; 149,0), bois
            revenu à l'identique ; en vanilla, (70,2 ; 48,9 ; 27,9), (125,0 ; 0,0 ; 125,0), revenu.
            Mutation (textures non rebâties au rechargement) : T-483 rouge, T-503 resté vert.
      - [x] **T-476 fait le 2026-10-16** : deux panneaux translucides de test (`translucide_rouge`,
            `translucide_bleu`, quads double face en BLEND, glTF écrits à la main), rouge à 2 blocs de
            la caméra, bleu à 3 ; au centre projeté du panneau du fond, le rouge doit l'emporter sur le
            bleu d'au moins 20 sur 255 (`jugerT476`, hors shaderpack). Vert dans les deux backends :
            rouge 104,0 / bleu 72,0 en natif, 103,1 / 71,6 en vanilla. Mutations jouées au banc natif :
            ordre inversé → T-476 rouge (72,0 / 104,0) ; libération de texture sautée → T-481 rouge
            (textures [38, 56] et [29, 47]) alors que T-492 restait vert.
      - [x] **T-481 fait le 2026-10-16** : `AxionTexture` compte ses textures vivantes (téléversées, pas
            encore fermées) ; le banc les relève à chaque bascule et juge qu'un même backend en tient
            le même nombre à chaque passage, non nul (`jugerT481`, à côté de T-492). Banc natif vert :
            [9, 9] sur le natif, [9, 9] sur vanilla, tous les autres verdicts verts. Mutation à jouer
            avec T-476 (une seule passe du banc).
      - [x] **T-484 fait le 2026-10-16** (premier palier de R-750) : `GpuDegradation`
            (`dev.axion.render`) tient les paliers NOMINAL → UNLOADING (déchargement des assets non
            visibles) → UNRESOLVED (tous visibles, leviers suivants avec C-64 et la M6) ; descente
            immédiate, remontée d'un palier à la fois après 30 s sous le seuil et 10 s au moins entre
            deux (SM-02, §25.6) ; chaque transition journalisée avec sa cause — octets, budget,
            déchargements (§19.12, R-1880) —, palier en jauge `axion.render.gpu_degradation_level`.
            Remplace l'avertissement unique d'`AxionRenderPass`. `GpuDegradationTest` (5 tests),
            rouge sous mutation (écart de 10 s retiré). `DegradationEvent` et overlay : avec l'EventBus
            (ADR-137) et C-73 (M5).
      - [x] **T-390 et T-391 faits le 2026-10-16** : `StageLog` et `check_order` dans
            `ax-physics/src/scheduler.rs` — l'ordre suivi, confronté à R-660 (hors du bloc des sous-pas
            3-6, il ne recule jamais) ; les mondes journalisent 4 et 6 à chaque sous-pas
            (`executed_stages`), la session FFI l'étape 1 (submit, puis préparation du collect) et
            l'étape 15 (récolte et écriture, destruction des mondes vides exclue) ; métriques
            `axion.sim.last_step_commands_ns` et `axion.sim.last_step_serialization_ns` ; en debug,
            `check_order` à chaque tick, si bien que tout test ABI qui joue un pas hors de R-660 échoue.
            Tests : `t390_*` (scheduler, monde), `t391_*`, `sim_step_metrics_abi` ; mutations
            (commandes après le pas, étape 1 non mesurée) rouges. Les budgets par étape restent à C-77
            (ADR-144 §4).
      Puis, en effort max : amendement A1 d'ADR-137 (avertissements jusqu'au journal ; fait le
      2026-10-17, ADR-148). Tranchés par
      Killian le 2026-10-16 : registre des groupes de collision tiers (ADR-132 A1, fait le jour même),
      R-501 par le calcul en M3 — allocations d'un pas × surcoût d'une allocation de B-08 —, mesure
      publiable en M12 (ADR-133 A1) : **fait le 2026-10-16**, R-501 tenu (voir la case ADR-133).
- [ ] **Décisions de Killian du 2026-10-16, après l'audit de la DoD de M3** (deux sous-agents en lecture
      seule, physique et rendu) :
      - **DM-07 en M3, en deux temps.** D'abord, côté Java sans ABI : registre data-driven
        `physics_materials` (héritage `parent`, bibliothèque de base en datapack, R-171, R-1030..R-1032)
        et `block_materials` au format du §11.4 (`by_block` → `by_tag` → `default`, R-1040, R-1041)
        branchés sur le frottement et la restitution des tuiles (T-840, T-841). Puis, en effort max et
        par un ADR : le matériau des parts d'assembly jusqu'au natif (ABI), puis le ballon de test.
        Remplace le report « au câblage des definitions physiques ».
        - [x] **Premier temps fait le 2026-10-16** ([ADR-145](../docs/decisions/ADR-145.md), ratifié le jour
              même : noms de DM-07 tout facultatif, valeurs sourcées et de conception, fusion par
              identifiant, matériaux de référence ajoutés). `PhysicsMaterials` (héritage au point fixe,
              acier générique `GenericSteel` pour ce qu'aucun ancêtre ne déclare, unités et plages de
              DM-07, Tabor de R-1038 journalisé une fois par matériau) ; `BlockMaterialMappings` (§11.4,
              fusion par identifiant, entrées refusées nommées) ; `BlockMaterials` ne garde que le
              contact et prend l'ordre de déclaration des étiquettes ; écouteurs dans l'ordre matériaux,
              groupes, mappages, definitions ; les tuiles lisent le mappage courant du runtime ; la
              ressource fixe `axion/world/block_materials.json` est retirée. Bibliothèque de dix-huit
              matériaux (les onze de R-1030, glace, glace bleue, sable, terre, slime, miel, corde),
              grandeurs sourcées par une recherche documentaire (27 références, `MATERIALS.md`), lacunes
              nommées. Une definition qui nomme un matériau non déclaré avertit (R-1032) ; les cinq
              exemples n'en nomment aucun. Précision d'ADR-145 : frottement et restitution sont des
              coefficients de couple, de conception, et ceux des tuiles sont conservés. Tests :
              `PhysicsMaterialsTest` (T-840, T-840b, R-1038), `BlockMaterialMappingsTest` (T-841),
              `BlockMaterialsTest` (T-375), `DefinitionRegistryTest`, `AxionRuntimeTest`.
        - [x] Second temps, fait le 2026-10-17 par [ADR-149](../docs/decisions/ADR-149.md) : le matériau des
              parts d'assembly jusqu'au natif (index DM-07 des `ColliderDesc`, modes de combinaison), puis le
              ballon de test.
      - **L'effort max après le reste de M3** : R-1011, amendement A1 d'ADR-137 et second temps de DM-07
        faits le 2026-10-17, en effort « extra ».
      - [x] **[ADR-146](../docs/decisions/ADR-146.md) accepté le 2026-10-17** — portée de la DoD de M3,
            composant par composant (modèle d'ADR-137) ; Killian retient les sept propositions. Partent,
            avec jalon et preuve : 28 overlays de C-67 avec leurs systèmes (M4 à M9) ; métriques des
            requêtes et moitié Java de R-651 avec les roues de C-33 (M5) ; `CompiledDefinition` avec
            C-51 (M4) ; surcharge des budgets de frame avec C-77 (M5), R-300 avec IF-05 (M4) ; étape 14
            avec C-37 (M4). Cases périmées mises à jour le même jour.
      - [x] **Reste avant de prononcer M3** (colonne 4 d'ADR-146) — **vide le 2026-10-17** ; M3
            **prononcé par Killian le 2026-10-17** (`COMPLETED_MILESTONES`, `MilestoneTestsCoveredTest`
            étendu à M3, trouvé vert par un essai à blanc avant le prononcé) :
            - [x] overlays `aabb`, `bodies`, `contacts`, `normals`, `world_tiles`, `center_of_mass`
                  (§1), faits le 2026-10-17 — amendement A1 d'ADR-121 : `DEBUG` au schéma 2, plages
                  par overlay et repère (corps, ou monde relatif à la caméra de l'appel). Tranche
                  native et Java dans le même envoi ; Killian a choisi l'effort « extra » au lieu du
                  maximal prévu (« je me met en extra pas max go »). T-550 étendu à chacun (tests
                  natifs, ABI, lecture Java, verdict « overlays de debug » du banc de rendu) ;
                  huit mutations rouges ; le lecteur Java refuse désormais tout schéma autre que 2
                  (il acceptait tout schéma ≥ 1) ;
            - [x] temps GPU par passe du backend natif (§2), fait le 2026-10-17 : horodatages GPU
                  (`GL_TIMESTAMP`, car Minecraft tient un `GL_TIME_ELAPSED` sur la frame sous F3),
                  lus sans attendre ; jauges `axion.render.gpu_*_ns` ; `GpuPassTimingsTest`, huit
                  mutations rouges ; banc natif vert (temps GPU par passe, T-471, T-492, T-503) ;
            - [x] garde GL et R-741 : R-741 porte sur le dessin du backend ; ADR-126 précisé (§3) ;
            - [x] `collision.resolution` (§4), fait le 2026-10-17 : [ADR-147](../docs/decisions/ADR-147.md),
                  un nombre de voxels, 100 000 par défaut, de 10 000 à 1 000 000, choisis sur la
                  campagne `bench-decomp` ; conversion déterministe en résolution par axe de
                  `parry3d` ; corpus de R-562 complété d'un solide décomposé (encoche) ;
                  `COMPILER_VERSION` 14 ; quatre mutations rouges (défaut changé, résolution figée, axe oublié,
                  arrondi inférieur) ;
            - [x] R-1011 (C-31), fait le 2026-10-17 : une impulsion de contact par paire et par tick,
                  la plus forte des sous-pas ; au-delà du plafond, un événement se fond dans le premier
                  de même identité au lot (genre, assemblies, nodes), sinon il est perdu — l'un et
                  l'autre comptés (`axion.sim.events_aggregated`, `axion.sim.events_dropped`) ; mise
                  en œuvre dans ADR-113 ; 14 mutations rouges ; effort « extra », au choix de
                  Killian ;
            - [x] [ADR-148](../docs/decisions/ADR-148.md) accepté le 2026-10-17 : l'amendement A1
                  d'ADR-137 passe par une fonction ajoutée à IF-06 (`axion_asset_diagnostics`, ABI 4),
                  un journal Java vidé à chaque tick (refus d'un rechargement compris) et le message
                  d'un échec par le même chemin ; Killian retient les trois points ;
            - [x] amendement A1 d'ADR-137 (C-32), fait le 2026-10-17 par ADR-148 : les avertissements
                  d'une compilation, et le motif d'un refus, une fois par compilation au journal du
                  jeu, rechargements compris ; 13 mutations rouges ; effort « extra » ;
            - [x] second temps de DM-07, fait le 2026-10-17 — mise en œuvre dans ADR-149, vingt et une
                  mutations rouges, 13 GameTests verts ; par [ADR-149](../docs/decisions/ADR-149.md), accepté le
                  2026-10-17 (six points et le ballon, chacun selon la proposition) : table DM-07 par
                  l'opcode `SET_PHYSICS_MATERIALS`, index stables et rechargement appliqué ; index par
                  collider (sa part) et par tuile (ABI 5) ; modes de rapier, le plus fort l'emporte ;
                  matériaux des colliders dans les événements ; roulement en M3 ; ballon modélisé dans
                  Blender ; effort « extra ».
- [x] **E3 — décisions de Killian** — [ADR-144](../docs/decisions/ADR-144.md), 2026-10-16 : niveaux Q-0..Q-4 et
      variantes `PARALLAX` et suivantes renvoyés avec leurs sous-systèmes (§1, accepté) ; commande cliente
      de D1 (§2, acceptée, faite) ; attribution affinée des tests hors liste (§3), métriques des étapes en
      M3 et budgets par étape avec C-77 (§4), R-1495 avec le fournisseur d'`AxionApi` (§5) : **ratifiés le
      2026-10-16**. Tranchés ensuite le même jour : registre des groupes de collision tiers (ADR-132 A1,
      fait), protocole de R-501 (ADR-133 A1). Avant ADR-144, la liste : attribution par ADR de T-390..T-392, T-827, T-475..T-485 et T-870 ;
      benchmarks du périmètre en M12 (décidé le 2026-10-12, ADR-131) ; ADR-133 (D1 à D3) ; format
      du registre des groupes de collision tiers (ADR-132) ; niveaux Q-0..Q-4 en M3 ou plus tard ; jalon des variantes
      PARALLAX et suivantes ; R-1495 ; budget par étape (R-661).

---

## M4 — Réseau, animation, culling/LOD, joints, persistance (ouvert le 2026-10-17)

Ouvert le 2026-10-17, au prononcé de M3. Fiche du jalon (PARTIE 37.2) :
`grep -n '^### M4 ' docs/spec/AXIONENGINE_Cahier_des_Charges_v1.0.md` — C-34, C-37, C-51, C-52, C-64, C-65,
C-66. Livrable : multijoueur fonctionnel, objets animés, LODés, persistés. Acceptance : bande passante
sous plafond ; interpolation fluide à 200 ms et 20 % de perte ; joints conformes ; animation conforme
glTF ; sauvegarde exacte. Tests : T-330..T-334, T-360..T-368, T-410..T-425, T-430..T-437,
T-520..T-524, T-530..T-533, T-540..T-542.

- [x] **Séquencement de M4** — lecture faite le 2026-10-17 (fiches de la PARTIE 5, PARTIES 10, 18, 19, 21
      et 22, état du code), constats décisifs revérifiés le 2026-10-18. **Décidé par Killian le
      2026-10-18** : le réseau d'abord ; un ADR de frontière par chantier, l'ABI montant à chacun (Java et
      natif partent dans le même JAR, le handshake exige l'égalité ; une hausse recompile le cache
      d'assets, l'ABI entrant dans sa clé). L'ordre des chantiers suivants se propose à la fin du réseau.
      **Ordre décidé par Killian le 2026-10-22** : joints, persistance, culling et LOD, animation. Le
      multi-corps d'abord : il fixe la forme de l'état que la persistance (§22.1), les snapshots (§21.5)
      et le graphe de scène transportent ; IF-05 avant l'animation, qui y ajoute ses palettes.
      - Constats qui pèsent sur l'ordre :
        - un client relié à un serveur distant n'a ni modèles ni definitions, et dessine chaque assembly en
          boîte de repli : modèles et definitions ne se chargent que par
          le rechargement des données du serveur (`AxionForgeEntrypoint.onAddReloadListener`). Rien de ce
          que M4 ajoute ne serait visible en multijoueur avant d'y remédier (R-1640, étapes 4 et 5 de C-27) ;
        - le CDC ne définit aucun des tests T-330..T-334 (C-34), T-520..T-524 (C-64), T-530..T-533 (C-65),
          T-540..T-542 (C-66) : `ID-MAP` ne leur connaît que la ligne de plage de leur fiche, et T-541
          n'y figure pas. D'autres tests de M4 supposent un autre jalon : T-415..T-417 et T-365 (un
          véhicule, M5), T-431 et la part « déformation » de T-424 (M6, M7). T-713b..f (C-52),
          T-823..T-829 et T-950..T-959 ne sont déclarés par aucun jalon ;
        - une assembly ne porte qu'un corps côté natif (`ax-physics/src/sim.rs`) : les joints demandent
          d'abord le multi-corps ;
        - le natif n'a qu'un verrou de session (`ax-ffi/src/context.rs:43`) : en solo, une préparation de
          rendu par frame (IF-05) attendrait le pas physique du serveur intégré, et R-300 ne tiendrait pas ;
        - restent à fixer par ADR : IF-05 (`AxionCameraDesc` n'est pas défini), le format des sections
          `SKEL` et `ANIM` (DM-10), les structures des joints, le handshake de 21.3 (sans `det_profile`,
          que 5.12bis exige) et l'échelle des positions de 21.5 (`i32` à 1/1024 de bloc : ±2 097 152
          blocs, quand la bordure vanilla est à 30 millions).
      - Chantiers et tranches proposés, le détail allant à l'ADR de chacun :
        - réseau (C-51) : canal et codec, handshake et registres, assets côté client, snapshots et deltas,
          interpolation, harnais de joueurs simulés ;
        - persistance (C-52) : NBT complet et reprise des vitesses et du sommeil, budget de chargement
          (R-1730), journal latéral ;
        - animation (C-37, C-30, C-66) : DM-10 et `COMPILER_VERSION` 15, `ax-anim`, graphe vivant (étapes 2
          et 14), IF-05 et palettes, skinning GPU puis CPU (R-742) ;
        - joints (C-34) : multi-corps natif, types et réglages, étape 5 et ruptures, grippage, frontière ;
        - culling, LOD et instancing (C-64, C-65) : `ax-render-prep`, `LODM` chargée, IF-05 et workers,
          regroupement, chemin indirect, paliers de R-750.

**Chantier réseau (C-51)** — [ADR-150](../docs/decisions/ADR-150.md), accepté le 2026-10-18 (sept points,
chacun selon la proposition) : l'entité de Minecraft porte la visibilité, `axion:main` l'état ; chaque
client compile ses modèles (resource packs, puis mods ; le serveur garde `data/`) ; handshake à la
connexion avec `det_profile` et `C2S_Handshake` ; registres en JSON compressés par le zstd du natif
(ABI 6) ; positions absolues en `i64`, deltas en `i32` ; harnais de joueurs simulés et un essai réel.
T-415..T-417 partent en M5, la part « déformation » de T-424 et T-823..T-829 en M6.
**Terminé le 2026-10-22** : CI de b05be4a verte ; l'essai réel est clos sur la preuve du harnais.

- [x] 1. Canal et codec (`dev.axion.net`, colle dans `dev.axion.forge.net`) : validation,
      fragmentation, refus d'un client sans AXION — T-419, T-422. Fait le 2026-10-18 : canal
      strict (`AxionChannel`, prédicats de `NetProtocol.accepts` contre les marqueurs de Forge),
      `WireReader`/`WireWriter`, `Fragments` (trames de 32 000 octets au plus : sous R-1651 et sous
      les 32 767 octets qu'un serveur Minecraft 1.20.1 accepte d'un client) ; 21 tests, 17
      mutations rouges. Le canal n'a pas encore de message : les premiers viennent en tranche 3.
- [x] 2. Modèles chez le client (D3) — T-421. Fait le 2026-10-18 : `ClientModelReload` (resource packs,
      puis `data/` des mods relu par les packs de Forge), registre et cache du client (`client-cache`),
      rendu sur ce registre, modèle absent averti une fois (`MissingClientAssets`). Banc de rendu :
      verdict « ADR-150 D3 » — un cube du mod rouge que le pack de test remplace en bleu ; le client le
      dessine bleu avec le pack, le serveur ne le voit jamais. 7 tests, 6 mutations unitaires et 2 de
      bout en bout rouges (rendu sur le registre du serveur : D3 rouge ; compilation client jamais
      pompée : banc bloqué). Le banc efface désormais le cache du client, qui masquait la seconde.
- [x] 3. Handshake et registres (D4, D5), `det_profile` et zstd par la FFI, ABI 6 — T-420, T-820c.
      - [x] 3a. Frontière, ABI 6 (2026-10-18) : `axion_det_profile`, `axion_net_compress`,
            `axion_net_decompress` par `NET_OUT` ; `DetProfile`, `NativeNetCompression`. Tests ABI et
            JUnit contre la vraie bibliothèque ; 10 mutations rouges (deux règles redondantes
            retirées : la vérification de taille, que libzstd fait lui-même, et le plafond d'entrée de
            la décompression).
      - [x] 3b. Messages, en Java pur (2026-10-18) : `ServerHandshake`, `ClientHandshake`,
            `ReplicationMode.negotiate` (T-820c), `RegistryContent` (matériaux, groupes de collision,
            definitions ; empreinte FNV-1a 64 sur les textes triés, longueurs comprises) et
            `RegistryMessage` (empreintes vérifiées à la lecture, T-420). 19 mutations rouges.
      - [x] 3c. Colle Forge (paquets de connexion, renvoi du registre au rechargement), instantané du
            registre côté serveur, application côté client, mode de réplication au statut.
            - [x] 3c-1 (2026-10-18, 29 mutations rouges). Java pur : `RegistryAck` (genre 4, ce que le client tient), admission des
                  entrées aux bornes du protocole, `ServerSnapshot` (handshake et trames de connexion,
                  registre seulement hors connexion locale), `ServerPeer`, `ClientSession`,
                  `RemoteRegistry` (même lecteur strict, modèles non exigés). Connexion simulée de
                  bout en bout en JUnit : T-420, T-422, T-820c.
            - [x] 3c-2 (2026-10-18). Runtime : textes gardés par famille, instantané rebâti après les definitions,
                  registre reçu appliqué chez le client et oublié à la déconnexion, modes au statut.
            - [x] 3c-3 (2026-10-18). Colle Forge : trois messages (connexion dans les deux sens, jeu vers le client),
                  décodeurs qui ne lèvent jamais (R-1650), réponse toujours envoyée, renvoi en jeu si
                  l'acquittement ne correspond pas ou après un rechargement.
            - [x] 3c-4 (2026-10-18). Preuves : GameTest de la moitié serveur, banc de rendu (connexion locale),
                  mutations ; ADR-150, CHANGELOG. 15 GameTests verts (2 nouveaux, 2 mutations rouges) ;
                  banc vanilla vert, Forge compte la réponse AXION (« indexed reply 3 ») et le serveur
                  journalise « réplication avec Dev : RECONSTRUCT (...) » ; 3 mutations du décodeur rouges.
            - [x] Essai à deux instances (D8), avec Killian : le chemin distant à travers Forge — registre
                  en connexion, renvoi en jeu après `/reload` — n'est prouvé qu'en Java pur et en GameTest.
                  Killian (2026-10-18) : « Après la tranche 5 (Recommandé) » — un seul essai pour le
                  registre, les snapshots et le mouvement interpolé.
                  Deux passages le 2026-10-20 : serveur dédié dans `run-server` (`runServer`, e2c73d4), client
                  de développement. Prouvé : handshake en RECONSTRUCT des deux côtés, registre de connexion
                  appliqué chez le client (16 definitions, 19 matériaux, 1 groupe), apparitions
                  (`test_cube` ×5, `test/ballon`), chute à 6 blocs vue fluide et bien posée par Killian, F3+B
                  compris ; `/reload` sans casse ; aucun E-5xxx ni exception AXION, arrêts propres des deux
                  côtés. Reste : le renvoi du registre en jeu — un `/reload` à registre inchangé ne renvoie
                  rien, comme voulu ; il faut un datapack posé serveur lancé (prêt : une definition
                  `essai:cube_essai`), puis `reload` — et la reconnexion, assemblies posées.
                  Depuis (2026-10-21), le harnais les prouve à travers le vrai canal Forge : renvoi du
                  registre en jeu (étape 6a) et reconnexion (T-424). Un dernier passage réel, pour ce qui
                  se voit, reste à décider avec Killian.
                  Clos le 2026-10-22 : Killian juge la preuve du harnais suffisante, sans dernier passage.
- [x] 4. Snapshots (D2, D6), fin du pont provisoire — T-410 (banc), T-418 (JUnit) ; T-411 et T-418
      sous charge réelle avec le harnais de la tranche 6 (D8).
      - [x] 4a (2026-10-18, 10 mutations rouges ; « smallest three » : 0,234° au pire mesuré, 0,274° de borne). Codec en Java pur : quantification déclarée par champ (R-1660 : position 1/1024 de bloc,
            vitesses 300 et 100 sur 32 767, emprise 1/256 de bloc), rotation « smallest three » sur 32 bits,
            entrée complète en `3 × i64` ou delta en `3 × i32` (D6), `S2C_Snapshot` (genre 5 : numéro, tick
            serveur, version du descripteur, entrées) et `C2S_Ack` (genre 6 : dernier reçu, entités à
            renvoyer en entier). Chaque delta nomme sa base : une base absente se refuse et se redemande.
      - [x] 4b (2026-10-18). Émetteur par joueur (`SnapshotSender`) : base = dernière entrée envoyée dans un
            snapshot acquitté, fenêtre de 32 snapshots (R-1661) ; NORMAL à `net.snapshot_rate_hz`, LOW endormie,
            échéances entières (15 Hz tenus au tick près) ; rien pour une endormie inchangée (R-1663) ; seau de
            `net.max_bytes_per_second_per_player`, rafale d'une seconde, servi par ancienneté puis distance,
            retards comptés et journalisés (R-1664, T-418 : 4 288 o/s mesurés sous un plafond de 4 096, une seconde
            de rafale comprise, aucune assembly privée d'envoi). HIGH avec le pilotage (M5), « lointaine » avec
            les niveaux du chantier LOD.
      - [x] 4c (2026-10-18). Récepteur (`SnapshotReceiver`) : états reconstitués au bit près, historique de 32
            par assembly, base absente redemandée en entier par `C2S_Ack`. 22 mutations rouges pour 4b et 4c.
            `BodyStateFlags` généré depuis `body_state_flags` (ax-model), avec ses tests de parité.
      - [x] 4d (2026-10-20). Colle Forge et fin du pont : `updateInterval` démesuré (suivi de position de Minecraft
            neutralisé), portée de suivi couvrant `net.sync_radius`, apparition portant la transformation
            complète, `StartTracking`/`StopTracking` pour l'ensemble suivi, données synchronisées `ROTATION`,
            `BOUNDS_MIN`, `BOUNDS_MAX` retirées ; message en jeu vers le serveur pour l'acquittement.
      - [x] 4e (2026-10-20). Preuves : 745 tests JUnit, 15 GameTests ; `SnapshotLinkTest` et 6 mutations
            rouges pour la colle pure ; T-410 au banc vanilla et natif — un cube lâché tombe chez le
            serveur, et chez le client par les seuls snapshots (rouge quand leur application est
            coupée). ADR-150, CHANGELOG.
      - [x] Point ouvert : R-1690, limitation de débit C→S (`net.max_packets_per_second`) — fait avec le
            harnais de la tranche 6 (étape 6e, 2026-10-21).
- [x] 5. Interpolation (D7) — T-412, T-413, T-414 en JUnit ; T-410 et le verdict D7 au banc.
      - [x] 5a (2026-10-20). Java pur : `ServerClock` (arrivée la moins retardée sur 2 s, estimation qui
            glisse à 5 % au plus et saute au-delà de 250 ms), `Interpolation` (Hermite, slerp au plus
            court, emprise, extrapolation bornée puis figement, correction douce de la position et de
            l'orientation, téléportation). 10 tests, 27 mutations rouges. T-413 (200 ms ± 30 ms) : saccade
            0,0042 bloc ; T-412 (38 jetés sur 201, jusqu'à 3 de suite) : écart 0,3179 bloc sous la borne
            de 21.7 au bout du plus long trou (0,3189), aucune téléportation ; T-414.
      - [x] 5b (2026-10-20). Intégration : `RenderClock` par connexion (retard du handshake, pauses d'un
            monde solo exclues) ; l'entité s'y pose à chaque tick, le rendu à chaque frame
            (`renderPose`) ; lissage en trois pas retiré. JUnit vert, 15 GameTests ; bancs vanilla et
            natif verts, T-410 et le verdict D7 (5,986 blocs rendus, 10,29 m/s au plus pour 10,85) ;
            4 mutations de la colle rouges au banc.
- [x] 6. Harnais de joueurs simulés (D8) — T-411, T-418, T-422, T-423, T-424, R-1690 en GameTest ; T-425
      en campagne ; overlay `network`.
      - [x] 6a (2026-10-21). Harnais, dans le contenu de développement (`dev.axion.forge.net`) : un joueur simulé est un
            vrai `ServerPlayer` sur une `Connection` portée par une `EmbeddedChannel` (la recette
            `makeMockServerPlayerInLevel` de Minecraft laisse le canal nul : Forge y lève une NPE) ; la
            connexion AXION est rejouée (trames de login, pair serveur) avant `placeNewPlayer` ; le client
            simulé tient un vrai `ClientSession`, `RemoteRegistry`, `RenderClock` et `Interpolation` ; ses
            acquittements repassent par le vrai canal (`writeInbound`, thread du serveur). GameTests :
            T-410 dans le harnais (chaque état reçu est celui du serveur à son tick), renvoi du registre
            en jeu après un rechargement (resté ouvert à l'essai réel), fin du suivi → oubli.
            18 GameTests verts (3 nouveaux, chacun dans son lot), 6 mutations du chemin réseau rouges, chacune
            sur son test. Temps du client simulé : 50 ms par tick (le serveur de GameTests ne tient pas le
            temps réel) ; scènes posées au deuxième tick (premier rappel par tick non garanti).
      - [x] 6b (2026-10-21). T-411 et T-418 sous charge, et les métriques de C-51 (`NetworkMetrics`, R-500) avec le
            budget « débit réseau par joueur » de 25.2 (R-1850 : consommation, dépassement). 49 cubes lâchés,
            mesuré : T-411 au plafond de 32 768 o/s, 3 345 à 3 981 o/s en moyenne, 16 656 à 16 795 o/s la pire
            seconde, rien de retardé ; T-418 à 2 048 o/s, 1 934 à 2 647 entrées retardées, pire seconde
            3 988 à 3 993 o/s — la rafale du seau d'une seconde, plein au départ —, aucune omission. T-422 dans
            le harnais : trois trames fautives ignorées et comptées, connexion tenue. 21 GameTests, 761 JUnit ;
            13 mutations rouges (5 JUnit, 8 GameTests).
      - [x] 6c (2026-10-21). T-423 : 100 cubes lâchés, 10 joueurs simulés ; mesuré sur trois passages : 6 727 à
            7 652 o/s par joueur, pire seconde 36 500 o/s environ (rafale du seau au départ), 67 à 76 Kio/s
            pour tous ; envoi des snapshots 394 à 676 µs par tick en moyenne, 2,2 à 18,7 ms au pire ;
            décodage des 10 clients 193 à 311 µs par tick. Aucun seuil de temps n'est fixé par 21.11.
      - [x] 6d (2026-10-21). T-424 : un joueur part puis revient ; sa nouvelle connexion reçoit chaque assembly
            en entier, endormie ou non, sans rien redemander (la part « déformation » attend M6). Deux
            intermittences du harnais corrigées (ordre des rappels d'un tick, attente de T-418) ; 23
            GameTests verts trois fois de suite ; 5 mutations rouges.
      - [x] 6e (2026-10-21). R-1690 : les trames du client se comptent par seconde du serveur (20 ticks) ;
            au-delà de `net.max_packets_per_second`, ignorées et comptées (`axion.net.packets_limited`),
            une ligne E-5001 « limitation » par seconde ; cinq secondes de suite et le client est
            déconnecté — un client honnête n'envoie que 20 acquittements par seconde au plus. JUnit et
            GameTest (200 trames par seconde : déconnecté au bout de 5 s, pas avant) ; 24 GameTests,
            762 JUnit ; 8 mutations rouges.
      - [x] 6f (2026-10-21). T-425 en campagne, hors de la CI ordinaire : `AXION_CAMPAGNE=t425 ./gradlew
            :axion-mod:runGameTestServer`. Passage du 2026-10-21 : 72 000 ticks du serveur (une heure),
            20 joueurs simulés, 3 600 apparitions et 3 570 disparitions de cubes, 60 reconnexions, des
            joueurs hors de portée et de retour toutes les 10 s ; 1 330 442 états reçus, tous identiques
            à ceux du serveur au tick qu'ils portent (toutes les assemblies du monde comparées) ; 8,2 min
            de temps mural. La mutation « snapshot daté du mauvais tick » la rougit au premier état.
      - [x] 6g (2026-10-21). Overlay `network` (31.4, ADR-146 §1), rang 32 : l'emprise à la pose dessinée,
            au dernier état reçu, et le trait qui les relie ; en Java seul, hors du masque du natif
            (`nativeMask`). Éteint, il ne calcule rien (R-2280). Bancs vanilla et natif verts, le verdict
            des overlays compte « network 9 » ; 765 JUnit ; 6 mutations rouges (4 JUnit, 2 au banc).
      - [x] 6h (2026-10-21). ADR-150, CHANGELOG.

**Chantier joints (C-34, C-31)** — ouvert le 2026-10-22. Un ADR de frontière, accepté par Killian avant
tout code : multi-corps natif, types et réglages, étape 5 du pas et ruptures, grippage, événements
`JOINT_BROKEN` et `JAMMED`, overlays `joints` et `limits`, ce que portent snapshots et frontière.

- [x] Lecture du CDC et de l'état du natif ; [ADR-151](../docs/decisions/ADR-151.md) **accepté par Killian le
      2026-10-22**, dix points selon la proposition : un corps par node racine (le `b_node` d'un joint en
      crée un), joints impulsionnels de Rapier, schéma de definition 2, étape 5 en après-résolution,
      grippage complet piloté par un désalignement, ABI 7, poses relatives des corps sur le réseau,
      T-330..T-334 définis. T-950..T-953 renvoyés en M7.
- [x] 1. Multi-corps natif (D2) : corps par node racine, colliders par corps, routes multiples, activité
      par assembly ; `CREATE_ASSEMBLY` étendu, `BodyState.node`, ABI 7.
      - [x] 1a (2026-10-22). Cœur natif : `create_assembly_bodies` (tout ou rien, masse de l'assembly
            répartie au prorata des densités), routes racine d'abord, filtre des paires internes
            (§10.4, `user_data` et hook de rapier, sur les seules assemblies multi-corps), activité,
            sommeil forcé, restauration R-181 et FM-22 par assembly, plafond R-613 compté en corps,
            portée au plus proche de ses corps ; `BodyState.node` à l'offset 76. 9 tests, 12 mutations rouges.
      - [x] 1b (2026-10-22). Frontière : `CREATE_ASSEMBLY` en `SimIn` 3 — en-tête de 72 o, corps de 64 o
            (description et node racine), section `NODE` complétée à 8, puis `PHYS` ; module
            `ax-ffi/src/assembly.rs` : colliders posés par la chaîne de leur node, échelle comprise,
            rangés par corps ; `SIM_OUT` 2 (`BodyState.node`) ; ABI 7 ; R-120 sur la chaîne des
            ancêtres (`E-3020`) ; Java : `SimCommandStream.AssemblyBody`, `BodyState.node`, NODE envoyée.
            Correctif au passage : le natif posait les colliders sans la pose de leur node.
            88 suites Rust, 767 JUnit, 24 GameTests, banc vanilla vert ; 22 mutations rouges.
      - [x] 1c (2026-10-22). Java : `AssemblyBodies` (corps de `bodies[]`, `root_node` résolu par son nom,
            introuvable → assembly inerte avertie ; masse de l'assembly répartie par le natif) ; l'état du
            corps racine pose l'entité, ceux des autres corps sont gardés sur elle, son emprise est
            l'union des leurs. Contenu `test/deux_corps` (glTF texte) et trois definitions. 772 JUnit,
            27 GameTests (3 nouveaux) ; 8 mutations rouges (5 au serveur de GameTests, 3 JUnit).
            Observation, à surveiller : sous la mutation « section NODE non envoyée », le test du ballon
            a vu le ballon traverser la dalle, alors que son chemin est alors équivalent (nodes sans
            transformation) ; jamais vu hors de ce passage. Piste si cela revient : la tuile de collision
            de la dalle n'est pas encore posée quand le ballon l'atteint.
- [x] 2. Schéma 2 et compilation (D3) : lecture, `definition-2.json`, `JointDesc` transcrit par Java.
      - [x] 2a (2026-10-22). Lecture du schéma 2 : `SchemaOne.rootOf(version)`, joints aux réglages de
            C-34, `bodies[].mass`, `physics.self_collision` ; le registre lit 1 et 2 ; `definition-2.json`
            publié (`definition-1.json` inchangé). 776 JUnit ; 9 mutations rouges.
      - [x] 2b (2026-10-22). DM `JointDesc` (160 o, `ax-model/src/dm/joints.rs`) et son miroir Java
            `JointDescription` ; `AssemblyJoints` : cohérence d'un joint avec son type (refus au
            chargement au schéma 2, à la transcription au schéma 1), transcription vers les rangs des corps
            et l'annexe des courbes de grippage. Rien ne part encore au natif : la tranche 3 l'y branche.
            781 JUnit ; 14 mutations rouges.
- [x] 3. Joints natifs (D4, D5) : sept types, moteur, friction, étape 5, rupture, événements, métriques ;
      T-330..T-333 au banc.
      - [x] 3a (2026-10-22). Cœur natif dans `ax-physics` : `JointSpec`, `add_joint`, étape 5 (force,
            couple autour de l'ancrage, énergie d'un choc sur le tick), rupture et `JOINT_BROKEN`,
            sommeil (R-631). Les mesures ont contredit D4 et D5 sur Rapier tel que publié — moteur et
            friction mous sous une charge en porte-à-faux, impulsions non physiques — :
            [ADR-152](../docs/decisions/ADR-152.md), tranché par Killian, vendorise Rapier 0.35.3 dans
            `third_party/rapier3d` et le corrige (P0..P3). 26 tests de joints, suite de Rapier verte ;
            13 mutations rouges.
      - [x] 3b (2026-10-23). Frontière : `CREATE_ASSEMBLY` porte les joints puis l'annexe de
            grippage (`jam_points` remplace `_pad`) ; le natif les juge (validité, cohérence avec le
            type et l'assembly, courbe dans l'annexe) et pose leurs repères depuis la pose de repos ;
            le pilote crée corps et joints tout ou rien. Java : corps implicites des `b_node`, envoi
            des joints, `modules.joints = false` ; métrique `axion.sim.last_step_joints_ns`.
            18 tests du décodeur, 12 multi-corps, un test ABI de bout en bout, 9 + 24 JUnit ;
            28 mutations rouges.
      - [x] Restés de D2, constatés le 2026-10-23, corrigés le 2026-10-24 : `physics.self_collision`
            part avec l'assembly, `bodies[].mass` fixe la masse de son corps. 11 tests
            d'`AssemblyBodies`, 2 mutations rouges. Le passage de `self_collision` par
            `AssemblyRuntime` attend un GameTest à colliders qui se chevauchent (étape 7).
      - [x] `StepBreakdown` et le journal des ticks lents montrent l'étape 5 (2026-10-24) :
            `axion.sim.last_step_joints_ns`, entre intégration et contacts. 5 mutations rouges.
- [x] 4. Grippage (D6) : `JAM_JOINT`, `BREAK_JOINT`, `JointState` ; T-334.
      - [x] 4a (2026-10-24). Grippage natif : `Jam` (courbe depuis (0, 1), désalignement nul sans
            effet), `jam_joint` resserre la plage vers la position courante et mène la friction vers
            celle du grippage, rend à f = 1 les réglages d'origine au bit près, `JOINT_JAMMED` à
            l'entrée et à la sortie ; la courbe décodée part avec le joint. 8 tests T-334, 15
            mutations rouges.
      - [x] 4b (2026-10-24). Frontière : `JAM_JOINT` et `BREAK_JOINT` visent un joint par son
            rang ; `SIM_OUT` porte après les emprises la section des joints, préfixée par leur
            nombre, un `JointState` par joint d'assembly éveillée. Java : `JointState`,
            `CollectResult.joints()`, `SimCommandStream.jamJoint` et `breakJoint` ; essai JNI de
            bout en bout (charnière compilée, grippée, rendue, rompue). 2 tests multi-corps
            ajoutés ou renforcés (assembly visée, force et couple), 6 + 3 JUnit ; 29 mutations
            rouges.
- [x] 5. Réseau et dessin (D8, D9) : descripteur 2, poses relatives, interpolation et dessin par corps.
      - [x] 5a (2026-10-24). Le fil. Descripteur 2 et protocole `AXION-2` ; `AssemblyState` porte la
            pose de chaque corps secondaire relative au corps racine (node, position au 1/1024 de bloc,
            rotation « smallest three ») et les bits rompu/grippé de chaque joint, hérités de la base
            quand ils n'ont pas changé. Serveur : le puits d'états reçoit les `JointState`, l'entité
            garde les derniers bits connus ; une racine statique, sans état, prête sa pose à l'entité.
            4 tests de codec, 2 GameTests (charnière rompue reçue par un client simulé, racine
            statique) ; 18 mutations rouges.
      - [x] Racine statique : l'emprise de l'entité suit ses corps secondaires (étape 7a).
      - [x] 5b (2026-10-24). Le client. Les poses secondaires s'interpolent au temps de rendu de la
            racine, appariées par node (ADR-150 D7) ; `BodySkeleton` rattache chaque node à son corps et
            donne le repère de repos de chaque corps depuis `NODE`, comme le natif (`Skeleton`) — un essai
            JNI le recoupe sur une chaîne tournée et mise à l'échelle. 1 + 4 JUnit ; 14 mutations rouges.
      - [x] 5c (2026-10-24). Le dessin. Chaque mesh à la pose du corps qui porte son node, sa
            transformation de repos dans le repère de ce corps, dans les deux backends (`BodyParts`) ; le
            client garde les bits des joints. Contrôle « ADR-151 D9 » au banc de rendu, vanilla et natif :
            silhouette d'une charnière à 1 px des poses du serveur, à 39 px d'un dessin rigide. 6 JUnit ;
            14 mutations rouges, dont un dessin rigide dans chaque backend.
- [x] 6. Overlays `joints` et `limits` (D7) (2026-10-24) : bits 5 et 6, une plage par joint en
      repère d'origine, l'état du joint dans ses drapeaux et sa couleur ; essai JNI sur la charnière
      rompue, contrôle « ADR-151 D7 » au banc de rendu (vanilla et natif). 6 tests natifs, 1 JUnit ; 15 mutations rouges. Les axes `limited`
      de `generic` tracés à la clôture (2026-10-24, six mutations rouges).
- [x] 7. Preuves de bout en bout : GameTests, S-05, documentation (sous-cases faites le 2026-10-24 ; case cochée le
      2026-11-05, oubliée à la clôture).
      - [x] 7a (2026-10-24). Racine statique : `SIM_OUT` rapporte la racine fixe d'une assembly à
            plusieurs corps (décision de Killian), endormie avec les autres ; l'emprise de l'entité suit ses
            corps. 1 test natif, 1 GameTest renforcé ; 3 mutations rouges.
      - [x] 7b (2026-10-24). `tools/assets/joints_essai.py` écrit `test/joints/{porte, pendule, chaine,
            grille}` (glTF texte et definitions au schéma 2), sans Blender ni hasard : deux exécutions, mêmes
            octets.
      - [x] 7c (2026-10-24). `JointsGameTests` : T-330 (le pendule garde son bras), T-331 (le servo ouvre
            la porte), T-333 (la chaîne s'endort entière), T-334 (grippée puis rendue, chaque état reçu par
            un client simulé, `JAM_JOINT` émis par `GrippagesDeTest`), la grille d'un seul tenant ; T-332 par
            la charnière fragile de 5a. 34 GameTests verts ; une mutation du servo en fait échouer trois.
      - [x] 7d (2026-10-24). S-05 au banc (`ax-physics/tests/s05_joints.rs`) : dix chaînes de quatorze
            rotules lâchées à l'horizontale et deux grilles de 10 × 10 plaques soudées, 500 joints, 200 ticks ;
            aucune valeur non finie, aucun joint rompu, deux exécutions identiques au bit près ; le temps du pas
            est affiché, sans seuil (mesures dans ADR-151). Quatre mutations rouges.
      - [x] 7e (2026-10-24). `PHYSICS.md`, section « Corps et joints » : corps, types et réglages, erreurs,
            réseau, overlays ; le format renvoie au schéma publié, les choix à ADR-151. `RENDERING.md` liste
            les overlays tracés. **Chantier joints clos** ; suivant : persistance, ADR accepté avant le code.
      - [x] `t390` attend `[Integration, Joints, Contacts]` par sous-pas (fait en 3a, `tests/world.rs`).

**Chantier persistance (C-52)** — ouvert le 2026-10-25. [ADR-153](../docs/decisions/ADR-153.md) **accepté par
Killian le 2026-10-25**, huit points selon la proposition : schéma NBT 3 (vitesses, sommeil, corps secondaires
en position monde `f64`, état des joints, `axion:custom`) ; état restauré dans `CREATE_ASSEMBLY`, ABI 8, sans
événement ; création endormie et budget R-1730 ; `CustomData`, un blob par mod dans une table CBOR ; journal
latéral à restauration automatique ; T-434 = migration 2 → 3 ; T-435 et T-713b en campagne réelle ; T-437
admet `config/axion-*.toml` ; T-431 avec C-41 (M6).

- [x] 1. Schéma 3 côté Java : clés de D2, migration 2 → 3 ; T-433, T-434 (2026-10-25). `PersistedState`, état lu
      réécrit tel quel avant le premier pas, orientation rendue au bit près ; 820 JUnit, 37 GameTests,
      12 mutations rouges. Le test de la charnière rompue juge la pose relative, plus la pose de repos.
- [x] 2. ABI 8 : section d'état restauré, création endormie, vitesses rendues au réveil ; T-430 (2026-10-25).
      Deux décisions de Killian en cours : drapeau `SUSPENDED` (DM-08) et grippage recentré ; une troisième,
      le correctif P4 de Rapier. Corrigés en chemin : réveil différé des joints insérés, racines fixes hors
      de la gestion d'activité. 823 JUnit, 40 GameTests, suite de Rapier, 21 mutations rouges.
- [x] 3. Budget de chargement (R-1730) (2026-10-25). `LoadQueue` : l'entrée d'une entité met sa création en file,
      avancée sous `persistence.max_load_ns_per_tick`, d'un élément au moins ; coût natif tiré de la soumission
      mesurée. 42 GameTests, 7 mutations rouges.
- [x] 4. `CustomData` et `axion:custom` ; T-432 (2026-10-27). `CustomTable` : map CBOR clés triées, réécrite
      seulement si elle a changé ; plafond contre max(plafond, taille actuelle) ; table illisible gardée
      intacte, en lecture seule. 837 JUnit, 44 GameTests, 20 mutations rouges.
- [x] 5. Journal latéral : écriture, compactage, plafond, restauration ; T-713c, T-713d, T-713e (2026-10-27).
      `dev.axion.persist` et `JournalBridge` ; budget R-1744 mesuré, puis tenu par report des copies ;
      jeton du monde (décision de Killian). 873 JUnit, 51 GameTests, 32 mutations rouges. T-713f passe en
      tranche 6 (banc de rendu, client réel).
- [x] 6. Preuves : T-436, T-437, campagne T-435/T-713b, T-713f au banc de rendu, documentation (2026-10-28).
      **Chantier persistance clos** ; suivant : culling et LOD, ADR accepté avant le code.
      - [x] Correctifs (2026-10-28) : le jeton du journal vit dans l'unique `SavedData` permis par R-1711,
            `axion_registry` (`AxionRegistryData`) ; `JournalBudget` s'arrête avant l'entrée dont le coût
            prévu dépasserait le budget, comme `LoadQueue`. 2 mutations rouges.
      - [x] T-436 (2026-10-28) : `PersistanceMasseGameTests`, 10 000 assemblies, mesure journalisée (ADR-153,
            précisions de la tranche 6). 1 mutation rouge.
      - [x] T-437 (2026-10-28) : audit des fichiers écrits pendant chaque session de GameTests (R-1711),
            JFR et relevé du dossier, intégré à `runGameTestServer` donc à la CI ; aucune violation ;
            3 mutations rouges.
      - [x] Campagne T-435/T-713b (2026-10-28) : `tools/campagne/journal_lateral.py`, trois lancements d'un
            serveur Forge de production — avec AXION, Forge seul, AXION de nouveau. Cinq assemblies perdues
            par Minecraft, restaurées depuis le journal à l'identique ; campagne verte (ADR-153, précisions).
      - [x] T-713f au banc de rendu (2026-10-28) : modèle livré par un datapack du monde, absent chez le
            client ; boîte de repli, client connecté, serveur qui simule et persiste. Vert en vanilla et en
            natif ; 1 mutation rouge.
      - [x] Documentation (2026-10-28) : `docs/schema/persistence-3.md`, NBT 3 et journal latéral à l'octet
            près, confronté au code par `PublishedPersistenceSchemaTest` et `PublishedJournalFormatTest` ;
            `docs/schema` déclaré en entrée de la tâche `test`. 879 JUnit, 7 mutations rouges.
- [x] Intermittence de `r1690_unclientquiinondeleserveurestdeconnecte` (2026-10-27) : le client simulé
      renvoyait l'acquittement d'une trame lue après la fermeture de sa connexion (`ClosedChannelException`),
      selon que la dernière trame du serveur précédait la déconnexion. Cause prouvée par sonde et trace ;
      `JoueurSimule` n'envoie plus rien une fois déconnecté ; test déterministe
      `unClientDeconnecteLitSansRienEnvoyer`, rouge avant le correctif ; six passages verts sur six après
      (deux échecs sur six avant).

**Chantier culling, LOD et instancing (C-64, C-65)** — ouvert le 2026-10-28.
[ADR-154](../docs/decisions/ADR-154.md) **accepté par Killian le 2026-10-28**, quatre questions selon la proposition
(concurrence et verrou de rendu séparé de `SESSION` ; candidats remis par Java à chaque frame ; seuils du
LOD géométrique ; plafond de frame en M4 ou M5). IF-05 et ABI 9 ; T-520..T-524 et T-530..T-533, que le CDC
ne définit pas, définis par l'ADR. Occlusion (C-82) en M9, hors du chantier.

- [x] Décision de Killian sur ADR-154 (Q1..Q4), 2026-10-28.
- [x] 1. Contexte de rendu : `ax-render-prep`, verrou séparé, jobs partagés ; IF-05 réduite au culling de
      distance et de frustum ; Java dessine depuis `AXION_BUF_RENDER_OUT` ; ABI 9 ; T-520, T-521, T-524 (solo).
      - [x] 1a (2026-10-28) : `ax-render-prep`, caméra, candidats, culling scalaire et par lots ; T-520, T-521 ;
            5 mutations rouges.
      - [x] 1b (2026-10-28) : contexte de rendu hors de `SESSION`, `RENDER_IN`, IF-05, ABI 9, emprises publiées,
            lots sur les workers ; T-524 (solo) ; 8 mutations rouges.
      - [x] 1c (2026-10-28) : Java remet les candidats (génération du handle, `NO_CULL`) et ne dessine que les
            retenus ; bancs vanilla et natif verts ; 4 mutations rouges.
- [ ] 2. LOD : `LODM` lue et validée, sélection, hystérésis, `lod_bias` ; T-522, T-475, T-906.
      - [x] 2a (2026-10-28) : sélection pure (`ax-render-prep::lod`) : taille apparente, seuils, hystérésis,
            biais, mémoire par `id` ; T-522 ; 4 mutations rouges.
      - [x] 2b (2026-10-28) : `LODM` lue et validée au chargement, niveau par candidat dans `RENDER_OUT`, Java dessine le
            mesh du niveau ; T-475, T-906. Décidé par Killian le 2026-10-28 : `RENDER_OUT` porte le mesh de
            chaque dessin. 3 mutations rouges. Restent : T-475 au banc de rendu, T-906, l'avertissement Java
            d'une table `LODM` refusée.
- [x] 3. Plafond et échéance ; T-523, T-524 (2026-10-28). Plafond porté par la caméra (décalage 104), frame
      descendue d'un niveau puis plus lointains écartés, `AXION_RENDER_CAPPED` ; décision d'avant reprise à
      l'échéance. 4 mutations rouges. Le tri (étape 5) passe à la tranche 4, avec les dessins.
- [x] 4. Instancing (C-65) ; T-530..T-532, T-477, T-478.
      - [x] 4a (2026-10-28) : Java regroupe et trie (décision de Killian) ; séries de même clé instanciées
            au-delà du seuil ; T-530 ; 2 mutations rouges.
      - [x] 4b (2026-10-28) : au banc natif, T-477 (200 copies : +0 appel de dessin) et T-478 (chemin non
            instancié, +200 appels, 0 pixel différent) ; T-531 tenu par `InstanceLayoutTest` ; 1 mutation rouge.
- [x] 5. Indirect (GL 4.3) ; T-533, T-907 (2026-10-28). Séries instanciées au même état fusionnées en un
      `glMultiDrawElementsIndirect` ; T-907 au banc natif : 0 pixel différent ; 1 mutation rouge.
- [x] T-475 et T-906 au banc de rendu (2026-10-29) : niveaux croissants avec la distance, décisions stables sur
      60 relevés ; 1 mutation rouge. **Chantier culling, LOD et instancing clos** (preuve attendue rendue).
- [x] Restes du chantier : emprise exacte des assemblies aux corps articulés et animées — ADR-157, livré le
      2026-11-05 (tranches 1 et 2).
      L'avertissement Java d'une table `LODM` refusée est fait par la tranche 5 d'ADR-156 (2026-11-05) :
      `MeshCache` l'écrit au journal en nommant l'asset.
- [ ] T-904 : trois pics isolés, démentis au passage suivant — 21,55 ms puis 10,46 ms le 2026-10-28, 49,32 ms
      le 2026-10-29 (variante « relue du cache », variantes au render thread à 0,49 ms : le pic n'est pas
      celui des variantes) ; cause non établie. Un quatrième justifierait une instrumentation de la frame
      lente (ce qui la remplit, hors variantes). **Quatrième le 2026-10-30** : 28,51 ms, encore « relue du
      cache », variantes à 0,398 ms, en CI locale ; vert à la relance. L'instrumentation est donc due.
      **Instrumentée le 2026-11-05** (décision de Killian) : chaque série décompose sa frame la plus lente —
      passes d'AXION, variantes, collectes de la JVM, le reste hors d'AXION. Sept passages du banc natif, aucun
      pic ; le seul à-coup relevé (4,36 ms, série hors verdict) était à 4,11 ms hors d'AXION, sans collecte.
      Le prochain pic dira où il est.
      **Le 2026-12-04** (banc natif, API qualité), l'instrumentation le dit : frame 42 de la série « compilée » à
      14,25 ms contre 8,25 de plafond, dont 0,92 ms de passes d'AXION et 0,001 ms de variantes, aucune collecte de la
      JVM, **13,32 ms hors d'AXION** ; les deux autres séries sans à-coup. Cinquième pic isolé, premier localisé. Tout
      le reste du banc vert. D'autres sessions compilaient sur la machine à ce moment ; cause non établie.
- [ ] `bench-quick` rouge sans cause de code, le 2026-11-05 : B-02 et B-09 à +28,4 % et +29,6 % de p95 pour
      d66d5a6, dont le diff ne touche aucun code Rust (banc de rendu Java, un accesseur, le todo) ; vert pour
      8ca91ea, au même code Rust. Bruit du runner partagé au-delà du seuil de 20 % de R-2251. Un second cas
      justifierait de rejouer la mesure avant de conclure (ADR-142 garde le seuil).
- [ ] ADR-150 D7 rouge une fois, le 2026-11-05 en CI locale : vitesse rendue 177,02 m/s pour 10,85 m/s de
      chute, sans autre écart ; vert aux six autres passages du jour (10,3 à 11,2 m/s). D7 dit désormais sa
      pire frame (rang, intervalle, descente, modes) : à relire au prochain rouge, avant toute hypothèse.
- [x] 6. R-750 palier 2 (T-484), overlays `lod` et `culling`, T-485, mesures, `RENDERING.md`.
      - [x] 6a (2026-10-28) : overlays `lod` et `culling`, en Java, bits 24 et 25 du §31.4 ; bancs verts ; 1
            mutation rouge.
      - [x] 6b (2026-10-28) : T-485 au banc natif (26 appels, 1 344 triangles, 110 assemblies) ; triangles comptés
            sur les dessins de la frame ; `RENDERING.md`.
      - [x] 6c (2026-10-29) : R-750 palier 2, LOD forcé et mips les plus fins des textures retirés (décision de
            Killian) ; T-484 au banc : textures à 25 % ; 3 mutations rouges.

**Chantier animation (C-37, C-30, C-66)** — ouvert le 2026-10-29.
[ADR-155](../docs/decisions/ADR-155.md) **accepté par Killian le 2026-10-29**, quatre questions selon la proposition
(état d'animation autoritaire du serveur dans le descripteur v3 ; clés `f32`, quantification plus tard sur
mesure ; `AnimationControl` minimal ; contenu de test glTF généré par code). T-540..T-542, que le CDC ne
définit pas, définis par l'ADR. Hors chantier : machine à états (R-1440), déformation-driven et porte (M6),
sources procédurales de véhicule (M5, T-365).

- [x] Décision de Killian sur ADR-155 (Q1..Q4), 2026-10-29.
- [x] 1. Format et import (2026-10-29) : DM-10, sections `SKEL` et `ANIM` (noms des clips compris),
      `COMPILER_VERSION` 15 ; import glTF des skins (fusion par node, indices d'os traduits) et des clips ;
      C-22 juge squelette et clips, `E-3060` au-delà de 128 os ou de 256 pistes ; modèles animés écrits par
      code (bras, pendule, rebond, deux skins) ; 6 mutations rouges. Empreintes R-562 v15 : macOS aarch64
      obtenue par la matrice de plateformes.
- [x] Boucle d'un clip (2026-10-29), décision de Killian : annotation glTF `extras.axion.loop` sur
      l'animation, facultative, défaut sans boucle.
- [x] 2. `ax-anim` (2026-10-29) : bibliothèque de clips, échantillonnage à curseur conforme à glTF (T-361,
      contre une référence `f64`), slerp sans fonction transcendante (série d'Eberly à 16 termes, 1,4e-7
      mesuré), quatre couches, additives relatives au repos, masque par node, crossfade sans saut (T-362),
      R-200 à l'exécution ; T-363, T-364 ; composition glTF → pose sur les modèles écrits par code ;
      9 mutations rouges.
- [x] Décisions de Killian pour la tranche 3 (2026-10-29) : `RENDER_OUT` schéma 3 à matrices par dessin ;
      `axion_render_animate`, commandes horodatées (ABI 10) ; opcodes serveur et colliders qui suivent leur
      node (R-1430) ; horloge en ticks du serveur.
- [x] 3. Graphe vivant : étapes 2 et 14 (client dans la préparation du rendu, serveur conditionnel R-1430),
      `propagate_ns`, animation qui pilote un joint ; T-392, T-360. Fait par 3a à 3c ; l'étape 14 côté
      serveur, qui n'a d'objet qu'avec les sockets, passe au renvoi C-27 et C-30 ; `drives_joint` à la M6
      (décision de Killian, tranche 4).
      - [x] 3a. Client (2026-10-29) : `ANIM` chargée, `axion_render_animate` (ABI 10), tick de rendu dans
            `RENDER_IN` (schéma 2), graphe vivant par instance animée, `RENDER_OUT` schéma 3, Java substitue
            les matrices ; pendule animé de bout en bout ; 5 mutations rouges. À faire à la tranche 4 : `NO_CULL`
            pour une assembly animée, son emprise de repos ne bornant plus ce qu'elle dessine.
      - [x] 3b. Serveur (2026-10-29) : horloge du `tick` de `submit`, `ANIM` jointe à `CREATE_ASSEMBLY` (drapeau
            `ANIMATED`), `ANIMATE_ASSEMBLY` (opcode 16), dépendance des colliders jugée à la création (R-1430,
            T-360), étape 2 qui repose les colliders dépendants dans leurs corps ; 5 mutations rouges. Reste :
            étape 14 côté serveur avec les sockets ; T-392 (étapes côté client).
      - [x] 3c. Client (2026-10-30) : la préparation du rendu journalise les étapes qu'elle exécute (2 puis 14,
            seulement si une instance animée est retenue) et publie `axion.scene.propagate_ns`, une mesure par
            graphe, dans le registre de la session partagé sans son verrou ; T-392 vert
            (`tests/client_steps.rs`) ; 5 mutations rouges. Restent : l'étape 14 côté serveur, qui attend les
            sockets (C-27, étapes 4 et 5) ; l'animation qui pilote un joint (`drives_joint`, M6).
- [x] T-366, T-367 et T-368 (2026-10-30), que la preuve attendue d'ADR-155 nomme : T-366 tenu par le schéma
      (test de T-283, qui le cite) ; T-367 sur un éventail de 128 os (1 mutation rouge) ; T-368 : l'évaluation
      des poses suit l'échéance de la frame, dans un ordre tournant, au moins une par frame, les reportées à
      leur dernière pose et comptées — 1000 bras animés mesurés entre 0,68 et 1,73 ms de préparation pour
      2 ms de budget ; 6 mutations rouges.
- [x] Preuve attendue rendue (2026-10-30) : T-360..T-364, T-366..T-368, T-392, T-540..T-542 et T-908 (partie
      skinning) verts, chaque règle avec sa mutation rouge, bancs vanilla et natif verts, CI verte (c6550f5).
      **Chantier animation clos.** Restes hors chantier : l'étape 14 côté serveur (sockets, renvois C-27 et
      C-30), la part déformation de T-908 et de T-493 (M6), `drives_joint` (M6).
- [x] Décisions de Killian pour la tranche 4 (2026-10-29) : `AnimationControl` interne en M4 (tests, GameTests, banc ;
      fournisseur en M9) ; descripteur v3 à la dernière commande par couche ; `drives_joint` avec la porte (M6) ;
      pas de persistance en M4.
- [x] 4. Réseau et API (2026-10-29) : `AnimCommand` porte le temps de clip ; descripteur v3 (drapeau 64, dernière
      commande de chaque couche, envoyée quand elle change, sans attendre l'échéance d'une assembly endormie) ;
      `AnimationLayers.changesFrom`, seule source des commandes du serveur et du client ; `AnimationControl`
      (`AssemblyAnimation`, R-1755, refus de D5, R-200 reproduit — `play_at` clôt d'abord les fondus achevés) ;
      `AnimationSync` côté client (commandes à leur tick de rendu, `FORGET` après 64 frames), `NO_CULL` ; un
      collider animé réveille son corps endormi naturellement ; `ANIM` compressée lue par le zstd du natif,
      une section illisible ne fait plus tomber le tick ; `drives_joint` inconnu refusé (test). Glissière
      générée par `tools/assets/animation_essai.py` : GameTest de bout en bout (54/54), banc de rendu (largeur
      123 → 191 px, retour au repos à 0 px près) ; 10 mutations Java et 2 natives rouges.
      Reste : une assembly sans collider n'a pas de corps, donc ni snapshot ni animation.
- [x] Décisions de Killian pour la tranche 5 (2026-10-29) : `RENDER_OUT` schéma 4 (`palette_first` explicite) ;
      T-908 pour sa partie skinning dès la tranche 5, la déformation en M6.
- [x] 5. Skinning natif (2026-10-29) : shader, TBO, repli UBO, palettes dans `RENDER_OUT` ; T-540..T-542, T-908
      (partie skinning).
      - [x] 5a. Palette native (2026-10-29) : `SKEL` chargée avec `ANIM`, os vérifiés (node, liaison inverse finie
            et affine), `Instance::palette` en espace de l'asset ; T-540 sur le bras compilé ; 4 mutations rouges.
      - [x] 5b. (2026-10-29) `RENDER_OUT` schéma 4 (`palette_first` à l'octet 28, plafonnés à l'octet 20 de
            l'en-tête) ; plafond R-791 par distance, retenu par le natif à l'ouverture ; `axion.render.skinned` et
            `axion.render.skinned_capped` publiés par Java ; description de la clé corrigée ; 5 mutations natives et
            2 Java rouges.
      - [x] 5c. (2026-10-29) Skinning sur le GPU : table des matrices remise au TBO depuis `RENDER_OUT` (R-1460),
            repli UBO paginé (H-04) ; variantes appliquées aux sommets, variantes d'émission ; `palette_offset` ;
            dessin skinné à la racine, sans sa matrice de dessin ; bras skinné généré par code ; banc natif : T-908
            (partie skinning, 0 px d'écart), T-541, T-542 verts.
- [x] Décisions de Killian pour la tranche 6 (2026-10-29) : overlays par `axion_render_debug` (ABI 11, segments
      `DEBUG` depuis les instances animées du rendu) ; skinning vanilla en Java à l'émission, palettes lues dans
      `RENDER_OUT` pour ce backend.
- [x] 6. Skinning vanilla (R-742), overlays `bones`, `nodes`, `pivots`, documentation (2026-10-29) : RENDERING.md
      dit l'animation, le skinning de chaque backend et ses plafonds, et les trois overlays.
      - [x] 6a. (2026-10-29) Skinning vanilla sur le CPU (R-742) : os et poids lus dans le transfert, palettes
            copiées de `RENDER_OUT` pour ce backend, chaque mesh skinné une fois par frame et par instance ;
            plafond `render.vanilla_max_skinned_vertices` par distance, les plus lointains au repos, métriques
            `axion.render.vanilla_skinned_vertices` et `_capped` ; matrice R-1493 à jour. Banc vanilla : R-742
            (0 px d'écart), T-493 partie skinning (12 bras sur 65 sous un plafond de 400) ; banc natif vert.
            11 mutations unitaires et 3 au banc rouges.
      - [x] Décisions de Killian pour la 6b (2026-10-29) : tampon `RENDER_DEBUG` au pool du contexte de rendu
            (schéma `DEBUG` 2) ; segments en repère d'origine, relatifs à la caméra de la frame, handle `ABSENT`.
      - [x] 6b. (2026-10-29) `axion_render_debug` (ABI 11) et `RENDER_DEBUG` au pool du rendu : os (os parent de
            `SKEL`, vérifié au chargement), repères des nodes, pivots des nodes animés, à la pose de la dernière
            frame, en repère d'origine ; Java les demande à chaque frame après le culling et les dessine à
            travers la peau (`XRAY_LINES` : `NO_DEPTH_TEST` de vanilla ne coupe rien). Bancs vanilla et natif :
            une plage par overlay, 9 pixels sur 9 au milieu de l'os. 11 mutations natives, 2 Java et 3 au banc
            rouges.

**Bilan de la DoD de M4 — préparé le 2026-11-05, prononcé par Killian le même jour.**

- **Les cinq chantiers sont clos**, chacun par un ADR accepté avant le code : réseau (ADR-150, le
  2026-10-22), joints (ADR-151, le 2026-10-24), persistance (ADR-153, le 2026-10-28), culling, LOD et
  instancing (ADR-154, le 2026-10-29), animation (ADR-155, le 2026-10-30).
- **Les renvois des jalons précédents** (liste ci-dessous) sont faits, dont C-27 étapes 4 et 5 (ADR-156,
  le 2026-11-05). Reste C-70, qui attend que tous les accesseurs d'`AxionApi` soient réels : renvoi en M9,
  déjà écrit.
- **Restes ouverts, proposés comme renvois** :
  - l'emprise exacte des assemblies articulées et animées au culling (aujourd'hui `NO_CULL`) :
    [ADR-157](../docs/decisions/ADR-157.md) **accepté le 2026-11-05, en M4** : tranches 1 (animation, sphère
    balayée) et 2 (corps articulés, sphère explicite, ABI 13) faites le 2026-11-05 : ADR-157 livré, le reste
    du chantier culling est soldé ;
  - T-904 : des pics isolés, que le banc décompose désormais ; aucun en sept passages le 2026-11-05 ;
  - ADR-150 D7 : un rouge isolé (177 m/s) le 2026-11-05, vert six fois ensuite ; D7 dit sa pire frame.
- **Critères « Jalon terminé »** (forme d'ADR-146) :
  - acceptance vérifiée mécaniquement : GameTests en CI et banc de rendu (vanilla, natif, sous Oculus et
    shaderpack), verts en CI locale complète le 2026-11-05 ; CI GitHub verte de 7d77205, edac297 et
    d75d3f4 ;
  - JAR installable : `validate-jar` vert dans la même CI ;
  - aucune régression : `MilestoneTestsCoveredTest` étendu à M4. **Essai à blanc du 2026-11-05** : sept
    tests que le CDC déclare pour M4 ne sont portés par aucun test exécuté.
    - Cinq sont exclus par un ADR accepté : T-415..T-417 (ADR-150 : la prédiction d'un véhicule, M5),
      T-365 (ADR-155 : sources procédurales de véhicule, M5), T-431 (ADR-153 : avec C-41, M6).
    - T-435 (campagne réelle, `tools/campagne/journal_lateral.py`) et T-437 (audit des écritures,
      `tools/ci/audit_ecritures.py`, `AuditEcrituresJfr.java`) : **tranché par Killian le 2026-11-05**, le
      contrôle parcourt désormais `tools/ci` et `tools/campagne` (hors `local_ci.py`). Les cinq exclusions
      d'ADR sont écrites dans `EXCLUDED` ; l'essai à blanc de M4 est vert.
    - T-531..T-533, que l'essai trouvait aussi manquants, étaient livrés sous d'autres noms : ils sont
      désormais nommés là où ils vivent (8ca91ea).
  - benchmarks : en M12 (ADR-131) ;
  - CHANGELOG : l'entrée « M4 (en cours) » est tenue ; elle passe à « terminé » au prononcé.
- **Au prononcé** : `M4` dans `COMPLETED_MILESTONES`, avec les cinq exclusions et la décision sur T-435 et
  T-437 ; section « Prononcé » dans ADR-146 ou un ADR de clôture ; les renvois deviennent des lignes de la
  DoD de M5 et suivants ; M5 s'ouvre par son séquencement, proposé avant tout code.

**Renvois des jalons précédents** — lignes de la DoD de M4 (colonne 3 d'ADR-137 et d'ADR-146, et les §1
à §7 d'ADR-146) :

- [x] C-31 avec C-34 : joints, événements `JOINT_BROKEN` et `JAMMED` (tranche 3c-ii) — ADR-146 ; fait par le
      chantier joints (ADR-151), clos le 2026-10-24.
- [x] C-27, étapes 4 et 5 avec C-51 : `CompiledDefinition`, noms de nodes, de sockets et de parts
      résolus côté natif, synchronisation serveur → client — ADR-137, ADR-146 §5. La synchronisation des
      textes est faite (ADR-150 D5) ; le reste par ADR-156, accepté par Killian le 2026-10-30 (Q1 à Q4
      comme proposé) : compilation native sur `DEFN`, registre de session, `CREATE_ASSEMBLY` par empreinte,
      ABI 12, et le canal des avertissements `LODM`/`ANIM`. Fait le 2026-11-05 (tranches 1 à 5).
      - [x] 1. (2026-10-30) `DEFN` v1 (`ax-model`) et la compilation native (`ax-ffi`, `definition.rs`) :
            noms de node, de clip et d'os résolus, corps implicites, marques des colliders (groupes,
            matériau, `REFITTABLE`), refus R-580, R-190, R-931 et avertissement R-930 ; `assembly::prepare`
            partagé avec `CREATE_ASSEMBLY`. Les noms de mesh et de collider restent vérifiés dans leur forme :
            l'A3D ne les garde pas (écart avec D1, consigné). 28 tests, 24 mutations rouges.
      - [x] 2. (2026-10-30) Registre de session, `axion_definition_compile` et `axion_definition_remove`,
            `PHYS`, `SKEL` et `ANIM` au masque d'IF-06 ; ABI 12 ; pont JNI et `NativeBridge` ; test
            d'intégration `definition_abi`.
      - [x] 3. (2026-10-30) Java écrit `DEFN` (`DefinitionEncoder`), compile dans la pompe d'assets du tick
            et à la barrière (`DefinitionCompilation`, `NativeDefinitionCompiler`), tient les refus d'étape 4
            hors de la registry effective. Mesuré : 27 definitions compilées en 12,0 ms à la barrière du
            serveur de GameTests. Parité Java/natif sur la charnière de `NativeBridgeTest`.
      - [x] 4. (2026-11-05) `CREATE_ASSEMBLY` par empreinte (en-tête de 72 o, schéma du flux 4) ; le
            résumé porte les clips (décision de Killian du 2026-10-30) ; Java ne lit plus `NODE`, `PHYS` ni
            `ANIM` côté serveur. Le rendu garde sa résolution du node racine contre les assets du client
            (écart consigné dans ADR-156). 5 mutations rouges.
      - [x] 5. (2026-11-05) `axion_asset_warnings` et son journal, client (`MeshCache`) et serveur
            (`DefinitionCompilation`) ; `PHYSICS.md` remis à jour, rustdoc de l'ABI, CHANGELOG. 5 mutations
            rouges. ADR-156 entièrement livré : le renvoi « C-27, étapes 4 et 5 » est fait.
- [x] C-30 avec C-37 : le graphe de scène vivant au runtime, étape 14 du pas et
      `axion.scene.propagate_ns` — ADR-137, ADR-146 §7. Fait côté client (ADR-155, étape 3c, 2026-10-30) :
      graphe vivant par instance animée, propagation mesurée. L'étape 14 côté serveur part en M5 avec C-48
      et C-53, ses premiers consommateurs (ADR-156 D6, décision de Killian du 2026-10-30).
- [x] C-40 : T-392 — ADR-144 §3, ADR-146 ; fait par l'étape 3c d'ADR-155 (`tests/client_steps.rs`), le
      2026-10-30.
- [x] C-60 avec IF-05 : R-300, résultat partiel `AXION_RENDER_DEGRADED` (ADR-127) — ADR-146 ; fait par
      ADR-154 (échéance des lots, T-524 vert à sa clôture) et étendu à l'animation par T-368 (c6550f5).
- [x] C-61 avec C-66 : R-742, skinning CPU — ADR-146 ; fait par la tranche 6a d'ADR-155 (c179994), le
      2026-10-29.
- [x] C-62 avec C-64 : paliers suivants de R-750 — ADR-144 §3, ADR-146 ; la part M4, le palier 2 (LOD
      forcé), faite par ADR-154 D7 (T-484 vert) ; le palier 3, la qualité de déformation, va à la M6 avec C-42.
- [x] C-67, overlays dont M4 produit les données : `joints`, `limits` (C-34) ; `bones`, `nodes`,
      `pivots` (C-37) ; `lod`, `culling`, `occluders` (C-64) ; `network` (C-51, fait le 2026-10-21) — ADR-146 §1.
      Faits : `joints` et `limits` (ADR-151), `lod` et `culling` (ADR-154), `bones`, `nodes` et `pivots`
      (ADR-155, tranche 6b). `occluders` n'a pas de données en M4 : l'occlusion (C-82) part en M9 (ADR-154),
      et un overlay sans données attend son système (ADR-146, Conséquences).
- [x] C-50 avec C-52 : `persistence.max_load_ns_per_tick` (R-1730) ; R-1710 et ses tests T-433 et
      T-434 — fixer ce que migre T-434, aucune v1 n'ayant existé (`NBT_SCHEMA` vaut 2) — ADR-137 ; fait par
      le chantier persistance (ADR-153 : T-434 est la migration 2 → 3), clos le 2026-10-28.
- [ ] C-70 : l'accesseur `animation` d'`Assembly` devient réel avec C-37 ; le fournisseur d'`AxionApi`
      attend que tous ses accesseurs le soient (M9) — ADR-137.
- [x] Handshake de la PARTIE 21.3 : `RECONSTRUCT` entre deux plateformes d'empreintes distinctes —
      tranché par ADR-150 D4 : la règle actuelle (égalité stricte) est gardée en M4, son relâchement se
      tranche en M6, quand la déformation rend le mode observable.

---

## M5 — Véhicules, sièges, attaches, gouverneur, overlay (ouvert le 2026-11-05)

**Definition of Done prononcée par Killian le 2026-12-12.** `M5` est dans `COMPLETED_MILESTONES`
(`MilestoneTestsCoveredTest`, 3 essais sur 3, sans exclusion nouvelle).

Ouvert le 2026-11-05, au prononcé de M4. Fiche du jalon (PARTIE 37.2) :
`grep -n '^### M5 ' docs/spec/AXIONENGINE_Cahier_des_Charges_v1.0.md` — C-33, C-48, C-53, C-73, C-77. Livrable :
véhicule pilotable en multijoueur avec prédiction ; remorquage. Acceptance : 10 tests véhicules ;
montée/descente sûres ; entrées validées ; attaches persistées ; gouverneur qui baisse et remonte les
niveaux, cause affichée. Tests : T-320..T-329, T-415..T-417, T-440..T-444, T-570, T-890..T-894 (T-895 en M6, A21),
T-980..T-984.

- [x] **Séquencement de M5** — lecture faite le 2026-11-05 (fiches 5.25, 5.40, 5.44, 5.60, 5.64, PARTIE 12,
      bloc M5, renvois de M4, état du code). **Ordre décidé par Killian le 2026-11-05** : sièges et entrées
      (C-53), véhicules (C-33), attaches (C-48), gouverneur (C-77), overlay (C-73). Un ADR de frontière par
      chantier, accepté avant son code.
      - Constats qui pèsent sur l'ordre :
        - **aucun canal d'entrées du client vers le serveur** n'existe : piloter (C-33), monter et descendre
          (C-53) et la prédiction (T-415..T-417) l'attendent tous ; R-710 le veut borné en fréquence et
          validé au serveur ;
        - **aucun joint entre deux assemblies** : les joints de M4 relient les corps d'une même assembly ;
          les attaches (C-48) relient deux assemblies par leurs sockets, persistées par identifiant (R-692) ;
        - les sockets sont résolus à la compilation des definitions (ADR-156), mais la definition compilée
          n'en garde rien encore : leur premier consommateur est ici (sièges, attaches, roues) ;
        - les requêtes spatiales existent côté natif (C-39) et n'ont aucune exposition : les roues par
          raycast (ADR-003, 12.2) les emploieraient au natif, dans le pas ;
        - le CDC ne définit pas T-440..T-444 (C-53) ni T-570 (C-73) : leur fiche n'en donne que la plage.
          T-320..T-329 (12.9), T-890..T-895 (C-48) et T-980..T-984 (C-77) sont définis. T-960..T-963
          (véhicule et dommage) ne sont déclarés par aucun jalon : avec la chaîne de dommage (M6) ;
        - le gouverneur existe en partie : FM-21 (`ax-physics/src/governor.rs`) dégrade la simulation par
          paliers ; son palier `SAFE` attend les sièges. C-77 généralise à tous les sous-systèmes, avec
          `QualityProfile` (DM-18) et la cause de chaque changement, que l'overlay (C-73) affiche (R-820).
      - **Renvois des jalons précédents**, lignes de la DoD de M5 :
        - C-77 : profil de qualité initial tiré des capacités GPU ; surcharge et fallback des budgets
          (R-1850), budgets de frame du rendu compris (ADR-146 §7) ; revue de la table 25.2 (R-474) ;
          palier `SAFE` de SM-02 ;
        - C-73 : indicateur des capacités du rendu (fait le 2026-12-04, ADR-192 D8) ;
        - C-33 : la moitié Java de R-651 (requêtes) avec les roues ; T-365 (sources procédurales de
          véhicule, ADR-155) ; T-415..T-417 (prédiction, ADR-150) ; la priorité HIGH du véhicule piloté
          (ADR-150) ;
        - C-48 et C-53 : l'étape 14 côté serveur (ADR-156 D6) — un socket, une attache ou un siège qui
          dépend d'un node animé ; `ATTACH`/`DETACH` (ADR-146).
      - Chantiers proposés, le détail allant à l'ADR de chacun :
        - sièges et entrées (C-53) : canal d'entrées validé (R-710), nodes `SEAT`, montée et sortie sûres
          (R-711, R-712), interactions déclaratives, sockets conservés par la definition compilée ;
        - véhicules (C-33) : roues par raycast, suspension, pneus, motopropulseur, direction, freins,
          aérodynamique, entrées du siège conducteur ; puis prédiction (T-415..T-417) et sources
          procédurales (T-365) ;
        - attaches (C-48) : joints entre assemblies par sockets, types `RIGID` à `SEATED`, graphe acyclique
          et chaîne bornée (R-690, R-691), persistance et suspension (R-692), remorquage ;
        - gouverneur (C-77) : `QualityProfile`, niveaux par sous-système, hystérésis, niveau forcé respecté
          (R-840), aucun effet sur la simulation autoritative (R-841, T-983, T-984), palier `SAFE` ;
        - overlay (C-73) : métriques, niveaux et causes (R-820), indicateur de capacités.

- [x] **Sièges et entrées (C-53)** — [ADR-158](../docs/decisions/ADR-158.md) proposé le 2026-11-05 : rayon
      du serveur sur les colliders (ABI 14), passagers de `Entity` avec sièges AXION, `C2S_Input` genre 7
      (protocole 3), descente et éjection sûres, interactions `sit`/`toggle_animation`/`play_animation`,
      T-440..T-444 et T-957 définis. **Accepté par Killian le 2026-11-05**, Q1 à Q4 comme proposé.
      - [x] Tranche 1 (2026-11-05) : sièges et interactions dans la definition compilée, règles de forme,
            avertissement des actions sans système ; ABI 14 (le node de chaque référence au résumé).
            Sockets laissés à leur premier consommateur (ADR-156 D1, R-001).
      - [x] Tranche 2a (2026-11-05) : rayon natif contre les colliders d'une assembly (ABI 15), nodes et
            porteurs des colliders au résumé, cible d'un clic. Position du siège en Java des deux côtés
            (écart à D3, consigné).
      - [x] Tranche 2b (2026-11-05) : montée au clic, position imposée au serveur et au client, occupation
            synchronisée, siège conservé ; T-440, T-444 en GameTest, « ADR-158 D3 » au banc.
      - [x] Tranche 3 (2026-11-09) : descente et éjection sûres, ABI 16 ; T-441, T-957, suppression et
            « ADR-158 D5 » au banc. `loseNode` attend son producteur (M6, C-48). Décision de Killian du 2026-11-09 :
            l'assembly reste au monde quand son seul joueur se déconnecte, le joueur est rassis à son retour.
      - [x] Tranche 4 (2026-11-09) : `C2S_Input` (protocole 3), interactions au clic, ABI 17 (durée et boucle des
            clips au résumé) ; T-442, T-443 en GameTest, « ADR-158 D4 » au banc.

- [ ] **Véhicules (C-33)** — [ADR-159](../docs/decisions/ADR-159.md) proposé le 2026-11-09 : modèle pur dans `ax-vehicle`,
      rayons au sous-pas, ABI 18, réplication (descripteur 4), monde natif au client pour la prédiction (protocole 4),
      six tranches. **Accepté par Killian le 2026-11-09**, Q1 à Q4 comme proposé. Tranches 1 à 3 ci-dessous ; 4 à 6
      dans la feuille de route des capacités (plus bas, étapes 4 à 6), la 6 faite (6a à 6e). Reste ouvert sous C-33 : le
      choc prédit contre un proxy cinématique (étape 6, « Ouvert, hors 6e »), renvoyé en M12 avec la poussée prédite.
      - [x] Tranche 1 (2026-11-09) : `DEFN` 2 et ABI 18, pneus (`axion/tires/`, protocole 4), essieux, règles de forme,
            crate `ax-vehicle` (suspension, pneu). Rien de visible en jeu : les roues agissent à la tranche 2.
      - [x] Tranche 2b (2026-11-10) : véhicule posé à sa hauteur de modèle, hitbox réelle par pièce, roues à l'image (ABI 19,
            protocole 5, descripteur 4, `SET_POSE`, `ProceduralTracks`).
      - [x] Tranche 2 (2026-11-09) : rayons, suspension et pneus au sous-pas, réveil par les tuiles, overlays ; T-320, T-325,
            T-326 ; premier film (`runFilmVehicule`). L'avant du buggy d'exemple était en `+z` : retourné à la tranche 3.
      - [x] Tranche 3 (2026-11-10) : pilotable au serveur. Moteur, embrayage automatique, boîtes `manual`, `automatic`
            (marche arrière par le frein tenu à l'arrêt) et `direct`, différentiels, direction d'Ackermann, freins, frein
            de stationnement sans conducteur (Q3), aéro, ABS, antipatinage et stabilité ; micro-pas de 1/720 s ;
            `SET_VEHICLE_INPUT` (ABI 20), `DEFN` 3, touches de boîte. T-321..T-324, T-327, T-328 en Rust, GameTest par le
            vrai canal des entrées ; film conduit au clavier, tourné le 2026-11-10 (vue éloignée et vue conducteur, Charger
            locale ×1,5). Buggy d'exemple retourné. Commit `5db5297`, CI locale verte.
      - [x] Relevé à la tranche 3 : l'anti-roulis (R-1061, D5) était compilé et validé sans que le pas l'applique ; appliqué le 2026-11-26 (précision d'ADR-159, tests `r1061_*`).
      - [x] Relevé au film du 2026-11-10 : le passager avait un tick de retard sur la carrosserie (75 cm à 15 m/s) et
            ne tournait pas avec elle. Corrigé : `SeatedPassengers` le pose à chaque image au siège de la pose dessinée ;
            le film le juge (écart ≤ 2 cm, regard ≤ 0,5°), mutation rouge à 0,98 m.
      - [x] Côté serveur, le lacet d'un passager qui n'est pas un joueur suit le véhicule (2026-11-26, précision d'ADR-158).
      - [x] Échelle des occupants (Killian, 2026-11-10 : « scale la voiture ») : un joueur assis a la tête 1,29 m au-dessus
            du coussin ; une voiture à l'échelle réelle ne le contient pas. La Charger locale est passée à ×1,5. Aucun
            champ ne règle la pose ni l'échelle d'un occupant (audit, point 13). Fait par ADR-177 (`seats[].occupant` :
            pose, échelle, œil ; CAP-13 tenue, grille D7 vérifiée le 2026-11-25).


---

## Manques du CDC relevés le 2026-11-10 — inscrits au CDC, à ne jamais oublier

**Inscrits** au CDC comme `CAP-01` à `CAP-43` (ANNEXE A.7) par [ADR-160](../docs/decisions/ADR-160.md), qui en
donne le découpage, le jalon proposé et les questions à Killian (Q1 à Q7 : placement, joueurs portés, variables et
physique, logique sans Java, chunks, scission de M5, périmètre de la prédiction). R-2394 : un jalon n'est pas prononcé tant qu'une capacité qui
lui est affectée reste ouverte. Les points ci-dessous sont les constats des deux audits, avec leurs preuves.

- [x] **Placement des capacités dans les jalons** : tranché par Killian le 2026-11-10 (ADR-160, Q1 à Q7) ; CDC
      amendé (38.9, A3 à A6) : M5 scindé, **M5b** pour les véhicules hors roues ; joueurs portés ; chunks de la
      trajectoire ; ensemble attaché prédit ; **le contenu passe par un mod Java et l'API** (D9), datapacks
      supprimés, EX-02 et CAP-32 retirés, exemples gardés dans le mod AXION.
- **Feuille de route de M5**, présentée à Killian le 2026-11-10. Chaque étape visible en jeu se filme ; chaque
  chantier relit l'annexe A.7 et se ferme à la grille D7 :
  1. Audit 4 (vision « développeur d'addon Java ») → ADR-160.
  2. ADR de l'API d'enregistrement du contenu (D9), soumis à Killian avant tout code.
  3. Son code : `AxionApi.get()` fourni, contenu enregistré par l'API, datapacks retirés, exemples, tests, films et
     Charger migrés.
  4. C-33 tranche 4 : sources `vehicle.*`/`engine.*`, volant et aiguilles, touches libres (CAP-01), variables
     (CAP-02), visibilité, émissif et couleur pilotés (CAP-04), cycles (CAP-05) ; film du gyrophare de la Charger.
  5. C-33 tranche 5 : réplication et paramètres d'instance (D6 ; CAP-03, CAP-39) — les upgrades.
     - [x] [ADR-167](../docs/decisions/ADR-167.md) **accepté par Killian le 2026-11-12**, Q1 à Q4 comme proposé :
           paramètres d'instance (liste large), bornes du schéma et plage de la definition, composition des causes
           (opérations des attributs de Minecraft), modificateurs déclarés, contrôleurs et `VehicleControl` en 5c.
     - [x] 5a — paramètres, composition, natif (ABI 22), sauvegarde (persistance 5), réseau (protocole 8), API,
           `/axion params` ; film de deux buggys, l'un réglé (2026-11-12, fusionnée dans `master` depuis
           `wip/tranche-5a`). CI locale verte à chaque étape :
           - [x] A (`f8c2794`) : `Tuning` (bases aux défauts mêmes de la section DEFN, limites du schéma,
                 `tuning.ranges` au schéma 4 publié, builder régénéré), `AssemblyParameters` (composition,
                 bornes jugées sur le f32 envoyé, rejeu jusqu'à point fixe, reprise inactive et nommée).
           - [x] B (`a5c488f`) : `SET_PARAMETERS` (opcode 18, ABI 22), `ax_vehicle::tuning`, base gardée par
                 véhicule, `scale_body_mass` (masse et inertie depuis l'origine, centre gardé).
           - [x] C+D : table par definition compilée, `AxionEntity.parameters()`, envoi au natif au changement,
                 `Assembly.parameters()`, `/axion params` (voir, `set`, `remove`, journalisés R-810),
                 `axion:params` au schéma NBT 5 (`persistence-5.md`, migration 4 → 5), `E-7011` en A.1
                 (amendement A15 ouvert) ; trois GameTests (couple bridé qui ralentit le véhicule, relecture,
                 commande), 85 GameTests verts.
           - [x] E : `FLAG_PARAMETERS` (1024), descripteur 6, protocole 8 (`AXION-8`) : liste posée datée du tick
                 du pas qui l'applique, f64 bit pour bit, refus à la lecture (R-1650) ; miroir au client rejoué par
                 la règle du serveur (mêmes valeurs au bit près, mêmes actifs) ; `parameters()` lisible au client,
                 écriture refusée (R-1755) ; `Modifier` borné à 256 caractères ; 86 GameTests verts (`c2093f2`).
           - [x] F : CDC A15 pour la 5a (12.5 R-1084 à R-1086, 21.5, 22.2, 23.2, 23.4, A.7 ; 38.9 dit ce que 5b
                 et 5c complèteront : R-1087, R-1171, `E-7010`, `E-1011`, `vehicle()`, `VehicleController`,
                 `[vehicle]` en A.3) ; précisions d'ADR-167 ; guide « Régler un véhicule » (fr, en) tiré de
                 l'addon témoin (`ExampleUpgrades`, `upgradable_crate`, GameTest du kit) ; film
                 `runFilmParametres` (`FilmDesParametres`, capture commune extraite dans `Tournage`) : réglé
                 66,8 m contre 119,6 m en 12 s, miroir du client au bit près, jugé par le film ; film du
                 véhicule rejoué sans faute après l'extraction.
     - [x] 5b — modificateurs déclarés liés aux variables (schéma 4, builder), mode sport du buggy ; film
           (2026-11-12, fusionnée dans `master` depuis `wip/tranche-5b`).
           **Q5 tranchée par Killian le 2026-11-12** : une variable qui porte un modificateur déclaré doit être
           `replicate: all` ; la compilation refuse `driver` et `none` en le nommant (l'exemple `turbo` d'ADR-167 D4,
           en `driver`, se corrige par une précision). Branche `wip/tranche-5b`. Étapes :
           - [x] A : `tuning.modifiers` au schéma 4 (pas encore publié dans une version : aucun tag), schéma publié
                 et builder régénérés ; `Tuning.Declared` (cause `<id>/<nom>`, paramètre, opération, rang de la
                 variable, `values` ou `scale`) ; refus à la compilation : paramètre absent, variable non `all`,
                 `values` hors d'une variable `int` ou `bool` ou de mauvaise longueur, `values` et `scale` ensemble
                 ou aucun, une quantité qui seule sort des bornes, les déclarés ensemble hors bornes aux valeurs par
                 défaut.
           - [x] B : composition — les déclarés d'abord dans le rejeu, puis les posés ; quantité tirée de la valeur
                 de la variable arrondie en `f32` (celle que le client reçoit), au bit près des deux côtés ;
                 `modify` refuse la cause d'un déclaré ; une écriture explicite de variable qui sortirait un
                 paramètre de ses bornes ou rendrait inactif un actif est refusée (`E-7010`), un retour automatique
                 (`hold` relâché, fin de `press`) passe, comme un retrait.
           - [x] C : branchement — serveur (garde des variables, envoi au natif, journal `E-7010` à débit limité,
                 `variables().set` qui lève), client (miroir avec les variables reçues), `/axion params` et l'API
                 montrent les déclarés (origine « variable ») ; GameTests.
           - [x] D : mode sport du buggy (commande 2 : couple +30 %, limiteur +500 tr/min, adhérence +20 %),
                 `ballast` du témoin et son GameTest pour le guide, CDC A15 (R-1087, R-1171 précisée, CAP-03 tenue
                 sauf la prédiction), précisions d'ADR-167 et Q5, guide (section 5) ; film `runFilmSport` avec la
                 Charger locale (mode sport ajouté hors dépôt, commande 4) : 161,0 m contre 133,6 m en 12 s, miroir
                 au bit près. **Trouvé en route** : le buggy d'exemple refusé à la compilation depuis sa charnière de
                 capot (corps sans collider) — `capot_collider` ajouté au modèle, exemples chargés par le serveur des
                 GameTests, `ExemplesGameTests`.
     - [x] **CAP-56** inscrite à l'annexe A.7 et à ADR-160 (2026-11-12, après la 5a ; sans ligne 38.9, comme
           CAP-53 à CAP-55 : l'annexe est hors du texte gelé et s'accroît par ADR-160 D8), accepté par Killian le
           2026-11-12 — mannequin du joueur à l'échelle du jeu, articulé aux pivots du jeu, poses debout, accroupi
           et assis tel qu'AXION l'assoit (node `SEAT` et décalage de monture), GLB à texture neutre au format d'un
           skin (pas celui de Mojang), généré par le moteur et vérifié par un test ; fichier et guide en **M5**,
           bouton « insérer le mannequin sur ce siège » de l'addon Blender en **M9** (C-75). Demander avant
           d'ouvrir Blender.
     - [x] 5c — `VehicleController`, `VehicleControl`, couple par roue (R-1082), paramètres d'addon, coût mesuré.
           Q7 tranchée et mise en œuvre le 2026-11-12.
           **Q6 tranchée par Killian le 2026-11-12** : le paramètre d'un addon existe sur un véhicule dès qu'un
           contrôleur du même mod y est attaché (par la fiche ou par l'API), avec la base de son enregistrement.
           Rien n'est publié depuis la 5a (aucun tag) : protocole 8, descripteur 6 et persistance 5 s'étendent sans
           monter, comme A10 l'a fait. Branche `wip/tranche-5c`. Étapes :
           - [x] A : natif — commande du couple par roue (ABI 23), ajouté au motopropulseur ou seul sans lui ; les
                 glissements de chaque roue au rapport (`SIM_OUT` schéma 5) ; tests.
           - [x] B : API — `VehicleController`, `VehicleView` et ses roues, `ControllerOutput`, `VehicleControl`
                 (`Assembly.vehicle()`), enregistrement d'un contrôleur et d'un paramètre d'addon par le
                 `ContentRegistrar`.
           - [x] C : serveur — registre, contrôleurs d'une instance (fiche `vehicle.controllers` au schéma 4 et API),
                 appel au tick sur l'état du début du tick, sorties (modificateurs du tick écartés hors bornes, couple
                 par roue, variables bornées), coût mesuré et désactivation `E-1011`, options `[vehicle]` (défauts
                 mesurés : 50 µs, 20 fautes) ; paramètres d'addon là où un contrôleur du mod est attaché. Trouvé en
                 route : les journaux à débit limité (`E-7010` compris) se taisaient — corrigé (`JournalThrottle`).
                 Au client, `vehicle().state()` attend la prédiction (tranche 6) : le noter à la tranche 6.
           - [x] D : sauvegarde (`axion:ctrls`), réseau (contrôleurs attachés dans `FLAG_PARAMETERS`), addon d'un
                 contrôleur exigé du client ; `/axion params` montre les contrôleurs, clés de traduction des
                 paramètres (`Parameters.translationKey`). **Q7 tranchée par Killian le 2026-11-12, comme proposé** :
                 la liste des contrôleurs nommés dans `S2C_Handshake`, un client à qui l'un manque refusé en les
                 nommant ; prouvé de bout en bout (`runServer` sous `AXION_ESSAI_CONTROLEUR_EXIGE`,
                 `runEssaiClientAddons`).
           - [x] E : exemple compilé (témoin : limiteur de vitesse `example_addon:speed_limiter` et son paramètre
                 `max_speed`, GameTest avec contre-épreuve), guide « Régler » section 6, CDC (23.2, 23.3, R-1770,
                 23.4), précisions d'ADR-167, film `runFilmLimiteur` envoyé (8,6 m/s contre 21,1 m/s), fusion.
  6. C-33 tranche 6 : prédiction, ensemble attaché compris (T-415..T-417, CAP-37), contrôleurs de véhicule appelés
     chez le client et `VehicleControl.state()` lisible au client (ADR-167 D9, précisions de la 5c) ; le registre envoyé au client
     porte alors les correspondances bloc → matériau, surcharges de l'administrateur comprises (ADR-165, précision 3c).
     - [x] [ADR-168](../docs/decisions/ADR-168.md) **accepté par Killian le 2026-11-12** : Q1 une entrée par tick au
           serveur, Q2 une correction à chaque tick, Q3 CAP-37 fermé avec C-48, Q4 pas de film. Branche `wip/tranche-6`.
     - [x] 6a — natif : mode `ClientPredicted`, export de l'état complet d'une assembly (`SIM_OUT`),
           `SET_ASSEMBLY_STATE`, ABI 24 ; rejeu de 64 ticks au bit près mesuré. Dessin arrêté le 2026-11-12 :
           - `SimMode::ClientPredicted` avance comme `Server` (le mode `Client` n'avance pas) ; posé pour tout le `Sim`,
             dimensions à venir comprises, par une commande `SET_SIM_MODE` (opcode 20) ; M6 y coupera le plastique.
           - `SET_STATE_EXPORT` (opcode 21, `{handle, enabled}`) : chaque collecte écrit l'état complet des assemblies
             marquées dans une section neuve de `SIM_OUT` (schéma 6), après les motopropulseurs : compte, puis par
             assembly `handle`, longueur, octets (alignés sur 8).
           - `SET_ASSEMBLY_STATE` (opcode 22, `{handle, len}` + octets) : restaure l'état sur l'assembly vivante,
             corps réveillés, colliders resynchronisés avant le pas suivant (rapier ne les déplace qu'au pas).
           - L'état est un bloc opaque pour Java (le serveur l'envoie tel quel au client, qui le rend au natif),
             versionné, petit-boutiste, codé dans `ax-physics` : corps dans l'ordre de l'assembly (node, pose monde
             `f64`, rotation, vitesses), joints (rompu, désalignement), et pour un véhicule : entrée tenue, conducteur,
             régime, boîte (rang, cible, minuteur, maintien), direction, patinage, charge, et par roue rotation,
             compression, braquage, contact, charge, glissements, rayon, couple posé. Import validé : comptes égaux à
             ceux de l'assembly vivante, valeurs finies, quaternions normés ; sinon refusé et compté.
           - Preuve : export → import → export identique ; restaurer puis rejouer les mêmes entrées reste près de la
             course d'origine — l'écart se mesure et s'inscrit à l'ADR (rapier garde un état de contact qui ne se
             restaure pas : le bit près n'est pas promis), et deux rejeux d'une même restauration sont identiques.
     - [x] 6b — serveur : file d'entrées, une par tick, séquence appliquée ; `S2C_Correction` à chaque tick
           (2026-11-12). File par siège (`seat.InputQueue`, deux en attente au plus, rattrapage aux plus récentes,
           fronts gardés) ; export demandé pour le véhicule d'un joueur conducteur ; correction au seul conducteur à
           chaque tick où son véhicule avance, variables en `f64`, dans le débit du joueur ; `axion-server.toml` lu
           par Java (`AxionRuntime.serverConfig()`), le handshake porte `server.allow_client_prediction`. À mesurer en
           6e : le coût des corrections envoyées à un client qui ne prédit pas (précisions 6b d'ADR-168).
     - [x] 6c — client : monde prédit, tuiles du niveau client (découpage commun), proxies extrapolés, boucle prédite,
           historique de 64, réconciliation, lissage, désactivation, rendu à la pose prédite. Killian, 2026-11-13 :
           T-415 et T-416 par un essai à deux processus (serveur dédié + vrai client, latence injectée), le natif en
           Rust (deux mondes), la boucle Java en tests unitaires ; une connexion en mémoire ne prédit pas (un contexte
           natif par processus, R-450). Étapes :
           **État au 2026-11-14** : A, B, C commités. Le « Timed out » des premières connexions est expliqué : la
           course de connexion de Forge 47 (ADR-168 précision 6c-B, note de D:\BDC) ; le mod la rattrape chez le
           joueur (ADR-169, `net.connection_read_rescue`). Ouvert : (2) le relais de latence : avec lui, aucune connexion n'a encore abouti (à reprendre en 6e). La
           fausse prédiction de 0,48 m de la 6c-B : probablement un véhicule d'un essai précédent resté sur la piste
           (précision 6c-C2), l'essai a désormais son monde et sa piste nette.
           - [x] A (2026-11-14, CI locale verte) : le monde prédit du client distant et son cycle de vie — table des matériaux et familles de pneus
                 tirées du registre reçu, véhicule créé à la première correction et restauré, tuiles du niveau du
                 client par le découpage commun (`ForgeWorldCollisionSource` sur un `Level`).
           - [x] B (2026-11-13) : la boucle prédite — une entrée par tick appliquée au monde prédit, historique de 64, latence
                 mesurée par l'acquittement, réconciliation (restauration, rejeu sous
                 `net.prediction_replay_budget_ns`, défaut mesuré au banc), désactivation (D8).
                 Tolérance de D5 en trois options (1 cm, 5 mrad, 0,2 m/s), budget jugé dans le rejeu même ; essai :
                 114 égales, 36 rejouées, 0 acceptée (ADR-168 précision 6c-B).
           - [x] C : le rendu à la pose prédite, lissage de 200 ms et téléportation, proxies extrapolés des autres
                 assemblies, recréation sur `IRRECONCILABLE`.
                 - [x] C1 (2026-11-13) : piste prédite lue à `partialTick`, rejeux et bascules lissés en 200 ms,
                       recréation sur `IRRECONCILABLE` ; essai : vitesse dessinée qui varie de 0,35 m/s au plus d'une
                       image à l'autre (ADR-168 précision 6c-C1).
                 - [x] C2 (2026-11-14, décisions de Killian : vrais colliders, entités vanilla, rayon mesuré) :
                       ABI 25 (`KINEMATIC`, `SET_ASSEMBLY_POSE`), `ClientProxies`, `net.prediction_proxy_radius` = 32
                       (horizon ; un proxy coûte 0,4 à 0,9 µs par pas). Essai : choc prédit contre l'obstacle, corrigé
                       en deux ticks (ADR-168 précision 6c-C2).
     - [x] 6d — variables, paramètres et contrôleurs prédits, `VehicleControl.state()` au client, correspondances
           bloc → matériau dans le registre.
           Découpée le 2026-11-14, chaque étape commitée verte :
           - [x] 6d-1 (2026-11-14) : correspondances bloc → matériau dans le registre (famille neuve, surcharges comprises), lues par
                 le client distant pour ses tuiles ; protocole AXION-9 ; oubliées à la déconnexion.
           - [x] 6d-2 (2026-11-14) : variables prédites — `AssemblyVariables` au client, basculée par ses entrées ; l'état caché des
                 bascules gardé par tick de l'historique ; la correction rend les valeurs du serveur, le rejeu rebascule.
           - [x] 6d-3 (2026-11-14) : paramètres composés sur les variables prédites (`AssemblyParameters.mirror`), poussés au monde
                 prédit quand ils changent.
           - [x] 6d-4 (2026-11-14) : contrôleurs au client, à chaque tick prédit et rejoué, sur l'état du début du tick du monde
                 prédit ; sorties au monde prédit et aux variables prédites ; `VehicleControl.state()` au client.
     - [x] 6e — **d'abord** : la cadence des entrées au serveur (ADR-168 précision 6e). Killian, 2026-11-14 : le
           client règle sa file.
           - [x] 6e-1 (1eb8939) : cadence relevée dans la file du serveur, gigue du relais, essai prolongé ; le relais
                 de latence connecte (ADR-169) ; clients lancés par un agent sur l'écran secondaire.
           - [x] 6e-2 (b902b58) : AXION-10, `InputPacing` (21 ms en local au lieu de 98), retenue rapide d'une
                 rafale, D8 qui se rétablit (la latence se mesure à chaque correction) ; CAP-57 à CAP-59.
           - [x] 6e-3 (9dd431e) : `net.prediction_reenable_ratio` = 0,9 (Killian), amendement A18.
           - [x] 6e-4 (fc00445) : film de la prédiction avec la Charger — envoyé à Killian le 2026-11-14.
     - [x] 6e — T-415..T-417 sous latence injectée (essai à deux processus, T-417 en GameTest), défauts mesurés
           (`net.prediction_replay_budget_ns`,
           `net.prediction_max_corrections`), CDC (21.3, 21.4, 21.8, A.3), guide réseau, fusion.
           - [x] 6e-5 (2026-11-14) : campagne `tools/campagne/prediction.py` (T-415, T-416 jugés par l'essai), T-417 en
                 GameTest, `CorrectionRate` et `net.prediction_max_corrections` = 0,5 (mesuré), CDC (R-1642, 21.4, R-1682
                 à R-1684, A.3, A19), guide réseau. Trouvé et corrigé : file d'un véhicule garé, monde prédit ouvert au
                 premier appui seulement (battement d'une correction par seconde), latence datée au traitement. Mesuré :
                 T-415 réussi partout, T-416 réussi pour le véhicule de test à 50 et 100 ms (ADR-168 précision 6e, preuves).
           - [x] Fusion dans `master` (9be59df, 2026-11-15) : CI GitHub verte, quatre plateformes.
           - [x] 6e-6 (2026-11-15) : la Charger — un `axion-common.toml` généré le 2026-11-13 gardait un budget de rejeu
                 de 2 ms ; la campagne efface désormais les configurations générées. Une correction acceptée sans rejeu
                 reprend le dernier tick de la piste (`PredictedTrack.advanceAfterAcceptance`). Campagne aux défauts :
                 T-415 et T-416 réussis aux trois réglages, Charger comprise (47 % de ce que D5 permet).
           - [ ] Ouvert, hors 6e : le choc prédit contre un proxy cinématique rebondit plus fort qu'au serveur (masse
                 infinie) ; un proxy de masse finie serait une décision à part.
                 **Rattaché à la poussée prédite, renvoyée en M12** (2026-12-11) : la précision CAP-33 d'ADR-175 nomme ainsi
                 ce même effet (le véhicule prédit bute sur un obstacle que le serveur, lui, pousse). La décision de Killian
                 du 2026-12-09 parlait de la poussée prédite d'un mod : ce rattachement suit ADR-175, il n'ajoute aucune
                 décision.
  7. Le reste des capacités de M5 : caméra de véhicule (CAP-10), API (CAP-11), occupants (CAP-13), joueurs portés
     (CAP-14), énergie et démarrage (CAP-12), pneus et météo (CAP-20), rechargement à chaud (CAP-33), commandes
     (CAP-34), contenu qui évolue (CAP-38), addons d'un seul côté (CAP-40), validation hors jeu (CAP-42 : une fiche
     qui nomme un contrôleur ne se juge pas sans le code de son mod — T-284 reçoit la liste des contrôleurs de test,
     l'outil hors jeu devra dire lesquels il n'a pas pu vérifier), sources
     du monde (CAP-43) ; anti-roulis (R-1061).
     - [x] Audit de M5 (2026-11-18, amendement A23) : CAP-01, 40, 44, 46 à 51 tenues (preuves au code). Restent :
           partielles CAP-02 (`emit_event`, portée siège), 04 (actions exécutées), 05 (poids pilotés, masque d'os,
           `trigger`), 11 (EventBus, refus, registres), 16 (`emit_event`, `open_container`, `repair`, capteurs),
           38 (corps par nom, migrations), 43 (lecture au serveur), 45 (phase
           client) ; ouvertes CAP-12, 13, 14, 20, 33, 52, 53, 56. Ordre proposé : petites (43, 42, 45) ; un ADR
           « événements et déclencheurs » (02, 16, 11, 05, 04) ; 38 puis 33 ; 12 puis 20 ; 13, 56 puis 14 ; 53 avec
           C-77 ; 52 au gel de l'API.
     - [ ] **Audit de clôture de M5 (2026-11-25)** : M5 ne se prononce pas encore. Trois lectures du code, sans exécution ;
           chaque défaut se reproduit par un test avant d'être corrigé, du plus petit au plus gros.
           - [x] Migrations : renommages appliqués un par un, un échange de noms perdait des valeurs sauvegardées
                 (précision d'ADR-175 du 2026-11-25).
           - [x] Reliure à chaud : un occupant déplacé pouvait prendre le siège d'un autre (même précision).
           - Défauts à reproduire (ADR-175, ADR-177) :
             - [x] guide des occupants (FR, EN) : multiplier l'échelle de la racine du mannequin l'agrandit autour d'un point
                   à 1,06 m au-dessus du siège, pas autour du siège (confirmé dans `Mannequin.ecrire` et `OccupantRender`) ;
             - [x] rayon d'interaction du serveur parti de l'œil de Minecraft quand le siège règle l'œil ou l'échelle
                   (`AxionEntity.aim`, confirmé par lecture ; même écart pour l'œil d'une vue déclarée, que le serveur ne
                   connaît pas : protocole, donc ADR) ;
             - [x] reliure : variables et modificateurs vivants non migrés (`AxionEntity.rebind`, `AssemblyVariables`) ;
             - [x] reliure : variables et nodes non repris journalisés (`E-7012`) ;
             - [x] `other_socket` d'une attache suit les migrations de l'autre (ADR-179, A30) ;
             - [x] après `replaces`, le client suit le remplacement (`DefinitionRegistry.current`), joué à deux processus ;
             - [x] prédiction et proxies au changement de definition : pas de défaut, joué à deux processus
                   (`prediction.py --recharge`) ;
             - [x] un changement du seul modèle relie les assemblies.
           - Restes de CAP-12 et CAP-20 (cœur livré). Faits le 2026-11-25 : guide moteur (FR, EN), usure visible actée
             dans ADR-176, `energy.fuel` testé, GameTest de `/axion energy` (celui d'`Assembly.energy()` existait). Restent :
             essai à deux processus du contact, de la masse et du mouillé prédits (corrigé : la prédiction pesait sans le
             carburant et se dessinait sèche), GameTest des réservoirs attelés et film du plein (`runFilmPlein`) FAITS le
             2026-11-26. Essai à deux joueurs du carburant, du mouillé et de l'usure FAIT le 2026-11-26
             (`portage.py --valeurs`). Ouverts : une remorque sans moteur porte des réserves
             depuis ADR-182 14a2 (R-1093) ; le mouillé sans vue d'API propre (la source `vehicle.wet` le donne) ; grille D7 d'ADR-176 à
             prononcer. Faits : annexe A.7 et A27 à jour, la neige (ADR-180 14c), le mouillé lu par `/axion wear`
             (ADR-181, 2026-11-26).
           - [x] [ADR-182](../docs/decisions/ADR-182.md) — les types d'énergie (essence, diesel, électrique, hybride ;
             CAP-76, M5, demandé par Killian le 2026-11-26) : **accepté** le 2026-11-26 (Q1 à Q6 comme recommandé),
             A33. Tranches : 14a réserves typées — 14a1 (4 réserves au natif et au réseau, ABI 38, AXION-17) FAIT
             le 2026-11-26, 14a2 (schéma 8, types, plein typé et débit, API, commande, action, sauvegarde par nom,
             sources, guides ; R-1093) FAIT le 2026-11-26 → 14b moteurs électriques (ABI 39, AXION-18 ; consommation à
             la puissance, récupération, couplage boîte ou roues, sources, guides ; R-1094) FAIT le 2026-11-26 → 14c
             hybride (`motor.<nom>.torque`, prolongateur ; ABI 40, AXION-19 ; R-1095) FAIT le 2026-11-26 → 14d
             (exemples du mod témoin, essai de prédiction, film, coût, défaut du plein à l'arrêt corrigé,
             grille D7 vérifiée) FAIT le 2026-11-26, essai à deux joueurs du carburant compris. Questions E (plus tard) et F (à faire) tranchées.
             Reste signalé : une citerne sans roue (objet rigide) est refusée à la compilation.
           - CAP-11 et CAP-34 non livrées (faits : isolement d'`AttachmentListener` le 2026-11-25, `Assembly.seats()`,
             test natif de la masse par `SET_PARAMETERS` le 2026-11-26 ; le même jour `linearVelocity`,
             `angularVelocity`, `applyImpulse` — restent `applyForce`, `applyTorque` (aucune commande native
             de couple : ADR), sockets) ; `/axion rename`, `tp`, `freeze` ; écouteurs de création, retrait, contact,
             entrées ; forces, sockets, état des nodes et sièges sur `Assembly` ; registres (commandes de siège,
             canaux, sources) ; données d'addon synchronisées ; sections d'extension par pièce ; échelle par definition et
             par instance ; joints à engrenages et crémaillère ; texte du CDC 23.2 et A.7. Ce qui touche un contrat, l'ABI
             ou le protocole demande un ADR accepté. État au 2026-12-05 : ces manques ont depuis leurs ADR mis en œuvre
             — CAP-34 par ADR-183, ADR-188 et ADR-189 ; CAP-11 par ADR-187, ADR-190, ADR-191 et ADR-193 — et leurs restes
             ouverts sont aux lignes « CAP-34, restes de M5 » et « CAP-11 » plus bas.
           - CAP-13, 33, 38, 56 : au-delà des défauts ci-dessus, grille D7 d'ADR-175 (ouverte). Faits le 2026-11-25 : l'API
             des sièges (`Assembly.seats()`) et la grille D7 d'ADR-177 vérifiée ; le 2026-11-26 : le banc de rendu juge
             l'échelle, la pose debout et l'œil (`ADR-177 D1, rendu`) et mesure leur coût. Essai à deux joueurs des
             occupants fait le 2026-11-26 (`portage.py --siege`) ; corrigé : un passager debout marchait chez les autres.
     - [x] **ADR-180, le matériau sous chaque roue** (accepté le 2026-11-25, A31).
           - [x] 14a (2026-11-25) — natif, ABI 36 : palette dans les deux commandes de tuile, boîtes groupées par matériau,
                 matériau par cellule du champ de hauteurs lu par la roue.
           - [x] 14b (2026-11-25) — Java : palette et fusion par matériau, replis, champ de hauteurs par colonne ; R-643
                 amendé ; GameTest d'une bande de glace sur de la pierre.
           - [x] 14c (2026-11-25) — `cover` (correspondances au schéma 2), la première couche de neige.
           - [x] 14d1 (2026-11-25) — mesure de D5 avant (`76250c51`) et après (`tools/campagne/mesure_sol.py`, banc de
                 CAP-53) : `docs/mesures/ADR-180-sol-2026-11-25.md`. Tuiles +45 à +64 %, pas natif +20 % sur monde plat,
                 inchangé sur terrain naturel, 20 TPS.
           - [x] 14d2 (2026-11-25) — les contacts d'un corps sur un champ de hauteurs prennent la cellule touchée (D2) ;
                 défaut trouvé et corrigé : les chocs des paires à plusieurs variétés valaient zéro (ADR-149).
           - [x] 14e (2026-11-25) — essai à deux processus sur un sol à deux matériaux (`prediction.py --sol-mixte`) ;
                 grille D7 d'ADR-180 écrite.
           - [x] Grille d'ADR-180 : constructeur Java de correspondances fait le 2026-11-26 (`registerBlockMaterials`,
                 précision d'ADR-180) ; le matériau sous la roue : ADR-181. Test combiné mouillé/usure fait le
                 2026-11-25.
           - [x] Coût du sol (2026-11-26, choix de Killian) : tuiles moins chères qu'avant ADR-180
                 (`docs/mesures/ADR-180-reduction-2026-11-26.md`). Reste mesuré : pas natif +11 à +14 % sur monde plat,
                 cause non établie (banc natif `adr180_cout`).
     - [x] **ADR-181, le matériau sous la roue** (accepté le 2026-11-26, A32, R-1074) : rapport de roue (ABI 37,
           `SIM_OUT` 8), `WheelView.surface()`, prédiction, `/axion wear`. Essai à deux processus d'un contrôleur qui le lit
           fait le 2026-11-26 (`axion:test/vehicule_adherence`) ; corrigé : un rejeu recevait le sol d'un autre pas. À surveiller :
           sur cette piste, T-416 a échoué deux fois sur sept (téléportation au choc contre l'obstacle ou au démarrage).
     - [x] CAP-53, mesure et parallélisme. Serveur mesuré le 2026-11-25 (`tools/campagne/mesure.py`,
           `docs/mesures/CAP-53-serveur-2026-11-25.md`) : 20 TPS jusqu'à 128 véhicules ; budget de 3 ms dépassé à 128
           (gouverneur au palier 3) ; tout le pas sur le thread du serveur, pool `axion-job` à zéro. Client mesuré le
           2026-11-26 (`--client`, `docs/mesures/CAP-53-client-2026-11-26.md`) : environ 390 images/s à 128 véhicules à
           l'écran, p95 3,4 ms (une première passe nettement plus lente, écartée : non reproduite) ; serveur seul
           sans régression nette. Fréquences de la physique et du groupe motopropulseur mesurées le même jour
           (`docs/mesures/CAP-53-sous-pas-2026-11-26.md`, rien de changé). Restaient : les autres sous-systèmes, une passe
           répétée avec joueurs, et l'ADR de l'extension du parallélisme (déterminisme C-16) avant tout code. Depuis :
           les autres sous-systèmes mesurés et l'extension tranchée par ADR-195 (voir « CAP-53 : mesurer les autres
           sous-systèmes », plus bas). La passe avec joueurs, qui manquait, est faite le 2026-12-11 (A80).
     - [x] CAP-42 (2026-11-18) : `ContentCheck` dit non vérifiés, sans les refuser, les contrôleurs, widgets et
           paramètres d'addon dont le code ne se charge pas hors jeu (`VehicleExtensions.withoutCode()`).
     - [x] ADR-174, tranches 9a1 et 9a2 (2026-11-18) : schéma 7, `actions` d'une interaction (`hide_node`,
           `show_node`, `swap_mesh` par node, `set_material_param`), état des nodes sauvegardé (`axion:nodes`) et
           répliqué (descripteur 9). Suite : 9b (événements) à 9g.
     - [x] ADR-174, tranche 9b (2026-11-18) : `events` au schéma 7, `emit_event`, `ContentEventListener`, `Assembly.emit`,
           `S2C_Event` et protocole 13, `net.events_per_player_tick`.
     - [ ] ADR-176, tranche 11c (usure) : 11c1 natif et contrat FAIT (2026-11-20, ABI 32, formule : travail de frottement) →
           11c2 instance/sauvegarde par nom FAIT (2026-11-24) → 11c3 réseau/source/tolérance FAIT (2026-11-24) → 11c4 API/commande/action/overlay/guide FAIT (2026-11-24, ffb8bb46) → films moteur (FAIT, vérifié sur images) et pneus (à rejouer : seuil de contrôle corrigé) FAIT dans FilmDesParametres (`runFilmMoteur`, `runFilmPneus`) → 11d météo en quatre pas, voir la précision d'ADR-176 : 11d1 natif (DM-07 `wet`, roue `wet_grip`, `SET_WET`, bloc v4, ABI 33) FAIT (2026-11-24, 27fc2fbd) → 11d2 Java (pluie lue, intégrateur, `SET_WET`) et 11d3 réseau (descripteur 15, protocole 16, `vehicle.wet`, tolérance) FAITS (2026-11-24, CI locale à passer) → 11d4 neige, GameTest, guide, mesure de coût, film, clôture D7 FAIT (2026-11-24, a7778e18) ; ADR-176 clos, restent ouverts le rendu de l'usure est réglé (Killian, 2026-11-24 : l'API suffit, `visibility`/`map`/`color` sur `wheel.<roue>.wear`, guide « Montrer l'usure », test ProceduralTracksTest ; le moteur ne fournit aucun pneu usé), le mouillé sans vue d'API ni commande (depuis : lu par `/axion wear`, ADR-181, 2026-11-26 ; la source `vehicle.wet` le donne), un essai à deux clients (FAIT le 2026-11-26, `portage.py --valeurs`). ADR-177 : 12c FAIT (`axion.mixins.json`), 12a1 FAIT (schéma `occupant`, rendu, œil, pose debout, guide), 12a2 FAIT (overlay `seats`, film `runFilmOccupants` : œil mesuré à 0,635 m comme attendu ; la Charger ×1 non faite, demande Blender), la Charger aux deux conventions FAITE le 2026-11-25 (`runFilmOccupants -PfilmCharger`, accord Blender de Killian) ; 12b FAIT (mannequin du joueur généré par `./gradlew genMannequin`, jugé par le banc de rendu, `axion-cli mannequin`) ; ADR-177 clos hors CAP-14 : **ADR-178 (CAP-14) ACCEPTÉ par Killian le 2026-11-25 (Q1 à Q7 comme recommandé)** : collision par `Entity.collide`, support, transport client puis serveur (access transformer), poussée, masse du proxy ; 13a FAIT (le balayage natif `axion_collide_box_definition`, ABI 34, tests natifs et d'ABI) → 13b FAIT (Mixin `Entity.collide`, `AssemblyCollision`, `BoxSlide`, `physics.player_carry`, deux GameTests) → 13c FAIT (support, transport client, banc ADR-178 D3 : 1,81 bloc porté, dérive 0 ; corrigé : registres par côté) → 13d FAIT (transport au serveur compensé par la latence, access transformer, `net.carry_tolerance`, banc ADR-178 D4 en survie) → 13e FAIT (poussée au client, proxy du joueur de 80 kg, ABI 35, `/axion carry`) → 13f FAIT (`carry: false`, API `carried`/`CarryListener`, overlay `supports`, guide ; corrigé : la poussée s'arrête aux blocs, le support meurt à la reliure) → 13g FAIT (essai réseau `tools/campagne/portage.py` vert à 100 ms par sens ; corrigé : les entités portées freinaient leur support, glissement sur les pentes, support perdu au serveur) → film. CAP-14 OUVERTE — état au 2026-12-05 : deux joueurs FAITS (ADR-184, ADR-185 : l'autre client voit le joueur porté à sa place, jambes immobiles, essais verts le 2026-11-27 ; un mob porté suit la même règle, ADR-184 D3, sans essai à deux trouvé) ; coût mesuré au serveur, au client sur une passe (ligne « CAP-14, coût » plus bas) ; la grille d'ADR-178 garde ouverts le coût du client et l'ensemble en mouvement. Aussi ouvert, sans trace de correction trouvée : la prédiction du conducteur voit en retard un passager debout sur son toit. t891 (corde fragile) : CORRIGÉ le 2026-11-25 — une attache posée au pas où un corps allait s'endormir ne se tendait jamais ; elle réveille désormais ce qu'elle joint (ADR-171, précision). À examiner : `axion:test/siege` posée au sol ne bouge que de quelques centimètres sous 15 000 N·s dans un GameTest, alors qu'une forme semblable glisse de 2,5 blocs en natif (couture de tuiles comprise, et la même forme à trois cubes avec le sommeil géré, 2026-11-25) — cause non trouvée, côté jeu. EXAMINÉ le 2026-11-26 : ne se reproduit pas (2,12 blocs en jeu comme en natif, la caisse pèse environ 3 t ; un cochon posé devant l'arrête à 0,25 bloc, comme un mur — la scène du 25 n'a pas été conservée). En cherchant, un vrai défaut : l'impulsion d'un événement de contact était celle d'un seul point (R-615 demande la paire), un véhicule ne poussait presque pas ce qu'il heurtait ; CORRIGÉ (ADR-149 et ADR-123, précisions). Tranché par Killian le 2026-11-26 et FAIT : avec une entité, l'événement du tick porte la somme des sous-pas (ADR-123, précision). Suite M5 : CAP-53 (mesure), CAP-52 au gel, DoD à prononcer par Killian. Banc D5 (sortie au sneak, 0,068 à 0,093 bloc sur GitHub) : cause lue dans le run du 2026-11-25 17:09 — le joueur, posé en l'air, tombe puis la poussée d'ADR-178 le sort de la caisse ; le banc juge désormais la sortie au plus près de la descente et l'accord client-serveur (2026-11-26 ; vert sur GitHub à sa première passe).
     - [x] ADR-184 (CAP-14) — **accepté** le 2026-11-26 (A35), **mis en œuvre** le même jour (descripteur 18,
           `AXION-20`, R-1665) : essai à deux joueurs vert sans film (2/2), **rouge filmé (2/2)**. Reste : sous charge,
           le retard estimé par le serveur varie (7 à 10 ticks relevés) et la place répliquée glisse jusqu'à 1,05 bloc
           (ADR-184, « Précision — les essais »). Choix de Killian (2026-11-26) : lisser le retard côté serveur, après
           relevé. Relevé FAIT le 2026-11-26 (`portage.py --retard [--gigue MS]`, `tools/campagne/retard.py`) : le
           retard réel bouge avec la gigue, le lissage ne le suit pas.
     - [x] ADR-185 (CAP-14, A36) — **accepté** le 2026-11-26 (le porté envoie sa place), **codé** le même jour
           (`C2S_Carried`, `AXION-21`, R-1666) : tests unitaires, 167 GameTests, essais à deux joueurs verts le
           2026-11-27 (dérive dessinée 0,008 bloc, gigue 40 et 100 ms et film compris ; un porté mis à jour avant son
           assembly corrigé).
     - [ ] R-1690 : des messages d'un conducteur honnête ignorés au plafond (7 des 12 essais de prédiction à 20 ms de
           gigue, et à 100 ms le 2026-11-27 ; aucune déconnexion vue) — [ADR-186](../docs/decisions/ADR-186.md)
           **accepté** par Killian le 2026-12-02 (A37) et mis en œuvre : chaque genre de message a son compte ;
           l'essai de prédiction rejoué aux deux réglages : aucune ligne « limitation » ; T-416 échoué une fois sur
           trois à 100 ms (29,8 cm, 263 %), cause non établie — à surveiller.
     - [x] ADR-183 (CAP-34, CAP-11) — **accepté** le 2026-11-26 (A34) : forces et couples, téléporter, figer,
           renommer ; tranches de l'ADR. **Tranche 1** (renommer, forces et couples, ABI 41) FAITE le 2026-11-27.
           **Tranche 2** (téléporter, ABI 43) FAITE le 2026-11-27 ; non éprouvé : conducteur prédit téléporté, arrivée
           hors de portée de chargement. **Tranche 3** (figer et mener, ABI 44) FAITE le 2026-11-27 ; essai à deux
           processus du gel au volant réussi. **Tranche 4** (grille D7, bornes, téléportation dessinée) FAITE le 2026-11-27 ; question K (gel à plusieurs causes) : accepté
           par Killian le 2026-12-02 (A38) et mis en œuvre.
           Le 2026-11-27 aussi : passagers téléportés au loin, `/tp` de Minecraft et NBT recopié ailleurs corrigés (le
           point non éprouvé de la tranche 2 l'est : GameTests et essai `prediction.py --tp`) ; film `runFilmGel`.
          Éprouvés à deux processus : l'ascenseur (`portage.py --ascenseur`) et la poussée d'un joueur au sol
          (`portage.py --poussee`).
     - [ ] CAP-14, coût (CAP-53) : entités au serveur **mesurées** le 2026-11-27 (`mesure.py --portes 8 [--sol]`,
           3 à 7 µs par entité portée, au niveau du bruit) et joueurs le 2026-12-02 (`--joueurs 1 [--sol]`, environ
           25 µs par joueur porté) ; client sur une passe (`portage.py --profil`, trois échantillons : de l'ordre de
           0,1 ms par tick), à étoffer si besoin.
     - [ ] CAP-34, restes de M5 : [ADR-188](../docs/decisions/ADR-188.md) **accepté** par Killian le 2026-12-02 (A40,
           Q1 à Q4 comme recommandé) : joints engrenage et crémaillère par couplage de deux joints, échelle d'une
           definition ; ABI 45, schéma 9. Tranches : 1 couplage natif et ABI 45 (FAITE le 2026-12-02) ; 2 schéma 9, compilation, validateur (FAITE le 2026-12-02,
           preuve en jeu le même jour : `test/joints/engrenage`, GameTest `adr188_unCouplageEntraineLaSecondeRoue`) ; intermittent du 2026-12-03 : `adr188_unRapportRegleEnRouteEstSuivi` a échoué
           3 fois sur 8 lancements locaux (« première roue a encore avancé de 0,5 rad : -2,86 puis -9,14 ») avant et après le cumul de l'angle ;
           **cause trouvée et corrigée le 2026-12-04** : le test lisait les corps par leur rang (voir « Traque », plus bas) ;
           3 rapport réglable par instance (FAITE le 2026-12-02 : `coupling.<nom>.ratio` en valeur absolue,
           `SET_PARAMETERS` de 168 octets, ABI 46) ; 4 échelle d'une definition (FAITE le 2026-12-02 : `scale` au schéma 9,
           option d'asset `definition_scale`, variante du registre, `DefinitionScale`, `COMPILER_VERSION` 16, GameTest
           `adr188_uneDefinitionALEchelleDeMoitieMesureEtPeseEnConsequence` ; film `runFilmEchelle` du 2026-12-02 : à masse calculée le
           cube à 0,5 saute de 3,25 m contre 5 cm, à masse déclarée les deux de 1,27 m). L'échelle d'une instance par commande reste
           à part : [ADR-189](../docs/decisions/ADR-189.md) **accepté** par Killian le 2026-12-02 (Q1 à Q4 comme recommandé ; A41) :
           1 variantes de definition, plafond (FAITE le 2026-12-02 : `acquire`/`release`, `content.max_scale_variants`) ;
           2 facteur d'instance, sauvegarde, API, reliure à l'échelle, réseau, client (FAITE le 2026-12-02 : `setScale`,
           `axion:scale`, `PersistedState.scaled`, GameTests `EchelleDInstanceGameTests` ; l'origine du corps racine, non son
           centre de masse, reste en place) ;
           3 `/axion scale`, `defs info`, événement (FAITE le 2026-12-02 : commande, `scaleVariantsOf`,
           `AssemblyListener.scaled`, GameTest `adr189_laCommandeEtLEcouteurDisentLEchelle` ; film `runFilmEchelleInstance` du 2026-12-02 : le buggy change d'échelle sous les yeux, hauteurs mesurées ×0,504, ×1,993, ×1,000 pour 0,5, 2 et 1). Véhicule à roues à l'échelle 0,5 posé sur ses quatre roues en jeu (GameTest
           `adr188_unVehiculeAEchelleDeMoitieSePoseSurSesQuatreRoues`) ; non prouvé : qu'il roule, ni sièges et vues.
           Essais à deux processus du 2026-12-03 : porté assis et véhicule vu à ×0,504 (`portage.py --siege --echelle 0.5`) ;
           conducteur à pleine vitesse (`prediction.py --echelle 0.5`) : T-415, T-416 (12,2 cm au trajet) et ECHELLE verts,
           `setScale` en 0,85 ms. Une première course rouge à 408 ms de latence (coupure de la prédiction à 400 ms), non
           reproduite, non élucidée : voir la précision d'ADR-189. Longueur d'un treuil à l'échelle prouvée (GameTest rouge sous mutation de `scaleLengths`, 2026-12-03).
           Ouverts : client sans l'addon, assembly portée, origine du mod appelant, mutation de `PersistedState.scaled`.
           **Restes repris le 2026-12-10 (lot cap34, [ADR-201](../docs/decisions/ADR-201.md), A65 à A67)** : client sans
           l'addon sans objet (refusé au handshake), autre version de la definition (GameTest), assembly portée (GameTest),
           cause d'une échelle (`setScale(f, cause)`, `axion:scale_cause`), écart des couplages dans l'état prédit (bloc 7,
           ABI 51), `SIM_OUT` 11 et `/axion couplings`, `/axion freeze list`, liste des types de couplage fermée par décision,
           rapport réglé sauvé et relu, révision qui garde ses couplages, exemple `axion:example/gearbox` (R-1790 : six) ;
           grilles d'ADR-183, 188 et 189 refaites ; ce qui reste est à la ligne CAP-34 de « Clôture de M5 ».
           Grille D7 d'ADR-188 écrite le 2026-12-05 (elle manquait) ; ses axes ouverts : coût d'un couplage non mesuré,
           types de couplage sans registre, sauvegarde et réseau non éprouvés, état du couplage absent de l'état prédit
           exporté, révision qui garde ses couplages non testée, aucun diagnostic en jeu, aucun exemple créateur, aucune
           mutation.
     - [x] CAP-11, derniers manques de M5 : [ADR-190](../docs/decisions/ADR-190.md) **accepté** par Killian le 2026-12-03
           (Q1 à Q4 comme recommandé ; A42). Tranches : 1 nodes par l'API (FAITE le 2026-12-03) ; 2 sections de pièce, schéma 10 (FAITE le 2026-12-03) ; 3 sources
           d'addon (FAITE le 2026-12-03 : `AddonSource`, R-1451, `ExampleSources`, 203 GameTests verts) ; 4 canaux d'addon (FAITE le 2026-12-03 : `ChannelSink`, R-1452, `ExampleExhaust`) ; 5 données envoyées aux clients (FAITE le 2026-12-03 : `SyncedDataListener`, `S2C_CustomData`, protocole 22, R-1667, `ExamplePlates`) ; 6 grille D7, guides, exemples, et un film 60 Hz de CAP-11
           (FAITE le 2026-12-04 : grille en précision d'ADR-190, film `local/films/2026-12-04_adr190_addons.mp4`).
           Ouverts par la grille : coût d'une source ou d'un puits non mesuré, aucune mutation ciblée, aucune commande
           `/axion` pour voir ces surfaces en jeu, retrait par cause d'un node.
     - [x] CAP-11, services de l'API : [ADR-191](../docs/decisions/ADR-191.md) **accepté** par Killian le 2026-12-03
           (Q1 à Q4 comme recommandé ; A43), tout en M5. Tranches : 1 `state`, `diagnostics` ; 2
           `ContentQuery.describe`, matériaux, pneus, groupes ; 3 rayon et sockets ; `quality` avec C-77 ; puis la
           grille D7 de CAP-11. Tout fait le 2026-12-04 (sous-cases ci-dessous) ; CAP-11 elle-même n'est pas déclarée
           tenue en A.7.
       - [x] Tranche 1 (2026-12-03) : `AxionApi.state`, `stateCauses`, `diagnostics` (R-1763, R-1764) ; panne native
             désormais rangée en `DISABLED` (25.7) ; exemple et GameTest du mod témoin, guides « Tester ton addon ».
       - [x] Tranche 2 (2026-12-04) : `ContentQuery.describe`, `materials`, `tires`, `collisionGroups` (R-1765, R-1766) ;
            `ExampleCatalogue` du mod témoin, guides « Écouter et refuser un geste ».
       - [x] Tranche 3 (2026-12-04) : `AxionApi.physics().raycast`, `Assembly.socketNames` et `socket` (R-1767,
             R-1768) ; la pièce aussi au client (Killian) : le balayage dit le collider touché, ABI 49 ; `ExampleAim`
             du mod témoin, guides « Écouter et refuser un geste ».
       - [x] Grille D7 d'ADR-191 (2026-12-04), en précision de l'ADR ; onze mutations tuées, quatre tests renforcés.
       - [x] Points ouverts de la grille qui tiennent à M5 (faits, ADR-193) : coût du rayon (ni budget ni
             mesure) ; un rayon n'exclut pas ce qui est attaché ou porté ; registres résolus sans commande, et
             matériaux, pneus et groupes sans enregistrement par objet Java.
       - [x] `socket` et le rayon chez un vrai client, au banc de rendu (2026-12-04) : verts aux 2e et 3e passages. Le
             1er était rouge, une assembly non identifiée au-dessus du maillon ; si l'essai rougit, il la nomme.
       - [x] D7 `quality()` (2026-12-04, avec C-77, `fe14e56c`) : `quality()`, `registerQualityListener`, R-1769.
       - [x] Restes de la grille D7, décidés par Killian le 2026-12-04, avant la DoD de M5 (ADR-193, grille remplie) :
             - [x] mesurer le coût du rayon et lui donner un budget, avec mode approché au-delà (ADR-193 D3, R-1775,
               2026-12-04) : 14,6 µs en médiane sur une remorque, défaut 1 ms par tick ; 217 GameTests verts ;
             - [x] option du rayon : l'ensemble relié par des attaches (ADR-193 D2, R-1774, 2026-12-04) ;
             - [x] commande `/axion registry materials|tires|groups` (ADR-193 D1, R-1773, 2026-12-04).
     - [ ] Proposition (ADR-190, précision de la tranche 4) : un canal d'addon qui suive aussi un node **animé** (clip ou
           piste procédurale) ; il faut les matrices par node du natif, donc un changement d'ABI — à proposer à Killian
           si un contenu en a besoin.
     - [x] CAP-52 : `japicmp` en CI (Killian, 2026-12-03) — fait le 2026-12-04 : `tools/ci/api_compat.py`, job
           `api-compat`, référence dans `java/axion-api/api-reference.txt`. Au prononcé de M5 : surface `@Stable` et
           référence avancée.
     - [x] CAP-53 : mesurer les autres sous-systèmes, puis proposer l'extension du parallélisme sans la coder (Killian,
           2026-12-03).
       - [x] 2026-12-03 : attaches, corde et treuil selon le pas physique (`docs/mesures/CAP-53-attaches-2026-12-03.md`) —
             la corde s'allonge selon la fréquence (101 / 155 / 269 mm à 30 / 60 / 120 Hz sous 500 kg) : rien changé,
             à traiter avant toute fréquence réglable. Killian garde ce comportement, documenté dans les guides et
             ADR-171. Restent : animation et prédiction du client, puis la proposition.
       - [x] 2026-12-04 : échantillonnage natif de l'animation, B-05 ajouté à `ax-bench`
             (`docs/mesures/CAP-53-animation-2026-12-04.md`) : 8,2 µs par instance de 64 bones à 192 pistes.
             Restent : la prédiction du client, puis la proposition.
       - [x] 2026-12-05 : prédiction du client (`docs/mesures/CAP-53-prediction-2026-12-05.md`, métriques
             `axion.prediction.*`) : premier pas 85 ms (monde prédit ouvert), puis p50 0,7 ms, p99 8 à 9 ms ; rejeux
             nés du contact avec le véhicule garé, remorqueuse à 48 % démentis, sous le plafond de 50 %. Campagne
             corrigée (entrée propre à chaque lancement, monde neuf). La proposition d'extension : ADR-195.
     - [x] Traque de `adr188_unRapportRegleEnRouteEstSuivi` — cause trouvée le 2026-12-04 : le test lisait les corps par
           leur rang, l'arène de Rapier le change (voir `lessons.md`) ; corrigé avec le test jumeau, échoué en CI. Historique :
           passes de GameTests une par une autorisées (5 au plus,
           2026-12-03). Vert à toutes les passes du 2026-12-03 au soir (18:25 dédiée, 18:44, 19:01, 19:05, 19:41) ; aucune
           reproduction ce soir-là, la cause restait alors à trouver.
     - [x] CAP-11, restes de M5 : [ADR-187](../docs/decisions/ADR-187.md) **accepté** par Killian le 2026-12-02 (A39) et mis en
           œuvre : écouteurs de la vie d'une assembly, des chocs et des commandes du conducteur ; coût d'un écouteur de
           chocs non mesuré.
     - [x] `motor.<nom>.regen` (ADR-182, question F) — FAIT le 2026-11-27, ABI 42.
     - [x] ADR-176, tranche 11b (énergie) : plan et contrats C1 à C7 dans l'ADR (précision « découpage et contrats de
           11b »). 11b1 natif et contrat FAIT (2026-11-20, ABI 31) → 11b2 instance Java/sauvegarde/masse FAIT (2026-11-20) → 11b3 réseau/prédiction/sources FAIT (2026-11-20) → 11b4 API/commande/action/buggy FAIT (2026-11-20) ;
           le film du plein (`runFilmPlein`) FAIT le 2026-11-26 ; ADR-176 clos le 2026-11-24.
     - [x] ADR-176, tranche 11a (2026-11-20) : moteur à démarreur (`powertrain.engine.starter`, contact = variable
           booléenne non sauvegardée), `EngineState` natif, `VehicleInput::native_flags` (`IGNITION`), ABI 30, point mort
           automatique moteur arrêté. Écarts : bit hors de `flags` (pris par les commandes), buggy d'exemple reporté à 11b
           (cinq exemples, R-1790). Suite : 11b (énergie), 11c (usure), 11d (météo) ; film d'ADR-175 10e fait le 2026-12-05.
     - [x] ADR-175, tranche 10e (2026-11-20) : reliure à chaud des assemblies vivantes après un rechargement
           (`content.rebind_per_tick`), occupants repris par nom de siège ; écart avec D6 : pas de clé native
           `(id, sha256)`, inutile (le natif clone à la création). Film FAIT le 2026-12-05 (changement d'échelle,
           `runFilmReliure`, précision d'ADR-175) ; il a fait corriger l'élan perdu à la reliure et les textures d'une
           variante. Restent avant la clôture : le dessin du client pendant 3,95 s en boîte de repli (à décider),
           l'ordre des paquets sans test dédié, la médiane du coût en jeu, deux clients. `Assembly.revision()` ajoutée ; coût
           mesuré : pire tick de reliure à 4 assemblies = 27,9 ms (maximum, JVM froide, avec journal).
     - [x] ADR-175, tranche 10d (2026-11-20) : une instance tient sa definition (`HeldDefinition`), prise à la
           création de son corps natif. Suite : 10e (reliure à chaud, clé native `(id, sha256)`, film).
     - [x] ADR-175, tranche 10c (2026-11-19) : `revision`, `migrations`, `replaces` au schéma 7, `axion:rev`,
           `axion:sha`, migrations de renommage à la lecture, alias d'identifiant. Suite : 10d (une instance tient sa
           definition), 10e (reliure à chaud).
     - [x] ADR-175, tranche 10b (2026-11-19) : corps et joints sauvegardés par nom (NBT 6, `persistence-6.md`),
           migration 5 → 6, restauration partielle nommée (`E-7012`), pose de repos d'un corps nouveau
           (`BodyRests`). Suite : 10c (`revision`, `migrations`, `replaces`, `axion:rev`, `axion:sha`), 10d, 10e.
     - [x] ADR-174 **clos** le 2026-11-19 (9g2 : `/axion defs info`, `/axion events`, overlay `sensors`, coût mesuré,
           grille vérifiée). Reste à proposer à Killian : un modèle d'exemple avec une portière qui se cache (Blender),
           et son film.
     - [x] ADR-174, tranche 9g1 (2026-11-19) : `registerAction`, `registerInteraction`, `open_container` délégué,
           `sensorOccupants`.
     - [x] ADR-174, tranche 9f (2026-11-19) : capteurs déclarés, `SET_SENSOR` (ABI 29), événements
           `sensor.<nom>.enter/exit`, source `sensor.<nom>.count`, descripteur 12.
     - [x] ADR-174, tranche 9e (2026-11-19) : variables `scope: "seat"`, une case par siège, `var.<nom>.<siège>`,
           descripteur 11, sauvegarde par nom de siège, API par siège.
     - [x] ADR-174, tranche 9d2 (2026-11-19) : `weight_source` évaluée au client et `SET_WEIGHT` (ABI 28), `mask`
           de couche au descripteur 10, `AnimationControl.play` avec masque.
     - [x] ADR-174, tranche 9d1 (2026-11-18) : grammaire de `trigger`, évaluée au serveur.
     - [x] ADR-174, tranche 9c (2026-11-18, avant 9b) : `SeatListener`, `InteractionListener`, refus au joueur,
           isolement par `content.listener_strikes` (`E-1012`), guide « Écouter et refuser un geste ».
     - [x] ADR-173 tenu (2026-11-18) : `source(String)` sur `VehicleView` et `Assembly`, des deux côtés ; CAP-43 et
           CAP-45 tenues. Films : le harnais relaie les fautes du serveur (`auServeur`), le film sport attend que la
           file joue la commande, le film véhicule que la bascule revienne.
     - [ ] **Acceptées par Killian le 2026-11-18, toutes questions comme recommandé** (amendements A24 à A28) : ADR-173 (CAP-43, CAP-45), ADR-174 (événements et
           déclencheurs : CAP-02, 04, 05, 11, 16), ADR-175 (CAP-38, CAP-33 ; sa tranche 10a a commencé : le siège non
           retrouvé se journalise), ADR-176 (CAP-12, CAP-20), ADR-177 (CAP-13, CAP-56, direction de CAP-14). Restent
           ensuite l'ADR de CAP-14 (cible Mixin à accepter), CAP-53 avec C-77, CAP-52 au gel de l'API.
           État au 2026-12-05 : ADR-173 tenu, ADR-174 et ADR-176 clos, ADR-177 clos hors CAP-14 ; ADR-175 garde des axes
           ouverts à sa grille (médiane du coût, deux clients ; film fait le 2026-12-05) ; ADR-178 (CAP-14) accepté le 2026-11-25 ; CAP-53
           mesurée, extension tranchée par ADR-195 ; CAP-52 : japicmp en CI, la surface `@Stable` au prononcé de M5.
     - [ ] CAP-10, caméra de véhicule et tableau de bord : **ADR-170 accepté par Killian le 2026-11-15** (F5 fait
           défiler les vues, vues et nodes `camera` déclarés, tableau de bord par défaut + jauges + widgets d'API ;
           sans Mixin). Branche `wip/cap-10`.
           - [x] 7a (2026-11-15) — schéma 5 (`cameras`, `dashboard`), rôle `camera`, `Cameras.check`, builder, exemple `buggy`.
           - [x] 7b (2026-11-15) — les vues (cockpit, poursuite, fixe), F5, repli ; film avec la Charger
                 (`runFilmVues`), envoyé à Killian.
           - [x] 7c (2026-11-15) — le tableau de bord par défaut et les jauges, options du client (`[hud]`).
           - [x] 7d (2026-11-15) — `DashboardWidget`, `DashboardCanvas`, `registerDashboardWidget`, budget mesuré
                 (p50 72 µs) ; compte-tours de l'addon témoin, GameTest en CI.
           - [x] 7e (2026-11-15) — guide « Caméras et tableau de bord » (FR, EN), CDC amendement A20 (12.10,
                 R-1111..R-1115, R-910), `/axion defs info` dit les vues ; CAP-10 tenue. Reste : confirmer par un
                 export Blender réel l'axe de regard d'un empty (flèche Y), puis fusionner `wip/cap-10`. La fusion est
                 faite (les commits 7a à 7e sont dans `master`, vérifié le 2026-12-05) ; export Blender réel fait le
                 2026-12-11, convention confirmée (ADR-170, 7e).
  8. C-48 attaches : remorquage, ancrage au monde (CAP-15, CAP-16), et l'ensemble attaché (CAP-37) —
     **ADR-171 accepté le 2026-11-15**, branche `wip/c-48`, doc dans chaque commit :
     - [x] 8a (2026-11-15) — schéma 6 : sockets en objets (types, forme, seuils, treuil, aimant, prise de
           force, ancrage), `attach`/`detach` paramétrés, rôle socket vérifié au natif (ABI 26), builder.
     - [x] 8b (2026-11-15) — physique : joint d'attache dans la table de C-34, ancrage au monde, ATTACH/DETACH/
           SET_ATTACHMENT_LENGTH, rapports (SIM_OUT 7), rupture ; ABI 27 ; T-890, T-891, T-893, déterminisme.
     - [x] 8c (2026-11-15) — graphe (E-8030, max_chain), `Attachments` et l'écouteur, interaction, commandes,
           treuil, aimant, prise de force, ancrage ; GameTests T-890 à T-893. Sources attach.*/socket.* → 8d.
     - [x] 8d1 (2026-11-15) — sauvegarde : `axion:atts`, suspension et rétablissement (T-894, T-890b).
     - [x] 8d2 (2026-11-15) — réseau et rendu : descripteur 7 / protocole 11, cordes dessinées, sources
           attach.* et socket.* ; film runFilmRemorque.
     - [x] 8d3 (2026-11-15) — le remorquage au film : la traînée et les ruptures venaient d'une masse fausse
           (centre de masse déclaré → physics.mass non répartie, 1954 kg au lieu de 340 ; correctif de D2
           d'ADR-151). Test du limiteur au tiers des gaz ; remorqueuse avec antipatinage ; film en remorquage
           plafonné à la vitesse du slalom. Reste : point mort à la demande d'une boîte automatique, absent ; les
           autres films (vehicule, vues, roues, paramètres, sport, limiteur) rejoués le 2026-11-18 : tous réussis,
           après deux corrections des films eux-mêmes (la file des entrées, ADR-168 D3).
           2026-11-17 : corde `rope` élastique à 3 Hz (choc de retension 9-17 kN → 3,5 kN au film ; treuil rigide) ;
           passager mesuré à son point d'assise (le décalage de monture glissait au tangage : 0,030 → 0,0000) ;
           remorque qui freine avec la voiture ; corde molle posée sur le sol ; rétablissement d'une attache
           après que le natif a créé ses deux extrémités (course révélée par T-894) ; redressement en
           remorquage en 12 s.
     - [x] 8e — l'ensemble (CAP-37), décidé le 2026-11-18 (ADR-171 Q8 protocole 12, Q9 ticket de chunk) :
       - [x] 8e1 (2026-11-18) — activité native par ensemble : sommeil, réveil, relevé et plafond sur la composante d'attaches.
       - [x] 8e2 (2026-11-18) — déchargement commun : ticket de chunk sur les chunks de tout l'ensemble.
       - [x] 8e3 (2026-11-18) — la poursuite cadre l'emprise de l'ensemble (graphe client des attaches répliquées).
       - [x] 8e4 (2026-11-18) — protocole 12 : réglages complets des attaches répliqués, correction à un état par membre.
       - [x] 8e5 — prédiction client de l'ensemble :
         - [x] 8e5a (2026-11-18) — l'état d'un ensemble (net.EnsembleState) et sa tolérance, membre à membre.
         - [x] 8e5b (2026-11-18) — monde prédit à plusieurs assemblies : membres ajoutés et retirés, leurs attaches posées avec
               les réglages répliqués, export et restauration de chacun.
         - [x] 8e5c (2026-11-18) — le client : membres synchronisés sur la correction, retirés des proxies cinématiques, une piste
               prédite par membre (la remorque dessinée au même instant que la voiture).
         - [x] 8e5d (2026-11-18) — essai à deux processus et film : T-415 et T-416 réussis avec la remorque ;
               672 octets d'états par correction, 13,4 Kio/s, sous 21.10.
     - [x] Clôture de C-48 (2026-11-18) — la grille d'ADR-171 relue ; trois promesses tenues avant de la cocher :
       - [x] `/axion defs info` dit les sockets d'une definition (nom, types acceptés, réglages) — axe Diagnostic ;
       - [x] l'overlay `sockets` (rang 13) : le repère de chaque socket dessiné en jeu — axe Diagnostic ;
       - [x] les exemples créateur : `winch_rope` au schéma 6 (socket `sortie_cable`, treuil piloté par la variable
             `treuil`) ; le buggy (socket `attelage`) — axe Créateur. Une remorque d'exemple avec son propre modèle
             reste à proposer à Killian (Blender) ; la remorque du contenu de test en tient lieu ;
       - [x] la grille vérifiée axe par axe ; CAP-15 (sauf le transfert de dommage, M6) et CAP-37 tenues en A.7 ;
             C-71 corrigé (les commandes des attaches telles qu'elles sont) ;
       - [x] `wip/c-48` fusionnée dans master (avance rapide), la CI GitHub y rejoue tout.
  9. C-77 gouverneur, C-73 overlay : [ADR-192](../docs/decisions/ADR-192.md) **accepté** par Killian le 2026-12-03
     (annotation des nodes de détail en M5, logique en Java, `render.max_skinned_instances` à 128), A44. Tranches :
     - [x] 1 : D1, D2, D6, D7 et `/axion render quality` (T-981, T-982), avec le skinning CPU du backend natif (D3) —
       faite le 2026-12-03, bancs de rendu vanilla et natif verts ;
     - [x] 2 : D3, la chaîne de 19.12 et l'annotation des nodes de détail (T-980, T-640, T-641) :
       - [x] 2a : les crans du rendu (LOD, distance, détails, skinning, instances) et leur ordre, R-847 (2026-12-03) ;
       - [x] 2b : `render.detail_nodes` au schéma 11, masquage, preuve au banc de rendu (2026-12-03) ;
     - [x] 3 : D4, D5, le palier `SAFE` (T-642, T-983, T-984) :
       - [x] 3a : D4, T-983 et T-984 en Rust (`quality_sim.rs`, 2026-12-04) ;
       - [x] 3b : D5, le palier `SAFE` (T-642, R-1893), `SET_PILOTED`, ABI 47 (2026-12-04 ; joueur au siège
             `driver`, drapeau `SUSPENDED` : décisions de Killian) ;
     - [x] 4 : D8, l'API `quality()` (ADR-191 D7), l'overlay C-73 et `/axion diag dump` (T-570) ;
       - [x] 4a : `/axion diag dump` et `/axion diag dump client` (R-442, 2026-12-04) ;
       - [x] 4b : `AxionApi.quality()` et `registerQualityListener` (ADR-191 D7, R-1769, 2026-12-04) ;
       - [x] 4c : l'overlay C-73 (`overlay.enabled`, `overlay.key`, R-820, R-1776, T-570), avec l'indicateur de
             capacités laissé par T-491d (ADR-128) ; la déformation s'y dit « avec la M6 » (2026-12-04) ;
     - [x] 5 : D9, les budgets (R-1850, T-007).
       - [x] 5a (2026-12-04) : `budgets.render_prep_ns = 0` veut dire sans limite des deux côtés (R-300).
       - [x] 5b : `budgets.asset_ns_per_tick = 0` laisse aussi les definitions sans limite (elles tombaient à une par tick).
       - [x] 5c (2026-12-04, décision de Killian) : `budgets.sim_ns_per_tick = 0` veut dire sans limite, la simulation ne se dégrade plus.
       - [x] 5d (2026-12-04, décision de Killian « réduire le coût ») : le tick à vide saute la simulation (R-403,
             `IdleGate`) — 204 µs → 13 µs en médiane sur serveur dédié (`docs/mesures/ADR-192-tick-a-vide-2026-12-04.md`).
       - [x] 5e (2026-12-04, décision de Killian « cran de qualité ») : `budgets.max_triangles_frame` entre dans la chaîne
             du rendu (R-845, R-847) ; la métrique ne compte plus les dessins cachés.
       - [x] 5f (2026-12-04, décisions de Killian « étaler les créations » puis « plancher 4 par tick ») : la part native
             de la file des créations tient sous `budgets.submit_ns`, au-delà de quatre créations par tick (R-280, R-1730).
       - [x] 5g (2026-12-05) : T-007 confronte la table 25.2 (surcharge et repli par budget, journal latéral ajouté) aux fiches
             de composants et aux budgets mesurés en Java.
       - [x] Grille D7 d'ADR-192 : écrite le 2026-12-05 ; trois manques répondus par Killian le même jour, fermés :
         - [x] D10 : forcer un niveau par l'API (`AxionApi.forceQuality`, R-848, A46) ; la priorité au joueur ;
         - [x] D11 : overlay et `/axion render quality` en FR et EN, touche de l'overlay dans le menu Contrôles
           (`overlay.key` retirée, R-1776, A47) ;
         - [x] D12 : distance et biais de LOD par assembly, à chaud et répliqués, remplaçant ceux de la definition
               (ADR-194, accepté et mis en œuvre le 2026-12-05 : R-1786, A48, protocole AXION-23).
  - [x] CAP-53, prise du volant décomposée (2026-12-05) : à froid 116 à 196 ms, à chaud environ 4 ms ; préchargement
        des classes à la connexion : 64 ms (prototype). [ADR-195](../docs/decisions/ADR-195.md) **accepté** par Killian
        (échauffement) et FAIT le même jour (R-1685, A49) : à froid 32 à 40 ms avec, 119 à 168 ms sans, trois passes
        chacun. Rien de plus proposé.
  - [x] **CAP-53, extension du parallélisme à proposer** (Killian, 2026-12-05 : « la prise du volant ») : proposée et
        tranchée par ADR-195 — pas de parallélisme, la mesure contredisait la prémisse.
  - [x] **Section `render` d'une definition** (manque constaté le 2026-12-03 : `shadow`, `max_distance`,
    `lod_bias`, `decals`, acceptée par le schéma et lue nulle part). Décision de Killian le 2026-12-04 :
    **appliquer** `max_distance` et `lod_bias` par definition en M5, **accepter avec un avertissement**
    « pas encore livré (M9) » `shadow` et `decals`. Fait le 2026-12-04 (R-1785) : la plus courte des deux
    distances, biais sommé borné de -2 à 3 dans 3 bits des drapeaux du candidat, `RENDER_IN` 4, ABI 48.
  - [x] **Persistance d'un tronçon caché puis rendu** (2026-12-08, précision d'ADR-153) : l'assembly garde son état
        et revient dans l'index des collisions ; GameTests `uneAssemblyCacheePuisSuivieDeNouveauGardeSonEtat` (rouge
        puis vert) et `uneAssemblyDechargeeAvecSonTronconGardeSonEtat`. Mis de côté, sans test qui le prouve : le cas
        d'une assembly cachée alors qu'elle attend encore son corps (`orphelins.patch`, hors du dépôt).
  - [x] **Un corps naît sur un sol bâti** (2026-12-08, ADR-197, R-644, A51) : la création attend les tuiles de ce
        qu'il occupe en tête. Révélé par le test du passager quand les deux tests ci-dessus ont décalé la passe.
        **À ratifier par Killian.**
  - [x] **Une attache suspendue revient à sa longueur** (2026-12-08, précision d'ADR-171) : GameTest
        `adr171_UnTreuilSuspenduPuisRetabliGardeSaLongueur`, rouge puis vert.
  - [x] **Audit des pertes d'état, suite** (2026-12-08), clos le jour même, quatre questions tranchées par Killian
        « comme recommandé » : A (ADR-123, 1eae364f), B (ADR-171, a4f62393), C (ADR-167, c24d6fdd), D (ADR-198,
        4fb45acb). Le constat d'origine : trois questions à Killian dans `local/questions-pour-killian.md`
        — impulsion d'un mod sur un corps suspendu (contre ADR-123, correctif prêt dans `local/sauvegardes/`), consigne
        du treuil par l'API, conduite par un mod après rechargement. Restent : l'état du moteur, de la boîte et de la
        direction à la recréation d'un corps : analysé dans le code : le moteur qui tournait redémarre (démarreur
        0,8 s), la boîte automatique remonte ses rapports (temps non mesuré), le rapport manuel est redemandé par
        l'entrée ; question Q-2026-12-08-D, car rendre l'état du moteur change l'ABI.
  - [x] **Audit 7 (visions V4 engins articulés, V5 parcs et mini-jeux)** inscrit le 2026-12-08 sur décision de
        Killian : CAP-77 (joints commandés) et CAP-78 (surface mobile) en M5b, précisions de CAP-11, CAP-17, CAP-19 et
        CAP-34 (amendement A52, ADR-160 D8).
  - [x] **L'API des sièges (CAP-11, précision A52), en M5 avant sa clôture** : l'occupant d'un siège, asseoir
        quelqu'un à un siège nommé, éjecter un siège — ADR-199, A55 : `Assembly.occupant`, `seat`, `eject`,
        `SeatResult` ; GameTest `adr199_UnModAssoitLitEtEjecteParLeNomDuSiege`.
  - [x] **Q-B : la consigne du treuil gardée** (`axion:atts`, clé `target`, amendement A53) — GameTest
    `adr171_UnTreuilSuspenduEnCourseFinitDEnroulerJusquASaConsigne`, rouge sans `restoreWinchTarget`.
  - [x] **Q-D : l'état du moteur rendu au corps recréé** (ADR-198, A54, ABI 50) : bit 1 de `axion:flags`, drapeau
    `ENGINE_RUNNING` de la création ; GameTest `adr198_UnMoteurQuiTournaitTourneEncoreQuandSonCorpsRenait`.
  - [x] **Un capteur recréé garde ce qu'il tenait** (2026-12-08) : il redonnait `enter` sans `exit` ; le contenu passe
        au corps neuf, qui le réconcilie à son premier rapport (ADR-174, précision du 2026-12-08). Deux GameTests ;
        les écouteurs d'essai ne s'effacent plus l'un l'autre (`EcouteursDeTest`).
  - [ ] **Clôture de M5** (inventaire du 2026-12-09, trois décisions de Killian le même jour « comme recommandé »),
        du plus petit au plus gros :
    - [x] CAP-12 : inscrire en A.7 le renvoi de la réserve d'énergie d'un objet sans roue (décision du 2026-11-26).
    - [x] CAP-20 : une vue API de la route mouillée — faite le 2026-12-09 (`VehicleView.wet()`, A57 ; la vue
          prédite rendait aussi une usure à 0, corrigé) ; enquête sur les +11 à 14 % du pas natif sur un monde plat :
          **cause établie le 2026-12-09** (précision d'ADR-180, A58) — la roche-mère sous la terre fait un collider
          de plus par tuile ; une surcharge qui les réunit rend le coût d'avant (passes alternées).
    - [x] CAP-33/38 : garder l'ancien modèle pendant la reliure — **fait le 2026-12-09** (précision d'ADR-175, A59 ;
          film : 0 image en boîte de repli sur 1 188) ; test de l'ordre registre puis instantanés — **fait le
          2026-12-09** (A60, rouge si le registre ne part pas) ; coût médian d'une reliure en jeu — **0,29 ms par assembly**
          (0,41 à une première série), fin de tick de 1,1 à 3,8 ms au tick de reliure (`mesure.py --reliure 20`) ; deux clients — **verdict `RELIURE_VUE` réussi**, rouge si le
          registre rechargé ne part pas au second client. Grille D7 d'ADR-175 close, CAP-33 et CAP-38 tenues (A68).
    - [x] Enquête : `prediction.py --recharge` échouait sur l'écart après la reprise (0,30 m) — **établi le
          2026-12-09** (précision d'ADR-175) : le véhicule rechargé, qui garde son élan depuis le 2026-12-05, heurtait
          de face le véhicule garé de l'essai et le poussait au serveur ; le monde prédit bute sur son proxy (poussée
          prédite, M12). Obstacle garé de côté sous `--recharge` : réussi, 0,019 m. Relevés dans `.runs/campagne/cap33/`.
    - [x] CAP-14 : mesure du coût client plus complète ; ensemble attaché en mouvement ; mob porté vu par deux
          clients ; passager debout vu tard par la prédiction du conducteur.
      Plan (2026-12-10) : un scénario et un verdict par point, rouge avant d'être cru vert.
      - Passager debout : `prediction.py --passager`, témoin `--passager-temoin` (obstacle garé de côté dans les deux) ;
        verdict `PASSAGER` : au monde prédit du conducteur, le proxy du passager va à la vitesse de son support. La cause
        s'établit par ce verdict avant toute correction ; l'effet (écarts, rejeux) se lit face au témoin.
      - Ensemble en mouvement : `portage.py --attelage`, le joueur sur la remorque tirée à la corde ; seuils du portage.
      - Mob vu par deux clients : `portage.py --observateur --mob` ; le client porté et l'observateur mesurent chacun la
        dérive du mob dans le repère du corps.
      - Coût client : compteurs `axion.carry.*` au client, au moins trois passes de `portage.py --cout`.
      - Reliure (CAP-33/38) : médiane par `mesure.py --reliure` ; deux clients par `prediction.py --recharge
        --observateur`.
      Fait les 2026-12-10 et 11 (précision d'ADR-178, A69) : coût client 0,25 ms par tick (une passe à 0,57) ; remorque
      tirée VERT (dérive 0,015) ; cochon : juste chez les deux, mais il poussait le porté (0,37 bloc, boîtes à un tick
      d'écart) — corrigé, 0,009 ; passager : proxy posé sur le corps prédit, 10 rejouées au lieu de 67 (`PASSAGER`
      réussi, rouge par sabotage). Restent dits et non isolés : 10 rejouées contre 1 au témoin ; `T-415` à 2 ticks avec
      le passager, au seuil de 1 mm.
    - [x] CAP-11, restes de M5 (sauf la poussée prédite, renvoyée en M12) — **faits les 2026-12-09 et 10** : mutation
          des nodes, des sources, canaux, sections et données (deux défauts corrigés : une source qui lit une boucle,
          un validateur de section qui casse) ; relecture d'un node disparu ; commandes `/axion` des extensions et
          `/axion raycast` (A61, A63) ; le mod nommé sur un geste de node et sur le budget des rayons ; node caché par
          causes (CAP-39, A62) ; coût d'un écouteur de chocs, d'une source et d'un canal mesuré ; essais à deux
          processus (autre version d'addon refusée, `ENSEMBLE` chez le client au banc natif). Grille D7 d'ADR-190 et
          A.7 à jour ; CAP-11 garde ses services des jalons suivants.
    - [x] CAP-11 **tenue pour M5** (2026-12-11, amendements A64, A72 et A73) : audit « definition et API » (ADR-190,
          `AnimationControl.setWeight` et `toggle`), `/axion freeze <cible> off <cause>`, schéma de persistance complet,
          choix du rayon et sockets passés à douze mutations en jeu (ADR-191). Restent à leurs jalons : sièges et joints
          commandés, force sur un corps nommé (M5b) ; réparation refusable et `drives_joint` (M6) ; sons et lumières
          (M8, M9) ; poussée prédite (M12).
    - [x] **Contact fantôme à la jointure de deux tuiles du sol** (trouvé le 2026-12-11 par
          `adr187_UnChocEstDitSelonLImpulsionMinimale`, hors CAP-11). Une caisse qui tombe, une face sur la face commune
          de deux sections d'un sol plat, reçoit en plus du sol un contact de côté (sonde Rust : deux `set_world_tile`
          voisines, boîte à 0,1 mm de la jointure : normale horizontale, 62 N·s contre 3 684 au sol ; au milieu d'une
          tuile : aucun). Il n'apparaît que dans un ordre de pose des deux tuiles, et l'ordre des événements suit celui
          des colliders, donc l'arrivée des tronçons : le même monde donne deux résultats. À corriger dans C-38 /
          `ax-physics` (modèle fort : noyau déterministe), avec ce cas en test Rust. L'essai adr187 pose désormais sa
          caisse seule loin d'une face de section ; son assertion n'a pas changé.
          **Corrigé le 2026-12-11** (lot joint, ADR-202, R-645, A74, A75) : cause, la face commune de deux boîtes du
          monde que Rapier teste collider par collider ; un crochet de contact écarte les points posés sur une face cachée
          ou qui penchent vers elle, selon la seule géométrie des tuiles posées. Les événements ne lisent plus que les
          points vus par le solveur (une impulsion périmée y passait). Essais `t376_*` (trois axes, deux ordres, quatre
          tuiles dans les 24 ordres, deux matériaux, caisse et bille qui traversent), 22 mutants sur 22 tués, GameTest
          `adr202_UneCaisseSurLaJointureDeDeuxSectionsNeToucheQueLeSol`. Reste, en question à Killian : un corps posé sur
          plusieurs tuiles à la fois voit ses contacts réels résolus dans l'ordre de leurs paires (écart < 1 mm).
    - [x] CAP-34 : grilles d'ADR-183, 188 et 189 refaites le 2026-12-10 (lot cap34, ADR-201, A65 à A67) — coût d'un
          couplage mesuré (`docs/mesures/CAP-34-couplages-et-gestes-2026-12-10.md`), types fermés par décision, sauvegarde
          et révision (GameTests), état de prédiction (bloc 7), diagnostic (`/axion couplings`, `/axion freeze list`),
          exemple `gearbox` et son film (`local/films/cap34-reducteur-gearbox-2026-12-10.mp4`), mutations 20/20 et 15/15,
          client sans l'addon, assembly portée, cause de `setScale` : **faits**. La prédiction d'un conducteur à l'échelle :
          **corrigée le 2026-12-11** (lot regpred, précision d'ADR-189, A71) — le monde prédit n'avait jamais suivi la
          variante, aucune régression ; T-416 rejoué. Essai à deux processus d'un véhicule à couplage fait le 2026-12-11 (`prediction.py --couplage`) : les grilles n'ont plus d'axe en partie.
    - [x] CAP-34, restes de M5 : un couplage ne tient pas une pièce menée légère sous charge (frein ou ressort de
          joint, poids désaxé) — reproduit au natif, table à la précision d'ADR-188 du 2026-12-11 ; **corrigé le
          2026-12-11** (lot couplage, [ADR-203](../docs/decisions/ADR-203.md), A78, A79) : le couplage est une ligne du
          solveur de `rapier` (correctif P5), résolue en bloc avec ses deux joints ; tests `couplings_charge.rs`, coût
          mesuré (44 à 72,5 µs par couplage et par tick, `docs/mesures/ADR-203-couplage-dans-le-solveur-2026-12-11.md`), mutations (16 sur 16 au bloc, 9 sur 10 sur `couplings.rs`, le dernier équivalent). Q1 d'ADR-203 tranchée par Killian le 2026-12-12 (oui, A86).
    - [x] T-415 verdissait un véhicule endormi par son réveil, pas par la conduite : critère au déplacement horizontal,
          0,25 mm (A76, précision d'ADR-168 du 2026-12-11, réversible).
    - [x] CAP-53 : campagne de mesures serveur refaite avec des joueurs (2026-12-11, A80 ;
          `docs/mesures/CAP-53-serveur-joueurs-2026-12-11.md`, `mesure.py --clients 4`) : 20 TPS partout ; budget de
          simulation dépassé dès 32 véhicules à couplage avec un corps posé chacun, gouverneur à `SAFE` — non corrigé,
          question à Killian. A.7 : CAP-53 tenue pour M5.
    - [x] CAP-10 : confirmer la direction du regard d'un empty par un vrai export Blender — fait le 2026-12-11
          (Blender 5.3.1 sans fenêtre, six empties, écart nul ; ADR-170, 7e). La convention du guide est la bonne.
    - [x] CAP-36 **tenue pour M5** (2026-12-11, amendement A84, lot m5-guides) : guide « déclarer un véhicule à roues »,
          `ASSETS.md` (R-850), `API.md` et `INSTALLATION.md`, en français et en anglais ; la liste des types d'`API.md`
          est générée (`tools/docs/api_reference.py`, `--check` dans le job de documentation et `local_ci.py docs-site`).
          `TROUBLESHOOTING`, `ARCHITECTURE`, `BUILDING`, `BENCHMARKS`, `CONTRIBUTING` et `SECURITY` renvoyés à M13
          (option recommandée posée à Killian, réversible). Vérifié sans lancer le jeu : champs lus au code et au
          schéma, definition d'exemple du guide validée par le schéma 11, site construit en strict. Non vérifié en jeu :
          la definition du guide, les gestes de Blender, la montée à bord, le sens de rotation des roues.
    - [ ] Avant le prononcé : statuts d'A.7 à jour, bilan de la DoD de M5 pour Killian ; au prononcé, CAP-52 : la
          surface passe `@Stable` et `api-reference.txt` avance.
  10. Definition of Done de M5, prononcée par Killian (R-2394 : toutes ses capacités fermées).
- **Suite décidée par Killian, dans cet ordre** :
  - [x] Audit 4 : vision « développeur d'addon Java » (V3) → CAP-44 à CAP-52, axe Propriété ; onze questions
        tranchées par Killian (ADR-160 D10).
  - [x] Organisation du dépôt (ADR-161) : `.runs/`, `local/`, CDC dans `docs/spec`, guides dans `docs/guides`, README
        par dossier, index des ADR ; CI GitHub verte sur les quatre commits.
  - [x] ADR de l'API d'enregistrement du contenu et du retrait des datapacks (D9) : **ADR-162 accepté par Killian
        le 2026-11-10** (builder généré depuis le schéma, API découpée en paquets, `axion-server-overrides.toml`).
  - [ ] Son code, en six tranches (ADR-162) — **tranche 1 faite le 2026-11-11** (1a à 1e ci-dessous) ; les tranches 2 à 6
        (builder généré, handshake des addons et surcharges, rechargement en développement, publication, garde
        binaire) suivent la tranche 4 de C-33. La tranche 1 d'abord : fournisseur, phase d'enregistrement, registre,
        exemples par l'API publique, contenu de test et films migrés, écouteurs de datapack retirés, paquets de l'API.
        Tranche 1 découpée (2026-11-11), chaque étape commitée verte :
        - [x] 1a — API découpée en paquets (`api`, `api.assembly`, `api.content`, `api.event`, `api.damage`,
              `api.attachment`, `api.vehicle`) : déplacement mécanique, imports et services suivis.
        - [x] 1b — Événement et registre d'enregistrement : types de l'API, propriétaire, espace de noms = modId,
              doublons refusés en nommant les deux mods, `replace` explicite ; tests unitaires.
        - [x] 1c — Branchement : le serveur et le client lisent le contenu enregistré (plus de `ResourceManager`
              pour AXION) ; exemples par l'API publique, contenu de test, films et Charger enregistrés ; GameTests.
        - [x] 1d — Fournisseur d'`AxionApi` sur une surface ramenée au réel (ADR-162 D1).
        - [x] 1e — Textes du CDC (C-27, 23.3, R-171, R-1030, R-1640, 28.1, R-1783, R-1790, conflits 19 et 21),
              ADR-160 D5, guides ; amendement A8.
        Tranche 2 — le builder et la forme canonique (D4, CAP-47), découpée le 2026-11-11, chaque étape commitée verte :
        - [x] 2a — Forme canonique (RFC 8785 : clés triées, aucun espace, nombres au plus court décimal de leur valeur
              double, calculé par `BigDecimal` pour ne pas dépendre du JDK) ; l'empreinte d'une definition porte sur
              elle et non plus sur les octets du fichier. `CanonicalJsonTest`.
        - [x] 2b — Une definition construite en Java entre par l'API (2026-11-11) : `DefinitionDocument` (arbre de
              valeurs JSON, copié et figé, refus nommés par chemin), `ContentRegistrar.register(name, document)` et
              `replace(target, document)` ; le registre la range sous la clé de son fichier, avec sa forme canonique
              pour octets, et tout l'aval est celui d'un fichier. `DefinitionDocumentTest`.
        - [x] 2c — Le générateur (2026-11-11) : `gen_definition_builder` lit le dernier schéma publié et écrit
              `DefinitionBuilder` (42 classes imbriquées, javadoc complète sous `doclint:all`) ; `parite_builder` en CI.
              `DefinitionDocument` admet désormais le `null` de JSON (un mesh absent), que le schéma admet.
        - [x] 2d — Preuve (2026-11-11) : le buggy écrit avec le builder a la forme canonique, le schéma et l'empreinte
              de `buggy.json` (`DefinitionBuilderTest`) ; grille d'ADR-160 D7 dans ADR-162. Tranche 2 close.
        Tranche 3 — handshake des addons et surcharges d'administrateur : **ADR-165 accepté le 2026-11-11** (versions
        exactes, multiplicateurs de 0,1 à 10, clés `mass`, `engine_torque`, `brake_torque`) :
        - [x] 3a — Les addons exigés (2026-11-11) : protocole 7, liste des propriétaires de contenu dans le handshake,
              versions du client dans sa réponse, refus par le serveur avec un message traduit qui nomme chaque addon.
              Prouvé de bout en bout : vrai serveur dédié et vrai client (`runEssaiClientAddons`).
        - [x] 3b — `axion-server-overrides.toml` (2026-11-11) : multiplicateurs bornés et correspondances de blocs,
              appliqués au registre résolu avant ses lecteurs ; modèle écrit au premier démarrage ; journal et
              `/axion status`. `ServerOverridesTest` ; vérifié sur un vrai serveur dédié.
        - [x] 3c — Le CDC (2026-11-11) : 21.3, R-1640, A.3, amendement **A12** (A11 revient à ADR-164, oublié au
              registre) ; `docs/guides/NETWORKING.md` pour l'administrateur ; grille d'ADR-160 D7 dans ADR-165 ; note
              `D:\BDC` sur le refus d'un client pendant la connexion. Manque trouvé : les correspondances bloc → matériau
              ne voyagent pas, inscrit à la tranche 6 de C-33. Tranche 3 close.
        - [x] Tranche 4 — recharger en développement (2026-11-11, CAP-50) : `/axion dev reload` sous
              `content.dev_reload` (amendement A13) ; fournisseurs gardés et rappelés (`ContentProviders`), familles
              remises au runtime par le code du rechargement des données, registre renvoyé, modèles du client en solo.
              `ContentProvidersTest`, `DevReloadTest`, `RechargementDevGameTests`, essai en solo
              (`runEssaiRechargementDev`, capture). Grille d'ADR-160 D7 dans ADR-162.
        Tranche 5 — publication, témoin, guide (CAP-48, CAP-49) ; décisions de Killian du 2026-11-11 : Maven à lui
        (`maven.eriniumlab.com`), site sur GitHub Pages à `axionenginedocs.eriniumlab.com`, parcours débutant tutoyé,
        français et anglais, violet et cyan :
        - [x] Le site (2026-11-11) : MkDocs Material bilingue, publié par `.github/workflows/docs.yml`, HTTPS forcé ;
              tableaux à la largeur du contenu ; liens vers le dépôt réécrits vers GitHub ; `local_ci.py docs-site`.
        - [x] L'addon témoin (2026-11-11) : `java/addon-temoin`, compilé contre `axion-api` seul ;
              `AddonTemoinGameTests` (78 GameTests verts).
        - [x] Le parcours débutant (2026-11-11) : quatre pages et un glossaire à infobulles, en deux langues ; extraits
              tirés du témoin.
        - [x] Guides existants traduits en anglais (2026-11-12) : `PHYSICS`, `RENDERING`, `MATERIALS`, `NETWORKING`
              en `.en.md` à côté du français ; `CONFIGURATION.en.md` généré comme la page française, depuis la
              description anglaise que chaque option du registre porte par `.en(...)`. Précisions dans ADR-101.
        - [x] Publication (2026-11-12) : Reposilite sur le mini PC (`maven.eriniumlab.com`), `axion-api`, le JAR
              complet d'AXION et le modèle d'addon publiés en `-SNAPSHOT` par la CI ; lien de téléchargement dans le
              guide. 21,5 Mo par publication.
        - [x] Anciennes copies (2026-11-12) : Reposilite n'en garde que la dernière (« Preserved snapshots » faux par
              défaut) ; le script de nettoyage, écrit sur une affirmation fausse, est retiré (décision de Killian).
        - [x] ADR-166 (accepté le 2026-11-12, tout comme proposé) et son code : version d'API exigée dans le
              `mods.toml` (avertissement Forge, contenu non chargé), `AxionApi.content()`, kit de GameTest
              (`dev.axion.api.testing`), validateur hors jeu (`checkAxionContent`, sur `./gradlew build`) ; CDC
              amendement A14 ; pages « Tester ton addon » et « Versions ». CAP-48 et CAP-49 tenues ; CAP-42 tenue
              pour sa part de validation.
        - [x] CAP-42, seconde part (2026-11-12) : `/axion defs list | info` (C-71, déjà au CDC) — compte, refus
              d'abord, definitions par mod ; détail ou cause du refus ; complétion des refusées. `DefinitionsReportTest`
              (3), `DefinitionsCommandGameTests` dans les 82 GameTests ; section « En jeu » du guide « Tester ton
              addon ». CAP-42 tenue.
  - [x] Tranche 4 de C-33 (2026-11-11) : **ADR-163 accepté le 2026-11-11** (8 commandes G H J K Y U B N, Blender à la 4c,
        variables par assembly). Trois sous-tranches, un film à chacune :
        - [x] 4a (2026-11-11) — état du véhicule répliqué et lu par les pistes (ABI 21, protocole 6, descripteur 5,
              `HIGH`, sources `vehicle.*`, `engine.*`, `transmission.*`, `seat.*`, `time.seconds`, `world.*`, A.4 V1.1
              par l'amendement A9) ; volant du buggy et de la Charger. CI locale verte, banc vert sur les trois
              backends, T-365 (angle × rayon / distance de 0,986 à 1,002), film jugé. Précisions dans ADR-163.
              À la 4c : le découpage Blender de la Charger garde l'orientation du nœud `volant` (axe `y` = colonne).
        - [x] 4b (2026-11-11) — variables (`persist`, `replicate`, `write`, bornes), commandes génériques et `bindings`,
              `set_variable`, `Assembly.variables()`, `/axion variables`. Plan (2026-11-11) :
              - [x] 4b-1 format (2026-11-11) : schéma de definition 3 (`variables`, `seats[].bindings`, interaction `variable`
                    et `value`, `var.<n>` et `set_variable` résolus contre les variables déclarées), lecture,
                    vérifications (droit d'écriture du siège, valeurs dans les bornes et du bon type, `cycle` à
                    deux valeurs au moins, une commande par siège), schéma publié `definition-3.json`.
              - [x] 4b-2 serveur (2026-11-11) : magasin de variables (logique pure), modes sur la séquence des entrées
                    (`toggle`, `cycle` au front montant, `hold`, `press` un tick ; relâché au silence et à la
                    descente), interaction `set_variable`, sauvegarde (`axion:v` 4, `axion:vars`, migration 3 → 4,
                    document publié), `Assembly.variables()`, `/axion variables`.
              - [x] 4b-3 réseau et client (2026-11-11) : `FLAG_VARIABLES` (512) filtré par destinataire (`replicate`), état du
                    client, `var.<n>` lu par les pistes.
              - [x] 4b-4 touches (2026-11-11) : huit commandes déclarées à Forge (G H J K Y U B N), état tenu dans
                    `VehicleInput.flags`, libellés au siège ; exemple au buggy, guide, film. Le guide créateur des
                    variables et des commandes rejoint `API.md`, guide d'addon de la tranche 5 d'ADR-162.
        - [x] 4c (2026-11-11) — canaux `visibility`, `emissive`, `color` ; `period`, `smoothing`, `gate` ; rendu par nœud dans les
              deux backends ; Charger découpée dans Blender ; film du gyrophare. Plan (2026-11-11) :
              - [x] 4c-1 pistes (2026-11-11) : canaux d'apparence évalués (`visibility` : toutes au-dessus de 0,5 ; `emissive` et
                    `color` : produit des pistes), `period`, `smoothing` (état par assembly), `gate` (fermée, la piste
                    vaut 0 : pose au repos, nœud caché ou éteint) ; champs au schéma 3.
              - [x] 4c-2 rendu (2026-11-11, en Java, sans montée d'ABI) : l'apparence de chaque nœud piloté jusqu'aux dessins, dans les deux backends ; un nœud
                    que rien ne pilote ne coûte rien de plus ; banc : un nœud caché, éteint, allumé, teinté.
              - [x] 4c-3 contenu (2026-11-11) :
                    - [x] Charger (2026-11-11, contenu local, hors dépôt) : gyrophare en deux lampes, feux de calandre,
                          phares, feux stop, aiguilles du compte-tours et du compteur (pivot au centre du cadran, axe
                          = normale du cadran, aiguille entière : lame, corps, contrepoids), écrans du combiné et
                          central séparés ; textures d'origine rétablies (réduites à l'import du 2026-11-09). Film
                          jugé : gyrophare et calandre alternent rouge et bleu après G, éteints au second G ; aiguilles
                          à 5 800 tr/min et 30 mph, comme le bandeau ; aucun dépassement du budget GPU au journal.
                    - [x] les phares du buggy d'exemple pilotés par `world.time` (2026-11-11) : nœud `phares`, allumés de
                          18 h 30 à 6 h ; `exemples_r-1790.blend` remis en accord avec le GLB (retourné de 180° en
                          tranche 3 d'ADR-159) ; test JUnit à minuit, 20 h, 9 h et midi ; `ax-cli` les voit devant.
  - [x] Filtrage anisotrope (ADR-164, 2026-11-11, demande de Killian sur le flou des textures) : `render.anisotropy`,
        1 à 16, 16 par défaut, borné par le GPU, posé au téléversement de chaque texture d'AXION (deux backends et
        shaderpack) ; R-570 amendé, ANNEXE A.3. JUnit, CI locale verte, banc « ADR-164 » sur les trois backends.
  - Écrans dans le monde, interactifs sans GUI, zoom à la touche C : **CAP-54, M9** (Killian, 2026-11-11 :
    « n'accélérons pas les choses »). Démonstration prévue sur le combiné et l'écran central de la Charger.
  - Anticrénelage des modèles AXION, en option du client : **CAP-55, M9** (Killian, 2026-11-11).

Exigence de Killian (2026-11-10) : « notre moteur et API doit leur permettre de tout faire », « aucune
impossibilité », de l'extérieur à l'intérieur. Audit en lecture du CDC, du schéma, des ADR et du code, chaque
point avec sa preuve ; classés par ce qu'ils bloquent pour un créateur. Aucun n'a encore de jalon.

1. [ ] **Entrées personnalisées → état** : `VehicleInput.flags` sans drapeau défini, contrôles de siège en liste fermée
       de 6, `set_variable`/`emit_event` sans système de variables ni bus d'événements de contenu (ADR-158). Bloque
       phares, klaxon, clignotants, sirène, contact, essuie-glaces, grues pilotées.
2. [ ] **Son** : aucun sous-système (moteur au régime, contacts par matériau, sons continus, 3D, Doppler) ; seuls
       `sound_group` (DM-07) et une phrase de R-1041.
3. [ ] **API d'addons utilisable** : `AxionApi.get()` lève, pas d'EventBus, 18 événements sans accesseurs (ADR-137).
4. [ ] **Lumière qui éclaire le décor** (rôle `light` et drapeau `LIGHT` sans règle) ; canaux procéduraux de
       visibilité, d'intensité émissive et de couleur (`ProceduralTracks` : rotation et translation seulement) ;
       `set_material_param` sans source.
5. [ ] **Particules d'effet** (échappement, poussière, étincelles, fumée ; C-36 ne fait que tissus et cordes) et
       **traces de pneus au sol** (décalques en espace objet seulement).
6. [ ] **Caméra de véhicule** (suivi, cockpit) et **tableau de bord à l'écran** (C-73 n'est qu'un overlay de diagnostic).
7. [ ] **Boucle de jeu** : item et onglet créatif, artisanat, inventaire (`open_container` sans spécification),
       propriété et clés, livrées et variantes (`TINTABLE` sans champ), pièces modulaires, permissions par joueur.
8. [ ] **Propulsion hors roues** (poussée, gouvernes, rotor : bateaux, avions, hélicoptères), **rails**, **équilibre
       des motos**.
9. [ ] **Énergie** (carburant, batterie, panne) et **démarrage du moteur** (`engine.running` sans producteur).
10. [ ] **Logique sans Java** (conditions, redstone, KubeJS/CraftTweaker) : contraire à R-581, à arbitrer.
11. [ ] **Destruction et environnement** : casse de blocs annoncée sans champ ni règle (10.8), feu et explosion émis
        par le contenu, ragdolls, usure des pneus dans le temps, météo sans effet sur l'adhérence.
12. [ ] **Rendu de détail** : matériaux animés (texture qui défile, écrans, texte), vrais miroirs.
13. [ ] **Occupants et objets portés** : pose et échelle des passagers, équipement sur un joueur, armes et outils
        physiques, multiblocs, créatures avec IA.
14. [ ] **Documentation créateur** : aucun des 17 fichiers exigés n'existe (déjà en dette, M12).

Incohérences relevées : `pathfinding_blocker` (R-1930) absent du schéma de definition ; le CDC nomme
`deformation_extras` (14.8), le schéma `deformation.extras`.

**Second audit (2026-11-10)**, dans l'autre sens : les promesses du CDC sans chemin, et ce qu'offrent DynamX,
Immersive Vehicles (MTS), Valkyrien Skies 2 et Create (pages publiques lues, URL au rapport). Nouveaux manques,
classés de même :

15. [ ] **Joueurs et entités face aux assemblies** : pas de plateforme ni de plateau qui porte un joueur debout
        (10.2 promet des plateformes cinématiques, 10.8 interdit de modifier le mouvement d'un joueur non assis ;
        `AxionEntity` ne redéfinit pas `canBeCollidedWith`) ; le proxy du joueur a une masse infinie.
16. [ ] **Attaches non déclarables, pas d'ancrage au monde** (C-48, R-941, DM-17) : `sockets` n'est qu'une liste de
        noms, sans type accepté, force, transfert ni seuil ; `AttachmentDesc` relie toujours deux assemblies.
        Urgent : C-48 est dans M5.
17. [ ] **Variable → paramètre physique** (MTS `variableModifiers`) et contradiction à trancher : R-1083
        (`torque_scale`) et R-1171 (`engine_power`) contre la liste fermée de R-1170 et R-1171 lui-même.
18. [ ] **Animations** : poids pilotables, masque d'os, fondu, grammaire de `trigger`, cycles et lissage dans le
        temps (la courbe `map` est tenue à ses bouts : `time.seconds` ne peut pas clignoter).
19. [ ] **Blocs et items** : la `VoxelShape` « obligatoire » (R-721) n'a aucun champ ; pas d'identité de bloc par
        contenu (un seul bloc-entité `axion:model`, R-720 ; les registres de Forge sont figés avant les datapacks).
20. [ ] **Paramètres des interactions** : `attach`, `detach`, `repair`, `emit_event`, `set_variable`,
        `open_container` sans aucun paramètre au schéma.
21. [ ] **Capteurs** (`SENSOR`, DM-06, 10.7) : aucun extras ni champ ne pose le drapeau.
22. [x] ~~Construction en jeu à partir de blocs~~ : **hors périmètre**, décision de Killian du 2026-11-10 (« on
        importe des modèles 3d ») ; ADR-160 D2. Un audit futur ne le repropose pas.
23. [ ] **Flottabilité** : 8 coins de l'AABB seulement, pas de point de flottaison déclarable, `gravity_scale`
        (DM-08) absent du schéma, une seule densité de fluide (lave comprise).
24. [ ] **Chunks non chargés** traités comme solides et jamais chargés (véhicules rapides, convois) ; passage
        d'une dimension à l'autre sans règle ni test (R-023).
25. [ ] **Effecteurs sur le monde** (labour, forage) et **capabilities Forge** (items, fluides) pour l'automatisation.
26. [ ] **Pilotage autonome** et trajets.
27. [ ] **Rechargement à chaud** des assemblies déjà au monde (elles gardent leur definition compilée, ADR-156).
28. [ ] **Débris** : ramassage, `consume_debris`, mode `dangling` sans champ (15.4, 16.4, R-1331).
29. [ ] **Joints engrenage et crémaillère**, commandes d'administration (téléporter, échelle, renommer, figer),
        masse variable, échelle par definition.
30. [ ] **Interfaces de l'API** nommées sans contrat dans le CDC (23.2 : `PhysicsService`, `EventBus`,
        `VehicleControl`…) ; addon Blender borné à 3.6 et 4.x (R-920) alors que Killian a la 5.2.

Précision : les dégâts aux entités vanilla existent (R-614, ADR-123), mais en deux booléens globaux, sans réglage
par definition ni par part.

**Troisième audit (2026-11-10)**, par scénarios de créateur suivis couche par couche (atelier d'améliorations,
voiture de police, dépanneuse, garage, course à huit, bateau et hydravion, turbo d'un addon, serveur de 200
véhicules, créateur qui itère, monde d'une version antérieure). Inscrit à l'ADR-160 : CAP-37 à CAP-43 (ensemble
attaché et périmètre de la prédiction, contenu qui évolue sous des assemblies sauvegardées, causes composées sur
une même valeur, addons d'un seul côté, emporter une assembly avec son état, valider sans lancer le jeu, sources
du monde), précisions de CAP-01 à 04, 07, 11, 18 et 27, six axes de plus à la grille D7, et la question Q7.
**Règle** : chaque jalon s'ouvre par un audit par scénarios (ADR-160 D3).

---

## Demandes de Killian du 2026-11-18 — inscrites au CDC par ADR-172 (accepté, amendement A22)

- **Gaz progressif, au choix du moddeur** : une entrée qui s'accumule — Z monte la manette, S la descend, elle reste
  où on la laisse — à côté de l'entrée tout-ou-rien d'une voiture (Z avance, S freine). Pour avion, hélicoptère
  (collectif), bateau, vaisseau ; déclarable par entrée dans la definition, et par l'API. Lien : CAP-17 (M5b).
- **Un jalon spatial**, M13 (A22) : vol à 6 degrés de liberté
  (glisser latéralement, propulseurs de manœuvre), gravité nulle par zone, étagement d'une fusée, amarrage d'un
  vaisseau à un autre, très grands vaisseaux avec intérieur, transitions sol / atmosphère / espace. Vaisseaux type
  Star Wars, Star Citizen, No Man's Sky ; fusées.
- **Les autres véhicules, demandés aussi** (à vérifier contre le CDC, puis à inscrire) : chenilles (tanks, engins de
  chantier), sous-marins (flottabilité variable, plongée), dirigeables et montgolfières (portance de flottaison dans
  l'air), robots marcheurs (pattes animées qui portent le corps).
- **Un jalon d'optimisation client et serveur**, M12 (A22) : TPS, FPS, RAM ; ce qu'on peut accélérer, changer de manière, pour
  apporter un plus des deux côtés. Comprend de relever le plafond de 64 corps par assembly (R-190), contraignant pour
  les grands vaisseaux, avec mesures avant/après (aucun chiffre inventé).
  · Poussée prédite (CAP-11, renvoyée en M12 le 2026-12-09) : un véhicule prédit qui pousse une assembly proxy bute
    sur elle jusqu'à la correction — vu à l'essai `--recharge` du 2026-12-09, 0,30 m d'écart (précision d'ADR-175).
  · Piste relevée le 2026-12-09 (précision d'ADR-180) : une couche de matériau qu'aucune face libre ne rend
    atteignable (la roche-mère d'un monde plat) coûte un collider de plus par tuile, environ 0,1 ms par tick.

## M5b — Véhicules hors roues (audit d'ouverture le 2026-12-12)

Relevé du 2026-12-17 sur `origin/master` (`b2b3f376`), d'après les ADR, le CHANGELOG et `git log`, sans rien rejouer :
les commits cités sont ceux de `master`.

- [x] **Audit 8, avant tout code** (ADR-160, « Audit 8 » ; A87) : vision V6 (base de sauvetage en mer), V1 à V5
      rejouées. Lecture du code seule. CAP-79 à CAP-83 inscrites, précisions de CAP-17, 18, 19, 35 et 61.
- [x] **Séquencement** décidé par Killian le 2026-12-12 (ADR-160, « M5b — séquencement décidé » ; A88) : un seul jalon,
      CAP-79 à CAP-83 confirmées en M5b, chargement de la trajectoire (CAP-35) avancé. Un ADR de frontière par chantier,
      accepté avant son code :
  - [ ] 0. objet et onglet créatif des véhicules (CAP-111, amendement A98) : après la tranche 3 d'ADR-204, avant le reste
    · codé (`94042d73`, plafond `1ff57792`) ; ADR-206 accepté le 2026-12-24 (00703169, choix recommandés)
    · [ADR-206](../docs/decisions/ADR-206.md) « proposé » (amendement A104), codé le 2026-12-13 : objet `axion:vehicle`,
      onglet, schéma 13 (`item`), `AxionApi.vehicleItem` ; vérifié (unitaires, GameTests, film client en solo), à ratifier par Killian ; questions dans `local/`. Non essayé : client d'un serveur dédié.
      Constaté en route et corrigé le 2026-12-13 (A105, R-2132, T-409) : `limits.max_assemblies_per_dimension` vaut
      pour `/axion spawn`, l'API et l'objet (`forge/AssemblyCeiling`). Reste ouvert, à la décision de Killian : `/summon`
      de Minecraft n'est pas borné (le borner demande une cible Mixin).
  - [x] 1. le véhicule sans roues (CAP-17 socle, CAP-79, CAP-11 corps nommé)
    · les cinq tranches sont faites (`39904ced`, `50e33e28`, `bc317374`, `97a703ad`, `9d521605`, flèches de l'overlay
      `90760423`) ; les lignes ouvertes ci-dessous restent dues
    · [ADR-204](../docs/decisions/ADR-204.md) **accepté** le 2026-12-12 (Q1 à Q4 comme recommandé, A89) : `kind`
      fait le véhicule au schéma 12, blocs non exécutés refusés et nommés, propulseurs, sources `body.*` et `joint.*`,
      forces d'un contrôleur sur un corps nommé ; T-335 à T-339.
    - [x] tranche 1 : schéma 12, `kind`, refus et avertissements de D1, `DefinitionBuilder` (rien de visible : pas de
      film). Un véhicule sans roue reste refusé à `$.kind` au schéma 12 jusqu'à la tranche 2, qui ajoute aussi
      `propulsion` au schéma 12. 1 761 tests du mod et `local_ci` (lint-no-fiction, docs-site, api-compat) verts ;
      38 mutants tués sur 38 ; aucun GameTest rejoué en local pour la tranche (la CI les passe).
    - [x] tranche 2 : natif sans roue, propulseurs, conduite, prédiction, sauvegarde, la luge (A90) : `DEFN` 8, ABI 52,
      `SIM_OUT` 12, bloc d'état 8, AXION-24, NBT 7 ; `axion:example/jet_sled` (T-636) ; T-335, T-327 à 0 roue.
      · laissé (précision de la tranche 2) : un moteur électrique couplé aux propulseurs
        (`electric_motors[].coupling.thrusters`, D2) — refusé sans roue ; vient avec l'hélice du chantier 6 (CAP-18).
      · T-415, T-416, T-417 sur la luge : la campagne de prédiction (tranche 5).
    - [x] tranche 3 : sources `body.*` et `joint.*`, `BodyView`, réplication, `/axion sources` (A103) : `SIM_OUT` 13,
      ABI 53, AXION-25 ; T-337 au banc Java et natif. Voir la précision de la tranche 3 d'ADR-204.
    - [x] tranche 4 : corps nommé (API, contrôleurs, `SET_BODY_FORCES`, overlay `forces`) (A106) : ABI 54, R-1099 ;
      T-338 et T-339 au banc natif, au banc Java et en GameTest (le bras `axion:test/bras_tenu` tenu par
      `axion:test/maintien`, poussé par une impulsion de l'API, revient) ; overlay au banc de rendu (« ADR-204 D10 »).
      Choix appliqués à ratifier : `local/questions-pour-killian.md` (2026-12-13, corps nommé).
      · laissé à la tranche 5 : la prédiction d'une force de contrôleur chez un vrai client distant (campagne) ; le
        coût de la trame des sources, mesuré au calme.
      · [x] défaut relevé (2026-12-13) : un joueur debout sur un corps autre que le corps racine (le bras) ne l'abaissait
        pas (7·10⁻⁴ rad). Corrigé le jour même (précision d'ADR-178, A107, R-717) : la place retenue flottait au-dessus du
        corps et le proxy était une capsule ; place posée sur le corps à la pose du tick, proxy en boîte. Essai « poussé par
        un joueur » rétabli ; le châssis du véhicule de test s'enfonce aussi de son poids entier (1,42 cm au lieu de 1,18).
      · [x] défaut relevé (2026-12-13) : sous le joueur simulé, le bras d'essai oscillait entre 0 et −0,38 rad sans se
        poser. Corrigé le jour même (seconde précision d'ADR-178, A108, R-717) : le proxy allait à la vitesse des pieds du
        joueur au lieu du coin où sa boîte s'appuie (amortissement négatif plus fort que le régulateur) ; reproduit puis
        corrigé au natif (`bras_porte.rs`), GameTest rouge avant et vert après (le bras se pose), vrai client au banc de
        rendu (« ADR-178 D6 (bras) »). Laissé : le point de contact exact quand une arête du corps touche le dessous plat de
        la boîte (changerait l'ABI ; Q4 dans `local/questions-pour-killian.md`).
    - [x] tranche 5 (2026-12-13, A109) : grille D7 fermée axe par axe (« Grille relevée » d'ADR-204), mutations, coûts,
      T-327, T-415, T-416, T-417 sur l'engin sans roue ; prédiction d'une force de contrôleur chez un client distant ;
      corrigés au passage : libellés de jauge non traduits, réglage de poussée perdu au renommage d'un propulseur,
      référence instable de l'essai du joueur sur le bras, et (vu au film) la poussée d'un propulseur que l'overlay
      `forces` ne traçait chez aucun client. Choix appliqués à ratifier : `local/questions-pour-killian.md`.
      · [ ] non mesurés : les octets réseau des lectures de D5, le coût des sources chez le client qui prédit
      · [ ] à surveiller : FORCES (`prediction.py --luge --forces`) vert à p90 0,049 m/s pour 0,05 admis, une passe
      · [ ] T-950 à T-953 (portes) : n'existent pas avant M6, à jouer alors pour `joint.*`
      · [x] film de fin de chantier (`local/films/engins-sans-roue-2026-12-13.mp4`) retourné après la correction de
        l'overlay : critère des flèches vert (2 poussées en vol), flèches vues sur des images extraites
  - [x] 2. origine flottante (CAP-82) ; échelle des distances (CAP-113, A102)
    · les cinq tranches sont faites (`1f2c0bd1`, `055c4136`, `7f13de38`, `8619a29b` à `a177304e`, clôture `19ba4820`)
    · [ADR-207](../docs/decisions/ADR-207.md) **accepté** le 2026-12-13 sur l'accord général de Killian (options
      recommandées de Q1 à Q3, A110) : des grappes par dimension, chacune son origine rebasée au-delà de 1 024 blocs
      (R-610, R-462) ; `PhysicsEvent.point` en `f64` ; l'échelle des distances ne vaut que loin de tout (R-102).
    - [x] tranche 1 (2026-12-13, A110) : rebasage d'un monde (correctif P6 de `rapier`, inventaire `world/rebase.rs`),
      naissance d'un monde vide sur son premier contenu lointain, règle au serveur, point des événements au monde en
      `f64` (contacts et ruptures de joint), ABI 55, `SIM_OUT` 14. Preuves (a) à (d) : `tests/rebase.rs` et voisins,
      `NativeBridgeTest`. Voir la précision de la tranche 1 d'ADR-207.
    - [x] tranche 2, les grappes (2026-12-15) : natif (`world/transfer.rs`, gestion des grappes, tuiles et fluides par
      grappe, téléportation lointaine, métriques, compteur de naissances par dimension), 19 essais `tests/grappes.rs`, 4 de
      `transfer.rs`, 3 GameTests (`GrappesGameTests`, 272 au total), 51 mutations toutes tuées, 1 776 essais verts, clippy
      propre ; preuve et précisions dans ADR-207. Les noms de lots de GameTests sont une position (ordre de hachage).
      · non essayé en jeu : un joueur à 10⁶ blocs (GameTest de la tranche 2) ; `Contact.point()` lu dans un mod
      · [ ] à examiner (relevé en essai natif le 2026-12-13, sans rebasage, cause non établie) : un bloc lâché d'un ou
        deux blocs dans l'eau finit parfois loin de son équilibre de flottaison (64,9 pour ~64,5 ; 66,3 au-dessus d'une
        eau qui s'arrête à 65 ; 62,6 sous la surface) — piste supposée : il s'endort au rebroussement d'un rebond
        (ADR-213 a depuis réécrit la poussée, `ba5af276` et `2d53a347` ; cette scène n'a pas été rejouée)
    - [x] tranche 2 : les grappes (formation, fusion, séparation, migration, tuiles, requêtes, plafonds, téléportation)
    - [x] tranche 3 (2026-12-16) : le monde prédit se rebase, jamais pendant un rejeu : rebasage ouvert au rôle
      `ClientPredicted`, drapeau `REPLAY` de `SET_VEHICLE_INPUT` posé par `Prediction` (`World.step` à trois arguments),
      3 essais natifs `tests/prediction_rebase.rs`, 7 mutations natives tuées, `--loin` à `prediction.py` (T-415 et T-416
      réussis à l'origine et à 1 000 000 de blocs : 129/17 et 128/22 corrections égales/rejouées) ; preuve et écart dans
      ADR-207. Pas de film (invisible à l'œil). `prediction.py` pose son `server.properties`.
      · [x] joué en tranche 5 (`19ba4820`, `prediction.py --longue 1800`) : 1 688 blocs, prédiction encore ouverte à
        l'arrivée
    - [x] tranche 4 : l'échelle des distances (faite 2026-12-16), par pièces, un commit chacune :
      · [x] 4a natif (faite 2026-12-16 : 9 essais, 12 mutations tuées, ABI 56, `SIM_OUT` 15, opcode 37) : `DistanceScale` (bornes), réglage par dimension, `s_eff` (fondu log lisse selon la distance au plus
        proche collider qui n'est pas à l'ensemble), recul horizontal de l'ensemble attaché après le pas, `s_eff` dans
        la réserve de `BodyEnvironment` (`SIM_OUT` 15), opcode `SET_DISTANCE_SCALE` (ABI 56) ; essais `tests/echelle.rs` + mutations
      · [x] 4b Java (faite 2026-12-16 : 16 essais Java, 16 mutations tuées) : API `DistanceScale`, `DistanceScaleSetting`, `PhysicsService.distanceScale/setDistanceScale`, `Assembly.distanceScale()` ; fichier du serveur `[dimensions]`, contenu de mod `axion/dimensions/*.json` (`ContentKind.DIMENSION`), table `DistanceScaleTable` (priorité serveur > API > contenu, envoi des seuls changements). Câblage Forge sans GameTest : en 4d
      · [x] 4c réseau (faite 2026-12-16, protocole 26, descripteur 20) : `S2C_DimensionScale` (genre 12), `s_eff` en fin de snapshot (code log. 2 octets), monde prédit réglé (`ClientDistanceScale`), interpolation à la vitesse de chemin. GameTest du câblage Forge et banc de prédiction : 4d / tranche 5
      · [x] 4d-1 diagnostic des grappes (faite 2026-12-16, ABI 57) : `axion_sim_clusters` (grappes et assemblies d'une dimension), `/axion dimension [<dimension>]`, `/axion info <cible>` ; 11 mutations tuées
      · [x] 4d-2 overlay `clusters` (faite 2026-12-16, Java seul, rang 39 du §31.4) : zone de rebasage, étendue et axes de chaque grappe, relus toutes les 10 ticks ; 8 mutations tuées ; tracé en jeu vu en tranche 5 (CI : clusters 1 ; piste longue : 1 tracé)
      · [x] 4d-3 GameTests du câblage Forge (faite 2026-12-16 : 3 essais, 274 sur 275 à la première passe du mini PC, voir l'ADR) ; fait en tranche 5 : serveur dédié, A.7 et D7, piste de plus de 1 024 blocs (pas de film : l'échelle 10 ne se voit pas sur la piste) ; à regarder : `adr183_leConducteurSuitSonVehiculeAuLoin` rouge 2 fois sur 2 au mini PC, vert à la CI (instruit et corrigé le 2026-12-26, A379)
    - [x] tranche 5 : clôture (faite 2026-12-16) : coûts mesurés (`charge_origine`), bord du monde au bit près, serveur dédié lisant le vrai fichier de surcharges, deux joueurs à 100 000 blocs (2 grappes), client prédit sur 1 688 blocs, remorque à 10⁶ blocs, overlay `clusters` tracé ; grille D7 corrigée (messages `/axion` non traduisibles)
      · [ ] hors d'ADR-207, rencontrés à la clôture, non instruits : (1) ~~arrêt net sur une frontière de chunk à 59 blocs~~ **corrigé le 2026-12-17** (tuile posée faute de chunk jamais rebâtie, ADR-125) ; (2) le véhicule prédit tombe pendant 50 ticks au départ de cette piste (11 corrections de téléportation) — non reproduit le 2026-12-17 (un lancement, T-415/T-416 verts), cause non isolée ; (3) le verdict `PASSAGER` est rouge (1,7 à 4,0 m/s au pire pour 1,5), aussi sur la base `bb356412` d'avant ADR-207 (2,1 et 2,2) : ADR-178 mesurait 0,95 le 2026-11-18, à bissecter
      · CI de 19ba4820 : `adr207_unVehiculeQuiRouleVersLAutreFusionneAvantLeChoc` rouge 2 fois (la lancée s'arrête à 102,6 puis 100,9 blocs de la garée, sans choc), vert à la 3e tentative du même job ; `a177304e` vert 2 fois. Le commit ne change aucun code de production (EssaiPrediction ne s'active que sous AXION_ESSAI_PREDICTION=1) : essai instable, cause non isolée, ni imputé ni exonéré. Piste non vérifiée : même famille que l'arrêt sur frontière de chunk (la lancée s'arrête à ~100 blocs). Reproduit au mini PC le 2026-12-17 (274/275, lancée arrêtée à 100,876 blocs, comme à la 2e tentative de CI : 100,875), et **pas expliqué par la tuile sans chunk** (rouge avec son correctif) ; `adr183_leConducteurSuitSonVehiculeAuLoin` vert à cette passe
      · instruit le 2026-12-17, cause toujours non établie : **dégradation FM-21 écartée** (dans les deux journaux rouges, l'essai
        échoue avant tout changement de palier, ou sans aucun) ; déterministe au calme (8 copies au mini PC, 282/282, mêmes
        trajectoires au millième) ; vert sur le PC fixe (275/275). Le serveur de GameTests ne cadence pas ses ticks : l'échec
        tient 3600 ticks en 13 à 16 s. Le message d'échec dit désormais où la lancée s'est arrêtée, depuis quel tick, si elle
        dort, le palier et le nombre de grappes : **lire ce message au prochain rouge** avant toute autre instrumentation.
      · [x] cause établie ensuite, le 2026-12-17 (`980a3f65`, leçon du même jour) : un cheval né à la génération des chunks,
        mur de masse infinie pour la physique, faisait pivoter la lancée ; l'essai libère désormais la voie devant lui
      · [x] **échelle propre à une assembly** (CAP-117, A181, demande acceptée par Killian le 2026-12-17, ajoutée à
        M5b) — faite le 2026-12-17 : `Assembly.setDistanceScale(scale, cause)`, `clearDistanceScale`, `ownDistanceScale`,
        `distanceScaleCauses` ; remplace l'échelle de la dimension (1 exempte), plus petite des causes et des membres d'un
        ensemble ; opcode 72, ABI 65, `axion:dscale`, protocole 35 (données d'entité), relief des dimensions où une
        assembly a la sienne. Précision d'ADR-207 du 2026-12-17 ; numéros à renuméroter à la fusion.
  - [x] 3. entrées de pilotage (CAP-60, CAP-81, axes de CAP-17) — clos le 2026-12-17
    · [ADR-208](../docs/decisions/ADR-208.md) **accepté** le 2026-12-17 sur l'accord général (Q1 à Q4 recommandées) ;
      cinq tranches : (1) schéma 14 et axes au serveur, (2) pitch/roll/yaw et 16 commandes (ABI, protocole), (3) client et
      prédiction, (4) regard et souris, (5) clôture
    · **tranche 1 faite** le 2026-12-17 (schéma 14, R-719, A111 ; JUnit verts et 276 GameTests au PC fixe). Reste dû : la
      prédiction (tranche 3) et l'annonce des touches d'un axe à la montée — faits en tranche 3
    · **tranche 2 faite** le 2026-12-17 (ABI 58, AXION-27, bloc d'état 9, descripteur 21, A112, R-1116)
    · **tranche 3 faite** le 2026-12-17 (A113, T-449 ; 276 GameTests ; essai à client distant `prediction.py --levier` à
      100 ms par sens : réussi, aucune correction). Choix à ratifier : nez en haut, droite vers le bas, lacet à droite ;
      pavé numérique 2/8, 4/6, 7/9
    · **tranche 4 faite** le 2026-12-17 (regard et souris, AXION-28, sans Mixin, A114)
    · **tranche 5 faite** le 2026-12-17 (grille D7, `axes[].label`, propulseur lisant un regard, exemple
      `axion:example/control_post`, guides, film ; A115, T-637)
    · [x] ADR-223 (A360, A362, T-1180 à T-1188) : compensation `trim`, manette et manche du joueur lus par le client
      (`[input]`) ; **reste, repoussé à M14 (Release 1.0) ou jusqu'à ce que quelqu'un le demande (Killian, 2026-12-29)** : la lecture d'un vrai périphérique par GLFW (`AnalogDevice`) n'a jamais été essayée sur du matériel ; la conversion des axes est testée avec des valeurs simulées (T-1180 à T-1188). Non bloquant pour M5b ; à reprendre quand un joueur a une manette ou un manche. Idée à part, non ouverte comme capacité : un écran de configuration du périphérique dans le jeu (affecter un axe en le bougeant, calibrer, aperçu des valeurs) à la place du fichier `[input]` d'`axion-client.toml`
    · [x] vu pendant ADR-223 : dix avions roulant ensemble à 55 m/s, quatre secoués au sol (une roue à −0,15 m, un renversé) ;
      jamais seul (15 vols). **Expliqué et corrigé le 2026-12-30** (ADR-197, précision du jour) : huit tuiles par tick pour tous
      les corps, dépassées quand dix avions de front franchissent ensemble une frontière de section (61 ticks sur 200 sans sol
      sous un avion au moins) ; ce que occupe un corps en mouvement n'est plus rationné. **Reste** : le « serveur jusqu'à 518 ticks
      en retard », non reproduit par ce dénombrement, à regarder à la recette
    · [x] piloter à la souris ([ADR-230](../docs/decisions/ADR-230.md), CAP-122, A393, R-1132, T-1296 à T-1306) :
      `seats[].mouse`, souris libre (`aim`), dans un cercle (`stick`) ou clavier (`keys`), touches `Z` et `V`
    · [ ] **reste d'ADR-230** : la jouer dans un vrai client et la filmer (tenue de la souris, caméra, repères, cercle : code relu,
      pas vu), avion puis tourelle ; régler les gains d'un engin lourd
    · [ ] **à proposer à Killian** (ADR-230) : lire ou imposer le mode de pilotage d'un joueur par l'API ; gains de visée par
      assembly à chaud ; mode préféré gardé d'une session à l'autre
    · **à proposer à Killian** (ADR-208, Clôture point 3) : un registre de l'API pour qu'un mod alimente un axe depuis un
      périphérique du client de plus — la liste des sources d'un axe est fermée (ADR-160 D5)
    · non essayé à la clôture : un véhicule mené au levier qui remorque ; coût (temps, octets) non mesuré ; `--levier` non
      rejoué depuis la clôture
    · **fait** le 2026-12-17 (ADR-210, A119) : les êtres vivants ne sont plus des murs de masse infinie — masse tirée du
      volume (`physics.entity_density`, 125 kg/m³). Restent à éprouver : un client distant (prédiction contre un animal
      poussé), et à décider : la masse des bateaux et wagonnets, restés des murs
  - [x] défaut constaté en mesurant ADR-210 : `physics.mass` (paramètre, ADR-167 D6, masse du carburant d'ADR-176) n'atteint
    pas la physique d'une assembly à un seul corps (`ax-ffi/src/definition.rs`, aucune masse d'assembly à répartir)
    · corrigé le 2026-12-17 (`c9f85d4c`, A131)
  - [ ] GameTest `unGroupeTiersNeHeurteQueCeQueSonFichierNomme` instable : rouge deux passages sur trois à 280 essais, le
    cube ordinaire au sol ; vert au troisième sans changement de code de production
    · cherché le 2026-12-17 (ADR-192, précision du jour) : cause toujours inconnue, trois passages verts au commit où il
      avait échoué ; son message au rouge dit désormais quand chaque corps est né et ce qu'est devenu l'appui
  - [x] 4. assiette vue (CAP-80, CAP-101) — **clôturé le 2026-12-23** (tranche 6 d'ADR-209, amendement A275)
    · [ADR-209](../docs/decisions/ADR-209.md) accepté : vue solidaire (`3f4290cd`, A118), occupants penchés, poses et
      `ride` (`002d47aa`, A133 à A135), corps dans le repère du siège (`7d180c32`, A149), clôture (A275)
    · [x] grille D7 relevée axe par axe (ADR-209 « Clôture »), capacités CAP-80, CAP-101 (et CAP-81) relues ; trois défauts
      trouvés à la lecture, chacun avec son essai, rouge sur l'ancien comportement (mutations de la clôture) : la tête d'un occupant dans un siège penché
      (T-1100), l'orientation de `Camera` que lisent les noms, les particules et l'écoute, qui n'était ni celle des vues de véhicule ni roulée (T-1102), le lacet d'un
      véhicule à la verticale (T-1103) ; dix mutations rouges ; film `runFilmBoucle`
    · [x] tranche 7, acceptée par Killian (A351, `AXION-38`, descripteur 24, T-1150 à T-1155) : l'occupant **debout**
      (`stand`) vu d'un autre client ne tourne plus sur lui-même au passage d'un pôle de boucle (143° en une image avant) ;
      son azimut se réplique dans le repère du siège ; essai à deux processus `portage.py --boucle horizon|solidaire`
    · [ ] reste non essayé : le coût de la tête et de la caméra tournée n'est pas
      mesuré ; un occupant incliné sur une plateforme de marcheur ou un engin remorqué
  - [x] 5. chargement de la trajectoire (CAP-35) ; vol sans terrain (CAP-112, A101) ; CAP-97 — tranches 2 à 4 d'ADR-212
    faites le 2026-12-17 (A172 à A174, R-647, R-648, protocole 34, guide FLIGHT avec la vitesse mesurée : 80 m/s
    recommandés, serveur dédié et joueur simulé, distance 10) · restent non mesurés : vrai client, distance 12, mods
    d'optimisation, terrain déjà généré en vol, `prediction.py` en vol bas ; mutation non jouée
    - piste pour son ADR (Killian, 2026-12-13) : prédire la trajectoire (vitesse, commandes, rayon de virage) et ne demander que les chunks à venir, les plus proches d'abord, avec assez d'avance pour nourrir la génération parallèle ; couloir étroit pour les collisions, marge de voisins de Minecraft et affichage de côté à mesurer
    · [ADR-212](../docs/decisions/ADR-212.md) accepté : tranche 1 faite (`6d4c7608` : planificateur, ticket, réglages,
      horizon de 10 s mesuré, pour le seul véhicule piloté par un joueur)
    · tranches 2 à 4 faites le 2026-12-17 (voir ci-dessus) ; deux passes de GameTests relevées en échec au PC de
      développement, cause non établie
  - [ ] 6. eau (CAP-18, CAP-62)
    · [ADR-213](../docs/decisions/ADR-213.md) accepté : tranches 1 (flottaison continue, densité par liquide) et 1 bis
      (caisse légère qui pilonnait) faites (`ba5af276`, `2d53a347`, film `a9eaeec2`, A124)
    · tranches 2 à 5 faites le 2026-12-17 et 18 (`5f48976c`, `1d759b23`, `f8a79788`, A152 à A154) ; **tranche 6**
      (2026-12-23, branche `eau`) : 6.1 la plaque légère à 1/30 s, défaut de la tranche 1 bis levé (A245) ; 6.2 le
      safran et les barres de plongée dans l'eau, sous-marin d'exemple équipé (A246, T-1020) ; 6.3 la poussée vectorielle
      d'un propulseur sans second corps, `gimbal` + `SET_GIMBALS` (A247, CAP-119, T-1021) ; 6.4 le contact coque-eau dit
      aux écouteurs d'assembly, déclencheur seul (A248, T-1022) ; passe complète rejouée après le rebase sur
      `6d2f9c7e` (ABI 70, opcode 97) ; films du 2026-12-23 dans `C:\Users\killi\Videos\AxionEngine\` : sous-marin (barres,
      gouvernail, caméra dans l'eau), canot (hélice orientable), radeau de bambou avec hors-bord et gouvernail, bateau à
      tuyères orientables (contenu local, non versé) ; [ ] non fait : sillage et gerbe (M9b, après la 1.0), poussée
      vectorielle menée par autre chose que l'entrée du conducteur
  - [ ] 7. air (CAP-17, CAP-63, CAP-83 ; CAP-89 à CAP-93, amendement A93 ; CAP-95 et CAP-96, amendement A94) ; CAP-97 (avec le chargement de trajectoire) et CAP-98 (A95)
    - guide des véhicules volants, FR et EN (demande de Killian, 2026-12-13) : recommander une vitesse maximale dans trois cas, sans mod d'optimisation du monde, avec des mods d'optimisation nommés, avec le mod de génération de Killian quand il sortira ; chaque chiffre mesuré en volant en jeu, avec ses conditions (PC, distance d'affichage, terrain neuf ou déjà généré) ; un cas non mesuré est dit non mesuré. Repère de départ, calculé et non volé : 130 à 195 km/h en terrain neuf sans mod, distance 12
    · [ADR-214](../docs/decisions/ADR-214.md) accepté : tranche 1 environnement d'une dimension (`6f402e92`, A120), tranche
      2 rafales et zones d'un mod (`103f2def`, A129 ; CAP-89, CAP-95 et la gravité d'ADR-220 D1)
    · tranches 3 (surfaces, gouvernes, avion : A158) et 5 (enveloppes, ballon : A159) livrées ; tranche 4 (hélice d'air et
      rotor, hélicoptère d'exemple : A185, R-1006, T-1030, opcode 73, ABI 71) livrée le 2026-12-23, sans les sources
      `thruster.<n>.collective|tilt_*|rpm` ni film
    · tranche 6 (température du moteur et des propulseurs, aspiration d'un propulseur, température de montgolfière
      sauvegardée : A186, R-1007, T-1031, opcode 74, ABI 72, DEFN 13, état 14, SIM_OUT 21) livrée le 2026-12-23, sans film
      ni essai à client ; chiffres de chauffe non mesurés
    · tranche 7 (sillage des corps qui traînent : A187, R-1008, T-1032, DEFN 14, SIM_OUT 22, ABI 73) livrée le 2026-12-23,
      sans film, overlay ni mesure ; valeurs par défaut de départ non mesurées
    · tranche 8 (larguer et lancer : A188, R-1009, T-1033, opcode 75, ABI 74, état 15) livrée le 2026-12-23, sans film ni essai
      à deux clients ; marge, ticks dégagés et durée de départ non mesurés
    · tranche 9 (clôture : vols d'essai, coûts mesurés, grille D7, guide §14, mutations) livrée le 2026-12-23
    · films rendus le 2026-12-23 (`C:\Users\killi\Videos\AxionEngine\`, voir ADR-214 « Films ») : l'avion léger décolle, vole et se
      pose ; l'hélicoptère léger décolle, stationne, avance et se pose ; l'avion de 20 t décolle et vole jusqu'à 41 m puis
      **perd le contrôle en roulis** (trois tentatives, règle atteinte ; **cause prouvée le 2026-12-24, ADR-223** : le cap
      tenu au palonnier par le pilote d'essai, avec le retard du client ; l'avion est stable)
    · [x] manette analogique et trim au clavier ; cause du roulis de l'avion de 20 t prouvée (la loi du pilote d'essai et son
      retard), l'avion se pilote (ADR-223)
    · [x] film de l'avion de 20 t au manche simulé : décollage, virage, pose, freinage (ADR-223)
    · [x] un avion à 100 m/s disparaissait de son client en vol : cause prouvée et corrigée le 2026-12-25 (R-649, A367, précision
      d'ADR-212, T-1198 à T-1200)
    · [ ] à rejouer : l'avion de 20 t en client réel (film), que la correction n'a pas revu
    · [x] dix avions à la fois secoués au sol, un renversé : sans lien avec R-649 ; la cause était bien `world.tiles_per_tick`
      (8) partagé par tous les corps, dépassé par dix avions rapides (ADR-197, précision du 2026-12-30)
    · [ ] non faits : film de décrochage, dirigeable d'exemple, overlay `forces`, `aero` hors véhicule (D4)
    · [ ] non faits : les films des tranches 1 et 2 ; aucun essai à client
  - [x] 8. deux-roues (CAP-19) — clos le 2026-12-17 ; son défaut ouvert corrigé le 2026-12-26
    · [ADR-215](../docs/decisions/ADR-215.md), quatre tranches et grille D7 (`645807c0`, `b977b995`, `6db09de6`) ; forces
      latérales des pneus (`fded44b9`) ; exemple `axion:example/moto` et film
    · [x] penché, il freinait à 0,82 fois le freinage droit (le cercle de friction comptait la force latérale promise par le
      glissement d'essai) : corrigé le 2026-12-26 pour tout véhicule à roues (A375, R-1076, T-386)
    · [ ] non essayés ou non mesurés : véhicule à plusieurs corps, contrôleur Java qui remplace l'équilibre, coût ; les
      trois corrections de prédiction de `prediction.py --moto` ne sont pas situées dans la conduite
  - [ ] 9. joints commandés et surface mobile (CAP-77, CAP-78)
    · [ADR-216](../docs/decisions/ADR-216.md) accepté, cinq tranches et grille D7 : moteurs commandés (`32878700`, A122), API,
      contrôleur, paramètres et prédiction (`6021f62b`), surfaces mobiles (`9ef2bdb0`), portage des entités (`01c7f72c`),
      clôture (`1a1ba163`), bande renversée (`55ad6268`, A183), film (`232ccfb7`)
    · [x] reprise du 2026-12-23 (A260, T-1034) : exemple `loading_dock` (plateforme, portillon, rampe qui portent), emprise
      d'un corps statique seul, entité enfoncée à l'arrêt d'une descente, joueur porté téléporté ; mutations (26 sur 26),
      coûts au calme, film : voir la précision du 2026-12-23 d'ADR-216
    · [x] essais à deux processus joués le 2026-12-23 (A261), cinq verts : `prediction.py --bras`, `--couplage`, `portage.py`
      `--quai`, `--bande` et sans option
    · [ ] reste : `animations.<nom>.drives_joint` (R-932) non exécuté ; véhicule prédit à racine fixe (grue à pied) absent ;
      « le proxy ne suit que son point d'appui » attend la validation de Killian ; l'élan d'un saut et la marche à contresens
      non joués en jeu ; T-950 à T-953 (porte déformée, grippée, arrachée) attendent M6 et M7
  - [ ] 10. chenilles et charge portée (CAP-61, CAP-34)
    · [ADR-217](../docs/decisions/ADR-217.md) accepté : charge portée (`987158e3`, fin `341b8392`), chenille au natif
      (`dd50bc65`), chenilles déclarées au schéma 17, en partie (`341b8392`) ; fusion `bb05c093`
    · [x] tranche 3, suite (A200, ABI 69, `SIM_OUT` 20, opcode 79) : rapport natif par chenille, sources `track.<nom>.*` et
      `road_wheel.<node>.compression`, pistes implicites du barbotin, du tendeur et des galets, `trackTorque`, vue
      `TrackView`
    · [ ] reste de la tranche 3 : prédiction à deux processus
    · [x] tranche 4, en partie (A201) : `band` et `return_rollers` au schéma 18, canaux `texture_u` et `texture_v`
      (`LOOK_FLOATS` 7, uniforme `u_uv_scroll`), pistes implicites des galets, du barbotin, du tendeur et des rouleaux
    · [x] reste de la tranche 4 (A305, T-1062 à T-1064) : maillons en instances le long du tracé (`band.link`, `pitch`),
      niveaux de détail (`link_distance`, `scroll_distance`), `idler.travel`, galets qui suivent le tracé ; les deux
      exemples ont des maillons
    · [x] tranche 6 (A306, A307) : `/axion tracks`, overlay `wheels` étendu aux chenilles (T-1065), engin chenillé qui
      remorque (T-1061, socket `attelage`), ballast d'un engin chenillé (T-1066), `rename.tracks` sans objet ; repos du
      tombereau : `TRACK_ROLLING_FRICTION` 0,03 (T-1060, T-1067, mutation jouée), `EssaiPrediction` juge un engin à
      chenilles comme un engin à roues ; T-415 réussi aux six passes à deux processus ; film des deux exemples avec charge
      portée et maillons (`axion-chenilles-tombereau-et-pelleteuse-charge-portee-maillons-adr217-2026-12-23.mp4`)
    · [x] tranche 5 (A202, T-1015 à T-1019) : `ground_contact: false` (mot de drapeaux du `DEFN`), bande qui porte, exemples
      `crawler_excavator` et `crawler_dumper` (R-1790 : 21), coût mesuré sur machine partagée (0,0086 à 0,0195 ms par
      engin et par pas), grille D7 dans ADR-217, guides FR et EN, film du char local
    · [x] bond du monde prédit au départ (A320, T-1104, T-1105) : le véhicule arrivait au client avant son chunk et naissait
      dans la section pleine de R-640 ; la prédiction attend le chunk ; roues et hélicoptère étaient touchés aussi
    · [x] T-415 de `axion:example/helicopter` à deux processus : le critère mesurait à l'horizontale une poussée verticale, et
      l'engin ne quitte pas le sol au premier pas, au serveur non plus ; critère le long du propulseur et au pas du serveur,
      dix passes sur dix (ADR-168, précision du 2026-12-24, A352)
    · [x] (A366, ADR-225 D2, T-1197) un engin de plus de 40 m/s se téléporte à l'écran sur un seul tick de décalage : `net.snap_threshold` (2 blocs, D5)
      est fixe, l'écart d'un tick croît avec la vitesse. Vu une fois sur dix en fin de vol de l'hélicoptère (T-416)
    · [x] prédiction avec charge portée : `prediction.py --charge`, verdict `CHARGE` (A352)
    · [ ] éprouver ADR-225 D2 en jeu au-delà de 40 m/s : le banc de l'hélicoptère plafonne à 21,6 m/s
    · [ ] `DEPART` de l'hélicoptère à 5,21 cm pour 5 admis, une passe sur cinq ; le tombereau prédit repart de sa pose de
      naissance avant l'appui (1,9 cm) : causes non étudiées (ADR-225)
    · [x] (A365, ADR-225 D1, T-1194 à T-1196) un engin chenillé chargé à l'arrière avance seul sur sol plat, sans commande, dès que sa rampe arrière touche
      (0,85 m/s à 3 t, natif) : la rampe pousse selon la normale de son tracé ; chiffres et piste en fin d'ADR-217
    · [x] ADR-223 (A361, A363) : touches par défaut des commandes 9 à 16 ; pas de palier du gouverneur sur
      `samples_per_gap`, chiffré (T-1186 : il changerait le braquage et la hauteur)
    · [x] tranche 6 : coût au calme mesuré (0,006 à 0,016 ms par engin et par pas selon
      les échantillons par intervalle) et mutations de `TrackLinks` et `TrackPath` jouées, rouges comme voulu
  - [ ] 11. rails (CAP-19)
    · [ADR-218](../docs/decisions/ADR-218.md) accepté : tranche 1 voie et bogies au natif (`0b26c696`), tranche 2 rails de
      Minecraft (`af666d91`, `0f1ad699`), tranche 3 voies des modèles et aiguillages (`6b9c0b03`, film `d2cddbe2`)
    · [x] le rebond sur le heurtoir est corrigé (tranche 3, `6b9c0b03`)
    · [x] tranche 4 (A215, schéma 18) : bogies moteurs et `vehicle.rail.traction`, rame attelée (T-515, T-516), voie
      fournie par un mod `registerRailProvider` (T-517), trajectoire sur la voie (T-518), `RailListener` et overlay
      `rails` (T-519) ; GameTests 339 verts
    · [x] tranche 5 (A216) : quatre exemples (`mine_cart`, `rail_locomotive`, `rail_car`, `coaster_module`, R-1790 à
      vingt-trois), T-521 (rame tirée, attelage à 4 blocs) et T-522 (un tour de grand huit avec boucle et passager), grille
      D7 d'ADR-218 ; GameTests 341 verts
    · [x] tranche 6 (A290 à A293, `AXION-37`, T-1035 à T-1044) : voyageur debout au-delà d'un aiguillage (T-1037), portes au
      clic en jeu et au film (T-1038), voie d'une autre assembly au monde prédit (T-1039, T-1040), voie vrillée, courbe de
      rayon 0,5, voie d'un mod en jeu, coût mesuré
    · [x] défauts du film de la rame locale : FM-22 venait du proxy du joueur, marcheur à contre-sens de la rame (A290,
      T-1035, rouge avant) ; les pieds sous le sol, de la rotation du fil sur 32 bits, qui n'avait pas de zéro (A291,
      T-1036, rouge avant). Le tick de 11 à 13 s du premier film,
      reproduit (2 à 9 s, quatre fois en trois films), n'est pas au moteur : le disque D: du PC fixe se bloque 8 s quand on lui
      écrit 47 Mo/s d'images, essai joué sans le jeu ; sur C:, aucun blocage. Un film s'écrit sur C:
    · [x] tranche 7 (copie `rails3`, A295 à A297, R-794, T-1045 à T-1047, CAP-120) : essai à deux processus joué, vert à 50 et
      100 ms (debout, assis, sur le toit, voie d'une autre assembly prédite) ; trois défauts corrigés (saut de 1,85 bloc à la
      montée, clics perdus en roulant assis et debout), et la prédiction attend les voisines compilées (ADR-168 D8) ; un siège déclare ses boutons (`seats[].buttons`, option 1 de Killian)
    · [x] tranche 8 (copie `rails4`, A298, A299, ABI 76, T-1160 à T-1164) : les quatre ouverts de la tranche 7 sont
      fermés, chacun avec sa cause mesurée, son essai rouge avant et sa mutation rouge : `Assembly.rail().place()` met
      le wagon à l'assiette de la voie (T-1160, T-1163) ; le heurtoir pousse au centre de masse et non au rail, un wagon
      court ne soulève plus d'essieu (T-1161) ; `migrations[].rename.bogies` ; l'inverseur de la traction se sauve
      (`axion:bogies`, `SET_RAIL_REVERSE`, T-1162, T-1164)
    · [x] l'objet d'un véhicule sur un rail montant : corrigé le 2026-12-26 (A376, T-1212)
    · [x] l'inverseur se perdait au transfert entre grappes (`take_rail_bogies`) : corrigé le 2026-12-26 (A377, T-1213) ; essais joués sur le mini
      PC après le dernier rebase : fmt, clippy, `cargo test --workspace`, `gradlew build` verts, et les 33 GameTests des
      deux classes de rails (T-1163, T-1164, T-521, T-522 compris) ; pas de passe complète de GameTests (CI GitHub)
  - [x] 12. marcheurs (CAP-64)
    · [ADR-219](../docs/decisions/ADR-219.md) accepté : tranches 1 à 5 livrées (`7d7670e7`, `cbeed73a`, `bb05c093`,
      `f9842414`, `d60b9c74`), quadrupède et bipède d'exemple, film ; l'ADR dit le chantier non clos
    · [x] le pied posé qui sautait de 0,58 à 0,65 m et les passagers qui flottaient : corrigés en tranche 5 (A151, T-401,
      T-402) ; la ligne « défaut » qui les disait ouverts était périmée
    · [x] tranche 6 (copie `marcheurs`, A230) : au natif et sur la frontière, la commande d'un marcheur (avance, virage,
      pas de côté, hauteur, allure imposée, pieds imposés), l'énergie, l'assiette selon la pente, le relèvement d'un
      marcheur couché, `legs.max_force`, `legs.speed_scale`, `balance.assist`, `balance.max_torque` ; ABI 68, `DEFN` 12,
      `SIM_OUT` 19, bloc d'état 13, opcode 91, `AXION-36`
    · [x] tranche 7 (copie `marcheurs`, A231, R-1126, T-995 à T-999) : au schéma 18 (pas de 19), clés `attitude`,
      `get_up`, `height_range`, `max_force`, `speed_scale`, `store`, `consumption`, `command` ; sources `leg.<nom>.on_ground`,
      `.phase`, `legs.gait`, `legs.speed` ; `VehicleView.legs()`, `ControllerOutput.foot` et `.gait`, `LegListener` ;
      commande calculée comme au serveur dans le monde prédit (`LegSync`) ; avertissements (bipède sans `balance`, piste ou
      animation sur une chaîne de patte) ; guides FR et EN
    · [x] tranche 8 (copie `marcheurs`, A232, R-1127, T-1000 à T-1011) : overlay `legs`, niveau de détail de pose (rythme de
      recomposition au client, D8 corrigé), coût mesuré (T-1002), composition essayée (propulseur, roues, charge, remorque,
      plateforme, sol poussé), défaut corrigé (marcheur endormi sur sol mobile), exemples au schéma 18 avec `get_up`,
      GameTests de la commande, grille D7 axe par axe, film de clôture. Chantier 12 rendu.
    · [x] tranche 9 (copie `marcheurs2`, A335, R-1128, T-1130 à T-1133 ; aucune frontière ne change) : le pied posé qui glissait
      de 0,283 m sur une contremarche, cause prouvée (le dernier recours « sous la hanche » aux trois marches : 0,619 m en T-1130)
      et corrigée (pas imposé vers le sol plus haut, trois autres pieds portants, attente jusqu'à 1,25 fois la portée) ; la
      prédiction à deux processus jouée sur le quadrupède, le bipède et un marcheur à commande du siège (`prediction.py
      --marcheur`, verdict `MARCHE`) ; la pose des pattes au client mesurée (`LegPoseCost`), T-1002 à six et huit pattes ;
      le film d'une marche avec passager ; `JOINT_BYTES` de `AssemblyStateView` corrigé (8 pour 24 octets) ; la sauvegarde dite
      telle qu'elle est (le monde sauvegardé ne garde pas les pattes) ; le verdict `MARCHE` a trouvé que le monde prédit lisait
      pour ses sources l'entrée du pas même, le serveur celle du pas d'avant et la direction rampée du natif (T-1133) : corrigé,
      trois passes sur trois pour le marcheur à commande du siège. T-416 frôlait son seuil **au départ** (le corps prédit glissait
      de 1,3 m au premier tick, tout engin) : c'était le défaut du lot « bond » (A320) ; rejoué sur l'état rebasé de son
      correctif, plus aucun bond (quadrupède, bipède et marcheur à commande du siège réussissent tout, deux passes chacun).
      **Résolu le 2026-12-24** (ADR-168, A352 : calage de connexion, écran de chargement, taux de corrections) : sur quatre passes du bipède faites à la suite, machine chargée par d'autres sessions (latence
      d'acquittement mesurée de 198 à 216 ms pour 120 à 140 configurés), T-415 échoue trois fois (deux fois la prédiction
      coupée par `net.prediction_max_ping`, une fois rien ne bouge pendant vingt ticks après une coupure suivie d'une
      réouverture) ; T-416, `DEPART` et `MARCHE` réussissent aux quatre. Dix passes sur dix depuis. La direction rampée (0,1496 contre
      0,150 par tick) est expliquée et corrigée en tranche 10.
    · [x] tranche 10 (copie `pattes`, A336, R-1131, T-1170 à T-1175 ; ABI 75, `SIM_OUT` 23, opcode 133, NBT 9, `AXION-39`) : la
      marche sauvegardée par nom et reprise, `rename.legs` et `rename.gaits` ; le pied qui sautait au départ (0,47 à 0,63 m, puis
      0) ; la cible du pas et le matériau du sol dans `LegsView` et `LegListener` ; la direction rampée (0,1496 contre 0,150 :
      quantification à 1/127, absente du monde prédit). CAP-64 tenue
    · [x] casser le bloc sous un marcheur au repos : il restait bien porté ; corrigé et essayé (A370, T-1204) ;
      l'affaissement sous une charge portée est voulu (ADR-219, tranche 10)
  - [ ] hors des chantiers numérotés : CAP-107 (vitesse maximale réglable, A97) et CAP-114 (ADR-220 D2)
    · [ADR-211](../docs/decisions/ADR-211.md) : quatre sources, plafond par dimension, `byId`, `all`, vitesses imposées,
      masse et inertie (`1e98414e`, `04e6b659`, A125 et A127)
    · [x] compte exact (A381, T-1224) : contacts, précision et prédiction à 1 000 m/s remorque comprise, au natif ; une caisse sur
      un coin traversait une dalle dès 1 700 m/s (corrigé le 2026-12-30, ADR-202 D6)
    · [ ] à mesurer à la recette de M5b : un avion conduit à 350 m/s, 300 blocs au-dessus d'un terrain déjà généré, à deux
      processus ; le terrain devant un engin au-delà de 160 m/s ; le coût de la composition des bornes
  - [ ] **chantier 13 ouvert le 2026-12-26 sur décision de Killian (ADR-227 Q1, A374)** : CAP-100 (roues escamotables), CAP-102
    (réservoir largable) et clôture de CAP-107 ; A96 — aucun ADR ne les prenait, rien de livré à cette date (CAP-101 est tenue avec le
    chantier 4). CAP-116 (courants) et CAP-121 (registre de périphériques d'axe) : M12. Un lot de défauts précède la recette
    finale (freinage penché du deux-roues, objet sur rail montant, inverseur au transfert, observateur d'`adr188`, CAP-97) :
    · [x] corrigés le 2026-12-26 : freinage penché (A375), rail montant (A376), inverseur (A377), engin autonome loin de tout joueur
      (A378) ; l'observateur d'`adr188` était déclaré depuis `bde3a802`, rien à corriger (ADR-227)
    · [x] CAP-100, les roues escamotables ([ADR-228](../docs/decisions/ADR-228.md), A382, R-1077, T-1225 à T-1232, ABI 79,
      `AXION-40`). À proposer : traînée du train sorti, colliders d'une jambe, inclinaison du disque pendant la course, roue
      motrice rangée qui tourne à vide, un exemple jouable ; coût non mesuré ; pas de film
    · [x] CAP-102 (ADR-229, A380, R-1079, T-1220 à T-1223, ABI 78, opcode 136) : `energy.stores[].feed { socket, rate }`,
      versement au natif et au monde prédit, robinet `energy.<réserve>.feed`
    · recette jouée le 2026-12-26 sur `74260e14` (mini PC, copie `recette`, rapport en `local/recette-m5b-2026-12-26/`) : build 9 min,
      JUnit 2 479 verts, GameTests 418/418, prédiction à deux processus : train, citerne, moto, remorque, téléportation, rails 3/3,
      balayage du 25/12 vert ; film du train qui rentre regardé (aucune roue ne traverse la carrosserie ; roues rangées visibles à côté de la caisse)
    · recette de prédiction rejouée le 2026-12-27/28 sur `995bc4ac` (mini PC, 93 passes à 100 ms par sens, gigue 20 ; rapport en `local/recette-m5b-2026-12-27/`) :
      T-415 de la citerne 11/11 (3 rouges sur 14 le 26/12), `--luge --forces` 15/16 (rouge isolé : T-416 passe 4, 8/8 au rejeu), GEL 8/8, gigue 120:40 3/3,
      train, moto, remorque, tp, rails, hélicoptère, luge, levier, souris, bras, marcheurs, canot, charge, longue, éloigné, loin : verts. Vitesse : 100 m/s 1/1,
      160 m/s sur terrain neuf 5/6 (avant 0/3), 250 m/s 3/3 (avant 0/3), 350 m/s sur terrain neuf 4/5 (avant 0/3), 160 et 350 m/s terrain gardé chargé 1/1.
      **Rouges restants : sous-marin T-415 2/4 (pas de dégagement prédit 15 ou 13 contre 18 ou 17 au serveur : le seul rouge qui semble reproductible, à instruire),
      vitesse 350 m/s sur terrain neuf (passe 3 : 31 téléportations, 12 ticks coupés), vitesse 160 m/s sur terrain neuf (passe 2, isolé), MOUILLE de `--energie` (1 sur 2, vert au rejeu).**
      Machine partagée avec d'autres sessions pendant les rouges ; la charge n'a été échantillonnée qu'à partir de 17:58. CAP-107 reste en cours.
    · [x] T-415 du sous-marin, instruit et corrigé le 2026-12-28 (A390, T-1280 à T-1282) : défaut du juge, pas du moteur ; 6 passes sur 10 avant,
      19 sur 20 après, 0 sur 3 pour un témoin en retard d'un pas
    · [ ] **prédiction trop lente par moments sur le mini PC** (sous-marin, 1 passe sur 20 le 2026-12-28) : pas prédit à 3,8 ms au p50 au lieu de 1,5,
      rejeu au-delà de son budget (R-1682), prédiction coupée par D8 ; cause non instruite. Et `DEPART` d'un engin endormi peut manquer
      d'acquittements (hélicoptère, 2 sur 10 demandés)
    · [x] T-415 de la citerne, instruit et corrigé le 2026-12-27 (A385, T-1240) : la latence jugée comptait l'attente d'une rafale dans
      la file du siège ; coupures 7 passes sur 8 avant, 0 sur 28 après
    · [x] `--luge --forces`, instruit et corrigé le 2026-12-27 (A386, T-1241) : le contrôleur payait la relecture de la definition et se
      faisait couper (`E-1011`) ; FORCES 0 passe sur 8 avant, 16 sur 16 après. Reste : une coupure d'un seul côté ne se dit pas à l'autre
    · [x] GEL, instruit et corrigé le 2026-12-27 (A387, T-1242) : défaut du juge, pas du moteur ; 6 passes sur 8 avant, 24 sur 24 après
    · [x] les moyens bâtis le 2026-12-27 (A383, branche `cap107-essai-vitesse`, ADR-211 et ADR-229, précisions du jour) : engin
      `axion:test/engin_rapide`, `prediction.py --vitesse` (verdict `VITESSE`, T-1233), banc JMH `SpeedLimitCost` (T-1234),
      film `FilmDuLargage` (T-1235, jugé vert). Mesuré : la prédiction tient à 100 m/s et **se coupe de 160 à 350 m/s** faute du chunk
      chez le client (8 passes sur 8 rouges à 350 m/s, dont une à 20 ms par sens) ; le serveur tient la vitesse (tick p50 7 à 17 ms).
    · [ ] **350 m/s encore rouge une passe sur trois environ ; 160 et 250 m/s verts 3 sur 3 (2026-12-27, A388, branche `cap107-horloge`)**. Causes établies :
      les 50 ms que Minecraft donne à ses chunks après chaque tick (R-2412), la cadence des entrées (R-2413), des colonnes comptées prêtes trop tôt
      (R-646). Arrêté à 350 après plus de trois tentatives : le fil du serveur y est plein (eau d'un terrain jamais promu ≈ 50 % du temps des chunks,
      lecture ≈ 33 %). Pistes : terrain déjà promu une fois (`--terrain-charge`, voir ADR-212), étaler l'écoulement des fluides, une
      machine plus rapide. Rouge aussi : 160 m/s sur un terrain jamais généré (un vol).
      Restent à mesurer : plusieurs engins rapides, champ de hauteurs, véhicule à roues contre une dalle.
      Choix fait seul : défauts de `world.trajectory` triplés (192 et 768 chunks), à la mesure de 250 m/s
    · [x] **instruit le 2026-12-27, corrigé en partie : la prédiction d'un engin à 160 m/s et plus** (CAP-107 reste en cours ; A384,
      branche `cap107-chunk-client`, ADR-212 précision du jour, T-1236 à T-1239). Le retard était au serveur, avant l'envoi (trois causes
      établies). Prédiction coupée 7 à 45 ticks par vol au lieu de plus de 1 100 à 250 et 350 m/s, mais `VITESSE` échoué 9 passes sur 9 à 160, 250 et
      350 m/s ; 100 m/s vert. **Arrêté après trois tentatives.** Reste : l'horloge du serveur prend 45 à 270 ms de retard entre 40 et 80 ticks après le
      départ, quand l'engin quitte les chunks déjà tenus (ticks de 60 ms pour 7 à 29 ms de travail) ; reprendre par un profil JFR de
      cette fenêtre, puis étaler ou avancer la première demande du couloir. Non joué : champ de hauteurs et véhicule à roues contre une dalle à haute vitesse
    · [x] **un engin sans pilote privé de chunks par des engins lents conduits ailleurs** : corrigé le 2026-12-28 (A389, branche
      `regress-engin-sans-pilote`, ADR-212 précision du jour, T-1277 à T-1279). Vol à 160 m/s rejoué, un seul, vert ; 250 et 350 m/s non rejoués.
    · [x] **T-1278 rouge à la CI en suite complète** : corrigé le 2026-12-28 (A391, T-1290, T-1291) : une vitesse qu'un mod redit annulait l'attente de
      R-649, l'engin se perdait dans un chunk absent ; l'essai se joue aussi à 20 ticks par seconde, seuil inchangé ; deux suites complètes 424/424
    · [x] T-975 (`lagranderouedemarreetsarrete`) rouge 1 suite complète sur 4 le 2026-12-28 : 0,0218 rad/s pour un seuil de 0,02 ; instruit et corrigé le 2026-12-29 (le défaut est celui du solveur, voir « Rouge intermittent de la grande roue » plus bas)
    · [ ] reste d'A389 : des engins conduits à 250 m/s sur un terrain jamais généré arrêtent encore l'engin sans pilote quand le serveur tourne plus
      vite que 20 ticks par seconde (à 20, non). Piste non essayée : partager les colonnes en attente par engin plutôt que par dimension
    · [x] **échelle de distance restée après retrait** (défaut signalé par un projet utilisateur, confirmé par test rouge puis vert) : corrigé le 2026-12-28 (A392, T-1292 à T-1295, `f96f9acb`) ;
      `Assembly.distanceScale()` retombe à 1 au retrait ou à l'exemption, aussi pour une assembly endormie et un ensemble attaché à membre sans échelle. Reste : une assembly endormie dont l'échelle
      change sans devenir nulle (10 → 4) garde son dernier jugement jusqu'au réveil (comportement existant, écrit dans ADR-207)
    · [x] essai d'un mod de génération de chunks parallèle de Killian sur le vol à 350 m/s sur terrain neuf (A/B, mini PC, hors dépôt, `local/eriperf/`), 2026-12-28 : il améliore l'arrivée du terrain (corrections rejouées −65 %, téléportations −56 %, ticks sans prédiction −73 %, colonnes « complet » par seconde 22 → 39) mais ne rend pas l'essai vert : `VITESSE` et `T-416` rouges sur les 16 passes avec ou sans le mod (une passe sans aucune coupure de prédiction reste rouge : un défaut côté AXION, non instruit). Le fil du serveur n'est pas plein sans le mod (p99 29 ms). Réserves : une seule graine, 5 passes par variante, même essai avec `--terrain-genere` non mesuré (la ligne « 4/5 » de la recette du 27/12 le jouait avec ce drapeau). Rien dans le dépôt, aucune dépendance
    · [x] 2e série du même essai (2026-12-28, mini PC, une seule modification par variante) : un réglage du mod qui exécute des tâches de chunk dans le tick est ce qui compte. Couloir pré-généré : sans mod 3/5 verts, avec le mod réglage par défaut 0/5 (tick p99 184 ms, deux passes perdues), réglage coupé 5/5 verts (p99 46,5 ms) ; terrain neuf : p99 25 ms contre 43, VITESSE et T-416 toujours rouges pour toutes les variantes (vue réduite, 5 fils, génération rapide, version corrigée des tickets : aucune n'aide). Latence 389 ms avec le réglage coupé, près du plafond de 400 ms de T-415. Une seule graine, 3 à 5 passes. Rien n'entre dans le dépôt ; le défaut restant sur le vol en terrain neuf est côté AXION, non instruit
    · [x] 3e série (2026-12-28, version du mod plafonnant ces tâches à 5 ms par tick) : couloir pré-généré, plafond 5 ms 3/5 verts, tick p99 60 ms (contre 184 ms sans plafond), réglage coupé 5/5 verts p99 46 ms, plafond 2 ms 5/5 verts ; terrain neuf : jeu égal, VITESSE et T-416 toujours rouges 0/5. Le plafond règle l'essentiel du défaut, pas la totalité ; le choix du défaut revient à l'auteur du mod
    · [ ] demandes génériques de la session de l'univers spatial (2026-12-28, sans urgence), à ouvrir avec M13 : D11 gravité centrée sur un astre (CAP-66, loi en 1/r², lue par `VehicleView.environment()`), D12 densité d'air par points (hauteur, densité) interpolés à la place d'une seule exponentielle (CAP-63/CAP-70 ; écart mesuré 10,7 % de la densité au sol à 437 blocs), D13 plus de 64 zones par dimension et une zone accrochée à une assembly qui ne s'applique pas à elle-même. Observation non instruite : un engin libre dans une zone à 1,6 m/s² tombe à 1,44 (−10 %), contre 92 à 95 % de l'attendu avec `applyForce` ; cause non établie, à isoler avant tout correctif
    · [ ] suite des demandes génériques de la même session (2026-12-28, à ouvrir avec M13) : D14 réveiller les corps endormis quand leur gravité change (`setEnvironment`, pose et retrait d'une zone d'environnement) : un engin au repos reste à 0 m/s après le changement ; D15 régler un champ d'environnement sans remplacer ceux que l'API ou un autre mod a posés (aujourd'hui `setEnvironment` remplace tout, et une valeur posée par l'API mais masquée par le fichier du serveur est perdue quand un autre appel redit l'environnement). Précision sur l'observation de D13 : l'écart « 1,44 au lieu de 1,6 » vient de l'amortissement linéaire voulu de l'exemple (`linear_damping` 0.05), rien à corriger côté moteur.
    · [x] (devenue **CAP-130**, chantier 11 de M6, ADR-231 ; l'idée voisine n'est pas retenue) demande de Killian pour l'audit d'ouverture de M6 (2026-12-29, « un petit bonus ») : une capacité où l'API dit **jusqu'où le terrain devant l'engin est prêt** (chunks complets et entités chargées, ce que R-649 teste déjà au serveur), en lecture, pour qu'un mod ralentisse un engin par `forceMaxSpeed` sur terrain neuf et le relâche sur terrain préchargé sans interroger Minecraft lui-même ; à chiffrer (thread, client) avant de la numéroter. Idée voisine, non décidée : un ralentissement progressif fait par le moteur avant un terrain absent, à la place de l'arrêt net de R-649
    · [ ] manques de pilotage et de vues relevés avec Killian le 2026-12-29, à numéroter en capacités (A.7) à l'audit d'ouverture du jalon qui les prend ; affectation **proposée, non prononcée** : (a) écran de configuration du périphérique dans le jeu (affecter un axe en le bougeant, calibrer, aperçu des valeurs, à la place du fichier `[input]`) et (b) une touche dédiée pour chaque vue de caméra du véhicule (aujourd'hui F5 seule les fait défiler) : **M12**, avec CAP-121 (registre de périphériques d'axe) ; (c) une vue en incrustation, par exemple la caméra du dessous d'un avion dans un écran du cockpit (aucune trace dans les guides, à vérifier au CDC et au code avant de la numéroter) : **M9** (rendu avancé) ; (d) l'essai d'un vrai périphérique analogique : **repoussé à M14 (Release 1.0)**, ou plus tôt si quelqu'un le demande (Killian, 2026-12-29). La visée à la souris, libre ou dans un cercle, est traitée à part (CAP-122, ADR-230)
    · [ ] une session à deux joueurs réels, restée à Killian
    · bilan de la nuit du 27 au 28/12 (master `9d3bd062`, CI verte, snapshot Maven republié) : défauts anciens corrigés (T-415 citerne, `--luge --forces`, GEL, T-415 sous-marin),
      CAP-107 en partie (160 et 250 m/s tenus, 350 m/s sur terrain neuf 4/5), engin sans pilote perdu corrigé (A391, cause trouvée par mesure). **Restes avant que Killian
      prononce M5b : 350 m/s sur terrain neuf (fil du serveur plein), un rouge T-415 du sous-marin 1 passe sur 20 (pas prédit lent, non instruit), `DEPART` d'un engin endormi,
      T-975 à la limite, le cas des engins conduits à 250 m/s ci-dessus, la session à deux joueurs réels.** Budgets de chunks 192/768 gardés par défaut (choix recommandé, coût non mesuré).
    · [~] **instruction du vol à 350 m/s sur terrain neuf, 2026-12-28** (ADR-212, précision du jour, branche `fix/vol-350-terrain-neuf`) : cause localisée, pas de correctif. 95 % des ticks tenus (R-649) ont déjà trois chunks complets devant l'engin ; ce qui manque, ce sont les entités chargées (`areEntitiesLoaded`), qui suivent le chunk complet de quelques ticks à plus d'une seconde, en rafale, pendant que le fil du serveur travaille 6 ms sur 50 ; et le client ne connaît pas la tenue (24 épisodes, 249 corrections rejouées, 93 téléportations sur la passe du jour). Reste : relever l'étape qui retarde les entités (une étape `entites` par colonne au suivi, à écrire), puis soit la raccourcir, soit faire reproduire la tenue au client (protocole, ABI du pas prédit, ADR à part).
    · [~] **retard des entités du vol à 350 m/s : étape localisée, 2026-12-28** (ADR-212, précision « étape du retard des entités », branche `fix/entites-retard`) : pas de correctif. Sur 11 passes (mini PC, terrain neuf, graine 2812202609), `complet -> entites` médiane de 1,1 à 1,4 s, p90 de 2,1 à 2,6 s, max 3,8 s ; la lecture des entités prend 8 ms (p90 13 ms) ; la section d'entités n'est annoncée qu'à `ENTITY_TICKING` (billet de l'axe à 29 avant le chunk complet dans 87 % des colonnes), c'est-à-dire quand les 24 voisins du carré de 5 × 5 sont complets : dernier voisin → entités tournantes, médiane 0 ms, p90 0 ms, max 654 ms (1 392 colonnes) ; le dernier voisin est à deux colonnes de l'axe dans 83 % des cas. R-649 attend donc ce que Minecraft attend : on ne la relâche pas. Reste, en tranche à part (ADR et mesure d'abord) : (1) l'ordre de génération du carré (promouvoir à 29 seulement les colonnes proches, lu au code, non mesuré), (2) la tenue reproduite par le client (protocole, ABI), (3) le même relevé avec un mod de génération. Branche locale, non poussée.
    · [x] **niveaux du couloir à 350 m/s, essayés et écartés, 2026-12-28** (ADR-212, précision « niveaux du couloir », branche `fix/niveaux-couloir`) : quatre variantes (29 à moins de 0,5 s ou 1 s de l'engin, voisins latéraux à 29, 31 de près) et l'état de départ, trois passes chacune, entrelacées : `T-416` et `VITESSE` rouges aux 15, vitesse moyenne 98 à 119 m/s contre 114 à 128 au départ, 66 à 72 % de ticks tenus contre 64 à 68 %. La piste (1) de la ligne précédente est donc fermée : Minecraft complète 37 à 41 chunks par seconde, exactement les cinq par rangée qu'il faut, et 350 m/s en demandent 109. Aucun code gardé. Reste : (a) la tenue reproduite par le client (protocole, ABI, ADR à part) ; (b) [ ] décision de Killian : ce que l'essai à 350 m/s doit exiger sur un terrain que Minecraft ne génère pas assez vite.
  - [x] **recette de M5b, jouée le 2026-12-25** (A370, copie `recette`) : GameTests complets, prédiction à deux processus sur
    toutes les familles, films regardés. Corrigés, chacun avec son essai : sol cassé sous un marcheur (T-1204), conducteur factice
    sans chunks (T-1205), véhicule arrêté avec passager qui tressautait (T-1206), bande de chenille qui butait à toute marche
    (T-1207) ; juge des essais à deux processus précisé (T-415, T-1104). Reste ouvert, dit et mesuré :
    · [x] **collision continue aux limites de section de 16 blocs** : corrigé le 2026-12-25 (A371, ADR-202 D4, T-1208 ; Rapier embarqué, P8).
      T-416 de l'avion vert, 6 sur 6. `PASSAGER` avait une autre cause, le proxy du passager pris pour un obstacle immobile :
      corrigé aussi (ADR-202 D5, T-1209), 3 sur 3, 0,47 m/s pour 1,5
    · [x] `adr214_lAvionDecolleVireEtSePoseAuClavier` rouge à la CI de `f1418c48` (−3,53 m/s au posé pour −3) : pilote d'essai qui
      battait, rouge aussi avant ce commit dès que le départ se décale (10 vols sur 18) ; corrigé, 0 sur 16 (A372, T-1210, ADR-214)
    · [x] une entité portée lâchée par un corps rapide ou en chute libre (rapport d'un utilisateur de l'API) : corrigé le 2026-12-25 (A373,
      ADR-178, T-1211). Non joués : `portage.py` à deux processus, qui dessine les portés chez un autre client
    · [ ] deux restes vus en chemin : `teleport(reset = true)` efface une vitesse imposée au même tick (documenté, pas changé) ; une
      retombée de 1,7 bloc sur une assembly blesse, `EntityImpacts.fallDamage` comptant 9,81 m/s² quand le jeu fait tomber à 32
    · [x] `adr183_leConducteurSuitSonVehiculeAuLoin` rouge par intermittence (« suivie à l'arrivée : UNLOADED_TO_CHUNK ») : instruit et corrigé
      le 2026-12-26 (A379, T-1218, ADR-183). Défaut du moteur : le ticket de chunks du joueur arrive de 12 à plus de 40 ticks après une
      téléportation quand plusieurs joueurs arrivent ensemble, le ticket de téléportation de Minecraft expire à 5, le chunk et l'assembly se
      déchargent et le conducteur descend ; une assembly qui porte un joueur tient son chunk (`DriverChunkHold`). 4 passes sur 4 rouges avant
      (douze copies simultanées + huit véhicules), 0 sur 6 après ; groupe voisin : 3 passes sur 3 vertes, 23 essais par passe (une première série avait rougi sur le seul essai du ticket, qui jugeait les chunks de tout le lot au lieu du sien : corrigé). Non vérifié : le lien avec
      `adr207_unVehiculeQuiRouleVersLAutreFusionneAvantLeChoc` (pas de téléportation, lancée arrêtée : autre mécanisme probable), qui reste ouvert
    · [ ] une coque aux coins vifs qui tombe à 60 m/s ou plus perce parfois un sol d'un bloc, jointure ou non (6 cas sur 4 032, avec ou sans
      ADR-202 D4 ; vu en écrivant T-1208), non instruit
    · [ ] un véhicule garé avec un passager debout dérive de 0,13 m en 92 ticks (vu à l'essai `PASSAGER`), non instruit
    · [ ] le tick natif à vide dépasse son budget au journal des clients (p95 vers 80 µs pour 50), et la préparation du rendu le sien
      en filmant un avion (2,0 à 3,0 ms pour 2, la distance des assemblies ramenée de 128 à 64 blocs) : relevés sur le mini PC
      partagé, à mesurer sur une machine au repos (M12)
- À corriger par le premier chantier, relevé par l'audit : sans roue, `powertrain`, `steering`, `brakes` et `aero` sont
  acceptés puis ignorés sans un mot ; les sources `body.*` et `joint.*` sont acceptées par le schéma et ne sont pas
  produites (`Assembly.source` lève) ; l'origine flottante de R-462 n'est jamais rebasée.
  **Fait** : blocs sans roue refusés et nommés au schéma 12, avertis aux schémas 1 à 11 (`39904ced`) ; sources `body.*` et
  `joint.*` produites (`bc317374`) ; rebasage (`1f2c0bd1`, `055c4136`).

---

## M6 — Impacts et déformation continue (audit d'ouverture le 2026-12-29)

- [x] **Audit 9, avant tout code** ([ADR-231](../docs/decisions/ADR-231.md), A394) : vision V7 (casse automobile et terrain d'essais de
      choc), V1 à V6 rejouées. Lecture seule, rien n'a été exécuté. CAP-123 à CAP-131 inscrites, CAP-21 précisée.
- **Règles du jalon** : un ADR de frontière par chantier, avant son code ; build et essais ciblés sans le jeu à chaque chantier ; le jeu une seule
  fois, à la recette. `[EFFORT MAX]` se fait en « extra ». Les numéros de version sont réservés dans ADR-232, nulle part ailleurs.
  Choix pris en l'absence de Killian : `local/decisions-m6.md`.
- **Ordre** : 0 et 11 tout de suite ; 1, 2, 4 après 0 ; 3 après 2 ; 5 et 6 après 1 et 4 ; 7 après 2, 4 et 5 ; 8 après 3 et 4 ; 10 après 3, 4 et 5 ;
  9 après 5 et 7 ; 12 après tout. Un chantier part dès que ses dépendances sont sur `master`.

Chantiers :
  - [x] 0. **contrat commun** ([ADR-232](../docs/decisions/ADR-232.md), A395, T-1320 à T-1329) : `ImpactDesc` avec son auteur, en-tête du champ, tampons, IF-04
        figée, `ax-net` (impacts arrondis, empreintes par région), numéros de version de tout M6. Ouvre 1, 2 et 4 une fois sur `master`
  - [x] 1. **compilateur** C-28 (Sonnet ; Opus pour la couture) : régions, poids, ancrages, points d'enveloppe, graphe structurel, grandes pièces
        (CAP-128) ; `max_disp` accordé à R-1211 ; T-800 à T-807 — **fait le 2026-12-29** (ADR-234, A397, T-1330 à T-1339, compilateur 17, conteneur A3D 1.2) :
        pavage sans couture des grandes pièces, réseau structurel à boucles, `max_regions` ; mutation à la main : 36 mutations de règles sur 38 tuées, les 2
        autres équivalentes (gardes redondantes de `seams.rs`) ; aucun GameTest joué ; **à faire plus tard** : l'empreinte macOS aarch64 du compilateur 17 est figée
        d'après la CI (2026-12-29) ; le câblage de `assets.max_deform_bytes` jusqu'à `axion_init` et à la CLI est **fait le 2026-12-30** (ADR-234, précision du jour, T-1336) ; reste la lecture de `DEFM` et `STRC` au chargement natif (chantiers 4 et 5)
  - [x] 2. **impacts** C-41 (Opus) : **fait** ([ADR-235](../docs/decisions/ADR-235.md), A398, T-1340 à T-1359, B-18) : énergie du tick (bilan à 0,5 %
        au pire sur cinq vitesses, de travers et avec rebond), partage entre les deux côtés, indentation, agrégation, appuis sans collider
        (CAP-125), charge lente (CAP-126), auteur, section d'impacts du `SIM_OUT` 25. **Reste** : roue posée sur une tôle qui se déforme
        (R-1053 contre R-1155) → chantier 9 avec CAP-124 ; registre de creux et auteur dans la sauvegarde → chantier 8 ; remise à zéro du
        registre à la réparation → M7 ; coût au plafond de 512 impacts (0,3 à 0,9 ms, machine partagée) à mesurer au calme face au budget de toute la
        chaîne de dommage (1 ms) → chantiers 3 et 12 ; matériaux réels des pièces à faire suivre par C-28 ;
        rien n'a été joué en jeu, à la recette ; D5 non fait
  - [x] 3. **dommage** C-35 (Sonnet) : **fait le 2026-12-29** ([ADR-236](../docs/decisions/ADR-236.md), A399, T-1360 à T-1379, B-18/dommage) : répartition de l'énergie (13.3),
        zones et parents, santé, étapes à hystérésis, propagation, file équitable sous budget, `Entity.hurt` unique (R-705) et 28 sources de Minecraft
        enregistrées par les mods (CAP-40), actions d'étape (CAP-21), cause `axion:damage` (CAP-39), entités et occupants ; schéma 19, `DEFN` 15,
        `SIM_OUT` 26 (répare le 25 du chantier 2, que Java ne lisait pas), ABI 83, `AXION-41`. **Reste** : santé, étapes et cause non sauvegardées ni répliquées
        (chantiers 7 et 8) ; les impacts répartis vont au champ (une copie par tuile touchée) mais `take_ruptures` du champ n'est lu par personne (chantier 9, M7) ;
        D5 (contact au sol de tout `Assembly`) toujours dû au chantier 2 ; rupture, détachement et débris, refusés au schéma 19, attendent M7 ; réglage par part
        de CAP-21, service d'API et écouteur d'étape au chantier 10 ; valeurs de conception (5 000 J par point, 200 J par point par défaut, occlusion 0,5,
        blocage 0,05, 28 sources) non mesurées ; trois GameTests : deux verts à la CI de master (3ca8fbae), `uneExplosionAbimeLAssembly` rouge à l'étape 0 (centre d'explosion pris à la boîte de l'assembly, corrigé sur `fix/m6-c3-explosion`, **à rejouer par la CI**) ; la recette en jeu reste au chantier 12 ; coût du plafond de 512 impacts :
        voir « Mesures » d'ADR-236
  - [x] 4. **champ** C-42 et C-16 (Opus) : noyau, élastique, cinq niveaux, mémoire, `axion-cli deform` ; T-808 à T-822, T-852, T-854, B-19 — **codé le 2026-12-29** (ADR-237, A400, T-1380 à T-1399, ABI 80, noyau 2). `kernel-v2.txt` est rejoué par la CI sur Linux et macOS (run 52931744869, `MATRICE-DETERMINISTE.md`) ; leurs drapeaux ne se lèvent que sur décision de Killian (29/12 : tels quels) ; la déchirure et la lecture des régions compilées sont au 4b
  - [x] 4b. **déchirure et régions compilées** C-42, C-28, C-41, C-74 (Opus) : **codé le 2026-12-29** (ADR-245, A408, T-1540 à T-1549 ; aucun format ne change) : masque des
        cellules `TORN`, fente à `Q-3`, signal `take_ruptures`, `allow_tear`, `<matériau>_torn`, `DEFM` lue avec `PHYS`, `ImpactTarget.cells`. **Restent** : envoyer un choc à
        chaque tuile (`DeformDefinition::touched`, un `seq` par copie) → chantier 3 ; bascule de matériau et masque à l'écran (schéma 2 de `DEFORM_OUT` à réserver) → chantier 6 ;
        régions d'un client sans assembly native → chantiers 6 et 7 ; masque dans l'instantané et la sauvegarde (version 2 à réserver) → chantiers 7 et 8 ; lire
        `take_ruptures`, et un matériau « tôle creuse » (~3e5 Pa) sans quoi une roue ne marque pas une tôle → chantier 9 ; coût au calme → chantier 12
  - [x] 5. **collision déformée** C-45 (Opus) : refit budgété, formes par instance (CAP-123, serveur), corps fixes et menés (CAP-127) ; T-855 à
        T-858, B-21 — **codé le 2026-12-29** (ADR-238, A401, T-1400 à T-1419, ABI 82, opcode 161). Restent : `collider_variants` et les niveaux Q-0, Q-1 de `collider_refit` (après le chantier 3) ; le chantier 3 envoie `REFIT_COLLIDERS` à un changement d'étape ; le monde prédit du client au chantier 7 ; coût au pire cas (B-21 rapide : 9,4 ms au p50 pour 8 refits de 64 convexes dans un tick) tranché le 2026-12-31 : les découpes se partagent entre les workers (A430, T-1743, 2,9 ms sur 8 threads au même banc rapide) ; rien joué en jeu
  - [x] 6. **rendu** C-68 (Sonnet) : pages, variante déformée, normales, repli CPU, LOD, os et morphs ; T-815, T-851, T-853, T-908, T-910 à T-913, B-25 — **codé le 2026-12-29** (ADR-239, A402, T-1420 à T-1434 ; T-1435 réservé, non pris). Côté lecture seul : la variante `DEFORMED` du shader, le pool de pages sales, le LOD, le repli `Q-0`, la déformation CPU du vanilla, les sources d'os `region.*` et `deform.*`, le plafond des morphs. **Restent** : le chantier 4b ou 7 appelle `DeformClient.feed` après chaque `replayDeformation` et émet `SET_DEFORM_LEVEL` / `OBSERVE_DEFORM` depuis `DeformLod` ; le format des morphs demande un numéro de schéma ; le gouverneur de qualité n'est pas branché ; B-25 en jeu et le GLSL compilé par un pilote sont à la recette (chantier 12) ; coût GPU non mesuré
  - [x] 6b. **déchirure à l'écran, format des morphs, rendu branché au champ** C-68, C-42 (Sonnet) : **codé le 2026-12-29** (ADR-246, A409, T-1550 à T-1563 ; `DEFORM_OUT` schéma 2, ABI 85, schéma de definition 22). Masque = bit 0 de l'octet 7 de chaque résidu ; `DEFORMED_TORN` au shader et second lot de triangles au vanilla ; `DeformFeed` (une relecture du natif par tick) ; `SET_DEFORM_LEVEL` et `OBSERVE_DEFORM` émis depuis `DeformLod` ; `deformation.extras.morphs[]` jugé au schéma 22. **Restent** : un client distant sans assemblage natif ne reçoit aucune page → chantier 7 ; masque dans l'instantané → chantiers 7 et 8 ; le rendu des cibles de morph (déplacement de sommets, résolution contre l'asset) ; `DefinitionBuilder` régénéré du schéma 22 (`morph(target, drivenBy)`) ; couleur de sommet, fusion et émission du bord déchiré suivent le matériau d'origine ; GLSL non compilé par un pilote et coût GPU non mesuré (B-25) → chantier 12 ; cadences de redite du niveau (20 ticks) et de la distance (5) à mesurer
  - [x] 7. **réseau et prédiction** (Opus) : impacts, empreintes, instantanés, arrivée en cours, monde prédit refité (CAP-123, client) ; T-821,
        T-823 à T-827, part de T-424 — **codé le 2026-12-29** (ADR-240, A403, T-1440 à T-1458, protocole 42, descripteur 26, instantané version 2). Restent : tout jouer en
        jeu à la recette (T-1459, réservé) ; mesurer la prédiction et le refit du client au calme ; un format « mesh par étape » ; l'élastique provisoire de R-1681 ;
        autoriser des couples de plateformes prouvés égaux par la CI (décision à part, ADR-240 « Écarté »)
  - [x] 8. **sauvegarde et état de départ** (Sonnet) : champ, santé, étapes par nom (CAP-38), épaves (CAP-129) ; T-828, T-431, B-24 — **codé le 2026-12-29** (ADR-241, A404, T-1460 à T-1479, schéma de definition 20, NBT 10, instantané de déformation version 2 partagé avec le chantier 7 ; aucune ABI, aucun protocole, aucun opcode). Fait : champ (déchirures comprises), santé, étapes et énergies (nombre complet) sauvegardés et relus **par nom** ; état de départ `initial_state` (épaves, schéma 20) ; poseur seul ; file vidée avant d'écrire ; creux amorcés depuis le champ relu ; `persistence.max_bytes_per_assembly` appliqué et relevé à 512 Kio (B-24 : région pleine 6 097 o mesurés) ; seules les assemblies actives comptent pour le plafond de cabossage (`set_quiet`) ; journal dans `<monde>/axion/journal` ; sauvegarde plus ancienne (T-1479). **Restent** : compression du champ des assemblies au repos → chantier 12 ; auteur du choc non sauvegardé (dit) ; GameTests `PersistanceChampGameTests` compilés, non joués → recette de M6
  - [x] 9. **ce qui suit la tôle** (Sonnet) : CAP-124, sockets, porte désalignée, `drives_joint`, traînée ; T-950, T-963 — **codé le 2026-12-29** (ADR-242, A405, T-1480 à T-1498 et T-950 ; ABI 86, schéma de definition 21, `DEFN` 16). Un node suit le déplacement plastique de sa tôle, en position seule (siège, vue, feu, capteur, socket, roue, propulseur, surface) ; `deformation.follow` règle ce qui change la conduite (ancrage de roue, poussée, portance, traînée), une roue se grippe (`JAMMED`) au-delà de `vehicle.max_suspension_misalignment` ; R-940 : `carrier_lost` libère les attaches ; R-932 exécutée ; matériau `axion:sheet_metal` (3,0e5 Pa, **non mesuré**). **Restent** : le véhicule d'un autre joueur chez un client sans décalage (chantier 7) ; le repère physique d'une attache ne suit pas la bosse ; détachement, rupture de liaison, débris et T-951 à T-953 → M7 ; valeurs de conception à calibrer en jeu (tôle creuse, gains de traînée) ; trois GameTests (`SuitLaToleGameTests`) écrits, **jamais joués** (recette, chantier 12), et ils supposent que `Entity.hurt` atteigne le champ ; mutation : 67 mutants tués sur 70, les 3 autres équivalents (ADR-242, section Preuve)
      · **2026-12-29, CI de master** : les trois GameTests de c9 rouges (décalage 0, traînée 1) ; cause, correction et essai T-1499 dans ADR-242 (« Précision du 2026-12-29 ») ; rien rejoué en jeu, la CI les rejoue.
      · **2026-12-29, 2e CI de master, puis jeu** : mêmes cinq rouges (c9 : trois ; c8 : `uneEpaveNaitAbimee…`, `uneEpaveRechargee…`). Joués sur le mini PC avec des journaux provisoires : le dommage atteint le champ ; le creux (4 mm, 12 cm de rayon) n'atteint aucun node suiveur (`volant` n'en est pas un), un `hurt` tombe sous le véhicule (bord ancré), et le collider frère du mesh de `siege.gltf` n'a pas de région (T-1590, repli par sous-arbre de la part). Contenu d'essai : `buggy_tole.glb` et son repère `toit`. Les cinq passent en jeu ; la CI à confirmer.
  - [ ] 10. **API, outils, attaches** (Sonnet) : services (CAP-11), écouteurs, `sweep` et `overlap`, transfert de dommage (CAP-15), overlay,
        commandes ; T-895
  - [x] 10. **API, outils, attaches** (Sonnet) : **fait le 2026-12-29** ([ADR-243](../docs/decisions/ADR-243.md), A406, T-1500 à T-1515, T-895, ABI 84 réservée — la version du natif est 85 avec le chantier 6b —, opcodes 169 et 170) : services du dommage (CAP-11) avec ticket, résultat complet et auteur ; écouteur
        qui juge un impact de Java et un facteur par assembly et par tick pour les chocs physiques ; trois multiplicateurs par dimension ; journal des gros dégâts et événements ; `sweep` et `overlap` du monde déformé (CAP-123) ;
        transfert de dommage d'une attache (CAP-15, T-895) ; acteur des attaches et `allowDetach` (D6) ; contact au sol de toute `Assembly` (D5) ; commandes `/axion sim|damage|repair|deform` (pause, pas à pas, budget) ; autorisateur
        de commandes facultatif ; **plus aucune touche dans le moteur** (`InputProvider`, `VehicleKeys` supprimé, touches dans l'addon témoin ; reste la bascule du diagnostic). **Soldé le 2026-12-31** : CAP-21 par part (A432),
        `DeformationView`, étape et tôle déformée dites aux écouteurs, signal « rétablie » (A434) ; `applyVanilla` retiré, `Entity.hurt` fait ce chemin ; overlay : `parts` (ADR-249) ; attaches soudées qui acceptent les boucles : pas dans la fiche (chantier 1, M7) ;
        valeurs de conception (journal 100 000 J, 256 lignes) non mesurées ; **rien joué en jeu**, aucun GameTest
  - [x] 11. **terrain prêt devant l'engin** (Sonnet) : CAP-130, sans dépendance — **fait le 2026-12-29** (ADR-233, A396) : `Assembly.terrainAhead`, T-1310 et T-1311 verts (T-1311 joué à la recette, 2026-12-31)
  - [ ] 12. **recette, mesures, films, guides** : 14.14 (part M6), V7 filmée, `RECONSTRUCT` et `SNAPSHOT`, bancs au calme, grille D7 (R-2394)
        · **En cours le 2026-12-30, sur le mini PC.** GameTests complets : 442 sur 442, au commit `0fbe78da` (deux attaches rouges avant, un test remplaçait le registre du lot par défaut).
        · **Prédiction à deux processus** (36 familles, 100 ms par sens) : deux défauts de M6 trouvés que ni la CI ni les GameTests ne voyaient, et un rouge à instruire. (1) Un client plantait à la déconnexion, `ClientDeformation.reset`, corrigé
          (`cb0ffc04`). (2) À 350 m/s sur terrain neuf, l'engin prédit heurtait un chunk en retard : régression du lot « dix avions » (ADR-197 D4), corrigée (A414, T-1610 à T-1613).
          Ce correctif a cassé la prédiction de tout client distant deux heures durant (`53bc2211`, une clé du serveur lue chez le client), réparé (`1c1da249`, T-1614, CI verte sur toutes les plateformes).
          Rejoué : `v350` 4 passes sur 5 (la cinquième porte la signature de la limite acceptée par Killian, R-649), `v350` sur terrain chargé 3 sur 3, `buggy` vert. (3) `marcheur-pilote` : T-415 à 4 ticks sur une passe,
          rejoué 5 sur 5. Rejoués verts le 2026-12-31 : `choc`, `buggy`, `v250`, `v160` et `loin`, trois passes sur trois.
          **Restent à rejouer** : `eloigne`, `train`, `loin1M`, `echelle`, `recharge`, `energie`, `sol-mixte`, et `choc` en instantanés.
        · **Déformation, premier film des chocs** : aucune bosse ne s'affichait, sur aucun véhicule, depuis le chantier 6. Cinq causes, corrigées ensemble (A415, T-1615 à T-1620) : la tôle du contenu ne gardait aucun creux ; une
          seule région se creusait par choc ; les drapeaux « déformé » et « abîmé » n'étaient jamais posés ; le tampon du rendu annonçait zéro octet ; le rendu effaçait le champ d'une assembly sortie du cadre.
          Creux mesurés au natif à 4, 8, 12, 16 et 20 m/s : 1,2, 5,0, 9,1, 12,8 et 16,5 cm au châssis.
          Deux suites, trouvées aux films suivants : des pointes de tôle au hasard (mémoire du GPU jamais effacée, T-1622), et un creux juste mais invisible faute de sommets dans le modèle :
          la compilation découpe la tôle à la maille du champ (A416, ADR-234 D11, T-1623 à T-1630, compilateur 18). À 12 m/s, 628 sommets dessinés bougent d'un centimètre, contre 94 par les triangles de l'auteur.
          **Choc à deux processus** (`prediction.py --choc`) : réussi, même champ chez le serveur et chez le client distant, creux de 2,5 cm au rendu à 7,3 m/s.
          **Ancrages** (A417, ADR-234 D4, R-594, T-1631, T-1632) : la glissière ne pliait jamais. Une face entière était ancrée dès que la boîte d'une voisine l'effleurait ; 86 régions sur 310 étaient figées, aucune
          désormais. Au natif, la glissière garde 3,5 cm au dessin à 6 m/s, 6,9 à 12 et 7,7 à 20.
          Le capot du buggy reste plat : il est soudé sur tout son pourtour, et un bord soudé ne bouge pas (CDC 5.21). Le capot qui cède vient avec les ruptures (M7).
          **Ce que M6 devait aux jalons d'avant** (A418, T-1633 à T-1635) : une animation `stage:` n'était jamais tirée, la qualité de la déformation ne se réglait pas, le budget GPU ne comptait pas le champ. Fait.
          **Clés de definition acceptées et jamais lues** (A419, T-1636 à T-1644) : `deformation.enabled`, `min_quality` et `extras.bones`, drapeaux `no_deform` et `hide_when_destroyed`, `parts[].meshes` et
          `parts[].collider_variants` s'exécutent (ABI 88, `DEFN` 17, schéma 22). Une clé qui attend M7, M8 ou M9 se dit au chargement, et T-1643 refuse toute clé que rien ne lit.
          **Cibles de forme** (A421, ADR-247, R-1261, T-956, T-1700 à T-1709) : lues du glTF, portées par `MORF`, dessinées par les deux moteurs de rendu. Compilateur 19, conteneur 1.3.
          **Raideur, élasticité, file de pages, collider d'asset entier** (A423) : deux clés de matériau jamais lues le sont, les pages du champ ne s'affament plus, une porte sans collider propre se creuse.
          **Écrasement** (A424, ADR-248, R-1054, T-1711 à T-1717) : une plaque légère sous un engin ne se creuse plus sans fin, n'est plus éjectée par une chenille et passe toute la charge à ce qui la porte ; une pièce
          coincée s'endort (FM-22 étendu) ; une pièce tombée dans le vide n'emporte plus l'origine de l'assembly ; un engin garé laisse son chunk se décharger. Suite native : 2 409 essais verts.
          **B-25 joué** (A429, T-910, T-1435) : une tôle intacte ou réparée se dessine au prix d'une tôle rigide ; fiche `docs/mesures/B-25-cout-gpu-tole-deformee-2026-12-31.md`.
          **Couverture des essais de M6** (relevé du 2026-12-31) : complète. Reportés à M7 par le CDC : la réparation de 808b, la rupture de 838, `break_joint`, `detach_part` et `spawn_debris` de 845.
          **Ce que la tôle emporte, chez tous** (A425) : siège, vue et repère d'un engin cabossé se déplacent aussi chez un client, le conducteur d'un serveur distant prédit une roue grippée, une région rompue
          redonne sa rupture après une sauvegarde et chez un client qui arrive plus tard. Huit sabotages, huit tués.
          **Relecture des promesses faites à M6** (A426, T-1721, T-1736, T-1737) : le calque `network` dit les écarts de champ ; une tôle réparée sous sa charge plie de nouveau ; un feu ou un cactus abîme la pièce
          qu'il touche, ce qu'aucun bloc du monde ne faisait. T-829 et T-903 ont leur essai. L'écouteur de réparation, qui refuse ou laisse passer, part à **M7** avec `repair_rule` (ADR-174).
          **Champ au repos** (A428, T-1739 à T-1742) : l'élastique revenu à zéro et la tôle réparée ne coûtent plus rien au rendu ; une bosse réparée de loin ne réapparaît pas ; les grilles des overlays ne prennent
          que le reste du budget de segments.
          **Vitesses à l'échelle des distances et état gardé à la sortie de zone** (A420, T-1646 à T-1648) : codé, essais sans jeu verts ; Java seul.
          **Qualité et cœurs** (A430, A431, T-820c, T-1743) : les découpes des colliders cabossés se partagent entre les cœurs ; un serveur peut envoyer la déformation par instantanés à tous.
          **Dégâts aux entités, par part** (A432, CAP-21, T-1744, ABI 90) ; **coutures des grandes pièces** (A433, CAP-128, R-2282, T-1745, compilateur 20) : écrites depuis A397, personne ne les lisait.
          **La tôle par l'API** (A434, CAP-11, R-2283, T-1746 à T-1748) : `Assembly.deformation()` lit et redresse, `stageChanged`, `deformed` et `restored` se disent ; `/axion deform reset` prévient les joueurs.
          **Un engin laissé derrière soi garde sa tôle** (A435, R-2284, T-1749, T-1750) : un tronçon déchargé rendait le champ et la santé de la dernière sauvegarde automatique ; trouvé en relisant la dette. Rouge sans le correctif (creux de 6,3 cm perdu, santé 57 % revenue à 100 %), vert avec.
          **Le poseur se lit** (A435, T-1751) : `Assembly.placer()`. **Textes périmés** de neuf ADR et de CAP-39 remis au présent. L'élastique provisoire de R-1681 va à M7 avec CAP-131. Douze sabotages d'A432 à A434, douze tués.
          **Physique vendorisée** (P11) : la suite de Rapier passe sur les fichiers modifiés, aucun échec ; ignorés par leurs auteurs : 15 exemples de documentation et 6 essais de durée ou de longue marche, à jouer à la main.
          **Le harnais de bancs mesure à pleine vitesse** (A436, R-2285, T-1752) : Windows bridait un banc sans fenêtre sous la moitié de sa fréquence ; `HARNESS_VERSION` 2. **L'essai de l'énergie attend la
          prédiction** avant de mettre le contact : un engin garé dort, et le monde prédit s'ouvrait jusqu'à une seconde après, parfois au tick même de la bascule.
          **Le film de la casse a trouvé deux défauts**, reproduits en rouge puis corrigés. **Les faces cachées d'un engin** (A438, ADR-202 D7, P12, T-1755 à T-1757) : ce qui frôlait
          un engin fait de plusieurs colliders butait entre ses pièces et poussait la tôle le long d'elle-même. **La réouverture à cheval sur deux chunks** (A437, R-644, ABI 91, T-1753,
          T-1754) : l'engin naissait dans le mur posé à la place du chunk voisin. `axion-cli deform` dit pourquoi un impact trop faible ne plie rien.
          **Le film retourné en a trouvé d'autres.** **La simulation finit avec son serveur** (A439, ADR-251, R-2286, ABI 92, T-1758 à T-1760, T-1764) : en solo, un engin rouvert naissait sur son propre
          fantôme ; un serveur dédié arrêté proprement perdait la tôle depuis la dernière sauvegarde automatique. **Une charge tenue plie la tôle, un raclage l'use** (A440, ADR-252, R-2287, R-2288,
          T-1761 à T-1763). **Le fluide se lit sans attendre un chunk** (A441, R-2289, T-1765, T-1768) : une hélice, ou un engin de plus de deux chunks de portée, arrêtait le serveur le temps d'en générer un.
          **`/axion damage hit` et l'exemple du guide** échouaient depuis toujours (A442, T-1766, T-1767).
          **Une boîte automatique qui patine garde son rapport** (A443, ADR-159, R-2290, T-1769) : le char du film restait accroché à la voiture qu'il écrasait, sa boîte coupait le couple sans fin.
          **T-1199 qui figeait par moments à la CI** : les chats de Minecraft, qui apparaissaient dans le monde d'essai (ADR-212, `MondeDesGameTests`). **À vérifier** : un passager assis à plus de deux chunks
          du centre d'un très long engin, au-dessus d'un chunk en route, ferait attendre le serveur de la même façon (R-649 ne regarde que le centre).
        · Restent : bancs normatifs sur le natif final (B-18, B-19, B-21), dossier de clôture (ADR-250).
- [ ] **Décisions de Killian sur l'audit global (2026-12-29, 240 questions)** : les réponses recommandées sont prises telles quelles ; les écarts et leurs notes sont dans
      `local/audit-global/reponses.md`. Ce qui s'ajoute ou se retire :
      **Retiré ou laissé au moddeur** : craft et obtention en survie, reprise d'un véhicule posé (API seulement), propriété et clés, atelier, geste de réparation (API et
      commande seulement), casse de blocs par un véhicule, créatures, modération des noms, assistant de premier lancement, sons de base, copie automatique avant conversion
      d'un monde, réglage à chaud autre que `reload`, régler en conduisant, accroupi en vol, deuxième jeu de touches fourni par le moteur (le moddeur définit les touches).
      **Dates** : reprise et casse d'un véhicule posé à M10 ; stabilité de l'API tout à la 1.0 ; sons et étincelles des accidents attendent M8 et M9b ; autre version de Minecraft
      après la 1.0 ; essai de longue durée une seule fois avant la 1.0.
      **Permissions des commandes** : un adaptateur facultatif vers un mod de rangs, repli sur les permissions de Forge, jamais de dépendance obligatoire.
      **Chantier 10 (API)** : un écouteur de dégâts qui peut refuser ou réduire ; coût de réparation et pièce par pièce déclarés par le contenu.
      **Touches (précisé par Killian le 2026-12-29)** : le moteur n'enregistre aucune touche. Un moddeur ajoute ses `KeyMapping` en Java, comme dans tout mod, et les lie à une
      API d'entrées côté client (commandes, rapport de vitesse, assiette, mode et recentrage de la visée, caméra libre). À faire au chantier 10 : cette API publique, puis retirer du
      moteur `VehicleKeys` (les 16 commandes, les vitesses, les touches de visée) et les déplacer dans l'addon témoin, qui montre le câblage ; la bascule du diagnostic reste à trancher.
      **Feu (Killian, 2026-12-29)** : une vraie règle de combustion d'un véhicule (propagation, dégâts de feu), à M9b, en plus des briques ; la touche de bascule du diagnostic reste dans
      le moteur (outil, sans touche par défaut), seule touche enregistrée par AXION ; le mod se distribue par GitHub (versions), Modrinth et CurseForge.
      **Objectifs chiffrés (profils)** : petit serveur 50 joueurs et 50 mods (mini PC), gros serveur dédié 350 mods et 100 à 300 joueurs ou plus, solo d'environ 310 mods ;
      vue lointaine légère et distance de vue réglable au-delà de 96 blocs.
      **Déformation d'une plateforme à l'autre (Killian, 2026-12-29)** : le creux n'a pas à être identique au bit près entre plateformes ; il doit se voir quoi qu'il arrive. M6 ne se bloque donc sur aucune
      preuve croisée Windows/Linux/macOS de la déformation (`validated:false` du noyau 2 restent tels quels, la CI rejoue sans en faire une condition) ; le serveur et un client de plateformes différentes retombent
      sur `SNAPSHOT` par le mécanisme d'empreintes du chantier 7, déjà prévu.
      **Vitesse reprise après l'attente d'un chunk (demande d'usage, 2026-12-29)** : `ImposedVelocity.linear` ne garde la demande d'un mod que si sa composante horizontale atteint `TerrainGuard.MIN_SPEED` ; une
      demande purement verticale (un engin qui arrive et reçoit `(0, -35, 0)`) retombe sur la course gardée, donc zéro. Rien ne justifie de la perdre : la garde ne regarde que le cap horizontal vers un chunk absent.
      [x] **Fait le 2026-12-29** (branche `fix/vitesse-verticale`, ADR-212 précision du 2026-12-29 (suite), A391 précisé, R-649, T-1290) : la composante verticale demandée, finie et non nulle, est gardée avec
      l'horizontale d'avant ; `ImposedVelocity.linear` rend `kept` lui-même quand rien ne compte (l'identité que lit `TrajectoryRuntime.asked`) ; essais sans jeu dans `ImposedVelocityTest`. **Non traité** :
      une demande seulement verticale reçue quand R-648 arrêtait aussi l'engin au même tick reste perdue (l'engin repart de l'arrêt). **Non joué en jeu** : l'arrivée d'un engin avec la vitesse rendue.
      **À faire avant la recette de M6** (petits lots, hors chemin critique) : lot « zéro essai instable » (la grande roue : faite le 2026-12-29, voir plus bas ; restent déclarés instables, non instruits : `unGroupeTiersNeHeurteQueCeQueSonFichierNomme` (ADR-192, cause inconnue, trois passages verts au commit où il avait échoué), le pas prédit lent du sous-marin sur le mini PC (T-415, 1 passe sur 20) et les acquittements de `DEPART` d'un engin endormi) ; ~~instruire l'objet anguleux rapide qui traverse un
      sol d'un bloc~~ (fait le 2026-12-30, ADR-202 D6, A413, T-1600 à T-1605) ; mesurer dix avions groupés puis corriger ; écrire les deux garanties de vitesse du moteur sans essai ; campagne de mesures des valeurs de départ jamais
      mesurées ; débit réseau d'une scène à dix véhicules ; prédiction mesurée au calme avant celle du chantier 7 ; lot d'essais avion et remorque ; braquage du buggy et de ses
      variantes ; pages publiques dépassées ; plafond de la taille sauvegardée (chantier 8) ; régime de l'hélice affiché (natif de M6).
      **Lot du 2026-12-30** (branche `fix/pages-helice-plafond`, commits locaux, non poussés) : **pages publiques dépassées : faites** (page d'accueil du dépôt, feuille de route, accueil des guides, guides des véhicules, des plateaux, de l'API, de la physique et du rendu,
      en français et en anglais ; contrôle de CI `tools/ci/check_etat_docs.py`, qui échoue quand le jalon courant ou le protocole réseau redevient faux dans ces pages : à chaque changement de jalon, mettre à jour « Jalon courant » ici **et** ces pages) ;
      **plafond de la taille sauvegardée : fait** (`assets.max_deform_bytes` câblé jusqu'à l'import, ADR-234 précision ; `persistence.max_bytes_per_assembly` mesuré par un essai, qui prouve une écriture en entier, dite une fois, jamais tronquée, ADR-241 précision, `E-1750`, ligne `E-6002` renvoyée à `E-1750`) ;
      **régime de l'hélice affiché : fait le 2026-12-30** par le lot suivant (branche `fix/regime-helice`, A412 : `SIM_OUT` 27, ABI 87, descripteur 27, `AXION-43`, T-1593 à T-1599 ; amendement A411 inscrit pour les tuiles des corps en mouvement). **Non joué en jeu** : à la recette de M6, regarder la jauge du sous-marin d'exemple depuis le siège et depuis un second client.
      · **Régime de l'hélice (`thruster.<n>.rpm`), fait (A412) ; le pas à pas d'avant le lot** : le natif tient la vitesse de l'arbre (`vehicle.shaft.speed`, `ax-physics/src/world/vehicles.rs`, déjà dans l'état sauvegardé du bloc natif) mais ne la rapporte pas. Pas à pas : (1) `ThrusterReport` (`ax-model/src/dm/vehicle.rs`, 20 octets) gagne le régime
      de son arbre, en tr/min, par `vehicle_reports`/`thruster_reports` ; (2) `ThrusterReport.java` le décode ; (3) `AxionEntity` le retient avec la poussée ; (4) la source `thruster.<n>.rpm` s'ajoute à `SchemaOne` (sources `thruster`, `added` au schéma 18) et à `ProceduralTracks` (`Source.THRUSTER_RPM`) ;
      (5) la réplication : `AssemblyState.Vehicle` et la trame de mouvement ne portent que les niveaux, un client qui ne conduit pas l'engin lirait zéro, donc un descripteur de snapshot et un protocole de plus. **Numéros à réserver (aucun ne l'est)** : `SIM_OUT` (ou l'emploi des deux octets réservés de `ThrusterReport`, sans changer sa taille), descripteur, protocole, amendement et essais.
      Les deux octets réservés de `ThrusterReport` pourraient porter un `i16` en tr/min sans nouvelle section ; un rotor en autorotation (moteur coupé) a un arbre libre dont la vitesse ne se lit que là. Le tableau de bord d'un avion montre aujourd'hui `engine.rpm` seulement.
      [x] **Fait le 2026-12-30** (branche `fix/avions-remorque`, sans push) : **dix avions groupés** (mesuré par dénombrement, expliqué,
      corrigé : ADR-197, précision du jour, `WorldTileFlotteRapideTest`) ; **lot d'essais avion et remorque** au natif
      (`crates/ax-physics/tests/combinaisons_air_remorque.rs` : planeur remorqué par une corde, nacelle pendue à un ballon, voiture
      qui tire une remorque à roues, en ligne droite et en courbe ; le véhicule au levier qui remorque, la moto à pièces articulées et le
      passager debout sur un marcheur ne sont pas faits) ; **braquage du buggy et de ses variantes** (voir plus bas).
      **À faire à la recette de M6, au calme** (rien n'a été mesuré en millisecondes, machine partagée) : (1) le coût d'une tuile de plaine
      sur le thread du serveur et le tick d'un lot de dix avions à 55 m/s (71 tuiles au pire dans un tick, d'après le dénombrement) ;
      (2) `cargo run --release -p ax-physics --example charge_air` à 10 véhicules, le pas natif de dix avions ; (3) la scène des dix avions
      de front en jeu (un lot à eux, leçon du 2026-12-24) : plus de roue sous le sol, `axion.world.tiles_pending`, et le « retard de
      518 ticks » d'ADR-223, que le dénombrement ne reproduit pas ; (4) le film du buggy qui braque et dont les roues suivent la
      suspension ; (5) le planeur remorqué, la nacelle sous un ballon et la voiture à remorque dans le vrai jeu (les essais natifs
      ne disent rien du rendu ni de l'entité) ; (6) le numéro d'amendement du CDC pour la précision d'ADR-197 (fiche 5.30 étape 4, R-644) :
      aucun n'était réservé à ce lot.
- [x] **Rouge intermittent de la grande roue, instruit et corrigé le 2026-12-29 (lot « zéro essai instable », branche `fix/essais-instables`, ADR-216 précision du jour)** : GameTest `t975_laGrandeRoueDemarreEtSArrete` (batch `adr216_exemples`), CI du
      2026-12-29 sur `77abd709` (commit de documentation seule) : « à l'arrêt, la roue ne tourne pas », vitesse lue 0,0218 rad/s pour un seuil
      de 0,02, 40 ticks après la pose ; rejoué dans la foulée sur le même commit, vert (GameTests et job macOS). Cause non établie (réglage
      lent de la roue chargée, ou dérive du moteur à consigne nulle). À faire : rejouer l'essai dix fois dans un même lot avec un témoin
      saboté (méthode de la base de connaissances), lire une passe rouge, et ne jamais élargir le seuil.
      **Cause établie, ni l'une ni l'autre des deux pistes** : quatre itérations de solveur laissent la chaîne raide (roue de 1,5 t, quatre nacelles, socle de 8 t, moteur rigide qui tient
      la position) trembler à 0,008 rad/s efficaces, sans s'endormir ; douze copies dans un lot : onze lectures sur 852 à 0,02 ou plus, témoin saboté rouge à chaque tick ; masses, couples
      et freins sans effet, huit itérations : 0,0017 et la roue s'endort. **Corrigé dans le moteur** : les corps d'une chaîne à moteur (couplages compris) tiennent au moins huit itérations
      (`PhysicsConfig::motor_chain_iterations`), ôtées au palier 1 de la dégradation ; seuil de 0,02 et assertion intacts ; essais natifs `joint_chain_iterations` (témoin sans correctif
      rouge) et GameTests `t975_laGrandeRoueArreteeNeTremblePas1` à `6`. Non mesuré : le coût sur un monde chargé de chaînes à moteur ; non joués : la suite complète des GameTests et la CI.
- [ ] Capacités de M6 : CAP-21 ; parts de CAP-11, 15, 36, 38, 39, 40, 53 ; CAP-123 à CAP-130 (jalons confirmés par Killian le 2026-12-31, A444). CAP-131 va en M7. Toutes écrites tenues à l'annexe A.7 au 2026-12-31 ; à relire au dossier de clôture.
- [ ] **Demandes d'une session d'usage (2026-12-29), évaluées, aucune livrée** — jalons choisis par AXION selon sa propre logique, jamais avancés ni déplacés pour une demande (Killian, 2026-12-29), à confirmer à l'audit de chaque jalon :
      - D5 : lecture du contact au sol sur toute `Assembly` (pas seulement le genre `vehicle`) → **fait au chantier 10 de M6** (`Assembly#touchingGround`, ADR-243 D13).
      - D6 : `AttachmentListener` (@Experimental) : signal « rétablie » au rechargement, joueur auteur passé à `allow`/`attached`/`detached`,
        `allow` à la détache → **fait au chantier 10 de M6** (ADR-243 D9 : l'acteur et `allowDetach`) ; le signal « rétablie » : fait le 2026-12-31 (`AttachmentListener.restored`, A434).
      - D14 : réveiller les assemblies quand leur gravité change (`setEnvironment`, pose et retrait de zone) → M13, avec le reste de
        l'environnement ; jamais avancé sur demande (règle de Killian, 2026-12-29).
      - D11 (gravité centrée en 1/r², lue par `VehicleView.environment()`), D12 (air par points hauteur/densité, probablement ABI), D13 (plafond de
        zones réglable ; zone accrochée à un assembly « sauf lui »), D15 (poser un champ sans remplacer ceux des autres mods : règle de composition par
        champ à trancher, modèle « par cause » de `forceMaxSpeed`) → M13, avec CAP-63, 66, 70 ; à trancher à l'audit d'ouverture de M13.
      - D17 : zone d'environnement dont les conditions varient selon le point (points interpolés ou fonction du repère local, au lieu d'une valeur unique par champ) → même famille que D11/D12 : M13, à trancher à l'audit d'ouverture, sans engagement ; jamais avancé sur demande (2026-12-30).
      - D18 : `physics.linear_damping` freine aussi sans air, et un mod ne peut ni le lire ni le régler → même famille que D12 : M13, à trancher à l'audit d'ouverture, sans engagement (2026-12-30).
      - D19 : une force qui dépend de la place, constante sur les sous-pas d'un tick → le champ radial de D11 (M13, CAP-66) s'évaluera dans le natif à chaque sous-pas ; lire `sim.fixed_dt` et `velocity_iterations` par
        l'API : même audit, sans engagement (2026-12-30).
      - D20 : un engin sans pilote arrêté par un chunk pas prêt repart sans sa vitesse → cause non établie (R-648 repart de l'arrêt par construction, R-649 rend la vitesse) ; relevés attendus de la session d'usage (2026-12-30).
- [ ] **Reprise (arrêt demandé par Killian le 2027-01-02 à 6 h)** — `62d9b5db` sur `master` : A448 (dureté d'une tôle jusqu'à 1e4 Pa), A449 (limite des pièces très légères sous un
      engin) et le film de la casse. Joué sur la machine avant de pousser : essais natifs, `gradlew build`, lints, 467 GameTests sur 467. CI GitHub lancée au moment de l'arrêt, **pas encore lue**. Films de M6 livrés :
      chocs (2027-01-01) et casse (2027-01-02), tous deux avec une berline réelle. Reste, dans l'ordre :
      1. lire la CI de `62d9b5db` et la publication du snapshot, puis prévenir la session d'usage (borne de dureté, limite de 1 pour 1 000) ;
      2. bancs normatifs B-21, B-18 et B-19 sur le commit final, machine libre, **après avoir prévenu Killian** ; les archiver dans `docs/mesures/`, puis ADR-235, 237, 238 et `benchmarks/README.md` ;
      3. finir ADR-250 (coût, avis, B-19, recette) et demander à Killian de prononcer M6 ;
      4. retirer la copie de travail `AXIONENGINE-wt-casse` et faire le ménage de `local/`.
- [ ] Definition of Done : prononcée par Killian seul.

---

## Jalons suivants

Fiches complètes : `sed -n '7180,7319p' docs/spec/AXIONENGINE_Cahier_des_Charges_v1.0.md`

- [x] **M1** Assets, noyau déterministe, jobs — C-12, C-15, C-16, C-20, C-21, C-22, C-24, C-71
      · les huit composants sont faits ; l'acceptance attend le fuzzing et la CI
- [x] **M2** Scene graph, cache, optimizer, entité, API — C-23, C-25, C-27, C-30, C-50, C-70, C-72, C-74
- [x] **M3** Physique et premier rendu — C-31, C-32, C-38, C-39, C-40, C-60..C-63, C-67, C-26
- [x] **M4** Réseau, animation, culling/LOD, joints, persistance — C-34, C-37, C-51, C-52, C-64, C-65, C-66 —
      **prononcé par Killian le 2026-11-05** (ADR-146, « Prononcé de M4 »)
- [x] **M5** Véhicules, sièges, attaches, gouverneur, overlay — C-33, C-48, C-53, C-73, C-77 —
      **prononcé par Killian le 2026-12-12** (ADR-160, « Prononcé de M5 »)
      · reprend l'étape 14 côté serveur (C-30), avec C-48 et C-53 (ADR-156 D6)
- [x] **M5b** (prononcé par Killian le 2026-12-29, ADR-227) Véhicules hors roues — C-33 : bateaux, avions, hélicoptères, deux-roues, rails (CAP-17 à CAP-19) ;
      chenilles, sous-marins, plus léger que l'air, marcheurs, entrées progressives (CAP-60 à CAP-64, A22) ;
      scindé de M5 par Killian le 2026-11-10 (CDC 37.2, amendement A5)
      · joints commandés, surface mobile (CAP-77, CAP-78, A52), précisions de CAP-11 et CAP-34 ; CAP-79 à CAP-83
        (A87 ; jalon confirmé, A88)
- [ ] **M6** Impacts et déformation continue *(jalon central)* — C-28, C-35, C-41, C-42, C-45, C-68 — ouvert le 2026-12-29, voir sa section
      · **`[EFFORT MAX]`** sur tout le jalon, prévenir avant de commencer
- [ ] **M7** Structure, rupture, détachement, réparation — C-43, C-44, C-46
      · à trancher à l'audit d'ouverture : le sort d'une pièce tombée dans le vide (éveillée et suivie sans fin aujourd'hui) ; `max_strain` et `fracture_energy` des matériaux ; le capot qui cède
      · `axion-cli replay` et `debug.record_incidents` (C-74, R-2160, CDC 28.6), dont l'option existe et n'enregistre rien : à M11 (Killian, 2026-12-31, A444)
- [ ] **M8** Particules unifiées — C-36
- [ ] **M9** Rendu avancé — C-69, C-80..C-83, C-75, C-47
      · **CAP-59** : l'addon Blender (C-75) naît pilotable par un agent via un plugin MCP (BlenderMCP ou autre) —
        chaque action une opération Python documentée, sans clic ni fenêtre modale, testée sans interface
- [ ] **M10** Blocs, items, bout en bout — C-54, C-55, T-970/T-971
      · **CAP-57** armure à modèle AXION, GLB obligatoire, aux os du porteur (mannequin CAP-56), à la place du rendu
        de l'armure vanilla ; **CAP-58** rendu HD des items et armures existants (Minecraft, autres mods) par
        données — outils, armes, armures, en main, inventaire, sol, cadre (Killian, 2026-11-14) ; **CAP-59** dans
        l'addon Blender, réglage et aperçu de ces affichages à la façon de Blockbench (main, inventaire, tête, sol,
        cadre), exportés dans le GLB
- [ ] **M11** Compatibilité, coexistence, durcissement — C-76, testmod, fuzzing
      · CAP-57 et CAP-58 face aux autres mods : rendus d'armure ou du joueur tiers, items déjà rendus par leur mod,
        deux addons qui remplacent le même objet, packs de ressources, shaderpacks — dans la matrice
- [ ] **M12** Optimisation client et serveur — TPS, FPS, RAM mesurés ; plafonds de R-190 relevés sur mesure
      (CAP-72 à CAP-75 ; ADR-172, amendement A22, 2026-11-18). Y entre aussi la **poussée prédite** (décision du
      2026-12-09 ; avec elle le choc prédit contre un proxy cinématique, C-33)
- [ ] **M13** Espace — six degrés de liberté, gravité par zone et apesanteur, étagement, amarrage, grands vaisseaux
      habitables, du sol à l'espace (CAP-65 à CAP-71, CAP-115 ; ADR-172, A22 ; ADR-221, A117). Le monde spatial est un
      mod à part, plus tard, sur l'API d'AXION
- [ ] **M14** Release 1.0.0, après tout le reste — documentation, benchmarks B-01..B-30, SBOM, packaging (ADR-221, A117,
      2026-12-17 ; un texte daté de A50 à A116 qui dit « M13 » pour la Release, ou « M14 » pour l'espace, la désigne ainsi)

Règles de jalon (R-2390..R-2393) : chaque jalon se termine par un **JAR
installable et jouable**, préserve intégralement les jalons précédents, et voit
ses critères vérifiés **mécaniquement**.

---

## Dette et points ouverts

- [x] **T-465 rouge par moments à la CI GitHub** (`unVehiculePiloteChargeDevantLui`, C-38, R-640, R-648 ; cause trouvée le
      2026-12-24, amendement A350). La garde de R-648 arrêtait le véhicule voulu devant (504, 500) et l'essai, un coup de
      marteau sans pédale, ne le relançait pas. Reproduit à la décimale sur le mini PC à deux processeurs partagés (4 rouges
      sur 6), corrigé côté essai (conducteur d'essai), T-1106 juge l'arrêt puis la reprise sur un chunk qui tarde. Ouvert,
      pas traité : (1) ce qui ralentit la génération sur le runner de la CI n'est pas établi (l'artefact rouge date d'avant
      `ReleveDuVol`) ; (2) le planificateur compte une colonne déjà prête dans les `requests_per_tick`, ce qui retarde de ~4
      ticks la première colonne neuve d'un véhicule rapide (mesuré, non corrigé : hors périmètre) ; (3) au premier rouge de T-465
      ou de T-1106 à la CI, lire la ligne « T-465 : véhicule arrêté à x = » du journal de `test-gametest`.

- [x] **Le disque et le build Rust** (ADR-224, 2026-12-25). Un `target` neuf pesait 11,0 Go (6,6 Go de `.pdb`, 2,3 Go d'incrémental) et se construisait en 188 s ; `[profile.dev] debug = "line-tables-only"` le ramène à 4,4 Go et 156 s (rebuild après édition 35 → 19 s), mêmes 2 182 tests aux mêmes résultats. `tools/maintenance/menage-target.ps1` (essai à blanc, journal, protections) est livré, essayé sur un arbre factice et à blanc sur les deux machines.
      Ouvert, pas traité : (1) la tâche planifiée quotidienne, sur le PC fixe et sur le mini PC, et la règle qui l'annonce dans les instructions globales : à Killian ; (2) sccache non installé donc non mesuré (téléchargement : accord de Killian) ; (3) `debug = 0`, `[profile.dev.package."*"] debug = 0` et `CARGO_INCREMENTAL=0` non appliqués (voir ADR-224, D3 et D4) ; (4) le `target` de 21,9 Go du clone principal du mini PC est dans un projet actif : le ménage le garde, c'est à la session qui y travaille de décider.
- [x] **Un monde fermé en cours de partie n'était jamais ramassé dès qu'un engin y avait roulé** (signalé le 2026-12-24 par
      un mod de dimensions éphémères ; corrigé le 2026-12-25, ADR-226, amendement A368, R-2411, T-1201 à T-1203). Le registre
      des corps du pont, l'index des assemblies, la file de création et les portages gardaient l'entité, donc le monde, que
      `EntityLeaveLevelEvent` ne retirait pas à la fermeture. `LevelEvent.Unload` les vide. Douze essais d'engin rouges
      (plus de 20 s), tous verts ensuite en ~140 ms ; le témoin sans engin est ramassé en ~130 ms. Ouvert, pas traité :
      (1) le client (`ClientLevel`, caches de rendu, de prédiction, de proxies) n'est pas jugé ; (2) un seul joueur par
      engin, un seul monde ; (3) la CI jouera `axion_fuite` avec le passage complet, à surveiller à son premier rouge ;
      (4) `tools/diag/TasDeFuite.java` lit une copie du tas : le premier réflexe à la prochaine fuite sans chemin.

À traiter le moment venu, pas oubliés :

- [x] **Les roues des buggys d'exemple tournaient à l'envers à l'image** (relevé le 2026-12-11, par lecture ; corrigé
      le même jour, amendement A85). Cause : les définitions, pas le moteur ni le modèle. `spin_angle` croît à la marche
      avant, une rotation positive autour de +X recule le haut de la roue pour un avant en -Z, et la convention n'était
      écrite nulle part : le CDC (18.3 et A.4) la dit désormais. Six fichiers portent `"scale": -1.0` sur leurs quatre
      pistes (`example/buggy.json`, `diesel_buggy`, `electric_buggy`, `hybrid_buggy`, et `remorque.json` et
      `remorqueuse.json` de `content/test`, qui copiaient le buggy). `VehiculesDuDepotTest` balaie toutes les
      définitions du dépôt, calcule la rotation que chaque piste donne et exige que le haut de la roue parte vers -Z.
      Vu à l'image le 2026-12-12 (`./gradlew runFilmBuggys -PfilmTemoin=<definition>`, film
      `local/films/2026-12-12_buggys_exemple.mp4`) : avant, le repère tourne dans le sens inverse des aiguilles ; après,
      dans le sens des aiguilles d'une montre, le véhicule allant vers la droite de l'image.
- [x] **Ces mêmes buggys ne se montaient pas au clic droit** (même relevé ; confirmé par quatre GameTests rouges
      « le clic sur le flanc n'assoit pas : PASS », verts après correctif) : le node du siège n'a pas de collider et
      aucun ancêtre de `chassis_collider` ne portait de siège. Une interaction `sit` sur `chassis` les monte ; le buggy
      d'exemple portait la sienne sur `siege_conducteur`, inatteignable ; les trois de l'addon n'en avaient pas.
- [x] **Le capot du buggy d'exemple ne reçoit aucun clic** (trouvé en vérifiant le défaut précédent) : `capot_collider`
      est tout entier dans l'enveloppe convexe de `chassis_collider` (marge d'au moins 1,2 cm), le rayon du serveur
      touche le châssis d'abord. Avant le correctif, un clic sur le capot ne faisait rien (PASS) ; après, il assoit le
      joueur (CONSUME, mesuré en GameTest). `capot_touche` n'est donc pas atteignable au clic capot fermé et le guide
      `ecouter` ne le dit plus. Pour qu'il le soit : un collider de capot qui dépasse l'enveloppe du châssis (modèle),
      ou un clic qui choisit le plus petit collider touché (moteur). Décidé par Killian le 2026-12-12 : capot tel quel,
      la limite est écrite aux guides `vehicule`.
- [x] **Un joueur assis garde son orientation de corps** (vu au film des buggys, 2026-12-12) : le passager du buggy
      reste tourné vers l'endroit où il visait avant de monter (ici le flanc, donc de côté par rapport au véhicule),
      vu de l'extérieur. À examiner : suivre l'orientation du siège, ou la borner. Non chiffré.
      **Corrigé le 2026-12-17** pour un siège assis (`7d180c32`, ADR-209 tranche 5, T-466) : le corps prend le lacet du
      siège ; debout, il garde son écart, à dessein.
- [x] **Le buggy d'exemple n'a ni piste `steer_angle` ni piste `compression`** : ses roues avant ne braquent pas et ses
      roues ne s'enfoncent pas à l'image. Hors du périmètre des deux défauts ci-dessus.
      **Corrigé le 2026-12-30** (branche `fix/avions-remorque`) : le buggy d'exemple et ses trois variantes de l'addon témoin portent,
      pour chaque roue, la piste de compression (translation en y, échelle `max_travel`), pour les deux roues avant celle du
      braquage (rotation en y, échelle −1) déclarée avant la rotation de roue ; la moto, qui avait le même défaut (suspension
      sans piste), a ses deux pistes de compression. `VehiculesDuDepotTest` exige les pistes de tout exemple du dépôt et dessine la
      pose (braquée à droite : l'avant de la roue va vers +X, l'essieu reste horizontal ; mi-course : la roue monte de la moitié de
      `max_travel`). **Non joué en jeu** : le film du buggy qui braque et sous suspension reste à faire à la recette.
- [x] **Le sens des roues se voyait mal sur le modèle livré** (solides de révolution lisses). Décidé par Killian le
      2026-12-12 : un repère sur les roues. `tools/assets/buggy_repere.py` pose une barre claire, du moyeu à la bande de
      roulement, sur la face extérieure des quatre roues de `example/buggy.glb` (les trois buggys de l'addon témoin et
      les definitions d'essai du buggy l'ont avec) ; `vehicule_engrenage.glb`, qui en dérive, est régénéré. Le modèle et
      la definition `test/buggy_marque`, devenus des doublons, sont retirés : `runFilmBuggys` filme
      `axion:example/buggy`. `VehiculesDuDepotTest` exige le repère sur chaque roue (rouge puis vert).

- [ ] **Nom de l'artefact de release.** Le critère final attend
      `axion-1.0.0-mc1.20.1-forge47.jar` ; le build produit aujourd'hui
      `axion-1.0.0-SNAPSHOT.jar`. À régler au packaging (M12).
- [ ] **Documentation racine.** La PARTIE 33 exige `ARCHITECTURE.md`,
      `BUILDING.md`, `INSTALLATION.md`, `CONFIGURATION.md`, `COMPATIBILITY.md`,
      `ASSETS.md`, `PHYSICS.md`, `DAMAGE.md`, `DEFORMATION.md`, `RENDERING.md`,
      `NETWORKING.md`, `API.md`, `BENCHMARKS.md`, `TROUBLESHOOTING.md`,
      `RELEASING.md`, `SECURITY.md`, `CONTRIBUTING.md`. Existent au 2026-12-11 : `INSTALLATION`, `CONFIGURATION`,
      `ASSETS`, `API`, `PHYSICS`, `RENDERING`, `NETWORKING` (dans `docs/guides/`) ; six sont renvoyés à la 1.0, M14 (A84, A117). Les
      écrire au fil des jalons concernés, jamais en bloc à la fin, et **jamais
      vides** : un fichier vide vaut un placeholder.

      **Attention : `CONFIGURATION.md`, `API.md` et `NOTICE` ne s'écrivent pas
      à la main.** Le job CI `docs` les **génère** depuis la source unique
      (34.3), et R-430 fait échouer le build sur une option de configuration
      non documentée (T-021). Écrire ces trois fichiers à la main crée
      exactement la divergence que la checklist finale interdit
      (« documentation complète, générée sans divergence »).

      La documentation n'est pas une tâche de fin de projet : « documentation à
      jour (fichier .md + Javadoc/rustdoc) » est une case de la Definition of
      Done de **chaque** composant (PARTIE 37.3), et R-2172 refuse le statut
      `STABLE` à un composant sans sa documentation.

      Côté développeurs tiers, la release publie `axion-api` en jar + sources
      + **javadoc** (34.4). R-1754 : chaque méthode de l'API documente son
      effet, le thread autorisé, son coût et ses conditions d'échec.

      **La documentation se publie comme un site MkDocs Material**
      ([ADR-101](../docs/decisions/ADR-101.md)) : les `.md` restent la source
      unique versionnée, le site est un artefact de build régénéré depuis eux.
      Les conventions d'écriture — encadrés `!!! warning`, tableaux
      « nom, type, description, défaut », formules LaTeX, lien vers la page
      suivante — s'appliquent **dès le premier fichier écrit**, pour éviter une
      reprise complète en M12. L'organisation est par public (utilisation,
      création de contenu, référence technique, développement), pas par ordre
      alphabétique ; le tableau est dans l'ADR.
- [ ] **`docs/decisions/`.** Le CDC veut une copie des ADR-001..ADR-026, qui ne
      vivent aujourd'hui que dans le CDC (`sed -n '6892,7005p' ...`). Les ADR
      propres au dépôt commencent à ADR-100 pour éviter toute collision.
- [ ] **Plateformes non vérifiées.** L'acceptance de M0 demande un boot
      `READY` « sur les plateformes ». Seule `windows-x86_64` a été lancée : ni
      Linux ni macOS n'ont de natif ici, la compilation croisée demandant une
      chaîne complète par cible. Le build refuse désormais de publier un JAR
      qui ne les porte pas toutes (R-2341), mais **la preuve d'exécution
      manque** tant que la CI des trois plateformes n'existe pas (PARTIE 34.3).
      À monter avant toute publication, et de toute façon avant M1 : les
      vecteurs d'or déterministes de C-16 s'y vérifient sur les trois.
- [x] **Cibles Rust dans `rust-toolchain.toml`.** Retirées. Rien ne compile en
      croisé — `natives.gradle` ne construit que la cible hôte — et la CI donne
      une machine par plateforme : les cinq cibles faisaient télécharger cinq
      bibliothèques standard partout pour n'en utiliser qu'une. La matrice reste
      déclarée là où elle sert, dans `VALIDATION_MATRIX`.
- [ ] **Campagne de fuzzing nocturne non programmée.** 34.3 prévoit une heure
      par cible chaque nuit. Quatre cibles font 240 minutes par nuit, soit
      7 200 par mois sur un dépôt privé qui en compte 2 000 : un `cron`
      épuiserait le quota en quatre nuits. Le workflow se déclenche donc à la
      main, et `fuzz-short` — dix minutes par cible — tourne sur les PR qui
      touchent la chaîne d'assets. À reprendre si le dépôt passe public ou
      change de plan.
- [ ] **glibc du binaire Linux.** 34.2 annonce « Linux x86_64 (glibc ≥ 2.28) ».
      La CI construit sur `ubuntu-22.04`, dont la glibc est 2.35 : le `.so`
      produit exige donc 2.35, pas 2.28, et l'annonce est en avance sur le fait.
      Se règle par un conteneur `manylinux_2_28` ou par `cargo-zigbuild`, à
      monter avant la première release.
- [x] **glam et déterminisme.** Réglé par
      [ADR-104](../docs/decisions/ADR-104.md) : aucun type de `glam` n'entre
      dans le noyau déterministe, parce que R-510 n'y autorise que des
      opérations scalaires. `ax-det` ne dépend que de `xxhash-rust`. Un chemin
      déterministe qui manipule un vecteur le décompose ; `glam` reste employé
      partout ailleurs, R-460 inchangé.
- [ ] **Le handshake ne reconstruira jamais entre deux plateformes.** À trancher
      en M6 (ADR-150 D4, 2026-10-18 : la règle est gardée en M4, où le mode est sans effet visible).

      5.12bis définit `det_profile` comme le hash de **(triplet cible,
      `DET_KERNEL_VERSION`, jeu d'instructions compilé, drapeaux flottants)**, et
      sa règle 1 n'accorde `RECONSTRUCT` qu'à deux empreintes **égales**. Le
      triplet en faisant partie, deux plateformes différentes ne s'accordent
      jamais : un client Windows sur un serveur Linux — le déploiement le plus
      courant de Minecraft — serait toujours en `SNAPSHOT`. `RECONSTRUCT` ne
      servirait qu'en solo, en LAN homogène, ou entre machines de même triplet.

      L'implémentation actuelle est **fidèle au cahier des charges** et ne doit
      pas être modifiée sans arbitrage : c'est une règle conservatrice, et
      R-514 garantit que `SNAPSHOT` ne retire aucune fonctionnalité.

      Mais la première exécution de la matrice a produit la mesure qui rend la
      question légitime : les mêmes vecteurs d'or passent bit pour bit sur
      `x86_64-windows-msvc`, `x86_64-linux-gnu` et `aarch64-macos-none`
      (voir [la matrice validée](../docs/spec/MATRICE-DETERMINISTE.md)). Ces
      configurations **s'accordent entre elles**, ce que leurs empreintes
      distinctes ne disent pas. Une relaxation — `RECONSTRUCT` dès que les deux
      extrémités sont dans la matrice **et** partagent `DET_KERNEL_VERSION` —
      serait couverte par les vecteurs d'or, mais c'est une déviation du CDC
      gelé : elle demande un ADR et la décision de l'utilisateur, pas une
      initiative.
- [x] **Acceptance de M1 : fuzzing une heure.** La fiche M1 demande « fuzzing
      1 h sans incident » sur la chaîne d'assets. Rien ne le lance aujourd'hui :
      ni cible `cargo-fuzz`, ni corpus. À monter avant de prononcer la
      Definition of Done de M1.

      **L'outillage existe et a servi** — cibles, corpus, workflow, et quatre
      défauts trouvés. Ce qui reste, pour prononcer la Definition of Done :

      - `a3d_reader`, `obj`, `stl` : **campagne d'une heure passée sans
        incident** le 2026-09-12
        ([run 34648731184](https://github.com/JLSkyzer/AXIONENGINE/actions/runs/34648731184)).
        861 281 634 exécutions sur `a3d_reader`, 95 909 008 sur `stl`,
        4 703 443 sur `obj` — ce dernier est plus lent par nature, chaque
        exécution analysant du texte, un `.mtl` et une triangulation ;
      - le corpus a grossi de 235, 3 476 et 23 635 entrées respectivement. Elles
        ne sont **pas versées telles quelles** : `cargo fuzz cmin` les réduirait
        à ce qui apporte de la couverture, et c'est ce résultat-là qu'on
        verserait. Les artefacts du run les portent 14 jours ;
      - **`gltf` : chemin durci, campagne d'une heure à mener.** AXION ne
        confie plus le jugement du document au validateur de `gltf-json`, qui
        indexait `root.accessors[…]` sans borne. Le document est désérialisé
        sans validation, et `import/gltf_refs.rs` vérifie **toutes** les
        références avant d'en déréférencer une seule — ce n'était pas
        optionnel : les accesseurs du crate déréférencent par
        `.nth(index).unwrap()`, donc s'en remettre à
        `from_slice_without_validation` seul aurait déplacé la panique au lieu
        de la retirer.

        Le balayage est exhaustif sur le document, et non limité à ce que
        l'import lit aujourd'hui : accessors, bufferViews, images, textures,
        materials, meshes et leurs morph targets, nodes, skins, scenes,
        animations. Se limiter à ce qu'on déréférence obligerait à revenir à
        chaque champ nouvellement lu.

        Le gain n'est pas que l'absence de panique : le refus **désigne le champ
        fautif** — « meshes[0].primitives[0].attributes désigne l'accesseur
        n°99, il n'y en a que 2 » — là où une panique retenue ne disait que
        « l'analyseur a paniqué ».

      T-680..T-682 demandent dix millions d'exécutions par cible, ce qui relève
      du jalon final et non de M1.
- [x] **Vecteurs d'or sur une seule plateforme.** Réglé : la CI les rejoue sur
      quatre des cinq configurations de la matrice, et le résultat est archivé
      dans [`docs/spec/MATRICE-DETERMINISTE.md`](../docs/spec/MATRICE-DETERMINISTE.md)
      comme R-516 l'exige.
- [ ] **`aarch64-unknown-linux-gnu` jamais rejouée.** Dernière case vide de la
      matrice. GitHub ne fournit pas de runner ARM Linux sur le plan de ce
      dépôt ; 34.2 la donne « best effort, non bloquant », et son `validated`
      reste à `false`, donc elle bascule en `SNAPSHOT`. À rejouer le jour où un
      runner ARM est disponible — machine personnelle, runner auto-hébergé, ou
      changement de plan.
- [ ] **`unsafe` hors de `ax-ffi` et `ax-mem` (R-2120).** `ax-core/src/buffers.rs`
      lève `unsafe_code` sur deux blocs (`as_mut_slice`, `as_slice`), alors que R-2120
      réserve `unsafe` à la frontière JNI et aux arènes. Vu le 2026-10-05 en logeant
      l'horloge CPU de thread dans `ax-ffi` ; aucun ADR ne le justifie. À trancher :
      déplacer ces vues dans `ax-ffi` ou `ax-mem`, ou consigner la dérogation.
- [ ] **Miri en CI pour `ax-mem` seulement (R-2122).** Les crates qui contiennent du
      `unsafe` (`ax-ffi`, `ax-mem`, et `ax-core` ci-dessus) doivent passer leurs tests
      unitaires sous Miri ; le job `miri` ne couvre qu'`ax-mem` (ADR-133 D2). Les tests qui appellent une
      fonction étrangère, comme l'horloge CPU de thread, seront à exclure sous Miri.
- [ ] **Métriques de budget : deux lectures d'une même valeur.** `BudgetMetrics`
      documente la consommation comme une jauge du dernier tick, mais
      `publish_metrics` y écrit le temps **cumulé** du pool de jobs pour les budgets
      de durée — sauf la simulation, mesurée pas à pas depuis le 2026-10-05. Et un
      budget nul vaut « sans plafond » pour `BudgetMetrics::report`, « intenable »
      pour le gouverneur FM-21 ; la configuration accepte 0 pour tous les budgets.
      À trancher avec le gouverneur multi-budgets (C-77).

## M9b — Effets spéciaux (ADR-205, A91 ; pas avant que M9 soit prononcé)

- Demande de Killian du 2026-12-13 : effets réglables, sur un véhicule ou dans le monde, et créables par d'autres à
  trois niveaux (données, code Java, shaders avec repli obligatoire).
- Capacités : CAP-08, CAP-23 (déplacées de M8 et M7), CAP-84 à CAP-87.
- À l'ouverture : audit D8, puis ADR de frontière (natif, Java, carte graphique) sur mesures.

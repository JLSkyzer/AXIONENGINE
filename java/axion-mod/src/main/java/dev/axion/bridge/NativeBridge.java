package dev.axion.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.LongAdder;

/**
 * Unique déclaration des méthodes natives d'AXION (C-14, R-492).
 *
 * <p>Aucune autre classe ne déclare de méthode {@code native} : toute la
 * frontière passe par ici, ce qui rend son coût mesurable et son inventaire
 * vérifiable.
 *
 * <p>Les implémentations ne sont pas résolues par convention de nommage mais
 * enregistrées par {@code JNI_OnLoad} au chargement de la bibliothèque. C'est
 * ce qui permet à celle-ci de n'exporter que des symboles {@code axion_*}
 * (R-2020) : sans cela, chaque méthode ajouterait un symbole exporté, avec le
 * risque de collision qui va avec.
 *
 * <p><strong>Conventions de retour.</strong> Aucune méthode ne lève
 * d'exception : le natif ne peut pas en construire sans appeler la JVM, ce que
 * R-313 lui interdit. Les codes sont donc négatifs et proviennent de l'ANNEXE
 * A.1 ; {@link #initialize} renvoie un jeton toujours positif, et
 * {@link #acquire} renvoie {@code null} en cas d'échec.
 */
public final class NativeBridge {

    /**
     * Version de l'ABI attendue par ce mod.
     *
     * <p>R-260 : elle est comparée à {@link #nativeAbiVersion()} avant tout
     * autre appel, et un écart fait basculer en {@code DISABLED} avec
     * {@code E-1002}. 88 depuis les colliders de rechange d'une part et la definition qui ne se déforme pas (R-595, R-1275) :
     * {@code DEFN} 17, et l'étape avec ses drapeaux dans {@code REFIT_COLLIDERS} (161). 86 depuis ce qui suit la tôle (CAP-124, ADR-242) : {@link #readFollow}, {@code DEFN} 16 et le drapeau {@code JAMMED}
     * d'une roue. 85 depuis le drapeau des sommets déchirés (ADR-246, C-68) : {@code DEFORM_OUT} au schéma 2, l'octet 7 d'une entrée
     * de résidu porte {@code TORN}. 82 depuis la collision déformée (C-45, ADR-238) : {@link #collideBox(long, int, int, long, int, double[],
     * int, double[], double[])}, l'opcode {@code REFIT_COLLIDERS} (161) et {@code refit_count}, qui se remplit. 80 depuis le champ de déformation (C-42, ADR-237) : IF-04, {@code DEFORM_IN} et les opcodes
     * {@code SET_DEFORM_REGIONS} (153), {@code SET_DEFORM_LEVEL} (154) et {@code OBSERVE_DEFORM} (155). 79 depuis les roues escamotables (CAP-100, ADR-228) : les opcodes {@code SET_WHEEL_RETRACTS} (134) et
     * {@code SET_RETRACTIONS} (135), la position de chaque roue dans son rapport ({@code SIM_OUT}, schéma 24) et le bloc d'état
     * 16 ;
     * 78 depuis le réservoir largable (ADR-229, CAP-102) : l'opcode {@code SET_ATTACHMENT_FEEDS} (136) ;
     * 76 depuis l'inverseur de la traction d'une rame sur rails (ADR-218 D6, tranche 8) : l'opcode
     * {@code SET_RAIL_REVERSE} (115, 16 octets) et le drapeau {@code REVERSE} du rapport d'un bogie ; 75 depuis la reprise d'un marcheur sauvegardé (ADR-219 D8, CAP-64) : l'opcode {@code RESUME_LEGS} (133),
     * la section de l'état des marcheurs de {@code SIM_OUT} (schéma 23) et le matériau du sol de chaque patte ; 74 depuis le largage et le lancer (ADR-214 D10, CAP-98) : l'opcode {@code SET_PAIR_EXCLUSION} (75) et, au
     * bloc d'état 15, les paires dont la collision est écartée ; 73 depuis le sillage des corps qui traînent (ADR-214 D8, CAP-90) : la section du sillage du {@code DEFN} 14,
     * la section des sillages de {@code SIM_OUT} (schéma 22) et {@code physics.wake_max_per_body} ; 72 depuis la température du moteur et des propulseurs (ADR-214 D6, CAP-93) : {@code SET_TEMPERATURES} (74),
     * la section des températures du {@code DEFN} 13, leur compte au bloc d'état 14 et la section des températures de
     * {@code SIM_OUT} (schéma 21) ; 71 depuis le rotor d'ADR-214 (tranche 4, CAP-17, CAP-91) : l'opcode {@code SET_ROTORS} (73, 128 octets
     * par propulseur) ; 70 depuis la poussée vectorielle (ADR-213 D5, A247, {@code SET_GIMBALS}) ; 69 depuis les chenilles
     * lisibles (ADR-217) ; 68 depuis les marcheurs (ADR-219 D8, D9) : {@code SET_LEG_COMMAND} (91), {@code DEFN} 12, {@code SIM_OUT} (schéma 19), bloc d'état 13 ; 67 depuis les surfaces mobiles (ADR-216 D5, D6, CAP-78), réunies après l'air (66, ADR-214) :
     * l'opcode {@code SET_MOVING_SURFACES} (63), la section des surfaces mobiles du {@code DEFN} 11 (drapeau bit 3, à la
     * fin) et leur commande au bloc d'état 12, dont l'en-tête passe à 32 octets ; 65 depuis l'échelle des distances propre à une assembly (ADR-207, A181, CAP-117) :
     * opcode {@code SET_ASSEMBLY_DISTANCE_SCALE} (72) ; 64 depuis le relief des chunks chargés pour l'échelle des distances (ADR-207 D5, A178) :
     * opcode {@code SET_TERRAIN_COLUMNS} ; au même numéro, pour l'eau (ADR-213, tranche 2), l'opcode {@code SET_WATER} (55) : les flotteurs, la traînée et l'amortissement dans l'eau ; 63 depuis les charges portées et les chenilles (ADR-217) : {@code SET_LOADS}, la section
     * chenilles du {@code DEFN} 10, la vitesse des bandes au bloc d'état 11 ; et depuis les véhicules sur rails (ADR-218) :
     * opcodes {@code SET_RAIL_TRACK}, {@code REMOVE_RAIL_TRACK}, {@code PLACE_ON_RAIL} et {@code DERAIL}, les rails du
     * {@code DEFN} 10, la section des bogies de {@code SIM_OUT} (schéma 17) et du bloc d'état 11, dont l'en-tête passe
     * à 24 octets ; 62 depuis la vitesse maximale réglable (ADR-211 D6, CAP-107), opcode {@code SET_SPEED_LIMIT},
     * et les vitesses imposées par l'API (ADR-211 D10, CAP-114), opcode {@code SET_ASSEMBLY_VELOCITY}, et les rafales et zones d'une dimension (ADR-214 D2, D3) :
     * {@code SetDimensionEnv} de 80 octets, {@code SET_ENV_CLOCK} et {@code SET_ENV_ZONES} ;
     * 61 depuis la densité propre à chaque fluide (ADR-213 D3) : les boîtes de
     * {@code SET_WORLD_FLUID} portent sept {@code float}, la masse volumique en septième ; 60 depuis les joints
     * commandés (ADR-216) : {@code SET_JOINT_MOTORS}, {@code JointState} de 40 octets ({@code SIM_OUT} au schéma 16)
     * et le bloc d'état 10 ; 59 depuis l'air d'une dimension (ADR-214 D1) : {@code SetDimensionEnv} de 64 octets,
     * drapeau {@code AIR_PRESENT} ; 58 depuis le tangage, le roulis et le lacet de l'entrée du conducteur (ADR-208 D3) :
     * {@code SetVehicleInput} de 48 octets, bloc d'état en version 9 ; 57 depuis le diagnostic des grappes (ADR-207 D6) : {@code axion_sim_clusters} ; 56 depuis l'échelle des distances d'une dimension (ADR-207 D5, CAP-113) : opcode
     * {@code SET_DISTANCE_SCALE} et {@code SIM_OUT} au schéma 15 ; 55 depuis le point du monde des événements (ADR-207 D3) : {@link dev.axion.physics.PhysicsEvent}
     * de 88 octets, {@code data} avant le point, point en {@code double} du monde. 54 depuis le corps nommé (ADR-204 D7) : le rang du corps dans {@code APPLY_FORCE},
     * {@code APPLY_IMPULSE}, {@code APPLY_TORQUE} (40 octets) et {@code SET_KINEMATIC} (56 octets), {@code SET_BODY_FORCES}.
     * 53 depuis les sources d'attitude et de joint (ADR-204 D5) : {@code JointState} de 32 octets
     * (position et vitesse du joint), {@code TOUCHING_GROUND} posé, section {@code BodyEnvironment} de {@code SIM_OUT}
     * (schéma 13). 52 depuis le véhicule sans roue et ses propulseurs (ADR-204 D3) : {@code DEFN} version 8,
     * {@code SET_THRUSTERS}, {@code SET_PARAMETERS} de 232 octets, le bloc d'état en version 8 et la section des
     * propulseurs de {@code SIM_OUT} (schéma 12). 51 depuis l'état des couplages (ADR-201 D1, D2) : l'écart de chaque couplage dans le bloc d'état
     * (version 7) et la section des couplages de {@code SIM_OUT} (schéma 11). 50 depuis le moteur rendu tournant au corps recréé (ADR-198 D2) : drapeau {@code ENGINE_RUNNING}
     * de {@code CREATE_ASSEMBLY}. 49 depuis le rang du collider dans la réponse de {@link #collideBox} (ADR-191 D5). 48 depuis le
     * biais de niveau de détail d'une definition (ADR-192) : bits 8 à 10 des drapeaux d'un
     * candidat, {@code RENDER_IN} au schéma 4. 47 depuis le palier {@code SAFE} (ADR-192 D5) : {@code SET_PILOTED}.
     * 46 depuis le rapport de couplage réglé par instance (ADR-188 D5) : {@code SET_PARAMETERS} de 168
     * octets. 45 depuis les couplages de joints (ADR-188 D3) : {@code DEFN} version 7, {@code CouplingDesc}.
     * 44 depuis les assemblies figées (ADR-183 D3, D4) : {@code SET_FROZEN} ; 43 depuis la
     * téléportation (ADR-183 D2) : {@code MOVE_ASSEMBLY}.
     * 42 depuis {@code motor.<nom>.regen} (ADR-182, F) : {@code SET_PARAMETERS} de 104 octets.
     * 41 depuis les forces et les couples tenus un tick (ADR-183 D1) : {@code APPLY_FORCE} appliquée,
     * opcode {@code APPLY_TORQUE}. 40 depuis l'hybride (ADR-182 D4) : {@code DEFN} version 6, {@code SET_PARAMETERS} de 88 octets et le
     * bloc d'état en version 6 ; 39 depuis les moteurs électriques (ADR-182 D3) : {@code DEFN} version 5,
     * {@code VehicleReport} de 72 octets et {@code SIM_OUT} au schéma 10 ; 38 depuis les 4 réserves d'énergie (ADR-182) ; 37 depuis le matériau sous la roue (ADR-181) :
     * {@code material} dans le rapport des roues, {@code SIM_OUT} au schéma 8 ; 30 à 36, voir {@code abi.rs}. 29 depuis les capteurs déclarés (ADR-174 D5) : {@code SET_SENSOR}, et le rang du capteur dans
     * les événements {@code SENSOR_ENTER} et {@code SENSOR_EXIT}. 28 depuis le poids d'une couche réglé sans relancer son clip (ADR-174 D4) : action
     * {@code SET_WEIGHT} des commandes d'animation. 27 depuis les attaches entre assemblies (ADR-171 D6) : {@code ATTACH}, {@code DETACH},
     * {@code SET_ATTACHMENT_LENGTH}, et la section des attaches de {@code SIM_OUT} (schéma 7). 26 depuis le socket
     * d'attache résolu contre le modèle (ADR-171 D2), catégorie de référence {@code SOCKET}. 25 depuis les proxies du
     * monde prédit (ADR-168, précision 6c-C2) : drapeau {@code KINEMATIC} de
     * {@code CREATE_ASSEMBLY} et {@code SET_ASSEMBLY_POSE}. 24 depuis la prédiction (ADR-168 D1) : {@code SET_SIM_MODE},
     * {@code SET_STATE_EXPORT}, {@code SET_ASSEMBLY_STATE}, et l'état des assemblies exportées dans {@code SIM_OUT}
     * (schéma 6). 23 depuis le couple posé sur chaque roue (R-1082, ADR-167 D9) : {@code SET_WHEEL_TORQUES}, et
     * les glissements de chaque roue dans {@code SIM_OUT} (schéma 5). 22
     * depuis les paramètres d'une instance (ADR-167 D6) : {@code SET_PARAMETERS}. 21 depuis
     * l'état du motopropulseur (ADR-163 D1) : la section des véhicules après celle des
     * roues, {@code SIM_OUT} au schéma 4. 20 depuis l'entrée du conducteur (ADR-159, tranche 3) : {@code SET_VEHICLE_INPUT}, {@code DEFN}
     * version 3. 13 depuis la sphère explicite du candidat de rendu (ADR-157 D2) : 64 octets, drapeau
     * {@code BOUNDS}, {@code RENDER_IN} au schéma 3. 12 depuis la compilation des definitions par le natif (ADR-156) :
     * {@link #compileDefinition}, {@link #removeDefinition}, et {@link #SECTION_PHYS}, {@link #SECTION_SKEL},
     * {@link #SECTION_ANIM} au masque de {@link #loadAsset}. 11 depuis les overlays de l'animation (ADR-155,
     * tranche 6b) : {@link #fillRenderDebug} et
     * le tampon {@code RENDER_DEBUG} ; 10 depuis l'animation (ADR-155) : {@link #animateRender}, le tick de rendu
     * en tête de {@code RENDER_IN} et les matrices des retenus animés dans {@code RENDER_OUT} ; 9 depuis le cycle de
     * rendu IF-05, son contexte hors du verrou de session et
     * le tampon {@code RENDER_IN} (ADR-154 D2, D3), après l'état restauré d'une assembly à sa
     * création et le sommeil des assemblies chargées (8, ADR-153 D3, D4), les assemblies à
     * plusieurs corps et leurs joints
     * (7, ADR-151 D7), l'empreinte déterministe et la compression des charges utiles réseau (6,
     * ADR-150 D4, D5). 89 depuis les overlays de la déformation (ADR-249) : les bits 17 à 19 de {@code axion_debug_fill}
     * et le repère de part (2) des plages de {@code DEBUG}. 90 depuis la part qui touche une entité (CAP-21, A432) : les bits
     * hauts de {@code PhysicsEvent.data} d'un contact avec une entité. 92 depuis {@code axion_sim_reset} (R-2286, ADR-251).
     */
    public static final int EXPECTED_ABI_VERSION = 92;

    /** Succès. */
    public static final int OK = 0;

    /** ABI incompatible ({@code E-1002}). */
    public static final int E_ABI_MISMATCH = -1002;

    /** Contexte déjà initialisé ({@code E-1004}). */
    public static final int E_ALREADY_INITIALIZED = -1004;

    /** Panic native capturée à la frontière ({@code E-2000}) : le contexte est empoisonné (R-310). */
    public static final int E_PANIC = -2000;

    /** Contexte ou handle invalide ({@code E-2001}). */
    public static final int E_INVALID_HANDLE = -2001;

    /** Tampon ou pointeur invalide ({@code E-2002}). */
    public static final int E_INVALID_BUFFER = -2002;

    /** Mémoire de déformation épuisée ({@code E-8001}) : des impacts ont été refusés, le champ est intact. */
    public static final int E_DEFORM_MEMORY = -8001;

    /** Un bloc d'impacts refusé ({@code E-8020}, R-1693) ; les autres ont servi. */
    public static final int E_DEFORM_IMPACT = -8020;

    /** Capacité du tampon de lecture des messages d'erreur, en octets. */
    private static final int ERROR_BUFFER_BYTES = 4096;

    /**
     * Taille du premier tampon d'export des métriques.
     *
     * Assez grande pour l'export courant, sans qu'aucune valeur ne soit
     * supposée : si elle ne suffit pas, le natif rend la taille exacte et
     * l'appel est refait avec elle.
     */
    private static final int EXPORT_INITIAL_BYTES = 16384;

    /** Nombre maximal de tentatives d'export. */
    private static final int EXPORT_MAX_ATTEMPTS = 3;

    /**
     * Tampon de lecture des messages d'erreur, alloué une fois.
     *
     * <p>Le natif y écrit sans jamais allouer côté JVM. Il n'est pas partagé
     * entre threads : la lecture d'erreur se fait depuis le thread qui a
     * constaté l'échec.
     */
    private static final ThreadLocal<byte[]> ERROR_SCRATCH =
            ThreadLocal.withInitial(() -> new byte[ERROR_BUFFER_BYTES]);

    private NativeBridge() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /**
     * Traversées de la frontière depuis le chargement de la classe : une par appel natif. INV-04
     * en borne le nombre par tick en régime établi ; T-012 le mesure sur la vraie bibliothèque.
     */
    private static final LongAdder CROSSINGS = new LongAdder();

    /** {@return le nombre d'appels natifs faits depuis le chargement de la classe, tous threads} */
    public static long crossings() {
        return CROSSINGS.sum();
    }

    // --- Méthodes natives -------------------------------------------------
    //
    // Enregistrées par JNI_OnLoad. Elles restent en visibilité de paquet :
    // l'extérieur passe par les méthodes publiques ci-dessous, qui appliquent
    // les conventions — ordre des octets, capacité du tampon d'erreur.

    static native int abiVersion();

    static native long init(byte[] configCbor, int side);

    static native int shutdown(long ctx);

    static native int lastError(long ctx, byte[] out);

    static native ByteBuffer bufferAcquire(long ctx, int kind, long minCapacity);

    static native int bufferRelease(long ctx, int kind, int generation);

    static native int metricsExport(long ctx, byte[] out);

    static native int simClusters(long ctx, long dimension, byte[] out);

    static native int assemblyMass(long ctx, int index, int generation, double[] out);

    /** Nombre de valeurs d'{@code axion_assembly_mass} : la masse, le centre de masse (3), le tenseur d'inertie (9). */
    public static final int ASSEMBLY_MASS_VALUES = 13;

    /**
     * {@return la masse, le centre de masse monde et le tenseur d'inertie monde, ligne par ligne, d'une assembly, ses
     * corps dynamiques réunis (ADR-211 D10, CAP-114) ; {@code null} si le natif ne la connaît pas ou qu'elle n'a pas de
     * corps dynamique}
     *
     * @param ctx jeton de contexte
     * @param index rang du handle
     * @param generation génération du handle
     * @throws IllegalStateException si le natif refuse la lecture pour une autre raison
     */
    public static double[] assemblyMass(long ctx, int index, int generation) {
        double[] out = new double[ASSEMBLY_MASS_VALUES];
        CROSSINGS.increment();
        int code = assemblyMass(ctx, index, generation, out);
        if (code == E_INVALID_HANDLE) {
            return null;
        }
        if (code != OK) {
            throw new IllegalStateException("masse de l'assembly refusée, code " + code);
        }
        return out;
    }

    static native int assetCompile(
            long ctx, long assetId, int format, long sourceLen, long filesLen, byte[] optionsCbor);

    static native int assetPoll(long ctx, int jobId, long[] out);

    static native int assetCancel(long ctx, int jobId);

    static native int assetDiagnostics(long ctx, int jobId, long[] out);

    static native int detProfile(long[] out);

    static native int netCompress(long ctx, long inputLength, long[] out);

    static native int netDecompress(long ctx, long inputLength, long maxOutput, long[] out);

    static native int deformApply(long ctx, int impactCount, long[] out);

    static native int deformReplay(long ctx, int impactCount, long[] out);

    static native int deformDigest(long ctx, long assembly, byte[] out);

    static native int deformRead(long ctx, long assembly, byte[] out);

    static native int deformField(long ctx, long assembly, int region, float[] out);

    static native int followRead(long ctx, long assembly, int since, byte[] out);

    static native int deformSnapshotWrite(long ctx, long assembly, long[] out);

    static native int deformSnapshotApply(long ctx, long assembly, byte[] blob);

    static native int deformRepair(long ctx, long assembly, int part, float amount);

    static native int simSubmit(long ctx, long tick, int commandCount, int impactCount);

    static native int simCollect(long ctx, long deadlineNs, long[] out);

    static native int simCancel(long ctx);

    static native int simReset(long ctx);

    static native int assetLoad(long ctx, long assetId, int sectionsMask, long[] out);

    static native int assetGeometry(long ctx, int index, int generation, long[] out);

    static native int assetMaterials(long ctx, int index, int generation, long[] out);

    static native int assetTexture(long ctx, int index, int generation, int texture, long[] out);

    static native int assetUnload(long ctx, int index, int generation);

    static native int assetWarnings(long ctx, int index, int generation, long[] out);

    static native int definitionCompile(
            long ctx, long definition, int index, int generation, long defnLength, long[] out);

    static native int definitionRemove(long ctx, long definition);

    static native int assemblyRaycast(long ctx, int index, int generation, double[] ray, double[] out);

    static native int boxTouchesAssembly(long ctx, long dimension, double[] box);

    static native int collideBoxDefinition(
            long ctx, long definition, int mode, double[] poses, int poseCount, double[] input, double[] out);

    static native int collideBoxAssembly(long ctx, int index, int generation, long definition, int mode,
            double[] poses, int poseCount, double[] input, double[] out);

    static native int renderPrepare(long ctx, byte[] camera, float partialTick, long budgetNs, long[] out);

    static native int renderRelease(long ctx, int frameId);

    static native int renderAnimate(long ctx, byte[] commands);

    static native int setQuality(long ctx, byte[] profile);

    static native int renderDebug(long ctx, long overlayMask, int maxSegments, long[] out);

    static native int debugFill(
            long ctx,
            long overlayMask,
            long dimension,
            double cameraX,
            double cameraY,
            double cameraZ,
            int maxSegments,
            long[] out);

    // --- API ---------------------------------------------------------------

    /**
     * {@return la version d'ABI de la bibliothèque chargée}
     *
     * <p>À appeler avant toute autre chose (R-260). Ne dépend d'aucun contexte.
     */
    public static int nativeAbiVersion() {
        CROSSINGS.increment();
        return abiVersion();
    }

    /**
     * {@return vrai si la bibliothèque chargée parle la même ABI que ce mod}
     */
    public static boolean isAbiCompatible() {
        return nativeAbiVersion() == EXPECTED_ABI_VERSION;
    }

    /** Côté client, tel qu'{@code axion_init} l'attend. */
    public static final int SIDE_CLIENT = 0;

    /** Côté serveur dédié, tel qu'{@code axion_init} l'attend. */
    public static final int SIDE_SERVER = 1;

    /**
     * Initialise le contexte natif.
     *
     * <p>Le côté est un paramètre et non une option de configuration : ce n'est
     * pas un réglage, c'est une donnée de démarrage. R-471 en fait dépendre le
     * plafond de workers du pool de jobs — quatre sur un client, huit sur un
     * serveur dédié.
     *
     * @param configCbor configuration encodée en CBOR, ou {@code null} pour
     *     s'en tenir aux défauts compilés
     * @param side {@link #SIDE_CLIENT} ou {@link #SIDE_SERVER}
     * @return le jeton de contexte, strictement positif, ou un code d'erreur
     *     négatif de l'ANNEXE A.1
     */
    public static long initialize(byte[] configCbor, int side) {
        CROSSINGS.increment();
        return init(configCbor, side);
    }

    /**
     * {@return l'export JSON des métriques natives (R-502)}
     *
     * <p>Le tampon est agrandi et l'appel refait tant que la capacité ne suffit
     * pas : le natif rend toujours la longueur complète et n'écrit rien de
     * partiel, un JSON tronqué n'étant pas un JSON.
     *
     * @param ctx jeton de contexte
     * @throws IllegalStateException si le natif refuse l'export
     */
    public static String metricsJson(long ctx) {
        byte[] buffer = new byte[EXPORT_INITIAL_BYTES];
        for (int attempt = 0; attempt < EXPORT_MAX_ATTEMPTS; attempt++) {
            CROSSINGS.increment();
            int needed = metricsExport(ctx, buffer);
            if (needed < 0) {
                throw new IllegalStateException("export des métriques refusé, code " + needed);
            }
            if (needed <= buffer.length) {
                return new String(buffer, 0, needed, StandardCharsets.UTF_8);
            }
            buffer = new byte[needed];
        }
        // Le natif rend la taille exacte du document qu'il garde pour l'appel
        // suivant : une seconde tentative suffit toujours, même si la mémoire
        // vivante que l'export décrit a changé entre-temps (ADR-133 D2).
        throw new IllegalStateException("export des métriques instable");
    }

    /**
     * {@return les grappes de simulation d'une dimension, et la grappe de chaque assembly (ADR-207 D6)}
     *
     * @param ctx jeton de contexte
     * @param dimension la clé native de la dimension ({@link dev.axion.world.DimensionId})
     * @throws IllegalStateException si le natif refuse la lecture
     */
    public static SimClusters clusters(long ctx, long dimension) {
        byte[] buffer = new byte[SimClusters.HEADER_BYTES + 8 * SimClusters.CLUSTER_BYTES];
        for (int attempt = 0; attempt < EXPORT_MAX_ATTEMPTS; attempt++) {
            CROSSINGS.increment();
            int needed = simClusters(ctx, dimension, buffer);
            if (needed < 0) {
                throw new IllegalStateException("table des grappes refusée, code " + needed);
            }
            if (needed <= buffer.length) {
                return SimClusters.decode(java.util.Arrays.copyOf(buffer, needed));
            }
            buffer = new byte[needed];
        }
        throw new IllegalStateException("table des grappes instable");
    }

    /**
     * Ferme le contexte natif.
     *
     * <p>Reste possible sur un contexte empoisonné (R-311).
     *
     * @param ctx jeton de contexte
     * @return {@link #OK}, ou un code d'erreur négatif
     */
    public static int close(long ctx) {
        CROSSINGS.increment();
        return shutdown(ctx);
    }

    /**
     * {@return le dernier message d'erreur du contexte, éventuellement vide}
     *
     * <p>Le message est de l'UTF-8 sans zéro terminal (R-263). S'il dépassait la
     * capacité du tampon de lecture, il est tronqué sur une frontière de
     * caractère par le natif : la chaîne rendue est toujours valide.
     *
     * @param ctx jeton de contexte
     */
    public static String lastErrorMessage(long ctx) {
        byte[] scratch = ERROR_SCRATCH.get();
        CROSSINGS.increment();
        int written = lastError(ctx, scratch);
        if (written <= 0) {
            return "";
        }
        return new String(scratch, 0, written, StandardCharsets.UTF_8);
    }

    /** Compilation en cours : ni aboutie, ni échouée (SM-01). */
    public static final int ASSET_PENDING = 0;

    /** Compilation aboutie ; l'asset attend dans le tampon de sortie. */
    public static final int ASSET_COMPILED = 1;

    /** Compilation échouée. */
    public static final int ASSET_FAILED = 2;

    /**
     * La source référence des fichiers voisins que le natif n'a pas reçus (ADR-139) : leurs noms
     * attendent dans le tampon de sortie, et la compilation est à relancer avec eux. Le travail
     * est terminé ; sonder de nouveau rend {@link #E_INVALID_HANDLE}.
     */
    public static final int ASSET_NEEDS_FILES = 3;

    /** Nombre de valeurs que {@link #pollAsset} écrit. */
    public static final int ASSET_POLL_SLOTS = 3;

    /**
     * Lance la compilation d'un asset (IF-06).
     *
     * <p>La source doit avoir été écrite dans le tampon
     * {@code AXION_BUF_ASSET_IN} avant l'appel : R-313 interdit à une fonction
     * FFI d'allouer côté Java, et faire traverser un pointeur de plus
     * n'apporterait qu'un pointeur de plus à valider.
     *
     * <p>La compilation est <strong>asynchrone</strong> (R-521). Elle ne bloque
     * jamais le thread appelant ; c'est {@link #pollAsset} qui rapporte son
     * avancement, aucun rappel ne venant du natif (INV-07).
     *
     * <p>Les fichiers voisins (ADR-139) suivent la source dans le même tampon, en table : la
     * première soumission n'en porte aucune, et le sondage rend {@link #ASSET_NEEDS_FILES} si la
     * source en référence.
     *
     * @param ctx jeton de contexte
     * @param assetId identifiant de l'asset produit
     * @param format code de format, voir {@code SourceFormats}
     * @param sourceLen longueur de la source écrite dans le tampon d'entrée
     * @param filesLen longueur de la table des fichiers voisins qui suit la source, zéro sans
     *     table
     * @param optionsCbor texte du {@code <modèle>.axion.json} voisin en chaîne
     *     CBOR, ou {@code null} sans fichier (ADR-135) ; une option refusée fait
     *     échouer le travail, et son code se lit au sondage
     * @return l'identifiant du travail, strictement positif, ou un code d'erreur
     */
    public static int compileAsset(
            long ctx, long assetId, int format, long sourceLen, long filesLen, byte[] optionsCbor) {
        CROSSINGS.increment();
        return assetCompile(ctx, assetId, format, sourceLen, filesLen, optionsCbor);
    }

    /**
     * Sonde une compilation lancée (IF-06).
     *
     * <p>Le tableau reçoit {@code [état, taille, code d'erreur]}. Une
     * compilation aboutie dépose son A3D dans le tampon
     * {@code AXION_BUF_ASSET_OUT}, une compilation qui demande des fichiers
     * voisins y dépose leurs noms ({@link #ASSET_NEEDS_FILES}), et ce résultat n'est rendu
     * <strong>qu'une fois</strong> : sonder de nouveau rend
     * {@link #E_INVALID_HANDLE}, ce qui vaut mieux qu'une seconde lecture d'un
     * tampon qui a pu changer. Compilé ou échoué, le travail garde ses lignes pour
     * {@link #readAssetDiagnostics} (ADR-148).
     *
     * @param ctx jeton de contexte
     * @param jobId identifiant rendu par {@link #compileAsset}
     * @param out tableau d'au moins {@link #ASSET_POLL_SLOTS} éléments
     * @return {@link #OK}, ou un code d'erreur négatif
     */
    public static int pollAsset(long ctx, int jobId, long[] out) {
        if (out == null || out.length < ASSET_POLL_SLOTS) {
            throw new IllegalArgumentException(
                    "le tableau de sondage compte au moins " + ASSET_POLL_SLOTS + " éléments");
        }
        CROSSINGS.increment();
        return assetPoll(ctx, jobId, out);
    }

    /**
     * Abandonne une compilation que l'appelant n'attend plus (IF-06, ADR-140).
     *
     * <p>Le travail quitte la table du contexte, quel que soit son état : en file, il ne calcule
     * rien ; en cours, il va au bout et son résultat est libéré à la fin du calcul ; fini, tout de
     * suite. L'appel ne bloque jamais (R-280). Sonder ensuite le même identifiant rend
     * {@link #E_INVALID_HANDLE}.
     *
     * @param ctx jeton de contexte
     * @param jobId identifiant rendu par {@link #compileAsset}
     * @return {@link #OK}, ou {@link #E_INVALID_HANDLE} si l'identifiant ne désigne aucun travail
     *     retenu — jamais émis, repris par un sondage dont les lignes ont été lues (ADR-148), ou
     *     déjà abandonné
     */
    public static int cancelAsset(long ctx, int jobId) {
        CROSSINGS.increment();
        return assetCancel(ctx, jobId);
    }

    /**
     * Rend les lignes d'une compilation que le sondage a terminée (IF-06, ADR-148) : ses
     * avertissements si elle a abouti, le message de son échec sinon.
     *
     * <p>Les lignes sont déposées dans le tampon {@code AXION_BUF_ASSET_OUT}, au format de la
     * liste de {@link #ASSET_NEEDS_FILES}, et le premier élément du tableau reçoit leur taille ;
     * elles ne se lisent qu'une fois. Sans ligne, la taille vaut zéro et le tampon n'est pas
     * touché : l'A3D du sondage se lit donc <strong>avant</strong> cet appel.
     *
     * @param ctx jeton de contexte
     * @param jobId identifiant natif du travail sondé
     * @param out tableau d'au moins un élément
     * @return {@link #OK} ; {@link #E_INVALID_HANDLE} si le travail ne retient pas de lignes —
     *     jamais sondé, en cours, déjà lu ou abandonné ; {@link #E_INVALID_BUFFER} si le tampon
     *     ne peut pas les contenir
     */
    public static int readAssetDiagnostics(long ctx, int jobId, long[] out) {
        if (out == null || out.length < 1) {
            throw new IllegalArgumentException("le tableau des lignes compte au moins un élément");
        }
        CROSSINGS.increment();
        return assetDiagnostics(ctx, jobId, out);
    }

    /**
     * Rend l'empreinte de configuration déterministe de la bibliothèque (5.12bis), échangée au
     * handshake (ADR-150 D4). Sans contexte, comme {@link #nativeAbiVersion()} : c'est une
     * propriété du binaire.
     *
     * @param out tableau d'au moins trois éléments, qui reçoit l'empreinte, la version du noyau
     *     déterministe, et 1 si la configuration figure, validée, dans la matrice (R-516)
     * @return {@link #OK}, ou un code d'erreur
     */
    public static int readDetProfile(long[] out) {
        if (out == null || out.length < 3) {
            throw new IllegalArgumentException("le tableau de l'empreinte compte au moins trois éléments");
        }
        CROSSINGS.increment();
        return detProfile(out);
    }

    /**
     * Compresse en zstd la charge utile réseau que {@code AXION_BUF_NET_OUT} porte après son
     * en-tête (C-51, ADR-150 D5). La trame la remplace, et le premier élément du tableau reçoit sa
     * taille ; le tampon a pu être agrandi (R-270) : la vue se réacquiert avant de lire.
     *
     * @param ctx jeton de contexte
     * @param inputLength octets de la charge, après l'en-tête
     * @param out tableau d'au moins un élément
     * @return {@link #OK} ; {@link #E_INVALID_BUFFER} si la charge sort du tampon ou dépasse le
     *     plafond natif
     */
    public static int compressNet(long ctx, long inputLength, long[] out) {
        if (out == null || out.length < 1) {
            throw new IllegalArgumentException("le tableau de la taille compte au moins un élément");
        }
        CROSSINGS.increment();
        return netCompress(ctx, inputLength, out);
    }

    /**
     * Décompresse la trame zstd que {@code AXION_BUF_NET_OUT} porte après son en-tête, sans
     * dépasser {@code maxOutput} octets (C-51, ADR-150 D5, R-1691). Le contenu la remplace, et le
     * premier élément du tableau reçoit sa taille ; la vue se réacquiert avant de lire.
     *
     * @param ctx jeton de contexte
     * @param inputLength octets de la trame, après l'en-tête
     * @param maxOutput taille maximale admise du contenu
     * @param out tableau d'au moins un élément
     * @return {@link #OK} ; {@link #E_INVALID_BUFFER} si ce n'est pas une trame zstd, si elle
     *     déclare plus que la borne ou ment sur sa taille, ou si elle sort du tampon
     */
    public static int decompressNet(long ctx, long inputLength, long maxOutput, long[] out) {
        if (out == null || out.length < 1) {
            throw new IllegalArgumentException("le tableau de la taille compte au moins un élément");
        }
        CROSSINGS.increment();
        return netDecompress(ctx, inputLength, maxOutput, out);
    }

    // --- Champ de déformation (IF-04, C-42, ADR-237) -----------------------

    /** Toutes les parts d'une assembly, pour {@link #repairDeformation}. */
    public static final int ALL_PARTS = -1;

    /**
     * {@return une assembly telle qu'IF-04 la désigne : l'index aux 32 bits bas, la génération aux 32 bits hauts}
     *
     * @param index rang du handle
     * @param generation génération du handle
     */
    public static long deformAssembly(int index, int generation) {
        return Integer.toUnsignedLong(index) | ((long) generation << 32);
    }

    /**
     * Applique les impacts arrondis de {@code DEFORM_IN}, puis dépose dans {@code DEFORM_OUT} les pages de champ à montrer. Le
     * temps n'avance pas : le pas de simulation le fait. Sans impact, l'appel ne fait que rendre les pages : c'est ainsi que la
     * partie en solo lit le champ que son serveur tient.
     *
     * @param ctx jeton de contexte
     * @param impactCount impacts de tous les blocs de {@code DEFORM_IN}
     * @param out tableau d'au moins un élément, qui reçoit le nombre de pages, impact refusé ou non
     * @return {@link #OK} ; {@link #E_DEFORM_IMPACT} ou {@link #E_DEFORM_MEMORY} si des impacts ont été refusés, les autres
     *     ayant servi ; {@link #E_INVALID_BUFFER} si le tampon est illisible
     */
    public static int applyDeformation(long ctx, int impactCount, long[] out) {
        requireSlot(out);
        CROSSINGS.increment();
        return deformApply(ctx, impactCount, out);
    }

    /**
     * Rejoue les impacts reçus d'un serveur (R-290), puis fait avancer d'un tick le retour élastique des assemblies déclarées
     * rejouées. À appeler à chaque tick du client, sans impact aussi. Le reste est celui de {@link #applyDeformation}.
     *
     * @param ctx jeton de contexte
     * @param impactCount impacts de tous les blocs de {@code DEFORM_IN}
     * @param out tableau d'au moins un élément, qui reçoit le nombre de pages
     * @return comme {@link #applyDeformation}
     */
    public static int replayDeformation(long ctx, int impactCount, long[] out) {
        requireSlot(out);
        CROSSINGS.increment();
        return deformReplay(ctx, impactCount, out);
    }

    /**
     * Copie les empreintes datées des régions déformées d'une assembly (R-291, R-1677), opaques pour Java.
     *
     * @param ctx jeton de contexte
     * @param assembly voir {@link #deformAssembly}
     * @param out reçoit le bloc s'il y tient
     * @return la longueur complète du bloc, ou un code négatif : {@link #E_INVALID_HANDLE} sans région déclarée
     */
    public static int digestDeformation(long ctx, long assembly, byte[] out) {
        CROSSINGS.increment();
        return deformDigest(ctx, assembly, out);
    }

    /**
     * Copie ce que la tôle d'une assembly montre (R-2283, ADR-243 D16) : son niveau de qualité et, par région, où elle est partie.
     * Le bloc est little-endian, décrit par {@code axion_deform_read}.
     *
     * @param ctx jeton de contexte
     * @param assembly voir {@link #deformAssembly}
     * @param out reçoit le bloc s'il y tient
     * @return la longueur complète du bloc, ou un code négatif : {@link #E_INVALID_HANDLE} sans région déclarée
     */
    public static int readDeformation(long ctx, long assembly, byte[] out) {
        CROSSINGS.increment();
        return deformRead(ctx, assembly, out);
    }

    /**
     * Copie le déplacement de chaque nœud d'une région (R-2283), trois {@code float} par nœud, en mètres.
     *
     * @param ctx jeton de contexte
     * @param assembly voir {@link #deformAssembly}
     * @param region le rang de la région
     * @param out reçoit le champ s'il y tient
     * @return le nombre de {@code float} du champ, ou un code négatif : {@link #E_INVALID_HANDLE} sans région déclarée, {@link
     *     #E_INVALID_BUFFER} si l'assembly n'a pas celle-ci
     */
    public static int readDeformField(long ctx, long assembly, int region, float[] out) {
        CROSSINGS.increment();
        return deformField(ctx, assembly, region, out);
    }

    /**
     * Copie ce que la tôle d'une assembly emporte (CAP-124, ADR-242 D3) : le décalage de chaque node qui la suit, les régions
     * rompues et la traînée ajoutée. Le bloc est little-endian, décrit par {@code axion_follow_read}.
     *
     * @param ctx jeton de contexte
     * @param assembly voir {@link #deformAssembly}
     * @param since la version lue en dernier, ou 0 : si elle est la courante, le bloc se réduit à son en-tête
     * @param out reçoit le bloc s'il y tient
     * @return la longueur complète du bloc, ou un code négatif : {@link #E_INVALID_HANDLE} si rien ne suit la tôle
     */
    public static int readFollow(long ctx, long assembly, int since, byte[] out) {
        CROSSINGS.increment();
        return followRead(ctx, assembly, since, out);
    }

    /**
     * Dépose l'instantané compact d'une assembly dans {@code NET_OUT} (22.3) ; la vue se réacquiert avant de lire (R-270).
     *
     * @param ctx jeton de contexte
     * @param assembly voir {@link #deformAssembly}
     * @param out tableau d'au moins un élément, qui reçoit la taille
     * @return {@link #OK}, ou {@link #E_INVALID_HANDLE} sans région déclarée
     */
    public static int writeDeformSnapshot(long ctx, long assembly, long[] out) {
        requireSlot(out);
        CROSSINGS.increment();
        return deformSnapshotWrite(ctx, assembly, out);
    }

    /**
     * Remplace le champ d'une assembly par un instantané autoritatif, sans rejeu (R-1721). Refusé, il ne change rien.
     *
     * @param ctx jeton de contexte
     * @param assembly voir {@link #deformAssembly}
     * @param blob l'instantané
     * @return {@link #OK} ; {@link #E_INVALID_HANDLE} sans région déclarée ; {@link #E_INVALID_BUFFER} si l'instantané est
     *     refusé ; {@link #E_DEFORM_MEMORY} si la mémoire manque
     */
    public static int applyDeformSnapshot(long ctx, long assembly, byte[] blob) {
        CROSSINGS.increment();
        return deformSnapshotApply(ctx, assembly, blob);
    }

    /**
     * Ramène le champ d'une part vers zéro (R-1299).
     *
     * @param ctx jeton de contexte
     * @param assembly voir {@link #deformAssembly}
     * @param part rang de la part, ou {@link #ALL_PARTS}
     * @param amount fraction rendue, de 0 exclu à 1 compris, qui efface le champ
     * @return {@link #OK} ; {@link #E_INVALID_HANDLE} sans région déclarée ; {@link #E_INVALID_BUFFER} pour une fraction ou
     *     une part hors bornes ; {@link #E_DEFORM_MEMORY} si la mémoire manque
     */
    public static int repairDeformation(long ctx, long assembly, int part, float amount) {
        CROSSINGS.increment();
        return deformRepair(ctx, assembly, part, amount);
    }

    private static void requireSlot(long[] out) {
        if (out == null || out.length < 1) {
            throw new IllegalArgumentException("le tableau de sortie compte au moins un élément");
        }
    }

    /**
     * Acquiert un tampon de transfert et renvoie une vue dessus.
     *
     * <p>La vue est <strong>toujours</strong> en little-endian : R-271 l'impose,
     * et un {@link ByteBuffer} est big-endian par défaut. Oublier ce réglage
     * ferait lire chaque entier à l'envers sans qu'aucune erreur ne le signale.
     *
     * <p>La vue reste valide tant que la génération du tampon ne change pas ;
     * elle se lit dans l'en-tête, à l'offset 8. Le protocole est d'acquérir à
     * chaque tick plutôt que de conserver une vue (R-270).
     *
     * @param ctx jeton de contexte
     * @param kind nature du tampon, valeur de {@code BufferKinds}
     * @param minCapacity taille minimale de la charge utile, en octets, hors
     *     en-tête
     * @return la vue, ou {@code null} si l'acquisition a échoué
     */
    public static ByteBuffer acquire(long ctx, int kind, long minCapacity) {
        CROSSINGS.increment();
        ByteBuffer buffer = bufferAcquire(ctx, kind, minCapacity);
        return buffer == null ? null : buffer.order(ByteOrder.LITTLE_ENDIAN);
    }

    /**
     * Libère un tampon de transfert.
     *
     * @param ctx jeton de contexte
     * @param kind nature du tampon
     * @param generation génération courante, telle que lue dans l'en-tête
     * @return {@link #OK}, ou un code d'erreur négatif
     */
    public static int release(long ctx, int kind, int generation) {
        CROSSINGS.increment();
        return bufferRelease(ctx, kind, generation);
    }

    // --- Cycle de simulation (IF-03) --------------------------------------

    /** Nombre de valeurs qu'{@link #collect} écrit, une par champ du résultat. */
    public static final int SIM_COLLECT_SLOTS = 7;

    /** Index de {@code state_count} (BodyState déposés) dans le tableau de collect. */
    public static final int SIM_STATE_COUNT = 0;

    /** Index de {@code event_count} (PhysicsEvent déposés). */
    public static final int SIM_EVENT_COUNT = 1;

    /** Index de {@code deform_page_count} (pages de déformation, M6). */
    public static final int SIM_DEFORM_PAGE_COUNT = 2;

    /** Index de {@code refit_count} (colliders refités, M6). */
    public static final int SIM_REFIT_COUNT = 3;

    /** Index de {@code detach_count} (détachements, M7). */
    public static final int SIM_DETACH_COUNT = 4;

    /** Index de {@code net_bytes} (octets réseau prêts, M4). */
    public static final int SIM_NET_BYTES = 5;

    /** Index de {@code flags} ({@link #SIM_INCOMPLETE}, {@link #SIM_DEGRADED}). */
    public static final int SIM_FLAGS = 6;

    /** Drapeau collect : tout n'a pas été produit dans le délai (R-281). */
    public static final int SIM_INCOMPLETE = 1;

    /** Drapeau collect : la simulation tourne en qualité dégradée. */
    public static final int SIM_DEGRADED = 1 << 1;

    /**
     * Soumet les entrées d'un tick de simulation (IF-03).
     *
     * <p>Les commandes ont été écrites dans le tampon {@code SIM_IN} avant
     * l'appel ; leur nombre voyage en paramètre, pas dans l'en-tête (convention
     * IF-02, comme {@link #compileAsset}). R-280 : l'appel ne bloque pas au-delà
     * de {@code budgets.submit_ns}. Un cycle laissé ouvert par un
     * {@code submit} sans {@link #collect} est refermé au prochain {@code submit}
     * (R-282).
     *
     * @param ctx jeton de contexte
     * @param tick numéro de tick du serveur autoritatif
     * @param commandCount nombre de commandes écrites dans {@code SIM_IN}
     * @param impactCount nombre d'impacts écrits dans {@code IMPACT_IN} (0 avant M6)
     * @return {@link #OK}, ou un code d'erreur négatif
     */
    public static int submit(long ctx, long tick, int commandCount, int impactCount) {
        CROSSINGS.increment();
        return simSubmit(ctx, tick, commandCount, impactCount);
    }

    /**
     * Récolte le résultat d'un tick (IF-03).
     *
     * <p>Avance la simulation, dépose les {@code BodyState} dans {@code SIM_OUT}
     * et les {@code PhysicsEvent} dans {@code EVENTS}, et écrit les sept
     * compteurs du résultat dans {@code out} — non signés, aux index
     * {@link #SIM_STATE_COUNT}..{@link #SIM_FLAGS}. R-281 : un résultat
     * {@link #SIM_INCOMPLETE} n'est jamais un abandon ; l'appelant conserve
     * l'état précédent et le travail se poursuit au tick suivant.
     *
     * @param ctx jeton de contexte
     * @param deadlineNs délai en nanosecondes, {@code 0} pour « sans limite »
     * @param out tableau d'au moins {@link #SIM_COLLECT_SLOTS} éléments
     * @return {@link #OK}, ou un code d'erreur négatif
     */
    public static int collect(long ctx, long deadlineNs, long[] out) {
        if (out == null || out.length < SIM_COLLECT_SLOTS) {
            throw new IllegalArgumentException(
                    "le tableau de collecte compte au moins " + SIM_COLLECT_SLOTS + " éléments");
        }
        CROSSINGS.increment();
        return simCollect(ctx, deadlineNs, out);
    }

    /**
     * Annule le cycle de simulation courant (IF-03).
     *
     * <p>Les entrées soumises sont abandonnées et rien n'est avancé. Annuler un
     * cycle déjà clos est inoffensif.
     *
     * @param ctx jeton de contexte
     * @return {@link #OK}, ou un code d'erreur négatif
     */
    public static int cancel(long ctx) {
        CROSSINGS.increment();
        return simCancel(ctx);
    }

    /**
     * Vide la simulation (IF-03, R-2286, ADR-251) : les corps, le terrain, les environnements, les champs de déformation et
     * les animations du serveur qui finit. Le contexte reste ouvert, avec ses assets, ses definitions et ses matériaux.
     *
     * @param ctx jeton de contexte
     * @return {@link #OK}, ou un code d'erreur négatif
     */
    public static int resetSimulation(long ctx) {
        CROSSINGS.increment();
        return simReset(ctx);
    }

    // --- Assets chargés (IF-06, ADR-119, ADR-122) --------------------------

    /**
     * Bit de la section {@code NODE} dans un masque de sections : le rang du tag
     * dans la table normative de la PARTIE 7 (ADR-119).
     */
    public static final int SECTION_NODE = 1;

    /** Bit de la section {@code GEOM} dans un masque de sections (ADR-119). */
    public static final int SECTION_GEOM = 1 << 1;

    /** Bit de la section {@code MATL} dans un masque de sections (ADR-122). */
    public static final int SECTION_MATL = 1 << 2;

    /** Bit de la section {@code TEXR} dans un masque de sections (ADR-122). */
    public static final int SECTION_TEXR = 1 << 3;

    /** Bit de la section {@code PHYS} : les colliders qu'une definition compile (ADR-156 D3). */
    public static final int SECTION_PHYS = 1 << 4;

    /** Bit de la section {@code SKEL} : les os que nomme une definition (ADR-156 D3). */
    public static final int SECTION_SKEL = 1 << 5;

    /** Bit de la section {@code ANIM} : les clips que nomme une definition et que joue le serveur (ADR-156 D3). */
    public static final int SECTION_ANIM = 1 << 6;

    /** Nombre de valeurs que {@link #loadAsset} écrit : index et génération du handle. */
    public static final int ASSET_LOAD_SLOTS = 2;

    /**
     * Charge un asset compilé dans le natif et rend son handle (IF-06, ADR-119).
     *
     * <p>Le conteneur A3D doit avoir été écrit dans la charge utile du tampon
     * {@code AXION_BUF_ASSET_IN} avant l'appel ; il se délimite lui-même. Le
     * tableau reçoit {@code [index, génération]}. Le handle appartient à
     * l'appelant, qui doit le rendre par {@link #unloadAsset} (R-321) : un handle
     * oublié est signalé à l'arrêt.
     *
     * @param ctx jeton de contexte
     * @param assetId identifiant de l'asset, celui que porte son en-tête
     * @param sectionsMask sections à charger parmi {@link #SECTION_NODE},
     *     {@link #SECTION_GEOM}, {@link #SECTION_MATL} et {@link #SECTION_TEXR} — ces deux
     *     dernières ensemble, ou aucune —, et, pour compiler une definition, {@link #SECTION_PHYS}
     *     avec {@code NODE}, {@link #SECTION_SKEL} et {@link #SECTION_ANIM} avec {@code PHYS}
     * @param out tableau d'au moins {@link #ASSET_LOAD_SLOTS} éléments
     * @return {@link #OK}, ou un code d'erreur négatif
     */
    public static int loadAsset(long ctx, long assetId, int sectionsMask, long[] out) {
        if (out == null || out.length < ASSET_LOAD_SLOTS) {
            throw new IllegalArgumentException(
                    "le tableau de chargement compte au moins " + ASSET_LOAD_SLOTS + " éléments");
        }
        CROSSINGS.increment();
        return assetLoad(ctx, assetId, sectionsMask, out);
    }

    /**
     * Dépose dans {@code AXION_BUF_ASSET_OUT} la géométrie d'un asset chargé et
     * sa liste de dessin au repos (ADR-119) ; {@code out[0]} reçoit la taille de
     * la charge utile.
     *
     * @param ctx jeton de contexte
     * @param index index du handle
     * @param generation génération du handle
     * @param out tableau d'au moins un élément
     * @return {@link #OK}, {@link #E_INVALID_HANDLE} si le handle est périmé,
     *     {@link #E_INVALID_BUFFER} si l'asset n'a pas été chargé avec
     *     {@code NODE | GEOM}
     */
    public static int geometryOf(long ctx, int index, int generation, long[] out) {
        if (out == null || out.length < 1) {
            throw new IllegalArgumentException("le tableau de géométrie compte au moins un élément");
        }
        CROSSINGS.increment();
        return assetGeometry(ctx, index, generation, out);
    }

    /**
     * Dépose dans {@code AXION_BUF_ASSET_OUT} la table des matériaux et des textures d'un
     * asset chargé (ADR-122 §6) ; {@code out[0]} reçoit la taille de la charge utile.
     *
     * @param ctx jeton de contexte
     * @param index index du handle
     * @param generation génération du handle
     * @param out tableau d'au moins un élément
     * @return {@link #OK}, {@link #E_INVALID_HANDLE} si le handle est périmé,
     *     {@link #E_INVALID_BUFFER} si l'asset n'a pas été chargé avec
     *     {@code MATL | TEXR}
     */
    public static int materialsOf(long ctx, int index, int generation, long[] out) {
        if (out == null || out.length < 1) {
            throw new IllegalArgumentException("le tableau des matériaux compte au moins un élément");
        }
        CROSSINGS.increment();
        return assetMaterials(ctx, index, generation, out);
    }

    /**
     * Dépose dans {@code AXION_BUF_ASSET_OUT} les avertissements d'un asset chargé (ADR-156 D4) : une
     * ligne par table refusée sans que l'asset le soit, au format de {@code NEEDS_FILES} ;
     * {@code out[0]} reçoit leur taille, 0 sans avertissement — {@code ASSET_OUT} n'est alors pas
     * touché.
     *
     * @param ctx jeton de contexte
     * @param index index du handle
     * @param generation génération du handle
     * @param out tableau d'au moins un élément
     * @return {@link #OK}, {@link #E_INVALID_HANDLE} si le handle est périmé,
     *     {@link #E_INVALID_BUFFER} si {@code ASSET_OUT} ne peut pas les contenir
     */
    public static int warningsOf(long ctx, int index, int generation, long[] out) {
        if (out == null || out.length < 1) {
            throw new IllegalArgumentException("le tableau des avertissements compte au moins un élément");
        }
        CROSSINGS.increment();
        return assetWarnings(ctx, index, generation, out);
    }

    /**
     * Dépose dans {@code AXION_BUF_ASSET_OUT} les octets PNG de la texture embarquée de
     * rang {@code texture} d'un asset chargé (ADR-122 §6), une texture par appel ;
     * {@code out[0]} reçoit leur nombre.
     *
     * @param ctx jeton de contexte
     * @param index index du handle
     * @param generation génération du handle
     * @param texture rang de la texture dans la table des matériaux
     * @param out tableau d'au moins un élément
     * @return {@link #OK}, {@link #E_INVALID_HANDLE} si le handle est périmé,
     *     {@link #E_INVALID_BUFFER} si la texture est hors de la table ou n'est pas
     *     embarquée
     */
    public static int textureOf(long ctx, int index, int generation, int texture, long[] out) {
        if (out == null || out.length < 1) {
            throw new IllegalArgumentException("le tableau de texture compte au moins un élément");
        }
        CROSSINGS.increment();
        return assetTexture(ctx, index, generation, texture, out);
    }

    /**
     * Rend un asset chargé (IF-06) : son handle devient périmé (R-110).
     *
     * @param ctx jeton de contexte
     * @param index index du handle
     * @param generation génération du handle
     * @return {@link #OK}, ou {@link #E_INVALID_HANDLE} si le handle est déjà
     *     périmé
     */
    public static int unloadAsset(long ctx, int index, int generation) {
        CROSSINGS.increment();
        return assetUnload(ctx, index, generation);
    }

    // --- Definitions compilées (C-27, ADR-156) ------------------------------

    /** Definition invalide ({@code E-7001}, R-580) : un nom d'asset introuvable, une assembly informe. */
    public static final int E_DEFINITION_INVALID = -7001;

    /** Plafond d'assembly dépassé ({@code E-3050}, R-190) : plus de 64 corps. */
    public static final int E_ASSEMBLY_LIMIT = -3050;

    /** Node physique sous un parent animé ({@code E-7002}, R-931). */
    public static final int E_PHYSICS_UNDER_ANIMATED = -7002;

    /**
     * Compile une definition contre un asset chargé avec {@code NODE | PHYS} et l'inscrit au
     * registre de la session sous son empreinte (étapes 4 et 5 de C-27, ADR-156 D4).
     *
     * <p>Le {@code DEFN} doit avoir été écrit dans la charge utile de {@code AXION_BUF_ASSET_IN}.
     * {@code out[0]} reçoit la taille de la réponse déposée dans {@code AXION_BUF_ASSET_OUT} : le
     * résumé en cas de succès (node racine de chaque corps, nombre de joints, animation serveur,
     * avertissements), la référence fautive et le motif en cas de refus.
     *
     * @param ctx jeton de contexte
     * @param definition empreinte de la definition, celle que porte le NBT
     * @param index index du handle de l'asset
     * @param generation génération du handle de l'asset
     * @param defnLength taille du {@code DEFN}, en octets
     * @param out tableau d'au moins un élément
     * @return {@link #OK} ; {@link #E_DEFINITION_INVALID}, {@link #E_ASSEMBLY_LIMIT} ou
     *     {@link #E_PHYSICS_UNDER_ANIMATED} pour un refus, la definition retirée du registre ;
     *     {@link #E_INVALID_HANDLE} si le handle est périmé ; {@link #E_INVALID_BUFFER} si l'asset
     *     n'a pas été chargé avec {@code PHYS} ou si le {@code DEFN} se lit mal
     */
    public static int compileDefinition(
            long ctx, long definition, int index, int generation, long defnLength, long[] out) {
        if (out == null || out.length < 1) {
            throw new IllegalArgumentException("le tableau de compilation compte au moins un élément");
        }
        CROSSINGS.increment();
        return definitionCompile(ctx, definition, index, generation, defnLength, out);
    }

    /**
     * Retire une definition du registre de la session (ADR-156 D4) : celle qu'un rechargement a
     * fait disparaître.
     *
     * @param ctx jeton de contexte
     * @param definition empreinte de la definition
     * @return {@link #OK}, ou {@link #E_INVALID_HANDLE} si le registre ne la tient pas
     */
    public static int removeDefinition(long ctx, long definition) {
        CROSSINGS.increment();
        return definitionRemove(ctx, definition);
    }

    // --- Requêtes sur une assembly (ADR-158 D2) -----------------------------

    /** Valeurs que lit {@link #raycastAssembly} : origine monde (3), direction (3), portée. */
    public static final int RAY_INPUT = 7;

    /**
     * Valeurs qu'écrit {@link #raycastAssembly} : rang du corps, rang du collider dans ce corps,
     * distance, point monde (3), normale (3).
     */
    public static final int RAY_OUTPUT = 9;

    /**
     * Lance un rayon contre les seuls colliders solides d'une assembly (ADR-158 D2). Hors du collect,
     * il voit le monde du dernier pas, l'état du début du tick (R-651).
     *
     * @param ctx jeton de contexte
     * @param index index du handle de l'assembly
     * @param generation génération du handle de l'assembly
     * @param ray {@link #RAY_INPUT} valeurs : origine en coordonnées monde absolues, direction, portée
     *     en blocs
     * @param out {@link #RAY_OUTPUT} valeurs : {@code out[0]} vaut {@code -1} si rien n'est touché
     * @return {@link #OK}, {@link #E_INVALID_HANDLE} si l'assembly n'existe pas
     */
    public static int raycastAssembly(long ctx, int index, int generation, double[] ray, double[] out) {
        if (ray == null || ray.length < RAY_INPUT || out == null || out.length < RAY_OUTPUT) {
            throw new IllegalArgumentException("un rayon compte " + RAY_INPUT + " valeurs, son impact "
                    + RAY_OUTPUT);
        }
        CROSSINGS.increment();
        return assemblyRaycast(ctx, index, generation, ray, out);
    }

    /** Valeurs que lit {@link #touchesAssembly} : le coin minimal (3), puis le maximal (3). */
    public static final int BOX_INPUT = 6;

    /**
     * Dit si une boîte alignée sur les axes touche un collider solide d'une assembly (ADR-158 D5).
     *
     * @param ctx jeton de contexte
     * @param dimension dimension
     * @param box {@link #BOX_INPUT} valeurs, en coordonnées monde absolues
     * @return 1 si elle en touche un, 0 sinon ; {@link #E_INVALID_BUFFER} pour une boîte vide ou non finie
     */
    public static int touchesAssembly(long ctx, long dimension, double[] box) {
        if (box == null || box.length < BOX_INPUT) {
            throw new IllegalArgumentException("une boîte compte " + BOX_INPUT + " valeurs");
        }
        CROSSINGS.increment();
        return boxTouchesAssembly(ctx, dimension, box);
    }

    /** Mode de {@link #collideBox} : balayer la boîte de son déplacement (ADR-178 D1). */
    public static final int COLLIDE_SWEEP = 0;

    /** Mode de {@link #collideBox} : l'enfoncement le plus profond de la boîte. */
    public static final int COLLIDE_PENETRATION = 1;

    /** Valeurs d'une pose de corps pour {@link #collideBox} : position (3), rotation {@code xyzw} (4). */
    public static final int COLLIDE_POSE = 7;

    /** Valeurs de l'entrée de {@link #collideBox} : le coin minimal, le coin maximal, puis le déplacement. */
    public static final int COLLIDE_INPUT = 9;

    /** Valeurs de la réponse de {@link #collideBox} : touché, corps, part ou profondeur, normale (3), collider, réservée. */
    public static final int COLLIDE_OUTPUT = 8;

    /**
     * Balaie une boîte alignée sur le monde contre les colliders d'une definition posée (ADR-178 D1, CAP-14), sans monde
     * physique : le serveur la pose à son dernier tick, le client à la pose qu'il dessine. Lecture seule.
     *
     * @param ctx jeton de contexte
     * @param definition empreinte de la definition, celle de sa compilation
     * @param mode {@link #COLLIDE_SWEEP} ou {@link #COLLIDE_PENETRATION}
     * @param poses la pose monde de chaque corps, dans l'ordre de la definition : {@link #COLLIDE_POSE} valeurs chacune
     * @param poseCount le nombre de corps ; celui de la definition
     * @param input {@link #COLLIDE_INPUT} valeurs : la boîte (min, max) en coordonnées monde, puis son déplacement
     * @param out {@link #COLLIDE_OUTPUT} valeurs : touché (0 ou 1), corps, part du déplacement parcourue (ou profondeur),
     *     normale du collider vers la boîte, rang du collider dans ce corps (ADR-191 D5), une case à zéro
     * @return {@link #OK} ; {@link #E_INVALID_HANDLE} pour une definition inconnue ; {@link #E_INVALID_BUFFER} si le
     *     nombre de corps n'est pas celui de la definition ou si une valeur n'est pas finie
     */
    public static int collideBox(
            long ctx, long definition, int mode, double[] poses, int poseCount, double[] input, double[] out) {
        checkCollide(poses, poseCount, input, out);
        CROSSINGS.increment();
        return collideBoxDefinition(ctx, definition, mode, poses, poseCount, input, out);
    }

    /**
     * Comme {@link #collideBox}, contre les formes d'une assembly : celles que sa déformation a refaites, sinon celles de sa
     * definition (ADR-238 D6, CAP-123). Le serveur seul : le monde d'un client ne tient pas ces formes.
     *
     * @param ctx jeton de contexte
     * @param index l'index du handle de l'assembly
     * @param generation sa génération
     * @param definition empreinte de sa definition
     * @param mode {@link #COLLIDE_SWEEP} ou {@link #COLLIDE_PENETRATION}
     * @param poses la pose monde de chaque corps
     * @param poseCount le nombre de corps
     * @param input la boîte, puis son déplacement
     * @param out la réponse, celle de {@link #collideBox}
     * @return comme {@link #collideBox} ; une assembly inconnue du natif a les formes de sa definition
     */
    public static int collideBox(long ctx, int index, int generation, long definition, int mode, double[] poses,
            int poseCount, double[] input, double[] out) {
        checkCollide(poses, poseCount, input, out);
        CROSSINGS.increment();
        return collideBoxAssembly(ctx, index, generation, definition, mode, poses, poseCount, input, out);
    }

    private static void checkCollide(double[] poses, int poseCount, double[] input, double[] out) {
        if (poses == null || poseCount <= 0 || poses.length < poseCount * COLLIDE_POSE) {
            throw new IllegalArgumentException("une pose compte " + COLLIDE_POSE + " valeurs, par corps");
        }
        if (input == null || input.length < COLLIDE_INPUT) {
            throw new IllegalArgumentException("l'entrée compte " + COLLIDE_INPUT + " valeurs");
        }
        if (out == null || out.length < COLLIDE_OUTPUT) {
            throw new IllegalArgumentException("la réponse compte " + COLLIDE_OUTPUT + " valeurs");
        }
    }

    // --- Cycle de rendu (IF-05, ADR-154) ------------------------------------

    /** Taille de {@code AxionCameraDesc}, en octets (ADR-154 D3). */
    public static final int CAMERA_DESC_BYTES = 112;

    /** Taille d'un candidat de {@code RENDER_IN}, en octets (ADR-154 D3, ADR-157 D2). */
    public static final int RENDER_CANDIDATE_BYTES = 64;

    /** Nombre de valeurs qu'écrit {@link #prepareRender}, une par champ d'{@code AxionRenderResult}. */
    public static final int RENDER_PREPARE_SLOTS = 8;

    /** Index des candidats retenus dans le résultat de {@link #prepareRender}. */
    public static final int RENDER_INSTANCE_COUNT = 0;

    /** Index de l'estimation des triangles. */
    public static final int RENDER_TRIANGLE_ESTIMATE = 5;

    /** Index de l'identifiant de frame, à rendre par {@link #releaseRender}. */
    public static final int RENDER_FRAME_ID = 6;

    /** Index des drapeaux. */
    public static final int RENDER_FLAGS = 7;

    /** Drapeau du résultat : partiel, l'échéance passée (R-300). */
    public static final int RENDER_DEGRADED = 1;

    /**
     * Drapeau du résultat : la frame dépassait {@code budgets.max_visible_instances} ; elle est descendue
     * d'un niveau de détail et ses retenus les plus lointains ont été écartés (C-64, étape 6).
     */
    public static final int RENDER_CAPPED = 1 << 1;

    /**
     * Prépare une frame de rendu (IF-05, §4.7) : le natif lit les candidats déjà écrits dans
     * {@code RENDER_IN}, les culle, et dépose les retenus dans {@code RENDER_OUT}, valides jusqu'à
     * {@link #releaseRender} (R-301). L'appel ne prend pas le verrou que tient le pas physique
     * (ADR-154 D2).
     *
     * @param ctx jeton de contexte
     * @param camera {@code AxionCameraDesc}, {@link #CAMERA_DESC_BYTES} octets little-endian
     * @param partialTick fraction de tick de la frame
     * @param budgetNs budget de la préparation, {@code budgets.render_prep_ns}
     * @param out tableau d'au moins {@link #RENDER_PREPARE_SLOTS} éléments
     * @return {@link #OK}, ou un code d'erreur négatif
     */
    public static int prepareRender(long ctx, byte[] camera, float partialTick, long budgetNs, long[] out) {
        if (camera == null || camera.length != CAMERA_DESC_BYTES) {
            throw new IllegalArgumentException("la caméra fait " + CAMERA_DESC_BYTES + " octets");
        }
        if (out == null || out.length < RENDER_PREPARE_SLOTS) {
            throw new IllegalArgumentException(
                    "le tableau de préparation compte au moins " + RENDER_PREPARE_SLOTS + " éléments");
        }
        CROSSINGS.increment();
        return renderPrepare(ctx, camera, partialTick, budgetNs, out);
    }

    /**
     * Pousse des commandes d'animation au contexte de rendu (ADR-155, ABI 10) : chacune un en-tête de
     * 16 octets (id du candidat, réservé, handle d'asset), une commande de 40 octets et ses nodes de
     * masque. L'appel ne prend pas le verrou que tient le pas physique (ADR-154 D2).
     *
     * @param ctx jeton de contexte
     * @param commands les commandes, little-endian
     * @return le nombre de commandes appliquées, ou un code d'erreur négatif ({@link #E_INVALID_BUFFER} si
     *     le tampon est tronqué : rien n'est alors appliqué)
     */
    public static int animateRender(long ctx, byte[] commands) {
        if (commands == null) {
            throw new IllegalArgumentException("commandes attendues");
        }
        CROSSINGS.increment();
        return renderAnimate(ctx, commands);
    }

    /**
     * Remet au rendu natif le profil de qualité de DM-18 ({@code axion_set_quality}, ADR-192 D6). Il vaut
     * jusqu'au prochain appel.
     *
     * @param ctx jeton de contexte
     * @param profile les seize octets de DM-18
     * @return {@link #OK}, {@link #E_INVALID_BUFFER} pour un profil mal formé, ou {@link #E_INVALID_HANDLE}
     */
    public static int setQualityProfile(long ctx, byte[] profile) {
        if (profile == null) {
            throw new IllegalArgumentException("profil attendu");
        }
        CROSSINGS.increment();
        return setQuality(ctx, profile);
    }

    /**
     * Libère une frame de rendu (R-301).
     *
     * @param ctx jeton de contexte
     * @param frameId identifiant rendu par {@link #prepareRender}
     * @return {@link #OK}, ou {@link #E_INVALID_HANDLE} si la frame n'est pas celle en vol
     */
    public static int releaseRender(long ctx, int frameId) {
        CROSSINGS.increment();
        return renderRelease(ctx, frameId);
    }

    // --- Géométrie de debug (C-67, ADR-121) --------------------------------

    /**
     * Overlay {@code colliders} : bit 0 du masque, rang de l'overlay dans la liste du §31.4
     * (ADR-121).
     */
    public static final long OVERLAY_COLLIDERS = 1L;

    /** Overlay {@code aabb} : bit 1 (amendement A1 d'ADR-121). */
    public static final long OVERLAY_AABB = 1L << 1;

    /** Overlay {@code bodies} : bit 2 (A1). */
    public static final long OVERLAY_BODIES = 1L << 2;

    /** Overlay {@code contacts} : bit 3 (A1). */
    public static final long OVERLAY_CONTACTS = 1L << 3;

    /** Overlay {@code normals} : bit 4 (A1). */
    public static final long OVERLAY_NORMALS = 1L << 4;

    /** Overlay {@code joints} : bit 5 (ADR-151 D7). */
    public static final long OVERLAY_JOINTS = 1L << 5;

    /** Overlay {@code limits} : bit 6 (ADR-151 D7). */
    public static final long OVERLAY_LIMITS = 1L << 6;

    /** {@code raycasts} : le rayon de chaque roue (ADR-159). */
    public static final long OVERLAY_RAYCASTS = 1L << 7;

    /** {@code wheels} : le cercle de chaque roue (ADR-159). */
    public static final long OVERLAY_WHEELS = 1L << 8;

    /** {@code suspension} : de l'ancrage au centre de chaque roue (ADR-159). */
    public static final long OVERLAY_SUSPENSION = 1L << 9;

    /** Overlay {@code deform_lattice} : bit 17 (ADR-249). */
    public static final long OVERLAY_DEFORM_LATTICE = 1L << 17;

    /** Overlay {@code deform_heat} : bit 18 (ADR-249). */
    public static final long OVERLAY_DEFORM_HEAT = 1L << 18;

    /** Overlay {@code strain} : bit 19 (ADR-249). */
    public static final long OVERLAY_STRAIN = 1L << 19;

    /** Overlay {@code world_tiles} : bit 30 (A1). */
    public static final long OVERLAY_WORLD_TILES = 1L << 30;

    /** Overlay {@code center_of_mass} : bit 31 (A1). */
    public static final long OVERLAY_CENTER_OF_MASS = 1L << 31;

    /** Overlay {@code bones} : bit 10, tracé par le contexte de rendu (ADR-155, tranche 6b). */
    public static final long OVERLAY_BONES = 1L << 10;

    /** Overlay {@code nodes} : bit 11, tracé par le contexte de rendu (ADR-155, tranche 6b). */
    public static final long OVERLAY_NODES = 1L << 11;

    /** Overlay {@code pivots} : bit 12, tracé par le contexte de rendu (ADR-155, tranche 6b). */
    public static final long OVERLAY_PIVOTS = 1L << 12;

    /**
     * Dépose dans {@code AXION_BUF_DEBUG} la géométrie des overlays demandés (ADR-121 et son
     * amendement A1) : corps d'assembly et tuiles de la dimension, les plus proches de la caméra
     * d'abord, au plus {@code maxSegments} segments, chaque plage dans son repère (schéma 2) ;
     * {@code out[0]} reçoit la taille de la charge utile.
     *
     * <p>À n'appeler que lorsqu'un overlay est allumé (R-800). Lecture seule côté natif.
     *
     * @param ctx jeton de contexte
     * @param overlayMask overlays demandés, parmi les neuf {@code OVERLAY_*}
     * @param dimension identifiant de dimension, celui des commandes de simulation
     * @param cameraX position monde de la caméra
     * @param cameraY position monde de la caméra
     * @param cameraZ position monde de la caméra
     * @param maxSegments budget de segments, positif ou nul
     * @param out tableau d'au moins un élément
     * @return {@link #OK}, ou {@link #E_INVALID_BUFFER} pour un masque, une caméra ou un
     *     budget refusé
     */
    public static int fillDebug(
            long ctx,
            long overlayMask,
            long dimension,
            double cameraX,
            double cameraY,
            double cameraZ,
            int maxSegments,
            long[] out) {
        if (out == null || out.length < 1) {
            throw new IllegalArgumentException("le tableau de debug compte au moins un élément");
        }
        CROSSINGS.increment();
        return debugFill(ctx, overlayMask, dimension, cameraX, cameraY, cameraZ, maxSegments, out);
    }

    /**
     * Dépose dans {@code RENDER_DEBUG} la géométrie des overlays de l'animation demandés — {@link #OVERLAY_BONES},
     * {@link #OVERLAY_NODES}, {@link #OVERLAY_PIVOTS} — pour les instances animées que la dernière frame préparée a
     * retenues, à la pose qu'elle leur a donnée (ADR-155, tranche 6b) : repère d'origine, relatif à la caméra de
     * cette frame, chaque plage sans handle ; les plus proches d'abord, au plus {@code maxSegments} segments
     * (schéma 2 de {@code DEBUG}). {@code out[0]} reçoit la taille de la charge utile.
     *
     * <p>Ne prend pas le verrou que tient le pas physique (ADR-154 D2). À n'appeler que lorsqu'un de ces overlays
     * est allumé (R-2280).
     *
     * @param ctx jeton de contexte
     * @param overlayMask overlays demandés, parmi les trois de l'animation
     * @param maxSegments budget de segments, positif ou nul
     * @param out tableau d'au moins un élément
     * @return {@link #OK}, ou {@link #E_INVALID_BUFFER} pour un masque ou un budget refusé
     */
    public static int fillRenderDebug(long ctx, long overlayMask, int maxSegments, long[] out) {
        if (out == null || out.length < 1) {
            throw new IllegalArgumentException("le tableau de debug compte au moins un élément");
        }
        CROSSINGS.increment();
        return renderDebug(ctx, overlayMask, maxSegments, out);
    }
}

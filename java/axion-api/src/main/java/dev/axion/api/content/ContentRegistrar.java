package dev.axion.api.content;

import dev.axion.api.Experimental;

/**
 * Ce que reçoit un {@link ContentProvider} : le moyen de déclarer à AXION le contenu de son mod (ADR-162 D3).
 *
 * <p>Tout ce qu'un mod enregistre vit dans son propre espace de noms, son modId : AXION le tient de Forge,
 * qui certifie l'expéditeur du message, et un mod ne peut pas enregistrer au nom d'un autre. Remplacer
 * l'entrée d'un autre mod se fait explicitement, par {@link #replace}.
 *
 * <p>Thread : celui qui appelle le fournisseur, le thread principal, pendant la phase d'enregistrement.
 * Hors de cette phase, toute méthode lève {@link IllegalStateException}. Les erreurs de contenu (fichier
 * illisible, doublon, cible de remplacement inconnue) ne lèvent pas : elles sont consignées, avec le mod
 * propriétaire, la source et l'identifiant, et l'entrée fautive est écartée.
 */
@Experimental
public interface ContentRegistrar {

    /** {@return le modId du mod qui enregistre, espace de noms de toutes ses entrées} */
    String modId();

    /**
     * Enregistre tout le contenu d'un dossier du JAR de ce mod, et rien d'autre.
     *
     * <p>Sous ce dossier, chaque famille a le sien ({@link ContentKind#folder()}) ; un fichier
     * {@code definitions/vehicules/patrouille.json} devient la definition {@code <modId>:vehicules/patrouille}.
     * Effet : les fichiers sont lus pendant l'appel. Coût : la lecture du dossier.
     *
     * @param folder chemin du dossier, relatif à la racine du JAR, par exemple {@code "axion/"}
     * @throws IllegalArgumentException si le dossier est vide, absolu ou remonte au-dessus de la racine
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    void registerFolder(String folder);

    /**
     * Remplace l'entrée d'un autre mod par un fichier du JAR de ce mod.
     *
     * <p>La trace nomme les deux mods. Deux mods qui remplacent la même entrée sont refusés tous les deux, en
     * les nommant ; une cible qui n'existe pas est refusée de même.
     *
     * @param kind famille de l'entrée remplacée
     * @param target identifiant de l'entrée remplacée, {@code <ns>:<chemin>}, d'un autre mod
     * @param file fichier du JAR de ce mod qui la remplace, relatif à la racine du JAR
     * @throws IllegalArgumentException si l'identifiant est mal formé, ou appartient à ce mod
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    void replace(ContentKind kind, String target, String file);

    /**
     * Enregistre une definition construite en Java (ADR-162 D3, D4) : la definition {@code <modId>:<name>}, comme le
     * ferait le fichier {@code definitions/<name>.json} d'un dossier enregistré par {@link #registerFolder}.
     *
     * <p>Elle suit ensuite le chemin d'un fichier : le même schéma la valide au chargement, et sa forme canonique a
     * la même empreinte qu'un fichier de même contenu. Un fichier et une definition Java de même nom sont un doublon,
     * refusé en nommant les deux. Une erreur de contenu ne lève pas : elle est consignée, avec le mod et la source.
     *
     * @param name chemin de la definition dans l'espace de noms du mod, sans extension, par exemple
     *     {@code "vehicules/patrouille"}
     * @param definition le document, construit par le builder ou par {@link DefinitionDocument#of}
     * @throws IllegalArgumentException si le nom est vide, porte une extension, ou sort de {@code [a-z0-9_./-]}
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    void register(String name, DefinitionDocument definition);

    /**
     * Remplace la definition d'un autre mod par une definition construite en Java, comme {@link #replace(ContentKind,
     * String, String)} le fait par un fichier.
     *
     * @param target identifiant de la definition remplacée, {@code <ns>:<chemin>}, d'un autre mod
     * @param definition le document qui la remplace
     * @throws IllegalArgumentException si l'identifiant est mal formé, ou appartient à ce mod
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    void replace(String target, DefinitionDocument definition);

    /**
     * Enregistre des correspondances bloc vers matériau écrites en Java (§11.4, ADR-180), comme le ferait le fichier
     * {@code block_materials/<name>.json} d'un dossier enregistré par {@link #registerFolder} : elles se fusionnent avec
     * celles des fichiers, dans l'ordre des identifiants. Un fichier et des correspondances Java de même nom sont un
     * doublon, refusé en nommant les deux. Une erreur de contenu ne lève pas : elle est consignée au chargement.
     *
     * @param name chemin dans l'espace de noms du mod, sans extension, par exemple {@code "sols"}
     * @param mapping les correspondances
     * @throws IllegalArgumentException si le nom est vide, porte une extension, ou sort de {@code [a-z0-9_./-]}
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerBlockMaterials(String name, BlockMaterialMapping mapping) {
        throw new UnsupportedOperationException("registerBlockMaterials : ce registraire n'enregistre pas de"
                + " correspondances");
    }

    /**
     * Remplace les correspondances d'un autre mod par des correspondances écrites en Java, comme
     * {@link #replace(ContentKind, String, String)} le fait par un fichier.
     *
     * @param target identifiant des correspondances remplacées, {@code <ns>:<chemin>}, d'un autre mod
     * @param mapping les correspondances qui les remplacent
     * @throws IllegalArgumentException si l'identifiant est mal formé, ou appartient à ce mod
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void replaceBlockMaterials(String target, BlockMaterialMapping mapping) {
        throw new UnsupportedOperationException("replaceBlockMaterials : ce registraire n'enregistre pas de"
                + " correspondances");
    }

    /**
     * Enregistre un contrôleur de véhicule (ADR-167 D9, registre {@code axion:vehicle_controller}) : le contrôleur
     * {@code <modId>:<name>}, qu'une definition nomme ({@code vehicle.controllers}) ou que l'API attache à une
     * instance. Il s'enregistre sur le serveur comme chez le client, avec le mod qui le livre : un joueur sans ce mod ne
     * rejoint pas un serveur dont une definition le nomme (ADR-165). Un contrôleur de même nom déjà enregistré par ce
     * mod est un doublon, refusé et consigné.
     *
     * @param name chemin du contrôleur dans l'espace de noms du mod, par exemple {@code "turbo"}
     * @param controller le contrôleur
     * @throws IllegalArgumentException si le nom est vide ou sort de {@code [a-z0-9_./-]}
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    void registerController(String name, dev.axion.api.vehicle.VehicleController controller);

    /**
     * Enregistre un paramètre propre à ce mod (ADR-167 D1) : {@code <modId>:<name>}, que ses contrôleurs lisent. Il
     * existe sur un véhicule dès qu'un contrôleur de ce mod y est attaché — par sa definition ou par l'API —, à la base
     * donnée (décision de Killian du 2026-11-12) ; il se règle et se compose comme ceux d'AXION, dans ses bornes, mais
     * n'agit pas sur le moteur physique.
     *
     * @param name chemin du paramètre dans l'espace de noms du mod, par exemple {@code "boost_max"}
     * @param unit son unité, vide pour un facteur ou un rapport
     * @param base sa valeur sans réglage
     * @param limit les valeurs qu'il peut prendre : un réglage qui en sortirait est refusé
     * @throws IllegalArgumentException si le nom est vide ou sort de {@code [a-z0-9_./-]}, si la base n'est pas finie
     *     ou sort de {@code limit}
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    void registerParameter(String name, String unit, double base, dev.axion.api.assembly.Parameters.Range limit);

    /**
     * Enregistre un widget du tableau de bord (ADR-170 D6) : le widget {@code <modId>:<name>}, qu'une definition nomme
     * ({@code dashboard.widgets}). Il s'enregistre sur le serveur comme chez le client, avec le mod qui le livre ; seul
     * le client l'appelle. Un joueur sans ce mod ne rejoint pas un serveur dont une definition le nomme (ADR-165). Un
     * widget de même nom déjà enregistré par ce mod est un doublon, refusé et consigné.
     *
     * @param name chemin du widget dans l'espace de noms du mod, par exemple {@code "compte_tours"}
     * @param widget le widget
     * @throws IllegalArgumentException si le nom est vide ou sort de {@code [a-z0-9_./-]}
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    void registerDashboardWidget(String name, dev.axion.api.hud.DashboardWidget widget);

    /**
     * Enregistre une source d'entrées pour les véhicules : le fournisseur {@code <modId>:<name>}, que le moteur
     * questionne à chaque tick du client et qui lui rapporte ce que le joueur assis commande — commandes tenues, rapports,
     * assiette, regard libre, mode de la souris. AXION ne fournit aucune touche : le mod ajoute ses propres
     * {@code KeyMapping} et les lie ici. Un mod en enregistre autant qu'il veut, et les trames de tous se fusionnent.
     *
     * <p>Seul le client l'appelle ; un serveur dédié le garde sans l'appeler, et ne l'exige pas du client : ce n'est pas du
     * contenu partagé. Un fournisseur de même nom déjà enregistré par ce mod est un doublon, refusé et consigné. Un
     * fournisseur qui lève est isolé et consigné ; {@code content.listener_strikes} fautes de suite le désactivent
     * pour la session ({@code E-1012}).
     *
     * <p>Le mod ne doit créer ses {@code KeyMapping} que du côté client : il n'enregistre ce fournisseur que s'il est sur
     * un client, sans quoi un serveur dédié chargerait des classes qu'il n'a pas.
     *
     * @param name chemin du fournisseur dans l'espace de noms du mod, par exemple {@code "clavier"}
     * @param provider le fournisseur
     * @throws IllegalArgumentException si le nom est vide ou sort de {@code [a-z0-9_./-]}
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerInputProvider(String name, dev.axion.api.input.InputProvider provider) {
        throw new UnsupportedOperationException("registerInputProvider : ce registraire n'enregistre pas d'entrées");
    }

    /**
     * Enregistre une source procédurale (ADR-190 D1, CAP-11) : {@code <modId>:<name>}, qu'une definition nomme au
     * schéma 10 partout où une source de l'ANNEXE A.4 se nomme. Elle s'enregistre sur le serveur comme chez le client,
     * avec le mod qui la livre : un joueur sans ce mod ne rejoint pas un serveur dont une definition la nomme
     * (ADR-165). Une definition qui nomme une source que rien n'enregistre est refusée. Un doublon est refusé et
     * consigné.
     *
     * @param name chemin de la source dans l'espace de noms du mod, par exemple {@code "usure"}
     * @param source sa valeur
     * @throws IllegalArgumentException si le nom est vide ou sort de {@code [a-z0-9_./-]}
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerSource(String name, dev.axion.api.vehicle.AddonSource source) {
        throw new UnsupportedOperationException("registerSource : ce registraire n'enregistre pas de sources");
    }

    /**
     * Fait envoyer aux clients les données de ce mod (ADR-190 D3, CAP-11) : ce qu'il écrit sous son modId dans les
     * {@code customData()} d'une assembly part aux clients qui la suivent, et {@code listener} en est prévenu chez eux.
     * Une valeur de plus de {@code net.max_synced_custom_bytes} octets est refusée à l'écriture. Un mod l'enregistre une
     * fois, sur le serveur comme chez le client ; un second est un doublon refusé et consigné.
     *
     * @param listener prévenu, chez le client, de chaque changement
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerSyncedData(dev.axion.api.assembly.SyncedDataListener listener) {
        throw new UnsupportedOperationException("registerSyncedData : ce registraire n'envoie pas de données");
    }

    /**
     * Enregistre un canal de sortie au client (ADR-190 D2, CAP-11) : {@code <modId>:<name>}, qu'une piste procédurale
     * nomme au schéma 10. Il s'enregistre sur le serveur comme chez le client, avec le mod qui le livre : un joueur
     * sans ce mod ne rejoint pas un serveur dont une definition le nomme (ADR-165). Une definition qui nomme un canal
     * que rien n'enregistre est refusée. Un doublon est refusé et consigné.
     *
     * @param name chemin du canal dans l'espace de noms du mod, par exemple {@code "fumee"}
     * @param sink ce qui reçoit ses valeurs, chez le client
     * @throws IllegalArgumentException si le nom est vide ou sort de {@code [a-z0-9_./-]}
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerChannel(String name, ChannelSink sink) {
        throw new UnsupportedOperationException("registerChannel : ce registraire n'enregistre pas de canaux");
    }

    /**
     * Enregistre le validateur des sections d'extension de ce mod (ADR-190 D4, CAP-11) : chaque entrée de
     * {@code custom} dont la clé est le modId, ou commence par {@code <modId>:}, à la racine d'une definition ou dans
     * une pièce, lui passe au chargement, quel que soit le mod qui livre la definition. Il peut la refuser, et la
     * definition avec elle. Une section dont aucun mod n'a enregistré de validateur reste libre. Un mod n'en
     * enregistre qu'un : un second est un doublon, refusé et consigné.
     *
     * <p>Hors jeu ({@code checkAxionContent}), le code des mods ne se charge pas : chaque section est dite non
     * vérifiée.
     *
     * @param validator le validateur
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerDefinitionSection(SectionValidator validator) {
        throw new UnsupportedOperationException("registerDefinitionSection : ce registraire ne juge pas les sections");
    }

    /**
     * Enregistre un écouteur des attaches (ADR-171 D4, CAP-16) : il suit chaque attache posée ou défaite sur le serveur,
     * et peut en refuser. Les écouteurs sont appelés dans l'ordre des mods, puis de leur enregistrement.
     *
     * @param listener l'écouteur
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    void registerAttachmentListener(dev.axion.api.attach.AttachmentListener listener);

    /**
     * Enregistre un écouteur du dommage (ADR-243 D2, CAP-11) : il juge les impacts entrés par Java, peut refuser ou réduire les
     * chocs physiques d'une assembly pour un tick, et reçoit les gros dégâts. Les écouteurs sont appelés dans l'ordre des mods,
     * puis de leur enregistrement.
     *
     * @param listener l'écouteur
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerDamageListener(dev.axion.api.damage.DamageListener listener) {
        throw new UnsupportedOperationException("registerDamageListener : ce registraire ne suit pas le dommage");
    }

    /**
     * Enregistre un autorisateur des commandes d'AXION (ADR-243 D12) : il dit qui peut les lancer, à la place du niveau
     * d'opérateur ; le premier avis qu'un autorisateur donne l'emporte, et sans avis les permissions de Forge décident.
     *
     * @param authorizer l'autorisateur
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerCommandAuthorizer(CommandAuthorizer authorizer) {
        throw new UnsupportedOperationException("registerCommandAuthorizer : ce registraire ne suit pas les commandes");
    }

    /**
     * Enregistre un écouteur des sièges (ADR-174 D1, CAP-11) : il suit chaque montée et chaque descente sur le serveur,
     * et peut refuser une montée ou une descente voulue. Les écouteurs sont appelés dans l'ordre des mods, puis de leur
     * enregistrement.
     *
     * @param listener l'écouteur
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerSeatListener(dev.axion.api.assembly.SeatListener listener) {
        throw new UnsupportedOperationException("registerSeatListener : ce registraire ne suit pas les sièges");
    }

    /**
     * Enregistre un écouteur de ce que les assemblies portent (ADR-178, CAP-14) : au serveur, chaque entité qui se pose sur
     * une assembly ou la quitte. Les écouteurs sont appelés dans l'ordre des mods, puis de leur enregistrement.
     *
     * @param listener l'écouteur
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerCarryListener(dev.axion.api.assembly.CarryListener listener) {
        throw new UnsupportedOperationException("registerCarryListener : ce registraire ne suit pas ce qui est porté");
    }

    /**
     * Enregistre une source de voie (ADR-218 D2, CAP-19) sous {@code <modId>:<nom>} : les voies qu'elle fournit, les véhicules
     * sur rails les suivent comme celles des blocs de rail. Le mod est exigé des clients à la connexion (R-1640).
     *
     * @param name son nom dans l'espace du mod
     * @param provider la source
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerRailProvider(String name, dev.axion.api.vehicle.RailProvider provider) {
        throw new UnsupportedOperationException("registerRailProvider : ce registraire ne fournit pas de voies");
    }

    /**
     * Enregistre un écouteur des bogies sur rails (ADR-218 D10, CAP-19) : au serveur, chaque section dont un bogie entre en
     * marche ou sort, chaque pose sur une voie et chaque déraillement. Les écouteurs sont appelés dans l'ordre des mods, puis
     * de leur enregistrement.
     *
     * @param listener l'écouteur
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerRailListener(dev.axion.api.vehicle.RailListener listener) {
        throw new UnsupportedOperationException("registerRailListener : ce registraire ne suit pas les bogies sur rails");
    }

    /**
     * Enregistre un écouteur des pieds d'un marcheur (ADR-219 D9, CAP-64) : au serveur, chaque pied qui se pose ou se lève.
     * Les écouteurs sont appelés dans l'ordre des mods, puis de leur enregistrement.
     *
     * @param listener l'écouteur
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerLegListener(dev.axion.api.vehicle.LegListener listener) {
        throw new UnsupportedOperationException("registerLegListener : ce registraire ne suit pas les pieds");
    }

    /**
     * Enregistre un écouteur de la vie des assemblies (ADR-187 D1, CAP-11) : au serveur, chaque apparition et chaque
     * disparition, avec sa cause. Les écouteurs sont appelés dans l'ordre des mods, puis de leur enregistrement.
     *
     * @param listener l'écouteur
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerAssemblyListener(dev.axion.api.assembly.AssemblyListener listener) {
        throw new UnsupportedOperationException("registerAssemblyListener : ce registraire ne suit pas la vie des"
                + " assemblies");
    }

    /**
     * Enregistre un écouteur des chocs (ADR-187 D2, CAP-11) : au serveur, ceux d'au moins l'impulsion que l'écouteur
     * déclare. Les écouteurs sont appelés dans l'ordre des mods, puis de leur enregistrement.
     *
     * @param listener l'écouteur
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerContactListener(dev.axion.api.assembly.ContactListener listener) {
        throw new UnsupportedOperationException("registerContactListener : ce registraire ne suit pas les chocs");
    }

    /**
     * Enregistre un écouteur de ce qu'avale l'aspiration d'un propulseur (ADR-214 D9, CAP-92) : au serveur, chaque entité
     * ou item que le cône d'{@code intake} amène à l'entrée, que l'écouteur peut refuser d'avaler. Les écouteurs sont
     * appelés dans l'ordre des mods, puis de leur enregistrement.
     *
     * @param listener l'écouteur
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerThrusterIngestListener(dev.axion.api.assembly.ThrusterIngestListener listener) {
        throw new UnsupportedOperationException("registerThrusterIngestListener : ce registraire ne suit pas ce que"
                + " avale un propulseur");
    }

    /**
     * Enregistre un écouteur des commandes du conducteur (ADR-187 D3, CAP-11) : au serveur, chaque changement de l'entrée
     * appliquée à son siège, sans pouvoir la modifier. Les écouteurs sont appelés dans l'ordre des mods, puis de leur
     * enregistrement.
     *
     * @param listener l'écouteur
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerDriverInputListener(dev.axion.api.assembly.DriverInputListener listener) {
        throw new UnsupportedOperationException("registerDriverInputListener : ce registraire ne suit pas les"
                + " commandes du conducteur");
    }

    /**
     * Enregistre un écouteur de la qualité (ADR-191 D7, R-1769, CAP-11) : il apprend chaque changement, une fois, avec
     * sa cause. Chez un client, sur le thread client : les niveaux et les crans du rendu ; sur un serveur, sur son
     * thread : le palier de la simulation. Les écouteurs sont appelés dans l'ordre des mods, puis de leur
     * enregistrement.
     *
     * @param listener l'écouteur
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerQualityListener(dev.axion.api.quality.QualityListener listener) {
        throw new UnsupportedOperationException("registerQualityListener : ce registraire ne suit pas la qualité");
    }

    /**
     * Enregistre un écouteur des événements de contenu (ADR-174 D2, CAP-02) : au serveur, chaque événement émis ; chez
     * un client, ceux qui lui sont envoyés. Les écouteurs sont appelés dans l'ordre des mods, puis de leur
     * enregistrement.
     *
     * @param listener l'écouteur
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerContentEventListener(dev.axion.api.assembly.ContentEventListener listener) {
        throw new UnsupportedOperationException("registerContentEventListener : ce registraire ne suit pas les"
                + " événements");
    }

    /**
     * Enregistre un écouteur des interactions (ADR-174 D1, CAP-11) : il suit chaque interaction d'un joueur sur le
     * serveur, et peut en refuser. Les écouteurs sont appelés dans l'ordre des mods, puis de leur enregistrement.
     *
     * @param listener l'écouteur
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerInteractionListener(dev.axion.api.assembly.InteractionListener listener) {
        throw new UnsupportedOperationException("registerInteractionListener : ce registraire ne suit pas les"
                + " interactions");
    }

    /**
     * Enregistre une action (ADR-174 D6, CAP-38) : {@code <modId>:<name>}, qu'une étape de la liste {@code actions}
     * d'une interaction nomme, au schéma 7. Elle s'enregistre sur le serveur comme chez le client, avec le mod qui la
     * livre : un joueur sans ce mod ne rejoint pas un serveur dont une definition la nomme (ADR-165). Une definition qui
     * nomme une action que rien n'enregistre avertit, et l'étape ne fait rien. Un doublon est refusé et consigné.
     *
     * @param name chemin de l'action dans l'espace de noms du mod, par exemple {@code "klaxon_long"}
     * @param handler ce qu'elle fait
     * @throws IllegalArgumentException si le nom est vide ou sort de {@code [a-z0-9_./-]}
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerAction(String name, dev.axion.api.assembly.ActionHandler handler) {
        throw new UnsupportedOperationException("registerAction : ce registraire n'enregistre pas d'actions");
    }

    /**
     * Enregistre une interaction (ADR-174 D6, CAP-38) : {@code <modId>:<name>}, qu'une entrée {@code interaction} nomme
     * dans son {@code action}, au schéma 7. Le nom {@code open_container} rend ce mod responsable de l'interaction
     * {@code open_container} d'AXION, qui n'a pas d'inventaire ; si plusieurs mods l'enregistrent, celui dont
     * l'identifiant vient le premier la tient. Mêmes règles que {@link #registerAction}.
     *
     * @param name chemin de l'interaction dans l'espace de noms du mod, par exemple {@code "coffre"}
     * @param handler ce qu'elle fait
     * @throws IllegalArgumentException si le nom est vide ou sort de {@code [a-z0-9_./-]}
     * @throws IllegalStateException hors de la phase d'enregistrement
     */
    default void registerInteraction(String name, dev.axion.api.assembly.InteractionHandler handler) {
        throw new UnsupportedOperationException("registerInteraction : ce registraire n'enregistre pas"
                + " d'interactions");
    }
}

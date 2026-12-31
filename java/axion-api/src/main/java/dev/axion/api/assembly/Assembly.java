package dev.axion.api.assembly;

import dev.axion.api.Experimental;
import dev.axion.api.content.DefinitionRef;

import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.UUID;
import net.minecraft.world.entity.Entity;

/**
 * Une assembly runtime : l'objet AXION derrière une {@code AxionEntity} (§23.2).
 *
 * <p>Les lectures renvoient un instantané : celui du serveur sur le thread autoritatif, celui que le client a reçu
 * et interpolé sur le thread de rendu. Les méthodes <strong>mutantes</strong> ne s'appellent que sur le thread
 * autoritatif et lèvent {@link IllegalStateException} ailleurs (R-1755). Une assembly dont {@link #isValid()} est faux
 * ne doit plus être utilisée.
 *
 * <p><strong>Une surface réelle</strong> (ADR-162 D1) : forces et impulsions, vitesses, sockets, pièces, structure,
 * déformation, surface, véhicule, particules et attaches y entrent avec le composant qui les rend, en méthodes
 * {@code default}.
 */
@Experimental
public interface Assembly {

    /** {@return l'identifiant stable de l'assembly, celui de son entité}. Thread : quelconque. */
    UUID id();

    /** {@return la definition dont l'assembly est issue}. Thread : quelconque. */
    DefinitionRef definition();

    /**
     * {@return la révision de la definition que l'assembly lit : celle de son document, 1 sans {@code revision} (ADR-175
     * D3)} Elle change quand un rechargement relie l'assembly à une definition révisée. Thread : quelconque.
     */
    default int revision() {
        return 1;
    }

    /** {@return l'entité Minecraft qui porte l'assembly}. Thread : quelconque. */
    Entity entity();

    /**
     * {@return la transformation monde courante du corps racine}
     *
     * <p>Thread : autoritatif ou rendu. L'échelle de cette transformation vaut 1 : l'échelle d'une instance
     * ({@link #scale()}) est celle de sa definition, compilée à cette taille, non un facteur appliqué au monde.
     */
    Transform transform();

    /** {@return le contrôle des animations}. Thread : autoritatif ou rendu. */
    AnimationControl animation();

    /**
     * {@return les données personnalisées des mods tiers} Au client, celles que le serveur envoie (ADR-190 D3), en
     * lecture seule. Thread : autoritatif ; au client, son thread principal.
     */
    CustomData customData();

    /** {@return les variables de contenu de l'assembly (ADR-163 D2)}. Thread : autoritatif. */
    Variables variables();

    /**
     * {@return l'état des nodes de l'assembly, par leur nom dans le modèle (ADR-190 D5)}
     *
     * @throws UnsupportedOperationException pour une implémentation qui ne les expose pas
     */
    default Nodes nodes() {
        throw new UnsupportedOperationException("nodes : cette assembly n'expose pas ses nodes");
    }

    /**
     * {@return les paramètres réglables de l'assembly (ADR-167)} : sa masse, et pour un véhicule son moteur, sa boîte,
     * ses freins, ses pneus… réglés pour elle seule. Thread : autoritatif ; au client, en lecture seulement.
     */
    Parameters parameters();

    /**
     * {@return son véhicule (ADR-159 D11, ADR-167 D9) : son état, ses contrôleurs, son pilotage par un mod ; vide si sa
     * definition n'est pas un véhicule — {@code "kind": "vehicle"} au schéma 12, roues ou non (ADR-204 D4) ; des roues
     * avant} Thread : quelconque ; voir {@link dev.axion.api.vehicle.VehicleControl} pour ses méthodes.
     */
    java.util.Optional<dev.axion.api.vehicle.VehicleControl> vehicle();

    /**
     * {@return ses rails, s'il en déclare (ADR-218 D10) : ses bogies, les poser sur la voie, les faire dérailler} Vide
     * pour une assembly sans {@code vehicle.rail}.
     */
    default java.util.Optional<dev.axion.api.vehicle.Rail> rail() {
        return java.util.Optional.empty();
    }

    /**
     * {@return les voies qu'elle porte, si elle en déclare (ADR-218 D2, D10) : leurs sections et leurs aiguillages}
     * Vide pour une assembly sans {@code rail_tracks}.
     */
    default java.util.Optional<dev.axion.api.vehicle.RailTracks> railTracks() {
        return java.util.Optional.empty();
    }

    /**
     * {@return ses sièges, dans l'ordre de sa definition, chacun avec la pose et l'échelle de son occupant (ADR-177) ;
     * vide sans siège, ou avant que sa definition ne soit prête} Thread : autoritatif uniquement (R-1755).
     */
    default java.util.List<Seat> seats() {
        return java.util.List.of();
    }

    /**
     * {@return l'entité assise à ce siège, vide s'il est libre (ADR-199 D1)} Thread : autoritatif uniquement (R-1755).
     *
     * @param seat le nom du siège, l'un de ceux de {@link #seats()}
     * @throws IllegalArgumentException si la definition n'a pas de siège de ce nom, ou n'est pas encore prête
     */
    default java.util.Optional<net.minecraft.world.entity.Entity> occupant(String seat) {
        throw new UnsupportedOperationException("occupant : cette assembly n'expose pas ses sièges");
    }

    /**
     * {@return le regard de l'occupant du siège nommé, dans le repère du siège (ADR-208 D4)} Vide si le siège ne le
     * demande pas ({@code "look": true} dans la definition), s'il est libre, ou si rien n'en arrive depuis
     * {@code net.extrapolation_max_ms}. Les sources {@code seat.<n>.look_yaw} et {@code .look_pitch} le lisent aussi.
     * Thread : autoritatif uniquement (R-1755).
     *
     * @param seat le nom du siège, l'un de ceux de {@link #seats()}
     * @throws IllegalArgumentException si la definition n'a pas de siège de ce nom, ou n'est pas encore prête
     */
    default java.util.Optional<SeatLook> look(String seat) {
        throw new UnsupportedOperationException("look : cette assembly n'expose pas ses sièges");
    }

    /**
     * Assoit une entité au siège nommé (ADR-199 D1, D2). Les {@link SeatListener} jugent la montée comme celle d'un
     * joueur qui clique. Une entité déjà passagère de cette assembly change de siège, jugée par
     * {@link SeatListener#allowSwitch} et dite par {@link SeatListener#switched} (ADR-174 D1, précision du 2026-12-17).
     * Thread : autoritatif uniquement (R-1755).
     *
     * @param seat le nom du siège
     * @param passenger l'entité à asseoir
     * @return l'issue ; jamais {@code null}
     */
    default SeatResult seat(String seat, net.minecraft.world.entity.Entity passenger) {
        throw new UnsupportedOperationException("seat : cette assembly n'expose pas ses sièges");
    }

    /**
     * Fait descendre l'occupant du siège nommé (ADR-199 D3). C'est une éjection : elle ne se refuse pas (R-712), et
     * l'écouteur reçoit {@code exited(…, "ejected")}. Thread : autoritatif uniquement (R-1755).
     *
     * @param seat le nom du siège
     * @return vrai si quelqu'un en est descendu ; faux si le siège était libre
     * @throws IllegalArgumentException si la definition n'a pas de siège de ce nom, ou n'est pas encore prête
     */
    default boolean eject(String seat) {
        throw new UnsupportedOperationException("eject : cette assembly n'expose pas ses sièges");
    }

    /**
     * {@return son énergie (ADR-176 D3) : le carburant de son réservoir et la charge de sa batterie ; zéro partout si sa
     * definition n'en déclare pas} Thread : autoritatif uniquement (R-1755).
     */
    default Energy energy() {
        throw new UnsupportedOperationException("energy : cette assembly n'expose pas son énergie");
    }

    /**
     * {@return ses charges portées (CAP-34, ADR-217 D7) : ce qui pèse sans être un corps, par le nom que la definition
     * leur donne ; {@link Loads#NONE} si elle n'en déclare pas} Thread : autoritatif uniquement (R-1755).
     */
    @dev.axion.api.Experimental
    default Loads loads() {
        return Loads.NONE;
    }

    /**
     * {@return ses joints (CAP-77, ADR-216 D2) : les lire et commander leurs moteurs, par le nom que la definition leur
     * donne ; {@link Joints#NONE} si elle n'en déclare pas} Thread : autoritatif uniquement (R-1755).
     */
    @dev.axion.api.Experimental
    default Joints joints() {
        return Joints.NONE;
    }

    /**
     * {@return ses attaches (ADR-171 D4) : poser, ancrer et défaire celles de ses sockets, les lire, piloter un treuil}
     * Thread : voir {@link dev.axion.api.attach.Attachments}.
     */
    dev.axion.api.attach.Attachments attachments();

    /** {@return vrai tant que l'assembly existe côté runtime}. Thread : quelconque. */
    boolean isValid();

    /**
     * Retire l'assembly et son entité.
     *
     * <p>Thread : autoritatif uniquement (R-1755). Coût : négligeable. Échec :
     * sans effet si déjà invalide.
     */
    void remove();

    /**
     * {@return la valeur d'une source procédurale (ANNEXE A.4, ou celle d'un mod, ADR-190 D1) à cet instant} —
     * {@code world.time}, {@code world.rain}, {@code var.phares}… Le nom et la valeur sont ceux d'une piste
     * procédurale de la definition : le même code les évalue, et le monde se lit au point de l'assembly (ADR-173 D1).
     *
     * <p>Thread : autoritatif uniquement (R-1755). Coût : la première lecture d'un tick construit la trame, les
     * suivantes la relisent.
     *
     * @param name le nom de la source
     * @throws IllegalArgumentException si le nom n'est ni une source de l'ANNEXE A.4 ni celle qu'un mod a
     *     enregistrée, ou nomme une roue, un siège, un socket ou une variable que la definition n'a pas
     */
    default double source(String name) {
        throw new UnsupportedOperationException("source : cette assembly ne lit pas les sources procédurales");
    }

    /**
     * Émet un événement de contenu que sa definition déclare (ADR-174 D2) : les écouteurs du serveur le reçoivent au
     * tick, et les joueurs que sa déclaration désigne avec le snapshot suivant.
     *
     * <p>Thread : autoritatif uniquement (R-1755).
     *
     * @param event son nom dans {@code events}
     * @param value sa valeur
     * @throws IllegalArgumentException si la definition ne déclare pas cet événement
     */
    default void emit(String event, double value) {
        throw new UnsupportedOperationException("emit : cette assembly n'émet pas d'événements");
    }

    /**
     * {@return ce qui est dans un capteur que sa definition déclare (ADR-174 D5), dans l'ordre d'entrée} Les autres
     * assemblies et les entités ; une qui n'est plus chargée n'y figure pas. L'identité de ce qui entre n'est rendue
     * qu'ici : les événements du capteur ne disent que le compte.
     *
     * <p>Thread : autoritatif uniquement (R-1755).
     *
     * @param sensor le nom du capteur
     * @throws IllegalArgumentException si la definition ne déclare pas ce capteur
     */
    default java.util.List<Entity> sensorOccupants(String sensor) {
        throw new UnsupportedOperationException("sensorOccupants : cette assembly n'a pas de capteurs");
    }

    /**
     * {@return la vitesse de son corps racine, en m/s dans le repère du monde} Nulle pour une assembly endormie,
     * suspendue loin de tout joueur, ou que le moteur physique ne simule pas encore.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @throws IllegalStateException chez un client
     */
    default net.minecraft.world.phys.Vec3 linearVelocity() {
        throw new UnsupportedOperationException("linearVelocity : cette assembly ne dit pas sa vitesse");
    }

    /**
     * {@return la vitesse de rotation de son corps racine, en rad/s autour des axes du monde} Mêmes conditions que
     * {@link #linearVelocity}.
     *
     * @throws IllegalStateException chez un client
     */
    default net.minecraft.world.phys.Vec3 angularVelocity() {
        throw new UnsupportedOperationException("angularVelocity : cette assembly ne dit pas sa vitesse");
    }

    /**
     * {@return le facteur d'échelle de l'instance (ADR-189) : 1 par défaut, celui qu'on lui a demandé par
     * {@link #setScale(double)} ou par {@code /axion scale}} L'échelle effective est ce facteur multiplié par celle de
     * sa definition ({@code scale}, ADR-188). Au client, celui que le serveur a annoncé. Thread : quelconque.
     */
    default double scale() {
        return 1.0;
    }

    /**
     * {@return l'échelle effective des distances de l'ensemble d'assemblies attachées de celle-ci au dernier tick
     * ({@code s_eff}, ADR-207 D5, CAP-113) : 1 près de tout collider et sans échelle de dimension, l'échelle de sa
     * dimension loin de tout, un fondu entre les deux} Son déplacement en blocs est celui de sa vitesse réelle divisé
     * par elle, sur les axes réglés ; {@link #linearVelocity()} reste la vitesse réelle. Au client, celle que le
     * serveur a annoncée. À ne pas confondre avec {@link #scale()}, l'échelle des longueurs de l'instance. Thread :
     * quelconque.
     */
    default double distanceScale() {
        return 1.0;
    }

    /**
     * Pose, au nom d'une cause, une échelle des distances propre à l'assembly (A181, CAP-117) : elle <b>remplace</b> pour
     * elle celle de sa dimension (ADR-207 D5), avec les mêmes bornes, la même bande {@code near}/{@code far} et les mêmes
     * axes. {@link dev.axion.api.physics.DistanceScale#NONE} est un réglage : l'assembly est exemptée de l'échelle de sa
     * dimension ; une échelle plus forte s'applique même dans une dimension qui n'en a pas.
     *
     * <p>Une cause pose au plus un réglage : le reposer le remplace. Plusieurs causes : la plus petite échelle l'emporte
     * (puis les axes horizontaux, puis la plus grande bande), quel que soit l'ordre des appels. Le réglage se sauve avec
     * l'assembly et s'annonce aux clients qui la suivent, dont le monde prédit l'applique comme le serveur.
     *
     * <p>Un ensemble d'assemblies attachées se juge comme un tout : chacune donne l'échelle de son réglage (le sien, ou
     * celui de sa dimension) à la distance du plus proche voisin de l'ensemble, et l'ensemble prend la plus petite — un
     * membre sans échelle le tient à 1. Pour mettre à l'échelle un ensemble entier, réglez chacun de ses membres.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param scale le réglage
     * @param cause qui le pose, {@code espace:chemin} en minuscules, 256 caractères au plus — d'ordinaire l'identifiant du
     *     mod
     * @throws IllegalArgumentException si la cause est mal formée
     * @throws NullPointerException si {@code scale} est {@code null}
     * @throws IllegalStateException chez un client
     */
    @dev.axion.api.Experimental
    default void setDistanceScale(dev.axion.api.physics.DistanceScale scale, String cause) {
        throw new UnsupportedOperationException("setDistanceScale : cette assembly ne règle pas son échelle des distances");
    }

    /**
     * Retire le réglage d'échelle des distances qu'une cause avait posé (A181) ; sans réglage d'aucune cause, l'assembly
     * retrouve l'échelle de sa dimension.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param cause la cause
     * @return vrai si la cause avait posé un réglage
     * @throws IllegalStateException chez un client
     */
    @dev.axion.api.Experimental
    default boolean clearDistanceScale(String cause) {
        throw new UnsupportedOperationException("clearDistanceScale : cette assembly ne règle pas son échelle des distances");
    }

    /**
     * {@return le réglage d'échelle des distances propre à l'assembly qui l'emporte (A181), vide sans réglage : elle suit
     * alors sa dimension} Au client, celui que le serveur a annoncé. Thread : au serveur, autoritatif uniquement ; au
     * client, quelconque.
     */
    @dev.axion.api.Experimental
    default java.util.Optional<dev.axion.api.physics.DistanceScale> ownDistanceScale() {
        return java.util.Optional.empty();
    }

    /**
     * {@return le réglage d'échelle des distances que chaque cause a posé, trié par cause (A181)} Au serveur ; au client,
     * toujours vide. Thread : autoritatif uniquement, au serveur.
     */
    @dev.axion.api.Experimental
    default java.util.Map<String, dev.axion.api.physics.DistanceScale> distanceScaleCauses() {
        return java.util.Map.of();
    }

    /**
     * {@return la vitesse maximale effective de l'assembly, sa source et, au serveur, les causes qui forcent une vitesse
     * (CAP-107, ADR-211 D1)} Elle borne la vitesse réelle de chacun de ses corps. Au client, celle que le serveur a
     * annoncée, de source {@link dev.axion.api.physics.SpeedLimit.Source#DEFAULT} et sans causes. Thread : au serveur,
     * autoritatif uniquement (R-1755), {@link IllegalStateException} ailleurs ; au client, quelconque.
     */
    default dev.axion.api.physics.SpeedLimit speedLimit() {
        return new dev.axion.api.physics.SpeedLimit(dev.axion.api.physics.SpeedLimit.DEFAULT,
                dev.axion.api.physics.SpeedLimit.Source.DEFAULT, java.util.Map.of());
    }

    /**
     * Force la vitesse maximale de l'assembly au nom d'une cause (ADR-211 D4). Elle l'emporte sur la definition et sur le
     * fichier par type de l'administrateur, jamais sur le plafond de la dimension. Une cause force au plus une valeur :
     * la reposer la remplace. Plusieurs causes : la plus petite valeur l'emporte, quel que soit l'ordre des appels. La
     * valeur se sauve avec l'assembly.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param cause qui force, {@code espace:chemin} en minuscules, 256 caractères au plus — d'ordinaire l'identifiant du
     *     mod
     * @param metresPerSecond la vitesse, en m/s, dans ]0 ; {@value dev.axion.api.physics.SpeedLimit#MAX}]
     * @throws IllegalArgumentException si la cause est mal formée ou la vitesse hors domaine
     * @throws IllegalStateException chez un client
     */
    default void forceMaxSpeed(String cause, double metresPerSecond) {
        throw new UnsupportedOperationException("forceMaxSpeed : cette assembly ne règle pas sa vitesse maximale");
    }

    /**
     * {@return la masse de l'assembly, son centre de masse et son tenseur d'inertie, ses corps dynamiques réunis (CAP-114,
     * ADR-211 D10)} Ce que le moteur simule au dernier pas : densités ou masse déclarée, réglages d'instance compris.
     * Vide tant que le moteur ne simule pas l'assembly, ou si elle n'a pas de corps dynamique.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur. Coût : une lecture à la frontière native.
     *
     * @throws IllegalStateException chez un client, ou hors du thread autoritatif
     */
    default java.util.Optional<dev.axion.api.physics.MassProperties> massProperties() {
        throw new UnsupportedOperationException("massProperties : cette assembly ne dit pas sa masse");
    }

    /**
     * Retire la vitesse qu'une cause forçait (ADR-211 D4) ; sans effet si elle n'en forçait aucune.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param cause la cause
     * @throws IllegalStateException chez un client
     */
    default void releaseMaxSpeed(String cause) {
        throw new UnsupportedOperationException("releaseMaxSpeed : cette assembly ne règle pas sa vitesse maximale");
    }

    /**
     * Change l'échelle de l'instance (ADR-189) : ses longueurs — emprise, collisions, masses calculées, sockets, rayons —
     * sont celles de sa definition multipliées par {@code factor}. Le corps natif est recréé au tick suivant, à la manière
     * d'une definition rechargée : son état est repris (vitesses, angles et masses gardent leur valeur ; les longueurs
     * suivent le rapport des facteurs), son corps racine reste où il est, ses occupants gardent leur siège.
     *
     * <p>Le changement est attribué à la cause {@code axion:api} ; pour nommer la sienne, {@link #setScale(double,
     * String)}.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param factor le facteur, de 0,1 à 10, arrondi au millième ; l'échelle effective doit elle aussi tenir de 0,1 à 10
     * @throws IllegalArgumentException si le facteur ou l'échelle effective est hors bornes, ou si le plafond de variantes
     *     {@code content.max_scale_variants} est atteint
     * @throws IllegalStateException chez un client, pour une assembly inerte ou dont la definition n'est pas encore
     *     compilée
     */
    default void setScale(double factor) {
        throw new UnsupportedOperationException("setScale : cette assembly ne se met pas à l'échelle");
    }

    /**
     * Change l'échelle de l'instance comme {@link #setScale(double)}, en nommant qui la demande (ADR-201 D3) : la cause
     * est gardée avec le facteur, sauvegardée, rendue par {@link #scaleCause()} et dite par {@code /axion scale}. Le
     * facteur reste un état — la dernière demande l'emporte —, la cause dit seulement de qui elle vient.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param factor le facteur, de 0,1 à 10, arrondi au millième
     * @param cause qui demande, {@code espace:chemin} en minuscules, 256 caractères au plus — d'ordinaire l'identifiant du
     *     mod
     * @throws IllegalArgumentException si la cause est mal formée, ou pour les raisons de {@link #setScale(double)}
     * @throws IllegalStateException pour les raisons de {@link #setScale(double)}
     */
    default void setScale(double factor, String cause) {
        throw new UnsupportedOperationException("setScale : cette assembly ne se met pas à l'échelle");
    }

    /**
     * {@return la cause du facteur d'échelle demandé (ADR-201 D3) : {@code axion:admin} pour {@code /axion scale},
     * {@code axion:api} pour {@link #setScale(double)}, celle qu'un mod a nommée sinon ; vide tant que personne n'a changé
     * l'échelle de l'instance} Au serveur ; au client, toujours vide.
     */
    default java.util.Optional<String> scaleCause() {
        return java.util.Optional.empty();
    }

    /**
     * {@return la distance de dessin que l'assembly règle pour elle seule, en blocs (ADR-194) ; vide : celle de sa
     * definition vaut ({@code render.max_distance})} Au client, celle que le serveur a annoncée. Thread : quelconque.
     */
    default OptionalDouble renderDistance() {
        return OptionalDouble.empty();
    }

    /**
     * {@return le biais de LOD que l'assembly règle pour elle seule (ADR-194) ; vide : celui de sa definition vaut
     * ({@code render.lod_bias})} Au client, celui que le serveur a annoncé. Thread : quelconque.
     */
    default OptionalInt lodBias() {
        return OptionalInt.empty();
    }

    /**
     * Règle la distance de dessin de l'assembly (ADR-194). Elle remplace celle de sa definition ; les réglages du joueur
     * restent respectés : la distance de dessin est la plus courte des deux. Elle se sauve avec l'assembly et chaque
     * joueur qui la suit la reçoit. Minecraft n'envoie une assembly à un joueur que dans la portée de suivi de son type
     * d'entité (96 blocs, ou la distance de vue du serveur si elle est plus courte) : une distance plus grande ne fait
     * rien voir de plus loin.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param blocks la distance, de 0 à 100 000 ; vide : rendre l'assembly à sa definition
     * @throws IllegalArgumentException hors bornes
     * @throws IllegalStateException chez un client
     */
    default void setRenderDistance(OptionalDouble blocks) {
        throw new UnsupportedOperationException("setRenderDistance : cette assembly ne règle pas son dessin");
    }

    /**
     * Règle le biais de LOD de l'assembly (ADR-194) : négatif, plus de détail ; positif, moins. Il remplace celui de sa
     * definition et s'ajoute à celui du joueur et de la dégradation, la somme bornée de -2 à 3. Il se sauve avec
     * l'assembly et chaque joueur qui la suit le reçoit.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param bias le biais, de -2 à 3 ; vide : rendre l'assembly à sa definition
     * @throws IllegalArgumentException hors bornes
     * @throws IllegalStateException chez un client
     */
    default void setLodBias(OptionalInt bias) {
        throw new UnsupportedOperationException("setLodBias : cette assembly ne règle pas son dessin");
    }

    /**
     * Donne à son corps racine une impulsion, au prochain pas physique, et le réveille. Elle est gardée tant que le
     * moteur physique ne simule pas encore l'assembly ; elle est sans effet sur une assembly suspendue loin de tout
     * joueur (R-612), et un corps fixe ne bouge pas.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param impulse l'impulsion, en N·s dans le repère du monde
     * @param worldPoint le point du monde où elle s'applique, qui fait aussi tourner le corps ; {@code null} : au
     *     centre de masse, sans rotation
     * @throws IllegalArgumentException si une composante n'est pas finie
     * @throws IllegalStateException chez un client
     */
    default void applyImpulse(net.minecraft.world.phys.Vec3 impulse, net.minecraft.world.phys.Vec3 worldPoint) {
        throw new UnsupportedOperationException("applyImpulse : cette assembly ne se pousse pas");
    }

    /**
     * Impose la vitesse linéaire de son corps racine au prochain pas physique, en m/s dans le repère du monde (CAP-114,
     * ADR-211 D10). Ses autres corps suivent d'un mouvement rigide, sa rotation gardée. La vitesse reste bornée par
     * {@link #speedLimit()} : au-delà, elle est ramenée à la borne, comme le moteur le fait à chaque pas. Elle part aux
     * joueurs dans le snapshot suivant, et la prédiction du conducteur la reçoit comme une correction. Une imposition qui
     * attend le corps de l'assembly part avec lui.
     *
     * <p>Une assembly que le serveur tient devant un chunk pas encore prêt (R-649) reste arrêtée : la dernière vitesse
     * imposée pendant l'attente, si elle avance à l'horizontale (0,5 m/s ou plus), devient celle qu'elle reprend ; une vitesse
     * seulement verticale, finie et non nulle, est reprise aussi, avec l'horizontale d'avant. La redire à chaque tick est sans
     * danger.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param velocity la vitesse, en m/s
     * @throws IllegalArgumentException si une composante n'est pas finie
     * @throws IllegalStateException chez un client
     */
    default void setLinearVelocity(net.minecraft.world.phys.Vec3 velocity) {
        throw new UnsupportedOperationException("setLinearVelocity : cette assembly n'impose pas sa vitesse");
    }

    /**
     * Impose sa vitesse angulaire au prochain pas physique, en rad/s dans le repère du monde (CAP-114, ADR-211 D10). Ses
     * corps tournent ensemble autour du centre de masse du corps racine, dont la vitesse linéaire est gardée. Elle reste
     * bornée à 100 rad/s (R-180). Pendant l'attente d'un chunk (R-649), elle suit la règle de {@link #setLinearVelocity}.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param velocity la vitesse angulaire, en rad/s
     * @throws IllegalArgumentException si une composante n'est pas finie
     * @throws IllegalStateException chez un client
     */
    default void setAngularVelocity(net.minecraft.world.phys.Vec3 velocity) {
        throw new UnsupportedOperationException("setAngularVelocity : cette assembly n'impose pas sa vitesse");
    }

    /**
     * Pousse son corps racine pendant le prochain pas physique, à chacun de ses sous-pas, et le réveille (ADR-183 D1,
     * CAP-11). La force ne persiste pas : un mod qui pousse en continu la redonne à chaque tick. Elle est sans effet sur
     * une assembly suspendue loin de tout joueur (R-612), perdue si le moteur ne simule pas encore l'assembly, et un
     * corps fixe ne bouge pas.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param force la force, en newtons dans le repère du monde
     * @param worldPoint le point du monde où elle s'applique au début du pas, qui suit ensuite le corps et le fait
     *     tourner ; {@code null} : au centre de masse, sans rotation
     * @throws IllegalArgumentException si une composante n'est pas finie
     * @throws IllegalStateException chez un client
     */
    default void applyForce(net.minecraft.world.phys.Vec3 force, net.minecraft.world.phys.Vec3 worldPoint) {
        throw new UnsupportedOperationException("applyForce : cette assembly ne se pousse pas");
    }

    /** L'horizon le plus lointain de {@link #terrainAhead}, en blocs : un point de la course regardé par bloc. */
    double MAX_TERRAIN_HORIZON = 1024;

    /** La vitesse horizontale, en m/s, au-dessous de laquelle {@link #terrainAhead} ne voit rien devant : celle de R-648. */
    double MIN_TERRAIN_SPEED = 0.5;

    /**
     * Dit jusqu'où le terrain devant l'assembly est prêt (CAP-130, ADR-233) : la distance, le long de sa vitesse horizontale,
     * avant le premier chunk que le monde ne suivrait pas, complet et à entités chargées étant ce que R-649 teste pour retenir
     * un engin. La lecture ne retient ni ne ralentit rien : un mod qui veut ralentir devant un terrain neuf pose lui-même
     * {@link #forceMaxSpeed} et le relâche par {@link #releaseMaxSpeed}.
     *
     * <p>Les places de l'assembly et de son ensemble attaché sont regardées avec leurs vitesses, la plus proche l'emporte : le
     * serveur les retient ensemble. Une assembly que le serveur tient déjà devant un chunk est lue à la vitesse qu'elle avait, non à
     * l'arrêt où il la tient. Le chunk où une place est déjà ne compte pas. Valable pour toute assembly, pilotée ou non : seule
     * la tenue demande un conducteur ou {@link #requestTrajectoryLoading}.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur. Le client ne sait pas quelles entités le serveur a chargées : la
     * lecture y est refusée plutôt que devinée, et le ralentissement posé au serveur lui parvient par la voie de
     * {@link #speedLimit}. Coût : une lecture de chunk par chunk traversé, au plus un par bloc de l'horizon, à la demande seulement.
     *
     * @param horizonBlocks la portée, en blocs, dans ]0 ; {@value #MAX_TERRAIN_HORIZON}]
     * @return la distance prête et si tout l'est jusqu'à l'horizon
     * @throws IllegalArgumentException si l'horizon n'est pas dans le domaine
     * @throws IllegalStateException chez un client
     */
    default TerrainAhead terrainAhead(double horizonBlocks) {
        throw new UnsupportedOperationException("terrainAhead : cette assembly ne dit pas son terrain");
    }

    /**
     * {@return vrai si le serveur retient l'assembly devant un terrain pas encore prêt (R-649, CAP-130)} Lisible des deux côtés :
     * le client lit ce que le serveur lui a dit. AXION affiche déjà un message discret au conducteur, que le joueur éteint par
     * {@code hud.terrain_hold_message} ; un tableau de bord lit la source {@code vehicle.held}. Thread : autoritatif au serveur, celui
     * du client chez un client.
     */
    default boolean heldByTerrain() {
        return false;
    }

    /** Les ticks au plus d'une demande de chargement de trajectoire : une minute ; un mod la renouvelle. */
    int MAX_TRAJECTORY_LOADING_TICKS = 1200;

    /**
     * Demande au serveur de charger la trajectoire de l'assembly comme celle d'un véhicule piloté, pendant {@code ticks}
     * ticks (CAP-97, ADR-212 Q3) : un engin sans pilote — véhicule autonome, missile — fait charger devant lui les
     * chunks de sa course prédite, les plus proches d'abord, sous les mêmes bornes que les véhicules pilotés
     * ({@code world.trajectory.*}). Tant que la demande court, il reste simulé même loin de tout joueur (R-612) ; finie, il
     * s'endort au-delà de {@code physics.simulation_radius}. La demande ne survit pas à la sauvegarde ; un mod qui la veut plus longue la
     * renouvelle. Le serveur la refuse quand le chargement est coupé ({@code 0} à une borne) ou que
     * {@code world.trajectory.allow_api} vaut {@code false}.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param ticks la durée, de 1 à {@value #MAX_TRAJECTORY_LOADING_TICKS}
     * @return vrai si le serveur l'accorde
     * @throws IllegalArgumentException hors de ces bornes
     * @throws IllegalStateException chez un client
     */
    default boolean requestTrajectoryLoading(int ticks) {
        throw new UnsupportedOperationException("requestTrajectoryLoading : cette assembly ne charge pas sa trajectoire");
    }

    /**
     * Retire la demande de chargement de la trajectoire (ADR-212 Q3) ; les chunks qu'elle tenait expirent seuls. Sans
     * effet sans demande.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @throws IllegalStateException chez un client
     */
    default void cancelTrajectoryLoading() {
        throw new UnsupportedOperationException("cancelTrajectoryLoading : cette assembly ne charge pas sa trajectoire");
    }

    /**
     * Fait tourner son corps racine d'un couple pendant le prochain pas physique, aux conditions de {@link #applyForce}
     * (ADR-183 D1).
     *
     * @param torque le couple, en N·m autour des axes du monde
     * @throws IllegalArgumentException si une composante n'est pas finie
     * @throws IllegalStateException chez un client
     */
    default void applyTorque(net.minecraft.world.phys.Vec3 torque) {
        throw new UnsupportedOperationException("applyTorque : cette assembly ne se tourne pas");
    }

    /**
     * {@return vrai si l'un des corps de l'assembly touche une collision du monde — terrain, blocs — au dernier pas (ADR-243
     * D5)} Valable pour toute assembly, véhicule ou non : c'est le drapeau {@code TOUCHING_GROUND} de l'état de chaque corps,
     * que le natif rapporte à chaque pas. Un corps qui dort garde le dernier contact connu.
     *
     * <p>Thread : autoritatif uniquement (R-1755).
     *
     * @throws IllegalStateException chez un client
     */
    default boolean touchingGround() {
        throw new UnsupportedOperationException("touchingGround : cette assembly ne dit pas son contact au sol");
    }

    /**
     * {@return sa tôle, telle qu'elle est à cet instant (ADR-243 D16) : où elle est partie, par part et par région, et de quoi la
     * redresser} Vide de régions si sa definition n'en a pas, ou chez un client qui n'a pas encore reçu son champ.
     *
     * <p>Thread : autoritatif au serveur (R-1755) ; le thread principal chez un client, en lecture seule.
     *
     * @throws IllegalStateException au serveur, hors du thread autoritatif
     */
    default dev.axion.api.damage.DeformationView deformation() {
        throw new UnsupportedOperationException("deformation : cette assembly ne montre pas sa tôle");
    }

    /**
     * {@return l'identifiant du joueur qui a posé cette assembly, par l'objet ou par {@code /axion spawn} (ADR-241 D7) ; vide si
     * personne ne l'a posée : un mod, une commande sans joueur, le monde} Le poseur, rien d'autre : AXION n'en tire ni clé, ni
     * propriété, ni droit ; un mod qui en veut les bâtit dessus. Sauvegardé avec l'assembly.
     *
     * <p>Thread : autoritatif uniquement (R-1755).
     *
     * @throws IllegalStateException chez un client, qui ne le reçoit pas
     */
    default java.util.Optional<UUID> placer() {
        throw new UnsupportedOperationException("placer : cette assembly ne dit pas qui l'a posée");
    }

    /**
     * {@return les noms des corps que la definition déclare dans {@code bodies}, dans leur ordre (ADR-204 D7)} Une copie ;
     * un corps sans nom n'y est pas, et ne se vise que comme corps racine. Vide pour une definition qui ne déclare pas de
     * corps : l'assembly n'en a qu'un, le corps racine.
     *
     * <p>Thread : autoritatif uniquement (R-1755).
     */
    default java.util.List<String> bodies() {
        return java.util.List.of();
    }

    /**
     * Comme {@link #applyImpulse(net.minecraft.world.phys.Vec3, net.minecraft.world.phys.Vec3)}, sur un corps nommé
     * (ADR-204 D7, CAP-11). Comme elle, non prédite : un appel ponctuel ne se rejoue pas ; ce qui doit l'être passe par
     * un contrôleur ({@code ControllerOutput.force}).
     *
     * @param body le nom du corps dans {@code bodies} ; {@code null} pour le corps racine
     * @param impulse l'impulsion, en N·s dans le repère du monde
     * @param worldPoint le point du monde où elle s'applique ; {@code null} : au centre de masse de ce corps
     * @throws IllegalArgumentException si l'assembly n'a pas ce corps (le message cite ceux qu'elle a), ou si une
     *     composante n'est pas finie
     * @throws IllegalStateException chez un client
     */
    default void applyImpulse(String body, net.minecraft.world.phys.Vec3 impulse,
            net.minecraft.world.phys.Vec3 worldPoint) {
        throw new UnsupportedOperationException("applyImpulse : cette assembly ne se pousse pas par corps");
    }

    /**
     * Comme {@link #applyForce(net.minecraft.world.phys.Vec3, net.minecraft.world.phys.Vec3)}, sur un corps nommé
     * (ADR-204 D7) ; non prédite.
     *
     * @param body le nom du corps dans {@code bodies} ; {@code null} pour le corps racine
     * @param force la force, en newtons dans le repère du monde
     * @param worldPoint le point du monde où elle s'applique au début du pas ; {@code null} : au centre de masse
     * @throws IllegalArgumentException si l'assembly n'a pas ce corps, ou si une composante n'est pas finie
     * @throws IllegalStateException chez un client
     */
    default void applyForce(String body, net.minecraft.world.phys.Vec3 force,
            net.minecraft.world.phys.Vec3 worldPoint) {
        throw new UnsupportedOperationException("applyForce : cette assembly ne se pousse pas par corps");
    }

    /**
     * Comme {@link #applyTorque(net.minecraft.world.phys.Vec3)}, sur un corps nommé (ADR-204 D7) ; non prédite.
     *
     * @param body le nom du corps dans {@code bodies} ; {@code null} pour le corps racine
     * @param torque le couple, en N·m autour des axes du monde
     * @throws IllegalArgumentException si l'assembly n'a pas ce corps, ou si une composante n'est pas finie
     * @throws IllegalStateException chez un client
     */
    default void applyTorque(String body, net.minecraft.world.phys.Vec3 torque) {
        throw new UnsupportedOperationException("applyTorque : cette assembly ne se tourne pas par corps");
    }

    /**
     * Téléporte l'assembly dans son monde (ADR-183 D2, CAP-34) : son corps racine arrive à la position et à
     * l'orientation données au prochain pas physique, et tous ses corps, comme les assemblies que des attaches lui
     * relient, la suivent d'un même mouvement rigide. Les vitesses tournent avec elle, ou s'annulent avec {@code reset}.
     * Un ancrage à un bloc est défait, cause {@code teleported} ; une entité posée dessus, qui n'est pas assise, reste où
     * elle est : elle n'est plus portée. Un mod qui veut l'emmener la téléporte aussi, à la même place sur le corps ; elle est
     * portée de nouveau dès qu'elle y retombe, à son tick suivant ({@link #carried}). Une vitesse imposée au même tick que
     * {@code reset} est effacée : la donner au tick suivant. Le chunk d'arrivée est chargé. L'échelle de la transformation est
     * ignorée.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param transform la pose d'arrivée de son corps racine
     * @param reset vrai pour arriver arrêtée
     * @throws IllegalArgumentException si la position ou la rotation n'est pas finie, la rotation nulle, ou la position
     *     hors des bornes du monde de Minecraft
     * @throws IllegalStateException chez un client
     */
    default void teleport(Transform transform, boolean reset) {
        throw new UnsupportedOperationException("teleport : cette assembly ne se téléporte pas");
    }

    /**
     * Fige l'assembly, ou la rend au moteur (ADR-183 D3, CAP-34). Figée, elle est cinématique : rien ne la pousse, elle
     * porte et bloque ce qui la touche, ses roues et ses moteurs ne tournent pas et rien ne s'y consomme ; ses occupants
     * restent, et les assemblies que des attaches lui relient restent simulées. La sauvegarde la garde figée. Rendue au
     * moteur, elle repart à l'arrêt.
     *
     * <p>Une assembly est figée tant qu'<b>une cause</b> tient (ADR-183, question K) : {@code setFrozen(true)} pose la cause
     * {@link #FREEZE_CAUSE_API}, {@code setFrozen(false)} la retire — et elle seule : le gel d'un administrateur
     * ({@code /axion freeze}) ou d'un autre mod tient encore. Pour nommer la sienne, {@link #freeze(String)}.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param frozen vrai pour la figer
     * @throws IllegalStateException chez un client
     */
    default void setFrozen(boolean frozen) {
        throw new UnsupportedOperationException("setFrozen : cette assembly ne se fige pas");
    }

    /** La cause que {@link #setFrozen(boolean)} pose et retire. */
    String FREEZE_CAUSE_API = "axion:api";

    /**
     * Fige l'assembly pour une cause (ADR-183, question K) : elle l'est tant que l'une des causes tient, et chacune se
     * retire seule, par {@link #unfreeze(String)}. Une cause se nomme {@code espace:chemin} en minuscules, comme celle
     * d'un modificateur — {@code montmod:ascenseur} —, au plus 256 caractères ; seize à la fois au plus. La commande
     * {@code /axion freeze} pose {@code axion:admin}. La sauvegarde les garde.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param cause la cause
     * @throws IllegalArgumentException si la cause est mal formée
     * @throws IllegalStateException chez un client, ou si seize causes tiennent déjà l'assembly
     */
    default void freeze(String cause) {
        throw new UnsupportedOperationException("freeze : cette assembly ne se fige pas");
    }

    /**
     * Retire une cause de gel (ADR-183, question K) ; l'assembly ne repart que si aucune autre ne la tient.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param cause la cause
     * @return vrai si elle était tenue
     * @throws IllegalStateException chez un client
     */
    default boolean unfreeze(String cause) {
        throw new UnsupportedOperationException("unfreeze : cette assembly ne se fige pas");
    }

    /**
     * {@return les causes qui figent l'assembly, dans l'ordre de leur pose ; vide si elle est libre} (ADR-183, question K)
     * Chez un client, vide : il n'en est pas informé.
     *
     * <p>Thread : autoritatif uniquement (R-1755).
     */
    default java.util.List<String> freezeCauses() {
        return java.util.List.of();
    }

    /**
     * {@return vrai si l'assembly est figée, par une cause au moins} (ADR-183 D3) Chez un client, faux : il n'en est pas
     * informé.
     *
     * <p>Thread : autoritatif uniquement (R-1755).
     */
    default boolean isFrozen() {
        return false;
    }

    /**
     * Mène une assembly figée (ADR-183 D4) : au prochain pas physique, son corps racine arrive à la position et à
     * l'orientation données, ses autres corps du même mouvement. Le moteur en déduit sa vitesse, si bien qu'elle pousse
     * et porte ce qu'elle rencontre ; un mouvement continu se redonne à chaque tick. La dernière pose demandée avant un
     * pas l'emporte. L'échelle de la transformation est ignorée. Pour la déplacer d'un coup, voir {@link #teleport}.
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param transform la pose de son corps racine au prochain pas
     * @throws IllegalArgumentException si la position ou la rotation n'est pas finie, la rotation nulle, ou la position
     *     hors des bornes du monde de Minecraft
     * @throws IllegalStateException si l'assembly n'est pas figée, ou chez un client
     */
    default void setKinematicTransform(Transform transform) {
        throw new UnsupportedOperationException("setKinematicTransform : cette assembly ne se mène pas");
    }

    /**
     * Mène un corps nommé d'une assembly figée (ADR-204 D7, Q4) : au prochain pas, ce corps arrive à la pose donnée, les
     * autres restent où ils sont ; le moteur en déduit sa vitesse, si bien qu'il pousse et porte ce qu'il rencontre. Le
     * corps racine ({@code null}, ou le premier de {@code bodies}) mène l'assembly entière, comme
     * {@link #setKinematicTransform(Transform)}. Sur une assembly vivante, la commande des joints viendra au chantier 9
     * (CAP-77).
     *
     * <p>Thread : autoritatif uniquement (R-1755), au serveur.
     *
     * @param body le nom du corps dans {@code bodies} ; {@code null} pour le corps racine
     * @param transform la pose de ce corps au prochain pas
     * @throws IllegalArgumentException si l'assembly n'a pas ce corps, si la position ou la rotation n'est pas finie, la
     *     rotation nulle, ou la position hors des bornes du monde de Minecraft
     * @throws IllegalStateException si l'assembly n'est pas figée, ou chez un client
     */
    default void setKinematicTransform(String body, Transform transform) {
        throw new UnsupportedOperationException("setKinematicTransform : cette assembly ne se mène pas par corps");
    }

    /**
     * {@return les entités que cette assembly porte au serveur (ADR-178, CAP-14)} Celles posées sur un de ses corps ; une
     * copie, dans un ordre quelconque. Les passagers assis n'y sont pas : ils sont des passagers.
     *
     * <p>Une entité y reste tant que sa place sur le corps ne change pas, <b>quelle que soit la vitesse du corps</b> : en chute
     * libre comme lancé vers le haut ou de côté (R-716). Elle en sort quand elle saute ou est projetée, quitte le bord, se pose sur
     * un bloc ou une autre assembly, s'assoit, quand la face sous elle penche de plus de 45°, quand l'assembly est reliée à une
     * autre compilation de sa definition ou quitte le monde, et quand l'une ou l'autre est téléportée ({@link #teleport}).
     *
     * <p>Thread : autoritatif uniquement (R-1755).
     */
    default java.util.List<Entity> carried() {
        throw new UnsupportedOperationException("carried : cette assembly ne dit pas ce qu'elle porte");
    }

    /**
     * {@return les noms des sockets que la definition déclare, dans son ordre (ADR-191 D6)} Une copie ; vide tant que la
     * definition n'est pas compilée, et avant le schéma 6, dont les sockets n'étaient que des noms.
     *
     * <p>Thread : autoritatif au serveur, principal au client.
     */
    default java.util.Collection<String> socketNames() {
        return java.util.List.of();
    }

    /**
     * {@return la place dans le monde d'un socket (9.3, ADR-191 D6), ou vide si la definition ne le déclare pas ou si sa
     * pose n'est pas encore connue}
     *
     * <p>Thread : autoritatif au serveur, principal au client.
     *
     * @param name son nom
     */
    default java.util.Optional<Socket> socket(String name) {
        return java.util.Optional.empty();
    }
}

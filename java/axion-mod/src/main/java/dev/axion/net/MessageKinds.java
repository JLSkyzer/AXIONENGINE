package dev.axion.net;

/**
 * Le premier octet d'un message AXION, une fois ses fragments réunis (ADR-150 D1) : ce qu'il porte.
 *
 * <p>Un genre inconnu est une faute de paquet (R-1650) : la version de protocole étant exigée égale
 * des deux côtés (R-1630), aucune extrémité légitime n'en envoie.
 */
public final class MessageKinds {

    /** {@code S2C_Handshake} (21.3, ADR-150 D4). */
    public static final int SERVER_HANDSHAKE = 1;

    /** {@code C2S_Handshake}, ajouté par ADR-150 D4. */
    public static final int CLIENT_HANDSHAKE = 2;

    /** {@code S2C_Registry} (21.4, ADR-150 D5). */
    public static final int REGISTRY = 3;

    /** {@code C2S_RegistryAck}, ajouté par la tranche 3 d'ADR-150 : le registre que le client tient. */
    public static final int REGISTRY_ACK = 4;

    /** {@code S2C_Snapshot} (21.5, ADR-150 D6). */
    public static final int SNAPSHOT = 5;

    /** {@code C2S_Ack} (21.4) : le dernier snapshot reçu, et les entités à renvoyer en entier, et les empreintes de déformation. */
    public static final int ACK = 6;

    /** {@code C2S_Input} (21.4, ADR-158 D4) : les entrées d'un joueur assis. */
    public static final int INPUT = 7;

    /**
     * {@code S2C_Correction} (ADR-168 D4) : l'état du véhicule qu'un joueur conduit, calculé par le serveur, à chaque
     * tick. Le protocole 8 l'ajoute sans changer de numéro : rien n'en était publié.
     */
    public static final int CORRECTION = 8;

    /**
     * {@code S2C_Event} (ADR-174 D2) : les événements de contenu qu'un tick a émis vers ce joueur, après son snapshot.
     * Ajouté par le protocole 13.
     */
    public static final int EVENT = 9;

    /** {@code C2S_Carried} (ADR-185 D1) : la place que le joueur porté se connaît. Ajouté par le protocole 21. */
    public static final int CARRIED = 10;

    /**
     * {@code S2C_CustomData} (ADR-190 D3) : les données qu'un mod fait envoyer aux clients qui suivent une assembly.
     * Ajouté par le protocole 22.
     */
    public static final int CUSTOM_DATA = 11;

    /**
     * {@code S2C_DimensionScale} (ADR-207 D5) : l'échelle des distances de la dimension du joueur, que son monde prédit
     * applique comme le serveur. Ajouté par le protocole 26.
     */
    public static final int DIMENSION_SCALE = 12;

    /**
     * {@code S2C_FluidDensities} (ADR-213 D3) : les densités de fluide que le serveur règle, que le monde prédit du
     * client prend comme le serveur. Ajouté par le protocole 31.
     */
    public static final int FLUID_DENSITIES = 13;

    /**
     * {@code S2C_EnvironmentZones} (ADR-214 D3) : les zones d'environnement de la dimension du joueur, que son monde
     * prédit applique comme le serveur. Ajouté par le protocole 32.
     */
    public static final int ENVIRONMENT_ZONES = 14;

    /**
     * {@code S2C_Legs} (ADR-219 D5, D8) : la pose des pattes des marcheurs qu'un snapshot porte. Ajouté par le
     * protocole 33.
     */
    public static final int LEGS = 17;

    /**
     * {@code C2S_Azimuth} (ADR-209, tranche 7) : l'azimut du corps d'un occupant debout dans le repère de son siège.
     * Ajouté par le protocole 38.
     */
    public static final int AZIMUTH = 18;

    /** {@code S2C_Impacts} (21.6, ADR-240 D3) : les impacts arrondis d'un tick. Ajouté par le protocole 42. */
    public static final int IMPACTS = 15;

    /** {@code S2C_DeformSnapshot} (21.6, ADR-240 D4) : le champ d'un engin. Ajouté par le protocole 42. */
    public static final int DEFORM_SNAPSHOT = 16;

    /** {@code S2C_DamageState} (21.4, ADR-240 D9) : l'étape et la santé des parts changées. Ajouté par le protocole 42. */
    public static final int DAMAGE_STATE = 19;

    private MessageKinds() {
        throw new AssertionError("classe de constantes, non instanciable");
    }

    /**
     * Lit le genre d'un message et vérifie que c'est celui qu'attend le lecteur.
     *
     * @param reader lecteur placé au début du message
     * @param expected genre attendu
     * @throws MalformedPacketException si le genre diffère
     */
    static void expect(WireReader reader, int expected) throws MalformedPacketException {
        int kind = reader.u8();
        if (kind != expected) {
            throw new MalformedPacketException("message de genre " + kind + ", " + expected + " attendu");
        }
    }
}

package dev.axion.net;

/**
 * Constantes du protocole réseau d'AXION (C-51, PARTIE 21.2, ADR-150).
 *
 * <p>Ce paquet est du Java pur : ni Forge (R-401, T-020) ni Minecraft. Le codec s'y teste sans
 * démarrer le jeu ; la colle avec le canal de Forge vit dans {@code dev.axion.forge.net}.
 */
public final class NetProtocol {

    /** Espace de noms du canal {@code axion:main}. */
    public static final String CHANNEL_NAMESPACE = "axion";

    /** Chemin du canal {@code axion:main}. */
    public static final String CHANNEL_PATH = "main";

    /**
     * Version de protocole négociée par Forge (21.2). Elle est indépendante de la version du mod et
     * ne monte que sur une rupture (R-1631) : 2 avec le descripteur d'états 2 (ADR-151 D8), 3 avec
     * {@code C2S_Input} (ADR-158 D4), 4 avec la famille des pneus du registre (ADR-159 Q1), 5 avec le
     * descripteur d'états 4, les roues (ADR-159 D9), 6 avec le descripteur d'états 5, l'état du véhicule et
     * les drapeaux d'entrée sur 16 bits (ADR-163 D1), 7 avec les addons exigés du handshake (ADR-165 D2), 8 avec le
     * descripteur d'états 6, les modificateurs des paramètres d'une assembly (ADR-167 D8), 9 avec la famille des
     * correspondances bloc → matériau du registre (ADR-168 D6), 10 avec l'octet de cadence de {@code C2S_Input} et la
     * profondeur de la file dans {@code S2C_Correction} (ADR-168 D3, révisé le 2026-11-14), 11 avec le descripteur
     * d'états 7, les attaches d'une assembly (ADR-171 D7), 12 avec le descripteur d'états 8, les réglages des attaches
     * et la correction de l'ensemble (ADR-171 Q8), 13 avec {@code S2C_Event}, les événements de contenu, et le
     * descripteur d'états 9, l'état des nodes (ADR-174 D2, D3), 14 avec le descripteur d'états 13, le carburant et la
     * batterie du véhicule (ADR-176 D3), 15 avec le descripteur d'états 14, l'usure du pneu de chaque roue (ADR-176 D4), 16 avec le descripteur d'états 15, le mouillé du véhicule (ADR-176 D5), 17 avec le descripteur
     * d'états 16, les 4 réserves d'énergie du véhicule (ADR-182), 18 avec le descripteur d'états 17, le régime et la
     * puissance des moteurs électriques (ADR-182 D5), 19 avec le bloc d'état 6, le prolongateur d'autonomie (D4), 20 avec le
     * descripteur d'états 18, les entités qu'une assembly porte (ADR-184 D1), 21 avec {@code C2S_Carried}, la place que le
     * joueur porté se connaît (ADR-185 D1), 22 avec {@code S2C_CustomData}, les données qu'un mod fait envoyer
     * (ADR-190 D3), 23 avec la distance de dessin et le biais de LOD d'une assembly dans ses données d'entité (ADR-194 D3),
     * 24 avec le niveau de chaque propulseur dans l'état du véhicule et le bloc d'état 8 (ADR-204 D3, D6), 25 avec les
     * lectures qu'un autre client ne calcule pas, descripteur d'états 19 (ADR-204 D6), 26 avec {@code S2C_DimensionScale} et
     * l'échelle effective des distances en fin de snapshot, descripteur d'états 20 (ADR-207 D5), 27 avec le tangage, le
     * roulis, le lacet et les seize commandes de {@code C2S_Input}, le bloc d'état 9 et le descripteur d'états 21, qui
     * réplique le tangage, le roulis et le lacet du conducteur (ADR-208 D3), 28 avec le regard de l'occupant et le
     * mouvement de sa souris dans {@code C2S_Input} (ADR-208 D4), 29 avec l'environnement de la dimension (gravité, vent,
     * air) dans {@code S2C_DimensionScale} (ADR-214 D1), 30 avec le bloc d'état 10, la consigne des moteurs de joints
     * (ADR-216), 31 avec {@code S2C_FluidDensities}, les densités de fluide que le serveur règle (ADR-213 D3), 32 avec les
     * vitesses linéaires au-delà de la pleine échelle des pas, entières dans leur entrée (descripteur d'états 22), et la
     * vitesse maximale effective d'une assembly dans ses données d'entité (ADR-211 D7), les rafales de la dimension et les zones d'environnement d'un mod
     * ({@code S2C_EnvironmentZones}, ADR-214 D2, D3), 33 avec le bloc d'état 11 (les bandes des chenilles, ADR-217 D3 ;
     * les bogies d'un véhicule sur rails, ADR-218 D9 ; les pattes d'un marcheur, ADR-219 D8) et {@code S2C_Legs}, la
     * pose des pattes des marcheurs (ADR-219 D5), 34 avec le terrain de la dimension dans {@code S2C_DimensionScale} (vol
     * sans terrain, ADR-212 D7), 35 avec l'échelle des distances propre d'une assembly dans ses données d'entité
     * (A181, CAP-117), 36 avec le bloc d'état 13 (la commande des pattes et les pas imposés, ADR-219 D9) et la phase et
     * l'allure de chaque patte dans {@code S2C_Legs}, 37 avec les rotations des snapshots sur 48 bits, où l'identité est exacte,
     * descripteur d'états 23 (ADR-150 D6, précision du 2026-12-23), 38 avec {@code C2S_Azimuth} et l'azimut des occupants
     * debout dans le repère de leur siège, descripteur d'états 24 (ADR-209, tranche 7), 39 avec la cible du pas et le
     * matériau du sol de chaque patte dans {@code S2C_Legs} (ADR-219 D9), 40 avec le bloc d'état 16 et la position des roues
     * escamotables, descripteur d'états 25 (CAP-100, ADR-228), 41 avec l'empreinte des sources de dégâts, que le handshake
     * porte depuis toujours et qui prend un sens : la famille {@code damage_sources} du registre (ADR-236 D11, CAP-40), 42 avec
     * {@code S2C_Impacts}, {@code S2C_DeformSnapshot} et {@code S2C_DamageState}, les empreintes de {@code C2S_Ack}, le rythme des
     * empreintes et la déchirure dans le handshake, et le drapeau « retenu » du véhicule, descripteur d'états 26 (ADR-240), 43 avec
     * le régime de l'arbre des propulseurs dans l'état du véhicule, descripteur d'états 27 (A412).
     */
    public static final String VERSION = "AXION-43";

    /** {@code protocol_version} du handshake (21.3) : le numéro de {@link #VERSION}. */
    public static final int PROTOCOL_VERSION = 43;

    /**
     * Taille maximale d'une trame AXION, en-tête de fragment compris, dans les deux sens.
     *
     * <p>Sous les 32 KiB de R-1651, et sous les 32 767 octets que Minecraft 1.20.1 accepte d'un paquet
     * personnalisé venu du client ({@code ServerboundCustomPayloadPacket.MAX_PAYLOAD_SIZE}), avec de la
     * place pour l'octet discriminant du canal de Forge. Au-delà, un message se fragmente
     * ({@link Fragments}).
     */
    public static final int MAX_FRAME_BYTES = 32_000;

    private NetProtocol() {
        throw new AssertionError("classe de constantes, non instanciable");
    }

    /**
     * {@return vrai si la version annoncée par l'autre extrémité est celle d'AXION}
     *
     * <p>R-1630 : AXION est requis des deux côtés. Forge présente ici la version du canal distant,
     * ou ses marqueurs de canal absent et de client vanilla : seule l'égalité exacte est acceptée, et
     * Forge refuse alors la connexion avec un message. Accepter un client sans AXION produirait des
     * entités qu'il ne peut ni représenter ni simuler.
     *
     * @param remote version annoncée par l'autre extrémité, ou marqueur de Forge
     */
    public static boolean accepts(String remote) {
        return VERSION.equals(remote);
    }
}

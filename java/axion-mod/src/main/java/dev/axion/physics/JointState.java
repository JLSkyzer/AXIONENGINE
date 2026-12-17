package dev.axion.physics;

import java.nio.ByteBuffer;
import java.util.ArrayList;
import java.util.List;

/**
 * État d'un joint rapporté par le cycle de simulation (C-34, ADR-151 D7).
 *
 * <p>Décodage du contrat figé côté natif ({@code crates/ax-model/src/dm/joints.rs},
 * {@code JointState::write_le}) : <strong>40 octets</strong> little-endian (R-271) — le handle
 * de l'assembly (index puis génération, {@code u32}), le rang du joint et ses drapeaux
 * ({@code u16}), puis la fraction de plage, la force, le couple, la position et la vitesse du joint
 * ({@code f32} ; les deux dernières depuis le schéma 13 de {@code SIM_OUT}, ADR-204 D5), puis la position de son moteur
 * commandé ({@code f32}) et 4 octets réservés, depuis le schéma 16 (ADR-216). Un
 * enregistrement par joint d'une assembly dont un corps est éveillé, rompu compris.
 *
 * <p>Dans {@code SIM_OUT} (schéma 2), la section des joints suit les emprises des corps : leur
 * nombre ({@code u32}), 4 octets réservés, puis les enregistrements ({@link #decodeSection}).
 *
 * @param handleIndex index du handle d'assembly (DM-01)
 * @param handleGeneration génération du handle d'assembly
 * @param index rang du joint dans la definition
 * @param flags drapeaux {@link #BROKEN}, {@link #JAMMED} et {@link #DRIVEN}
 * @param fraction fraction de sa plage qui lui reste : 1 libre, 0 bloqué (D6)
 * @param force force qu'il transmet au dernier sous-pas, en newtons
 * @param torque couple qu'il transmet autour de son ancrage au dernier sous-pas, en
 *     newtons-mètres
 * @param position sa position depuis la pose de la definition (ADR-204 D5) : angle en radians d'une charnière, dans
 *     ]−π ; π], ou d'une rotule, dans [0 ; π] ; déplacement d'une glissière ou distance des ancrages d'une corde ou d'un
 *     ressort, en blocs ; 0 pour un joint fixe
 * @param velocity sa dérivée : signée pour une charnière, une glissière, une corde ou un ressort, norme pour une rotule
 *     ou un joint générique
 * @param motorPosition avec {@link #DRIVEN}, la rampe d'un servo ou la position qu'un moteur à vitesse nulle tient
 *     (ADR-216 D4) : ce que la sauvegarde garde ; 0 sinon
 */
public record JointState(
        int handleIndex, int handleGeneration, int index, int flags, float fraction, float force, float torque,
        float position, float velocity, float motorPosition) {

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 40;

    /** Taille d'un état avant le schéma 16 de {@code SIM_OUT} : sans position du moteur. */
    public static final int BYTES_BEFORE_DRIVE = 32;

    /** Premier schéma de {@code SIM_OUT} dont les joints portent la position de leur moteur (ADR-216). */
    public static final int DRIVE_SINCE_SCHEMA = 16;

    /**
     * Un état sans moteur commandé.
     *
     * @param handleIndex index du handle
     * @param handleGeneration génération du handle
     * @param index rang du joint
     * @param flags drapeaux
     * @param fraction fraction de plage restante
     * @param force force transmise
     * @param torque couple transmis
     * @param position position depuis la pose de la definition
     * @param velocity sa dérivée
     */
    public JointState(int handleIndex, int handleGeneration, int index, int flags, float fraction, float force,
            float torque, float position, float velocity) {
        this(handleIndex, handleGeneration, index, flags, fraction, force, torque, position, velocity, 0f);
    }

    /**
     * Un état sans position ni vitesse, nulles : ce que rendent les sources qui ne les mesurent pas (essais).
     *
     * @param handleIndex index du handle
     * @param handleGeneration génération du handle
     * @param index rang du joint
     * @param flags drapeaux
     * @param fraction fraction de plage restante
     * @param force force transmise
     * @param torque couple transmis
     */
    public JointState(int handleIndex, int handleGeneration, int index, int flags, float fraction, float force,
            float torque) {
        this(handleIndex, handleGeneration, index, flags, fraction, force, torque, 0f, 0f);
    }

    /** Taille d'un état avant le schéma 13 de {@code SIM_OUT} : sans position ni vitesse. */
    public static final int BYTES_BEFORE_MOTION = 24;

    /** Premier schéma de {@code SIM_OUT} dont les joints portent leur position et leur vitesse (ADR-204 D5). */
    public static final int MOTION_SINCE_SCHEMA = 13;

    /**
     * {@return la taille d'un état dans un {@code SIM_OUT} de ce schéma}
     *
     * @param schema le schéma de {@code SIM_OUT}
     */
    public static int bytes(int schema) {
        if (schema >= DRIVE_SINCE_SCHEMA) {
            return BYTES;
        }
        return schema >= MOTION_SINCE_SCHEMA ? BYTES_BEFORE_DRIVE : BYTES_BEFORE_MOTION;
    }

    /** Taille de l'en-tête de la section : le nombre de joints et 4 octets réservés. */
    public static final int SECTION_HEADER_BYTES = 8;

    /** Drapeau : le joint est rompu (D5) ({@code joint_state_flags::BROKEN}). */
    public static final int BROKEN = 1;

    /** Drapeau : le joint est grippé, il lui reste moins que toute sa plage (D6). */
    public static final int JAMMED = 1 << 1;

    /** Drapeau : son moteur suit une consigne (ADR-216) ({@code joint_state_flags::DRIVEN}). */
    public static final int DRIVEN = 1 << 2;

    /** {@return vrai si le joint est rompu} */
    public boolean broken() {
        return (flags & BROKEN) != 0;
    }

    /** {@return vrai si son moteur suit une consigne} */
    public boolean driven() {
        return (flags & DRIVEN) != 0;
    }

    /** {@return vrai si le joint est grippé} */
    public boolean jammed() {
        return (flags & JAMMED) != 0;
    }

    /**
     * Décode un état depuis un tampon little-endian, à l'octet {@code base}.
     *
     * <p>Lecture absolue, comme {@link BodyState#decode} : la position du tampon n'est pas
     * consommée.
     *
     * @param buffer tampon en little-endian (R-271) contenant au moins
     *     {@code base + }{@link #BYTES} octets
     * @param base offset du premier octet de l'état
     * @return l'état décodé
     */
    public static JointState decode(ByteBuffer buffer, int base) {
        return decode(buffer, base, BYTES);
    }

    private static JointState decode(ByteBuffer buffer, int base, int bytes) {
        boolean motion = bytes >= BYTES_BEFORE_DRIVE;
        return new JointState(
                buffer.getInt(base),
                buffer.getInt(base + 4),
                Short.toUnsignedInt(buffer.getShort(base + 8)),
                Short.toUnsignedInt(buffer.getShort(base + 10)),
                buffer.getFloat(base + 12),
                buffer.getFloat(base + 16),
                buffer.getFloat(base + 20),
                motion ? buffer.getFloat(base + 24) : 0f,
                motion ? buffer.getFloat(base + 28) : 0f,
                bytes >= BYTES ? buffer.getFloat(base + 32) : 0f);
    }

    /**
     * Décode la section des joints qui commence à l'octet {@code base}.
     *
     * <p>Le nombre annoncé est une donnée venue du natif : une section que le tampon ne couvre
     * pas, en-tête compris, donne une liste vide plutôt qu'une lecture hors de la charge.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de la section
     * @return les états, dans l'ordre du natif ; vide si la section est tronquée
     */
    public static List<JointState> decodeSection(ByteBuffer buffer, int base) {
        return decodeSection(buffer, base, BYTES);
    }

    /**
     * Décode la section des joints d'un {@code SIM_OUT}, ses états de la taille {@code bytes}.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de la section
     * @param bytes taille d'un état, {@link #bytes(int)}
     * @return les états, dans l'ordre du natif ; vide si la section est tronquée
     */
    public static List<JointState> decodeSection(ByteBuffer buffer, int base, int bytes) {
        long records = (long) base + SECTION_HEADER_BYTES;
        if (base < 0 || records > buffer.capacity()) {
            return List.of();
        }
        long count = Integer.toUnsignedLong(buffer.getInt(base));
        if (records + count * bytes > buffer.capacity()) {
            return List.of();
        }
        List<JointState> joints = new ArrayList<>((int) count);
        for (int rank = 0; rank < count; rank++) {
            joints.add(decode(buffer, (int) records + rank * bytes, bytes));
        }
        return joints;
    }
}

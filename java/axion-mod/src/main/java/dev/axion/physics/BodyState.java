package dev.axion.physics;

import java.nio.ByteBuffer;

/**
 * État d'un corps rapporté par le cycle de simulation (DM-08, IF-03).
 *
 * <p>Décodage du contrat figé côté natif ({@code crates/ax-model/src/dm/physics.rs},
 * {@code BodyState::write_le}) : <strong>80 octets</strong>, little-endian
 * (R-271), le node racine du corps dans les 4 derniers (ADR-151 D7 : une assembly
 * porte plusieurs corps, et ses états partagent son handle). La position est en coordonnées
 * <strong>monde</strong> ({@code f64}, R-462), recomposée par le natif depuis la
 * simulation {@code f32} et son origine flottante ; vitesses en repère monde.
 *
 * <p>Les offsets sont verrouillés côté Rust par un test de disposition ; le test
 * Java {@code BodyStateTest} épingle la lecture ici. Le champ {@code flags} est
 * exposé brut : sa sémantique (SLEEPING, CLAMPED, …) vit dans le DM natif et
 * sera générée pour Java, comme {@code BufferKinds}, quand un consommateur la
 * réclamera.
 *
 * @param handleIndex index du handle d'assembly (DM-01)
 * @param handleGeneration génération du handle d'assembly
 * @param position position monde {@code [x, y, z]} en blocs ({@code f64})
 * @param rotation quaternion {@code [x, y, z, w]} (R-461)
 * @param linearVelocity vitesse linéaire monde {@code [x, y, z]}, en m/s
 * @param angularVelocity vitesse angulaire monde {@code [x, y, z]}, en rad/s
 * @param flags drapeaux d'état, interprétés selon le DM natif
 * @param node node racine du corps dans l'asset : celui du corps racine, que l'entité suit, ou
 *     celui d'un autre corps de l'assembly
 * @param immersion sa part immergée, de 0 à 1 (ADR-204 D5) : hors des 80 octets, elle vient de la section
 *     {@code BodyEnvironment} de {@code SIM_OUT} (schéma 13), au rang de l'état ; 0 avant
 * @param distanceScale l'échelle effective des distances de l'ensemble attaché du corps au dernier tick
 *     ({@code s_eff}, au moins 1, ADR-207 D5, CAP-113) : de même dans {@code BodyEnvironment} (schéma 15) ; 1 avant, et
 *     sans échelle de dimension
 */
public record BodyState(
        int handleIndex,
        int handleGeneration,
        double[] position,
        float[] rotation,
        float[] linearVelocity,
        float[] angularVelocity,
        int flags,
        int node,
        float immersion,
        float distanceScale) {

    /** Taille de la structure sur la frontière, en octets. */
    public static final int BYTES = 80;

    /** Taille d'un enregistrement de la section {@code BodyEnvironment} (ADR-204 D5). */
    public static final int ENVIRONMENT_BYTES = 8;

    /** Taille de l'en-tête de cette section : le nombre d'enregistrements et 4 octets réservés. */
    public static final int ENVIRONMENT_HEADER_BYTES = 8;

    /**
     * Un état sans part immergée connue, nulle.
     *
     * @param handleIndex index du handle
     * @param handleGeneration génération du handle
     * @param position position monde
     * @param rotation rotation
     * @param linearVelocity vitesse linéaire
     * @param angularVelocity vitesse angulaire
     * @param flags drapeaux
     * @param node node racine du corps
     */
    public BodyState(int handleIndex, int handleGeneration, double[] position, float[] rotation,
            float[] linearVelocity, float[] angularVelocity, int flags, int node) {
        this(handleIndex, handleGeneration, position, rotation, linearVelocity, angularVelocity, flags, node, 0f, 1f);
    }

    /**
     * Un état dont l'échelle des distances n'est pas connue, 1.
     *
     * @param handleIndex index du handle
     * @param handleGeneration génération du handle
     * @param position position monde
     * @param rotation rotation
     * @param linearVelocity vitesse linéaire
     * @param angularVelocity vitesse angulaire
     * @param flags drapeaux
     * @param node node racine du corps
     * @param immersion part immergée
     */
    public BodyState(int handleIndex, int handleGeneration, double[] position, float[] rotation,
            float[] linearVelocity, float[] angularVelocity, int flags, int node, float immersion) {
        this(handleIndex, handleGeneration, position, rotation, linearVelocity, angularVelocity, flags, node,
                immersion, 1f);
    }

    /**
     * {@return cet état, avec sa part immergée}
     *
     * @param part la part immergée, de 0 à 1
     */
    public BodyState withImmersion(float part) {
        return new BodyState(handleIndex, handleGeneration, position, rotation, linearVelocity, angularVelocity, flags,
                node, part, distanceScale);
    }

    /**
     * {@return cet état, avec l'échelle effective des distances de son ensemble}
     *
     * @param scale {@code s_eff} ; une valeur sous 1 ou non finie (le champ de la section valait zéro avant le schéma
     *     15) vaut 1
     */
    public BodyState withDistanceScale(float scale) {
        float effective = scale >= 1f && Float.isFinite(scale) ? scale : 1f;
        return new BodyState(handleIndex, handleGeneration, position, rotation, linearVelocity, angularVelocity, flags,
                node, immersion, effective);
    }

    /**
     * Lit la section {@code BodyEnvironment} qui commence à l'octet {@code base} et pose la part immergée de chaque état
     * et l'échelle effective des distances de son ensemble (ADR-207 D5, schéma 15), à son rang (ADR-204 D5).
     *
     * <p>Le nombre annoncé est une donnée venue du natif : une section que le tampon ne couvre pas, ou qui ne compte pas
     * autant d'enregistrements que d'états, laisse les états tels quels.
     *
     * @param buffer tampon en little-endian (R-271)
     * @param base offset du premier octet de la section
     * @param states les états, dans l'ordre du natif
     * @return les états, leur part immergée posée
     */
    public static java.util.List<BodyState> withEnvironment(ByteBuffer buffer, int base,
            java.util.List<BodyState> states) {
        long records = (long) base + ENVIRONMENT_HEADER_BYTES;
        if (base < 0 || records > buffer.capacity()) {
            return states;
        }
        long count = Integer.toUnsignedLong(buffer.getInt(base));
        if (count != states.size() || records + count * ENVIRONMENT_BYTES > buffer.capacity()) {
            return states;
        }
        java.util.List<BodyState> placed = new java.util.ArrayList<>(states.size());
        for (int rank = 0; rank < count; rank++) {
            int at = (int) records + rank * ENVIRONMENT_BYTES;
            placed.add(states.get(rank).withImmersion(buffer.getFloat(at)).withDistanceScale(buffer.getFloat(at + 4)));
        }
        return placed;
    }

    /**
     * Décode un état depuis un tampon little-endian, à l'octet {@code base}.
     *
     * <p>Ne consomme pas la position du tampon : la lecture est absolue, si bien
     * que décoder un tableau d'états n'exige qu'une boucle sur {@code base}.
     *
     * @param buffer tampon en little-endian (R-271) contenant au moins
     *     {@code base + }{@link #BYTES} octets
     * @param base offset du premier octet de l'état
     * @return l'état décodé
     */
    public static BodyState decode(ByteBuffer buffer, int base) {
        return new BodyState(
                buffer.getInt(base),
                buffer.getInt(base + 4),
                new double[] {
                    buffer.getDouble(base + 8),
                    buffer.getDouble(base + 16),
                    buffer.getDouble(base + 24),
                },
                new float[] {
                    buffer.getFloat(base + 32),
                    buffer.getFloat(base + 36),
                    buffer.getFloat(base + 40),
                    buffer.getFloat(base + 44),
                },
                new float[] {
                    buffer.getFloat(base + 48),
                    buffer.getFloat(base + 52),
                    buffer.getFloat(base + 56),
                },
                new float[] {
                    buffer.getFloat(base + 60),
                    buffer.getFloat(base + 64),
                    buffer.getFloat(base + 68),
                },
                buffer.getInt(base + 72),
                buffer.getInt(base + 76));
    }

    /**
     * {@return la clé de routage du handle}
     *
     * <p>Génération en poids fort, index en poids faible — même composition que
     * le routage natif ({@code SimDriver}), pour indexer un corps côté Java.
     */
    public long handleKey() {
        return (Integer.toUnsignedLong(handleGeneration) << 32) | Integer.toUnsignedLong(handleIndex);
    }
}

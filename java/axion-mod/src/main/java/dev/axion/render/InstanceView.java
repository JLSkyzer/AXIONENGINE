package dev.axion.render;

import java.util.OptionalDouble;
import java.util.OptionalInt;

/**
 * La distance de dessin et le biais de LOD qu'une assembly règle pour elle seule (ADR-194).
 *
 * <p>Chaque valeur présente remplace <b>la sienne</b> dans la section {@code render} de la definition ; la composition
 * avec les réglages du joueur reste celle de R-1785. Ni la physique, ni la collision, ni le suivi des entités n'en
 * dépendent.
 *
 * @param renderDistance distance de dessin, en blocs, de 0 à 100 000 ; vide : celle de la definition
 * @param lodBias biais de LOD, de -2 à 3 ; vide : celui de la definition
 */
public record InstanceView(OptionalDouble renderDistance, OptionalInt lodBias) {

    /** La plus grande distance de dessin qu'une assembly règle, en blocs. */
    public static final double MAX_DISTANCE = 100_000.0;

    /** Le plus petit biais de LOD : deux niveaux de plus de détail. */
    public static final int MIN_BIAS = -2;

    /** Le plus grand biais de LOD : trois niveaux retirés. */
    public static final int MAX_BIAS = 3;

    private static final float NO_DISTANCE = -1.0f;

    private static final byte NO_BIAS = 127;

    /** Une assembly qui ne règle rien : sa definition vaut. */
    public static final InstanceView NONE = new InstanceView(OptionalDouble.empty(), OptionalInt.empty());

    /** @throws IllegalArgumentException une valeur présente est hors bornes */
    public InstanceView {
        if (renderDistance.isPresent() && !distanceInRange(renderDistance.getAsDouble())) {
            throw new IllegalArgumentException("distance de dessin " + renderDistance.getAsDouble()
                    + " : attendue de 0 à " + Math.round(MAX_DISTANCE) + " blocs");
        }
        if (lodBias.isPresent() && !biasInRange(lodBias.getAsInt())) {
            throw new IllegalArgumentException(
                    "biais de LOD " + lodBias.getAsInt() + " : attendu de " + MIN_BIAS + " à " + MAX_BIAS);
        }
    }

    /**
     * {@return si une assembly peut régler cette distance de dessin}
     *
     * @param blocks distance, en blocs
     */
    public static boolean distanceInRange(double blocks) {
        return blocks >= 0.0 && blocks <= MAX_DISTANCE;
    }

    /**
     * {@return si une assembly peut régler ce biais de LOD}
     *
     * @param bias biais
     */
    public static boolean biasInRange(int bias) {
        return bias >= MIN_BIAS && bias <= MAX_BIAS;
    }

    /**
     * {@return le même réglage, à une autre distance}
     *
     * @param blocks distance ; vide : celle de la definition
     * @throws IllegalArgumentException hors bornes
     */
    public InstanceView withRenderDistance(OptionalDouble blocks) {
        return of(blocks, lodBias);
    }

    /**
     * {@return le même réglage, à un autre biais}
     *
     * @param bias biais ; vide : celui de la definition
     * @throws IllegalArgumentException hors bornes
     */
    public InstanceView withLodBias(OptionalInt bias) {
        return of(renderDistance, bias);
    }

    private static InstanceView of(OptionalDouble blocks, OptionalInt bias) {
        return blocks.isEmpty() && bias.isEmpty() ? NONE : new InstanceView(blocks, bias);
    }

    /**
     * {@return ce qui vaut pour une assembly de cette definition (ADR-194 D2)}
     *
     * @param definition la section {@code render} de sa definition
     */
    public DefinitionRender over(DefinitionRender definition) {
        if (renderDistance.isEmpty() && lodBias.isEmpty()) {
            return definition;
        }
        return new DefinitionRender(renderDistance.orElse(definition.maxDistance()),
                lodBias.orElse(definition.lodBias()));
    }

    /** {@return la distance telle qu'elle voyage dans les données d'entité (ADR-194 D3)} */
    public float distanceData() {
        return renderDistance.isPresent() ? (float) renderDistance.getAsDouble() : NO_DISTANCE;
    }

    /** {@return le biais tel qu'il voyage dans les données d'entité (ADR-194 D3)} */
    public byte biasData() {
        return lodBias.isPresent() ? (byte) lodBias.getAsInt() : NO_BIAS;
    }

    /**
     * {@return le réglage que des données d'entité reçues annoncent} Une valeur hors bornes ne vaut rien : le paquet ne
     * fait pas foi.
     *
     * @param distance {@link #distanceData()}
     * @param bias {@link #biasData()}
     */
    public static InstanceView ofData(float distance, byte bias) {
        return of(distanceInRange(distance) ? OptionalDouble.of(distance) : OptionalDouble.empty(),
                biasInRange(bias) ? OptionalInt.of(bias) : OptionalInt.empty());
    }

    /**
     * {@return ce que {@code /axion view} dit de ce réglage (ADR-194 D6)}
     *
     * @param definition la section {@code render} de la definition
     */
    public String describe(DefinitionRender definition) {
        DefinitionRender effective = over(definition);
        return "distance de dessin : assembly "
                + (renderDistance.isPresent() ? blocks(renderDistance.getAsDouble()) : "absente")
                + ", definition " + blocks(definition.maxDistance()) + ", vaut " + blocks(effective.maxDistance())
                + " ; biais de LOD : assembly " + (lodBias.isPresent() ? lodBias.getAsInt() : "absent")
                + ", definition " + definition.lodBias() + ", vaut " + effective.lodBias();
    }

    private static String blocks(double value) {
        if (Double.isInfinite(value)) {
            return "sans limite";
        }
        return value == Math.rint(value) ? Long.toString(Math.round(value)) : Double.toString(value);
    }
}

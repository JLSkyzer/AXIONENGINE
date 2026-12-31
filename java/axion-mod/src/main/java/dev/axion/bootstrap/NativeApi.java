package dev.axion.bootstrap;

import dev.axion.bridge.NativeBridge;
import java.nio.ByteBuffer;

/**
 * Surface native dont le bootstrap a besoin (C-02).
 *
 * <p>Cette interface n'existe que pour rendre la séquence de démarrage
 * vérifiable. Sans elle, tester le refus d'une ABI incompatible, ou un
 * `axion_init` qui échoue, supposerait de construire une bibliothèque native
 * fautive pour chaque cas — ce que personne ne fait, et ces chemins ne seraient
 * donc jamais testés. Or ce sont précisément eux qui doivent laisser le jeu
 * jouable.
 *
 * <p>{@link #real()} rend l'implémentation qui délègue à {@link NativeBridge}.
 */
public interface NativeApi {

    /** {@return la version d'ABI de la bibliothèque chargée} */
    int abiVersion();

    /**
     * Ouvre le contexte natif.
     *
     * @param configCbor configuration encodée en CBOR
     * @param side {@link NativeBridge#SIDE_CLIENT} ou
     *     {@link NativeBridge#SIDE_SERVER}
     * @return le jeton, strictement positif, ou un code d'erreur négatif
     */
    long initialize(byte[] configCbor, int side);

    /**
     * Ferme le contexte natif.
     *
     * @param context jeton de contexte
     * @return {@code 0} en succès, sinon un code d'erreur
     */
    int close(long context);

    /**
     * Acquiert un tampon de transfert.
     *
     * @param context jeton de contexte
     * @param kind nature du tampon
     * @param minCapacity taille minimale de la charge utile, en octets
     * @return la vue, ou {@code null} en cas d'échec
     */
    ByteBuffer acquire(long context, int kind, long minCapacity);

    /**
     * Libère un tampon de transfert.
     *
     * @param context jeton de contexte
     * @param kind nature du tampon
     * @param generation génération courante, lue dans l'en-tête
     * @return {@code 0} en succès, sinon un code d'erreur
     */
    int release(long context, int kind, int generation);

    /**
     * {@return le dernier message d'erreur du contexte}
     *
     * <p>Le jeton {@code 0} désigne un refus survenu avant qu'une session
     * n'existe — une configuration refusée, typiquement.
     *
     * @param context jeton de contexte
     */
    String lastErrorMessage(long context);

    /**
     * {@return l'export JSON des métriques natives (R-502)}
     *
     * @param context jeton de contexte
     */
    String metricsJson(long context);

    /**
     * {@return les grappes de simulation d'une dimension (ADR-207 D6) ; aucune pour une implémentation qui n'en tient pas}
     *
     * @param context jeton de contexte
     * @param dimension la clé native de la dimension
     */
    default dev.axion.bridge.SimClusters clusters(long context, long dimension) {
        return dev.axion.bridge.SimClusters.NONE;
    }

    /**
     * {@return la masse, le centre de masse et le tenseur d'inertie d'une assembly (ADR-211 D10), ou {@code null}}
     *
     * @param context jeton de contexte
     * @param index rang du handle
     * @param generation génération du handle
     */
    default double[] assemblyMass(long context, int index, int generation) {
        return null;
    }

    /**
     * Vide la simulation d'un serveur qui a fini, sans fermer le contexte (R-2286, ADR-251). Sans effet pour une
     * implémentation qui ne simule rien.
     *
     * @param context jeton de contexte
     * @return {@link NativeBridge#OK}, ou un code d'erreur négatif
     */
    default int resetSimulation(long context) {
        return NativeBridge.OK;
    }

    /**
     * {@return l'implémentation qui appelle la bibliothèque native chargée}
     */
    static NativeApi real() {
        return new NativeApi() {
            @Override
            public int abiVersion() {
                return NativeBridge.nativeAbiVersion();
            }

            @Override
            public long initialize(byte[] configCbor, int side) {
                return NativeBridge.initialize(configCbor, side);
            }

            @Override
            public int close(long context) {
                return NativeBridge.close(context);
            }

            @Override
            public int resetSimulation(long context) {
                return NativeBridge.resetSimulation(context);
            }

            @Override
            public ByteBuffer acquire(long context, int kind, long minCapacity) {
                return NativeBridge.acquire(context, kind, minCapacity);
            }

            @Override
            public int release(long context, int kind, int generation) {
                return NativeBridge.release(context, kind, generation);
            }

            @Override
            public String lastErrorMessage(long context) {
                return NativeBridge.lastErrorMessage(context);
            }

            @Override
            public String metricsJson(long context) {
                return NativeBridge.metricsJson(context);
            }

            @Override
            public dev.axion.bridge.SimClusters clusters(long context, long dimension) {
                return NativeBridge.clusters(context, dimension);
            }

            @Override
            public double[] assemblyMass(long context, int index, int generation) {
                return NativeBridge.assemblyMass(context, index, generation);
            }
        };
    }
}

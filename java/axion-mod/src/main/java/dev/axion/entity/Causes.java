package dev.axion.entity;

import java.util.regex.Pattern;

/**
 * La forme d'une cause, commune au gel (ADR-183, question K), à l'échelle d'une instance (ADR-201 D3) et aux
 * modificateurs (ADR-167) : {@code espace:chemin}, en minuscules, {@value #MAX_LENGTH} caractères au plus. Une cause dit
 * qui agit sur une assembly — un administrateur, l'API sans nom, un mod —, et se lit en jeu.
 */
public final class Causes {

    /** Ce que pose un administrateur par une commande {@code /axion}. */
    public static final String ADMIN = "axion:admin";

    /** Ce qu'un mod pose par l'API sans nommer sa cause. */
    public static final String API = "axion:api";

    /** La longueur d'une cause, comme celle d'un modificateur. */
    public static final int MAX_LENGTH = 256;

    private static final Pattern FORM = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");

    private Causes() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /**
     * {@return vrai si la cause a la forme attendue}
     *
     * @param cause la cause, nulle ou non
     */
    public static boolean valid(String cause) {
        return cause != null && !cause.isEmpty() && cause.length() <= MAX_LENGTH && FORM.matcher(cause).matches();
    }

    /**
     * Vérifie une cause.
     *
     * @param cause {@code espace:chemin}
     * @param what ce qu'elle cause, pour le message ({@code "de gel"}, {@code "d'échelle"})
     * @return la cause
     * @throws IllegalArgumentException si elle est absente, trop longue ou mal formée
     */
    public static String check(String cause, String what) {
        if (!valid(cause)) {
            throw new IllegalArgumentException("cause " + what + " mal formée (espace:chemin, " + MAX_LENGTH
                    + " caractères au plus) : " + cause);
        }
        return cause;
    }
}

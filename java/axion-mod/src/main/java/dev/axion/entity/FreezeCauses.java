package dev.axion.entity;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Les causes qui figent une assembly (ADR-183, question K) : elle est figée tant qu'<b>une</b> cause tient, et chacune
 * se retire seule. Un administrateur qui fige un véhicule ne le voit pas libéré par le mod d'un ascenseur qui le rend,
 * et {@code /axion freeze} dit qui le tient.
 *
 * <p>Une cause a la forme de celle d'un modificateur (ADR-167) : {@code espace:chemin}, en minuscules. Sans Minecraft ;
 * l'assembly en garde une instance, le serveur seul y touche.
 */
public final class FreezeCauses {

    /** Le gel d'un administrateur, par {@code /axion freeze}, et celui d'une sauvegarde d'avant les causes. */
    public static final String ADMIN = "axion:admin";

    /** Le gel qu'un mod pose par {@code setFrozen(boolean)}, sans nommer sa cause. */
    public static final String API = "axion:api";

    /** Le plus de causes qu'une assembly tient à la fois : de quoi nommer un administrateur et des mods, pas une liste sans fin. */
    public static final int MAX_CAUSES = 16;

    /** La longueur d'une cause, comme celle d'un modificateur. */
    public static final int MAX_LENGTH = 256;

    private static final Pattern FORM = Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");

    private final LinkedHashSet<String> causes = new LinkedHashSet<>();

    /** Sans cause : libre. */
    public FreezeCauses() {}

    /**
     * Vérifie une cause.
     *
     * @param cause {@code espace:chemin}
     * @return la cause
     * @throws IllegalArgumentException si elle est absente, trop longue ou mal formée
     */
    public static String check(String cause) {
        if (!wellFormed(cause)) {
            throw new IllegalArgumentException("cause de gel mal formée (espace:chemin, " + MAX_LENGTH
                    + " caractères au plus) : " + cause);
        }
        return cause;
    }

    /** {@return vrai si c'est un {@code espace:chemin} de {@link #MAX_LENGTH} caractères au plus} */
    static boolean wellFormed(String cause) {
        return cause != null && cause.length() <= MAX_LENGTH && FORM.matcher(cause).matches();
    }

    /**
     * Ajoute une cause.
     *
     * @param cause {@code espace:chemin}
     * @return vrai si elle n'y était pas
     * @throws IllegalArgumentException si elle est mal formée
     * @throws IllegalStateException si {@link #MAX_CAUSES} causes sont déjà tenues
     */
    public boolean add(String cause) {
        check(cause);
        if (causes.contains(cause)) {
            return false;
        }
        if (causes.size() >= MAX_CAUSES) {
            throw new IllegalStateException("plus de " + MAX_CAUSES + " causes de gel sur une assembly");
        }
        return causes.add(cause);
    }

    /**
     * Retire une cause.
     *
     * @param cause la cause, mal formée ou non
     * @return vrai si elle était tenue
     */
    public boolean remove(String cause) {
        return causes.remove(cause);
    }

    /** {@return vrai tant qu'une cause tient} */
    public boolean frozen() {
        return !causes.isEmpty();
    }

    /** {@return les causes tenues, dans l'ordre de leur pose} */
    public List<String> list() {
        return List.copyOf(causes);
    }

    /**
     * Relit les causes d'une sauvegarde. Un NBT ne fait pas foi : une cause illisible ou en double est ignorée, et le
     * surplus au-delà de {@link #MAX_CAUSES} aussi. Un gel dont aucune cause ne se relit — une sauvegarde d'avant les
     * causes, un simple booléen, ou une liste abîmée — reste figé, par l'administrateur.
     *
     * @param flag le booléen que la sauvegarde garde, vrai si l'assembly était figée
     * @param saved les causes gardées
     * @return les causes relues
     */
    public static FreezeCauses restore(boolean flag, Collection<String> saved) {
        FreezeCauses restored = new FreezeCauses();
        for (String cause : new ArrayList<>(saved)) {
            if (restored.causes.size() >= MAX_CAUSES) {
                break;
            }
            if (wellFormed(cause)) {
                restored.causes.add(cause);
            }
        }
        if (restored.causes.isEmpty() && flag) {
            restored.causes.add(ADMIN);
        }
        return restored;
    }
}

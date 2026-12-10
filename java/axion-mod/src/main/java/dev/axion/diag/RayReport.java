package dev.axion.diag;

import dev.axion.physics.QueryBudget;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.UUID;
import net.minecraft.world.phys.Vec3;

/**
 * Ce que {@code /axion raycast} écrit (ADR-193, axes Diagnostic et Propriété) : ce que touche un segment, et ce que les
 * rayons des mods ont pris du budget. Logique pure.
 */
public final class RayReport {

    /** Mods montrés au plus, de chaque côté. */
    static final int MAX_LINES = 20;

    private RayReport() {}

    /**
     * Un impact.
     *
     * @param definition la definition de l'assembly touchée
     * @param id son identifiant
     * @param distance en blocs depuis le départ
     * @param point le point touché
     * @param normal la normale
     * @param node le node porteur du collider, vide sans
     * @param part la pièce, vide sans
     */
    public record Hit(String definition, UUID id, double distance, Vec3 point, Vec3 normal, Optional<String> node,
            Optional<String> part) {}

    /**
     * {@return les lignes d'un rayon}
     *
     * @param from départ
     * @param to arrivée
     * @param hit ce qu'il touche, vide sans
     * @param spent temps des rayons de ce tick au serveur, en nanosecondes
     * @param limit {@code budgets.query_ns_per_tick} ; {@code 0}, sans limite
     * @param server ce que chaque mod a pris au serveur ; la clé vide, hors d'un mod
     * @param client de même chez le client, quand il tourne dans le même jeu
     */
    public static List<String> lines(Vec3 from, Vec3 to, Optional<Hit> hit, long spent, long limit,
            Map<String, QueryBudget.Usage> server, Map<String, QueryBudget.Usage> client) {
        List<String> lines = new ArrayList<>();
        lines.add("AXION ENGINE — rayon de " + point(from) + " à " + point(to) + " : "
                + String.format(Locale.ROOT, "%.2f", from.distanceTo(to)) + " blocs");
        if (hit.isEmpty()) {
            lines.add("  aucune assembly sur ce segment");
        } else {
            Hit found = hit.get();
            lines.add("  touche " + found.definition() + " " + found.id() + " à "
                    + String.format(Locale.ROOT, "%.2f", found.distance()) + " blocs, en " + point(found.point())
                    + ", normale " + point(found.normal()));
            List<String> where = new ArrayList<>();
            found.node().ifPresent(node -> where.add("node " + node));
            found.part().ifPresent(part -> where.add("pièce " + part));
            if (!where.isEmpty()) {
                lines.add("  " + String.join(", ", where));
            }
        }
        String budget = "  budget des rayons du serveur, ce tick : " + millis(spent);
        if (limit <= 0) {
            budget += ", sans limite";
        } else {
            budget += " sur " + millis(limit);
            if (spent >= limit) {
                budget += ", épuisé : un rayon d'un mod ne testerait que les boîtes";
            }
        }
        lines.add(budget);
        usage(lines, "serveur", server);
        if (!client.isEmpty()) {
            usage(lines, "client", client);
        }
        return List.copyOf(lines);
    }

    private static void usage(List<String> lines, String side, Map<String, QueryBudget.Usage> mods) {
        String title = "  rayons des mods depuis le lancement, " + side + " :";
        if (mods.isEmpty()) {
            lines.add(title + " aucun");
            return;
        }
        lines.add(title);
        int shown = 0;
        for (Map.Entry<String, QueryBudget.Usage> entry : new TreeMap<>(mods).entrySet()) {
            if (shown++ == MAX_LINES) {
                lines.add("    … et " + (mods.size() - MAX_LINES) + " autre(s)");
                return;
            }
            QueryBudget.Usage taken = entry.getValue();
            StringBuilder line = new StringBuilder("    ")
                    .append(entry.getKey().isEmpty() ? "(aucun mod)" : entry.getKey())
                    .append(" : ").append(taken.rays()).append(" rayon(s), ").append(millis(taken.nanos()));
            if (taken.approximate() > 0) {
                line.append(", ").append(taken.approximate()).append(" approché(s)");
            }
            if (taken.overruns() > 0) {
                line.append(", ").append(taken.overruns()).append(" dépassement(s)");
            }
            lines.add(line.toString());
        }
    }

    private static String millis(long nanos) {
        return String.format(Locale.ROOT, "%.3f ms", nanos / 1.0e6);
    }

    private static String point(Vec3 at) {
        return String.format(Locale.ROOT, "%.2f %.2f %.2f", at.x, at.y, at.z);
    }
}

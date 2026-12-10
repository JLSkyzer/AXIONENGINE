package dev.axion.diag;

import dev.axion.api.assembly.CustomData;
import dev.axion.api.assembly.Nodes;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.function.Function;
import java.util.function.Predicate;
import net.minecraft.world.phys.Vec3;

/**
 * Ce que {@code /axion nodes} et {@code /axion data} écrivent (ADR-190, axe Diagnostic) : l'état des nodes d'une
 * assembly et les données que les mods y gardent, tels que l'API les rend. Logique pure.
 */
public final class AssemblyStateReport {

    /** Lignes montrées au plus : au-delà, le chat ne se relit plus. */
    static final int MAX_LINES = 50;

    private AssemblyStateReport() {}

    /**
     * {@return les nodes changés, une ligne chacun, dans l'ordre du modèle, sans auteur}
     *
     * @param definitionId la definition de l'assembly
     * @param nodes ses nodes
     */
    public static List<String> nodes(String definitionId, Nodes nodes) {
        return nodes(definitionId, nodes, node -> Optional.empty());
    }

    /**
     * {@return les nodes changés, une ligne chacun, dans l'ordre du modèle}
     *
     * @param definitionId la definition de l'assembly
     * @param nodes ses nodes
     * @param author qui a changé un node en dernier depuis que l'assembly est chargée, vide sans le savoir
     */
    public static List<String> nodes(String definitionId, Nodes nodes, Function<String, Optional<String>> author) {
        List<String> changed = new ArrayList<>();
        for (String node : nodes.names()) {
            List<String> state = new ArrayList<>();
            if (nodes.isHidden(node)) {
                List<String> causes = nodes.hiddenBy(node);
                state.add(causes.isEmpty() ? "caché" : "caché (par " + String.join(", ", causes) + ")");
            }
            nodes.swappedWith(node).ifPresent(with -> state.add("remplacé par " + with));
            nodes.emissive(node).ifPresent(value -> state.add(String.format(Locale.ROOT, "émission %.2f", value)));
            nodes.color(node).ifPresent(rgb -> state.add(color(rgb)));
            if (!state.isEmpty()) {
                changed.add("  " + node + " : " + String.join(", ", state)
                        + author.apply(node).map(who -> " — dernier geste : " + who).orElse(""));
            }
        }
        List<String> lines = new ArrayList<>();
        lines.add("AXION ENGINE — nodes de " + definitionId + " : " + nodes.names().size() + " dans le modèle, "
                + changed.size() + " changé(s)");
        if (changed.isEmpty()) {
            lines.add("  tous à leur état de départ");
        }
        lines.addAll(changed.subList(0, Math.min(MAX_LINES, changed.size())));
        if (changed.size() > MAX_LINES) {
            lines.add("  … et " + (changed.size() - MAX_LINES) + " autre(s)");
        }
        return List.copyOf(lines);
    }

    /**
     * {@return ce que {@code /axion couplings} écrit (ADR-201 D2) : chaque couplage de la definition, son rapport tenu
     * et les écarts que le natif a rapportés au dernier tick où l'assembly était éveillée}
     *
     * @param definitionId la definition de l'assembly
     * @param names le nom de chaque couplage, à son rang dans la definition
     * @param states ce que le natif a rapporté, par rang ; un rang absent n'a encore rien rapporté
     */
    public static List<String> couplings(String definitionId, List<String> names,
            List<dev.axion.physics.CouplingState> states) {
        List<String> lines = new ArrayList<>();
        lines.add("AXION ENGINE — couplages de " + definitionId + " : " + names.size());
        if (names.isEmpty()) {
            lines.add("  aucun : la definition n'en déclare pas");
        }
        for (int rank = 0; rank < names.size(); rank++) {
            int index = rank;
            Optional<dev.axion.physics.CouplingState> state =
                    states.stream().filter(s -> s.index() == index).findFirst();
            lines.add("  " + names.get(rank) + " : " + state.map(s -> s.broken()
                            ? "rompu (un de ses joints l'est)"
                            : String.format(Locale.ROOT, "rapport tenu %.4g, écart de vitesse %.3g, écart de position %.3g",
                                    s.ratio(), s.velocityError(), s.positionError()))
                    .orElse("rien rapporté : l'assembly n'a pas encore été éveillée"));
        }
        return List.copyOf(lines);
    }

    private static String color(Vec3 rgb) {
        return String.format(Locale.ROOT, "teinte (%.2f, %.2f, %.2f)", rgb.x, rgb.y, rgb.z);
    }

    /**
     * {@return les données gardées, une ligne par espace de noms, rangées : leur taille, et si elles partent}
     *
     * @param definitionId la definition de l'assembly
     * @param data ses données
     * @param synced vrai pour un espace de noms dont le mod envoie les données aux clients
     * @param maxBytes {@code net.max_synced_custom_bytes}
     */
    public static List<String> data(String definitionId, CustomData data, Predicate<String> synced, int maxBytes) {
        List<String> lines = new ArrayList<>();
        List<String> namespaces = data.namespaces().stream().sorted().toList();
        lines.add("AXION ENGINE — données des mods de " + definitionId + " : " + namespaces.size()
                + " espace(s) de noms");
        if (namespaces.isEmpty()) {
            lines.add("  aucune");
        }
        for (String namespace : namespaces.subList(0, Math.min(MAX_LINES, namespaces.size()))) {
            Optional<byte[]> value = data.get(namespace);
            int size = value.map(bytes -> bytes.length).orElse(0);
            String fate;
            if (!synced.test(namespace)) {
                fate = "gardées ; le mod ne les envoie pas aux clients";
            } else if (size > maxBytes) {
                fate = "gardées ; au-delà de net.max_synced_custom_bytes (" + maxBytes + "), ne partent pas";
            } else {
                fate = "envoyées aux clients";
            }
            lines.add("  " + namespace + " : " + size + " octets, " + fate);
        }
        if (namespaces.size() > MAX_LINES) {
            lines.add("  … et " + (namespaces.size() - MAX_LINES) + " autre(s)");
        }
        return List.copyOf(lines);
    }
}

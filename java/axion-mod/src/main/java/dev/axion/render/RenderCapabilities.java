package dev.axion.render;

import dev.axion.diag.Texts;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Function;

/**
 * Capacités visuelles du backend de rendu retenu (R-1493, §19.2bis) — logique pure, sans
 * Forge.
 *
 * <p>Les deux backends partagent les invariants géométriques (R-1492) ; leurs capacités
 * visuelles diffèrent selon la matrice déclarée du §19.2bis. Chaque capacité y est dans l'un
 * de trois états : disponible ; indisponible dans ce backend — désactivée proprement, avec le
 * repli que la matrice prévoit ; ou pas encore livrée — le composant qui l'apportera est
 * nommé, plutôt que de la déclarer disponible avant qu'elle n'existe.
 *
 * <p>La même description sert à l'entrée de journal unique du démarrage du backend et à la
 * section « rendu » de {@code /axion status} (R-1493) ; l'overlay de diagnostic (C-73) en nomme
 * les capacités par état ({@link #summary}). Aucun texte ne porte le signe de section, que
 * Minecraft lirait comme un code de couleur.
 */
public final class RenderCapabilities {

    /**
     * Capacités de la matrice du §19.2bis, dans son ordre, et les cartes de matériau qu'ADR-122 §7
     * y déclare.
     */
    public enum Capability {
        /** Modèle d'éclairage. */
        LIGHTING,
        /** Ombres AXION (C-80). */
        SHADOWS,
        /** Décalques (C-69). */
        DECALS,
        /** Parallax, clearcoat, sheen, anisotropie. */
        ADVANCED_MATERIALS,
        /** Cartes normal, ORM, hauteur et dommage d'un matériau (ADR-122 §7). */
        MATERIAL_MAPS,
        /** Réflexions en espace écran (R-1560). */
        SSR,
        /** Instancing et multi-draw indirect (C-65). */
        INSTANCING,
        /** Skinning et déformation. */
        SKINNING_DEFORMATION,
        /** Occlusion culling logiciel (C-82). */
        OCCLUSION_CULLING;

        /** {@return le nom de la capacité, tel que le journal et le rapport l'affichent} */
        public String label() {
            return label(Texts.FRENCH);
        }

        /**
         * {@return le même nom, dans la langue demandée}
         *
         * @param texts la langue
         */
        public String label(Texts texts) {
            return texts.get("axion.diag.capability." + name().toLowerCase(Locale.ROOT));
        }
    }

    /** État d'une capacité dans un backend. */
    public enum Availability {
        /** Disponible. */
        AVAILABLE,
        /** Indisponible dans ce backend : désactivée proprement, avec son repli. */
        UNAVAILABLE,
        /** Pas encore livrée : le composant qui l'apportera est nommé. */
        NOT_DELIVERED
    }

    /**
     * Une ligne de la matrice.
     *
     * @param capability capacité
     * @param availability son état dans le backend
     * @param detail sa forme si elle est disponible, son repli si elle ne l'est pas, ou ce qui
     *     l'apportera si elle n'est pas encore livrée
     */
    public record Entry(Capability capability, Availability availability, String detail) {}

    private final BackendSelection.Selection selection;
    private final List<Entry> entries;

    private RenderCapabilities(BackendSelection.Selection selection, List<Entry> entries) {
        this.selection = selection;
        this.entries = entries;
    }

    /**
     * {@return les capacités du backend retenu}
     *
     * @param selection backend retenu et raison de ce choix
     */
    public static RenderCapabilities of(BackendSelection.Selection selection) {
        List<Entry> entries = switch (selection.kind()) {
            case VANILLA -> vanilla();
            case NATIVE -> nativeGl();
        };
        return new RenderCapabilities(selection, entries);
    }

    /** Colonne VANILLA_CONSUMER du §19.2bis, ramenée à ce qui est livré. */
    private static List<Entry> vanilla() {
        return List.of(
                new Entry(Capability.LIGHTING, Availability.AVAILABLE,
                        "VANILLA_COMPAT (lightmap et ombrage des entités, pleine lumière sans éclairage,"
                                + " émissive additive), ou celui du shaderpack"),
                new Entry(Capability.SHADOWS, Availability.NOT_DELIVERED,
                        "ombre de contact, ou celles du shaderpack : C-80"),
                new Entry(Capability.DECALS, Availability.NOT_DELIVERED,
                        "quads translucides plafonnés (R-743) : C-69"),
                new Entry(Capability.ADVANCED_MATERIALS, Availability.UNAVAILABLE,
                        "ignorés, matériau rendu sans eux"),
                new Entry(Capability.MATERIAL_MAPS, Availability.UNAVAILABLE,
                        "sans effet, ni chargées : albedo et émissive seuls (R-1513)"),
                new Entry(Capability.SSR, Availability.UNAVAILABLE,
                        "jamais dans ce backend (R-1560)"),
                new Entry(Capability.INSTANCING, Availability.UNAVAILABLE,
                        "draw calls individuels"),
                new Entry(Capability.SKINNING_DEFORMATION, Availability.AVAILABLE,
                        "skinning sur CPU, plafonné par render.vanilla_max_skinned_vertices (R-742) ; déformation sur"
                                + " CPU après le skinning, plafonnée par render.vanilla_max_deformed_vertices (R-1243,"
                                + " C-68), normales recalculées par le gradient du champ ; le champ vient de DEFORM_OUT"),
                new Entry(Capability.OCCLUSION_CULLING, Availability.NOT_DELIVERED,
                        "indépendant du backend : C-82"));
    }

    /** Colonne NATIVE_GL du §19.2bis, ramenée à ce qui est livré (ADR-127). */
    private static List<Entry> nativeGl() {
        return List.of(
                new Entry(Capability.LIGHTING, Availability.AVAILABLE,
                        "PBR de la section 19.5 (GGX, Smith, Schlick) sous le soleil ou la lune, ambiante ciel-sol"
                                + " synthétisée, lightmap (R-1511), spéculaire analytique (Q-1), brouillard ;"
                                + " sonde d'environnement : C-81"),
                new Entry(Capability.SHADOWS, Availability.NOT_DELIVERED, "passe SHADOW : C-80"),
                new Entry(Capability.DECALS, Availability.NOT_DELIVERED, "passe DECALS : C-69"),
                new Entry(Capability.ADVANCED_MATERIALS, Availability.NOT_DELIVERED,
                        "variantes PARALLAX, CLEARCOAT, SHEEN et ANISO de R-762 : C-63"),
                new Entry(Capability.MATERIAL_MAPS, Availability.NOT_DELIVERED,
                        "normal et ORM appliquées (ADR-127, point 5) ; hauteur, avec la variante PARALLAX : C-63 ;"
                                + " dommage : C-69"),
                new Entry(Capability.SSR, Availability.NOT_DELIVERED, "expérimental, Q-4 (R-1560) : C-83"),
                new Entry(Capability.INSTANCING, Availability.AVAILABLE,
                        "une série de même clé d'au moins render.instancing_threshold dessins en un dessin instancié,"
                                + " une plus courte dessin par dessin ; les séries opaques au même état en un multi-draw"
                                + " indirect, sous GL 4.3 et render.indirect (ADR-154)"),
                new Entry(Capability.SKINNING_DEFORMATION, Availability.AVAILABLE,
                        "skinning sur GPU, plafonné par render.max_skinned_instances (R-791) ; déformation sur GPU"
                                + " après le skinning (R-792, C-68) : variante de shader propre aux meshes qui touchent un"
                                + " champ montré, pages sales seules téléversées, au plus"
                                + " render.max_deform_pages_per_frame par frame (R-1240) ; le champ vient de DEFORM_OUT"),
                new Entry(Capability.OCCLUSION_CULLING, Availability.NOT_DELIVERED,
                        "indépendant du backend : C-82"));
    }

    /** {@return le backend retenu et la raison de ce choix} */
    public BackendSelection.Selection selection() {
        return selection;
    }

    /** {@return les lignes de la matrice, dans l'ordre du §19.2bis} */
    public List<Entry> entries() {
        return entries;
    }

    /**
     * {@return l'état d'une capacité dans ce backend}
     *
     * @param capability capacité
     */
    public Availability availability(Capability capability) {
        for (Entry entry : entries) {
            if (entry.capability() == capability) {
                return entry.availability();
            }
        }
        throw new IllegalStateException("capacité absente de la matrice : " + capability);
    }

    /**
     * {@return la description : le backend et sa raison, puis une ligne par état, pour les
     * seuls états représentés}
     *
     * <p>La même pour le journal et pour {@code /axion status} (R-1493).
     */
    public List<String> describe() {
        List<String> lines = new ArrayList<>();
        lines.add(backendLine(Texts.FRENCH));
        lines.addAll(groups(Texts.FRENCH, entry -> entry.capability().label() + " — " + entry.detail(), " ; "));
        return List.copyOf(lines);
    }

    /**
     * {@return le backend retenu et la raison de ce choix, en une ligne}
     *
     * @param texts la langue
     */
    public String backendLine(Texts texts) {
        return texts.get("axion.diag.backend.line", selection.kind(), selection.reason(texts));
    }

    /**
     * {@return les capacités nommées sans leur détail, une ligne par état représenté}
     *
     * @param texts la langue
     */
    public List<String> summary(Texts texts) {
        return List.copyOf(groups(texts, entry -> entry.capability().label(texts), ", "));
    }

    private List<String> groups(Texts texts, Function<Entry, String> item, String separator) {
        List<String> lines = new ArrayList<>();
        addGroup(lines, Availability.AVAILABLE, texts, "axion.diag.capability.available", item, separator);
        addGroup(lines, Availability.UNAVAILABLE, texts, "axion.diag.capability.unavailable", item, separator);
        addGroup(lines, Availability.NOT_DELIVERED, texts, "axion.diag.capability.not_delivered", item, separator);
        return lines;
    }

    private void addGroup(List<String> lines, Availability availability, Texts texts, String title,
            Function<Entry, String> item, String separator) {
        List<String> items = new ArrayList<>();
        for (Entry entry : entries) {
            if (entry.availability() == availability) {
                items.add(item.apply(entry));
            }
        }
        if (!items.isEmpty()) {
            lines.add(texts.get(title, String.join(separator, items)));
        }
    }
}

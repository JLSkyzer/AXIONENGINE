package dev.axion.definition;

/**
 * Catégorie d'un nom qu'une definition déclare ou désigne.
 *
 * <p>Les noms sont uniques <strong>par catégorie</strong> (ADR-109, point 7) :
 * une part et une zone peuvent s'appeler {@code hood}, deux parts non.
 *
 * <p>Une catégorie <em>interne</em> est déclarée par la definition elle-même,
 * et toute référence s'y résout dès la lecture. Les autres désignent un
 * élément de l'asset — node, mesh, région — et ne se résolvent que contre
 * l'asset compilé ; d'ici là, seule leur forme est vérifiée.
 */
enum NameCategory {
    /** Body physique, {@code bodies[].name}. */
    BODY("body", true),
    /** Joint, {@code joints[].name}. */
    JOINT("joint", true),
    /** Roue, désignée par son node, {@code wheels[].node}. */
    WHEEL("roue", true),
    /** Part, {@code parts[].name}. */
    PART("part", true),
    /** Liaison structurelle, {@code structural_links[].name}. */
    LINK("liaison structurelle", true),
    /** Zone de dommage, {@code damage_zones[].name}. */
    ZONE("zone de dommage", true),
    /** Siège, {@code seats[].name}. */
    SEAT("siège", true),
    /** Socket, {@code sockets[]}. */
    SOCKET("socket", true),
    /** Animation, clé de {@code animations}. */
    ANIMATION("animation", true),
    /** Ensemble de particules, {@code particles[].name}. */
    PARTICLES("ensemble de particules", true),
    /** Variable de contenu, clé de {@code variables} (schéma 3, ADR-163 D2). */
    VARIABLE("variable", true),
    /** Événement de contenu, clé de {@code events} (schéma 7, ADR-174 D2). */
    EVENT("événement", true),
    /** Capteur déclaré, {@code sensors[].name} (ADR-174 D5). */
    SENSOR("capteur", true),
    /** Réserve d'énergie, {@code energy.stores[].name} (schéma 8, ADR-182 D1). */
    STORE("réserve", true),
    /** Couplage entre deux joints, {@code couplings[].name} (schéma 9, ADR-188 D4). */
    COUPLING("couplage", true),
    /** Moteur électrique, {@code powertrain.electric_motors[].name} (schéma 8, ADR-182 D3). */
    MOTOR("moteur électrique", true),
    /** Propulseur, {@code propulsion.thrusters[].name} (schéma 12, ADR-204 D2). */
    THRUSTER("propulseur", true),
    /** Bogie d'un véhicule sur rails, {@code vehicle.rail.bogies[].name} (schéma 17, ADR-218 D3). */
    BOGIE("bogie", true),
    /** Voie d'un modèle, {@code rail_tracks[].name} (schéma 17, ADR-218 D2). */
    RAIL_TRACK("voie", true),
    /** Section commandée d'une voie, {@code rail_tracks[].sections[].name} (schéma 17, ADR-218 D6). */
    RAIL_SECTION("section", true),
    /** Aiguillage, {@code rail_switches[].name} (schéma 17, ADR-218 D2). */
    RAIL_SWITCH("aiguillage", true),
    /** Axe de pilotage d'un siège, {@code seats[].axes[].name} (schéma 14, ADR-208 D1). */
    AXIS("axe", true),
    /** Patte d'un marcheur, {@code vehicle.legs.list[].name} (schéma 17, ADR-219 D1). */
    LEG("patte", true),
    /** Allure d'un marcheur, {@code vehicle.legs.gaits[].name} (schéma 17, ADR-219 D3). */
    GAIT("allure", true),
    /** Vue de véhicule, {@code cameras[].name} (ADR-170). */
    CAMERA("vue", true),
    /** Jauge du tableau de bord, {@code dashboard.gauges[].name} (ADR-170). */
    GAUGE("jauge", true),
    /** Chenille, {@code vehicle.tracks.list[].name} (schéma 17, ADR-217 D1). */
    TRACK("chenille", true),
    /** Charge portée, {@code loads[].name} (schéma 17, ADR-217 D7). */
    LOAD("charge", true),
    /** Ballast, {@code water.ballasts[].name} (schéma 18, ADR-213 D6). */
    BALLAST("ballast", true),
    /** Surface portante, {@code aero.surfaces[].name} (schéma 18, ADR-214 D4). */
    SURFACE("surface portante", true),
    /** Enveloppe plus légère que l'air, {@code envelopes[].name} (schéma 18, ADR-214 D7). */
    ENVELOPE("enveloppe", true),
    /** Surface mobile, {@code moving_surfaces[].name} (schéma 18, ADR-216 D5). */
    MOVING_SURFACE("surface mobile", true),
    /** Node de l'asset. */
    NODE("node", false),
    /** Node de l'asset qui porte le rôle {@code socket} (ADR-171 D2) : le natif l'exige à la résolution. */
    SOCKET_NODE("node de rôle socket", false),
    /** Mesh de l'asset. */
    MESH("mesh", false),
    /** Région de déformation, déclarée par l'asset ou générée par C-28. */
    REGION("région", false),
    /** Clip d'animation de l'asset. */
    CLIP("clip d'animation", false),
    /** Os du squelette de l'asset. */
    BONE("os", false),
    /** Collider de l'asset. */
    COLLIDER("collider", false);

    private final String label;
    private final boolean internal;

    NameCategory(String label, boolean internal) {
        this.label = label;
        this.internal = internal;
    }

    /** {@return le nom de la catégorie, pour un message} */
    String label() {
        return label;
    }

    /** {@return le nom de la catégorie dans le schéma publié, en snake_case} */
    String jsonName() {
        return name().toLowerCase(java.util.Locale.ROOT);
    }

    /** {@return vrai si la definition déclare elle-même les noms de la catégorie} */
    boolean internal() {
        return internal;
    }
}

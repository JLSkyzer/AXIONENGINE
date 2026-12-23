package dev.axion.render;

import java.util.List;

/**
 * Ce qu'une trame sait des corps et des joints d'une assembly pour les sources {@code body.*} et {@code joint.*}
 * (ADR-204 D5) : la pose et les vitesses de chaque corps déclaré, son contact avec le monde et sa part immergée, et l'état
 * de chaque joint. Logique pure, sans Minecraft ni natif ; le même calcul sert au serveur, au client qui prédit et chez
 * un passager.
 *
 * <p>Une grandeur inconnue de ce côté — la vitesse d'un corps secondaire ou le contact d'un corps chez un passager, que
 * seuls les snapshots disent quand la definition les affiche — est {@code null} ou {@code NaN} : la source qui la lit n'a
 * pas d'état, sa piste reste au repos.
 *
 * <p><strong>Attitude</strong> : angles de Tait-Bryan dans l'ordre lacet, tangage, roulis, l'orientation valant
 * {@code Ry(lacet) · Rx(tangage) · Rz(−roulis)} sur un modèle conforme au 6.5 (avant en {@code −Z}, {@code +X} à droite,
 * {@code +Y} en haut). Le lacet tourne autour de {@code +Y} du monde, 0 quand l'avant regarde {@code −Z} (le nord),
 * positif en tournant vers l'ouest ({@code −X}) ; le tangage autour de {@code +X} local, positif nez en haut ; le roulis
 * autour de l'avant, positif quand le côté droit descend. Lacet et roulis dans ]−π ; π], tangage dans [−π/2 ; π/2] ; nez
 * à la verticale, le roulis vaut 0 et le lacet prend tout.
 *
 * @param bodies chaque corps, dans l'ordre de {@code bodies} de la definition — le corps racine d'abord, seul s'il
 *     n'en déclare pas ; {@code null} pour un corps dont ce côté n'a pas l'état
 * @param joints chaque joint, dans l'ordre de {@code joints} de la definition ; {@code null} pour un joint inconnu
 * @param anyGround 1 si un corps de l'assembly touche une collision du monde, 0 sinon, {@code NaN} inconnu
 * @param anyFluid 1 si un corps de l'assembly est immergé, 0 sinon, {@code NaN} inconnu
 * @param environment l'environnement de la dimension (ADR-214 D1), pour les sources {@code env.*} et la vitesse
 *     relative à l'air ; {@code null} inconnu
 * @param environmentTick le tick du serveur de cette trame, l'horloge des rafales (ADR-214 D2) ; négatif inconnu, les
 *     rafales n'y comptant pas
 * @param fallen l'équilibre a lâché (ADR-215 D5) : 1 tombé, 0 debout, {@code NaN} inconnu ou sans équilibre
 * @param leanTarget l'inclinaison de consigne de l'équilibre, en radians (ADR-215 D7) ; {@code NaN} inconnue
 * @param loads la masse de chaque charge portée, en kg, dans l'ordre de {@code loads} de la definition (ADR-217 D7) ;
 *     vide inconnue
 * @param bogies l'état de chaque bogie que le natif a rapporté, au rang de la definition (ADR-218 D10) ; vide sans
 *     rapport, un rang sans rapport nul
 * @param water ce que l'eau dit de l'assembly (ADR-213 D7) : le niveau de ses ballasts, la part immergée de chaque
 *     propulseur, la profondeur et la densité du fluide en un point ; {@link Water#NONE} inconnu
 * @param surfaces l'état de chaque surface à incidence que le natif a rapporté, au rang de la definition (ADR-214 D4) ;
 *     vide sans rapport, un rang sans rapport nul
 * @param envelopes l'état de chaque enveloppe plus légère que l'air que le natif a rapporté, au rang de la definition
 *     (ADR-214 D7) ; vide sans rapport, un rang sans rapport nul
 * @param movingSurfaces la vitesse commandée (blocs/s) puis la distance parcourue (blocs) de chaque surface mobile, à
 *     la suite, dans l'ordre de {@code moving_surfaces} de la definition (ADR-216 D5) ; vide inconnues
 * @param legs ce que les pattes d'un marcheur disent (ADR-219 D9) : le rang de l'allure (−1 aucune), la vitesse au sol
 *     (m/s), puis pour chaque patte de {@code vehicle.legs.list} son appui (0 ou 1) et sa phase, à la suite ; vide
 *     inconnues
 * @param tracks ce que le natif a rapporté de chaque chenille, au rang de {@code vehicle.tracks.list} (ADR-217 D6) ; vide
 *     sans rapport, un rang sans rapport nul
 * @param thermals la température du moteur (rang 0) et de chaque propulseur (rang {@code 1 + n}) que le natif a
 *     rapportée (ADR-214 D6) ; vide sans rapport, un rang sans rapport nul
 * @param ingested le nombre d'entités que chaque propulseur a avalées au dernier tick, dans l'ordre de la definition
 *     (ADR-214 D9) ; vide inconnu
 * @param wake la part de sa traînée que le véhicule perd dans le sillage d'autres (ADR-214 D8), de 0 à 1 ; {@code NaN}
 *     inconnue
 */
public record Motion(List<Body> bodies, List<Joint> joints, float anyGround, float anyFluid,
        dev.axion.physics.EnvironmentTable.Resolved environment, long environmentTick, float fallen,
        float leanTarget, float[] loads, List<dev.axion.physics.BogieReport> bogies, Water water,
        List<dev.axion.physics.SurfaceReport> surfaces, List<dev.axion.physics.EnvelopeReport> envelopes,
        double[] movingSurfaces, double[] legs,
        List<dev.axion.physics.TrackReport> tracks, List<dev.axion.physics.ThermalReport> thermals, float[] ingested,
        float wake) {

    /**
     * Un mouvement sans chenille, température, aspiration ni sillage connus.
     *
     * @param bodies chaque corps
     * @param joints chaque joint
     * @param anyGround contact d'un corps
     * @param anyFluid immersion d'un corps
     * @param environment l'environnement de la dimension
     * @param environmentTick le tick du serveur
     * @param fallen l'équilibre a lâché
     * @param leanTarget l'inclinaison de consigne
     * @param loads la masse de chaque charge
     * @param bogies l'état de chaque bogie
     * @param water ce que l'eau dit de l'assembly
     * @param surfaces l'état de chaque surface à incidence
     * @param envelopes l'état de chaque enveloppe
     * @param movingSurfaces la vitesse et le parcours de chaque surface mobile
     * @param legs ce que disent les pattes d'un marcheur
     */
    public Motion(List<Body> bodies, List<Joint> joints, float anyGround, float anyFluid,
            dev.axion.physics.EnvironmentTable.Resolved environment, long environmentTick, float fallen,
            float leanTarget, float[] loads, List<dev.axion.physics.BogieReport> bogies, Water water,
            List<dev.axion.physics.SurfaceReport> surfaces, List<dev.axion.physics.EnvelopeReport> envelopes,
            double[] movingSurfaces, double[] legs) {
        this(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, loads, bogies, water,
                surfaces, envelopes, movingSurfaces, legs, List.of(), List.of(), new float[0], Float.NaN);
    }

    /**
     * Un mouvement sans patte ni chenille connue.
     *
     * @param bodies chaque corps
     * @param joints chaque joint
     * @param anyGround contact d'un corps
     * @param anyFluid immersion d'un corps
     * @param environment l'environnement de la dimension
     * @param environmentTick le tick du serveur
     * @param fallen l'équilibre a lâché
     * @param leanTarget l'inclinaison de consigne
     * @param loads la masse de chaque charge
     * @param bogies l'état de chaque bogie
     * @param water ce que l'eau dit de l'assembly
     * @param surfaces l'état de chaque surface à incidence
     * @param envelopes l'état de chaque enveloppe
     * @param movingSurfaces la vitesse et le parcours de chaque surface mobile
     */
    public Motion(List<Body> bodies, List<Joint> joints, float anyGround, float anyFluid,
            dev.axion.physics.EnvironmentTable.Resolved environment, long environmentTick, float fallen,
            float leanTarget, float[] loads, List<dev.axion.physics.BogieReport> bogies, Water water,
            List<dev.axion.physics.SurfaceReport> surfaces, List<dev.axion.physics.EnvelopeReport> envelopes,
            double[] movingSurfaces) {
        this(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, loads, bogies, water,
                surfaces, envelopes, movingSurfaces, new double[0], List.of(), List.of(), new float[0], Float.NaN);
    }

    /**
     * Un mouvement sans surface ni enveloppe connues.
     *
     * @param bodies chaque corps
     * @param joints chaque joint
     * @param anyGround contact d'un corps
     * @param anyFluid immersion d'un corps
     * @param environment l'environnement de la dimension
     * @param environmentTick le tick du serveur
     * @param fallen l'équilibre a lâché
     * @param leanTarget l'inclinaison de consigne
     * @param loads la masse de chaque charge
     * @param bogies l'état de chaque bogie
     * @param water ce que l'eau dit de l'assembly
     */
    public Motion(List<Body> bodies, List<Joint> joints, float anyGround, float anyFluid,
            dev.axion.physics.EnvironmentTable.Resolved environment, long environmentTick, float fallen,
            float leanTarget, float[] loads, List<dev.axion.physics.BogieReport> bogies, Water water) {
        this(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, loads, bogies, water,
                List.of(), List.of(), new double[0], new double[0], List.of(), List.of(), new float[0], Float.NaN);
    }

    /**
     * Un mouvement sans surface mobile connue.
     *
     * @param bodies chaque corps
     * @param joints chaque joint
     * @param anyGround contact d'un corps
     * @param anyFluid immersion d'un corps
     * @param environment l'environnement de la dimension
     * @param environmentTick le tick du serveur
     * @param fallen l'équilibre a lâché
     * @param leanTarget l'inclinaison de consigne
     * @param loads la masse de chaque charge
     * @param bogies l'état de chaque bogie
     * @param water ce que l'eau dit de l'assembly
     * @param surfaces l'état de chaque surface à incidence
     * @param envelopes l'état de chaque enveloppe
     */
    public Motion(List<Body> bodies, List<Joint> joints, float anyGround, float anyFluid,
            dev.axion.physics.EnvironmentTable.Resolved environment, long environmentTick, float fallen,
            float leanTarget, float[] loads, List<dev.axion.physics.BogieReport> bogies, Water water,
            List<dev.axion.physics.SurfaceReport> surfaces, List<dev.axion.physics.EnvelopeReport> envelopes) {
        this(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, loads, bogies, water,
                surfaces, envelopes, new double[0], new double[0], List.of(), List.of(), new float[0], Float.NaN);
    }

    /** Le plus de surfaces à incidence qu'un véhicule déclare (ADR-214 D4). */
    public static final int MAX_SURFACES = 32;

    /** Le plus d'enveloppes qu'un véhicule déclare (ADR-214 D7). */
    public static final int MAX_ENVELOPES = 16;

    /**
     * {@return ce mouvement, avec l'état des surfaces à incidence que le natif a rapporté (ADR-214 D4)} ; un rang sans
     * rapport est nul.
     *
     * @param reports les rapports, au rang de la definition
     */
    public Motion withSurfaces(List<dev.axion.physics.SurfaceReport> reports) {
        return new Motion(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, loads,
                bogies, water, reports, envelopes, movingSurfaces, legs, tracks, thermals, ingested, wake);
    }

    /**
     * {@return ce mouvement, avec l'état des enveloppes que le natif a rapporté (ADR-214 D7)} ; un rang sans rapport est
     * nul.
     *
     * @param reports les rapports, au rang de la definition
     */
    public Motion withEnvelopes(List<dev.axion.physics.EnvelopeReport> reports) {
        return new Motion(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, loads,
                bogies, water, surfaces, reports, movingSurfaces, legs, tracks, thermals, ingested, wake);
    }

    /** Le plus de températures qu'un véhicule déclare : le moteur et chaque propulseur (ADR-214 D6). */
    public static final int MAX_THERMALS = 17;

    /**
     * {@return ce mouvement, avec la température du moteur et des propulseurs que le natif a rapportée (ADR-214 D6)} ; un
     * rang sans rapport est nul.
     *
     * @param reports les rapports, au rang : 0 le moteur, {@code 1 + n} le propulseur {@code n}
     */
    public Motion withThermals(List<dev.axion.physics.ThermalReport> reports) {
        return new Motion(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, loads,
                bogies, water, surfaces, envelopes, movingSurfaces, legs, tracks, reports, ingested, wake);
    }

    /**
     * {@return ce mouvement, avec le nombre d'entités que chaque propulseur a avalées au dernier tick (ADR-214 D9)}
     *
     * @param counts le nombre pour chaque propulseur, dans l'ordre de la definition
     */
    public Motion withIngested(float[] counts) {
        return new Motion(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, loads,
                bogies, water, surfaces, envelopes, movingSurfaces, legs, tracks, thermals, counts, wake);
    }

    /**
     * {@return ce mouvement, avec la réduction de traînée que le natif a rapportée (ADR-214 D8)}
     *
     * @param reduction de 0 (hors de tout sillage) à 1 ; {@code NaN} inconnue
     */
    public Motion withWake(float reduction) {
        return new Motion(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, loads,
                bogies, water, surfaces, envelopes, movingSurfaces, legs, tracks, thermals, ingested, reduction);
    }

    /**
     * {@return le nombre d'entités qu'un propulseur a avalées au dernier tick ; {@code NaN} inconnu}
     *
     * @param rank le rang du propulseur
     */
    public float ingested(int rank) {
        return rank < 0 || rank >= ingested.length ? Float.NaN : ingested[rank];
    }

    /**
     * {@return la température du moteur (rang 0) ou d'un propulseur (rang {@code 1 + n}), en K ; {@code NaN} inconnue}
     *
     * @param index le rang
     */
    public float temperature(int index) {
        if (index < 0 || index >= thermals.size() || thermals.get(index) == null) {
            return Float.NaN;
        }
        return thermals.get(index).temperature();
    }

    /**
     * {@return une grandeur d'une surface à incidence (ADR-214 D4)} Dans l'ordre : braquage (rad), incidence (rad),
     * portance (N), décrochage (0 ou 1) ; {@code NaN} inconnue.
     *
     * @param index le rang de la surface
     * @param field 0 à 3
     */
    public float surface(int index, int field) {
        if (index < 0 || index >= surfaces.size() || surfaces.get(index) == null) {
            return Float.NaN;
        }
        dev.axion.physics.SurfaceReport report = surfaces.get(index);
        return switch (field) {
            case 0 -> report.deflection();
            case 1 -> report.alpha();
            case 2 -> report.lift();
            default -> report.stalled() ? 1f : 0f;
        };
    }

    /**
     * {@return une grandeur d'une enveloppe (ADR-214 D7)} 0 : la température de son gaz (K), 1 : sa poussée (N) ;
     * {@code NaN} inconnue.
     *
     * @param index le rang de l'enveloppe
     * @param field 0 ou 1
     */
    public float envelope(int index, int field) {
        if (index < 0 || index >= envelopes.size() || envelopes.get(index) == null) {
            return Float.NaN;
        }
        dev.axion.physics.EnvelopeReport report = envelopes.get(index);
        return field == 0 ? report.temperature() : report.lift();
    }

    /**
     * Ce qu'on lit du fluide du niveau en un point (ADR-213 D7), des blocs du niveau, au serveur comme au client : les
     * tuiles du natif n'entourent que l'assembly et ne disent pas la colonne d'eau au-dessus d'un sous-marin profond.
     */
    public interface FluidProbe {

        /**
         * {@return la hauteur de fluide au-dessus du point, en blocs : de lui à la surface de la colonne de fluide qui le
         * contient ; 0 hors fluide}
         *
         * @param x en blocs du monde
         * @param y en blocs du monde
         * @param z en blocs du monde
         */
        double depth(double x, double y, double z);

        /**
         * {@return la masse volumique du fluide au point, en kg/m³ (ADR-213 D3) ; 0 hors fluide}
         *
         * @param x en blocs du monde
         * @param y en blocs du monde
         * @param z en blocs du monde
         */
        double density(double x, double y, double z);

        /**
         * {@return la part d'un segment vertical centré au point qui est dans le fluide, de 0 à 1} Un segment de hauteur
         * nulle vaut 1 dans le fluide, 0 hors.
         *
         * @param x en blocs du monde
         * @param y en blocs du monde, le milieu du segment
         * @param z en blocs du monde
         * @param height sa hauteur, en blocs
         */
        double immersion(double x, double y, double z, double height);
    }

    /**
     * {@return un point du repère d'un corps, en blocs du monde ; {@code null} sans pose connue}
     *
     * @param body le corps
     * @param local le point dans son repère
     */
    public static double[] pointOf(Body body, float[] local) {
        if (body == null || body.position() == null || body.rotation() == null) {
            return null;
        }
        double[] turned = rotate(body.rotation(), local[0], local[1], local[2]);
        double[] p = body.position();
        return new double[] {p[0] + turned[0], p[1] + turned[1], p[2] + turned[2]};
    }

    /**
     * Ce que l'eau dit d'une assembly (ADR-213 D7).
     *
     * @param ballasts le niveau de chaque ballast, de 0 à 1, dans l'ordre de {@code water.ballasts} ; vide inconnu
     * @param thrusters la part immergée du disque de chaque propulseur, de 0 à 1, dans l'ordre de
     *     {@code propulsion.thrusters} ; vide inconnue
     * @param probe le fluide du niveau, {@code null} inconnu
     */
    public record Water(float[] ballasts, float[] thrusters, FluidProbe probe) {

        /** Rien de connu. */
        public static final Water NONE = new Water(new float[0], new float[0], null);

        /** Copie les tableaux. */
        public Water {
            ballasts = ballasts.clone();
            thrusters = thrusters.clone();
        }

        @Override
        public float[] ballasts() {
            return ballasts.clone();
        }

        @Override
        public float[] thrusters() {
            return thrusters.clone();
        }
    }

    /**
     * {@return ce mouvement, avec ce que l'eau dit de l'assembly (ADR-213 D7)}
     *
     * @param value le niveau des ballasts, l'immersion des propulseurs et le fluide du niveau
     */
    public Motion withWater(Water value) {
        return new Motion(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, loads,
                bogies, value == null ? Water.NONE : value, surfaces, envelopes, movingSurfaces, legs, tracks, thermals, ingested, wake);
    }

    /**
     * {@return le niveau du ballast de ce rang, de 0 à 1 ; {@code NaN} inconnu (ADR-213 D7)}
     *
     * @param rank son rang dans {@code water.ballasts}
     */
    public double ballast(int rank) {
        float[] levels = water.ballasts;
        return rank >= 0 && rank < levels.length ? levels[rank] : Double.NaN;
    }

    /**
     * {@return la part immergée du disque du propulseur de ce rang, de 0 à 1 ; {@code NaN} inconnue (ADR-213 D7)}
     *
     * @param rank son rang dans {@code propulsion.thrusters}
     */
    public double thrusterImmersion(int rank) {
        float[] parts = water.thrusters;
        return rank >= 0 && rank < parts.length ? parts[rank] : Double.NaN;
    }

    /**
     * {@return la profondeur (champ 0, en blocs) ou la masse volumique du fluide (champ 1, en kg/m³) à l'origine d'un
     * corps (ADR-213 D7) ; {@code NaN} inconnue}
     *
     * @param body le corps
     * @param field 0 ou 1
     */
    public double fluid(Body body, int field) {
        if (water.probe == null || body.position() == null) {
            return Double.NaN;
        }
        double[] p = body.position();
        return field == 0 ? water.probe.depth(p[0], p[1], p[2]) : water.probe.density(p[0], p[1], p[2]);
    }

    /** Le plus de chenilles qu'un véhicule déclare (ADR-217 D1). */
    public static final int MAX_TRACKS = 8;

    /**
     * {@return ce mouvement, avec l'état des chenilles que le natif a rapporté (ADR-217 D6)} ; un rang sans rapport est
     * nul.
     *
     * @param reports les rapports, au rang de la definition
     */
    public Motion withTracks(List<dev.axion.physics.TrackReport> reports) {
        return new Motion(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, loads,
                bogies, water, surfaces, envelopes, movingSurfaces, legs, reports, thermals, ingested, wake);
    }

    /**
     * {@return une grandeur d'une chenille (ADR-217 D6)} 0 : la vitesse de la bande (m/s), 1 : son glissement
     * longitudinal, 2 : son glissement latéral, 3 : 1 si un échantillon de sol porte, 4 : la charge portée (N), 5 : la
     * part des échantillons de sol qui portent, 6 : le chemin parcouru par la bande (m) ; {@code NaN} inconnue.
     *
     * @param index le rang de la chenille
     * @param field 0 à 6
     */
    public float track(int index, int field) {
        if (index < 0 || index >= tracks.size() || tracks.get(index) == null) {
            return Float.NaN;
        }
        dev.axion.physics.TrackReport report = tracks.get(index);
        return switch (field) {
            case 0 -> report.speed();
            case 1 -> report.slipLong();
            case 2 -> report.slipLat();
            case 3 -> report.onGround() ? 1f : 0f;
            case 4 -> report.load();
            case 6 -> (float) report.travel();
            default -> report.grounded();
        };
    }

    /**
     * {@return la compression d'un galet d'une chenille (ADR-217 D6)}, relative à la pose du modèle, en fraction de son
     * débattement ; {@code NaN} inconnue.
     *
     * @param index le rang de la chenille
     * @param wheel le rang du galet
     */
    public float trackCompression(int index, int wheel) {
        if (index < 0 || index >= tracks.size() || tracks.get(index) == null) {
            return Float.NaN;
        }
        return tracks.get(index).compression(wheel);
    }

    /** Le plus de bogies qu'un véhicule déclare (ADR-218 D3). */
    public static final int MAX_BOGIES = 32;

    /**
     * {@return ce mouvement, avec l'état des bogies que le natif a rapporté (ADR-218 D10)} ; un rang sans rapport est nul.
     *
     * @param reports les rapports, au rang de la definition
     */
    public Motion withBogies(List<dev.axion.physics.BogieReport> reports) {
        return new Motion(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, loads,
                reports, water, surfaces, envelopes, movingSurfaces, legs, tracks, thermals, ingested, wake);
    }

    /**
     * {@return une grandeur d'un bogie (ADR-218 D10)} Dans l'ordre : vitesse, parcours, pente, courbure, déraillé ;
     * {@code NaN} inconnue.
     *
     * @param index le rang du bogie
     * @param field 0 à 4
     */
    public float bogie(int index, int field) {
        if (index < 0 || index >= bogies.size() || bogies.get(index) == null) {
            return Float.NaN;
        }
        dev.axion.physics.BogieReport report = bogies.get(index);
        return switch (field) {
            case 0 -> report.speed();
            case 1 -> report.travel();
            case 2 -> report.grade();
            case 3 -> report.curvature();
            case 5 -> report.section();
            default -> report.derailed() ? 1f : 0f;
        };
    }

    /** {@return 1 si chaque bogie rapporté est tenu à sa voie, 0 sinon ; {@code NaN} sans rapport (ADR-218 D10)} */
    public float onTrack() {
        boolean any = false;
        for (dev.axion.physics.BogieReport report : bogies) {
            if (report != null) {
                any = true;
                if (!report.onTrack()) {
                    return 0f;
                }
            }
        }
        return any ? 1f : Float.NaN;
    }

    /** Rien de connu. */
    public static final Motion NONE = new Motion(List.of(), List.of(), Float.NaN, Float.NaN);

    /** Copie les listes, qui peuvent porter des {@code null}. */
    public Motion {
        bodies = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(bodies));
        joints = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(joints));
        loads = loads.clone();
        water = water == null ? Water.NONE : water;
        surfaces = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(surfaces));
        envelopes = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(envelopes));
        movingSurfaces = movingSurfaces.clone();
        legs = legs.clone();
        tracks = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(tracks));
        thermals = java.util.Collections.unmodifiableList(new java.util.ArrayList<>(thermals));
        ingested = ingested.clone();
    }

    /** {@return une copie des lectures des pattes, voir {@code legs}} */
    @Override
    public double[] legs() {
        return legs.clone();
    }

    /**
     * {@return ce mouvement, avec ce que disent les pattes d'un marcheur (ADR-219 D9)}
     *
     * @param readings le rang de l'allure (−1 aucune), la vitesse au sol, puis l'appui et la phase de chaque patte ; vide
     *     inconnues
     */
    public Motion withLegs(double[] readings) {
        return new Motion(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, loads,
                bogies, water, surfaces, envelopes, movingSurfaces, readings, tracks, thermals, ingested, wake);
    }

    /**
     * {@return ce mouvement, avec ce que les pattes que le natif a posées disent (ADR-219 D9)} L'allure tenue est celle de
     * la première patte rapportée (−1 sans), la vitesse au sol celle du corps racine, l'appui et la phase de chaque patte
     * de {@code vehicle.legs.list} celles qu'on rapporte, 0 pour une patte absente du rapport ; inchangé sans patte
     * rapportée ou sans patte déclarée.
     *
     * @param posed les pattes du dernier pas où le marcheur était éveillé ; vide : il n'en dit rien
     * @param declared le nombre de pattes de {@code vehicle.legs.list}
     */
    public Motion withLegStates(List<dev.axion.net.LegsMessage.Leg> posed, int declared) {
        if (declared <= 0 || posed.isEmpty()) {
            return this;
        }
        double[] readings = new double[LEG_READINGS_AT + 2 * declared];
        int gait = posed.get(0).gait();
        readings[0] = gait == dev.axion.net.LegsMessage.NO_GAIT ? -1 : gait;
        Body root = bodies.isEmpty() ? null : bodies.get(0);
        readings[1] = root == null || root.linear() == null ? Double.NaN : Math.hypot(root.linear()[0], root.linear()[2]);
        for (dev.axion.net.LegsMessage.Leg leg : posed) {
            if (leg.index() >= 0 && leg.index() < declared) {
                readings[LEG_READINGS_AT + 2 * leg.index()] = (leg.flags() & dev.axion.physics.LegReport.ON_GROUND) != 0
                        ? 1 : 0;
                readings[LEG_READINGS_AT + 2 * leg.index() + 1] = leg.phase();
            }
        }
        return withLegs(readings);
    }

    /** Le rang, dans {@code legs}, de la première patte : l'allure et la vitesse la précèdent. */
    public static final int LEG_READINGS_AT = 2;

    /**
     * {@return le rang de l'allure tenue, −1 sans ; {@code NaN} inconnu}
     */
    public double legGait() {
        return legs.length >= LEG_READINGS_AT ? legs[0] : Double.NaN;
    }

    /**
     * {@return la vitesse au sol du marcheur, en m/s ; {@code NaN} inconnue}
     */
    public double legSpeed() {
        return legs.length >= LEG_READINGS_AT ? legs[1] : Double.NaN;
    }

    /**
     * {@return une grandeur d'une patte ; {@code NaN} inconnue}
     *
     * @param rank son rang dans {@code vehicle.legs.list}
     * @param field 0 l'appui (0 ou 1), 1 la phase de son cycle, de 0 à 1
     */
    public double leg(int rank, int field) {
        int at = LEG_READINGS_AT + 2 * rank + field;
        return rank >= 0 && at < legs.length ? legs[at] : Double.NaN;
    }

    @Override
    public double[] movingSurfaces() {
        return movingSurfaces.clone();
    }

    /**
     * {@return ce mouvement, avec la vitesse et le parcours de chaque surface mobile (ADR-216 D5)}
     *
     * @param readings la vitesse commandée puis la distance parcourue de chaque surface, à la suite ; vide inconnues
     */
    public Motion withMovingSurfaces(double[] readings) {
        return new Motion(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, loads,
                bogies, water, surfaces, envelopes, readings, legs, tracks, thermals, ingested, wake);
    }

    /**
     * {@return une grandeur d'une surface mobile ; {@code NaN} inconnue}
     *
     * @param rank son rang dans {@code moving_surfaces}
     * @param field 0 la vitesse commandée, 1 la distance parcourue
     */
    public double movingSurface(int rank, int field) {
        int at = 2 * rank + field;
        return rank >= 0 && at < movingSurfaces.length ? movingSurfaces[at] : Double.NaN;
    }

    /**
     * Un mouvement sans charge ni bogie connus.
     *
     * @param bodies chaque corps
     * @param joints chaque joint
     * @param anyGround contact d'un corps
     * @param anyFluid immersion d'un corps
     * @param environment l'environnement de la dimension
     * @param environmentTick le tick du serveur
     * @param fallen l'équilibre a lâché
     * @param leanTarget l'inclinaison de consigne
     */
    public Motion(List<Body> bodies, List<Joint> joints, float anyGround, float anyFluid,
            dev.axion.physics.EnvironmentTable.Resolved environment, long environmentTick, float fallen,
            float leanTarget) {
        this(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, new float[0],
                List.of(), Water.NONE);
    }

    @Override
    public float[] loads() {
        return loads.clone();
    }

    /**
     * {@return ce mouvement, avec la masse de chaque charge portée (ADR-217 D7)}
     *
     * @param masses la masse de chaque charge, en kg, dans l'ordre de la definition ; vide inconnue
     */
    public Motion withLoads(float[] masses) {
        return new Motion(bodies, joints, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, masses,
                bogies, water, surfaces, envelopes, movingSurfaces, legs, tracks, thermals, ingested, wake);
    }

    /**
     * {@return la masse de la charge de ce rang, en kg ; {@code NaN} inconnue}
     *
     * @param rank son rang dans {@code loads} de la definition
     */
    public double load(int rank) {
        return rank >= 0 && rank < loads.length ? loads[rank] : Double.NaN;
    }

    /**
     * Un mouvement sans environnement connu.
     *
     * @param bodies chaque corps
     * @param joints chaque joint
     * @param anyGround contact d'un corps
     * @param anyFluid immersion d'un corps
     */
    public Motion(List<Body> bodies, List<Joint> joints, float anyGround, float anyFluid) {
        this(bodies, joints, anyGround, anyFluid, null, -1, Float.NaN, Float.NaN);
    }

    /**
     * {@return ce mouvement, dans l'environnement donné (ADR-214 D1), sans horloge des rafales}
     *
     * @param value l'environnement résolu de la dimension, {@code null} inconnu
     */
    public Motion withEnvironment(dev.axion.physics.EnvironmentTable.Resolved value) {
        return withEnvironment(value, -1);
    }

    /**
     * {@return ce mouvement, dans l'environnement donné, au tick du serveur donné (ADR-214 D1, D2)}
     *
     * @param value l'environnement résolu de la dimension, {@code null} inconnu
     * @param tick le tick du serveur de cette trame ; négatif inconnu
     */
    public Motion withEnvironment(dev.axion.physics.EnvironmentTable.Resolved value, long tick) {
        return new Motion(bodies, joints, anyGround, anyFluid, value, tick, fallen, leanTarget, loads, bogies, water,
                surfaces, envelopes, movingSurfaces, legs, tracks, thermals, ingested, wake);
    }

    /**
     * {@return le vent en un point de cette trame, rafale comprise quand le tick est connu}
     *
     * @param position le point, en blocs du monde
     */
    public dev.axion.api.physics.DimensionEnvironment.Vector windAt(double[] position) {
        return environment.windAt(position[0], position[1], position[2], environmentTick);
    }

    /**
     * {@return l'environnement en un point de cette trame, rafales (quand le tick est connu) et zones comprises}
     *
     * @param position le point, en blocs du monde
     */
    public dev.axion.api.physics.EnvironmentSample environmentAt(double[] position) {
        return environment.sample(position[0], position[1], position[2], environmentTick);
    }

    /**
     * {@return ce mouvement, avec l'état de l'équilibre que le natif a rapporté (ADR-215 D7)} ; inchangé sans rapport.
     *
     * @param report le dernier rapport du véhicule, {@code null} sans
     * @param declared la definition déclare {@code vehicle.balance} : sans, les deux restent inconnues
     */
    public Motion withBalance(dev.axion.physics.VehicleReport report, boolean declared) {
        if (report == null || !declared) {
            return this;
        }
        return new Motion(bodies, joints, anyGround, anyFluid, environment, environmentTick,
                (report.flags() & dev.axion.physics.VehicleReport.FALLEN) != 0 ? 1f : 0f, report.leanTarget(), loads, bogies,
                water, surfaces, envelopes, movingSurfaces, legs, tracks, thermals, ingested, wake);
    }

    /**
     * {@return une grandeur de l'environnement au point donné (ADR-214 D1)} Dans l'ordre : vent en x, en y, en z (m/s),
     * vitesse du vent (m/s), masse volumique de l'air à l'altitude du point (kg/m³), température de l'air (K).
     *
     * @param field le rang de la grandeur, de 0 à 5
     * @param sample l'environnement au point, rafales et zones comprises ({@link #environmentAt})
     */
    public static double environment(int field, dev.axion.api.physics.EnvironmentSample sample) {
        return switch (field) {
            case 0 -> sample.wind().x();
            case 1 -> sample.wind().y();
            case 2 -> sample.wind().z();
            case 3 -> sample.wind().length();
            case 4 -> sample.airDensity();
            case 5 -> sample.airTemperature();
            default -> throw new IllegalArgumentException("grandeur d'environnement " + field);
        };
    }

    /** En deçà de cette vitesse relative à l'air, en m/s, l'incidence et le dérapage valent 0 : l'écoulement n'a pas de sens. */
    static final double STILL_AIR = 1e-3;

    /**
     * {@return une grandeur de l'écoulement de l'air autour d'un corps (ADR-214 D1)} Dans l'ordre :
     * <ul>
     *   <li>la vitesse relative à l'air, {@code |v − vent|}, en m/s ;</li>
     *   <li>l'incidence, en radians : l'angle, dans le plan avant-haut du corps, entre son avant ({@code −Z}) et sa
     *       vitesse relative à l'air ; positive quand l'air vient de dessous, nez au-dessus de la trajectoire (les signes
     *       d'ADR-208 : le tangage positif est nez en haut) ;</li>
     *   <li>le dérapage, en radians : l'angle entre cette vitesse et le plan avant-haut ; positif quand le corps glisse
     *       vers sa droite ({@code +X}), l'air venant de droite.</li>
     * </ul>
     * Sous {@value #STILL_AIR} m/s, l'incidence et le dérapage valent 0 ; sans vitesse ni rotation connues, {@code NaN}.
     *
     * @param field le rang de la grandeur, de 0 à 2
     * @param body le corps
     * @param wind le vent au corps, rafale comprise ({@link #windAt})
     */
    public static double air(int field, Body body, dev.axion.api.physics.DimensionEnvironment.Vector wind) {
        if (body.linear() == null || (field > 0 && body.rotation() == null)) {
            return Double.NaN;
        }
        double ax = body.linear()[0] - wind.x();
        double ay = body.linear()[1] - wind.y();
        double az = body.linear()[2] - wind.z();
        double speed = Math.sqrt(ax * ax + ay * ay + az * az);
        if (field == 0) {
            return speed;
        }
        if (speed < STILL_AIR) {
            return 0.0;
        }
        // Dans le repère du corps : la rotation inverse, le conjugué de la sienne.
        float[] q = body.rotation();
        float[] inverse = {-q[0], -q[1], -q[2], q[3]};
        double[] local = rotate(inverse, ax, ay, az);
        double forward = -local[2];
        double up = local[1];
        double right = local[0];
        return field == 1 ? StrictMath.atan2(-up, forward)
                : StrictMath.atan2(right, Math.sqrt(forward * forward + up * up));
    }

    /**
     * Un corps.
     *
     * @param position position monde de son origine, en blocs
     * @param rotation orientation monde {@code [x, y, z, w]}, unitaire
     * @param linear vitesse linéaire monde, en m/s, {@code null} inconnue
     * @param angular vitesse angulaire monde, en rad/s, {@code null} inconnue
     * @param onGround 1 s'il touche une collision du monde, 0 sinon, {@code NaN} inconnu
     * @param inFluid 1 s'il est immergé, 0 sinon, {@code NaN} inconnu
     * @param immersion sa part immergée, de 0 à 1, {@code NaN} inconnue
     */
    public record Body(double[] position, float[] rotation, float[] linear, float[] angular, float onGround,
            float inFluid, float immersion) {}

    /**
     * Un joint.
     *
     * @param position sa position (ADR-204 D5), {@code NaN} inconnue
     * @param velocity sa vitesse, {@code NaN} inconnue
     * @param force la force qu'il transmet, en newtons, {@code NaN} inconnue
     * @param torque le couple qu'il transmet, en newtons-mètres, {@code NaN} inconnu
     * @param bits {@link #BROKEN} et {@link #JAMMED}, ceux que les snapshots portent
     * @param setpoint la consigne que son moteur applique, {@code null} sans moteur commandé ou inconnue (ADR-216 D4)
     */
    public record Joint(float position, float velocity, float force, float torque, int bits, Setpoint setpoint) {

        /** Un joint sans consigne connue. */
        public Joint(float position, float velocity, float force, float torque, int bits) {
            this(position, velocity, force, torque, bits, null);
        }

        /** Le joint est rompu. */
        public static final int BROKEN = 1;

        /** Le joint est grippé. */
        public static final int JAMMED = 2;
    }

    /**
     * La consigne qu'un moteur de joint applique (ADR-216 D4).
     *
     * @param target cible d'un servo, {@code NaN} pour un moteur en vitesse
     * @param speed vitesse commandée, ou celle de la rampe d'un servo
     * @param maxForce force ou couple maximal
     */
    public record Setpoint(float target, float speed, float maxForce) {

        /** {@return ce que lit {@code joint.<nom>.command} : la cible d'un servo, la vitesse d'un moteur en vitesse} */
        public float command() {
            return Float.isNaN(target) ? speed : target;
        }
    }

    /**
     * {@return ce mouvement, avec la consigne qu'applique le moteur de chaque joint (ADR-216 D4)} Un joint rompu n'en a
     * plus ; un rang hors des joints est ignoré.
     *
     * @param setpoints la consigne de chaque joint commandé, par rang dans la definition
     */
    public Motion withSetpoints(java.util.Map<Integer, Setpoint> setpoints) {
        if (setpoints.isEmpty()) {
            return this;
        }
        List<Joint> all = new java.util.ArrayList<>(joints);
        for (int rank = 0; rank < all.size(); rank++) {
            Setpoint setpoint = setpoints.get(rank);
            Joint joint = all.get(rank);
            if (setpoint != null && joint != null && (joint.bits() & Joint.BROKEN) == 0) {
                all.set(rank, new Joint(joint.position(), joint.velocity(), joint.force(), joint.torque(), joint.bits(),
                        setpoint));
            }
        }
        return new Motion(bodies, all, anyGround, anyFluid, environment, environmentTick, fallen, leanTarget, loads,
                bogies, water, surfaces, envelopes, movingSurfaces, legs, tracks, thermals, ingested, wake);
    }

    /**
     * {@return la consigne de chaque moteur commandé, par rang de joint, telle que {@link #withSetpoints} la prend}
     *
     * @param motors les moteurs commandés
     * @param orders leurs consignes, dans le même ordre ; {@code null} sans
     */
    public static java.util.Map<Integer, Setpoint> setpoints(List<dev.axion.definition.JointMotors.Motor> motors,
            dev.axion.definition.JointMotors.Order[] orders) {
        if (orders == null || orders.length == 0 || orders.length != motors.size()) {
            return java.util.Map.of();
        }
        java.util.Map<Integer, Setpoint> setpoints = new java.util.HashMap<>();
        for (int i = 0; i < orders.length; i++) {
            setpoints.put(orders[i].joint(), new Setpoint(motors.get(i).servo() ? orders[i].target() : Float.NaN,
                    orders[i].speed(), orders[i].maxForce()));
        }
        return setpoints;
    }

    /**
     * {@return un corps déclaré, {@code null} s'il est inconnu}
     *
     * @param rank son rang dans {@code bodies} de la definition, 0 pour le corps racine
     */
    public Body body(int rank) {
        return rank >= 0 && rank < bodies.size() ? bodies.get(rank) : null;
    }

    /**
     * {@return un joint déclaré, {@code null} s'il est inconnu}
     *
     * @param rank son rang dans {@code joints} de la definition
     */
    public Joint joint(int rank) {
        return rank >= 0 && rank < joints.size() ? joints.get(rank) : null;
    }

    /**
     * {@return le node racine de chaque corps déclaré d'une definition, dans l'ordre de {@code bodies}} : -1 pour le
     * corps racine (rang 0), que l'assembly pose elle-même, et pour un corps dont le node n'est pas dans l'asset. Une
     * definition sans {@code bodies} a un seul corps, racine.
     *
     * @param root le document de la definition
     * @param nodeNames les noms des nodes de l'asset, dans leur ordre
     */
    public static int[] bodyNodes(com.google.gson.JsonObject root, List<String> nodeNames) {
        return bodyNodesOf(root, nodeNames);
    }

    /**
     * {@return vrai si la definition déclare l'équilibre d'un deux-roues, {@code vehicle.balance} (ADR-215 D1)} : sans, les
     * sources {@code balance.*} restent inconnues.
     *
     * @param root le document de la definition
     */
    public static boolean balanceDeclared(com.google.gson.JsonObject root) {
        return root != null && root.get("vehicle") instanceof com.google.gson.JsonObject vehicle
                && vehicle.get("balance") instanceof com.google.gson.JsonObject;
    }

    private static int[] bodyNodesOf(com.google.gson.JsonObject root, List<String> nodeNames) {
        if (!(root.get("bodies") instanceof com.google.gson.JsonArray bodies) || bodies.isEmpty()) {
            return new int[] {-1};
        }
        int[] nodes = new int[bodies.size()];
        nodes[0] = -1;
        for (int rank = 1; rank < nodes.length; rank++) {
            nodes[rank] = bodies.get(rank) instanceof com.google.gson.JsonObject body
                    && body.get("root_node") instanceof com.google.gson.JsonPrimitive node
                    ? nodeNames.indexOf(node.getAsString()) : -1;
        }
        return nodes;
    }

    /**
     * {@return le nombre de joints qu'une definition déclare}
     *
     * @param root le document de la definition
     */
    public static int jointCount(com.google.gson.JsonObject root) {
        return root.get("joints") instanceof com.google.gson.JsonArray joints ? joints.size() : 0;
    }

    /**
     * {@return ce qu'un client sait d'une assembly qu'il ne simule pas (ADR-204 D6)} : la pose dessinée de chaque corps,
     * la vitesse du corps racine que le dernier snapshot porte, les bits des joints ; le reste — contact, immersion,
     * vitesse d'un autre corps, position, vitesse, force et couple d'un joint — n'y est pas, et vient des lectures
     * envoyées.
     *
     * @param position position monde dessinée du corps racine
     * @param rotation orientation monde dessinée du corps racine {@code [x, y, z, w]}
     * @param linear vitesse linéaire du corps racine, en m/s
     * @param angular vitesse angulaire du corps racine, en rad/s
     * @param others les autres corps, en poses relatives au corps racine
     * @param bodyNodes le node de chaque corps déclaré, {@link #bodyNodes}
     * @param joints les bits des joints reçus
     * @param jointCount le nombre de joints déclarés
     */
    public static Motion seen(double[] position, float[] rotation, float[] linear, float[] angular,
            List<dev.axion.net.Interpolation.BodyPose> others, int[] bodyNodes,
            dev.axion.net.AssemblyState.JointBits joints, int jointCount) {
        java.util.List<Body> bodies = new java.util.ArrayList<>(bodyNodes.length);
        for (int rank = 0; rank < bodyNodes.length; rank++) {
            if (rank == 0) {
                bodies.add(new Body(position.clone(), rotation.clone(), linear.clone(), angular.clone(), Float.NaN,
                        Float.NaN, Float.NaN));
                continue;
            }
            Body found = null;
            for (dev.axion.net.Interpolation.BodyPose other : others) {
                if (other.node() == bodyNodes[rank]) {
                    double[] offset = rotate(rotation, other.offset()[0], other.offset()[1], other.offset()[2]);
                    found = new Body(new double[] {position[0] + offset[0], position[1] + offset[1],
                        position[2] + offset[2]}, multiply(rotation, other.rotation()), null, null, Float.NaN,
                            Float.NaN, Float.NaN);
                    break;
                }
            }
            bodies.add(found);
        }
        java.util.List<Joint> declared = new java.util.ArrayList<>(jointCount);
        for (int rank = 0; rank < jointCount; rank++) {
            declared.add(new Joint(Float.NaN, Float.NaN, Float.NaN, Float.NaN, rank < joints.count() ? joints.flags(rank)
                    : 0));
        }
        return new Motion(bodies, declared, Float.NaN, Float.NaN);
    }

    /** {@return {@code a × b}, deux quaternions {@code [x, y, z, w]}} */
    static float[] multiply(float[] a, float[] b) {
        return new float[] {
            a[3] * b[0] + a[0] * b[3] + a[1] * b[2] - a[2] * b[1],
            a[3] * b[1] - a[0] * b[2] + a[1] * b[3] + a[2] * b[0],
            a[3] * b[2] + a[0] * b[1] - a[1] * b[0] + a[2] * b[3],
            a[3] * b[3] - a[0] * b[0] - a[1] * b[1] - a[2] * b[2],
        };
    }

    /** En deçà de cet écart à 1 du sinus du tangage (à 1,4 mrad de la verticale), le nez est vertical : le roulis vaut 0. */
    private static final double POLE = 1e-6;

    /**
     * {@return le lacet d'une orientation, en radians dans ]−π ; π]}
     *
     * @param q l'orientation {@code [x, y, z, w]}
     */
    public static double yaw(float[] q) {
        double[] forward = rotate(q, 0, 0, -1);
        if (1.0 - Math.abs(forward[1]) < POLE) {
            // Nez à la verticale : le lacet se lit sur la droite, le roulis étant nul.
            double[] right = rotate(q, 1, 0, 0);
            return half(Math.atan2(-right[2], right[0]));
        }
        return half(Math.atan2(-forward[0], -forward[2]));
    }

    /**
     * {@return le tangage d'une orientation, en radians dans [−π/2 ; π/2], positif nez en haut}
     *
     * @param q l'orientation {@code [x, y, z, w]}
     */
    public static double pitch(float[] q) {
        double[] forward = rotate(q, 0, 0, -1);
        return Math.asin(Math.max(-1.0, Math.min(1.0, forward[1])));
    }

    /**
     * {@return le roulis d'une orientation, en radians dans ]−π ; π], positif quand le côté droit descend}
     *
     * @param q l'orientation {@code [x, y, z, w]}
     */
    public static double roll(float[] q) {
        double[] forward = rotate(q, 0, 0, -1);
        if (1.0 - Math.abs(forward[1]) < POLE) {
            return 0.0;
        }
        double[] right = rotate(q, 1, 0, 0);
        double[] up = rotate(q, 0, 1, 0);
        return half(Math.atan2(-right[1], up[1]));
    }

    /**
     * {@return un vecteur du monde exprimé dans le repère d'un corps : la rotation inverse de son orientation}
     *
     * @param q l'orientation {@code [x, y, z, w]}, unitaire
     * @param v le vecteur du monde
     */
    public static double[] toLocal(float[] q, float[] v) {
        return rotate(new float[] {-q[0], -q[1], -q[2], q[3]}, v[0], v[1], v[2]);
    }

    /** {@return {@code q · v · q⁻¹}} */
    static double[] rotate(float[] q, double vx, double vy, double vz) {
        double qx = q[0];
        double qy = q[1];
        double qz = q[2];
        double qw = q[3];
        // v' = v + w·t + q × t, avec t = 2·(q × v).
        double tx = 2 * (qy * vz - qz * vy);
        double ty = 2 * (qz * vx - qx * vz);
        double tz = 2 * (qx * vy - qy * vx);
        return new double[] {
            vx + qw * tx + (qy * tz - qz * ty), vy + qw * ty + (qz * tx - qx * tz), vz + qw * tz + (qx * ty - qy * tx),
        };
    }

    /** Ramène −π à π : l'intervalle est ]−π ; π]. */
    private static double half(double angle) {
        return angle <= -Math.PI ? Math.PI : angle;
    }

    /**
     * {@return la norme d'un vecteur, {@code NaN} s'il est inconnu}
     *
     * @param v le vecteur, {@code null} inconnu
     */
    static double norm(float[] v) {
        return v == null ? Double.NaN : Math.sqrt((double) v[0] * v[0] + (double) v[1] * v[1] + (double) v[2] * v[2]);
    }
}

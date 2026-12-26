package dev.axion.entity;

import dev.axion.api.vehicle.DriverInput;
import dev.axion.api.vehicle.VehicleView;
import dev.axion.api.vehicle.WheelView;
import java.util.List;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * L'état d'un véhicule au début d'un tick (ADR-167 D9, R-651) : ce que ses contrôleurs lisent et ce que
 * {@code VehicleControl.state()} rend. Figé à sa construction ; logique pure, sans Forge.
 *
 * <p>Les paramètres y sont composés <strong>sans</strong> les sorties des contrôleurs : chaque contrôleur lit la même
 * valeur, quel que soit leur ordre.
 */
public final class VehicleSnapshot implements VehicleView {

    /**
     * Une roue au début du tick.
     *
     * @param node son node dans le modèle
     * @param grounded elle touche le sol
     * @param compression sa compression, en fraction du débattement
     * @param spin sa vitesse de rotation, en rad/s
     * @param steer son braquage, en radians
     * @param slipLong son glissement longitudinal
     * @param slipLat son glissement latéral, en radians
     * @param wear l'usure de son pneu, de 0 à 1 (ADR-176 D4)
     * @param material l'identifiant du matériau qu'elle touche (ADR-181), {@code null} en l'air ou sans matériau
     * @param retraction la position de son escamotage, de 0 (sortie) à 1 (rangée) (CAP-100)
     */
    public record Wheel(String node, boolean grounded, double compression, double spin, double steer,
            double slipLong, double slipLat, double wear, String material, double retraction) implements WheelView {

        /** Une roue sortie. */
        public Wheel(String node, boolean grounded, double compression, double spin, double steer, double slipLong,
                double slipLat, double wear, String material) {
            this(node, grounded, compression, spin, steer, slipLong, slipLat, wear, material, 0.0);
        }

        /** Une roue dont le matériau n'est pas connu. */
        public Wheel(String node, boolean grounded, double compression, double spin, double steer, double slipLong,
                double slipLat, double wear) {
            this(node, grounded, compression, spin, steer, slipLong, slipLat, wear, null);
        }

        /** Refuse un node absent. */
        public Wheel {
            Objects.requireNonNull(node, "node");
        }

        @Override
        public java.util.Optional<net.minecraft.resources.ResourceLocation> surface() {
            return java.util.Optional.ofNullable(material)
                    .map(net.minecraft.resources.ResourceLocation::tryParse);
        }

        /** Une roue au pneu neuf. */
        public Wheel(String node, boolean grounded, double compression, double spin, double steer, double slipLong,
                double slipLat) {
            this(node, grounded, compression, spin, steer, slipLong, slipLat, 0.0);
        }
    }

    private final double speed;
    private final double rpm;
    private final int gear;
    private final DriverInput input;
    private final List<WheelView> wheels;
    private final double wet;
    private final List<String> variableNames;
    private final double[] variableValues;
    private final List<String> parameterNames;
    private final double[] parameterValues;
    private final java.util.function.ToDoubleFunction<String> sources;
    private final List<String> legNames;
    private final List<String> gaitNames;
    private final Supplier<List<LegContact>> legContacts;

    /**
     * @param speed sa vitesse le long de son avant, en m/s
     * @param rpm le régime de son moteur
     * @param gear le rapport engagé
     * @param input l'entrée qui le conduit
     * @param wheels ses roues, dans l'ordre de la definition
     * @param wet le mouillé de la route sous lui, de 0 à 1 (ADR-176 D5)
     * @param variableNames les noms de ses variables, dans l'ordre de la definition
     * @param variableValues leurs valeurs, dans le même ordre
     * @param parameterNames les noms de ses paramètres
     * @param parameterValues leurs valeurs composées sans les sorties des contrôleurs, dans le même ordre
     */
    public VehicleSnapshot(double speed, double rpm, int gear, DriverInput input, List<? extends WheelView> wheels,
            double wet, List<String> variableNames, double[] variableValues, List<String> parameterNames,
            double[] parameterValues) {
        if (variableNames.size() != variableValues.length || parameterNames.size() != parameterValues.length) {
            throw new IllegalArgumentException("autant de valeurs que de noms attendues");
        }
        this.speed = speed;
        this.rpm = rpm;
        this.gear = gear;
        this.input = Objects.requireNonNull(input, "input");
        this.wheels = List.copyOf(wheels);
        this.wet = wet;
        this.variableNames = List.copyOf(variableNames);
        this.variableValues = variableValues.clone();
        this.parameterNames = List.copyOf(parameterNames);
        this.parameterValues = parameterValues.clone();
        this.sources = null;
        this.legNames = List.of();
        this.gaitNames = List.of();
        this.legContacts = List::of;
    }

    private VehicleSnapshot(VehicleSnapshot from, List<String> legNames, List<String> gaitNames,
            Supplier<List<LegContact>> legContacts) {
        this.speed = from.speed;
        this.rpm = from.rpm;
        this.gear = from.gear;
        this.input = from.input;
        this.wheels = from.wheels;
        this.wet = from.wet;
        this.variableNames = from.variableNames;
        this.variableValues = from.variableValues;
        this.parameterNames = from.parameterNames;
        this.parameterValues = from.parameterValues;
        this.sources = from.sources;
        this.legNames = List.copyOf(legNames);
        this.gaitNames = List.copyOf(gaitNames);
        this.legContacts = Objects.requireNonNull(legContacts, "legContacts");
    }

    private VehicleSnapshot(VehicleSnapshot from, java.util.function.ToDoubleFunction<String> sources) {
        this.speed = from.speed;
        this.rpm = from.rpm;
        this.gear = from.gear;
        this.input = from.input;
        this.wheels = from.wheels;
        this.wet = from.wet;
        this.variableNames = from.variableNames;
        this.variableValues = from.variableValues;
        this.parameterNames = from.parameterNames;
        this.parameterValues = from.parameterValues;
        this.sources = Objects.requireNonNull(sources, "sources");
        this.legNames = from.legNames;
        this.gaitNames = from.gaitNames;
        this.legContacts = from.legContacts;
    }

    /**
     * {@return la même vue, qui connaît les pattes et les allures de la definition} (ADR-219 D9) {@link #legs()} les lit par
     * les sources {@code leg.<nom>.*}, {@code legs.gait} et {@code legs.speed}.
     *
     * @param legNames les noms de {@code vehicle.legs.list}, dans l'ordre ; {@code null} pour une patte sans nom
     * @param gaitNames les noms de {@code vehicle.legs.gaits}, dans l'ordre
     * @param contacts la cible et le sol de chaque patte connue, lus à chaque {@link #legs()}
     */
    public VehicleSnapshot withLegs(List<String> legNames, List<String> gaitNames,
            Supplier<List<LegContact>> contacts) {
        return new VehicleSnapshot(this, legNames.stream().map(name -> name == null ? "" : name).toList(),
                gaitNames.stream().map(name -> name == null ? "" : name).toList(), contacts);
    }

    /**
     * Où va le pied d'une patte, et sur quoi il porte (ADR-219 D9).
     *
     * @param index son rang dans {@code vehicle.legs.list}
     * @param target le point du monde où il se pose, ou s'est posé
     * @param material l'identifiant du matériau qu'il touche, {@code null} en l'air ou sur un sol qui n'en déclare pas
     */
    public record LegContact(int index, net.minecraft.world.phys.Vec3 target, String material) {}

    @Override
    public java.util.Optional<dev.axion.api.vehicle.LegsView> legs() {
        if (legNames.isEmpty() || sources == null) {
            return java.util.Optional.empty();
        }
        double gait;
        double speed;
        List<dev.axion.api.vehicle.LegsView.LegView> legs = new java.util.ArrayList<>(legNames.size());
        try {
            gait = sources.applyAsDouble("legs.gait");
            speed = sources.applyAsDouble("legs.speed");
            List<LegContact> contacts = legContacts.get();
            for (int rank = 0; rank < legNames.size(); rank++) {
                String name = legNames.get(rank);
                LegContact contact = null;
                for (LegContact candidate : contacts) {
                    contact = candidate.index() == rank ? candidate : contact;
                }
                legs.add(new dev.axion.api.vehicle.LegsView.LegView(name,
                        sources.applyAsDouble("leg." + name + ".on_ground") > 0.5,
                        sources.applyAsDouble("leg." + name + ".phase"),
                        java.util.Optional.ofNullable(contact == null ? null : contact.target()),
                        java.util.Optional.ofNullable(contact == null || contact.material() == null ? null
                                : net.minecraft.resources.ResourceLocation.tryParse(contact.material()))));
            }
        } catch (IllegalArgumentException | UnsupportedOperationException unknown) {
            return java.util.Optional.empty();
        }
        if (Double.isNaN(gait) || Double.isNaN(speed)) {
            return java.util.Optional.empty();
        }
        long rank = Math.round(gait);
        String name = rank >= 0 && rank < gaitNames.size() ? gaitNames.get((int) rank) : null;
        return java.util.Optional.of(new dev.axion.api.vehicle.LegsView(
                java.util.Optional.ofNullable(name == null || name.isEmpty() ? null : name), speed, legs));
    }

    /**
     * {@return la même vue, qui lit les sources procédurales par {@code sources}} (ADR-173 D1).
     *
     * @param sources lit une source de l'ANNEXE A.4 par son nom, au début du tick ; lève
     *     {@link IllegalArgumentException} pour un nom inconnu
     */
    public VehicleSnapshot withSources(java.util.function.ToDoubleFunction<String> sources) {
        return new VehicleSnapshot(this, sources);
    }

    @Override
    public double speed() {
        return speed;
    }

    @Override
    public double rpm() {
        return rpm;
    }

    @Override
    public int gear() {
        return gear;
    }

    @Override
    public DriverInput input() {
        return input;
    }

    @Override
    public List<WheelView> wheels() {
        return wheels;
    }

    @Override
    public double wet() {
        return wet;
    }

    @Override
    public double variable(String name) {
        int index = variableNames.indexOf(Objects.requireNonNull(name, "name"));
        if (index < 0) {
            throw new IllegalArgumentException("variable « " + name + " » inconnue de ce véhicule ; il a : "
                    + String.join(", ", variableNames));
        }
        return variableValues[index];
    }

    @Override
    public boolean hasVariable(String name) {
        return variableNames.contains(Objects.requireNonNull(name, "name"));
    }

    @Override
    public double parameter(String name) {
        int index = parameterNames.indexOf(Objects.requireNonNull(name, "name"));
        if (index < 0) {
            throw new IllegalArgumentException("paramètre « " + name + " » inconnu de ce véhicule ; il a : "
                    + String.join(", ", parameterNames));
        }
        return parameterValues[index];
    }

    @Override
    public boolean hasParameter(String name) {
        return parameterNames.contains(name);
    }

    @Override
    public double source(String name) {
        Objects.requireNonNull(name, "name");
        if (sources == null) {
            throw new UnsupportedOperationException("source « " + name + " » : cette vue n'a pas de trame");
        }
        return sources.applyAsDouble(name);
    }

    @Override
    public List<dev.axion.api.vehicle.TrackView> tracks() {
        return sources instanceof dev.axion.render.SourceReader.Instant instant ? instant.tracks() : List.of();
    }

    @Override
    public dev.axion.api.assembly.JointView joint(String name) {
        Objects.requireNonNull(name, "name");
        return bodies().joint(name);
    }

    @Override
    public dev.axion.api.vehicle.BodyView body() {
        return bodies().body(null);
    }

    @Override
    public dev.axion.api.vehicle.BodyView body(String name) {
        return bodies().body(Objects.requireNonNull(name, "name"));
    }

    @Override
    public dev.axion.api.physics.EnvironmentSample environment() {
        return bodies().environment();
    }

    /**
     * {@return le temps que le moteur a passé à préparer les sources de cette vue à leur première lecture, en
     * nanosecondes ; 0 sans source lue} Ce que le coût d'un contrôleur ne compte pas (ADR-204, tranche 4).
     */
    public long preparationNanos() {
        return sources instanceof dev.axion.render.SourceReader.Instant instant ? instant.preparationNanos() : 0L;
    }

    /** {@return la lecture qui sait les corps (ADR-204 D5) : celle des sources, quand elle les sait} */
    private dev.axion.render.SourceReader.Instant bodies() {
        if (!(sources instanceof dev.axion.render.SourceReader.Instant instant)) {
            throw new UnsupportedOperationException("body : cette vue n'a pas de trame");
        }
        return instant;
    }
}

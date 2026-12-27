package dev.axion.entity;

import dev.axion.api.vehicle.DriverInput;
import dev.axion.definition.VehicleExtensions;
import dev.axion.net.AssemblyState;
import dev.axion.net.Interpolation;
import dev.axion.net.MotorStates;
import dev.axion.physics.AssemblyStateView;
import dev.axion.seat.VehicleInput;
import java.util.ArrayList;
import java.util.List;
import java.util.function.LongSupplier;

/**
 * Les contrôleurs du véhicule que le client prédit (ADR-168 D6, ADR-167 D9, CAP-40) : appelés à chaque tick prédit et
 * à chaque tick rejoué, sur l'état du début du tick, comme le serveur les appelle sur le sien.
 *
 * <p>L'état du début d'un tick est celui de la fin du précédent. Après un pas prédit, la vue se bâtit de sa collecte,
 * comme le serveur bâtit la sienne ({@code AxionEntity.vehicleSnapshot}) : les rapports du moteur et des roues, la
 * vitesse du corps racine le long de son avant. Après une correction restaurée, seul le bloc du serveur existe : il se
 * lit, et la compression de chaque roue, que le bloc porte brute, se ramène à celle des rapports — relative à la pose
 * du modèle, {@code clamp(c, -1, 1) - settled}, {@code settled} relevé sur les pas prédits ({@link #settled}).
 * Les variables sont celles d'après l'entrée du tick, les paramètres ceux d'avant les sorties des contrôleurs.
 *
 * <p>Le contrat d'un contrôleur — une fonction de ce qu'il lit, sans état caché — le rend rembobinable : rejoué sur le
 * même état, il rend les mêmes sorties. Le budget et les fautes du lanceur restent propres au client.
 */
public final class PredictedControl {

    private final ControllerRunner runner;

    /**
     * @param limits le budget des contrôleurs ({@code [vehicle]})
     * @param clock l'horloge du budget, en nanosecondes
     */
    public PredictedControl(ControllerRunner.Limits limits, LongSupplier clock) {
        runner = new ControllerRunner(limits, clock);
    }

    /** {@return le coût mesuré de chaque contrôleur prédit, et son état chez ce client (ADR-167 D10)} */
    public List<ControllerRunner.Cost> costs() {
        return runner.costs();
    }

    /**
     * {@return l'entrée que lisent les sources d'un pas} Les sources se lisent dans l'état répliqué du début du tick
     * (ADR-173 D1) : l'accélérateur, le frein, le frein à main et l'attitude sont ceux de l'entrée que le pas d'avant a
     * appliquée, et la direction celle que le natif a posée à ce pas-là, non celle que le conducteur demande à celui-ci.
     * Un pas prédit qui lirait l'entrée du pas même avancerait d'un tick sur le serveur, et une direction demandée
     * d'un coup serait lue d'un coup quand le natif la rampe. Le serveur la lit au cran du réseau (1/255, 1/127) : elle
     * l'est ici aussi, faute de quoi une direction de 0,15 se lirait 0,15 d'un côté et 19/127 de l'autre.
     *
     * @param applied l'entrée du pas d'avant, ou {@code null} sans pas d'avant : celle de ce pas tient lieu
     * @param current l'entrée de ce pas
     * @param steer la direction du rapport du natif au pas d'avant, ou {@code null} sans rapport : celle de l'entrée
     *     d'avant tient lieu
     */
    public static VehicleInput sourceInput(VehicleInput applied, VehicleInput current, Float steer) {
        VehicleInput base = applied == null ? current : applied;
        AssemblyState.Vehicle read = AssemblyState.Vehicle.of(0f, 0f, 0, 0, base.throttle(), base.brake(),
                steer == null ? base.steer() : steer, base.handbrake(), new float[0], 0f, MotorStates.NONE, new float[0],
                base.pitch(), base.roll(), base.yaw());
        return new VehicleInput(read.throttle(), read.brake(), read.steer(), base.clutch(), read.handbrake(),
                base.gear(), base.flags(), read.pitch(), read.roll(), read.yaw());
    }

    /**
     * {@return le régime que lisent les sources d'un pas, au cran du réseau, comme au serveur}
     *
     * @param rpm le régime du rapport du natif, en tr/min
     */
    public static float sourceRpm(float rpm) {
        return AssemblyState.Vehicle.of(rpm, 0f, 0, 0, 0f, 0f, 0f, 0f).rpm();
    }

    /**
     * {@return la vue d'un tick, ou {@code null} si le bloc ne porte pas de véhicule, ou s'il manque une pièce}
     *
     * @param previous le bloc d'état de la fin du tick précédent
     * @param wheelNodes les nodes des roues, dans l'ordre de la definition
     * @param variableNames les noms des variables, dans l'ordre de la definition
     * @param variableValues leurs valeurs, après l'entrée du tick
     * @param table les paramètres du tick, avant les sorties des contrôleurs
     * @param input l'entrée du conducteur pour ce tick
     * @param surfaces le matériau vu en dernier sous chaque roue ({@link #surfaces}), le bloc ne le portant pas ;
     *     {@code null} sans
     */
    public static VehicleSnapshot view(byte[] previous, float[] settled, List<String> wheelNodes,
            List<String> variableNames, double[] variableValues, AssemblyParameters table, VehicleInput input,
            String[] surfaces) {
        AssemblyStateView.Vehicle vehicle = AssemblyStateView.vehicle(previous);
        AssemblyStateView.Root root = AssemblyStateView.root(previous);
        // ADR-204 D4 : un véhicule sans roue a sa vue ; ce qui n'est pas un véhicule n'a pas de bloc de véhicule.
        if (vehicle == null || root == null || table == null) {
            return null;
        }
        List<VehicleSnapshot.Wheel> wheels = new ArrayList<>(wheelNodes.size());
        for (int i = 0; i < wheelNodes.size(); i++) {
            AssemblyStateView.Wheel wheel = i < vehicle.wheels().size() ? vehicle.wheels().get(i) : null;
            if (wheel == null) {
                wheels.add(new VehicleSnapshot.Wheel(wheelNodes.get(i), false, 0.0, 0.0, 0.0, 0.0, 0.0));
                continue;
            }
            float rest = settled != null && i < settled.length ? settled[i] : 0f;
            float compression = Math.max(-1f, Math.min(1f, wheel.compression())) - rest;
            wheels.add(new VehicleSnapshot.Wheel(wheelNodes.get(i), wheel.onGround(), compression, wheel.spin(),
                    wheel.steer(), wheel.slipLong(), wheel.slipLat(), wheel.wear(),
                    wheel.onGround() ? at(surfaces, i) : null, wheel.retraction()));
        }
        return snapshot(Interpolation.forwardSpeed(root.linear(), root.rotation()), vehicle.rpm(), vehicle.gear(),
                wheels, vehicle.wet(), variableNames, variableValues, table, input);
    }

    /**
     * {@return la vue d'un tick bâtie de la collecte du pas précédent, comme le serveur bâtit la sienne ; {@code null}
     * si la collecte ne rapporte pas le corps racine ou le moteur du véhicule}
     *
     * @param result la collecte du pas précédent
     * @param handle le rang du handle du véhicule
     * @param generation sa génération
     * @param rootNode le node de son corps racine
     * @param wheelNodes les nodes des roues, dans l'ordre de la definition
     * @param variableNames les noms des variables
     * @param variableValues leurs valeurs, après l'entrée du tick
     * @param table les paramètres du tick, avant les sorties des contrôleurs
     * @param input l'entrée du conducteur pour ce tick
     * @param surfaces le matériau sous chaque roue, celui de cette collecte compris ({@link #surfaces})
     * @param wet le mouillé que le serveur a envoyé, celui que le natif prédit a reçu (ADR-176 D5) : la collecte ne le
     *     porte pas
     */
    public static VehicleSnapshot view(dev.axion.physics.CollectResult result, int handle, int generation, int rootNode,
            List<String> wheelNodes, List<String> variableNames, double[] variableValues, AssemblyParameters table,
            VehicleInput input, String[] surfaces, double wet) {
        if (table == null) {
            return null;
        }
        dev.axion.physics.BodyState root = null;
        for (dev.axion.physics.BodyState state : result.bodies()) {
            if (state.handleIndex() == handle && state.handleGeneration() == generation && state.node() == rootNode) {
                root = state;
                break;
            }
        }
        dev.axion.physics.VehicleReport engine = null;
        for (dev.axion.physics.VehicleReport report : result.vehicles()) {
            if (report.handleIndex() == handle && report.handleGeneration() == generation) {
                engine = report;
            }
        }
        if (root == null || engine == null) {
            return null;
        }
        VehicleSnapshot.Wheel[] wheels = new VehicleSnapshot.Wheel[wheelNodes.size()];
        for (dev.axion.physics.WheelReport wheel : result.wheels()) {
            if (wheel.handleIndex() == handle && wheel.handleGeneration() == generation && wheel.index() >= 0
                    && wheel.index() < wheels.length) {
                wheels[wheel.index()] = new VehicleSnapshot.Wheel(wheelNodes.get(wheel.index()), wheel.onGround(),
                        wheel.compression(), wheel.spinSpeed(), wheel.steerAngle(), wheel.slipLong(), wheel.slipLat(),
                        wheel.wear(), at(surfaces, wheel.index()), wheel.retraction());
            }
        }
        List<VehicleSnapshot.Wheel> list = new ArrayList<>(wheels.length);
        for (int i = 0; i < wheels.length; i++) {
            list.add(wheels[i] != null ? wheels[i]
                    : new VehicleSnapshot.Wheel(wheelNodes.get(i), false, 0.0, 0.0, 0.0, 0.0, 0.0));
        }
        return snapshot(Interpolation.forwardSpeed(root.linearVelocity(), root.rotation()), engine.rpm(),
                engine.gear(), list, wet, variableNames, variableValues, table, input);
    }

    /**
     * {@return le matériau que la prédiction a vu en dernier sous chaque roue (ADR-181) : celui de la collecte, sinon
     * celui d'avant}
     *
     * @param result la collecte d'un pas prédit
     * @param handle le rang du handle du véhicule
     * @param generation sa génération
     * @param wheels le nombre de roues
     * @param ids l'identifiant d'un index de la table de la session, {@code null} sans
     * @param previous les matériaux d'avant ce pas, {@code null} sans
     */
    public static String[] surfaces(dev.axion.physics.CollectResult result, int handle, int generation, int wheels,
            java.util.function.IntFunction<String> ids, String[] previous) {
        String[] seen = new String[wheels];
        for (int i = 0; i < wheels; i++) {
            seen[i] = at(previous, i);
        }
        for (dev.axion.physics.WheelReport wheel : result.wheels()) {
            if (wheel.handleIndex() == handle && wheel.handleGeneration() == generation && wheel.index() >= 0
                    && wheel.index() < wheels) {
                seen[wheel.index()] = ids.apply(wheel.material());
            }
        }
        return seen;
    }

    private static String at(String[] surfaces, int wheel) {
        return surfaces != null && wheel < surfaces.length ? surfaces[wheel] : null;
    }

    /**
     * {@return la compression de repos de chaque roue, relevée d'un même pas : brute dans le bloc, relative dans les
     * rapports ; {@code null} s'il manque l'une ou l'autre} Constante d'un véhicule : celle de son modèle posé.
     *
     * @param state le bloc exporté du pas
     * @param result la collecte du même pas
     * @param handle le rang du handle du véhicule
     * @param generation sa génération
     */
    public static float[] settled(byte[] state, dev.axion.physics.CollectResult result, int handle, int generation) {
        AssemblyStateView.Vehicle vehicle = AssemblyStateView.vehicle(state);
        if (vehicle == null) {
            return null;
        }
        float[] settled = new float[vehicle.wheels().size()];
        boolean[] seen = new boolean[settled.length];
        for (dev.axion.physics.WheelReport wheel : result.wheels()) {
            if (wheel.handleIndex() == handle && wheel.handleGeneration() == generation && wheel.index() >= 0
                    && wheel.index() < settled.length) {
                float raw = Math.max(-1f, Math.min(1f, vehicle.wheels().get(wheel.index()).compression()));
                settled[wheel.index()] = raw - wheel.compression();
                seen[wheel.index()] = true;
            }
        }
        for (boolean wheel : seen) {
            if (!wheel) {
                return null;
            }
        }
        return settled;
    }

    private static VehicleSnapshot snapshot(double speed, float rpm, int gear, List<VehicleSnapshot.Wheel> wheels,
            double wet, List<String> variableNames, double[] variableValues, AssemblyParameters table,
            VehicleInput input) {
        double[] parameters = new double[table.tuning().size()];
        for (int i = 0; i < parameters.length; i++) {
            parameters[i] = table.uncontrolled(i);
        }
        DriverInput driver = input.toApi();
        return new VehicleSnapshot(speed, rpm, gear, driver, wheels, wet, variableNames, variableValues,
                table.tuning().names(), parameters);
    }

    /**
     * {@return ce que les contrôleurs rendent pour ce tick}
     *
     * @param attached les contrôleurs du véhicule, dans leur ordre
     * @param view la vue du tick
     */
    public ControllerRunner.Outcome run(List<VehicleExtensions.Controller> attached, VehicleSnapshot view) {
        return runner.run(attached, view);
    }

    /**
     * {@return ce que les contrôleurs rendent pour ce tick, ses corps nommés connus (ADR-204 D7)}
     *
     * @param attached les contrôleurs du véhicule, dans leur ordre
     * @param view la vue du tick
     * @param bodies les noms des corps de {@code bodies}, rang par rang ; {@code null} pour un corps sans nom
     */
    public ControllerRunner.Outcome run(List<VehicleExtensions.Controller> attached, VehicleSnapshot view,
            List<String> bodies) {
        return runner.run(attached, view, bodies);
    }

    /**
     * {@return ce que les contrôleurs rendent pour ce tick, ses corps nommés et ses joints connus (ADR-216 D2)}
     *
     * @param attached les contrôleurs du véhicule, dans leur ordre
     * @param view la vue du tick
     * @param bodies les noms des corps de {@code bodies}, rang par rang ; {@code null} pour un corps sans nom
     * @param joints les joints de sa definition
     */
    public ControllerRunner.Outcome run(List<VehicleExtensions.Controller> attached, VehicleSnapshot view,
            List<String> bodies, dev.axion.definition.JointMotors.Table joints) {
        return runner.run(attached, view, bodies, joints);
    }

    /**
     * {@return ce que les contrôleurs rendent pour ce tick, ses pattes et ses allures connues (ADR-219 D9)}
     *
     * @param attached les contrôleurs du véhicule, dans leur ordre
     * @param view la vue du tick
     * @param bodies les noms des corps de {@code bodies} ; {@code null} pour un corps sans nom
     * @param joints les joints de sa definition
     * @param legs ses pattes et ses allures
     */
    public ControllerRunner.Outcome run(List<VehicleExtensions.Controller> attached, VehicleSnapshot view,
            List<String> bodies, dev.axion.definition.JointMotors.Table joints,
            dev.axion.definition.LegCommands.Spec legs) {
        return runner.run(attached, view, bodies, joints, legs);
    }

    /**
     * {@return ce que les contrôleurs rendent pour ce tick, ses corps, ses joints et ses chenilles connus (ADR-217 D3)}
     *
     * @param attached les contrôleurs du véhicule, dans leur ordre
     * @param view la vue du tick
     * @param bodies les noms des corps de {@code bodies}, rang par rang ; {@code null} pour un corps sans nom
     * @param joints les joints de sa definition
     * @param tracks les noms de ses chenilles, dans l'ordre de la definition
     */
    public ControllerRunner.Outcome run(List<VehicleExtensions.Controller> attached, VehicleSnapshot view,
            List<String> bodies, dev.axion.definition.JointMotors.Table joints, List<String> tracks) {
        return runner.run(attached, view, bodies, joints, tracks);
    }

    /**
     * {@return ce que les contrôleurs rendent pour ce tick, ses pattes, ses allures et ses chenilles connues (ADR-219 D9, ADR-217 D3)}
     *
     * @param attached les contrôleurs du véhicule, dans leur ordre
     * @param view la vue du tick
     * @param bodies les noms des corps de {@code bodies} ; {@code null} pour un corps sans nom
     * @param joints les joints de sa definition
     * @param legs ses pattes et ses allures
     * @param tracks les noms de ses chenilles, dans l'ordre de la definition
     */
    public ControllerRunner.Outcome run(List<VehicleExtensions.Controller> attached, VehicleSnapshot view,
            List<String> bodies, dev.axion.definition.JointMotors.Table joints,
            dev.axion.definition.LegCommands.Spec legs, List<String> tracks) {
        return runner.run(attached, view, bodies, joints, legs, tracks);
    }
}

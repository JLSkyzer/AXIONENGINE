package com.example.addon;

import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.EnergyStore;
import dev.axion.api.assembly.Modifier;
import dev.axion.api.assembly.Parameters;
import dev.axion.api.content.DefinitionDescription;
import dev.axion.api.physics.RayHit;
import dev.axion.api.quality.QualityProfile;
import dev.axion.api.testing.AxionGameTests;
import dev.axion.api.vehicle.DriverInput;
import dev.axion.api.vehicle.VehicleControl;
import java.util.List;
import java.util.Optional;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.joml.Vector3d;

/**
 * The addon's GameTests: they run in a real game server with `./gradlew runGameTestServer`, and never in a player's
 * game. AXION provides the helpers and the slab the tests stand on.
 */
@GameTestHolder(ExampleAddon.MOD_ID)
@PrefixGameTestTemplate(false)
public final class ExampleAddonGameTests {

    private ExampleAddonGameTests() {}

    // --8<-- [start:test]
    /** The JSON crate is loaded, falls onto the slab and comes to rest. */
    @GameTest(template = AxionGameTests.DALLE, timeoutTicks = 200)
    public static void crateFallsAndRests(GameTestHelper helper) {
        AxionGameTests.assertLoaded(helper, "example_addon:crate");
        Assembly crate = AxionGameTests.spawn(helper, "example_addon:crate",
                new Vec3(4.5, AxionGameTests.DESSUS_DALLE + 3, 4.5));
        AxionGameTests.succeedWhenAtRest(helper, crate);
    }
    // --8<-- [end:test]

    /** The crate written in Java with the builder is loaded too. */
    @GameTest(template = AxionGameTests.DALLE)
    public static void heavyCrateIsLoaded(GameTestHelper helper) {
        AxionGameTests.assertLoaded(helper, "example_addon:heavy_crate");
        helper.succeed();
    }

    // --8<-- [start:speed]
    /**
     * CAP-114 and CAP-107 through the API alone: the crate is found by its id and among its world's assemblies; a forced
     * top speed of 5 m/s bounds the 20 m/s this mod imposes, and releasing the cause gives the speed back.
     */
    @GameTest(template = AxionGameTests.DALLE, timeoutTicks = 200)
    public static void imposedVelocityRespectsTheTopSpeed(GameTestHelper helper) {
        AxionGameTests.assertLoaded(helper, "example_addon:crate");
        Assembly crate = AxionGameTests.spawn(helper, "example_addon:crate",
                new Vec3(4.5, AxionGameTests.DESSUS_DALLE + 6, 4.5));
        var assemblies = AxionApi.get().assemblies();
        helper.assertTrue(assemblies.byId(crate.id()).map(Assembly::id).equals(Optional.of(crate.id())),
                "found by its id");
        helper.assertTrue(assemblies.all(helper.getLevel()).stream().anyMatch(a -> a.id().equals(crate.id())),
                "listed among its world's assemblies");
        crate.forceMaxSpeed("example_addon:limiter", 5.0);
        helper.assertTrue(crate.speedLimit().metresPerSecond() == 5.0, "the cause bounds it: " + crate.speedLimit());
        helper.startSequence()
                .thenExecute(() -> crate.setLinearVelocity(new Vec3(20, 0, 0)))
                .thenWaitUntil(() -> helper.assertTrue(crate.linearVelocity().length() > 1.0, "not moving yet"))
                .thenExecute(() -> helper.assertTrue(crate.linearVelocity().length() <= 5.0 + 1.0e-3,
                        "bounded at 5 m/s: " + crate.linearVelocity()))
                .thenExecute(() -> {
                    // CAP-114: the mass the engine simulates, its centre and its inertia, read through the API alone.
                    var mass = crate.massProperties().orElseThrow();
                    helper.assertTrue(mass.mass() > 0, "a mass: " + mass);
                    helper.assertTrue(mass.centerOfMass().distanceTo(crate.transform().position()) < 2.0,
                            "its centre is on the crate: " + mass.centerOfMass());
                    helper.assertTrue(mass.inertia().m00() > 0 && mass.inertia().m11() > 0 && mass.inertia().m22() > 0,
                            "a positive inertia: " + mass.inertia());
                })
                .thenExecute(() -> {
                    crate.releaseMaxSpeed("example_addon:limiter");
                    helper.assertTrue(crate.speedLimit().metresPerSecond() > 5.0, "released: " + crate.speedLimit());
                })
                .thenSucceed();
    }
    // --8<-- [end:speed]

    // --8<-- [start:sections]
    /** The definition passed this mod's validator, and its slots are read back: 9 on the crate, 3 on its lid. */
    @GameTest(template = AxionGameTests.DALLE)
    public static void slotsAreRead(GameTestHelper helper) {
        AxionGameTests.assertLoaded(helper, "example_addon:slotted_crate");
        int slots = ExampleSections.slots("example_addon:slotted_crate");
        helper.assertTrue(slots == 12, "9 on the crate, 3 on its lid: " + slots);
        helper.succeed();
    }
    // --8<-- [end:sections]

    // --8<-- [start:garage-test]
    /** This mod's vehicles are offered by its own tab; a crate has no item. */
    @GameTest(template = AxionGameTests.DALLE)
    public static void buggiesAreInTheGarage(GameTestHelper helper) {
        AxionGameTests.assertLoaded(helper, "example_addon:diesel_buggy");
        List<String> garage = ExampleGarage.vehicles().stream()
                .map(stack -> stack.getHoverName().getContents().toString())
                .toList();
        helper.assertTrue(garage.size() == 3, "the three buggies of this mod: " + garage);
        helper.assertTrue(AxionApi.get().vehicleItem("example_addon:crate").isEmpty(), "a crate is not a vehicle");
        helper.succeed();
    }
    // --8<-- [end:garage-test]

    // --8<-- [start:describe]
    /** The diesel buggy of this mod is described without opening its file: kind, driver seat, variable, model. */
    @GameTest(template = AxionGameTests.DALLE, timeoutTicks = 100)
    public static void buggyDescribesItself(GameTestHelper helper) {
        AxionGameTests.assertLoaded(helper, "example_addon:diesel_buggy");
        helper.assertTrue(ExampleCatalogue.driverSeat("example_addon:diesel_buggy").equals(Optional.of("driver")),
                "the driver seat of the diesel buggy");
        helper.assertTrue(ExampleCatalogue.driverSeat("example_addon:nothing").isEmpty(), "an unknown definition");
        helper.succeedWhen(() -> {
            DefinitionDescription buggy = AxionApi.get().content().describe("example_addon:diesel_buggy").orElseThrow();
            helper.assertTrue(buggy.kind().equals("vehicle") && buggy.wheels().size() == 4
                    && buggy.variables().stream().anyMatch(variable -> variable.name().equals("power"))
                    && buggy.assetPresence() == DefinitionDescription.AssetPresence.LOADED, buggy.toString());
        });
    }
    // --8<-- [end:describe]

    // --8<-- [start:health]
    /** On a server that simulates, AXION is not disabled, a physics step is measured, and this mod caused no error. */
    @GameTest(template = AxionGameTests.DALLE, timeoutTicks = 100)
    public static void engineHealthIsReadable(GameTestHelper helper) {
        AxionGameTests.spawn(helper, "example_addon:crate", new Vec3(4.5, AxionGameTests.DESSUS_DALLE + 2, 4.5));
        helper.runAfterDelay(20, () -> {
            helper.assertTrue(!ExampleHealth.summary().startsWith("AXION is DISABLED"), ExampleHealth.summary());
            helper.assertTrue(ExampleHealth.meanStepNanos().orElse(0) > 0, "a physics step was measured");
            helper.assertTrue(ExampleHealth.ourErrors().isEmpty(), ExampleHealth.ourErrors().toString());
            helper.succeed();
        });
    }
    // --8<-- [end:health]

    // --8<-- [start:quality_test]
    /** On the server thread the quality is the simulation's alone: no subsystem, no render step, a named tier. */
    @GameTest(template = AxionGameTests.DALLE)
    public static void qualityIsReadableOnTheServer(GameTestHelper helper) {
        QualityProfile quality = AxionApi.get().quality();
        helper.assertTrue(quality.subsystems().isEmpty() && quality.render().isEmpty(), quality.toString());
        boolean nominal = quality.simulation().level() == 0;
        helper.assertTrue(quality.simulation().tier().equals("NORMAL") == nominal
                && quality.simulation().cause().isEmpty() == nominal, quality.toString());
        helper.assertTrue(ExampleQuality.particlesPerPuff() == (nominal ? 8 : 4), quality.toString());
        helper.succeed();
    }
    // --8<-- [end:quality_test]

    /** A level is held on the player's own screen: on the server thread there is nothing to force. */
    @GameTest(template = AxionGameTests.DALLE)
    public static void qualityIsNotForcedOnTheServer(GameTestHelper helper) {
        try {
            ExampleQuality.holdForCinematic();
            helper.fail("the server thread forced a rendering quality");
        } catch (IllegalStateException expected) {
            helper.succeed();
        }
    }

    // --8<-- [start:plate]
    /** A plate is kept on the assembly; one too long to travel to the clients is refused, and the old one stays. */
    @GameTest(template = AxionGameTests.DALLE)
    public static void plateIsKeptAndBounded(GameTestHelper helper) {
        Assembly crate = AxionGameTests.spawn(helper, "example_addon:crate",
                new Vec3(4.5, AxionGameTests.DESSUS_DALLE + 1, 4.5));
        helper.assertTrue(ExamplePlates.write(crate, "AX-190"), "a short plate is written");
        helper.assertTrue(!ExamplePlates.write(crate, "A".repeat(5000)), "5000 bytes do not travel");
        helper.assertTrue(ExamplePlates.read(crate).equals(java.util.Optional.of("AX-190")), "the plate stays");
        helper.succeed();
    }
    // --8<-- [end:plate]

    // --8<-- [start:upgrade]
    /** The stage 1 kit lightens the crate; another mod cannot take it out of its range; the kit comes off. */
    @GameTest(template = AxionGameTests.DALLE, timeoutTicks = 100)
    public static void stageOneKitFitsAndComesOff(GameTestHelper helper) {
        AxionGameTests.assertLoaded(helper, "example_addon:upgradable_crate");
        Assembly crate = AxionGameTests.spawn(helper, "example_addon:upgradable_crate",
                new Vec3(4.5, AxionGameTests.DESSUS_DALLE + 1, 4.5));
        Parameters parameters = crate.parameters();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(parameters.has(Parameters.MASS), "not compiled yet"))
                .thenExecute(() -> {
                    ExampleUpgrades.fitStageOne(crate);
                    helper.assertTrue(parameters.value(Parameters.MASS) == 150.0, "200 kg, 25 % lighter");
                    try {
                        // (200 - 100) x 0.75 = 75 kg: below the 100 kg the definition allows.
                        parameters.modify(new Modifier("other_mod:hollow", Parameters.MASS,
                                Modifier.Operation.ADD, -100));
                        helper.fail("75 kg is out of the definition's range");
                    } catch (IllegalArgumentException refused) {
                        helper.assertTrue(parameters.value(Parameters.MASS) == 150.0, "refused, never clamped");
                    }
                    ExampleUpgrades.removeStageOne(crate);
                    helper.assertTrue(parameters.value(Parameters.MASS) == 200.0, "back to the definition's mass");
                })
                .thenSucceed();
    }
    // --8<-- [end:upgrade]

    // --8<-- [start:ballast]
    /** A variable of the sheet tunes the mass: each ballast step adds 40 kg, and the kit composes with it. */
    @GameTest(template = AxionGameTests.DALLE, timeoutTicks = 100)
    public static void ballastTunesTheMass(GameTestHelper helper) {
        Assembly crate = AxionGameTests.spawn(helper, "example_addon:upgradable_crate",
                new Vec3(4.5, AxionGameTests.DESSUS_DALLE + 1, 4.5));
        Parameters parameters = crate.parameters();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(parameters.has(Parameters.MASS), "not compiled yet"))
                .thenExecute(() -> {
                    crate.variables().set("ballast", 2);
                    helper.assertTrue(parameters.value(Parameters.MASS) == 280.0, "200 kg + 2 x 40 kg");
                    ExampleUpgrades.fitStageOne(crate);
                    helper.assertTrue(parameters.value(Parameters.MASS) == 210.0, "(200 + 80) x 0.75");
                    ExampleUpgrades.removeStageOne(crate);
                    crate.variables().set("ballast", 0);
                    helper.assertTrue(parameters.value(Parameters.MASS) == 200.0, "back to the sheet's mass");
                })
                .thenSucceed();
    }
    // --8<-- [end:ballast]

    // --8<-- [start:limiter]
    /**
     * The speed limiter on AXION's example buggy (loaded when {@code content.examples} is on, as on AXION's test
     * server), driven at a third throttle by this test: past the top speed, the engine is cut. Flat out, its rear wheels
     * would spin, and once the engine is cut they would keep pushing it until they meet the ground's speed: a limiter
     * cuts the engine, not the wheels' momentum.
     */
    @GameTest(template = AxionGameTests.DALLE, timeoutTicks = 200)
    public static void speedLimiterCapsTheBuggy(GameTestHelper helper) {
        AxionGameTests.assertLoaded(helper, "axion:example/buggy");
        // Its four wheels on the slab, room ahead (its front is -Z).
        Assembly buggy = AxionGameTests.spawn(helper, "axion:example/buggy",
                new Vec3(4.5, AxionGameTests.DESSUS_DALLE, 6.0));
        double[] fastest = {0};
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(buggy.parameters().has(Parameters.ENGINE_TORQUE), "not compiled yet");
                    // Its state is read below: the vehicle view answers once its definition is compiled, a moment
                    // after its parameters on a slow machine.
                    try {
                        buggy.vehicle().orElseThrow().state();
                    } catch (IllegalStateException notYet) {
                        helper.fail("its vehicle state is not ready yet: " + notYet.getMessage());
                    }
                })
                .thenExecute(() -> {
                    helper.assertTrue(!buggy.parameters().has(ExampleSpeedLimiter.MAX_SPEED), "no limiter, no top speed");
                    VehicleControl vehicle = buggy.vehicle().orElseThrow();
                    vehicle.attach(ExampleSpeedLimiter.CONTROLLER);
                    // Its parameter now exists on this buggy: 15 m/s, tuned down to 1 m/s, its lowest, so that the
                    // slab is enough.
                    buggy.parameters().modify(new Modifier(ExampleAddon.MOD_ID + ":slow_zone",
                            ExampleSpeedLimiter.MAX_SPEED, Modifier.Operation.ADD, -14));
                    // The ignition is a variable of the buggy (it has a starter): switched on, the engine starts.
                    buggy.variables().set("contact", 1);
                    // A third throttle in first gear (the buggy's gearbox is manual), below the point where its rear
                    // wheels spin, the parking brake released.
                    vehicle.drive(new DriverInput(0.3, 0, 0, 0, 0, 1));
                })
                .thenExecuteFor(100, () -> fastest[0] = Math.max(fastest[0],
                        buggy.vehicle().orElseThrow().state().speed()))
                .thenExecute(() -> {
                    var state = buggy.vehicle().orElseThrow().state();
                    helper.assertTrue(fastest[0] > 0.8, "it drives: " + fastest[0] + " m/s, " + state.rpm() + " rpm,"
                            + " gear " + state.gear() + ", " + state.input() + ", grounded "
                            + state.wheels().stream().filter(wheel -> wheel.grounded()).count());
                    // Without the limiter, it passes 3 m/s in these five seconds (the starter takes the first 0.8).
                    helper.assertTrue(fastest[0] < 1.0 + 0.75, "capped near 1 m/s: " + fastest[0] + " m/s");
                    buggy.vehicle().orElseThrow().drive(new DriverInput(0, 0, 0, 0, 1, 0)); // Handbrake on.
                })
                .thenSucceed();
    }
    // --8<-- [end:limiter]

    // --8<-- [start:electric]
    /** The electric buggy: switched on, it drives on its battery, and its motor reports the power it draws. */
    @GameTest(template = AxionGameTests.DALLE, timeoutTicks = 200)
    public static void electricBuggyDrivesOnItsBattery(GameTestHelper helper) {
        Assembly buggy = AxionGameTests.spawn(helper, "example_addon:electric_buggy",
                new Vec3(4.5, AxionGameTests.DESSUS_DALLE, 6.0));
        helper.startSequence()
                .thenWaitUntil(() -> ready(helper, buggy, Parameters.motorTorque("rear")))
                .thenExecute(() -> {
                    buggy.variables().set("power", 1);
                    buggy.vehicle().orElseThrow().drive(new DriverInput(0.4, 0, 0, 0, 0, 1));
                })
                .thenWaitUntil(() -> {
                    EnergyStore battery = buggy.energy().store("battery_pack").orElseThrow();
                    double speed = buggy.vehicle().orElseThrow().state().speed();
                    helper.assertTrue(speed > 0.5 && battery.amount() < battery.capacity()
                            && buggy.source("motor.rear.power") > 0, "driving: " + speed + " m/s, "
                            + battery.amount() + " kWh, " + buggy.source("motor.rear.power") + " kW");
                })
                .thenExecute(() -> buggy.vehicle().orElseThrow().drive(new DriverInput(0, 0, 0, 0, 1, 1)))
                .thenSucceed();
    }
    // --8<-- [end:electric]

    // --8<-- [start:hide]
    /**
     * A node stays hidden while one cause holds it, and each cause is taken back alone: the mod's own (named after the
     * mod, read from the call stack) and one it names, say for a repair stand that takes a part off.
     */
    @GameTest(template = AxionGameTests.DALLE, timeoutTicks = 200)
    public static void aPartStaysHiddenWhileACauseHolds(GameTestHelper helper) {
        Assembly buggy = AxionGameTests.spawn(helper, "axion:example/buggy",
                new Vec3(4.5, AxionGameTests.DESSUS_DALLE, 6.0));
        String stand = ExampleAddon.MOD_ID + ":repair_stand";
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(!buggy.nodes().names().isEmpty(), "not compiled yet"))
                .thenExecute(() -> {
                    String part = buggy.nodes().names().get(0);
                    buggy.nodes().hide(part);
                    buggy.nodes().hide(part, stand);
                    helper.assertTrue(buggy.nodes().hiddenBy(part)
                            .equals(java.util.List.of(ExampleAddon.MOD_ID + ":api", stand)),
                            "hidden by " + buggy.nodes().hiddenBy(part));
                    buggy.nodes().show(part);
                    helper.assertTrue(buggy.nodes().isHidden(part), "the stand still holds it");
                    buggy.nodes().show(part, stand);
                    helper.assertTrue(!buggy.nodes().isHidden(part), "shown again");
                })
                .thenSucceed();
    }
    // --8<-- [end:hide]

    /** The commands name this mod: who changed a node last, and what its rays took of the ray budget. */
    @GameTest(template = AxionGameTests.DALLE, timeoutTicks = 200)
    public static void theCommandsNameThisMod(GameTestHelper helper) {
        Assembly buggy = AxionGameTests.spawn(helper, "axion:example/buggy",
                new Vec3(4.5, AxionGameTests.DESSUS_DALLE, 6.0));
        helper.startSequence()
                // The ray tests the shapes the physics holds: wait until it finds the buggy.
                .thenWaitUntil(() -> {
                    helper.assertTrue(!buggy.nodes().names().isEmpty(), "not compiled yet");
                    Vec3 centre = buggy.entity().getBoundingBox().getCenter();
                    var hit = AxionApi.get().physics()
                            .raycast(helper.getLevel(), centre.add(0, 6, 0), centre.add(0, -6, 0), null);
                    helper.assertTrue(hit.isPresent() && hit.get().assembly().id().equals(buggy.id()), "no hit yet");
                })
                .thenExecute(() -> {
                    String part = buggy.nodes().names().get(0);
                    buggy.nodes().setEmissive(part, 2.0);
                    Vec3 above = buggy.entity().getBoundingBox().getCenter().add(0, 6, 0);
                    String nodes = String.join("\n", command(helper, "axion nodes " + buggy.id()));
                    helper.assertTrue(nodes.contains("— dernier geste : " + ExampleAddon.MOD_ID), nodes);
                    String ray = String.join("\n",
                            command(helper, "axion raycast " + coordinates(above) + " "
                                    + coordinates(above.add(0, -12, 0))));
                    helper.assertTrue(ray.contains("touche axion:example/buggy " + buggy.id()), ray);
                    helper.assertTrue(ray.contains("    " + ExampleAddon.MOD_ID + " : "), ray);
                })
                .thenSucceed();
    }

    private static String coordinates(Vec3 at) {
        return String.format(java.util.Locale.ROOT, "%.4f %.4f %.4f", at.x, at.y, at.z);
    }

    private static java.util.List<String> command(GameTestHelper helper, String line) {
        java.util.List<String> output = new java.util.ArrayList<>();
        net.minecraft.commands.CommandSource collector = new net.minecraft.commands.CommandSource() {
            @Override
            public void sendSystemMessage(net.minecraft.network.chat.Component message) {
                output.add(message.getString());
            }

            @Override
            public boolean acceptsSuccess() {
                return true;
            }

            @Override
            public boolean acceptsFailure() {
                return true;
            }

            @Override
            public boolean shouldInformAdmins() {
                return false;
            }
        };
        var server = helper.getLevel().getServer();
        server.getCommands().performPrefixedCommand(server.createCommandSourceStack().withSource(collector), line);
        return output;
    }

    // --8<-- [start:source_test]
    /** The mod's source, read like any source of the engine: half the mass times the speed squared, in kJ. */
    @GameTest(template = AxionGameTests.DALLE, timeoutTicks = 200)
    public static void kineticEnergySourceIsRead(GameTestHelper helper) {
        Assembly buggy = AxionGameTests.spawn(helper, "example_addon:electric_buggy",
                new Vec3(4.5, AxionGameTests.DESSUS_DALLE, 6.0));
        helper.startSequence()
                .thenWaitUntil(() -> ready(helper, buggy, Parameters.motorTorque("rear")))
                .thenExecute(() -> {
                    buggy.variables().set("power", 1);
                    buggy.vehicle().orElseThrow().drive(new DriverInput(0.4, 0, 0, 0, 0, 1));
                })
                .thenWaitUntil(() -> {
                    double speed = buggy.source("vehicle.forward_speed");
                    double expected = 0.5 * buggy.parameters().value(Parameters.MASS) * speed * speed / 1000.0;
                    double energy = buggy.source(ExampleSources.KINETIC_ENERGY);
                    helper.assertTrue(Math.abs(speed) > 0.5 && Math.abs(energy - expected) < 1e-6,
                            "speed " + speed + " m/s: " + energy + " kJ, expected " + expected);
                })
                .thenExecute(() -> buggy.vehicle().orElseThrow().drive(new DriverInput(0, 0, 0, 0, 1, 1)))
                .thenSucceed();
    }
    // --8<-- [end:source_test]

    // --8<-- [start:diesel]
    /** The diesel buggy: its tank takes diesel only, and its engine starts with the ignition and burns it. */
    @GameTest(template = AxionGameTests.DALLE, timeoutTicks = 200)
    public static void dieselBuggyBurnsDiesel(GameTestHelper helper) {
        Assembly buggy = AxionGameTests.spawn(helper, "example_addon:diesel_buggy",
                new Vec3(4.5, AxionGameTests.DESSUS_DALLE, 6.0));
        helper.startSequence()
                .thenWaitUntil(() -> ready(helper, buggy, Parameters.ENGINE_TORQUE))
                .thenExecute(() -> {
                    EnergyStore tank = buggy.energy().store("tank").orElseThrow();
                    tank.set(10);
                    helper.assertTrue(tank.fill(new ResourceLocation("axion", "petrol"), 5) == 0,
                            "petrol does not go into a diesel tank");
                    helper.assertTrue(tank.fill(new ResourceLocation("axion", "diesel"), 5) == 5, "diesel does");
                    buggy.variables().set("power", 1);
                    buggy.vehicle().orElseThrow().drive(new DriverInput(0.3, 0, 0, 0, 0, 1));
                })
                .thenWaitUntil(() -> {
                    double tank = buggy.energy().store("tank").orElseThrow().amount();
                    helper.assertTrue(buggy.source("engine.running") == 1 && tank < 15,
                            "running and burning: " + tank + " l");
                })
                .thenExecute(() -> buggy.vehicle().orElseThrow().drive(new DriverInput(0, 0, 0, 0, 1, 0)))
                .thenSucceed();
    }
    // --8<-- [end:diesel]

    // --8<-- [start:hybrid]
    /** The hybrid buggy: with a low battery, its range extender burns petrol and charges it, wheels at rest. */
    @GameTest(template = AxionGameTests.DALLE, timeoutTicks = 200)
    public static void hybridBuggyChargesItsBattery(GameTestHelper helper) {
        Assembly buggy = AxionGameTests.spawn(helper, "example_addon:hybrid_buggy",
                new Vec3(4.5, AxionGameTests.DESSUS_DALLE, 6.0));
        helper.startSequence()
                .thenWaitUntil(() -> ready(helper, buggy, Parameters.motorTorque("rear")))
                .thenExecute(() -> {
                    buggy.energy().store("battery_pack").orElseThrow().set(0.2);
                    // A tap on the brake wakes it; the range extender then keeps it awake while charging.
                    buggy.vehicle().orElseThrow().drive(new DriverInput(0, 1, 0, 0, 0, 1));
                })
                .thenIdle(2)
                .thenExecute(() -> buggy.vehicle().orElseThrow().drive(DriverInput.NONE))
                .thenWaitUntil(() -> {
                    double battery = buggy.energy().store("battery_pack").orElseThrow().amount();
                    double tank = buggy.energy().store("tank").orElseThrow().amount();
                    helper.assertTrue(buggy.source("engine.running") == 1 && battery > 0.205 && tank < 20,
                            "charging: " + battery + " kWh, " + tank + " l");
                })
                .thenSucceed();
    }
    // --8<-- [end:hybrid]

    // --8<-- [start:aim_test]
    /** A player looking down at the diesel buggy aims at it, and its tow hitch is on it. */
    @GameTest(template = AxionGameTests.DALLE, timeoutTicks = 200)
    public static void playerAimsAtTheBuggy(GameTestHelper helper) {
        Assembly buggy = AxionGameTests.spawn(helper, "example_addon:diesel_buggy",
                new Vec3(4.5, AxionGameTests.DESSUS_DALLE, 6.0));
        Player player = helper.makeMockPlayer();
        helper.startSequence()
                .thenWaitUntil(() -> ready(helper, buggy, Parameters.ENGINE_TORQUE))
                .thenIdle(20) // It settles on its wheels.
                .thenWaitUntil(() -> {
                    AABB box = buggy.entity().getBoundingBox();
                    player.moveTo(box.getCenter().x, box.maxY, box.getCenter().z, 0f, 90f); // Looking straight down.
                    RayHit hit = ExampleAim.aimedAt(player, 6.0).orElse(null);
                    helper.assertTrue(hit != null && hit.assembly().id().equals(buggy.id()) && hit.node().isPresent(),
                            "aimed at: " + hit);
                    Vector3d hitch = ExampleAim.hitch(buggy).orElseThrow();
                    helper.assertTrue(box.inflate(1.0).contains(hitch.x, hitch.y, hitch.z), "the hitch: " + hitch);
                })
                .thenSucceed();
    }
    // --8<-- [end:aim_test]

    /** Waits until the definition is compiled: a parameter exists and the vehicle view answers. */
    private static void ready(GameTestHelper helper, Assembly vehicle, String parameter) {
        helper.assertTrue(vehicle.parameters().has(parameter), "not compiled yet");
        try {
            vehicle.vehicle().orElseThrow().state();
        } catch (IllegalStateException notYet) {
            helper.fail("its vehicle state is not ready yet: " + notYet.getMessage());
        }
    }

    // --8<-- [start:tachometer]
    /**
     * The tachometer drawn on a canvas that records what it is asked: at 3500 rpm, the needle points straight up and the
     * engine speed is written. A dashboard widget needs no screen to be tested.
     */
    @GameTest(template = AxionGameTests.DALLE)
    public static void tachometerDrawsTheEngine(GameTestHelper helper) {
        java.util.List<String> drawn = new java.util.ArrayList<>();
        dev.axion.api.hud.DashboardCanvas canvas = new dev.axion.api.hud.DashboardCanvas() {
            @Override public int width() { return 72; }
            @Override public int height() { return 56; }
            @Override public void fill(int x, int y, int w, int h, int argb) { drawn.add("fill"); }
            @Override public void line(double x1, double y1, double x2, double y2, int argb) {
                if (argb == 0xFFFFB000) {
                    drawn.add(String.format(java.util.Locale.ROOT, "needle %.1f %.1f", x2 - x1, y2 - y1));
                }
            }
            @Override public void text(String text, int x, int y, int argb) { drawn.add("text " + text); }
            @Override public void translated(String key, int x, int y, int argb, Object... arguments) { }
            @Override public int textWidth(String text) { return 6 * text.length(); }
            @Override public int lineHeight() { return 9; }
            @Override public void texture(String location, int x, int y, int w, int h) { }
        };
        dev.axion.api.vehicle.VehicleView engine = new dev.axion.api.vehicle.VehicleView() {
            @Override public double speed() { return 12; }
            @Override public double rpm() { return 3500; }
            @Override public int gear() { return 2; }
            @Override public DriverInput input() { return DriverInput.NONE; }
            @Override public java.util.List<dev.axion.api.vehicle.WheelView> wheels() { return java.util.List.of(); }
            @Override public double variable(String name) { return 0; }
            @Override public double parameter(String name) { return 0; }
            @Override public boolean hasParameter(String name) { return false; }
        };
        ExampleTachometer.TACHOMETER.draw(canvas, engine);
        helper.assertTrue(drawn.contains("text 3500"), "the engine speed is written: " + drawn);
        String needle = drawn.stream().filter(line -> line.startsWith("needle")).findFirst().orElse("none");
        helper.assertTrue(needle.startsWith("needle 0.0 -"), "half the red line points straight up: " + needle);
        helper.succeed();
    }
    // --8<-- [end:tachometer]
}

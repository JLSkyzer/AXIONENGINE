package dev.axion.forge;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import dev.axion.AxionMod;
import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.ThrusterIngestListener;
import dev.axion.api.content.AxionContent;
import dev.axion.api.content.ContentProvider;
import dev.axion.api.content.DefinitionDocument;
import dev.axion.definition.Intakes;
import dev.axion.seat.SeatPlacement;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.InterModComms;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.InterModEnqueueEvent;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-214 D6 et D9, tranche 6 : la température d'un propulseur monte quand il pousse, et l'aspiration de son cône tire
 * les entités jusqu'à son entrée. La luge d'essai est la luge d'exemple au schéma 18, sa tuyère chaude et aspirante :
 * {@code axion:test/aspirateur}, enregistrée ici par l'API publique, comme un mod le fait.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class AspirationGameTests {

    /** Le dessus de la dalle des gabarits {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    /** Les avalements que l'écouteur a vus, depuis le début de la session. */
    private static final AtomicInteger AVALEMENTS = new AtomicInteger();

    /** Vrai : l'écouteur refuse d'avaler (un mod qui veut garder l'entité à l'entrée). */
    private static volatile boolean refuse;

    /** La luge d'exemple, au schéma 18, avec une température et une aspiration sur sa tuyère (ADR-214 D6, D9). */
    private static final String ASPIRATEUR = """
            {"schema":18,"asset":"axion:models/example/jet_sled.glb","kind":"vehicle","physics":{"mass":160.0,"center_of_mass":[0.0,0.25,0.1],"linear_damping":0.02,"angular_damping":1.5,"ccd":true,"collision_group":"assembly","collides_with":["world","assembly","entity_proxy","debris"]},"bodies":[{"name":"luge","root_node":"chassis"}],"parts":[{"name":"coque","root_node":"chassis","material":"axion:ice","health":400.0,"structural_capacity":30000.0,"mass":160.0,"flags":["structural"]}],"energy":{"stores":[{"name":"kerosene","capacity":20.0,"unit_mass":0.8}]},"aero":{"drag_coefficient":0.8,"frontal_area":0.6},"propulsion":{"thrusters":[{"name":"tuyere","node":"tuyere","drive":"direct","axis":[0,0,-1],"max_thrust":700.0,"reverse":0.5,"response":0.4,"store":"kerosene","consumption":[[0.0,0.0],[1.0,60.0]],"thermal":{"cooling":30,"airflow_cooling":0.02,"heat":[[0,0],[1,60]]},"intake":{"length":6,"half_angle":30,"pull":60,"radius":1.0,"exhaust_speed":25}},{"name":"lacet","node":"lacet","drive":"direct","axis":[-1,0,0],"max_thrust":120.0,"reverse":1.0,"response":0.2,"command":"vehicle.steer"}]},"seats":[{"name":"pilote","node":"siege","role":"driver","exit_offsets":[[1.0,0.0,0.0],[-1.0,0.0,0.0]],"controls":["throttle","brake","steer"]}],"interaction":[{"node":"chassis","action":"sit","seat":"pilote"}],"procedural":[{"node":"flamme","channel":"translation","axis":"z","source":"thruster.tuyere.ratio","scale":0.15},{"node":"flamme","channel":"emissive","source":"thruster.tuyere.ratio","map":[[0.0,0.0],[1.0,1.0]]},{"node":"flamme","channel":"visibility","source":"thruster.tuyere.ratio","map":[[0.0,0.0],[0.02,0.0],[0.03,1.0],[1.0,1.0]]}],"cameras":[{"name":"pilote","kind":"cockpit"},{"name":"dehors","kind":"follow","distance":6.0,"height":2.0}],"dashboard":{"default":true,"gauges":[{"name":"poussee","kind":"bar","source":"thruster.tuyere.ratio","min":0,"max":1,"label":"axion.example.jet_sled.poussee","anchor":"bottom_left"},{"name":"kerosene","kind":"bar","source":"energy.kerosene.ratio","min":0,"max":1,"label":"axion.example.jet_sled.kerosene","anchor":"bottom_right"}]}}""";

    private AspirationGameTests() {}

    /**
     * Envoie la definition et l'écouteur d'essai à AXION.
     *
     * @param event l'envoi des messages entre mods
     */
    @SubscribeEvent
    public static void enregistrer(InterModEnqueueEvent event) {
        InterModComms.sendTo(AxionContent.MOD_ID, AxionContent.REGISTER, () -> (ContentProvider) registrar -> {
            registrar.register("test/aspirateur", DefinitionDocument.of(map(JsonParser.parseString(ASPIRATEUR)
                    .getAsJsonObject())));
            registrar.registerThrusterIngestListener(new ThrusterIngestListener() {
                @Override
                public boolean ingesting(Assembly assembly, String thruster, Entity entity) {
                    AVALEMENTS.incrementAndGet();
                    return refuse;
                }
            });
        });
    }

    private static Map<String, Object> map(JsonObject object) {
        Map<String, Object> out = new LinkedHashMap<>();
        object.entrySet().forEach(entry -> out.put(entry.getKey(), value(entry.getValue())));
        return out;
    }

    private static Object value(JsonElement element) {
        if (element instanceof JsonObject object) {
            return map(object);
        }
        if (element instanceof JsonArray array) {
            java.util.ArrayList<Object> out = new java.util.ArrayList<>();
            array.forEach(item -> out.add(value(item)));
            return out;
        }
        if (element.isJsonNull()) {
            return null;
        }
        var primitive = element.getAsJsonPrimitive();
        if (primitive.isBoolean()) {
            return primitive.getAsBoolean();
        }
        if (primitive.isString()) {
            return primitive.getAsString();
        }
        double number = primitive.getAsDouble();
        return number == Math.rint(number) && Math.abs(number) < 1.0e15 ? (Object) (long) number : (Object) number;
    }

    /** Le node d'entrée de la tuyère, dans le monde, et l'axe du cône dans le monde. */
    private static Vec3[] entree(AxionEntity luge) {
        Intakes.Intake intake = luge.intakes().get(0);
        SeatPlacement.Pose pose = luge.nodePose(luge.assetNodeNames().indexOf(intake.node()));
        if (pose == null) {
            return null;
        }
        org.joml.Vector3d axe = new org.joml.Quaternionf(pose.rotation()[0], pose.rotation()[1], pose.rotation()[2],
                pose.rotation()[3]).transform(new org.joml.Vector3d(intake.axis()[0], intake.axis()[1],
                intake.axis()[2]));
        return new Vec3[] {new Vec3(pose.x(), pose.y(), pose.z()), new Vec3(axe.x, axe.y, axe.z)};
    }

    /**
     * ADR-214 D9 : un item devant la tuyère qui pousse est tiré jusqu'à son entrée, avalé — l'écouteur le voit — et
     * ressort derrière elle, à la vitesse du jet.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr214_unItemDevantLaTuyereEstAvaleEtRessortDerriere(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        refuse = false;
        AxionEntity luge = AssembliesDeTest.poser(helper, "axion:test/aspirateur",
                new Vec3(4.5, DESSUS_DALLE + 0.05, 12.5), new float[] {0f, 0f, 0f, 1f});
        Assembly api = AxionApi.get().assemblies().byEntity(luge).orElseThrow();
        int avant = AVALEMENTS.get();
        ItemEntity[] item = {null};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(luge.hasPhysicalBounds() && luge.seatingKnown()
                        && !luge.intakes().isEmpty() && entree(luge) != null, "la luge est simulée, son aspiration lue"))
                .thenIdle(10)
                .thenExecute(() -> {
                    Vec3[] entree = entree(luge);
                    Vec3 devant = entree[0].add(entree[1].scale(3.0));
                    item[0] = new ItemEntity(helper.getLevel(), devant.x, devant.y, devant.z,
                            new ItemStack(Items.COBBLESTONE));
                    item[0].setNoGravity(true);
                    item[0].setDeltaMovement(Vec3.ZERO);
                    helper.getLevel().addFreshEntity(item[0]);
                    api.vehicle().orElseThrow().drive(new dev.axion.api.vehicle.DriverInput(1, 0, 0, 0, 0, 0));
                })
                .thenWaitUntil(() -> {
                    Vec3[] entree = entree(luge);
                    helper.assertTrue(item[0].isAlive(), "l'item n'est pas détruit : CAP-94 viendra avec les dégâts");
                    helper.assertTrue(AVALEMENTS.get() > avant, "l'écouteur a vu l'avalement : " + AVALEMENTS.get());
                    double derriere = item[0].position().subtract(entree[0]).dot(entree[1]);
                    helper.assertTrue(derriere < -0.3, "l'item ressort derrière l'entrée : " + derriere + " bloc(s)");
                })
                .thenExecute(() -> item[0].discard())
                .thenSucceed();
    }

    /**
     * ADR-214 D9, Q6 : un être vivant que le cône amène à l'entrée y est retenu sans dommage — il suit la luge, qui
     * avance de plusieurs blocs pendant ce temps — et un écouteur qui refuse l'avalement le laisse là, tiré.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr214_unEtreVivantEstRetenuALEntreeSansDommage(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        refuse = false;
        AxionEntity luge = AssembliesDeTest.poser(helper, "axion:test/aspirateur",
                new Vec3(4.5, DESSUS_DALLE + 0.05, 12.5), new float[] {0f, 0f, 0f, 1f});
        Assembly api = AxionApi.get().assemblies().byEntity(luge).orElseThrow();
        net.minecraft.world.entity.LivingEntity[] cochon = {null};
        double[] depart = new double[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(luge.hasPhysicalBounds() && luge.seatingKnown()
                        && !luge.intakes().isEmpty() && entree(luge) != null, "la luge est simulée, son aspiration lue"))
                .thenIdle(10)
                .thenExecute(() -> {
                    Vec3[] entree = entree(luge);
                    Vec3 devant = entree[0].add(entree[1].scale(2.5));
                    // Un mannequin : un être vivant sans intelligence, que seule l'aspiration déplace (un cochon sans IA ne
                    // se déplace pas, et un cochon avec elle erre hors du cône).
                    cochon[0] = EntityType.ARMOR_STAND.create(helper.getLevel());
                    cochon[0].setPos(devant.x, devant.y - 0.4, devant.z);
                    cochon[0].setNoGravity(true);
                    helper.getLevel().addFreshEntity(cochon[0]);
                    depart[0] = luge.getZ();
                    api.vehicle().orElseThrow().drive(new dev.axion.api.vehicle.DriverInput(1, 0, 0, 0, 0, 0));
                })
                .thenWaitUntil(() -> {
                    Vec3[] entree = entree(luge);
                    if (helper.getTick() % 20 == 0) {
                        Vec3 v = luge.currentVelocity(false);
                        org.slf4j.LoggerFactory.getLogger("AXION aspiration").info(
                                "[retenu] t={} z={} v=({}, {}, {}) cochon={}", helper.getTick(), luge.getZ(), v.x, v.y, v.z,
                                cochon[0].position());
                    }
                    helper.assertTrue(depart[0] - luge.getZ() > 3.0, "la luge a avancé : " + (depart[0] - luge.getZ()));
                    helper.assertTrue(cochon[0].isAlive() && cochon[0].getHealth() == cochon[0].getMaxHealth(),
                            "sans dommage : " + cochon[0].getHealth());
                    double loin = cochon[0].getBoundingBox().getCenter().distanceTo(entree[0]);
                    helper.assertTrue(loin < 3.0, "retenu près de l'entrée : à " + loin + " bloc(s)");
                })
                .thenExecute(() -> cochon[0].discard())
                .thenSucceed();
    }

    /**
     * ADR-214 D6 : la tuyère chauffe quand elle pousse — la température qu'elle rapporte dépasse celle de l'air — et
     * celle que garde la sauvegarde est la même, sous le nom du propulseur.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 600)
    public static void adr214_laTuyereChauffeEtSaTemperatureEstGardee(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity luge = AssembliesDeTest.poser(helper, "axion:test/aspirateur",
                new Vec3(4.5, DESSUS_DALLE + 0.05, 12.5), new float[] {0f, 0f, 0f, 1f});
        Assembly api = AxionApi.get().assemblies().byEntity(luge).orElseThrow();
        double[] froid = new double[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(luge.hasPhysicalBounds() && luge.seatingKnown()
                        && !luge.thermalReports().isEmpty(), "la luge est simulée, sa température rapportée"))
                .thenIdle(20)
                .thenExecute(() -> {
                    froid[0] = api.source("thruster.tuyere.temperature");
                    helper.assertTrue(froid[0] > 200.0 && froid[0] < 400.0, "au repos, à la température de l'air : " + froid[0]);
                    api.vehicle().orElseThrow().drive(new dev.axion.api.vehicle.DriverInput(1, 0, 0, 0, 0, 0));
                })
                .thenWaitUntil(() -> {
                    double chaud = api.source("thruster.tuyere.temperature");
                    helper.assertTrue(chaud > froid[0] + 8.0, "elle chauffe en poussant : " + froid[0] + " K -> " + chaud + " K");
                    Double gardee = luge.temperaturesToSave().get("thruster.tuyere");
                    float rapportee = luge.thermalReports().stream().filter(report -> report != null && report.index() == 1)
                            .findFirst().orElseThrow().temperature();
                    helper.assertTrue(gardee != null && Math.abs(gardee - rapportee) < 1.0e-3,
                            "la sauvegarde garde celle du propulseur : " + gardee + " pour " + rapportee);
                })
                .thenSucceed();
    }

    /** {@return les propulseurs de la luge d'essai, pour les journaux} */
    static List<String> noms(AxionEntity luge) {
        return luge.thrusterNames();
    }
}

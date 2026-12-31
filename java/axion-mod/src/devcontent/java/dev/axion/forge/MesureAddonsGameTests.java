package dev.axion.forge;

import dev.axion.api.assembly.ContactListener;
import dev.axion.api.content.ChannelOutput;
import dev.axion.content.ContentRegistry.ListenerEntry;
import dev.axion.definition.VehicleExtensions;
import dev.axion.physics.PhysicsEvent;
import dev.axion.physics.PhysicsEventCodes;
import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.fml.ModList;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le coût, pour le thread du serveur, de ce qu'un mod ajoute : un écouteur de chocs, une source procédurale et un canal
 * (ADR-190, axe Coût), écrit au journal ({@code MESURE ADDON}). Il vérifie que chaque chemin mesuré a bien eu lieu ; il
 * ne juge aucune durée.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class MesureAddonsGameTests {

    private static final Logger LOGGER = LoggerFactory.getLogger(MesureAddonsGameTests.class);
    private static final double DESSUS_DALLE = 2.0;
    private static final int APPELS = 4000;

    private MesureAddonsGameTests() {}

    @GameTest(template = "test/plancher_16", timeoutTicks = 400)
    public static void adr190_LeCoutDUnAjoutDeModSeMesure(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity premiere = AssembliesDeTest.poser(helper, "axion:test/maillon",
                new Vec3(5.0, DESSUS_DALLE + 0.05, 5.0), new float[] {0f, 0f, 0f, 1f});
        AxionEntity seconde = AssembliesDeTest.poser(helper, "axion:test/maillon",
                new Vec3(10.0, DESSUS_DALLE + 0.05, 5.0), new float[] {0f, 0f, 0f, 1f});
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(premiere.hasPhysicalBounds() && seconde.hasPhysicalBounds(),
                        "simulées"))
                .thenIdle(40)
                .thenExecute(() -> {
                    AssemblyRuntime assemblies = assemblies();
                    PhysicsEvent choc = new PhysicsEvent(PhysicsEventCodes.Kind.CONTACT_IMPULSE,
                            AssemblyRuntime.handleIndexOf(premiere), AssemblyRuntime.GENERATION,
                            AssemblyRuntime.handleIndexOf(seconde), AssemblyRuntime.GENERATION, 0, 0,
                            new double[] {0.0, 0.0, 0.0}, new float[] {0f, 1f, 0f}, 100f, 0f, 1f, 1f, 0, 0, 0);
                    List<PhysicsEvent> chocs = List.of(choc);
                    int[] dits = new int[1];
                    ContactListener tout = new ContactListener() {
                        @Override
                        public void contact(dev.axion.api.assembly.Assembly assembly,
                                dev.axion.api.assembly.Contact contact) {
                            dits[0]++;
                        }
                    };
                    ContactListener sourd = new ContactListener() {
                        @Override
                        public double minimumImpulse() {
                            return 1.0e12;
                        }

                        @Override
                        public void contact(dev.axion.api.assembly.Assembly assembly,
                                dev.axion.api.assembly.Contact contact) {
                            dits[0]++;
                        }
                    };
                    // La mesure compare zéro, un et dix écouteurs : elle remplace la liste entière, et la rend dans le même tick, sans
                    // qu'un essai voisin puisse s'intercaler. Partout ailleurs, EcouteursDeTest.
                    var avant = ContentListeners.contactListeners();
                    var seul = List.of(new ListenerEntry<ContactListener>("essai", tout));
                    var muet = List.of(new ListenerEntry<ContactListener>("essai", sourd));
                    var dix = new ArrayList<ListenerEntry<ContactListener>>();
                    for (int i = 0; i < 10; i++) {
                        dix.add(new ListenerEntry<>("essai", tout));
                    }
                    var canal = new VehicleExtensions.ChannelEntry("essai:canal", "essai", sortie -> dits[0]++);
                    var sortie = new ChannelOutput(premiere.getUUID(), premiere.getId(), "axion:test/maillon",
                            "essai:canal", "node", 1.0, 0.0, 0.0, 0.0, 0f, 0f, 0f, 1f);
                    try {
                        // La première passe chauffe, la seconde se lit.
                        for (String passe : new String[] {"chauffe", "mesure"}) {
                            ContentListeners.publishContacts(List.of());
                            mesurer(passe + " : un choc entre deux assemblies, aucun écouteur", () ->
                                    AssemblyEvents.contacts(assemblies, chocs));
                            ContentListeners.publishContacts(muet);
                            dits[0] = 0;
                            mesurer(passe + " : un choc, un écouteur sous son impulsion minimale", () ->
                                    AssemblyEvents.contacts(assemblies, chocs));
                            helper.assertTrue(dits[0] == 0, "sourd : " + dits[0]);
                            ContentListeners.publishContacts(seul);
                            dits[0] = 0;
                            mesurer(passe + " : un choc, un écouteur vide, appelé des deux côtés", () ->
                                    AssemblyEvents.contacts(assemblies, chocs));
                            helper.assertTrue(dits[0] == 2 * APPELS, "appelé : " + dits[0]);
                            ContentListeners.publishContacts(dix);
                            dits[0] = 0;
                            mesurer(passe + " : un choc, dix écouteurs vides", () ->
                                    AssemblyEvents.contacts(assemblies, chocs));
                            helper.assertTrue(dits[0] == 20 * APPELS, "appelés : " + dits[0]);

                            source(helper, premiere, passe, "kinetic de l'addon témoin", "example_addon:kinetic_energy");
                            source(helper, premiere, passe, "vehicle.speed, du moteur", "vehicle.speed");

                            dits[0] = 0;
                            mesurer(passe + " : remettre une valeur à un canal vide", () ->
                                    dev.axion.render.AddonSinks.send(canal, sortie));
                            helper.assertTrue(dits[0] == APPELS, "remis : " + dits[0]);
                        }
                    } finally {
                        ContentListeners.publishContacts(avant);
                    }
                })
                .thenSucceed();
    }

    /** Une source lue : la trame construite à la première lecture d'une assembly, puis relue. */
    private static void source(GameTestHelper helper, AxionEntity assembly, String passe, String quoi, String nom) {
        double[] vu = new double[1];
        mesurer(passe + " : source " + quoi + ", trame à construire", () ->
                vu[0] = assembly.sources().applyAsDouble(nom));
        var lue = assembly.sources();
        mesurer(passe + " : source " + quoi + ", trame déjà construite", () -> vu[0] = lue.applyAsDouble(nom));
        helper.assertTrue(Double.isFinite(vu[0]), nom + " : " + vu[0]);
    }

    /** Le runtime des assemblies du mod : un champ privé, lu ici pour la seule mesure. */
    private static AssemblyRuntime assemblies() {
        try {
            Object mod = ModList.get().getModObjectById("axion").orElseThrow();
            Field champ = mod.getClass().getDeclaredField("assemblyRuntime");
            champ.setAccessible(true);
            return (AssemblyRuntime) champ.get(mod);
        } catch (ReflectiveOperationException echec) {
            throw new IllegalStateException("runtime des assemblies introuvable", echec);
        }
    }

    private static void mesurer(String nom, Runnable appel) {
        long[] temps = new long[APPELS];
        for (int i = 0; i < APPELS; i++) {
            long debut = System.nanoTime();
            appel.run();
            temps[i] = System.nanoTime() - debut;
        }
        Arrays.sort(temps);
        LOGGER.info("MESURE ADDON {} — {} appels : médiane {} ns, p95 {} ns, p99 {} ns, le plus long {} ns", nom,
                APPELS, temps[APPELS / 2], temps[APPELS * 95 / 100], temps[APPELS * 99 / 100], temps[APPELS - 1]);
    }
}

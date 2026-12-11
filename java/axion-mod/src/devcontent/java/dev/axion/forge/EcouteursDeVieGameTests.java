package dev.axion.forge;

import com.mojang.authlib.GameProfile;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.AssemblyListener;
import dev.axion.api.assembly.Contact;
import dev.axion.api.assembly.ContactListener;
import dev.axion.api.assembly.DriverInputListener;
import dev.axion.content.ContentRegistry.ListenerEntry;
import dev.axion.seat.VehicleInput;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-187 (CAP-11) : les mods apprennent qu'une assembly apparaît ou disparaît, qu'elle en heurte une autre ou le monde,
 * et ce que son conducteur commande — chaque écouteur isolé comme les autres (R-1770).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class EcouteursDeVieGameTests {

    private static final String CAISSE = "axion:test/siege";

    /** Le dessus de la dalle du gabarit {@code plancher_16}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    private EcouteursDeVieGameTests() {}

    private static ServerPlayer figurant(GameTestHelper helper, String nom) {
        UUID uuid = UUID.nameUUIDFromBytes(("axion-ecouteurs:" + nom).getBytes(StandardCharsets.UTF_8));
        ServerPlayer joueur = FakePlayerFactory.get(helper.getLevel(), new GameProfile(uuid, nom));
        joueur.stopRiding();
        joueur.getPersistentData().remove(AxionEntity.REMEMBERED_SEAT);
        return joueur;
    }

    /** D1 : une assembly apparue est dite {@code CREATED}, détruite {@code DESTROYED} ; chaque raison de retrait a sa cause. */
    @GameTest(template = "test/plancher_16", timeoutTicks = 100)
    public static void adr187_UneAssemblyApparaitEtDisparaitAvecSaCause(GameTestHelper helper) {
        List<Object[]> vus = new ArrayList<>();
        AssemblyListener ecoute = new AssemblyListener() {
            @Override
            public void added(Assembly assembly, Cause cause) {
                vus.add(new Object[] {assembly.entity(), "ajoutée " + cause});
            }

            @Override
            public void removed(Assembly assembly, Cause cause) {
                vus.add(new Object[] {assembly.entity(), "retirée " + cause});
            }
        };
        List<ListenerEntry<AssemblyListener>> avant = ContentListeners.assemblyListeners();
        List<ListenerEntry<AssemblyListener>> avec = new ArrayList<>(avant);
        avec.add(new ListenerEntry<>("essai", ecoute));
        ContentListeners.publishAssembly(avec);
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity assembly;
        try {
            assembly = AssembliesDeTest.poser(helper, CAISSE, new Vec3(4.5, DESSUS_DALLE + 1.0, 4.5), DROIT);
        } catch (RuntimeException refus) {
            ContentListeners.publishAssembly(avant);
            throw refus;
        }
        helper.startSequence()
                .thenExecute(() -> {
                    try {
                        List<String> dits = diteDe(vus, assembly);
                        helper.assertTrue(dits.equals(List.of("ajoutée CREATED")), "à l'apparition : " + dits);
                        assembly.discard();
                    } catch (RuntimeException faute) {
                        ContentListeners.publishAssembly(avant);
                        throw faute;
                    }
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    try {
                        List<String> dits = diteDe(vus, assembly);
                        helper.assertTrue(dits.equals(List.of("ajoutée CREATED", "retirée DESTROYED")),
                                "à la destruction : " + dits);
                        helper.assertTrue(AssemblyEvents.removalCause(Entity.RemovalReason.KILLED)
                                == AssemblyListener.Cause.DESTROYED, "tuée");
                        helper.assertTrue(AssemblyEvents.removalCause(Entity.RemovalReason.UNLOADED_TO_CHUNK)
                                == AssemblyListener.Cause.UNLOADED, "son chunk se décharge");
                        helper.assertTrue(AssemblyEvents.removalCause(Entity.RemovalReason.UNLOADED_WITH_PLAYER)
                                == AssemblyListener.Cause.UNLOADED, "le joueur qui la gardait s'en va");
                        helper.assertTrue(AssemblyEvents.removalCause(Entity.RemovalReason.CHANGED_DIMENSION)
                                == AssemblyListener.Cause.LEFT_DIMENSION, "elle change de monde");
                    } finally {
                        ContentListeners.publishAssembly(avant);
                    }
                })
                .thenSucceed();
    }

    private static List<String> diteDe(List<Object[]> vus, Entity assembly) {
        List<String> dits = new ArrayList<>();
        for (Object[] vu : vus) {
            if (vu[0] == assembly) {
                dits.add((String) vu[1]);
            }
        }
        return dits;
    }

    /**
     * D2 : une caisse lâchée sur une autre est dite aux deux, chacune avec la normale opposée ; une caisse lâchée sur le
     * sol, avec le monde pour autre partie. Un écouteur qui ne veut que des chocs d'une impulsion énorme n'en reçoit
     * aucun.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 300)
    public static void adr187_UnChocEstDitSelonLImpulsionMinimale(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        List<Object[]> recus = new ArrayList<>();
        List<Object> sourds = new ArrayList<>();
        ContactListener tout = new ContactListener() {
            @Override
            public void contact(Assembly assembly, Contact contact) {
                recus.add(new Object[] {assembly.entity(), contact});
            }
        };
        ContactListener exigeant = new ContactListener() {
            @Override
            public double minimumImpulse() {
                return 1.0e12;
            }

            @Override
            public void contact(Assembly assembly, Contact contact) {
                sourds.add(contact);
            }
        };
        List<ListenerEntry<ContactListener>> avant = ContentListeners.contactListeners();
        List<ListenerEntry<ContactListener>> avec = new ArrayList<>(avant);
        avec.add(new ListenerEntry<>("essai", tout));
        avec.add(new ListenerEntry<>("essai", exigeant));
        ContentListeners.publishContacts(avec);
        AxionEntity dessous = AssembliesDeTest.poser(helper, CAISSE, new Vec3(4.5, DESSUS_DALLE, 4.5), DROIT);
        AxionEntity dessus = AssembliesDeTest.poser(helper, CAISSE, new Vec3(4.5, DESSUS_DALLE + 4.0, 4.5), DROIT);
        // Elle tombe loin d'une face de section : le sol y est fait de deux colliders, et sur leur face commune naît un
        // contact de côté, dit avant ou après celui du sol selon la section posée la première (tasks/todo.md). La place
        // de la structure change avec le nombre d'essais : la caisse se pose en conséquence.
        Vec3 origine = helper.absoluteVec(Vec3.ZERO);
        AxionEntity seule = AssembliesDeTest.poser(helper, CAISSE, new Vec3(horsDUneFace(origine.x, 2.5, 11.5, 8.5, 5.5),
                DESSUS_DALLE + 3.0, horsDUneFace(origine.z, 0.5, 11.5, 9.5, 13.5)), DROIT);
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(contactDe(recus, dessus, Contact.Kind.ASSEMBLY) != null,
                            "la caisse du dessus a heurté l'autre");
                    helper.assertTrue(contactDe(recus, dessous, Contact.Kind.ASSEMBLY) != null,
                            "et l'autre a été heurtée");
                    helper.assertTrue(contactDe(recus, seule, Contact.Kind.WORLD) != null, "la caisse seule a heurté le sol");
                })
                .thenExecute(() -> {
                    try {
                        Contact vuDessus = contactDe(recus, dessus, Contact.Kind.ASSEMBLY);
                        Contact vuDessous = contactDe(recus, dessous, Contact.Kind.ASSEMBLY);
                        helper.assertTrue(vuDessus.otherAssembly().entity() == dessous
                                && vuDessous.otherAssembly().entity() == dessus, "chacune dit l'autre");
                        Vec3 somme = vuDessus.normal().add(vuDessous.normal());
                        helper.assertTrue(somme.length() < 1.0e-4, "normales opposées : " + vuDessus.normal() + " et "
                                + vuDessous.normal());
                        helper.assertTrue(vuDessus.impulse() >= 1.0 && vuDessus.otherEntity() == null,
                                "impulsion : " + vuDessus.impulse());
                        Contact vuSeule = contactDe(recus, seule, Contact.Kind.WORLD);
                        helper.assertTrue(vuSeule.otherAssembly() == null && vuSeule.otherEntity() == null
                                && vuSeule.normal().y < -0.5, "le monde est dessous, normale vers lui : " + vuSeule.normal()
                                + ", au point " + vuSeule.point() + " ; la caisse en " + seule.position()
                                + ", la structure en " + helper.absoluteVec(Vec3.ZERO) + " ; impulsion "
                                + vuSeule.impulse() + " ; " + recus.stream().filter(vu -> vu[0] == seule)
                                        .map(vu -> ((Contact) vu[1]).kind() + " " + ((Contact) vu[1]).normal() + " "
                                                + ((Contact) vu[1]).point()).toList());
                        helper.assertTrue(sourds.isEmpty(), "l'écouteur exigeant n'a rien reçu : " + sourds.size());
                    } finally {
                        ContentListeners.publishContacts(avant);
                        dessous.discard();
                        dessus.discard();
                        seule.discard();
                    }
                })
                .thenSucceed();
    }

    /**
     * {@return la première des places proposées, relatives à la structure, dont l'emprise de demi-largeur {@code demi}
     * reste à un demi-bloc au moins de toute face de section}
     */
    private static double horsDUneFace(double origine, double demi, double... places) {
        for (double place : places) {
            if (Math.floor((origine + place - demi - 0.5) / 16.0) == Math.floor((origine + place + demi + 0.5) / 16.0)) {
                return place;
            }
        }
        throw new IllegalStateException("aucune place loin d'une face de section depuis " + origine);
    }

    private static Contact contactDe(List<Object[]> recus, Entity assembly, Contact.Kind kind) {
        for (Object[] vu : recus) {
            Contact contact = (Contact) vu[1];
            if (vu[0] == assembly && contact.kind() == kind) {
                return contact;
            }
        }
        return null;
    }

    /**
     * D3 : l'entrée que le serveur applique au siège du conducteur est dite quand elle change, jamais deux fois la même ;
     * un écouteur qui lève est isolé, sans priver l'autre. (Sa désactivation après {@code content.listener_strikes}
     * fautes est celle de tous les écouteurs : {@code adr174_LesEcouteursJugentEtSuivent} la prouve, et le plafond est
     * global : ce test n'y touche pas.)
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr187_LesCommandesDuConducteurSontObservees(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, "axion:test/vehicule", new Vec3(4.5, DESSUS_DALLE, 4.5),
                DROIT);
        ServerPlayer conducteur = figurant(helper, "conduit");
        List<String> recus = new ArrayList<>();
        DriverInputListener ecoute = new DriverInputListener() {
            @Override
            public void driverInput(Assembly a, ServerPlayer driver, dev.axion.api.vehicle.DriverInput input) {
                if (a.entity() == assembly) {
                    recus.add(driver.getName().getString() + " gaz " + input.throttle() + " frein " + input.brake());
                }
            }
        };
        int[] pannes = {0};
        DriverInputListener casse = new DriverInputListener() {
            @Override
            public void driverInput(Assembly a, ServerPlayer driver, dev.axion.api.vehicle.DriverInput input) {
                // Les tests d'un même lot tournent ensemble : l'écouteur est global, il ne compte que son assembly.
                if (a.entity() != assembly) {
                    return;
                }
                pannes[0]++;
                throw new IllegalStateException("écouteur en panne");
            }
        };
        List<ListenerEntry<DriverInputListener>> avant = ContentListeners.driverInputListeners();
        List<ListenerEntry<DriverInputListener>> avec = new ArrayList<>(avant);
        avec.add(new ListenerEntry<>("essai", casse));
        avec.add(new ListenerEntry<>("essai", ecoute));
        ContentListeners.publishDriverInputs(avec);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds() && assembly.seatingKnown(),
                        "l'assembly est simulée"))
                .thenExecute(() -> {
                    helper.assertTrue(assembly.reseat(conducteur, "conducteur"), "le conducteur s'assoit");
                    assembly.receiveInput(conducteur, assembly.seatOf(conducteur), plein(0.5f, 0f));
                })
                .thenExecuteAfter(2, () -> {
                    helper.assertTrue(recus.equals(List.of("conduit gaz 0.5 frein 0.0")), "première entrée : " + recus);
                    assembly.receiveInput(conducteur, assembly.seatOf(conducteur), plein(0.5f, 0f));
                })
                .thenExecuteAfter(3, () -> {
                    helper.assertTrue(recus.size() == 1, "la même entrée n'est pas redite : " + recus);
                    assembly.receiveInput(conducteur, assembly.seatOf(conducteur), plein(1f, 0f));
                })
                .thenExecuteAfter(2, () -> assembly.receiveInput(conducteur, assembly.seatOf(conducteur), plein(0f, 1f)))
                .thenExecuteAfter(2, () -> assembly.receiveInput(conducteur, assembly.seatOf(conducteur), plein(0.2f, 0f)))
                .thenExecuteAfter(2, () -> {
                    try {
                        helper.assertTrue(recus.size() == 4, "chaque changement est dit : " + recus);
                        // Au plus quatre fois : le plafond de fautes est global, et un autre test peut l'avoir abaissé.
                        helper.assertTrue(pannes[0] >= 1 && pannes[0] <= 4, "l'écouteur en panne a été appelé : "
                                + pannes[0]);
                    } finally {
                        ContentListeners.publishDriverInputs(avant);
                        conducteur.stopRiding();
                        assembly.discard();
                    }
                })
                .thenSucceed();
    }

    private static VehicleInput plein(float gaz, float frein) {
        return new VehicleInput(gaz, frein, 0f, 0f, 0f, (byte) 0, 0);
    }
}

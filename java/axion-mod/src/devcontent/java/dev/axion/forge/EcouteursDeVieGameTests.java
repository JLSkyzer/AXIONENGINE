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
import net.minecraft.core.BlockPos;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Blocks;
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
        List<ListenerEntry<AssemblyListener>> avec = new ArrayList<>(ContentListeners.assemblyListeners());
        avec.add(new ListenerEntry<>("essai", ecoute));
        ContentListeners.publishAssembly(avec);
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity assembly;
        try {
            assembly = AssembliesDeTest.poser(helper, CAISSE, new Vec3(4.5, DESSUS_DALLE + 1.0, 4.5), DROIT);
        } catch (RuntimeException refus) {
            ContentListeners.publishAssembly(EcouteursDeTest.sans(ContentListeners.assemblyListeners(), ecoute));
            throw refus;
        }
        helper.startSequence()
                .thenExecute(() -> {
                    try {
                        List<String> dits = diteDe(vus, assembly);
                        helper.assertTrue(dits.equals(List.of("ajoutée CREATED")), "à l'apparition : " + dits);
                        assembly.discard();
                    } catch (RuntimeException faute) {
                        ContentListeners.publishAssembly(EcouteursDeTest.sans(ContentListeners.assemblyListeners(), ecoute));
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
                        ContentListeners.publishAssembly(EcouteursDeTest.sans(ContentListeners.assemblyListeners(), ecoute));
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
        ajouterEcouteurs(tout, exigeant);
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
                        retirerEcouteurs(tout, exigeant);
                        dessous.discard();
                        dessus.discard();
                        seule.discard();
                    }
                })
                .thenSucceed();
    }

    /**
     * ADR-202 (C-38) : la caisse d'{@code adr187_UnChocEstDitSelonLImpulsionMinimale} posée là où cet essai l'écartait —
     * une face de son emprise sur la face commune de deux sections du sol, la géométrie de l'échec du 2026-12-11 —
     * ne reçoit du monde que le contact du sol, jamais un contact de côté sur la face que l'autre section cache.
     *
     * <p>La jointure se cherche le long de x, puis de z ; si la structure tombe sur une section entière dans les deux
     * axes, une bande de pierre posée contre son bord, au niveau du sol, fait la seconde section (retirée ensuite).
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 200)
    public static void adr202_UneCaisseSurLaJointureDeDeuxSectionsNeToucheQueLeSol(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        Vec3 origine = helper.absoluteVec(Vec3.ZERO);
        // La face de section la plus proche, relative à la structure : 0 si la structure commence sur une section.
        int jointureX = Math.floorMod(-(int) Math.floor(origine.x), 16);
        int jointureZ = Math.floorMod(-(int) Math.floor(origine.z), 16);
        // L'emprise de la caisse : 2,5 blocs de demi-largeur le long de x, 0,5 le long de z.
        double x;
        double z = 8.0;
        boolean bande = false;
        if (jointureX != 0) {
            x = jointureX >= 6 ? jointureX - 2.5 : jointureX + 2.5;
        } else if (jointureZ != 0) {
            x = 8.0;
            z = jointureZ >= 2 ? jointureZ - 0.5 : jointureZ + 0.5;
        } else {
            bande = true;
            x = 13.5;
            for (int dz = 0; dz < 16; dz++) {
                helper.setBlock(new BlockPos(16, 1, dz), Blocks.STONE);
            }
        }
        boolean bandePosee = bande;
        List<Contact> recus = new ArrayList<>();
        AxionEntity[] caisse = new AxionEntity[1];
        ContactListener ecoute = new ContactListener() {
            @Override
            public void contact(Assembly assembly, Contact contact) {
                if (assembly.entity() == caisse[0] && contact.kind() == Contact.Kind.WORLD) {
                    recus.add(contact);
                }
            }
        };
        ajouterEcouteurs(ecoute);
        caisse[0] = AssembliesDeTest.poser(helper, CAISSE, new Vec3(x, DESSUS_DALLE + 3.0, z), DROIT);
        String scene = "caisse en " + x + ", " + z + " (relatif), structure en " + origine + ", jointures x " + jointureX
                + " z " + jointureZ + (bandePosee ? ", bande de pierre" : "");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(!recus.isEmpty(), "la caisse n'a pas touché le sol ; " + scene))
                .thenIdle(20)
                .thenExecute(() -> {
                    try {
                        for (Contact contact : recus) {
                            helper.assertTrue(contact.normal().y < -0.999, "contact de côté : normale " + contact.normal()
                                    + " au point " + contact.point() + ", impulsion " + contact.impulse() + " ; " + scene);
                        }
                    } finally {
                        retirerEcouteurs(ecoute);
                        caisse[0].discard();
                        if (bandePosee) {
                            for (int dz = 0; dz < 16; dz++) {
                                helper.setBlock(new BlockPos(16, 1, dz), Blocks.AIR);
                            }
                        }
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

    /**
     * Ajoute des écouteurs de chocs d'essai à ceux qui sont publiés. Les GameTests d'un lot tournent ensemble : un essai
     * qui republiait en finissant la liste lue à son départ retirait ceux qu'un autre avait ajoutés entre-temps. Vu le
     * 2026-12-18 : {@code adr202} part avant {@code adr187} dans le même lot et, en rendant sa liste de départ (vide), retire
     * ceux d'{@code adr187} avant que ses caisses ne se touchent — « la caisse du dessus a heurté l'autre » ne se voit
     * plus. Chacun n'ajoute et ne retire que les siens.
     */
    private static void ajouterEcouteurs(ContactListener... miens) {
        List<ListenerEntry<ContactListener>> avec = new ArrayList<>(ContentListeners.contactListeners());
        for (ContactListener ecouteur : miens) {
            avec.add(new ListenerEntry<>("essai", ecouteur));
        }
        ContentListeners.publishContacts(avec);
    }

    /** Retire les écouteurs de chocs d'essai qu'{@link #ajouterEcouteurs} a ajoutés, et eux seuls. */
    private static void retirerEcouteurs(ContactListener... miens) {
        List<ContactListener> retires = List.of(miens);
        List<ListenerEntry<ContactListener>> restants = new ArrayList<>();
        for (ListenerEntry<ContactListener> entree : ContentListeners.contactListeners()) {
            if (retires.stream().noneMatch(ecouteur -> ecouteur == entree.listener())) {
                restants.add(entree);
            }
        }
        ContentListeners.publishContacts(restants);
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
        List<ListenerEntry<DriverInputListener>> avec = new ArrayList<>(ContentListeners.driverInputListeners());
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
                        ContentListeners.publishDriverInputs(
                                EcouteursDeTest.sans(ContentListeners.driverInputListeners(), casse, ecoute));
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

package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.AssemblyListener;
import dev.axion.content.ContentRegistry.ListenerEntry;
import dev.axion.lifecycle.AxionRuntime;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-189 : l'échelle d'une instance, de bout en bout — le corps natif recréé à la variante de sa definition, l'état repris
 * à l'échelle, les occupants gardés, la sauvegarde relue. Chaque test le prouve sur le contenu {@code test/} existant :
 * l'échelle ne dépend d'aucun contenu.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class EchelleDInstanceGameTests {

    /** Le dessus de la dalle du gabarit {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] DROIT = {0f, 0f, 0f, 1f};

    private static final float[] QUART = {0f, (float) Math.sqrt(0.5), 0f, (float) Math.sqrt(0.5)};

    private EchelleDInstanceGameTests() {}

    /** La somme des trois dimensions de l'emprise : elle suit l'échelle, quelle que soit la forme. */
    private static double taille(Entity entity) {
        return entity.getBoundingBox().getXsize() + entity.getBoundingBox().getYsize() + entity.getBoundingBox().getZsize();
    }

    private static boolean tient(AxionEntity assembly, String variante) {
        return assembly.compiledId().equals(variante);
    }

    /**
     * ADR-189 D3 : demander la moitié relie l'instance à sa variante — l'emprise et la distance entre ses deux corps
     * tombent à la moitié, son corps racine reste en place — puis revenir à 1 rend tout. Deux instances du même facteur
     * partagent une variante, qui disparaît avec la dernière ; un facteur ou une échelle hors bornes est refusé.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void adr189_uneInstanceChangeDEchelleEtSonCorpsLaSuit(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionRuntime runtime = RuntimeAccess.get();
        AxionEntity a = AssembliesDeTest.poser(helper, "axion:test/deux_corps", new Vec3(2.5, DESSUS_DALLE + 0.5, 4.0), DROIT);
        AxionEntity b = AssembliesDeTest.poser(helper, "axion:test/deux_corps", new Vec3(6.5, DESSUS_DALLE + 0.5, 4.0), DROIT);
        double[] avant = new double[4];
        Vec3[] racine = new Vec3[1];
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(a.hasPhysicalBounds() && b.hasPhysicalBounds(), "les deux assemblies sont simulées");
                    helper.assertTrue(a.secondaryBodies().size() == 1, "deux corps : un secondaire");
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    for (double hors : new double[] {0.05, 11.0, Double.NaN}) {
                        boolean refuse = false;
                        try {
                            a.setScale(hors);
                        } catch (IllegalArgumentException refus) {
                            refuse = true;
                        }
                        helper.assertTrue(refuse, "le facteur " + hors + " est refusé");
                    }
                    helper.assertTrue(a.scale() == 1.0 && runtime.scaleVariantCount() == 0, "un refus ne laisse rien");
                    avant[0] = taille(a);
                    avant[1] = distanceDesCorps(a);
                    racine[0] = a.position();
                    a.setScale(0.5);
                    helper.assertTrue(a.scale() == 0.5, "le facteur demandé se lit aussitôt");
                    b.setScale(0.5);
                })
                .thenWaitUntil(() -> helper.assertTrue(tient(a, "axion:test/deux_corps#scale=0.5") && tient(b,
                        "axion:test/deux_corps#scale=0.5"), "reliées à la variante : " + a.compiledId()))
                .thenIdle(3)
                .thenExecute(() -> {
                    helper.assertTrue(runtime.scaleVariantCount() == 1, "deux instances, une variante : "
                            + runtime.scaleVariantCount());
                    double rapport = taille(a) / avant[0];
                    helper.assertTrue(Math.abs(rapport - 0.5) < 0.05, "l'emprise est à la moitié : " + rapport);
                    double ecart = distanceDesCorps(a) / avant[1];
                    helper.assertTrue(Math.abs(ecart - 0.5) < 0.05, "la distance des deux corps est à la moitié : " + ecart);
                    helper.assertTrue(a.position().distanceTo(racine[0]) < 0.1,
                            "le corps racine est resté en place : " + a.position().distanceTo(racine[0]));
                    a.setScale(1.0);
                })
                .thenWaitUntil(() -> helper.assertTrue(tient(a, "axion:test/deux_corps"), "revenue à sa definition : "
                        + a.compiledId()))
                .thenIdle(3)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(taille(a) / avant[0] - 1.0) < 0.05, "l'emprise est rendue : "
                            + taille(a) / avant[0]);
                    helper.assertTrue(runtime.scaleVariantCount() == 1, "l'autre instance tient encore la variante");
                    b.discard();
                    a.discard();
                    helper.assertTrue(runtime.scaleVariantCount() == 0, "la dernière instance retirée, la variante l'est : "
                            + runtime.scaleVariantCount());
                })
                .thenSucceed();
    }

    private static double distanceDesCorps(AxionEntity assembly) {
        AxionEntity.BodyPose corps = assembly.secondaryBodies().get(0);
        return new Vec3(corps.x(), corps.y(), corps.z()).distanceTo(assembly.position());
    }

    /**
     * ADR-189 D3 : l'occupant d'un siège le garde à la reliure, et se place sur le siège à sa nouvelle position — la
     * moitié du chemin du centre.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void adr189_lOccupantGardeSonSiegeALaReliure(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/siege", new Vec3(4.5, DESSUS_DALLE, 4.5), QUART);
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "echelle");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    helper.assertTrue(SiegesGameTests.cliquer(assembly, joueur, -2f, 0.5f, 0f) == InteractionResult.CONSUME,
                            "le joueur s'assoit au siège conducteur");
                    helper.assertTrue(assembly.seatOf(joueur) == 0, "au siège conducteur");
                    assembly.setScale(0.5);
                })
                .thenWaitUntil(() -> helper.assertTrue(tient(assembly, "axion:test/siege#scale=0.5"),
                        "reliée à la variante : " + assembly.compiledId()))
                .thenIdle(5)
                .thenExecute(() -> {
                    helper.assertTrue(joueur.getVehicle() == assembly, "le joueur est toujours passager");
                    helper.assertTrue(assembly.seatOf(joueur) == 0, "toujours au siège conducteur : " + assembly.seatOf(joueur));
                    assembly.positionRider(joueur);
                    org.joml.Vector3f siege = assembly.bodyRotation().transform(new org.joml.Vector3f(-1f, 0f, 0f));
                    Vec3 attendu = new Vec3(assembly.getX() + siege.x, assembly.getY() + siege.y + joueur.getMyRidingOffset(),
                            assembly.getZ() + siege.z);
                    helper.assertTrue(attendu.distanceTo(joueur.position()) < 1e-3, "l'occupant est au siège réduit : "
                            + joueur.position() + ", " + attendu + " attendu");
                    joueur.stopRiding();
                    assembly.discard();
                })
                .thenSucceed();
    }

    /**
     * ADR-189 D3, D5 : {@code /axion scale <cible> <facteur>} change l'échelle et la dit, hors bornes elle est refusée,
     * {@code /axion scale <cible>} lit ce qu'on tient, {@code /axion defs info} nomme la variante tenue, et l'écouteur
     * d'assemblies est prévenu une fois, du facteur d'avant et d'après.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void adr189_laCommandeEtLEcouteurDisentLEchelle(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        List<double[]> dits = new ArrayList<>();
        AssemblyListener ecoute = new AssemblyListener() {
            @Override
            public void scaled(Assembly assembly, double from, double to) {
                dits.add(new double[] {from, to, assembly.scale()});
            }
        };
        List<ListenerEntry<AssemblyListener>> avant = ContentListeners.assemblyListeners();
        List<ListenerEntry<AssemblyListener>> avec = new ArrayList<>(avant);
        avec.add(new ListenerEntry<>("essai", ecoute));
        ContentListeners.publishAssembly(avec);
        AxionEntity assembly;
        try {
            assembly = AssembliesDeTest.poser(
                    helper, "axion:test/echelle/cube_entier", new Vec3(4.5, DESSUS_DALLE + 0.1, 4.5), DROIT);
        } catch (RuntimeException refus) {
            ContentListeners.publishAssembly(avant);
            throw refus;
        }
        var serveur = helper.getLevel().getServer();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    List<String> dit = DefinitionsCommandGameTests.commande(serveur, "axion scale " + assembly.getUUID() + " 0.5");
                    helper.assertTrue(dit.stream().anyMatch(ligne -> ligne.contains("à l'échelle 0.5")), "la commande le dit : " + dit);
                    List<String> trop = DefinitionsCommandGameTests.commande(serveur, "axion scale " + assembly.getUUID() + " 11");
                    helper.assertTrue(!trop.isEmpty() && assembly.scale() == 0.5, "11 est refusé, l'échelle reste : " + trop);
                    List<String> inconnue = DefinitionsCommandGameTests.commande(serveur, "axion scale @e[limit=1,type=minecraft:pig] 2");
                    helper.assertTrue(assembly.scale() == 0.5, "une cible qui n'est pas une assembly ne change rien : " + inconnue);
                })
                .thenWaitUntil(() -> helper.assertTrue(tient(assembly, "axion:test/echelle/cube_entier#scale=0.5"),
                        "reliée à la variante : " + assembly.compiledId()))
                .thenIdle(2)
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(dits.size() == 1 && dits.get(0)[0] == 1.0 && dits.get(0)[1] == 0.5 && dits.get(0)[2] == 0.5,
                                "l'écouteur est prévenu une fois, 1 → 0,5 : " + dits.stream().map(java.util.Arrays::toString).toList());
                        List<String> lecture = DefinitionsCommandGameTests.commande(serveur, "axion scale " + assembly.getUUID());
                        helper.assertTrue(lecture.stream().anyMatch(ligne -> ligne.contains("facteur d'instance 0.5")
                                && ligne.contains("échelle effective 0.5")), "la lecture : " + lecture);
                        List<String> info = DefinitionsCommandGameTests.commande(serveur, "axion defs info axion:test/echelle/cube_entier");
                        helper.assertTrue(info.stream().anyMatch(ligne -> ligne.contains("variantes d'échelle tenues : "
                                + "axion:test/echelle/cube_entier#scale=0.5")), "defs info : " + info);
                    } finally {
                        ContentListeners.publishAssembly(avant);
                        assembly.discard();
                    }
                })
                .thenSucceed();
    }

    /**
     * ADR-189 D4 : l'échelle se sauve ({@code axion:scale}) et se relit — l'instance relue renaît à la variante, sans
     * reliure, à la même taille.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void adr189_lEchelleSeSauveEtSeRelit(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionRuntime runtime = RuntimeAccess.get();
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/echelle/cube_entier", new Vec3(4.5, DESSUS_DALLE + 0.1, 4.5), DROIT);
        double[] taille = new double[1];
        AxionEntity[] relue = new AxionEntity[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    taille[0] = taille(assembly);
                    assembly.setScale(2.0);
                })
                .thenWaitUntil(() -> helper.assertTrue(tient(assembly, "axion:test/echelle/cube_entier#scale=2.0"),
                        "reliée à la variante : " + assembly.compiledId()))
                .thenIdle(3)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(taille(assembly) / taille[0] - 2.0) < 0.1,
                            "le double : " + taille(assembly) / taille[0]);
                    CompoundTag nbt = new CompoundTag();
                    helper.assertTrue(assembly.save(nbt), "l'entité se sauve");
                    helper.assertTrue(nbt.getDouble("axion:scale") == 2.0, "axion:scale = 2 : " + nbt.get("axion:scale"));
                    assembly.discard();
                    Entity copie = EntityType.create(nbt, helper.getLevel()).orElseThrow();
                    helper.getLevel().addFreshEntity(copie);
                    relue[0] = (AxionEntity) copie;
                    helper.assertTrue(relue[0].scale() == 2.0, "relue à 2 : " + relue[0].scale());
                    helper.assertTrue(tient(relue[0], "axion:test/echelle/cube_entier#scale=2.0"),
                            "tient la variante dès la lecture : " + relue[0].compiledId());
                    helper.assertTrue(runtime.scaleVariantCount() == 1, "une variante : " + runtime.scaleVariantCount());
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].hasPhysicalBounds(), "la relue est simulée"))
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(taille(relue[0]) / taille[0] - 2.0) < 0.1,
                            "la relue a la taille du double : " + taille(relue[0]) / taille[0]);
                    relue[0].discard();
                    helper.assertTrue(runtime.scaleVariantCount() == 0, "retirée, la variante l'est");
                })
                .thenSucceed();
    }
}

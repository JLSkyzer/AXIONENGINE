package dev.axion.forge;

import dev.axion.api.assembly.Assembly;
import dev.axion.api.assembly.AssemblyListener;
import dev.axion.content.ContentRegistry.ListenerEntry;
import dev.axion.entity.Causes;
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

    private static final org.slf4j.Logger LOGGER = org.slf4j.LoggerFactory.getLogger(EchelleDInstanceGameTests.class);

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
                    helper.assertTrue(a.scale() == 1.0 && runtime.scaleVariantsOf("axion:test/deux_corps").size() == 0, "un refus ne laisse rien");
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
                    helper.assertTrue(runtime.scaleVariantsOf("axion:test/deux_corps").size() == 1, "deux instances, une variante : "
                            + runtime.scaleVariantsOf("axion:test/deux_corps").size());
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
                    helper.assertTrue(runtime.scaleVariantsOf("axion:test/deux_corps").size() == 1, "l'autre instance tient encore la variante");
                    b.discard();
                    a.discard();
                    helper.assertTrue(runtime.scaleVariantsOf("axion:test/deux_corps").size() == 0, "la dernière instance retirée, la variante l'est : "
                            + runtime.scaleVariantsOf("axion:test/deux_corps").size());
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
        // L'écouteur est celui du monde entier : les tests voisins changent d'échelle aussi, il ne retient que la sienne.
        java.util.UUID[] soi = {null};
        AssemblyListener ecoute = new AssemblyListener() {
            @Override
            public void scaled(Assembly assembly, double from, double to) {
                if (assembly.entity().getUUID().equals(soi[0])) {
                    dits.add(new double[] {from, to, assembly.scale()});
                }
            }
        };
        List<ListenerEntry<AssemblyListener>> avec = new ArrayList<>(ContentListeners.assemblyListeners());
        avec.add(new ListenerEntry<>("essai", ecoute));
        ContentListeners.publishAssembly(avec);
        AxionEntity assembly;
        try {
            assembly = AssembliesDeTest.poser(
                    helper, "axion:test/echelle/cube_entier", new Vec3(4.5, DESSUS_DALLE + 0.1, 4.5), DROIT);
        } catch (RuntimeException refus) {
            ContentListeners.publishAssembly(EcouteursDeTest.sans(ContentListeners.assemblyListeners(), ecoute));
            throw refus;
        }
        soi[0] = assembly.getUUID();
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
                                && ligne.contains("échelle effective 0.5") && ligne.contains("demandé par axion:admin")),
                                "la lecture : " + lecture);
                        List<String> info = DefinitionsCommandGameTests.commande(serveur, "axion defs info axion:test/echelle/cube_entier");
                        helper.assertTrue(info.stream().anyMatch(ligne -> ligne.contains("variantes d'échelle tenues : "
                                + "axion:test/echelle/cube_entier#scale=0.5")), "defs info : " + info);
                    } finally {
                        ContentListeners.publishAssembly(EcouteursDeTest.sans(ContentListeners.assemblyListeners(), ecoute));
                        assembly.discard();
                    }
                })
                .thenSucceed();
    }

    /**
     * ADR-201 D3 : qui demande une échelle se garde avec elle — un mod qui nomme sa cause, la commande au nom de
     * l'administrateur, l'API sans nom —, se lit par l'API et par {@code /axion scale}, se sauve et se relit ; une cause
     * mal formée est refusée sans rien changer.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void adr201_laCauseDUneEchelleSeDitEtSeGarde(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(
                helper, "axion:test/echelle/cube_entier", new Vec3(4.5, DESSUS_DALLE + 0.1, 4.5), DROIT);
        Assembly vue = ForgeAxionApi.view(assembly);
        var serveur = helper.getLevel().getServer();
        AxionEntity[] relue = new AxionEntity[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    helper.assertTrue(vue.scaleCause().isEmpty(), "personne n'a encore changé l'échelle : " + vue.scaleCause());
                    boolean refuse = false;
                    try {
                        vue.setScale(0.5, "Pas Une Cause");
                    } catch (IllegalArgumentException refus) {
                        refuse = true;
                    }
                    helper.assertTrue(refuse && assembly.scale() == 1.0 && vue.scaleCause().isEmpty(),
                            "une cause mal formée est refusée, rien ne change : " + assembly.scale() + ", " + vue.scaleCause());
                    vue.setScale(0.5, "atelier:reduire");
                    helper.assertTrue(vue.scaleCause().equals(java.util.Optional.of("atelier:reduire")),
                            "la cause du mod se lit : " + vue.scaleCause());
                })
                .thenWaitUntil(() -> helper.assertTrue(tient(assembly, "axion:test/echelle/cube_entier#scale=0.5"),
                        "reliée à la variante : " + assembly.compiledId()))
                .thenExecute(() -> {
                    List<String> lecture = DefinitionsCommandGameTests.commande(serveur, "axion scale " + assembly.getUUID());
                    helper.assertTrue(lecture.stream().anyMatch(ligne -> ligne.contains("demandé par atelier:reduire")),
                            "la commande dit qui l'a demandée, après la reliure : " + lecture);
                    CompoundTag nbt = new CompoundTag();
                    helper.assertTrue(assembly.save(nbt), "l'entité se sauve");
                    helper.assertTrue("atelier:reduire".equals(nbt.getString("axion:scale_cause")),
                            "axion:scale_cause est sauvée : " + nbt.get("axion:scale_cause"));
                    assembly.discard();
                    Entity copie = EntityType.create(nbt, helper.getLevel()).orElseThrow();
                    helper.getLevel().addFreshEntity(copie);
                    relue[0] = (AxionEntity) copie;
                    helper.assertTrue("atelier:reduire".equals(relue[0].scaleCause()), "relue avec sa cause : "
                            + relue[0].scaleCause());
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].hasPhysicalBounds(), "la relue est simulée"))
                .thenExecute(() -> {
                    DefinitionsCommandGameTests.commande(serveur, "axion scale " + relue[0].getUUID() + " 2");
                    helper.assertTrue(relue[0].scale() == 2.0 && Causes.ADMIN.equals(relue[0].scaleCause()),
                            "la commande demande au nom de l'administrateur : " + relue[0].scaleCause());
                    ForgeAxionApi.view(relue[0]).setScale(1.0);
                    helper.assertTrue(relue[0].scale() == 1.0 && Causes.API.equals(relue[0].scaleCause()),
                            "l'API sans nom demande au nom d'axion:api : " + relue[0].scaleCause());
                    relue[0].discard();
                })
                .thenSucceed();
    }

    /**
     * ADR-189 D4 : l'échelle se sauve ({@code axion:scale}) et se relit — l'instance relue renaît à la variante, sans
     * reliure, à la même taille.
     */
    // Un lot à lui : il vérifie qu'une variante précise (cube_entier à 2,0) disparaît, et l'essai du porteur (plus bas) la
    // tient aussi ; le lot par défaut se découpe par tranches de cent, et quatre essais ajoutés les ont réunis.
    @GameTest(template = "test/plancher", batch = "echelle_sauvee", timeoutTicks = 300)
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
                    helper.assertTrue(runtime.scaleVariantsOf("axion:test/echelle/cube_entier").contains("axion:test/echelle/cube_entier#scale=2.0"), "la variante à 2 est tenue");
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].hasPhysicalBounds(), "la relue est simulée"))
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(taille(relue[0]) / taille[0] - 2.0) < 0.1,
                            "la relue a la taille du double : " + taille(relue[0]) / taille[0]);
                    relue[0].discard();
                    helper.assertTrue(!runtime.scaleVariantsOf("axion:test/echelle/cube_entier").contains("axion:test/echelle/cube_entier#scale=2.0"), "retirée, la variante l'est");
                })
                .thenSucceed();
    }

    /**
     * ADR-189, une assembly portée par une autre (CAP-37) : un cube posé sur un autre. Le porteur double — il grandit vers
     * le haut, son origine est au sol — : le porté se retrouve sur lui, sans être lancé. Puis le porté passe à la moitié,
     * posé : il reste dessus. Le plus haut que le porté atteint est relevé à chaque tick et dit au journal.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 600)
    public static void adr189_uneAssemblyPorteeResteSurSonPorteurQuiChangeDEchelle(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        String cube = "axion:test/echelle/cube_entier";
        AxionEntity porteur = AssembliesDeTest.poser(helper, cube, new Vec3(4.5, DESSUS_DALLE + 0.01, 4.5), DROIT);
        AxionEntity porte = AssembliesDeTest.poser(helper, cube, new Vec3(4.5, DESSUS_DALLE + 1.03, 4.5), DROIT);
        double[] plusHaut = {Double.NEGATIVE_INFINITY};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(porteur.hasPhysicalBounds() && porte.hasPhysicalBounds(),
                        "les deux cubes sont simulés"))
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(porte.getY() - porteur.getY() - 1.0) < 0.1,
                            "le porté est posé sur le porteur : " + (porte.getY() - porteur.getY()));
                    porteur.setScale(2.0);
                })
                .thenWaitUntil(() -> {
                    plusHaut[0] = Math.max(plusHaut[0], porte.getY() - porteur.getY());
                    helper.assertTrue(tient(porteur, cube + "#scale=2.0"), "le porteur est relié au double");
                })
                .thenExecuteFor(40, () -> plusHaut[0] = Math.max(plusHaut[0], porte.getY() - porteur.getY()))
                .thenExecute(() -> {
                    double dessus = porte.getY() - porteur.getY();
                    double cote = Math.hypot(porte.getX() - porteur.getX(), porte.getZ() - porteur.getZ());
                    LOGGER.info("AXION : MESURE porté sur un porteur qui double — posé à {} du pied du porteur, à {} de son"
                            + " axe, au plus haut à {}", dessus, cote, plusHaut[0]);
                    helper.assertTrue(Math.abs(dessus - 2.0) < 0.1, "le porté est sur le porteur doublé : " + dessus);
                    helper.assertTrue(cote < 0.9, "le porté est resté sur le porteur, de côté : " + cote);
                    helper.assertTrue(plusHaut[0] - dessus < 0.5, "le porté n'a pas été lancé : monté à " + plusHaut[0]
                            + " pour se poser à " + dessus);
                    porte.setScale(0.5);
                })
                .thenWaitUntil(() -> helper.assertTrue(tient(porte, cube + "#scale=0.5"), "le porté est relié à la moitié"))
                .thenIdle(40)
                .thenExecute(() -> {
                    double dessus = porte.getY() - porteur.getY();
                    double cote = Math.hypot(porte.getX() - porteur.getX(), porte.getZ() - porteur.getZ());
                    helper.assertTrue(Math.abs(dessus - 2.0) < 0.1, "le porté réduit reste posé dessus : " + dessus);
                    helper.assertTrue(cote < 0.9, "le porté réduit reste sur le porteur : " + cote);
                    helper.assertTrue(Math.abs(taille(porte) / taille(porteur) - 0.25) < 0.03,
                            "le porté est au quart du porteur : " + taille(porte) / taille(porteur));
                    porte.discard();
                    porteur.discard();
                })
                .thenSucceed();
    }

    /** Les variantes que le test du plafond prend pour le remplir : un facteur de plus à chaque pas. */
    private static final int POUR_LE_PLAFOND = 64;

    /**
     * ADR-189 D4, le plafond atteint au chargement : une assembly sauvée à 0,5 est relue alors que les 64 variantes
     * permises sont prises. Elle naît à l'échelle de sa definition, garde le facteur voulu, et dès qu'une variante se libère
     * elle se relie à la moitié, sans perdre son corps.
     */
    // Un lot à lui : il remplit le plafond de variantes du monde.
    @GameTest(template = "test/plancher", batch = "echelle_plafond", timeoutTicks = 600)
    public static void adr189_lePlafondAtteintAuChargementRamenePuisRetente(GameTestHelper helper) {
        AxionRuntime runtime = RuntimeAccess.get();
        helper.assertTrue(runtime != null && runtime.scaleVariantCount() == 0, "aucune variante au départ");
        String base = "axion:test/echelle/cube_entier";
        AxionEntity assembly = AssembliesDeTest.poser(helper, base, new Vec3(4.5, DESSUS_DALLE + 0.1, 4.5), DROIT);
        double[] taille = new double[1];
        CompoundTag nbt = new CompoundTag();
        List<String> prises = new ArrayList<>();
        AxionEntity[] relue = new AxionEntity[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    taille[0] = taille(assembly);
                    assembly.setScale(0.5);
                })
                .thenWaitUntil(() -> helper.assertTrue(tient(assembly, base + "#scale=0.5"), "à la moitié"))
                .thenIdle(3)
                .thenExecute(() -> {
                    helper.assertTrue(assembly.save(nbt), "l'entité se sauve");
                    assembly.discard();
                    helper.assertTrue(runtime.scaleVariantCount() == 0, "la variante est rendue");
                    for (int k = 0; k < POUR_LE_PLAFOND; k++) {
                        prises.add(AxionEntities.acquireScale(base, 1.001 + k * 0.001));
                    }
                    helper.assertTrue(runtime.scaleVariantCount() == POUR_LE_PLAFOND,
                            "le plafond est atteint : " + runtime.scaleVariantCount());
                    Entity copie = EntityType.create(nbt, helper.getLevel()).orElseThrow();
                    helper.getLevel().addFreshEntity(copie);
                    relue[0] = (AxionEntity) copie;
                    helper.assertTrue(relue[0].scale() == 0.5, "le facteur voulu est gardé : " + relue[0].scale());
                    helper.assertTrue(tient(relue[0], base), "mais elle lit sa definition : " + relue[0].compiledId());
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].hasPhysicalBounds(), "la relue est simulée, malgré le refus"))
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(taille(relue[0]) / taille[0] - 1.0) < 0.1,
                            "à l'échelle de sa definition : " + taille(relue[0]) / taille[0]);
                    AxionEntities.releaseScale(prises.remove(prises.size() - 1));
                })
                .thenWaitUntil(() -> helper.assertTrue(tient(relue[0], base + "#scale=0.5"),
                        "une place libre : elle se relie à la moitié, lit " + relue[0].compiledId()))
                .thenIdle(3)
                .thenExecute(() -> {
                    helper.assertTrue(Math.abs(taille(relue[0]) / taille[0] - 0.5) < 0.05,
                            "à la moitié : " + taille(relue[0]) / taille[0]);
                    prises.forEach(AxionEntities::releaseScale);
                    relue[0].discard();
                    helper.assertTrue(runtime.scaleVariantCount() == 0, "tout est rendu : " + runtime.scaleVariantCount());
                })
                .thenSucceed();
    }

    /** Combien d'assemblies le test de coût fait changer d'échelle d'un coup. */
    private static final int POUR_LE_COUT = 24;

    /**
     * ADR-189, le coût : {@value #POUR_LE_COUT} assemblies passent à la moitié ensemble, reliées à raison de
     * {@code content.rebind_per_tick} par tick, et ce que coûte un tick de reliure se mesure — la valeur est écrite au
     * journal, c'est elle que consigne l'ADR.
     */
    // Un lot à lui, comme la mesure de la reliure d'ADR-175.
    @GameTest(template = "test/plancher", batch = "echelle_cout", timeoutTicks = 600)
    public static void adr189_leChangementDEchelleDeNAssembliesSeFaitParTickEtSeMesure(GameTestHelper helper) {
        AxionRuntime runtime = RuntimeAccess.get();
        helper.assertTrue(runtime != null && runtime.outcome() != null, "AXION n'est pas chargé");
        List<AxionEntity> lot = new ArrayList<>();
        for (int i = 0; i < POUR_LE_COUT; i++) {
            lot.add(AssembliesDeTest.poser(helper, "axion:test/siege",
                    new Vec3(2.5 + (i % 4) * 1.5, DESSUS_DALLE + 2.0 + (i / 4) * 2.5, 2.5 + (i % 3) * 1.5), DROIT));
        }
        dev.axion.diag.JavaMetrics.Metric reliees = dev.axion.diag.JavaMetrics.GLOBAL
                .counter(dev.axion.diag.EntityMetrics.PREFIX + "rebound", "count");
        dev.axion.diag.JavaMetrics.Metric duree = dev.axion.diag.JavaMetrics.GLOBAL
                .gauge(dev.axion.diag.EntityMetrics.PREFIX + "rebind_ns", "ns");
        long[] depart = {0L};
        long[] pire = {0L};
        int[] ticks = {0};
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(
                        lot.stream().allMatch(a -> a.hasPhysicalBounds() && a.held() != null), "les assemblies sont simulées"))
                .thenExecute(() -> {
                    depart[0] = reliees.value();
                    lot.forEach(a -> a.setScale(0.5));
                })
                .thenWaitUntil(() -> {
                    if (duree.value() > pire[0]) {
                        pire[0] = duree.value();
                    }
                    ticks[0]++;
                    helper.assertTrue(lot.stream().allMatch(a -> tient(a, "axion:test/siege#scale=0.5")),
                            "les " + POUR_LE_COUT + " assemblies sont reliées à la moitié");
                })
                .thenExecute(() -> {
                    long n = reliees.value() - depart[0];
                    helper.assertTrue(n >= POUR_LE_COUT, "au moins " + POUR_LE_COUT + " reliures comptées : " + n);
                    helper.assertTrue(runtime.scaleVariantCount() == 1,
                            "une seule variante partagée : " + runtime.scaleVariantCount());
                    helper.assertTrue(lot.stream().noneMatch(AxionEntity::isInert), "aucune n'est devenue inerte");
                    LOGGER.info("AXION : MESURE échelle d'instance — {} assemblies reliées, au plus {} µs"
                            + " pour un tick (content.rebind_per_tick = {}), {} ticks d'attente", n, pire[0] / 1000,
                            runtime.outcome().config().getInt("content.rebind_per_tick"), ticks[0]);
                    lot.forEach(AxionEntity::discard);
                })
                .thenSucceed();
    }

    /**
     * ADR-189, un groupe attaché : deux maillons reliés par une corde, dont l'un change d'échelle. La corde tient, l'autre
     * maillon garde la sienne, et l'attache dit encore le même crochet de chaque côté — le facteur vaut pour l'assembly visée
     * seule, les attaches suivent.
     */
    // Un lot à lui : il pose ses maillons sans voisins.
    @GameTest(template = "test/plancher_16", batch = "echelle_attache", timeoutTicks = 400)
    public static void adr189_uneAssemblyAttacheeChangeDEchelleSeuleEtGardeSaCorde(GameTestHelper helper) {
        String maillon = "axion:test/maillon";
        AxionEntity[] paire = new AxionEntity[2];
        double[] taille = new double[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(AxionEntities.held(maillon).isPresent(),
                        "la definition du maillon est compilée"))
                .thenExecute(() -> {
                    paire[0] = AssembliesDeTest.poser(helper, maillon, new Vec3(4.5, DESSUS_DALLE + 0.05, 4.0), DROIT);
                    paire[1] = AssembliesDeTest.poser(helper, maillon, new Vec3(4.5, DESSUS_DALLE + 0.05, 6.0), DROIT);
                })
                .thenWaitUntil(() -> helper.assertTrue(paire[0].hasPhysicalBounds() && paire[1].hasPhysicalBounds(),
                        "les deux sont simulés"))
                .thenIdle(5)
                .thenExecute(() -> {
                    dev.axion.api.attach.AttachResult corde = ForgeAxionApi.view(paire[0]).attachments()
                            .attach("avant", ForgeAxionApi.view(paire[1]), "arriere", "rope");
                    helper.assertTrue(corde.attached(), "attachée : " + corde.message());
                    // La hauteur seule : la corde, tendue par la réduction, peut faire pivoter le maillon, et un lacet de
                    // 13 degrés élargit sa boîte alignée sur les axes de 19 % sans rien changer à sa taille.
                    taille[0] = paire[0].getBoundingBox().getYsize();
                    paire[0].setScale(0.5);
                })
                .thenWaitUntil(() -> helper.assertTrue(tient(paire[0], maillon + "#scale=0.5"),
                        "le premier est relié à la moitié : " + paire[0].compiledId()))
                .thenIdle(10)
                .thenExecute(() -> {
                    helper.assertTrue(paire[0].hasPhysicalBounds() && !paire[0].isInert(), "le premier est simulé");
                    double hauteur = paire[0].getBoundingBox().getYsize() / taille[0];
                    helper.assertTrue(Math.abs(hauteur - 0.5) < 0.05, "le premier est à la moitié : " + hauteur);
                    helper.assertTrue(paire[1].scale() == 1.0 && tient(paire[1], maillon),
                            "l'autre garde son échelle : " + paire[1].scale() + ", lit " + paire[1].compiledId());
                    var attaches = ForgeAxionApi.view(paire[0]).attachments().list();
                    helper.assertTrue(attaches.size() == 1, "la corde tient : " + attaches.size() + " attache(s)");
                    helper.assertTrue("arriere".equals(attaches.get(0).otherSocket()),
                            "elle garde son crochet : " + attaches.get(0).otherSocket());
                    ForgeAxionApi.view(paire[0]).attachments().detach("avant");
                    paire[0].discard();
                    paire[1].discard();
                })
                .thenSucceed();
    }

    /**
     * ADR-189 D4, la longueur d'une attache : un treuil déroulé à 1,5 bloc, dont l'assembly qui l'a posé passe à la moitié,
     * n'en déroule plus que 0,75 — une longueur est une longueur, elle suit le facteur de l'assembly qui la porte ; l'attache
     * reste, de chaque côté.
     */
    // Dans le lot des maillons attachés : ses voisins posent leurs maillons dans leur propre structure.
    @GameTest(template = "test/plancher_16", batch = "echelle_attache", timeoutTicks = 400)
    public static void adr189_laLongueurDUnTreuilSuitLeFacteurDeCeluiQuiLePose(GameTestHelper helper) {
        // Le maillon d'essai n'accepte que corde, crochet et rigide : le treuil d'exemple, lui, en est un.
        String maillon = "axion:example/winch_rope";
        AxionEntity[] paire = new AxionEntity[2];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(AxionEntities.held(maillon).isPresent(),
                        "la definition du maillon est compilée"))
                .thenExecute(() -> {
                    paire[0] = AssembliesDeTest.poser(helper, maillon, new Vec3(4.5, DESSUS_DALLE + 0.05, 4.0), DROIT);
                    paire[1] = AssembliesDeTest.poser(helper, maillon, new Vec3(4.5, DESSUS_DALLE + 0.05, 6.0), DROIT);
                })
                .thenWaitUntil(() -> helper.assertTrue(paire[0].hasPhysicalBounds() && paire[1].hasPhysicalBounds(),
                        "les deux sont simulés"))
                .thenIdle(5)
                .thenExecute(() -> {
                    dev.axion.api.attach.AttachResult treuil = ForgeAxionApi.view(paire[0]).attachments()
                            .attach("sortie_cable", ForgeAxionApi.view(paire[1]), "sortie_cable", "winch");
                    helper.assertTrue(treuil.attached(), "attaché : " + treuil.message());
                    helper.assertTrue(ForgeAxionApi.view(paire[0]).attachments().setWinchLength("sortie_cable", 1.5),
                            "le treuil se règle à 1,5 bloc");
                })
                .thenWaitUntil(() -> {
                    // La longueur vient du rapport physique : le treuil la déroule vers sa consigne, il ne la saute pas.
                    var liste = ForgeAxionApi.view(paire[0]).attachments().list();
                    helper.assertTrue(!liste.isEmpty() && Math.abs(liste.get(0).length() - 1.5) < 0.02,
                            "le treuil dit sa longueur : " + (liste.isEmpty() ? "aucune attache" : liste.get(0).length()));
                })
                .thenExecute(() -> paire[0].setScale(0.5))
                .thenWaitUntil(() -> helper.assertTrue(tient(paire[0], maillon + "#scale=0.5"),
                        "le premier est relié à la moitié : " + paire[0].compiledId()))
                .thenWaitUntil(() -> {
                    var attaches = ForgeAxionApi.view(paire[0]).attachments().list();
                    helper.assertTrue(attaches.size() == 1, "le treuil tient : " + attaches.size() + " attache(s)");
                    helper.assertTrue("winch".equals(attaches.get(0).kind()), "il reste un treuil : " + attaches.get(0).kind());
                    helper.assertTrue(Math.abs(attaches.get(0).length() - 0.75) < 0.02,
                            "il ne déroule plus que la moitié : " + attaches.get(0).length());
                })
                .thenExecute(() -> {
                    ForgeAxionApi.view(paire[0]).attachments().detach("sortie_cable");
                    paire[0].discard();
                    paire[1].discard();
                })
                .thenSucceed();
    }
}

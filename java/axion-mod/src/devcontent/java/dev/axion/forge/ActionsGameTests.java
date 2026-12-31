package dev.axion.forge;

import dev.axion.definition.Seating;
import dev.axion.net.NodeStates;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-174, tranche 9a1 : les actions d'une interaction changent l'état des nodes — cachés, émission et teinte posées —,
 * dans leur ordre, au même tick ; l'état part aux joueurs avec le snapshot, et se sauvegarde par nom.
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class ActionsGameTests {

    private static final String DEFINITION = "axion:test/siege_actions";

    /** Le dessus de la dalle du gabarit {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private ActionsGameTests() {}

    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr174_LesActionsChangentLEtatDesNodes(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, DEFINITION, new Vec3(4.5, DESSUS_DALLE, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "cliqueur_actions");
        AxionEntity[] relue = new AxionEntity[1];
        NodeStates[] attendu = new NodeStates[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenIdle(20)
                .thenExecute(() -> {
                    Seating seating = AxionEntities.seating(DEFINITION).orElseThrow();
                    Map<String, Integer> nodes = seating.actionNodes();
                    helper.assertTrue(nodes.keySet().equals(Set.of("caisse_vue", "siege_g", "porte_d_collideur")),
                            "nodes : " + nodes);
                    int remplacant = nodes.get("porte_d_collideur");
                    helper.assertTrue(assembly.nodeStates().equals(
                            NodeStates.NONE.hide(remplacant, dev.axion.entity.NodeCauses.SWAP)),
                            "au départ, seul le remplaçant d'un swap_mesh est caché : " + assembly.nodeStates());

                    helper.assertTrue(SiegesGameTests.cliquer(assembly, joueur, 2f, 0.5f, 0f) == InteractionResult.CONSUME,
                            "le clic sur la portière joue ses actions");
                    NodeStates etat = assembly.nodeStates();
                    NodeStates.State vue = etat.of(nodes.get("caisse_vue"));
                    helper.assertTrue(vue != null && vue.hidden() && Float.isNaN(vue.emissive()) && vue.color() == null,
                            "caisse_vue cachée : " + vue);
                    NodeStates.State siege = etat.of(nodes.get("siege_g"));
                    helper.assertTrue(siege != null && !siege.hidden() && siege.emissive() == 2.5f
                            && Arrays.equals(siege.color(), new float[] {1f, 0.25f, 0.25f}),
                            "siège : émission puis teinte, dans l'ordre : " + siege);
                    helper.assertTrue(assembly.netState().nodes().equals(etat), "le snapshot porte l'état des nodes");

                    // show_node lève le masque : le node revient à son état de départ, et sort de l'état.
                    assembly.runActions(seating.interactions().get(1).actions(), "test");
                    helper.assertTrue(assembly.nodeStates().of(nodes.get("caisse_vue")) == null,
                            "caisse_vue montrée : " + assembly.nodeStates());

                    // swap_mesh : l'original se cache, le remplaçant se montre ; sans « with », l'inverse.
                    assembly.runActions(seating.interactions().get(2).actions(), "test");
                    NodeStates.State echange = assembly.nodeStates().of(nodes.get("caisse_vue"));
                    helper.assertTrue(echange != null && echange.hidden() && echange.swapped() == remplacant,
                            "caisse_vue remplacée : " + echange);
                    helper.assertTrue(assembly.nodeStates().of(remplacant) == null, "le remplaçant se montre");
                    assembly.runActions(seating.interactions().get(3).actions(), "test");
                    helper.assertTrue(assembly.nodeStates().of(nodes.get("caisse_vue")) == null,
                            "l'original revient : " + assembly.nodeStates());
                    helper.assertTrue(assembly.nodeStates().of(remplacant) != null
                            && assembly.nodeStates().of(remplacant).hidden(), "le remplaçant retourne à l'ombre");

                    assembly.runActions(seating.interactions().get(0).actions(), "test");
                    assembly.runActions(seating.interactions().get(2).actions(), "test");
                    attendu[0] = assembly.nodeStates();

                    CompoundTag sauvegarde = new CompoundTag();
                    helper.assertTrue(assembly.save(sauvegarde), "sauvegarde refusée");
                    CompoundTag gardes = sauvegarde.getCompound(AssemblyTags.NODES);
                    helper.assertTrue(gardes.getAllKeys().equals(Set.of("caisse_vue", "siege_g", "porte_d_collideur")),
                            "l'état se garde par nom, le remplaçant montré compris : " + gardes);
                    helper.assertTrue("porte_d_collideur".equals(gardes.getCompound("caisse_vue").getString("swap")),
                            "le remplaçant se garde par nom : " + gardes);
                    assembly.discard();
                    Entity entite = EntityType.loadEntityRecursive(sauvegarde, helper.getLevel(), e -> e);
                    helper.assertTrue(entite instanceof AxionEntity, "la sauvegarde ne rend pas une assembly");
                    helper.assertTrue(helper.getLevel().addFreshEntity(entite), "l'assembly relue n'entre pas");
                    relue[0] = (AxionEntity) entite;
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].nodeStates().of(
                        AxionEntities.seating(DEFINITION).orElseThrow().actionNodes().get("siege_g")) != null,
                        "état relu"))
                .thenExecute(() -> helper.assertTrue(relue[0].nodeStates().equals(attendu[0]),
                        "relu tel quel : " + relue[0].nodeStates() + ", attendu " + attendu[0]))
                .thenSucceed();
    }

    /**
     * ADR-190 D5 : un mod change l'état des nodes par l'API comme une action le fait — cacher, montrer, émission, teinte,
     * remplacement —, avec les mêmes bornes ; l'état part avec le snapshot et se sauvegarde par nom, y compris pour un node
     * qu'aucune action de la definition ne nomme.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr190_UnModChangeLesNodes(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, DEFINITION, new Vec3(4.5, DESSUS_DALLE, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        AxionEntity[] relue = new AxionEntity[1];
        NodeStates[] attendu = new NodeStates[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    dev.axion.api.assembly.Nodes nodes = ForgeAxionApi.view(assembly).nodes();
                    helper.assertTrue(nodes.names().containsAll(java.util.List.of("caisse_vue", "siege_d", "porte_d")),
                            "les nodes du modèle : " + nodes.names());
                    // siege_d et porte_d : aucune action de la definition ne les nomme.
                    nodes.hide("siege_d");
                    helper.assertTrue(nodes.isHidden("siege_d"), "caché");
                    nodes.setEmissive("porte_d", 3.0);
                    nodes.setColor("porte_d", new Vec3(0.5, 1.0, 2.0));
                    helper.assertTrue(nodes.emissive("porte_d").orElse(-1) == 3.0
                            && nodes.color("porte_d").orElseThrow().equals(new Vec3(0.5, 1.0, 2.0)), "émission et teinte");
                    nodes.swapMesh("caisse_vue", "porte_d_collideur");
                    helper.assertTrue(nodes.swappedWith("caisse_vue").orElse("").equals("porte_d_collideur")
                            && nodes.isHidden("caisse_vue") && !nodes.isHidden("porte_d_collideur"), "remplacé");
                    helper.assertTrue(assembly.netState().nodes().equals(assembly.nodeStates()),
                            "le snapshot porte l'état des nodes");
                    refuse(helper, () -> nodes.hide("inconnu"), "node inconnu");
                    refuse(helper, () -> nodes.setEmissive("porte_d", 16.5), "émission hors bornes");
                    refuse(helper, () -> nodes.setColor("porte_d", new Vec3(1, 5, 1)), "teinte hors bornes");
                    refuse(helper, () -> nodes.swapMesh("porte_d", "porte_d"), "remplacé par lui-même");
                    attendu[0] = assembly.nodeStates();

                    CompoundTag sauvegarde = new CompoundTag();
                    helper.assertTrue(assembly.save(sauvegarde), "sauvegarde refusée");
                    assembly.discard();
                    Entity entite = EntityType.loadEntityRecursive(sauvegarde, helper.getLevel(), e -> e);
                    helper.assertTrue(entite instanceof AxionEntity, "la sauvegarde ne rend pas une assembly");
                    helper.assertTrue(helper.getLevel().addFreshEntity(entite), "l'assembly relue n'entre pas");
                    relue[0] = (AxionEntity) entite;
                })
                .thenWaitUntil(() -> helper.assertTrue(!relue[0].nodeStates().equals(NodeStates.NONE), "état relu"))
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.assertTrue(relue[0].nodeStates().equals(attendu[0]),
                            "relu tel quel : " + relue[0].nodeStates() + ", attendu " + attendu[0]);
                    dev.axion.api.assembly.Nodes nodes = ForgeAxionApi.view(relue[0]).nodes();
                    nodes.swapMesh("caisse_vue", null);
                    nodes.show("siege_d");
                    helper.assertTrue(!nodes.isHidden("siege_d") && nodes.swappedWith("caisse_vue").isEmpty()
                            && !nodes.isHidden("caisse_vue"), "montré et revenu : " + relue[0].nodeStates());
                    relue[0].discard();
                })
                .thenSucceed();
    }

    /**
     * ADR-190, axe Évolution : la relecture d'un node disparu du modèle. La sauvegarde nomme un node que le modèle n'a
     * plus, et un remplacement par un node qu'il n'a plus. Le premier reste sans effet mais gardé au NBT, prêt si le
     * modèle le rend (R-1710) ; le remplacement tombe, et le node remplacé se montre — sans quoi il resterait caché sans
     * rien à sa place. Les nodes encore là reprennent leur état.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr190_UnNodeDisparuDuModeleSeRelitSansEffet(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, DEFINITION, new Vec3(4.5, DESSUS_DALLE, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        AxionEntity[] relue = new AxionEntity[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    dev.axion.api.assembly.Nodes nodes = ForgeAxionApi.view(assembly).nodes();
                    nodes.hide("siege_d");
                    nodes.swapMesh("caisse_vue", "porte_d_collideur");
                    CompoundTag sauvegarde = new CompoundTag();
                    helper.assertTrue(assembly.save(sauvegarde), "sauvegarde refusée");
                    assembly.discard();
                    // Le modèle d'avant avait deux nodes de plus : la sauvegarde les nomme encore.
                    CompoundTag gardes = etatDesNodes(sauvegarde);
                    helper.assertTrue(gardes != null, "la sauvegarde ne garde pas l'état des nodes : " + sauvegarde);
                    CompoundTag disparu = new CompoundTag();
                    disparu.putBoolean("hidden", true);
                    gardes.put("node_disparu", disparu);
                    gardes.getCompound("caisse_vue").putString("swap", "porte_disparue");
                    Entity entite = EntityType.loadEntityRecursive(sauvegarde, helper.getLevel(), e -> e);
                    helper.assertTrue(entite instanceof AxionEntity, "la sauvegarde ne rend pas une assembly");
                    helper.assertTrue(helper.getLevel().addFreshEntity(entite), "l'assembly relue n'entre pas");
                    relue[0] = (AxionEntity) entite;
                })
                .thenWaitUntil(() -> helper.assertTrue(!relue[0].nodeStates().equals(NodeStates.NONE), "état relu"))
                .thenIdle(2)
                .thenExecute(() -> {
                    dev.axion.api.assembly.Nodes nodes = ForgeAxionApi.view(relue[0]).nodes();
                    boolean siegeCache = nodes.isHidden("siege_d");
                    boolean caisseCachee = nodes.isHidden("caisse_vue");
                    String remplace = nodes.swappedWith("caisse_vue").orElse("");
                    boolean nomme = nodes.names().contains("node_disparu");
                    CompoundTag resauvee = new CompoundTag();
                    relue[0].save(resauvee);
                    CompoundTag gardes = etatDesNodes(resauvee);
                    relue[0].discard();
                    helper.assertTrue(siegeCache, "le node encore là ne reprend pas son état");
                    helper.assertTrue(!caisseCachee && remplace.isEmpty(),
                            "le node remplacé par un node disparu reste caché (" + caisseCachee + ") ou remplacé par « "
                                    + remplace + " »");
                    helper.assertTrue(!nomme, "le node disparu se nomme parmi ceux du modèle");
                    helper.assertTrue(gardes != null && gardes.contains("node_disparu")
                            && gardes.getCompound("node_disparu").getBoolean("hidden"),
                            "l'état du node disparu n'est plus gardé : " + gardes);
                })
                .thenSucceed();
    }

    /**
     * ADR-190, axe Diagnostic : les commandes montrent en jeu ce que les mods ont enregistré — sources, canaux, actions,
     * interactions, sections, données envoyées, chacun avec son mod — et, pour une assembly, l'état de ses nodes et les
     * données que les mods y gardent.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr190_LesCommandesMontrentLesExtensionsEtLEtat(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, DEFINITION, new Vec3(4.5, DESSUS_DALLE, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        net.minecraft.server.MinecraftServer serveur = helper.getLevel().getServer();
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    contient(helper, serveur, "axion registry sources",
                            "  example_addon:kinetic_energy : enregistrée par example_addon");
                    contient(helper, serveur, "axion registry channels",
                            "  example_addon:exhaust : enregistrée par example_addon");
                    java.util.List<String> action = DefinitionsCommandGameTests.commande(serveur,
                            "axion registry actions axion:test/compte");
                    helper.assertTrue(action.size() == 2 && action.get(1).equals("  axion:test/compte : enregistrée par axion"),
                            "une action demandée : " + action);
                    contient(helper, serveur, "axion registry interactions",
                            "  axion:test/coffre : enregistrée par axion");
                    contient(helper, serveur, "axion registry sections", "  example_addon : valide ses sections");
                    contient(helper, serveur, "axion registry data", "  axion : envoie ses données aux clients");

                    dev.axion.api.assembly.Assembly vue = ForgeAxionApi.view(assembly);
                    vue.nodes().hide("siege_d");
                    vue.nodes().setEmissive("porte_d", 3.0);
                    vue.customData().put("axion", "AB-123".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                    String cible = assembly.getUUID().toString();
                    contient(helper, serveur, "axion nodes " + cible, "  siege_d : caché (par axion:api)");
                    contient(helper, serveur, "axion nodes " + cible, "  porte_d : émission 3.00");
                    contient(helper, serveur, "axion data " + cible, "  axion : 6 octets, envoyées aux clients");
                    java.util.List<String> refus = DefinitionsCommandGameTests.commande(serveur, "axion nodes @s");
                    helper.assertTrue(!refus.isEmpty(), "une cible qui n'est pas une assembly se dit : " + refus);
                    assembly.discard();
                })
                .thenSucceed();
    }

    /**
     * CAP-39 (précision d'ADR-190 du 2026-12-10) : un node reste caché tant qu'une cause tient. Le {@code show_node}
     * d'une definition ne lève pas celle d'un mod, un remplacement non plus ; les causes font l'aller-retour de la
     * sauvegarde ; celle d'un mod absent tient, et la commande la retire.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void cap39_UnNodeSeCacheParCause(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, DEFINITION, new Vec3(4.5, DESSUS_DALLE, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        net.minecraft.server.MinecraftServer serveur = helper.getLevel().getServer();
        AxionEntity[] relue = new AxionEntity[1];
        String absent = "mod_absent:porte";
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    Seating seating = AxionEntities.seating(DEFINITION).orElseThrow();
                    dev.axion.api.assembly.Nodes nodes = ForgeAxionApi.view(assembly).nodes();
                    nodes.hide("caisse_vue", absent);
                    // Interaction 0 : hide_node de caisse_vue ; 1 : show_node.
                    assembly.runActions(seating.interactions().get(0).actions(), "test");
                    helper.assertTrue(nodes.hiddenBy("caisse_vue").equals(java.util.List.of(absent, "axion:action")),
                            "deux causes : " + nodes.hiddenBy("caisse_vue"));
                    assembly.runActions(seating.interactions().get(1).actions(), "test");
                    helper.assertTrue(nodes.hiddenBy("caisse_vue").equals(java.util.List.of(absent)),
                            "show_node ne lève que la cause des actions : " + nodes.hiddenBy("caisse_vue"));
                    // swap_mesh puis son inverse (interactions 2 et 3).
                    assembly.runActions(seating.interactions().get(2).actions(), "test");
                    assembly.runActions(seating.interactions().get(3).actions(), "test");
                    helper.assertTrue(nodes.isHidden("caisse_vue")
                            && nodes.hiddenBy("caisse_vue").equals(java.util.List.of(absent)),
                            "un aller-retour de remplacement garde la cause : " + nodes.hiddenBy("caisse_vue"));
                    CompoundTag sauvegarde = new CompoundTag();
                    helper.assertTrue(assembly.save(sauvegarde), "sauvegarde refusée");
                    assembly.discard();
                    Entity entite = EntityType.loadEntityRecursive(sauvegarde, helper.getLevel(), e -> e);
                    helper.assertTrue(entite instanceof AxionEntity, "la sauvegarde ne rend pas une assembly");
                    helper.assertTrue(helper.getLevel().addFreshEntity(entite), "l'assembly relue n'entre pas");
                    relue[0] = (AxionEntity) entite;
                })
                .thenWaitUntil(() -> helper.assertTrue(!relue[0].nodeStates().equals(NodeStates.NONE), "état relu"))
                .thenIdle(2)
                .thenExecute(() -> {
                    dev.axion.api.assembly.Nodes nodes = ForgeAxionApi.view(relue[0]).nodes();
                    helper.assertTrue(nodes.hiddenBy("caisse_vue").equals(java.util.List.of(absent)),
                            "la cause relue : " + nodes.hiddenBy("caisse_vue"));
                    String cible = relue[0].getUUID().toString();
                    contient(helper, serveur, "axion nodes " + cible, "  caisse_vue : caché (par " + absent + ")");
                    contient(helper, serveur, "axion nodes " + cible + " show caisse_vue mod_absent:autre",
                            "AXION : caisse_vue n'est pas caché par mod_absent:autre ; causes : " + absent);
                    contient(helper, serveur, "axion nodes " + cible + " show caisse_vue " + absent,
                            "AXION : caisse_vue montré, " + absent + " retirée");
                    helper.assertTrue(!nodes.isHidden("caisse_vue"), "montré par la commande");
                    relue[0].discard();
                })
                .thenSucceed();
    }

    /**
     * CAP-39 : une sauvegarde d'avant les causes — {@code hidden} seul — se relit cachée par {@code axion:action}, et
     * par {@code axion:swap} ce qu'un remplacement cachait, que le {@code swap_mesh} inverse rend donc toujours.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void cap39_UneSauvegardeDAvantSeRelit(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, DEFINITION, new Vec3(4.5, DESSUS_DALLE, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        AxionEntity[] relue = new AxionEntity[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenExecute(() -> {
                    dev.axion.api.assembly.Nodes nodes = ForgeAxionApi.view(assembly).nodes();
                    nodes.hide("siege_d");
                    nodes.swapMesh("caisse_vue", "porte_d");
                    CompoundTag sauvegarde = new CompoundTag();
                    helper.assertTrue(assembly.save(sauvegarde), "sauvegarde refusée");
                    assembly.discard();
                    CompoundTag gardes = etatDesNodes(sauvegarde);
                    helper.assertTrue(gardes != null, "la sauvegarde ne garde pas l'état des nodes : " + sauvegarde);
                    for (String nom : gardes.getAllKeys()) {
                        gardes.getCompound(nom).remove("causes");
                    }
                    Entity entite = EntityType.loadEntityRecursive(sauvegarde, helper.getLevel(), e -> e);
                    helper.assertTrue(entite instanceof AxionEntity, "la sauvegarde ne rend pas une assembly");
                    helper.assertTrue(helper.getLevel().addFreshEntity(entite), "l'assembly relue n'entre pas");
                    relue[0] = (AxionEntity) entite;
                })
                .thenWaitUntil(() -> helper.assertTrue(!relue[0].nodeStates().equals(NodeStates.NONE), "état relu"))
                .thenIdle(2)
                .thenExecute(() -> {
                    dev.axion.api.assembly.Nodes nodes = ForgeAxionApi.view(relue[0]).nodes();
                    helper.assertTrue(nodes.hiddenBy("siege_d").equals(java.util.List.of("axion:action")),
                            "caché sans cause : " + nodes.hiddenBy("siege_d"));
                    helper.assertTrue(nodes.hiddenBy("caisse_vue").equals(java.util.List.of("axion:swap")),
                            "l'original remplacé : " + nodes.hiddenBy("caisse_vue"));
                    helper.assertTrue(nodes.hiddenBy("porte_d_collideur").equals(java.util.List.of("axion:swap")),
                            "le remplaçant à l'ombre : " + nodes.hiddenBy("porte_d_collideur"));
                    nodes.swapMesh("caisse_vue", null);
                    helper.assertTrue(!nodes.isHidden("caisse_vue"), "l'original revient");
                    relue[0].discard();
                })
                .thenSucceed();
    }

    private static void contient(GameTestHelper helper, net.minecraft.server.MinecraftServer serveur, String ligne,
            String attendue) {
        java.util.List<String> sortie = DefinitionsCommandGameTests.commande(serveur, ligne);
        helper.assertTrue(sortie.contains(attendue), "« /" + ligne + " » ne dit pas « " + attendue + " » : " + sortie);
    }

    /** {@return le compound {@code axion:nodes} d'une sauvegarde, où qu'il soit, ou {@code null}} */
    private static CompoundTag etatDesNodes(CompoundTag tag) {
        if (tag.contains("axion:nodes", net.minecraft.nbt.Tag.TAG_COMPOUND)) {
            return tag.getCompound("axion:nodes");
        }
        for (String cle : tag.getAllKeys()) {
            if (tag.contains(cle, net.minecraft.nbt.Tag.TAG_COMPOUND)) {
                CompoundTag trouve = etatDesNodes(tag.getCompound(cle));
                if (trouve != null) {
                    return trouve;
                }
            }
        }
        return null;
    }

    private static void refuse(GameTestHelper helper, Runnable geste, String quoi) {
        try {
            geste.run();
        } catch (IllegalArgumentException refus) {
            return;
        }
        helper.assertTrue(false, "accepté : " + quoi);
    }

    /** Les mesures de l'exécuteur : appels chauds, puis mesurés. */
    private static final int CHAUFFE = 200;
    private static final int MESURES = 2000;

    /**
     * ADR-174, axe Coût : le coût d'une interaction jouée par l'exécuteur, mesuré — ses actions sur les nodes, l'événement
     * qu'elle émet et ses écouteurs ; puis une interaction et une action de mod. Le journal dit p50 et p99, en
     * microsecondes ; le test ne borne rien, il mesure.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr174_LeCoutDeLExecuteurSeMesure(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity actions = AssembliesDeTest.poser(helper, DEFINITION, new Vec3(2.5, DESSUS_DALLE, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        AxionEntity addon = AssembliesDeTest.poser(helper, "axion:test/siege_addon", new Vec3(6.5, DESSUS_DALLE, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "mesure");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(actions.hasPhysicalBounds() && addon.hasPhysicalBounds(),
                        "les assemblies sont simulées"))
                .thenIdle(20)
                .thenExecute(() -> {
                    long[] axion = mesurer(() -> actions.playInteraction(0, joueur));
                    long[] mod = mesurer(() -> addon.playInteraction(0, joueur));
                    org.slf4j.LoggerFactory.getLogger("axion.mesure").info(
                            "AXION mesure ADR-174 : exécuteur, interaction à 4 actions (hide_node, deux"
                            + " set_material_param, emit_event) : p50 {} µs, p99 {} µs ; interaction et action de mod"
                            + " avec un hide_node : p50 {} µs, p99 {} µs ({} appels)",
                            micros(axion[0]), micros(axion[1]), micros(mod[0]), micros(mod[1]), MESURES);
                    ControleursDeTest.VUS.remove(addon.getUUID());
                    helper.assertTrue(axion[0] > 0 && mod[0] > 0, "des mesures");
                })
                .thenSucceed();
    }

    /** {@return p50 et p99 d'un appel, en nanosecondes, après {@link #CHAUFFE} appels chauds} */
    private static long[] mesurer(Runnable appel) {
        for (int i = 0; i < CHAUFFE; i++) {
            appel.run();
        }
        long[] durees = new long[MESURES];
        for (int i = 0; i < MESURES; i++) {
            long debut = System.nanoTime();
            appel.run();
            durees[i] = System.nanoTime() - debut;
        }
        java.util.Arrays.sort(durees);
        return new long[] {durees[MESURES / 2], durees[MESURES * 99 / 100]};
    }

    private static String micros(long nanos) {
        return String.format(java.util.Locale.ROOT, "%.1f", nanos / 1000.0);
    }

    /**
     * ADR-174 D6 : une interaction et une action qu'un mod enregistre, jouées avec leurs paramètres et dans l'ordre de
     * la liste ; {@code open_container} délégué au mod qui l'enregistre ; une interaction que rien n'enregistre ne fait
     * rien.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr174_LesActionsEtInteractionsDesModsJouent(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, "axion:test/siege_addon", new Vec3(4.5, DESSUS_DALLE, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "addon");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenIdle(20)
                .thenExecute(() -> {
                    helper.assertTrue(SiegesGameTests.cliquer(assembly, joueur, 2f, 0.5f, 0f) == InteractionResult.CONSUME,
                            "l'interaction du mod a son effet");
                    java.util.List<String> vus = ControleursDeTest.VUS.getOrDefault(assembly.getUUID(), java.util.List.of());
                    helper.assertTrue(vus.equals(java.util.List.of("coffre porte_d taille=27.0",
                            "compte n=2.0 par addon")), "l'interaction, puis l'action de la liste : " + vus);
                    int caisse = AxionEntities.seating("axion:test/siege_addon").orElseThrow().actionNodes()
                            .get("caisse_vue");
                    helper.assertTrue(assembly.nodeStates().of(caisse) != null && assembly.nodeStates().of(caisse).hidden(),
                            "l'action d'AXION qui suit la joue aussi");
                    helper.assertTrue(SiegesGameTests.cliquer(assembly, joueur, -2f, 0.5f, 0f) == InteractionResult.PASS,
                            "une interaction que rien n'enregistre ne fait rien");
                    assembly.playInteraction(1, joueur);
                    helper.assertTrue(ControleursDeTest.VUS.get(assembly.getUUID()).contains("conteneur caisse_collideur"),
                            "open_container délégué : " + ControleursDeTest.VUS.get(assembly.getUUID()));
                })
                .thenSucceed();
    }

    /**
     * ADR-174 D5 : un capteur déclaré voit entrer une autre assembly — son compte monte et part avec le snapshot —,
     * puis la voit sortir quand elle disparaît.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void adr174_UnCapteurCompteCeQuiYEntreEtEnSort(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity capteur = AssembliesDeTest.poser(helper, "axion:test/capteur", new Vec3(4.5, DESSUS_DALLE, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        AxionEntity[] ballon = new AxionEntity[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(capteur.hasPhysicalBounds(), "le capteur est simulé"))
                .thenExecute(() -> {
                    helper.assertTrue(capteur.sensorCounts().length == 2 && capteur.sensorCounts()[0] == 0,
                            "deux capteurs, vides : " + java.util.Arrays.toString(capteur.sensorCounts()));
                    ballon[0] = AssembliesDeTest.poser(helper, "axion:test/ballon",
                            new Vec3(4.5, DESSUS_DALLE + 5, 4.5), new float[] {0f, 0f, 0f, 1f});
                })
                .thenWaitUntil(() -> helper.assertTrue(capteur.sensorCounts()[0] == 1,
                        "le ballon entre dans la porte : " + java.util.Arrays.toString(capteur.sensorCounts())))
                .thenExecute(() -> {
                    helper.assertTrue(capteur.netState().sensors().count(0) == 1, "le snapshot porte le compte");
                    // ADR-174 D5 : l'identité de ce qui entre, rendue à l'API seule.
                    helper.assertTrue(capteur.sensorOccupants("porte").equals(java.util.List.of(ballon[0])),
                            "le ballon est dans la porte : " + capteur.sensorOccupants("porte"));
                    ballon[0].discard();
                })
                .thenWaitUntil(() -> helper.assertTrue(capteur.sensorCounts()[0] == 0,
                        "disparu, il en sort : " + java.util.Arrays.toString(capteur.sensorCounts())))
                .thenSucceed();
    }

    /**
     * ADR-174 D5 : un capteur dont le corps est recréé — son tronçon cesse d'être suivi puis revient — ne redit pas
     * l'entrée de ce qui y est resté.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void adr174_UnCapteurRecreeNeRedonnePasLEntreeDeCeQuiYEstReste(GameTestHelper helper) {
        capteurRecree(helper, false, java.util.List.of("enter 1"));
    }

    /**
     * ADR-174 D5 : ce qui part d'un capteur pendant que son corps est recréé en sort au premier pas du corps neuf, même
     * si le natif n'a plus de capteur pour le dire.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 300)
    public static void adr174_UnCapteurRecreeFaitSortirCeQuiEstPartiEntreTemps(GameTestHelper helper) {
        capteurRecree(helper, true, java.util.List.of("enter 1", "exit 0"));
    }

    /**
     * Un ballon entre dans la porte d'un capteur ; le tronçon du capteur cesse d'être suivi puis revient, le ballon
     * disparaissant entre les deux si {@code ballonPart} ; ce que la porte a dit est comparé à {@code attendu}.
     */
    private static void capteurRecree(GameTestHelper helper, boolean ballonPart, java.util.List<String> attendu) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity capteur = AssembliesDeTest.poser(helper, "axion:test/capteur", new Vec3(4.5, DESSUS_DALLE, 4.5),
                new float[] {0f, 0f, 0f, 1f});
        AxionEntity[] ballon = new AxionEntity[1];
        java.util.List<String> vus = java.util.Collections.synchronizedList(new java.util.ArrayList<>());
        dev.axion.api.assembly.ContentEventListener ecoute = new dev.axion.api.assembly.ContentEventListener() {
            @Override
            public void onEvent(dev.axion.api.assembly.Assembly assembly, String event, double value) {
                if (assembly.entity() == capteur && event.startsWith("sensor.porte.")) {
                    vus.add(event.substring("sensor.porte.".length()) + " " + (int) value);
                }
            }
        };
        EcouteursDeTest.EVENEMENTS.ajouter(ecoute);
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(capteur.hasPhysicalBounds(), "le capteur est simulé"))
                .thenExecute(() -> ballon[0] = AssembliesDeTest.poser(helper, "axion:test/ballon",
                        new Vec3(4.5, DESSUS_DALLE + 5, 4.5), new float[] {0f, 0f, 0f, 1f}))
                .thenWaitUntil(() -> helper.assertTrue(capteur.sensorCounts()[0] == 1,
                        "le ballon entre dans la porte : " + Arrays.toString(capteur.sensorCounts())))
                .thenIdle(10)
                // Ce que Minecraft fait quand le tronçon du capteur cesse d'être suivi, puis revient.
                .thenExecute(() -> {
                    net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(
                            new net.minecraftforge.event.entity.EntityLeaveLevelEvent(capteur, helper.getLevel()));
                    if (ballonPart) {
                        ballon[0].discard();
                    }
                    net.minecraftforge.common.MinecraftForge.EVENT_BUS.post(
                            new net.minecraftforge.event.entity.EntityJoinLevelEvent(capteur, helper.getLevel()));
                })
                .thenWaitUntil(() -> helper.assertTrue(capteur.hasPhysicalBounds() && !capteur.sensorsSettling(),
                        "le capteur a son corps, réconcilié"))
                .thenIdle(10)
                .thenExecute(() -> {
                    try {
                        helper.assertTrue(capteur.sensorCounts()[0] == (ballonPart ? 0 : 1),
                                "ce que la porte compte : " + Arrays.toString(capteur.sensorCounts()));
                        helper.assertTrue(vus.equals(attendu), "la porte a dit " + vus + ", attendu " + attendu);
                    } finally {
                        EcouteursDeTest.EVENEMENTS.retirer(ecoute);
                        ballon[0].discard();
                        capteur.discard();
                    }
                })
                .thenSucceed();
    }

    /**
     * ADR-174 D2 : une variable par siège — l'interaction l'écrit au siège de qui clique, debout elle est refusée ; la
     * valeur de chaque siège part avec le snapshot et se sauvegarde par nom de siège.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr174_UneVariableParSiegeSEcritAuSiegeDeQuiClique(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, "axion:test/siege_radio",
                new Vec3(4.5, DESSUS_DALLE, 4.5), new float[] {0f, 0f, 0f, 1f});
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "auditeur");
        AxionEntity[] relue = new AxionEntity[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenIdle(20)
                .thenExecute(() -> {
                    dev.axion.entity.AssemblyVariables variables = assembly.variables();
                    int radio = variables.declared().indexOf("radio");
                    helper.assertTrue(variables.seats().equals(java.util.List.of("conducteur", "passager")),
                            "une case par siège : " + variables.seats());
                    helper.assertTrue(SiegesGameTests.cliquer(assembly, joueur, 2f, 0.5f, 0f) != InteractionResult.CONSUME,
                            "debout, il n'a pas de siège où l'écrire");
                    helper.assertTrue(variables.get(radio, 0) == 0 && variables.get(radio, 1) == 0, "rien n'a changé");
                    helper.assertTrue(assembly.sit(joueur, 1), "il s'assoit au siège passager");
                    helper.assertTrue(SiegesGameTests.cliquer(assembly, joueur, 2f, 0.5f, 0f) == InteractionResult.CONSUME,
                            "assis, l'interaction joue");
                    helper.assertTrue(variables.get(radio, 1) == 3 && variables.get(radio, 0) == 0,
                            "écrite à son siège seulement : " + java.util.Arrays.toString(variables.seatValues(radio)));
                    variables.set(radio, 0, 7, "test");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    int radio = assembly.variables().declared().indexOf("radio");
                    dev.axion.net.AssemblyState.VariableValues envoyees = assembly.netState().variables();
                    helper.assertTrue(envoyees.perSeat(radio) && envoyees.seatValue(radio, 0) == 7f
                            && envoyees.seatValue(radio, 1) == 3f, "le snapshot porte chaque siège : " + envoyees);
                    joueur.stopRiding();
                    CompoundTag sauvegarde = new CompoundTag();
                    helper.assertTrue(assembly.save(sauvegarde), "sauvegarde refusée");
                    CompoundTag gardee = sauvegarde.getCompound(AssemblyTags.VARIABLES).getCompound("radio");
                    helper.assertTrue(gardee.getDouble("conducteur") == 7 && gardee.getDouble("passager") == 3,
                            "gardée par nom de siège : " + gardee);
                    assembly.discard();
                    Entity entite = EntityType.loadEntityRecursive(sauvegarde, helper.getLevel(), e -> e);
                    helper.assertTrue(entite instanceof AxionEntity, "la sauvegarde ne rend pas une assembly");
                    helper.assertTrue(helper.getLevel().addFreshEntity(entite), "l'assembly relue n'entre pas");
                    relue[0] = (AxionEntity) entite;
                })
                .thenWaitUntil(() -> helper.assertTrue(relue[0].variables() != null, "variables relues"))
                .thenExecute(() -> {
                    int radio = relue[0].variables().declared().indexOf("radio");
                    helper.assertTrue(java.util.Arrays.equals(relue[0].variables().seatValues(radio),
                            new double[] {7, 3}), "relue telle quelle : "
                            + java.util.Arrays.toString(relue[0].variables().seatValues(radio)));
                })
                .thenSucceed();
    }

    /**
     * ADR-174 D4 : le {@code trigger} d'une animation, évalué au serveur — une interaction et l'événement qu'elle émet
     * jouent chacun leur clip ; une variable qui devient non nulle joue le sien, revenue à 0 elle l'arrête. Le masque de
     * l'animation (ADR-174 D4) suit la couche.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 200)
    public static void adr174_LesDeclencheursJouentLeurClip(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(4.0, DESSUS_DALLE, 4.0));
        AxionEntity assembly = AssembliesDeTest.poser(helper, "axion:test/anime/glissiere_declenchee",
                new Vec3(4.5, DESSUS_DALLE, 4.5), new float[] {0f, 0f, 0f, 1f});
        ServerPlayer joueur = SiegesGameTests.joueur(helper, "declencheur");
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée"))
                .thenIdle(40)
                .thenExecute(() -> {
                    helper.assertTrue(assembly.animationTriggers().triggers().size() == 3,
                            "trois déclencheurs : " + assembly.animationTriggers());
                    helper.assertTrue(SiegesGameTests.cliquer(assembly, joueur, 0f, 0.5f, 0f) == InteractionResult.CONSUME,
                            "le socle émet son événement");
                    helper.assertTrue(assembly.animation().state().layer(2).playing(), "event:sonne joue la couche 2");
                    helper.assertTrue(assembly.animation().state().layer(3).playing(), "interact:socle joue la couche 3");
                    helper.assertTrue(!assembly.animation().state().layer(1).playing(), "la variable n'a pas bougé");
                    assembly.variables().set(assembly.variables().declared().indexOf("ouverte"), 1, "test");
                })
                .thenIdle(2)
                .thenExecute(() -> {
                    helper.assertTrue(assembly.animation().state().layer(1).playing(), "var:ouverte non nulle joue la couche 1");
                    // ADR-174 D4 : le masque de l'animation, résolu contre les nodes de l'asset, part avec la couche.
                    int coulisseau = AxionEntities.nodeNames("axion:test/anime/glissiere_declenchee").orElseThrow()
                            .indexOf("coulisseau");
                    helper.assertTrue(coulisseau >= 0 && assembly.animation().state().layer(1).mask()
                            .equals(java.util.List.of(coulisseau)), "le masque : " + assembly.animation().state().layer(1));
                    helper.assertTrue(assembly.netState().animation().layer(1).mask().equals(java.util.List.of(coulisseau)),
                            "le snapshot porte le masque");
                    helper.assertTrue(assembly.animation().state().layer(2).mask().isEmpty(),
                            "sans masque, la couche anime tous les nodes");
                    assembly.variables().set(assembly.variables().declared().indexOf("ouverte"), 0, "test");
                })
                .thenIdle(2)
                .thenExecute(() -> helper.assertTrue(!assembly.animation().state().layer(1).playing(),
                        "revenue à 0, elle l'arrête : " + assembly.animation().state().layer(1)))
                .thenSucceed();
    }
}

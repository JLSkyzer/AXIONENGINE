package dev.axion.forge;

import com.mojang.authlib.GameProfile;
import dev.axion.api.AxionApi;
import dev.axion.api.content.DefinitionRef;
import dev.axion.definition.Definition;
import dev.axion.lifecycle.AxionRuntime;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import net.minecraft.commands.CommandSource;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.common.util.FakePlayerFactory;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;
import org.joml.Quaternionf;

/**
 * T-409, R-2132 : {@code limits.max_assemblies_per_dimension}, au réglage lu par le serveur, borne les trois voies de
 * création — {@code /axion spawn}, l'API et l'objet — à une assembly près, et se nomme dans le refus. Contenu de
 * développement, jamais empaqueté (R-1790).
 *
 * <p>La dimension remplie est l'End, dans son vide, et tout se joue et se retire dans le même tick. D'autres essais du
 * même lot y posent les leurs (TrajectoireGameTests, son véhicule à x 8008) : elles comptent sous le plafond, mais cet
 * essai ne retire que ce qu'il a posé. Il retirait toutes les assemblies de l'End, et le véhicule d'à côté n'était
 * jamais simulé (essai du 2026-12-17).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class AssemblyCeilingGameTests {

    private static final String KEY = "limits.max_assemblies_per_dimension";
    private static final String CUBE = "axion:test_cube";
    private static final String VEHICULE = "axion:test/vehicule";
    /** Entre l'île principale de l'End et ses îles extérieures : ni bloc, ni joueur, ni créature. */
    private static final ChunkPos VIDE = new ChunkPos(30, 30);
    private static final double HAUTEUR = 100;

    private AssemblyCeilingGameTests() {}

    @GameTest(template = "test/plancher", timeoutTicks = 600)
    public static void lePlafondParDimensionBorneLesTroisVoies(GameTestHelper helper) {
        ServerLevel end = helper.getLevel().getServer().getLevel(Level.END);
        helper.assertTrue(end != null, "le serveur d'essai a un End");
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                end.setChunkForced(VIDE.x + dx, VIDE.z + dz, true);
                end.getChunk(VIDE.x + dx, VIDE.z + dz);
            }
        }
        helper.startSequence()
                .thenWaitUntil(() -> {
                    helper.assertTrue(end.areEntitiesLoaded(VIDE.toLong())
                            && end.areEntitiesLoaded(ChunkPos.asLong(VIDE.x + 1, VIDE.z)), "les chunks de l'End");
                    AxionRuntime runtime = RuntimeAccess.get();
                    helper.assertTrue(runtime != null && runtime.compiledDefinition(VEHICULE).isPresent(),
                            "le véhicule d'essai est compilé");
                })
                .thenExecute(() -> {
                    // L'assembly d'un autre essai, posée dans l'End avant celui-ci : TrajectoireGameTests y pose son
                    // véhicule, et les essais d'un lot tournent ensemble (2026-12-17).
                    AxionEntity temoin = AxionEntities.ASSEMBLY.get().create(end);
                    temoin.moveTo(VIDE.getMiddleBlockX() - 15.5, HAUTEUR, VIDE.getMiddleBlockZ() + 0.5, 0f, 0f);
                    temoin.bind(RuntimeAccess.get().definitions().get(CUBE).orElseThrow());
                    helper.assertTrue(end.addFreshEntity(temoin), "le témoin entre dans l'End");
                    // Celles qui sont là avant lui comptent sous le plafond, mais ne sont pas à lui.
                    Set<UUID> autres = new HashSet<>();
                    assemblies(end).forEach(assembly -> autres.add(assembly.getUUID()));
                    try {
                        juger(helper, end, autres);
                    } finally {
                        siennes(end, autres).forEach(Entity::discard);
                        for (int dx = -1; dx <= 1; dx++) {
                            for (int dz = -1; dz <= 1; dz++) {
                                end.setChunkForced(VIDE.x + dx, VIDE.z + dz, false);
                            }
                        }
                    }
                    boolean retire = temoin.isRemoved();
                    temoin.discard();
                    helper.assertTrue(!retire, "l'essai ne retire que ce qu'il a posé : l'assembly d'un autre essai"
                            + " dans l'End a disparu");
                })
                .thenSucceed();
    }

    /**
     * Remplit la dimension à une place près, puis essaie chaque voie de part et d'autre du plafond. Les places qu'il
     * rend sont les siennes : {@code autres} sont celles d'autres essais, qu'il laisse.
     */
    private static void juger(GameTestHelper helper, ServerLevel end, Set<UUID> autres) {
        AxionRuntime runtime = RuntimeAccess.get();
        long plafond = runtime.outcome().config().getInt(KEY);
        // Le remplissage est loin du point de pose de l'objet, que rien ne doit encombrer.
        Vec3 loin = new Vec3(VIDE.getMiddleBlockX() + 16.5, HAUTEUR, VIDE.getMiddleBlockZ() + 0.5);
        Definition cube = runtime.definitions().get(CUBE).orElseThrow();
        for (long manque = plafond - 1 - assemblies(end).size(); manque > 0; manque--) {
            AxionEntity remplissage = AxionEntities.ASSEMBLY.get().create(end);
            remplissage.moveTo(loin.x, loin.y, loin.z, 0f, 0f);
            remplissage.bind(cube);
            helper.assertTrue(end.addFreshEntity(remplissage), "le remplissage entre dans l'End");
        }
        helper.assertTrue(assemblies(end).size() == plafond - 1,
                "l'End est rempli à une place près : " + assemblies(end).size() + " sur " + plafond);

        List<String> fautes = new ArrayList<>();
        String spawn = String.format(Locale.ROOT, "axion spawn %s %.1f %.1f %.1f", CUBE, loin.x, loin.y, loin.z);

        // Une place : la commande qui en demande deux, par un passager dans son NBT, est refusée en entier.
        essaiCommande(end, spawn + " {Passengers:[{id:\"axion:assembly\"}]}", 0, "à une place, deux assemblies", fautes);
        essaiCommande(end, spawn, 1, "à une place, une assembly", fautes);
        // Plafond atteint : chaque voie refuse et le nomme.
        essaiCommande(end, spawn, 0, "plafond atteint, /axion spawn", fautes);

        long avant = assemblies(end).size();
        try {
            apparaitre(end, loin);
            fautes.add("plafond atteint, API : créée");
        } catch (IllegalStateException refus) {
            if (!refus.getMessage().contains(KEY)) {
                fautes.add("API : le refus ne nomme pas la limite : " + refus.getMessage());
            }
        }
        compter(end, avant, 0, "plafond atteint, API", fautes);

        ServerPlayer joueur = joueur(end);
        ItemStack pile = VehicleItem.stack(VEHICULE);
        joueur.setItemInHand(InteractionHand.MAIN_HAND, pile);
        avant = assemblies(end).size();
        Optional<String> refus = poser(end, joueur, pile);
        if (!refus.equals(Optional.of("axion.vehicle_item.too_many"))) {
            fautes.add("plafond atteint, objet : " + refus);
        }
        if (pile.getCount() != 1) {
            fautes.add("plafond atteint, objet : consommé");
        }
        compter(end, avant, 0, "plafond atteint, objet", fautes);

        // Une place rendue : l'API puis l'objet la prennent.
        siennes(end, autres).get(0).discard();
        avant = assemblies(end).size();
        try {
            apparaitre(end, loin);
        } catch (IllegalStateException refusApi) {
            fautes.add("une place, API : " + refusApi.getMessage());
        }
        compter(end, avant, 1, "une place, API", fautes);
        siennes(end, autres).get(0).discard();
        avant = assemblies(end).size();
        Optional<String> pose = poser(end, joueur, pile);
        if (pose.isPresent()) {
            fautes.add("une place, objet : " + pose.get());
        }
        compter(end, avant, 1, "une place, objet", fautes);

        helper.assertTrue(fautes.isEmpty(), String.join(" | ", fautes));
    }

    private static List<AxionEntity> assemblies(ServerLevel level) {
        List<AxionEntity> chargees = new ArrayList<>();
        level.getEntities(AxionEntities.ASSEMBLY.get(), entity -> true).forEach(chargees::add);
        return chargees;
    }

    /** {@return les assemblies de la dimension que cet essai a posées : toutes, sauf {@code autres}} */
    private static List<AxionEntity> siennes(ServerLevel level, Set<UUID> autres) {
        List<AxionEntity> siennes = new ArrayList<>(assemblies(level));
        siennes.removeIf(assembly -> autres.contains(assembly.getUUID()));
        return siennes;
    }

    private static void compter(ServerLevel end, long avant, long attendu, String cas, List<String> fautes) {
        long ajoutees = assemblies(end).size() - avant;
        if (ajoutees != attendu) {
            fautes.add(cas + " : " + ajoutees + " ajoutée(s) au lieu de " + attendu);
        }
    }

    /** Joue la commande dans l'End et juge ce qu'elle ajoute ; un refus doit nommer la limite. */
    private static void essaiCommande(ServerLevel end, String ligne, long attendu, String cas, List<String> fautes) {
        List<String> dit = new ArrayList<>();
        CommandSource recueil = new CommandSource() {
            @Override
            public void sendSystemMessage(Component message) {
                dit.add(message.getString());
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
        long avant = assemblies(end).size();
        end.getServer().getCommands().performPrefixedCommand(
                end.getServer().createCommandSourceStack().withSource(recueil).withLevel(end), ligne);
        compter(end, avant, attendu, cas, fautes);
        if (attendu == 0 && dit.stream().noneMatch(message -> message.contains(KEY))) {
            fautes.add(cas + " : le refus ne nomme pas la limite : " + dit);
        }
    }

    private static void apparaitre(ServerLevel end, Vec3 position) {
        AxionApi.get().assemblies().spawn(end, new DefinitionRef(new ResourceLocation(CUBE)), position,
                new Quaternionf());
    }

    /** Un joueur factice de l'End, en survie, près du point de pose. */
    private static ServerPlayer joueur(ServerLevel end) {
        UUID uuid = UUID.nameUUIDFromBytes("axion-plafond".getBytes(StandardCharsets.UTF_8));
        ServerPlayer joueur = FakePlayerFactory.get(end, new GameProfile(uuid, "plafond"));
        joueur.moveTo(VIDE.getMiddleBlockX() + 0.5, HAUTEUR, VIDE.getMiddleBlockZ() - 3.5, 0f, 45f);
        joueur.getAbilities().instabuild = false;
        joueur.getAbilities().mayBuild = true;
        return joueur;
    }

    /** {@return la clé du refus d'une pose au milieu du chunk vide, vide si elle aboutit} */
    private static Optional<String> poser(ServerLevel end, ServerPlayer joueur, ItemStack pile) {
        Vec3 point = new Vec3(VIDE.getMiddleBlockX() + 0.5, HAUTEUR, VIDE.getMiddleBlockZ() + 0.5);
        BlockHitResult dessus = new BlockHitResult(point, Direction.UP,
                BlockPos.containing(point.x, point.y - 0.5, point.z), false);
        return VehiclePlacing.place(end, joueur, pile, dessus)
                .map(message -> message.getContents() instanceof TranslatableContents contenu
                        ? contenu.getKey() : message.getString());
    }
}

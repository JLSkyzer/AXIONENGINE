package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.lifecycle.AxionRuntime;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.resources.model.BakedModel;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.CreativeModeTab;
import net.minecraft.world.item.ItemStack;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.gui.CreativeTabsScreenPage;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.util.ObfuscationReflectionHelper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le film de l'objet des véhicules (CAP-111, ADR-206, T-408), et son jugement chez le client, que les GameTests ne
 * peuvent pas faire : l'onglet « Véhicules AXION » montre les véhicules avec leurs noms et leurs icônes ; un clic droit
 * pose le buggy ; un second, sur la même place, est refusé et le dit ; un véhicule ajouté au dossier du mod apparaît
 * dans l'onglet ouvert après {@code /axion dev reload}.
 *
 * <p>Inerte sans {@code -Daxion.film=objet} ({@code ./gradlew runFilmObjet}) ; contenu de développement, jamais
 * empaqueté. Le bilan va dans {@code axion-film/termine.json}, que {@code tools/film/encoder.py} lit.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDeLObjet {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");

    private static final boolean ACTIF = "objet".equals(System.getProperty("axion.film"));

    private static final String DOSSIER = System.getProperty("axion.essai.devcontent");

    private static final String MONDE = "axion-film-objet";

    private static final String BUGGY = "axion:example/buggy";
    private static final String LUGE = "axion:example/jet_sled";

    /** Le véhicule ajouté pendant le film : entre les exemples et les essais, donc visible au premier rang. */
    private static final String AJOUTE = "axion:film/camionnette";
    private static final String FICHIER_AJOUTE = "axion/definitions/film/camionnette.json";

    private enum Phase { TITRE, MONDE, ATTENTE, ONGLET, POSE, REFUS, AJOUT, FIN }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static int geste;
    private static Tournage tournage;
    private static String legende = "";
    private static String valeurs = "";
    private static final StringBuilder FAUTES = new StringBuilder();
    private static volatile int assemblies = -1;
    private static volatile boolean pret;

    private FilmDeLObjet() {}

    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerLObjet(TickEvent.RenderTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END || tournage == null || phase == Phase.FIN) {
            return;
        }
        if (tournage.imageAttendue()) {
            tournage.capturer(Minecraft.getInstance().getMainRenderTarget(), legende, valeurs,
                    String.format(Locale.ROOT, "%.1f s", (System.nanoTime() - tournage.debut()) / 1e9));
        }
    }

    @SubscribeEvent
    public static void jouerLeFilmDeLObjet(TickEvent.ClientTickEvent event) {
        if (!ACTIF || event.phase != TickEvent.Phase.END) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        switch (phase) {
            case TITRE -> {
                if (minecraft.getOverlay() == null && minecraft.level == null && minecraft.screen != null) {
                    Tournage.reglerLesOptions(minecraft);
                    // Ce film montre la barre d'objets, le nom de la pile et le message de refus.
                    minecraft.options.hideGui = false;
                    Tournage.creerLeMonde(minecraft, MONDE);
                    passer(Phase.MONDE);
                }
            }
            case MONDE -> {
                MinecraftServer serveur = minecraft.getSingleplayerServer();
                if (minecraft.player != null && serveur != null && serveur.isReady() && ecoule(3)) {
                    serveur.execute(() -> preparer(serveur));
                    passer(Phase.ATTENTE);
                } else if (ecoule(120)) {
                    terminer(minecraft, "le monde ne s'est pas ouvert");
                }
            }
            case ATTENTE -> {
                MinecraftServer serveur = minecraft.getSingleplayerServer();
                if (pret && ecoule(3)) {
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE — CAP-111");
                    legende = "Onglet créatif « Véhicules AXION » : chaque véhicule chargé y est";
                    passer(Phase.ONGLET);
                } else if (ecoule(60)) {
                    terminer(minecraft, "le buggy n'a pas compilé en 60 s");
                } else {
                    serveur.execute(() -> {
                        AxionRuntime runtime = RuntimeAccess.get();
                        pret = runtime.compiledDefinition(BUGGY).isPresent();
                    });
                }
            }
            case ONGLET -> {
                if (geste == 0 && ecoule(1)) {
                    ouvrirLOnglet(minecraft);
                    geste++;
                } else if (geste == 1 && ecoule(3)) {
                    jugerLOnglet(minecraft);
                    geste++;
                } else if (ecoule(5)) {
                    minecraft.setScreen(null);
                    MinecraftServer serveur = minecraft.getSingleplayerServer();
                    serveur.execute(() -> donner(serveur));
                    legende = "Clic droit : le véhicule se pose là où l'on vise, tourné comme le joueur";
                    passer(Phase.POSE);
                }
            }
            case POSE -> {
                if (geste == 0 && ecoule(2)) {
                    minecraft.gameMode.useItem(minecraft.player, InteractionHand.MAIN_HAND);
                    geste++;
                } else if (geste == 1 && ecoule(4)) {
                    compter(minecraft);
                    geste++;
                } else if (ecoule(5)) {
                    exiger(assemblies == 1, "après le premier clic : " + assemblies + " assembly");
                    valeurs = "assemblies : " + assemblies;
                    legende = "Un second clic sur la même place : refusé, et la raison s'affiche";
                    passer(Phase.REFUS);
                }
            }
            case REFUS -> {
                if (geste == 0 && ecoule(1)) {
                    minecraft.gameMode.useItem(minecraft.player, InteractionHand.MAIN_HAND);
                    geste++;
                } else if (geste == 1 && ecoule(2)) {
                    compter(minecraft);
                    geste++;
                } else if (ecoule(4)) {
                    exiger(assemblies == 1, "après le second clic : " + assemblies + " assembly");
                    valeurs = "assemblies : " + assemblies;
                    legende = "Un véhicule ajouté au mod, /axion dev reload : l'onglet ouvert le montre";
                    ouvrirLOnglet(minecraft);
                    passer(Phase.AJOUT);
                }
            }
            case AJOUT -> {
                if (geste == 0 && ecoule(2)) {
                    exiger(!montre(minecraft, AJOUTE), "le véhicule est déjà là avant son ajout");
                    MinecraftServer serveur = minecraft.getSingleplayerServer();
                    serveur.execute(() -> ajouter(serveur));
                    geste++;
                } else if (geste == 1 && ecoule(6)) {
                    exiger(montre(minecraft, AJOUTE), "l'onglet ouvert ne montre pas le véhicule ajouté");
                    valeurs = "onglet : " + AxionItems.catalog().entries().size() + " véhicules";
                    geste++;
                } else if (ecoule(9)) {
                    MinecraftServer serveur = minecraft.getSingleplayerServer();
                    serveur.execute(() -> retirer(serveur));
                    minecraft.setScreen(null);
                    terminer(minecraft, null);
                }
            }
            case FIN -> { }
        }
    }

    /** Sur le thread du serveur : midi, le joueur au sol qui regarde devant lui, l'inventaire vide. */
    private static void preparer(MinecraftServer serveur) {
        AuthoritativeThread.require();
        ServerLevel monde = serveur.overworld();
        monde.setDayTime(6000);
        ServerPlayer joueur = serveur.getPlayerList().getPlayers().get(0);
        joueur.getInventory().clearContent();
        joueur.teleportTo(monde, 0.5, -60.0, 0.5, 0f, 28f);
    }

    /** Sur le thread du serveur : la pile du buggy dans la main. */
    private static void donner(MinecraftServer serveur) {
        AuthoritativeThread.require();
        ServerPlayer joueur = serveur.getPlayerList().getPlayers().get(0);
        joueur.getInventory().setItem(joueur.getInventory().selected, VehicleItem.stack(BUGGY));
    }

    private static void compter(Minecraft minecraft) {
        MinecraftServer serveur = minecraft.getSingleplayerServer();
        serveur.execute(() -> {
            AuthoritativeThread.require();
            assemblies = serveur.overworld().getEntities(AxionEntities.ASSEMBLY.get(), entite -> true).size();
        });
    }

    private static void ouvrirLOnglet(Minecraft minecraft) {
        CreativeModeInventoryScreen ecran = new CreativeModeInventoryScreen(minecraft.player,
                minecraft.level.enabledFeatures(), false);
        minecraft.setScreen(ecran);
        CreativeModeTab onglet = AxionItems.VEHICLES.get();
        List<CreativeTabsScreenPage> pages = ObfuscationReflectionHelper.getPrivateValue(
                CreativeModeInventoryScreen.class, ecran, "pages");
        pages.stream().filter(page -> page.getVisibleTabs().contains(onglet)).findFirst()
                .ifPresent(ecran::setCurrentPage);
        try {
            ObfuscationReflectionHelper
                    .findMethod(CreativeModeInventoryScreen.class, "m_98560_", CreativeModeTab.class)
                    .invoke(ecran, onglet);
        } catch (ReflectiveOperationException faute) {
            throw new IllegalStateException(faute);
        }
    }

    /** {@return vrai si l'écran ouvert montre la pile d'une definition} */
    private static boolean montre(Minecraft minecraft, String definition) {
        return minecraft.screen instanceof CreativeModeInventoryScreen ecran && ecran.getMenu().items.stream()
                .anyMatch(pile -> VehicleItem.definition(pile).filter(definition::equals).isPresent());
    }

    /** Chez le client : les véhicules d'exemple à l'écran, leurs noms traduits, l'icône du buggy. */
    private static void jugerLOnglet(Minecraft minecraft) {
        exiger(montre(minecraft, BUGGY) && montre(minecraft, LUGE), "l'onglet ne montre pas les exemples");
        ItemStack buggy = VehicleItem.stack(BUGGY);
        ItemStack luge = VehicleItem.stack(LUGE);
        String nomBuggy = buggy.getHoverName().getString();
        String nomLuge = luge.getHoverName().getString();
        exiger(nomBuggy.equals("Buggy d'exemple") && nomLuge.equals("Luge à réaction d'exemple"),
                "noms : " + nomBuggy + " ; " + nomLuge);
        BakedModel iconeBuggy = minecraft.getItemRenderer().getModel(buggy, minecraft.level, minecraft.player, 0);
        BakedModel iconeLuge = minecraft.getItemRenderer().getModel(luge, minecraft.level, minecraft.player, 0);
        BakedModel manquant = minecraft.getModelManager().getMissingModel();
        exiger(iconeBuggy != iconeLuge && iconeBuggy != manquant && iconeLuge != manquant,
                "icônes : celle du buggy est celle d'AXION, ou un modèle manque");
        exiger(!iconeLuge.getParticleIcon().contents().name().getPath().contains("missingno"),
                "texture de l'icône d'AXION absente");
        exiger(iconeBuggy.getParticleIcon().contents().name().getPath().equals("item/example_buggy"),
                "texture de l'icône du buggy : " + iconeBuggy.getParticleIcon().contents().name());
        valeurs = nomBuggy + "  ·  " + nomLuge;
        LOGGER.info("[film] onglet : {} véhicules ; {} ; {}", AxionItems.catalog().entries().size(), nomBuggy,
                nomLuge);
    }

    /** Sur le thread du serveur : une definition ajoutée au dossier du mod, puis le rechargement. */
    private static void ajouter(MinecraftServer serveur) {
        try {
            Path fichier = Path.of(DOSSIER).resolve(FICHIER_AJOUTE);
            Files.createDirectories(fichier.getParent());
            Files.writeString(fichier, "{\"schema\": 13, \"asset\": \"axion:models/example/buggy.glb\","
                    + " \"kind\": \"vehicle\"}", StandardCharsets.UTF_8);
        } catch (IOException faute) {
            throw new UncheckedIOException(faute);
        }
        serveur.getCommands().performPrefixedCommand(serveur.createCommandSourceStack(), "axion dev reload");
    }

    private static void retirer(MinecraftServer serveur) {
        try {
            Files.deleteIfExists(Path.of(DOSSIER).resolve(FICHIER_AJOUTE));
        } catch (IOException faute) {
            throw new UncheckedIOException(faute);
        }
        serveur.getCommands().performPrefixedCommand(serveur.createCommandSourceStack(), "axion dev reload");
    }

    private static void exiger(boolean vrai, String motif) {
        if (!vrai) {
            LOGGER.error("[film] {}", motif);
            FAUTES.append(FAUTES.length() == 0 ? "" : " ; ").append(motif);
        }
    }

    private static void passer(Phase suivante) {
        phase = suivante;
        debutPhase = System.nanoTime();
        geste = 0;
    }

    private static boolean ecoule(double secondes) {
        return System.nanoTime() - debutPhase >= secondes * 1e9;
    }

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    private static void terminer(Minecraft minecraft, String motif) {
        passer(Phase.FIN);
        if (motif != null) {
            exiger(false, motif);
        }
        if (tournage != null) {
            String ecriture = tournage.fermer();
            if (ecriture != null) {
                exiger(false, ecriture);
            }
        }
        String bilan = String.format(Locale.ROOT, "{\"images\": %d, \"uniques\": %d, \"echec\": %s}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                FAUTES.length() == 0 ? "null" : "\"" + FAUTES.toString().replace('"', '\'') + "\"");
        try {
            Files.createDirectories(dossier(minecraft));
            Files.writeString(dossier(minecraft).resolve("termine.json"), bilan, StandardCharsets.UTF_8);
        } catch (IOException faute) {
            LOGGER.error("bilan non écrit", faute);
        }
        LOGGER.info("[film] bilan : {}", bilan.trim());
        minecraft.stop();
    }
}

package dev.axion.forge;

import dev.axion.AxionMod;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.ScreenEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * CAP-33, l'essai à deux clients de la reliure (ADR-175 D5) : pendant que le conducteur de l'essai de la prédiction roule
 * et que le serveur recharge les definitions, un second client le regarde en spectateur. Il juge que le véhicule vu prend
 * la definition nouvelle, n'est jamais dessiné en boîte de repli, et ne saute pas à l'écran. Inerte sans
 * {@code -Daxion.essai.regard} ; contenu de développement, jamais empaqueté (R-1790).
 */
public final class RegardDeReliure {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION essai");

    private static final boolean ACTIF = Boolean.getBoolean("axion.essai.regard");
    private static final String ADRESSE = "127.0.0.1:25599";
    private static final String ORIGINALE = "axion:test/vehicule";
    private static final String REMPLACEE = "axion:test/vehicule_remplace";
    /** Les ticks regardés après la reliure vue, et ceux laissés pour la voir une fois en jeu. */
    private static final int APRES = 60;
    private static final int ATTENTE_MAX = 6000;
    /** Les images au moins relevées après la reliure, et le plus grand déplacement dessiné d'une image à l'autre. */
    private static final int IMAGES_MIN = 30;
    private static final double SAUT_MAX = 1.0;

    private RegardDeReliure() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /** Le client qui regarde. */
    @Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static final class Client {

        private static boolean connecte;
        private static boolean fini;
        private static int ticks;
        /** Le véhicule du conducteur, par son identifiant réseau ; -1 avant de l'avoir vu. */
        private static int suivi = -1;
        private static boolean vuOriginal;
        private static int reliureVue = -1;
        private static int images;
        private static int boites;
        private static double saut;
        private static double parcours;
        private static Vec3 dessineAvant;

        private Client() {}

        /** @param event le tick du client qui regarde */
        @SubscribeEvent
        public static void regarderLaReliure(TickEvent.ClientTickEvent event) {
            if (!ACTIF || fini || event.phase != TickEvent.Phase.END) {
                return;
            }
            Minecraft minecraft = Minecraft.getInstance();
            if (!connecte) {
                if (minecraft.getOverlay() == null && minecraft.screen instanceof TitleScreen titre) {
                    connecte = true;
                    minecraft.options.hideGui = true;
                    minecraft.options.tutorialStep = net.minecraft.client.tutorial.TutorialSteps.NONE;
                    ConnectScreen.startConnecting(titre, minecraft, ServerAddress.parseString(ADRESSE),
                            new ServerData("essai-regard", ADRESSE, false), false);
                }
                return;
            }
            if (minecraft.player == null || minecraft.level == null) {
                return;
            }
            ticks++;
            if (suivi < 0) {
                for (Player autre : minecraft.level.players()) {
                    if (autre != minecraft.player && autre.getVehicle() instanceof AxionEntity v) {
                        suivi = v.getId();
                        LOGGER.info("[regard] le conducteur roule dans l'assembly {}", suivi);
                    }
                }
            }
            if (suivi >= 0 && minecraft.level.getEntity(suivi) instanceof AxionEntity vehicule) {
                String definition = vehicule.definitionId();
                vuOriginal |= ORIGINALE.equals(definition);
                if (reliureVue < 0 && REMPLACEE.equals(definition)) {
                    reliureVue = ticks;
                    LOGGER.info("[regard] la definition nouvelle est vue au tick {}", ticks);
                }
            }
            if (reliureVue >= 0 && ticks - reliureVue >= APRES) {
                terminer(minecraft, null);
            } else if (ticks > ATTENTE_MAX) {
                terminer(minecraft, "aucune reliure vue en " + ATTENTE_MAX / 20 + " s");
            }
        }

        /** @param event la fin d'une image : où le véhicule suivi est dessiné, et s'il l'est en boîte */
        @SubscribeEvent
        public static void regarderLImage(TickEvent.RenderTickEvent event) {
            Minecraft minecraft = Minecraft.getInstance();
            if (!ACTIF || fini || suivi < 0 || event.phase != TickEvent.Phase.END || minecraft.level == null) {
                return;
            }
            Entity entite = minecraft.level.getEntity(suivi);
            if (!(entite instanceof AxionEntity vehicule)) {
                return;
            }
            AxionEntity.RenderPose pose = vehicule.renderPose(event.renderTickTime);
            Vec3 ici = new Vec3(pose.x(), pose.y(), pose.z());
            if (dessineAvant != null) {
                saut = Math.max(saut, ici.distanceTo(dessineAvant));
                if (reliureVue >= 0) {
                    parcours += ici.distanceTo(dessineAvant);
                }
            }
            dessineAvant = ici;
            if (reliureVue >= 0) {
                dev.axion.forge.client.AxionRenderPass.FrameStats image =
                        dev.axion.forge.client.AxionRenderPass.lastFrame();
                images++;
                if (image.withAsset() < image.assemblies()) {
                    boites++;
                }
            }
        }

        /** @param event l'écran qui s'ouvre : le serveur parti avant la fin fait juger sur ce qui a été vu */
        @SubscribeEvent
        public static void deconnexionDuRegard(ScreenEvent.Opening event) {
            if (ACTIF && !fini && connecte && event.getNewScreen() instanceof DisconnectedScreen ecran) {
                terminer(Minecraft.getInstance(), reliureVue >= 0 ? null
                        : "déconnecté : " + EssaiAddonsExiges.Client.raison(ecran).getString());
            }
        }

        private static void terminer(Minecraft minecraft, String faute) {
            fini = true;
            boolean juste = faute == null && vuOriginal && reliureVue >= 0 && images >= IMAGES_MIN && boites == 0
                    && saut <= SAUT_MAX;
            String ligne = String.format(Locale.ROOT, "RELIURE_VUE : %s — %sd'abord %s, la definition nouvelle au tick %d,"
                    + " %d image(s) depuis (au moins %d), dont %d en boîte de repli (aucune), saut dessiné %.3f m au plus"
                    + " d'une image à l'autre (au plus %.1f), %.1f m parcourus depuis", juste ? "réussi" : "ÉCHOUÉ",
                    faute == null ? "" : faute + " ; ", vuOriginal ? "vu sur l'ancienne" : "jamais vu sur l'ancienne",
                    reliureVue, images, IMAGES_MIN, boites, saut, SAUT_MAX, parcours);
            LOGGER.info("[regard] {}", ligne);
            try {
                Files.write(minecraft.gameDirectory.toPath().resolve("rapport-regard.txt"), List.of(ligne),
                        StandardCharsets.UTF_8);
            } catch (IOException echec) {
                LOGGER.error("[regard] rapport non écrit : {}", echec.toString());
            }
            if (minecraft.level != null) {
                minecraft.level.disconnect();
            }
            minecraft.stop();
        }
    }
}

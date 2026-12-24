package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.seat.OccupantTilt;
import dev.axion.seat.SeatPlacement;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.client.event.RenderLivingEvent;
import net.minecraftforge.common.MinecraftForge;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.joml.Matrix4d;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * ADR-209, tranche 7 : ce qu'un client dessine d'un joueur debout dans un véhicule qui boucle ({@link EssaiPorteur} sous
 * {@code AXION_ESSAI_PORTEUR_BOUCLE=1}), relevé à chaque image sur les matrices du rendu : l'azimut de son corps dans son
 * siège, et de combien il y tourne d'une image à l'autre. À côté, ce que donnerait le même dessin tiré du seul lacet monde
 * reçu : c'est ce saut qui prouve que l'image d'un pôle a bien été vue. Le verdict est dans {@code rapport-boucle.txt}, chez
 * chaque client. Inerte sans {@code -Daxion.essai.boucle} ; contenu de développement.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class JugeDeLaBoucle {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION essai");

    /** La vue du joueur debout : {@code horizon} ou {@code solidaire} ; vide, l'essai ne boucle pas. */
    static final String VUE = System.getProperty("axion.essai.boucle", "");
    static final boolean ACTIF = !VUE.isEmpty();
    /** Le joueur debout tourne la tête d'autant dans son siège : son corps la suit au-delà de 50°. */
    static final float REGARD = 70f;
    private static final double AZIMUT = REGARD - 50.0;
    /** De combien l'azimut vu peut s'écarter de celui du joueur : un pas d'octet, 1,4°, et l'arrondi de la souris. */
    private static final double AZIMUT_TOLERANCE = 3.0;
    /** De combien le corps peut tourner dans son siège en une image. */
    private static final double SAUT_MAX = 3.0;
    /** De combien le dessin tiré du lacet monde tourne au moins au pôle : sans cela, l'essai n'a rien éprouvé. */
    private static final double TEMOIN_MIN = 90.0;
    private static final int IMAGES_MIN = 200;
    /** Le véhicule boucle dès que son plancher penche de plus de tant de degrés. */
    private static final double PENCHE = 5.0;

    private static boolean inscrit;
    private static Matrix4d avantAxion;
    private static Quaternionf corpsAvant;
    private static Quaternionf temoinAvant;
    private static int images;
    private static double saut;
    private static double temoin;
    private static double ecart;

    private JugeDeLaBoucle() {}

    /** @param event avant le dessin, et avant qu'AXION ne tourne la matrice */
    @SubscribeEvent(priority = EventPriority.HIGHEST)
    public static void avantLeCorps(RenderLivingEvent.Pre<?, ?> event) {
        if (ACTIF && !inscrit) {
            // Même priorité que celui d'AXION, inscrit après lui : il passe après. À Post, il serait trop tard : pour écrire
            // le nom droit, AXION a déjà remplacé l'inclinaison de la matrice.
            inscrit = true;
            MinecraftForge.EVENT_BUS.addListener(EventPriority.LOWEST, false, RenderLivingEvent.Pre.class,
                    JugeDeLaBoucle::apresAxion);
        }
        avantAxion = ACTIF && event.getEntity() instanceof Player joueur && joueur.getVehicle() instanceof AxionEntity
                ? new Matrix4d(event.getPoseStack().last().pose()) : null;
    }

    /** @param event la matrice telle qu'AXION l'a tournée, juste avant que Minecraft ne dessine */
    private static void apresAxion(RenderLivingEvent.Pre<?, ?> event) {
        if (avantAxion == null || !(event.getEntity() instanceof Player joueur)
                || !(joueur.getVehicle() instanceof AxionEntity vehicule)) {
            return;
        }
        float partiel = event.getPartialTick();
        SeatPlacement.Pose pose = vehicule.seatPoseAt(vehicule.seatOf(joueur), vehicule.renderPose(partiel));
        if (pose == null) {
            return;
        }
        float[] q = pose.rotation();
        Quaternionf siege = new Quaternionf(q[0], q[1], q[2], q[3]);
        if (images == 0 && degres(siege.transform(new Vector3f(0f, 1f, 0f)).angle(new Vector3f(0f, 1f, 0f))) < PENCHE) {
            return;
        }
        Quaternionf versLeSiege = siege.conjugate(new Quaternionf());
        // Le demi-tour et le lacet du corps, que Minecraft pose lui-même (LivingEntityRenderer.setupRotations).
        Quaternionf minecraft = new Quaternionf().rotationY((float) Math.toRadians(
                180f - Mth.rotLerp(partiel, joueur.yBodyRotO, joueur.yBodyRot)));
        Quaternionf corps = new Quaternionf(versLeSiege).mul(new Quaternionf().setFromUnnormalized(
                avantAxion.invert(new Matrix4d()).mul(new Matrix4d(event.getPoseStack().last().pose())))).mul(minecraft);
        float[] droit = OccupantTilt.of(q);
        Quaternionf duMonde = new Quaternionf(versLeSiege)
                .mul(new Quaternionf(droit[0], droit[1], droit[2], droit[3])).mul(minecraft);
        if (corpsAvant != null) {
            double tourne = entre(corpsAvant, corps);
            if (tourne > SAUT_MAX) {
                LOGGER.info(String.format(Locale.ROOT, "[boucle] image %d : le corps tourne de %.1f° dans son siège ; azimut"
                        + " reçu %.1f°, lacet du siège %.1f°, du corps %.1f° -> %.1f°", images, tourne,
                        vehicule.standingAzimuth(vehicule.seatOf(joueur)), SeatPlacement.yaw(q), joueur.yBodyRotO,
                        joueur.yBodyRot));
            }
            saut = Math.max(saut, tourne);
            temoin = Math.max(temoin, entre(temoinAvant, duMonde));
        }
        corpsAvant = corps;
        temoinAvant = duMonde;
        Vector3f devant = corps.transform(new Vector3f(0f, 0f, -1f));
        ecart = Math.max(ecart, Math.abs(Mth.wrapDegrees(degres(Math.atan2(devant.x, -devant.z)) - AZIMUT)));
        if (++images % 50 == 0) {
            ecrire();
        }
    }

    /** {@return ce que l'image montre, pour la légende du film} */
    static String legende() {
        return String.format(Locale.ROOT, "le corps a tourné dans son siège de %.1f° au plus en une image ; le lacet monde"
                + " seul l'aurait tourné de %.0f°", saut, temoin);
    }

    private static void ecrire() {
        boolean juste = images >= IMAGES_MIN && temoin >= TEMOIN_MIN && saut <= SAUT_MAX && ecart <= AZIMUT_TOLERANCE;
        String ligne = String.format(Locale.ROOT, "%s : vue %s, %d images de boucle, le corps tourne dans son siège de %.2f° au"
                + " plus en une image (au plus %.1f), à %.2f° au plus de son azimut (au plus %.1f) ; du lacet monde seul, il"
                + " aurait tourné de %.1f° (au moins %.0f)%n", juste ? "VERT" : "ROUGE", VUE, images, saut, SAUT_MAX, ecart,
                AZIMUT_TOLERANCE, temoin, TEMOIN_MIN);
        try {
            Files.writeString(Minecraft.getInstance().gameDirectory.toPath().resolve("rapport-boucle.txt"), ligne,
                    StandardCharsets.UTF_8);
        } catch (IOException echec) {
            LOGGER.error("[boucle] rapport non écrit : {}", echec.toString());
        }
    }

    private static double degres(double radians) {
        return Math.toDegrees(radians);
    }

    private static double entre(Quaternionf a, Quaternionf b) {
        return degres(2 * Math.acos(Math.min(1.0, Math.abs((double) a.dot(b)))));
    }
}

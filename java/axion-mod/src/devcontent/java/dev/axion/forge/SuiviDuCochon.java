package dev.axion.forge;

import dev.axion.net.CarriedTrack;
import dev.axion.physics.BodyFrame;
import java.util.Locale;
import net.minecraft.client.Minecraft;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.animal.Pig;

/**
 * CAP-14 : le cochon qu'une assembly porte, tel qu'un client le dessine — sa place dans le repère du corps qui le porte,
 * image par image. Un proxy resté à sa place du tick, ou un transport qui ne suivrait pas le corps dessiné, y laisse une
 * dérive. Contenu de développement, jamais empaqueté (R-1790). Thread du client seul.
 */
final class SuiviDuCochon {

    /** La dérive dessinée au plus, en blocs : celle des joueurs portés (ADR-184). */
    private static final double DERIVE_MAX = 0.35;
    /** Les images au moins relevées, et la part des ticks où le cochon doit être listé porté. */
    private static final int IMAGES_MIN = 100;
    private static final double LISTE_MIN = 0.9;

    private double[] depart;
    private double derive;
    private int corps = -1;
    private int images;
    private int ticks;
    private int listes;

    /** Un tick relevé : le cochon est-il dans la liste des portés de son assembly ? */
    void tick(Minecraft minecraft) {
        ticks++;
        if (porteur(minecraft) != null) {
            listes++;
        }
    }

    /**
     * Une image dessinée : la place du cochon dans le corps dessiné.
     *
     * @param minecraft le client
     * @param partialTick la fraction du tick de l'image
     */
    void image(Minecraft minecraft, float partialTick) {
        Porte porte = porteur(minecraft);
        if (porte == null) {
            return;
        }
        double[] poses = porte.assembly().framePoses(porte.assembly().renderPose(partialTick));
        if (poses == null) {
            return;
        }
        Entity cochon = porte.cochon();
        double[] place = BodyFrame.toLocal(poses, porte.body(), cochon.getX(), cochon.getY(), cochon.getZ());
        if (depart == null || corps != porte.body()) {
            depart = place;
            corps = porte.body();
        }
        images++;
        derive = Math.max(derive, Math.sqrt(Math.pow(place[0] - depart[0], 2) + Math.pow(place[1] - depart[1], 2)
                + Math.pow(place[2] - depart[2], 2)));
    }

    /** {@return la ligne de verdict, {@code MOB : VERT} ou {@code MOB : ROUGE}} */
    String verdict() {
        boolean vert = images >= IMAGES_MIN && derive <= DERIVE_MAX && listes >= LISTE_MIN * ticks;
        return String.format(Locale.ROOT, "MOB : %s — cochon porté listé %d ticks sur %d (au moins %.0f %%), vu sur %d"
                + " images (au moins %d), dérive dessinée %.3f bloc au plus (au plus %.2f)", vert ? "VERT" : "ROUGE",
                listes, ticks, LISTE_MIN * 100, images, IMAGES_MIN, derive, DERIVE_MAX);
    }

    private record Porte(AxionEntity assembly, Pig cochon, int body) {}

    /** Le cochon qu'un instantané liste porté, et l'assembly qui le porte ; {@code null} sans. */
    private static Porte porteur(Minecraft minecraft) {
        if (minecraft.level == null) {
            return null;
        }
        long maintenant = System.nanoTime();
        for (Entity entite : minecraft.level.entitiesForRendering()) {
            if (!(entite instanceof AxionEntity assembly)) {
                continue;
            }
            for (var porte : assembly.carriedAt(maintenant).entrySet()) {
                CarriedTrack.Place place = porte.getValue();
                if (minecraft.level.getEntity(porte.getKey()) instanceof Pig cochon) {
                    return new Porte(assembly, cochon, place.body());
                }
            }
        }
        return null;
    }
}

package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.definition.DamageSources;
import net.minecraft.world.phys.Vec3;
import org.junit.jupiter.api.Test;

/**
 * T-1379 (ADR-236, R-705, 13.2) : le centre d'une explosion de Minecraft que l'assembly reçoit, et la portée qu'on en retrouve.
 * Une explosion sans entité source n'a pas de position dans sa {@code DamageSource} : prendre le centre de la boîte de
 * l'assembly met la distance à zéro, et la portée retrouvée des dégâts passe sous la taille de l'assembly.
 */
class DamageIntakeTest {

    private static final Vec3 BOITE = new Vec3(4.5, 2.5, 4.5);
    private static final Vec3 ANNONCE = new Vec3(4.5, 2.5, 6.5);
    private static final Vec3 SOURCE = new Vec3(9.0, 2.5, 6.5);

    @Test
    void lExplosionSansSourceUtiliseLeCentreQueMinecraftAAnnonce() {
        assertSame(ANNONCE, DamageIntake.explosionCenter(null, ANNONCE, BOITE));
    }

    @Test
    void uneSourceQuiAUnePositionLaDonneEtLeCentreDeLaBoiteNEstQueLeDernierRecours() {
        assertSame(SOURCE, DamageIntake.explosionCenter(SOURCE, ANNONCE, BOITE));
        assertSame(BOITE, DamageIntake.explosionCenter(null, null, BOITE));
    }

    /**
     * Les dégâts d'une explosion de rayon 3 à 2,06 bloc de l'assembly : 10 points quand elle en voit la moitié. Au vrai centre,
     * la portée retrouvée dépasse la distance, et l'énergie est celle de l'explosion ; au centre de la boîte (distance nulle),
     * et sans l'exposition, elle tombe à 1,3 bloc, sous la moitié de la longueur de l'assembly : aucune pièce n'est atteinte.
     */
    @Test
    void laPorteeRetrouveeAvecLeVraiCentreAtteintLAssembly() {
        double distance = ANNONCE.distanceTo(new Vec3(4.5, 2.0, 4.5));
        float vraie = DamageSources.explosionDiameter(distance, 10.0, 0.5);
        assertTrue(vraie > 5.0f, "portée " + vraie);
        float pretendue = DamageSources.explosionDiameter(0.0, 10.0);
        assertTrue(pretendue < 2.0f, "portée " + pretendue);
    }
}

package dev.axion.forge;

import dev.axion.entity.FollowBlock;
import dev.axion.seat.SeatPlacement;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestAssertException;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * ADR-242 (CAP-124, R-941, R-1053, R-1100) : ce qui est monté sur la tôle la suit. Un véhicule de {@code test/vehicule_tole}
 * déclare deux pièces déformables (le châssis et la carrosserie, en tôle creuse) et laisse ce que la déformation change à la
 * conduite à son défaut : les roues suivent, la traînée monte de 1,5 par mètre jusqu'à 1.
 *
 * <p>Ces essais se compilent avec le lot ; ils n'ont pas été joués à la livraison du chantier 9, qui ne lance pas le jeu. Ils
 * dépendent de ce que le dommage de Minecraft atteigne le champ de la pièce frappée : ce que la recette de M6 vérifie. Ce que le
 * natif en fait est jugé sans le jeu (T-1485 à T-1493).
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class SuitLaToleGameTests {

    /** Le dessus de la dalle du gabarit {@code plancher}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    /**
     * L'énergie d'une collision de route, en joules : un véhicule de 1,5 t à 20 m/s. En dessous, une tôle de 2 mm ne garde rien :
     * le champ ne retient que des déplacements d'un demi-pas au moins (4 mm), et les 20 kJ d'un coup de {@code hurt} ordinaire
     * (200 points) en restent à des fractions de pas, jamais assez pour déplacer un node (T-1499).
     */
    private static final float COLLISION = 3.0e5f;

    /** Les points de dégât qui valent {@link #COLLISION} d'un coup, à 100 J le point sans profil. */
    private static final float DEGATS = COLLISION / 100f;

    /** Le {@code ImpactFlag.BLUNT} des coups de l'API : un contact large, qui enfonce. */
    private static final int BLUNT = 1 << 1;

    /** L'origine {@code api} des coups que {@code Entity.hurt} ne porte pas. */
    private static final int ORIGINE_API = 4;

    /** Les roues du véhicule d'essai. */
    private static final int ROUES = 4;

    /** Le désalignement au-delà duquel une roue est grippée, par défaut (m) ; {@code vehicle.max_suspension_misalignment}. */
    private static final double LIMITE_ROUE = 0.15;

    private SuitLaToleGameTests() {}

    /** {@return le plus grand décalage, en mètres, d'un node qui suit la tôle} */
    private static double plusGrandDecalage(AxionEntity assembly) {
        float[] offsets = assembly.follow().offsets();
        double plus = 0.0;
        for (int i = 0; i + 2 < offsets.length; i += 3) {
            plus = Math.max(plus, Math.sqrt(offsets[i] * offsets[i] + offsets[i + 1] * offsets[i + 1]
                    + offsets[i + 2] * offsets[i + 2]));
        }
        return plus;
    }

    /** Frappe l'assembly d'un coup ordinaire de {@code Entity.hurt} (R-705) : au milieu de sa boîte, sans type particulier. */
    private static void frapper(GameTestHelper helper, AxionEntity assembly) {
        assembly.hurt(helper.getLevel().damageSources().generic(), DEGATS);
    }

    /**
     * Frappe la tôle juste au-dessus du volant, comme le ferait un impact de l'API (ADR-243). Un coup de {@code hurt} tombe au
     * milieu de la boîte, sur la surface du collider qui en est la plus proche : à plus de 30 cm de ce qui est monté sur la tôle,
     * qu'un creux de 12 cm de rayon n'atteint jamais. Le natif pose le point sur le collider le plus proche, la région est
     * celle de sa pièce.
     */
    private static void frapperLeVolant(AxionEntity assembly) {
        int volant = assembly.assetNodeNames().indexOf("volant");
        SeatPlacement.Pose pose = assembly.nodePose(volant);
        if (pose == null) {
            throw new GameTestAssertException("le volant n'a pas de pose : " + volant);
        }
        assembly.queueHit(new DamageIntake.Hit(false, new double[] {pose.x(), pose.y() + 0.15, pose.z()},
                new float[] {0f, 1f, 0f}, COLLISION, 0f, dev.axion.physics.SimCommandStream.NO_SOURCE, ORIGINE_API, BLUNT, 0,
                "axion:api"));
    }

    /** Pose le véhicule d'essai sur la dalle et lui laisse le temps de se poser. */
    private static AxionEntity poser(GameTestHelper helper) {
        return AssembliesDeTest.poser(
                helper, "axion:test/vehicule_tole", new Vec3(4.5, DESSUS_DALLE + 0.2, 4.5), IDENTITE);
    }

    /**
     * T-950 : choc, déformation, désalignement mesurable. Un véhicule intact ne décale rien ; une fois frappé, au moins un node
     * qui suit la tôle a bougé, et le décalage est borné par ce que la région peut se déformer.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void unChocDesaligneCeQuiEstMonteSurLaTole(GameTestHelper helper) {
        AxionEntity assembly = poser(helper);
        boolean[] fait = {false};
        helper.succeedWhen(() -> {
            helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée");
            if (!fait[0]) {
                helper.assertTrue(assembly.follow().unchanged() || plusGrandDecalage(assembly) == 0.0,
                        "intacte, rien ne bouge");
                fait[0] = true;
                frapperLeVolant(assembly);
                throw new GameTestAssertException("en attente de la tôle");
            }
            double decalage = plusGrandDecalage(assembly);
            helper.assertTrue(decalage > 1e-4, "un node a suivi la tôle : " + decalage + " m");
            helper.assertTrue(decalage < 2.0, "le décalage reste borné : " + decalage + " m");
        });
    }

    /**
     * T-961 : un passage de roue enfoncé décale l'ancrage, dans la limite, puis grippe la roue. Une roue que le natif dit grippée a
     * donc un décalage au moins égal à la limite, ou sa région est rompue.
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void unPassageDeRoueEnfonceGrippeLaRoue(GameTestHelper helper) {
        AxionEntity assembly = poser(helper);
        boolean[] fait = {false};
        helper.succeedWhen(() -> {
            helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée");
            if (!fait[0]) {
                for (int roue = 0; roue < ROUES; roue++) {
                    helper.assertTrue(!assembly.wheelJammed(roue), "intacte, aucune roue n'est grippée");
                }
                fait[0] = true;
                frapperLeVolant(assembly);
                throw new GameTestAssertException("en attente de la tôle");
            }
            FollowBlock block = assembly.follow();
            helper.assertTrue(plusGrandDecalage(assembly) > 1e-4, "la tôle a bougé");
            for (int roue = 0; roue < ROUES; roue++) {
                if (assembly.wheelJammed(roue)) {
                    helper.assertTrue(plusGrandDecalage(assembly) >= LIMITE_ROUE || !block.ruptures().isEmpty(),
                            "une roue grippée l'est au-delà de " + LIMITE_ROUE + " m, ou par une région rompue");
                }
            }
        });
    }

    /**
     * T-963 : une carrosserie froissée traîne plus. Le facteur de {@code Cd·A} vaut 1 au départ, monte avec le déplacement
     * plastique moyen, et reste dans ce que la definition borne (1 + 1).
     */
    @GameTest(template = "test/plancher", timeoutTicks = 400)
    public static void uneCarrosserieFroisseeTraineDavantage(GameTestHelper helper) {
        AxionEntity assembly = poser(helper);
        boolean[] fait = {false};
        helper.succeedWhen(() -> {
            helper.assertTrue(assembly.hasPhysicalBounds(), "l'assembly est simulée");
            if (!fait[0]) {
                helper.assertTrue(assembly.follow().dragScale() == 1f, "intacte, la traînée est la sienne");
                fait[0] = true;
                frapper(helper, assembly);
                throw new GameTestAssertException("en attente de la tôle");
            }
            float echelle = assembly.follow().dragScale();
            helper.assertTrue(echelle > 1f, "la traînée a monté : " + echelle);
            helper.assertTrue(echelle <= 2f + 1e-4f, "la hausse est bornée par `max` : " + echelle);
        });
    }
}

package dev.axion.forge;

import dev.axion.api.AxionApi;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.vehicle.DriverInput;
import net.minecraft.gametest.framework.GameTest;
import net.minecraft.gametest.framework.GameTestHelper;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.gametest.GameTestHolder;
import net.minecraftforge.gametest.PrefixGameTestTemplate;

/**
 * T-1016, T-1017 (ADR-217, tranche 5 ; CAP-61, CAP-34, CAP-78) : les deux exemples chenillés se chargent, se compilent au
 * natif et font ce qu'ils démontrent.
 *
 * <ul>
 *   <li>{@code axion:example/crawler_excavator} : la machine tient sur ses galets, avance et pivote aux gaz et à la
 *       direction ; une charge posée au godet charge ses chenilles ; un item posé sur la bande d'une chenille la
 *       suit — plus vite que la machine, la bande entraîne ce qui la touche ;
 *   <li>{@code axion:example/crawler_dumper} : la benne chargée pèse sur ses galets, bascule à sa variable, et se vide de
 *       sa charge au niveau 0.
 * </ul>
 */
@GameTestHolder("axion")
@PrefixGameTestTemplate(false)
public final class ExemplesChenillesGameTests {

    /** Le dessus de la dalle du gabarit {@code plancher_16}, en coordonnées du test. */
    private static final double DESSUS_DALLE = 2.0;

    private static final float[] IDENTITE = {0f, 0f, 0f, 1f};

    private ExemplesChenillesGameTests() {}

    /** Le frein à main levé et les gaz à {@code gaz}, la direction à {@code direction}. */
    private static DriverInput conduite(double gaz, double direction) {
        return new DriverInput(gaz, 0, direction, 0, 0, 1);
    }

    /** Où sont l'item et l'engin, et ce qui porte l'item : de quoi lire un portage qui manque. */
    private static String releve(ItemEntity item, AxionEntity engin) {
        CarrySupports.Support appui = CarrySupports.of(item);
        return String.format(java.util.Locale.ROOT, "[item z=%.2f y=%.2f x=%.2f | engin z=%.2f vit=%.2f | appui %s] ",
                item.getZ(), item.getY(), item.getX(), engin.getZ(), ForgeAxionApi.view(engin).source("vehicle.speed"),
                appui == null ? "aucun" : "collider " + appui.collider() + " pilote " + appui.drive());
    }

    /** Ce que portent les deux chenilles ensemble, en newtons. */
    private static double chargeDesChenilles(AxionEntity engin) {
        Assembly vue = ForgeAxionApi.view(engin);
        return vue.source("track.gauche.load") + vue.source("track.droite.load");
    }

    /** Charge portée par chaque chenille et compression de ses galets : de quoi lire un échec de portage. */
    private static String etatDesGalets(AxionEntity engin) {
        Assembly vue = ForgeAxionApi.view(engin);
        StringBuilder sortie = new StringBuilder("y=").append(engin.getY())
                .append(" charge g/d=").append(vue.source("track.gauche.load")).append('/')
                .append(vue.source("track.droite.load")).append(" compressions");
        for (int galet = 1; galet <= 4; galet++) {
            sortie.append(' ').append(vue.source("road_wheel.galet_g" + galet + ".compression"));
        }
        return sortie.toString();
    }

    private static void poserVariable(AxionEntity engin, String nom, double valeur) {
        engin.variables().set(engin.variables().declared().indexOf(nom), valeur, "test");
    }

    /**
     * La pelleteuse chenillée : au repos sur ses galets ; 1 200 kg au godet chargent ses chenilles ; les gaz la font avancer droit, et
     * un item posé sur le dessus de sa chenille gauche, entraîné par la bande, avance plus vite qu'elle.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 900, batch = "adr217_exemples")
    public static void t993_laPelleteuseChenilleeCharge_roule_etPorteSurSaBande(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity engin = AssembliesDeTest.poser(helper, "axion:example/crawler_excavator",
                new Vec3(8.5, DESSUS_DALLE + 0.3, 13.5), IDENTITE);
        Assembly api = AxionApi.get().assemblies().byEntity(engin).orElseThrow();
        Vec3 sur = helper.absoluteVec(new Vec3(8.5 - 1.05, DESSUS_DALLE + 1.8, 13.5));
        ItemEntity item = new ItemEntity(helper.getLevel(), sur.x, sur.y, sur.z, new ItemStack(Items.STONE));
        item.setDeltaMovement(Vec3.ZERO);
        item.setNeverPickUp();
        item.setUnlimitedLifetime();
        double[] repos = new double[1];
        String[] avantCharge = {""};
        double[] charge0 = new double[1];
        StringBuilder[] traceItem = {new StringBuilder()};
        Vec3[] depart = {null};
        double[] item0 = new double[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(engin.hasPhysicalBounds() && engin.netState() != null
                        && engin.netState().bodies().size() == 4, "la pelleteuse est simulée, ses quatre corps secondaires"))
                .thenIdle(80)
                .thenExecute(() -> {
                    dev.axion.api.vehicle.VehicleControl vehicule = ForgeAxionApi.view(engin).vehicle().orElseThrow();
                    helper.assertTrue(vehicule.state().tracks().size() == 2, "deux chenilles : "
                            + vehicule.state().tracks().size());
                    for (dev.axion.api.vehicle.TrackView chenille : vehicule.state().tracks()) {
                        helper.assertTrue(chenille.onGround(), chenille.name() + " touche le sol");
                    }
                    helper.assertTrue(api.joints().names().containsAll(java.util.List.of("azimut", "fleche", "balancier",
                            "godet")), "quatre joints : " + api.joints().names());
                    // La flèche levée : bras ployé par la charge, le godet baisserait de ses 10 cm de garde au sol
                    // et poserait au sol, qui porterait la charge à la place des galets.
                    poserVariable(engin, "fleche", 0.5);
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    repos[0] = engin.getY();
                    avantCharge[0] = etatDesGalets(engin);
                    charge0[0] = chargeDesChenilles(engin);
                    ForgeAxionApi.view(engin).loads().set("godet", 1200.0);
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    // La charge se lit à ce que les chenilles portent de plus : l'engin bascule vers son godet (le galet
                    // avant s'enfonce, l'arrière se détend), de sorte que la hauteur de son origine ne dit rien.
                    double porte = chargeDesChenilles(engin) - charge0[0];
                    helper.assertTrue(porte > 0.5 * 1200.0 * 9.81, "1 200 kg au godet chargent les chenilles de " + porte
                            + " N de plus (au moins " + 0.5 * 1200.0 * 9.81 + ") ; avant : " + avantCharge[0] + " ; après : "
                            + etatDesGalets(engin));
                    double enfonce = repos[0] - engin.getY();
                    helper.assertTrue(Math.abs(enfonce) < 0.4, "sans qu'il talonne : " + enfonce + " bloc");
                    ForgeAxionApi.view(engin).loads().release("godet");
                    helper.getLevel().addFreshEntity(item);
                })
                .thenWaitUntil(() -> helper.assertTrue(CarrySupports.of(item) != null,
                        "l'item repose sur la bande : " + item.position()))
                .thenExecute(() -> {
                    depart[0] = engin.position();
                    item0[0] = item.getZ() - engin.getZ();
                    engin.drive(conduite(1.0, 0.0));
                    traceItem[0].append(releve(item, engin));
                })
                .thenIdle(10)
                .thenExecute(() -> traceItem[0].append(releve(item, engin)))
                .thenIdle(10)
                .thenExecute(() -> {
                    // Vingt ticks après le départ : la bande a porté l'item de plus d'un bloc en avant de l'engin, qui
                    // l'a ensuite laissé tomber de son bout (la bande n'est longue que de trois blocs) : la mesure se
                    // prend avant la chute.
                    traceItem[0].append(releve(item, engin));
                    double relatif = (item.getZ() - engin.getZ()) - item0[0];
                    helper.assertTrue(relatif < -0.25, "la bande entraîne l'item vers l'avant, plus vite que la machine : "
                            + relatif + " bloc par rapport à elle ; relevés " + traceItem[0]);
                    item.discard();
                })
                .thenIdle(30)
                .thenExecute(() -> {
                    double avance = depart[0].distanceTo(engin.position());
                    helper.assertTrue(avance > 1.0, "plein gaz, elle avance : " + avance + " bloc");
                    helper.assertTrue(Math.abs(engin.getX() - depart[0].x) < 0.5, "droit devant : dérive "
                            + (engin.getX() - depart[0].x));
                    engin.drive(new DriverInput(0, 0, 0, 0, 1.0, 1));
                })
                .thenSucceed();
    }

    /**
     * La benne chenillée : chargée de 3 000 kg elle s'enfonce sur ses galets ; sa variable de bascule lève la benne, qui
     * tient son angle.
     */
    @GameTest(template = "test/plancher_16", timeoutTicks = 700, batch = "adr217_exemples")
    public static void t994_laBenneChenilleeSeChargeEtBascule(GameTestHelper helper) {
        ObservateursDeTest.declarer(helper, new Vec3(8.0, DESSUS_DALLE, 8.0));
        AxionEntity engin = AssembliesDeTest.poser(helper, "axion:example/crawler_dumper",
                new Vec3(8.5, DESSUS_DALLE + 0.3, 12.5), IDENTITE);
        Assembly api = AxionApi.get().assemblies().byEntity(engin).orElseThrow();
        double[] repos = new double[1];
        helper.startSequence()
                .thenWaitUntil(() -> helper.assertTrue(engin.hasPhysicalBounds() && engin.netState() != null
                        && engin.netState().bodies().size() == 1, "la benne est simulée"))
                .thenIdle(80)
                .thenExecute(() -> {
                    repos[0] = engin.getY();
                    poserVariable(engin, "chargement", 1.0);
                })
                .thenIdle(60)
                .thenExecute(() -> {
                    double enfonce = repos[0] - engin.getY();
                    helper.assertTrue(enfonce > 0.005, "3 000 kg dans la benne l'enfoncent sur ses galets : " + enfonce);
                    double masse = engin.sources().applyAsDouble("load.benne.mass");
                    helper.assertTrue(Math.abs(masse - 3000.0) < 1.0, "la source de la charge : " + masse + " kg");
                    poserVariable(engin, "bascule", 0.8);
                })
                .thenIdle(120)
                .thenExecute(() -> {
                    double angle = api.joints().view("benne").orElseThrow().position();
                    helper.assertTrue(angle > 0.6 && angle <= 1.05, "la benne a basculé et tient : " + angle + " rad");
                    poserVariable(engin, "bascule", 0.0);
                    poserVariable(engin, "chargement", 0.0);
                })
                .thenIdle(120)
                .thenExecute(() -> {
                    double angle = api.joints().view("benne").orElseThrow().position();
                    helper.assertTrue(angle < 0.2, "elle est redescendue : " + angle + " rad");
                    helper.assertTrue(Math.abs(engin.getY() - repos[0]) < 0.02, "à vide, elle retrouve sa hauteur : "
                            + (engin.getY() - repos[0]));
                })
                .thenSucceed();
    }
}

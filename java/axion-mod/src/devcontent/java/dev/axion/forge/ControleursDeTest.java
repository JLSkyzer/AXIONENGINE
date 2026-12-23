package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.assembly.Modifier;
import dev.axion.api.assembly.Parameters;
import dev.axion.api.content.AxionContent;
import dev.axion.api.content.ContentProvider;
import dev.axion.api.vehicle.VehicleController;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.InterModComms;
import net.minecraftforge.fml.common.Mod;
import net.minecraftforge.fml.event.lifecycle.InterModEnqueueEvent;

/**
 * Les contrôleurs de véhicule du contenu de test (ADR-167 D9) : enregistrés par l'API publique, comme un addon le fait,
 * pendant la phase d'enregistrement, avant les definitions qui les nomment. Ils ne vivent qu'en développement.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.MOD)
public final class ControleursDeTest {

    /** Le couple que {@link #PROPULSION} pose sur chaque roue, en N·m. */
    static final double COUPLE_PAR_ROUE = 120.0;

    /** Le paramètre propre au mod du test, qui existe sur un véhicule dès qu'un de ses contrôleurs y est. */
    static final String GAIN = "axion:test/gain";

    /** Pousse chaque roue vers l'avant : sans {@code powertrain}, c'est tout son couple (R-1082). */
    static final VehicleController PROPULSION = (vue, sortie) -> {
        for (int roue = 0; roue < vue.wheels().size(); roue++) {
            sortie.wheelTorque(roue, COUPLE_PAR_ROUE);
        }
    };

    /** Le couple que {@link #CHENILLES} pose sur le barbotin de chaque chenille, en N·m (ADR-217 D3). */
    static final double COUPLE_PAR_CHENILLE = 600.0;

    /**
     * ADR-217 D3, D6 : lit chaque chenille de la vue typée — vitesse de la bande, glissement, compression de ses galets —
     * et pose un couple sur son barbotin, par son nom. Au client qui prédit, une lecture différente de celle du serveur
     * donnerait un autre couple : la prédiction divergerait.
     */
    static final VehicleController CHENILLES = (vue, sortie) -> {
        for (dev.axion.api.vehicle.TrackView chenille : vue.tracks()) {
            double galets = chenille.compression().values().stream().mapToDouble(Double::doubleValue).sum();
            double lu = Double.isNaN(chenille.slip()) || Double.isNaN(galets) ? 0.0
                    : 5.0 * Math.max(-1.0, Math.min(1.0, galets)) - 5.0 * Math.max(-1.0, Math.min(1.0, chenille.slip()));
            sortie.trackTorque(chenille.name(), COUPLE_PAR_CHENILLE + lu);
        }
    };

    /** Compte ses ticks dans la variable {@code compteur} — son état —, et ajoute 1 au gain pour ce tick. */
    static final VehicleController COMPTEUR = (vue, sortie) -> {
        // Attaché à un véhicule qui ne déclare pas « compteur », il ne règle que le gain : il le demande, sans rattraper
        // d'exception à chaque tick, qui le ferait couper (R-1770, ADR-167).
        if (vue.hasVariable("compteur")) {
            sortie.variable("compteur", vue.variable("compteur") + 1);
        }
        sortie.modify(GAIN, Modifier.Operation.ADD, 1);
    };

    /**
     * Lit tout ce que la vue expose — vitesse, régime, rapport, chaque roue — et en tire le couple de chaque roue (ADR-168
     * D6) : au client qui prédit, la moindre lecture différente de celle du serveur donnerait d'autres couples, et la
     * prédiction divergerait à chaque tick.
     */
    static final VehicleController REGULATEUR = (vue, sortie) -> {
        double ecart = 6.0 - vue.speed();
        double charge = vue.rpm() / 1000.0 + vue.gear();
        for (int roue = 0; roue < vue.wheels().size(); roue++) {
            dev.axion.api.vehicle.WheelView w = vue.wheels().get(roue);
            double glisse = Math.abs(w.slipLong()) + Math.abs(w.slipLat()) + w.compression() + (w.grounded() ? 0 : 1);
            sortie.wheelTorque(roue, 40 * ecart - 5 * glisse + charge + 0.1 * w.spin() + w.steer());
        }
    };

    /** Le couple qu'ajoute {@link #ADHERENCE} sur chaque roue hors de la glace, à plein gaz, en N·m. */
    private static final double COUPLE_HORS_GLACE = 80.0;

    private static final java.util.Set<String> GLACE_DITE = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * ADR-181 : lit le matériau sous chaque roue et ajoute du couple, au gaz du conducteur, aux roues hors de la glace. Au client qui prédit, un
     * matériau lu autrement que par le serveur donnerait d'autres couples. Dit au journal, une fois par fil, qu'il a lu
     * la glace — l'essai à deux processus l'y cherche des deux côtés.
     */
    static final VehicleController ADHERENCE = (vue, sortie) -> {
        for (int roue = 0; roue < vue.wheels().size(); roue++) {
            boolean glace = vue.wheels().get(roue).surface()
                    .map(materiau -> "axion:ice".equals(materiau.toString())).orElse(false);
            if (glace && GLACE_DITE.add(Thread.currentThread().getName())) {
                org.slf4j.LoggerFactory.getLogger("AXION essai").info("[adherence] glace lue sous la roue {} par {}",
                        roue, Thread.currentThread().getName());
            }
            sortie.wheelTorque(roue, glace ? 0.0 : COUPLE_HORS_GLACE * vue.input().throttle());
        }
    };

    /** Le poids du bras de {@code test/bras_tenu} autour de sa charnière, en N·m : 20 kg à un bloc. */
    static final double POIDS_DU_BRAS = 20.0 * 9.81 * 1.0;

    /**
     * ADR-204 D7 : tient le bras de {@code test/bras_tenu} à l'horizontale. Lit la position et la vitesse de la charnière
     * au début du tick et pose sur le corps {@code bras}, dans son repère, un couple autour de l'axe de la charnière :
     * son poids, plus un ressort et un amortisseur vers l'horizontale.
     */
    static final VehicleController MAINTIEN = (vue, sortie) -> {
        double angle = vue.source("joint.gond.position");
        double vitesse = vue.source("joint.gond.velocity");
        double couple = POIDS_DU_BRAS * Math.cos(angle) - 3000.0 * angle - 370.0 * vitesse;
        sortie.torque("bras", new net.minecraft.world.phys.Vec3(0.0, 0.0, couple),
                dev.axion.api.vehicle.ControllerOutput.Frame.LOCAL);
    };

    /** ADR-216 D2, T-972 : commande à 0,4 rad la charnière {@code gond} de {@code test/bras_commande}. */
    static final VehicleController COMMANDE_GOND = (vue, sortie) ->
            sortie.joint("gond", dev.axion.api.assembly.JointCommand.target(0.4));

    /**
     * ADR-204 D7 : la piste de l'essai, à l'abscisse du monde où il pose son véhicule.
     */
    private static final double AXE_DE_LA_PISTE = 8.5;

    /**
     * ADR-204 D7, l'essai à deux processus : au gaz, pousse le corps racine de côté, d'un bord à l'autre tous les huit
     * blocs parcourus, en sinusoïde, avec un rappel amorti vers l'axe de la piste, la force bornée à 320 N. Elle suit la
     * position et la vitesse lues : un client qui la calculerait sur un autre état, ou ne la poserait pas dans son monde
     * prédit, s'écarterait du serveur à chaque acquittement. Deux formes écartées le 2026-12-13 : un saut de signe
     * basculait un tick plus tôt chez l'un que chez l'autre, et l'essai jugeait ce basculement ; une sinusoïde seule
     * dérivait de sept blocs, jusqu'à l'obstacle garé de côté.
     */
    static final VehicleController ZIGZAG = (vue, sortie) -> {
        if (vue.input().throttle() > 0) {
            double[] position = vue.body().position();
            double force = 320.0 * Math.sin(2.0 * Math.PI * position[2] / 16.0)
                    + 160.0 * (AXE_DE_LA_PISTE - position[0]) - 200.0 * vue.body().velocity()[0];
            sortie.force(null, new net.minecraft.world.phys.Vec3(Math.max(-320.0, Math.min(320.0, force)), 0.0, 0.0), null,
                    dev.axion.api.vehicle.ControllerOutput.Frame.LOCAL);
        }
    };

    /**
     * Le temps de construction de la trame des sources à chaque appel, en nanosecondes, par definition : ce que
     * {@code MesureSourcesGameTests} lit.
     */
    static final java.util.Map<String, java.util.List<Long>> TRAMES = new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * {@return un contrôleur qui lit une source de chaque sorte que la trame construit — la sienne, une attitude, un
     * contact, le corps — et range sous {@code cle} le temps que la trame a pris}
     */
    private static VehicleController chronometre(String cle, String sienne) {
        return (vue, sortie) -> {
            vue.source(sienne);
            vue.source("body.yaw");
            vue.source("body.on_ground");
            vue.body();
            TRAMES.computeIfAbsent(cle, definition -> new java.util.concurrent.CopyOnWriteArrayList<>())
                    .add(((dev.axion.entity.VehicleSnapshot) vue).preparationNanos());
        };
    }

    /**
     * ADR-204, le film et l'essai de l'engin sans roue : sous la variable {@code vol}, lit l'altitude et la vitesse
     * verticale, commande la tuyère verticale par la variable {@code portance} — son poids, un ressort vers {@code cible},
     * un amortisseur —, et tient l'assiette par un couple nommé sur son corps.
     */
    static final VehicleController STATIONNAIRE = (vue, sortie) -> {
        if (vue.variable("vol") == 0) {
            sortie.variable("portance", 0);
            return;
        }
        dev.axion.api.vehicle.BodyView corps = vue.body();
        double force = 160.0 * 9.81 + 500.0 * (vue.variable("cible") - corps.altitude())
                - 450.0 * vue.source("body.vertical_speed");
        sortie.variable("portance", Math.max(0.0, Math.min(1.0, force / 3000.0)));
        double[] tourne = corps.localAngularVelocity();
        sortie.torque(null, new net.minecraft.world.phys.Vec3(-600.0 * corps.pitch() - 200.0 * tourne[0], 0.0,
                600.0 * corps.roll() - 200.0 * tourne[2]), dev.axion.api.vehicle.ControllerOutput.Frame.LOCAL);
    };

    /**
     * Un contrôleur sain sur une machine chargée : il ne calcule rien, mais son thread perd la main une milliseconde au
     * moins à chaque appel, comme quand d'autres processus prennent les cœurs. Le temps mural de l'appel dépasse alors,
     * à chaque appel, le budget par défaut de {@code vehicle.controller_budget_ns} (50 µs), sans que le contrôleur y
     * soit pour rien (essai du 2026-12-17 : {@code test/stationnaire} coupé en plein passage, l'engin volant cloué au
     * sol). {@code sleep} ne rend jamais la main avant son délai : chaque appel dépasse, sans dépendre de la machine.
     */
    static final VehicleController PREEMPTE = (vue, sortie) -> {
        try {
            Thread.sleep(1L);
        } catch (InterruptedException interrompu) {
            Thread.currentThread().interrupt();
        }
    };

    /** ADR-204 D7 : pose 70 forces nulles sur le corps racine, au-delà du plafond de 64 par tick. */
    static final VehicleController BAVARD = (vue, sortie) -> {
        for (int i = 0; i < 70; i++) {
            sortie.force(null, net.minecraft.world.phys.Vec3.ZERO, null,
                    dev.axion.api.vehicle.ControllerOutput.Frame.WORLD);
        }
    };

    /** Lève à chaque appel : désactivé au nombre de fautes consécutives toléré (E-1011). */
    static final VehicleController CASSE = (vue, sortie) -> {
        throw new IllegalStateException("contrôleur d'essai cassé exprès");
    };

    /**
     * ADR-167 Q7, essai de bout en bout ({@link EssaiAddonsExiges}) : sous cette variable d'environnement, le serveur
     * enregistre seul un contrôleur, et une fiche qui le nomme ; le client de l'essai, qui ne l'a pas, doit être refusé
     * en le nommant.
     */
    static final String ESSAI_SERVEUR_SEUL = System.getenv("AXION_ESSAI_CONTROLEUR_EXIGE");

    /** Fait sortir le couple du moteur de ses bornes : sa sortie est écartée à chaque tick. */
    static final VehicleController EXCESSIF = (vue, sortie) ->
            sortie.modify(Parameters.ENGINE_TORQUE, Modifier.Operation.MULTIPLY_TOTAL, -2);

    /** ADR-174 D6 : ce que les actions et interactions de test ont vu, par assembly ; les GameTests tournent ensemble. */
    static final java.util.Map<java.util.UUID, java.util.List<String>> VUS = new java.util.concurrent.ConcurrentHashMap<>();

    private static void vu(dev.axion.api.assembly.Assembly assembly, String quoi) {
        VUS.computeIfAbsent(assembly.id(), id -> new java.util.concurrent.CopyOnWriteArrayList<>()).add(quoi);
    }

    /** Une action de test : elle note son paramètre {@code n} et qui l'a jouée. */
    static final dev.axion.api.assembly.ActionHandler COMPTE = (assembly, parametres, acteur) ->
            vu(assembly, "compte n=" + parametres.get("n") + " par " + (acteur == null ? "personne"
                    : acteur.getName().getString()));

    /** Une interaction de test : elle note son node et son paramètre {@code taille}, et a son effet. */
    static final dev.axion.api.assembly.InteractionHandler COFFRE = (assembly, node, joueur, parametres) -> {
        vu(assembly, "coffre " + node + " taille=" + parametres.get("taille"));
        return true;
    };

    /** Le conteneur à qui AXION délègue {@code open_container}. */
    static final dev.axion.api.assembly.InteractionHandler CONTENEUR = (assembly, node, joueur, parametres) -> {
        vu(assembly, "conteneur " + node);
        return true;
    };

    /** ADR-190 D2 : la dernière sortie que le canal de test a reçue, par assembly ; le banc de rendu la juge. */
    static final java.util.Map<java.util.UUID, dev.axion.api.content.ChannelOutput> CANAL =
            new java.util.concurrent.ConcurrentHashMap<>();

    /** Les appels reçus par le canal de test, toutes assemblies confondues. */
    static final java.util.concurrent.atomic.AtomicInteger APPELS_AU_CANAL =
            new java.util.concurrent.atomic.AtomicInteger();

    /**
     * ADR-190 D3 : ce que l'écouteur des données envoyées a reçu chez le client, par assembly — le texte, ou
     * « (retiré) » ; le banc de rendu le juge.
     */
    static final java.util.Map<java.util.UUID, java.util.List<String>> DONNEES_RECUES =
            new java.util.concurrent.ConcurrentHashMap<>();

    /**
     * ADR-191 D7 : chaque changement de qualité dit à l'écouteur de test, avec le thread qui l'a dit et le niveau de
     * skinning du profil reçu ; le banc de rendu le juge.
     */
    static final java.util.List<String> QUALITE_DITE = new java.util.concurrent.CopyOnWriteArrayList<>();

    private ControleursDeTest() {
        throw new AssertionError("non instanciable");
    }

    /**
     * Envoie le fournisseur des contrôleurs de test à AXION.
     *
     * @param event l'envoi des messages entre mods
     */
    @SubscribeEvent
    public static void enregistrer(InterModEnqueueEvent event) {
        InterModComms.sendTo(AxionContent.MOD_ID, AxionContent.REGISTER, () -> (ContentProvider) registrar -> {
            registrar.registerController("test/propulsion", PROPULSION);
            registrar.registerController("test/compteur", COMPTEUR);
            registrar.registerController("test/chenilles", CHENILLES);
            registrar.registerController("test/casse", CASSE);
            registrar.registerController("test/excessif", EXCESSIF);
            registrar.registerController("test/regulateur", REGULATEUR);
            registrar.registerController("test/adherence", ADHERENCE);
            registrar.registerController("test/maintien", MAINTIEN);
            registrar.registerController("test/commande_gond", COMMANDE_GOND);
            registrar.registerController("test/bavard", BAVARD);
            registrar.registerController("test/zigzag", ZIGZAG);
            registrar.registerController("test/stationnaire", STATIONNAIRE);
            registrar.registerController("test/preempte", PREEMPTE);
            registrar.registerController("test/chronometre_luge", chronometre("luge", "thruster.tuyere.ratio"));
            registrar.registerController("test/chronometre_bras", chronometre("bras", "joint.gond.position"));
            registrar.registerParameter("test/gain", "", 1.0, new Parameters.Range(0, true, 10, true));
            // ADR-174 D6 : une action, une interaction, et le conteneur délégué.
            registrar.registerAction("test/compte", COMPTE);
            registrar.registerInteraction("test/coffre", COFFRE);
            registrar.registerInteraction("open_container", CONTENEUR);
            // ADR-190 D2 : un canal, que le panneau piloté du banc de rendu alimente.
            registrar.registerChannel("test/canal", sortie -> {
                CANAL.put(sortie.assembly(), sortie);
                APPELS_AU_CANAL.incrementAndGet();
            });
            // ADR-190 D3 : les données écrites sous « axion » partent aux clients qui suivent l'assembly.
            registrar.registerSyncedData((assembly, donnees) -> DONNEES_RECUES
                    .computeIfAbsent(assembly.id(), id -> new java.util.concurrent.CopyOnWriteArrayList<>())
                    .add(donnees.map(octets -> new String(octets, java.nio.charset.StandardCharsets.UTF_8))
                            .orElse("(retiré)")));
            // ADR-191 D7 : un écouteur de la qualité, que le banc de rendu juge.
            registrar.registerQualityListener((profil, cause) -> QUALITE_DITE.add(Thread.currentThread().getName()
                    + " | " + cause + " | " + profil.subsystem("skinning")
                    .map(sousSysteme -> "Q-" + sousSysteme.level()).orElse("-")));
            if (ESSAI_SERVEUR_SEUL != null) {
                registrar.registerController("test/serveur_seul", PROPULSION);
                registrar.register("test/vehicule_serveur_seul",
                        dev.axion.api.content.DefinitionBuilder.vehicle("axion:models/example/buggy.glb")
                                .wheel("roue_avant_gauche", roue -> roue.radius(0.3))
                                .vehicle(vehicule -> vehicule.controllers("axion:test/serveur_seul"))
                                .build());
            }
        });
    }
}

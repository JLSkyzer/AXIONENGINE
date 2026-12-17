package dev.axion.forge;

import dev.axion.AxionMod;
import dev.axion.api.AxionApi;
import dev.axion.forge.client.VehicleKeys;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.concurrent.TimeUnit;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.eventbus.api.EventPriority;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Le film de la clôture des entrées de pilotage (ADR-208) : le joueur monte au poste de manœuvre d'exemple, lève son
 * levier cran par cran et le lâche — il reste —, puis la tourelle suit son regard, vue de dehors et du siège ; il
 * descend, le levier reste. Il prend ensuite le volant d'un véhicule à manette des gaz : montée d'un cran, lâchée, la
 * vitesse tient, second cran, puis la manette redescend et il freine.
 *
 * <p>Le film se juge sur ce qui se passe — la position du levier à la fin de chaque geste, le regard vu du serveur,
 * le chemin et l'arrêt du véhicule — ; l'image se juge à l'œil. Il écrit {@code termine.json} et s'arrête. Inerte sans
 * {@code -Daxion.film=axes} ; le lancement Gradle {@code runFilmAxes} la pose. Rien ici ne part dans le mod livré.
 */
@Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
public final class FilmDesAxes {

    private static final Logger LOGGER = LoggerFactory.getLogger("AXION film");
    private static final boolean ACTIF = "axes".equals(System.getProperty("axion.film"));

    private static final String MONDE = "axion-film-axes";
    private static final String POSTE = "axion:example/control_post";
    private static final String VEHICULE = System.getProperty("axion.film.definition", "axion:test/vehicule_levier");

    /** Le sol du monde plat : la première couche d'air. */
    private static final int SOL = -60;

    private static final long ATTENTE_MAX_NS = TimeUnit.SECONDS.toNanos(180);

    private static final Vec3 PLACE_DU_POSTE = new Vec3(0.5, SOL + 0.02, 2.5);
    private static final Vec3 PLACE_DU_VEHICULE = new Vec3(40.5, SOL + 0.1, 20.5);

    /** Le siège du poste regarde vers le nord ({@code -Z}). */
    private static final float NORD = 180f;

    private enum Phase { TITRE, CREATION, MONDE, DECOR, POSE, PLACE, TOURNAGE, FIN }

    /** Ce que la vue montre pendant une étape. */
    private enum Vue { A_PIED, SIEGE, REGARD_SIEGE, POSTE_DE_COTE, REGARD_DEHORS, VOLANT, ROUTE }

    /** Une étape : sa durée, sa vue, la commande tenue (1 ou 2, 0 sans) et combien de temps, sa légende. */
    private enum Etape {
        APPROCHE(1.6, Vue.A_PIED, 0, 0, "Le poste de manœuvre d'exemple : un siège, un levier, une tourelle"),
        CLIC(1.4, Vue.A_PIED, 0, 0, "Clic droit : le joueur monte au siège"),
        ANNONCE(2.4, Vue.SIEGE, 0, 0, "La ligne du siège dit les touches du levier : G le monte, H le descend"),
        MONTE1(1.5, Vue.SIEGE, 1, 1.2, "G tenue : le levier monte et s'arrête sur son premier cran"),
        LACHE1(1.3, Vue.SIEGE, 0, 0, "Lâché : il reste là, la charge aussi"),
        MONTE2(1.5, Vue.SIEGE, 1, 1.2, "G reprise : un cran de plus"),
        LACHE2(0.9, Vue.SIEGE, 0, 0, "Lâché : il reste"),
        MONTE3(1.5, Vue.SIEGE, 1, 1.2, "Encore un : la lampe du canon suit le levier"),
        LACHE3(1.3, Vue.SIEGE, 0, 0, "Lâché : il reste"),
        DESCEND_UN(1.5, Vue.POSTE_DE_COTE, 2, 1.2, "Vu de dehors : H le redescend d'un cran"),
        LACHE4(1.2, Vue.POSTE_DE_COTE, 0, 0, "Lâché : il reste"),
        REGARDE_DEHORS(7.0, Vue.REGARD_DEHORS, 0, 0, "Le joueur regarde autour de lui : la tourelle le suit"),
        REGARDE_SIEGE(6.0, Vue.REGARD_SIEGE, 0, 0, "Vu du siège : la tourelle et son canon suivent le regard"),
        DESCEND(2.2, Vue.POSTE_DE_COTE, 0, 0, "Il descend : le levier reste où il l'a laissé"),
        VOLANT_PRIS(3.0, Vue.VOLANT, 0, 0, "Au volant : la manette des gaz est un axe du siège (G monte, H descend)"),
        GAZ1(1.3, Vue.VOLANT, 1, 1.1, "G tenue : la manette monte à son premier cran"),
        ROULE1(3.5, Vue.VOLANT, 0, 0, "Lâchée : elle reste, le véhicule roule seul"),
        GAZ2(1.3, Vue.VOLANT, 1, 1.1, "G reprise : second cran"),
        ROULE2(2.5, Vue.ROUTE, 0, 0, "Vu de dehors : la manette reste au second cran, il accélère"),
        BAISSE1(1.3, Vue.VOLANT, 2, 1.1, "H : la manette redescend d'un cran"),
        BAISSE2(1.3, Vue.VOLANT, 2, 1.1, "H encore : gaz coupés"),
        FREINE(8.0, Vue.ROUTE, 0, 0, "Il freine jusqu'à l'arrêt"),
        ARRET(1.5, Vue.ROUTE, 0, 0, "Arrêté, manette à zéro");

        final double duree;
        final Vue vue;
        final int commande;
        final double tenue;
        final String legende;

        Etape(double duree, Vue vue, int commande, double tenue, String legende) {
            this.duree = duree;
            this.vue = vue;
            this.commande = commande;
            this.tenue = tenue;
            this.legende = legende;
        }
    }

    private static Phase phase = Phase.TITRE;
    private static long debutPhase = System.nanoTime();
    private static boolean dansUneEtape;
    private static volatile boolean decorPret;
    private static volatile boolean assis;
    private static volatile RuntimeException fauteServeur;
    private static volatile int idPoste = -1;
    private static volatile int idVehicule = -1;
    private static volatile AxionEntity posteServeur;
    private static volatile AxionEntity vehiculeServeur;
    private static volatile double levier;
    private static volatile double manette;
    private static volatile double lacetVu;

    private static Etape etape = Etape.APPROCHE;
    private static double debutEtape;
    private static double secondes;
    private static boolean clique;
    private static boolean assisAuClic;
    private static double lacetMax;
    private static double vitesseMax;
    private static double vitesseAuPremierCran;
    private static double vitesseFinale = Double.NaN;
    private static Vec3 departVehicule;
    private static double parcours;
    private static Tournage tournage;
    private static Entity camera;

    private FilmDesAxes() {}

    private static Path dossier(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("axion-film");
    }

    /** @param event image du client : au début, la vue se pose ; à la fin, le film avance et capture */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void filmerLesAxes(TickEvent.RenderTickEvent event) {
        if (!ACTIF) {
            return;
        }
        Minecraft minecraft = Minecraft.getInstance();
        if (event.phase == TickEvent.Phase.START) {
            if (phase == Phase.TOURNAGE) {
                cadrer(minecraft, event.renderTickTime);
            }
            return;
        }
        if (dansUneEtape) {
            return;
        }
        dansUneEtape = true;
        try {
            RuntimeException auServeur = fauteServeur;
            if (auServeur != null) {
                fauteServeur = null;
                throw new IllegalStateException("au serveur : " + auServeur.getMessage(), auServeur);
            }
            jouer(minecraft);
        } catch (RuntimeException faute) {
            LOGGER.error("le film a échoué en phase {}", phase, faute);
            terminer(minecraft, phase + " " + etape + " : " + faute);
        } finally {
            dansUneEtape = false;
        }
    }

    /** @param event la main du joueur : elle cacherait le levier, et resterait à l'image des vues du dehors */
    @SubscribeEvent
    public static void sansMain(net.minecraftforge.client.event.RenderHandEvent event) {
        if (ACTIF) {
            event.setCanceled(true);
        }
    }

    /** @param event tick du client : ni menu de pause ni bulle */
    @SubscribeEvent
    public static void veillerAuxAxes(TickEvent.ClientTickEvent event) {
        if (ACTIF && event.phase == TickEvent.Phase.END) {
            Minecraft minecraft = Minecraft.getInstance();
            if (minecraft.level != null && minecraft.screen instanceof PauseScreen) {
                minecraft.setScreen(null);
            }
            minecraft.getToasts().clear();
        }
    }

    private static void passer(Phase suivante) {
        LOGGER.info("[film] {} -> {}", phase, suivante);
        phase = suivante;
        debutPhase = System.nanoTime();
    }

    private static boolean depuis(double attente) {
        if (System.nanoTime() - debutPhase > ATTENTE_MAX_NS) {
            throw new IllegalStateException("attente trop longue");
        }
        return System.nanoTime() - debutPhase > (long) (attente * 1e9);
    }

    private static void auServeur(Minecraft minecraft, Runnable tache) {
        minecraft.getSingleplayerServer().execute(() -> {
            try {
                tache.run();
            } catch (RuntimeException faute) {
                fauteServeur = faute;
            }
        });
    }

    private static ServerPlayer joueurServeur(Minecraft minecraft) {
        return minecraft.getSingleplayerServer().getPlayerList().getPlayers().get(0);
    }

    private static void jouer(Minecraft minecraft) {
        switch (phase) {
            case TITRE -> {
                if (minecraft.getOverlay() == null && minecraft.level == null && minecraft.screen != null) {
                    Tournage.reglerLesOptions(minecraft);
                    passer(Phase.CREATION);
                }
            }
            case CREATION -> {
                Tournage.creerLeMonde(minecraft, MONDE);
                passer(Phase.MONDE);
            }
            case MONDE -> {
                if (minecraft.level != null && minecraft.player != null && minecraft.getSingleplayerServer() != null
                        && minecraft.getSingleplayerServer().isReady() && depuis(3.0)) {
                    auServeur(minecraft, () -> poserLeDecor(minecraft));
                    passer(Phase.DECOR);
                }
            }
            case DECOR -> {
                minecraft.player.getAbilities().flying = true;
                if (decorPret && depuis(4.0)) {
                    passer(Phase.POSE);
                }
            }
            case POSE -> {
                if (System.nanoTime() - debutPhase > TimeUnit.SECONDS.toNanos(60)) {
                    throw new IllegalStateException("le poste ou le véhicule est indisponible : voir le journal");
                }
                minecraft.player.getAbilities().flying = true;
                auServeur(minecraft, () -> poserLesAssemblies(minecraft));
                if (idPoste >= 0 && idVehicule >= 0 && depuis(3.0)) {
                    camera = new ArmorStand(EntityType.ARMOR_STAND, minecraft.level);
                    camera.setInvisible(true);
                    auServeur(minecraft, () -> {
                        ServerPlayer joueur = joueurServeur(minecraft);
                        joueur.getAbilities().flying = false;
                        joueur.onUpdateAbilities();
                        Vec3 poste = posteDuJoueur();
                        float[] vue = regard(poste.add(0.0, joueur.getEyeHeight(), 0.0), console());
                        joueur.teleportTo(minecraft.getSingleplayerServer().overworld(), poste.x, poste.y, poste.z,
                                vue[0], vue[1]);
                    });
                    passer(Phase.PLACE);
                }
            }
            case PLACE -> {
                if (minecraft.level.getEntity(idPoste) != null && minecraft.level.getEntity(idVehicule) != null
                        && depuis(4.0)) {
                    tournage = new Tournage(dossier(minecraft).resolve("images"), "AXION ENGINE, entrées de pilotage");
                    debutEtape = 0.0;
                    etape = Etape.APPROCHE;
                    passer(Phase.TOURNAGE);
                }
            }
            case TOURNAGE -> tourner(minecraft);
            case FIN -> { }
            default -> throw new IllegalStateException();
        }
    }

    private static void poser(Minecraft minecraft, int x0, int x1, int z0, int z1, Block bloc) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        for (int x = x0; x <= x1; x++) {
            for (int z = z0; z <= z1; z++) {
                level.setBlockAndUpdate(new BlockPos(x, SOL - 1, z), bloc.defaultBlockState());
            }
        }
    }

    private static void poserLeDecor(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        level.setDayTime(5000);
        // Le damier sous le poste, et une route vers le nord sous le véhicule, barrée tous les six blocs.
        for (int x = -8; x <= 8; x++) {
            for (int z = -8; z <= 12; z++) {
                poser(minecraft, x, x, z, z,
                        Math.floorMod(x + z, 2) == 0 ? Blocks.SMOOTH_STONE : Blocks.LIGHT_GRAY_CONCRETE);
            }
        }
        int route = (int) Math.floor(PLACE_DU_VEHICULE.x);
        poser(minecraft, route - 5, route + 5, -250, 30, Blocks.GRAY_CONCRETE);
        for (int z = -246; z <= 30; z += 6) {
            poser(minecraft, route - 5, route + 5, z, z, Blocks.WHITE_CONCRETE);
        }
        joueurServeur(minecraft).teleportTo(PLACE_DU_POSTE.x + 3.0, SOL + 2.0, PLACE_DU_POSTE.z);
        decorPret = true;
    }

    private static void poserLesAssemblies(Minecraft minecraft) {
        ServerLevel level = minecraft.getSingleplayerServer().overworld();
        try {
            if (idPoste < 0) {
                posteServeur = AssembliesDeTest.poser(level, POSTE, PLACE_DU_POSTE, new float[] {0f, 0f, 0f, 1f});
                idPoste = posteServeur.getId();
            }
            if (idVehicule < 0) {
                vehiculeServeur = AssembliesDeTest.poser(level, VEHICULE, PLACE_DU_VEHICULE,
                        new float[] {0f, 0f, 0f, 1f});
                idVehicule = vehiculeServeur.getId();
            }
        } catch (IllegalStateException pasEncore) {
            // Une definition attend encore sa compilation : on repasse à l'image suivante.
        }
    }

    /** Où le joueur se tient avant de cliquer : à l'est du poste. */
    private static Vec3 posteDuJoueur() {
        return new Vec3(PLACE_DU_POSTE.x + 2.3, SOL, PLACE_DU_POSTE.z + 0.2);
    }

    /** Le point cliqué : le flanc de la console du levier. */
    private static Vec3 console() {
        return PLACE_DU_POSTE.add(0.56, 0.45, -0.05);
    }

    private static float[] regard(Vec3 oeil, Vec3 cible) {
        Vec3 vers = cible.subtract(oeil);
        float lacet = (float) Math.toDegrees(Math.atan2(-vers.x, vers.z));
        float tangage = (float) -Math.toDegrees(Math.atan2(vers.y, Math.hypot(vers.x, vers.z)));
        return new float[] {lacet, tangage};
    }

    private static void orienter(Entity entite, float lacet, float tangage) {
        entite.setYRot(lacet);
        entite.setXRot(tangage);
        entite.yRotO = lacet;
        entite.xRotO = tangage;
    }

    /** Le regard du joueur : droit devant, vers le levier, ou balayant pour montrer que la tourelle le suit. */
    private static void regarderDuSiege(Minecraft minecraft, double dansEtape) {
        switch (etape.vue) {
            case SIEGE -> orienter(minecraft.player, NORD + 10f, 30f);
            case REGARD_SIEGE -> orienter(minecraft.player,
                    NORD + (float) (42.0 * Math.sin(2 * Math.PI * dansEtape / 4.0)),
                    4f + (float) (18.0 * Math.sin(2 * Math.PI * dansEtape / 3.0)));
            case REGARD_DEHORS -> orienter(minecraft.player,
                    NORD + (float) (70.0 * Math.sin(2 * Math.PI * dansEtape / 4.6)),
                    (float) (-30.0 * Math.sin(2 * Math.PI * dansEtape / 3.5)));
            case VOLANT, ROUTE -> orienter(minecraft.player, NORD, 10f);
            default -> orienter(minecraft.player, NORD, 10f);
        }
    }

    private static void placerLaCamera(Minecraft minecraft, Vec3 oeil, Vec3 cible) {
        double pieds = oeil.y - camera.getEyeHeight();
        camera.setPos(oeil.x, pieds, oeil.z);
        camera.xo = camera.xOld = oeil.x;
        camera.yo = camera.yOld = pieds;
        camera.zo = camera.zOld = oeil.z;
        float[] vue = regard(oeil, cible);
        orienter(camera, vue[0], vue[1]);
        if (camera instanceof ArmorStand support) {
            support.yHeadRot = vue[0];
            support.yHeadRotO = vue[0];
        }
        if (minecraft.getCameraEntity() != camera) {
            minecraft.setCameraEntity(camera);
        }
    }

    private static void cadrer(Minecraft minecraft, float partiel) {
        if (minecraft.player == null || camera == null) {
            return;
        }
        double dansEtape = (System.nanoTime() - tournage.debut()) / 1e9 - debutEtape;
        minecraft.options.hideGui = false;
        if (etape.vue == Vue.A_PIED) {
            if (minecraft.getCameraEntity() != minecraft.player) {
                minecraft.setCameraEntity(minecraft.player);
            }
            if (minecraft.player.getVehicle() == null) {
                float[] vue = regard(minecraft.player.getEyePosition(partiel), console());
                orienter(minecraft.player, vue[0], vue[1]);
            }
            return;
        }
        if (minecraft.player.getVehicle() != null) {
            regarderDuSiege(minecraft, dansEtape);
        }
        switch (etape.vue) {
            case SIEGE, REGARD_SIEGE, VOLANT -> {
                if (minecraft.getCameraEntity() != minecraft.player) {
                    minecraft.setCameraEntity(minecraft.player);
                }
            }
            case POSTE_DE_COTE -> placerLaCamera(minecraft, PLACE_DU_POSTE.add(2.7, 2.2, -0.4),
                    PLACE_DU_POSTE.add(-0.1, 0.9, -0.1));
            case REGARD_DEHORS -> placerLaCamera(minecraft, PLACE_DU_POSTE.add(2.4, 2.3, -1.9),
                    PLACE_DU_POSTE.add(-0.1, 1.05, 0.0));
            case ROUTE -> {
                if (minecraft.level.getEntity(idVehicule) instanceof AxionEntity vehicule) {
                    AxionEntity.RenderPose pose = vehicule.renderPose(partiel);
                    Vec3 cible = new Vec3(pose.x(), pose.y() + 0.9, pose.z() - 0.3);
                    placerLaCamera(minecraft, cible.add(5.6, 1.7, 3.0), cible);
                }
            }
            default -> throw new IllegalStateException(etape.vue.name());
        }
    }

    private static double variable(AxionEntity assembly, String nom) {
        return AxionApi.get().assemblies().byEntity(assembly).orElseThrow().variables().get(nom);
    }

    /** La position attendue d'un levier à la fin d'un geste, {@code NaN} sans. */
    private static double attendu(Etape finie) {
        return switch (finie) {
            case MONTE1, LACHE1 -> 0.25;
            case MONTE2, LACHE2 -> 0.5;
            case MONTE3, LACHE3 -> 0.75;
            case DESCEND_UN, LACHE4, REGARDE_DEHORS, REGARDE_SIEGE, DESCEND -> 0.5;
            case GAZ1, ROULE1, BAISSE1 -> VEHICULE.startsWith("axion:local/") ? 0.5 : Double.NaN;
            case GAZ2, ROULE2 -> VEHICULE.startsWith("axion:local/") ? 1.0 : Double.NaN;
            case BAISSE2, FREINE, ARRET -> 0.0;
            default -> Double.NaN;
        };
    }

    private static void tenir(int commande) {
        VehicleKeys.COMMANDS.get(0).setDown(commande == 1);
        VehicleKeys.COMMANDS.get(1).setDown(commande == 2);
    }

    private static void tourner(Minecraft minecraft) {
        secondes = (System.nanoTime() - tournage.debut()) / 1e9;
        double dansEtape = secondes - debutEtape;
        boolean acte2 = etape.ordinal() >= Etape.VOLANT_PRIS.ordinal();
        AxionEntity poste = minecraft.level.getEntity(idPoste) instanceof AxionEntity vu ? vu : null;
        // Le véhicule parti, le poste sort de la portée de suivi du joueur : au second acte, il n'est plus regardé.
        if (!(minecraft.level.getEntity(idVehicule) instanceof AxionEntity vehicule) || !acte2 && poste == null) {
            throw new IllegalStateException("le poste ou le véhicule a disparu du client");
        }
        auServeur(minecraft, () -> {
            if (acte2) {
                manette = variable(vehiculeServeur, "gaz");
            } else {
                levier = variable(posteServeur, "levage");
                lacetVu = AxionApi.get().assemblies().byEntity(posteServeur).orElseThrow()
                        .source("seat.operateur.look_yaw");
            }
        });
        if (Double.isFinite(lacetVu)) {
            lacetMax = Math.max(lacetMax, Math.abs(lacetVu));
        }
        double vitesse = vehicule.renderPose(minecraft.getFrameTime()).vehicle().speed();
        if (acte2) {
            vitesseMax = Math.max(vitesseMax, vitesse);
            parcours = Math.max(parcours, departVehicule.distanceTo(vehicule.position()));
        }
        tenir(dansEtape < etape.tenue ? etape.commande : 0);
        minecraft.options.keyDown.setDown(etape == Etape.FREINE);
        minecraft.options.keyShift.setDown(etape == Etape.DESCEND && dansEtape > 0.3 && dansEtape < 0.6);
        if (etape == Etape.CLIC && !clique) {
            clique = true;
            KeyMapping.click(minecraft.options.keyUse.getKey());
            LOGGER.info("[film] clic droit sur {}", minecraft.hitResult == null ? "rien" : minecraft.hitResult.getType());
        }
        if (tournage.imageAttendue()) {
            String valeurs = acte2
                    ? String.format(Locale.ROOT, "%s   ·   manette %.0f %%   ·   %.0f km/h", VEHICULE,
                            100.0 * manette, 3.6 * vitesse)
                    : String.format(Locale.ROOT, "%s   ·   levier %.0f %%   ·   regard %+.0f°", POSTE,
                            100.0 * levier, Math.toDegrees(Double.isFinite(lacetVu) ? lacetVu : 0.0));
            tournage.capturer(minecraft.getMainRenderTarget(), etape.legende, valeurs,
                    String.format(Locale.ROOT, "%.1f s", secondes));
        }
        boolean finie = etape == Etape.FREINE ? dansEtape > 1.0 && vitesse < 0.3 || dansEtape >= etape.duree
                : dansEtape >= etape.duree;
        if (!finie) {
            return;
        }
        juger(minecraft, poste, vehicule, vitesse);
        LOGGER.info("[film] étape {} finie à {} s : levier {}, manette {}, lacet max {}, {} m/s", etape,
                String.format(Locale.ROOT, "%.1f", secondes), levier, manette, lacetMax, vitesse);
        if (etape == Etape.ARRET) {
            vitesseFinale = vitesse;
            tenir(0);
            minecraft.options.keyDown.setDown(false);
            terminer(minecraft, tournage.echec() != null ? tournage.echec() : bilanDesFautes());
            return;
        }
        Etape suivante = Etape.values()[etape.ordinal() + 1];
        if (suivante == Etape.VOLANT_PRIS) {
            departVehicule = vehicule.position();
            auServeur(minecraft, () -> {
                ServerPlayer joueur = joueurServeur(minecraft);
                joueur.teleportTo(minecraft.getSingleplayerServer().overworld(), PLACE_DU_VEHICULE.x + 3.0, SOL,
                        PLACE_DU_VEHICULE.z, 90f, 10f);
                if (!vehiculeServeur.sit(joueur, 0)) {
                    throw new IllegalStateException("le joueur n'est pas monté dans le véhicule");
                }
            });
        }
        etape = suivante;
        debutEtape = secondes;
    }

    /** Ce que l'étape finie devait avoir produit : sinon le film échoue. */
    private static void juger(Minecraft minecraft, AxionEntity poste, AxionEntity vehicule, double vitesse) {
        if (etape == Etape.CLIC) {
            assisAuClic = minecraft.player.getVehicle() == poste;
            if (!assisAuClic) {
                throw new IllegalStateException("le clic droit n'a pas assis le joueur");
            }
        }
        double position = etape.ordinal() >= Etape.VOLANT_PRIS.ordinal() ? manette : levier;
        double voulu = attendu(etape);
        if (Double.isFinite(voulu) && !(Math.abs(position - voulu) < 1e-3)) {
            throw new IllegalStateException(etape + " : position " + position + ", " + voulu + " attendue");
        }
        if (etape == Etape.DESCEND && minecraft.player.getVehicle() != null) {
            throw new IllegalStateException("le joueur n'est pas descendu");
        }
        if (etape == Etape.VOLANT_PRIS && minecraft.player.getVehicle() != vehicule) {
            throw new IllegalStateException("le joueur n'est pas au volant chez le client");
        }
        if (etape == Etape.ROULE1) {
            if (vitesse < 2.0) {
                throw new IllegalStateException("manette lâchée, le véhicule ne roule pas : " + vitesse + " m/s");
            }
            vitesseAuPremierCran = vitesse;
        }
        if (etape == Etape.ROULE2 && vitesse < vitesseAuPremierCran + 1.0) {
            throw new IllegalStateException("au second cran, le véhicule n'accélère pas : " + vitesse + " m/s");
        }
    }

    private static String bilanDesFautes() {
        StringBuilder faute = new StringBuilder();
        if (lacetMax < 0.9) {
            faute.append(String.format(Locale.ROOT, "le serveur n'a pas vu le regard balayer : %.2f rad ; ", lacetMax));
        }
        if (parcours < 20.0) {
            faute.append(String.format(Locale.ROOT, "%.1f m parcourus seulement ; ", parcours));
        }
        if (!(vitesseFinale < 0.6)) {
            faute.append(String.format(Locale.ROOT, "pas arrêté : %.2f m/s ; ", vitesseFinale));
        }
        return faute.length() == 0 ? null : faute.toString();
    }

    private static void terminer(Minecraft minecraft, String motif) {
        if (phase == Phase.FIN) {
            return;
        }
        passer(Phase.FIN);
        String faute = motif;
        if (tournage != null) {
            String ecriture = tournage.fermer();
            faute = ecriture != null ? ecriture : faute;
        }
        String bilan = String.format(Locale.ROOT,
                "{\"images\": %d, \"uniques\": %d, \"echec\": %s, \"assis_au_clic\": %b, \"lacet_max_rad\": %.3f,"
                        + " \"vitesse_max\": %.2f, \"parcours_m\": %.1f, \"vitesse_finale\": %.3f}%n",
                tournage == null ? 0 : tournage.images(), tournage == null ? 0 : tournage.uniques(),
                faute == null ? "null" : "\"" + faute.replace('"', '\'') + "\"", assisAuClic, lacetMax, vitesseMax,
                parcours, vitesseFinale);
        try {
            Files.createDirectories(dossier(minecraft));
            Files.writeString(dossier(minecraft).resolve("termine.json"), bilan, StandardCharsets.UTF_8);
        } catch (IOException faute2) {
            LOGGER.error("bilan non écrit", faute2);
        }
        LOGGER.info("[film] bilan : {}", bilan.trim());
        minecraft.stop();
    }
}

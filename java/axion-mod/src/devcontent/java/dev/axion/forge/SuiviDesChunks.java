package dev.axion.forge;

import dev.axion.AxionMod;
import it.unimi.dsi.fastutil.longs.Long2ObjectMap;
import java.io.IOException;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Queue;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientChunkCache;
import net.minecraft.server.level.ChunkHolder;
import net.minecraft.server.level.ChunkMap;
import net.minecraft.server.level.DistanceManager;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.entity.ChunkEntities;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.level.ChunkEvent;
import net.minecraftforge.event.level.ChunkWatchEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * CAP-107 : le chemin d'un chunk entre le serveur et le client pendant un vol rapide, tick par tick
 * ({@code prediction.py --vitesse}, contenu de développement).
 *
 * <p>Le serveur et le client tournent sur la même machine : leurs lignes portent la même horloge ({@code ms}). Le serveur dit, par
 * tick, où est l'engin, où est le joueur, où Minecraft centre sa zone de chunks, et jusqu'où, devant l'engin, la colonne a son ticket
 * de joueur, son chunk complet, son chunk « qui tourne » (le niveau que Minecraft exige pour l'envoyer) et son paquet parti ; le
 * client dit où il voit l'engin, où est le centre de sa zone, et jusqu'où il a le terrain. Les instants de chaque colonne de
 * l'axe sont relevés à part. {@code prediction.py} les rapproche.
 *
 * <p>Le chemin des entités d'un chunk complet (ce que R-649 attend, {@code areEntitiesLoaded}) se relève sur la colonne de l'engin et
 * quarante-huit chunks devant elle, étape par étape, lues sur {@code ChunkHolder} et {@code PersistentEntitySectionManager} :
 * {@code plein} (le chunk est complet), {@code n33} à {@code n29} (le niveau du billet atteint), {@code accessible}, {@code tourne_b}
 * et {@code tourne_e} (les promotions faites : statut FULL, chunk qui tourne, chunk dont les entités tournent), {@code notifie}
 * (Minecraft a fait passer la section d'entités à « visible » et demandé leur lecture), {@code boite} (la lecture est revenue, la
 * section attend la fin du tick du monde pour entrer) et {@code charge} ({@code areEntitiesLoaded} est vrai). {@code plein} se relève
 * aussi trois colonnes de chaque côté : le chunk dont les entités tournent exige ses voisins à deux chunks. Le relevé complet se fait
 * à la fin de chaque tick, le début du suivant ne relit que les trois dernières étapes ; une fenêtre plus courte que quarante-huit
 * chunks verrait des colonnes déjà chargées en y entrant et raccourcirait le retard.
 */
public final class SuiviDesChunks {

    /**
     * {@return vrai si Minecraft peut envoyer ce chunk à ses joueurs : il est complet, ses huit voisins aussi}
     *
     * @param monde le monde
     * @param chunk la clé du chunk
     */
    static boolean pretAPartir(ServerLevel monde, long chunk) {
        ChunkHolder porteur = Serveur.porteur(monde.getChunkSource().chunkMap, chunk);
        return porteur != null && porteur.getTickingChunk() != null;
    }

    /** Le nom du relevé d'un côté, dans son dossier de jeu ; {@code %s} : {@code serveur} ou {@code client}. */
    private static final String TICKS = "suivi-chunks-ticks-%s.csv";
    private static final String COLONNES = "suivi-chunks-colonnes-%s.csv";

    private SuiviDesChunks() {}

    private static void ecrire(Path dossier, String nom, String cote, String entete, List<String> lignes) {
        List<String> tout = new ArrayList<>(lignes.size() + 1);
        tout.add(entete);
        tout.addAll(lignes);
        try {
            Files.write(dossier.resolve(String.format(Locale.ROOT, nom, cote)), tout, StandardCharsets.UTF_8);
        } catch (IOException faute) {
            throw new java.io.UncheckedIOException(faute);
        }
    }

    private static Object lire(Class<?> classe, String champ, Object objet) {
        try {
            Field f = classe.getDeclaredField(champ);
            f.setAccessible(true);
            return f.get(objet);
        } catch (ReflectiveOperationException faute) {
            throw new IllegalStateException(faute);
        }
    }

    /** Le côté serveur, sur son thread. */
    @Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
    public static final class Serveur {

        private static final List<String> ticks = new ArrayList<>();
        private static final List<String> colonnes = new ArrayList<>();
        /** Les étapes déjà dites de chaque colonne : une seule ligne par colonne et par étape. */
        private static final Map<Long, Set<String>> dites = new HashMap<>();
        private static final Set<Long> envoyees = new HashSet<>();
        private static final Set<Long> promues = new HashSet<>();
        /** Les chunks entrés dans le monde depuis le dernier tick : ceux du couloir, puis les autres. */
        private static final int[] charges = new int[2];
        private static int colonneDeLEngin;
        private static int envoisDuTick;
        private static boolean suit;
        private static Method visible;
        /** Le monde suivi et la colonne de l'engin au dernier tick, pour le relevé du début du tick suivant. */
        private static ServerLevel mondeSuivi;
        private static int colonneX;
        private static int colonneZ;
        /** Ce que le relevé des entités a coûté depuis le dernier tick écrit, en nanosecondes (début et fin de tick). */
        private static long coutNs;
        private static final Map<String, Field> champs = new HashMap<>();
        /** Les chunks devant l'engin dont on relève le chemin des entités : plus que la vue, pour ne pas tronquer le retard. */
        private static final int PORTEE_ENTITES = 48;

        private Serveur() {}

        /**
         * Un tick du vol, une fois l'état du pas appliqué.
         *
         * @param monde le monde
         * @param joueur le conducteur
         * @param engin son véhicule, qui va vers -Z
         * @param vitesse sa vitesse, en m/s
         * @param travail le travail du tick, en ms
         */
        static void tick(ServerLevel monde, ServerPlayer joueur, AxionEntity engin, double vitesse, double travail) {
            suit = true;
            ChunkMap carte = monde.getChunkSource().chunkMap;
            int vue = monde.getServer().getPlayerList().getViewDistance();
            Map<?, ?> billets = (Map<?, ?>) lire(DistanceManager.class, "tickets", carte.getDistanceManager());
            ChunkPos centre = joueur.getLastSectionPos().chunk();
            int cx = engin.chunkPosition().x;
            int cz = engin.chunkPosition().z;
            // Qui charge : la file du couloir (l'engin et trois colonnes de chaque côté) ou le reste de la vue du joueur.
            colonneDeLEngin = cx;
            int[] promus = {0, 0};
            for (int d = -vue - 2; d <= 2 * vue; d++) {
                for (int x = cx - vue - 2; x <= cx + vue + 2; x++) {
                    long cle = ChunkPos.asLong(x, cz - d);
                    if (!promues.contains(cle)) {
                        ChunkHolder porteur = porteur(carte, cle);
                        if (porteur != null && porteur.getTickingChunk() != null) {
                            promues.add(cle);
                            promus[Math.abs(x - cx) <= 3 ? 0 : 1]++;
                        }
                    }
                }
            }
            int[] devant = {0, 0, 0, 0};
            boolean[] suite = {true, true, true, true};
            for (int d = 0; d <= 2 * vue; d++) {
                for (int x = cx - 1; x <= cx + 1; x++) {
                    long cle = ChunkPos.asLong(x, cz - d);
                    ChunkHolder porteur = porteur(carte, cle);
                    boolean dansLaVue = ChunkMap.isChunkInRange(x, cz - d, centre.x, centre.z, vue);
                    boolean[] etats = {billetDeJoueur(billets, cle),
                            monde.getChunkSource().getChunkNow(x, cz - d) != null,
                            porteur != null && porteur.getTickingChunk() != null, envoyees.contains(cle)};
                    if (dansLaVue) {
                        dire(cle, "vue");
                    }
                    String[] noms = {"billet", "complet", "tourne"};
                    for (int k = 0; k < noms.length; k++) {
                        if (etats[k]) {
                            dire(cle, noms[k]);
                        }
                    }
                    if (monde.areEntitiesLoaded(cle)) {
                        dire(cle, "entites");
                    }
                    if (d == 0) {
                        dire(cle, "engin");
                    }
                    if (x == cx) {
                        for (int k = 0; k < suite.length; k++) {
                            suite[k] &= etats[k];
                            devant[k] = suite[k] ? d : devant[k];
                        }
                    }
                }
            }
            // Ce qui tient l'engin (R-649) : devant lui, chunk par chunk, le chunk est-il complet, ses entités chargées ?
            int masqueSuit = 0;
            int masqueEntites = 0;
            int suitDevant = 0;
            boolean suiteSuit = true;
            for (int d = 1; d <= 20; d++) {
                boolean complet = monde.getChunkSource().getChunkNow(cx, cz - d) != null;
                boolean entites = monde.areEntitiesLoaded(ChunkPos.asLong(cx, cz - d));
                masqueEntites |= entites ? 1 << (d - 1) : 0;
                masqueSuit |= complet && entites ? 1 << (d - 1) : 0;
                suiteSuit &= complet && entites;
                suitDevant = suiteSuit ? d : suitDevant;
            }
            mondeSuivi = monde;
            colonneX = cx;
            colonneZ = cz;
            relever(monde, cx, cz, true);
            ticks.add(String.format(Locale.ROOT, "%d,%d,%.1f,%.2f,%d,%d,%d,%d,%d,%d,%d,%d,%.1f,%d,%d,%d,%d,%d,%.0f,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d,%d", System.currentTimeMillis(),
                    monde.getServer().getTickCount(), vitesse, engin.getZ(), cz, joueur.chunkPosition().z, centre.z,
                    suite[0] ? 2 * vue : devant[0], devant[1], devant[2], devant[3], envoisDuTick, travail,
                    engin.tickCount, engin.driverSequence(), engin.driverQueueDepth(),
                    carte.getDistanceManager().inEntityTickingRange(engin.chunkPosition().toLong()) ? 1 : 0,
                    entitesTournent(porteur(carte, engin.chunkPosition().toLong())) ? 1 : 0,
                    // Le retard de l'horloge au début du tick : Minecraft a déjà compté ce tick dans la date du suivant.
                    net.minecraft.Util.getMillis() - travail - (monde.getServer().getNextTickTime() - 50),
                    monde.getChunkSource().getPendingTasksCount(), charges[0], charges[1], promus[0], promus[1],
                    suitDevant, masqueSuit, masqueEntites, monde.getServer().getPendingTasksCount(), boiteDuMonde(monde).size(), coutNs / 1000L));
            coutNs = 0L;
            java.util.Arrays.fill(charges, 0);
            envoisDuTick = 0;
        }

        /** @param event le début d'un tick du serveur : la lecture des entités qui est revenue pendant l'attente y est encore dans la boîte */
        @SubscribeEvent
        public static void debutDuTick(TickEvent.ServerTickEvent event) {
            if (suit && event.phase == TickEvent.Phase.START && mondeSuivi != null) {
                relever(mondeSuivi, colonneX, colonneZ, false);
            }
        }

        /** Un champ privé de Minecraft, trouvé une fois : le relevé le lit à chaque tick. */
        private static Object champ(Object objet, String nom) {
            try {
                Field f = champs.get(nom);
                if (f == null) {
                    f = (objet instanceof ServerLevel ? ServerLevel.class : objet.getClass()).getDeclaredField(nom);
                    f.setAccessible(true);
                    champs.put(nom, f);
                }
                return f.get(objet);
            } catch (ReflectiveOperationException faute) {
                throw new IllegalStateException(faute);
            }
        }

        /** {@return les lectures d'entités revenues et pas encore entrées dans le monde (elles y entrent à la fin du tick du monde)} */
        private static Queue<?> boiteDuMonde(ServerLevel monde) {
            return (Queue<?>) champ(champ(monde, "entityManager"), "loadingInbox");
        }

        /**
         * Relève le chemin des entités de la colonne de l'engin et devant elle : chunk complet ({@code plein}), niveaux de billet
         * atteints ({@code n33} à {@code n29}), promotions faites ({@code accessible}, {@code tourne_b}, {@code tourne_e}), section
         * d'entités visible, donc lecture demandée ({@code notifie}), lecture revenue ({@code boite}), entités chargées
         * ({@code charge}). La complétion ({@code plein}) se relève aussi sur les trois colonnes de chaque côté : l'état du chunk dont
         * les entités tournent exige ses voisins à deux chunks. Au début du tick, seules les étapes qu'un tick peut avoir fait
         * avancer entre deux tests ({@code boite}, {@code notifie}, {@code charge}) sont lues : {@code complet} vaut {@code false}. Le
         * coût se somme dans {@link #coutNs} et s'écrit au relevé du tick.
         */
        private static void relever(ServerLevel monde, int cx, int cz, boolean complet) {
            long debut = System.nanoTime();
            Long2ObjectMap<?> visibilite = (Long2ObjectMap<?>) champ(champ(monde, "entityManager"), "chunkVisibility");
            ChunkMap carte = monde.getChunkSource().chunkMap;
            for (Object entree : boiteDuMonde(monde)) {
                if (entree instanceof ChunkEntities<?> lecture && lecture.getPos().x == cx) {
                    dire(lecture.getPos().toLong(), "boite");
                }
            }
            for (int d = 0; d <= PORTEE_ENTITES; d++) {
                long cle = ChunkPos.asLong(cx, cz - d);
                if (complet) {
                    for (int x = cx - 3; x <= cx + 3; x++) {
                        if (monde.getChunkSource().getChunkNow(x, cz - d) != null) {
                            dire(ChunkPos.asLong(x, cz - d), "plein");
                        }
                    }
                    ChunkHolder porteur = porteur(carte, cle);
                    if (porteur != null) {
                        // Les niveaux de billet atteints (33 : complet, 32 : qui tourne, 31 : entités qui tournent, 29 : billet d'engin)
                        // et les promotions faites : chunk accessible (statut FULL), chunk qui tourne, chunk dont les entités tournent.
                        int niveau = porteur.getTicketLevel();
                        if (niveau <= 33) {
                            dire(cle, "n33");
                        }
                        if (niveau <= 32) {
                            dire(cle, "n32");
                        }
                        if (niveau <= 31) {
                            dire(cle, "n31");
                        }
                        if (niveau <= 29) {
                            dire(cle, "n29");
                        }
                        if (porteur.getFullChunk() != null) {
                            dire(cle, "accessible");
                        }
                        if (porteur.getTickingChunk() != null) {
                            dire(cle, "tourne_b");
                        }
                        if (entitesTournent(porteur)) {
                            dire(cle, "tourne_e");
                        }
                    }
                }
                if (visibilite.containsKey(cle)) {
                    dire(cle, "notifie");
                }
                if (monde.areEntitiesLoaded(cle)) {
                    dire(cle, "charge");
                }
            }
            coutNs += System.nanoTime() - debut;
        }

        /** {@return vrai si les entités de ce chunk tournent : il est complet, ses voisins à deux chunks aussi} */
        private static boolean entitesTournent(ChunkHolder porteur) {
            return porteur != null && porteur.getEntityTickingChunkFuture()
                    .getNow(ChunkHolder.UNLOADED_LEVEL_CHUNK).left().isPresent();
        }

        private static void dire(long cle, String etape) {
            if (dites.computeIfAbsent(cle, k -> new HashSet<>()).add(etape)) {
                colonnes.add(System.currentTimeMillis() + "," + etape + "," + ChunkPos.getX(cle) + "," + ChunkPos.getZ(cle));
            }
        }

        private static boolean billetDeJoueur(Map<?, ?> billets, long cle) {
            return billets.get(cle) instanceof Iterable<?> pile && java.util.stream.StreamSupport.stream(pile.spliterator(), false)
                    .anyMatch(b -> ((net.minecraft.server.level.Ticket<?>) b).getType()
                            == net.minecraft.server.level.TicketType.PLAYER);
        }

        private static ChunkHolder porteur(ChunkMap carte, long cle) {
            try {
                if (visible == null) {
                    visible = ChunkMap.class.getDeclaredMethod("getVisibleChunkIfPresent", long.class);
                    visible.setAccessible(true);
                }
                return (ChunkHolder) visible.invoke(carte, cle);
            } catch (ReflectiveOperationException faute) {
                throw new IllegalStateException(faute);
            }
        }

        /** @param event un chunk vient d'entrer dans le monde du serveur */
        @SubscribeEvent
        public static void charge(ChunkEvent.Load event) {
            if (suit && !event.getLevel().isClientSide()) {
                charges[Math.abs(event.getChunk().getPos().x - colonneDeLEngin) <= 3 ? 0 : 1]++;
            }
        }

        /** @param event le paquet d'un chunk vient de partir vers un joueur */
        @SubscribeEvent
        public static void envoi(ChunkWatchEvent.Watch event) {
            long cle = event.getPos().toLong();
            if (suit) {
                envoisDuTick++;
                envoyees.add(cle);
                dire(cle, "envoi");
            } else if (EssaiPrediction.suitLesChunks()) {
                envoyees.add(cle);
            }
        }

        /** @param dossier le dossier du serveur, où s'écrit le relevé */
        static void ecrire(Path dossier) {
            SuiviDesChunks.ecrire(dossier, TICKS, "serveur", "ms,tick,vitesse,z,engin,joueur,centre,billets_devant,complets_devant,"
                    + "tournants_devant,envoyes_devant,envois,travail_ms,"
                    + "ticks_engin,appliquee,file,portee_entites,chunk_entites,retard_ms,taches,charges_couloir,charges_vue,promus_couloir,promus_vue,suit_devant,masque_suit,masque_entites,taches_serveur,boite,releve_us", ticks);
            SuiviDesChunks.ecrire(dossier, COLONNES, "serveur", "ms,etape,x,z", colonnes);
        }
    }

    /** Le côté client, sur le thread du jeu. */
    @Mod.EventBusSubscriber(modid = AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE, value = Dist.CLIENT)
    public static final class Client {

        private static final List<String> ticks = new ArrayList<>();
        private static final List<String> colonnes = new ArrayList<>();
        private static int recusDuTick;

        private Client() {}

        /**
         * Un tick du client au volant.
         *
         * @param minecraft le client
         * @param engin son véhicule, qui va vers -Z
         * @param predit vrai si la prédiction tourne
         */
        static void tick(Minecraft minecraft, AxionEntity engin, boolean predit) {
            ClientChunkCache chunks = minecraft.level.getChunkSource();
            Object garde = lire(ClientChunkCache.class, "storage", chunks);
            int centre = (int) lire(garde.getClass(), "viewCenterZ", garde);
            int cx = engin.chunkPosition().x;
            int cz = engin.chunkPosition().z;
            int devant = -1;
            while (devant < 40 && chunks.hasChunk(cx, cz - devant - 1)) {
                devant++;
            }
            net.minecraft.core.BlockPos joueur = minecraft.player.blockPosition();
            dev.axion.net.Prediction boucle = dev.axion.forge.client.ClientPrediction.loop();
            ticks.add(String.format(Locale.ROOT, "%d,%.2f,%d,%d,%d,%d,%d,%d,%d,%.0f,%d,%d,%d", System.currentTimeMillis(), engin.getZ(), cz,
                    joueur.getZ() >> 4, centre, devant, minecraft.level.hasChunkAt(joueur.getX(), joueur.getZ()) ? 1 : 0,
                    predit ? 1 : 0, recusDuTick, boucle == null ? -1.0 : boucle.latencyMillis(),
                    boucle == null ? -1L : boucle.lastAppliedSequence(), dev.axion.forge.client.ClientPrediction.lastQueued(),
                    dev.axion.forge.client.ClientPrediction.lastSentSequence()));
            recusDuTick = 0;
        }

        /** @param event un chunk vient d'entrer dans le monde du client : il est utilisable */
        @SubscribeEvent
        public static void recu(ChunkEvent.Load event) {
            if (event.getLevel().isClientSide() && EssaiPrediction.suitLesChunks()) {
                recusDuTick++;
                ChunkPos pos = event.getChunk().getPos();
                colonnes.add(System.currentTimeMillis() + ",recu," + pos.x + "," + pos.z);
            }
        }

        /** @param dossier le dossier du client, où s'écrit le relevé */
        static void ecrire(Path dossier) {
            SuiviDesChunks.ecrire(dossier, TICKS, "client",
                    "ms,z,engin,joueur,centre,devant,chunk_du_joueur,predit,recus,latence,sequence,file,envoyee", ticks);
            SuiviDesChunks.ecrire(dossier, COLONNES, "client", "ms,etape,x,z", colonnes);
        }
    }
}

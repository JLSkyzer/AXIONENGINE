package dev.axion.forge;

import dev.axion.bridge.NativeBridge;
import java.util.Collections;
import java.util.Map;
import java.util.WeakHashMap;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.AABB;

/**
 * Le support de chaque entité posée sur une assembly (ADR-178 D2, CAP-14) : l'assembly, le corps sur lequel elle repose, et
 * sa place dans le repère de ce corps. Il naît quand la collision arrête une entité vers le bas sur un corps, il meurt quand
 * elle quitte le sol, se pose sur un bloc ou s'éloigne : une entité n'a qu'un support à la fois. Il meurt aussi quand son assembly
 * est reliée à une autre compilation de sa definition (ADR-175 D5) : le rang de son corps n'y vaut plus rien.
 *
 * <p>Chaque côté tient le sien : une entité du serveur et celle du client sont deux objets. Ce registre ne déplace personne ;
 * le transport (D3 au client, D4 au serveur) le lit.
 */
public final class CarrySupports {

    /**
     * Un registre par côté : {@code Entity.equals} compare des identifiants, et en solo le joueur du client et celui du serveur
     * portent le même — un seul registre ferait effacer le support de l'un par l'autre.
     */
    private static final Map<Entity, Support> CLIENT = Collections.synchronizedMap(new WeakHashMap<>());

    private static final Map<Entity, Support> SERVER = Collections.synchronizedMap(new WeakHashMap<>());

    /** La portée de la pose sur le corps porteur, au-delà de {@code net.carry_tolerance} : le tremblement d'un corps posé. */
    public static final double SETTLE_SLACK = 0.1;

    private CarrySupports() {}

    private static Map<Entity, Support> of(boolean client) {
        return client ? CLIENT : SERVER;
    }

    /** Le support d'une entité. Les places se calculent après le déplacement : {@code null} tant qu'il ne l'a pas été. */
    public static final class Support {
        private final AxionEntity assembly;
        private final int body;
        /** La compilation de la definition où le support est né : le rang du corps ne vaut que là. */
        private final Object definition;
        private double[] local;
        private double[] support;
        private double[] previousLocal;
        private int lag = -1;
        /** Le collider touché sous l'entité, parmi ceux du corps, {@code -1} inconnu (ADR-216 D7). */
        private int collider = -1;
        /** La normale de la face touchée, du collider vers l'entité ; {@code null} inconnue. */
        private double[] normal;
        /** Ce que la surface sous elle a fait d'elle au dernier tick (ADR-216 D7) : ce que le diagnostic dit. */
        private dev.axion.physics.SurfaceCarry.Drive drive = dev.axion.physics.SurfaceCarry.Drive.NONE;
        /** La vitesse que le portage lui a donnée sur la surface au dernier tick, au monde, en blocs par seconde. */
        private double[] driven = new double[3];
        /** Les poses sur lesquelles l'entité se tient avant le pas de la simulation, celles dont il l'emmène ; {@code null} hors de là. */
        private double[] stoodOn;

        private Support(AxionEntity assembly, int body) {
            this.assembly = assembly;
            this.body = body;
            definition = assembly.carryDefinition();
        }

        /** {@return vrai si l'assembly est au monde et tient encore la compilation où le support est né} */
        boolean current() {
            return !assembly.isRemoved() && assembly.carryDefinition() == definition;
        }

        /**
         * {@return au serveur, le retard en ticks de la pose à laquelle le joueur est porté ({@code -1} sans) : celle que son
         * client dessine}
         */
        public int lag() {
            return lag;
        }

        /** {@return l'assembly porteuse} */
        public AxionEntity assembly() {
            return assembly;
        }

        /** {@return le rang du corps porteur} */
        public int body() {
            return body;
        }

        /** {@return le collider touché sous l'entité, parmi ceux de son corps, {@code -1} inconnu} */
        public int collider() {
            return collider;
        }

        /** {@return la normale de la face touchée sous l'entité, du collider vers elle, {@code null} inconnue} */
        public double[] normal() {
            return normal == null ? null : normal.clone();
        }

        /**
         * Retient le contact sous l'entité : le collider et la normale de la face, ce qui dit la surface mobile qui l'entraîne
         * (ADR-216 D7). Un contact avec un autre corps ne change rien : le support est celui de son corps.
         *
         * @param body le rang du corps touché
         * @param rank le rang du collider touché parmi ceux de ce corps, {@code -1} inconnu
         * @param face la normale de la face, trois valeurs ; nulle, inconnue
         */
        public void touch(int body, int rank, double[] face) {
            if (body != this.body || rank < 0 || face == null || (face[0] == 0.0 && face[1] == 0.0 && face[2] == 0.0)) {
                return;
            }
            collider = rank;
            normal = new double[] {face[0], face[1], face[2]};
        }

        /** {@return ce que la surface sous l'entité a fait d'elle au dernier tick} */
        public dev.axion.physics.SurfaceCarry.Drive drive() {
            return drive;
        }

        /** {@return la vitesse que la surface lui a donnée au dernier tick, au monde, en blocs par seconde ; nulle sans} */
        public double[] driven() {
            return driven.clone();
        }

        /**
         * Retient ce que la surface a fait de l'entité à ce tick.
         *
         * @param what ce qu'elle en dit
         * @param velocity la vitesse que le portage lui a donnée sur la surface, au monde, en blocs par seconde : ce qu'elle a
         *     parcouru, arrêtée par les blocs et les assemblies, sur la durée du tick
         */
        public void drove(dev.axion.physics.SurfaceCarry.Drive what, double[] velocity) {
            drive = what;
            driven = velocity.clone();
        }

        /**
         * Retient les poses sur lesquelles l'entité se tient au moment où la simulation va faire son pas ({@link
         * ServerCarry#followStep}).
         *
         * @param poses la pose de chaque corps, à la queue leu leu ; {@code null} : ce pas ne l'emmène pas
         */
        void standOn(double[] poses) {
            stoodOn = poses;
        }

        /** {@return les poses que {@link #standOn} a retenues, et les oublie : un pas n'emmène l'entité qu'une fois} */
        double[] takeStoodOn() {
            double[] taken = stoodOn;
            stoodOn = null;
            return taken;
        }

        /** {@return la place de l'entité dans le corps à la fin du dernier tick, {@code null} avant la première} */
        public double[] local() {
            return local == null ? null : local.clone();
        }

        /**
         * {@return le point où la boîte de l'entité s'appuie sur le corps, dans son repère, à la fin du dernier tick ; sa place,
         * faute de mieux ; {@code null} avant la première} Le proxy va à la vitesse de ce point ({@link
         * dev.axion.physics.CarriedMotion}).
         */
        public double[] supportLocal() {
            return support == null ? local() : support.clone();
        }

        /** {@return la place à la fin du tick d'avant, celle d'après au premier} */
        public double[] previousLocal() {
            return previousLocal == null ? local() : previousLocal.clone();
        }

        /**
         * Retient la place de l'entité à la fin d'un tick ; celle d'avant devient la précédente.
         *
         * @param place la place dans le repère du corps
         */
        public void place(double[] place) {
            place(place, place);
        }

        /**
         * Retient la place de l'entité et son point d'appui à la fin d'un tick ; la place d'avant devient la précédente.
         *
         * @param place la place dans le repère du corps
         * @param bearing le point d'appui de sa boîte, dans le repère du corps
         */
        public void place(double[] place, double[] bearing) {
            previousLocal = local == null ? place.clone() : local;
            local = place.clone();
            support = bearing.clone();
        }
    }

    /**
     * L'entité repose sur ce corps : le même garde ses places, un autre corps en prend de neuves. Le contact — le collider et
     * la face touchés — se retient dans les deux cas (ADR-216 D7).
     *
     * @param entity l'entité
     * @param assembly l'assembly porteuse
     * @param body le rang du corps
     * @param collider le rang du collider touché parmi ceux du corps, {@code -1} inconnu
     * @param normal la normale de la face touchée, du collider vers l'entité ; {@code null} inconnue
     */
    static void land(Entity entity, AxionEntity assembly, int body, int collider, double[] normal) {
        boolean client = entity.level().isClientSide();
        Map<Entity, Support> side = of(client);
        Support before;
        synchronized (side) {
            before = side.get(entity);
            if (before != null && before.assembly == assembly && before.body == body && before.current()) {
                before.touch(body, collider, normal);
                return;
            }
            Support landed = new Support(assembly, body);
            landed.touch(body, collider, normal);
            side.put(entity, landed);
        }
        // ADR-178 : les écouteurs du serveur apprennent ce qui monte et descend ; un corps change, pas l'assembly.
        if (!client && (before == null || before.assembly != assembly)) {
            if (before != null) {
                tell(before.assembly, entity, false);
            }
            tell(assembly, entity, true);
        }
    }

    /**
     * Au serveur : le joueur repose sur ce corps, tel qu'il était il y a {@code lag} ticks.
     *
     * @param entity le joueur
     * @param assembly l'assembly porteuse
     * @param body le rang du corps
     * @param lag le retard en ticks de la pose
     * @param collider le rang du collider touché parmi ceux du corps, {@code -1} inconnu
     * @param normal la normale de la face touchée ; {@code null} inconnue
     */
    static void landAt(Entity entity, AxionEntity assembly, int body, int lag, int collider, double[] normal) {
        land(entity, assembly, body, collider, normal);
        Support held = of(entity.level().isClientSide()).get(entity);
        if (held != null) {
            held.lag = lag;
        }
    }

    /** {@return une copie des supports du serveur, pour les porter} */
    static java.util.List<Map.Entry<Entity, Support>> serverEntries() {
        synchronized (SERVER) {
            return new java.util.ArrayList<>(SERVER.entrySet());
        }
    }

    /**
     * L'entité ne repose plus sur rien d'AXION.
     *
     * @param entity l'entité
     */
    static void clear(Entity entity) {
        boolean client = entity.level().isClientSide();
        Map<Entity, Support> side = of(client);
        if (side.isEmpty()) {
            return;
        }
        Support before = side.remove(entity);
        if (!client && before != null) {
            tell(before.assembly, entity, false);
        }
    }

    /**
     * Un monde se ferme : les entités qu'il portait, et celles de ses assemblies, ne reposent plus sur rien. Sans cela, ces
     * registres — à clé faible, mais dont la valeur tient l'assembly, donc le monde, donc la clé — retiennent le monde fermé
     * tant qu'une entité y repose. Aucun écouteur n'en est prévenu : ils le sont de la sortie des assemblies (R-1777).
     *
     * @param level le monde qui se ferme
     */
    static void closed(net.minecraft.world.level.Level level) {
        for (Map<Entity, Support> side : java.util.List.of(CLIENT, SERVER)) {
            synchronized (side) {
                side.entrySet().removeIf(entry -> entry.getKey().level() == level
                        || entry.getValue().assembly.level() == level);
            }
        }
    }

    /**
     * Le client oublie le support de son joueur : autre chose que le portage l'a déplacé (ADR-216, précision du 2026-12-23).
     *
     * @param player le joueur local
     */
    public static void forget(net.minecraft.world.entity.player.Player player) {
        clear(player);
    }

    /**
     * {@return les entités que cette assembly porte au serveur}
     *
     * @param assembly l'assembly
     */
    static java.util.List<Entity> carriedBy(AxionEntity assembly) {
        java.util.List<Entity> carried = new java.util.ArrayList<>();
        for (Map.Entry<Entity, Support> entry : serverEntries()) {
            if (entry.getValue().assembly == assembly && entry.getValue().current() && !entry.getKey().isRemoved()) {
                carried.add(entry.getKey());
            }
        }
        return carried;
    }

    private static void tell(AxionEntity assembly, Entity entity, boolean carried) {
        if (assembly.isRemoved()) {
            return;
        }
        var listeners = ContentListeners.carriers();
        if (listeners.isEmpty()) {
            return;
        }
        dev.axion.api.assembly.Assembly view = ForgeAxionApi.view(assembly);
        ContentListeners.notify(listeners, listener -> {
            if (carried) {
                listener.carried(view, entity);
            } else {
                listener.dropped(view, entity);
            }
        }, carried ? "la montée sur une assembly" : "la descente d'une assembly");
    }

    /**
     * {@return le support de cette entité, {@code null} si elle n'en a pas, ou si son assembly n'est plus au monde ou a changé de
     * definition}
     *
     * @param entity l'entité
     */
    public static Support of(Entity entity) {
        Map<Entity, Support> side = of(entity.level().isClientSide());
        if (side.isEmpty()) {
            return null;
        }
        Support held = side.get(entity);
        if (held != null && (!held.current() || held.assembly.level() != entity.level())) {
            clear(entity);
            return null;
        }
        return held;
    }

    /**
     * {@return la place d'une entité posée sur le corps porteur, puis le point où sa boîte s'appuie, dans le repère du corps : six
     * valeurs} (ADR-178 D6, précisions du 2026-12-13) La boîte descend sur le corps, ou en sort, par {@link #settle} ; droite,
     * elle s'appuie sur une face penchée par son coin d'amont ({@link dev.axion.physics.CarriedMotion#supportOffset}). Au
     * serveur, sur la pose du tick ; dans le monde prédit, sur la pose que le client voit.
     *
     * @param assembly l'assembly porteuse
     * @param poses la pose de chaque corps, à la queue leu leu
     * @param body le rang du corps porteur
     * @param box la boîte de l'entité, ses pieds à sa place
     */
    public static double[] settled(AxionEntity assembly, double[] poses, int body, AABB box) {
        return settled(assembly, poses, body, box, new double[4]);
    }

    /**
     * {@return la place et le point d'appui, comme l'autre forme} Écrit aussi le contact où la boîte s'appuie sur le corps
     * porteur : le rang du collider ({@code -1} sans appui), puis la normale de sa face — ce qui dit la surface mobile sous
     * l'entité (ADR-216 D7).
     *
     * @param assembly l'assembly porteuse
     * @param poses la pose de chaque corps, à la queue leu leu
     * @param body le rang du corps porteur
     * @param box la boîte de l'entité, ses pieds à sa place
     * @param contact quatre valeurs, écrites : le collider, puis la normale
     */
    public static double[] settled(AxionEntity assembly, double[] poses, int body, AABB box, double[] contact) {
        double[] normal = new double[3];
        int[] rank = {-1};
        double drop = settle(AxionEntities.collider(assembly), assembly.collisionKey(), poses, body, box,
                AxionEntities.carryTolerance() + SETTLE_SLACK, normal, rank);
        contact[0] = rank[0];
        System.arraycopy(normal, 0, contact, 1, 3);
        return dev.axion.physics.CarriedMotion.placeAndBearing(poses, body,
                new double[] {box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ}, drop, normal);
    }

    /**
     * {@return de combien la boîte descend pour reposer sur le corps porteur, à ces poses ; négatif, de combien elle remonte}
     * (ADR-178 D6, précision du 2026-12-13) Enfoncée dans ce corps par une surface qui se marche, elle en sort vers le haut, de
     * {@code profondeur / n_y}, comme la poussée de D5 ; au-dessus, elle descend de la part du balayage vers le bas avant le
     * premier contact, si ce contact est ce corps et une surface qui se marche. L'un et l'autre bornés à {@code reach} ; 0 dans
     * tout autre cas — une boîte déjà posée, un autre corps, un mur, rien sous elle, une definition que ce côté n'a pas
     * compilée. Au serveur ({@link ServerCarry}) comme dans le monde prédit du client.
     *
     * @param collider le balayage natif
     * @param key la definition compilée de l'assembly
     * @param poses la pose de chaque corps, à la queue leu leu
     * @param body le rang du corps porteur
     * @param box la boîte de l'entité
     * @param reach la portée, en blocs
     */
    static double settle(AxionEntities.Collider collider, long key, double[] poses, int body, AABB box, double reach) {
        return settle(collider, key, poses, body, box, reach, new double[3]);
    }

    /**
     * {@return de combien la boîte descend pour reposer sur le corps porteur ; voir l'autre forme} Écrit aussi la normale de la
     * face où elle s'appuie, du corps vers la boîte ; nulle quand elle ne s'appuie pas sur ce corps : elle dit par quel coin la
     * boîte, droite, tient sur une face penchée ({@link dev.axion.physics.CarriedMotion#supportOffset}).
     *
     * @param collider le balayage natif
     * @param key la definition compilée de l'assembly
     * @param poses la pose de chaque corps, à la queue leu leu
     * @param body le rang du corps porteur
     * @param box la boîte de l'entité
     * @param reach la portée, en blocs
     * @param normal trois valeurs, écrites
     */
    public static double settle(AxionEntities.Collider collider, long key, double[] poses, int body, AABB box,
            double reach, double[] normal) {
        return settle(collider, key, poses, body, box, reach, normal, new int[1]);
    }

    /**
     * {@return de combien la boîte descend pour reposer sur le corps porteur ; voir les autres formes} Écrit aussi le rang du
     * collider où elle s'appuie, {@code -1} sans appui sur ce corps (ADR-216 D7).
     *
     * @param collider le balayage natif
     * @param key la definition compilée de l'assembly
     * @param poses la pose de chaque corps, à la queue leu leu
     * @param body le rang du corps porteur
     * @param box la boîte de l'entité
     * @param reach la portée, en blocs
     * @param normal trois valeurs, écrites
     * @param rank une valeur, écrite
     */
    static double settle(AxionEntities.Collider collider, long key, double[] poses, int body, AABB box,
            double reach, double[] normal, int[] rank) {
        java.util.Arrays.fill(normal, 0, 3, 0.0);
        rank[0] = -1;
        if (poses == null || key == 0L) {
            return 0.0;
        }
        int count = poses.length / NativeBridge.COLLIDE_POSE;
        double[] input = {box.minX, box.minY, box.minZ, box.maxX, box.maxY, box.maxZ, 0.0, 0.0, 0.0};
        double[] out = new double[NativeBridge.COLLIDE_OUTPUT];
        if (collider.collide(key, NativeBridge.COLLIDE_PENETRATION, poses, count, input, out) == NativeBridge.OK
                && out[0] > 0.5) {
            if ((int) out[1] != body || out[4] < AssemblyCollision.WALKABLE) {
                return 0.0;
            }
            System.arraycopy(out, 3, normal, 0, 3);
            rank[0] = (int) out[6];
            return -Math.min(out[2] / out[4], reach);
        }
        input[7] = -reach;
        int code = collider.collide(key, NativeBridge.COLLIDE_SWEEP, poses, count, input, out);
        if (code != NativeBridge.OK || out[0] <= 0.5 || (int) out[1] != body || out[4] < AssemblyCollision.WALKABLE) {
            return 0.0;
        }
        System.arraycopy(out, 3, normal, 0, 3);
        rank[0] = (int) out[6];
        return Math.max(0.0, out[2]) * reach;
    }
}

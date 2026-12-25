package dev.axion.forge;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.WeakHashMap;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.AtomicInteger;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraftforge.api.distmarker.Dist;
import net.minecraftforge.event.entity.EntityJoinLevelEvent;
import net.minecraftforge.event.TickEvent;
import net.minecraftforge.event.entity.EntityLeaveLevelEvent;
import net.minecraftforge.event.level.LevelEvent;
import net.minecraftforge.eventbus.api.SubscribeEvent;
import net.minecraftforge.fml.common.Mod;

/**
 * Les assemblies vivantes de chaque monde, pour la collision des entités (ADR-178 D1, CAP-14).
 *
 * <p>{@code Entity.collide} est appelée pour chaque entité qui bouge, à chaque tick, dans un monde qui n'a presque
 * jamais d'assembly : tant qu'aucune n'est au monde — nulle part —, la question coûte la lecture d'un compteur. Sinon, les
 * assemblies du monde de l'entité se parcourent, et celles que son déplacement ne touche pas s'écartent par leur emprise.
 *
 * <p>Les deux côtés tiennent leur propre index : un monde du serveur et un monde du client sont deux objets.
 */
@Mod.EventBusSubscriber(modid = dev.axion.AxionMod.MODID, bus = Mod.EventBusSubscriber.Bus.FORGE)
public final class AssemblyIndex {

    private static final Map<Level, Set<AxionEntity>> BY_LEVEL = new WeakHashMap<>();
    /**
     * Les assemblies que leur monde a cessé de suivre sans les retirer — leur tronçon caché. Forge ne dit pas quand il
     * les suit de nouveau (bytecode de {@code PersistentEntitySectionManager}, Forge 47.4.23, lu le 2026-12-05) : chaque
     * tick les réconcilie (C-40 en fait autant pour leur corps, {@code BodyLedger}).
     */
    private static final Map<Level, Set<AxionEntity>> ASIDE = new WeakHashMap<>();
    private static final AtomicInteger TOTAL = new AtomicInteger();

    private AssemblyIndex() {}

    /** @param event une entité entre dans un monde : si c'est une assembly, elle s'inscrit */
    @SubscribeEvent
    public static void onJoin(EntityJoinLevelEvent event) {
        if (event.getEntity() instanceof AxionEntity assembly) {
            add(event.getLevel(), assembly);
        }
    }

    private static void add(Level level, AxionEntity assembly) {
        synchronized (BY_LEVEL) {
            if (BY_LEVEL.computeIfAbsent(level, ignored -> new CopyOnWriteArraySet<>()).add(assembly)) {
                TOTAL.incrementAndGet();
            }
        }
    }

    /** @param event une entité quitte un monde : si c'est une assembly, elle s'efface */
    @SubscribeEvent
    public static void onLeave(EntityLeaveLevelEvent event) {
        if (event.getEntity() instanceof AxionEntity assembly) {
            synchronized (BY_LEVEL) {
                Set<AxionEntity> here = BY_LEVEL.get(event.getLevel());
                if (here != null && here.remove(assembly)) {
                    TOTAL.decrementAndGet();
                }
                // Cachée, pas retirée : elle reviendra peut-être, sans que rien ne le dise.
                if (!assembly.isRemoved()) {
                    ASIDE.computeIfAbsent(event.getLevel(), ignored -> new HashSet<>()).add(assembly);
                }
            }
        }
    }

    /**
     * Un monde se ferme : ses assemblies ne sont plus à indexer, et le registre ne le tient plus. Une {@code WeakHashMap}
     * ne libère pas une clé que sa propre valeur retient : chaque assembly tient son monde, qui était la clé.
     *
     * @param event la fermeture d'un monde, du serveur ou du client
     */
    @SubscribeEvent
    public static void onLevelUnload(LevelEvent.Unload event) {
        if (event.getLevel() instanceof Level level) {
            synchronized (BY_LEVEL) {
                Set<AxionEntity> here = BY_LEVEL.remove(level);
                if (here != null) {
                    TOTAL.addAndGet(-here.size());
                }
                ASIDE.remove(level);
            }
            CarrySupports.closed(level);
        }
    }

    /**
     * @param event le début du tick d'un monde : ses assemblies mises de côté qu'il suit de nouveau se réinscrivent,
     *     celles qu'il a retirées depuis — déchargées avec leur tronçon — s'oublient
     */
    @SubscribeEvent
    public static void onLevelTick(TickEvent.LevelTickEvent event) {
        if (event.phase != TickEvent.Phase.START) {
            return;
        }
        Level level = event.level;
        List<AxionEntity> back = new ArrayList<>(1);
        synchronized (BY_LEVEL) {
            Set<AxionEntity> aside = ASIDE.get(level);
            if (aside == null || aside.isEmpty()) {
                return;
            }
            Iterator<AxionEntity> each = aside.iterator();
            while (each.hasNext()) {
                AxionEntity assembly = each.next();
                if (assembly.isRemoved()) {
                    each.remove();
                } else if (level.getEntity(assembly.getId()) == assembly) {
                    each.remove();
                    back.add(assembly);
                }
            }
        }
        for (AxionEntity assembly : back) {
            add(level, assembly);
        }
    }

    /** {@return le nombre d'assemblies vivantes, tous mondes confondus : 0 dans l'immense majorité des parties} */
    public static int total() {
        return TOTAL.get();
    }

    /**
     * {@return les assemblies de ce monde dont l'emprise touche la boîte} Une copie : la liste se parcourt pendant que le monde
     * en inscrit d'autres.
     *
     * @param level le monde
     * @param box la boîte, en coordonnées monde
     */
    public static List<AxionEntity> near(Level level, AABB box) {
        Set<AxionEntity> here;
        synchronized (BY_LEVEL) {
            here = BY_LEVEL.get(level);
        }
        if (here == null || here.isEmpty()) {
            return List.of();
        }
        List<AxionEntity> found = new ArrayList<>(2);
        for (AxionEntity assembly : here) {
            if (!assembly.isRemoved() && assembly.getBoundingBox().intersects(box)) {
                found.add(assembly);
            }
        }
        return found;
    }

    /**
     * {@return les assemblies vivantes de ce monde} Une copie.
     *
     * @param level le monde
     */
    static List<AxionEntity> all(Level level) {
        Set<AxionEntity> here;
        synchronized (BY_LEVEL) {
            here = BY_LEVEL.get(level);
        }
        if (here == null) {
            return List.of();
        }
        List<AxionEntity> alive = new ArrayList<>(here.size());
        for (AxionEntity assembly : here) {
            if (!assembly.isRemoved()) {
                alive.add(assembly);
            }
        }
        return alive;
    }

    /** {@return vrai si cette entité est une assembly : elle n'est jamais arrêtée par ses semblables} */
    static boolean isAssembly(Entity entity) {
        return entity instanceof AxionEntity;
    }
}

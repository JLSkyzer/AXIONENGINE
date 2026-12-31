package dev.axion.forge;

import com.mojang.logging.LogUtils;
import dev.axion.api.assembly.Assembly;
import dev.axion.api.damage.DamageListener;
import dev.axion.api.damage.DamageOutcome;
import dev.axion.api.damage.DamageRecord;
import dev.axion.content.ContentRegistry.ListenerEntry;
import dev.axion.damage.DamageJournal;
import dev.axion.damage.ImpactEvent;
import dev.axion.damage.Tickets;
import dev.axion.physics.PartDamageReport;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;

/**
 * Le dommage vu de Java (ADR-243) : ce que les écouteurs en disent avant le natif, les tickets que le natif résout après, et le
 * journal des gros dégâts. Le calcul reste dans le natif (C-35) ; ici ne se tient que ce qu'un mod peut juger, lire ou suivre.
 * Tout se passe sur le thread autoritatif.
 */
final class DamageHub {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Le journal des gros dégâts, réglé à chaque tick par {@code damage.log_size} et {@code damage.log_threshold_energy}. */
    static final DamageJournal JOURNAL = new DamageJournal(256, 100000f);

    private DamageHub() {}

    /**
     * Règle le journal depuis la configuration du runtime.
     *
     * @param runtime le runtime
     */
    static void configure(dev.axion.lifecycle.AxionRuntime runtime) {
        var config = runtime.outcome().config();
        JOURNAL.configure((int) config.getInt("damage.log_size"), (float) config.getFloat("damage.log_threshold_energy"));
    }

    /**
     * Juge un coup qui entre par Java : les écouteurs le voient un par un, dans l'ordre, et peuvent le réduire ou le refuser.
     *
     * @param assembly l'assembly frappée
     * @param hit le coup
     * @return le coup, réduit s'il l'a été, ou {@code null} s'il est refusé ; le ticket d'un coup refusé est résolu
     */
    static DamageIntake.Hit judge(AxionEntity assembly, DamageIntake.Hit hit) {
        List<ListenerEntry<DamageListener>> listeners = ContentListeners.damageListeners();
        if (listeners.isEmpty()) {
            return hit;
        }
        Assembly view = ForgeAxionApi.view(assembly);
        Optional<Entity> author = hit.author() == 0 ? Optional.empty()
                : Optional.ofNullable(assembly.level().getEntity(hit.author()));
        Vec3 point = new Vec3(hit.point()[0], hit.point()[1], hit.point()[2]);
        Vec3 normal = new Vec3(hit.normal()[0], hit.normal()[1], hit.normal()[2]);
        ImpactEvent event = new ImpactEvent(view, point, normal, hit.energy(), hit.flags(), hit.explosion(), hit.cause(),
                author);
        for (ListenerEntry<DamageListener> entry : listeners) {
            ContentListeners.call(entry.listener(), entry.modId(), "un impact à juger", () -> {
                entry.listener().impact(event);
                return null;
            }, null);
            if (event.cancelled()) {
                break;
            }
        }
        float factor = event.factor();
        if (!(factor > 0f)) {
            resolve(hit, Tickets.empty(DamageOutcome.Status.CANCELLED, hit.energy(), uuidOf(assembly, hit.author())));
            return null;
        }
        return factor < 1f ? hit.scaled(factor) : hit;
    }

    /**
     * Demande aux écouteurs qui jugent les chocs physiques le facteur de cette assembly pour ce tick.
     *
     * @param assembly l'assembly
     * @return le facteur de 0 à 1 : 1 sans écouteur qui juge
     */
    static float physicalFactor(AxionEntity assembly) {
        float factor = 1f;
        Assembly view = null;
        for (ListenerEntry<DamageListener> entry : ContentListeners.damageListeners()) {
            if (!ContentListeners.call(entry.listener(), entry.modId(), "les chocs physiques à juger",
                    entry.listener()::judgesPhysicalImpacts, false)) {
                continue;
            }
            if (view == null) {
                view = ForgeAxionApi.view(assembly);
            }
            Assembly judged = view;
            Float answer = ContentListeners.call(entry.listener(), entry.modId(), "les chocs physiques d'une assembly",
                    () -> entry.listener().physicalFactor(judged), 1.0f);
            factor *= clamp(answer);
        }
        return factor;
    }

    /** {@return le facteur ramené dans [0, 1] ; une valeur non finie vaut 1} */
    static float clamp(float factor) {
        if (!Float.isFinite(factor)) {
            return 1f;
        }
        return Math.max(0f, Math.min(1f, factor));
    }

    /** Résout le ticket d'un coup qu'une file pleine a perdu. */
    static void lost(DamageIntake.Hit hit) {
        resolve(hit, Tickets.empty(DamageOutcome.Status.LOST, hit.energy(), Optional.empty()));
    }

    private static void resolve(DamageIntake.Hit hit, DamageOutcome outcome) {
        if (hit.ticket() != null) {
            hit.ticket().resolve(outcome, failure -> LOGGER.error("AXION : une action de ticket de dommage a levé", failure));
        }
    }

    private static Optional<UUID> uuidOf(AxionEntity assembly, int id) {
        if (id == 0) {
            return Optional.empty();
        }
        Entity entity = assembly.level().getEntity(id);
        return entity == null ? Optional.empty() : Optional.of(entity.getUUID());
    }

    /**
     * Résout les tickets du tick : pour chaque assembly frappée, les parts que le natif a rapportées. Les coups du même auteur
     * sur la même assembly partagent leurs parts : le natif les répartit ensemble ; leur résultat le dit ({@code merged}).
     *
     * @param tracked les coups suivis du tick, par assembly
     * @param parts les rapports de parts du tick, par assembly
     */
    static void resolveTickets(Map<AxionEntity, List<DamageIntake.Hit>> tracked,
            Map<AxionEntity, List<PartDamageReport>> parts) {
        for (Map.Entry<AxionEntity, List<DamageIntake.Hit>> entry : tracked.entrySet()) {
            AxionEntity entity = entry.getKey();
            Map<Integer, List<DamageIntake.Hit>> byAuthor = new LinkedHashMap<>();
            for (DamageIntake.Hit hit : entry.getValue()) {
                byAuthor.computeIfAbsent(hit.author(), key -> new ArrayList<>()).add(hit);
            }
            for (Map.Entry<Integer, List<DamageIntake.Hit>> group : byAuthor.entrySet()) {
                List<DamageIntake.Hit> hits = group.getValue();
                DamageIntake.Hit first = hits.get(0);
                float energyIn = 0f;
                for (DamageIntake.Hit hit : hits) {
                    energyIn += hit.energy();
                }
                Optional<UUID> author = uuidOf(entity, group.getKey());
                DamageOutcome outcome;
                if (entity.isRemoved()) {
                    outcome = Tickets.empty(DamageOutcome.Status.LOST, energyIn, author);
                } else {
                    List<Tickets.Part> reports = new ArrayList<>();
                    for (PartDamageReport report : parts.getOrDefault(entity, List.of())) {
                        // Une réparation (seq 0, énergie nulle) n'est le fait d'aucun impact.
                        if (report.author() == group.getKey() && (report.seq() > 0 || report.energy() > 0f)) {
                            reports.add(new Tickets.Part(report.part(), report.from(), report.to(), report.health(),
                                    report.energy()));
                        }
                    }
                    outcome = Tickets.outcome(energyIn, reports, entity::partNameOf,
                            new Vec3(first.point()[0], first.point()[1], first.point()[2]),
                            new Vec3(first.normal()[0], first.normal()[1], first.normal()[2]), entity.getBoundingBox(),
                            author, hits.size() > 1);
                }
                for (DamageIntake.Hit hit : hits) {
                    resolve(hit, outcome);
                }
            }
        }
    }

    /** Ce qu'un rapport du natif dit d'une part, avec les mots de l'API. */
    private static DamageRecord record(long tick, AxionEntity entity, PartDamageReport report) {
        return new DamageRecord(tick, entity.level().dimension().location().toString(), entity.getUUID(),
                entity.definitionId(), entity.partNameOf(report.part()), report.energy(), report.from(), report.to(),
                report.health(), uuidOf(entity, report.author()));
    }

    /**
     * Dit aux écouteurs les parts qui viennent de changer d'étape (ADR-243 D17).
     *
     * @param tick le tick
     * @param entity l'assembly
     * @param reports les rapports des parts dont l'étape a changé ce tick
     */
    static void stagesChanged(long tick, AxionEntity entity, List<PartDamageReport> reports) {
        List<ListenerEntry<DamageListener>> listeners = ContentListeners.damageListeners();
        if (reports.isEmpty() || listeners.isEmpty()) {
            return;
        }
        Assembly view = ForgeAxionApi.view(entity);
        for (PartDamageReport report : reports) {
            DamageRecord record = record(tick, entity, report);
            ContentListeners.notify(listeners, listener -> listener.stageChanged(view, record),
                    "l'étape de la part " + record.part());
        }
    }

    /**
     * Note les gros dégâts du tick : le journal, le journal du serveur, et les écouteurs.
     *
     * @param tick le tick
     * @param parts les rapports de parts du tick, par assembly
     */
    static void journal(long tick, Map<AxionEntity, List<PartDamageReport>> parts) {
        for (Map.Entry<AxionEntity, List<PartDamageReport>> entry : parts.entrySet()) {
            AxionEntity entity = entry.getKey();
            for (PartDamageReport report : entry.getValue()) {
                if (!JOURNAL.heavy(report.energy())) {
                    continue;
                }
                DamageRecord record = record(tick, entity, report);
                JOURNAL.add(record);
                LOGGER.info("AXION : gros dégât au tick {} : {} ({}) part {} {} J, étape {} -> {}, santé {}{}", tick,
                        record.assembly(), record.definition(), record.part(), Math.round(record.energy()),
                        PartDamageReport.STAGES.get(Math.min(record.stageFrom(), PartDamageReport.STAGES.size() - 1)),
                        PartDamageReport.STAGES.get(Math.min(record.stageTo(), PartDamageReport.STAGES.size() - 1)),
                        Math.round(record.health() * 100f) / 100f,
                        record.author().map(who -> ", auteur " + who).orElse(""));
                ContentListeners.notify(ContentListeners.damageListeners(), listener -> listener.heavyDamage(record),
                        "un gros dégât");
            }
        }
    }
}

package dev.axion.forge;

import com.mojang.logging.LogUtils;
import dev.axion.persist.FieldBlob;
import dev.axion.persist.NativeFieldIo;
import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntSupplier;
import java.util.function.Supplier;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.NbtIo;
import net.minecraft.nbt.Tag;
import org.slf4j.Logger;

/**
 * Ce que la sauvegarde d'une assembly garde du champ de déformation et de l'état de dommage (22.2, ADR-241) : le champ de
 * chaque région (clé {@code axion:deform}), la santé, l'étape et l'énergie encaissée de chaque part, <strong>par nom de
 * part</strong> (clé {@code axion:parts}, CAP-38). L'écriture lit le natif, qui vide d'abord ses files ; la lecture rend tout
 * au natif, le tick qui suit la naissance du corps.
 *
 * <p>Tant que le corps n'est pas né, la sauvegarde réécrit ce que le NBT portait : une assembly qu'on décharge avant sa
 * création ne perd rien.
 */
final class FieldSaves {

    private static final Logger LOGGER = LogUtils.getLogger();

    /** Début du rapport que le natif dépose quand une relecture par nom n'est pas exacte. */
    private static final String REPORT = "E-7013";

    private static volatile Supplier<NativeFieldIo> io = () -> null;
    private static volatile IntSupplier maxBytes = () -> 0;

    /** Sauvegardes qui ont dépassé {@code persistence.max_bytes_per_assembly}, depuis le démarrage (ADR-241 D3). */
    private static final AtomicLong OVER_CAP = new AtomicLong();

    /** Les assemblies dont le dépassement est déjà dit : une fois chacune. */
    private static final Set<java.util.UUID> SAID = ConcurrentHashMap.newKeySet();

    private FieldSaves() {}

    /**
     * Branche le natif et la limite de taille.
     *
     * @param nativeIo le natif, {@code null} tant qu'il n'est pas prêt
     * @param limit {@code persistence.max_bytes_per_assembly}, {@code 0} sans plafond
     */
    static void register(Supplier<NativeFieldIo> nativeIo, IntSupplier limit) {
        io = nativeIo;
        maxBytes = limit;
    }

    /** {@return vrai si le natif est prêt à lire et à rendre un champ} */
    static boolean ready() {
        return io.get() != null;
    }

    /** {@return le nombre de sauvegardes qui ont dépassé le plafond de taille, depuis le démarrage} */
    static long overCap() {
        return OVER_CAP.get();
    }

    /**
     * {@return vrai si le NBT garde un champ ou un état de dommage à rendre au natif}
     *
     * @param stored les clés {@code axion:*}
     */
    static boolean pending(CompoundTag stored) {
        return stored.contains(AssemblyTags.DEFORM, Tag.TAG_BYTE_ARRAY) || stored.contains(AssemblyTags.PARTS, Tag.TAG_COMPOUND);
    }

    /**
     * Écrit le champ et l'état des parts d'une assembly dont le corps existe. Le natif vide d'abord ses files : la sauvegarde
     * ne porte aucun choc en vol (ADR-241 D5). Sans corps, ou sans rien à garder, ce que le NBT portait reste.
     *
     * @param entity l'assembly
     * @param stored les clés {@code axion:*}, modifiées en place
     */
    static void save(AxionEntity entity, CompoundTag stored) {
        NativeFieldIo natives = io.get();
        if (natives == null) {
            return;
        }
        if (save(() -> natives.write(AssemblyRuntime.handleIndexOf(entity), AssemblyRuntime.GENERATION),
                entity.fieldRestoreWaiting(), entity.damagePartNames(), stored)) {
            measure(entity.getUUID(), entity.definitionId(), stored);
        }
    }

    /**
     * Écrit dans le NBT ce que le natif sait du champ et des parts, sauf tant que le NBT attend d'être rendu au natif : un corps
     * né depuis un tick, dont le natif n'a pas encore reçu l'état sauvegardé, rapporte un état neuf (santé pleine, aucun champ),
     * et l'écrire par-dessus ferait perdre à l'assembly ce que sa sauvegarde gardait, puis le rendrait au natif perdu (ADR-241
     * D4). Un chargement suivi d'une sauvegarde dans le tick (arrêt du serveur, déchargement d'un tronçon, sauvegarde
     * automatique) y passe.
     *
     * @param read lit l'instantané du natif ; n'est pas appelé quand la restauration attend
     * @param restoreWaiting vrai si le NBT garde un état que le natif n'a pas encore reçu
     * @param names les parts de la definition, dans l'ordre du {@code DEFN}
     * @param stored les clés {@code axion:*}, modifiées en place
     * @return vrai si le NBT a été réécrit depuis le natif
     */
    static boolean save(Supplier<byte[]> read, boolean restoreWaiting, List<String> names, CompoundTag stored) {
        if (restoreWaiting) {
            return false;
        }
        byte[] written = read.get();
        if (written == null) {
            return false;
        }
        FieldBlob.Split split = FieldBlob.split(written);
        if (FieldBlob.regionCount(split.snapshot()) > 0) {
            stored.putByteArray(AssemblyTags.DEFORM, FieldBlob.byName(split.snapshot()));
        } else {
            stored.remove(AssemblyTags.DEFORM);
        }
        AssemblyTags.putParts(stored, names, split.parts());
        return true;
    }

    /**
     * Mesure ce que l'assembly pèse une fois sauvegardée et le dit si elle dépasse {@code persistence.max_bytes_per_assembly}
     * (R-1747). Rien n'est sacrifié : ni le champ ni l'état des parts ne se tronquent (R-1701, ADR-241 D3) ; {@code stored} n'est
     * jamais modifié ici.
     *
     * @param id l'assembly
     * @param definition sa definition, pour le message
     * @param stored les clés {@code axion:*} qui vont s'écrire
     * @return vrai si l'état dépasse le plafond que {@link #register} a reçu
     */
    static boolean measure(java.util.UUID id, Object definition, CompoundTag stored) {
        return measure(id, definition, stored, maxBytes.getAsInt(), LOGGER::warn);
    }

    /**
     * Comme {@link #measure(java.util.UUID, Object, CompoundTag)}, avec le plafond et la voix donnés : {@code say} reçoit le
     * message d'{@code E-1750}, une fois par assembly tant qu'elle reste au-dessus du plafond, et de nouveau si elle redescend puis
     * le dépasse encore.
     *
     * @param limit {@code persistence.max_bytes_per_assembly}, {@code 0} sans plafond
     * @param say reçoit le message lisible du dépassement
     */
    static boolean measure(java.util.UUID id, Object definition, CompoundTag stored, int limit,
            java.util.function.Consumer<String> say) {
        if (limit <= 0) {
            SAID.remove(id);
            return false;
        }
        int size = sizeOf(stored);
        if (size <= limit) {
            SAID.remove(id);
            return false;
        }
        OVER_CAP.incrementAndGet();
        if (SAID.add(id)) {
            say.accept("AXION : E-1750 assembly " + id + " de " + definition + " — état sauvegardé de " + size
                    + " octets, au-delà de persistence.max_bytes_per_assembly (" + limit + ") : écrit en entier, rien n'est"
                    + " tronqué ; relevez la limite ou réparez l'assembly");
        }
        return true;
    }

    /** {@return les octets que le NBT écrit pour ces clés} */
    static int sizeOf(CompoundTag stored) {
        try {
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            NbtIo.write(stored, new DataOutputStream(bytes));
            return bytes.size();
        } catch (IOException impossible) {
            throw new IllegalStateException("une écriture en mémoire ne peut pas échouer", impossible);
        }
    }

    /**
     * Rend au natif le champ et l'état des parts que le NBT garde, une fois le corps né. Les parts se retrouvent par nom ; une
     * part que la definition n'a plus se nomme et reste dans le NBT.
     *
     * @param entity l'assembly
     * @param stored les clés {@code axion:*}
     * @return vrai si le natif a accepté ; faux : refusé, rien n'a changé, le NBT garde ce qu'il portait
     */
    static boolean restore(AxionEntity entity, CompoundTag stored) {
        NativeFieldIo natives = io.get();
        if (natives == null) {
            return false;
        }
        byte[] snapshot = stored.contains(AssemblyTags.DEFORM, Tag.TAG_BYTE_ARRAY)
                ? stored.getByteArray(AssemblyTags.DEFORM) : FieldBlob.empty();
        List<FieldBlob.Part> parts = AssemblyTags.parts(stored, entity.damagePartNames(),
                note -> LOGGER.warn("AXION : assembly {} de {} — {}", entity.getUUID(), entity.definitionId(), note));
        int code = natives.apply(AssemblyRuntime.handleIndexOf(entity), AssemblyRuntime.GENERATION,
                FieldBlob.join(snapshot, parts));
        String message = natives.message();
        if (code != 0) {
            LOGGER.warn("AXION : E-1751 assembly {} de {} — champ et dommage sauvegardés refusés par le natif (code {}) : {}",
                    entity.getUUID(), entity.definitionId(), code, message);
            return false;
        }
        if (message.startsWith(REPORT)) {
            LOGGER.warn("AXION : assembly {} de {} — {}", entity.getUUID(), entity.definitionId(), message);
        }
        entity.fieldRestored();
        return true;
    }
}

package dev.axion.forge;

import dev.axion.entity.AssemblyBinding;
import dev.axion.entity.CustomTable;
import dev.axion.net.SnapshotMessage;
import dev.axion.render.InstanceView;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.OptionalDouble;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.function.LongSupplier;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import org.joml.Quaternionf;
import org.joml.Quaternionfc;
import org.joml.Vector3f;

/**
 * NBT et données d'apparition d'une AxionEntity (PARTIE 22.2, R-703).
 *
 * <p>Toutes les clés d'AXION commencent par {@code axion:}. L'entité en garde
 * une copie et la réécrit <strong>telle quelle</strong> : seules version,
 * definition et état ({@link PersistedState}) ont un composant qui les écrit, mais
 * une clé posée par une version ultérieure ne doit pas disparaître parce que
 * cette version-ci ne la comprend pas (R-1710).
 */
final class AssemblyTags {

    /** Préfixe de toute clé NBT d'AXION. */
    static final String PREFIX = "axion:";

    /** Version du schéma NBT. */
    static final String VERSION = "axion:v";

    /** Identifiant 64 bits de la definition. */
    static final String DEFINITION = "axion:def";

    /** Révision de la definition à laquelle l'état a été sauvegardé : un entier (ADR-175 D3). */
    static final String REVISION = "axion:rev";

    /** Empreinte SHA-256 du contenu de la definition à la sauvegarde : un texte hexadécimal (ADR-175 D3). */
    static final String SHA = "axion:sha";

    /** Orientation du corps : quaternion {@code (x, y, z, w)}, quatre flottants (R-461). */
    static final String ROTATION = "axion:rot";

    /** Données personnalisées des mods : une table CBOR, absente si elle est vide (ADR-153 D7). */
    static final String CUSTOM = "axion:custom";

    /** Variables gardées (ADR-163 D2) : à chaque nom de variable {@code persist}, sa valeur ; absente sans elles. */
    static final String VARIABLES = "axion:vars";

    /**
     * Modificateurs posés (ADR-167 D7) : la liste, dans l'ordre de leur pose, de ceux que l'API ou la commande ont
     * posés ; absente sans eux.
     */
    static final String PARAMETERS = "axion:params";

    /** Figée (ADR-183 D3) : un booléen vrai ; absente sans le gel. Toujours écrit avec le gel, pour une version d'avant. */
    static final String FROZEN = "axion:frozen";

    /**
     * Les causes du gel (ADR-183, question K) : la liste, dans l'ordre de leur pose, de celles qui tiennent l'assembly
     * figée ; absente sans gel. Une sauvegarde sans elle, mais figée, se relit figée par {@code axion:admin}.
     */
    static final String FREEZE_CAUSES = "axion:freeze_causes";

    /** Les vitesses maximales forcées par l'API (ADR-211 D4) : une table cause → m/s ; absente sans elles. */
    static final String FORCED_SPEEDS = "axion:vmax";

    /**
     * L'échelle des distances propre que des causes de l'API posent (A181, CAP-117) : une table cause →
     * {@code {scale, axes, near, far}} ; absente sans elles.
     */
    static final String OWN_DISTANCE_SCALES = "axion:dscale";

    /** Le carburant et la batterie (ADR-176 D3) : {@code {fuel, battery}}, en {@code double}. */
    static final String ENERGY = "axion:energy";

    /**
     * Le facteur d'échelle de l'instance (ADR-189 D4), en {@code double} de 0,1 à 10 ; absente, il vaut 1. Une clé
     * optionnelle du schéma 6 : un lecteur d'avant l'ignore et rend l'instance à l'échelle de sa definition.
     */
    static final String SCALE = "axion:scale";

    /** Qui a demandé le facteur d'échelle (ADR-201 D3), {@code espace:chemin} ; absente tant que personne ne l'a changé. */
    static final String SCALE_CAUSE = "axion:scale_cause";

    /**
     * La distance de dessin de l'instance (ADR-194 D4), en {@code double} de 0 à 100 000 blocs ; absente, celle de la
     * definition.
     */
    static final String RENDER_DISTANCE = "axion:render_distance";

    /** Le biais de LOD de l'instance (ADR-194 D4), en {@code int} de -2 à 3 ; absente, celui de la definition. */
    static final String LOD_BIAS = "axion:lod_bias";

    /** L'usure des pneus (ADR-176 D4) : un compound {@code <node de la roue> : double}, par nom de roue. */
    static final String WHEELS = "axion:wheels";

    /**
     * La position des roues escamotables (CAP-100, ADR-228) : un compound {@code <node de la roue> : double}, de 0 (sortie)
     * à 1 (rangée), des seules roues qui ne sont pas sorties ; absente si toutes le sont.
     */
    static final String RETRACTIONS = "axion:retractions";

    /**
     * Le niveau suivi de chaque propulseur direct (ADR-204 D8, schéma NBT 7) : un compound {@code <nom> : double}, dans
     * [-1, 1] ; absente sans propulseur.
     */
    static final String THRUSTERS = "axion:thrusters";

    /**
     * La masse que l'API a posée sur chaque charge portée (ADR-217 D7), clé optionnelle du schéma NBT 8 : un compound
     * {@code <nom> : double}, en kg ; absente tant que l'API n'en tient aucune.
     */
    static final String LOADS = "axion:loads";

    /** Le niveau de chaque ballast, par nom (ADR-213 D7) ; clé facultative. */
    static final String BALLASTS = "axion:ballasts";

    /**
     * L'état que chaque bogie moteur garde, par nom (ADR-218 D6, tranche 8) : un compound {@code <nom> : compound}, dont
     * {@code reverse} (octet, 1 : l'inverseur de la traction est en marche arrière) ; clé facultative, absente tant que
     * l'inverseur est en marche avant.
     */
    static final String BOGIES = "axion:bogies";

    /**
     * La température du moteur, des propulseurs et de l'air chaud, par clé (ADR-214 D6, D7) : {@code engine},
     * {@code thruster.<nom>}, {@code envelope.<nom>}, en K ; clé facultative.
     */
    static final String TEMPERATURES = "axion:temperatures";

    /** ADR-216 D4 : la commande de l'API sur chaque joint, par nom. */
    static final String JOINT_COMMANDS = "axion:joint_commands";
    private static final String TARGET = "target";
    private static final String SPEED = "speed";
    private static final String MAX_FORCE = "max_force";

    /**
     * Contrôleurs de véhicule attachés par l'API (ADR-167 D7, D9) : leurs identifiants, dans l'ordre de l'attache ;
     * absente sans eux.
     */
    static final String CONTROLLERS = "axion:ctrls";

    /**
     * Attaches que l'assembly a posées (ADR-171 D7, R-692) : socket, autre extrémité ou bloc, type, longueur, mod ;
     * absente sans elles.
     */
    static final String ATTACHMENTS = "axion:atts";

    /**
     * Le champ de déformation de chaque région (22.3, ADR-241 D2) : l'instantané compact du natif, version 2, portée « relu par
     * nom ». Absente sans déformation.
     */
    static final String DEFORM = "axion:deform";

    /**
     * L'état de dommage de chaque part, <strong>par nom de part</strong> (CAP-38, ADR-241 D4) : étape, points de santé,
     * énergies de structure et de surface reçues, en nombres complets. Absente sans dommage déclaré.
     */
    static final String PARTS = "axion:parts";

    /** Les sièges qu'une étape de part a condamnés, par nom de siège (ADR-236 D12, ADR-241 D4). Absente sans. */
    static final String SEATS_OFF = "axion:seats_off";

    /**
     * Qui a posé le véhicule (ADR-241 D7) : l'identifiant du joueur, quatre entiers. Le poseur seulement : ni clé, ni
     * propriété. Absente d'un véhicule que personne n'a posé.
     */
    static final String PLACER = "axion:placer";

    /**
     * L'état de départ de la definition (CAP-129, ADR-241 D9) n'a pas encore été donné : l'assembly est née, mais son corps
     * n'existe pas encore. Absente une fois donné.
     */
    static final String INITIAL = "axion:initial";

    /** Un nom de socket ou de type gardé : la forme d'un nom de la definition, borné. */
    private static final java.util.regex.Pattern ATTACHMENT_NAME = java.util.regex.Pattern.compile("[ -~]{1,64}");

    /** La forme de l'identifiant d'un contrôleur. */
    private static final java.util.regex.Pattern CONTROLLER_ID =
            java.util.regex.Pattern.compile("[a-z0-9_.-]+:[a-z0-9/._-]+");

    /** En deçà, un quaternion n'a pas de direction : il ne décrit aucune rotation. */
    private static final float MIN_QUATERNION_NORM_SQUARED = 1e-6f;

    /** Écart du carré de la norme à 1 en deçà duquel un quaternion est tenu pour unitaire. */
    private static final float UNIT_TOLERANCE = 1e-6f;

    /** Longueur maximale d'un identifiant transmis, celle des chaînes réseau de Minecraft. */
    static final int MAX_ID_CHARS = 32767;

    /**
     * Ce que le client reçoit à l'apparition : {@code S2C_AssemblySpawn} (ADR-150 D2), la position mise à
     * part, que Minecraft porte.
     *
     * @param definitionId identifiant de la definition, ou description d'une
     *     definition inconnue
     * @param inert l'entité est inerte
     * @param rotation orientation du corps
     * @param boundsMin coin minimal de l'emprise, relatif à la position, ou {@code null} si aucune
     * @param boundsMax coin maximal de l'emprise, relatif à la position, ou {@code null} si aucune
     */
    record SpawnState(String definitionId, boolean inert, Quaternionf rotation, Vector3f boundsMin, Vector3f boundsMax) {}

    private AssemblyTags() {}

    /** {@return une copie des clés {@code axion:*} d'un NBT d'entité} */
    static CompoundTag extract(CompoundTag entity) {
        CompoundTag stored = new CompoundTag();
        for (String key : entity.getAllKeys()) {
            if (key.startsWith(PREFIX)) {
                Tag value = entity.get(key);
                if (value != null) {
                    stored.put(key, value.copy());
                }
            }
        }
        return stored;
    }

    /** Réécrit les clés gardées dans un NBT d'entité. */
    static void restore(CompoundTag stored, CompoundTag entity) {
        for (String key : stored.getAllKeys()) {
            Tag value = stored.get(key);
            if (value != null) {
                entity.put(key, value.copy());
            }
        }
    }

    /** {@return la version de schéma, si le NBT en porte une entière} */
    static OptionalInt version(CompoundTag stored) {
        return stored.contains(VERSION, Tag.TAG_INT)
                ? OptionalInt.of(stored.getInt(VERSION))
                : OptionalInt.empty();
    }

    /** {@return l'identifiant de definition, si le NBT en porte un} */
    static OptionalLong definition(CompoundTag stored) {
        return stored.contains(DEFINITION, Tag.TAG_LONG)
                ? OptionalLong.of(stored.getLong(DEFINITION))
                : OptionalLong.empty();
    }

    /**
     * {@return la table des données personnalisées gardée, vide si le NBT n'en porte pas} Une clé
     * {@code axion:custom} qui n'est pas un tableau d'octets rend la table illisible : gardée telle
     * quelle, rien ne s'y écrit.
     *
     * @param limit plafond {@code persistence.max_custom_bytes}, en octets
     * @param readOnly vrai pour la table d'une assembly inerte
     */
    static CustomTable custom(CompoundTag stored, LongSupplier limit, boolean readOnly) {
        if (!stored.contains(CUSTOM)) {
            return CustomTable.read(null, limit, readOnly);
        }
        if (!stored.contains(CUSTOM, Tag.TAG_BYTE_ARRAY)) {
            return CustomTable.unreadable(CUSTOM + " n'est pas un tableau d'octets");
        }
        return CustomTable.read(stored.getByteArray(CUSTOM), limit, readOnly);
    }

    /**
     * Écrit la table des données personnalisées si une écriture l'a changée, et la retire si elle est
     * vide ; inchangée, la clé lue reste telle quelle.
     */
    static void putCustom(CompoundTag stored, CustomTable table) {
        if (table.changed()) {
            table.encoded().ifPresentOrElse(bytes -> stored.putByteArray(CUSTOM, bytes), () -> stored.remove(CUSTOM));
        }
    }

    /**
     * {@return les clés gardées, migrées au schéma courant quand une fonction explicite le permet
     * (R-1710)} Toute autre version reste telle quelle : postérieure, l'entité sera inerte et réécrite
     * à l'identique ; antérieure à 2, aucune version d'AXION ne l'a écrite.
     */
    static CompoundTag migrate(CompoundTag stored) {
        CompoundTag migrated = version(stored).orElse(-1) == 2 ? migrate2To3(stored) : stored;
        migrated = version(migrated).orElse(-1) == 3 ? migrate3To4(migrated) : migrated;
        migrated = version(migrated).orElse(-1) == 4 ? migrate4To5(migrated) : migrated;
        migrated = version(migrated).orElse(-1) == 5 ? migrate5To6(migrated) : migrated;
        migrated = version(migrated).orElse(-1) == 6 ? migrate6To7(migrated) : migrated;
        migrated = version(migrated).orElse(-1) == 7 ? migrate7To8(migrated) : migrated;
        migrated = version(migrated).orElse(-1) == 8 ? migrate8To9(migrated) : migrated;
        return version(migrated).orElse(-1) == 9 ? migrate9To10(migrated) : migrated;
    }

    /**
     * Le schéma 9 passe au 10 (ADR-241) : il ne portait ni le champ de déformation, ni l'état des parts, ni les sièges
     * condamnés, ni le poseur. Une assembly de ce schéma est déjà née : son état de départ ne se rejoue pas, et ses parts
     * repartent de la pleine santé. Toute clé est gardée ; seule la version change.
     */
    private static CompoundTag migrate9To10(CompoundTag stored) {
        CompoundTag migrated = stored.copy();
        migrated.putInt(VERSION, 10);
        return migrated;
    }

    /**
     * Écrit l'état de chaque part, par nom (ADR-241 D4). Le nom vient de l'ordre du {@code DEFN} ; une part dont le rang n'a
     * pas de nom n'est pas écrite. Les parts que le NBT portait sous un nom que la definition n'a plus restent : une
     * definition qui les retrouve les reprend (CAP-38).
     *
     * @param stored les clés gardées
     * @param names les noms des parts, dans l'ordre du {@code DEFN}
     * @param parts l'état que le natif a lu
     */
    static void putParts(CompoundTag stored, java.util.List<String> names,
            java.util.List<dev.axion.persist.FieldBlob.Part> parts) {
        if (parts.isEmpty()) {
            return;
        }
        CompoundTag kept = stored.contains(PARTS, Tag.TAG_COMPOUND) ? stored.getCompound(PARTS).copy() : new CompoundTag();
        for (dev.axion.persist.FieldBlob.Part part : parts) {
            if (part.rank() < 0 || part.rank() >= names.size()) {
                continue;
            }
            CompoundTag entry = new CompoundTag();
            entry.putByte("stage", (byte) part.stage());
            entry.putFloat("health", part.health());
            entry.putDouble("structure", part.structure());
            entry.putDouble("surface", part.surface());
            kept.put(names.get(part.rank()), entry);
        }
        stored.put(PARTS, kept);
    }

    /**
     * {@return l'état des parts que la definition a, au rang qu'elles y ont aujourd'hui} Une entrée dont le nom n'est plus
     * une part, ou dont les valeurs sont impossibles (étape inconnue, santé ou énergie négative ou non finie), est laissée de
     * côté et nommée à {@code note} : elle reste dans le NBT.
     *
     * @param stored les clés gardées
     * @param names les noms des parts, dans l'ordre du {@code DEFN}
     * @param note reçoit chaque mise de côté
     */
    static java.util.List<dev.axion.persist.FieldBlob.Part> parts(CompoundTag stored, java.util.List<String> names,
            java.util.function.Consumer<String> note) {
        if (!stored.contains(PARTS, Tag.TAG_COMPOUND)) {
            return java.util.List.of();
        }
        CompoundTag kept = stored.getCompound(PARTS);
        java.util.List<dev.axion.persist.FieldBlob.Part> parts = new java.util.ArrayList<>();
        for (String name : kept.getAllKeys()) {
            int rank = names.indexOf(name);
            if (rank < 0) {
                note.accept("la part « " + name + " » gardée n'est plus dans la definition : laissée de côté");
                continue;
            }
            CompoundTag entry = kept.getCompound(name);
            int stage = entry.getByte("stage");
            float health = entry.getFloat("health");
            double structure = entry.getDouble("structure");
            double surface = entry.getDouble("surface");
            if (stage < 0 || stage > 5 || !Float.isFinite(health) || health < 0f || !Double.isFinite(structure)
                    || structure < 0.0 || !Double.isFinite(surface) || surface < 0.0) {
                note.accept("la part « " + name + " » gardée est impossible : laissée de côté");
                continue;
            }
            parts.add(new dev.axion.persist.FieldBlob.Part(rank, stage, health, structure, surface));
        }
        parts.sort(java.util.Comparator.comparingInt(dev.axion.persist.FieldBlob.Part::rank));
        return java.util.List.copyOf(parts);
    }

    /**
     * Écrit les sièges condamnés, par nom. Ceux que le NBT portait et que la definition ne nomme plus restent.
     *
     * @param stored les clés gardées
     * @param disabled les noms des sièges condamnés que la definition connaît
     * @param known les noms de tous ses sièges
     */
    static void putSeatsOff(CompoundTag stored, java.util.List<String> disabled, java.util.List<String> known) {
        java.util.Set<String> names = new java.util.TreeSet<>(disabled);
        for (String kept : seatsOff(stored)) {
            if (!known.contains(kept)) {
                names.add(kept);
            }
        }
        if (names.isEmpty()) {
            stored.remove(SEATS_OFF);
            return;
        }
        ListTag list = new ListTag();
        names.forEach(name -> list.add(net.minecraft.nbt.StringTag.valueOf(name)));
        stored.put(SEATS_OFF, list);
    }

    /** {@return les noms des sièges condamnés que le NBT garde} */
    static java.util.List<String> seatsOff(CompoundTag stored) {
        if (!stored.contains(SEATS_OFF, Tag.TAG_LIST)) {
            return java.util.List.of();
        }
        ListTag list = stored.getList(SEATS_OFF, Tag.TAG_STRING);
        java.util.List<String> names = new java.util.ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            names.add(list.getString(i));
        }
        return java.util.List.copyOf(names);
    }

    /** Garde qui a posé le véhicule (ADR-241 D7). */
    static void putPlacer(CompoundTag stored, java.util.UUID placer) {
        if (placer == null) {
            stored.remove(PLACER);
        } else {
            stored.putUUID(PLACER, placer);
        }
    }

    /** {@return qui a posé le véhicule, vide si personne ou si la clé est illisible} */
    static java.util.Optional<java.util.UUID> placer(CompoundTag stored) {
        return stored.hasUUID(PLACER) ? java.util.Optional.of(stored.getUUID(PLACER)) : java.util.Optional.empty();
    }

    /**
     * Le schéma 8 passe au 9 (ADR-219 D8) : il ne portait pas la marche d'un marcheur, qui repart de son repos. Toute clé
     * est gardée ; seule la version change.
     */
    private static CompoundTag migrate8To9(CompoundTag stored) {
        CompoundTag migrated = stored.copy();
        migrated.putInt(VERSION, 9);
        return migrated;
    }

    /**
     * Le schéma 7 passe au 8 (ADR-216 D4) : il ne portait pas la position des moteurs commandés, qui repartent de la
     * position de leur joint. Toute clé est gardée ; seule la version change.
     */
    private static CompoundTag migrate7To8(CompoundTag stored) {
        CompoundTag migrated = stored.copy();
        migrated.putInt(VERSION, 8);
        return migrated;
    }

    /**
     * Le schéma 6 passe au 7 (ADR-204 D8) : il ne portait pas le niveau des propulseurs, qui repartent éteints. Toute clé
     * est gardée ; seule la version change.
     */
    private static CompoundTag migrate6To7(CompoundTag stored) {
        CompoundTag migrated = stored.copy();
        migrated.putInt(VERSION, 7);
        return migrated;
    }

    /**
     * Le schéma 5 passe au 6 (ADR-175 D1) : ses corps et ses joints n'ont pas de nom. La migration n'en invente pas : la
     * restauration les nomme d'après la definition chargée, qui lit les index contre elle ({@code StateMatching}). Toute
     * clé est gardée ; seule la version change.
     */
    private static CompoundTag migrate5To6(CompoundTag stored) {
        CompoundTag migrated = stored.copy();
        migrated.putInt(VERSION, 6);
        return migrated;
    }

    /**
     * Le schéma 4 passe au 5 (ADR-167 D7) : il ne portait pas de modificateurs, et la migration n'en invente pas. Toute
     * clé est gardée ; seule la version change.
     */
    private static CompoundTag migrate4To5(CompoundTag stored) {
        CompoundTag migrated = stored.copy();
        migrated.putInt(VERSION, 5);
        return migrated;
    }

    /**
     * {@return les modificateurs gardés, dans l'ordre de leur pose ; vide sans {@code axion:params}} Une entrée
     * illisible — un champ manquant, une opération inconnue, une cause mal formée, une quantité non finie — est
     * ignorée : un NBT ne fait pas foi (obligation 3.13).
     */
    static java.util.List<dev.axion.api.assembly.Modifier> parameters(CompoundTag stored) {
        java.util.List<dev.axion.api.assembly.Modifier> saved = new java.util.ArrayList<>();
        if (!stored.contains(PARAMETERS, Tag.TAG_LIST)) {
            return saved;
        }
        ListTag list = stored.getList(PARAMETERS, Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            if (!entry.contains("cause", Tag.TAG_STRING) || !entry.contains("parameter", Tag.TAG_STRING)
                    || !entry.contains("operation", Tag.TAG_STRING) || !entry.contains("amount", Tag.TAG_DOUBLE)) {
                continue;
            }
            try {
                saved.add(new dev.axion.api.assembly.Modifier(entry.getString("cause"), entry.getString("parameter"),
                        dev.axion.api.assembly.Modifier.Operation.valueOf(
                                entry.getString("operation").toUpperCase(java.util.Locale.ROOT)),
                        entry.getDouble("amount")));
            } catch (IllegalArgumentException illisible) {
                // Ni cause ni opération reconnues : l'entrée ne décrit aucun modificateur.
            }
        }
        return saved;
    }

    /**
     * {@return les contrôleurs attachés gardés, dans l'ordre de l'attache ; vide sans {@code axion:ctrls}} Une entrée
     * illisible — pas un texte, un identifiant mal formé ou trop long, un doublon — est ignorée, et au-delà de
     * {@link dev.axion.net.AssemblyState.Modifiers#MAX_CONTROLLERS} le reste aussi : un NBT ne fait pas foi (obligation 3.13).
     */
    static java.util.List<String> controllers(CompoundTag stored) {
        java.util.List<String> saved = new java.util.ArrayList<>();
        if (!stored.contains(CONTROLLERS, Tag.TAG_LIST)) {
            return saved;
        }
        ListTag list = stored.getList(CONTROLLERS, Tag.TAG_STRING);
        for (int i = 0; i < list.size() && saved.size() < dev.axion.net.AssemblyState.Modifiers.MAX_CONTROLLERS; i++) {
            String id = list.getString(i);
            if (id.length() <= dev.axion.api.assembly.Modifier.MAX_LENGTH && CONTROLLER_ID.matcher(id).matches()
                    && !saved.contains(id)) {
                saved.add(id);
            }
        }
        return saved;
    }

    /**
     * {@return les attaches gardées, dans l'ordre où elles ont été posées ; vide sans {@code axion:atts}} Une entrée
     * illisible — un socket, un type ou un mod absents ou mal formés, ni autre assembly ni bloc — est ignorée, et au-delà
     * de {@link dev.axion.attach.AttachmentRecord#MAX} le reste aussi : un NBT ne fait pas foi (obligation 3.13).
     */
    static java.util.List<dev.axion.attach.AttachmentRecord> attachments(CompoundTag stored) {
        java.util.List<dev.axion.attach.AttachmentRecord> saved = new java.util.ArrayList<>();
        if (!stored.contains(ATTACHMENTS, Tag.TAG_LIST)) {
            return saved;
        }
        ListTag list = stored.getList(ATTACHMENTS, Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size() && saved.size() < dev.axion.attach.AttachmentRecord.MAX; i++) {
            CompoundTag entry = list.getCompound(i);
            String socket = entry.getString("socket");
            String kind = entry.getString("kind");
            String owner = entry.getString("owner");
            if (!ATTACHMENT_NAME.matcher(socket).matches() || !ATTACHMENT_NAME.matcher(kind).matches()
                    || !ATTACHMENT_NAME.matcher(owner).matches()) {
                continue;
            }
            double length = entry.contains("length", Tag.TAG_DOUBLE) ? entry.getDouble("length") : Double.NaN;
            // La consigne d'un treuil posée par l'API : absente, ou ni finie ni positive, elle n'existe pas.
            double target = entry.contains("target", Tag.TAG_DOUBLE) ? entry.getDouble("target") : Double.NaN;
            if (!(target >= 0.0 && target < Double.POSITIVE_INFINITY)) {
                target = Double.NaN;
            }
            if (entry.hasUUID("other")) {
                String otherSocket = entry.getString("other_socket");
                if (ATTACHMENT_NAME.matcher(otherSocket).matches()) {
                    // ADR-179 : absente ou mal formée, la révision est inconnue et le nom se lit tel quel.
                    int revision = entry.contains("other_rev", Tag.TAG_INT)
                            ? Math.max(0, entry.getInt("other_rev")) : 0;
                    saved.add(new dev.axion.attach.AttachmentRecord(socket, entry.getUUID("other"), otherSocket, null,
                            kind, length, owner, revision, target));
                }
            } else if (entry.contains("anchor", Tag.TAG_INT_ARRAY) && entry.getIntArray("anchor").length == 3) {
                saved.add(new dev.axion.attach.AttachmentRecord(socket, null, null, entry.getIntArray("anchor"), kind,
                        length, owner, 0, target));
            }
        }
        return saved;
    }

    /**
     * {@return le facteur d'échelle gardé, arrondi au millième ; 1 sans clé, ou si la valeur n'est pas un nombre de 0,1 à
     * 10} Un NBT ne fait pas foi (obligation 3.13) : une valeur hors bornes se lit comme l'absence, et {@code problem} le
     * dit.
     *
     * @param stored les clés gardées
     * @param problem reçoit ce qui n'a pas pu être lu
     */
    static double scale(CompoundTag stored, java.util.function.Consumer<String> problem) {
        if (!stored.contains(SCALE)) {
            return 1.0;
        }
        double factor = stored.contains(SCALE, Tag.TAG_ANY_NUMERIC) ? stored.getDouble(SCALE) : Double.NaN;
        if (!(factor >= dev.axion.definition.DefinitionScale.MIN && factor <= dev.axion.definition.DefinitionScale.MAX)) {
            problem.accept(SCALE + " vaut " + stored.get(SCALE) + ", hors de "
                    + dev.axion.definition.DefinitionScale.MIN + " à " + dev.axion.definition.DefinitionScale.MAX
                    + " : lue comme 1");
            return 1.0;
        }
        return dev.axion.definition.Definition.roundedFactor(factor);
    }

    /**
     * Écrit le facteur d'échelle ; à 1, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param factor le facteur
     */
    static void putScale(CompoundTag stored, double factor) {
        if (factor == 1.0) {
            stored.remove(SCALE);
        } else {
            stored.putDouble(SCALE, factor);
        }
    }

    /**
     * {@return la cause gardée du facteur d'échelle, ou {@code null} sans clé} Un NBT ne fait pas foi : une cause qui n'a
     * pas la forme {@code espace:chemin} se lit comme l'absence, et {@code problem} le dit.
     *
     * @param stored les clés gardées
     * @param problem reçoit ce qui n'a pas pu être lu
     */
    static String scaleCause(CompoundTag stored, java.util.function.Consumer<String> problem) {
        if (!stored.contains(SCALE_CAUSE)) {
            return null;
        }
        String cause = stored.contains(SCALE_CAUSE, Tag.TAG_STRING) ? stored.getString(SCALE_CAUSE) : null;
        if (!dev.axion.entity.Causes.valid(cause)) {
            problem.accept(SCALE_CAUSE + " vaut " + stored.get(SCALE_CAUSE) + ", qui n'est pas une cause espace:chemin :"
                    + " ignorée");
            return null;
        }
        return cause;
    }

    /**
     * Écrit la cause du facteur d'échelle ; {@code null}, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param cause la cause, ou {@code null}
     */
    static void putScaleCause(CompoundTag stored, String cause) {
        if (cause == null) {
            stored.remove(SCALE_CAUSE);
        } else {
            stored.putString(SCALE_CAUSE, cause);
        }
    }

    /**
     * {@return le réglage de dessin gardé (ADR-194 D4)} Un NBT ne fait pas foi (obligation 3.13) : une valeur illisible ou
     * hors bornes se lit comme l'absence, et {@code problem} la nomme.
     *
     * @param stored les clés gardées
     * @param problem reçoit ce qui n'a pas pu être lu
     */
    static InstanceView view(CompoundTag stored, java.util.function.Consumer<String> problem) {
        InstanceView view = InstanceView.NONE;
        if (stored.contains(RENDER_DISTANCE)) {
            double blocks = stored.contains(RENDER_DISTANCE, Tag.TAG_ANY_NUMERIC)
                    ? stored.getDouble(RENDER_DISTANCE) : Double.NaN;
            if (InstanceView.distanceInRange(blocks)) {
                view = view.withRenderDistance(OptionalDouble.of(blocks));
            } else {
                problem.accept(RENDER_DISTANCE + " vaut " + stored.get(RENDER_DISTANCE) + ", hors de 0 à "
                        + Math.round(InstanceView.MAX_DISTANCE) + " : la distance de la definition vaut");
            }
        }
        if (stored.contains(LOD_BIAS)) {
            int bias = stored.contains(LOD_BIAS, Tag.TAG_ANY_NUMERIC) ? stored.getInt(LOD_BIAS) : Integer.MIN_VALUE;
            if (InstanceView.biasInRange(bias)) {
                view = view.withLodBias(OptionalInt.of(bias));
            } else {
                problem.accept(LOD_BIAS + " vaut " + stored.get(LOD_BIAS) + ", hors de " + InstanceView.MIN_BIAS + " à "
                        + InstanceView.MAX_BIAS + " : le biais de la definition vaut");
            }
        }
        return view;
    }

    /**
     * Écrit le réglage de dessin ; une valeur absente retire sa clé.
     *
     * @param stored les clés gardées
     * @param view le réglage
     */
    static void putView(CompoundTag stored, InstanceView view) {
        if (view.renderDistance().isPresent()) {
            stored.putDouble(RENDER_DISTANCE, view.renderDistance().getAsDouble());
        } else {
            stored.remove(RENDER_DISTANCE);
        }
        if (view.lodBias().isPresent()) {
            stored.putInt(LOD_BIAS, view.lodBias().getAsInt());
        } else {
            stored.remove(LOD_BIAS);
        }
    }

    /**
     * {@return les vitesses forcées gardées (ADR-211 D4)} Un NBT ne fait pas foi (obligation 3.13) : une cause mal formée
     * ou une vitesse hors domaine se lit comme l'absence, et {@code problem} la nomme. La clé reste inconnue d'une
     * version d'avant, qui la garde telle quelle (R-1710).
     *
     * @param stored les clés gardées
     * @param problem reçoit ce qui n'a pas pu être lu
     */
    static dev.axion.entity.ForcedSpeeds forcedSpeeds(CompoundTag stored, java.util.function.Consumer<String> problem) {
        dev.axion.entity.ForcedSpeeds speeds = new dev.axion.entity.ForcedSpeeds();
        if (!stored.contains(FORCED_SPEEDS)) {
            return speeds;
        }
        if (!stored.contains(FORCED_SPEEDS, Tag.TAG_COMPOUND)) {
            problem.accept(FORCED_SPEEDS + " n'est pas une table cause → m/s : aucune vitesse forcée");
            return speeds;
        }
        CompoundTag table = stored.getCompound(FORCED_SPEEDS);
        for (String cause : new java.util.TreeSet<>(table.getAllKeys())) {
            double value = table.contains(cause, Tag.TAG_ANY_NUMERIC) ? table.getDouble(cause) : Double.NaN;
            try {
                speeds.force(cause, value);
            } catch (IllegalArgumentException refusal) {
                problem.accept(FORCED_SPEEDS + "." + cause + " ignorée : " + refusal.getMessage());
            }
        }
        return speeds;
    }

    /**
     * Lit l'échelle propre que chaque cause pose (A181) ; une entrée fautive se lit absente et se nomme.
     *
     * @param stored les clés gardées
     * @param problem reçoit chaque entrée ignorée
     * @return les réglages relus
     */
    static dev.axion.entity.OwnDistanceScales ownDistanceScales(CompoundTag stored,
            java.util.function.Consumer<String> problem) {
        dev.axion.entity.OwnDistanceScales scales = new dev.axion.entity.OwnDistanceScales();
        if (!stored.contains(OWN_DISTANCE_SCALES)) {
            return scales;
        }
        if (!stored.contains(OWN_DISTANCE_SCALES, Tag.TAG_COMPOUND)) {
            problem.accept(OWN_DISTANCE_SCALES + " n'est pas une table cause → réglage : aucune échelle propre");
            return scales;
        }
        CompoundTag table = stored.getCompound(OWN_DISTANCE_SCALES);
        for (String cause : new java.util.TreeSet<>(table.getAllKeys())) {
            try {
                if (!table.contains(cause, Tag.TAG_COMPOUND)) {
                    throw new IllegalArgumentException("pas une table {scale, axes, near, far}");
                }
                scales.set(cause, distanceScaleOf(table.getCompound(cause)));
            } catch (IllegalArgumentException refusal) {
                problem.accept(OWN_DISTANCE_SCALES + "." + cause + " ignorée : " + refusal.getMessage());
            }
        }
        return scales;
    }

    /**
     * Écrit l'échelle propre que chaque cause pose (A181) ; sans elles, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param scales chaque cause et son réglage
     */
    static void putOwnDistanceScales(CompoundTag stored,
            java.util.Map<String, dev.axion.api.physics.DistanceScale> scales) {
        if (scales.isEmpty()) {
            stored.remove(OWN_DISTANCE_SCALES);
            return;
        }
        CompoundTag table = new CompoundTag();
        scales.forEach((cause, scale) -> table.put(cause, distanceScaleTag(scale)));
        stored.put(OWN_DISTANCE_SCALES, table);
    }

    /**
     * {@return l'annonce au client de l'échelle propre qui l'emporte (A181) : vide sans elle}
     *
     * @param scale le réglage, ou rien
     */
    public static CompoundTag distanceScaleAnnouncement(java.util.Optional<dev.axion.api.physics.DistanceScale> scale) {
        return scale.map(AssemblyTags::distanceScaleTag).orElseGet(CompoundTag::new);
    }

    /**
     * {@return l'échelle propre qu'une annonce dit ; rien pour une annonce vide ou fautive}
     *
     * @param announced l'annonce
     */
    public static java.util.Optional<dev.axion.api.physics.DistanceScale> announcedDistanceScale(CompoundTag announced) {
        if (announced.isEmpty()) {
            return java.util.Optional.empty();
        }
        try {
            return java.util.Optional.of(distanceScaleOf(announced));
        } catch (IllegalArgumentException refusal) {
            return java.util.Optional.empty();
        }
    }

    private static CompoundTag distanceScaleTag(dev.axion.api.physics.DistanceScale scale) {
        CompoundTag tag = new CompoundTag();
        tag.putDouble("scale", scale.scale());
        tag.putString("axes", scale.axes() == dev.axion.api.physics.DistanceScale.Axes.ALL ? "all" : "horizontal");
        tag.putDouble("near", scale.near());
        tag.putDouble("far", scale.far());
        return tag;
    }

    private static dev.axion.api.physics.DistanceScale distanceScaleOf(CompoundTag tag) {
        dev.axion.api.physics.DistanceScale.Axes axes = switch (tag.getString("axes")) {
            case "horizontal" -> dev.axion.api.physics.DistanceScale.Axes.HORIZONTAL;
            case "all" -> dev.axion.api.physics.DistanceScale.Axes.ALL;
            default -> throw new IllegalArgumentException("axes : « " + tag.getString("axes")
                    + " » n'est ni horizontal ni all");
        };
        double scale = tag.contains("scale", Tag.TAG_ANY_NUMERIC) ? tag.getDouble("scale") : Double.NaN;
        double near = tag.contains("near", Tag.TAG_ANY_NUMERIC) ? tag.getDouble("near") : Double.NaN;
        double far = tag.contains("far", Tag.TAG_ANY_NUMERIC) ? tag.getDouble("far") : Double.NaN;
        return new dev.axion.api.physics.DistanceScale(scale, axes, near, far);
    }

    /**
     * Écrit les vitesses forcées ; sans elles, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param speeds chaque cause et sa vitesse
     */
    static void putForcedSpeeds(CompoundTag stored, java.util.Map<String, Double> speeds) {
        if (speeds.isEmpty()) {
            stored.remove(FORCED_SPEEDS);
            return;
        }
        CompoundTag table = new CompoundTag();
        speeds.forEach(table::putDouble);
        stored.put(FORCED_SPEEDS, table);
    }

    /**
     * Met à une autre échelle ce qu'un NBT d'assembly garde en longueurs (ADR-189 D3) : les corps secondaires et les joints
     * de l'état, autour de l'origine du corps racine, et la longueur des attaches. Les vitesses, les angles, les masses et
     * le reste ne changent pas.
     *
     * @param stored les clés gardées, modifiées en place
     * @param ratio échelle d'arrivée sur échelle de départ
     */
    static void scaleLengths(CompoundTag stored, double ratio) {
        if (ratio == 1.0) {
            return;
        }
        PersistedState.read(stored).ifPresent(state -> state.scaled(ratio).write(stored));
        java.util.List<dev.axion.attach.AttachmentRecord> records = attachments(stored);
        if (!records.isEmpty()) {
            putAttachments(stored, records.stream()
                    .map(record -> Double.isFinite(record.length()) ? record.withLength(record.length() * ratio) : record)
                    .map(record -> Double.isFinite(record.winchTarget())
                            ? record.withWinchTarget(record.winchTarget() * ratio) : record)
                    .toList());
        }
    }

    /**
     * Écrit les attaches posées par l'assembly, dans l'ordre ; sans aucune, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param records les attaches
     */
    static void putAttachments(CompoundTag stored, java.util.List<dev.axion.attach.AttachmentRecord> records) {
        if (records.isEmpty()) {
            stored.remove(ATTACHMENTS);
            return;
        }
        ListTag list = new ListTag();
        for (dev.axion.attach.AttachmentRecord record : records) {
            CompoundTag entry = new CompoundTag();
            entry.putString("socket", record.socket());
            if (record.anchored()) {
                entry.putIntArray("anchor", record.anchor());
            } else {
                entry.putUUID("other", record.other());
                entry.putString("other_socket", record.otherSocket());
                if (record.otherRevision() > 0) {
                    entry.putInt("other_rev", record.otherRevision());
                }
            }
            entry.putString("kind", record.kind());
            if (Double.isFinite(record.length())) {
                entry.putDouble("length", record.length());
            }
            if (Double.isFinite(record.winchTarget())) {
                entry.putDouble("target", record.winchTarget());
            }
            entry.putString("owner", record.owner());
            list.add(entry);
        }
        stored.put(ATTACHMENTS, list);
    }

    /**
     * Écrit les contrôleurs attachés par l'API, dans l'ordre de l'attache ; sans aucun, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param controllers les identifiants des contrôleurs
     */
    static void putControllers(CompoundTag stored, java.util.List<String> controllers) {
        if (controllers.isEmpty()) {
            stored.remove(CONTROLLERS);
            return;
        }
        ListTag list = new ListTag();
        for (String id : controllers) {
            list.add(net.minecraft.nbt.StringTag.valueOf(id));
        }
        stored.put(CONTROLLERS, list);
    }

    /**
     * Les causes de gel gardées (ADR-183, question K), telles qu'elles sont écrites : {@link
     * dev.axion.entity.FreezeCauses#restore} en tire celles qui se lisent. Au plus quatre fois la limite est lue : un NBT
     * ne fait pas foi (obligation 3.13).
     *
     * @param stored les clés gardées
     * @return les textes de la liste, vide sans elle
     */
    static java.util.List<String> freezeCauses(CompoundTag stored) {
        java.util.List<String> saved = new java.util.ArrayList<>();
        if (!stored.contains(FREEZE_CAUSES, Tag.TAG_LIST)) {
            return saved;
        }
        ListTag list = stored.getList(FREEZE_CAUSES, Tag.TAG_STRING);
        for (int i = 0; i < list.size() && i < 4 * dev.axion.entity.FreezeCauses.MAX_CAUSES; i++) {
            saved.add(list.getString(i));
        }
        return saved;
    }

    /**
     * Écrit les causes du gel (ADR-183, question K) ; sans aucune, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param causes les causes, dans l'ordre de leur pose
     */
    static void putFreezeCauses(CompoundTag stored, java.util.List<String> causes) {
        if (causes.isEmpty()) {
            stored.remove(FREEZE_CAUSES);
            return;
        }
        ListTag list = new ListTag();
        for (String cause : causes) {
            list.add(net.minecraft.nbt.StringTag.valueOf(cause));
        }
        stored.put(FREEZE_CAUSES, list);
    }

    /**
     * Écrit l'usure des pneus, par nom de roue (ADR-176 D4, CAP-38) ; sans aucune, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param wear l'usure de chaque roue, par le nom de son node, dans [0, 1]
     */
    static void putWheels(CompoundTag stored, Map<String, Double> wear) {
        putUnits(stored, WHEELS, wear);
    }

    /**
     * Écrit la position des roues escamotables, par nom de roue (CAP-100) ; sans aucune, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param retractions la position de chaque roue qui n'est pas sortie, par le nom de son node, dans [0, 1]
     */
    static void putRetractions(CompoundTag stored, Map<String, Double> retractions) {
        putUnits(stored, RETRACTIONS, retractions);
    }

    private static void putUnits(CompoundTag stored, String key, Map<String, Double> values) {
        if (values.isEmpty()) {
            stored.remove(key);
            return;
        }
        CompoundTag units = new CompoundTag();
        values.forEach(units::putDouble);
        stored.put(key, units);
    }

    /**
     * {@return l'usure gardée, par nom de roue, dans l'ordre de la sauvegarde ; vide sans {@code axion:wheels}} Une valeur
     * absente, non finie ou négative vaut zéro, et au-delà de 1 elle vaut 1 : un NBT ne fait pas foi (obligation 3.13).
     *
     * @param stored les clés gardées
     */
    static Map<String, Double> wheels(CompoundTag stored) {
        return units(stored, WHEELS);
    }

    /**
     * {@return la position gardée des roues escamotables, par nom de roue ; vide sans {@code axion:retractions}} Bornée comme
     * l'usure.
     *
     * @param stored les clés gardées
     */
    static Map<String, Double> retractions(CompoundTag stored) {
        return units(stored, RETRACTIONS);
    }

    private static Map<String, Double> units(CompoundTag stored, String key) {
        Map<String, Double> saved = new java.util.LinkedHashMap<>();
        if (!stored.contains(key, Tag.TAG_COMPOUND)) {
            return saved;
        }
        CompoundTag wheels = stored.getCompound(key);
        for (String name : wheels.getAllKeys()) {
            double value = wheels.contains(name, Tag.TAG_DOUBLE) ? wheels.getDouble(name) : 0.0;
            saved.put(name, Double.isFinite(value) ? Math.max(0.0, Math.min(1.0, value)) : 0.0);
        }
        return saved;
    }

    /**
     * Écrit le niveau suivi de chaque propulseur direct, par nom (ADR-204 D8).
     *
     * @param stored les clés gardées
     * @param levels le niveau de chaque propulseur, par nom, dans [-1, 1]
     */
    static void putThrusters(CompoundTag stored, Map<String, Double> levels) {
        CompoundTag thrusters = new CompoundTag();
        levels.forEach(thrusters::putDouble);
        stored.put(THRUSTERS, thrusters);
    }

    /**
     * {@return le niveau gardé de chaque propulseur, par nom ; vide sans {@code axion:thrusters}} Une valeur non finie vaut
     * zéro, une valeur hors de [-1, 1] y est ramenée : un NBT ne fait pas foi (obligation 3.13). Une clé qui n'est pas un
     * nombre est ignorée.
     *
     * @param stored les clés gardées
     */
    static Map<String, Double> thrusters(CompoundTag stored) {
        Map<String, Double> saved = new java.util.TreeMap<>();
        if (!stored.contains(THRUSTERS, Tag.TAG_COMPOUND)) {
            return saved;
        }
        CompoundTag thrusters = stored.getCompound(THRUSTERS);
        for (String name : thrusters.getAllKeys()) {
            if (thrusters.contains(name, Tag.TAG_DOUBLE)) {
                double value = thrusters.getDouble(name);
                saved.put(name, Double.isFinite(value) ? Math.max(-1.0, Math.min(1.0, value)) : 0.0);
            }
        }
        return saved;
    }

    /**
     * Écrit la commande que l'API tient sur chaque joint, par nom (ADR-216 D4) ; sans aucune, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param commands la commande tenue de chaque joint
     */
    static void putJointCommands(CompoundTag stored, Map<String, dev.axion.api.assembly.JointCommand> commands) {
        if (commands.isEmpty()) {
            stored.remove(JOINT_COMMANDS);
            return;
        }
        stored.put(JOINT_COMMANDS, jointCommandsTag(commands));
    }

    /** {@return des commandes de joint par nom, la forme sauvegardée et celle que le client reçoit} */
    static CompoundTag jointCommandsTag(Map<String, dev.axion.api.assembly.JointCommand> commands) {
        CompoundTag all = new CompoundTag();
        commands.forEach((name, command) -> {
            CompoundTag one = new CompoundTag();
            command.target().ifPresent(value -> one.putDouble(TARGET, value));
            command.speed().ifPresent(value -> one.putDouble(SPEED, value));
            command.maxForce().ifPresent(value -> one.putDouble(MAX_FORCE, value));
            all.put(name, one);
        });
        return all;
    }

    /**
     * {@return la commande gardée que l'API tenait sur chaque joint, par nom ; vide sans {@code axion:joint_commands}} Une
     * grandeur non finie est ignorée, un joint sans aucune l'est entier : un NBT ne fait pas foi (obligation 3.13) ; les
     * bornes de l'instance se jugent à chaque tick.
     *
     * @param stored les clés gardées
     */
    static Map<String, dev.axion.api.assembly.JointCommand> jointCommands(CompoundTag stored) {
        return stored.contains(JOINT_COMMANDS, Tag.TAG_COMPOUND)
                ? jointCommandsOf(stored.getCompound(JOINT_COMMANDS)) : new java.util.TreeMap<>();
    }

    /** {@return les commandes qu'un composé porte, par nom de joint} */
    static Map<String, dev.axion.api.assembly.JointCommand> jointCommandsOf(CompoundTag all) {
        Map<String, dev.axion.api.assembly.JointCommand> saved = new java.util.TreeMap<>();
        for (String name : all.getAllKeys()) {
            if (!all.contains(name, Tag.TAG_COMPOUND)) {
                continue;
            }
            CompoundTag one = all.getCompound(name);
            java.util.OptionalDouble target = finite(one, TARGET);
            java.util.OptionalDouble speed = finite(one, SPEED);
            java.util.OptionalDouble maxForce = finite(one, MAX_FORCE);
            if (target.isPresent() || speed.isPresent() || maxForce.isPresent()) {
                saved.put(name, new dev.axion.api.assembly.JointCommand(target, speed, maxForce));
            }
        }
        return saved;
    }

    private static java.util.OptionalDouble finite(CompoundTag tag, String key) {
        return tag.contains(key, Tag.TAG_DOUBLE) && Double.isFinite(tag.getDouble(key))
                ? java.util.OptionalDouble.of(tag.getDouble(key)) : java.util.OptionalDouble.empty();
    }

    /**
     * Écrit la masse que l'API tient sur chaque charge, par nom (ADR-217 D7) ; sans aucune, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param masses la masse de chaque charge tenue, en kg, par nom
     */
    static void putLoads(CompoundTag stored, Map<String, Double> masses) {
        if (masses.isEmpty()) {
            stored.remove(LOADS);
            return;
        }
        CompoundTag loads = new CompoundTag();
        masses.forEach(loads::putDouble);
        stored.put(LOADS, loads);
    }

    /**
     * {@return la masse gardée de chaque charge que l'API tenait, par nom ; vide sans {@code axion:loads}} Une valeur
     * négative ou non finie est ignorée : un NBT ne fait pas foi (obligation 3.13) ; la borne de la definition se juge à
     * la relecture.
     *
     * @param stored les clés gardées
     */
    static Map<String, Double> loads(CompoundTag stored) {
        Map<String, Double> saved = new java.util.TreeMap<>();
        if (!stored.contains(LOADS, Tag.TAG_COMPOUND)) {
            return saved;
        }
        CompoundTag loads = stored.getCompound(LOADS);
        for (String name : loads.getAllKeys()) {
            if (loads.contains(name, Tag.TAG_DOUBLE)) {
                double value = loads.getDouble(name);
                if (Double.isFinite(value) && value >= 0.0) {
                    saved.put(name, value);
                }
            }
        }
        return saved;
    }

    /**
     * Écrit les bogies moteurs dont l'inverseur est en marche arrière (ADR-218 D6) ; sans aucun, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param reversed les noms des bogies moteurs de la rame qui marche à reculons
     */
    static void putBogies(CompoundTag stored, java.util.Collection<String> reversed) {
        if (reversed.isEmpty()) {
            stored.remove(BOGIES);
            return;
        }
        CompoundTag bogies = new CompoundTag();
        for (String name : new java.util.TreeSet<>(reversed)) {
            CompoundTag bogie = new CompoundTag();
            bogie.putByte("reverse", (byte) 1);
            bogies.put(name, bogie);
        }
        stored.put(BOGIES, bogies);
    }

    /**
     * {@return les noms des bogies moteurs dont l'inverseur est gardé en marche arrière ; vide sans {@code axion:bogies}}
     * Une entrée qui n'est pas un compound, ou dont {@code reverse} n'est pas 1, est ignorée : un NBT ne fait pas foi
     * (obligation 3.13).
     *
     * @param stored les clés gardées
     */
    static java.util.Set<String> railReverse(CompoundTag stored) {
        java.util.Set<String> reversed = new java.util.TreeSet<>();
        if (!stored.contains(BOGIES, Tag.TAG_COMPOUND)) {
            return reversed;
        }
        CompoundTag bogies = stored.getCompound(BOGIES);
        for (String name : bogies.getAllKeys()) {
            if (bogies.contains(name, Tag.TAG_COMPOUND) && bogies.getCompound(name).getByte("reverse") == 1) {
                reversed.add(name);
            }
        }
        return reversed;
    }

    /**
     * Écrit le niveau de chaque ballast, par nom (ADR-213 D7) ; sans aucun, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param levels le niveau de chaque ballast, de 0 à 1, par nom
     */
    static void putBallasts(CompoundTag stored, Map<String, Double> levels) {
        if (levels.isEmpty()) {
            stored.remove(BALLASTS);
            return;
        }
        CompoundTag ballasts = new CompoundTag();
        levels.forEach(ballasts::putDouble);
        stored.put(BALLASTS, ballasts);
    }

    /**
     * {@return le niveau gardé de chaque ballast, par nom ; vide sans {@code axion:ballasts}} Une valeur non finie est
     * ignorée, une autre ramenée à [0, 1] : un NBT ne fait pas foi (obligation 3.13).
     *
     * @param stored les clés gardées
     */
    static Map<String, Double> ballasts(CompoundTag stored) {
        Map<String, Double> saved = new java.util.TreeMap<>();
        if (!stored.contains(BALLASTS, Tag.TAG_COMPOUND)) {
            return saved;
        }
        CompoundTag ballasts = stored.getCompound(BALLASTS);
        for (String name : ballasts.getAllKeys()) {
            if (ballasts.contains(name, Tag.TAG_DOUBLE)) {
                double value = ballasts.getDouble(name);
                if (Double.isFinite(value)) {
                    saved.put(name, Math.max(0.0, Math.min(1.0, value)));
                }
            }
        }
        return saved;
    }

    /**
     * Écrit la température de chaque moteur, propulseur et air chaud, par clé (ADR-214 D6, D7) ; sans aucune, la clé est
     * retirée.
     *
     * @param stored les clés gardées
     * @param temperatures la température en K, par clé
     */
    static void putTemperatures(CompoundTag stored, Map<String, Double> temperatures) {
        if (temperatures.isEmpty()) {
            stored.remove(TEMPERATURES);
            return;
        }
        CompoundTag tag = new CompoundTag();
        temperatures.forEach(tag::putDouble);
        stored.put(TEMPERATURES, tag);
    }

    /**
     * {@return la température gardée de chaque moteur, propulseur et air chaud, par clé ; vide sans
     * {@code axion:temperatures}} Une valeur non finie ou négative est ignorée, une autre ramenée à 10 000 K : un NBT ne
     * fait pas foi (obligation 3.13).
     *
     * @param stored les clés gardées
     */
    static Map<String, Double> temperatures(CompoundTag stored) {
        Map<String, Double> saved = new java.util.TreeMap<>();
        if (!stored.contains(TEMPERATURES, Tag.TAG_COMPOUND)) {
            return saved;
        }
        CompoundTag tag = stored.getCompound(TEMPERATURES);
        for (String key : tag.getAllKeys()) {
            if (tag.contains(key, Tag.TAG_DOUBLE)) {
                double value = tag.getDouble(key);
                if (Double.isFinite(value) && value > 0.0) {
                    saved.put(key, Math.min(1.0e4, value));
                }
            }
        }
        return saved;
    }

    /**
     * Écrit le contenu des réserves, par nom (ADR-176 D3, ADR-182 D6) : au schéma 7, {@code fuel} et {@code battery}.
     *
     * @param stored les clés gardées
     * @param amounts le contenu de chaque réserve, par nom, celles que la definition n'a plus comprises
     */
    static void putEnergy(CompoundTag stored, Map<String, Double> amounts) {
        CompoundTag energy = new CompoundTag();
        amounts.forEach(energy::putDouble);
        stored.put(ENERGY, energy);
    }

    /**
     * {@return le contenu gardé des réserves, par nom, dans l'ordre du compound, ou {@code null} sans {@code axion:energy}}
     * Une valeur non finie ou négative vaut zéro : un NBT ne fait pas foi (obligation 3.13) ; la capacité de la definition
     * la borne ensuite. Une clé qui n'est pas un nombre est ignorée.
     *
     * @param stored les clés gardées
     */
    static Map<String, Double> energy(CompoundTag stored) {
        if (!stored.contains(ENERGY, Tag.TAG_COMPOUND)) {
            return null;
        }
        CompoundTag energy = stored.getCompound(ENERGY);
        Map<String, Double> saved = new java.util.TreeMap<>();
        for (String name : energy.getAllKeys()) {
            if (energy.contains(name, Tag.TAG_DOUBLE)) {
                double value = energy.getDouble(name);
                saved.put(name, Double.isFinite(value) && value > 0.0 ? value : 0.0);
            }
        }
        return saved;
    }

    /**
     * Écrit les modificateurs posés, dans l'ordre de leur pose ; sans aucun, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param modifiers les modificateurs, actifs ou non
     */
    static void putParameters(CompoundTag stored, java.util.List<dev.axion.api.assembly.Modifier> modifiers) {
        if (modifiers.isEmpty()) {
            stored.remove(PARAMETERS);
            return;
        }
        ListTag list = new ListTag();
        for (dev.axion.api.assembly.Modifier modifier : modifiers) {
            CompoundTag entry = new CompoundTag();
            entry.putString("cause", modifier.cause());
            entry.putString("parameter", modifier.parameter());
            entry.putString("operation", modifier.operation().key());
            entry.putDouble("amount", modifier.amount());
            list.add(entry);
        }
        stored.put(PARAMETERS, list);
    }

    /**
     * Le schéma 3 passe au 4 (ADR-163 D2) : il ne portait pas de variables, qui repartent de leur défaut. Toute clé
     * est gardée ; seule la version change.
     */
    private static CompoundTag migrate3To4(CompoundTag stored) {
        CompoundTag migrated = stored.copy();
        migrated.putInt(VERSION, 4);
        return migrated;
    }

    /** L'état des nodes que les actions ont changé, par nom (ADR-174 D3). */
    static final String NODES = "axion:nodes";

    /**
     * L'état d'un node tel que le NBT le garde (ADR-174 D3).
     *
     * @param hidden caché
     * @param emissive émission posée, {@code NaN} sans
     * @param color teinte posée, {@code null} sans
     * @param swap le nom du node montré à sa place, {@code null} sans
     * @param causes ce qui le cache (CAP-39) ; vide s'il est montré, ou gardé par une version sans les causes
     */
    record SavedNode(boolean hidden, float emissive, float[] color, String swap, java.util.List<String> causes) {}

    /**
     * {@return l'état gardé de chaque node, par nom ; vide sans {@code axion:nodes}} Une entrée mal formée est ignorée.
     *
     * @param stored les clés gardées
     */
    static Map<String, SavedNode> nodes(CompoundTag stored) {
        Map<String, SavedNode> saved = new LinkedHashMap<>();
        if (stored.contains(NODES, Tag.TAG_COMPOUND)) {
            CompoundTag nodes = stored.getCompound(NODES);
            for (String name : nodes.getAllKeys()) {
                if (!nodes.contains(name, Tag.TAG_COMPOUND)) {
                    continue;
                }
                CompoundTag node = nodes.getCompound(name);
                float emissive = node.contains("emissive", Tag.TAG_FLOAT) ? node.getFloat("emissive") : Float.NaN;
                float[] color = null;
                if (node.contains("color", Tag.TAG_LIST)) {
                    net.minecraft.nbt.ListTag rgb = node.getList("color", Tag.TAG_FLOAT);
                    if (rgb.size() == 3) {
                        color = new float[] {rgb.getFloat(0), rgb.getFloat(1), rgb.getFloat(2)};
                    }
                }
                String swap = node.contains("swap", Tag.TAG_STRING) ? node.getString("swap") : null;
                java.util.List<String> causes = new java.util.ArrayList<>();
                ListTag list = node.getList("causes", Tag.TAG_STRING);
                for (int i = 0; i < list.size() && i < 4 * dev.axion.entity.NodeCauses.MAX; i++) {
                    causes.add(list.getString(i));
                }
                if (Float.isFinite(emissive) || Float.isNaN(emissive)) {
                    saved.put(name, new SavedNode(node.getBoolean("hidden"), emissive, color, swap, causes));
                }
            }
        }
        return saved;
    }

    /**
     * Écrit l'état des nodes. Un node que la definition ne nomme plus garde l'état lu (R-1710) ; un node connu absent
     * de {@code current} est retiré ; sans aucun, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param current l'état de chaque node connu qui n'est pas à son état de départ, par nom
     * @param known les nodes que la definition nomme
     */
    static void putNodes(CompoundTag stored, Map<String, SavedNode> current, java.util.Set<String> known) {
        CompoundTag nodes = stored.contains(NODES, Tag.TAG_COMPOUND) ? stored.getCompound(NODES).copy()
                : new CompoundTag();
        for (String name : known) {
            nodes.remove(name);
        }
        current.forEach((name, state) -> {
            CompoundTag node = new CompoundTag();
            node.putBoolean("hidden", state.hidden());
            if (!Float.isNaN(state.emissive())) {
                node.putFloat("emissive", state.emissive());
            }
            if (state.color() != null) {
                net.minecraft.nbt.ListTag rgb = new net.minecraft.nbt.ListTag();
                for (float channel : state.color()) {
                    rgb.add(net.minecraft.nbt.FloatTag.valueOf(channel));
                }
                node.put("color", rgb);
            }
            if (state.swap() != null) {
                node.putString("swap", state.swap());
            }
            if (!state.causes().isEmpty()) {
                ListTag causes = new ListTag();
                state.causes().forEach(cause -> causes.add(net.minecraft.nbt.StringTag.valueOf(cause)));
                node.put("causes", causes);
            }
            nodes.put(name, node);
        });
        if (nodes.isEmpty()) {
            stored.remove(NODES);
        } else {
            stored.put(NODES, nodes);
        }
    }

    /**
     * {@return les variables gardées, par nom ; vide sans {@code axion:vars}} Une entrée qui n'est pas un
     * {@code double} est ignorée.
     */
    static Map<String, Double> variables(CompoundTag stored) {
        Map<String, Double> saved = new LinkedHashMap<>();
        if (stored.contains(VARIABLES, Tag.TAG_COMPOUND)) {
            CompoundTag variables = stored.getCompound(VARIABLES);
            for (String name : variables.getAllKeys()) {
                if (variables.contains(name, Tag.TAG_DOUBLE)) {
                    saved.put(name, variables.getDouble(name));
                }
            }
        }
        return saved;
    }

    /**
     * Écrit les variables gardées. Une variable que la definition ne déclare plus garde la valeur lue (R-1710) ;
     * sans aucune, la clé est retirée.
     *
     * @param stored les clés gardées
     * @param persisted la valeur de chaque variable {@code persist}, par nom
     */
    static void putVariables(CompoundTag stored, Map<String, Double> persisted) {
        CompoundTag variables = stored.contains(VARIABLES, Tag.TAG_COMPOUND)
                ? stored.getCompound(VARIABLES).copy()
                : new CompoundTag();
        persisted.forEach(variables::putDouble);
        if (variables.isEmpty()) {
            stored.remove(VARIABLES);
        } else {
            stored.put(VARIABLES, variables);
        }
    }

    /**
     * {@return les valeurs gardées des variables par siège (ADR-174 D2), par nom puis par nom de siège} Une variable
     * par siège se garde dans {@code axion:vars} comme une table de ses sièges.
     *
     * @param stored les clés gardées
     */
    static Map<String, Map<String, Double>> seatVariables(CompoundTag stored) {
        Map<String, Map<String, Double>> saved = new LinkedHashMap<>();
        if (stored.contains(VARIABLES, Tag.TAG_COMPOUND)) {
            CompoundTag variables = stored.getCompound(VARIABLES);
            for (String name : variables.getAllKeys()) {
                if (variables.contains(name, Tag.TAG_COMPOUND)) {
                    CompoundTag seats = variables.getCompound(name);
                    Map<String, Double> bySeat = new LinkedHashMap<>();
                    for (String seat : seats.getAllKeys()) {
                        if (seats.contains(seat, Tag.TAG_DOUBLE)) {
                            bySeat.put(seat, seats.getDouble(seat));
                        }
                    }
                    saved.put(name, bySeat);
                }
            }
        }
        return saved;
    }

    /**
     * Écrit les variables par siège gardées (ADR-174 D2), chacune une table de ses sièges, à côté des autres.
     *
     * @param stored les clés gardées
     * @param persisted les valeurs, par nom puis par nom de siège
     */
    static void putSeatVariables(CompoundTag stored, Map<String, Map<String, Double>> persisted) {
        if (persisted.isEmpty()) {
            return;
        }
        CompoundTag variables = stored.contains(VARIABLES, Tag.TAG_COMPOUND)
                ? stored.getCompound(VARIABLES).copy()
                : new CompoundTag();
        persisted.forEach((name, bySeat) -> {
            CompoundTag seats = new CompoundTag();
            bySeat.forEach(seats::putDouble);
            variables.put(name, seats);
        });
        stored.put(VARIABLES, variables);
    }

    /** {@return la révision que l'état gardait, ou vide s'il n'en dit pas : celle d'une definition sans révision, 1} */
    static java.util.OptionalInt revision(CompoundTag stored) {
        return stored.contains(REVISION, Tag.TAG_INT) ? java.util.OptionalInt.of(stored.getInt(REVISION))
                : java.util.OptionalInt.empty();
    }

    /** {@return l'empreinte du contenu que l'état gardait, ou vide} */
    static java.util.Optional<String> sha(CompoundTag stored) {
        return stored.contains(SHA, Tag.TAG_STRING) ? java.util.Optional.of(stored.getString(SHA))
                : java.util.Optional.empty();
    }

    /**
     * Garde la révision et l'empreinte de la definition à laquelle l'état est écrit (ADR-175 D3).
     *
     * @param stored les clés gardées
     * @param revision la révision de la definition
     * @param sha256 l'empreinte de son contenu
     */
    static void putRevision(CompoundTag stored, int revision, String sha256) {
        stored.putInt(REVISION, revision);
        stored.putString(SHA, sha256);
    }

    /**
     * Fait évoluer un état sauvegardé vers sa definition (ADR-175 D3) : lié à l'identifiant que la definition a pris
     * — {@code axion:def} le suit —, puis mené de la révision qu'il gardait à la sienne par les migrations qui les
     * séparent, qui renomment ce que l'état nomme. Un contenu qui a changé sans nouvelle révision se restaure par nom et
     * le dit ; un état d'une révision plus récente aussi.
     *
     * @param stored les clés gardées, migrées au schéma courant ; modifiées en place
     * @param revisions les révisions de la definition
     * @param sha256 l'empreinte de son contenu
     * @param definitionHash l'empreinte de son identifiant, que {@code axion:def} porte désormais
     * @param note ce qu'il faut dire au journal
     */
    static void evolve(CompoundTag stored, dev.axion.definition.Revisions revisions, String sha256, long definitionHash,
            java.util.function.Consumer<String> note) {
        long before = definition(stored).orElse(definitionHash);
        stored.putLong(DEFINITION, definitionHash);
        int saved = revision(stored).orElse(1);
        if (before != definitionHash) {
            note.accept("sauvegardée sous l'identifiant d'une definition qu'elle remplace, reliée à celle-ci");
        }
        if (saved < revisions.revision()) {
            java.util.List<dev.axion.definition.Revisions.Migration> chain = revisions.chain(saved);
            int renamed = 0;
            for (dev.axion.definition.Revisions.Migration migration : chain) {
                renamed += rename(stored, migration);
            }
            note.accept("révision " + saved + " → " + revisions.revision() + " : " + chain.size()
                    + " migration(s), " + renamed + " nom(s) changé(s)");
        } else if (saved > revisions.revision()) {
            note.accept("sauvegardée à la révision " + saved + ", plus récente que la révision "
                    + revisions.revision() + " de la definition : restaurée par nom");
        } else if (sha(stored).filter(kept -> !kept.equals(sha256)).isPresent()) {
            note.accept("le contenu de la definition a changé sans nouvelle révision : restaurée par nom");
        }
    }

    /**
     * Applique une migration aux noms que l'état garde (ADR-175 D3) : les nodes, des corps et de l'état des nodes ; les
     * joints ; les variables, et leurs sièges ; les sockets des attaches ; les paramètres des modificateurs ; les
     * réserves d'énergie (ADR-182 D6) ; les pattes et l'allure d'un marcheur (ADR-219 D8).
     *
     * @param stored les clés gardées ; modifiées en place
     * @param migration les renommages
     * @return le nombre de noms changés
     */
    static int rename(CompoundTag stored, dev.axion.definition.Revisions.Migration migration) {
        int count = 0;
        Map<String, String> nodes = migration.of("nodes");
        count += renameList(stored, PersistedState.BODY_NAMES, nodes);
        count += renameList(stored, PersistedState.JOINT_NAMES, migration.of("joints"));
        // ADR-219 D8, CAP-38 : une patte ou une allure renommée garde sa marche.
        count += renameList(stored, PersistedState.LEG_NAMES, migration.of("legs"));
        if (stored.contains(PersistedState.LEG_GAIT, Tag.TAG_STRING)) {
            String gait = migration.of("gaits").get(stored.getString(PersistedState.LEG_GAIT));
            if (gait != null) {
                stored.putString(PersistedState.LEG_GAIT, gait);
                count++;
            }
        }
        if (stored.contains(NODES, Tag.TAG_COMPOUND)) {
            CompoundTag states = stored.getCompound(NODES);
            for (String name : java.util.List.copyOf(states.getAllKeys())) {
                CompoundTag state = states.getCompound(name);
                if (state.contains("swap", Tag.TAG_STRING) && nodes.containsKey(state.getString("swap"))) {
                    state.putString("swap", nodes.get(state.getString("swap")));
                    count++;
                }
            }
            count += renameKeys(states, nodes);
        }
        if (stored.contains(VARIABLES, Tag.TAG_COMPOUND)) {
            CompoundTag variables = stored.getCompound(VARIABLES);
            for (String name : java.util.List.copyOf(variables.getAllKeys())) {
                if (variables.contains(name, Tag.TAG_COMPOUND)) {
                    count += renameKeys(variables.getCompound(name), migration.of("seats"));
                }
            }
            count += renameKeys(variables, migration.of("variables"));
        }
        if (stored.contains(WHEELS, Tag.TAG_COMPOUND)) {
            count += renameKeys(stored.getCompound(WHEELS), nodes);
        }
        // CAP-100, CAP-38 : une roue renommée garde sa position.
        if (stored.contains(RETRACTIONS, Tag.TAG_COMPOUND)) {
            count += renameKeys(stored.getCompound(RETRACTIONS), nodes);
        }
        if (stored.contains(ENERGY, Tag.TAG_COMPOUND)) {
            count += renameKeys(stored.getCompound(ENERGY), migration.of("stores"));
        }
        // ADR-204 D8, CAP-38 : un propulseur renommé garde son niveau.
        if (stored.contains(THRUSTERS, Tag.TAG_COMPOUND)) {
            count += renameKeys(stored.getCompound(THRUSTERS), migration.of("thrusters"));
        }
        // ADR-216 D4, CAP-38 : un joint renommé garde la commande que l'API tenait sur lui.
        if (stored.contains(JOINT_COMMANDS, Tag.TAG_COMPOUND)) {
            count += renameKeys(stored.getCompound(JOINT_COMMANDS), migration.of("joints"));
        }
        // ADR-218 D6, CAP-38 : un bogie renommé garde l'inverseur de sa traction.
        if (stored.contains(BOGIES, Tag.TAG_COMPOUND)) {
            count += renameKeys(stored.getCompound(BOGIES), migration.of("bogies"));
        }
        // ADR-217 D7, CAP-38 : une charge renommée garde sa masse.
        if (stored.contains(LOADS, Tag.TAG_COMPOUND)) {
            count += renameKeys(stored.getCompound(LOADS), migration.of("loads"));
        }
        // ADR-213 D7, CAP-38 : un ballast renommé garde son niveau.
        if (stored.contains(BALLASTS, Tag.TAG_COMPOUND)) {
            count += renameKeys(stored.getCompound(BALLASTS), migration.of("ballasts"));
        }
        count += renameField(stored, ATTACHMENTS, "socket", migration.of("sockets"));
        count += renameField(stored, PARAMETERS, "parameter", migration.of("parameters"));
        // ADR-241 D4, CAP-38 : une part renommée garde son état ; un siège condamné, son nom.
        if (stored.contains(PARTS, Tag.TAG_COMPOUND)) {
            count += renameKeys(stored.getCompound(PARTS), migration.of("parts"));
        }
        count += renameList(stored, SEATS_OFF, migration.of("seats"));
        // ADR-241 D2, CAP-38 : une région renommée garde son champ.
        if (stored.contains(DEFORM, Tag.TAG_BYTE_ARRAY) && !migration.of("regions").isEmpty()) {
            byte[] field = stored.getByteArray(DEFORM);
            byte[] renamed = dev.axion.persist.FieldBlob.renameRegions(field, migration.of("regions"));
            if (renamed != field) {
                stored.putByteArray(DEFORM, renamed);
                count += migration.of("regions").size();
            }
        }
        return count;
    }

    private static int renameList(CompoundTag stored, String key, Map<String, String> table) {
        if (table.isEmpty() || !stored.contains(key, Tag.TAG_LIST)) {
            return 0;
        }
        ListTag names = stored.getList(key, Tag.TAG_STRING);
        ListTag renamed = new ListTag();
        int count = 0;
        for (int i = 0; i < names.size(); i++) {
            String name = names.getString(i);
            String to = table.get(name);
            renamed.add(net.minecraft.nbt.StringTag.valueOf(to == null ? name : to));
            count += to == null ? 0 : 1;
        }
        stored.put(key, renamed);
        return count;
    }

    /**
     * Renomme les clés d'un composé, toutes à la fois : chaque valeur est retirée avant qu'aucune ne soit reposée, pour
     * que deux noms puissent s'échanger et qu'une chaîne {@code a → b → c} ne perde rien, quel que soit l'ordre de la
     * table.
     */
    private static int renameKeys(CompoundTag compound, Map<String, String> table) {
        Map<String, net.minecraft.nbt.Tag> moved = new LinkedHashMap<>();
        table.forEach((from, to) -> {
            net.minecraft.nbt.Tag value = compound.get(from);
            if (value != null) {
                moved.put(to, value);
            }
        });
        table.keySet().forEach(compound::remove);
        moved.forEach(compound::put);
        return moved.size();
    }

    private static int renameField(CompoundTag stored, String key, String field, Map<String, String> table) {
        if (table.isEmpty() || !stored.contains(key, Tag.TAG_LIST)) {
            return 0;
        }
        int count = 0;
        ListTag list = stored.getList(key, Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            CompoundTag entry = list.getCompound(i);
            String to = table.get(entry.getString(field));
            if (to != null) {
                entry.putString(field, to);
                count++;
            }
        }
        return count;
    }

    /**
     * Le schéma 2 passe au 3 (ADR-153 D5) : il ne portait ni vitesses, ni sommeil, ni corps secondaires,
     * ni état des joints, et la migration n'en invente pas — l'assembly repartira de sa pose de repos. Elle
     * garde {@code axion:def}, {@code axion:rot} et toute autre clé, et ne change que la version.
     */
    private static CompoundTag migrate2To3(CompoundTag stored) {
        CompoundTag migrated = stored.copy();
        migrated.putInt(VERSION, 3);
        return migrated;
    }

    /** {@return les clés gardées, liées à une definition au schéma courant} */
    static CompoundTag bound(CompoundTag stored, long definitionHash) {
        CompoundTag out = stored.copy();
        out.putInt(VERSION, AssemblyBinding.NBT_SCHEMA);
        out.putLong(DEFINITION, definitionHash);
        return out;
    }

    /**
     * {@return l'orientation gardée, normalisée, ou l'identité}
     *
     * <p>Un NBT sans orientation — entité d'avant cette clé, ou créée par commande — décrit
     * un corps droit. Une orientation inexploitable (mauvais type, composante non finie,
     * quaternion nul) aussi : un corps recréé avec une rotation absurde serait pire qu'un
     * corps redressé.
     */
    static Quaternionf rotation(CompoundTag stored) {
        ListTag list = stored.getList(ROTATION, Tag.TAG_FLOAT);
        if (list.size() == 4) {
            Quaternionf rotation =
                    new Quaternionf(list.getFloat(0), list.getFloat(1), list.getFloat(2), list.getFloat(3));
            float norm = rotation.lengthSquared();
            if (Float.isFinite(norm) && norm > MIN_QUATERNION_NORM_SQUARED) {
                // Unitaire au flottant près, elle est rendue au bit près (ADR-153 D2) : la renormaliser
                // changerait son dernier bit à chaque rechargement.
                return Math.abs(norm - 1f) <= UNIT_TOLERANCE ? rotation : rotation.normalize();
            }
        }
        return new Quaternionf();
    }

    /** Pose l'orientation dans les clés gardées (§22.2). */
    static void putRotation(CompoundTag stored, Quaternionfc rotation) {
        ListTag list = new ListTag();
        list.add(FloatTag.valueOf(rotation.x()));
        list.add(FloatTag.valueOf(rotation.y()));
        list.add(FloatTag.valueOf(rotation.z()));
        list.add(FloatTag.valueOf(rotation.w()));
        stored.put(ROTATION, list);
    }

    /** {@return ce qu'on peut dire d'une definition non résolue} */
    static String describe(CompoundTag stored) {
        OptionalLong hash = definition(stored);
        return hash.isPresent()
                ? "definition " + HexFormat.of().toHexDigits(hash.getAsLong())
                : "sans definition";
    }

    /**
     * Écrit les données d'apparition : definition, état inerte, version du descripteur d'états
     * procéduraux (vide en version 1, ADR-150 D6), orientation, puis l'emprise si elle existe.
     */
    static void writeSpawn(FriendlyByteBuf buffer, SpawnState state) {
        buffer.writeUtf(state.definitionId(), MAX_ID_CHARS);
        buffer.writeBoolean(state.inert());
        buffer.writeByte(SnapshotMessage.DESCRIPTOR_VERSION);
        Quaternionf q = state.rotation();
        buffer.writeFloat(q.x).writeFloat(q.y).writeFloat(q.z).writeFloat(q.w);
        boolean bounded = state.boundsMin() != null && state.boundsMax() != null;
        buffer.writeBoolean(bounded);
        if (bounded) {
            for (Vector3f corner : new Vector3f[] {state.boundsMin(), state.boundsMax()}) {
                buffer.writeFloat(corner.x).writeFloat(corner.y).writeFloat(corner.z);
            }
        }
    }

    /**
     * Lit les données d'apparition, bornées comme toute chaîne réseau. Une orientation non finie ou nulle
     * donne l'identité ; une emprise non finie ou retournée, aucune emprise — la boîte provisoire.
     */
    static SpawnState readSpawn(FriendlyByteBuf buffer) {
        String definitionId = buffer.readUtf(MAX_ID_CHARS);
        boolean inert = buffer.readBoolean();
        buffer.readUnsignedByte(); // descripteur : vide en version 1, rien à lire
        Quaternionf rotation = new Quaternionf(buffer.readFloat(), buffer.readFloat(), buffer.readFloat(),
                buffer.readFloat());
        float norm = rotation.lengthSquared();
        if (Float.isFinite(norm) && norm > MIN_QUATERNION_NORM_SQUARED) {
            rotation.normalize();
        } else {
            rotation.identity();
        }
        Vector3f min = null;
        Vector3f max = null;
        if (buffer.readBoolean()) {
            min = new Vector3f(buffer.readFloat(), buffer.readFloat(), buffer.readFloat());
            max = new Vector3f(buffer.readFloat(), buffer.readFloat(), buffer.readFloat());
            if (!min.isFinite() || !max.isFinite() || min.x > max.x || min.y > max.y || min.z > max.z) {
                min = null;
                max = null;
            }
        }
        return new SpawnState(definitionId, inert, rotation, min, max);
    }
}

package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.entity.AssemblyBinding;
import dev.axion.entity.CustomTable;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Le NBT publié dans {@code docs/schema/persistence-10.md} est celui qu'écrit le code (PARTIE 22.2,
 * ADR-153 D2) : une clé, une taille ou une version changée sans être reportée fait échouer le build.
 */
class PublishedPersistenceSchemaTest {

    /** Une ligne du bloc NBT publié : la clé, puis son type. */
    private static final Pattern KEY_LINE = Pattern.compile("^(axion:[a-z_]+)\\s", Pattern.MULTILINE);

    static String published() throws IOException {
        String repo = System.getProperty("axion.repo.dir");
        assertTrue(repo != null && !repo.isBlank(), "axion.repo.dir non fourni par le build");
        Path file = Path.of(repo, "docs", "schema", "persistence-" + AssemblyBinding.NBT_SCHEMA + ".md");
        assertTrue(Files.isReadable(file), () -> "schéma de persistance publié absent : " + file);
        // Git peut convertir les fins de ligne à l'extraction : seul le contenu compte.
        return Files.readString(file, StandardCharsets.UTF_8).replace("\r\n", "\n");
    }

    static long number(String doc, String regex) {
        Matcher matcher = Pattern.compile(regex, Pattern.MULTILINE).matcher(doc);
        assertTrue(matcher.find(), () -> "le schéma publié ne dit pas : " + regex);
        return Long.parseLong(matcher.group(1).replaceAll("\\s", ""));
    }

    @Test
    @DisplayName("ADR-153 D2 : le bloc publié porte exactement les clés qu'écrit une assembly")
    void clesPubliees() throws IOException {
        CompoundTag stored = AssemblyTags.bound(new CompoundTag(), 0x1234_5678_9abc_def0L);
        new PersistedState(
                        new double[] {1.5, 64.0, -3.25},
                        new float[] {0f, 0f, 0f, 1f},
                        new float[] {0.5f, -2.0f, 0.125f},
                        new float[] {0f, 1.25f, -0.75f},
                        true,
                        List.of(new PersistedState.Body(7, "capot", 2.5, 63.0, -3.0, new float[] {0f, 0f, 0f, 1f},
                                new float[] {1f, 2f, 3f}, new float[] {-1f, -2f, -3f})),
                        List.of(new PersistedState.Joint(true, 0.5f, "charniere_capot", 0.25f)),
                        new WalkState(new byte[WalkState.WALKER_BYTES + 2 * WalkState.LEG_BYTES], "marche",
                                List.of("gauche", "droite")))
                .write(stored);
        CustomTable custom = CustomTable.read(null, () -> 16_384, false);
        assertTrue(custom.put("demo", new byte[] {1, 2, 3}));
        AssemblyTags.putCustom(stored, custom);
        AssemblyTags.putVariables(stored, java.util.Map.of("gyrophare", 1.0));
        AssemblyTags.putParameters(stored, List.of(new dev.axion.api.assembly.Modifier("upgrades:stage1", "mass",
                dev.axion.api.assembly.Modifier.Operation.ADD, -80)));
        AssemblyTags.putControllers(stored, List.of("turbo:gestion"));
        AssemblyTags.putRevision(stored, 3, "0".repeat(64));
        AssemblyTags.putEnergy(stored, java.util.Map.of("fuel", 12.5, "battery", 0.75));
        AssemblyTags.putWheels(stored, java.util.Map.of("roue_arriere_gauche", 0.5));
        AssemblyTags.putRetractions(stored, java.util.Map.of("roue_avant", 0.5));
        AssemblyTags.putThrusters(stored, java.util.Map.of("tuyere", 0.75));
        AssemblyTags.putLoads(stored, java.util.Map.of("godet", 400.0));
        AssemblyTags.putBallasts(stored, java.util.Map.of("avant", 0.5));
        AssemblyTags.putBogies(stored, List.of("moteur_avant"));
        AssemblyTags.putTemperatures(stored, java.util.Map.of("engine", 350.0));
        AssemblyTags.putJointCommands(stored,
                java.util.Map.of("bras", dev.axion.api.assembly.JointCommand.target(0.8)));
        AssemblyTags.putScale(stored, 0.5);
        AssemblyTags.putNodes(stored, java.util.Map.of("porte_d", new AssemblyTags.SavedNode(true, 2f,
                new float[] {1f, 0f, 0f}, "porte_d_ouverte", List.of("ascenseur:porte"))), java.util.Set.of("porte_d"));
        AssemblyTags.putScaleCause(stored, "atelier:agrandir");
        AssemblyTags.putView(stored,
                new dev.axion.render.InstanceView(java.util.OptionalDouble.of(200.0), java.util.OptionalInt.of(1)));
        AssemblyTags.putForcedSpeeds(stored, java.util.Map.of("missiles:booster", 3400.0));
        AssemblyTags.putOwnDistanceScales(stored,
                java.util.Map.of("vaisseaux:croisiere", dev.axion.api.physics.DistanceScale.of(10)));
        stored.putBoolean(AssemblyTags.FROZEN, true);
        AssemblyTags.putFreezeCauses(stored, List.of("axion:admin"));
        AssemblyTags.putAttachments(stored, List.of(new dev.axion.attach.AttachmentRecord("attelage", null, null,
                new int[] {1, 64, 1}, "axion:rope", 4.0, "demo", 0, Double.NaN)));
        AssemblyTags.putRotation(stored, new org.joml.Quaternionf());
        // ADR-241 : le champ, l'état des parts, les sièges condamnés, le poseur, l'état de départ attendu.
        stored.putByteArray(AssemblyTags.DEFORM, dev.axion.persist.FieldBlob.empty());
        AssemblyTags.putParts(stored, List.of("coque"),
                List.of(new dev.axion.persist.FieldBlob.Part(0, 2, 120.5f, 1.0e6, 3.0e5)));
        AssemblyTags.putSeatsOff(stored, List.of("pilote"), List.of("pilote"));
        AssemblyTags.putPlacer(stored, java.util.UUID.fromString("00000000-0000-0000-0000-000000000001"));
        stored.putBoolean(AssemblyTags.INITIAL, true);

        assertEquals(new TreeSet<>(stored.getAllKeys()), publiees());
    }

    private static Set<String> publiees() throws IOException {
        Set<String> publiees = new TreeSet<>();
        Matcher matcher = KEY_LINE.matcher(published());
        while (matcher.find()) {
            publiees.add(matcher.group(1));
        }
        return publiees;
    }

    @Test
    @DisplayName("ADR-153 D2 : toute clé d'assembly que le code nomme est au bloc publié, une nouvelle comprise")
    void toutesLesClesNommees() throws Exception {
        Set<String> nommees = new TreeSet<>();
        for (Class<?> owner : List.of(AssemblyTags.class, PersistedState.class)) {
            for (java.lang.reflect.Field field : owner.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) && field.getType() == String.class) {
                    field.setAccessible(true);
                    String value = (String) field.get(null);
                    if (value.startsWith(AssemblyTags.PREFIX) && value.length() > AssemblyTags.PREFIX.length()) {
                        nommees.add(value);
                    }
                }
            }
        }
        assertTrue(nommees.size() > 20, () -> "clés trouvées : " + nommees);
        Set<String> publiees = publiees();
        nommees.removeAll(publiees);
        assertEquals(Set.of(), nommees, "clés écrites que le schéma publié ne nomme pas");
    }

    @Test
    @DisplayName("ADR-158 : les deux clés qu'AXION pose dans les données d'un joueur assis sont publiées")
    void clesDUnJoueurAssis() throws IOException {
        String doc = published();
        for (String key : List.of(AxionEntity.REMEMBERED_SEAT, AxionEntity.REMEMBERED_ASSEMBLY)) {
            assertTrue(doc.contains("- **`" + key + "`**"), "clé de joueur non publiée : " + key);
        }
    }

    @Test
    @DisplayName("ADR-153 D2 et D5 : version, tailles et drapeaux publiés sont ceux du code")
    void valeursPubliees() throws IOException {
        String doc = published();
        assertEquals(AssemblyBinding.NBT_SCHEMA, number(doc, "^axion:v\\s+int\\s+(\\d+)$"));
        assertEquals(PersistedState.Body.BYTES, number(doc, "^axion:bodies\\s+byte\\[\\]\\s+(\\d+) octets"));
        assertEquals(PersistedState.Joint.BYTES, number(doc, "^axion:joints\\s+byte\\[\\]\\s+(\\d+) octets"));
        assertEquals(WalkState.WALKER_BYTES, number(doc, "^axion:legs\\s+byte\\[\\]\\s+(\\d+) octets"));
        assertEquals(WalkState.LEG_BYTES, number(doc, "^axion:legs\\s+byte\\[\\]\\s+\\d+ octets, puis (\\d+) par patte"));
        assertEquals(PersistedState.SLEEPING, 1L << number(doc, "^axion:flags\\s+int\\s+bit (\\d+) : endormie"));
        assertEquals(PersistedState.Joint.BROKEN, 1L << number(doc, "`flags u8` \\(bit (\\d+) : rompu"));
    }

    @Test
    @DisplayName("ADR-241 D4 : les clés de l'état d'une part gardée sont celles que le schéma publié nomme")
    void clesDUnePart() throws IOException {
        CompoundTag stored = new CompoundTag();
        AssemblyTags.putParts(stored, List.of("coque"),
                List.of(new dev.axion.persist.FieldBlob.Part(0, 2, 120.5f, 1.0e6, 3.0e5)));
        String doc = published();
        int section = doc.indexOf("### `axion:parts`");
        assertTrue(section >= 0, "le schéma publié ne décrit pas axion:parts");
        String parts = doc.substring(section, doc.indexOf("\n### ", section + 4));
        for (String key : stored.getCompound("axion:parts").getCompound("coque").getAllKeys()) {
            assertTrue(parts.contains("| `" + key + "` |"), "clé de part non publiée : " + key);
        }
        assertTrue(doc.contains("axion:v       int       " + AssemblyBinding.NBT_SCHEMA));
    }

    @Test
    @DisplayName("CAP-39 : les clés d'un node gardé sont celles que le schéma publié nomme")
    void clesDUnNode() throws IOException {
        CompoundTag stored = new CompoundTag();
        AssemblyTags.putNodes(stored, java.util.Map.of("porte_d", new AssemblyTags.SavedNode(true, 2f,
                new float[] {1f, 0f, 0f}, "porte_d_ouverte", List.of("ascenseur:porte"))), java.util.Set.of("porte_d"));
        String doc = published();
        int section = doc.indexOf("### `axion:nodes`");
        assertTrue(section >= 0, "le schéma publié ne décrit pas axion:nodes");
        String nodes = doc.substring(section, doc.indexOf("\n### ", section + 4));
        for (String key : stored.getCompound("axion:nodes").getCompound("porte_d").getAllKeys()) {
            assertTrue(nodes.contains("- **`" + key + "`**"), "clé de node non publiée : " + key);
        }
    }

    @Test
    @DisplayName("R-1711, ADR-153 D6 : registre du monde et plancher de compactage publiés")
    void journalCoteForge() throws IOException {
        String doc = published();
        assertTrue(doc.contains("`data/" + AxionRegistryData.NAME + ".dat`"),
                "le SavedData publié n'est pas " + AxionRegistryData.NAME);
        assertEquals(JournalBridge.COMPACTION_FLOOR, number(doc, "plancher de ([\\d\\s]+) octets"));
    }
}

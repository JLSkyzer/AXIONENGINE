package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.entity.AssemblyBinding;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.List;
import net.minecraft.nbt.CompoundTag;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-219 D8 (CAP-64) : la marche d'un marcheur au NBT, sa migration, ses renommages et son rapprochement. */
class WalkStateTest {

    private static final List<String> PATTES = List.of("av_g", "av_d", "ar_g", "ar_d");
    private static final List<String> ALLURES = List.of("marche", "trot");

    /** Un état de quatre pattes au trot : la patte {@code i} a son pied en x = i + 1 ; les pattes 1 et 2 sont en l'air. */
    private static byte[] auTrot() {
        ByteBuffer state = ByteBuffer.allocate(WalkState.WALKER_BYTES + 4 * WalkState.LEG_BYTES)
                .order(ByteOrder.LITTLE_ENDIAN);
        state.put(0, (byte) 1);
        state.putFloat(4, 0.625f);
        state.putFloat(36, 0.5f);
        // L'avance et le virage du natif : NaN, sans commande.
        state.putFloat(44, Float.NaN);
        state.putFloat(48, Float.NaN);
        for (int leg = 0; leg < 4; leg++) {
            int at = WalkState.WALKER_BYTES + leg * WalkState.LEG_BYTES;
            state.put(at, (byte) (leg == 1 || leg == 2 ? 0 : 0b100_0011));
            state.putFloat(at + 4, leg + 1f);
            state.putFloat(at + 80, 7f);
        }
        return state.array();
    }

    private static PersistedState etat(WalkState walk) {
        return new PersistedState(new double[] {1, 2, 3}, new float[] {0f, 0f, 0f, 1f}, new float[3], new float[3], false,
                List.of(), List.of(), walk);
    }

    private static float pied(byte[] state, int leg) {
        return ByteBuffer.wrap(state).order(ByteOrder.LITTLE_ENDIAN)
                .getFloat(WalkState.WALKER_BYTES + leg * WalkState.LEG_BYTES + 4);
    }

    private static boolean nouvelle(byte[] state, int leg) {
        return (state[WalkState.WALKER_BYTES + leg * WalkState.LEG_BYTES] & WalkState.LEG_NEW) != 0;
    }

    @Test
    @DisplayName("T-1175 : la marche s'écrit et se relit au bit près, ses noms compris ; sans elle, aucune clé")
    void allerRetour() {
        CompoundTag stored = new CompoundTag();
        etat(WalkState.of(auTrot(), PATTES, ALLURES)).write(stored);
        WalkState lu = PersistedState.read(stored).orElseThrow().walk();
        assertArrayEquals(auTrot(), lu.state());
        assertEquals("trot", lu.gait());
        assertEquals(PATTES, lu.legs());
        assertArrayEquals(auTrot(), PersistedState.read(stored).orElseThrow().movedTo(9, 9, 9).walk().state(),
                "posé ailleurs : les points sont au repère du corps");

        etat(null).write(stored);
        assertFalse(stored.contains("axion:legs") || stored.contains("axion:leg_names")
                || stored.contains("axion:leg_gait"));
        assertNull(PersistedState.read(stored).orElseThrow().walk());
    }

    @Test
    @DisplayName("T-1175 : une marche illisible ne coûte que la marche, le reste de l'état se lit")
    void illisible() {
        CompoundTag stored = new CompoundTag();
        etat(WalkState.of(auTrot(), PATTES, ALLURES)).write(stored);
        byte[] infini = auTrot();
        ByteBuffer.wrap(infini).order(ByteOrder.LITTLE_ENDIAN).putFloat(WalkState.WALKER_BYTES + 16, Float.NaN);
        for (byte[] faux : new byte[][] {new byte[7], new byte[WalkState.WALKER_BYTES],
            new byte[WalkState.WALKER_BYTES + 33 * WalkState.LEG_BYTES], infini}) {
            stored.putByteArray("axion:legs", faux);
            assertNull(PersistedState.read(stored).orElseThrow().walk());
        }
    }

    @Test
    @DisplayName("T-1175 : un NBT au schéma 8 se migre au 9, toute clé gardée, sans marche inventée")
    void migration8Vers9() {
        CompoundTag v8 = new CompoundTag();
        etat(null).write(v8);
        v8.putInt("axion:v", 8);
        v8.putByteArray("axion:parts", new byte[] {9});
        CompoundTag v9 = AssemblyTags.migrate(v8);
        assertEquals(10, AssemblyTags.version(v9).orElseThrow(), "la migration va jusqu'au schéma courant (ADR-241)");
        assertEquals(AssemblyBinding.NBT_SCHEMA, AssemblyTags.version(v9).orElseThrow());
        assertArrayEquals(new byte[] {9}, v9.getByteArray("axion:parts"));
        assertNull(PersistedState.read(v9).orElseThrow().walk());
        assertEquals(8, v8.getInt("axion:v"), "l'original n'est pas touché");
    }

    @Test
    @DisplayName("T-1175, CAP-38 : rename.legs et rename.gaits mènent la marche à la definition renommée ; deux pattes"
            + " s'échangent")
    void renommages() {
        CompoundTag stored = new CompoundTag();
        etat(WalkState.of(auTrot(), PATTES, ALLURES)).write(stored);
        dev.axion.definition.Revisions revisions = dev.axion.definition.Revisions.of(
                com.google.gson.JsonParser.parseString("{\"schema\": 18, \"revision\": 2, \"migrations\": [{\"from\": 1,"
                        + " \"rename\": {\"legs\": {\"av_g\": \"av_d\", \"av_d\": \"av_g\", \"ar_g\": \"arriere\"},"
                        + " \"gaits\": {\"trot\": \"galop\"}}}]}").getAsJsonObject());
        AssemblyTags.evolve(stored, revisions, "sha", 1L, note -> {});
        WalkState lu = PersistedState.read(stored).orElseThrow().walk();
        assertEquals(List.of("av_d", "av_g", "arriere", "ar_d"), lu.legs());
        assertEquals("galop", lu.gait());

        WalkState.Outcome rendu = WalkState.match(lu, List.of("av_g", "av_d", "arriere", "ar_d"), List.of("galop"));
        assertTrue(rendu.lost().isEmpty() && rendu.fresh().isEmpty(), rendu.toString());
        assertEquals(0, rendu.state()[0], "le galop est au rang 0 de la definition renommée");
        assertEquals(2f, pied(rendu.state(), 0), "av_g est l'ancienne av_d");
        assertEquals(1f, pied(rendu.state(), 1));
        assertEquals(3f, pied(rendu.state(), 2));
        assertTrue(dev.axion.definition.Revisions.of(com.google.gson.JsonParser.parseString("{\"schema\": 18}")
                .getAsJsonObject()).migrations().isEmpty());
    }

    @Test
    @DisplayName("T-1175 : une patte nouvelle prend son repos, une disparue se dit, l'ordre de la definition fait foi")
    void pattesNouvellesEtPerdues() {
        WalkState walk = WalkState.of(auTrot(), PATTES, ALLURES);
        WalkState.Outcome rendu = WalkState.match(walk, List.of("ar_d", "milieu", "av_g"), ALLURES);
        assertEquals(List.of("patte « av_d »", "patte « ar_g »"), rendu.lost());
        assertEquals(List.of("patte « milieu »"), rendu.fresh());
        assertEquals(3, WalkState.legCount(rendu.state()));
        assertEquals(4f, pied(rendu.state(), 0));
        assertTrue(nouvelle(rendu.state(), 1));
        assertEquals(1f, pied(rendu.state(), 2));
        assertEquals(1, rendu.state()[0], "l'allure tient");

        assertNull(WalkState.match(walk, List.of(), List.of()).state(), "une definition sans pattes");
        assertNull(WalkState.match(null, PATTES, ALLURES).state(), "une sauvegarde d'avant le schéma 9");
    }

    @Test
    @DisplayName("T-1175 : une allure disparue rend le choix au moteur ; une patte en l'air reprend son repos")
    void allureDisparue() {
        WalkState.Outcome rendu = WalkState.match(WalkState.of(auTrot(), PATTES, ALLURES), PATTES, List.of("marche"));
        assertEquals(List.of("allure « trot »"), rendu.lost());
        assertEquals((byte) 0xFF, rendu.state()[0]);
        assertEquals(0f, ByteBuffer.wrap(rendu.state()).order(ByteOrder.LITTLE_ENDIAN).getFloat(4));
        assertFalse(nouvelle(rendu.state(), 0));
        assertTrue(nouvelle(rendu.state(), 1) && nouvelle(rendu.state(), 2));
        assertFalse(nouvelle(rendu.state(), 3));
    }

    @Test
    @DisplayName("T-1175 : des pattes sans nom se rapprochent par rang, seulement si leur nombre n'a pas changé")
    void sansNoms() {
        WalkState walk = WalkState.of(auTrot(), List.of("av_g", "", "ar_g", "ar_d"), ALLURES);
        assertNull(walk.legs());
        assertArrayEquals(auTrot(), WalkState.match(walk, PATTES, ALLURES).state());
        assertNull(WalkState.match(walk, List.of("a", "b"), ALLURES).state());
    }

    @Test
    @DisplayName("T-1175, ADR-189 D3 : à une autre échelle, les points et la hauteur suivent, le reste ne bouge pas")
    void echelle() {
        byte[] double_ = etat(WalkState.of(auTrot(), PATTES, ALLURES)).scaled(2.0).walk().state();
        ByteBuffer lu = ByteBuffer.wrap(double_).order(ByteOrder.LITTLE_ENDIAN);
        assertEquals(0.625f, lu.getFloat(4), "la phase");
        assertEquals(1f, lu.getFloat(36), "la hauteur");
        assertEquals(8f, pied(double_, 3));
        assertEquals(14f, lu.getFloat(WalkState.WALKER_BYTES + 80), "l'arrivée d'un pas mené");
        assertEquals(auTrot()[WalkState.WALKER_BYTES], double_[WalkState.WALKER_BYTES], "les étapes");
    }
}

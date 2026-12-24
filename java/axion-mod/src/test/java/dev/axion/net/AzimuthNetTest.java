package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.Arrays;
import java.util.List;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** ADR-209, tranche 7 : l'azimut d'un occupant debout sur le fil, de son client au serveur, puis aux autres. */
class AzimuthNetTest {

    private static AssemblyState.Azimuths azimuts(int... couples) {
        AssemblyState.SeatAzimuth[] sieges = new AssemblyState.SeatAzimuth[couples.length / 2];
        for (int at = 0; at < sieges.length; at++) {
            sieges[at] = new AssemblyState.SeatAzimuth(couples[2 * at], couples[2 * at + 1]);
        }
        return new AssemblyState.Azimuths(List.of(sieges));
    }

    private static AssemblyState etat() {
        return AssemblyState.of(new double[] {1, 2, 3}, new float[] {0, 0, 0, 1}, new float[3], new float[3], null, null,
                false);
    }

    private static SnapshotMessage.Entry relue(SnapshotMessage.Entry entree, int sequence) throws MalformedPacketException {
        SnapshotMessage message = new SnapshotMessage(sequence, 1, SnapshotMessage.DESCRIPTOR_VERSION, List.of(entree));
        byte[] octets = message.encode();
        assertEquals(octets.length, SnapshotMessage.headerSize(sequence, 1, 1) + SnapshotMessage.encodedSize(entree),
                "la taille annoncée est celle du fil");
        SnapshotMessage.Entry lue = SnapshotMessage.decode(octets).entries().get(0);
        assertEquals(entree, lue);
        return lue;
    }

    @Test
    @DisplayName("T-1152 : C2S_Azimuth fait l'aller-retour en cinq octets, et un message mal formé est refusé")
    void leMessage() throws MalformedPacketException {
        AzimuthMessage message = AzimuthMessage.of(1200, 3, -90f);
        byte[] octets = message.encode();
        assertEquals(5, octets.length, "genre, entité sur deux octets, siège, azimut");
        assertEquals(message, AzimuthMessage.decode(octets));
        assertEquals(192, message.azimuth().steps());
        assertThrows(MalformedPacketException.class, () -> AzimuthMessage.decode(Arrays.copyOf(octets, 4)));
        assertThrows(MalformedPacketException.class, () -> AzimuthMessage.decode(Arrays.copyOf(octets, 6)));
        assertThrows(MalformedPacketException.class, () -> AzimuthMessage.decode(new AckMessage(0, List.of()).encode()));
    }

    @Test
    @DisplayName("T-1152 : le serveur rend une fois le dernier azimut reçu, et le compte avec les places portées, pas avec les"
            + " acquittements")
    void auServeur() {
        PlayerSync joueur = new PlayerSync(new SnapshotSender(10, 32_768), 3);
        assertNull(joueur.drainAzimuth());
        for (int pas = 0; pas < 3; pas++) {
            joueur.onClientFrame(Fragments.split(new AckMessage(0, List.of()).encode(), 0).get(0));
            joueur.onClientFrame(Fragments.split(new AzimuthMessage(7, new AssemblyState.SeatAzimuth(1, pas)).encode(), 0)
                    .get(0));
        }
        joueur.onClientFrame(Fragments.split(new AzimuthMessage(7, new AssemblyState.SeatAzimuth(1, 99)).encode(), 0).get(0));
        assertEquals(2, joueur.drainAzimuth().azimuth().steps(), "la quatrième trame passe le plafond");
        assertNull(joueur.drainAzimuth(), "rendu une fois");
    }

    @Test
    @DisplayName("T-1153 : l'azimut part entier quand il change, se tait sinon, et se retire à la descente")
    void dansUnSnapshot() throws MalformedPacketException {
        AssemblyState debout = etat().withAzimuths(azimuts(1, 200, 4, 7));
        SnapshotMessage.Entry complete = relue(SnapshotMessage.Entry.full(9, debout), 1);
        assertEquals(debout, complete.resolve(null));
        SnapshotMessage.Entry inchangee = relue(SnapshotMessage.Entry.delta(9, 1, debout, debout), 2);
        assertNull(inchangee.azimuths());
        assertEquals(debout, inchangee.resolve(debout));
        AssemblyState tourne = debout.withAzimuths(azimuts(1, 201, 4, 7));
        SnapshotMessage.Entry delta = relue(SnapshotMessage.Entry.delta(9, 1, debout, tourne), 2);
        assertEquals(tourne, delta.resolve(debout));
        SnapshotMessage.Entry descendus = relue(SnapshotMessage.Entry.delta(9, 1, debout, etat()), 2);
        assertEquals(etat(), descendus.resolve(debout));
        // Le reste de l'état garde l'azimut.
        assertEquals(debout.azimuths(), debout.withCarried(AssemblyState.Carried.NONE)
                .withReadings(AssemblyState.Readings.NONE).withVariables(AssemblyState.VariableValues.NONE).azimuths());
        assertThrows(IllegalArgumentException.class, () -> azimuts(4, 0, 1, 0), "rangs qui ne croissent pas");
        assertThrows(IllegalArgumentException.class, () -> azimuts(4, 0, 4, 0), "un siège deux fois");
        assertThrows(IllegalArgumentException.class, () -> azimuts(1, 256), "au-delà d'un octet");
    }

    @Test
    @DisplayName("T-1153 : une assembly endormie dont un occupant est debout part à NORMAL")
    void endormieADix() {
        AssemblyState dort = AssemblyState.of(new double[3], new float[] {0, 0, 0, 1}, new float[3], new float[3], null,
                null, true);
        assertEquals(SnapshotSender.Frequency.LOW, SnapshotSender.Frequency.of(dort));
        assertEquals(SnapshotSender.Frequency.NORMAL, SnapshotSender.Frequency.of(dort.withAzimuths(azimuts(0, 1))));
    }

    @Test
    @DisplayName("T-1153 : chez le client, l'azimut s'interpole au temps de rendu par le plus court chemin")
    void auTempsDeRendu() {
        AzimuthTrack suite = new AzimuthTrack();
        assertTrue(Float.isNaN(suite.at(1, 0)), "rien reçu");
        double tick = ServerClock.TICK_MILLIS;
        suite.push(10, azimuts(1, 120));
        suite.push(12, azimuts(1, 136, 2, 64));
        suite.push(11, azimuts(1, 0));
        assertEquals(168.75f, suite.at(1, 5 * tick), 1e-3f, "avant le premier : le premier");
        assertEquals(-180f, suite.at(1, 11 * tick), 1e-3f, "à mi-chemin, au travers de 180° ; le tick 11 arrive trop tard");
        assertEquals(90f, suite.at(2, 11 * tick), 1e-3f, "un nouveau venu prend le sien");
        assertEquals(-168.75f, suite.at(1, 40 * tick), 1e-3f, "au-delà du dernier : tenu");
        suite.push(13, AssemblyState.Azimuths.NONE);
        assertTrue(Float.isNaN(suite.at(1, 13 * tick)), "descendu");
    }
}

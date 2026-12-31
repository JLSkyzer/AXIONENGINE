package dev.axion.net;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-1458 : dix véhicules qui se heurtent devant un joueur, du serveur au client, par les vrais messages et leurs trames, sous
 * le débit par défaut (ADR-240 D11). Le mouvement et les chocs sont inventés ; la taille d'un impact et celle
 * d'une région martelée sont celles que l'essai natif de même numéro mesure ; la seconde se rejoue aussi au pire, une grille de
 * 9 x 9 x 9 nœuds que rien ne compresse. Les octets s'écrivent dans la sortie de l'essai. T-829 joue la même scène à vingt engins,
 * frappés cent fois par seconde chacun.
 */
class DeformBandwidthTest {

    private static final int ENGINS = 10;
    private static final int REGIONS = 6;
    private static final long DEBIT = 32_768;

    /** Octets d'un impact dans un bloc : 1 928 pour 72 ({@code deform_net_abi}). */
    private static final int OCTETS_IMPACT = 27;

    /** Octets d'un instantané d'une région : mesuré par {@code deform_net_abi}, puis au pire. */
    private static final int[] OCTETS_REGION = {224, 9 * 9 * 9 * 3 + 64 + 22};

    /** Le client : ce qu'il tient de chaque région, par les messages seuls. */
    private static final class Client {
        final DeformInbox boite = new DeformInbox(1);
        final Fragments.Reassembler fragments = new Fragments.Reassembler();
        final Map<Integer, TreeMap<Integer, Long>> tenu = new HashMap<>();

        void recoit(List<byte[]> trames, long tick) throws MalformedPacketException {
            for (byte[] trame : trames) {
                byte[] message = fragments.accept(trame);
                if (message == null) {
                    continue;
                }
                if (message[0] == MessageKinds.IMPACTS) {
                    boite.accept(ImpactsMessage.decode(message), tick);
                } else {
                    boite.accept(DeformSnapshotMessage.decode(message), tick);
                }
            }
            DeformInbox.Batch lot = boite.take(engin -> true, tick);
            for (DeformInbox.Snapshot instantane : lot.snapshots()) {
                TreeMap<Integer, Long> regions = tenu.computeIfAbsent(instantane.handle(), k -> new TreeMap<>());
                if (DeformBlob.whole(instantane.blob())) {
                    regions.clear();
                }
                ByteBuffer blob = ByteBuffer.wrap(instantane.blob()).order(ByteOrder.LITTLE_ENDIAN);
                for (DeformBlob.Slice region : DeformBlob.regions(instantane.blob())) {
                    regions.put(region.region(), (long) blob.getInt(region.offset() + 2));
                }
            }
            ByteBuffer blocs = ByteBuffer.wrap(lot.blocks()).order(ByteOrder.LITTLE_ENDIAN);
            while (blocs.hasRemaining()) {
                int debut = blocs.position();
                int engin = blocs.getInt();
                blocs.position(debut + 12);
                int longueur = blocs.getInt();
                int region = blocs.getInt();
                long rang = blocs.getInt();
                tenu.computeIfAbsent(engin, k -> new TreeMap<>()).merge(region, rang, Math::max);
                blocs.position(debut + 16 + (longueur + 7 & ~7));
            }
        }

        byte[] empreintes(int engin) {
            TreeMap<Integer, DeformFixtures.Region> regions = new TreeMap<>();
            tenu.getOrDefault(engin, new TreeMap<>()).forEach((region, rang) ->
                    regions.put(region, new DeformFixtures.Region(rang, rang * 31, 0)));
            return DeformFixtures.digests(regions);
        }
    }

    private record Bilan(int ticks, long total, long pire, long mouvement, long deformation, int retardMax, DeformSync sync) {}

    /**
     * Joue la scène ; {@code chocs} impacts par engin et par tick pendant deux secondes, puis du calme jusqu'à ce que tout
     * soit parti, quatre secondes au moins.
     */
    private static Bilan joue(ReplicationMode mode, int engins, int chocs, int octetsRegion) throws MalformedPacketException {
        PlayerSync joueur = new PlayerSync(new SnapshotSender(10, DEBIT), 1000);
        DeformSync sync = new DeformSync(new DeformSync.Settings(64, 4, 16, 3, 40), mode, "profils");
        joueur.replicateDeformation(sync);
        DeformFixtures champ = new DeformFixtures();
        for (int engin = 1; engin <= engins; engin++) {
            champ.engines.put(engin, new TreeMap<>());
            joueur.track(engin);
        }
        Client client = new Client();
        List<Long> parTick = new ArrayList<>();
        long rang = 0;
        long mouvement = 0;
        long deformation = 0;
        int retard = 0;
        int retardMax = 0;
        int numero = 0;
        for (long tick = 1; tick <= 120 || sync.pending() > 0 && tick < 1200; tick++) {
            long date = tick;
            long octets = 0;
            for (byte[] trame : joueur.tick(tick, engin -> new SnapshotSender.Candidate(engin, etat(engin, date),
                    SnapshotSender.Frequency.of(etat(engin, date)), engin), numero++)) {
                octets += trame.length;
                mouvement += trame.length;
            }
            if (tick <= 40) {
                for (int engin = 1; engin <= engins; engin++) {
                    Map<Integer, Integer> parRegion = new TreeMap<>();
                    for (int choc = 0; choc < chocs; choc++) {
                        parRegion.merge((int) ((tick / 7 + choc) % REGIONS), 1, Integer::sum);
                    }
                    List<DeformSync.Block> blocs = new ArrayList<>();
                    for (Map.Entry<Integer, Integer> region : parRegion.entrySet()) {
                        rang += region.getValue();
                        champ.region(engin, region.getKey(), rang, rang * 31, octetsRegion);
                        ByteBuffer bloc = ByteBuffer.allocate(region.getValue() * OCTETS_IMPACT).order(ByteOrder.LITTLE_ENDIAN);
                        bloc.putInt(region.getKey()).putInt((int) rang);
                        blocs.add(new DeformSync.Block(region.getKey(), region.getValue(), bloc.array()));
                    }
                    sync.impacts(tick, engin, blocs);
                }
            }
            int depart = numero;
            int[] suivant = {depart};
            List<byte[]> trames = joueur.deformFrames(tick, engin -> engin, champ, () -> suivant[0]++);
            numero = suivant[0];
            for (byte[] trame : trames) {
                octets += trame.length;
                deformation += trame.length;
            }
            client.recoit(trames, tick);
            if (tick % 40 == 0) {
                AckMessage.Digests dit = client.boite.digests(champ.engines.keySet(), client::empreintes, tick);
                if (dit != null) {
                    sync.onDigests(AckMessage.decode(new AckMessage(0, List.of(), dit).encode()).digests());
                }
            }
            retard = sync.pending() == 0 ? 0 : retard + 1;
            retardMax = Math.max(retardMax, retard);
            parTick.add(octets);
        }
        for (int engin = 1; engin <= engins; engin++) {
            org.junit.jupiter.api.Assertions.assertArrayEquals(champ.digests(engin), client.empreintes(engin),
                    "l'engin " + engin + " est le même des deux côtés");
        }
        long pire = 0;
        for (int debut = 0; debut + 20 <= parTick.size(); debut++) {
            pire = Math.max(pire, parTick.subList(debut, debut + 20).stream().mapToLong(Long::longValue).sum());
        }
        return new Bilan(parTick.size(), parTick.stream().mapToLong(Long::longValue).sum(), pire, mouvement, deformation, retardMax, sync);
    }

    /** Un état qui change à chaque tick, comme celui d'un véhicule qui roule. */
    private static AssemblyState etat(int engin, long tick) {
        return new AssemblyState(engin * 5000L + tick * 700, 64L * 4096, tick * 311, (int) (0x4000_0000 + tick * 7919),
                new AssemblyState.Velocity((short) (900 + tick), (short) tick, (short) (300 - tick), (short) tick, (short) 5,
                        (short) (6 + tick)),
                new AssemblyState.Bounds((short) -128, (short) -128, (short) -128, (short) 128, (short) 128, (short) 128),
                false);
    }

    @Test
    @DisplayName("T-1458, T-821, T-823 : dix véhicules se heurtent deux secondes : tout arrive, sous le plafond, et les champs sont les mêmes")
    void dixVehicules() throws MalformedPacketException {
        for (int octets : OCTETS_REGION) {
            for (int chocs : new int[] {1, 4, 16}) {
                for (ReplicationMode mode : ReplicationMode.values()) {
                    borne("T-1458", mode, ENGINS, chocs, octets);
                }
            }
        }
    }

    @Test
    @DisplayName("T-829 : vingt engins frappés cent fois par seconde chacun : le trafic est mesuré, borné, et les champs sont les mêmes")
    void vingtEnginsCentImpactsParSeconde() throws MalformedPacketException {
        for (int octets : OCTETS_REGION) {
            for (ReplicationMode mode : ReplicationMode.values()) {
                borne("T-829", mode, 20, 5, octets);
            }
        }
    }

    /** Joue la scène, en écrit les octets, et refuse ce qui dépasse le débit ou reste en route. */
    private static void borne(String essai, ReplicationMode mode, int engins, int chocs, int octets) throws MalformedPacketException {
        Bilan bilan = joue(mode, engins, chocs, octets);
        System.out.printf(java.util.Locale.ROOT, "%s : %s, %d engins, région de %d octets, %d choc(s) par engin et par tick :"
                + " pire seconde %d octets, mouvement %d, déformation %d en %d ticks (%d impacts, %d instantanés), attente la plus"
                + " longue %d ticks%n", essai, mode, engins, octets, chocs, bilan.pire(), bilan.mouvement(), bilan.deformation(),
                bilan.ticks(), bilan.sync().counters().impacts(), bilan.sync().counters().snapshots(), bilan.retardMax());
        assertEquals(0, bilan.sync().pending());
        assertEquals(0, bilan.sync().counters().divergences());
        // Le seau de R-1664 tient une seconde d'avance : le débit se tient en moyenne, une seconde peut en porter deux.
        long message = 6L * octets + 64;
        assertTrue(bilan.pire() <= 2 * DEBIT + message, "pire seconde : " + bilan.pire());
        assertTrue(bilan.total() <= DEBIT + bilan.ticks() * DEBIT / 20 + message, "la scène : " + bilan.total());
        if (mode == ReplicationMode.SNAPSHOT) {
            assertEquals(0, bilan.sync().counters().impacts());
        }
    }
}

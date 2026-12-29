package dev.axion.net;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.TreeMap;

/** Un champ de déformation feint pour les essais du réseau : par engin, des régions, leur dernier impact et leur empreinte. */
final class DeformFixtures implements DeformSync.Fields {

    /** Une région : le rang de son dernier impact, son empreinte, les octets de ses trames. */
    record Region(long lastSeq, long digest, int payload) {}

    final TreeMap<Integer, TreeMap<Integer, Region>> engines = new TreeMap<>();

    DeformFixtures region(int handle, int region, long lastSeq, long digest, int payload) {
        engines.computeIfAbsent(handle, key -> new TreeMap<>()).put(region, new Region(lastSeq, digest, payload));
        return this;
    }

    @Override
    public byte[] snapshot(int handle) {
        TreeMap<Integer, Region> regions = engines.get(handle);
        return regions == null ? null : blob(true, regions);
    }

    static byte[] blob(boolean whole, TreeMap<Integer, Region> regions) {
        int size = 4;
        for (Region region : regions.values()) {
            size += 26 + region.payload();
        }
        ByteBuffer out = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN);
        out.put((byte) 2).put((byte) (whole ? 0 : 1)).putShort((short) regions.size());
        regions.forEach((rank, region) -> {
            out.putShort(rank.shortValue()).putInt((int) region.lastSeq()).putLong(region.digest())
                    .putInt(region.payload()).putLong(0L).put(new byte[region.payload()]);
        });
        return out.array();
    }

    @Override
    public byte[] digests(int handle) {
        TreeMap<Integer, Region> regions = engines.get(handle);
        return regions == null ? null : digests(regions);
    }

    static byte[] digests(TreeMap<Integer, Region> regions) {
        if (regions.isEmpty()) {
            return new byte[0];
        }
        WireWriter out = new WireWriter(16).varUInt(regions.size());
        regions.forEach((rank, region) -> out.varUInt(rank).varULong(region.lastSeq()).i64(region.digest()));
        return out.toByteArray();
    }

    /** Un débit sans fin, ou d'un nombre d'octets. */
    static final class Debit implements DeformSync.Budget {
        double reste;
        final double parTick;

        Debit(double reste, double parTick) {
            this.reste = reste;
            this.parTick = parTick;
        }

        @Override
        public boolean spend(int bytes) {
            if (reste <= 0) {
                return false;
            }
            reste -= bytes;
            return true;
        }

        @Override
        public double margin(int reservedTicks) {
            return reste - reservedTicks * parTick;
        }
    }

    static Debit large() {
        return new Debit(1e9, 0);
    }
}

package dev.axion.bridge;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * Les grappes de simulation d'une dimension, telles que le natif les rend (ADR-207 D6) : chacune avec son origine
 * flottante, son nombre de corps d'assemblies et son étendue, et la grappe de chaque assembly.
 *
 * <p>Table de {@code axion_sim_clusters} : le nombre de grappes et le nombre d'assemblies ({@code u32} chacun), les
 * grappes de 40 octets, les assemblies de 12 octets, tout en petit-boutiste.
 *
 * @param clusters les grappes, de la plus petite clé à la plus grande
 * @param members les assemblies de la dimension et leur grappe
 */
public record SimClusters(List<Cluster> clusters, List<Member> members) {

    /** Taille d'une grappe sur le fil, en octets. */
    static final int CLUSTER_BYTES = 40;

    /** Taille d'une assembly sur le fil, en octets. */
    static final int MEMBER_BYTES = 12;

    /** Taille de l'en-tête : les deux comptes. */
    static final int HEADER_BYTES = 8;

    /** Une dimension sans grappe. */
    public static final SimClusters NONE = new SimClusters(List.of(), List.of());

    /**
     * Construit la table.
     *
     * @param clusters les grappes
     * @param members les assemblies
     */
    public SimClusters {
        clusters = List.copyOf(Objects.requireNonNull(clusters, "clusters"));
        members = List.copyOf(Objects.requireNonNull(members, "members"));
    }

    /**
     * Une grappe.
     *
     * @param cluster son identifiant dans sa dimension
     * @param bodies le nombre de corps de ses assemblies
     * @param originX l'abscisse de son origine flottante, en blocs
     * @param originY l'ordonnée de son origine flottante, en blocs
     * @param originZ la cote de son origine flottante, en blocs
     * @param reach la plus grande distance d'un corps d'assembly à l'origine, en blocs
     */
    public record Cluster(int cluster, int bodies, double originX, double originY, double originZ, double reach) {

        /**
         * {@return le pas du {@code f32} à l'étendue de la grappe, en blocs : la plus petite longueur que sa simulation
         * distingue au plus loin de son origine (ADR-207 D1)}
         */
        public double worstStep() {
            return Math.ulp((float) reach);
        }
    }

    /**
     * Une assembly et sa grappe.
     *
     * @param index l'index de son handle natif
     * @param generation sa génération
     * @param cluster sa grappe
     */
    public record Member(int index, int generation, int cluster) {
    }

    /**
     * Lit une table.
     *
     * @param bytes les octets de la table, exactement
     * @return la table
     * @throws IllegalArgumentException si sa longueur n'est pas celle que ses comptes annoncent
     */
    public static SimClusters decode(byte[] bytes) {
        Objects.requireNonNull(bytes, "bytes");
        if (bytes.length < HEADER_BYTES) {
            throw new IllegalArgumentException("table des grappes tronquée : " + bytes.length + " octets");
        }
        ByteBuffer in = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN);
        long clusters = Integer.toUnsignedLong(in.getInt());
        long members = Integer.toUnsignedLong(in.getInt());
        long expected = HEADER_BYTES + clusters * CLUSTER_BYTES + members * MEMBER_BYTES;
        if (expected != bytes.length) {
            throw new IllegalArgumentException("table des grappes de " + bytes.length + " octets, " + expected
                    + " annoncés");
        }
        List<Cluster> clusterList = new ArrayList<>();
        for (long index = 0; index < clusters; index++) {
            clusterList.add(new Cluster(in.getInt(), in.getInt(), in.getDouble(), in.getDouble(), in.getDouble(),
                    in.getDouble()));
        }
        List<Member> memberList = new ArrayList<>();
        for (long index = 0; index < members; index++) {
            memberList.add(new Member(in.getInt(), in.getInt(), in.getInt()));
        }
        return new SimClusters(clusterList, memberList);
    }

    /**
     * La grappe d'une assembly.
     *
     * @param index l'index de son handle natif
     * @param generation sa génération
     * @return la grappe, ou vide si le natif ne la connaît pas
     */
    public Optional<Cluster> clusterOf(int index, int generation) {
        for (Member member : members) {
            if (member.index() == index && member.generation() == generation) {
                return clusters.stream().filter(cluster -> cluster.cluster() == member.cluster()).findFirst();
            }
        }
        return Optional.empty();
    }
}

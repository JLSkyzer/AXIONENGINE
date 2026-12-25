import java.io.*;
import java.nio.*;
import java.nio.channels.FileChannel;
import java.nio.file.*;
import java.util.*;

/**
 * Qui retient un objet : lit une copie du tas au format HPROF et dit, pour chaque instance d'une classe, le plus court
 * chemin depuis une racine du ramasse-miettes (fils, pile, JNI, classes) jusqu'à elle. Les références faibles ne comptent
 * pas : c'est la définition de ce qui retient un objet.
 *
 * <p>Outil de développement (ADR-226), sans dépendance : {@code java -Xmx6g tools/diag/TasDeFuite.java <tas.hprof>
 * <classe>}, par exemple {@code net.minecraft.server.level.ServerLevel}. La copie vient de
 * {@code gradlew runGameTestServer -PessaiEspaces=axion_fuite -PessaiTas=true} ({@code .runs/gametest/fuite-tas.hprof}),
 * ou de {@code jcmd <pid> GC.heap_dump -all=false <fichier>}. Elle se lit en un passage, avec la mémoire d'environ deux
 * fois le nombre d'objets en entiers : 4 Go suffisent pour un tas de 450 Mo.
 */
public class TasDeFuite {
    static int ID;
    static MappedByteBuffer[] fen;
    static long taille;
    static final long FEN = 1L << 30;

    static byte u1(long p) { return fen[(int) (p / FEN)].get((int) (p % FEN)); }
    static int u4(long p) { return ((u1(p) & 255) << 24) | ((u1(p + 1) & 255) << 16) | ((u1(p + 2) & 255) << 8) | (u1(p + 3) & 255); }
    static int u2(long p) { return ((u1(p) & 255) << 8) | (u1(p + 1) & 255); }
    static long id(long p) { return ID == 8 ? ((long) u4(p) << 32) | (u4(p + 4) & 0xffffffffL) : (u4(p) & 0xffffffffL); }
    static int tailleType(int t) { return switch (t) { case 2 -> ID; case 4, 8 -> 1; case 5, 9 -> 2; case 6, 10 -> 4; case 7, 11 -> 8; default -> throw new IllegalStateException("type " + t); }; }

    // table id -> index
    static long[] cles = new long[1 << 22];
    static int[] vals = new int[1 << 22];
    static int nb = 0;
    static void put(long k, int v) {
        if (nb * 2 >= cles.length) {
            long[] ck = cles; int[] cv = vals; cles = new long[ck.length * 2]; vals = new int[ck.length * 2]; Arrays.fill(vals, -1);
            nb = 0;
            for (int i = 0; i < ck.length; i++) if (cv[i] >= 0) put(ck[i], cv[i]);
        }
        int h = (int) ((k * 0x9E3779B97F4A7C15L) >>> 40) & (cles.length - 1);
        while (vals[h] >= 0 && cles[h] != k) h = (h + 1) & (cles.length - 1);
        if (vals[h] < 0) nb++;
        cles[h] = k; vals[h] = v;
    }
    static int get(long k) {
        int h = (int) ((k * 0x9E3779B97F4A7C15L) >>> 40) & (cles.length - 1);
        while (vals[h] >= 0) { if (cles[h] == k) return vals[h]; h = (h + 1) & (cles.length - 1); }
        return -1;
    }

    static int n = 0;
    static long[] pos = new long[1 << 20];   // position du sous-enregistrement
    static byte[] kind = new byte[1 << 20];  // 0x20 classe, 0x21 instance, 0x22 tableau d'objets, 0x23 tableau primitif
    static long[] oid = new long[1 << 20];
    static int[] parent; static int[] arete; static byte[] racine;
    static Map<Long, String> chaines = new HashMap<>();

    static class Classe { long id, sup; String nom; int[] types; long[] noms; long[] statiquesObj; long[] statiquesNom; int tailleInst; boolean reference; }
    static Map<Long, Classe> classes = new HashMap<>();
    static Map<Long, Long> nomClasse = new HashMap<>();
    static Map<Long, String> threads = new HashMap<>();

    static void ajouter(long p, int k, long o) {
        if (n == pos.length) { pos = Arrays.copyOf(pos, n * 2); kind = Arrays.copyOf(kind, n * 2); oid = Arrays.copyOf(oid, n * 2); }
        pos[n] = p; kind[n] = (byte) k; oid[n] = o; put(o, n); n++;
    }

    static long[] racinesObj = new long[1 << 16]; static byte[] racinesType = new byte[1 << 16]; static int nr = 0;
    static void racine(long o, int t) {
        if (nr == racinesObj.length) { racinesObj = Arrays.copyOf(racinesObj, nr * 2); racinesType = Arrays.copyOf(racinesType, nr * 2); }
        racinesObj[nr] = o; racinesType[nr++] = (byte) t;
    }

    public static void main(String[] a) throws Exception {
        Arrays.fill(vals, -1);
        FileChannel c = FileChannel.open(Path.of(a[0]));
        taille = c.size();
        fen = new MappedByteBuffer[(int) (taille / FEN) + 1];
        for (int i = 0; i < fen.length; i++) fen[i] = c.map(FileChannel.MapMode.READ_ONLY, i * FEN, Math.min(FEN + 64, taille - i * FEN));
        long p = 0;
        while (u1(p) != 0) p++;
        p++;
        ID = u4(p); p += 12;
        List<Long> segments = new ArrayList<>();
        while (p < taille) {
            int tag = u1(p) & 255; long len = u4(p + 5) & 0xffffffffL; long corps = p + 9;
            if (tag == 1) {
                byte[] b = new byte[(int) len - ID]; for (int i = 0; i < b.length; i++) b[i] = u1(corps + ID + i);
                chaines.put(id(corps), new String(b, "UTF-8"));
            } else if (tag == 2) {
                nomClasse.put(id(corps + 4), id(corps + 4 + ID + 4));
            } else if (tag == 0x0C || tag == 0x1C) { segments.add(corps); segments.add(corps + len); }
            p = corps + len;
        }
        for (int s = 0; s < segments.size(); s += 2) {
            long q = segments.get(s), fin = segments.get(s + 1);
            while (q < fin) {
                int t = u1(q) & 255; long d = q; q++;
                switch (t) {
                    case 0xFF -> { racine(id(q), t); q += ID; }
                    case 0x01 -> { racine(id(q), t); q += 2 * ID; }
                    case 0x02, 0x03 -> { racine(id(q), t); q += ID + 8; }
                    case 0x04, 0x06 -> { racine(id(q), t); q += ID + 4; }
                    case 0x05, 0x07 -> { racine(id(q), t); q += ID; }
                    case 0x08 -> { long o = id(q); racine(o, t); q += ID + 8; }
                    case 0x20 -> {
                        Classe k = new Classe(); k.id = id(q); q += ID + 4; k.sup = id(q); q += 6 * ID; k.tailleInst = u4(q); q += 4;
                        int cp = u2(q); q += 2;
                        for (int i = 0; i < cp; i++) { q += 2; int ty = u1(q) & 255; q++; q += tailleType(ty); }
                        int ns = u2(q); q += 2;
                        List<long[]> st = new ArrayList<>();
                        for (int i = 0; i < ns; i++) { long nom = id(q); q += ID; int ty = u1(q) & 255; q++; if (ty == 2) st.add(new long[] {id(q), nom}); q += tailleType(ty); }
                        k.statiquesObj = st.stream().mapToLong(x -> x[0]).toArray(); k.statiquesNom = st.stream().mapToLong(x -> x[1]).toArray();
                        int ni = u2(q); q += 2; k.types = new int[ni]; k.noms = new long[ni];
                        for (int i = 0; i < ni; i++) { k.noms[i] = id(q); q += ID; k.types[i] = u1(q) & 255; q++; }
                        classes.put(k.id, k); ajouter(d, 0x20, k.id);
                    }
                    case 0x21 -> { long o = id(q); long cl = id(q + ID + 4); int nbOctets = u4(q + 2 * ID + 4); ajouter(d, 0x21, o); q += 2 * ID + 8 + nbOctets; }
                    case 0x22 -> { long o = id(q); int ne = u4(q + ID + 4); ajouter(d, 0x22, o); q += 2 * ID + 8 + (long) ne * ID; }
                    case 0x23 -> { long o = id(q); int ne = u4(q + ID + 4); int ty = u1(q + ID + 8) & 255; ajouter(d, 0x23, o); q += ID + 9 + (long) ne * tailleType(ty); }
                    default -> throw new IllegalStateException("sous-enregistrement " + t + " en " + d);
                }
            }
        }
        // classes qui sont des Reference
        for (Classe k : classes.values()) {
            for (Classe s = k; s != null; s = classes.get(s.sup)) {
                String nom = nom(s.id);
                if (nom.equals("java.lang.ref.Reference")) { k.reference = true; break; }
                if (s.sup == 0) break;
            }
        }
        System.out.println("objets " + n + ", classes " + classes.size() + ", racines " + nr);
        parent = new int[n]; arete = new int[n]; racine = new byte[n];
        Arrays.fill(parent, -2);
        ArrayDeque<Integer> file = new ArrayDeque<>();
        // ordre des racines : les plus parlantes d'abord, pour que le plus court chemin dise un vrai propriétaire
        int[] ordre = {0x08, 0x03, 0x02, 0x04, 0x06, 0x01, 0x07, 0x05, 0xFF};
        for (int type : ordre) {
            for (int i = 0; i < nr; i++) {
                if ((racinesType[i] & 255) != type) continue;
                int idx = get(racinesObj[i]);
                if (idx >= 0 && parent[idx] == -2) { parent[idx] = -1; racine[idx] = (byte) type; file.add(idx); }
            }
        }
        long[] enfants = new long[64];
        while (!file.isEmpty()) {
            int i = file.poll();
            long q = pos[i]; int k = kind[i];
            if (k == 0x20) {
                Classe cl = classes.get(oid[i]);
                for (int j = 0; j < cl.statiquesObj.length; j++) visiter(i, cl.statiquesObj[j], ix(cl.statiquesNom[j]), file, true);
            } else if (k == 0x21) {
                long cid = id(q + 1 + ID + 4); int nbOctets = u4(q + 1 + 2 * ID + 4); long d = q + 1 + 2 * ID + 8;
                for (Classe cl = classes.get(cid); cl != null; cl = classes.get(cl.sup)) {
                    for (int j = 0; j < cl.types.length; j++) {
                        int ty = cl.types[j];
                        if (ty == 2) {
                            boolean referent = cl.reference && "referent".equals(chaines.get(cl.noms[j]));
                            if (!referent) visiter(i, id(d), ix(cl.noms[j]), file, false);
                        }
                        d += tailleType(ty);
                    }
                    if (cl.sup == 0) break;
                }
            } else if (k == 0x22) {
                int ne = u4(q + 1 + ID + 4); long d = q + 1 + 2 * ID + 8;
                for (int j = 0; j < ne; j++) visiter(i, id(d + (long) j * ID), -3, file, false);
            }
        }
        // les instances cherchées
        String cherche = a[1];
        int vus = 0;
        for (int i = 0; i < n; i++) {
            if (kind[i] != 0x21) continue;
            long cid = id(pos[i] + 1 + ID + 4);
            if (!nom(cid).equals(cherche)) continue;
            vus++;
            System.out.println("== " + cherche + " #" + vus + (parent[i] == -2 ? " : INATTEIGNABLE (pas de racine)" : ""));
            if (parent[i] == -2) continue;
            List<String> chemin = new ArrayList<>();
            for (int j = i; j >= 0; j = parent[j]) {
                String lib = decrire(j);
                if (parent[j] >= 0) lib = (arete[j] == -3 ? "[]" : "." + chaines.get(listeNoms.get(arete[j]))) + " → " + lib; else lib = "RACINE " + Integer.toHexString(racine[j] & 255) + " " + lib;
                chemin.add(0, lib);
                if (parent[j] < 0) break;
            }
            for (String l : chemin) System.out.println("   " + l);
        }
        System.out.println(vus + " instance(s) de " + cherche);
    }

    static List<Long> listeNoms = new ArrayList<>();
    static Map<Long, Integer> indexNoms = new HashMap<>();
    static int ix(long nom) { return indexNoms.computeIfAbsent(nom, k -> { listeNoms.add(k); return listeNoms.size() - 1; }); }

    static void visiter(int de, long o, int nom, ArrayDeque<Integer> file, boolean statique) {
        if (o == 0) return;
        int idx = get(o);
        if (idx < 0 || parent[idx] != -2) return;
        parent[idx] = de; arete[idx] = nom; file.add(idx);
    }

    static String nom(long classId) {
        Long n = nomClasse.get(classId);
        String s = n == null ? "?" : chaines.get(n);
        return s == null ? "?" : s.replace('/', '.');
    }

    static String decrire(int i) {
        if (kind[i] == 0x20) return "classe " + nom(oid[i]);
        if (kind[i] == 0x21) return nom(id(pos[i] + 1 + ID + 4));
        if (kind[i] == 0x22) return "tableau";
        return "tableau primitif";
    }
}

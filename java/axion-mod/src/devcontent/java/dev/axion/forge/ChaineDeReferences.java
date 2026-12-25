package dev.axion.forge;

import java.lang.ref.Reference;
import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.core.Registry;
import net.minecraft.core.RegistryAccess;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import sun.misc.Unsafe;

/**
 * Qui retient un monde fermé : un parcours du graphe d'objets, des racines du jeu jusqu'au monde que l'on cherche (fuite de
 * monde fermé, ADR-226).
 *
 * <p>Le parcours est une largeur d'abord sur les champs de chaque objet — lus sans contrôle d'accès, collections et
 * tableaux compris —, depuis les champs statiques de toutes les classes que les chargeurs du jeu ont chargées (Minecraft,
 * Forge, AXION, les autres mods) et depuis chaque fil vivant. Il ne suit pas une référence faible
 * ({@link Reference#referent}) : une {@code WeakHashMap} ne retient que ses valeurs, et c'est justement ce qui la fait
 * retenir, par sa valeur, la clé qu'elle croit faible. Il s'arrête devant ce qui ne retient pas un monde — les classes,
 * les chargeurs, les registres — et devant un autre monde, et devant chaque entité du monde cherché, qui y est liée par
 * construction : ce qui compte est ce qui les tient, elles.
 *
 * <p>Ce qu'il ne voit pas : les variables locales des piles, et ce que le code natif tient par une référence globale.
 * Un monde que le parcours ne trouve nulle part et que le GC ne prend pas est retenu par l'un de ces deux-là.
 *
 * <p>Le rapport groupe les arêtes qui touchent le monde ou l'une de ses entités par leur chemin depuis la racine, avec
 * le nombre d'objets que chacun retient. Contenu de développement, jamais empaqueté (R-1790).
 */
final class ChaineDeReferences {

    private static final Logger LOGGER = LoggerFactory.getLogger("axion.fuite");

    private static final Unsafe UNSAFE = unsafe();

    /** Un champ qu'on sait lire : par son décalage, ou, pour une classe cachée, par sa réflexion. */
    private record Lecture(String nom, Field champ, long decalage) {
        Object lire(Object objet) {
            try {
                if (decalage >= 0) {
                    return UNSAFE.getObject(objet, decalage);
                }
                return champ.get(objet);
            } catch (ReflectiveOperationException | RuntimeException illisible) {
                return null;
            }
        }
    }

    private static final Map<Class<?>, Lecture[]> CHAMPS = new HashMap<>();

    /** Un objet atteint, avec l'arête qui l'a fait atteindre. */
    private static final class Noeud {
        final Object objet;
        final Noeud parent;
        final String arete;

        Noeud(Object objet, Noeud parent, String arete) {
            this.objet = objet;
            this.parent = parent;
            this.arete = arete;
        }
    }

    private final Object cible;
    private final IdentityHashMap<Object, Noeud> vus = new IdentityHashMap<>(1 << 16);
    private final ArrayDeque<Noeud> file = new ArrayDeque<>();
    /** Chemin de la racine jusqu'à l'objet qui touche le monde, avec ce qu'il touche — et combien d'objets s'y rangent. */
    private final Map<String, int[]> touches = new LinkedHashMap<>();
    private int parcourus;

    private ChaineDeReferences(Object cible) {
        this.cible = cible;
    }

    /**
     * Ce qui retient ce monde.
     *
     * @param cible le monde (ou tout objet) dont on cherche les retenues
     * @return une ligne par chemin distinct depuis une racine ; vide si rien ne le retient
     */
    static List<String> retenues(Object cible) {
        ChaineDeReferences parcours = new ChaineDeReferences(cible);
        long debut = System.nanoTime();
        parcours.racines();
        parcours.parcourir();
        List<String> lignes = new ArrayList<>();
        parcours.touches.forEach((chemin, compte) -> lignes.add(compte[0] + " × " + chemin));
        LOGGER.info("AXION fuite : {} objets parcourus en {} ms, {} chemin(s) vers le monde ou ses entités",
                parcours.parcourus, (System.nanoTime() - debut) / 1_000_000, lignes.size());
        return lignes;
    }

    private void racines() {
        for (Class<?> classe : classesChargees()) {
            for (Field champ : champsStatiques(classe)) {
                Object valeur = lireStatique(champ);
                if (valeur != null) {
                    ajouter(valeur, null, classe.getName() + "." + champ.getName());
                }
            }
        }
        for (Thread fil : Thread.getAllStackTraces().keySet()) {
            ajouter(fil, null, "fil « " + fil.getName() + " »");
        }
    }

    /**
     * Les classes dont les statiques sont des racines : toutes celles d'AXION et de ses contenus d'essai, lues dans le dossier
     * (ou l'archive) qui les porte — la table des classes d'un chargeur, elle, est cachée à la réflexion —, et les classes de
     * Minecraft et de Forge qui tiennent des écouteurs, des serveurs ou des mondes. Une classe qui ne se charge pas ici
     * (client) est sautée.
     */
    private static List<Class<?>> classesChargees() {
        List<Class<?>> classes = new ArrayList<>();
        ClassLoader chargeur = ChaineDeReferences.class.getClassLoader();
        for (String nom : new String[] {
                "net.minecraftforge.common.MinecraftForge", "net.minecraftforge.fml.ModList",
                "net.minecraftforge.server.ServerLifecycleHooks", "net.minecraftforge.fml.javafmlmod.FMLJavaModLoadingContext",
                "net.minecraftforge.common.util.FakePlayerFactory", "net.minecraftforge.common.util.FakePlayer$FakePlayerNetHandler", "net.minecraftforge.eventbus.api.BusBuilder",
                "net.minecraftforge.event.ForgeEventFactory", "net.minecraftforge.fml.loading.FMLLoader",
                "net.minecraft.server.MinecraftServer", "net.minecraft.world.entity.Entity",
                "net.minecraft.gametest.framework.GameTestRunner", "net.minecraft.gametest.framework.GameTestRegistry",
                "net.minecraft.gametest.framework.GameTestTicker", "net.minecraft.gametest.framework.GameTestServer",
                "net.minecraft.server.level.ServerLevel", "net.minecraft.server.level.ServerPlayer",
                "net.minecraft.server.players.PlayerList", "net.minecraft.world.level.Level",
                "net.minecraft.advancements.CriteriaTriggers"}) {
            charger(classes, nom, chargeur);
        }
        // le chargeur de Forge range les classes d'un mod dans un système de fichiers « union:/…/build/resources/main#n!/… » :
        // le module se lit dans cette adresse, et ses classes dans les dossiers de Gradle
        java.net.URL url = AssemblyRuntime.class.getResource("AssemblyRuntime.class");
        String adresse = url == null ? "" : url.toString();
        int fin = adresse.indexOf("/build/");
        int debut = adresse.indexOf(":/") + 2;
        if (fin < 0 || debut < 2) {
            LOGGER.warn("AXION fuite : les classes d'AXION ne se lisent pas depuis {}", adresse);
        } else {
            java.nio.file.Path module = java.nio.file.Path.of(java.net.URLDecoder.decode(adresse.substring(debut, fin),
                    java.nio.charset.StandardCharsets.UTF_8));
            for (String dossier : new String[] {"main", "devcontent"}) {
                java.nio.file.Path racine = module.resolve("build/classes/java").resolve(dossier);
                try (java.util.stream.Stream<java.nio.file.Path> fichiers = java.nio.file.Files.walk(racine)) {
                    for (java.nio.file.Path fichier : (Iterable<java.nio.file.Path>) fichiers::iterator) {
                        String relatif = racine.relativize(fichier).toString().replace('\\', '/');
                        if (relatif.endsWith(".class") && relatif.startsWith("dev/axion/") && !relatif.contains("/client/")
                                && !relatif.startsWith("dev/axion/mixin/") && !relatif.contains("package-info")
                                && !duClient(relatif)) {
                            charger(classes, relatif.substring(0, relatif.length() - 6).replace('/', '.'), chargeur);
                        }
                    }
                } catch (java.io.IOException | RuntimeException illisible) {
                    LOGGER.warn("AXION fuite : {} est illisible : {}", racine, illisible.toString());
                }
            }
        }
        LOGGER.info("AXION fuite : {} classe(s) dont les statiques sont des racines", classes.size());
        return classes;
    }

    /** Les classes qui parlent du client ne se chargent pas sur un serveur : Forge le dirait pour chacune, en erreur. */
    private static boolean duClient(String relatif) {
        String minuscules = relatif.toLowerCase(java.util.Locale.ROOT);
        for (String mot : new String[] {"client", "render", "screen", "hud", "gui", "film", "overlay", "shader", "debug"}) {
            if (minuscules.contains(mot)) {
                return true;
            }
        }
        return false;
    }

    private static void charger(List<Class<?>> classes, String nom, ClassLoader chargeur) {
        try {
            Class<?> classe = Class.forName(nom, false, chargeur);
            if (!classes.contains(classe)) {
                classes.add(classe);
            }
        } catch (ClassNotFoundException | RuntimeException | Error absente) {
            // classe du client, ou dont une dépendance manque : pas de racine ici
        }
    }

    private static List<Field> champsStatiques(Class<?> classe) {
        List<Field> champs = new ArrayList<>();
        try {
            for (Field champ : classe.getDeclaredFields()) {
                if (Modifier.isStatic(champ.getModifiers()) && !champ.getType().isPrimitive()) {
                    champs.add(champ);
                }
            }
        } catch (RuntimeException | Error illisible) {
            // classe dont une dépendance manque
        }
        return champs;
    }

    private static Object lireStatique(Field champ) {
        try {
            return UNSAFE.getObject(UNSAFE.staticFieldBase(champ), UNSAFE.staticFieldOffset(champ));
        } catch (RuntimeException illisible) {
            return null;
        }
    }

    private void ajouter(Object objet, Noeud parent, String arete) {
        if (objet == cible || vus.containsKey(objet)) {
            return;
        }
        Noeud noeud = new Noeud(objet, parent, arete);
        vus.put(objet, noeud);
        file.add(noeud);
    }

    private void parcourir() {
        while (!file.isEmpty()) {
            Noeud noeud = file.poll();
            parcourus++;
            Object objet = noeud.objet;
            if (arret(objet)) {
                continue;
            }
            Class<?> classe = objet.getClass();
            if (classe.isArray()) {
                if (!classe.getComponentType().isPrimitive()) {
                    Object[] tableau = (Object[]) objet;
                    for (int rang = 0; rang < tableau.length; rang++) {
                        visiter(noeud, tableau[rang], "[]");
                    }
                }
                continue;
            }
            for (Lecture lecture : champs(classe)) {
                if (objet instanceof Reference<?> && lecture.nom().equals("referent")) {
                    continue;
                }
                visiter(noeud, lecture.lire(objet), lecture.nom());
            }
        }
    }

    private void visiter(Noeud parent, Object enfant, String arete) {
        if (enfant == null) {
            return;
        }
        if (enfant == cible) {
            noter(parent, arete, "LE MONDE");
            return;
        }
        if (enfant instanceof Entity entite && entite.level() == cible) {
            noter(parent, arete, "une entité du monde (" + enfant.getClass().getSimpleName() + ")");
            return;
        }
        ajouter(enfant, parent, arete);
    }

    private void noter(Noeud parent, String arete, String ce) {
        StringBuilder chemin = new StringBuilder();
        List<String> etapes = new ArrayList<>();
        for (Noeud n = parent; n != null; n = n.parent) {
            etapes.add(0, n.arete + " : " + n.objet.getClass().getSimpleName());
        }
        for (String etape : etapes) {
            chemin.append(etape).append(" → ");
        }
        chemin.append(arete).append(" ⇒ ").append(ce);
        touches.computeIfAbsent(chemin.toString(), cle -> new int[1])[0]++;
    }

    /** Ce qu'on ne parcourt pas : ce qui retient le monde de plein droit, et ce qui n'a rien à dire d'un monde. */
    private boolean arret(Object objet) {
        return objet instanceof Class<?> || objet instanceof ClassLoader || objet instanceof Module
                || objet instanceof Registry<?> || objet instanceof RegistryAccess;
    }

    private static Lecture[] champs(Class<?> classe) {
        return CHAMPS.computeIfAbsent(classe, cle -> {
            List<Lecture> lectures = new ArrayList<>();
            for (Class<?> c = cle; c != null && c != Object.class; c = c.getSuperclass()) {
                Field[] declares;
                try {
                    declares = c.getDeclaredFields();
                } catch (RuntimeException | Error illisible) {
                    continue;
                }
                for (Field champ : declares) {
                    if (Modifier.isStatic(champ.getModifiers()) || champ.getType().isPrimitive()) {
                        continue;
                    }
                    long decalage = -1;
                    try {
                        decalage = UNSAFE.objectFieldOffset(champ);
                    } catch (UnsupportedOperationException cachee) {
                        try {
                            champ.setAccessible(true);
                        } catch (RuntimeException ferme) {
                            continue;
                        }
                    }
                    lectures.add(new Lecture(champ.getName(), champ, decalage));
                }
            }
            return lectures.toArray(new Lecture[0]);
        });
    }

    private static Unsafe unsafe() {
        try {
            Field champ = Unsafe.class.getDeclaredField("theUnsafe");
            champ.setAccessible(true);
            return (Unsafe) champ.get(null);
        } catch (ReflectiveOperationException absent) {
            throw new IllegalStateException("sun.misc.Unsafe indisponible", absent);
        }
    }
}

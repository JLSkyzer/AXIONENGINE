package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.io.IOException;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Path;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * Le critère de T-415 sur des positions relevées aux essais à deux processus du 2026-12-11. Le critère vit au contenu de
 * développement, avec l'essai qui l'applique ; ses classes se chargent d'ici par leur dossier.
 */
class ReponsePrediteTest {

    private static boolean aRepondu(double[] appui, double[] pose) throws IOException, ReflectiveOperationException {
        Path classes = Path.of(System.getProperty("axion.devcontent.classes.dir"));
        try (URLClassLoader chargeur = new URLClassLoader(new URL[] {classes.toUri().toURL()})) {
            Method methode = Class.forName("dev.axion.forge.ReponsePredite", true, chargeur)
                    .getMethod("aRepondu", double[].class, double[].class);
            return (boolean) methode.invoke(null, appui, pose);
        }
    }

    private static boolean aPousse(double[] appui, double[] pose, double[] axe, float niveau)
            throws IOException, ReflectiveOperationException {
        Path classes = Path.of(System.getProperty("axion.devcontent.classes.dir"));
        try (URLClassLoader chargeur = new URLClassLoader(new URL[] {classes.toUri().toURL()})) {
            Method methode = Class.forName("dev.axion.forge.ReponsePredite", true, chargeur)
                    .getMethod("aPousse", double[].class, double[].class, double[].class, float.class);
            return (boolean) methode.invoke(null, appui, pose, axe, niveau);
        }
    }

    private static boolean aAvance(double[] appui, double[] pose, float[] rotation)
            throws IOException, ReflectiveOperationException {
        Path classes = Path.of(System.getProperty("axion.devcontent.classes.dir"));
        try (URLClassLoader chargeur = new URLClassLoader(new URL[] {classes.toUri().toURL()})) {
            Method methode = Class.forName("dev.axion.forge.ReponsePredite", true, chargeur)
                    .getMethod("aAvance", double[].class, double[].class, float[].class);
            return (boolean) methode.invoke(null, appui, pose, rotation);
        }
    }

    @Test
    @DisplayName("T-415 : un véhicule sans roue répond s'il avance le long de sa poussée, son propulseur prédit allumé")
    void lEnginSansRoueSeJugeSurSaPoussee() throws Exception {
        double[] droit = {0, 0, -1};
        // La luge sur la glace, relevée le 2026-12-13 : 0,09 à 0,11 mm vers -Z au tick suivant, propulseur à 0,118.
        assertEquals(true, aPousse(a(8.5, 201.0, 164.0), a(8.5, 201.0, 163.99991), droit, 0.118f));
        // Sans commande prédite, le même déplacement n'est pas une réponse.
        assertEquals(false, aPousse(a(8.5, 201.0, 164.0), a(8.5, 201.0, 163.99991), droit, 0f));
        // De côté ou à reculons, ce n'est pas la poussée.
        assertEquals(false, aPousse(a(8.5, 201.0, 164.0), a(8.50011, 201.0, 164.0), droit, 0.118f));
        assertEquals(false, aPousse(a(8.5, 201.0, 164.0), a(8.5, 201.0, 164.00011), droit, 0.118f));
        // Tourné d'un quart de tour autour de la verticale, son avant est vers -X.
        assertEquals(true, aPousse(a(8.5, 201.0, 164.0), a(8.49991, 201.0, 164.0), new double[] {-1, 0, 0}, 0.118f));
        // Le bruit au repos n'en est pas une.
        assertEquals(false, aPousse(a(8.5, 201.0, 164.0), a(8.5, 201.0, 163.99998), droit, 0.118f));
    }

    @Test
    @DisplayName("T-415 : un engin sur rails répond s'il avance vers son avant, d'autant qu'un véhicule à roues")
    void lEnginSurRailsSeJugeALAvant() throws Exception {
        float[] droit = {0f, 0f, 0f, 1f};
        // La locomotive, relevée le 2026-12-23 : 6,78 mm vers -Z au tick suivant l'appui.
        assertEquals(true, aAvance(a(8.5, 201.0, 164.0), a(8.5, 201.0, 163.99322), droit));
        // À reculons, de côté, ou moins que le seuil : pas une réponse.
        assertEquals(false, aAvance(a(8.5, 201.0, 164.0), a(8.5, 201.0, 164.00678), droit));
        assertEquals(false, aAvance(a(8.5, 201.0, 164.0), a(8.50678, 201.0, 164.0), droit));
        assertEquals(false, aAvance(a(8.5, 201.0, 164.0), a(8.5, 201.0, 163.9999), droit));
    }

    private static Object appeler(String nom, Class<?>[] types, Object... valeurs)
            throws IOException, ReflectiveOperationException {
        Path classes = Path.of(System.getProperty("axion.devcontent.classes.dir"));
        try (URLClassLoader chargeur = new URLClassLoader(new URL[] {classes.toUri().toURL()})) {
            return Class.forName("dev.axion.forge.ReponsePredite", true, chargeur).getMethod(nom, types)
                    .invoke(null, valeurs);
        }
    }

    private static int pasDegage(double[] appui, java.util.List<double[]> pas, double[] axe) throws Exception {
        return (int) appeler("pasDegage", new Class<?>[] {double[].class, java.util.List.class, double[].class}, appui,
                pas, axe);
    }

    private static boolean aReponduRetenu(float niveau, boolean serveurRetenu, int predit, int serveur, int avance)
            throws Exception {
        return (boolean) appeler("aReponduRetenu",
                new Class<?>[] {float.class, boolean.class, int.class, int.class, int.class}, niveau, serveurRetenu,
                predit, serveur, avance);
    }

    @Test
    @DisplayName("T-415 : un hélicoptère posé se juge le long de son rotor, au pas où il se dégage, comme au serveur")
    void lEnginRetenuAuSolSeJugeAuPasDuServeur() throws Exception {
        double[] haut = {0, 1, 0};
        // Relevé le 2026-12-24 : le couple de queue le fait glisser de 0,2 mm au sol, ce n'est pas la poussée du rotor.
        assertEquals(false, aPousse(a(8.5, 201.0, 164.0), a(8.50019, 201.0, 163.99988), haut, 0.31f));
        java.util.List<double[]> predit = java.util.List.of(new double[] {0, 8.5, 201.0, 164.0},
                new double[] {11, 8.5, 201.0015, 164.0}, new double[] {13, 8.5, 201.0055, 164.0},
                new double[] {14, 8.5, 201.0107, 164.0});
        assertEquals(13, pasDegage(a(8.5, 201.0, 164.0), predit, haut));
        assertEquals(-1, pasDegage(a(8.5, 201.0, 164.0), predit.subList(0, 2), haut), "soulagé, pas dégagé");
        assertEquals(-1, pasDegage(a(8.5, 201.0, 164.0), java.util.List.of(new double[] {-1, 8.5, 202.0, 164.0}), haut),
                "avant l'appui, rien ne compte");

        assertEquals(true, aReponduRetenu(0.071f, true, 13, 13, 5));
        assertEquals(true, aReponduRetenu(0.071f, true, 14, 13, 4));
        assertEquals(false, aReponduRetenu(0f, true, 13, 13, 5), "rotor pas encore prédit au tick qui suit");
        assertEquals(false, aReponduRetenu(0.071f, true, 17, 13, 1), "une entrée prédite en retard de quatre pas");
        assertEquals(false, aReponduRetenu(0.071f, true, 13, 13, 0), "le serveur l'a dit avant la prédiction");
        assertEquals(false, aReponduRetenu(0.071f, false, 13, 13, 5), "le serveur, lui, a bougé au premier pas");
        assertEquals(false, aReponduRetenu(0.071f, true, -1, 13, 5));
        assertEquals(false, aReponduRetenu(0.071f, true, 13, -1, 5));
    }

    private static double[] a(double x, double y, double z) {
        return new double[] {x, y, z};
    }

    @Test
    @DisplayName("T-415 : un véhicule qui avance de 0,5 à 0,6 mm au tick suivant a répondu, endormi ou éveillé")
    void laConduiteDUnTickEstUneReponse() throws Exception {
        // Le buggy seul, endormi à l'appui : il se soulève de 1,9 mm et avance de 0,6.
        assertEquals(true, aRepondu(a(8.5, 201.0052, 164.0), a(8.5, 201.0071, 163.9994)));
        // Un passager dessus : éveillé, aucun rebond.
        assertEquals(true, aRepondu(a(8.499, 200.9904, 163.9999), a(8.499, 200.9904, 163.9993)));
        // Le véhicule à couplage : éveillé par son moteur.
        assertEquals(true, aRepondu(a(8.5, 201.0047, 163.9999), a(8.5, 201.0047, 163.9994)));
    }

    @Test
    @DisplayName("T-415 : le rebond de réveil sans conduite n'est pas une réponse")
    void leReveilSeulNEstPasUneReponse() throws Exception {
        assertEquals(false, aRepondu(a(8.5, 201.0052, 164.0), a(8.5, 201.0071, 164.0)));
    }

    @Test
    @DisplayName("T-415 : le bruit d'un véhicule au repos, 0,1 mm, n'est pas une réponse ; 0,3 mm en est une")
    void leSeuilEstAuDessusDuBruit() throws Exception {
        assertEquals(false, aRepondu(a(8.5, 200.9904, 163.9999), a(8.5, 200.9904, 163.9998)));
        assertEquals(false, aRepondu(a(8.5, 201.0, 164.0), a(8.5001, 201.0, 164.0001)));
        assertEquals(true, aRepondu(a(8.5, 201.0, 164.0), a(8.5, 201.0, 163.9997)));
        assertEquals(true, aRepondu(a(8.5, 201.0, 164.0), a(8.5003, 201.0, 164.0)));
    }
}

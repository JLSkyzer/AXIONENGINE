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

    private static boolean aPousse(double[] appui, double[] pose, float[] rotation, float niveau)
            throws IOException, ReflectiveOperationException {
        Path classes = Path.of(System.getProperty("axion.devcontent.classes.dir"));
        try (URLClassLoader chargeur = new URLClassLoader(new URL[] {classes.toUri().toURL()})) {
            Method methode = Class.forName("dev.axion.forge.ReponsePredite", true, chargeur)
                    .getMethod("aPousse", double[].class, double[].class, float[].class, float.class);
            return (boolean) methode.invoke(null, appui, pose, rotation, niveau);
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
        float[] droit = {0f, 0f, 0f, 1f};
        // La luge sur la glace, relevée le 2026-12-13 : 0,09 à 0,11 mm vers -Z au tick suivant, propulseur à 0,118.
        assertEquals(true, aPousse(a(8.5, 201.0, 164.0), a(8.5, 201.0, 163.99991), droit, 0.118f));
        // Sans commande prédite, le même déplacement n'est pas une réponse.
        assertEquals(false, aPousse(a(8.5, 201.0, 164.0), a(8.5, 201.0, 163.99991), droit, 0f));
        // De côté ou à reculons, ce n'est pas la poussée.
        assertEquals(false, aPousse(a(8.5, 201.0, 164.0), a(8.50011, 201.0, 164.0), droit, 0.118f));
        assertEquals(false, aPousse(a(8.5, 201.0, 164.0), a(8.5, 201.0, 164.00011), droit, 0.118f));
        // Tourné d'un quart de tour autour de la verticale, son avant est vers -X.
        float demi = (float) Math.sqrt(0.5);
        assertEquals(true, aPousse(a(8.5, 201.0, 164.0), a(8.49991, 201.0, 164.0), new float[] {0f, demi, 0f, demi},
                0.118f));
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

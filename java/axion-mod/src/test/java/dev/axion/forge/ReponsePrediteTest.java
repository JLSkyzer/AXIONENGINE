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

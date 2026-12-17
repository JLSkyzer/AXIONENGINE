package dev.axion.physics;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.Arrays;
import org.junit.jupiter.api.Test;

/** Ce que le monde prédit envoie à un corps de l'ensemble, pas après pas (ADR-167 D6, ADR-204 D4). */
class SentParametersTest {

    private static float[] masse(float kg) {
        float[] fields = new float[SimCommandStream.PARAMETER_FIELDS.size()];
        Arrays.fill(fields, Float.NaN);
        fields[0] = kg;
        return fields;
    }

    private static SimCommandStream pas(SentParameters sent, float kg, boolean tuned) {
        SimCommandStream out = new SimCommandStream();
        sent.send(out, 41, PredictedWorld.GENERATION, masse(kg), new float[0], tuned);
        return out;
    }

    @Test
    void aSaBaseUnCorpsNeRecoitRienPuisSeulementCeQuiChange() {
        SentParameters sent = new SentParameters();
        assertEquals(0, pas(sent, 200f, false).count(), "à sa base à sa naissance : rien, comme au serveur");
        SimCommandStream charge = pas(sent, 280f, true);
        assertArrayEquals(
                new SimCommandStream().setParameters(41, PredictedWorld.GENERATION, masse(280f), new float[0])
                        .toBytes(),
                charge.toBytes(), "chargée : sa masse effective, à son rang");
        assertEquals(0, pas(sent, 280f, true).count(), "rien de neuf");
        assertEquals(1, pas(sent, 200f, false).count(), "le retour à la base part aussi");
        assertEquals(0, pas(sent, 200f, false).count(), "une fois");
    }

    @Test
    void unChampSansBaseNeChangePasDUnPasALAutre() {
        SentParameters sent = new SentParameters();
        assertEquals(1, pas(sent, 280f, true).count());
        assertEquals(0, pas(sent, 280f, true).count(), "les NaN se valent");
    }
}

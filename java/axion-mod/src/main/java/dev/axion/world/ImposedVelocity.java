package dev.axion.world;

/**
 * La vitesse imposée à une assembly pour son prochain pas : celle qu'un mod demande (ADR-211 D10), et celle dont le moteur
 * se sert pour la tenir devant un chunk où le monde ne la suivrait pas (R-649, amendement A391).
 *
 * <p>Le moteur tient après le pas, un mod demande avant le suivant : dans une même case, la dernière écriture gagnerait, et
 * un mod qui redit sa vitesse à chaque tick annulerait l'arrêt. L'engin entrerait dans le chunk absent, y perdrait son corps,
 * ne demanderait plus sa trajectoire et n'en sortirait jamais. L'arrêt l'emporte donc ; ce que le mod a demandé pendant
 * l'attente n'est pas perdu, c'est la course à reprendre. Logique pure, sans Forge. Fil autoritaire seul.
 */
public final class ImposedVelocity {

    private float[] askedLinear;
    private float[] askedAngular;
    private float[] refusedLinear;
    private float[] refusedAngular;
    /** Ce que le moteur impose au prochain pas, linéaire puis angulaire, ou {@code null}. */
    private float[][] engine;
    private boolean stop;

    /**
     * Un mod demande une vitesse ; une demande du même tick remplace la précédente sur ce qu'elle dit.
     *
     * @param linear la vitesse linéaire, en m/s, ou {@code null}
     * @param angular la vitesse angulaire, en rad/s, ou {@code null}
     */
    public void ask(float[] linear, float[] angular) {
        if (linear != null) {
            askedLinear = linear.clone();
        }
        if (angular != null) {
            askedAngular = angular.clone();
        }
    }

    /** Le moteur l'arrête pour le prochain pas, quoi qu'un mod demande d'ici là. */
    public void hold() {
        engine = new float[][] {new float[3], new float[3]};
        stop = true;
    }

    /**
     * Le moteur lui rend sa course au prochain pas. Un mod qui demande d'ici là une autre course l'emporte ; un arrêt non :
     * c'est ce que lit et redit un mod qui part de la vitesse d'un engin tenu.
     *
     * @param linear la vitesse linéaire, en m/s
     * @param angular la vitesse angulaire, en rad/s
     */
    public void giveBack(float[] linear, float[] angular) {
        engine = new float[][] {linear.clone(), angular.clone()};
        stop = false;
    }

    /** {@return ce qui s'impose au prochain pas, linéaire puis angulaire, et l'oublie ; {@code null} sans rien} */
    public float[][] take() {
        float[][] asked = askedLinear == null && askedAngular == null ? null : new float[][] {askedLinear, askedAngular};
        float[][] own = engine;
        askedLinear = null;
        askedAngular = null;
        engine = null;
        if (own == null) {
            return asked;
        }
        if (asked == null) {
            return own;
        }
        if (stop) {
            refusedLinear = asked[0] != null ? asked[0] : refusedLinear;
            refusedAngular = asked[1] != null ? asked[1] : refusedAngular;
            return own;
        }
        return new float[][] {linear(own[0], asked[0]), angular(own[1], asked[1])};
    }

    /** {@return ce qu'un mod a demandé pendant l'arrêt et n'a pas eu, linéaire puis angulaire, et l'oublie ; {@code null} sans} */
    public float[][] takeRefused() {
        if (refusedLinear == null && refusedAngular == null) {
            return null;
        }
        float[][] taken = {refusedLinear, refusedAngular};
        refusedLinear = null;
        refusedAngular = null;
        return taken;
    }

    /** Oublie ce que le moteur imposait : le corps est parti ; ce qu'un mod demande attend le suivant. */
    public void forgetEngine() {
        engine = null;
        refusedLinear = null;
        refusedAngular = null;
    }

    /**
     * {@return la course linéaire à reprendre} La garde du terrain ne regarde que le cap horizontal : une demande qui avance à
     * l'horizontale, d'au moins {@link TerrainGuard#MIN_SPEED}, est reprise telle quelle ; sinon l'horizontale d'avant reste, un
     * engin tenu étant déjà à l'arrêt, et la composante verticale demandée, si elle est finie et non nulle, s'y ajoute : une
     * vitesse purement verticale n'a pas de cap vers un chunk absent, rien ne justifie de la perdre. Sans rien de tout cela,
     * {@code kept} lui-même est rendu (le même tableau : l'appelant s'en sert pour savoir si la demande a compté).
     *
     * @param kept celle d'avant, en m/s
     * @param asked celle que le mod demande, ou {@code null}
     */
    public static float[] linear(float[] kept, float[] asked) {
        if (asked == null) {
            return kept;
        }
        boolean vertical = Float.isFinite(asked[1]);
        if (advances(asked)) {
            return vertical ? asked : new float[] {asked[0], kept[1], asked[2]};
        }
        return vertical && asked[1] != 0f ? new float[] {kept[0], asked[1], kept[2]} : kept;
    }

    /**
     * {@return vrai si la demande avance à l'horizontale} Elle atteint {@link TerrainGuard#MIN_SPEED} ; une composante
     * horizontale qui n'est pas un nombre fini ne compte pas. C'est la seule règle que la garde du terrain oppose à un mod.
     *
     * @param asked la vitesse que le mod demande, en m/s, ou {@code null}
     */
    public static boolean advances(float[] asked) {
        return asked != null && Float.isFinite(asked[0]) && Float.isFinite(asked[2])
                && Math.hypot(asked[0], asked[2]) >= TerrainGuard.MIN_SPEED;
    }

    /**
     * {@return la rotation à reprendre} Celle que le mod demande si elle tourne, sinon celle d'avant.
     *
     * @param kept celle d'avant, en rad/s
     * @param asked celle que le mod demande, ou {@code null}
     */
    public static float[] angular(float[] kept, float[] asked) {
        return asked != null && (asked[0] != 0f || asked[1] != 0f || asked[2] != 0f) ? asked : kept;
    }
}

package dev.axion.render;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;

/**
 * Le tracé d'une chenille (ADR-217 D6.2) : la courbe que suit une bande tendue autour de cercles — barbotin, galets,
 * tendeur, rouleaux de retour —, faite des tangentes extérieures entre cercles voisins et des arcs qui les relient.
 * Logique pure, sans GL ni Minecraft.
 *
 * <p>Le plan est celui du profil de la chenille : {@code f} vers l'avant du véhicule, {@code y} vers le haut. La bande
 * tourne dans le sens horaire de ce plan : son brin du haut avance, celui du bas recule quand le véhicule roule vers
 * l'avant. Tous les cercles sont <b>à l'intérieur</b> de la boucle, la bande les enveloppe. Un cercle que la bande ne
 * touche pas — un galet remonté au-dessus de la droite que forment ses voisins, un rouleau de retour sous la bande —
 * est écarté : le tracé est la bande tendue, jamais elle ne plie vers l'intérieur.
 *
 * <p>Une position du tracé est donnée par son abscisse curviligne {@code s}, dans {@code [0 ; longueur[} ; son
 * orientation est l'angle {@code θ} de la tangente dans le plan, tel que la tangente soit {@code (cos θ, sin θ)} ; une
 * rotation de {@code θ} autour de l'axe X du repère du corps (avant {@code -Z}, haut {@code +Y}) pose un maillon dont
 * {@code -Z} suit la bande et dont {@code +Y} regarde vers l'extérieur de la boucle.
 */
public final class TrackPath {

    /** Un cercle du profil : son centre ({@code f}, {@code y}) et son rayon, en blocs. */
    public record Circle(double f, double y, double radius) {}

    /** Un point du tracé : sa position dans le plan et l'angle de sa tangente. */
    public record Point(double f, double y, double angle) {}

    /** Un tronçon : une droite d'un cercle au suivant, puis l'arc du cercle d'arrivée. */
    private record Leg(double startF, double startY, double angle, double length, Circle around, double arcStart,
            double arc) {}

    private final List<Leg> legs;
    private final List<Circle> wrapped;
    private final double length;

    private TrackPath(List<Leg> legs, List<Circle> wrapped, double length) {
        this.legs = legs;
        this.wrapped = wrapped;
        this.length = length;
    }

    /**
     * Tend une bande autour de cercles.
     *
     * @param circles les cercles, dans un ordre quelconque : ils sont rangés dans le sens horaire autour de leur centre
     *     moyen
     * @return le tracé, ou {@code null} si moins de deux cercles se détachent l'un de l'autre
     */
    public static TrackPath wrap(List<Circle> circles) {
        if (circles.size() < 2) {
            return null;
        }
        double cf = 0;
        double cy = 0;
        for (Circle circle : circles) {
            cf += circle.f();
            cy += circle.y();
        }
        double centerF = cf / circles.size();
        double centerY = cy / circles.size();
        List<Circle> loop = new ArrayList<>(circles);
        // Horaire dans le plan (f vers la droite, y vers le haut) : l'angle autour du centre décroît.
        loop.sort(Comparator.comparingDouble((Circle c) -> -Math.atan2(c.y() - centerY, c.f() - centerF)));
        while (loop.size() >= 2) {
            int count = loop.size();
            int worst = -1;
            for (int i = 0; i < count && worst < 0; i++) {
                Circle here = loop.get(i);
                Circle after = loop.get((i + 1) % count);
                if (contained(here, after)) {
                    worst = here.radius() < after.radius() ? i : (i + 1) % count;
                }
            }
            if (worst < 0 && count > 2) {
                // Le cercle le plus enfoui sous la droite que tendent ses deux voisins est celui que la bande ne touche pas.
                double deepest = 1e-9;
                for (int i = 0; i < count; i++) {
                    double buried = -burial(loop.get(Math.floorMod(i - 1, count)), loop.get(i),
                            loop.get((i + 1) % count));
                    if (buried > deepest) {
                        deepest = buried;
                        worst = i;
                    }
                }
            }
            if (worst < 0) {
                return loop.size() < 2 ? null : build(loop);
            }
            loop.remove(worst);
        }
        return null;
    }

    private static boolean contained(Circle a, Circle b) {
        double distance = Math.hypot(b.f() - a.f(), b.y() - a.y());
        return distance <= Math.abs(a.radius() - b.radius()) + 1e-9;
    }

    /**
     * L'angle de la normale, vers l'extérieur de la boucle, de la droite tangente à {@code a} et {@code b} que la bande
     * suit de l'un à l'autre : la même aux deux points de contact.
     */
    private static double normalAngle(Circle a, Circle b) {
        double df = b.f() - a.f();
        double dy = b.y() - a.y();
        double distance = Math.hypot(df, dy);
        double c = Math.max(-1.0, Math.min(1.0, (a.radius() - b.radius()) / distance));
        return Math.atan2(dy, df) + Math.acos(c);
    }

    /** {@return l'angle de {@code from - to} ramené dans {@code [0 ; 2π[}} */
    private static double positive(double angle) {
        double wrapped = angle % (2 * Math.PI);
        return wrapped < 0 ? wrapped + 2 * Math.PI : wrapped;
    }

    /**
     * De combien {@code here} dépasse, vers l'extérieur, la droite que la bande tend de {@code before} à {@code after} :
     * négatif ou nul si le cercle est sous cette droite, que la bande ne touche donc pas.
     */
    private static double burial(Circle before, Circle here, Circle after) {
        double normal = normalAngle(before, after);
        double nf = Math.cos(normal);
        double ny = Math.sin(normal);
        double pf = before.f() + before.radius() * nf;
        double py = before.y() + before.radius() * ny;
        return nf * (here.f() - pf) + ny * (here.y() - py) + here.radius();
    }

    /** L'arc du cercle {@code i} de la boucle : ce que la bande en enveloppe, nul quand la boucle l'effleure. */
    private static double arcAt(List<Circle> loop, int i) {
        int count = loop.size();
        double arrival = normalAngle(loop.get(Math.floorMod(i - 1, count)), loop.get(i));
        double departure = normalAngle(loop.get(i), loop.get((i + 1) % count));
        double arc = positive(arrival - departure);
        return arc > 1.9 * Math.PI ? 0.0 : arc;
    }

    private static TrackPath build(List<Circle> loop) {
        int count = loop.size();
        List<Leg> legs = new ArrayList<>(count);
        double total = 0;
        for (int i = 0; i < count; i++) {
            Circle from = loop.get(i);
            Circle to = loop.get((i + 1) % count);
            double normal = normalAngle(from, to);
            double startF = from.f() + from.radius() * Math.cos(normal);
            double startY = from.y() + from.radius() * Math.sin(normal);
            double endF = to.f() + to.radius() * Math.cos(normal);
            double endY = to.y() + to.radius() * Math.sin(normal);
            double straight = Math.hypot(endF - startF, endY - startY);
            double nextNormal = normalAngle(to, loop.get((i + 2) % count));
            double arc = count == 2 ? positive(normal - nextNormal) : Math.max(0.0, arcAt(loop, (i + 1) % count));
            legs.add(new Leg(startF, startY, normal - Math.PI / 2, straight, to, normal, arc));
            total += straight + to.radius() * arc;
        }
        return new TrackPath(legs, loop, total);
    }

    /** {@return la longueur de la bande tendue, en blocs} */
    public double length() {
        return length;
    }

    /** {@return les cercles que la bande enveloppe, dans le sens horaire} */
    public List<Circle> wrapped() {
        return wrapped;
    }

    /**
     * {@return le point de la bande à l'abscisse donnée}
     *
     * @param distance l'abscisse curviligne ; ramenée dans {@code [0 ; longueur[}
     */
    public Point at(double distance) {
        double s = distance % length;
        if (s < 0) {
            s += length;
        }
        for (Leg leg : legs) {
            if (s <= leg.length()) {
                return new Point(leg.startF() + Math.cos(leg.angle()) * s, leg.startY() + Math.sin(leg.angle()) * s,
                        leg.angle());
            }
            s -= leg.length();
            double arcLength = leg.around().radius() * leg.arc();
            if (s <= arcLength) {
                // Horaire : la normale tourne dans le sens négatif.
                double normal = leg.arcStart() - s / leg.around().radius();
                return new Point(leg.around().f() + leg.around().radius() * Math.cos(normal),
                        leg.around().y() + leg.around().radius() * Math.sin(normal), normal - Math.PI / 2);
            }
            s -= arcLength;
        }
        Leg last = legs.get(legs.size() - 1);
        return new Point(last.startF(), last.startY(), last.angle());
    }

    /**
     * Recule un cercle le long d'une direction jusqu'à ce que la bande retrouve sa longueur : le tendeur (ADR-217 D6.2).
     *
     * @param circles les cercles, dont celui du tendeur au rang {@code index}
     * @param index le rang du tendeur
     * @param directionF la direction de sa course, composante vers l'avant
     * @param directionY la direction de sa course, composante vers le haut
     * @param travel la course permise de part et d'autre de sa position de repos, en blocs
     * @param target la longueur à garder
     * @return le recul, dans {@code [-travel ; travel]} ; celui qui s'approche le plus de {@code target} si la course ne
     *     suffit pas ; 0 si le tracé ne se tend pas
     */
    public static double tension(List<Circle> circles, int index, double directionF, double directionY, double travel,
            double target) {
        double norm = Math.hypot(directionF, directionY);
        if (norm < 1e-12 || travel <= 0) {
            return 0.0;
        }
        double uf = directionF / norm;
        double uy = directionY / norm;
        double low = -travel;
        double high = travel;
        double atLow = lengthWith(circles, index, uf * low, uy * low);
        double atHigh = lengthWith(circles, index, uf * high, uy * high);
        if (Double.isNaN(atLow) || Double.isNaN(atHigh)) {
            return 0.0;
        }
        if (atHigh <= atLow) {
            return 0.0;
        }
        if (target <= atLow) {
            return low;
        }
        if (target >= atHigh) {
            return high;
        }
        for (int step = 0; step < 40; step++) {
            double mid = 0.5 * (low + high);
            double at = lengthWith(circles, index, uf * mid, uy * mid);
            if (at < target) {
                low = mid;
            } else {
                high = mid;
            }
        }
        return 0.5 * (low + high);
    }

    private static double lengthWith(List<Circle> circles, int index, double df, double dy) {
        List<Circle> moved = new ArrayList<>(circles);
        Circle idler = circles.get(index);
        moved.set(index, new Circle(idler.f() + df, idler.y() + dy, idler.radius()));
        TrackPath path = wrap(moved);
        return path == null ? Double.NaN : path.length();
    }
}

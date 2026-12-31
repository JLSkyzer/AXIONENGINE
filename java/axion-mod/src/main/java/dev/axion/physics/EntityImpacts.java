package dev.axion.physics;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Predicate;
import java.util.function.ToDoubleFunction;

/**
 * Ce qu'une assembly fait aux entités vanilla qu'elle heurte (R-614, ADR-123 §7), calculé
 * depuis les {@code CONTACT_IMPULSE} qui désignent une entité
 * ({@link PhysicsEventCodes.Data#CONTACT_OTHER_ENTITY}).
 *
 * <ul>
 *   <li><b>Poussée</b>, pour une entité non joueuse. {@code J} est l'impulsion normale du contact et {@code n} sa
 *       normale, de l'assembly vers l'entité (ADR-123 §6).
 *   <li><b>Proxy de masse finie</b> (un être vivant, ADR-210) : {@code Δv = Σ J·n / m}, {@code m} la masse du proxy
 *       ({@link #proxyMassOf}) ; {@code J} est l'impulsion que les deux corps ont échangée.
 *   <li><b>Proxy mur</b> (bateau, wagonnet) : {@code Δv = Σ J·n / (m + m_eff)}, {@code m} le volume de son AABB
 *       à 1 000 kg/m³, borné à [1, 10 000] kg, et {@code m_eff} la masse effective de
 *       l'assembly au contact (R-615). Le proxy est cinématique, de masse infinie (§10.2) :
 *       {@code J} est l'impulsion qui arrête l'assembly comme contre un mur. Partagée entre deux
 *       masses finies, elle rend à l'entité {@code J / (m + m_eff)} ; {@code J / m}
 *       surestimerait cette vitesse d'un facteur {@code (m + m_eff) / m} — neuf pour une poule
 *       heurtée par une voiture d'une tonne. Les deux se rejoignent quand l'entité est bien plus
 *       lourde que l'assembly.
 *   <li><b>Dégâts</b>, pour une entité vivante : la courbe de chute vanilla, sur la hauteur
 *       équivalente à la vitesse d'approche {@code v} — {@code h = v² / (2 × 9,81)}, dégâts
 *       {@code max(0, h − 3)}. Un choc à 10 m/s pèse une chute de 5 blocs.
 * </ul>
 *
 * <p>Un {@code CONTACT_IMPULSE} part à chaque sous-pas d'un contact au-dessus du seuil
 * (R-1012) : les impulsions d'une même entité s'additionnent sur le tick, et la vitesse
 * d'approche retenue est la plus forte — l'impact, pas le contact qui le prolonge. Un événement
 * aux grandeurs non finies est ignoré : une donnée venue du natif reste une donnée externe.
 *
 * <p>Agnostique de Forge : la couche Forge résout les entités, lit leur AABB et applique.
 */
public final class EntityImpacts {

    /**
     * Masse volumique prêtée au recul d'une entité qui reste un mur, en kg/m³ : celle de l'eau. Un être vivant pèse
     * {@code physics.entity_density} ({@link #proxyMassOf}).
     */
    public static final double DENSITY = 1000.0;

    /** Masse prêtée minimale, en kg. */
    public static final double MIN_MASS = 1.0;

    /** Masse prêtée maximale, en kg. */
    public static final double MAX_MASS = 10_000.0;

    /** Masse la plus grande d'un proxy d'entité, en kg : celle de {@code physics.player_proxy_mass}. */
    public static final double MAX_PROXY_MASS = 6_000.0;

    /** Gravité de la hauteur de chute équivalente, en m/s² (ADR-123 §7). */
    public static final double GRAVITY = 9.81;

    /** Hauteur de chute sans dégâts, en blocs : celle de vanilla. */
    public static final double SAFE_FALL = 3.0;

    private EntityImpacts() {
        throw new AssertionError("classe utilitaire, non instanciable");
    }

    /**
     * {@return vrai pour l'impulsion d'un contact entre une assembly et le proxy d'une entité
     * vanilla : genre {@code CONTACT_IMPULSE}, bit {@code CONTACT_OTHER_ENTITY}, et l'autre
     * corps sans génération d'assembly (ADR-123 §6)}
     *
     * @param event événement collecté
     */
    public static boolean concernsEntity(PhysicsEvent event) {
        return event.kind() == PhysicsEventCodes.Kind.CONTACT_IMPULSE
                && (event.data() & PhysicsEventCodes.Data.CONTACT_OTHER_ENTITY) != 0
                && event.assemblyBGeneration() == 0;
    }

    /**
     * {@return la masse prêtée à une entité, en kg : le volume de son AABB à
     * {@value #DENSITY} kg/m³, borné à [{@value #MIN_MASS}, {@value #MAX_MASS}]}
     *
     * @param volume volume de l'AABB, en m³ (un volume nul, négatif ou non fini donne la borne
     *     basse)
     */
    public static double massOf(double volume) {
        if (!(volume > 0.0)) {
            return MIN_MASS;
        }
        return Math.min(MAX_MASS, Math.max(MIN_MASS, volume * DENSITY));
    }

    /**
     * {@return la masse du proxy d'un être vivant, en kg : le volume de son AABB à {@code density}, borné à
     * [{@value #MIN_MASS}, {@value #MAX_PROXY_MASS}] ; {@code 0}, un mur, quand la densité est nulle} (ADR-210 D2)
     *
     * @param volume volume de l'AABB, en m³ (un volume nul, négatif ou non fini donne la borne basse)
     * @param density {@code physics.entity_density}, en kg/m³
     */
    public static double proxyMassOf(double volume, double density) {
        if (!(density > 0.0)) {
            return 0.0;
        }
        if (!(volume > 0.0)) {
            return MIN_MASS;
        }
        return Math.min(MAX_PROXY_MASS, Math.max(MIN_MASS, volume * density));
    }

    /**
     * {@return les dégâts d'un choc, selon la courbe de chute vanilla : {@code max(0, h − 3)}
     * pour la hauteur {@code h = v² / (2 × 9,81)}}
     *
     * @param approachSpeed vitesse d'approche, en m/s (négative ou non finie : aucun dégât)
     */
    public static double fallDamage(double approachSpeed) {
        if (!(approachSpeed > 0.0) || Double.isInfinite(approachSpeed)) {
            return 0.0;
        }
        double height = approachSpeed * approachSpeed / (2.0 * GRAVITY);
        return Math.max(0.0, height - SAFE_FALL);
    }

    /**
     * Regroupe par entité les contacts d'un tick qui en désignent une.
     *
     * @param events événements du tick, dans l'ordre du natif
     * @return un impact par entité touchée, dans l'ordre de leur premier contact (R-1020)
     */
    public static List<Impact> gather(List<PhysicsEvent> events) {
        Map<Integer, Impact> impacts = new LinkedHashMap<>();
        for (PhysicsEvent event : events) {
            if (!concernsEntity(event) || !isFinite(event)) {
                continue;
            }
            impacts.computeIfAbsent(event.assemblyBIndex(), entity -> new Impact(entity, new ArrayList<>()))
                    .contacts.add(Contact.of(event));
        }
        return List.copyOf(impacts.values());
    }

    private static boolean isFinite(PhysicsEvent event) {
        float[] normal = event.normal();
        return Float.isFinite(event.impulse())
                && Float.isFinite(event.relativeVelocity())
                && Float.isFinite(event.effectiveMass())
                && Float.isFinite(normal[0])
                && Float.isFinite(normal[1])
                && Float.isFinite(normal[2]);
    }

    /**
     * {@return le rang, dans l'ordre du {@code DEFN}, de la part qui touche une entité ; {@code -1} si le natif n'en connaît
     * pas} (CAP-21)
     *
     * @param event un contact avec une entité ({@link #concernsEntity})
     */
    public static int partOf(PhysicsEvent event) {
        return (event.data() >>> PhysicsEventCodes.Data.CONTACT_PART_SHIFT) - 1;
    }

    /**
     * Un contact d'une assembly avec une entité.
     *
     * @param assemblyIndex index du handle de l'assembly
     * @param assemblyGeneration génération de ce handle
     * @param part rang de la part qui touche, {@code -1} sans part connue ({@link #partOf})
     * @param pushX impulsion normale portée par la normale, en N·s, selon x
     * @param pushY selon y
     * @param pushZ selon z
     * @param effectiveMass masse effective de l'assembly au contact, en kg
     * @param approachSpeed vitesse d'approche, en m/s ; nulle quand les corps s'éloignent
     */
    public record Contact(int assemblyIndex, int assemblyGeneration, int part, double pushX, double pushY, double pushZ,
            double effectiveMass, double approachSpeed) {

        private static Contact of(PhysicsEvent event) {
            double impulse = Math.max(0.0, event.impulse());
            float[] normal = event.normal();
            return new Contact(event.assemblyAIndex(), event.assemblyAGeneration(), partOf(event), impulse * normal[0],
                    impulse * normal[1], impulse * normal[2], Math.max(0.0, event.effectiveMass()),
                    Math.max(0.0, event.relativeVelocity()));
        }
    }

    /** Ce qu'une entité a reçu des assemblies pendant un tick. */
    public static final class Impact {

        private final int entity;
        private final List<Contact> contacts;

        private Impact(int entity, List<Contact> contacts) {
            this.entity = entity;
            this.contacts = contacts;
        }

        /** {@return l'identifiant réseau de l'entité touchée} */
        public int entity() {
            return entity;
        }

        /** {@return les contacts du tick, dans l'ordre du natif} */
        public List<Contact> contacts() {
            return List.copyOf(contacts);
        }

        /** {@return la plus forte vitesse d'approche du tick, en m/s (nulle ou positive)} */
        public double approachSpeed() {
            double fastest = 0.0;
            for (Contact contact : contacts) {
                fastest = Math.max(fastest, contact.approachSpeed());
            }
            return fastest;
        }

        /**
         * {@return ce choc, réduit aux contacts que {@code kept} garde} (CAP-21 : ceux des parts qui poussent)
         *
         * @param kept vrai pour un contact gardé
         */
        public Impact only(Predicate<Contact> kept) {
            return new Impact(entity, contacts.stream().filter(kept).toList());
        }

        /**
         * {@return les dégâts du choc : le contact qui en fait le plus, chacun selon la courbe de chute ({@link #fallDamage})
         * multipliée par le facteur de la part qui touche} (CAP-21) Les contacts d'un tick sont un seul choc : ils ne
         * s'additionnent pas.
         *
         * @param factor le facteur d'un contact, nul s'il ne blesse pas
         */
        public double damage(ToDoubleFunction<Contact> factor) {
            double worst = 0.0;
            for (Contact contact : contacts) {
                worst = Math.max(worst, fallDamage(contact.approachSpeed()) * factor.applyAsDouble(contact));
            }
            return worst;
        }

        /**
         * {@return la variation de vitesse d'une entité dont le proxy a une masse, en m/s : {@code Σ J·n / m}}
         * L'impulsion lue est celle que les deux corps ont échangée (ADR-210 D3).
         *
         * @param mass masse de son proxy, en kg ; ramenée à {@value EntityImpacts#MIN_MASS} au moins
         */
        public double[] exchangedVelocityChange(double mass) {
            double entityMass = Math.max(MIN_MASS, mass);
            double[] change = new double[3];
            for (Contact contact : contacts) {
                change[0] += contact.pushX() / entityMass;
                change[1] += contact.pushY() / entityMass;
                change[2] += contact.pushZ() / entityMass;
            }
            return change;
        }

        /**
         * {@return la variation de vitesse d'une entité dont le proxy est un mur, en m/s : {@code Σ J·n / (m + m_eff)}}
         * L'impulsion lue est celle qui arrêtait l'assembly contre un mur ; elle se partage entre les deux masses.
         *
         * @param mass masse prêtée à l'entité, en kg (voir {@link EntityImpacts#massOf}) ;
         *     ramenée à {@value EntityImpacts#MIN_MASS} au moins
         */
        public double[] velocityChange(double mass) {
            double entityMass = Math.max(MIN_MASS, mass);
            double[] change = new double[3];
            for (Contact contact : contacts) {
                double shared = entityMass + contact.effectiveMass();
                change[0] += contact.pushX() / shared;
                change[1] += contact.pushY() / shared;
                change[2] += contact.pushZ() / shared;
            }
            return change;
        }
    }
}

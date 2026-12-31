// Fichier généré par `cargo run -p axion-codegen --bin gen_definition_builder` depuis
// docs/schema/definition-22.json (ADR-162 D4) : ne pas le modifier à la main. Le test de parité
// parite_builder échoue s'il diverge du schéma.
package dev.axion.api.content;

import dev.axion.api.Experimental;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Le builder d'une definition (ADR-162 D3, D4) : une méthode par champ du schéma 22, dont il est généré.
 *
 * <p>Il produit le même document qu'un fichier JSON : {@link #build()} rend un {@link DefinitionDocument}
 * que {@link ContentRegistrar#register} enregistre, que le même schéma valide au chargement et dont
 * l'empreinte est celle d'un fichier de même contenu. Le builder ne vérifie que les types ; les bornes, les
 * valeurs permises et les noms du modèle se vérifient au chargement, comme pour un fichier.
 *
 * <pre>{@code
 * DefinitionBuilder.vehicle("monmod:models/patrouille.glb")
 *         .physics(p -> p.mass(1900.0))
 *         .wheel("roue_av_g", w -> w.radius(0.53).steering(true))
 *         .build();
 * }</pre>
 *
 * <p>Un objet imbriqué se règle par une lambda ; la rappeler complète le même objet. Un élément de tableau ou de
 * table s'ajoute par une méthode au singulier, dont les premiers arguments sont ses clés et ses champs
 * obligatoires. Un champ dont le nom est un mot réservé de Java prend un {@code _} final.
 */
@Experimental
public final class DefinitionBuilder {

    /** La version du schéma que ce builder écrit dans le champ {@code schema}. */
    public static final int SCHEMA = 22;

    private final Map<String, Object> values = new LinkedHashMap<>();

    private DefinitionBuilder(String kind, String asset) {
        values.put("schema", (long) SCHEMA);
        values.put("asset", Objects.requireNonNull(asset, "asset"));
        values.put("kind", Objects.requireNonNull(kind, "kind"));
    }

    /**
     * {@return une definition de ce genre, sur ce modèle} Le genre est l'une des valeurs de {@code kind}.
     *
     * @param kind genre d'assembly
     * @param asset modèle, {@code <ns>:models/<chemin>.glb}
     */
    public static DefinitionBuilder of(String kind, String asset) {
        return new DefinitionBuilder(kind, asset);
    }

    /**
     * {@return une definition de genre {@code static}, sur ce modèle}
     *
     * @param asset modèle, {@code <ns>:models/<chemin>.glb}
     */
    public static DefinitionBuilder static_(String asset) {
        return new DefinitionBuilder("static", asset);
    }

    /**
     * {@return une definition de genre {@code rigid_object}, sur ce modèle}
     *
     * @param asset modèle, {@code <ns>:models/<chemin>.glb}
     */
    public static DefinitionBuilder rigidObject(String asset) {
        return new DefinitionBuilder("rigid_object", asset);
    }

    /**
     * {@return une definition de genre {@code vehicle}, sur ce modèle}
     *
     * @param asset modèle, {@code <ns>:models/<chemin>.glb}
     */
    public static DefinitionBuilder vehicle(String asset) {
        return new DefinitionBuilder("vehicle", asset);
    }

    /**
     * {@return une definition de genre {@code articulated}, sur ce modèle}
     *
     * @param asset modèle, {@code <ns>:models/<chemin>.glb}
     */
    public static DefinitionBuilder articulated(String asset) {
        return new DefinitionBuilder("articulated", asset);
    }

    /**
     * {@return une definition de genre {@code character}, sur ce modèle}
     *
     * @param asset modèle, {@code <ns>:models/<chemin>.glb}
     */
    public static DefinitionBuilder character(String asset) {
        return new DefinitionBuilder("character", asset);
    }

    /**
     * {@return une definition de genre {@code visual}, sur ce modèle}
     *
     * @param asset modèle, {@code <ns>:models/<chemin>.glb}
     */
    public static DefinitionBuilder visual(String asset) {
        return new DefinitionBuilder("visual", asset);
    }

    /**
     * {@return une definition de genre {@code structure}, sur ce modèle}
     *
     * @param asset modèle, {@code <ns>:models/<chemin>.glb}
     */
    public static DefinitionBuilder structure(String asset) {
        return new DefinitionBuilder("structure", asset);
    }

    /**
     * {@return une definition de genre {@code machine}, sur ce modèle}
     *
     * @param asset modèle, {@code <ns>:models/<chemin>.glb}
     */
    public static DefinitionBuilder machine(String asset) {
        return new DefinitionBuilder("machine", asset);
    }

    /**
     * {@return une definition de genre {@code soft_object}, sur ce modèle}
     *
     * @param asset modèle, {@code <ns>:models/<chemin>.glb}
     */
    public static DefinitionBuilder softObject(String asset) {
        return new DefinitionBuilder("soft_object", asset);
    }

    /** {@return le document, copie figée de ce qui a été réglé} */
    public DefinitionDocument build() {
        return DefinitionDocument.of(values);
    }

    /**
     * {@code aero}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder aero(Consumer<Aero> config) {
        Map<String, Object> nested = object(values, "aero");
        Objects.requireNonNull(config, "config").accept(new Aero(nested));
        return this;
    }

    /**
     * {@code animations}.
     *
     * @param name clé de la table
     * @param config règle l'élément ; rappelée avec les mêmes clés, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder animation(String name, Consumer<Animation> config) {
        Map<String, Object> item = path(values, "animations", name);
        Objects.requireNonNull(config, "config").accept(new Animation(item));
        return this;
    }

    /**
     * {@code animations}.
     *
     * @param name clé de la table
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder animation(String name) {
        return animation(name, item -> { });
    }

    /**
     * {@code bodies} : au plus 64 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder body(String name, Consumer<Body> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        Objects.requireNonNull(config, "config").accept(new Body(item));
        list(values, "bodies").add(item);
        return this;
    }

    /**
     * {@code bodies} : au plus 64 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder body(String name) {
        return body(name, item -> { });
    }

    /**
     * {@code brakes}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder brakes(Consumer<Brakes> config) {
        Map<String, Object> nested = object(values, "brakes");
        Objects.requireNonNull(config, "config").accept(new Brakes(nested));
        return this;
    }

    /**
     * {@code cameras} : au plus 16 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param kind le champ obligatoire {@code kind}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder camera(String name, String kind, Consumer<Camera> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        item.put("kind", Objects.requireNonNull(kind, "kind"));
        Objects.requireNonNull(config, "config").accept(new Camera(item));
        list(values, "cameras").add(item);
        return this;
    }

    /**
     * {@code cameras} : au plus 16 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param kind le champ obligatoire {@code kind}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder camera(String name, String kind) {
        return camera(name, kind, item -> { });
    }

    /**
     * {@code carry}.
     *
     * @param value la valeur
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder carry(boolean value) {
        values.put("carry", value);
        return this;
    }

    /**
     * {@code category}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder category(Consumer<Category> config) {
        Map<String, Object> nested = object(values, "category");
        Objects.requireNonNull(config, "config").accept(new Category(nested));
        return this;
    }

    /**
     * {@code couplings} : au plus 16 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param type le champ obligatoire {@code type}
     * @param joints le champ obligatoire {@code joints}
     * @param ratio le champ obligatoire {@code ratio}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder coupling(String name, String type, String[] joints, double ratio, Consumer<Coupling> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        item.put("type", Objects.requireNonNull(type, "type"));
        item.put("joints", texts(Objects.requireNonNull(joints, "joints")));
        item.put("ratio", ratio);
        Objects.requireNonNull(config, "config").accept(new Coupling(item));
        list(values, "couplings").add(item);
        return this;
    }

    /**
     * {@code couplings} : au plus 16 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param type le champ obligatoire {@code type}
     * @param joints le champ obligatoire {@code joints}
     * @param ratio le champ obligatoire {@code ratio}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder coupling(String name, String type, String[] joints, double ratio) {
        return coupling(name, type, joints, ratio, item -> { });
    }

    /**
     * {@code custom}.
     *
     * @param key clé de la table
     * @param value la valeur
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder custom(String key, boolean value) {
        object(values, "custom").put(Objects.requireNonNull(key, "key"), value);
        return this;
    }

    /**
     * {@code custom}.
     *
     * @param key clé de la table
     * @param value la valeur
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder custom(String key, double value) {
        object(values, "custom").put(Objects.requireNonNull(key, "key"), value);
        return this;
    }

    /**
     * {@code custom}.
     *
     * @param key clé de la table
     * @param value la valeur
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder custom(String key, String value) {
        object(values, "custom").put(Objects.requireNonNull(key, "key"), value);
        return this;
    }

    /**
     * {@code custom}. Toute valeur de JSON, vérifiée par {@link DefinitionDocument}.
     *
     * @param key clé de la table
     * @param value la valeur
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder custom(String key, Object value) {
        object(values, "custom").put(Objects.requireNonNull(key, "key"), value);
        return this;
    }

    /**
     * {@code damage}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder damage(Consumer<Damage> config) {
        Map<String, Object> nested = object(values, "damage");
        Objects.requireNonNull(config, "config").accept(new Damage(nested));
        return this;
    }

    /**
     * {@code damage_zones}.
     *
     * @param name le champ obligatoire {@code name}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder damageZone(String name, Consumer<DamageZone> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        Objects.requireNonNull(config, "config").accept(new DamageZone(item));
        list(values, "damage_zones").add(item);
        return this;
    }

    /**
     * {@code damage_zones}.
     *
     * @param name le champ obligatoire {@code name}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder damageZone(String name) {
        return damageZone(name, item -> { });
    }

    /**
     * {@code dashboard}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder dashboard(Consumer<Dashboard> config) {
        Map<String, Object> nested = object(values, "dashboard");
        Objects.requireNonNull(config, "config").accept(new Dashboard(nested));
        return this;
    }

    /**
     * {@code deformation}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder deformation(Consumer<Deformation> config) {
        Map<String, Object> nested = object(values, "deformation");
        Objects.requireNonNull(config, "config").accept(new Deformation(nested));
        return this;
    }

    /**
     * {@code energy}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder energy(Consumer<Energy> config) {
        Map<String, Object> nested = object(values, "energy");
        Objects.requireNonNull(config, "config").accept(new Energy(nested));
        return this;
    }

    /**
     * {@code envelopes} : au plus 16 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param node le champ obligatoire {@code node}
     * @param volume le champ obligatoire {@code volume}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder envelope(String name, String node, double volume, Consumer<Envelope> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        item.put("node", Objects.requireNonNull(node, "node"));
        item.put("volume", volume);
        Objects.requireNonNull(config, "config").accept(new Envelope(item));
        list(values, "envelopes").add(item);
        return this;
    }

    /**
     * {@code envelopes} : au plus 16 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param node le champ obligatoire {@code node}
     * @param volume le champ obligatoire {@code volume}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder envelope(String name, String node, double volume) {
        return envelope(name, node, volume, item -> { });
    }

    /**
     * {@code events}.
     *
     * @param name clé de la table
     * @param config règle l'élément ; rappelée avec les mêmes clés, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder event(String name, Consumer<Event> config) {
        Map<String, Object> item = path(values, "events", name);
        Objects.requireNonNull(config, "config").accept(new Event(item));
        return this;
    }

    /**
     * {@code events}.
     *
     * @param name clé de la table
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder event(String name) {
        return event(name, item -> { });
    }

    /**
     * {@code initial_state}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder initialState(Consumer<InitialState> config) {
        Map<String, Object> nested = object(values, "initial_state");
        Objects.requireNonNull(config, "config").accept(new InitialState(nested));
        return this;
    }

    /**
     * {@code interaction}.
     *
     * @param action le champ obligatoire {@code action}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder interaction(String action, Consumer<Interaction> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("action", Objects.requireNonNull(action, "action"));
        Objects.requireNonNull(config, "config").accept(new Interaction(item));
        list(values, "interaction").add(item);
        return this;
    }

    /**
     * {@code interaction}.
     *
     * @param action le champ obligatoire {@code action}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder interaction(String action) {
        return interaction(action, item -> { });
    }

    /**
     * {@code item}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder item(Consumer<Item> config) {
        Map<String, Object> nested = object(values, "item");
        Objects.requireNonNull(config, "config").accept(new Item(nested));
        return this;
    }

    /**
     * {@code joints} : au plus 128 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder joint(String name, Consumer<Joint> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        Objects.requireNonNull(config, "config").accept(new Joint(item));
        list(values, "joints").add(item);
        return this;
    }

    /**
     * {@code joints} : au plus 128 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder joint(String name) {
        return joint(name, item -> { });
    }

    /**
     * {@code loads} : au plus 16 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param node le champ obligatoire {@code node}
     * @param maxMass le champ obligatoire {@code max_mass}
     * @param size le champ obligatoire {@code size}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder load(String name, String node, double maxMass, double[] size, Consumer<Load> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        item.put("node", Objects.requireNonNull(node, "node"));
        item.put("max_mass", maxMass);
        item.put("size", doubles(Objects.requireNonNull(size, "size")));
        Objects.requireNonNull(config, "config").accept(new Load(item));
        list(values, "loads").add(item);
        return this;
    }

    /**
     * {@code loads} : au plus 16 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param node le champ obligatoire {@code node}
     * @param maxMass le champ obligatoire {@code max_mass}
     * @param size le champ obligatoire {@code size}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder load(String name, String node, double maxMass, double[] size) {
        return load(name, node, maxMass, size, item -> { });
    }

    /**
     * {@code migrations} : au plus 64 éléments.
     *
     * @param from le champ obligatoire {@code from}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder migration(long from, Consumer<Migration> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("from", from);
        Objects.requireNonNull(config, "config").accept(new Migration(item));
        list(values, "migrations").add(item);
        return this;
    }

    /**
     * {@code migrations} : au plus 64 éléments.
     *
     * @param from le champ obligatoire {@code from}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder migration(long from) {
        return migration(from, item -> { });
    }

    /**
     * {@code moving_surfaces} : au plus 16 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param node le champ obligatoire {@code node}
     * @param velocity le champ obligatoire {@code velocity}
     * @param maxAngle le champ obligatoire {@code max_angle}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder movingSurface(String name, String node, double[] velocity, double maxAngle, Consumer<MovingSurface> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        item.put("node", Objects.requireNonNull(node, "node"));
        item.put("velocity", doubles(Objects.requireNonNull(velocity, "velocity")));
        item.put("max_angle", maxAngle);
        Objects.requireNonNull(config, "config").accept(new MovingSurface(item));
        list(values, "moving_surfaces").add(item);
        return this;
    }

    /**
     * {@code moving_surfaces} : au plus 16 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param node le champ obligatoire {@code node}
     * @param velocity le champ obligatoire {@code velocity}
     * @param maxAngle le champ obligatoire {@code max_angle}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder movingSurface(String name, String node, double[] velocity, double maxAngle) {
        return movingSurface(name, node, velocity, maxAngle, item -> { });
    }

    /**
     * {@code on_detach}.
     *
     * @param part clé de la table
     * @param config règle l'élément ; rappelée avec les mêmes clés, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder onDetach(String part, Consumer<OnDetach> config) {
        Map<String, Object> item = path(values, "on_detach", part);
        Objects.requireNonNull(config, "config").accept(new OnDetach(item));
        return this;
    }

    /**
     * {@code on_detach}.
     *
     * @param part clé de la table
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder onDetach(String part) {
        return onDetach(part, item -> { });
    }

    /**
     * {@code on_part_stage}.
     *
     * @param part clé de la table
     * @param stage clé de la table
     * @param config règle l'élément ; rappelée avec les mêmes clés, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder onPartStage(String part, String stage, Consumer<OnPartStage> config) {
        Map<String, Object> item = path(values, "on_part_stage", part, stage);
        Objects.requireNonNull(config, "config").accept(new OnPartStage(item));
        return this;
    }

    /**
     * {@code on_part_stage}.
     *
     * @param part clé de la table
     * @param stage clé de la table
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder onPartStage(String part, String stage) {
        return onPartStage(part, stage, item -> { });
    }

    /**
     * {@code particles} : au plus 8 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder particle(String name, Consumer<Particle> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        Objects.requireNonNull(config, "config").accept(new Particle(item));
        list(values, "particles").add(item);
        return this;
    }

    /**
     * {@code particles} : au plus 8 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder particle(String name) {
        return particle(name, item -> { });
    }

    /**
     * {@code parts} : au plus 64 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder part(String name, Consumer<Part> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        Objects.requireNonNull(config, "config").accept(new Part(item));
        list(values, "parts").add(item);
        return this;
    }

    /**
     * {@code parts} : au plus 64 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder part(String name) {
        return part(name, item -> { });
    }

    /**
     * {@code physics}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder physics(Consumer<Physics> config) {
        Map<String, Object> nested = object(values, "physics");
        Objects.requireNonNull(config, "config").accept(new Physics(nested));
        return this;
    }

    /**
     * {@code powertrain}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder powertrain(Consumer<Powertrain> config) {
        Map<String, Object> nested = object(values, "powertrain");
        Objects.requireNonNull(config, "config").accept(new Powertrain(nested));
        return this;
    }

    /**
     * {@code procedural}.
     *
     * @param channel le champ obligatoire {@code channel}
     * @param source le champ obligatoire {@code source}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder procedural(String channel, String source, Consumer<Procedural> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("channel", Objects.requireNonNull(channel, "channel"));
        item.put("source", Objects.requireNonNull(source, "source"));
        Objects.requireNonNull(config, "config").accept(new Procedural(item));
        list(values, "procedural").add(item);
        return this;
    }

    /**
     * {@code procedural}.
     *
     * @param channel le champ obligatoire {@code channel}
     * @param source le champ obligatoire {@code source}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder procedural(String channel, String source) {
        return procedural(channel, source, item -> { });
    }

    /**
     * {@code propulsion}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder propulsion(Consumer<Propulsion> config) {
        Map<String, Object> nested = object(values, "propulsion");
        Objects.requireNonNull(config, "config").accept(new Propulsion(nested));
        return this;
    }

    /**
     * {@code rail_switches} : au moins 1 élément ; au plus 32 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param track le champ obligatoire {@code track}
     * @param end le champ obligatoire {@code end}
     * @param branches le champ obligatoire {@code branches}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder railSwitch(String name, String track, String end, String[] branches, Consumer<RailSwitch> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        item.put("track", Objects.requireNonNull(track, "track"));
        item.put("end", Objects.requireNonNull(end, "end"));
        item.put("branches", texts(Objects.requireNonNull(branches, "branches")));
        Objects.requireNonNull(config, "config").accept(new RailSwitch(item));
        list(values, "rail_switches").add(item);
        return this;
    }

    /**
     * {@code rail_switches} : au moins 1 élément ; au plus 32 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param track le champ obligatoire {@code track}
     * @param end le champ obligatoire {@code end}
     * @param branches le champ obligatoire {@code branches}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder railSwitch(String name, String track, String end, String[] branches) {
        return railSwitch(name, track, end, branches, item -> { });
    }

    /**
     * {@code rail_tracks} : au moins 1 élément ; au plus 64 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param points le champ obligatoire {@code points}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder railTrack(String name, String[] points, Consumer<RailTrack> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        item.put("points", texts(Objects.requireNonNull(points, "points")));
        Objects.requireNonNull(config, "config").accept(new RailTrack(item));
        list(values, "rail_tracks").add(item);
        return this;
    }

    /**
     * {@code rail_tracks} : au moins 1 élément ; au plus 64 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param points le champ obligatoire {@code points}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder railTrack(String name, String[] points) {
        return railTrack(name, points, item -> { });
    }

    /**
     * {@code render}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder render(Consumer<Render> config) {
        Map<String, Object> nested = object(values, "render");
        Objects.requireNonNull(config, "config").accept(new Render(nested));
        return this;
    }

    /**
     * {@code repair_rule}.
     *
     * @param value la valeur
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder repairRule(String value) {
        values.put("repair_rule", Objects.requireNonNull(value, "repair_rule"));
        return this;
    }

    /**
     * {@code replaces} : au moins 1 élément ; au plus 8 éléments.
     *
     * @param items les valeurs, dans l'ordre
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder replaces(String... items) {
        values.put("replaces", texts(items));
        return this;
    }

    /**
     * {@code revision} : au moins 1 ; au plus 1000000.
     *
     * @param value la valeur
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder revision(long value) {
        values.put("revision", value);
        return this;
    }

    /**
     * {@code scale} : au moins 0.1 ; au plus 10.
     *
     * @param value la valeur
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder scale(double value) {
        values.put("scale", value);
        return this;
    }

    /**
     * {@code seats} : au plus 16 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder seat(String name, Consumer<Seat> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        Objects.requireNonNull(config, "config").accept(new Seat(item));
        list(values, "seats").add(item);
        return this;
    }

    /**
     * {@code seats} : au plus 16 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder seat(String name) {
        return seat(name, item -> { });
    }

    /**
     * {@code sensors} : au plus 16 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param node le champ obligatoire {@code node}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder sensor(String name, String node, Consumer<Sensor> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        item.put("node", Objects.requireNonNull(node, "node"));
        Objects.requireNonNull(config, "config").accept(new Sensor(item));
        list(values, "sensors").add(item);
        return this;
    }

    /**
     * {@code sensors} : au plus 16 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param node le champ obligatoire {@code node}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder sensor(String name, String node) {
        return sensor(name, node, item -> { });
    }

    /**
     * {@code sockets} : au plus 32 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param accepts le champ obligatoire {@code accepts}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder socket(String name, String[] accepts, Consumer<Socket> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        item.put("accepts", texts(Objects.requireNonNull(accepts, "accepts")));
        Objects.requireNonNull(config, "config").accept(new Socket(item));
        list(values, "sockets").add(item);
        return this;
    }

    /**
     * {@code sockets} : au plus 32 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param accepts le champ obligatoire {@code accepts}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder socket(String name, String[] accepts) {
        return socket(name, accepts, item -> { });
    }

    /**
     * {@code steering}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder steering(Consumer<Steering> config) {
        Map<String, Object> nested = object(values, "steering");
        Objects.requireNonNull(config, "config").accept(new Steering(nested));
        return this;
    }

    /**
     * {@code structural_links} : au plus 256 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder structuralLink(String name, Consumer<StructuralLink> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("name", Objects.requireNonNull(name, "name"));
        Objects.requireNonNull(config, "config").accept(new StructuralLink(item));
        list(values, "structural_links").add(item);
        return this;
    }

    /**
     * {@code structural_links} : au plus 256 éléments.
     *
     * @param name le champ obligatoire {@code name}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder structuralLink(String name) {
        return structuralLink(name, item -> { });
    }

    /**
     * {@code tuning}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder tuning(Consumer<Tuning> config) {
        Map<String, Object> nested = object(values, "tuning");
        Objects.requireNonNull(config, "config").accept(new Tuning(nested));
        return this;
    }

    /**
     * {@code variables}.
     *
     * @param name clé de la table
     * @param type le champ obligatoire {@code type}
     * @param config règle l'élément ; rappelée avec les mêmes clés, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder variable(String name, String type, Consumer<Variable> config) {
        Map<String, Object> item = path(values, "variables", name);
        item.put("type", Objects.requireNonNull(type, "type"));
        Objects.requireNonNull(config, "config").accept(new Variable(item));
        return this;
    }

    /**
     * {@code variables}.
     *
     * @param name clé de la table
     * @param type le champ obligatoire {@code type}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder variable(String name, String type) {
        return variable(name, type, item -> { });
    }

    /**
     * {@code vehicle}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder vehicle(Consumer<Vehicle> config) {
        Map<String, Object> nested = object(values, "vehicle");
        Objects.requireNonNull(config, "config").accept(new Vehicle(nested));
        return this;
    }

    /**
     * {@code water}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder water(Consumer<Water> config) {
        Map<String, Object> nested = object(values, "water");
        Objects.requireNonNull(config, "config").accept(new Water(nested));
        return this;
    }

    /**
     * {@code wear}.
     *
     * @param config règle l'objet ; rappelée, elle complète le même
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder wear(Consumer<Wear> config) {
        Map<String, Object> nested = object(values, "wear");
        Objects.requireNonNull(config, "config").accept(new Wear(nested));
        return this;
    }

    /**
     * {@code wheels} : au moins 1 élément ; au plus 32 éléments.
     *
     * @param node le champ obligatoire {@code node}
     * @param config règle l'élément, ajouté à la suite des précédents
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder wheel(String node, Consumer<Wheel> config) {
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("node", Objects.requireNonNull(node, "node"));
        Objects.requireNonNull(config, "config").accept(new Wheel(item));
        list(values, "wheels").add(item);
        return this;
    }

    /**
     * {@code wheels} : au moins 1 élément ; au plus 32 éléments.
     *
     * @param node le champ obligatoire {@code node}
     * @return ce réglage, pour enchaîner
     */
    public DefinitionBuilder wheel(String node) {
        return wheel(node, item -> { });
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> object(Map<String, Object> values, String key) {
        return (Map<String, Object>) values.computeIfAbsent(key, k -> new LinkedHashMap<String, Object>());
    }

    private static Map<String, Object> path(Map<String, Object> values, String key, String... keys) {
        Map<String, Object> level = object(values, key);
        for (String sub : keys) {
            level = object(level, Objects.requireNonNull(sub, "clé"));
        }
        return level;
    }

    @SuppressWarnings("unchecked")
    private static List<Object> list(Map<String, Object> values, String key) {
        return (List<Object>) values.computeIfAbsent(key, k -> new ArrayList<Object>());
    }

    private static List<Object> doubles(double[] items) {
        List<Object> out = new ArrayList<>(items.length);
        for (double item : items) {
            out.add(item);
        }
        return out;
    }

    private static List<Object> longs(long[] items) {
        List<Object> out = new ArrayList<>(items.length);
        for (long item : items) {
            out.add(item);
        }
        return out;
    }

    private static List<Object> booleans(boolean[] items) {
        List<Object> out = new ArrayList<>(items.length);
        for (boolean item : items) {
            out.add(item);
        }
        return out;
    }

    private static List<Object> texts(String[] items) {
        List<Object> out = new ArrayList<>(items.length);
        for (String item : items) {
            out.add(Objects.requireNonNull(item, "élément"));
        }
        return out;
    }

    private static List<Object> rows(double[][] rows) {
        List<Object> out = new ArrayList<>(rows.length);
        for (double[] row : rows) {
            out.add(doubles(Objects.requireNonNull(row, "ligne")));
        }
        return out;
    }

    /** {@code aero.surfaces[].control}. */
    @Experimental
    public static final class AeroSurfaceControl {

        private final Map<String, Object> values;

        private AeroSurfaceControl(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code aero.surfaces[].control.effectiveness} : au moins 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroSurfaceControl effectiveness(double value) {
            values.put("effectiveness", value);
            return this;
        }

        /**
         * {@code aero.surfaces[].control.gain} : au moins -1 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroSurfaceControl gain(double value) {
            values.put("gain", value);
            return this;
        }

        /**
         * {@code aero.surfaces[].control.input} : parmi {@code pitch}, {@code roll}, {@code yaw}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroSurfaceControl input(String value) {
            values.put("input", Objects.requireNonNull(value, "input"));
            return this;
        }

        /**
         * {@code aero.surfaces[].control.max_deflection} : au moins 0 ; au plus 90.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroSurfaceControl maxDeflection(double value) {
            values.put("max_deflection", value);
            return this;
        }

        /**
         * {@code aero.surfaces[].control.rate} : plus de 0 ; au plus 3600.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroSurfaceControl rate(double value) {
            values.put("rate", value);
            return this;
        }

        /**
         * {@code aero.surfaces[].control.source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroSurfaceControl source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code aero.surfaces[].foil}. */
    @Experimental
    public static final class AeroSurfaceFoil {

        private final Map<String, Object> values;

        private AeroSurfaceFoil(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code aero.surfaces[].foil.alpha_zero} : au moins -30 ; au plus 30.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroSurfaceFoil alphaZero(double value) {
            values.put("alpha_zero", value);
            return this;
        }

        /**
         * {@code aero.surfaces[].foil.cd0} : au moins 0 ; au plus 2.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroSurfaceFoil cd0(double value) {
            values.put("cd0", value);
            return this;
        }

        /**
         * {@code aero.surfaces[].foil.cl_alpha} : plus de 0 ; au plus 20.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroSurfaceFoil clAlpha(double value) {
            values.put("cl_alpha", value);
            return this;
        }

        /**
         * {@code aero.surfaces[].foil.induced_drag} : au moins 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroSurfaceFoil inducedDrag(double value) {
            values.put("induced_drag", value);
            return this;
        }

        /**
         * {@code aero.surfaces[].foil.stall_angle} : au moins 1 ; au plus 60.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroSurfaceFoil stallAngle(double value) {
            values.put("stall_angle", value);
            return this;
        }

        /**
         * {@code aero.surfaces[].foil.table} : au moins 2 éléments ; au plus 64 éléments.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public AeroSurfaceFoil table(double[]... rows) {
            values.put("table", rows(rows));
            return this;
        }
    }

    /** {@code aero.surfaces[]}. */
    @Experimental
    public static final class AeroSurface {

        private final Map<String, Object> values;

        private AeroSurface(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code aero.surfaces[].area} : plus de 0 ; au plus 10000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroSurface area(double value) {
            values.put("area", value);
            return this;
        }

        /**
         * {@code aero.surfaces[].control}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public AeroSurface control(Consumer<AeroSurfaceControl> config) {
            Map<String, Object> nested = object(values, "control");
            Objects.requireNonNull(config, "config").accept(new AeroSurfaceControl(nested));
            return this;
        }

        /**
         * {@code aero.surfaces[].foil}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public AeroSurface foil(Consumer<AeroSurfaceFoil> config) {
            Map<String, Object> nested = object(values, "foil");
            Objects.requireNonNull(config, "config").accept(new AeroSurfaceFoil(nested));
            return this;
        }

        /**
         * {@code aero.surfaces[].name} : déclare un nom (surface).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroSurface name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code aero.surfaces[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroSurface node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }
    }

    /** {@code aero.wake}. */
    @Experimental
    public static final class AeroWake {

        private final Map<String, Object> values;

        private AeroWake(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code aero.wake.downforce} : au moins 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroWake downforce(double value) {
            values.put("downforce", value);
            return this;
        }

        /**
         * {@code aero.wake.length} : au moins 0 ; au plus 64.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroWake length(double value) {
            values.put("length", value);
            return this;
        }

        /**
         * {@code aero.wake.radius} : au moins 0 ; au plus 16.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroWake radius(double value) {
            values.put("radius", value);
            return this;
        }

        /**
         * {@code aero.wake.reduction} : au moins 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public AeroWake reduction(double value) {
            values.put("reduction", value);
            return this;
        }
    }

    /** {@code aero}. */
    @Experimental
    public static final class Aero {

        private final Map<String, Object> values;

        private Aero(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code aero.downforce_front}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Aero downforceFront(double value) {
            values.put("downforce_front", value);
            return this;
        }

        /**
         * {@code aero.downforce_rear}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Aero downforceRear(double value) {
            values.put("downforce_rear", value);
            return this;
        }

        /**
         * {@code aero.drag_coefficient}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Aero dragCoefficient(double value) {
            values.put("drag_coefficient", value);
            return this;
        }

        /**
         * {@code aero.frontal_area}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Aero frontalArea(double value) {
            values.put("frontal_area", value);
            return this;
        }

        /**
         * {@code aero.surfaces} : au plus 32 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param node le champ obligatoire {@code node}
         * @param area le champ obligatoire {@code area}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public Aero surface(String name, String node, double area, Consumer<AeroSurface> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", Objects.requireNonNull(name, "name"));
            item.put("node", Objects.requireNonNull(node, "node"));
            item.put("area", area);
            Objects.requireNonNull(config, "config").accept(new AeroSurface(item));
            list(values, "surfaces").add(item);
            return this;
        }

        /**
         * {@code aero.surfaces} : au plus 32 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param node le champ obligatoire {@code node}
         * @param area le champ obligatoire {@code area}
         * @return ce réglage, pour enchaîner
         */
        public Aero surface(String name, String node, double area) {
            return surface(name, node, area, item -> { });
        }

        /**
         * {@code aero.wake}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Aero wake(Consumer<AeroWake> config) {
            Map<String, Object> nested = object(values, "wake");
            Objects.requireNonNull(config, "config").accept(new AeroWake(nested));
            return this;
        }
    }

    /** {@code animations.*}. */
    @Experimental
    public static final class Animation {

        private final Map<String, Object> values;

        private Animation(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code animations.*.clip} : nom (clip) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Animation clip(String value) {
            values.put("clip", Objects.requireNonNull(value, "clip"));
            return this;
        }

        /**
         * {@code animations.*.drives_joint} : nom (joint) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Animation drivesJoint(String value) {
            values.put("drives_joint", Objects.requireNonNull(value, "drives_joint"));
            return this;
        }

        /**
         * {@code animations.*.layer} : au moins 0 ; au plus 3.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Animation layer(long value) {
            values.put("layer", value);
            return this;
        }

        /**
         * {@code animations.*.mask} : au plus 256 éléments ; nom (node) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Animation mask(String... items) {
            values.put("mask", texts(items));
            return this;
        }

        /**
         * {@code animations.*.trigger}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Animation trigger(String value) {
            values.put("trigger", Objects.requireNonNull(value, "trigger"));
            return this;
        }

        /**
         * {@code animations.*.weight_source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Animation weightSource(String value) {
            values.put("weight_source", Objects.requireNonNull(value, "weight_source"));
            return this;
        }
    }

    /** {@code bodies[]}. */
    @Experimental
    public static final class Body {

        private final Map<String, Object> values;

        private Body(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code bodies[].colliders}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Body colliders(String value) {
            values.put("colliders", Objects.requireNonNull(value, "colliders"));
            return this;
        }

        /**
         * {@code bodies[].gravity_scale} : au moins -10 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Body gravityScale(double value) {
            values.put("gravity_scale", value);
            return this;
        }

        /**
         * {@code bodies[].mass} : au moins 0.001 ; au plus 1000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Body mass(double value) {
            values.put("mass", value);
            return this;
        }

        /**
         * {@code bodies[].name} : déclare un nom (body).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Body name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code bodies[].root_node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Body rootNode(String value) {
            values.put("root_node", Objects.requireNonNull(value, "root_node"));
            return this;
        }
    }

    /** {@code brakes.abs}. */
    @Experimental
    public static final class BrakesAbs {

        private final Map<String, Object> values;

        private BrakesAbs(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code brakes.abs.enabled}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public BrakesAbs enabled(boolean value) {
            values.put("enabled", value);
            return this;
        }

        /**
         * {@code brakes.abs.slip_threshold}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public BrakesAbs slipThreshold(double value) {
            values.put("slip_threshold", value);
            return this;
        }
    }

    /** {@code brakes.stability_control}. */
    @Experimental
    public static final class BrakesStabilityControl {

        private final Map<String, Object> values;

        private BrakesStabilityControl(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code brakes.stability_control.enabled}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public BrakesStabilityControl enabled(boolean value) {
            values.put("enabled", value);
            return this;
        }

        /**
         * {@code brakes.stability_control.yaw_tolerance}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public BrakesStabilityControl yawTolerance(double value) {
            values.put("yaw_tolerance", value);
            return this;
        }
    }

    /** {@code brakes}. */
    @Experimental
    public static final class Brakes {

        private final Map<String, Object> values;

        private Brakes(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code brakes.abs}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Brakes abs(Consumer<BrakesAbs> config) {
            Map<String, Object> nested = object(values, "abs");
            Objects.requireNonNull(config, "config").accept(new BrakesAbs(nested));
            return this;
        }

        /**
         * {@code brakes.handbrake_torque}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Brakes handbrakeTorque(double value) {
            values.put("handbrake_torque", value);
            return this;
        }

        /**
         * {@code brakes.handbrake_wheels} : nom (wheel) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Brakes handbrakeWheels(String... items) {
            values.put("handbrake_wheels", texts(items));
            return this;
        }

        /**
         * {@code brakes.max_torque_front}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Brakes maxTorqueFront(double value) {
            values.put("max_torque_front", value);
            return this;
        }

        /**
         * {@code brakes.max_torque_rear}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Brakes maxTorqueRear(double value) {
            values.put("max_torque_rear", value);
            return this;
        }

        /**
         * {@code brakes.stability_control}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Brakes stabilityControl(Consumer<BrakesStabilityControl> config) {
            Map<String, Object> nested = object(values, "stability_control");
            Objects.requireNonNull(config, "config").accept(new BrakesStabilityControl(nested));
            return this;
        }
    }

    /** {@code cameras[].look}. */
    @Experimental
    public static final class CameraLook {

        private final Map<String, Object> values;

        private CameraLook(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code cameras[].look.pitch} : au moins 0 ; au plus 180.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public CameraLook pitch(double value) {
            values.put("pitch", value);
            return this;
        }

        /**
         * {@code cameras[].look.yaw} : au moins 0 ; au plus 180.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public CameraLook yaw(double value) {
            values.put("yaw", value);
            return this;
        }
    }

    /** {@code cameras[]}. */
    @Experimental
    public static final class Camera {

        private final Map<String, Object> values;

        private Camera(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code cameras[].attitude} : parmi {@code level}, {@code attached}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Camera attitude(String value) {
            values.put("attitude", Objects.requireNonNull(value, "attitude"));
            return this;
        }

        /**
         * {@code cameras[].distance} : au moins 0.5 ; au plus 64.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Camera distance(double value) {
            values.put("distance", value);
            return this;
        }

        /**
         * {@code cameras[].eye} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Camera eye(double... items) {
            values.put("eye", doubles(items));
            return this;
        }

        /**
         * {@code cameras[].fov} : au moins 30 ; au plus 110.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Camera fov(double value) {
            values.put("fov", value);
            return this;
        }

        /**
         * {@code cameras[].height} : au moins -8 ; au plus 32.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Camera height(double value) {
            values.put("height", value);
            return this;
        }

        /**
         * {@code cameras[].kind} : parmi {@code cockpit}, {@code follow}, {@code fixed}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Camera kind(String value) {
            values.put("kind", Objects.requireNonNull(value, "kind"));
            return this;
        }

        /**
         * {@code cameras[].look}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Camera look(Consumer<CameraLook> config) {
            Map<String, Object> nested = object(values, "look");
            Objects.requireNonNull(config, "config").accept(new CameraLook(nested));
            return this;
        }

        /**
         * {@code cameras[].name} : déclare un nom (camera).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Camera name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code cameras[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Camera node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code cameras[].recenter_ms} : au moins 0 ; au plus 5000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Camera recenterMs(double value) {
            values.put("recenter_ms", value);
            return this;
        }

        /**
         * {@code cameras[].seats} : nom (seat) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Camera seats(String... items) {
            values.put("seats", texts(items));
            return this;
        }

        /**
         * {@code cameras[].smoothing_ms} : au moins 0 ; au plus 5000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Camera smoothingMs(double value) {
            values.put("smoothing_ms", value);
            return this;
        }
    }

    /** {@code category}. */
    @Experimental
    public static final class Category {

        private final Map<String, Object> values;

        private Category(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code category.subtype}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Category subtype(String value) {
            values.put("subtype", Objects.requireNonNull(value, "subtype"));
            return this;
        }

        /**
         * {@code category.type}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Category type(String value) {
            values.put("type", Objects.requireNonNull(value, "type"));
            return this;
        }
    }

    /** {@code couplings[]}. */
    @Experimental
    public static final class Coupling {

        private final Map<String, Object> values;

        private Coupling(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code couplings[].joints} : 2 éléments ; nom (joint) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Coupling joints(String... items) {
            values.put("joints", texts(items));
            return this;
        }

        /**
         * {@code couplings[].name} : déclare un nom (coupling).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Coupling name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code couplings[].ratio}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Coupling ratio(double value) {
            values.put("ratio", value);
            return this;
        }

        /**
         * {@code couplings[].type} : parmi {@code gear}, {@code rack}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Coupling type(String value) {
            values.put("type", Objects.requireNonNull(value, "type"));
            return this;
        }
    }

    /** {@code damage.entities}. */
    @Experimental
    public static final class DamageEntities {

        private final Map<String, Object> values;

        private DamageEntities(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code damage.entities.hurt}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DamageEntities hurt(boolean value) {
            values.put("hurt", value);
            return this;
        }

        /**
         * {@code damage.entities.multiplier} : au moins 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DamageEntities multiplier(double value) {
            values.put("multiplier", value);
            return this;
        }

        /**
         * {@code damage.entities.push}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DamageEntities push(boolean value) {
            values.put("push", value);
            return this;
        }
    }

    /** {@code damage.occupants}. */
    @Experimental
    public static final class DamageOccupants {

        private final Map<String, Object> values;

        private DamageOccupants(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code damage.occupants.multiplier} : au moins 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DamageOccupants multiplier(double value) {
            values.put("multiplier", value);
            return this;
        }

        /**
         * {@code damage.occupants.threshold_speed} : au moins 0 ; au plus 1000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DamageOccupants thresholdSpeed(double value) {
            values.put("threshold_speed", value);
            return this;
        }
    }

    /** {@code damage}. */
    @Experimental
    public static final class Damage {

        private final Map<String, Object> values;

        private Damage(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code damage.entities}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Damage entities(Consumer<DamageEntities> config) {
            Map<String, Object> nested = object(values, "entities");
            Objects.requireNonNull(config, "config").accept(new DamageEntities(nested));
            return this;
        }

        /**
         * {@code damage.occupants}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Damage occupants(Consumer<DamageOccupants> config) {
            Map<String, Object> nested = object(values, "occupants");
            Objects.requireNonNull(config, "config").accept(new DamageOccupants(nested));
            return this;
        }

        /**
         * {@code damage.parameters}.
         *
         * @param part clé de la table
         * @param parameter clé de la table
         * @param stage clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Damage parameter(String part, String parameter, String stage, double value) {
            Map<String, Object> table = path(values, "parameters", part, parameter);
            table.put(Objects.requireNonNull(stage, "stage"), value);
            return this;
        }
    }

    /** {@code damage_zones[]}. */
    @Experimental
    public static final class DamageZone {

        private final Map<String, Object> values;

        private DamageZone(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code damage_zones[].deform_multiplier}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DamageZone deformMultiplier(double value) {
            values.put("deform_multiplier", value);
            return this;
        }

        /**
         * {@code damage_zones[].multiplier}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DamageZone multiplier(double value) {
            values.put("multiplier", value);
            return this;
        }

        /**
         * {@code damage_zones[].name} : déclare un nom (zone).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DamageZone name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code damage_zones[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DamageZone node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code damage_zones[].parent} : nom (zone) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DamageZone parent(String value) {
            values.put("parent", Objects.requireNonNull(value, "parent"));
            return this;
        }

        /**
         * {@code damage_zones[].part} : nom (part) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DamageZone part(String value) {
            values.put("part", Objects.requireNonNull(value, "part"));
            return this;
        }

        /**
         * {@code damage_zones[].region} : nom (region) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DamageZone region(String value) {
            values.put("region", Objects.requireNonNull(value, "region"));
            return this;
        }
    }

    /** {@code dashboard.gauges[]}. */
    @Experimental
    public static final class DashboardGauge {

        private final Map<String, Object> values;

        private DashboardGauge(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code dashboard.gauges[].anchor} : parmi {@code top_left}, {@code top}, {@code top_right}, {@code left},
         * {@code center}, {@code right}, {@code bottom_left}, {@code bottom}, {@code bottom_right}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DashboardGauge anchor(String value) {
            values.put("anchor", Objects.requireNonNull(value, "anchor"));
            return this;
        }

        /**
         * {@code dashboard.gauges[].kind} : parmi {@code dial}, {@code bar}, {@code text}, {@code light}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DashboardGauge kind(String value) {
            values.put("kind", Objects.requireNonNull(value, "kind"));
            return this;
        }

        /**
         * {@code dashboard.gauges[].label}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DashboardGauge label(String value) {
            values.put("label", Objects.requireNonNull(value, "label"));
            return this;
        }

        /**
         * {@code dashboard.gauges[].max}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DashboardGauge max(double value) {
            values.put("max", value);
            return this;
        }

        /**
         * {@code dashboard.gauges[].min}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DashboardGauge min(double value) {
            values.put("min", value);
            return this;
        }

        /**
         * {@code dashboard.gauges[].name} : déclare un nom (gauge).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DashboardGauge name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code dashboard.gauges[].offset} : 2 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public DashboardGauge offset(double... items) {
            values.put("offset", doubles(items));
            return this;
        }

        /**
         * {@code dashboard.gauges[].size} : au moins 8 ; au plus 512.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DashboardGauge size(double value) {
            values.put("size", value);
            return this;
        }

        /**
         * {@code dashboard.gauges[].source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DashboardGauge source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }

        /**
         * {@code dashboard.gauges[].unit}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DashboardGauge unit(String value) {
            values.put("unit", Objects.requireNonNull(value, "unit"));
            return this;
        }
    }

    /** {@code dashboard}. */
    @Experimental
    public static final class Dashboard {

        private final Map<String, Object> values;

        private Dashboard(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code dashboard.default}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Dashboard default_(boolean value) {
            values.put("default", value);
            return this;
        }

        /**
         * {@code dashboard.gauges} : au plus 32 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param kind le champ obligatoire {@code kind}
         * @param source le champ obligatoire {@code source}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public Dashboard gauge(String name, String kind, String source, Consumer<DashboardGauge> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", Objects.requireNonNull(name, "name"));
            item.put("kind", Objects.requireNonNull(kind, "kind"));
            item.put("source", Objects.requireNonNull(source, "source"));
            Objects.requireNonNull(config, "config").accept(new DashboardGauge(item));
            list(values, "gauges").add(item);
            return this;
        }

        /**
         * {@code dashboard.gauges} : au plus 32 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param kind le champ obligatoire {@code kind}
         * @param source le champ obligatoire {@code source}
         * @return ce réglage, pour enchaîner
         */
        public Dashboard gauge(String name, String kind, String source) {
            return gauge(name, kind, source, item -> { });
        }

        /**
         * {@code dashboard.seats} : nom (seat) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Dashboard seats(String... items) {
            values.put("seats", texts(items));
            return this;
        }

        /**
         * {@code dashboard.widgets} : au plus 16 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Dashboard widgets(String... items) {
            values.put("widgets", texts(items));
            return this;
        }
    }

    /** {@code deformation.extras.bones[]}. */
    @Experimental
    public static final class DeformationExtrasBone {

        private final Map<String, Object> values;

        private DeformationExtrasBone(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code deformation.extras.bones[].axis} : parmi {@code x}, {@code y}, {@code z}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DeformationExtrasBone axis(String value) {
            values.put("axis", Objects.requireNonNull(value, "axis"));
            return this;
        }

        /**
         * {@code deformation.extras.bones[].bone} : nom (bone) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DeformationExtrasBone bone(String value) {
            values.put("bone", Objects.requireNonNull(value, "bone"));
            return this;
        }

        /**
         * {@code deformation.extras.bones[].driven_by}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DeformationExtrasBone drivenBy(String value) {
            values.put("driven_by", Objects.requireNonNull(value, "driven_by"));
            return this;
        }

        /**
         * {@code deformation.extras.bones[].max_angle} : plus de 0 ; au plus 3.141592653589793.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DeformationExtrasBone maxAngle(double value) {
            values.put("max_angle", value);
            return this;
        }

        /**
         * {@code deformation.extras.bones[].scale}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DeformationExtrasBone scale(double value) {
            values.put("scale", value);
            return this;
        }
    }

    /** {@code deformation.extras.morphs[]}. */
    @Experimental
    public static final class DeformationExtrasMorph {

        private final Map<String, Object> values;

        private DeformationExtrasMorph(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code deformation.extras.morphs[].driven_by}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DeformationExtrasMorph drivenBy(String value) {
            values.put("driven_by", Objects.requireNonNull(value, "driven_by"));
            return this;
        }

        /**
         * {@code deformation.extras.morphs[].map} : au moins 2 éléments ; au plus 64 éléments.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public DeformationExtrasMorph map(double[]... rows) {
            values.put("map", rows(rows));
            return this;
        }

        /**
         * {@code deformation.extras.morphs[].target}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DeformationExtrasMorph target(String value) {
            values.put("target", Objects.requireNonNull(value, "target"));
            return this;
        }
    }

    /** {@code deformation.extras}. */
    @Experimental
    public static final class DeformationExtras {

        private final Map<String, Object> values;

        private DeformationExtras(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code deformation.extras.bones} : au plus 64 éléments.
         *
         * @param bone le champ obligatoire {@code bone}
         * @param drivenBy le champ obligatoire {@code driven_by}
         * @param axis le champ obligatoire {@code axis}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public DeformationExtras bone(String bone, String drivenBy, String axis, Consumer<DeformationExtrasBone> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("bone", Objects.requireNonNull(bone, "bone"));
            item.put("driven_by", Objects.requireNonNull(drivenBy, "driven_by"));
            item.put("axis", Objects.requireNonNull(axis, "axis"));
            Objects.requireNonNull(config, "config").accept(new DeformationExtrasBone(item));
            list(values, "bones").add(item);
            return this;
        }

        /**
         * {@code deformation.extras.bones} : au plus 64 éléments.
         *
         * @param bone le champ obligatoire {@code bone}
         * @param drivenBy le champ obligatoire {@code driven_by}
         * @param axis le champ obligatoire {@code axis}
         * @return ce réglage, pour enchaîner
         */
        public DeformationExtras bone(String bone, String drivenBy, String axis) {
            return bone(bone, drivenBy, axis, item -> { });
        }

        /**
         * {@code deformation.extras.morphs} : au plus 64 éléments.
         *
         * @param target le champ obligatoire {@code target}
         * @param drivenBy le champ obligatoire {@code driven_by}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public DeformationExtras morph(String target, String drivenBy, Consumer<DeformationExtrasMorph> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("target", Objects.requireNonNull(target, "target"));
            item.put("driven_by", Objects.requireNonNull(drivenBy, "driven_by"));
            Objects.requireNonNull(config, "config").accept(new DeformationExtrasMorph(item));
            list(values, "morphs").add(item);
            return this;
        }

        /**
         * {@code deformation.extras.morphs} : au plus 64 éléments.
         *
         * @param target le champ obligatoire {@code target}
         * @param drivenBy le champ obligatoire {@code driven_by}
         * @return ce réglage, pour enchaîner
         */
        public DeformationExtras morph(String target, String drivenBy) {
            return morph(target, drivenBy, item -> { });
        }
    }

    /** {@code deformation.follow.drag}. */
    @Experimental
    public static final class DeformationFollowDrag {

        private final Map<String, Object> values;

        private DeformationFollowDrag(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code deformation.follow.drag.gain} : au moins 0 ; au plus 5.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DeformationFollowDrag gain(double value) {
            values.put("gain", value);
            return this;
        }

        /**
         * {@code deformation.follow.drag.max} : au moins 0 ; au plus 4.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DeformationFollowDrag max(double value) {
            values.put("max", value);
            return this;
        }
    }

    /** {@code deformation.follow}. */
    @Experimental
    public static final class DeformationFollow {

        private final Map<String, Object> values;

        private DeformationFollow(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code deformation.follow.drag}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public DeformationFollow drag(Consumer<DeformationFollowDrag> config) {
            Map<String, Object> nested = object(values, "drag");
            Objects.requireNonNull(config, "config").accept(new DeformationFollowDrag(nested));
            return this;
        }

        /**
         * {@code deformation.follow.enabled}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DeformationFollow enabled(boolean value) {
            values.put("enabled", value);
            return this;
        }

        /**
         * {@code deformation.follow.nodes} : au plus 256 éléments ; nom (node) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public DeformationFollow nodes(String... items) {
            values.put("nodes", texts(items));
            return this;
        }

        /**
         * {@code deformation.follow.surfaces}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DeformationFollow surfaces(boolean value) {
            values.put("surfaces", value);
            return this;
        }

        /**
         * {@code deformation.follow.thrusters}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DeformationFollow thrusters(boolean value) {
            values.put("thrusters", value);
            return this;
        }

        /**
         * {@code deformation.follow.wheels}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public DeformationFollow wheels(boolean value) {
            values.put("wheels", value);
            return this;
        }
    }

    /** {@code deformation}. */
    @Experimental
    public static final class Deformation {

        private final Map<String, Object> values;

        private Deformation(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code deformation.enabled}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Deformation enabled(boolean value) {
            values.put("enabled", value);
            return this;
        }

        /**
         * {@code deformation.extras}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Deformation extras(Consumer<DeformationExtras> config) {
            Map<String, Object> nested = object(values, "extras");
            Objects.requireNonNull(config, "config").accept(new DeformationExtras(nested));
            return this;
        }

        /**
         * {@code deformation.follow}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Deformation follow(Consumer<DeformationFollow> config) {
            Map<String, Object> nested = object(values, "follow");
            Objects.requireNonNull(config, "config").accept(new DeformationFollow(nested));
            return this;
        }

        /**
         * {@code deformation.min_quality} : parmi {@code off}, {@code low}, {@code medium}, {@code high},
         * {@code ultra}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Deformation minQuality(String value) {
            values.put("min_quality", Objects.requireNonNull(value, "min_quality"));
            return this;
        }
    }

    /** {@code energy.battery}. */
    @Experimental
    public static final class EnergyBattery {

        private final Map<String, Object> values;

        private EnergyBattery(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code energy.battery.capacity}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnergyBattery capacity(double value) {
            values.put("capacity", value);
            return this;
        }

        /**
         * {@code energy.battery.charge_rate}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnergyBattery chargeRate(double value) {
            values.put("charge_rate", value);
            return this;
        }

        /**
         * {@code energy.battery.starter_draw}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnergyBattery starterDraw(double value) {
            values.put("starter_draw", value);
            return this;
        }
    }

    /** {@code energy.fuel}. */
    @Experimental
    public static final class EnergyFuel {

        private final Map<String, Object> values;

        private EnergyFuel(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code energy.fuel.capacity}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnergyFuel capacity(double value) {
            values.put("capacity", value);
            return this;
        }

        /**
         * {@code energy.fuel.consumption}.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public EnergyFuel consumption(double[]... rows) {
            values.put("consumption", rows(rows));
            return this;
        }

        /**
         * {@code energy.fuel.unit_mass}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnergyFuel unitMass(double value) {
            values.put("unit_mass", value);
            return this;
        }
    }

    /** {@code energy.stores[].feed}. */
    @Experimental
    public static final class EnergyStoreFeed {

        private final Map<String, Object> values;

        private EnergyStoreFeed(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code energy.stores[].feed.rate} : plus de 0 ; au plus 100000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnergyStoreFeed rate(double value) {
            values.put("rate", value);
            return this;
        }

        /**
         * {@code energy.stores[].feed.socket} : nom (socket) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnergyStoreFeed socket(String value) {
            values.put("socket", Objects.requireNonNull(value, "socket"));
            return this;
        }
    }

    /** {@code energy.stores[]}. */
    @Experimental
    public static final class EnergyStore {

        private final Map<String, Object> values;

        private EnergyStore(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code energy.stores[].capacity}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnergyStore capacity(double value) {
            values.put("capacity", value);
            return this;
        }

        /**
         * {@code energy.stores[].carrier}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnergyStore carrier(String value) {
            values.put("carrier", Objects.requireNonNull(value, "carrier"));
            return this;
        }

        /**
         * {@code energy.stores[].feed}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public EnergyStore feed(Consumer<EnergyStoreFeed> config) {
            Map<String, Object> nested = object(values, "feed");
            Objects.requireNonNull(config, "config").accept(new EnergyStoreFeed(nested));
            return this;
        }

        /**
         * {@code energy.stores[].max_fill_rate} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnergyStore maxFillRate(double value) {
            values.put("max_fill_rate", value);
            return this;
        }

        /**
         * {@code energy.stores[].name} : déclare un nom (store).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnergyStore name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code energy.stores[].unit_mass}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnergyStore unitMass(double value) {
            values.put("unit_mass", value);
            return this;
        }
    }

    /** {@code energy}. */
    @Experimental
    public static final class Energy {

        private final Map<String, Object> values;

        private Energy(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code energy.battery}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Energy battery(Consumer<EnergyBattery> config) {
            Map<String, Object> nested = object(values, "battery");
            Objects.requireNonNull(config, "config").accept(new EnergyBattery(nested));
            return this;
        }

        /**
         * {@code energy.fuel}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Energy fuel(Consumer<EnergyFuel> config) {
            Map<String, Object> nested = object(values, "fuel");
            Objects.requireNonNull(config, "config").accept(new EnergyFuel(nested));
            return this;
        }

        /**
         * {@code energy.stores} : au moins 1 élément ; au plus 4 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param capacity le champ obligatoire {@code capacity}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public Energy store(String name, double capacity, Consumer<EnergyStore> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", Objects.requireNonNull(name, "name"));
            item.put("capacity", capacity);
            Objects.requireNonNull(config, "config").accept(new EnergyStore(item));
            list(values, "stores").add(item);
            return this;
        }

        /**
         * {@code energy.stores} : au moins 1 élément ; au plus 4 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param capacity le champ obligatoire {@code capacity}
         * @return ce réglage, pour enchaîner
         */
        public Energy store(String name, double capacity) {
            return store(name, capacity, item -> { });
        }
    }

    /** {@code envelopes[].hot_air}. */
    @Experimental
    public static final class EnvelopeHotAir {

        private final Map<String, Object> values;

        private EnvelopeHotAir(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code envelopes[].hot_air.command}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnvelopeHotAir command(String value) {
            values.put("command", Objects.requireNonNull(value, "command"));
            return this;
        }

        /**
         * {@code envelopes[].hot_air.cooling} : plus de 0 ; au plus 10000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnvelopeHotAir cooling(double value) {
            values.put("cooling", value);
            return this;
        }

        /**
         * {@code envelopes[].hot_air.heat} : plus de 0 ; au plus 10000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnvelopeHotAir heat(double value) {
            values.put("heat", value);
            return this;
        }

        /**
         * {@code envelopes[].hot_air.max_temperature} : plus de 0 ; au plus 10000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public EnvelopeHotAir maxTemperature(double value) {
            values.put("max_temperature", value);
            return this;
        }
    }

    /** {@code envelopes[]}. */
    @Experimental
    public static final class Envelope {

        private final Map<String, Object> values;

        private Envelope(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code envelopes[].gas_density} : au moins 0 ; au plus 10000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Envelope gasDensity(double value) {
            values.put("gas_density", value);
            return this;
        }

        /**
         * {@code envelopes[].hot_air}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Envelope hotAir(Consumer<EnvelopeHotAir> config) {
            Map<String, Object> nested = object(values, "hot_air");
            Objects.requireNonNull(config, "config").accept(new EnvelopeHotAir(nested));
            return this;
        }

        /**
         * {@code envelopes[].name} : déclare un nom (envelope).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Envelope name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code envelopes[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Envelope node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code envelopes[].volume} : plus de 0 ; au plus 1000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Envelope volume(double value) {
            values.put("volume", value);
            return this;
        }
    }

    /** {@code events.*}. */
    @Experimental
    public static final class Event {

        private final Map<String, Object> values;

        private Event(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code events.*.replicate} : parmi {@code all}, {@code occupants}, {@code none}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Event replicate(String value) {
            values.put("replicate", Objects.requireNonNull(value, "replicate"));
            return this;
        }
    }

    /** {@code initial_state.impacts[]}. */
    @Experimental
    public static final class InitialStateImpact {

        private final Map<String, Object> values;

        private InitialStateImpact(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code initial_state.impacts[].energy} : plus de 0 ; au plus 1000000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InitialStateImpact energy(double value) {
            values.put("energy", value);
            return this;
        }

        /**
         * {@code initial_state.impacts[].normal} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public InitialStateImpact normal(double... items) {
            values.put("normal", doubles(items));
            return this;
        }

        /**
         * {@code initial_state.impacts[].point} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public InitialStateImpact point(double... items) {
            values.put("point", doubles(items));
            return this;
        }
    }

    /** {@code initial_state}. */
    @Experimental
    public static final class InitialState {

        private final Map<String, Object> values;

        private InitialState(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code initial_state.impacts} : au moins 1 élément ; au plus 64 éléments.
         *
         * @param point le champ obligatoire {@code point}
         * @param normal le champ obligatoire {@code normal}
         * @param energy le champ obligatoire {@code energy}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public InitialState impact(double[] point, double[] normal, double energy, Consumer<InitialStateImpact> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("point", doubles(Objects.requireNonNull(point, "point")));
            item.put("normal", doubles(Objects.requireNonNull(normal, "normal")));
            item.put("energy", energy);
            Objects.requireNonNull(config, "config").accept(new InitialStateImpact(item));
            list(values, "impacts").add(item);
            return this;
        }

        /**
         * {@code initial_state.impacts} : au moins 1 élément ; au plus 64 éléments.
         *
         * @param point le champ obligatoire {@code point}
         * @param normal le champ obligatoire {@code normal}
         * @param energy le champ obligatoire {@code energy}
         * @return ce réglage, pour enchaîner
         */
        public InitialState impact(double[] point, double[] normal, double energy) {
            return impact(point, normal, energy, item -> { });
        }

        /**
         * {@code initial_state.parts}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InitialState part(String name, double value) {
            Map<String, Object> table = object(values, "parts");
            table.put(Objects.requireNonNull(name, "name"), value);
            return this;
        }
    }

    /** {@code interaction[].actions[].emit_event}. */
    @Experimental
    public static final class InteractionActionEmitEvent {

        private final Map<String, Object> values;

        private InteractionActionEmitEvent(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code interaction[].actions[].emit_event.event} : nom (event) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionEmitEvent event(String value) {
            values.put("event", Objects.requireNonNull(value, "event"));
            return this;
        }

        /**
         * {@code interaction[].actions[].emit_event.value}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionEmitEvent value(double value) {
            values.put("value", value);
            return this;
        }
    }

    /** {@code interaction[].actions[].refuel}. */
    @Experimental
    public static final class InteractionActionRefuel {

        private final Map<String, Object> values;

        private InteractionActionRefuel(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code interaction[].actions[].refuel.amount} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionRefuel amount(double value) {
            values.put("amount", value);
            return this;
        }

        /**
         * {@code interaction[].actions[].refuel.carrier}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionRefuel carrier(String value) {
            values.put("carrier", Objects.requireNonNull(value, "carrier"));
            return this;
        }

        /**
         * {@code interaction[].actions[].refuel.litres} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionRefuel litres(double value) {
            values.put("litres", value);
            return this;
        }

        /**
         * {@code interaction[].actions[].refuel.store} : nom (store) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionRefuel store(String value) {
            values.put("store", Objects.requireNonNull(value, "store"));
            return this;
        }
    }

    /** {@code interaction[].actions[].set_material_param}. */
    @Experimental
    public static final class InteractionActionSetMaterialParam {

        private final Map<String, Object> values;

        private InteractionActionSetMaterialParam(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code interaction[].actions[].set_material_param.node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionSetMaterialParam node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code interaction[].actions[].set_material_param.param} : parmi {@code emissive}, {@code color}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionSetMaterialParam param(String value) {
            values.put("param", Objects.requireNonNull(value, "param"));
            return this;
        }

        /**
         * {@code interaction[].actions[].set_material_param.value}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionSetMaterialParam value(boolean value) {
            values.put("value", value);
            return this;
        }

        /**
         * {@code interaction[].actions[].set_material_param.value}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionSetMaterialParam value(double value) {
            values.put("value", value);
            return this;
        }

        /**
         * {@code interaction[].actions[].set_material_param.value}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionSetMaterialParam value(String value) {
            values.put("value", value);
            return this;
        }

        /**
         * {@code interaction[].actions[].set_material_param.value}. Toute valeur de JSON, vérifiée par
         * {@link DefinitionDocument}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionSetMaterialParam value(Object value) {
            values.put("value", value);
            return this;
        }
    }

    /** {@code interaction[].actions[].set_wear}. */
    @Experimental
    public static final class InteractionActionSetWear {

        private final Map<String, Object> values;

        private InteractionActionSetWear(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code interaction[].actions[].set_wear.value} : au moins 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionSetWear value(double value) {
            values.put("value", value);
            return this;
        }

        /**
         * {@code interaction[].actions[].set_wear.wheel} : nom (wheel) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionSetWear wheel(String value) {
            values.put("wheel", Objects.requireNonNull(value, "wheel"));
            return this;
        }
    }

    /** {@code interaction[].actions[].swap_mesh}. */
    @Experimental
    public static final class InteractionActionSwapMesh {

        private final Map<String, Object> values;

        private InteractionActionSwapMesh(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code interaction[].actions[].swap_mesh.node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionSwapMesh node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code interaction[].actions[].swap_mesh.with} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionActionSwapMesh with(String value) {
            values.put("with", Objects.requireNonNull(value, "with"));
            return this;
        }
    }

    /** {@code interaction[].actions[]}. */
    @Experimental
    public static final class InteractionAction {

        private final Map<String, Object> values;

        private InteractionAction(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code interaction[].actions[].emit_event}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public InteractionAction emitEvent(Consumer<InteractionActionEmitEvent> config) {
            Map<String, Object> nested = object(values, "emit_event");
            Objects.requireNonNull(config, "config").accept(new InteractionActionEmitEvent(nested));
            return this;
        }

        /**
         * {@code interaction[].actions[].hide_node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionAction hideNode(String value) {
            values.put("hide_node", Objects.requireNonNull(value, "hide_node"));
            return this;
        }

        /**
         * {@code interaction[].actions[].refuel}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public InteractionAction refuel(Consumer<InteractionActionRefuel> config) {
            Map<String, Object> nested = object(values, "refuel");
            Objects.requireNonNull(config, "config").accept(new InteractionActionRefuel(nested));
            return this;
        }

        /**
         * {@code interaction[].actions[].set_material_param}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public InteractionAction setMaterialParam(Consumer<InteractionActionSetMaterialParam> config) {
            Map<String, Object> nested = object(values, "set_material_param");
            Objects.requireNonNull(config, "config").accept(new InteractionActionSetMaterialParam(nested));
            return this;
        }

        /**
         * {@code interaction[].actions[].set_wear}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public InteractionAction setWear(Consumer<InteractionActionSetWear> config) {
            Map<String, Object> nested = object(values, "set_wear");
            Objects.requireNonNull(config, "config").accept(new InteractionActionSetWear(nested));
            return this;
        }

        /**
         * {@code interaction[].actions[].show_node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public InteractionAction showNode(String value) {
            values.put("show_node", Objects.requireNonNull(value, "show_node"));
            return this;
        }

        /**
         * {@code interaction[].actions[].swap_mesh}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public InteractionAction swapMesh(Consumer<InteractionActionSwapMesh> config) {
            Map<String, Object> nested = object(values, "swap_mesh");
            Objects.requireNonNull(config, "config").accept(new InteractionActionSwapMesh(nested));
            return this;
        }
    }

    /** {@code interaction[]}. */
    @Experimental
    public static final class Interaction {

        private final Map<String, Object> values;

        private Interaction(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code interaction[].action}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction action(String value) {
            values.put("action", Objects.requireNonNull(value, "action"));
            return this;
        }

        /**
         * {@code interaction[].actions} : au moins 1 élément ; au plus 16 éléments.
         *
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public Interaction action(Consumer<InteractionAction> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            Objects.requireNonNull(config, "config").accept(new InteractionAction(item));
            list(values, "actions").add(item);
            return this;
        }

        /**
         * {@code interaction[].animation} : nom (animation) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction animation(String value) {
            values.put("animation", Objects.requireNonNull(value, "animation"));
            return this;
        }

        /**
         * {@code interaction[].distance} : au moins 0.1 ; au plus 16.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction distance(double value) {
            values.put("distance", value);
            return this;
        }

        /**
         * {@code interaction[].event} : nom (event) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction event(String value) {
            values.put("event", Objects.requireNonNull(value, "event"));
            return this;
        }

        /**
         * {@code interaction[].kinds} : au moins 1 élément ; au plus 5 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Interaction kinds(String... items) {
            values.put("kinds", texts(items));
            return this;
        }

        /**
         * {@code interaction[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code interaction[].parameters}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction parameter(String name, boolean value) {
            object(values, "parameters").put(Objects.requireNonNull(name, "name"), value);
            return this;
        }

        /**
         * {@code interaction[].parameters}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction parameter(String name, double value) {
            object(values, "parameters").put(Objects.requireNonNull(name, "name"), value);
            return this;
        }

        /**
         * {@code interaction[].parameters}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction parameter(String name, String value) {
            object(values, "parameters").put(Objects.requireNonNull(name, "name"), value);
            return this;
        }

        /**
         * {@code interaction[].parameters}. Toute valeur de JSON, vérifiée par {@link DefinitionDocument}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction parameter(String name, Object value) {
            object(values, "parameters").put(Objects.requireNonNull(name, "name"), value);
            return this;
        }

        /**
         * {@code interaction[].seat} : nom (seat) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction seat(String value) {
            values.put("seat", Objects.requireNonNull(value, "seat"));
            return this;
        }

        /**
         * {@code interaction[].socket} : nom (socket) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction socket(String value) {
            values.put("socket", Objects.requireNonNull(value, "socket"));
            return this;
        }

        /**
         * {@code interaction[].value}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction value(boolean value) {
            values.put("value", value);
            return this;
        }

        /**
         * {@code interaction[].value}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction value(double value) {
            values.put("value", value);
            return this;
        }

        /**
         * {@code interaction[].value}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction value(String value) {
            values.put("value", value);
            return this;
        }

        /**
         * {@code interaction[].value}. Toute valeur de JSON, vérifiée par {@link DefinitionDocument}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction value(Object value) {
            values.put("value", value);
            return this;
        }

        /**
         * {@code interaction[].variable} : nom (variable) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Interaction variable(String value) {
            values.put("variable", Objects.requireNonNull(value, "variable"));
            return this;
        }
    }

    /** {@code item}. */
    @Experimental
    public static final class Item {

        private final Map<String, Object> values;

        private Item(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code item.icon}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Item icon(String value) {
            values.put("icon", Objects.requireNonNull(value, "icon"));
            return this;
        }

        /**
         * {@code item.name}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Item name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }
    }

    /** {@code joints[].axes[]}. */
    @Experimental
    public static final class JointAxis {

        private final Map<String, Object> values;

        private JointAxis(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code joints[].axes[].limits} : 2 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public JointAxis limits(double... items) {
            values.put("limits", doubles(items));
            return this;
        }

        /**
         * {@code joints[].axes[].mode} : parmi {@code locked}, {@code free}, {@code limited}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointAxis mode(String value) {
            values.put("mode", Objects.requireNonNull(value, "mode"));
            return this;
        }
    }

    /** {@code joints[].break}. */
    @Experimental
    public static final class JointBreak {

        private final Map<String, Object> values;

        private JointBreak(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code joints[].break.energy} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointBreak energy(double value) {
            values.put("energy", value);
            return this;
        }

        /**
         * {@code joints[].break.force} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointBreak force(double value) {
            values.put("force", value);
            return this;
        }

        /**
         * {@code joints[].break.torque} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointBreak torque(double value) {
            values.put("torque", value);
            return this;
        }
    }

    /** {@code joints[].jam}. */
    @Experimental
    public static final class JointJam {

        private final Map<String, Object> values;

        private JointJam(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code joints[].jam.curve}.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public JointJam curve(double[]... rows) {
            values.put("curve", rows(rows));
            return this;
        }

        /**
         * {@code joints[].jam.friction} : au moins 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointJam friction(double value) {
            values.put("friction", value);
            return this;
        }
    }

    /** {@code joints[].motor.command.max_force}. */
    @Experimental
    public static final class JointMotorCommandMaxForce {

        private final Map<String, Object> values;

        private JointMotorCommandMaxForce(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code joints[].motor.command.max_force.offset}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointMotorCommandMaxForce offset(double value) {
            values.put("offset", value);
            return this;
        }

        /**
         * {@code joints[].motor.command.max_force.scale}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointMotorCommandMaxForce scale(double value) {
            values.put("scale", value);
            return this;
        }

        /**
         * {@code joints[].motor.command.max_force.source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointMotorCommandMaxForce source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code joints[].motor.command.speed}. */
    @Experimental
    public static final class JointMotorCommandSpeed {

        private final Map<String, Object> values;

        private JointMotorCommandSpeed(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code joints[].motor.command.speed.offset}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointMotorCommandSpeed offset(double value) {
            values.put("offset", value);
            return this;
        }

        /**
         * {@code joints[].motor.command.speed.scale}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointMotorCommandSpeed scale(double value) {
            values.put("scale", value);
            return this;
        }

        /**
         * {@code joints[].motor.command.speed.source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointMotorCommandSpeed source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code joints[].motor.command.target}. */
    @Experimental
    public static final class JointMotorCommandTarget {

        private final Map<String, Object> values;

        private JointMotorCommandTarget(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code joints[].motor.command.target.offset}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointMotorCommandTarget offset(double value) {
            values.put("offset", value);
            return this;
        }

        /**
         * {@code joints[].motor.command.target.scale}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointMotorCommandTarget scale(double value) {
            values.put("scale", value);
            return this;
        }

        /**
         * {@code joints[].motor.command.target.source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointMotorCommandTarget source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code joints[].motor.command}. */
    @Experimental
    public static final class JointMotorCommand {

        private final Map<String, Object> values;

        private JointMotorCommand(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code joints[].motor.command.max_force}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public JointMotorCommand maxForce(Consumer<JointMotorCommandMaxForce> config) {
            Map<String, Object> nested = object(values, "max_force");
            Objects.requireNonNull(config, "config").accept(new JointMotorCommandMaxForce(nested));
            return this;
        }

        /**
         * {@code joints[].motor.command.speed}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public JointMotorCommand speed(Consumer<JointMotorCommandSpeed> config) {
            Map<String, Object> nested = object(values, "speed");
            Objects.requireNonNull(config, "config").accept(new JointMotorCommandSpeed(nested));
            return this;
        }

        /**
         * {@code joints[].motor.command.target}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public JointMotorCommand target(Consumer<JointMotorCommandTarget> config) {
            Map<String, Object> nested = object(values, "target");
            Objects.requireNonNull(config, "config").accept(new JointMotorCommandTarget(nested));
            return this;
        }
    }

    /** {@code joints[].motor}. */
    @Experimental
    public static final class JointMotor {

        private final Map<String, Object> values;

        private JointMotor(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code joints[].motor.command}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public JointMotor command(Consumer<JointMotorCommand> config) {
            Map<String, Object> nested = object(values, "command");
            Objects.requireNonNull(config, "config").accept(new JointMotorCommand(nested));
            return this;
        }

        /**
         * {@code joints[].motor.damping} : au moins 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointMotor damping(double value) {
            values.put("damping", value);
            return this;
        }

        /**
         * {@code joints[].motor.max_force} : au moins 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointMotor maxForce(double value) {
            values.put("max_force", value);
            return this;
        }

        /**
         * {@code joints[].motor.max_speed} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointMotor maxSpeed(double value) {
            values.put("max_speed", value);
            return this;
        }

        /**
         * {@code joints[].motor.speed}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointMotor speed(double value) {
            values.put("speed", value);
            return this;
        }

        /**
         * {@code joints[].motor.stiffness} : au moins 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointMotor stiffness(double value) {
            values.put("stiffness", value);
            return this;
        }

        /**
         * {@code joints[].motor.target}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public JointMotor target(double value) {
            values.put("target", value);
            return this;
        }
    }

    /** {@code joints[]}. */
    @Experimental
    public static final class Joint {

        private final Map<String, Object> values;

        private Joint(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code joints[].a} : nom (body) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Joint a(String value) {
            values.put("a", Objects.requireNonNull(value, "a"));
            return this;
        }

        /**
         * {@code joints[].anchor} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Joint anchor(double... items) {
            values.put("anchor", doubles(items));
            return this;
        }

        /**
         * {@code joints[].axes} : 6 éléments.
         *
         * @param mode le champ obligatoire {@code mode}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public Joint axis(String mode, Consumer<JointAxis> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("mode", Objects.requireNonNull(mode, "mode"));
            Objects.requireNonNull(config, "config").accept(new JointAxis(item));
            list(values, "axes").add(item);
            return this;
        }

        /**
         * {@code joints[].axes} : 6 éléments.
         *
         * @param mode le champ obligatoire {@code mode}
         * @return ce réglage, pour enchaîner
         */
        public Joint axis(String mode) {
            return axis(mode, item -> { });
        }

        /**
         * {@code joints[].axis} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Joint axis(double... items) {
            values.put("axis", doubles(items));
            return this;
        }

        /**
         * {@code joints[].b_node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Joint bNode(String value) {
            values.put("b_node", Objects.requireNonNull(value, "b_node"));
            return this;
        }

        /**
         * {@code joints[].break}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Joint break_(Consumer<JointBreak> config) {
            Map<String, Object> nested = object(values, "break");
            Objects.requireNonNull(config, "config").accept(new JointBreak(nested));
            return this;
        }

        /**
         * {@code joints[].collide}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Joint collide(boolean value) {
            values.put("collide", value);
            return this;
        }

        /**
         * {@code joints[].damping} : au moins 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Joint damping(double value) {
            values.put("damping", value);
            return this;
        }

        /**
         * {@code joints[].friction} : au moins 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Joint friction(double value) {
            values.put("friction", value);
            return this;
        }

        /**
         * {@code joints[].jam}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Joint jam(Consumer<JointJam> config) {
            Map<String, Object> nested = object(values, "jam");
            Objects.requireNonNull(config, "config").accept(new JointJam(nested));
            return this;
        }

        /**
         * {@code joints[].limits} : 2 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Joint limits(double... items) {
            values.put("limits", doubles(items));
            return this;
        }

        /**
         * {@code joints[].max_length} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Joint maxLength(double value) {
            values.put("max_length", value);
            return this;
        }

        /**
         * {@code joints[].motor}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Joint motor(Consumer<JointMotor> config) {
            Map<String, Object> nested = object(values, "motor");
            Objects.requireNonNull(config, "config").accept(new JointMotor(nested));
            return this;
        }

        /**
         * {@code joints[].name} : déclare un nom (joint).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Joint name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code joints[].rest_length} : au moins 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Joint restLength(double value) {
            values.put("rest_length", value);
            return this;
        }

        /**
         * {@code joints[].stiffness} : au moins 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Joint stiffness(double value) {
            values.put("stiffness", value);
            return this;
        }

        /**
         * {@code joints[].type} : parmi {@code fixed}, {@code revolute}, {@code prismatic}, {@code spherical},
         * {@code generic}, {@code rope}, {@code spring}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Joint type(String value) {
            values.put("type", Objects.requireNonNull(value, "type"));
            return this;
        }
    }

    /** {@code loads[].command}. */
    @Experimental
    public static final class LoadCommand {

        private final Map<String, Object> values;

        private LoadCommand(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code loads[].command.offset}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public LoadCommand offset(double value) {
            values.put("offset", value);
            return this;
        }

        /**
         * {@code loads[].command.scale}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public LoadCommand scale(double value) {
            values.put("scale", value);
            return this;
        }

        /**
         * {@code loads[].command.source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public LoadCommand source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code loads[]}. */
    @Experimental
    public static final class Load {

        private final Map<String, Object> values;

        private Load(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code loads[].command}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Load command(Consumer<LoadCommand> config) {
            Map<String, Object> nested = object(values, "command");
            Objects.requireNonNull(config, "config").accept(new LoadCommand(nested));
            return this;
        }

        /**
         * {@code loads[].max_mass} : plus de 0 ; au plus 1000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Load maxMass(double value) {
            values.put("max_mass", value);
            return this;
        }

        /**
         * {@code loads[].name} : déclare un nom (load).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Load name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code loads[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Load node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code loads[].shift} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Load shift(double... items) {
            values.put("shift", doubles(items));
            return this;
        }

        /**
         * {@code loads[].size} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Load size(double... items) {
            values.put("size", doubles(items));
            return this;
        }
    }

    /** {@code migrations[].rename}. */
    @Experimental
    public static final class MigrationRename {

        private final Map<String, Object> values;

        private MigrationRename(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code migrations[].rename.ballasts}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename ballast(String name, String value) {
            Map<String, Object> table = object(values, "ballasts");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "ballasts"));
            return this;
        }

        /**
         * {@code migrations[].rename.bogies}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename bogie(String name, String value) {
            Map<String, Object> table = object(values, "bogies");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "bogies"));
            return this;
        }

        /**
         * {@code migrations[].rename.envelopes}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename envelope(String name, String value) {
            Map<String, Object> table = object(values, "envelopes");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "envelopes"));
            return this;
        }

        /**
         * {@code migrations[].rename.gaits}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename gait(String name, String value) {
            Map<String, Object> table = object(values, "gaits");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "gaits"));
            return this;
        }

        /**
         * {@code migrations[].rename.joints}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename joint(String name, String value) {
            Map<String, Object> table = object(values, "joints");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "joints"));
            return this;
        }

        /**
         * {@code migrations[].rename.legs}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename leg(String name, String value) {
            Map<String, Object> table = object(values, "legs");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "legs"));
            return this;
        }

        /**
         * {@code migrations[].rename.loads}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename load(String name, String value) {
            Map<String, Object> table = object(values, "loads");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "loads"));
            return this;
        }

        /**
         * {@code migrations[].rename.nodes}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename node(String name, String value) {
            Map<String, Object> table = object(values, "nodes");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "nodes"));
            return this;
        }

        /**
         * {@code migrations[].rename.parameters}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename parameter(String name, String value) {
            Map<String, Object> table = object(values, "parameters");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "parameters"));
            return this;
        }

        /**
         * {@code migrations[].rename.parts}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename part(String name, String value) {
            Map<String, Object> table = object(values, "parts");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "parts"));
            return this;
        }

        /**
         * {@code migrations[].rename.regions}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename region(String name, String value) {
            Map<String, Object> table = object(values, "regions");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "regions"));
            return this;
        }

        /**
         * {@code migrations[].rename.seats}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename seat(String name, String value) {
            Map<String, Object> table = object(values, "seats");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "seats"));
            return this;
        }

        /**
         * {@code migrations[].rename.sockets}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename socket(String name, String value) {
            Map<String, Object> table = object(values, "sockets");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "sockets"));
            return this;
        }

        /**
         * {@code migrations[].rename.stores}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename store(String name, String value) {
            Map<String, Object> table = object(values, "stores");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "stores"));
            return this;
        }

        /**
         * {@code migrations[].rename.surfaces}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename surface(String name, String value) {
            Map<String, Object> table = object(values, "surfaces");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "surfaces"));
            return this;
        }

        /**
         * {@code migrations[].rename.thrusters}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename thruster(String name, String value) {
            Map<String, Object> table = object(values, "thrusters");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "thrusters"));
            return this;
        }

        /**
         * {@code migrations[].rename.variables}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MigrationRename variable(String name, String value) {
            Map<String, Object> table = object(values, "variables");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "variables"));
            return this;
        }
    }

    /** {@code migrations[]}. */
    @Experimental
    public static final class Migration {

        private final Map<String, Object> values;

        private Migration(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code migrations[].from} : au moins 1 ; au plus 1000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Migration from(long value) {
            values.put("from", value);
            return this;
        }

        /**
         * {@code migrations[].rename}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Migration rename(Consumer<MigrationRename> config) {
            Map<String, Object> nested = object(values, "rename");
            Objects.requireNonNull(config, "config").accept(new MigrationRename(nested));
            return this;
        }
    }

    /** {@code moving_surfaces[].command}. */
    @Experimental
    public static final class MovingSurfaceCommand {

        private final Map<String, Object> values;

        private MovingSurfaceCommand(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code moving_surfaces[].command.offset}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MovingSurfaceCommand offset(double value) {
            values.put("offset", value);
            return this;
        }

        /**
         * {@code moving_surfaces[].command.scale}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MovingSurfaceCommand scale(double value) {
            values.put("scale", value);
            return this;
        }

        /**
         * {@code moving_surfaces[].command.source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MovingSurfaceCommand source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code moving_surfaces[]}. */
    @Experimental
    public static final class MovingSurface {

        private final Map<String, Object> values;

        private MovingSurface(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code moving_surfaces[].command}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public MovingSurface command(Consumer<MovingSurfaceCommand> config) {
            Map<String, Object> nested = object(values, "command");
            Objects.requireNonNull(config, "config").accept(new MovingSurfaceCommand(nested));
            return this;
        }

        /**
         * {@code moving_surfaces[].ground_contact}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MovingSurface groundContact(boolean value) {
            values.put("ground_contact", value);
            return this;
        }

        /**
         * {@code moving_surfaces[].max_angle} : plus de 0 ; au plus 1.5707963267948966.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MovingSurface maxAngle(double value) {
            values.put("max_angle", value);
            return this;
        }

        /**
         * {@code moving_surfaces[].name} : déclare un nom (moving_surface).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MovingSurface name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code moving_surfaces[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public MovingSurface node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code moving_surfaces[].velocity} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public MovingSurface velocity(double... items) {
            values.put("velocity", doubles(items));
            return this;
        }
    }

    /** {@code on_detach.*}. */
    @Experimental
    public static final class OnDetach {

        private final Map<String, Object> values;

        private OnDetach(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code on_detach.*.break_joint}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach breakJoint(boolean value) {
            values.put("break_joint", value);
            return this;
        }

        /**
         * {@code on_detach.*.break_joint}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach breakJoint(double value) {
            values.put("break_joint", value);
            return this;
        }

        /**
         * {@code on_detach.*.break_joint}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach breakJoint(String value) {
            values.put("break_joint", value);
            return this;
        }

        /**
         * {@code on_detach.*.break_joint}. Toute valeur de JSON, vérifiée par {@link DefinitionDocument}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach breakJoint(Object value) {
            values.put("break_joint", value);
            return this;
        }

        /**
         * {@code on_detach.*.detach_part}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach detachPart(boolean value) {
            values.put("detach_part", value);
            return this;
        }

        /**
         * {@code on_detach.*.detach_part}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach detachPart(double value) {
            values.put("detach_part", value);
            return this;
        }

        /**
         * {@code on_detach.*.detach_part}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach detachPart(String value) {
            values.put("detach_part", value);
            return this;
        }

        /**
         * {@code on_detach.*.detach_part}. Toute valeur de JSON, vérifiée par {@link DefinitionDocument}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach detachPart(Object value) {
            values.put("detach_part", value);
            return this;
        }

        /**
         * {@code on_detach.*.disable_seat}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach disableSeat(boolean value) {
            values.put("disable_seat", value);
            return this;
        }

        /**
         * {@code on_detach.*.disable_seat}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach disableSeat(double value) {
            values.put("disable_seat", value);
            return this;
        }

        /**
         * {@code on_detach.*.disable_seat}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach disableSeat(String value) {
            values.put("disable_seat", value);
            return this;
        }

        /**
         * {@code on_detach.*.disable_seat}. Toute valeur de JSON, vérifiée par {@link DefinitionDocument}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach disableSeat(Object value) {
            values.put("disable_seat", value);
            return this;
        }

        /**
         * {@code on_detach.*.emit_event}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach emitEvent(String value) {
            values.put("emit_event", Objects.requireNonNull(value, "emit_event"));
            return this;
        }

        /**
         * {@code on_detach.*.hide_node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach hideNode(String value) {
            values.put("hide_node", Objects.requireNonNull(value, "hide_node"));
            return this;
        }

        /**
         * {@code on_detach.*.jam_joint} : nom (joint) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach jamJoint(String value) {
            values.put("jam_joint", Objects.requireNonNull(value, "jam_joint"));
            return this;
        }

        /**
         * {@code on_detach.*.play_animation}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach playAnimation(boolean value) {
            values.put("play_animation", value);
            return this;
        }

        /**
         * {@code on_detach.*.play_animation}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach playAnimation(double value) {
            values.put("play_animation", value);
            return this;
        }

        /**
         * {@code on_detach.*.play_animation}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach playAnimation(String value) {
            values.put("play_animation", value);
            return this;
        }

        /**
         * {@code on_detach.*.play_animation}. Toute valeur de JSON, vérifiée par {@link DefinitionDocument}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach playAnimation(Object value) {
            values.put("play_animation", value);
            return this;
        }

        /**
         * {@code on_detach.*.set_material_param}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach setMaterialParam(boolean value) {
            values.put("set_material_param", value);
            return this;
        }

        /**
         * {@code on_detach.*.set_material_param}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach setMaterialParam(double value) {
            values.put("set_material_param", value);
            return this;
        }

        /**
         * {@code on_detach.*.set_material_param}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach setMaterialParam(String value) {
            values.put("set_material_param", value);
            return this;
        }

        /**
         * {@code on_detach.*.set_material_param}. Toute valeur de JSON, vérifiée par {@link DefinitionDocument}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach setMaterialParam(Object value) {
            values.put("set_material_param", value);
            return this;
        }

        /**
         * {@code on_detach.*.set_variable}.
         *
         * @param variable clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach setVariable(String variable, double value) {
            Map<String, Object> table = object(values, "set_variable");
            table.put(Objects.requireNonNull(variable, "variable"), value);
            return this;
        }

        /**
         * {@code on_detach.*.show_node}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach showNode(boolean value) {
            values.put("show_node", value);
            return this;
        }

        /**
         * {@code on_detach.*.show_node}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach showNode(double value) {
            values.put("show_node", value);
            return this;
        }

        /**
         * {@code on_detach.*.show_node}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach showNode(String value) {
            values.put("show_node", value);
            return this;
        }

        /**
         * {@code on_detach.*.show_node}. Toute valeur de JSON, vérifiée par {@link DefinitionDocument}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach showNode(Object value) {
            values.put("show_node", value);
            return this;
        }

        /**
         * {@code on_detach.*.spawn_debris}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach spawnDebris(String value) {
            values.put("spawn_debris", Objects.requireNonNull(value, "spawn_debris"));
            return this;
        }

        /**
         * {@code on_detach.*.swap_mesh} : nom (mesh) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnDetach swapMesh(String value) {
            values.put("swap_mesh", Objects.requireNonNull(value, "swap_mesh"));
            return this;
        }
    }

    /** {@code on_part_stage.*.set_material_param}. */
    @Experimental
    public static final class OnPartStageSetMaterialParam {

        private final Map<String, Object> values;

        private OnPartStageSetMaterialParam(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code on_part_stage.*.set_material_param.node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStageSetMaterialParam node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code on_part_stage.*.set_material_param.param} : parmi {@code emissive}, {@code color}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStageSetMaterialParam param(String value) {
            values.put("param", Objects.requireNonNull(value, "param"));
            return this;
        }

        /**
         * {@code on_part_stage.*.set_material_param.value}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStageSetMaterialParam value(boolean value) {
            values.put("value", value);
            return this;
        }

        /**
         * {@code on_part_stage.*.set_material_param.value}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStageSetMaterialParam value(double value) {
            values.put("value", value);
            return this;
        }

        /**
         * {@code on_part_stage.*.set_material_param.value}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStageSetMaterialParam value(String value) {
            values.put("value", value);
            return this;
        }

        /**
         * {@code on_part_stage.*.set_material_param.value}. Toute valeur de JSON, vérifiée par
         * {@link DefinitionDocument}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStageSetMaterialParam value(Object value) {
            values.put("value", value);
            return this;
        }
    }

    /** {@code on_part_stage.*.swap_mesh}. */
    @Experimental
    public static final class OnPartStageSwapMesh {

        private final Map<String, Object> values;

        private OnPartStageSwapMesh(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code on_part_stage.*.swap_mesh.node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStageSwapMesh node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code on_part_stage.*.swap_mesh.with} : {@code null} : aucun.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStageSwapMesh with(String value) {
            values.put("with", value);
            return this;
        }
    }

    /** {@code on_part_stage.*}. */
    @Experimental
    public static final class OnPartStage {

        private final Map<String, Object> values;

        private OnPartStage(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code on_part_stage.*.break_joint}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage breakJoint(boolean value) {
            values.put("break_joint", value);
            return this;
        }

        /**
         * {@code on_part_stage.*.break_joint}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage breakJoint(double value) {
            values.put("break_joint", value);
            return this;
        }

        /**
         * {@code on_part_stage.*.break_joint}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage breakJoint(String value) {
            values.put("break_joint", value);
            return this;
        }

        /**
         * {@code on_part_stage.*.break_joint}. Toute valeur de JSON, vérifiée par {@link DefinitionDocument}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage breakJoint(Object value) {
            values.put("break_joint", value);
            return this;
        }

        /**
         * {@code on_part_stage.*.detach_part}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage detachPart(boolean value) {
            values.put("detach_part", value);
            return this;
        }

        /**
         * {@code on_part_stage.*.detach_part}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage detachPart(double value) {
            values.put("detach_part", value);
            return this;
        }

        /**
         * {@code on_part_stage.*.detach_part}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage detachPart(String value) {
            values.put("detach_part", value);
            return this;
        }

        /**
         * {@code on_part_stage.*.detach_part}. Toute valeur de JSON, vérifiée par {@link DefinitionDocument}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage detachPart(Object value) {
            values.put("detach_part", value);
            return this;
        }

        /**
         * {@code on_part_stage.*.disable_seat} : nom (seat) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage disableSeat(String value) {
            values.put("disable_seat", Objects.requireNonNull(value, "disable_seat"));
            return this;
        }

        /**
         * {@code on_part_stage.*.emit_event}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage emitEvent(String value) {
            values.put("emit_event", Objects.requireNonNull(value, "emit_event"));
            return this;
        }

        /**
         * {@code on_part_stage.*.hide_node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage hideNode(String value) {
            values.put("hide_node", Objects.requireNonNull(value, "hide_node"));
            return this;
        }

        /**
         * {@code on_part_stage.*.jam_joint} : nom (joint) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage jamJoint(String value) {
            values.put("jam_joint", Objects.requireNonNull(value, "jam_joint"));
            return this;
        }

        /**
         * {@code on_part_stage.*.play_animation} : nom (animation) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage playAnimation(String value) {
            values.put("play_animation", Objects.requireNonNull(value, "play_animation"));
            return this;
        }

        /**
         * {@code on_part_stage.*.set_material_param}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage setMaterialParam(Consumer<OnPartStageSetMaterialParam> config) {
            Map<String, Object> nested = object(values, "set_material_param");
            Objects.requireNonNull(config, "config").accept(new OnPartStageSetMaterialParam(nested));
            return this;
        }

        /**
         * {@code on_part_stage.*.set_variable}.
         *
         * @param variable clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage setVariable(String variable, double value) {
            Map<String, Object> table = object(values, "set_variable");
            table.put(Objects.requireNonNull(variable, "variable"), value);
            return this;
        }

        /**
         * {@code on_part_stage.*.show_node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage showNode(String value) {
            values.put("show_node", Objects.requireNonNull(value, "show_node"));
            return this;
        }

        /**
         * {@code on_part_stage.*.spawn_debris}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage spawnDebris(boolean value) {
            values.put("spawn_debris", value);
            return this;
        }

        /**
         * {@code on_part_stage.*.spawn_debris}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage spawnDebris(double value) {
            values.put("spawn_debris", value);
            return this;
        }

        /**
         * {@code on_part_stage.*.spawn_debris}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage spawnDebris(String value) {
            values.put("spawn_debris", value);
            return this;
        }

        /**
         * {@code on_part_stage.*.spawn_debris}. Toute valeur de JSON, vérifiée par {@link DefinitionDocument}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage spawnDebris(Object value) {
            values.put("spawn_debris", value);
            return this;
        }

        /**
         * {@code on_part_stage.*.swap_mesh}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public OnPartStage swapMesh(Consumer<OnPartStageSwapMesh> config) {
            Map<String, Object> nested = object(values, "swap_mesh");
            Objects.requireNonNull(config, "config").accept(new OnPartStageSwapMesh(nested));
            return this;
        }
    }

    /** {@code particles[].collision_proxies[]}. */
    @Experimental
    public static final class ParticleCollisionProxy {

        private final Map<String, Object> values;

        private ParticleCollisionProxy(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code particles[].collision_proxies[].height}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public ParticleCollisionProxy height(double value) {
            values.put("height", value);
            return this;
        }

        /**
         * {@code particles[].collision_proxies[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public ParticleCollisionProxy node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code particles[].collision_proxies[].radius}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public ParticleCollisionProxy radius(double value) {
            values.put("radius", value);
            return this;
        }

        /**
         * {@code particles[].collision_proxies[].type}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public ParticleCollisionProxy type(String value) {
            values.put("type", Objects.requireNonNull(value, "type"));
            return this;
        }
    }

    /** {@code particles[].from}. */
    @Experimental
    public static final class ParticleFrom {

        private final Map<String, Object> values;

        private ParticleFrom(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code particles[].from.assembly}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public ParticleFrom assembly(String value) {
            values.put("assembly", Objects.requireNonNull(value, "assembly"));
            return this;
        }

        /**
         * {@code particles[].from.socket} : nom (socket) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public ParticleFrom socket(String value) {
            values.put("socket", Objects.requireNonNull(value, "socket"));
            return this;
        }
    }

    /** {@code particles[].to}. */
    @Experimental
    public static final class ParticleTo {

        private final Map<String, Object> values;

        private ParticleTo(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code particles[].to.attachment}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public ParticleTo attachment(String value) {
            values.put("attachment", Objects.requireNonNull(value, "attachment"));
            return this;
        }
    }

    /** {@code particles[]}. */
    @Experimental
    public static final class Particle {

        private final Map<String, Object> values;

        private Particle(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code particles[].anchors} : nom (node) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Particle anchors(String... items) {
            values.put("anchors", texts(items));
            return this;
        }

        /**
         * {@code particles[].authority} : parmi {@code visual}, {@code server_simple}, {@code server_full}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle authority(String value) {
            values.put("authority", Objects.requireNonNull(value, "authority"));
            return this;
        }

        /**
         * {@code particles[].bending}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle bending(double value) {
            values.put("bending", value);
            return this;
        }

        /**
         * {@code particles[].break_force}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle breakForce(double value) {
            values.put("break_force", value);
            return this;
        }

        /**
         * {@code particles[].collision_proxies}.
         *
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public Particle collisionProxy(Consumer<ParticleCollisionProxy> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            Objects.requireNonNull(config, "config").accept(new ParticleCollisionProxy(item));
            list(values, "collision_proxies").add(item);
            return this;
        }

        /**
         * {@code particles[].damping}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle damping(double value) {
            values.put("damping", value);
            return this;
        }

        /**
         * {@code particles[].from}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Particle from(Consumer<ParticleFrom> config) {
            Map<String, Object> nested = object(values, "from");
            Objects.requireNonNull(config, "config").accept(new ParticleFrom(nested));
            return this;
        }

        /**
         * {@code particles[].kind} : parmi {@code cloth}, {@code rope}, {@code cable}, {@code net}, {@code soft}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle kind(String value) {
            values.put("kind", Objects.requireNonNull(value, "kind"));
            return this;
        }

        /**
         * {@code particles[].mass_per_particle}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle massPerParticle(double value) {
            values.put("mass_per_particle", value);
            return this;
        }

        /**
         * {@code particles[].material}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle material(String value) {
            values.put("material", Objects.requireNonNull(value, "material"));
            return this;
        }

        /**
         * {@code particles[].max_distance_from_anchor}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle maxDistanceFromAnchor(double value) {
            values.put("max_distance_from_anchor", value);
            return this;
        }

        /**
         * {@code particles[].max_length}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle maxLength(double value) {
            values.put("max_length", value);
            return this;
        }

        /**
         * {@code particles[].mesh} : nom (mesh) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle mesh(String value) {
            values.put("mesh", Objects.requireNonNull(value, "mesh"));
            return this;
        }

        /**
         * {@code particles[].name} : déclare un nom (particles).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code particles[].radius}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle radius(double value) {
            values.put("radius", value);
            return this;
        }

        /**
         * {@code particles[].segments}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle segments(long value) {
            values.put("segments", value);
            return this;
        }

        /**
         * {@code particles[].self_collide}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle selfCollide(boolean value) {
            values.put("self_collide", value);
            return this;
        }

        /**
         * {@code particles[].server_segments}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle serverSegments(long value) {
            values.put("server_segments", value);
            return this;
        }

        /**
         * {@code particles[].stiffness}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle stiffness(double value) {
            values.put("stiffness", value);
            return this;
        }

        /**
         * {@code particles[].tear_threshold}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle tearThreshold(double value) {
            values.put("tear_threshold", value);
            return this;
        }

        /**
         * {@code particles[].to}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Particle to(Consumer<ParticleTo> config) {
            Map<String, Object> nested = object(values, "to");
            Objects.requireNonNull(config, "config").accept(new ParticleTo(nested));
            return this;
        }

        /**
         * {@code particles[].wind_influence}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Particle windInfluence(double value) {
            values.put("wind_influence", value);
            return this;
        }
    }

    /** {@code parts[].damage.entities}. */
    @Experimental
    public static final class PartDamageEntities {

        private final Map<String, Object> values;

        private PartDamageEntities(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code parts[].damage.entities.hurt}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PartDamageEntities hurt(boolean value) {
            values.put("hurt", value);
            return this;
        }

        /**
         * {@code parts[].damage.entities.multiplier} : au moins 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PartDamageEntities multiplier(double value) {
            values.put("multiplier", value);
            return this;
        }

        /**
         * {@code parts[].damage.entities.push}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PartDamageEntities push(boolean value) {
            values.put("push", value);
            return this;
        }
    }

    /** {@code parts[].damage.occupants}. */
    @Experimental
    public static final class PartDamageOccupants {

        private final Map<String, Object> values;

        private PartDamageOccupants(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code parts[].damage.occupants.multiplier} : au moins 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PartDamageOccupants multiplier(double value) {
            values.put("multiplier", value);
            return this;
        }

        /**
         * {@code parts[].damage.occupants.threshold_speed} : au moins 0 ; au plus 1000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PartDamageOccupants thresholdSpeed(double value) {
            values.put("threshold_speed", value);
            return this;
        }
    }

    /** {@code parts[].damage}. */
    @Experimental
    public static final class PartDamage {

        private final Map<String, Object> values;

        private PartDamage(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code parts[].damage.entities}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public PartDamage entities(Consumer<PartDamageEntities> config) {
            Map<String, Object> nested = object(values, "entities");
            Objects.requireNonNull(config, "config").accept(new PartDamageEntities(nested));
            return this;
        }

        /**
         * {@code parts[].damage.occupants}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public PartDamage occupants(Consumer<PartDamageOccupants> config) {
            Map<String, Object> nested = object(values, "occupants");
            Objects.requireNonNull(config, "config").accept(new PartDamageOccupants(nested));
            return this;
        }
    }

    /** {@code parts[].meshes}. */
    @Experimental
    public static final class PartMeshes {

        private final Map<String, Object> values;

        private PartMeshes(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code parts[].meshes.damaged} : {@code null} : aucun.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PartMeshes damaged(String value) {
            values.put("damaged", value);
            return this;
        }

        /**
         * {@code parts[].meshes.destroyed} : {@code null} : aucun.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PartMeshes destroyed(String value) {
            values.put("destroyed", value);
            return this;
        }

        /**
         * {@code parts[].meshes.intact} : {@code null} : aucun.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PartMeshes intact(String value) {
            values.put("intact", value);
            return this;
        }
    }

    /** {@code parts[].stages}. */
    @Experimental
    public static final class PartStages {

        private final Map<String, Object> values;

        private PartStages(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code parts[].stages.damaged} : au moins 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PartStages damaged(double value) {
            values.put("damaged", value);
            return this;
        }

        /**
         * {@code parts[].stages.heavy} : au moins 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PartStages heavy(double value) {
            values.put("heavy", value);
            return this;
        }

        /**
         * {@code parts[].stages.scratched} : au moins 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PartStages scratched(double value) {
            values.put("scratched", value);
            return this;
        }
    }

    /** {@code parts[]}. */
    @Experimental
    public static final class Part {

        private final Map<String, Object> values;

        private Part(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code parts[].collider_variants}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Part colliderVariant(String name, String value) {
            Map<String, Object> table = object(values, "collider_variants");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "collider_variants"));
            return this;
        }

        /**
         * {@code parts[].custom}.
         *
         * @param key clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Part custom(String key, boolean value) {
            object(values, "custom").put(Objects.requireNonNull(key, "key"), value);
            return this;
        }

        /**
         * {@code parts[].custom}.
         *
         * @param key clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Part custom(String key, double value) {
            object(values, "custom").put(Objects.requireNonNull(key, "key"), value);
            return this;
        }

        /**
         * {@code parts[].custom}.
         *
         * @param key clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Part custom(String key, String value) {
            object(values, "custom").put(Objects.requireNonNull(key, "key"), value);
            return this;
        }

        /**
         * {@code parts[].custom}. Toute valeur de JSON, vérifiée par {@link DefinitionDocument}.
         *
         * @param key clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Part custom(String key, Object value) {
            object(values, "custom").put(Objects.requireNonNull(key, "key"), value);
            return this;
        }

        /**
         * {@code parts[].damage}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Part damage(Consumer<PartDamage> config) {
            Map<String, Object> nested = object(values, "damage");
            Objects.requireNonNull(config, "config").accept(new PartDamage(nested));
            return this;
        }

        /**
         * {@code parts[].deform_regions} : nom (region) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Part deformRegions(String... items) {
            values.put("deform_regions", texts(items));
            return this;
        }

        /**
         * {@code parts[].detach_threshold} : au moins 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Part detachThreshold(double value) {
            values.put("detach_threshold", value);
            return this;
        }

        /**
         * {@code parts[].flags}.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Part flags(String... items) {
            values.put("flags", texts(items));
            return this;
        }

        /**
         * {@code parts[].health}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Part health(double value) {
            values.put("health", value);
            return this;
        }

        /**
         * {@code parts[].mass} : au moins 0.001 ; au plus 1000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Part mass(double value) {
            values.put("mass", value);
            return this;
        }

        /**
         * {@code parts[].material}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Part material(String value) {
            values.put("material", Objects.requireNonNull(value, "material"));
            return this;
        }

        /**
         * {@code parts[].meshes}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Part meshes(Consumer<PartMeshes> config) {
            Map<String, Object> nested = object(values, "meshes");
            Objects.requireNonNull(config, "config").accept(new PartMeshes(nested));
            return this;
        }

        /**
         * {@code parts[].name} : déclare un nom (part).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Part name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code parts[].propagation} : au moins 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Part propagation(double value) {
            values.put("propagation", value);
            return this;
        }

        /**
         * {@code parts[].repair_item}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Part repairItem(String value) {
            values.put("repair_item", Objects.requireNonNull(value, "repair_item"));
            return this;
        }

        /**
         * {@code parts[].root_node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Part rootNode(String value) {
            values.put("root_node", Objects.requireNonNull(value, "root_node"));
            return this;
        }

        /**
         * {@code parts[].stages}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Part stages(Consumer<PartStages> config) {
            Map<String, Object> nested = object(values, "stages");
            Objects.requireNonNull(config, "config").accept(new PartStages(nested));
            return this;
        }

        /**
         * {@code parts[].structural_capacity}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Part structuralCapacity(double value) {
            values.put("structural_capacity", value);
            return this;
        }
    }

    /** {@code physics}. */
    @Experimental
    public static final class Physics {

        private final Map<String, Object> values;

        private Physics(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code physics.angular_damping} : au moins 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Physics angularDamping(double value) {
            values.put("angular_damping", value);
            return this;
        }

        /**
         * {@code physics.ccd}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Physics ccd(boolean value) {
            values.put("ccd", value);
            return this;
        }

        /**
         * {@code physics.center_of_mass} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Physics centerOfMass(double... items) {
            values.put("center_of_mass", doubles(items));
            return this;
        }

        /**
         * {@code physics.collides_with}.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Physics collidesWith(String... items) {
            values.put("collides_with", texts(items));
            return this;
        }

        /**
         * {@code physics.collision_group} : parmi {@code world}, {@code assembly}, {@code part}, {@code debris},
         * {@code entity_proxy}, {@code sensor}, {@code particle}, {@code debug} ; ou un identifiant
         * {@code <ns>:<chemin>}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Physics collisionGroup(String value) {
            values.put("collision_group", Objects.requireNonNull(value, "collision_group"));
            return this;
        }

        /**
         * {@code physics.gravity_scale} : au moins -10 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Physics gravityScale(double value) {
            values.put("gravity_scale", value);
            return this;
        }

        /**
         * {@code physics.linear_damping} : au moins 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Physics linearDamping(double value) {
            values.put("linear_damping", value);
            return this;
        }

        /**
         * {@code physics.mass} : au moins 0.001 ; au plus 1000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Physics mass(double value) {
            values.put("mass", value);
            return this;
        }

        /**
         * {@code physics.max_speed} : plus de 0 ; au plus 299792458.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Physics maxSpeed(double value) {
            values.put("max_speed", value);
            return this;
        }

        /**
         * {@code physics.self_collision}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Physics selfCollision(boolean value) {
            values.put("self_collision", value);
            return this;
        }
    }

    /** {@code powertrain.differential}. */
    @Experimental
    public static final class PowertrainDifferential {

        private final Map<String, Object> values;

        private PowertrainDifferential(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code powertrain.differential.front_rear_split}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainDifferential frontRearSplit(double value) {
            values.put("front_rear_split", value);
            return this;
        }

        /**
         * {@code powertrain.differential.lock}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainDifferential lock(double value) {
            values.put("lock", value);
            return this;
        }

        /**
         * {@code powertrain.differential.type} : parmi {@code open}, {@code locked}, {@code limited_slip}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainDifferential type(String value) {
            values.put("type", Objects.requireNonNull(value, "type"));
            return this;
        }
    }

    /** {@code powertrain.electric_motors[].coupling}. */
    @Experimental
    public static final class PowertrainElectricMotorCoupling {

        private final Map<String, Object> values;

        private PowertrainElectricMotorCoupling(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code powertrain.electric_motors[].coupling.ratio} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainElectricMotorCoupling ratio(double value) {
            values.put("ratio", value);
            return this;
        }

        /**
         * {@code powertrain.electric_motors[].coupling.wheels} : nom (wheel) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public PowertrainElectricMotorCoupling wheels(String... items) {
            values.put("wheels", texts(items));
            return this;
        }
    }

    /** {@code powertrain.electric_motors[].regen}. */
    @Experimental
    public static final class PowertrainElectricMotorRegen {

        private final Map<String, Object> values;

        private PowertrainElectricMotorRegen(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code powertrain.electric_motors[].regen.brake}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainElectricMotorRegen brake(double value) {
            values.put("brake", value);
            return this;
        }

        /**
         * {@code powertrain.electric_motors[].regen.efficiency}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainElectricMotorRegen efficiency(double value) {
            values.put("efficiency", value);
            return this;
        }

        /**
         * {@code powertrain.electric_motors[].regen.lift_off}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainElectricMotorRegen liftOff(double value) {
            values.put("lift_off", value);
            return this;
        }
    }

    /** {@code powertrain.electric_motors[]}. */
    @Experimental
    public static final class PowertrainElectricMotor {

        private final Map<String, Object> values;

        private PowertrainElectricMotor(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code powertrain.electric_motors[].coupling}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public PowertrainElectricMotor coupling(Consumer<PowertrainElectricMotorCoupling> config) {
            Map<String, Object> nested = object(values, "coupling");
            Objects.requireNonNull(config, "config").accept(new PowertrainElectricMotorCoupling(nested));
            return this;
        }

        /**
         * {@code powertrain.electric_motors[].efficiency}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainElectricMotor efficiency(double value) {
            values.put("efficiency", value);
            return this;
        }

        /**
         * {@code powertrain.electric_motors[].max_rpm} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainElectricMotor maxRpm(double value) {
            values.put("max_rpm", value);
            return this;
        }

        /**
         * {@code powertrain.electric_motors[].name} : déclare un nom (motor).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainElectricMotor name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code powertrain.electric_motors[].regen}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public PowertrainElectricMotor regen(Consumer<PowertrainElectricMotorRegen> config) {
            Map<String, Object> nested = object(values, "regen");
            Objects.requireNonNull(config, "config").accept(new PowertrainElectricMotorRegen(nested));
            return this;
        }

        /**
         * {@code powertrain.electric_motors[].store} : nom (store) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainElectricMotor store(String value) {
            values.put("store", Objects.requireNonNull(value, "store"));
            return this;
        }

        /**
         * {@code powertrain.electric_motors[].torque_curve}.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public PowertrainElectricMotor torqueCurve(double[]... rows) {
            values.put("torque_curve", rows(rows));
            return this;
        }

        /**
         * {@code powertrain.electric_motors[].variable} : nom (variable) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainElectricMotor variable(String value) {
            values.put("variable", Objects.requireNonNull(value, "variable"));
            return this;
        }
    }

    /** {@code powertrain.engine.fuel}. */
    @Experimental
    public static final class PowertrainEngineFuel {

        private final Map<String, Object> values;

        private PowertrainEngineFuel(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code powertrain.engine.fuel.consumption}.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineFuel consumption(double[]... rows) {
            values.put("consumption", rows(rows));
            return this;
        }

        /**
         * {@code powertrain.engine.fuel.store} : nom (store) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineFuel store(String value) {
            values.put("store", Objects.requireNonNull(value, "store"));
            return this;
        }
    }

    /** {@code powertrain.engine.generator}. */
    @Experimental
    public static final class PowertrainEngineGenerator {

        private final Map<String, Object> values;

        private PowertrainEngineGenerator(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code powertrain.engine.generator.efficiency}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineGenerator efficiency(double value) {
            values.put("efficiency", value);
            return this;
        }

        /**
         * {@code powertrain.engine.generator.power_kw} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineGenerator powerKw(double value) {
            values.put("power_kw", value);
            return this;
        }

        /**
         * {@code powertrain.engine.generator.start_below}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineGenerator startBelow(double value) {
            values.put("start_below", value);
            return this;
        }

        /**
         * {@code powertrain.engine.generator.stop_above}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineGenerator stopAbove(double value) {
            values.put("stop_above", value);
            return this;
        }

        /**
         * {@code powertrain.engine.generator.store} : nom (store) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineGenerator store(String value) {
            values.put("store", Objects.requireNonNull(value, "store"));
            return this;
        }
    }

    /** {@code powertrain.engine.starter}. */
    @Experimental
    public static final class PowertrainEngineStarter {

        private final Map<String, Object> values;

        private PowertrainEngineStarter(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code powertrain.engine.starter.charge_rate}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineStarter chargeRate(double value) {
            values.put("charge_rate", value);
            return this;
        }

        /**
         * {@code powertrain.engine.starter.draw}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineStarter draw(double value) {
            values.put("draw", value);
            return this;
        }

        /**
         * {@code powertrain.engine.starter.store} : nom (store) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineStarter store(String value) {
            values.put("store", Objects.requireNonNull(value, "store"));
            return this;
        }

        /**
         * {@code powertrain.engine.starter.time}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineStarter time(double value) {
            values.put("time", value);
            return this;
        }

        /**
         * {@code powertrain.engine.starter.variable} : nom (variable) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineStarter variable(String value) {
            values.put("variable", Objects.requireNonNull(value, "variable"));
            return this;
        }
    }

    /** {@code powertrain.engine.thermal}. */
    @Experimental
    public static final class PowertrainEngineThermal {

        private final Map<String, Object> values;

        private PowertrainEngineThermal(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code powertrain.engine.thermal.airflow_cooling} : au moins 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineThermal airflowCooling(double value) {
            values.put("airflow_cooling", value);
            return this;
        }

        /**
         * {@code powertrain.engine.thermal.cooling} : plus de 0 ; au plus 10000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineThermal cooling(double value) {
            values.put("cooling", value);
            return this;
        }

        /**
         * {@code powertrain.engine.thermal.crank} : au plus 6 éléments.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineThermal crank(double[]... rows) {
            values.put("crank", rows(rows));
            return this;
        }

        /**
         * {@code powertrain.engine.thermal.heat} : au plus 6 éléments.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineThermal heat(double[]... rows) {
            values.put("heat", rows(rows));
            return this;
        }

        /**
         * {@code powertrain.engine.thermal.power} : au plus 6 éléments.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngineThermal power(double[]... rows) {
            values.put("power", rows(rows));
            return this;
        }
    }

    /** {@code powertrain.engine}. */
    @Experimental
    public static final class PowertrainEngine {

        private final Map<String, Object> values;

        private PowertrainEngine(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code powertrain.engine.braking_torque}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngine brakingTorque(double value) {
            values.put("braking_torque", value);
            return this;
        }

        /**
         * {@code powertrain.engine.fuel}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngine fuel(Consumer<PowertrainEngineFuel> config) {
            Map<String, Object> nested = object(values, "fuel");
            Objects.requireNonNull(config, "config").accept(new PowertrainEngineFuel(nested));
            return this;
        }

        /**
         * {@code powertrain.engine.generator}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngine generator(Consumer<PowertrainEngineGenerator> config) {
            Map<String, Object> nested = object(values, "generator");
            Objects.requireNonNull(config, "config").accept(new PowertrainEngineGenerator(nested));
            return this;
        }

        /**
         * {@code powertrain.engine.idle_rpm}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngine idleRpm(double value) {
            values.put("idle_rpm", value);
            return this;
        }

        /**
         * {@code powertrain.engine.inertia}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngine inertia(double value) {
            values.put("inertia", value);
            return this;
        }

        /**
         * {@code powertrain.engine.max_rpm}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngine maxRpm(double value) {
            values.put("max_rpm", value);
            return this;
        }

        /**
         * {@code powertrain.engine.starter}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngine starter(Consumer<PowertrainEngineStarter> config) {
            Map<String, Object> nested = object(values, "starter");
            Objects.requireNonNull(config, "config").accept(new PowertrainEngineStarter(nested));
            return this;
        }

        /**
         * {@code powertrain.engine.thermal}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngine thermal(Consumer<PowertrainEngineThermal> config) {
            Map<String, Object> nested = object(values, "thermal");
            Objects.requireNonNull(config, "config").accept(new PowertrainEngineThermal(nested));
            return this;
        }

        /**
         * {@code powertrain.engine.torque_curve}.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public PowertrainEngine torqueCurve(double[]... rows) {
            values.put("torque_curve", rows(rows));
            return this;
        }
    }

    /** {@code powertrain.traction_control}. */
    @Experimental
    public static final class PowertrainTractionControl {

        private final Map<String, Object> values;

        private PowertrainTractionControl(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code powertrain.traction_control.enabled}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainTractionControl enabled(boolean value) {
            values.put("enabled", value);
            return this;
        }

        /**
         * {@code powertrain.traction_control.slip_threshold}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainTractionControl slipThreshold(double value) {
            values.put("slip_threshold", value);
            return this;
        }
    }

    /** {@code powertrain.transmission}. */
    @Experimental
    public static final class PowertrainTransmission {

        private final Map<String, Object> values;

        private PowertrainTransmission(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code powertrain.transmission.auto_shift_down_rpm}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainTransmission autoShiftDownRpm(double value) {
            values.put("auto_shift_down_rpm", value);
            return this;
        }

        /**
         * {@code powertrain.transmission.auto_shift_up_rpm}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainTransmission autoShiftUpRpm(double value) {
            values.put("auto_shift_up_rpm", value);
            return this;
        }

        /**
         * {@code powertrain.transmission.efficiency}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainTransmission efficiency(double value) {
            values.put("efficiency", value);
            return this;
        }

        /**
         * {@code powertrain.transmission.final_drive}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainTransmission finalDrive(double value) {
            values.put("final_drive", value);
            return this;
        }

        /**
         * {@code powertrain.transmission.gears}.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public PowertrainTransmission gears(double... items) {
            values.put("gears", doubles(items));
            return this;
        }

        /**
         * {@code powertrain.transmission.shift_time}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainTransmission shiftTime(double value) {
            values.put("shift_time", value);
            return this;
        }

        /**
         * {@code powertrain.transmission.type}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PowertrainTransmission type(String value) {
            values.put("type", Objects.requireNonNull(value, "type"));
            return this;
        }
    }

    /** {@code powertrain}. */
    @Experimental
    public static final class Powertrain {

        private final Map<String, Object> values;

        private Powertrain(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code powertrain.differential}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Powertrain differential(Consumer<PowertrainDifferential> config) {
            Map<String, Object> nested = object(values, "differential");
            Objects.requireNonNull(config, "config").accept(new PowertrainDifferential(nested));
            return this;
        }

        /**
         * {@code powertrain.drive_wheels} : nom (wheel) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Powertrain driveWheels(String... items) {
            values.put("drive_wheels", texts(items));
            return this;
        }

        /**
         * {@code powertrain.electric_motors} : au moins 1 élément ; au plus 4 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param store le champ obligatoire {@code store}
         * @param maxRpm le champ obligatoire {@code max_rpm}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public Powertrain electricMotor(String name, String store, double maxRpm, Consumer<PowertrainElectricMotor> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", Objects.requireNonNull(name, "name"));
            item.put("store", Objects.requireNonNull(store, "store"));
            item.put("max_rpm", maxRpm);
            Objects.requireNonNull(config, "config").accept(new PowertrainElectricMotor(item));
            list(values, "electric_motors").add(item);
            return this;
        }

        /**
         * {@code powertrain.electric_motors} : au moins 1 élément ; au plus 4 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param store le champ obligatoire {@code store}
         * @param maxRpm le champ obligatoire {@code max_rpm}
         * @return ce réglage, pour enchaîner
         */
        public Powertrain electricMotor(String name, String store, double maxRpm) {
            return electricMotor(name, store, maxRpm, item -> { });
        }

        /**
         * {@code powertrain.engine}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Powertrain engine(Consumer<PowertrainEngine> config) {
            Map<String, Object> nested = object(values, "engine");
            Objects.requireNonNull(config, "config").accept(new PowertrainEngine(nested));
            return this;
        }

        /**
         * {@code powertrain.traction_control}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Powertrain tractionControl(Consumer<PowertrainTractionControl> config) {
            Map<String, Object> nested = object(values, "traction_control");
            Objects.requireNonNull(config, "config").accept(new PowertrainTractionControl(nested));
            return this;
        }

        /**
         * {@code powertrain.transmission}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Powertrain transmission(Consumer<PowertrainTransmission> config) {
            Map<String, Object> nested = object(values, "transmission");
            Objects.requireNonNull(config, "config").accept(new PowertrainTransmission(nested));
            return this;
        }
    }

    /** {@code procedural[]}. */
    @Experimental
    public static final class Procedural {

        private final Map<String, Object> values;

        private Procedural(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code procedural[].axis} : parmi {@code x}, {@code y}, {@code z}, {@code r}, {@code g}, {@code b}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Procedural axis(String value) {
            values.put("axis", Objects.requireNonNull(value, "axis"));
            return this;
        }

        /**
         * {@code procedural[].bone} : nom (bone) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Procedural bone(String value) {
            values.put("bone", Objects.requireNonNull(value, "bone"));
            return this;
        }

        /**
         * {@code procedural[].channel} : parmi {@code rotation}, {@code translation}, {@code visibility},
         * {@code emissive}, {@code color}, {@code texture_u}, {@code texture_v} ; ou un identifiant
         * {@code <ns>:<chemin>}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Procedural channel(String value) {
            values.put("channel", Objects.requireNonNull(value, "channel"));
            return this;
        }

        /**
         * {@code procedural[].clamp} : 2 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Procedural clamp(double... items) {
            values.put("clamp", doubles(items));
            return this;
        }

        /**
         * {@code procedural[].gate}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Procedural gate(String value) {
            values.put("gate", Objects.requireNonNull(value, "gate"));
            return this;
        }

        /**
         * {@code procedural[].map}.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public Procedural map(double[]... rows) {
            values.put("map", rows(rows));
            return this;
        }

        /**
         * {@code procedural[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Procedural node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code procedural[].period} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Procedural period(double value) {
            values.put("period", value);
            return this;
        }

        /**
         * {@code procedural[].scale}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Procedural scale(double value) {
            values.put("scale", value);
            return this;
        }

        /**
         * {@code procedural[].smoothing} : au moins 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Procedural smoothing(double value) {
            values.put("smoothing", value);
            return this;
        }

        /**
         * {@code procedural[].source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Procedural source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code propulsion.thrusters[].gimbal}. */
    @Experimental
    public static final class PropulsionThrusterGimbal {

        private final Map<String, Object> values;

        private PropulsionThrusterGimbal(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code propulsion.thrusters[].gimbal.axis} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterGimbal axis(double... items) {
            values.put("axis", doubles(items));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].gimbal.gain} : au moins -1 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterGimbal gain(double value) {
            values.put("gain", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].gimbal.input} : parmi {@code steer}, {@code yaw}, {@code pitch}, {@code roll}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterGimbal input(String value) {
            values.put("input", Objects.requireNonNull(value, "input"));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].gimbal.max_angle} : plus de 0 ; au plus 1.5707963267948966.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterGimbal maxAngle(double value) {
            values.put("max_angle", value);
            return this;
        }
    }

    /** {@code propulsion.thrusters[].intake}. */
    @Experimental
    public static final class PropulsionThrusterIntake {

        private final Map<String, Object> values;

        private PropulsionThrusterIntake(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code propulsion.thrusters[].intake.exhaust_speed} : au moins 0 ; au plus 200.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterIntake exhaustSpeed(double value) {
            values.put("exhaust_speed", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].intake.half_angle} : plus de 0 ; au plus 80.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterIntake halfAngle(double value) {
            values.put("half_angle", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].intake.length} : plus de 0 ; au plus 32.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterIntake length(double value) {
            values.put("length", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].intake.node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterIntake node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].intake.pull} : plus de 0 ; au plus 200.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterIntake pull(double value) {
            values.put("pull", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].intake.radius} : plus de 0 ; au plus 8.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterIntake radius(double value) {
            values.put("radius", value);
            return this;
        }
    }

    /** {@code propulsion.thrusters[].rotor.cyclic.pitch}. */
    @Experimental
    public static final class PropulsionThrusterRotorCyclicPitch {

        private final Map<String, Object> values;

        private PropulsionThrusterRotorCyclicPitch(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code propulsion.thrusters[].rotor.cyclic.pitch.gain} : au moins -8 ; au plus 8.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterRotorCyclicPitch gain(double value) {
            values.put("gain", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].rotor.cyclic.pitch.source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterRotorCyclicPitch source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code propulsion.thrusters[].rotor.cyclic.roll}. */
    @Experimental
    public static final class PropulsionThrusterRotorCyclicRoll {

        private final Map<String, Object> values;

        private PropulsionThrusterRotorCyclicRoll(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code propulsion.thrusters[].rotor.cyclic.roll.gain} : au moins -8 ; au plus 8.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterRotorCyclicRoll gain(double value) {
            values.put("gain", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].rotor.cyclic.roll.source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterRotorCyclicRoll source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code propulsion.thrusters[].rotor.cyclic}. */
    @Experimental
    public static final class PropulsionThrusterRotorCyclic {

        private final Map<String, Object> values;

        private PropulsionThrusterRotorCyclic(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code propulsion.thrusters[].rotor.cyclic.pitch}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterRotorCyclic pitch(Consumer<PropulsionThrusterRotorCyclicPitch> config) {
            Map<String, Object> nested = object(values, "pitch");
            Objects.requireNonNull(config, "config").accept(new PropulsionThrusterRotorCyclicPitch(nested));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].rotor.cyclic.roll}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterRotorCyclic roll(Consumer<PropulsionThrusterRotorCyclicRoll> config) {
            Map<String, Object> nested = object(values, "roll");
            Objects.requireNonNull(config, "config").accept(new PropulsionThrusterRotorCyclicRoll(nested));
            return this;
        }
    }

    /** {@code propulsion.thrusters[].rotor}. */
    @Experimental
    public static final class PropulsionThrusterRotor {

        private final Map<String, Object> values;

        private PropulsionThrusterRotor(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code propulsion.thrusters[].rotor.autorotation} : au moins 0 ; au plus 1000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterRotor autorotation(double value) {
            values.put("autorotation", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].rotor.cyclic}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterRotor cyclic(Consumer<PropulsionThrusterRotorCyclic> config) {
            Map<String, Object> nested = object(values, "cyclic");
            Objects.requireNonNull(config, "config").accept(new PropulsionThrusterRotorCyclic(nested));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].rotor.ground_effect} : au plus 6 éléments.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterRotor groundEffect(double[]... rows) {
            values.put("ground_effect", rows(rows));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].rotor.max_tilt} : au moins 0 ; au plus 45.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterRotor maxTilt(double value) {
            values.put("max_tilt", value);
            return this;
        }
    }

    /** {@code propulsion.thrusters[].thermal}. */
    @Experimental
    public static final class PropulsionThrusterThermal {

        private final Map<String, Object> values;

        private PropulsionThrusterThermal(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code propulsion.thrusters[].thermal.airflow_cooling} : au moins 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterThermal airflowCooling(double value) {
            values.put("airflow_cooling", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].thermal.cooling} : plus de 0 ; au plus 10000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterThermal cooling(double value) {
            values.put("cooling", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].thermal.heat} : au plus 6 éléments.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterThermal heat(double[]... rows) {
            values.put("heat", rows(rows));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].thermal.power} : au plus 6 éléments.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThrusterThermal power(double[]... rows) {
            values.put("power", rows(rows));
            return this;
        }
    }

    /** {@code propulsion.thrusters[]}. */
    @Experimental
    public static final class PropulsionThruster {

        private final Map<String, Object> values;

        private PropulsionThruster(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code propulsion.thrusters[].advance_speed} : au moins 0 ; au plus 1000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster advanceSpeed(double value) {
            values.put("advance_speed", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].axis} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster axis(double... items) {
            values.put("axis", doubles(items));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].command}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster command(String value) {
            values.put("command", Objects.requireNonNull(value, "command"));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].consumption}.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster consumption(double[]... rows) {
            values.put("consumption", rows(rows));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].diameter} : au moins 0 ; au plus 1000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster diameter(double value) {
            values.put("diameter", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].drive} : parmi {@code direct}, {@code shaft}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster drive(String value) {
            values.put("drive", Objects.requireNonNull(value, "drive"));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].gimbal}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster gimbal(Consumer<PropulsionThrusterGimbal> config) {
            Map<String, Object> nested = object(values, "gimbal");
            Objects.requireNonNull(config, "config").accept(new PropulsionThrusterGimbal(nested));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].inertia} : au moins 0 ; au plus 1000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster inertia(double value) {
            values.put("inertia", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].inlet_curve} : au plus 6 éléments.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster inletCurve(double[]... rows) {
            values.put("inlet_curve", rows(rows));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].intake}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster intake(Consumer<PropulsionThrusterIntake> config) {
            Map<String, Object> nested = object(values, "intake");
            Objects.requireNonNull(config, "config").accept(new PropulsionThrusterIntake(nested));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].max_thrust} : plus de 0 ; au plus 10000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster maxThrust(double value) {
            values.put("max_thrust", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].max_torque} : plus de 0 ; au plus 1000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster maxTorque(double value) {
            values.put("max_torque", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].medium} : parmi {@code any}, {@code water}, {@code air}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster medium(String value) {
            values.put("medium", Objects.requireNonNull(value, "medium"));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].name} : déclare un nom (thruster).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].reaction_torque} : au moins -1000000 ; au plus 1000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster reactionTorque(double value) {
            values.put("reaction_torque", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].response} : au moins 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster response(double value) {
            values.put("response", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].reverse} : au moins 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster reverse(double value) {
            values.put("reverse", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].rotor}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster rotor(Consumer<PropulsionThrusterRotor> config) {
            Map<String, Object> nested = object(values, "rotor");
            Objects.requireNonNull(config, "config").accept(new PropulsionThrusterRotor(nested));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].shaft_rpm} : plus de 0 ; au plus 100000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster shaftRpm(double value) {
            values.put("shaft_rpm", value);
            return this;
        }

        /**
         * {@code propulsion.thrusters[].store} : nom (store) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster store(String value) {
            values.put("store", Objects.requireNonNull(value, "store"));
            return this;
        }

        /**
         * {@code propulsion.thrusters[].thermal}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public PropulsionThruster thermal(Consumer<PropulsionThrusterThermal> config) {
            Map<String, Object> nested = object(values, "thermal");
            Objects.requireNonNull(config, "config").accept(new PropulsionThrusterThermal(nested));
            return this;
        }
    }

    /** {@code propulsion}. */
    @Experimental
    public static final class Propulsion {

        private final Map<String, Object> values;

        private Propulsion(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code propulsion.thrusters} : au moins 1 élément ; au plus 16 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param node le champ obligatoire {@code node}
         * @param drive le champ obligatoire {@code drive}
         * @param maxThrust le champ obligatoire {@code max_thrust}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public Propulsion thruster(String name, String node, String drive, double maxThrust, Consumer<PropulsionThruster> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", Objects.requireNonNull(name, "name"));
            item.put("node", Objects.requireNonNull(node, "node"));
            item.put("drive", Objects.requireNonNull(drive, "drive"));
            item.put("max_thrust", maxThrust);
            Objects.requireNonNull(config, "config").accept(new PropulsionThruster(item));
            list(values, "thrusters").add(item);
            return this;
        }

        /**
         * {@code propulsion.thrusters} : au moins 1 élément ; au plus 16 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param node le champ obligatoire {@code node}
         * @param drive le champ obligatoire {@code drive}
         * @param maxThrust le champ obligatoire {@code max_thrust}
         * @return ce réglage, pour enchaîner
         */
        public Propulsion thruster(String name, String node, String drive, double maxThrust) {
            return thruster(name, node, drive, maxThrust, item -> { });
        }
    }

    /** {@code rail_switches[]}. */
    @Experimental
    public static final class RailSwitch {

        private final Map<String, Object> values;

        private RailSwitch(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code rail_switches[].branches} : au moins 2 éléments ; au plus 8 éléments ; nom (rail_track) dans le
         * modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public RailSwitch branches(String... items) {
            values.put("branches", texts(items));
            return this;
        }

        /**
         * {@code rail_switches[].command}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public RailSwitch command(String value) {
            values.put("command", Objects.requireNonNull(value, "command"));
            return this;
        }

        /**
         * {@code rail_switches[].end} : parmi {@code start}, {@code end}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public RailSwitch end(String value) {
            values.put("end", Objects.requireNonNull(value, "end"));
            return this;
        }

        /**
         * {@code rail_switches[].name} : déclare un nom (rail_switch).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public RailSwitch name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code rail_switches[].track} : nom (rail_track) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public RailSwitch track(String value) {
            values.put("track", Objects.requireNonNull(value, "track"));
            return this;
        }
    }

    /** {@code rail_tracks[].sections[]}. */
    @Experimental
    public static final class RailTrackSection {

        private final Map<String, Object> values;

        private RailTrackSection(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code rail_tracks[].sections[].command}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public RailTrackSection command(String value) {
            values.put("command", Objects.requireNonNull(value, "command"));
            return this;
        }

        /**
         * {@code rail_tracks[].sections[].force} : plus de 0 ; au plus 10000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public RailTrackSection force(double value) {
            values.put("force", value);
            return this;
        }

        /**
         * {@code rail_tracks[].sections[].from} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public RailTrackSection from(String value) {
            values.put("from", Objects.requireNonNull(value, "from"));
            return this;
        }

        /**
         * {@code rail_tracks[].sections[].kind} : parmi {@code lift}, {@code brake}, {@code station}, {@code boost}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public RailTrackSection kind(String value) {
            values.put("kind", Objects.requireNonNull(value, "kind"));
            return this;
        }

        /**
         * {@code rail_tracks[].sections[].name} : déclare un nom (rail_section).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public RailTrackSection name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code rail_tracks[].sections[].speed} : au moins 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public RailTrackSection speed(double value) {
            values.put("speed", value);
            return this;
        }

        /**
         * {@code rail_tracks[].sections[].to} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public RailTrackSection to(String value) {
            values.put("to", Objects.requireNonNull(value, "to"));
            return this;
        }
    }

    /** {@code rail_tracks[]}. */
    @Experimental
    public static final class RailTrack {

        private final Map<String, Object> values;

        private RailTrack(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code rail_tracks[].closed}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public RailTrack closed(boolean value) {
            values.put("closed", value);
            return this;
        }

        /**
         * {@code rail_tracks[].name} : déclare un nom (rail_track).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public RailTrack name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code rail_tracks[].points} : au moins 2 éléments ; au plus 4097 éléments ; nom (node) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public RailTrack points(String... items) {
            values.put("points", texts(items));
            return this;
        }

        /**
         * {@code rail_tracks[].sections} : au moins 1 élément ; au plus 32 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param from le champ obligatoire {@code from}
         * @param to le champ obligatoire {@code to}
         * @param kind le champ obligatoire {@code kind}
         * @param speed le champ obligatoire {@code speed}
         * @param force le champ obligatoire {@code force}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public RailTrack section(String name, String from, String to, String kind, double speed, double force, Consumer<RailTrackSection> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", Objects.requireNonNull(name, "name"));
            item.put("from", Objects.requireNonNull(from, "from"));
            item.put("to", Objects.requireNonNull(to, "to"));
            item.put("kind", Objects.requireNonNull(kind, "kind"));
            item.put("speed", speed);
            item.put("force", force);
            Objects.requireNonNull(config, "config").accept(new RailTrackSection(item));
            list(values, "sections").add(item);
            return this;
        }

        /**
         * {@code rail_tracks[].sections} : au moins 1 élément ; au plus 32 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param from le champ obligatoire {@code from}
         * @param to le champ obligatoire {@code to}
         * @param kind le champ obligatoire {@code kind}
         * @param speed le champ obligatoire {@code speed}
         * @param force le champ obligatoire {@code force}
         * @return ce réglage, pour enchaîner
         */
        public RailTrack section(String name, String from, String to, String kind, double speed, double force) {
            return section(name, from, to, kind, speed, force, item -> { });
        }
    }

    /** {@code render}. */
    @Experimental
    public static final class Render {

        private final Map<String, Object> values;

        private Render(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code render.decals}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Render decals(boolean value) {
            values.put("decals", value);
            return this;
        }

        /**
         * {@code render.detail_nodes} : nom (node) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Render detailNodes(String... items) {
            values.put("detail_nodes", texts(items));
            return this;
        }

        /**
         * {@code render.lod_bias} : au moins -2 ; au plus 3.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Render lodBias(long value) {
            values.put("lod_bias", value);
            return this;
        }

        /**
         * {@code render.max_distance}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Render maxDistance(double value) {
            values.put("max_distance", value);
            return this;
        }

        /**
         * {@code render.shadow} : parmi {@code map}, {@code contact}, {@code none}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Render shadow(String value) {
            values.put("shadow", Objects.requireNonNull(value, "shadow"));
            return this;
        }

        /**
         * {@code render.water_mask_nodes} : nom (node) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Render waterMaskNodes(String... items) {
            values.put("water_mask_nodes", texts(items));
            return this;
        }
    }

    /** {@code seats[].axes[]}. */
    @Experimental
    public static final class SeatAxis {

        private final Map<String, Object> values;

        private SeatAxis(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code seats[].axes[].detents} : au plus 16 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis detents(double... items) {
            values.put("detents", doubles(items));
            return this;
        }

        /**
         * {@code seats[].axes[].down} : au moins 1 ; au plus 16.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis down(long value) {
            values.put("down", value);
            return this;
        }

        /**
         * {@code seats[].axes[].label}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis label(String value) {
            values.put("label", Objects.requireNonNull(value, "label"));
            return this;
        }

        /**
         * {@code seats[].axes[].max} : au moins -1 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis max(double value) {
            values.put("max", value);
            return this;
        }

        /**
         * {@code seats[].axes[].min} : au moins -1 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis min(double value) {
            values.put("min", value);
            return this;
        }

        /**
         * {@code seats[].axes[].mode} : parmi {@code direct}, {@code progressive}, {@code return}, {@code trim}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis mode(String value) {
            values.put("mode", Objects.requireNonNull(value, "mode"));
            return this;
        }

        /**
         * {@code seats[].axes[].name} : déclare un nom (axis).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code seats[].axes[].neutral} : au moins -1 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis neutral(double value) {
            values.put("neutral", value);
            return this;
        }

        /**
         * {@code seats[].axes[].rate} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis rate(double value) {
            values.put("rate", value);
            return this;
        }

        /**
         * {@code seats[].axes[].reset} : au moins 1 ; au plus 16.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis reset(long value) {
            values.put("reset", value);
            return this;
        }

        /**
         * {@code seats[].axes[].return_rate} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis returnRate(double value) {
            values.put("return_rate", value);
            return this;
        }

        /**
         * {@code seats[].axes[].sensitivity} : au moins -1 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis sensitivity(double value) {
            values.put("sensitivity", value);
            return this;
        }

        /**
         * {@code seats[].axes[].source} : parmi {@code mouse_x}, {@code mouse_y}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }

        /**
         * {@code seats[].axes[].target} : parmi {@code throttle}, {@code brake}, {@code steer}, {@code clutch},
         * {@code handbrake}, {@code pitch}, {@code roll}, {@code yaw}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis target(String value) {
            values.put("target", Objects.requireNonNull(value, "target"));
            return this;
        }

        /**
         * {@code seats[].axes[].up} : au moins 1 ; au plus 16.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis up(long value) {
            values.put("up", value);
            return this;
        }

        /**
         * {@code seats[].axes[].variable} : nom (variable) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatAxis variable(String value) {
            values.put("variable", Objects.requireNonNull(value, "variable"));
            return this;
        }
    }

    /** {@code seats[].bindings[]}. */
    @Experimental
    public static final class SeatBinding {

        private final Map<String, Object> values;

        private SeatBinding(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code seats[].bindings[].command} : au moins 1 ; au plus 16.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatBinding command(long value) {
            values.put("command", value);
            return this;
        }

        /**
         * {@code seats[].bindings[].label}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatBinding label(String value) {
            values.put("label", Objects.requireNonNull(value, "label"));
            return this;
        }

        /**
         * {@code seats[].bindings[].mode} : parmi {@code toggle}, {@code hold}, {@code press}, {@code cycle}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatBinding mode(String value) {
            values.put("mode", Objects.requireNonNull(value, "mode"));
            return this;
        }

        /**
         * {@code seats[].bindings[].values}.
         *
         * @param items les valeurs, dans l'ordre ; toute valeur de JSON
         * @return ce réglage, pour enchaîner
         */
        public SeatBinding values(Object... items) {
            values.put("values", new ArrayList<>(Arrays.asList(items)));
            return this;
        }

        /**
         * {@code seats[].bindings[].variable} : nom (variable) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatBinding variable(String value) {
            values.put("variable", Objects.requireNonNull(value, "variable"));
            return this;
        }
    }

    /** {@code seats[].exit_when}. */
    @Experimental
    public static final class SeatExitWhen {

        private final Map<String, Object> values;

        private SeatExitWhen(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code seats[].exit_when.max}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatExitWhen max(double value) {
            values.put("max", value);
            return this;
        }

        /**
         * {@code seats[].exit_when.message}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatExitWhen message(String value) {
            values.put("message", Objects.requireNonNull(value, "message"));
            return this;
        }

        /**
         * {@code seats[].exit_when.min}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatExitWhen min(double value) {
            values.put("min", value);
            return this;
        }

        /**
         * {@code seats[].exit_when.variable} : nom (variable) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatExitWhen variable(String value) {
            values.put("variable", Objects.requireNonNull(value, "variable"));
            return this;
        }
    }

    /** {@code seats[].mouse.aim.pitch}. */
    @Experimental
    public static final class SeatMouseAimPitch {

        private final Map<String, Object> values;

        private SeatMouseAimPitch(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code seats[].mouse.aim.pitch.damping} : au moins 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimPitch damping(double value) {
            values.put("damping", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.pitch.gain} : plus de 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimPitch gain(double value) {
            values.put("gain", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.pitch.limit} : plus de 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimPitch limit(double value) {
            values.put("limit", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.pitch.max_rate} : plus de 0 ; au plus 720.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimPitch maxRate(double value) {
            values.put("max_rate", value);
            return this;
        }
    }

    /** {@code seats[].mouse.aim.roll}. */
    @Experimental
    public static final class SeatMouseAimRoll {

        private final Map<String, Object> values;

        private SeatMouseAimRoll(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code seats[].mouse.aim.roll.bank_gain} : plus de 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimRoll bankGain(double value) {
            values.put("bank_gain", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.roll.damping} : au moins 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimRoll damping(double value) {
            values.put("damping", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.roll.gain} : plus de 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimRoll gain(double value) {
            values.put("gain", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.roll.limit} : plus de 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimRoll limit(double value) {
            values.put("limit", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.roll.max_bank} : plus de 0 ; au plus 90.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimRoll maxBank(double value) {
            values.put("max_bank", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.roll.max_rate} : plus de 0 ; au plus 720.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimRoll maxRate(double value) {
            values.put("max_rate", value);
            return this;
        }
    }

    /** {@code seats[].mouse.aim.steer}. */
    @Experimental
    public static final class SeatMouseAimSteer {

        private final Map<String, Object> values;

        private SeatMouseAimSteer(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code seats[].mouse.aim.steer.damping} : au moins 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimSteer damping(double value) {
            values.put("damping", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.steer.gain} : plus de 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimSteer gain(double value) {
            values.put("gain", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.steer.limit} : plus de 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimSteer limit(double value) {
            values.put("limit", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.steer.max_rate} : plus de 0 ; au plus 720.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimSteer maxRate(double value) {
            values.put("max_rate", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.steer.reverse} : parmi {@code invert}, {@code keep}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimSteer reverse(String value) {
            values.put("reverse", Objects.requireNonNull(value, "reverse"));
            return this;
        }
    }

    /** {@code seats[].mouse.aim.yaw}. */
    @Experimental
    public static final class SeatMouseAimYaw {

        private final Map<String, Object> values;

        private SeatMouseAimYaw(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code seats[].mouse.aim.yaw.damping} : au moins 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimYaw damping(double value) {
            values.put("damping", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.yaw.gain} : plus de 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimYaw gain(double value) {
            values.put("gain", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.yaw.limit} : plus de 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimYaw limit(double value) {
            values.put("limit", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.yaw.max_rate} : plus de 0 ; au plus 720.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAimYaw maxRate(double value) {
            values.put("max_rate", value);
            return this;
        }
    }

    /** {@code seats[].mouse.aim}. */
    @Experimental
    public static final class SeatMouseAim {

        private final Map<String, Object> values;

        private SeatMouseAim(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code seats[].mouse.aim.min_speed} : au moins 0 ; au plus 1000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAim minSpeed(double value) {
            values.put("min_speed", value);
            return this;
        }

        /**
         * {@code seats[].mouse.aim.pitch}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAim pitch(Consumer<SeatMouseAimPitch> config) {
            Map<String, Object> nested = object(values, "pitch");
            Objects.requireNonNull(config, "config").accept(new SeatMouseAimPitch(nested));
            return this;
        }

        /**
         * {@code seats[].mouse.aim.pointer} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAim pointer(String value) {
            values.put("pointer", Objects.requireNonNull(value, "pointer"));
            return this;
        }

        /**
         * {@code seats[].mouse.aim.roll}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAim roll(Consumer<SeatMouseAimRoll> config) {
            Map<String, Object> nested = object(values, "roll");
            Objects.requireNonNull(config, "config").accept(new SeatMouseAimRoll(nested));
            return this;
        }

        /**
         * {@code seats[].mouse.aim.steer}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAim steer(Consumer<SeatMouseAimSteer> config) {
            Map<String, Object> nested = object(values, "steer");
            Objects.requireNonNull(config, "config").accept(new SeatMouseAimSteer(nested));
            return this;
        }

        /**
         * {@code seats[].mouse.aim.yaw}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseAim yaw(Consumer<SeatMouseAimYaw> config) {
            Map<String, Object> nested = object(values, "yaw");
            Objects.requireNonNull(config, "config").accept(new SeatMouseAimYaw(nested));
            return this;
        }
    }

    /** {@code seats[].mouse.stick}. */
    @Experimental
    public static final class SeatMouseStick {

        private final Map<String, Object> values;

        private SeatMouseStick(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code seats[].mouse.stick.return_rate} : plus de 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseStick returnRate(double value) {
            values.put("return_rate", value);
            return this;
        }

        /**
         * {@code seats[].mouse.stick.sensitivity} : plus de 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseStick sensitivity(double value) {
            values.put("sensitivity", value);
            return this;
        }

        /**
         * {@code seats[].mouse.stick.x} : parmi {@code pitch}, {@code yaw}, {@code roll}, {@code steer}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseStick x(String value) {
            values.put("x", Objects.requireNonNull(value, "x"));
            return this;
        }

        /**
         * {@code seats[].mouse.stick.y} : parmi {@code pitch}, {@code yaw}, {@code roll}, {@code steer}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouseStick y(String value) {
            values.put("y", Objects.requireNonNull(value, "y"));
            return this;
        }
    }

    /** {@code seats[].mouse}. */
    @Experimental
    public static final class SeatMouse {

        private final Map<String, Object> values;

        private SeatMouse(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code seats[].mouse.aim}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public SeatMouse aim(Consumer<SeatMouseAim> config) {
            Map<String, Object> nested = object(values, "aim");
            Objects.requireNonNull(config, "config").accept(new SeatMouseAim(nested));
            return this;
        }

        /**
         * {@code seats[].mouse.modes} : au moins 1 élément ; au plus 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public SeatMouse modes(String... items) {
            values.put("modes", texts(items));
            return this;
        }

        /**
         * {@code seats[].mouse.reticle}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatMouse reticle(boolean value) {
            values.put("reticle", value);
            return this;
        }

        /**
         * {@code seats[].mouse.stick}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public SeatMouse stick(Consumer<SeatMouseStick> config) {
            Map<String, Object> nested = object(values, "stick");
            Objects.requireNonNull(config, "config").accept(new SeatMouseStick(nested));
            return this;
        }
    }

    /** {@code seats[].occupant.poses[]}. */
    @Experimental
    public static final class SeatOccupantPoseChoice {

        private final Map<String, Object> values;

        private SeatOccupantPoseChoice(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code seats[].occupant.poses[].lean} : au moins -60 ; au plus 60.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatOccupantPoseChoice lean(double value) {
            values.put("lean", value);
            return this;
        }

        /**
         * {@code seats[].occupant.poses[].pose} : parmi {@code sit}, {@code stand}, {@code ride}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatOccupantPoseChoice pose(String value) {
            values.put("pose", Objects.requireNonNull(value, "pose"));
            return this;
        }
    }

    /** {@code seats[].occupant}. */
    @Experimental
    public static final class SeatOccupant {

        private final Map<String, Object> values;

        private SeatOccupant(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code seats[].occupant.eye} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public SeatOccupant eye(double... items) {
            values.put("eye", doubles(items));
            return this;
        }

        /**
         * {@code seats[].occupant.pose} : parmi {@code sit}, {@code stand}, {@code ride}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatOccupant pose(String value) {
            values.put("pose", Objects.requireNonNull(value, "pose"));
            return this;
        }

        /**
         * {@code seats[].occupant.pose_variable} : nom (variable) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatOccupant poseVariable(String value) {
            values.put("pose_variable", Objects.requireNonNull(value, "pose_variable"));
            return this;
        }

        /**
         * {@code seats[].occupant.poses} : au moins 1 élément ; au plus 8 éléments.
         *
         * @param pose le champ obligatoire {@code pose}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public SeatOccupant poseChoice(String pose, Consumer<SeatOccupantPoseChoice> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("pose", Objects.requireNonNull(pose, "pose"));
            Objects.requireNonNull(config, "config").accept(new SeatOccupantPoseChoice(item));
            list(values, "poses").add(item);
            return this;
        }

        /**
         * {@code seats[].occupant.poses} : au moins 1 élément ; au plus 8 éléments.
         *
         * @param pose le champ obligatoire {@code pose}
         * @return ce réglage, pour enchaîner
         */
        public SeatOccupant poseChoice(String pose) {
            return poseChoice(pose, item -> { });
        }

        /**
         * {@code seats[].occupant.scale} : au moins 0.25 ; au plus 4.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SeatOccupant scale(double value) {
            values.put("scale", value);
            return this;
        }
    }

    /** {@code seats[]}. */
    @Experimental
    public static final class Seat {

        private final Map<String, Object> values;

        private Seat(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code seats[].axes} : au plus 16 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param mode le champ obligatoire {@code mode}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public Seat axis(String name, String mode, Consumer<SeatAxis> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", Objects.requireNonNull(name, "name"));
            item.put("mode", Objects.requireNonNull(mode, "mode"));
            Objects.requireNonNull(config, "config").accept(new SeatAxis(item));
            list(values, "axes").add(item);
            return this;
        }

        /**
         * {@code seats[].axes} : au plus 16 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param mode le champ obligatoire {@code mode}
         * @return ce réglage, pour enchaîner
         */
        public Seat axis(String name, String mode) {
            return axis(name, mode, item -> { });
        }

        /**
         * {@code seats[].bindings} : au plus 16 éléments.
         *
         * @param command le champ obligatoire {@code command}
         * @param variable le champ obligatoire {@code variable}
         * @param mode le champ obligatoire {@code mode}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public Seat binding(long command, String variable, String mode, Consumer<SeatBinding> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("command", command);
            item.put("variable", Objects.requireNonNull(variable, "variable"));
            item.put("mode", Objects.requireNonNull(mode, "mode"));
            Objects.requireNonNull(config, "config").accept(new SeatBinding(item));
            list(values, "bindings").add(item);
            return this;
        }

        /**
         * {@code seats[].bindings} : au plus 16 éléments.
         *
         * @param command le champ obligatoire {@code command}
         * @param variable le champ obligatoire {@code variable}
         * @param mode le champ obligatoire {@code mode}
         * @return ce réglage, pour enchaîner
         */
        public Seat binding(long command, String variable, String mode) {
            return binding(command, variable, mode, item -> { });
        }

        /**
         * {@code seats[].buttons} : au plus 32 éléments ; nom (node) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Seat buttons(String... items) {
            values.put("buttons", texts(items));
            return this;
        }

        /**
         * {@code seats[].controls}.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Seat controls(String... items) {
            values.put("controls", texts(items));
            return this;
        }

        /**
         * {@code seats[].exit_offsets}.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public Seat exitOffsets(double[]... rows) {
            values.put("exit_offsets", rows(rows));
            return this;
        }

        /**
         * {@code seats[].exit_when}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Seat exitWhen(Consumer<SeatExitWhen> config) {
            Map<String, Object> nested = object(values, "exit_when");
            Objects.requireNonNull(config, "config").accept(new SeatExitWhen(nested));
            return this;
        }

        /**
         * {@code seats[].look}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Seat look(boolean value) {
            values.put("look", value);
            return this;
        }

        /**
         * {@code seats[].mouse}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Seat mouse(Consumer<SeatMouse> config) {
            Map<String, Object> nested = object(values, "mouse");
            Objects.requireNonNull(config, "config").accept(new SeatMouse(nested));
            return this;
        }

        /**
         * {@code seats[].name} : déclare un nom (seat).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Seat name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code seats[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Seat node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code seats[].occupant}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Seat occupant(Consumer<SeatOccupant> config) {
            Map<String, Object> nested = object(values, "occupant");
            Objects.requireNonNull(config, "config").accept(new SeatOccupant(nested));
            return this;
        }

        /**
         * {@code seats[].role} : parmi {@code driver}, {@code passenger}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Seat role(String value) {
            values.put("role", Objects.requireNonNull(value, "role"));
            return this;
        }

        /**
         * {@code seats[].sealed}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Seat sealed_(boolean value) {
            values.put("sealed", value);
            return this;
        }
    }

    /** {@code sensors[]}. */
    @Experimental
    public static final class Sensor {

        private final Map<String, Object> values;

        private Sensor(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code sensors[].name} : déclare un nom (sensor).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Sensor name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code sensors[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Sensor node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code sensors[].radius} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Sensor radius(double value) {
            values.put("radius", value);
            return this;
        }

        /**
         * {@code sensors[].replicate} : parmi {@code all}, {@code occupants}, {@code none}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Sensor replicate(String value) {
            values.put("replicate", Objects.requireNonNull(value, "replicate"));
            return this;
        }

        /**
         * {@code sensors[].shape} : parmi {@code box}, {@code sphere}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Sensor shape(String value) {
            values.put("shape", Objects.requireNonNull(value, "shape"));
            return this;
        }

        /**
         * {@code sensors[].size} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Sensor size(double... items) {
            values.put("size", doubles(items));
            return this;
        }
    }

    /** {@code sockets[].hitch}. */
    @Experimental
    public static final class SocketHitch {

        private final Map<String, Object> values;

        private SocketHitch(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code sockets[].hitch.cone} : au moins 0 ; au plus 180.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SocketHitch cone(double value) {
            values.put("cone", value);
            return this;
        }
    }

    /** {@code sockets[].magnet}. */
    @Experimental
    public static final class SocketMagnet {

        private final Map<String, Object> values;

        private SocketMagnet(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code sockets[].magnet.variable} : nom (variable) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SocketMagnet variable(String value) {
            values.put("variable", Objects.requireNonNull(value, "variable"));
            return this;
        }
    }

    /** {@code sockets[].rope}. */
    @Experimental
    public static final class SocketRope {

        private final Map<String, Object> values;

        private SocketRope(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code sockets[].rope.length} : au moins 0.1 ; au plus 256.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SocketRope length(double value) {
            values.put("length", value);
            return this;
        }
    }

    /** {@code sockets[].transfer}. */
    @Experimental
    public static final class SocketTransfer {

        private final Map<String, Object> values;

        private SocketTransfer(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code sockets[].transfer.damage} : au moins 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SocketTransfer damage(double value) {
            values.put("damage", value);
            return this;
        }

        /**
         * {@code sockets[].transfer.power}.
         *
         * @param name clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SocketTransfer power(String name, String value) {
            Map<String, Object> table = object(values, "power");
            table.put(Objects.requireNonNull(name, "name"), Objects.requireNonNull(value, "power"));
            return this;
        }
    }

    /** {@code sockets[].winch}. */
    @Experimental
    public static final class SocketWinch {

        private final Map<String, Object> values;

        private SocketWinch(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code sockets[].winch.max_length} : au moins 0.1 ; au plus 256.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SocketWinch maxLength(double value) {
            values.put("max_length", value);
            return this;
        }

        /**
         * {@code sockets[].winch.min_length} : au moins 0.1 ; au plus 256.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SocketWinch minLength(double value) {
            values.put("min_length", value);
            return this;
        }

        /**
         * {@code sockets[].winch.speed} : au moins 0 ; au plus 20.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SocketWinch speed(double value) {
            values.put("speed", value);
            return this;
        }

        /**
         * {@code sockets[].winch.variable} : nom (variable) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public SocketWinch variable(String value) {
            values.put("variable", Objects.requireNonNull(value, "variable"));
            return this;
        }
    }

    /** {@code sockets[]}. */
    @Experimental
    public static final class Socket {

        private final Map<String, Object> values;

        private Socket(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code sockets[].accepts} : au moins 1 élément ; au plus 5 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Socket accepts(String... items) {
            values.put("accepts", texts(items));
            return this;
        }

        /**
         * {@code sockets[].anchor}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Socket anchor(boolean value) {
            values.put("anchor", value);
            return this;
        }

        /**
         * {@code sockets[].hitch}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Socket hitch(Consumer<SocketHitch> config) {
            Map<String, Object> nested = object(values, "hitch");
            Objects.requireNonNull(config, "config").accept(new SocketHitch(nested));
            return this;
        }

        /**
         * {@code sockets[].magnet}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Socket magnet(Consumer<SocketMagnet> config) {
            Map<String, Object> nested = object(values, "magnet");
            Objects.requireNonNull(config, "config").accept(new SocketMagnet(nested));
            return this;
        }

        /**
         * {@code sockets[].mates} : au plus 16 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Socket mates(String... items) {
            values.put("mates", texts(items));
            return this;
        }

        /**
         * {@code sockets[].max_force} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Socket maxForce(double value) {
            values.put("max_force", value);
            return this;
        }

        /**
         * {@code sockets[].max_torque} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Socket maxTorque(double value) {
            values.put("max_torque", value);
            return this;
        }

        /**
         * {@code sockets[].misalignment} : au moins 0.001 ; au plus 16.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Socket misalignment(double value) {
            values.put("misalignment", value);
            return this;
        }

        /**
         * {@code sockets[].name} : déclare un nom (socket).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Socket name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code sockets[].node} : nom (socket_node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Socket node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code sockets[].rope}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Socket rope(Consumer<SocketRope> config) {
            Map<String, Object> nested = object(values, "rope");
            Objects.requireNonNull(config, "config").accept(new SocketRope(nested));
            return this;
        }

        /**
         * {@code sockets[].tag}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Socket tag(String value) {
            values.put("tag", Objects.requireNonNull(value, "tag"));
            return this;
        }

        /**
         * {@code sockets[].transfer}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Socket transfer(Consumer<SocketTransfer> config) {
            Map<String, Object> nested = object(values, "transfer");
            Objects.requireNonNull(config, "config").accept(new SocketTransfer(nested));
            return this;
        }

        /**
         * {@code sockets[].winch}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Socket winch(Consumer<SocketWinch> config) {
            Map<String, Object> nested = object(values, "winch");
            Objects.requireNonNull(config, "config").accept(new SocketWinch(nested));
            return this;
        }
    }

    /** {@code steering}. */
    @Experimental
    public static final class Steering {

        private final Map<String, Object> values;

        private Steering(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code steering.ackermann}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Steering ackermann(double value) {
            values.put("ackermann", value);
            return this;
        }

        /**
         * {@code steering.max_angle}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Steering maxAngle(double value) {
            values.put("max_angle", value);
            return this;
        }

        /**
         * {@code steering.return_speed}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Steering returnSpeed(double value) {
            values.put("return_speed", value);
            return this;
        }

        /**
         * {@code steering.speed}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Steering speed(double value) {
            values.put("speed", value);
            return this;
        }

        /**
         * {@code steering.speed_sensitivity}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Steering speedSensitivity(double value) {
            values.put("speed_sensitivity", value);
            return this;
        }

        /**
         * {@code steering.steered_wheels} : nom (wheel) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Steering steeredWheels(String... items) {
            values.put("steered_wheels", texts(items));
            return this;
        }
    }

    /** {@code structural_links[]}. */
    @Experimental
    public static final class StructuralLink {

        private final Map<String, Object> values;

        private StructuralLink(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code structural_links[].a} : nom (part) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public StructuralLink a(String value) {
            values.put("a", Objects.requireNonNull(value, "a"));
            return this;
        }

        /**
         * {@code structural_links[].b} : nom (part) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public StructuralLink b(String value) {
            values.put("b", Objects.requireNonNull(value, "b"));
            return this;
        }

        /**
         * {@code structural_links[].capacity} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public StructuralLink capacity(double value) {
            values.put("capacity", value);
            return this;
        }

        /**
         * {@code structural_links[].flags}.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public StructuralLink flags(String... items) {
            values.put("flags", texts(items));
            return this;
        }

        /**
         * {@code structural_links[].joint} : nom (joint) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public StructuralLink joint(String value) {
            values.put("joint", Objects.requireNonNull(value, "joint"));
            return this;
        }

        /**
         * {@code structural_links[].kind} : parmi {@code weld}, {@code bolt}, {@code hinge}, {@code glue},
         * {@code organic}, {@code snap}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public StructuralLink kind(String value) {
            values.put("kind", Objects.requireNonNull(value, "kind"));
            return this;
        }

        /**
         * {@code structural_links[].name} : déclare un nom (link).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public StructuralLink name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code structural_links[].propagation} : au moins 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public StructuralLink propagation(double value) {
            values.put("propagation", value);
            return this;
        }

        /**
         * {@code structural_links[].shear} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public StructuralLink shear(double value) {
            values.put("shear", value);
            return this;
        }

        /**
         * {@code structural_links[].tensile} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public StructuralLink tensile(double value) {
            values.put("tensile", value);
            return this;
        }

        /**
         * {@code structural_links[].torque} : plus de 0.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public StructuralLink torque(double value) {
            values.put("torque", value);
            return this;
        }
    }

    /** {@code tuning.modifiers.*}. */
    @Experimental
    public static final class TuningModifier {

        private final Map<String, Object> values;

        private TuningModifier(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code tuning.modifiers.*.operation} : parmi {@code add}, {@code multiply_base}, {@code multiply_total}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public TuningModifier operation(String value) {
            values.put("operation", Objects.requireNonNull(value, "operation"));
            return this;
        }

        /**
         * {@code tuning.modifiers.*.parameter}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public TuningModifier parameter(String value) {
            values.put("parameter", Objects.requireNonNull(value, "parameter"));
            return this;
        }

        /**
         * {@code tuning.modifiers.*.scale}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public TuningModifier scale(double value) {
            values.put("scale", value);
            return this;
        }

        /**
         * {@code tuning.modifiers.*.values}.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public TuningModifier values(double... items) {
            values.put("values", doubles(items));
            return this;
        }

        /**
         * {@code tuning.modifiers.*.variable} : nom (variable) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public TuningModifier variable(String value) {
            values.put("variable", Objects.requireNonNull(value, "variable"));
            return this;
        }
    }

    /** {@code tuning.ranges.*}. */
    @Experimental
    public static final class TuningRange {

        private final Map<String, Object> values;

        private TuningRange(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code tuning.ranges.*.max}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public TuningRange max(double value) {
            values.put("max", value);
            return this;
        }

        /**
         * {@code tuning.ranges.*.min}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public TuningRange min(double value) {
            values.put("min", value);
            return this;
        }
    }

    /** {@code tuning}. */
    @Experimental
    public static final class Tuning {

        private final Map<String, Object> values;

        private Tuning(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code tuning.modifiers}.
         *
         * @param name clé de la table
         * @param parameter le champ obligatoire {@code parameter}
         * @param operation le champ obligatoire {@code operation}
         * @param variable le champ obligatoire {@code variable}
         * @param config règle l'élément ; rappelée avec les mêmes clés, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Tuning modifier(String name, String parameter, String operation, String variable, Consumer<TuningModifier> config) {
            Map<String, Object> item = path(values, "modifiers", name);
            item.put("parameter", Objects.requireNonNull(parameter, "parameter"));
            item.put("operation", Objects.requireNonNull(operation, "operation"));
            item.put("variable", Objects.requireNonNull(variable, "variable"));
            Objects.requireNonNull(config, "config").accept(new TuningModifier(item));
            return this;
        }

        /**
         * {@code tuning.modifiers}.
         *
         * @param name clé de la table
         * @param parameter le champ obligatoire {@code parameter}
         * @param operation le champ obligatoire {@code operation}
         * @param variable le champ obligatoire {@code variable}
         * @return ce réglage, pour enchaîner
         */
        public Tuning modifier(String name, String parameter, String operation, String variable) {
            return modifier(name, parameter, operation, variable, item -> { });
        }

        /**
         * {@code tuning.ranges}.
         *
         * @param parameter clé de la table
         * @param config règle l'élément ; rappelée avec les mêmes clés, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Tuning range(String parameter, Consumer<TuningRange> config) {
            Map<String, Object> item = path(values, "ranges", parameter);
            Objects.requireNonNull(config, "config").accept(new TuningRange(item));
            return this;
        }

        /**
         * {@code tuning.ranges}.
         *
         * @param parameter clé de la table
         * @return ce réglage, pour enchaîner
         */
        public Tuning range(String parameter) {
            return range(parameter, item -> { });
        }
    }

    /** {@code variables.*}. */
    @Experimental
    public static final class Variable {

        private final Map<String, Object> values;

        private Variable(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code variables.*.default}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Variable default_(boolean value) {
            values.put("default", value);
            return this;
        }

        /**
         * {@code variables.*.default}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Variable default_(double value) {
            values.put("default", value);
            return this;
        }

        /**
         * {@code variables.*.default}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Variable default_(String value) {
            values.put("default", value);
            return this;
        }

        /**
         * {@code variables.*.default}. Toute valeur de JSON, vérifiée par {@link DefinitionDocument}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Variable default_(Object value) {
            values.put("default", value);
            return this;
        }

        /**
         * {@code variables.*.max}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Variable max(double value) {
            values.put("max", value);
            return this;
        }

        /**
         * {@code variables.*.min}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Variable min(double value) {
            values.put("min", value);
            return this;
        }

        /**
         * {@code variables.*.persist}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Variable persist(boolean value) {
            values.put("persist", value);
            return this;
        }

        /**
         * {@code variables.*.replicate} : parmi {@code all}, {@code driver}, {@code none}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Variable replicate(String value) {
            values.put("replicate", Objects.requireNonNull(value, "replicate"));
            return this;
        }

        /**
         * {@code variables.*.scope} : parmi {@code assembly}, {@code seat}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Variable scope(String value) {
            values.put("scope", Objects.requireNonNull(value, "scope"));
            return this;
        }

        /**
         * {@code variables.*.type} : parmi {@code bool}, {@code int}, {@code float}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Variable type(String value) {
            values.put("type", Objects.requireNonNull(value, "type"));
            return this;
        }

        /**
         * {@code variables.*.write} : parmi {@code driver}, {@code seat}, {@code none}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Variable write(String value) {
            values.put("write", Objects.requireNonNull(value, "write"));
            return this;
        }
    }

    /** {@code vehicle.balance}. */
    @Experimental
    public static final class VehicleBalance {

        private final Map<String, Object> values;

        private VehicleBalance(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.balance.damping} : au moins 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleBalance damping(double value) {
            values.put("damping", value);
            return this;
        }

        /**
         * {@code vehicle.balance.fall_angle} : plus de 0 ; au plus 1.5707963267948966.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleBalance fallAngle(double value) {
            values.put("fall_angle", value);
            return this;
        }

        /**
         * {@code vehicle.balance.max_lean} : plus de 0 ; au plus 1.4.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleBalance maxLean(double value) {
            values.put("max_lean", value);
            return this;
        }

        /**
         * {@code vehicle.balance.max_torque} : au moins 0 ; au plus 1000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleBalance maxTorque(double value) {
            values.put("max_torque", value);
            return this;
        }

        /**
         * {@code vehicle.balance.parked} : parmi {@code upright}, {@code free}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleBalance parked(String value) {
            values.put("parked", Objects.requireNonNull(value, "parked"));
            return this;
        }

        /**
         * {@code vehicle.balance.response} : plus de 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleBalance response(double value) {
            values.put("response", value);
            return this;
        }

        /**
         * {@code vehicle.balance.rest_speed} : au moins 0 ; au plus 50.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleBalance restSpeed(double value) {
            values.put("rest_speed", value);
            return this;
        }

        /**
         * {@code vehicle.balance.rider_pitch_torque} : au moins 0 ; au plus 1000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleBalance riderPitchTorque(double value) {
            values.put("rider_pitch_torque", value);
            return this;
        }
    }

    /** {@code vehicle.legs.balance}. */
    @Experimental
    public static final class VehicleLegsBalance {

        private final Map<String, Object> values;

        private VehicleLegsBalance(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.legs.balance.damping} : au moins 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsBalance damping(double value) {
            values.put("damping", value);
            return this;
        }

        /**
         * {@code vehicle.legs.balance.fall_angle} : plus de 0 ; au plus 1.5707963267948966.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsBalance fallAngle(double value) {
            values.put("fall_angle", value);
            return this;
        }

        /**
         * {@code vehicle.legs.balance.max_torque} : au moins 0 ; au plus 1000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsBalance maxTorque(double value) {
            values.put("max_torque", value);
            return this;
        }

        /**
         * {@code vehicle.legs.balance.response} : plus de 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsBalance response(double value) {
            values.put("response", value);
            return this;
        }
    }

    /** {@code vehicle.legs.command.forward}. */
    @Experimental
    public static final class VehicleLegsCommandForward {

        private final Map<String, Object> values;

        private VehicleLegsCommandForward(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.legs.command.forward.offset}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommandForward offset(double value) {
            values.put("offset", value);
            return this;
        }

        /**
         * {@code vehicle.legs.command.forward.scale}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommandForward scale(double value) {
            values.put("scale", value);
            return this;
        }

        /**
         * {@code vehicle.legs.command.forward.source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommandForward source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code vehicle.legs.command.gait}. */
    @Experimental
    public static final class VehicleLegsCommandGait {

        private final Map<String, Object> values;

        private VehicleLegsCommandGait(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.legs.command.gait.offset}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommandGait offset(double value) {
            values.put("offset", value);
            return this;
        }

        /**
         * {@code vehicle.legs.command.gait.scale}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommandGait scale(double value) {
            values.put("scale", value);
            return this;
        }

        /**
         * {@code vehicle.legs.command.gait.source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommandGait source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code vehicle.legs.command.height}. */
    @Experimental
    public static final class VehicleLegsCommandHeight {

        private final Map<String, Object> values;

        private VehicleLegsCommandHeight(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.legs.command.height.offset}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommandHeight offset(double value) {
            values.put("offset", value);
            return this;
        }

        /**
         * {@code vehicle.legs.command.height.scale}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommandHeight scale(double value) {
            values.put("scale", value);
            return this;
        }

        /**
         * {@code vehicle.legs.command.height.source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommandHeight source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code vehicle.legs.command.strafe}. */
    @Experimental
    public static final class VehicleLegsCommandStrafe {

        private final Map<String, Object> values;

        private VehicleLegsCommandStrafe(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.legs.command.strafe.offset}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommandStrafe offset(double value) {
            values.put("offset", value);
            return this;
        }

        /**
         * {@code vehicle.legs.command.strafe.scale}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommandStrafe scale(double value) {
            values.put("scale", value);
            return this;
        }

        /**
         * {@code vehicle.legs.command.strafe.source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommandStrafe source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code vehicle.legs.command.turn}. */
    @Experimental
    public static final class VehicleLegsCommandTurn {

        private final Map<String, Object> values;

        private VehicleLegsCommandTurn(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.legs.command.turn.offset}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommandTurn offset(double value) {
            values.put("offset", value);
            return this;
        }

        /**
         * {@code vehicle.legs.command.turn.scale}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommandTurn scale(double value) {
            values.put("scale", value);
            return this;
        }

        /**
         * {@code vehicle.legs.command.turn.source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommandTurn source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code vehicle.legs.command}. */
    @Experimental
    public static final class VehicleLegsCommand {

        private final Map<String, Object> values;

        private VehicleLegsCommand(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.legs.command.forward}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommand forward(Consumer<VehicleLegsCommandForward> config) {
            Map<String, Object> nested = object(values, "forward");
            Objects.requireNonNull(config, "config").accept(new VehicleLegsCommandForward(nested));
            return this;
        }

        /**
         * {@code vehicle.legs.command.gait}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommand gait(Consumer<VehicleLegsCommandGait> config) {
            Map<String, Object> nested = object(values, "gait");
            Objects.requireNonNull(config, "config").accept(new VehicleLegsCommandGait(nested));
            return this;
        }

        /**
         * {@code vehicle.legs.command.height}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommand height(Consumer<VehicleLegsCommandHeight> config) {
            Map<String, Object> nested = object(values, "height");
            Objects.requireNonNull(config, "config").accept(new VehicleLegsCommandHeight(nested));
            return this;
        }

        /**
         * {@code vehicle.legs.command.strafe}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommand strafe(Consumer<VehicleLegsCommandStrafe> config) {
            Map<String, Object> nested = object(values, "strafe");
            Objects.requireNonNull(config, "config").accept(new VehicleLegsCommandStrafe(nested));
            return this;
        }

        /**
         * {@code vehicle.legs.command.turn}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsCommand turn(Consumer<VehicleLegsCommandTurn> config) {
            Map<String, Object> nested = object(values, "turn");
            Objects.requireNonNull(config, "config").accept(new VehicleLegsCommandTurn(nested));
            return this;
        }
    }

    /** {@code vehicle.legs.gaits[]}. */
    @Experimental
    public static final class VehicleLegsGait {

        private final Map<String, Object> values;

        private VehicleLegsGait(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.legs.gaits[].duty} : au moins 0 ; au plus 1.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsGait duty(double value) {
            values.put("duty", value);
            return this;
        }

        /**
         * {@code vehicle.legs.gaits[].lift} : au moins 0 ; au plus 4.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsGait lift(double value) {
            values.put("lift", value);
            return this;
        }

        /**
         * {@code vehicle.legs.gaits[].max_speed} : au moins 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsGait maxSpeed(double value) {
            values.put("max_speed", value);
            return this;
        }

        /**
         * {@code vehicle.legs.gaits[].name} : déclare un nom (gait).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsGait name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code vehicle.legs.gaits[].period} : plus de 0 ; au plus 60.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsGait period(double value) {
            values.put("period", value);
            return this;
        }

        /**
         * {@code vehicle.legs.gaits[].phase}.
         *
         * @param leg clé de la table
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsGait phase(String leg, double value) {
            Map<String, Object> table = object(values, "phase");
            table.put(Objects.requireNonNull(leg, "leg"), value);
            return this;
        }
    }

    /** {@code vehicle.legs.list[]}. */
    @Experimental
    public static final class VehicleLegsLeg {

        private final Map<String, Object> values;

        private VehicleLegsLeg(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.legs.list[].bend} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsLeg bend(double... items) {
            values.put("bend", doubles(items));
            return this;
        }

        /**
         * {@code vehicle.legs.list[].chain} : au moins 2 éléments ; au plus 9 éléments ; nom (node) dans le modèle.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsLeg chain(String... items) {
            values.put("chain", texts(items));
            return this;
        }

        /**
         * {@code vehicle.legs.list[].name} : déclare un nom (leg).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsLeg name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code vehicle.legs.list[].stance} : 2 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsLeg stance(double... items) {
            values.put("stance", doubles(items));
            return this;
        }

        /**
         * {@code vehicle.legs.list[].step_height} : plus de 0 ; au plus 4.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsLeg stepHeight(double value) {
            values.put("step_height", value);
            return this;
        }
    }

    /** {@code vehicle.legs.support}. */
    @Experimental
    public static final class VehicleLegsSupport {

        private final Map<String, Object> values;

        private VehicleLegsSupport(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.legs.support.damping} : au moins 0 ; au plus 1000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsSupport damping(double value) {
            values.put("damping", value);
            return this;
        }

        /**
         * {@code vehicle.legs.support.stiffness} : plus de 0 ; au plus 1000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegsSupport stiffness(double value) {
            values.put("stiffness", value);
            return this;
        }
    }

    /** {@code vehicle.legs}. */
    @Experimental
    public static final class VehicleLegs {

        private final Map<String, Object> values;

        private VehicleLegs(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.legs.attitude} : parmi {@code level}, {@code slope}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs attitude(String value) {
            values.put("attitude", Objects.requireNonNull(value, "attitude"));
            return this;
        }

        /**
         * {@code vehicle.legs.balance}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs balance(Consumer<VehicleLegsBalance> config) {
            Map<String, Object> nested = object(values, "balance");
            Objects.requireNonNull(config, "config").accept(new VehicleLegsBalance(nested));
            return this;
        }

        /**
         * {@code vehicle.legs.command}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs command(Consumer<VehicleLegsCommand> config) {
            Map<String, Object> nested = object(values, "command");
            Objects.requireNonNull(config, "config").accept(new VehicleLegsCommand(nested));
            return this;
        }

        /**
         * {@code vehicle.legs.consumption}.
         *
         * @param rows les lignes, une par élément
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs consumption(double[]... rows) {
            values.put("consumption", rows(rows));
            return this;
        }

        /**
         * {@code vehicle.legs.edge} : parmi {@code stop}, {@code walk}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs edge(String value) {
            values.put("edge", Objects.requireNonNull(value, "edge"));
            return this;
        }

        /**
         * {@code vehicle.legs.gaits} : au plus 8 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param maxSpeed le champ obligatoire {@code max_speed}
         * @param period le champ obligatoire {@code period}
         * @param duty le champ obligatoire {@code duty}
         * @param lift le champ obligatoire {@code lift}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs gait(String name, double maxSpeed, double period, double duty, double lift, Consumer<VehicleLegsGait> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", Objects.requireNonNull(name, "name"));
            item.put("max_speed", maxSpeed);
            item.put("period", period);
            item.put("duty", duty);
            item.put("lift", lift);
            Objects.requireNonNull(config, "config").accept(new VehicleLegsGait(item));
            list(values, "gaits").add(item);
            return this;
        }

        /**
         * {@code vehicle.legs.gaits} : au plus 8 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param maxSpeed le champ obligatoire {@code max_speed}
         * @param period le champ obligatoire {@code period}
         * @param duty le champ obligatoire {@code duty}
         * @param lift le champ obligatoire {@code lift}
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs gait(String name, double maxSpeed, double period, double duty, double lift) {
            return gait(name, maxSpeed, period, duty, lift, item -> { });
        }

        /**
         * {@code vehicle.legs.get_up}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs getUp(boolean value) {
            values.put("get_up", value);
            return this;
        }

        /**
         * {@code vehicle.legs.height_range} : au moins 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs heightRange(double value) {
            values.put("height_range", value);
            return this;
        }

        /**
         * {@code vehicle.legs.list} : au moins 1 élément ; au plus 32 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param chain le champ obligatoire {@code chain}
         * @param bend le champ obligatoire {@code bend}
         * @param stance le champ obligatoire {@code stance}
         * @param stepHeight le champ obligatoire {@code step_height}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs leg(String name, String[] chain, double[] bend, double[] stance, double stepHeight, Consumer<VehicleLegsLeg> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", Objects.requireNonNull(name, "name"));
            item.put("chain", texts(Objects.requireNonNull(chain, "chain")));
            item.put("bend", doubles(Objects.requireNonNull(bend, "bend")));
            item.put("stance", doubles(Objects.requireNonNull(stance, "stance")));
            item.put("step_height", stepHeight);
            Objects.requireNonNull(config, "config").accept(new VehicleLegsLeg(item));
            list(values, "list").add(item);
            return this;
        }

        /**
         * {@code vehicle.legs.list} : au moins 1 élément ; au plus 32 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param chain le champ obligatoire {@code chain}
         * @param bend le champ obligatoire {@code bend}
         * @param stance le champ obligatoire {@code stance}
         * @param stepHeight le champ obligatoire {@code step_height}
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs leg(String name, String[] chain, double[] bend, double[] stance, double stepHeight) {
            return leg(name, chain, bend, stance, stepHeight, item -> { });
        }

        /**
         * {@code vehicle.legs.max_force} : au moins 0 ; au plus 1000000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs maxForce(double value) {
            values.put("max_force", value);
            return this;
        }

        /**
         * {@code vehicle.legs.speed_scale} : plus de 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs speedScale(double value) {
            values.put("speed_scale", value);
            return this;
        }

        /**
         * {@code vehicle.legs.store} : nom (store) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs store(String value) {
            values.put("store", Objects.requireNonNull(value, "store"));
            return this;
        }

        /**
         * {@code vehicle.legs.support}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs support(Consumer<VehicleLegsSupport> config) {
            Map<String, Object> nested = object(values, "support");
            Objects.requireNonNull(config, "config").accept(new VehicleLegsSupport(nested));
            return this;
        }

        /**
         * {@code vehicle.legs.turn_rate} : au moins 0 ; au plus 20.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleLegs turnRate(double value) {
            values.put("turn_rate", value);
            return this;
        }
    }

    /** {@code vehicle.rail.bogies[]}. */
    @Experimental
    public static final class VehicleRailBogie {

        private final Map<String, Object> values;

        private VehicleRailBogie(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.rail.bogies[].axles} : au moins 1 élément ; au plus 4 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailBogie axles(double... items) {
            values.put("axles", doubles(items));
            return this;
        }

        /**
         * {@code vehicle.rail.bogies[].break_force} : au moins 0 ; au plus 10000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailBogie breakForce(double value) {
            values.put("break_force", value);
            return this;
        }

        /**
         * {@code vehicle.rail.bogies[].derail_ratio} : plus de 0 ; au plus 10.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailBogie derailRatio(double value) {
            values.put("derail_ratio", value);
            return this;
        }

        /**
         * {@code vehicle.rail.bogies[].driven}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailBogie driven(boolean value) {
            values.put("driven", value);
            return this;
        }

        /**
         * {@code vehicle.rail.bogies[].end} : parmi {@code buffer}, {@code open}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailBogie end(String value) {
            values.put("end", Objects.requireNonNull(value, "end"));
            return this;
        }

        /**
         * {@code vehicle.rail.bogies[].flange} : plus de 0 ; au plus 64.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailBogie flange(double value) {
            values.put("flange", value);
            return this;
        }

        /**
         * {@code vehicle.rail.bogies[].height} : au moins 0 ; au plus 64.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailBogie height(double value) {
            values.put("height", value);
            return this;
        }

        /**
         * {@code vehicle.rail.bogies[].name} : déclare un nom (bogie).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailBogie name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code vehicle.rail.bogies[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailBogie node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code vehicle.rail.bogies[].retention} : parmi {@code captive}, {@code gravity}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailBogie retention(String value) {
            values.put("retention", Objects.requireNonNull(value, "retention"));
            return this;
        }
    }

    /** {@code vehicle.rail.powered_rail.off}. */
    @Experimental
    public static final class VehicleRailPoweredRailOff {

        private final Map<String, Object> values;

        private VehicleRailPoweredRailOff(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.rail.powered_rail.off.force} : au moins 0 ; au plus 10000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailPoweredRailOff force(double value) {
            values.put("force", value);
            return this;
        }
    }

    /** {@code vehicle.rail.powered_rail.on}. */
    @Experimental
    public static final class VehicleRailPoweredRailOn {

        private final Map<String, Object> values;

        private VehicleRailPoweredRailOn(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.rail.powered_rail.on.force} : au moins 0 ; au plus 10000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailPoweredRailOn force(double value) {
            values.put("force", value);
            return this;
        }

        /**
         * {@code vehicle.rail.powered_rail.on.speed} : au moins 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailPoweredRailOn speed(double value) {
            values.put("speed", value);
            return this;
        }
    }

    /** {@code vehicle.rail.powered_rail}. */
    @Experimental
    public static final class VehicleRailPoweredRail {

        private final Map<String, Object> values;

        private VehicleRailPoweredRail(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.rail.powered_rail.off}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailPoweredRail off(Consumer<VehicleRailPoweredRailOff> config) {
            Map<String, Object> nested = object(values, "off");
            Objects.requireNonNull(config, "config").accept(new VehicleRailPoweredRailOff(nested));
            return this;
        }

        /**
         * {@code vehicle.rail.powered_rail.on}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailPoweredRail on(Consumer<VehicleRailPoweredRailOn> config) {
            Map<String, Object> nested = object(values, "on");
            Objects.requireNonNull(config, "config").accept(new VehicleRailPoweredRailOn(nested));
            return this;
        }
    }

    /** {@code vehicle.rail.traction}. */
    @Experimental
    public static final class VehicleRailTraction {

        private final Map<String, Object> values;

        private VehicleRailTraction(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.rail.traction.brake_force} : au moins 0 ; au plus 10000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailTraction brakeForce(double value) {
            values.put("brake_force", value);
            return this;
        }

        /**
         * {@code vehicle.rail.traction.force} : plus de 0 ; au plus 10000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailTraction force(double value) {
            values.put("force", value);
            return this;
        }

        /**
         * {@code vehicle.rail.traction.hold_force} : au moins 0 ; au plus 10000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailTraction holdForce(double value) {
            values.put("hold_force", value);
            return this;
        }

        /**
         * {@code vehicle.rail.traction.max_speed} : plus de 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailTraction maxSpeed(double value) {
            values.put("max_speed", value);
            return this;
        }

        /**
         * {@code vehicle.rail.traction.reverse_speed} : au moins 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleRailTraction reverseSpeed(double value) {
            values.put("reverse_speed", value);
            return this;
        }
    }

    /** {@code vehicle.rail}. */
    @Experimental
    public static final class VehicleRail {

        private final Map<String, Object> values;

        private VehicleRail(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.rail.bogies} : au moins 1 élément ; au plus 32 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param node le champ obligatoire {@code node}
         * @param axles le champ obligatoire {@code axles}
         * @param height le champ obligatoire {@code height}
         * @param retention le champ obligatoire {@code retention}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public VehicleRail bogie(String name, String node, double[] axles, double height, String retention, Consumer<VehicleRailBogie> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", Objects.requireNonNull(name, "name"));
            item.put("node", Objects.requireNonNull(node, "node"));
            item.put("axles", doubles(Objects.requireNonNull(axles, "axles")));
            item.put("height", height);
            item.put("retention", Objects.requireNonNull(retention, "retention"));
            Objects.requireNonNull(config, "config").accept(new VehicleRailBogie(item));
            list(values, "bogies").add(item);
            return this;
        }

        /**
         * {@code vehicle.rail.bogies} : au moins 1 élément ; au plus 32 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param node le champ obligatoire {@code node}
         * @param axles le champ obligatoire {@code axles}
         * @param height le champ obligatoire {@code height}
         * @param retention le champ obligatoire {@code retention}
         * @return ce réglage, pour enchaîner
         */
        public VehicleRail bogie(String name, String node, double[] axles, double height, String retention) {
            return bogie(name, node, axles, height, retention, item -> { });
        }

        /**
         * {@code vehicle.rail.powered_rail}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleRail poweredRail(Consumer<VehicleRailPoweredRail> config) {
            Map<String, Object> nested = object(values, "powered_rail");
            Objects.requireNonNull(config, "config").accept(new VehicleRailPoweredRail(nested));
            return this;
        }

        /**
         * {@code vehicle.rail.traction}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleRail traction(Consumer<VehicleRailTraction> config) {
            Map<String, Object> nested = object(values, "traction");
            Objects.requireNonNull(config, "config").accept(new VehicleRailTraction(nested));
            return this;
        }
    }

    /** {@code vehicle.tracks.list[].band}. */
    @Experimental
    public static final class VehicleTracksListBand {

        private final Map<String, Object> values;

        private VehicleTracksListBand(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.tracks.list[].band.axis} : parmi {@code u}, {@code v}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListBand axis(String value) {
            values.put("axis", Objects.requireNonNull(value, "axis"));
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].band.link} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListBand link(String value) {
            values.put("link", Objects.requireNonNull(value, "link"));
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].band.link_distance} : plus de 0 ; au plus 1024.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListBand linkDistance(double value) {
            values.put("link_distance", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].band.node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListBand node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].band.pitch} : plus de 0 ; au plus 4.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListBand pitch(double value) {
            values.put("pitch", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].band.repeat} : plus de 0 ; au plus 64.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListBand repeat(double value) {
            values.put("repeat", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].band.reverse}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListBand reverse(boolean value) {
            values.put("reverse", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].band.scroll_distance} : plus de 0 ; au plus 1024.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListBand scrollDistance(double value) {
            values.put("scroll_distance", value);
            return this;
        }
    }

    /** {@code vehicle.tracks.list[].idler}. */
    @Experimental
    public static final class VehicleTracksListIdler {

        private final Map<String, Object> values;

        private VehicleTracksListIdler(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.tracks.list[].idler.node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListIdler node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].idler.radius} : plus de 0 ; au plus 16.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListIdler radius(double value) {
            values.put("radius", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].idler.travel} : plus de 0 ; au plus 2.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListIdler travel(double value) {
            values.put("travel", value);
            return this;
        }
    }

    /** {@code vehicle.tracks.list[].return_rollers[]}. */
    @Experimental
    public static final class VehicleTracksListReturnRoller {

        private final Map<String, Object> values;

        private VehicleTracksListReturnRoller(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.tracks.list[].return_rollers[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListReturnRoller node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].return_rollers[].radius} : plus de 0 ; au plus 16.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListReturnRoller radius(double value) {
            values.put("radius", value);
            return this;
        }
    }

    /** {@code vehicle.tracks.list[].road_wheels[].suspension}. */
    @Experimental
    public static final class VehicleTracksListRoadWheelSuspension {

        private final Map<String, Object> values;

        private VehicleTracksListRoadWheelSuspension(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.tracks.list[].road_wheels[].suspension.anti_roll}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListRoadWheelSuspension antiRoll(double value) {
            values.put("anti_roll", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].road_wheels[].suspension.damping_compression}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListRoadWheelSuspension dampingCompression(double value) {
            values.put("damping_compression", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].road_wheels[].suspension.damping_rebound}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListRoadWheelSuspension dampingRebound(double value) {
            values.put("damping_rebound", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].road_wheels[].suspension.max_force}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListRoadWheelSuspension maxForce(double value) {
            values.put("max_force", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].road_wheels[].suspension.max_travel}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListRoadWheelSuspension maxTravel(double value) {
            values.put("max_travel", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].road_wheels[].suspension.rest_length}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListRoadWheelSuspension restLength(double value) {
            values.put("rest_length", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].road_wheels[].suspension.stiffness}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListRoadWheelSuspension stiffness(double value) {
            values.put("stiffness", value);
            return this;
        }
    }

    /** {@code vehicle.tracks.list[].road_wheels[]}. */
    @Experimental
    public static final class VehicleTracksListRoadWheel {

        private final Map<String, Object> values;

        private VehicleTracksListRoadWheel(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.tracks.list[].road_wheels[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListRoadWheel node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].road_wheels[].radius} : plus de 0 ; au plus 16.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListRoadWheel radius(double value) {
            values.put("radius", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].road_wheels[].suspension}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListRoadWheel suspension(Consumer<VehicleTracksListRoadWheelSuspension> config) {
            Map<String, Object> nested = object(values, "suspension");
            Objects.requireNonNull(config, "config").accept(new VehicleTracksListRoadWheelSuspension(nested));
            return this;
        }
    }

    /** {@code vehicle.tracks.list[].sprocket}. */
    @Experimental
    public static final class VehicleTracksListSprocket {

        private final Map<String, Object> values;

        private VehicleTracksListSprocket(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.tracks.list[].sprocket.node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListSprocket node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].sprocket.radius} : plus de 0 ; au plus 16.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksListSprocket radius(double value) {
            values.put("radius", value);
            return this;
        }
    }

    /** {@code vehicle.tracks.list[]}. */
    @Experimental
    public static final class VehicleTracksList {

        private final Map<String, Object> values;

        private VehicleTracksList(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.tracks.list[].band}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksList band(Consumer<VehicleTracksListBand> config) {
            Map<String, Object> nested = object(values, "band");
            Objects.requireNonNull(config, "config").accept(new VehicleTracksListBand(nested));
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].driven}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksList driven(boolean value) {
            values.put("driven", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].idler}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksList idler(Consumer<VehicleTracksListIdler> config) {
            Map<String, Object> nested = object(values, "idler");
            Objects.requireNonNull(config, "config").accept(new VehicleTracksListIdler(nested));
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].inertia} : plus de 0 ; au plus 1000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksList inertia(double value) {
            values.put("inertia", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].name} : déclare un nom (track).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksList name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].return_rollers} : au moins 1 élément ; au plus 8 éléments.
         *
         * @param node le champ obligatoire {@code node}
         * @param radius le champ obligatoire {@code radius}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksList returnRoller(String node, double radius, Consumer<VehicleTracksListReturnRoller> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("node", Objects.requireNonNull(node, "node"));
            item.put("radius", radius);
            Objects.requireNonNull(config, "config").accept(new VehicleTracksListReturnRoller(item));
            list(values, "return_rollers").add(item);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].return_rollers} : au moins 1 élément ; au plus 8 éléments.
         *
         * @param node le champ obligatoire {@code node}
         * @param radius le champ obligatoire {@code radius}
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksList returnRoller(String node, double radius) {
            return returnRoller(node, radius, item -> { });
        }

        /**
         * {@code vehicle.tracks.list[].road_wheels} : au moins 2 éléments ; au plus 16 éléments.
         *
         * @param node le champ obligatoire {@code node}
         * @param radius le champ obligatoire {@code radius}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksList roadWheel(String node, double radius, Consumer<VehicleTracksListRoadWheel> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("node", Objects.requireNonNull(node, "node"));
            item.put("radius", radius);
            Objects.requireNonNull(config, "config").accept(new VehicleTracksListRoadWheel(item));
            list(values, "road_wheels").add(item);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].road_wheels} : au moins 2 éléments ; au plus 16 éléments.
         *
         * @param node le champ obligatoire {@code node}
         * @param radius le champ obligatoire {@code radius}
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksList roadWheel(String node, double radius) {
            return roadWheel(node, radius, item -> { });
        }

        /**
         * {@code vehicle.tracks.list[].samples_per_gap} : au moins 0 ; au plus 4.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksList samplesPerGap(double value) {
            values.put("samples_per_gap", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].sprocket}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksList sprocket(Consumer<VehicleTracksListSprocket> config) {
            Map<String, Object> nested = object(values, "sprocket");
            Objects.requireNonNull(config, "config").accept(new VehicleTracksListSprocket(nested));
            return this;
        }

        /**
         * {@code vehicle.tracks.list[].tire}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksList tire(String value) {
            values.put("tire", Objects.requireNonNull(value, "tire"));
            return this;
        }
    }

    /** {@code vehicle.tracks.steering}. */
    @Experimental
    public static final class VehicleTracksSteering {

        private final Map<String, Object> values;

        private VehicleTracksSteering(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.tracks.steering.max_torque} : au moins 0 ; au plus 1000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksSteering maxTorque(double value) {
            values.put("max_torque", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.steering.mode} : parmi {@code differential}, {@code clutch_brake}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksSteering mode(String value) {
            values.put("mode", Objects.requireNonNull(value, "mode"));
            return this;
        }

        /**
         * {@code vehicle.tracks.steering.pivot}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksSteering pivot(boolean value) {
            values.put("pivot", value);
            return this;
        }

        /**
         * {@code vehicle.tracks.steering.pivot_speed} : au moins 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracksSteering pivotSpeed(double value) {
            values.put("pivot_speed", value);
            return this;
        }
    }

    /** {@code vehicle.tracks}. */
    @Experimental
    public static final class VehicleTracks {

        private final Map<String, Object> values;

        private VehicleTracks(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.tracks.list} : au moins 1 élément ; au plus 8 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param inertia le champ obligatoire {@code inertia}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracks list(String name, double inertia, Consumer<VehicleTracksList> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", Objects.requireNonNull(name, "name"));
            item.put("inertia", inertia);
            Objects.requireNonNull(config, "config").accept(new VehicleTracksList(item));
            DefinitionBuilder.list(values, "list").add(item);
            return this;
        }

        /**
         * {@code vehicle.tracks.list} : au moins 1 élément ; au plus 8 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param inertia le champ obligatoire {@code inertia}
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracks list(String name, double inertia) {
            return list(name, inertia, item -> { });
        }

        /**
         * {@code vehicle.tracks.steering}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public VehicleTracks steering(Consumer<VehicleTracksSteering> config) {
            Map<String, Object> nested = object(values, "steering");
            Objects.requireNonNull(config, "config").accept(new VehicleTracksSteering(nested));
            return this;
        }
    }

    /** {@code vehicle}. */
    @Experimental
    public static final class Vehicle {

        private final Map<String, Object> values;

        private Vehicle(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code vehicle.balance}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Vehicle balance(Consumer<VehicleBalance> config) {
            Map<String, Object> nested = object(values, "balance");
            Objects.requireNonNull(config, "config").accept(new VehicleBalance(nested));
            return this;
        }

        /**
         * {@code vehicle.controllers} : au plus 8 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public Vehicle controllers(String... items) {
            values.put("controllers", texts(items));
            return this;
        }

        /**
         * {@code vehicle.legs}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Vehicle legs(Consumer<VehicleLegs> config) {
            Map<String, Object> nested = object(values, "legs");
            Objects.requireNonNull(config, "config").accept(new VehicleLegs(nested));
            return this;
        }

        /**
         * {@code vehicle.rail}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Vehicle rail(Consumer<VehicleRail> config) {
            Map<String, Object> nested = object(values, "rail");
            Objects.requireNonNull(config, "config").accept(new VehicleRail(nested));
            return this;
        }

        /**
         * {@code vehicle.tracks}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Vehicle tracks(Consumer<VehicleTracks> config) {
            Map<String, Object> nested = object(values, "tracks");
            Objects.requireNonNull(config, "config").accept(new VehicleTracks(nested));
            return this;
        }
    }

    /** {@code water.ballasts[].command}. */
    @Experimental
    public static final class WaterBallastCommand {

        private final Map<String, Object> values;

        private WaterBallastCommand(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code water.ballasts[].command.offset}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WaterBallastCommand offset(double value) {
            values.put("offset", value);
            return this;
        }

        /**
         * {@code water.ballasts[].command.scale}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WaterBallastCommand scale(double value) {
            values.put("scale", value);
            return this;
        }

        /**
         * {@code water.ballasts[].command.source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WaterBallastCommand source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code water.ballasts[]}. */
    @Experimental
    public static final class WaterBallast {

        private final Map<String, Object> values;

        private WaterBallast(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code water.ballasts[].capacity} : plus de 0 ; au plus 1000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WaterBallast capacity(double value) {
            values.put("capacity", value);
            return this;
        }

        /**
         * {@code water.ballasts[].command}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public WaterBallast command(Consumer<WaterBallastCommand> config) {
            Map<String, Object> nested = object(values, "command");
            Objects.requireNonNull(config, "config").accept(new WaterBallastCommand(nested));
            return this;
        }

        /**
         * {@code water.ballasts[].name} : déclare un nom (ballast).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WaterBallast name(String value) {
            values.put("name", Objects.requireNonNull(value, "name"));
            return this;
        }

        /**
         * {@code water.ballasts[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WaterBallast node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code water.ballasts[].rate} : plus de 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WaterBallast rate(double value) {
            values.put("rate", value);
            return this;
        }

        /**
         * {@code water.ballasts[].size} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public WaterBallast size(double... items) {
            values.put("size", doubles(items));
            return this;
        }
    }

    /** {@code water.drag}. */
    @Experimental
    public static final class WaterDrag {

        private final Map<String, Object> values;

        private WaterDrag(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code water.drag.forward} : au moins 0 ; au plus 10000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WaterDrag forward(double value) {
            values.put("forward", value);
            return this;
        }

        /**
         * {@code water.drag.side} : au moins 0 ; au plus 10000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WaterDrag side(double value) {
            values.put("side", value);
            return this;
        }

        /**
         * {@code water.drag.vertical} : au moins 0 ; au plus 10000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WaterDrag vertical(double value) {
            values.put("vertical", value);
            return this;
        }
    }

    /** {@code water.floats[]}. */
    @Experimental
    public static final class WaterFloat {

        private final Map<String, Object> values;

        private WaterFloat(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code water.floats[].node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WaterFloat node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code water.floats[].size} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public WaterFloat size(double... items) {
            values.put("size", doubles(items));
            return this;
        }

        /**
         * {@code water.floats[].volume} : plus de 0 ; au plus 1000000.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WaterFloat volume(double value) {
            values.put("volume", value);
            return this;
        }
    }

    /** {@code water}. */
    @Experimental
    public static final class Water {

        private final Map<String, Object> values;

        private Water(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code water.ballasts} : au plus 16 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param node le champ obligatoire {@code node}
         * @param capacity le champ obligatoire {@code capacity}
         * @param rate le champ obligatoire {@code rate}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public Water ballast(String name, String node, double capacity, double rate, Consumer<WaterBallast> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("name", Objects.requireNonNull(name, "name"));
            item.put("node", Objects.requireNonNull(node, "node"));
            item.put("capacity", capacity);
            item.put("rate", rate);
            Objects.requireNonNull(config, "config").accept(new WaterBallast(item));
            list(values, "ballasts").add(item);
            return this;
        }

        /**
         * {@code water.ballasts} : au plus 16 éléments.
         *
         * @param name le champ obligatoire {@code name}
         * @param node le champ obligatoire {@code node}
         * @param capacity le champ obligatoire {@code capacity}
         * @param rate le champ obligatoire {@code rate}
         * @return ce réglage, pour enchaîner
         */
        public Water ballast(String name, String node, double capacity, double rate) {
            return ballast(name, node, capacity, rate, item -> { });
        }

        /**
         * {@code water.damping} : au moins 0 ; au plus 100.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Water damping(double value) {
            values.put("damping", value);
            return this;
        }

        /**
         * {@code water.drag}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Water drag(Consumer<WaterDrag> config) {
            Map<String, Object> nested = object(values, "drag");
            Objects.requireNonNull(config, "config").accept(new WaterDrag(nested));
            return this;
        }

        /**
         * {@code water.floats} : au moins 1 élément ; au plus 64 éléments.
         *
         * @param node le champ obligatoire {@code node}
         * @param size le champ obligatoire {@code size}
         * @param config règle l'élément, ajouté à la suite des précédents
         * @return ce réglage, pour enchaîner
         */
        public Water float_(String node, double[] size, Consumer<WaterFloat> config) {
            Map<String, Object> item = new LinkedHashMap<>();
            item.put("node", Objects.requireNonNull(node, "node"));
            item.put("size", doubles(Objects.requireNonNull(size, "size")));
            Objects.requireNonNull(config, "config").accept(new WaterFloat(item));
            list(values, "floats").add(item);
            return this;
        }

        /**
         * {@code water.floats} : au moins 1 élément ; au plus 64 éléments.
         *
         * @param node le champ obligatoire {@code node}
         * @param size le champ obligatoire {@code size}
         * @return ce réglage, pour enchaîner
         */
        public Water float_(String node, double[] size) {
            return float_(node, size, item -> { });
        }
    }

    /** {@code wear}. */
    @Experimental
    public static final class Wear {

        private final Map<String, Object> values;

        private Wear(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code wear.profile}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Wear profile(String value) {
            values.put("profile", Objects.requireNonNull(value, "profile"));
            return this;
        }
    }

    /** {@code wheels[].retract.command}. */
    @Experimental
    public static final class WheelRetractCommand {

        private final Map<String, Object> values;

        private WheelRetractCommand(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code wheels[].retract.command.offset}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WheelRetractCommand offset(double value) {
            values.put("offset", value);
            return this;
        }

        /**
         * {@code wheels[].retract.command.scale}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WheelRetractCommand scale(double value) {
            values.put("scale", value);
            return this;
        }

        /**
         * {@code wheels[].retract.command.source}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WheelRetractCommand source(String value) {
            values.put("source", Objects.requireNonNull(value, "source"));
            return this;
        }
    }

    /** {@code wheels[].retract}. */
    @Experimental
    public static final class WheelRetract {

        private final Map<String, Object> values;

        private WheelRetract(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code wheels[].retract.angle} : au moins -3.141592653589793 ; au plus 3.141592653589793.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WheelRetract angle(double value) {
            values.put("angle", value);
            return this;
        }

        /**
         * {@code wheels[].retract.axis} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public WheelRetract axis(double... items) {
            values.put("axis", doubles(items));
            return this;
        }

        /**
         * {@code wheels[].retract.command}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public WheelRetract command(Consumer<WheelRetractCommand> config) {
            Map<String, Object> nested = object(values, "command");
            Objects.requireNonNull(config, "config").accept(new WheelRetractCommand(nested));
            return this;
        }

        /**
         * {@code wheels[].retract.node} : nom (node) dans le modèle.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WheelRetract node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code wheels[].retract.offset} : 3 éléments.
         *
         * @param items les valeurs, dans l'ordre
         * @return ce réglage, pour enchaîner
         */
        public WheelRetract offset(double... items) {
            values.put("offset", doubles(items));
            return this;
        }

        /**
         * {@code wheels[].retract.time} : au moins 0.05 ; au plus 600.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WheelRetract time(double value) {
            values.put("time", value);
            return this;
        }

        /**
         * {@code wheels[].retract.under_load} : parmi {@code hold}, {@code fold}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WheelRetract underLoad(String value) {
            values.put("under_load", Objects.requireNonNull(value, "under_load"));
            return this;
        }
    }

    /** {@code wheels[].suspension}. */
    @Experimental
    public static final class WheelSuspension {

        private final Map<String, Object> values;

        private WheelSuspension(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code wheels[].suspension.anti_roll}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WheelSuspension antiRoll(double value) {
            values.put("anti_roll", value);
            return this;
        }

        /**
         * {@code wheels[].suspension.damping_compression}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WheelSuspension dampingCompression(double value) {
            values.put("damping_compression", value);
            return this;
        }

        /**
         * {@code wheels[].suspension.damping_rebound}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WheelSuspension dampingRebound(double value) {
            values.put("damping_rebound", value);
            return this;
        }

        /**
         * {@code wheels[].suspension.max_force}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WheelSuspension maxForce(double value) {
            values.put("max_force", value);
            return this;
        }

        /**
         * {@code wheels[].suspension.max_travel}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WheelSuspension maxTravel(double value) {
            values.put("max_travel", value);
            return this;
        }

        /**
         * {@code wheels[].suspension.rest_length}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WheelSuspension restLength(double value) {
            values.put("rest_length", value);
            return this;
        }

        /**
         * {@code wheels[].suspension.stiffness}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public WheelSuspension stiffness(double value) {
            values.put("stiffness", value);
            return this;
        }
    }

    /** {@code wheels[]}. */
    @Experimental
    public static final class Wheel {

        private final Map<String, Object> values;

        private Wheel(Map<String, Object> values) {
            this.values = values;
        }

        /**
         * {@code wheels[].axle}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Wheel axle(String value) {
            values.put("axle", Objects.requireNonNull(value, "axle"));
            return this;
        }

        /**
         * {@code wheels[].mass}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Wheel mass(double value) {
            values.put("mass", value);
            return this;
        }

        /**
         * {@code wheels[].node} : déclare un nom (wheel).
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Wheel node(String value) {
            values.put("node", Objects.requireNonNull(value, "node"));
            return this;
        }

        /**
         * {@code wheels[].powered}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Wheel powered(boolean value) {
            values.put("powered", value);
            return this;
        }

        /**
         * {@code wheels[].radius}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Wheel radius(double value) {
            values.put("radius", value);
            return this;
        }

        /**
         * {@code wheels[].retract}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Wheel retract(Consumer<WheelRetract> config) {
            Map<String, Object> nested = object(values, "retract");
            Objects.requireNonNull(config, "config").accept(new WheelRetract(nested));
            return this;
        }

        /**
         * {@code wheels[].steering}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Wheel steering(boolean value) {
            values.put("steering", value);
            return this;
        }

        /**
         * {@code wheels[].suspension}.
         *
         * @param config règle l'objet ; rappelée, elle complète le même
         * @return ce réglage, pour enchaîner
         */
        public Wheel suspension(Consumer<WheelSuspension> config) {
            Map<String, Object> nested = object(values, "suspension");
            Objects.requireNonNull(config, "config").accept(new WheelSuspension(nested));
            return this;
        }

        /**
         * {@code wheels[].tire}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Wheel tire(String value) {
            values.put("tire", Objects.requireNonNull(value, "tire"));
            return this;
        }

        /**
         * {@code wheels[].width}.
         *
         * @param value la valeur
         * @return ce réglage, pour enchaîner
         */
        public Wheel width(double value) {
            values.put("width", value);
            return this;
        }
    }
}

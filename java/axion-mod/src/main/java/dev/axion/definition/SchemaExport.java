package dev.axion.definition;

import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import dev.axion.definition.SchemaNode.Any;
import dev.axion.definition.SchemaNode.Arr;
import dev.axion.definition.SchemaNode.Bool;
import dev.axion.definition.SchemaNode.Dict;
import dev.axion.definition.SchemaNode.Field;
import dev.axion.definition.SchemaNode.Nullable;
import dev.axion.definition.SchemaNode.Num;
import dev.axion.definition.SchemaNode.Obj;
import dev.axion.definition.SchemaNode.Text;
import dev.axion.definition.SchemaNode.TextRule;
import dev.axion.definition.SchemaOne.SourceFamily;
import java.util.Map;
import java.util.StringJoiner;

/**
 * Publie le schéma de definition 1 en JSON Schema (R-1783).
 *
 * <p>Le fichier {@code docs/schema/definition-1.json} n'est pas écrit à la main :
 * il est rendu depuis {@link SchemaOne}, l'arbre même que le validateur parcourt.
 * Un test vérifie que le fichier publié est identique au rendu ; une
 * modification du schéma qui oublierait le fichier casse donc le build.
 *
 * <p>JSON Schema n'exprime pas tout ce que vérifie AXION : unicité des noms,
 * résolution des références, liaison entre deux parts distinctes, cycles de
 * zones parentes. Ces règles sont signalées par des annotations {@code x-axion-*},
 * que tout validateur JSON Schema ignore, et restent vérifiées au chargement.
 */
public final class SchemaExport {

    /** Dialecte du schéma publié. */
    static final String DIALECT = "https://json-schema.org/draft/2020-12/schema";

    /** Nom interne : ASCII imprimable, 1 à 64 octets (ADR-109, point 7). */
    static final String NAME_PATTERN = "^[ -~]{1,64}$";

    /** Identifiant de ressource {@code <ns>:<chemin>}. */
    static final String ID_PATTERN = "^[a-z0-9_.-]+:[a-z0-9/._-]+$";

    /** {@code asset} : identifiant dont le chemin est relatif à {@code axion/} (ADR-109, point 3). */
    static final String ASSET_PATTERN = "^[a-z0-9_.-]+:(?!axion/)[a-z0-9/._-]+$";

    private SchemaExport() {}

    /**
     * {@return le schéma publié, tel qu'il doit figurer dans le dépôt}
     *
     * <p>Rendu déterministe : l'ordre des clés est celui de la documentation, et
     * le fichier se termine par un saut de ligne.
     */
    public static String render() {
        return render(DefinitionRegistry.SCHEMA);
    }

    /**
     * {@return le schéma de definition {@code version} publié, en JSON indenté} Le schéma 2
     * (ADR-151 D3) se publie dans {@code docs/schema/definition-2.json}, le schéma 3 (ADR-163 D2) dans
     * {@code docs/schema/definition-3.json}, le schéma 4 (ADR-167) dans {@code docs/schema/definition-4.json}, le
     * schéma 5 (ADR-170) dans {@code docs/schema/definition-5.json}, le schéma 6 (ADR-171) dans
     * {@code docs/schema/definition-6.json}, le schéma 7 (ADR-174) dans {@code docs/schema/definition-7.json}, le schéma
     * 8 (ADR-182) dans {@code docs/schema/definition-8.json}, le schéma 9 (ADR-188) dans
     * {@code docs/schema/definition-9.json}, le schéma 10 (ADR-190) dans {@code docs/schema/definition-10.json}, le
     * schéma 11 (ADR-192) dans {@code docs/schema/definition-11.json}, le schéma 12 (ADR-204) dans
     * {@code docs/schema/definition-12.json}, le schéma 13 (ADR-206) dans {@code docs/schema/definition-13.json}, le
     * schéma 14 (ADR-208) dans {@code docs/schema/definition-14.json}, le schéma 15 (ADR-209, ADR-214, ADR-216) dans
     * {@code docs/schema/definition-15.json}, le schéma 16 (ADR-209 D4, ADR-211, ADR-215) dans
     * {@code docs/schema/definition-16.json}, le schéma 17 (ADR-217, ADR-218, ADR-219) dans
     * {@code docs/schema/definition-17.json}, le schéma 18 (ADR-213, ADR-214 D4, ADR-216) dans
     * {@code docs/schema/definition-18.json}, le schéma 19 (ADR-236) dans {@code docs/schema/definition-19.json},
     * le schéma 20 (ADR-241) dans {@code docs/schema/definition-20.json}, le schéma 21 (ADR-242) dans
     * {@code docs/schema/definition-21.json}, le schéma 22 (ADR-246) dans {@code docs/schema/definition-22.json}.
     *
     * @param version de 1 à 22
     */
    public static String render(int version) {
        return new GsonBuilder()
                .setPrettyPrinting()
                .disableHtmlEscaping()
                .create()
                .toJson(document(version)) + "\n";
    }

    /** {@return le schéma 1 publié, sous forme d'arbre} */
    static JsonObject document() {
        return document(DefinitionRegistry.SCHEMA);
    }

    /** {@return le schéma {@code version} publié, sous forme d'arbre} */
    static JsonObject document(int version) {
        JsonObject document = new JsonObject();
        document.addProperty("$schema", DIALECT);
        document.addProperty("title", "AXION ENGINE — definition, schéma " + version);
        document.addProperty("description",
                "Forme publiée du schéma de definition " + version + " (R-1783), rendue depuis le "
                        + "validateur d'AXION et lue selon l'ADR-109"
                        + (version == 2 ? " et l'ADR-151 D3"
                                : version == 3 ? ", l'ADR-151 D3 et l'ADR-163 D2"
                                : version == 4 ? ", l'ADR-151 D3, l'ADR-163 D2 et l'ADR-167"
                                : version == 5 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167 et l'ADR-170"
                                : version == 6 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170 et l'ADR-171"
                                : version == 7 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171 et l'ADR-174"
                                : version == 8 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171,"
                                        + " l'ADR-174 et l'ADR-182"
                                : version == 9 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171,"
                                        + " l'ADR-174, l'ADR-182 et l'ADR-188"
                                : version == 10 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171,"
                                        + " l'ADR-174, l'ADR-182, l'ADR-188 et l'ADR-190"
                                : version == 11 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171,"
                                        + " l'ADR-174, l'ADR-182, l'ADR-188, l'ADR-190 et l'ADR-192"
                                : version == 12 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171,"
                                        + " l'ADR-174, l'ADR-182, l'ADR-188, l'ADR-190, l'ADR-192 et l'ADR-204"
                                : version == 13 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171,"
                                        + " l'ADR-174, l'ADR-182, l'ADR-188, l'ADR-190, l'ADR-192, l'ADR-204 et"
                                        + " l'ADR-206"
                                : version == 14 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171,"
                                        + " l'ADR-174, l'ADR-182, l'ADR-188, l'ADR-190, l'ADR-192, l'ADR-204,"
                                        + " l'ADR-206 et l'ADR-208"
                                : version == 21 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171,"
                                        + " l'ADR-174, l'ADR-182, l'ADR-188, l'ADR-190, l'ADR-192, l'ADR-204,"
                                        + " l'ADR-206, l'ADR-208, l'ADR-209, l'ADR-211, l'ADR-213, l'ADR-214, l'ADR-215,"
                                        + " l'ADR-216, l'ADR-217, l'ADR-218, l'ADR-219, l'ADR-236, l'ADR-241 et l'ADR-242"
                                : version >= 22 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171,"
                                        + " l'ADR-174, l'ADR-182, l'ADR-188, l'ADR-190, l'ADR-192, l'ADR-204,"
                                        + " l'ADR-206, l'ADR-208, l'ADR-209, l'ADR-211, l'ADR-213, l'ADR-214, l'ADR-215,"
                                        + " l'ADR-216, l'ADR-217, l'ADR-218, l'ADR-219, l'ADR-236, l'ADR-241, l'ADR-242 et l'ADR-246"
                                : version >= 20 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171,"
                                        + " l'ADR-174, l'ADR-182, l'ADR-188, l'ADR-190, l'ADR-192, l'ADR-204,"
                                        + " l'ADR-206, l'ADR-208, l'ADR-209, l'ADR-211, l'ADR-213, l'ADR-214, l'ADR-215,"
                                        + " l'ADR-216, l'ADR-217, l'ADR-218, l'ADR-219, l'ADR-236 et l'ADR-241"
                                : version >= 19 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171,"
                                        + " l'ADR-174, l'ADR-182, l'ADR-188, l'ADR-190, l'ADR-192, l'ADR-204,"
                                        + " l'ADR-206, l'ADR-208, l'ADR-209, l'ADR-211, l'ADR-213, l'ADR-214, l'ADR-215,"
                                        + " l'ADR-216, l'ADR-217, l'ADR-218, l'ADR-219 et l'ADR-236"
                                : version >= 18 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171,"
                                        + " l'ADR-174, l'ADR-182, l'ADR-188, l'ADR-190, l'ADR-192, l'ADR-204,"
                                        + " l'ADR-206, l'ADR-208, l'ADR-209, l'ADR-211, l'ADR-213, l'ADR-214, l'ADR-215,"
                                        + " l'ADR-216, l'ADR-217, l'ADR-218 et l'ADR-219"
                                : version == 17 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171,"
                                        + " l'ADR-174, l'ADR-182, l'ADR-188, l'ADR-190, l'ADR-192, l'ADR-204,"
                                        + " l'ADR-206, l'ADR-208, l'ADR-209, l'ADR-211, l'ADR-214, l'ADR-215, l'ADR-216,"
                                        + " l'ADR-217, l'ADR-218 et l'ADR-219"
                                : version >= 15 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171,"
                                        + " l'ADR-174, l'ADR-182, l'ADR-188, l'ADR-190, l'ADR-192, l'ADR-204,"
                                        + " l'ADR-206, l'ADR-208, l'ADR-209, l'ADR-214 et l'ADR-216"
                                : version == 16 ? ", l'ADR-151 D3, l'ADR-163 D2, l'ADR-167, l'ADR-170, l'ADR-171,"
                                        + " l'ADR-174, l'ADR-182, l'ADR-188, l'ADR-190, l'ADR-192, l'ADR-204,"
                                        + " l'ADR-206, l'ADR-208, l'ADR-209, l'ADR-211, l'ADR-214, l'ADR-215 et l'ADR-216"
                                : "")
                        + ". AXION vérifie en plus, au chargement, "
                        + "ce que JSON Schema n'exprime pas : unicité des noms par catégorie "
                        + "(x-axion-declares), résolution des références internes "
                        + "(x-axion-refers), liaison entre deux parts distinctes, absence de "
                        + "cycle de zones parentes, module vehicles actif pour kind vehicle. Les "
                        + "noms d'asset (node, mesh, région, clip, os, collider) se résolvent "
                        + "contre l'asset compilé, un groupe de collision tiers contre le "
                        + "registre axion:collision_group (x-axion-registry). Un plafond d'assembly dépassé porte E-3050 "
                        + "(x-axion-code), une version de schéma inconnue E-7003, toute autre "
                        + "faute E-7001.");

        JsonObject root = node(SchemaOne.rootOf(version));
        for (Map.Entry<String, JsonElement> member : root.entrySet()) {
            document.add(member.getKey(), member.getValue());
        }

        // Ces trois champs sont vérifiés avant le parcours de l'arbre, avec leurs
        // codes propres : l'arbre les porte comme valeurs quelconques, le schéma
        // publié leur rend leur forme.
        JsonObject properties = document.getAsJsonObject("properties");
        properties.add("schema", schemaField(version));
        properties.add("asset", assetField());
        properties.add("kind", kindField());
        return document;
    }

    private static JsonObject node(SchemaNode node) {
        JsonObject out = new JsonObject();
        if (node instanceof Any) {
            return out;
        }
        if (node instanceof Nullable nullable) {
            JsonArray choices = new JsonArray();
            choices.add(node(nullable.node()));
            JsonObject nothing = new JsonObject();
            nothing.addProperty("type", "null");
            choices.add(nothing);
            out.add("anyOf", choices);
        } else if (node instanceof Obj object) {
            out.addProperty("type", "object");
            JsonObject properties = new JsonObject();
            JsonArray required = new JsonArray();
            for (Map.Entry<String, Field> field : object.fields().entrySet()) {
                properties.add(field.getKey(), node(field.getValue().node()));
                if (field.getValue().required()) {
                    required.add(field.getKey());
                }
            }
            out.add("properties", properties);
            if (required.size() > 0) {
                out.add("required", required);
            }
            if (object.addons() != null) {
                // ADR-174 D6 : les clés qu'un mod enregistre.
                JsonObject patterns = new JsonObject();
                patterns.add(ID_PATTERN, node(object.addons()));
                out.add("patternProperties", patterns);
            }
            out.addProperty("additionalProperties", false);
        } else if (node instanceof Arr array) {
            out.addProperty("type", "array");
            out.add("items", node(array.item()));
            if (array.min() > 0) {
                out.addProperty("minItems", array.min());
            }
            if (array.max() != Integer.MAX_VALUE) {
                out.addProperty("maxItems", array.max());
                if (array.limit()) {
                    out.addProperty("x-axion-code", "E-3050");
                }
            }
        } else if (node instanceof Dict dict) {
            out.addProperty("type", "object");
            JsonObject keys = text(dict.key());
            // `size()` et non `isEmpty()` : Minecraft 1.20.1 embarque un Gson
            // antérieur à `JsonObject.isEmpty()`.
            if (keys.size() > 0) {
                keys.addProperty("type", "string");
                out.add("propertyNames", keys);
            }
            out.add("additionalProperties", node(dict.value()));
            if (dict.max() != Integer.MAX_VALUE) {
                out.addProperty("maxProperties", dict.max());
                out.addProperty("x-axion-code", "E-3050");
            }
        } else if (node instanceof Text text) {
            out.addProperty("type", "string");
            for (Map.Entry<String, JsonElement> member : text(text.rule()).entrySet()) {
                out.add(member.getKey(), member.getValue());
            }
        } else if (node instanceof Num number) {
            out.addProperty("type", number.integer() ? "integer" : "number");
            if (Double.isFinite(number.min())) {
                out.add(number.exclusiveMin() ? "exclusiveMinimum" : "minimum", bound(number.min()));
            }
            if (Double.isFinite(number.max())) {
                out.add("maximum", bound(number.max()));
            }
        } else if (node instanceof Bool) {
            out.addProperty("type", "boolean");
        }
        return out;
    }

    /** Contraintes d'une chaîne, sans son type. */
    private static JsonObject text(TextRule rule) {
        JsonObject out = new JsonObject();
        if (rule instanceof TextRule.OneOf oneOf) {
            JsonArray values = new JsonArray();
            oneOf.values().forEach(values::add);
            out.add("enum", values);
        } else if (rule instanceof TextRule.OneOfOrAddon oneOf) {
            StringJoiner values = new StringJoiner("|", "^(?:", "|[a-z0-9_.-]+:[a-z0-9/._-]+)$");
            oneOf.values().forEach(values::add);
            out.addProperty("pattern", values.toString());
        } else if (rule instanceof TextRule.OneOfOrChannel channels) {
            JsonArray builtin = new JsonArray();
            channels.values().forEach(builtin::add);
            JsonObject names = new JsonObject();
            names.add("enum", builtin);
            JsonObject ids = new JsonObject();
            ids.addProperty("pattern", ID_PATTERN);
            JsonArray either = new JsonArray();
            either.add(names);
            either.add(ids);
            out.add("anyOf", either);
        } else if (rule instanceof TextRule.Declares declares) {
            out.addProperty("pattern", NAME_PATTERN);
            out.addProperty("x-axion-declares", declares.category().jsonName());
        } else if (rule instanceof TextRule.Refers refers) {
            out.addProperty("pattern", NAME_PATTERN);
            out.addProperty("x-axion-refers", refers.category().jsonName());
        } else if (rule instanceof TextRule.Id) {
            out.addProperty("pattern", ID_PATTERN);
        } else if (rule instanceof TextRule.Word) {
            out.addProperty("pattern", "^" + dev.axion.physics.SpeedLimits.WORD.pattern() + "$");
        } else if (rule instanceof TextRule.Source source) {
            out.addProperty("pattern", sourcePattern(source.version()));
        } else if (rule instanceof TextRule.CollisionGroup group) {
            JsonArray reserved = new JsonArray();
            group.reserved().forEach(reserved::add);
            JsonObject names = new JsonObject();
            names.add("enum", reserved);
            JsonObject ids = new JsonObject();
            ids.addProperty("pattern", ID_PATTERN);
            JsonArray either = new JsonArray();
            either.add(names);
            either.add(ids);
            out.add("anyOf", either);
            out.addProperty("x-axion-registry", "axion:collision_group");
        }
        return out;
    }

    /**
     * {@return l'expression des sources procédurales de l'ANNEXE A.4}
     *
     * <p>Même grammaire que le vérificateur : famille, nom éventuel en ASCII
     * imprimable de 1 à 64 octets, champ fermé ; {@code var.<n>} admet tout nom
     * non vide. Familles et champs ne contiennent que {@code [a-z_]}, et
     * s'écrivent donc tels quels dans l'expression.
     */
    static String sourcePattern() {
        return sourcePattern(Integer.MAX_VALUE);
    }

    /**
     * {@return l'expression des sources au schéma {@code version} : les familles qu'il connaît (R-2410)}
     *
     * @param version le schéma
     */
    static String sourcePattern(int version) {
        StringJoiner alternatives = new StringJoiner("|", "^(?:", ")$");
        for (SourceFamily family : SchemaOne.SOURCES) {
            if (family.since() > version) {
                continue;
            }
            String fields = "(?:" + String.join("|", family.fieldsAt(version)) + ")";
            if (!family.named()) {
                alternatives.add(family.prefix() + "\\." + fields);
            } else if (family.fields().isEmpty()) {
                alternatives.add(family.prefix() + "\\..+");
            } else {
                alternatives.add(family.prefix() + "\\.[ -~]{1,64}\\." + fields);
            }
        }
        if (version >= 10) {
            // ADR-190 D1 : la source qu'un mod enregistre.
            alternatives.add(VehicleExtensions.ADDON_SOURCE.pattern());
        }
        return alternatives.toString();
    }

    private static JsonObject schemaField(int version) {
        JsonObject out = new JsonObject();
        out.addProperty("type", "integer");
        out.addProperty("const", version);
        out.addProperty("x-axion-code", "E-7003");
        return out;
    }

    private static JsonObject assetField() {
        JsonObject out = new JsonObject();
        out.addProperty("type", "string");
        out.addProperty("pattern", ASSET_PATTERN);
        return out;
    }

    private static JsonObject kindField() {
        JsonObject out = new JsonObject();
        out.addProperty("type", "string");
        JsonArray values = new JsonArray();
        for (AssemblyKind kind : AssemblyKind.values()) {
            values.add(kind.json());
        }
        out.add("enum", values);
        return out;
    }

    /** Une borne entière s'écrit sans décimale : {@code 64}, pas {@code 64.0}. */
    private static JsonPrimitive bound(double value) {
        if (value == Math.rint(value) && Math.abs(value) < 1e15) {
            return new JsonPrimitive((long) value);
        }
        return new JsonPrimitive(value);
    }
}

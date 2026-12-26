package dev.axion.forge;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import io.netty.buffer.Unpooled;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.FloatTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.FriendlyByteBuf;
import org.joml.Quaternionf;
import org.joml.Vector3f;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/** T-403, T-404 — C-50 : NBT de §22.2 et données d'apparition (R-703). */
class AssemblyTagsTest {

    @Test
    @DisplayName("A186 : la température d'une montgolfière, du moteur et d'un propulseur se garde par nom, bornée à la lecture")
    void temperaturesGardees() {
        CompoundTag stored = new CompoundTag();
        java.util.Map<String, Double> gardees = java.util.Map.of("envelope.ballon", 412.5, "engine", 363.0,
                "thruster.tuyere", 910.0);
        AssemblyTags.putTemperatures(stored, gardees);
        assertEquals(new java.util.TreeMap<>(gardees), AssemblyTags.temperatures(stored));
        // Rien à garder : la clé disparaît, un NBT ancien s'ouvre sans.
        AssemblyTags.putTemperatures(stored, java.util.Map.of());
        assertFalse(stored.contains(AssemblyTags.TEMPERATURES));
        assertEquals(java.util.Map.of(), AssemblyTags.temperatures(stored));
        // Un NBT ne fait pas foi : une valeur non finie ou négative est ignorée, une autre plafonnée à 10 000 K.
        CompoundTag tag = new CompoundTag();
        tag.putDouble("engine", Double.NaN);
        tag.putDouble("thruster.a", -3.0);
        tag.putDouble("thruster.b", 5.0e9);
        tag.putString("thruster.c", "chaud");
        stored.put(AssemblyTags.TEMPERATURES, tag);
        assertEquals(java.util.Map.of("thruster.b", 1.0e4), AssemblyTags.temperatures(stored));
        // L'entité les emporte : la clé suit le préfixe `axion:` d'extract et de restore.
        AssemblyTags.putTemperatures(stored, gardees);
        CompoundTag entite = new CompoundTag();
        AssemblyTags.restore(stored, entite);
        assertEquals(new java.util.TreeMap<>(gardees), AssemblyTags.temperatures(AssemblyTags.extract(entite)));
    }

    @Test
    @DisplayName("A181 : l'échelle des distances propre se garde dans axion:dscale ; une entrée fautive se lit absente, nommée")
    void echellePropreGardee() {
        dev.axion.api.physics.DistanceScale dix = dev.axion.api.physics.DistanceScale.of(10);
        dev.axion.api.physics.DistanceScale espace =
                new dev.axion.api.physics.DistanceScale(1000, dev.axion.api.physics.DistanceScale.Axes.ALL, 50, 500);
        CompoundTag stored = new CompoundTag();
        AssemblyTags.putOwnDistanceScales(stored, java.util.Map.of("vaisseaux:croisiere", espace, "rp:limiteur", dix));
        java.util.List<String> notes = new java.util.ArrayList<>();
        assertEquals(java.util.Map.of("vaisseaux:croisiere", espace, "rp:limiteur", dix),
                AssemblyTags.ownDistanceScales(stored, notes::add).asMap());
        assertTrue(notes.isEmpty(), notes.toString());
        CompoundTag table = stored.getCompound(AssemblyTags.OWN_DISTANCE_SCALES);
        table.put("Pas Une Cause", table.getCompound("rp:limiteur").copy());
        CompoundTag sous = table.getCompound("rp:limiteur").copy();
        sous.putDouble("scale", 0.5);
        table.put("mod:sous_un", sous);
        CompoundTag bande = table.getCompound("rp:limiteur").copy();
        bande.putDouble("near", 80);
        table.put("mod:bande", bande);
        CompoundTag axes = table.getCompound("rp:limiteur").copy();
        axes.putString("axes", "diagonale");
        table.put("mod:axes", axes);
        table.putString("mod:texte", "vite");
        assertEquals(java.util.Map.of("vaisseaux:croisiere", espace, "rp:limiteur", dix),
                AssemblyTags.ownDistanceScales(stored, notes::add).asMap());
        assertEquals(5, notes.size(), notes.toString());
        AssemblyTags.putOwnDistanceScales(stored, java.util.Map.of());
        assertFalse(stored.contains(AssemblyTags.OWN_DISTANCE_SCALES), "sans cause, la clé part");
        stored.putString(AssemblyTags.OWN_DISTANCE_SCALES, "x");
        assertTrue(AssemblyTags.ownDistanceScales(stored, notes::add).asMap().isEmpty());
    }

    @Test
    @DisplayName("A181 : l'échelle propre annoncée au client se relit telle quelle ; rien se lit rien")
    void echellePropreAnnoncee() {
        dev.axion.api.physics.DistanceScale espace =
                new dev.axion.api.physics.DistanceScale(1000, dev.axion.api.physics.DistanceScale.Axes.ALL, 50, 500);
        assertEquals(java.util.Optional.of(espace),
                AssemblyTags.announcedDistanceScale(AssemblyTags.distanceScaleAnnouncement(java.util.Optional.of(espace))));
        assertEquals(java.util.Optional.of(dev.axion.api.physics.DistanceScale.NONE),
                AssemblyTags.announcedDistanceScale(AssemblyTags.distanceScaleAnnouncement(
                        java.util.Optional.of(dev.axion.api.physics.DistanceScale.NONE))), "l'exemption s'annonce");
        assertEquals(java.util.Optional.empty(),
                AssemblyTags.announcedDistanceScale(AssemblyTags.distanceScaleAnnouncement(java.util.Optional.empty())));
        assertEquals(java.util.Optional.empty(), AssemblyTags.announcedDistanceScale(new CompoundTag()));
        CompoundTag faux = AssemblyTags.distanceScaleAnnouncement(java.util.Optional.of(espace));
        faux.putDouble("scale", -3);
        assertEquals(java.util.Optional.empty(), AssemblyTags.announcedDistanceScale(faux), "une annonce fautive : rien");
    }

    @Test
    @DisplayName("ADR-211 D4 : les vitesses forcées se gardent dans axion:vmax ; une entrée fautive se lit absente, nommée")
    void vitessesForceesGardees() {
        CompoundTag stored = new CompoundTag();
        AssemblyTags.putForcedSpeeds(stored, java.util.Map.of("missiles:booster", 3400.0, "rp:limiteur", 30.0));
        java.util.List<String> notes = new java.util.ArrayList<>();
        assertEquals(java.util.Map.of("missiles:booster", 3400.0, "rp:limiteur", 30.0),
                AssemblyTags.forcedSpeeds(stored, notes::add).asMap());
        assertTrue(notes.isEmpty(), notes.toString());
        stored.getCompound(AssemblyTags.FORCED_SPEEDS).putDouble("Pas Une Cause", 10);
        stored.getCompound(AssemblyTags.FORCED_SPEEDS).putDouble("mod:negative", -4);
        stored.getCompound(AssemblyTags.FORCED_SPEEDS).putString("mod:texte", "vite");
        assertEquals(java.util.Map.of("missiles:booster", 3400.0, "rp:limiteur", 30.0),
                AssemblyTags.forcedSpeeds(stored, notes::add).asMap());
        assertEquals(3, notes.size(), notes.toString());
        AssemblyTags.putForcedSpeeds(stored, java.util.Map.of());
        assertFalse(stored.contains(AssemblyTags.FORCED_SPEEDS), "sans cause, la clé part");
        stored.putString(AssemblyTags.FORCED_SPEEDS, "x");
        assertTrue(AssemblyTags.forcedSpeeds(stored, notes::add).asMap().isEmpty());
    }

    @Test
    @DisplayName("ADR-171 D7, R-692 : les attaches posées se gardent dans axion:atts et se relisent ; un NBT ne fait pas foi")
    void attachesGardees() {
        java.util.UUID autre = new java.util.UUID(7, 9);
        java.util.List<dev.axion.attach.AttachmentRecord> posees = java.util.List.of(
                new dev.axion.attach.AttachmentRecord("attelage", autre, "timon", null, "hitch", Double.NaN, "axion", 3,
                        Double.NaN),
                new dev.axion.attach.AttachmentRecord("treuil", null, null, new int[] {12, 64, -3}, "winch", 4.5,
                        "monaddon", 0, 1.5));
        CompoundTag stored = new CompoundTag();
        AssemblyTags.putAttachments(stored, posees);
        java.util.List<dev.axion.attach.AttachmentRecord> relues = AssemblyTags.attachments(stored);
        assertEquals(2, relues.size());
        assertEquals("attelage", relues.get(0).socket());
        assertEquals(autre, relues.get(0).other());
        assertEquals("timon", relues.get(0).otherSocket());
        assertTrue(Double.isNaN(relues.get(0).length()), "une rotule n'a pas de longueur");
        assertTrue(relues.get(1).anchored());
        assertEquals(java.util.List.of(12, 64, -3), java.util.Arrays.stream(relues.get(1).anchor()).boxed().toList());
        assertEquals(4.5, relues.get(1).length());
        assertEquals("monaddon", relues.get(1).owner());
        // ADR-179 : la révision de l'autre se garde avec son socket ; absente, elle est inconnue et le reste se lit.
        assertEquals(3, relues.get(0).otherRevision());
        CompoundTag davant = stored.copy();
        davant.getList(AssemblyTags.ATTACHMENTS, Tag.TAG_COMPOUND).getCompound(0).remove("other_rev");
        assertEquals(0, AssemblyTags.attachments(davant).get(0).otherRevision());
        assertEquals("timon", AssemblyTags.attachments(davant).get(0).otherSocket());
        // Précision d'ADR-171 du 2026-12-08 : la consigne d'un treuil donnée par l'API se garde ; sans elle, ou illisible,
        // il n'y en a pas.
        assertEquals(1.5, relues.get(1).winchTarget());
        assertTrue(Double.isNaN(relues.get(0).winchTarget()), "une rotule n'a pas de consigne");
        assertFalse(stored.getList(AssemblyTags.ATTACHMENTS, Tag.TAG_COMPOUND).getCompound(0).contains("target"),
                "sans consigne, la clé n'est pas écrite");
        CompoundTag illisible = stored.copy();
        illisible.getList(AssemblyTags.ATTACHMENTS, Tag.TAG_COMPOUND).getCompound(1).putDouble("target", -2.0);
        assertTrue(Double.isNaN(AssemblyTags.attachments(illisible).get(1).winchTarget()), "négative, elle n'existe pas");
        illisible.getList(AssemblyTags.ATTACHMENTS, Tag.TAG_COMPOUND).getCompound(1).putDouble("target", Double.NaN);
        assertTrue(Double.isNaN(AssemblyTags.attachments(illisible).get(1).winchTarget()), "non finie non plus");

        // Une entrée sans autre extrémité ni bloc, ou au socket vide, est ignorée ; sans attache, la clé part.
        ListTag liste = stored.getList(AssemblyTags.ATTACHMENTS, Tag.TAG_COMPOUND);
        CompoundTag boiteuse = new CompoundTag();
        boiteuse.putString("socket", "x");
        boiteuse.putString("kind", "rope");
        boiteuse.putString("owner", "axion");
        liste.add(boiteuse);
        CompoundTag sansSocket = liste.getCompound(0).copy();
        sansSocket.putString("socket", "");
        liste.add(sansSocket);
        assertEquals(2, AssemblyTags.attachments(stored).size());
        AssemblyTags.putAttachments(stored, java.util.List.of());
        assertFalse(stored.contains(AssemblyTags.ATTACHMENTS));
    }

    @Test
    @DisplayName("T-403 : axion:v et axion:def s'écrivent, les autres clés d'AXION survivent")
    void nbtSansPerte() {
        CompoundTag charge = new CompoundTag();
        charge.putString("CustomName", "vanilla");
        charge.putInt("axion:v", 2);
        charge.putByteArray("axion:parts", new byte[] {1, 2, 3});

        CompoundTag gardees = AssemblyTags.extract(charge);
        assertFalse(gardees.contains("CustomName"), "une clé vanilla n'est pas à AXION");
        CompoundTag liees = AssemblyTags.bound(gardees, 0x1234L);

        CompoundTag sauvegarde = new CompoundTag();
        AssemblyTags.restore(liees, sauvegarde);
        assertEquals(dev.axion.entity.AssemblyBinding.NBT_SCHEMA, sauvegarde.getInt("axion:v"), "lié au schéma courant");
        assertEquals(0x1234L, sauvegarde.getLong("axion:def"));
        // Écrite par un composant à venir, relue par celui-ci : intacte.
        assertEquals(3, sauvegarde.getByteArray("axion:parts").length);
    }

    @Test
    @DisplayName("T-403 : un schéma postérieur est réécrit tel qu'il a été lu (R-1710)")
    void schemaPosterieurConserve() {
        CompoundTag charge = new CompoundTag();
        charge.putInt("axion:v", 10);
        charge.putLong("axion:def", 77L);
        charge.putString("axion:inconnue", "à garder");

        CompoundTag gardees = AssemblyTags.extract(charge);
        assertEquals(10, AssemblyTags.version(gardees).orElseThrow());
        assertEquals(77L, AssemblyTags.definition(gardees).orElseThrow());

        CompoundTag sauvegarde = new CompoundTag();
        AssemblyTags.restore(gardees, sauvegarde);
        assertEquals(charge, sauvegarde);
    }

    @Test
    @DisplayName("T-403 : une clé mal typée ne se lit pas comme une valeur")
    void clesMalTypees() {
        CompoundTag gardees = new CompoundTag();
        gardees.putString("axion:v", "2");
        gardees.putInt("axion:def", 5);
        assertTrue(AssemblyTags.version(gardees).isEmpty());
        assertTrue(AssemblyTags.definition(gardees).isEmpty());
    }

    @Test
    @DisplayName("T-404 : les données d'apparition font l'aller-retour, bornées")
    void donneesDApparition() {
        FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
        Quaternionf penche = new Quaternionf().rotateXYZ(0.3f, -0.7f, 0.1f);
        AssemblyTags.writeSpawn(buffer, new AssemblyTags.SpawnState("demo:caisse", true, penche,
                new Vector3f(-0.5f, -0.25f, -1f), new Vector3f(0.5f, 0.75f, 1f)));
        AssemblyTags.SpawnState lu = AssemblyTags.readSpawn(buffer);
        assertEquals("demo:caisse", lu.definitionId());
        assertTrue(lu.inert());
        assertTrue(penche.equals(lu.rotation(), 1e-6f), "ADR-150 D2 : la transformation complète à l'apparition");
        assertEquals(new Vector3f(-0.5f, -0.25f, -1f), lu.boundsMin());
        assertEquals(new Vector3f(0.5f, 0.75f, 1f), lu.boundsMax());
        assertEquals(0, buffer.readableBytes());

        // Sans emprise, ou avec une orientation nulle : la boîte provisoire, l'identité.
        FriendlyByteBuf sansEmprise = new FriendlyByteBuf(Unpooled.buffer());
        AssemblyTags.writeSpawn(sansEmprise, new AssemblyTags.SpawnState("demo:caisse", false,
                new Quaternionf(0, 0, 0, 0), null, null));
        AssemblyTags.SpawnState relu = AssemblyTags.readSpawn(sansEmprise);
        assertTrue(new Quaternionf().equals(relu.rotation(), 0f));
        assertNull(relu.boundsMin());
        // Une emprise retournée ou non finie n'est pas appliquée.
        FriendlyByteBuf retournee = new FriendlyByteBuf(Unpooled.buffer());
        AssemblyTags.writeSpawn(retournee, new AssemblyTags.SpawnState("demo:caisse", false, new Quaternionf(),
                new Vector3f(1, 0, 0), new Vector3f(-1, 1, 1)));
        assertNull(AssemblyTags.readSpawn(retournee).boundsMax());
        FriendlyByteBuf infinie = new FriendlyByteBuf(Unpooled.buffer());
        AssemblyTags.writeSpawn(infinie, new AssemblyTags.SpawnState("demo:caisse", false, new Quaternionf(),
                new Vector3f(Float.NaN, 0, 0), new Vector3f(1, 1, 1)));
        assertNull(AssemblyTags.readSpawn(infinie).boundsMin());

        // Une chaîne annoncée au-delà de la borne est refusée à la lecture.
        FriendlyByteBuf hostile = new FriendlyByteBuf(Unpooled.buffer());
        hostile.writeVarInt(AssemblyTags.MAX_ID_CHARS * 4 + 1);
        assertThrows(RuntimeException.class, () -> AssemblyTags.readSpawn(hostile));
    }

    @Test
    @DisplayName("§22.2 : axion:rot fait l'aller-retour, quatre flottants (x, y, z, w)")
    void orientationAllerRetour() {
        Quaternionf penche = new Quaternionf().rotateXYZ(0.6f, 0.2f, -0.4f);
        CompoundTag gardees = new CompoundTag();
        AssemblyTags.putRotation(gardees, penche);

        ListTag ecrite = gardees.getList(AssemblyTags.ROTATION, Tag.TAG_FLOAT);
        assertEquals(4, ecrite.size());
        assertEquals(penche.w(), ecrite.getFloat(3), 0.0f, "w en dernier (R-461)");

        CompoundTag sauvegarde = new CompoundTag();
        AssemblyTags.restore(gardees, sauvegarde);
        Quaternionf relue = AssemblyTags.rotation(AssemblyTags.extract(sauvegarde));
        assertTrue(relue.equals(penche, 1e-6f), () -> "relue : " + relue + ", écrite : " + penche);
    }

    @Test
    @DisplayName("§22.2 : sans orientation exploitable, le corps est droit")
    void orientationAbsenteOuInexploitable() {
        assertTrue(AssemblyTags.rotation(new CompoundTag()).equals(new Quaternionf(), 0.0f));

        CompoundTag nulle = new CompoundTag();
        AssemblyTags.putRotation(nulle, new Quaternionf(0, 0, 0, 0));
        assertTrue(AssemblyTags.rotation(nulle).equals(new Quaternionf(), 0.0f));

        CompoundTag nonFinie = new CompoundTag();
        AssemblyTags.putRotation(nonFinie, new Quaternionf(Float.NaN, 0, 0, 1));
        assertTrue(AssemblyTags.rotation(nonFinie).equals(new Quaternionf(), 0.0f));

        CompoundTag tronquee = new CompoundTag();
        ListTag trois = new ListTag();
        trois.add(FloatTag.valueOf(0));
        trois.add(FloatTag.valueOf(0));
        trois.add(FloatTag.valueOf(1));
        tronquee.put(AssemblyTags.ROTATION, trois);
        assertTrue(AssemblyTags.rotation(tronquee).equals(new Quaternionf(), 0.0f));
    }

    @Test
    @DisplayName("§22.2 : une orientation non normée est relue normée")
    void orientationNormalisee() {
        CompoundTag gardees = new CompoundTag();
        AssemblyTags.putRotation(gardees, new Quaternionf(0, 0, 0, 2));
        Quaternionf relue = AssemblyTags.rotation(gardees);
        assertEquals(1.0f, relue.lengthSquared(), 1e-6f);
    }

    @Test
    @DisplayName("ADR-167 D7, D9 : axion:ctrls garde les contrôleurs attachés dans leur ordre ; une entrée illisible est"
            + " ignorée, la liste vide retire la clé")
    void controleursAttaches() {
        CompoundTag gardees = new CompoundTag();
        AssemblyTags.putControllers(gardees, java.util.List.of("turbo:gestion", "abs:antiblocage"));
        assertEquals(java.util.List.of("turbo:gestion", "abs:antiblocage"), AssemblyTags.controllers(gardees));

        net.minecraft.nbt.ListTag liste = new net.minecraft.nbt.ListTag();
        for (String id : new String[] {"a:un", "Mal:forme", "sansespace", "a:un", "a:" + "x".repeat(300), "a:deux",
                "a:3", "a:4", "a:5", "a:6", "a:7", "a:8", "a:9"}) {
            liste.add(net.minecraft.nbt.StringTag.valueOf(id));
        }
        gardees.put(AssemblyTags.CONTROLLERS, liste);
        assertEquals(java.util.List.of("a:un", "a:deux", "a:3", "a:4", "a:5", "a:6", "a:7", "a:8"),
                AssemblyTags.controllers(gardees), "mal formés et doublon ignorés, huit au plus");

        AssemblyTags.putControllers(gardees, java.util.List.of());
        assertFalse(gardees.contains(AssemblyTags.CONTROLLERS), "sans contrôleur, pas de clé");
        assertEquals(java.util.List.of(), AssemblyTags.controllers(gardees));
    }

    @Test
    @DisplayName("ADR-194 D4 : la distance et le biais d'une assembly se gardent, l'un sans l'autre ; un NBT ne fait pas foi")
    void reglagesDeDessinGardes() {
        CompoundTag gardees = new CompoundTag();
        java.util.List<String> problemes = new java.util.ArrayList<>();
        var reglage = new dev.axion.render.InstanceView(java.util.OptionalDouble.of(200.25), java.util.OptionalInt.of(-2));
        AssemblyTags.putView(gardees, reglage);
        assertEquals(200.25, gardees.getDouble("axion:render_distance"));
        assertEquals(-2, gardees.getInt("axion:lod_bias"));
        assertEquals(reglage, AssemblyTags.view(gardees, problemes::add));
        assertTrue(problemes.isEmpty(), problemes::toString);

        AssemblyTags.putView(gardees, reglage.withRenderDistance(java.util.OptionalDouble.empty()));
        assertFalse(gardees.contains("axion:render_distance"), "absente : celle de la definition, sans clé");
        assertEquals(-2, gardees.getInt("axion:lod_bias"));

        gardees.putDouble("axion:render_distance", -4.0);
        gardees.putString("axion:lod_bias", "deux");
        assertEquals(dev.axion.render.InstanceView.NONE, AssemblyTags.view(gardees, problemes::add));
        assertEquals(2, problemes.size(), problemes::toString);
        assertTrue(problemes.get(0).contains("axion:render_distance"), problemes.get(0));
        assertTrue(problemes.get(1).contains("axion:lod_bias"), problemes.get(1));

        AssemblyTags.putView(gardees, dev.axion.render.InstanceView.NONE);
        assertTrue(gardees.isEmpty(), gardees::toString);
    }

    @Test
    @DisplayName("ADR-218 D6 : l'inverseur de la traction se garde par nom de bogie moteur dans axion:bogies, et suit un"
            + " renommage ; une entrée fautive se lit absente")
    void inverseurDeLaTractionGarde() {
        CompoundTag stored = new CompoundTag();
        AssemblyTags.putBogies(stored, java.util.List.of("moteur_arriere", "moteur_avant"));
        assertEquals(java.util.Set.of("moteur_arriere", "moteur_avant"), AssemblyTags.railReverse(stored));
        CompoundTag fautif = stored.getCompound(AssemblyTags.BOGIES);
        fautif.putString("texte", "arriere");
        fautif.put("vide", new CompoundTag());
        CompoundTag zero = new CompoundTag();
        zero.putByte("reverse", (byte) 0);
        fautif.put("zero", zero);
        assertEquals(java.util.Set.of("moteur_arriere", "moteur_avant"), AssemblyTags.railReverse(stored),
                "un texte, un compound vide et reverse 0 ne se lisent pas");
        AssemblyTags.putBogies(stored, java.util.List.of());
        assertFalse(stored.contains(AssemblyTags.BOGIES), "marche avant : la clé part");
        assertEquals(java.util.Set.of(), AssemblyTags.railReverse(stored));

        AssemblyTags.putBogies(stored, java.util.List.of("moteur_avant"));
        dev.axion.definition.Revisions revisions = dev.axion.definition.Revisions.of(com.google.gson.JsonParser
                .parseString("{\"schema\": 18, \"revision\": 2, \"migrations\": [ { \"from\": 1,"
                        + " \"rename\": { \"bogies\": { \"moteur_avant\": \"locomotive\" } } } ] }")
                .getAsJsonObject());
        AssemblyTags.rename(stored, revisions.migrations().get(0));
        assertEquals(java.util.Set.of("locomotive"), AssemblyTags.railReverse(stored));
    }

    @Test
    @DisplayName("ADR-216 D4 : les commandes de joint de l'API se gardent par nom dans axion:joint_commands, et suivent un"
            + " renommage ; une entrée fautive se lit absente")
    void commandesDeJointGardees() {
        CompoundTag stored = new CompoundTag();
        java.util.Map<String, dev.axion.api.assembly.JointCommand> tenues = java.util.Map.of(
                "fleche", dev.axion.api.assembly.JointCommand.target(0.5).withMaxForce(300),
                "rotation", dev.axion.api.assembly.JointCommand.speed(-1.0));
        AssemblyTags.putJointCommands(stored, tenues);
        assertEquals(tenues, AssemblyTags.jointCommands(stored));
        stored.getCompound(AssemblyTags.JOINT_COMMANDS).putString("texte", "vite");
        stored.getCompound(AssemblyTags.JOINT_COMMANDS).put("vide", new CompoundTag());
        CompoundTag infini = new CompoundTag();
        infini.putDouble("speed", Double.NaN);
        stored.getCompound(AssemblyTags.JOINT_COMMANDS).put("infini", infini);
        assertEquals(tenues, AssemblyTags.jointCommands(stored));
        AssemblyTags.putJointCommands(stored, java.util.Map.of());
        assertFalse(stored.contains(AssemblyTags.JOINT_COMMANDS), "sans commande, la clé part");

        AssemblyTags.putJointCommands(stored, tenues);
        dev.axion.definition.Revisions revisions = dev.axion.definition.Revisions.of(com.google.gson.JsonParser
                .parseString("{\"schema\": 15, \"revision\": 2, \"migrations\": [ { \"from\": 1,"
                        + " \"rename\": { \"joints\": { \"fleche\": \"mat\" } } } ] }")
                .getAsJsonObject());
        AssemblyTags.rename(stored, revisions.migrations().get(0));
        assertEquals(java.util.Set.of("mat", "rotation"), AssemblyTags.jointCommands(stored).keySet());
    }

    @org.junit.jupiter.api.Test
    @org.junit.jupiter.api.DisplayName("CAP-100 : la position des roues escamotables se garde par nom de roue, bornée, absente sans aucune")
    void escamotage() {
        net.minecraft.nbt.CompoundTag tag = new net.minecraft.nbt.CompoundTag();
        AssemblyTags.putRetractions(tag, java.util.Map.of("jambe_g", 1.0, "jambe_d", 0.25));
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Map.of("jambe_g", 1.0, "jambe_d", 0.25),
                AssemblyTags.retractions(tag));
        org.junit.jupiter.api.Assertions.assertTrue(AssemblyTags.wheels(tag).isEmpty(), "l'usure a sa clé");
        net.minecraft.nbt.CompoundTag hostile = tag.getCompound(AssemblyTags.RETRACTIONS);
        hostile.putDouble("jambe_g", 7.0);
        hostile.putDouble("jambe_d", Double.NaN);
        org.junit.jupiter.api.Assertions.assertEquals(java.util.Map.of("jambe_g", 1.0, "jambe_d", 0.0),
                AssemblyTags.retractions(tag));
        AssemblyTags.putRetractions(tag, java.util.Map.of());
        org.junit.jupiter.api.Assertions.assertFalse(tag.contains(AssemblyTags.RETRACTIONS));
    }
}

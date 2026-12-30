package dev.axion.forge.net;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import dev.axion.net.NetProtocol;
import net.minecraftforge.network.NetworkRegistry;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * T-419 — R-1630 : un client sans AXION est refusé, avec un message de Forge.
 *
 * <p>Forge présente au prédicat du canal la version annoncée par l'autre extrémité, ou ses propres
 * marqueurs quand le canal manque ({@link NetworkRegistry#ABSENT}) ou que le client est vanilla
 * ({@link NetworkRegistry#ACCEPTVANILLA}). Ces marqueurs sont lus ici chez Forge, pas recopiés : s'ils
 * changeaient, le test suivrait.
 */
class AxionChannelTest {

    @Test
    @DisplayName("T-419 : seul un pair AXION-4 est accepté ; canal absent et client vanilla sont refusés")
    void t419_unClientSansAxionEstRefuse() {
        assertTrue(NetProtocol.accepts(NetProtocol.VERSION));
        assertTrue(NetProtocol.accepts("AXION-43"), "A412 : le régime de l'arbre des propulseurs monte le protocole");
        assertFalse(NetProtocol.accepts("AXION-42"), "protocole de la déformation, antérieur au régime de l'arbre");
        assertFalse(NetProtocol.accepts("AXION-40"), "protocole de l'escamotage des roues, antérieur aux sources de dégâts");
        assertFalse(NetProtocol.accepts("AXION-37"), "protocole des rotations sur 48 bits, antérieur à cet azimut");
        assertFalse(NetProtocol.accepts("AXION-36"), "protocole de la phase des pattes, antérieur aux rotations sur 48 bits");
        assertFalse(NetProtocol.accepts("AXION-34"), "protocole du terrain de la dimension, antérieur à l'échelle propre");
        assertFalse(NetProtocol.accepts("AXION-33"), "protocole des bogies et des pattes, antérieur au terrain");
        assertFalse(NetProtocol.accepts("AXION-32"), "protocole des vitesses larges et des rafales, antérieur aux bogies");
        assertFalse(NetProtocol.accepts("AXION-31"), "protocole des densités de fluide, antérieur aux vitesses"
                + " larges");
        assertFalse(NetProtocol.accepts("AXION-30"), "protocole des moteurs commandés, antérieur aux densités de"
                + " fluide");
        assertFalse(NetProtocol.accepts("AXION-29"), "protocole de l'environnement, antérieur aux moteurs commandés");
        assertFalse(NetProtocol.accepts("AXION-28"), "protocole du regard et de la souris, antérieur à"
                + " l'environnement");
        assertFalse(NetProtocol.accepts("AXION-26"), "protocole de l'échelle des distances, antérieur aux entrées de vol");
        assertFalse(NetProtocol.accepts("AXION-25"), "protocole des lectures envoyées, antérieur à l'échelle des distances");
        assertFalse(NetProtocol.accepts("AXION-24"), "protocole des propulseurs, antérieur aux lectures envoyées");
        assertFalse(NetProtocol.accepts("AXION-23"), "protocole des réglages de dessin, antérieur aux propulseurs");
        assertFalse(NetProtocol.accepts("AXION-22"), "protocole des données des mods, antérieur aux réglages de dessin");
        assertFalse(NetProtocol.accepts("AXION-21"), "protocole de la place envoyée, antérieur aux données des mods");
        assertFalse(NetProtocol.accepts("AXION-20"), "protocole des entités portées, antérieur à la place envoyée");
        assertFalse(NetProtocol.accepts("AXION-17"), "protocole des réserves, antérieur aux moteurs électriques");
        assertFalse(NetProtocol.accepts("AXION-16"), "protocole du mouillé, antérieur aux réserves");
        assertFalse(NetProtocol.accepts("AXION-15"), "protocole de l'usure des pneus, antérieur au mouillé");
        assertFalse(NetProtocol.accepts("AXION-14"), "protocole de l'énergie du véhicule, antérieur à l'usure des pneus");
        assertFalse(NetProtocol.accepts("AXION-13"), "protocole des événements de contenu, antérieur à l'énergie");
        assertFalse(NetProtocol.accepts("AXION-12"), "protocole des réglages des attaches, antérieur aux événements");
        assertFalse(NetProtocol.accepts("AXION-11"), "protocole des attaches, antérieur à leurs réglages");
        assertFalse(NetProtocol.accepts("AXION-10"), "protocole de la cadence, antérieur aux attaches");
        assertFalse(NetProtocol.accepts("AXION-9"), "protocole des correspondances, antérieur à la cadence");
        assertFalse(NetProtocol.accepts("AXION-8"), "protocole des paramètres, antérieur aux correspondances");
        assertFalse(NetProtocol.accepts("AXION-7"), "protocole des addons exigés, antérieur aux paramètres");
        assertFalse(NetProtocol.accepts("AXION-6"), "protocole du véhicule, antérieur aux addons exigés");
        assertFalse(NetProtocol.accepts("AXION-5"), "protocole des roues, antérieur au véhicule");
        assertFalse(NetProtocol.accepts(NetworkRegistry.ABSENT.version()), "canal absent");
        assertFalse(NetProtocol.accepts(NetworkRegistry.ACCEPTVANILLA), "client vanilla");
        assertFalse(NetProtocol.accepts("AXION-1"), "version de protocole antérieure");
        assertFalse(NetProtocol.accepts("AXION-2"), "autre version de protocole");
        assertFalse(NetProtocol.accepts("axion-2"), "casse différente");
        assertFalse(NetProtocol.accepts(""));
        assertFalse(NetProtocol.accepts(null));
    }
}

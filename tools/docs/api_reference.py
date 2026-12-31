#!/usr/bin/env python3
"""Génère la liste des types d'`axion-api` dans docs/guides/API.md et API.en.md (34.3, ADR-101).

La liste se lit dans les sources de `java/axion-api` : paquet, nom, genre, stabilité, et, en français, la première
phrase de la Javadoc. La Javadoc est en français : la phrase anglaise de chaque type est dans `ANGLAIS`, ci-dessous, et
un type sans la sienne fait échouer.

    python tools/docs/api_reference.py            # réécrit les deux listes
    python tools/docs/api_reference.py --check    # échoue si une liste n'est pas à jour
"""

from __future__ import annotations

import re
import sys
from pathlib import Path

RACINE = Path(__file__).resolve().parents[2]
SOURCES = RACINE / "java" / "axion-api" / "src" / "main" / "java" / "dev" / "axion" / "api"
PAGES = {"fr": RACINE / "docs" / "guides" / "API.md", "en": RACINE / "docs" / "guides" / "API.en.md"}
DEBUT = "<!-- api:types:debut -->"
FIN = "<!-- api:types:fin -->"

# Les paquets dans l'ordre de lecture, et ce que chacun porte.
PAQUETS = [
    ("", "La façade, l'état du moteur, la version", "The facade, the engine state, the version"),
    ("content", "Déclarer du contenu et lire ce qui est chargé", "Declare content and read what is loaded"),
    ("assembly", "Les objets en jeu : créer, lire, agir, écouter", "The objects in the world: create, read, act, listen"),
    ("vehicle", "Les véhicules : état, conduite, contrôleurs", "Vehicles: state, driving, controllers"),
    ("attach", "Les attaches", "Attachments"),
    ("physics", "Les requêtes physiques", "Physics queries"),
    ("hud", "Le tableau de bord", "The dashboard"),
    ("input", "Les entrées du joueur : AXION ne fournit aucune touche", "The player's input: AXION provides no keys"),
    ("quality", "La qualité", "Quality"),
    ("damage", "La description d'un impact", "The description of an impact"),
    ("diag", "Le diagnostic", "Diagnostics"),
    ("testing", "Les tests d'un addon", "An addon's tests"),
]

ANGLAIS = {
    "ApiVersion": "Version of the public API, in semantic versioning.",
    "AxionApi": "The facade of AXION ENGINE's public API: `AxionApi.get()`.",
    "Experimental": "Marks an experimental API element: it may change.",
    "Internal": "Marks an element reserved to the implementation.",
    "RuntimeState": "Where the engine stands.",
    "Stable": "Marks a stable API element.",
    "StateCause": "One cause of the engine state.",
    "assembly/SeatLook": "Where the occupant of a seat is looking, in the seat's frame, in radians.",
    "content/AxionContent": "The names a mod uses to send its content to AXION through Forge's inter-mod messages.",
    "content/BlockMaterialMapping": "Block to physics material mappings written in Java.",
    "content/ChannelOutput": "What a procedural track hands to a mod's channel, on one frame.",
    "content/ChannelSink": "A mod's channel: a `procedural` track names it as its `channel`.",
    "content/CollisionGroup": "A collision group a mod declares.",
    "content/ContentKind": "The families of content a mod registers with AXION.",
    "content/ContentProvider": "A mod's content, as it declares it to AXION.",
    "content/ContentQuery": "What AXION did with the registered content: which definitions are loaded, and why another "
                            "was refused.",
    "content/ContentRegistrar": "What a `ContentProvider` receives: the means to declare its mod's content.",
    "content/CommandAuthorizer": "An optional adapter that says who may run AXION's commands, in place of the operator level (ADR-243 D12).",
    "content/DefinitionBuilder": "The builder of a definition: one method per schema field.",
    "content/DefinitionDescription": "What a loaded definition declares, as its document writes it.",
    "content/DefinitionDocument": "A definition built in Java: the same document as a JSON definition file.",
    "content/DefinitionRef": "A reference to a definition, by its id.",
    "content/DefinitionSection": "An extension section of a definition: an entry of `custom`.",
    "content/RegistryEntry": "A resolved entry of a content registry: a physics material or a tire, with the values "
                             "AXION applies.",
    "content/SectionValidator": "Judges a mod's extension sections.",
    "assembly/ActionHandler": "An action a mod adds to the closed list of a definition's actions.",
    "assembly/AnimationControl": "Drives an assembly's animations.",
    "assembly/Assembly": "A runtime assembly: the AXION object behind an `AxionEntity`.",
    "assembly/AssemblyListener": "Follows, on the server, assemblies appearing, disappearing, changing scale and touching a fluid.",
    "assembly/AssemblyService": "Spawns and finds assemblies.",
    "assembly/TerrainAhead": "How far the terrain ahead of an assembly is ready: the distance to the first chunk the world would not follow, and whether the whole horizon is ready.",
    "assembly/Launch": "How an assembly is spawned off a carrier: from a point of it, at its velocity there, plus an added velocity.",
    "assembly/ThrusterIngestListener": "Sees a thruster take an item or an entity into its intake, and may refuse it.",
    "attach/Release": "How a detached attachment is let go: with or without collision against its carrier until they are clear.",
    "assembly/CarryListener": "Follows, on the server, what gets onto an assembly and off it.",
    "assembly/Contact": "A contact of an assembly, as the engine reports it to its listeners.",
    "assembly/ContactListener": "Follows, on the server, the impacts of assemblies.",
    "assembly/ContentEventListener": "Receives the content events of assemblies, declared in `events`.",
    "assembly/CustomData": "Custom data a third-party mod attaches to an assembly.",
    "assembly/DriverInputListener": "Observes, on the server, what the driver of an assembly commands.",
    "assembly/Energy": "A vehicle's energy: its stores, as the native engine simulates them.",
    "assembly/EnergyStore": "One energy store of an assembly, named in `energy.stores`.",
    "assembly/FluidContact": "A body of an assembly touching a fluid, or leaving it: the trigger of a splash or a spray.",
    "assembly/InteractionHandler": "An interaction a mod adds to the closed list of a definition's interactions.",
    "assembly/InteractionListener": "Follows the interactions of assemblies on the server, and may refuse them.",
    "assembly/JointCommand": "A command to a joint motor (CAP-77): a target or a speed, a force and a speed limit; each "
                             "quantity present is commanded, one absent stays with what is under it.",
    "assembly/JointResult": "What became of a request on a joint: the command is held, or the request is refused and "
                            "changes nothing.",
    "assembly/JointView": "A joint of an assembly at one instant (CAP-77): its name, type, position and speed.",
    "assembly/Joints": "The joints of an assembly and the command of their motors (CAP-77): drive holds a command "
                       "until release.",
    "assembly/Loads": "The loads an assembly carries (CAP-34): what the game holds other than as a body, such as the earth in "
                      "a bucket or an inventory, and that must weigh.",
    "assembly/Modifier": "A modifier: what one cause does to a parameter of one instance.",
    "assembly/Nodes": "The state of an assembly's nodes, by their name in the model.",
    "assembly/Parameters": "The adjustable parameters of one assembly: mass, engine torque, brakes, tire grip...",
    "assembly/Seat": "A seat of an assembly, as its definition declares it.",
    "assembly/SeatListener": "Follows the seats of assemblies on the server, and may refuse a mount or a dismount.",
    "assembly/SeatResult": "What became of a request to seat an entity.",
    "assembly/Socket": "The place in the world of a socket a definition declares.",
    "assembly/SyncedDataListener": "Told, on the client, of a mod's data the server sends.",
    "assembly/Transform": "Position, orientation and scale of an assembly or of a node in the world.",
    "assembly/Variables": "The content variables of one assembly, as its definition declares them.",
    "vehicle/AddonSource": "A mod's procedural source, named `<modId>:<name>` wherever a source is named.",
    "vehicle/ControllerOutput": "What a controller writes for one tick; valid during its call only.",
    "vehicle/DriverInput": "What drives a vehicle: a seated player's input, or the one a mod sets.",
    "vehicle/VehicleControl": "A vehicle as the API sees it: its state, its controllers, its driving by a mod.",
    "vehicle/VehicleController": "A vehicle controller: each tick it reads the vehicle and writes its outputs.",
    "vehicle/BalanceView": "The balance of a two-wheeler at the start of a tick: fallen or not, and the lean it holds.",
    "vehicle/Rail": "The rails of a rail vehicle: its bogies at the start of a tick, putting it back on the track, derailing it.",
    "vehicle/RailTracks": "The tracks an assembly carries: its commanded sections and its switches, read and set.",
    "vehicle/RailProvider": "A mod's source of tracks for rail vehicles, asked for each held 16-block section.",
    "vehicle/RailListener": "Follows, on the server, the sections the bogies of a rail vehicle enter and leave, and their derailments.",
    "vehicle/LegListener": "Follows, on the server, the feet a walking vehicle plants and lifts, with the point, the block and the material of the ground (CAP-64).",
    "vehicle/LegsView": "The legs of a walking vehicle at one instant (CAP-64): each foot, its contact, the target of its step, the material of its ground, and the gait.",
    "vehicle/BodyView": "The state of one body of a vehicle at the start of a tick: attitude, velocities, contact, immersion.",
    "vehicle/TrackView": "The state of one track of a vehicle at the start of a tick: its band, its contact, its road wheels.",
    "vehicle/VehicleView": "The state of a vehicle at the start of a tick.",
    "vehicle/WheelView": "The state of one wheel at the start of a tick.",
    "attach/AttachmentListener": "Follows the attachments of the server, and may refuse them.",
    "attach/Attachments": "The attachments of an assembly: those of its sockets.",
    "attach/AttachResult": "What became of a request to attach.",
    "physics/PhysicsService": "A mod's physics queries against assemblies.",
    "physics/BoxHit": "What a box swept or overlapped against an assembly touched: the assembly, its body and collider, the fraction or depth, and the normal (ADR-243 D8).",
    "physics/DimensionEnvironment": "The environment of a dimension (CAP-83, ADR-214): its gravity, wind and air, each field optional.",
    "physics/DimensionEnvironmentSetting": "The environment in force in a dimension, and the source of each of its fields.",
    "physics/EnvironmentSample": "What the environment is at a point and an instant (ADR-214): the dimension's, its gusts and the mods' zones included.",
    "physics/EnvironmentZone": "An environment zone a mod declares in a dimension (ADR-214 D3, CAP-95): wind, gusts, air, gravity, rain, wetness and grip over a box, a sphere or the whole dimension.",
    "physics/EnvironmentZones": "The environment zones of a dimension, that mods declare (ADR-214 D3, CAP-95).",
    "physics/DimensionTerrain": "What terrain a dimension has, for a section whose chunk is not loaded (CAP-112).",
    "physics/DistanceScale": "The distance scale of a dimension (CAP-113, ADR-207): what a craft far from everything covers in blocks is its real speed divided by the scale.",
    "physics/DistanceScaleSetting": "The distance scale in force in a dimension, and the source that set it.",
    "physics/MassProperties": "The mass of an assembly, its dynamic bodies together: centre of mass and inertia tensor (CAP-114, ADR-211).",
    "physics/DimensionSpeedCap": "The speed cap in force in a dimension, and the source that set it (CAP-107, ADR-211).",
    "physics/SpeedLimit": "The effective top speed of an assembly, and the source that gives it (CAP-107, ADR-211).",
    "physics/FluidDensitySetting": "The density in force for a fluid type, and the source that set it (ADR-213).",
    "physics/RayExclusion": "What a ray goes through when it excludes an assembly.",
    "physics/RayHit": "What a ray hit.",
    "hud/DashboardCanvas": "The canvas of a dashboard widget: its rectangle on screen.",
    "hud/DashboardWidget": "A dashboard widget: what an addon draws for the player seated in a vehicle that names it.",
    "input/InputAction": "The actions a seated player triggers with a press, which the engine counts: gear up and down, mouse mode, mouse recentre.",
    "input/InputFrame": "What the player commands on one client tick: held commands, presses, attitude, free look; the frame an input provider fills.",
    "input/InputProvider": "A mod's source of input for vehicles: the engine asks it, every client tick, what the player commands; AXION provides no keys.",
    "quality/QualityForceResult": "What became of a request to force a quality level.",
    "quality/QualityHold": "A quality level a mod holds on this player until it releases it.",
    "quality/QualityListener": "Learns of every quality change.",
    "quality/QualityProfile": "What quality is worth right now, and why.",
    "quality/RenderQuality": "The rendering degradation steps taken on this player.",
    "quality/SimulationQuality": "The degradation tier of the simulation.",
    "quality/SubsystemQuality": "The level of one subsystem on this player.",
    "damage/ImpactFlag": "The nature of an impact.",
    "damage/ImpactSource": "The origin of an impact.",
    "damage/ImpactSpec": "The description of a physical impact.",
    "damage/ImpactSpecFactory": "Builds `ImpactSpec` builders; provided by the implementation.",
    "damage/DamageService": "A mod's damage: apply an impact to an assembly and read what it did, read and set part health, repair, read the log of heavy damage (CAP-11, ADR-243).",
    "damage/DamageListener": "A mod's say over damage: judge an impact (refuse or reduce it, never worsen it), judge physical impacts per assembly and tick, and receive heavy damage.",
    "damage/DamageEvent": "An impact an `DamageListener` judges before it is queued: its point, energy and author, which it can reduce or cancel.",
    "damage/DamageTicket": "The answer to an applied impact, resolved at the end of the tick: its `DamageOutcome`.",
    "damage/DamageOutcome": "What an impact did: the status, energy in, absorbed and remaining, whether it went through and where it left, the parts it hit and its author.",
    "damage/PartHit": "One part an impact hit, with its stage before and after, its health and the energy it absorbed.",
    "damage/PartView": "The health and stage of one part of an assembly.",
    "damage/DeformationView": "The metal of an assembly: where it went, per part and per region, and how to straighten it.",
    "damage/RegionView": "What one region of metal shows: its grid, how far its nodes went, its torn cells.",
    "damage/DamageRecord": "One line of the log of heavy damage: tick, dimension, assembly, part, energy, stages, health and author.",
    "diag/Diagnostics": "What the engine says about itself: its recent errors and its metrics.",
    "diag/ErrorReport": "An error AXION logged.",
    "diag/MetricReading": "The value of a metric at the time of the call.",
    "testing/AxionGameTests": "Helpers for an addon's GameTests, using the public API only.",
}

DECLARATION = re.compile(
    r"/\*\*((?:(?!\*/).)*)\*/\s*((?:@[\w.]+(?:\([^)]*\))?\s*)*)"
    r"public\s+(?:final\s+|abstract\s+|sealed\s+|non-sealed\s+)?(class|interface|record|enum|@interface)\s+(\w+)",
    re.S)
REFERENCE = re.compile(r"^(?:ADR-|CAP-|R-\d|C-\d|DM-|IF-|INV-|§|\d+\.\d|PARTIE |ANNEXE |table |SM-|T-\d|D\d+$)")


def nettoyer(javadoc: str) -> str:
    """{@return la première phrase d'une Javadoc, en Markdown, sans les renvois au cahier des charges}"""
    texte = " ".join(ligne.strip().lstrip("*").strip() for ligne in javadoc.splitlines())
    texte = re.split(r"<p>|<pre>|<ul>| @param | @return ", texte)[0].strip()
    # `{@code {…}}` porte des accolades : la plus longue portée équilibrée à un niveau.
    texte = re.sub(r"\{@code ((?:[^{}]|\{(?:[^{}]|\{[^{}]*\})*\})*)\}", r"`\1`", texte)
    texte = re.sub(r"\{@(?:link|linkplain) ([^\s}(]+(?:\([^)]*\))?)\s+([^}]*)\}", r"\2", texte)
    texte = re.sub(r"\{@(?:link|linkplain) ([^}]*)\}", lambda m: "`" + m.group(1).lstrip("#") + "`", texte)
    texte = re.sub(r"</?(?:strong|em|code)>", "", texte)
    texte = re.sub(r" (?:de l'ANNEXE A\.\d+|d'ADR-\d+(?: D\d+)?)", "", texte)

    def renvois(parentheses: re.Match) -> str:
        gardes = [partie for partie in parentheses.group(1).split(", ") if not REFERENCE.match(partie)]
        return " (" + ", ".join(gardes) + ")" if gardes else ""

    texte = re.sub(r" \(([^()]*)\)", renvois, texte)
    return re.split(r"(?<=\.)\s+(?=[A-ZÉÈÀÇÊ«`])", texte)[0].strip()


def types() -> dict[str, list[tuple[str, str, str, str]]]:
    """{@return par paquet, (nom, genre, stabilité, phrase française) de chaque type public}"""
    trouves: dict[str, list[tuple[str, str, str, str]]] = {}
    for source in sorted(SOURCES.rglob("*.java")):
        if source.name == "package-info.java":
            continue
        declaration = DECLARATION.search(source.read_text(encoding="utf-8"))
        if not declaration:
            continue  # Un type du paquet seul : il n'est pas de l'API.
        javadoc, annotations, genre, nom = declaration.groups()
        paquet = source.parent.relative_to(SOURCES).as_posix()
        paquet = "" if paquet == "." else paquet
        stabilite = ("@Stable" if "Stable" in annotations
                     else "@Experimental" if "Experimental" in annotations else "annotation")
        trouves.setdefault(paquet, []).append((nom, genre, stabilite, nettoyer(javadoc)))
    return trouves


def liste(langue: str) -> str:
    """{@return la liste des types en Markdown, dans une langue}"""
    trouves = types()
    connus = {paquet for paquet, _, _ in PAQUETS}
    inconnus = sorted(set(trouves) - connus)
    if inconnus:
        sys.exit(f"paquets sans titre dans {Path(__file__).name} : {', '.join(inconnus)}")
    cles = {f"{paquet}/{nom}".lstrip("/") for paquet, liste_ in trouves.items() for nom, *_ in liste_}
    manquants, perimes = sorted(cles - set(ANGLAIS)), sorted(set(ANGLAIS) - cles)
    if manquants or perimes:
        sys.exit(f"ANGLAIS, dans {Path(__file__).name} : sans phrase {manquants} ; sans type {perimes}")
    entete = ("| Type | Genre | Stabilité | Rôle |" if langue == "fr" else "| Type | Kind | Stability | Role |")
    lignes: list[str] = []
    for paquet, titre_fr, titre_en in PAQUETS:
        if paquet not in trouves:
            continue
        nom_paquet = "dev.axion.api" + (f".{paquet}" if paquet else "")
        titre = titre_fr if langue == "fr" else titre_en
        lignes += [f"### `{nom_paquet}`", "", f"{titre}.", "", entete, "|---|---|---|---|"]
        for nom, genre, stabilite, phrase in sorted(trouves[paquet]):
            role = phrase if langue == "fr" else ANGLAIS[f"{paquet}/{nom}".lstrip("/")]
            role = role.replace("|", "\\|")
            stabilite = "" if stabilite == "annotation" else f"`{stabilite}`"
            lignes.append(f"| `{nom}` | {genre.replace('@interface', 'annotation')} | {stabilite} | {role} |")
        lignes.append("")
    return "\n".join(lignes)


def main(argv: list[str]) -> int:
    verifier = argv[1:] == ["--check"]
    if argv[1:] and not verifier:
        print(__doc__)
        return 2
    perimees = []
    for langue, page in PAGES.items():
        brut = page.read_bytes().decode("utf-8")
        fin_de_ligne = "\r\n" if "\r\n" in brut else "\n"
        texte = brut.replace("\r\n", "\n")
        if DEBUT not in texte or FIN not in texte:
            sys.exit(f"{page} : marqueurs {DEBUT} et {FIN} absents")
        avant, reste = texte.split(DEBUT, 1)
        apres = reste.split(FIN, 1)[1]
        neuf = f"{avant}{DEBUT}\n\n{liste(langue)}\n{FIN}{apres}"
        if neuf == texte:
            continue
        if verifier:
            perimees.append(page.relative_to(RACINE).as_posix())
        else:
            page.write_bytes(neuf.replace("\n", fin_de_ligne).encode("utf-8"))
            print(f"{page.relative_to(RACINE).as_posix()} : liste réécrite")
    if perimees:
        print("liste des types périmée dans " + ", ".join(perimees) + " : python tools/docs/api_reference.py")
        return 1
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))

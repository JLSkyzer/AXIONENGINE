//! Annotations `axion` des `extras` glTF (PARTIE 8.2).
//!
//! Toutes les annotations vivent sous une clé unique `axion`. C'est **le seul
//! mécanisme d'annotation**, et il fonctionne sans l'addon Blender : un auteur
//! peut les écrire à la main dans les propriétés personnalisées.
//!
//! Deux règles gouvernent la lecture :
//!
//! - **R-911** : un extras inconnu est **conservé**, jamais interprété. Il part
//!   en section `EXTR` et l'API l'expose. Deviner ce qu'un auteur a voulu dire
//!   produirait un comportement que personne n'a demandé ;
//! - **R-913** : **aucune annotation n'est obligatoire.** Un GLB brut donne un
//!   asset complet ; les annotations contrôlent, elles n'activent pas. C'est
//!   pourquoi rien ici ne rend d'erreur sur une annotation absente.

use super::deform_notes::{
    face_mask, link_kind, DeclaredLink, DeclaredMode, DeclaredRegion, DeformNotes,
};
use core::fmt;

/// Rôle d'un node, tel que la PARTIE 8.2 les énumère.
#[derive(Debug, Clone, Copy, PartialEq, Eq, Default)]
pub enum NodeRole {
    /// Géométrie rendue. C'est le défaut.
    #[default]
    Mesh,
    /// Volume de collision.
    Collider,
    /// Roue.
    Wheel,
    /// Siège.
    Seat,
    /// Point d'attache nommé.
    Socket,
    /// Source de lumière.
    Light,
    /// Racine d'une part.
    PartRoot,
    /// Zone de dommage.
    DamageZone,
    /// Région de déformation.
    DeformRegion,
    /// Ancrage de tissu.
    ClothAnchor,
    /// Ensemble de particules.
    ParticleSet,
    /// Élément interne.
    Internal,
    /// Node non rendu.
    Hidden,
    /// Point de vue d'une vue fixe du véhicule (ADR-170 D3) : jamais rendu.
    Camera,
}

impl NodeRole {
    /// Traduit la valeur textuelle d'un `role`.
    ///
    /// Rend `None` sur un rôle inconnu. R-912 veut alors un avertissement et le
    /// défaut : c'est à l'appelant de le journaliser, ce module ne fait que
    /// lire.
    #[must_use]
    pub fn parse(value: &str) -> Option<Self> {
        Some(match value {
            "mesh" => NodeRole::Mesh,
            "collider" => NodeRole::Collider,
            "wheel" => NodeRole::Wheel,
            "seat" => NodeRole::Seat,
            "socket" => NodeRole::Socket,
            "light" => NodeRole::Light,
            "part_root" => NodeRole::PartRoot,
            "damage_zone" => NodeRole::DamageZone,
            "deform_region" => NodeRole::DeformRegion,
            "cloth_anchor" => NodeRole::ClothAnchor,
            "particle_set" => NodeRole::ParticleSet,
            "internal" => NodeRole::Internal,
            "hidden" => NodeRole::Hidden,
            "camera" => NodeRole::Camera,
            _ => return None,
        })
    }

    /// Nom du rôle, tel que la convention l'écrit.
    #[must_use]
    pub const fn name(self) -> &'static str {
        match self {
            NodeRole::Mesh => "mesh",
            NodeRole::Collider => "collider",
            NodeRole::Wheel => "wheel",
            NodeRole::Seat => "seat",
            NodeRole::Socket => "socket",
            NodeRole::Light => "light",
            NodeRole::PartRoot => "part_root",
            NodeRole::DamageZone => "damage_zone",
            NodeRole::DeformRegion => "deform_region",
            NodeRole::ClothAnchor => "cloth_anchor",
            NodeRole::ParticleSet => "particle_set",
            NodeRole::Internal => "internal",
            NodeRole::Hidden => "hidden",
            NodeRole::Camera => "camera",
        }
    }

    /// Indique si un node de ce rôle est rendu (R-910).
    ///
    /// Un collider, un socket, une zone de dommage, une région de déformation
    /// et un ancrage de tissu décrivent des volumes de travail : les afficher
    /// montrerait à l'utilisateur des boîtes que l'auteur n'a jamais voulu voir.
    #[must_use]
    pub const fn is_rendered(self) -> bool {
        !matches!(
            self,
            NodeRole::Collider
                | NodeRole::Socket
                | NodeRole::DamageZone
                | NodeRole::DeformRegion
                | NodeRole::ClothAnchor
                | NodeRole::Hidden
                | NodeRole::Camera
        )
    }
}

impl fmt::Display for NodeRole {
    fn fmt(&self, formatter: &mut fmt::Formatter<'_>) -> fmt::Result {
        formatter.write_str(self.name())
    }
}

/// Annotations lues sur un node.
///
/// Ce que ce type **n'interprète pas** : les régions de déformation, les
/// liaisons structurelles et les zones de dommage. Elles demandent de résoudre
/// des noms, de calculer des OBB et de construire un graphe — c'est C-28, et le
/// faire ici mélangerait la lecture d'un format avec la compilation d'un modèle.
/// Le JSON brut est conservé pour lui.
#[derive(Debug, Default, Clone, PartialEq)]
pub struct NodeAnnotations {
    /// Rôle déclaré, ou le défaut.
    pub role: NodeRole,
    /// Nom de la part d'appartenance.
    pub part: Option<String>,
    /// Matériau physique, par son identifiant.
    pub material: Option<String>,
    /// Forme de collision réclamée sur un node `role=collider` (C-32) :
    /// `auto_box`, `auto_sphere`, `auto_capsule`, `auto_convex`, `auto_compound`.
    /// Brut ici ; interprété par C-32, qui avertit sur une forme non prise en
    /// charge (R-912).
    pub collider_shape: Option<String>,
    /// Masse volumique déclarée du collider, en kg/m³ (C-32, R-622). À défaut, le
    /// défaut du générateur s'applique ; la validation C-22 exige `> 0`.
    pub collider_density: Option<f32>,
    /// Le collider est-il figé au refit (`no_refit`, R-623) ? Un châssis structurel
    /// que la déformation ne doit pas réajuster.
    pub collider_no_refit: bool,
    /// Niveaux de détail où le node apparaît.
    pub lod: Vec<u8>,
    /// Groupe de sommets portant le poids de déformation.
    pub deform_weight_group: Option<String>,
    /// Profil d'usure.
    pub wear_profile: Option<String>,
    /// Annotation textuelle brute, conservée telle quelle (R-911).
    ///
    /// Elle part en section `EXTR`. Ce qui n'est pas compris ici n'est pas
    /// perdu : C-28 y lira ce qui le concerne, et l'API l'expose au reste.
    pub raw: Option<String>,
    /// Ce que le node déclare de la déformation et de la structure : part, région, liaisons (C-28).
    pub deform: DeformNotes,
    /// Ce qui n'a pas pu être lu, pour journalisation (R-912).
    pub warnings: Vec<String>,
}

impl NodeAnnotations {
    /// Lit les annotations d'un objet `extras` glTF.
    ///
    /// L'objet est le JSON brut du node. Une clé `axion` absente rend les
    /// annotations par défaut, ce qui est le cas courant : R-913 veut qu'un GLB
    /// brut produise un asset complet.
    #[must_use]
    pub fn parse(extras: &str) -> Self {
        let mut annotations = Self {
            raw: Some(extras.to_owned()),
            ..Self::default()
        };

        let Some(axion) = object_value(extras, "axion") else {
            return annotations;
        };

        if let Some(role) = string_value(&axion, "role") {
            match NodeRole::parse(&role) {
                Some(parsed) => annotations.role = parsed,
                // R-912 : avertissement et défaut. Deviner reviendrait à
                // classer un node dans une catégorie que l'auteur n'a pas
                // choisie.
                None => annotations
                    .warnings
                    .push(format!("rôle « {role} » inconnu, « mesh » retenu")),
            }
        }
        annotations.part = string_value(&axion, "part");
        annotations.material = string_value(&axion, "material");
        annotations.collider_shape = string_value(&axion, "shape");
        annotations.collider_density = number_value(&axion, "density");
        annotations.collider_no_refit = bool_value(&axion, "no_refit").unwrap_or(false);
        annotations.deform_weight_group = string_value(&axion, "deform_weight_group");
        annotations.wear_profile = string_value(&axion, "wear_profile");
        annotations.lod = number_array(&axion, "lod");
        annotations.deform = parse_deform(
            &axion,
            &annotations.part,
            &annotations.deform_weight_group,
            annotations.role,
            &mut annotations.warnings,
        );

        annotations
    }
}

/// Lit les déclarations de déformation d'un objet `axion` (PARTIE 8.2). Une valeur illisible est dite et ignorée (R-912).
fn parse_deform(
    axion: &str,
    part: &Option<String>,
    weight_group: &Option<String>,
    role: NodeRole,
    warnings: &mut Vec<String>,
) -> DeformNotes {
    let mut notes = DeformNotes {
        part: part.clone(),
        part_root: role == NodeRole::PartRoot,
        weight_group: weight_group.clone(),
        no_deform: bool_value(axion, "no_deform").unwrap_or(false),
        ..DeformNotes::default()
    };
    if let Some(region) = object_value(axion, "deform_region") {
        let mut declared = DeclaredRegion {
            name: string_value(&region, "name"),
            thickness: number_value(&region, "thickness"),
            max_disp: number_value(&region, "max_disp"),
            allow_tear: bool_value(&region, "allow_tear").unwrap_or(false),
            ..DeclaredRegion::default()
        };
        if bool_value(&region, "allow_tear").is_none() && find_key(&region, "allow_tear").is_some()
        {
            warnings.push(
                "deform_region.allow_tear : vrai ou faux attendu, la région ne se déchire pas"
                    .to_owned(),
            );
        }
        let resolution = number_array(&region, "resolution");
        if resolution.len() == 3 {
            declared.resolution = Some([resolution[0], resolution[1], resolution[2]]);
        } else if find_key(&region, "resolution").is_some() {
            warnings.push(
                "deform_region.resolution : trois entiers de 0 à 255 attendus, ignorée".to_owned(),
            );
        }
        let (mask, refused) = face_mask(&string_array(&region, "anchor_faces"));
        declared.anchor_faces = mask;
        for name in refused {
            warnings.push(format!(
                "deform_region.anchor_faces : face « {name} » inconnue (-x, +x, -y, +y, -z, +z), ignorée"
            ));
        }
        match string_value(&region, "mode").as_deref() {
            None => {}
            Some("shell") => declared.mode = Some(DeclaredMode::Shell),
            Some("volume") => declared.mode = Some(DeclaredMode::Volume),
            Some(other) => warnings.push(format!(
                "deform_region.mode : « {other} » inconnu (shell, volume), l'automatique est gardé"
            )),
        }
        notes.region = Some(declared);
    }
    for link in object_array(axion, "structural_links") {
        let Some(to) = string_value(&link, "to") else {
            warnings.push("structural_links : liaison sans « to », ignorée".to_owned());
            continue;
        };
        let kind = match string_value(&link, "kind") {
            None => None,
            Some(name) => {
                let parsed = link_kind(&name);
                if parsed.is_none() {
                    warnings.push(format!(
                        "structural_links : nature « {name} » inconnue, la liaison par défaut est gardée"
                    ));
                }
                parsed
            }
        };
        notes.links.push(DeclaredLink {
            to,
            kind,
            capacity: number_value(&link, "capacity"),
            tensile: number_value(&link, "tensile"),
            shear: number_value(&link, "shear"),
            torque: number_value(&link, "torque"),
            propagation: number_value(&link, "propagation"),
        });
    }
    notes
}

/// Lit l'annotation `axion.loop` des `extras` d'une animation glTF (ADR-155, décision de Killian
/// du 2026-10-29) : le clip boucle-t-il ?
///
/// Facultative comme toute annotation (R-913) : absente, ou d'un autre type qu'un booléen, le
/// clip ne boucle pas — il joue une fois et tient sa dernière pose.
#[must_use]
pub fn animation_loops(extras: &str) -> bool {
    object_value(extras, "axion")
        .and_then(|axion| bool_value(&axion, "loop"))
        .unwrap_or(false)
}

/// Extrait la valeur d'une clé dont la valeur est un objet.
///
/// Un analyseur minimal, et volontairement : la table 32.2 écarte un analyseur
/// JSON du runtime, le JSON étant lu côté Java par Gson. Ce qui est cherché ici
/// tient en trois formes — une chaîne, un tableau de nombres, un objet — et le
/// reste est conservé brut pour qui saura le lire.
fn object_value(source: &str, key: &str) -> Option<String> {
    let start = find_key(source, key)?;
    let rest = &source[start..];
    let open = rest.find('{')?;

    let mut depth = 0usize;
    let mut in_string = false;
    let mut escaped = false;
    for (index, character) in rest[open..].char_indices() {
        if in_string {
            if escaped {
                escaped = false;
            } else if character == '\\' {
                escaped = true;
            } else if character == '"' {
                in_string = false;
            }
            continue;
        }
        match character {
            '"' => in_string = true,
            '{' => depth += 1,
            '}' => {
                depth -= 1;
                if depth == 0 {
                    return Some(rest[open..=open + index].to_owned());
                }
            }
            _ => {}
        }
    }
    None
}

/// Les objets d'un tableau d'objets : le texte de chacun, accolades comprises.
fn object_array(source: &str, key: &str) -> Vec<String> {
    let Some(start) = find_key(source, key) else {
        return Vec::new();
    };
    let rest = source[start..].trim_start();
    if !rest.starts_with('[') {
        return Vec::new();
    }
    let mut objects = Vec::new();
    let mut depth = 0usize;
    let mut open = 0usize;
    let mut in_string = false;
    let mut escaped = false;
    for (index, character) in rest.char_indices().skip(1) {
        if in_string {
            if escaped {
                escaped = false;
            } else if character == '\\' {
                escaped = true;
            } else if character == '"' {
                in_string = false;
            }
            continue;
        }
        match character {
            '"' => in_string = true,
            '{' => {
                if depth == 0 {
                    open = index;
                }
                depth += 1;
            }
            '}' => {
                depth = depth.saturating_sub(1);
                if depth == 0 {
                    objects.push(rest[open..=index].to_owned());
                }
            }
            ']' if depth == 0 => break,
            _ => {}
        }
    }
    objects
}

/// Les chaînes d'un tableau de chaînes.
fn string_array(source: &str, key: &str) -> Vec<String> {
    let Some(start) = find_key(source, key) else {
        return Vec::new();
    };
    let rest = source[start..].trim_start();
    if !rest.starts_with('[') {
        return Vec::new();
    }
    let Some(end) = rest.find(']') else {
        return Vec::new();
    };
    rest[1..end]
        .split(',')
        .filter_map(|item| {
            let item = item.trim();
            item.strip_prefix('"')
                .and_then(|inner| inner.strip_suffix('"'))
                .map(str::to_owned)
        })
        .collect()
}

/// Extrait la valeur d'une clé dont la valeur est une chaîne.
fn string_value(source: &str, key: &str) -> Option<String> {
    let start = find_key(source, key)?;
    let rest = source[start..].trim_start();
    let mut characters = rest.char_indices();
    if characters.next()?.1 != '"' {
        return None;
    }

    let mut value = String::new();
    let mut escaped = false;
    for (_, character) in characters {
        if escaped {
            value.push(match character {
                'n' => '\n',
                't' => '\t',
                'r' => '\r',
                other => other,
            });
            escaped = false;
            continue;
        }
        match character {
            '\\' => escaped = true,
            '"' => return Some(value),
            other => value.push(other),
        }
    }
    None
}

/// Extrait la valeur d'une clé dont la valeur est un tableau de nombres.
fn number_array(source: &str, key: &str) -> Vec<u8> {
    let Some(start) = find_key(source, key) else {
        return Vec::new();
    };
    let rest = source[start..].trim_start();
    if !rest.starts_with('[') {
        return Vec::new();
    }
    let Some(end) = rest.find(']') else {
        return Vec::new();
    };

    rest[1..end]
        .split(',')
        .filter_map(|item| item.trim().parse::<u8>().ok())
        .collect()
}

/// Extrait la valeur d'une clé dont la valeur est un nombre scalaire.
///
/// Lit le jeton jusqu'au prochain séparateur (`,`, `}`, `]` ou espace) et le
/// convertit ; rend `None` si la clé est absente ou le jeton non numérique.
fn number_value(source: &str, key: &str) -> Option<f32> {
    let start = find_key(source, key)?;
    let rest = source[start..].trim_start();
    let end = rest
        .find(|c: char| c == ',' || c == '}' || c == ']' || c.is_whitespace())
        .unwrap_or(rest.len());
    rest[..end].parse::<f32>().ok()
}

/// Extrait la valeur d'une clé dont la valeur est un booléen JSON.
fn bool_value(source: &str, key: &str) -> Option<bool> {
    let start = find_key(source, key)?;
    let rest = source[start..].trim_start();
    if rest.starts_with("true") {
        Some(true)
    } else if rest.starts_with("false") {
        Some(false)
    } else {
        None
    }
}

/// Position juste après le deux-points d'une clé.
///
/// Une occurrence qui n'est pas suivie d'un deux-points est une **valeur** — `"role": "deform_region"` —, pas la clé du même
/// nom : la lire comme une clé ferait prendre pour sa valeur ce qui suit la clé suivante.
fn find_key(source: &str, key: &str) -> Option<usize> {
    let needle = format!("\"{key}\"");
    let mut from = 0;
    while let Some(found) = source[from..].find(&needle) {
        let after = from + found + needle.len();
        let rest = &source[after..];
        let trimmed = rest.trim_start();
        if trimmed.starts_with(':') {
            return Some(after + (rest.len() - trimmed.len()) + 1);
        }
        from = after;
    }
    None
}

#[cfg(test)]
mod tests {
    use super::*;
    use ax_model::dm::integrity::LinkKind;

    const EXTRAS: &str = r#"{
      "axion": {
        "role": "collider",
        "shape": "auto_convex",
        "part": "fender_fl",
        "material": "axion:steel",
        "deform_weight_group": "axion_deform",
        "wear_profile": "axion:painted_steel",
        "lod": [0, 1, 2],
        "deform_region": { "name": "fender_fl", "resolution": [8, 6, 8] }
      }
    }"#;

    #[test]
    fn t227_les_annotations_connues_sont_lues() {
        let annotations = NodeAnnotations::parse(EXTRAS);

        assert_eq!(annotations.role, NodeRole::Collider);
        assert_eq!(annotations.collider_shape.as_deref(), Some("auto_convex"));
        assert_eq!(annotations.part.as_deref(), Some("fender_fl"));
        assert_eq!(annotations.material.as_deref(), Some("axion:steel"));
        assert_eq!(
            annotations.deform_weight_group.as_deref(),
            Some("axion_deform")
        );
        assert_eq!(
            annotations.wear_profile.as_deref(),
            Some("axion:painted_steel")
        );
        assert_eq!(annotations.lod, vec![0, 1, 2]);
        assert!(annotations.warnings.is_empty());
        // `EXTRAS` ne déclare ni densité ni no_refit : défauts.
        assert_eq!(annotations.collider_density, None);
        assert!(!annotations.collider_no_refit);
    }

    #[test]
    fn t227_la_densite_et_no_refit_du_collider_sont_lus() {
        let extras = r#"{ "axion": {
            "role": "collider", "shape": "auto_box",
            "density": 7850.0, "no_refit": true
        } }"#;
        let annotations = NodeAnnotations::parse(extras);
        assert_eq!(annotations.collider_density, Some(7850.0));
        assert!(annotations.collider_no_refit);

        // Une densité entière (sans point) se lit aussi ; no_refit absent → faux.
        let entier = NodeAnnotations::parse(r#"{"axion":{"role":"collider","density":1000}}"#);
        assert_eq!(entier.collider_density, Some(1000.0));
        assert!(!entier.collider_no_refit);
    }

    #[test]
    fn t227_ce_qui_n_est_pas_interprete_est_conserve() {
        // R-911 : conservé, jamais interprété. La région de déformation
        // demande de résoudre des noms et de calculer une OBB — c'est C-28.
        let annotations = NodeAnnotations::parse(EXTRAS);
        let raw = annotations.raw.expect("brut perdu");
        assert!(raw.contains("deform_region"), "{raw}");
        assert!(raw.contains("resolution"), "{raw}");
    }

    #[test]
    fn t227_un_role_inconnu_donne_le_defaut_et_un_avertissement() {
        // R-912 : avertissement et défaut. Deviner classerait le node dans une
        // catégorie que l'auteur n'a pas choisie.
        let annotations = NodeAnnotations::parse(r#"{"axion": {"role": "teleporteur"}}"#);

        assert_eq!(annotations.role, NodeRole::Mesh);
        assert_eq!(annotations.warnings.len(), 1);
        assert!(annotations.warnings[0].contains("teleporteur"));
    }

    #[test]
    fn t227_un_asset_sans_annotation_est_complet() {
        // R-913 : aucune annotation n'est obligatoire.
        let annotations = NodeAnnotations::parse("{}");

        assert_eq!(annotations.role, NodeRole::Mesh);
        assert!(annotations.part.is_none());
        assert!(annotations.lod.is_empty());
        assert!(annotations.warnings.is_empty());
    }

    #[test]
    fn t227_les_extras_d_un_autre_mod_ne_sont_pas_lus() {
        let annotations = NodeAnnotations::parse(r#"{"autreMod": {"role": "collider"}}"#);

        // La clé `axion` est le seul mécanisme d'annotation : lire celle d'un
        // voisin reviendrait à interpréter ses données.
        assert_eq!(annotations.role, NodeRole::Mesh);
        assert!(annotations.raw.is_some());
    }

    #[test]
    fn t227_les_roles_non_rendus_sont_ceux_de_r910() {
        for role in [
            NodeRole::Collider,
            NodeRole::Socket,
            NodeRole::DamageZone,
            NodeRole::DeformRegion,
            NodeRole::ClothAnchor,
            NodeRole::Hidden,
            NodeRole::Camera,
        ] {
            assert!(!role.is_rendered(), "{role} rendu à tort");
        }
        for role in [
            NodeRole::Mesh,
            NodeRole::Wheel,
            NodeRole::Seat,
            NodeRole::Light,
            NodeRole::PartRoot,
            NodeRole::Internal,
            NodeRole::ParticleSet,
        ] {
            assert!(role.is_rendered(), "{role} masqué à tort");
        }
    }

    #[test]
    fn t227_tous_les_roles_de_la_convention_sont_reconnus() {
        let attendus = [
            "mesh",
            "collider",
            "wheel",
            "seat",
            "socket",
            "light",
            "part_root",
            "damage_zone",
            "deform_region",
            "cloth_anchor",
            "particle_set",
            "internal",
            "hidden",
            "camera",
        ];
        for nom in attendus {
            let role = NodeRole::parse(nom).unwrap_or_else(|| panic!("{nom} non reconnu"));
            assert_eq!(role.name(), nom);
        }
        assert_eq!(attendus.len(), 14);
    }

    #[test]
    fn t227_une_valeur_du_mauvais_type_ne_fait_pas_echouer_la_lecture() {
        // R-912 : le défaut, jamais un refus — sauf incohérence de l'asset, que
        // le validateur constatera.
        let annotations = NodeAnnotations::parse(r#"{"axion": {"role": 42, "lod": "non"}}"#);
        assert_eq!(annotations.role, NodeRole::Mesh);
        assert!(annotations.lod.is_empty());
    }

    #[test]
    fn la_boucle_d_une_animation_se_lit_et_vaut_non_par_defaut() {
        assert!(animation_loops(r#"{"axion": {"loop": true}}"#));
        assert!(!animation_loops(r#"{"axion": {"loop": false}}"#));
        assert!(!animation_loops(r#"{"axion": {}}"#));
        assert!(
            !animation_loops(r#"{"loop": true}"#),
            "hors de la clé axion"
        );
        assert!(!animation_loops(r#"{"axion": {"loop": "oui"}}"#));
    }

    #[test]
    fn t227_une_chaine_echappee_se_lit() {
        let annotations = NodeAnnotations::parse(r#"{"axion": {"part": "aile \"avant\" gauche"}}"#);
        assert_eq!(annotations.part.as_deref(), Some("aile \"avant\" gauche"));
    }

    #[test]
    fn t227_une_accolade_dans_une_chaine_ne_ferme_pas_l_objet() {
        let annotations =
            NodeAnnotations::parse(r#"{"axion": {"part": "}", "material": "acier"}}"#);
        // Sans suivi des chaînes, l'objet se fermerait sur l'accolade citée et
        // le matériau serait perdu.
        assert_eq!(annotations.material.as_deref(), Some("acier"));
    }

    #[test]
    fn c28_une_region_declaree_se_lit_champ_par_champ() {
        let lu = NodeAnnotations::parse(
            r#"{ "axion": { "part": "aile", "deform_region": {
                 "name": "aile_g", "resolution": [8, 6, 8], "thickness": 0.0012, "max_disp": 0.18,
                 "anchor_faces": ["-x", "+z"], "mode": "shell" } } }"#,
        );
        assert!(lu.warnings.is_empty(), "{:?}", lu.warnings);
        let region = lu.deform.region.expect("une région");
        assert_eq!(region.name.as_deref(), Some("aile_g"));
        assert_eq!(region.resolution, Some([8, 6, 8]));
        assert_eq!(region.thickness, Some(0.0012));
        assert_eq!(region.max_disp, Some(0.18));
        // Bits : -x = 0, +x = 1, -y = 2, +y = 3, -z = 4, +z = 5.
        assert_eq!(region.anchor_faces, 0b10_0001);
        assert_eq!(region.mode, Some(DeclaredMode::Shell));
        assert_eq!(lu.deform.part.as_deref(), Some("aile"));
    }

    #[test]
    fn c28_une_valeur_illisible_est_dite_et_ignoree() {
        let lu = NodeAnnotations::parse(
            r#"{ "axion": { "deform_region": {
                 "resolution": [8, 6], "anchor_faces": ["haut"], "mode": "coque" } } }"#,
        );
        let region = lu.deform.region.expect("la région reste");
        assert_eq!(region.resolution, None);
        assert_eq!(region.anchor_faces, 0);
        assert_eq!(region.mode, None);
        assert_eq!(lu.warnings.len(), 3, "{:?}", lu.warnings);
    }

    #[test]
    fn c28_les_liaisons_declarees_se_lisent_et_celles_sans_cible_sont_dites() {
        let lu = NodeAnnotations::parse(
            r#"{ "axion": { "structural_links": [
                 { "to": "caisse", "kind": "hinge", "capacity": 9000.0, "tensile": 22000.0 },
                 { "kind": "weld" },
                 { "to": "pare_chocs", "kind": "colle" } ] } }"#,
        );
        assert_eq!(lu.deform.links.len(), 2, "{:?}", lu.deform.links);
        let premiere = &lu.deform.links[0];
        assert_eq!(premiere.to, "caisse");
        assert_eq!(premiere.kind, Some(LinkKind::Hinge));
        assert_eq!(premiere.capacity, Some(9000.0));
        assert_eq!(premiere.tensile, Some(22000.0));
        assert_eq!(premiere.shear, None);
        // Une nature inconnue garde la liaison avec la nature par défaut, et le dit.
        assert_eq!(lu.deform.links[1].kind, None);
        assert_eq!(lu.warnings.len(), 2, "{:?}", lu.warnings);
    }

    #[test]
    fn c28_no_deform_et_le_groupe_de_poids_se_lisent() {
        let lu = NodeAnnotations::parse(
            r#"{ "axion": { "no_deform": true, "deform_weight_group": "axion_deform" } }"#,
        );
        assert!(lu.deform.no_deform);
        assert_eq!(lu.deform.weight_group.as_deref(), Some("axion_deform"));
        assert!(NodeAnnotations::parse(r#"{ "axion": {} }"#)
            .deform
            .is_empty());
    }

    #[test]
    fn c28_une_valeur_de_role_n_est_pas_prise_pour_une_cle() {
        // `"role": "deform_region"` porte le texte `"deform_region"` sans en être la clé : la région n'existe pas.
        let lu = NodeAnnotations::parse(r#"{ "axion": { "role": "deform_region", "part": "p" } }"#);
        assert_eq!(lu.role, NodeRole::DeformRegion);
        assert!(lu.deform.region.is_none());
        assert_eq!(find_key(r#"{ "a": "b" }"#, "b"), None);
        assert!(find_key(r#"{ "a": "b", "b" : 1 }"#, "b").is_some());
    }
}

mod mesh;
mod quarters;
mod textures;
use serde_json::{json, Value};
use std::{collections::BTreeMap, env, fs, path::Path};
use studio_actor_pack::{
    compile::{self, Anchor, CompileOptions},
    pack,
};
use studio_model::{math::sub, molang::EvalCtx, ChannelKind, Mat4, Model};

fn transform(m: Mat4) -> Vec<f32> {
    m.cols.into_iter().flatten().collect()
}
fn origin(m: &Model, b: Option<usize>) -> [f32; 3] {
    b.map_or([0.; 3], |i| m.bones[i].origin)
}
fn index(b: Option<usize>) -> i32 {
    b.map_or(-1, |i| i as i32)
}

fn skeleton(src: &str, id: &str, assets: &mut BTreeMap<String, Vec<u8>>) -> Result<Value, String> {
    let model = Model::from_bbmodel_str(src).map_err(|e| e.to_string())?;
    let mut samples = 0;
    for a in &model.animations {
        let duration = a.length + a.loop_delay + a.start_delay;
        if !(0.0..=300.0).contains(&duration) {
            return Err(format!("invalid duration: {}", a.name));
        }
        samples += (1 + (duration * 20.).ceil() as usize) * (a.tracks.len() + 64);
        if samples > 2_000_000 {
            return Err("animation budget exceeded".into());
        }
    }
    drop(model);
    let mut c = compile::compile(
        src,
        &CompileOptions {
            id: id.into(),
            namespace: "tickstage_model".into(),
            forward_neg_z: false,
            scale: 1.,
            max_parts: 64,
            actions: vec![],
            source_name: format!("{id}.bbmodel"),
            source_sha256: pack::sha256_hex(src.as_bytes()),
        },
    );
    // The cube exporter reports meshes separately. Preserve every other error.
    let has_mesh = c.errors().any(|d| d.code == "mesh_not_expressible");
    let mut failed = false;
    for d in &c.diagnostics {
        if has_mesh && matches!(d.code.as_str(), "mesh_not_expressible" | "no_geometry") {
            continue;
        }
        failed |= d.severity == "error";
        if d.severity != "info" && d.code != "sequence_texture_first_frame" {
            eprintln!("{id}: {d}")
        }
    }
    if failed {
        return Err(format!("{id}: geometry compilation failed"));
    }
    let m = &c.plan.model;
    let bones:Vec<_>=m.bones.iter().map(|b|json!({"name":b.name,"parent":index(b.parent),"offset":sub(b.origin,origin(m,b.parent)),"rotation":b.rotation})).collect();
    let mut sockets = BTreeMap::new();
    for l in &m.locators {
        let local = Mat4::translation(sub(l.position, origin(m, l.bone)))
            * Mat4::rotation_euler_zyx(l.rotation);
        if sockets
            .insert(
                &l.name,
                json!({"bone":index(l.bone),"local":transform(local)}),
            )
            .is_some()
        {
            return Err(format!("duplicate locator {}", l.name));
        }
    }
    let mut clips = BTreeMap::new();
    for a in &m.animations {
        let frames = (a.length * 20.).round() as usize;
        let period = (((a.length + a.loop_delay) * 20.).round() as usize).max(1);
        let contexts: Vec<_> = (0..=frames)
            .map(|i| {
                let t = i as f32 / 20.;
                EvalCtx {
                    anim_time: t.min(a.length),
                    life_time: t,
                }
            })
            .collect();
        let weights: Vec<_> = contexts
            .iter()
            .map(|ctx| a.blend_weight.eval(ctx))
            .collect();
        if weights.iter().any(|w| !w.is_finite()) {
            return Err("invalid blend weight".into());
        }
        let mut tracks = vec![];
        for tr in &a.tracks {
            for ch in &tr.channels {
                let kind = match ch.kind {
                    ChannelKind::Position => 0,
                    ChannelKind::Rotation => 1,
                    ChannelKind::Scale => 2,
                    _ => {
                        eprintln!("{id}: {} material track skipped", a.name);
                        continue;
                    }
                };
                let mut values = Vec::new();
                for ctx in &contexts {
                    for x in ch.sample(ctx) {
                        if !x.is_finite() {
                            return Err("non-finite animation".into());
                        }
                        values.push(x)
                    }
                }
                tracks.push(json!({"bone":tr.bone,"kind":kind,"values":values}));
            }
        }
        let mut events = Vec::new();
        let mut combat = BTreeMap::new();
        for e in &a.events {
            let tick = (e.time * 20.).round() as usize;
            // Reserved Blockbench effects are gameplay markers, never client sounds.
            if e.channel == "sound" && e.effect.starts_with("tickstage:") {
                let key = &e.effect["tickstage:".len()..];
                if !matches!(key, "release" | "hit" | "end")
                    || tick > frames
                    || combat.insert(key, tick).is_some()
                {
                    return Err(format!("{id}: invalid or duplicate {} in {}", e.effect, a.name));
                }
                continue;
            }
            let supported = match e.channel.as_str() {
                "particle" => matches!(e.effect.as_str(), "minecraft:enchant" | "minecraft:end_rod" | "minecraft:flash"),
                "sound" => e.effect.starts_with("minecraft:") && e.effect.len() <= 128
                    && e.effect[10..].bytes().all(|b| b.is_ascii_lowercase() || b.is_ascii_digit() || b"._-/".contains(&b))
                    && e.effect.len() > 10,
                _ => false,
            };
            if !supported || tick > frames || (!e.locator.is_empty() && !sockets.contains_key(&e.locator)) {
                eprintln!("{id}: {} skipped {} key at tick {tick}", a.name, e.channel);
                continue;
            }
            if events.len() == 64 {
                return Err(format!("too many cues in {}", a.name));
            }
            events.push(json!({"tick":tick,"effect":e.effect,"sound":e.channel=="sound","locator":e.locator}));
        }
        let mut clip = json!({"ticks":frames,"period":period,"weights":weights,"delay":(a.start_delay*20.).round() as usize,"replace":a.override_previous,"tracks":tracks,"events":events});
        if !combat.is_empty() {
            let (Some(&release), Some(&end)) = (combat.get("release"), combat.get("end")) else {
                return Err(format!("{id}: {} needs release and end markers", a.name));
            };
            let hit = combat.get("hit").copied().unwrap_or(release);
            if release == 0 || release > hit || hit >= end {
                return Err(format!("{id}: {} requires 0 < release <= hit < end", a.name));
            }
            clip["combat"] = json!(combat);
        }
        if clips.insert(&a.name, clip).is_some() {
            return Err(format!("duplicate clip {}", a.name));
        }
    }
    let mut parts: Vec<_> = c
        .plan
        .parts
        .iter()
        .map(|p| {
            let (b, r) = match p.anchor {
                Anchor::Bone(i) => (Some(i), Mat4::IDENTITY),
                Anchor::Root => (None, Mat4::IDENTITY),
                Anchor::Rotated { bone, rot } => (bone, Mat4::rotation_euler_zyx(rot)),
            };
            let local = r
                * Mat4::translation(p.center)
                * Mat4::scale([16. / p.fit; 3])
                * Mat4::rotation_y(180.);
            json!({"bone":index(b),"local":transform(local),"item":p.item,"bright":p.fullbright()})
        })
        .collect();
    if has_mesh {
        mesh::append(src, m, id, &mut parts, &mut c.files)?;
        if parts.is_empty() {
            return Err("empty mesh".into());
        }
    }
    textures::animate(id, m, &mut c.files)?;
    assets.extend(c.files);
    Ok(json!({"bones":bones,"parts":parts,"sockets":sockets,"clips":clips}))
}

fn collect(dir: &Path, paths: &mut Vec<std::path::PathBuf>) -> Result<(), String> {
    for entry in fs::read_dir(dir).map_err(|e| e.to_string())? {
        let e = entry.map_err(|e| e.to_string())?;
        let ty = e.file_type().map_err(|e| e.to_string())?;
        if ty.is_dir() {
            collect(&e.path(), paths)?
        } else if ty.is_file() && e.path().extension().is_some_and(|x| x == "bbmodel") {
            paths.push(e.path())
        }
    }
    Ok(())
}

fn build(input: &Path, out: &Path) -> Result<(), String> {
    let mut files = BTreeMap::from([("pack.mcmeta".into(), pack::mcmeta("Tickstage Model"))]);
    let mut rigs = BTreeMap::new();
    let mut paths = vec![];
    let root = input.canonicalize().map_err(|e| e.to_string())?;
    collect(&root, &mut paths)?;
    paths.sort();
    for path in paths {
        let id = path
            .file_stem()
            .and_then(|s| s.to_str())
            .ok_or("bad filename")?;
        if id.len() > 80
            || id != compile::sanitize(id)
            || path.is_symlink()
            || fs::metadata(&path).map_err(|e| e.to_string())?.len() > 32 * 1024 * 1024
        {
            return Err(format!("invalid model file: {id}"));
        }
        if rigs.contains_key(id) {
            return Err(format!("duplicate model id: {id}"));
        }
        let mut doc = textures::prepare(&root, &path).map_err(|e| format!("{id}: {e}"))?;
        quarters::fold(&mut doc);
        let src = doc.to_string();
        rigs.insert(
            id.to_owned(),
            skeleton(&src, id, &mut files).map_err(|e| format!("{id}: {e}"))?,
        );
    }
    if rigs.is_empty() {
        return Err("no .bbmodel files".into());
    }
    let base = input.join("base.zip");
    if base.exists() {
        if base.is_symlink() {
            return Err("base.zip cannot be a symlink".into());
        }
        let prior = pack::read_zip(&fs::read(base).map_err(|e| e.to_string())?)?;
        let (merged, report) = pack::merge(&prior, &files, "Tickstage Model");
        files = merged.ok_or_else(|| report.to_json().to_string())?;
        // Keep validated overlay/filter metadata belonging to the base pack.
        let meta = prior
            .get("pack.mcmeta")
            .ok_or("base.zip lacks pack.mcmeta")?;
        files.insert("pack.mcmeta".into(), meta.clone());
    }
    let zip = pack::zip(&files);
    let catalog = json!({"version":2,"sha1":pack::hashes(&zip)["sha1"],"models":rigs});
    fs::create_dir(out).map_err(|e| e.to_string())?;
    fs::write(out.join("resources.zip"), zip).map_err(|e| e.to_string())?;
    fs::write(out.join("models.json"), catalog.to_string()).map_err(|e| e.to_string())
}
fn main() -> Result<(), String> {
    let args: Vec<_> = env::args_os().collect();
    if args.len() != 3 {
        return Err("tickstage-modelc <blueprints> <new-output-directory>".into());
    }
    build(Path::new(&args[1]), Path::new(&args[2]))
}

#[cfg(test)]
mod tests {
    use super::*;
    use studio_model::{Layer, LoopMode, Playback};

    #[test]
    fn nested_and_duplicate_ids() {
        let root = env::temp_dir().join(format!("model-test-{}", std::process::id()));
        fs::create_dir(&root).unwrap();
        let nested = root.join("boss");
        fs::create_dir(&nested).unwrap();
        let sample =
            studio_actor_pack::samples::hero_ex(studio_actor_pack::samples::Role::Guardian, true)
                .to_string();
        fs::write(nested.join("hero.bbmodel"), &sample).unwrap();
        let out = root.join("a");
        build(&root, &out).unwrap();
        build(&root, &root.join("b")).unwrap();
        for file in ["resources.zip", "models.json"] {
            assert_eq!(
                fs::read(out.join(file)).unwrap(),
                fs::read(root.join("b").join(file)).unwrap()
            );
        }
        fs::write(root.join("base.zip"), pack::zip(&BTreeMap::new())).unwrap();
        assert!(build(&root, &root.join("invalid")).is_err());
        let old = BTreeMap::from([(
            "pack.mcmeta".into(),
            br#"{"pack":{"pack_format":1,"description":"old"}}"#.to_vec(),
        )]);
        fs::write(root.join("base.zip"), pack::zip(&old)).unwrap();
        assert!(build(&root, &root.join("old")).is_err());
        fs::write(root.join("hero.bbmodel"), sample).unwrap();
        assert!(build(&root, &root.join("dup"))
            .unwrap_err()
            .contains("duplicate model"));
        fs::remove_dir_all(root).unwrap();
    }

    #[test]
    fn emit_reference() {
        let Some(path) = env::var_os("MODEL_PARITY") else {
            return;
        };
        use studio_actor_pack::samples::{hero_ex, Role};
        let src = hero_ex(Role::Guardian, true).to_string();
        fs::write(Path::new(&path).join("hero_guardian.bbmodel"), &src).unwrap();
        let c = compile::compile(
            &src,
            &CompileOptions {
                id: "hero_guardian".into(),
                namespace: "tickstage_model".into(),
                forward_neg_z: false,
                scale: 1.,
                max_parts: 64,
                actions: vec![],
                source_name: "hero_guardian.bbmodel".into(),
                source_sha256: pack::sha256_hex(src.as_bytes()),
            },
        );
        assert!(c.ok());
        let m = &c.plan.model;
        let layers = ["walk", "cast"].map(|name| {
            Layer::new(m.animation_index(name).unwrap(), 0.).mode(if name == "walk" {
                LoopMode::Loop
            } else {
                LoopMode::Once
            })
        });
        let pb = Playback {
            layers: layers.to_vec(),
            ..Playback::default()
        };
        let poses: Vec<_> = (0..60)
            .map(|t| {
                let pose = c.plan.pose(&pb, t as f64);
                let mut matrices: Vec<_> = c
                    .plan
                    .parts
                    .iter()
                    .map(|p| transform(c.plan.entity_matrix(&pose, p)))
                    .collect();
                matrices.push(transform(
                    pose.locator(m, m.locator_index("hand_r").unwrap()).world,
                ));
                matrices
            })
            .collect();
        fs::write(
            Path::new(&path).join("reference.json"),
            json!(poses).to_string(),
        )
        .unwrap();
    }
}

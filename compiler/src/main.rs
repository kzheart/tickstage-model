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
    let c = compile::compile(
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
    for d in &c.diagnostics {
        if d.severity != "info" {
            eprintln!("{id}: {d}")
        }
    }
    if !c.ok() {
        return Err(format!("{id}: geometry compilation failed"));
    }
    let m = &c.plan.model;
    let bones:Vec<_>=m.bones.iter().map(|b|json!({"parent":index(b.parent),"offset":sub(b.origin,origin(m,b.parent)),"rotation":b.rotation})).collect();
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
        let frames = ((a.length + a.loop_delay) * 20.).round() as usize;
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
                for i in 0..=frames {
                    let t = i as f32 / 20.;
                    let ctx = EvalCtx {
                        anim_time: t.min(a.length),
                        life_time: t,
                    };
                    let w = a.blend_weight.eval(&ctx);
                    let base = if kind == 2 { 1. } else { 0. };
                    for v in ch.sample(&ctx) {
                        let x = base + (v - base) * w;
                        if !x.is_finite() {
                            return Err("non-finite animation".into());
                        }
                        values.push(x)
                    }
                }
                tracks.push(json!({"bone":tr.bone,"kind":kind,"values":values}));
            }
        }
        if !a.events.is_empty() {
            eprintln!("{id}: {} event keys skipped", a.name)
        }
        let clip = json!({"ticks":frames,"delay":(a.start_delay*20.).round() as usize,"replace":a.override_previous,"tracks":tracks});
        if clips.insert(&a.name, clip).is_some() {
            return Err(format!("duplicate clip {}", a.name));
        }
    }
    let parts: Vec<_> = c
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
    assets.extend(c.files);
    Ok(json!({"bones":bones,"parts":parts,"sockets":sockets,"clips":clips}))
}

fn build(input: &Path, out: &Path) -> Result<(), String> {
    let mut files = BTreeMap::from([("pack.mcmeta".into(), pack::mcmeta("Tickstage Model"))]);
    let mut rigs = BTreeMap::new();
    let mut paths = fs::read_dir(input)
        .map_err(|e| e.to_string())?
        .map(|e| e.map(|f| f.path()))
        .collect::<Result<Vec<_>, _>>()
        .map_err(|e| e.to_string())?;
    paths.sort();
    for path in paths {
        if path.extension().and_then(|s| s.to_str()) != Some("bbmodel") {
            continue;
        }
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
        let src = fs::read_to_string(&path).map_err(|e| e.to_string())?;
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
        let prior = pack::read_zip(&fs::read(base).map_err(|e| e.to_string())?)?;
        let (merged, report) = pack::merge(&prior, &files, "Tickstage Model");
        files = merged.ok_or_else(|| report.to_json().to_string())?;
        files.insert("pack.mcmeta".into(), prior["pack.mcmeta"].clone());
    }
    let zip = pack::zip(&files);
    let catalog = json!({"version":1,"sha1":pack::hashes(&zip)["sha1"],"models":rigs});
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
    fn emit_reference() {
        let Some(path) = env::var_os("MODEL_PARITY") else {
            return;
        };
        let src = fs::read_to_string(Path::new(&path).join("hero_guardian.bbmodel")).unwrap();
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

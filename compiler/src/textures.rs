use base64::{engine::general_purpose::STANDARD, Engine};
use serde_json::{json, Value};
use std::{collections::BTreeMap, fs, path::Path};
use studio_model::Model;

pub fn prepare(root: &Path, file: &Path) -> Result<String, String> {
    let raw = fs::read_to_string(file).map_err(|e| e.to_string())?;
    let mut doc: Value = serde_json::from_str(&raw).map_err(|e| e.to_string())?;
    crate::quarters::fold(&mut doc);
    let Some(textures) = doc.get_mut("textures").and_then(Value::as_array_mut) else {
        return Ok(raw);
    };
    if textures.len() > 64 {
        return Err("too many textures".into());
    }
    let mut remaining = 32 * 1024 * 1024;
    for (slot, tex) in textures.iter_mut().enumerate() {
        if !tex.is_object() {
            return Err(format!("invalid texture slot {slot}"));
        }
        if !tex["source"]
            .as_str()
            .is_some_and(|s| s.starts_with("data:"))
        {
            let name = ["relative_path", "path", "source", "name"]
                .into_iter()
                .filter_map(|key| tex[key].as_str())
                .map(|s| s.replace('\\', "/"))
                .find(|s| {
                    !Path::new(s).is_absolute()
                        && !s.contains(':')
                        && s.to_ascii_lowercase().ends_with(".png")
                })
                .ok_or_else(|| format!("expected a relative PNG at texture {slot}"))?;
            let relative = Path::new(&name);
            let path = file
                .parent()
                .ok_or("missing parent")?
                .join(relative)
                .canonicalize()
                .map_err(|e| format!("texture {slot}: {e}"))?;
            if !path.starts_with(root) || !path.is_file() {
                return Err(format!("texture {slot} outside blueprints"));
            }
            let size = path.metadata().map_err(|e| e.to_string())?.len();
            if size > remaining {
                return Err("external PNG budget exceeded".into());
            }
            remaining -= size;
            let bytes = fs::read(path).map_err(|e| e.to_string())?;
            if !bytes.starts_with(b"\x89PNG\r\n\x1a\n") {
                return Err(format!("invalid PNG at texture {slot}"));
            }
            tex["source"] = json!(format!("data:image/png;base64,{}", STANDARD.encode(bytes)));
        }
        // Stable, unique filenames even when two authoring folders contain skin.png.
        tex["name"] = json!(format!("slot_{slot}.png"));
    }
    Ok(doc.to_string())
}

pub fn animate(
    id: &str,
    model: &Model,
    files: &mut BTreeMap<String, Vec<u8>>,
) -> Result<(), String> {
    for (slot, t) in model.textures.iter().enumerate() {
        if t.frames < 2 {
            continue;
        }
        let key = format!("assets/tickstage_model/textures/item/{id}/slot_{slot}.png");
        if t.height % t.frames != 0 || !files.contains_key(&key) {
            return Err(format!("invalid animated texture {slot}"));
        }
        let animation = json!({"animation":{
            "width":t.width, "height":t.height/t.frames, "frametime":t.frame_time,
            "frames":t.frame_sequence, "interpolate":t.frame_interpolate
        }});
        let rgba = t.rgba.as_deref().ok_or("missing pixels")?;
        files.insert(format!("{key}.mcmeta"), animation.to_string().into_bytes());
        files.insert(
            key,
            studio_delivery::png::encode_rgba(t.width, t.height, rgba),
        );
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use studio_actor_pack::samples::{hero_ex, Role};

    #[test]
    fn animated_external_png_and_traversal() {
        let temp = std::env::temp_dir().join(format!("model-png-{}", std::process::id()));
        let root = temp.join("blueprints");
        let boss = root.join("boss");
        fs::create_dir_all(&boss).unwrap();
        let png = studio_delivery::png::encode_rgba(2, 4, &[255; 32]);
        fs::write(root.join("sheet.png"), &png).unwrap();
        fs::write(temp.join("private.png"), &png).unwrap();
        let mut doc = hero_ex(Role::Guardian, true);
        let mut tex = doc["textures"][0].clone();
        tex["source"] = Value::Null;
        tex["relative_path"] = json!("../sheet.png");
        tex["frame_time"] = json!(3);
        tex["frame_order_type"] = json!("backwards");
        tex["frame_interpolate"] = json!(true);
        doc["textures"][0] = tex;
        let path = boss.join("guard.bbmodel");
        fs::write(&path, doc.to_string()).unwrap();
        let mut files = BTreeMap::new();
        let src = prepare(&root.canonicalize().unwrap(), &path).unwrap();
        crate::skeleton(&src, "guard", &mut files).unwrap();
        let key = "assets/tickstage_model/textures/item/guard/slot_0.png";
        assert_eq!(files[key], png);
        let meta: Value = serde_json::from_slice(&files[&format!("{key}.mcmeta")]).unwrap();
        assert_eq!(
            meta["animation"],
            json!({"width":2,"height":2,"frametime":3,"frames":[1,0],"interpolate":true})
        );
        fs::write(boss.join("fallback.png"), &png).unwrap();
        doc["textures"][0]["relative_path"] = Value::Null;
        doc["textures"][0]["path"] = json!("C:/artist/desktop/fallback.png");
        doc["textures"][0]["name"] = json!("fallback.png");
        let unused = doc["textures"][0].clone();
        doc["textures"].as_array_mut().unwrap().push(unused);
        fs::write(&path, doc.to_string()).unwrap();
        let src = prepare(&root.canonicalize().unwrap(), &path).unwrap();
        let mut files = BTreeMap::new();
        crate::skeleton(&src, "guard", &mut files).unwrap();
        assert!(files.contains_key("assets/tickstage_model/textures/item/guard/slot_2.png.mcmeta"));
        doc["textures"][0]["relative_path"] = json!("../../private.png");
        fs::write(&path, doc.to_string()).unwrap();
        assert!(prepare(&root.canonicalize().unwrap(), &path)
            .unwrap_err()
            .contains("outside"));
        fs::remove_dir_all(temp).unwrap();
    }
}

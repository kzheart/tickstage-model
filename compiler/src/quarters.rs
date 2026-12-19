//! Fold whole Z quarter turns into explicit cube faces, retaining the small
//! residual rotation supported by vanilla items. No changes to the blueprint.
use serde_json::{json, Value};
use studio_model::model::FACE_NAMES;

pub fn fold(doc: &mut Value) {
    let global = doc["meta"]["box_uv"].as_bool().unwrap_or(false);
    if let Some(elems) = doc.get_mut("elements").and_then(Value::as_array_mut) {
        for cube in elems {
            if cube["type"].as_str().unwrap_or("cube") != "cube"
                || cube["box_uv"].as_bool().unwrap_or(global)
            {
                continue;
            }
            if let Some((a, b, r, f)) = rotated(cube) {
                cube["from"] = json!(a);
                cube["to"] = json!(b);
                cube["rotation"] = json!([0, 0, r]);
                cube["faces"] = f;
            }
        }
    }
}

fn rotated(c: &Value) -> Option<([f64; 3], [f64; 3], f64, Value)> {
    let [rx, ry, z]: [f64; 3] = serde_json::from_value(c["rotation"].clone()).ok()?;
    if rx != 0. || ry != 0. || z.abs() <= 45. || z.abs() > 360. || z % 22.5 != 0. {
        return None;
    }
    let mut a: [f64; 3] = serde_json::from_value(c["from"].clone()).ok()?;
    let mut b: [f64; 3] = serde_json::from_value(c["to"].clone()).ok()?;
    let [x, y, _]: [f64; 3] = serde_json::from_value(c["origin"].clone()).ok()?;
    if (0..3).any(|k| a[k] > b[k]) {
        return None;
    }
    let turns = (z / 90.).round() as i32;
    let mut faces = c.get("faces")?.as_object()?.clone();
    for _ in 0..turns.rem_euclid(4) {
        (a[0], a[1], b[0], b[1]) = (
            x - (b[1] - y),
            y + (a[0] - x),
            x - (a[1] - y),
            y + (b[0] - x),
        );
        // A positive Z turn maps east to up. North's UV winding is reversed.
        let mut next = serde_json::Map::new();
        for (old, new) in FACE_NAMES
            .iter()
            .zip(["north", "up", "south", "down", "west", "east"])
        {
            if let Some(mut face) = faces.remove(*old) {
                if face.is_object() {
                    let r = face.get("rotation").map_or(Some(0), Value::as_i64)?;
                    if !(-360..=360).contains(&r) || r % 90 != 0 {
                        return None;
                    }
                    face["rotation"] =
                        json!((r + if new == "north" { 90 } else { -90 }).rem_euclid(360));
                }
                next.insert(new.into(), face);
            }
        }
        faces = next;
    }
    Some((a, b, z - 90. * turns as f64, Value::Object(faces)))
}

#[cfg(test)]
mod tests {
    use super::*;
    use studio_model::{Mat4, Model, Playback};
    fn positions(doc: &Value) -> Vec<[i32; 5]> {
        let model = Model::from_bbmodel_value(doc).unwrap();
        let frame = model.frame(&Playback::default(), 0., Mat4::IDENTITY);
        let mut vertices = Vec::new();
        for batch in frame.batches {
            for v in batch.vertices {
                let [x, y, z] = v.position;
                let [u, w] = v.uv;
                vertices.push([x, y, z, u, w].map(|n| (n * 10000.).round() as i32));
            }
        }
        vertices.sort();
        vertices
    }

    #[test]
    fn off_center_uvs_are_preserved() {
        let mut cube =
            json!({"type":"cube","from":[1,2,-1],"to":[7,6,1],"origin":[2,3,0],"faces":{}});
        for (i, face) in FACE_NAMES.iter().enumerate() {
            cube["faces"][face] = json!({"uv":[i,1,i+3,6],"rotation":(i%4)*90});
        }
        for angle in [90., -90., 180., 270., -135., 67.5, 337.5] {
            cube["rotation"] = json!([0, 0, angle]);
            let mut doc = json!({"elements":[cube]});
            let prior = positions(&doc);
            assert_eq!(prior.len(), 24);
            fold(&mut doc);
            assert!(doc["elements"][0]["rotation"][2].as_f64().unwrap().abs() <= 45.);
            let after = positions(&doc);
            for v in prior {
                assert!(
                    after
                        .iter()
                        .any(|other| v.iter().zip(other).all(|(a, b)| (a - b).abs() <= 1)),
                    "{angle} {v:?}"
                );
            }
        }
    }
}

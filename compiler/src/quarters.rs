//! Bake exact quarter turns in ZYX Euler order. One vanilla residual angle
//! can follow the baked turns if we rotate its axis with the later turns.
use serde_json::{json, Value};
use studio_model::model::FACE_NAMES;

pub fn fold(doc: &mut Value) {
    let global = doc["meta"]["box_uv"].as_bool().unwrap_or(false);
    if let Some(elems) = doc.get_mut("elements").and_then(Value::as_array_mut) {
        for cube in elems {
            if let Some(next) = normalize(cube, global) {
                *cube = next;
            }
        }
    }
}

fn normalize(cube: &Value, global: bool) -> Option<Value> {
    if cube["type"].as_str().unwrap_or("cube") != "cube" {
        return None;
    }
    let angles: [f64; 3] = serde_json::from_value(cube["rotation"].clone()).ok()?;
    let mut turns = [0i32; 3];
    let mut residual = [0.; 3];
    let mut has_residual = false;
    for (axis, angle) in angles.into_iter().enumerate() {
        if angle.abs() > 360. || angle % 22.5 != 0. {
            return None;
        }
        let n = if angle.abs() <= 45. {
            0
        } else {
            (angle / 90.).round() as i32
        };
        turns[axis] = n;
        for _ in 0..n.rem_euclid(4) {
            let (u, v) = ((axis + 1) % 3, (axis + 2) % 3);
            (residual[u], residual[v]) = (-residual[v], residual[u]);
        }
        let r = angle - n as f64 * 90.;
        if r != 0. {
            if has_residual {
                return None;
            }
            has_residual = true;
            residual[axis] = r;
        }
    }
    if turns == [0; 3] {
        return None;
    }
    let mut next = cube.clone();
    if cube["box_uv"].as_bool().unwrap_or(global) {
        // Use the same importer for offsets, mirrored faces and fractional dimensions.
        if !cube["faces"].is_null() && !cube["faces"].is_object() {
            return None;
        }
        next["box_uv"] = json!(true);
        let parsed = studio_model::Model::from_bbmodel_value(&json!({"elements":[next]})).ok()?;
        let studio_model::model::Shape::Cube(shape) = &parsed.elements.first()?.shape else {
            return None;
        };
        for (name, face) in FACE_NAMES.iter().zip(&shape.faces) {
            if let Some(face) = face {
                let raw = &cube["faces"][*name];
                if !raw.is_null() && !raw.is_object() {
                    return None;
                }
                next["faces"][*name]["uv"] = json!(face.uv);
            }
        }
        next["box_uv"] = json!(false);
    }
    for (axis, count) in turns.into_iter().enumerate() {
        if count != 0 {
            let (a, b, faces) = rotated(&next, axis, count)?;
            next["from"] = json!(a);
            next["to"] = json!(b);
            next["faces"] = faces;
        }
    }
    next["rotation"] = json!(residual);
    Some(next)
}

fn rotated(c: &Value, axis: usize, turns: i32) -> Option<([f64; 3], [f64; 3], Value)> {
    let u = (axis + 1) % 3;
    let v = (axis + 2) % 3;
    let mut a: [f64; 3] = serde_json::from_value(c["from"].clone()).ok()?;
    let mut b: [f64; 3] = serde_json::from_value(c["to"].clone()).ok()?;
    let origin: [f64; 3] = serde_json::from_value(c["origin"].clone()).ok()?;
    let (x, y) = (origin[u], origin[v]);
    for k in 0..3 {
        if a[k] > b[k] {
            std::mem::swap(&mut a[k], &mut b[k]);
        }
    }
    // Destination face and clockwise UV correction, in FACE_NAMES order.
    let mapping = match axis {
        0 => [
            ("up", 180),
            ("east", 270),
            ("down", 0),
            ("west", 90),
            ("south", 0),
            ("north", 180),
        ],
        1 => [
            ("west", 0),
            ("north", 0),
            ("east", 0),
            ("south", 0),
            ("up", 270),
            ("down", 90),
        ],
        _ => [
            ("north", 90),
            ("up", 270),
            ("south", 270),
            ("down", 270),
            ("west", 270),
            ("east", 270),
        ],
    };
    let mut faces = c.get("faces")?.as_object()?.clone();
    // A full turn has zero remapping steps but must obey the same face rules.
    for face in faces.values_mut().filter(|f| f.is_object()) {
        let r = match &face["rotation"] {
            Value::Null => 0.,
            value => value.as_f64()?,
        };
        if !(-360.0..=360.0).contains(&r) || r % 90. != 0. {
            return None;
        }
        face["rotation"] = json!((r as i32).rem_euclid(360));
    }
    for _ in 0..turns.rem_euclid(4) {
        (a[u], a[v], b[u], b[v]) = (
            x - (b[v] - y),
            y + (a[u] - x),
            x - (a[v] - y),
            y + (b[u] - x),
        );
        let mut next = serde_json::Map::new();
        for (old, (new, correction)) in FACE_NAMES.iter().zip(mapping) {
            if let Some(mut face) = faces.remove(*old) {
                if face.is_object() {
                    let r = face["rotation"].as_i64()?;
                    face["rotation"] = json!((r + correction).rem_euclid(360));
                }
                next.insert(new.into(), face);
            }
        }
        faces = next;
    }
    Some((a, b, Value::Object(faces)))
}

#[cfg(test)]
mod tests {
    use super::*;
    use studio_model::{Mat4, Model, Playback};
    fn positions(doc: &Value) -> Vec<[i32; 8]> {
        let model = Model::from_bbmodel_value(doc).unwrap();
        sample(&model, &Playback::default(), 0.)
    }

    fn sample(model: &Model, playback: &Playback, time: f64) -> Vec<[i32; 8]> {
        let frame = model.frame(playback, time, Mat4::IDENTITY);
        let mut vertices = Vec::new();
        for batch in frame.batches {
            for v in batch.vertices {
                let [x, y, z] = v.position;
                let [u, w] = v.uv;
                let [nx, ny, nz] = v.normal;
                vertices.push([x, y, z, u, w, nx, ny, nz].map(|n| (n * 10000.).round() as i32));
            }
        }
        vertices
    }

    #[test]
    fn off_center_uvs_are_preserved() {
        let mut cube =
            json!({"type":"cube","from":[1,2,-1],"to":[7,6,1],"origin":[2,3,0],"faces":{}});
        for (i, face) in FACE_NAMES.iter().enumerate() {
            cube["faces"][face] =
                json!({"uv":[i as f64 + 0.125,1.25,i+3,6.75],"rotation":(i%4) as f64 * 90.0});
        }
        for axis in 0..3 {
            for from in [[1, 2, -1], [9, 2, 4], [1, 9, -1], [9, 9, 4]] {
                cube["from"] = json!(from);
                for angle in [
                    90., -90., 180., 270., -135., 67.5, 337.5, -337.5, 360., -360.,
                ] {
                    let mut angles = [0.; 3];
                    angles[axis] = angle;
                    cube["rotation"] = json!(angles);
                    let mut doc = json!({"elements":[cube]});
                    let prior = positions(&doc);
                    assert_eq!(prior.len(), 24);
                    fold(&mut doc);
                    assert!(doc["elements"][0]["rotation"][axis].as_f64().unwrap().abs() <= 45.);
                    let mut after = positions(&doc);
                    assert_eq!(after.len(), prior.len());
                    for v in prior {
                        let index = after
                            .iter()
                            .position(|other| v.iter().zip(other).all(|(a, b)| (a - b).abs() <= 1))
                            .unwrap_or_else(|| panic!("{axis} {from:?} {angle} {v:?}"));
                        after.swap_remove(index);
                    }
                }
            }
        }
    }

    #[test]
    fn skip_unsupported_faces_without_partial_changes() {
        let cube = json!({"from":[0,0,0],"to":[1,2,3],"origin":[0,0,0],"rotation":[0,90,0],
            "faces":{"north":{"rotation":90.0},"east":{"rotation":45.5}}});
        let mut doc = json!({"elements":[cube]});
        let original = doc.clone();
        fold(&mut doc);
        assert_eq!(doc, original);
        for angle in [337.5, -337.5, 360., -360.] {
            doc["elements"][0]["rotation"] = json!([0, angle, 0]);
            let original = doc.clone();
            fold(&mut doc);
            assert_eq!(doc, original);
        }
        doc["elements"][0]["rotation"] = json!([0, 90, 0]);
        doc["elements"][0]["faces"]["south"] = json!({"rotation":null});
        doc["elements"][0]["faces"]["east"]["rotation"] = json!(-90.0);
        doc["elements"][0]["rotation"] = json!([22.5, 90, 45]);
        let original = doc.clone();
        fold(&mut doc);
        assert_eq!(doc, original);
        doc["elements"][0]["rotation"] = json!([0, 90, 0]);
        fold(&mut doc);
        assert_eq!(doc["elements"][0]["faces"]["east"]["rotation"], 0);
        assert_eq!(doc["elements"][0]["faces"]["west"]["rotation"], 90);
        assert_eq!(doc["elements"][0]["faces"]["north"]["rotation"], 270);
    }

    #[test]
    fn mirrored_box_and_compound_rotations_keep_vertex_uvs_and_normals() {
        for mirror in [false, true] {
            for angles in [
                [90., 0., 0.],
                [90., -90., 180.],
                [22.5, 90., -90.],
                [-90., 67.5, 270.],
                [180., 90., -135.],
            ] {
                let mut doc = json!({"meta":{"box_uv":true},"elements":[{
                    "from":[1,2,-1],"to":[7.5,6,1],"origin":[2,3,0],"rotation":angles,
                    "uv_offset":[2,4],"mirror_uv":mirror,"faces":{"east":{"texture":null},"north":{"rotation":90}}
                }]});
                let prior = positions(&doc);
                assert_eq!(prior.len(), 20);
                fold(&mut doc);
                assert_eq!(doc["elements"][0]["box_uv"], false);
                let mut after = positions(&doc);
                for v in prior {
                    let idx = after
                        .iter()
                        .position(|w| v.iter().zip(w).all(|(a, b)| (a - b).abs() <= 1))
                        .unwrap_or_else(|| panic!("{angles:?} {mirror}: {v:?}"));
                    after.swap_remove(idx);
                }
                assert!(after.is_empty());
                let once = doc.clone();
                fold(&mut doc);
                assert_eq!(once, doc);
            }
        }
    }

    #[test]
    fn animated_wings_preserve_normals_positions_and_uvs() {
        use std::collections::HashMap;
        let mut doc: Value =
            serde_json::from_str(include_str!("../../examples/nightwatch/vesper.bbmodel")).unwrap();
        let original = Model::from_bbmodel_value(&doc).unwrap();
        let elements = doc["elements"].clone();
        fold(&mut doc);
        assert!(elements != doc["elements"]);
        let folded = Model::from_bbmodel_value(&doc).unwrap();
        let playback = Playback {
            layers: vec![studio_model::Layer::new(
                original.animation_index("cast").unwrap(),
                0.,
            )],
            ..Playback::default()
        };
        let rest = sample(&original, &playback, 0.);
        for tick in [3., 8., 13., 18.] {
            let before = sample(&original, &playback, tick);
            assert!(rest != before);
            let after = sample(&folded, &playback, tick);
            assert_eq!(before.len(), after.len());
            // Index by UV so repeated vertices are matched only once, regardless of face order.
            let mut by_uv = HashMap::new();
            for v in after {
                by_uv.entry((v[3], v[4])).or_insert_with(Vec::new).push(v);
            }
            for v in before {
                let candidates = by_uv.get_mut(&(v[3], v[4])).unwrap();
                let i = candidates
                    .iter()
                    .position(|other| v.iter().zip(other).all(|(a, b)| (a - b).abs() <= 1))
                    .unwrap_or_else(|| panic!("tick {tick}: {v:?}"));
                candidates.swap_remove(i);
            }
        }
    }
}

//! Bake mesh geometry in bone-local space with Tickstage's item-model exporter.
//! Each layer is static: Java owns motion, the packer owns UVs and atlas layout.
use crate::{index, origin, transform};
use serde_json::{json, Value};
use std::collections::{BTreeMap, BTreeSet};
use studio_delivery::{
    jsonv::Issues,
    model_export,
    source::{AnchorMode, LayerSrc, LayerStatus, ModelDriver, ModelSpec, Source},
};
use studio_model::{
    math::{cross, dot, length, sub},
    model::MeshShape,
    Mat4, Model, Shape,
};

// Use the parser's winding and vertex/UV pairs, including when it reordered a quad.
fn projected_faces(mesh: &MeshShape, model: &Model) -> Result<Value, String> {
    let mut result = serde_json::Map::new();
    for face in &mesh.faces {
        let tex = face.texture.ok_or("mesh face missing texture")?;
        if model.textures[tex].frames > 1 {
            return Err("animated mesh texture unsupported".into());
        }
        let v = |i: usize| mesh.vertices[face.vertices[i]];
        let mut emit = |indices: &[usize]| {
            let keys: Vec<_> = indices
                .iter()
                .map(|&i| face.vertices[i].to_string())
                .collect();
            let uv: BTreeMap<_, _> = keys
                .iter()
                .zip(indices.iter().map(|&i| face.uvs[i]))
                .collect();
            result.insert(
                result.len().to_string(),
                json!({"vertices":keys,"uv":uv,"texture":tex}),
            );
        };
        if face.vertices.len() == 3 {
            emit(&[0, 1, 2]);
            continue;
        }
        let n = cross(sub(v(1), v(0)), sub(v(2), v(0)));
        if dot(sub(v(3), v(0)), n).abs() > 0.0001 * length(n) {
            emit(&[0, 1, 2]);
            emit(&[0, 2, 3]);
        } else {
            emit(&[0, 1, 2, 3]);
        }
    }
    Ok(Value::Object(result))
}

pub fn append(
    src: &str,
    model: &Model,
    id: &str,
    parts: &mut Vec<Value>,
    files: &mut BTreeMap<String, Vec<u8>>,
) -> Result<(), String> {
    if !model
        .elements
        .iter()
        .any(|e| matches!(e.shape, Shape::Mesh(_)))
    {
        return Ok(());
    }
    let doc: Value = serde_json::from_str(src).map_err(|e| e.to_string())?;
    let mut groups = BTreeMap::new();
    let mut faces = 0;
    let rest = model.sample(&Default::default(), 0., Mat4::IDENTITY);
    for el in &model.elements {
        let Shape::Mesh(mesh) = &el.shape else {
            continue;
        };
        if !el.visible || el.bone.is_some_and(|b| !rest.bones[b].visible) {
            continue;
        }
        let polys = projected_faces(mesh, model)?;
        faces += polys.as_object().unwrap().len();
        if faces > 2048 {
            return Err("mesh face budget exceeded".into());
        }
        let group = groups.entry(el.bone).or_insert_with(Vec::new);
        let vertices: BTreeMap<_, _> = mesh
            .vertices
            .iter()
            .enumerate()
            .map(|(i, v)| (i.to_string(), v))
            .collect();
        let local = json!({"type":"mesh","uuid":el.uuid,"name":el.name,"vertices":vertices,
            "origin":sub(el.origin,origin(model,el.bone)),"rotation":el.rotation,"faces":polys});
        group.push(local);
    }
    if parts.len() + groups.len() > 64 {
        return Err("combined part budget exceeded".into());
    }
    if groups.is_empty() {
        return Ok(());
    }
    let dir = tempfile::tempdir().map_err(|e| e.to_string())?;
    let source = Source {
        dir: dir.path().to_owned(),
        id: id.into(),
        version: "1.0.0".into(),
        namespace: "tickstage_model".into(),
        title: None,
        duration: 1,
        timeout: 41,
        anchor_mode: AnchorMode::Fixed,
        follow_yaw: false,
        models: vec![],
        entities: vec![],
        particles: vec![],
        sounds: vec![],
        custom_sounds: vec![],
        occurrences: vec![],
        degrade: vec![],
        layers: vec![],
        has_layers: true,
    };
    let spec = ModelSpec {
        model: "local.bbmodel".into(),
        driver: ModelDriver::Play(vec![]),
        start_tick: 0.,
        end_tick: None,
        time_scale: 1.,
        loop_ticks: None,
        offset: [0.; 3],
        yaw_deg: 0.,
        scale: 1.,
    };
    let mut payload =
        json!({"meta":doc["meta"],"resolution":doc["resolution"],"textures":doc["textures"]});
    for (bone, group) in groups {
        let expected: usize = group
            .iter()
            .filter_map(|el| el["faces"].as_object())
            .map(|map| map.values().filter(|f| f["texture"] != Value::Null).count())
            .sum();
        payload["elements"] = Value::Array(group);
        std::fs::write(source.dir.join(&spec.model), payload.to_string())
            .map_err(|e| e.to_string())?;
        let layer = LayerSrc {
            index: bone.map_or(0, |b| b + 1),
            id: "mesh".into(),
            kind: "model".into(),
            pointer: "/mesh".into(),
            scene_pointer: None,
            input_sha256: None,
            status: LayerStatus::ExportModel(spec.clone()),
        };
        let mut issues = Issues::default();
        let result = model_export::export(
            &source,
            &layer,
            &spec,
            2,
            1,
            &mut BTreeSet::new(),
            &mut vec![],
            &mut issues,
        );
        let Some(export) = result.filter(|_| issues.ok()) else {
            return Err(format!("mesh export: {:?}", issues.errors));
        };
        let [(entity, bake)] = export.entities.as_slice() else {
            return Err(format!("expected one mesh part on bone {bone:?}"));
        };
        if export.stats["meshFaces"] != expected || !entity.swaps.is_empty() {
            return Err(format!("mesh faces lost on bone {bone:?}"));
        }
        let pose = bake.spawn.ok_or("missing mesh transform")?;
        // For an unparented static layer the packer emits T(center/16) S(1/fit) Ry(180).
        let local = Mat4::translation(pose.t.map(|x| (x * 16.) as f32))
            * Mat4::scale(pose.s.map(|x| (x * 16.) as f32))
            * Mat4::rotation_y(180.);
        parts.push(json!({"bone":index(bone),"item":entity.model,"local":transform(local),"bright":entity.brightness==Some(15)}));
        files.extend(export.files);
    }
    Ok(())
}

#[cfg(test)]
mod tests {
    use super::*;
    use studio_actor_pack::samples::{hero_ex, Role};

    fn sheet(z: f32) -> String {
        let mut doc = hero_ex(Role::Guardian, true);
        doc["textures"][0]["render_sides"] = json!("double");
        doc["elements"] = json!([{"name":"sail","uuid":"panel","type":"mesh",
            "origin":[8,0,0],"vertices":{"a":[-4,0,0],"b":[4,0,0],"c":[4,8,0],"d":[-4,8,z]},
            "faces":{"side":{"vertices":["a","b","c","d"],"texture":0,
            "uv":{"a":[0,8],"b":[8,8],"c":[8,0],"d":[0,0]}}}}]);
        doc["outliner"] =
            json!([{"name":"arm","uuid":"arm","origin":[8,0,0],"children":["panel"]}]);
        doc["animations"] = json!([]);
        doc.to_string()
    }

    #[test]
    fn plane_and_folded_double_sided_quad_follow_bone() {
        for (z, expected) in [(0., 1), (2., 2)] {
            let mut files = BTreeMap::new();
            let rig = crate::skeleton(&sheet(z), "sail", &mut files).unwrap();
            let parts = rig["parts"].as_array().unwrap();
            assert_eq!(parts.len(), 1);
            assert_eq!(parts[0]["bone"], 0);
            let bytes = files
                .iter()
                .find(|(k, _)| k.contains("/models/item/"))
                .unwrap()
                .1;
            let model: Value = serde_json::from_slice(bytes).unwrap();
            let elems = model["elements"].as_array().unwrap();
            assert_eq!(elems.len(), expected);
            for e in elems {
                assert_eq!(e["faces"]["south"]["texture"], "#0");
                assert_eq!(e["faces"]["north"]["texture"], "#0");
            }
            if z == 0. {
                assert_eq!(parts[0]["local"][12], 0.0);
                assert_eq!(parts[0]["local"][13], 4.0);
            }
        }
    }
}

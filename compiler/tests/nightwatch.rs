use serde_json::Value;
use std::{fs, path::Path, process::Command};

#[test]
fn nightwatch_compiles_with_stable_display_cost_and_pack() {
    let tmp = tempfile::tempdir().unwrap();
    let input = Path::new(env!("CARGO_MANIFEST_DIR")).join("../examples/nightwatch");
    let compile = |name: &str| {
        let out = tmp.path().join(name);
        assert!(Command::new(env!("CARGO_BIN_EXE_tickstage-modelc"))
            .arg(&input)
            .arg(&out)
            .status()
            .unwrap()
            .success());
        (
            fs::read(out.join("models.json")).unwrap(),
            fs::read(out.join("resources.zip")).unwrap(),
        )
    };
    let first = compile("first");
    let second = compile("second");
    assert!(first.0 == second.0, "manifest changed between builds");
    assert!(first.1 == second.1, "pack changed between builds");
    let data: Value = serde_json::from_slice(&first.0).unwrap();
    let clips = &data["models"]["vesper"]["clips"];
    assert_eq!(clips["charge"]["events"][0]["locator"], "heart");
    assert_eq!(clips["charge"]["events"][0]["tick"], 2);
    assert_eq!(clips["cast"]["events"].as_array().unwrap().len(), 2);
    for (id, count) in [("vesper", 8), ("sidera", 4)] {
        assert_eq!(data["models"][id]["parts"].as_array().unwrap().len(), count);
    }
}

#[test]
fn many_box_rotations_share_one_display_without_raising_the_limit() {
    use serde_json::json;
    let tmp = tempfile::tempdir().unwrap();
    let mut doc: Value =
        serde_json::from_str(include_str!("../../examples/nightwatch/vesper.bbmodel")).unwrap();
    doc["animations"] = json!([]);
    doc["meta"]["box_uv"] = json!(true);
    let mut cubes = Vec::new();
    let mut children = Vec::new();
    for i in 0..72 {
        let uuid = format!("00000000-0000-4000-8000-{i:012}");
        let mut cube = doc["elements"][0].clone();
        cube["uuid"] = json!(uuid);
        cube["box_uv"] = json!(true);
        cube["mirror_uv"] = json!(i % 2 == 0);
        cube["rotation"] = json!([
            90 * (i % 4),
            90 * (i / 4 % 4),
            90.0 * ((i / 16 % 4) as f64) + if i >= 64 { 22.5 } else { 0. }
        ]);
        cube["origin"] = json!([i % 9, i / 9, 0]);
        cube["from"] = json!([i % 9, i / 9, 0]);
        cube["to"] = json!([i % 9 + 1, i / 9 + 1, 1]);
        cubes.push(cube);
        children.push(uuid);
    }
    doc["elements"] = json!(cubes);
    doc["outliner"] = json!(children);
    fs::write(tmp.path().join("test.bbmodel"), doc.to_string()).unwrap();
    let out = tmp.path().join("out");
    assert!(Command::new(env!("CARGO_BIN_EXE_tickstage-modelc"))
        .arg(tmp.path())
        .arg(&out)
        .status()
        .unwrap()
        .success());
    let data: Value = serde_json::from_slice(&fs::read(out.join("models.json")).unwrap()).unwrap();
    assert_eq!(data["models"]["test"]["parts"].as_array().unwrap().len(), 1);
}

#[test]
fn combat_markers_are_sampled_once_and_not_played_as_sounds() {
    use serde_json::json;
    let tmp = tempfile::tempdir().unwrap();
    let mut doc: Value =
        serde_json::from_str(include_str!("../../examples/nightwatch/vesper.bbmodel")).unwrap();
    let cast = doc["animations"]
        .as_array_mut()
        .unwrap()
        .iter_mut()
        .find(|a| a["name"] == "cast")
        .unwrap();
    let keys = cast["animators"]["effects"]["keyframes"].as_array_mut().unwrap();
    let mut marker = keys[0].clone();
    for (i, name) in ["release", "hit", "end"].iter().enumerate() {
        marker["uuid"] = json!(format!("00000000-0000-4000-8000-{i:012}"));
        marker["time"] = json!(0.25 * ((i + 1) as f64));
        marker["data_points"] = json!([{"effect":format!("tickstage:{name}"), "locator":""}]);
        keys.push(marker.clone());
    }
    let compile = |source: &Value, name: &str| {
        fs::write(tmp.path().join("demo.bbmodel"), source.to_string()).unwrap();
        Command::new(env!("CARGO_BIN_EXE_tickstage-modelc"))
            .arg(tmp.path())
            .arg(tmp.path().join(name))
            .output()
            .unwrap()
    };
    let result = compile(&doc, "good");
    assert!(result.status.success(), "{:?}", result);
    let manifest: Value =
        serde_json::from_slice(&fs::read(tmp.path().join("good/models.json")).unwrap()).unwrap();
    let clip = &manifest["models"]["demo"]["clips"]["cast"];
    assert_eq!(clip["combat"], json!({"release":5,"hit":10,"end":15}));
    assert_eq!(clip["events"].as_array().unwrap().len(), 2);
    let duplicated = doc.to_string().replace("tickstage:hit", "tickstage:release");
    assert!(!compile(&serde_json::from_str(&duplicated).unwrap(), "bad").status.success());
}

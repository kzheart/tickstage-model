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

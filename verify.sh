#!/bin/sh
set -eu
cd "$(dirname "$0")"
mkdir -p target/demo
cp ../tickstage/examples/actor-pack/handoff/hero_guardian.bbmodel target/demo/
rm -rf target/compiled
cargo run --locked --manifest-path compiler/Cargo.toml -- target/demo target/compiled
MODEL_PARITY="$PWD/target/demo" cargo test --locked --manifest-path compiler/Cargo.toml
mvn -Dparity=true package

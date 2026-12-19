#!/bin/sh
set -eu
cd "$(dirname "$0")"
mkdir -p target/demo
rm -rf target/compiled
MODEL_PARITY="$PWD/target/demo" cargo test --locked --manifest-path compiler/Cargo.toml
cargo run --locked --manifest-path compiler/Cargo.toml -- target/demo target/compiled
mvn -Dparity=true package

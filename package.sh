#!/bin/sh
set -eu
cd "$(dirname "$0")"
./verify.sh
cargo build --locked --release --manifest-path compiler/Cargo.toml
target=$(rustc -vV | awk '/^host:/ {print $2}')
artifact="target/TickstageModel-$target.jar"
cp target/TickstageModel.jar "$artifact"
jar --update --file "$artifact" -C compiler/target/release tickstage-modelc
echo "$artifact"

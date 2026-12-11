#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
D=$(mktemp -d); trap 'rm -rf "$D"' EXIT
P=app/src/main/java/it/musicmatch/mobile
javac -d "$D" "$P/SmartText.java" "$P/Id3.java" tests/Smoke.java
java -cp "$D" it.musicmatch.mobile.Smoke
javac -d "$D" "$P/LoudMeter.java" tests/LoudTest.java
java -cp "$D" LoudTest

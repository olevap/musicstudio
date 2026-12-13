#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
D=$(mktemp -d)
trap 'rm -rf "$D"' EXIT
P=app/src/main/java/it/musicmatch/mobile
javac -d "$D" "$P/SmartText.java" "$P/LoudMeter.java" tests/Smoke.java tests/LoudTest.java "$P/NameFixer.java" tests/NameTest.java
java -cp "$D" it.musicmatch.mobile.Smoke
java -cp "$D" LoudTest
java -cp "$D" NameTest

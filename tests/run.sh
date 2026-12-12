#!/bin/sh
set -eu
cd "$(dirname "$0")/.."
D=$(mktemp -d); trap 'rm -rf "$D"' EXIT
P=app/src/main/java/it/musicmatch/mobile
javac -encoding UTF-8 -d "$D" "$P/SmartText.java" "$P/Id3.java" "$P/NameCleaner.java" tests/Smoke.java tests/NameTest.java
java -Dfile.encoding=UTF-8 -cp "$D" it.musicmatch.mobile.Smoke
java -Dfile.encoding=UTF-8 -cp "$D" it.musicmatch.mobile.NameTest
javac -encoding UTF-8 -d "$D" "$P/LoudMeter.java" tests/LoudTest.java
java -cp "$D" LoudTest

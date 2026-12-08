#!/bin/sh
set -eu
cd "$(dirname "$0")"
mkdir -p build/classes
javac_tool=javac
java_tool=java
if [ -n "${JAVA_HOME:-}" ]; then
    javac_tool="$JAVA_HOME/bin/javac"
    java_tool="$JAVA_HOME/bin/java"
fi
"$javac_tool" --release 25 -cp 'lib/*' -d build/classes src/StarterApplication.java src/StarterScenario.java
if [ "$#" -gt 0 ]; then
    exec "$java_tool" --enable-native-access=ALL-UNNAMED -cp 'build/classes:lib/*' StarterApplication "$@"
fi

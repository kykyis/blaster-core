#!/bin/bash
set -eu

: "${JAVA_HOME:?Set JAVA_HOME to JDK 25}"

root=$(cd "$(dirname "$0")/../../.." && pwd)
out=${1:?Supply an output directory}
mkdir -p "$out"
out=$(cd "$out" && pwd)
cd "$root"

if [ -z "${BLASTER_NETTY_CLASSPATH:-}" ]; then
    ./gradlew -I benchmarks/met01/netty/classpath.gradle met01NettyClasspath > "$out/gradle.log"
    cp=$(sed -n 's/^MET01_NETTY_CLASSPATH=//p' "$out/gradle.log")
    if [ -z "$cp" ]; then
        echo "Gradle did not produce the runtime classpath" >&2
        exit 1
    fi
else
    cp=$BLASTER_NETTY_CLASSPATH
fi

printf '%s\n' "$cp" > "$out/classpath.txt"
mkdir -p "$out/classes"
"$JAVA_HOME/bin/javac" -cp "$cp" -d "$out/classes" benchmarks/met01/netty/{EventLoopProbe,BoundaryProbe}.java

"$JAVA_HOME/bin/java" -cp "$out/classes:$cp" io.blaster.http.netty.internal.client.BoundaryProbe \
    > "$out/boundary.txt" 2> "$out/boundary.stderr"
case "${2:-}" in
    cancel|cancel-smoke)
        name=cancel-event-loop
        ;;
    *)
        name=event-loop
        ;;
esac

"$JAVA_HOME/bin/java" -Xlog:jfr+startup=off -XX:StartFlightRecording="filename=$out/$name.jfr,settings=profile,dumponexit=true" \
    -cp "$out/classes:$cp" io.blaster.http.netty.internal.client.EventLoopProbe "${@:2}" \
    > "$out/$name.csv" 2> "$out/$name.stderr"

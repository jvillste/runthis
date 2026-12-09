#!/usr/bin/env bash
set -euo pipefail

project_directory="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
jar_path="target/uberjar/runthis-0.1.0-SNAPSHOT-standalone.jar"

"$project_directory/build.sh"
cd "$project_directory/backend"

# Start the server in its own session so a Ctrl-C in this terminal does not
# send SIGINT to the server's build subprocesses. The wrapper forwards the
# signal to the JVM only, which lets the shutdown hook wait for running builds.
if command -v setsid >/dev/null 2>&1; then
    setsid java -jar "$jar_path" &
else
    # macOS has no setsid(1), so use perl to create the new session.
    perl -MPOSIX -e 'POSIX::setsid() or die "setsid: $!"; exec @ARGV or die "exec: $!"' -- \
         java -jar "$jar_path" &
fi
server_pid=$!

forward_shutdown_signal() {
    kill -TERM "$server_pid" 2>/dev/null || true
}
trap forward_shutdown_signal INT TERM HUP

# A trapped signal interrupts `wait`, but the JVM may still be running its
# shutdown hook, so keep waiting until the server really exits.
status=0
while kill -0 "$server_pid" 2>/dev/null; do
    if wait "$server_pid"; then
        status=0
    else
        status=$?
    fi
done
exit "$status"

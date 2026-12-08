#!/bin/bash
# Test script for the optional Arbor server type (resources/arbor-server.sh and the
# SERVER_TYPE switch in resources/post-create.sh).
#
# The behaviours under test: the default (no SERVER_TYPE) boot is the Spigot boot, with no
# Arbor argument anywhere; SERVER_TYPE=arbor starts the official jar with
# -javaagent:<agent>=<mods dir>; every download is checked against its pinned checksum and
# a mismatch deletes the file and stops the boot (fail closed); and a bad SERVER_TYPE or an
# unsupported Minecraft version is refused before anything is downloaded.
# post-create.sh runs for real here, against a stub wrapper jar and `java`; downloads are
# file:// URLs, so nothing leaves the machine.
set -euo pipefail

RED='\033[0;31m'
GREEN='\033[0;32m'
YELLOW='\033[1;33m'
NC='\033[0m'

test_log() { echo -e "${YELLOW}[TEST]${NC} $1"; }
test_success() { echo -e "${GREEN}[SUCCESS]${NC} $1"; }
test_error() { echo -e "${RED}[ERROR]${NC} $1"; }

SCRIPT_DIR="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
RESOURCES="$SCRIPT_DIR/../resources"
TEST_ROOT="$(mktemp -d)"
FAILURES=0

# shellcheck disable=SC2317  # called via trap
cleanup() { rm -rf "$TEST_ROOT"; }
trap cleanup EXIT

assert_true() {
    local description="$1"; shift
    if "$@"; then test_success "$description"; else test_error "$description"; FAILURES=$((FAILURES + 1)); fi
}
assert_false() {
    local description="$1"; shift
    if "$@"; then test_error "$description"; FAILURES=$((FAILURES + 1)); else test_success "$description"; fi
}

# --- fixtures ---------------------------------------------------------------

FIX="$TEST_ROOT/fixtures"
mkdir -p "$FIX"
printf 'official server jar stand-in' > "$FIX/server.jar"
printf 'agent stand-in' > "$FIX/arbor-agent.jar"
printf 'bridge stand-in' > "$FIX/arbor-bridge.jar"
printf 'mod stand-in' > "$FIX/hello-arbor.jar"
SERVER_SHA1="$(sha1sum "$FIX/server.jar" | cut -d' ' -f1)"
AGENT_SHA256="$(sha256sum "$FIX/arbor-agent.jar" | cut -d' ' -f1)"
BRIDGE_SHA256="$(sha256sum "$FIX/arbor-bridge.jar" | cut -d' ' -f1)"
MOD_SHA256="$(sha256sum "$FIX/hello-arbor.jar" | cut -d' ' -f1)"
WRONG_SHA256="$(printf 'something else' | sha256sum | cut -d' ' -f1)"

# A `java` that records the environment the wrapper is started with. The wrapper (not this
# script) builds the server command line from MINECRAFT_SERVER_JAR and JAVA_OPTS, and
# ServerCommandLineTest pins that part, so these two variables are "what the server is
# started with".
STUBS="$TEST_ROOT/stubs"
mkdir -p "$STUBS/jvm/java-21-openjdk-amd64/bin"
# shellcheck disable=SC2016  # literal stub body
printf '#!/bin/sh\nenv | grep -E "^(MINECRAFT_SERVER_JAR|JAVA_OPTS)=" > "$JAVA_ARGS_FILE"\n' > "$STUBS/jvm/java-21-openjdk-amd64/bin/java"
chmod +x "$STUBS/jvm/java-21-openjdk-amd64/bin/java"
# shellcheck disable=SC2016
printf '#!/bin/sh\necho "$0"\n' > "$STUBS/java-for-minecraft.sh"
chmod +x "$STUBS/java-for-minecraft.sh"
touch "$STUBS/wrapper.jar"

# post-create.sh with the paths it hard-codes pointed into the sandbox.
PATCHED="$TEST_ROOT/post-create.sh"
sed -e "s|/resources/java-for-minecraft.sh|$STUBS/java-for-minecraft.sh|" \
    -e "s|/usr/lib/jvm|$STUBS/jvm|" \
    -e "s|^BUILD_DIR=.*|BUILD_DIR=\"$TEST_ROOT/build\"|" \
    "$RESOURCES/post-create.sh" > "$PATCHED"

# boot <name> [VAR=value ...]: run the boot script in a fresh server dir; $SD is that dir,
# $JAVA_ARGS_FILE the server variables the wrapper got, $LOG the boot output. Returns the script's status.
boot() {
    local name="$1"; shift
    SD="$TEST_ROOT/$name/server"
    LOG="$TEST_ROOT/$name/boot.log"
    JAVA_ARGS_FILE="$TEST_ROOT/$name/java-args"
    mkdir -p "$SD" "$TEST_ROOT/build"
    : > "$TEST_ROOT/build/spigot-26.3.jar"
    env -i PATH="$PATH" TEST_ROOT="$TEST_ROOT" SERVER_DIR="$SD" JAVA_ARGS_FILE="$JAVA_ARGS_FILE" \
        MINECRAFT_WRAPPER_JAR="$STUBS/wrapper.jar" MINECRAFT_VERSION=26.3 \
        OPERATOR_UUID= OPERATOR_NAME= OVERWRITE_EXISTING_SERVER=false \
        GAMEMODE=survival SERVER_MOTD=t PVP_ENABLED=true DIFFICULTY=normal MAX_PLAYERS=2 \
        ONLINE_MODE=true RCON_PASSWORD=x \
        "$@" bash "$PATCHED" > "$LOG" 2>&1
}

arbor_env() {
    ARBOR_ENV=("SERVER_TYPE=arbor"
        "ARBOR_SERVER_JAR_URL=file://$FIX/server.jar" "ARBOR_SERVER_JAR_SHA1=$SERVER_SHA1"
        "ARBOR_AGENT_URL=file://$FIX/arbor-agent.jar" "ARBOR_AGENT_SHA256=$AGENT_SHA256"
        "ARBOR_BRIDGE_URL=file://$FIX/arbor-bridge.jar" "ARBOR_BRIDGE_SHA256=$BRIDGE_SHA256"
        "ARBOR_SERVER_LIB=$RESOURCES/arbor-server.sh")
}

# shellcheck disable=SC2317  # invoked indirectly, as an argument to assert_true
log_has() { grep -qF -- "$1" "$LOG"; }
# shellcheck disable=SC2317
args_have() { grep -qF -- "$1" "$JAVA_ARGS_FILE"; }
# shellcheck disable=SC2317
args_lack_arbor() { ! grep -qi 'javaagent\|arbor' "$JAVA_ARGS_FILE"; }
# shellcheck disable=SC2317
no_files() { [ -z "$(find "$SD" -name "$1" 2>/dev/null)" ]; }

# --- tests ------------------------------------------------------------------

test_log "default: no SERVER_TYPE is the Spigot boot"
assert_true "default boot succeeds" boot default
assert_true "default starts spigot-26.3.jar" args_have "MINECRAFT_SERVER_JAR=spigot-26.3.jar"
assert_true "default JAVA_OPTS is the unchanged default" args_have "JAVA_OPTS=-Xmx2G -Xms1G"
assert_true "default sets the Spigot jar name" test -f "$SD/spigot-26.3.jar"
assert_true "default adds no Arbor argument" args_lack_arbor
assert_false "default downloads nothing Arbor" test -d "$SD/arbor"
assert_true "explicit SERVER_TYPE=spigot is the same boot" boot explicit SERVER_TYPE=spigot
assert_true "explicit spigot adds no Arbor argument" args_lack_arbor

test_log "arbor: the official jar with the agent"
arbor_env
assert_true "arbor boot succeeds" boot arbor "${ARBOR_ENV[@]}"
assert_true "server jar installed" test -f "$SD/server-26.3.jar"
assert_true "agent installed" test -f "$SD/arbor/arbor-agent.jar"
assert_true "bridge installed beside the agent" test -f "$SD/arbor/arbor-bridge.jar"
assert_true "mods dir exists" test -d "$SD/mods"
assert_false "no Spigot jar copied for arbor" test -f "$SD/spigot-26.3.jar"
assert_true "agent argument names the agent and the mods dir" \
    args_have "-javaagent:$SD/arbor/arbor-agent.jar=$SD/mods"
assert_true "arbor starts the official jar" args_have "MINECRAFT_SERVER_JAR=server-26.3.jar"
assert_true "arbor keeps the configured JAVA_OPTS" \
    boot opts "${ARBOR_ENV[@]}" "JAVA_OPTS=-Xmx1G" && args_have "JAVA_OPTS=-Xmx1G -javaagent:"
assert_true "second boot reuses the verified files" boot arbor "${ARBOR_ENV[@]}"
assert_true "second boot says already present" log_has "Verified, already present: server-26.3.jar"

test_log "arbor: mods with pins"
assert_true "pinned mod installs" boot mods "${ARBOR_ENV[@]}" "ARBOR_MODS=file://$FIX/hello-arbor.jar|$MOD_SHA256"
assert_true "mod is in mods/" test -f "$SD/mods/hello-arbor.jar"
assert_false "mod with a wrong sha stops the boot" \
    boot badmod "${ARBOR_ENV[@]}" "ARBOR_MODS=file://$FIX/hello-arbor.jar|$WRONG_SHA256"
assert_true "...and the bad mod is deleted" no_files 'hello-arbor.jar*'
assert_false "a mod entry without a sha stops the boot" \
    boot nosha "${ARBOR_ENV[@]}" "ARBOR_MODS=file://$FIX/hello-arbor.jar"

test_log "arbor: fail closed"
assert_false "agent with a wrong sha stops the boot" \
    boot badagent "${ARBOR_ENV[@]}" "ARBOR_AGENT_SHA256=$WRONG_SHA256"
assert_true "...with the mismatch named" log_has "does not match its pinned SHA-256"
assert_true "...the bad agent is deleted" no_files 'arbor-agent.jar*'
assert_false "...java was never started" test -f "$JAVA_ARGS_FILE"
assert_false "server jar with a wrong sha1 stops the boot" \
    boot badjar "${ARBOR_ENV[@]}" "ARBOR_SERVER_JAR_SHA1=$(printf x | sha1sum | cut -d' ' -f1)"
assert_true "...the bad server jar is deleted" no_files 'server-26.3.jar*'
assert_false "a missing agent pin stops the boot" boot nopin "${ARBOR_ENV[@]}" ARBOR_AGENT_SHA256=
assert_false "a missing agent URL stops the boot" boot nourl "${ARBOR_ENV[@]}" ARBOR_AGENT_URL=
assert_false "an unreachable download stops the boot" \
    boot unreachable "${ARBOR_ENV[@]}" "ARBOR_BRIDGE_URL=file://$FIX/missing.jar"
assert_false "a malformed sha stops the boot" boot malformed "${ARBOR_ENV[@]}" ARBOR_AGENT_SHA256=abc
SD="$TEST_ROOT/tamper/server"
mkdir -p "$SD/arbor"
printf 'tampered' > "$SD/arbor/arbor-agent.jar"
LOG="$TEST_ROOT/tamper/boot.log"
JAVA_ARGS_FILE="$TEST_ROOT/tamper/java-args"
env -i PATH="$PATH" TEST_ROOT="$TEST_ROOT" SERVER_DIR="$SD" JAVA_ARGS_FILE="$JAVA_ARGS_FILE" \
    MINECRAFT_WRAPPER_JAR="$STUBS/wrapper.jar" MINECRAFT_VERSION=26.3 OPERATOR_UUID= OPERATOR_NAME= \
    OVERWRITE_EXISTING_SERVER=false GAMEMODE=survival SERVER_MOTD=t PVP_ENABLED=true DIFFICULTY=normal \
    MAX_PLAYERS=2 ONLINE_MODE=true RCON_PASSWORD=x BUILD_DIR=x "${ARBOR_ENV[@]}" \
    bash "$PATCHED" > "$LOG" 2>&1 || true
assert_true "a tampered agent on the volume is replaced by the verified one" \
    test "$(sha256sum "$SD/arbor/arbor-agent.jar" | cut -d' ' -f1)" = "$AGENT_SHA256"

test_log "refusals before anything is downloaded"
assert_false "unknown SERVER_TYPE is refused" boot badtype SERVER_TYPE=paper
assert_true "...with a message" log_has "SERVER_TYPE must be spigot or arbor"
assert_false "arbor on an unsupported Minecraft version is refused" \
    boot badver "${ARBOR_ENV[@]}" MINECRAFT_VERSION=26.2
assert_false "...and downloads nothing" test -f "$SD/server-26.2.jar"

test_log "arbor leaves the Spigot-only steps out"
assert_true "arbor boots with DEFAULT_PLUGINS set" \
    boot noplug "${ARBOR_ENV[@]}" "DEFAULT_PLUGINS=file://$FIX/hello-arbor.jar"
assert_false "...and does not install it" test -f "$SD/plugins/hello-arbor.jar"
assert_false "no plugins/ folder is created for arbor" test -d "$SD/plugins"

if [ "$FAILURES" -eq 0 ]; then
    test_success "all Arbor server type tests passed"
else
    test_error "$FAILURES test(s) failed"
    exit 1
fi

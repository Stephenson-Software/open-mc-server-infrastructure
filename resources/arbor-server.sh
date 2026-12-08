#!/bin/bash
# Functions for the optional Arbor server type (SERVER_TYPE=arbor), sourced by
# post-create.sh. Arbor runs the official, unmodified Minecraft server jar with a Java
# agent (-javaagent:<arbor-agent.jar>=<mods dir>) instead of Spigot. Nothing here runs
# unless SERVER_TYPE=arbor, so the default (Spigot) path is unchanged.
#
# Nothing Arbor-related is baked into the image: the agent is a private project and the
# image is public, and the game jar belongs to Mojang. Everything is downloaded at boot
# from URLs the operator pins together with a checksum, and a file whose checksum does not
# match is deleted and the boot FAILS (fail closed): an unverified jar is never run.
#
# Environment (all required when SERVER_TYPE=arbor, except ARBOR_MODS):
#   ARBOR_AGENT_URL, ARBOR_AGENT_SHA256    arbor-agent.jar
#   ARBOR_BRIDGE_URL, ARBOR_BRIDGE_SHA256  arbor-bridge.jar (the agent needs it beside it)
#   ARBOR_SERVER_JAR_URL, ARBOR_SERVER_JAR_SHA1
#       the official server jar for MINECRAFT_VERSION: "downloads.server" of that version's
#       entry in https://piston-meta.mojang.com/mc/game/version_manifest_v2.json (Mojang
#       publishes a SHA-1 for it)
#   ARBOR_MODS   optional, comma-separated "URL|SHA256" entries, installed into mods/
#
# Needs SERVER_DIR and log() from post-create.sh (or a test harness).

# Minecraft versions the Arbor agent has a hook table for.
ARBOR_SUPPORTED_VERSIONS="${ARBOR_SUPPORTED_VERSIONS:-26.3}"

arbor_digest() { # algo(256|1) file -> hex digest on stdout
    case "$1" in
        256) sha256sum "$2" | cut -d' ' -f1 ;;
        1) sha1sum "$2" | cut -d' ' -f1 ;;
        *) return 1 ;;
    esac
}

# arbor_fetch_verified <url> <algo 256|1> <expected hex> <dest>
# Installs <dest> only if its digest equals <expected>. A <dest> that is already there and
# matches is kept (no download); one that does not match is replaced; a download that does
# not match is deleted and the function fails. <dest> is never left half-written.
arbor_fetch_verified() {
    local url="$1" algo="$2" expected="$3" dest="$4" want_len
    case "$algo" in 256) want_len=64 ;; 1) want_len=40 ;; *) return 1 ;; esac
    expected="$(printf '%s' "$expected" | tr 'A-F' 'a-f')"
    if [ -z "$url" ] || ! printf '%s' "$expected" | grep -Eq "^[0-9a-f]{${want_len}}\$"; then
        log "ERROR: $(basename "$dest"): a URL and a SHA-${algo} (${want_len} hex digits) are both required."
        return 1
    fi
    if [ -f "$dest" ] && [ "$(arbor_digest "$algo" "$dest")" = "$expected" ]; then
        log "Verified, already present: $(basename "$dest")"
        return 0
    fi
    local staged="${dest}.incoming"
    rm -f "$staged"
    log "Downloading $(basename "$dest")..."
    if ! curl -fsSL --max-time 300 -o "$staged" "$url"; then
        rm -f "$staged"
        log "ERROR: download of $(basename "$dest") failed."
        return 1
    fi
    if [ "$(arbor_digest "$algo" "$staged")" != "$expected" ]; then
        rm -f "$staged"
        log "ERROR: $(basename "$dest") does not match its pinned SHA-${algo}; it was deleted and will not be used."
        return 1
    fi
    mv "$staged" "$dest"
    log "Installed and verified: $(basename "$dest")"
}

# Function: Setup an Arbor server: the official server jar, the agent and bridge, the mods.
# Idempotent. Never touches the world, plugins/ or any other file on the volume.
arbor_setup_server() {
    case " ${ARBOR_SUPPORTED_VERSIONS} " in
        *" ${MINECRAFT_VERSION} "*) ;;
        *)
            log "ERROR: SERVER_TYPE=arbor supports Minecraft ${ARBOR_SUPPORTED_VERSIONS}, but MINECRAFT_VERSION is ${MINECRAFT_VERSION}."
            return 1
            ;;
    esac
    mkdir -p "$SERVER_DIR/arbor" "$SERVER_DIR/mods"
    arbor_fetch_verified "${ARBOR_SERVER_JAR_URL:-}" 1 "${ARBOR_SERVER_JAR_SHA1:-}" \
        "$SERVER_DIR/server-${MINECRAFT_VERSION}.jar" || return 1
    arbor_fetch_verified "${ARBOR_AGENT_URL:-}" 256 "${ARBOR_AGENT_SHA256:-}" \
        "$SERVER_DIR/arbor/arbor-agent.jar" || return 1
    arbor_fetch_verified "${ARBOR_BRIDGE_URL:-}" 256 "${ARBOR_BRIDGE_SHA256:-}" \
        "$SERVER_DIR/arbor/arbor-bridge.jar" || return 1

    local entry url sha
    local IFS=','
    local -a mods
    read -ra mods <<< "${ARBOR_MODS:-}"
    for entry in "${mods[@]}"; do
        entry="${entry#"${entry%%[![:space:]]*}"}"
        entry="${entry%"${entry##*[![:space:]]}"}"
        [ -n "$entry" ] || continue
        url="${entry%|*}"
        sha="${entry##*|}"
        if [ "$url" = "$entry" ]; then
            log "ERROR: ARBOR_MODS entry has no |SHA256: $entry"
            return 1
        fi
        arbor_fetch_verified "$url" 256 "$sha" "$SERVER_DIR/mods/$(basename "$url")" || return 1
    done
}

# The JVM option that loads the agent; the part after "=" is the mods folder. The wrapper
# splits JAVA_OPTS on whitespace, so SERVER_DIR must not contain spaces (/mcserver does not).
arbor_javaagent_opt() {
    echo "-javaagent:$SERVER_DIR/arbor/arbor-agent.jar=$SERVER_DIR/mods"
}

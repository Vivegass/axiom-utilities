#!/usr/bin/env bash
# Builds Axiom Utilities for every supported Minecraft version (1.20.1, 1.21.1, 1.21.4, 1.21.8,
# 1.21.11, 26.1, 26.2, 26.3) through Gradle + Stonecutter - see AGENTS.md, "Мультиверсионная сборка".
#
# Usage:
#   bash build.sh              - builds all 8 versions, jars land in build/release/ and
#                                versions/<mc>/build/libs/axiom-utilities-<ver>+mc<mc>.jar
#   bash build.sh <gradle args> - passed straight to ./gradlew, e.g.:
#                                bash build.sh :26.3:build           (single version)
#                                bash build.sh :1.20.1:buildAndCollect
#
# Axiom 6.1.x-6.2.x jars are not redistributable: one per Minecraft version lives in libs/.
set -euo pipefail
cd "$(dirname "$0")"

# This machine has a broken dual-stack socket setup (IPv6 loopback is unusable), which breaks
# the Gradle client <-> daemon TCP handshake when Java uses wildcard binds. Forcing the IPv4
# stack fixes it. JAVA_TOOL_OPTIONS reaches the client, the daemon and all workers.
export JAVA_TOOL_OPTIONS="${JAVA_TOOL_OPTIONS:+$JAVA_TOOL_OPTIONS }-Djava.net.preferIPv4Stack=true"

if [ "$#" -eq 0 ]; then
    exec ./gradlew buildAndCollect
else
    exec ./gradlew "$@"
fi

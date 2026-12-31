#!/usr/bin/env bash
# Запуск для разработки на отдельных данных: настоящие настройки и сервер (~/.config/kodo,
# ~/.local/share/kodo) не трогаются. Сборка с потолком памяти: у компьютера нет свопа.
set -e
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$HOME/toolchain/jdk}"
export XDG_DATA_HOME="${KODO_DEV_DATA:-/tmp/kodo-dev}/data"
export XDG_CONFIG_HOME="${KODO_DEV_DATA:-/tmp/kodo-dev}/config"
mkdir -p "$XDG_DATA_HOME" "$XDG_CONFIG_HOME"
exec systemd-run --user --scope -q -p MemoryMax=3000M -p CPUQuota=150% nice -n 10 \
  ./gradlew run --no-daemon -Pkotlin.compiler.execution.strategy=in-process --max-workers=2 "$@"

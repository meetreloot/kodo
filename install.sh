#!/usr/bin/env bash
# Ставит kodo на этот компьютер: ~/.local/share/kodo-app, команда `kodo`, ярлык в меню.
set -e
cd "$(dirname "$0")"
export JAVA_HOME="${JAVA_HOME:-$HOME/toolchain/jdk}"
systemd-run --user --scope -q -p MemoryMax=3000M -p CPUQuota=150% nice -n 10 \
  ./gradlew createDistributable --no-daemon -Pkotlin.compiler.execution.strategy=in-process --max-workers=2
APP="$HOME/.local/share/kodo-app"
rm -rf "$APP"
cp -r build/compose/binaries/main/app/kodo "$APP"
mkdir -p "$HOME/.local/bin" "$HOME/.local/share/applications" "$HOME/.local/share/icons/hicolor/512x512/apps"
ln -sf "$APP/bin/kodo" "$HOME/.local/bin/kodo"
cp src/main/resources/icon.png "$HOME/.local/share/icons/hicolor/512x512/apps/kodo.png"
cp src/main/resources/icon.png "$APP/kodo.png"
# a menu that doesn't rescan hicolor still finds the icon by its full path
gtk-update-icon-cache -q -t "$HOME/.local/share/icons/hicolor" 2>/dev/null || true
cat > "$HOME/.local/share/applications/kodo.desktop" <<D
[Desktop Entry]
Name=kodo
Comment=OpenCode with a little cloud
Exec=$APP/bin/kodo
Icon=$APP/kodo.png
Terminal=false
Type=Application
Categories=Development;
StartupWMClass=kodo
D
update-desktop-database -q "$HOME/.local/share/applications" 2>/dev/null || true
echo "Готово: команда kodo и ярлык в меню"

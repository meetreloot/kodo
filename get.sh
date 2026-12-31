#!/usr/bin/env bash
# Ставит kodo для ПК из последнего релиза на GitHub: ~/.local/share/kodo-app, команда `kodo`, ярлык в меню.
#   curl -fsSL https://raw.githubusercontent.com/meetreloot/kodo/main/get.sh | bash
set -e
REPO=meetreloot/kodo
URL=$(curl -fsSL "https://api.github.com/repos/$REPO/releases/latest" | grep -o '"browser_download_url": *"[^\"]*linux-x64\.tar\.gz"' | head -1 | sed 's/.*"\(https[^"]*\)"/\1/')
[ -n "$URL" ] || { echo "Не нашёл сборку в релизах $REPO"; exit 1; }
TMP=$(mktemp -d); trap 'rm -rf "$TMP"' EXIT
echo "Скачиваю $(basename "$URL")…"
curl -fL# "$URL" -o "$TMP/kodo.tar.gz"
tar -xzf "$TMP/kodo.tar.gz" -C "$TMP"
APP="$HOME/.local/share/kodo-app"
rm -rf "$APP"
mv "$TMP/kodo" "$APP"
mkdir -p "$HOME/.local/bin" "$HOME/.local/share/applications" "$HOME/.local/share/icons/hicolor/512x512/apps"
ln -sf "$APP/bin/kodo" "$HOME/.local/bin/kodo"
cp "$APP/kodo.png" "$HOME/.local/share/icons/hicolor/512x512/apps/kodo.png"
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
echo "Готово: команда kodo и ярлык в меню. Если kodo был открыт, закрой его и запусти снова."

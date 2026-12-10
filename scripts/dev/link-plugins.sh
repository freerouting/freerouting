#!/usr/bin/env bash
set -euo pipefail

KICAD_VERSION="${1:-10.0}"
REPO_ROOT="$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)"
KICAD_SRC="$REPO_ROOT/integrations/KiCad/kicad-freerouting"
KICAD_PLUGINS_DIR="${HOME}/.local/share/kicad/${KICAD_VERSION}/3rdparty/plugins"
if [[ "$(uname -s)" == "Darwin" ]]; then
  KICAD_PLUGINS_DIR="${HOME}/Documents/KiCad/${KICAD_VERSION}/3rdparty/plugins"
fi

mkdir -p "$KICAD_PLUGINS_DIR"
TARGET="$KICAD_PLUGINS_DIR/app_freerouting_kicad-plugin"
rm -rf "$TARGET"
ln -s "$KICAD_SRC" "$TARGET"

echo "Linked KiCad plugin: $TARGET -> $KICAD_SRC"
echo "Export for dev sessions:"
echo "  export FREEROUTING__PLUGIN__DEV_MODE=true"
if [[ -f "$REPO_ROOT/build/native/nativeCompile/freerouting-cli" ]]; then
  echo "  export FREEROUTING__PLUGIN__CLI_PATH=\"$REPO_ROOT/build/native/nativeCompile/freerouting-cli\""
elif [[ -f "$REPO_ROOT/build/libs/freerouting-current-executable.jar" ]]; then
  echo "  export FREEROUTING__PLUGIN__CLI_PATH=\"$REPO_ROOT/build/libs/freerouting-current-executable.jar\""
fi

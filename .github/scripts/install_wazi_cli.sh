#!/usr/bin/env bash
set -euo pipefail
# Install the FULL Wazi Code 3.0.0 desktop app (engine + egress runtime) and
# expose its patched opencode-cli as the factory's `opencode` binary.
#
# Why the whole app and not just the CLI: on a fresh launch the app itself
#   * stages the patched CLI and runs `serve --service` — the background
#     service every `opencode run` attaches to via
#     ~/.local/state/opencode/service.json,
#   * runs the Wazi egress gateway on loopback with routing+autoRotate
#     enabled by default, and
#   * keeps a 2s watchdog on the engine log that rotates to a fresh
#     probe-verified WARP exit whenever "Free usage limit reached" appears
#     (the anonymous free tier limits per IP, so a fresh exit restores it).
# The app is started headlessly (Xvfb) by .github/scripts/start_wazi_app.sh.
#
# Layout (all under WAZI_HOME, cache-friendly):
#   $WAZI_HOME/app/wazicode-linux-x64/   the complete official 3.0.0 release
#   $WAZI_HOME/app/.../resources/opencode-cli   patched engine binary
#   $WAZI_HOME/shim/...                  POSIX shims the patch points at
#                                         (incl. photon_rs_bg.wasm)
#   $HOME/.local/bin/opencode             the `opencode` every script calls
#
# Env overrides: WAZI_TARBALL_URL, WAZI_SHA256, WAZI_HOME, WAZI_SHIM_BASE.
# Idempotent: a cached/restored install (marker + intact layout) skips the
# download + patch entirely.

WAZI_VERSION="3.0.0"
WAZI_TARBALL_URL="${WAZI_TARBALL_URL:-https://github.com/DiyonGamage/Wazi-Code/releases/download/v3.0.0/Wazi-Code-3.0.0-linux-x64.tar.gz}"
WAZI_SHA256="${WAZI_SHA256:-409398a9e7f1cc0e2a54fb4e20248059a58bdc1a65954fb170d75297f049c277}"
WAZI_HOME="${WAZI_HOME:-$HOME/wazi}"
WAZI_SHIM_BASE="${WAZI_SHIM_BASE:-$WAZI_HOME/shim}"
WAZI_MARKER="$WAZI_HOME/.wazi-app-${WAZI_VERSION}-installed"

APP_DIR="$WAZI_HOME/app/wazicode-linux-x64"
APP_CLI="$APP_DIR/resources/opencode-cli"

ROOT="$(git rev-parse --show-toplevel)"

installed_layout_ok() {
  [ -f "$WAZI_MARKER" ] \
    && [ -x "$APP_DIR/ai.wazicode" ] \
    && [ -x "$APP_CLI" ] \
    && "$APP_CLI" --version 2>/dev/null | grep -q "v${WAZI_VERSION}" \
    && [ -d "$WAZI_SHIM_BASE/photon-node" ] \
    && [ -x "$HOME/.local/bin/opencode" ] \
    && "$HOME/.local/bin/opencode" --version 2>/dev/null | grep -q "v${WAZI_VERSION}"
}

if installed_layout_ok; then
  echo "Wazi Code app ${WAZI_VERSION} already installed (cache hit); skipping download+patch."
else
  # Moves must land on a clean destination: `mv` into an existing dir nests
  # (app/app) and breaks the idempotent layout check.
  rm -rf "$WAZI_HOME/app" "$WAZI_HOME/extract" "$WAZI_MARKER"
  mkdir -p "$WAZI_HOME/extract"
  TARBALL="$WAZI_HOME/wazi-download.tar.gz"
  echo "Downloading Wazi Code ${WAZI_VERSION} Linux tarball (~347MB)..."
  curl -fsSL --retry 3 --retry-delay 5 -o "$TARBALL" "$WAZI_TARBALL_URL"
  echo "$WAZI_SHA256  $TARBALL" | sha256sum -c -
  tar -xzf "$TARBALL" -C "$WAZI_HOME/extract"
  mkdir -p "$WAZI_HOME/app"
  mv "$WAZI_HOME/extract/wazicode-linux-x64" "$WAZI_HOME/app/"
  rm -rf "$WAZI_HOME/extract" "$TARBALL"

  # POSIX shims the patched binary resolves its five embedded module paths
  # against (photon also needs its wasm next to __dirname).
  mkdir -p "$WAZI_SHIM_BASE/npmcli/run-script/lib" \
           "$WAZI_SHIM_BASE/npmcli/arborist/lib" \
           "$WAZI_SHIM_BASE/wfa" \
           "$WAZI_SHIM_BASE/effect/platform-node" \
           "$WAZI_SHIM_BASE/photon-node"
  if [ ! -f "$WAZI_SHIM_BASE/photon-node/photon_rs_bg.wasm" ]; then
    pkgdir="$(mktemp -d)"
    if ( cd "$pkgdir" \
         && npm pack @silvia-odwyer/photon-node@0.3.4 --silent >/dev/null 2>&1 \
         && tar xzf silvia-odwyer-photon-node-0.3.4.tgz \
         && cp package/photon_rs_bg.wasm "$WAZI_SHIM_BASE/photon-node/" ); then
      echo "photon wasm installed."
    else
      echo "::warning::photon wasm fetch failed; image tooling may be unavailable (text lanes unaffected)."
    fi
    rm -rf "$pkgdir"
  fi

  # Patch the embedded Windows build paths to the POSIX shims (idempotent,
  # same byte length, both storage forms).
  python3 "$ROOT/.github/scripts/wazi_patch_cli.py" "$APP_CLI" "$WAZI_SHIM_BASE"
fi

mkdir -p "$HOME/.local/bin"
install -m 0755 "$APP_CLI" "$HOME/.local/bin/opencode"
if [ -n "${GITHUB_PATH:-}" ]; then
  echo "$HOME/.local/bin" >> "$GITHUB_PATH"
fi

# Hard gate: the factory's `opencode` must BE the Wazi engine.
VERSION_OUT="$("$HOME/.local/bin/opencode" --version)"
echo "installed opencode: ${VERSION_OUT}"
echo "$VERSION_OUT" | grep -q "v${WAZI_VERSION}"

touch "$WAZI_MARKER"
echo "Wazi Code app install complete (engine + egress runtime)."

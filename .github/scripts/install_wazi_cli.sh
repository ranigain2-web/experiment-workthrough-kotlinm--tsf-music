#!/usr/bin/env bash
set -euo pipefail
# Install the Wazi Code 3.0.0 engine (patched opencode-cli v3.0.0) as the
# factory's `opencode` binary — replacing the stock OpenCode v2 CLI install.
#
# Why: the Wazi engine is the OpenCode v3 CLI with the free Community tier
# plus the bundled Cloudflare WARP egress tooling (`usque`) that the
# wazi_egress.sh self-healing layer uses to rotate the runner's exit IP when
# the anonymous free-tier per-IP rolling window is exhausted.
#
# Layout (all under WAZI_HOME, cache-friendly):
#   $WAZI_HOME/opencode-cli   patched engine binary
#   $WAZI_HOME/tunnel/usque   WARP MASQUE HTTP-proxy tool
#   $WAZI_HOME/shim/...       POSIX shims the binary patch points at
#                              (incl. photon_rs_bg.wasm)
#   $HOME/.local/bin/opencode the `opencode` binary every factory script calls
#
# Env overrides: WAZI_TARBALL_URL, WAZI_SHA256, WAZI_HOME, WAZI_SHIM_BASE.
# Idempotent: a cached/restored v3.0.0 payload skips the download + patch.

WAZI_VERSION="3.0.0"
WAZI_TARBALL_URL="${WAZI_TARBALL_URL:-https://github.com/DiyonGamage/Wazi-Code/releases/download/v3.0.0/Wazi-Code-3.0.0-linux-x64.tar.gz}"
WAZI_SHA256="${WAZI_SHA256:-409398a9e7f1cc0e2a54fb4e20248059a58bdc1a65954fb170d75297f049c277}"
WAZI_HOME="${WAZI_HOME:-$HOME/wazi}"
WAZI_SHIM_BASE="${WAZI_SHIM_BASE:-$WAZI_HOME/shim}"

ROOT="$(git rev-parse --show-toplevel)"

if [ -x "$HOME/.local/bin/opencode" ] \
   && "$HOME/.local/bin/opencode" --version 2>/dev/null | grep -q "v${WAZI_VERSION}" \
   && [ -d "$WAZI_SHIM_BASE/photon-node" ] \
   && [ -x "$WAZI_HOME/tunnel/linux/usque" ]; then
  echo "Wazi engine v${WAZI_VERSION} already installed (cache hit); skipping download+patch."
else
  if [ -x "$WAZI_HOME/opencode-cli" ] \
     && "$WAZI_HOME/opencode-cli" --version 2>/dev/null | grep -q "v${WAZI_VERSION}" \
     && [ -d "$WAZI_SHIM_BASE/photon-node" ] \
     && [ -x "$WAZI_HOME/tunnel/linux/usque" ]; then
    echo "Restored cached Wazi payload; skipping download+patch."
  else
    # Moves must land on a clean destination: `mv` into an existing dir
    # nests (tunnel/tunnel) and breaks the idempotent cache-hit check.
    rm -rf "$WAZI_HOME/extract" "$WAZI_HOME/tunnel" "$WAZI_HOME/opencode-cli"
    mkdir -p "$WAZI_HOME/extract"
    TARBALL="$WAZI_HOME/wazi-download.tar.gz"
    echo "Downloading Wazi Code ${WAZI_VERSION} Linux tarball (~347MB)..."
    curl -fsSL --retry 3 --retry-delay 5 -o "$TARBALL" "$WAZI_TARBALL_URL"
    echo "$WAZI_SHA256  $TARBALL" | sha256sum -c -
    tar -xzf "$TARBALL" -C "$WAZI_HOME/extract" \
      wazicode-linux-x64/resources/opencode-cli \
      wazicode-linux-x64/resources/tunnel
    rm -f "$TARBALL"
    mv "$WAZI_HOME/extract/wazicode-linux-x64/resources/opencode-cli" "$WAZI_HOME/opencode-cli"
    mv "$WAZI_HOME/extract/wazicode-linux-x64/resources/tunnel" "$WAZI_HOME/tunnel"
    rm -rf "$WAZI_HOME/extract"
  fi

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

  # Patch the embedded Windows build paths to the POSIX shims (idempotent).
  python3 "$ROOT/.github/scripts/wazi_patch_cli.py" "$WAZI_HOME/opencode-cli" "$WAZI_SHIM_BASE"
fi

mkdir -p "$HOME/.local/bin"
install -m 0755 "$WAZI_HOME/opencode-cli" "$HOME/.local/bin/opencode"
if [ -n "${GITHUB_PATH:-}" ]; then
  echo "$HOME/.local/bin" >> "$GITHUB_PATH"
fi

# Hard gate: the factory's `opencode` must BE the Wazi engine.
VERSION_OUT="$("$HOME/.local/bin/opencode" --version)"
echo "installed opencode: ${VERSION_OUT}"
echo "$VERSION_OUT" | grep -q "v${WAZI_VERSION}"

# Soft gate: free model catalog reachable (network sanity).
if timeout 60 "$HOME/.local/bin/opencode" models 2>/dev/null | grep -q "deepseek-v4.1-flash-free"; then
  echo "free model catalog reachable (deepseek-v4.1-flash-free listed)."
else
  echo "::warning::opencode models catalog not reachable right now; continuing."
fi

echo "Wazi engine install complete."

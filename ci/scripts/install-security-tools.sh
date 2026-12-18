#!/usr/bin/env bash
# Idempotent, user-local installer for the CI security scanners (Gitleaks, Trivy, pip-audit). No sudo required.
#   bash ci/scripts/install-security-tools.sh            install/repair anything missing or at the wrong version
#   bash ci/scripts/install-security-tools.sh --check    report only; exit 1 if anything is missing
# Installs under ${CI_TOOLS_DIR:-$HOME/.ci-tools}/bin, which lib.sh puts on PATH for every CI script.
# Versions and SHA-256 hashes are pinned in security-tools.env. TLS verification is never disabled; corporate
# proxies/CAs are honoured through the standard https_proxy / SSL_CERT_FILE / CURL_CA_BUNDLE variables.
set -Eeuo pipefail
source "$(dirname "${BASH_SOURCE[0]}")/lib.sh"
source "$(dirname "${BASH_SOURCE[0]}")/security-tools.env"

check_only=false
[[ "${1:-}" == "--check" ]] && check_only=true

tools_dir="$(security_tools_dir)"
bin_dir="$tools_dir/bin"
mkdir -p "$bin_dir"

[[ "$(uname -s)" == "Linux" ]] || die "Unsupported OS '$(uname -s)': this installer supports Linux only."
case "$(uname -m)" in
  x86_64|amd64)  gl_arch=x64;   tv_arch=64bit ;;
  aarch64|arm64) gl_arch=arm64; tv_arch=ARM64 ;;
  *) die "Unsupported CPU architecture '$(uname -m)' (supported: x86_64, aarch64)." ;;
esac
log "Platform: linux/$(uname -m); tools directory: $tools_dir"

for cmd in curl tar sha256sum; do require_cmd "$cmd" "Install it with your package manager (needs admin once)."; done

work="$(mktemp -d "${TMPDIR:-/tmp}/ci-sectools.XXXXXX")"
trap 'rm -rf -- "$work"' EXIT

# Serialize concurrent builds on one agent.
if command -v flock >/dev/null 2>&1; then
  exec 8>"$tools_dir/.install.lock"
  flock -w 300 8 || die "Timed out waiting for another security-tool installation to finish."
fi

installed_version() { # <binary> <version args...>
  local bin="$1"; shift
  [[ -x "$bin" ]] || return 1
  "$bin" "$@" 2>/dev/null | head -n 5
}

download() { # <url> <dest>
  curl --fail --silent --show-error --location --proto '=https' --tlsv1.2 \
    --retry 3 --retry-delay 3 --connect-timeout 15 --max-time 300 -o "$2" "$1" \
    || die "Download failed: $1 (check network access to github.com / proxy / corporate CA; TLS verification is NOT bypassed)."
}

# fetch_verified <archive-url> <checksums-url> <archive-name> <pinned-sha256> <dest>
fetch_verified() {
  local url="$1" sums_url="$2" name="$3" pinned="$4" dest="$5" actual official
  [[ -n "$pinned" ]] || die "No pinned SHA-256 for $name in security-tools.env."
  download "$url" "$dest"
  actual="$(sha256sum "$dest" | awk '{print $1}')"
  [[ "$actual" == "$pinned" ]] || die "Checksum mismatch for $name: expected $pinned, got $actual. Refusing to install."
  if curl --fail --silent --location --proto '=https' --tlsv1.2 --connect-timeout 15 --max-time 60 -o "$work/sums.txt" "$sums_url"; then
    official="$(awk -v n="$name" '$2 == n {print $1}' "$work/sums.txt")"
    [[ "$official" == "$pinned" ]] || die "Pinned hash for $name differs from the upstream checksum file ($official). Investigate before continuing."
  else
    warn "Upstream checksum file unreachable; verified against the pinned hash only."
  fi
  log "Checksum verified: $name"
}

ensure_gitleaks() {
  local bin="$bin_dir/gitleaks" pin="GITLEAKS_SHA256_linux_$gl_arch" name url base
  if installed_version "$bin" version | grep -qx "$GITLEAKS_VERSION"; then log "gitleaks $GITLEAKS_VERSION already installed."; return; fi
  $check_only && { warn "gitleaks $GITLEAKS_VERSION is not installed."; return 1; }
  name="gitleaks_${GITLEAKS_VERSION}_linux_${gl_arch}.tar.gz"
  base="https://github.com/gitleaks/gitleaks/releases/download/v${GITLEAKS_VERSION}"
  fetch_verified "$base/$name" "$base/gitleaks_${GITLEAKS_VERSION}_checksums.txt" "$name" "${!pin:-}" "$work/$name"
  mkdir -p "$work/gl" && tar -xzf "$work/$name" -C "$work/gl" gitleaks
  install -m 0755 "$work/gl/gitleaks" "$bin.new" && mv -f "$bin.new" "$bin"
  installed_version "$bin" version | grep -qx "$GITLEAKS_VERSION" || die "gitleaks installed but does not report version $GITLEAKS_VERSION."
  log "Installed gitleaks $GITLEAKS_VERSION."
}

ensure_trivy() {
  local bin="$bin_dir/trivy" pin="TRIVY_SHA256_Linux_$tv_arch" name base
  if installed_version "$bin" --version | grep -q "Version: $TRIVY_VERSION"; then log "trivy $TRIVY_VERSION already installed."; return; fi
  $check_only && { warn "trivy $TRIVY_VERSION is not installed."; return 1; }
  name="trivy_${TRIVY_VERSION}_Linux-${tv_arch}.tar.gz"
  base="https://github.com/aquasecurity/trivy/releases/download/v${TRIVY_VERSION}"
  fetch_verified "$base/$name" "$base/trivy_${TRIVY_VERSION}_checksums.txt" "$name" "${!pin:-}" "$work/$name"
  mkdir -p "$work/tv" && tar -xzf "$work/$name" -C "$work/tv" trivy
  install -m 0755 "$work/tv/trivy" "$bin.new" && mv -f "$bin.new" "$bin"
  installed_version "$bin" --version | grep -q "Version: $TRIVY_VERSION" || die "trivy installed but does not report version $TRIVY_VERSION."
  log "Installed trivy $TRIVY_VERSION."
}

ensure_pip_audit() {
  local venv="$tools_dir/pip-audit-$PIP_AUDIT_VERSION" py="${CI_PYTHON_EXE:-python3}"
  # pip-audit resolves insights/requirements.txt with its own interpreter, which must satisfy the packages' Python >= 3.10.
  if installed_version "$venv/bin/pip-audit" --version | grep -qx "pip-audit $PIP_AUDIT_VERSION" \
      && "$venv/bin/python" -c 'import sys; sys.exit(sys.version_info < (3, 10))' 2>/dev/null; then
    ln -sfn "$venv/bin/pip-audit" "$bin_dir/pip-audit"
    log "pip-audit $PIP_AUDIT_VERSION already installed."; return
  fi
  $check_only && { warn "pip-audit $PIP_AUDIT_VERSION is not installed."; return 1; }
  command -v "$py" >/dev/null 2>&1 || die "Python interpreter '$py' not found (needed to create the pip-audit virtual environment)."
  rm -rf -- "$venv"
  "$py" -m venv "$venv" || die "Could not create a virtual environment with $py (on Debian/Ubuntu: apt install python3-venv)."
  "$venv/bin/python" -m pip install --disable-pip-version-check --quiet --timeout 30 --retries 3 \
    "pip-audit==$PIP_AUDIT_VERSION" || { rm -rf -- "$venv"; die "pip install pip-audit==$PIP_AUDIT_VERSION failed (check access to the Python package index / proxy / corporate CA)."; }
  ln -sfn "$venv/bin/pip-audit" "$bin_dir/pip-audit"
  installed_version "$venv/bin/pip-audit" --version | grep -qx "pip-audit $PIP_AUDIT_VERSION" || die "pip-audit installed but does not report version $PIP_AUDIT_VERSION."
  log "Installed pip-audit $PIP_AUDIT_VERSION."
}

rc=0
ensure_gitleaks || rc=1
ensure_trivy || rc=1
ensure_pip_audit || rc=1
((rc == 0)) || die "One or more security tools are missing. Run: bash ci/scripts/install-security-tools.sh"
log "Security tools ready in $bin_dir"

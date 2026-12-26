#!/usr/bin/env bash
# Pasang me-mote di laptop (Fedora / Arch):
#   curl -fsSL https://raw.githubusercontent.com/Adomancer/me-mote/main/scripts/install.sh | bash
# Dari repo yang sudah di-clone: bash scripts/install.sh [install|update|uninstall]
# Aman dijalankan ulang: yang sudah ada dilewati.
set -euo pipefail

DATA="${XDG_DATA_HOME:-$HOME/.local/share}/me-mote"
CONF="${XDG_CONFIG_HOME:-$HOME/.config}"
BIN="$HOME/.local/bin/control"
UNIT="$CONF/systemd/user/control-daemon.service"
RULE=/etc/udev/rules.d/60-me-mote-uinput.rules

# Bahasa mengikuti me-shell kalau ada, selain itu bahasa sistem
if [ -f "$CONF/me-shell/config.json" ]; then
    if grep -q '"language": *"en"' "$CONF/me-shell/config.json"; then ui=en; else ui=id; fi
else
    case "${LC_ALL:-${LC_MESSAGES:-${LANG:-}}}" in id* | in_*) ui=id ;; *) ui=en ;; esac
fi
say() { if [ "$ui" = en ]; then printf '  %s\n' "$2"; else printf '  %s\n' "$1"; fi; }
die() { say "$@" >&2; exit 1; }
have() { command -v "$1" >/dev/null; }

[ "$(id -u)" != 0 ] || die "Jalankan sebagai user biasa, bukan root." "Run this as your normal user, not as root."

distro() {
    . /etc/os-release 2>/dev/null || true
    case "${ID:-} ${ID_LIKE:-}" in *arch*) echo arch ;; *fedora*) echo fedora ;; *) echo unknown ;; esac
}

pkgs() {
    say "Memasang paket: $*" "Installing packages: $*"
    case "$(distro)" in
    arch) sudo pacman -S --needed --noconfirm "$@" ;;
    fedora) sudo dnf install -y "$@" ;;
    *) die "Distro tidak dikenal. Pasang sendiri: $*" "Unknown distro. Install these yourself: $*" ;;
    esac
}

node_ok() { [ -x /usr/bin/node ] && /usr/bin/node -e 'const [a, b] = process.versions.node.split(".").map(Number); process.exit(a > 22 || a === 22 && b >= 18 ? 0 : 1)'; }

install_packages() {
    local want=() item cmd fedora arch
    # perintah:paket Fedora:paket Arch
    for item in git:git:git go:golang:go gcc:gcc:gcc g++:gcc-c++:gcc make:make:make python3:python3:python \
        wf-recorder:wf-recorder:wf-recorder grim:grim:grim wl-copy:wl-clipboard:wl-clipboard tmux:tmux:tmux \
        playerctl:playerctl:playerctl brightnessctl:brightnessctl:brightnessctl magick:ImageMagick:imagemagick \
        parec:pulseaudio-utils:libpulse tailscale:tailscale:tailscale; do
        IFS=: read -r cmd fedora arch <<<"$item"
        have "$cmd" && continue
        if [ "$(distro)" = arch ]; then want+=("$arch"); else want+=("$fedora"); fi
    done
    if [ ! -x /usr/bin/node ] || [ ! -x /usr/bin/npm ]; then
        if [ "$(distro)" = arch ]; then want+=(nodejs npm)
        elif [ ! -x /usr/bin/node ] && dnf -q repoquery nodejs24-bin 2>/dev/null | grep -q .; then want+=(nodejs24-bin nodejs24-npm-bin)
        else want+=(/usr/bin/node /usr/bin/npm); fi
    fi
    if [ ${#want[@]} -gt 0 ]; then pkgs "${want[@]}"; fi
    node_ok || die "Butuh Node 22.18 atau lebih baru di /usr/bin/node." "Node 22.18 or newer is needed at /usr/bin/node."
}

# Mouse dan keyboard virtual butuh /dev/uinput. uaccess hanya memberi izin ke user yang sedang login di laptop ini.
allow_input() {
    [ -w /dev/uinput ] && return
    say "Mengizinkan mouse dan keyboard virtual" "Allowing the virtual mouse and keyboard"
    echo 'KERNEL=="uinput", SUBSYSTEM=="misc", TAG+="uaccess", OPTIONS+="static_node=uinput"' | sudo tee "$RULE" >/dev/null
    echo uinput | sudo tee /etc/modules-load.d/me-mote.conf >/dev/null
    { sudo modprobe uinput && sudo udevadm control --reload && sudo udevadm trigger --action=change --name-match=uinput && sudo udevadm settle; } || true
    [ -w /dev/uinput ] || say "Izinnya berlaku setelah laptop di-restart." "This takes effect after you restart the laptop."
}

build() {
    say "Menyiapkan daemon" "Preparing the daemon"
    # Paket opsionalnya hanya salinan Claude Code (600 MB); yang dipakai adalah yang terpasang di laptop
    (cd "$root/daemon" && npm ci --omit=dev --omit=optional --no-audit --no-fund --loglevel=error)
    (cd "$root/daemon" && /usr/bin/node -e 'import("node-pty").catch(() => process.exit(1))') ||
        die "Modul terminal (node-pty) gagal dibangun." "The terminal module (node-pty) could not be built."
    (cd "$root/input-helper" && go build -o input-helper .)
}

link() {
    mkdir -p "$(dirname "$2")"
    if [ -e "$2" ] && [ ! -L "$2" ]; then die "$2 sudah dipakai program lain. Pindahkan dulu." "$2 belongs to another program. Move it first."; fi
    ln -sfn "$1" "$2"
}

start() {
    link "$root/bin/control" "$BIN"
    link "$root/systemd/control-daemon.service" "$UNIT"
    systemctl --user daemon-reload
    systemctl --user enable control-daemon
    systemctl --user restart control-daemon
    systemctl is-active -q tailscaled || sudo systemctl enable --now tailscaled
}

next_steps() {
    echo
    say "me-mote terpasang. Tinggal hubungkan HP:" "me-mote is installed. Now connect your phone:"
    if ! tailscale status >/dev/null 2>&1; then
        say "- Login Tailscale di laptop: sudo tailscale up" "- Sign in to Tailscale on the laptop: sudo tailscale up"
    fi
    say "- Pasang Tailscale di HP dengan akun yang sama" "- Install Tailscale on the phone with the same account"
    say "- Pasang aplikasi me-mote di HP: https://github.com/Adomancer/me-mote#phone" "- Install the me-mote app on the phone: https://github.com/Adomancer/me-mote#phone"
    say "- Jalankan: control pair, lalu scan QR-nya" "- Run: control pair, then scan the QR code"
    case ":$PATH:" in *":$HOME/.local/bin:"*) ;; *) say "Tambahkan ~/.local/bin ke PATH supaya perintah control ditemukan." "Add ~/.local/bin to your PATH so the control command is found." ;; esac
    echo
}

uninstall() {
    systemctl --user disable --now control-daemon 2>/dev/null || true
    local f
    for f in "$BIN" "$UNIT"; do if [ -L "$f" ]; then rm -f "$f"; fi; done
    systemctl --user daemon-reload || true
    if [ -f "$RULE" ]; then sudo rm -f "$RULE" /etc/modules-load.d/me-mote.conf; fi
    say "me-mote dilepas. Pairing di $CONF/control dan folder $root tidak dihapus." "me-mote is detached. The pairing in $CONF/control and the folder $root were kept."
}

here="$(cd "$(dirname "${BASH_SOURCE[0]:-$0}")" 2>/dev/null && pwd || true)"
if [ -z "$here" ] || [ ! -f "$here/../daemon/package.json" ]; then
    # Lewat curl: ambil repo dulu
    have git || pkgs git
    say "Mengambil me-mote..." "Getting me-mote..."
    if [ -d "$DATA/.git" ]; then git -C "$DATA" pull -q --ff-only; else git clone -q --depth 1 https://github.com/Adomancer/me-mote "$DATA"; fi
    exec bash "$DATA/scripts/install.sh" "$@"
fi
root="$(cd "$here/.." && pwd)"

case "${1:-install}" in
install)
    install_packages
    allow_input
    build
    start
    next_steps
    ;;
update)
    before="$(git -C "$root" rev-parse HEAD)"
    git -C "$root" pull -q --ff-only
    if [ "$before" = "$(git -C "$root" rev-parse HEAD)" ]; then say "me-mote sudah versi terbaru" "me-mote is up to date"; exit 0; fi
    exec bash "$root/scripts/install.sh" install
    ;;
uninstall) uninstall ;;
*) die "Pakai: install.sh [install|update|uninstall]" "Usage: install.sh [install|update|uninstall]" ;;
esac

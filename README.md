<div align="center">

<img src=".github/banner.png" width="100%" alt="me-mote logo, a pointer with a loose dot, next to the Remote page of the app on a phone">

# me-mote

Control a Hyprland laptop from an Android phone: see and touch its screen, use the phone as a trackpad from bed, watch its video on the phone, or open a terminal.

[Features](#features) · [How it works](#how-it-works) · [Install](#install) · [Commands](#commands) · [Security](#security) · [Troubleshooting](#troubleshooting)

</div>

## About

Remote desktop apps squeeze a whole desktop onto a phone and leave you aiming at tiny targets. me-mote makes each job a native phone page instead, and streams the screen only when you need to see it.

It is the pocket companion to [me-shell](https://github.com/Adomancer/me-shell). The home page shows your laptop's own wallpaper, the colors follow it, and the dot-matrix clock rearranges into whatever just changed.

> [!NOTE]
> This is a personal project, built and tested on one setup: Fedora 44, Hyprland 0.57, an NVIDIA GPU, and Android 16. The app itself is in Indonesian.

## Features

| Page | What it does |
| --- | --- |
| **Home** (Beranda) | Recent snapshot of the laptop screen, quick toggles, volume, and open windows |
| **Screen** (Layar) | Live H.264 video. Tap to click, hold to right-click, pinch to zoom, plus a trackpad |
| **Watch** (Nonton) | Moves the laptop's video and sound to the phone, in sync. Mutes and darkens the laptop, opens streaming sites, and keeps the sound going with the phone screen off |
| **Remote** | Trackpad, keyboard, and playback controls with no video stream. The phone's volume keys change the laptop's volume, and the phone dims itself while you watch |
| **Terminal** | A tmux session that survives disconnects and can be opened on the laptop too |
| **Controls** (Kendali) | Battery, volume, brightness, lock, suspend, and launching apps |

<div align="center">

<img src=".github/screenshots/home.webp" width="280" alt="Home page: a dot-matrix clock over the laptop's wallpaper, a preview of the laptop screen, and buttons for Watch, Remote, Terminal, and Controls">
&nbsp;&nbsp;
<img src=".github/screenshots/remote.webp" width="280" alt="Remote page: a dot-matrix video timer, a dotted trackpad, a volume slider, and playback buttons">

<sub>The Home page, and the Remote page for controlling a video from bed</sub>

</div>

- **Works away from home** through Tailscale, on Wi-Fi or mobile data, with no ports open to the internet.
- **Remote standby** (Siaga) keeps the laptop from suspending, including when the lid is closed.
- **Quiet in the background:** the screen stream stops when you leave the app.

### Optional: Claude Code

Off by default, and the app shows no trace of it until you run `control claude on` on the laptop, or turn on **Claude on the phone** in me-shell under Settings → me-mote. It adds a page to start or resume Claude Code sessions, read them as a document, and approve or deny each action, plus notifications when Claude needs permission or finishes.

## How it works

```
Android app  ── WebSocket over Tailscale ──>  daemon on the laptop
(Kotlin, Compose)                             ├─ screen    wf-recorder → H.264
                                              ├─ sound     PipeWire monitor → parec → PCM
                                              ├─ input     Go helper → /dev/uinput
                                              ├─ terminal  node-pty → tmux
                                              ├─ media     playerctl (MPRIS)
                                              ├─ system    hyprctl, wpctl, brightnessctl, me-shell
                                              └─ Claude    Claude Agent SDK (optional)
```

| Folder | Contents |
| --- | --- |
| `daemon/` | Laptop server. Node running TypeScript directly, no build step |
| `input-helper/` | Virtual mouse and keyboard, in Go |
| `android/` | The app |
| `systemd/`, `bin/`, `scripts/` | User service, the `control` command, and the installer |
| `branding/` | Logo files and [how to use them](branding/README.md) |

The app was first called Control, so the command, the service, and the config folder still use that name.

## Install

One line on the laptop, on Fedora or Arch:

```sh
curl -fsSL https://raw.githubusercontent.com/Adomancer/me-mote/main/scripts/install.sh | bash
```

It installs the packages below, allows the virtual mouse and keyboard, sets up the `control` command and its service, and turns on Tailscale. Running it again is safe. If you use me-shell, pick **Phone remote** in its installer or run `me-shell remote` instead.

Then sign in with `sudo tailscale up` and continue with [Phone](#phone).

To update or remove it later (`me-shell update` updates both):

```sh
bash ~/.local/share/me-mote/scripts/install.sh update
bash ~/.local/share/me-mote/scripts/install.sh uninstall
```

### Requirements

- Hyprland, PipeWire, and systemd
- Node 22.18 or newer at `/usr/bin/node`, and Go
- `wf-recorder`, `grim`, `wl-clipboard`, `tmux`, `playerctl`, `brightnessctl`, and ImageMagick 7
- Write access to `/dev/uinput`, and a US keyboard layout for typing
- Tailscale on both devices, signed in to the same account
- Android 11 or newer
- JDK and Android SDK 37, only to build the app yourself

Optional: me-shell for locking, keeping the screen awake, colors, and wallpaper; [Claude Code](#optional-claude-code) for the Claude page.

### Laptop, by hand

Run these from the repository folder:

```sh
sudo systemctl enable --now tailscaled
sudo tailscale up

(cd daemon && npm ci --omit=optional)
(cd input-helper && go build -o input-helper .)

mkdir -p ~/.local/bin ~/.config/systemd/user
ln -s "$PWD/bin/control" ~/.local/bin/control
ln -s "$PWD/systemd/control-daemon.service" ~/.config/systemd/user/
systemctl --user daemon-reload
systemctl --user enable --now control-daemon
```

Check uinput access with `test -w /dev/uinput && echo ok`. Without it, the trackpad and keyboard do nothing. The installer adds a udev rule for this.

### Phone

1. Install Tailscale and sign in with the same account.
2. Download [me-mote.apk](https://github.com/Adomancer/me-mote/releases/latest/download/me-mote.apk) on the phone and open it. Android asks you to allow installs from your browser the first time.
3. Run `control pair` on the laptop and scan the QR code with the phone's camera.

To try it over a cable without Tailscale, run `adb reverse tcp:8765 tcp:8765`, then `control pair --usb`, and open the printed link on the phone.

To build the app yourself, connect the phone with USB debugging on and run:

```sh
(cd android && ./gradlew assembleRelease)
adb install -r android/app/build/outputs/apk/release/app-release.apk
```

Your build is signed with your own debug key, so uninstall the downloaded app first, then pair again.

## Commands

| Command | What it does |
| --- | --- |
| `control status` | Show whether phones may connect, whether Siaga is on, and which phones are connected |
| `control on`, `control off` | Allow or block phone connections. Phones stay paired. While off, Siaga stops holding off suspend |
| `control standby on\|off` | Turn Siaga on or off from the laptop |
| `control claude on\|off` | Show or hide the Claude page on the phone. Turning it off closes sessions started from the phone |
| `control pair` | Show a pairing QR code. It works once and expires after 5 minutes |
| `control devices` | List paired phones |
| `control revoke <id\|all>` | Remove access. A connected phone in use is dropped within about 20 seconds |
| `journalctl --user -u control-daemon -f` | Follow the log |

With me-shell, the same switches are in the System panel and in Settings → me-mote. Lock, screen-off, and suspend times are in Settings → System.

## Configuration

Optional, in `~/.config/control/config.json`. Restart the service after changing it.

| Key | Default |
| --- | --- |
| `port` | `8765` |
| `name` | The laptop's hostname |
| `projectsDir` | `~/Documents/project` |
| `claudePath` | `~/.local/bin/claude` |
| `antigravityPath` | `/opt/antigravity-ide-Linux/antigravity-ide` |
| `sites` | Shortcuts on the Watch page, as `[{"name": "YouTube", "url": "https://www.youtube.com"}]`. Replaces the built-in list |

Write full paths; `~` is not expanded in this file.

## Security

A paired phone has full access to the laptop: it can type, run commands, and see the screen. If you lose the phone, run `control revoke all`.

- The daemon listens only on localhost and the Tailscale address.
- The laptop stores only hashes of access tokens. The phone encrypts its token with Android Keystore.
- The app is locked behind fingerprint, face, or PIN.
- Every released APK is signed with the same key. `apksigner verify --print-certs me-mote.apk` should show this SHA-256 digest: `e81c3b885c5b85902b50bd08a40b756d762e1c1d81ab50fe33539afdbdf1ff88`

The Claude page uses the Claude Code login on the laptop, for your own use only. To use an API key instead, set `ANTHROPIC_API_KEY` with `systemctl --user edit control-daemon`.

## Troubleshooting

- **Laptop unreachable:** check that it is on, awake, and shows up in `tailscale status` on both sides.
- **Laptop suspends by itself:** turn on Siaga. It also blocks suspending from the laptop itself, so turn it off when you want the laptop to sleep.
- **Phone cannot connect but the laptop is on:** run `control status`. `control on` allows connections again.
- **Screen stays black:** check the log. The encoder falls back from NVENC to software when NVENC fails.
- **Sound stops and the video pauses while watching:** the phone was unreachable for 30 seconds. The laptop's speaker and brightness are put back at the same time.
- **Mobile data runs out fast:** Watch uses up to 4.3 GB an hour on Tajam and 1.6 GB on Hemat.
- **Full-screen button does nothing:** it sends the `F` key, so click the video once first.
- **Clipboard changes while typing:** text outside ASCII, such as é or emoji, is typed by pasting it.

## Development

```sh
(cd daemon && npm run check && npm test)
(cd android && ./gradlew testDebugUnitTest lintDebug assembleRelease)
```

Release builds use the key described by `~/.config/me-mote-signing/signing.properties` (or the file in `ME_MOTE_SIGNING`), and the debug key when there is none.

To publish a release, raise `versionCode` and `versionName` in `android/app/build.gradle.kts`, commit, then push a matching tag. GitHub Actions builds, signs, and publishes the APK:

```sh
git tag v0.2.0 && git push origin main v0.2.0
```

## Logo

<picture>
  <source media="(prefers-color-scheme: dark)" srcset="branding/logo-dark.svg">
  <img src="branding/logo-light.svg" width="260" alt="me-mote">
</picture>

A mote is a tiny speck. The laptop's pointer lets go of its tail, and the loose dot is the part you hold in your hand. It is also one dot from the app's dot-matrix clock and trackpad, and inside the app it takes its color from your wallpaper.

## Credits

[Space Grotesk](https://github.com/floriankarsten/space-grotesk) and [JetBrains Mono](https://github.com/JetBrains/JetBrainsMono) under the SIL Open Font License, and [xterm.js](https://github.com/xtermjs/xterm.js) under the MIT License. The license texts are in `licenses/` and `term/` under `android/app/src/main/assets`.

## License

[GPL-3.0](LICENSE)

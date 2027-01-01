# KDE Connect Mod

Chat with a model running on your Linux laptop and copy photos between Linux and Android. Both features work offline over a local network or KDE Connect’s Bluetooth beta.

You need **KDE Connect on Linux** and **KDE Connect mod on Android**. The Linux downloads are plugins for your existing app, not standalone programs.

## 1. Install the Linux plugins

Check your version with `kdeconnect-cli --version`. From [Releases](https://github.com/NewtonChutney/kde-connect-extensions/releases), choose the `desktop-v…` release matching **both your KDE Connect version and CPU architecture** (`uname -m`). Download `kdeconnect_llm.so` and `kdeconnect_clipboard.so` to `~/Downloads`.

On a Linux desktop with systemd, paste this into a terminal as your normal user. It installs the plugins for your account and restarts KDE Connect without removing your pairings.

```bash
(
  set -e
  plugins="$HOME/.local/lib/kdeconnect-llm"
  config="${XDG_CONFIG_HOME:-$HOME/.config}/environment.d"
  mkdir -p "$plugins/kdeconnect" "$config"
  install -m 755 ~/Downloads/kdeconnect_{llm,clipboard}.so "$plugins/kdeconnect/"
  echo 'QT_PLUGIN_PATH=${HOME}/.local/lib/kdeconnect-llm${QT_PLUGIN_PATH:+:$QT_PLUGIN_PATH}' > "$config/80-kdeconnect-llm.conf"
  systemctl --user daemon-reload
  systemd-run --user --collect --property=PartOf=graphical-session.target \
    --setenv="QT_PLUGIN_PATH=$plugins${QT_PLUGIN_PATH:+:$QT_PLUGIN_PATH}" \
    "$(command -v kdeconnectd)" --replace
)
```

## 2. Pair your phone

Download `kde-connect-mod-v<version>.apk` from the newest [Android release](https://github.com/NewtonChutney/kde-connect-extensions/releases?q=android-v). It uses the upstream package name (`org.kde.kdeconnect_tp`) and replaces the store app: uninstall the Play Store / F-Droid KDE Connect first, then install the mod. It is signed with our own key, so the store app and the mod cannot update each other; switching back requires uninstalling the mod. Android and desktop releases have independent version numbers.

1. Connect both devices to the same Wi-Fi network or a private hotspot. Internet access isn’t required.
2. Open **KDE Connect** (the mod build) on your phone, select the laptop and request pairing. Check that the codes match before accepting on Linux.
3. In Linux **KDE Connect**, select the phone and enable **AI Chat** and **Clipboard sync** in its plugin settings. Enable **Clipboard sync** on the phone too. If the new plugins are missing, log out of Linux and back in.

**Bluetooth instead of Wi-Fi:** Pair the devices in Bluetooth settings first, enable **Bluetooth (beta)** in both KDE Connect apps and grant Nearby Devices access on Android. Then pair inside KDE Connect as above.

## 3. Use the extensions

**AI Chat:** In LM Studio on Linux, download and load a model, then start the local server at `127.0.0.1:1234`. Leave LAN serving off. On your phone, open the laptop → **AI Chat**, refresh the model list, choose a model and send a message. Keep the laptop awake.

**Photo clipboard:** Copy a screenshot or choose **Copy image**, not **Copy link**. Paste into an app that accepts images. On Android 10+, you may need to tap **Send clipboard** under the laptop in the mod app. PNG, JPEG, WebP and GIF are supported up to 50 MiB and 50 megapixels.

## Uninstall

Remove the two `.so` files from `~/.local/lib/kdeconnect-llm/kdeconnect/` and `80-kdeconnect-llm.conf` from `~/.config/environment.d/` (or your custom XDG config directory). Log out and back in. Uninstall the mod app on Android to remove its data.

[Build from source, configure Ollama, or maintain releases →](agents.md)

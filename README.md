# KDE Connect extensions: offline AI chat and photo clipboard

A Linux plugin and a side-by-side Android build of KDE Connect. The laptop runs the model. The phone sends chat text through KDE Connect, not directly to an HTTP endpoint. The desktop accepts requests only from paired devices with **AI Chat** enabled. Keep the laptop awake and ventilated during inference.

## Build and install

- Linux: KDE Connect and its core library matching `desktop_tag` in `upstream.env`, Qt 6.10+ (Core, Gui, Network, Concurrent, Test), KF6 CoreAddons and GuiAddons development files, Git 2.45+, Bash, CMake 3.22+, make, tar and a C++20 compiler. On Fedora: `sudo dnf install kdeconnectd kde-connect-libs qt6-qtbase-devel kf6-kcoreaddons-devel kf6-kguiaddons-devel git cmake make gcc-c++ tar util-linux`. The desktop plugin uses private headers. Check `kdeconnect-cli --version`; if the system has a newer release, use the weekly updater below first.
- Android: JDK 21, Android SDK platform 37.0, build tools 36.0.0 and platform tools. Set `JAVA_HOME` and `ANDROID_HOME` to the JDK and SDK directories and put `$ANDROID_HOME/platform-tools` on `PATH`. The build downloads upstream sources and Gradle dependencies. Enable USB or wireless debugging, authorize the laptop and check `adb devices -l` before installing. With multiple devices use `adb -s SERIAL install -r …`.
- Signing: back up `.signing/llm.keystore` privately. Restore it **before the first build on a new machine** to update an existing install. Otherwise the build generates a new key. The debug signing password is conventional, not a security boundary. Never commit the keystore. An incompatible signature requires the original key or uninstalling the custom app and losing its data.

```sh
gh repo clone NewtonChutney/kde-connect-extensions
cd kde-connect-extensions
./build.sh
./desktop/install.sh
adb install -r .build/app/build/outputs/apk/debug/kdeconnect-android-debug.apk
```

`install.sh` installs only for the current systemd desktop user, sets the Qt plugin search path via `environment.d` and replaces the running daemon. Existing sessions may need a logout/login for System Settings to pick up the new search path. The Android app is **KDE Connect AI** (`org.kde.kdeconnect_tp.llm`), not an update to the store app. It has its own identity and pairing keys. Avoid running both apps at once if discovery fails.

`./build.sh` builds both platforms, runs the Qt bridge and Android chat/clipboard tests, and assembles the APK. For Android only, use `./android/build.sh` with the JDK on `PATH`. The combined build also recognizes this laptop’s local `.build/{jdk,sdk,rpm/usr,gradle-<version>}` toolchain. Otherwise it uses system libraries and the upstream Gradle wrapper. `.build/app` and `.build/headers` are regenerated; edit the overlays in `android/` and `desktop/` instead. `.build/` and `.signing/` are excluded from Git.

## Weekly updates

**Orca → Automations → KDE Connect: weekly upstream rebase and rebuild** checks every Saturday at **09:00 Asia/Kolkata**, with a 48-hour catch-up window. The scheduled precheck `./tools/weekly.sh --check` exits 0 for a new eligible build or a pending upload, and 3 when there is nothing to do. With no work, Orca skips OMP, builds and notifications. **Run now** bypasses Orca’s precheck, but `./tools/weekly.sh` repeats the check before doing any work.

Only the **newest stable numeric tag** (`vMAJOR.MINOR.PATCH`) for each platform is eligible. Desktop excludes development patch numbers 80 and above. Branch tips, superseded releases, and tags at or below the committed or last successfully built version are skipped. A failed build remains eligible for retry. The initial Android base is ahead of v1.37.8; the updater waits for a newer tag rather than building that snapshot. Desktop waits for the installed KDE Connect version to match the newest tag because it uses private headers. This does not block an Android release.

### Private release uploads

Install `gh`, `jq`, `notify-send` (Fedora: `libnotify`), `flock` and GNU coreutils. Sign in with `gh auth login` on this laptop with write access to the private repository. Push the extension commit to GitHub first; releases target the **exact local committed HEAD** used for the build, not whatever `main` points to later. No branch is pulled, pushed or changed by the job. Keep `.signing/llm.keystore` on this machine.

Each eligible platform rebases in `.build/weekly/<platform>/work/` and runs its tests and build. This executes upstream code as your user. Success stages the binaries, patches, pins and extension commit in `.build/weekly/<platform>/latest/`, retaining one `previous/`. The job publishes **only** the signed APK or both Linux `.so` files to [private GitHub Releases](https://github.com/NewtonChutney/kde-connect-extensions/releases) under `android-v…` or `desktop-v…`. It verifies uploaded SHA-256 digests before publishing the draft. It never installs an update. Use `./build.sh` instead for a local-only build.

Published tags are skipped. If an upload fails, the next check can resume the matching draft from the successful local build without rebuilding, provided that tag is still current. Do not delete `latest/` while an upload is pending. A conflicting tag, mismatched draft or unexpected asset needs manual review in GitHub Releases.

### Failure notifications and logs

Orca’s **Done** status and terminal snapshot describe the agent session, not necessarily the build. Script failures (including tag lookup or upload failures) request a critical Plasma notification. When `ORCA_CLI_COMMAND` is available the script also marks the workspace unread on failure and summarizes the outcome on its card unless it already has an unrelated comment. Check `.build/weekly/last-run.log` for the full last run and `.build/weekly/last-failure.log` for the last error. Skips preserve these reports. On a rebase conflict, inspect `.build/weekly/<platform>/work/.build/<platform>/` before retrying; the next build replaces `work/`.

Orca lists any nonzero precheck or timeout as `skipped_precheck`. Run `./tools/weekly.sh --check` in a terminal to diagnose it. Alerts require a running user desktop; the script cannot report a scheduler or agent failure that prevents it from starting.

To recreate the schedule, restore the key and build tools, run `./build.sh` first and check for an existing automation to avoid duplicates. In Orca use the name and schedule above, a 2,880-minute grace period, OMP, existing workspace (this checkout), session reuse off, and precheck `./tools/weekly.sh --check` with a 120-second timeout. Use this prompt:

> Run `./tools/weekly.sh` once from the workspace root and wait for completion. The script handles notifications and private GitHub Releases. Report only this run’s builds, release URLs or failures and the log path. If nothing is eligible, say so and stop. Do not retry, edit sources, resolve conflicts, install, commit, push branches, manually upload anything, or expose signing material.

### Review and adopt an update

Start with a clean checkout. Review the upstream changes and patches. If the saved extension commit differs from HEAD, account for any intervening changes before applying the update. **Do not replace the entire `upstream.env`**: each output contains only that platform’s pins.

```sh
platform=android  # or desktop
out=.build/weekly/$platform/latest
cat "$out/extension-commit" "$out/upstream.env"
git rev-parse HEAD
# After review, edit the matching lines in upstream.env using the printed values.
cp "$out/"*.patch "$platform/"
git diff -- upstream.env "$platform"
./build.sh "--$platform-only"
git add upstream.env "$platform/"*.patch
git commit -m "Refresh KDE Connect $platform upstream pins and overlays"
git push
```

Install the rebuilt modules or APK with the commands above. For a failed upgrade, restore the last working pins and patches together; desktop headers must still match the installed daemon.

## Travel setup

1. Before going offline, download a chat model and runtime in LM Studio. Load the model, start the local server on `127.0.0.1:1234` and keep LAN serving disabled. `curl http://127.0.0.1:1234/v1/models` should list the model.
2. Pair Android and Linux in their Bluetooth settings. Enable **Bluetooth (beta)** in the Linux KDE Connect app’s Settings and **Enable bluetooth (beta)** in **KDE Connect AI → Settings** on Android. Grant Nearby Devices access. Pair the laptop in the app too, comparing the verification codes. KDE Connect chooses the transport; turn Wi-Fi and mobile data off to test Bluetooth alone. KDE Connect 26.12 disables Bluetooth by default because it can interfere with other Bluetooth devices. If needed, a private Wi-Fi hotspot works without Internet.
3. In Linux KDE Connect settings enable **AI Chat** for that phone only. Alternatively, find the new ID with `kdeconnect-cli --list-devices` and run:

   ```sh
   gdbus call --session --dest org.kde.kdeconnect --object-path "/modules/kdeconnect/devices/$DEVICE_ID" --method org.kde.kdeconnect.device.setPluginEnabled kdeconnect_llm true
   ```

4. Tap **AI Chat** under the laptop in the phone app, refresh models, select one and send a message. Stop interrupts a generation; Regenerate repeats the latest prompt. After a disconnect the screen refreshes models when the link returns but does not silently resend a prompt.

The phone keeps the last 32 turns per device in private, non-backed-up storage. Clear them with the trash button. Only complete prior turns that fit the 65,536 UTF-16 unit request limit are sent. Choose a suitable model context window. Desktop server logging is controlled by the server itself.

To use another **local** OpenAI-compatible server (e.g. Ollama on port 11434), set `port` in `~/.config/kdeconnect/<device-id>/kdeconnect_llm/config` under `[General]`. An optional `token` in the same section is sent as a bearer token. Protect this plaintext file with mode 600. Disable and re-enable the plugin to reload. The phone cannot change the endpoint or supply arbitrary HTTP options.

## Photo clipboard

Enable **Clipboard sync** on both paired devices in the custom build. Copy a screenshot or a PNG, JPEG, WebP or GIF (up to 50 MiB and 50 megapixels). Linux can also send a copied local image file. Paste into an app that accepts image clips, not a plain text field. On Android 10 and later, copy the image, then tap **Send clipboard** for the laptop in **KDE Connect AI** if automatic background reading is unavailable. Use **Copy image**, not **Copy link**.

The Linux install shadows the system clipboard module for this user, keeping its settings. The Android build requests photos only, not arbitrary copied documents. Images are not replayed on reconnect. Received photos use private Android cache storage and are replaced on the next received photo. Disabling clipboard sync does not disable AI Chat.

To remove the extensions, uninstall **KDE Connect AI** on the phone, remove `kdeconnect_llm.so` and `kdeconnect_clipboard.so` from `~/.local/lib/kdeconnect-llm/kdeconnect/` and remove `~/.config/environment.d/80-kdeconnect-llm.conf`, then log out and back in. The store app and distribution packages are separate.

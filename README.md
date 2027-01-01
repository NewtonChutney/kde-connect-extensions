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

**Orca → Automations → KDE Connect: weekly upstream rebase and rebuild** runs every Monday at **09:00 Asia/Kolkata**. Orca can catch up once within 24 hours of a missed run. Each run opens a fresh OMP terminal in the existing local workspace so it can use the local toolchain, cache and signing key. Check the automation’s run history and terminal for the report. Use **Run now** to launch it manually or disable it in Automations to stop the schedule. For a direct run without Orca, execute `./tools/weekly.sh` from the project root.

The schedule lives in Orca, not in GitHub. To recreate it on another machine, restore the key, configure the build tools for the Orca terminal, and run `./build.sh` first. Ensure the local Orca scheduler, OMP and network are available. In **Automations**, check for an existing entry before creating one. Use the name and schedule above, a 1,440-minute missed-run grace period, OMP, **existing workspace** (this checkout), session reuse off, and this prompt:

> From the existing kde-connect-extensions workspace root, run `./tools/weekly.sh` once and wait for completion. It checks both upstream releases, rebases patches in a disposable directory, tests and rebuilds Linux and Android. Report the installed and available versions, any pending updates, test and build results, and successful artifacts in `.build/weekly/latest/`. If it fails, report the first actionable error or conflict and stop; do not treat previous artifacts as new. Do not edit sources, resolve conflicts, install, commit, push, or expose signing material.

If migrating from the previous timer, run `systemctl --user disable --now kde-connect-extensions.timer` to prevent duplicate builds. Orca does not load the old systemd environment file.

The job snapshots the local **committed HEAD** (not uncommitted edits or a pull from GitHub). It checks numeric release tags on [KDE Connect Android](https://github.com/KDE/kdeconnect-android/tags) and [KDE Connect desktop](https://github.com/KDE/kdeconnect-kde/tags). The initial Android pin is 28 commits past v1.37.8; the updater keeps that SHA until a newer tag appears. Desktop skips development tags such as `.80` and `.90` and targets the installed stable version, reporting newer releases until you upgrade the system package. Unknown versions and downgrades stop the run.

In `.build/weekly/work`, the job imports each patch onto its old upstream base, runs `git rebase --onto` and regenerates the diffs if the base changed. New extension files stay separate. Both builds and tests run even without a release. This executes upstream build code as your user and signs the APK with your local key. **It does not install, push, or change your branch.** Successful runs publish the APK, both Linux modules, patches, pins and source commit in `.build/weekly/latest/`, retaining one `previous/`. If a run fails, inspect the Orca terminal and `.build/weekly/work/.build/{android,desktop}` before retrying; the next run replaces `work`. A conflict requires manually porting the affected patch to the new source and updating its pin together. Fix missing SDK or library dependencies before retrying.

### Review and adopt an update

Start with a clean checkout. Compare the saved commit with `git rev-parse HEAD`; rerun the job if it differs. For a release change, review the new pins, upstream changes and patches before copying them:

```sh
out=.build/weekly/latest
cat "$out/extension-commit" "$out/upstream.env"
git rev-parse HEAD
diff -u upstream.env "$out/upstream.env"
# Only after review, on the same clean commit:
cp "$out/upstream.env" .
cp "$out/android/"*.patch android/
cp "$out/desktop/"*.patch desktop/
git diff -- upstream.env android desktop
./build.sh
git add upstream.env android/*.patch desktop/*.patch
git commit -m 'Refresh KDE Connect upstream pins and overlays'
git push
```

Install the rebuilt modules and APK with the commands above. For a failed upgrade, restore the last working pins and patches together; desktop headers must still match the installed daemon.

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

# MikasaOS

MikasaOS is an Android application that installs and boots a ParrotOS ARM64 root filesystem inside a private chroot. It follows the architecture of NativOS: a bundled X server renders the Linux desktop directly in an Android `SurfaceView`, while Android continues to provide the kernel, drivers, and hardware stack.

## What it does

- Bundles the official ParrotOS ARM64 root filesystem in the APK and verifies its SHA-256 checksum before installation.
- Extracts and configures the root filesystem in app-private storage with a live terminal log.
- Ships XFCE preinstalled inside the bundled root filesystem; LXQt and MATE remain available through Parrot's APT repositories as fallbacks.
- Compiles a socket redirection hook so Linux applications connect to the embedded X server.
- Mounts the chroot, starts the selected desktop session, and routes touch and keyboard input into it.
- Keeps the screen in sticky immersive fullscreen mode with no Android status bar, navigation bar, or gesture overlay.
- Exposes a shared folder at `Internal storage/Android/data/com.mikasaos.app/files/shared`, visible in Linux as `/root/Shared`.

## Requirements

- ARM64 Android device (`arm64-v8a`)
- Android 9 or newer
- Working root through Magisk, KernelSU, APatch, or a standard `su` implementation
- At least 5 GB free storage

The APK bundles the ParrotOS root filesystem with XFCE already installed, so the default install needs no download and no APT run. Internet is only used if LXQt or MATE is selected. Keep the app in the foreground until the log reports a completed installation.

## Controls

- The small menu button in the upper-right corner opens keyboard, home, restart, credits, and exit actions.
- Press volume up five times within three seconds to reveal the menu while the desktop is active.
- Android Back opens the menu instead of leaving the desktop. Use **Android home** to return to the launcher.

## Building

```sh
./gradlew :app:assembleDebug
./gradlew :app:assembleRelease
```

The release build is unsigned. Configure your own signing key if you need an installable release APK.

The root filesystem is stored as `rootfs/parrot-arm64.tar.xz.part-*` because GitHub rejects single Git blobs over 100 MB. The `prepareBundledRootfs` Gradle task reassembles and verifies those parts into `app/src/main/assets/rootfs/parrot-arm64.tar.xz` before packaging, so both APKs contain the root filesystem.

Artifacts are also built by the GitHub Actions workflow in `.github/workflows/build.yml` and uploaded for each successful run.

## Troubleshooting

- If root is denied, grant `su` access to MikasaOS and press **Install ParrotOS** again.
- If the bundled rootfs checksum fails, rebuild the APK from the same `rootfs/parrot-arm64.tar.xz.part-*` files.
- If the desktop does not appear, open the menu and use **Restart desktop**. The install log keeps the exact commands and exit statuses.
- If APT reports a key or network error, check connectivity and retry the install step. The extracted root filesystem is reused on the next attempt.

## Credits & Acknowledgements

- **NativOS by orailnoor** — base architecture and inspiration for the chroot lifecycle, embedded X server, and launcher flow. <https://github.com/orailnoor/NativOS>
- **Parrot Security / ParrotOS** — the operating system environment, ARM64 root filesystem, and package repositories. <https://www.parrotsec.org>
- **Termux:X11 / Xlorie** — embedded X server, native renderer, and Android touch/keyboard input code. <https://github.com/termux/termux-x11>
- **NativOS socket hook** — maps filesystem X11 sockets to the embedded server's abstract socket. <https://github.com/orailnoor/NativOS/blob/main/android/socket_hook.c>
- **XZ for Java** — in-process XZ decompression so Android's `tar` does not need an external `xz` binary. <https://tukaani.org/xz/java.html>
- **AndroidX, Kotlin, and Kotlin Coroutines** — Android framework, lifecycle, and asynchronous installation work. <https://developer.android.com>

MikasaOS is an independent project and is not affiliated with or endorsed by Parrot Security, Termux, or the NativOS project. Each bundled component keeps its own license. NativOS is distributed under the GNU GPL v3.0; Termux:X11 and Xlorie are distributed under the GNU GPL v3.0.

# Third-party notices

MikasaOS is derived from the architecture of NativOS by orailnoor (<https://github.com/orailnoor/NativOS>), distributed under the GNU General Public License v3.0.

| Component | Use | Upstream | License |
| --- | --- | --- | --- |
| NativOS socket hook source | Redirects filesystem X11 sockets to the embedded server | <https://github.com/orailnoor/NativOS/blob/main/android/socket_hook.c> | GPL-3.0 |
| Termux:X11 Java and input code | Renderer surface and Android touch/keyboard translation | <https://github.com/termux/termux-x11> | GPL-3.0 |
| Xlorie native X server (`libXlorie.so`) | Embedded X server for the Linux desktop | <https://github.com/termux/termux-x11> | GPL-3.0 |
| XZ for Java | In-process XZ decompression of the bundled rootfs | <https://tukaani.org/xz/java.html> | 0BSD |
| AndroidX, Kotlin, Kotlin Coroutines | Android application framework and background work | <https://developer.android.com> | Apache-2.0 |

The ParrotOS root filesystem is downloaded from Parrot Security at install time and is not bundled in the APK. ParrotOS and its packages retain their own licenses. See <https://www.parrotsec.org>.

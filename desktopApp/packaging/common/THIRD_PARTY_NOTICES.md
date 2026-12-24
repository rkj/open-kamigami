# Third-party notices

Open Kamigami is MIT licensed. The Linux packages also contain the components
below, under their own licenses. Full texts are in the `licenses` directory
next to this file.

| Component | License | Text |
| --- | --- | --- |
| Kotlin standard library, kotlinx libraries, JetBrains annotations | Apache-2.0 | `Apache-2.0.txt` |
| Compose Multiplatform, AndroidX libraries, Skiko, JBR API, JSpecify | Apache-2.0 | `Apache-2.0.txt` |
| Jamepad, gdx-jnigen | Apache-2.0 | `Apache-2.0.txt` |
| SDL 2 (inside Jamepad) | Zlib | `SDL2.txt` |
| Lanterna 3.1.2 | LGPL-3.0 | `Lanterna-LGPL-3.0.txt`, `GPL-3.0.txt` |
| dbus-java | MIT | `dbus-java.txt` |
| SLF4J | MIT | `slf4j.txt` |
| Java runtime (OpenJDK) | GPL-2.0 with Classpath Exception | `lib/runtime/legal` in the application directory |

Skiko's native library contains Skia (`Skia.txt`) and these libraries:

| Component | Text |
| --- | --- |
| Adobe DNG SDK | `dng_sdk.txt` |
| Expat | `expat.txt` |
| FreeType | `freetype.txt` |
| HarfBuzz | `harfbuzz.txt` |
| ICU | `icu.txt` |
| libjpeg-turbo | `libjpeg-turbo.txt`, `libjpeg-ijg.txt` |
| libpng | `libpng.txt` |
| libwebp | `libwebp.txt` |
| piex, Wuffs | `Apache-2.0.txt` |
| zlib | `zlib.txt` |

Portions of this software are copyright The FreeType Project
(https://freetype.org). All rights reserved.

This software is based in part on the work of the Independent JPEG Group.

This product includes DNG technology under license by Adobe Systems Incorporated.

## Lanterna

Lanterna is used unmodified, as the separate file `lib/app/lanterna-*.jar`. You
may replace that file with a compatible modified version. Its source is at
https://github.com/mabe02/lanterna and on Maven Central as
`com.googlecode.lanterna:lanterna:3.1.2` with the `sources` classifier.

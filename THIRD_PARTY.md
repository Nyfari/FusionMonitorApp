# Third-party components (preliminary inventory)

This inventory covers directly declared dependencies, not all transitive
dependencies or all notices embedded in a distributed APK. Verify the exact
resolved versions and their upstream license/NOTICE files before distribution.
The project LICENSE remains unchanged.

| Component | Declared version | Upstream license (verify exact version) |
| --- | --- | --- |
| AndroidX Activity KTX | 1.8.2 | Apache-2.0 |
| AndroidX AppCompat | 1.6.1 | Apache-2.0 |
| AndroidX ConstraintLayout | 2.1.4 | Apache-2.0 |
| AndroidX Core KTX | 1.12.0 | Apache-2.0 |
| AndroidX RecyclerView | 1.3.2 | Apache-2.0 |
| AndroidX Multidex | 2.0.1 | Apache-2.0 |
| Material Components for Android | 1.10.0 | Apache-2.0 |
| OkHttp | 3.12.13 | Apache-2.0 |
| JmDNS | 3.5.7 | Apache-2.0 |
| ZXing Core | 3.3.3 | Apache-2.0 |

The Kotlin runtime and other resolved transitive components must also be
inventoried. JUnit, Espresso and the JVM org.json test dependency are declared
for tests; verify that none is inadvertently shipped in release APKs.

Upstream references: https://github.com/androidx/androidx,
https://github.com/material-components/material-components-android,
https://github.com/square/okhttp, https://github.com/jmdns/jmdns,
https://github.com/zxing/zxing.

Run `bash ./gradlew :app:dependencies --configuration releaseRuntimeClasspath`
to enumerate the resolved release dependency graph. Preserve applicable
copyright, license and NOTICE text in the distribution and ensure corresponding
source availability where required. Apache-2.0 components can generally be used
with GPLv3; that does not remove their notice obligations.

## Bundled fonts

Manrope and Oxanium font files are included in app/src/main/assets/fonts.
Verify the exact font revisions and retain their applicable SIL Open Font
License notices before distributing APKs. Do not assume the app's GPL license
replaces those terms.

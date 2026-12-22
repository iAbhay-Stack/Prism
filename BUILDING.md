# Source and build notes

The application and Gradle inputs correspond to Prism 1.1.0 (22). The release build uses JDK 21, Android SDK platform 35, Android Gradle plugin 8.9.2, Kotlin 2.1.20 and Gradle 8.11.1. Android 10 is the minimum. The debug variant has a separate test version and normally uses a different signing key.

## Before building

The pinned build tools have published advisories. Review [Gradle security advisories](https://github.com/gradle/gradle/security/advisories) and the [Kotlin build-cache advisory](https://github.com/advisories/GHSA-r937-wjx7-w2jp). Use a trusted isolated environment, no production credentials, clean private caches and a reviewed compatible patched toolchain before building. Any official signed installer will be distributed separately. A toolchain change can change the build output.

The Gradle project uses Google Maven, Maven Central and the Gradle Plugin Portal. Dependencies download during development. Review and accept applicable SDK terms yourself. Relevant tasks include `:app:testDebugUnitTest`, `:app:lintDebug`, `:app:lintRelease` and `:app:assembleRelease`. The release configuration produces an unsigned input. The maintainer's signing credentials are never part of this repository. Do not install a development build over a production installation.

See the [license index](distribution/NOTICES.md), [Gradle distribution license](distribution/GRADLE-DISTRIBUTION-LICENSE.txt) and [Gradle notices](distribution/GRADLE-DISTRIBUTION-NOTICE.txt). The release packages THIRD_PARTY_NOTICES.md, the MIT grant, applicable third-party license texts and editable suffix data under assets/. To refresh the [runtime inventory](docs/release.cdx.json) run ./gradlew -I scripts/sbom.gradle :app:releaseSbom and reconcile it with the [component list](distribution/COMPONENTS.md) and notices before distribution.

## Development workflow

The historical pins are preserved for source review. Review the wrapper, plugins and repositories before executing code. Use a separate working copy for compatible security updates and document those changes when reporting results. This checkout makes no claim of a reproducible production binary.

1. Prepare an isolated development environment with JDK 21 and Android SDK platform 35. Set ANDROID_HOME to the local SDK or configure sdk.dir in an untracked local.properties file. Install the SDK build tools needed by the selected Android Gradle plugin. Dependencies require network access on first resolution.
2. Once you have reviewed and secured the toolchain, run the relevant tasks from the repository root. On Windows PowerShell use the following commands.

    ~~~powershell
    .\gradlew.bat :app:testDebugUnitTest :app:lintDebug :app:lintRelease
    .\gradlew.bat :app:assembleDebug
    ~~~

    On Linux or macOS use ./gradlew with the same tasks. The debug APK normally appears in app/build/outputs/apk/debug/. Use an isolated emulator or a spare phone without a production installation.
3. Run device checks only with disposable data and granted permissions. Record Android version, storage provider and actual observations. Two Windows host cases involving FileProvider path separators and symbolic links need a compatible test environment.
4. For an unsigned release build the task is :app:assembleRelease. Its usual output is app/build/outputs/apk/release/app-release-unsigned.apk. A local build cannot replace a production installation without the matching signing identity.

## Candidate verification

For a machine with the pinned dependencies, run the two host suites separately. The Compose category navigation test has occasionally timed out under load. Use one worker per suite, and keep the APK and lint tasks separate from the host runs. For Linux checkouts without an executable wrapper bit use Bash. On Windows use gradlew.bat.

```bash
bash gradlew --no-build-cache --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process :app:testDebugUnitTest
bash gradlew --no-build-cache --max-workers=1 -Pkotlin.compiler.execution.strategy=in-process :app:testReleaseUnitTest
bash gradlew --no-build-cache --continue :app:assembleRelease :app:lintDebug :app:lintRelease :app:assembleDebugAndroidTest
```

The Android test APK only compiles the device checks. Read the [candidate limitations](docs/KNOWN_LIMITATIONS.md) and [device checklist](docs/DEVICE_TEST_CHECKLIST.md). Keep signing credentials offline. The release APK intended for local signing is app/build/outputs/apk/release/app-release-unsigned.apk.

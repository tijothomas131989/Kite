---
name: ci-build-loop
description: How to build, check and hand over the Kite Android app when there is no Android SDK, emulator or device in the sandbox. Use for every code change.
---

# Build loop without a local Android setup

The sandbox cannot run Android. GitHub Actions builds the APK. Work in small steps so a failure is easy to find.

## Loop

1. Make one small change on a branch (`r0/<topic>`).
2. Commit and push. The workflow in `.github/workflows/android-build.yml` runs unit tests, lint, builds the debug APK and checks the manifest has no INTERNET permission.
3. Read the result:
   - If `gh` or a GitHub tool is available, read the run and its failed log (`gh run list`, `gh run view --log-failed`).
   - If not, ask the owner to paste the failing step's text from the Actions page. Ask for that step only.
4. Fix, push, repeat until green.
5. Open a PR with: what changed, and what to look at on the tablet.

## Rules

- Never push to `main` directly except the first skeleton, if the owner agrees.
- Do not try to install the Android SDK in the sandbox. It is slow and often blocked.
- You may run plain JVM unit tests locally only if Gradle and a JDK already work. Do not spend time fixing the sandbox.
- Keep pure logic in plain Kotlin classes with no Android imports, so it can be tested in CI without a device.
- Commit the Gradle wrapper (`gradlew`, `gradle/wrapper/*`) once CI has generated it.
- Tag `vX.Y.Z` to publish the APK under GitHub Releases for the tablet.

## Handing over an APK to the owner

Say, in three lines: where to download (Actions artifact or Releases), what to install it on, and the two or three things to try first.

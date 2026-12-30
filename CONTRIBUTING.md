# Contributing to EhViewer

This guide is for [ZhanZiyuan/EhViewer](https://github.com/ZhanZiyuan/EhViewer). Follow the [code of conduct](CODE_OF_CONDUCT.md). If a bug could expose data or compromise a device, [report it privately](SECURITY.md).

## Choose where to start

- **Bugs** — Search [issues](https://github.com/ZhanZiyuan/EhViewer/issues) and [pull requests](https://github.com/ZhanZiyuan/EhViewer/pulls) first. Check the latest [CI build](https://github.com/ZhanZiyuan/EhViewer/actions/workflows/ci.yml) when safe. Use the [bug report form](https://github.com/ZhanZiyuan/EhViewer/issues/new?template=bug-report.yml) for one problem at a time. Blank issues are disabled. Some checklist links still point upstream, so use the tracker and CI linked here for this fork.
- **Features and design** — Start a [discussion](https://github.com/ZhanZiyuan/EhViewer/discussions) with the user problem, an example and any constraints. For an icon or layout change, describe the action, placement and accessibility needs before preparing assets.
- **Documentation** — Start with the [docs index](docs/README.md) or [简体中文](docs/README/zh-cn.md). Check links and commands from the directory the reader will use.
- **Translations** — Compare the locale with the base strings in [moko-resources](core/i18n/src/commonMain/moko-resources). Preserve keys, formatting arguments and plural forms. Check the result in the app for clipping and fallback text.

### Make a bug reproducible

List the starting state, numbered steps, frequency, expected result and actual result. Include the site name, app version and code, CI commit if applicable, Android version or ROM, device model and SoC. Mention whether a clean install behaves differently if you tested it. Keep existing data safe.

Use a short, redacted log excerpt. If the required log field cannot be filled safely, explain why there. Remove credentials, cookies, tokens, account identifiers, browsing history, gallery URLs, private paths and sensitive media. Use neutral test images for screenshots.

## Build a debug APK

Fork the repository and make a topic branch from the intended base. Recent changes normally target `develop`, with maintainers integrating `develop` into `main`. Check the linked issue or discussion for a different target. Push to your own fork and open a pull request here.

Use a clone with an `origin` remote and full Git history. Gradle reads commit metadata and tests restore fixtures from history. Follow [development and testing](docs/technical/development.md) for the Android SDK, NDK, CMake and host packages. Match the JDK in [.java-version](.java-version) and the Rust channel and targets in [rust-toolchain.toml](rust-toolchain.toml). Gradle runs on JDK 25 and Android bytecode targets Java 17.

From the repository root, run

```sh
java -version
./gradlew --version
rustup show active-toolchain
./gradlew :app:assembleDebug
```

The APKs are in `app/build/outputs/apk/debug/`. The debug app uses the `.debug` suffix and requires no production signing material.

## Select checks for your change

Read the [architecture guide](docs/technical/architecture.md) to identify the affected modules. Add a regression test where practical.

**Kotlin and Gradle** — Choose the relevant checks from the repository root. Include the convention check for build logic changes.

```sh
./gradlew spotlessCheck :app:testDebugUnitTest
./gradlew :core:common:testAndroidHostTest :core:data:testAndroidHostTest \
  :core:i18n:testAndroidHostTest :core:ui:testAndroidHostTest
./gradlew :build-logic:convention:check
```

**UI and device behavior** — Exercise the affected flow in both compact and tablet windows. Record the Android version, window sizes and any rotation, navigation or state restoration you tested. Include sanitized before and after screenshots when helpful. For instrumentation and APK checks, follow the [verification guide](tools/verification/README.md).

```sh
./gradlew -p tools/verification check installDist
./gradlew :app:assembleDebug :app:assembleDebugAndroidTest
```

**Rust and JNI** — Check core behavior and the JVM boundary. Follow the [native guide](native/rust/README.md) for host libraries and Android target Clippy checks. For buffer ownership or archive changes, also exercise the Android caller.

```sh
cd native/rust
cargo fmt --all -- --check
cargo test --locked -p ehviewer_core
cargo test --locked --features jvm --lib
```

Two ignored parser tests contact the public gallery service. Run `cargo test --locked -p ehviewer_core -- --include-ignored` only if you intend to make those requests.

## Prepare the pull request

- Write a concise English summary. Link the issue or discussion, explain the behavior change and list the commands, results, devices and remaining gaps. Check [CI](https://github.com/ZhanZiyuan/EhViewer/actions/workflows/ci.yml) and respond to review in the same pull request.
- Review the complete diff yourself, including AI-assisted changes. Verify API behavior, tests, provenance and licensing. Be ready to explain the implementation. Keep private data out of prompts and examples.
- Edit source inputs and review any intentionally tracked outputs, such as [Room schemas](core/data/schemas) accompanying a migration. Leave APKs, generated classes, local fixtures, reports, keys and signing files out of the commit.
- Contribute only work you may distribute under [GPL-3.0-or-later](LICENSE). Preserve copyright notices and identify the source, license and required attribution of third-party code and assets. See the [README](README.md) and [NOTICE](NOTICE).

# Hurge Development Guidelines

This document applies to this repository and all of its subdirectories. Current user instructions and any more deeply nested `AGENTS.md` take precedence.

## Product and Repository

- Application ID: `app.hurge.io`. Debug builds append `.debug` and take the DEV-badged launcher icon from `app/src/debug/res`, so a debug build installs next to a release build. Both builds share `/data/adb/hurge` and the boot script, so either can stop or overwrite the other's ROOT session.
- Hurge is ROOT-only. There is no VPN Service path and no `:service` process; everything runs in the app process.
- `app/`: Android application, Compose UI, data layer, ROOT orchestration (`engine/proxy`), the atpd adapter (`engine/atpd`), and the honk adapter (`engine/honk`).
- `radar-ui/`: standalone Gradle module for the world radar map (`midori.radar.ui`).
- `third_party/atpd` and `third_party/honk`: pinned sources of the native binaries. CI builds `libatpd.so` and `libhonk_core.so` from them into `app/src/main/jniLibs/arm64-v8a`; Gradle does not build them. `arm64-v8a` is the only ABI.
- `buildSrc/`: versions, package name, SDK levels, dependency versions, and build conventions.

Do not edit `.gradle/`, `build/`, module-level `build/` directories, or other generated output. Do not commit build artifacts, including the native libraries under `jniLibs`.

## Runtime Invariants

- `AndroidProxyEngine` serializes every lifecycle operation (start, stop, restart, apply, status, boot-script sync) behind one mutex. Quick Settings, broadcast control, boot sync, and the UI all go through it.
- Configuration is compiled in the app: `AtpConfigCompiler` produces `atp.conf`, `HonkDaeCompiler` produces `config.dae`. `AtpdPublisher` publishes binaries and configs atomically under `/data/adb/hurge` through libsu.
- The engine tracks what the running `atpd` was started with, separately from what is on disk. A change to `atp.conf`, the Native API port or secret, or a binary restarts `atpd`; a `config.dae`-only change is validated and hot-reloaded through the Native API. Boot-script sync must not overwrite the configs of a running instance.
- The honk Native API client always targets the port and secret of the running core, never unapplied settings. The engine owns the client configuration; the SSE streams follow it and reconnect on their own; `SingBoxRuntimeLifecycleCoordinator` only decides when streams run.
- Rule/Global/Direct changes go through the honk Native API (`HonkRuntimeRepository.setMode`) and must not restart the core. While the proxy is stopped, a mode change only persists the selection.
- A start whose Native API never becomes ready stops `atpd` again before reporting failure.
- Root shell scripts quote every interpolated value with `shellQuote` and run with `logFailure = false`. Logs, state, errors, and `toString` output must not expose configuration content, the Native API secret, or subscription credentials; use `AtpdSecretRedactor`.
- `.dae` string literals go through `HonkDaeQuoting`. honk never decodes escapes, so only values without one of the two quote characters, and not ending in a backslash, round-trip exactly.

## Implementation and Change Discipline

- Read the existing implementation and tests first, then make the smallest change that satisfies the requirement. Do not rewrite unrelated code opportunistically.
- Follow the existing Kotlin, Compose, and Gradle Kotlin DSL styles. Keep names explicit, functions focused, and dependency direction clear.
- Some identifiers still carry sing-box-era names (`SingBox*`, `singBoxMode`, the `files/sing-box` directory, `asteriskbox_*` storage names). Storage names stay for data compatibility; rename code identifiers only as a dedicated change.
- Check `git status --short` before and after work. Preserve existing user changes and submodule state; do not use destructive reset or checkout operations.
- Do not commit, push, or open a PR unless the user explicitly asks.

## Build and Static Checks

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

- `assembleDebug` needs `libatpd.so` and `libhonk_core.so` in `app/src/main/jniLibs/arm64-v8a`; CI provides them. Unit tests and lint do not.
- Keep lint clean. Do not hide new findings with a baseline, broad suppressions, or disabled rules. Remove strings and resources that lose their last reference.
- Documentation-only changes require at least `git diff --check`; do not trigger a full Android build without a technical reason.
- CI pins third-party actions by commit SHA. Keep it that way when adding or bumping actions.
- Use debug builds for routine device verification. Use the existing release workflow for standard release signing. Local release signing requires an explicit user request. Keep keystore paths, passwords, and aliases in external configuration and out of repository files, scripts, logs, and documentation.

## Test Requirements

Scale verification to the affected behavior. Prefer host tests where they can verify the behavior (`AndroidProxyEngineTest` drives the engine against a fake root shell and a fake Native API). Use device checks where the result depends on the Android or ROOT runtime.

- Lifecycle changes: cover start, status, graceful stop, duplicate start, failed start, apply with and without an `atp.conf` change, and a subsequent start.
- Native API changes: cover authentication failures, stream reconnection after a core restart, and cancellation.
- Config compiler changes: cover the emitted text and the quoting or validation of user-controlled values.

Select the authorized device or emulator by serial for adb commands. For ROOT tests that require a root `adbd`, use a target that supports `adb root`:

```bash
adb -s '<serial>' root
adb -s '<serial>' wait-for-device
adb -s '<serial>' shell id -u
```

Once `id -u` returns `0`, run ROOT test commands directly through `adb -s '<serial>' shell`. Stop services or clean device state only within the user's authorization. Touch only resources clearly owned by the current test. At the end, record the APK, device, scenarios, and results, and restore the normal service state when practical.

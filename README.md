English | [简体中文](README_zh_CN.md)

# Hurge

ROOT-only Android proxy client. The app compiles its settings into an [atpd](https://github.com/atpd-project/atpd) supervisor configuration (`atp.conf`) and a [honk](https://github.com/atpd-project/honk) core configuration (`config.dae`), publishes them with libsu, and drives the running core through honk's loopback Native API.

## How It Runs

- `atpd` supervises `honk-core`, applies bypass routes and TCP congestion settings, and can switch modes automatically while a system Google VPN is connected.
- `honk-core` captures traffic with eBPF; availability depends on eBPF support in the device kernel.
- Runtime files live under `/data/adb/hurge`. **Start on boot** installs `/data/adb/service.d/hurge_start.sh`.
- Rule/Global/Direct changes and configuration hot reloads go through the honk Native API. Changes to `atp.conf`, the API port or secret, or the native binaries restart `atpd`.

## Resource Files

- Resource files are stored in the app-private `files/sing-box` directory (the name is kept for data compatibility).
- Custom resources can be added or replaced locally and updated from configured URLs.

## Broadcast Control

Enable **Broadcast Control** in settings, then send an explicit broadcast to the receiver below. Actions use the `app.hurge.io.action.` prefix.

| Operation | Action suffix |
| --- | --- |
| Start proxy | `PROXY_START` |
| Stop proxy | `PROXY_STOP` |
| Toggle proxy | `PROXY_TOGGLE` |
| Update all URL subscriptions | `SUBSCRIPTION_UPDATE` |
| Cancel broadcast subscription update | `SUBSCRIPTION_UPDATE_CANCEL` |
| Update all resources | `RESOURCE_UPDATE` |
| Cancel resource updates | `RESOURCE_UPDATE_CANCEL` |

```sh
adb shell am broadcast -n app.hurge.io/features.automation.BroadcastControlReceiver -a app.hurge.io.action.SUBSCRIPTION_UPDATE
```

Subscription updates skip local entries; cancellation preserves completed results and scheduled update settings. Resources use the current Resource Management configuration; resource cancellation also clears its shared queue. Repeated update commands of the same kind are merged while running.

Updates run in the background without starting the proxy. Broadcast delivery does not mean the update has finished; check the `BroadcastControl` app logs for results.

## Development

Initialize the radar UI submodule before building (`third_party/atpd` and `third_party/honk` are only needed to build the native binaries):

```bash
git submodule update --init radar-ui
```

The app packages `libatpd.so` and `libhonk_core.so` from `app/src/main/jniLibs/arm64-v8a`. CI builds both from the pinned `third_party` submodules; for a local build, build them the same way (see `.github/workflows/ci.yml`) or copy them from a CI artifact. The only supported ABI is `arm64-v8a`.

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Debug builds carry the application id `app.hurge.io.debug` and a DEV-badged launcher icon (`app/src/debug/res`), so a debug build installs alongside a release build.

The Android NDK version is pinned by `ProjectConfig.NDK_VERSION` in [`buildSrc/src/main/kotlin/BuildConfig.kt`](buildSrc/src/main/kotlin/BuildConfig.kt).

## License

[GPL-3.0](LICENSE)

## Credits

- [@atpd-project/atpd](https://github.com/atpd-project/atpd)
- [@atpd-project/honk](https://github.com/atpd-project/honk)
- [@topjohnwu/libsu](https://github.com/topjohnwu/libsu)
- [@android/material3](https://developer.android.com/develop/ui/compose/designsystems/material3)
- [@mayaxcn/china-ip-list](https://github.com/mayaxcn/china-ip-list)
- [@xchacha20-poly1305/husi](https://github.com/xchacha20-poly1305/husi)

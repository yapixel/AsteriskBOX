[English](README.md) | 简体中文

# Hurge

仅支持 ROOT 的 Android 代理客户端。应用把设置编译为 [atpd](https://github.com/atpd-project/atpd) 监管配置（`atp.conf`）和 [honk](https://github.com/atpd-project/honk) 核心配置（`config.dae`），通过 libsu 发布，并经由 honk 的回环 Native API 控制运行中的核心。

## 运行方式

- `atpd` 监管 `honk-core`，应用绕过路由与 TCP 拥塞控制设置，并可在系统 Google VPN 连接期间自动切换模式。
- `honk-core` 使用 eBPF 捕获流量，可用性取决于设备内核的 eBPF 支持。
- 运行文件位于 `/data/adb/hurge`。**开机启动**会安装 `/data/adb/service.d/hurge_start.sh`。
- 规则/全局/直连切换与配置热重载通过 honk Native API 完成。`atp.conf`、API 端口或密钥、原生二进制变化时会重启 `atpd`。

## 资源文件

- 资源文件保存在应用私有的 `files/sing-box` 目录（为数据兼容保留该名称）。
- 自定义资源可在本地添加或替换，并可从配置的 URL 更新。

## 广播控制

在设置中启用**广播控制**后，向下方接收器发送显式广播。Action 使用 `app.hurge.io.action.` 前缀。

| 操作 | Action 后缀 |
| --- | --- |
| 启动代理 | `PROXY_START` |
| 停止代理 | `PROXY_STOP` |
| 切换代理 | `PROXY_TOGGLE` |
| 更新全部 URL 订阅 | `SUBSCRIPTION_UPDATE` |
| 取消广播订阅更新 | `SUBSCRIPTION_UPDATE_CANCEL` |
| 更新全部资源 | `RESOURCE_UPDATE` |
| 取消资源更新 | `RESOURCE_UPDATE_CANCEL` |

```sh
adb shell am broadcast -n app.hurge.io/features.automation.BroadcastControlReceiver -a app.hurge.io.action.SUBSCRIPTION_UPDATE
```

订阅更新会跳过本地条目；取消会保留已完成的结果和定时更新设置。资源更新使用当前资源管理配置；取消资源更新也会清空其共享队列。同类更新命令在运行期间会合并。

更新在后台运行，不会启动代理。广播送达不代表更新已完成，请在 `BroadcastControl` 应用日志中查看结果。

## 开发

构建前初始化雷达 UI 子模块（`third_party/atpd` 与 `third_party/honk` 仅在构建原生二进制时需要）：

```bash
git submodule update --init radar-ui
```

应用从 `app/src/main/jniLibs/arm64-v8a` 打包 `libatpd.so` 与 `libhonk_core.so`。CI 从固定版本的 `third_party` 子模块构建二者；本地构建时请按相同方式构建（见 `.github/workflows/ci.yml`）或从 CI 产物复制。仅支持 `arm64-v8a`。

```bash
./gradlew :app:testDebugUnitTest :app:lintDebug :app:assembleDebug
```

Debug 构建的应用 ID 为 `app.hurge.io.debug`，并使用带 DEV 标记的启动图标（`app/src/debug/res`），因此可与 Release 构建同时安装。

Android NDK 版本由 [`buildSrc/src/main/kotlin/BuildConfig.kt`](buildSrc/src/main/kotlin/BuildConfig.kt) 中的 `ProjectConfig.NDK_VERSION` 固定。

## 许可证

[GPL-3.0](LICENSE)

## 致谢

- [@atpd-project/atpd](https://github.com/atpd-project/atpd)
- [@atpd-project/honk](https://github.com/atpd-project/honk)
- [@topjohnwu/libsu](https://github.com/topjohnwu/libsu)
- [@android/material3](https://developer.android.com/develop/ui/compose/designsystems/material3)
- [@mayaxcn/china-ip-list](https://github.com/mayaxcn/china-ip-list)
- [@xchacha20-poly1305/husi](https://github.com/xchacha20-poly1305/husi)

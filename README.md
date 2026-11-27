# Apple Music · 荣耀锁屏歌词

让 Apple Music 的同步歌词显示在荣耀原生音乐锁屏中，并随播放进度滚动。

这是一个 LSPosed 模块，作用域仅为 **Apple Music**（`com.apple.android.music`）。

## 安装

1. 从 [Releases](https://github.com/shidaifufen/apple-music-honor-lockscreen-lyrics/releases) 下载 `apple-honor-lyrics-v0.1.3.apk`。
2. 安装后，在 LSPosed 中启用 **Apple Music·荣耀锁屏歌词**，仅勾选 Apple Music。
3. 彻底退出并重新启动 Apple Music。
4. 播放一首在 Apple Music 内有逐行同步歌词的歌曲，进入荣耀音乐锁屏，点击歌词按钮。

在本次测试环境中，安装及更新模块只需要重新启动 Apple Music，无需重启手机。

## 已验证环境

| 项目 | 版本或状态 |
| --- | --- |
| 手机 | 荣耀 Magic8 Pro Air（LDY-AN00） |
| Android | 17 / API 37 |
| Root / Hook | KernelSU + LSPosed |
| Apple Music | 7.0.3 |
| 模块 | 0.1.3 / versionCode 4 |
| 实测结果 | 用户已确认荣耀原生音乐锁屏能显示滚动歌词 |

其他系统与 Apple Music 版本尚未验证。Android 最低安装版本为 API 26，不代表所有 API 26 以上设备都支持荣耀音乐锁屏。

## 工作原理

模块在 Apple Music 进程中拦截 `MediaSession.setMetadata`，读取当前歌曲的 `MEDIA_ID`，调用 Apple Music 自己的歌词仓库，获取当前账号可用的 TTML 歌词。

将 TTML 逐行时间轴转换为 LRC，再向媒体信息加入荣耀原生歌词字段：

```text
android.honor.media.metadata.LYRICS_WHOLE
```

字段内容采用荣耀支持的 JSON 格式：

```json
{"type":2,"lyric":"[00:39.737]歌词内容\n"}
```

荣耀 SystemUI 负责原生显示和进度同步。模块不修改系统 APK，也不需要将 SystemUI 加入作用域。

成功获取的歌词缓存在 Apple Music 私有目录 `files/honor-lockscreen-lyrics`，最多保留 256 首。内存缓存最多约 64 首。

## 限制

- 歌曲必须有时间轴。《尘埃》／皇后皮箱（ID `1575846627`）已成功获取并发布 12 行同步歌词。
- 《每一次喊你》／无印良品（ID `1330932404`）的该版本返回 `itunes:timing="None"`，只有静态文字，无法生成同步滚动歌词。模块不会编造时间轴。
- 未缓存的歌曲需要联网请求。缓存写入已验证，跨进程缓存命中和完全离线场景尚未实测。
- 尚未直接读取 Apple Music 下载的离线歌词文件。
- 依赖 Apple Music 内部类和方法，Apple Music 升级后可能需要重新适配。
- 只接入逐行同步，不保留 Apple Music 的逐字动画效果。

## 停用

在 LSPosed 关闭模块，然后重新启动 Apple Music。

## 从源码构建

使用 Python 3.9+、Java 8+ 及 Android Build Tools 35。本项目沿用已验证的 ECJ + D8 构建方式，不包含第三方编译工具二进制。

准备以下文件（默认放在 `tools/`，也可通过 `--tools-dir` 指定）：

| 文件 | 来源 |
| --- | --- |
| `android.jar` | [Android 编译桩 4.1.1.4](https://repo.maven.apache.org/maven2/com/google/android/android/4.1.1.4/android-4.1.1.4.jar) |
| `xposed-api.jar` | [Xposed API 82](https://api.xposed.info/repo/de/robv/android/xposed/api/82/api-82.jar) |
| `ecj.jar` | [Eclipse ECJ 3.26.0](https://repo.maven.apache.org/maven2/org/eclipse/jdt/ecj/3.26.0/ecj-3.26.0.jar) |
| `r8-old.jar` | [D8 / R8 3.3.75](https://storage.googleapis.com/r8-releases/raw/3.3.75/r8.jar) |
| `android-15/` | Android SDK Build Tools 35，目录内需有 `aapt2`、`zipalign`、`lib/apksigner.jar`；也可通过 `--build-tools-dir` 指定真实 SDK 目录 |

```sh
python build.py --java /path/to/java --test
```

默认生成 `dist/apple-honor-lyrics-unsigned.apk`。可选签名参数：

```sh
python build.py --java /path/to/java --test --keystore /private/path/signing.p12 --alias applelyrics
```

签名时从环境变量 `SIGNING_STORE_PASSWORD` 和 `SIGNING_KEY_PASSWORD` 读取密码。私钥、密码和第三方 APK 不在仓库内。自行使用其他证书签名的 APK 无法直接覆盖本仓库 Release 安装包。

`bridge-src/` 中的 `gi.c`、`kotlin.coroutines.Continuation` 仅为编译桩；构建时只将 `LyricsContinuation` 放入独立 DEX，再以 Apple Music 的 ClassLoader 为父加载器加载，避免把桩类带入运行环境。

## 源码结构

- `module/src/`：媒体信息 Hook、歌词请求、TTML 转换及缓存。
- `module/bridge-src/`：协程回调桥接与编译桩。
- `module/assets/xposed_init`：LSPosed 入口。
- `tests/ParserCheck.java`：歌词解析检查。
- `build.py`：可配置路径的构建、检查及可选签名脚本。

本项目与 Apple、荣耀无隶属关系。


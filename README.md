# 荣耀锁屏歌词 · Apple Music / 酷狗概念版

让 Apple Music、酷狗概念版的同步歌词显示在荣耀原生音乐锁屏中，并随播放进度滚动。

这是一个 LSPosed 模块，支持 **Apple Music**（`com.apple.android.music`）和 **酷狗概念版**（`com.kugou.android.lite`）。仓库名和安装包包名沿用首次发布版本，方便覆盖更新。

## 安装

1. 从 [Releases](https://github.com/shidaifufen/apple-music-honor-lockscreen-lyrics/releases) 下载 `apple-honor-lyrics-v0.2.5.apk`。
2. 安装后，在 LSPosed 中启用 **荣耀锁屏歌词·Apple Music / 酷狗概念版**，勾选需要支持的音乐应用。
3. 在系统应用设置中强行停止对应音乐应用，再重新打开，确保主进程和播放服务都加载新版模块。
4. 播放一首在应用内有逐行同步歌词的歌曲，进入荣耀音乐锁屏，点击歌词按钮。

在本次测试环境中，安装及更新模块只需要重新启动对应应用，无需重启手机。如果升级后仍出现旧表现，请先确认播放服务也已随应用停止并重新启动。

## 已验证环境

| 项目 | 版本或状态 |
| --- | --- |
| 手机 | 荣耀 Magic8 Pro Air（LDY-AN00） |
| Android | 17 / API 37 |
| Root / Hook | KernelSU + LSPosed |
| Apple Music | 7.0.3 |
| 酷狗概念版 | 5.3.21 / versionCode 11621 |
| 模块 | 0.2.5 / versionCode 10 |
| 实测结果 | Apple Music 滚动歌词已确认；酷狗概念版滚动歌词与封面已由用户确认 |

其他系统与音乐应用版本尚未验证。Android 最低安装版本为 API 26，不代表所有 API 26 以上设备都支持荣耀音乐锁屏。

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

荣耀锁屏在换歌后收到新歌词时可能清空内部播放状态。0.2.4 起，在 Apple Music 的歌词媒体信息发布后延迟 200 毫秒，重新发送当前 MediaSession 的原始播放状态，让锁屏恢复滚动；0.2.5 同样为酷狗概念版补发。保留原始进度、时间戳、速度和控制按钮，延迟任务检查目标会话的歌曲 ID 与更新代次。

成功获取的歌词缓存在 Apple Music 私有目录 `files/honor-lockscreen-lyrics`，最多保留 256 首。内存缓存最多约 64 首。

酷狗概念版复用应用已有的完整歌词更新流程和歌曲身份检查，从 `LyricData` 的行时间轴及文字生成毫秒精度的 LRC，转换其媒体歌词字段为上述荣耀格式。模块同时启用酷狗在部分设备上关闭的 `ALBUM_ART` 输出，并按媒体 ID、标题和歌手保留同一首歌的封面，避免后续仅更新歌词时丢图；缺图时仅使用当前歌曲 ID 匹配的应用封面缓存。

0.2.5 修正复制媒体信息时继承的 1 像素图片尺寸上限，避免封面被缩成纯色块；从酷狗本地专辑图片异步补图，校验当前歌曲及专辑 ID，并将图片限制在 640 像素以内。切歌后丢弃旧补图任务。同一首歌的后续空歌词更新会继续携带已获取的同步歌词。补图只在切歌后有限重试，不额外请求封面网络接口。

## 限制

- 歌曲必须有时间轴。《尘埃》／皇后皮箱（ID `1575846627`）已成功获取并发布 12 行同步歌词。
- 《每一次喊你》／无印良品（ID `1330932404`）的该版本返回 `itunes:timing="None"`，只有静态文字，无法生成同步滚动歌词。模块不会编造时间轴。
- 未缓存的歌曲需要联网请求。缓存写入已验证，跨进程缓存命中和完全离线场景尚未实测。
- 尚未直接读取 Apple Music 下载的离线歌词文件。
- 依赖 Apple Music 内部类和方法，Apple Music 升级后可能需要重新适配。
- 酷狗概念版同样依赖内部类和方法，当前只验证 5.3.21；歌曲需要在酷狗中有同步歌词。封面来自应用自身，不额外搜索或下载封面。
- 只接入逐行同步，不保留 Apple Music 的逐字动画效果。

## 停用

在 LSPosed 关闭模块，然后强行停止并重新启动对应音乐应用。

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

- `module/src/`：Apple Music 歌词请求、TTML 转换及缓存；酷狗概念版歌词桥接与封面保留。
- `module/bridge-src/`：协程回调桥接与编译桩。
- `module/assets/xposed_init`：LSPosed 入口。
- `tests/ParserCheck.java`：歌词解析检查。
- `build.py`：可配置路径的构建、检查及可选签名脚本。

本项目与 Apple、酷狗、荣耀无隶属关系。


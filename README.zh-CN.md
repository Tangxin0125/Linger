# Linger

[English](README.md)

**把自建音乐库戴在手腕上。**

Linger 是一款为 Wear OS 圆形屏幕设计的独立 [Navidrome](https://www.navidrome.org/) 客户端。你可以直接在手表上浏览自建音乐库、在线播放，也可以提前下载歌曲，没网时也能继续聆听。不需要配套手机应用。

![Linger 的 Wear OS 首页、全屏播放器和播放队列](docs/linger-demo-zh-CN.png)

## 功能亮点

- **为圆形屏幕设计的播放器。** 从首页展开专辑封面进入全屏播放器，沿进度环拖动即可调整播放位置。
- **在手表上浏览和搜索。** 自由浏览您的音乐库；也可以搜索歌曲、专辑和艺人。
- **在线播放，离线也能听。** 可以手动缓存单曲或播放列表，也能开启边听边缓存，或把单曲下载到 `Music/Linger`。在线播放、缓存和下载的音质可分别设置。
- **浏览您的音乐库** 支持浏览艺人、专辑、流派等
- **按自己的习惯布置首页。** 可选七种配色，自由显示、隐藏和排列首页分区，界面支持多种语言。
- **主地址/备用地址自动切换** 可以为同一台 Navidrome 服务器设置两条访问路径。主地址不可达时可使用备用地址。

## 实机截图

<p align="center">
  <img src="docs/screenshots/album.png" alt="专辑详情，包含播放、随机播放和曲目列表" width="280">
</p>

<p align="center">
  <img src="docs/screenshots/search.png" alt="音乐库搜索，可切换歌曲、专辑和艺人分类" width="280">
</p>

<p align="center">
  <img src="docs/screenshots/settings.png" alt="设置页面，可对Linger进行多项设置，包括服务器、外观色调、音质、缓存、首页分区、语言" width="280">
</p>

## 快速开始

1. 在运行 **Wear OS 6 或更高版本（Android API 36+）** 的手表上安装 Linger。
2. 打开 Linger，输入 Navidrome 服务器地址（无需加http/https前缀）、用户名和密码。如果同一服务器有另一条可用的访问路径，也可以填入备用地址。
3. 点击**连接服务器**

## 离线播放和兼容性

- **下载的歌曲**保存在 `Music/Linger`，清理缓存或退出登录时不会删除。已储存歌曲和已缓存歌曲支持离线播放。
- Linger 同时使用 OpenSubsonic API 和 Navidrome 专用接口，不保证兼容其他 Subsonic 服务器。

## 从源码构建

构建前：

- 安装 JDK 17 或更高的兼容版本（已在 JDK 23 上验证），并确保 `PATH` 中能找到 `java`，或将 `JAVA_HOME` 指向 JDK。
- 安装 Android SDK Platform 36。将 `ANDROID_HOME` 指向 SDK 根目录，或在项目根目录的 `local.properties` 中设置 `sdk.dir`。
- 在 Windows 上，请将项目放在只含 ASCII 字符的路径下，例如 `C:\Projects\Linger`。

在项目根目录构建调试 APK：

```sh
./gradlew :app:assembleDebug
```

在 Windows PowerShell 中运行 `./gradlew.bat :app:assembleDebug`。

APK 生成在 `app/build/outputs/apk/debug/app-debug.apk`，不需要发布签名密钥。

项目使用 Kotlin、Compose for Wear OS、Media3、Room、DataStore 和 WorkManager。

## 开源许可

Linger 采用 [MIT 许可证](LICENSE)。

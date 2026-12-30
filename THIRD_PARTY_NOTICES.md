# 第三方代码与资源

[项目许可](LICENSE)仅适用于 Quiet Relay 的原创部分。下列组件、数据来源、工具和资源各自保留原作者的权利和许可。相关版本可在[应用依赖](app/build.gradle.kts)、[构建插件](build.gradle.kts)和 [Gradle Wrapper 配置](gradle/wrapper/gradle-wrapper.properties)中核对。

## 随源码提供的内容

| 内容 | 来源与使用方式 | 许可及署名 |
| --- | --- | --- |
| Gradle Wrapper 9.3.0 | [Gradle](https://github.com/gradle/gradle/tree/v9.3.0) 的启动脚本及 `gradle/wrapper/gradle-wrapper.jar` | 原 Gradle 作者，脚本保留原声明，见 [Apache 2.0](LICENSES/Apache-2.0.txt) |
| Source Han Sans CN | [Adobe 思源黑体](https://github.com/adobe-fonts/source-han-sans) 可变字体，位于 `app/src/main/res/font/` | © 2014–2025 Adobe，保留字体名称 Source，见 [SIL OFL 1.1](app/src/main/assets/source_han_license.txt) |
| Delta Icons 查找索引 | [Delta Icons 贡献者](https://github.com/Delta-Icons/android/tree/7b4b715ac6ee051ec795be42dc2344f26ceaa6ab) 的公开映射和图片路径，经[生成脚本](tools/build-icon-index.mjs)筛选、合并并将包名转换为 SHA-256 索引，输出到 [delta.properties](app/src/main/resources/quietrelay/delta.properties) | [上游声明](https://github.com/Delta-Icons/android/blob/7b4b715ac6ee051ec795be42dc2344f26ceaa6ab/LICENSE.md)将图标列为 [CC BY-NC-ND 4.0](https://creativecommons.org/licenses/by-nc-nd/4.0/)。仓库未打包图库 PNG，接收端可按 URL 加载原图。项目许可不授予图标商用或分发改作的权利。 |

## 通过构建系统引用

- [Mochi Compose v0.7.0](https://github.com/feice11/mochi-compose/tree/v0.7.0)（feice11 及贡献者）提供 `mochi-compose`、`mochi-nothing`、`mochi-icons`。使用其界面组件、图表、导航、动画、主题与图标。参阅[上游许可](https://github.com/feice11/mochi-compose/blob/v0.7.0/LICENSE)和[上游第三方声明](https://github.com/feice11/mochi-compose/blob/v0.7.0/THIRD_PARTY_NOTICES.md)，其中包括独立授权的组件。
- [Lucide](https://github.com/lucide-icons/lucide) 通过 Mochi Icons 引入。Lucide Icons 及贡献者采用 ISC，部分图标源自 Cole Bemis 的 Feather（MIT）。[完整声明](LICENSES/Lucide-Feather.txt)取自该版本的 AAR。
- [Inter](https://github.com/rsms/inter) 由 Mochi Nothing 提供，© 2020 The Inter Project Authors，见 [SIL OFL 1.1](app/src/main/res/raw/inter_license.txt)。[字体别名](app/src/main/res/values/relay_fonts.xml)将两个展示字体映射到 Inter。本项目没有为 Nothing 固件字体授予再分发许可。
- [AndroidX](https://developer.android.com/jetpack/androidx) 的 Activity、Lifecycle、Compose 与测试组件，[Android Gradle Plugin](https://android.googlesource.com/platform/tools/base/)、[Kotlin](https://github.com/JetBrains/kotlin)、[kotlinx.coroutines](https://github.com/Kotlin/kotlinx.coroutines)、Square 的 [OkHttp 和 MockWebServer](https://github.com/square/okhttp/tree/parent-4.12.0) 按各项目的 Apache 2.0 许可及随附声明使用。
- JVM 测试另用 [JUnit 4.13.2](https://github.com/junit-team/junit4/blob/r4.13.2/LICENSE-junit.txt)（EPL 1.0）和 [JSON-java 20240303](https://github.com/stleary/JSON-java/blob/20240303/LICENSE)（该版本声明为 Public Domain）。

## 服务与分发范围

Quiet Relay 通过 HTTPS 调用 [Bark](https://github.com/Finb/Bark) 官方服务。仓库不包含 Bark 的 iOS 客户端或服务器实现。设备和服务名称用于说明兼容性。

这份说明面向源码仓库。若再分发 APK，请核对实际打包的依赖、传递依赖、字体和图标，并随附适用的版权和许可声明。

# 轻迹 TrailLite

Android 户外轨迹工具，首个开发版本 `0.1.0-dev`。当前开发包只读本地地图，未声明网络、后台定位或全盘存储权限。**仅供开发测试，请勿作为唯一户外导航或安全保障。**

- [产品范围与验收口径](docs/requirements/v1.1/PRD.md)
- [验收模板](docs/requirements/v1.1/acceptance.csv)
- [合成环线 GPX](samples/walk.gpx)

## 本地构建

安装 JDK 21、Android SDK Platform 35、Build Tools 35.0.0、Platform Tools。通过 `ANDROID_HOME` 或未跟踪的 `local.properties` 中的 `sdk.dir` 指向 SDK。首次构建需能访问 Gradle 分发站点、Google Maven 和 Maven Central。工程使用 Gradle Wrapper 8.11.1、AGP 8.9.2、Kotlin 2.1.20、Compose。最低 API 26，目标 API 35，包名暂定 `he.traillite`。

从仓库根目录执行以下命令。已配置的这台开发机可先执行 `source /workspace/android/env`。其他机器使用自身的 JDK 与 SDK。

```sh
./gradlew testDebugUnitTest assembleDebug lintDebug
```

首次构建成功后可加 `--offline` 复验。JVM 测试包含约 190 MiB 的 Robolectric Android 15 测试依赖，不进入 APK。测试报告见 `app/build/reports/tests/testDebugUnitTest/index.html`。连接已开启调试的测试设备后可执行以下命令。

```sh
adb install -r app/build/outputs/apk/debug/app-debug.apk
adb push samples/walk.gpx /sdcard/Download/walk.gpx
```

调试密钥由本机生成。更换机器、密钥不同的 APK 可能无法覆盖安装。卸载前请先导出要保留的本地轨迹。

## 试用路径

1. 首次进入阅读隐私说明。无需授予定位即可打开“轨迹 → 导入 GPX”，选择示例，预览 11 个点、1 段和海拔数据，保存后编辑名称、导出并重新导入。样例是合成数据，不能用作实地路线。
2. 在“设置 → 选择离线包”导入可信、合法的栅格 MBTiles。当前支持一个 TMS 行号的 PNG、JPEG 或 WebP 包，需有 metadata 和 tiles 表。无包或当前级别无瓦片时显示坐标网格；缺底图时仍可浏览轨迹。手拖平移、双指或按钮缩放、◎ 回中。
3. 在户外开阔处打开系统定位，从地图开始记录。允许精确定位，等待有效点。移动、暂停、继续、结束，检查草稿和分段，再保存到轨迹库。强制停止后重新打开可处理已提交的草稿。
4. 对一条已知安全的真实路线选择“开始跟随”，多段时选择一段。蓝色虚线为参考路线，橙色实线为另行启动的记录。退出跟随不会结束记录。拒绝通知时锁屏提醒可能不可见。不要为测试偏航进入危险区域。

## 实现和验证边界

| 模块 | 当前实现 | 后续工作 |
|---|---|---|
| 记录 | Android LocationManager、定位前台服务、暂停断段、通知控制、SQLite 逐点提交 | 真机锁屏 1 小时、厂商省电策略、异常重试和 4/6 小时功耗基线 |
| 轨迹库 | 私有 GPX、SQLite 索引与草稿、名称/类型/备注、删除、SAF 导入导出、临时只读分享 | 损坏库重建、孤立文件回收、长轨迹压力测试、跨应用兼容 |
| 地图 | Compose Canvas、Web Mercator、本地单包离线浏览、署名、缩放与位置精度 | 确认首发地区、地图许可和坐标转换后接入在线图源、区域下载、校验、续传及多包管理 |
| 跟随 | 线段投影、沿线距离、偏航分级与回线、弱定位、反向与到达提醒 | 复杂交叉口匹配、超长路线索引、阈值实测和系统音振控制 |
| 质量 | JUnit 核心规则、Robolectric 界面/存储/会话模拟、Android Lint | 真实 GPS、锁屏通知、旋转与权限撤销、兼容性矩阵、性能、灰度及签名发布 |

核心实现在 `app/src/main/java/he/traillite/`。测试在 `app/src/test/java/he/traillite/`，使用合成定位和本地数据库。应用层使用平台 SQLiteOpenHelper 和协程串行处理定位指令。草稿点保存在 SQLite，提交时写临时 GPX、读回校验并改名，再用数据库事务提交索引和移除草稿。GPX 导入上限为 50,000,000 字节和 100,000 点，当前保存校验使用相同限制。所有数据留在本机，外部副本由用户管理。

本次工作按 v1.1 评审建议启动。模拟测试结果与发布验收分开记录，需求归档中的决策和验收状态保持原样。

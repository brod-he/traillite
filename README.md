# 轻迹 TrailLite

Android 户外轨迹工具。当前版本 `0.4.1-rc1` 供小范围安装验收，支持 Android 8.0 及以上，目标 API 35。请携带独立的导航和应急装备。

[下载 64 位 ARM 版](releases/0.4.1-rc1/TrailLite-0.4.1-rc1-arm64-v8a.apk?raw=true) · [32 位 ARM 版](releases/0.4.1-rc1/TrailLite-0.4.1-rc1-armeabi-v7a.apk?raw=true) · [SHA-256 校验值](releases/0.4.1-rc1/SHA256SUMS) · [旧版归档](releases)

**[国内图源使用指南](docs/MAP-SOURCES.md)** · 点首页右上角“图源”切换。首屏图源无需输入 Key。高德街道、卫星、混合和智图为试验图源，网络可用性及对外分发许可待核实。

[安装与验收](docs/PILOT.md) · [需求归档](docs/requirements/README.md) · [产品需求](docs/requirements/v1.1/PRD.md) · [验收模板](docs/requirements/v1.1/acceptance.csv) · [地图与依赖声明](docs/NOTICE.md)

## 当前能力

- 地图可平移、缩放、回中，显示定位精度。内置 Natural Earth 地理及道路概览，支持多份本地栅格 MBTiles。默认离线。可切换试验图源和 OpenStreetMap。高德 SDK 和天地图位于“更多”中，需独立授权。
- 点击定位图标后，按手机支持情况同时请求系统网络定位、融合定位和 GPS。地图可先显示最近两分钟内的上次位置，获得实时结果后自动居中。30 秒仍无实时位置时可重试。定位无需地图 Key。
- 记录使用定位前台服务，支持省电采样、通知暂停与继续、航点、分段和草稿恢复。总时长包含暂停，有效时长排除暂停。运行时使用系统单调时钟，跨进程继续草稿时用设备时间估算中断间隔。
- 轨迹库区分实录与导入，可按名称、活动类型或备注检索。详情显示海拔剖面、速度和航点。支持 GPX 预览、选择轨迹、导出和系统分享。
- 单段跟随支持线路进度、偏离、回线、反向与到达提示。跟随和记录可独立启停。跟随不提供路况、自动规划或救援服务。

## 构建与测试

使用 JDK 21、Android SDK Platform 35、Build Tools 35.0.0 和 Platform Tools，将 `ANDROID_HOME` 指向 SDK。首次构建需要访问 Gradle、Google Maven 和 Maven Central。已缓存依赖可加 `--offline`。

```sh
./gradlew testDebugUnitTest assembleDebug lintDebug
adb install -r app/build/outputs/apk/debug/app-arm64-v8a-debug.apk
adb push samples/waypoints.gpx /sdcard/Download/waypoints.gpx
```

安装 Pillow 后可用 `python tools/fixture.py grid.mbtiles` 生成合成测试网格，目标路径应为空。用 `adb push grid.mbtiles /sdcard/Download/` 传入测试机。JVM 测试报告在 `app/build/reports/tests/testDebugUnitTest/index.html`，界面测试截图在 `app/build/reports/screens/`。

### 独立验收包

调试包名为 `he.traillite`，验收包名为 `he.traillite.pilot`，两者数据隔离。用环境变量 `TRAIL_PILOT_KEYSTORE` 和 `TRAIL_PILOT_PASS_FILE` 分别指向仓库外的密钥库和口令文件，别名为 `pilot`，私钥和密钥库使用相同口令。未设置时 Release 产物未签名。两份文件都需要安全备份，勿纳入仓库或分发包。

```sh
./gradlew clean assembleRelease testDebugUnitTest lintDebug lintRelease
python tools/verify_pilot.py
```

签名包按 ARM 架构分别生成于 `app/build/outputs/apk/release/`。64 位设备选 arm64-v8a，32 位设备选 armeabi-v7a。高德 SDK 仅提供这两种架构。发布前核对证书指纹，按版本私存 `app/build/outputs/mapping/release/mapping.txt` 以便还原混淆堆栈。验证脚本检查签名、对齐、清单、大小、测试和 Lint。真机检查见[验收指南](docs/PILOT.md)。

### 地图服务

验收包未配置区域下载服务。只有获得批量下载、存储和展示授权后，才可通过 Gradle 属性 `trailLicensedHost` 和 `trailLicensedCredit` 指定 HTTPS 主机名及署名。接口使用 XYZ 路径 `/{z}/{x}/{y}.png`。配置会编入 APK，不得包含密钥。接入后需另验授权区域、坐标基准、限流、断点恢复和存储。禁止将 OpenStreetMap 公共瓦片服务用于区域下载。

代码位于 `app/src/main/java/he/traillite/`。测试使用合成位置、临时数据库和本地瓦片，无法证明真实山路通行、供应商可用性、锁屏存活或续航。

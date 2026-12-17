# 轻迹的地图数据与依赖

## 地理概览

离线概览由 Natural Earth 1:50m 的公开数据生成，使用海陆界线、湖泊、河流和居民点。数据为公有领域，地名仅供低级别定位参考，数据集未提供逐条山路和实时通行状态。概览不表达行政边界。没有向第三方发送用户位置来生成这些资源。

- [Natural Earth](https://www.naturalearthdata.com/) · [使用条款](https://www.naturalearthdata.com/about/terms-of-use/)
- [Natural Earth GeoJSON 来源](https://github.com/nvkelso/natural-earth-vector/tree/master/geojson)

将下列上游文件按输入名保存，同一目录下执行 `python tools/overview.py 输入目录`（从项目根目录运行，需 Pillow）。生成的地图与地名表已纳入工程，常规构建无需下载数据。若上游更新，请复核版本，以下为本次输入 SHA-256。

| 上游文件 | 输入名 | SHA-256 |
|---|---|---|
| ne_50m_land.geojson | land.json | e874b27a51d146452be360cafb3cc50c86001074a67d534113e6534682f9826b |
| ne_50m_lakes.geojson | lakes.json | d350b75978b26fe839b797c2c529b2fb8f47fb3983c03f4964e36d5df9378a52 |
| ne_50m_rivers_lake_centerlines.geojson | rivers_lake_centerlines.json | f286e0ce978fde999ca2d7a78c764be08542e19b63cded52b05c12d5173ccc51 |
| ne_50m_populated_places.geojson | cities.json | da4662b7bbfeb897d02f228c5839131dce27acff5717630f91ccff4f67828ee7 |

## 区域道路概览

6–10 级区域概览包含 Natural Earth 1:10m 公有领域道路、地名、陆地、水系和湖泊的概略表达。512 像素切片为本地生成，未下载图商瓦片。数据不标示法律边界，不表示当前交通状况或步道可达性。来源为[上游 GeoJSON](https://github.com/nvkelso/natural-earth-vector/tree/master/geojson) 中以下文件。移除文件名前缀 `ne_10m_`，将扩展名改为 `.json` 后放在同一目录。在项目根目录用安装 Pillow 的 Python 执行 `python tools/region.py 输入目录` 重新生成。

| 上游文件 | SHA-256 |
|---|---|
| ne_10m_land.geojson | 1ac90796408bc6ad6911d69448485d3c4dbf2190370080368a09976e1c9f7416 |
| ne_10m_lakes.geojson | 2d036f53dedec578001c5c30c2959ee7d4eebc1306900fa4367c49929ec8f2d9 |
| ne_10m_rivers_lake_centerlines.geojson | bb854a900ecbd3b408df46d5e16e3e0f974ba55993f9d8b5c26e855273c0905a |
| ne_10m_roads.geojson | 66a0c7b438e92fd124822cc5921cfa11042f48c294ade5e0f03f2c6640fd0248 |
| ne_10m_populated_places.geojson | 9b8e3de09048ef00dfc70357dbb9fa324493f214b5e0ae4daf1aa79a8d10116b |

## 用户主动开启的在线地图

**高德、GeoQ 智图试验图源**采用开源社区列出的瓦片请求格式，仅供联网交互测试。不含图商数据及第三方凭据。示例代码的许可证不涵盖地图服务及内容。网络可用性、服务许可和具体署名要求未确认。公开发布前需要核验这些条件，并根据许可决定是否保留对应图源。

**坐标显示**采用从 [gcoord 1.0.8](https://github.com/hujiulong/gcoord) 改写的 WGS84 到 GCJ-02 近似转换。Copyright (c) 2018-present, Jiulong Hu。详见 [MIT 许可全文](LICENSE-gcoord.txt)。

**高德地图**使用[高德 Android SDK 11.2.100](https://repo.maven.apache.org/maven2/com/amap/api/3dmap-location-search/11.2.100_loc11.2.100_sea9.8.1/)，适用高德的专有许可。集成包包含定位和搜索组件，轻迹仅调用地图和坐标转换功能。授权后由原生控件展示地图和署名。请阅读[高德隐私政策](https://lbs.amap.com/pages/privacy/)。

**天地图**使用[国家地理信息公共服务平台](https://www.tianditu.gov.cn/)的 WMTS 底图与中文注记服务。使用前需核实账户允许的终端、覆盖区域、额度、地图署名及审图号要求。未将瓦片用于离线批量下载。

[图源选择、隐私与验证范围](MAP-SOURCES.md)

© [OpenStreetMap contributors](https://www.openstreetmap.org/copyright)，数据库采用 [ODbL](https://opendatacommons.org/licenses/odbl/)。遵循 [OSMF 瓦片政策](https://operations.osmfoundation.org/policies/tiles/) 与 [隐私政策](https://osmfoundation.org/wiki/Privacy_Policy)。本次小范围验收提供自选在线浏览，服务可用性及覆盖地区无保证。仅请求首页当前视野的瓦片，使用可识别的 User-Agent 并遵循 HTTP 缓存头。禁止使用该服务批量抓取和预下载离线地图。大规模分发前应确认运营地区、合规要求与长期供应商。

导入的离线包由用户提供，仅应使用来源可信、允许在对应地区使用的栅格数据。测试网格与演示 GPX 是合成数据，未采集真实用户位置。

## 开源组件

- AndroidX、Jetpack Compose、Material Icons、WorkManager 与 Kotlin 标准库采用 Apache License 2.0。
- [OkHttp](https://github.com/square/okhttp) 与 [Okio](https://github.com/square/okio) 采用 Apache License 2.0。
- [Apache License 2.0 正文](https://www.apache.org/licenses/LICENSE-2.0)。完整依赖树可运行 `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` 查看。

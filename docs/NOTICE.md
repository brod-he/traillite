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

## 用户主动开启的在线地图

© [OpenStreetMap contributors](https://www.openstreetmap.org/copyright)，数据库采用 [ODbL](https://opendatacommons.org/licenses/odbl/)。遵循 [OSMF 瓦片政策](https://operations.osmfoundation.org/policies/tiles/) 与 [隐私政策](https://osmfoundation.org/wiki/Privacy_Policy)。本次小范围验收提供自选在线浏览，服务可用性及覆盖地区无保证。仅请求首页当前视野的瓦片，使用可识别的 User-Agent 并遵循 HTTP 缓存头。禁止使用该服务批量抓取和预下载离线地图。大规模分发前应确认运营地区、合规要求与长期供应商。

导入的离线包由用户提供，仅应使用来源可信、允许在对应地区使用的栅格数据。测试网格与演示 GPX 是合成数据，未采集真实用户位置。

## 开源组件

- AndroidX、Jetpack Compose、Material Icons、WorkManager 与 Kotlin 标准库采用 Apache License 2.0。
- [OkHttp](https://github.com/square/okhttp) 与 [Okio](https://github.com/square/okio) 采用 Apache License 2.0。
- [Apache License 2.0 正文](https://www.apache.org/licenses/LICENSE-2.0)。完整依赖树可运行 `./gradlew :app:dependencies --configuration releaseRuntimeClasspath` 查看。

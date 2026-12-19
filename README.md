# 3DCompare

**商品 3D 模型展示与并排对比工具。**

把商品的 3D 模型、规格参数、SKU 放在同一个视口里左右对照，帮助判断两件商品的**真实差异**——
不只看图片，而是看模型几何、纹理细节、网格质量，再加上按统一口径对齐的技术参数。

离线优先：首次安装即内置 3 个真实 AI 生成模型，无需联网、无需导入文件就能体验全部核心功能。

---

## 功能总览

### 1. 模型库

- **导入**：系统文件选择器（SAF）导入 `.glb` / `.gltf`，无需任何存储权限
- **内置模型**：首次启动自动播种 3 个真实 AI 生成结果（Rodin / Pixal3D / 混元 3D）
- **示例模型**：代码生成的几何体，用于无素材时兜底
- **管理**：搜索、分类筛选、收藏、重命名分类
- **朝向修正**：部分第三方生成模型（如 Tripo）默认偏转 90°，可手动补正并持久化
- **孤儿对账**：「检查并清理」双向核对——删除无记录的文件、删除无文件的记录
- **删除保护**：被商品引用的模型不可直接删除（详见下方「数据安全」）

### 2. 3D 对比页

- **双视口并排**对比两个模型，可切换全屏
- **三视图**：纹理 / 灰模 / 法线——灰模看结构、法线看表面质量
- **模型技术参数面板**：顶点数、三角面数、mesh / 节点 / 材质 / 纹理数量、包围盒尺寸、文件体积、每张纹理分辨率
- **商品对比面板**：品牌、平台、价格、SKU、属性对照表（详见「参数标准化」）

### 3. 商品库

- **商品 CRUD**：标题、品牌、描述、平台、价格 + 货币、购买链接、标签、图片
- **SKU 管理**：每个 SKU 独立规格、价格、库存状态
- **商品 ↔ 模型关联**：
  - 一个商品可关联多个模型（多角度 / 多配色）
  - 每个商品可指定**主展示模型**
  - 可为某个 **SKU 绑定专属模型**（如黑色款用暗色模型）
- **图片素材**：从相册导入，拷贝进应用私有目录，取消编辑不留孤儿文件

### 4. 参数标准化（Category Schema）

不同品牌 / 平台 / 语言对同一参数的叫法不同，本项目用一套统一的 **Schema** 把它们对齐。

**第一阶段支持跑鞋**，9 个标准参数：

| 标准 ID | 名称 | 类型 | 标准单位 | 支持换算 |
| :--- | :--- | :--- | :--- | :--- |
| `weight` | 单只重量 | NUMBER | g | kg |
| `midsole_material` | 中底材料 | TEXT | — | — |
| `stack_height_forefoot` | 前掌厚度 | NUMBER | mm | cm |
| `stack_height_heel` | 后跟厚度 | NUMBER | mm | cm |
| `heel_drop` | 鞋跟落差 | NUMBER | mm | cm |
| `upper_material` | 鞋面材料 | TEXT | — | — |
| `outsole_material` | 外底材料 | TEXT | — | — |
| `carbon_plate` | 碳板 | BOOLEAN | — | — |
| `shoe_type` | 鞋款类型 | ENUM | — | — |

**别名映射**：`中底材料` / `中底科技` / `Midsole` / `Midsole Material` → `midsole_material`；
`重量` / `单只重量` / `Weight` → `weight`。中英文、大小写、空格差异自动归一。

**单位换算**：`0.21 kg` 与 `210 g` 判定为相同；`0.8 cm` 与 `8 mm` 判定为相同。
换算用 `BigDecimal` 避免浮点噪声；**不支持的单位绝不猜测**（`0.4 斤` 原样展示并标注"未标准化"）。

**冲突检测**：同一商品多个原始字段指向同一标准参数且取值不一致时，明确提示，**不静默覆盖**。

**向后兼容**：未选类别的商品完全按原始字段名比较，行为与改造前一致。

扩展新品类（手机 / 电脑 / 相机）只需在 `CategoryRegistry` 注册一个 `CategoryDefinition`，
编辑页与对比页都由注册表驱动，无需改动 UI。

### 5. AI 生成 3D 模型

- 文本 / 图片生成 3D 模型，带进度轮询
- **APK 内不含任何第三方密钥**：通过可替换的适配层（`Ai3dGenerationService`）访问自建薄后端，
  厂商密钥留在服务端
- 下载失败按原因分类提示（HTTP 状态、内容类型不符、内容校验失败等），不伪装成功

协议见 [AI_PROXY.md](AI_PROXY.md)，后端见 [server/README.md](server/README.md)（含 mock 模式，60 秒跑通）。

### 6. 在线示例下载

- 内置目录 JSON（`assets/showcase/catalog.json`），不含模型二进制
- **按需下载**：只在用户点击某一项时下载单个文件，启动时绝不批量拉取
- 源地址可配置，便于换 CDN 或自建静态站
- 提供「连通性自检」，直接告诉你是地址错、路径不存在、网络不通，还是返回的不是模型

### 7. 个人中心

- AI 服务配置（地址 / 令牌 / 模型标识）
- 在线示例源配置 + 连通性自检
- 默认视图模式、默认同步开关
- 存储用量（数据库记录体积 vs 目录实际占用，便于发现孤儿文件）
- 缓存治理：检查并清理、清空模型库（被引用的模型自动跳过）

---

## 数据安全：两条贯穿全项目的约束

### ① 模型文件与商品数据物理隔离

```
ModelRepository  ──独占写权限──▶  models 表 + filesDir/models/*
CommerceRepository ──只读──▶  CommerceModelGateway（只问"这个模型还在吗"）
```

Commerce 层**没有**删除模型的写能力。所以「删商品把模型一起删了」不是靠代码评审保证的，
而是**编译期就不成立**——你写不出那行代码。

### ② 模型删除的反向引用保护

删除模型前用**单条 SQL 原子判定**：

```sql
DELETE FROM models WHERE id = :id
  AND NOT EXISTS (SELECT 1 FROM product_model_relations WHERE modelId = :id)
```

检查与删除在 SQLite 内部原子完成，不存在"检查完到删除之间被插入新引用"的窗口。

被引用时的行为：

- 弹**引用保护弹窗**，显示引用商品数量、商品名、品牌 · 平台、是否主模型、SKU 规格
- 提供三个操作：**取消** / **查看商品**（跳转详情）/ **解除关联后删除**（二次确认）
- 解除关联只删关联行，**不动**商品、SKU、图片、其它模型；被解除的主模型会自动改选，无剩余则置空
- 解绑后**再次校验**，仍有残留引用则中止；解绑失败或文件删除失败都如实报错

三个删除入口（单删 / 清空模型库 / 孤儿清理）共用同一把互斥锁与同一判据，无法绕过。

---

## 技术栈

| 分类 | 选型 |
| :--- | :--- |
| 语言 / UI | Kotlin 2.2 · Jetpack Compose · Material 3 |
| 架构 | 单 `StateFlow` 下行 + 手写 DI（`AppContainer`），无 Hilt |
| 持久化 | Room（v4，四次显式 Migration，**从不 destructive**） |
| 3D 渲染 | WebView + Three.js + model-viewer，`WebViewAssetLoader` 虚拟域名映射私有目录 |
| 网络 | OkHttp + 协程 |
| 测试 | JUnit4 + kotlinx-coroutines-test（**292 个 JVM 单测**） |
| 后端（可选） | Python + FastAPI + Docker |

- `minSdk 24` / `targetSdk 37` / `compileSdk 37`
- 生产代码 **87 个 Kotlin 文件**，约 691 KB

---

## 项目结构

```
app/src/main/java/com/example/a3dcompare/
├── CompareApplication.kt        AppContainer（依赖装配）+ 首次启动播种
├── core/                        Dispatchers、格式化、网络状态
├── data/
│   ├── commerce/                商品域：Repository、规则、类型、图片存储
│   │   ├── catalog/             ★ 参数标准化：Schema、别名映射、单位换算（纯 Kotlin）
│   │   └── CommerceModelReferenceGateway.kt
│   ├── db/                      Room：实体、DAO、数据库、Migration
│   ├── files/                   模型文件存储、校验、内置模型清单
│   ├── model/                   模型域：Repository、类型、朝向、统计
│   ├── settings/                设置持久化
│   └── showcase/                在线示例目录与下载
├── network/                     HTTP、下载、AI 服务、错误分类
├── ui/
│   ├── compare/                 对比页、参数行构建（含 StandardAttributeRows）
│   ├── library/                 模型库 + 删除保护弹窗
│   ├── product/                 商品列表 / 详情 / 编辑
│   ├── generate/                AI 生成
│   ├── home/ · profile/         首页 · 个人中心
│   ├── navigation/              极简导航器（枚举 + 返回栈）
│   └── components/ · theme/     通用组件 · 主题
└── webengine/                   WebView 宿主 + 桥协议

app/src/main/assets/
├── bundled_models/              3 个真实模型（.glbdat，首次启动拷进私有目录）
├── showcase/catalog.json        在线示例目录
└── web3d/                       Three.js / model-viewer 前端（app/ 引擎页 + libs/ 本地依赖）
```

---

## 构建与运行

### 环境要求

- Android Studio（AGP 9 / Gradle 9）
- JDK 17+（编译目标 Java 11）
- Android 设备或模拟器，API 24+

### 构建

```bash
# Debug APK
./gradlew app:assembleDebug
# 产物：app/build/outputs/apk/debug/app-debug.apk（约 63 MB）

# 安装到已连接设备
./gradlew app:installDebug
```

### 测试

```bash
# 全部 JVM 单元测试（292 个，约数秒）
./gradlew app:testDebugUnitTest
# 报告：app/build/reports/tests/testDebugUnitTest/index.html

# 仪器测试（需要真机 / 模拟器）：Room 迁移验证
./gradlew app:connectedDebugAndroidTest
```

> 注意：`androidTest` 下的 `VerificationDataSeederTest` / `VerificationDataCleanupTest`
> 是**人工验收用的数据播种器**，会写入真实应用数据库，**不要接入 CI**。
> 单独运行需要显式指定 class，否则会与迁移测试混跑。

### 首次启动

首次启动会自动播种 3 个内置模型（约 42 MB 拷入私有目录），完成后模型库即可用。
整个过程幂等，老版本升级后会补齐缺失的内置模型。

---

## 使用流程示例

```
1. 模型库       导入 / 使用内置模型 → 得到模型 M1、M2
2. 商品库       新建商品 A、B → 选类别「跑鞋」→ 填写标准参数
3. 商品详情     把 M1 关联给 A 并设为主模型；把 M2 关联给 B
4. 对比页       勾选 A、B → 开始对比 → 展开规格 → 三视图 + 参数对照
```

对比页会自动解析每个商品该用哪个模型：
SKU 专属模型优先 → 商品级关联 → 主模型标记 → 多个候选时让你选（不随意挑一个）。

---

## 已知限制

| 项 | 说明 |
| :--- | :--- |
| 标准参数只在商品级 | 同款不同配色各有自己的重量暂不支持；SKU 原始属性仍按原名比较 |
| 跨品类不对齐 | 两边类别不同时退回原始字段比较（安全默认值——把跑鞋和手机的 `weight` 强行对齐会得出错误结论） |
| 别名只做精确匹配 | 新写法（如"中底泡棉"）需人工加别名。刻意不做模糊匹配：误合并比漏合并更难发现 |
| 无 UI 自动化测试 | 292 个单测覆盖业务规则，但 Compose UI 与端到端流程尚未覆盖 |
| `versionCode` = 1 | 正式发版前需建立版本策略 |
| 无发布签名 | `release` 未配置 `signingConfig`，当前仅供本地安装 |
| 中文硬编码 | 未抽取 `strings.xml`，无多语言 |

---

## 文档

| 文件 | 内容 |
| :--- | :--- |
| [AI_PROXY.md](AI_PROXY.md) | AI 生成后端的接口契约（提交 / 轮询 / 错误约定） |
| [server/README.md](server/README.md) | 薄后端部署：mock 模式、厂商适配、Docker |

---

## 设计取舍（答辩/评审参考）

几个关键决策，代码注释里都有对应说明：

1. **为什么模型文件交给 `ModelRepository` 独占？**
   用依赖方向表达架构约束。Commerce 拿不到写权限，就不可能出现"删商品顺手删了模型"。

2. **为什么删模型用单条 SQL 判据，而不是"先查再删"？**
   两段式操作之间有时间窗口，并发创建关联就会漏判。单条语句让检查与删除在 SQLite 内部原子完成。

3. **为什么业务规则全做成纯函数放 `data/`？**
   参数映射、单位换算、模型解析、对照行构建全部无 Android 依赖，因此 292 个测试能在几秒内跑完，
   不依赖 Robolectric 或真机。

4. **为什么 `ModelStats` 里拿不到的指标用 `null` 而不是 `0`？**
   用 0 冒充"没统计到"会让用户误判成"这个模型真的没有材质"。`drawCalls` 可能因视锥剔除偏大，
   所以 `drawCallsExact=false` 时显示为「≈ N」。

5. **为什么模型文件名用 `UUID.glb` 而不是用户文件名？**
   中文、空格、`+`、`#`、`%` 会造成 URL 编码歧义与路径穿越风险。原始文件名只作为"显示名"存库。

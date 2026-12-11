# 场景配置目录

一份场景一份 JSON，Schema 是唯一权威定义。改这里的文件不需要动 Java 代码，改完跑 `node scripts/check-engine-design.mjs` 自检。

| 路径 | 说明 |
|---|---|
| `scene.schema.json` | 场景配置 Schema（draft 2020-12），字段口径与约束都写在这 |
| `runtime.json` | 运行时配置：默认场景、当前租户、位置源类型与密钥的**变量名** |
| `scenes/campus.json` | 业务域：校园关系画像，实体与关系对齐 `graph-service` 的 `NodeType`/`RelationType`；通过 `compose` 叠加接单、跑腿、定位能力 |
| `scenes/enterprise.json` | 业务域：企业组织关系，员工/部门/项目 |
| `scenes/hospital.json` | 业务域：医院诊疗关系，患者/医生/科室 |
| `scenes/service-dispatch.json` | 能力包：服务接单，任务发布、接单、履约、评价 |
| `scenes/service-errand.json` | 能力包：跑腿代办，发布—接单—取件—送达—确认 |
| `scenes/location-service.json` | 能力包：位置服务，位置上报、围栏进出、派单送达 |
| `demo/campus.demo.json` | 校园演示数据：10 实体 / 9 关系 / 4 事件 |
| `demo/service-dispatch.demo.json` | 接单演示数据：完整链路一条 + 取消链路一条 + 待接单一条 |
| `demo/service-errand.demo.json` | 跑腿演示数据：五段事件流一条 |
| `demo/location-service.demo.json` | 位置演示数据：上报、围栏进出、派单、送达 |

**业务域与能力包的区别**：`scene.status=active` 的是可切换的业务域（用户能切换的只有 campus/enterprise/hospital 三个）；`status=draft` 的是能力包，由业务域通过 `compose.include` 叠加，不进切换下拉框。清单的唯一来源是 `scripts/lib/scene-catalog.mjs`，改了场景包要同步它。

租户覆盖目录为 `tenants/<tenantId>/scenes/<sceneId>.json`，存在时优先于 `scenes/` 下的同名文件；
租户字段因此不出现在文件内容里，同一份场景可跨环境复用。

设计说明见 `docs/通用引擎架构.md`。

## 改配置的注意点

1. **实体与关系的 key 不能随便改**。它们已经落进图库，改 key 会让存量边变成孤儿。要改走"新增 + 迁移 + 停用"三步，见架构文档 2.6。
2. **指标权重之和必须为 1**。派生指标（`inputs` 全是其它指标）不写 `weight`，否则会被重复加权。
3. **`attribute.*` / `metric.observe` 必须带 `instance`**，用 `$.path` 指出改哪一个实体实例。
4. **事件里的 `effects` 按数组顺序执行**，先建关系再做依赖它的写入。
5. **租户与位置源不写进场景文件**，前者靠目录层级，后者在运行时配置里，见架构文档 2.7。
6. **密钥只从环境变量读**，配置里只写变量名。
7. **五项扩展开关放 `extensions`，每项都要有显式 `enabled` 与 `note`**。开关只决定内核是否走扩展路径；打开前要确认对应实现已存在，`note` 写清为什么开、依据是什么——半年后没人能从 `enabled: true` 反推出原因。schema 里五项都可选，缺项不会报错、只会按默认值静默降级，所以缺项按已知缺口登记在 `scene-catalog.mjs` 的 `EXTENSION_GAPS`。
8. **演示数据要与配置字典同步改**。改了属性名或事件 payload 却忘了改 `demo/`，自检会报字段不一致；演示数据的时间戳固定，不随运行时间变化，保证截图与断言可复现。

## 自检

```bash
node scripts/check-engine-design.mjs   # 设计产物：Schema、引用闭合、campus 与 Java 枚举对账
node scripts/check-scene-packs.mjs     # 场景包：数据字典归属、演示数据一致性、扩展开关
node scripts/check-engine-impl.mjs     # 实现产物：加载器五步校验顺序、热切换边界、类型抽象、校验器口径一致
node scripts/check-privacy.mjs         # 隐私口径：默认关闭、参数合法、场景文件不夹带开关
```

四个脚本都要输出 `ALL PASS` 且退出码为 0；场景清单相关判据一律用「集合相等」而不是「个数相等」，缺哪个、多哪个都直接报出来；运行期行为另由 `mvn -f backend/graph-service/pom.xml clean test` 覆盖。设计脚本覆盖 Schema、引用闭合、跨场景标签/前缀唯一、campus 与 Java 枚举对账、文档结构与文案约束；场景包脚本覆盖属性归属、表达式符号可解析、演示数据字段与类型、扩展开关默认关闭。
# dev 分支待办与已知问题

> 记录审查中发现、但**未在本轮修复**的问题。每条给出判据、定位与建议方向，避免下次重新分析。
> 只追踪 `dev` 分支；其他分支的问题各自记录在其对应的清单里。

---

## 1. Accept 协商的候选排序（性能，待办）

**位置**：`spring-web-view/src/main/java/io/springperf/web/view/ViewResolverRegistry.java`
`candidates()`（约 128–166 行）、`CANDIDATE_ORDER`、`NegotiationCandidate`

**现象**：每次进入协商路径时，为每个「注册后缀」遍历一遍完整 Accept 列表，挑出优先级最高的那一项，
再对候选做 `List.sort`。复杂度为 `O(注册后缀数 × Accept 项数)` 加一次排序，且每次请求都会：

- 重新扫描 Accept 列表（未复用上一请求的结果）
- 新建 `ArrayList` 与 `NegotiationCandidate` / `NegotiatedView` 对象

**为何现在不修**：

1. `mediaTypeSuffixes.isEmpty()` 时提前返回单元素列表（129 行），**默认热路径不进协商**，
   只有显式配置了 `configureContentNegotiation` 的应用才承担这份开销；
2. 注册项通常 1~3 个、Accept 通常 5~10 项，绝对开销很小；
3. 优化手段都要改热路径语义（引入缓存键、或改成单遍扫描），需要独立验证与基准数据支撑，
   不适合混在审查修复里提交。

**建议方向**（按代价从低到高）：

- 单遍扫描：先按 Accept 顺序遍历，遇到第一个能命中的注册后缀即返回，避免「每个后缀各扫一遍 Accept」；
  前提是能证明与当前「全局按特异性/质量值/原序排序」的候选顺序等价。
- 请求级复用：Accept 解析结果与候选映射可挂在请求上下文（一次请求内 `resolve()` 可能被调用多次）。
- 配置级预计算：`mediaTypeSuffixes` 不可变（仅在启动期 `registerMediaTypeSuffix` 写入），
  可预先算好「后缀 → MediaType」的数组形式，避免每次迭代 `LinkedHashMap.Entry`。

**验收**：`ViewResolverRegistryTest` 中所有协商用例保持通过，并补一条基准或分配量对比
（用 `spring-web-benchmark/perf/measure-alloc.sh` 口径，见 perf/README.md）。

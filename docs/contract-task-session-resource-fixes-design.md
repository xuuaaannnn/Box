# contract-task-session-resource-fixes：P0 → P0-OBS → P1 架构、提交与证据计划

> 权威基线：仅 `TASK.md`。本文是实施设计，不是完成报告，也不把其他历史文档当作新增需求或既有收益证明。
>
> 当前状态：**DESIGN_ONLY / PLANNED**。除本文外不修改生产源码或测试；所有实现、commit、JVM/集成测试、构建、ADB、Profiler、UAT 和性能数值均为 **NOT_RUN**。文中路径带“拟”字时表示计划新增位置，不表示文件已经存在。

## 0. 不可重排的验收顺序与范围

### 0.1 门禁顺序

1. 依次关闭 `P0-PARSER`、`P0-PLAY-SESSION`、`P0-EXO-GUARD`、`P0-PROXY-BOUND`、`P0-M3U8-ALG`、`P0-RESOURCE-CLOSE`、`P0-DEP`。
2. 上述 P0 各自通过针对性测试和所需 variant 构建后，才合入独立、可 revert 的 `P0-OBS` 测量提交。
3. P0 与 P0-OBS 全部关闭后，按 `FIXURL → PY-LAZY → HISTORY → SUBTITLE → M3U8-PREP` 实施 P1。P1 各项不互相伪装成性能收益，也不以 ROI 越过 P0。
4. 真机 UAT 是独立外部门禁；无设备不阻塞可重复的 headless 验收，但所有真机项保持 `NOT_RUN`，不得给出首帧分位数、内存改善、卡顿/decoder 泄漏/OOM 已复现或已修复的结论。

### 0.2 全程冻结的行为与非目标

- 保留 `M3U8.MAX_PURIFY_CHARS = 2 * 1024 * 1024`、最多两次上游尝试、每次 `callTimeout=2s`、流式投递 `4.5s` 预算；固定源 A/B 前不修改 buffer/probe/cache/timeout/并发数值。
- 保留 `PurifyOutcome.content == null` 表示调用方透传原文，保留 CRLF、KEY/MAP/BYTERANGE、非法结构透传和现有 `resolveAll`/`proxySegments` 语义。
- 资源 Guard 只覆盖 preparing；真实 rendering 首帧立即恢复图片和 OkGo 参数。不得在整个播放期间限流，也不得用 `STATE_PLAYING` 或 `position>0` 冒充首帧。
- Activity 与 Fragment 必须调用同一个 core，并在同一提交中完成对应链路修复；不得只修一条 UI 路径。
- 不恢复、不保留共享 `dispatcher().cancelAll()` 的运行时回退开关。回滚只通过 `git revert`，不能通过配置重新启用共享取消。
- 保留共享 OkHttpClient/连接池/dispatcher；共享传输不等于共享请求可变状态。
- 不默认实施 P2 或 B-CACHE/B-SEARCH/B-IMG-SUB/B-WEBVIEW；不做 Home 淘汰、IJK 新建前等待、EPG lazy、缩短 timeout、降低 buffer、删除 WebView 嗅探/fallback、限制终端搜索并发或大规模 UI 重构。
- 当前生产 `isCache=false`，所以缩小当前未启用 Exo cache 为 **NOT_APPLICABLE**；既有 minify、ABI/flavor、RGB_565、Watchdog、session map、executor 数量等只记为存量/部分落地。

## 1. 总体结构与依赖方向

### 1.1 模块分层

拟新增的核心包均只使用 Java/JDK 与显式注入的窄端口，不 import Android、Activity、Fragment、View、OkGo、Glide、Media3 或 `com.github.tvbox.osc.ui`：

```text
App（composition root）
 ├─ ResourceConfigProvider ───────────────┐
 └─ Android/OkHttp/Media3/Server adapters │
                                          ▼
PlayActivity ─┐                    ApiConfig ──> ConfigProvider
PlayFragment ─┤                          │
SourceViewModel ├─> adapter ──> core.parser / core.playback / core.observability
RemoteServer ───┤                core.proxy / core.resource
Exo/Ijk/Global ─┘                          │
                                           └─ Java value + SPI + state machine only
```

拟议包边界：

- `core/parser`：`ParserSession`、请求/终态值、不可变 `ParserConfigSnapshot`、transport/clock/executor SPI。
- `core/playback`：`PlaybackGeneration`、`HeaderSnapshot`、`PlaybackSessionRegistry`、原子 playlist/segment store 与 stale 判定。
- `core/proxy`：有界 admission、permit lease、上游/下游关闭协调；不含 NanoHTTPD。
- `core/player`：每播放网络配置和 preparing-ID Guard 状态机；Media3 与 Glide/OkGo 是外围 adapter。
- `core/resource`：有界关闭与 JS runtime 关闭协调；不引用 native/UI 类型。
- `core/observability`：origin、单调时钟事件与首帧状态机；Android `SystemClock` 由 adapter 提供。
- `core/config`：窄 `ConfigProvider`，只提供默认 source，不反向知道 App/Activity。

核心只定义端口；`App` 负责装配 Android Resources、OkHttp、executor、NanoHTTPD、Media3、Glide 等实现。允许依赖方向为 `UI/server/player/viewmodel → adapter → core`，禁止反向依赖和包环。

### 1.2 单一事实源表

| 状态 | 唯一权威拥有者 | 派生/读取方式 | 禁止事项 |
|---|---|---|---|
| 原始配置与 config revision | `ApiConfig` 的一次成功 reload 原子状态发布 | `ParserConfigSnapshot` 是同 revision 的不可变派生物 | reload 失败后清空有效配置；分别原地修改四份 SuperParse 静态字段 |
| configs/jsonJx/webJx/flagWebJx | 同一 `ParserConfigSnapshot` | session 捕获一个 snapshot/lease；新 revision 原子替换并 retire 旧 lease | 四字段各自更新；reload 后继续命中旧 webJx |
| 每请求 executor/futures/Calls/deadline/终态 | 单个 `ParserSession` | 只读诊断快照 | 静态 futures/client/executor；跨请求 cancelAll |
| 每个 UI owner 的 active generation | 应用级 `PlaybackSessionRegistry` | Activity/Fragment core facade 与 RemoteServer 只读同一 registry | 回调执行时改读可变的 `playSessionId`；另设无原子关系的 active boolean |
| playlist、headers、segment targets、entry version | generation 对应的单个不可变 `PlaylistEntry` | `putIfActive` 整体发布；`removeIfSame` 按 token+version 删除 | playlist 与 headers 分两次 put；旧回调复活 entry |
| proxy running/queued 与 permit | `ProxyAdmissionController` | 诊断计数是只读投影 | NanoHTTPD、OkHttp Dispatcher 各自维护第二份应用级计数 |
| active preparing IDs | `PreparingGuardCore` | Glide/OkGo 状态由 IDs 是否为空推导 | 单一全局 boolean；stale first-frame/destroy 无条件恢复 |
| 每个 player/runtime 的 close 状态 | 对应资源的 close handle | 有界 worker 只执行接受的任务 | 每次匿名 new Thread；重复 destroy；拒绝后静默丢资源 |
| 播放 origin 与各阶段时间 | 当前 generation 的 `PlaybackTiming` | Trace 是不可变事件投影 | wall-clock 时长、Watchdog liveness 冒充 rendered-first-frame |

Activity 与 Fragment 使用不同 `ownerId`、相同 registry 语义；同一 owner 的 A→B 才使 A stale，不错误取消另一个 owner 的独立会话。URL 中的 opaque token 全局唯一。

## 2. 共享不可变值与显式故障契约

### 2.1 `HeaderSnapshot`

- 构造时深拷贝为确定顺序的不可变 map；value 按现有规则 trim，**不修改调用方 map**。
- `User-Agent` 以大小写不敏感方式提取到独立字段；空 headers 产生空 default properties 和应用默认 UA，而不是沿用前次值。
- Referer/Cookie 等上游 headers 只存在 snapshot 内。`toString()`、Trace 和异常详情仅输出 header 数量/非敏感名称，敏感值统一 `<redacted>`。
- playlist 的 segment URL 不携带上游 URL、Referer、Cookie 或 headers。上游带签名 URL 也只保存在服务端 entry 的 target map 中。

### 2.2 统一终态与 stale 不是第二终态

所有异步 core 都以一次 CAS 完成唯一终态：

```text
OPEN ──> SUCCEEDED | ERROR | TIMED_OUT | CANCELLED
```

- `STALE_GENERATION`、`CONFIG_RELOADED`、`ALREADY_CLOSED` 是**交付丢弃原因/幂等结果**，不是再次覆盖上述终态。
- `close()` 在 OPEN 时线性化为 CANCELLED；已有终态时只做资源清理，不再次发 terminal callback。
- callback 携带不可变 token；后台交付时检查一次，进入 UI runnable 后在每个副作用前再检查一次。
- 所有等待都有总体 deadline 或有界队列 deadline；取消只保证取消 Call/future 和丢弃回调，不承诺 interrupt 能停止任意 JS/native 执行。
- Response/body/stream 的关闭由拥有它的最小作用域负责；跨线程交付时用 exactly-once close chain 转移所有权，禁止双方重复释放 permit。

## 3. P0 实施设计与独立 commit/revert

### C01 — P0-PARSER：请求级 `ParserSession`

**代码边界（拟）**：新增 `core/parser` 与 OkHttp adapter；改 `JsonParallel`、`SuperParse`、`SourceViewModel.getPlay/stopParse`，Activity 和 Fragment 只保存并关闭自己当前的 session handle。

**窄 API**：

```java
ParserSession open(ParserRequest request,
                   ParserConfigLease config,
                   ParserDependencies deps,       // transport, executorFactory, clock, scheduler
                   TerminalCallback callback);
void cancel(CancelReason reason);
void close();                                    // idempotent

interface ParserTransport {
  TransportCall newCall(TransportRequest request);
}
interface TransportCall {
  TransportResponse execute() throws IOException;
  void cancel();
}
interface TransportResponse extends Closeable {
  int statusCode();
  String readBodyUtf8() throws IOException;
}
```

`ParserTerminal` 包含 requestId、configRevision、status、value/empty、非敏感 errorClass、开始/结束单调时间。`ParserConfigSnapshot` 一次性深拷贝并派生 configs/jsonJx/webJx/flagWebJx；调用方看不到可变集合。

**所有权与竞态规则**：

1. 每次请求创建并拥有 executor、`Future<?>` 集、精确 `TransportCall` 集、总体 deadline 和 terminal CAS；共享 client 仅作为 transport 的不可变基础设施。
2. Call 在执行前登记；登记与 close 串行化。若 close 已先发生，新 Call 不执行并立即取消。完成后注销，Response 用 try-with-resources/等价 finally 覆盖 body null、读取异常、JSON 异常、非成功响应、成功、取消。
3. completion 等待使用 `poll(remaining)`，不是无期限 `take()`。deadline 到期先赢 terminal CAS，再取消本 session 的 Calls/futures 并关闭 executor；不再嵌套向同一个可变池 submit 一个无人持有的 inner future。
4. success 只取消本请求的 losers；A 的 cancel/timeout/success 不得触碰 B 的 Call/future/executor。生产代码和测试源代码扫描均禁止 `dispatcher().cancelAll()` 回退。
5. `SourceViewModel.getPlay` 的 15s 等待迁移为 session 总体 deadline；inner future 在 success/error/timeout/cancel 的 finally 中由同一 session 取消。JSON 并行的 12s connect/read/write 保持不变，其新增总体 deadline 是显式 `DeadlinePolicy`，不能用隐式调参代替。
6. 成功 reload 构建完整新 snapshot 后原子替换并 retire 旧 lease；旧 session 的结果不能再发布，旧 `loadHtml` 不能再读取旧 flagWebJx。reload 失败不退休当前有效配置。retire 只关闭登记在旧 lease 下的精确 session 集，不做共享传输取消。
7. `SuperParse` 变为 facade：parse/doJsonJx/loadHtml 都带 request/config token；不再存在可独立修改的静态 configs/jsonJx/webJx/flagWebJx。

**必须测试**：`ParserSessionTest` 用 fake clock/transport/latches 覆盖并发 A/B、success/error/timeout/cancel、cancel-before-register 竞态、唯一终态、重复 close、stale 丢弃、所有 Response 路径关闭、A 不取消 B；`ParserConfigSnapshotTest` 覆盖深不可变和 reload 后 configs/jsonJx/webJx/flagWebJx 确定性失效；`SourcePlaySessionContractTest` 证明无未持有 inner future，双 UI adapter 都只调用 core。

**Revert 边界**：单独 `git revert C01`，不依赖 Exo/M3U8 算法。集成树上先 revert 依赖它的 C02/C08/C09 等后续提交；不得留下旧 JsonParallel 与新 session 可切换共存。

### C02 — P0-PLAY-SESSION：generation 贯穿解析→m3u8→UI

**代码边界（拟）**：新增 `core/playback`；改 SourceViewModel 结果 envelope、RemoteServer store/路由、PlayActivity 与 PlayFragment 的 Thunder/WebView/parser/m3u8/UI 全部入口。

**token 与原子 store**：

```java
PlaybackGeneration { OwnerId owner; long sequence; UUID opaque; }
PlaybackRequest { generation; sourceRevision; sourceUrl; HeaderSnapshot headers; }
PlaylistEntry {
  generation; long entryVersion; String playlist;
  HeaderSnapshot upstreamHeaders;
  Map<String, String> segmentTargets; // opaque segment id -> upstream URL
}

activate(request)                       // 同 owner 原子 A→B，返回旧 session 清理计划
putIfActive(generation, PlaylistEntry)  // entry 全字段一次发布
removeIfSame(generation, entryVersion) // 不得删除 B 或复活 A
readPlaylist(opaque) / readTarget(opaque, segmentId)
```

`activate` 先使 A stale，再发布 B 的 active 状态；A 的清理计划只含 A 自己捕获的 handles/view/player/tag。清理 A 不得调用会作用于当前 B 的全局 stop/cancel/release。

**回调门禁**：

- 在 `play()`、Thunder/WebView/parser 调用、SourceViewModel.getPlay、一跳/二跳 m3u8 fetch、`proxyPurifiedM3u8`、`startPlayUrl` 的入口捕获 `final PlaybackGeneration`，后续匿名类/runnable 只使用该 token。
- `PlayResultEnvelope` 同时携带 generation、configRevision 和结果，LiveData observer 不再把裸 JSONObject 当成当前结果。
- 写 store 由 `putIfActive` 原子判断；删除由 `removeIfSame` 判断 token+version。A 晚到时不能创建 A entry、覆盖 B playlist/headers，也不能通过迟到 remove 删除 B。
- 改 tip/title/store、release/start player、起外部播放器、初始化字幕/弹幕前均在主线程重新验证 generation。UI runnable 验证失败直接返回。
- release/start 另带 player identity：旧 player A 的事件必须同时满足 generation 和 player identity 才能影响当前 B。player event listener 在创建时捕获 player identity，不能回调时改读当前 player 字段。
- OkGo/OkHttp tag、WebView/Thunder handle 每 session 唯一。stale 清理只按 identity 关闭 A；若底层 Thunder 是全局单例，adapter 在持有锁时校验当前 owner，旧 A 不得在 B 已启动后执行全局 `Thunder.stop`。
- WebView callback 同时捕获 view identity+generation；stale A 不得 stop/destroy B 的 view。不得删除 sniffing 或 JSON→Web fallback。

**原子 playlist/header/segment 设计**：

1. playlist preparation 先构造临时 `PlaylistEntry`，然后一次 `putIfActive`；active、playlist、headers、target map 不存在可观察的半发布状态。
2. 新增 mapper 形式的 M3U8 proxy transformation：media segment 以及可代理 KEY/MAP URI 都转换为 `/m3u8-proxy/<opaqueSession>/<opaqueSegment>`。原始 target 只存入 entry；公开旧 `proxySegments(proxyBase, content)` 保留作兼容/差分 API，生产双链路使用 mapper 形式。
3. `/m3u8/<opaque>.m3u8` 和 segment 读取只接受 active entry；stale/unknown 返回既有 404 语义。移除生产路径上的全局 `m3u8Content` 与无条件 `m3u8Sessions.put`，避免第二事实源。
4. segment 请求只从下游读取 Range；Referer/Cookie 只从 entry 的不可变 upstream snapshot 读取，忽略下游伪造值。UA 规则显式固定为“下游非空 UA 优先，否则使用 upstream snapshot UA”，其余上游 headers 不被下游覆盖；该规则用固定源差分锁定。
5. segment query/path、PlaybackTrace、异常消息均不得出现 Referer/Cookie；日志不记录 target URL 或敏感 query。Range 不写入 upstream snapshot。

**必须测试**：`PlaybackSessionTest` 对 `Host.ACTIVITY` 和 `Host.FRAGMENT` 运行同一组 A→B 合同；分别注入晚到 Thunder、System WebView、XWalk、parser、一跳/二跳 m3u8、UI runnable、first-frame、destroy。断言 A 不写 store、不改 UI、不 release/start B、不复活 entry。`PlaylistEntryStoreRaceTest` 用屏障验证 put/remove/read 原子性；`M3U8Test` 增加 stale-session、特殊 header、opaque segment URL、Range/Referer/Cookie 来源和敏感日志差分。

**Revert 边界**：单独 `git revert C02`，与 C03a/C03b 的 factory/Guard 修复不同提交；先回滚 C04/C08/C12/C13 等依赖项。双链路必须同在一个 commit，禁止中间只修 Activity 或只修 Fragment。

### C03a — P0-EXO-FACTORY：每播放独立 factory，共享底层 client

**代码边界（拟）**：`ExoMediaSourceHelper`、`ExoMediaPlayer`、不可变 `ExoNetworkSnapshot` 与 recording-factory 测试；**不改 Guard**。

- singleton 只保留 app context、共享 OkHttpClient、共享 cache/公共构造器；不再有可变的共享 `mHttpDataSourceFactory` headers/proxy。
- 每次 play/setDataSource 创建独立 `OkHttpDataSource.Factory` 和 `DefaultDataSource.Factory`；HLS/DASH/progressive/error fallback 全部使用同一播放的 factory，不得从 singleton 再取旧 factory。
- headers 总是复制、规范化并设置到本播放 factory；B 的空 map 也得到自己的空 default properties 和默认 UA。UA 只通过公开 `setUserAgent` 设置，删除反射。
- proxy fallback 从原播放的不可变 snapshot 派生 C factory；`sharedClient.newBuilder().proxy(...)` 只派生 client，底层 pool/dispatcher 仍共享。A/B/C factory 对象不同，proxy 状态不串话。
- 保留生产默认 `isCache=false` 和声明的 512 MiB cache，不做缩容或新性能宣称；RTMP/RTSP 行为不变。

**必须测试**：`ExoNetworkIsolationTest` 按 A(custom UA+headers)→B(empty)→C(proxy) 验证 UA/default properties/proxy、factory 独立性、调用方 map 未修改、pool/dispatcher 共享；旧 factory 的晚回调不能改变 C。Media3 实际绑定由 adapter 集成测试验证，headless core 测试不伪装成真机 decoder 证据。

**Revert 边界**：`git revert C03a` 只回滚 factory；C03b 不依赖其内部表示，可独立保留或回滚。

### C03b — P0-EXO-GUARD：preparing-ID 所有权与真实首帧恢复

**代码边界（拟）**：`PreparingGuardCore`、`PlaybackResourceGuard`、Activity/Fragment 接入，以及为 Guard 所必需的最小真实 rendering 信号修正；**不改 Exo network factory，不加入 OBS origin/分位数统计**。

**状态机**：

```text
enter(id):       原子加入 activePreparingIds；空→非空才请求 pause
switch(old,new): 同一锁内先 remove(old)，再 add(new)；中间不恢复/暂停抖动
onRenderedFirstFrame(id): 只 remove(id)；仅在结果为空时立即 resume
leave(id):       只 remove(id)； stale/duplicate 为 no-op
```

- active IDs 是唯一权威，Glide pause 与 OkGo tune 是由 `ids.nonEmpty()` 推导的效果。效果失败被记录并在下一状态转换重试，不另设可独立偏离的 boolean 真相。
- A first-frame/destroy 只能在 A 是最后一个 preparing ID 时恢复；B 已 preparing 时 A 的任何事件都不得恢复 B 的图片或网络参数。
- B 的真实首帧到来立即 `leave(B)`，后续播放和 rebuffer 不重新 enter，因此不会扩成整个播放期间限流。
- `PlaybackWatchdog` 的 STATE_PLAYING/position>0 只更新 liveness、stall 与 buffering；只新增 `onRenderedFirstFrame(generation)` 能完成 first-frame/Guard。
- Exo 在 `Player.Listener.onRenderedFirstFrame` 发 rendering-info，STATE_READY 只 prepared/buffering；IJK 只接受 native `MEDIA_INFO_VIDEO_RENDERING_START`（及明确的音频 rendering-info，若该源无视频轨），Android 只接受平台真实 rendering-info。禁止 onPrepared 伪造视频首帧。
- player listener 在创建时绑定 generation+player identity，晚到 A rendering 事件经 C02 门禁丢弃。现有 `PLAYER_BUFFERING_START/END` 与 `durationMs` 不改。

**必须测试**：`PreparingGuardCoreTest` 覆盖 A→B→C、重复 enter/leave、A stale first-frame/destroy、最后 ID 离开才恢复、真实首帧立即恢复；`PlaybackWatchdogContractTest` 断言 STATE_PLAYING/position>0 只 liveness，Exo READY/onPrepared 不恢复；Activity/Fragment 使用同一状态机。

**Revert 边界**：`git revert C03b` 独立回滚 Guard 与其最小信号接入，不回滚 C03a。C08 只添加测量，不能成为 Guard 正确性的运行时开关。

### C04 — P0-PROXY-BOUND：有界 admission 与 exactly-once permit

**代码边界（拟）**：`core/proxy`、RemoteServer/NanoHTTPD adapter、上游 exchange/downstream stream close chain；不改 2s/4.5s 常量。

**两级有界准入**：

- `upstreamSlots(maxInFlight)` 限制同步 `execute()` 与尚未关闭的流式上游；`queueSlots(maxQueued)` 限制等待 worker，防止仅限制 running 却无限排队。
- 先非阻塞尝试 upstream；无槽时非阻塞申请 queue slot， queue 也满立即 **429**。拿到 queue slot 后在明确 `admissionDeadline` 等 upstream；等待超时/服务停止为 **503**。queue slot 在等待结束finally释放，upstream slot 转交 `PermitLease`。
- `ProxyLimits` 必须由构造器显式提供，core 无隐藏默认。生产数值在实现 commit 中作为资源上限记录并在固定源 A/B 中冻结；测试注入小值验证上限。容量校准/收益为未测量，不把所选数值包装成优化百分比。
- `PermitLease.close()` 使用 AtomicBoolean/CAS，success/error/timeout/cancel/client-disconnect 只允许一次 release。Response 未交付前由 handler 持有 lease；成功交付后所有权转给 downstream stream close chain。

**关闭与状态映射**：

| 场景 | downstream | upstream/Call/Response | permit |
|---|---|---|---|
| success + 正常 EOF | 正常 response/stream close | close chain 一次 | 恰好一次 |
| 上游非 2xx/empty body/异常 | 既有上游状态或 502 | 返回前关闭 | 恰好一次 |
| queue 满 | 429 固定响应 | 尚未创建上游 | 未获得，不释放 |
| admission 等待超时/停止 | 503 | 取消未启动工作 | queue/upstream 各按所有权一次 |
| 两次尝试仍 timeout、流预算超时 | 504 | cancel+close | 恰好一次 |
| session cancel/server stop | 明确取消终态 | cancel+close，停止接收新任务 | 恰好一次 |
| client disconnect | 关闭 downstream；无法交付时不伪造已送达状态 | stream close 触发 Call cancel+Response close | 恰好一次 |

`UpstreamExchange` 同时持有 Call/Response，避免只有 Response 时无法取消慢流。close chain 的 close/cancel/permit release 在 finally 执行；stream wrapper 的 close 幂等。client disconnect 通过 NanoHTTPD 对 response/stream 的关闭传播，不把“读上游发生 broken pipe”误当成完整客户端检测。

**冻结语义**：仍为幂等 GET 最多两次，每次专用 client `callTimeout=2s`；4.5s 流预算的起点保持当前 response stream 创建时， admission 是新增前置阶段，不偷改原预算起点或缩短数值。固定源对比记录两次尝试、状态映射和时序常量。

**必须测试**：`ProxyAdmissionStressTest` 用确定性 fake clock/latches 压 success/error/timeout/cancel/client-disconnect，断言 running≤max、queued≤max、每请求 releaseCount==1、429/503/504、上下游恰好关闭；`RemoteServerProxyContractTest` 做 localhost/fake transport 集成，并固定源差分 2 次/2s/4.5s。Android NanoHTTPD socket/client-abort 集成单列，不用 JVM 结果冒充实机 socket 证据。

**Revert 边界**：`git revert C04` 只移除 admission 与关闭协调，不改变 C02 store 或 C05 算法；不允许顺带调整容量/timeout 形成另一个优化提交。

### C05 — P0-M3U8-ALG：线性元数据，独立算法差分

**代码边界（拟）**：仅 `M3U8` 净化/结构校验及测试 oracle；不做后台化，不合并外层 resolve/proxy pass，不改公开 outcome 合约。

**线性化方案**：

1. 在 buckets/dominant 确定后，一次正向扫描计算 `segmentIndex`、`candidate[]`、`previousSegment[]`、`discontinuitySincePreviousSegment[]`。候选 run 的 opening 由前一候选的 opening 与当前块间 DISCONTINUITY 递推，或等价为每个 run 只判定一次块首；每个 segment O(1) 查询，删除 `hasOpeningDiscontinuity` 的逐候选回扫。
2. 同一次元数据扫描记录每个 segment 所属 EXTINF/BYTERANGE/PDT/普通注释边界，使 `markSegmentRemoved` 按预计算范围 tombstone，不反复跨过已删除候选。KEY/MAP/DISCONTINUITY 仍是硬边界。
3. finalize 前反向计算 `nextMeaningful`，正向计算 surviving-segment-before/after、next KEY/ENDLIST/segment；orphan KEY、superseded KEY、orphan DISCONTINUITY 均基于这些元数据，不重复扫描前缀/后缀。
4. `isValidMediaPlaylist` 先做一次正向结构扫描和必要反向索引，再用 O(N) 元数据校验 KEY/DISCONTINUITY；循环内禁止 `lines.toArray(new String[0])`，禁止每个 DISCONTINUITY 重扫 before/after。最终 join 一次。
5. 这里的 O(N) 指固定结构元数据与校验；不声称任意用户正则的 regex 匹配也具有线性复杂度。

**差分证据**：

- 测试专用 `LegacyM3U8Oracle` 固定复制 C05 前算法，仅供 JVM 差分，生产无 legacy fallback。现有样本、真实 capture、 seeded/property samples 与新增对抗样本逐个比较 `content/mode/adCount/error`；`costMs` 只断言非负，不做时序等值。
- content 非 null 时逐字节比较；content==null 时同时比较 outcome 语义和调用方 effective-content（原始输入）逐字节透传。
- 覆盖 null/empty、CRLF/混合换行、KEY/MAP/BYTERANGE、非法 EXTINF/ENDLIST/DISCONTINUITY、双 CDN、少数派多 segment run、2 MiB 恰等值与 +1 边界、非法配置 regex。
- 对实现插桩计数，证明结构校验无 toArray、before/after 查询 O(1)，opening/run 元数据只预计算一次；大 D 样本只做复杂度回归，不宣称设备性能提升。

**必须执行**：至少 `./gradlew :app:testArmeabiGenericNormalLiteDebugUnitTest --tests com.github.tvbox.osc.util.M3U8Test`，并保存 XML/HTML 与实际退出码。

**Revert 边界**：`git revert C05` 只恢复算法；C13a/C13b 必须先 revert。测试 oracle 与实现同提交，revert 后由原有 M3U8Test 和差分 golden 验证。

### C06 — P0-RESOURCE-CLOSE：有界、幂等、线程归属明确

**代码边界（拟）**：`IjkPlayer`、`SurfaceRenderView`、`Global`、`JsSpider`、`JsLoader.clear` 和纯 Java close-core；不引入“IJK 新建前等待旧 release”的 P2 策略。

**IJK/Surface**：

- `release()` 先 CAS ACTIVE→CLOSING，捕获 `final player`，立即解绑 listeners 并使本实例后续调用无效；同一 player 的重复 release 返回 ALREADY_CLOSING/CLOSED，不重复 native close。
- 专用单 consumer、固定容量 release queue 按提交顺序调用 `player.release()`；不再每次匿名 new Thread，也不使用 CallerRunsPolicy 在 UI 上执行 native release。
- 饱和契约必须显式：`offer` 返回 QUEUE_FULL，资源所有权仍留在该 close handle，不静默丢弃、不虚报 CLOSED；由已有生命周期调度器保留每 player 至多一个重试任务，队列腾出后重试，最终关闭才到 CLOSED。测试饱和、重试、关闭顺序和线程数；不得通过无限扩容或无限新建等待线程“修复”饱和。
- P0 不要求新 decoder 等待旧 release，release queue 的完成 future 不得被 `initPlayer`/UI 起播路径同步等待。
- `SurfaceRenderView.surfaceDestroyed` 在主线程按 captured player identity `setDisplay(null)` 并 detach；`release()` 同样 detach，stale destroyed 不得 detach 新 player。

**Global/JsSpider**：

- `Global` 与 `JsSpider` 共有一个 close coordinator 和 owning-single-thread 身份；close CAS 后拒绝新 timer/network/JS 工作，精确取消本 runtime 登记的 OkHttp Calls。
- 最终关闭任务在 owning single thread 上执行：`timer.cancel/purge` → `executor.shutdown()` 拒绝新任务（当前 finalizer 已持有运行权）→ `QuickJSContext.destroy()` → executor 自然终止。即 shutdown 的线性化先于 runtime destroy，但 runtime 销毁仍发生在 owning thread，不能先 terminate executor 再从别的线程 destroy。
- 已入队网络/timer callback 在提交前和 owning thread 执行前各检查 closed/generation；Response 结构化关闭，stale 结果丢弃，held JSFunction 在 owning thread 释放。
- `JsSpider.destroy` 幂等，不再先 `shutdownNow` 后跨线程 destroy ctx；`JsLoader.clear` 对 snapshot 中每个 spider 先 cancel/destroy 再清 map，不能只清引用。interrupt 仍不承诺停止任意 JS/native。

**必须测试**：`BoundedCloseQueueTest` 验证有界、FIFO、饱和不丢所有权、重复 close、无线程膨胀；`SurfaceAttachmentContractTest` 验证 destroyed detach/stale identity；`GlobalCloseTest` 用 fake timer/executor/runtime/Call 验证顺序、网络取消、Response 关闭、stale 丢弃及 owning thread。真实 native decoder/Surface 残留仅可由外部 UAT 判断，headless 不作此结论。

**Revert 边界**：`git revert C06` 整体回滚资源所有权提交；不与 C03a factory、C03b Guard 或 P2 等待策略混合。

### C07 — P0-DEP：`ConfigProvider` 解除配置核心→Activity

**代码边界（拟）**：`core/config/ConfigProvider`、Android Resources adapter、App composition root、`ApiConfig`；不做 UI 重构。

```java
public interface ConfigProvider {
  String defaultSource(); // 非空或抛出明确初始化异常；无 Context/Activity 类型
}
```

- `App.onCreate` 在任何 `ApiConfig.get()` 前注入 `ResourceConfigProvider(applicationResources)`；`ApiConfig` 只调用 `configProvider.defaultSource()`。
- 删除 `ApiConfig import/use HomeActivity`；HomeActivity 可继续单向调用 ApiConfig。未初始化 provider 时 fail-fast 为明确配置装配错误，不能退回 HomeActivity。
- 成功 parse/reload 时，同一 revision 同时发布原始配置和 C01 的不可变 parser snapshot；失败保留旧 revision。
- C01/C02 core 的禁止 import 清单加入自动依赖门禁：`android.app.Activity`、`androidx.fragment.app.Fragment`、`android.view`、`com.github.tvbox.osc.ui` 以及外围 adapter package。

**必须测试**：`DependencyDirectionTest`/Gradle source check 断言 ApiConfig 无 HomeActivity、core 无 Android/UI import、依赖图无 `api ↔ ui` 环；`ConfigProviderTest` 覆盖默认 source、未初始化失败和 reload 原子发布。构建 normal full/lite 验证 composition root。

**Revert 边界**：`git revert C07` 只回滚默认 source 注入；若保留 C01/C02，其 core 依赖门禁仍必须通过。

## 4. P0-OBS：独立 instrumentation commit

### C08 — 真实首帧、origin 与 `elapsedRealtime`

**前置条件**：C01–C07 的证据均通过。本提交只增加/整理测量，不修改 buffer、Guard 恢复时机或播放 fallback。

**入口与 origin**：

- Detail 的明确播放按钮、缩略图和选集点击在调用 `jumpToPlay` 前记录 `DETAIL_CLICK`，生成 `originAtMs` 并沿 Intent/Fragment 参数传到播放 generation。
- Detail 数据就绪后自动 `jumpToPlay` 只记录 `AUTO_PREVIEW_START`；不能因都调用 `jumpToPlay` 而混为点击。切集/重试沿用原 origin 或定义明确的新事件，不重复伪造 DETAIL_CLICK。
- 非 Detail 入口使用显式 UNKNOWN/对应 origin，不借 DETAIL_CLICK 填充。

**统一事件**：

```text
PlaybackTiming {
  generation, origin, originAtElapsedMs,
  sourceReadyAtMs?, preparedAtMs?, playbackStartedAtMs?, renderedFirstFrameAtMs?
}
```

- Android clock adapter 唯一调用 `SystemClock.elapsedRealtime()`；core 以 fake monotonic clock 测试，持续时长不由 `System.currentTimeMillis()` 计算。
- `SOURCE_READY`：当前 generation 的可交付 source result 被接受；`PREPARED`：player onPrepared；`PLAYBACK_STARTED`：当前 generation 的 start 被实际分派（只是 start 阶段，不是 rendered/liveness 的替代）；`RENDERED_FIRST_FRAME`：只来自 C03b 的真实 rendering-info。
- Exo 仅 `onRenderedFirstFrame`；IJK/Android 仅真实 rendering-info。Watchdog 的 STATE_PLAYING/position>0 只发 liveness/stall 事件，不产生 RENDERED_FIRST_FRAME。
- 每个阶段事件同时带 `atElapsedMs` 和相对 origin 的非负 delta；stale/重复首帧不覆盖第一次时间。Trace 不包含 headers 敏感值或 target query。
- 既有 `PLAYER_BUFFERING_START/END` 名称、次数和 `durationMs` 保留，duration 改用同一单调时钟；debug Trace 配置不作为 release 性能对照的混用借口。

**必须测试**：`PlaybackTimingTest` 用 fake clock 区分 DETAIL_CLICK/AUTO_PREVIEW_START、乱序/重复/stale 事件、origin 关联与阶段 delta；`RealFirstFrameContractTest` 分别模拟 Exo READY 与 onRenderedFirstFrame、IJK/Android rendering-info、Watchdog playing/position；`BufferingTraceRegressionTest` 固定计数和 durationMs。

**Revert 边界**：`git revert C08` 只移除 instrumentation，Guard 的真实首帧正确性仍由 C03b 保留，不能因撤回测量重新使用 liveness 恢复资源。

## 5. P1 实施设计与独立 commit/revert

### C09 — P1-FIXURL：异步 resolve，保留 5s/fallback/cache

- 用 `ExtendResolver.resolve(requestToken, extend, callback)` 替代 detail/getPlay 点击路径上的 `future.get(5s)`；HTTP/local-file 读取、JSON minify 在后台执行，callback 经 C02 generation gate 后继续原流程。
- cache hit 直接交付同值；miss 的总体 deadline 仍为 5s，timeout/error/empty 的 fallback 仍是原 extend；只有现有成功条件满足才 minify/cache，MD5 key 语义不变。
- resolver 自有 exact future/Call，timeout/cancel 在 finally 取消；stale 请求可清理自己但不能取消同 key 的其他请求或覆盖新 generation。
- `ExtendResolverTest` 覆盖 cache hit/miss、5s 假时钟、timeout/error/empty fallback、local/HTTP、minify、A→B stale，以及点击路径无 `Future.get`/同步网络等待。

**Revert**：`git revert C09` 仅恢复 FIXURL 调用方式；不改 C01 的请求隔离或 M3U8 timeout。

### C10 — P1-PY-LAZY：首个实际 `.py` Spider 才初始化 Chaquopy

- python flavor 的 `pyLoader` 构造只保存 Application/轻量状态，不调用 `PythonLoader.setApplication`；`PythonLoader.setApplication` 拆成轻量配置与同步、线程安全的 `ensureStarted()`。
- 仅在 `getCSP/getPyCSP/proxyInvoke` 确认实际 `.py` 且需要创建首个 Spider 时调用 `ensureStarted()`；cache hit 不重复初始化，normal flavor stub 行为和日志路径不变。
- 初始化失败按现有 SpiderNull/error 语义返回，不在 App 冷启动提前初始化，也不改变 PythonSpider 的现有 10s 初始化语义。
- `PythonLazyInitTest` 验证构造/config reload/normal getCSP 非 py 均为零初始化、并发首个 `.py` 只初始化一次、失败不重入失控；python full/lite 构建均必须执行，normal full/lite 构建证明未回归。

**Revert**：`git revert C10` 只恢复 Python 初始化时机；不把它描述为已测得冷启动提升。

### C11 — P1-HISTORY：有序后台写入，完成后 read-your-write 刷新

- `HistoryRepository` 用单一有序 writer 串行化 insert/delete/read-after-write；点击时提交不可变输入快照，Gson 序列化、DAO read/insert 均在 writer 上。
- `insertVodRecord` 返回带 sequence 的 completion；DAO 成功后才发送 `TYPE_HISTORY_REFRESH`。历史刷新查询提交到同一 writer 的该 sequence 之后，保证读到刚写入值，不通过 sleep 等竞态。
- 写失败返回显式 error，不发虚假的成功刷新；UI 不等待 writer。进程死亡前未完成写入只记为持久性边界，不宣称已落盘。
- `HistoryRepositoryTest` 用 fake DAO/controlled queue 验证点击路径无 DAO、A/B 写入顺序、read-your-write、失败后刷新行为和最新记录顺序；Room instrumentation 另验证真实 DAO。

**Revert**：`git revert C11` 只回滚历史写入调度，不触碰收藏/搜索历史或 UI 结构。

### C12 — P1-SUBTITLE：load generation、实例 cache key、后台落盘

- 将 `DefaultSubtitleEngine.playSubtitleCacheKey` 从 static 改为实例字段，并在每次 load 捕获 `{playbackGeneration, subtitleLoadId, cacheKey, path}`；set/reset/destroy 使旧 loadId stale。
- loader callback 在解析、start/render、CacheManager.save 前分别检查 token；A 的字幕不能覆盖 B 的 view/cache，即使两者 URL 相同或 path 相同。
- 远程下载、临时文件写入与 CacheManager.save 移入后台；先写临时文件并原子 rename，再更新 cache key。stale 临时文件由拥有者清理，不得删除新 load 的文件。
- Activity/Fragment 手动选字幕也分配新 subtitleLoadId并绑定当前 playback generation；保留现有字幕格式、延时和内部轨行为，不增加额外延迟策略。
- `SubtitleLoadGenerationTest` 覆盖 A→B 晚 callback、同 URL/不同 URL、实例隔离、cache key、后台写盘、rename、stale 清理和 destroy；`SubtitleCacheIntegrationTest` 验证 read-after-write 与既有缓存命中。

**Revert**：`git revert C12` 只回滚字幕加载所有权，不回滚 C02 播放 generation。

### C13a — P1-M3U8-PREP-BACKGROUND：转换和 debug dump 离开关键 UI 路径

- 在 C05 差分保护不变的前提下，将 fetch 后的 purify、resolve/proxy 转换和 `PlaybackTrace.dumpPlaylist` 放入当前 playback generation 自有的 bounded preparation worker；UI callback 只接收 immutable prepared entry。
- worker 饱和/取消有显式结果，stale generation 在入队、计算后 put、UI start 前均丢弃；不会用无界线程替代计算。
- debug dump 保持 debug-only、64 KiB/20 文件和 release 不落盘；本项不实施 P2 的截断前分配优化，也不改 `PurifyOutcome`。
- `M3U8PreparationAsyncTest` 证明关键 UI 线程不执行转换/dump、输出与同步路径一致、A→B stale 不 put/start、worker 有界。

**Revert**：先 revert C13b，再 `git revert C13a`；与 C05 算法修复完全不同提交。

### C13b — P1-M3U8-PREP-SINGLE-PASS：仅合并外层重复 resolve/proxy

- 新增内部 `resolveAndProxySegments(base, content, mapper)`，一次 split/scan/join 同时完成当前外层 `resolveAll` 后的 `proxySegments`；保留公开两个 API 和 `purifyDetailed` 内部行为。
- 本项只合并 `proxyContent = resolveAll(...); proxyContent = proxySegments(...)` 两个外层 pass，不夹带 C05 算法变化，也不实施额外正则/缓存优化。
- 对 content==null 原文、非 null purified content、CRLF、KEY/MAP/BYTERANGE、非法 URI fallback、签名 URL 和 opaque target map 做旧串行调用 vs 新单 pass 逐字节/逐 entry 差分。

**Revert**：`git revert C13b` 可独立回到 C13a 的后台双 pass，无需回滚后台化或 C05。

## 6. 测试与覆盖矩阵

### 6.1 Headless 必过矩阵

| 验收主题 | JVM/主机集成测试 | 必证事实 | 当前 |
|---|---|---|---|
| Parser A/B 与终态 | `ParserSessionTest`、`SourcePlaySessionContractTest` | 精确 Call/future、deadline、唯一终态、幂等 close、Response 全路径关闭、stale/reload | NOT_RUN |
| Activity/Fragment generation | `PlaybackSessionTest` 两 host 参数化、`PlaylistEntryStoreRaceTest` | Thunder/WebView/parser/m3u8/UI 晚回调不复活/不起播/不覆盖；原子 entry/header | NOT_RUN |
| Exo 网络 | `ExoNetworkIsolationTest` + adapter contract | A→B→C UA/headers/proxy、caller map、共享 pool/dispatcher、独立 factory | NOT_RUN |
| Guard | `PreparingGuardCoreTest`、`PlaybackWatchdogContractTest` | active preparing IDs、stale 事件、最后离开/真实首帧恢复、liveness 非首帧 | NOT_RUN |
| Proxy 背压 | `ProxyAdmissionStressTest`、`RemoteServerProxyContractTest` | running/queue 上限、exactly-once、429/503/504、双端关闭、2 次/2s/4.5s | NOT_RUN |
| M3U8 线性算法 | `M3U8Test` + test-only legacy oracle + metadata counters | 全 outcome/byte 差分、2 MiB、CRLF/KEY/MAP/BYTERANGE、无 D×N 校验 | NOT_RUN |
| Resource close | `BoundedCloseQueueTest`、`SurfaceAttachmentContractTest`、`GlobalCloseTest` | 有界 FIFO、幂等、detach、owning thread timer→executor shutdown→runtime、stale | NOT_RUN |
| 依赖方向 | `DependencyDirectionTest`、`ConfigProviderTest` | 无 ApiConfig→HomeActivity、core 无 Activity/Fragment、无环 | NOT_RUN |
| OBS | `PlaybackTimingTest`、`RealFirstFrameContractTest`、`BufferingTraceRegressionTest` | origin、elapsedRealtime、真实首帧、buffering 兼容 | NOT_RUN |
| P1 FIXURL | `ExtendResolverTest` | 无点击同步等待、5s/fallback/cache/stale | NOT_RUN |
| P1 Python | `PythonLazyInitTest` | 首个实际 .py 一次初始化、normal 不变 | NOT_RUN |
| P1 History | `HistoryRepositoryTest` + fake/真实 DAO 分层 | 有序、后台、read-your-write 后刷新 | NOT_RUN |
| P1 Subtitle | `SubtitleLoadGenerationTest`、`SubtitleCacheIntegrationTest` | generation/cache key/后台原子落盘/stale 清理 | NOT_RUN |
| P1 M3U8 prep | `M3U8PreparationAsyncTest`、单 pass 差分（并纳入 M3U8Test） | UI 路径卸载、dump 限制、输出一致、独立 revert | NOT_RUN |

### 6.2 必补竞态与负路径

- cancel 与 Call register、success 与 timeout、close 与 terminal callback、config reload 与 loadHtml 四类线性化竞态。
- A 成功后晚到 error、A timeout 后晚到 success、重复 cancel/close、B destroy 后 A first-frame。
- Response body null、body.string/read 异常、JSON parse 异常、非 2xx、client disconnect 在 headers 前/stream 中途。
- store put/remove/read 同发，A remove 不得删 B；相同 episode 重播也必须靠 entryVersion 区分。
- 调用方 headers 在 factory 构造后被恶意修改，snapshot 不受影响；Cookie/Referer 不出现在 URL、log、exception。
- 2 MiB 恰等值和 +1；大量 DISCONTINUITY、长候选 run、连续 tombstone、孤立 KEY/MAP。
- close queue 饱和、重复 surfaceDestroyed、网络 callback 与 runtime destroy 同发。

## 7. 构建/命令矩阵与报告路径

以下为**计划执行命令，当前全部 NOT_RUN**。每项实现提交记录真实工作树 SHA、命令原文、开始/结束时间、退出码；不能只复制本文命令作为成功证据。

### 7.1 强制 JVM 与共享播放构建

```bash
./gradlew :app:testArmeabiGenericNormalLiteDebugUnitTest --tests com.github.tvbox.osc.util.M3U8Test
./gradlew :app:testArmeabiGenericNormalLiteDebugUnitTest
./gradlew :app:assembleArmeabiGenericNormalLiteDebug
./gradlew :app:assembleArmeabiGenericNormalFullDebug
```

- M3U8Test 必须包含 stale-session/header/线性转换差分；其他 core 测试可以运行整个 variant unitTest，并另在账本列出各 `--tests` 精确命令。
- 标准报告拟核对：`app/build/test-results/testArmeabiGenericNormalLiteDebugUnitTest/` 与 `app/build/reports/tests/testArmeabiGenericNormalLiteDebugUnitTest/`。以实际 Gradle 输出为准，路径不存在则记失败/缺失，不能手写报告。

### 7.2 player/native 与 Python 条件矩阵

| 改动 | 追加构建（计划） | 当前 |
|---|---|---|
| C03a/C03b/C06 等 player/native 接触面 | `:app:assembleArm64GenericNormalLiteDebug`、`:app:assembleArm64GenericNormalFullDebug` | NOT_RUN |
| C10 python 接触面 | `:app:assembleArmeabiGenericPythonLiteDebug`、`:app:assembleArmeabiGenericPythonFullDebug` | NOT_RUN |
| 共享播放最终回归 | 上述 Armeabi normal full/lite + 条件 Arm64 normal full/lite | NOT_RUN |
| Android adapter instrumentation（有 emulator/device 时） | 对应 `connected<Variant>DebugAndroidTest`；无设备明确 NOT_RUN，不替代主机集成测试 | NOT_RUN |

每次 release 性能对比必须另选同一 release variant/flavor、同设备、同源样本、网络、数据集、R8 与 Trace profiling 配置。默认 debug 只作诊断，不与 release 比性能。

### 7.3 commit/revert 验证

每个 Cxx 在其实现完成时记录：

```text
commit=<真实 SHA>
parent=<真实 parent SHA>
forward_tests=<命令/退出码/报告>
revert_check=<在该 commit 的临时 worktree 执行 git revert <commit> 的结果>
revert_tests=<回到 parent 后的既有回归命令/结果>
integrated_dependents=<需先 revert 的后续 Cxx>
```

独立性指实现、测试和行为回滚边界独立；不虚假保证在未来任意冲突树上都能无冲突 revert。每个提交节点必须能 revert 自身回到 parent；集成树按依赖反向 revert。C03a/C03b、C05/C13a/C13b、C13a/C13b 的边界必须单独演示。

## 8. 逐项证据账本（设计基线）

状态定义：`EXISTING`=存量完整能力；`PARTIAL`=存量但不能满足本合同；`NOT_APPLICABLE`=本合同明确不适用；`PLANNED`=本文新增设计，尚未实现。所有测试/构建/UAT 均为 `NOT_RUN`，commit/revert 均为 `NOT_CREATED`。

| TASK 项 | 基线/静态代码证据 | 本次新增交付边界 | 验证与状态 |
|---|---|---|---|
| P0-PARSER | `JsonParallel.java` 静态 client/executor/futures、共享 cancelAll、take 无 deadline；`SuperParse.java` 静态配置；`SourceViewModel.getPlay` 嵌套 future | C01 core+adapter+快照+双链路精确关闭 | PLANNED；测试/构建 NOT_RUN；C01/revert NOT_CREATED |
| P0-PLAY-SESSION | `PlayActivity`/`PlayFragment` 回调读取可变 playSessionId；`RemoteServer.putM3u8Session` 无条件 put，segment 只转 Range/UA | C02 generation registry、原子 entry、opaque target、双 UI 全门禁 | PLANNED；NOT_RUN/NOT_CREATED |
| P0-EXO-GUARD（factory） | `ExoMediaSourceHelper` 改共享 factory/反射 UA/remove+修改调用方 map，proxy 替换共享 factory | C03a 每播放 factory，共享 client/pool | PLANNED；NOT_RUN/NOT_CREATED |
| P0-EXO-GUARD（Guard） | `PlaybackResourceGuard` 全局 boolean；Watchdog playing/position 调 markFirstFrame | C03b preparing IDs 与真实 rendering 恢复 | PLANNED；NOT_RUN/NOT_CREATED |
| P0-PROXY-BOUND | `RemoteServer.proxyM3u8Segment` 同步 execute，无应用级 running/queue 上限 | C04 两级 admission、lease、close chain、429/503/504 | PLANNED；NOT_RUN/NOT_CREATED；2s/4.5s 冻结 |
| P0-M3U8-ALG | `M3U8.hasOpeningDiscontinuity` 回扫；`isValidMediaPlaylist` 每 DISC toArray+前后扫描 | C05 预计算与 O(N) 元数据校验、test-only legacy oracle | PLANNED；NOT_RUN/NOT_CREATED |
| P0-RESOURCE-CLOSE | `IjkPlayer.release` 匿名 Thread；Surface destroyed 未 detach；Global Timer/网络/runtime 无统一关闭 | C06 有界关闭、Surface detach、owning-thread Global close | PLANNED；NOT_RUN/NOT_CREATED；不宣称 decoder 泄漏修复 |
| P0-DEP | `ApiConfig` import HomeActivity，HomeActivity 反向调用 | C07 ConfigProvider+App 装配+依赖门禁 | PLANNED；NOT_RUN/NOT_CREATED |
| P0-OBS | PlaybackTrace/Watchdog 为 PARTIAL；Exo STATE_READY 报 rendering start，缺 DETAIL_CLICK/真实首帧统一 origin | C08 elapsedRealtime、origin、四阶段、真实首帧；保留 buffering | PLANNED；NOT_RUN/NOT_CREATED |
| P1-FIXURL | `SourceViewModel.getFixUrl` 5s future.get 同步等待 | C09 异步 resolver，5s/fallback/cache 不变 | PLANNED；NOT_RUN/NOT_CREATED |
| P1-PY-LAZY | python `pyLoader` 构造即 setApplication/start Python；normal 有 stub | C10 首个实际 .py 初始化，normal 不变 | PLANNED；python full/lite NOT_RUN |
| P1-HISTORY | `DetailActivity.insertVod` 直接 RoomDataManger.insertVodRecord 后刷新 | C11 有序 writer+完成后的 read-your-write 刷新 | PLANNED；NOT_RUN/NOT_CREATED |
| P1-SUBTITLE | `DefaultSubtitleEngine.playSubtitleCacheKey` static，load/cache 缺 generation | C12 实例 key+load generation+后台原子落盘 | PLANNED；NOT_RUN/NOT_CREATED |
| P1-M3U8-PREP | Activity/Fragment 在 callback 链中 purify/双 pass/dump | C13a 后台化；C13b 仅合并外层 resolve/proxy | PLANNED；NOT_RUN/NOT_CREATED |
| P2/B-* 与可见折中 | TASK 明确非默认 | 不实施；若未来需要另立测量+opt-in 合同 | NOT_APPLICABLE（本轮）/NOT_RUN |
| Exo cache 缩容 | 声明 512 MiB，但生产 `setDataSource` 默认 isCache=false | 不缩容、不计收益 | NOT_APPLICABLE |
| minify/ABI/flavor/RGB_565/executor/session map/Watchdog | TASK 与 build.gradle/源码可核 | 只复用或修复缺口，不重复包装新增收益 | EXISTING 或 PARTIAL，按上表逐项判断 |

最终实施报告必须在本表追加每个真实 Cxx SHA、revert SHA/结果、命令、退出码、XML/HTML/APK/Trace 路径；任何未覆盖项写“未完成”，不能用“建议后续优化”代替。

## 9. 真机 UAT 外部门禁（当前 NOT_RUN）

设备与稳定源可用时才执行：

1. 固定设备、release variant/flavor、源样本、数据集、网络和 cold/warm 条件；对照/方案使用相同 R8 与 Trace profiling 配置。
2. 每方案至少 10 次起播，保存 DETAIL_CLICK/AUTO_PREVIEW_START→source-ready→prepared→playback-started→真实 rendered-first-frame 的原始值，报告中位数/P95；不足 10 次不发布分位结论。
3. 至少 30 次进出/切集生命周期，保留 PlaybackTrace、logcat、dumpsys；记录 crash/ANR、decoder/Surface/WebView 残留、PSS Java/native/graphics、线程、cache bytes、BUFFERING 次数和累计 durationMs。
4. 记录 APK 总大小与 dex/native/resource/assets、冷启动 `am start -W TotalTime`。ADB/Profiler/Perfetto/Trace 文件逐项给真实路径；未做就写 NOT_RUN。
5. 不用 headless fake clock 结果填充真机毫秒，不用静态推断宣称卡顿、decoder 泄漏、OOM 已复现或已修复。

## 10. 完成定义

只有同时满足以下条件，才能把对应条目从 PLANNED 改为 COMPLETE：

- 该项独立 commit 中存在实现与测试，依赖方向、单一事实源、显式失败/取消/幂等契约均有可检查证据。
- 必过 JVM/主机集成测试和相应 variant 构建真实成功，报告路径可读；该项 revert 验证有记录。
- Activity/Fragment、Exo factory/Guard、M3U8 算法/后台化/单 pass 的指定边界未被混合。
- 固定值与透传/首帧/非目标契约未改变，敏感 header 未泄露。
- 账本、覆盖矩阵、真实命令/结果已更新；未执行项保留 NOT_RUN，未覆盖项明确“未完成”。

本文本身只完成设计与计划，不满足上述任何实现完成条件，也不产生性能收益结论。

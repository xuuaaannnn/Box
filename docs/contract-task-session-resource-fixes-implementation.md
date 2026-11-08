# contract-task-session-resource-fixes 实施与证据账本

> 权威基线：`TASK.md`；架构：`docs/contract-task-session-resource-fixes-design.md`。
>
> **当前状态：HEADLESS_GREEN / PARTIAL_DELIVERY，整项合同尚未完成。** 合并后的对抗测试与新增回归在同一工作树中为 **30 suites / 136 tests / 0 failures / 0 errors / 0 skipped**，其中 `M3U8Test` **49/49**。四个 normal debug variant 均构建成功。Python full/lite 仍为 `FAILED_ENVIRONMENT`；C01–C13b 独立 commit/revert 为 `NOT_CREATED/NOT_RUN`；真机测量与 UAT 为 `NOT_RUN`。

## 1. 证据口径与对抗测试合并

- `IMPLEMENTED_HEADLESS`：生产实现存在，且当前工作树的 JVM/构建命令真实通过；不表示真机性能或兼容性结论。
- `PARTIAL`：仍有明确的构建、提交或外部门禁，不写成完成。
- `EXISTING` / `NOT_APPLICABLE`：基线已有或本轮明确不做，不重复包装为新增收益。
- `NOT_RUN` / `NOT_CREATED`：未执行/未创建，不用建议或静态推断替代证据。
- 三个已删除的对抗 worktree 的报告不能伪称仍可直接读取。本轮从保留的 JSONL tool-call transcript 恢复其 test write/edit，合并去重后放入当前 `app/src/test`。分支旧计数 **92/98/107 不相加**。
- 合并后的首次真实运行：`logs/adversarial-baseline-unit-tests.log`，**127 tests / 22 failures**。该红灯基线覆盖 token 复用、M3U8 差分、preparation close、字幕 rename、Parser clock、proxy close 唤醒、Guard 重入、close/QuickJS 故障、伪首帧与空 catch。
- 修复后增加生产 proxy engine 集成、Quick Search history、纯音频事件平面和 trigger-link 回归，最终为 **136 tests**。早期 85/85、41/41 仅是新增对抗用例前的旧基线，不再作为最终证据。

## 2. TASK 逐项覆盖矩阵

所有代码归属仍按 C01–C13b 划分，但当前处于同一未提交工作树；全局 `commit=NOT_CREATED`、`revert_check=NOT_RUN`，原因见第 5 节。

| TASK 项 | 当前生产代码与测试 | 真实结果与剩余边界 | 状态 |
|---|---|---|---|
| C01 / P0-PARSER | `core/parser/*`、`JsonParallel`、`SuperParse`、`SourceViewModel`；`ParserSessionTest`、`ParserSessionAdversarialTest`、`ParserSessionDependencyFaultTest` | 并发 A/B、success/error/timeout/cancel、精确 Call/future、总体 deadline、唯一终态、Response close、reload retire 全绿；`ParserSession.readClock` 使终态/清理由观测 clock 故障解耦；无共享 `dispatcher().cancelAll()` | `IMPLEMENTED_HEADLESS` |
| C02 / P0-PLAY-SESSION | `PlaybackGeneration`、`PlaybackSessionRegistry`、`PlaylistEntry`、`HeaderSnapshot`、双 UI、`RemoteServer`；`PlaybackSessionTest`、`PlaybackSessionAdversarialTest`、store race/UI tests | registry 在 activate 原子预留 opaque token，并永久保留 tombstone；entry 校验 owner+sequence+token；Activity/Fragment 同 core。`PlaybackTrace.begin` 每次生成新 play ID，`PlaybackTriggerTimeline.link` 仅共享点击 origin，避免 trace ID 复用撞 generation tombstone | `IMPLEMENTED_HEADLESS` |
| C03a / P0-EXO-FACTORY | `ExoNetworkSnapshot`、`ExoMediaSourceHelper`、`ExoMediaPlayer`；`ExoNetworkIsolationTest` | A(headers)→B(empty)→C(proxy)、调用方 map 不变、独立 factory/共享底层传输语义通过；未缩 Exo 默认 buffer/probe/cache，生产默认 `isCache=false` 未改 | `IMPLEMENTED_HEADLESS`；真机 Exo header UAT `NOT_RUN` |
| C03b / P0-EXO-GUARD | `PreparingGuardCore`、`PlaybackResourceGuard`、`PlaybackWatchdog`、`BaseVideoView`；`PreparingGuardCoreTest`、Watchdog tests | desired active IDs 与 applied effect 分离，串行可重入 reconcile；stale leave/首帧不恢复新 ID；最后离开才恢复。真实首帧立即恢复，不扩成整个播放限流 | `IMPLEMENTED_HEADLESS` |
| C04 / P0-PROXY-BOUND | `ProxyAdmissionController`、新增 `server/M3u8ProxyEngine`、`RemoteServer` OkHttp/NanoHTTPD thin adapter；`ProxyAdmissionStressTest`、`ProxyAdmissionBoundaryTest`、`M3u8ProxyEngineIntegrationTest` | lock/condition 有界准入，close signalAll 唤醒 queued owner；running/queued 上限与 permit exactly-once 通过。生产 engine 的 success/error/timeout/cancel/client-disconnect、429/503/504、Response/Call/stream close、close-fault、重试与 4500/4501ms 边界均执行。保留 2 次、2s client、4.5s、8+8/250ms | `IMPLEMENTED_HEADLESS`；真实 socket/NanoHTTPD 网络 UAT `NOT_RUN` |
| C05 / P0-M3U8-ALG | `M3U8.java`；`M3U8Test`、`LegacyM3U8Oracle` | 49/49；旧新逐 outcome/byte 差分覆盖 comment/MAP/KEY/CRLF/BYTERANGE/PDT、null、非法结构、2 MiB B−1/B/B+1。KEY orphan/superseded 改为精确 skip/break 反向状态元数据；candidate 用 deletion cursor，不再反复回扫 tombstone；validator 预计算后 O(N)，无每 DISC `toArray` | `IMPLEMENTED_HEADLESS`；算法与 C13 后台/单 pass 代码边界独立，但无独立 commit |
| C06 / P0-RESOURCE-CLOSE | `BoundedCloseQueue`、`JsResourceLifecycle`、IJK/Surface/Global/JsLoader/JsSpider/SpiderJS；resource tests | action 与 diagnostic listener 异常隔离并继续 FIFO drain；CloseHandle 保留原始/diagnostic error；QuickJS timer/purge→executor→runtime 各阶段故障仍全执行并聚合 suppressed error；owning-thread 顺序、Surface detach、精确 Call cancel 全绿 | `IMPLEMENTED_HEADLESS`；native decoder/QuickJS 真机残留 `NOT_RUN`；IJK 新建前等待未实施 |
| C07 / P0-DEP | `ApiConfig` Application Resources；`core/**`；`DependencyDirectionTest`、`LoaderDependencyContractTest` | 无 `ApiConfig→HomeActivity`；新 core 无 Android/AndroidX/UI import、无 Java record/sealed；未做大 UI 重构 | `IMPLEMENTED_HEADLESS` |
| C08 / P0-OBS | `PlaybackTriggerTimeline`、`PlaybackTrace`、`PlaybackWatchdog`、Detail/Play、player callbacks；timeline/OBS/Watchdog tests | DETAIL_CLICK 与 AUTO_PREVIEW_START、elapsedRealtime/origin、source-ready/prepared/start/rendered-first-frame、buffering duration 保留。Exo 仅 `onRenderedFirstFrame`；IJK/Android 删除 onPrepared 伪造 rendering-info。纯音频使用独立 `onAudioPlaybackStarted` 只恢复 preparing/liveness，不发 `PLAYER_FIRST_FRAME` 或 first-frame EventBus | `IMPLEMENTED_HEADLESS`；真机首帧分位数 `NOT_RUN` |
| C09 / P1-FIXURL | `FixUrlResolver`、`SourceViewModel`；`FixUrlResolverTest` | 5s/fallback/cache、精确 future cancel、close stale、borrowed pool 不关闭、点击路径不 `future.get(5s)` 全绿；未改 timeout 数值 | `IMPLEMENTED_HEADLESS` |
| C10 / P1-PY-LAZY | `LazyRuntime`、python `PythonLoader`/`pyLoader`；`PythonLazyInitTest` | once-on-success、并发、失败不标 started、normal 不启动的 JVM 测试通过；Python APK 在依赖生成阶段失败，未进入可宣称的完整编译/打包闭环 | `PARTIAL / FAILED_ENVIRONMENT` |
| C11 / P1-HISTORY | `HistoryRepository`、`RoomDataManger.snapshotVodInfo`、`DetailActivity.HistorySnapshot`；`HistoryRepositoryTest`、`DetailActivityHistoryContractTest` | 单 writer 有序后台写、成功后刷新、read-your-write；Quick Search A/B 每次 submit 携带当次不可变 sourceKey，长期 writer 不再捕获首次 key。真实 Room instrumentation `NOT_RUN` | `IMPLEMENTED_HEADLESS` |
| C12 / P1-SUBTITLE | `SubtitleLoadGuard`、`SubtitleCacheWriter`、`DefaultSubtitleEngine`、`SimpleSubtitleView`、`SubtitleLoader`；`SubtitleLoadGenerationTest` | generation/token publisher 将最终 active 检查与 rename 放在同一 guard 临界区；same-target writer 串行，stale temp 条件清理；CacheManager 引用也条件发布。后台 fsync/rename、A/B stale rename 反例通过；远程字幕 URL 不再写日志 | `IMPLEMENTED_HEADLESS`；Android CacheManager/Room/真机字幕 UAT `NOT_RUN` |
| C13a / P1-M3U8-PREP-BACKGROUND | `BoundedPreparationQueue`、`PreparedPlaylist`、双 UI；`M3U8PreparationAsyncTest` | 最终 active 检查、delivered CAS、onReady 与 close 使用同一线性化边界；pre-close READY 反例均为 CLOSED；caller-thread 外执行、容量/背压/stale/error 全绿 | `IMPLEMENTED_HEADLESS` |
| C13b / P1-M3U8-PREP-SINGLE-PASS | `M3U8.resolveAndProxySegments`；保留公开双 pass API | 单 pass 与 `resolveAll`→`proxySegments` 在 null/empty/CRLF/KEY/MAP/BYTERANGE/非法结构/签名 URL 上逐字节和 target 一致；不含 C05 行为回退开关 | `IMPLEMENTED_HEADLESS` |
| P2 / B-* / 可见折中 | 未实施 Home 淘汰、IJK 新建前等待、EPG lazy、buffer/probe/cache/timeout 调参、终端搜索限流、WebView 删除 | 无参数调优或性能百分比声明 | `NOT_APPLICABLE`（本轮）/`NOT_RUN` |
| 存量优化 | minify、ABI/flavor、RGB_565、Watchdog、session map、既有 executor | 仅复用或修复所有权，不重复计新增收益 | `EXISTING` |
| Exo cache 缩容 | 生产默认未启用 cache，512 MiB 声明未缩 | 无 | `NOT_APPLICABLE` |

## 3. 真实命令、结果与报告路径

统一使用已有 `D:\Program Files\Android\Android Studio\jbr`，未升级 AGP、Gradle、Java source/target、minSdk 或 Chaquopy。

| 实际命令/检查 | 真实结果 | 证据 |
|---|---|---|
| `JAVA_HOME=... ./gradlew :app:testArmeabiGenericNormalLiteDebugUnitTest`（合并对抗后的首次运行） | exit 1；127 tests / 22 failures | `logs/adversarial-baseline-unit-tests.log` |
| 同一完整 JVM 任务（最终源码） | exit 0；`BUILD SUCCESSFUL`；30 suites / 136 tests / 0 failures / 0 errors / 0 skipped | `logs/final-consolidated-unit-tests.log`；`logs/final-consolidated-test-summary.json`；`app/build/test-results/testArmeabiGenericNormalLiteDebugUnitTest/TEST-*.xml`；`app/build/reports/tests/testArmeabiGenericNormalLiteDebugUnitTest/index.html` |
| `JAVA_HOME=... ./gradlew :app:testArmeabiGenericNormalLiteDebugUnitTest --tests com.github.tvbox.osc.util.M3U8Test` | exit 0；49/49 | `logs/final-consolidated-m3u8-test.log`；`TEST-com.github.tvbox.osc.util.M3U8Test.xml` |
| 一次调用四个任务：`assembleArmeabiGenericNormalLiteDebug`、`assembleArmeabiGenericNormalFullDebug`、`assembleArm64GenericNormalLiteDebug`、`assembleArm64GenericNormalFullDebug` | exit 0；四个 assemble 均执行；最终 `BUILD SUCCESSFUL` | `logs/final-consolidated-normal-builds.log` |
| `JAVA_HOME=... ./gradlew -I logs/chaquopy-local.init.gradle :app:assembleArmeabiGenericPythonLiteDebug :app:assembleArmeabiGenericPythonFullDebug` | exit 1；`:pyramid:generateArmeabiDebugPythonRequirements`；Python 3.14.3 下 bundled pip `six.moves` 缺失 | `logs/final-consolidated-python-builds.log`；local-only `logs/chaquopy-local.init.gradle` |
| `git diff --check` | exit 0 | 当前工具结果 |
| 空 catch / shared cancel 静态扫描 | 当前 main Java 无空 `catch {}`，无 `dispatcher().cancelAll()`；各有意抑制均有上下文注释 | 当前 grep 结果；`SourcePlaySessionContractTest` 也执行 |
| `git add ...` | 被 role scoped shell policy 拒绝，未执行 | 当前工具结果；`.they/runs/run-1794106316952/backend-engineer-16/guard-config.json` |

补充说明：`JsResourceLifecycleTest` 的故障探针保留 timer 故障并断言后续 executor/runtime 全执行；其事件记录改为捕获 helper 最终重新抛出的原始异常，避免把 outer catch 的记录顺序误当作资源关闭顺序。没有删除该故障注入或放宽资源断言。

## 4. APK 证据

以下文件当前存在，均为 debug 构建产物，不是 release A/B 或真机验证证据：

- `app/build/outputs/apk/armeabiGenericNormalLite/debug/TVBox_debug-armeabi-generic-java-lite.apk`
- `app/build/outputs/apk/armeabiGenericNormalFull/debug/TVBox_debug-armeabi-generic-java-full.apk`
- `app/build/outputs/apk/arm64GenericNormalLite/debug/TVBox_debug-arm64-generic-java-lite.apk`
- `app/build/outputs/apk/arm64GenericNormalFull/debug/TVBox_debug-arm64-generic-java-full.apk`

Python full/lite：**未生成成功，不列为交付 APK**。

## 5. 独立 commit / revert 门禁

C01、C02、C03a、C03b、C04、C05、C06、C07、C08、C09、C10、C11、C12、C13a、C13b 的代码边界按第 2 节可辨，尤其：

- Exo factory 与 preparing Guard 是不同生产文件/测试边界。
- C05 M3U8 算法与 C13a 后台化、C13b 单 pass 是不同生产单元。
- 没有恢复共享 `dispatcher().cancelAll()` 的运行时开关；回滚只能由有权限的集成者按提交执行 `git revert`。

但当前角色的 shell allowlist 只允许只读 git 命令，`git add` 被 guard 拒绝。因此：

- 每项 `commit=NOT_CREATED`
- 每项 `revert_check=NOT_RUN`
- 未直接写 `.git`、未伪造 SHA、未用 Python/subprocess 绕过权限、未创建运行时回退开关。

这项验收仍未完成。有权限的集成者必须按 TASK 顺序拆成独立提交并逐节点 revert/test；不能将本工作树描述为已完成独立 commit/revert。

## 6. 外部设备与集成门禁

- 真 NanoHTTPD socket/真实上游网络端到端：`NOT_RUN`（已执行的是 RemoteServer 所用生产 `M3u8ProxyEngine` 的 scripted-transport adapter 集成，不冒充 socket 证据）。
- Room instrumentation / Android CacheManager 真设备集成：`NOT_RUN`。
- ADB / connected instrumentation：`NOT_RUN`。
- Profiler / Perfetto / 真机 Trace：`NOT_RUN`。
- 同设备、release variant/flavor、源、网络、R8/Trace 固定配置 A/B：`NOT_RUN`。
- 每方案至少 10 次起播与中位数/P95：`NOT_RUN`。
- 至少 30 次生命周期及 logcat/dumpsys/PSS/decoder/Surface/WebView 残留：`NOT_RUN`。
- decoder 泄漏、OOM、卡顿“已复现/已修复”：**不宣称**。
- 首帧、内存、卡顿改善百分比：**无数值、不宣称**。

设备可用后必须按 `TASK.md` 的固定 release/源/网络/R8/Trace 规则独立执行外部门禁。当前 debug APK、fake clock 和 JVM 结果不能替代真机性能结论。

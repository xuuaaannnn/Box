# 含广告 m3u8 广告→正片边界黑屏 — 修复与证据报告

Contract: `contract-m3u8-ad-blackscreen` (T2) · Role: `java-specialist`

范围：只改 app 侧 Java；未改 IJK/Exo/Media3 native 或播放器内核，未引入第三方规则引擎，未新增站点专用解析器，保留 `127.0.0.1` 播放列表会话与 `/m3u8-proxy` 分片代理。

> 结论：代码、真实播放列表抓取、净化合法性和代理快速失败均有实证；**真机广告边界黑屏 ≤5s 的最终播放验收仍待设备运行**。4018ms 的本地代理超时结果不能冒充端到端播放器恢复时间。

## 1. 根因与真实样本

### 1.1 广告确为源端插入：YES

代码链：`M3U8.removeMinorityUrl()` 统计少数派 URL；`scanAd()/scan()` 处理 DISCONTINUITY 与 EXTINF 时长规则；`ApiConfig.java` 的 `hosts+regex` 经 `M3U8.isAd()` 分流到 `VideoParseRuler.addHostRegex()`，而 `ads` 仍接入 `AdBlocker`。这条链只处理源播放列表中已存在的分片，不在客户端生成广告。

2026-11-07 对原问题地址重新抓取，HTTP 证据见 `logs/postfix_live_ad_capture.log`：

- master：`https://vip.dytt-music.com/20250306/19635_ca223484/index.m3u8`，HTTP 200，97 bytes，保存为 `logs/postfix_live_ad_sample.m3u8`；
- media：`.../3000k/hls/mixed.m3u8`，HTTP 200，17888 bytes，保存为 `logs/postfix_live_ad_media_sample.m3u8`；同一原始字节副本为 `app/src/test/resources/dytt-live-ad.m3u8`；
- media SHA-256：`3d4fe818b90b78a896357d3a3b49cd28dac4a1bae4b644f463db3fe0c4e67942`。

原始 media playlist 共 328 个分片。第 155/166 行的两条 `#EXT-X-DISCONTINUITY` 包裹以下五分片块：

| EXTINF | 分片 |
|---|---|
| 5.566667 | `55c7f8186980d294c6c37fb1fbb610b2.ts` |
| 2.933333 | `5cfcba623e6f05b3adff23c0527d433f.ts` |
| 5.700000 | `4ea8c602e65caa0534e8c18a33ce2c24.ts` |
| 3.333333 | `5df0e9e25739baa7442161b7c74e2af3.ts` |
| 1.533333 | `02a83020c35f7478302150a522b92f35.ts` |

所有分片均为同一 host 下的随机相对文件名，故 URL 多数派投票不能识别这个块。无规则时，真实样本回归测试明确断言 `mode=none/content=null`。使用现有可配置规则（不是生产代码硬编码）：

```json
{"hosts":["vip.dytt-music.com"],"regex":["5.566667","-1.533333"]}
```

首片 `5.566667` 与末片 `1.533333` 命中后，`mode=regex ads=5`，328→323 个分片。净化输出为 `logs/postfix_live_ad_media_sample.purified.m3u8`，SHA-256 为 `525e1f4d0b7bfe0f7e8aaa1da2471f43197f7b1f56b0adc3e328589547b66c05`。分片绝对化使输出字节数增至 37278，这是预期行为。

### 1.2 历史播放器状态

`docs/m3u8-ad-blackscreen-triage.md` 锚定的 `logs/ijk_hw_full.log`：31.210s `FFP_MSG_BUFFERING_START/state=6`，43.656s `BUFFERING_END/state=7`，黑屏/缓冲 12.45s；期间没有新分片打开事件。所有历史会话均为远端 m3u8 直连，没有 `url=local-proxy`，说明当时净化代理链未实际参与播放。

## 2. 实施内容

| 文件 | 修复 |
|---|---|
| `app/src/main/java/com/github/tvbox/osc/util/M3U8.java` | `MAX_PURIFY_CHARS` 在公开净化边界内部、任何正文处理之前执行；所有删除数为调用局部状态；删除 tombstone 驱动 KEY/DISCONTINUITY 级联清理；保留 pre-roll 主 KEY，删除广告 KEY、失效前序 KEY、重复/悬空 DISCONTINUITY；严格结构校验失败时 `content=null` 透传。prefix/domain 两路统一保留 `count>15` 桶，且统计删除必须有 opening DISCONTINUITY，避免仅凭 0.8 投票删双 CDN 正片。 |
| 同上 | 混合 EOL 输入统一解析，仅全 CRLF 输入恢复 CRLF；相对引用由 `java.net.URI` 解析；时长使用 `BigDecimal.compareTo` 精确匹配；正则扫描使用 `appendReplacement`；公开边界将畸形输入/配置正则异常显式归一为 `mode=invalid` 透传，`error` 只含非敏感异常类名。 |
| `RemoteServer.java` | NanoHTTPD `getParms()` 已完成一次解码，删除第二次 `URLDecoder.decode`；保留 Range/UA 和上游状态/响应头；幂等 GET 最多两次；`InterruptedIOException` 映射 504，其余代理错误映射 502；响应与流均由确定性关闭路径管理。 |
| `OkGoHelper.java` | 专用 m3u8 client 使用 2s whole-call timeout，复用有界共享 dispatcher/connection pool；两次尝试的失败窗口约 4s。锁内只做引用发布，不执行阻塞 SSL/Hawk 初始化。 |
| `RegexUtils.java` / `VideoParseRuler.java` | 正则缓存改为 `ConcurrentHashMap.putIfAbsent`，flags 纳入 key；hosts regex 更新采用 copy-on-write，读取使用 map/list 快照，避免热加载与 purify 并发破坏。 |
| `PlayActivity.java` / `PlayFragment.java` | m3u8 统一走 fetch→purify→resolve→proxy→session；大小限制由 `purifyDetailed` 自身保证；记录 `M3U8_PURIFY_RESULT` 和 raw/purified 留痕；恢复时重新拉取并净化，而非复用旧本地 URL。 |
| `PlaybackWatchdog.java` / `PlaybackTrace.java` | 增加 `PLAYER_BUFFERING_START/END`，包含 position 与实测 `durationMs`；日志事件/detail 清理 CR/LF，正文仅 debug 留痕。 |

`purifyDetailed` 的 `content=null` 统一表示无广告、规则未命中、非 m3u8、超大跳过、非法输入或不安全输出；调用方随后使用原始内容。已验证普通单前缀、多前缀和双 CDN 无广告输入均保持该透传契约。

## 3. 自动化与真实组件证据

### 3.1 Gradle JUnit：36/36

环境：JDK `C:/Users/xuan/.jdks/ms-17.0.15`。

```bash
./gradlew :app:testArmeabiGenericNormalLiteDebugUnitTest \
  --tests com.github.tvbox.osc.util.M3U8Test
```

结果：`BUILD SUCCESSFUL`；`app/build/test-results/testArmeabiGenericNormalLiteDebugUnitTest/TEST-com.github.tvbox.osc.util.M3U8Test.xml` 为 `tests=36 failures=0 errors=0`，控制台日志为 `logs/postfix_gradle_test.log`。

覆盖重点：

- 真实抓取样本：无规则透传；配置规则后删除恰好五片；二次净化 no-op；
- pre-roll 主 KEY、广告 KEY（含无尾部 DISCONTINUITY）、重复 content KEY 不错配；
- malformed EXTINF/KEY/正则、混合 EOL、dotless segment、超大输入；
- prefix/domain 护栏对称、普通双 CDN/多前缀字节稳定；
- 300 个 seeded playlist 属性回归、4000 次并发净化、regex 热加载并发。

### 3.2 真实 RemoteServer/OkHttp 集成：15/15

`other/m3u8-harness/it/ProxyIntegrationMain.java` 执行真实编译的 `RemoteServer`、`M3U8`、NanoHTTPD 和项目实际 OkHttp 3.12.11/Okio 3.3.0。`logs/postfix_proxy_integration.log`：

- 六种普通/签名 query 均原样到上游，包括 `%2B`、`%2F`、`+`、`%25`、`%3D%3D%26`；
- 200 body、Range、503、400、session 建立/清理、真实净化代理链均通过；
- 挂起上游两次尝试分别在 2007ms/4018ms 记录 retry，最终 **504 / 4018ms**，随后迟到的上游响应被明确关闭。

### 3.3 真实 Media3 HlsPlaylistParser：6/6

`other/m3u8-harness/it/Media3OracleMain.java` 使用 Media3 1.3.1 的真实 `HlsPlaylistParser`（不是自写断言代替解析器）。`logs/postfix_media3_oracle.log`：

- pre-roll 主 KEY 保留且广告 KEY 不得管辖正片；
- purify→resolve→proxy 链输出可解析，KEY URI 只编码一次；
- mixed EOL 可解析；双 CDN 透传保持 50 片；
- 真实抓取净化结果可解析，且恰为 **323 片**。

旧版独立 harness 也已同步新的保守 master 透传语义，`logs/postfix_legacy_harness.log` 为 **11/11**。

## 4. 对抗项闭环

| 对抗项 | 状态与证据 |
|---|---|
| removal-aware KEY/DISCONTINUITY | 已修复；专用 JUnit + Media3 KEY oracle，覆盖 pre-roll、无尾部 DISC、连续 KEY。 |
| malformed-input/regex containment | 已修复；公开边界大小前置检查 + 显式 invalid 透传；畸形样本和 seeded/property 测试通过。 |
| prefix/domain guard parity、多 CDN | 已修复；两路 `>15` 保留与 opening DISCONTINUITY 第二信号；双 CDN Media3 透传测试通过。 |
| 单次 URL 解码 | 已修复；代理直接使用 `getParms()` 结果，六类签名 query 真实上游 round-trip 通过。 |
| 内部 size-limit enforcement | 已修复；限制在 `purifyDetailed` 内、resolve/normalize 前，Activity/Fragment 不再各写外部 guard。 |
| 真实样本与净化合法性 | 已补齐；真实 HTTP capture、raw/purified hash、36 JUnit、真实 Media3 323 片解析。 |
| 真机广告边界 ≤5s | **未闭环**；尚无 post-fix 设备 `PlaybackTrace`。4018ms 只证明代理失败窗口。 |

## 5. 尚需设备执行的最小验收

1. 在测试配置中启用 §1.1 的 hosts+regex 规则，安装本次 debug 构建并播放同一地址，跨过上述五分片块边界。
2. 收集 `PlaybackTrace`：必须出现 `PLAYER_SET_SOURCE url=local-proxy`、`M3U8_PURIFY_RESULT mode=regex ads=5`、`M3U8_PROXY_READY`。
3. 以 `PLAYER_BUFFERING_START` 与对应 `PLAYER_BUFFERING_END durationMs=...` 证明边界黑屏/缓冲不超过 5000ms；同时保存该会话 raw/purified dump。
4. 再播放无规则、无广告普通 m3u8，确认 `mode=none/content=null` 对应的原始内容透传和播放回归。

## 6. 明示剩余取舍

- **2s whole-call timeout vs 慢速合法分片**：快速失败可让 ffmpeg 更早 reconnect，但高延迟或大于 2s 才能完整传输的合法分片也会被中止；两次尝试不是端到端恢复保证。
- **启发式过滤 vs 正片保护**：opening DISCONTINUITY 与 `>15` 保留降低误删，但不能数学证明所有少数派 DISCONTINUITY 块都是广告；无法安全区分时选择透传。
- **可配置时长规则覆盖**：本次真实样本的随机同 host 文件名必须依赖 hosts+regex；未配置时明确保持原样，不添加站点硬编码或危险通用删除规则。

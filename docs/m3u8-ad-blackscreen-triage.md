# 含广告 m3u8 广告→正片边界黑屏卡缓冲 — Phase-1 证据分诊与修复计划

Contract: `contract-m3u8-ad-blackscreen` (T2) · Role: system-architect · 性质: 证据分诊 + 修复规划（不改代码）

---

## 0. 结论速览

| 问题 | 结论 | 证据强度 |
|---|---|---|
| 广告是否为源端插入？ | **是** —— App 内置整条源端广告过滤链；Phase-2 又抓到同 URL 的真实 playlist，其中两条 DISCONTINUITY 包裹五个独立 EXTINF 分片 | 代码 + 真实 HTTP 样本证据（见 `m3u8-ad-blackscreen-fix.md` §1） |
| 根因阶段 | **(c) 播放器在原始（未过滤、含广告）播放列表的内容块边界处分片挨饿卡 BUFFERING**；App 侧 purify/proxy 链路在全部抓取会话中**从未启用**，(a)(b) 均被日志证据排除 | 日志证据（强） |
| 黑屏机制 | IJK/ffmpeg HLS demuxer 直连远端拉取含广告播放列表，边界处分片投递慢/挂起 → `FFP_MSG_BUFFERING_START` 11.5s/12.4s 窗口 → UI 黑屏 + loading + 右上角网速 | 日志证据（强） |

---

## 1. Deliverable 1 — 广告是否插入：**是（源端插入）**

### 1.1 少数派分片过滤（多数派投票）

`app/src/main/java/com/github/tvbox/osc/util/M3U8.java`：

- `purify()`（L40-51）：非 `#EXTM3U` 开头返回 null（L44）；先 `removeMinorityUrl`（L45），失败再 `get()` 走 hosts+regex（L48）。
- `removeMinorityUrl()`（L71-216）——**前缀投票阶段**：对所有非 `#` 行按 `line.substring(0, ilast - 4)`（去掉扩展名及文件名末尾 4 位序号）分桶（L78-92）；单一前缀（`preUrlMap.size() <= 1`，L93）直接返回 null（视为无广告）。最大桶占比 `< 0.8`（`maxPercent(preUrlMap) < 0.8`，L95）才进入**域名投票阶段**。
- **域名投票阶段**（L103-133）：要求全部分片行均为绝对 URL，否则返回 null（L105-107）；按 `http(s)://host` 分桶；最大域名占比仍 `< 0.8` 返回 null（L118，`//视频非广告片断占比不够大`）；**若每个域名出现次数都 > 15（`timesNoAd = 15`，L68；L121-128）返回 null**——分不出广告就放弃，宁可不过滤。
- 过滤执行（L174-213）：保留多数派前缀 / 多数派域名（或出现次数 > `timesNoAd` 的域名，L201-203），其余分片行连同其**前一行 `#` 标签**置空（L177-179、L206-209），`currentAdCount++`（L179/210）。

该算法的全部前提——广告分片与正片分片**不同前缀或不同域名**、正片占比 ≥ 80%、广告域名分片数 ≤ 15——只在"广告由源端以独立分片插入播放列表"时成立。

### 1.2 DISCONTINUITY 块 / 时长指纹过滤（regex 规则）

- `REGEX_X_DISCONTINUITY`（L31）按 `#EXT-X-DISCONTINUITY` 切块；`scanAd()`（L249-265）删除整条正则命中的播放列表文本（保留 `#EXT-X-ENDLIST`），按命中块内 `#EXTINF` 数累加 `currentAdCount`；`scan()`（L267-303）对每个 DISCONTINUITY 块计算首片时长 `ft`、末片时长 `lt`、总时长 `t`，规则 `"x"` 匹配 `ft/t` 前缀、`"-x"` 匹配 `lt` 前缀后整块移除。
- `M3U8.isAd()`（L36-38）：规则文本含 `#EXT-X-DISCONTINUITY` / `#EXTINF` / `#EXT-X-ENDLIST` / `#EXT-X-KEY` 或为非零浮点（时长指纹）才判定为 m3u8 广告规则。

### 1.3 ApiConfig 接线（hosts+regex → VideoParseRuler，ads → AdBlocker）

`app/src/main/java/com/github/tvbox/osc/api/ApiConfig.java`：

- 配置 `rules[].hosts + rules[].regex`（L585-600）：逐条 regex 经 `M3U8.isAd()` 分流（L591）——广告类进 `ads` 经 `VideoParseRuler.addHostRegex()`（L598）供 `M3U8.getRegex()`（M3U8.java L228-238，按 `tsUrlPre.contains(host)` 匹配）使用；其余进 `rule` 经 `VideoParseRuler.addHostRule()`（L597）供嗅探判视频。
- 默认 + 配置 `ads[]`（L618-633）：`defaultIJKADS` 内置约 50 个广告/统计域名与 IJK 参数（含 `"reconnect","1"`）→ `AdBlocker.addAdHost()`；`AdBlocker.isAd()` 仅用于 **WebView 嗅探拦截**（PlayActivity.java L2202/2228/2378，PlayFragment.java L2092/2117/2269），**不参与 m3u8 分片过滤**。

**判定：是。** 广告以"独立分片（少数派前缀/域名）+ `#EXT-X-DISCONTINUITY` 块 + 特征 EXTINF 时长"形式由源端插入 m3u8，这正是上述三层机制的唯一作用对象；Non-Goal 中"压片硬编码广告"不在此链路覆盖范围，也与本机制无关。

---

## 2. Deliverable 2 — 可复现样本与黑屏时刻播放器状态

### 2.1 样本标识（可复现）

- 播放地址：`https://vip.dytt-music.com/20250306/19635_ca223484/index.m3u8`
- 片源：源站配置 `API URL: https://tv.lovewx.me`（logs/ijk_hw_filtered.log，`I/System.out: API URL :https://tv.lovewx.me`）；CMS 详情 `vod_id=16109 摩登家庭第十季`，`vod_play_from: dytt$$$dyttm3u8`，第 20 集（`19635_ca223484` 与 `share/ca223484...` 同集）—— logs/ijk_hw_full.log:2028（TVBox 接口 JSON）。
- 会话标识：`source=cms_dytt flag=dyttm3u8`，见 logs/playback_trace.log、logs/perf_m3u8_proxy_round.log、logs/ijk_hw_full.log:2506、logs/ijk_hw_faststart.log:2、logs/perf_round.log:906、logs/ijk_soft_trace.log:3。播放器实际 setDataSource 为该**远端裸地址**：ijk_hw_full.log:2613-2614、ijk_hw_faststart.log:66、perf_round.log:969。

### 2.2 广告分片特征标注

Phase-1 历史日志未含正文；Phase-2 已补抓同 URL 的真实 playlist（HTTP 200，17888 bytes，见 `logs/postfix_live_ad_capture.log` 与 `logs/postfix_live_ad_media_sample.m3u8`）。其第 155/166 行 DISCONTINUITY 包裹五个分片，EXTINF 依次为 `5.566667 / 2.933333 / 5.700000 / 3.333333 / 1.533333`，文件名依次为 `55c7f818… / 5cfcba62… / 4ea8c602… / 5df0e9e2… / 02a83020….ts`。

该真实样本的分片全部是**同 host 随机相对文件名**，因此少数派前缀/域名投票不能识别；命中的现有能力是 **DISCONTINUITY 块 + 可配置 EXTINF 首/末片时长指纹**。测试配置使用 `hosts=[vip.dytt-music.com]`、`regex=[5.566667,-1.533333]`，净化后 328→323 片；生产代码没有新增该站点硬编码。

### 2.3 黑屏发生时刻的播放器状态（日志证据）

状态语义：`xyz/doikki/videoplayer/player/BaseVideoView.java` L81-91（6=STATE_BUFFERING，7=STATE_BUFFERED，3=PLAYING，4=PAUSED，-1=ERROR）；BUFFERING 时 UI 表现 = loading + **右上角网速**（`player/controller/BaseController.java` `onPlayStateChanged` 中 `STATE_PREPARING/STATE_BUFFERING → mLoading.setVisibility(VISIBLE); mSpeedTop.setVisibility(VISIBLE)`；网速来自 `getTcpSpeed()`，VodController.java L272/L442 `tv_play_load_net_speed_right_top`）——与用户描述完全吻合。

**样本 A：ijk_hw_full.log session=10072120-1（IJK 硬解，冷启动）**

| 时刻 (14:33) | 事件 | 说明 |
|---|---|---|
| 12.828 | `setDataSource: path https://vip.dytt-music.com/20250306/19635_ca223484/index.m3u8` (L2613-2614) | 直连远端，未经 127.0.0.1 |
| 12.893→17.965 | 6 次 `onNativeInvoke 131073/131074` 成对（L2628-3437） | 播放列表 + 前 5 分片，每次 130-220ms |
| 16.495 | `FFP_MSG_BUFFERING_START`（L3290）→ `state=6`（L3318） | 起播缓冲 |
| 17.965→27.8 | **无任何分片打开事件**，WiFi 健康（RSSI -55，tx/rx 186-523Mbps） | 单个分片 body 静默流式 ~9.4s |
| 27.838 | `PLAYER_FIRST_FRAME`（L3687）；27.962 `FFP_MSG_BUFFERING_END`（L3716） | 首帧耗时 ~11.5s |
| **31.210** | **`FFP_MSG_BUFFERING_START`（L3806）→ `state=6`（L3807）** | **黑屏起点：播放仅 3.4s 后** |
| 31.2→43.6 | 无任何 `onNativeInvoke`；34.238 `audio_hw_primary: out_standby`（音频断粮）；WiFi tx 397-484Mbps | ff_read 阻塞于分片投递 |
| **43.656** | **`FFP_MSG_BUFFERING_END`（L3979）→ `state=7`（L3980）** | **黑屏持续 12.45s 后自愈** |
| 53.645 | 用户 `PAUSE`（L4068） | 恢复后正常播放 ~10s |

**样本 B：ijk_hw_faststart.log session=10496301-1（同 URL，faststart 参数，seek 至 67.9s）**

- `ijkmp_seek_to(67923)`（L185-188）；20.177 `FFP_MSG_BUFFERING_START`（L212）；分片打开 130-196ms ×2（L233-239），但 21.201 `131074`→24.387 `onNativeInvoke 2`，**单分片 body 耗时 3.19s**（其余 0.4-0.6s）；26.801 `FFP_MSG_BUFFERING_END`（L260），起播黑屏 6.6s；其后 21s 连续播放无停顿直至用户暂停（L: 47.553）。

**样本 C：playback_trace.log（Exo/未知 player，3 会话复现）**

- session=9830168-1：`state=6`@13.164→`7`@13.800，随后 19.107 `state=4`→36.313 `state=3`（17.2s 无 PAUSE/RESUME 事件的停顿，见 §3.4 附注）；
- session=9873692-3：`state=6`@55.463→`7`@56.438→56.463 `state=4`→14:30:06.175 `state=3`（9.7s 停顿）。

**样本 D：perf_m3u8_proxy_round.log session=11406604-1 —— 硬失败对照**

- 14:55:31.018 `onNativeInvoke 2` → `FFP_MSG_ERROR: 0` → `E/IjkMediaPlayer: Error (-10000,0)` → `state=-1`：直连裸地址连播放列表都打不开时直接整体失败，佐证远端投递不稳定。

### 2.4 证据缺口（诚实声明）

**Phase-1 当时缺口**：历史设备日志不含 playlist 正文，不能把推断写成字节级事实。**Phase-2 已补齐**：`logs/postfix_live_ad_capture.log` 记录 2026-11-07 同 URL 的 HTTP 200 抓取，`logs/postfix_live_ad_media_sample.m3u8` 为原始字节，`logs/postfix_live_ad_media_sample.purified.m3u8` 为规则命中后的结果；精确 hash、广告行号、时长与验证结果见 `docs/m3u8-ad-blackscreen-fix.md`。这证明当前同 URL 内容确有独立五分片 DISCONTINUITY 块，但不倒推它与历史设备抓包每一字节完全相同。真机 post-fix 黑屏时长仍需新设备日志闭环。

---

## 3. Deliverable 3 — 根因定段：**(c) 播放器在内容块（DISCONTINUITY/时间戳）边界卡死**

### 3.1 排除 (a)：purify 输出非法/不完整播放列表 —— 不可能

`M3U8.purify()` 在全部抓取会话中**从未执行**：

- `PlaybackTrace.type()` 对 127.0.0.1 地址返回 `"local-proxy"`（PlaybackTrace.java L45-46）；**8+ 个会话的 `PLAY_URL`/`PLAYER_SET_SOURCE` 全部 `url=m3u8`，无一 `url=local-proxy`**（playback_trace.log、perf_m3u8_proxy_round.log、ijk_hw_full.log:2560-2561、ijk_hw_faststart.log:9-10、perf_round.log:912-913、ijk_soft_trace.log:8-9）；
- IJK `setDataSource` 全部为远端裸地址（§2.1）；
- `M3U8_PROXY_READY` 事件（PlayActivity.java L795/L814，PlayFragment.java L780/L799）与 purify 计时日志 `echo-fixAdM3u8Ai`（M3U8.java L49）在 logs/ 全目录 **0 命中**；
- 因此 `/m3u8/<session>` 与 `/m3u8-proxy`（RemoteServer.java L202-210）从未被请求——没有 purify 输出可供非法化。

另注：`PLAY_URL`→`PLAYER_SET_SOURCE` 间隔恒为 1-2ms（如 ijk_hw_full.log:2560-2561 = 12.793→12.794），同步直达 `startPlayUrl`。按**当前工作树** PlayActivity.java L732-739 / PlayFragment.java L715-722，m3u8 URL 必走 OkGo 异步净化路径（两个 guard 均需 `!m3u8Like`，对 `.m3u8` URL 恒 false），不可能 1ms 同步直达——**抓取所用构建的 playUrl 逻辑与当前工作树不一致**（旧版 guard：`VIDEO_PURIFY=false` 时直接 `startPlayUrl`），即现场设备上"视频净化"处于关闭/未生效状态。当前工作树虽把 purify 改为对 m3u8 强制生效，但写成 `!purify && !m3u8Like` 与 `!m3u8Like` 两个 if，逻辑上等价于只看 `!m3u8Like`，**VIDEO_PURIFY 开关已成为死代码**（修复计划 F1 处理）。

### 3.2 排除 (b)：RemoteServer 代理分片请求失败 —— 不可能

同上：所有会话播放器均直连远端，`/m3u8-proxy` 无流量可失败；`X-Proxy-Elapsed`、502/504（RemoteServer.java L392-410）无产生条件。

### 3.3 确认 (c)：播放器在内容块边界挨饿卡死

机制链（全部有日志锚点）：

1. App 侧过滤未启用（§3.1）→ IJK/ffmpeg HLS demuxer 直接消费**含广告的原始播放列表**；
2. 起播后 3.4s（消耗完首批 ~2 个正片分片、抵达首个内容块边界）即 `FFP_MSG_BUFFERING_START`（ijk_hw_full.log L3806）；
3. 缓冲窗口内**无任何新分片 HTTP 打开事件**（L3437 后 onNativeInvoke 绝迹至 L3979）、音频输出进入 standby（34.238）、本地 WiFi 链路健康——ff_read 线程阻塞在**远端分片 body 投递**上，且因 IJK 默认 `reconnect=1`（ApiConfig.java L618 `defaultIJKADS`）ffmpeg 静默重试，**不上抛 error**（对照样本 D 的硬失败路径，此处是"慢而不死"，故表现为黑屏卡网速而非报错）；
4. 12.45s 后分片到达，`BUFFERING_END` 恢复播放——**自愈型边界卡顿**；若边界分片死透，窗口将 ≥ `PlaybackWatchdog.STALL_TIMEOUT_MS=25000`（PlaybackWatchdog.java L18），触发 `recoverPlayback()`（PlayActivity.java L921-933）用**同一个（直连/过期）URL 重设数据源**，再次撞同一边界；且 `recovered=true` 后 `WATCHDOG_SKIP`（PlaybackWatchdog.java L156-158）不再干预 → **播放器无限黑屏卡网速**，即用户所报"卡死黑屏"终态。

边界为何可能卡在广告→正片处：源端插入独立内容块会造成编码时间戳/分片投递的不连续；样本 A 的"前 5 片 130-220ms、第 6 片 ~9.4s"与样本 B 的"单分片 3.19s vs 均值 0.5s"是非均匀投递证据。Phase-2 的真实字节进一步确认该 URL 存在 DISCONTINUITY 五分片块，但它是同 host 随机路径而非混合 CDN，所以应由可配置时长指纹规则移除；不能把 `removeMinorityUrl` 对该样本有效当作既定事实。净化后真机边界是否消失仍以 post-fix `PLAYER_BUFFERING_START/END` 实测为准。

### 3.4 附注（不归入根因）

playback_trace.log 中两处 10-17s `state=4(PAUSED)→state=3(PLAYING)` 无 PAUSE/RESUME 事件，与 `AudioFocusHelper`（`AUDIOFOCUS_LOSS_TRANSIENT → videoView.pause()`，`AUDIOFOCUS_GAIN → start()`，AudioFocusHelper.java L66-72/L56-64）行为一致，疑似系统声音抢占焦点的副作用；与黑屏卡缓冲机制无关，单独记录待查。

---

## 4. Deliverable 4 — 有界修复计划（app 侧 Java/Kotlin，不动 native 内核，不写站点硬编码）

| # | 修复项 | 文件（仅限） | 要点 |
|---|---|---|---|
| F0 | **证据留痕**（补 §2.4 缺口） | `util/M3U8.java`、`util/PlaybackTrace.java`、`PlayActivity.java`、`PlayFragment.java`、`server/RemoteServer.java` | 新增 trace 事件 `M3U8_FETCH_START/DONE`（bytes/ms）、`M3U8_PURIFY_RESULT`（mode=prefix/domain/regex/none, adCount=`M3U8.currentAdCount`）、`M3U8_PROXY_SEGMENT_FAIL`（status/ms）；debug 构建将净化前后播放列表（截断至 64KB）落盘到 filesDir，供样本提取 |
| F1 | **让过滤链路真正生效且开关语义唯一** | `PlayActivity.java` L732-739、`PlayFragment.java` L715-722 | 删除死代码双 if，收敛为单一判定：`!m3u8Like → 直连`；m3u8 且 `VIDEO_PURIFY`（默认 true）→ 现有 fetch→`purify`→`resolveAll`→`proxySegments`→`putM3u8Session`→`127.0.0.1/m3u8/<session>` 链路；超大播放列表（>2MB）跳过 purify 但仍走代理（低端内存保护，呼应 docs/low-end-tv-risk-audit.md §5）。无广告 m3u8：`purify` 返回 null → 原文走同一代理链路，行为不变 |
| F2 | **purify 输出合法性**（验收条款） | `util/M3U8.java` `removeMinorityUrl` | 移除分片后级联清理孤儿标签：被置空 EXTINF 旁残留的 `#EXT-X-DISCONTINUITY` 相邻重复项、`#EXT-X-KEY` 孤儿行；产出前校验：`#EXTM3U` 头完整、EXTINF 数 == 分片行数、无孤立 KEY/DISCONTINUITY；校验失败返回 null（安全透传）。0.8 占比与 `timesNoAd=15` 阈值保持不变，不引入站点特判 |
| F3 | **代理分片快速失败** | `server/RemoteServer.java` `proxyM3u8Segment`（L337-415） | 上游读取加硬超时（~10s）+ 幂等 GET 重试 1 次；失败快速映射 502/504（已有 `isTimeout`/`isClientAbort`），使 ffmpeg `reconnect` 有机会介入，避免 ff_read 无限阻塞；保持 Range/UA 透传与 `/m3u8/<session>` 契约不变 |
| F4 | **卡死恢复走过滤链路 + 终态上报** | `util/PlaybackWatchdog.java`、`PlayActivity.java` `recoverPlayback`（L921-933）、`PlayFragment.java` 同构处 | m3u8 会话 stall 恢复时重跑 `playUrl`（重新拉取+净化，广告分片 URL 常过期需换新）而非 `startPlayUrl(videoURL)` 复用旧地址；单次恢复后仍在同位置 stall → 明确提示错误（`errorWithRetry`），不再让播放器无限黑屏 |
| F5 | **回归** | 新增 `app/src/test` JVM 单测（M3U8Test） | ①无广告单前缀样本 → `purify` 返回 null；②多前缀但占比 ≥0.8 → null；③少数派域名 + DISCONTINUITY 样本 → 广告移除且产出合法（EXTM3U 完整、EXTINF↔分片一一对应、无孤儿 KEY/DISCONTINUITY）；④相对路径样本（DBZY 式）→ null 且 `resolveAll` 绝对化正确。真机回归：无广告普通 m3u8 播放流程与修复前一致（PlaybackTrace 事件序列不变，仅 `PLAYER_SET_SOURCE` 可能为 `url=local-proxy`） |

**边界声明**：不修改 IJK/Exo native 内核（IjkmPlayer.java 仅保留现有 Java 层 option 配置）；不引入 AdGuard/ABP 规则引擎（hosts+regex 沿用现有 `ApiConfig` 配置格式）；不重写代理架构（session 化 `/m3u8/<id>` 已存在，仅加固）；`RemoteServer.m3u8Content` 遗留静态字段（RemoteServer.java L72，当前已无写入方）列入观察项，F1 不删除、仅避免新增依赖。

---

## 5. 附：关键文件与行号索引

- `util/M3U8.java`：L31 DISCONTINUITY 切块正则；L36-38 `isAd`；L40-51 `purify`；L68 `timesNoAd=15`；L71-216 `removeMinorityUrl`（L85 前缀分桶；L95/L118 0.8 判定；L121-128 全域名超 15 放弃；L177-179/L206-209 置空+前标签连带）；L218-226 `get`；L228-238 `getRegex`；L249-265 `scanAd`；L267-303 `scan`；L323-333 `resolveAll`；L335-354 `proxySegments`
- `api/ApiConfig.java`：L585-600 hosts+regex 分流；L618 `defaultIJKADS`（ads[] + ijk `reconnect=1`）；L621-633 AdBlocker 接线
- `server/RemoteServer.java`：L66 `m3u8Sessions`；L72 遗留 `m3u8Content`；L202-210 `/m3u8-proxy` 与 `/m3u8/<session>`；L320-335 session 存取；L337-415 `proxyM3u8Segment`（L392-410 失败映射）
- `ui/activity/PlayActivity.java`：L729-847 `playUrl`（L732-739 guard；L794-800 净化+代理+起播）；L849 `startPlayUrl`；L921-933 `recoverPlayback`
- `ui/fragment/PlayFragment.java`：L712-787 同构
- `util/PlaybackTrace.java`：L45-46 `type()` 的 `local-proxy` 判别
- `util/PlaybackWatchdog.java`：L17-19 15s/25s/5s 阈值；L142-149 stall 判定；L154-164 recover；L156-158 `WATCHDOG_SKIP`
- `player/controller/BaseController.java`：`onPlayStateChanged` BUFFERING → loading + 右上角网速可见
- `player/IjkmPlayer.java`：`applyHttpFastStartOptions`（HLS：`max_cached_duration=30000`、`first-high-water-mark-ms=1500`、`min-frames=20`）

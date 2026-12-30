# v2.45 修复说明（fix/bugfixes）

> 说明：仓库 main 是 **v2.45**（纯本地播放器），而我审的 APK 是 **v2.57**（多出 SMB/WebDAV 四个类）。
> 下面只覆盖这份仓库里存在的代码；SMB/WebDAV 相关的那几条（凭据明文存 prefs、WebDAV 认证播放、
> HTTPS 主机名校验、SMB 主线程 IO）在仓库里没有对应文件，等你自己把 v2.57 同步上来再改。

## 一、真 bug（会出错/丢数据/白做）

| # | 问题 | 位置 | 修法 |
|---|------|------|------|
| 1 | **重新选择已添加的目录 → 实际被取消勾选**，提示却写「已自动勾选」 | `MainActivity.onActivityResult` | `markActive(uri, false)` → `true` |
| 2 | **来电/语音助手抢焦点后不会自动续播**：`pauseInternal()` 无条件把 `wasPlayingBeforeFocusLoss` 清零，`AUDIOFOCUS_GAIN` 分支永远进不去 | `PlayerService.pauseInternal` / `onAudioFocusChange` | 新增 `pauseInternal(boolean keepResumeFlag)`，短暂丢焦点传 `true` |
| 3 | **搜索过滤状态下点歌会播错文件**：用可见列表下标直接调 `playIndex()`，而播放队列是全量列表 | `MainActivity` 列表点击 | 用 uri 在 `allTracks` 里定位 |
| 4 | **过滤状态下排序/拖动/重命名/排除会把播放队列截断成搜索结果**（`service.setPlaylist(tracks)`） | 多处 | 播放队列统一用 `allTracks`，`tracks` 只做可见视图；新增 `refreshVisibleTracks()` |
| 5 | **重命名后关掉搜索名字会"变回去"**（只改了 `tracks` 没改 `allTracks`）；排除同理 | `doRename` / `excludeTrack` | 同步维护 `allTracks` |
| 6 | **重命名失败也提示成功**：`DocumentsContract.renameDocument()` 失败时返回 null 而不是抛异常 | `doRename` | null 直接报失败并返回 |
| 7 | **播放失败完全静默**：`playIndex` catch 里跳下一首，最后一首失败什么都不显示 | `PlayerService` | 记录 `pendingError`，界面 `refreshUi()` 轮询 `consumeError()` 弹 toast |
| 8 | **ServiceConnection 泄漏**：`bound` 只在 `onServiceConnected` 置位，若在回调前就 `onStop` 会漏 `unbindService` | `MainActivity.onStart/onStop` | `bindService` 后立即置 `bound = true`，`unbindService` 加 try/catch |
| 9 | **扫描期间的勾选操作被丢掉**：`loadActiveFolders()` 里 `if (scanning) return;` | `MainActivity` | 改成 `pendingReload` 标记，本轮结束后补扫 |
| 10 | **目录权限失效后静默少文件** | `loadActiveFolders` | 统计失效数量并 toast 提示重新授权 |
| 11 | **暂停/空闲后通知栏永久挂着一条**（服务从不退前台） | `PlayerService` | 新增 5 分钟空闲计时（有绑定客户端时不撤），`dropForeground()` 只撤通知、不退出服务；`onUnbind` 时重新计时 |
| 12 | **当前曲目高亮/滚动定位用队列下标**，过滤时指到别的行 | `refreshUi` / `jumpListToPlaying` / `TrackAdapter` | 统一改用 uri 比较（`visibleIndexOf`） |
| 13 | **`setPlaylist` 找不到当前曲目时 index 不变**（残留旧下标），`next()/prev()` 会算错 | `PlayerService.setPlaylist` | 先置 -1 再查；`next()/prev()` 兼容 -1 |
| 14 | **切歌瞬间通知/锁屏显示上一首封面** | `PlayerService.ensureArtwork` | 先按新 uri 取缓存（拿不到就清空），再异步加载 |
| 15 | **`Artwork.EMPTY` 是非线程安全 HashSet，且无限增长** | `Artwork` | 加锁 + 上限 20000 |
| 16 | **单条脏数据会让整个目录扫描白跑**：`walk()` 的 try 包着整个 while，一行异常就 return | `MediaScanner.walk` | 改成每行单独 try/catch；递归深度上限 16 → 32 |
| 17 | **Android 12+ 后台 `startForeground` 可能抛异常崩溃** | `PlayerService.ensureForeground` | try/catch，失败退回普通通知 |
| 18 | **耳机拔出后外放继续响** | `PlayerService` | 注册 `ACTION_AUDIO_BECOMING_NOISY` 广播（API 33+ 用 `RECEIVER_NOT_EXPORTED`） |
| 19 | 「编号」排序实际按文件名长度排，和标签「时长/编号」不符 | `MediaScanner.TrackComparator` | 改成自然排序（第2讲 < 第10讲），标签改为「编号（自然排序）」 |

## 二、清理

- 删除未使用权限 `ACCESS_MEDIA_LOCATION`（manifest）。
- 删除 `PlayerService.acquireWakeLock()/releaseWakeLock()` 两个空方法。
- 删除 `MainActivity` 中已无调用者的 `serviceIndex()`、`sortTracks(int)`、`applyCustomOrder()`。
- `MainActivity` 里 `restoreFullTracks()` 不再用 `if (allTracks.size() > 0)` 守卫（空列表就该清空）。
- `loadActiveFolders()` 未勾选目录时同时清空 `allTracks`。

## 三、没动的（说明一下）

- `Lyrics.java` / `res/layout/item_lyric.xml` / 若干 lyric 相关 string：v2.15 删掉歌词页后留下的死代码，**没删**，怕你还要用；要删我可以再来一版。
- 主题配色仍是 `computePalette()` 里的十六进制常量、`retintTexts()` 仍按颜色值判角色：重构收益小、改动面大，没碰。
- 文案仍是硬编码中文（没有 strings.xml 抽取），也没碰。
- `allowBackup="true"` 保留：这份代码里没有凭据类敏感数据，backup 只包含偏好设置。
- README 里写的「歌词显示 / 全屏播放页 3/4 歌词」和实际代码不符（v2.15 已移除），建议改一下 README。

## 四、验证方式

没有 Android SDK（aapt2 在 arm64 上跑不了），所以只做了**编译校验**：
用 API 34 的 `android.jar` + 手写 `R.java` 跑 `javac --release 11 -Xlint:all`，0 error 0 warning（除 deprecation）。
**没有在真机/模拟器上跑过**，建议你先 `bash build.sh` 出包、装到手机上回归一遍：
选目录 → 播放 → 暂停/续播 → 来电中断恢复 → 拔耳机 → 搜索后点歌 → 搜索中拖动排序 → 重命名 → 排除 → 杀进程重开。

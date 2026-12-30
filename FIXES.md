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

---

# v2.59：补回 WebDAV / Samba 功能

仓库 v2.45 里**没有**远端播放能力（v2.57 的 APK 才有）。这次把它按反编译结果补回源码，并顺手修掉原实现里的问题。

## 新增文件

| 文件 | 作用 |
|---|---|
| `WebDavScanner.java` | WebDAV PROPFIND 扫描（自带 HTTP 客户端，无第三方依赖） |
| `SmbScanner.java` | Samba 扫描（jcifs-ng），重写为可读版本（原反编译产物编译不过） |
| `SmbClient.java` | SMB 连接上下文（超时设置） |
| `SmbMediaDataSource.java` | 把 SMB 文件包装成 MediaDataSource 给 MediaPlayer 读 |
| `WebDavMediaDataSource.java` | **新写**：带 Basic 认证的 HTTP Range 数据源，解决"有密码的 WebDAV 播不出来" |
| `res/layout/dialog_add_source.xml`、`dialog_remote_add.xml` | 添加来源/远端目录对话框 |
| `libs/*.jar` | jcifs-ng 2.1.10 / slf4j-api 1.7.36 / bcprov-jdk15on 1.70（已剔除多版本 jar 的 `META-INF/versions`，否则 build-tools 34 的 d8 会内部报错） |

## 修改

- `Track`：新增 `sourceType`(LOCAL/WEBDAV/SMB) 与 `remoteBaseUrl`。
- `Store`：新增远端目录读写；**密码用 Android Keystore 的 AES/GCM 加密后落盘**（原版是明文存 SharedPreferences，任何能读 prefs/做备份的人都能拿到）。读取兼容旧版明文。
- `MediaScanner`：新增 `probeRemote()` / `scanRemote()`（后台线程，结果回主线程）。
- `PlayerService`：按 `sourceType` 选择数据源；**远端连接/取大小放到后台线程**（原版在 `playIndex` 主线程里 `new SmbMediaDataSource()` 会做网络 IO，NAS 掉线直接 ANR）；切歌/清空/销毁时关闭数据源。
- `MainActivity`：`＋` 改为「本地目录 / WebDAV / Samba」三选一；远端目录的添加/编辑/删除/递归开关；目录弹层里的远端行（勾选、左滑删除、长按菜单）；`loadActiveFolders` 合并本地+远端扫描（含进度、失败提示）；远端目录参与 `currentFolderKey` 播放记忆。

## 相对 v2.57 修掉的问题

1. **有密码的 WebDAV 只能列目录、播不出来**（MediaPlayer 自己发 GET 不带 `Authorization`）→ 改用 `WebDavMediaDataSource`。
2. **SMB/WebDAV 密码明文存储** → Keystore AES/GCM 加密。
3. **HTTPS WebDAV 不校验证书主机名 + 无连接超时** → 先带 8s 超时建 TCP，再升级 TLS 并开启 `endpointIdentificationAlgorithm=HTTPS`。
4. **SMB 在主线程做网络 IO** → 后台线程打开，再回主线程 `setDataSource/prepareAsync`。
5. SMB 连接上下文补 `connTimeout/responseTimeout/soTimeout` 与 SMB2/3 协商（原版默认超时太长，NAS 掉线要等几分钟）。
6. `SmbMediaDataSource.readAt()` 读到 0 字节时返回 -1（会被当成 EOF）→ 返回 0。
7. 扫描取消：`WebDavScanner.cancel()` 原来是空方法、`SmbScanner.cancel()` 把标志设成 false（反了）→ 改为实例方法正确置位。
8. `toLowerCase()` 未指定 Locale（土耳其语等地区会把 I 转成 ı）→ 统一 `Locale.US`。
9. 扫描失败的远端目录现在会 toast 提示原因，不再静默少文件。

## v2.60 修复（v2.59 实机报错）

1. **SMB 添加时报 `No enum constant jcifs.DialectVersion.SMB3 11`**
   jcifs-ng 2.1.10 的枚举名没有下划线，只有 `SMB1 / SMB202 / SMB210 / SMB300 / SMB302 / SMB311`；
   之前写的 `SMB3_11` 解析失败。已改为 `SMB311`。
2. **WebDAV 添加时报 `SocketException: socket failed: EPERM`**
   v2.45 的 manifest 没有 `INTERNET` 权限（原本是纯本地播放器），补回 WebDAV/Samba 后忘了加。
   已加 `INTERNET` + `ACCESS_NETWORK_STATE`。
3. 顺带：`android:usesCleartextTraffic="true"` —— 局域网 NAS 的 WebDAV 基本都是 `http://`，
   targetSdk 34 默认禁止明文 HTTP，HttpURLConnection 会直接抛 "Cleartext HTTP traffic not permitted"。

## v2.61 修复（SMB 认证阶段崩溃）

**现象**：`org.bouncycastle.asn1.DLApplicationSpecific cannot be cast to org.bouncycastle.asn1.ASN1TaggedObject`

**原因**：bcprov 版本和 jcifs-ng 2.1.10 不匹配。jcifs-ng 2.1.10 的 pom 声明依赖 `bcprov-jdk18on 1.76`；
我之前为了绕开 d8 对 multi-release jar 的限制，退到了 `bcprov-jdk15on 1.70`。
1.70 里 `DLApplicationSpecific` 继承的是 `ASN1Primitive`（不是 `ASN1TaggedObject`），
而 1.72+ 已经把这个类删掉、ASN.1 打标签统一走 `ASN1TaggedObject`——所以 SPNEGO 协商解析时强转就炸。

**修法**：换成 `bcprov-jdk18on-1.76.jar`，并把 `META-INF/versions/9/**`、`module-info.class` 剔除后放进 `libs/`
（Android 的 ART 本来也不支持 multi-release jar）。已核对 jcifs-ng 引用的 32 个 `org.bouncycastle.*` 类全部存在于该 jar。

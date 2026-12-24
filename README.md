# 听讲（TingJiang）

**简单、简洁、没有设置项。**

为学习而生：点开自动开始学习，断点续学。没有花哨的界面、没有炫酷的动效、**没有设置页面**——所有操作都在主界面上直接完成，打开即用，完全不用你操心。

纯本地音频播放器，零权限、零网络、零广告。支持文件夹播放、拖拽排序、歌词显示、音频标签解析、明暗切换、锁屏后台播放。

## 设计原则

- **无设置页**：不提供任何设置项，不给用户增加选择题；明暗切换、排序、目录、倍速等都在主界面就地操作
- **极简界面**：一屏完成选文件、播放、排序、搜索，不堆叠菜单和二级页面
- **零权限零网络**：只读取你选定的音频目录，不联网、不追踪、不弹广告
- **开箱即用**：首次选择目录后自动扫描并续播上次进度

## 功能

- **文件夹播放**：支持多目录并行扫描、去重、独立递归设置
- **拖拽排序**：自定义顺序持久化，边缘自动滚动
- **歌词显示**：内嵌歌词解析（LRC / 内嵌 tag），全屏播放页 3/4 歌词 + 1/4 控制
- **音频标签**：解析 ID3v2 / MP4 / FLAC Vorbis Comment，显示封面、歌词、元数据
- **明暗切换**：播放栏右上角单图案按钮，自动 / 日间 / 夜间三档循环切换，无外框不占地方
- **锁屏后台**：前台服务 + 通知栏控制，来电无损恢复（音频焦点机制）
- **断点续播**：上次退出位置记忆，重新打开自动恢复
- **播放速度**：0.5×–2.0×，步进 0.5×，记忆上次速度
- **文件信息**：长按列表项查看名称、大小、时间、目录、歌词等完整信息
- **快速滚动条**：列表右侧拖拽快速定位

## 技术特点

- **无 Gradle**：纯 `aapt2 + javac + d8 + apksigner` 直接编译，不依赖网络
- **仅 Android 框架 API**：无第三方依赖，APK 体积 < 100KB
- **最小 SDK 26**（Android 8.0），目标 SDK 34

## 构建

### 前置要求

- JDK 11+
- Android SDK（`build-tools/34.0.0` + `platforms/android-34`）
- `aapt2`、`javac`、`d8`、`zipalign`、`apksigner` 在 PATH 中

### 编译

```bash
# 设置 SDK 路径（按实际位置）
export ANDROID_SDK_ROOT=/path/to/android-sdk

# 编译（版本号从 version.txt 读取并自动 +0.01）
bash build.sh

# 或指定版本号
bash build.sh 2.0
```

产物在 `听讲v[版本号].apk`。

### 签名

- 首次构建自动生成 `localplayer.keystore`（RSA 2048，密码 `android`，有效期 10000 天）
- 该文件已加入 `.gitignore`，**请勿提交到版本控制**
- 如需自定义签名：

```bash
keytool -genkeypair -keystore my.keystore -alias player \
    -keyalg RSA -keysize 2048 -validity 10000 \
    -storepass yourpass -keypass yourpass \
    -dname "CN=Player, OU=Dev, O=Dev, L=NA, ST=NA, C=CN"
```

然后修改 `build.sh` 中的 `KS` 和 `--ks-pass` / `--key-pass`。

## 项目结构

```
src/main/
├── AndroidManifest.xml
├── java/com/tingjiang/app/
│   ├── MainActivity.java      # 主界面（列表、顶栏、底栏、弹层）
│   ├── PlayerService.java     # 前台服务（播放、通知、锁屏、音频焦点）
│   ├── MediaScanner.java      # 文件夹扫描（多目录并行、去重、递归）
│   ├── Store.java             # SharedPreferences 持久化（目录、排序、速度、主题）
│   ├── Track.java             # 音频文件模型
│   ├── Tags.java              # 音频标签解析（ID3v2 / MP4 / FLAC）
│   ├── Artwork.java           # 封面提取
│   ├── Lyrics.java            # 歌词解析（LRC / 内嵌 tag）
│   └── FastScroller.java      # 列表快速滚动条
└── res/
    ├── layout/               # 9 个布局（主界面、列表项、弹层、对话框）
    ├── drawable/             # 矢量图标 + 背景
    ├── mipmap-anydpi-v26/    # 自适应图标
    └── values/               # 颜色、字符串、样式（含 values-night）
```

## 许可

MIT License，详见 [LICENSE](LICENSE)。

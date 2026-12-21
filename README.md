# 质感文件（Material Files）浩科社区版

> 基于 [Hai Zhang / Material Files](https://github.com/zhanghai/MaterialFiles)（`GPL-3.0`）二次优化的开源 Android 文件管理器。  
> 官方网站与安装包发布页：[质感文件 — 浩科工具站（haoke.org）](https://www.haoke.org/software/cad6b97282ba2ccc)

---

## 版本信息 / Version Info

- **版本 / Version**：`1.7.5-haoke.2`（`versionCode: 42`）
- **应用包名 / Application ID**：`me.zhanghai.android.files.haoke`
- **开源协议 / License**：[GNU General Public License v3.0 (GPL-3.0)](./LICENSE)
- **上游基线 / Upstream Baseline**：`zhanghai/MaterialFiles` `v1.7.5` (`93c333960aa897836ba3f215a19d0cb0de494db1`)

---

## 本版优化与新增功能 / Highlights

### 1. 冰川玻璃 · 通透拟态风全量界面重塑（Glacial Frosted Glass UI）
- **全新视觉语言与双模式适配**：浅色冰川通透渐变画布（`#DCEBFA -> #F2F6FC -> #E4F1F8`）配高对比度暗夜冰川深色主题（`values-night`），同步修复 `AppLocaleHelper` 上下文包装以避免冻结暗黑模式切换，并解除 Android 12+ 壁纸莫奈取色对品牌钴蓝的污染。
- **首页冰川存储与快捷工具卡**：集成异步 `StatFs` 实时容量进度条与四大高频工具入口（分类与最近、空间分析、网页快传、回收站），支持随文件列表向上滑动自然收起，兼顾颜值与大屏浏览空间。
- **全量弹窗、菜单与子页面统一**：统一面包屑钴蓝高亮胶囊、毛玻璃列表容器、光泽矢量文件夹与文件角标、高不透明防透字弹窗/溢出菜单及悬浮新建按钮，并覆盖分类浏览、空间分析、回收站、网页快传、PDF 阅读器、文本编辑器、设置与关于页。
- **全新同风格自适应应用图标**：重绘冰川玻璃透明渐变文件夹图标（Adaptive Icon 108dp 安全区居中 + 渐变背景 + Monochrome 单色矢量 + 全密度传统图标）。

### 2. 12 项核心增强功能与稳定性修复
- **安全回收站**：支持移至回收站、一键/单项还原、定时保留清理与彻底删除。
- **局域网网页快传（HTTP）+ 二维码**：手机一键开启本地 HTTP 文件服务并生成扫码二维码，电脑浏览器免装客户端互传文件与新建目录。
- **存储空间分析与清理**：目录占用可视化排行、可调阈值大文件扫描、基于三阶段 SHA-256 精确校验的重复文件检测与一键选中多余副本清理。
- **分类与最近文件**：按最近 7 天、图片、视频、音频、文档、压缩包、安装包快速检索并定位目录。
- **批量重命名 / 区间选择 / 目录项数 / 紧凑模式与网格列数**：大幅提升日常文件批处理与浏览效率。
- **多文件另存为（`SEND_MULTIPLE`）**：支持从其他应用一次分享多个文件直接保存至指定目录。
- **内置 PDF 阅读器**：基于系统 `PdfRenderer` 零三方大库实现流畅翻页与页码跳转。
- **文本编辑器增强**：支持查找与替换（区分大小写、逐个/全部替换）、行号显示与自动换行开关。
- **SMB / SFTP / 协议与上游缺陷修复**：修复 macOS SMB 签名 MIC 与 SMB3 加密回退、Windows NTFS Junction、SFTP 上传流水线、书签重命名/移动同步、弹窗输入法与流畅度问题。
- **Shizuku 单包与分包安装**：支持 `.apk` / `.apks` / `.xapk` / `.apkm` 通过 Shizuku 静默安装。

### 3. 语言策略、隐私纯净与签名更新校验
- **语言优先双语机制**：中文系统环境一律显示简体中文「质感文件」，其余系统语言自动切换标准英文「Material Files」。
- **零遥测与零广告**：完整剥离 Firebase 与 Crashlytics 依赖，无后台心跳、无设备画像收集。
- **浩科签名更新检测（v2 Ed25519）**：仅在首页前台稳定停留或手动点击「关于 → 检查浩科版更新」时通过 HTTPS 请求 `haoke.org` 签名更新元数据，内置固定 Ed25519 公钥校验签名/产品/包名/渠道/证书指纹/有效期与防回滚检查点，仅在用户主动点击「查看更新」后跳转外部浏览器版本页，绝不后台静默下载或强制安装。

---

## 构建说明 / Build from Source

需要 JDK 21 与 Android SDK（`compileSdk 37`、`buildToolsVersion 37.0.0`、`NDK 30.0.16248370`）：

```bash
# 运行全部 JVM 单元测试
./gradlew :app:testDebugUnitTest --no-daemon

# 构建 Debug QA 包
./gradlew :app:assembleDebug --no-daemon

# 构建 Release 正式包（需通过环境变量提供 STORE_FILE / STORE_PASSWORD / KEY_ALIAS / KEY_PASSWORD）
./gradlew :app:assembleRelease --no-daemon
```

---

## 开源归属与致谢 / Attribution & License

本项目基于 [Hai Zhang](https://github.com/zhanghai) 开发的开源项目 [Material Files](https://github.com/zhanghai/MaterialFiles) 进行二次开发与界面优化，遵循原项目的 **GNU General Public License v3.0 (GPL-3.0)** 协议发布。原始版权归原作者 Hai Zhang 所有，完整许可证正文见仓库根目录 [`LICENSE`](./LICENSE)。

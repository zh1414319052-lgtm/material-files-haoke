# 质感文件（Material Files）冰川玻璃动效规范（MOTION_SPEC）

## 1. 动效气质与基本原则

- **整体气质**：清透顺滑、克制跟手（Glacial Crisp & Fluid），杜绝粘滞过冲或廉价弹跳。
- **帧率与流畅度红线**：仅对 `translationY`、`scaleX/Y`、`alpha`、`rotation` 与轻量 Drawable 层执行硬件属性动画；严禁在 `RecyclerView` 滚动项上使用逐行实时模糊（`RenderEffect`）或主线程重布局动画。
- **系统减动效尊重**：遵循系统 `Settings.Global.ANIMATOR_DURATION_SCALE` 与应用内 `Settings.FILE_LIST_ANIMATION`；当动画缩放为 0 时直接跳过过渡直接落终态。

## 2. 元素级动效绑定表（绑定 `design.haoke-ui.json` 节点 ID）

| 场景 / 交互 | 绑定节点 ID / 组件 | 时长 | 曲线 / 物理参数 | 视觉行为 |
| --- | --- | --- | --- | --- |
| 顶部导航栏按钮点击 | `nav_menu_btn`、`nav_search_btn`、`nav_sort_btn`、`nav_more_btn` | 按下 `110ms` / 抬起 `160ms` | `FastOutSlowInInterpolator` | 轻触微缩至 `0.94f` + 冰蓝波纹反馈，抬起恢复 `1.0f` |
| 首页冰川存储卡片滚动收起 | `storage_glass_card`（AppBarLayout 顶部折叠区） | 跟随手势实时 | 1:1 滚动联动（`scroll|snap`） | 向上滑动列表时平滑随顶栏收起，释放完整文件列表视野；回到顶部自然滑出 |
| 存储容量进度条更新 | `storage_fill` | `320ms` | `DecelerateInterpolator(1.6f)` | 异步 `StatFs` 读数就绪后平滑过渡进度条宽度，不跳变 |
| 四个快捷工具瓷砖点击 | `tile_categories`、`tile_analysis`、`tile_http`、`tile_recycle` | 按下 `110ms` / 抬起 `150ms` | `FastOutSlowInInterpolator` | 触控轻压 `scale = 0.96f` + `alpha = 0.92f`，抬起快速回弹并启动对应功能页 |
| 路径面包屑高亮胶囊切换 | `breadcrumb_bar`、`crumb_active_pill` | `180ms` | `FastOutSlowInInterpolator` | 水平平滑滚至当前激活目录胶囊，激活项渐变切换为钴蓝高亮胶囊 |
| 文件列表项入场与切换 | `file_list_glass_card` 内列表行 | `180ms` | `FastOutSlowInInterpolator` | 沿用优化后的轻入场淡入与 DiffUtil 局部刷新，不阻塞快速滑屏 |
| 悬浮钴蓝新建按钮展开 | `fab_add`（`ThemedSpeedDialView`） | `200ms` | `FastOutSlowInInterpolator` | 主按钮 `+` 图标旋转 `135°` 变 `×`，背景透明冰川遮罩淡入，子项新建文件/文件夹错峰上浮 |
| 顶部溢出菜单与行内右键菜单 | `overflow_menu_card`（`PopupMenu`） | 进入 `140ms` / 退出 `100ms` | `DecelerateInterpolator` / `AccelerateInterpolator` | 锚点缩放 `0.92 -> 1.0` + 透明度 `0 -> 1`，高不透明（99%/98%）无透字干扰 |
| 模态弹窗入场与退场 | `modal_dialog_card`（`MaterialAlertDialog`） | 进入 `180ms` / 退出 `130ms` | `FastOutSlowInInterpolator` | 居中轻缩 `0.94 -> 1.0` + 透明度 `0 -> 1`，背景遮罩 `45%` 渐变 |
| 暗黑模式与语言切换 | 全局 `AppActivity` | 系统平滑重建 | `windowAllowEnterTransitionOverlap` | `AppLocaleHelper` 不冻结 `uiMode`，日/夜切换全页面（含弹窗、抽屉、子页）同步生效 |

# Lemon Cleaner (Kotlin Multiplatform Native)

基于 Tencent Lemon Cleaner 的功能与交互实现的 Kotlin Multiplatform 纯 Native 移植，支持 macOS arm64、Linux arm64/x64、Windows x64，应用二进制不包含 JVM。

## 功能实现

- **一键清理**：按当前平台加载清理规则，扫描系统垃圾、应用垃圾和上网垃圾，支持分类统计、进度展示、后台执行、取消以及清理前二次确认。
- **大文件清理**：按阈值扫描文件并按大小排序，支持目录选择、批量选择、移入回收站，以及将选中文件搬家到其他目录或外置磁盘。
- **重复文件清理**：按文件大小和完整内容指纹分组，支持逐组/批量勾选，默认不选中任何文件。
- **相似照片清理**：JPEG/PNG/WebP 使用 ThorVG 解码后计算 8×8 dHash 与平均色进行画面相似度分组，其余格式回退到大小与内容签名分组；分组结果设上限以保护界面性能。
- **隐私清理**：清理 Chrome、Chromium、Firefox、Edge、Brave、Vivaldi、Opera 的缓存、Cookies、历史记录及 GPU 缓存路径。
- **应用卸载**：
  - macOS：扫描 `/Applications/*.app`，解析 `Info.plist` 并清理对应用户残留。
  - Linux：扫描 `.desktop` 与应用残留；检测到 Flatpak/Snap 已安装时调用对应包卸载器。
  - Windows：枚举 HKCU/HKLM 64/32 位 Uninstall 注册表、MSI 产品和 Program Files 应用，清理应用目录、残留及卸载注册表项。
- **启动项管理**：
  - macOS：LaunchAgents、LaunchDaemons、LoginItems。
  - Linux：用户/系统 autostart 与 systemd unit 配置。
  - Windows：HKCU/HKLM Run、RunDisabled 与用户/公共启动文件夹。
  - 支持停用、恢复启用和移除；系统级或不可写项目保持只读并返回原因。
- **磁盘空间分析**：以 TreeMap 展示目录占用，支持逐级进入子目录、缓存分析结果和保持滚动位置；常规文件按逻辑大小与分配块的最小值统计，Windows 使用实际压缩/分配大小，避免稀疏虚拟磁盘产生错误占用统计。
- **系统信息**：通过 `sysinfo-kmp` 采样 CPU、内存、交换空间、磁盘卷、网络速率/接口、CPU 型号与核心数、主板/设备、温度传感器、系统版本和运行时间。
- **清理规则**：按平台展示规则分类、条目、动作、路径数量及默认选中状态。

## 实现结构

- **UI 层**：使用 Compencil 实现紧凑首页与展开后的工具网格/功能页面导航；列表采用分页或虚拟化渲染，图标栅格化后缓存为位图，提升软件渲染性能。
- **状态与任务层**：各功能由 `commonMain` 中的控制器持有扫描结果、选择状态和进度状态；扫描与清理运行在后台协程中，离开页面后任务继续执行，标题栏显示后台任务入口。
- **清理引擎**：规则使用 Kotlin DSL 定义，内置路径模板展开、过滤条件、安全校验和任务取消机制；清理、卸载、隐私清理默认使用 `Disposition.TRASH` 移入回收站，文件搬家仅在目标写入成功后移除源文件。
- **文件与平台层**：文件遍历和读写基于 FileKit 与平台原生接口；磁盘扫描使用平台快速目录遍历；macOS/Linux 使用系统回收站目录，Windows 通过 `SHFileOperationA` 移入回收站。
- **窗口实现**：macOS/Linux 使用 Compencil SDL 窗口宿主与 HarfBuzz/ThorVG 文本引擎；Windows 使用独立 Win32 窗口宿主与 GDI 软件渲染，并以 GUI 子系统链接，启动时不显示控制台窗口。
- **规则库**：按 macOS、Linux、Windows 分别提供清理规则，包含系统缓存/日志、开发工具缓存、浏览器缓存与平台临时文件；规则项默认只在安全范围内使用，危险或管理员目录标记为手动勾选。

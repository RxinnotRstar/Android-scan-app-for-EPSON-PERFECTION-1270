# SCAN APP FOR EPSON PERF 1270

一款专为 **Epson Perfection 1270**（USB `04b8:0120`）打造的安卓原生 USB 扫描仪应用。支持普通用户免 Root 使用，并针对该机在 1200 DPI 下的硬件梳齿伪影、几何偏差和彩条问题做了底层驱动修复。

- **作者**：Rxinns、【AI】Kimi
- **包名**：`com.rxinns.epson1270`
- **当前正式版本**：`v2.2.0`（`versionName 2.2` / `versionCode 7`）
- **运行要求**：Android 8.0（API 26）及以上，支持 USB Host 的设备（64 位 arm64-v8a 系统），Epson Perfection 1270 扫描仪。已在 Android 13（MIUI 14）和 Android 8.1（API 27，小米平板 4）真机实测通过。

## 直接下载安装

前往本仓库的 **Releases** 页面下载最新正式版 APK（发布附件附带 SHA-256 校验值）。应用使用发布密钥签名，安装后打开点击「检测设备」，在系统弹窗中允许 USB 访问即可使用。

使用前建议关闭正在占用扫描仪的其他扫描软件（例如电脑端 chroot 或 Termux 里的 NAPS2 / `scanimage` 后台），避免 USB 会话争抢。本 App 不需要 Root 授权，也不需要给第三方 App 设置 SELinux permissive。

## 核心亮点

### 1. 底层修复的 SANE snapscan 驱动

- **免 Root USB 桥接**：App 通过 Android 官方 `UsbManager` 弹窗获取权限和设备 fd，用 Unix socket 的 **`SCM_RIGHTS`** 把 fd 传给沙盒内的 `scanimage`。
- **绕开 libudev 权限死结**：标准 libusb 初始化时会启动 udev 热插拔监控，在严格 Enforcing 下被 SELinux 拒绝导致 `libusb_init` 返回 `-99`。本项目使用 `LIBUSB_OPTION_NO_DEVICE_DISCOVERY` 跳过该步骤，并用 `libusb_wrap_sys_device` 直接接管系统已授权的 fd。
- **1200 DPI 梳齿根治**：Epson 1270 在 1200 档使用两排物理错开约 84.7 微米的 CCD 感光行交错输出，固件未做行对齐，造成锐利边缘奇偶列错 4 行的栅栏状梳齿。驱动内置 `StaggerAligner` 对齐奇偶行，600 DPI 不受影响。上游 SANE MR 见：[sane-project/backends!1147](https://gitlab.com/sane-project/backends/-/merge_requests/1147)。
- **几何、校准与幅面修复**：修正位置坐标比例错误（请求面积不再放大 4/3）、默认关闭会产生竖纹的白校准、放开 `Flatbed` source 参数，横向扫描宽度上限按实测安全值设定。

### 2. 实时流式预览与近邻缩放

- **边扫边看**：扫描时先输出裸行 PNM 流，`LivePnmPreview` 随写随读已落盘的完整扫描行并即时画入预览。开始扫描后经过预热/校准，上方已经扫出的部分会不断向下增长；下方蓝色/琥珀色状态卡同步显示行数进度百分比。
- **无插值近邻缩放**：`PreviewView` 设置 `setFilterBitmap(false)`，双指捏合、鼠标滚轮缩放均保持硬边像素，方便检查扫描网点与梳齿。支持单指拖动、双击切换视图，并处理了双指抬手防瞬移。

### 3. 省内存的高低清切换

- **流式存图与原图落盘缓存**：存相册与重存全程使用文件流写入，不再把数百 MB 的大图一次性读成字节数组；RAM 只常驻压缩缩略图，全尺寸原图以文件形式缓存于私有目录，全幅 1200 DPI PNG 不触发 OOM。
- 下方尺寸栏固定显示**原图真实宽高**，格式为 `原图宽 × 原图高 像素（预览尺寸：xx%）`：百分比是缩略图相对原图的线性尺寸比例，切到原图后显示 `100%`。
- 缩略图放大超过上限（4 倍适应倍率）后，后台从压缩原图主数据解码完整全幅原图（限制最大像素量保护低内存设备），替换时保持屏幕中心在图中的相对坐标和缩放比例，画面中心不跳动；原图缩回最小倍率时自动切回缓存缩略图。

### 4. 全屏沉浸预览（适配刘海/挖孔屏）

- 预览框右上角的小四角图标进入黑底全屏预览。全屏页从原图压缩主数据解码**完整幅面**图像（不做局部裁切），解码期间屏幕正中显示「正在加载完整原图…」。
- 使用 `WindowInsetsController` 隐藏系统栏实现沉浸模式，同时按 `DisplayCutout` 安全区给图像容器加内边距：背景纯黑延伸进刘海区域，扫描图像本身不会被挖孔挡住。
- 进入全屏立即弹出 Toast 提示按返回键退出；按系统返回键退回主界面。

### 5. 保存、分享与一键清理

- **保存位置**：内部存储 `Pictures/EPSON PERFECTION 1270/`。
- **文件命名**：`SCAN-yyyyMMdd-HHmmss.jpg`（PNG 格式为 `.png`），自动写入系统媒体库。
- **6 种输出格式**：
  - `PNG（原始数据）`：无损编码；
  - `100% JPG（300 DPI 以下推荐）`、`95% JPG（600 DPI 推荐）`：采用 4:4:4 无色度抽样保证细字与边缘颜色；
  - `80% JPG（1200 DPI 推荐）`（默认）、`50% JPG`、`20% JPG`。
  - 扫描中途先走无损 PNM 传输保证实时预览准确，扫完后由内置流式转码工具按所选质量输出最终文件。
- **长按预览图菜单**：提供「重新保存原图」和「分享原图」。若磁盘文件已被外部删除，会用 RAM 里的压缩原图字节重建一份再保存或分享。
- **外部删除感知与一键删除**：每次切回 App（`onResume`）都会检查主扫描文件是否被外部工具删除；若已删除或按下「删除」按钮清理后，「用其他应用查看原图」按钮禁用并变为 **「原图已删除」**。按下「删除」会一并清空 RAM 缓存、预览与本次扫描写入相册的所有副本（含重新保存产生的副本）和临时文件。

### 6. i18n 与细节界面

- 自动检测设备语言：中文系统使用中文，其他或未知语言默认回退英语。
- 标题栏右上角 `⋮` 菜单内置语言项：中文显示 `语言 / Language`，英文显示 `Language`；点击在中英文之间切换，切换后预览缓存仍保留。
- 界面首屏无需滚动即可看到「查看原图 / 删除」按钮与最近 6 行日志（完整日志实时写入 App 私有目录 `files/app_debug.log` 方便排错）。
- 状态卡按状况变色：就绪蓝、扫描/编码琥珀黄、完成绿、异常或未检测到红；设备 USB 路径合并显示在状态卡内。
- 参数输入具备明确的启用/禁用状态：扫描中锁定 DPI、色彩、格式与长宽输入，并禁用检测、重连和删除，只保留「停止」。

## 编译与仓库自包含说明

仓库自带已精简并打好补丁的 `assets/rootfs.tar.gz`（约 17MB，含 `scanimage`、补丁版 `libsane-snapscan.so`、固件 `esfw3e.bin`、桥接启动器 `usbfd_exec` 和转码工具 `pnm2img`）以及 proot 二进制，日常改 Java / 资源文件**不需要重新编译 SANE**。

环境需求：Linux、JDK（`javac`/`keytool`）、`zip`、`bash`、Android SDK（`build-tools` 和 `android-34` 平台包）。默认读取 `/workspace/Android_build_tools/sdk`，可通过环境变量覆盖：

```bash
export ANDROID_SDK_ROOT=/path/to/android-sdk
bash build.sh
```

输出文件：

```text
dist/SCAN APP FOR EPSON PERF 1270.apk
```

### 签名优先级

1. 项目根目录自建 `keystore.properties`（已加入 `.gitignore`）：

   ```properties
   storeFile=/absolute/path/to/release.keystore
   keyAlias=release
   storePassword=你的密码
   keyPassword=你的密码
   ```

2. 本机工作区默认发布密钥（如果存在）。
3. 都没有时在 `build/` 目录自动生成临时调试密钥，保证任何环境拉下来都能编出**已签名可安装**的 APK。仓库本身绝不提交私钥和密码。

### 提交纪律：每次编译成功后才产生提交

本仓库维护规则要求：**任何文件改动（哪怕一个字）也必须先跑过一次成功编译，才能提交上传到 GitHub**。

- `build.sh` 使用 `set -euo pipefail`，只有编译、dex、打包、对齐、签名、`apksigner verify` 和内容检查全部通过后，末尾才会执行 `publish_after_build.sh`。
- 编译任一步失败都会立即中止，不会执行 `git commit` 或 `git push`。
- 成功构建后，脚本把当前所有源码改动合并成一次提交推送。可用 `BUILD_COMMIT_MSG="提交说明"` 指定信息，或在普通本机测试时用 `SKIP_PUBLISH=1 bash build.sh` 仅编译不上传。
- **RikkaHub Agent 工作区特别提示**：该 Agent 的 proot 带 `--link2symlink`，会导致工作区 proot 内的 Git 写 loose object 失败。在此环境下用 `SKIP_PUBLISH=1 bash build.sh` 跑完确认 `BUILD SUCCESS` 后，立即在**原生 chroot 或宿主 shell**（不经过 link2symlink proot）执行 `git add -A && git commit && git push`。普通电脑原生 Linux 无此限制。仓库发布脚本在 `git add` 失败时会明确报错退出，不会静默当成无改动。

## 稳定性与低版本适配（v2.2.0）

- **支持 Android 8.0 / 8.1（API 26/27）**：最低支持版本由 Android 12 降至 Android 8.0（覆盖 Android 8.1）。USB fd 传递改由 JNI 原生 `sendmsg`（SCM_RIGHTS）完成，替代 Android 12 才有的 `Os.sendmsg`；相册写入针对 API 29 以下分支处理并提前申请存储权限；签名启用 v2 方案。
- **单任务状态机与进程组治理**：所有扫描由独立进程组包装器（纯 syscall 静态编译）启动；取消时先发 SIGINT 让 scanimage 优雅取消、超时强杀整个进程组，再自动执行 USB 总线复位与重连。每次任务使用独立工作目录，杜绝并发踩踏。
- **中断保护**：扫描中切换中英文或配置变化不再丢失后台任务，界面自动挂回；App 启动自动清理上次异常退出遗留的孤儿进程与临时目录。
- **提前结束并保留已扫图像**：长度设长时可扫到目标位置直接按「停止」，已获取的像素会自动裁齐行数、拼成标准完整图并以 `SCAN-PART-` 文件名保存到相册。
- **原生编译组件**：`libusbfd.so`（JNI 发 fd / 进程组信号 / USB 复位）与 `libjobexec.so`（进程组启动包装器）均由 `build.sh` 用 NDK sysroot 自动交叉编译。

## 原生辅助组件与目录说明

- `usbfd_exec.c`：guest 内连接 abstract socket，用 `recvmsg(SCM_RIGHTS)` 接收 USB fd，清除 `FD_CLOEXEC`、设置 `SNAPSCAN_USB_FD` 后 `execv` 启动 `scanimage`。静态编译后位于 rootfs 的 `/usr/bin/usbfd_exec`。
- `pnm2img.c`：按行把 P5/P6 PNM 转为 JPEG 或 PNG，内存只占一行像素；二进制位于 rootfs 的 `/usr/bin/pnm2img`。
- `assets/rootfs.tar.gz` 不含 4 个顶层软链接（`bin`/`lib`/`sbin`/`localtime`），由 App 解压后调用 `Os.symlink` 以 App 身份创建，彻底规避 Android `toybox tar` 的安全检查报错。

## 许可与致谢

- 应用内 `libsane-snapscan` 基于 SANE `snapscan` 后端（GPL-2.0+）修改，本仓库根目录附带 GPL 许可证文本 `LICENSE`；`scanimage` 同样遵循 SANE 项目许可。
- 驱动后端与 SANE 上游 MR 亦已提交开源社区。作者：**Rxinns、【AI】Kimi**。

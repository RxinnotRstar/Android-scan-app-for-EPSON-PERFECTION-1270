# SCAN APP FOR EPSON PERF 1270

面向 **Epson Perfection 1270** 的安卓免 Root USB 扫描 App（包名 `com.rxinns.epson1270`）。

- 纯 Android `UsbManager` 授权拿 fd，通过 Unix socket **`SCM_RIGHTS`** 传给沙盒内的 `scanimage`。
- **不依赖 Root、不需要 `su`、不需要 SELinux permissive、不用 LD_PRELOAD**。
- SANE `snapscan` 驱动补丁：跳过 libudev 热插拔 netlink（`LIBUSB_OPTION_NO_DEVICE_DISCOVERY`，修复严格 Enforcing 下 `libusb_init=-99`），用 `libusb_wrap_sys_device` 接管已授权的 fd，并内置双排 CCD 行对齐与几何修正（根治 1200 DPI 梳齿与几何偏差）。

## 主要功能

- **实时边扫边显示**：扫描阶段先输出裸行 PNM 流，`LivePnmPreview` 随写随读已落盘的完整扫描行画入缩略预览；扫完再由内置 `pnm2img`（基于 `libjpeg`/`libpng`）流式转码成目标格式，内存只占一行像素。
- **近邻缩放预览**：双指捏合、鼠标滚轮缩放均关闭插值过滤（`setFilterBitmap(false)`），方便看原像素；支持单指拖动、双击切换。
- **高低清自动切换与省内存**：
  - 常驻 RAM 的只有**压缩字节数组**（压缩缩略图 + 压缩全尺寸原图），不常驻全尺寸未解压大图。
  - 缩略图最多放大到 4 倍适应倍率，越过上限自动切到原图模式，底部“非原图”提示文字同步消失；原图模式用 `BitmapRegionDecoder` 只解码可视区域分块（约 3MP 上限）。
  - 原图缩回最小适应倍率时自动释放分块解码器和临时像素块，重新载入压缩缓存的缩略图。
- **长按预览图菜单**：重新保存原图、分享原图（当磁盘副本已不存在时会先用 RAM 里的压缩原图字节重建一份再分享）。
- **一键删除**：清除 RAM 内的压缩缓存/解码器，并删除本次扫描写入相册的所有结果（包括重新保存产生的副本）与临时文件。
- **保存位置与命名**：`内部存储/Pictures/EPSON PERFECTION 1270/SCAN-yyyyMMdd-HHmmss.jpg`（PNG 则为 `.png`）。
- **输出格式**：PNG（无损原始数据）、100% JPG、95% JPG、80% JPG、50% JPG、20% JPG（JPEG 由 `pnm2img` 编码；100%/95% 使用 4:4:4 无色度抽样）。
- **i18n 与顶部菜单**：自动检测设备语言，中文设备用中文，未知/其他语言默认英语；右上角 `⋮` 菜单内的语言项文案为 `{当前语言的“语言”} / Language`（中文显示 `语言 / Language`），点击在中英间切换。
- **状态卡片变色**：就绪蓝、扫描/编码琥珀黄、成功绿、异常/未检测到红；设备 USB 路径合并显示在状态卡内。
- **按钮状态**：扫描中禁用参数修改、检测、重连与删除，仅保留停止与查看既有结果；无数据时删除/查看不可用。

## 一键编译（拉下来即可编）

仓库自带精简好的 `assets/rootfs.tar.gz`（内含打过补丁的 `libsane-snapscan`、固件 `esfw3e.bin`、`scanimage`、`usbfd_exec`、`pnm2img`），因此日常改 Java/XML **不需要重新编译 SANE**。

环境要求：Linux（已在 Ubuntu ARM64 实测；x86_64 桌面可自备 SDK build-tools）、`javac`、`zip`、`keytool`、`bash`，以及 Android SDK（含 `build-tools` 和 `platforms/android-34`）。本机默认 SDK 路径 `/workspace/Android_build_tools/sdk`，也可通过环境变量指定：

```bash
export ANDROID_SDK_ROOT=/path/to/sdk
bash build.sh
```

构建产物位于：

```text
dist/SCAN APP FOR EPSON PERF 1270.apk
```

### 签名行为

优先级：
1. 项目根目录（被 `.gitignore` 忽略）的 `keystore.properties`：

   ```properties
   storeFile=/absolute/path/to/release.keystore
   keyAlias=release
   storePassword=...
   keyPassword=...
   ```

2. 本机工作区已有的 `rxinns-release.keystore`（如果存在）。
3. 前两者都没有时，自动在 `build/` 下生成临时调试 keystore，保证任何机器 clone 后都能直接产出**已签名可安装**的 APK。仓库不会提交任何私钥或密码。

## Git 提交纪律：先编译成功，再提交上传

本仓库按维护者的要求执行严格规则：

- **只有 `build.sh` 完整跑完（编译、dex、打包、zipalign、签名、`apksigner verify`、内容核对全部通过）之后**，脚本末尾才会调用 `publish_after_build.sh`。
- `build.sh` 使用 `set -euo pipefail`：任何编译或打包步骤失败都会立即退出，**绝不会执行 git commit 或 push**。
- 成功构建后，会把当前所有源码改动**合并成一次提交**推送到 `origin` 当前分支；没有改动或没有配置 `origin` 时自动跳过推送。
- 提交信息可通过 `BUILD_COMMIT_MSG="说明"` 指定；本地只想测试编译不想推送时可显式 `SKIP_PUBLISH=1 bash build.sh`。

因此 GitHub 历史里的每一个提交都对应一次实测编译通过、拉下来即可直接复编的状态。

> **RikkaHub 工作区沙盒特别说明**：本 Agent 的 workspace proot 启用了 `--link2symlink`，会把 Git 写 loose object 时的 `link()` 模拟成特殊链接导致对象落盘报 ENOENT。在该工作区内构建时使用 `SKIP_PUBLISH=1 bash build.sh`（或照常让它尝试、失败后不产生提交），并在确认 `BUILD SUCCESS` 后立刻到**原生 chroot / 宿主 shell**（不经过 link2symlink proot）执行 `git add -A && git commit && git push`。普通电脑上的原生 Linux shell 没有此限制，`bash build.sh` 会自动完成「先编译成功、后一次提交并推送」。


## 原生辅助程序与源码说明

- `usbfd_exec.c`：guest 内连接 abstract socket，用 `recvmsg(SCM_RIGHTS)` 接收 fd、清 `FD_CLOEXEC`、设置 `SNAPSCAN_USB_FD` 后 `execv` 成 `scanimage`。以 `aarch64-linux-gnu-gcc -static -O2` 静态编译，二进制已打包在 rootfs 内。
- `pnm2img.c`：按行把 P5/P6 PNM 转成 JPEG（`libjpeg`）或 PNG（`libpng`），动态链接 rootfs 内已有的库。二进制同样已打包在 rootfs 内。
- `assets/rootfs.tar.gz` 内含 GPLv2+ 的 SANE `libsane-snapscan`（含本项目驱动桥接补丁与上游客栈修复），仓库根目录附有 GPL 许可证文本 `LICENSE`（LICENSE 同时涵盖衍生驱动部分）。

## 已实测环境

- Redmi Note 12 Turbo（marble），Android 13 / MIUI 14，SELinux **严格 Enforcing**，无 Root 参与 App 运行。
- 已验证全幅 1200 DPI A4 彩色扫描出图、扫描中途实时预览随传输进度增长、自动入相册（Pictures）与预览显示。

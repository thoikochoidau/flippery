<div align="center">

<img src="docs/icon.png" alt="flippery app icon" width="120" height="120" />

# flippery

**All-in-One Pure-OLED Cover OS Xposed/LSPosed Module & 1-Click Root Provisioner**  
*Built specifically for the Samsung Galaxy Z Flip 5 (`SM-F731B`) running Android 16 / One UI 8.5 (SDK 31–36)*

![Platform](https://img.shields.io/badge/Device-Galaxy%20Z%20Flip%205%20(SM--F731B)-black?style=flat-square&logo=samsung)
![Android](https://img.shields.io/badge/Android-16%20%7C%20One%20UI%208.5-3DDC84?style=flat-square&logo=android&logoColor=white)
![License](https://img.shields.io/badge/License-GPL--3.0--or--later-blue?style=flat-square)
![Root](https://img.shields.io/badge/Requires-Root%20%2B%20LSPosed%2FVector-red?style=flat-square)

**[English](#-english)** • **[Tiếng Việt](#-tiếng-việt)**

</div>

---

## 🇬🇧 English

> [!WARNING]
> **Always back up your data before installing or using this software.**  
> `flippery` is built for personal use and is provided **"AS IS"**, without warranty of any kind, express or implied. Because it requires root privileges and hooks core Android/One UI system processes (`system_server`, `com.android.systemui`), modifying system behavior can cause bootloops, crashes, data loss, voided manufacturer warranty, or a tripped Samsung Knox e-fuse (`0x1`). You assume full responsibility for installing, building, or running this software on your device.

### Table of Contents
- [Overview](#overview)
- [Prerequisites](#prerequisites)
- [Installation Guide](#installation-guide)
- [Everyday Controls & Customization](#everyday-controls--customization)
- [Revert & Recovery](#revert--recovery)
- [Privacy & Permissions](#privacy--permissions)
- [For Maintainers (Building from Source)](#for-maintainers-building-from-source)
- [Legal & Trademarks](#legal--trademarks)

### Overview
**flippery** transforms the outer cover display (Display 1) of the Galaxy Z Flip 5 into a full standalone primary phone experience—ideal for single-screen daily driving or devices with a damaged inner display.

#### Key Capabilities
- **Cover Split-Screen & Multi-Window:** Retargets Samsung's `StageCoordinator` and split-screen divider to Display 1 with live real-time dragging, center snapping, and dismiss gestures.
- **Primary Display Routing (`D1 = D0`):** Treats Display 1 as the primary display when the inner screen is off, complete with a live kill-switch (`coversplit_d1_as_d0`).
- **Dynamic Notch-Free Bounds & Full Rotation:** The camera cutout is projected from the **stock panel** onto whatever custom `wm size` resolution and rotation is active, so apps, the cover launcher, the app-grid widget and every panel stay clear of the lenses in all 4 rotations (`0° / 90° / 180° / 270°`) — no resolution reserves a notch where there are no cameras.
- **Interactive Gestures & 60fps Transitions:** Real-time finger-following swipe-to-home from the bottom bar, swipe-and-hold for Recents, swipe-up-to-unlock (raises the cover PIN pad straight from the lock screen), and a dedicated left-side hide-keyboard bar.
- **OLED Control Center & Notification Shade:** Full-screen cover Quick Panel unlocking all inner-screen QS tiles; split top-edge swipe (left = Notifications, right = Controls); customizable background/blur/photo, tile grid, app shortcuts, brightness bar, and media player card (Top / Mid / Bottom, height, vertical offset, full album art).
- **OLED Lockscreen, Clock & Touch Lock:** Monochrome OLED passcode bouncer, customizable cover Home/AOD clock, adaptive floating clock, and dual-volume-hold touch input lock with a lock indicator beside the clock.
- **Native Cover Apps Grid, Spotlight & Widgets:** Persistent Name/Recent/Fav tabs, Grid/List views, drag-and-drop folder editing, Spotlight search, built-in Samsung DeX enabler, persistent Apps Grid & widget auto-restore watchdog (`ensure_apps_grid.sh`), and optional `1x1` / `2x1` Crypto & Fear & Greed widgets.
- **Live Display 0 ↔ Display 1 Swap (`d0d1swap/` companion module):** Mirror and drive the full inner Android display (Display 0) directly inside the notch-safe Cover Screen rectangle, toggled via a round top Control Center button or dedicated stock Control Center button, with transparent minimal 3-button cutout navigation (`Back` / `Home` / `Recents`), persisted swap state across wake/reboot, and zero-lock transitions.
- **Native Kernel Touch Port (`touch_port`):** Ports the exact native Cover Screen input pipeline directly to Display 0 using `/dev/uinput` (`sec_touchscreen` -> `port=131`) + `EVIOCGRAB` on `sec_touchscreen2` — full hardware 120Hz/240Hz digitizer rate, zero Java/Binder lag, zero Display 1 gesture-monitor pilfering, and instant release on swap-back, Camera, Lockscreen/AOD, or Touch Lock.
- **Systemwide Hinge Disabler (`hinge_lock`) & Rotation-Aware Volume Flip (`vol_flip`):** Native ARM64 `EVIOCGRAB` daemons that disable hardware hinge/Hall sensors (`flip`, `certify_hall`, `akm-digital-hall`) systemwide from boot (`flippery_hinge_disabled=1`) and dynamically flip the physical volume buttons (`gpio_keys_flex` / `pmic_resin_flex`) based on live display rotation (`0°`/`270°` flipped, `90°`/`180°` normal — top/right is always Volume Up, bottom/left is always Volume Down, with stuck-key protection and full Touch Lock combo support).
- **Unified Global Force-Rotate & Upright AOD/Lockscreen:** Replaces the stock Control Center Rotate tile across both displays with Cover-aligned accelerometer tracking in `STATE_DUAL`, hard-pinned locked rotation (`fixedToUserRotation=2`, never gets trapped sideways after swapping), and upright-locked AOD & Cover Lockscreen widgets.
- **Zero-Lock Cover Camera Handoff:** Launching Samsung Camera from swapped D0 drops cleanly to `STATE_CLOSED (0)` without locking the phone for true Cover QuickShot orientation (`0°/90°/180°/270°`) and automatically swaps back to D0 on exit.
- **1-Click Root Provisioner:** In-app dashboard (`KaboomActivity`) for live status checks, applying/reverting modules and display presets, and safe SystemUI-only restarts.

### Prerequisites
- **Device:** Samsung Galaxy Z Flip 5 (`SM-F731B`) running Android 16 / One UI 8.5.
- **Root Access:** Unlocked bootloader + root (KernelSU / Magisk / APatch) with Zygisk + LSPosed/Vector (or use the built-in 1-click installer).
- **Backup:** Full data backup and verified ADB/recovery access before modifying system modules.

### Installation Guide

#### Option 1: Quick Start (Recommended – 1-Click Setup with DFRoot & KernelSU)
1. **Download & Install the APK:**
   - Grab the latest `flippery` APK from the [**Releases**](https://github.com/thoikochoidau/flippery/releases/latest) page and install it.
2. **Root & Configure Auto-Root:** This build targets a **KernelSU**-rooted Galaxy Z Flip 5, using **DFRoot** to gain root on the stock `SM-F731B` kernel; link DFRoot into KernelSU and enable automatic re-rooting on every boot. *(Install these from their own official upstream sources — no download links are bundled here.)*
3. **Grant Root Access:** Open **KernelSU** and grant Superuser (root) permission to **flippery**.
4. **Activate:** Open **flippery**, review the live status indicators, tap the main action button (`let's fucking go`), reboot once when prompted, and enjoy.

#### Option 2: Manual LSPosed / Vector Setup
1. Install the `flippery` APK (`CoverSplit.apk`).
2. Open **LSPosed / Vector**, enable **flippery**, and confirm the scope:
   - **Required:** `com.android.systemui`, `android` (System Framework), `com.sec.android.app.launcher` (cover Home bar, swipe-to-Home / Recents & unlock gestures)
   - **Optional (DeX features):** `com.android.settings`, `com.samsung.android.smartmirroring`
   - **Optional (cover selfie preview mirror):** `com.sec.android.app.camera`
   - > [!NOTE]
     > The module already declares this scope, so LSPosed / Vector normally pre-selects these apps — just confirm them. The cover launcher (`com.sec.android.app.launcher`) is now **required**: the cover Home bar, swipe-to-Home, swipe-and-hold Recents and the unlock swipe all depend on its hooks.
3. Reboot once to activate the `android` (`system_server`) and launcher hooks. Subsequent SystemUI-only updates require just a SystemUI restart.

### Everyday Controls & Customization
- **Control Center & Notifications:** Pull down from the top-right for Controls, or top-left for Notifications. Tap the header **Edit** (pencil) button to customize background, tiles, app shortcuts, brightness, and media player position/height/offset.
- **Apps Grid Widget:** Add the **flippery Apps** widget to the cover screen; tap **Edit** to toggle `TAP / DRAG / GROUP` modes or configure layout, borders, and folders.
- **Navigation:** Swipe up from the bottom home bar for finger-following Home; swipe up and hold for Recents; tap the left-side bar to dismiss the keyboard. From the lock screen, swipe up from the bottom bar to raise the cover PIN pad.
- **Touch Lock:** Hold **Volume Up + Volume Down** together to lock/unlock touch input (indicated by the lock icon beside the floating clock).

### Revert & Recovery
If a firmware update breaks a hook or you want to restore stock behavior:
1. Tap **Revert** inside the **flippery** app (runs `kaboom.sh revert`).
2. Or disable **flippery** in **LSPosed / Vector**.
3. If needed, boot into Safe Mode or use root shell/ADB to remove:
   ```bash
   rm -rf /data/adb/modules/no_cover_decor /data/adb/modules/zflip_dex_enabler
   ```

### Privacy & Permissions
- **Zero telemetry, ads, tracking, or analytics.** All preferences are stored locally on-device (`Settings.Secure` / `Settings.Global`).
- `INTERNET` & `ACCESS_NETWORK_STATE`: Used exclusively by the optional Crypto & Fear & Greed widgets to fetch public market data from `api.binance.com`, `api.coingecko.com`, and `api.alternative.me`. No personal or device identifiers are transmitted.
- **Root (`su`):** Used solely when the user explicitly triggers provisioning, preset, revert, or SystemUI restart actions in `KaboomActivity`.

### For Maintainers (Building from Source)

<details>
<summary>Click to expand Build & Public Release Checklist</summary>

1. **Requirements** (Termux on-device or Linux with Android SDK build-tools):
   - JDK 11+ (`javac`), `d8`, `aapt`, `zipalign`, `apksigner`, `keytool`
   - Android platform `android.jar` and a locally supplied `framework-res.apk` (*never commit proprietary Samsung files or decompiled SystemUI assets to a public repo*).
2. **Replace the Debug Keystore:**
   Generate a permanent private release keystore once and keep it outside your public git repo so users can upgrade in place without losing LSPosed scope:
   ```bash
   keytool -genkeypair -v -keystore flippery-release.jks -alias flippery \
     -keyalg RSA -keysize 4096 -validity 10000
   ```
3. **Third-Party Archives (`assets/kaboom/`):**
   Do not commit prebuilt third-party `.tar` binaries (`zygisk_vector.tar`, `zygisksu.tar`) without including their upstream `LICENSE`/`NOTICE` files and source links, or ship a Lite (module-only) APK alongside a Full (1-click bundle) APK.
4. **Build & Verify:**
   ```bash
   ./build-mac.sh          # macOS / Linux  -> out/flippery.apk
   # or, on-device in Termux:
   bash build.sh           # -> build/CoverSplit.apk
   ```
   Output is verified via `apksigner verify`. A prebuilt, debug-signed APK is attached to each GitHub **Release**; verify its `sha256sum` against the release notes and your firmware build number before flashing.

</details>

### Legal & Trademarks
- **Author & Affiliation:** `flippery` is an independent, unofficial community project by **yung bae** (Instagram [`@ruination111`](https://www.instagram.com/ruination111) · Facebook [`thoikochoidau`](https://www.facebook.com/thoikochoidau) · GitHub [github.com/thoikochoidau](https://github.com/thoikochoidau)). It is not affiliated with, endorsed by, sponsored by, or officially connected to Samsung Electronics Co., Ltd. or Google LLC.
- **Trademarks:** Samsung, Galaxy, Galaxy Z Flip, One UI, and Samsung DeX are registered trademarks of Samsung Electronics Co., Ltd. Android is a trademark of Google LLC.
- **Licensing:** Released under `GPL-3.0-or-later` (see [`LICENSE`](LICENSE)). Xposed Framework API stubs are credited under `Apache-2.0`.
- **Bundled third-party tools (`assets/kaboom/`):** The optional 1-click installer bundles unmodified third-party archives for convenience — **Vector** (an LSPosed-based Zygisk/Xposed framework, `zygisk_vector.tar`) and **Zygisk on KernelSU** (`zygisksu.tar`). All rights, trademarks and licenses for those components belong to their respective upstream authors; they are redistributed here solely to ease setup and are **not** covered by this project's license. If you prefer, install your own LSPosed/Vector + Zygisk instead and use the Manual setup above.

---

## 🇻🇳 Tiếng Việt

> [!WARNING]
> **Luôn sao lưu (backup) toàn bộ dữ liệu trước khi cài đặt hoặc sử dụng phần mềm này.**  
> Phần mềm được viết với mục đích sử dụng cá nhân và được cung cấp theo nguyên trạng (**"AS IS"**). Việc can thiệp quyền root và các tiến trình hệ thống (`system_server`, `com.android.systemui`) có thể gây lỗi treo logo (bootloop), mất dữ liệu, mất bảo hành hoặc nhảy Knox (`0x1`). Tác giả không chịu trách nhiệm trong bất kỳ tình huống thất lạc dữ liệu hay hư hại thiết bị nào.

### Mục Lục
- [Giới thiệu](#giới-thiệu)
- [Yêu cầu chuẩn bị](#yêu-cầu-chuẩn-bị)
- [Hướng dẫn cài đặt](#hướng-dẫn-cài-đặt)
- [Hướng dẫn sử dụng & Tùy chỉnh](#hướng-dẫn-sử-dụng--tùy-chỉnh)
- [Gỡ cài đặt & Khôi phục sự cố](#gỡ-cài-đặt--khôi-phục-sự-cố)
- [Quyền riêng tư & Bản quyền](#quyền-riêng-tư--bản-quyền)

### Giới thiệu
**flippery** là module Xposed/LSPosed kết hợp công cụ thiết lập root 1 chạm giao diện thuần OLED, được thiết kế riêng cho **Samsung Galaxy Z Flip 5 (`SM-F731B`)** chạy **Android 16 / One UI 8.5 (SDK 31–36)**. Công cụ này biến màn hình phụ bên ngoài (Display 1) thành một chiếc điện thoại độc lập hoàn chỉnh—đặc biệt hữu ích khi sử dụng hằng ngày bằng màn hình ngoài hoặc với các thiết bị hỏng màn hình trong.

#### Tính năng nổi bật
- **Chia đôi màn hình & Đa cửa sổ:** Hỗ trợ kéo thả thanh chia màn hình theo thời gian thực, tự động căn giữa và vuốt để đóng ngay trên màn hình phụ.
- **Định tuyến màn hình chính (`D1 = D0`):** Tự động coi màn hình ngoài là màn hình chính khi tắt màn hình trong, đi kèm công tắc bật/tắt nhanh.
- **Khung hiển thị tự động né khuyết camera (Notch-free) & Xoay 4 chiều:** Khuyết camera được chiếu từ **màn hình gốc** lên mọi độ phân giải tùy chỉnh (`wm size`) và mọi góc xoay (`0° / 90° / 180° / 270°`), giữ ứng dụng, launcher, lưới ứng dụng và các bảng điều khiển luôn nằm ngoài vùng camera.
- **Cử chỉ điều hướng & chuyển cảnh 60fps:** Vuốt từ cạnh dưới bám theo ngón tay để về Home, vuốt và giữ để mở Đa nhiệm (Recents), vuốt lên để mở khóa (hiện bàn phím nhập mã PIN ngay từ màn hình khóa), kèm nút ẩn bàn phím nhanh ở cạnh trái.
- **Trung tâm điều khiển & Bảng thông báo thuần OLED:** Mở khóa toàn bộ ô cài đặt nhanh (QS tiles) của màn hình trong; vuốt cạnh trên bên trái để xem Thông báo, bên phải để mở Bảng điều khiển; tùy chỉnh hình nền/độ mờ, phím tắt ứng dụng, thanh độ sáng và thẻ trình phát nhạc (Trên / Giữa / Dưới, chiều cao, ảnh bìa đầy đủ).
- **Màn hình khóa, Đồng hồ & Khóa cảm ứng:** Màn hình nhập mật khẩu OLED đơn sắc, tùy chỉnh đồng hồ Home/AOD, đồng hồ nổi thích ứng và khóa cảm ứng bằng phím cứng.
- **Lưới ứng dụng, Spotlight & Widget tích hợp:** Phân loại theo Tên / Gần đây / Yêu thích, chế độ Lưới/Danh sách, tạo thư mục kéo-thả, tìm kiếm Spotlight, bật Samsung DeX tích hợp sẵn, cơ chế tự kiểm tra & khôi phục widget Lưới ứng dụng (`ensure_apps_grid.sh`) và tùy chọn widget Crypto / Fear & Greed (`1x1`, `2x1`).
- **Chuyển đổi trực tiếp Màn hình trong ↔ Màn hình ngoài (`d0d1swap/`):** Phản chiếu và điều khiển toàn bộ Display 0 trong vùng an toàn né camera của màn hình ngoài, bật/tắt qua nút tròn trên Trung tâm điều khiển hoặc nút riêng trong Control Center gốc, thanh 3 nút tối giản trong góc khuyết, tự lưu trạng thái và giữ máy luôn mở khóa sau mỗi lần chuyển.
- **Port cảm ứng cấp nhân Linux (`touch_port`):** Chuyển thẳng luồng cảm ứng gốc từ `sec_touchscreen2` sang `/dev/uinput` (`sec_touchscreen` -> `port=131`, Display 0) ở tần số phần cứng 120Hz/240Hz — độ trễ gần bằng 0, không bị gesture monitor màn ngoài cướp vuốt, tự nhả ngay khi về màn ngoài, mở Camera, khóa màn hình/AOD hoặc bật Khóa cảm ứng.
- **Tắt cảm biến bản lề (`hinge_lock`) & Tự động đảo nút âm lượng theo màn hình (`vol_flip`):** Các daemon ARM64 dùng `EVIOCGRAB` chặn cảm biến bản lề/Hall (`flip`, `certify_hall`, `akm-digital-hall`) toàn hệ thống ngay từ khi khởi động (`flippery_hinge_disabled=1`) và tự động đảo nút âm lượng theo góc xoay màn hình (`0°`/`270°` đảo, `90°`/`180°` giữ nguyên — nút trên/phải luôn tăng âm lượng, nút dưới/trái luôn giảm âm lượng, không kẹt phím khi xoay và tương thích hoàn toàn với Khóa cảm ứng).
- **Xoay toàn hệ thống đồng nhất & Giữ thẳng AOD/Màn hình khóa:** Thay thế ô Xoay gốc trên Control Center cho cả 2 màn hình, đồng bộ gia tốc kế theo khung màn hình ngoài khi chuyển màn hình, khóa cứng góc xoay (`fixedToUserRotation=2`, không bao giờ bị kẹt xoay ngang khi chuyển lại), đồng thời giữ AOD và widget màn hình khóa luôn thẳng đứng.
- **Chuyển tiếp Camera không khóa máy:** Mở Camera Samsung từ chế độ màn hình trong tự chuyển mượt về `STATE_CLOSED (0)` không khóa máy để xoay Camera & ảnh chụp chuẩn hướng màn hình ngoài, và tự động quay lại màn hình trong ngay khi thoát Camera.
- **Trình thiết lập Root 1 chạm:** Kiểm tra trạng thái hệ thống, áp dụng/hoàn tác module, chuyển đổi cấu hình màn hình và khởi động lại riêng SystemUI an toàn ngay trong ứng dụng.

### Yêu cầu chuẩn bị
- **Thiết bị:** Samsung Galaxy Z Flip 5 (`SM-F731B`) chạy Android 16 / One UI 8.5.
- **Quyền Root:** Đã mở khóa Bootloader và có quyền root (KernelSU / Magisk / APatch) kèm Zygisk + LSPosed/Vector (hoặc dùng trình cài 1 chạm tích hợp).
- **Sao lưu:** Đã backup dữ liệu quan trọng và đảm bảo có thể truy cập ADB/Recovery khi cần.

### Hướng dẫn cài đặt

#### Cách 1: Cài đặt nhanh (Khuyên dùng – Thiết lập 1 chạm với DFRoot & KernelSU)
1. **Tải và cài đặt ứng dụng:**
   - Tải tệp APK `flippery` mới nhất tại trang [**Releases**](https://github.com/thoikochoidau/flippery/releases/latest) và cài đặt.
2. **Thiết lập Root:** Bản dựng này dành cho Galaxy Z Flip 5 đã root bằng **KernelSU**, dùng **DFRoot** để root nhân (kernel) gốc `SM-F731B`; liên kết DFRoot vào KernelSU và bật chế độ **tự động root lại mỗi lần khởi động (boot)**. *(Hãy tự cài các công cụ này từ nguồn chính thức của chúng — không có liên kết tải nào được kèm ở đây.)*
3. **Cấp quyền Root:** Mở **KernelSU** và cấp quyền root (Superuser) cho ứng dụng **flippery**.
4. **Kích hoạt:** Mở ứng dụng **flippery**, kiểm tra các chỉ báo trạng thái, bấm vào nút thao tác duy nhất hiển thị trên màn hình (`let's fucking go`), khởi động lại máy khi được yêu cầu và trải nghiệm.

#### Cách 2: Cài đặt thủ công qua LSPosed / Vector
1. Cài đặt tệp APK của `flippery` (`CoverSplit.apk`).
2. Mở **LSPosed / Vector**, bật module **flippery** và xác nhận phạm vi (Scope):
   - **Bắt buộc:** `com.android.systemui`, `android` (System Framework), `com.sec.android.app.launcher` (thanh Home màn ngoài, cử chỉ vuốt về Home / Đa nhiệm & mở khóa)
   - **Tùy chọn (tính năng DeX):** `com.android.settings`, `com.samsung.android.smartmirroring`
   - **Tùy chọn (lật gương khung ngắm camera selfie màn ngoài):** `com.sec.android.app.camera`
   - > [!NOTE]
     > Module đã khai báo sẵn phạm vi này nên LSPosed / Vector thường tự chọn giúp bạn — chỉ cần xác nhận. Launcher màn ngoài (`com.sec.android.app.launcher`) nay **bắt buộc**: thanh Home, vuốt về Home, vuốt-giữ Đa nhiệm và vuốt mở khóa đều phụ thuộc vào hook của nó.
3. Khởi động lại thiết bị 1 lần để áp dụng hook vào `android` (`system_server`) và launcher. Những lần cập nhật giao diện sau đó chỉ cần khởi động lại SystemUI.

### Hướng dẫn sử dụng & Tùy chỉnh
- **Trung tâm điều khiển & Thông báo:** Vuốt từ cạnh trên bên phải xuống để mở Bảng điều khiển; vuốt từ cạnh trên bên trái xuống để xem Thông báo. Nhấn biểu tượng cây bút (**Edit**) ở thanh tiêu đề để tùy chỉnh nền, ô cài đặt, phím tắt ứng dụng, độ sáng và vị trí/kích thước trình phát nhạc.
- **Widget Lưới ứng dụng:** Thêm widget **flippery Apps** ra màn hình phụ; nhấn **Edit** để chuyển đổi chế độ `TAP / DRAG / GROUP` hoặc tùy chỉnh bố cục, viền và thư mục.
- **Điều hướng:** Vuốt lên từ thanh cạnh dưới để về màn hình chính; vuốt lên và giữ để mở ứng dụng gần đây; chạm thanh cạnh trái để ẩn bàn phím. Tại màn hình khóa, vuốt lên từ thanh cạnh dưới để hiện bàn phím nhập mã PIN.
- **Khóa cảm ứng (Touch Lock):** Nhấn giữ đồng thời **Tăng âm lượng + Giảm âm lượng** để khóa/mở khóa cảm ứng (biểu tượng ổ khóa sẽ hiện cạnh đồng hồ nổi).

### Gỡ cài đặt & Khôi phục sự cố
Nếu bản cập nhật phần mềm (firmware) làm lỗi module hoặc bạn muốn quay về mặc định:
1. Mở ứng dụng **flippery** và chọn **Revert** (hoàn tác toàn bộ cấu hình).
2. Hoặc tắt module **flippery** trong **LSPosed / Vector**.
3. Nếu máy gặp lỗi không vào được giao diện, truy cập chế độ an toàn (Safe Mode) hoặc root shell/ADB và xóa thư mục module:
   ```bash
   rm -rf /data/adb/modules/no_cover_decor /data/adb/modules/zflip_dex_enabler
   ```

### Quyền riêng tư & Bản quyền
- **Quyền riêng tư:** Không thu thập dữ liệu, không quảng cáo, không theo dõi. Mọi thiết lập đều lưu cục bộ trên máy (`Settings.Secure` / `Settings.Global`).
- **Quyền ứng dụng:**
  - `INTERNET` & `ACCESS_NETWORK_STATE`: Chỉ sử dụng cho widget tùy chọn Crypto & Fear & Greed để lấy dữ liệu thị trường công khai từ Binance, CoinGecko và Alternative.me. Không gửi định danh cá nhân hay thiết bị.
  - Quyền `su` (Root): Chỉ thực thi khi người dùng chủ động nhấn áp dụng, đổi cấu hình, hoàn tác hoặc khởi động lại SystemUI trong ứng dụng.
- **Tác giả & Thương hiệu:** Dự án cộng đồng độc lập, không chính thức do **yung bae** (Instagram [`@ruination111`](https://www.instagram.com/ruination111) · Facebook [`thoikochoidau`](https://www.facebook.com/thoikochoidau) · GitHub [github.com/thoikochoidau](https://github.com/thoikochoidau)) phát triển; không liên kết hay được bảo trợ bởi Samsung Electronics Co., Ltd. hay Google LLC.
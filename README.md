<p align="center">
  <img src="docs/icon.svg" width="112" alt="Novaro icon">
</p>

<h1 align="center">Novaro</h1>

<p align="center"><b>Send at nova speed. No internet needed.</b></p>

<p align="center">
  Offline Android file transfer — apps, games, photos, videos, music,
  documents, folders and multi-GB files, directly between phones.
  No ads, no accounts, no cloud, no tracking.
</p>

---

## English

Novaro is a free, open-source alternative to SHAREit-style transfer apps. It
moves files directly between Android devices on a local network, with an
encrypted, authenticated session and SHA-256 verification of every file.

### Features

- **Send / Receive home screen** — two big actions, nothing else in the way.
- **Apps & games** — installed-app list with icons, version and size; base +
  split APKs are packed into a `.apks` bundle and installed on the other
  phone through the official PackageInstaller (always with your
  confirmation). Compatibility (Android version / CPU) warnings included.
- **Files** — images, video, music, documents, recent files, SAF file/folder
  picking with preserved folder structure, multi-select, search, select-all,
  and Android share-sheet intake.
- **Fast, resumable engine** — parallel file streams (default 3), 64 KiB
  encrypted chunks, streaming only (large files never sit in RAM), pause /
  resume / cancel, live speed + ETA, and resume from partial downloads after
  a disconnect.
- **Integrity** — SHA-256 of every file is verified before it is saved. A
  corrupt transfer is reported and kept as `.part`, never shown as success.
- **Connect your way** — automatic nearby discovery (NSD), QR code, manual
  IP/port/code, receiver hotspot with QR credentials, and Wi-Fi Direct.
- **Security** — ephemeral ECDH + HKDF + AES-256-GCM session encryption,
  pairing-code authentication against man-in-the-middle, explicit receiver
  acceptance before any data flows, executable-file warnings, and no
  auto-install.
- **Persian (RTL) and English** UI, clean Material 3 theme (light by default, follows system dark mode).
- **History, received-files manager**, duplicate handling
  (rename/skip/overwrite), custom save folder, background transfers with a
  progress notification.

### How to use

1. Install Novaro on both phones.
2. On the receiving phone, tap **Receive**. A QR code and pairing code appear.
3. On the sending phone, tap **Send**, pick apps/files, then scan the QR code
   (or choose the discovered device / type the address and code).
4. The receiver accepts the transfer. Done — no internet was used.

No shared Wi-Fi? On the Receive screen, start the **hotspot** option; the QR
code then includes the hotspot name and password for the sender to join.

### Honest limitations

- Android does not allow transferring another app's **private data**; only its
  APK files (base + splits) are sent.
- The current prerelease is a minified release build **signed with a debug
  key** and has **not yet been tested between two real phones**. The protocol
  is verified by loopback socket tests in CI; Wi-Fi Direct and hotspot paths
  are implemented but not hardware-verified. Please test and open issues.
- Listing installed apps uses `QUERY_ALL_PACKAGES`, which Google Play
  restricts; Novaro is distributed via GitHub.

### Build

Requirements: JDK 17, Android SDK platform 37.2 / build-tools 37.0.0.

```bash
./gradlew :app:testDebugUnitTest   # protocol loopback tests
./gradlew :app:assembleRelease     # minified APK
```

Architecture, protocol spec and security model: [docs/ARCHITECTURE.md](docs/ARCHITECTURE.md).
Changes: [CHANGELOG.md](CHANGELOG.md).

### License

Apache License 2.0 — see [LICENSE](LICENSE).

---

## فارسی

نووارو یک جایگزین آزاد و متن‌باز برای برنامه‌های انتقال فایل مثل SHAREit است.
فایل‌ها مستقیم بین گوشی‌های اندرویدی در شبکه محلی جابه‌جا می‌شوند؛ با جلسه
رمزنگاری‌شده و احراز هویت‌شده و بررسی SHA-256 برای تک‌تک فایل‌ها. بدون
تبلیغات، بدون حساب کاربری، بدون ابر و بدون ردیابی.

### امکانات

- **صفحه اصلی ساده** با دو دکمه بزرگ «ارسال» و «دریافت».
- **برنامه‌ها و بازی‌ها**: فهرست برنامه‌های نصب‌شده با آیکون، نسخه و حجم؛
  فایل اصلی و همه Split APKها در یک بسته `.apks` ارسال و با PackageInstaller
  رسمی اندروید و تأیید خودت نصب می‌شوند. هشدار سازگاری نسخه اندروید و
  پردازنده هم نمایش داده می‌شود.
- **فایل‌ها**: تصاویر، ویدیو، موسیقی، اسناد، فایل‌های اخیر، انتخاب فایل و
  پوشه با حفظ ساختار پوشه، انتخاب چندتایی، جست‌وجو، انتخاب همه و دریافت از
  منوی اشتراک‌گذاری اندروید.
- **موتور سریع و قابل ادامه**: انتقال موازی چند فایل (پیش‌فرض ۳)، قطعه‌های
  رمزنگاری‌شده ۶۴ کیلوبایتی، انتقال جریانی بدون بارگذاری فایل حجیم در حافظه،
  توقف/ادامه/لغو، سرعت و زمان باقی‌مانده لحظه‌ای و ادامه دانلود قطع‌شده.
- **صحت فایل**: SHA-256 هر فایل قبل از ذخیره بررسی می‌شود؛ فایل خراب هرگز
  موفق نمایش داده نمی‌شود.
- **اتصال به روش دلخواه**: شناسایی خودکار دستگاه نزدیک، کد QR، وارد کردن
  دستی آدرس و کد، هات‌اسپات گیرنده و Wi-Fi Direct.
- **امنیت**: رمزنگاری جلسه با ECDH + HKDF + AES-256-GCM، احراز هویت با کد
  اتصال، قبول صریح گیرنده قبل از شروع انتقال و هشدار فایل اجرایی.
- رابط کاربری **فارسی (راست‌به‌چپ) و انگلیسی** با تم تیره و سبز نئونی.

### روش استفاده

۱. نووارو را روی هر دو گوشی نصب کن.
۲. روی گوشی گیرنده «دریافت» را بزن؛ کد QR و کد اتصال نمایش داده می‌شود.
۳. روی گوشی فرستنده «ارسال» را بزن، فایل‌ها را انتخاب کن و کد QR را اسکن کن.
۴. گیرنده انتقال را قبول می‌کند. تمام — هیچ اینترنتی لازم نبود.

### محدودیت‌های صادقانه

- اندروید اجازه انتقال **داده خصوصی** برنامه‌های دیگر را نمی‌دهد؛ فقط
  فایل‌های APK ارسال می‌شوند.
- نسخه آزمایشی فعلی با کلید دیباگ امضا شده و هنوز **بین دو گوشی واقعی تست
  نشده**؛ پروتکل با تست‌های loopback در CI بررسی شده و مسیرهای Wi-Fi Direct
  و هات‌اسپات پیاده‌سازی شده‌اند ولی روی سخت‌افزار واقعی تأیید نشده‌اند.

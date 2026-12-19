# Rad Control  (RDA)

کنترل ماوس کامپیوتر با حرکت مچ دست از روی Galaxy Watch 6 Classic

## ساخت فایل‌ها (APK و EXE) - بدون نصب هیچ چیز روی کامپیوتر
1. یک ریپازیتوری خصوصی در github.com بساز و کل این پوشه را آپلود کن.
2. برو تب **Actions** و workflow به اسم "Build Rad Control" را Run کن (۵ تا ۱۰ دقیقه).
3. پایین صفحه‌ی اجرا، در بخش **Artifacts** دو فایل هست:
   - `RadControl-Watch-APK` (فایل app-debug.apk برای ساعت)
   - `RadControl-PC-EXE` (فایل RadControl.exe برای ویندوز)

## نصب روی ساعت
1. ساعت: Settings > About watch > Software > ۷ بار روی Software version بزن (Developer mode).
2. Settings > Developer options > ADB debugging و Wireless debugging را روشن کن.
3. در Wireless debugging گزینه Pair new device را بزن؛ IP و کد را ببین.
4. روی کامپیوتر (platform-tools): 
   `adb pair IP:PORT` و کد را وارد کن، بعد `adb connect IP:PORT` (پورت صفحه‌ی اصلی Wireless debugging)
   و `adb install app-debug.apk`

## استفاده
1. ساعت و کامپیوتر روی یک Wi-Fi باشند. Wi-Fi ساعت روشن باشد.
2. RadControl.exe را اجرا کن (اگر فایروال پرسید Allow کن).
3. برنامه Rad Control را روی ساعت باز کن؛ روی کامپیوتر پنجره‌ی تایید می‌آید، Yes.
4. روی ساعت START بزن. مچ را بچرخان/بالا و پایین ببر = حرکت ماوس.
- دو بار pinch (شست+اشاره) = کلیک چپ
- سه تا پنج بار pinch = کلیک راست
- بزل چرخان = اسکرول
- دکمه Drag = کشیدن (نگه داشتن کلیک)
- Settings: سرعت، حساسیت pinch (عدد زنده peak را ببین)، معکوس کردن محورها

## اجرای مستقیم نسخه PC با پایتون
`cd pc-app` و `run.bat` (یا `pip install -r requirements.txt && python app.py`)

---
## قابلیت‌های جدید (نسخه ۲)
در برنامه ساعت از صفحه‌ی اصلی وارد هر حالت شو:

- **Present (سخنرانی):** دکمه‌های قبلی/بعدی، شروع/پایان نمایش، صفحه سیاه، لیزر قرمز روی صفحه‌ی PC، و تایمر با لرزش در ۵ دقیقه و ۱ دقیقه مانده. یک pinch = اسلاید بعد، دو pinch = اسلاید قبل.
- **Macros (ماکرو):** pinch از ۱ تا ۵ بار یا لمس عدد روی ساعت. در برنامه‌ی PC تب Macros هر عدد را به یک کار وصل کن (پخش/توقف، صدا، اسکرین‌شات، قفل، اجرای برنامه، باز کردن سایت...).
- **Auto-lock:** در تب General روشنش کن و در ساعت Settings > Background link را ON کن. وقتی ساعت از Wi-Fi کامپیوتر دور شود، PC قفل می‌شود. (ویندوز را نمی‌شود خودکار باز کرد.)
- **Game (بازی):** کج کردن مچ = استیک (یا WASD)، pinch = شلیک، دکمه‌های A B X Y. برای دسته‌ی مجازی Xbox باید درایور ViGEmBus نصب باشد؛ بدون آن کلید‌های کیبورد فرستاده می‌شود.
- **Health (سلامت):** ضربان قلب به PC می‌رود. PC هر N دقیقه یادآوری استراحت می‌دهد و اگر ضربان مدتی بالا بود هشدار می‌دهد. ساعت لرزش می‌کند.
- **Voice (تایپ با صدا):** Speak را بزن، حرف بزن، متن (فارسی یا انگلیسی) روی PC تایپ می‌شود.

# Montage Pro

تطبيق مونتاج أندرويد احترافي (Kotlin + Media3 Transformer).

## المميزات
- استيراد عدة فيديوهات وترتيبها في تايم لاين
- قص البداية والنهاية لكل مقطع
- التحكم في سرعة المقطع والصوت
- فلاتر (أبيض وأسود / ساطع / داكن / تباين / دافئ)
- نسبة العرض (أصلي / 16:9 / 9:16 / 1:1 / 4:5)
- نص Overlay على الفيديو
- تصدير MP4 بجودات متعددة (1080p / 720p / 480p)
- حفظ تلقائي للمعرض + مشاركة

## البناء محليًا
```bash
./gradlew assembleDebug
```

## البناء عبر GitHub Actions
الـ workflow موجود في `.github/workflows/android.yml` ويبني Debug/Release APK ويرفعهم كـ Artifacts.
عند دفع Tag يبدأ بـ `v` (مثل `v1.0.0`) يتم إنشاء Release تلقائيًا.

## المتطلبات
- Android Studio Hedgehog+ / AGP 8.5+
- JDK 17
- Android SDK 34

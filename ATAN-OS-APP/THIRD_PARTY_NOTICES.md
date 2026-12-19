# مكونات الطرف الثالث — ATAN OS Android

## محرك QEMU

يحتوي إصدار APK الذي يُبنى عبر سير العمل `build-atan-os-qemu-android.yml` على محرك QEMU لتشغيل نظام ARM64 افتراضياً داخل التطبيق.

- QEMU: الإصدار 11.1.3، مرخّص بموجب GPL-2.0-or-later.
- المصدر الأصلي: https://download.qemu.org/qemu-11.1.3.tar.xz
- وصف البناء والتعديلات المتوافقة مع Android: مشروع Maple، المستودع https://github.com/MrmaderatorYT/Maple/tree/89648402c71e079f553e13f12658a0e0bc0c0dd1/native/qemu
- رخصة وصفة البناء في Maple: GPL-3.0.
- مكتبات البناء الثابتة: GLib، pixman، libffi، PCRE2، libslirp، libfdt، وproxy-libintl؛ راجع وصفة البناء المثبتة أعلاه لإصداراتها وتراخيصها.
- نص ترخيص QEMU يُضمّن داخل APK في `assets/licenses/QEMU-COPYING`.

يُبنى المحرك لمعمارية Android `arm64-v8a` ويُشغّل نواة ATAN على منصة QEMU الافتراضية `virt`. هذا تشغيل افتراضي داخل التطبيق، وليس إقلاعاً مباشراً لنواة ATAN على عتاد هاتف Samsung، ولا يستبدل Android.

لإعادة إنتاج البناء، راجع سير عمل GitHub Actions ونسخة وصفة البناء المثبتة. يجب توفير المصدر والتعديلات المطابقة لإصدار QEMU عند إعادة توزيع المحرك وفق شروط GPL.

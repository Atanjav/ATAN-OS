const pages = {
  overview: {
    title: "نظرة عامة", eyebrow: "لوحة المالك",
    html: `<div class="cards">
      <article class="metric"><span>النواة</span><strong>ARM64</strong><small>مرحلة تأسيسية</small></article>
      <article class="metric"><span>حالة الإقلاع</span><strong>قيد الاختبار</strong><small>لم يُثبت إقلاع QEMU بعد</small></article>
      <article class="metric"><span>الشبكة</span><strong>غير موصولة</strong><small>مكدس الشبكة لم يُنفذ</small></article>
      <article class="metric"><span>حماية المالك</span><strong>قيد التطوير</strong><small>خدمة الصلاحيات لم تُنفذ</small></article>
    </div><article class="panel"><h3>مركز المالك</h3><p>سيكون هذا المكان لمتابعة الخدمات وسجلات النظام وإدارة إعداداته بعد ربط الواجهة بخدمات ATAN OS.</p><ul class="check-list"><li class="done">تم إنشاء مواصفة مركز التحكم</li><li class="done">تم إنشاء الواجهة العربية الأولية</li><li>تنفيذ حساب المالك والتحقق من الهوية</li><li>ربط لوحة التحكم بخدمات النواة</li></ul></article>`
  },
  system: {title:"النظام",eyebrow:"معلومات المنصة",html:`<article class="panel"><h3>ATAN OS · ARM64</h3><p>النواة الحالية في مرحلة التأسيس. لا تتوفر بعد إدارة ذاكرة أو جدولة مهام أو خدمات مستخدمين.</p><ul class="check-list"><li class="done">مصدر نواة C وAssembly موجود</li><li>إدارة الذاكرة الافتراضية</li><li>المقاطعات والمؤقت</li><li>خدمات النظام وواجهة المستخدم</li></ul></article>`},
  devices: {title:"الأجهزة",eyebrow:"مراقبة العتاد",html:`<article class="panel"><h3>اكتشاف الأجهزة</h3><p>لا توجد حالياً طبقة تعريفات أو خدمة اكتشاف أجهزة مرتبطة بهذه الواجهة. ستظهر حالة كل جهاز بعد تنفيذ HAL والتعريفات.</p></article>`},
  network: {title:"الشبكة",eyebrow:"الاتصال",html:`<article class="panel"><h3>حالة الشبكات</h3><p>مكدس الشبكة وتعريفات Ethernet وWi-Fi لم تُنفذ بعد. لا يتم إجراء اتصال شبكي من هذه الواجهة حالياً.</p></article>`},
  security: {title:"الأمان",eyebrow:"حماية المالك",html:`<article class="panel"><h3>الملكية والصلاحيات</h3><p>حصرية المالك مثبتة في التصميم فقط حتى الآن. لا تعتبر هذه الواجهة وحدها حاجزاً أمنياً؛ يجب أن تفرض خدمات النظام الصلاحيات على كل طلب.</p><ul class="check-list"><li>إنشاء هوية المالك ومخزن اعتماد آمن</li><li>منع المستخدم العادي على مستوى الخدمات</li><li>سجل تدقيق محمي</li><li>اختبارات رفض الوصول غير المصرح</li></ul></article>`},
  updates: {title:"التحديثات",eyebrow:"تحديث النظام من الداخل",html:`<div class="cards"><article class="metric"><span>خدمة OTA</span><strong>قيد التطوير</strong><small>لم يتم ربط خادم التحديث بعد</small></article><article class="metric"><span>المعمارية المستهدفة</span><strong>ARM64</strong><small>بنية النظام الأولى</small></article></div><article class="panel"><h3>التحديثات داخل ATAN OS</h3><p>الهدف هو تنزيل الميزات والإصلاحات كحزم موقعة من داخل مركز التحكم، دون إعادة تنزيل صورة النظام كاملة لكل تغيير.</p><ul class="check-list"><li class="done">تم تحديد دورة التحديث الآمن</li><li class="done">تم توثيق التوقيع والتحقق من سلامة الحزم</li><li>إنشاء خدمة التحديث ومستودع الحزم</li><li>ربط المركز بخدمة التحديث ومصادقة المالك</li><li>تنفيذ التثبيت المرحلي والاسترجاع التلقائي</li></ul><p class="status-chip">لا يوجد تحديث متاح للفحص حالياً — الخدمة لم تُنفذ بعد.</p></article><article class="panel"><h3>حماية التحديث</h3><p>لن يُثبت أي تحديث قبل التحقق من توقيعه وبصمته وتوافقه. سيُجهز النظام نسخة بديلة ويعود تلقائياً إلى النسخة السابقة إذا فشل الإقلاع بعد التحديث.</p><p>مواصفات التحديث الآمن موثقة ضمن ملفات المشروع.</p></article>`}
};
const view = document.querySelector("#view");
document.querySelectorAll(".tab").forEach(button => button.addEventListener("click", () => {
  document.querySelectorAll(".tab").forEach(tab => tab.classList.toggle("active", tab === button));
  const page = pages[button.dataset.view];
  view.innerHTML = `<div class="section-heading"><div><p class="eyebrow">${page.eyebrow}</p><h2>${page.title}</h2></div><span class="status-chip">واجهة محلية</span></div>${page.html}`;
}));

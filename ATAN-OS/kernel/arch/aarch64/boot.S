/* نقطة دخول AArch64 لمنصة QEMU virt الحالية */
.section .text.boot
.global _start
.type _start, %function

_start:
    msr daifset, #0xf

    /* مكدس النواة */
    adrp x0, boot_stack_top
    add  x0, x0, :lo12:boot_stack_top
    mov  sp, x0

    /* تصفير BSS قبل استخدام متغيرات النواة */
    adrp x0, __bss_start
    add  x0, x0, :lo12:__bss_start
    adrp x1, __bss_end
    add  x1, x1, :lo12:__bss_end
1:
    cmp  x0, x1
    b.hs 2f
    str  xzr, [x0], #8
    b    1b
2:
    /* تثبيت جدول استثناءات EL1 قبل تفعيل المقاطعات */
    adrp x0, atan_vectors
    add  x0, x0, :lo12:atan_vectors
    msr vbar_el1, x0
    isb

    bl atan_kernel_main

3:
    wfe
    b 3b

.section .bss.stack, "aw", %nobits
.align 12
boot_stack:
    .skip 16384
boot_stack_top:

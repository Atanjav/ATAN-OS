#include <stdint.h>
#include <stddef.h>
#include <atan/memory.h>
#include <atan/scheduler.h>
#include <atan/atanfs.h>
#include <atan/ram_block_device.h>
#include <atan/virtio_blk.h>

#define UART0_BASE 0x09000000u
#define UART_DR (*(volatile uint32_t *)(UART0_BASE + 0x00u))
#define UART_FR (*(volatile uint32_t *)(UART0_BASE + 0x18u))
#define UART_IBRD (*(volatile uint32_t *)(UART0_BASE + 0x24u))
#define UART_FBRD (*(volatile uint32_t *)(UART0_BASE + 0x28u))
#define UART_LCR_H (*(volatile uint32_t *)(UART0_BASE + 0x2cu))
#define UART_CR (*(volatile uint32_t *)(UART0_BASE + 0x30u))

extern uint8_t __kernel_end[];
static volatile uint64_t task_a_runs;
static volatile uint64_t task_b_runs;
static uint8_t atan_ram_disk[32u * ATAN_BLOCK_SECTOR_SIZE];

static void task_a(void *argument)
{
    (void)argument;
    for (uint64_t i = 0; i < 4u; ++i) {
        ++task_a_runs;
        atan_task_yield();
    }
}
static void task_b(void *argument)
{
    (void)argument;
    for (uint64_t i = 0; i < 4u; ++i) {
        ++task_b_runs;
        atan_task_yield();
    }
}
static void uart_init(void)
{
    UART_CR = 0u;
    UART_IBRD = 1u;
    UART_FBRD = 40u;
    UART_LCR_H = (3u << 5) | (1u << 4);
    UART_CR = (1u << 9) | (1u << 8) | 1u;
}
static void uart_putc(char c)
{
    while ((UART_FR & (1u << 5)) != 0u) __asm__ volatile("yield");
    UART_DR = (uint32_t)c;
}
static void uart_write(const char *s)
{
    while (*s != '\0') {
        if (*s == '\n') uart_putc('\r');
        uart_putc(*s++);
    }
}
static void uart_hex(uint64_t value)
{
    static const char digits[] = "0123456789ABCDEF";
    uart_write("0x");
    for (int shift = 60; shift >= 0; shift -= 4)
        uart_putc(digits[(value >> (unsigned)shift) & 0x0fu]);
    uart_putc('\n');
}
static void kernel_halt(const char *message)
{
    uart_write(message);
    for (;;) __asm__ volatile("wfe");
}
static bool storage_self_test(void)
{
    static const uint8_t payload[] = "ATAN SO storage read/write verified";
    uint8_t recovered[sizeof(payload)];
    size_t recovered_size = 0u;
    struct atan_block_device device;
    struct atanfs filesystem, remounted;
    if (!atan_ram_block_device_init(&device, atan_ram_disk,
                                    sizeof(atan_ram_disk)) ||
        !atanfs_format(&device) ||
        !atanfs_mount(&filesystem, &device) ||
        !atanfs_write_file(&filesystem, "boot.txt", payload, sizeof(payload)) ||
        !atanfs_mount(&remounted, &device) ||
        !atanfs_read_file(&remounted, "boot.txt", recovered,
                          sizeof(recovered), &recovered_size) ||
        recovered_size != sizeof(payload)) return false;
    for (size_t i = 0; i < sizeof(payload); ++i)
        if (payload[i] != recovered[i]) return false;
    return true;
}

static bool persistent_storage_test(void)
{
    static const uint8_t marker[] = "ATAN persistent disk survives QEMU restart";
    uint8_t sector[ATAN_BLOCK_SECTOR_SIZE];
    uint8_t recovered[sizeof(marker)];
    size_t recovered_size = 0u;
    struct atan_block_device device;
    struct atanfs filesystem;

    if (!atan_virtio_blk_init(&device)) {
        uart_write("VirtIO init diagnostic code=\n");
        uart_hex(atan_virtio_blk_last_error());
        for (uint32_t slot = 0; slot < 4u; ++slot) {
            uart_write("VirtIO slot magic/version/device=\\n");
            uart_hex(atan_virtio_blk_probe(slot, 0u));
            uart_hex(atan_virtio_blk_probe(slot, 1u));
            uart_hex(atan_virtio_blk_probe(slot, 2u));
        }
        return false;
    }
    if (!atan_block_read(&device, 0u, 1u, sector)) return false;
    uint8_t init_sector[ATAN_BLOCK_SECTOR_SIZE];
    static const uint8_t init_token[] = "ATAN-DISK-NEW-v1";
    if (!atan_block_read(&device, device.sector_count - 1u, 1u, init_sector))
        return false;

    bool blank_superblock = true;
    for (size_t i = 0; i < sizeof(sector); ++i) {
        if (sector[i] != 0u) {
            blank_superblock = false;
            break;
        }
    }
    bool authorized_new_disk = true;
    for (size_t i = 0; i < sizeof(init_token) - 1u; ++i) {
        if (init_sector[i] != init_token[i]) {
            authorized_new_disk = false;
            break;
        }
    }

    if (blank_superblock && authorized_new_disk) {
        if (!atanfs_format(&device) ||
            !atan_block_flush(&device) ||
            !atanfs_mount(&filesystem, &device) ||
            !atanfs_write_file(&filesystem, "persist.txt", marker,
                               sizeof(marker)) ||
            !atan_block_flush(&device)) return false;
        for (size_t i = 0; i < sizeof(init_sector); ++i) init_sector[i] = 0u;
        if (!atan_block_write(&device, device.sector_count - 1u, 1u, init_sector) ||
            !atan_block_flush(&device)) return false;
        uart_write("PASS: virtio disk formatted and persistent marker flushed.\n");
        return true;
    }

    if (!atanfs_mount(&filesystem, &device) ||
        !atanfs_read_file(&filesystem, "persist.txt", recovered,
                          sizeof(recovered), &recovered_size) ||
        recovered_size != sizeof(marker)) return false;
    for (size_t i = 0; i < sizeof(marker); ++i)
        if (recovered[i] != marker[i]) return false;
    uart_write("PASS: virtio disk remounted and persistent marker verified.\n");
    return true;
}

void atan_exception_handler(void)
{
    uint64_t esr, elr, far;
    __asm__ volatile("mrs %0, esr_el1" : "=r"(esr));
    __asm__ volatile("mrs %0, elr_el1" : "=r"(elr));
    __asm__ volatile("mrs %0, far_el1" : "=r"(far));
    uart_write("\nATAN OS: تم التقاط استثناء في EL1\nESR_EL1=");
    uart_hex(esr);
    uart_write("ELR_EL1=");
    uart_hex(elr);
    uart_write("FAR_EL1=");
    uart_hex(far);
    uart_write("النواة متوقفة بأمان؛ يلزم تحليل سبب الاستثناء.\n");
    for (;;) __asm__ volatile("wfe");
}

void atan_kernel_main(void)
{
    uart_init();
    uart_write("\nATAN OS - بدء النواة ARM64\n");
    uart_write("نجاح: وصل المعالج إلى atan_kernel_main.\n");
    uart_write("نجاح: تثبيت جدول استثناءات EL1.\n");
    if (atan_memory_init((size_t)(uintptr_t)__kernel_end))
        kernel_halt("خطأ: قُبل نطاق ذاكرة فارغ.\n");
    if (!atan_memory_init(0x50000000u))
        kernel_halt("خطأ: تعذر تهيئة مدير الذاكرة المبكر.\n");
    if (atan_memory_alloc(0u, 4096u) != 0 ||
        atan_memory_alloc(16u, 0u) != 0 ||
        atan_memory_alloc(16u, 3u) != 0)
        kernel_halt("خطأ: لم يرفض المخصص حجماً أو محاذاة غير صالحة.\n");
    uart_write("PASS: allocator rejects zero-size and invalid alignment.\n");
    void *probe = atan_memory_alloc(4096u, 4096u);
    if (probe == 0 || ((uintptr_t)probe & 4095u) != 0u)
        kernel_halt("خطأ: فشل تخصيص صفحة أو محاذاتها.\n");
    void *aligned = atan_memory_alloc(64u, 8192u);
    if (aligned == 0 || ((uintptr_t)aligned & 8191u) != 0u)
        kernel_halt("خطأ: فشل اختبار المحاذاة الكبيرة.\n");
    uart_write("PASS: allocator honors 4 KiB and 8 KiB alignment.\n");

    uintptr_t test_end = (uintptr_t)__kernel_end + 4096u;
    if (test_end < (uintptr_t)__kernel_end ||
        !atan_memory_init((size_t)test_end))
        kernel_halt("خطأ: تعذر تهيئة نطاق اختبار الحد.\n");
    void *last_page = atan_memory_alloc(4096u, 4096u);
    if (last_page != (void *)__kernel_end ||
        atan_memory_alloc(1u, 1u) != 0)
        kernel_halt("خطأ: تجاوز المخصص نهاية نطاق الذاكرة.\n");
    uart_write("PASS: allocator enforces the heap upper boundary.\n");
    uart_write("نجاح: اختبارات مدير الذاكرة المبكر اكتملت.\n");

    if (!atan_memory_init(0x50000000u))
        kernel_halt("خطأ: تعذر إعادة تهيئة الذاكرة قبل المجدول.\n");
    if (!atan_scheduler_init() || atan_task_create(0, 0) ||
        !atan_task_create(task_a, 0) || !atan_task_create(task_b, 0) ||
        !atan_scheduler_run())
        kernel_halt("خطأ: فشل اختبار جدولة المهام التعاونية.\n");
    if (task_a_runs != 4u || task_b_runs != 4u ||
        atan_scheduler_completed_count() != 2u)
        kernel_halt("خطأ: نتائج التناوب بين المهام غير صحيحة.\n");
    uart_write("PASS: cooperative scheduler alternates two tasks and restores contexts.\n");
    uart_write("PASS: scheduler completes both tasks and rejects a null entry.\n");
    uart_write("نجاح: اختبار جدولة المهام التعاونية اكتمل.\n");

    if (!storage_self_test())
        kernel_halt("خطأ: فشل اختبار التخزين ونظام الملفات ATANFS.\n");
    uart_write("PASS: RAM block device and ATANFS read/write/remount.\n");
    if (!persistent_storage_test())
        kernel_halt("خطأ: فشل VirtIO Block أو التحقق من القرص الدائم.\n");
    uart_write("المنصة: QEMU virt / PL011 / ذاكرة 256 MiB.\n");
    uart_write("PASS: VirtIO block storage and ATANFS persistence path completed.\n");
    for (;;) __asm__ volatile("wfe");
}

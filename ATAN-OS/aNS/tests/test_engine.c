#include <ans/engine.h>
#include <ans/elf_loader.h>
#include <ans/pl011.h>
#include <ans/virtio_blk.h>
#include <ans/file_block_backend.h>

#include <assert.h>
#include <stdio.h>
#include <string.h>
#include <stdlib.h>
#include <unistd.h>
#include <fcntl.h>
#include <sys/stat.h>

static void write_code(struct ans_machine *machine, uint64_t address,
                       const uint32_t *code, size_t count)
{
    assert(ans_guest_memory_write(machine, address, code, count * sizeof(*code)) == ANS_OK);
}

static void test_memory_and_lifecycle(void)
{
    struct ans_machine machine = {0};
    const char payload[] = "ATAN aNS guest RAM";
    char recovered[sizeof(payload)] = {0};

    assert(ans_machine_start(&machine) == ANS_ERR_STATE);
    assert(ans_machine_init(&machine, 4096u) == ANS_OK);
    assert(machine.initialized && !machine.running && machine.ram_size == 4096u);
    assert(ans_guest_memory_write(&machine, 128u, payload, sizeof(payload)) == ANS_OK);
    assert(ans_guest_memory_read(&machine, 128u, recovered, sizeof(recovered)) == ANS_OK);
    assert(memcmp(payload, recovered, sizeof(payload)) == 0);
    assert(ans_guest_memory_read(&machine, 4090u, recovered, sizeof(recovered)) == ANS_ERR_RANGE);
    assert(ans_guest_memory_write(&machine, UINT64_MAX, payload, sizeof(payload)) == ANS_ERR_RANGE);
    assert(ans_guest_memory_read(&machine, 0u, NULL, 1u) == ANS_ERR_ARGUMENT);
    assert(ans_guest_memory_write(&machine, 0u, payload, 0u) == ANS_ERR_ARGUMENT);
    assert(ans_machine_start(&machine) == ANS_OK && machine.running);
    assert(ans_machine_start(&machine) == ANS_ERR_STATE);
    assert(ans_machine_stop(&machine) == ANS_OK && !machine.running);
    assert(ans_machine_stop(&machine) == ANS_ERR_STATE);
    ans_machine_destroy(&machine);
    assert(!machine.initialized && machine.ram == NULL);
    assert(ans_guest_memory_read(&machine, 0u, recovered, sizeof(recovered)) == ANS_ERR_STATE);
    ans_machine_destroy(NULL);
}

static void test_addressed_memory_and_entry(void)
{
    struct ans_machine machine = {0};
    uint32_t value = 0xd503201fu;
    const uint64_t guest_base = UINT64_C(0x40000000);

    assert(ans_machine_init_at(&machine, guest_base, 4096u) == ANS_OK);
    assert(ans_guest_memory_write(&machine, guest_base + 64u, &value, sizeof(value)) == ANS_OK);
    value = 0u;
    assert(ans_guest_memory_read(&machine, guest_base + 64u, &value, sizeof(value)) == ANS_OK);
    assert(value == 0xd503201fu);
    assert(ans_guest_memory_read(&machine, guest_base - 4u, &value, sizeof(value)) == ANS_ERR_RANGE);
    assert(ans_machine_set_entry(&machine, guest_base + 64u) == ANS_OK);
    assert(machine.cpu.pc == guest_base + 64u);
    assert(ans_machine_set_entry(&machine, guest_base + 65u) == ANS_ERR_ALIGNMENT);
    assert(ans_machine_set_entry(&machine, guest_base + 4096u) == ANS_ERR_RANGE);
    ans_machine_destroy(&machine);
}

static void test_integer_execution_and_conditional_branch(void)
{
    struct ans_machine machine = {0};
    const uint64_t guest_base = UINT64_C(0x40000000);
    const uint64_t code_address = guest_base + 0x100u;
    const uint32_t code[] = {
        0xd28000a0u, /* movz x0, #5 */
        0x91000c01u, /* add x1, x0, #3 */
        0xf9000041u, /* str x1, [x2] */
        0xf9400043u, /* ldr x3, [x2] */
        0xf100207fu, /* subs xzr, x3, #8 */
        0x54000040u, /* b.eq +8 */
        0xd2800025u, /* movz x5, #1 (skipped) */
        0xd2800045u, /* movz x5, #2 */
        0xd503205fu  /* wfe */
    };
    uint64_t executed = 0u;

    assert(ans_machine_init_at(&machine, guest_base, 4096u) == ANS_OK);
    write_code(&machine, code_address, code, sizeof(code) / sizeof(code[0]));
    machine.cpu.x[2] = guest_base + 0x300u;
    assert(ans_machine_set_entry(&machine, code_address) == ANS_OK);
    assert(ans_machine_start(&machine) == ANS_OK);
    assert(ans_cpu_run(&machine, 32u, &executed) == ANS_CPU_YIELDED);
    assert(executed == 8u);
    assert(machine.cpu.x[0] == 5u);
    assert(machine.cpu.x[1] == 8u);
    assert(machine.cpu.x[3] == 8u);
    assert(machine.cpu.x[5] == 2u);
    assert(machine.cpu.pc == code_address + 9u * 4u);
    assert(ans_machine_stop(&machine) == ANS_OK);
    ans_machine_destroy(&machine);
}

static void test_adrp_and_add_sp(void)
{
    struct ans_machine machine = {0};
    const uint64_t guest_base = UINT64_C(0x40000000);
    const uint64_t code_address = guest_base + 0x1000u;
    const uint32_t code[] = {
        0xd0000006u, /* adrp x6, current_page + 2 pages */
        0x910000d1u, /* add x17, x6, #0 */
        0x910000dfu, /* add sp, x6, #0 */
        0xd503205fu  /* wfe */
    };
    uint64_t executed = 0u;

    assert(ans_machine_init_at(&machine, guest_base, 16384u) == ANS_OK);
    write_code(&machine, code_address, code, sizeof(code) / sizeof(code[0]));
    assert(ans_machine_set_entry(&machine, code_address) == ANS_OK);
    assert(ans_machine_start(&machine) == ANS_OK);
    assert(ans_cpu_run(&machine, 8u, &executed) == ANS_CPU_YIELDED);
    assert(machine.cpu.x[6] == code_address + 0x2000u);
    assert(machine.cpu.x[17] == code_address + 0x2000u);
    assert(machine.cpu.sp == code_address + 0x2000u);
    assert(executed == 4u);
    ans_machine_destroy(&machine);
}

static void test_shifted_arithmetic_and_unsigned_branch(void)
{
    struct ans_machine machine = {0};
    const uint64_t guest_base = UINT64_C(0x40000000);
    const uint64_t code_address = guest_base + 0x180u;
    const uint32_t code[] = {
        0xd2800140u, /* movz x0, #10 */
        0xd2800161u, /* movz x1, #11 */
        0xeb01001fu, /* subs xzr, x0, x1 */
        0x54000043u, /* b.lo +8 */
        0xd2800022u, /* movz x2, #1 (skipped) */
        0xd2800042u, /* movz x2, #2 */
        0xd503205fu  /* wfe */
    };
    uint64_t executed = 0u;

    assert(ans_machine_init_at(&machine, guest_base, 4096u) == ANS_OK);
    write_code(&machine, code_address, code, sizeof(code) / sizeof(code[0]));
    assert(ans_machine_set_entry(&machine, code_address) == ANS_OK);
    assert(ans_machine_start(&machine) == ANS_OK);
    assert(ans_cpu_run(&machine, 16u, &executed) == ANS_CPU_YIELDED);
    assert(machine.cpu.x[0] == 10u && machine.cpu.x[1] == 11u);
    assert(machine.cpu.x[2] == 2u);
    assert((machine.cpu.nzcv & 0x8u) != 0u);
    assert((machine.cpu.nzcv & 0x2u) == 0u);
    assert(executed == 6u);
    ans_machine_destroy(&machine);
}

static void test_unscaled_load_store_negative_offset(void)
{
    struct ans_machine machine = {0};
    const uint64_t guest_base = UINT64_C(0x40000000);
    const uint64_t code_address = guest_base + 0x240u;
    const uint32_t code[] = {
        0xd2800aa0u, /* movz x0, #0x55 */
        0xf81f8040u, /* stur x0, [x2, #-8] */
        0xf85f8041u, /* ldur x1, [x2, #-8] */
        0xd503205fu  /* wfe */
    };
    uint64_t executed = 0u;

    assert(ans_machine_init_at(&machine, guest_base, 4096u) == ANS_OK);
    write_code(&machine, code_address, code, sizeof(code) / sizeof(code[0]));
    machine.cpu.x[2] = guest_base + 0x208u;
    assert(ans_machine_set_entry(&machine, code_address) == ANS_OK);
    assert(ans_machine_start(&machine) == ANS_OK);
    assert(ans_cpu_run(&machine, 8u, &executed) == ANS_CPU_YIELDED);
    assert(machine.cpu.x[1] == 0x55u);
    assert(executed == 4u);
    ans_machine_destroy(&machine);
}

static void put_le16(uint8_t *p, uint16_t value)
{
    p[0] = (uint8_t)value;
    p[1] = (uint8_t)(value >> 8);
}

static void put_le32(uint8_t *p, uint32_t value)
{
    p[0] = (uint8_t)value;
    p[1] = (uint8_t)(value >> 8);
    p[2] = (uint8_t)(value >> 16);
    p[3] = (uint8_t)(value >> 24);
}

static void put_le64(uint8_t *p, uint64_t value)
{
    put_le32(p, (uint32_t)value);
    put_le32(p + 4u, (uint32_t)(value >> 32));
}

static void make_minimal_aarch64_elf(uint8_t image[128], uint64_t guest_base)
{
    const uint64_t entry = guest_base + 0x100u;
    memset(image, 0, 128u);
    image[0] = 0x7fu; image[1] = 'E'; image[2] = 'L'; image[3] = 'F';
    image[4] = 2u; image[5] = 1u; image[6] = 1u;
    put_le16(image + 16u, 2u);       /* ET_EXEC */
    put_le16(image + 18u, 183u);     /* EM_AARCH64 */
    put_le32(image + 20u, 1u);
    put_le64(image + 24u, entry);
    put_le64(image + 32u, 64u);
    put_le16(image + 52u, 64u);
    put_le16(image + 54u, 56u);
    put_le16(image + 56u, 1u);
    put_le32(image + 64u, 1u);       /* PT_LOAD */
    put_le32(image + 68u, 5u);       /* PF_R | PF_X */
    put_le64(image + 72u, 120u);     /* p_offset */
    put_le64(image + 80u, entry);    /* p_vaddr */
    put_le64(image + 88u, entry);    /* p_paddr */
    put_le64(image + 96u, 4u);       /* p_filesz */
    put_le64(image + 104u, 12u);     /* p_memsz */
    put_le64(image + 112u, 4u);      /* p_align */
    put_le32(image + 120u, 0xd503201fu); /* NOP */
}

static void test_validated_elf_load_and_zero_fill(void)
{
    struct ans_machine machine = {0};
    const uint64_t guest_base = UINT64_C(0x40000000);
    uint8_t image[128];
    uint8_t loaded[12];
    uint64_t entry = 0u;

    make_minimal_aarch64_elf(image, guest_base);
    assert(ans_machine_init_at(&machine, guest_base, 4096u) == ANS_OK);
    assert(ans_machine_load_elf(&machine, image, sizeof(image), &entry) == ANS_OK);
    assert(entry == guest_base + 0x100u);
    assert(machine.cpu.pc == entry);
    memset(loaded, 0xff, sizeof(loaded));
    assert(ans_guest_memory_read(&machine, entry, loaded, sizeof(loaded)) == ANS_OK);
    assert(loaded[0] == 0x1fu && loaded[1] == 0x20u
            && loaded[2] == 0x03u && loaded[3] == 0xd5u);
    for (size_t i = 4u; i < sizeof(loaded); ++i) assert(loaded[i] == 0u);
    ans_machine_destroy(&machine);
}

static void test_elf_loader_rejects_invalid_machine_and_ranges(void)
{
    struct ans_machine machine = {0};
    const uint64_t guest_base = UINT64_C(0x40000000);
    uint8_t image[128];
    uint8_t original[128];

    make_minimal_aarch64_elf(image, guest_base);
    assert(ans_machine_init_at(&machine, guest_base, 4096u) == ANS_OK);
    memcpy(original, image, sizeof(image));
    put_le16(image + 18u, 62u); /* x86-64, not AArch64 */
    assert(ans_machine_load_elf(&machine, image, sizeof(image), NULL) == ANS_ERR_FORMAT);
    memcpy(image, original, sizeof(image));
    put_le64(image + 104u, 0x2000u); /* PT_LOAD exceeds guest RAM */
    assert(ans_machine_load_elf(&machine, image, sizeof(image), NULL) == ANS_ERR_RANGE);
    ans_machine_destroy(&machine);
}

static void test_conditional_select_and_compare(void)
{
    struct ans_machine machine = {0};
    const uint64_t guest_base = UINT64_C(0x40000000);
    const uint64_t code_address = guest_base + 0x300u;
    const uint32_t code[] = {
        0xd2800040u, /* movz x0, #2 */
        0xf100041fu, /* subs xzr, x0, #1: C=1, Z=0 */
        0x1a822129u, /* csel w9, w9, w2, hs */
        0x9a9f37f5u, /* cset x21, hs */
        0x7a401844u, /* ccmp w2, #0, #4, ne */
        0xd503205fu  /* wfe */
    };
    uint64_t executed = 0u;

    assert(ans_machine_init_at(&machine, guest_base, 4096u) == ANS_OK);
    write_code(&machine, code_address, code, sizeof(code) / sizeof(code[0]));
    machine.cpu.x[9] = 7u;
    machine.cpu.x[2] = 11u;
    assert(ans_machine_set_entry(&machine, code_address) == ANS_OK);
    assert(ans_machine_start(&machine) == ANS_OK);
    assert(ans_cpu_run(&machine, 16u, &executed) == ANS_CPU_YIELDED);
    assert(machine.cpu.x[9] == 7u);
    assert(machine.cpu.x[21] == 1u);
    assert((machine.cpu.nzcv & 0x2u) != 0u);
    assert((machine.cpu.nzcv & 0x4u) == 0u);
    assert(executed == 6u);
    ans_machine_destroy(&machine);
}

static void test_logical_bitfield_shift_and_multiply(void)
{
    struct ans_machine machine = {0};
    const uint64_t guest_base = UINT64_C(0x40000000);
    const uint64_t code_address = guest_base + 0x380u;
    const uint32_t code[] = {
        0xd2801ea0u, /* movz x0, #0xf5 */
        0x92400c00u, /* and x0, x0, #0xf */
        0xd2824681u, /* movz x1, #0x1234 */
        0xd3777c21u, /* ubfiz x1, x1, #9, #32 */
        0xd2820006u, /* movz x6, #0x1000 */
        0xd2800082u, /* movz x2, #4 */
        0x9ac224c0u, /* lsr x0, x6, x2 */
        0xd28000e3u, /* movz x3, #7 */
        0x9ac30802u, /* udiv x2, x0, x3 */
        0x9b038042u, /* msub x2, x2, x3, x0 */
        0xd2800197u, /* movz x23, #12 */
        0xd28000a2u, /* movz x2, #5 */
        0x9ba27ee2u, /* umull x2, w23, w2 */
        0xd503205fu  /* wfe */
    };
    uint64_t executed = 0u;

    assert(ans_machine_init_at(&machine, guest_base, 4096u) == ANS_OK);
    write_code(&machine, code_address, code, sizeof(code) / sizeof(code[0]));
    assert(ans_machine_set_entry(&machine, code_address) == ANS_OK);
    assert(ans_machine_start(&machine) == ANS_OK);
    assert(ans_cpu_run(&machine, 32u, &executed) == ANS_CPU_YIELDED);
    assert(machine.cpu.x[0] == 0x100u);
    assert(machine.cpu.x[1] == 0x246800u);
    assert(machine.cpu.x[2] == 60u);
    assert(executed == 14u);
    ans_machine_destroy(&machine);
}

static void test_register_offset_memory_and_tbz(void)
{
    struct ans_machine machine = {0};
    const uint64_t guest_base = UINT64_C(0x40000000);
    const uint64_t code_address = guest_base + 0x400u;
    const uint32_t code[] = {
        0x362800e1u, /* tbz w1, #5, +28 */
        0xd2800027u, /* movz x7, #1 (skipped) */
        0xd2800047u,
        0xd2800067u,
        0xd2800087u,
        0xd28000a7u,
        0xd28000c7u,
        0x38606883u, /* ldrb w3, [x4, x0] */
        0x38216883u, /* strb w3, [x4, x1] */
        0xd503205fu  /* wfe */
    };
    const uint8_t byte_value = 0x7bu;
    uint8_t stored = 0u;
    uint64_t executed = 0u;

    assert(ans_machine_init_at(&machine, guest_base, 4096u) == ANS_OK);
    write_code(&machine, code_address, code, sizeof(code) / sizeof(code[0]));
    assert(ans_guest_memory_write(&machine, guest_base + 0x305u,
                                  &byte_value, sizeof(byte_value)) == ANS_OK);
    machine.cpu.x[0] = 5u;
    machine.cpu.x[1] = 8u;
    machine.cpu.x[4] = guest_base + 0x300u;
    machine.cpu.x[1] = 8u; /* TBZ tests W1 bit 5; it remains clear. */
    assert(ans_machine_set_entry(&machine, code_address) == ANS_OK);
    assert(ans_machine_start(&machine) == ANS_OK);
    assert(ans_cpu_run(&machine, 16u, &executed) == ANS_CPU_YIELDED);
    assert(ans_guest_memory_read(&machine, guest_base + 0x308u,
                                 &stored, sizeof(stored)) == ANS_OK);
    assert(stored == byte_value);
    assert(machine.cpu.x[7] == 0u);
    assert(executed == 4u);
    ans_machine_destroy(&machine);
}

struct test_mmio_device {
    uint32_t registers[1024];
    unsigned reads;
    unsigned writes;
};

static enum ans_status test_mmio_read(void *context, uint64_t offset,
                                      size_t width, uint64_t *value)
{
    struct test_mmio_device *device = (struct test_mmio_device *)context;
    if (device == NULL || value == NULL || width != 4u
            || (offset & 3u) != 0u || offset >= sizeof(device->registers))
        return ANS_ERR_RANGE;
    *value = device->registers[offset / 4u];
    ++device->reads;
    return ANS_OK;
}

static enum ans_status test_mmio_write(void *context, uint64_t offset,
                                       size_t width, uint64_t value)
{
    struct test_mmio_device *device = (struct test_mmio_device *)context;
    if (device == NULL || width != 4u || (offset & 3u) != 0u
            || offset >= sizeof(device->registers))
        return ANS_ERR_RANGE;
    device->registers[offset / 4u] = (uint32_t)value;
    ++device->writes;
    return ANS_OK;
}

static void test_address_mapped_mmio_from_cpu(void)
{
    struct ans_machine machine = {0};
    struct test_mmio_device device = {0};
    const uint64_t guest_base = UINT64_C(0x40000000);
    const uint64_t mmio_base = UINT64_C(0x09000000);
    const uint64_t code_address = guest_base + 0x500u;
    const uint32_t code[] = {
        0xd2824680u, /* movz x0, #0x1234 */
        0xb9000020u, /* str w0, [x1] */
        0xb9400022u, /* ldr w2, [x1] */
        0xd503205fu  /* wfe */
    };
    uint64_t executed = 0u;

    assert(ans_machine_init_at(&machine, guest_base, 4096u) == ANS_OK);
    assert(ans_machine_map_mmio(&machine, mmio_base, 0x1000u,
                                test_mmio_read, test_mmio_write, &device) == ANS_OK);
    assert(ans_machine_map_mmio(&machine, mmio_base + 0x800u, 0x100u,
                                test_mmio_read, test_mmio_write, &device) == ANS_ERR_RANGE);
    assert(ans_machine_map_mmio(&machine, guest_base + 0x100u, 0x100u,
                                test_mmio_read, test_mmio_write, &device) == ANS_ERR_RANGE);
    write_code(&machine, code_address, code, sizeof(code) / sizeof(code[0]));
    machine.cpu.x[1] = mmio_base + 0x20u;
    assert(ans_machine_set_entry(&machine, code_address) == ANS_OK);
    assert(ans_machine_start(&machine) == ANS_OK);
    assert(ans_cpu_run(&machine, 8u, &executed) == ANS_CPU_YIELDED);
    assert(device.writes == 1u && device.reads == 1u);
    assert(device.registers[8] == 0x1234u);
    assert(machine.cpu.x[2] == 0x1234u);
    assert(executed == 4u);
    ans_machine_destroy(&machine);
}

struct uart_capture {
    char bytes[64];
    size_t length;
};

static void capture_uart_output(void *context, char character)
{
    struct uart_capture *capture = (struct uart_capture *)context;
    if (capture->length < sizeof(capture->bytes))
        capture->bytes[capture->length++] = character;
}

static void test_pl011_uart_mmio_from_cpu(void)
{
    struct ans_machine machine = {0};
    struct ans_pl011 uart;
    struct uart_capture capture = {0};
    const uint64_t guest_base = UINT64_C(0x40000000);
    const uint64_t uart_base = UINT64_C(0x09000000);
    const uint64_t code_address = guest_base + 0x580u;
    const uint32_t code[] = {
        0xd2800820u, /* movz x0, #'A' */
        0xb9000020u, /* str w0, [x1, #0] -> UART DR */
        0xb9401822u, /* ldr w2, [x1, #0x18] -> UART FR */
        0xd503205fu  /* wfe */
    };
    uint64_t executed = 0u;

    assert(ans_machine_init_at(&machine, guest_base, 4096u) == ANS_OK);
    assert(ans_pl011_attach(&machine, &uart, uart_base,
                            capture_uart_output, &capture) == ANS_OK);
    write_code(&machine, code_address, code, sizeof(code) / sizeof(code[0]));
    machine.cpu.x[1] = uart_base;
    assert(ans_machine_set_entry(&machine, code_address) == ANS_OK);
    assert(ans_machine_start(&machine) == ANS_OK);
    assert(ans_cpu_run(&machine, 8u, &executed) == ANS_CPU_YIELDED);
    assert(capture.length == 1u && capture.bytes[0] == 'A');
    assert(uart.transmitted_characters == 1u);
    assert(machine.cpu.x[2] == ((1u << 7) | (1u << 4)));
    assert(executed == 4u);
    ans_machine_destroy(&machine);
}

struct test_block_backend {
    uint8_t sectors[4][512];
    unsigned reads;
    unsigned writes;
    unsigned flushes;
};

static enum ans_status test_block_read(void *context, uint64_t first_sector,
                                       uint32_t sector_count, void *buffer)
{
    struct test_block_backend *disk = (struct test_block_backend *)context;
    if (disk == NULL || buffer == NULL || sector_count == 0u
            || first_sector > 4u || sector_count > 4u - first_sector)
        return ANS_ERR_RANGE;
    memcpy(buffer, disk->sectors[first_sector], (size_t)sector_count * 512u);
    ++disk->reads;
    return ANS_OK;
}

static enum ans_status test_block_write(void *context, uint64_t first_sector,
                                        uint32_t sector_count, const void *buffer)
{
    struct test_block_backend *disk = (struct test_block_backend *)context;
    if (disk == NULL || buffer == NULL || sector_count == 0u
            || first_sector > 4u || sector_count > 4u - first_sector)
        return ANS_ERR_RANGE;
    memcpy(disk->sectors[first_sector], buffer, (size_t)sector_count * 512u);
    ++disk->writes;
    return ANS_OK;
}

static enum ans_status test_block_flush(void *context)
{
    struct test_block_backend *disk = (struct test_block_backend *)context;
    if (disk == NULL) return ANS_ERR_ARGUMENT;
    ++disk->flushes;
    return ANS_OK;
}

static void mmio_write32(struct ans_machine *machine, uint64_t address, uint32_t value)
{
    assert(ans_guest_memory_write(machine, address, &value, sizeof(value)) == ANS_OK);
}

static void mmio_read32(struct ans_machine *machine, uint64_t address, uint32_t *value)
{
    assert(ans_guest_memory_read(machine, address, value, sizeof(*value)) == ANS_OK);
}

static void build_virtq_descriptor(uint8_t descriptor[16], uint64_t address,
                                   uint32_t length, uint16_t flags, uint16_t next)
{
    put_le64(descriptor, address);
    put_le32(descriptor + 8u, length);
    put_le16(descriptor + 12u, flags);
    put_le16(descriptor + 14u, next);
}

static void build_virtio_header(uint8_t header[16], uint32_t type, uint64_t sector)
{
    put_le32(header, type);
    put_le32(header + 4u, 0u);
    put_le64(header + 8u, sector);
}

static void test_virtio_mmio_block_read_write_flush(void)
{
    struct ans_machine machine = {0};
    struct ans_virtio_blk virtio;
    struct test_block_backend disk = {0};
    struct ans_block_backend backend = {
        .context = &disk,
        .sector_count = 4u,
        .read = test_block_read,
        .write = test_block_write,
        .flush = test_block_flush
    };
    const uint64_t guest_base = UINT64_C(0x40000000);
    const uint64_t mmio_base = UINT64_C(0x0a000000);
    const uint64_t desc = guest_base + 0x800u;
    const uint64_t avail = guest_base + 0x900u;
    const uint64_t used = guest_base + 0x980u;
    const uint64_t header = guest_base + 0xa00u;
    const uint64_t data = guest_base + 0xb00u;
    const uint64_t status = guest_base + 0xd00u;
    uint8_t descriptor_bytes[16];
    uint8_t header_bytes[16];
    uint8_t sector_data[512];
    uint8_t received[512];
    uint8_t status_byte = 0xffu;
    uint8_t used_index_bytes[2];
    uint8_t used_element_bytes[8];
    uint32_t register_value = 0u;

    for (size_t i = 0u; i < sizeof(disk.sectors[1]); ++i)
        disk.sectors[1][i] = (uint8_t)(i ^ 0x5au);
    for (size_t i = 0u; i < sizeof(sector_data); ++i)
        sector_data[i] = (uint8_t)(0xa5u ^ (uint8_t)i);

    assert(ans_machine_init_at(&machine, guest_base, 4096u) == ANS_OK);
    assert(ans_virtio_blk_attach(&machine, &virtio, mmio_base, &backend) == ANS_OK);

    mmio_read32(&machine, mmio_base + 0x000u, &register_value);
    assert(register_value == 0x74726976u);
    mmio_read32(&machine, mmio_base + 0x004u, &register_value);
    assert(register_value == 2u);
    mmio_read32(&machine, mmio_base + 0x008u, &register_value);
    assert(register_value == 2u);
    mmio_read32(&machine, mmio_base + 0x034u, &register_value);
    assert(register_value == 8u);
    mmio_read32(&machine, mmio_base + 0x200u, &register_value);
    assert(register_value == 0u);
    mmio_read32(&machine, mmio_base + 31u * 0x200u, &register_value);
    assert(register_value == 0u);

    mmio_write32(&machine, mmio_base + 0x024u, 0u);
    mmio_write32(&machine, mmio_base + 0x020u, 1u << 9);
    mmio_write32(&machine, mmio_base + 0x024u, 1u);
    mmio_write32(&machine, mmio_base + 0x020u, 1u);
    mmio_write32(&machine, mmio_base + 0x070u, 1u);
    mmio_write32(&machine, mmio_base + 0x070u, 3u);
    mmio_write32(&machine, mmio_base + 0x070u, 11u);
    mmio_read32(&machine, mmio_base + 0x070u, &register_value);
    assert(register_value == 11u);

    mmio_write32(&machine, mmio_base + 0x030u, 0u);
    mmio_write32(&machine, mmio_base + 0x038u, 8u);
    mmio_write32(&machine, mmio_base + 0x080u, (uint32_t)desc);
    mmio_write32(&machine, mmio_base + 0x084u, (uint32_t)(desc >> 32));
    mmio_write32(&machine, mmio_base + 0x090u, (uint32_t)avail);
    mmio_write32(&machine, mmio_base + 0x094u, (uint32_t)(avail >> 32));
    mmio_write32(&machine, mmio_base + 0x0a0u, (uint32_t)used);
    mmio_write32(&machine, mmio_base + 0x0a4u, (uint32_t)(used >> 32));
    mmio_write32(&machine, mmio_base + 0x044u, 1u);
    mmio_write32(&machine, mmio_base + 0x070u, 15u);

    build_virtq_descriptor(descriptor_bytes, header, 16u, 1u, 1u);
    assert(ans_guest_memory_write(&machine, desc, descriptor_bytes, sizeof(descriptor_bytes)) == ANS_OK);
    build_virtq_descriptor(descriptor_bytes, data, 512u, 3u, 2u);
    assert(ans_guest_memory_write(&machine, desc + 16u, descriptor_bytes, sizeof(descriptor_bytes)) == ANS_OK);
    build_virtq_descriptor(descriptor_bytes, status, 1u, 2u, 0u);
    assert(ans_guest_memory_write(&machine, desc + 32u, descriptor_bytes, sizeof(descriptor_bytes)) == ANS_OK);
    build_virtio_header(header_bytes, 0u, 1u);
    assert(ans_guest_memory_write(&machine, header, header_bytes, sizeof(header_bytes)) == ANS_OK);
    put_le16(used_index_bytes, 0u);
    assert(ans_guest_memory_write(&machine, avail + 4u, used_index_bytes, sizeof(used_index_bytes)) == ANS_OK);
    put_le16(used_index_bytes, 1u);
    assert(ans_guest_memory_write(&machine, avail + 2u, used_index_bytes, sizeof(used_index_bytes)) == ANS_OK);
    assert(ans_guest_memory_write(&machine, used, (uint8_t[70]){0}, 70u) == ANS_OK);

    mmio_write32(&machine, mmio_base + 0x050u, 0u);
    assert(ans_guest_memory_read(&machine, status, &status_byte, 1u) == ANS_OK);
    assert(ans_guest_memory_read(&machine, data, received, sizeof(received)) == ANS_OK);
    if (memcmp(received, disk.sectors[1], sizeof(received)) != 0) {
        size_t mismatch = 0u;
        while (mismatch < sizeof(received)
                && received[mismatch] == disk.sectors[1][mismatch]) ++mismatch;
        fprintf(stderr, "VirtIO read mismatch at %zu: guest=0x%02x backend=0x%02x reads=%u status=0x%02x avail=%u used=%u\\n",
                mismatch, received[mismatch], disk.sectors[1][mismatch],
                disk.reads, status_byte, virtio.last_available_index, virtio.last_used_index);
    }
    assert(memcmp(received, disk.sectors[1], sizeof(received)) == 0);
    assert(status_byte == 0u && disk.reads == 1u);
    assert(ans_guest_memory_read(&machine, used + 2u, used_index_bytes, 2u) == ANS_OK);
    assert((uint16_t)((uint16_t)used_index_bytes[0] | ((uint16_t)used_index_bytes[1] << 8)) == 1u);
    assert(ans_guest_memory_read(&machine, used + 4u, used_element_bytes, 8u) == ANS_OK);
    assert(used_element_bytes[0] == 0u && used_element_bytes[1] == 0u
            && used_element_bytes[2] == 0u && used_element_bytes[3] == 0u);
    assert(((uint32_t)used_element_bytes[4]
            | ((uint32_t)used_element_bytes[5] << 8)
            | ((uint32_t)used_element_bytes[6] << 16)
            | ((uint32_t)used_element_bytes[7] << 24)) == 513u);

    build_virtq_descriptor(descriptor_bytes, data, 512u, 1u, 2u);
    assert(ans_guest_memory_write(&machine, desc + 16u, descriptor_bytes, sizeof(descriptor_bytes)) == ANS_OK);
    build_virtio_header(header_bytes, 1u, 0u);
    assert(ans_guest_memory_write(&machine, header, header_bytes, sizeof(header_bytes)) == ANS_OK);
    assert(ans_guest_memory_write(&machine, data, sector_data, sizeof(sector_data)) == ANS_OK);
    put_le16(used_index_bytes, 2u);
    assert(ans_guest_memory_write(&machine, avail + 2u, used_index_bytes, sizeof(used_index_bytes)) == ANS_OK);
    put_le16(used_index_bytes, 0u);
    assert(ans_guest_memory_write(&machine, avail + 6u, used_index_bytes, sizeof(used_index_bytes)) == ANS_OK);
    mmio_write32(&machine, mmio_base + 0x050u, 0u);
    assert(memcmp(disk.sectors[0], sector_data, sizeof(sector_data)) == 0);
    assert(ans_guest_memory_read(&machine, status, &status_byte, 1u) == ANS_OK);
    assert(status_byte == 0u && disk.writes == 1u);
    assert(ans_guest_memory_read(&machine, used + 2u, used_index_bytes, 2u) == ANS_OK);
    assert((uint16_t)((uint16_t)used_index_bytes[0] | ((uint16_t)used_index_bytes[1] << 8)) == 2u);
    assert(ans_guest_memory_read(&machine, used + 12u, used_element_bytes, 8u) == ANS_OK);
    assert(used_element_bytes[4] == 1u && used_element_bytes[5] == 0u
            && used_element_bytes[6] == 0u && used_element_bytes[7] == 0u);

    build_virtq_descriptor(descriptor_bytes, header, 16u, 1u, 2u);
    assert(ans_guest_memory_write(&machine, desc, descriptor_bytes, sizeof(descriptor_bytes)) == ANS_OK);
    build_virtio_header(header_bytes, 4u, 0u);
    assert(ans_guest_memory_write(&machine, header, header_bytes, sizeof(header_bytes)) == ANS_OK);
    put_le16(used_index_bytes, 3u);
    assert(ans_guest_memory_write(&machine, avail + 2u, used_index_bytes, sizeof(used_index_bytes)) == ANS_OK);
    put_le16(used_index_bytes, 0u);
    assert(ans_guest_memory_write(&machine, avail + 8u, used_index_bytes, sizeof(used_index_bytes)) == ANS_OK);
    mmio_write32(&machine, mmio_base + 0x050u, 0u);
    assert(ans_guest_memory_read(&machine, status, &status_byte, 1u) == ANS_OK);
    assert(status_byte == 0u && disk.flushes == 1u);
    assert(ans_guest_memory_read(&machine, used + 2u, used_index_bytes, 2u) == ANS_OK);
    assert((uint16_t)((uint16_t)used_index_bytes[0] | ((uint16_t)used_index_bytes[1] << 8)) == 3u);
    assert(ans_guest_memory_read(&machine, used + 20u, used_element_bytes, 8u) == ANS_OK);
    assert(used_element_bytes[4] == 1u && used_element_bytes[5] == 0u
            && used_element_bytes[6] == 0u && used_element_bytes[7] == 0u);
    mmio_read32(&machine, mmio_base + 0x060u, &register_value);
    assert(register_value == 1u);
    ans_machine_destroy(&machine);
}

static void test_persistent_file_block_backend_is_non_destructive(void)
{
    char path[] = "/tmp/atan-ans-disk-XXXXXX";
    const uint64_t disk_bytes = 4096u;
    struct ans_file_block_backend backend;
    uint8_t initial[512];
    uint8_t replacement[512];
    uint8_t recovered[512];
    uint8_t too_large[513];
    int descriptor = mkstemp(path);

    assert(descriptor >= 0);
    assert(ftruncate(descriptor, (off_t)disk_bytes) == 0);
    for (size_t i = 0u; i < sizeof(initial); ++i) {
        initial[i] = (uint8_t)(i ^ 0x3cu);
        replacement[i] = (uint8_t)(i ^ 0xa7u);
    }
    assert(pwrite(descriptor, initial, sizeof(initial), 512) == (ssize_t)sizeof(initial));
    assert(close(descriptor) == 0);

    assert(ans_file_block_backend_open(path, disk_bytes, &backend) == ANS_OK);
    assert(backend.block.sector_count == disk_bytes / 512u);
    assert(backend.block.read(backend.block.context, 1u, 1u, recovered) == ANS_OK);
    assert(memcmp(initial, recovered, sizeof(initial)) == 0);
    assert(backend.block.write(backend.block.context, 0u, 1u, replacement) == ANS_OK);
    assert(backend.block.flush(backend.block.context) == ANS_OK);
    assert(backend.block.read(backend.block.context, 0u, 1u, recovered) == ANS_OK);
    assert(memcmp(replacement, recovered, sizeof(replacement)) == 0);
    assert(backend.block.read(backend.block.context, 7u, 1u, recovered) == ANS_ERR_RANGE);
    ans_file_block_backend_close(&backend);
    assert(backend.file_descriptor == -1);

    /* Wrong-size images must be rejected without resizing or rewriting them. */
    assert(ans_file_block_backend_open(path, disk_bytes + 512u, &backend) == ANS_ERR_RANGE);
    descriptor = open(path, O_RDONLY);
    assert(descriptor >= 0);
    assert(fstat(descriptor, (struct stat[1]){{0}}) == 0);
    {
        struct stat metadata;
        assert(fstat(descriptor, &metadata) == 0);
        assert(metadata.st_size == (off_t)disk_bytes);
    }
    memset(too_large, 0x5a, sizeof(too_large));
    assert(pread(descriptor, recovered, sizeof(recovered), 0) == (ssize_t)sizeof(recovered));
    assert(memcmp(recovered, replacement, sizeof(recovered)) == 0);
    assert(close(descriptor) == 0);
    assert(unlink(path) == 0);
}

static void test_unsupported_instruction_is_reported(void)
{
    struct ans_machine machine = {0};
    const uint32_t invalid = 0xffffffffu;
    const uint64_t guest_base = UINT64_C(0x40000000);
    const uint64_t code_address = guest_base + 0x100u;

    assert(ans_machine_init_at(&machine, guest_base, 4096u) == ANS_OK);
    assert(ans_guest_memory_write(&machine, code_address, &invalid, sizeof(invalid)) == ANS_OK);
    assert(ans_machine_set_entry(&machine, code_address) == ANS_OK);
    assert(ans_machine_start(&machine) == ANS_OK);
    assert(ans_cpu_step(&machine) == ANS_ERR_UNSUPPORTED);
    assert(machine.cpu.fault_pc == code_address);
    assert(machine.cpu.fault_instruction == invalid);
    ans_machine_destroy(&machine);
}

int main(void)
{
    test_memory_and_lifecycle();
    test_addressed_memory_and_entry();
    test_integer_execution_and_conditional_branch();
    test_adrp_and_add_sp();
    test_shifted_arithmetic_and_unsigned_branch();
    test_unscaled_load_store_negative_offset();
    test_validated_elf_load_and_zero_fill();
    test_elf_loader_rejects_invalid_machine_and_ranges();
    test_conditional_select_and_compare();
    test_logical_bitfield_shift_and_multiply();
    test_register_offset_memory_and_tbz();
    test_address_mapped_mmio_from_cpu();
    test_pl011_uart_mmio_from_cpu();
    test_virtio_mmio_block_read_write_flush();
    test_persistent_file_block_backend_is_non_destructive();
    test_unsupported_instruction_is_reported();
    puts("PASS: aNS lifecycle, guest memory, AArch64 decode, execution and fault reporting.");
    return 0;
}

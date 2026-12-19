#include <ans/engine.h>

#include <assert.h>
#include <stdio.h>
#include <string.h>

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
        0x9100003fu, /* add sp, x1, #0 */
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
    test_unsupported_instruction_is_reported();
    puts("PASS: aNS lifecycle, guest memory, AArch64 decode, execution and fault reporting.");
    return 0;
}

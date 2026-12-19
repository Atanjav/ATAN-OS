#ifndef ANS_ENGINE_H
#define ANS_ENGINE_H

#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>

enum ans_status {
    ANS_OK = 0,
    ANS_ERR_ARGUMENT,
    ANS_ERR_STATE,
    ANS_ERR_RANGE,
    ANS_ERR_MEMORY,
    ANS_ERR_ALIGNMENT,
    ANS_ERR_UNSUPPORTED,
    ANS_ERR_FORMAT,
    ANS_CPU_YIELDED,
    ANS_CPU_HALTED
};

/*
 * Initial AArch64 interpreter state.
 * x[0..30] are general registers; register 31 is decoded as XZR or SP
 * according to the instruction. The virtual address space is identity-mapped
 * to the guest RAM range in this initial stage.
 */
struct ans_cpu_state {
    uint64_t x[31];
    uint64_t sp;
    uint64_t pc;
    uint64_t vbar_el1;
    uint64_t esr_el1;
    uint64_t elr_el1;
    uint64_t far_el1;
    uint64_t daif;
    uint8_t nzcv;
    bool halted;
    uint64_t fault_pc;
    uint32_t fault_instruction;
};

#define ANS_MAX_MMIO_REGIONS 8u

typedef enum ans_status (*ans_mmio_read_fn)(void *context, uint64_t offset,
                                            size_t width, uint64_t *value);
typedef enum ans_status (*ans_mmio_write_fn)(void *context, uint64_t offset,
                                             size_t width, uint64_t value);

struct ans_mmio_region {
    uint64_t base;
    uint64_t size;
    ans_mmio_read_fn read;
    ans_mmio_write_fn write;
    void *context;
};

struct ans_machine {
    uint8_t *ram;
    size_t ram_size;
    uint64_t guest_base;
    bool initialized;
    bool running;
    struct ans_cpu_state cpu;
    struct ans_mmio_region mmio[ANS_MAX_MMIO_REGIONS];
    size_t mmio_count;
};

enum ans_status ans_machine_init(struct ans_machine *machine, size_t ram_size);
enum ans_status ans_machine_init_at(struct ans_machine *machine,
                                    uint64_t guest_base, size_t ram_size);
void ans_machine_destroy(struct ans_machine *machine);
enum ans_status ans_machine_start(struct ans_machine *machine);
enum ans_status ans_machine_stop(struct ans_machine *machine);
enum ans_status ans_machine_set_entry(struct ans_machine *machine, uint64_t entry);
enum ans_status ans_machine_map_mmio(struct ans_machine *machine,
                                     uint64_t base, uint64_t size,
                                     ans_mmio_read_fn read_callback,
                                     ans_mmio_write_fn write_callback,
                                     void *context);
enum ans_status ans_guest_memory_read(const struct ans_machine *machine,
                                      uint64_t guest_address,
                                      void *destination, size_t length);
enum ans_status ans_guest_memory_write(struct ans_machine *machine,
                                       uint64_t guest_address,
                                       const void *source, size_t length);

/* Executes one guest instruction or at most max_steps instructions. */
enum ans_status ans_cpu_step(struct ans_machine *machine);
enum ans_status ans_cpu_run(struct ans_machine *machine, uint64_t max_steps,
                            uint64_t *executed_steps);

#endif

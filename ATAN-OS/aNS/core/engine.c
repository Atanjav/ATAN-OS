#include <ans/engine.h>
#include <stdlib.h>
#include <string.h>
enum ans_status ans_machine_init(struct ans_machine *machine, size_t ram_size)
{
    if (machine == NULL || ram_size == 0u) return ANS_ERR_ARGUMENT;
    if (machine->initialized || machine->ram != NULL) return ANS_ERR_STATE;
    uint8_t *ram = (uint8_t *)calloc(ram_size, sizeof(uint8_t));
    if (ram == NULL) return ANS_ERR_MEMORY;
    machine->ram = ram; machine->ram_size = ram_size;
    machine->initialized = true; machine->running = false;
    return ANS_OK;
}
void ans_machine_destroy(struct ans_machine *machine)
{
    if (machine == NULL) return;
    if (machine->ram != NULL) { memset(machine->ram, 0, machine->ram_size); free(machine->ram); }
    machine->ram = NULL; machine->ram_size = 0u;
    machine->initialized = false; machine->running = false;
}
enum ans_status ans_machine_start(struct ans_machine *machine)
{
    if (machine == NULL) return ANS_ERR_ARGUMENT;
    if (!machine->initialized || machine->ram == NULL || machine->running) return ANS_ERR_STATE;
    machine->running = true; return ANS_OK;
}
enum ans_status ans_machine_stop(struct ans_machine *machine)
{
    if (machine == NULL) return ANS_ERR_ARGUMENT;
    if (!machine->initialized || !machine->running) return ANS_ERR_STATE;
    machine->running = false; return ANS_OK;
}
static enum ans_status validate_range(const struct ans_machine *machine, uint64_t address, const void *buffer, size_t length)
{
    if (machine == NULL || buffer == NULL || length == 0u) return ANS_ERR_ARGUMENT;
    if (!machine->initialized || machine->ram == NULL) return ANS_ERR_STATE;
    if (address > (uint64_t)machine->ram_size || (uint64_t)length > (uint64_t)machine->ram_size - address) return ANS_ERR_RANGE;
    return ANS_OK;
}
enum ans_status ans_guest_memory_read(const struct ans_machine *machine, uint64_t address, void *destination, size_t length)
{
    enum ans_status status = validate_range(machine, address, destination, length);
    if (status != ANS_OK) return status;
    memcpy(destination, machine->ram + (size_t)address, length); return ANS_OK;
}
enum ans_status ans_guest_memory_write(struct ans_machine *machine, uint64_t address, const void *source, size_t length)
{
    enum ans_status status = validate_range(machine, address, source, length);
    if (status != ANS_OK) return status;
    memcpy(machine->ram + (size_t)address, source, length); return ANS_OK;
}

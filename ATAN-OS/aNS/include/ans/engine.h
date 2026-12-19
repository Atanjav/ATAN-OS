#ifndef ANS_ENGINE_H
#define ANS_ENGINE_H
#include <stdbool.h>
#include <stddef.h>
#include <stdint.h>
enum ans_status { ANS_OK = 0, ANS_ERR_ARGUMENT, ANS_ERR_STATE, ANS_ERR_RANGE, ANS_ERR_MEMORY };
/* Initial aNS machine substrate; this API owns guest RAM but does not execute AArch64 yet. */
struct ans_machine { uint8_t *ram; size_t ram_size; bool initialized; bool running; };
enum ans_status ans_machine_init(struct ans_machine *machine, size_t ram_size);
void ans_machine_destroy(struct ans_machine *machine);
enum ans_status ans_machine_start(struct ans_machine *machine);
enum ans_status ans_machine_stop(struct ans_machine *machine);
enum ans_status ans_guest_memory_read(const struct ans_machine *machine, uint64_t guest_address, void *destination, size_t length);
enum ans_status ans_guest_memory_write(struct ans_machine *machine, uint64_t guest_address, const void *source, size_t length);
#endif

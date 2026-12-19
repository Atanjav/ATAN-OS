#ifndef ANS_ELF_LOADER_H
#define ANS_ELF_LOADER_H

#include <ans/engine.h>

/* Loads a validated little-endian ELF64 AArch64 ET_EXEC image into guest RAM. */
enum ans_status ans_machine_load_elf(struct ans_machine *machine,
                                     const void *image, size_t image_size,
                                     uint64_t *entry_out);

#endif

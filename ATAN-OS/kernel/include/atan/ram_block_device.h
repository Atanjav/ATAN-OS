#ifndef ATAN_RAM_BLOCK_DEVICE_H
#define ATAN_RAM_BLOCK_DEVICE_H
#include <stdbool.h>
#include <stddef.h>
#include <atan/block_device.h>
bool atan_ram_block_device_init(struct atan_block_device *device,
                                void *storage, size_t storage_bytes);
#endif

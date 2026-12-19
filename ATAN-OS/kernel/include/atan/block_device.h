#ifndef ATAN_BLOCK_DEVICE_H
#define ATAN_BLOCK_DEVICE_H
#include <stdbool.h>
#include <stdint.h>
#define ATAN_BLOCK_SECTOR_SIZE 512u
struct atan_block_device {
    void *context;
    uint32_t sector_count;
    bool (*read)(void *context, uint32_t first_sector,
                 uint32_t sector_count, void *buffer);
    bool (*write)(void *context, uint32_t first_sector,
                  uint32_t sector_count, const void *buffer);
    bool (*flush)(void *context);
};
bool atan_block_read(struct atan_block_device *device, uint32_t first_sector,
                     uint32_t sector_count, void *buffer);
bool atan_block_write(struct atan_block_device *device, uint32_t first_sector,
                      uint32_t sector_count, const void *buffer);
bool atan_block_flush(struct atan_block_device *device);
#endif

#include <stdint.h>
#include <stddef.h>
#include <atan/ram_block_device.h>

static bool ram_read(void *context, uint32_t first_sector,
                     uint32_t sector_count, void *buffer)
{
    const uint8_t *storage = (const uint8_t *)context;
    uint8_t *destination = (uint8_t *)buffer;
    size_t offset = (size_t)first_sector * ATAN_BLOCK_SECTOR_SIZE;
    size_t bytes = (size_t)sector_count * ATAN_BLOCK_SECTOR_SIZE;
    if (storage == 0 || destination == 0) return false;
    for (size_t i = 0; i < bytes; ++i) destination[i] = storage[offset + i];
    return true;
}

static bool ram_write(void *context, uint32_t first_sector,
                      uint32_t sector_count, const void *buffer)
{
    uint8_t *storage = (uint8_t *)context;
    const uint8_t *source = (const uint8_t *)buffer;
    size_t offset = (size_t)first_sector * ATAN_BLOCK_SECTOR_SIZE;
    size_t bytes = (size_t)sector_count * ATAN_BLOCK_SECTOR_SIZE;
    if (storage == 0 || source == 0) return false;
    for (size_t i = 0; i < bytes; ++i) storage[offset + i] = source[i];
    return true;
}

static bool ram_flush(void *context)
{
    return context != 0;
}

bool atan_ram_block_device_init(struct atan_block_device *device,
                                void *storage, size_t storage_bytes)
{
    if (device == 0 || storage == 0 || storage_bytes == 0u ||
        storage_bytes % ATAN_BLOCK_SECTOR_SIZE != 0u ||
        storage_bytes / ATAN_BLOCK_SECTOR_SIZE > UINT32_MAX) return false;
    device->context = storage;
    device->sector_count =
        (uint32_t)(storage_bytes / ATAN_BLOCK_SECTOR_SIZE);
    device->read = ram_read;
    device->write = ram_write;
    device->flush = ram_flush;
    return true;
}

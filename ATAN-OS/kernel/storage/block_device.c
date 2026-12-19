#include <stddef.h>
#include <atan/block_device.h>

static bool request_is_valid(const struct atan_block_device *device,
                             uint32_t first_sector, uint32_t sector_count,
                             const void *buffer)
{
    if (device == 0 || buffer == 0 || sector_count == 0u ||
        device->sector_count == 0u || first_sector >= device->sector_count)
        return false;
    return sector_count <= device->sector_count - first_sector;
}

bool atan_block_read(struct atan_block_device *device, uint32_t first_sector,
                     uint32_t sector_count, void *buffer)
{
    if (!request_is_valid(device, first_sector, sector_count, buffer) ||
        device->read == 0) return false;
    return device->read(device->context, first_sector, sector_count, buffer);
}

bool atan_block_write(struct atan_block_device *device, uint32_t first_sector,
                      uint32_t sector_count, const void *buffer)
{
    if (!request_is_valid(device, first_sector, sector_count, buffer) ||
        device->write == 0) return false;
    return device->write(device->context, first_sector, sector_count, buffer);
}

bool atan_block_flush(struct atan_block_device *device)
{
    if (device == 0 || device->flush == 0) return false;
    return device->flush(device->context);
}

#ifndef ATAN_FS_H
#define ATAN_FS_H
#include <stdbool.h>
#include <stddef.h>
#include <atan/block_device.h>
#define ATANFS_NAME_MAX 23u
#define ATANFS_MAX_FILES 12u
struct atanfs {
    struct atan_block_device *device;
    bool mounted;
};
bool atanfs_format(struct atan_block_device *device);
bool atanfs_mount(struct atanfs *filesystem,
                  struct atan_block_device *device);
bool atanfs_write_file(struct atanfs *filesystem, const char *name,
                       const void *data, size_t size);
bool atanfs_read_file(struct atanfs *filesystem, const char *name,
                      void *buffer, size_t capacity, size_t *size_out);
#endif

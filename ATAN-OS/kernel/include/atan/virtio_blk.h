#ifndef ATAN_VIRTIO_BLK_H
#define ATAN_VIRTIO_BLK_H

#include <stdbool.h>
#include <atan/block_device.h>

/* QEMU virt: virtio-mmio v2 block device, synchronous single-request queue. */
bool atan_virtio_blk_init(struct atan_block_device *device);
uint32_t atan_virtio_blk_last_error(void);
uint32_t atan_virtio_blk_probe(uint32_t slot, uint32_t register_index);

#endif

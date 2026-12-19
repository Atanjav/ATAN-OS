#ifndef ANS_VIRTIO_BLK_H
#define ANS_VIRTIO_BLK_H

#include <ans/engine.h>

typedef enum ans_status (*ans_block_read_fn)(void *context, uint64_t first_sector,
                                             uint32_t sector_count, void *buffer);
typedef enum ans_status (*ans_block_write_fn)(void *context, uint64_t first_sector,
                                              uint32_t sector_count, const void *buffer);
typedef enum ans_status (*ans_block_flush_fn)(void *context);

struct ans_block_backend {
    void *context;
    uint64_t sector_count;
    ans_block_read_fn read;
    ans_block_write_fn write;
    ans_block_flush_fn flush;
};

/* One synchronous VirtIO-MMIO v2 block device, single queue, polled completions. */
struct ans_virtio_blk {
    struct ans_machine *machine;
    struct ans_block_backend backend;
    uint64_t queue_desc;
    uint64_t queue_avail;
    uint64_t queue_used;
    uint64_t capacity;
    uint32_t device_features_select;
    uint32_t driver_features_select;
    uint32_t driver_features[2];
    uint32_t queue_select;
    uint32_t queue_size;
    uint32_t queue_ready;
    uint32_t status;
    uint32_t interrupt_status;
    uint16_t last_available_index;
    uint16_t last_used_index;
    bool attached;
};

enum ans_status ans_virtio_blk_attach(struct ans_machine *machine,
                                      struct ans_virtio_blk *device,
                                      uint64_t base,
                                      const struct ans_block_backend *backend);

#endif

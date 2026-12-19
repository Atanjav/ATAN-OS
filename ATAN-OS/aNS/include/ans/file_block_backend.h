#ifndef ANS_FILE_BLOCK_BACKEND_H
#define ANS_FILE_BLOCK_BACKEND_H

#include <ans/virtio_blk.h>

/*
 * Opens an existing regular disk image without creating, truncating,
 * resizing or formatting it. Its current size must exactly match expected_bytes.
 */
struct ans_file_block_backend {
    struct ans_block_backend block;
    int file_descriptor;
};

enum ans_status ans_file_block_backend_open(
        const char *path, uint64_t expected_bytes,
        struct ans_file_block_backend *backend);
void ans_file_block_backend_close(struct ans_file_block_backend *backend);

#endif

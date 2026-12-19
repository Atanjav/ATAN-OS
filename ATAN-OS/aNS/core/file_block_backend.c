#define _POSIX_C_SOURCE 200809L

#include <ans/file_block_backend.h>

#include <errno.h>
#include <fcntl.h>
#include <limits.h>
#include <stdint.h>
#include <string.h>
#include <sys/stat.h>
#include <sys/types.h>
#include <unistd.h>

#ifndef O_CLOEXEC
#define O_CLOEXEC 0
#endif

#ifndef O_NOFOLLOW
#define O_NOFOLLOW 0
#endif

#define ANS_FILE_SECTOR_SIZE 512u

static enum ans_status file_backend_transfer(int descriptor,
                                             uint64_t first_sector,
                                             uint32_t sector_count,
                                             void *buffer,
                                             bool write_operation,
                                             uint64_t total_sectors)
{
    uint64_t offset;
    uint64_t remaining;
    uint8_t *bytes = (uint8_t *)buffer;

    if (descriptor < 0 || buffer == NULL || sector_count == 0u)
        return ANS_ERR_ARGUMENT;
    if (first_sector > total_sectors
            || (uint64_t)sector_count > total_sectors - first_sector)
        return ANS_ERR_RANGE;
    if (first_sector > (uint64_t)INT64_MAX / ANS_FILE_SECTOR_SIZE)
        return ANS_ERR_RANGE;

    offset = first_sector * ANS_FILE_SECTOR_SIZE;
    remaining = (uint64_t)sector_count * ANS_FILE_SECTOR_SIZE;
    while (remaining != 0u) {
        size_t chunk = remaining > (uint64_t)SSIZE_MAX
                ? (size_t)SSIZE_MAX : (size_t)remaining;
        ssize_t transferred = write_operation
                ? pwrite(descriptor, bytes, chunk, (off_t)offset)
                : pread(descriptor, bytes, chunk, (off_t)offset);
        if (transferred < 0) {
            if (errno == EINTR) continue;
            return ANS_ERR_STATE;
        }
        if (transferred == 0) return ANS_ERR_RANGE;
        bytes += (size_t)transferred;
        offset += (uint64_t)transferred;
        remaining -= (uint64_t)transferred;
    }
    return ANS_OK;
}

static enum ans_status file_backend_read(void *context, uint64_t first_sector,
                                         uint32_t sector_count, void *buffer)
{
    struct ans_file_block_backend *backend =
            (struct ans_file_block_backend *)context;
    if (backend == NULL) return ANS_ERR_ARGUMENT;
    return file_backend_transfer(backend->file_descriptor, first_sector,
            sector_count, buffer, false, backend->block.sector_count);
}

static enum ans_status file_backend_write(void *context, uint64_t first_sector,
                                          uint32_t sector_count, const void *buffer)
{
    struct ans_file_block_backend *backend =
            (struct ans_file_block_backend *)context;
    if (backend == NULL) return ANS_ERR_ARGUMENT;
    return file_backend_transfer(backend->file_descriptor, first_sector,
            sector_count, (void *)buffer, true, backend->block.sector_count);
}

static enum ans_status file_backend_flush(void *context)
{
    struct ans_file_block_backend *backend =
            (struct ans_file_block_backend *)context;
    if (backend == NULL || backend->file_descriptor < 0)
        return ANS_ERR_ARGUMENT;
    while (fsync(backend->file_descriptor) != 0) {
        if (errno != EINTR) return ANS_ERR_STATE;
    }
    return ANS_OK;
}

enum ans_status ans_file_block_backend_open(
        const char *path, uint64_t expected_bytes,
        struct ans_file_block_backend *backend)
{
    struct stat metadata;
    int descriptor;

    if (path == NULL || path[0] == '\0' || backend == NULL
            || expected_bytes == 0u
            || (expected_bytes % ANS_FILE_SECTOR_SIZE) != 0u)
        return ANS_ERR_ARGUMENT;
    if (expected_bytes / ANS_FILE_SECTOR_SIZE < 4u
            || expected_bytes / ANS_FILE_SECTOR_SIZE > UINT32_MAX)
        return ANS_ERR_RANGE;

    *backend = (struct ans_file_block_backend){.file_descriptor = -1};
    descriptor = open(path, O_RDWR | O_CLOEXEC | O_NOFOLLOW);
    if (descriptor < 0) return ANS_ERR_STATE;
    if (fstat(descriptor, &metadata) != 0 || !S_ISREG(metadata.st_mode)
            || metadata.st_size < 0
            || (uint64_t)metadata.st_size != expected_bytes) {
        (void)close(descriptor);
        return ANS_ERR_RANGE;
    }

    backend->file_descriptor = descriptor;
    backend->block.context = backend;
    backend->block.sector_count = expected_bytes / ANS_FILE_SECTOR_SIZE;
    backend->block.read = file_backend_read;
    backend->block.write = file_backend_write;
    backend->block.flush = file_backend_flush;
    return ANS_OK;
}

void ans_file_block_backend_close(struct ans_file_block_backend *backend)
{
    if (backend == NULL) return;
    if (backend->file_descriptor >= 0) {
        (void)file_backend_flush(backend);
        (void)close(backend->file_descriptor);
    }
    *backend = (struct ans_file_block_backend){.file_descriptor = -1};
}

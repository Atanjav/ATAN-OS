#define _GNU_SOURCE
#include "owner_store_posix.h"

#include <errno.h>
#include <fcntl.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/stat.h>
#include <unistd.h>

#define RECORD_SIZE 32u

static const unsigned char MAGIC[8] = {
    'A', 'T', 'A', 'N', 'O', 'W', 'N', '1'
};

static void put_u64(unsigned char *p, uint64_t value) {
    unsigned i;
    for (i = 0; i < 8u; ++i) {
        p[i] = (unsigned char)(value >> (56u - 8u * i));
    }
}

static uint64_t get_u64(const unsigned char *p) {
    uint64_t value = 0u;
    unsigned i;
    for (i = 0; i < 8u; ++i) {
        value = (value << 8) | p[i];
    }
    return value;
}

static int write_all(int fd, const unsigned char *p, size_t length) {
    size_t written = 0u;
    while (written < length) {
        ssize_t count = write(fd, p + written, length - written);
        if (count < 0 && errno == EINTR) {
            continue;
        }
        if (count <= 0) {
            return 0;
        }
        written += (size_t)count;
    }
    return 1;
}

static int sync_parent(const char *path) {
    char parent[4096];
    char *slash;
    int fd;
    int ok;
    size_t length = strlen(path);

    if (length == 0u || length >= sizeof(parent)) {
        return 0;
    }
    memcpy(parent, path, length + 1u);
    slash = strrchr(parent, '/');
    if (slash == NULL) {
        strcpy(parent, ".");
    } else if (slash == parent) {
        slash[1] = '\0';
    } else {
        *slash = '\0';
    }

    fd = open(parent, O_RDONLY | O_DIRECTORY);
    if (fd < 0) {
        return 0;
    }
    ok = (fsync(fd) == 0);
    (void)close(fd);
    return ok;
}

int atan_owner_posix_create_if_absent(
    void *context,
    const char *name,
    uint64_t credential,
    uint64_t *id_out
) {
    atan_owner_posix_store_t *store = (atan_owner_posix_store_t *)context;
    unsigned char record[RECORD_SIZE] = {0};
    char temporary_path[4096];
    int fd;

    if (store == NULL || store->record_path == NULL || name == NULL ||
        strcmp(name, ATAN_OWNER_DISPLAY_NAME_UTF8) != 0 ||
        credential == 0u || id_out == NULL) {
        return 0;
    }

    *id_out = 0u;
    if (snprintf(temporary_path, sizeof(temporary_path), "%s.tmp.XXXXXX",
                 store->record_path) >= (int)sizeof(temporary_path)) {
        return 0;
    }

    memcpy(record, MAGIC, 8u);
    record[11] = 1u;
    put_u64(record + 12, 1u);
    put_u64(record + 20, credential);

    fd = mkstemp(temporary_path);
    if (fd < 0) {
        return 0;
    }
    if (fchmod(fd, S_IRUSR | S_IWUSR) != 0 ||
        !write_all(fd, record, sizeof(record)) || fsync(fd) != 0) {
        (void)close(fd);
        (void)unlink(temporary_path);
        return 0;
    }
    if (close(fd) != 0) {
        (void)unlink(temporary_path);
        return 0;
    }
    if (link(temporary_path, store->record_path) != 0) {
        (void)unlink(temporary_path);
        return 0;
    }

    (void)unlink(temporary_path);
    if (!sync_parent(store->record_path)) {
        return 0;
    }
    *id_out = 1u;
    return 1;
}

int atan_owner_posix_load(
    const atan_owner_posix_store_t *store,
    uint64_t *id_out,
    uint64_t *credential_out
) {
    unsigned char record[RECORD_SIZE];
    struct stat status;
    size_t done = 0u;
    int fd;

    if (store == NULL || store->record_path == NULL ||
        id_out == NULL || credential_out == NULL) {
        return 0;
    }

    *id_out = 0u;
    *credential_out = 0u;
    fd = open(store->record_path, O_RDONLY | O_NOFOLLOW);
    if (fd < 0) {
        return 0;
    }
    if (fstat(fd, &status) != 0 || !S_ISREG(status.st_mode) ||
        (status.st_mode & 077u) != 0 ||
        status.st_size != (off_t)RECORD_SIZE) {
        (void)close(fd);
        return 0;
    }

    while (done < sizeof(record)) {
        ssize_t count = read(fd, record + done, sizeof(record) - done);
        if (count < 0 && errno == EINTR) {
            continue;
        }
        if (count <= 0) {
            (void)close(fd);
            return 0;
        }
        done += (size_t)count;
    }
    (void)close(fd);

    if (memcmp(record, MAGIC, 8u) != 0 ||
        record[8] != 0u || record[9] != 0u || record[10] != 0u ||
        record[11] != 1u || get_u64(record + 12) == 0u ||
        get_u64(record + 20) == 0u) {
        return 0;
    }

    *id_out = get_u64(record + 12);
    *credential_out = get_u64(record + 20);
    return 1;
}

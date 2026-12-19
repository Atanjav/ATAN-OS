#include <stdint.h>
#include <stddef.h>
#include <atan/atanfs.h>

#define ATANFS_MAGIC 0x41544653u
#define ATANFS_VERSION 1u
#define ATANFS_DIRECTORY_SECTOR 1u
#define ATANFS_DATA_START 2u
#define ATANFS_ENTRY_USED 1u

struct atanfs_superblock {
    uint32_t magic, version, sector_size, total_sectors;
    uint32_t directory_sector, data_start_sector;
    uint8_t reserved[488];
};
struct atanfs_directory_entry {
    char name[24];
    uint32_t start_sector, sector_count, size_bytes, flags;
};
struct atanfs_directory {
    struct atanfs_directory_entry entries[ATANFS_MAX_FILES];
    uint8_t reserved[32];
};

_Static_assert(sizeof(struct atanfs_superblock) == ATAN_BLOCK_SECTOR_SIZE,
               "ATANFS superblock must occupy one sector");
_Static_assert(sizeof(struct atanfs_directory) == ATAN_BLOCK_SECTOR_SIZE,
               "ATANFS directory must occupy one sector");

static void zero_bytes(void *destination, size_t length)
{
    uint8_t *out = (uint8_t *)destination;
    for (size_t i = 0; i < length; ++i) out[i] = 0u;
}
static void copy_bytes(void *destination, const void *source, size_t length)
{
    uint8_t *out = (uint8_t *)destination;
    const uint8_t *in = (const uint8_t *)source;
    for (size_t i = 0; i < length; ++i) out[i] = in[i];
}
static size_t text_length(const char *value)
{
    size_t length = 0u;
    while (value[length] != '\0') ++length;
    return length;
}
static int text_compare(const char *left, const char *right)
{
    while (*left != '\0' && *left == *right) {
        ++left;
        ++right;
    }
    return (int)(unsigned char)*left - (int)(unsigned char)*right;
}
static bool valid_name(const char *name)
{
    size_t length = 0u;
    if (name == 0 || name[0] == '\0') return false;
    while (length < 24u && name[length] != '\0') {
        unsigned char c = (unsigned char)name[length];
        bool allowed = (c >= 'a' && c <= 'z') ||
                       (c >= 'A' && c <= 'Z') ||
                       (c >= '0' && c <= '9') ||
                       c == '.' || c == '_' || c == '-';
        if (!allowed) return false;
        ++length;
    }
    if (length == 0u || length > ATANFS_NAME_MAX || length == 24u)
        return false;
    if ((length == 1u && name[0] == '.') ||
        (length == 2u && name[0] == '.' && name[1] == '.')) return false;
    return true;
}
static bool read_directory(struct atanfs *filesystem,
                           struct atanfs_directory *directory)
{
    return atan_block_read(filesystem->device, ATANFS_DIRECTORY_SECTOR, 1u,
                           directory);
}

bool atanfs_format(struct atan_block_device *device)
{
    struct atanfs_superblock superblock;
    struct atanfs_directory directory;
    if (device == 0 || device->sector_count < 4u) return false;
    zero_bytes(&superblock, sizeof(superblock));
    superblock.magic = ATANFS_MAGIC;
    superblock.version = ATANFS_VERSION;
    superblock.sector_size = ATAN_BLOCK_SECTOR_SIZE;
    superblock.total_sectors = device->sector_count;
    superblock.directory_sector = ATANFS_DIRECTORY_SECTOR;
    superblock.data_start_sector = ATANFS_DATA_START;
    zero_bytes(&directory, sizeof(directory));
    if (!atan_block_write(device, 0u, 1u, &superblock)) return false;
    return atan_block_write(device, ATANFS_DIRECTORY_SECTOR, 1u, &directory);
}

bool atanfs_mount(struct atanfs *filesystem,
                  struct atan_block_device *device)
{
    struct atanfs_superblock superblock;
    struct atanfs_directory directory;
    if (filesystem == 0 || device == 0) return false;
    filesystem->device = 0;
    filesystem->mounted = false;
    if (device->sector_count < 4u ||
        !atan_block_read(device, 0u, 1u, &superblock)) return false;
    if (superblock.magic != ATANFS_MAGIC ||
        superblock.version != ATANFS_VERSION ||
        superblock.sector_size != ATAN_BLOCK_SECTOR_SIZE ||
        superblock.total_sectors != device->sector_count ||
        superblock.directory_sector != ATANFS_DIRECTORY_SECTOR ||
        superblock.data_start_sector != ATANFS_DATA_START) return false;

    filesystem->device = device;
    if (!read_directory(filesystem, &directory)) {
        filesystem->device = 0;
        return false;
    }
    for (size_t i = 0; i < ATANFS_MAX_FILES; ++i) {
        const struct atanfs_directory_entry *entry = &directory.entries[i];
        if (entry->flags == 0u) continue;
        if (entry->flags != ATANFS_ENTRY_USED || !valid_name(entry->name) ||
            entry->start_sector < ATANFS_DATA_START ||
            entry->start_sector > device->sector_count ||
            entry->sector_count > device->sector_count - entry->start_sector ||
            (uint64_t)entry->size_bytes >
                (uint64_t)entry->sector_count * ATAN_BLOCK_SECTOR_SIZE ||
            ((entry->size_bytes == 0u) != (entry->sector_count == 0u))) {
            filesystem->device = 0;
            return false;
        }
        for (size_t j = i + 1u; j < ATANFS_MAX_FILES; ++j) {
            const struct atanfs_directory_entry *other = &directory.entries[j];
            if (other->flags == 0u) continue;
            if (text_compare(entry->name, other->name) == 0) {
                filesystem->device = 0;
                return false;
            }
            if (entry->sector_count != 0u && other->sector_count != 0u) {
                uint32_t entry_end = entry->start_sector + entry->sector_count;
                uint32_t other_end = other->start_sector + other->sector_count;
                if (entry->start_sector < other_end &&
                    other->start_sector < entry_end) {
                    filesystem->device = 0;
                    return false;
                }
            }
        }
    }
    filesystem->mounted = true;
    return true;
}

bool atanfs_write_file(struct atanfs *filesystem, const char *name,
                       const void *data, size_t size)
{
    struct atanfs_directory directory;
    size_t free_index = ATANFS_MAX_FILES;
    uint32_t needed;
    uint32_t start = ATANFS_DATA_START;
    if (filesystem == 0 || !filesystem->mounted ||
        !valid_name(name) || (size != 0u && data == 0) ||
        size > UINT32_MAX ||
        size > (size_t)(filesystem->device->sector_count - ATANFS_DATA_START) *
                   ATAN_BLOCK_SECTOR_SIZE) return false;
    if (!read_directory(filesystem, &directory)) return false;
    for (size_t i = 0; i < ATANFS_MAX_FILES; ++i) {
        if (directory.entries[i].flags == 0u) {
            if (free_index == ATANFS_MAX_FILES) free_index = i;
        } else if (text_compare(directory.entries[i].name, name) == 0) {
            return false;
        }
    }
    if (free_index == ATANFS_MAX_FILES) return false;
    needed = (uint32_t)(size / ATAN_BLOCK_SECTOR_SIZE);
    if (size % ATAN_BLOCK_SECTOR_SIZE != 0u) ++needed;

    if (needed != 0u) {
        bool found = false;
        while (start < filesystem->device->sector_count &&
               needed <= filesystem->device->sector_count - start) {
            bool conflict = false;
            uint32_t next_start = start + 1u;
            for (size_t i = 0; i < ATANFS_MAX_FILES; ++i) {
                const struct atanfs_directory_entry *entry = &directory.entries[i];
                if (entry->flags == 0u || entry->sector_count == 0u) continue;
                uint32_t candidate_end = start + needed;
                uint32_t entry_end = entry->start_sector + entry->sector_count;
                if (start < entry_end && entry->start_sector < candidate_end) {
                    conflict = true;
                    if (entry_end > next_start) next_start = entry_end;
                }
            }
            if (!conflict) {
                found = true;
                break;
            }
            start = next_start;
        }
        if (!found) return false;
    }

    const uint8_t *source = (const uint8_t *)data;
    size_t remaining = size;
    uint8_t sector[ATAN_BLOCK_SECTOR_SIZE];
    for (uint32_t i = 0; i < needed; ++i) {
        size_t chunk = remaining < ATAN_BLOCK_SECTOR_SIZE
                           ? remaining : ATAN_BLOCK_SECTOR_SIZE;
        zero_bytes(sector, sizeof(sector));
        copy_bytes(sector, source, chunk);
        if (!atan_block_write(filesystem->device, start + i, 1u, sector))
            return false;
        source += chunk;
        remaining -= chunk;
    }
    struct atanfs_directory_entry *new_entry = &directory.entries[free_index];
    zero_bytes(new_entry, sizeof(*new_entry));
    copy_bytes(new_entry->name, name, text_length(name) + 1u);
    new_entry->start_sector = needed == 0u ? ATANFS_DATA_START : start;
    new_entry->sector_count = needed;
    new_entry->size_bytes = (uint32_t)size;
    new_entry->flags = ATANFS_ENTRY_USED;
    return atan_block_write(filesystem->device, ATANFS_DIRECTORY_SECTOR, 1u,
                            &directory);
}

bool atanfs_read_file(struct atanfs *filesystem, const char *name,
                      void *buffer, size_t capacity, size_t *size_out)
{
    struct atanfs_directory directory;
    if (filesystem == 0 || !filesystem->mounted || !valid_name(name) ||
        size_out == 0 || !read_directory(filesystem, &directory)) return false;
    for (size_t i = 0; i < ATANFS_MAX_FILES; ++i) {
        const struct atanfs_directory_entry *entry = &directory.entries[i];
        if (entry->flags == 0u || text_compare(entry->name, name) != 0)
            continue;
        if (entry->size_bytes > capacity ||
            (entry->size_bytes != 0u && buffer == 0)) return false;
        uint8_t sector[ATAN_BLOCK_SECTOR_SIZE];
        uint8_t *destination = (uint8_t *)buffer;
        size_t remaining = entry->size_bytes;
        for (uint32_t j = 0; j < entry->sector_count; ++j) {
            if (!atan_block_read(filesystem->device,
                                 entry->start_sector + j, 1u, sector))
                return false;
            size_t chunk = remaining < ATAN_BLOCK_SECTOR_SIZE
                               ? remaining : ATAN_BLOCK_SECTOR_SIZE;
            copy_bytes(destination, sector, chunk);
            destination += chunk;
            remaining -= chunk;
        }
        *size_out = entry->size_bytes;
        return true;
    }
    return false;
}

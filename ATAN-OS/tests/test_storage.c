#include <assert.h>
#include <stdint.h>
#include <stdio.h>
#include <string.h>
#include <atan/atanfs.h>
#include <atan/ram_block_device.h>
#define TEST_SECTORS 64u
int main(void)
{
    uint8_t disk[TEST_SECTORS * ATAN_BLOCK_SECTOR_SIZE];
    uint8_t input[900], output[900], sector[ATAN_BLOCK_SECTOR_SIZE];
    size_t output_size = 0u;
    struct atan_block_device device;
    struct atanfs filesystem, remounted;
    memset(disk, 0xa5, sizeof(disk));
    for (size_t i = 0; i < sizeof(input); ++i) input[i] = (uint8_t)(i * 37u);
    assert(atan_ram_block_device_init(&device, disk, sizeof(disk)));
    assert(atan_block_flush(&device));
    assert(device.sector_count == TEST_SECTORS);
    assert(!atan_ram_block_device_init(&device, disk, sizeof(disk) - 1u));
    assert(atan_ram_block_device_init(&device, disk, sizeof(disk)));
    assert(!atan_block_read(&device, TEST_SECTORS, 1u, sector));
    assert(!atan_block_read(&device, TEST_SECTORS - 1u, 2u, sector));
    assert(!atan_block_write(&device, 0u, 0u, sector));
    assert(atanfs_format(&device));
    assert(atanfs_mount(&filesystem, &device));
    assert(atanfs_write_file(&filesystem, "kernel.bin", input, sizeof(input)));
    assert(!atanfs_write_file(&filesystem, "kernel.bin", input, sizeof(input)));
    assert(!atanfs_write_file(&filesystem, "../escape", input, sizeof(input)));
    assert(!atanfs_write_file(&filesystem, "bad name", input, sizeof(input)));
    assert(atanfs_read_file(&filesystem, "kernel.bin", output, sizeof(output),
                            &output_size));
    assert(output_size == sizeof(input));
    assert(memcmp(input, output, sizeof(input)) == 0);
    assert(!atanfs_read_file(&filesystem, "kernel.bin", output, 8u,
                             &output_size));
    assert(atanfs_mount(&remounted, &device));
    memset(output, 0, sizeof(output));
    output_size = 0u;
    assert(atanfs_read_file(&remounted, "kernel.bin", output, sizeof(output),
                            &output_size));
    assert(output_size == sizeof(input));
    assert(memcmp(input, output, sizeof(input)) == 0);
    disk[0] ^= 0xffu;
    assert(!atanfs_mount(&filesystem, &device));
    puts("PASS: block bounds, RAM backend, ATANFS format/mount/read/write/remount.");
    return 0;
}

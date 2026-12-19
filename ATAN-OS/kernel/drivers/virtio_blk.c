#include <stdint.h>
#include <stddef.h>
#include <stdbool.h>
#include <atan/block_device.h>
#include <atan/virtio_blk.h>

#define VIRTIO_MMIO_BASE 0x0a000000u
#define VIRTIO_MMIO_STRIDE 0x200u
#define VIRTIO_MMIO_SLOTS 32u
#define VIRTIO_MAGIC 0x74726976u
#define VIRTIO_VERSION_2 2u
#define VIRTIO_DEVICE_BLOCK 2u
#define VIRTIO_F_VERSION_1 32u
#define VIRTIO_BLK_F_FLUSH 9u
#define VIRTQ_SIZE 8u
#define VIRTQ_DESC_F_NEXT 1u
#define VIRTQ_DESC_F_WRITE 2u
#define VIRTIO_STATUS_ACKNOWLEDGE 1u
#define VIRTIO_STATUS_DRIVER 2u
#define VIRTIO_STATUS_DRIVER_OK 4u
#define VIRTIO_STATUS_FEATURES_OK 8u
#define VIRTIO_STATUS_FAILED 128u
#define VIRTIO_BLK_T_IN 0u
#define VIRTIO_BLK_T_OUT 1u
#define VIRTIO_BLK_T_FLUSH 4u
#define VIRTIO_BLK_S_OK 0u
#define VIRTIO_TIMEOUT 100000000u

#define REG_MAGIC 0x000u
#define REG_VERSION 0x004u
#define REG_DEVICE_ID 0x008u
#define REG_DEVICE_FEATURES 0x010u
#define REG_DEVICE_FEATURES_SEL 0x014u
#define REG_DRIVER_FEATURES 0x020u
#define REG_DRIVER_FEATURES_SEL 0x024u
#define REG_QUEUE_SEL 0x030u
#define REG_QUEUE_NUM_MAX 0x034u
#define REG_QUEUE_NUM 0x038u
#define REG_QUEUE_READY 0x044u
#define REG_QUEUE_NOTIFY 0x050u
#define REG_INTERRUPT_STATUS 0x060u
#define REG_INTERRUPT_ACK 0x064u
#define REG_STATUS 0x070u
#define REG_QUEUE_DESC_LOW 0x080u
#define REG_QUEUE_DESC_HIGH 0x084u
#define REG_QUEUE_AVAIL_LOW 0x090u
#define REG_QUEUE_AVAIL_HIGH 0x094u
#define REG_QUEUE_USED_LOW 0x0a0u
#define REG_QUEUE_USED_HIGH 0x0a4u
#define REG_CONFIG_GENERATION 0x0fcu
#define REG_CONFIG 0x100u

struct virtq_desc {
    uint64_t address;
    uint32_t length;
    uint16_t flags;
    uint16_t next;
} __attribute__((packed));

struct virtq_avail {
    uint16_t flags;
    volatile uint16_t index;
    volatile uint16_t ring[VIRTQ_SIZE];
    uint16_t used_event;
} __attribute__((packed));

struct virtq_used_element {
    uint32_t id;
    uint32_t length;
} __attribute__((packed));

struct virtq_used {
    uint16_t flags;
    volatile uint16_t index;
    struct virtq_used_element ring[VIRTQ_SIZE];
    uint16_t avail_event;
} __attribute__((packed));

struct virtio_blk_header {
    uint32_t type;
    uint32_t reserved;
    uint64_t sector;
} __attribute__((packed));

static struct virtq_desc queue_desc[VIRTQ_SIZE] __attribute__((aligned(4096)));
static struct virtq_avail queue_avail __attribute__((aligned(4096)));
static struct virtq_used queue_used __attribute__((aligned(4096)));
static struct virtio_blk_header request_header __attribute__((aligned(16)));
static uint8_t request_data[ATAN_BLOCK_SECTOR_SIZE] __attribute__((aligned(4096)));
static volatile uint8_t request_status;
static volatile uint32_t *device_registers;
static uint32_t negotiated_features;
static uint32_t queue_last_used;
static bool initialized;
static uint32_t last_error;
static uint32_t probe_values[VIRTIO_MMIO_SLOTS][3];

static inline uint32_t mmio_read(uint32_t offset)
{
    return device_registers[offset / sizeof(uint32_t)];
}

static inline void mmio_write(uint32_t offset, uint32_t value)
{
    device_registers[offset / sizeof(uint32_t)] = value;
}

static inline void dma_write_barrier(void)
{
    __asm__ volatile("dmb oshst" ::: "memory");
}

static inline void dma_read_barrier(void)
{
    __asm__ volatile("dmb oshld" ::: "memory");
}

static void write_address(uint32_t low_register, const void *address)
{
    uint64_t value = (uint64_t)(uintptr_t)address;
    mmio_write(low_register, (uint32_t)value);
    mmio_write(low_register + 4u, (uint32_t)(value >> 32));
}

static bool submit_request(uint32_t type, uint64_t sector,
                           void *buffer, bool device_writes_data)
{
    uint16_t old_index;
    uint32_t spins = 0u;
    if (!initialized) return false;

    request_header.type = type;
    request_header.reserved = 0u;
    request_header.sector = sector;
    request_status = 0xffu;

    queue_desc[0].address = (uint64_t)(uintptr_t)&request_header;
    queue_desc[0].length = sizeof(request_header);
    queue_desc[0].flags = VIRTQ_DESC_F_NEXT;
    queue_desc[0].next = type == VIRTIO_BLK_T_FLUSH ? 2u : 1u;

    if (type != VIRTIO_BLK_T_FLUSH) {
        if (buffer == 0) return false;
        queue_desc[1].address = (uint64_t)(uintptr_t)buffer;
        queue_desc[1].length = ATAN_BLOCK_SECTOR_SIZE;
        queue_desc[1].flags = (uint16_t)(VIRTQ_DESC_F_NEXT |
            (device_writes_data ? VIRTQ_DESC_F_WRITE : 0u));
        queue_desc[1].next = 2u;
    }

    queue_desc[2].address = (uint64_t)(uintptr_t)&request_status;
    queue_desc[2].length = 1u;
    queue_desc[2].flags = VIRTQ_DESC_F_WRITE;
    queue_desc[2].next = 0u;

    old_index = queue_avail.index;
    queue_avail.ring[old_index % VIRTQ_SIZE] = 0u;
    dma_write_barrier();
    queue_avail.index = (uint16_t)(old_index + 1u);
    dma_write_barrier();
    mmio_write(REG_QUEUE_NOTIFY, 0u);

    while (queue_used.index == queue_last_used && spins < VIRTIO_TIMEOUT)
        ++spins;
    if (queue_used.index == queue_last_used) { last_error = 20u; return false; }
    dma_read_barrier();

    struct virtq_used_element completed =
        queue_used.ring[queue_last_used % VIRTQ_SIZE];
    ++queue_last_used;
    if (completed.id != 0u) { last_error = 22u; return false; }
    if (request_status != VIRTIO_BLK_S_OK) { last_error = 21u; return false; }
    return true;
}

static bool virtio_read(void *context, uint32_t first_sector,
                        uint32_t sector_count, void *buffer)
{
    (void)context;
    if (!initialized || buffer == 0) return false;
    uint8_t *out = (uint8_t *)buffer;
    for (uint32_t i = 0; i < sector_count; ++i) {
        if (!submit_request(VIRTIO_BLK_T_IN, (uint64_t)first_sector + i,
                            request_data, true)) return false;
        for (size_t j = 0; j < ATAN_BLOCK_SECTOR_SIZE; ++j)
            out[(size_t)i * ATAN_BLOCK_SECTOR_SIZE + j] = request_data[j];
    }
    return true;
}

static bool virtio_write(void *context, uint32_t first_sector,
                         uint32_t sector_count, const void *buffer)
{
    (void)context;
    if (!initialized || buffer == 0) return false;
    const uint8_t *in = (const uint8_t *)buffer;
    for (uint32_t i = 0; i < sector_count; ++i) {
        for (size_t j = 0; j < ATAN_BLOCK_SECTOR_SIZE; ++j)
            request_data[j] = in[(size_t)i * ATAN_BLOCK_SECTOR_SIZE + j];
        if (!submit_request(VIRTIO_BLK_T_OUT, (uint64_t)first_sector + i,
                            request_data, false)) return false;
    }
    return true;
}

static bool virtio_flush(void *context)
{
    (void)context;
    if (!initialized || (negotiated_features & (1u << VIRTIO_BLK_F_FLUSH)) == 0u)
        return false;
    return submit_request(VIRTIO_BLK_T_FLUSH, 0u, 0, false);
}

uint32_t atan_virtio_blk_last_error(void) { return last_error; }
uint32_t atan_virtio_blk_probe(uint32_t slot, uint32_t index)
{
    if (slot >= VIRTIO_MMIO_SLOTS || index >= 3u) return 0u;
    return probe_values[slot][index];
}

bool atan_virtio_blk_init(struct atan_block_device *device)
{
    last_error = 0u;
    if (device == 0 || initialized) { last_error = 10u; return false; }
    volatile uint32_t *candidate = 0;
    for (uint32_t slot = 0; slot < VIRTIO_MMIO_SLOTS; ++slot) {
        volatile uint32_t *regs = (volatile uint32_t *)(uintptr_t)
            (VIRTIO_MMIO_BASE + slot * VIRTIO_MMIO_STRIDE);
        probe_values[slot][0] = regs[REG_MAGIC / 4u];
        probe_values[slot][1] = regs[REG_VERSION / 4u];
        probe_values[slot][2] = regs[REG_DEVICE_ID / 4u];
        if (probe_values[slot][0] == VIRTIO_MAGIC &&
            probe_values[slot][1] == VIRTIO_VERSION_2 &&
            probe_values[slot][2] == VIRTIO_DEVICE_BLOCK) {
            candidate = regs;
            break;
        }
    }
    if (candidate == 0) { last_error = 1u; return false; }
    device_registers = candidate;

    mmio_write(REG_STATUS, 0u);
    uint32_t spins = 0u;
    while (mmio_read(REG_STATUS) != 0u && spins++ < 100000u) { }
    if (mmio_read(REG_STATUS) != 0u) return false;

    mmio_write(REG_STATUS, VIRTIO_STATUS_ACKNOWLEDGE);
    mmio_write(REG_STATUS, VIRTIO_STATUS_ACKNOWLEDGE | VIRTIO_STATUS_DRIVER);

    mmio_write(REG_DEVICE_FEATURES_SEL, 1u);
    uint32_t features_high = mmio_read(REG_DEVICE_FEATURES);
    if ((features_high & 1u) == 0u) { last_error = 2u; goto fail; }
    mmio_write(REG_DEVICE_FEATURES_SEL, 0u);
    uint32_t features_low = mmio_read(REG_DEVICE_FEATURES);
    if ((features_low & (1u << VIRTIO_BLK_F_FLUSH)) == 0u) { last_error = 3u; goto fail; }

    negotiated_features = (1u << VIRTIO_BLK_F_FLUSH);
    mmio_write(REG_DRIVER_FEATURES_SEL, 0u);
    mmio_write(REG_DRIVER_FEATURES, negotiated_features);
    mmio_write(REG_DRIVER_FEATURES_SEL, 1u);
    mmio_write(REG_DRIVER_FEATURES, 1u);
    mmio_write(REG_STATUS, VIRTIO_STATUS_ACKNOWLEDGE |
        VIRTIO_STATUS_DRIVER | VIRTIO_STATUS_FEATURES_OK);
    if ((mmio_read(REG_STATUS) & VIRTIO_STATUS_FEATURES_OK) == 0u) { last_error = 4u; goto fail; }

    mmio_write(REG_QUEUE_SEL, 0u);
    if (mmio_read(REG_QUEUE_NUM_MAX) < VIRTQ_SIZE) { last_error = 5u; goto fail; }
    mmio_write(REG_QUEUE_NUM, VIRTQ_SIZE);
    for (size_t i = 0; i < VIRTQ_SIZE; ++i) {
        queue_desc[i].address = 0u;
        queue_desc[i].length = 0u;
        queue_desc[i].flags = 0u;
        queue_desc[i].next = 0u;
    }
    queue_avail.flags = 1u; /* suppress queue interrupts; requests are polled */
    queue_avail.index = 0u;
    queue_used.flags = 0u;
    queue_used.index = 0u;
    queue_last_used = 0u;
    write_address(REG_QUEUE_DESC_LOW, queue_desc);
    write_address(REG_QUEUE_AVAIL_LOW, &queue_avail);
    write_address(REG_QUEUE_USED_LOW, &queue_used);
    mmio_write(REG_QUEUE_READY, 1u);

    uint32_t capacity_low, capacity_high, generation_before, generation_after;
    do {
        generation_before = mmio_read(REG_CONFIG_GENERATION);
        capacity_low = mmio_read(REG_CONFIG);
        capacity_high = mmio_read(REG_CONFIG + 4u);
        generation_after = mmio_read(REG_CONFIG_GENERATION);
    } while (generation_before != generation_after);
    uint64_t capacity = ((uint64_t)capacity_high << 32) | capacity_low;
    if (capacity < 4u || capacity > UINT32_MAX) { last_error = 6u; goto fail; }

    mmio_write(REG_STATUS, VIRTIO_STATUS_ACKNOWLEDGE |
        VIRTIO_STATUS_DRIVER | VIRTIO_STATUS_FEATURES_OK |
        VIRTIO_STATUS_DRIVER_OK);
    if ((mmio_read(REG_STATUS) & VIRTIO_STATUS_DRIVER_OK) == 0u) { last_error = 7u; goto fail; }

    device->context = 0;
    device->sector_count = (uint32_t)capacity;
    device->read = virtio_read;
    device->write = virtio_write;
    device->flush = virtio_flush;
    initialized = true;
    return true;

fail:
    if (last_error == 0u) last_error = 99u;
    mmio_write(REG_STATUS, mmio_read(REG_STATUS) | VIRTIO_STATUS_FAILED);
    device_registers = 0;
    negotiated_features = 0u;
    return false;
}

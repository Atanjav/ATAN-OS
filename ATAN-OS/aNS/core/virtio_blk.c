#include <ans/virtio_blk.h>

#include <string.h>

#define VIRTIO_MMIO_MAGIC       0x74726976u
#define VIRTIO_MMIO_VERSION     2u
#define VIRTIO_MMIO_DEVICE_BLK  2u
#define VIRTIO_VENDOR_QEMU      0x554d4551u
#define VIRTIO_FEATURE_VERSION1 32u
#define VIRTIO_BLK_F_FLUSH      9u
#define VIRTIO_QUEUE_MAX        8u
#define VIRTIO_DESC_NEXT        1u
#define VIRTIO_DESC_WRITE       2u
#define VIRTIO_BLK_T_IN         0u
#define VIRTIO_BLK_T_OUT        1u
#define VIRTIO_BLK_T_FLUSH      4u
#define VIRTIO_BLK_S_OK         0u
#define VIRTIO_BLK_S_IOERR      1u
#define VIRTIO_STATUS_ACK       1u
#define VIRTIO_STATUS_DRIVER    2u
#define VIRTIO_STATUS_FEATURES  8u
#define VIRTIO_STATUS_FAILED   128u

#define REG_MAGIC               0x000u
#define REG_VERSION             0x004u
#define REG_DEVICE_ID           0x008u
#define REG_VENDOR_ID           0x00cu
#define REG_DEVICE_FEATURES     0x010u
#define REG_DEVICE_FEATURES_SEL 0x014u
#define REG_DRIVER_FEATURES     0x020u
#define REG_DRIVER_FEATURES_SEL 0x024u
#define REG_QUEUE_SEL           0x030u
#define REG_QUEUE_NUM_MAX       0x034u
#define REG_QUEUE_NUM           0x038u
#define REG_QUEUE_READY         0x044u
#define REG_QUEUE_NOTIFY        0x050u
#define REG_INTERRUPT_STATUS    0x060u
#define REG_INTERRUPT_ACK       0x064u
#define REG_STATUS              0x070u
#define REG_QUEUE_DESC_LOW      0x080u
#define REG_QUEUE_DESC_HIGH     0x084u
#define REG_QUEUE_AVAIL_LOW     0x090u
#define REG_QUEUE_AVAIL_HIGH    0x094u
#define REG_QUEUE_USED_LOW      0x0a0u
#define REG_QUEUE_USED_HIGH     0x0a4u
#define REG_CONFIG_GENERATION   0x0fcu
#define REG_CONFIG              0x100u
#define MMIO_SIZE               0x200u
#define MMIO_STRIDE             0x200u
#define MMIO_SLOTS              32u
#define MMIO_APERTURE_SIZE      (MMIO_STRIDE * MMIO_SLOTS)

struct virtq_descriptor {
    uint64_t address;
    uint32_t length;
    uint16_t flags;
    uint16_t next;
};

struct virtio_request_header {
    uint32_t type;
    uint32_t reserved;
    uint64_t sector;
};

static uint16_t load_u16(const uint8_t *bytes)
{
    return (uint16_t)((uint16_t)bytes[0] | ((uint16_t)bytes[1] << 8));
}

static uint32_t load_u32(const uint8_t *bytes)
{
    return (uint32_t)bytes[0] | ((uint32_t)bytes[1] << 8)
            | ((uint32_t)bytes[2] << 16) | ((uint32_t)bytes[3] << 24);
}

static uint64_t load_u64(const uint8_t *bytes)
{
    return (uint64_t)load_u32(bytes) | ((uint64_t)load_u32(bytes + 4u) << 32);
}

static void store_u16(uint8_t *bytes, uint16_t value)
{
    bytes[0] = (uint8_t)value;
    bytes[1] = (uint8_t)(value >> 8);
}

static void store_u32(uint8_t *bytes, uint32_t value)
{
    bytes[0] = (uint8_t)value;
    bytes[1] = (uint8_t)(value >> 8);
    bytes[2] = (uint8_t)(value >> 16);
    bytes[3] = (uint8_t)(value >> 24);
}

static enum ans_status guest_read_u16(const struct ans_machine *machine,
                                      uint64_t address, uint16_t *value)
{
    uint8_t bytes[2];
    enum ans_status status = ans_guest_memory_read(machine, address, bytes, sizeof(bytes));
    if (status == ANS_OK) *value = load_u16(bytes);
    return status;
}

static enum ans_status guest_write_u16(struct ans_machine *machine,
                                       uint64_t address, uint16_t value)
{
    uint8_t bytes[2];
    store_u16(bytes, value);
    return ans_guest_memory_write(machine, address, bytes, sizeof(bytes));
}

static enum ans_status load_descriptor(const struct ans_machine *machine,
                                       const struct ans_virtio_blk *device,
                                       uint16_t index,
                                       struct virtq_descriptor *descriptor)
{
    uint8_t bytes[16];
    uint64_t address;
    enum ans_status status;
    if (index >= device->queue_size
            || device->queue_desc > UINT64_MAX - ((uint64_t)index * 16u))
        return ANS_ERR_RANGE;
    address = device->queue_desc + (uint64_t)index * 16u;
    status = ans_guest_memory_read(machine, address, bytes, sizeof(bytes));
    if (status != ANS_OK) return status;
    descriptor->address = load_u64(bytes);
    descriptor->length = load_u32(bytes + 8u);
    descriptor->flags = load_u16(bytes + 12u);
    descriptor->next = load_u16(bytes + 14u);
    return ANS_OK;
}

static enum ans_status publish_used(struct ans_machine *machine,
                                    struct ans_virtio_blk *device,
                                    uint16_t head, uint32_t length)
{
    uint8_t element[8];
    uint64_t element_address, index_address;
    if (device->queue_size == 0u || device->queue_used > UINT64_MAX - 4u
            || device->queue_used > UINT64_MAX - 4u
                - ((uint64_t)(device->last_used_index % device->queue_size) * 8u))
        return ANS_ERR_RANGE;
    element_address = device->queue_used + 4u
            + ((uint64_t)(device->last_used_index % device->queue_size) * 8u);
    store_u32(element, head);
    store_u32(element + 4u, length);
    if (ans_guest_memory_write(machine, element_address, element, sizeof(element)) != ANS_OK)
        return ANS_ERR_RANGE;

    index_address = device->queue_used + 2u;
    ++device->last_used_index; /* queue indices are 16-bit and wrap naturally */
    if (guest_write_u16(machine, index_address, device->last_used_index) != ANS_OK)
        return ANS_ERR_RANGE;
    ++device->last_available_index;
    device->interrupt_status |= 1u;
    return ANS_OK;
}

static enum ans_status process_request(struct ans_machine *machine,
                                       struct ans_virtio_blk *device,
                                       uint16_t head)
{
    struct virtq_descriptor header_desc, data_desc, status_desc;
    struct virtio_request_header header;
    uint8_t header_bytes[16], data[512], status_byte = VIRTIO_BLK_S_IOERR;
    uint32_t used_length = 1u;
    enum ans_status io_status = ANS_ERR_UNSUPPORTED;
    uint16_t status_index;
    bool has_data = false;
    enum ans_status result;

    result = load_descriptor(machine, device, head, &header_desc);
    if (result != ANS_OK || (header_desc.flags & VIRTIO_DESC_NEXT) == 0u
            || header_desc.length < sizeof(header_bytes))
        return ANS_ERR_FORMAT;
    result = ans_guest_memory_read(machine, header_desc.address,
                                   header_bytes, sizeof(header_bytes));
    if (result != ANS_OK) return result;
    header.type = load_u32(header_bytes);
    header.reserved = load_u32(header_bytes + 4u);
    header.sector = load_u64(header_bytes + 8u);

    result = load_descriptor(machine, device, header_desc.next, &data_desc);
    if (result != ANS_OK) return result;
    status_index = (header.type == VIRTIO_BLK_T_FLUSH)
            ? data_desc.next : data_desc.next;
    if (header.type == VIRTIO_BLK_T_FLUSH) {
        status_desc = data_desc;
        if ((data_desc.flags & VIRTIO_DESC_WRITE) == 0u
                || data_desc.length < 1u)
            return ANS_ERR_FORMAT;
    } else {
        has_data = true;
        if ((data_desc.flags & VIRTIO_DESC_NEXT) == 0u
                || data_desc.length != sizeof(data))
            return ANS_ERR_FORMAT;
        result = load_descriptor(machine, device, data_desc.next, &status_desc);
        if (result != ANS_OK) return result;
        if ((status_desc.flags & VIRTIO_DESC_WRITE) == 0u
                || status_desc.length < 1u)
            return ANS_ERR_FORMAT;
    }
    (void)status_index;

    if (header.sector >= device->backend.sector_count
            || (has_data && device->backend.sector_count - header.sector < 1u))
        io_status = ANS_ERR_RANGE;
    else if (header.type == VIRTIO_BLK_T_IN) {
        if ((data_desc.flags & VIRTIO_DESC_WRITE) == 0u) {
            io_status = ANS_ERR_FORMAT;
        } else {
            io_status = device->backend.read(device->backend.context,
                    header.sector, 1u, data);
            if (io_status == ANS_OK)
                io_status = ans_guest_memory_write(machine, data_desc.address,
                                                   data, sizeof(data));
            if (io_status == ANS_OK) used_length += sizeof(data);
        }
    } else if (header.type == VIRTIO_BLK_T_OUT) {
        if ((data_desc.flags & VIRTIO_DESC_WRITE) != 0u) {
            io_status = ANS_ERR_FORMAT;
        } else {
            io_status = ans_guest_memory_read(machine, data_desc.address,
                                              data, sizeof(data));
            if (io_status == ANS_OK)
                io_status = device->backend.write(device->backend.context,
                        header.sector, 1u, data);
            /* For OUT, the device does not write the read-only data descriptor. */
        }
    } else if (header.type == VIRTIO_BLK_T_FLUSH && device->backend.flush != NULL) {
        io_status = device->backend.flush(device->backend.context);
    }

    status_byte = io_status == ANS_OK ? VIRTIO_BLK_S_OK : VIRTIO_BLK_S_IOERR;
    result = ans_guest_memory_write(machine, status_desc.address,
                                    &status_byte, sizeof(status_byte));
    if (result != ANS_OK) return result;
    return publish_used(machine, device, head, used_length);
}

static enum ans_status service_queue(struct ans_machine *machine,
                                     struct ans_virtio_blk *device)
{
    uint16_t available_index;
    enum ans_status status;
    if (device->queue_ready == 0u || device->queue_size == 0u)
        return ANS_ERR_STATE;
    status = guest_read_u16(machine, device->queue_avail + 2u, &available_index);
    if (status != ANS_OK) return status;
    if ((uint16_t)(available_index - device->last_available_index) > device->queue_size)
        return ANS_ERR_RANGE;

    while (device->last_available_index != available_index) {
        uint16_t head;
        uint64_t ring_address = device->queue_avail + 4u
                + ((uint64_t)(device->last_available_index % device->queue_size) * 2u);
        status = guest_read_u16(machine, ring_address, &head);
        if (status != ANS_OK) return status;
        if (head >= device->queue_size) return ANS_ERR_RANGE;
        status = process_request(machine, device, head);
        if (status != ANS_OK) return status;
    }
    return ANS_OK;
}

static uint32_t selected_device_features(const struct ans_virtio_blk *device)
{
    if (device->device_features_select == 0u) return 1u << VIRTIO_BLK_F_FLUSH;
    if (device->device_features_select == 1u) return 1u;
    return 0u;
}

static uint32_t read_register(const struct ans_virtio_blk *device, uint32_t offset)
{
    switch (offset) {
    case REG_MAGIC: return VIRTIO_MMIO_MAGIC;
    case REG_VERSION: return VIRTIO_MMIO_VERSION;
    case REG_DEVICE_ID: return VIRTIO_MMIO_DEVICE_BLK;
    case REG_VENDOR_ID: return VIRTIO_VENDOR_QEMU;
    case REG_DEVICE_FEATURES: return selected_device_features(device);
    case REG_DEVICE_FEATURES_SEL: return device->device_features_select;
    case REG_DRIVER_FEATURES: return device->driver_features_select < 2u
            ? device->driver_features[device->driver_features_select] : 0u;
    case REG_DRIVER_FEATURES_SEL: return device->driver_features_select;
    case REG_QUEUE_SEL: return device->queue_select;
    case REG_QUEUE_NUM_MAX: return device->queue_select == 0u ? VIRTIO_QUEUE_MAX : 0u;
    case REG_QUEUE_NUM: return device->queue_size;
    case REG_QUEUE_READY: return device->queue_ready;
    case REG_INTERRUPT_STATUS: return device->interrupt_status;
    case REG_STATUS: return device->status;
    case REG_CONFIG_GENERATION: return 0u;
    case REG_CONFIG: return (uint32_t)device->capacity;
    case REG_CONFIG + 4u: return (uint32_t)(device->capacity >> 32);
    default: return 0u;
    }
}

static enum ans_status write_register(struct ans_machine *machine,
                                      struct ans_virtio_blk *device,
                                      uint32_t offset, uint32_t value)
{
    switch (offset) {
    case REG_DEVICE_FEATURES_SEL:
        device->device_features_select = value;
        return ANS_OK;
    case REG_DRIVER_FEATURES_SEL:
        device->driver_features_select = value;
        return ANS_OK;
    case REG_DRIVER_FEATURES:
        if (device->driver_features_select >= 2u) return ANS_ERR_UNSUPPORTED;
        device->driver_features[device->driver_features_select] = value;
        return ANS_OK;
    case REG_QUEUE_SEL:
        device->queue_select = value;
        return ANS_OK;
    case REG_QUEUE_NUM:
        if (device->queue_select != 0u || value != VIRTIO_QUEUE_MAX)
            return ANS_ERR_UNSUPPORTED;
        device->queue_size = value;
        return ANS_OK;
    case REG_QUEUE_READY:
        if (device->queue_select != 0u || value > 1u) return ANS_ERR_ARGUMENT;
        if (value == 1u && (device->queue_size != VIRTIO_QUEUE_MAX
                || device->queue_desc == 0u || device->queue_avail == 0u
                || device->queue_used == 0u))
            return ANS_ERR_STATE;
        device->queue_ready = value;
        return ANS_OK;
    case REG_QUEUE_DESC_LOW:
        device->queue_desc = (device->queue_desc & UINT64_C(0xffffffff00000000)) | value;
        return ANS_OK;
    case REG_QUEUE_DESC_HIGH:
        device->queue_desc = (device->queue_desc & UINT64_C(0xffffffff))
                | ((uint64_t)value << 32);
        return ANS_OK;
    case REG_QUEUE_AVAIL_LOW:
        device->queue_avail = (device->queue_avail & UINT64_C(0xffffffff00000000)) | value;
        return ANS_OK;
    case REG_QUEUE_AVAIL_HIGH:
        device->queue_avail = (device->queue_avail & UINT64_C(0xffffffff))
                | ((uint64_t)value << 32);
        return ANS_OK;
    case REG_QUEUE_USED_LOW:
        device->queue_used = (device->queue_used & UINT64_C(0xffffffff00000000)) | value;
        return ANS_OK;
    case REG_QUEUE_USED_HIGH:
        device->queue_used = (device->queue_used & UINT64_C(0xffffffff))
                | ((uint64_t)value << 32);
        return ANS_OK;
    case REG_QUEUE_NOTIFY:
        if (value != 0u) return ANS_ERR_UNSUPPORTED;
        return service_queue(machine, device);
    case REG_INTERRUPT_ACK:
        device->interrupt_status &= ~value;
        return ANS_OK;
    case REG_STATUS:
        if (value == 0u) {
            device->device_features_select = 0u;
            device->driver_features_select = 0u;
            device->driver_features[0] = 0u;
            device->driver_features[1] = 0u;
            device->queue_select = 0u;
            device->queue_size = 0u;
            device->queue_ready = 0u;
            device->queue_desc = 0u;
            device->queue_avail = 0u;
            device->queue_used = 0u;
            device->last_available_index = 0u;
            device->last_used_index = 0u;
            device->interrupt_status = 0u;
            device->status = 0u;
            return ANS_OK;
        }
        if ((value & VIRTIO_STATUS_FEATURES) != 0u) {
            uint32_t unsupported_low = device->driver_features[0]
                    & ~(1u << VIRTIO_BLK_F_FLUSH);
            uint32_t unsupported_high = device->driver_features[1] & ~1u;
            if (unsupported_low != 0u || unsupported_high != 0u
                    || (device->driver_features[0] & (1u << VIRTIO_BLK_F_FLUSH)) == 0u
                    || (device->driver_features[1] & 1u) == 0u)
                value &= ~VIRTIO_STATUS_FEATURES;
        }
        device->status = value;
        return ANS_OK;
    default:
        return ANS_OK;
    }
}

static enum ans_status virtio_read_register(void *context, uint64_t offset,
                                            size_t width, uint64_t *value)
{
    const struct ans_virtio_blk *device = (const struct ans_virtio_blk *)context;
    uint64_t slot = offset / MMIO_STRIDE;
    uint32_t register_offset = (uint32_t)(offset % MMIO_STRIDE);
    if (device == NULL || value == NULL || width != 4u
            || (offset & 3u) != 0u || slot >= MMIO_SLOTS)
        return ANS_ERR_ARGUMENT;
    /* The kernel probes all 32 legacy slots. Unpopulated slots read as zero. */
    *value = slot == 0u ? read_register(device, register_offset) : 0u;
    return ANS_OK;
}

static enum ans_status virtio_write_register(void *context, uint64_t offset,
                                             size_t width, uint64_t value)
{
    struct ans_virtio_blk *device = (struct ans_virtio_blk *)context;
    uint64_t slot = offset / MMIO_STRIDE;
    uint32_t register_offset = (uint32_t)(offset % MMIO_STRIDE);
    if (device == NULL || width != 4u || (offset & 3u) != 0u
            || slot >= MMIO_SLOTS)
        return ANS_ERR_ARGUMENT;
    if (slot != 0u) return ANS_OK;
    return write_register(device->machine, device, register_offset, (uint32_t)value);
}

enum ans_status ans_virtio_blk_attach(struct ans_machine *machine,
                                      struct ans_virtio_blk *device,
                                      uint64_t base,
                                      const struct ans_block_backend *backend)
{
    enum ans_status status;
    if (machine == NULL || device == NULL || backend == NULL
            || backend->sector_count < 4u || backend->sector_count > UINT32_MAX
            || backend->read == NULL || backend->write == NULL
            || backend->flush == NULL)
        return ANS_ERR_ARGUMENT;
    if (!machine->initialized || machine->running) return ANS_ERR_STATE;
    *device = (struct ans_virtio_blk){0};
    device->machine = machine;
    device->backend = *backend;
    device->capacity = backend->sector_count;
    device->attached = true;
    status = ans_machine_map_mmio(machine, base, MMIO_APERTURE_SIZE,
                                  virtio_read_register,
                                  virtio_write_register, device);
    if (status != ANS_OK) device->attached = false;
    return status;
}


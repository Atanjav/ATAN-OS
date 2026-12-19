#include <ans/elf_loader.h>

#include <string.h>

#define ELF_HEADER_SIZE 64u
#define ELF_PROGRAM_HEADER_SIZE 56u
#define ELF_MAX_LOAD_SEGMENTS 32u
#define ELF_ET_EXEC 2u
#define ELF_EM_AARCH64 183u
#define ELF_PT_LOAD 1u
#define ELF_PF_X 1u

struct ans_elf_segment {
    uint64_t address;
    uint64_t file_offset;
    uint64_t file_size;
    uint64_t memory_size;
    uint32_t flags;
};

static uint16_t read_le16(const uint8_t *p)
{
    return (uint16_t)((uint16_t)p[0] | ((uint16_t)p[1] << 8));
}

static uint32_t read_le32(const uint8_t *p)
{
    return (uint32_t)p[0]
            | ((uint32_t)p[1] << 8)
            | ((uint32_t)p[2] << 16)
            | ((uint32_t)p[3] << 24);
}

static uint64_t read_le64(const uint8_t *p)
{
    return (uint64_t)read_le32(p) | ((uint64_t)read_le32(p + 4) << 32);
}

static bool power_of_two_u64(uint64_t value)
{
    return value != 0u && (value & (value - 1u)) == 0u;
}

enum ans_status ans_machine_load_elf(struct ans_machine *machine,
                                     const void *image, size_t image_size,
                                     uint64_t *entry_out)
{
    const uint8_t *bytes = (const uint8_t *)image;
    struct ans_elf_segment segments[ELF_MAX_LOAD_SEGMENTS];
    size_t segment_count = 0u;
    uint64_t entry, program_offset;
    uint16_t program_count;
    bool entry_is_executable = false;

    if (machine == NULL || image == NULL) return ANS_ERR_ARGUMENT;
    if (!machine->initialized || machine->running || machine->ram == NULL)
        return ANS_ERR_STATE;
    if (image_size < ELF_HEADER_SIZE) return ANS_ERR_FORMAT;
    if (bytes[0] != 0x7fu || bytes[1] != 'E'
            || bytes[2] != 'L' || bytes[3] != 'F'
            || bytes[4] != 2u || bytes[5] != 1u || bytes[6] != 1u)
        return ANS_ERR_FORMAT;
    if (read_le16(bytes + 16u) != ELF_ET_EXEC
            || read_le16(bytes + 18u) != ELF_EM_AARCH64
            || read_le32(bytes + 20u) != 1u
            || read_le16(bytes + 52u) != ELF_HEADER_SIZE
            || read_le16(bytes + 54u) != ELF_PROGRAM_HEADER_SIZE)
        return ANS_ERR_FORMAT;

    entry = read_le64(bytes + 24u);
    program_offset = read_le64(bytes + 32u);
    program_count = read_le16(bytes + 56u);
    if (program_count == 0u || program_count > 64u
            || program_offset > (uint64_t)image_size
            || (uint64_t)program_count * ELF_PROGRAM_HEADER_SIZE
                > (uint64_t)image_size - program_offset)
        return ANS_ERR_FORMAT;
    if ((entry & 3u) != 0u) return ANS_ERR_ALIGNMENT;

    for (uint16_t index = 0u; index < program_count; ++index) {
        const uint8_t *ph = bytes + (size_t)program_offset
                + (size_t)index * ELF_PROGRAM_HEADER_SIZE;
        uint32_t type = read_le32(ph);
        uint32_t flags = read_le32(ph + 4u);
        uint64_t file_offset, virtual_address, physical_address;
        uint64_t file_size, memory_size, alignment, address, ram_offset, end;

        if (type != ELF_PT_LOAD) continue;
        if (segment_count >= ELF_MAX_LOAD_SEGMENTS) return ANS_ERR_FORMAT;
        file_offset = read_le64(ph + 8u);
        virtual_address = read_le64(ph + 16u);
        physical_address = read_le64(ph + 24u);
        file_size = read_le64(ph + 32u);
        memory_size = read_le64(ph + 40u);
        alignment = read_le64(ph + 48u);
        address = physical_address != 0u ? physical_address : virtual_address;

        if (file_size > memory_size || file_offset > (uint64_t)image_size
                || file_size > (uint64_t)image_size - file_offset)
            return ANS_ERR_FORMAT;
        if (memory_size == 0u) continue;
        if (address < machine->guest_base) return ANS_ERR_RANGE;
        ram_offset = address - machine->guest_base;
        if (ram_offset > (uint64_t)machine->ram_size
                || memory_size > (uint64_t)machine->ram_size - ram_offset)
            return ANS_ERR_RANGE;
        if (address > UINT64_MAX - memory_size) return ANS_ERR_RANGE;
        end = address + memory_size;
        if (alignment > 1u && (!power_of_two_u64(alignment)
                || (address & (alignment - 1u)) != (file_offset & (alignment - 1u))))
            return ANS_ERR_FORMAT;

        for (size_t prior = 0u; prior < segment_count; ++prior) {
            uint64_t prior_end = segments[prior].address + segments[prior].memory_size;
            if (address < prior_end && segments[prior].address < end)
                return ANS_ERR_FORMAT;
        }

        if ((flags & ELF_PF_X) != 0u && entry >= address
                && entry - address < file_size)
            entry_is_executable = true;

        segments[segment_count].address = address;
        segments[segment_count].file_offset = file_offset;
        segments[segment_count].file_size = file_size;
        segments[segment_count].memory_size = memory_size;
        segments[segment_count].flags = flags;
        ++segment_count;
    }

    if (segment_count == 0u || !entry_is_executable) return ANS_ERR_FORMAT;

    /* All program headers have been validated; only now mutate guest RAM. */
    for (size_t index = 0u; index < segment_count; ++index) {
        const struct ans_elf_segment *segment = &segments[index];
        size_t offset = (size_t)(segment->address - machine->guest_base);
        size_t file_size = (size_t)segment->file_size;
        size_t memory_size = (size_t)segment->memory_size;
        if (file_size != 0u)
            memcpy(machine->ram + offset, bytes + (size_t)segment->file_offset, file_size);
        if (memory_size > file_size)
            memset(machine->ram + offset + file_size, 0, memory_size - file_size);
    }

    if (ans_machine_set_entry(machine, entry) != ANS_OK) return ANS_ERR_FORMAT;
    if (entry_out != NULL) *entry_out = entry;
    return ANS_OK;
}

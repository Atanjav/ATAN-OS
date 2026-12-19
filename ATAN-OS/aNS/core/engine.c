#include <ans/engine.h>

#include <limits.h>
#include <stdlib.h>
#include <string.h>

#define ANS_FLAG_N 0x8u
#define ANS_FLAG_Z 0x4u
#define ANS_FLAG_C 0x2u
#define ANS_FLAG_V 0x1u

static int64_t sign_extend(uint64_t value, unsigned bits)
{
    uint64_t sign = UINT64_C(1) << (bits - 1u);
    uint64_t mask = (UINT64_C(1) << bits) - 1u;
    value &= mask;
    return (int64_t)((value ^ sign) - sign);
}

static uint64_t width_mask(bool is_64)
{
    return is_64 ? UINT64_MAX : UINT32_MAX;
}

static uint64_t read_x(const struct ans_machine *machine, unsigned reg)
{
    return reg == 31u ? 0u : machine->cpu.x[reg];
}

static uint64_t read_sp_or_x(const struct ans_machine *machine, unsigned reg)
{
    return reg == 31u ? machine->cpu.sp : machine->cpu.x[reg];
}

static void write_x(struct ans_machine *machine, unsigned reg, uint64_t value,
                    bool is_64)
{
    if (reg != 31u) machine->cpu.x[reg] = value & width_mask(is_64);
}

static void write_sp_or_x(struct ans_machine *machine, unsigned reg,
                          uint64_t value, bool is_64)
{
    if (reg == 31u) machine->cpu.sp = value & width_mask(is_64);
    else machine->cpu.x[reg] = value & width_mask(is_64);
}

static bool condition_passed(uint8_t condition, uint8_t nzcv)
{
    bool n = (nzcv & ANS_FLAG_N) != 0u;
    bool z = (nzcv & ANS_FLAG_Z) != 0u;
    bool c = (nzcv & ANS_FLAG_C) != 0u;
    bool v = (nzcv & ANS_FLAG_V) != 0u;

    switch (condition & 0x0fu) {
    case 0x0u: return z;                 /* EQ */
    case 0x1u: return !z;                /* NE */
    case 0x2u: return c;                 /* CS/HS */
    case 0x3u: return !c;                /* CC/LO */
    case 0x4u: return n;                 /* MI */
    case 0x5u: return !n;                /* PL */
    case 0x6u: return v;                 /* VS */
    case 0x7u: return !v;                /* VC */
    case 0x8u: return c && !z;           /* HI */
    case 0x9u: return !c || z;           /* LS */
    case 0xau: return n == v;            /* GE */
    case 0xbu: return n != v;            /* LT */
    case 0xcu: return !z && (n == v);    /* GT */
    case 0xdu: return z || (n != v);     /* LE */
    case 0xeu: return true;              /* AL */
    default: return false;
    }
}

static void set_nz(struct ans_machine *machine, uint64_t result, bool is_64)
{
    uint64_t value = result & width_mask(is_64);
    machine->cpu.nzcv = 0u;
    if ((value & (is_64 ? (UINT64_C(1) << 63) : (UINT64_C(1) << 31))) != 0u)
        machine->cpu.nzcv |= ANS_FLAG_N;
    if (value == 0u) machine->cpu.nzcv |= ANS_FLAG_Z;
}

static void set_add_flags(struct ans_machine *machine, uint64_t a,
                          uint64_t b, uint64_t result, bool is_64)
{
    uint64_t mask = width_mask(is_64);
    uint64_t sign = is_64 ? (UINT64_C(1) << 63) : (UINT64_C(1) << 31);
    a &= mask;
    b &= mask;
    result &= mask;
    set_nz(machine, result, is_64);
    if (result < a) machine->cpu.nzcv |= ANS_FLAG_C;
    if (((~(a ^ b) & (a ^ result)) & sign) != 0u)
        machine->cpu.nzcv |= ANS_FLAG_V;
}

static void set_sub_flags(struct ans_machine *machine, uint64_t a,
                          uint64_t b, uint64_t result, bool is_64)
{
    uint64_t mask = width_mask(is_64);
    uint64_t sign = is_64 ? (UINT64_C(1) << 63) : (UINT64_C(1) << 31);
    a &= mask;
    b &= mask;
    result &= mask;
    set_nz(machine, result, is_64);
    if (a >= b) machine->cpu.nzcv |= ANS_FLAG_C;
    if ((((a ^ b) & (a ^ result)) & sign) != 0u)
        machine->cpu.nzcv |= ANS_FLAG_V;
}

static enum ans_status access_memory(struct ans_machine *machine,
                                     uint64_t address, void *buffer,
                                     size_t size, bool write)
{
    if (size == 0u || size > sizeof(uint64_t)) return ANS_ERR_ARGUMENT;
    if (write)
        return ans_guest_memory_write(machine, address, buffer, size);
    return ans_guest_memory_read(machine, address, buffer, size);
}

static enum ans_status load_integer(struct ans_machine *machine,
                                    uint64_t address, size_t size,
                                    uint64_t *value)
{
    uint64_t loaded = 0u;
    enum ans_status status = access_memory(machine, address, &loaded, size, false);
    if (status == ANS_OK) *value = loaded;
    return status;
}

static enum ans_status store_integer(struct ans_machine *machine,
                                     uint64_t address, size_t size,
                                     uint64_t value)
{
    return access_memory(machine, address, &value, size, true);
}

static enum ans_status execute_add_sub_immediate(struct ans_machine *machine,
                                                  uint32_t instruction,
                                                  uint64_t pc)
{
    bool is_64 = (instruction >> 31) != 0u;
    bool subtract = ((instruction >> 30) & 1u) != 0u;
    bool set_flags = ((instruction >> 29) & 1u) != 0u;
    bool shift_12 = ((instruction >> 22) & 1u) != 0u;
    unsigned immediate = (instruction >> 10) & 0xfffu;
    unsigned rn = (instruction >> 5) & 31u;
    unsigned rd = instruction & 31u;
    uint64_t left, right, result;

    if (shift_12) immediate <<= 12;
    left = (rn == 31u && !set_flags)
            ? machine->cpu.sp : read_x(machine, rn);
    right = immediate;
    result = subtract ? left - right : left + right;
    result &= width_mask(is_64);

    if (set_flags) {
        if (subtract) set_sub_flags(machine, left, right, result, is_64);
        else set_add_flags(machine, left, right, result, is_64);
        write_x(machine, rd, result, is_64);
    } else {
        write_sp_or_x(machine, rd, result, is_64);
    }
    machine->cpu.pc = pc + 4u;
    return ANS_OK;
}

static enum ans_status execute_adr(struct ans_machine *machine,
                                   uint32_t instruction, uint64_t pc)
{
    unsigned rd = instruction & 31u;
    uint64_t immediate = (((uint64_t)(instruction >> 5) & 0x7ffffu) << 2)
                         | ((instruction >> 29) & 3u);
    int64_t offset = sign_extend(immediate, 21u);
    bool page_relative = (instruction >> 31) != 0u;
    uint64_t base = page_relative ? (pc & ~UINT64_C(0xfff)) : pc;
    uint64_t result = page_relative
            ? base + ((uint64_t)offset << 12)
            : base + (uint64_t)offset;
    write_x(machine, rd, result, true);
    machine->cpu.pc = pc + 4u;
    return ANS_OK;
}

static enum ans_status execute_move_wide(struct ans_machine *machine,
                                         uint32_t instruction, uint64_t pc)
{
    bool is_64 = (instruction >> 31) != 0u;
    unsigned opc = (instruction >> 29) & 3u;
    unsigned hw = (instruction >> 21) & 3u;
    uint64_t immediate = (instruction >> 5) & 0xffffu;
    unsigned rd = instruction & 31u;
    unsigned shift = hw * 16u;
    uint64_t mask = width_mask(is_64);
    uint64_t lane_mask;

    if ((!is_64 && hw > 1u) || opc == 1u) return ANS_ERR_UNSUPPORTED;
    lane_mask = UINT64_C(0xffff) << shift;
    switch (opc) {
    case 0u: /* MOVN */
        write_x(machine, rd, (~(immediate << shift)) & mask, is_64);
        break;
    case 2u: /* MOVZ */
        write_x(machine, rd, (immediate << shift) & mask, is_64);
        break;
    case 3u: /* MOVK */
        write_x(machine, rd, (read_x(machine, rd) & ~lane_mask)
                | (immediate << shift), is_64);
        break;
    default:
        return ANS_ERR_UNSUPPORTED;
    }
    machine->cpu.pc = pc + 4u;
    return ANS_OK;
}

static enum ans_status execute_add_sub_shifted(struct ans_machine *machine,
                                                    uint32_t instruction,
                                                    uint64_t pc)
{
    bool is_64 = (instruction >> 31) != 0u;
    bool subtract = ((instruction >> 30) & 1u) != 0u;
    bool set_flags = ((instruction >> 29) & 1u) != 0u;
    unsigned shift_type = (instruction >> 22) & 3u;
    unsigned rm = (instruction >> 16) & 31u;
    unsigned amount = (instruction >> 10) & 0x3fu;
    unsigned rn = (instruction >> 5) & 31u;
    unsigned rd = instruction & 31u;
    unsigned width = is_64 ? 64u : 32u;
    uint64_t mask = width_mask(is_64);
    uint64_t left = read_x(machine, rn) & mask;
    uint64_t right = read_x(machine, rm) & mask;
    uint64_t result;

    if (shift_type == 3u || amount >= width) return ANS_ERR_UNSUPPORTED;
    if (shift_type == 0u) {
        right = (right << amount) & mask;
    } else if (shift_type == 1u) {
        right >>= amount;
    } else if (amount != 0u) {
        if (is_64) {
            if ((right & (UINT64_C(1) << 63)) != 0u)
                right = (right >> amount) | (UINT64_MAX << (64u - amount));
            else
                right >>= amount;
        } else {
            uint32_t value = (uint32_t)right;
            if ((value & UINT32_C(0x80000000)) != 0u)
                value = (value >> amount) | (UINT32_MAX << (32u - amount));
            else
                value >>= amount;
            right = value;
        }
    }
    result = (subtract ? left - right : left + right) & mask;
    if (set_flags) {
        if (subtract) set_sub_flags(machine, left, right, result, is_64);
        else set_add_flags(machine, left, right, result, is_64);
    }
    write_x(machine, rd, result, is_64);
    machine->cpu.pc = pc + 4u;
    return ANS_OK;
}

static enum ans_status execute_logical_register(struct ans_machine *machine,
                                                uint32_t instruction,
                                                uint64_t pc)
{
    bool is_64 = (instruction >> 31) != 0u;
    unsigned opc = (instruction >> 29) & 3u;
    unsigned shift_type = (instruction >> 22) & 3u;
    unsigned rm = (instruction >> 16) & 31u;
    unsigned amount = (instruction >> 10) & 0x3fu;
    unsigned rn = (instruction >> 5) & 31u;
    unsigned rd = instruction & 31u;
    unsigned width = is_64 ? 64u : 32u;
    uint64_t left = read_x(machine, rn) & width_mask(is_64);
    uint64_t right = read_x(machine, rm) & width_mask(is_64);
    uint64_t result;

    if (shift_type != 0u || amount >= width) return ANS_ERR_UNSUPPORTED;
    right = (right << amount) & width_mask(is_64);
    if (opc == 0u) result = left & right;
    else if (opc == 1u) result = left | right;
    else if (opc == 2u) result = left ^ right;
    else result = left & right;
    result &= width_mask(is_64);
    if (opc == 3u) {
        set_nz(machine, result, is_64);
        machine->cpu.nzcv &= (uint8_t)(ANS_FLAG_N | ANS_FLAG_Z);
        write_x(machine, rd, result, is_64);
    } else {
        write_x(machine, rd, result, is_64);
    }
    machine->cpu.pc = pc + 4u;
    return ANS_OK;
}

static enum ans_status execute_load_store_unsigned(struct ans_machine *machine,
                                                    uint32_t instruction,
                                                    uint64_t pc)
{
    unsigned size_code = (instruction >> 30) & 3u;
    unsigned opc = (instruction >> 22) & 3u;
    unsigned rn = (instruction >> 5) & 31u;
    unsigned rt = instruction & 31u;
    size_t size = (size_t)1u << size_code;
    uint64_t base = read_sp_or_x(machine, rn);
    uint64_t offset = (uint64_t)((instruction >> 10) & 0xfffu) << size_code;
    uint64_t value = 0u;
    enum ans_status status;

    if (opc > 1u) return ANS_ERR_UNSUPPORTED;
    if (base > UINT64_MAX - offset) return ANS_ERR_RANGE;
    if (opc == 0u) {
        value = read_x(machine, rt);
        status = store_integer(machine, base + offset, size, value);
    } else {
        status = load_integer(machine, base + offset, size, &value);
        if (status == ANS_OK) write_x(machine, rt, value, size == 8u);
    }
    if (status == ANS_OK) machine->cpu.pc = pc + 4u;
    return status;
}

static enum ans_status execute_load_store_unscaled(struct ans_machine *machine,
                                                   uint32_t instruction,
                                                   uint64_t pc)
{
    unsigned size_code = (instruction >> 30) & 3u;
    unsigned opc = (instruction >> 22) & 3u;
    unsigned mode = (instruction >> 10) & 3u;
    unsigned rn = (instruction >> 5) & 31u;
    unsigned rt = instruction & 31u;
    size_t size = (size_t)1u << size_code;
    int64_t offset = sign_extend((instruction >> 12) & 0x1ffu, 9u);
    uint64_t base = read_sp_or_x(machine, rn);
    uint64_t address, updated, value = 0u;
    enum ans_status status;

    if (opc > 1u || mode == 2u) return ANS_ERR_UNSUPPORTED;
    if (offset < 0 && base < (uint64_t)(-offset)) return ANS_ERR_RANGE;
    if (offset > 0 && base > UINT64_MAX - (uint64_t)offset) return ANS_ERR_RANGE;
    updated = base + (uint64_t)offset;
    address = mode == 1u ? base : updated; /* post uses base; offset/pre use updated */
    if (opc == 0u) {
        value = read_x(machine, rt);
        status = store_integer(machine, address, size, value);
    } else {
        status = load_integer(machine, address, size, &value);
        if (status == ANS_OK) write_x(machine, rt, value, size == 8u);
    }
    if (status == ANS_OK) {
        if (mode == 1u || mode == 3u) write_sp_or_x(machine, rn, updated, true);
        machine->cpu.pc = pc + 4u;
    }
    return status;
}

static enum ans_status execute_load_store_pair(struct ans_machine *machine,
                                               uint32_t instruction,
                                               uint64_t pc)
{
    unsigned opc = (instruction >> 30) & 3u;
    bool load = ((instruction >> 22) & 1u) != 0u;
    unsigned mode = (instruction >> 23) & 3u;
    unsigned rt2 = (instruction >> 10) & 31u;
    unsigned rn = (instruction >> 5) & 31u;
    unsigned rt = instruction & 31u;
    size_t size;
    int64_t offset;
    uint64_t base, address, updated, first = 0u, second = 0u;
    enum ans_status status;

    if (opc < 2u || mode == 0u) return ANS_ERR_UNSUPPORTED;
    size = opc == 2u ? 4u : 8u;
    offset = sign_extend((instruction >> 15) & 0x7fu, 7u) * (int64_t)size;
    base = read_sp_or_x(machine, rn);
    if (offset < 0 && base < (uint64_t)(-offset)) return ANS_ERR_RANGE;
    if (offset > 0 && base > UINT64_MAX - (uint64_t)offset) return ANS_ERR_RANGE;
    updated = base + (uint64_t)offset;
    address = (mode == 1u) ? base : updated;
    if (address > UINT64_MAX - (uint64_t)size) return ANS_ERR_RANGE;

    if (load) {
        status = load_integer(machine, address, size, &first);
        if (status == ANS_OK)
            status = load_integer(machine, address + size, size, &second);
        if (status == ANS_OK) {
            write_x(machine, rt, first, size == 8u);
            write_x(machine, rt2, second, size == 8u);
        }
    } else {
        first = read_x(machine, rt);
        second = read_x(machine, rt2);
        status = store_integer(machine, address, size, first);
        if (status == ANS_OK)
            status = store_integer(machine, address + size, size, second);
    }
    if (status == ANS_OK) {
        if (mode == 1u || mode == 3u) write_sp_or_x(machine, rn, updated, true);
        machine->cpu.pc = pc + 4u;
    }
    return status;
}

static enum ans_status execute_branch(struct ans_machine *machine,
                                      uint32_t instruction, uint64_t pc)
{
    int64_t offset = sign_extend(instruction & 0x03ffffffu, 26u) * 4;
    if ((instruction & 0x80000000u) != 0u)
        machine->cpu.x[30] = pc + 4u;
    machine->cpu.pc = pc + (uint64_t)offset;
    return ANS_OK;
}

static enum ans_status execute_branch_conditional(struct ans_machine *machine,
                                                  uint32_t instruction,
                                                  uint64_t pc)
{
    unsigned condition = instruction & 0x0fu;
    int64_t offset = sign_extend((instruction >> 5) & 0x7ffffu, 19u) * 4;
    machine->cpu.pc = condition_passed((uint8_t)condition, machine->cpu.nzcv)
            ? pc + (uint64_t)offset : pc + 4u;
    return ANS_OK;
}

static enum ans_status execute_compare_branch(struct ans_machine *machine,
                                              uint32_t instruction, uint64_t pc)
{
    bool is_64 = (instruction >> 31) != 0u;
    bool nonzero = ((instruction >> 24) & 1u) != 0u;
    unsigned rt = instruction & 31u;
    int64_t offset = sign_extend((instruction >> 5) & 0x7ffffu, 19u) * 4;
    uint64_t value = read_x(machine, rt) & width_mask(is_64);
    bool zero = value == 0u;
    machine->cpu.pc = (zero != nonzero) ? pc + (uint64_t)offset : pc + 4u;
    return ANS_OK;
}

static unsigned highest_bit_u32(uint32_t value)
{
    unsigned result = 0u;
    while (value > 1u) {
        value >>= 1;
        ++result;
    }
    return result;
}

static uint64_t rotate_right_width(uint64_t value, unsigned amount,
                                   unsigned width)
{
    uint64_t mask = width == 64u ? UINT64_MAX
            : ((UINT64_C(1) << width) - 1u);
    amount &= width - 1u;
    value &= mask;
    if (amount == 0u) return value;
    return ((value >> amount) | (value << (width - amount))) & mask;
}

static uint64_t replicate_element(uint64_t element, unsigned element_width,
                                  unsigned width)
{
    uint64_t result = 0u;
    for (unsigned position = 0u; position < width; position += element_width)
        result |= element << position;
    return result;
}

static bool decode_bit_masks(bool is_64, bool n, unsigned immr,
                             unsigned imms, uint64_t *write_mask,
                             uint64_t *test_mask)
{
    unsigned width = is_64 ? 64u : 32u;
    uint32_t combined = ((uint32_t)n << 6)
            | ((~(uint32_t)imms) & 0x3fu);
    unsigned len = highest_bit_u32(combined);
    unsigned element_width, levels, s, r, diff;
    uint64_t element_mask, w_element, t_element;

    if (len < 1u || len > 6u) return false;
    element_width = 1u << len;
    if (element_width > width) return false;
    levels = element_width - 1u;
    s = imms & levels;
    r = immr & levels;
    element_mask = element_width == 64u ? UINT64_MAX
            : ((UINT64_C(1) << element_width) - 1u);
    w_element = s == 63u ? UINT64_MAX
            : ((UINT64_C(1) << (s + 1u)) - 1u);
    w_element = rotate_right_width(w_element, r, element_width);
    diff = (s - r) & levels;
    t_element = diff == 63u ? UINT64_MAX
            : ((UINT64_C(1) << (diff + 1u)) - 1u);
    w_element &= element_mask;
    t_element &= element_mask;
    *write_mask = replicate_element(w_element, element_width, width);
    *test_mask = replicate_element(t_element, element_width, width);
    *write_mask &= width_mask(is_64);
    *test_mask &= width_mask(is_64);
    return true;
}

static enum ans_status execute_logical_immediate(struct ans_machine *machine,
                                                  uint32_t instruction,
                                                  uint64_t pc)
{
    bool is_64 = (instruction >> 31) != 0u;
    bool n = ((instruction >> 22) & 1u) != 0u;
    unsigned opc = (instruction >> 29) & 3u;
    unsigned immr = (instruction >> 16) & 0x3fu;
    unsigned imms = (instruction >> 10) & 0x3fu;
    unsigned rn = (instruction >> 5) & 31u;
    unsigned rd = instruction & 31u;
    uint64_t write_mask = 0u, ignored_test_mask = 0u, result;
    uint64_t left = read_x(machine, rn) & width_mask(is_64);

    if (!is_64 && n) return ANS_ERR_UNSUPPORTED;
    if (!decode_bit_masks(is_64, n, immr, imms,
                          &write_mask, &ignored_test_mask))
        return ANS_ERR_UNSUPPORTED;
    /* Logical immediates reserve an all-ones element encoding. */
    {
        uint32_t combined = ((uint32_t)n << 6) | ((~imms) & 0x3fu);
        unsigned len = highest_bit_u32(combined);
        unsigned levels = (1u << len) - 1u;
        if ((imms & levels) == levels) return ANS_ERR_UNSUPPORTED;
    }

    if (opc == 0u) result = left & write_mask;
    else if (opc == 1u) result = left | write_mask;
    else if (opc == 2u) result = left ^ write_mask;
    else result = left & write_mask;

    result &= width_mask(is_64);
    if (opc == 3u) {
        set_nz(machine, result, is_64);
        write_x(machine, rd, result, is_64);
    } else {
        write_x(machine, rd, result, is_64);
    }
    machine->cpu.pc = pc + 4u;
    return ANS_OK;
}

static enum ans_status execute_bitfield_unsigned(struct ans_machine *machine,
                                                 uint32_t instruction,
                                                 uint64_t pc)
{
    bool is_64 = (instruction >> 31) != 0u;
    bool n = ((instruction >> 22) & 1u) != 0u;
    unsigned immr = (instruction >> 16) & 0x3fu;
    unsigned imms = (instruction >> 10) & 0x3fu;
    unsigned rn = (instruction >> 5) & 31u;
    unsigned rd = instruction & 31u;
    uint64_t wmask = 0u, tmask = 0u;
    unsigned width = is_64 ? 64u : 32u;
    uint64_t rotated, result;

    if (n != is_64 || (!is_64 && ((immr | imms) & 0x20u) != 0u)
            || !decode_bit_masks(is_64, n, immr, imms, &wmask, &tmask))
        return ANS_ERR_UNSUPPORTED;
    rotated = rotate_right_width(read_x(machine, rn), immr, width);
    result = rotated & wmask & tmask;
    write_x(machine, rd, result, is_64);
    machine->cpu.pc = pc + 4u;
    return ANS_OK;
}

static enum ans_status execute_conditional_select(struct ans_machine *machine,
                                                  uint32_t instruction,
                                                  uint64_t pc)
{
    bool is_64 = (instruction >> 31) != 0u;
    unsigned operation = (((instruction >> 30) & 1u) << 1) | ((instruction >> 10) & 1u);
    unsigned rm = (instruction >> 16) & 31u;
    unsigned condition = (instruction >> 12) & 0x0fu;
    unsigned rn = (instruction >> 5) & 31u;
    unsigned rd = instruction & 31u;
    uint64_t result;

    if (condition_passed((uint8_t)condition, machine->cpu.nzcv)) {
        result = read_x(machine, rn);
    } else {
        uint64_t value = read_x(machine, rm) & width_mask(is_64);
        if (operation == 0u) result = value;
        else if (operation == 1u) result = value + 1u;
        else if (operation == 2u) result = ~value;
        else result = 0u - value;
    }
    write_x(machine, rd, result, is_64);
    machine->cpu.pc = pc + 4u;
    return ANS_OK;
}

static enum ans_status execute_conditional_compare(struct ans_machine *machine,
                                                   uint32_t instruction,
                                                   uint64_t pc)
{
    bool is_64 = (instruction >> 31) != 0u;
    bool immediate = ((instruction >> 11) & 1u) != 0u;
    unsigned rn = (instruction >> 5) & 31u;
    unsigned condition = (instruction >> 12) & 0x0fu;
    uint64_t left = read_x(machine, rn) & width_mask(is_64);
    uint64_t right;

    if (condition_passed((uint8_t)condition, machine->cpu.nzcv)) {
        if (immediate) right = (instruction >> 16) & 0x1fu;
        else right = read_x(machine, (instruction >> 16) & 31u);
        right &= width_mask(is_64);
        set_sub_flags(machine, left, right,
                      (left - right) & width_mask(is_64), is_64);
    } else {
        machine->cpu.nzcv = (uint8_t)(instruction & 0x0fu);
    }
    machine->cpu.pc = pc + 4u;
    return ANS_OK;
}

static enum ans_status execute_test_branch(struct ans_machine *machine,
                                           uint32_t instruction,
                                           uint64_t pc)
{
    bool nonzero = ((instruction >> 24) & 1u) != 0u;
    unsigned bit = (((instruction >> 31) & 1u) << 5)
            | ((instruction >> 19) & 0x1fu);
    unsigned rt = instruction & 31u;
    int64_t offset = sign_extend((instruction >> 5) & 0x3fffu, 14u) * 4;
    bool set = ((read_x(machine, rt) >> bit) & 1u) != 0u;
    machine->cpu.pc = (set == nonzero) ? pc + (uint64_t)offset : pc + 4u;
    return ANS_OK;
}

static enum ans_status execute_variable_shift(struct ans_machine *machine,
                                              uint32_t instruction,
                                              uint64_t pc,
                                              unsigned operation)
{
    bool is_64 = (instruction >> 31) != 0u;
    unsigned rm = (instruction >> 16) & 31u;
    unsigned rn = (instruction >> 5) & 31u;
    unsigned rd = instruction & 31u;
    unsigned width = is_64 ? 64u : 32u;
    unsigned amount = (unsigned)(read_x(machine, rm) & (width - 1u));
    uint64_t value = read_x(machine, rn) & width_mask(is_64);
    uint64_t result;

    if (operation == 0u) result = value << amount;
    else if (operation == 1u) result = value >> amount;
    else if (operation == 2u) {
        if (is_64) {
            result = amount == 0u ? value
                    : ((value >> amount)
                        | ((value & (UINT64_C(1) << 63)) != 0u
                            ? (UINT64_MAX << (64u - amount)) : 0u));
        } else {
            uint32_t v = (uint32_t)value;
            result = amount == 0u ? v
                    : ((v >> amount)
                        | ((v & UINT32_C(0x80000000)) != 0u
                            ? (UINT32_MAX << (32u - amount)) : 0u));
        }
    } else {
        result = rotate_right_width(value, amount, width);
    }
    write_x(machine, rd, result, is_64);
    machine->cpu.pc = pc + 4u;
    return ANS_OK;
}

static enum ans_status execute_divide(struct ans_machine *machine,
                                      uint32_t instruction, uint64_t pc)
{
    bool is_64 = (instruction >> 31) != 0u;
    unsigned rm = (instruction >> 16) & 31u;
    unsigned rn = (instruction >> 5) & 31u;
    unsigned rd = instruction & 31u;
    uint64_t divisor = read_x(machine, rm) & width_mask(is_64);
    uint64_t dividend = read_x(machine, rn) & width_mask(is_64);
    uint64_t result = divisor == 0u ? 0u : dividend / divisor;
    write_x(machine, rd, result, is_64);
    machine->cpu.pc = pc + 4u;
    return ANS_OK;
}

static enum ans_status execute_multiply(struct ans_machine *machine,
                                        uint32_t instruction, uint64_t pc,
                                        bool long_result)
{
    unsigned rm = (instruction >> 16) & 31u;
    unsigned ra = (instruction >> 10) & 31u;
    unsigned rn = (instruction >> 5) & 31u;
    unsigned rd = instruction & 31u;
    bool subtract = ((instruction >> 15) & 1u) != 0u;
    uint64_t result;

    if (long_result) {
        uint64_t product = (uint64_t)(uint32_t)read_x(machine, rn)
                * (uint64_t)(uint32_t)read_x(machine, rm);
        uint64_t accumulator = read_x(machine, ra);
        result = subtract ? accumulator - product : product + accumulator;
        write_x(machine, rd, result, true);
    } else {
        bool is_64 = (instruction >> 31) != 0u;
        uint64_t product = (read_x(machine, rn) & width_mask(is_64))
                * (read_x(machine, rm) & width_mask(is_64));
        uint64_t accumulator = read_x(machine, ra) & width_mask(is_64);
        result = subtract ? accumulator - product : product + accumulator;
        write_x(machine, rd, result, is_64);
    }
    machine->cpu.pc = pc + 4u;
    return ANS_OK;
}

static enum ans_status execute_load_store_register(struct ans_machine *machine,
                                                    uint32_t instruction,
                                                    uint64_t pc)
{
    unsigned size_code = (instruction >> 30) & 3u;
    unsigned opc = (instruction >> 22) & 3u;
    unsigned rm = (instruction >> 16) & 31u;
    unsigned option = (instruction >> 13) & 7u;
    bool scaled = ((instruction >> 12) & 1u) != 0u;
    unsigned rn = (instruction >> 5) & 31u;
    unsigned rt = instruction & 31u;
    size_t size = (size_t)1u << size_code;
    uint64_t offset = read_x(machine, rm);
    uint64_t base = read_sp_or_x(machine, rn);
    uint64_t address, value = 0u;
    enum ans_status status;

    if (opc > 1u) return ANS_ERR_UNSUPPORTED;
    if (option == 2u) offset = (uint32_t)offset; /* UXTW */
    else if (option == 3u) { /* UXTX */ }
    else if (option == 6u) offset = (uint64_t)(int64_t)(int32_t)offset; /* SXTW */
    else if (option == 7u) { /* SXTX */ }
    else return ANS_ERR_UNSUPPORTED;
    if (scaled) offset <<= size_code;
    if (base > UINT64_MAX - offset) return ANS_ERR_RANGE;
    address = base + offset;

    if (opc == 0u) {
        value = read_x(machine, rt);
        status = store_integer(machine, address, size, value);
    } else {
        status = load_integer(machine, address, size, &value);
        if (status == ANS_OK) write_x(machine, rt, value, size == 8u);
    }
    if (status == ANS_OK) machine->cpu.pc = pc + 4u;
    return status;
}

static enum ans_status execute_system(struct ans_machine *machine,
                                      uint32_t instruction, uint64_t pc)
{
    unsigned rt = instruction & 31u;
    if ((instruction & 0xfffff0ffu) == 0xd50340dfu) { /* MSR DAIFSet, #imm */
        machine->cpu.daif |= (instruction >> 8) & 0x0fu;
    } else if ((instruction & 0xffffffe0u) == 0xd518c000u) { /* MSR VBAR_EL1, Xt */
        machine->cpu.vbar_el1 = read_x(machine, rt);
    } else if ((instruction & 0xffffffe0u) == 0xd538c000u) { /* MRS Xt, VBAR_EL1 */
        write_x(machine, rt, machine->cpu.vbar_el1, true);
    } else if ((instruction & 0xffffffe0u) == 0xd5385200u) { /* MRS Xt, ESR_EL1 */
        write_x(machine, rt, machine->cpu.esr_el1, true);
    } else if ((instruction & 0xffffffe0u) == 0xd5384020u) { /* MRS Xt, ELR_EL1 */
        write_x(machine, rt, machine->cpu.elr_el1, true);
    } else if ((instruction & 0xffffffe0u) == 0xd5386000u) { /* MRS Xt, FAR_EL1 */
        write_x(machine, rt, machine->cpu.far_el1, true);
    } else if ((instruction & 0xfffff0ffu) == 0xd503309fu /* DSB */
            || (instruction & 0xfffff0ffu) == 0xd50330bfu /* DMB */
            || (instruction & 0xfffff0ffu) == 0xd50330dfu) { /* ISB */
        /* Ordering hints are serialized by the interpreter loop. */
    } else {
        return ANS_ERR_UNSUPPORTED;
    }
    machine->cpu.pc = pc + 4u;
    return ANS_OK;
}

enum ans_status ans_machine_init_at(struct ans_machine *machine,
                                    uint64_t guest_base, size_t ram_size)
{
    uint8_t *ram;
    if (machine == NULL || ram_size == 0u) return ANS_ERR_ARGUMENT;
    if (machine->initialized || machine->ram != NULL) return ANS_ERR_STATE;
    if ((uint64_t)ram_size > UINT64_MAX - guest_base) return ANS_ERR_RANGE;
    ram = (uint8_t *)calloc(ram_size, sizeof(uint8_t));
    if (ram == NULL) return ANS_ERR_MEMORY;
    memset(machine, 0, sizeof(*machine));
    machine->ram = ram;
    machine->ram_size = ram_size;
    machine->guest_base = guest_base;
    machine->initialized = true;
    return ANS_OK;
}

enum ans_status ans_machine_init(struct ans_machine *machine, size_t ram_size)
{
    return ans_machine_init_at(machine, 0u, ram_size);
}

void ans_machine_destroy(struct ans_machine *machine)
{
    if (machine == NULL) return;
    if (machine->ram != NULL) {
        memset(machine->ram, 0, machine->ram_size);
        free(machine->ram);
    }
    memset(machine, 0, sizeof(*machine));
}

enum ans_status ans_machine_start(struct ans_machine *machine)
{
    if (machine == NULL) return ANS_ERR_ARGUMENT;
    if (!machine->initialized || machine->ram == NULL || machine->running)
        return ANS_ERR_STATE;
    if ((machine->cpu.pc & 3u) != 0u) return ANS_ERR_ALIGNMENT;
    machine->running = true;
    return ANS_OK;
}

enum ans_status ans_machine_stop(struct ans_machine *machine)
{
    if (machine == NULL) return ANS_ERR_ARGUMENT;
    if (!machine->initialized || !machine->running) return ANS_ERR_STATE;
    machine->running = false;
    return ANS_OK;
}

enum ans_status ans_machine_set_entry(struct ans_machine *machine, uint64_t entry)
{
    if (machine == NULL) return ANS_ERR_ARGUMENT;
    if (!machine->initialized || machine->running) return ANS_ERR_STATE;
    if ((entry & 3u) != 0u) return ANS_ERR_ALIGNMENT;
    if (machine->ram_size < 4u || entry < machine->guest_base
            || entry - machine->guest_base > (uint64_t)machine->ram_size - 4u)
        return ANS_ERR_RANGE;
    machine->cpu.pc = entry;
    machine->cpu.halted = false;
    machine->cpu.fault_pc = 0u;
    machine->cpu.fault_instruction = 0u;
    return ANS_OK;
}

enum ans_status ans_machine_map_mmio(struct ans_machine *machine,
                                     uint64_t base, uint64_t size,
                                     ans_mmio_read_fn read_callback,
                                     ans_mmio_write_fn write_callback,
                                     void *context)
{
    uint64_t end;
    if (machine == NULL || size == 0u
            || (read_callback == NULL && write_callback == NULL))
        return ANS_ERR_ARGUMENT;
    if (!machine->initialized || machine->running) return ANS_ERR_STATE;
    if (base > UINT64_MAX - size) return ANS_ERR_RANGE;
    end = base + size;
    if (base < machine->guest_base + (uint64_t)machine->ram_size
            && machine->guest_base < end)
        return ANS_ERR_RANGE;
    if (machine->mmio_count >= ANS_MAX_MMIO_REGIONS) return ANS_ERR_MEMORY;
    for (size_t i = 0u; i < machine->mmio_count; ++i) {
        uint64_t existing_end = machine->mmio[i].base + machine->mmio[i].size;
        if (base < existing_end && machine->mmio[i].base < end)
            return ANS_ERR_RANGE;
    }
    machine->mmio[machine->mmio_count].base = base;
    machine->mmio[machine->mmio_count].size = size;
    machine->mmio[machine->mmio_count].read = read_callback;
    machine->mmio[machine->mmio_count].write = write_callback;
    machine->mmio[machine->mmio_count].context = context;
    ++machine->mmio_count;
    return ANS_OK;
}

static const struct ans_mmio_region *find_mmio_region(
        const struct ans_machine *machine, uint64_t address, size_t length)
{
    if (machine == NULL || length == 0u) return NULL;
    for (size_t i = 0u; i < machine->mmio_count; ++i) {
        const struct ans_mmio_region *region = &machine->mmio[i];
        if (address >= region->base) {
            uint64_t offset = address - region->base;
            if (offset <= region->size && (uint64_t)length <= region->size - offset)
                return region;
        }
    }
    return NULL;
}

static enum ans_status validate_range(const struct ans_machine *machine,
                                      uint64_t address, const void *buffer,
                                      size_t length)
{
    uint64_t offset;
    if (machine == NULL || buffer == NULL || length == 0u) return ANS_ERR_ARGUMENT;
    if (!machine->initialized || machine->ram == NULL) return ANS_ERR_STATE;
    if (address < machine->guest_base) return ANS_ERR_RANGE;
    offset = address - machine->guest_base;
    if (offset > (uint64_t)machine->ram_size
            || (uint64_t)length > (uint64_t)machine->ram_size - offset)
        return ANS_ERR_RANGE;
    return ANS_OK;
}

enum ans_status ans_guest_memory_read(const struct ans_machine *machine,
                                      uint64_t address, void *destination,
                                      size_t length)
{
    const struct ans_mmio_region *region;
    enum ans_status status;
    if (machine == NULL || destination == NULL || length == 0u) return ANS_ERR_ARGUMENT;
    if (!machine->initialized || machine->ram == NULL) return ANS_ERR_STATE;
    region = find_mmio_region(machine, address, length);
    if (region != NULL) {
        uint64_t value = 0u;
        if (region->read == NULL || length > sizeof(value)
                || (length != 1u && length != 2u && length != 4u && length != 8u))
            return ANS_ERR_UNSUPPORTED;
        status = region->read(region->context, address - region->base, length, &value);
        if (status == ANS_OK) memcpy(destination, &value, length);
        return status;
    }
    status = validate_range(machine, address, destination, length);
    if (status != ANS_OK) return status;
    memcpy(destination, machine->ram + (size_t)(address - machine->guest_base), length);
    return ANS_OK;
}

enum ans_status ans_guest_memory_write(struct ans_machine *machine,
                                       uint64_t address, const void *source,
                                       size_t length)
{
    const struct ans_mmio_region *region;
    enum ans_status status;
    if (machine == NULL || source == NULL || length == 0u) return ANS_ERR_ARGUMENT;
    if (!machine->initialized || machine->ram == NULL) return ANS_ERR_STATE;
    region = find_mmio_region(machine, address, length);
    if (region != NULL) {
        uint64_t value = 0u;
        if (region->write == NULL || length > sizeof(value)
                || (length != 1u && length != 2u && length != 4u && length != 8u))
            return ANS_ERR_UNSUPPORTED;
        memcpy(&value, source, length);
        return region->write(region->context, address - region->base, length, value);
    }
    status = validate_range(machine, address, source, length);
    if (status != ANS_OK) return status;
    memcpy(machine->ram + (size_t)(address - machine->guest_base), source, length);
    return ANS_OK;
}

enum ans_status ans_cpu_step(struct ans_machine *machine)
{
    uint32_t instruction = 0u;
    uint64_t pc;
    enum ans_status status;

    if (machine == NULL) return ANS_ERR_ARGUMENT;
    if (!machine->initialized || !machine->running) return ANS_ERR_STATE;
    if (machine->cpu.halted) return ANS_CPU_HALTED;
    pc = machine->cpu.pc;
    if ((pc & 3u) != 0u) return ANS_ERR_ALIGNMENT;
    status = ans_guest_memory_read(machine, pc, &instruction, sizeof(instruction));
    if (status != ANS_OK) return status;

    if (instruction == 0xd503205fu || instruction == 0xd503207fu) { /* WFE/WFI */
        machine->cpu.pc = pc + 4u;
        return ANS_CPU_YIELDED;
    }
    if ((instruction & 0xfffff01fu) == 0xd503201fu) { /* remaining HINT encodings */
        machine->cpu.pc = pc + 4u;
        return ANS_OK;
    }
    if ((instruction & 0xffe0001fu) == 0xd4400000u) { /* HLT */
        machine->cpu.pc = pc + 4u;
        machine->cpu.halted = true;
        return ANS_CPU_HALTED;
    }
    if ((instruction & 0x1f000000u) == 0x10000000u) /* ADR/ADRP */
        return execute_adr(machine, instruction, pc);
    if ((instruction & 0x1f000000u) == 0x11000000u) /* ADD/SUB immediate */
        return execute_add_sub_immediate(machine, instruction, pc);
    if ((instruction & 0x1f800000u) == 0x12800000u) /* MOVN/Z/K */
        return execute_move_wide(machine, instruction, pc);
    if ((instruction & 0x1f200000u) == 0x0b000000u) /* ADD/SUB shifted register */
        return execute_add_sub_shifted(machine, instruction, pc);
    if ((instruction & 0x1f800000u) == 0x12000000u) /* logical immediate */
        return execute_logical_immediate(machine, instruction, pc);
    if ((instruction & 0x1f800000u) == 0x13000000u) /* UBFM */
        return execute_bitfield_unsigned(machine, instruction, pc);
    if ((instruction & 0x1fe00000u) == 0x1a800000u) /* CSEL/CSINC/CSINV/CSNEG */
        return execute_conditional_select(machine, instruction, pc);
    if ((instruction & 0x1fe00000u) == 0x1a400000u) /* CCMP/CCMN */
        return execute_conditional_compare(machine, instruction, pc);
    if ((instruction & 0x7e000000u) == 0x36000000u) /* TBZ/TBNZ */
        return execute_test_branch(machine, instruction, pc);
    if ((instruction & 0x1fe0fc00u) == 0x1ac00800u) /* UDIV */
        return execute_divide(machine, instruction, pc);
    if ((instruction & 0x1fe0fc00u) == 0x1ac02000u) /* LSLV */
        return execute_variable_shift(machine, instruction, pc, 0u);
    if ((instruction & 0x1fe0fc00u) == 0x1ac02400u) /* LSRV */
        return execute_variable_shift(machine, instruction, pc, 1u);
    if ((instruction & 0x1fe0fc00u) == 0x1ac02800u) /* ASRV */
        return execute_variable_shift(machine, instruction, pc, 2u);
    if ((instruction & 0x1fe0fc00u) == 0x1ac02c00u) /* RORV */
        return execute_variable_shift(machine, instruction, pc, 3u);
    if ((instruction & 0x1f800000u) == 0x1b800000u) /* UMADDL/UMSUBL */
        return execute_multiply(machine, instruction, pc, true);
    if ((instruction & 0x1f000000u) == 0x1b000000u) /* MADD/MSUB */
        return execute_multiply(machine, instruction, pc, false);
    if ((instruction & 0x1f000000u) == 0x0a000000u) /* logical shifted register */
        return execute_logical_register(machine, instruction, pc);
    if ((instruction & 0x3a000000u) == 0x28000000u) /* LDP/STP */
        return execute_load_store_pair(machine, instruction, pc);
    if ((instruction & 0x3b200c00u) == 0x38200800u) /* register offset load/store */
        return execute_load_store_register(machine, instruction, pc);
    if ((instruction & 0x3b000000u) == 0x39000000u) /* unsigned offset load/store */
        return execute_load_store_unsigned(machine, instruction, pc);
    if ((instruction & 0x3b200000u) == 0x38000000u) /* unscaled/pre/post load/store */
        return execute_load_store_unscaled(machine, instruction, pc);
    if ((instruction & 0xff000010u) == 0x54000000u) /* B.cond */
        return execute_branch_conditional(machine, instruction, pc);
    if ((instruction & 0x7e000000u) == 0x34000000u) /* CBZ/CBNZ */
        return execute_compare_branch(machine, instruction, pc);
    if ((instruction & 0x7c000000u) == 0x14000000u) /* B/BL */
        return execute_branch(machine, instruction, pc);
    if ((instruction & 0xfffffc1fu) == 0xd61f0000u) { /* BR */
        machine->cpu.pc = read_x(machine, (instruction >> 5) & 31u);
        return ANS_OK;
    }
    if ((instruction & 0xfffffc1fu) == 0xd63f0000u) { /* BLR */
        machine->cpu.x[30] = pc + 4u;
        machine->cpu.pc = read_x(machine, (instruction >> 5) & 31u);
        return ANS_OK;
    }
    if ((instruction & 0xfffffc1fu) == 0xd65f0000u) { /* RET */
        machine->cpu.pc = read_x(machine, (instruction >> 5) & 31u);
        return ANS_OK;
    }
    if ((instruction & 0xfffff0ffu) == 0xd50340dfu
            || (instruction & 0xffffffe0u) == 0xd518c000u
            || (instruction & 0xffffffe0u) == 0xd538c000u
            || instruction == 0xd5033fdfu
            || instruction == 0xd5033f9fu
            || instruction == 0xd5033fbfu)
        return execute_system(machine, instruction, pc);

    machine->cpu.fault_pc = pc;
    machine->cpu.fault_instruction = instruction;
    return ANS_ERR_UNSUPPORTED;
}

enum ans_status ans_cpu_run(struct ans_machine *machine, uint64_t max_steps,
                            uint64_t *executed_steps)
{
    uint64_t executed = 0u;
    enum ans_status status = ANS_OK;
    if (executed_steps != NULL) *executed_steps = 0u;
    if (machine == NULL || max_steps == 0u) return ANS_ERR_ARGUMENT;
    if (!machine->initialized || !machine->running) return ANS_ERR_STATE;
    while (executed < max_steps) {
        status = ans_cpu_step(machine);
        if (status != ANS_OK) break;
        ++executed;
    }
    if (status == ANS_CPU_YIELDED || status == ANS_CPU_HALTED) ++executed;
    if (executed_steps != NULL) *executed_steps = executed;
    return status;
}

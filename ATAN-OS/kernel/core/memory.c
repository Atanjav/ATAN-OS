#include <stdint.h>
#include <stddef.h>
#include <stdbool.h>
#include <atan/memory.h>
extern uint8_t __kernel_end[];
static uintptr_t heap_next;
static uintptr_t heap_limit;
static bool heap_ready;
static bool is_power_of_two(size_t value)
{
    return value != 0u && (value & (value - 1u)) == 0u;
}
bool atan_memory_init(size_t ram_end)
{
    uintptr_t start = (uintptr_t)__kernel_end;
    uintptr_t end = (uintptr_t)ram_end;
    heap_ready = false;
    if (end <= start || (start & 0xfffu) != 0u) return false;
    heap_next = start;
    heap_limit = end;
    heap_ready = true;
    return true;
}
void *atan_memory_alloc(size_t size, size_t alignment)
{
    if (!heap_ready || size == 0u || !is_power_of_two(alignment)) return 0;
    uintptr_t mask = (uintptr_t)alignment - 1u;
    if (heap_next > UINTPTR_MAX - mask) return 0;
    uintptr_t aligned = (heap_next + mask) & ~mask;
    if (aligned > heap_limit || size > heap_limit - aligned) return 0;
    heap_next = aligned + size;
    return (void *)aligned;
}

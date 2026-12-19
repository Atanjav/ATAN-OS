#ifndef ATAN_MEMORY_H
#define ATAN_MEMORY_H
#include <stdbool.h>
#include <stddef.h>
bool atan_memory_init(size_t ram_end);
void *atan_memory_alloc(size_t size, size_t alignment);
#endif

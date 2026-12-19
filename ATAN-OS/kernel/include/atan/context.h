#ifndef ATAN_CONTEXT_H
#define ATAN_CONTEXT_H

#include <stdint.h>

struct atan_cpu_context {
    uint64_t x19_x30[12];
    uint64_t sp;
};

void atan_context_switch(struct atan_cpu_context *from,
                         const struct atan_cpu_context *to);
void atan_task_bootstrap(void);

#endif

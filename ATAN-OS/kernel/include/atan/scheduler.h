#ifndef ATAN_SCHEDULER_H
#define ATAN_SCHEDULER_H

#include <stdbool.h>
#include <stddef.h>

typedef void (*atan_task_entry_t)(void *argument);

#define ATAN_TASK_STACK_SIZE (16u * 1024u)
#define ATAN_SCHEDULER_MAX_TASKS 8u

bool atan_scheduler_init(void);
bool atan_task_create(atan_task_entry_t entry, void *argument);
bool atan_scheduler_run(void);
void atan_task_yield(void);
size_t atan_scheduler_completed_count(void);

#endif

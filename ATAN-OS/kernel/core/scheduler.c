#include <stdint.h>
#include <stddef.h>
#include <stdbool.h>
#include <atan/memory.h>
#include <atan/scheduler.h>
#include <atan/context.h>

typedef enum {
    TASK_UNUSED = 0,
    TASK_READY,
    TASK_RUNNING,
    TASK_DONE
} task_state_t;

struct atan_task {
    struct atan_cpu_context context;
    atan_task_entry_t entry;
    void *argument;
    task_state_t state;
};

static struct atan_task tasks[ATAN_SCHEDULER_MAX_TASKS];
static struct atan_cpu_context scheduler_context;
static struct atan_task *current_task;
static size_t task_count;
static size_t completed_count;
static size_t round_robin_cursor;
static bool scheduler_initialized;

bool atan_scheduler_init(void)
{
    for (size_t i = 0; i < ATAN_SCHEDULER_MAX_TASKS; ++i) {
        tasks[i].state = TASK_UNUSED;
        tasks[i].entry = 0;
        tasks[i].argument = 0;
    }
    current_task = 0;
    task_count = 0u;
    completed_count = 0u;
    round_robin_cursor = 0u;
    scheduler_initialized = true;
    return true;
}

bool atan_task_create(atan_task_entry_t entry, void *argument)
{
    if (!scheduler_initialized || entry == 0 ||
        task_count >= ATAN_SCHEDULER_MAX_TASKS) {
        return false;
    }

    void *stack = atan_memory_alloc(ATAN_TASK_STACK_SIZE, 16u);
    if (stack == 0) return false;

    struct atan_task *task = &tasks[task_count];
    uintptr_t stack_top = (uintptr_t)stack + ATAN_TASK_STACK_SIZE;
    stack_top &= ~(uintptr_t)0x0fu;

    for (size_t i = 0; i < 12u; ++i) task->context.x19_x30[i] = 0u;
    task->context.x19_x30[0] = (uintptr_t)task; /* x19 carries task pointer */
    task->context.x19_x30[11] = (uintptr_t)atan_task_bootstrap; /* x30 */
    task->context.sp = stack_top;
    task->entry = entry;
    task->argument = argument;
    task->state = TASK_READY;
    ++task_count;
    return true;
}

void atan_task_bootstrap_c(struct atan_task *task)
{
    if (task == 0 || task->entry == 0) {
        for (;;) __asm__ volatile("wfe");
    }

    task->entry(task->argument);
    task->state = TASK_DONE;
    ++completed_count;
    current_task = 0;
    atan_context_switch(&task->context, &scheduler_context);

    /* لا ينبغي أن تعود مهمة منتهية إلى التنفيذ. */
    for (;;) __asm__ volatile("wfe");
}

void atan_task_yield(void)
{
    struct atan_task *task = current_task;
    if (task == 0 || task->state != TASK_RUNNING) return;

    task->state = TASK_READY;
    current_task = 0;
    atan_context_switch(&task->context, &scheduler_context);
}

bool atan_scheduler_run(void)
{
    if (!scheduler_initialized) return false;

    while (completed_count < task_count) {
        struct atan_task *next = 0;
        for (size_t offset = 0; offset < task_count; ++offset) {
            size_t index = (round_robin_cursor + offset) % task_count;
            if (tasks[index].state == TASK_READY) {
                next = &tasks[index];
                round_robin_cursor = (index + 1u) % task_count;
                break;
            }
        }

        /* لا توجد مهمة جاهزة مع وجود مهام غير مكتملة: لا ندخل حلقة صامتة. */
        if (next == 0) return false;

        next->state = TASK_RUNNING;
        current_task = next;
        atan_context_switch(&scheduler_context, &next->context);
    }

    current_task = 0;
    return true;
}

size_t atan_scheduler_completed_count(void)
{
    return completed_count;
}

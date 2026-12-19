#include <ans/engine.h>
#include <assert.h>
#include <stdio.h>
#include <string.h>
int main(void)
{
    struct ans_machine machine = {0};
    const char payload[] = "ATAN aNS guest RAM";
    char recovered[sizeof(payload)] = {0};
    assert(ans_machine_start(&machine) == ANS_ERR_STATE);
    assert(ans_machine_init(&machine, 4096u) == ANS_OK);
    assert(machine.initialized && !machine.running && machine.ram_size == 4096u);
    assert(ans_guest_memory_write(&machine, 128u, payload, sizeof(payload)) == ANS_OK);
    assert(ans_guest_memory_read(&machine, 128u, recovered, sizeof(recovered)) == ANS_OK);
    assert(memcmp(payload, recovered, sizeof(payload)) == 0);
    assert(ans_guest_memory_read(&machine, 4090u, recovered, sizeof(recovered)) == ANS_ERR_RANGE);
    assert(ans_guest_memory_write(&machine, UINT64_MAX, payload, sizeof(payload)) == ANS_ERR_RANGE);
    assert(ans_guest_memory_read(&machine, 0u, NULL, 1u) == ANS_ERR_ARGUMENT);
    assert(ans_guest_memory_write(&machine, 0u, payload, 0u) == ANS_ERR_ARGUMENT);
    assert(ans_machine_start(&machine) == ANS_OK && machine.running);
    assert(ans_machine_start(&machine) == ANS_ERR_STATE);
    assert(ans_machine_stop(&machine) == ANS_OK && !machine.running);
    assert(ans_machine_stop(&machine) == ANS_ERR_STATE);
    ans_machine_destroy(&machine);
    assert(!machine.initialized && machine.ram == NULL);
    assert(ans_guest_memory_read(&machine, 0u, recovered, sizeof(recovered)) == ANS_ERR_STATE);
    ans_machine_destroy(NULL);
    puts("PASS: aNS machine lifecycle and guest RAM bounds/read/write.");
    return 0;
}

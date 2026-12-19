#ifndef ANS_PL011_H
#define ANS_PL011_H

#include <ans/engine.h>

struct ans_pl011;
typedef void (*ans_uart_output_fn)(void *context, char character);

/* Attach a PL011-compatible UART model to the guest MMIO address map. */
enum ans_status ans_pl011_attach(struct ans_machine *machine,
                                 struct ans_pl011 *uart,
                                 uint64_t base,
                                 ans_uart_output_fn output,
                                 void *output_context);

struct ans_pl011 {
    uint32_t integer_baud_rate;
    uint32_t fractional_baud_rate;
    uint32_t line_control;
    uint32_t control;
    uint32_t interrupt_mask;
    uint32_t interrupt_clear;
    uint32_t dma_control;
    uint64_t transmitted_characters;
    ans_uart_output_fn output;
    void *output_context;
};

#endif

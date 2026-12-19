#include <ans/pl011.h>

#define PL011_DR       0x000u
#define PL011_RSR_ECR  0x004u
#define PL011_FR       0x018u
#define PL011_IBRD     0x024u
#define PL011_FBRD     0x028u
#define PL011_LCR_H    0x02cu
#define PL011_CR       0x030u
#define PL011_IFLS     0x034u
#define PL011_IMSC     0x038u
#define PL011_RIS      0x03cu
#define PL011_MIS      0x040u
#define PL011_ICR      0x044u
#define PL011_DMACR    0x048u
#define PL011_TXFE     (1u << 7)
#define PL011_RXFE     (1u << 4)

static enum ans_status pl011_read(void *context, uint64_t offset,
                                  size_t width, uint64_t *value)
{
    const struct ans_pl011 *uart = (const struct ans_pl011 *)context;
    uint32_t result;

    if (uart == NULL || value == NULL || width != 4u || (offset & 3u) != 0u)
        return ANS_ERR_ARGUMENT;
    switch ((uint32_t)offset) {
    case PL011_DR: result = 0u; break; /* no guest RX source is attached yet */
    case PL011_RSR_ECR: result = 0u; break;
    case PL011_FR: result = PL011_TXFE | PL011_RXFE; break;
    case PL011_IBRD: result = uart->integer_baud_rate; break;
    case PL011_FBRD: result = uart->fractional_baud_rate; break;
    case PL011_LCR_H: result = uart->line_control; break;
    case PL011_CR: result = uart->control; break;
    case PL011_IFLS: result = 0u; break;
    case PL011_IMSC: result = uart->interrupt_mask; break;
    case PL011_RIS:
    case PL011_MIS: result = 0u; break; /* no RX or interrupt controller yet */
    case PL011_ICR: result = 0u; break;
    case PL011_DMACR: result = uart->dma_control; break;
    default: return ANS_ERR_RANGE;
    }
    *value = result;
    return ANS_OK;
}

static enum ans_status pl011_write(void *context, uint64_t offset,
                                   size_t width, uint64_t value)
{
    struct ans_pl011 *uart = (struct ans_pl011 *)context;
    uint32_t word = (uint32_t)value;

    if (uart == NULL || width != 4u || (offset & 3u) != 0u)
        return ANS_ERR_ARGUMENT;
    switch ((uint32_t)offset) {
    case PL011_DR:
        if (uart->output != NULL) uart->output(uart->output_context, (char)(word & 0xffu));
        ++uart->transmitted_characters;
        return ANS_OK;
    case PL011_RSR_ECR:
    case PL011_ICR:
        return ANS_OK; /* write-to-clear */
    case PL011_IBRD:
        if (word > 0xffffu) return ANS_ERR_RANGE;
        uart->integer_baud_rate = word;
        return ANS_OK;
    case PL011_FBRD:
        if (word > 63u) return ANS_ERR_RANGE;
        uart->fractional_baud_rate = word;
        return ANS_OK;
    case PL011_LCR_H:
        uart->line_control = word;
        return ANS_OK;
    case PL011_CR:
        uart->control = word;
        return ANS_OK;
    case PL011_IMSC:
        uart->interrupt_mask = word & 0x7ffu;
        return ANS_OK;
    case PL011_DMACR:
        uart->dma_control = word & 7u;
        return ANS_OK;
    case PL011_IFLS:
        return ANS_OK;
    default:
        return ANS_ERR_RANGE;
    }
}

enum ans_status ans_pl011_attach(struct ans_machine *machine,
                                 struct ans_pl011 *uart,
                                 uint64_t base,
                                 ans_uart_output_fn output,
                                 void *output_context)
{
    enum ans_status status;
    if (machine == NULL || uart == NULL) return ANS_ERR_ARGUMENT;
    if (!machine->initialized || machine->running) return ANS_ERR_STATE;
    *uart = (struct ans_pl011){0};
    uart->output = output;
    uart->output_context = output_context;
    status = ans_machine_map_mmio(machine, base, 0x1000u,
                                  pl011_read, pl011_write, uart);
    return status;
}

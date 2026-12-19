CROSS ?= aarch64-linux-gnu-
CC := $(CROSS)gcc
HOST_CC ?= cc
CFLAGS := -ffreestanding -fno-stack-protector -fno-pic -fno-pie -fno-builtin -fno-unwind-tables -mgeneral-regs-only -O2 -Wall -Wextra -Werror -Ikernel/include
HOST_CFLAGS := -std=c11 -O2 -Wall -Wextra -Werror -pedantic -Ikernel/include
ASFLAGS := -ffreestanding
BUILD := build
OBJS := $(BUILD)/boot.o $(BUILD)/vectors.o $(BUILD)/main.o $(BUILD)/memory.o $(BUILD)/scheduler.o $(BUILD)/context.o $(BUILD)/block_device.o $(BUILD)/ram_block_device.o $(BUILD)/atanfs.o $(BUILD)/virtio_blk.o
STORAGE_SOURCES := kernel/storage/block_device.c kernel/storage/ram_block_device.c kernel/storage/atanfs.c
.PHONY: all clean test-storage test-ans
all: $(BUILD)/atan-kernel.elf
$(BUILD):
	mkdir -p $(BUILD)
$(BUILD)/boot.o: kernel/arch/aarch64/boot.S | $(BUILD)
	$(CC) $(ASFLAGS) -c $< -o $@
$(BUILD)/vectors.o: kernel/arch/aarch64/vectors.S | $(BUILD)
	$(CC) $(ASFLAGS) -c $< -o $@
$(BUILD)/main.o: kernel/core/main.c kernel/include/atan/memory.h kernel/include/atan/scheduler.h kernel/include/atan/atanfs.h kernel/include/atan/virtio_blk.h | $(BUILD)
	$(CC) $(CFLAGS) -c $< -o $@
$(BUILD)/memory.o: kernel/core/memory.c kernel/include/atan/memory.h | $(BUILD)
	$(CC) $(CFLAGS) -c $< -o $@
$(BUILD)/scheduler.o: kernel/core/scheduler.c kernel/include/atan/scheduler.h kernel/include/atan/context.h kernel/include/atan/memory.h | $(BUILD)
	$(CC) $(CFLAGS) -c $< -o $@
$(BUILD)/context.o: kernel/arch/aarch64/context.S kernel/include/atan/context.h | $(BUILD)
	$(CC) $(ASFLAGS) -c $< -o $@
$(BUILD)/block_device.o: kernel/storage/block_device.c kernel/include/atan/block_device.h | $(BUILD)
	$(CC) $(CFLAGS) -c $< -o $@
$(BUILD)/ram_block_device.o: kernel/storage/ram_block_device.c kernel/include/atan/ram_block_device.h | $(BUILD)
	$(CC) $(CFLAGS) -c $< -o $@
$(BUILD)/atanfs.o: kernel/storage/atanfs.c kernel/include/atan/atanfs.h | $(BUILD)
	$(CC) $(CFLAGS) -c $< -o $@
$(BUILD)/virtio_blk.o: kernel/drivers/virtio_blk.c kernel/include/atan/virtio_blk.h kernel/include/atan/block_device.h | $(BUILD)
	$(CC) $(CFLAGS) -c $< -o $@
$(BUILD)/atan-kernel.elf: $(OBJS) kernel/arch/aarch64/linker.ld
	$(CC) -nostdlib -no-pie -Wl,-T,kernel/arch/aarch64/linker.ld -Wl,--build-id=none -Wl,-Map,$(BUILD)/atan-kernel.map -o $@ $(OBJS)
$(BUILD)/test-storage: tests/test_storage.c $(STORAGE_SOURCES) | $(BUILD)
	$(HOST_CC) $(HOST_CFLAGS) $^ -o $@
test-storage: $(BUILD)/test-storage
	./$(BUILD)/test-storage
$(BUILD)/test-ans: aNS/tests/test_engine.c aNS/core/engine.c aNS/core/elf_loader.c aNS/core/pl011.c aNS/core/virtio_blk.c aNS/core/file_block_backend.c aNS/include/ans/engine.h aNS/include/ans/elf_loader.h aNS/include/ans/pl011.h aNS/include/ans/virtio_blk.h aNS/include/ans/file_block_backend.h | $(BUILD)
	$(HOST_CC) $(HOST_CFLAGS) -IaNS/include aNS/tests/test_engine.c aNS/core/engine.c aNS/core/elf_loader.c aNS/core/pl011.c aNS/core/virtio_blk.c aNS/core/file_block_backend.c -o $@
test-ans: $(BUILD)/test-ans
	./$(BUILD)/test-ans
clean:
	rm -rf $(BUILD)

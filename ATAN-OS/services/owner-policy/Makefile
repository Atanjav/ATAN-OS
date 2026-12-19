CC ?= cc
CFLAGS ?= -std=c11 -Wall -Wextra -Werror -pedantic -O2
BUILD := build
.PHONY: all test clean
all: test
$(BUILD):
	mkdir -p $(BUILD)
$(BUILD)/test_owner_policy: owner_policy.c tests/test_owner_policy.c owner_policy.h | $(BUILD)
	$(CC) $(CFLAGS) -I. owner_policy.c tests/test_owner_policy.c -o $@
$(BUILD)/test_owner_bootstrap: owner_bootstrap.c tests/test_owner_bootstrap.c owner_bootstrap.h | $(BUILD)
	$(CC) $(CFLAGS) -I. owner_bootstrap.c tests/test_owner_bootstrap.c -o $@
$(BUILD)/test_owner_auth: owner_auth.c tests/test_owner_auth.c owner_auth.h owner_policy.h | $(BUILD)
	$(CC) $(CFLAGS) -I. owner_auth.c tests/test_owner_auth.c -o $@
$(BUILD)/test_owner_store_posix: owner_store_posix.c tests/test_owner_store_posix.c owner_store_posix.h owner_bootstrap.h | $(BUILD)
	$(CC) $(CFLAGS) -I. owner_store_posix.c tests/test_owner_store_posix.c -o $@
test: $(BUILD)/test_owner_policy $(BUILD)/test_owner_bootstrap $(BUILD)/test_owner_auth $(BUILD)/test_owner_store_posix
	./$(BUILD)/test_owner_policy
	./$(BUILD)/test_owner_bootstrap
	./$(BUILD)/test_owner_auth
	./$(BUILD)/test_owner_store_posix
clean:
	rm -rf $(BUILD)

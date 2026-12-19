CC ?= cc
CFLAGS ?= -std=c11 -Wall -Wextra -Werror -pedantic -O2
LDLIBS := -lcrypto
BUILD := build

.PHONY: all test clean
all: test

$(BUILD):
	mkdir -p $(BUILD)

$(BUILD)/test_update_policy: update_policy.c test_update_policy.c update_policy.h | $(BUILD)
	$(CC) $(CFLAGS) -I. update_policy.c test_update_policy.c -o $@

$(BUILD)/test_openssl_verifier: update_policy.c openssl_verifier.c test_openssl_verifier.c update_policy.h openssl_verifier.h | $(BUILD)
	$(CC) $(CFLAGS) -I. update_policy.c openssl_verifier.c test_openssl_verifier.c $(LDLIBS) -o $@

test: $(BUILD)/test_update_policy $(BUILD)/test_openssl_verifier
	./$(BUILD)/test_update_policy
	./$(BUILD)/test_openssl_verifier

clean:
	rm -rf $(BUILD)

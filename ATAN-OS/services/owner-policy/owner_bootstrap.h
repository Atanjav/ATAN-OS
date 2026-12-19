#ifndef ATAN_OWNER_BOOTSTRAP_H
#define ATAN_OWNER_BOOTSTRAP_H
#include <stdint.h>
#ifdef __cplusplus
extern "C" {
#endif
#define ATAN_OWNER_DISPLAY_NAME_UTF8 "\xD8\xA3\xD8\xAA\xD8\xA7\xD9\x86"
typedef enum { ATAN_BOOTSTRAP_OK=0, ATAN_BOOTSTRAP_ALREADY_PROVISIONED=1, ATAN_BOOTSTRAP_NOT_AUTHORIZED=2, ATAN_BOOTSTRAP_INVALID_INPUT=3, ATAN_BOOTSTRAP_STORAGE_ERROR=4 } atan_bootstrap_result_t;
typedef struct {
 int (*verify_setup_token)(const uint8_t *token, uint32_t token_size);
 void *storage_context;
 int (*create_owner_if_absent)(void *context, const char *display_name_utf8, uint64_t credential_handle, uint64_t *owner_id_out);
} atan_owner_bootstrap_ops_t;
atan_bootstrap_result_t atan_owner_create_first(const atan_owner_bootstrap_ops_t *ops, const uint8_t *setup_token, uint32_t setup_token_size, uint64_t credential_handle, uint64_t *owner_id_out);
#ifdef __cplusplus
}
#endif
#endif

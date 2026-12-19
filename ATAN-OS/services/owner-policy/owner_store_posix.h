#ifndef ATAN_OWNER_STORE_POSIX_H
#define ATAN_OWNER_STORE_POSIX_H
#include "owner_bootstrap.h"
#ifdef __cplusplus
extern "C" {
#endif
typedef struct { const char *record_path; } atan_owner_posix_store_t;
int atan_owner_posix_create_if_absent(void *context,const char *display_name_utf8,uint64_t credential_handle,uint64_t *owner_id_out);
int atan_owner_posix_load(const atan_owner_posix_store_t *store,uint64_t *owner_id_out,uint64_t *credential_handle_out);
#ifdef __cplusplus
}
#endif
#endif

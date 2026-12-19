#include "owner_bootstrap.h"
atan_bootstrap_result_t atan_owner_create_first(const atan_owner_bootstrap_ops_t *ops, const uint8_t *setup_token, uint32_t setup_token_size, uint64_t credential_handle, uint64_t *owner_id_out)
{
 uint64_t created_id=0u;
 if (ops==0 || ops->verify_setup_token==0 || ops->create_owner_if_absent==0 || setup_token==0 || setup_token_size==0u || credential_handle==0u || owner_id_out==0) return ATAN_BOOTSTRAP_INVALID_INPUT;
 *owner_id_out=0u;
 if (ops->verify_setup_token(setup_token,setup_token_size)!=1) return ATAN_BOOTSTRAP_NOT_AUTHORIZED;
 if (ops->create_owner_if_absent(ops->storage_context,ATAN_OWNER_DISPLAY_NAME_UTF8,credential_handle,&created_id)!=1) return ATAN_BOOTSTRAP_ALREADY_PROVISIONED;
 if (created_id==0u) return ATAN_BOOTSTRAP_STORAGE_ERROR;
 *owner_id_out=created_id;
 return ATAN_BOOTSTRAP_OK;
}

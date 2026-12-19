#ifndef ATAN_OWNER_POLICY_H
#define ATAN_OWNER_POLICY_H

#include <stdint.h>

#ifdef __cplusplus
extern "C" {
#endif

/* These values describe an identity already authenticated by a trusted
 * identity service. They are not credentials and must never come from UI
 * input, a network request, or an untrusted process. */
typedef enum {
    ATAN_PRINCIPAL_INVALID = 0,
    ATAN_PRINCIPAL_OWNER = 1,
    ATAN_PRINCIPAL_STANDARD_USER = 2,
    ATAN_PRINCIPAL_SYSTEM_SERVICE = 3
} atan_principal_kind_t;

typedef enum {
    ATAN_ACTION_VIEW_OWNER_PANEL = 1,
    ATAN_ACTION_READ_PRIVATE_STATUS = 2,
    ATAN_ACTION_CHANGE_SYSTEM_SETTINGS = 3,
    ATAN_ACTION_INSTALL_SYSTEM_UPDATE = 4,
    ATAN_ACTION_VIEW_PUBLIC_STATUS = 5
} atan_action_t;

typedef struct {
    uint64_t subject_id;
    atan_principal_kind_t kind;
    uint8_t authenticated;
} atan_principal_t;

/* Deny by default. Owner-only actions require a valid authenticated owner.
 * Public status is readable by authenticated principals only. */
int atan_owner_policy_allows(const atan_principal_t *principal,
                             atan_action_t action);

#ifdef __cplusplus
}
#endif

#endif

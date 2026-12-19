#include "owner_policy.h"

int atan_owner_policy_allows(const atan_principal_t *principal,
                             atan_action_t action)
{
    if (principal == 0 || principal->authenticated != 1u ||
        principal->subject_id == 0u) {
        return 0;
    }

    switch (action) {
    case ATAN_ACTION_VIEW_PUBLIC_STATUS:
        return 1;

    case ATAN_ACTION_VIEW_OWNER_PANEL:
    case ATAN_ACTION_READ_PRIVATE_STATUS:
    case ATAN_ACTION_CHANGE_SYSTEM_SETTINGS:
    case ATAN_ACTION_INSTALL_SYSTEM_UPDATE:
        return principal->kind == ATAN_PRINCIPAL_OWNER;

    default:
        return 0;
    }
}

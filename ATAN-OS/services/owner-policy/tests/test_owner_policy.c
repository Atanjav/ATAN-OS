#include <assert.h>
#include <stdio.h>
#include "owner_policy.h"

int main(void)
{
    const atan_principal_t owner = { 1u, ATAN_PRINCIPAL_OWNER, 1u };
    const atan_principal_t user = { 2u, ATAN_PRINCIPAL_STANDARD_USER, 1u };
    const atan_principal_t service = { 3u, ATAN_PRINCIPAL_SYSTEM_SERVICE, 1u };
    const atan_principal_t unauthenticated = { 1u, ATAN_PRINCIPAL_OWNER, 0u };
    const atan_principal_t zero_id = { 0u, ATAN_PRINCIPAL_OWNER, 1u };

    assert(atan_owner_policy_allows(&owner, ATAN_ACTION_VIEW_OWNER_PANEL));
    assert(atan_owner_policy_allows(&owner, ATAN_ACTION_READ_PRIVATE_STATUS));
    assert(atan_owner_policy_allows(&owner, ATAN_ACTION_CHANGE_SYSTEM_SETTINGS));
    assert(atan_owner_policy_allows(&owner, ATAN_ACTION_INSTALL_SYSTEM_UPDATE));

    assert(!atan_owner_policy_allows(&user, ATAN_ACTION_VIEW_OWNER_PANEL));
    assert(!atan_owner_policy_allows(&user, ATAN_ACTION_READ_PRIVATE_STATUS));
    assert(!atan_owner_policy_allows(&user, ATAN_ACTION_CHANGE_SYSTEM_SETTINGS));
    assert(!atan_owner_policy_allows(&user, ATAN_ACTION_INSTALL_SYSTEM_UPDATE));

    assert(!atan_owner_policy_allows(&service, ATAN_ACTION_VIEW_OWNER_PANEL));
    assert(atan_owner_policy_allows(&user, ATAN_ACTION_VIEW_PUBLIC_STATUS));
    assert(!atan_owner_policy_allows(&unauthenticated, ATAN_ACTION_VIEW_OWNER_PANEL));
    assert(!atan_owner_policy_allows(&zero_id, ATAN_ACTION_VIEW_OWNER_PANEL));
    assert(!atan_owner_policy_allows(0, ATAN_ACTION_VIEW_OWNER_PANEL));
    assert(!atan_owner_policy_allows(&owner, (atan_action_t)999));

    puts("PASS: owner-only policy tests");
    return 0;
}

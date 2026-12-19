#include "owner_auth.h"

#include <assert.h>
#include <stdint.h>
#include <stdio.h>

static int fingerprint_ok(const uint8_t *challenge, uint32_t size)
{
    return challenge != 0 && size == 4u && challenge[0] == 0x41u;
}

static int voiceprint_ok(const uint8_t *challenge, uint32_t size)
{
    return challenge != 0 && size == 4u && challenge[0] == 0x41u;
}

static int biometric_rejected(const uint8_t *challenge, uint32_t size)
{
    (void)challenge;
    (void)size;
    return 0;
}

int main(void)
{
    const uint8_t challenge[4] = {0x41u, 0x54u, 0x41u, 0x4Eu};
    atan_principal_t principal = {99u, ATAN_PRINCIPAL_OWNER, 1u};
    atan_biometric_ops_t ops = {fingerprint_ok, voiceprint_ok};

    assert(atan_owner_authenticate_biometric(
        7u, ATAN_AUTH_METHOD_FINGERPRINT, challenge, sizeof(challenge),
        &ops, &principal) == 1);
    assert(principal.subject_id == 7u);
    assert(principal.kind == ATAN_PRINCIPAL_OWNER);
    assert(principal.authenticated == 1u);

    assert(atan_owner_authenticate_biometric(
        7u, ATAN_AUTH_METHOD_VOICEPRINT, challenge, sizeof(challenge),
        &ops, &principal) == 1);
    assert(principal.subject_id == 7u);

    ops.verify_fingerprint = biometric_rejected;
    assert(atan_owner_authenticate_biometric(
        7u, ATAN_AUTH_METHOD_FINGERPRINT, challenge, sizeof(challenge),
        &ops, &principal) == 0);
    assert(principal.authenticated == 0u);
    assert(principal.kind == ATAN_PRINCIPAL_INVALID);

    assert(atan_owner_authenticate_biometric(
        7u, ATAN_AUTH_METHOD_NONE, challenge, sizeof(challenge),
        &ops, &principal) == 0);
    assert(principal.authenticated == 0u);

    assert(atan_owner_authenticate_biometric(
        0u, ATAN_AUTH_METHOD_VOICEPRINT, challenge, sizeof(challenge),
        &ops, &principal) == 0);
    assert(principal.authenticated == 0u);

    puts("owner biometric authentication tests: PASS");
    return 0;
}

#include "owner_auth.h"

int atan_owner_authenticate_biometric(
    uint64_t provisioned_owner_id,
    atan_auth_method_t method,
    const uint8_t *challenge,
    uint32_t challenge_size,
    const atan_biometric_ops_t *ops,
    atan_principal_t *principal_out)
{
    int verified = 0;

    if (principal_out == 0) {
        return 0;
    }

    principal_out->subject_id = 0u;
    principal_out->kind = ATAN_PRINCIPAL_INVALID;
    principal_out->authenticated = 0u;

    if (provisioned_owner_id == 0u || challenge == 0 ||
        challenge_size == 0u || ops == 0) {
        return 0;
    }

    switch (method) {
    case ATAN_AUTH_METHOD_FINGERPRINT:
        if (ops->verify_fingerprint != 0) {
            verified = ops->verify_fingerprint(challenge, challenge_size);
        }
        break;

    case ATAN_AUTH_METHOD_VOICEPRINT:
        if (ops->verify_voiceprint != 0) {
            verified = ops->verify_voiceprint(challenge, challenge_size);
        }
        break;

    default:
        return 0;
    }

    if (verified != 1) {
        return 0;
    }

    principal_out->subject_id = provisioned_owner_id;
    principal_out->kind = ATAN_PRINCIPAL_OWNER;
    principal_out->authenticated = 1u;
    return 1;
}

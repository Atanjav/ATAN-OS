#include "update_policy.h"

#include <string.h>

static uint64_t read_be64(const uint8_t *p)
{
    uint64_t value = 0U;
    size_t i;
    for (i = 0U; i < 8U; ++i) {
        value = (value << 8U) | (uint64_t)p[i];
    }
    return value;
}

atan_update_result_t atan_update_validate(
    const uint8_t *signed_payload, size_t signed_payload_size,
    const uint8_t *signature, size_t signature_size,
    const uint8_t *artifact, size_t artifact_size,
    uint64_t installed_version,
    uint64_t installed_security_epoch,
    const atan_update_verifiers_t *verifiers)
{
    uint64_t version;
    uint64_t security_epoch;
    uint64_t declared_size;

    if (signed_payload == NULL ||
        signed_payload_size != ATAN_UPDATE_MANIFEST_SIZE ||
        signature == NULL || signature_size != ATAN_UPDATE_SIGNATURE_SIZE ||
        artifact == NULL || artifact_size == 0U ||
        verifiers == NULL || verifiers->verify_signature == NULL ||
        verifiers->verify_sha256 == NULL) {
        return ATAN_UPDATE_INVALID_ARGUMENT;
    }

    if (verifiers->verify_signature(
            verifiers->context, signed_payload, signed_payload_size,
            signature, signature_size) != 1) {
        return ATAN_UPDATE_BAD_SIGNATURE;
    }

    if (memcmp(signed_payload, "ATUP", 4U) != 0 ||
        signed_payload[4] != 1U ||
        signed_payload[6] != 0U || signed_payload[7] != 0U) {
        return ATAN_UPDATE_BAD_MANIFEST;
    }

    if (signed_payload[5] != 1U) {
        return ATAN_UPDATE_WRONG_ARCHITECTURE;
    }

    version = read_be64(&signed_payload[8]);
    security_epoch = read_be64(&signed_payload[16]);
    declared_size = read_be64(&signed_payload[24]);

    if (version <= installed_version) {
        return ATAN_UPDATE_NOT_NEWER;
    }

    if (security_epoch < installed_security_epoch) {
        return ATAN_UPDATE_SECURITY_ROLLBACK;
    }

    if (declared_size != (uint64_t)artifact_size) {
        return ATAN_UPDATE_SIZE_MISMATCH;
    }

    if (verifiers->verify_sha256(
            verifiers->context, artifact, artifact_size,
            &signed_payload[32]) != 1) {
        return ATAN_UPDATE_BAD_DIGEST;
    }

    return ATAN_UPDATE_ACCEPT;
}

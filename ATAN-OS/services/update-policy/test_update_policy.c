#include "update_policy.h"

#include <assert.h>
#include <stdio.h>
#include <string.h>

static int signature_ok = 1;
static int digest_ok = 1;

static int mock_signature(void *context, const uint8_t *payload,
                          size_t payload_size, const uint8_t *signature,
                          size_t signature_size)
{
    (void)context;
    return signature_ok && payload_size == ATAN_UPDATE_MANIFEST_SIZE &&
           memcmp(payload, "ATUP", 4U) == 0 &&
           signature_size == ATAN_UPDATE_SIGNATURE_SIZE &&
           signature[0] == 0x5AU;
}

static int mock_sha256(void *context, const uint8_t *artifact,
                       size_t artifact_size, const uint8_t expected[32])
{
    size_t i;
    (void)context;
    if (!digest_ok || artifact_size != 5U ||
        memcmp(artifact, "image", 5U) != 0) {
        return 0;
    }
    for (i = 0U; i < 32U; ++i) {
        if (expected[i] != 0xA5U) return 0;
    }
    return 1;
}

static void put_be64(uint8_t *p, uint64_t value)
{
    size_t i;
    for (i = 0U; i < 8U; ++i) {
        p[7U - i] = (uint8_t)(value & 0xFFU);
        value >>= 8U;
    }
}

int main(void)
{
    uint8_t payload[ATAN_UPDATE_MANIFEST_SIZE] = {0};
    uint8_t signature[ATAN_UPDATE_SIGNATURE_SIZE] = {0};
    static const uint8_t artifact[] = "image";
    const atan_update_verifiers_t verifiers = {
        NULL, mock_signature, mock_sha256
    };

    memcpy(payload, "ATUP", 4U);
    payload[4] = 1U;
    payload[5] = 1U;
    put_be64(&payload[8], 2U);
    put_be64(&payload[16], 4U);
    put_be64(&payload[24], 5U);
    memset(&payload[32], 0xA5, 32U);
    signature[0] = 0x5AU;

    assert(atan_update_validate(payload, sizeof(payload), signature,
        sizeof(signature), artifact, sizeof(artifact)-1U, 1U, 4U,
        &verifiers) == ATAN_UPDATE_ACCEPT);

    signature_ok = 0;
    assert(atan_update_validate(payload, sizeof(payload), signature,
        sizeof(signature), artifact, sizeof(artifact)-1U, 1U, 4U,
        &verifiers) == ATAN_UPDATE_BAD_SIGNATURE);
    signature_ok = 1;

    payload[5] = 2U;
    assert(atan_update_validate(payload, sizeof(payload), signature,
        sizeof(signature), artifact, sizeof(artifact)-1U, 1U, 4U,
        &verifiers) == ATAN_UPDATE_WRONG_ARCHITECTURE);
    payload[5] = 1U;

    assert(atan_update_validate(payload, sizeof(payload), signature,
        sizeof(signature), artifact, sizeof(artifact)-1U, 2U, 4U,
        &verifiers) == ATAN_UPDATE_NOT_NEWER);
    assert(atan_update_validate(payload, sizeof(payload), signature,
        sizeof(signature), artifact, sizeof(artifact)-1U, 1U, 5U,
        &verifiers) == ATAN_UPDATE_SECURITY_ROLLBACK);
    assert(atan_update_validate(payload, sizeof(payload), signature,
        sizeof(signature), artifact, 4U, 1U, 4U,
        &verifiers) == ATAN_UPDATE_SIZE_MISMATCH);

    digest_ok = 0;
    assert(atan_update_validate(payload, sizeof(payload), signature,
        sizeof(signature), artifact, sizeof(artifact)-1U, 1U, 4U,
        &verifiers) == ATAN_UPDATE_BAD_DIGEST);
    digest_ok = 1;

    payload[6] = 1U;
    assert(atan_update_validate(payload, sizeof(payload), signature,
        sizeof(signature), artifact, sizeof(artifact)-1U, 1U, 4U,
        &verifiers) == ATAN_UPDATE_BAD_MANIFEST);
    assert(atan_update_validate(NULL, sizeof(payload), signature,
        sizeof(signature), artifact, sizeof(artifact)-1U, 1U, 4U,
        &verifiers) == ATAN_UPDATE_INVALID_ARGUMENT);

    puts("ATAN update manifest policy tests: PASS");
    return 0;
}

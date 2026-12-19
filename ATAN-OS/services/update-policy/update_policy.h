#ifndef ATAN_UPDATE_POLICY_H
#define ATAN_UPDATE_POLICY_H

#include <stddef.h>
#include <stdint.h>

#define ATAN_UPDATE_MANIFEST_SIZE 64U
#define ATAN_UPDATE_SIGNATURE_SIZE 64U

typedef enum {
    ATAN_UPDATE_ACCEPT = 0,
    ATAN_UPDATE_INVALID_ARGUMENT,
    ATAN_UPDATE_BAD_SIGNATURE,
    ATAN_UPDATE_BAD_MANIFEST,
    ATAN_UPDATE_WRONG_ARCHITECTURE,
    ATAN_UPDATE_NOT_NEWER,
    ATAN_UPDATE_SECURITY_ROLLBACK,
    ATAN_UPDATE_SIZE_MISMATCH,
    ATAN_UPDATE_BAD_DIGEST
} atan_update_result_t;

typedef int (*atan_update_signature_verify_fn)(
    void *context, const uint8_t *payload, size_t payload_size,
    const uint8_t *signature, size_t signature_size);

typedef int (*atan_update_sha256_verify_fn)(
    void *context, const uint8_t *artifact, size_t artifact_size,
    const uint8_t expected_sha256[32]);

typedef struct {
    void *context;
    atan_update_signature_verify_fn verify_signature;
    atan_update_sha256_verify_fn verify_sha256;
} atan_update_verifiers_t;

/* Canonical signed wire format (all integers big-endian):
 * 0..3 magic "ATUP"; 4 format=1; 5 architecture=1 (AArch64);
 * 6..7 reserved zero; 8..15 version; 16..23 security epoch;
 * 24..31 artifact size; 32..63 SHA-256.
 * All policy fields are parsed from the verified signed bytes. No caller-
 * supplied parsed fields can diverge from the signed metadata. */
atan_update_result_t atan_update_validate(
    const uint8_t *signed_payload, size_t signed_payload_size,
    const uint8_t *signature, size_t signature_size,
    const uint8_t *artifact, size_t artifact_size,
    uint64_t installed_version,
    uint64_t installed_security_epoch,
    const atan_update_verifiers_t *verifiers);

#endif

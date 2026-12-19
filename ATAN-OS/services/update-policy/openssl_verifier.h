#ifndef ATAN_OPENSSL_VERIFIER_H
#define ATAN_OPENSSL_VERIFIER_H

#include "update_policy.h"

#define ATAN_ED25519_PUBLIC_KEY_SIZE 32U

typedef struct {
    uint8_t public_key[ATAN_ED25519_PUBLIC_KEY_SIZE];
} atan_openssl_verifier_t;

/* Host/reference implementation using OpenSSL 3 EVP.
 * The public key must be provisioned by a trusted system image, never fetched
 * from the update server or supplied by the Control Center UI. */
int atan_openssl_verify_ed25519(
    void *context, const uint8_t *payload, size_t payload_size,
    const uint8_t *signature, size_t signature_size);

int atan_openssl_verify_sha256(
    void *context, const uint8_t *artifact, size_t artifact_size,
    const uint8_t expected_sha256[32]);

#endif

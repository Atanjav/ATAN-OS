#include "openssl_verifier.h"

#include <openssl/crypto.h>
#include <openssl/evp.h>

int atan_openssl_verify_ed25519(
    void *context, const uint8_t *payload, size_t payload_size,
    const uint8_t *signature, size_t signature_size)
{
    atan_openssl_verifier_t *verifier = (atan_openssl_verifier_t *)context;
    EVP_PKEY *key = NULL;
    EVP_MD_CTX *md_ctx = NULL;
    int result = 0;

    if (verifier == NULL || payload == NULL || payload_size == 0U ||
        signature == NULL || signature_size != 64U) {
        return 0;
    }

    key = EVP_PKEY_new_raw_public_key(
        EVP_PKEY_ED25519, NULL, verifier->public_key,
        sizeof(verifier->public_key));
    if (key == NULL) {
        goto cleanup;
    }

    md_ctx = EVP_MD_CTX_new();
    if (md_ctx == NULL) {
        goto cleanup;
    }

    if (EVP_DigestVerifyInit(md_ctx, NULL, NULL, NULL, key) != 1) {
        goto cleanup;
    }

    result = EVP_DigestVerify(
        md_ctx, signature, signature_size, payload, payload_size) == 1;

cleanup:
    EVP_MD_CTX_free(md_ctx);
    EVP_PKEY_free(key);
    return result;
}

int atan_openssl_verify_sha256(
    void *context, const uint8_t *artifact, size_t artifact_size,
    const uint8_t expected_sha256[32])
{
    uint8_t actual[EVP_MAX_MD_SIZE];
    unsigned int actual_size = 0U;
    (void)context;

    if (artifact == NULL || artifact_size == 0U || expected_sha256 == NULL) {
        return 0;
    }

    if (EVP_Digest(artifact, artifact_size, actual, &actual_size,
                   EVP_sha256(), NULL) != 1 || actual_size != 32U) {
        return 0;
    }

    return CRYPTO_memcmp(actual, expected_sha256, 32U) == 0;
}

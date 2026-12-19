#include "openssl_verifier.h"

#include <assert.h>
#include <openssl/crypto.h>
#include <openssl/evp.h>
#include <stdio.h>
#include <string.h>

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
    static const uint8_t artifact[] = "ATAN OS signed update test artifact";
    uint8_t signature[ATAN_UPDATE_SIGNATURE_SIZE];
    size_t signature_size = sizeof(signature);
    uint8_t digest[32];
    unsigned int digest_size = 0U;
    EVP_PKEY_CTX *keygen = NULL;
    EVP_PKEY *key = NULL;
    EVP_MD_CTX *sign_ctx = NULL;
    uint8_t private_key[32];
    size_t private_key_size = sizeof(private_key);
    size_t public_key_size = 32U;
    atan_openssl_verifier_t verifier;
    atan_update_verifiers_t callbacks;
    atan_update_result_t result;

    memcpy(payload, "ATUP", 4U);
    payload[4] = 1U;
    payload[5] = 1U;
    put_be64(&payload[8], 2U);
    put_be64(&payload[16], 4U);
    put_be64(&payload[24], sizeof(artifact)-1U);
    assert(EVP_Digest(artifact, sizeof(artifact)-1U, digest,
                      &digest_size, EVP_sha256(), NULL) == 1);
    assert(digest_size == sizeof(digest));
    memcpy(&payload[32], digest, sizeof(digest));

    keygen = EVP_PKEY_CTX_new_id(EVP_PKEY_ED25519, NULL);
    assert(keygen != NULL);
    assert(EVP_PKEY_keygen_init(keygen) == 1);
    assert(EVP_PKEY_keygen(keygen, &key) == 1);
    assert(EVP_PKEY_get_raw_public_key(key, verifier.public_key,
                                       &public_key_size) == 1);
    assert(public_key_size == sizeof(verifier.public_key));
    assert(EVP_PKEY_get_raw_private_key(key, private_key,
                                        &private_key_size) == 1);

    sign_ctx = EVP_MD_CTX_new();
    assert(sign_ctx != NULL);
    assert(EVP_DigestSignInit(sign_ctx, NULL, NULL, NULL, key) == 1);
    assert(EVP_DigestSign(sign_ctx, signature, &signature_size,
                          payload, sizeof(payload)) == 1);
    assert(signature_size == sizeof(signature));

    callbacks.context = &verifier;
    callbacks.verify_signature = atan_openssl_verify_ed25519;
    callbacks.verify_sha256 = atan_openssl_verify_sha256;

    result = atan_update_validate(payload, sizeof(payload), signature,
        sizeof(signature), artifact, sizeof(artifact)-1U, 1U, 4U,
        &callbacks);
    assert(result == ATAN_UPDATE_ACCEPT);

    signature[0] ^= 0x01U;
    assert(atan_update_validate(payload, sizeof(payload), signature,
        sizeof(signature), artifact, sizeof(artifact)-1U, 1U, 4U,
        &callbacks) == ATAN_UPDATE_BAD_SIGNATURE);
    signature[0] ^= 0x01U;

    {
        static const uint8_t altered[] =
            "XTAN OS signed update test artifact";
        assert(sizeof(altered) == sizeof(artifact));
        assert(atan_update_validate(payload, sizeof(payload), signature,
            sizeof(signature), altered, sizeof(altered)-1U, 1U, 4U,
            &callbacks) == ATAN_UPDATE_BAD_DIGEST);
    }

    EVP_MD_CTX_free(sign_ctx);
    EVP_PKEY_free(key);
    EVP_PKEY_CTX_free(keygen);
    OPENSSL_cleanse(private_key, sizeof(private_key));
    puts("ATAN OpenSSL Ed25519/SHA-256 tests: PASS");
    return 0;
}

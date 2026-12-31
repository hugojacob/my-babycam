/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data.security

import com.babycam.core.data.db.CameraCredentialDao
import com.babycam.core.data.db.CameraCredentialEntity
import com.babycam.core.model.CredentialReadResult
import com.babycam.core.model.CredentialVault
import java.security.GeneralSecurityException
import java.security.InvalidAlgorithmParameterException
import java.security.KeyStoreException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

class AndroidKeystoreCredentialVault(
    private val credentialDao: CameraCredentialDao,
    private val keyAlias: String = DEFAULT_KEY_ALIAS,
    private val keyStoreProvider: KeyStoreProvider = AndroidKeyStoreProvider(),
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO
) : CredentialVault {

    private val keyMutex = Mutex()

    override suspend fun savePassword(cameraId: String, plainPassword: String) =
        withContext(ioDispatcher) {
            require(cameraId.isNotBlank()) { "cameraId must not be blank" }

            val encryptedEntity = keyMutex.withLock {
                val key = getOrCreateValidKey()
                try {
                    encryptWithKey(cameraId, plainPassword, key)
                } catch (_: GeneralSecurityException) {
                    // Regenerate master key if existing Keystore key became invalidated/corrupted
                    runCatching { keyStoreProvider.deleteKey(keyAlias) }
                    val freshKey = keyStoreProvider.generateSecretKey(keyAlias)
                    encryptWithKey(cameraId, plainPassword, freshKey)
                }
            }
            credentialDao.upsert(encryptedEntity)
        }

    override suspend fun readPassword(cameraId: String): CredentialReadResult =
        withContext(ioDispatcher) {
            val entity = credentialDao.getByCameraId(cameraId) ?: return@withContext CredentialReadResult.Missing

            try {
                val key = keyStoreProvider.getSecretKey(keyAlias)
                    ?: return@withContext CredentialReadResult.Corrupted(
                        KeyStoreException("Missing master key for alias $keyAlias")
                    )

                val iv = Base64.getDecoder().decode(entity.passwordIvBase64)
                if (iv.size != GCM_IV_LENGTH_BYTES) {
                    throw InvalidAlgorithmParameterException("Invalid GCM IV length: ${iv.size}")
                }
                val ciphertext = Base64.getDecoder().decode(entity.encryptedPasswordBase64)

                val cipher = Cipher.getInstance(TRANSFORMATION)
                cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_LENGTH_BITS, iv))
                cipher.updateAAD(cameraId.toByteArray(Charsets.UTF_8))
                val plainBytes = cipher.doFinal(ciphertext)
                CredentialReadResult.Found(plainBytes.toString(Charsets.UTF_8))
            } catch (e: GeneralSecurityException) {
                CredentialReadResult.Corrupted(e)
            } catch (e: IllegalArgumentException) {
                CredentialReadResult.Corrupted(e)
            }
        }

    override suspend fun deletePassword(cameraId: String) =
        withContext(ioDispatcher) {
            credentialDao.deleteByCameraId(cameraId)
        }

    private fun getOrCreateValidKey(): SecretKey {
        val existing = try {
            keyStoreProvider.getSecretKey(keyAlias)
        } catch (_: GeneralSecurityException) {
            runCatching { keyStoreProvider.deleteKey(keyAlias) }
            null
        }
        return existing ?: keyStoreProvider.generateSecretKey(keyAlias)
    }

    private fun encryptWithKey(
        cameraId: String,
        plainPassword: String,
        key: SecretKey
    ): CameraCredentialEntity {
        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, key)
        val iv = cipher.iv
            ?: throw InvalidAlgorithmParameterException("Cipher did not generate a GCM IV")
        if (iv.size != GCM_IV_LENGTH_BYTES) {
            throw InvalidAlgorithmParameterException("Invalid generated GCM IV length: ${iv.size}")
        }
        cipher.updateAAD(cameraId.toByteArray(Charsets.UTF_8))
        val ciphertext = cipher.doFinal(plainPassword.toByteArray(Charsets.UTF_8))

        val encoder = Base64.getEncoder()
        return CameraCredentialEntity(
            cameraId = cameraId,
            encryptedPasswordBase64 = encoder.encodeToString(ciphertext),
            passwordIvBase64 = encoder.encodeToString(iv)
        )
    }

    companion object {
        const val DEFAULT_KEY_ALIAS = "babycam_camera_cred_master_v1"
        private const val TRANSFORMATION = "AES/GCM/NoPadding"
        private const val GCM_IV_LENGTH_BYTES = 12
        private const val GCM_TAG_LENGTH_BITS = 128
    }
}

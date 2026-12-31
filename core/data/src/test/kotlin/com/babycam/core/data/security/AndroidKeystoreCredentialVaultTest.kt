/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data.security

import androidx.test.core.app.ApplicationProvider
import com.babycam.core.data.FakeKeyStoreProvider
import com.babycam.core.data.TestFixtures
import com.babycam.core.data.db.BabyCamDatabase
import com.babycam.core.data.repository.EntityMappers
import com.babycam.core.model.CredentialReadResult
import java.util.Base64
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

@RunWith(RobolectricTestRunner::class)
class AndroidKeystoreCredentialVaultTest {

    private lateinit var database: BabyCamDatabase
    private lateinit var keyStoreProvider: FakeKeyStoreProvider
    private lateinit var vault: AndroidKeystoreCredentialVault

    @Before
    fun setUp() {
        database = BabyCamDatabase.createInMemory(ApplicationProvider.getApplicationContext())
        keyStoreProvider = FakeKeyStoreProvider()
        vault = AndroidKeystoreCredentialVault(
            credentialDao = database.cameraCredentialDao(),
            keyStoreProvider = keyStoreProvider
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun `savePassword and readPassword round-trip with fresh 12-byte IV per write`() = runTest {
        val cam = TestFixtures.camera(id = "cam-1")
        database.cameraDao().upsert(EntityMappers.toEntity(cam))

        vault.savePassword("cam-1", "s3cr3t!@#123")
        val firstRow = database.cameraCredentialDao().getByCameraId("cam-1")!!
        assertEquals(12, Base64.getDecoder().decode(firstRow.passwordIvBase64).size)
        val read1 = vault.readPassword("cam-1")
        assertEquals(CredentialReadResult.Found("s3cr3t!@#123"), read1)

        // Writing again produces a fresh random 12-byte IV and ciphertext
        vault.savePassword("cam-1", "s3cr3t!@#123")
        val secondRow = database.cameraCredentialDao().getByCameraId("cam-1")!!
        assertEquals(12, Base64.getDecoder().decode(secondRow.passwordIvBase64).size)
        assertNotEquals(firstRow.passwordIvBase64, secondRow.passwordIvBase64)
        assertNotEquals(firstRow.encryptedPasswordBase64, secondRow.encryptedPasswordBase64)
        assertEquals(CredentialReadResult.Found("s3cr3t!@#123"), vault.readPassword("cam-1"))
    }

    @Test
    fun `readPassword returns Missing when no credential stored`() = runTest {
        assertEquals(CredentialReadResult.Missing, vault.readPassword("nonexistent"))
    }

    @Test
    fun `AAD binds ciphertext to cameraId preventing cross-camera swap`() = runTest {
        val cam1 = TestFixtures.camera(id = "cam-1", host = "192.168.1.50")
        val cam2 = TestFixtures.camera(id = "cam-2", host = "192.168.1.51")
        database.cameraDao().upsert(EntityMappers.toEntity(cam1))
        database.cameraDao().upsert(EntityMappers.toEntity(cam2))

        vault.savePassword("cam-1", "password-one")
        val row1 = database.cameraCredentialDao().getByCameraId("cam-1")!!

        // Copy ciphertext+IV from cam-1 onto cam-2
        database.cameraCredentialDao().upsert(row1.copy(cameraId = "cam-2"))

        val swappedRead = vault.readPassword("cam-2")
        assertTrue("Expected Corrupted due to AAD mismatch, got $swappedRead", swappedRead is CredentialReadResult.Corrupted)
    }

    @Test
    fun `simulated keystore corruption returns Corrupted and savePassword lazily regenerates key`() = runTest {
        val cam = TestFixtures.camera(id = "cam-1")
        database.cameraDao().upsert(EntityMappers.toEntity(cam))

        vault.savePassword("cam-1", "old-pass")
        assertEquals(1, keyStoreProvider.generationCount)

        // Simulate ROM/OTA Keystore corruption
        keyStoreProvider.simulateCorruption()
        val corruptedRead = vault.readPassword("cam-1")
        assertTrue(corruptedRead is CredentialReadResult.Corrupted)

        // Next savePassword lazily regenerates master key and restores Found
        vault.savePassword("cam-1", "new-pass")
        assertEquals(2, keyStoreProvider.generationCount)
        assertEquals(CredentialReadResult.Found("new-pass"), vault.readPassword("cam-1"))
    }

    @Test
    fun `key replacement or loss returns Corrupted on read`() = runTest {
        val cam = TestFixtures.camera(id = "cam-1")
        database.cameraDao().upsert(EntityMappers.toEntity(cam))

        vault.savePassword("cam-1", "old-pass")
        keyStoreProvider.replaceWithDifferentKey(AndroidKeystoreCredentialVault.DEFAULT_KEY_ALIAS)
        assertTrue(vault.readPassword("cam-1") is CredentialReadResult.Corrupted)

        keyStoreProvider.simulateKeyLoss(AndroidKeystoreCredentialVault.DEFAULT_KEY_ALIAS)
        assertTrue(vault.readPassword("cam-1") is CredentialReadResult.Corrupted)

        // Save regenerates key when missing
        vault.savePassword("cam-1", "recovered")
        assertEquals(CredentialReadResult.Found("recovered"), vault.readPassword("cam-1"))
    }

    @Test
    fun `deletePassword removes stored credential`() = runTest {
        val cam = TestFixtures.camera(id = "cam-1")
        database.cameraDao().upsert(EntityMappers.toEntity(cam))

        vault.savePassword("cam-1", "secret")
        vault.deletePassword("cam-1")
        assertEquals(CredentialReadResult.Missing, vault.readPassword("cam-1"))
    }
}

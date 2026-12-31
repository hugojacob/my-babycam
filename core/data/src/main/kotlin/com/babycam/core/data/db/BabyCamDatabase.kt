/*
 * Copyright (c) 2026 Hugo Drumond Jacob
 * SPDX-License-Identifier: MIT
 */

package com.babycam.core.data.db

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase

@Database(
    entities = [
        CameraEntity::class,
        CameraCredentialEntity::class,
        CameraScheduleEntity::class,
        AlertLogEntity::class
    ],
    version = 1,
    exportSchema = true
)
abstract class BabyCamDatabase : RoomDatabase() {
    abstract fun cameraDao(): CameraDao
    abstract fun cameraCredentialDao(): CameraCredentialDao
    abstract fun cameraScheduleDao(): CameraScheduleDao
    abstract fun alertLogDao(): AlertLogDao

    companion object {
        const val DATABASE_NAME = "babycam.db"

        fun createPersistent(context: Context): BabyCamDatabase =
            Room.databaseBuilder(
                context.applicationContext,
                BabyCamDatabase::class.java,
                DATABASE_NAME
            ).build()

        fun createInMemory(context: Context): BabyCamDatabase =
            Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                BabyCamDatabase::class.java
            ).allowMainThreadQueries().build()
    }
}

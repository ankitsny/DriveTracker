package com.drivetracker.di

import android.content.Context
import androidx.room.Room
import com.drivetracker.data.local.DriveDatabase
import com.drivetracker.data.local.DriveSessionDao
import com.drivetracker.data.local.WheelAssignmentDao
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides
    @Singleton
    fun provideDatabase(@ApplicationContext context: Context): DriveDatabase {
        return Room.databaseBuilder(
            context,
            DriveDatabase::class.java,
            DriveDatabase.DATABASE_NAME
        )
            .addMigrations(DriveDatabase.MIGRATION_5_6, DriveDatabase.MIGRATION_6_7)
            // Only schemas older than v5 (pre-release builds) may be wiped. Never v5+.
            .fallbackToDestructiveMigrationFrom(1, 2, 3, 4)
            .build()
    }

    @Provides
    @Singleton
    fun provideSessionDao(database: DriveDatabase): DriveSessionDao {
        return database.driveSessionDao()
    }

    @Provides
    @Singleton
    fun provideWheelAssignmentDao(database: DriveDatabase): WheelAssignmentDao {
        return database.wheelAssignmentDao()
    }
}

package com.example.data.local

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import com.example.data.local.dao.CategoryDao
import com.example.data.local.dao.DocumentDao
import com.example.data.local.dao.DocumentMetadataDao
import com.example.data.local.dao.DocumentPageDao
import com.example.data.local.dao.ProcessingJobDao
import com.example.data.local.entity.CategoryEntity
import com.example.data.local.entity.DocumentEntity
import com.example.data.local.entity.DocumentMetadataEntity
import com.example.data.local.entity.DocumentPageEntity
import com.example.data.local.entity.DocumentPageFtsEntity
import com.example.data.local.entity.ProcessingJobEntity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

@Database(
    entities = [
        CategoryEntity::class,
        DocumentEntity::class,
        DocumentPageEntity::class,
        DocumentPageFtsEntity::class,
        DocumentMetadataEntity::class,
        ProcessingJobEntity::class
    ],
    version = 1,
    exportSchema = false
)
abstract class DocVaultDatabase : RoomDatabase() {
    abstract fun categoryDao(): CategoryDao
    abstract fun documentDao(): DocumentDao
    abstract fun documentPageDao(): DocumentPageDao
    abstract fun documentMetadataDao(): DocumentMetadataDao
    abstract fun processingJobDao(): ProcessingJobDao

    companion object {
        const val DATABASE_NAME = "docvault_local.db"
        const val DEFAULT_CATEGORY_ID = "cat_general"

        val SYSTEM_CATEGORIES = listOf(
            CategoryEntity(id = "cat_general", name = "General", colorKey = "slate", isSystem = true),
            CategoryEntity(id = "cat_invoice", name = "Invoice", colorKey = "teal", isSystem = true),
            CategoryEntity(id = "cat_agreement", name = "Agreement", colorKey = "brass", isSystem = true),
            CategoryEntity(id = "cat_utility", name = "Utility", colorKey = "sage", isSystem = true),
            CategoryEntity(id = "cat_receipt", name = "Receipt", colorKey = "amber", isSystem = true),
            CategoryEntity(id = "cat_identity", name = "Identity", colorKey = "indigo", isSystem = true),
            CategoryEntity(id = "cat_report", name = "Report", colorKey = "plum", isSystem = true)
        )

        fun build(context: Context): DocVaultDatabase {
            val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
            var instance: DocVaultDatabase? = null
            val db = Room.databaseBuilder(
                context.applicationContext,
                DocVaultDatabase::class.java,
                DATABASE_NAME
            )
                .addCallback(object : Callback() {
                    override fun onCreate(db: SupportSQLiteDatabase) {
                        super.onCreate(db)
                        scope.launch {
                            instance?.categoryDao()?.insertAll(SYSTEM_CATEGORIES)
                        }
                    }

                    override fun onOpen(db: SupportSQLiteDatabase) {
                        super.onOpen(db)
                        scope.launch {
                            instance?.categoryDao()?.insertAll(SYSTEM_CATEGORIES)
                        }
                    }
                })
                .build()
            instance = db
            return db
        }

        fun buildInMemory(context: Context): DocVaultDatabase {
            return Room.inMemoryDatabaseBuilder(
                context.applicationContext,
                DocVaultDatabase::class.java
            ).allowMainThreadQueries().build()
        }
    }
}

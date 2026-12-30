package com.example.di

import android.content.Context
import com.example.data.backup.EncryptedBackupManager
import com.example.data.extraction.LocalDocumentTextExtractor
import com.example.data.extraction.MlKitOcrEngine
import com.example.data.intelligence.DeviceAiCapabilityInspector
import com.example.data.intelligence.DocumentIntelligenceCoordinator
import com.example.data.local.DocVaultDatabase
import com.example.data.preferences.SettingsPreferences
import com.example.data.processing.LocalProcessingManager
import com.example.data.repository.LocalDocumentRepository
import com.example.data.search.RoomDocumentSearchEngine
import com.example.data.storage.InternalFileStorageManager
import com.example.domain.extraction.DocumentMetadataAnalyzer
import com.example.domain.extraction.DocumentTextExtractor
import com.example.domain.extraction.RuleBasedMetadataAnalyzer
import com.example.domain.intelligence.AIProviderManager
import com.example.domain.intelligence.CloudAIProvider
import com.example.domain.intelligence.LocalAIProvider
import com.example.domain.intelligence.RuleBasedLocalAIProvider
import com.example.domain.intelligence.UnconfiguredCloudAIProvider
import com.example.domain.processing.ProcessingManager
import com.example.domain.repository.DocumentRepository
import com.example.domain.search.DocumentSearchEngine
import com.example.domain.storage.FileStorageManager

/**
 * Manual dependency container keeping all dependencies strictly local and offline by default.
 */
class AppContainer(context: Context) {
    private val appContext = context.applicationContext

    val database: DocVaultDatabase by lazy { DocVaultDatabase.build(appContext) }
    val settingsPreferences: SettingsPreferences by lazy { SettingsPreferences(appContext) }
    val fileStorageManager: FileStorageManager by lazy { InternalFileStorageManager(appContext) }
    val metadataAnalyzer: DocumentMetadataAnalyzer by lazy { RuleBasedMetadataAnalyzer() }
    val ocrEngine: MlKitOcrEngine by lazy { MlKitOcrEngine() }
    val textExtractor: DocumentTextExtractor by lazy {
        LocalDocumentTextExtractor(ocrEngine = ocrEngine)
    }

    val localAIProvider: LocalAIProvider by lazy { RuleBasedLocalAIProvider() }
    val cloudAIProvider: CloudAIProvider by lazy { UnconfiguredCloudAIProvider() }
    val aiProviderManager: AIProviderManager by lazy {
        AIProviderManager(
            localProvider = localAIProvider,
            cloudProvider = cloudAIProvider
        )
    }
    val deviceAiCapabilityInspector: DeviceAiCapabilityInspector by lazy {
        DeviceAiCapabilityInspector(appContext)
    }
    val intelligenceCoordinator: DocumentIntelligenceCoordinator by lazy {
        DocumentIntelligenceCoordinator(
            categoryDao = database.categoryDao(),
            documentDao = database.documentDao(),
            pageDao = database.documentPageDao(),
            metadataDao = database.documentMetadataDao(),
            intelligenceDao = database.documentIntelligenceDao(),
            extractedFieldDao = database.extractedFieldDao(),
            keywordDao = database.documentKeywordDao(),
            providerManager = aiProviderManager
        )
    }

    val searchEngine: DocumentSearchEngine by lazy {
        RoomDocumentSearchEngine(
            documentDao = database.documentDao(),
            pageDao = database.documentPageDao(),
            metadataDao = database.documentMetadataDao()
        )
    }

    val processingManager: ProcessingManager by lazy {
        LocalProcessingManager(
            context = appContext,
            documentDao = database.documentDao(),
            jobDao = database.processingJobDao()
        )
    }

    val backupManager: EncryptedBackupManager by lazy {
        EncryptedBackupManager(
            context = appContext,
            categoryDao = database.categoryDao(),
            documentDao = database.documentDao(),
            pageDao = database.documentPageDao(),
            metadataDao = database.documentMetadataDao(),
            storageManager = fileStorageManager
        )
    }

    val documentRepository: DocumentRepository by lazy {
        LocalDocumentRepository(
            context = appContext,
            categoryDao = database.categoryDao(),
            documentDao = database.documentDao(),
            pageDao = database.documentPageDao(),
            metadataDao = database.documentMetadataDao(),
            jobDao = database.processingJobDao(),
            intelligenceDao = database.documentIntelligenceDao(),
            extractedFieldDao = database.extractedFieldDao(),
            keywordDao = database.documentKeywordDao(),
            intelligenceCoordinator = intelligenceCoordinator,
            storageManager = fileStorageManager,
            searchEngine = searchEngine,
            processingManager = processingManager,
            settingsPreferences = settingsPreferences
        )
    }
}

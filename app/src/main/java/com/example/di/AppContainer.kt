package com.example.di

import android.content.Context
import com.example.data.backup.EncryptedBackupManager
import com.example.data.cloud.CloudIntelligenceRepository
import com.example.data.extraction.LocalDocumentTextExtractor
import com.example.data.extraction.MlKitOcrEngine
import com.example.data.intelligence.DeviceAiCapabilityInspector
import com.example.data.intelligence.DocumentIntelligenceCoordinator
import com.example.data.intelligence.FirebaseGeminiTextProvider
import com.example.data.intelligence.FirebaseGeminiVisionProvider
import com.example.data.intelligence.HonestLocalVisionProvider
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
import com.example.domain.intelligence.CloudTextAIProvider
import com.example.domain.intelligence.CloudVisionProvider
import com.example.domain.intelligence.LocalTextAIProvider
import com.example.domain.intelligence.LocalVisionProvider
import com.example.domain.intelligence.RuleBasedLocalAIProvider
import com.example.domain.processing.ProcessingManager
import com.example.domain.repository.DocumentRepository
import com.example.domain.search.DocumentSearchEngine
import com.example.domain.storage.FileStorageManager

/**
 * Manual dependency container keeping originals and processing local-first by default,
 * while providing optional, consent-gated Gemini Multimodal AI & per-user Cloud Firestore sync.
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

    val localAIProvider: LocalTextAIProvider by lazy { RuleBasedLocalAIProvider() }
    val localVisionProvider: LocalVisionProvider by lazy { HonestLocalVisionProvider() }
    val cloudVisionProvider: CloudVisionProvider by lazy { FirebaseGeminiVisionProvider() }
    val cloudTextProvider: CloudTextAIProvider by lazy { FirebaseGeminiTextProvider() }
    val cloudAIProvider: CloudAIProvider get() = cloudVisionProvider

    val aiProviderManager: AIProviderManager by lazy {
        AIProviderManager(
            localProvider = localAIProvider,
            localVisionProvider = localVisionProvider,
            cloudVisionProvider = cloudVisionProvider,
            cloudTextProvider = cloudTextProvider
        )
    }

    val cloudIntelligenceRepository: CloudIntelligenceRepository by lazy {
        CloudIntelligenceRepository(appContext)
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
            visualAnalysisDao = database.visualAnalysisDao(),
            processingLogDao = database.aiProcessingLogDao(),
            storageManager = fileStorageManager,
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
            visualAnalysisDao = database.visualAnalysisDao(),
            processingLogDao = database.aiProcessingLogDao(),
            intelligenceCoordinator = intelligenceCoordinator,
            storageManager = fileStorageManager,
            searchEngine = searchEngine,
            processingManager = processingManager,
            settingsPreferences = settingsPreferences
        )
    }
}

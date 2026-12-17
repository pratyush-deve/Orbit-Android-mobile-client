package com.pratyush.orbitmobile.core.di

import android.content.Context
import com.pratyush.orbitmobile.core.firebase.FirebaseIdentityManager
import com.pratyush.orbitmobile.core.firebase.FirebasePresenceManager
import com.pratyush.orbitmobile.core.firebase.FirebaseRemoteClient
import com.pratyush.orbitmobile.core.firebase.RemoteLinkStore
import com.pratyush.orbitmobile.core.platform.DefaultKeystoreManager
import com.pratyush.orbitmobile.core.platform.DefaultNetworkMonitor
import com.pratyush.orbitmobile.core.platform.KeystoreManager
import com.pratyush.orbitmobile.core.platform.NetworkMonitor
import com.pratyush.orbitmobile.data.local.preferences.DefaultPreferencesManager
import com.pratyush.orbitmobile.data.local.preferences.PreferencesManager
import com.pratyush.orbitmobile.data.remote.DefaultRemoteDataSource
import com.pratyush.orbitmobile.data.remote.RemoteDataSource
import com.pratyush.orbitmobile.data.repository.implementations.ConnectionRepositoryImpl
import com.pratyush.orbitmobile.data.repository.implementations.DeviceRepositoryImpl
import com.pratyush.orbitmobile.data.repository.implementations.SettingsRepositoryImpl
import com.pratyush.orbitmobile.domain.repository.ConnectionRepository
import com.pratyush.orbitmobile.domain.repository.DeviceRepository
import com.pratyush.orbitmobile.domain.repository.SettingsRepository
import com.pratyush.orbitmobile.domain.usecase.ConnectDeviceUseCase
import com.pratyush.orbitmobile.domain.usecase.DisconnectDeviceUseCase
import com.pratyush.orbitmobile.domain.usecase.GetConnectionStatusUseCase
import com.pratyush.orbitmobile.domain.usecase.GetDevicesUseCase
import com.pratyush.orbitmobile.domain.usecase.GetSettingsUseCase
import com.pratyush.orbitmobile.domain.usecase.RemoveDeviceUseCase
import com.pratyush.orbitmobile.domain.usecase.SaveSettingsUseCase

/**
 * Dependency injection container interface providing application-scoped dependencies.
 */
interface AppContainer {
    val applicationContext: Context
    val preferencesManager: PreferencesManager
    val keystoreManager: KeystoreManager
    val networkMonitor: NetworkMonitor
    val firebaseIdentityManager: FirebaseIdentityManager
    val remoteLinkStore: RemoteLinkStore
    val firebasePresenceManager: FirebasePresenceManager
    val firebaseRemoteClient: FirebaseRemoteClient
    val clipboardSyncCoordinator: com.pratyush.orbitmobile.core.firebase.ClipboardSyncCoordinator

    val remoteDataSource: RemoteDataSource
    val deviceRepository: DeviceRepository
    val connectionRepository: ConnectionRepository
    val controlsRepository: com.pratyush.orbitmobile.domain.repository.ControlsRepository
    val trackpadRepository: com.pratyush.orbitmobile.domain.repository.TrackpadRepository
    val systemMonitorRepository: com.pratyush.orbitmobile.domain.repository.SystemMonitorRepository
    val aiChatRepository: com.pratyush.orbitmobile.domain.repository.AiChatRepository
    val fileTransferRepository: com.pratyush.orbitmobile.domain.repository.FileTransferRepository
    val settingsRepository: SettingsRepository
    val lanReceiver: com.pratyush.orbitmobile.data.remote.AndroidLanReceiver
    val voiceSessionController: com.pratyush.orbitmobile.core.voice.VoiceSessionController

    val getDevicesUseCase: GetDevicesUseCase
    val removeDeviceUseCase: RemoveDeviceUseCase
    val getConnectionStatusUseCase: GetConnectionStatusUseCase
    val connectDeviceUseCase: ConnectDeviceUseCase
    val disconnectDeviceUseCase: DisconnectDeviceUseCase
    val getSettingsUseCase: GetSettingsUseCase
    val saveSettingsUseCase: SaveSettingsUseCase
}

/**
 * Default implementation of [AppContainer] instantiated at Application level.
 */
class DefaultAppContainer(private val appContext: Context) : AppContainer {

    override val applicationContext: Context = appContext

    override val preferencesManager: PreferencesManager by lazy {
        DefaultPreferencesManager(appContext)
    }

    override val keystoreManager: KeystoreManager by lazy {
        DefaultKeystoreManager()
    }

    override val networkMonitor: NetworkMonitor by lazy {
        DefaultNetworkMonitor(appContext)
    }

    override val firebaseIdentityManager: FirebaseIdentityManager by lazy {
        FirebaseIdentityManager()
    }

    override val remoteLinkStore: RemoteLinkStore by lazy {
        RemoteLinkStore(appContext, keystoreManager)
    }

    private val clientDeviceId: String by lazy {
        val prefs = appContext.getSharedPreferences("orbit_identity", Context.MODE_PRIVATE)
        val savedId = prefs.getString("client_device_id", null)
        if (!savedId.isNullOrBlank()) {
            savedId
        } else {
            val newId = java.util.UUID.randomUUID().toString()
            prefs.edit().putString("client_device_id", newId).apply()
            newId
        }
    }

    override val firebasePresenceManager: FirebasePresenceManager by lazy {
        FirebasePresenceManager(firebaseIdentityManager, remoteLinkStore, clientDeviceId)
    }

    override val firebaseRemoteClient: FirebaseRemoteClient by lazy {
        FirebaseRemoteClient(firebaseIdentityManager, remoteLinkStore, firebasePresenceManager, clientDeviceId)
    }

    override val remoteDataSource: RemoteDataSource by lazy {
        DefaultRemoteDataSource()
    }

    override val deviceRepository: DeviceRepository by lazy {
        DeviceRepositoryImpl(appContext)
    }

    override val connectionRepository: ConnectionRepository by lazy {
        ConnectionRepositoryImpl(
            remoteDataSource = remoteDataSource,
            deviceRepository = deviceRepository,
            context = appContext,
            firebaseIdentityManager = firebaseIdentityManager,
            remoteLinkStore = remoteLinkStore,
            firebasePresenceManager = firebasePresenceManager
        )
    }

    override val controlsRepository: com.pratyush.orbitmobile.domain.repository.ControlsRepository by lazy {
        com.pratyush.orbitmobile.data.repository.implementations.ControlsRepositoryImpl(
            connectionRepository = connectionRepository,
            remoteDataSource = remoteDataSource,
            firebaseRemoteClient = firebaseRemoteClient,
            firebasePresenceManager = firebasePresenceManager
        )
    }

    override val trackpadRepository: com.pratyush.orbitmobile.domain.repository.TrackpadRepository by lazy {
        com.pratyush.orbitmobile.data.repository.implementations.TrackpadRepositoryImpl(
            connectionRepository = connectionRepository,
            remoteDataSource = remoteDataSource
        )
    }

    override val systemMonitorRepository: com.pratyush.orbitmobile.domain.repository.SystemMonitorRepository by lazy {
        com.pratyush.orbitmobile.data.repository.implementations.SystemMonitorRepositoryImpl(
            connectionRepository = connectionRepository,
            remoteDataSource = remoteDataSource,
            firebaseRemoteClient = firebaseRemoteClient,
            firebasePresenceManager = firebasePresenceManager
        )
    }

    val database: com.pratyush.orbitmobile.data.local.database.OrbitDatabase by lazy {
        com.pratyush.orbitmobile.data.local.database.OrbitDatabaseHelper.getInstance(appContext)
    }

    val lanAiTransport: com.pratyush.orbitmobile.domain.repository.AiTransport by lazy {
        com.pratyush.orbitmobile.data.remote.ai.LanAiTransport(
            connectionRepository = connectionRepository
        )
    }

    val firebaseAiTransport: com.pratyush.orbitmobile.domain.repository.AiTransport by lazy {
        com.pratyush.orbitmobile.data.remote.ai.FirebaseAiTransport(
            firebaseRemoteClient = firebaseRemoteClient,
            linkStore = remoteLinkStore
        )
    }

    val aiTransport: com.pratyush.orbitmobile.domain.repository.AiTransport by lazy {
        com.pratyush.orbitmobile.data.remote.ai.RoutingAiTransport(
            connectionRepository = connectionRepository,
            remoteLinkStore = remoteLinkStore,
            firebasePresenceManager = firebasePresenceManager,
            lanTransport = lanAiTransport,
            firebaseTransport = firebaseAiTransport
        )
    }

    override val aiChatRepository: com.pratyush.orbitmobile.domain.repository.AiChatRepository by lazy {
        com.pratyush.orbitmobile.data.repository.implementations.AiChatRepositoryImpl(
            connectionRepository = connectionRepository,
            aiTransport = aiTransport,
            database = database
        )
    }

    val firebaseFileTransferClient: com.pratyush.orbitmobile.core.firebase.FirebaseFileTransferClient by lazy {
        com.pratyush.orbitmobile.core.firebase.FirebaseFileTransferClient(
            context = appContext,
            identityManager = firebaseIdentityManager,
            linkStore = remoteLinkStore,
            presenceManager = firebasePresenceManager,
            clientDeviceId = clientDeviceId
        )
    }

    private val applicationScope = kotlinx.coroutines.CoroutineScope(
        kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.IO
    )

    override val fileTransferRepository: com.pratyush.orbitmobile.domain.repository.FileTransferRepository by lazy {
        com.pratyush.orbitmobile.data.repository.implementations.FileTransferRepositoryImpl(
            context = appContext,
            connectionRepository = connectionRepository,
            remoteDataSource = remoteDataSource,
            scope = applicationScope,
            firebaseFileTransferClient = firebaseFileTransferClient
        )
    }

    override val lanReceiver: com.pratyush.orbitmobile.data.remote.AndroidLanReceiver by lazy {
        com.pratyush.orbitmobile.data.remote.AndroidLanReceiver(connectionRepository)
    }

    override val clipboardSyncCoordinator: com.pratyush.orbitmobile.core.firebase.ClipboardSyncCoordinator by lazy {
        com.pratyush.orbitmobile.core.firebase.ClipboardSyncCoordinator(
            context = appContext,
            connectionRepository = connectionRepository,
            preferencesManager = preferencesManager,
            firebaseRemoteClient = firebaseRemoteClient,
            firebasePresenceManager = firebasePresenceManager,
            remoteLinkStore = remoteLinkStore,
            clientDeviceId = clientDeviceId,
            pendingClipboardStore = com.pratyush.orbitmobile.core.firebase.PendingClipboardStore(
                context = appContext,
                keystoreManager = keystoreManager
            )
        )
    }

    override val settingsRepository: SettingsRepository by lazy {
        SettingsRepositoryImpl(preferencesManager)
    }

    override val getDevicesUseCase: GetDevicesUseCase by lazy {
        GetDevicesUseCase(deviceRepository)
    }

    override val removeDeviceUseCase: RemoveDeviceUseCase by lazy {
        RemoveDeviceUseCase(deviceRepository)
    }

    override val getConnectionStatusUseCase: GetConnectionStatusUseCase by lazy {
        GetConnectionStatusUseCase(connectionRepository)
    }

    override val connectDeviceUseCase: ConnectDeviceUseCase by lazy {
        ConnectDeviceUseCase(connectionRepository)
    }

    override val disconnectDeviceUseCase: DisconnectDeviceUseCase by lazy {
        DisconnectDeviceUseCase(connectionRepository)
    }

    override val getSettingsUseCase: GetSettingsUseCase by lazy {
        GetSettingsUseCase(settingsRepository)
    }

    override val saveSettingsUseCase: SaveSettingsUseCase by lazy {
        SaveSettingsUseCase(settingsRepository)
    }

    override val voiceSessionController: com.pratyush.orbitmobile.core.voice.VoiceSessionController by lazy {
        val voiceScope = kotlinx.coroutines.CoroutineScope(
            kotlinx.coroutines.SupervisorJob() + kotlinx.coroutines.Dispatchers.Main.immediate
        )
        val adapter = com.pratyush.orbitmobile.core.voice.AndroidSpeechRecognizerAdapter(appContext)
        val recognitionManager = com.pratyush.orbitmobile.core.voice.VoiceRecognitionManager(
            adapter = adapter,
            scope = voiceScope
        )
        val lanTransport = com.pratyush.orbitmobile.core.voice.LanVoiceTransport(
            connectionRepository = connectionRepository
        )
        com.pratyush.orbitmobile.core.voice.VoiceSessionController(
            recognitionManager = recognitionManager,
            lanTransport = lanTransport,
            scope = voiceScope
        )
    }
}

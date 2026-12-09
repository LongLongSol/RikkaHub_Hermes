package me.rerere.rikkahub.ui.pages.assistant

import android.app.Application
import androidx.core.net.toUri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesCredentialStore
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.datastore.SettingsStore
import me.rerere.rikkahub.data.datastore.getCurrentAssistant
import me.rerere.rikkahub.data.files.FilesManager
import me.rerere.rikkahub.data.hermes.HermesChatbotProfile
import me.rerere.rikkahub.data.hermes.HermesProfileBindingKey
import me.rerere.rikkahub.data.hermes.HermesProfileDataSource
import me.rerere.rikkahub.data.hermes.HermesProfileDirectory
import me.rerere.rikkahub.data.hermes.HermesProfileFetchResult
import me.rerere.rikkahub.data.hermes.HermesSessionHub
import me.rerere.rikkahub.data.hermes.hermesProfileAssistantId
import me.rerere.rikkahub.data.hermes.hermesProfileKey
import me.rerere.rikkahub.data.hermes.resolveHermesBindingKey
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Avatar
import okhttp3.OkHttpClient
import kotlin.uuid.Uuid

sealed interface HermesProfilesUiState {
    data object Loading : HermesProfilesUiState

    data object NotConnected : HermesProfilesUiState

    data class Empty(
        val provider: ProviderSetting.Hermes,
    ) : HermesProfilesUiState

    data class Ready(
        val provider: ProviderSetting.Hermes,
        val profiles: List<HermesChatbotProfile>,
        val source: HermesProfileDataSource,
        val refreshing: Boolean = false,
    ) : HermesProfilesUiState

    data class Error(
        val message: String,
        val isAuthError: Boolean = false,
    ) : HermesProfilesUiState
}

class AssistantVM(
    private val context: Application,
    private val settingsStore: SettingsStore,
    private val okHttpClient: OkHttpClient,
    private val hermesSessionHub: HermesSessionHub,
) : ViewModel() {
    val settings: StateFlow<Settings> = settingsStore.settingsFlow
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.Eagerly,
            initialValue = settingsStore.settingsFlow.value.takeUnless { it.init } ?: Settings.dummy(),
        )

    private val _profilesState = MutableStateFlow<HermesProfilesUiState>(HermesProfilesUiState.Loading)
    val profilesState: StateFlow<HermesProfilesUiState> = _profilesState.asStateFlow()

    private var fetchJob: Job? = null

    init {
        viewModelScope.launch {
            HermesCredentialStore.version.collect {
                refreshProfiles()
            }
        }
    }

    fun refreshProfiles() {
        fetchJob?.cancel()
        fetchJob = viewModelScope.launch {
            val previous = _profilesState.value
            _profilesState.value = if (previous is HermesProfilesUiState.Ready) {
                previous.copy(refreshing = true)
            } else {
                HermesProfilesUiState.Loading
            }

            val latestSettings = settingsStore.awaitLoaded()
            when (val result = HermesProfileDirectory.fetchProfiles(context, latestSettings, okHttpClient)) {
                HermesProfileFetchResult.NotConnected -> {
                    _profilesState.value = HermesProfilesUiState.NotConnected
                }
                is HermesProfileFetchResult.Error -> {
                    _profilesState.value = HermesProfilesUiState.Error(
                        message = result.message,
                        isAuthError = result.isAuthError,
                    )
                }
                is HermesProfileFetchResult.Success -> {
                    if (result.profiles.isNotEmpty()) {
                        hermesSessionHub.syncFetchedProfiles(result.provider, result.profiles)
                    }
                    _profilesState.value = if (result.profiles.isEmpty()) {
                        HermesProfilesUiState.Empty(provider = result.provider)
                    } else {
                        HermesProfilesUiState.Ready(
                            provider = result.provider,
                            profiles = result.profiles,
                            source = result.source,
                            refreshing = false,
                        )
                    }
                }
            }
        }
    }

    fun selectHermesProfile(profile: HermesChatbotProfile) {
        val current = _profilesState.value as? HermesProfilesUiState.Ready ?: return
        viewModelScope.launch {
            HermesProfileDirectory.switchAndSyncProfile(
                settingsStore = settingsStore,
                hermesSessionHub = hermesSessionHub,
                provider = current.provider,
                target = profile,
                allProfiles = current.profiles,
            )
        }
    }

    fun selectAssistant(assistantId: Uuid) {
        viewModelScope.launch {
            settingsStore.update { old ->
                if (old.assistantId == assistantId) old else old.copy(assistantId = assistantId)
            }
            runCatching { hermesSessionHub.syncSessionsForAssistant(assistantId) }
        }
    }

    fun updateCurrentAssistantName(name: String) {
        val trimmed = name.trim()
        viewModelScope.launch {
            settingsStore.update { settings ->
                val current = settings.getCurrentAssistant()
                if (current.name == trimmed) return@update settings
                settings.copy(
                    assistants = settings.assistants.map { assistant ->
                        if (assistant.id == current.id) {
                            assistant.copy(name = trimmed)
                        } else {
                            assistant
                        }
                    },
                )
            }
        }
    }

    fun updateCurrentAssistantAvatar(
        avatar: Avatar,
        filesManager: FilesManager,
    ) {
        viewModelScope.launch {
            var oldAvatar: Avatar? = null
            settingsStore.update { settings ->
                val current = settings.getCurrentAssistant()
                if (current.avatar == avatar) return@update settings
                oldAvatar = current.avatar
                settings.copy(
                    assistants = settings.assistants.map { assistant ->
                        if (assistant.id == current.id) {
                            assistant.copy(avatar = avatar)
                        } else {
                            assistant
                        }
                    },
                )
            }
            val previous = oldAvatar
            if (previous is Avatar.Image && previous != avatar) {
                filesManager.deleteChatFiles(listOf(previous.url.toUri()))
            }
        }
    }

    suspend fun createAssistantAndSelect(
        name: String,
        profileName: String,
    ): Uuid? {
        val trimmedName = name.trim()
        if (trimmedName.isEmpty()) return null
        val trimmedProfile = profileName.trim()
        var targetAssistantId: Uuid? = null
        var shouldSyncHermes = false

        settingsStore.update { old ->
            val readyProvider = (_profilesState.value as? HermesProfilesUiState.Ready)?.provider
            val hermesProvider = readyProvider
                ?: old.providers.filterIsInstance<ProviderSetting.Hermes>().firstOrNull { it.enabled }
                ?: old.providers.filterIsInstance<ProviderSetting.Hermes>().firstOrNull()

            if (trimmedProfile.isNotEmpty() && hermesProvider != null) {
                val normalizedKey = hermesProfileKey(trimmedProfile)
                val targetBinding = HermesProfileBindingKey(
                    providerId = hermesProvider.id,
                    profileKey = normalizedKey,
                )
                val existingIdx = old.assistants.indexOfFirst { assistant ->
                    resolveHermesBindingKey(old, assistant) == targetBinding
                }
                val hermesModelId = hermesProvider.models.firstOrNull()?.id
                shouldSyncHermes = true
                if (existingIdx >= 0) {
                    val existing = old.assistants[existingIdx]
                    targetAssistantId = existing.id
                    val updatedList = old.assistants.toMutableList()
                    updatedList[existingIdx] = existing.copy(
                        name = trimmedName,
                        chatModelId = existing.chatModelId ?: hermesModelId,
                        hermesProviderId = hermesProvider.id,
                        hermesProfileName = normalizedKey,
                    )
                    old.copy(
                        assistants = updatedList,
                        assistantId = existing.id,
                    )
                } else {
                    val newId = hermesProfileAssistantId(hermesProvider.id, normalizedKey)
                    targetAssistantId = newId
                    val created = Assistant(
                        id = newId,
                        name = trimmedName,
                        chatModelId = hermesModelId,
                        localTools = emptyList(),
                        hermesProviderId = hermesProvider.id,
                        hermesProfileName = normalizedKey,
                    )
                    old.copy(
                        assistants = old.assistants + created,
                        assistantId = newId,
                    )
                }
            } else {
                val newId = Uuid.random()
                targetAssistantId = newId
                val created = Assistant(
                    id = newId,
                    name = trimmedName,
                )
                old.copy(
                    assistants = old.assistants + created,
                    assistantId = newId,
                )
            }
        }

        val selectedId = targetAssistantId ?: return null
        if (shouldSyncHermes) {
            viewModelScope.launch {
                runCatching { hermesSessionHub.syncSessionsForAssistant(selectedId) }
            }
        }
        return selectedId
    }
}

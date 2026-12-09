package me.rerere.rikkahub.data.hermes

import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import me.rerere.ai.provider.Model
import me.rerere.ai.provider.ProviderSetting
import me.rerere.ai.provider.providers.hermes.HermesProfileSummary
import me.rerere.ai.provider.providers.hermes.HermesSessionSummary
import me.rerere.rikkahub.data.datastore.DEFAULT_ASSISTANT_ID
import me.rerere.rikkahub.data.datastore.Settings
import me.rerere.rikkahub.data.model.Assistant
import me.rerere.rikkahub.data.model.Conversation
import me.rerere.rikkahub.data.model.ConversationConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.uuid.Uuid

class HermesNativeMappingTest {

    private class InMemoryRegistryStorage : HermesRegistryStorage {
        private val map = linkedMapOf<String, String>()
        override fun getAll(): Map<String, String> = map.toMap()
        override fun put(key: String, value: String) {
            map[key] = value
        }
        override fun remove(key: String) {
            map.remove(key)
        }
    }

    @Test
    fun `mergeHermesProfileAssistants binds default profile to DEFAULT_ASSISTANT_ID when it uses Hermes and creates coder assistant`() {
        val hermesModel = Model(modelId = "hermes", displayName = "Hermes")
        val hermesProvider = ProviderSetting.Hermes(
            name = "Hermes",
            baseUrl = "https://hermes.ants.ink",
            models = listOf(hermesModel),
        )
        val defaultAssistant = Assistant(id = DEFAULT_ASSISTANT_ID, name = "")
        val settings = Settings(
            assistantId = DEFAULT_ASSISTANT_ID,
            chatModelId = hermesModel.id,
            assistants = listOf(defaultAssistant),
            providers = listOf(hermesProvider),
        )
        val profiles = listOf(
            HermesProfileSummary(name = "default", displayName = "默认", isDefault = true),
            HermesProfileSummary(name = "coder", displayName = "Coder", isDefault = false),
        )

        val merged = mergeHermesProfileAssistants(settings, hermesProvider, profiles)

        assertEquals(2, merged.assistants.size)
        val boundDefault = merged.assistants.first { it.id == DEFAULT_ASSISTANT_ID }
        assertEquals("默认", boundDefault.name)
        assertEquals(hermesProvider.id, boundDefault.hermesProviderId)
        assertEquals("default", boundDefault.hermesProfileName)
        assertNull(merged.resolveHermesTarget(boundDefault)?.profileName)

        val coderId = hermesProfileAssistantId(hermesProvider.id, "coder")
        val coder = merged.assistants.first { it.id == coderId }
        assertEquals("Coder", coder.name)
        assertEquals(hermesModel.id, coder.chatModelId)
        assertEquals("coder", coder.hermesProfileName)
        assertEquals("coder", merged.resolveHermesTarget(coder)?.profileName)
    }

    @Test
    fun `mergeHermesProfileAssistants never hijacks DEFAULT_ASSISTANT_ID when configured for OpenAI`() {
        val openaiModel = Model(modelId = "gpt-4o", displayName = "GPT-4o")
        val openaiProvider = ProviderSetting.OpenAI(
            name = "OpenAI",
            apiKey = "sk-test",
            baseUrl = "https://api.openai.com/v1",
            models = listOf(openaiModel),
        )
        val hermesModel = Model(modelId = "hermes", displayName = "Hermes")
        val hermesProvider = ProviderSetting.Hermes(
            name = "Hermes",
            baseUrl = "https://hermes.ants.ink",
            models = listOf(hermesModel),
        )
        val defaultAssistant = Assistant(id = DEFAULT_ASSISTANT_ID, name = "", chatModelId = openaiModel.id)
        val settings = Settings(
            assistantId = DEFAULT_ASSISTANT_ID,
            chatModelId = openaiModel.id,
            assistants = listOf(defaultAssistant),
            providers = listOf(openaiProvider, hermesProvider),
        )

        val merged = mergeHermesProfileAssistants(
            settings = settings,
            provider = hermesProvider,
            profiles = listOf(
                HermesProfileSummary(name = "default", isDefault = true),
                HermesProfileSummary(name = "coder", isDefault = false),
            ),
        )

        val untouchedDefault = merged.assistants.first { it.id == DEFAULT_ASSISTANT_ID }
        assertNull(untouchedDefault.hermesProviderId)
        assertEquals(openaiModel.id, untouchedDefault.chatModelId)
        assertNull(merged.resolveHermesTarget(untouchedDefault))

        val hermesDefault = merged.assistants.firstOrNull {
            it.id == hermesProfileAssistantId(hermesProvider.id, "default")
        }
        assertNotNull(hermesDefault)
        assertEquals(hermesModel.id, hermesDefault?.chatModelId)
        assertNull(merged.resolveHermesTarget(hermesDefault!!)?.profileName)

        // Conversation using OpenAI model resolves to null Hermes target
        val openaiConv = Conversation.ofId(
            id = Uuid.random(),
            assistantId = DEFAULT_ASSISTANT_ID,
        ).copy(config = ConversationConfig(chatModelId = openaiModel.id))
        assertNull(merged.resolveHermesTarget(openaiConv))
    }

    @Test
    fun `dedupeHermesProfileAssistants keeps assistant with most conversations and preserves local assistants`() {
        val hermesModel = Model(modelId = "hermes", displayName = "Hermes")
        val hermesProvider = ProviderSetting.Hermes(
            name = "Hermes",
            baseUrl = "https://hermes.ants.ink",
            models = listOf(hermesModel),
        )
        val dedicatedDefaultId = hermesProfileAssistantId(hermesProvider.id, "default")
        val localAssistantId = Uuid.random()
        val settings = Settings(
            assistantId = DEFAULT_ASSISTANT_ID,
            chatModelId = hermesModel.id,
            providers = listOf(hermesProvider),
            assistants = listOf(
                Assistant(
                    id = DEFAULT_ASSISTANT_ID,
                    name = "",
                    chatModelId = hermesModel.id,
                    hermesProviderId = hermesProvider.id,
                    hermesProfileName = "default",
                ),
                Assistant(
                    id = SECONDARY_DEFAULT_ASSISTANT_ID,
                    name = "",
                    chatModelId = null,
                ),
                Assistant(
                    id = dedicatedDefaultId,
                    name = "珑",
                    chatModelId = hermesModel.id,
                    hermesProviderId = hermesProvider.id,
                    hermesProfileName = "default",
                ),
                Assistant(
                    id = localAssistantId,
                    name = "本地翻译官",
                    chatModelId = null,
                ),
            ),
        )

        val plan = dedupeHermesProfileAssistants(
            settings = settings,
            conversationCounts = mapOf(
                DEFAULT_ASSISTANT_ID to 1,
                dedicatedDefaultId to 4,
            ),
        )

        assertTrue(plan.hasChanges)
        assertEquals(2, plan.settings.assistants.size)
        assertEquals(dedicatedDefaultId, plan.settings.assistantId)
        assertEquals(dedicatedDefaultId, plan.mergedIdMap[DEFAULT_ASSISTANT_ID])
        assertEquals(dedicatedDefaultId, plan.mergedIdMap[SECONDARY_DEFAULT_ASSISTANT_ID])
        assertEquals("珑", plan.settings.assistants.first { it.id == dedicatedDefaultId }.name)
        assertNotNull(plan.settings.assistants.firstOrNull { it.id == localAssistantId })
    }

    @Test
    fun `HermesSessionRegistry preserves local-created conversation id without duplicating on server sync`() {
        val storage = InMemoryRegistryStorage()
        val registry = HermesSessionRegistry(storage)
        val providerId = Uuid.random()
        val localConvId = Uuid.random()

        // Local new chat creates server session S1
        registry.bind(localConvId, providerId, "default", "server-s1", syncedFromServer = false)

        // Subsequent drawer sync must reuse localConvId instead of generating a second deterministic id
        val resolved = registry.resolveOrRegisterSynced(providerId, "default", "server-s1")
        assertEquals(localConvId, resolved)
        assertEquals("server-s1", registry.getByConversationId(localConvId)?.serverSessionId)

        // Purely remote session S2 gets deterministic UUID and survives reload from storage
        val remoteConvId = registry.resolveOrRegisterSynced(providerId, "coder", "server-s2")
        assertEquals(hermesConversationId(providerId, "coder", "server-s2"), remoteConvId)

        val reloaded = HermesSessionRegistry(storage)
        assertEquals(localConvId, reloaded.findConversationId(providerId, "default", "server-s1"))
        assertEquals(remoteConvId, reloaded.findConversationId(providerId, "coder", "server-s2"))
        assertEquals(1, reloaded.listSyncedBindings(providerId, "coder").size)

        reloaded.removeByConversationId(remoteConvId)
        assertNull(reloaded.getByConversationId(remoteConvId))
        assertTrue(reloaded.listSyncedBindings(providerId, "coder").isEmpty())
    }

    @Test
    fun `toNativeConversationStub maps title, preview fallback, timestamps, and pinned status`() {
        val modelId = Uuid.random()
        val convId = Uuid.random()
        val summary = HermesSessionSummary(
            id = "sess-42",
            title = "",
            preview = "第一行预览文本\n第二行",
            startedAt = 1_700_000_000.0,
            lastActive = 1_700_003_600.0,
            messageCount = 12,
            source = "desktop",
            pinned = true,
        )
        val stub = summary.toNativeConversationStub(convId, DEFAULT_ASSISTANT_ID, modelId)
        assertEquals("第一行预览文本", stub.title)
        assertEquals(1_700_000_000_000L, stub.createAt.toEpochMilli())
        assertEquals(1_700_003_600_000L, stub.updateAt.toEpochMilli())
        assertTrue(stub.isPinned)
        assertTrue(stub.messageNodes.isEmpty())
        assertEquals(modelId, stub.config?.chatModelId)
    }

    @Test
    fun `dedupeAndOrderHermesRows merges overlapping pages cleanly in ascending row id order`() {
        val page2Older = listOf(
            buildJsonObject { put("id", 443); put("role", "user"); put("content", "older") },
            buildJsonObject { put("id", 471); put("role", "user"); put("content", "overlap-1") },
            buildJsonObject { put("id", 472); put("role", "assistant"); put("content", "overlap-2") },
        )
        val page1Recent = listOf(
            buildJsonObject { put("id", 471); put("role", "user"); put("content", "overlap-1") },
            buildJsonObject { put("id", 472); put("role", "assistant"); put("content", "overlap-2") },
            buildJsonObject { put("id", 500); put("role", "assistant"); put("content", "newest") },
        )

        val merged = dedupeAndOrderHermesRows(page2Older + page1Recent)
        assertEquals(listOf("443", "471", "472", "500"), merged.map { it["id"].toString() })
    }

    @Test
    fun `hermesWorkspaceFolderId is deterministic per assistant and workspace name`() {
        val otherAssistant = Uuid.random()
        val id1 = hermesWorkspaceFolderId(DEFAULT_ASSISTANT_ID, "testproject")
        val id2 = hermesWorkspaceFolderId(DEFAULT_ASSISTANT_ID, " testproject ")
        val idDifferentName = hermesWorkspaceFolderId(DEFAULT_ASSISTANT_ID, "other")
        val idDifferentAssistant = hermesWorkspaceFolderId(otherAssistant, "testproject")

        assertEquals(id1, id2)
        assertNotEquals(id1, idDifferentName)
        assertNotEquals(id1, idDifferentAssistant)
    }

    @Test
    fun `toNativeConversationStub propagates workspace folderId and registry tracks syncedWorkspace`() {
        val storage = InMemoryRegistryStorage()
        val registry = HermesSessionRegistry(storage)
        val providerId = Uuid.random()
        val modelId = Uuid.random()
        val folderId = hermesWorkspaceFolderId(DEFAULT_ASSISTANT_ID, "testproject")

        val convId = registry.resolveOrRegisterSynced(
            providerId = providerId,
            profileKey = "default",
            serverSessionId = "server-ws-1",
            syncedWorkspace = "testproject",
        )
        assertEquals("testproject", registry.getByRemoteKey(providerId, "default", "server-ws-1")?.syncedWorkspace)

        val stub = HermesSessionSummary(
            id = "server-ws-1",
            title = "Workspace Chat",
            preview = "",
            startedAt = 1_700_000_000.0,
            messageCount = 2,
            workspace = "testproject",
        ).toNativeConversationStub(
            conversationId = convId,
            assistantId = DEFAULT_ASSISTANT_ID,
            modelId = modelId,
            folderId = folderId,
        )
        assertEquals(folderId, stub.folderId)

        // When server later clears workspace, registry reflects null after reload
        registry.resolveOrRegisterSynced(
            providerId = providerId,
            profileKey = "default",
            serverSessionId = "server-ws-1",
            syncedWorkspace = null,
        )
        val reloaded = HermesSessionRegistry(storage)
        assertNull(reloaded.getByRemoteKey(providerId, "default", "server-ws-1")?.syncedWorkspace)
    }
}

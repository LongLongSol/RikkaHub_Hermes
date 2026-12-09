package me.rerere.rikkahub.data.repository

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import me.rerere.rikkahub.data.db.dao.ConversationDAO
import me.rerere.rikkahub.data.db.dao.FolderDAO
import me.rerere.rikkahub.data.db.entity.FolderEntity
import me.rerere.rikkahub.data.model.Folder
import java.time.Instant
import kotlin.uuid.Uuid

class FolderRepository(
    private val folderDAO: FolderDAO,
    private val conversationDAO: ConversationDAO,
) {
    fun getFoldersOfAssistant(assistantId: Uuid): Flow<List<Folder>> {
        return folderDAO.getFoldersOfAssistant(assistantId.toString())
            .map { list -> list.map { it.toFolder() } }
    }

    suspend fun getFoldersOfAssistantOnce(assistantId: Uuid): List<Folder> {
        return folderDAO.getFoldersOfAssistantOnce(assistantId.toString()).map { it.toFolder() }
    }

    suspend fun getFolderById(id: Uuid): Folder? {
        return folderDAO.getFolderById(id.toString())?.toFolder()
    }

    suspend fun findFolderByName(assistantId: Uuid, name: String): Folder? {
        val trimmed = name.trim()
        if (trimmed.isEmpty()) return null
        return folderDAO.getFolderByName(assistantId.toString(), trimmed)?.toFolder()
    }

    /**
     * 按名称查找或自动创建助手下的文件夹（项目）。
     * 若已存在同名文件夹则直接复用；否则在首次创建时使用 [preferredId]（如有）保证同步幂等。
     */
    suspend fun getOrCreateFolder(
        assistantId: Uuid,
        name: String,
        preferredId: Uuid? = null,
    ): Folder {
        val trimmed = name.trim()
        require(trimmed.isNotEmpty()) { "Folder name must not be blank" }
        val existingByName = folderDAO.getFolderByName(assistantId.toString(), trimmed)?.toFolder()
        if (existingByName != null) return existingByName
        if (preferredId != null) {
            val existingById = folderDAO.getFolderById(preferredId.toString())?.toFolder()
            if (existingById != null && existingById.assistantId == assistantId) {
                if (existingById.name != trimmed) {
                    folderDAO.rename(existingById.id.toString(), trimmed)
                    return existingById.copy(name = trimmed)
                }
                return existingById
            }
        }
        val folder = Folder(
            id = preferredId ?: Uuid.random(),
            assistantId = assistantId,
            name = trimmed,
            createAt = Instant.now(),
        )
        folderDAO.insert(folder.toEntity())
        return folder
    }

    suspend fun createFolder(assistantId: Uuid, name: String): Folder {
        val folder = Folder(
            assistantId = assistantId,
            name = name,
            createAt = Instant.now(),
        )
        folderDAO.insert(folder.toEntity())
        return folder
    }

    suspend fun renameFolder(id: Uuid, name: String) {
        folderDAO.rename(id.toString(), name)
    }

    suspend fun reassignAssistant(sourceAssistantId: Uuid, targetAssistantId: Uuid): Int {
        if (sourceAssistantId == targetAssistantId) return 0
        return folderDAO.reassignAssistant(
            sourceAssistantId = sourceAssistantId.toString(),
            targetAssistantId = targetAssistantId.toString(),
        )
    }

    /**
     * 删除文件夹，先把归属该文件夹的会话 folder_id 清空，再删除文件夹本身（不影响会话）。
     */
    suspend fun deleteFolder(id: Uuid) {
        conversationDAO.clearFolder(id.toString())
        folderDAO.deleteById(id.toString())
    }
}

private fun FolderEntity.toFolder(): Folder = Folder(
    id = Uuid.parse(id),
    assistantId = Uuid.parse(assistantId),
    name = name,
    sortIndex = sortIndex,
    createAt = Instant.ofEpochMilli(createAt),
)

private fun Folder.toEntity(): FolderEntity = FolderEntity(
    id = id.toString(),
    assistantId = assistantId.toString(),
    name = name,
    sortIndex = sortIndex,
    createAt = createAt.toEpochMilli(),
)

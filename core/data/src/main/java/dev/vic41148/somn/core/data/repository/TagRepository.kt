package dev.vic41148.somn.core.data.repository

import dev.vic41148.somn.core.data.database.dao.TagDao
import dev.vic41148.somn.core.data.database.entity.SessionTagEntity
import dev.vic41148.somn.core.data.database.entity.TagEntity
import kotlinx.coroutines.flow.Flow
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class TagRepository @Inject constructor(
    private val tagDao: TagDao
) {

    suspend fun createTag(name: String, category: String, color: Long, icon: String): Long {
        return tagDao.insert(TagEntity(name = name, category = category, color = color, icon = icon))
    }

    /**
     * R4 tag taxonomy: the built-in set Oura's 100+ tags gesture at, trimmed to a dozen
     * that actually move sleep. Idempotent, inserts only names the user does not already
     * have (custom or debug-seeded), so it is safe to call on every cold start.
     *
     * @return how many defaults were inserted.
     */
    suspend fun ensureDefaultTags(): Int {
        val existing = tagDao.getAllNames().toSet()
        var inserted = 0
        DEFAULT_TAGS.forEach { spec ->
            if (!existing.contains(spec.name)) {
                tagDao.insert(
                    TagEntity(
                        name = spec.name,
                        category = spec.category,
                        color = spec.color,
                        icon = spec.icon,
                        isArchived = spec.isArchived
                    )
                )
                inserted++
            }
        }
        return inserted
    }

    suspend fun updateTag(tag: TagEntity) {
        tagDao.update(tag)
    }

    suspend fun deleteTag(tag: TagEntity) {
        tagDao.delete(tag)
    }

    fun observeActiveTags(): Flow<List<TagEntity>> {
        return tagDao.observeAllActive()
    }

    fun observeAllTags(): Flow<List<TagEntity>> {
        return tagDao.observeAll()
    }

    suspend fun addTagToSession(sessionId: Long, tagId: Long) {
        tagDao.insertSessionTag(SessionTagEntity(sessionId, tagId))
    }

    suspend fun removeTagFromSession(sessionId: Long, tagId: Long) {
        tagDao.removeSessionTag(sessionId, tagId)
    }

    fun observeTagsForSession(sessionId: Long): Flow<List<TagEntity>> {
        return tagDao.observeTagsForSession(sessionId)
    }

    fun observeSessionTagCount(): Flow<Int> {
        return tagDao.observeSessionTagCount()
    }

    suspend fun getTagsForSession(sessionId: Long): List<TagEntity> {
        return tagDao.getTagsForSession(sessionId)
    }
}

/** Specification for a built-in default tag. Shared with [BackupRepository.hasUserData] (F-07). */
internal data class DefaultTagSpec(
    val name: String,
    val category: String,
    val icon: String,
    val color: Long = 0xFF6200EE,
    val isArchived: Boolean = false
)

/** Name, category, icon; colors stay the default pill tint and isArchived stays false. */
internal val DEFAULT_TAGS: List<DefaultTagSpec> = listOf(
    DefaultTagSpec("Late meal", "Food & drink", "dinner_dining"),
    DefaultTagSpec("Alcohol-free day", "Food & drink", "no_drinks"),
    DefaultTagSpec("Caffeine-free day", "Food & drink", "coffee_off"),
    DefaultTagSpec("Travel", "Environment", "flight"),
    DefaultTagSpec("Screen time", "Environment", "smartphone"),
    DefaultTagSpec("Sauna", "Recovery", "sauna"),
    DefaultTagSpec("Nap", "Recovery", "bedtime"),
    DefaultTagSpec("Melatonin", "Recovery", "medication"),
    DefaultTagSpec("Illness", "Health", "sick"),
    DefaultTagSpec("Pain", "Health", "healing"),
    DefaultTagSpec("Stressful day", "Mind", "psychology"),
    DefaultTagSpec("Wind-down", "Mind", "self_improvement")
)

internal val DEFAULT_TAG_SPECS: Set<DefaultTagSpec> = DEFAULT_TAGS.toSet()

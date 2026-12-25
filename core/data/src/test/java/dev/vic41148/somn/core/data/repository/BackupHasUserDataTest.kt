package dev.vic41148.somn.core.data.repository

import android.content.Context
import androidx.room.Room
import com.google.common.truth.Truth.assertThat
import dev.vic41148.somn.core.data.backup.EncryptionUtils
import dev.vic41148.somn.core.data.backup.PortableCrypto
import dev.vic41148.somn.core.data.database.DatabaseKeyManager
import dev.vic41148.somn.core.data.database.SleepDatabase
import dev.vic41148.somn.core.data.database.entity.TagEntity
import dev.vic41148.somn.core.data.database.entity.UserProfileEntity
import dev.vic41148.somn.core.domain.model.Alarm
import dev.vic41148.somn.core.domain.repository.AlarmScheduler
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/**
 * Regression tests for F-07: untouched built-in tags seeded by Habits must not count as user
 * data, while any custom, renamed, edited, archived, or duplicated tag IS user data even when
 * no session_tags rows exist.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BackupHasUserDataTest {

    private lateinit var context: Context
    private lateinit var database: SleepDatabase
    private lateinit var tagRepository: TagRepository
    private lateinit var backupRepository: BackupRepository

    private object NoopScheduler : AlarmScheduler {
        override fun schedule(alarm: Alarm) = Unit
        override fun cancel(alarmId: Long) = Unit
    }

    @Before
    fun setUp() {
        context = RuntimeEnvironment.getApplication()
        database = Room.inMemoryDatabaseBuilder(context, SleepDatabase::class.java)
            .allowMainThreadQueries()
            .build()
        tagRepository = TagRepository(database.tagDao())
        val encryption = EncryptionUtils()
        backupRepository = BackupRepository(
            context = context,
            preferencesRepository = SomnPreferencesRepository(context, encryption),
            database = database,
            portableCrypto = PortableCrypto(),
            keyManager = DatabaseKeyManager(context, encryption),
            alarmScheduler = NoopScheduler
        )
    }

    @After
    fun tearDown() {
        database.close()
    }

    @Test
    fun untouchedDefaultTagsAndProfile_doNotCountAsUserData() = runBlocking {
        assertThat(backupRepository.hasUserData()).isFalse()

        database.userProfileDao().upsert(UserProfileEntity(onboardingCompleted = true))
        val inserted = tagRepository.ensureDefaultTags()
        assertThat(inserted).isEqualTo(DEFAULT_TAGS.size)

        assertThat(backupRepository.hasUserData()).isFalse()
    }

    @Test
    fun customTagWithoutSessionLinks_countsAsUserData() = runBlocking {
        tagRepository.ensureDefaultTags()
        tagRepository.createTag(
            name = "Herbal tea",
            category = "Food & drink",
            color = 0xFF6200EE,
            icon = "local_cafe"
        )
        assertThat(backupRepository.hasUserData()).isTrue()
    }

    @Test
    fun renamedDefaultTagWithoutSessionLinks_countsAsUserData() = runBlocking {
        tagRepository.ensureDefaultTags()
        val first = tagRepository.observeAllTags().first().first()
        tagRepository.updateTag(first.copy(name = "Dinner after 9pm"))

        assertThat(backupRepository.hasUserData()).isTrue()
    }

    @Test
    fun editedDefaultTagColorOrCategoryWithoutSessionLinks_countsAsUserData() = runBlocking {
        tagRepository.ensureDefaultTags()
        val first = tagRepository.observeAllTags().first().first()
        tagRepository.updateTag(first.copy(color = 0xFF00AAFF))

        assertThat(backupRepository.hasUserData()).isTrue()
    }

    @Test
    fun archivedDefaultTagWithoutSessionLinks_countsAsUserData() = runBlocking {
        tagRepository.ensureDefaultTags()
        val first = tagRepository.observeAllTags().first().first()
        tagRepository.updateTag(first.copy(isArchived = true))

        assertThat(backupRepository.hasUserData()).isTrue()
    }

    @Test
    fun duplicateDefaultTagRow_countsAsUserData() = runBlocking {
        tagRepository.ensureDefaultTags()
        val first = DEFAULT_TAGS.first()
        database.tagDao().insert(
            TagEntity(
                name = first.name,
                category = first.category,
                color = first.color,
                icon = first.icon,
                isArchived = false
            )
        )
        assertThat(backupRepository.hasUserData()).isTrue()
    }
}

package dev.vic41148.somn.core.data.database.dao

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import dev.vic41148.somn.core.data.database.entity.HcTombstoneEntity

@Dao
interface HcTombstoneDao {

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(tombstone: HcTombstoneEntity)

    @Query("SELECT * FROM hc_tombstones ORDER BY deletedAt ASC")
    suspend fun getAll(): List<HcTombstoneEntity>

    @Query("DELETE FROM hc_tombstones WHERE clientRecordId = :clientRecordId")
    suspend fun deleteByClientRecordId(clientRecordId: String)

    @Query("DELETE FROM hc_tombstones")
    suspend fun deleteAll()
}

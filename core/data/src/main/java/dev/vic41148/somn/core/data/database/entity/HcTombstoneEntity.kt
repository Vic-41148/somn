package dev.vic41148.somn.core.data.database.entity

import androidx.room.Entity
import androidx.room.PrimaryKey

/**
 * Pending Health Connect deletion tombstone (4.1 / 4.2, #114).
 * Stored inside the same transaction as session deletion so an offline or
 * unauthorized device reconciles the deletion on the next foreground pass.
 */
@Entity(tableName = "hc_tombstones")
data class HcTombstoneEntity(
    @PrimaryKey
    val clientRecordId: String,
    val version: Long,
    val deletedAt: Long
)

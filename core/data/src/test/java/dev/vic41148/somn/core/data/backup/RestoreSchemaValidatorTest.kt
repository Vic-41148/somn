package dev.vic41148.somn.core.data.backup

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * F-R3: a restore candidate is refused when its schema version cannot be opened by
 * this build. Newer than us means Room would throw on every launch; version 0/1
 * means the destructive-migration path would wipe the restored data on first open.
 */
class RestoreSchemaValidatorTest {

    private val current = 14
    private val required = RestoreSchemaValidator.REQUIRED_TABLES

    @Test
    fun currentAndOldestSupportedVersionsPass() {
        assertThat(RestoreSchemaValidator.validate(current, required, current)).isNull()
        assertThat(RestoreSchemaValidator.validate(2, required, current)).isNull()
    }

    @Test
    fun newerSchemaIsRefused() {
        assertThat(RestoreSchemaValidator.validate(current + 1, required, current))
            .isEqualTo(RestoreSchemaValidator.Rejection.TOO_NEW)
    }

    @Test
    fun versionZeroAndOneAreRefused() {
        assertThat(RestoreSchemaValidator.validate(1, required, current))
            .isEqualTo(RestoreSchemaValidator.Rejection.TOO_OLD)
        assertThat(RestoreSchemaValidator.validate(0, required, current))
            .isEqualTo(RestoreSchemaValidator.Rejection.TOO_OLD)
    }

    @Test
    fun missingRequiredTablesAreRefusedEvenAtTheCurrentVersion() {
        // A zero-table file slips past an allowlist-only check; requiring the tables
        // every supported schema has keeps it from replacing the live database.
        assertThat(RestoreSchemaValidator.validate(current, emptySet(), current))
            .isEqualTo(RestoreSchemaValidator.Rejection.MISSING_TABLES)
        assertThat(RestoreSchemaValidator.validate(current, required - "alarms", current))
            .isEqualTo(RestoreSchemaValidator.Rejection.MISSING_TABLES)
    }
}

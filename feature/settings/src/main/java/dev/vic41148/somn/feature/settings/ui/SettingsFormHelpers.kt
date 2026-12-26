package dev.vic41148.somn.feature.settings.ui

/**
 * Reconciles a locally buffered NAS form field with an asynchronous DataStore emission:
 * while the user has not edited the field (![dirty]), persisted emissions hydrate the
 * buffer even when DataStore overrides a non-empty default (e.g. port 443 -> 8443, path
 * "/somn" -> "/backups"); once the user starts typing, their draft wins (F-41).
 */
internal fun syncNasField(current: String, stored: String, dirty: Boolean): String =
    if (dirty) current else stored

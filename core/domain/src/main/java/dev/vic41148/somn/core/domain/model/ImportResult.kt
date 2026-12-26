package dev.vic41148.somn.core.domain.model

/**
 * One importer problem, as a kind plus its counts, never a finished sentence.
 * The UI layer turns each kind into a localized string, so wording lives in
 * resources and this layer stays language-free.
 */
sealed interface ImportWarning {
    /** The picked file held no rows at all. */
    data object EmptyFile : ImportWarning

    /** The header has no From/To columns, so this is not a Sleep as Android export. */
    data object MissingFromToColumns : ImportWarning

    /** [count] rows could not be imported, see the per-row warnings below this summary. */
    data class SkippedRows(val count: Int) : ImportWarning

    /** One row at [rowNumber] (1-based, header is row 1) had unparseable From/To dates. */
    data class UnparseableRow(val rowNumber: Int) : ImportWarning

    /** [count] repeated header rows embedded in the file were ignored, normal for this format. */
    data class RepeatedHeaderRows(val count: Int) : ImportWarning
}

/**
 * DATA-02: outcome of a [dev.vic41148.somn.core.domain.usecase.ImportSleepAsAndroidUseCase] run.
 * Import from a third-party format is inherently lossy, this is surfaced to the user rather
 * than silently swallowed, per the project's own research findings on Sleep as Android's
 * undocumented/drifting export schema (no official spec, community-reverse-engineered only).
 */
data class ImportResult(
    val sessions: List<SleepSession>,
    val skippedRowCount: Int,
    val warnings: List<ImportWarning>
) {
    val importedCount: Int get() = sessions.size
}

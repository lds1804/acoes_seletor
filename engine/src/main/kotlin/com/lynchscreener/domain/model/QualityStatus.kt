package com.lynchscreener.domain.model

/**
 * Integrity status assigned by [com.lynchscreener.domain.DataQualityGate]
 * before any scoring takes place.
 */
enum class QualityStatus(val label: String) {
    /** Clean raw series and coherent accounting identities. */
    VALID("Válido"),

    /** Scored with full transparency; investor must inspect the raised flags. */
    WARNING("Atenção"),

    /** Excluded from cross-sectional percentiles and main ranking. */
    QUARANTINED("Quarentena");

    companion object {
        fun fromName(raw: String?): QualityStatus =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: VALID
    }
}

/**
 * Explicit data-integrity and earnings-quality diagnostics.
 *
 * Quarantine reasons block an asset from entering percentile distributions;
 * warning reasons remain visible without hiding the issue.
 */
enum class QualityFlag(
    val code: String,
    val label: String,
    val quarantines: Boolean,
) {
    // --- Quarantine triggers ---
    MISSING_PRICE("MISSING_PRICE", "Sem cotação", true),
    MISSING_SHARES("MISSING_SHARES", "Sem ações", true),
    MISSING_REVENUE("MISSING_REVENUE", "Sem receita", true),
    MISSING_NET_INCOME("MISSING_NET_INCOME", "Sem lucro TTM", true),
    MISSING_EQUITY("MISSING_EQUITY", "Sem patrimônio", true),
    INSUFFICIENT_HISTORY("INSUFFICIENT_HISTORY", "Série < 3 anos", true),
    IDENTITY_MISMATCH("IDENTITY_MISMATCH", "Erro P/L vs P/VP/ROE", true),
    UNADJUSTED_SHARE_JUMP("UNADJUSTED_SHARE_JUMP", "Salto de ações sem split", true),

    // --- Warning triggers ---
    LOW_CASH_CONVERSION("LOW_CASH_CONVERSION", "FCF/Lucro < 60%", false),
    NEGATIVE_OR_TINY_EQUITY("NEGATIVE_OR_TINY_EQUITY", "PL negativo/esmagado", false),
    DECELERATING_MOMENTUM("DECELERATING_MOMENTUM", "Desaceleração operacional", false),
    LOSS_IN_SERIES("LOSS_IN_SERIES", "Prejuízo na série", false),
    MISSING_CASHFLOW_DATA("MISSING_CASHFLOW_DATA", "Sem DFC/CapEx", false),
    MISSING_DEBT_DATA("MISSING_DEBT_DATA", "Sem dívida/caixa", false),
    NEGATIVE_TTM_EARNINGS("NEGATIVE_TTM_EARNINGS", "Prejuízo TTM", false);

    companion object {
        fun fromCodes(raw: String?): List<QualityFlag> {
            if (raw.isNullOrBlank()) return emptyList()
            val wanted = raw.split(',').map { it.trim() }.filter { it.isNotEmpty() }.toSet()
            return entries.filter { it.code in wanted }
        }

        fun toCodes(flags: List<QualityFlag>): String? =
            if (flags.isEmpty()) null else flags.distinct().joinToString(",") { it.code }
    }
}

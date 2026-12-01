package com.lynchscreener.domain.model

/**
 * Fundamental accounting regime of an issuer.
 *
 * - [NON_FINANCIAL]: industrial, tech, retail, healthcare, telecom, services,
 *   utilities, and financial intermediaries that carry ordinary corporate debt
 *   (brokers, exchanges, payment processors, holdings).
 * - [FINANCIAL]: banks and insurers where deposits / technical provisions are
 *   operating liabilities (debt / EV / ROIC rules do not apply).
 * - [CYCLICAL]: commodity, steel, mining, oil & gas, pulp & paper, chemical,
 *   auto, airline, and agribusiness issuers evaluated on normalized cycle EBIT.
 */
enum class AssetClass {
    NON_FINANCIAL,
    FINANCIAL,
    CYCLICAL,
    REIT;

    companion object {
        fun fromName(raw: String?): AssetClass =
            entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: NON_FINANCIAL
    }
}

/**
 * Deterministic classifier from sector / industry metadata to [AssetClass].
 * Pure Kotlin, zero Android dependencies.
 */
object AssetClassClassifier {

    private val FINANCIAL_EXCLUDED_KEYWORDS = listOf(
        "corretora de seguros", "corretoras de seguros", "insurance broker",
        "serviços financeiros diversos", "servicos financeiros diversos",
        "meios de pagamento", "pagamento", "payment",
        "gestão de recursos", "gestao de recursos", "asset management",
        "capital markets", "bolsa", "exchange", "securitizadora",
        "exploração de imóveis", "exploracao de imoveis", "real estate", "reit",
        "holding", "participações", "participacoes",
    )

    private val BANK_KEYWORDS = listOf(
        "banco", "bancos", "bancário", "bancario",
        "intermediários financeiros", "intermediarios financeiros",
        "bank", "banks", "consumer finance", "diversified financial",
    )

    private val INSURER_KEYWORDS = listOf(
        "seguradora", "seguradoras", "insurance", "resseguro", "previdência", "previdencia",
    )

    private val CYCLICAL_KEYWORDS = listOf(
        "materia", "materials", "energy", "oil", "petróleo", "petroleo",
        "mining", "mineração", "mineracao", "steel", "aço", "aco",
        "siderurg", "metal", "commodit", "papel", "celulose", "madeira",
        "petroquim", "petroq", "químic", "quimic", "chemical",
        "automobil", "montadora", "automóve", "automove", "autopeç", "autopec",
        "auto manufacturers", "auto parts",
        "veículos", "veiculos", "airline", "aére", "aere", "avia",
        "agro", "fertiliz", "semiconductor",
    )

    private val REIT_EXCLUDED_KEYWORDS = listOf(
        "real estate services", "real estate management",
        "real estate development", "real estate brokerage",
    )

    private val REIT_KEYWORDS = listOf(
        "real estate", "reit", "exploração de imóveis", "exploracao de imoveis",
        "shopping", "imobiliári", "imobiliari",
    )

    fun classify(sector: String?, industry: String? = null): AssetClass {
        if (isReit(sector, industry)) return AssetClass.REIT
        if (isFinancial(sector, industry)) return AssetClass.FINANCIAL
        if (isCyclical(sector, industry)) return AssetClass.CYCLICAL
        return AssetClass.NON_FINANCIAL
    }

    fun isReit(sector: String?, industry: String? = null): Boolean {
        val s = sector?.lowercase().orEmpty()
        val ind = industry?.lowercase().orEmpty()
        if (s.isBlank() && ind.isBlank()) return false
        if (REIT_EXCLUDED_KEYWORDS.any { s.contains(it) || ind.contains(it) }) return false
        return REIT_KEYWORDS.any { s.contains(it) || ind.contains(it) }
    }

    fun isFinancial(sector: String?, industry: String? = null): Boolean {
        val s = sector?.lowercase().orEmpty()
        val ind = industry?.lowercase().orEmpty()
        if (s.isBlank() && ind.isBlank()) return false
        if (FINANCIAL_EXCLUDED_KEYWORDS.any { ind.contains(it) || s.contains(it) }) return false
        if (BANK_KEYWORDS.any { s.contains(it) || ind.contains(it) }) return true
        if (INSURER_KEYWORDS.any { s.contains(it) || ind.contains(it) }) return true
        val generic = setOf("financials", "financial", "financeiro", "financeira")
        return ind.isBlank() && s in generic
    }

    fun isCyclical(sector: String?, industry: String? = null): Boolean {
        val s = sector?.lowercase().orEmpty()
        val ind = industry?.lowercase().orEmpty()
        if (s.isBlank() && ind.isBlank()) return false
        return CYCLICAL_KEYWORDS.any { s.contains(it) || ind.contains(it) }
    }
}

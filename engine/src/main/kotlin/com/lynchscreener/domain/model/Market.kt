package com.lynchscreener.domain.model

/** Exchange universe. */
enum class Market(val code: String) {
    BR("BR"),
    US("US");

    companion object {
        fun fromCode(code: String): Market = when (code.trim().uppercase()) {
            "US" -> US
            "BR", "B3" -> BR
            else -> entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: BR
        }
    }
}

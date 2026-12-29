package com.stavemusic.player.data

/**
 * Sanitizzatore puro per query SQLite FTS4 `MATCH`.
 *
 * Previene `SQLiteException` su query reali contenenti caratteri speciali (`-`, `'`, `"`,
 * `/`, `:`, `*`, `^`, parentesi) o operatori booleani FTS4 (`AND`, `OR`, `NOT`, `NEAR`),
 * preservando al contempo i caratteri Unicode accentati (`Édith`, `Måneskin`) compatibilmente
 * con il tokenizer FTS4 di default.
 */
object FtsQuerySanitizer {
    private val TOKEN_REGEX = Regex("[\\p{L}\\p{N}]+")
    private const val MAX_TOKENS = 16

    /**
     * Converte una query utente libera in un'espressione FTS4 `MATCH` sicura.
     *
     * Ogni token alfanumerico estratto viene racchiuso tra doppi apici con wildcard di
     * prefisso (`"token*"`), così anche parole chiave riservate (`AND`, `OR`, `NOT`, `NEAR`)
     * vengono ricercate letteralmente senza essere interpretate come operatori booleani.
     *
     * @return Espressione FTS4 valida, oppure stringa vuota se la query non contiene
     *         alcun token ricercabile (in tal caso il chiamante deve saltare `MATCH`).
     */
    fun sanitizeForFts4Match(rawQuery: String): String {
        if (rawQuery.isBlank()) return ""
        val tokens = TOKEN_REGEX.findAll(rawQuery)
            .map { it.value }
            .filter { it.isNotEmpty() }
            .take(MAX_TOKENS)
            .toList()
        if (tokens.isEmpty()) return ""
        return tokens.joinToString(" ") { "\"$it*\"" }
    }
}

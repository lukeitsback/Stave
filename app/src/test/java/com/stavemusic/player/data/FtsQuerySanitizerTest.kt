package com.stavemusic.player.data

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Regression test per F-03: sanitizzazione query FTS4 `MATCH`.
 */
class FtsQuerySanitizerTest {

    @Test
    fun plainMultiWordQueryFormatsPrefixQuotedTokens() {
        assertEquals(
            "\"Bohemian*\" \"Rhapsody*\"",
            FtsQuerySanitizer.sanitizeForFts4Match("  Bohemian   Rhapsody  ")
        )
    }

    @Test
    fun hyphensSlashesAndApostrophesAreSplitSafely() {
        assertEquals(
            "\"AC*\" \"DC*\" \"24*\" \"7*\"",
            FtsQuerySanitizer.sanitizeForFts4Match("AC-DC 24/7")
        )
        assertEquals(
            "\"Don*\" \"t*\" \"Stop*\" \"Live*\"",
            FtsQuerySanitizer.sanitizeForFts4Match("Don't Stop \"Live\"")
        )
        assertEquals(
            "\"self*\" \"titled*\"",
            FtsQuerySanitizer.sanitizeForFts4Match("self-titled")
        )
    }

    @Test
    fun specialOperatorsColonWildcardCaretParensCannotBreakMatchSyntax() {
        assertEquals(
            "\"artist*\" \"Queen*\" \"Remix*\"",
            FtsQuerySanitizer.sanitizeForFts4Match("artist:Queen (Remix) * ^")
        )
    }

    @Test
    fun booleanAndProximityKeywordsAreQuotedAsLiteralTerms() {
        assertEquals(
            "\"Love*\" \"AND*\" \"Hate*\" \"OR*\" \"NOT*\" \"NEAR*\" \"3*\"",
            FtsQuerySanitizer.sanitizeForFts4Match("Love AND Hate OR NOT NEAR/3")
        )
        assertEquals("\"OR*\"", FtsQuerySanitizer.sanitizeForFts4Match("OR"))
        assertEquals("\"NOT*\"", FtsQuerySanitizer.sanitizeForFts4Match("NOT"))
        assertEquals("\"AND*\"", FtsQuerySanitizer.sanitizeForFts4Match("AND"))
    }

    @Test
    fun blankAndPunctuationOnlyQueriesReturnEmptyString() {
        assertEquals("", FtsQuerySanitizer.sanitizeForFts4Match(""))
        assertEquals("", FtsQuerySanitizer.sanitizeForFts4Match("   \t\n "))
        assertEquals("", FtsQuerySanitizer.sanitizeForFts4Match("--- \"\" '' () * ^ : / !?"))
    }

    @Test
    fun unicodeAccentedCharactersAndCasingArePreserved() {
        assertEquals(
            "\"Édith*\" \"Piaf*\" \"Måneskin*\"",
            FtsQuerySanitizer.sanitizeForFts4Match("Édith Piaf - Måneskin")
        )
    }

    @Test
    fun excessiveTokensAreCappedToPreventFtsExpressionDepthOverflow() {
        val longQuery = (1..30).joinToString(" ") { "word$it" }
        val sanitized = FtsQuerySanitizer.sanitizeForFts4Match(longQuery)
        val expected = (1..16).joinToString(" ") { "\"word$it*\"" }
        assertEquals(expected, sanitized)
    }
}

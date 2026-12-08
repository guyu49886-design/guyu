package com.gaeul.allin.json

/**
 * Configuration object for the JSON parser. The configuration is immutable.
 */
class JSONParserConfiguration : ParserConfiguration() {

    public override fun clone(): JSONParserConfiguration = JSONParserConfiguration()

    override fun <T : ParserConfiguration?> withMaxNestingDepth(maxNestingDepth: Int): T {
        @Suppress("UNCHECKED_CAST")
        return super.withMaxNestingDepth<T>(maxNestingDepth)
    }
}
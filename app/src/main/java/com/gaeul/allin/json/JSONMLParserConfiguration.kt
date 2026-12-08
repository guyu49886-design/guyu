package com.gaeul.allin.json

/*
Public Domain.
*/

/**
 * Configuration object for the XML to JSONML parser. The configuration is immutable.
 */
class JSONMLParserConfiguration : ParserConfiguration {

    /** Default parser configuration. Does not keep strings (tries to implicitly convert values). */
    constructor() : super() {
        this.maxNestingDepth = DEFAULT_MAXIMUM_NESTING_DEPTH
    }

    /**
     * Configure the parser string processing and use the default CDATA Tag Name as "content".
     */
    protected constructor(keepStrings: Boolean, maxNestingDepth: Int) : super(keepStrings, maxNestingDepth)

    /**
     * Provides a new instance of the same configuration.
     */
    public override fun clone(): JSONMLParserConfiguration =
        JSONMLParserConfiguration(this.keepStrings, this.maxNestingDepth)

    override fun <T : ParserConfiguration?> withKeepStrings(newVal: Boolean): T {
        @Suppress("UNCHECKED_CAST")
        return super.withKeepStrings<T>(newVal)
    }

    override fun <T : ParserConfiguration?> withMaxNestingDepth(maxNestingDepth: Int): T {
        @Suppress("UNCHECKED_CAST")
        return super.withMaxNestingDepth<T>(maxNestingDepth)
    }

    companion object {
        /** We can override the default maximum nesting depth if needed. */
        const val DEFAULT_MAXIMUM_NESTING_DEPTH: Int = ParserConfiguration.DEFAULT_MAXIMUM_NESTING_DEPTH

        /** Original Configuration of the XML to JSONML Parser. */
        @JvmField
        val ORIGINAL: JSONMLParserConfiguration = JSONMLParserConfiguration()

        /** Original configuration of the XML to JSONML Parser except that values are kept as strings. */
        @JvmField
        val KEEP_STRINGS: JSONMLParserConfiguration = JSONMLParserConfiguration().withKeepStrings(true)
    }
}
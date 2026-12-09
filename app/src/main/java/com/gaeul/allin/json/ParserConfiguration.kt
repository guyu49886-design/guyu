package com.gaeul.allin.json

/**
 * Configuration base object for parsers. The configuration is immutable.
 */
open class ParserConfiguration {
    /**
     * Specifies if values should be kept as strings (`true`), or if
     * they should try to be guessed into JSON values (numeric, boolean, string)
     */
    @JvmField
    protected var keepStrings: Boolean

    /**
     * The maximum nesting depth when parsing a document.
     */
    @JvmField
    protected var maxNestingDepth: Int

    /**
     * Constructs a new ParserConfiguration with default settings.
     */
    constructor() {
        this.keepStrings = false
        this.maxNestingDepth = DEFAULT_MAXIMUM_NESTING_DEPTH
    }

    /**
     * Constructs a new ParserConfiguration with the specified settings.
     */
    protected constructor(keepStrings: Boolean, maxNestingDepth: Int) {
        this.keepStrings = keepStrings
        this.maxNestingDepth = maxNestingDepth
    }

    /**
     * Provides a new instance of the same configuration.
     */
    protected open fun clone(): ParserConfiguration {
        // future modifications to this method should always ensure a "deep"
        // clone in the case of collections. i.e. if a Map is added as a configuration
        // item, a new map instance should be created and if possible each value in the
        // map should be cloned as well. If the values of the map are known to also
        // be immutable, then a shallow clone of the map is acceptable.
        return ParserConfiguration(keepStrings, maxNestingDepth)
    }

    /**
     * When parsing the XML into JSONML, specifies if values should be kept as strings (`true`), or if
     * they should try to be guessed into JSON values (numeric, boolean, string)
     */
    open fun isKeepStrings(): Boolean = keepStrings

    /**
     * When parsing the XML into JSONML, specifies if values should be kept as strings (`true`), or if
     * they should try to be guessed into JSON values (numeric, boolean, string)
     *
     * @return The existing configuration will not be modified. A new configuration is returned.
     */
    @Suppress("UNCHECKED_CAST")
    open fun <T : ParserConfiguration?> withKeepStrings(newVal: Boolean): T {
        val newConfig = clone() as T
        newConfig!!.keepStrings = newVal
        return newConfig
    }

    /**
     * The maximum nesting depth that the parser will descend before throwing an exception
     * when parsing the XML into JSONML.
     */
    open fun getMaxNestingDepth(): Int = maxNestingDepth

    /**
     * Defines the maximum nesting depth that the parser will descend before throwing an exception
     * when parsing the XML into JSONML. The default max nesting depth is 512, which means the parser
     * will throw a JsonException if the maximum depth is reached.
     * Using any negative value as a parameter is equivalent to setting no limit to the nesting depth.
     *
     * @return The existing configuration will not be modified. A new configuration is returned.
     */
    @Suppress("UNCHECKED_CAST")
    open fun <T : ParserConfiguration?> withMaxNestingDepth(maxNestingDepth: Int): T {
        val newConfig = clone() as T
        newConfig!!.maxNestingDepth = if (maxNestingDepth > UNDEFINED_MAXIMUM_NESTING_DEPTH) {
            maxNestingDepth
        } else {
            UNDEFINED_MAXIMUM_NESTING_DEPTH
        }
        return newConfig
    }

    companion object {
        /**
         * Used to indicate there's no defined limit to the maximum nesting depth when parsing a document.
         */
        const val UNDEFINED_MAXIMUM_NESTING_DEPTH: Int = -1

        /**
         * The default maximum nesting depth when parsing a document.
         */
        const val DEFAULT_MAXIMUM_NESTING_DEPTH: Int = 512
    }
}
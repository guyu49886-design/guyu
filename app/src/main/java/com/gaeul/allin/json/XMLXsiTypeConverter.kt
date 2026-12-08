package com.gaeul.allin.json

/*
Public Domain.
*/

/**
 * Type conversion configuration interface to be used with xsi:type attributes.
 *
 * @param <T> return type of convert method
 */
fun interface XMLXsiTypeConverter<T> {

    /**
     * Converts an XML xsi:type attribute value to the specified type [T].
     *
     * @param value The string representation of the XML xsi:type attribute value to be converted.
     * @return An object of type [T] representing the converted value.
     */
    fun convert(value: String): T
}
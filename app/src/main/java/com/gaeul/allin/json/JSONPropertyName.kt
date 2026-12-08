package com.gaeul.allin.json

/*
Public Domain.
*/

/**
 * Use this annotation on a getter method to override the Bean name
 * parser for Bean -> JSONObject mapping. A value set to empty string `""`
 * will have the Bean parser fall back to the default field name processing.
 */
@MustBeDocumented
@Retention(AnnotationRetention.RUNTIME)
@Target(AnnotationTarget.FUNCTION)
annotation class JSONPropertyName(
    /** The name of the property as to be used in the JSON Object. */
    val value: String
)

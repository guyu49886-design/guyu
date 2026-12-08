package com.gaeul.allin.json

/*
Public Domain.
 */

/**
 * The JSONException is thrown by the JSON.org classes when things are amiss.
 */
open class JSONException : RuntimeException {

    constructor(message: String?) : super(message)

    constructor(message: String?, cause: Throwable?) : super(message, cause)

    constructor(cause: Throwable?) : super(cause?.message, cause)

    companion object {
        private const val serialVersionUID = 0L
    }
}
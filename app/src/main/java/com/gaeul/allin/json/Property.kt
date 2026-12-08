package com.gaeul.allin.json

/*
Public Domain.
*/

import java.util.Properties

/**
 * Converts a Property file data into JSONObject and back.
 */
class Property {

    companion object {
        /**
         * Converts a property file object into a JSONObject. The property file object is a table of name value pairs.
         */
        @JvmStatic
        @Throws(JSONException::class)
        fun toJSONObject(properties: Properties?): JSONObject {
            // can't use the new constructor for Android support
            val jo = JSONObject()
            if (properties != null && !properties.isEmpty) {
                val enumProperties = properties.propertyNames()
                while (enumProperties.hasMoreElements()) {
                    val name = enumProperties.nextElement() as String
                    jo.put(name, properties.getProperty(name))
                }
            }
            return jo
        }

        /**
         * Converts the JSONObject into a property file object.
         */
        @JvmStatic
        @Throws(JSONException::class)
        fun toProperties(jo: JSONObject?): Properties {
            val properties = Properties()
            if (jo != null) {
                // Don't use the new entrySet API to maintain Android support
                for (key in jo.keySet()) {
                    val value = jo.opt(key)
                    if (!JSONObject.NULL.equals(value)) {
                        properties.put(key, value.toString())
                    }
                }
            }
            return properties
        }
    }
}
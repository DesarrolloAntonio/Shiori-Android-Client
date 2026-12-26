package com.desarrollodroide.data.helpers

import com.google.gson.GsonBuilder
import com.google.gson.reflect.TypeToken

object GSON {

    var gson = GsonBuilder().setLenient().create()

    inline fun <reified T> fromJson(json: String): T {
        val type = object : TypeToken<T>() {}.type
        return gson.fromJson(json, type)
    }

    fun toJson(any: Any) = gson.toJson(any)

}

package com.desarrollodroide.data.extensions

import com.desarrollodroide.data.helpers.GSON

inline fun <reified T> String.toBean() = GSON.fromJson<T>(this)

fun Any.toJson() = GSON.toJson(this)

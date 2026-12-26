package com.desarrollodroide.data.helpers

import com.google.gson.*
import com.desarrollodroide.network.model.TagDTO
import java.lang.reflect.Type

class AddTagDTOAdapter : JsonSerializer<TagDTO> {
    override fun serialize(src: TagDTO?, typeOfSrc: Type?, context: JsonSerializationContext?): JsonElement {
        val jsonObject = JsonObject()
        if (src?.name != null) {
            jsonObject.addProperty("name", src.name)
        }
        return jsonObject
    }
}

package com.desarrollodroide.model

data class User(
    val session: String,
    val token: String,
    val account: Account,
) {
    fun hasSession() = session.isNotEmpty()
}

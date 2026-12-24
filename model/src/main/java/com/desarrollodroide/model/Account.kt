package com.desarrollodroide.model

class Account(
    val id: Int = -1,
    val userName: String,
    val password: String,
    val owner: Boolean ,
    val serverUrl: String,
) {
    constructor() : this(
        id = -1,
        userName = "",
        password = "",
        owner = false,
        serverUrl = "",
    )

    /**
     * Whether the server has said that this account is not an administrator's.
     *
     * Not the same as [owner] being false, which is also what a login stores when it could not read
     * the account. Then there is no id either, and nothing is taken away from who may well be one.
     */
    val isKnownNotAdmin: Boolean get() = id > 0 && !owner

    companion object {
        val mock = Account(
            id = 1,
            userName = "user@example.com",
            password = "securePassword123",
            owner = true,
            serverUrl = "https://api.example.com",
        )
    }
}
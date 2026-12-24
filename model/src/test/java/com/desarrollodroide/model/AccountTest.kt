package com.desarrollodroide.model

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

/** Some actions need an administrator. They are taken away only from who is known not to be one. */
class AccountTest {

    private fun account(id: Int, owner: Boolean) =
        Account(id = id, userName = "qa", password = "", owner = owner, serverUrl = "")

    @Test
    fun `an account the server described as not an owner is known not to be an admin`() {
        assertTrue(account(id = 3, owner = false).isKnownNotAdmin)
    }

    @Test
    fun `an owner is an admin`() {
        assertFalse(account(id = 1, owner = true).isKnownNotAdmin)
    }

    /** The login saves the session although the account could not be read, and then says "not owner". */
    @Test
    fun `an account that was never read is not known not to be an admin`() {
        assertFalse(account(id = -1, owner = false).isKnownNotAdmin)
        assertFalse(account(id = 0, owner = false).isKnownNotAdmin)
    }
}

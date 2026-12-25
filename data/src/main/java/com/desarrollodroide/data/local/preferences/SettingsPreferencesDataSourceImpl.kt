package com.desarrollodroide.data.local.preferences

import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.*
import com.desarrollodroide.data.UserPreferences
import com.desarrollodroide.data.copy
import com.desarrollodroide.data.mapper.toProtoEntity
import com.desarrollodroide.model.Account
import com.desarrollodroide.model.User
import com.desarrollodroide.network.model.SessionDTO
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import com.desarrollodroide.data.HideTag
import com.desarrollodroide.data.RememberUserPreferences
import com.desarrollodroide.data.SystemPreferences
import com.desarrollodroide.data.helpers.ThemeMode
import com.desarrollodroide.model.Tag
import kotlinx.coroutines.flow.firstOrNull
import kotlinx.coroutines.runBlocking
import java.time.ZoneId
import java.time.ZonedDateTime

class SettingsPreferencesDataSourceImpl(
    private val dataStore: DataStore<Preferences>,
    private val protoDataStore: DataStore<UserPreferences>,
    private val rememberUserProtoDataStore: DataStore<RememberUserPreferences>,
    private val systemPreferences: DataStore<SystemPreferences>,
    private val hideTagDataStore: DataStore<HideTag>,
    // Saved passwords are the only secret here that is not short lived, so they go in encrypted.
    private val secretCipher: SecretCipher = SecretCipher(),

    ) : SettingsPreferenceDataSource {

    val THEME_MODE_KEY = stringPreferencesKey("theme_mode")
    val CATEGORIES_VISIBLE = booleanPreferencesKey("categories_visible")
    val USE_DYNAMIC_COLORS = booleanPreferencesKey("use_dynamic_colors")

    // Use with stateIn
    override val userDataStream = protoDataStore.data
        .map {
            User(
                token = it.token,
                session = it.session,
                account = Account(
                    id = it.id,
                    userName = it.username,
                    owner = it.owner,
                    password = secretCipher.decrypt(it.password),
                    serverUrl = it.url,
                )
            )
        }

    override fun getUser(): Flow<User> {
        return protoDataStore.data
            .catch {
                // Empty rather than nothing: everything that asks for the user waits for one answer.
                Log.e("SettingsPreferences", "Could not read the user", it)
                emit(UserPreferences.getDefaultInstance())
            }
            .map { preference ->
                User(
                    token = preference.token,
                    session = preference.session,
                    account = Account(
                        id = preference.id,
                        userName = preference.username,
                        owner = preference.owner,
                        password = secretCipher.decrypt(preference.password),
                        serverUrl = preference.url,
                    )
                )
            }
    }

    override suspend fun saveUser(
        session: UserPreferences,
        serverUrl: String,
        password: String,
    ) {
        protoDataStore.updateData { protoSession ->
            protoSession.copy {
                this.id = session.id
                this.username = session.username
                // Written every time, so a login stores the real value and a logout (an empty
                // session) clears whatever an earlier write left.
                this.owner = session.owner
                this.password = secretCipher.encrypt(password)
                this.session = session.session
                this.url = serverUrl
                this.token = session.token
            }
        }
    }

    override val rememberUserDataStream = rememberUserProtoDataStore.data
        .map {
            Account(
                id = it.id,
                userName = it.username,
                owner = false,
                password = secretCipher.decrypt(it.password),
                serverUrl = it.url,
            )
        }

    override fun getRememberUser(): Flow<Account> {
        return rememberUserProtoDataStore.data
            .catch {
                Log.e("SettingsPreferences", "Could not read the remembered user", it)
                emit(RememberUserPreferences.getDefaultInstance())
            }
            .map { preference ->
                Account(
                    id = preference.id,
                    userName = preference.username,
                    owner = false,
                    password = secretCipher.decrypt(preference.password),
                    serverUrl = preference.url,
                )
            }
    }

    override suspend fun saveRememberUser(
        url: String,
        userName: String,
        password: String,
    ) {
        rememberUserProtoDataStore.updateData { protoSession ->
            protoSession.copy {
                this.id = 1
                this.username = userName
                this.password = secretCipher.encrypt(password)
                this.url = url
            }
        }
    }

    override suspend fun getUrl(): String = getUser().first().account.serverUrl

    override suspend fun getSession(): String = getUser().first().session

    override suspend fun getToken(): String = getUser().first().token

    /**
     * Replaces the stored credentials with a freshly issued token, leaving username, url and
     * password alone. Both fields are written because the legacy endpoints read `session` while
     * the v1 endpoints read `token`, and a refresh only ever returns the latter.
     */
    override suspend fun updateAuthToken(token: String) {
        protoDataStore.updateData { protoSession ->
            protoSession.copy {
                this.session = token
                this.token = token
            }
        }
    }

    override suspend fun updateAccount(token: String, id: Int, owner: Boolean) {
        protoDataStore.updateData { stored ->
            if (stored.token != token) stored else stored.copy {
                this.id = id
                this.owner = owner
            }
        }
    }

    override suspend fun updateServerUrl(url: String) {
        val oldUrl = getUrl()
        protoDataStore.updateData { protoSession ->
            protoSession.copy { this.url = url }
        }
        rememberUserProtoDataStore.updateData { remembered ->
            if (remembered.url.isNotEmpty() && remembered.url.trimEnd('/') == oldUrl.trimEnd('/')) {
                remembered.copy { this.url = url }
            } else {
                remembered
            }
        }
    }

    override suspend fun resetData() {
        saveUser(
            password = "",
            session = SessionDTO(null, null, null).toProtoEntity(),
            serverUrl = "",
        )
        setHideTag(null)
        setSelectedCategories(emptyList())
        setLastSyncTimestamp(0)
        setServerVersion("")
    }

    override suspend fun resetRememberUser() {
        saveRememberUser(
            url = "",
            userName = "",
            password = ""
        )
    }

    override fun setTheme(mode: ThemeMode) {
        runBlocking {
            dataStore.edit { preferences ->
                preferences[THEME_MODE_KEY] = mode.name
            }
        }
    }

    override fun getThemeMode(): ThemeMode {
        return runBlocking {
            val preferences = dataStore.data.firstOrNull()
            val modeName = preferences?.get(THEME_MODE_KEY) ?: ThemeMode.AUTO.name
            ThemeMode.valueOf(modeName)
        }
    }

    override val compactViewFlow: Flow<Boolean> by lazy {
        systemPreferences.data
            .map { it.compactView }
    }

    override suspend fun setCompactView(isCompactView: Boolean) {
        systemPreferences.updateData { preferences ->
            preferences.toBuilder().setCompactView(isCompactView).build()
        }
    }

    override val useTwoPaneLayoutFlow: Flow<Boolean> by lazy {
        systemPreferences.data
            .map { it.useTwoPaneLayout }
    }

    override suspend fun setUseTwoPaneLayout(useTwoPane: Boolean) {
        systemPreferences.updateData { preferences ->
            preferences.toBuilder().setUseTwoPaneLayout(useTwoPane).build()
        }
    }

    override suspend fun setCategoriesVisible(isCategoriesVisible: Boolean) {
        runBlocking {
            dataStore.edit { preferences ->
                preferences[CATEGORIES_VISIBLE] = isCategoriesVisible
            }
        }
    }
    override suspend fun getCategoriesVisible(): Boolean = runBlocking {
        dataStore.data.firstOrNull()?.get(CATEGORIES_VISIBLE) ?: false
    }

    override val makeArchivePublicFlow: Flow<Boolean> by lazy {
        systemPreferences.data
            .map { it.makeArchivePublic }
    }

    override suspend fun setMakeArchivePublic(newValue: Boolean) {
        systemPreferences.updateData { preferences ->
            preferences.toBuilder().setMakeArchivePublic(newValue).build()
        }
    }

    override val createEbookFlow: Flow<Boolean> by lazy {
        systemPreferences.data
            .map { it.createEbook }
    }

    override suspend fun setCreateEbook(newValue: Boolean) {
        systemPreferences.updateData { preferences ->
            preferences.toBuilder().setCreateEbook(newValue).build()
        }
    }

    override fun getUseDynamicColors(): Boolean = runBlocking {
        dataStore.data.firstOrNull()?.get(USE_DYNAMIC_COLORS) ?: false
    }

    override fun setUseDynamicColors(newValue: Boolean) {
        runBlocking {
            dataStore.edit { preferences ->
                preferences[USE_DYNAMIC_COLORS] = newValue
            }
        }
    }

    override val autoAddBookmarkFlow: Flow<Boolean> by lazy {
        systemPreferences.data
            .map { it.autoAddBookmark }
    }

    override suspend fun setAutoAddBookmark(isAutoAddBookmark: Boolean) {
        systemPreferences.updateData { preferences ->
            preferences.toBuilder().setAutoAddBookmark(isAutoAddBookmark).build()
        }
    }

    override val createArchiveFlow: Flow<Boolean> by lazy {
        systemPreferences.data
            .map { it.createArchive }
    }

    override suspend fun setCreateArchive(newValue: Boolean) {
        systemPreferences.updateData { preferences ->
            preferences.toBuilder().setCreateArchive(newValue).build()
        }
    }

    override val hideTagFlow: Flow<Tag?> by lazy {
        hideTagDataStore.data
            .map { hideTag ->
                if (hideTag == HideTag.getDefaultInstance()) null
                else Tag(id = hideTag.id, name = hideTag.name, selected = false, nBookmarks = 0)
            }
    }

    override suspend fun setHideTag(tag: Tag?) {
        hideTagDataStore.updateData { currentHideTag ->
            when (tag) {
                null -> HideTag.getDefaultInstance()
                else -> currentHideTag.toBuilder()
                    .setId(tag.id)
                    .setName(tag.name)
                    .build()
            }
        }
    }

    override val selectedCategoriesFlow: Flow<List<String>> = systemPreferences.data
        .map { preferences ->
            preferences.selectedCategoriesList.distinct()
        }

    override suspend fun setSelectedCategories(categories: List<String>) {
        systemPreferences.updateData { preferences ->
            preferences.toBuilder()
                .clearSelectedCategories()
                .addAllSelectedCategories(categories.distinct())
                .build()
        }
    }

    override suspend fun addSelectedCategory(tag: Tag) {
        systemPreferences.updateData { preferences ->
            preferences.toBuilder()
                .addSelectedCategories(tag.id.toString())
                .build()
        }
    }

    override suspend fun removeSelectedCategory(tag: Tag) {
        systemPreferences.updateData { preferences ->
            preferences.toBuilder()
                .clearSelectedCategories()
                .addAllSelectedCategories(preferences.selectedCategoriesList.filter { it != tag.id.toString() })
                .build()
        }
    }

    override suspend fun getLastSyncTimestamp(): Long {
        return systemPreferences.data.map { preferences ->
            preferences.lastSyncTimestamp
        }.first()
    }

    override suspend fun setLastSyncTimestamp(timestamp: Long) {
        systemPreferences.updateData { preferences ->
            preferences.toBuilder()
                .setLastSyncTimestamp(timestamp)
                .build()
        }
    }

    override suspend fun setCurrentTimeStamp() {
        systemPreferences.updateData { preferences ->
            preferences.toBuilder()
                .setLastSyncTimestamp(ZonedDateTime.now(ZoneId.systemDefault()).toEpochSecond())
                .build()
        }
    }

    override suspend fun getServerVersion(): String {
        return systemPreferences.data.map { preferences ->
            preferences.serverVersion
        }.first()
    }

    override suspend fun setServerVersion(version: String) {
        systemPreferences.updateData { preferences ->
            preferences.toBuilder()
                .setServerVersion(version)
                .build()
        }
    }

    override suspend fun getLastCrashLog(): String {
        return systemPreferences.data.map { it.lastCrashLog }.first()
    }

    override suspend fun setLastCrashLog(crash: String) {
        systemPreferences.updateData { preferences ->
            preferences.toBuilder()
                .setLastCrashLog(crash)
                .build()
        }
    }

    override suspend fun clearLastCrashLog() {
        setLastCrashLog("")
    }
}

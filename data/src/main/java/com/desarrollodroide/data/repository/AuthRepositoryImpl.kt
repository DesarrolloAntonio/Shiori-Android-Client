package com.desarrollodroide.data.repository

import com.desarrollodroide.common.result.ErrorHandler
import com.desarrollodroide.data.extensions.removeTrailingSlash
import com.desarrollodroide.data.extensions.toJson
import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import com.desarrollodroide.data.mapper.*
import com.desarrollodroide.model.User
import com.desarrollodroide.network.model.AccountDTO
import com.desarrollodroide.network.model.LoginRequestPayload
import com.desarrollodroide.network.model.LoginResponseDTO
import com.desarrollodroide.network.retrofit.NetworkBoundResource
import com.desarrollodroide.network.retrofit.NetworkNoCacheResource
import com.desarrollodroide.network.retrofit.RetrofitNetwork
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import com.google.gson.stream.MalformedJsonException
import java.io.IOException
import retrofit2.Response
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow

class AuthRepositoryImpl(
    private val apiService: RetrofitNetwork,
    private val settingsPreferenceDataSource: SettingsPreferenceDataSource,
    private val errorHandler: ErrorHandler
) : AuthRepository {

    override fun sendLogout(
        serverUrl: String,
        xSession: String
    ) = object :
        NetworkBoundResource<String, String>(errorHandler = errorHandler) {

        override suspend fun saveRemoteData(response: String) {
            settingsPreferenceDataSource.resetData()
        }

        override fun fetchFromLocal() = flowOf("")

        /**
         * 1.8 moved logout to /api/v1/auth/logout and dropped /api/logout; 1.7 only has the
         * legacy one. Trying the current route first and falling back on 404 keeps both working
         * without having to know the server version up front.
         */
        override suspend fun fetchFromRemote(): Response<String> {
            val base = serverUrl.removeTrailingSlash()
            val response = apiService.sendLogout(
                xSessionId = xSession,
                url = "$base/api/v1/auth/logout"
            )
            return if (response.code() == HTTP_NOT_FOUND) {
                apiService.sendLogout(xSessionId = xSession, url = "$base/api/logout")
            } else {
                response
            }
        }

        override fun shouldFetch(data: String?) = true

    }.asFlow().flowOn(Dispatchers.IO)

    override fun refreshToken(
        serverUrl: String,
        token: String
    ) = object : NetworkNoCacheResource<LoginResponseDTO, String>(errorHandler = errorHandler) {

        override suspend fun fetchFromRemote() = apiService.refreshToken(
            url = "${serverUrl.removeTrailingSlash()}/api/v1/auth/refresh",
            authorization = "Bearer $token"
        )

        override fun fetchResult(data: LoginResponseDTO): Flow<String> = flow {
            val newToken = data.message?.token
            if (newToken.isNullOrEmpty()) {
                throw IllegalStateException("Refresh response did not contain a token")
            }
            settingsPreferenceDataSource.updateAuthToken(newToken)
            // A login lasts for months, and the account can gain or lose its rights meanwhile.
            readAccount(serverUrl, newToken)?.let { account ->
                settingsPreferenceDataSource.updateAccount(
                    token = newToken,
                    id = account.id ?: -1,
                    owner = account.isOwner ?: false,
                )
            }
            emit(newToken)
        }

    }.asFlow().flowOn(Dispatchers.IO)

    override fun sendLoginV1(
        username: String,
        password: String,
        serverUrl: String
    ) = object :
        NetworkBoundResource<LoginResponseDTO, User>(errorHandler = errorHandler) {

        override suspend fun saveRemoteData(response: LoginResponseDTO) {
            val session = response.toProtoEntity(username)
            // The v1 login answers only a token, so the account's id and owner flag come from
            // /auth/me. A failure there is not a failed login: the session is saved without them.
            val account = readAccount(serverUrl, session.token)
            settingsPreferenceDataSource.saveUser(
                password = password,
                session = if (account == null) session else session.toBuilder()
                    .setId(account.id ?: -1)
                    .setOwner(account.isOwner ?: false)
                    .build(),
                serverUrl = serverUrl,
            )
        }
        override fun fetchFromLocal() = settingsPreferenceDataSource.getUser()

        override suspend fun fetchFromRemote() = apiService.sendLoginV1(
            "${serverUrl.removeTrailingSlash()}/api/v1/auth/login",
            LoginRequestPayload(
                username = username,
                password = password
            ).toJson()
        )

        override fun shouldFetch(data: User?) = true

    }.asFlow().flowOn(Dispatchers.IO)

    /** The account behind [token], or null if the server does not say. */
    private suspend fun readAccount(serverUrl: String, token: String): AccountDTO? = try {
        apiService.getMe(
            url = "${serverUrl.removeTrailingSlash()}/api/v1/auth/me",
            authorization = "Bearer $token",
        ).takeIf { it.isSuccessful }?.body()?.message
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    override suspend fun checkSession(
        serverUrl: String,
        token: String,
        userName: String,
    ): SessionCheck = withContext(Dispatchers.IO) {
        val response = try {
            apiService.getMe(
                url = "${serverUrl.trim().removeTrailingSlash()}/api/v1/auth/me",
                authorization = "Bearer $token",
            )
        } catch (e: MalformedJsonException) {
            // A body that isn't JSON (a login page, another app) fails in the converter. This one
            // is an IOException, so it has to be caught before the network failures.
            return@withContext SessionCheck.NotShiori
        } catch (e: IOException) {
            return@withContext SessionCheck.Unreachable(e.message ?: e.javaClass.simpleName)
        } catch (e: RuntimeException) {
            return@withContext SessionCheck.NotShiori
        }
        val account = response.body()?.message
        when {
            response.code() == HTTP_UNAUTHORIZED || response.code() == HTTP_FORBIDDEN -> SessionCheck.Refused
            // No session route at all: another web server, or a Shiori too old for this app.
            response.code() == HTTP_NOT_FOUND -> SessionCheck.NotShiori
            !response.isSuccessful -> SessionCheck.Unreachable("the server answered HTTP ${response.code()}")
            account?.userName.isNullOrEmpty() -> SessionCheck.NotShiori
            account?.userName.equals(userName, ignoreCase = true) -> SessionCheck.Accepted
            else -> SessionCheck.Refused
        }
    }

    private companion object {
        const val HTTP_NOT_FOUND = 404
        const val HTTP_UNAUTHORIZED = 401
        const val HTTP_FORBIDDEN = 403
    }
}

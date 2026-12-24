package com.desarrollodroide.pagekeeper.ui.tags

import com.desarrollodroide.common.result.Result
import com.desarrollodroide.data.local.preferences.SettingsPreferenceDataSource
import com.desarrollodroide.domain.usecase.CreateTagUseCase
import com.desarrollodroide.domain.usecase.DeleteTagUseCase
import com.desarrollodroide.domain.usecase.GetTagsUseCase
import com.desarrollodroide.domain.usecase.RenameTagUseCase
import com.desarrollodroide.model.Account
import com.desarrollodroide.model.Tag
import com.desarrollodroide.model.User
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.mockito.kotlin.any
import org.mockito.kotlin.doReturn
import org.mockito.kotlin.mock
import org.mockito.kotlin.stub

/** What the server does not let this account do, and what it is too old to do at all. */
@OptIn(ExperimentalCoroutinesApi::class)
class TagsViewModelTest {

    private val dispatcher = StandardTestDispatcher()
    private val tag = Tag(id = 1, name = "kotlin")

    private val preferences: SettingsPreferenceDataSource = mock<SettingsPreferenceDataSource>().stub {
        onBlocking { getUrl() } doReturn "http://test.com"
        onBlocking { getToken() } doReturn "token"
        on { getUser() } doReturn flowOf(user(owner = true))
    }
    private val getTagsUseCase: GetTagsUseCase = mock<GetTagsUseCase>().stub {
        on { getLocalTags() } doReturn flowOf(listOf(tag))
        on { invoke(any(), any()) } doReturn emptyFlow()
    }
    private val renameTagUseCase: RenameTagUseCase = mock()
    private val deleteTagUseCase: DeleteTagUseCase = mock()

    @BeforeEach
    fun setUp() = Dispatchers.setMain(dispatcher)

    @AfterEach
    fun tearDown() = Dispatchers.resetMain()

    private fun user(owner: Boolean) = User(
        session = "session", token = "token",
        account = Account(id = 3, userName = "qa", password = "", owner = owner, serverUrl = "http://test.com"),
    )

    private fun viewModel() = TagsViewModel(
        getTagsUseCase = getTagsUseCase,
        createTagUseCase = mock<CreateTagUseCase>(),
        renameTagUseCase = renameTagUseCase,
        deleteTagUseCase = deleteTagUseCase,
        settingsPreferenceDataSource = preferences,
    )

    private fun httpError(code: Int, body: String) =
        Result.Error<Nothing>(Result.ErrorType.HttpError(statusCode = code, message = body))

    @Test
    fun `deleting is not offered to an account that is not an administrator`() = runTest(dispatcher) {
        preferences.stub { on { getUser() } doReturn flowOf(user(owner = false)) }

        val vm = viewModel()
        testScheduler.advanceUntilIdle()

        assertEquals(false, vm.canDeleteTags.value)
    }

    @Test
    fun `deleting is offered to an administrator`() = runTest(dispatcher) {
        val vm = viewModel()
        testScheduler.advanceUntilIdle()

        assertEquals(true, vm.canDeleteTags.value)
    }

    /** It showed "404 page not found", which is the older server's own page. */
    @Test
    fun `renaming on a server without that route says which one it needs`() = runTest(dispatcher) {
        renameTagUseCase.stub { on { invoke(any(), any(), any(), any()) } doReturn flowOf(httpError(404, "404 page not found")) }
        val vm = viewModel()

        vm.renameTag(tag, "kotlin-dev")
        testScheduler.advanceUntilIdle()

        assertEquals("This needs Shiori 1.8.0 or newer on the server.", vm.actionError.value)
    }

    /** The pair: 1.8.0 also answers 404, for a tag that is gone, and says so. */
    @Test
    fun `a refusal shows the server's own words and not its json`() = runTest(dispatcher) {
        listOf(404 to "Tag not found", 403 to "Admin access required").forEach { (code, words) ->
            deleteTagUseCase.stub {
                on { invoke(any(), any(), any()) } doReturn
                    flowOf(httpError(code, """{"ok":false,"message":{"error":"$words"}}"""))
            }
            val vm = viewModel()

            vm.deleteTag(tag)
            testScheduler.advanceUntilIdle()

            assertEquals(words, vm.actionError.value)
        }
    }
}

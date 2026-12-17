package com.akramhub.music

import com.akramhub.music.auth.AuthGateway
import com.akramhub.music.auth.CompanionAuthMeResponse
import com.akramhub.music.auth.SubsonicToken
import com.akramhub.music.ui.LoginViewModel
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test

private class FakeAuthGateway(
    var pingResult: Result<Unit> = Result.success(Unit),
    var companionResult: Result<CompanionAuthMeResponse> = Result.success(
        CompanionAuthMeResponse(username = "akram", authenticated = true),
    ),
) : AuthGateway {
    var pingCalls: Int = 0
    var companionCalls: Int = 0
    var lastBaseUrl: String? = null
    var lastUsername: String? = null
    var lastToken: SubsonicToken? = null

    override suspend fun pingNavidrome(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
    ): Result<Unit> {
        pingCalls += 1
        lastBaseUrl = baseUrl
        lastUsername = username
        lastToken = token
        return pingResult
    }

    override suspend fun verifyCompanionApi(
        baseUrl: String,
        username: String,
        token: SubsonicToken,
    ): Result<CompanionAuthMeResponse> {
        companionCalls += 1
        return companionResult
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LoginViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun invalidUrlSetsUrlErrorWithoutCallingNetwork() = runTest {
        val gateway = FakeAuthGateway()
        val repo = FakeSessionRepository()
        val vm = LoginViewModel(gateway, repo)

        vm.onServerUrlChange("http://not-tailnet.example.com")
        vm.onUsernameChange("akram")
        vm.onPasswordChange("secret")
        vm.signIn()

        assertNotNull(vm.uiState.value.urlError)
        assertEquals(0, gateway.pingCalls)
        assertNull(repo.current)
    }

    @Test
    fun emptyCredentialsShowErrorWithoutCallingNetwork() = runTest {
        val gateway = FakeAuthGateway()
        val repo = FakeSessionRepository()
        val vm = LoginViewModel(gateway, repo)

        vm.onServerUrlChange("https://music.tail77353b.ts.net")
        vm.onUsernameChange("   ")
        vm.onPasswordChange("")
        vm.signIn()

        assertEquals("Username and password are required", vm.uiState.value.errorMessage)
        assertEquals(0, gateway.pingCalls)
    }

    @Test
    fun navidromeFailureSetsErrorAndDoesNotSaveSession() = runTest {
        val gateway = FakeAuthGateway(
            pingResult = Result.failure(IllegalStateException("Invalid username or password")),
        )
        val repo = FakeSessionRepository()
        val vm = LoginViewModel(gateway, repo)

        vm.onServerUrlChange("https://music.tail77353b.ts.net/")
        vm.onUsernameChange("akram")
        vm.onPasswordChange("wrong")
        vm.signIn()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals("Invalid username or password", vm.uiState.value.errorMessage)
        assertEquals(1, gateway.pingCalls)
        assertEquals(0, gateway.companionCalls)
        assertNull(repo.current)
    }

    @Test
    fun companionFailureSetsErrorWhenCheckEnabled() = runTest {
        val gateway = FakeAuthGateway(
            companionResult = Result.failure(
                IllegalStateException("Companion API check failed (HTTP 502)"),
            ),
        )
        val repo = FakeSessionRepository()
        val vm = LoginViewModel(gateway, repo)

        vm.onServerUrlChange("https://music.tail77353b.ts.net")
        vm.onUsernameChange("akram")
        vm.onPasswordChange("secret")
        vm.signIn()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertEquals("Companion API check failed (HTTP 502)", vm.uiState.value.errorMessage)
        assertEquals(1, gateway.pingCalls)
        assertEquals(1, gateway.companionCalls)
        assertNull(repo.current)
    }

    @Test
    fun successfulLoginSavesNormalizedSessionAndClearsUiPassword() = runTest {
        val gateway = FakeAuthGateway()
        val repo = FakeSessionRepository()
        val vm = LoginViewModel(gateway, repo)

        vm.onServerUrlChange("https://Music.Tail77353b.ts.net/")
        vm.onUsernameChange("  akram  ")
        vm.onPasswordChange("s3cr3t")
        vm.signIn()
        advanceUntilIdle()

        assertFalse(vm.uiState.value.isLoading)
        assertNull(vm.uiState.value.errorMessage)
        assertEquals("", vm.uiState.value.password)
        assertEquals("https://music.tail77353b.ts.net", gateway.lastBaseUrl)
        assertEquals("akram", gateway.lastUsername)
        assertNotNull(gateway.lastToken)

        val saved = repo.current
        assertNotNull(saved)
        assertEquals("https://music.tail77353b.ts.net", saved?.serverUrl)
        assertEquals("akram", saved?.username)
        assertEquals("s3cr3t", saved?.password)
        assertTrue(saved?.companionVerified == true)
    }

    @Test
    fun disablingCompanionCheckSkipsApiVerification() = runTest {
        val gateway = FakeAuthGateway()
        val repo = FakeSessionRepository()
        val vm = LoginViewModel(gateway, repo)

        vm.onServerUrlChange("https://music.tail77353b.ts.net")
        vm.onUsernameChange("akram")
        vm.onPasswordChange("s3cr3t")
        vm.onVerifyCompanionToggle(false)
        vm.signIn()
        advanceUntilIdle()

        assertEquals(1, gateway.pingCalls)
        assertEquals(0, gateway.companionCalls)
        assertFalse(repo.current?.companionVerified ?: true)
    }
}

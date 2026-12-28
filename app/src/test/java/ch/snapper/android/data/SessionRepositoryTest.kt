package ch.snapper.android.data

import java.io.IOException
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import retrofit2.HttpException

class SessionRepositoryTest {
    private lateinit var server: MockWebServer
    private lateinit var repository: SessionRepository
    private val storage = MemoryCookieStorage()
    private val profile = """{"username":"reader","role":"viewer","public_id":"user-1","effective_permissions":[]}"""
    private fun response(payload: String): MockResponse = MockResponse().setHeader("Content-Type", "application/json").setBody("""{"payload":$payload}""")
    private fun auth(): MockResponse = response("""{"user":$profile}""")

    @Before fun setup() {
        server = MockWebServer()
        server.start()
        storage.write(listOf("refresh_token=saved; Path=/; Max-Age=3600"))
        repository = SessionRepository.create(server.url("/").toString(), true, storage) { host -> host == server.hostName }
    }
    @After fun cleanup() {
        repository.close()
        server.shutdown()
    }
    @Test fun factoryRejectsCleartextWhenReleaseOrPlatformPolicyForbidsIt() {
        val origin = server.url("/").toString()
        assertThrows(IllegalArgumentException::class.java) {
            SessionRepository.create(origin, false) { true }
        }
        assertThrows(IllegalArgumentException::class.java) {
            SessionRepository.create(origin, true) { false }
        }
    }
    @Test fun freshInstallDoesNotRequestUnavailableBackend() = runBlocking {
        val fresh = SessionRepository.create(server.url("/").toString(), true) { host -> host == server.hostName }
        try {
            assertNull(fresh.restore())
            assertEquals(0, server.requestCount)
        } finally {
            fresh.close()
        }
    }
    @Test fun failedCredentialRemovalDoesNotLeaveLogoutOrFutureLoginStuck() = runBlocking {
        var failRemoval = false
        val failingStorage = object : CookieStorage by storage {
            override fun write(cookies: List<String>) {
                if (failRemoval && cookies.isEmpty()) throw IOException("Storage unavailable")
                storage.write(cookies)
            }
        }
        val candidate = SessionRepository.create(server.url("/").toString(), true, failingStorage) { host -> host == server.hostName }
        try {
            server.enqueue(auth())
            candidate.login("reader", "password")
            server.takeRequest()
            failRemoval = true
            assertTrue(runCatching { candidate.logout() }.exceptionOrNull() is IOException)
            assertNull(candidate.user.value)
            failRemoval = false
            server.enqueue(auth().addHeader("Set-Cookie", "access_token=renewed; Path=/; HttpOnly"))
            assertEquals("reader", candidate.login("reader", "password").username)
            server.takeRequest()
            server.enqueue(MockResponse().setResponseCode(204))
            candidate.logout()
            val logout = server.takeRequest()
            assertEquals("/api/auth/logout", logout.path)
            assertEquals("access_token=renewed", logout.getHeader("Cookie"))
            assertNull(candidate.user.value)
        } finally {
            failRemoval = false
            candidate.close()
        }
    }
    @Test fun closeAndForgetCancelsAuthenticatedRequestEvenWhenCredentialRemovalFails() = runBlocking {
        assertPendingRequestCancelledAfterRemovalFailure { it.closeAndForgetSession() }
    }
    @Test fun logoutCancelsAuthenticatedRequestEvenWhenCredentialRemovalFails() = runBlocking {
        assertPendingRequestCancelledAfterRemovalFailure { it.logout() }
    }
    private suspend fun assertPendingRequestCancelledAfterRemovalFailure(stop: suspend (SessionRepository) -> Unit) = coroutineScope {
        var failRemoval = false
        val failingStorage = object : CookieStorage by storage {
            override fun write(cookies: List<String>) {
                if (failRemoval && cookies.isEmpty()) throw IOException("Storage unavailable")
                storage.write(cookies)
            }
        }
        val candidate = SessionRepository.create(server.url("/").toString(), true, failingStorage) { host -> host == server.hostName }
        try {
            server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.NO_RESPONSE))
            val pending = async { runCatching { candidate.restore() } }
            val request = withContext(Dispatchers.IO) { server.takeRequest(5, TimeUnit.SECONDS) }
            assertEquals("refresh_token=saved", request?.getHeader("Cookie"))
            failRemoval = true
            assertTrue(runCatching { stop(candidate) }.exceptionOrNull() is IOException)
            assertTrue(withTimeout(2000) { pending.await() }.exceptionOrNull() is IOException)
            assertNull(candidate.user.value)
        } finally {
            failRemoval = false
            candidate.close()
        }
    }
    @Test fun loginUsesEnvelopeAndCookieAuthentication() = runBlocking {
        server.enqueue(auth().addHeader("Set-Cookie", "access_token=secret; Path=/; HttpOnly").addHeader("Set-Cookie", "csrf_token=csrf; Path=/"))
        server.enqueue(response(profile))
        repository.login("reader", "password", true)
        repository.restore()
        val login = server.takeRequest()
        assertEquals("/api/auth/login", login.path)
        assertTrue(login.body.readUtf8().contains("\"type\":\"login_request\""))
        assertEquals("access_token=secret; csrf_token=csrf", server.takeRequest().getHeader("Cookie"))
    }
    @Test fun unrememberedSessionAndRotationsStayInMemory() = runBlocking {
        server.enqueue(auth().addHeader("Set-Cookie", "refresh_token=initial; Path=/; Max-Age=3600"))
        repository.login("reader", "password", rememberMe = false)
        server.takeRequest()
        assertTrue(storage.read().isEmpty())
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(auth().addHeader("Set-Cookie", "refresh_token=rotated; Path=/; Max-Age=3600"))
        server.enqueue(response(profile))
        assertEquals("reader", repository.restore()?.username)
        assertEquals("refresh_token=initial", server.takeRequest().getHeader("Cookie"))
        assertEquals("refresh_token=initial", server.takeRequest().getHeader("Cookie"))
        assertEquals("refresh_token=rotated", server.takeRequest().getHeader("Cookie"))
        assertTrue(storage.read().isEmpty())
    }
    @Test fun rememberedSessionRestoresAfterClosingTheClient() = runBlocking {
        server.enqueue(auth().addHeader("Set-Cookie", "refresh_token=remembered; Path=/api/auth; Max-Age=3600"))
        repository.login("reader", "password", rememberMe = true)
        assertEquals("/api/auth/login", server.takeRequest().path)
        repository.close()
        assertNull(repository.user.value)
        assertTrue(storage.read().single().startsWith("refresh_token=remembered;"))

        val reopened = SessionRepository.create(server.url("/").toString(), true, storage) { it == server.hostName }
        try {
            server.enqueue(MockResponse().setResponseCode(401))
            server.enqueue(auth()
                .addHeader("Set-Cookie", "refresh_token=rotated; Path=/api/auth; Max-Age=3600")
                .addHeader("Set-Cookie", "access_token=renewed; Path=/; HttpOnly"))
            server.enqueue(response(profile))

            assertEquals("reader", reopened.restore()?.username)
            val first = server.takeRequest()
            assertEquals("/api/auth/me", first.path)
            assertEquals("refresh_token=remembered", first.getHeader("Cookie"))
            val refresh = server.takeRequest()
            assertEquals("/api/auth/refresh", refresh.path)
            assertEquals("refresh_token=remembered", refresh.getHeader("Cookie"))
            val retry = server.takeRequest()
            assertEquals("/api/auth/me", retry.path)
            assertTrue(retry.getHeader("Cookie").orEmpty().contains("access_token=renewed"))
            assertTrue(storage.read().single().startsWith("refresh_token=rotated;"))
        } finally {
            reopened.close()
        }
    }

    @Test fun temporarilyLockedSessionCanRestoreWithTheSameClientWithoutRewritingCookies() = runBlocking {
        var locked = true
        val writes = AtomicInteger()
        val gatedStorage = object : CookieStorage by storage {
            override fun read(): List<String> {
                if (locked) throw SavedSessionLockedException()
                return storage.read()
            }

            override fun write(cookies: List<String>) {
                writes.incrementAndGet()
                storage.write(cookies)
            }
        }
        val reopened = SessionRepository.create(server.url("/").toString(), true, gatedStorage) { it == server.hostName }
        try {
            assertTrue(runCatching { reopened.restore() }.exceptionOrNull() is SavedSessionLockedException)
            assertNull(reopened.user.value)
            assertEquals(0, server.requestCount)
            assertEquals(0, writes.get())

            locked = false
            server.enqueue(response(profile))
            assertEquals("reader", reopened.restore()?.username)
            assertEquals("refresh_token=saved", server.takeRequest().getHeader("Cookie"))
            assertEquals(0, writes.get())
        } finally {
            reopened.close()
        }
    }
    @Test fun closingAndForgettingPreventsRestoringTheOldSession() = runBlocking {
        repository.closeAndForgetSession()
        assertTrue(storage.read().isEmpty())

        val reopened = SessionRepository.create(server.url("/").toString(), true, storage) { it == server.hostName }
        try {
            assertNull(reopened.restore())
            assertEquals(0, server.requestCount)
        } finally {
            reopened.close()
        }
    }
    @Test fun retries401OnlyOnceAndExpiresTerminalFailure() = runBlocking {
        server.enqueue(response(profile))
        repository.restore()
        server.takeRequest()
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(auth())
        server.enqueue(MockResponse().setResponseCode(401))
        assertNull(repository.restore())
        assertNull(repository.user.value)
        assertEquals("/api/auth/me", server.takeRequest().path)
        assertEquals("/api/auth/refresh", server.takeRequest().path)
        assertEquals("/api/auth/me", server.takeRequest().path)
        assertEquals(4, server.requestCount)
    }
    @Test fun concurrentReadsShareOneNecessaryRotation() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(401))
        server.enqueue(auth())
        server.enqueue(response(profile))
        server.enqueue(response(profile))
        val first = async { repository.restore() }
        val second = async { repository.restore() }
        assertEquals("reader", first.await()?.username)
        assertEquals("reader", second.await()?.username)
        val paths = (1..4).map { server.takeRequest().path }
        assertEquals(1, paths.count { it == "/api/auth/refresh" })
    }
    @Test fun permissionFilteredSnapshotSkipsRestrictedResources() = runBlocking {
        server.enqueue(response(profile))
        server.enqueue(response("[]"))
        val result = repository.snapshot()
        assertTrue(result.orders.isEmpty())
        assertTrue(result.positions.isEmpty())
        assertTrue(result.alerts.isEmpty())
        assertEquals(2, server.requestCount)
    }
    @Test fun selectedWalletScopesPositionAndOrderRequests() = runBlocking {
        val walletId = "019bc601-0000-7000-8000-000000000001"
        val scoped = """{"username":"reader","role":"viewer","public_id":"user-1","active_wallet_public_id":"$walletId","effective_permissions":["read:positions","read:orders"]}"""
        server.enqueue(response(scoped))
        repeat(3) { server.enqueue(response("[]")) }
        assertEquals(walletId, repository.snapshot().user.activeWalletPublicId)
        server.takeRequest()
        server.takeRequest()
        assertEquals("/api/positions?wallet_public_id=$walletId", server.takeRequest().path)
        assertEquals("/api/orders?wallet_public_id=$walletId&limit=100", server.takeRequest().path)
    }
    @Test fun allWalletScopeOmitsPositionAndOrderQuery() = runBlocking {
        val allWallets = """{"username":"reader","role":"viewer","public_id":"user-1","active_wallet_public_id":null,"effective_permissions":["read:positions","read:orders"]}"""
        server.enqueue(response(allWallets))
        repeat(3) { server.enqueue(response("[]")) }
        assertNull(repository.snapshot().user.activeWalletPublicId)
        server.takeRequest()
        server.takeRequest()
        assertEquals("/api/positions", server.takeRequest().path)
        assertEquals("/api/orders?limit=100", server.takeRequest().path)
    }
    @Test fun networkResourceFailureDoesNotBecomeEmptyDashboard() = runBlocking {
        server.enqueue(response(profile))
        server.enqueue(MockResponse().setResponseCode(503))
        try {
            repository.snapshot()
            throw AssertionError("Expected visible HTTP error")
        } catch (error: HttpException) {
            assertEquals(503, error.code())
        }
    }
    @Test fun walletRotationUsesMatchingCsrfAndLogoutRevokesCapturedCookies() = runBlocking {
        server.enqueue(auth().addHeader("Set-Cookie", "session=secret; Path=/api/auth; HttpOnly")
            .addHeader("Set-Cookie", "csrf_token=csrf; Path=/api/auth")
            .addHeader("Set-Cookie", "refresh_token=remembered; Path=/api/auth; Max-Age=3600"))
        repository.login("reader", "password")
        server.takeRequest()
        server.enqueue(auth())
        repository.selectWallet("wallet-1")
        val select = server.takeRequest()
        assertEquals("csrf", select.getHeader("X-CSRF-Token"))
        val selectBody = select.body.readUtf8()
        assertTrue(selectBody.contains("\"active_wallet_public_id\":\"wallet-1\""))
        assertFalse(selectBody.contains("clear_active_wallet"))
        server.enqueue(auth())
        repository.selectWallet(null)
        val rotate = server.takeRequest()
        assertEquals("csrf", rotate.getHeader("X-CSRF-Token"))
        assertTrue(rotate.body.readUtf8().contains("\"clear_active_wallet\":true"))
        server.enqueue(MockResponse().setResponseCode(204))
        repository.logout()
        val logout = server.takeRequest()
        assertEquals("/api/auth/logout", logout.path)
        assertTrue(logout.getHeader("Cookie")!!.contains("session=secret"))
        assertEquals("csrf", logout.getHeader("X-CSRF-Token"))
        assertTrue(storage.read().isEmpty())
        assertNull(repository.user.value)

        repository.close()
        val requests = server.requestCount
        val reopened = SessionRepository.create(server.url("/").toString(), true, storage) { it == server.hostName }
        try {
            assertNull(reopened.restore())
            assertEquals(requests, server.requestCount)
        } finally {
            reopened.close()
        }
    }
    @Test fun conditionalWalletSelectionSendsWhenAccountAndEmptyWalletStillMatch() = runBlocking {
        server.enqueue(response(profile))
        val expected = repository.restore()!!
        server.takeRequest()
        server.enqueue(auth())
        val selected = repository.selectWalletIfUnselected(expected, "wallet-1")
        assertEquals("user-1", selected?.publicId)
        val select = server.takeRequest()
        assertEquals("/api/auth/refresh", select.path)
        assertTrue(select.body.readUtf8().contains("\"active_wallet_public_id\":\"wallet-1\""))
    }
    @Test fun conditionalWalletSelectionIsRejectedUnderTheLockWhenQueuedReadActivatedAWallet() = runBlocking {
        val activated = profile.replace("\"effective_permissions\"", "\"active_wallet_public_id\":\"wallet-9\",\"effective_permissions\"")
        assertQueuedReadBlocksStaleSelection(activated) { assertEquals("wallet-9", it.activeWalletPublicId) }
    }
    @Test fun conditionalWalletSelectionIsRejectedUnderTheLockWhenQueuedReadSwitchedAccount() = runBlocking {
        val other = profile.replace("\"reader\"", "\"other\"").replace("user-1", "user-2")
        assertQueuedReadBlocksStaleSelection(other) { assertEquals("user-2", it.publicId) }
    }
    /** Holds the next /api/auth/me response on the server thread until [release] is counted down. */
    private class MeGate {
        val arrived = CountDownLatch(1)
        val release = CountDownLatch(1)
    }
    private class GatedDispatcher : Dispatcher() {
        // QueueDispatcher is final, so keep a plain FIFO of canned responses.
        val queue = LinkedBlockingQueue<MockResponse>()
        @Volatile var gate: MeGate? = null
        override fun dispatch(request: RecordedRequest): MockResponse {
            val held = gate
            if (held != null && request.path == "/api/auth/me") {
                gate = null
                held.arrived.countDown()
                check(held.release.await(10, TimeUnit.SECONDS)) { "gate was never released" }
            }
            return queue.poll(5, TimeUnit.SECONDS) ?: MockResponse().setResponseCode(599)
        }
    }
    /**
     * Deterministic interleaving: the queued /me read is parked on the server while it holds the repository lock,
     * the selection is started only after the read was observed in flight and is verified to be parked on the
     * lock (not resolved), and only then is the read released. A precondition evaluated before taking the lock
     * would see the stale scope, queue up, and send the select once released, so these tests would fail.
     */
    private suspend fun assertQueuedReadBlocksStaleSelection(queuedProfile: String, check: (UserDto) -> Unit) = coroutineScope {
        val gated = GatedDispatcher().also { server.dispatcher = it }
        val events = CopyOnWriteArrayList<String>()
        gated.queue.add(response(profile))
        val expected = repository.restore()!!
        server.takeRequest()
        val gate = MeGate()
        gated.gate = gate
        gated.queue.add(response(queuedProfile))
        val queuedRead = async { repository.restore() }
        withContext(Dispatchers.IO) { assertTrue(gate.arrived.await(5, TimeUnit.SECONDS)) }
        events.add("queued-read-in-flight")
        // UNDISPATCHED runs the call inline until it suspends, which can only be on the held repository lock.
        val selection = async(start = CoroutineStart.UNDISPATCHED) {
            repository.selectWalletIfUnselected(expected, "wallet-1").also { events.add("selection-resolved") }
        }
        events.add("selection-started")
        assertFalse("selection must wait for the lock held by the queued read", selection.isCompleted)
        assertEquals(2, server.requestCount)
        gate.release.countDown()
        check(queuedRead.await()!!)
        assertNull(selection.await())
        assertEquals(listOf("queued-read-in-flight", "selection-started", "selection-resolved"), events.toList())
        check(repository.user.value!!)
        assertEquals("only the two /me reads may reach the server", 2, server.requestCount)
    }
    @Test fun closePreventsLateLoginFromRestoringSession() = runBlocking {
        server.enqueue(auth().setBodyDelay(1, TimeUnit.SECONDS).addHeader("Set-Cookie", "session=secret; Path=/"))
        val pending = async {
            runCatching { repository.login("reader", "password") }
        }
        while (server.requestCount == 0) kotlinx.coroutines.yield()
        repository.close()
        assertTrue(pending.await().isFailure)
        assertNull(repository.user.value)
        assertTrue(storage.read().isEmpty())
    }
    @Test fun closeCancelsAnInFlightRestoreWithoutReplacingTheSavedCookie() = runBlocking {
        val gated = GatedDispatcher().also { server.dispatcher = it }
        val gate = MeGate().also { gated.gate = it }
        gated.queue.add(response(profile).addHeader("Set-Cookie", "refresh_token=late; Path=/; Max-Age=3600"))
        val pending = async { runCatching { repository.restore() } }
        try {
            withContext(Dispatchers.IO) { assertTrue(gate.arrived.await(5, TimeUnit.SECONDS)) }
            repository.close()
        } finally {
            gate.release.countDown()
        }

        assertTrue(withTimeout(2_000) { pending.await() }.isFailure)
        assertNull(repository.user.value)
        assertTrue(storage.read().single().startsWith("refresh_token=saved;"))
    }
    @Test fun redirectIsNotFollowedWithCredentials() = runBlocking {
        server.enqueue(MockResponse().setResponseCode(302).setHeader("Location", "https://example.com"))
        val result = runCatching { repository.restore() }
        assertTrue(result.exceptionOrNull() is HttpException)
        assertEquals(1, server.requestCount)
        assertFalse(repository.user.value != null)
    }
}

package com.parzival.binocucom.ui

import android.content.pm.PackageInstaller
import com.parzival.binocucom.builds.InstallEvent
import com.parzival.binocucom.builds.InstallEvents
import com.parzival.binocucom.builds.Installer
import com.parzival.binocucom.builds.installFailureMessage
import com.parzival.binocucom.data.Connection
import com.parzival.binocucom.data.net.ApiResult
import com.parzival.binocucom.data.net.BinocucomApi
import com.parzival.binocucom.data.net.BuildDto
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.SocketPolicy
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

private class FakeInstaller(var allowed: Boolean = true) : Installer {
    var installed: String? = null
    var fail = false

    override fun canInstall() = allowed

    override suspend fun install(apk: File) {
        if (fail) error("session failed")
        installed = apk.readText()
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class BuildsViewModelTest {
    @get:Rule
    val temp = TemporaryFolder()

    private lateinit var server: MockWebServer
    private lateinit var connection: Connection
    private val installer = FakeInstaller()
    private val events = InstallEvents()
    private val api = BinocucomApi(dispatcher = Dispatchers.Unconfined)
    private val build = BuildDto("parzp", "Parzival Player", "ParzP 0.33 #1.apk", "0.33", 7, "2026-11-28T20:00:00+00:00")

    private val model by lazy {
        BuildsViewModel(api, flowOf(connection), installer, events, File(temp.root, "apk"))
    }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        server = MockWebServer()
        server.start()
        connection = Connection(server.url("/").toString().removeSuffix("/"), "t".repeat(43))
    }

    @After
    fun tearDown() {
        server.shutdown()
        Dispatchers.resetMain()
    }

    private fun leftovers() = File(temp.root, "apk").walk().filter { it.isFile }.toList()

    @Test
    fun listsBuilds() = runTest {
        server.enqueue(
            MockResponse().setBody(
                """{"builds":[{"project":"parzp","project_name":"Parzival Player","filename":"a.apk","version":null,"size":5,"modified":"2026-11-28T20:00:00+00:00","sha256":null}]}""",
            ),
        )
        model.refresh()
        assertEquals("a.apk", model.state.value.builds.single().filename)
        assertEquals("/builds", server.takeRequest().path)
    }

    @Test
    fun refreshingKeepsTheInstallResultAndReportsListProblemsSeparately() = runTest {
        model.eventHandled(InstallEvent.Succeeded)
        server.enqueue(MockResponse().setResponseCode(500))
        model.refresh()
        assertEquals("Installed.", model.state.value.message)
        assertEquals(ApiResult.ServerError(500).message, model.state.value.listError)

        server.enqueue(MockResponse().setBody("""{"builds":[]}"""))
        model.refresh()
        assertNull(model.state.value.listError)
    }

    @Test
    fun downloadsThenInstallsThenCleansUp() = runTest {
        server.enqueue(MockResponse().setBody("APKDATA"))
        model.install(build)

        assertEquals("APKDATA", installer.installed)
        assertNull(model.state.value.active)
        assertNull(model.state.value.message)
        assertTrue(leftovers().isEmpty())
        val request = server.takeRequest()
        assertEquals("/builds/parzp/ParzP%200.33%20%231.apk", request.path)
        assertEquals("Bearer ${connection.token}", request.getHeader("Authorization"))
    }

    @Test
    fun asksForPermissionBeforeDownloading() = runTest {
        installer.allowed = false
        model.install(build)
        assertTrue(model.state.value.needsPermission)
        assertEquals(0, server.requestCount)
    }

    @Test
    fun shortLongBrokenOrRefusedDownloadsAreNeverInstalled() = runTest {
        for ((response, expected) in listOf(
            MockResponse().setBody("APK") to ApiResult.Incomplete,
            MockResponse().setBody("APKDATA-and-more") to ApiResult.Incomplete,
            MockResponse().setBody("APKDATA").setSocketPolicy(SocketPolicy.DISCONNECT_DURING_RESPONSE_BODY) to
                ApiResult.Unreachable,
            MockResponse().setResponseCode(404) to ApiResult.ServerError(404),
            MockResponse().setResponseCode(401) to ApiResult.Unauthorized,
        )) {
            server.enqueue(response)
            model.install(build)
            assertEquals(expected.message, model.state.value.message)
            assertNull(installer.installed)
            assertTrue(leftovers().isEmpty())
        }
    }

    @Test
    fun installerErrorIsReported() = runTest {
        installer.fail = true
        server.enqueue(MockResponse().setBody("APKDATA"))
        model.install(build)
        assertTrue(model.state.value.message!!.startsWith("Couldn't install"))
        assertNull(model.state.value.active)
    }

    @Test
    fun resultsAreShownAndConsumed() {
        val failed = InstallEvent.Failed("nope")
        events.post(failed)
        model.eventHandled(failed)
        assertEquals("nope", model.state.value.message)
        assertNull(events.latest.value)
    }

    @Test
    fun failureMessagesNameTheRealProblem() {
        val mismatch = installFailureMessage(
            PackageInstaller.STATUS_FAILURE_CONFLICT,
            "INSTALL_FAILED_UPDATE_INCOMPATIBLE: Existing package signatures do not match",
        )
        assertTrue(mismatch.contains("different key"))
        assertEquals("Install cancelled.", installFailureMessage(PackageInstaller.STATUS_FAILURE_ABORTED, null))
        assertTrue(installFailureMessage(1, "INSTALL_FAILED_VERSION_DOWNGRADE").contains("newer version"))
        assertEquals("Install failed: weird", installFailureMessage(1, "weird"))
    }
}

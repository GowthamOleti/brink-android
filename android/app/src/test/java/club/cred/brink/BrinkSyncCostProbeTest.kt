package club.cred.brink

import android.app.Application
import android.content.Context
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File

/** Temporary cost probe (audit 11-29): runs only with BRINK_SYNC_PROBE set to an output file. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkSyncCostProbeTest {
    private lateinit var context: Context
    private val out = System.getenv("BRINK_SYNC_PROBE")

    @Before fun setUp() {
        assumeTrue(out != null)
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
    }
    @After fun tearDown() { if (out != null) BrinkStorage.closeForTests() }

    // The unit-test classpath compiles against android.jar, which has no java.lang.management.
    val threads: Any = Class.forName("java.lang.management.ManagementFactory").getMethod("getThreadMXBean").invoke(null)
    val allocatedMethod = Class.forName("com.sun.management.ThreadMXBean").getMethod("getCurrentThreadAllocatedBytes")
    val cpuMethod = Class.forName("java.lang.management.ThreadMXBean").getMethod("getCurrentThreadCpuTime")
    fun allocated() = allocatedMethod.invoke(threads) as Long
    fun cpu() = cpuMethod.invoke(threads) as Long
    val lines = StringBuilder()
    inline fun <T> step(name: String, block: () -> T): T {
        System.gc()
        val bytes0 = allocated()
        val cpu0 = cpu()
        val t0 = System.nanoTime()
        val result = block()
        val ms = (System.nanoTime() - t0) / 1_000_000
        val cpu = (cpu() - cpu0) / 1_000_000
        val mb = (allocated() - bytes0) / (1 shl 20)
        lines.append("%-28s wall=%6d ms  cpu=%6d ms  alloc=%6d MB\n".format(name, ms, cpu, mb))
        return result
    }

    @Test fun syncCostsForALargeLibrary() = runBlocking {
        val shows = (System.getenv("BRINK_SYNC_PROBE_SHOWS") ?: "62").toInt()
        val perShow = (System.getenv("BRINK_SYNC_PROBE_EPISODES") ?: "460").toInt()
        val notes = "<p>" + "Show notes with links and sponsor reads. ".repeat(60) + "</p>"
        val description = "A description of this episode. ".repeat(40)
        val catalog = List(shows) { s ->
            val id = "show-$s"
            Show(id, "Show $s", "Publisher", "News", "", R.drawable.vergecast, List(perShow) { e ->
                Episode("$id-episode-$e", id, "Episode $e of show $s", "Show $s", description,
                    "https://example.invalid/$s/$e.mp3", 3_600, "", 0, notesHtml = notes, publishedAt = 1_700_000_000_000L - e * 86_400_000L)
            })
        }
        step("seed catalog") { BrinkCatalogStore.save(context, catalog) }
        lines.append("library: $shows shows x $perShow episodes\n")
        val local = step("local snapshot (upload)") { BrinkBackupSnapshot.afterPendingWrites(context) }
        local.use {
            step("gzip for upload") { local.compressed() }
            lines.append("document bytes=${local.bytes} gzip=${local.compressed().bytes}\n")
            val remote = step("parse remote doc (download)") { local.file.inputStream().use { BrinkPreparedBackup.fromInput(context, it, cloudAudio = true) } }
            remote.use {
                val ids = step("list episode ids") { remote.showIds().toList().flatMap { remote.episodeIds(it).toList() } }
                step("containsEpisode x all") { ids.forEach { remote.containsEpisode(it) } }
                step("episode() x all") { ids.forEach { remote.episode(it) } }
                step("catalog episode x all") { ids.forEach { BrinkCatalogStore.episode(context, it) } }
                step("withSavedText x all") {
                    remote.showIds().forEach { show ->
                        val slot = BrinkCatalogStore.savedSlot(context, show)!!
                        remote.episodeIds(show).forEach { BrinkCatalogStore.withSavedText(context, slot, remote.episode(it)!!) }
                    }
                }
                step("indexedShow x all") { ids.forEach { BrinkCatalogStore.indexedShow(context, it) } }
                lines.append("episodes=${ids.size}\n")
                val baseline = step("parse baseline doc") { local.file.inputStream().use { BrinkPreparedBackup.fromInput(context, it, cloudAudio = true) } }
                val merged = baseline.use { step("three-way merge") { BrinkCloudLibraryMerge.prepare(context, it, local, remote, false) {} } }
                merged.use {
                    step("apply (replaceCatalog)") { BrinkStorage.transaction(context) { merged.replaceCatalog(context) } }
                }
            }
        }
        File(out!!).appendText(lines.toString())
    }
}

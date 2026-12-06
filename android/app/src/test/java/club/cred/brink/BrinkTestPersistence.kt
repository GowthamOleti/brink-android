package club.cred.brink

import java.util.concurrent.TimeUnit

/**
 * Waits for work already queued on the process-wide persistence thread, which outlives every test.
 *
 * Download requests queue BrinkDownloadAutomation reconciles there that hold the test's Application. One that outlives
 * its test reopens the shared library database and wipes the next test's download ownership with a stale installation
 * token, so the next test fails on a null lookup or an empty pending queue. Storage tests call this before resetting
 * storage in setup and before closing it in teardown.
 */
internal fun drainBrinkPersistence() { BrinkPersistenceExecutor.submit { Unit }.get(5, TimeUnit.SECONDS) }

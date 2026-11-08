package club.cred.brink

import android.app.Application
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [28], application = Application::class, manifest = Config.NONE)
class BrinkCollectionsStoreTest {
    private lateinit var context: Context
    @Before fun setup() {
        context = RuntimeEnvironment.getApplication()
        BrinkStorage.closeForTests(); context.deleteDatabase("brink-library.db")
        listOf("brink-native", "brink-progress", "brink-extras", "brink-downloads").forEach {
            context.getSharedPreferences(it, Context.MODE_PRIVATE).edit().clear().commit()
        }
    }
    @After fun teardown() { BrinkStorage.closeForTests() }
    @Test fun editsWriteOnlyChangedEntityAndManifestAndDeletionRemovesItsRow() {
        val store = BrinkCollectionsStore(context)
        val value = BrinkCollections(listOf(BrinkFolder("a", "A", listOf("one")), BrinkFolder("b", "B", listOf("two"))))
        store.save(value)
        SQLiteDatabase.openDatabase(context.getDatabasePath("brink-library.db").absolutePath, null, SQLiteDatabase.OPEN_READWRITE).use { db ->
            db.execSQL("CREATE TABLE collection_write_audit(name TEXT)")
            db.execSQL("CREATE TRIGGER collection_writes AFTER INSERT ON records WHEN new.name LIKE 'collections-v1/%' BEGIN INSERT INTO collection_write_audit(name) VALUES(new.name); END")
            store.save(value.copy(folders = listOf(value.folders[0].copy(name = "Changed"), value.folders[1])))
            db.rawQuery("SELECT name FROM collection_write_audit", null).use { rows ->
                val names = buildList { while (rows.moveToNext()) add(rows.getString(0)) }
                assertEquals(2, names.size)
                assertEquals(1, names.count { it.startsWith("collections-v1/folder/") })
                assertEquals(1, names.count { it == "collections-v1/manifest" })
            }
            store.save(BrinkCollections())
            db.rawQuery("SELECT count(*) FROM records WHERE name LIKE 'collections-v1/folder/%'", null).use { it.moveToFirst(); assertEquals(0, it.getInt(0)) }
        }
    }
    @Test fun recoveryAndRollbackPreserveCollectionRecords() {
        val store = BrinkCollectionsStore(context)
        val original = BrinkCollections(listOf(BrinkFolder("a", "Original", listOf("one"))))
        store.save(original)
        BrinkStorage.saveRecoveryPoint(context)
        store.save(original.copy(folders = listOf(original.folders.single().copy(name = "Changed"))))
        BrinkStorage.recoverPreviousLibrary(context)
        assertEquals(original, store.snapshot())
        assertThrows(IllegalStateException::class.java) {
            BrinkStorage.transaction(context) { store.save(BrinkCollections()); error("Interrupted") }
        }
        assertEquals(original, store.snapshot())
        store.save(BrinkCollectionsStore.decode(org.json.JSONObject()))
        assertEquals(BrinkCollections(), store.snapshot())
    }
}

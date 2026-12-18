package dev.afina.modules.curiosity

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import dev.afina.core.storage.CryptoBox
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

class CuriosityDb(context: Context) : SQLiteOpenHelper(context.applicationContext, "afina-curiosity-v1.db", null, 1) {
    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE curiosity_state(user_id TEXT PRIMARY KEY, payload BLOB, updated_at INTEGER)")
    }
    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        db.execSQL("CREATE TABLE IF NOT EXISTS curiosity_state(user_id TEXT PRIMARY KEY, payload BLOB, updated_at INTEGER)")
    }
}

class SqliteCuriosityStore(context: Context, private val db: CuriosityDb) : CuriosityStore {
    private val crypto = CryptoBox(context.applicationContext)
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true; explicitNulls = false }
    override fun load(userId: String): CuriosityState {
        val c = db.readableDatabase.rawQuery("SELECT payload FROM curiosity_state WHERE user_id=?", arrayOf(userId))
        val raw = try { if (c.moveToFirst() && !c.isNull(0)) c.getBlob(0) else null } finally { c.close() } ?: return CuriosityState()
        return try { json.decodeFromString<CuriosityState>(String(crypto.decrypt(raw), Charsets.UTF_8)) } catch (_: Throwable) { CuriosityState() }
    }
    override fun save(userId: String, state: CuriosityState) {
        val encrypted = crypto.encrypt(json.encodeToString(state).toByteArray(Charsets.UTF_8))
        db.writableDatabase.insertWithOnConflict("curiosity_state", null, ContentValues().apply {
            put("user_id", userId); put("payload", encrypted); put("updated_at", System.currentTimeMillis())
        }, SQLiteDatabase.CONFLICT_REPLACE)
    }
}

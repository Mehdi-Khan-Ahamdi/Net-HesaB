package com.nethesab.app

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class DbUser(
    val id: Int,
    val name: String,
    val mac: String,
    val pin: String,
    val deviceId: String?,
    val limitBytes: Long,
    val usedBytes: Long,
    val blocked: Boolean,
    val lastSeen: String?,
    val lastIp: String?,
    val syncCount: Int,
    val billingMonth: String?,
    val baselineBytes: Long = -1L
)

class DatabaseHelper(context: Context) : SQLiteOpenHelper(context, "net_hesab_local.db", null, 3) {

    override fun onCreate(db: SQLiteDatabase) {
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS users (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                name TEXT NOT NULL,
                mac TEXT UNIQUE NOT NULL,
                pin TEXT UNIQUE NOT NULL,
                device_id TEXT,
                limit_bytes INTEGER NOT NULL,
                used_bytes INTEGER DEFAULT 0,
                blocked INTEGER DEFAULT 0,
                last_seen TEXT,
                last_ip TEXT,
                sync_count INTEGER DEFAULT 0,
                billing_month TEXT,
                baseline_bytes INTEGER DEFAULT -1
            )
        """)
        db.execSQL("""
            CREATE TABLE IF NOT EXISTS app_usage (
                id INTEGER PRIMARY KEY AUTOINCREMENT,
                user_id INTEGER NOT NULL,
                app_name TEXT NOT NULL,
                used_bytes INTEGER DEFAULT 0,
                UNIQUE(user_id, app_name)
            )
        """)
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        try { db.execSQL("ALTER TABLE users ADD COLUMN billing_month TEXT") } catch (_: Exception) {}
        try { db.execSQL("ALTER TABLE users ADD COLUMN baseline_bytes INTEGER DEFAULT -1") } catch (_: Exception) {}
    }

    private fun nowStr(): String = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
    private fun currentMonth(): String = SimpleDateFormat("yyyy-MM", Locale.US).format(Date())

    fun checkMonthlyReset(): List<String> {
        val cur = currentMonth()
        val unblockedMacs = mutableListOf<String>()
        val c = readableDatabase.rawQuery("SELECT id, mac, blocked, billing_month FROM users", null)
        while (c.moveToNext()) {
            val id = c.getInt(0)
            val mac = c.getString(1)
            val blocked = c.getInt(2) == 1
            val bm = c.getString(3)
            if (!bm.isNullOrEmpty() && bm != cur) {
                writableDatabase.execSQL(
                    "UPDATE users SET used_bytes = 0, baseline_bytes = 0, blocked = 0, billing_month = ? WHERE id = ?",
                    arrayOf(cur, id)
                )
                writableDatabase.delete("app_usage", "user_id = ?", arrayOf(id.toString()))
                if (blocked) unblockedMacs.add(mac)
            } else if (bm.isNullOrEmpty()) {
                writableDatabase.execSQL("UPDATE users SET billing_month = ? WHERE id = ?", arrayOf(cur, id))
            }
        }
        c.close()
        return unblockedMacs
    }

    fun addUser(name: String, mac: String, pin: String, limitGb: Double): Pair<Boolean, String> {
        val cleanName = name.trim()
        val cleanMac = mac.trim().replace("-", ":").lowercase()
        val cleanPin = pin.trim()
        if (cleanName.isEmpty() || cleanMac.isEmpty() || cleanPin.isEmpty() || limitGb <= 0) {
            return Pair(false, "همه فیلدها را با مقادیر معتبر پر کنید")
        }
        val limitBytes = (limitGb * 1024.0 * 1024.0 * 1024.0).toLong()
        val cv = ContentValues().apply {
            put("name", cleanName)
            put("mac", cleanMac)
            put("pin", cleanPin)
            put("limit_bytes", limitBytes)
            put("billing_month", currentMonth())
            put("baseline_bytes", -1L)
        }
        return try {
            val res = writableDatabase.insertOrThrow("users", null, cv)
            if (res != -1L) Pair(true, "کاربر با موفقیت اضافه شد")
            else Pair(false, "خطا در ثبت کاربر")
        } catch (e: Exception) {
            Pair(false, "این MAC یا رمز (PIN) قبلاً ثبت شده است")
        }
    }

    fun addExtraGb(userId: Int, extraGb: Double): Pair<Boolean, String?> {
        if (extraGb <= 0) return Pair(false, null)
        val user = getUserById(userId) ?: return Pair(false, null)
        val newLimit = user.limitBytes + (extraGb * 1024.0 * 1024.0 * 1024.0).toLong()
        val shouldUnblock = user.blocked && user.usedBytes < newLimit
        val newBlocked = if (shouldUnblock) 0 else if (user.blocked) 1 else 0
        val cv = ContentValues().apply {
            put("limit_bytes", newLimit)
            put("blocked", newBlocked)
        }
        writableDatabase.update("users", cv, "id = ?", arrayOf(userId.toString()))
        return Pair(shouldUnblock, user.mac)
    }

    fun exportSyncPayload(): JSONObject {
        val arr = JSONArray()
        val c = readableDatabase.rawQuery("SELECT * FROM users", null)
        while (c.moveToNext()) {
            val u = readUser(c)
            arr.put(JSONObject().apply {
                put("name", u.name)
                put("mac", u.mac)
                put("pin", u.pin)
                put("device_id", u.deviceId ?: JSONObject.NULL)
                put("limit_bytes", u.limitBytes)
                put("used_bytes", u.usedBytes)
                put("blocked", if (u.blocked) 1 else 0)
                put("last_seen", u.lastSeen ?: JSONObject.NULL)
                put("last_ip", u.lastIp ?: JSONObject.NULL)
                put("billing_month", u.billingMonth ?: currentMonth())
            })
        }
        c.close()
        return JSONObject().put("users", arr)
    }

    fun mergeSyncResponse(jsonStr: String) {
        val arr = JSONObject(jsonStr).optJSONArray("users") ?: return
        val db = writableDatabase
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            val mac = o.getString("mac").lowercase()
            val c = db.rawQuery("SELECT * FROM users WHERE mac = ?", arrayOf(mac))
            if (!c.moveToFirst()) {
                c.close()
                val cv = ContentValues().apply {
                    put("name", o.getString("name"))
                    put("mac", mac)
                    put("pin", o.getString("pin"))
                    if (!o.isNull("device_id")) put("device_id", o.getString("device_id"))
                    put("limit_bytes", o.getLong("limit_bytes"))
                    put("used_bytes", o.getLong("used_bytes"))
                    put("blocked", o.getInt("blocked"))
                    if (!o.isNull("last_seen")) put("last_seen", o.getString("last_seen"))
                    if (!o.isNull("last_ip")) put("last_ip", o.getString("last_ip"))
                    put("billing_month", o.optString("billing_month", currentMonth()))
                    put("baseline_bytes", -1L)
                }
                try { db.insertOrThrow("users", null, cv) } catch (_: Exception) {}
            } else {
                val ex = readUser(c)
                c.close()
                val mergedLimit = maxOf(ex.limitBytes, o.getLong("limit_bytes"))
                val mergedUsed = maxOf(ex.usedBytes, o.getLong("used_bytes"))
                val mergedBlocked = if (mergedUsed >= mergedLimit) 1 else o.getInt("blocked")
                val cv = ContentValues().apply {
                    put("limit_bytes", mergedLimit)
                    put("used_bytes", mergedUsed)
                    put("blocked", mergedBlocked)
                    if (ex.deviceId.isNullOrEmpty() && !o.isNull("device_id")) put("device_id", o.getString("device_id"))
                    if (!o.isNull("last_seen")) put("last_seen", o.getString("last_seen"))
                    if (!o.isNull("last_ip")) put("last_ip", o.getString("last_ip"))
                }
                db.update("users", cv, "id = ?", arrayOf(ex.id.toString()))
            }
        }
    }

    fun deleteUser(userId: Int) {
        writableDatabase.delete("app_usage", "user_id = ?", arrayOf(userId.toString()))
        writableDatabase.delete("users", "id = ?", arrayOf(userId.toString()))
    }

    fun getUserById(userId: Int): DbUser? {
        val c = readableDatabase.rawQuery("SELECT * FROM users WHERE id = ?", arrayOf(userId.toString()))
        val user = if (c.moveToFirst()) readUser(c) else null
        c.close()
        return user
    }

    fun getUserByPin(pin: String): DbUser? {
        val c = readableDatabase.rawQuery("SELECT * FROM users WHERE pin = ?", arrayOf(pin.trim()))
        val user = if (c.moveToFirst()) readUser(c) else null
        c.close()
        return user
    }

    fun getUserByPinAndDevice(pin: String, deviceId: String): DbUser? {
        val c = readableDatabase.rawQuery(
            "SELECT * FROM users WHERE pin = ? AND device_id = ?",
            arrayOf(pin.trim(), deviceId)
        )
        val user = if (c.moveToFirst()) readUser(c) else null
        c.close()
        return user
    }

    fun updateLogin(userId: Int, deviceId: String, clientIp: String?) {
        val cv = ContentValues().apply {
            put("device_id", deviceId)
            put("last_seen", nowStr())
            if (!clientIp.isNullOrEmpty()) put("last_ip", clientIp)
        }
        writableDatabase.update("users", cv, "id = ?", arrayOf(userId.toString()))
    }

    fun updateReport(userId: Int, apps: List<Pair<String, Long>>, clientIp: String?): Pair<Long, Boolean> {
        val user = getUserById(userId) ?: return Pair(0L, false)
        var rawTotalBytes = 0L
        val db = writableDatabase
        db.beginTransaction()
        try {
            for ((appName, bytes) in apps) {
                rawTotalBytes += bytes
                db.execSQL(
                    """
                    INSERT INTO app_usage (user_id, app_name, used_bytes)
                    VALUES (?, ?, ?)
                    ON CONFLICT(user_id, app_name) DO UPDATE SET used_bytes = excluded.used_bytes
                    """,
                    arrayOf(userId, appName, bytes)
                )
            }

            // اگر اولین گزارش کاربر است، مصرف قبلیِ این ماه را به عنوان نقطه صفر ثبت کن
            val baseline = if (user.baselineBytes < 0L) rawTotalBytes else user.baselineBytes
            val countedBytes = (rawTotalBytes - baseline).coerceAtLeast(0L)
            val newBlocked = if (countedBytes >= user.limitBytes) 1 else 0

            db.execSQL(
                """
                UPDATE users
                SET used_bytes = ?, baseline_bytes = ?, blocked = ?, last_seen = ?, last_ip = COALESCE(?, last_ip), sync_count = COALESCE(sync_count, 0) + 1
                WHERE id = ?
                """,
                arrayOf(countedBytes, baseline, newBlocked, nowStr(), clientIp, userId)
            )
            db.setTransactionSuccessful()
            return Pair(countedBytes, newBlocked == 1)
        } finally {
            db.endTransaction()
        }
    }

    fun toggleUserBlock(userId: Int): Pair<Boolean, String>? {
        val user = getUserById(userId) ?: return null
        val newBlocked = !user.blocked
        val cv = ContentValues().apply { put("blocked", if (newBlocked) 1 else 0) }
        writableDatabase.update("users", cv, "id = ?", arrayOf(userId.toString()))
        return Pair(newBlocked, user.mac)
    }

    fun getAllAdminUsers(): List<AdminUser> {
        val list = mutableListOf<AdminUser>()
        val c = readableDatabase.rawQuery("SELECT * FROM users ORDER BY id DESC", null)
        while (c.moveToNext()) {
            val u = readUser(c)
            val apps = mutableListOf<AdminAppUsage>()
            val ac = readableDatabase.rawQuery(
                "SELECT app_name, used_bytes FROM app_usage WHERE user_id = ? ORDER BY used_bytes DESC LIMIT 6",
                arrayOf(u.id.toString())
            )
            while (ac.moveToNext()) {
                apps.add(
                    AdminAppUsage(
                        name = ac.getString(0),
                        mb = Math.round((ac.getLong(1) / (1024.0 * 1024.0)) * 100.0) / 100.0
                    )
                )
            }
            ac.close()

            list.add(
                AdminUser(
                    id = u.id,
                    name = u.name,
                    mac = u.mac,
                    pin = u.pin,
                    limitMb = Math.round((u.limitBytes / (1024.0 * 1024.0)) * 10.0) / 10.0,
                    usedMb = Math.round((u.usedBytes / (1024.0 * 1024.0)) * 100.0) / 100.0,
                    blocked = u.blocked,
                    lastSeen = u.lastSeen ?: "هنوز وصل نشده",
                    lastIp = u.lastIp ?: "",
                    apps = apps
                )
            )
        }
        c.close()
        return list
    }

    private fun readUser(c: android.database.Cursor): DbUser {
        val bmIdx = c.getColumnIndex("billing_month")
        val blIdx = c.getColumnIndex("baseline_bytes")
        return DbUser(
            id = c.getInt(c.getColumnIndexOrThrow("id")),
            name = c.getString(c.getColumnIndexOrThrow("name")),
            mac = c.getString(c.getColumnIndexOrThrow("mac")),
            pin = c.getString(c.getColumnIndexOrThrow("pin")),
            deviceId = c.getString(c.getColumnIndexOrThrow("device_id")),
            limitBytes = c.getLong(c.getColumnIndexOrThrow("limit_bytes")),
            usedBytes = c.getLong(c.getColumnIndexOrThrow("used_bytes")),
            blocked = c.getInt(c.getColumnIndexOrThrow("blocked")) == 1,
            lastSeen = c.getString(c.getColumnIndexOrThrow("last_seen")),
            lastIp = c.getString(c.getColumnIndexOrThrow("last_ip")),
            syncCount = c.getInt(c.getColumnIndexOrThrow("sync_count")),
            billingMonth = if (bmIdx >= 0) c.getString(bmIdx) else null,
            baselineBytes = if (blIdx >= 0) c.getLong(blIdx) else -1L
        )
    }
}
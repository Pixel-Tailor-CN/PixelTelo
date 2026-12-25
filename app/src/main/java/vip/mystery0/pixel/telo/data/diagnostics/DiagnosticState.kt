package vip.mystery0.pixel.telo.data.diagnostics

import android.Manifest
import android.app.ActivityManager
import android.app.ApplicationExitInfo
import android.app.role.RoleManager
import android.app.usage.UsageStatsManager
import android.content.Context
import android.content.pm.PackageManager
import android.database.sqlite.SQLiteDatabase
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.telephony.SubscriptionManager
import vip.mystery0.pixel.telo.BuildConfig
import vip.mystery0.pixel.telo.data.preferences.CallHandlingPreferences
import vip.mystery0.pixel.telo.data.preferences.CommunityReportPreferences
import vip.mystery0.pixel.telo.data.preferences.LocalNumberLabelPreferences
import vip.mystery0.pixel.telo.viewmodel.LocationOverlayDataSource
import vip.mystery0.pixel.telo.viewmodel.LocationOverlayDisplayMode
import vip.mystery0.pixel.telo.viewmodel.LocationOverlayStyle
import vip.mystery0.pixel.telo.viewmodel.RepeatCallStrategy
import vip.mystery0.pixel.telo.viewmodel.SettingViewModel as Keys
import vip.mystery0.pixel.telo.worker.OfflineDatabaseUpdateScheduler as Updates
import java.time.Instant
import java.util.Locale

/** 只允许固定键、枚举、计数和版本。独立进程不初始化 Room，也不打开自建配置仓库。 */
internal class DiagnosticState(private val context: Context) {
    fun deviceFields() = mapOf(
        "appVersion" to BuildConfig.VERSION_NAME,
        "appVersionCode" to BuildConfig.VERSION_CODE.toString(),
        "androidVersion" to Build.VERSION.RELEASE,
        "sdkInt" to Build.VERSION.SDK_INT.toString(),
        "deviceManufacturer" to Build.MANUFACTURER,
        "deviceModel" to Build.MODEL,
        "buildFingerprint" to Build.FINGERPRINT,
        "romDisplay" to Build.DISPLAY,
    )

    fun snapshot(backend: String?) = buildString {
        fun field(key: String, value: () -> Any?) {
            val data = runCatching(value).getOrElse { "unavailable (" + it.javaClass.simpleName + ")" }
            appendLine("$key=$data")
        }
        deviceFields().forEach { (key, value) -> appendLine("$key=$value") }
        appendLine("applicationId="+BuildConfig.APPLICATION_ID)
        appendLine("debug="+BuildConfig.DEBUG)
        appendLine("abis="+Build.SUPPORTED_ABIS.joinToString())
        appendLine("brand="+Build.BRAND)
        appendLine("device="+Build.DEVICE)
        appendLine("securityPatch="+Build.VERSION.SECURITY_PATCH)
        appendLine("locale="+Locale.getDefault().toLanguageTag())
        field("ROLE_CALL_SCREENING") {
            context.getSystemService(RoleManager::class.java)?.isRoleHeld(RoleManager.ROLE_CALL_SCREENING)
        }
        listOf(
            Manifest.permission.READ_CONTACTS, Manifest.permission.WRITE_CONTACTS,
            Manifest.permission.READ_CALL_LOG, Manifest.permission.READ_PHONE_STATE,
            Manifest.permission.CAMERA,
        ).forEach { permission ->
            field(permission.substringAfterLast('.')) {
                context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED
            }
        }
        field("POST_NOTIFICATIONS") {
            if (Build.VERSION.SDK_INT >= 33) {
                context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
            } else "not applicable"
        }
        field("SYSTEM_ALERT_WINDOW") { Settings.canDrawOverlays(context) }
        field("activeSubscriptionInfoCount") {
            if (context.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED) {
                context.getSystemService(SubscriptionManager::class.java)?.activeSubscriptionInfoCount
            } else "unavailable"
        }
        val power = context.getSystemService(PowerManager::class.java)
        val am = context.getSystemService(ActivityManager::class.java)
        field("ignoringBatteryOptimizations") { power?.isIgnoringBatteryOptimizations(context.packageName) }
        field("powerSaveMode") { power?.isPowerSaveMode }
        field("backgroundRestricted") { am?.isBackgroundRestricted }
        field("appStandbyBucket") {
            when (val bucket = context.getSystemService(UsageStatsManager::class.java)?.appStandbyBucket) {
                5 -> "EXEMPTED"
                10 -> "ACTIVE"
                20 -> "WORKING_SET"
                30 -> "FREQUENT"
                40 -> "RARE"
                45 -> "RESTRICTED"
                50 -> "NEVER"
                else -> bucket
            }
        }
        if (Build.VERSION.SDK_INT >= 30) field("exitReasons") {
            val names = ApplicationExitInfo::class.java.fields.filter { it.name.startsWith("REASON_") }
                .associate { it.getInt(null) to it.name }
            am?.getHistoricalProcessExitReasons(context.packageName, 0, 5)?.joinToString("\n") {
                // 系统描述可能拼入任意异常文本，只记录是否存在。
                "reason="+(names[it.reason] ?: it.reason)+" status="+it.status+
                    " timestamp="+Instant.ofEpochMilli(it.timestamp)+" importance="+it.importance+
                    " description="+if (it.description == null) "absent" else "<REDACTED>"
            }
        }
        field("backend") { backend ?: "unavailable" }
        field("preferences") { preferences() }
        for ((name, tables) in mapOf(
            "mast.db" to listOf("spam_numbers"),
            "phone_location.db" to listOf("phone_prefixes"),
            "app-database" to listOf("blocked_calls", "user_list", "local_number_labels", "repeat_call_records"),
        )) {
            val file = context.getDatabasePath(name)
            appendLine("$name exists="+file.isFile+" bytes="+file.length())
            if (!file.isFile) continue
            field("$name.schema") {
                // 不使用默认损坏处理器，防止诊断时删除损坏的数据库。
                SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READONLY, { }).use { db ->
                    if (name != "app-database") field("$name.version") {
                        db.rawQuery("SELECT value FROM metadata WHERE key='version' LIMIT 1", null).use {
                            if (it.moveToFirst()) it.getString(0)?.take(80) else null
                        }
                    }
                    tables.forEach { table ->
                        field("$table.count") {
                            db.rawQuery("SELECT COUNT(*) FROM $table", null).use {
                                it.moveToFirst()
                                it.getLong(0)
                            }
                        }
                    }
                    db.version
                }
            }
        }
    }

    private fun preferences() = buildString {
        val prefs = context.getSharedPreferences("pixel_telo", Context.MODE_PRIVATE)
        val calls = CallHandlingPreferences(prefs)
        val community = CommunityReportPreferences(prefs)
        fun <T : Enum<T>> option(key: String, options: List<T>, fallback: T) =
            options.firstOrNull { it.name == prefs.getString(key, null) } ?: fallback
        appendLine()
        appendLine("alwaysRecord="+prefs.getBoolean(Keys.KEY_ALWAYS_RECORD, false))
        appendLine("noNetworkQuery="+prefs.getBoolean(Keys.KEY_NO_NETWORK_QUERY, false))
        appendLine("networkTimeout="+prefs.getInt(Keys.KEY_NETWORK_TIMEOUT, 5).coerceIn(1, 10))
        appendLine("callHandlingStrategy="+calls.readStrategy())
        val legacy = if (prefs.getBoolean(Keys.KEY_ALLOW_REPEAT_CALL, false)) RepeatCallStrategy.SILENCE
            else RepeatCallStrategy.UNCHANGED
        appendLine("repeatCallStrategy="+option(Keys.KEY_REPEAT_CALL_STRATEGY, RepeatCallStrategy.entries, legacy))
        appendLine("repeatCallWindowMinutes="+calls.markedWindowMinutes())
        appendLine("strangerCallsEnabled="+calls.strangerEnabled())
        with(calls.readStrangerPolicy()) {
            appendLine("strangerPolicy first=$firstCall repeat=$repeatCall window=$windowMinutes " +
                "allowLocationWhitelist=$allowLocationWhitelist generation=$generation")
        }
        appendLine("showLocationOverlay="+prefs.getBoolean(Keys.KEY_SHOW_LOCATION_OVERLAY, false))
        appendLine("locationOverlayDataSource="+option(Keys.KEY_LOCATION_OVERLAY_DATA_SOURCE,
            LocationOverlayDataSource.entries, LocationOverlayDataSource.ONLINE_FIRST))
        appendLine("locationOverlayDisplayMode="+option(Keys.KEY_LOCATION_OVERLAY_DISPLAY_MODE,
            LocationOverlayDisplayMode.entries, LocationOverlayDisplayMode.FIXED_DURATION))
        appendLine("locationOverlayDurationSeconds="+prefs.getInt(Keys.KEY_LOCATION_OVERLAY_DURATION_SECONDS, 6).coerceIn(3, 30))
        appendLine("locationOverlayStyle="+option(Keys.KEY_LOCATION_OVERLAY_STYLE,
            LocationOverlayStyle.entries, LocationOverlayStyle.CARD))
        appendLine("showLocalNumberLabels="+LocalNumberLabelPreferences(prefs).enabled.value)
        appendLine("feedbackNotification="+prefs.getBoolean(Keys.KEY_FEEDBACK_NOTIFICATION, true))
        appendLine("callStateVibrationEnabled="+prefs.getBoolean(Keys.KEY_CALL_STATE_VIBRATION, false))
        appendLine("communityBlock="+community.blockEnabled.value)
        appendLine("trustNormal="+community.trustNormalEnabled.value)
        appendLine("spamThreshold="+community.spamThreshold.value)
        appendLine("normalThreshold="+community.normalThreshold.value)
        appendLine("autoCheckUpdate="+prefs.getBoolean(Updates.KEY_AUTO_CHECK_UPDATE, false))
        appendLine("autoDownloadUpdate="+prefs.getBoolean(Updates.KEY_AUTO_DOWNLOAD_UPDATE, false))
        appendLine("intervalHours="+prefs.getInt(Updates.KEY_AUTO_CHECK_UPDATE_INTERVAL_HOURS, Updates.DEFAULT_UPDATE_INTERVAL_HOURS))
    }
}

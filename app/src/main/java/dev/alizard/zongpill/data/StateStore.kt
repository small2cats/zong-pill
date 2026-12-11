package dev.alizard.zongpill.data

import android.appwidget.AppWidgetManager
import android.content.Context
import android.content.SharedPreferences
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject

class StateStore private constructor(context: Context) {

    private val prefs: SharedPreferences =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private val _snapshotFlow = MutableStateFlow(readSnapshot())
    val snapshotFlow: StateFlow<ZongSnapshot> = _snapshotFlow.asStateFlow()

    private val _alertSettingsFlow = MutableStateFlow(readAlertSettings())
    val alertSettingsFlow: StateFlow<AlertSettings> = _alertSettingsFlow.asStateFlow()

    @Synchronized
    fun getSnapshot(): ZongSnapshot = _snapshotFlow.value

    @Synchronized
    fun saveSnapshot(snapshot: ZongSnapshot) {
        prefs.edit().putString(KEY_SNAPSHOT, encodeSnapshot(snapshot).toString()).apply()
        _snapshotFlow.value = snapshot
    }

    @Synchronized
    fun getAlertSettings(): AlertSettings = _alertSettingsFlow.value

    @Synchronized
    fun saveAlertSettings(settings: AlertSettings) {
        prefs.edit()
            .putBoolean(KEY_LOW_DATA_ENABLED, settings.lowDataAlertEnabled)
            .putInt(KEY_LOW_DATA_THRESHOLD_MB, settings.lowDataThresholdMb)
            .putBoolean(KEY_EXPIRY_TODAY_ENABLED, settings.expiryTodayAlertEnabled)
            .apply()
        _alertSettingsFlow.value = settings
    }

    @Synchronized
    fun getAlertHistory(): AlertHistory {
        return AlertHistory(
            lowDataAlertSentForCycle = prefs.getBoolean(KEY_LOW_DATA_SENT, false),
            lastExpiryAlertDate = prefs.getString(KEY_LAST_EXPIRY_ALERT_DATE, null),
            lastCycleSignature = prefs.getString(KEY_LAST_CYCLE_SIG, null)
        )
    }

    @Synchronized
    fun saveAlertHistory(history: AlertHistory) {
        prefs.edit()
            .putBoolean(KEY_LOW_DATA_SENT, history.lowDataAlertSentForCycle)
            .putString(KEY_LAST_EXPIRY_ALERT_DATE, history.lastExpiryAlertDate)
            .putString(KEY_LAST_CYCLE_SIG, history.lastCycleSignature)
            .apply()
    }

    @Synchronized
    fun getAppWidgetId(): Int {
        return prefs.getInt(KEY_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
    }

    @Synchronized
    fun saveAppWidgetId(id: Int) {
        prefs.edit().putInt(KEY_APPWIDGET_ID, id).apply()
    }

    private fun readAlertSettings(): AlertSettings {
        return AlertSettings(
            lowDataAlertEnabled = prefs.getBoolean(KEY_LOW_DATA_ENABLED, true),
            lowDataThresholdMb = prefs.getInt(KEY_LOW_DATA_THRESHOLD_MB, 250),
            expiryTodayAlertEnabled = prefs.getBoolean(KEY_EXPIRY_TODAY_ENABLED, true)
        )
    }

    private fun readSnapshot(): ZongSnapshot {
        val raw = prefs.getString(KEY_SNAPSHOT, null) ?: return ZongSnapshot()
        return try {
            decodeSnapshot(JSONObject(raw))
        } catch (_: Exception) {
            ZongSnapshot()
        }
    }

    private fun encodeSnapshot(s: ZongSnapshot): JSONObject {
        val bucketsArr = JSONArray()
        for (b in s.activeBuckets) {
            bucketsArr.put(
                JSONObject().apply {
                    put("promName", b.promName)
                    put("remainingMb", b.remainingMb)
                    put("totalMb", b.totalMb)
                    put("expiresOnRaw", b.expiresOnRaw)
                    if (b.expiresAtEpochMs != null) put("expiresAtEpochMs", b.expiresAtEpochMs)
                }
            )
        }
        return JSONObject().apply {
            if (s.serverRemainingMb != null) put("serverRemainingMb", s.serverRemainingMb)
            if (s.totalPackageMb != null) put("totalPackageMb", s.totalPackageMb)
            if (s.balancePkr != null) put("balancePkr", s.balancePkr)
            if (s.balanceExpiryText != null) put("balanceExpiryText", s.balanceExpiryText)
            if (s.packageName != null) put("packageName", s.packageName)
            if (s.expiresAtEpochMs != null) put("expiresAtEpochMs", s.expiresAtEpochMs)
            if (s.expiresOnRaw != null) put("expiresOnRaw", s.expiresOnRaw)
            if (s.remainingMins != null) put("remainingMins", s.remainingMins)
            if (s.remainingSms != null) put("remainingSms", s.remainingSms)
            put("activeBuckets", bucketsArr)
            put("lastSyncEpochMs", s.lastSyncEpochMs)
            put("lastSyncSource", s.lastSyncSource)
            put("lastDbMtimeSec", s.lastDbMtimeSec)
            if (s.lastDbContentHash != null) put("lastDbContentHash", s.lastDbContentHash)
            put("baselineMobileBytes", s.baselineMobileBytes)
            put("baselineBootElapsedMs", s.baselineBootElapsedMs)
            if (s.lastError != null) put("lastError", s.lastError)
        }
    }

    private fun decodeSnapshot(j: JSONObject): ZongSnapshot {
        val buckets = mutableListOf<DataBucket>()
        val arr = j.optJSONArray("activeBuckets")
        if (arr != null) {
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                buckets.add(
                    DataBucket(
                        promName = obj.optString("promName"),
                        remainingMb = obj.optDouble("remainingMb", 0.0),
                        totalMb = obj.optDouble("totalMb", 0.0),
                        expiresOnRaw = obj.optString("expiresOnRaw"),
                        expiresAtEpochMs = if (obj.has("expiresAtEpochMs")) obj.optLong("expiresAtEpochMs") else null
                    )
                )
            }
        }
        return ZongSnapshot(
            serverRemainingMb = if (j.has("serverRemainingMb")) j.optDouble("serverRemainingMb") else null,
            totalPackageMb = if (j.has("totalPackageMb")) j.optDouble("totalPackageMb") else null,
            balancePkr = if (j.has("balancePkr")) j.optDouble("balancePkr") else null,
            balanceExpiryText = if (j.has("balanceExpiryText")) j.optString("balanceExpiryText") else null,
            packageName = if (j.has("packageName")) j.optString("packageName") else null,
            expiresAtEpochMs = if (j.has("expiresAtEpochMs")) j.optLong("expiresAtEpochMs") else null,
            expiresOnRaw = if (j.has("expiresOnRaw")) j.optString("expiresOnRaw") else null,
            remainingMins = if (j.has("remainingMins")) j.optInt("remainingMins") else null,
            remainingSms = if (j.has("remainingSms")) j.optInt("remainingSms") else null,
            activeBuckets = buckets,
            lastSyncEpochMs = j.optLong("lastSyncEpochMs", 0L),
            lastSyncSource = j.optString("lastSyncSource", "Not synced"),
            lastDbMtimeSec = j.optLong("lastDbMtimeSec", 0L),
            lastDbContentHash = if (j.has("lastDbContentHash")) j.optString("lastDbContentHash") else null,
            baselineMobileBytes = j.optLong("baselineMobileBytes", -1L),
            baselineBootElapsedMs = j.optLong("baselineBootElapsedMs", 0L),
            lastError = if (j.has("lastError")) j.optString("lastError") else null
        )
    }

    companion object {
        private const val PREFS_NAME = "zong_pill_prefs"
        private const val KEY_SNAPSHOT = "snapshot_json"
        private const val KEY_LOW_DATA_ENABLED = "low_data_enabled"
        private const val KEY_LOW_DATA_THRESHOLD_MB = "low_data_threshold_mb"
        private const val KEY_EXPIRY_TODAY_ENABLED = "expiry_today_enabled"
        private const val KEY_LOW_DATA_SENT = "low_data_sent"
        private const val KEY_LAST_EXPIRY_ALERT_DATE = "last_expiry_alert_date"
        private const val KEY_LAST_CYCLE_SIG = "last_cycle_sig"
        private const val KEY_APPWIDGET_ID = "bound_appwidget_id"

        @Volatile
        private var instance: StateStore? = null

        fun getInstance(context: Context): StateStore {
            return instance ?: synchronized(this) {
                instance ?: StateStore(context).also { instance = it }
            }
        }
    }
}

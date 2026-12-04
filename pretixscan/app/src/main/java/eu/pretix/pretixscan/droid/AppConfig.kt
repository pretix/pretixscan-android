package eu.pretix.pretixscan.droid

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import androidx.preference.PreferenceManager
import com.fasterxml.jackson.databind.DeserializationFeature
import com.fasterxml.jackson.databind.ObjectMapper
import com.fasterxml.jackson.databind.SerializationFeature
import com.fasterxml.jackson.databind.module.SimpleModule
import com.fasterxml.jackson.datatype.joda.JodaModule
import com.fasterxml.jackson.module.kotlin.KotlinFeature
import com.fasterxml.jackson.module.kotlin.KotlinModule
import eu.pretix.libpretixsync.api.PretixApi
import eu.pretix.libpretixsync.config.ConfigStore
import eu.pretix.libpretixnfc.android.platform.AndroidKeyStore
import eu.pretix.libpretixnfc.platform.HardwareBackedKeyStore
import eu.pretix.libpretixsync.serialization.JSONArrayDeserializer
import eu.pretix.libpretixsync.serialization.JSONArraySerializer
import eu.pretix.libpretixsync.serialization.JSONObjectDeserializer
import eu.pretix.libpretixsync.serialization.JSONObjectSerializer
import eu.pretix.pretixscan.utils.KeystoreHelper
import org.joda.time.DateTime
import org.json.JSONArray
import org.json.JSONObject

data class EventSelection(
        val eventSlug: String,
        val eventName: String,
        val subEventId: Long?,
        val checkInList: Long,
        val dateFrom: DateTime?,
        val dateTo: DateTime?,
)

val om = ObjectMapper().apply {
    registerModule(JodaModule())
    registerModule(KotlinModule.Builder()
            .withReflectionCacheSize(512)
            .configure(KotlinFeature.NullToEmptyCollection, false)
            .configure(KotlinFeature.NullToEmptyMap, false)
            .configure(KotlinFeature.NullIsSameAsDefault, false)
            .configure(KotlinFeature.SingletonSupport, true)
            .configure(KotlinFeature.StrictNullChecks, false)
            .build())
    val jsonModule = SimpleModule().apply {
        addDeserializer(JSONObject::class.java, JSONObjectDeserializer())
        addDeserializer(JSONArray::class.java, JSONArrayDeserializer())
        addSerializer(JSONObject::class.java, JSONObjectSerializer())
        addSerializer(JSONArray::class.java, JSONArraySerializer())
    }
    registerModule(jsonModule)
    configure(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES, false)
    configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false)
    configure(SerializationFeature.WRITE_DATES_WITH_CONTEXT_TIME_ZONE, false)
    configure(SerializationFeature.WRITE_DATES_WITH_ZONE_ID, true)
    configure(DeserializationFeature.ADJUST_DATES_TO_CONTEXT_TIME_ZONE, false)
}


class AppConfig(ctx: Context) : ConfigStore {
    private val prefs: SharedPreferences
    private val default_prefs: SharedPreferences

    init {
        prefs = ctx.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        default_prefs = PreferenceManager.getDefaultSharedPreferences(ctx)
        migrate()
    }

    private fun migrate() {
        if (prefs.contains(PREFS_KEY_LEGACY_AUTOPRINTBADGES)) {
            prefs.edit()
                .putString(PREFS_KEY_AUTOPRINTBADGES, if (prefs.getBoolean(PREFS_KEY_LEGACY_AUTOPRINTBADGES, false)) "true" else "false")
                .remove(PREFS_KEY_LEGACY_AUTOPRINTBADGES)
                .commit()
        }
        if (!prefs.contains(PREFS_KEY_AUTOPRINTBADGES)) {
            prefs.edit()
                .putString(PREFS_KEY_AUTOPRINTBADGES, "once")
                .commit()
        }
    }

    override fun isDebug(): Boolean {
        return BuildConfig.DEBUG
    }

    override fun isConfigured(): Boolean {
        return prefs.contains(PREFS_KEY_API_URL)
    }

    fun setDeviceConfig(url: String, key: String, orga_slug: String, device_id: Long, serial: String, sent_version: Int) {
        val ckey = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M)
            KeystoreHelper.secureValue(key, true)
        else key
        prefs.edit()
                .putString(PREFS_KEY_API_URL, url)
                .putString(PREFS_KEY_API_KEY, ckey)
                .putString(PREFS_KEY_ORGANIZER_SLUG, orga_slug)
                .putLong(PREFS_KEY_DEVICE_ID, device_id)
                .putString(PREFS_KEY_DEVICE_SERIAL, serial)
                .putInt(PREFS_KEY_DEVICE_KNOWN_VERSION, sent_version)
                .remove(PREFS_KEY_LAST_DOWNLOAD)
                .remove(PREFS_KEY_LAST_SYNC)
                .remove(PREFS_KEY_LAST_FAILED_SYNC)
                .remove(PREFS_KEY_LAST_STATUS_DATA)
                .remove(PREFS_KEY_DEVICE_KNOWN_INFO)
                .apply()
    }

    @SuppressLint("ApplySharedPref")
    fun resetDeviceConfig() {
        prefs.edit().clear().commit()
        default_prefs.edit().clear().commit()
    }

    override fun getApiVersion(): Int {
        return prefs.getInt(PREFS_KEY_API_VERSION, PretixApi.SUPPORTED_API_VERSION)
    }

    override fun getSyncCycleId(): String? = prefs.getString(PREFS_KEY_SYNC_CYCLE_ID, "0")

    var eventSelection: List<EventSelection>
        get() {
            val s = prefs.getString(PREFS_KEY_EVENT_SELECTION, null)
            if (s == null) {
                if (prefs.contains(LEGACY_PREFS_KEY_EVENT_SLUG) && prefs.getLong(LEGACY_PREFS_KEY_CHECKINLIST_ID, 0L) > 0) {
                    return listOf(EventSelection(
                            prefs.getString(LEGACY_PREFS_KEY_EVENT_SLUG, "")!!,
                            prefs.getString(LEGACY_PREFS_KEY_EVENT_NAME, "")!!,
                            prefs.getLong(LEGACY_PREFS_KEY_SUBEVENT_ID, -1),
                            prefs.getLong(LEGACY_PREFS_KEY_CHECKINLIST_ID, -1),
                            null, null
                    ))
                } else {
                    return emptyList()
                }
            }
            return om.readerForListOf(EventSelection::class.java).readValue(s)
        }
        set (value) {
            prefs.edit().putString(PREFS_KEY_EVENT_SELECTION, om.writeValueAsString(value)).apply()
        }

    fun eventSelectionToMap(): Map<String, Long> {
        return eventSelection.map { it.eventSlug to it.checkInList }.toMap()
    }

    fun addOrReplaceEvent(event: EventSelection) {
        val s = eventSelection.toMutableList()
        val idx = s.indexOfFirst { it.eventSlug == event.eventSlug }
        s.removeIf { it.eventSlug == event.eventSlug }
        if (idx >= 0) {
            s.add(idx, event)
        } else {
            s.add(event)
        }
        eventSelection = s
    }

    fun removeEvent(eventSlug: String) {
        val s = eventSelection.toMutableList()
        s.removeIf { it.eventSlug == eventSlug }
        eventSelection = s
    }

    override fun getSynchronizedEvents(): List<String> {
        return eventSelection.map { it.eventSlug }
    }

    override fun getSelectedSubeventForEvent(event: String): Long? {
        return eventSelection.find { it.eventSlug == event }?.subEventId
    }

    override fun getSelectedCheckinListForEvent(event: String): Long? {
        return eventSelection.find { it.eventSlug == event }?.checkInList
    }

    fun setSyncCycleId(value: String?) = prefs.edit().putString(PREFS_KEY_SYNC_CYCLE_ID, value).apply()

    override fun getOrganizerSlug(): String {
        return prefs.getString(PREFS_KEY_ORGANIZER_SLUG, "") ?: ""
    }

    override fun getApiUrl(): String {
        return prefs.getString(PREFS_KEY_API_URL, "") ?: ""
    }

    override fun getApiKey(): String {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            return KeystoreHelper.secureValue(prefs.getString(PREFS_KEY_API_KEY, "") ?: "", false)
        } else {
            return prefs.getString(PREFS_KEY_API_KEY, "") ?: ""
        }
    }

    override fun getLastDownload(): Long {
        return prefs.getLong(PREFS_KEY_LAST_DOWNLOAD, 0)
    }

    override fun setLastDownload(`val`: Long) {
        prefs.edit().putLong(PREFS_KEY_LAST_DOWNLOAD, `val`).apply()
    }

    override fun getLastSync(): Long {
        return prefs.getLong(PREFS_KEY_LAST_SYNC, 0)
    }

    override fun setLastSync(`val`: Long) {
        prefs.edit().putLong(PREFS_KEY_LAST_SYNC, `val`).apply()
    }

    override fun getLastCleanup(): Long {
        return prefs.getLong(PREFS_KEY_LAST_CLEAN, 0)
    }

    override fun setLastCleanup(`val`: Long) {
        prefs.edit().putLong(PREFS_KEY_LAST_CLEAN, `val`).apply()
    }

    override fun getLastFailedSync(): Long {
        return prefs.getLong(PREFS_KEY_LAST_FAILED_SYNC, 0)
    }

    override fun setLastFailedSync(`val`: Long) {
        prefs.edit().putLong(PREFS_KEY_LAST_FAILED_SYNC, `val`).apply()
    }

    override fun getLastFailedSyncMsg(): String {
        return prefs.getString(PREFS_KEY_LAST_FAILED_SYNC_MSG, "") ?: ""
    }

    override fun setLastFailedSyncMsg(`val`: String) {
        prefs.edit().putString(PREFS_KEY_LAST_FAILED_SYNC_MSG, `val`).apply()
    }

    var devicePosId: Long
        get() = prefs.getLong(PREFS_KEY_DEVICE_ID, 0L)
        set(value) = prefs.edit().putLong(PREFS_KEY_DEVICE_ID, value).apply()

    override fun getPosId(): Long {
        return devicePosId
    }

    var devicePosSerial: String
        get() = prefs.getString(PREFS_KEY_DEVICE_SERIAL, "") ?: ""
        set(value) = prefs.edit().putString(PREFS_KEY_DEVICE_SERIAL, value).apply()

    var scanFlash: Boolean
        get() = prefs.getBoolean(PREFS_KEY_SCAN_FLASH, false)
        set(value) = prefs.edit().putBoolean(PREFS_KEY_SCAN_FLASH, value).apply()

    var scanFocus: Boolean
        get() = prefs.getBoolean(PREFS_KEY_SCAN_AUTOFOCUS, true)
        set(value) = prefs.edit().putBoolean(PREFS_KEY_SCAN_AUTOFOCUS, value).apply()

    var multiEventMode: Boolean
        get() = prefs.getBoolean(PREFS_KEY_MULTI_EVENT_MODE, false)
        set(value) = prefs.edit().putBoolean(PREFS_KEY_MULTI_EVENT_MODE, value).apply()

    var timeAfterGateOpen: Int
        get() = try {
            Integer.parseInt(default_prefs.getString(PREFS_KEY_KIOSK_GATE_B2S_TIMEOUT, "200")!!)
        } catch (_: Exception) {
            200
        }
        set(value) = default_prefs.edit().putString(PREFS_KEY_KIOSK_GATE_B2S_TIMEOUT, value.toString()).apply()

    var timeAfterSuccess: Int
        get() = try {
            Integer.parseInt(default_prefs.getString(PREFS_KEY_KIOSK_SUCCESS_B2S_TIMEOUT, "2500")!!)
        } catch (_: Exception) {
            2500
        }
        set(value) = default_prefs.edit().putString(PREFS_KEY_KIOSK_SUCCESS_B2S_TIMEOUT, value.toString()).apply()

    override fun getDeviceKnownName(): String {
        return prefs.getString(PREFS_KEY_DEVICE_KNOWN_NAME, "")!!
    }

    override fun setDeviceKnownName(value: String) {
        prefs.edit().putString(PREFS_KEY_DEVICE_KNOWN_NAME, value).apply()
    }

    override fun getDeviceKnownGateName(): String {
        return prefs.getString(PREFS_KEY_DEVICE_KNOWN_GATE_NAME, "")!!
    }

    override fun setDeviceKnownGateName(value: String?) {
        prefs.edit().putString(PREFS_KEY_DEVICE_KNOWN_GATE_NAME, value ?: "").apply()
    }

    override fun getDeviceKnownGateID(): Long {
        return prefs.getLong(PREFS_KEY_DEVICE_KNOWN_GATE_ID, 0L)
    }

    override fun setDeviceKnownGateID(value: Long?) {
        prefs.edit().putLong(PREFS_KEY_DEVICE_KNOWN_GATE_ID, value ?: 0).apply()
    }

    override fun getDeviceKnownVersion(): Int {
        return prefs.getInt(PREFS_KEY_DEVICE_KNOWN_VERSION, 0)
    }

    override fun setDeviceKnownVersion(value: Int) {
        prefs.edit().putInt(PREFS_KEY_DEVICE_KNOWN_VERSION, value).apply()
    }

    override fun setDeviceKnownInfo(value: JSONObject) {
        prefs.edit().putString(PREFS_KEY_DEVICE_KNOWN_INFO, value.toString()).apply()
    }

    override fun getDeviceKnownInfo(): JSONObject {
        return JSONObject(prefs.getString(PREFS_KEY_DEVICE_KNOWN_INFO, "{}") ?: "{}")
    }

    override fun setKnownPretixVersion(value: Long) {
        prefs.edit().putLong(PREFS_KEY_KNOWN_PRETIX_VERSION, value).apply()
    }

    override fun getKnownPretixVersion(): Long {
        return prefs.getLong(PREFS_KEY_KNOWN_PRETIX_VERSION, 0L);
    }

    override fun setQuestionnaireSupportEnabled(value: Boolean) {
        prefs.edit().putBoolean(PREFS_KEY_QUESTIONNAIRE_SUPPORT_ENABLED, value).apply()
    }

    override fun getQuestionnaireSupportEnabled(): Boolean {
        return prefs.getBoolean(PREFS_KEY_QUESTIONNAIRE_SUPPORT_ENABLED, false);
    }

    override fun getAutoSwitchRequested(): Boolean {
        return default_prefs.getBoolean(PREFS_KEY_AUTO_SWITCH, false);
    }

    fun setAutoSwitchRequested(value: Boolean) {
        return default_prefs.edit().putBoolean(PREFS_KEY_AUTO_SWITCH, value).apply()
    }

    fun getPinLength(): Int {
        return default_prefs.getString("pref_pin", "")!!.length
    }

    fun verifyPin(pin: String): Boolean {
        return default_prefs.getString("pref_pin", "") == pin
    }

    fun requiresPin(key: String): Boolean {
        if (default_prefs.getString("pref_pin", "").isNullOrBlank()) {
            return false
        }
        if (!default_prefs.getBoolean("pref_pin_enable", false)) {
            return false
        }
        if (key == "settings") {
            return true
        }
        return default_prefs.getBoolean("pref_pin_" + key, false)
    }

    var deviceRegistered: Boolean = false
        get() {
            if (prefs.contains(PREFS_KEY_DEVICE_SERIAL) && prefs.contains(PREFS_KEY_API_KEY)) {
                try {
                    return apiKey.isNotBlank()
                } catch (e: RuntimeException) {
                    // This seems to happen if the app config is restored from a backup: api key
                    // is set, but encrypted with the key of a different device. Oops, better
                    // start from scratch.
                    resetDeviceConfig()
                    return false
                }
            } else {
                return false
            }
        }

    var useCamera: Boolean
        get() = default_prefs.getBoolean(PREFS_KEY_USE_CAMERA, true)
        set(value) = default_prefs.edit().putBoolean(PREFS_KEY_USE_CAMERA, value).apply()

    var keepScreenOn: Boolean
        get() = default_prefs.getBoolean(PREFS_KEY_SCREEN_ALWAYS_ON, true)
        set(value) = default_prefs.edit().putBoolean(PREFS_KEY_SCREEN_ALWAYS_ON, value).apply()

    val hideNames: Boolean
        get() = default_prefs.getBoolean(PREFS_KEY_HIDE_NAMES, false)

    val ignoreQuestions: Boolean
        get() = default_prefs.getBoolean(PREFS_KEY_IGNORE_QUESTIONS, false)

    var sounds: Boolean
        get() = default_prefs.getBoolean(PREFS_KEY_SOUNDS, true)
        set(value) = default_prefs.edit().putBoolean(PREFS_KEY_SOUNDS, value).apply()

    var proxyMode: Boolean
        get() = default_prefs.getBoolean(PREFS_KEY_SCAN_PROXY, false)
        set(value) = default_prefs.edit().putBoolean(PREFS_KEY_SCAN_PROXY, value).apply()

    var offlineMode: Boolean
        get() = default_prefs.getBoolean(PREFS_KEY_SCAN_OFFLINE, false)
        set(value) = default_prefs.edit().putBoolean(PREFS_KEY_SCAN_OFFLINE, value).apply()

    var autoOfflineMode: String
        get() = default_prefs.getString(PREFS_KEY_SCAN_OFFLINE_AUTO, "off") ?: "off"
        set(value) = default_prefs.edit().putString(PREFS_KEY_SCAN_OFFLINE_AUTO, value).apply()

    var printBadges: Boolean
        get() = default_prefs.getBoolean(PREFS_KEY_PRINTBADGES, false)
        set(value) = default_prefs.edit().putBoolean(PREFS_KEY_PRINTBADGES, value).apply()

    var autoPrintBadges: String
        get() = default_prefs.getString(PREFS_KEY_AUTOPRINTBADGES, "once") ?: "once"
        set(value) = default_prefs.edit().putString(PREFS_KEY_AUTOPRINTBADGES, value).apply()

    var printBadgesTwice: Boolean
        get() = default_prefs.getBoolean(PREFS_KEY_PRINTBADGESTWICE, false)
        set(value) = default_prefs.edit().putBoolean(PREFS_KEY_PRINTBADGESTWICE, value).apply()

    var scanType: String
        get() = default_prefs.getString(PREFS_KEY_SCAN_TYPE, "entry") ?: "entry"
        set(value) = default_prefs.edit().putString(PREFS_KEY_SCAN_TYPE, value).apply()

    var searchDisabled: Boolean
        get() = default_prefs.getBoolean(PREFS_KEY_SEARCH_DISABLE, false)
        set(value) = default_prefs.edit().putBoolean(PREFS_KEY_SEARCH_DISABLE, value).apply()

    var kioskMode: Boolean
        get() = default_prefs.getBoolean(PREFS_KEY_KIOSK_MODE, false) && default_prefs.getBoolean("pref_pin_enable", false)
        set(value) = default_prefs.edit().putBoolean(PREFS_KEY_KIOSK_MODE, value).apply()

    var legacyKioskMode: Boolean
        get() = default_prefs.getBoolean(PREFS_KEY_LEGACY_KIOSK_MODE, false) && default_prefs.getBoolean("pref_pin_enable", false)
        set(value) = default_prefs.edit().putBoolean(PREFS_KEY_LEGACY_KIOSK_MODE, value).apply()

    var kioskAnimationDevice: String
        get() = default_prefs.getString(PREFS_KEY_KIOSK_ANIMATION_DEVICE, "auto") ?: "auto"
        set(value) = default_prefs.edit().putString(PREFS_KEY_KIOSK_ANIMATION_DEVICE, value).apply()

    var unpaidAsk: Boolean
        get() = default_prefs.getBoolean(PREFS_KEY_UNPAID_ASK, true)
        set(value) = default_prefs.edit().putBoolean(PREFS_KEY_UNPAID_ASK, value).apply()

    var syncOrders: Boolean
        get() = default_prefs.getBoolean(PREFS_KEY_SYNC_ORDERS, true)
        set(value) = default_prefs.edit().putBoolean(PREFS_KEY_SYNC_ORDERS, value).apply()

    var kioskOutOfOrder: Boolean
        get() = default_prefs.getBoolean(PREFS_KEY_KIOSK_OOO, false)
        set(value) = default_prefs.edit().putBoolean(PREFS_KEY_KIOSK_OOO, value).apply()

    override fun getKnownLiveEventSlugs(): Set<String> {
        return default_prefs.getStringSet(PREFS_KEY_KNOWN_LIVE_EVENT_SLUGS, emptySet()) as Set<String>
    }

    override fun setKnownLiveEventSlugs(slugs: Set<String>) {
        default_prefs.edit().putStringSet(PREFS_KEY_KNOWN_LIVE_EVENT_SLUGS, slugs).apply()
    }

    var nfcReaderType: String
        get() = default_prefs.getString(PREFS_KEY_NFC_READER_TYPE, "native") ?: "native"
        set(value) = default_prefs.edit().putString(PREFS_KEY_NFC_READER_TYPE, value).apply()

    val keyStore: HardwareBackedKeyStore by lazy {
        AndroidKeyStore(ctx.applicationContext as PretixScan)
    }

    companion object {
        val PREFS_NAME = "pretixdroid"
        val PREFS_KEY_API_URL = "pretix_api_url"
        val PREFS_KEY_API_KEY = "pretix_api_key"
        val LEGACY_PREFS_KEY_EVENT_SLUG = "pretix_api_event_slug"
        val LEGACY_PREFS_KEY_SUBEVENT_ID = "pretix_api_subevent_id"
        val LEGACY_PREFS_KEY_CHECKINLIST_ID = "checkin_list_id"
        val LEGACY_PREFS_KEY_EVENT_NAME = "event_name"
        val PREFS_KEY_EVENT_SELECTION = "event_selection"
        val PREFS_KEY_SYNC_CYCLE_ID = "pretix_sync_cycle_id"
        val PREFS_KEY_ORGANIZER_SLUG = "pretix_api_organizer_slug"
        val PREFS_KEY_API_VERSION = "pretix_api_version"
        val PREFS_KEY_LAST_SYNC = "last_sync"
        val PREFS_KEY_LAST_CLEAN = "last_clean"
        val PREFS_KEY_LAST_FAILED_SYNC = "last_failed_sync"
        val PREFS_KEY_LAST_FAILED_SYNC_MSG = "last_failed_sync_msg"
        val PREFS_KEY_LAST_DOWNLOAD = "last_download"
        val PREFS_KEY_LAST_STATUS_DATA = "last_status_data"
        val PREFS_KEY_DEVICE_ID = "device_pos_id"
        val PREFS_KEY_DEVICE_SERIAL = "device_pos_serial"
        val PREFS_KEY_DEVICE_KNOWN_NAME = "device_pos_known_name"
        val PREFS_KEY_DEVICE_KNOWN_GATE_NAME = "device_pos_known_gate_name"
        val PREFS_KEY_DEVICE_KNOWN_GATE_ID = "device_pos_known_gate_id"
        val PREFS_KEY_DEVICE_KNOWN_VERSION = "device_pos_known_version"
        val PREFS_KEY_DEVICE_KNOWN_INFO = "device_pos_known_info"
        val PREFS_KEY_KNOWN_PRETIX_VERSION = "known_pretix_version"
        val PREFS_KEY_QUESTIONNAIRE_SUPPORT_ENABLED = "questionnaire_support_enabled"
        val PREFS_KEY_SCAN_AUTOFOCUS = "scan_autofocus"
        val PREFS_KEY_SCAN_FLASH = "scan_flash"
        val PREFS_KEY_SYNC_ORDERS = "pref_sync_orders"
        val PREFS_KEY_AUTO_SWITCH = "pref_auto_switch"
        val PREFS_KEY_USE_CAMERA = "pref_use_camera"
        val PREFS_KEY_SCAN_OFFLINE = "pref_scan_offline"
        val PREFS_KEY_SCAN_OFFLINE_AUTO = "pref_auto_offline"
        val PREFS_KEY_SCAN_PROXY = "pref_scan_proxy"
        val PREFS_KEY_PRINTBADGES = "pref_print_badges"
        val PREFS_KEY_PRINTBADGESTWICE = "pref_print_badges_twice"
        val PREFS_KEY_AUTOPRINTBADGES = "pref_auto_print_badges_option"
        val PREFS_KEY_LEGACY_AUTOPRINTBADGES = "pref_auto_print_badges"
        val PREFS_KEY_UNPAID_ASK = "pref_unpaid_ask"
        val PREFS_KEY_IGNORE_QUESTIONS = "pref_ignore_questions"
        val PREFS_KEY_SCAN_TYPE = "pref_scan_type"
        val PREFS_KEY_SOUNDS = "pref_sounds"
        val PREFS_KEY_HIDE_NAMES = "pref_hide_names"
        val PREFS_KEY_SEARCH_DISABLE = "pref_search_disable"
        val PREFS_KEY_KIOSK_MODE = "pref_kiosk_mode"
        val PREFS_KEY_LEGACY_KIOSK_MODE = "pref_legacy_kiosk_mode"
        val PREFS_KEY_KIOSK_ANIMATION_DEVICE = "pref_kiosk_animation_device"
        val PREFS_KEY_MULTI_EVENT_MODE = "multi_event_mode"
        val PREFS_KEY_KIOSK_OOO = "pref_kiosk_out_of_order"
        val PREFS_KEY_KIOSK_GATE_B2S_TIMEOUT = "gate_back_to_start_timeout"
        val PREFS_KEY_KIOSK_SUCCESS_B2S_TIMEOUT = "success_back_to_start_timeout"
        val PREFS_KEY_NFC_READER_TYPE = "pref_nfc_type"
        private const val PREFS_KEY_KNOWN_LIVE_EVENT_SLUGS = "cache_known_live_event_slugs"
        private const val PREFS_KEY_SCREEN_ALWAYS_ON = "pref_screen_always_on"
    }
}

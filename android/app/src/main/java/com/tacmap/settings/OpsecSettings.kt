package com.tacmap.settings

import com.tacmap.localization.Messages
import com.tacmap.localization.LocalizedMessage

import com.tacmap.localization.DisplayFormat
import com.tacmap.localization.L10n

import android.annotation.SuppressLint
import android.content.Context
import android.content.SharedPreferences
import com.tacmap.sync.RelayEndpointPolicy
import com.tacmap.util.DurablePreferenceCommit
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Coordinate format used for the map header's primary readout. The persisted
 *  enum name is intentionally stable; unknown or absent values use MGRS so
 *  existing installs keep the app's historical default. */
enum class CoordinateDisplayType {
    MGRS,
    WGS84,
    UTM;

    /** long name for the settings picker. resolved per read, a cached string would miss a language change */
    val displayName: String
        get() = when (this) {
            MGRS -> Messages.coordFormatMgrs()
            WGS84 -> Messages.coordFormatLatlon()
            UTM -> Messages.coordFormatUtm()
        }

    /** the short tag on the header chip and in the copy toast ("MGRS copied") */
    val shortLabel: String
        get() = when (this) {
            MGRS -> Messages.coordChipMgrs()
            WGS84 -> Messages.coordChipLatlon()
            UTM -> Messages.coordChipUtm()
        }

    /** what a tap on the header chip switches to: MGRS, lat/lon, UTM, round again */
    val next: CoordinateDisplayType
        get() = entries[(ordinal + 1) % entries.size]

    companion object {
        fun fromPersisted(value: String?): CoordinateDisplayType =
            entries.firstOrNull { it.name == value } ?: MGRS
    }
}

/** Map-up behavior. Persisted names are stable; absent/unknown values preserve
 * the existing north-facing, gesture-rotatable mode. */
enum class MapOrientationMode(private val displayNameKey: String) {
    NORTH_UP("North Up"),
    HEADING_UP("Heading Up");

    val displayName: String get() = L10n.text(displayNameKey)

    companion object {
        fun fromPersisted(value: String?): MapOrientationMode =
            entries.firstOrNull { it.name == value } ?: NORTH_UP
    }
}

/** Units for every bearing readout: compass chip, measure tool bearing and the
 * G-M angle in the header. Persisted names are stable, keep them that way. */
enum class BearingUnit {
    MILS,
    DEGREES;

    /** resolved per read so a language switch shows up straight away */
    val displayName: String
        get() = when (this) {
            MILS -> Messages.compassUnitsMils()
            DEGREES -> Messages.compassUnitsDegrees()
        }

    val toggled: BearingUnit
        get() = if (this == MILS) DEGREES else MILS

    companion object {
        /** [legacyGridMagneticMils] is the old G-M tap toggle. if someone already
         *  flipped that to degrees they've told us what they want, so carry it
         *  over rather than snapping them back to mils */
        fun fromPersisted(value: String?, legacyGridMagneticMils: Boolean? = null): BearingUnit =
            entries.firstOrNull { it.name == value }
                ?: if (legacyGridMagneticMils == false) DEGREES else MILS
    }
}

/** Units for the header's ELEV readout, a tap on it flips them. Everything
 *  stored, exported or typed in stays metres. */
enum class ElevationUnit {
    METRES,
    FEET;

    val toggled: ElevationUnit
        get() = if (this == METRES) FEET else METRES

    val symbol: String
        get() = if (this == METRES) "m" else "ft"

    fun label(metres: Double): String =
        DisplayFormat.number(if (this == FEET) metres / 0.3048 else metres, 0) + " " + symbol

    companion object {
        fun fromPersisted(value: String?): ElevationUnit = entries.firstOrNull { it.name == value } ?: METRES
    }
}

/** User-selected cadence for screen-off Unit Sync location updates. Persisting
 * minute values keeps the preference stable if enum names change. */
enum class BackgroundUnitSyncInterval(val minutes: Int, private val displayNameKey: String) {
    ONE_MINUTE(1, "Every minute"),
    FIVE_MINUTES(5, "Every 5 minutes"),
    FIFTEEN_MINUTES(15, "Every 15 minutes"),
    THIRTY_MINUTES(30, "Every 30 minutes"),
    SIXTY_MINUTES(60, "Every 60 minutes");

    val displayName: String get() = L10n.text(displayNameKey)

    companion object {
        val DEFAULT = FIFTEEN_MINUTES

        fun fromPersisted(minutes: Int): BackgroundUnitSyncInterval =
            entries.firstOrNull { it.minutes == minutes } ?: DEFAULT
    }
}

/**
 * App-scoped general / OPSEC / privacy settings. Backed by app-private prefs,
 * exposed as StateFlows so UI, Activity window, and networking layer
 * all see the same source of truth.
 *
 * Fresh installs favour a dark-by-default network posture:
 *  - [blockScreenCapture] ON - map (with live position) stays out of
 *    recents thumbnail and screenshots/recordings by default.
 *  - [onlineLookups] OFF - place / elevation / weather / terrain providers
 *    receive nothing until the user opts in.
 *  - [onlineBasemaps] OFF - no online raster tile is requested until the user
 *    opts in or loads an imported offline map.
 *  - [backgroundUnitSyncLocation] OFF - screen-off location sharing requires
 *    explicit user consent.
 *  - [keepScreenOn] OFF - the device dims and auto-locks normally until the
 *    user opts in.
 *  Both network features remain independently switchable. Stored choices are
 *  read before these fallbacks, so an update never overwrites an existing
 *  user's explicit settings.
 *
 * The "require auth to decrypt" toggle deliberately isn't here. It has to stay
 * in lockstep with which Keystore KEK the data key is wrapped under, so it
 * lives in com.tacmap.util.DataKey and prefs would only be a second, drifting
 * copy of the truth.
 */
class OpsecSettings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("opsec", Context.MODE_PRIVATE)
    private val persistedNetworkPreferences = resolveNetworkPreferences(prefs.all)
    private val persistedRelayPreference = RelayEndpointPolicy.resolvePersisted(
        rawValue = prefs.getString(KEY_RELAY, null),
        defaultEndpoint = DEFAULT_RELAY,
    )

    private val _blockScreenCapture = MutableStateFlow(prefs.getBoolean(KEY_SCREEN, true))
    val blockScreenCapture: StateFlow<Boolean> = _blockScreenCapture.asStateFlow()

    private val _onlineLookups = MutableStateFlow(persistedNetworkPreferences.onlineLookups)
    val onlineLookups: StateFlow<Boolean> = _onlineLookups.asStateFlow()

    private val _onlineBasemaps = MutableStateFlow(persistedNetworkPreferences.onlineBasemaps)
    val onlineBasemaps: StateFlow<Boolean> = _onlineBasemaps.asStateFlow()

    private val _backgroundUnitSyncLocation = MutableStateFlow(
        persistedNetworkPreferences.backgroundUnitSyncLocation
    )
    val backgroundUnitSyncLocation: StateFlow<Boolean> =
        _backgroundUnitSyncLocation.asStateFlow()

    private val _backgroundUnitSyncInterval = MutableStateFlow(
        BackgroundUnitSyncInterval.fromPersisted(
            prefs.getInt(
                KEY_BACKGROUND_UNIT_SYNC_INTERVAL_MINUTES,
                BackgroundUnitSyncInterval.DEFAULT.minutes,
            )
        )
    )
    val backgroundUnitSyncInterval: StateFlow<BackgroundUnitSyncInterval> =
        _backgroundUnitSyncInterval.asStateFlow()

    private val _primaryCoordinateType = MutableStateFlow(
        CoordinateDisplayType.fromPersisted(prefs.getString(KEY_COORDINATE_TYPE, null))
    )
    val primaryCoordinateType: StateFlow<CoordinateDisplayType> =
        _primaryCoordinateType.asStateFlow()

    private val _mapOrientationMode = MutableStateFlow(
        MapOrientationMode.fromPersisted(prefs.getString(KEY_MAP_ORIENTATION, null))
    )
    val mapOrientationMode: StateFlow<MapOrientationMode> = _mapOrientationMode.asStateFlow()

    private val _bearingUnit = MutableStateFlow(
        BearingUnit.fromPersisted(
            prefs.getString(KEY_BEARING_UNIT, null),
            legacyGridMagneticMils = context.applicationContext
                .getSharedPreferences(LEGACY_LAYER_PREFS, Context.MODE_PRIVATE)
                .all[LEGACY_KEY_GRID_MAGNETIC_MILS] as? Boolean,
        )
    )
    val bearingUnit: StateFlow<BearingUnit> = _bearingUnit.asStateFlow()

    private val _elevationUnit = MutableStateFlow(
        ElevationUnit.fromPersisted(prefs.getString(KEY_ELEVATION_UNIT, null))
    )
    val elevationUnit: StateFlow<ElevationUnit> = _elevationUnit.asStateFlow()

    private val _keepScreenOn = MutableStateFlow(
        resolveKeepScreenOn(prefs.all)
    )
    val keepScreenOn: StateFlow<Boolean> = _keepScreenOn.asStateFlow()

    private val _nightMode = MutableStateFlow(prefs.all[KEY_NIGHT_MODE] as? Boolean ?: false)
    /** Red night mode: the whole display, dialogs included, turns red and dims. */
    val nightMode: StateFlow<Boolean> = _nightMode.asStateFlow()

    private val _nightModeBrightness = MutableStateFlow(
        resolveNightModeBrightness(prefs.all[KEY_NIGHT_MODE_BRIGHTNESS])
    )
    val nightModeBrightness: StateFlow<Float> = _nightModeBrightness.asStateFlow()

    private val _relayUrl = MutableStateFlow(persistedRelayPreference.endpoint)
    val relayUrl: StateFlow<String> = _relayUrl.asStateFlow()

    private val _persistenceIssue = MutableStateFlow<LocalizedMessage?>(null)
    /** Non-null means the requested value was rejected and the last durable
     * value remains active. The UI must never imply the safer value stuck. */
    val persistenceIssue: StateFlow<LocalizedMessage?> = _persistenceIssue.asStateFlow()

    private val _relayValidationIssue = MutableStateFlow<LocalizedMessage?>(null)
    val relayValidationIssue: StateFlow<LocalizedMessage?> = _relayValidationIssue.asStateFlow()

    init {
        shared = this
        if (persistedRelayPreference.needsRepair) {
            val repaired = DurablePreferenceCommit.preferences(
                preferences = prefs,
                keys = setOf(KEY_RELAY),
                mutate = { putString(KEY_RELAY, persistedRelayPreference.endpoint) },
                publish = {},
            )
            if (!repaired) {
                _persistenceIssue.value =
                    Messages.relayRecoveryFailedMessage()
            }
        }
    }

    fun setBlockScreenCapture(value: Boolean): Boolean = persistBoolean(
        KEY_SCREEN,
        value,
        _blockScreenCapture,
    )

    fun setOnlineLookups(value: Boolean): Boolean = persistBoolean(
        KEY_ONLINE,
        value,
        _onlineLookups,
    )

    fun setOnlineBasemaps(value: Boolean): Boolean = persistBoolean(
        KEY_BASEMAPS,
        value,
        _onlineBasemaps,
    )

    fun setBackgroundUnitSyncLocation(value: Boolean): Boolean = persistBoolean(
        KEY_BACKGROUND_UNIT_SYNC_LOCATION,
        value,
        _backgroundUnitSyncLocation,
    )

    fun setBackgroundUnitSyncInterval(value: BackgroundUnitSyncInterval): Boolean =
        persist(
            key = KEY_BACKGROUND_UNIT_SYNC_INTERVAL_MINUTES,
            mutate = { putInt(KEY_BACKGROUND_UNIT_SYNC_INTERVAL_MINUTES, value.minutes) },
            publish = { _backgroundUnitSyncInterval.value = value },
        )

    fun setPrimaryCoordinateType(value: CoordinateDisplayType): Boolean =
        persist(
            key = KEY_COORDINATE_TYPE,
            mutate = { putString(KEY_COORDINATE_TYPE, value.name) },
            publish = { _primaryCoordinateType.value = value },
        )

    fun setMapOrientationMode(value: MapOrientationMode): Boolean =
        persist(
            key = KEY_MAP_ORIENTATION,
            mutate = { putString(KEY_MAP_ORIENTATION, value.name) },
            publish = { _mapOrientationMode.value = value },
        )

    fun setBearingUnit(value: BearingUnit): Boolean =
        persist(
            key = KEY_BEARING_UNIT,
            mutate = { putString(KEY_BEARING_UNIT, value.name) },
            publish = { _bearingUnit.value = value },
        )

    fun setElevationUnit(value: ElevationUnit): Boolean =
        persist(
            key = KEY_ELEVATION_UNIT,
            mutate = { putString(KEY_ELEVATION_UNIT, value.name) },
            publish = { _elevationUnit.value = value },
        )

    fun setKeepScreenOn(value: Boolean): Boolean = persistBoolean(
        KEY_KEEP_SCREEN_ON,
        value,
        _keepScreenOn,
    )

    fun setNightMode(value: Boolean): Boolean = persistBoolean(
        KEY_NIGHT_MODE,
        value,
        _nightMode,
    )

    fun setNightModeBrightness(value: Float): Boolean {
        val clamped = resolveNightModeBrightness(value)
        return persist(
            key = KEY_NIGHT_MODE_BRIGHTNESS,
            mutate = { putFloat(KEY_NIGHT_MODE_BRIGHTNESS, clamped) },
            publish = { _nightModeBrightness.value = clamped },
        )
    }

    fun setRelayUrl(value: String): Boolean {
        val clean = when (val result = RelayEndpointPolicy.normalize(value)) {
            is RelayEndpointPolicy.Result.Valid -> result.endpoint
            is RelayEndpointPolicy.Result.Invalid -> {
                _relayValidationIssue.value = result.pendingMessage
                return false
            }
        }
        val committed = persist(
            key = KEY_RELAY,
            mutate = { putString(KEY_RELAY, clean) },
            publish = { _relayUrl.value = clean },
        )
        if (committed) _relayValidationIssue.value = null
        return committed
    }

    fun resetRelayUrl(): Boolean = setRelayUrl(DEFAULT_RELAY)

    fun clearRelayValidationIssue() {
        _relayValidationIssue.value = null
    }

    private fun persistBoolean(
        key: String,
        value: Boolean,
        state: MutableStateFlow<Boolean>,
    ): Boolean = persist(
        key = key,
        mutate = { putBoolean(key, value) },
        publish = { state.value = value },
    )

    @SuppressLint("ApplySharedPref")
    private fun persist(
        key: String,
        mutate: SharedPreferences.Editor.() -> SharedPreferences.Editor,
        publish: () -> Unit,
    ): Boolean {
        val committed = DurablePreferenceCommit.preferences(
            preferences = prefs,
            keys = setOf(key),
            mutate = mutate,
            publish = publish,
        )
        _persistenceIssue.value = if (committed) {
            null
        } else {
            Messages.privacySettingSaveFailedMessage()
        }
        return committed
    }

    companion object {
        /** App-scoped instance, set on construction. Lets the networking layer
         *  (Weather / Elevation / Terrain services, no DI context) check the
         *  [onlineLookups] OPSEC gate before making outbound requests.
         *  Mirrors iOS `OpsecSettings.shared`. */
        @Volatile var shared: OpsecSettings? = null

        /** Default relay. Self-hosters can point this elsewhere in settings. */
        const val DEFAULT_RELAY = "wss://tacmap-sync.christianbrooker.workers.dev"
        internal const val DEFAULT_ONLINE_LOOKUPS = false
        internal const val DEFAULT_ONLINE_BASEMAPS = false
        internal const val DEFAULT_BACKGROUND_UNIT_SYNC_LOCATION = false
        internal const val DEFAULT_KEEP_SCREEN_ON = false
        private const val KEY_SCREEN = "block_screen_capture"
        private const val KEY_ONLINE = "online_lookups"
        private const val KEY_BASEMAPS = "online_basemaps"
        private const val KEY_BACKGROUND_UNIT_SYNC_LOCATION = "background_unit_sync_location"
        private const val KEY_BACKGROUND_UNIT_SYNC_INTERVAL_MINUTES =
            "background_unit_sync_interval_minutes"
        private const val KEY_COORDINATE_TYPE = "primary_coordinate_type"
        private const val KEY_MAP_ORIENTATION = "map_orientation_mode"
        private const val KEY_BEARING_UNIT = "bearing_unit"
        private const val KEY_ELEVATION_UNIT = "elevation_unit"
        /** where the G-M readout used to keep its own mils/degrees flag (LayerPrefs.LAYER_PREFS) */
        private const val LEGACY_LAYER_PREFS = "layer_prefs"
        private const val LEGACY_KEY_GRID_MAGNETIC_MILS = "gridMagneticMils"
        private const val KEY_RELAY = "relay_url"
        private const val KEY_KEEP_SCREEN_ON = "keep_screen_on"
        /** Also written by the night-mode instrumented test before launch. */
        const val KEY_NIGHT_MODE = "night_mode"
        private const val KEY_NIGHT_MODE_BRIGHTNESS = "night_mode_brightness"
        const val DEFAULT_NIGHT_MODE_BRIGHTNESS = 0.7f
        val NIGHT_MODE_BRIGHTNESS_RANGE = 0.25f..1f

        /** Stored brightness clamped to the supported range; anything else uses the default. */
        internal fun resolveNightModeBrightness(value: Any?): Float {
            val stored = (value as? Number)?.toFloat() ?: return DEFAULT_NIGHT_MODE_BRIGHTNESS
            if (!stored.isFinite()) return DEFAULT_NIGHT_MODE_BRIGHTNESS
            return stored.coerceIn(NIGHT_MODE_BRIGHTNESS_RANGE)
        }

        /** Stored choice wins; missing or malformed values leave the
         * system's normal dimming and auto-lock in control. */
        internal fun resolveKeepScreenOn(values: Map<String, *>): Boolean =
            values[KEY_KEEP_SCREEN_ON] as? Boolean ?: DEFAULT_KEEP_SCREEN_ON

        internal data class NetworkPreferences(
            val onlineLookups: Boolean,
            val onlineBasemaps: Boolean,
            val backgroundUnitSyncLocation: Boolean,
        )

        /** Pure resolver used by production construction and JVM regression
         * tests. Stored booleans always win; missing or malformed values use
         * the dark-by-default fresh-install posture. */
        internal fun resolveNetworkPreferences(values: Map<String, *>): NetworkPreferences =
            NetworkPreferences(
                onlineLookups = values[KEY_ONLINE] as? Boolean ?: DEFAULT_ONLINE_LOOKUPS,
                onlineBasemaps = values[KEY_BASEMAPS] as? Boolean ?: DEFAULT_ONLINE_BASEMAPS,
                backgroundUnitSyncLocation =
                    values[KEY_BACKGROUND_UNIT_SYNC_LOCATION] as? Boolean
                        ?: DEFAULT_BACKGROUND_UNIT_SYNC_LOCATION,
            )
    }
}

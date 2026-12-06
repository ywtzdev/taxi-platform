package com.chris.mingalarpar.viewmodels.meter

import android.content.Context
import android.location.Location
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.chris.mingalarpar.models.*
import com.chris.mingalarpar.feature.trips.domain.TripSettlementUseCase
import com.chris.mingalarpar.repository.OrderRepository
import com.chris.mingalarpar.repository.SettingsRepository
import com.chris.mingalarpar.repository.TripRepository
import com.chris.mingalarpar.utils.*
import com.google.android.gms.maps.model.LatLng
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.retryWhen
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import com.taxi.core.models.AppSettings
import com.taxi.core.models.DriverProfile
import com.taxi.core.models.RideOrder
import com.taxi.core.models.SharedTrackingData
import com.taxi.core.models.TripRecord
import com.taxi.core.models.UserAccount
import com.taxi.core.utils.FareEngine

class MeterViewModel(
    private val settingsRepository: SettingsRepository = SettingsRepository(),
    private val orderRepository: OrderRepository = OrderRepository(),
    private val tripRepository: TripRepository = TripRepository()
) : ViewModel() {

    private val _globalSettings = MutableStateFlow(AppSettings())
    val globalSettings = _globalSettings.asStateFlow()

    private val _lockedSettings = MutableStateFlow<AppSettings?>(null)
    val lockedSettings = _lockedSettings.asStateFlow()

    // This is the canonical fare contract for the whole trip. It is captured once
    // at START and restored verbatim after process death; current clock/settings
    // must never select a different price slot for an already-running trip.
    private val _lockedPricing = MutableStateFlow<FareEngine.PricingSnapshot?>(null)

    private val _serviceFee = MutableStateFlow(0)
    val serviceFee = _serviceFee.asStateFlow()

    private val _isTracking = MutableStateFlow(false)
    val isTracking = _isTracking.asStateFlow()

    private val _isFinalizing = MutableStateFlow(false)
    val isFinalizing = _isFinalizing.asStateFlow()

    private val _trackingType = MutableStateFlow("MANUAL")
    val trackingType = _trackingType.asStateFlow()

    private val _activeTrackedOrderId = MutableStateFlow<String?>(null)
    val activeTrackedOrderId = _activeTrackedOrderId.asStateFlow()

    private val _isDongOrder = MutableStateFlow(false)
    val isDongOrder = _isDongOrder.asStateFlow()

    private val _dongPrice = MutableStateFlow(0)
    val dongPrice = _dongPrice.asStateFlow()

    private val _trackingDistance = MutableStateFlow(0.0)
    val trackingDistance = _trackingDistance.asStateFlow()

    private val _trackingFare = MutableStateFlow(0)
    val trackingFare = _trackingFare.asStateFlow()

    private val _extraChargesMap = MutableStateFlow<Map<String, Int>>(emptyMap())
    val extraChargesMap = _extraChargesMap.asStateFlow()

    private val _totalExtraChargesFare = MutableStateFlow(0)
    val totalExtraChargesFare = _totalExtraChargesFare.asStateFlow()

    private val _accumulatedWaitSeconds = MutableStateFlow(0)
    val accumulatedWaitSeconds = _accumulatedWaitSeconds.asStateFlow()

    private val _isWaitingTimerRunning = MutableStateFlow(false)
    val isWaitingTimerRunning = _isWaitingTimerRunning.asStateFlow()

    private val _showWaitingWarning = MutableStateFlow(false)
    val showWaitingWarning = _showWaitingWarning.asStateFlow()

    private var waitReferenceLocation: Location? = null
    private val _accumulatedWaitingFare = MutableStateFlow(0)

    private val _startLatLng = MutableStateFlow<LatLng?>(null)
    val startLatLng = _startLatLng.asStateFlow()

    private val _tripStartTime = MutableStateFlow(0L)
    val tripStartTime = _tripStartTime.asStateFlow()

    private val _currentRoutePath = MutableStateFlow<List<LatLng>>(emptyList())
    val currentRoutePath = _currentRoutePath.asStateFlow()

    // Exact visual segments. A GPS gap starts a
    // new segment so the map never invents a straight road across missing data.
    private val _currentRouteSegments = MutableStateFlow<List<List<LatLng>>>(emptyList())
    val currentRouteSegments = _currentRouteSegments.asStateFlow()

    private val _tripReceiptData = MutableStateFlow<TripRecord?>(null)
    val tripReceiptData = _tripReceiptData.asStateFlow()

    private val _extraStops = MutableStateFlow(0)
    val extraStops = _extraStops.asStateFlow()

    private val _minusStops = MutableStateFlow(0)
    val minusStops = _minusStops.asStateFlow()

    private var waitingJob: Job? = null
    private var lastLocation: Location? = null

    private val MIN_DISTANCE_THRESHOLD_METERS = 5.0
    private var lastValidLocationTime = 0L

    private val _extraChargesRemovedMap = MutableStateFlow<Map<String, Int>>(emptyMap())
    val extraChargesRemovedMap = _extraChargesRemovedMap.asStateFlow()

    private var isStartedAsNightTrip = false
    private var distanceOver100mLogged = false

    private val tripFinisher = TripFinisher(TripSettlementUseCase(tripRepository))

    private var appContext: Context? = null
    private var customerFixedFare = false
    private val _isCustomerFixedFare = MutableStateFlow(false)
    val isCustomerFixedFare = _isCustomerFixedFare.asStateFlow()
    private var demandNotifyJob: Job? = null

    init {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            settingsRepository.getSettingsFlow().retryWhen { error, _ ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                Log.w("MeterViewModel", "Settings unavailable; preserving locked trip pricing", error)
                delay(5_000L); true
            }.collect { settings ->
                _globalSettings.value = settings
            }
        }

        // The foreground service feeds the shared meter synchronously on Main.

    }

    fun initPersistentTracking(context: Context, startServiceOnRestore: Boolean = true) {
        if (appContext == null) {
            appContext = context.applicationContext
            if (SessionEventGate.isActive()) restorePersistedState(startServiceOnRestore)
        }
    }

    private fun persistState(commitNow: Boolean = false) {
        val context = appContext ?: return
        context.getSharedPreferences("MingCustomerFareMode", Context.MODE_PRIVATE).edit()
            .putLong("tripStart", _tripStartTime.value).putBoolean("fixed", customerFixedFare).apply()
        val saved = MeterTripStateStore.save(
            context = context,
            state = PersistedMeterTrip(
                isTracking = _isTracking.value,
                trackingType = _trackingType.value,
                activeOrderId = _activeTrackedOrderId.value,
                isDongOrder = _isDongOrder.value,
                dongPrice = _dongPrice.value,
                trackingDistance = _trackingDistance.value,
                trackingFare = _trackingFare.value,
                serviceFee = _serviceFee.value,
                tripStartTime = _tripStartTime.value,
                waitSeconds = _accumulatedWaitSeconds.value,
                waitRunning = _isWaitingTimerRunning.value,
                extraCharges = _extraChargesMap.value,
                removedExtraCharges = _extraChargesRemovedMap.value,
                lockedSettings = _lockedSettings.value,
                startedAsNightTrip = isStartedAsNightTrip,
                startLatLng = _startLatLng.value,
                lockedPricing = _lockedPricing.value
            ),
            commitNow = commitNow
        )
        if (commitNow && !saved) {
            Log.e("MeterViewModel", "Critical trip pricing state commit failed")
        }
    }

    private fun restorePersistedState(startServiceOnRestore: Boolean = true) {
        val context = appContext ?: return
        val restored = MeterTripStateStore.restore(context)
        if (restored == null) {
            TripRouteStore.clear(context)
            return
        }

        _isTracking.value = restored.isTracking
        _trackingType.value = restored.trackingType
        _activeTrackedOrderId.value = restored.activeOrderId
        _isDongOrder.value = restored.isDongOrder
        _dongPrice.value = restored.dongPrice
        _trackingDistance.value = restored.trackingDistance
        _trackingFare.value = restored.trackingFare
        _serviceFee.value = restored.serviceFee
        _tripStartTime.value = restored.tripStartTime
        val modePrefs = context.getSharedPreferences("MingCustomerFareMode", Context.MODE_PRIVATE)
        customerFixedFare = modePrefs.getLong("tripStart", -1) == restored.tripStartTime && modePrefs.getBoolean("fixed", false)
        _isCustomerFixedFare.value = customerFixedFare
        _accumulatedWaitSeconds.value = restored.waitSeconds
        _isWaitingTimerRunning.value = restored.waitRunning
        _extraChargesMap.value = restored.extraCharges
        _extraChargesRemovedMap.value = restored.removedExtraCharges
        _lockedSettings.value = restored.lockedSettings ?: _globalSettings.value
        isStartedAsNightTrip = restored.startedAsNightTrip
        _startLatLng.value = restored.startLatLng

        val restoredStartTime = restored.tripStartTime
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            val (restoredSegments, restoredLastSample) = TripRouteStore.loadSegmentsAsync(context)
            if (!_isTracking.value || _tripStartTime.value != restoredStartTime) return@launch
            val restoredRoute = restoredSegments.flatten()
            if (restoredRoute.isNotEmpty()) {
                val existingSegments = _currentRouteSegments.value
                val mergedSegments = if (existingSegments.isEmpty()) {
                    restoredSegments
                } else {
                    restoredSegments + existingSegments
                }
                _currentRouteSegments.value = mergedSegments
                _currentRoutePath.value = mergedSegments.flatten().takeLast(MAX_ROUTE_POINTS)
                if (_startLatLng.value == null) _startLatLng.value = restoredRoute.first()
            }
            if (restoredLastSample != null) {
                val upgradedDistance = max(_trackingDistance.value, restoredLastSample.cumulativeDistanceKm)
                if (lastLocation == null) {
                    lastLocation = Location("route_restore_v3").apply {
                        latitude = restoredLastSample.point.latitude
                        longitude = restoredLastSample.point.longitude
                        accuracy = restoredLastSample.accuracyMeters
                        time = restoredLastSample.fixTimeMs
                        elapsedRealtimeNanos = restoredLastSample.elapsedRealtimeNanos
                    }
                    lastValidLocationTime = restoredLastSample.fixTimeMs.takeIf { it > 0L } ?: System.currentTimeMillis()
                }
                if (upgradedDistance > _trackingDistance.value) {
                    _trackingDistance.value = upgradedDistance
                    SharedTrackingData.distance = upgradedDistance
                    recalculateFare()
                }
            } else if (restoredRoute.isNotEmpty() && lastLocation == null) {
                // One-time compatibility for an active trip created before V3 was installed.
                restoredRoute.last().let { point ->
                    lastLocation = Location("route_restore_legacy").apply {
                        latitude = point.latitude
                        longitude = point.longitude
                        accuracy = 20f
                        time = System.currentTimeMillis()
                        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                    }
                    lastValidLocationTime = System.currentTimeMillis()
                }
            }
        }

        val restoredPricing = restored.lockedPricing
            ?: FareEngine.lockPricing(
                _lockedSettings.value ?: _globalSettings.value,
                _tripStartTime.value
            )
        _lockedPricing.value = restoredPricing
        val restoredBreakdown = FareEngine.calculate(
            distanceKm = _trackingDistance.value,
            waitingSeconds = _accumulatedWaitSeconds.value,
            extraCounts = _extraChargesMap.value,
            pricing = restoredPricing
        )
        _accumulatedWaitingFare.value = restoredBreakdown.waitingFare
        _totalExtraChargesFare.value = restoredBreakdown.extraFare
        _trackingFare.value = if (_isDongOrder.value) {
            safeFareTotal(_dongPrice.value, restoredBreakdown.extraFare)
        } else {
            restoredBreakdown.meterSubtotal
        }

        SharedTrackingData.isTracking = true
        SharedTrackingData.distance = _trackingDistance.value
        SharedTrackingData.fare = _trackingFare.value

        // Upgrade legacy snapshots through the V31 state store without changing wire data.
        persistState(commitNow = true)
        if (startServiceOnRestore) startAppRunningServiceSafely(context)
        startWaitingTimer()
    }

    private fun clearPersistedState() {
        appContext?.let { context ->
            MeterTripStateStore.clear(context)
            TripRouteStore.clear(context)
        }
    }

    fun addExtraCharge(type: String) {
        val current = _extraChargesMap.value.toMutableMap()
        val existing = current[type] ?: 0
        if (existing >= 100) return
        current[type] = existing + 1
        _extraChargesMap.value = current
        recalculateFare()
        notifyCustomerDemand()
    }

    fun minusExtraCharge(type: String) {
        val current = _extraChargesMap.value.toMutableMap()
        val removed = _extraChargesRemovedMap.value.toMutableMap()
        if ((current[type] ?: 0) > 0) {
            current[type] = (current[type] ?: 0) - 1
            removed[type] = (removed[type] ?: 0) + 1
            _extraChargesMap.value = current
            _extraChargesRemovedMap.value = removed
            recalculateFare()
            notifyCustomerDemand()
        }
    }

    private fun notifyCustomerDemand() {
        if (!customerFixedFare) return
        val orderId = _activeTrackedOrderId.value ?: return
        demandNotifyJob?.cancel()
        demandNotifyJob = viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            delay(700L)
            repeat(3) { attempt ->
                try {
                    com.chris.mingalarpar.core.backend.V39BusinessApi.call("CUSTOMER_DEMAND_UPDATE",
                        org.json.JSONObject().put("orderId", orderId).put("demandFare", _totalExtraChargesFare.value)
                            .put("summary", _extraChargesMap.value.filterValues { it > 0 }.entries.joinToString(", ") { "${it.key} x${it.value}" }))
                    return@launch
                } catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
                catch (error: Exception) { Log.w("MeterViewModel", "Demand sync pending; Finish will verify it", error) }
                delay((attempt + 1) * 2_000L)
            }
        }
    }

    private var appTripStartInFlight: Boolean = false

    fun startTracking(
        phone: String,
        type: String,
        orderId: String?,
        isDong: Boolean,
        price: Int,
        isDongFromOrder: Boolean = false,
        serviceFeeAmt: Int = 0
    ) {
        LocationTracker.clearPendingMeterLocations()
        LocationTracker.resumeTripCapture()

        if (_isTracking.value || _isFinalizing.value || appTripStartInFlight) return

        if (!type.trim().equals("APP", ignoreCase = true)) {
            startTrackingCommitted(
                phone, type, orderId, isDong, price, isDongFromOrder, serviceFeeAmt
            )
            return
        }

        val exactOrderId = orderId?.trim().orEmpty()
        if (exactOrderId.isBlank()) {
            appContext?.let {
                android.widget.Toast.makeText(
                    it,
                    "App Order ID မရရှိသေးပါ။ Refresh လုပ်ပြီး ပြန်စမ်းပါ။",
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
            return
        }

        appTripStartInFlight = true
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            try {
                val bookedOrder = orderRepository.getOrderByIdExact(exactOrderId)
                    ?: throw IllegalStateException("App Order is unavailable")
                com.chris.mingalarpar.core.backend.V39BusinessApi.call(
                    action = "START_ORDER",
                    payload = org.json.JSONObject().put("orderId", exactOrderId)
                )
                startTrackingCommitted(
                    phone, type, exactOrderId, isDong, price, isDongFromOrder, serviceFeeAmt,
                    bookedOrder.customerPortalOrder, bookedOrder.requestedVehicleClass
                )
            } catch (error: Throwable) {
                if (error is kotlinx.coroutines.CancellationException) throw error
                appContext?.let {
                    android.widget.Toast.makeText(
                        it,
                        "App Order ကို စမောင်းမရပါ။ ${error.message.orEmpty()}",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
            } finally {
                appTripStartInFlight = false
            }
        }
    }

    private fun startTrackingCommitted(phone: String, type: String, orderId: String?, isDong: Boolean, price: Int, isDongFromOrder: Boolean = false, serviceFeeAmt: Int = 0, customerPortalOrder: Boolean = false, requestedVehicleClass: String = "") {
        if (_isTracking.value || _isFinalizing.value) return
        if (isDong && (price < 0 || price > 100_000_000)) {
            appContext?.let {
                android.widget.Toast.makeText(it, "ဒုံးဈေးနှုန်း မမှန်ပါ။", android.widget.Toast.LENGTH_LONG).show()
            }
            return
        }
        distanceOver100mLogged = false
        _trackingType.value = type
        _activeTrackedOrderId.value = orderId
        _isDongOrder.value = isDong
        customerFixedFare = customerPortalOrder && isDong
        _isCustomerFixedFare.value = customerFixedFare
        _dongPrice.value = price
        _serviceFee.value = serviceFeeAmt

        val currentSettings = _globalSettings.value
        val startedAt = System.currentTimeMillis()
        val pricing = runCatching {
            val basePricing = FareEngine.lockPricing(currentSettings, startedAt)
            if (customerFixedFare) FareEngine.PricingSnapshot(0, 0, 0, "CUSTOMER_FIXED", basePricing.extraRates) else if (isDong) basePricing else CustomerVehicleFarePolicy.lockMeterPricing(
                basePricing, customerPortalOrder, requestedVehicleClass
            )
        }
            .getOrElse { error ->
                appContext?.let {
                    android.widget.Toast.makeText(
                        it,
                        "Price Settings မမှန်ပါ။ ${error.message.orEmpty()}",
                        android.widget.Toast.LENGTH_LONG
                    ).show()
                }
                return
            }
        val lockedSettings = currentSettings.copy(
            perKmRate = pricing.ratePerKm,
            extraChargeStart = pricing.startFare,
            customSlots = emptyList()
        )
        _lockedSettings.value = lockedSettings
        _lockedPricing.value = pricing
        _isTracking.value = true

        isStartedAsNightTrip = isNightTime(lockedSettings)
        _trackingFare.value = if (_isDongOrder.value) _dongPrice.value else pricing.startFare

        _accumulatedWaitSeconds.value = 0
        _isWaitingTimerRunning.value = false
        _showWaitingWarning.value = false
        waitReferenceLocation = null
        _accumulatedWaitingFare.value = 0
        _extraChargesMap.value = emptyMap()
        _extraChargesRemovedMap.value = emptyMap()
        _totalExtraChargesFare.value = 0
        _trackingDistance.value = 0.0
        LocationTracker.clearPendingMeterLocations()
        LocationTracker.resumeTripCapture()
        lastLocation = LocationTracker.currentLocation.value?.takeIf {
            GpsTripPolicy.usableDeliveredFix(
                it.latitude, it.longitude, it.hasAccuracy(),
                if (it.hasAccuracy()) it.accuracy else Float.POSITIVE_INFINITY,
                it.time, System.currentTimeMillis()
            ) && (it.time <= 0L || kotlin.math.abs(System.currentTimeMillis() - it.time) <= 15_000L)
        }
        lastLocation?.let {
            _startLatLng.value = LatLng(it.latitude, it.longitude)
            val startPoint = LatLng(it.latitude, it.longitude)
            _currentRoutePath.value = listOf(startPoint)
            _currentRouteSegments.value = listOf(listOf(startPoint))
            lastValidLocationTime = it.time.takeIf { value -> value > 0L } ?: System.currentTimeMillis()
        }

        _tripStartTime.value = startedAt
        appContext?.let { TripRouteStore.reset(it, lastLocation, 0.0) }
        SharedTrackingData.isTracking = true
        SharedTrackingData.distance = 0.0
        SharedTrackingData.fare = _trackingFare.value

        // Commit the start-time pricing contract synchronously before starting
        // any service or returning to the UI. Removing the app from Recents right
        // after START cannot lose or replace this trip's selected time-slot price.
        persistState(commitNow = true)
        appContext?.let { startAppRunningServiceSafely(it) }
        startWaitingTimer()
    }

    fun toggleWaitingTimer() {
        _isWaitingTimerRunning.value = !_isWaitingTimerRunning.value
        if (_isWaitingTimerRunning.value) {
            waitReferenceLocation = lastLocation
        } else {
            waitReferenceLocation = null
            _showWaitingWarning.value = false
        }
        persistState()
    }

    fun dismissWaitingWarning() {
        _showWaitingWarning.value = false
    }

    private fun startWaitingTimer() {
        waitingJob?.cancel()
        waitingJob = viewModelScope.launch(Dispatchers.Default + com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            var ticksSincePersist = 0
            while (_isTracking.value) {
                if (_isWaitingTimerRunning.value) {
                    _accumulatedWaitSeconds.value += 1
                    ticksSincePersist += 1
                    val shouldPersist = ticksSincePersist >= 5
                    if (shouldPersist) ticksSincePersist = 0
                    withContext(Dispatchers.Main) { recalculateFare(persist = shouldPersist) }
                }
                delay(1000)
            }
        }
    }

    private fun appendRoutePoint(point: LatLng, breakBefore: Boolean) {
        val current = _currentRoutePath.value
        _currentRoutePath.value = if (current.size < MAX_ROUTE_POINTS) {
            current + point
        } else {
            current.filterIndexed { index, _ -> index % 2 == 0 } + point
        }

        _currentRouteSegments.value = RouteSegmentPolicy.append(_currentRouteSegments.value, point, breakBefore, MAX_ROUTE_POINTS)
    }

    fun processLocationUpdate(loc: Location, ignorePause: Boolean = false) {
        if (!SessionEventGate.isActive() || !_isTracking.value || _isFinalizing.value || (!ignorePause && LocationTracker.isTripCapturePaused())) return
        val currentTime = System.currentTimeMillis()
        if (!GpsTripPolicy.usableDeliveredFix(
                loc.latitude, loc.longitude, loc.hasAccuracy(),
                if (loc.hasAccuracy()) loc.accuracy else Float.POSITIVE_INFINITY,
                loc.time, currentTime
            )
        ) return

        val lat = loc.latitude
        val lng = loc.longitude

        val waitRef = waitReferenceLocation
        if (_isWaitingTimerRunning.value && waitRef != null) {
            val distFromWaitStart = calculateDistance(waitRef.latitude, waitRef.longitude, lat, lng) * 1000.0
            if (distFromWaitStart > SubagentGoPolicy.WAITING_MOVEMENT_WARNING_METERS) {
                _showWaitingWarning.value = true
                waitReferenceLocation = loc
            }
        }

        val last = lastLocation
        if (last == null) {
            val point = LatLng(lat, lng)
            lastLocation = Location(loc)
            lastValidLocationTime = loc.time.takeIf { it > 0L } ?: currentTime
            if (_currentRoutePath.value.isEmpty()) {
                _currentRoutePath.value = listOf(point)
                _currentRouteSegments.value = listOf(listOf(point))
            }
            if (_startLatLng.value == null) _startLatLng.value = point
            appContext?.let { TripRouteStore.appendLocation(it, loc, _trackingDistance.value, breakBefore = false) }
            return
        }

        val elapsedNanos = loc.elapsedRealtimeNanos - last.elapsedRealtimeNanos
        val timeDiffSeconds = if (elapsedNanos > 0L) {
            elapsedNanos / 1_000_000_000.0
        } else {
            val lastWall = last.time.takeIf { it > 0L } ?: lastValidLocationTime
            (loc.time.takeIf { it > 0L } ?: currentTime).minus(lastWall) / 1000.0
        }
        val movedDistMeters = last.distanceTo(loc).toDouble()
        val decision = GpsTripPolicy.classifySegment(
            distanceMeters = movedDistMeters,
            elapsedSeconds = timeDiffSeconds,
            lastAccuracyMeters = if (last.hasAccuracy()) last.accuracy else GpsTripPolicy.MAX_ACCURACY_METERS,
            currentAccuracyMeters = loc.accuracy
        )

        if (!decision.advanceAnchor) {
            Log.w("MeterViewModel", "MINGALARPAR_GPS_V3 rejected=${decision.kind} meters=$movedDistMeters seconds=$timeDiffSeconds")
            return
        }

        val noiseFloor = max(
            MIN_DISTANCE_THRESHOLD_METERS,
            min(12.0, (last.accuracy + loc.accuracy) * 0.15)
        )
        val normalNoiseOnly = decision.kind == GpsTripPolicy.Kind.NORMAL && movedDistMeters < noiseFloor
        if (normalNoiseOnly) return

        val point = LatLng(lat, lng)
        val chargeMeters = if (_isWaitingTimerRunning.value) 0.0 else decision.distanceMeters
        val newDistance = _trackingDistance.value + chargeMeters / 1000.0

        // Write-ahead route journal: if the process dies after this append but before
        // SharedPreferences applies, restore uses the journal's cumulative distance.
        appContext?.let {
            TripRouteStore.appendLocation(
                it,
                loc,
                cumulativeDistanceKm = newDistance,
                breakBefore = decision.breakRouteBeforeCurrent
            )
        }
        appendRoutePoint(point, decision.breakRouteBeforeCurrent)
        lastLocation = Location(loc)
        lastValidLocationTime = loc.time.takeIf { it > 0L } ?: currentTime

        if (!_isWaitingTimerRunning.value && chargeMeters > 0.0) {
            _trackingDistance.value = newDistance
            SharedTrackingData.distance = newDistance
            recalculateFare()
            if (newDistance >= 0.1 && !distanceOver100mLogged && _trackingType.value == "APP") {
                distanceOver100mLogged = true
                _activeTrackedOrderId.value?.let { orderId ->
                    viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) { orderRepository.markOrderDistanceOver100(orderId) }
                }
            }
        } else {
            persistState()
        }

        if (decision.kind == GpsTripPolicy.Kind.GAP_DISPLACEMENT) {
            Log.w(
                "MeterViewModel",
                "MINGALARPAR_GPS_V3 unresolved_gap displacementMeters=${decision.distanceMeters} " +
                    "rawMeters=$movedDistMeters seconds=$timeDiffSeconds"
            )
        }
    }

    private fun recalculateFare(persist: Boolean = true) {
        val pricing = _lockedPricing.value ?: FareEngine.lockPricing(
            _lockedSettings.value ?: _globalSettings.value,
            _tripStartTime.value.takeIf { it > 0L } ?: System.currentTimeMillis()
        ).also { recovered ->
            _lockedPricing.value = recovered
        }
        val breakdown = FareEngine.calculate(
            distanceKm = _trackingDistance.value,
            waitingSeconds = _accumulatedWaitSeconds.value,
            extraCounts = _extraChargesMap.value,
            pricing = pricing
        )
        _accumulatedWaitingFare.value = if (customerFixedFare) 0 else breakdown.waitingFare
        _totalExtraChargesFare.value = breakdown.extraFare
        val newFare = if (_isDongOrder.value) {
            safeFareTotal(_dongPrice.value, breakdown.extraFare)
        } else {
            breakdown.meterSubtotal
        }

        _trackingFare.value = newFare
        SharedTrackingData.fare = newFare
        if (persist) persistState()
    }

    fun stopTracking(context: Context?, profile: DriverProfile?, account: UserAccount?, completedOrder: RideOrder?) {

        fun showFinishError(message: String) {
            (context ?: appContext)?.let {
                android.widget.Toast.makeText(it, message, android.widget.Toast.LENGTH_LONG).show()
            }
        }

        if (!_isTracking.value) {
            android.util.Log.w("MeterViewModel", "MINGALARPAR_FINISH_V1 rejected=not_tracking")
            showFinishError("ခရီးစဉ်မောင်းနှင်နေသော state မရှိပါ။ Active Trip ကိုပြန်ဖွင့်ပြီး ထပ်နှိပ်ပါ။")
            return
        }
        if (_isFinalizing.value) {
            android.util.Log.i("MeterViewModel", "MINGALARPAR_FINISH_V1 rejected=already_finalizing")
            showFinishError("ခရီးစဉ်ပြီးဆုံးမှု လုပ်ဆောင်နေပြီးသားပါ။ ထပ်မနှိပ်ဘဲ ခဏစောင့်ပါ။")
            return
        }

        if (profile == null) {
            showFinishError("Driver profile မရရှိသေးပါ။ Refresh လုပ်ပြီး ထပ်နှိပ်ပါ။")
            return
        }

        val activeOrderIdAtFinish = _activeTrackedOrderId.value.orEmpty().trim()

        if (account?.userId.orEmpty().trim().isEmpty()) {
            showFinishError("Driver account မပြည့်စုံသေးပါ။ Login/Refresh ပြန်လုပ်ပြီး ထပ်နှိပ်ပါ။")
            return
        }
        if (_trackingType.value == "APP" && activeOrderIdAtFinish.isEmpty()) {
            showFinishError("Active App Order ID မရှိပါ။ Data ကိုမခန့်မှန်းဘဲ Refresh လုပ်ပြီး ထပ်နှိပ်ပါ။")
            return
        }
        val secureTripStartTime = _tripStartTime.value
        if (secureTripStartTime <= 0L) {
            showFinishError("Trip Start အချိန်မပြည့်စုံပါ။ လက်ရှိအချိန်ကို အစားမထိုးဘဲ Trip state ကိုပြန်စစ်ပါ။")
            return
        }
        val secureFinishPricing = _lockedPricing.value
            ?: _lockedSettings.value?.let { FareEngine.lockPricing(it, secureTripStartTime) }
        if (secureFinishPricing == null) {
            showFinishError("Trip စတင်ချိန် Price Snapshot မပြည့်စုံပါ။ Current Price ကို အစားမထိုးပါ။")
            return
        }

        LocationTracker.pauseTripCapture()
        val drainedMeterLocationsAtFinish = LocationTracker.drainPendingMeterLocations()
        drainedMeterLocationsAtFinish.forEach { processLocationUpdate(it, ignorePause = true) }

        val secureFinishBreakdown = runCatching {
            FareEngine.calculate(
                distanceKm = _trackingDistance.value,
                waitingSeconds = _accumulatedWaitSeconds.value,
                extraCounts = _extraChargesMap.value,
                pricing = secureFinishPricing
            )
        }.getOrElse { error ->
            LocationTracker.resumeTripCapture()
            android.util.Log.e("MeterViewModel", "MINGALARPAR_FINISH_V1 fare_reconcile_failed order=$activeOrderIdAtFinish", error)
            showFinishError("ခရီးစဉ်ကျသင့်ငွေ ပြန်လည်စစ်ဆေးမရပါ။ Trip data ကိုမပြောင်းဘဲ ထပ်စစ်ရန်လိုပါသည်။")
            return
        }
        _lockedPricing.value = secureFinishPricing
        _accumulatedWaitingFare.value = secureFinishBreakdown.waitingFare
        _totalExtraChargesFare.value = secureFinishBreakdown.extraFare
        _trackingFare.value = if (_isDongOrder.value) safeFareTotal(_dongPrice.value, secureFinishBreakdown.extraFare) else secureFinishBreakdown.meterSubtotal
        SharedTrackingData.fare = _trackingFare.value
        persistState(commitNow = true)
        if (_trackingFare.value <= 0) {
            LocationTracker.resumeTripCapture()
            showFinishError("ခရီးစဉ်ကျသင့်ငွေ မပြည့်စုံသေးပါ။ GPS/Trip Price Snapshot ကိုစစ်ပြီး ထပ်နှိပ်ပါ။")
            return
        }
        android.util.Log.i("MeterViewModel", "MINGALARPAR_FINISH_V1 ready order=$activeOrderIdAtFinish fare=${_trackingFare.value} distance=${_trackingDistance.value} drained=${drainedMeterLocationsAtFinish.size}")
        _isFinalizing.value = true
        val waitingWasRunning = _isWaitingTimerRunning.value
        _isWaitingTimerRunning.value = false
        waitingJob?.cancel()

        if (profile != null && _trackingFare.value > 0) {
            val finalLockedPricing = _lockedPricing.value ?: FareEngine.lockPricing(
                _lockedSettings.value ?: _globalSettings.value,
                _tripStartTime.value.takeIf { it > 0L } ?: System.currentTimeMillis()
            )
            val snapshot = TripStateSnapshot(
                trackingType = _trackingType.value,
                isDongOrder = _isDongOrder.value,
                dongPrice = _dongPrice.value,
                trackingDistance = _trackingDistance.value,
                trackingFare = _trackingFare.value,
                serviceFee = _serviceFee.value,
                accumulatedWaitSeconds = _accumulatedWaitSeconds.value,
                accumulatedWaitingFare = _accumulatedWaitingFare.value,
                extraChargesMap = _extraChargesMap.value.toMap(),
                extraChargesRemovedMap = _extraChargesRemovedMap.value.toMap(),
                totalExtraChargesFare = _totalExtraChargesFare.value,
                startLatLng = _startLatLng.value,
                currentRoutePath = _currentRoutePath.value.toList(),
                tripStartTime = _tripStartTime.value,
                isStartedAsNightTrip = isStartedAsNightTrip,
                pricing = finalLockedPricing
            )

            viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
                val resolvedOrder = runCatching {
                    if (snapshot.trackingType == "APP") {
                        require(activeOrderIdAtFinish.isNotBlank()) {
                            "Active App order ID is unavailable"
                        }
                        completedOrder?.takeIf { it.id == activeOrderIdAtFinish }
                            ?: orderRepository.getOrderByIdExact(activeOrderIdAtFinish)
                            ?: throw IllegalStateException(
                                "Active App order could not be reloaded from server"
                            )
                    } else {
                        completedOrder
                            ?: activeOrderIdAtFinish.takeIf { it.isNotBlank() }?.let { manualId ->
                                com.chris.mingalarpar.repository.ManualActiveTripCoordinator.cached(manualId)
                                    ?: runCatching { orderRepository.getOrderByIdExact(manualId) }.getOrNull()
                            }
                    }
                }.getOrElse { error ->
                    LocationTracker.resumeTripCapture()
                    _isFinalizing.value = false
                    _isWaitingTimerRunning.value = waitingWasRunning
                    if (waitingWasRunning) startWaitingTimer()
                    persistState()
                    showFinishError(
                        "ခရီးစဉ် Order state မပြည့်စုံသေးပါ။ Refresh/Network စစ်ပြီး ထပ်နှိပ်ပါ။ ${error.message.orEmpty()}"
                    )
                    return@launch
                }

                if (snapshot.trackingType == "APP" && (resolvedOrder?.multiStopActiveStop ?: 0) in 1..6) {
                    LocationTracker.resumeTripCapture()
                    _isFinalizing.value = false
                    _isWaitingTimerRunning.value = waitingWasRunning
                    if (waitingWasRunning) startWaitingTimer()
                    persistState()
                    showFinishError("လက်ရှိ အပင်ထောက် စောင့်ဆိုင်းမှုကို အရင် ထွက်ခွာမည် လုပ်ပြီးမှ ခရီးစဉ်ပြီးဆုံးပါ။")
                    return@launch
                }

                tripFinisher.finalizeTrip(
                    context = context,
                    profile = profile,
                    account = account,
                    completedOrder = resolvedOrder,
                    fallbackManualOrderId = if (snapshot.trackingType == "MANUAL") activeOrderIdAtFinish else "",
                    state = snapshot,
                    settings = _lockedSettings.value ?: _globalSettings.value,
                    onPreview = { preview ->
                        _tripReceiptData.value = preview
                    },
                    onComplete = { result ->
                        result.onSuccess { record ->
                            _tripReceiptData.value = record
                            completeLocalStop(context)
                        }.onFailure { error ->
                            LocationTracker.resumeTripCapture()
                            _tripReceiptData.value = null
                            _isFinalizing.value = false
                            _isWaitingTimerRunning.value = waitingWasRunning
                            if (waitingWasRunning) startWaitingTimer()
                            persistState()
                            (context ?: appContext)?.let {
                                android.widget.Toast.makeText(
                                    it,
                                    "ခရီးစဉ်ငွေစာရင်း မပြီးသေးပါ။ Network စစ်ပြီး ထပ်နှိပ်ပါ။ ${error.message.orEmpty()}",
                                    android.widget.Toast.LENGTH_LONG
                                ).show()
                            }
                        }
                    }
                )
            }
        } else {
            _isFinalizing.value = false
            _isWaitingTimerRunning.value = waitingWasRunning
            if (waitingWasRunning) startWaitingTimer()
        }
    }

    private fun completeLocalStop(context: Context?) {
        _isTracking.value = false
        _isFinalizing.value = false
        SharedTrackingData.isTracking = false
        (context ?: appContext)?.let { stopAppRunningServiceSafely(it) }
        _startLatLng.value = null
        _currentRoutePath.value = emptyList()
        _currentRouteSegments.value = emptyList()
        lastLocation = null
        LocationTracker.resumeTripCapture()
        _activeTrackedOrderId.value = null
        _serviceFee.value = 0
        _lockedSettings.value = null
        _lockedPricing.value = null
        clearPersistedState()
    }

    fun clearTripReceipt() {
        _tripReceiptData.value = null
    }

    fun forceStopTracking() {
        _isTracking.value = false
        waitingJob?.cancel()
        SharedTrackingData.isTracking = false
        LocationTracker.resumeTripCapture()
        _currentRouteSegments.value = emptyList()
        appContext?.let { stopAppRunningServiceSafely(it) }
        _serviceFee.value = 0
        _lockedSettings.value = null
        _lockedPricing.value = null

        // 🚀 PATCH: Explicitly clear the tracked order ID so the Hub doesn't replay the cancel logic
        _activeTrackedOrderId.value = null

        clearPersistedState()
    }
    fun addStop() {}
    fun minusStop() {}

    private fun safeFareTotal(first: Int, second: Int): Int {
        val total = first.coerceAtLeast(0).toLong() + second.coerceAtLeast(0)
        require(total <= 100_000_000L) { "Fare is outside the supported range" }
        return total.toInt()
    }

    private companion object {
        const val MAX_ROUTE_POINTS = 2_000
    }
}

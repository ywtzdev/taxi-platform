package com.christayza.pickuptaxi.viewmodels.meter

import android.content.Context
import android.location.Location
import android.os.SystemClock
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.christayza.pickuptaxi.models.*
import com.christayza.pickuptaxi.feature.trips.domain.TripSettlementUseCase
import com.christayza.pickuptaxi.core.backend.V39BusinessApi
import com.christayza.pickuptaxi.repository.OrderRepository
import com.christayza.pickuptaxi.repository.SettingsRepository
import com.christayza.pickuptaxi.repository.TripRepository
import com.christayza.pickuptaxi.utils.*
import com.google.android.gms.maps.model.LatLng
import io.appwrite.Query
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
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

    // The backend RideOrder fields are canonical. These fields only drive the live meter/GPS loop.
    private var multiStopOrderId: String = ""
    private var multiStopActiveStop: Int = 0
    private var multiStopAnchorLat: Double = 0.0
    private var multiStopAnchorLng: Double = 0.0
    private var multiStopDepartureInFlight: Boolean = false
    private var multiStopDepartureGeneration = 0L
    private fun invalidateMultiStopDeparture() {
        multiStopDepartureGeneration += 1
        multiStopDepartureInFlight = false
    }

    private var lastValidLocationTime = 0L

    private val _extraChargesRemovedMap = MutableStateFlow<Map<String, Int>>(emptyMap())
    val extraChargesRemovedMap = _extraChargesRemovedMap.asStateFlow()

    private val _customerFixedFare = MutableStateFlow(false)
    val isCustomerFixedFare = _customerFixedFare.asStateFlow()
    private var customerFixedFare: Boolean
        get() = _customerFixedFare.value
        set(value) { _customerFixedFare.value = value }
    private val _customerAdminCommission = MutableStateFlow(0)
    val customerAdminCommission = _customerAdminCommission.asStateFlow()
    private var customerOrderFinancialScope = false
    // A fixed Customer price has no start/distance/waiting fare, but keeps the
    // demand (extra charge) rates so the driver can add demands during the trip.
    private fun fixedCustomerPricing(extraRates: Map<String, Int> = emptyMap()) =
        FareEngine.PricingSnapshot(0, 0, 0, "CUSTOMER_FIXED", extraRates)
    private var isStartedAsNightTrip = false
    private var distanceOver100mLogged = false

    private val tripFinisher = TripFinisher(TripSettlementUseCase(tripRepository))

    private var appContext: Context? = null
    private val meterSession = SessionEventGate.snapshot()
    private var recoveryBlocked = false
    private var legacyRecoveryInFlight = false
    private var lastLegacyRecoveryAttemptAt = 0L
    private fun isMeterSessionCurrent(): Boolean =
        meterSession?.let { SessionEventGate.isCurrent(it.epoch) } == true && !recoveryBlocked

    fun canStartMeterTrip(): Boolean {
        if (recoveryBlocked) retryLegacyRecovery()
        if (!isMeterSessionCurrent()) {
            appContext?.let {
                android.widget.Toast.makeText(it,
                    if (recoveryBlocked) "မပြီးသေးသော ခရီးစဉ်ဟောင်းရှိနေပါသည်။ မူလအကောင့်နှင့် ပြန်စစ်ပါ။"
                    else "အကောင့် ပြန်ဝင်ပြီး ခရီးစဉ်စတင်ပါ။", android.widget.Toast.LENGTH_LONG).show()
            }
            return false
        }
        val context = appContext ?: return false
        if (androidx.core.content.ContextCompat.checkSelfPermission(context,
                android.Manifest.permission.ACCESS_FINE_LOCATION) != android.content.pm.PackageManager.PERMISSION_GRANTED) {
            android.widget.Toast.makeText(context, "မီတာအတွက် Precise location ခွင့်ပြုရန်လိုပါသည်။",
                android.widget.Toast.LENGTH_LONG).show()
            return false
        }
        return !_isTracking.value && !_isFinalizing.value && !appTripStartGate.isBusy
    }

    private fun retryLegacyRecovery() {
        val context = appContext ?: return
        val stamp = meterSession ?: return
        val now = SystemClock.elapsedRealtime()
        if (!SessionEventGate.isCurrent(stamp.epoch) || legacyRecoveryInFlight ||
            now - lastLegacyRecoveryAttemptAt < 15_000L) return
        lastLegacyRecoveryAttemptAt = now
        val retained = MeterTripStateStore.restore(context) ?: return
        if (retained.ownerPhone.isBlank() && !retained.activeOrderId.isNullOrBlank()) {
            restorePersistedState(startServiceOnRestore = true)
        }
    }

    init {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            settingsRepository.getSettingsFlow().collect { settings ->
                _globalSettings.value = settings
            }
        }

        // GPS is consumed synchronously by AppRunningService after restoration.
    }

    fun initPersistentTracking(context: Context, startServiceOnRestore: Boolean = true) {
        if (appContext == null) {
            appContext = context.applicationContext
            if (isMeterSessionCurrent()) restorePersistedState(startServiceOnRestore)
        } else if (recoveryBlocked) retryLegacyRecovery()
    }

    private fun persistState(commitNow: Boolean = false) {
        val context = appContext ?: return
        if (!isMeterSessionCurrent()) return
        val financeState = JSONObject().put("orderId", _activeTrackedOrderId.value.orEmpty())
            .put("owner", meterSession?.phone.orEmpty()).put("startedAt", _tripStartTime.value).put("fixed", customerFixedFare).put("customer", customerOrderFinancialScope).put("commission", _customerAdminCommission.value)
        if (!context.getSharedPreferences("CallMeTaxiFixedFareV20", Context.MODE_PRIVATE).edit()
                .putString("trip", financeState.toString()).commit()) {
            Log.e("MeterViewModel", "Fixed fare state could not be committed"); return
        }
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
                lockedPricing = _lockedPricing.value,
                ownerPhone = meterSession?.phone.orEmpty(),
                waitingOrigin = waitReferenceLocation?.let { LatLng(it.latitude, it.longitude) },
                multiStopOrderId = multiStopOrderId,
                multiStopActiveStop = multiStopActiveStop,
                multiStopAnchor = if (multiStopActiveStop in 1..6) LatLng(multiStopAnchorLat, multiStopAnchorLng) else null
            ),
            commitNow = commitNow
        )
        if (commitNow && !saved) {
            Log.e("MeterViewModel", "Critical trip pricing state commit failed")
        }
    }

    private fun restorePersistedState(startServiceOnRestore: Boolean) {
        val context = appContext ?: return
        val restored = MeterTripStateStore.restore(context)
        if (restored == null) {
            TripRouteStore.clear(context)
            return
        }

        // Verify legacy ownership against the exact existing order with a read-only lookup.
        if (restored.ownerPhone.isBlank()) {
            recoveryBlocked = true
            SharedTrackingData.isTracking = false
            if (legacyRecoveryInFlight) return
            val exactOrderId = restored.activeOrderId.orEmpty()
            if (exactOrderId.isNotBlank()) viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
                legacyRecoveryInFlight = true
                lastLegacyRecoveryAttemptAt = SystemClock.elapsedRealtime()
                val order = try { orderRepository.getOrderByIdExact(exactOrderId) }
                    catch (error: kotlinx.coroutines.CancellationException) { throw error }
                    catch (error: Exception) { null }
                    finally { legacyRecoveryInFlight = false }
                val stamp = meterSession ?: return@launch
                if (!SessionEventGate.isCurrent(stamp.epoch)) return@launch
                val stillSaved = MeterTripStateStore.restore(context) ?: return@launch
                if (stillSaved.tripStartTime != restored.tripStartTime ||
                    stillSaved.activeOrderId != restored.activeOrderId || stillSaved.ownerPhone.isNotBlank()) return@launch
                if (order != null && order.id == exactOrderId && order.acceptedBy == stamp.phone &&
                    order.status.lowercase() in setOf("accepted", "in_progress")) {
                    val stop = order.multiStopActiveStop.takeIf { it in 1..6 && !stillSaved.isDongOrder } ?: 0
                    val lat = order.multiStopAnchorLat
                    val lng = order.multiStopAnchorLng
                    if (stop > 0 && (!lat.isFinite() || !lng.isFinite() || lat !in -90.0..90.0 ||
                        lng !in -180.0..180.0 || (lat == 0.0 && lng == 0.0))) return@launch
                    val anchor = if (stop > 0) LatLng(lat, lng) else null
                    val migrated = stillSaved.copy(ownerPhone = stamp.phone,
                        waitRunning = if (stop > 0) true else stillSaved.waitRunning,
                        waitingOrigin = anchor ?: stillSaved.waitingOrigin,
                        multiStopOrderId = if (stop > 0) order.id else "",
                        multiStopActiveStop = stop, multiStopAnchor = anchor)
                    if (MeterTripStateStore.save(context, migrated, commitNow = true)) {
                        recoveryBlocked = false
                        restorePersistedState(startServiceOnRestore = true)
                        syncMultiStopOrder(order)
                        return@launch
                    }
                }
                Log.w("MeterViewModel", "CALLMETAXI_KM_V2 legacy_owner_not_verified; snapshot_preserved")
            }
            return
        }
        if (restored.ownerPhone != meterSession?.phone) {
            recoveryBlocked = true
            SharedTrackingData.isTracking = false
            Log.w("MeterViewModel", "CALLMETAXI_KM_V2 recovery_owner_unverified; snapshot_preserved")
            return
        }
        _isTracking.value = restored.isTracking
        _trackingType.value = restored.trackingType
        _activeTrackedOrderId.value = restored.activeOrderId
        _isDongOrder.value = restored.isDongOrder
        _dongPrice.value = restored.dongPrice
        val finance = runCatching {
            JSONObject(context.getSharedPreferences("CallMeTaxiFixedFareV20", Context.MODE_PRIVATE).getString("trip", "{}").orEmpty())
        }.getOrNull()
        val ownsFinance = finance != null && finance.optString("orderId") == restored.activeOrderId &&
            finance.optString("owner") == meterSession?.phone && finance.optLong("startedAt") == restored.tripStartTime
        customerOrderFinancialScope = ownsFinance && finance?.optBoolean("customer") == true
        _customerAdminCommission.value = if (customerOrderFinancialScope) finance?.optInt("commission", 0)?.coerceIn(0, 100_000_000) ?: 0 else 0
        customerFixedFare = customerOrderFinancialScope && finance?.optBoolean("fixed") == true && restored.isDongOrder
        _trackingDistance.value = restored.trackingDistance
        _trackingFare.value = restored.trackingFare
        _serviceFee.value = restored.serviceFee
        _tripStartTime.value = restored.tripStartTime
        _accumulatedWaitSeconds.value = restored.waitSeconds
        _isWaitingTimerRunning.value = restored.waitRunning
        waitReferenceLocation = restored.waitingOrigin?.let { point ->
            Location("waiting_origin").apply { latitude = point.latitude; longitude = point.longitude }
        }
        multiStopOrderId = restored.multiStopOrderId
        multiStopActiveStop = restored.multiStopActiveStop
        multiStopAnchorLat = restored.multiStopAnchor?.latitude ?: 0.0
        multiStopAnchorLng = restored.multiStopAnchor?.longitude ?: 0.0
        multiStopDepartureInFlight = false
        _extraChargesMap.value = restored.extraCharges
        _extraChargesRemovedMap.value = restored.removedExtraCharges
        _lockedSettings.value = restored.lockedSettings ?: _globalSettings.value
        isStartedAsNightTrip = restored.startedAsNightTrip
        _startLatLng.value = restored.startLatLng

        val restoredRoute = TripRouteStore.load(context)
        if (restoredRoute.isNotEmpty()) {
            _currentRoutePath.value = restoredRoute
            _currentRouteSegments.value = TripRouteStore.loadSegments(context)
            if (_startLatLng.value == null) _startLatLng.value = restoredRoute.first()
        }
        // Route coordinates are display evidence, not a timed GPS anchor.
        lastLocation = null
        lastValidLocationTime = 0L

        val restoredPricing = if (customerFixedFare) (restored.lockedPricing?.takeIf { it.selectedSlotId == "CUSTOMER_FIXED" } ?: fixedCustomerPricing()) else restored.lockedPricing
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
        _accumulatedWaitingFare.value = if (customerFixedFare) 0 else restoredBreakdown.waitingFare
        _totalExtraChargesFare.value = restoredBreakdown.extraFare
        _trackingFare.value = if (_isDongOrder.value) {
            safeFareTotal(_dongPrice.value, restoredBreakdown.extraFare)
        } else {
            restoredBreakdown.meterSubtotal
        }

        SharedTrackingData.isTracking = true
        SharedTrackingData.distance = _trackingDistance.value
        SharedTrackingData.fare = _trackingFare.value
        LocationTracker.resumeTripCapture()

        // Upgrade legacy snapshots through the V31 state store without changing wire data.
        persistState(commitNow = true)
        if (startServiceOnRestore) startAppRunningServiceSafely(context)
        startWaitingTimer()
        if (restored.trackingType == "APP" && !restored.activeOrderId.isNullOrBlank()) {
            reconcileCompletedAppTrip(restored.activeOrderId.orEmpty())
        }
    }

    // UI/cache is not authoritative: read immutable UUID, ownership and settled
    // TripRecord before clearing the device-only APP meter snapshot.
    private var completedAppReconcileInFlight: String? = null

    fun reconcileCompletedAppTrip(exactOrderId: String) {
        val id = exactOrderId.trim()
        val stamp = meterSession ?: return
        val context = appContext ?: return
        if (id.isBlank() || !isMeterSessionCurrent() || _trackingType.value != "APP" ||
            _activeTrackedOrderId.value != id || !_isTracking.value || _isFinalizing.value ||
            completedAppReconcileInFlight != null) return

        val startedAt = _tripStartTime.value
        completedAppReconcileInFlight = id
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            try {
                // The exact server document, never the reusable display label.
                val order = orderRepository.getOrderByIdExact(id) ?: return@launch
                if (order.id != id || !order.status.equals("completed", ignoreCase = true) ||
                    order.acceptedBy.trim() != stamp.phone || order.cost <= 0) return@launch

                val trips = withContext(Dispatchers.IO) {
                    AppwriteClient.databases.listDocuments(
                        databaseId = AppwriteClient.DATABASE_ID,
                        collectionId = AppwriteClient.COL_TRIPS,
                        queries = listOf(Query.equal("customId", id), Query.limit(2))
                    )
                }
                if (trips.total.toLong() != 1L || trips.documents.size != 1) return@launch
                val record = trips.documents.single().data
                if ((record["customId"] as? String) != id ||
                    (record["driverPhone"] as? String)?.trim() != stamp.phone ||
                    (record["cost"] as? Number)?.toInt() != order.cost) return@launch

                // Race/session fence: a new trip, changed account, or new finish
                // operation can never be affected by this older async check.
                val saved = MeterTripStateStore.restore(context)
                if (!isMeterSessionCurrent() || _isFinalizing.value || !_isTracking.value ||
                    _trackingType.value != "APP" || _activeTrackedOrderId.value != id ||
                    _tripStartTime.value != startedAt ||
                    saved == null || saved.activeOrderId != id || saved.ownerPhone != stamp.phone ||
                    saved.tripStartTime != startedAt) return@launch

                Log.i("MeterViewModel", "CALLMETAXI_V5 exact settled order and trip proved; clearing stale local APP meter")
                forceStopTracking() // device-only; NEVER invokes settlement, wallet or database writes
                _currentRoutePath.value = emptyList(); _currentRouteSegments.value = emptyList()
                _startLatLng.value = null
                _isWaitingTimerRunning.value = false
            } catch (cancelled: kotlinx.coroutines.CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Network/server errors are not evidence of completion.
                Log.w("MeterViewModel", "CALLMETAXI_V5 proof unavailable; preserving local trip", error)
            } finally {
                completedAppReconcileInFlight = null
            }
        }
    }

    private fun clearPersistedState() {
        appContext?.let { context ->
            MeterTripStateStore.clear(context)
            TripRouteStore.clear(context)
        }
    }

    fun addExtraCharge(type: String) {
        if (!isMeterSessionCurrent()) return
        // Three-stop is server-controlled from Private Chat only.
        if (type == "သုံးပင်ထောက်") return
        val current = _extraChargesMap.value.toMutableMap()
        val existing = current[type] ?: 0
        if (existing >= 100) return
        current[type] = existing + 1
        _extraChargesMap.value = current
        recalculateFare()
        notifyCustomerDemand()
    }

    // On a fixed-price Customer trip the customer sees the new total at once
    // (and gets a notice in the ride chat). Rapid taps are sent as one update.
    private var demandNotifyJob: kotlinx.coroutines.Job? = null
    private fun notifyCustomerDemand() {
        if (!customerFixedFare) return
        val orderId = _activeTrackedOrderId.value.orEmpty()
        if (orderId.isBlank()) return
        demandNotifyJob?.cancel()
        demandNotifyJob = viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            kotlinx.coroutines.delay(1_500L)
            repeat(3) { attempt ->
                val sent = runCatching {
                    com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                        action = "CUSTOMER_DEMAND_UPDATE",
                        payload = org.json.JSONObject()
                            .put("orderId", orderId)
                            .put("demandFare", _totalExtraChargesFare.value)
                            .put("summary", _extraChargesMap.value.filterValues { it > 0 }.entries
                                .joinToString(", ") { "${it.key} x${it.value}" })
                    )
                }.isSuccess
                if (sent) return@launch
                kotlinx.coroutines.delay(3_000L * (attempt + 1))
            }
        }
    }

    fun minusExtraCharge(type: String) {
        if (!isMeterSessionCurrent()) return
        // Three-stop is server-controlled from Private Chat only.
        if (type == "သုံးပင်ထောက်") return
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

    private val appTripStartGate = MeterTripStartGate(viewModelScope)

    fun startTracking(
        phone: String,
        type: String,
        orderId: String?,
        isDong: Boolean,
        price: Int,
        isDongFromOrder: Boolean = false,
        serviceFeeAmt: Int = 0
    ) {
        if (!canStartMeterTrip()) return

        if (!type.trim().equals("APP", ignoreCase = true)) {
            customerFixedFare = false; customerOrderFinancialScope = false; _customerAdminCommission.value = 0
            var manualCapture = ""
            appTripStartGate.request(
                authorize = {
                    require(!orderId.isNullOrBlank()) { "Manual order ID မရပါ" }
                    manualCapture = com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                        action = "ORDER_START_PRICING_GET",
                        payload = org.json.JSONObject().put("orderId", orderId)
                    ).optString("specialPricingJson")
                },
                commit = {
                    if (isMeterSessionCurrent()) startTrackingCommitted(
                        phone, type, orderId, isDong, price, isDongFromOrder, serviceFeeAmt, manualCapture
                    )
                    isMeterSessionCurrent() && _isTracking.value && _activeTrackedOrderId.value == orderId
                },
                onFailure = { error -> appContext?.let {
                    android.widget.Toast.makeText(it, error.message.orEmpty(), android.widget.Toast.LENGTH_LONG).show()
                } }
            )
            return
        }

        startAppTrip(phone, orderId, isDong, price, isDongFromOrder, serviceFeeAmt)
    }

    // The service/session meter owns the request; cancelling a UI awaiter cannot cancel it.
    fun startAppTrip(
        phone: String, orderId: String?, isDong: Boolean, price: Int,
        isDongFromOrder: Boolean = false, serviceFeeAmt: Int = 0
    ): kotlinx.coroutines.Deferred<Boolean>? {
        if (!canStartMeterTrip()) return null
        val exactOrderId = orderId?.trim().orEmpty()
        if (exactOrderId.isBlank()) {
            appContext?.let {
                android.widget.Toast.makeText(it, "App Order ID မရရှိသေးပါ။ Refresh လုပ်ပြီး ပြန်စမ်းပါ။",
                    android.widget.Toast.LENGTH_LONG).show()
            }
            return null
        }
        var verifiedOrder: RideOrder? = null
        var serverCapture = ""
        return appTripStartGate.request(
            authorize = {
                val exact = orderRepository.getOrderByIdExact(exactOrderId)
                    ?: throw IllegalStateException("Active order မရပါ")
                require(exact.id == exactOrderId && exact.acceptedBy == phone) { "Driver/order မကိုက်ညီပါ" }
                verifiedOrder = exact
                serverCapture = com.christayza.pickuptaxi.core.backend.V39BusinessApi.call(
                    action = "START_ORDER",
                    payload = org.json.JSONObject().put("orderId", exactOrderId).put("specialPriceClientVersion", 1)
                ).optString("specialPricingJson")
            },
            commit = {
                if (isMeterSessionCurrent()) {
                    val exact = verifiedOrder ?: return@request false
                    customerFixedFare = exact.customerPortalOrder && exact.isDongOrder
                    customerOrderFinancialScope = exact.customerPortalOrder
                    _customerAdminCommission.value = if (exact.customerPortalOrder) exact.adminOrderCommission.coerceIn(0, 100_000_000) else 0
                    startTrackingCommitted(phone, "APP", exactOrderId, exact.isDongOrder, exact.dongPrice,
                        isDongFromOrder, serviceFeeAmt, serverCapture)
                }
                isMeterSessionCurrent() && _isTracking.value && _activeTrackedOrderId.value == exactOrderId
            },
            onFailure = { error ->
                appContext?.let {
                    android.widget.Toast.makeText(it, "App Order ကို စမောင်းမရပါ။ ${error.message.orEmpty()}",
                        android.widget.Toast.LENGTH_LONG).show()
                }
            }
        )
    }

    private fun startTrackingCommitted(phone: String, type: String, orderId: String?, isDong: Boolean, price: Int, isDongFromOrder: Boolean = false, serviceFeeAmt: Int = 0, specialPricingJson: String = "") {
        if (!isMeterSessionCurrent() || _isTracking.value || _isFinalizing.value) return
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
        _dongPrice.value = price
        _serviceFee.value = serviceFeeAmt

        val currentSettings = _globalSettings.value
        val startedAt = System.currentTimeMillis()
        val pricing = runCatching {
            val original = if (customerFixedFare) fixedCustomerPricing(FareEngine.lockPricing(currentSettings, startedAt).extraRates)
                else FareEngine.lockPricing(currentSettings, startedAt)
            if (customerFixedFare || isDong || specialPricingJson.isBlank()) original
            else {
                val c = org.json.JSONObject(specialPricingJson)
                require(c.getInt("version") == 1)
                val effective = c.getInt("effectiveStartFare")
                val originalStart = c.getInt("originalStartFare")
                val addition = c.getInt("specialAmountKs")
                val rate = c.getInt("ratePerKm")
                val waiting = c.getInt("waitingRatePerMinute")
                require(effective in 0..100_000_000 && originalStart in 0..100_000_000 && addition in 0..100_000_000 && effective.toLong() == originalStart.toLong() + addition)
                require(rate in 0..100_000_000 && rate % 10 == 0 && waiting in 0..100_000_000)
                original.copy(startFare = effective, ratePerKm = rate, waitingRatePerMinute = waiting)
            }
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

        // Brand-new trip boundary: discard any terminal-trip events before the
        // foreground service is allowed to enqueue new tracking locations.
        LocationTracker.clearPendingMeterLocations()
        LocationTracker.resumeTripCapture()
        _isTracking.value = true
        appContext?.let {
            com.christayza.pickuptaxi.utils.DriverLifecycleForceAudio.forceArrival(
                it,
                orderId.orEmpty().ifBlank { "manual:$phone:$startedAt" }
            )
        }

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
        multiStopOrderId = ""
        multiStopActiveStop = 0
        multiStopAnchorLat = 0.0
        multiStopAnchorLng = 0.0
        multiStopDepartureInFlight = false

        lastLocation = LocationTracker.currentLocation.value?.takeIf {
            MeterGpsRules.usable(it.latitude, it.longitude, it.hasAccuracy(), it.accuracy,
                it.time, it.elapsedRealtimeNanos, System.currentTimeMillis(), SystemClock.elapsedRealtimeNanos())
        }?.let { Location(it) }
        lastLocation?.let {
            _startLatLng.value = LatLng(it.latitude, it.longitude)
            _currentRoutePath.value = listOf(LatLng(it.latitude, it.longitude)); _currentRouteSegments.value = listOf(_currentRoutePath.value)
            lastValidLocationTime = System.currentTimeMillis()
        }

        _tripStartTime.value = startedAt
        appContext?.let { TripRouteStore.reset(it, _currentRoutePath.value) }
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
        if (!isMeterSessionCurrent()) return
        // An active Private-Chat stop owns Waiting Time until backend-verified departure.
        if (multiStopActiveStop in 1..6) {
            _isWaitingTimerRunning.value = true
            return
        }
        _isWaitingTimerRunning.value = !_isWaitingTimerRunning.value
        if (_isWaitingTimerRunning.value) {
            waitReferenceLocation = lastLocation?.let { Location(it) }
        } else {
            waitReferenceLocation = null
            _showWaitingWarning.value = false
        }
        persistState(commitNow = true)
    }

    fun dismissWaitingWarning() {
        if (!isMeterSessionCurrent()) return
        _showWaitingWarning.value = false
    }

    private fun applyMultiStopChargeUnits(units: Int, unitRate: Int? = null) {
        val safeUnits = units.coerceIn(0, 2)
        unitRate?.takeIf { it >= 0 }?.let { safeRate ->
            _lockedPricing.value = _lockedPricing.value?.let { pricing ->
                pricing.copy(extraRates = pricing.extraRates.toMutableMap().apply {
                    this["သုံးပင်ထောက်"] = safeRate
                })
            }
            _lockedSettings.value = _lockedSettings.value?.copy(threeWheelStandRate = safeRate)
        }
        val next = _extraChargesMap.value.toMutableMap()
        if (safeUnits == 0) next.remove("သုံးပင်ထောက်") else next["သုံးပင်ထောက်"] = safeUnits
        _extraChargesMap.value = next
        recalculateFare()
        persistState(commitNow = true)
    }

    fun beginMultiStopWaiting(orderId: String, stopNumber: Int, lat: Double, lng: Double, unitRate: Int) {
        if (!isMeterSessionCurrent()) return
        if (!_isTracking.value || _trackingType.value != "APP") return
        if (_isDongOrder.value || _activeTrackedOrderId.value.orEmpty() != orderId) return
        if (stopNumber !in 1..6 || !lat.isFinite() || !lng.isFinite()) return
        invalidateMultiStopDeparture()
        multiStopOrderId = orderId
        multiStopActiveStop = stopNumber
        multiStopAnchorLat = lat
        multiStopAnchorLng = lng
        multiStopDepartureInFlight = false
        waitReferenceLocation = Location("multi-stop").apply { latitude = lat; longitude = lng }
        _isWaitingTimerRunning.value = true
        _showWaitingWarning.value = false
        applyMultiStopChargeUnits(_extraChargesMap.value["သုံးပင်ထောက်"] ?: 0, unitRate)
        persistState(commitNow = true)
    }

    fun syncMultiStopOrder(order: RideOrder) {
        if (!isMeterSessionCurrent()) return
        if (!_isTracking.value || _trackingType.value != "APP") return
        if (_activeTrackedOrderId.value.orEmpty() != order.id || _isDongOrder.value) return
        if (order.multiStopRevision != 1) {
            applyMultiStopChargeUnits(0)
            return
        }
        applyMultiStopChargeUnits(order.multiStopChargeUnits, order.multiStopUnitRate.coerceAtLeast(0))
        val active = order.multiStopActiveStop
        if (active in 1..6 && order.multiStopAnchorLat != 0.0 && order.multiStopAnchorLng != 0.0) {
            if (multiStopOrderId != order.id || multiStopActiveStop != active ||
                multiStopAnchorLat != order.multiStopAnchorLat || multiStopAnchorLng != order.multiStopAnchorLng) {
                invalidateMultiStopDeparture()
            }
            multiStopOrderId = order.id
            multiStopActiveStop = active
            multiStopAnchorLat = order.multiStopAnchorLat
            multiStopAnchorLng = order.multiStopAnchorLng
            waitReferenceLocation = Location("multi-stop").apply {
                latitude = order.multiStopAnchorLat
                longitude = order.multiStopAnchorLng
            }
            _isWaitingTimerRunning.value = true
            _showWaitingWarning.value = false
        } else if (multiStopOrderId == order.id && multiStopActiveStop in 1..6) {
            multiStopActiveStop = 0
            multiStopAnchorLat = 0.0
            multiStopAnchorLng = 0.0
            multiStopDepartureInFlight = false
            waitReferenceLocation = null
            _isWaitingTimerRunning.value = false
            _showWaitingWarning.value = false
        }
        persistState(commitNow = true)
    }

    fun completeMultiStopDepartureFromButton(orderId: String, chargeUnits: Int, unitRate: Int) {
        if (!isMeterSessionCurrent()) return
        if (orderId.isBlank()) return
        if (multiStopOrderId.isNotBlank() && multiStopOrderId != orderId) return
        applyMultiStopChargeUnits(chargeUnits.coerceIn(0, 2), unitRate.coerceAtLeast(0))
        invalidateMultiStopDeparture()
        multiStopOrderId = orderId
        multiStopActiveStop = 0
        multiStopAnchorLat = 0.0
        multiStopAnchorLng = 0.0
        multiStopDepartureInFlight = false
        waitReferenceLocation = null
        _isWaitingTimerRunning.value = false
        _showWaitingWarning.value = false
        persistState(commitNow = true)
    }

    private fun maybeCompleteMultiStopDeparture(loc: Location) {
        if (multiStopActiveStop !in 1..6 || multiStopOrderId.isBlank() || multiStopDepartureInFlight) return
        val anchor = Location("multi-stop").apply {
            latitude = multiStopAnchorLat
            longitude = multiStopAnchorLng
        }
        if (anchor.distanceTo(loc) < 100f) return
        multiStopDepartureInFlight = true
        val orderId = multiStopOrderId
        val requestGeneration = ++multiStopDepartureGeneration
        val stop = multiStopActiveStop
        val tripStartedAt = _tripStartTime.value
        val anchorLat = multiStopAnchorLat
        val anchorLng = multiStopAnchorLng
        fun requestStillCurrent(): Boolean = requestGeneration == multiStopDepartureGeneration && isMeterSessionCurrent() && _isTracking.value &&
            !_isFinalizing.value && _tripStartTime.value == tripStartedAt &&
            multiStopOrderId == orderId && multiStopActiveStop == stop &&
            multiStopAnchorLat == anchorLat && multiStopAnchorLng == anchorLng
        viewModelScope.launch(Dispatchers.IO + com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            runCatching {
                V39BusinessApi.call(
                    action = "MULTI_STOP_DEPART",
                    payload = JSONObject()
                        .put("orderId", orderId)
                        .put("latitude", loc.latitude)
                        .put("longitude", loc.longitude)
                        .put("accuracyMeters", if (loc.hasAccuracy()) loc.accuracy.toDouble() else 9999.0)
                )
            }.onSuccess { result ->
                withContext(Dispatchers.Main) {
                    if (!requestStillCurrent()) return@withContext
                    val units = result.optInt("chargeUnits", 0).coerceIn(0, 2)
                    val rate = result.optInt("unitRate", 0).coerceAtLeast(0)
                    applyMultiStopChargeUnits(units, rate)
                    multiStopActiveStop = 0
                    multiStopAnchorLat = 0.0
                    multiStopAnchorLng = 0.0
                    multiStopDepartureInFlight = false
                    waitReferenceLocation = null
                    _isWaitingTimerRunning.value = false
                    _showWaitingWarning.value = false
                    persistState(commitNow = true)
                }
            }.onFailure {
                withContext(Dispatchers.Main) { if (requestStillCurrent()) multiStopDepartureInFlight = false }
            }
        }
    }

    private fun startWaitingTimer() {
        waitingJob?.cancel()
        waitingJob = viewModelScope.launch(Dispatchers.Main + com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            var lastServiceRetryAt = 0L
            while (_isTracking.value && isMeterSessionCurrent()) {
                if (_isWaitingTimerRunning.value) {
                    _accumulatedWaitSeconds.value += 1
                    recalculateFare()
                }
                val now = SystemClock.elapsedRealtime()
                if (!MeterRuntime.serviceAlive && now - lastServiceRetryAt >= 30_000L) {
                    lastServiceRetryAt = now
                    appContext?.let { startAppRunningServiceSafely(it) }
                }
                delay(1000)
            }
        }
    }

    private fun appendRoutePoint(point: LatLng, breakBefore: Boolean = false) {
        _currentRouteSegments.value = RouteSegmentPolicy.append(_currentRouteSegments.value, point, breakBefore, MAX_ROUTE_POINTS)
        val current = _currentRoutePath.value
        _currentRoutePath.value = if (current.size < MAX_ROUTE_POINTS) {
            current + point
        } else {
            current.filterIndexed { index, _ -> index % 2 == 0 } + point
        }
    }

    // The foreground service is the only GPS writer.
    private var lastMeterHealthLogAt = 0L
    private fun logMeterHealth(reason: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastMeterHealthLogAt < 30_000L) return
        lastMeterHealthLogAt = now
        Log.i("MeterViewModel", "CALLMETAXI_KM_V2 reason=$reason km=${_trackingDistance.value} waiting=${_isWaitingTimerRunning.value}")
    }

    fun processLocationUpdate(loc: Location) {
        if (!isMeterSessionCurrent() || !_isTracking.value || _isFinalizing.value ||
            LocationTracker.isTripCapturePaused()) return
        if (!MeterGpsRules.usable(loc.latitude, loc.longitude, loc.hasAccuracy(), loc.accuracy,
                loc.time, loc.elapsedRealtimeNanos, System.currentTimeMillis(), SystemClock.elapsedRealtimeNanos())) {
            logMeterHealth("fix_rejected")
            return
        }
        val last = lastLocation
        if (last == null) {
            // A recovered route has no fix timing. Seed from a real fix, never bill its gap.
            lastLocation = Location(loc)
            lastValidLocationTime = loc.time
            val point = LatLng(loc.latitude, loc.longitude)
            appendRoutePoint(point, breakBefore = true)
            if (_startLatLng.value == null) _startLatLng.value = point
            if (_isWaitingTimerRunning.value && multiStopActiveStop !in 1..6 && waitReferenceLocation == null) {
                waitReferenceLocation = Location(loc)
                persistState(commitNow = true)
            }
            logMeterHealth("anchor_seeded")
            return
        }
        val movedMeters = last.distanceTo(loc).toDouble()
        val decision = MeterGpsRules.segment(movedMeters, last.accuracy, loc.accuracy,
            last.elapsedRealtimeNanos, loc.elapsedRealtimeNanos, last.time, loc.time)
        when (decision) {
            MeterGpsRules.IGNORE, MeterGpsRules.NOISE -> {
                logMeterHealth(if (decision == MeterGpsRules.IGNORE) "old_or_duplicate" else "noise")
                return
            }
            MeterGpsRules.REBASE -> {
                lastLocation = Location(loc)
                lastValidLocationTime = loc.time
                appendRoutePoint(LatLng(loc.latitude, loc.longitude), breakBefore = true)
                logMeterHealth("gap_or_jump_rebased_no_charge")
                return
            }
        }
        appendRoutePoint(LatLng(loc.latitude, loc.longitude), breakBefore = RouteSegmentPolicy.hasFixGap(last.elapsedRealtimeNanos, loc.elapsedRealtimeNanos, last.time, loc.time))
        val multiStopOwnsWaiting = multiStopActiveStop in 1..6
        val originMeters = waitReferenceLocation?.distanceTo(loc)?.toDouble() ?: Double.NaN
        if (_isWaitingTimerRunning.value && !multiStopOwnsWaiting && waitReferenceLocation == null) {
            waitReferenceLocation = Location(loc)
            persistState(commitNow = true)
        } else if (MeterGpsRules.resumeWaiting(_isWaitingTimerRunning.value, multiStopOwnsWaiting, originMeters, decision)) {
            _isWaitingTimerRunning.value = false
            waitReferenceLocation = null
            _showWaitingWarning.value = true
            persistState(commitNow = true)
            Log.i("MeterViewModel", "CALLMETAXI_WAITING_AUTO_RESUME_DISTANCE_V2")
        }
        // Backend departure is evaluated only after a plausible ordered segment.
        maybeCompleteMultiStopDeparture(loc)
        if (!_isWaitingTimerRunning.value) {
            val newDist = _trackingDistance.value + movedMeters / 1000.0
            _trackingDistance.value = newDist
            recalculateFare()
            SharedTrackingData.distance = newDist
            if (newDist >= 0.1 && !distanceOver100mLogged && _trackingType.value == "APP") {
                distanceOver100mLogged = true
                _activeTrackedOrderId.value?.let { orderId ->
                    viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
                        if (isMeterSessionCurrent()) orderRepository.markOrderDistanceOver100(orderId)
                    }
                }
            }
        }
        lastLocation = Location(loc)
        lastValidLocationTime = loc.time
        logMeterHealth(if (_isWaitingTimerRunning.value) "waiting" else "counted")
    }

    private fun recalculateFare() {
        if (!isMeterSessionCurrent()) return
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
        persistState()
    }

    fun refreshCustomerFareMode(orderId: String) {
        viewModelScope.launch(com.taxi.core.core.concurrency.AppCoroutineScopes.guard) {
            try { orderRepository.getOrderByIdExact(orderId)?.let { syncCustomerFareMode(it) } }
            catch (cancelled: kotlinx.coroutines.CancellationException) { throw cancelled }
            catch (_: Exception) { /* Realtime/recovery reconciliation will retry without resetting GPS. */ }
        }
    }

    // Never restart GPS or the trip clock here.
    fun syncCustomerFareMode(order: RideOrder) {
        if (!isMeterSessionCurrent() || !_isTracking.value || _isFinalizing.value ||
            !order.customerPortalOrder || order.id != _activeTrackedOrderId.value ||
            order.acceptedBy != meterSession?.phone || order.isDongOrder || !_isDongOrder.value) return
        val capture = runCatching {
            val c = JSONObject(order.specialPricingJson)
            require(c.getInt("version") == 1 && c.getString("type") == "CUSTOMER")
            require(c.getJSONObject("customerMeterConversionV1").getString("requestId").isNotBlank())
            val start = c.getInt("effectiveStartFare"); val rate = c.getInt("ratePerKm")
            val wait = c.getInt("waitingRatePerMinute")
            require(start in 0..100_000_000 && rate in 1..100_000_000 && rate % 10 == 0 && wait in 0..100_000_000)
            require(start.toLong() == c.getInt("originalStartFare").toLong() + c.getInt("specialAmountKs"))
            val original = _lockedPricing.value ?: error("Original trip pricing missing")
            val retainedSettings = _lockedSettings.value ?: error("Original trip settings missing")
            val retainedExtras = FareEngine.lockPricing(retainedSettings, _tripStartTime.value).extraRates
            original.copy(startFare = start, ratePerKm = rate, waitingRatePerMinute = wait, extraRates = retainedExtras)
        }.getOrElse {
            appContext?.let { context -> android.widget.Toast.makeText(context,
                "Meter စျေးနှုန်း ပြန်ယူမရပါ။ ခရီးကိုပြန်မစပါနှင့်။", android.widget.Toast.LENGTH_LONG).show() }
            return
        }
        _lockedPricing.value = capture
        _lockedSettings.value = (_lockedSettings.value ?: _globalSettings.value).copy(
            perKmRate = capture.ratePerKm, extraChargeStart = capture.startFare,
            waitingRatePerMin = capture.waitingRatePerMinute, customSlots = emptyList())
        customerFixedFare = false
        _isDongOrder.value = false
        _dongPrice.value = 0
        recalculateFare()
        persistState(commitNow = true)
    }

    fun stopTracking(context: Context?, profile: DriverProfile?, account: UserAccount?, completedOrder: RideOrder?) {
        completedOrder?.let { syncCustomerFareMode(it) }
        if (!isMeterSessionCurrent()) return
        // Fail closed with a visible reason instead of silently ignoring Finish.
        fun showSecureFinishError(message: String) {
            (context ?: appContext)?.let { finishContext ->
                android.widget.Toast.makeText(
                    finishContext,
                    message,
                    android.widget.Toast.LENGTH_LONG
                ).show()
            }
        }

        // Narrow recovery: APP + exact order id + original trip start only.
        // Exact server RideOrder reload/backend settlement remain authoritative.
        val serverBackedFinishRecovery =
            !_isTracking.value &&
                _trackingType.value == "APP" &&
                _activeTrackedOrderId.value.orEmpty().trim().isNotEmpty() &&
                _tripStartTime.value > 0L
        if (!_isTracking.value && !serverBackedFinishRecovery) {
            android.util.Log.w(
                "MeterViewModel",
                "CALLMETAXI_FINISH_SECURE_BOUNDARY_V1 rejected=not_tracking"
            )
            showSecureFinishError(
                "Active Trip state မပြည့်စုံပါ။ Refresh လုပ်ပြီး ထပ်နှိပ်ပါ။"
            )
            return
        }
        if (serverBackedFinishRecovery) {
            android.util.Log.w(
                "MeterViewModel",
                "CALLMETAXI_END_TRIP_RECOVERY_V1 local_tracking_flag=false; exact_server_validation_required"
            )
        }
        if (_isFinalizing.value) {
            android.util.Log.i(
                "MeterViewModel",
                "CALLMETAXI_FINISH_SECURE_BOUNDARY_V1 rejected=already_finalizing"
            )
            showSecureFinishError(
                "ခရီးစဉ်ပြီးဆုံးမှု လုပ်ဆောင်နေပြီးသားပါ။ ထပ်မနှိပ်ဘဲ ခဏစောင့်ပါ။"
            )
            return
        }

        fun showFinishError(message: String) {
            context?.let {
                android.widget.Toast.makeText(it, message, android.widget.Toast.LENGTH_LONG).show()
            }
        }

        val activeOrderIdAtFinish = _activeTrackedOrderId.value.orEmpty().trim()

        // Secure Finish prerequisites: never fabricate authoritative trip/order facts.
        if (multiStopActiveStop in 1..6) {
            android.util.Log.w(
                "MeterViewModel",
                "CALLMETAXI_FINISH_SECURE_BOUNDARY_V1 rejected=multistop_active stop=$multiStopActiveStop"
            )
            showSecureFinishError(
                "လက်ရှိ ၃ ပင်ထောက် စောင့်ဆိုင်းမှုကို အရင် ထွက်ခွာမည် လုပ်ပြီးမှ ခရီးစဉ်ပြီးဆုံးပါ။"
            )
            return
        }
        if (profile == null) {
            android.util.Log.w(
                "MeterViewModel",
                "CALLMETAXI_FINISH_SECURE_BOUNDARY_V1 rejected=profile_missing"
            )
            showSecureFinishError(
                "Driver profile မရရှိသေးပါ။ Refresh လုပ်ပြီး Active Trip ကိုပြန်ဖွင့်ပါ။"
            )
            return
        }
        val secureDriverId = account?.userId.orEmpty().trim()
        if (secureDriverId.isEmpty()) {
            android.util.Log.w(
                "MeterViewModel",
                "CALLMETAXI_FINISH_SECURE_BOUNDARY_V1 rejected=driver_account_missing"
            )
            showSecureFinishError(
                "Driver account မပြည့်စုံသေးပါ။ Login/Refresh ပြန်လုပ်ပြီး ထပ်နှိပ်ပါ။"
            )
            return
        }
        if (_trackingType.value == "APP" && activeOrderIdAtFinish.isEmpty()) {
            android.util.Log.e(
                "MeterViewModel",
                "CALLMETAXI_FINISH_SECURE_BOUNDARY_V1 rejected=active_order_id_missing"
            )
            showSecureFinishError(
                "Active App Order ID မရှိပါ။ Data ကိုမခန့်မှန်းဘဲ Refresh လုပ်ပြီး ထပ်နှိပ်ပါ။"
            )
            return
        }
        val secureTripStartTime = _tripStartTime.value
        if (secureTripStartTime <= 0L) {
            android.util.Log.e(
                "MeterViewModel",
                "CALLMETAXI_FINISH_SECURE_BOUNDARY_V1 rejected=trip_start_missing order=$activeOrderIdAtFinish"
            )
            showSecureFinishError(
                "Trip Start အချိန်မပြည့်စုံပါ။ လက်ရှိအချိန်ကို အစားမထိုးဘဲ Trip state ကိုပြန်စစ်ပါ။"
            )
            return
        }

        // Reconcile DERIVED fare state from the original trip-time authority only.
        // Never use current settings/current time to make a corrupt trip appear valid.
        val secureFinishPricing = _lockedPricing.value
            ?: _lockedSettings.value?.let { lockedSettings ->
                FareEngine.lockPricing(lockedSettings, secureTripStartTime)
            }
        if (secureFinishPricing == null) {
            android.util.Log.e(
                "MeterViewModel",
                "CALLMETAXI_FINISH_SECURE_BOUNDARY_V1 rejected=locked_pricing_missing order=$activeOrderIdAtFinish"
            )
            showSecureFinishError(
                "Trip စတင်ချိန် Price Snapshot မပြည့်စုံပါ။ Current Price ကို အစားမထိုးပါ။"
            )
            return
        }

        val secureFinishBreakdown = runCatching {
            FareEngine.calculate(
                distanceKm = _trackingDistance.value,
                waitingSeconds = _accumulatedWaitSeconds.value,
                // A fixed Customer trip keeps its demands too (was dropped here,
                // so Finish failed with "Extra charge total changed during finalization").
                extraCounts = _extraChargesMap.value,
                pricing = secureFinishPricing
            )
        }.getOrElse { error ->
            android.util.Log.e(
                "MeterViewModel",
                "CALLMETAXI_FINISH_SECURE_BOUNDARY_V1 rejected=fare_reconcile_failed order=$activeOrderIdAtFinish",
                error
            )
            showSecureFinishError(
                "ခရီးစဉ်ကျသင့်ငွေ ပြန်လည်စစ်ဆေးမရပါ။ Trip data ကိုမပြောင်းဘဲ ထပ်စစ်ရန်လိုပါသည်။"
            )
            return
        }

        _lockedPricing.value = secureFinishPricing
        _accumulatedWaitingFare.value = secureFinishBreakdown.waitingFare
        _totalExtraChargesFare.value = secureFinishBreakdown.extraFare
        _trackingFare.value = if (_isDongOrder.value) {
            safeFareTotal(_dongPrice.value, secureFinishBreakdown.extraFare)
        } else {
            secureFinishBreakdown.meterSubtotal
        }
        SharedTrackingData.fare = _trackingFare.value
        persistState(commitNow = true)

        if (_trackingFare.value <= 0) {
            android.util.Log.e(
                "MeterViewModel",
                "CALLMETAXI_FINISH_SECURE_BOUNDARY_V1 rejected=fare_non_positive order=$activeOrderIdAtFinish"
            )
            showSecureFinishError(
                "ခရီးစဉ်ကျသင့်ငွေ မပြည့်စုံသေးပါ။ GPS/Trip Price Snapshot ကိုစစ်ပြီး ထပ်နှိပ်ပါ။"
            )
            return
        }

        android.util.Log.i(
            "MeterViewModel",
            "CALLMETAXI_FINISH_SECURE_BOUNDARY_V1 ready " +
                "order=$activeOrderIdAtFinish " +
                "type=${_trackingType.value} " +
                "fare=${_trackingFare.value} " +
                "distance=${_trackingDistance.value} " +
                "wait=${_accumulatedWaitSeconds.value} " +
                "extras=${_extraChargesMap.value.size}"
        )

        // Service callback and Finish both run on Main.
        LocationTracker.pauseTripCapture()
        invalidateMultiStopDeparture()

        _isFinalizing.value = true
        val waitingWasRunning = _isWaitingTimerRunning.value
        _isWaitingTimerRunning.value = false
        waitingJob?.cancel()

        val persistedRouteSnapshotAtFinish =
            (context ?: appContext)?.applicationContext?.let { finishContext ->
                runCatching { TripRouteStore.load(finishContext) }
                    .onFailure {
                        Log.e(
                            "MeterViewModel",
                            "CALLMETAXI_FINISH_ROUTE_SNAPSHOT_FAILED",
                            it
                        )
                    }
                    .getOrDefault(emptyList())
            }.orEmpty()

        Log.i(
            "MeterViewModel",
            "CALLMETAXI_FINISH_ROUTE_FREEZE_V1 " +
                "drained=0 synchronous=true " +
                "local=${persistedRouteSnapshotAtFinish.size} " +
                "memory=${_currentRoutePath.value.size}"
        )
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
            persistedRouteAtFinish = persistedRouteSnapshotAtFinish,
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
                    orderRepository.getOrderByIdExact(activeOrderIdAtFinish)
                        ?: throw IllegalStateException(
                            "Active App order could not be reloaded from server"
                        )
                } else {
                    completedOrder
                        ?: activeOrderIdAtFinish.takeIf { it.isNotBlank() }?.let { manualId ->
                            com.christayza.pickuptaxi.repository.ManualActiveTripCoordinator.cached(manualId)
                                ?: runCatching { orderRepository.getOrderByIdExact(manualId) }.getOrNull()
                        }
                }
            }.getOrElse { error ->
                if (error is kotlinx.coroutines.CancellationException) throw error
                if (!isMeterSessionCurrent()) return@launch
                LocationTracker.resumeTripCapture()
                _isFinalizing.value = false
                _isWaitingTimerRunning.value = waitingWasRunning
                startWaitingTimer()
                persistState()
                showFinishError(
                    "ခရီးစဉ် Order state မပြည့်စုံသေးပါ။ Refresh/Network စစ်ပြီး ထပ်နှိပ်ပါ။ ${error.message.orEmpty()}"
                )
                return@launch
            }

            if (!isMeterSessionCurrent()) return@launch
            if (resolvedOrder?.customerPortalOrder == true && resolvedOrder.isDongOrder != snapshot.isDongOrder) {
                // An approval may have committed while completion was already opening.
                LocationTracker.resumeTripCapture()
                _isFinalizing.value = false
                _isWaitingTimerRunning.value = waitingWasRunning
                syncCustomerFareMode(resolvedOrder)
                startWaitingTimer()
                persistState(commitNow = true)
                showFinishError("ခရီးစျေးနှုန်းအမျိုးအစား ပြန်ညှိပြီးပါပြီ။ စုစုပေါင်းကိုစစ်ပြီး ပြီးဆုံးရန်အတည်ပြုပါ။")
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
                    if (isMeterSessionCurrent()) _tripReceiptData.value = preview
                },
                onComplete = { result ->
                    if (isMeterSessionCurrent()) result.onSuccess { record ->
                        _tripReceiptData.value = record
                        completeLocalStop(context)
                    }.onFailure { error ->
                        LocationTracker.resumeTripCapture()
                        _tripReceiptData.value = null
                        _isFinalizing.value = false
                        _isWaitingTimerRunning.value = waitingWasRunning
                        startWaitingTimer()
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
    
    }

    private fun completeLocalStop(context: Context?) {
        customerFixedFare = false; customerOrderFinancialScope = false; _customerAdminCommission.value = 0
        _isTracking.value = false
        _isFinalizing.value = false
        SharedTrackingData.isTracking = false
        (context ?: appContext)?.let { stopAppRunningServiceSafely(it) }
        _startLatLng.value = null
        _currentRoutePath.value = emptyList(); _currentRouteSegments.value = emptyList()
        lastLocation = null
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
        if (!isMeterSessionCurrent()) return
        _isTracking.value = false
        waitingJob?.cancel()
        SharedTrackingData.isTracking = false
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

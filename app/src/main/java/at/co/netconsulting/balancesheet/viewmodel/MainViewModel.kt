package at.co.netconsulting.balancesheet.viewmodel

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import at.co.netconsulting.balancesheet.data.IncomeExpense
import at.co.netconsulting.balancesheet.PersonalFoodSummary
import at.co.netconsulting.balancesheet.Summary
import at.co.netconsulting.balancesheet.data.MainUiState
import at.co.netconsulting.balancesheet.enums.ExportTo
import at.co.netconsulting.balancesheet.enums.Location
import at.co.netconsulting.balancesheet.enums.Position
import at.co.netconsulting.balancesheet.network.BalanceSheetRepository
import at.co.netconsulting.balancesheet.location.LocationService
import at.co.netconsulting.balancesheet.currency.CurrencyConversionService
import at.co.netconsulting.balancesheet.sync.OfflineSyncScheduler
import at.co.netconsulting.balancesheet.sync.PendingWriteStore
import at.co.netconsulting.general.StaticFields
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import at.co.netconsulting.balancesheet.widget.BalanceSheetWidget
import androidx.glance.appwidget.updateAll
import okhttp3.OkHttpClient
import okhttp3.Request
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.concurrent.TimeUnit

class MainViewModel(
    private val repository: BalanceSheetRepository,
    private val defaultReserve: String,
    private val context: Context,
    private val sharedPrefs: SharedPreferences,
    private val openCageApiKey: String,
    private val exchangeRateApiKey: String
) : ViewModel() {

    private val _uiState = MutableStateFlow(MainUiState())
    val uiState: StateFlow<MainUiState> = _uiState.asStateFlow()

    private val locationService = LocationService(context, openCageApiKey)
    private val currencyService = CurrencyConversionService(exchangeRateApiKey)
    private val pendingWriteStore = PendingWriteStore(context)

    // Using getter/setter pattern to avoid JVM signature clash with updatePersons
    private val _personsList = mutableStateOf(listOf<String>())
    val personsList: List<String> get() = _personsList.value

    private val defaultCurrency get() = sharedPrefs.getString(StaticFields.SP_DEFAULT_CURRENCY, "EUR")?.takeIf { it.isNotEmpty() } ?: "EUR"

    init {
        val initialPendingOperationCount = pendingWriteStore.pendingCount()

        // Set current date in the input field
        val currentDate = LocalDate.now().format(DateTimeFormatter.ofPattern("dd/MM/yyyy"))

        // Load default settings for position and location
        loadDefaultSettings()

        // Initialize available positions and locations
        val initialLocations = getAllLocations()
        val initialPositions = Position.values().toList()

        // Validate that the selected position is valid for the current location
        val validPosition = if (initialPositions.contains(_uiState.value.selectedPosition)) {
            _uiState.value.selectedPosition
        } else {
            initialPositions.firstOrNull() ?: Position.essen
        }

        _uiState.update { it.copy(
            inputDate = currentDate,
            availablePositions = initialPositions,
            availableLocations = initialLocations,
            selectedPosition = validPosition,
            defaultCurrencyDisplay = defaultCurrency,
            pendingOperationCount = initialPendingOperationCount
        ) }

        if (initialPendingOperationCount > 0) {
            schedulePendingWrites()
        }

        viewModelScope.launch {
            pendingWriteStore.observePendingCount().collect { pendingCount ->
                val previousCount = _uiState.value.pendingOperationCount
                _uiState.update { it.copy(pendingOperationCount = pendingCount) }
                if (previousCount > 0 && pendingCount == 0) {
                    refreshData()
                }
            }
        }

        refreshData()
        detectCurrentLocation()
    }

    private fun loadDefaultSettings() {
        val defaultPosition = sharedPrefs.getString(StaticFields.SP_DEFAULT_POSITION, "") ?: ""
        val defaultLocation = sharedPrefs.getString(StaticFields.SP_DEFAULT_LOCATION, "") ?: ""

        // Apply default position if it exists and is valid
        if (defaultPosition.isNotEmpty()) {
            try {
                val positionEnum = Position.valueOf(defaultPosition)
                _uiState.update { it.copy(
                    selectedPosition = positionEnum,
                    selectedPositionString = defaultPosition
                )}
            } catch (e: IllegalArgumentException) {
                // Handle custom position
                _uiState.update { it.copy(
                    selectedPosition = Position.essen,
                    selectedPositionString = defaultPosition
                )}
            }
        } else {
            // Set initial string value to match enum
            _uiState.update { it.copy(selectedPositionString = it.selectedPosition.displayName) }
        }

        // Apply default location if it exists and is valid
        if (defaultLocation.isNotEmpty()) {
            try {
                val locationEnum = Location.valueOf(defaultLocation)
                _uiState.update { it.copy(
                    selectedLocation = locationEnum,
                    selectedLocationString = defaultLocation
                )}
            } catch (e: IllegalArgumentException) {
                // Handle custom location
                _uiState.update { it.copy(
                    selectedLocation = Location.Hollgasse_1_1,
                    selectedLocationString = defaultLocation
                )}
            }
        } else {
            // Set initial string value to match enum
            _uiState.update { it.copy(selectedLocationString = it.selectedLocation.displayName) }
        }
    }

    fun reloadDefaultSettings() {
        println("DEBUG MainVM.reloadDefaultSettings(): Called")
        loadDefaultSettings()

        // Add a small delay to ensure SharedPreferences are fully persisted
        Thread.sleep(50)

        // Force UI refresh to update dropdowns with new custom values
        val newPositions = getAllPositions()
        val newLocations = getAllLocations()
        val newTrigger = System.currentTimeMillis()

        println("DEBUG MainVM.reloadDefaultSettings(): About to update UI state")
        println("DEBUG MainVM.reloadDefaultSettings(): New positions: $newPositions")
        println("DEBUG MainVM.reloadDefaultSettings(): New trigger: $newTrigger")

        // Get current selected values to check if they are still valid
        val currentSelectedPosition = getCurrentPositionValue()
        val currentSelectedLocation = getCurrentLocationValue()

        println("DEBUG MainVM.reloadDefaultSettings(): Current selected position: '$currentSelectedPosition'")
        println("DEBUG MainVM.reloadDefaultSettings(): Current selected location: '$currentSelectedLocation'")

        // Check if current selections are still valid, if not, reset to defaults
        val currentPosition = _uiState.value.selectedPosition
        val validPosition = if (newPositions.contains(currentPosition)) {
            currentPosition
        } else if (newPositions.isNotEmpty()) {
            newPositions.first()
        } else {
            Position.essen
        }

        val validLocation = if (newLocations.contains(currentSelectedLocation)) {
            currentSelectedLocation
        } else if (newLocations.isNotEmpty()) {
            newLocations.first()
        } else {
            Location.Hollgasse_1_1.displayName
        }

        println("DEBUG MainVM.reloadDefaultSettings(): Using valid position: '$validPosition'")
        println("DEBUG MainVM.reloadDefaultSettings(): Using valid location: '$validLocation'")

        _uiState.update { it.copy(
            customDataRefreshTrigger = newTrigger,
            availablePositions = newPositions,
            availableLocations = newLocations,
            selectedPosition = validPosition,
            selectedLocationString = validLocation,
            defaultCurrencyDisplay = defaultCurrency
        )}
        println("DEBUG MainVM.reloadDefaultSettings(): UI state updated")
    }

    fun updatePersons(newPersons: List<String>) {
        _personsList.value = newPersons
        if (newPersons.isNotEmpty() && _uiState.value.selectedPerson.isEmpty()) {
            _uiState.update { it.copy(selectedPerson = newPersons.first()) }
        }
    }

    private fun detectCurrentLocation() {
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(isLocationDetecting = true) }

                val location = locationService.getCurrentLocation()
                if (location != null) {
                    val (latitude, longitude) = location
                    val countryCurrency = locationService.getCountryCurrencyFromLocation(latitude, longitude)
                    if (countryCurrency != null) {
                        val (country, localCurrency) = countryCurrency

                        // Fetch and cache the exchange rate if currencies differ
                        var cachedRate = 0.0
                        if (localCurrency.isNotEmpty() && localCurrency != defaultCurrency) {
                            val rate = currencyService.getExchangeRate(localCurrency, defaultCurrency)
                            if (rate != null) {
                                cachedRate = rate
                            }
                        }

                        _uiState.update { it.copy(
                            currentCountry = country,
                            currentCurrency = localCurrency,
                            cachedExchangeRate = cachedRate,
                            isLocationDetecting = false
                        ) }
                        return@launch
                    }
                }
                _uiState.update { it.copy(isLocationDetecting = false) }
            } catch (e: Exception) {
                _uiState.update { it.copy(isLocationDetecting = false) }
            }
        }
    }

    private fun updateLivePreview() {
        val state = _uiState.value
        if (state.skipCurrencyConversion || state.cachedExchangeRate <= 0.0 || state.currentCurrency == state.defaultCurrencyDisplay) {
            _uiState.update { it.copy(livePreviewAmount = 0.0) }
            return
        }

        val income = state.inputIncome.toDoubleOrNull() ?: 0.0
        val expense = state.inputExpense.toDoubleOrNull() ?: 0.0
        val amount = if (income > 0) income else expense
        val isIncome = income > 0

        _uiState.update { it.copy(
            livePreviewAmount = if (amount > 0) amount * state.cachedExchangeRate else 0.0,
            livePreviewIsIncome = isIncome
        ) }
    }

    fun refreshData() {
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(isLoading = true) }

                val totalIncome = repository.getTotalIncome()
                val totalExpense = repository.getTotalExpense()
                val totalSavings = repository.getTotalSavings()
                val totalFood = repository.getTotalFood()
                val averageFoodPerDay = repository.getAverageFoodPerDay()
                val reservedFoodPerDay = repository.getReservedFoodPerDay()
                val totalYearFood = repository.getTotalYearFood()
                val totalYearIncome = repository.getTotalYearIncome()

                val summary = Summary(
                    totalIncome = totalIncome,
                    totalExpense = totalExpense,
                    totalSavings = totalSavings,
                    totalFood = totalFood,
                    averageFoodPerDay = averageFoodPerDay,
                    reservedFoodPerDay = reservedFoodPerDay,
                    totalYearFood = totalYearFood,
                    totalYearIncome = totalYearIncome
                )

                val entries = repository.getAllEntries()

                // Get recent entries (last 10, sorted by date descending)
                val recentEntries = entries
                    .sortedByDescending { it.orderdate }
                    .take(10)

                val personalSummaries = personsList.map { person ->
                    val budget = repository.getPersonFoodSummary(person, defaultReserve)
                    val foodIncome = entries
                        .filter { it.who == person && it.position == Position.essen && it.income > 0 }
                        .sumOf { it.income }
                    PersonalFoodSummary(person, budget + foodIncome)
                }

                _uiState.update { it.copy(
                    summary = summary,
                    entries = entries,
                    recentEntries = recentEntries,
                    personalFoodSummaries = personalSummaries,
                    isLoading = false,
                    errorMessage = null,
                    showRetryButton = false
                )}

                // Update home screen widget
                try {
                    BalanceSheetWidget().updateAll(context)
                } catch (_: Exception) { }
            } catch (e: Exception) {
                val isNetworkError = e.message?.contains("Unable to connect") == true ||
                                   e.message?.contains("Network error") == true ||
                                   e.message?.contains("Unable to resolve host") == true

                _uiState.update { it.copy(
                    isLoading = false,
                    errorMessage = e.message ?: "Failed to load data: ${e.localizedMessage}",
                    showRetryButton = isNetworkError
                )}
            }
        }
    }

    fun onIncomeChanged(value: String) {
        _uiState.update { it.copy(inputIncome = value) }
        validateInputs()
        updateLivePreview()
    }

    fun onExpenseChanged(value: String) {
        _uiState.update { it.copy(inputExpense = value) }
        validateInputs()
        updateLivePreview()
    }

    fun onDateChanged(value: String) {
        _uiState.update { it.copy(inputDate = value) }
    }

    fun onPersonChanged(value: String) {
        _uiState.update { it.copy(selectedPerson = value) }
    }

    fun onPositionChanged(value: Position) {
        _uiState.update { it.copy(selectedPosition = value) }
    }

    fun onLocationChanged(value: Location) {
        _uiState.update { it.copy(selectedLocation = value) }
    }

    fun onCommentChanged(value: String) {
        _uiState.update { it.copy(inputComment = value) }
    }

    fun onTaxableChanged(value: Boolean) {
        _uiState.update { it.copy(inputTaxable = value) }
    }

    fun onExportToChanged(value: ExportTo) {
        _uiState.update { it.copy(inputExportTo = value) }
    }

    fun onInfoOnlyChanged(value: Boolean) {
        _uiState.update { it.copy(inputInfoOnly = value) }
    }

    fun onSkipCurrencyConversionChanged(value: Boolean) {
        _uiState.update { it.copy(skipCurrencyConversion = value) }
        updateLivePreview()
    }

    private fun validateInputs() {
        val state = _uiState.value
        val income = state.inputIncome.toDoubleOrNull() ?: 0.0
        val expense = state.inputExpense.toDoubleOrNull() ?: 0.0

        val isValid = when {
            state.selectedPerson.isEmpty() -> false
            state.inputDate.isEmpty() -> false
            income == expense -> false
            income > 0 && expense > 0 -> false
            income == 0.0 && expense == 0.0 -> false
            else -> true
        }

        _uiState.update { it.copy(isAddButtonEnabled = isValid) }
    }

    fun addEntry() {
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(isLoading = true) }

                val state = _uiState.value

                // If user chose to skip currency conversion, proceed directly
                if (state.skipCurrencyConversion) {
                    proceedWithAddEntry()
                    return@launch
                }

                val income = state.inputIncome.toDoubleOrNull() ?: 0.0
                val expense = state.inputExpense.toDoubleOrNull() ?: 0.0
                val originalAmount = if (income > 0) income else expense
                val isIncome = income > 0

                // Prefer the rate already shown in the live preview. Besides
                // avoiding a second request, this guarantees that confirmation
                // and the queued entry use the exact same conversion snapshot.
                if (state.currentCurrency.isNotEmpty() &&
                    state.currentCurrency != defaultCurrency &&
                    state.cachedExchangeRate > 0.0
                ) {
                    showCurrencyConversion(
                        country = state.currentCountry,
                        localCurrency = state.currentCurrency,
                        originalAmount = originalAmount,
                        convertedAmount = originalAmount * state.cachedExchangeRate,
                        isIncome = isIncome
                    )
                    return@launch
                }

                // Get current location
                val location = locationService.getCurrentLocation()

                if (location != null) {
                    val (latitude, longitude) = location

                    // Get country and currency based on location
                    val countryCurrency = locationService.getCountryCurrencyFromLocation(latitude, longitude)

                    if (countryCurrency != null) {
                        val (country, localCurrency) = countryCurrency

                        // Check if currencies are different and show confirmation dialog
                        if (localCurrency.isNotEmpty() && localCurrency != defaultCurrency) {
                            val convertedAmount = currencyService.convertCurrency(
                                originalAmount,
                                localCurrency,
                                defaultCurrency
                            )

                            if (convertedAmount != null) {
                                showCurrencyConversion(
                                    country = country,
                                    localCurrency = localCurrency,
                                    originalAmount = originalAmount,
                                    convertedAmount = convertedAmount,
                                    isIncome = isIncome
                                )
                                return@launch
                            }

                            _uiState.update { it.copy(
                                isLoading = false,
                                errorMessage = "Currency conversion is unavailable. The entry was not saved; retry later or select Skip conversion."
                            ) }
                            return@launch
                        }

                        if (localCurrency == defaultCurrency) {
                            // Location lookup confirms that the input already
                            // uses the configured default currency.
                            proceedWithAddEntry()
                            return@launch
                        }
                    }
                }

                if (state.currentCurrency.isNotEmpty() && state.currentCurrency != defaultCurrency) {
                    _uiState.update { it.copy(
                        isLoading = false,
                        errorMessage = "Currency conversion is unavailable. The entry was not saved; retry later or select Skip conversion."
                    ) }
                    return@launch
                }

                // If no conversion needed, proceed directly
                proceedWithAddEntry()
            } catch (e: Exception) {
                _uiState.update { it.copy(
                    isLoading = false,
                    errorMessage = "Failed to add entry: ${e.localizedMessage}"
                )}
            }
        }
    }

    fun confirmCurrencyConversion() {
        val state = _uiState.value
        proceedWithAddEntry(
            convertedAmount = state.convertedAmount,
            convertedFromCurrency = state.detectedCurrency
        )
        hideCurrencyConversionDialog()
    }

    private fun showCurrencyConversion(
        country: String,
        localCurrency: String,
        originalAmount: Double,
        convertedAmount: Double,
        isIncome: Boolean
    ) {
        _uiState.update { it.copy(
            isLoading = false,
            showCurrencyConversionDialog = true,
            detectedCurrency = localCurrency,
            detectedCountry = country,
            originalAmount = originalAmount,
            convertedAmount = convertedAmount,
            exchangeRate = convertedAmount / originalAmount,
            isIncome = isIncome
        ) }
    }

    fun hideCurrencyConversionDialog() {
        _uiState.update { it.copy(
            showCurrencyConversionDialog = false,
            detectedCurrency = "",
            detectedCountry = "",
            originalAmount = 0.0,
            convertedAmount = 0.0,
            exchangeRate = 0.0
        )}
    }

    private fun proceedWithAddEntry(
        convertedAmount: Double? = null,
        convertedFromCurrency: String? = null
    ) {
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(isLoading = true) }

                val state = _uiState.value
                val inputIncome = state.inputIncome.toDoubleOrNull() ?: 0.0
                val inputExpense = state.inputExpense.toDoubleOrNull() ?: 0.0
                val hasConfirmedConversion = convertedAmount != null &&
                    convertedFromCurrency?.isNotEmpty() == true
                val income = if (hasConfirmedConversion && inputIncome > 0) {
                    requireNotNull(convertedAmount)
                } else {
                    inputIncome
                }
                val expense = if (hasConfirmedConversion && inputExpense > 0) {
                    requireNotNull(convertedAmount)
                } else {
                    inputExpense
                }

                // Format the date from DD/MM/YYYY to LocalDate
                val formatter = DateTimeFormatter.ofPattern("dd/MM/yyyy")
                val orderDate = LocalDate.parse(state.inputDate, formatter)

                val entry = IncomeExpense(
                    orderdate = orderDate,
                    who = state.selectedPerson,
                    position = state.selectedPosition,
                    income = income,
                    expense = expense,
                    location = state.selectedLocation,
                    comment = state.inputComment,
                    taxable = state.inputTaxable,
                    exportTo = state.inputExportTo,
                    isInfoOnly = state.inputInfoOnly,
                    originalIncome = if (hasConfirmedConversion && inputIncome > 0) inputIncome else null,
                    originalExpense = if (hasConfirmedConversion && inputExpense > 0) inputExpense else null,
                    originalCurrency = if (hasConfirmedConversion) convertedFromCurrency else null
                )

                val transactionId = repository.generateTransactionId()
                val pendingCount = withContext(Dispatchers.IO) {
                    pendingWriteStore.enqueueAdd(entry, transactionId)
                    pendingWriteStore.pendingCount()
                }
                // The form can be cleared as soon as the durable local commit
                // succeeds. WorkManager owns delivery from this point onward.
                _uiState.update { it.copy(
                    inputIncome = "0",
                    inputExpense = "0",
                    inputComment = "",
                    inputTaxable = false,
                    inputInfoOnly = false,
                    isAddButtonEnabled = false,
                    skipCurrencyConversion = false,
                    isLoading = false,
                    errorMessage = null,
                    showRetryButton = false,
                    pendingOperationCount = pendingCount
                )}
                schedulePendingWrites()
            } catch (e: Exception) {
                _uiState.update { it.copy(
                    isLoading = false,
                    errorMessage = "Failed to add entry: ${e.localizedMessage}"
                )}
            }
        }
    }

    fun showEntryDetails(entry: IncomeExpense) {
        _uiState.update { it.copy(
            selectedEntry = entry,
            showDialog = true
        )}
    }

    fun hideEntryDetails() {
        _uiState.update { it.copy(
            showDialog = false
        )}
    }

    fun showEntriesList() {
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(isLoading = true) }

                // Fetch the latest entries
                val allEntries = repository.getAllEntries()
                println("DEBUG: All entries count: ${allEntries.size}")

                // Log all entry dates for debugging
                allEntries.forEach { entry ->
                    println("DEBUG: Entry date: ${entry.orderdate}, month: ${entry.orderdate.monthValue}, year: ${entry.orderdate.year}")
                }

                // Temporarily disable month/year filtering to see if we get any entries
                _uiState.update { it.copy(
                    entries = allEntries,  // Use all entries without filtering
                    showEntriesListDialog = true,
                    dialogTitle = "Current Month Entries",
                    isLoading = false
                ) }
            } catch (e: Exception) {
                println("DEBUG: Exception in showEntriesList: ${e.message}")
                e.printStackTrace()
                _uiState.update { it.copy(
                    isLoading = false,
                    errorMessage = "Failed to load entries: ${e.localizedMessage}"
                )}
            }
        }
    }

    fun hideEntriesList() {
        _uiState.update { it.copy(showEntriesListDialog = false) }
    }

    fun updateEntry(
        id: String,
        date: String,
        person: String,
        location: String,
        income: String,
        expense: String,
        position: String,
        comment: String,
        taxable: Boolean,
        exportTo: String,
        isInfoOnly: Boolean,
        originalIncome: Double? = null,
        originalExpense: Double? = null,
        originalCurrency: String? = null
    ) {
        viewModelScope.launch {
            try {
                val formatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")
                val orderDate = LocalDate.parse(date, formatter)

                val entry = IncomeExpense(
                    id = id,
                    orderdate = orderDate,
                    who = person,
                    position = Position.valueOf(position),
                    income = income.toDoubleOrNull() ?: 0.0,
                    expense = expense.toDoubleOrNull() ?: 0.0,
                    location = Location.valueOf(location),
                    comment = comment,
                    taxable = taxable,
                    exportTo = ExportTo.valueOf(exportTo),
                    isInfoOnly = isInfoOnly,
                    originalIncome = originalIncome,
                    originalExpense = originalExpense,
                    originalCurrency = originalCurrency
                )

                val pendingCount = withContext(Dispatchers.IO) {
                    pendingWriteStore.enqueueUpdate(entry)
                    pendingWriteStore.pendingCount()
                }
                _uiState.update { current ->
                    current.copy(
                        entries = current.entries.map { if (it.id == entry.id) entry else it },
                        recentEntries = current.recentEntries.map { if (it.id == entry.id) entry else it },
                        showDialog = false,
                        selectedEntry = null,
                        errorMessage = null,
                        showRetryButton = false,
                        pendingOperationCount = pendingCount
                    )
                }
                schedulePendingWrites()
            } catch (e: Exception) {
                _uiState.update { it.copy(
                    errorMessage = "Failed to update entry: ${e.localizedMessage}"
                )}
            }
        }
    }

    fun showAllEntries() {
        viewModelScope.launch {
            try {
                _uiState.update { it.copy(isLoading = true) }

                // Fetch all entries without date filtering
                val allEntries = repository.getAllEntriesWithoutDateFilter()
                println("DEBUG: All entries count (no date filter): ${allEntries.size}")

                _uiState.update { it.copy(
                    entries = allEntries,
                    showEntriesListDialog = true,
                    isLoading = false,
                    dialogTitle = "All Entries"  // Set a custom title
                )}
            } catch (e: Exception) {
                println("DEBUG: Exception in showAllEntries: ${e.message}")
                e.printStackTrace()
                _uiState.update { it.copy(
                    isLoading = false,
                    errorMessage = "Failed to load all entries: ${e.localizedMessage}"
                )}
            }
        }
    }
    fun debugConnection() {
        viewModelScope.launch(Dispatchers.IO) {  // Use Dispatchers.IO
            try {
                val sharedPrefs = context.getSharedPreferences("BalanceSheetPrefs", Context.MODE_PRIVATE)
                val serverIp = sharedPrefs.getString(StaticFields.SP_INTERNET_ADDRESS, "balancesheet.duckdns.org") ?: "balancesheet.duckdns.org"
                val serverPort = sharedPrefs.getString(StaticFields.SP_PORT, "8080") ?: "8080"

                val baseUrl = "${StaticFields.PROTOCOL}$serverIp${StaticFields.COLON}$serverPort"
                println("DEBUG: Attempting to connect to $baseUrl")

                // Try a simple connection test
                val client = OkHttpClient.Builder()
                    .connectTimeout(10, TimeUnit.SECONDS)
                    .build()

                val request = Request.Builder()
                    .url(baseUrl)
                    .build()

                try {
                    val response = client.newCall(request).execute()
                    println("DEBUG: Connection test result: ${response.code} ${response.message}")
                } catch (e: Exception) {
                    println("DEBUG: Connection test failed: ${e.message}")
                    e.printStackTrace()
                }
            } catch (e: Exception) {
                println("DEBUG: Debug connection failed: ${e.message}")
                e.printStackTrace()
            }
        }
    }
    fun clearErrorMessage() {
        _uiState.update { it.copy(errorMessage = null, showRetryButton = false) }
    }

    private fun schedulePendingWrites() {
        try {
            OfflineSyncScheduler.schedule(context)
        } catch (e: Exception) {
            _uiState.update { it.copy(
                errorMessage = "The change is saved on this device, but automatic sync could not be scheduled: ${e.localizedMessage}",
                showRetryButton = false
            ) }
        }
    }

    fun loadData() {
        refreshData()
    }

    fun toggleEntryForm() {
        _uiState.update { it.copy(isEntryFormExpanded = !it.isEntryFormExpanded) }
    }

    // Get all available positions
    fun getAllPositions(): List<Position> {
        return Position.values().toList()
    }

    // Get all available locations from enum
    fun getAllLocations(): List<String> {
        return Location.values().map { it.displayName }
    }

    // Updated position change handler
    fun onPositionChangedString(value: String) {
        try {
            val positionEnum = Position.valueOf(value)
            _uiState.update { it.copy(
                selectedPosition = positionEnum,
                selectedPositionString = value
            )}
        } catch (e: IllegalArgumentException) {
            // If not a valid enum, try matching by display name
            val matchingPosition = Position.values().find { it.displayName == value }
            if (matchingPosition != null) {
                _uiState.update { it.copy(
                    selectedPosition = matchingPosition,
                    selectedPositionString = matchingPosition.name
                )}
            }
        }
    }

    // Updated location change handler to support custom values
    fun onLocationChangedString(value: String) {
        try {
            val locationEnum = Location.valueOf(value)
            _uiState.update { it.copy(
                selectedLocation = locationEnum,
                selectedLocationString = value
            )}
        } catch (e: IllegalArgumentException) {
            // Handle custom location
            _uiState.update { it.copy(
                selectedLocation = Location.Hollgasse_1_1, // Default enum value
                selectedLocationString = value // Store the custom value
            )}
        }
    }

    // Helper method to get the current position display value
    fun getCurrentPositionValue(): String {
        val state = _uiState.value
        return if (state.selectedPositionString.isNotEmpty()) {
            state.selectedPositionString
        } else {
            state.selectedPosition.displayName
        }
    }

    // Helper method to get the current location display value
    fun getCurrentLocationValue(): String {
        val state = _uiState.value
        return if (state.selectedLocationString.isNotEmpty()) {
            state.selectedLocationString
        } else {
            state.selectedLocation.displayName
        }
    }
}

package com.example

import android.Manifest
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.CandlestickChart
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.TrackChanges
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.example.ai.configureAppCheck
import com.example.analysis.SignalTrackStatus
import com.example.config.AssetClass
import com.example.notifications.SignalNotifier
import com.example.ui.screens.BacktestingLabScreen
import com.example.ui.screens.CoinDetailScreen
import com.example.ui.screens.DashboardScreen
import com.example.ui.screens.PerformanceTrackerScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.StocksScreen
import com.example.ui.theme.ElectricCyan
import com.example.ui.theme.ElectricCyanDim
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.QuantPulseTheme
import com.example.ui.theme.TerminalPanel
import com.example.ui.theme.TextMuted
import com.example.ui.viewmodel.WorkstationViewModel

sealed class WorkstationRoute(val route: String, val label: String, val icon: ImageVector) {
    data object Dashboard : WorkstationRoute("dashboard", "Crypto", Icons.AutoMirrored.Filled.ShowChart)
    data object Stocks : WorkstationRoute("stocks", "US Stocks", Icons.Default.CandlestickChart)
    data object Backtest : WorkstationRoute("backtest", "Edge Lab", Icons.Default.Analytics)
    data object Tracker : WorkstationRoute("tracker", "Tracker", Icons.Default.TrackChanges)
    data object Settings : WorkstationRoute("settings", "Settings", Icons.Default.Settings)
}

private const val ROUTE_COIN_DETAIL = "coin_detail/{symbol}"

class MainActivity : ComponentActivity() {
    private val pendingSymbolState = mutableStateOf<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        pendingSymbolState.value = intent?.getStringExtra(SignalNotifier.EXTRA_SIGNAL_SYMBOL)

        // Configure Firebase App Check with launch intent before rendering UI or creating ViewModels.
        configureAppCheck(this, intent)

        enableEdgeToEdge()
        setContent {
            QuantPulseTheme {
                QuantPulseWorkstationApp(
                    pendingSignalSymbol = pendingSymbolState.value,
                    onConsumePendingSymbol = { pendingSymbolState.value = null }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        intent.getStringExtra(SignalNotifier.EXTRA_SIGNAL_SYMBOL)?.let { sym ->
            pendingSymbolState.value = sym
        }
    }
}

@Composable
fun QuantPulseWorkstationApp(
    viewModel: WorkstationViewModel = viewModel(),
    pendingSignalSymbol: String? = null,
    onConsumePendingSymbol: () -> Unit = {}
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route

    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val bundles by viewModel.coinBundles.collectAsStateWithLifecycle()
    val healthReport by viewModel.healthReport.collectAsStateWithLifecycle()
    val datasetMetas by viewModel.datasetMetas.collectAsStateWithLifecycle()
    val liveStatus by viewModel.liveStatus.collectAsStateWithLifecycle()
    val stockLiveStatus by viewModel.stockLiveStatus.collectAsStateWithLifecycle()
    val backtestReport by viewModel.backtestReport.collectAsStateWithLifecycle()
    val isBacktesting by viewModel.isBacktesting.collectAsStateWithLifecycle()
    val fourSystemBacktestReport by viewModel.fourSystemBacktestReport.collectAsStateWithLifecycle()
    val isRunningFourSystemBacktest by viewModel.isRunningFourSystemBacktest.collectAsStateWithLifecycle()
    val backtestHistory by viewModel.backtestHistory.collectAsStateWithLifecycle()
    val trackedSignals by viewModel.trackedSignals.collectAsStateWithLifecycle()
    val trackerSummary by viewModel.trackerSummary.collectAsStateWithLifecycle()
    val aiExplanationState by viewModel.aiExplanationState.collectAsStateWithLifecycle()
    val isComputing by viewModel.isComputingAnalysis.collectAsStateWithLifecycle()
    val isSeeding by viewModel.isSeedingDatasets.collectAsStateWithLifecycle()
    val backgroundScanStatus by viewModel.backgroundScanStatus.collectAsStateWithLifecycle()
    val macroStatus by viewModel.macroStatus.collectAsStateWithLifecycle()
    val derivativesMap by viewModel.derivativesMap.collectAsStateWithLifecycle()
    val newsHeadlines by viewModel.newsHeadlines.collectAsStateWithLifecycle()
    val upcomingEarnings by viewModel.upcomingEarnings.collectAsStateWithLifecycle()
    val isRefreshingContext by viewModel.isRefreshingContext.collectAsStateWithLifecycle()

    var hasNotificationPermission by remember {
        mutableStateOf(SignalNotifier.hasNotificationPermission(context))
    }
    var promptedOnce by rememberSaveable { mutableStateOf(false) }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        hasNotificationPermission = granted || SignalNotifier.hasNotificationPermission(context)
        if (granted) {
            SignalNotifier.ensureChannel(context)
        }
    }

    fun requestOrOpenNotificationSettings() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !SignalNotifier.hasNotificationPermission(context)) {
            if (!promptedOnce) {
                promptedOnce = true
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                // Attempt permission prompt first; Android ignores if permanently denied, so Settings fallback button is in Settings
                notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            }
        } else {
            hasNotificationPermission = true
        }
    }

    fun openAppNotificationSettings() {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        runCatching { context.startActivity(intent) }.onFailure {
            val fallback = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", context.packageName, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            context.startActivity(fallback)
        }
    }

    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasNotificationPermission = SignalNotifier.hasNotificationPermission(context)
                viewModel.refreshBackgroundScanStatus()
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    LaunchedEffect(settings.backgroundMonitorEnabled) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            settings.backgroundMonitorEnabled &&
            !hasNotificationPermission &&
            !promptedOnce
        ) {
            promptedOnce = true
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(pendingSignalSymbol) {
        val sym = pendingSignalSymbol
        if (!sym.isNullOrBlank()) {
            viewModel.clearAiExplanation()
            navController.navigate("coin_detail/$sym") {
                launchSingleTop = true
            }
            onConsumePendingSymbol()
        }
    }

    val topTabs = listOf(
        WorkstationRoute.Dashboard,
        WorkstationRoute.Stocks,
        WorkstationRoute.Backtest,
        WorkstationRoute.Tracker,
        WorkstationRoute.Settings
    )
    val showChrome = currentRoute?.startsWith("coin_detail/") != true

    fun navigateTop(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 700.dp

        Scaffold(
            containerColor = ObsidianBg,
            contentWindowInsets = WindowInsets.safeDrawing,
            bottomBar = {
                if (showChrome && !useRail) {
                    NavigationBar(containerColor = TerminalPanel) {
                        topTabs.forEach { tab ->
                            val selected = currentRoute == tab.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTop(tab.route) },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label, style = MaterialTheme.typography.labelSmall) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = ElectricCyan,
                                    selectedTextColor = ElectricCyan,
                                    indicatorColor = ElectricCyanDim,
                                    unselectedIconColor = TextMuted,
                                    unselectedTextColor = TextMuted
                                ),
                                modifier = Modifier.testTag("nav_${tab.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (showChrome && useRail) {
                    NavigationRail(
                        containerColor = TerminalPanel,
                        modifier = Modifier.fillMaxHeight()
                    ) {
                        topTabs.forEach { tab ->
                            NavigationRailItem(
                                selected = currentRoute == tab.route,
                                onClick = { navigateTop(tab.route) },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag("rail_${tab.route}")
                            )
                        }
                    }
                }

                Box(modifier = Modifier.weight(1f).fillMaxHeight()) {
                    NavHost(
                        navController = navController,
                        startDestination = WorkstationRoute.Dashboard.route
                    ) {
                        composable(WorkstationRoute.Dashboard.route) {
                            val cryptoBundles = bundles.filter { it.assetClass == AssetClass.CRYPTO }
                            val cryptoSymSet = cryptoBundles.map { it.symbol }.toSet()
                            val cryptoNews = remember(newsHeadlines, cryptoSymSet) {
                                newsHeadlines.filter { n ->
                                    n.symbols.any { it in cryptoSymSet } ||
                                        "MACRO" in n.tags ||
                                        "SECURITY" in n.tags ||
                                        "REGULATORY" in n.tags
                                }
                            }
                            DashboardScreen(
                                bundles = cryptoBundles,
                                liveStatus = liveStatus,
                                isComputing = isComputing,
                                alertsEnabled = settings.backgroundMonitorEnabled,
                                alertIntervalMinutes = settings.backgroundIntervalMinutes,
                                hasNotificationPermission = hasNotificationPermission,
                                macroStatus = macroStatus,
                                derivativesMap = derivativesMap,
                                newsHeadlines = cryptoNews,
                                isRefreshingContext = isRefreshingContext,
                                onRefreshContext = { viewModel.refreshMarketContext() },
                                onRequestNotificationPermission = { requestOrOpenNotificationSettings() },
                                onRefreshLive = { viewModel.refreshLiveMarket() },
                                onSelectCoin = { symbol ->
                                    viewModel.clearAiExplanation()
                                    navController.navigate("coin_detail/$symbol")
                                }
                            )
                        }
                        composable(WorkstationRoute.Stocks.route) {
                            val stockBundles = bundles.filter { it.assetClass == AssetClass.US_STOCK }
                            val stockSymSet = stockBundles.map { it.symbol }.toSet()
                            val stockNews = remember(newsHeadlines, stockSymSet) {
                                newsHeadlines.filter { n ->
                                    n.symbols.any { it in stockSymSet } ||
                                        "MACRO" in n.tags ||
                                        "EARNINGS" in n.tags
                                }
                            }
                            StocksScreen(
                                bundles = stockBundles,
                                liveStatus = stockLiveStatus,
                                isComputing = isComputing,
                                macroStatus = macroStatus,
                                newsHeadlines = stockNews,
                                upcomingEarnings = upcomingEarnings,
                                isRefreshingContext = isRefreshingContext,
                                onRefreshContext = { viewModel.refreshMarketContext() },
                                onRefreshStocks = { viewModel.refreshStocksMarket() },
                                onSelectStock = { symbol ->
                                    viewModel.clearAiExplanation()
                                    navController.navigate("coin_detail/$symbol")
                                }
                            )
                        }
                        composable(WorkstationRoute.Backtest.route) {
                            BacktestingLabScreen(
                                bundles = bundles,
                                pairs = settings.allSupportedPairs(),
                                settings = settings,
                                report = backtestReport,
                                isRunning = isBacktesting,
                                history = backtestHistory,
                                fourSystemReport = fourSystemBacktestReport,
                                isRunningFourSystem = isRunningFourSystemBacktest,
                                onRunFourSystemBacktest = { days -> viewModel.runFourSystemBacktest(days) },
                                onRunBacktest = { cfg -> viewModel.runBacktest(cfg) }
                            )
                        }
                        composable(WorkstationRoute.Tracker.route) {
                            PerformanceTrackerScreen(
                                signals = trackedSignals,
                                summary = trackerSummary,
                                bundles = bundles,
                                isRefreshingLive = liveStatus.isRefreshing || stockLiveStatus.isRefreshing,
                                onRefreshLive = { viewModel.refreshAllMarkets() },
                                onTrackSetup = { b -> viewModel.trackSetupManually(b) },
                                onCloseSignal = { s -> viewModel.closeTrackedSignalAtMarket(s) },
                                onDeleteSignal = { id -> viewModel.deleteTrackedSignal(id) },
                                onClearResolved = { viewModel.clearResolvedSignals() },
                                onSelectCoin = { symbol ->
                                    viewModel.clearAiExplanation()
                                    navController.navigate("coin_detail/$symbol")
                                }
                            )
                        }
                        composable(WorkstationRoute.Settings.route) {
                            SettingsScreen(
                                settings = settings,
                                hasNotificationPermission = hasNotificationPermission,
                                backgroundScanStatus = backgroundScanStatus,
                                healthReport = healthReport,
                                datasetMetas = datasetMetas,
                                isSeedingBundled = isSeeding,
                                isRefreshingAll = liveStatus.isRefreshing || stockLiveStatus.isRefreshing,
                                onRefreshAll = { viewModel.refreshAllMarkets() },
                                onUpdateSettings = { fn -> viewModel.updateSettings(fn) },
                                onRequestNotificationPermission = { requestOrOpenNotificationSettings() },
                                onOpenNotificationSettings = { openAppNotificationSettings() },
                                onSendTestAlert = { viewModel.sendTestAlert() },
                                onTriggerBackgroundScan = { viewModel.triggerBackgroundScanNow() }
                            )
                        }
                        composable(
                            route = ROUTE_COIN_DETAIL,
                            arguments = listOf(navArgument("symbol") { type = NavType.StringType })
                        ) { entry ->
                            val symbol = entry.arguments?.getString("symbol").orEmpty()
                            val bundle = bundles.firstOrNull { it.symbol == symbol }
                            val isTrackedOpen = trackedSignals.any {
                                it.symbol == symbol && it.status == SignalTrackStatus.OPEN.code
                            }
                            val assetNews = remember(newsHeadlines, symbol) {
                                newsHeadlines.filter { symbol in it.symbols }
                            }
                            val assetEarnings = remember(upcomingEarnings, symbol) {
                                upcomingEarnings.firstOrNull { it.symbol == symbol }
                            }
                            CoinDetailScreen(
                                bundle = bundle,
                                aiState = aiExplanationState,
                                isSignalTrackedOpen = isTrackedOpen,
                                derivatives = derivativesMap[symbol],
                                nextEarnings = assetEarnings,
                                relatedNews = assetNews,
                                onBack = { navController.popBackStack() },
                                onTrackSetup = { b -> viewModel.trackSetupManually(b) },
                                onRequestAiExplanation = { b -> viewModel.generatePlainEnglishExplanation(b) }
                            )
                        }
                    }
                }
            }
        }
    }
}

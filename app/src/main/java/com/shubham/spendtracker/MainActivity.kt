package com.shubham.spendtracker

import com.shubham.spendtracker.ui.WhenUnlocked
import com.shubham.spendtracker.data.Notifier
import androidx.compose.animation.EnterTransition
import androidx.activity.viewModels
import androidx.lifecycle.ViewModel
import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.graphics.Color
import android.os.Bundle
import android.view.WindowManager
import androidx.activity.SystemBarStyle
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import com.shubham.spendtracker.ui.LocalAppLocked
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.ui.Alignment
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.LaunchedEffect
import com.shubham.spendtracker.data.AppSettings
import com.shubham.spendtracker.ui.LockScreen
import com.shubham.spendtracker.ui.SettingsScreen
import com.shubham.spendtracker.ui.SplitsScreen
import com.shubham.spendtracker.ui.TxnActions
import com.shubham.spendtracker.ui.WrappedScreen
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.TextButton
import com.shubham.spendtracker.ingest.CrashReporter
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.IconButton
import com.shubham.spendtracker.data.Budgets
import com.shubham.spendtracker.data.CsvBackup
import com.shubham.spendtracker.data.AutoBackup
import com.shubham.spendtracker.ui.BudgetsScreen
import com.shubham.spendtracker.ui.SortScreen
import java.time.LocalDate
import android.os.SystemClock
import android.view.animation.PathInterpolator
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.scaleOut
import com.shubham.spendtracker.ui.EaseOutEmphasized
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.SideEffect
import android.provider.Settings
import android.widget.Toast
import androidx.fragment.app.FragmentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import com.shubham.spendtracker.ui.AppIcons
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.core.app.ActivityCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.shubham.spendtracker.data.DailyLimit
import com.shubham.spendtracker.data.DismissedGaps
import com.shubham.spendtracker.data.LowBalance
import com.shubham.spendtracker.data.ManualPayment
import com.shubham.spendtracker.parser.TxnType
import com.shubham.spendtracker.insights.Balances
import com.shubham.spendtracker.ui.AddPaymentDialog
import com.shubham.spendtracker.data.Transaction
import com.shubham.spendtracker.ingest.InboxBackfill
import com.shubham.spendtracker.ingest.IngestLog
import com.shubham.spendtracker.ingest.PaymentNotificationListener
import com.shubham.spendtracker.ui.HomeScreen
import com.shubham.spendtracker.ui.SpendTheme
import com.shubham.spendtracker.ui.TransactionsScreen
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : FragmentActivity() {
    @Volatile private var dataReady = false

    // App lock: asks on a fresh start, and again after RELOCK_AFTER_MS away from the app.
    private var locked by mutableStateOf(false)
    private val lockTimer = LockTimer.shared

    /** A file import under way. In a ViewModel, as turning the screen makes a new activity. */
    class ImportState : ViewModel() {
        data class PendingPdfPassword(val bytes: ByteArray, val name: String?, val wrongPassword: Boolean)
        var pendingPdf by mutableStateOf<PendingPdfPassword?>(null)
        var unlockingPdf by mutableStateOf(false)
        var statementName by mutableStateOf<String?>(null)
        var takeoutName by mutableStateOf<String?>(null)
    }
    private val imports: ImportState by viewModels()

    // The app's theme decides the status/navigation bar icon colour. The splash screen and the
    // fingerprint dialog can reset it when they close, so it's re-applied after each of those.
    private var barsDark = false

    private fun applyBars() {
        val style = if (barsDark) SystemBarStyle.dark(Color.TRANSPARENT) else SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
        enableEdgeToEdge(statusBarStyle = style, navigationBarStyle = style)
    }

    override fun onResume() {
        super.onResume()
        applyBars()
        window.clearFlags(WindowManager.LayoutParams.FLAG_SECURE)
    }

    // Recents captures its preview as the app leaves the screen. With app lock on, mark the window
    // secure at that moment so the preview is blank (setRecentsScreenshotEnabled alone isn't
    // reliable on every launcher), and clear it on return so in-app screenshots still work.
    override fun onPause() {
        if (AppSettings.current(this).appLock) window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        super.onPause()
    }

    override fun onStart() {
        super.onStart()
        val now = SystemClock.elapsedRealtime()
        lockTimer.onReturned(now)
        if (AppSettings.current(this).appLock && lockTimer.needsUnlock(now)) locked = true
    }

    override fun onStop() {
        super.onStop()
        if (!locked) lockTimer.onLeft(SystemClock.elapsedRealtime())
    }

    /** Hide the app's preview in Recents while app lock is on (Android 13+). */
    private fun applyRecentsPrivacy(lockOn: Boolean) {
        if (Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(!lockOn)
    }

    private fun unlock() = AppLock.authenticate(this, "Unlock Spend Tracker") {
        lockTimer.onUnlocked()
        locked = false
        applyBars()
    }

    @OptIn(ExperimentalMaterial3Api::class)
    override fun onCreate(savedInstanceState: Bundle?) {
        val splash = installSplashScreen()
        super.onCreate(savedInstanceState)
        val app = spendApp
        AppSettings.current(this).appLock.let { lockOn ->
            locked = lockOn && lockTimer.needsUnlock(SystemClock.elapsedRealtime())
            applyRecentsPrivacy(lockOn)
        }

        // Hold the splash until data is loaded (so the Overview animates in with real numbers)
        // and the ring has finished drawing.
        val shownAt = SystemClock.uptimeMillis()
        splash.setKeepOnScreenCondition { !dataReady || SystemClock.uptimeMillis() - shownAt < SPLASH_MIN_MS }
        splash.setOnExitAnimationListener { provider ->
            val ease = PathInterpolator(0.4f, 0f, 0.2f, 1f)
            // Warm/hot launches show an icon-less splash and iconView throws; just fade then.
            runCatching { provider.iconView }.getOrNull()
                ?.animate()?.scaleX(1.35f)?.scaleY(1.35f)?.setDuration(SPLASH_EXIT_MS)?.setInterpolator(ease)?.start()
            provider.view.animate().alpha(0f).setDuration(SPLASH_EXIT_MS).setInterpolator(ease)
                .withEndAction {
                    provider.remove()
                    applyBars()
                }.start()
        }
        if (hasSms(this)) backfillOnce(this)
        reparseNotificationsOnce(this)
        removeCopiesOnce(this)
        repairStatementSelfTransfersOnce(this)
        markWalletTopUpsOnce(this)
        linkPayeeHandlesOnce(this)
        recategoriseOtherOnce(this)
        resolveTruncatedPayeesOnce(this)
        removeStatementCopiesOnce(this)
        rereadStoredSmsOnce(this)

        setContent {
            val themeMode = AppSettings.values(this).collectAsStateWithLifecycle().value?.theme ?: AppSettings.ThemeMode.SYSTEM
            val dark = when (themeMode) {
                AppSettings.ThemeMode.SYSTEM -> isSystemInDarkTheme()
                AppSettings.ThemeMode.LIGHT -> false
                AppSettings.ThemeMode.DARK -> true
            }
            // Status/navigation bar icons follow the app's theme, not the phone's, so they stay
            // readable when the app is forced light on a dark phone (or the other way round).
            // The lock screen is a full-bleed dark gradient, so it always needs light icons.
            DisposableEffect(dark, locked) {
                barsDark = dark || locked
                applyBars()
                onDispose {}
            }
            val palette = AppSettings.values(this).collectAsStateWithLifecycle().value?.palette ?: AppSettings.Palette.INK
            SpendTheme(dark, palette) {
                val context = LocalContext.current
                val loaded by app.repository.transactions.collectAsStateWithLifecycle<List<Transaction>?>(null)
                val txns = loaded ?: emptyList()
                if (loaded != null) SideEffect { dataReady = true }
                var tab by rememberSaveable { mutableIntStateOf(0) }
                // The Overview's build-in animation plays once per launch, not on every tab switch.
                var introPlayed by rememberSaveable { mutableStateOf(false) }
                var smsGranted by remember { mutableStateOf(hasSms(context)) }
                var notifEnabled by remember { mutableStateOf(PaymentNotificationListener.isEnabled(context)) }

                // After two refusals Android stops showing the SMS prompt and answers "denied" at once;
                // from then on only the phone's Settings can grant it.
                var smsBlocked by remember { mutableStateOf(false) }
                var smsCouldAsk by remember { mutableStateOf(false) }
                var smsAskedAt by remember { mutableStateOf(0L) }
                fun smsPromptAllowed() =
                    ActivityCompat.shouldShowRequestPermissionRationale(this@MainActivity, Manifest.permission.READ_SMS)
                // Whether the app's own alerts can be shown (the permission on Android 13+, the app's switch before).
                var alertsAllowed by remember { mutableStateOf(NotificationManagerCompat.from(context).areNotificationsEnabled()) }

                LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
                    smsGranted = hasSms(context)
                    // Also when it was allowed in the phone's Settings; does nothing once imported.
                    if (smsGranted) { smsBlocked = false; backfillOnce(context) }
                    notifEnabled = PaymentNotificationListener.isEnabled(context)
                    alertsAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
                }

                val smsLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
                    smsGranted = hasSms(context)
                    if (smsGranted) {
                        backfillOnce(context)
                    } else {
                        // Refused for the second time, or refused without the prompt ever appearing.
                        // (Swiping a first prompt away also says "denied", but not instantly.)
                        val instant = SystemClock.elapsedRealtime() - smsAskedAt < SMS_PROMPT_SKIPPED_MS
                        smsBlocked = !smsPromptAllowed() && (smsCouldAsk || instant)
                    }
                }

                val dailyLimit by DailyLimit.limit(context).collectAsStateWithLifecycle()
                val lowBalance by LowBalance.threshold(context).collectAsStateWithLifecycle()
                var addingPayment by rememberSaveable { mutableStateOf(false) }
                val notifPermLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
                    alertsAllowed = NotificationManagerCompat.from(context).areNotificationsEnabled()
                    if (!granted) Toast.makeText(context, "Alerts stay off until you allow notifications", Toast.LENGTH_LONG).show()
                }
                fun askNotificationPermission() {
                    // Limit, budget and summary alerts are notifications, which need permission on Android 13+.
                    if (Build.VERSION.SDK_INT >= 33 &&
                        ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                    ) {
                        notifPermLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                    }
                }
                val budgets by Budgets.budgets(context).collectAsStateWithLifecycle()
                val settings by AppSettings.values(context).collectAsStateWithLifecycle()
                LaunchedEffect(locked) { if (locked) unlock() }
                var page by rememberSaveable { mutableStateOf(Page.MAIN) }
                var menuOpen by remember { mutableStateOf(false) }
                BackHandler(enabled = page != Page.MAIN) { page = Page.MAIN }

                val exportLauncher = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("text/csv")) { uri ->
                    if (uri != null) app.appScope.launch { exportBackup(uri) }
                }
                val backupState by AutoBackup.state(context).collectAsStateWithLifecycle()
                val folderLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) { uri ->
                    if (uri != null) runCatching { AutoBackup.enable(context, uri) }
                        .onFailure { Toast.makeText(context, "Couldn't use that folder", Toast.LENGTH_LONG).show() }
                }
                val importLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) app.appScope.launch { importBackup(uri) }
                }
                val statementLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) app.appScope.launch { importStatement(uri) }
                }
                val takeoutLauncher = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) app.appScope.launch { importGooglePayHistory(uri) }
                }
                val launchStatementPicker = {
                    statementLauncher.launch(
                        arrayOf(
                            "application/pdf",
                            "application/vnd.ms-excel", "application/x-msexcel", "application/octet-stream",
                            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
                            "text/csv", "text/comma-separated-values", "text/plain", "text/html", "text/tab-separated-values",
                        ),
                    )
                }
                val statementState by com.shubham.spendtracker.statement.StatementReminder.state(context).collectAsStateWithLifecycle()
                val overview by androidx.lifecycle.viewmodel.compose.viewModel<com.shubham.spendtracker.ui.OverviewViewModel>().insights.collectAsStateWithLifecycle()
                // The monthly nudge only makes sense once the user has at least one recognised bank account.
                val hasBank = remember(txns) { txns.any { com.shubham.spendtracker.parser.bankName(it.sourceApp) != null } }
                val backupPutOff by com.shubham.spendtracker.data.BackupReminder.putOffUntil(context).collectAsStateWithLifecycle()
                val backupReminder = com.shubham.spendtracker.data.BackupReminder.due(
                    backupState ?: AutoBackup.State(), txns.size, backupPutOff ?: 0L, System.currentTimeMillis(),
                )
                val dismissedSplits by com.shubham.spendtracker.data.DismissedSplitSuggestions.keys(context).collectAsStateWithLifecycle()
                val splitsNow by app.repository.splits.collectAsStateWithLifecycle(emptyList())
                val splitSuggestion = remember(txns, splitsNow, dismissedSplits) {
                    com.shubham.spendtracker.data.SplitSuggestions.find(txns, splitsNow, System.currentTimeMillis(), dismissedSplits.orEmpty()).firstOrNull()
                }
                val statementDue = hasBank && statementState?.let { com.shubham.spendtracker.statement.StatementReminder.due(it, overview.today) } == true
                val setCategory: (Transaction, String) -> Unit = { t, c -> app.appScope.launch { app.repository.setCategory(t, c) } }
                val splits by app.repository.splits.collectAsStateWithLifecycle(emptyList())
                val counted = remember(txns, splits) { com.shubham.spendtracker.data.Paybacks.counted(txns, splits) }
                val paybacks = rememberUpdatedState(remember(txns, splits) { com.shubham.spendtracker.data.Paybacks.credits(txns, splits) })
                val snackbar = remember { SnackbarHostState() }
                val uiScope = rememberCoroutineScope()
                // Categories by how often they're used, for the short list in a payment's details.
                val categoryOrder = rememberUpdatedState(
                    remember(txns) { txns.groupingBy { it.category }.eachCount().entries.sortedByDescending { it.value }.map { it.key } },
                )
                val actions = remember {
                    TxnActions(
                        setCategory = setCategory,
                        // Removing is one tap, so it can be undone for a few seconds.
                        delete = { t ->
                            app.appScope.launch {
                                val splitsOf = app.repository.delete(t)
                                uiScope.launch {
                                    snackbar.currentSnackbarData?.dismiss()
                                    val result = snackbar.showSnackbar("Payment removed", "Undo", duration = SnackbarDuration.Short)
                                    if (result == SnackbarResult.ActionPerformed) app.appScope.launch { app.repository.restore(t, splitsOf) }
                                }
                            }
                        },
                        saveNote = { t, note, tags -> app.appScope.launch { app.repository.saveNote(t, note, tags) } },
                        split = { t, people, includeSelf -> app.appScope.launch { app.repository.split(t, people, includeSelf) } },
                        removeSplits = { t -> app.appScope.launch { app.repository.removeSplits(t) } },
                        setSettled = { sp, on -> app.appScope.launch { app.repository.setSettled(sp, on) } },
                        addPayment = { p ->
                            app.appScope.launch {
                                app.repository.addManual(p)
                                Notifier.afterNewPayment(app, emptyList()) // it counts towards the limit and budgets
                            }
                        },
                        renamePayee = { t, name -> app.appScope.launch { app.repository.renamePayee(t, name) } },
                        reportWrongReading = { t -> CrashReporter.sendWrongReading(context, t) },
                        categoryOrder = { categoryOrder.value },
                        isPayback = { t -> t.id in paybacks.value },
                    )
                }

                // On a cold start the app content waits behind the lock, so the Overview's
                // build-in animation plays after unlocking instead of unseen underneath it.
                // A re-lock mid-session keeps the content composed to preserve where the user was.
                val showContent = !locked || introPlayed
                CompositionLocalProvider(LocalAppLocked provides locked) {
                Box(Modifier.fillMaxSize()) {
                // Foldables (unfolded), tablets and landscape: tabs move to a side rail and content
                // stays a readable width in the middle instead of stretching edge to edge.
                val wide = LocalConfiguration.current.screenWidthDp >= 600
                val showRail = wide && page == Page.MAIN
                if (showContent) Row(Modifier.fillMaxSize()) {
                if (showRail) {
                    NavigationRail(Modifier.padding(top = 8.dp)) {
                        NavigationRailItem(tab == TAB_OVERVIEW, { tab = TAB_OVERVIEW }, { Icon(Icons.Filled.Home, null) }, label = { Text("Overview") })
                        NavigationRailItem(tab == TAB_PAYMENTS, { tab = TAB_PAYMENTS }, { Icon(Icons.AutoMirrored.Filled.List, null) }, label = { Text("Payments") })
                        NavigationRailItem(tab == TAB_SPLITS, { tab = TAB_SPLITS }, { Icon(AppIcons.Group, null) }, label = { Text("Splits") })
                        NavigationRailItem(tab == TAB_BUDGETS, { tab = TAB_BUDGETS }, { Icon(AppIcons.PieChart, null) }, label = { Text("Budgets") })
                    }
                }
                Scaffold(
                    modifier = Modifier.weight(1f).then(
                        if (showRail) Modifier.consumeWindowInsets(WindowInsets.systemBars.only(WindowInsetsSides.Start)) else Modifier,
                    ),
                    topBar = {
                        TopAppBar(
                            title = {
                                Text(
                                    when (page) {
                                        Page.SORT -> "Sort payments"
                                        Page.SETTINGS -> "Settings"
                                        Page.WRAPPED -> "Month in review"
                                        Page.MAIN -> when (tab) {
                                            TAB_PAYMENTS -> "Payments"
                                            TAB_SPLITS -> "Split expenses"
                                            TAB_BUDGETS -> "Budgets"
                                            else -> "Spend Tracker"
                                        }
                                    },
                                )
                            },
                            navigationIcon = {
                                if (page != Page.MAIN) {
                                    IconButton(onClick = { page = Page.MAIN }) {
                                        Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Back")
                                    }
                                }
                            },
                            actions = {
                                if (page == Page.MAIN) {
                                    IconButton(onClick = { page = Page.SETTINGS }) { Icon(Icons.Filled.Settings, contentDescription = "Settings") }
                                    IconButton(onClick = { menuOpen = true }) { Icon(Icons.Filled.MoreVert, contentDescription = "More") }
                                    DropdownMenu(expanded = menuOpen && !locked, onDismissRequest = { menuOpen = false }) {
                                        DropdownMenuItem(text = { Text("Sort payments") }, onClick = { menuOpen = false; page = Page.SORT })
                                        DropdownMenuItem(text = { Text("Month in review") }, onClick = { menuOpen = false; page = Page.WRAPPED })
                                        HorizontalDivider()
                                        DropdownMenuItem(
                                            text = { Text("Export backup (CSV)") },
                                            onClick = { menuOpen = false; exportLauncher.launch("spend-tracker-${LocalDate.now()}.csv") },
                                        )
                                        DropdownMenuItem(
                                            text = { Text("Import backup") },
                                            onClick = { menuOpen = false; importLauncher.launch(arrayOf("text/*", "application/octet-stream")) },
                                        )
                                    }
                                }
                            },
                        )
                    },
                    floatingActionButton = {
                        if (page == Page.MAIN && tab == TAB_PAYMENTS) {
                            ExtendedFloatingActionButton(
                                onClick = { addingPayment = true },
                                // Material leaves the text out for screen readers, so the icon names the button.
                                icon = { Icon(Icons.Filled.Add, contentDescription = "Add payment") },
                                text = { Text("Add payment") },
                            )
                        }
                    },
                    bottomBar = {
                        if (page == Page.MAIN && !wide) {
                            NavigationBar {
                                NavigationBarItem(tab == TAB_OVERVIEW, { tab = TAB_OVERVIEW }, { Icon(Icons.Filled.Home, null) }, label = { Text("Overview") })
                                NavigationBarItem(tab == TAB_PAYMENTS, { tab = TAB_PAYMENTS }, { Icon(Icons.AutoMirrored.Filled.List, null) }, label = { Text("Payments") })
                                NavigationBarItem(tab == TAB_SPLITS, { tab = TAB_SPLITS }, { Icon(AppIcons.Group, null) }, label = { Text("Splits") })
                                NavigationBarItem(tab == TAB_BUDGETS, { tab = TAB_BUDGETS }, { Icon(AppIcons.PieChart, null) }, label = { Text("Budgets") })
                            }
                        }
                    },
                    snackbarHost = { SnackbarHost(snackbar) },
                ) { padding ->
                    // Each tab keeps its search, filters and scroll position while another one is shown.
                    val tabStates = rememberSaveableStateHolder()
                    // Pages slide in from the right over the tabs; tabs slide in the direction you move.
                    AnimatedContent(
                        targetState = page to tab,
                        transitionSpec = {
                            val dir = when {
                                targetState.first != initialState.first -> if (targetState.first != Page.MAIN) 1 else -1
                                else -> if (targetState.second > initialState.second) 1 else -1
                            }
                            (fadeIn(tween(220, delayMillis = 60)) + slideInHorizontally(tween(280)) { dir * it / 10 }) togetherWith
                                fadeOut(tween(120))
                        },
                        label = "page",
                    ) { (shownPage, shownTab) ->
                        // Payments splits into list and details when wide, so it may use more of the screen.
                        val maxContent = if (shownPage == Page.MAIN && shownTab == TAB_PAYMENTS) 1200.dp else 720.dp
                        val m = Modifier.padding(padding).fillMaxSize()
                            .wrapContentWidth(Alignment.CenterHorizontally).widthIn(max = maxContent)
                        val content = @Composable { when {
                            shownPage == Page.SORT -> SortScreen(
                                txns,
                                onSort = { t, c, name -> app.appScope.launch { app.repository.sortPayee(t, c, name) } },
                                modifier = m,
                            )
                            shownPage == Page.MAIN && shownTab == TAB_BUDGETS -> BudgetsScreen(
                                counted, budgets.orEmpty(),
                                onSetBudget = { cat, paise ->
                                    Budgets.set(context, cat, paise)
                                    if (paise > 0) askNotificationPermission()
                                },
                                modifier = m,
                                today = overview.today,
                            )
                            shownPage == Page.MAIN && shownTab == TAB_SPLITS -> SplitsScreen(
                                txns, splits, actions,
                                upiId = settings?.upiId.orEmpty(),
                                onSetUpiId = { id -> AppSettings.update(context) { it.copy(upiId = id) } },
                                modifier = m,
                            )
                            shownPage == Page.WRAPPED -> WrappedScreen(counted, modifier = m)
                            shownPage == Page.SETTINGS -> SettingsScreen(
                                settings = settings ?: AppSettings.Values(),
                                versionName = BuildConfigVersion.name(context),
                                onToggleLock = { on -> setAppLock(on) },
                                onToggleHideAmounts = { on -> AppSettings.update(context) { it.copy(hideAmounts = on) } },
                                onToggleShowBalances = { on -> AppSettings.update(context) { it.copy(showBalances = on) } },
                                onToggleUnusualAlerts = { on ->
                                    AppSettings.update(context) { it.copy(unusualAlerts = on) }
                                    if (on) askNotificationPermission()
                                },
                                onThemeChange = { mode -> AppSettings.update(context) { it.copy(theme = mode) } },
                                onPaletteChange = { p ->
                                    AppSettings.update(context) { it.copy(palette = p) }
                                    app.appScope.launch { com.shubham.spendtracker.widget.SpendWidget.refresh(context) }
                                },
                                onReportProblem = { CrashReporter.send(context, crash = null) },
                                backup = backupState ?: AutoBackup.State(),
                                onChooseBackupFolder = { folderLauncher.launch(null) },
                                onBackUpNow = {
                                    AutoBackup.backUpSoon(context)
                                    Toast.makeText(context, "Backing up…", Toast.LENGTH_SHORT).show()
                                },
                                onTurnOffBackup = { AutoBackup.disable(context) },
                                lastStatementImport = statementState?.lastImportAt ?: 0L,
                                onImportStatement = launchStatementPicker,
                                onShowHiddenRepeating = {
                                    val n = com.shubham.spendtracker.data.DismissedRecurring.keys(context).value.orEmpty().size
                                    com.shubham.spendtracker.data.DismissedRecurring.clear(context)
                                    Toast.makeText(
                                        context,
                                        if (n == 0) "No hidden repeating payments" else "Brought back $n repeating ${if (n == 1) "payment" else "payments"}",
                                        Toast.LENGTH_SHORT,
                                    ).show()
                                },
                                onImportGooglePay = {
                                    takeoutLauncher.launch(
                                        arrayOf(
                                            "application/zip", "application/x-zip", "application/x-zip-compressed",
                                            "application/octet-stream", "text/html", "application/json",
                                            "text/csv", "text/comma-separated-values", "text/plain",
                                        ),
                                    )
                                },
                                modifier = m,
                            )
                            shownTab == TAB_OVERVIEW -> HomeScreen(
                                txns = txns,
                                counted = counted,
                                playIntro = !introPlayed,
                                onIntroStarted = { introPlayed = true },
                                amountsHidden = settings?.hideAmounts == true,
                                onToggleHidden = { AppSettings.update(context) { it.copy(hideAmounts = !it.hideAmounts) } },
                                showBalances = settings?.showBalances != false,
                                budgets = budgets.orEmpty(),
                                onOpenSort = { page = Page.SORT },
                                smsGranted = smsGranted,
                                smsBlocked = smsBlocked,
                                notifEnabled = notifEnabled,
                                onGrantSms = {
                                    if (smsBlocked) {
                                        context.startActivity(
                                            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.fromParts("package", context.packageName, null)),
                                        )
                                    } else {
                                        smsCouldAsk = smsPromptAllowed()
                                        smsAskedAt = SystemClock.elapsedRealtime()
                                        smsLauncher.launch(arrayOf(Manifest.permission.READ_SMS, Manifest.permission.RECEIVE_SMS))
                                    }
                                },
                                // A limit or budget is a request for alerts; say so when they can't be shown.
                                alertsBlocked = !alertsAllowed && (dailyLimit > 0 || !budgets.isNullOrEmpty()),
                                onAllowAlerts = {
                                    context.startActivity(
                                        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                                    )
                                },
                                onEnableNotif = {
                                    context.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
                                },
                                dailyLimit = dailyLimit,
                                onSetLimit = { paise ->
                                    DailyLimit.setLimit(context, paise)
                                    if (paise > 0) askNotificationPermission()
                                },
                                lowBalance = lowBalance,
                                onSetLowBalance = { paise ->
                                    LowBalance.setThreshold(context, paise)
                                    if (paise > 0) askNotificationPermission()
                                },
                                onDismissGap = { DismissedGaps.dismiss(context, it) },
                                onDismissUpcoming = { notice -> app.appScope.launch { app.repository.dismissUpcoming(notice) } },
                                onDismissRecurring = { r -> com.shubham.spendtracker.data.DismissedRecurring.dismiss(context, r.dismissKey) },
                                splits = splits,
                                insights = overview,
                                actions = actions,
                                onOpenSplits = { tab = TAB_SPLITS },
                                onOpenReview = { page = Page.WRAPPED },
                                statementDue = statementDue,
                                onImportStatement = launchStatementPicker,
                                onPutOffStatement = { com.shubham.spendtracker.statement.StatementReminder.putOff(context) },
                                splitSuggestion = splitSuggestion,
                                onAcceptSplit = { s ->
                                    app.appScope.launch {
                                        app.repository.addPaidBackShares(
                                            s.payment,
                                            s.payers.map { Triple(com.shubham.spendtracker.ui.payeeName(it.credit.merchant) ?: it.credit.merchant.orEmpty(), it.credit.amountPaise, it.credit.timestamp) },
                                        )
                                    }
                                },
                                onDismissSplit = { s -> com.shubham.spendtracker.data.DismissedSplitSuggestions.dismiss(context, s.payment) },
                                backupReminder = backupReminder,
                                onFixBackup = {
                                    if (backupReminder == com.shubham.spendtracker.data.BackupReminder.Kind.STALE) AutoBackup.backUpSoon(context)
                                    else folderLauncher.launch(null)
                                },
                                onPutOffBackup = { com.shubham.spendtracker.data.BackupReminder.putOff(context) },
                                modifier = m,
                            )
                            else -> TransactionsScreen(txns, splits, actions, m, counted, today = overview.today)
                        } }
                        if (shownPage == Page.MAIN) tabStates.SaveableStateProvider(shownTab) { content() } else content()
                    }
                }
                }
                var lastCrash by remember { mutableStateOf(CrashReporter.pendingCrash(context)) }
                lastCrash?.let { crash ->
                    if (!locked) {
                        fun done() { CrashReporter.clearCrash(context); lastCrash = null }
                        AlertDialog(
                            onDismissRequest = ::done,
                            title = { Text("Spend Tracker closed unexpectedly") },
                            text = {
                                Text("Send a report so it can be fixed? It opens your email app with the error details and recent activity. No message text is included, and you can review it before sending.")
                            },
                            confirmButton = {
                                TextButton(onClick = { CrashReporter.send(context, crash); done() }) { Text("Send report") }
                            },
                            dismissButton = { TextButton(onClick = ::done) { Text("Not now") } },
                        )
                    }
                }
                val importProgress = when {
                    imports.statementName != null && imports.pendingPdf == null -> "Reading statement" to imports.statementName.orEmpty()
                    imports.takeoutName != null -> "Reading Google Pay history" to imports.takeoutName.orEmpty()
                    else -> null
                }
                if (importProgress != null && !locked) {
                    AlertDialog(
                        onDismissRequest = {},
                        title = { Text(importProgress.first) },
                        text = {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                CircularProgressIndicator()
                                Spacer(Modifier.width(16.dp))
                                Column {
                                    Text(importProgress.second, style = MaterialTheme.typography.bodyMedium)
                                    Text(
                                        "Extracting and matching payments on your device…",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                }
                            }
                        },
                        confirmButton = {},
                    )
                }
                if (addingPayment) WhenUnlocked {
                    AddPaymentDialog(
                        initial = ManualPayment(TxnType.DEBIT, 0, null, System.currentTimeMillis()),
                        accounts = remember(txns) { Balances.latest(txns) },
                        onDismiss = { addingPayment = false },
                        onSave = { actions.addPayment(it); addingPayment = false },
                    )
                }
                imports.pendingPdf?.let { pending ->
                    if (!locked) {
                        var password by remember(pending) { mutableStateOf("") }
                        fun submit() {
                            if (imports.unlockingPdf || password.isEmpty()) return
                            imports.unlockingPdf = true
                            val entered = password
                            app.appScope.launch {
                                importStatementBytes(pending.bytes, pending.name, entered)
                                withContext(Dispatchers.Main) { imports.unlockingPdf = false }
                            }
                        }
                        AlertDialog(
                            onDismissRequest = { if (!imports.unlockingPdf) imports.pendingPdf = null },
                            title = { Text("Unlock PDF statement") },
                            text = {
                                Column {
                                    Text(
                                        pending.name ?: "Enter this statement's PDF password. It stays on your device.",
                                        style = MaterialTheme.typography.bodyMedium,
                                    )
                                    Spacer(Modifier.height(12.dp))
                                    OutlinedTextField(
                                        value = password,
                                        onValueChange = { password = it },
                                        label = { Text("PDF password") },
                                        singleLine = true,
                                        enabled = !imports.unlockingPdf,
                                        isError = pending.wrongPassword,
                                        visualTransformation = PasswordVisualTransformation(),
                                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                                        keyboardActions = KeyboardActions(onDone = { submit() }),
                                        modifier = Modifier.fillMaxWidth(),
                                    )
                                    if (pending.wrongPassword) {
                                        Spacer(Modifier.height(6.dp))
                                        Text("Incorrect password. Please try again.", color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                    }
                                }
                            },
                            confirmButton = {
                                TextButton(onClick = ::submit, enabled = password.isNotEmpty() && !imports.unlockingPdf) {
                                    Text(if (imports.unlockingPdf) "Opening…" else "Unlock")
                                }
                            },
                            dismissButton = {
                                TextButton(onClick = { imports.pendingPdf = null }, enabled = !imports.unlockingPdf) { Text("Cancel") }
                            },
                        )
                    }
                }
                AnimatedVisibility(
                    visible = locked,
                    enter = EnterTransition.None, // amounts must not show through a fade
                    exit = fadeOut(tween(380, easing = EaseOutEmphasized)) +
                        scaleOut(targetScale = 1.06f, animationSpec = tween(380, easing = EaseOutEmphasized)),
                ) { LockScreen(onUnlock = ::unlock) }
                }
                }
            }
        }
    }

    /** Turning the lock on or off needs the user to authenticate first. */
    private fun setAppLock(on: Boolean) {
        if (on && !AppLock.available(this)) {
            // Before Android 11 a PIN alone isn't enough (see AppLock).
            val needed = if (Build.VERSION.SDK_INT >= 30) "a screen lock or fingerprint" else "a fingerprint or face unlock"
            Toast.makeText(this, "Set up $needed on your phone first", Toast.LENGTH_LONG).show()
            return
        }
        AppLock.authenticate(this, if (on) "Turn on app lock" else "Turn off app lock") {
            AppSettings.update(this) { it.copy(appLock = on) }
            if (on) lockTimer.onUnlocked() // they just authenticated
            applyRecentsPrivacy(on)
        }
    }

    private enum class Page { MAIN, SORT, SETTINGS, WRAPPED }

    private suspend fun exportBackup(uri: Uri) {
        val (csv, count) = spendApp.repository.backupCsv(com.shubham.spendtracker.data.SettingsBackup.read(this))
        val ok = runCatching {
            contentResolver.openOutputStream(uri, "wt")?.use { it.write(csv.toByteArray()) } ?: error("no stream")
        }.isSuccess
        toast(if (ok) "Exported $count payments" else "Couldn't save the backup")
    }

    private suspend fun importBackup(uri: Uri) {
        val message = try {
            val text = contentResolver.openInputStream(uri)?.use { it.readBytes().decodeToString() } ?: error("no stream")
            val (rows, extras) = CsvBackup.readAll(text)
            val added = spendApp.repository.importBackup(rows, extras)
            val settings = com.shubham.spendtracker.data.SettingsBackup.restore(this, extras)
            "Restored $added payments" + (if (settings > 0) " and your settings" else "") + if (rows.size > added) " (${rows.size - added} were already here)" else ""
        } catch (e: IllegalArgumentException) {
            "That file isn't a Spend Tracker backup"
        } catch (e: Exception) {
            "Couldn't read the backup"
        }
        toast(message)
    }

    /** Reads a bank statement the user picked and adds the payments that aren't recorded yet. */
    private suspend fun importStatement(uri: Uri) {
        withContext(Dispatchers.Main) { imports.statementName = "statement" }
        val (bytes, name) = try {
            val data = contentResolver.openInputStream(uri)?.use { it.readBytes() } ?: error("no stream")
            val displayName = runCatching {
                contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull()
            if (displayName != null) withContext(Dispatchers.Main) { imports.statementName = displayName }
            data to displayName
        } catch (_: Exception) {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { imports.statementName = null }
            toast("Couldn't read the statement")
            return
        }
        importStatementBytes(bytes, name, password = null)
    }

    private suspend fun importStatementBytes(bytes: ByteArray, name: String?, password: String?) {
        val message = try {
            val statement = com.shubham.spendtracker.statement.StatementParser.parse(com.shubham.spendtracker.statement.SheetFile.read(bytes, password), name)
            var savedTo: String? = null
            val plan = spendApp.repository.importStatement(statement) { rows ->
                savedTo = com.shubham.spendtracker.data.RemovedRowsBackup.save(this, rows, "removed-statement-copies")
                savedTo != null
            }
            com.shubham.spendtracker.statement.StatementReminder.imported(this)
            withContext(Dispatchers.Main) { imports.pendingPdf = null }
            val added = plan.add.size
            val enriched = plan.enrich.size
            val copies = plan.removedCopies
            val stale = plan.stale.size
            // A toast shows two lines at most, so this stays short.
            val cleaned = buildList {
                if (copies > 0) add("$copies duplicate${if (copies == 1) "" else "s"} removed")
                if (stale > 0) add("$stale old ${if (stale == 1) "row" else "rows"} cleared")
                if (isNotEmpty() && savedTo != null) add(if (savedTo.orEmpty().startsWith("Downloads")) "copy in Downloads" else "copy saved")
            }.joinToString(" · ").let { if (it.isEmpty()) "" else " · $it" }
            when {
                added == 0 && enriched == 0 -> "All ${plan.alreadyHere} payments were already here"
                added == 0 -> "All ${plan.alreadyHere} payments were already here · updated $enriched with account or ref"
                else -> "Added $added ${if (added == 1) "payment" else "payments"} from your ${plan.bank ?: "bank"} statement · ${plan.alreadyHere} were already here"
            } + cleaned
        } catch (e: com.shubham.spendtracker.statement.PdfPasswordRequired) {
            withContext(Dispatchers.Main) { imports.pendingPdf = ImportState.PendingPdfPassword(bytes, name, e.wrongPassword) }
            return
        } catch (e: IllegalArgumentException) {
            withContext(Dispatchers.Main) { imports.pendingPdf = null }
            e.message ?: "That file isn't a statement this app can read"
        } catch (e: Exception) {
            withContext(Dispatchers.Main) { imports.pendingPdf = null }
            "Couldn't read the statement"
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { imports.statementName = null }
        }
        toast(message)
    }

    /**
     * Reads Google Pay's history from a Google Takeout export and names payments known here only by a UPI ID.
     * Adds no payments.
     */
    private suspend fun importGooglePayHistory(uri: Uri) {
        withContext(Dispatchers.Main) { imports.takeoutName = "Google Pay export" }
        val message = try {
            val name = runCatching {
                contentResolver.query(uri, arrayOf(android.provider.OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c -> if (c.moveToFirst()) c.getString(0) else null }
            }.getOrNull()
            if (name != null) withContext(Dispatchers.Main) { imports.takeoutName = name }
            val entries = contentResolver.openInputStream(uri)?.use { stream ->
                com.shubham.spendtracker.takeout.GooglePayTakeout.read(stream, name)
            } ?: error("no stream")
            val r = spendApp.repository.importGooglePayNames(entries)
            // A toast shows two lines at most, so this stays short.
            when {
                r.named > 0 -> "Named ${r.named} ${if (r.named == 1) "payment" else "payments"} (${r.payees} ${if (r.payees == 1) "payee" else "payees"}) from Google Pay" +
                    (if (r.categorized > 0) " · ${r.categorized} filed" else "")
                r.matched > 0 -> "Matched ${r.matched} Google Pay payments · none needed a name"
                else -> "Read ${r.entries} Google Pay payments · none matched a payment here"
            }
        } catch (e: IllegalArgumentException) {
            e.message ?: "That isn't a Google Pay history file"
        } catch (_: Exception) {
            "Couldn't read the Google Pay history"
        } finally {
            withContext(kotlinx.coroutines.NonCancellable + Dispatchers.Main) { imports.takeoutName = null }
        }
        toast(message)
    }

    private suspend fun toast(text: String) = withContext(Dispatchers.Main) {
        Toast.makeText(applicationContext, text, Toast.LENGTH_LONG).show()
    }

    companion object {
        private const val PREFS = "spend"
        private const val KEY_PARSER_VERSION = "parser_version"
        private const val KEY_NOTIF_PARSER_VERSION = "notif_parser_version"
        private const val KEY_COPIES_REPAIRED = "copies_repaired"
        private const val COPIES_REPAIR = 1
        private const val KEY_STATEMENT_REPAIRED = "statement_self_repaired"
        private const val STATEMENT_REPAIR = 1
        private const val KEY_OTHER_RECHECKED = "other_rechecked"
        private const val OTHER_RECHECK = 2
        private const val KEY_HANDLES_LINKED = "payee_handles_linked"
        private const val HANDLES_LINK = 1
        private const val KEY_WALLET_TOPUPS = "wallet_topups_marked"
        private const val WALLET_TOPUPS = 1
        private const val KEY_PAYEES_RESOLVED = "statement_payees_resolved"
        private const val KEY_SMS_REREAD = "stored_sms_reread"
        private const val SMS_REREAD = 1
        private const val KEY_COPIES_REMOVED = "statement_copies_removed"
        private const val COPIES_REMOVE = 2
        private const val PAYEES_RESOLVE = 1
        private const val SPLASH_MIN_MS = 750L
        private const val SPLASH_EXIT_MS = 320L
        private const val SMS_PROMPT_SKIPPED_MS = 500L

        // Bottom tabs.
        private const val TAB_OVERVIEW = 0
        private const val TAB_PAYMENTS = 1
        private const val TAB_SPLITS = 2
        private const val TAB_BUDGETS = 3

        // Bump when the SMS parser improves so existing imports are re-parsed once.
        private const val PARSER_VERSION = 18

        // From this parser version on, renames are stored as they're made, so none need inferring from old rows.
        private const val RENAMES_REMEMBERED = 18

        // Bump when NotificationParser improves, so stored notifications are re-read once even without SMS access.
        private const val NOTIF_PARSER_VERSION = 1

        fun hasSms(context: Context) =
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_SMS) == PackageManager.PERMISSION_GRANTED

        // One backfill at a time per process (the activity can be recreated while one is running).
        private val backfillRunning = java.util.concurrent.atomic.AtomicBoolean(false)

        /**
         * Once per install: removes payments recorded twice by restoring a backup after the inbox re-scan
         * (fixed in 1.3.1). Runs again only if [COPIES_REPAIR] is bumped.
         */
        fun removeCopiesOnce(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getInt(KEY_COPIES_REPAIRED, 0) >= COPIES_REPAIR) return
            val app = context.spendApp
            app.appScope.launch {
                val removed = app.repository.removeCopies()
                prefs.edit().putInt(KEY_COPIES_REPAIRED, COPIES_REPAIR).apply()
                if (removed > 0) withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Removed $removed payments that were counted twice", Toast.LENGTH_LONG).show()
                }
            }
        }

        /**
         * Once per install: removes broken statement rows from pre-fix PDF imports and restores
         * payments that were falsely marked Self transfer because of them.
         */
        fun repairStatementSelfTransfersOnce(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getInt(KEY_STATEMENT_REPAIRED, 0) >= STATEMENT_REPAIR) return
            val app = context.spendApp
            app.appScope.launch {
                var savedTo: String? = null
                var removed = 0
                var copyFailed = false
                val fixed = app.repository.repairStatementSelfTransfers { rows ->
                    savedTo = com.shubham.spendtracker.data.RemovedRowsBackup.save(context, rows, "removed-statement-copies")
                    copyFailed = savedTo == null
                    if (!copyFailed) removed = rows.size
                    !copyFailed
                }
                if (copyFailed) return@launch // nothing was removed; the next launch tries again
                prefs.edit().putInt(KEY_STATEMENT_REPAIRED, STATEMENT_REPAIR).apply()
                if (fixed > 0) {
                    com.shubham.spendtracker.widget.SpendWidget.refresh(context)
                }
                if (removed > 0) {
                    val where = savedTo
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            "Removed $removed duplicate statement ${if (removed == 1) "payment" else "payments"}" +
                                (where?.let { ". A copy is saved in $it" } ?: ""),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        }

        /** Once per [OTHER_RECHECK]: payments left in "Other" are filed again by the current category rules. */
        fun recategoriseOtherOnce(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getInt(KEY_OTHER_RECHECKED, 0) >= OTHER_RECHECK) return
            val app = context.spendApp
            app.appScope.launch {
                val changed = app.repository.recategoriseOther()
                prefs.edit().putInt(KEY_OTHER_RECHECKED, OTHER_RECHECK).apply()
                if (changed > 0) com.shubham.spendtracker.widget.SpendWidget.refresh(context)
            }
        }

        /** Once per [HANDLES_LINK]: a personal UPI ID that spells a person's name joins that person's other payments. */
        fun linkPayeeHandlesOnce(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getInt(KEY_HANDLES_LINKED, 0) >= HANDLES_LINK) return
            val app = context.spendApp
            app.appScope.launch {
                app.repository.learnPayeeNamesFromHistory()
                prefs.edit().putInt(KEY_HANDLES_LINKED, HANDLES_LINK).apply()
            }
        }

        /** Once per [WALLET_TOPUPS]: money loaded into the user's own UPI wallet stops counting as spending and income. */
        fun markWalletTopUpsOnce(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getInt(KEY_WALLET_TOPUPS, 0) >= WALLET_TOPUPS) return
            val app = context.spendApp
            app.appScope.launch {
                val changed = app.repository.markWalletTopUps()
                prefs.edit().putInt(KEY_WALLET_TOPUPS, WALLET_TOPUPS).apply()
                if (changed > 0) com.shubham.spendtracker.widget.SpendWidget.refresh(context)
            }
        }

        /** Once per [COPIES_REMOVE]: removes statement rows that earlier imports added beside the SMS for the same payment. */
        fun removeStatementCopiesOnce(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getInt(KEY_COPIES_REMOVED, 0) >= COPIES_REMOVE) return
            val app = context.spendApp
            app.appScope.launch {
                var savedTo: String? = null
                var copyFailed = false
                val removed = app.repository.removeStatementCopies { rows ->
                    savedTo = com.shubham.spendtracker.data.RemovedRowsBackup.save(context, rows, "removed-statement-copies")
                    copyFailed = savedTo == null
                    !copyFailed
                }
                if (copyFailed) return@launch // nothing was removed; the next launch tries again
                prefs.edit().putInt(KEY_COPIES_REMOVED, COPIES_REMOVE).apply()
                if (removed > 0) {
                    com.shubham.spendtracker.widget.SpendWidget.refresh(context)
                    val where = savedTo
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            context,
                            "Removed $removed duplicate statement ${if (removed == 1) "payment" else "payments"}" +
                                (where?.let { ". A copy is saved in $it" } ?: ""),
                            Toast.LENGTH_LONG,
                        ).show()
                    }
                }
            }
        }

        /** Once per [SMS_REREAD]: payments stored from SMS by older versions get this version's parser fixes. */
        fun rereadStoredSmsOnce(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getInt(KEY_SMS_REREAD, 0) >= SMS_REREAD) return
            val app = context.spendApp
            app.appScope.launch {
                val done = app.repository.rereadStoredSms { rows ->
                    com.shubham.spendtracker.data.RemovedRowsBackup.save(context, rows, "removed-mandate-notices") != null
                }
                if (done.copyFailed) return@launch // nothing was changed; the next launch tries again
                prefs.edit().putInt(KEY_SMS_REREAD, SMS_REREAD).apply()
                if (done.removed + done.changed > 0) com.shubham.spendtracker.widget.SpendWidget.refresh(context)
            }
        }

        /** Once per install: fills in UPI IDs that earlier statement imports left cut short. */
        fun resolveTruncatedPayeesOnce(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getInt(KEY_PAYEES_RESOLVED, 0) >= PAYEES_RESOLVE) return
            val app = context.spendApp
            app.appScope.launch {
                app.repository.resolveTruncatedPayees()
                prefs.edit().putInt(KEY_PAYEES_RESOLVED, PAYEES_RESOLVE).apply()
            }
        }

        /**
         * Re-reads stored UPI app notifications once per [NOTIF_PARSER_VERSION], with or without SMS access,
         * so a fixed notification parser also cleans up notification-only installs.
         */
        fun reparseNotificationsOnce(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            if (prefs.getInt(KEY_NOTIF_PARSER_VERSION, 0) >= NOTIF_PARSER_VERSION) return
            val app = context.spendApp
            app.appScope.launch {
                app.repository.reparseNotifications()
                prefs.edit().putInt(KEY_NOTIF_PARSER_VERSION, NOTIF_PARSER_VERSION).apply()
            }
        }

        /** Imports the last 90 days of bank SMS on first grant, and again after a parser upgrade. */
        fun backfillOnce(context: Context) {
            val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            val done = prefs.getInt(KEY_PARSER_VERSION, if (prefs.getBoolean("backfilled", false)) 1 else 0)
            if (done >= PARSER_VERSION || !backfillRunning.compareAndSet(false, true)) return
            val app = context.spendApp
            app.appScope.launch {
                val found = try {
                    if (done > 0) {
                        // Read first: if the inbox can't be read, nothing is cleared.
                        val inInbox = InboxBackfill.messages(context)
                        // Before the re-scan, so payments it records again get the names too (16).
                        app.repository.learnPayeeNamesFromHistory(inferRenames = done < RENAMES_REMEMBERED)
                        app.repository.clearSmsImports(InboxBackfill.windowStart(), inInbox)
                        app.repository.reparseNotifications()
                    }
                    InboxBackfill.run(context).also {
                        // Only mark done once the re-scan finished: if the app is killed midway,
                        // the next launch runs it again instead of leaving cleared rows missing.
                        prefs.edit().putInt(KEY_PARSER_VERSION, PARSER_VERSION).apply()
                    }
                } catch (e: Exception) {
                    // Not marked done, so the next launch tries again.
                    IngestLog.error(context, "InboxBackfill", e)
                    return@launch
                } finally {
                    backfillRunning.set(false)
                }
                withContext(Dispatchers.Main) {
                    Toast.makeText(context, "Imported $found payments from SMS", Toast.LENGTH_LONG).show()
                }
            }
        }
    }
}

/** versionName from the package, for the Settings footer. */
private object BuildConfigVersion {
    fun name(context: Context): String =
        runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull() ?: ""
}

package com.shubham.spendtracker

import android.app.Application
import android.content.Context
import com.shubham.spendtracker.data.AppDatabase
import com.shubham.spendtracker.data.AppSettings
import com.shubham.spendtracker.data.DailyLimit
import com.shubham.spendtracker.data.TransactionRepository
import com.shubham.spendtracker.ingest.CrashReporter
import com.shubham.spendtracker.insights.MonthlySummaryWorker
import com.shubham.spendtracker.widget.SpendWidget
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.launch

class SpendApp : Application() {
    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    val repository by lazy { TransactionRepository(AppDatabase.create(this).transactions()) }

    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
        com.shubham.spendtracker.statement.PdfReader.register(this)
        AppSettings.values(this) // loads privacy mode before anything is drawn (widget included)
        MonthlySummaryWorker.schedule(this)
        // Any payment, split, category change or limit change redraws the home screen widget (debounced across batch imports).
        @OptIn(FlowPreview::class)
        appScope.launch {
            combine(repository.transactions, repository.splits, DailyLimit.limit(this@SpendApp), AppSettings.values(this@SpendApp)) { _, _, _, _ -> }
                .debounce(150)
                .collect { SpendWidget.refresh(this@SpendApp) }
        }
    }
}

val Context.spendApp: SpendApp get() = applicationContext as SpendApp

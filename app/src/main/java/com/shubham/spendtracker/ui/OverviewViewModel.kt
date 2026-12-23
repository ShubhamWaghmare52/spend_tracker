package com.shubham.spendtracker.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.shubham.spendtracker.data.DismissedGaps
import com.shubham.spendtracker.data.DismissedRecurring
import com.shubham.spendtracker.data.Paybacks
import com.shubham.spendtracker.insights.AccountBalance
import com.shubham.spendtracker.insights.BalanceGap
import com.shubham.spendtracker.insights.Balances
import com.shubham.spendtracker.insights.MonthFlow
import com.shubham.spendtracker.insights.RecurringDetector
import com.shubham.spendtracker.insights.RecurringPayment
import com.shubham.spendtracker.insights.Savings
import com.shubham.spendtracker.insights.Upcoming
import com.shubham.spendtracker.insights.UpcomingPayment
import com.shubham.spendtracker.insights.WrapStats
import com.shubham.spendtracker.insights.Wrapped
import com.shubham.spendtracker.spendApp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDate
import java.time.YearMonth

/** The Overview's heavier sums, worked out off the main thread whenever payments change (or the day does). */
data class OverviewInsights(
    val today: LocalDate = LocalDate.now(),
    val balances: List<AccountBalance> = emptyList(),
    val upcoming: List<UpcomingPayment> = emptyList(),
    val gaps: List<BalanceGap> = emptyList(),
    val savings: List<MonthFlow> = emptyList(),
    val recurring: List<RecurringPayment> = emptyList(),
    val review: WrapStats? = null,
    val unsorted: Int = 0,
)

class OverviewViewModel(app: Application) : AndroidViewModel(app) {
    private val today = flow {
        while (true) {
            emit(LocalDate.now())
            delay(60_000)
        }
    }.distinctUntilChanged()

    val insights: StateFlow<OverviewInsights> = combine(
        combine(app.spendApp.repository.transactions, app.spendApp.repository.splits) { txns, splits -> txns to Paybacks.counted(txns, splits) },
        app.spendApp.repository.upcoming,
        DismissedGaps.keys(app).filterNotNull(),
        DismissedRecurring.keys(app).filterNotNull(),
        today,
    ) { (txns, counted), notices, dismissedGaps, dismissedRecurring, day ->
        val now = System.currentTimeMillis()
        val balances = Balances.latest(txns)
        OverviewInsights(
            today = day,
            balances = balances,
            upcoming = Upcoming.pending(notices, txns, balances, now),
            gaps = Balances.gaps(txns, since = now - 30L * 24 * 60 * 60 * 1000).filter { g -> dismissedGaps.none(g::sameAs) }.take(3),
            savings = Savings.lastMonths(counted, YearMonth.from(day)),
            recurring = RecurringDetector.detect(txns, day, dismissed = dismissedRecurring),
            review = Wrapped.compute(counted, Wrapped.monthFor(day)),
            unsorted = uncategorisedCount(txns),
        )
    }.flowOn(Dispatchers.Default).stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), OverviewInsights())
}

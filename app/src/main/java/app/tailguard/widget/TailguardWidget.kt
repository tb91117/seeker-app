package app.tailguard.widget

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.view.View
import android.widget.RemoteViews
import app.tailguard.AppGraph
import app.tailguard.MainActivity
import app.tailguard.R
import app.tailguard.alerts.WatchScheduler
import app.tailguard.domain.RiskEngine
import app.tailguard.domain.WidgetModel

/**
 * The home-screen widget (classic RemoteViews, no extra library): the last wallet X-ray's exit value next to the
 * screen value, the riskiest holding, the watchlist's latest alert, and when each was checked. Tapping it opens
 * the X-ray (or the riskiest token's card); the refresh button runs the watchlist check now.
 */
class TailguardWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        WidgetUpdater.render(context, appWidgetManager, appWidgetIds, checking = false)
    }

    override fun onEnabled(context: Context) {
        WatchScheduler.sync(context)
    }

    override fun onReceive(context: Context, intent: Intent) {
        super.onReceive(context, intent)
        if (intent.action == ACTION_REFRESH) {
            val watching = AppGraph.watchStore(context).items.value.isNotEmpty()
            WidgetUpdater.update(context, checking = watching)
            if (watching) WatchScheduler.runNow(context)
        }
    }

    companion object {
        const val ACTION_REFRESH = "app.tailguard.widget.REFRESH"
    }
}

object WidgetUpdater {
    private const val VALUE_GREEN = 0xFF7DDB9A.toInt()
    private const val VALUE_AMBER = 0xFFFFB951.toInt()
    private const val VALUE_RED = 0xFFFFB4AB.toInt()
    private const val TEXT = 0xFFFFFFFF.toInt()

    /** Redraws every Tailguard widget on the home screen (no-op when none is placed). */
    fun update(context: Context, checking: Boolean = false) {
        val manager = AppWidgetManager.getInstance(context) ?: return
        val ids = manager.getAppWidgetIds(ComponentName(context, TailguardWidget::class.java))
        if (ids.isNotEmpty()) render(context, manager, ids, checking)
    }

    fun render(context: Context, manager: AppWidgetManager, ids: IntArray, checking: Boolean) {
        val store = AppGraph.watchStore(context)
        val xray = store.xray.value
        val lines = WidgetModel.lines(xray, store.items.value, System.currentTimeMillis())
        val views = RemoteViews(context.packageName, R.layout.widget_tailguard)
        val flags = PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT

        views.setTextViewText(R.id.widget_label, lines.label)
        views.setTextViewText(R.id.widget_value, lines.value)
        views.setTextColor(
            R.id.widget_value,
            when {
                lines.haircutPct == null -> TEXT
                lines.haircutPct >= 10 -> VALUE_RED
                lines.haircutPct >= 2 -> VALUE_AMBER
                else -> VALUE_GREEN
            },
        )
        views.setTextViewText(R.id.widget_detail, lines.detail)
        if (lines.riskiest != null) {
            views.setViewVisibility(R.id.widget_riskiest, View.VISIBLE)
            views.setTextViewText(R.id.widget_riskiest, lines.riskiest)
            views.setTextColor(
                R.id.widget_riskiest,
                when (lines.riskiestVerdict) {
                    RiskEngine.Verdict.HIGH_RISK -> VALUE_RED
                    RiskEngine.Verdict.CAUTION -> VALUE_AMBER
                    null -> TEXT
                    else -> if (lines.riskiestMint == null) VALUE_GREEN else VALUE_AMBER
                },
            )
        } else {
            views.setViewVisibility(R.id.widget_riskiest, View.GONE)
        }
        views.setTextViewText(R.id.widget_watch, lines.watch)
        views.setTextViewText(R.id.widget_footer, if (checking) "Checking the watchlist…" else lines.footer)

        val openApp = xray?.let { MainActivity.openXrayIntent(context, it.address, it.sample) } ?: MainActivity.homeIntent(context)
        views.setOnClickPendingIntent(R.id.widget_root, PendingIntent.getActivity(context, 1, openApp, flags))
        views.setOnClickPendingIntent(R.id.widget_watch, PendingIntent.getActivity(context, 2, MainActivity.homeIntent(context), flags))
        lines.riskiestMint?.let { mint ->
            views.setOnClickPendingIntent(R.id.widget_riskiest, PendingIntent.getActivity(context, 3, MainActivity.openTokenIntent(context, mint), flags))
        }
        val refresh = Intent(context, TailguardWidget::class.java).setAction(TailguardWidget.ACTION_REFRESH)
        views.setOnClickPendingIntent(R.id.widget_refresh, PendingIntent.getBroadcast(context, 4, refresh, flags))

        manager.updateAppWidget(ids, views)
    }
}

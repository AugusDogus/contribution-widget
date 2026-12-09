package dev.augie.contributions

import android.app.Activity
import android.appwidget.AppWidgetManager
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.format.DateUtils
import android.view.View
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import java.time.LocalDate

/**
 * Chooses the GitHub user the widget shows. The launcher opens it when the
 * widget is added (and from the widget's settings); the app icon opens it too.
 * Saving checks the account with GitHub first, so a typo or a network problem
 * shows here instead of as a blank widget.
 */
class SetupActivity : Activity() {
    private var widgetId = AppWidgetManager.INVALID_APPWIDGET_ID
    private lateinit var input: EditText
    private lateinit var message: TextView
    private lateinit var save: Button

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        widgetId = intent?.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
            ?: AppWidgetManager.INVALID_APPWIDGET_ID
        // Backing out of setup for a new widget tells the launcher not to place it.
        setResult(RESULT_CANCELED, result())
        setContentView(R.layout.activity_setup)
        padForSystemBars(findViewById(R.id.root))

        input = findViewById(R.id.username)
        message = findViewById(R.id.message)
        save = findViewById(R.id.save)
        findViewById<View>(R.id.add_hint).visibility = if (fromWidget()) View.GONE else View.VISIBLE
        syncSummary()?.let {
            findViewById<TextView>(R.id.sync_status).apply {
                text = it
                visibility = View.VISIBLE
            }
        }

        AnimationLog.last(this)?.let { report ->
            findViewById<View>(R.id.report).visibility = View.VISIBLE
            findViewById<TextView>(R.id.report_text).text = report
            findViewById<View>(R.id.copy_report).setOnClickListener {
                getSystemService(ClipboardManager::class.java)
                    .setPrimaryClip(ClipData.newPlainText(getString(R.string.report_title), report))
                Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show()
            }
        }

        Store(this).login()?.let {
            input.setText(it.value)
            input.setSelection(it.value.length)
        }
        save.setOnClickListener { submit() }
        input.setOnEditorActionListener { _, action, _ ->
            (action == EditorInfo.IME_ACTION_DONE).also { if (it) submit() }
        }
    }

    /** Null before setup, when there's nothing to report. */
    private fun syncSummary(): String? {
        val store = Store(this)
        val login = store.login() ?: return null
        val ago = { at: java.time.Instant ->
            DateUtils.getRelativeTimeSpanString(at.toEpochMilli(), System.currentTimeMillis(), DateUtils.MINUTE_IN_MILLIS)
        }
        return when (val status = store.status()) {
            SyncStatus.Never -> "Showing ${login.value}. Not synced yet."
            is SyncStatus.Synced -> "Showing ${login.value}. Last synced ${ago(status.at)}."
            is SyncStatus.Failed -> "Showing ${login.value}. Last sync failed: ${status.reason}" +
                (status.lastSuccess?.let { " Last success ${ago(it)}." } ?: "")
        }
    }

    private fun fromWidget() = widgetId != AppWidgetManager.INVALID_APPWIDGET_ID

    private fun result() = Intent().putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, widgetId)

    private fun submit() {
        when (val parsed = GitHubLogin.parse(input.text.toString())) {
            is GitHubLogin.Parsed.Invalid -> show(parsed.reason, isError = true)
            is GitHubLogin.Parsed.Valid -> check(parsed.login)
        }
    }

    private fun check(login: GitHubLogin) {
        setBusy(true)
        show(getString(R.string.setup_checking), isError = false)
        Thread({
            val fetched = GitHub.year(login, LocalDate.now().year)
            runOnUiThread {
                if (isFinishing || isDestroyed) return@runOnUiThread
                setBusy(false)
                when (fetched) {
                    is FetchResult.Fetched -> finishWith(login)
                    is FetchResult.UserNotFound -> show(Sync.noSuchUser(login), isError = true)
                    is FetchResult.Failed ->
                        show("${fetched.reason} Nothing was saved; check your connection and try again.", isError = true)
                }
            }
        }, "setup-check").start()
    }

    private fun finishWith(login: GitHubLogin) {
        Store(this).setLogin(login)
        Refresh.schedule(this)
        // The first load plays sonar from the widget's center until the grid ripples in.
        ContributionWidget.renderAll(this, ContributionWidget.Motion.Still(Scene.Waiting(TapPoint.CENTER, phase = 0f)))
        ContributionWidget.tapCenter(this)
        setResult(RESULT_OK, result())
        if (!fromWidget()) Toast.makeText(this, "Showing ${login.value}'s contributions", Toast.LENGTH_SHORT).show()
        finish()
    }

    private fun setBusy(busy: Boolean) {
        save.isEnabled = !busy
        input.isEnabled = !busy
    }

    private fun show(text: String, isError: Boolean) {
        message.text = text
        message.setTextColor(getColor(if (isError) R.color.error else R.color.fg_2))
        message.visibility = View.VISIBLE
    }

    /** Apps targeting Android 15+ draw edge to edge, so keep content clear of the bars and keyboard. */
    private fun padForSystemBars(root: View) {
        root.setOnApplyWindowInsetsListener { view, insets ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                val bars = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.ime())
                view.setPadding(bars.left, bars.top, bars.right, bars.bottom)
            } else {
                @Suppress("DEPRECATION")
                view.setPadding(
                    insets.systemWindowInsetLeft,
                    insets.systemWindowInsetTop,
                    insets.systemWindowInsetRight,
                    insets.systemWindowInsetBottom,
                )
            }
            insets
        }
    }
}

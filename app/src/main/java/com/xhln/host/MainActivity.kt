package com.xhln.host

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.ColorDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import com.google.android.material.button.MaterialButton
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import com.google.android.material.textfield.TextInputEditText

/**
 * Control panel for the XHLN Companion Server (XML Hybrid Layout Native Previewer).
 * Uses an expressive Material 3 layout with an organic amoeba status hero and an Info/Privacy modal.
 */
class MainActivity : AppCompatActivity() {
    private lateinit var amoebaStatus: AmoebaStatusView
    private lateinit var viewStatusDot: View
    private lateinit var tvStatus: TextView
    private lateinit var tvStatusHint: TextView
    private lateinit var tvEndpoint: TextView
    private lateinit var etPort: TextInputEditText
    private lateinit var btnToggle: MaterialButton
    private lateinit var btnInfo: MaterialButton
    private lateinit var tvToken: TextView
    private lateinit var btnCopy: MaterialButton
    private lateinit var btnRegen: MaterialButton
    private lateinit var tvStats: TextView
    private lateinit var tvLastError: TextView

    private val uiHandler = Handler(Looper.getMainLooper())
    private val refreshRunnable = object : Runnable {
        override fun run() {
            updateUi()
            uiHandler.postDelayed(this, 800L)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        amoebaStatus = findViewById(R.id.amoebaStatus)
        viewStatusDot = findViewById(R.id.viewStatusDot)
        tvStatus = findViewById(R.id.tvStatus)
        tvStatusHint = findViewById(R.id.tvStatusHint)
        tvEndpoint = findViewById(R.id.tvEndpoint)
        etPort = findViewById(R.id.etPort)
        btnToggle = findViewById(R.id.btnToggleServer)
        btnInfo = findViewById(R.id.btnInfo)
        tvToken = findViewById(R.id.tvToken)
        btnCopy = findViewById(R.id.btnCopyToken)
        btnRegen = findViewById(R.id.btnRegenerateToken)
        tvStats = findViewById(R.id.tvStats)
        tvLastError = findViewById(R.id.tvLastError)

        etPort.setText(TokenStore.getPort(this).toString())
        tvToken.text = TokenStore.getOrCreateToken(this)

        btnInfo.setOnClickListener { showInfoModal() }

        btnToggle.setOnClickListener {
            if (ServerService.isRunning) {
                val stopIntent = Intent(this, ServerService::class.java).apply {
                    action = ServerService.ACTION_STOP
                }
                startService(stopIntent)
            } else {
                val port = etPort.text?.toString()?.toIntOrNull()?.takeIf { it in 1..65535 }
                    ?: TokenStore.DEFAULT_PORT
                TokenStore.setPort(this, port)
                val startIntent = Intent(this, ServerService::class.java).apply {
                    action = ServerService.ACTION_START
                    putExtra(ServerService.EXTRA_PORT, port)
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                    startForegroundService(startIntent)
                } else {
                    startService(startIntent)
                }
            }
            uiHandler.postDelayed({ updateUi() }, 250L)
        }

        btnCopy.setOnClickListener {
            val token = TokenStore.getOrCreateToken(this)
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText("XHLN Token", token))
            Toast.makeText(this, "Token copied", Toast.LENGTH_SHORT).show()
        }

        btnRegen.setOnClickListener {
            val next = TokenStore.regenerateToken(this)
            tvToken.text = next
            Toast.makeText(this, "New token generated", Toast.LENGTH_SHORT).show()
        }

        updateUi()
    }

    private fun showInfoModal() {
        val view = layoutInflater.inflate(R.layout.dialog_info, null)
        val dialog = MaterialAlertDialogBuilder(this)
            .setView(view)
            .create()

        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
        }
        view.background = ContextCompat.getDrawable(this, R.drawable.bg_info_dialog)
        view.findViewById<MaterialButton>(R.id.btnCloseInfo).setOnClickListener {
            dialog.dismiss()
        }
        val maxW = (resources.displayMetrics.widthPixels * 0.90f).toInt()
        val maxScrollH = (resources.displayMetrics.heightPixels * 0.52f).toInt()
        val scroll = view.findViewById<View>(R.id.scrollInfo)
        scroll?.let { s ->
            s.measure(
                View.MeasureSpec.makeMeasureSpec(maxW - (44 * resources.displayMetrics.density).toInt(), View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
            )
            if (s.measuredHeight > maxScrollH) {
                val lp = s.layoutParams
                lp.height = maxScrollH
                s.layoutParams = lp
            }
        }
        dialog.show()
        dialog.window?.setLayout(maxW, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    override fun onResume() {
        super.onResume()
        uiHandler.post(refreshRunnable)
    }

    override fun onPause() {
        uiHandler.removeCallbacks(refreshRunnable)
        super.onPause()
    }

    private fun updateUi() {
        val running = ServerService.isRunning
        val port = if (running) ServerService.activePort else TokenStore.getPort(this)
        val statusColor = ContextCompat.getColor(this, if (running) R.color.status_green else R.color.status_red)
        val btnBgColor = if (running) {
            ContextCompat.getColor(this, R.color.status_red)
        } else {
            ContextCompat.getColor(this, R.color.md_primary)
        }
        val btnFgColor = if (running) {
            Color.WHITE
        } else {
            ContextCompat.getColor(this, R.color.md_on_primary)
        }

        amoebaStatus.setRunning(running)
        viewStatusDot.backgroundTintList = ColorStateList.valueOf(statusColor)
        tvStatus.text = getString(if (running) R.string.status_running else R.string.status_stopped)
        tvStatus.setTextColor(statusColor)
        tvStatusHint.text = getString(if (running) R.string.status_ready_hint else R.string.status_stopped_hint)
        tvEndpoint.text = "http://127.0.0.1:$port"

        btnToggle.text = getString(if (running) R.string.btn_stop else R.string.btn_start)
        btnToggle.backgroundTintList = ColorStateList.valueOf(btnBgColor)
        btnToggle.setTextColor(btnFgColor)
        btnToggle.iconTint = ColorStateList.valueOf(btnFgColor)
        btnToggle.setIconResource(if (running) R.drawable.ic_stop else R.drawable.ic_play)

        tvStats.text = "Renders: ${ServerService.totalRenders}  ·  Last: ${ServerService.lastRenderMs} ms"
        val err = ServerService.lastError?.takeIf { it.isNotBlank() }
        tvLastError.text = err ?: "No errors"
        tvLastError.setTextColor(
            ContextCompat.getColor(this, if (err != null) R.color.status_red else R.color.md_text_secondary)
        )
    }
}

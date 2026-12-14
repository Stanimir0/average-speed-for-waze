package com.avgspeed.companion.ui

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.avgspeed.companion.CompanionApp
import com.avgspeed.companion.R
import com.google.android.material.dialog.MaterialAlertDialogBuilder
import kotlinx.coroutines.async
import kotlinx.coroutines.launch

/** Confirmation for the notification's Reset action. Not exported. */
class ResetConfirmActivity : AppCompatActivity() {
    private var dialog: AlertDialog? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        dialog = MaterialAlertDialogBuilder(this)
            .setTitle(R.string.reset_question)
            .setMessage(R.string.reset_explanation)
            .setPositiveButton(R.string.action_reset_confirm) { _, _ -> confirm() }
            .setNegativeButton(android.R.string.cancel) { _, _ -> finish() }
            .setOnCancelListener { finish() }
            .show()
    }

    override fun onDestroy() {
        dialog?.setOnCancelListener(null)
        dialog?.dismiss()
        super.onDestroy()
    }

    private fun confirm() {
        val app = application as CompanionApp
        val result = app.appScope.async { app.controller.reset() }
        lifecycleScope.launch {
            val saved = result.await()
            val message = getString(if (saved) R.string.reset_done else R.string.reset_failed)
            Toast.makeText(app, message, Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    companion object {
        fun intent(context: Context): Intent = Intent(context, ResetConfirmActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK)
    }
}

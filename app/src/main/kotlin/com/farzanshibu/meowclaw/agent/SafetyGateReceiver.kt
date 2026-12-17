package com.farzanshibu.meowclaw.agent

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import com.farzanshibu.meowclaw.graph

/** Receives the "Confirm" / "Cancel" action taps from the safety-gate notification. */
class SafetyGateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val approved = intent.getBooleanExtra("approved", false)
        if (approved) context.graph.safetyGate.approve()
        else context.graph.safetyGate.reject()
    }
}

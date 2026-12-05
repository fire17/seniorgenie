package org.seniorgenie.app.call

import android.telecom.Call
import android.telecom.InCallService

/**
 * Bound by the system's Telecom stack while this app is the default dialer.
 * It forwards calls to [CallSession], which tracks the active call and runs
 * the DTMF script on it.
 */
class SeniorGenieInCallService : InCallService() {

    override fun onCallAdded(call: Call) {
        super.onCallAdded(call)
        CallSession.onCallAdded(this, call)
    }

    override fun onCallRemoved(call: Call) {
        super.onCallRemoved(call)
        CallSession.onCallRemoved(call)
    }
}

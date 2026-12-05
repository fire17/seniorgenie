package org.seniorgenie.app.call

import android.telecom.Call
import org.seniorgenie.app.script.DtmfSink

/** Sends DTMF on a live call. The runner adds the tone length and pauses between keys. */
class CallDtmfSink(private val call: Call) : DtmfSink {
    override fun startTone(key: Char) = call.playDtmfTone(key)
    override fun stopTone() = call.stopDtmfTone()
}

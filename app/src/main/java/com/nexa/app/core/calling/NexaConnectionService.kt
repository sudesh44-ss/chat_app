package com.nexa.app.core.calling

import android.os.Build
import android.telecom.Connection
import android.telecom.ConnectionRequest
import android.telecom.ConnectionService
import android.telecom.DisconnectCause
import android.telecom.PhoneAccountHandle
import androidx.annotation.RequiresApi

/**
 * Self-managed Telecom ConnectionService integrating NEXA with the Android Telecom subsystem.
 * Ensures privacy (uses uri "nexa:<peerNxId>") and automatically handles GSM cellular interruptions.
 */
@RequiresApi(Build.VERSION_CODES.O)
class NexaConnectionService : ConnectionService() {

    override fun onCreateOutgoingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ): Connection {
        val conn = NexaCallConnection()
        conn.connectionCapabilities = Connection.CAPABILITY_SUPPORT_HOLD or Connection.CAPABILITY_HOLD
        conn.setInitializing()
        conn.setActive()
        activeConnection = conn
        return conn
    }

    override fun onCreateIncomingConnection(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ): Connection {
        val conn = NexaCallConnection()
        conn.connectionCapabilities = Connection.CAPABILITY_SUPPORT_HOLD or Connection.CAPABILITY_HOLD
        conn.setRinging()
        activeConnection = conn
        return conn
    }

    override fun onCreateOutgoingConnectionFailed(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ) {
        super.onCreateOutgoingConnectionFailed(connectionManagerPhoneAccount, request)
        activeConnection = null
    }

    override fun onCreateIncomingConnectionFailed(
        connectionManagerPhoneAccount: PhoneAccountHandle?,
        request: ConnectionRequest?
    ) {
        super.onCreateIncomingConnectionFailed(connectionManagerPhoneAccount, request)
        activeConnection = null
    }

    companion object {
        var activeConnection: NexaCallConnection? = null
    }
}

class NexaCallConnection : Connection() {

    var onHoldListener: ((Boolean) -> Unit)? = null

    override fun onHold() {
        setOnHold()
        onHoldListener?.invoke(true)
    }

    override fun onUnhold() {
        setActive()
        onHoldListener?.invoke(false)
    }

    override fun onDisconnect() {
        setDisconnected(DisconnectCause(DisconnectCause.LOCAL))
        destroy()
        if (NexaConnectionService.activeConnection == this) {
            NexaConnectionService.activeConnection = null
        }
    }
}

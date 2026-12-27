/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

package org.prauga.recorder.service

import android.os.Handler
import android.os.IBinder
import android.os.Message
import android.os.Messenger
import android.os.RemoteException
import android.util.Log
import androidx.annotation.GuardedBy

/** The bound screens that follow the recording's status, timer, level and transcript. */
class RecorderClients(private val handler: Handler) {
    private class Client(val messenger: Messenger, val deathRecipient: IBinder.DeathRecipient)

    private val lock = Any()

    @GuardedBy("lock") private val clients = HashMap<IBinder, Client>()

    /** Registers [messenger]; false if its process is already gone. */
    fun register(messenger: Messenger): Boolean {
        val token = messenger.binder
        unregister(token)
        val client = Client(messenger) { unregister(token) }
        return try {
            token.linkToDeath(client.deathRecipient, 0)
            synchronized(lock) { clients[token] = client }
            true
        } catch (e: RemoteException) {
            Log.w(TAG, "Client died before registering", e)
            false
        }
    }

    fun unregister(token: IBinder) {
        val client = synchronized(lock) { clients.remove(token) } ?: return
        token.unlinkToDeath(client.deathRecipient, 0)
    }

    fun unregisterAll() {
        synchronized(lock) { clients.keys.toList() }.forEach(::unregister)
    }

    fun send(what: Int, value: Any) {
        synchronized(lock) { clients.values.toList() }.forEach { send(it.messenger, what, value) }
    }

    fun send(messenger: Messenger, what: Int, value: Any) {
        try {
            messenger.send(Message.obtain(handler, what, value))
        } catch (e: RemoteException) {
            Log.w(TAG, "Client died before a message reached it", e)
        }
    }

    private companion object {
        const val TAG = "RecorderClients"
    }
}

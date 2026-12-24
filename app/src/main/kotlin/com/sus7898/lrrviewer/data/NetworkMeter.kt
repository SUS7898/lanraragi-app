package com.sus7898.lrrviewer.data

import android.content.Context
import android.net.ConnectivityManager

/** Whether the network in use right now is metered (mobile data, a hotspot, a Wi-Fi marked as metered). */
fun interface NetworkMeter {
    fun isMetered(): Boolean
}

class AndroidNetworkMeter(private val context: Context) : NetworkMeter {
    override fun isMetered(): Boolean =
        context.getSystemService(ConnectivityManager::class.java)?.isActiveNetworkMetered ?: false
}

/** Pages to load ahead on the current network. */
fun AppSettings.prefetchCount(metered: Boolean): Int = if (metered) prefetchPagesMetered else prefetchPages

/** An update has to wait for an unmetered network, unless the user insists. */
fun AppSettings.holdsUpdateDownload(metered: Boolean): Boolean = updateOnUnmeteredOnly && metered

package io.github.nlfn.tidalwear

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.util.Log
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.wear.remote.interactions.RemoteActivityHelper

/** Opens a web link in the paired phone's browser. */
object RemoteLink {
    fun openOnPhone(context: Context, link: String) {
        val url = if (link.startsWith("http")) link else "https://$link"
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url)).addCategory(Intent.CATEGORY_BROWSABLE)
        val future = RemoteActivityHelper(context).startRemoteActivity(intent)
        future.addListener({
            val failed = runCatching { future.get() }.exceptionOrNull()
            if (failed != null) {
                Log.w("TidalWear", "could not open link on phone", failed)
                Toast.makeText(context, "Could not reach the phone. Type the code instead.", Toast.LENGTH_LONG).show()
            } else {
                Toast.makeText(context, "Check your phone", Toast.LENGTH_SHORT).show()
            }
        }, ContextCompat.getMainExecutor(context))
    }
}

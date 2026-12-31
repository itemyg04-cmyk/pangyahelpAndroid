package app.pg
import android.app.Activity
import android.content.Intent
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Bundle
import android.provider.Settings

class Main : Activity() {
  private var asked = false
  override fun onResume() {
    super.onResume()
    if (!Settings.canDrawOverlays(this)) {
      startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    } else if (!asked) {
      asked = true
      startActivityForResult(getSystemService(MediaProjectionManager::class.java).createScreenCaptureIntent(), 1)
    }
  }
  override fun onActivityResult(req: Int, res: Int, data: Intent?) {
    if (res == RESULT_OK && data != null)
      startForegroundService(Intent(this, Overlay::class.java).putExtra("res", res).putExtra("data", data))
    finish()
  }
}

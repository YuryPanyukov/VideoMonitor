package Code_SyS.videomonitor.observer

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager

class TorchController(private val context: Context) {

    fun setTorch(on: Boolean): Result<Unit> = runCatching {
        val cm = context.getSystemService(CameraManager::class.java)
            ?: error("Служба камеры недоступна")
        val withFlash = cm.cameraIdList.filter { id ->
            val chars = cm.getCameraCharacteristics(id)
            chars.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true
        }
        val back = withFlash.firstOrNull { id ->
            cm.getCameraCharacteristics(id)
                .get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        }
        val id = back ?: withFlash.firstOrNull() ?: error("На устройстве нет вспышки")
        cm.setTorchMode(id, on)
    }

}

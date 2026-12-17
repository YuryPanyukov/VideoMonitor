package Code_SyS.videomonitor.media

import android.content.Context
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager

/** Камера, доступная на телефоне-наблюдателе. */
data class CameraOption(val id: String, val name: String)

/** Список камер устройства и кодирование его для протокола. */
object CameraCatalog {

    fun list(context: Context): List<CameraOption> {
        val cm = context.getSystemService(CameraManager::class.java) ?: return emptyList()
        val ids = runCatching { cm.cameraIdList.toList() }.getOrDefault(emptyList())
        val withFacing = ids.mapNotNull { id ->
            val chars = runCatching { cm.getCameraCharacteristics(id) }.getOrNull()
                ?: return@mapNotNull null
            id to (chars.get(CameraCharacteristics.LENS_FACING) ?: -1)
        }
        val totals = withFacing.groupingBy { it.second }.eachCount()
        val seen = mutableMapOf<Int, Int>()
        return withFacing.map { (id, facing) ->
            val index = (seen[facing] ?: 0) + 1
            seen[facing] = index
            val base = when (facing) {
                CameraCharacteristics.LENS_FACING_BACK -> "Задняя камера"
                CameraCharacteristics.LENS_FACING_FRONT -> "Передняя камера"
                CameraCharacteristics.LENS_FACING_EXTERNAL -> "Внешняя камера"
                else -> "Камера"
            }
            val name = if ((totals[facing] ?: 0) > 1) "$base $index" else base
            CameraOption(id, name)
        }
    }

    fun encodePayload(cameras: List<CameraOption>, selectedId: String): Map<String, String> =
        mapOf(
            "ids" to cameras.joinToString("|") { it.id },
            "names" to cameras.joinToString("|") { it.name },
            "selected" to selectedId
        )

    fun decodePayload(payload: Map<String, String>): List<CameraOption> {
        val ids = payload["ids"]?.split("|").orEmpty()
        val names = payload["names"]?.split("|").orEmpty()
        return ids.mapIndexed { index, id ->
            CameraOption(id, names.getOrNull(index) ?: "Камера ${index + 1}")
        }.filter { it.id.isNotBlank() }
    }
}

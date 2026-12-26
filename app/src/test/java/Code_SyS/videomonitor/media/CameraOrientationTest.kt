package Code_SyS.videomonitor.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Регрессионный контракт ориентации камеры наблюдателя.
 * Не ослаблять тесты без осознанного изменения схемы transformFrame() (см. AGENTS.md).
 */
class CameraOrientationTest {

    @Test
    fun `portrait back camera frame is upright and portrait`() {
        // Задняя камера телефона в портрете: sensor=90, display=0.
        val rotation = CameraFrameTransform.frameRotation(
            sensorOrientation = 90,
            frontFacing = false,
            displayRotationDegrees = 0
        )
        assertEquals(90, rotation)
        // Буфер 640x480 повёрнут на 90 => предпросмотр должен быть портретным.
        assertEquals(0.75f, CameraFrameTransform.aspectRatio(640, 480, rotation), 0.0001f)
    }

    @Test
    fun `portrait front camera frame is upright`() {
        val rotation = CameraFrameTransform.frameRotation(
            sensorOrientation = 270,
            frontFacing = true,
            displayRotationDegrees = 0
        )
        assertEquals(270, rotation)
    }

    @Test
    fun `back camera frame rotation follows display rotation`() {
        val expected = mapOf(0 to 90, 90 to 0, 180 to 270, 270 to 180)
        expected.forEach { (display, rotation) ->
            assertEquals(
                "display=$display",
                rotation,
                CameraFrameTransform.frameRotation(90, frontFacing = false, displayRotationDegrees = display)
            )
        }
    }

    @Test
    fun `front camera frame rotation follows display rotation`() {
        val expected = mapOf(0 to 270, 90 to 0, 180 to 90, 270 to 180)
        expected.forEach { (display, rotation) ->
            assertEquals(
                "display=$display",
                rotation,
                CameraFrameTransform.frameRotation(270, frontFacing = true, displayRotationDegrees = display)
            )
        }
    }

    @Test
    fun `frame rotation is always a right angle`() {
        for (sensor in listOf(0, 90, 180, 270)) {
            for (display in listOf(0, 90, 180, 270)) {
                for (front in listOf(false, true)) {
                    val rotation = CameraFrameTransform.frameRotation(sensor, front, display)
                    assertTrue("rotation=$rotation", rotation in listOf(0, 90, 180, 270))
                }
            }
        }
    }

    @Test
    fun `texture transform undoes os sensor orientation and front mirror`() {
        // Camera2 уже применил +90/+270 к текстуре — матрица должна снять ровно этот поворот.
        assertEquals(-90f, CameraFrameTransform.textureUndoRotation(90), 0f)
        assertEquals(-270f, CameraFrameTransform.textureUndoRotation(270), 0f)
        assertEquals(0f, CameraFrameTransform.textureUndoRotation(0), 0f)
        assertTrue(CameraFrameTransform.undoFrontMirror(frontFacing = true))
        assertFalse(CameraFrameTransform.undoFrontMirror(frontFacing = false))
    }

    @Test
    fun `aspect ratio swaps dimensions for 90 and 270`() {
        assertEquals(4f / 3f, CameraFrameTransform.aspectRatio(640, 480, 0), 0.0001f)
        assertEquals(3f / 4f, CameraFrameTransform.aspectRatio(640, 480, 90), 0.0001f)
        assertEquals(4f / 3f, CameraFrameTransform.aspectRatio(640, 480, 180), 0.0001f)
        assertEquals(3f / 4f, CameraFrameTransform.aspectRatio(640, 480, 270), 0.0001f)
        assertEquals(0f, CameraFrameTransform.aspectRatio(0, 480, 90), 0f)
        assertEquals(0f, CameraFrameTransform.aspectRatio(640, 0, 90), 0f)
    }

    @Test
    fun `display to sensor keeps center and maps corners for every rotation`() {
        for (rotation in listOf(0, 90, 180, 270)) {
            val center = CameraFrameTransform.displayToSensor(0.5f, 0.5f, rotation)
            assertEquals(0.5f, center.first, 0.0001f)
            assertEquals(0.5f, center.second, 0.0001f)
        }
        assertEquals(0f to 1f, CameraFrameTransform.displayToSensor(0f, 0f, 90))
        assertEquals(0f to 0f, CameraFrameTransform.displayToSensor(1f, 0f, 90))
        assertEquals(1f to 0f, CameraFrameTransform.displayToSensor(0f, 0f, 270))
        val rotated180 = CameraFrameTransform.displayToSensor(0.8f, 0.7f, 180)
        assertEquals(0.2f, rotated180.first, 0.0001f)
        assertEquals(0.3f, rotated180.second, 0.0001f)
    }

    @Test
    fun `display to sensor mapping is invertible`() {
        val points = listOf(0.1f to 0.2f, 0.3f to 0.75f, 0.9f to 0.4f)
        for (rotation in listOf(0, 90, 180, 270)) {
            val inverseRotation = (360 - rotation) % 360
            for ((x, y) in points) {
                val (sx, sy) = CameraFrameTransform.displayToSensor(x, y, rotation)
                val (backX, backY) = CameraFrameTransform.displayToSensor(sx, sy, inverseRotation)
                assertEquals(x, backX, 0.0001f)
                assertEquals(y, backY, 0.0001f)
            }
        }
    }

    @Test
    fun `normalize rotation handles negative and large angles`() {
        assertEquals(270, CameraFrameTransform.normalizeRotation(-90))
        assertEquals(90, CameraFrameTransform.normalizeRotation(450))
        assertEquals(0, CameraFrameTransform.normalizeRotation(720))
    }
}

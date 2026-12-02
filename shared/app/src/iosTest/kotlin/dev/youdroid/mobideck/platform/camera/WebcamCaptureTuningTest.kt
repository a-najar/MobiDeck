package dev.youdroid.mobideck.platform.camera

import dev.youdroid.mobideck.domain.remote.CameraDemand
import kotlin.test.Test
import kotlin.test.assertEquals
import platform.UIKit.UIInterfaceOrientationLandscapeLeft
import platform.UIKit.UIInterfaceOrientationLandscapeRight
import platform.UIKit.UIInterfaceOrientationPortrait
import platform.UIKit.UIInterfaceOrientationPortraitUpsideDown
import platform.UIKit.UIInterfaceOrientationUnknown

class WebcamCaptureTuningTest {

    private fun demand(width: Int, height: Int) = CameraDemand(want = true, width = width, height = height, fps = 30)

    @Test
    fun `the smallest preset that covers the demand is chosen - portrait or landscape`() {
        assertEquals(WebcamCaptureTier.Vga, webcamCaptureTier(demand(640, 480)))
        assertEquals(WebcamCaptureTier.Vga, webcamCaptureTier(demand(480, 640)))
        assertEquals(WebcamCaptureTier.Vga, webcamCaptureTier(demand(320, 240)))
        assertEquals(WebcamCaptureTier.Vga, webcamCaptureTier(demand(600, 480))) // 5:4 is closer to 4:3
        assertEquals(WebcamCaptureTier.Hd720, webcamCaptureTier(demand(1280, 720)))
        assertEquals(WebcamCaptureTier.Hd720, webcamCaptureTier(demand(720, 1280)))
        assertEquals(WebcamCaptureTier.Hd720, webcamCaptureTier(demand(800, 600)))
        assertEquals(WebcamCaptureTier.Hd1080, webcamCaptureTier(demand(1920, 1080)))
        assertEquals(WebcamCaptureTier.Hd1080, webcamCaptureTier(demand(1280, 960))) // taller than 720
        assertEquals(WebcamCaptureTier.Hd1080, webcamCaptureTier(demand(3840, 2160))) // scaled down to fit
    }

    @Test
    fun `a small 16 by 9 demand gets the 16 by 9 preset - not the narrower VGA one`() {
        assertEquals(WebcamCaptureTier.Hd720, webcamCaptureTier(demand(640, 360)))
        assertEquals(WebcamCaptureTier.Hd720, webcamCaptureTier(demand(360, 640)))
        assertEquals(WebcamCaptureTier.Hd720, webcamCaptureTier(demand(426, 240)))
    }

    @Test
    fun `the camera is turned upright for how the interface is held`() {
        assertEquals(90.0, uprightRotationAngle(UIInterfaceOrientationPortrait))
        assertEquals(0.0, uprightRotationAngle(UIInterfaceOrientationLandscapeRight))
        assertEquals(180.0, uprightRotationAngle(UIInterfaceOrientationLandscapeLeft))
        assertEquals(270.0, uprightRotationAngle(UIInterfaceOrientationPortraitUpsideDown))
        assertEquals(90.0, uprightRotationAngle(UIInterfaceOrientationUnknown))
    }
}

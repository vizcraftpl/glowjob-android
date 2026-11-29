package pl.vizcraft.glowjob

import org.junit.Assert.assertEquals
import org.junit.Test

class ManifestTest {
    private fun f(path: String, set: String, size: Long = 10, optional: Boolean = false) = RemoteFile(path, size, "00", set, optional)
    private val files = listOf(
        f("text_encoder.onnx", "shared", 500), f("depth.onnx", "shared", 100),
        f("npu/SM8845/unet_npu/unet_384x512.npu_ctx_qnn.bin", "npu/SM8845", 1800),
        f("npu/SM8845/unet_npu/unet_576x768_b1.npu_ctx_qnn.bin", "npu/SM8845", 1800, optional = true),
        f("npu/SM8845/realesrgan_x4_256.npu_ctx_qnn.bin", "npu/SM8845", 50),
        f("npu/SM8650/unet_npu/unet_384x512.npu_ctx_qnn.bin", "npu/SM8650", 1800),
        f("cpu/unet_cpu.onnx", "cpu", 860),
    )

    @Test fun npuChipGetsSharedPlusItsProgramsSmallFirst() {
        assertEquals(listOf("depth.onnx", "text_encoder.onnx", "npu/SM8845/realesrgan_x4_256.npu_ctx_qnn.bin",
            "npu/SM8845/unet_npu/unet_384x512.npu_ctx_qnn.bin"),
            Manifest.needed(files, "SM8845", with768 = false).map { it.second })
    }

    @Test fun optionalOnlyWhenAsked() {
        assertEquals(5, Manifest.needed(files, "SM8845", with768 = true).size)
    }

    @Test fun phonePathUsesTheChipNameAsThePhoneReportsIt() {
        assertEquals("npu/sm8845/realesrgan_x4_256.npu_ctx_qnn.bin", Manifest.needed(files, "sm8845", false)[2].second)
    }

    @Test fun otherOrUnknownChipGetsTheCpuSet() {
        for (soc in listOf("SM6150", null))
            assertEquals(listOf("depth.onnx", "text_encoder.onnx", "cpu/unet_cpu.onnx"), Manifest.needed(files, soc, false).map { it.second })
    }
}

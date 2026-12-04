package com.margelo.nitro.codescanner

import androidx.annotation.Keep
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import com.facebook.proguard.annotations.DoNotStrip
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.barcode.BarcodeScanning
import com.google.mlkit.vision.barcode.BarcodeScannerOptions
import com.google.mlkit.vision.barcode.common.Barcode
import com.google.mlkit.vision.common.InputImage
import com.margelo.nitro.camera.HybridFrameSpec
import com.margelo.nitro.camera.public.NativeFrame
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

// A stall guard, not a frame budget: a frame normally takes a few milliseconds
// and only the first one, which loads the model, comes anywhere near this.
private const val PROCESS_TIMEOUT_MS = 2_000L

// Nitro's C++ OnLoad creates this class by its JNI name, so R8 must keep it.
@DoNotStrip
@Keep
class HybridCodeScanner : HybridCodeScannerSpec() {
  private val scanner = BarcodeScanning.getClient(
    BarcodeScannerOptions.Builder()
      .setBarcodeFormats(Barcode.FORMAT_QR_CODE)
      .build()
  )

  // Guarded by this object's monitor, which scan() and dispose() share.
  private var disposed = false

  @DoNotStrip
  @Keep
  @OptIn(ExperimentalGetImage::class)
  @Synchronized
  override fun scan(frame: HybridFrameSpec): Array<String> {
    // The screen can unmount while the camera thread still delivers frames.
    if (disposed) return emptyArray()
    val nativeFrame = frame as? NativeFrame
      ?: throw Error("Frame is not a NativeFrame!")
    val mediaImage = nativeFrame.image.image
      ?: throw Error("Frame has no underlying Image!")
    val input = InputImage.fromMediaImage(mediaImage, nativeFrame.image.imageInfo.rotationDegrees)
    val barcodes = try {
      Tasks.await(scanner.process(input), PROCESS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    } catch (e: TimeoutException) {
      return emptyArray()
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      return emptyArray()
    }
    return barcodes.mapNotNull { it.rawValue }.toTypedArray()
  }

  // Synchronized with scan() so an in-flight frame finishes, or times out,
  // before the scanner is closed.
  @Synchronized
  override fun dispose() {
    if (disposed) return
    disposed = true
    scanner.close()
    super.dispose()
  }
}

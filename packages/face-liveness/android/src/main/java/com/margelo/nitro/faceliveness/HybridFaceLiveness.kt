package com.margelo.nitro.faceliveness

import androidx.annotation.Keep
import androidx.annotation.OptIn
import androidx.camera.core.ExperimentalGetImage
import com.facebook.proguard.annotations.DoNotStrip
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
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
class HybridFaceLiveness : HybridFaceLivenessSpec() {
  private val detector = FaceDetection.getClient(
    FaceDetectorOptions.Builder()
      .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
      .setClassificationMode(FaceDetectorOptions.CLASSIFICATION_MODE_ALL) // eye-open probabilities
      .setLandmarkMode(FaceDetectorOptions.LANDMARK_MODE_NONE)
      .setContourMode(FaceDetectorOptions.CONTOUR_MODE_NONE)
      .setMinFaceSize(0.15f)
      .build()
  )

  // Guarded by this object's monitor, which detect() and dispose() share.
  private var disposed = false

  @DoNotStrip
  @Keep
  @OptIn(ExperimentalGetImage::class)
  @Synchronized
  override fun detect(frame: HybridFrameSpec): FaceObservation {
    val nativeFrame = frame as? NativeFrame
      ?: throw Error("Frame is not a NativeFrame!")
    val mediaImage = nativeFrame.image.image
      ?: throw Error("Frame has no underlying Image!")
    val rotation = nativeFrame.image.imageInfo.rotationDegrees
    val timestampMs = nativeFrame.image.imageInfo.timestamp / 1_000_000.0
    // The screen can unmount while the camera thread still delivers frames.
    if (disposed) return noFace(timestampMs)

    val input = InputImage.fromMediaImage(mediaImage, rotation)
    // Synchronous wait is intentional: we are on the camera worklet thread and
    // the contract is one observation per frame; ML Kit fast mode keeps this
    // well under a frame interval on recent devices.
    val faces = try {
      Tasks.await(detector.process(input), PROCESS_TIMEOUT_MS, TimeUnit.MILLISECONDS)
    } catch (e: TimeoutException) {
      return noFace(timestampMs)
    } catch (e: InterruptedException) {
      Thread.currentThread().interrupt()
      return noFace(timestampMs)
    }
    val face = mostProminent(faces) ?: return noFace(timestampMs)

    // ML Kit reports coordinates in the upright (rotation-applied) space, so
    // swap the buffer dimensions for 90°/270° rotations before normalizing.
    val uprightWidth = (if (rotation % 180 == 0) input.width else input.height).toDouble()
    val uprightHeight = (if (rotation % 180 == 0) input.height else input.width).toDouble()

    val box = face.boundingBox
    var x = box.left.toDouble()
    val y = box.top.toDouble()
    val w = box.width().toDouble()
    val h = box.height().toDouble()
    // Android front-camera buffers are not mirrored, but the preview is.
    // Mirror X so coordinates match what the user sees.
    x = uprightWidth - (x + w)

    return FaceObservation(
      hasFace = true,
      yaw = face.headEulerAngleY.toDouble(),
      pitch = face.headEulerAngleX.toDouble(),
      roll = face.headEulerAngleZ.toDouble(),
      leftEyeOpen = face.leftEyeOpenProbability?.toDouble() ?: -1.0,
      rightEyeOpen = face.rightEyeOpenProbability?.toDouble() ?: -1.0,
      smile = face.smilingProbability?.toDouble() ?: -1.0,
      x = (x / uprightWidth).coerceIn(0.0, 1.0),
      y = (y / uprightHeight).coerceIn(0.0, 1.0),
      width = (w / uprightWidth).coerceIn(0.0, 1.0),
      height = (h / uprightHeight).coerceIn(0.0, 1.0),
      timestampMs = timestampMs,
    )
  }

  private fun noFace(timestampMs: Double) = FaceObservation(
    hasFace = false, yaw = 0.0, pitch = 0.0, roll = 0.0,
    leftEyeOpen = -1.0, rightEyeOpen = -1.0, smile = -1.0,
    x = 0.0, y = 0.0, width = 0.0, height = 0.0,
    timestampMs = timestampMs,
  )

  private fun mostProminent(faces: List<Face>): Face? =
    faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }

  // Synchronized with detect() so an in-flight frame finishes, or times out,
  // before the detector is closed.
  @Synchronized
  override fun dispose() {
    if (disposed) return
    disposed = true
    detector.close()
    super.dispose()
  }
}

import Foundation
import ARKit
import React

@objc(ARCoreDepth)
class ARCoreDepth: RCTEventEmitter, ARSessionDelegate {
  private var session: ARSession? = nil
  private var isRunning: Bool = false
  private var lastDepthMeters: Double = -1.0
  private var lastEmitMs: Int64 = 0
  private let minEmitIntervalMs: Int64 = 50
  private let nearThresholdMeters: Double = 1.5
  private let urgentThresholdMeters: Double = 0.7
  private let temporalWindowSize: Int = 5
  private var temporalValues: [Double] = []

  override static func requiresMainQueueSetup() -> Bool {
    return true
  }

  override func supportedEvents() -> [String]! {
    return ["DepthUpdate"]
  }

  @objc(startSession:rejecter:)
  func startSession(resolve: RCTPromiseResolveBlock, rejecter reject: RCTPromiseRejectBlock) {
    guard ARWorldTrackingConfiguration.isSupported else {
      reject("AR_ERROR", "ARKit not supported on this device", nil)
      return
    }

    let config = ARWorldTrackingConfiguration()
    if #available(iOS 13.4, *) {
      if ARWorldTrackingConfiguration.supportsFrameSemantics(.sceneDepth) {
        config.frameSemantics.insert(.sceneDepth)
      } else {
        // No depth available (non‑LiDAR). We'll still run session and rely on lastDepthMeters = -1.
      }
    }

    let s = ARSession()
    s.delegate = self
    s.run(config, options: [.resetTracking, .removeExistingAnchors])
    self.session = s
    self.isRunning = true
    resolve("ARKit started - Depth ready")
  }

  @objc(stopSession:rejecter:)
  func stopSession(resolve: RCTPromiseResolveBlock, rejecter reject: RCTPromiseRejectBlock) {
    session?.pause()
    session = nil
    isRunning = false
    lastDepthMeters = -1.0
    temporalValues.removeAll()
    resolve("ARKit stopped")
  }

  @objc(getCurrentDepth:rejecter:)
  func getCurrentDepth(resolve: RCTPromiseResolveBlock, rejecter reject: RCTPromiseRejectBlock) {
    resolve(lastDepthMeters)
  }

  func session(_ session: ARSession, didUpdate frame: ARFrame) {
    if #available(iOS 13.4, *) {
      guard let depth = frame.sceneDepth else { return }
      let pixelBuffer = depth.depthMap // meters
      CVPixelBufferLockBaseAddress(pixelBuffer, .readOnly)
      let width = CVPixelBufferGetWidth(pixelBuffer)
      let height = CVPixelBufferGetHeight(pixelBuffer)

      let baseAddress = CVPixelBufferGetBaseAddress(pixelBuffer)
      let bytesPerRow = CVPixelBufferGetBytesPerRow(pixelBuffer)

      // Compute ROI median and nearest in a 5x5 window around center
      let centerX = width / 2
      let centerY = height / 2
      let radius = 2
      var samples: [Double] = []
      samples.reserveCapacity(25)

      for dy in -radius...radius {
        let y = centerY + dy
        if y < 0 || y >= height { continue }
        for dx in -radius...radius {
          let x = centerX + dx
          if x < 0 || x >= width { continue }
          let rowPtr = baseAddress!.advanced(by: y * bytesPerRow)
          // depthMap is a float32 buffer
          let floatPtr = rowPtr.assumingMemoryBound(to: Float.self)
          let depthMeters = Double(floatPtr[x])
          if depthMeters.isFinite && depthMeters > 0 {
            samples.append(depthMeters)
          }
        }
      }

      CVPixelBufferUnlockBaseAddress(pixelBuffer, .readOnly)

      guard !samples.isEmpty else { return }
      let roiMedian = median(samples)
      let nearest = samples.min() ?? roiMedian

      // Temporal median for stability
      temporalValues.append(roiMedian)
      if temporalValues.count > temporalWindowSize { temporalValues.removeFirst() }
      let temporalMedian = median(temporalValues)

      // Prefer nearest for immediacy when suddenly closer or urgent
      if nearest <= urgentThresholdMeters || (temporalMedian > 0 && (temporalMedian - nearest) >= 0.3) {
        lastDepthMeters = nearest
      } else {
        lastDepthMeters = temporalMedian
      }

      emitDepth(distanceMeters: lastDepthMeters, nearestMeters: nearest, mode: "ARKit")
    }
  }

  private func median(_ values: [Double]) -> Double {
    if values.isEmpty { return -1.0 }
    let sorted = values.sorted()
    let n = sorted.count
    return n % 2 == 1 ? sorted[n/2] : (sorted[n/2 - 1] + sorted[n/2]) / 2.0
  }

  private func emitDepth(distanceMeters: Double, nearestMeters: Double, mode: String) {
    let now = Int64(Date().timeIntervalSince1970 * 1000)
    if now - lastEmitMs < minEmitIntervalMs { return }
    lastEmitMs = now
    var payload: [String: Any] = [
      "distanceMeters": distanceMeters,
      "mode": mode
    ]
    payload["nearestMeters"] = nearestMeters
    let near = (nearestMeters > 0 && nearestMeters <= nearThresholdMeters) || (distanceMeters > 0 && distanceMeters <= nearThresholdMeters)
    let urgent = (nearestMeters > 0 && nearestMeters <= urgentThresholdMeters) || (distanceMeters > 0 && distanceMeters <= urgentThresholdMeters)
    payload["near"] = near
    payload["urgent"] = urgent

    sendEvent(withName: "DepthUpdate", body: payload)
  }
}

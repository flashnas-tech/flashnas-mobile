import Foundation
import ImageIO
import AVFoundation
import MobileShared

/// Native metadata only. KMP owns parsing, temporary files, task lifecycle and PhotoKit publication.
final class LivePhotoPreparation: NSObject, IosLivePhotoPreparer {
    func prepare(image: String, video: String, outputImage: String, outputVideo: String, completion: @escaping (String?) -> Void) {
        DispatchQueue.global(qos: .userInitiated).async {
            do {
                let identifier = UUID().uuidString
                try Self.writeImage(URL(fileURLWithPath:image), URL(fileURLWithPath:outputImage), identifier)
                try Self.writeMovie(URL(fileURLWithPath:video), URL(fileURLWithPath:outputVideo), identifier, completion)
            } catch { completion("motion_photo_prepare_failed") }
        }
    }
    private static func writeImage(_ source:URL, _ output:URL, _ identifier:String) throws {
        guard let image=CGImageSourceCreateWithURL(source as CFURL,nil),
              let type=CGImageSourceGetType(image),
              let destination=CGImageDestinationCreateWithURL(output as CFURL,type,1,nil) else {throw ClientFailure("motion_photo_image")}
        var properties=(CGImageSourceCopyPropertiesAtIndex(image,0,nil) as? [String:Any]) ?? [:]
        var apple=properties[kCGImagePropertyMakerAppleDictionary as String] as? [String:Any] ?? [:]
        apple["17"]=identifier
        properties[kCGImagePropertyMakerAppleDictionary as String]=apple
        CGImageDestinationAddImageFromSource(destination,image,0,properties as CFDictionary)
        guard CGImageDestinationFinalize(destination) else {throw ClientFailure("motion_photo_image")}
    }
    private static func writeMovie(_ source:URL, _ output:URL, _ identifier:String, _ completion:@escaping (String?)->Void) throws {
        let asset=AVURLAsset(url:source)
        let tracks=asset.tracks.filter {$0.mediaType == .video || $0.mediaType == .audio}
        guard tracks.contains(where:{$0.mediaType == .video}), asset.duration.isNumeric, CMTimeGetSeconds(asset.duration)>0 else {throw ClientFailure("motion_photo_video")}
        let reader=try AVAssetReader(asset:asset)
        let writer=try AVAssetWriter(outputURL:output,fileType:.mov)
        let id=AVMutableMetadataItem()
        id.keySpace = .quickTimeMetadata
        id.key="com.apple.quicktime.content.identifier" as NSString
        id.value=identifier as NSString
        id.dataType=kCMMetadataBaseDataType_UTF8 as String
        writer.metadata=[id]
        var channels:[(AVAssetReaderTrackOutput,AVAssetWriterInput)]=[]
        for track in tracks {
            let input=AVAssetWriterInput(mediaType:track.mediaType,outputSettings:nil,sourceFormatHint:track.formatDescriptions.first as! CMFormatDescription?)
            input.expectsMediaDataInRealTime=false
            if track.mediaType == .video {input.transform=track.preferredTransform}
            let output=AVAssetReaderTrackOutput(track:track,outputSettings:nil)
            output.alwaysCopiesSampleData=false
            guard reader.canAdd(output),writer.canAdd(input) else {throw ClientFailure("motion_photo_video")}
            reader.add(output);writer.add(input);channels.append((output,input))
        }
        let specification:[String:Any]=[
            kCMMetadataFormatDescriptionMetadataSpecificationKey_Identifier as String:"mdta/com.apple.quicktime.still-image-time",
            kCMMetadataFormatDescriptionMetadataSpecificationKey_DataType as String:kCMMetadataBaseDataType_SInt8 as String]
        var format:CMMetadataFormatDescription?
        guard CMMetadataFormatDescriptionCreateWithMetadataSpecifications(allocator:kCFAllocatorDefault,metadataType:kCMMetadataFormatType_Boxed,metadataSpecifications:[specification] as CFArray,formatDescriptionOut:&format)==noErr else {throw ClientFailure("motion_photo_metadata")}
        let metadata=AVAssetWriterInput(mediaType:.metadata,outputSettings:nil,sourceFormatHint:format)
        let adaptor=AVAssetWriterInputMetadataAdaptor(assetWriterInput:metadata)
        guard writer.canAdd(metadata) else {throw ClientFailure("motion_photo_metadata")}
        writer.add(metadata)
        guard writer.startWriting(),reader.startReading() else {throw ClientFailure("motion_photo_video")}
        writer.startSession(atSourceTime:.zero)
        let still=AVMutableMetadataItem()
        still.keySpace = .quickTimeMetadata
        still.key="com.apple.quicktime.still-image-time" as NSString
        still.value=NSNumber(value:Int8(0));still.dataType=kCMMetadataBaseDataType_SInt8 as String
        let duration=asset.duration
        let start=CMTimeMultiplyByFloat64(duration,multiplier:0.5)
        let group=AVTimedMetadataGroup(items:[still],timeRange:CMTimeRange(start:start,duration:CMTime(value:1,timescale:600)))
        guard adaptor.append(group) else {reader.cancelReading();writer.cancelWriting();throw ClientFailure("motion_photo_metadata")}
        metadata.markAsFinished()
        let finished=DispatchGroup()
        let queue=DispatchQueue(label:"com.recalquera.live-photo-mux")
        // One serial queue protects EOF state and the writer while preserving bounded sample IO.
        var failed=false
        for (output,input) in channels {
            finished.enter()
            var ended=false
            input.requestMediaDataWhenReady(on:queue) {
                guard !ended else {return}
                while input.isReadyForMoreMediaData {
                    if failed {ended=true;input.markAsFinished();finished.leave();return}
                    guard let sample=output.copyNextSampleBuffer() else {
                        if reader.status == .failed {failed=true}
                        ended=true;input.markAsFinished();finished.leave();return
                    }
                    if !input.append(sample) {failed=true;ended=true;input.markAsFinished();finished.leave();return}
                }
            }
        }
        finished.notify(queue:queue) {
            if failed || reader.status == .failed {reader.cancelReading();writer.cancelWriting();completion("motion_photo_prepare_failed");return}
            writer.finishWriting {completion(writer.status == .completed ? nil : "motion_photo_prepare_failed")}
        }
    }
}

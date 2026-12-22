package com.macedonga.visor.core.media

import platform.Foundation.NSDate
import platform.Foundation.NSURL
import platform.Foundation.dateWithTimeIntervalSince1970
import platform.Photos.PHAccessLevelAddOnly
import platform.Photos.PHAssetCreationRequest
import platform.Photos.PHAssetResourceTypePhoto
import platform.Photos.PHAssetResourceTypeVideo
import platform.Photos.PHAuthorizationStatusAuthorized
import platform.Photos.PHAuthorizationStatusLimited
import platform.Photos.PHPhotoLibrary

/**
 * A copy of a capture in the iPhone's Photos, taken at [takenAtMs], as Android puts each in the phone's gallery.
 * iOS asks the person once whether Visor may add to Photos. [done] hears null, or why Photos did not take it.
 */
fun copyToPhotos(file: DiskFile, video: Boolean, takenAtMs: Long, done: (String?) -> Unit) {
    PHPhotoLibrary.requestAuthorizationForAccessLevel(PHAccessLevelAddOnly) { status ->
        if (status != PHAuthorizationStatusAuthorized && status != PHAuthorizationStatusLimited) {
            done("Visor is not allowed to add to Photos")
            return@requestAuthorizationForAccessLevel
        }
        PHPhotoLibrary.sharedPhotoLibrary().performChanges({
            val request = PHAssetCreationRequest.creationRequestForAsset()
            // Photos copies the file: the library's own stays where it is.
            request.addResourceWithType(
                if (video) PHAssetResourceTypeVideo else PHAssetResourceTypePhoto, fileURL = NSURL.fileURLWithPath(file.getPath()), options = null,
            )
            request.creationDate = NSDate.dateWithTimeIntervalSince1970(takenAtMs / 1000.0)
        }) { saved, error -> done(if (saved) null else error?.localizedDescription ?: "no reason given") }
    }
}

package com.vidfetch.app

import android.app.Application
import coil.ImageLoader
import coil.ImageLoaderFactory
import coil.decode.VideoFrameDecoder
import com.vidfetch.app.service.DownloadState

class VidFetchApplication : Application(), ImageLoaderFactory {
    override fun onCreate() {
        super.onCreate()
        DownloadState.initialize(this)
    }

    override fun newImageLoader(): ImageLoader = ImageLoader.Builder(this)
        .components { add(VideoFrameDecoder.Factory()) }
        .build()
}

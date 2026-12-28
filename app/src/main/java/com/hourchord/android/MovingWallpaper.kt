package com.hourchord.android

import android.animation.ValueAnimator
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.drawable.AnimatedImageDrawable
import android.net.Uri
import android.view.TextureView
import android.view.View
import android.widget.ImageView
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Static poster remains underneath, also used for glass sampling and reduced motion. */
@Composable
internal fun MovingWallpaper(name: String, modifier: Modifier) {
    val state by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    if (state != Lifecycle.State.RESUMED || !ValueAnimator.areAnimatorsEnabled()) return
    val context = LocalContext.current
    val file = remember(name) { wallpaperFile(context, name) } ?: return
    key(name) {
        if (name.endsWith(".gif")) {
            val image by produceState<AnimatedImageDrawable?>(null, file) {
                value = withContext(Dispatchers.IO) {
                    runCatching {
                        ImageDecoder.decodeDrawable(ImageDecoder.createSource(file)) as? AnimatedImageDrawable
                    }.getOrNull()
                }
            }
            val gif = image
            if (gif != null) {
                AndroidView(factory = {
                    ImageView(it).apply {
                        scaleType = ImageView.ScaleType.CENTER_CROP
                        setImageDrawable(gif)
                        gif.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                        gif.start()
                    }
                }, modifier = modifier, onRelease = {
                    gif.stop()
                    it.setImageDrawable(null)
                })
            }
        } else {
            WallpaperVideo(file, modifier)
        }
    }
}

@Composable
private fun WallpaperVideo(file: File, modifier: Modifier) {
    val context = LocalContext.current
    val texture = remember { TextureView(context).apply { alpha = 0f } }
    AndroidView(factory = { texture }, modifier = modifier)
    DisposableEffect(file, texture) {
        val player = ExoPlayer.Builder(context.applicationContext).build()
        fun crop() {
            val video = player.videoSize
            if (video.height <= 0 || video.width <= 0 || texture.height <= 0 || texture.width <= 0) return
            val scale = (video.width * video.pixelWidthHeightRatio / video.height) / (texture.width.toFloat() / texture.height)
            texture.setTransform(Matrix().apply {
                setScale(maxOf(1f, scale), maxOf(1f, 1f / scale), texture.width / 2f, texture.height / 2f)
            })
        }
        val layout = View.OnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> crop() }
        texture.addOnLayoutChangeListener(layout)
        player.addListener(object : Player.Listener {
            override fun onVideoSizeChanged(videoSize: VideoSize) = crop()
            override fun onRenderedFirstFrame() { texture.alpha = 1f }
            override fun onPlayerError(error: PlaybackException) { texture.alpha = 0f }
        })
        // Never request music focus or decode the embedded audio track.
        player.volume = 0f
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true).build()
        player.setVideoTextureView(texture)
        player.repeatMode = Player.REPEAT_MODE_ONE
        player.setMediaItem(MediaItem.fromUri(Uri.fromFile(file)))
        player.prepare()
        player.play()
        onDispose {
            texture.removeOnLayoutChangeListener(layout)
            player.clearVideoTextureView(texture)
            player.release()
        }
    }
}

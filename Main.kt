package com.canhan.nghenhac

import android.app.Activity
import android.content.ComponentName
import android.content.Intent
import android.os.Bundle
import android.widget.*
import androidx.media3.common.*
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.*
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.*
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import java.net.HttpURLConnection
import java.net.URL
import kotlin.concurrent.thread

object Http : Downloader() {
    override fun execute(request: Request): Response {
        val c = URL(request.url()).openConnection() as HttpURLConnection
        c.requestMethod = request.httpMethod()
        c.connectTimeout = 15000
        c.readTimeout = 15000
        c.setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:128.0) Gecko/20100101 Firefox/128.0")
        request.headers().forEach { (k, v) ->
            c.setRequestProperty(k, null)
            v.forEach { c.addRequestProperty(k, it) }
        }
        request.dataToSend()?.let { data ->
            c.doOutput = true
            c.outputStream.use { it.write(data) }
        }
        val code = c.responseCode
        val body = (if (code >= 400) c.errorStream else c.inputStream)?.bufferedReader()?.use { it.readText() }
        return Response(code, c.responseMessage, c.headerFields.filterKeys { it != null }, body, c.url.toString())
    }
}

class PlayService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val player = ExoPlayer.Builder(this)
            .setAudioAttributes(AudioAttributes.DEFAULT, true)
            .setHandleAudioBecomingNoisy(true)
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()
        session = MediaSession.Builder(this, player).setCallback(object : MediaSession.Callback {
            override fun onAddMediaItems(
                mediaSession: MediaSession,
                controller: MediaSession.ControllerInfo,
                mediaItems: MutableList<MediaItem>
            ): ListenableFuture<MutableList<MediaItem>> = Futures.immediateFuture(
                mediaItems.map { it.buildUpon().setUri(it.requestMetadata.mediaUri).build() }.toMutableList()
            )
        }).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo) = session

    override fun onDestroy() {
        session?.player?.release()
        session?.release()
        session = null
        super.onDestroy()
    }
}

class MainActivity : Activity() {
    private lateinit var future: ListenableFuture<MediaController>
    private lateinit var input: EditText
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        NewPipe.init(Http)
        input = EditText(this).apply { hint = "Dán link YouTube" }
        status = TextView(this)
        val play = Button(this).apply { text = "Phát"; setOnClickListener { load() } }
        val toggle = Button(this).apply {
            text = "Tạm dừng / Tiếp tục"
            setOnClickListener {
                if (future.isDone) future.get().run { if (isPlaying) pause() else play() }
            }
        }
        setContentView(LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 160, 48, 48)
            listOf(input, play, toggle, status).forEach { addView(it) }
        })
        val token = SessionToken(this, ComponentName(this, PlayService::class.java))
        future = MediaController.Builder(this, token).buildAsync()
        future.addListener({ handleShare(intent) }, mainExecutor)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(i: Intent) {
        val text = i.getStringExtra(Intent.EXTRA_TEXT) ?: return
        input.setText(text)
        load()
    }

    private fun load() {
        val link = Regex("https?://\\S+").find(input.text.toString())?.value
        if (link == null) { status.text = "Link không hợp lệ"; return }
        status.text = "Đang tải..."
        thread {
            try {
                val info = StreamInfo.getInfo(link)
                val audio = info.audioStreams
                    .filter { it.isUrl && it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
                    .maxByOrNull { it.averageBitrate }?.content
                val url = audio
                    ?: info.hlsUrl.takeIf { it.isNotEmpty() }
                    ?: info.videoStreams.firstOrNull { it.isUrl }?.content
                    ?: error("Không tìm thấy âm thanh")
                val item = MediaItem.Builder()
                    .setMediaId(link)
                    .setRequestMetadata(MediaItem.RequestMetadata.Builder().setMediaUri(android.net.Uri.parse(url)).build())
                    .setMediaMetadata(MediaMetadata.Builder().setTitle(info.name).setArtist(info.uploaderName).build())
                    .build()
                runOnUiThread {
                    future.get().run { setMediaItem(item); prepare(); play() }
                    status.text = info.name
                }
            } catch (e: Exception) {
                runOnUiThread { status.text = "Lỗi: ${e.message}" }
            }
        }
    }

    override fun onDestroy() {
        MediaController.releaseFuture(future)
        super.onDestroy()
    }
}

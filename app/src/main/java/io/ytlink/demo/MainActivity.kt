package io.ytlink.demo

import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.ExoPlayer
import io.ytlink.core.Stream
import io.ytlink.core.VideoInfo
import io.ytlink.core.YtLink
import io.ytlink.demo.databinding.ActivityMainBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var binding: ActivityMainBinding
    private lateinit var yt: YtLink
    private var player: ExoPlayer? = null

    private var currentInfo: VideoInfo? = null
    private var currentStreams: List<Stream> = emptyList()
    private var selectedIndex: Int = -1

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        yt = YtLink(applicationContext)

        binding.resolveBtn.setOnClickListener { resolveInput() }
        binding.playBtn.setOnClickListener { playSelected() }
        binding.streamsList.setOnItemClickListener { _, _, position, _ ->
            selectedIndex = position
            val s = currentStreams.getOrNull(position) ?: return@setOnItemClickListener
            binding.statusText.text = "Selected: ${labelFor(s)}\n${s.url.take(120)}..."
        }
    }

    private fun resolveInput() {
        val input = binding.urlInput.text?.toString()?.trim().orEmpty()
        if (input.isEmpty()) {
            toast("Enter a YouTube URL or video ID")
            return
        }
        binding.statusText.text = "Resolving..."
        binding.resolveBtn.isEnabled = false
        binding.playBtn.isEnabled = false

        lifecycleScope.launch {
            try {
                val info = withContext(Dispatchers.IO) { yt.video(input) }
                currentInfo = info
                // show muxed first, then video-only, then audio-only
                currentStreams = info.streams.sortedWith(
                    compareByDescending<Stream> { if (it.isMuxed) 1 else 0 }
                        .thenByDescending { it.height ?: 0 }
                        .thenByDescending { it.bitrate ?: 0 }
                )
                selectedIndex = currentStreams.indexOfFirst { it.isMuxed && it.url.isNotBlank() }
                    .takeIf { it >= 0 } ?: 0

                val items = currentStreams.mapIndexed { idx, s ->
                    val mark = if (idx == selectedIndex) "▶ " else ""
                    mark + labelFor(s)
                }
                binding.streamsList.adapter = ArrayAdapter(
                    this@MainActivity,
                    android.R.layout.simple_list_item_1,
                    items
                )
                if (selectedIndex in items.indices) {
                    binding.streamsList.setItemChecked(selectedIndex, true)
                }

                val head = buildString {
                    append("Title: ${info.title ?: "(unknown)"}\n")
                    append("Author: ${info.author ?: "?"} | ${info.lengthSeconds ?: "?"}s\n")
                    append("Client: ${info.clientUsed} | PO token: ${info.usedPoToken}\n")
                    append("Streams: ${currentStreams.size} (select one, then Play)")
                }
                binding.statusText.text = head
            } catch (t: Throwable) {
                currentInfo = null
                currentStreams = emptyList()
                selectedIndex = -1
                binding.streamsList.adapter = null
                binding.statusText.text = "Error: ${t.javaClass.simpleName}: ${t.message}"
                t.printStackTrace()
            } finally {
                binding.resolveBtn.isEnabled = true
                binding.playBtn.isEnabled = true
            }
        }
    }

    private fun playSelected() {
        val stream = currentStreams.getOrNull(selectedIndex)
        if (stream == null) {
            toast("Resolve and select a stream first")
            return
        }
        if (stream.url.isBlank()) {
            toast("Selected stream has no URL (may need decipher/SABR)")
            return
        }
        if (stream.isVideoOnly) {
            toast("Video-only stream (no audio). Pick a muxed one for simple playback.")
        }
        playUrl(stream.url, currentInfo?.title ?: "video")
        binding.statusText.text = "Playing: ${labelFor(stream)}\nclient=${currentInfo?.clientUsed} poToken=${currentInfo?.usedPoToken}"
    }

    private fun playUrl(url: String, title: String) {
        val p = player ?: ExoPlayer.Builder(this).build().also {
            binding.playerView.player = it
            player = it
        }
        val item = MediaItem.Builder()
            .setUri(url)
            .setMediaId(title)
            .build()
        p.setMediaItem(item)
        p.prepare()
        p.playWhenReady = true
    }

    private fun labelFor(s: Stream): String {
        val kind = when {
            s.isMuxed -> "MUXED"
            s.isAudioOnly -> "AUDIO"
            s.isVideoOnly -> "VIDEO"
            else -> "STREAM"
        }
        val q = s.qualityLabel ?: s.audioQuality ?: (s.height?.let { "${it}p" } ?: "?")
        val br = s.bitrate?.let { " ${it / 1000}kbps" } ?: ""
        val codec = s.codec?.let { " [$it]" } ?: ""
        return "$kind $q$br itag=${s.itag ?: "-"}$codec"
    }

    private fun toast(msg: String) = Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()

    override fun onStop() {
        super.onStop()
        player?.pause()
    }

    override fun onDestroy() {
        super.onDestroy()
        player?.release()
        player = null
        yt.release()
    }
}
